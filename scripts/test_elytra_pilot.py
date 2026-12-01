"""In-game checks for MeteorBounce's own elytra pilot (needs the client from launch_test.sh).

Run: python3 test_elytra_pilot.py [test names...]
"""
import math
import sys
import time

from mc_bridge import MCBridgeClient
import test_baritone as tb

results = []


def check(name, ok, detail=""):
    results.append(bool(ok))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""))
    return ok


def pilot_state(c):
    return c.request("GET", "/elytra/debug/state")


def revive(c):
    """A dead (or disconnected) test player is back in the world, health and food are topped up (long runs starve
    the player otherwise), and no mobs are about: the basalt deltas spawn magma cubes and ghasts, and the forceloaded
    goal chunks keep spawning them, so unprotected flights would be hit (and a rule would leave the world)."""
    if not c.get_game_state().get("inGame"):
        safe_join(c)
    player = c.get_player()
    if player is None or player.get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(4)
    c.execute_command("/gamerule spawn_mobs false")
    c.execute_command("/execute in minecraft:the_nether run kill @e[type=!player]")
    c.execute_command("/effect give @s minecraft:instant_health 1 5 true")
    c.execute_command("/effect give @s minecraft:saturation 1 20 true")


def nether_start(c, fireworks=64, chest="minecraft:elytra", platform=2, protect=True):
    """The spawn platform of test_elytra in the Nether, an elytra worn and fireworks in the hotbar.
    Returns the goal pillar's (x, z): 300 blocks east, a netherrack pillar whose top is at y 70."""
    revive(c)
    c.execute_command("/gamemode creative")
    c.execute_command("/execute in minecraft:the_nether run tp @s 0 100 0")
    time.sleep(8)
    c.execute_command(f"/fill {-platform - 2} 98 {-platform - 2} {platform + 2} 104 {platform + 2} minecraft:air")
    c.execute_command(f"/fill {-platform} 97 {-platform} {platform} 97 {platform} minecraft:netherrack")
    c.execute_command("/tp @s 0.5 98 0.5 -90 0")
    time.sleep(1)
    c.execute_command("/effect clear @s")
    c.execute_command("/effect give @s minecraft:saturation 600 0 true")
    if protect:
        c.execute_command("/effect give @s minecraft:resistance 600 4 true")
        c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/clear @s")
    c.execute_command(f"/item replace entity @s armor.chest with {chest}")
    if fireworks:
        c.execute_command(f"/give @s minecraft:firework_rocket {fireworks}")
    c.execute_command("/gamemode survival")
    gx, gz = 300, 0
    c.execute_command(f"/forceload add {gx - 16} {gz - 16} {gx + 16} {gz + 16}")
    time.sleep(3)
    c.execute_command(f"/fill {gx - 6} 50 {gz - 6} {gx + 6} 70 {gz + 6} minecraft:netherrack")
    c.execute_command(f"/fill {gx - 6} 71 {gz - 6} {gx + 6} 95 {gz + 6} minecraft:air")
    return gx, gz


def finish(c, goal):
    gx, gz = goal
    tb.command(c, "stop")
    c.execute_command(f"/forceload remove {gx - 16} {gz - 16} {gx + 16} {gz + 16}")
    c.execute_command("/gamemode creative")
    c.execute_command("/effect clear @s")
    c.execute_command("/kill @e[type=zombie]")
    c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
    time.sleep(4)


def fly_to_pillar(c, goal, timeout=90):  # noqa: E302
    """Starts `.b elytra` to the pillar; returns (arrived, landed_status, position)."""
    res = tb.command(c, f"elytra {goal[0]} {goal[1]}")
    if not res.get("success"):
        return False, {}, None, res
    nearest, deadline = 1e9, time.time() + timeout
    while time.time() < deadline:
        p = c.get_player()["position"]
        nearest = min(nearest, math.hypot(p["x"] - goal[0], p["z"] - goal[1]))
        s = tb.status(c)
        if s.get("process") == "IDLE" and nearest < 30:
            break
        time.sleep(0.5)
    landed = tb.wait_for(c, lambda s: s.get("process") == "IDLE", 60)
    return nearest < 30, landed, c.get_player()["position"], res


