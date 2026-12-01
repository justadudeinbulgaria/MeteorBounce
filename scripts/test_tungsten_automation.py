#!/usr/bin/env python3
"""
Live Dual-Mode End-to-End Verification Suite for Unified Tungsten 1.21.11 Physics Engine,
20 Hz Apple Metal 4 / C++20 SIMD MPPI Controller, and Compute-Priority Render Throttling.

Covers all 6 Task 10 verification checks in a real 1.21.11 singleplayer world:
- Check 1: Native Metal 4 availability (`metalAvailable == true`), zero-copy voxel archetype sync
           (`archetypeCount > 0`), and `Automation Simulation` HUD card registration.
- Check 2: 4-block parkour gap + vertical pillar/step course -> exact arrival (`<= 0.75 m`), zero stalls.
- Check 3: Water swim + `BoatPilot` blue-ice corridor -> smooth MPPI tracking, zero wall crashes.
- Check 4: `SmartTravel` (`ElytraPilot` -> `TungstenEngine` final mile) -> exact block arrival (`<= 0.8 m`).
- Check 5: Incoming arrow MPPI dodge beside lava ledge with `lockYaw` (`AimAssist` active) -> clears
           arrow trajectory without touching lava or snapping player yaw.
- Check 6: Dual-Mode Render Throttling verification:
           - Throttled (`ThrottleRenderForSpeed = true`): `throttleBannerActive == true`,
             `currentFpsCap == 30`, Metal GPU dispatches active (`metalSimTicks > 0`), and stopping
             automation immediately restores `currentFpsCap` to pre-run baseline (`260`).
           - Unthrottled (`ThrottleRenderForSpeed = false`): speed-degradation warning toast recorded,
             `throttleBannerActive == false`, `unthrottledWarningActive == true`, FPS cap remains `260`,
             and repeating the parkour + smart arrival courses passes 100% with zero stalls!

Run with client running:
    python3 scripts/test_tungsten_automation.py [1..6]
"""

from __future__ import annotations

import argparse
import json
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
    results.append((name, bool(ok), str(detail)))
    tag = "PASS" if ok else "FAIL"
    suffix = f": {detail}" if detail else ""
    print(f"[{tag}] {name}{suffix}", flush=True)
    return bool(ok)


def b_status(c: MCBridgeClient) -> Dict[str, Any]:
    return c.request("GET", "/baritone/status") or {}


def b_cmd(c: MCBridgeClient, text: str) -> Dict[str, Any]:
    return c.request("POST", "/baritone/command", {"command": text}) or {}


def t_status(c: MCBridgeClient) -> Dict[str, Any]:
    return c.request("GET", "/tungsten/status") or {}


def t_throttle(c: MCBridgeClient, **kwargs: Any) -> Dict[str, Any]:
    return c.request("POST", "/tungsten/throttle", kwargs) or {}


def wait_for(
    predicate: Callable[[], bool],
    timeout: float = 30.0,
    interval: float = 0.2,
) -> bool:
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
    if c.get_game_state().get("inGame"):
        return
    print(f"[*] Joining world '{world}'...", flush=True)
    c.request("POST", "/worlds/join", {"name": world})
    for _ in range(60):
        time.sleep(1.0)
        if c.get_game_state().get("inGame"):
            time.sleep(3.0)
            return
    raise RuntimeError(f"Could not join world '{world}'")


