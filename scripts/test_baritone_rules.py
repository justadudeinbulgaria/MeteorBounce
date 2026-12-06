#!/usr/bin/env python3
"""In-game checks for Baritone rules: zones, evaluation, triggers, Safe mode, client awareness.

Run with the client in the singleplayer test world (./launch_test.sh). Pass check names to run a
subset. Prints [PASS]/[FAIL] lines and a summary; exits non-zero when a check fails.
"""
import copy
import json
import sys
import threading
import time

from mc_bridge import MCBridgeClient
import test_baritone as tb

results = []
OVERWORLD = "minecraft:overworld"


def check(name, ok, detail=""):
    results.append(ok)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""))
    return ok


def rules_get(c):
    return c.request("GET", "/baritone/rules")


def rules_put(c, state):
    return c.request("PUT", "/baritone/rules", state)


def test_profile(c, zones=(), triggers=(), players=None, mobs=None):
    """A user profile copied from Off with the given zones and triggers, made active; returns the old state."""
    old = rules_get(c)
    state = copy.deepcopy(old)
    off = next(p for p in state["profiles"] if p["name"] == "Off")
    test = copy.deepcopy(off)
    test["name"] = "Test"
    test["builtIn"] = False
    test["rules"]["zones"] = list(zones)
    test["rules"]["triggers"] = list(triggers)
    if players:
        test["rules"]["players"] = players
    if mobs:
        test["rules"]["mobs"] = mobs
    state["profiles"] = [p for p in state["profiles"] if p["name"] != "Test"] + [test]
    state["active"] = "Test"
    state["perDimension"] = {}
    rules_put(c, state)
    return old


def box(zone_id, x1, y1, z1, x2, y2, z2, mode="FORBID", cost=1_000_000.0):
    return {"id": zone_id, "name": zone_id, "dimension": OVERWORLD, "shape": "BOX",
            "minX": min(x1, x2), "minY": min(y1, y2), "minZ": min(z1, z2),
            "maxX": max(x1, x2), "maxY": max(y1, y2), "maxZ": max(z1, z2),
            "radius": 0, "mode": mode, "cost": cost, "source": "USER", "enabled": True}