def on_pillar(goal, p):
    return p is not None and abs(p["x"] - goal[0]) <= 7 and abs(p["z"] - goal[1]) <= 7 and 70 <= p["y"] <= 73


def test_pilot_owns_flight(c):
    goal = nether_start(c)
    try:
        res = tb.command(c, f"elytra {goal[0]} {goal[1]}")
        s = tb.wait_for(c, lambda s: s.get("process") == "ELYTRA" and "cruising" in (s.get("detail") or ""), 15)
        state = pilot_state(c)
        check("the pilot owns the flight", res.get("success") and "cruising" in (s.get("detail") or "")
              and state.get("phase") == "CRUISE" and state.get("baritoneElytra") is False,
              f"detail={s.get('detail')!r} state={state}")
    finally:
        finish(c, goal)


def test_flight_lands_on_pillar(c):
    goal = nether_start(c)
    try:
        arrived, landed, p, res = fly_to_pillar(c, goal)
        check("a 300-block flight arrives and lands on the pillar", arrived and landed.get("process") == "IDLE" and on_pillar(goal, p),
              f"success={res.get('success')} arrived={arrived} pos={p}")
    finally:
        finish(c, goal)


def test_killaura_does_not_take_rotations(c):
    goal = nether_start(c)
    try:
        c.execute_command("/summon minecraft:zombie 40 97 20 {NoAI:1b,PersistenceRequired:1b}")
        c.enable_module("KillAura")
        arrived, landed, p, res = fly_to_pillar(c, goal)
        check("KillAura on does not take the flight's rotations", arrived and on_pillar(goal, p), f"arrived={arrived} pos={p}")
    finally:
        c.disable_module("KillAura")
        finish(c, goal)


def test_overworld_flight_accepted(c):
    """Flight is not Nether-only (86ad8ec: Overworld, End and custom dimensions have their own profiles), so an
    Overworld start is accepted and the pilot, not Baritone's elytra, flies it."""
    revive(c)
    c.execute_command("/gamemode creative")
    c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
    time.sleep(4)
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    c.execute_command("/clear @s")
    c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
    c.execute_command("/give @s minecraft:firework_rocket 64")
    c.execute_command("/gamemode survival")
    try:
        res = tb.command(c, "elytra ~100 ~0")
        s = tb.wait_for(c, lambda s: s.get("process") == "ELYTRA", 15)
        state = pilot_state(c)
        check("an Overworld flight is accepted by the pilot", res.get("success") is True
              and res.get("error") is None and s.get("process") == "ELYTRA" and state.get("active") is True
              and state.get("baritoneElytra") is False,
              f"error={res.get('error')!r} process={s.get('process')} state={state}")
        # Accepted is not flown: wait for the pilot to really fly (not the 'cruising' text, a slow sky load delays it)
        deadline = time.time() + 20
        while time.time() < deadline:
            state = pilot_state(c) or {}
            if state.get("active") is True and (state.get("flying") is True
                                                or state.get("phase") in ("TAKEOFF", "CRUISE", "RECOVER")):
                break
            time.sleep(0.5)
        check("the pilot flies the Overworld flight", state.get("active") is True and state.get("baritoneElytra") is False
              and (state.get("flying") is True or state.get("phase") in ("TAKEOFF", "CRUISE", "RECOVER")),
              f"state={state}")
    finally:
        tb.command(c, "stop")
        tb.wait_for(c, lambda s: s.get("process") == "IDLE", 60)
        c.execute_command("/gamemode creative")
        c.execute_command("/effect clear @s")
        c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
        time.sleep(4)


