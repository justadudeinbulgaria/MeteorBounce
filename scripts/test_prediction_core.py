#!/usr/bin/env python3
"""
Live checks for the Tungsten prediction core (spec 2026-11-15 §9.1 "Live" and "Budget" rows).

Scenarios (each prints [PASS]/[FAIL] lines with measured values; exit code is non-zero on any FAIL):
  1. Service active with ModuleBaritone off: `prediction.epoch` and the published snapshot epoch advance.
  2. Backend = Compare on flat ground while a scripted straight sprint runs: `prediction.compare.local.t10.p95`
     <= 0.05 m over at least 10 new samples (CompareSampleEvery 5 during the run, both settings restored).
  3. KillAura reach query: with a target in range, KillAura's local PRE_TICK adapter query (`game.local.PRE_TICK`
     in `GET /tungsten/prediction/debug`) keeps being answered, source NATIVE, and the PRE_TICK input it rolls out
     is the observed one: that input along its movement yaw points the way the player actually moves.
  4. CrystalAura Off-Thread: within 1 s of enabling it the published snapshot carries a non-CONSTANT local
     FINAL_INPUT entry, and its off-thread reads (`offThread.local.*`) are served from the snapshot, non-CONSTANT.
  5. FINAL_INPUT is produced while Baritone paths: every sampled tick has a captured final input this epoch.
  6. Budget: 30 summoned mobs -> `prediction.serviceMicrosP99` <= 1000 over the 200-tick ledger window.

Built in an arena around x=3000, z=3000, y=200 (creative). Every scenario restores the blocks, entities, modules
and settings it changed. Connects to an already-running client (it never launches one). Run from scripts/:
    python3 test_prediction_core.py [1..6] [--world NAME] [--settle SECONDS]
"""

from __future__ import annotations

import argparse
import copy
import math
import sys
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient
from test_module_tick_sim import (  # same helpers and shapes as the module tick-sim suite
    apply_settings,
    check,
    cmd,
    disable_interfering,
    ensure_in_world,
    failures,
    fill,
    module_enabled,
    player,
    pos,
    results,
    screenshot_if_failed,
    set_module,
    teleport,
    wait_for,
)

WORLD = "New World (1)"
ARENA_X = 3000
ARENA_Z = 3000
ARENA_Y = 200
TICK = 0.05
BARITONE = "Baritone"
KILLAURA = "KillAura"
CRYSTALAURA = "CrystalAura"
TOUCHED_MODULES = (BARITONE, KILLAURA, CRYSTALAURA)
COMPARE_T10_P95_MAX = 0.05
SERVICE_P99_MAX_MICROS = 1000
MOB_COUNT = 30
TAG = "pcore"  # scoreboard tag of every entity this suite summons
MOB_NBT = "{NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:[\"%s\"],Health:1000f," \
          "attributes:[{id:\"minecraft:max_health\",base:1000.0}]}" % TAG


# =============================================================================
# REST helpers
# =============================================================================

def prediction(c: MCBridgeClient) -> Dict[str, Any]:
    return (c.request("GET", "/tungsten/status") or {}).get("prediction") or {}


def debug(c: MCBridgeClient) -> Dict[str, Any]:
    return c.request("GET", "/tungsten/prediction/debug") or {}


def legacy_route(c: MCBridgeClient, route: str) -> Dict[str, Any]:
    return (debug(c).get("legacy") or {}).get(route) or {}


def script(c: MCBridgeClient, steps: List[Dict[str, Any]]) -> Dict[str, Any]:
    """Scripted per-tick keys (spec §9.2 override, FIRST_PRIORITY); an empty list hands the keys back."""
    return c.request("POST", "/tungsten/prediction/trace", {"action": "script", "script": steps}) or {}


def step(ticks: int, *keys: str) -> Dict[str, Any]:
    s: Dict[str, Any] = {"ticks": ticks}
    for k in keys:
        s[k] = True
    return s


def compare_local(c: MCBridgeClient, horizon: str = "t10") -> Dict[str, Any]:
    return ((prediction(c).get("compare") or {}).get("local") or {}).get(horizon) or {}


def prediction_settings_group(tree: Dict[str, Any]) -> Dict[str, Any]:
    for v in tree.get("value") or []:
        if isinstance(v, dict) and v.get("name") == "Prediction":
            return v
    raise KeyError("global settings have no 'Prediction' group")


