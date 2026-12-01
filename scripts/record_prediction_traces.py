#!/usr/bin/env python3
"""
Records the prediction-core golden traces and remote-accuracy tracks (spec 2026-11-15 tungsten-prediction-core, 9.1/9.2)
through the client REST API, then installs them as JUnit fixtures.

Golden scenarios (replayed by GoldenTraceReplayTest, max error < 1e-3 over 20 ticks):
  sprint-jump, knockback (`/damage` + `/player/motion` between ticks), step-up, water, ladder, jump-boost,
  slow-falling, correction-silent, correction-strict (KillAura rotating at a target with that movement correction).
Remote tracks (fed as positions to RemoteAccuracyEvaluator):
  remote-straight-sprint, remote-stop-and-go, remote-strafe-reversals, remote-jump-spam, remote-zig-zag,
  remote-random-wasd (a new WASD combination every 5-15 ticks, seeded).

Routes used (all pre-existing except the trace route):
  POST /tungsten/prediction/trace {action: start|stop|script|status, name, script?, correction?}
  POST /game/command (server commands: /fill, /setblock, /tp, /effect, /damage, /summon, /kill, /gamemode)
  POST /player/motion, PUT|DELETE /modules/toggle, GET|PUT /modules/settings, GET /modules

Each scenario gets its own slot along +X in an arena far from spawn and clears it afterwards. The recorder writes
LiquidBounce/run/prediction-traces/<name>.jsonl; unless --no-install, each file is copied to
LiquidBounce/src/test/resources/prediction-traces/live/<name>.jsonl.

Connects to an already-running client (it never launches one). Run from scripts/:
    python3 record_prediction_traces.py [scenario ...] [--world NAME] [--no-install] [--list]
"""

from __future__ import annotations

import argparse
import json
import random
import sys
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient

LB_DIR = SCRIPTS_DIR.parent / "LiquidBounce"
RECORDED_DIR = LB_DIR / "run" / "prediction-traces"
FIXTURE_DIR = LB_DIR / "src" / "test" / "resources" / "prediction-traces" / "live"

WORLD = "New World (1)"
ARENA_X = 3000
ARENA_Z = 3000
ARENA_Y = 150
SLOT_SPACING = 96
TICK = 0.05
SETTLE = 1.0
CHUNK_LOAD = 3.0
PRUNE_MARGIN = 8.0

# Modules that steer or alter local physics (they would make the trace something other than vanilla movement)
INTERFERING_BASES = (
    "baritone", "scaffold", "killaura", "flight", "fly", "speed", "freecam", "aimassist", "strafe", "targetstrafe",
    "terrainspeed", "fastclimb", "spider", "jesus", "liquidwalk", "airjump", "phase", "blockwalk", "longjump",
    "step", "highjump", "noclip", "slippy", "glide", "dolphin", "fastladder", "bunnyhop", "antiwaterpush", "noweb",
    "parkour", "safewalk", "autowalk", "avoidhazards", "antivoid", "blink", "timer", "sneak", "velocity", "nofall",
    "autododge", "holesnap", "smartutility", "sprint", "nojumpdelay", "noslow",
)

Step = Dict[str, Any]


def step(ticks: int, *keys: str) -> Step:
    """A script step holding `keys` (forward, back, left, right, jump, sneak, sprint) for `ticks` ticks."""
    s: Step = {"ticks": ticks}
    for k in ("forward", "back", "left", "right", "jump", "sneak", "sprint"):
        s[k] = k in keys
    return s


# =============================================================================
# REST helpers
# =============================================================================

def cmd(c: MCBridgeClient, text: str) -> None:
    res = c.execute_command(text) or {}
    if res.get("success") is False:
        print(f"[!] command failed: {text} -> {res.get('error')}", flush=True)


def trace(c: MCBridgeClient, action: str, **body: Any) -> Dict[str, Any]:
    res = c.request("POST", "/tungsten/prediction/trace", {"action": action, **body}) or {}
    if res.get("error"):
        raise RuntimeError(f"trace {action}: {res['error']}")
    return res


def fill(c: MCBridgeClient, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str) -> None:
    cmd(c, f"/fill {x1} {y1} {z1} {x2} {y2} {z2} {block}")


def teleport(c: MCBridgeClient, x: float, y: float, z: float, yaw: float = -90.0) -> None:
    cmd(c, f"/tp @s {x:.3f} {y:.3f} {z:.3f} {yaw:.1f} 0")
    try:
        c.set_abilities(flying=False)
        c.set_motion(0.0, 0.0, 0.0)
    except Exception:
        pass