def block_below(c, p):
    """What the player stands on: the blocks under the corners of its hitbox (it can stand on the edge of a block
    beside the one under its centre); lava under any corner counts, else the first solid one"""
    ids = [c.get_block(p["x"] + dx, p["y"] - 1, p["z"] + dz).get("id") for dx in (-0.29, 0.29) for dz in (-0.29, 0.29)]
    return next((i for i in ids if "lava" in i), next((i for i in ids if "air" not in i), ids[0]))


def test_ten_flights(c):
    """Without Resistance or Fire Resistance: a bump at speed or a dip into lava shows as lost health."""
    arrivals, contacts, bumps, details = 0, 0, 0, []
    for i in range(10):
        goal = nether_start(c, protect=False)
        c.execute_command("/effect give @s minecraft:instant_health 1 5 true")
        time.sleep(0.5)
        try:
            arrived, landed, p, res = fly_to_pillar(c, goal)
            state = pilot_state(c)
            health = c.get_player().get("health")
            ok = arrived and on_pillar(goal, p) and health is not None and health >= 20
            arrivals += ok
            contacts += state.get("groundContacts") or 0
            bumps += state.get("bumps") or 0
            details.append(f"{i}:{'ok' if ok else 'MISS'} contacts={state.get('groundContacts')} bumps={state.get('bumps')} health={health}")
        finally:
            finish(c, goal)
    check("ten flights across the basalt deltas arrive with zero crash landings", arrivals == 10 and contacts == 0,
          f"arrived {arrivals}/10, ground contacts {contacts}, bumps {bumps}: " + " ".join(details))


def test_stop_lands_safely(c):
    goal = nether_start(c)
    try:
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or ""), 15)
        time.sleep(5)
        health = c.get_player().get("health")
        tb.command(c, "stop")
        s = tb.wait_for(c, lambda s: s.get("process") == "IDLE", 60)
        time.sleep(1)
        p = c.get_player()
        below = block_below(c, p["position"])
        check("stop mid-flight lands on a safe spot", s.get("process") == "IDLE" and "lava" not in below
              and p.get("health") >= health and p["position"]["x"] < goal[0] - 30,
              f"pos={p['position']} below={below} health {health} -> {p.get('health')}")
    finally:
        finish(c, goal)


def test_worn_elytra_swapped(c):
    goal = nether_start(c, chest="minecraft:elytra[minecraft:damage=420]")
    try:
        c.execute_command("/give @s minecraft:elytra")
        arrived, landed, p, res = fly_to_pillar(c, goal)
        chest = next((i for i in (c.get_player_inventory() or {}).get("armor", []) if i.get("identifier") == "minecraft:elytra"), {})
        check("a worn elytra is swapped", arrived and chest.get("damage", 999) < 50, f"arrived={arrived} chest damage={chest.get('damage')}")
    finally:
        finish(c, goal)


def test_few_fireworks_land_early(c):
    # Landing back on the start platform is a fine early landing: make it big enough to stop on
    goal = nether_start(c, fireworks=4, platform=7)
    try:
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        tb.wait_for(c, lambda s: s.get("process") == "ELYTRA", 10)
        s = tb.wait_for(c, lambda s: s.get("process") == "IDLE", 120)
        time.sleep(1)
        p = c.get_player()
        below = block_below(c, p["position"])
        far = math.hypot(p["position"]["x"] - goal[0], p["position"]["z"] - goal[1])
        check("too few fireworks lands early", s.get("process") == "IDLE" and far > 30 and "lava" not in below and "air" not in below
              and p.get("actualHealth", 1) > 0, f"pos={p['position']} below={below} {far:.0f} blocks short")
    finally:
        finish(c, goal)