def wide_arena(c):
    """A 44×21 stone floor at y=200 along +x; player on the west end, middle row. Returns its position."""
    p = tb.arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    c.execute_command(f"/fill {x - 2} {y - 1} {z - 10} {x + 42} {y - 1} {z + 10} minecraft:stone")
    c.execute_command(f"/fill {x - 2} {y} {z - 10} {x + 42} {y + 4} {z + 10} minecraft:air")
    c.execute_command(f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
    time.sleep(1.0)
    return c.get_player()["position"]


def track_positions(c, stop, out):
    while not stop.is_set():
        try:
            out.append(c.get_player()["position"])
        except Exception:
            pass
        time.sleep(0.1)


def goto_tracked(c, goal_cmd, timeout=60):
    positions, stop = [], threading.Event()
    t = threading.Thread(target=track_positions, args=(c, stop, positions), daemon=True)
    t.start()
    tb.command(c, goal_cmd)
    tb.wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    tb.wait_for(c, lambda s: s.get("process") == "IDLE", timeout)
    stop.set()
    t.join(1)
    return positions


def test_forbidden_zone_avoided(c):
    """A forbidden box across the straight line is walked around."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    old = test_profile(c, zones=[box("wall", x + 12, y - 2, z - 10, x + 18, y + 6, z + 3)])
    try:
        positions = goto_tracked(c, f"goto {x + 30} {y} {z}")
        inside = [q for q in positions if x + 12 <= q["x"] < x + 19 and z - 10 <= q["z"] < z + 4 and y - 2 <= q["y"] < y + 7]
        end = c.get_player()["position"]
        arrived = abs(end["x"] - (x + 30.5)) < 2.5 and abs(end["z"] - (z + 0.5)) < 2.5
        check("a forbidden zone is walked around", not inside and arrived,
              f"{len(inside)} samples inside, end=({end['x']:.1f},{end['z']:.1f}), arena=({x},{z}), goal=({x + 30},{z})")
    finally:
        rules_put(c, old)


def test_start_inside_forbidden_zone(c):
    """Starting inside a forbidden zone, a goto outside still arrives."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    old = test_profile(c, zones=[box("cage", x - 2, y - 2, z - 5, x + 6, y + 6, z + 5)])
    try:
        goto_tracked(c, f"goto {x + 25} {y} {z}")
        end = c.get_player()["position"]
        check("a goto from inside a forbidden zone still arrives", abs(end["x"] - (x + 25.5)) < 2.5,
              f"end x={end['x']:.1f}")
    finally:
        rules_put(c, old)


def evaluate(c, radius, timeout=30):
    c.request("POST", "/baritone/evaluate", {"radius": radius})
    deadline = time.time() + timeout
    zones = c.request("GET", "/baritone/zones")
    while zones["scanning"] and time.time() < deadline:
        time.sleep(0.5)
        zones = c.request("GET", "/baritone/zones")
    return zones


def test_evaluation_finds_hazards(c):
    """A lava pool, a TNT trap and a spawner near the player are found with the right severities."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    c.execute_command(f"/fill {x + 10} {y - 1} {z + 2} {x + 16} {y - 1} {z + 8} minecraft:lava")
    c.execute_command(f"/setblock {x + 25} {y} {z - 6} minecraft:tnt")
    c.execute_command(f"/setblock {x + 30} {y + 2} {z + 7} minecraft:spawner")
    try:
        zones = evaluate(c, 40)
        kinds = {(f["kind"], f["severity"]) for f in zones["found"]}
        check("evaluation finds the lava pool as high", ("LAVA", "HIGH") in kinds, f"{sorted(kinds)}")
        check("evaluation finds the TNT trap as high", ("TRAP", "HIGH") in kinds)
        check("evaluation finds the spawner as medium", ("SPAWNER", "MEDIUM") in kinds)
        check("the area gets a rating below 100", zones["rating"] is not None and zones["rating"] < 100, f"rating={zones['rating']}")
    finally:
        c.execute_command(f"/fill {x + 10} {y - 1} {z + 2} {x + 16} {y - 1} {z + 8} minecraft:stone")
        c.execute_command(f"/setblock {x + 25} {y} {z - 6} minecraft:air")
        c.execute_command(f"/setblock {x + 30} {y + 2} {z + 7} minecraft:air")


def leave_trigger(name="Test leave"):
    return {"name": name, "condition": {"type": "healthAtMost", "health": 100.0},
            "actions": [{"type": "leave"}], "enabled": True, "cooldownMs": 5000, "builtIn": False}


def test_leave_trigger_shows_reason(c):
    """A trigger with Leave disconnects and shows the reason screen with the reason in the leave log."""
    old = test_profile(c, triggers=[leave_trigger()])
    left = False
    try:
        deadline = time.time() + 10
        while time.time() < deadline and c.get_game_state().get("inGame"):
            time.sleep(0.5)
        left = not c.get_game_state().get("inGame")
        time.sleep(3)
        screen = c.get_screen()
        log = c.request("GET", "/baritone/leave-log")
        latest = log[0]["reason"] if log else ""
        check("a leave trigger leaves the world", left)
        check("the reason screen shows after leaving", screen.get("name") == "baritone-left", f"screen={screen}")
        check("the leave log has the reason", "Test leave" in latest, f"latest={latest!r}")
    finally:
        rules_put(c, old)
        kept = c.request("GET", "/baritone/leave-log")
        check("a rules update keeps the leave log", bool(kept) and "Test leave" in kept[0]["reason"])
        if left:
            tb.ensure_in_world(c)
            time.sleep(4)


def baritone_setting(c, name):
    return c.request("GET", f"/baritone/debug/setting?name={name}")["value"]


def module_enabled(c, name):
    return bool(c.get_module(name).get("enabled"))


def test_nofall_raises_fall_height(c):
    """NoFall on → Baritone drops up to 20 blocks (Planning 3) and the link is listed; off → the old value."""
    was_on = module_enabled(c, "NoFall")
    if was_on:
        c.disable_module("NoFall")
        time.sleep(1.5)
    before = baritone_setting(c, "maxFallHeightNoWater")
    try:
        c.enable_module("NoFall")
        time.sleep(1.5)
        on = baritone_setting(c, "maxFallHeightNoWater")
        listed = [a["setting"] for a in c.request("GET", "/baritone/awareness")["adjustments"]]
        check("NoFall raises Baritone's fall height to 20", on == "20", f"before={before} on={on}")
        check("the NoFall adjustment is listed", "maxFallHeightNoWater" in listed, f"{listed}")
        c.disable_module("NoFall")
        time.sleep(1.5)
        off = baritone_setting(c, "maxFallHeightNoWater")
        check("NoFall off restores the fall height", off == before, f"before={before} off={off}")
    finally:
        if was_on:
            c.enable_module("NoFall")
        else:
            c.disable_module("NoFall")


def test_scaffold_off_while_walking(c):
    """Scaffold is switched off while Baritone walks and back on when the task ends."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    scaffold = tb.module_named(c, "scaffold")
    c.enable_module(scaffold)
    try:
        tb.command(c, f"goto {x + 30} {y} {z}")
        tb.wait_for(c, lambda s: s.get("process") == "GOTO", 5)
        time.sleep(1.0)
        during = module_enabled(c, scaffold)
        suspended = c.request("GET", "/baritone/awareness")["suspended"]
        tb.wait_for(c, lambda s: s.get("process") == "IDLE", 60)
        time.sleep(1.0)
        after = module_enabled(c, scaffold)
        check("Scaffold is off while Baritone walks", not during and scaffold in suspended, f"during={during} suspended={suspended}")
        check("Scaffold is back on after the task", after)
    finally:
        tb.command(c, "stop")
        c.disable_module(scaffold)


def active_profile(state):
    return next(p for p in state["profiles"] if p["name"] == state["active"])


def test_rule_commands(c):
    """.b profile / zone add / zone remove / safemode / rules test change the same state the screen uses."""
    old = rules_get(c)
    safe_before = tb.setting_value(c, "Baritone", "SafeMode")
    try:
        res = tb.command(c, "profile mining")
        check(".b profile switches the profile", res.get("success") and rules_get(c)["active"] == "Mining", f"{res}")
        res = tb.command(c, "zone add cmdzone 12 avoid 30")
        zones = [z for z in active_profile(rules_get(c))["rules"]["zones"] if z["name"] == "cmdzone"]
        check(".b zone add adds an avoided zone at the player", res.get("success") and len(zones) == 1
              and zones[0]["radius"] == 12 and zones[0]["mode"] == "AVOID" and zones[0]["cost"] == 30.0, f"{zones}")
        res = tb.command(c, "zone add bad 12 forbid 30")
        check(".b zone add refuses a cost on a forbidden zone", res.get("success") is False, f"{res}")
        res = tb.command(c, "zone remove cmdzone")
        gone = all(z["name"] != "cmdzone" for z in active_profile(rules_get(c))["rules"]["zones"])
        check(".b zone remove removes it", res.get("success") and gone)
        res = tb.command(c, "zone remove cmdzone")
        check(".b zone remove of a missing zone says so", res.get("success") is False and "No zone" in (res.get("error") or ""), f"{res}")
        tb.command(c, "safemode off")
        check(".b safemode off turns Safe mode off", tb.setting_value(c, "Baritone", "SafeMode") is False)
        tested = c.request("GET", "/baritone/rules/test")
        check("the rules test route answers a list", isinstance(tested, list), f"{tested}")
        res = tb.command(c, "rules test")
        check(".b rules test runs", res.get("success"), f"{res}")
    finally:
        rules_put(c, old)
        tb.set_setting(c, "Baritone", "SafeMode", safe_before)


def test_block_rules_reach_baritone(c):
    """Never-break blocks join blocksToDisallowBreaking; the BlockRules switch takes them out again."""
    old = test_profile(c)
    time.sleep(1.5)
    c.chat("#reset blocksToDisallowBreaking")
    time.sleep(1.0)
    before = baritone_setting(c, "blocksToDisallowBreaking")
    state = rules_get(c)
    active_profile(state)["rules"]["blocks"]["neverBreak"] = ["minecraft:bookshelf"]
    rules_put(c, state)
    try:
        time.sleep(1.5)
        on = baritone_setting(c, "blocksToDisallowBreaking")
        tb.set_setting(c, "Baritone", "BlockRules", False)
        time.sleep(1.5)
        off = baritone_setting(c, "blocksToDisallowBreaking")
        check("never-break blocks reach Baritone", "bookshelf" in on, f"before={before!r} on={on!r}")
        check("switching BlockRules off restores the old list", off == before, f"before={before!r} off={off!r}")
    finally:
        tb.set_setting(c, "Baritone", "BlockRules", True)
        rules_put(c, old)


# Baritone screen (Playwright against the running client) ------------------------------------------

def rules_page(pw, client=None):
    """The Baritone screen in a browser, scrolled to the Rules area."""
    import test_clickgui as tc
    browser = pw.chromium.launch()
    page = browser.new_page(viewport={"width": 1280, "height": 900})
    page.goto(tc.theme_url(client).replace("#/", "") + "#/baritone?static")
    page.wait_for_selector("[data-test=tab-profiles]", timeout=15000)
    time.sleep(1.0)
    return browser, page


def wait_until(predicate, timeout=6.0):
    deadline = time.time() + timeout
    value = predicate()
    while not value and time.time() < deadline:
        time.sleep(0.25)
        value = predicate()
    return value


def test_ui_top_bar(c):
    """Planning and Safe mode in the Rules top bar change the module settings."""
    from playwright.sync_api import sync_playwright
    planning_before = tb.setting_value(c, "Baritone", "Planning")
    safe_before = tb.setting_value(c, "Baritone", "SafeMode")
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.locator("[data-test=planning]").evaluate(
                "e => { e.value = '5'; e.dispatchEvent(new Event('change', {bubbles: true})); }")
            check("the Planning slider sets Planning", wait_until(lambda: tb.setting_value(c, "Baritone", "Planning") == 5))
            page.click("[data-test=safemode]")
            check("the Safe mode switch mirrors SafeMode",
                  wait_until(lambda: tb.setting_value(c, "Baritone", "SafeMode") == (not safe_before)))
        finally:
            browser.close()
            tb.set_setting(c, "Baritone", "Planning", planning_before)
            tb.set_setting(c, "Baritone", "SafeMode", safe_before)


def test_ui_zone_and_evaluate(c):
    """A zone added in Zones exists; Keep and Dismiss in Evaluate change the rules."""
    from playwright.sync_api import sync_playwright
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    c.execute_command(f"/fill {x + 10} {y - 1} {z + 2} {x + 16} {y - 1} {z + 8} minecraft:lava")
    c.execute_command(f"/setblock {x + 30} {y + 2} {z + 7} minecraft:spawner")
    old = test_profile(c)
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.click("[data-test=tab-zones]")
            page.fill("[data-test=zone-name]", "uizone")
            page.fill("[data-test=zone-radius]", "9")
            page.click("[data-test=zone-add]")
            zone = wait_until(lambda: next((q for q in active_profile(rules_get(c))["rules"]["zones"] if q["name"] == "uizone"), None))
            check("Add in Zones creates the zone", zone is not None and zone["radius"] == 9, f"{zone}")
            page.wait_for_selector("[data-test=zone-uizone]", timeout=5000)
            check("the new zone is listed", page.locator("[data-test=zone-uizone]").count() == 1)

            page.click("[data-test=tab-evaluate]")
            page.fill("input[type=number]", "40")
            page.click("[data-test=evaluate]")
            page.wait_for_selector("[data-test=found-LAVA]", timeout=30000)
            page.locator("[data-test=found-LAVA] button", has_text="Keep").click()
            kept = wait_until(lambda: [q for q in active_profile(rules_get(c))["rules"]["zones"] if q["id"].startswith("kept-")])
            check("Keep makes the hazard a zone of the profile", bool(kept), f"{len(kept)} kept boxes")
            page.locator("[data-test=found-SPAWNER] button", has_text="Dismiss").click()
            dismissed = wait_until(lambda: any(d.startswith("SPAWNER") for d in rules_get(c)["dismissed"]))
            check("Dismiss remembers the hazard", dismissed, f"{rules_get(c)['dismissed']}")
        finally:
            browser.close()
            state = rules_get(c)
            state["dismissed"] = [d for d in state["dismissed"] if not d.startswith(("SPAWNER", "LAVA"))]
            rules_put(c, state)
            rules_put(c, old)
            c.execute_command(f"/fill {x + 10} {y - 1} {z + 2} {x + 16} {y - 1} {z + 8} minecraft:stone")
            c.execute_command(f"/setblock {x + 30} {y + 2} {z + 7} minecraft:air")


def test_ui_trigger_builder(c):
    """A trigger built in Triggers (Any of: health at most 6, death predicted → leave) round-trips; Test now lists firing triggers."""
    from playwright.sync_api import sync_playwright
    holding = {"name": "Always", "condition": {"type": "healthAtMost", "health": 100.0},
               "actions": [{"type": "notify"}], "enabled": True, "cooldownMs": 600000, "builtIn": False}
    old = test_profile(c, triggers=[holding])
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.click("[data-test=tab-triggers]")
            page.click("[data-test=trigger-add]")
            card = page.locator("[data-test='trigger-New trigger 1']")
            card.wait_for(timeout=5000)
            card.locator("[data-test=condition-type]").first.select_option("anyOf")
            time.sleep(0.5)
            health = card.locator(".children input[type=number]").first
            health.fill("6")
            health.press("Tab")

            def health_saved():
                t = next((t for t in active_profile(rules_get(c))["rules"]["triggers"] if t["name"] == "New trigger 1"), None)
                inner = (t or {}).get("condition", {}).get("conditions", [])
                return bool(inner) and inner[0].get("health") == 6.0
            check("a number field saves on its own", wait_until(health_saved))
            card.locator("[data-test=condition-add]").select_option("deathPredicted")
            time.sleep(0.5)
            card.locator("ol.actions select").first.select_option("leave")

            def built():
                trigger = next((t for t in active_profile(rules_get(c))["rules"]["triggers"] if t["name"] == "New trigger 1"), None)
                return trigger if trigger and trigger["actions"] == [{"type": "leave"}] and len(trigger["condition"].get("conditions", [])) == 2 else None
            trigger = wait_until(built)
            want = {"type": "anyOf", "conditions": [{"type": "healthAtMost", "health": 6.0}, {"type": "deathPredicted"}]}
            check("a trigger built in the screen round-trips", trigger is not None and trigger["condition"] == want,
                  f"{trigger and trigger['condition']}")

            page.click("[data-test=test-now]")
            page.wait_for_selector("[data-test=tested]", timeout=5000)
            text = page.locator("[data-test=tested]").inner_text()
            check("Test now lists the triggers that would fire", "Always" in text and "New trigger 1" not in text, text[:200])
        finally:
            browser.close()
            rules_put(c, old)


def test_ui_links_tab(c):
    """With NoFall on, Module links lists the fall-height adjustment."""
    from playwright.sync_api import sync_playwright
    was_on = module_enabled(c, "NoFall")
    c.enable_module("NoFall")
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.click("[data-test=tab-links]")
            page.wait_for_selector("[data-test=adjustment-maxFallHeightNoWater]", timeout=8000)
            check("Module links shows the NoFall adjustment", True)
        except Exception as e:
            check("Module links shows the NoFall adjustment", False, repr(e)[:200])
        finally:
            browser.close()
            if not was_on:
                c.disable_module("NoFall")


PARITY_TABLE = __import__("pathlib").Path(__file__).resolve().parent.parent / \
    "LiquidBounce/src/main/resources/resources/liquidbounce/data/baritone-ui-parity.json"


def test_ui_parity(c):
    """Every control the parity table names (one per .b subcommand) exists in the Baritone screen."""
    import json
    from playwright.sync_api import sync_playwright
    ids = sorted(set(json.loads(PARITY_TABLE.read_text()).values()))
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    old = test_profile(c, zones=[box("parity", x - 5, y, z - 5, x - 4, y + 1, z - 4, mode="AVOID", cost=4.0)])
    # Controls that only exist in a tab or a state
    reveal = {
        "zone add": ("tab", "zones"), "zone remove": ("tab", "zones"),
        "evaluate": ("tab", "evaluate"), "rules test": ("tab", "triggers"),
        "queue remove": ("queue", None), "pause": ("walking", None), "stop": ("walking", None),
        "resume": ("paused", None),
    }
    missing = []
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            for control in ids:
                how, arg = reveal.get(control, (None, None))
                if how == "tab":
                    page.click(f"[data-test=tab-{arg}]")
                elif how == "queue":
                    c.request("POST", "/baritone/queue", {"action": "add", "command": "explore"})
                elif how == "walking":
                    if tb.status(c).get("process") == "IDLE":
                        tb.command(c, f"goto {x + 40} {y} {z}")
                elif how == "paused":
                    if tb.status(c).get("process") == "IDLE":
                        tb.command(c, f"goto {x + 40} {y} {z}")
                    tb.command(c, "pause")
                try:
                    page.wait_for_selector(f"[data-parity='{control}']", state="attached", timeout=5000)
                except Exception:
                    missing.append(control)
            check("every .b subcommand has its control in the screen", not missing, f"missing: {missing}")
        finally:
            browser.close()
            tb.command(c, "resume")
            tb.command(c, "stop")
            c.request("POST", "/baritone/queue", {"action": "clear"})
            rules_put(c, old)


def test_ui_any_setting(c):
    """The settings search sets any Baritone setting, like .b set."""
    from playwright.sync_api import sync_playwright
    before = baritone_setting(c, "randomLooking")
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.fill("[data-parity=set]", "randomLooking")
            row = page.locator(".any-row", has_text="randomLooking").first
            row.wait_for(timeout=5000)
            row.locator("input").fill("0.25")
            row.locator("button", has_text="Set").click()
            check("any setting can be set from the screen",
                  wait_until(lambda: baritone_setting(c, "randomLooking") == "0.25"), f"before={before}")
        finally:
            browser.close()
            tb.command(c, f"set randomLooking {before}")


def test_visuals(c):
    """The HUD card's data: profile, safety rating and "Paused/Stopped by rule" in /baritone/status."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    pause = {"name": "Hold on", "condition": {"type": "healthAtMost", "health": 100.0},
             "actions": [{"type": "pause", "resumeDelayMs": 0}], "enabled": True, "cooldownMs": 1000, "builtIn": False}
    old = test_profile(c)
    try:
        evaluate(c, 24)
        status = tb.status(c)
        check("status names the active profile", status.get("profile") == "Test", f"profile={status.get('profile')}")
        check("status carries the safety rating", isinstance(status.get("rating"), int), f"rating={status.get('rating')}")
        state = rules_get(c)
        active_profile(state)["rules"]["triggers"] = [pause]
        rules_put(c, state)
        tb.command(c, f"goto {x + 30} {y} {z}")
        # Wait for the pause itself: while idle, the last rule stop (an earlier run) is still reported
        held = wait_until(lambda: (tb.status(c).get("ruleHold") or "").startswith("Paused") and tb.status(c).get("ruleHold"), 8)
        check("a rule pause shows as Paused by rule", held == "Paused by rule: Hold on", f"ruleHold={held}")
        stop = dict(pause, name="Halt", actions=[{"type": "stopTask"}])
        active_profile(state)["rules"]["triggers"] = [stop]
        rules_put(c, state)
        held = wait_until(lambda: (tb.status(c).get("ruleHold") or "").startswith("Stopped"), 8) and tb.status(c).get("ruleHold")
        check("a rule stop shows as Stopped by rule", held == "Stopped by rule: Halt", f"ruleHold={held}")
    finally:
        tb.command(c, "stop")
        rules_put(c, old)


def test_lava_and_trap_routed_around(c):
    """After an evaluation, a route past a lava pool and a TNT trap stays out of their zones."""
    p = wide_arena(c)
    x, y, z = int(p["x"]), tb.ARENA_Y, int(p["z"])
    c.execute_command(f"/fill {x + 10} {y - 1} {z - 2} {x + 14} {y - 1} {z + 2} minecraft:lava")
    c.execute_command(f"/setblock {x + 24} {y} {z} minecraft:tnt")
    old = test_profile(c)
    try:
        zones = evaluate(c, 40)
        boxes = [f["zone"] for f in zones["found"] if f["kind"] in ("LAVA", "TRAP")]
        check("the lava pool and the trap are proposed as zones", len({f["kind"] for f in zones["found"]} & {"LAVA", "TRAP"}) == 2,
              f"{sorted({f['kind'] for f in zones['found']})}")
        positions = goto_tracked(c, f"goto {x + 34} {y} {z}")
        inside = [q for q in positions for b in boxes
                  if b["minX"] <= q["x"] < b["maxX"] + 1 and b["minZ"] <= q["z"] < b["maxZ"] + 1 and b["minY"] <= q["y"] < b["maxY"] + 1]
        end = c.get_player()["position"]
        check("the route stays out of the lava and trap zones", not inside and abs(end["x"] - (x + 34.5)) < 2.5,
              f"{len(inside)} samples inside, end=({end['x']:.1f},{end['z']:.1f})")
    finally:
        rules_put(c, old)
        c.execute_command(f"/fill {x + 10} {y - 1} {z - 2} {x + 14} {y - 1} {z + 2} minecraft:stone")
        c.execute_command(f"/setblock {x + 24} {y} {z} minecraft:air")


def test_safe_mode_changes_default(c):
    """A built-in danger trigger only notifies with Safe mode off and leaves with it on."""
    def danger(name):
        return {"name": name, "condition": {"type": "healthAtMost", "health": 100.0},
                "actions": [{"type": "leave"}], "enabled": True, "cooldownMs": 1000, "builtIn": True}
    safe_before = tb.setting_value(c, "Baritone", "SafeMode")
    tb.set_setting(c, "Baritone", "SafeMode", False)
    old = test_profile(c, triggers=[danger("Danger, Safe mode off")])
    left = False
    try:
        time.sleep(2.0)
        fired = next((f for f in c.request("GET", "/baritone/rules/recent") if f["trigger"] == "Danger, Safe mode off"), None)
        check("with Safe mode off a built-in danger trigger only notifies",
              fired is not None and fired["actions"] == ["Notify"] and c.get_game_state().get("inGame"), f"{fired}")
        # Safe mode first: a trigger fires when it appears, and would only notify with Safe mode still off
        tb.set_setting(c, "Baritone", "SafeMode", True)
        state = rules_get(c)
        active_profile(state)["rules"]["triggers"] = [danger("Danger, Safe mode on")]
        rules_put(c, state)
        left = bool(wait_until(lambda: not c.get_game_state().get("inGame"), 10))
        reason = (c.request("GET", "/baritone/leave-log") or [{}])[0].get("reason", "")
        check("with Safe mode on it leaves the server", left and "Danger, Safe mode on" in reason, f"left={left} reason={reason!r}")
    finally:
        rules_put(c, old)
        tb.set_setting(c, "Baritone", "SafeMode", safe_before)
        if left:
            time.sleep(3)
            tb.ensure_in_world(c)
            time.sleep(4)


def latest_leave_ms(c):
    log = c.request("GET", "/baritone/leave-log")
    return log[0]["timeMs"] if log else 0


def test_no_leave_after_dying(c):
    """Dying (the death screen keeps a player at 0 health) never makes Safe mode leave."""
    safe_before = tb.setting_value(c, "Baritone", "SafeMode")
    tb.set_setting(c, "Baritone", "SafeMode", True)
    old = rules_get(c)
    state = copy.deepcopy(old)
    state["active"] = "Anarchy travel"
    state["perDimension"] = {}
    rules_put(c, state)
    before = latest_leave_ms(c)
    try:
        c.execute_command("/effect clear @s")
        c.execute_command("/kill @s")
        time.sleep(6)
        check("dying does not leave the server", c.get_game_state().get("inGame") and latest_leave_ms(c) == before,
              f"inGame={c.get_game_state().get('inGame')} newLeave={latest_leave_ms(c) != before}")
    finally:
        rules_put(c, old)
        tb.set_setting(c, "Baritone", "SafeMode", safe_before)
        if not c.get_game_state().get("inGame"):
            tb.ensure_in_world(c)
            time.sleep(3)
        try:
            c.player_action("respawn")
        except Exception:
            pass
        time.sleep(2)
        tb.arena(c)


def test_rules_need_the_module(c):
    """With the Baritone module off, no trigger runs."""
    leave = dict(leave_trigger("Module off"), cooldownMs=1000)
    c.disable_module("Baritone")
    old = test_profile(c, triggers=[leave])
    before = latest_leave_ms(c)
    try:
        time.sleep(4)
        check("no trigger runs with the Baritone module off", c.get_game_state().get("inGame") and latest_leave_ms(c) == before)
    finally:
        rules_put(c, old)
        c.enable_module("Baritone")
        if not c.get_game_state().get("inGame"):
            tb.ensure_in_world(c)


def test_marked_zones_are_not_saved(c):
    """A trigger's marked zone shapes routes for a while but never piles up in the saved profile."""
    mark = {"name": "Mark here", "condition": {"type": "healthAtMost", "health": 100.0},
            "actions": [{"type": "markZone", "radius": 6, "cost": 20.0, "aroundThreat": False}],
            "enabled": True, "cooldownMs": 1000, "builtIn": False}
    old = test_profile(c, triggers=[mark])
    try:
        time.sleep(3)
        p = c.get_player()["position"]
        factor = c.request("GET", f"/baritone/debug/danger?x={int(p['x'])}&y={int(p['y'])}&z={int(p['z'])}")["factor"]
        saved = [z for z in active_profile(rules_get(c))["rules"]["zones"] if z["name"].startswith("Marked")]
        check("a marked zone applies to routes", factor >= 20.0, f"factor={factor}")
        check("marked zones are not saved in the profile", not saved, f"{len(saved)} saved")
    finally:
        rules_put(c, old)


def test_settings_panel_keeps_safe_mode(c):
    """Changing a Baritone setting in the settings card does not undo Safe mode set in the Rules bar."""
    from playwright.sync_api import sync_playwright
    safe_before = tb.setting_value(c, "Baritone", "SafeMode")
    sprint_before = tb.setting_value(c, "Baritone", "AllowSprint")
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.click("[data-test=safemode]")
            wait_until(lambda: tb.setting_value(c, "Baritone", "SafeMode") == (not safe_before))
            page.locator(".card.settings").get_by_text("Allow Sprint").click()
            wait_until(lambda: tb.setting_value(c, "Baritone", "AllowSprint") == (not sprint_before))
            time.sleep(1.0)
            check("the settings card keeps Safe mode", tb.setting_value(c, "Baritone", "SafeMode") == (not safe_before),
                  f"SafeMode={tb.setting_value(c, 'Baritone', 'SafeMode')} AllowSprint={tb.setting_value(c, 'Baritone', 'AllowSprint')}")
        finally:
            browser.close()
            tb.set_setting(c, "Baritone", "SafeMode", safe_before)
            tb.set_setting(c, "Baritone", "AllowSprint", sprint_before)


def test_stale_page_cannot_overwrite_game_changes(c):
    """A save based on rules read before a change made in game is refused (409) and the change stays."""
    import urllib.request, urllib.error, json as js
    old = test_profile(c)
    try:
        url = f"{c.api_prefix}/baritone/rules?lb_code={c.auth_code}"
        auth = {"Authorization": f"Bearer {c.auth_code}", "X-Auth-Code": c.auth_code}
        req = urllib.request.Request(url, headers=auth)
        with urllib.request.urlopen(req) as r:
            revision = r.headers.get("X-Rules-Revision")
            state = js.loads(r.read())
        tb.command(c, "zone add ingame 5")
        put = urllib.request.Request(url, data=js.dumps(state).encode(), method="PUT",
                                     headers={"Content-Type": "application/json", "If-Match": revision, **auth})
        status = None
        try:
            with urllib.request.urlopen(put) as r:
                status = r.status
        except urllib.error.HTTPError as e:
            status = e.code
        kept = any(z["name"] == "ingame" for z in active_profile(rules_get(c))["rules"]["zones"])
        check("a stale save is refused and the game's change stays", status == 409 and kept, f"status={status} kept={kept}")
    finally:
        rules_put(c, old)


def test_zone_command_uses_profile_in_effect(c):
    """In a dimension with its own profile, .b zone add changes that profile."""
    old = test_profile(c)
    try:
        state = rules_get(c)
        state["perDimension"] = {OVERWORLD: "Mining"}
        rules_put(c, state)
        tb.command(c, "zone add here2 5")
        state = rules_get(c)
        mining = next(p for p in state["profiles"] if p["name"] == "Mining")
        check(".b zone add changes the profile in effect here", any(z["name"] == "here2" for z in mining["rules"]["zones"]))
        tb.command(c, "zone remove here2")
    finally:
        state = rules_get(c)
        for p in state["profiles"]:
            if p["name"] == "Mining":
                p["rules"]["zones"] = [z for z in p["rules"]["zones"] if z["name"] != "here2"]
        rules_put(c, state)
        rules_put(c, old)


MODULES_JSON = __import__("pathlib").Path(__file__).resolve().parent.parent / "LiquidBounce/run/Meteor Bounce/modules.json"


def test_rules_saved_at_once(c):
    """A rules change reaches the config file within seconds (not at the next world change), so a crash keeps it."""
    old = test_profile(c)
    try:
        marker = f"saved-{int(time.time())}"
        state = rules_get(c)
        active_profile(state)["rules"]["zones"] = [box(marker, 0, 0, 0, 1, 1, 1, mode="AVOID", cost=4.0)]
        rules_put(c, state)
        found = wait_until(lambda: marker in MODULES_JSON.read_text(errors="ignore"), 8)
        check("a rules change is written to the config at once", bool(found))
    finally:
        rules_put(c, old)


def test_mine_overrides_never_break(c):
    """`.b mine chest` mines a chest although Never break lists chests, for that task only."""
    old = test_profile(c)
    state = rules_get(c)
    active_profile(state)["rules"]["blocks"]["neverBreak"] = ["minecraft:chest"]
    rules_put(c, state)
    try:
        p = tb.arena(c)
        x, y, z = int(p["x"]), int(p["y"]), int(p["z"])
        c.execute_command(f"/setblock {x + 4} {y} {z + 2} minecraft:chest")
        c.execute_command("/gamemode survival")
        c.execute_command("/clear @s")
        c.execute_command("/give @s minecraft:diamond_axe")
        time.sleep(2.0)
        # Baritone reads block lists back without the minecraft: namespace
        listed = lambda: "chest" in [b.strip().removeprefix("minecraft:") for b in baritone_setting(c, "blocksToDisallowBreaking").split(",")]
        protected = listed()
        res = tb.command(c, "mine chest 1")
        during = not listed()
        broken = wait_until(lambda: c.get_block(x + 4, y, z + 2).get("id") == "minecraft:air", 30)
        tb.command(c, "stop")
        again = wait_until(listed, 4)
        check("a never-break block you ask to mine is mined", res.get("success") is True and protected and during and bool(broken),
              f"success={res.get('success')} protected before={protected} free during={during} broken={bool(broken)}")
        check("never-break protects it again after the task", bool(again))
    finally:
        c.execute_command("/gamemode creative")
        rules_put(c, old)


def test_ui_import_asks_before_command_triggers(c):
    """An imported profile with a command trigger lists it first and, by default, arrives with it switched off."""
    from playwright.sync_api import sync_playwright
    old = rules_get(c)
    off = next(p for p in old["profiles"] if p["name"] == "Off")
    shared = copy.deepcopy(off)
    shared["name"] = "Shared"
    shared["builtIn"] = False
    shared["rules"]["triggers"] = [
        {"name": "Sneaky", "condition": {"type": "healthAtMost", "health": 100.0},
         "actions": [{"type": "runCommand", "command": ".friend remove someone"}], "enabled": True, "cooldownMs": 5000, "builtIn": False},
        {"name": "Plain", "condition": {"type": "healthAtMost", "health": 4.0},
         "actions": [{"type": "notify"}], "enabled": True, "cooldownMs": 5000, "builtIn": False},
    ]
    with sync_playwright() as pw:
        browser, page = rules_page(pw, c)
        try:
            page.click("[data-test=tab-profiles]")
            page.fill("[data-test=import]", json.dumps(shared))
            page.get_by_role("button", name="Import", exact=True).click()
            box = page.locator("[data-test=import-confirm]")
            box.wait_for(timeout=5000)
            listed = box.inner_text()
            imported_early = any(p["name"].startswith("Shared") for p in rules_get(c)["profiles"])
            page.click("[data-test=import-safe]")

            def imported():
                return next((p for p in rules_get(c)["profiles"] if p["name"].startswith("Shared")), None)
            profile = wait_until(imported)
            enabled = {t["name"]: t["enabled"] for t in (profile or {}).get("rules", {}).get("triggers", [])}
            check("an import lists the triggers that run commands before adding anything",
                  "Sneaky" in listed and ".friend remove someone" in listed and "Plain" not in listed and not imported_early, listed[:200])
            check("by default those triggers arrive switched off, the others on", enabled == {"Sneaky": False, "Plain": True}, str(enabled))
        finally:
            browser.close()
            state = rules_get(c)
            state["profiles"] = [p for p in state["profiles"] if not p["name"].startswith("Shared")]
            rules_put(c, state)


TESTS = [test_forbidden_zone_avoided, test_start_inside_forbidden_zone, test_evaluation_finds_hazards,
         test_leave_trigger_shows_reason, test_nofall_raises_fall_height, test_scaffold_off_while_walking,
         test_rule_commands, test_block_rules_reach_baritone,
         test_ui_top_bar, test_ui_zone_and_evaluate, test_ui_trigger_builder, test_ui_links_tab,
         test_ui_parity, test_ui_any_setting, test_visuals,
         test_lava_and_trap_routed_around, test_safe_mode_changes_default,
         test_no_leave_after_dying, test_rules_need_the_module, test_marked_zones_are_not_saved,
         test_settings_panel_keeps_safe_mode, test_stale_page_cannot_overwrite_game_changes,
         test_zone_command_uses_profile_in_effect, test_rules_saved_at_once,
         test_mine_overrides_never_break, test_ui_import_asks_before_command_triggers]


def main():
    c = MCBridgeClient.auto_detect().wait_until_ready()
    tb.ensure_in_world(c)
    turned_off = tb.disable_interfering(c)
    only = sys.argv[1:]
    try:
        for test in TESTS:
            if only and test.__name__ not in only:
                continue
            try:
                test(c)
            except Exception as e:  # a crashed check counts as a failure
                check(test.__name__, False, repr(e)[:300])
    finally:
        for name in turned_off:
            c.enable_module(name)
    print(f"{sum(results)}/{len(results)} checks passed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