def disable_interfering(c: MCBridgeClient) -> List[str]:
    disabled: List[str] = []
    for m in c.get_modules() or []:
        name = m.get("name", "")
        base = name.lower().replace(" ", "").split("-")[0]
        if m.get("enabled") and base in INTERFERING_BASES:
            c.disable_module(name)
            disabled.append(name)
    return disabled


def _find_entry(tree: Dict[str, Any], path: Sequence[str]) -> Dict[str, Any]:
    node = tree
    for part in path:
        children = node.get("value")
        if not isinstance(children, list):
            raise KeyError(f"'{part}': parent '{node.get('name')}' has no child values")
        node = next((v for v in children if isinstance(v, dict) and v.get("name") == part), None)
        if node is None:
            raise KeyError(f"setting '{part}' not found")
    return node


def apply_settings(c: MCBridgeClient, module: str, overrides: Dict[Tuple[str, ...], Any]) -> Callable[[], None]:
    """Sets settings by path and returns a function restoring the original tree."""
    original = c.get_module_settings(module)
    tree = c.get_module_settings(module)
    for path, value in overrides.items():
        entry = _find_entry(tree, path)
        entry["active" if "active" in entry else "value"] = value
    c.set_module_settings(module, tree)
    return lambda: c.set_module_settings(module, original)


def ensure_in_world(c: MCBridgeClient, world: str) -> None:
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


# =============================================================================
# Arena
# =============================================================================

class Slot:
    """A cleared box with a stone floor at ARENA_Y - 1, spawn at its -X end facing +X."""

    def __init__(self, index: int, length: int = 56, half_z: int = 14) -> None:
        self.x0 = ARENA_X + index * SLOT_SPACING
        self.z = ARENA_Z
        self.length = length
        self.half_z = half_z

    def box(self) -> Tuple[int, int, int, int, int, int]:
        return (self.x0 - 4, ARENA_Y - 3, self.z - self.half_z, self.x0 + self.length, ARENA_Y + 12, self.z + self.half_z)

    def build(self, c: MCBridgeClient) -> None:
        # /fill only reaches loaded chunks: stand over the slot first (flying, so nothing falls while chunks load)
        cmd(c, "/gamemode creative")
        cmd(c, f"/tp @s {self.x0 + 0.5:.3f} {ARENA_Y + 4:.3f} {self.z + 0.5:.3f} -90 0")
        try:
            c.set_abilities(flying=True)
        except Exception:
            pass
        time.sleep(CHUNK_LOAD)
        x1, y1, z1, x2, y2, z2 = self.box()
        fill(c, x1, y1, z1, x2, y2, z2, "minecraft:air")
        fill(c, x1, ARENA_Y - 1, z1, x2, ARENA_Y - 1, z2, "minecraft:stone")

    def clear(self, c: MCBridgeClient) -> None:
        x1, y1, z1, x2, y2, z2 = self.box()
        fill(c, x1, y1, z1, x2, y2, z2, "minecraft:air")

    def spawn(self, c: MCBridgeClient, dy: float = 0.0) -> None:
        teleport(c, self.x0 + 0.5, ARENA_Y + dy, self.z + 0.5)
        time.sleep(SETTLE)


# =============================================================================
# Scenarios: each builds its terrain and returns (script, during, correction)
# =============================================================================

Scenario = Callable[[MCBridgeClient, Slot], Tuple[List[Step], Optional[Callable[[], None]], Optional[str]]]


def sc_sprint_jump(c: MCBridgeClient, s: Slot):
    return [step(10), step(40, "forward", "sprint", "jump"), step(10)], None, None


def sc_knockback(c: MCBridgeClient, s: Slot):
    cmd(c, "/gamemode survival")
    cmd(c, "/effect give @s minecraft:resistance 60 4 true")

    def hit() -> None:
        time.sleep(15 * TICK)
        cmd(c, "/damage @s 1 minecraft:generic")
        c.set_motion(-0.4, 0.36, 0.25)
        time.sleep(15 * TICK)
        c.set_motion(0.3, 0.3, -0.3)

    return [step(5), step(40, "forward", "sprint"), step(15)], hit, None


def sc_step_up(c: MCBridgeClient, s: Slot):
    y = ARENA_Y
    for i, block in enumerate(("minecraft:stone_slab", "minecraft:stone", "minecraft:stone_slab[type=top]")):
        x = s.x0 + 4 + i
        fill(c, x, y, s.z - 3, x, y, s.z + 3, block)
    fill(c, s.x0 + 7, y, s.z - 3, s.x0 + 12, y + 1, s.z + 3, "minecraft:stone")
    fill(c, s.x0 + 5, y + 1, s.z - 3, s.x0 + 6, y + 1, s.z + 3, "minecraft:stone_slab")
    return [step(5), step(40, "forward"), step(10)], None, None