def test_pause_menu_holds_the_flight(c):
    """A singleplayer game paused mid-flight stops the world: the pilot must not go on deciding, or take-off jumps
    count up while nothing moves, and rockets used meanwhile all fire together when the game goes on."""
    goal = nether_start(c)
    try:
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        c.player_action("PAUSE")
        time.sleep(3)
        c.player_action("CLOSE_SCREEN")
        s = tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or "") or s.get("process") == "IDLE", 15)
        took_off = "cruising" in (s.get("detail") or "")
        before = pilot_state(c).get("fireworks")
        c.player_action("PAUSE")
        time.sleep(4)
        c.player_action("CLOSE_SCREEN")
        time.sleep(1.5)
        state = pilot_state(c)
        after = state.get("fireworks")
        check("a paused game holds the flight: it takes off afterwards, and no rockets fire together",
              took_off and state.get("active") and before is not None and after is not None and before - after <= 1,
              f"took off={took_off} status={s.get('detail')!r} fireworks {before} -> {after} active={state.get('active')}")
    finally:
        finish(c, goal)


def test_conflicting_modules_paused(c):
    """Modules that fight the flight are off while the pilot flies (ElytraFly would hold the glide still, Scaffold
    would take the rotations): switched off on the ground before the take-off, and back on when the flight ends."""
    goal = nether_start(c)
    name = tb.module_named(c, "elytrafly")
    try:
        c.enable_module(name)
        time.sleep(0.5)
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        s = tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or ""), 20)
        cruising = "cruising" in (s.get("detail") or "")
        off_during = c.get_module(name).get("enabled") is False
        tb.command(c, "stop")
        tb.wait_for(c, lambda s: s.get("process") == "IDLE", 60)
        time.sleep(1.5)
        back_on = c.get_module(name).get("enabled") is True
        check("modules that fight the flight are off while the pilot flies, and back on after",
              cruising and off_during and back_on, f"{name}: cruising={cruising} off while flying={off_during} back on={back_on}")
    finally:
        if c.get_module(name).get("enabled"):
            c.disable_module(name)
        finish(c, goal)


def pilot_rotations(c, correction, turn_speed):
    """Sets Baritone > ElytraPilot > Rotations: MovementCorrection and the Linear AngleSmooth's turn speeds"""
    speed = {"from": turn_speed, "to": turn_speed}
    c.set_module_settings("Baritone", {"name": "Baritone", "value": [{"name": "ElytraPilot", "value": [{"name": "Rotations", "value": [
        {"name": "MovementCorrection", "value": correction},
        {"name": "AngleSmooth", "active": "Linear", "choices": {"Linear": {"name": "Linear", "value": [
            {"name": "HorizontalTurnSpeed", "value": speed}, {"name": "VerticalTurnSpeed", "value": speed}]}}}]}]}]})


def test_rotation_settings_keep_the_pilot_steering(c):
    """The pilot's Rotations group offers settings that would take the glide from it: MovementCorrection Off leaves
    the glide to the camera, a slow AngleSmooth turns later than its simulations assume. It still flies and lands."""
    goal = nether_start(c)
    try:
        pilot_rotations(c, "Off", 10.0)
        # Looking away from the goal: a glide that follows the camera cannot arrive by luck
        c.execute_command("/tp @s 0.5 98 0.5 90 0")
        time.sleep(1)
        arrived, landed, p, res = fly_to_pillar(c, goal)
        check("the pilot steers and lands whatever its Rotations settings", arrived and landed.get("process") == "IDLE"
              and on_pillar(goal, p), f"arrived={arrived} pos={p}")
    finally:
        pilot_rotations(c, "ChangeLook", 180.0)
        finish(c, goal)


def test_dimension_change_ends_flight(c):
    goal = nether_start(c)
    try:
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or ""), 15)
        c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
        s = tb.wait_for(c, lambda s: s.get("process") == "IDLE", 4)
        state = pilot_state(c)
        check("a dimension change mid-flight ends the flight cleanly", s.get("process") == "IDLE" and state.get("active") is False
              and state.get("contextOpen") is False,
              f"status={s.get('process')} state={state}")
    finally:
        finish(c, goal)