def set_prediction_settings(c: MCBridgeClient, **values: Any) -> Callable[[], None]:
    """PUTs the global tree with Prediction.<name> = value and returns a function restoring the original tree."""
    original = c.request("GET", "/global")
    tree = copy.deepcopy(original)
    group = prediction_settings_group(tree)
    for name, value in values.items():
        entry = next(v for v in group["value"] if isinstance(v, dict) and v.get("name") == name)
        entry["active" if "active" in entry else "value"] = value
    c.request("PUT", "/global", tree)

    def restore() -> None:
        try:
            c.request("PUT", "/global", original)
        except Exception as exc:
            print(f"[!] could not restore global Prediction settings: {exc}", flush=True)

    return restore


def kill_tagged(c: MCBridgeClient) -> None:
    cmd(c, f"/kill @e[tag={TAG}]")
    cmd(c, "/kill @e[type=minecraft:end_crystal,distance=..64]")
    cmd(c, "/kill @e[type=minecraft:item,distance=..64]")


def runway(c: MCBridgeClient, length: int = 90, half_z: int = 6) -> Tuple[int, int, int, int, int, int]:
    box = (ARENA_X - 8, ARENA_Y - 1, ARENA_Z - half_z, ARENA_X + length, ARENA_Y + 6, ARENA_Z + half_z)
    fill(c, box[0], ARENA_Y, box[2], box[3], box[4], box[5], "minecraft:air")
    fill(c, box[0], ARENA_Y - 1, box[2], box[3], ARENA_Y - 1, box[5], "minecraft:stone")
    return box


def clear(c: MCBridgeClient, box: Tuple[int, int, int, int, int, int]) -> None:
    fill(c, box[0], box[1], box[2], box[3], box[4], box[5], "minecraft:air")


def to_start(c: MCBridgeClient, yaw: float = -90.0) -> None:
    teleport(c, ARENA_X + 0.5, ARENA_Y, ARENA_Z + 0.5, yaw=yaw)
    time.sleep(0.5)


# =============================================================================
# Scenarios
# =============================================================================

def scenario1_service_active(c: MCBridgeClient) -> None:
    print("\n--- Scenario 1: prediction service active with ModuleBaritone off ---", flush=True)
    p0, d0 = prediction(c), debug(c)
    time.sleep(1.0)
    p1, d1 = prediction(c), debug(c)
    advanced = int(p1.get("epoch", 0)) - int(p0.get("epoch", 0))
    snap_advanced = int(d1.get("snapshotEpoch", 0)) - int(d0.get("snapshotEpoch", 0))
    check("service: Baritone module disabled", module_enabled(c, BARITONE) is False)
    check("service: epoch advances >= 15 per second", advanced >= 15,
          f"epoch {p0.get('epoch')} -> {p1.get('epoch')} (+{advanced}), backend={p1.get('backend')}")
    check("service: snapshot published every tick", snap_advanced >= 15,
          f"snapshotEpoch {d0.get('snapshotEpoch')} -> {d1.get('snapshotEpoch')} (+{snap_advanced})")
    check("service: final input captured from the sprint event",
          p1.get("finalInputSource") == "sprint-event", f"finalInputSource={p1.get('finalInputSource')}")


def scenario2_compare(c: MCBridgeClient) -> None:
    print("\n--- Scenario 2: Backend = Compare, local native error on flat ground ---", flush=True)
    before = failures()
    box = runway(c)
    restore: Optional[Callable[[], None]] = None
    try:
        to_start(c)
        count0 = int(compare_local(c).get("count", 0))
        # Straight sprint along +X for 8 s; Compare is switched on 1 s in, so no sample straddles the input change
        script(c, [step(160, "forward", "sprint")])
        time.sleep(1.0)
        restore = set_prediction_settings(c, Backend="Compare", CompareSampleEvery=5)
        backend = prediction(c).get("backend")
        time.sleep(5.5)
        t10 = compare_local(c)
        t20 = compare_local(c, "t20")
        jvm10 = ((prediction(c).get("compare") or {}).get("localJvm") or {}).get("t10") or {}
        moved = pos(c)[0] - ARENA_X
        new = int(t10.get("count", 0)) - count0
        check("compare: Backend switched to Compare", str(backend).lower() == "compare", f"backend={backend}")
        check("compare: player sprinted along the runway", moved > 20.0, f"moved {moved:.1f} blocks along +X")
        check(f"compare: local t10 p95 <= {COMPARE_T10_P95_MAX} m over >= 10 new samples",
              new >= 10 and float(t10.get("p95", 1e9)) <= COMPARE_T10_P95_MAX,
              f"t10={t10} (new samples {new}, before {count0}); t20={t20}; localJvm t10={jvm10}")
    finally:
        if restore is not None:
            restore()
        script(c, [])
        screenshot_if_failed(c, "prediction_core_s2", before)
        to_start(c)
        after = prediction(c).get("backend")
        check("compare: Backend restored", str(after).lower() != "compare", f"backend={after}")
        clear(c, box)