def sc_water(c: MCBridgeClient, s: Slot):
    fill(c, s.x0 + 3, ARENA_Y - 2, s.z - 4, s.x0 + 20, ARENA_Y - 1, s.z + 4, "minecraft:water")
    return [step(5), step(30, "forward", "sprint"), step(20, "forward", "jump"), step(15)], None, None


def sc_ladder(c: MCBridgeClient, s: Slot):
    wall = s.x0 + 3
    fill(c, wall, ARENA_Y, s.z - 2, wall, ARENA_Y + 8, s.z + 2, "minecraft:stone")
    fill(c, wall - 1, ARENA_Y, s.z - 1, wall - 1, ARENA_Y + 7, s.z + 1, "minecraft:ladder[facing=west]")
    return [step(5), step(40, "forward", "jump"), step(10, "forward"), step(20)], None, None


def sc_jump_boost(c: MCBridgeClient, s: Slot):
    cmd(c, "/effect give @s minecraft:jump_boost 30 1 true")
    return [step(5), step(40, "forward", "sprint", "jump"), step(15)], None, None


def sc_slow_falling(c: MCBridgeClient, s: Slot):
    fill(c, s.x0, ARENA_Y, s.z - 1, s.x0 + 1, ARENA_Y + 6, s.z + 1, "minecraft:stone")
    teleport(c, s.x0 + 0.5, ARENA_Y + 7, s.z + 0.5)
    time.sleep(SETTLE)
    cmd(c, "/effect give @s minecraft:slow_falling 30 0 true")
    return [step(5), step(20, "forward"), step(50), step(10, "forward", "jump")], None, None


def correction(mode: str) -> Scenario:
    """KillAura rotating at an invulnerable, AI-less zombie with Rotations.MovementCorrection = `mode`."""

    def scenario(c: MCBridgeClient, s: Slot):
        cmd(c, f"/summon minecraft:zombie {s.x0 + 4} {ARENA_Y} {s.z + 3} "
               "{NoAI:1b,Invulnerable:1b,PersistenceRequired:1b,Silent:1b}")
        restore = apply_settings(c, "KillAura", {("Rotations", "MovementCorrection"): mode})
        c.enable_module("KillAura")
        time.sleep(0.5)
        script = [step(5), step(12, "forward", "sprint"), step(10, "left"), step(10, "back"), step(10, "right"), step(10)]

        def after() -> None:
            time.sleep(len_ticks(script) * TICK + 0.5)
            c.disable_module("KillAura")
            restore()

        return script, after, mode.upper()

    return scenario


def len_ticks(script: List[Step]) -> int:
    return sum(int(s["ticks"]) for s in script)


def remote(script: List[Step]) -> Scenario:
    return lambda c, s: (script, None, None)


def zig_zag() -> List[Step]:
    return [step(5)] + [step(5, "forward", "sprint", "left" if i % 2 == 0 else "right") for i in range(14)] + [step(5)]


def random_wasd(seed: int = 0x5EED) -> List[Step]:
    rng = random.Random(seed)
    combos = [("forward", "sprint"), ("forward",), ("back",), ("left",), ("right",), ("forward", "left", "sprint"),
              ("forward", "right", "sprint"), ("back", "left"), ("forward", "sprint", "jump"), ()]
    out = [step(5)]
    while len_ticks(out) < 120:
        out.append(step(rng.randint(5, 15), *rng.choice(combos)))
    return out


SCENARIOS: Dict[str, Scenario] = {
    "sprint-jump": sc_sprint_jump,
    "knockback": sc_knockback,
    "step-up": sc_step_up,
    "water": sc_water,
    "ladder": sc_ladder,
    "jump-boost": sc_jump_boost,
    "slow-falling": sc_slow_falling,
    "correction-silent": correction("Silent"),
    "correction-strict": correction("Strict"),
    "remote-straight-sprint": remote([step(5), step(80, "forward", "sprint"), step(5)]),
    "remote-stop-and-go": remote([step(5)] + [step(10, "forward", "sprint") if i % 2 == 0 else step(10) for i in range(10)]),
    "remote-strafe-reversals": remote(
        [step(5)] + [step(10, "forward", "sprint", "left" if i % 2 == 0 else "right") for i in range(8)] + [step(5)]
    ),
    "remote-jump-spam": remote([step(5), step(80, "forward", "sprint", "jump"), step(5)]),
    "remote-zig-zag": remote(zig_zag()),
    "remote-random-wasd": remote(random_wasd()),
}


# =============================================================================
# Recording
# =============================================================================

