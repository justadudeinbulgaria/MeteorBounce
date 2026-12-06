#!/usr/bin/env python3
"""
Baritone integration test for MeteorBounce.

Drives the bundled Baritone through the bridge API in a singleplayer world and checks what the
player sees: status, goto, mining with progress, pausing for KillAura and Meteor, tasks started
by Meteor and Wurst modules, the queue, conflicts and the smart layer, the High load profile, and
that native chunk packing and block scanning give exactly Baritone's own results.

Run from scripts/ with the client running (it joins a world if needed). It builds a small stone
test arena next to the player, summons zombies and switches game mode, then restores creative.
"""

import math
import sys
import time
from pathlib import Path

from mc_bridge import MCBridgeClient

WORLD = "New World (1)"
LOG = Path(__file__).resolve().parent.parent / "LiquidBounce" / "run" / "logs" / "latest.log"
results = []


def check(name: str, ok: bool, detail: str = "") -> bool:
    results.append((name, ok, detail))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""))
    return ok


def status(c: MCBridgeClient) -> dict:
    return c.request("GET", "/baritone/status")


def command(c: MCBridgeClient, text: str) -> dict:
    return c.request("POST", "/baritone/command", {"command": text})


def wait_for(c: MCBridgeClient, predicate, timeout: float, interval: float = 0.25):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = status(c)
        if predicate(last):
            return last
        time.sleep(interval)
    return last


def ensure_in_world(c: MCBridgeClient) -> None:
    if c.get_game_state().get("inGame"):
        return
    c.request("POST", "/worlds/join", {"name": WORLD})
    for _ in range(60):
        time.sleep(1)
        if c.get_game_state().get("inGame"):
            time.sleep(3)
            return
    raise RuntimeError("could not join a world")


def module_named(c: MCBridgeClient, *needles: str):
    """First module whose name contains all needles (case-insensitive)."""
    for m in c.get_modules():
        name = m["name"]
        if all(n.lower() in name.lower().replace(" ", "") for n in needles):
            return name
    return None


def setting_value(c: MCBridgeClient, module: str, setting: str):
    for value in c.get_module_settings(module)["value"]:
        if value["name"] == setting:
            return value["value"]
    return None


def set_setting(c: MCBridgeClient, module: str, setting: str, new) -> None:
    tree = c.get_module_settings(module)
    for value in tree["value"]:
        if value["name"] == setting:
            value["value"] = new
    c.set_module_settings(module, tree)


ARENA_Y = 200