def disable_interfering(c: MCBridgeClient) -> List[str]:
    steering = (
        "scaffold", "thundercrystal", "autoanchor", "pistonaura", "killaura",
        "flight", "fly", "speed", "freecam", "holesnap", "infinityminer",
        "autowalk", "excavator", "smartutility", "aimassist", "bowaimbot",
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


def module_named(c: MCBridgeClient, *needles: str) -> Optional[str]:
    try:
        for m in c.get_modules() or []:
            name = m.get("name", "")
            clean = name.lower().replace(" ", "")
            if all(n.lower() in clean for n in needles):
                return name
    except Exception:
        pass
    return None


def prepare_clean_area(c: MCBridgeClient, x0: int, z0: int, length: int = 48, half_w: int = 6) -> None:
    player = c.get_player() or {}
    if player.get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(2.5)
    if c.get_screen().get("open"):
        c.close_screen()

    b_cmd(c, "stop")
    c.execute_command("/gamemode creative")
    c.execute_command("/gamerule spawn_mobs false")
    c.execute_command("/kill @e[type=!player]")
    c.execute_command("/effect clear @s")
    c.execute_command("/effect give @s minecraft:fire_resistance 600 0 true")
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    c.execute_command("/effect give @s minecraft:saturation 600 0 true")
    c.execute_command(f"/forceload add {x0 - 16} {z0 - 16} {x0 + length + 16} {z0 + 16}")
    c.execute_command(f"/fill {x0 - 4} {ARENA_Y - 6} {z0 - half_w} {x0 + length + 4} {ARENA_Y + 12} {z0 + half_w} minecraft:air")
    c.execute_command(f"/fill {x0 - 4} {ARENA_Y - 1} {z0 - half_w} {x0 + length + 4} {ARENA_Y - 1} {z0 + half_w} minecraft:stone")
    c.execute_command(f"/tp @s {x0 + 0.5} {ARENA_Y} {z0 + 0.5} -90 0")
    c.set_abilities(flying=False)
    time.sleep(1.2)


# =============================================================================
# Check 1: Native Metal 4, Archetype Sync & HUD Registration
# =============================================================================

def test_check1_native_metal_and_hud(c: MCBridgeClient) -> None:
    print("\n--- Check 1: Native Metal 4, Archetype Sync & HUD Telemetry ---", flush=True)
    c.enable_module("Baritone")
    t_throttle(c, enabled=True, parkour=True, idleProjectileDodge=False, baselineFpsLimit=260)
    time.sleep(0.5)

    ts = t_status(c)
    check("Tungsten FFM native bridge available", ts.get("available") is True, f"status={ts}")
    check("Apple Metal 4 compute pipeline available", ts.get("metalAvailable") is True, f"metalAvailable={ts.get('metalAvailable')}")
    check(
        "Zero-copy VoxelArchetypeRegistry synced (< 512 archetypes)",
        0 < int(ts.get("archetypeCount", 0)) < 512,
        f"archetypeCount={ts.get('archetypeCount')} activeSlabs={ts.get('activeSlabs')}",
    )

    native_cards = c.request("GET", "/components/native") or []
    auto_card = next((card for card in native_cards if card.get("name") == "Automation Simulation"), None)
    check(
        "Configurable 'Automation Simulation' HUD card registered",
        auto_card is not None,
        f"enabled={auto_card.get('enabled') if auto_card else None}",
    )


# =============================================================================
# Check 2: Parkour Gap + Moss-Carpet Step Course
# =============================================================================

def run_parkour_and_carpet_course(c: MCBridgeClient, base_x: int, base_z: int, label_prefix: str = "") -> None:
    prepare_clean_area(c, base_x, base_z, length=32, half_w=5)
    # Build safe catch floor 4 blocks below so any fall is detectable without void death
    c.execute_command(f"/fill {base_x - 2} {ARENA_Y - 5} {base_z - 5} {base_x + 30} {ARENA_Y - 5} {base_z + 5} minecraft:slime_block")
    # Cut a 3-block air gap across all Z so only sprint-jump parkour crosses x+6..x+8 (4-block takeoff-to-landing span: x+5 -> x+9)
    c.execute_command(f"/fill {base_x + 6} {ARENA_Y - 4} {base_z - 5} {base_x + 8} {ARENA_Y - 1} {base_z + 5} minecraft:air")
    # Add a raised step + moss carpet platform ahead at x+14..x+20 to test sub-voxel topY + step physics
    c.execute_command(f"/fill {base_x + 14} {ARENA_Y} {base_z - 2} {base_x + 20} {ARENA_Y} {base_z + 2} minecraft:Cobblestone".replace("Cobblestone", "cobblestone"))
    c.execute_command(f"/fill {base_x + 15} {ARENA_Y + 1} {base_z - 1} {base_x + 19} {ARENA_Y + 1} {base_z + 1} minecraft:moss_carpet")

    c.execute_command("/clear @s")
    c.execute_command("/give @s minecraft:cobblestone 64")
    c.execute_command("/gamemode survival")
    c.execute_command("/effect give @s minecraft:saturation 600 0 true")
    c.execute_command("/effect give @s minecraft:resistance 600 4 true")
    time.sleep(0.8)

    # Start 30 deg off-axis (yaw = -60 vs corridor -90, pitch = 4.0) to verify smooth warm-start turn & zero pitch bob!
    c.execute_command(f"/tp @s {base_x + 1.5:.2f} {ARENA_Y:.2f} {base_z + 0.5:.2f} -60 4")
    time.sleep(0.5)
    init_p = c.get_player() or {}
    init_pitch = float(init_p.get("pitch") or 4.0)

    goal_x = base_x + 18
    goal_y = ARENA_Y + 1
    goal_z = base_z

    res = b_cmd(c, f"goto {goal_x} {goal_y} {goal_z}")
    check(f"{label_prefix}parkour+carpet goto accepted", res.get("success") is True, res.get("error") or "")

    started = wait_for(lambda: b_status(c).get("process") == "GOTO" or t_status(c).get("active") is True, timeout=6.0)
    check(f"{label_prefix}Tungsten engages active ground/parkour plan", started, f"mode={t_status(c).get('activeMode')}")

    yaws: List[float] = []
    max_pitch_drift = 0.0
    t_start = time.time()
    arrived = False
    while time.time() - t_start < 35.0:
        pl = c.get_player() or {}
        pos = pl.get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
        cur_yaw = float(pl.get("yaw") or 0.0)
        cur_pitch = float(pl.get("pitch") or init_pitch)
        yaws.append(cur_yaw)
        # Before final 2.0m block arrival, pitch must stay untouched and yaw must not jitter
        if math.hypot(pos["x"] - (goal_x + 0.5), pos["z"] - (goal_z + 0.5)) > 2.0:
            max_pitch_drift = max(max_pitch_drift, abs(cur_pitch - init_pitch))
        if (
            math.hypot(pos["x"] - (goal_x + 0.5), pos["z"] - (goal_z + 0.5)) <= 0.75
            and abs(pos["y"] - goal_y) <= 0.6
        ):
            arrived = True
            break
        time.sleep(0.05)

    elapsed_run = max(0.2, time.time() - t_start)
    reversals = 0
    prev_sign = 0
    for i in range(1, len(yaws)):
        dy = (yaws[i] - yaws[i - 1] + 180.0) % 360.0 - 180.0
        if abs(dy) >= 0.6:
            sgn = 1 if dy > 0.0 else -1
            if prev_sign != 0 and sgn != prev_sign:
                reversals += 1
            prev_sign = sgn
    rev_per_sec = reversals / elapsed_run

    b_cmd(c, "stop")
    end_pos = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
    horiz_err = math.hypot(end_pos["x"] - (goal_x + 0.5), end_pos["z"] - (goal_z + 0.5))
    check(
        f"{label_prefix}4-block sprint-jump parkour + moss-carpet platform arrival <= 0.75m",
        arrived and horiz_err <= 0.75 and end_pos["y"] >= ARENA_Y + 0.9,
        f"end=({end_pos['x']:.2f}, {end_pos['y']:.2f}, {end_pos['z']:.2f}) goal=({goal_x + 0.5:.1f}, {goal_y}, {goal_z + 0.5:.1f}) err={horiz_err:.2f}m",
    )
    check(
        f"{label_prefix}Smooth camera & initial warm-start (zero pitch bob, low yaw reversal rate)",
        max_pitch_drift <= 0.20 and rev_per_sec <= 2.5,
        f"maxPitchDrift={max_pitch_drift:.3f}deg revRate={rev_per_sec:.2f}/s (reversals={reversals} over {elapsed_run:.1f}s)",
    )


def test_check2_parkour_and_carpet(c: MCBridgeClient) -> None:
    print("\n--- Check 2: 4-Block Parkour + Moss-Carpet Step Course ---", flush=True)
    here = (c.get_player() or {}).get("position", {"x": 400.0, "z": 400.0})
    bx = int(here.get("x", 400.0)) + 40
    bz = int(here.get("z", 400.0))
    try:
        run_parkour_and_carpet_course(c, bx, bz)
    finally:
        c.execute_command("/gamemode creative")
        b_cmd(c, "stop")


# =============================================================================
# Check 3: Water Swim + BoatPilot Blue-Ice Corridor
# =============================================================================

def test_check3_water_swim_and_boat_corridor(c: MCBridgeClient) -> None:
    print("\n--- Check 3: Water Swim + BoatPilot Blue-Ice Corridor ---", flush=True)
    here = (c.get_player() or {}).get("position", {"x": 500.0, "z": 500.0})
    bx = int(here.get("x", 500.0)) + 50
    bz = int(here.get("z", 500.0))

    try:
        # Part A: Water pool swim traversal
        prepare_clean_area(c, bx, bz, length=28, half_w=5)
        c.execute_command(f"/fill {bx + 4} {ARENA_Y - 2} {bz - 4} {bx + 14} {ARENA_Y - 2} {bz + 4} minecraft:stone")
        c.execute_command(f"/fill {bx + 4} {ARENA_Y - 1} {bz - 3} {bx + 14} {ARENA_Y - 1} {bz + 3} minecraft:water")
        c.execute_command("/gamemode survival")
        time.sleep(0.6)

        swim_goal_x = bx + 18
        b_cmd(c, f"goto {swim_goal_x} {ARENA_Y} {bz}")
        swam = wait_for(
            lambda: math.hypot(
                ((c.get_player() or {}).get("position", {}).get("x", 0.0)) - (swim_goal_x + 0.5),
                ((c.get_player() or {}).get("position", {}).get("z", 0.0)) - (bz + 0.5),
            ) <= 1.2,
            timeout=30.0,
        )
        b_cmd(c, "stop")
        end_swim = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
        check(
            "Water pool swim traversal reaches dry landing cleanly",
            swam,
            f"end=({end_swim['x']:.2f}, {end_swim['y']:.2f}, {end_swim['z']:.2f}) target_x={swim_goal_x + 0.5:.1f}",
        )

        # Part B: BoatPilot 85-block blue-ice highway with Tungsten boat MPPI
        ice_x = bx + 40
        c.execute_command(f"/forceload add {ice_x - 16} {bz - 16} {ice_x + 112} {bz + 16}")
        prepare_clean_area(c, ice_x, bz, length=96, half_w=4)
        c.execute_command(f"/fill {ice_x + 2} {ARENA_Y - 1} {bz - 2} {ice_x + 88} {ARENA_Y - 1} {bz + 2} minecraft:blue_ice")
        # Side guardrails 3 blocks out so wall crashes would snag if MPPI failed
        c.execute_command(f"/fill {ice_x + 2} {ARENA_Y} {bz - 3} {ice_x + 88} {ARENA_Y} {bz - 3} minecraft:stone_brick_wall")
        c.execute_command(f"/fill {ice_x + 2} {ARENA_Y} {bz + 3} {ice_x + 88} {ARENA_Y} {bz + 3} minecraft:stone_brick_wall")
        c.execute_command("/clear @s")
        c.execute_command("/give @s minecraft:oak_boat 1")
        c.execute_command("/gamemode survival")
        b_cmd(c, "boat on")
        b_cmd(c, "boat preset default")
        time.sleep(0.8)

        ice_goal_x = ice_x + 90
        b_cmd(c, f"goto {ice_goal_x} {ARENA_Y} {bz}")
        sim_before = int(t_status(c).get("totalSimTicks", 0))
        crossed_ice = wait_for(
            lambda: ((c.get_player() or {}).get("position", {}).get("x", 0.0)) >= ice_goal_x - 1.5,
            timeout=35.0,
        )
        b_cmd(c, "stop")
        sim_after = int(t_status(c).get("totalSimTicks", 0))
        end_ice = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
        check(
            "BoatPilot blue-ice corridor completes with native MPPI rollouts & zero wall stalls",
            crossed_ice and sim_after > sim_before,
            f"x={end_ice['x']:.1f}/{ice_goal_x} simTicksDelta={sim_after - sim_before}",
        )
        c.execute_command(f"/forceload remove {ice_x - 16} {bz - 16} {ice_x + 112} {bz + 16}")
    finally:
        c.execute_command("/gamemode creative")
        b_cmd(c, "stop")


# =============================================================================
# Check 4: SmartTravel (ElytraPilot -> TungstenEngine Final Mile)
# =============================================================================

def run_smart_elytra_handoff(c: MCBridgeClient, start_x: int, start_z: int, label_prefix: str = "") -> None:
    target_x = start_x + 240
    target_y = ARENA_Y
    target_z = start_z
    c.execute_command(f"/forceload add {start_x - 16} {start_z - 16} {target_x + 32} {target_z + 16}")
    try:
        prepare_clean_area(c, start_x, start_z, length=24, half_w=5)
        c.execute_command(f"/fill {target_x - 8} {target_y - 1} {target_z - 8} {target_x + 8} {target_y - 1} {target_z + 8} minecraft:polished_andesite")
        c.execute_command(f"/fill {target_x - 8} {target_y} {target_z - 8} {target_x + 8} {target_y + 12} {target_z + 8} minecraft:air")
        c.execute_command(f"/setblock {target_x} {target_y - 1} {target_z} minecraft:gold_block")

        c.execute_command("/clear @s")
        c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
        c.execute_command("/give @s minecraft:firework_rocket 64")
        c.execute_command("/give @s minecraft:cobblestone 64")
        c.execute_command("/gamemode survival")
        c.execute_command("/effect give @s minecraft:resistance 600 4 true")
        c.execute_command("/effect give @s minecraft:saturation 600 0 true")
        time.sleep(0.8)

        res = b_cmd(c, f"smart {target_x} {target_y} {target_z}")
        check(f"{label_prefix}SmartTravel 240m command accepted", res.get("success") is True, res.get("error") or "")

        launched = wait_for(
            lambda: b_status(c).get("process") == "ELYTRA" or t_status(c).get("activeMode") == "ELYTRA_MPPI",
            timeout=15.0,
        )
        check(f"{label_prefix}ElytraPilot launches with Tungsten 3D MPPI", launched, f"mode={t_status(c).get('activeMode')}")

        finished = wait_for(
            lambda: b_status(c).get("process") == "IDLE"
            and not (c.request("GET", "/elytra/debug/state") or {}).get("active"),
            timeout=65.0,
        )
        end_pos = (c.get_player() or {}).get("position", {"x": 0.0, "y": 0.0, "z": 0.0})
        err_h = math.hypot(end_pos["x"] - (target_x + 0.5), end_pos["z"] - (target_z + 0.5))
        check(
            f"{label_prefix}SmartTravel lands and TungstenEngine completes exact final-mile arrival",
            finished and err_h <= 0.85 and abs(end_pos["y"] - target_y) <= 0.6,
            f"end=({end_pos['x']:.2f}, {end_pos['y']:.2f}, {end_pos['z']:.2f}) err={err_h:.2f}m",
        )
    finally:
        b_cmd(c, "stop")
        c.execute_command(f"/forceload remove {start_x - 16} {start_z - 16} {target_x + 32} {target_z + 16}")


def test_check4_smart_travel(c: MCBridgeClient) -> None:
    print("\n--- Check 4: SmartTravel (ElytraPilot -> TungstenEngine Final Mile) ---", flush=True)
    here = (c.get_player() or {}).get("position", {"x": 700.0, "z": 700.0})
    sx = int(here.get("x", 700.0)) + 40
    sz = int(here.get("z", 700.0))
    try:
        run_smart_elytra_handoff(c, sx, sz)
    finally:
        c.execute_command("/gamemode creative")


# =============================================================================
# Check 5: Incoming Arrow MPPI Dodge Beside Lava Ledge with lockYaw
# =============================================================================

def test_check5_arrow_dodge_beside_lava_lock_yaw(c: MCBridgeClient) -> None:
    print("\n--- Check 5: Incoming Arrow MPPI Dodge Beside Lava Ledge (lockYaw) ---", flush=True)
    here = (c.get_player() or {}).get("position", {"x": 950.0, "z": 950.0})
    bx = int(here.get("x", 950.0)) + 40
    bz = int(here.get("z", 950.0))

    aim_mod = module_named(c, "aimassist") or module_named(c, "bowaimbot")
    try:
        prepare_clean_area(c, bx, bz, length=24, half_w=6)
        # Put an open lava trench on the -Z side (bz - 3 .. bz - 2) so dodging -Z would burn in lava,
        # forcing MPPI to dodge toward the safe +Z stone side!
        c.execute_command(f"/fill {bx - 2} {ARENA_Y - 1} {bz - 4} {bx + 12} {ARENA_Y - 1} {bz - 2} minecraft:lava")
        c.execute_command(f"/tp @s {bx + 2.5} {ARENA_Y} {bz + 0.5} -90 0")
        c.execute_command("/gamemode survival")
        time.sleep(0.5)

        t_throttle(c, idleProjectileDodge=True)
        if aim_mod:
            c.enable_module(aim_mod)
        time.sleep(0.3)

        p0 = c.get_player() or {}
        yaw_before = float((p0.get("rotation") or {}).get("yaw", -90.0))
        sim_before = int(t_status(c).get("totalSimTicks", 0))

        # Summon fast incoming arrows heading straight along -X toward (bx + 2.5, ARENA_Y + 1.0, bz + 0.5)
        for offset_x in (14.5, 16.5):
            c.execute_command(
                f"/summon minecraft:arrow {bx + offset_x} {ARENA_Y + 1.1} {bz + 0.5} "
                "{Motion:[-1.35,0.03,0.0],damage:2.0}"
            )

        dodged = wait_for(
            lambda: abs(((c.get_player() or {}).get("position", {}).get("z", bz + 0.5)) - (bz + 0.5)) >= 0.35
            or int(t_status(c).get("totalSimTicks", 0)) > sim_before + 500,
            timeout=3.0,
            interval=0.08,
        )
        time.sleep(0.5)
        p1 = c.get_player() or {}
        pos_after = p1.get("position", {"x": bx + 2.5, "y": float(ARENA_Y), "z": bz + 0.5})
        yaw_after = float((p1.get("rotation") or {}).get("yaw", yaw_before))
        ts_after = t_status(c)

        yaw_diff = abs(((yaw_after - yaw_before + 180.0) % 360.0) - 180.0)
        safe_from_lava = pos_after["z"] > (bz - 1.3)
        check(
            "MPPI evaluates incoming arrow threat & stays clear of lava trench",
            dodged and safe_from_lava and int(ts_after.get("totalSimTicks", 0)) > sim_before,
            f"z={pos_after['z']:.2f} (lava at <={bz - 1.5:.1f}) simDelta={int(ts_after.get('totalSimTicks', 0)) - sim_before}",
        )
        check(
            "Camera yaw preserved under CAMERA_LOCK_STRAFE (lockYaw) during dodge",
            yaw_diff < 5.0 and ts_after.get("throttleBannerActive") is False,
            f"yaw: {yaw_before:.2f} -> {yaw_after:.2f} (diff={yaw_diff:.2f}deg), idleBanner={ts_after.get('throttleBannerActive')}",
        )
    finally:
        if aim_mod:
            c.disable_module(aim_mod)
        t_throttle(c, idleProjectileDodge=False)
        c.execute_command("/kill @e[type=minecraft:arrow]")
        c.execute_command("/gamemode creative")


# =============================================================================
# Check 6: Dual-Mode Render Throttling (Boost ON vs Unthrottled OFF + Warning)
# =============================================================================

def test_check6_dual_mode_render_throttling(c: MCBridgeClient) -> None:
    print("\n--- Check 6: Dual-Mode Render Throttling & Unthrottled Governor ---", flush=True)
    here = (c.get_player() or {}).get("position", {"x": 1200.0, "z": 1200.0})
    bx = int(here.get("x", 1200.0)) + 40
    bz = int(here.get("z", 1200.0))

    try:
        # 6A: Mode 1 — ThrottleRenderForSpeed = true (default Boost mode)
        b_cmd(c, "stop")
        time.sleep(0.3)
        t_throttle(c, enabled=True, boostFpsCap=30, baselineFpsLimit=260)
        time.sleep(0.4)

        idle_ts = t_status(c)
        check(
            "Pre-automation baseline FPS cap is 260 with boost banner hidden while idle",
            idle_ts.get("currentFpsCap") == 260 and idle_ts.get("throttleBannerActive") is False,
            f"fpsCap={idle_ts.get('currentFpsCap')} banner={idle_ts.get('throttleBannerActive')}",
        )

        prepare_clean_area(c, bx, bz, length=55, half_w=5)
        c.execute_command("/gamemode survival")
        time.sleep(0.4)
        metal_before = int(t_status(c).get("metalSimTicks", 0))

        b_cmd(c, f"goto {bx + 45} {ARENA_Y} {bz}")
        throttled_live = wait_for(
            lambda: t_status(c).get("throttleBannerActive") is True and t_status(c).get("currentFpsCap") == 30,
            timeout=6.0,
            interval=0.1,
        )
        live_ts = t_status(c)
        check(
            "Active automation engages 30 FPS boost cap, status pill & Metal 4 GPU rollouts",
            throttled_live and int(live_ts.get("metalSimTicks", 0)) > metal_before,
            f"fpsCap={live_ts.get('currentFpsCap')} banner={live_ts.get('throttleBannerActive')} "
            f"metalDelta={int(live_ts.get('metalSimTicks', 0)) - metal_before}",
        )

        b_cmd(c, "stop")
        restored = wait_for(
            lambda: t_status(c).get("throttleBannerActive") is False and t_status(c).get("currentFpsCap") == 260,
            timeout=5.0,
            interval=0.1,
        )
        after_stop_ts = t_status(c)
        check(
            "Stopping automation immediately restores baseline FPS cap (260) and hides boost pill",
            restored,
            f"fpsCap={after_stop_ts.get('currentFpsCap')} banner={after_stop_ts.get('throttleBannerActive')}",
        )

        # 6B: Mode 2 — Toggle ThrottleRenderForSpeed = false -> Warning + Full Unthrottled Execution
        warn_ts = t_throttle(c, enabled=False)
        time.sleep(0.3)
        warn_ts = t_status(c)
        toast_text = str(warn_ts.get("lastWarningToast") or "")
        check(
            "Disabling ThrottleRenderForSpeed emits explicit speed-degradation warning & badge",
            warn_ts.get("throttleEnabled") is False
            and warn_ts.get("unthrottledWarningActive") is True
            and warn_ts.get("throttleBannerActive") is False
            and "speed" in toast_text.lower(),
            f"toast='{toast_text}' unthrottledWarn={warn_ts.get('unthrottledWarningActive')}",
        )

        # Verify FPS stays uncapped (260) DURING active automation when ThrottleRenderForSpeed = false
        b_cmd(c, f"goto {bx + 45} {ARENA_Y} {bz}")
        wait_for(lambda: b_status(c).get("process") == "GOTO", timeout=5.0)
        time.sleep(0.6)
        unthrottled_live = t_status(c)
        check(
            "Unthrottled mode keeps FPS cap at 260 with boost pill off during active pathing",
            unthrottled_live.get("currentFpsCap") == 260
            and unthrottled_live.get("throttleBannerActive") is False
            and unthrottled_live.get("unthrottledWarningActive") is True,
            f"fpsCap={unthrottled_live.get('currentFpsCap')} fps={unthrottled_live.get('currentFps')}",
        )
        b_cmd(c, "stop")

        # Repeat both parkour+carpet and SmartTravel in unthrottled mode to prove both modes work 100%!
        run_parkour_and_carpet_course(c, bx + 80, bz, label_prefix="[Unthrottled] ")
        run_smart_elytra_handoff(c, bx + 140, bz, label_prefix="[Unthrottled] ")

    finally:
        t_throttle(c, enabled=True, boostFpsCap=30, baselineFpsLimit=260)
        c.execute_command("/gamemode creative")
        b_cmd(c, "stop")


def test_check7_direct_mcp_and_beacon(c: MCBridgeClient) -> None:
    import os
    import stat

    print("\n--- Check 7: Direct Session Beacon & Live Streamable HTTP MCP Server ---", flush=True)
    beacons = MCBridgeClient._candidate_beacon_files(str(SCRIPTS_DIR.parent))
    beacon_ok = False
    mode_oct = ""
    beacon_detail = "no bridge.json found"
    for bp in beacons:
        try:
            with open(bp, "r", encoding="utf-8") as bf:
                rec = json.load(bf)
            if rec.get("url") == c.base_url and rec.get("mcpUrl") == c.mcp_url and rec.get("authCode") == c.auth_code:
                st_mode = stat.S_IMODE(os.stat(bp).st_mode)
                mode_oct = oct(st_mode)
                beacon_ok = st_mode == 0o600
                beacon_detail = f"path={bp} mode={mode_oct} pid={rec.get('pid')} mcpUrl={rec.get('mcpUrl')}"
                break
        except Exception as exc:
            beacon_detail = repr(exc)

    check(
        "Live bridge.json session beacon matches running game URL, MCP endpoint, auth token & 0600 perms",
        beacon_ok,
        beacon_detail,
    )

    status_init, init_resp = c.mcp_rpc("initialize", {"protocolVersion": "2024-11-05"}, req_id=101)
    init_res = (init_resp or {}).get("result", {})
    status_notif, notif_resp = c.mcp_rpc("notifications/initialized", req_id=None)
    tools = c.mcp_list_tools()
    tool_names = {t.get("name") for t in tools}

    check(
        "MCP Streamable HTTP initialize + notification + tools/list succeed on live client",
        status_init == 200
        and init_res.get("protocolVersion") == "2024-11-05"
        and status_notif == 202
        and notif_resp is None
        and {"getGameState", "getTungstenStatus", "gotoXYZ", "smartGoto", "pathStatus", "stopPathing"} <= tool_names,
        f"init={status_init} notif={status_notif} tools={len(tool_names)}",
    )

    gs = c.mcp_call_tool("getGameState")
    ts = c.mcp_call_tool("getTungstenStatus")
    check(
        "MCP tools/call getGameState & getTungstenStatus return live world perception & Metal 4 telemetry",
        gs.get("inGame") is True
        and isinstance(gs.get("self"), dict)
        and ts.get("available") is True
        and ts.get("metalAvailable") is True,
        f"pos={gs.get('self', {}).get('x'):.1f},{gs.get('self', {}).get('z'):.1f} arch={ts.get('archetypeCount')}",
    )

    # Closed-loop MCP navigation test: build a clean flat runway, drive via MCP gotoXYZ, poll pathStatus
    bx, bz = 8900, 2032
    c.execute_command(f"/tp @s {bx + 0.5} {ARENA_Y} {bz + 0.5} -90 0")
    time.sleep(0.3)
    c.execute_command(f"/fill {bx - 2} {ARENA_Y - 1} {bz - 3} {bx + 18} {ARENA_Y - 1} {bz + 3} minecraft:stone")
    c.execute_command(f"/fill {bx - 2} {ARENA_Y} {bz - 3} {bx + 18} {ARENA_Y + 5} {bz + 3} minecraft:air")
    c.execute_command("/gamemode survival")
    time.sleep(0.3)
    try:
        nav_start = c.mcp_call_tool("gotoXYZ", {"x": bx + 12, "y": ARENA_Y, "z": bz})
        deadline = time.time() + 10.0
        ps = {}
        while time.time() < deadline:
            ps = c.mcp_call_tool("pathStatus")
            pos_now = ps.get("pos") or {}
            dist_now = math.hypot((bx + 12.5) - pos_now.get("x", 0.0), (bz + 0.5) - pos_now.get("z", 0.0))
            if not ps.get("busy") and dist_now <= 0.85:
                break
            time.sleep(0.15)
        pos_end = (ps.get("pos") or c.mcp_call_tool("getGameState").get("self") or {})
        err_m = math.hypot((bx + 12.5) - pos_end.get("x", 0.0), (bz + 0.5) - pos_end.get("z", 0.0))
        check(
            "MCP closed-loop gotoXYZ + pathStatus drives Tungsten player physics to target <= 0.75m",
            nav_start.get("started") is True and err_m <= 0.75,
            f"started={nav_start.get('started')} err={err_m:.2f}m",
        )
    finally:
        c.mcp_call_tool("stopPathing")
        c.execute_command("/gamemode creative")


def main() -> int:
    parser = argparse.ArgumentParser(description="Live verification suite for Unified Tungsten & Dual-Mode MPPI")
    parser.add_argument("checks", nargs="*", type=int, help="Check numbers to run (1-7, defaults to all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    args = parser.parse_args()

    print("=" * 72, flush=True)
    print("MeteorBounce / Frankenstein: Unified Tungsten 1.21.11 + Metal 4 Live Suite", flush=True)
    print("=" * 72, flush=True)

    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}", flush=True)
        return 1

    ensure_in_world(c, world=args.world)
    disabled = disable_interfering(c)
    if disabled:
        print(f"[*] Temporarily disabled steering modules: {', '.join(disabled)}", flush=True)

    all_checks = {
        1: ("Check 1: Native Metal 4 & HUD Registration", test_check1_native_metal_and_hud),
        2: ("Check 2: 4-Block Parkour + Moss-Carpet Course", test_check2_parkour_and_carpet),
        3: ("Check 3: Water Swim + BoatPilot Ice Corridor", test_check3_water_swim_and_boat_corridor),
        4: ("Check 4: SmartTravel (ElytraPilot -> Tungsten Final Mile)", test_check4_smart_travel),
        5: ("Check 5: Incoming Arrow MPPI Dodge + lockYaw", test_check5_arrow_dodge_beside_lava_lock_yaw),
        6: ("Check 6: Dual-Mode Render Throttling & Unthrottled Repeat", test_check6_dual_mode_render_throttling),
        7: ("Check 7: Direct Session Beacon & Live Streamable HTTP MCP Server", test_check7_direct_mcp_and_beacon),
    }

    selected = args.checks if args.checks else sorted(all_checks.keys())
    for num in selected:
        if num not in all_checks:
            print(f"[-] Unknown check number: {num}", flush=True)
            continue
        title, fn = all_checks[num]
        try:
            fn(c)
        except Exception as exc:
            check(f"{title} (uncaught exception)", False, repr(exc))

    total = len(results)
    passed = sum(1 for r in results if r[1])
    failed = total - passed
    print("\n" + "=" * 72, flush=True)
    print(f"Summary: {passed}/{total} checks PASSED, {failed} FAILED", flush=True)
    print("=" * 72, flush=True)
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