def test_start_under_roof(c):
    """Under a low roof the pilot walks (Baritone) to a spot with room above, then takes off."""
    goal = nether_start(c, platform=10)
    try:
        c.execute_command("/fill -2 100 -2 2 100 2 minecraft:netherrack")
        arrived, landed, p, res = fly_to_pillar(c, goal, timeout=120)
        check("a start under a roof walks out, takes off and arrives", arrived and on_pillar(goal, p), f"arrived={arrived} pos={p}")
    finally:
        c.execute_command("/fill -2 100 -2 2 100 2 minecraft:air")
        finish(c, goal)


def test_queue_continues_after_flight(c):
    goal = nether_start(c)
    try:
        c.request("POST", "/baritone/queue", {"action": "clear"})
        # The goal is beside the pillar (z 10, the pillar ends at z 6): the flight lands at its edge, short of the goal column
        c.request("POST", "/baritone/queue", {"action": "add", "command": f"elytra {goal[0]} {goal[1] + 10}"})
        c.request("POST", "/baritone/queue", {"action": "add", "command": f"goto {goal[0]} 71 {goal[1]}"})
        c.request("POST", "/baritone/queue", {"action": "start"})
        s = tb.wait_for(c, lambda s: s["queue"].get("current") == 1, 120)
        check("a queued flight that lands hands over to the next task", s["queue"].get("current") == 1, str(s["queue"]))
        s = tb.wait_for(c, lambda s: s["queue"].get("current") is None and s.get("process") == "IDLE", 60)
    finally:
        c.request("POST", "/baritone/queue", {"action": "clear"})
        finish(c, goal)


def test_rule_pause_lands_and_resumes(c):
    import test_baritone_rules as tr
    trigger = {"name": "No totem", "condition": {"type": "totemsLeft", "atMost": 0},
               "actions": [{"type": "pause", "resumeDelayMs": 0}], "enabled": True, "cooldownMs": 1000, "builtIn": False}
    old = tr.test_profile(c, triggers=[trigger])
    goal = nether_start(c)
    try:
        c.execute_command("/give @s minecraft:totem_of_undying")
        time.sleep(4)
        tb.command(c, f"elytra {goal[0]} {goal[1]}")
        tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or ""), 15)
        time.sleep(3)
        c.execute_command("/clear @s minecraft:totem_of_undying")
        paused = tb.wait_for(c, lambda s: pilot_state(c).get("phase") == "PAUSED", 60)
        state = pilot_state(c)
        c.execute_command("/give @s minecraft:totem_of_undying")
        arrived, landed, p, _ = (False, {}, None, None)
        deadline = time.time() + 120
        while time.time() < deadline:
            p = c.get_player()["position"]
            if tb.status(c).get("process") == "IDLE" and on_pillar(goal, p):
                arrived = True
                break
            time.sleep(1)
        check("a rule's pause lands the flight and it goes on when the pause ends", state.get("phase") == "PAUSED" and arrived,
              f"phase while paused={state.get('phase')} arrived={arrived} pos={p}")
    finally:
        tr.rules_put(c, old)
        finish(c, goal)


def test_refusals(c):
    goal = nether_start(c, fireworks=0)
    try:
        c.execute_command("/item replace entity @s inventory.5 with minecraft:firework_rocket 16")
        # The client must have the slot before the command reads it
        tb.wait_for(c, lambda s: "firework_rocket" in str(c.get_player_inventory()), 5)
        res = tb.command(c, f"elytra {goal[0]} {goal[1]}")
        check("rockets only in the main inventory are refused with the reason",
              res.get("success") is False and "hotbar" in str(res.get("error")), str(res.get("error")))
        c.disable_module("Baritone")
        time.sleep(0.5)
        res = tb.command(c, f"elytra {goal[0]} {goal[1]}")
        check("with the Baritone module off the flight is refused", res.get("success") is False
              and "module is off" in str(res.get("error")), str(res.get("error")))
    finally:
        c.enable_module("Baritone")
        finish(c, goal)