def arena(c: MCBridgeClient) -> dict:
    """A 40-block stone runway along +x at y=200, clear of terrain, lava and mobs; the player is
    placed on its west end, standing still. Returns that position."""
    if c.get_player().get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(3)
    if c.get_screen().get("open"):
        c.close_screen()
    c.execute_command("/gamemode creative")
    # Every mob, not only the zombies tests spawn: a skeleton spawned at night keeps KillAura (and its pause) busy
    c.execute_command("/gamerule spawn_mobs false")
    c.execute_command("/kill @e[type=!player]")
    c.execute_command("/effect clear @s")
    # Survival steps (counted mining, AutoEat) must not kill the player: no fall, fire or hunger damage
    c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    here = c.get_player()["position"]
    x, z, y = int(here["x"]), int(here["z"]), ARENA_Y
    c.execute_command(f"/fill {x - 2} {y - 1} {z - 3} {x + 42} {y - 1} {z + 3} minecraft:stone")
    c.execute_command(f"/fill {x - 2} {y} {z - 3} {x + 42} {y + 4} {z + 3} minecraft:air")
    c.execute_command(f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
    c.set_abilities(flying=False)
    time.sleep(1.5)
    return c.get_player()["position"]


def test_status(c: MCBridgeClient) -> None:
    s = status(c)
    check("Baritone available", s.get("available") is True, f"source={s.get('source')} headline={s.get('headline')}")


def test_goto(c: MCBridgeClient) -> None:
    p = arena(c)
    res = command(c, "goto ~30 ~ ~0")
    check("goto accepted", res.get("success") is True, res.get("error") or "")
    s = wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    check("status shows the goto", s.get("process") == "GOTO" and s.get("owner") == "screen",
          f"{s.get('headline')} / {s.get('detail')} / owner={s.get('owner')}")
    check("distance and ETA reported", s.get("distance") is not None, f"distance={s.get('distance')} eta={s.get('eta')}")
    s = wait_for(c, lambda s: s.get("process") == "IDLE", 60)
    end = c.get_player()["position"]
    moved = abs(end["x"] - (p["x"] + 30)) < 2.5
    if not (s.get("process") == "IDLE" and moved):
        print("DIAG goto:", s, c.get_player()["position"])
    check("goto reached the goal", s.get("process") == "IDLE" and moved,
          f"x {p['x']:.1f} -> {end['x']:.1f} (goal {p['x'] + 30:.1f})")


def group_setting(c: MCBridgeClient, module: str, group: str, setting: str):
    for entry in c.get_module_settings(module)["value"]:
        if entry["name"] == group:
            return next((v["value"] for v in entry["value"] if v["name"] == setting), None)
    return None


def set_group_setting(c: MCBridgeClient, module: str, group: str, setting: str, new) -> None:
    tree = c.get_module_settings(module)
    for entry in tree["value"]:
        if entry["name"] == group:
            for value in entry["value"]:
                if value["name"] == setting:
                    value["value"] = new
    c.set_module_settings(module, tree)


def start_goto_beside_zombie(c: MCBridgeClient) -> tuple:
    """Runway goto with a still zombie 3 blocks ahead and 2 to the side: off the path, in KillAura range."""
    p = arena(c)
    zx, zz = p["x"] + 3, p["z"] + 2
    c.spawn_entity("minecraft:zombie", zx, p["y"], zz, "{NoAI:1b}")
    command(c, "goto ~40 ~ ~0")
    wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    return p, (zx, zz)


def zombie_health(c: MCBridgeClient, zx: float, zz: float):
    """Health of the test zombie (0 once it is gone)."""
    for e in c.get_entities(radius=64) or []:
        pos = e.get("pos") or {}
        if e.get("type") == "minecraft:zombie" and abs(pos.get("x", 1e9) - zx) < 1.5 and abs(pos.get("z", 1e9) - zz) < 1.5:
            return e.get("health")
    return 0


def test_killaura_pause(c: MCBridgeClient) -> None:
    """Without Tungsten movement (disabled here; also natives missing, a stationary interaction, Boat or
    Elytra pilot), LiquidBounce KillAura with a target pauses Baritone and releases it after the fight."""
    killaura = "KillAura"
    was = group_setting(c, "Baritone", "Tungsten", "Enabled")
    set_group_setting(c, "Baritone", "Tungsten", "Enabled", False)
    try:
        off = group_setting(c, "Baritone", "Tungsten", "Enabled")
        if not check("Tungsten disabled for the subtest", off is False, f"Baritone > Tungsten > Enabled = {off}"):
            return
        start_goto_beside_zombie(c)
        c.enable_module(killaura)
        s = wait_for(c, lambda s: killaura in s.get("pausedBy", []), 6)
        paused = killaura in s.get("pausedBy", [])
        check("KillAura pauses Baritone without Tungsten movement", paused,
              f"pausedBy={s.get('pausedBy')} detail={s.get('detail')}")
        # Bare-handed (the elytra test leaves fireworks in hand) a zombie takes about 15 s
        s = wait_for(c, lambda s: not s.get("pausedBy"), 30)
        near = [(e.get("type"), round(e.get("distance") or 0, 1)) for e in (c.get_entities(radius=10) or [])
                if e.get("type") != "minecraft:player"]
        check("Baritone resumes after the fight", paused and not s.get("pausedBy") and s.get("process") in ("GOTO", "IDLE"),
              f"pausedBeforehand={paused} pausedBy={s.get('pausedBy')} process={s.get('process')} near={near}")
    finally:
        c.disable_module(killaura)
        command(c, "stop")
        c.execute_command("/kill @e[type=zombie]")
        set_group_setting(c, "Baritone", "Tungsten", "Enabled", True if was is None else was)


def test_killaura_tungsten_strafe(c: MCBridgeClient) -> None:
    """While Tungsten drives ground movement, KillAura is CAMERA_LOCK_STRAFE: Baritone is NOT paused, the
    goto keeps walking with the camera yaw locked and KillAura fights on the move."""
    killaura = "KillAura"
    if not (c.request("GET", "/tungsten/status") or {}).get("available"):
        print("[SKIP] KillAura Tungsten strafe: Tungsten natives are not available")
        return
    was = group_setting(c, "Baritone", "Tungsten", "Enabled")
    if was is not True:
        set_group_setting(c, "Baritone", "Tungsten", "Enabled", True)
    try:
        p, (zx, zz) = start_goto_beside_zombie(c)
        spawned = zombie_health(c, zx, zz)
        c.enable_module(killaura)
        start_x = c.get_player()["position"]["x"]
        paused, processes, modes = [], set(), set()
        deadline = time.time() + 2.5
        while time.time() < deadline:
            s = status(c)
            paused += s.get("pausedBy") or []
            processes.add(s.get("process"))
            modes.add((c.request("GET", "/tungsten/status") or {}).get("activeMode"))
            time.sleep(0.2)
        end_x = c.get_player()["position"]["x"]
        health = zombie_health(c, zx, zz)
        check("KillAura engages the target during the Tungsten goto", bool(spawned) and health is not None and health < spawned,
              f"zombie health {spawned} -> {health}")
        check("KillAura does not pause Baritone while Tungsten owns movement",
              killaura not in paused and processes <= {"GOTO", "IDLE"},
              f"pausedBy seen={sorted(set(paused))} process={sorted(map(str, processes))} tungsten={sorted(map(str, modes))}")
        check("Goto keeps moving during the fight", end_x - start_x > 2.0, f"x {start_x:.1f} -> {end_x:.1f}")
    finally:
        c.disable_module(killaura)
        command(c, "stop")
        c.execute_command("/kill @e[type=zombie]")
        if was is not None and was is not True:
            set_group_setting(c, "Baritone", "Tungsten", "Enabled", was)


def test_meteor_pause(c: MCBridgeClient) -> None:
    """Meteor modules pause Baritone through Meteor's own path manager; the status must say so."""
    autoeat = module_named(c, "autoeat", "meteor")
    if not check("Meteor AutoEat exists", autoeat is not None, str(autoeat)):
        return
    arena(c)
    c.execute_command("/gamemode survival")
    c.execute_command("/clear @s")
    c.execute_command("/give @s minecraft:cooked_beef 16")
    c.execute_command("/effect give @s minecraft:hunger 20 255 true")  # resistance from arena() blocks starvation
    time.sleep(4)  # hunger drains the food bar below AutoEat's threshold
    command(c, "goto ~40 ~ ~0")
    wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    c.enable_module(autoeat)
    s = wait_for(c, lambda s: "Meteor" in s.get("pausedBy", []), 10)
    check("Meteor AutoEat pause shows in the status", "Meteor" in s.get("pausedBy", []),
          f"pausedBy={s.get('pausedBy')} detail={s.get('detail')}")
    c.disable_module(autoeat)
    c.execute_command("/effect clear @s minecraft:hunger")
    command(c, "stop")
    c.execute_command("/gamemode creative")


def test_mine(c: MCBridgeClient) -> None:
    p = arena(c)
    x, y, z = math.floor(p["x"]), int(p["y"]), math.floor(p["z"])
    # The coal must lie in the player's own chunk: Baritone's scan takes the first 64 matches in chunk order before
    # sorting by distance, so natural coal under the player's chunk hides ore placed one chunk over
    while (x & 15) > 5:
        x += 1
    dz = next(d for d in (2, -2, 1, -1, 3, -3) if (z + d) >> 4 == z >> 4)
    c.execute_command(f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
    time.sleep(0.5)
    for dx in (4, 6, 8):
        c.execute_command(f"/setblock {x + dx} {y} {z + dz} minecraft:coal_ore")
    c.execute_command("/gamemode survival")
    c.execute_command("/clear @s")
    c.execute_command("/give @s minecraft:diamond_pickaxe")
    time.sleep(0.5)
    res = command(c, "mine coal_ore 3")
    check("mine accepted", res.get("success") is True, res.get("error") or "")
    s = wait_for(c, lambda s: s.get("process") == "MINE", 5)
    check("status shows mining with a target", s.get("process") == "MINE" and s.get("progressTotal") == 3, s.get("headline"))
    s = wait_for(c, lambda s: s.get("process") == "IDLE", 60)
    inv = c.get_player_inventory() or {}
    coal = sum(i.get("count", 0) for i in inv.get("main", []) if i.get("identifier") == "minecraft:coal")
    check("mine stops after 3 coal", s.get("process") == "IDLE" and coal >= 3,
          f"coal={coal} last={s.get('headline')} failure={s.get('lastFailure')}")
    c.execute_command("/gamemode creative")


def test_meteor_and_wurst(c: MCBridgeClient) -> None:
    arena(c)
    miner = module_named(c, "infinityminer", "meteor")
    if check("Meteor InfinityMiner exists", miner is not None, str(miner)):
        # InfinityMiner needs a Mending pickaxe and something to mine
        c.execute_command('/give @s minecraft:diamond_pickaxe[enchantments={"minecraft:mending":1}]')
        p = c.get_player()["position"]
        for dx in (5, 7, 9):
            c.execute_command(f"/setblock {int(p['x']) + dx} {int(p['y'])} {int(p['z']) - 2} minecraft:diamond_ore")
        time.sleep(0.5)
        c.enable_module(miner)
        s = wait_for(c, lambda s: s.get("process") not in ("IDLE", None), 8)
        check("InfinityMiner drives Baritone", s.get("process") != "IDLE" and s.get("owner") == "Meteor InfinityMiner",
              f"process={s.get('process')} owner={s.get('owner')} headline={s.get('headline')}")
        # Review focus: the user takes over while a Meteor module drives Baritone
        command(c, "goto ~5 ~ ~0")
        s = wait_for(c, lambda s: s.get("owner") == "screen", 5)
        mod = c.get_module(miner)
        check("user command takes over from InfinityMiner", s.get("owner") == "screen" and not mod.get("enabled"),
              f"owner={s.get('owner')} process={s.get('process')} InfinityMiner enabled={mod.get('enabled')}")
        c.disable_module(miner)
        command(c, "stop")

    runner = module_named(c, "lootrunner")
    if check("Wurst LootRunner exists", runner is not None, str(runner)):
        log = LOG.read_text(errors="replace") if LOG.exists() else ""
        before = log.count("Baritone API not found")
        c.enable_module(runner)
        time.sleep(2)
        c.disable_module(runner)
        command(c, "stop")
        log = LOG.read_text(errors="replace") if LOG.exists() else ""
        # LootRunner may still stop for its own reasons (no loot targets set up); it must not miss Baritone
        check("LootRunner finds Baritone", log.count("Baritone API not found") == before,
              "no 'Baritone API not found' in the log")


def test_queue(c: MCBridgeClient) -> None:
    p = arena(c)
    c.request("POST", "/baritone/queue", {"action": "clear"})
    c.request("POST", "/baritone/queue", {"action": "add", "command": f"goto {int(p['x']) + 10} {int(p['y'])} {int(p['z'])}"})
    c.request("POST", "/baritone/queue", {"action": "add", "command": f"goto {int(p['x']) + 20} {int(p['y'])} {int(p['z'])}"})
    q = c.request("POST", "/baritone/queue", {"action": "start"})
    check("queue started", q.get("current") == 0, str(q))
    s = wait_for(c, lambda s: s["queue"].get("current") == 1, 40)
    check("queue moved to the second task", s["queue"].get("current") == 1, str(s["queue"]))
    s = wait_for(c, lambda s: s["queue"].get("current") is None and s.get("process") == "IDLE", 40)
    end = c.get_player()["position"]
    check("queue finished at the last goal", abs(end["x"] - (int(p["x"]) + 20.5)) < 2.5, f"x={end['x']:.1f}")
    c.request("POST", "/baritone/queue", {"action": "clear"})


def test_smart_layer(c: MCBridgeClient) -> None:
    """While Baritone walks, the smart layer reports PATHING and a movement module raises a conflict."""
    arena(c)
    command(c, "goto ~40 ~ ~0")
    wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    time.sleep(0.5)
    smart = c.get_bridge_status().get("smart", {})
    check("smart activity is PATHING", smart.get("activity") == "PATHING", str(smart.get("activity")))
    c.enable_module("Speed")
    time.sleep(1)
    conflicts = c.get_bridge_status().get("smart", {}).get("conflicts", [])
    c.disable_module("Speed")
    command(c, "stop")
    check("Baritone + Speed conflict reported", any("Baritone" in x.get("modules", []) for x in conflicts), str(conflicts))


def test_load_profile(c: MCBridgeClient) -> None:
    # Other scripts may leave High load on (the HIGH_PERFORMANCE preset selects it): start from Default
    set_setting(c, "Baritone", "LoadProfile", "Default")
    time.sleep(1.5)
    before = setting_value(c, "Baritone", "PrimaryTimeout")
    set_setting(c, "Baritone", "LoadProfile", "HighLoad")
    time.sleep(1.5)
    high = setting_value(c, "Baritone", "PrimaryTimeout")
    set_setting(c, "Baritone", "LoadProfile", "Default")
    time.sleep(1.5)
    after = setting_value(c, "Baritone", "PrimaryTimeout")
    check("High load applies and Default restores", high == 250 and after == before, f"{before} -> {high} -> {after}")


def disable_interfering(c: MCBridgeClient) -> list:
    """Modules left on in the test world that steer or rotate the player (they would pause or fight
    Baritone). Disabled for the run and returned so they can be turned back on."""
    steering = ("scaffold", "thundercrystal", "autoanchor", "pistonaura", "killaura", "flight", "fly", "speed",
                "freecam", "holesnap", "infinityminer", "autowalk", "excavator")
    names = [m["name"] for m in c.get_modules()
             if m.get("enabled") and any(s == m["name"].lower().replace(" ", "").split("-")[0] for s in steering)]
    for name in names:
        c.disable_module(name)
    return names


def test_settings_from_ui(c: MCBridgeClient) -> None:
    """A mirrored setting changed through the ClickGUI's settings route reaches Baritone (it would snap
    back on the next once-a-second re-read otherwise)."""
    set_setting(c, "Baritone", "AllowBreak", False)
    time.sleep(2.5)
    after = setting_value(c, "Baritone", "AllowBreak")
    set_setting(c, "Baritone", "AllowBreak", True)
    time.sleep(1.5)
    check("ClickGUI change of a Baritone setting sticks", after is False and setting_value(c, "Baritone", "AllowBreak") is True,
          f"after setting false: {after}")


def test_command_errors(c: MCBridgeClient) -> None:
    res = command(c, "mine notablock 3")
    check("bad block reports the reason", res.get("success") is False and "unknown block" in (res.get("error") or ""),
          str(res.get("error")))
    res = command(c, "follow NobodyByThatName")
    check("missing player reports the reason", "no player named" in (res.get("error") or ""), str(res.get("error")))


def test_failed_command_keeps_queue(c: MCBridgeClient) -> None:
    """A refused command while a queued goto runs must not mark that goto failed or stop the queue."""
    p = arena(c)
    x, y, z = int(p["x"]), int(p["y"]), int(p["z"])
    c.request("POST", "/baritone/queue", {"action": "clear"})
    c.request("POST", "/baritone/queue", {"action": "add", "command": f"goto {x + 15} {y} {z}"})
    c.request("POST", "/baritone/queue", {"action": "add", "command": f"goto {x + 25} {y} {z}"})
    c.request("POST", "/baritone/queue", {"action": "start"})
    time.sleep(0.8)
    command(c, "mine notablock")
    s = wait_for(c, lambda s: s["queue"].get("current") is None and s.get("process") == "IDLE", 40)
    end = c.get_player()["position"]
    check("queue survives a refused command", abs(end["x"] - (x + 25.5)) < 2.5, f"x={end['x']:.1f} goal {x + 25.5}")
    c.request("POST", "/baritone/queue", {"action": "clear"})


def test_dimension_change(c: MCBridgeClient) -> None:
    """Changing dimension ends the task; it must not come back as a new, unattributed task."""
    arena(c)
    command(c, "goto ~40 ~ ~0")
    wait_for(c, lambda s: s.get("process") == "GOTO", 5)
    c.execute_command("/execute in minecraft:the_nether run tp @s 0 100 0")
    time.sleep(4)
    s = status(c)
    check("dimension change stops Baritone", s.get("process") == "IDLE", f"{s.get('headline')} owner={s.get('owner')}")
    c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
    time.sleep(4)


def test_elytra(c: MCBridgeClient) -> None:
    """Baritone's elytra autopilot on MeteorBounce's own pathfinder (nether-pathfinder is not shipped):
    a 300-block nether flight reaches the goal. Landing afterwards depends on the terrain (over the
    lava sea Baritone circles, by design), so only arrival is checked."""
    import math
    c.execute_command("/gamemode creative")
    c.execute_command("/execute in minecraft:the_nether run tp @s 0 100 0")
    time.sleep(8)
    c.execute_command("/fill -4 98 -4 4 104 4 minecraft:air")
    c.execute_command("/fill -2 97 -2 2 97 2 minecraft:netherrack")
    c.execute_command("/tp @s 0.5 98 0.5")
    time.sleep(1)
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/clear @s")
    c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
    c.execute_command("/give @s minecraft:firework_rocket 64")
    c.execute_command("/gamemode survival")
    command(c, "set elytraTermsAccepted true")
    command(c, "set elytraAutoJump true")
    start = c.get_player()["position"]
    goal = (start["x"] + 300, start["z"])
    # Baritone flies x/z goals at y 64: put that inside a netherrack pillar, which it must land on top of
    gx, gz = int(goal[0]), int(goal[1])
    c.execute_command(f"/forceload add {gx - 16} {gz - 16} {gx + 16} {gz + 16}")
    time.sleep(3)
    c.execute_command(f"/fill {gx - 6} 50 {gz - 6} {gx + 6} 70 {gz + 6} minecraft:netherrack")
    c.execute_command(f"/fill {gx - 6} 71 {gz - 6} {gx + 6} 95 {gz + 6} minecraft:air")
    res = command(c, "elytra ~300 ~0")
    check("elytra flight accepted", res.get("success") is True, res.get("error") or "")
    s = wait_for(c, lambda s: s.get("process") == "ELYTRA", 10)
    check("status shows the flight", s.get("process") == "ELYTRA", s.get("headline"))
    arrived, nearest, deadline = False, 1e9, time.time() + 90
    while time.time() < deadline:
        p = c.get_player()["position"]
        nearest = min(nearest, math.hypot(p["x"] - goal[0], p["z"] - goal[1]))
        if nearest < 30:
            arrived = True
            break
        time.sleep(1)
    check("elytra flight reaches the goal", arrived, f"closest {nearest:.0f} blocks")
    # With the goal inside the pillar the route still completes, so Baritone lands on top of it
    landed = wait_for(c, lambda s: s.get("process") == "IDLE", 60)
    p = c.get_player()["position"]
    on_pillar = abs(p["x"] - gx) <= 7 and abs(p["z"] - gz) <= 7 and 70 <= p["y"] <= 73
    check("elytra flight lands on the goal's pillar", landed.get("process") == "IDLE" and on_pillar,
          f"process={landed.get('process')} pos=({p['x']:.0f},{p['y']:.0f},{p['z']:.0f})")
    c.execute_command(f"/forceload remove {gx - 16} {gz - 16} {gx + 16} {gz + 16}")
    command(c, "stop")
    c.execute_command("/gamemode creative")
    c.execute_command("/effect clear @s")
    c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
    time.sleep(4)


def test_native_equivalence(c: MCBridgeClient) -> None:
    """Native chunk packing and block scanning must give exactly Baritone's own results."""
    pack = c.request("GET", "/baritone/debug/pack-compare", params={"radius": "4", "bench": "true"})
    check("native chunk packing matches Baritone", pack.get("chunks", 0) > 0 and not pack.get("mismatches"),
          f"{pack.get('chunks')} chunks, mismatches={pack.get('mismatches')[:3]}, "
          f"java {pack.get('javaMicrosPerChunk', 0):.0f} us vs native {pack.get('nativeMicrosPerChunk', 0):.0f} us per chunk")
    check("chunks are cached natively during play", pack.get("liveNativePacks", 0) > 0,
          f"liveNativePacks={pack.get('liveNativePacks')}")
    for block in ("stone", "diamond_ore", "chest", "water"):
        scan = c.request("GET", "/baritone/debug/scan-compare", params={"block": block, "radius": "4"})
        check(f"native scan matches Baritone ({block})", scan.get("identical") is True,
              f"{scan.get('hits')} hits {scan.get('firstDifference') or ''}")


def main() -> int:
    c = MCBridgeClient.auto_detect().wait_until_ready()
    ensure_in_world(c)
    restore = disable_interfering(c)
    if restore:
        print(f"[*] Disabled for the test: {', '.join(restore)}")
    if c.get_screen().get("open"):
        c.close_screen()
    c.enable_module("Baritone")
    if c.get_game_state().get("dimension") != "minecraft:overworld":
        c.execute_command("/execute in minecraft:overworld run tp @s 0 200 0")
        time.sleep(4)
    # A Zones=off leaked by another script hides a stall before an avoid zone: every test here runs with it on
    zones_were = setting_value(c, "Baritone", "Zones")
    if zones_were is not True:
        set_setting(c, "Baritone", "Zones", True)
        print(f"[*] Baritone > Zones was {zones_were!r}; switched on for the test")
    check("Baritone > Zones is on", setting_value(c, "Baritone", "Zones") is True,
          f"was {zones_were!r}, now {setting_value(c, 'Baritone', 'Zones')!r}")
    for test in (test_status, test_goto, test_killaura_pause, test_killaura_tungsten_strafe,
                 test_meteor_pause, test_mine, test_queue, test_meteor_and_wurst,
                 test_smart_layer, test_load_profile, test_settings_from_ui, test_command_errors,
                 test_failed_command_keeps_queue, test_dimension_change, test_elytra, test_native_equivalence):
        try:
            test(c)
        except Exception as e:  # keep going: one broken step should not hide the others
            check(test.__name__, False, f"error: {e}")
    c.execute_command("/gamemode creative")
    for name in restore:
        c.enable_module(name)
    passed = sum(1 for _, ok, _ in results if ok)
    print(f"\n{passed}/{len(results)} checks passed")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