def scenario3_killaura(c: MCBridgeClient) -> None:
    print("\n--- Scenario 3: KillAura reach query uses the native local rollout with observed input ---", flush=True)
    before = failures()
    box = runway(c, length=24)
    try:
        to_start(c)
        route = "game.local.PRE_TICK"
        idle0 = legacy_route(c, route)
        time.sleep(1.0)
        idle1 = legacy_route(c, route)
        c.spawn_entity("minecraft:zombie", ARENA_X + 3.5, ARENA_Y, ARENA_Z + 0.5, MOB_NBT)
        time.sleep(0.5)
        # Forward keys held by the script (toward the target, which stops the player): observed input forward = 1
        script(c, [step(100, "forward")])
        set_module(c, KILLAURA, True)
        time.sleep(0.5)
        e0 = legacy_route(c, route)
        samples: List[Dict[str, Any]] = []
        last = pos(c)
        for _ in range(8):
            time.sleep(0.25)
            d = debug(c)
            now = pos(c)
            samples.append({"entry": (d.get("legacy") or {}).get(route) or {}, "input": d.get("preTickInput") or {},
                            "yaw": d.get("preTickYaw"), "moved": (now[0] - last[0], now[2] - last[2])})
            last = now
        e1 = samples[-1]["entry"]
        calls = int(e1.get("count", 0)) - int(e0.get("count", 0))
        idle_calls = int(idle1.get("count", 0)) - int(idle0.get("count", 0))
        sources = sorted({s["entry"].get("source") for s in samples})
        # KillAura rotates silently, so the keys are re-expressed along the managed yaw (W can read as back along
        # a yaw facing behind): the observed input is right when input + its movement yaw point the way the
        # player actually moved, which a guessed or idle input cannot do.
        agree = []
        for s in samples:
            f, st, yaw = int(s["input"].get("forward", 0)), int(s["input"].get("strafe", 0)), s["yaw"]
            if yaw is None or (f == 0 and st == 0):
                agree.append(False)
                continue
            r = math.radians(float(yaw))
            # Minecraft: forward along (-sin yaw, cos yaw); strafe +1 (right) along (-cos yaw, -sin yaw)
            dx = -math.sin(r) * f - math.cos(r) * st
            dz = math.cos(r) * f - math.sin(r) * st
            mx, mz = s["moved"]
            agree.append(math.hypot(mx, mz) > 0.2 and (dx * mx + dz * mz) > 0.0)
        check("killaura: reach query runs every tick while a target is in range",
              calls >= 20, f"+{calls} PRE_TICK adapter queries in ~2.5 s (without KillAura +{idle_calls} in 1 s)")
        check("killaura: local PRE_TICK answers are NATIVE", sources == ["NATIVE"],
              f"sources={sources} reason={e1.get('fallbackReason')} epoch={e1.get('epoch')}")
        detail = [(int(s["input"].get("forward", 0)), int(s["input"].get("strafe", 0)),
                   round(float(s["yaw"] or 0.0), 1), round(s["moved"][0], 2), round(s["moved"][1], 2)) for s in samples]
        check("killaura: rolled-out PRE_TICK input is the observed one (input along its yaw matches the motion)",
              sum(agree) >= len(agree) - 1, f"(forward, strafe, yaw, dx, dz) per sample={detail}")
    finally:
        set_module(c, KILLAURA, False)
        script(c, [])
        screenshot_if_failed(c, "prediction_core_s3", before)
        kill_tagged(c)
        to_start(c)
        clear(c, box)