def test_out_of_fireworks_over_lava(c):
    """Falling over the lava sea with one spare rocket: the pilot comes down on the island off to the side."""
    revive(c)
    c.execute_command("/gamemode creative")
    c.execute_command("/execute in minecraft:the_nether run tp @s 0 100 0")
    time.sleep(8)
    # Open air down to the lava sea around the start (earlier tests leave platforms up to 12 blocks out)
    c.execute_command("/fill -14 46 -14 14 75 14 minecraft:air")
    c.execute_command("/fill -14 76 -14 14 104 14 minecraft:air")
    c.execute_command("/fill 22 40 22 28 44 28 minecraft:netherrack")
    c.execute_command("/fill 22 45 22 28 60 28 minecraft:air")
    c.execute_command("/effect clear @s")
    c.execute_command("/clear @s")
    c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
    c.execute_command("/give @s minecraft:firework_rocket 4")
    c.execute_command("/tp @s 0.5 100 0.5 -90 0")
    c.execute_command("/gamemode survival")
    try:
        tb.command(c, "elytra 300 0")
        tb.wait_for(c, lambda s: s.get("process") == "ELYTRA", 10)
        s = tb.wait_for(c, lambda s: s.get("process") == "IDLE", 90)
        time.sleep(2)
        p = c.get_player()
        below = block_below(c, p["position"])
        check("out of fireworks over lava lands on safe ground, not in the lava", p.get("actualHealth", 0) > 0
              and "lava" not in below and "air" not in below, f"pos={p['position']} below={below} health={p.get('actualHealth')}")
    finally:
        c.execute_command("/fill 22 40 22 28 44 28 minecraft:air")
        finish(c, (300, 0))


def test_long_flight_one_search_at_a_time(c):
    goal = nether_start(c)
    try:
        tb.command(c, "elytra 2000 0")
        tb.wait_for(c, lambda s: "cruising" in (s.get("detail") or ""), 15)
        most = 0
        for _ in range(30):
            most = max(most, pilot_state(c).get("maxQueuedSearches") or 0)
            time.sleep(1)
        check("a long flight keeps route searches from piling up", most <= 2, f"most queued at once: {most}")
    finally:
        finish(c, goal)


TESTS = [test_overworld_flight_accepted, test_pilot_owns_flight, test_flight_lands_on_pillar, test_killaura_does_not_take_rotations,
         test_stop_lands_safely, test_worn_elytra_swapped, test_few_fireworks_land_early, test_dimension_change_ends_flight,
         test_start_under_roof, test_queue_continues_after_flight, test_rule_pause_lands_and_resumes, test_refusals,
         test_out_of_fireworks_over_lava, test_long_flight_one_search_at_a_time, test_pause_menu_holds_the_flight,
         test_conflicting_modules_paused, test_rotation_settings_keep_the_pilot_steering, test_ten_flights]


def safe_join(c):
    """Joins the test world and makes the player safe at once: a run that ended mid-flight over lava would
    otherwise have Safe mode (correctly) predict death and leave the server 3 seconds after joining."""
    if not c.get_game_state().get("inGame"):
        c.request("POST", "/worlds/join", {"name": tb.WORLD})
    for _ in range(300):
        if c.get_game_state().get("inGame"):
            break
        time.sleep(0.2)
    c.execute_command("/gamemode creative")
    c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
    # A run that died mid-test may have left its test profile (with a pause trigger) active
    import test_baritone_rules as tr
    state = tr.rules_get(c)
    if any(p["name"] == "Test" for p in state["profiles"]):
        state["profiles"] = [p for p in state["profiles"] if p["name"] != "Test"]
        state["active"] = "Anarchy travel"
        tr.rules_put(c, state)
    time.sleep(3)


def main():
    c = MCBridgeClient.auto_detect().wait_until_ready()
    c.timeout = 60
    safe_join(c)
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
