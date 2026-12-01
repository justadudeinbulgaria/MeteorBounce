#!/usr/bin/env python3
"""
Live In-Game Verification Suite for Smart Baritone Intelligence & Cross-Engine Integration.

Covers the Smart Baritone Intelligence milestone:
- Check 1: Baritone API availability & SmartIntelligence settings presence on module Baritone
           (AutoUpgradeGoto, ElytraMinDistance, AutoEquipElytra) and ModuleLinks -> Throwaway.
- Check 2: .b smart short-range ground pathing (~25 ~ ~0 on flat platform) — verifies SmartTravel
           picks ground walk and reaches goal cleanly.
- Check 3: Overworld ElytraPilot & .b smart long-range upgrade (300 blocks in Overworld with worn
           elytra + 64 fireworks) — verifies ElytraPilot launches in Overworld (no longer blocked
           by Nether-only check), enters ELYTRA process ("Flying"), and .b stop lands/cancels cleanly.
- Check 4: Cross-engine SmartUtility & Throwaway link awareness — clears inventory (/clear), verifies
           Baritone awareness disables allowPlace when out of throwaway blocks and restores it when
           64 cobblestone is given; enables SmartUtility (AutoTool=true) and verifies Baritone
           autoTool yields (false).
- Check 5: Wurst combat/eating module link & SmartRecovery lagback resilience — starts a goto 60 blocks
           away, triggers a small server /tp @p ~-2 ~ ~ rubberband mid-walk, and verifies Baritone
           remains healthy, replans, and completes arrival without crashing or stalling. While it walks,
           `prediction.finalInputSource` must report a FINAL_INPUT capture on every sampled tick.

Run with client running:
    python3 scripts/test_smart_baritone.py [1..5]
"""

from __future__ import annotations

import argparse
import math
import sys
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient

WORLD = "New World (1)"
ARENA_Y = 200
results: List[Tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str = "") -> bool:
    """Records and prints a single verification assertion."""
    results.append((name, bool(ok), str(detail)))
    status_tag = "PASS" if ok else "FAIL"
    detail_str = f": {detail}" if detail else ""
    print(f"[{status_tag}] {name}{detail_str}")
    return bool(ok)


# =============================================================================
# Bridge HTTP & Baritone Helpers
# =============================================================================

def status(c: MCBridgeClient) -> Dict[str, Any]:
    """Retrieves current Baritone status snapshot (/baritone/status)."""
    return c.request("GET", "/baritone/status") or {}


def command(c: MCBridgeClient, text: str) -> Dict[str, Any]:
    """Executes a Baritone command via the REST endpoint (/baritone/command)."""
    return c.request("POST", "/baritone/command", {"command": text}) or {}


def baritone_setting(c: MCBridgeClient, name: str) -> str:
    """Reads the current live string value of a Baritone setting."""
    try:
        res = c.request("GET", f"/baritone/debug/setting?name={name}")
        return str(res.get("value", ""))
    except Exception:
        return ""


def awareness(c: MCBridgeClient) -> Dict[str, Any]:
    """Reads current AwarenessService state (/baritone/awareness)."""
    try:
        return c.request("GET", "/baritone/awareness") or {}
    except Exception:
        return {}


def wait_for(
    c: MCBridgeClient,
    predicate: Callable[[Dict[str, Any]], bool],
    timeout: float = 30.0,
    interval: float = 0.25,
) -> Dict[str, Any]:
    """Polls Baritone status until predicate evaluates to True or timeout expires."""
    deadline = time.time() + timeout
    last: Dict[str, Any] = {}
    while time.time() < deadline:
        try:
            last = status(c)
            if predicate(last):
                return last
        except Exception:
            pass
        time.sleep(interval)
    return last