def scenario4_crystalaura(c: MCBridgeClient) -> None:
    print("\n--- Scenario 4: CrystalAura Off-Thread reads the published snapshot ---", flush=True)
    before = failures()
    box = runway(c, length=24, half_z=8)
    try:
        fill(c, ARENA_X - 6, ARENA_Y - 1, ARENA_Z - 6, ARENA_X + 10, ARENA_Y - 1, ARENA_Z + 6, "minecraft:obsidian")
        to_start(c)
        cmd(c, "/clear @s")
        cmd(c, "/give @s minecraft:end_crystal 64")
        c.select_hotbar_slot(0)
        c.spawn_entity("minecraft:zombie", ARENA_X + 3.5, ARENA_Y, ARENA_Z + 0.5, MOB_NBT)
        time.sleep(0.5)
        reads0 = {k: v for k, v in (debug(c).get("legacy") or {}).items() if k.startswith("offThread.local")}
        set_module(c, CRYSTALAURA, True)
        t0 = time.time()

        def local_final() -> Optional[Dict[str, Any]]:
            for e in debug(c).get("snapshot") or []:
                if e.get("subject") == "local" and e.get("phase") == "FINAL_INPUT":
                    return e
            return None

        got = wait_for(lambda: (local_final() or {}).get("source") not in (None, "CONSTANT"), timeout=1.0, interval=0.05)
        took = time.time() - t0
        entry = local_final() or {}
        check("crystalaura: snapshot carries a non-CONSTANT local FINAL_INPUT entry within 1 s",
              got, f"entry={entry} after {took:.2f} s")

        def served() -> Dict[str, Any]:
            out = {}
            for k, v in (debug(c).get("legacy") or {}).items():
                if k.startswith("offThread.local") and int(v.get("count", 0)) > int((reads0.get(k) or {}).get("count", 0)):
                    out[k] = v
            return out

        read_ok = wait_for(lambda: any(v.get("fromSnapshot") for v in served().values()), timeout=6.0)
        reads = served()
        check("crystalaura: off-thread local reads are served from the snapshot, non-CONSTANT",
              read_ok and all(v.get("source") != "CONSTANT" for v in reads.values() if v.get("fromSnapshot")),
              f"offThread reads={reads}")
    finally:
        set_module(c, CRYSTALAURA, False)
        screenshot_if_failed(c, "prediction_core_s4", before)
        kill_tagged(c)
        cmd(c, "/clear @s")
        to_start(c)
        clear(c, box)


def scenario5_baritone_final_input(c: MCBridgeClient) -> None:
    print("\n--- Scenario 5: FINAL_INPUT produced while Baritone paths ---", flush=True)
    before = failures()
    box = runway(c, length=40)
    try:
        to_start(c)
        res = c.request("POST", "/baritone/command", {"command": "goto ~30 ~ ~0"}) or {}
        check("baritone: goto accepted", res.get("success") is True, res.get("error") or "")
        walking = wait_for(lambda: (c.request("GET", "/baritone/status") or {}).get("process") == "GOTO", timeout=6.0)
        time.sleep(1.0)
        samples = []
        for _ in range(10):
            d = debug(c)
            samples.append((d.get("finalInputSource"), d.get("finalInput")))
            time.sleep(0.2)
        captured = [s for s in samples if s[1] is not None and s[0] in ("sprint-event", "network-tick")]
        moving = [s for s in captured if int(s[1].get("forward", 0)) != 0 or int(s[1].get("strafe", 0)) != 0]
        check("baritone: every sampled tick has this epoch's FINAL_INPUT while pathing",
              walking and len(captured) == len(samples) and len(moving) >= len(samples) // 2,
              f"walking={walking} captured={len(captured)}/{len(samples)} moving={len(moving)} "
              f"sources={sorted({str(s[0]) for s in samples})}")
    finally:
        c.request("POST", "/baritone/command", {"command": "stop"})
        screenshot_if_failed(c, "prediction_core_s5", before)
        to_start(c)
        clear(c, box)