def _near(path_box: Tuple[float, ...], min_y: int, sec: Dict[str, Any]) -> bool:
    x1, y1, z1, x2, y2, z2 = path_box
    sx, sy, sz = sec["cx"] * 16, min_y + sec["sec"] * 16, sec["cz"] * 16
    return sx <= x2 and sx + 16 > x1 and sy <= y2 and sy + 16 > y1 and sz <= z2 and sz + 16 > z1


def install_fixture(src: Path, dst: Path) -> None:
    """Copies a trace keeping only sections within PRUNE_MARGIN blocks of the recorded path (fixtures stay small)."""
    lines = [json.loads(line) for line in src.read_text().splitlines() if line.strip()]
    header, rows = lines[0], lines[1:]
    points = [(r[k]["x"], r[k]["y"], r[k]["z"]) for r in rows for k in ("post", "pre") if k in r]
    m = PRUNE_MARGIN
    box = (min(p[0] for p in points) - m, min(p[1] for p in points) - m, min(p[2] for p in points) - m,
           max(p[0] for p in points) + m, max(p[1] for p in points) + m, max(p[2] for p in points) + m)
    keep = lambda secs: [x for x in secs if _near(box, header["minY"], x)]  # noqa: E731
    header["sections"] = keep(header["sections"])
    out = [header]
    for r in rows:
        if "control" not in r:
            r["sections"] = keep(r.get("sections", []))
            if not r["sections"] and "scene" not in r:
                continue
        out.append(r)
    dst.write_text("".join(json.dumps(o, separators=(",", ":")) + "\n" for o in out))


def record(c: MCBridgeClient, index: int, name: str, install: bool) -> bool:
    slot = Slot(index)
    slot.build(c)
    cmd(c, "/gamemode creative")
    cmd(c, "/effect clear @s")
    slot.spawn(c)
    ok = False
    open_session = False
    try:
        script, during, corr = SCENARIOS[name](c, slot)
        time.sleep(0.5)  # block updates still in flight are re-sent as section updates anyway
        trace(c, "start", name=name, correction=corr)
        open_session = True
        trace(c, "script", script=script)
        if during:
            during()
        deadline = time.time() + len_ticks(script) * TICK * 3 + 5
        while time.time() < deadline and int(trace(c, "status").get("scriptTicksLeft", 0)) > 0:
            time.sleep(0.25)
        time.sleep(0.3)
        res = trace(c, "stop")
        open_session = False
        ticks = int(res.get("ticks", 0))
        ok = ticks >= len_ticks(script) * 0.9 and bool(res.get("path"))
        print(f"[{'PASS' if ok else 'FAIL'}] {name}: {ticks} ticks -> {res.get('path')}", flush=True)
        if ok and install:
            FIXTURE_DIR.mkdir(parents=True, exist_ok=True)
            install_fixture(RECORDED_DIR / f"{name}.jsonl", FIXTURE_DIR / f"{name}.jsonl")
    finally:
        try:
            trace(c, "script", script=[])
        except Exception:
            pass
        if open_session:
            # A scenario that raised must not leave the client-side session open: every later start would fail
            # with "already recording". The partial trace is written to run/ but never installed.
            try:
                trace(c, "stop")
            except Exception as e:
                print(f"[!] {name}: could not stop the trace session: {e}", flush=True)
        cmd(c, "/kill @e[type=minecraft:zombie,distance=..64]")
        cmd(c, "/effect clear @s")
        cmd(c, "/gamemode creative")
        slot.clear(c)
    return ok


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("scenarios", nargs="*", help="scenario names (default: all)")
    ap.add_argument("--world", default=WORLD)
    ap.add_argument("--no-install", action="store_true", help="do not copy traces into the JUnit fixtures")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--install-only", action="store_true", help="only install already-recorded traces")
    args = ap.parse_args()
    if args.list:
        print("\n".join(SCENARIOS))
        return 0
    names = args.scenarios or list(SCENARIOS)
    unknown = [n for n in names if n not in SCENARIOS]
    if unknown:
        print(f"unknown scenarios: {unknown}", file=sys.stderr)
        return 2

    if args.install_only:
        FIXTURE_DIR.mkdir(parents=True, exist_ok=True)
        for name in names:
            install_fixture(RECORDED_DIR / f"{name}.jsonl", FIXTURE_DIR / f"{name}.jsonl")
        return 0

    c = MCBridgeClient.auto_detect().wait_until_ready()
    ensure_in_world(c, args.world)
    disabled = disable_interfering(c)
    if disabled:
        print(f"[*] disabled: {', '.join(disabled)}", flush=True)
    failed = 0
    try:
        for i, name in enumerate(names):
            if not record(c, i, name, not args.no_install):
                failed += 1
    finally:
        for name in disabled:
            try:
                c.enable_module(name)
            except Exception:
                pass
    print(f"{len(names) - failed}/{len(names)} traces recorded", flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