def wait_for_condition(
    predicate: Callable[[], bool],
    timeout: float = 10.0,
    interval: float = 0.25,
) -> bool:
    """Polls generic predicate until True or timeout expires."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            if predicate():
                return True
        except Exception:
            pass
        time.sleep(interval)
    return False


def ensure_in_world(c: MCBridgeClient, world: str = WORLD) -> None:
    """Ensures client has joined singleplayer test world."""
    if c.get_game_state().get("inGame"):
        return
    print(f"[*] Joining world '{world}'...")
    c.request("POST", "/worlds/join", {"name": world})
    for _ in range(60):
        time.sleep(1.0)
        if c.get_game_state().get("inGame"):
            time.sleep(3.0)
            return
    raise RuntimeError(f"Could not join world '{world}'")


def module_named(c: MCBridgeClient, *needles: str) -> Optional[str]:
    """Finds first registered module matching all case-insensitive needles."""
    try:
        modules = c.get_modules() or []
        for m in modules:
            name = m.get("name", "")
            clean = name.lower().replace(" ", "")
            if all(n.lower() in clean for n in needles):
                return name
    except Exception:
        pass
    return None


def find_setting_in_tree(tree: Any, setting_name: str, group_name: Optional[str] = None) -> Any:
    """Recursively searches for a setting name inside a module settings tree."""
    if isinstance(tree, list):
        for item in tree:
            val = find_setting_in_tree(item, setting_name, group_name)
            if val is not None:
                return val
        return None
    if isinstance(tree, dict):
        if group_name and tree.get("name") == group_name:
            return find_setting_in_tree(tree.get("value"), setting_name, None)
        if tree.get("name") == setting_name and "value" in tree and not isinstance(tree.get("value"), list):
            return tree.get("value")
        if "value" in tree:
            return find_setting_in_tree(tree["value"], setting_name, group_name)
    return None


def set_setting_in_tree(tree: Any, setting_name: str, new_val: Any, group_name: Optional[str] = None) -> bool:
    """Recursively updates a setting value inside a module settings tree."""
    if isinstance(tree, list):
        for item in tree:
            if set_setting_in_tree(item, setting_name, new_val, group_name):
                return True
        return False
    if isinstance(tree, dict):
        if group_name and tree.get("name") == group_name:
            return set_setting_in_tree(tree.get("value"), setting_name, new_val, None)
        if tree.get("name") == setting_name and "value" in tree and not isinstance(tree.get("value"), list):
            tree["value"] = new_val
            return True
        if "value" in tree:
            return set_setting_in_tree(tree["value"], setting_name, new_val, group_name)
    return False


def set_module_setting(c: MCBridgeClient, module: str, setting: str, new_val: Any, group: Optional[str] = None) -> bool:
    """Updates a module setting in LiquidBounce configuration."""
    try:
        tree = c.get_module_settings(module)
        if set_setting_in_tree(tree, setting, new_val, group):
            c.set_module_settings(module, tree)
            return True
    except Exception as exc:
        print(f"[-] set_module_setting({module}, {setting}) failed: {exc}")
    return False


def disable_interfering(c: MCBridgeClient) -> List[str]:
    """Disables steering, fly, and automation modules that would disrupt tests."""
    steering = (
        "scaffold", "thundercrystal", "autoanchor", "pistonaura", "killaura",
        "flight", "fly", "speed", "freecam", "holesnap", "infinityminer",
        "autowalk", "excavator", "smartutility"
    )
    disabled: List[str] = []
    try:
        for m in c.get_modules() or []:
            name = m.get("name", "")
            base = name.lower().replace(" ", "").split("-")[0]
            if m.get("enabled") and any(s == base for s in steering):
                c.disable_module(name)
                disabled.append(name)
    except Exception:
        pass
    return disabled


def arena(c: MCBridgeClient, length: int = 40) -> Dict[str, float]:
    """Constructs a clean, safe stone runway at ARENA_Y along +X. Returns start position."""
    player = c.get_player() or {}
    if player.get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(3.0)
    if c.get_screen().get("open"):
        c.close_screen()

    c.execute_command("/gamemode creative")
    c.execute_command("/gamerule spawn_mobs false")
    c.execute_command("/kill @e[type=!player]")
    c.execute_command("/effect clear @s")
    c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    c.execute_command("/effect give @s minecraft:saturation 600 0 true")

    here = (c.get_player() or {}).get("position", {"x": 0.0, "y": ARENA_Y, "z": 0.0})
    x = int(here.get("x", 0.0))
    z = int(here.get("z", 0.0))
    y = ARENA_Y

    # Platform with ample vertical clearance for both walking and Elytra takeoff
    c.execute_command(f"/fill {x - 2} {y - 1} {z - 3} {x + length + 2} {y - 1} {z + 3} minecraft:stone")
    c.execute_command(f"/fill {x - 2} {y} {z - 3} {x + length + 2} {y + 10} {z + 3} minecraft:air")
    c.execute_command(f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
    c.set_abilities(flying=False)
    time.sleep(1.5)
    return (c.get_player() or {}).get("position", {"x": float(x), "y": float(y), "z": float(z)})


# =============================================================================
# Check 1: Settings & Availability
# =============================================================================

def test_check1_settings_and_availability(c: MCBridgeClient) -> None:
    """Verifies Baritone API availability, SmartIntelligence settings, and Throwaway link."""
    print("\n--- Check 1: Baritone API & SmartIntelligence Settings ---")
    s = status(c)
    check("Baritone API available", s.get("available") is True, f"source={s.get('source')} headline={s.get('headline')}")

    tree = c.get_module_settings("Baritone") or {}

    auto_upgrade = find_setting_in_tree(tree, "AutoUpgradeGoto", "SmartIntelligence")
    check(
        "SmartIntelligence.AutoUpgradeGoto setting exists",
        auto_upgrade is not None and isinstance(auto_upgrade, bool),
        f"value={auto_upgrade}",
    )

    elytra_dist = find_setting_in_tree(tree, "ElytraMinDistance", "SmartIntelligence")
    check(
        "SmartIntelligence.ElytraMinDistance setting exists",
        elytra_dist is not None and isinstance(elytra_dist, (int, float)) and elytra_dist >= 75,
        f"value={elytra_dist}",
    )

    auto_equip = find_setting_in_tree(tree, "AutoEquipElytra", "SmartIntelligence")
    check(
        "SmartIntelligence.AutoEquipElytra setting exists",
        auto_equip is not None and isinstance(auto_equip, bool),
        f"value={auto_equip}",
    )

    throwaway_setting = find_setting_in_tree(tree, "Throwaway", "ModuleLinks")
    check(
        "ModuleLinks.Throwaway setting exists",
        throwaway_setting is not None and isinstance(throwaway_setting, bool),
        f"value={throwaway_setting}",
    )

    aw = awareness(c)
    links = aw.get("links", [])
    check(
        "AwarenessService registers 'throwaway' link",
        "throwaway" in links,
        f"registered_links={links}",
    )


# =============================================================================
# Check 2: Short-Range Ground Pathing (.b smart)
# =============================================================================

def test_check2_smart_ground_pathing(c: MCBridgeClient) -> None:
    """Verifies that .b smart ~25 ~ ~0 decides ground walk and arrives cleanly."""
    print("\n--- Check 2: .b smart Short-Range Ground Pathing ---")
    p = arena(c, length=40)
    c.execute_command("/give @s minecraft:cobblestone 64")
    time.sleep(0.5)

    command(c, "stop")
    time.sleep(0.5)

    res = command(c, "smart ~25 ~ ~0")
    check("smart short-range command accepted", res.get("success") is True, res.get("error") or "")

    # For 25 blocks (< ElytraMinDistance 200), SmartTravel picks GroundOrBoat -> GOTO process
    s = wait_for(c, lambda st: st.get("process") == "GOTO", timeout=10.0)
    check("SmartTravel engages ground walk (process GOTO)", s.get("process") == "GOTO", f"process={s.get('process')}")

    # Wait for arrival
    s = wait_for(c, lambda st: st.get("process") == "IDLE", timeout=45.0)
    end = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
    target_x = p["x"] + 25.0
    dx = abs(end["x"] - target_x)
    check(
        "smart short-range ground walk reaches goal cleanly",
        s.get("process") == "IDLE" and dx < 2.5,
        f"x: {p['x']:.1f} -> {end['x']:.1f} (target {target_x:.1f}, error={dx:.2f}m)",
    )
    command(c, "stop")


# =============================================================================
# Check 3: Overworld ElytraPilot & .b smart Long-Range Upgrade
# =============================================================================

def test_check3_overworld_elytra_pilot(c: MCBridgeClient) -> None:
    """Verifies Overworld ElytraPilot full 300m arrival onto exact target block + mid-flight stop."""
    print("\n--- Check 3: Overworld ElytraPilot & .b smart Full 300m Arrival + Stop ---")
    p = arena(c, length=35)
    c.execute_command("/clear @s")
    c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
    c.execute_command("/give @s minecraft:firework_rocket 64")
    c.execute_command("/give @s minecraft:cobblestone 64")
    c.execute_command("/gamemode survival")
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/effect give @s minecraft:saturation 600 0 true")
    time.sleep(1.0)

    start_x = int(math.floor(p["x"]))
    start_z = int(math.floor(p["z"]))
    target_x = start_x + 300
    target_y = ARENA_Y
    target_z = start_z

    c.execute_command(f"/forceload add {start_x - 16} {start_z - 16} {target_x + 32} {target_z + 16}")
    time.sleep(1.0)
    # Build a 15x15 target landing pad with a gold-block bullseye at (target_x, target_y - 1, target_z)
    c.execute_command(
        f"/fill {target_x - 7} {target_y - 1} {target_z - 7} {target_x + 7} {target_y - 1} {target_z + 7} minecraft:polished_andesite"
    )
    c.execute_command(
        f"/fill {target_x - 7} {target_y} {target_z - 7} {target_x + 7} {target_y + 12} {target_z + 7} minecraft:air"
    )
    c.execute_command(f"/setblock {target_x} {target_y - 1} {target_z} minecraft:gold_block")
    time.sleep(0.5)

    try:
        command(c, "stop")
        time.sleep(0.5)

        # Part A: Full 300m Overworld .b smart flight + landing + final-mile walk onto exact target block
        res = command(c, f"smart {target_x} {target_y} {target_z}")
        check("smart 300m command accepted", res.get("success") is True, res.get("error") or "")

        s = wait_for(
            c,
            lambda st: st.get("process") == "ELYTRA" or st.get("processLabel") == "Flying",
            timeout=15.0,
        )
        is_flying = s.get("process") == "ELYTRA" or s.get("processLabel") == "Flying"
        check(
            "Overworld ElytraPilot launches and enters ELYTRA process",
            is_flying,
            f"process={s.get('process')} label={s.get('processLabel')} headline={s.get('headline')}",
        )

        # Wait for full multi-modal trip (flight + landing + final-mile ground walk) to finish
        arrived_s = wait_for(
            c,
            lambda st: st.get("process") == "IDLE" and not (c.request("GET", "/elytra/debug/state") or {}).get("active"),
            timeout=65.0,
        )
        end_pos = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
        err_horiz = math.hypot((target_x + 0.5) - end_pos["x"], (target_z + 0.5) - end_pos["z"])
        err_y = abs(target_y - end_pos["y"])
        exact_block = (
            int(math.floor(end_pos["x"])) == target_x
            and int(round(end_pos["y"])) == target_y
            and int(math.floor(end_pos["z"])) == target_z
        )
        check(
            "smart 300m trip lands and walks onto exact target block",
            arrived_s.get("process") == "IDLE" and exact_block and err_horiz < 0.8 and err_y < 0.5,
            f"end=({end_pos['x']:.2f}, {end_pos['y']:.2f}, {end_pos['z']:.2f}) "
            f"target=({target_x + 0.5:.1f}, {target_y:.1f}, {target_z + 0.5:.1f}) err={err_horiz:.2f}m",
        )

        # Part B: Mid-flight .b stop cancellation back toward start pad
        res_back = command(c, f"elytra {start_x} {start_z}")
        check("elytra return launch accepted", res_back.get("success") is True, res_back.get("error") or "")
        wait_for(c, lambda st: st.get("process") == "ELYTRA", timeout=15.0)
        time.sleep(1.0)

        stop_res = command(c, "stop")
        stop_at = time.time()
        check("stop command accepted during flight", stop_res.get("success") is True, stop_res.get("error") or "")

        entering_land = wait_for_condition(
            lambda: (c.request("GET", "/elytra/debug/state") or {}).get("phase") == "LAND"
            or (c.request("GET", "/elytra/debug/state") or {}).get("active") is False,
            timeout=5.0,
        )
        pilot_state = c.request("GET", "/elytra/debug/state") or {}
        check(
            "ElytraPilot immediately enters safe landing phase on stop",
            entering_land,
            f"phase={pilot_state.get('phase')} landingSpot={pilot_state.get('landingSpot')}",
        )

        landed_s = wait_for(c, lambda st: st.get("process") == "IDLE", timeout=50.0)
        touched = landed_s.get("process") == "IDLE"
        detail = (f"process={landed_s.get('process')} headline={landed_s.get('headline')}"
                  f" stop->IDLE {time.time() - stop_at:.1f}s")
        if not touched:
            # Where it is stuck: in water, still gliding, or still above the spot
            pilot_end = c.request("GET", "/elytra/debug/state") or {}
            pos = (c.get_player() or {}).get("position", {})
            feet = (c.get_block(pos.get("x", 0.0), pos.get("y", 0.0), pos.get("z", 0.0)) or {}).get("id")
            detail += (
                f" phase={pilot_end.get('phase')} landingSpot={pilot_end.get('landingSpot')}"
                f" flying={pilot_end.get('flying')} feetBlock={feet} pos=({pos.get('x', 0.0):.1f},"
                f" {pos.get('y', 0.0):.1f}, {pos.get('z', 0.0):.1f})"
            )
        check("ElytraPilot completes safe Overworld touchdown and returns to IDLE", touched, detail)

    finally:
        c.execute_command(f"/forceload remove {start_x - 16} {start_z - 16} {target_x + 32} {target_z + 16}")
        c.execute_command("/gamemode creative")
        c.execute_command("/effect clear @s")
        c.execute_command("/clear @s")
        command(c, "stop")


# =============================================================================
# Check 4: Cross-Engine SmartUtility & Throwaway Link Awareness
# =============================================================================

def test_check4_smartutility_and_throwaway(c: MCBridgeClient) -> None:
    """Verifies Throwaway block link and SmartUtility autoTool yielding."""
    print("\n--- Check 4: SmartUtility & Throwaway Link Awareness ---")

    # Part A: Throwaway link awareness
    arena(c, length=20)
    c.execute_command("/clear @s")
    time.sleep(0.5)

    # Empty inventory -> hasUsableThrowaway is false -> allowPlace overridden to false
    out_of_blocks = wait_for_condition(
        lambda: baritone_setting(c, "allowPlace") == "false" or any(
            a.get("setting") == "allowPlace" and a.get("value") == "false"
            for a in awareness(c).get("adjustments", [])
        ),
        timeout=6.0,
    )
    aw = awareness(c)
    check(
        "empty inventory disables allowPlace via throwaway link",
        out_of_blocks,
        f"allowPlace={baritone_setting(c, 'allowPlace')} adjustments={aw.get('adjustments')}",
    )

    # Give throwaway blocks -> hasUsableThrowaway is true -> allowPlace restored to true
    c.execute_command("/give @s minecraft:cobblestone 64")
    restored_blocks = wait_for_condition(
        lambda: baritone_setting(c, "allowPlace") == "true" and not any(
            a.get("setting") == "allowPlace" for a in awareness(c).get("adjustments", [])
        ),
        timeout=6.0,
    )
    check(
        "giving cobblestone restores allowPlace",
        restored_blocks,
        f"allowPlace={baritone_setting(c, 'allowPlace')}",
    )

    # Part B: Cross-engine SmartUtility autoTool arbitration
    smart_util = module_named(c, "smartutility")
    if check("SmartUtility module registered", smart_util is not None, str(smart_util)):
        was_enabled = bool((c.get_module(smart_util) or {}).get("enabled", False))
        try:
            # Enable SmartUtility (with its default AutoTool=true)
            c.enable_module(smart_util)
            auto_tool_yielded = wait_for_condition(
                lambda: baritone_setting(c, "autoTool") == "false" or any(
                    a.get("setting") == "autoTool" and a.get("value") == "false"
                    for a in awareness(c).get("adjustments", [])
                ),
                timeout=6.0,
            )
            check(
                "SmartUtility causes Baritone autoTool to yield (false)",
                auto_tool_yielded,
                f"autoTool={baritone_setting(c, 'autoTool')}",
            )

            # Disable SmartUtility -> Baritone autoTool restored
            c.disable_module(smart_util)
            auto_tool_restored = wait_for_condition(
                lambda: baritone_setting(c, "autoTool") == "true",
                timeout=6.0,
            )
            check(
                "disabling SmartUtility restores Baritone autoTool",
                auto_tool_restored,
                f"autoTool={baritone_setting(c, 'autoTool')}",
            )
        finally:
            if was_enabled:
                c.enable_module(smart_util)
            else:
                c.disable_module(smart_util)


# =============================================================================
# Check 5: Wurst Combat/Eating Module Link & SmartRecovery Lagback Resilience
# =============================================================================

def test_check5_wurst_combat_and_lagback_resilience(c: MCBridgeClient) -> None:
    """Verifies Wurst module recognition and SmartRecovery lagback resilience."""
    print("\n--- Check 5: Wurst Module Link & SmartRecovery Lagback Resilience ---")

    # Part A: Wurst module recognition
    wurst_ka = module_named(c, "killaura", "wurst")
    wurst_eat = module_named(c, "autoeat", "wurst")
    check(
        "Wurst combat/eating module link integration recognized",
        wurst_ka is not None or wurst_eat is not None,
        f"killaura={wurst_ka} autoeat={wurst_eat}",
    )

    # Part B: SmartRecovery lagback resilience
    p = arena(c, length=75)
    c.execute_command("/give @s minecraft:cobblestone 64")
    time.sleep(0.5)

    command(c, "stop")
    time.sleep(0.5)

    res = command(c, "goto ~60 ~ ~0")
    check("goto 60 blocks accepted", res.get("success") is True, res.get("error") or "")

    # Wait until Baritone is walking along the platform
    s = wait_for(c, lambda st: st.get("process") == "GOTO", timeout=6.0)
    time.sleep(2.0)

    pos_during = (c.get_player() or {}).get("position", {"x": p["x"], "y": p["y"], "z": p["z"]})
    has_moved = pos_during["x"] > p["x"] + 1.0
    check("Baritone actively pathing along runway", has_moved, f"x: {p['x']:.1f} -> {pos_during['x']:.1f}")
    check_final_input_while_pathing(c)

    # Trigger a 2-block server setback (/tp @p ~-2 ~ ~): falls into SmartRecovery's 0.5..32.0m lagback range
    c.execute_command("/tp @p ~-2 ~ ~")
    time.sleep(0.6)

    # Verify Baritone remains healthy immediately post-rubberband
    post_s = status(c)
    is_healthy = post_s.get("available") is True and post_s.get("process") in ("GOTO", "IDLE")
    check(
        "Baritone remains healthy post-lagback (no crash or fatal stall)",
        is_healthy,
        f"process={post_s.get('process')} headline={post_s.get('headline')}",
    )

    # Wait for completion of the 60m trip
    final_s = wait_for(c, lambda st: st.get("process") == "IDLE", timeout=60.0)
    end = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
    target_x = p["x"] + 60.0
    dx = abs(end["x"] - target_x)
    check(
        "Baritone replans and completes arrival at goal after server lagback",
        final_s.get("process") == "IDLE" and dx < 3.0,
        f"x: {p['x']:.1f} -> {end['x']:.1f} (target {target_x:.1f}, error={dx:.2f}m)",
    )
    command(c, "stop")


def check_final_input_while_pathing(c: MCBridgeClient, samples: int = 8) -> None:
    """
    Prediction core (spec §9.1): while Baritone paths, every tick still produces a FINAL_INPUT capture
    (`prediction.finalInputSource`; this epoch's captured input from GET /tungsten/prediction/debug).
    """
    seen = []
    for _ in range(samples):
        d = c.request("GET", "/tungsten/prediction/debug") or {}
        tel = (c.request("GET", "/tungsten/status") or {}).get("prediction") or {}
        seen.append((tel.get("finalInputSource"), d.get("finalInput")))
        time.sleep(0.15)
    captured = [s for s in seen if s[0] in ("sprint-event", "network-tick") and s[1] is not None]
    moving = [s for s in captured if int(s[1].get("forward", 0)) != 0 or int(s[1].get("strafe", 0)) != 0]
    check(
        "prediction.finalInputSource reports a FINAL_INPUT capture every sampled tick while Baritone paths",
        len(captured) == len(seen) and len(moving) >= len(seen) // 2,
        f"captured={len(captured)}/{len(seen)} moving={len(moving)} sources={sorted({str(s[0]) for s in seen})}",
    )


# =============================================================================
# CLI Main
# =============================================================================

def main() -> int:
    parser = argparse.ArgumentParser(description="Live verification suite for Smart Baritone Intelligence")
    parser.add_argument("checks", nargs="*", type=int, help="Check numbers to run (1-5, defaults to all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    args = parser.parse_args()

    print("=" * 70)
    print("MeteorBounce / Frankenstein: Smart Baritone Intelligence Live Suite")
    print("=" * 70)

    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}")
        return 1

    ensure_in_world(c, world=args.world)
    disabled_mods = disable_interfering(c)
    if disabled_mods:
        print(f"[*] Temporarily disabled steering modules: {', '.join(disabled_mods)}")

    all_checks = {
        1: ("Check 1: Settings & Availability", test_check1_settings_and_availability),
        2: ("Check 2: .b smart Ground Pathing", test_check2_smart_ground_pathing),
        3: ("Check 3: Overworld ElytraPilot Upgrade", test_check3_overworld_elytra_pilot),
        4: ("Check 4: SmartUtility & Throwaway Link", test_check4_smartutility_and_throwaway),
        5: ("Check 5: Wurst Links & SmartRecovery Lagback", test_check5_wurst_combat_and_lagback_resilience),
    }

    selected = args.checks if args.checks else sorted(all_checks.keys())

    for num in selected:
        if num not in all_checks:
            print(f"[-] Unknown check number: {num}")
            continue
        title, fn = all_checks[num]
        try:
            fn(c)
        except Exception as exc:
            check(f"{title} (uncaught exception)", False, str(exc))

    total = len(results)
    passed = sum(1 for r in results if r[1])
    failed = total - passed

    print("\n" + "=" * 70)
    print(f"Summary: {passed}/{total} checks PASSED, {failed} FAILED")
    print("=" * 70)

    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