def scenario6_budget(c: MCBridgeClient) -> None:
    print(f"\n--- Scenario 6: service budget with {MOB_COUNT} summoned mobs ---", flush=True)
    before = failures()
    box = runway(c, length=24, half_z=12)
    try:
        to_start(c)
        for i in range(MOB_COUNT):
            c.spawn_entity("minecraft:zombie", ARENA_X + 2.5 + (i % 10) * 2.0, ARENA_Y,
                           ARENA_Z - 8.5 + (i // 10) * 8.0, MOB_NBT)
        time.sleep(1.0)
        mobs = [e for e in (c.get_entities() or []) if "zombie" in str(e.get("type", "")).lower()]
        # The ledger window is 200 ticks: wait it out so every percentile tick had the mobs
        time.sleep(11.0)
        p = prediction(c)
        p99 = int(p.get("serviceMicrosP99", 1 << 30))
        check(f"budget: {MOB_COUNT} mobs summoned", len(mobs) >= MOB_COUNT, f"zombies seen={len(mobs)}")
        check(f"budget: serviceMicrosP99 <= {SERVICE_P99_MAX_MICROS} us",
              p99 <= SERVICE_P99_MAX_MICROS,
              f"serviceMicrosP99={p99} p50={p.get('serviceMicrosP50')} nativeMicrosP99={p.get('nativeMicrosP99')} "
              f"governorLevel={p.get('governorLevel')} interests={p.get('interestCount')}")
    finally:
        screenshot_if_failed(c, "prediction_core_s6", before)
        kill_tagged(c)
        to_start(c)
        clear(c, box)


SCENARIOS: Dict[int, Tuple[str, Callable[[MCBridgeClient], None]]] = {
    1: ("Scenario 1: service active", scenario1_service_active),
    2: ("Scenario 2: Compare accuracy", scenario2_compare),
    3: ("Scenario 3: KillAura reach", scenario3_killaura),
    4: ("Scenario 4: CrystalAura Off-Thread", scenario4_crystalaura),
    5: ("Scenario 5: Baritone FINAL_INPUT", scenario5_baritone_final_input),
    6: ("Scenario 6: budget with mobs", scenario6_budget),
}


def main() -> int:
    parser = argparse.ArgumentParser(description="Live checks for the Tungsten prediction core")
    parser.add_argument("scenarios", nargs="*", type=int, help="Scenario numbers to run (1-6, default all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    parser.add_argument("--settle", type=float, default=10.0,
                        help="Seconds to wait after the client reports ready (adapters register late)")
    args = parser.parse_args()

    print("=" * 72, flush=True)
    print("MeteorBounce / Frankenstein: Tungsten Prediction Core Live Suite", flush=True)
    print("=" * 72, flush=True)
    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
        c.ping()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}", flush=True)
        return 1
    print(f"[*] Client ready; settling {args.settle:.0f} s...", flush=True)
    time.sleep(max(0.0, args.settle))
    ensure_in_world(c, world=args.world)

    registered = {m.get("name") for m in (c.get_modules() or [])}
    missing = [m for m in TOUCHED_MODULES if m not in registered]
    if missing:
        check("required modules registered", False, f"missing={missing}")
        return 1

    start = player(c)
    start_pos = start.get("position") or {}
    start_mode = str(start.get("gameMode") or "creative").lower()
    module_states = {m: module_enabled(c, m) for m in TOUCHED_MODULES}
    fx1, fz1, fx2, fz2 = ARENA_X - 32, ARENA_Z - 32, ARENA_X + 112, ARENA_Z + 32
    disabled: List[str] = []
    try:
        disabled = disable_interfering(c)
        if disabled:
            print(f"[*] Temporarily disabled interfering modules: {', '.join(disabled)}", flush=True)
        for m in TOUCHED_MODULES:
            set_module(c, m, False)
        cmd(c, "/gamemode creative")
        cmd(c, "/effect clear @s")
        cmd(c, "/gamerule spawn_mobs false")
        cmd(c, f"/forceload add {fx1} {fz1} {fx2} {fz2}")
        time.sleep(1.5)
        runway(c, length=8)
        to_start(c)
        time.sleep(2.0)

        for num in args.scenarios or sorted(SCENARIOS):
            if num not in SCENARIOS:
                print(f"[-] Unknown scenario number: {num}", flush=True)
                continue
            title, fn = SCENARIOS[num]
            try:
                fn(c)
            except Exception as exc:  # a crashed scenario counts as a failure; keep going
                check(f"{title} (uncaught exception)", False, repr(exc))
            finally:
                script(c, [])
                for m in TOUCHED_MODULES:
                    set_module(c, m, False)
    finally:
        for name, state in module_states.items():
            if state is not None:
                try:
                    set_module(c, name, state)
                except Exception:
                    pass
        for name in disabled:
            try:
                c.enable_module(name)
            except Exception:
                pass
        kill_tagged(c)
        if start_pos:
            teleport(c, float(start_pos.get("x", 0.0)), float(start_pos.get("y", 0.0)), float(start_pos.get("z", 0.0)),
                     yaw=float(start.get("yaw") or 0.0), pitch=float(start.get("pitch") or 0.0))
            time.sleep(1.0)
        clear(c, (ARENA_X - 8, ARENA_Y - 1, ARENA_Z - 6, ARENA_X + 8, ARENA_Y + 6, ARENA_Z + 6))
        if start_mode in ("survival", "creative", "adventure", "spectator"):
            cmd(c, f"/gamemode {start_mode}")
        cmd(c, f"/forceload remove {fx1} {fz1} {fx2} {fz2}")

    total = len(results)
    passed = sum(1 for r in results if r[1])
    print("\n" + "=" * 72, flush=True)
    print(f"Summary: {passed}/{total} checks PASSED, {total - passed} FAILED", flush=True)
    print("=" * 72, flush=True)
    return 0 if passed == total and total > 0 else 1


if __name__ == "__main__":
    sys.exit(main())
