#!/usr/bin/env python3
"""
Live end-to-end checks for the always-on Tungsten world/scene sync and the module tick simulations
that run on it (MeteorBounce / Frankenstein).

Scenarios (each prints [PASS]/[FAIL] lines with measured values; exit code is non-zero on any FAIL):
  1. Always-on scene sync with ModuleBaritone disabled: `scene.alwaysOnSync`, `scene.loadedChunks`,
     `/worldborder set` -> `scene.worldBorderRadius` (restored after), boat + shulker ->
     `scene.solidColliders`, flowing water -> `scene.fluidFlowCells`, end crystal -> `scene.activeExplosives`.
  2. Tier 1 PlayerSimulationCache on native ticks: `totalSimTicks` rises while Parkour simulates with
     Baritone off; SafeWalk + AutoWalk toward a 24-block ledge -> the player does not fall.
  3. AutoDodge native evasion: an arrow blocked by a 2-high wall -> no movement; an open arrow with lava
     on -X -> dodges >= 0.6 m toward +X, never touches lava, takes no damage.
  4. HoleSnap reachability ranking: a closer obsidian hole walled off by a 2-high wall loses to a farther
     open one, in Mode=LegitInput and Mode=VelocityPull.
  5. SmartUtility SafeWalkAssist momentum lookahead: sliding on blue ice toward a 24-block drop is
     clamped at the edge (with a no-assist control run that must slide off).

Everything is built in a dedicated arena around x=2000..2200, z=2000, y=200 (far from spawn), set up in
creative; survival is used only for the lava dodge, on a platform, with Resistance II. Every scenario
restores the blocks it placed, the entities it summoned and the modules/settings it changed.

Connects to an already-running client (it never launches one). Run from scripts/:
    python3 test_module_tick_sim.py [1..5] [--world NAME] [--settle SECONDS]
"""

from __future__ import annotations

import argparse
import math
import sys
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient

WORLD = "New World (1)"
ARENA_X = 2000
ARENA_Z = 2000
ARENA_Y = 200
# Each scenario gets its own slot along +X so leftovers of one can never touch the next
SLOT_SPACING = 40
DEFAULT_BORDER_DIAMETER = 59999968.0
CATCH_DROP = 25  # catch platform this many blocks below the floor: a 24-block (lethal) drop, but recoverable
# Small pad the player waits on between scenarios, so clearing an arena never leaves it falling
LOBBY = (ARENA_X - 20, ARENA_Z)

# Modules this suite toggles; their state is recorded at start and restored at the end
BARITONE = "Baritone"
SAFEWALK = "SafeWalk"
PARKOUR = "Parkour"
AUTOWALK = "AutoWalk"
AUTODODGE = "AutoDodge"
HOLESNAP = "HoleSnap"
SMARTUTILITY = "SmartUtility"
TOUCHED_MODULES = (BARITONE, SAFEWALK, PARKOUR, AUTOWALK, AUTODODGE, HOLESNAP, SMARTUTILITY)

# Steering modules (test_tungsten_automation.disable_interfering) plus every local-physics mutator that
# makes NativeSimulationGate.canUseForPlayer refuse native ticks (LOCAL_MOVEMENT_MUTATORS + avoidhazards /
# antivoid), plus modules that make AutoDodge stand down (blink, scaffold)
INTERFERING_BASES = (
    "scaffold", "thundercrystal", "autoanchor", "pistonaura", "killaura", "flight", "fly", "speed",
    "freecam", "infinityminer", "excavator", "aimassist", "bowaimbot", "strafe", "targetstrafe",
    "terrainspeed", "fastclimb", "elytrafly", "elytraflight", "spider", "jesus", "liquidwalk", "airjump",
    "phase", "blockwalk", "clicktp", "longjump", "anchor", "step", "highjump", "noclip", "slippy", "glide",
    "boatfly", "jetpack", "dolphin", "fastladder", "bunnyhop", "extraelytra", "antiwaterpush", "noweb",
    "parkourhack", "avoidhazards", "antivoid", "blink", "timer", "sneak",
)

results: List[Tuple[str, bool, str]] = []


# =============================================================================
# Generic helpers (same shapes as test_tungsten_automation.py / test_families.py)
# =============================================================================

def check(name: str, ok: bool, detail: str = "") -> bool:
    results.append((name, bool(ok), str(detail)))
    tag = "PASS" if ok else "FAIL"
    suffix = f": {detail}" if detail else ""
    print(f"[{tag}] {name}{suffix}", flush=True)
    return bool(ok)


def failures() -> int:
    return sum(1 for r in results if not r[1])


def wait_for(predicate: Callable[[], bool], timeout: float = 10.0, interval: float = 0.2) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            if predicate():
                return True
        except Exception:
            pass
        time.sleep(interval)
    return False


def t_status(c: MCBridgeClient) -> Dict[str, Any]:
    return c.request("GET", "/tungsten/status") or {}


def t_throttle(c: MCBridgeClient, **kwargs: Any) -> Dict[str, Any]:
    return c.request("POST", "/tungsten/throttle", kwargs) or {}


def scene(c: MCBridgeClient) -> Dict[str, Any]:
    return t_status(c).get("scene") or {}


def sim_ticks(c: MCBridgeClient) -> int:
    return int(t_status(c).get("totalSimTicks", 0) or 0)


def cmd(c: MCBridgeClient, text: str) -> None:
    res = c.execute_command(text) or {}
    if res.get("success") is False:
        print(f"[!] command failed: {text} -> {res.get('error')}", flush=True)


def player(c: MCBridgeClient) -> Dict[str, Any]:
    return c.get_player() or {}


def pos(c: MCBridgeClient) -> Tuple[float, float, float]:
    p = player(c).get("position") or {}
    return float(p.get("x", 0.0)), float(p.get("y", 0.0)), float(p.get("z", 0.0))


def health(c: MCBridgeClient) -> float:
    p = player(c)
    return float(p.get("actualHealth", p.get("health", 0.0)) or 0.0)


def screenshot_if_failed(c: MCBridgeClient, tag: str, failures_before: int) -> None:
    if failures() <= failures_before:
        return
    try:
        print(f"[*] failure screenshot: {c.screenshot(tag)}", flush=True)
    except Exception as exc:  # the screenshot is a diagnostic only
        print(f"[-] screenshot failed: {exc}", flush=True)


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


# =============================================================================
# Modules & settings
# =============================================================================

def module_enabled(c: MCBridgeClient, name: str) -> Optional[bool]:
    try:
        return bool(c.get_module(name).get("enabled"))
    except Exception:
        return None


def set_module(c: MCBridgeClient, name: str, enabled: bool) -> None:
    if enabled:
        c.enable_module(name)
    else:
        c.disable_module(name)


def quiesce(c: MCBridgeClient, keep: Sequence[str] = ()) -> None:
    """Disables every module this suite toggles (Baritone stays off for the whole suite)."""
    for name in TOUCHED_MODULES:
        if name in keep:
            continue
        try:
            c.disable_module(name)
        except Exception:
            pass


def disable_interfering(c: MCBridgeClient) -> List[str]:
    disabled: List[str] = []
    touched = {m.lower() for m in TOUCHED_MODULES}
    try:
        for m in c.get_modules() or []:
            name = m.get("name", "")
            base = name.lower().replace(" ", "").split("-")[0]
            if m.get("enabled") and base in INTERFERING_BASES and base not in touched:
                c.disable_module(name)
                disabled.append(name)
    except Exception:
        pass
    return disabled


def _find_entry(tree: Dict[str, Any], path: Sequence[str]) -> Dict[str, Any]:
    node = tree
    for part in path:
        children = node.get("value")
        if not isinstance(children, list):
            raise KeyError(f"'{part}': parent '{node.get('name')}' has no child values")
        match = next((v for v in children if isinstance(v, dict) and v.get("name") == part), None)
        if match is None:
            names = [v.get("name") for v in children if isinstance(v, dict)]
            raise KeyError(f"setting '{part}' not found under '{node.get('name')}' (have {names})")
        node = match
    return node


def _entry_value(entry: Dict[str, Any]) -> Any:
    # A ModeValueGroup (choices(...)) carries its selection in "active"; everything else in "value"
    return entry["active"] if "active" in entry else entry.get("value")


def apply_settings(c: MCBridgeClient, module: str, overrides: Dict[Tuple[str, ...], Any]) -> Callable[[], None]:
    """
    Sets settings by path, e.g. {("Mode",): "LegitInput", ("AllowRotationChange", "Enabled"): False}, verifies
    they took (the PUT only logs failures server-side) and returns a function that PUTs the original tree back.
    """
    original = c.get_module_settings(module)
    tree = c.get_module_settings(module)
    for path, value in overrides.items():
        entry = _find_entry(tree, path)
        if "active" in entry:
            entry["active"] = value
        else:
            entry["value"] = value
    c.set_module_settings(module, tree)

    def restore() -> None:
        try:
            c.set_module_settings(module, original)
        except Exception as exc:
            print(f"[!] could not restore {module} settings: {exc}", flush=True)

    after = c.get_module_settings(module)
    for path, value in overrides.items():
        got = _entry_value(_find_entry(after, path))
        if got != value:
            restore()
            raise RuntimeError(f"{module}.{'.'.join(path)} did not take: wanted {value!r}, got {got!r}")
    return restore


# =============================================================================
# World building
# =============================================================================

def slot_x(n: int) -> int:
    return ARENA_X + (n - 1) * SLOT_SPACING


def fill(c: MCBridgeClient, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str, extra: str = "") -> None:
    tail = f" {extra}" if extra else ""
    cmd(c, f"/fill {x1} {y1} {z1} {x2} {y2} {z2} {block}{tail}")


def clear_box(c: MCBridgeClient, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int) -> None:
    fill(c, x1, y1, z1, x2, y2, z2, "minecraft:air")


def kill_test_entities(c: MCBridgeClient) -> None:
    for etype in ("arrow", "oak_boat", "shulker", "end_crystal", "item"):
        cmd(c, f"/kill @e[type=minecraft:{etype},distance=..96]")


def teleport(c: MCBridgeClient, x: float, y: float, z: float, yaw: float = -90.0, pitch: float = 0.0) -> None:
    cmd(c, f"/tp @s {x:.3f} {y:.3f} {z:.3f} {yaw:.1f} {pitch:.1f}")
    try:
        c.set_abilities(flying=False)
        c.set_motion(0.0, 0.0, 0.0)
    except Exception:
        pass


def prepare_player(c: MCBridgeClient) -> None:
    """Alive, no screen open, creative (not flying), sane effects. Survival only after a platform exists."""
    if (player(c).get("actualHealth", 1) or 0) <= 0:
        c.player_action("RESPAWN")
        time.sleep(2.5)
    if (c.get_screen() or {}).get("open"):
        c.close_screen()
        time.sleep(0.3)
    cmd(c, "/gamemode creative")
    cmd(c, "/effect clear @s")
    cmd(c, "/effect give @s minecraft:resistance 600 1 true")


def floor_box(cx: int, cz: int, half_x: int, half_z: int, below: int = 3, above: int = 6) -> Tuple[int, int, int, int, int, int]:
    return (cx - half_x, ARENA_Y - below, cz - half_z, cx + half_x, ARENA_Y + above, cz + half_z)


def build_floor(c: MCBridgeClient, box: Tuple[int, int, int, int, int, int]) -> None:
    """Clears `box` and lays a stone floor at ARENA_Y - 1 across it."""
    clear_box(c, *box)
    fill(c, box[0], ARENA_Y - 1, box[2], box[3], ARENA_Y - 1, box[5], "minecraft:stone")


def lobby_box() -> Tuple[int, int, int, int, int, int]:
    return floor_box(LOBBY[0], LOBBY[1], half_x=2, half_z=2, below=1, above=3)


def to_lobby(c: MCBridgeClient) -> None:
    teleport(c, LOBBY[0] + 0.5, ARENA_Y, LOBBY[1] + 0.5)
    time.sleep(0.3)


def sample_motion(c: MCBridgeClient, seconds: float, interval: float = 0.05) -> Dict[str, Any]:
    """Polls the player for `seconds`; returns start/end/min/max positions and min health."""
    x0, y0, z0 = pos(c)
    out: Dict[str, Any] = {
        "start": (x0, y0, z0), "end": (x0, y0, z0), "minX": x0, "maxX": x0, "minY": y0,
        "maxDrift": 0.0, "minHealth": health(c), "samples": 0,
    }
    deadline = time.time() + seconds
    while time.time() < deadline:
        p = player(c)
        ppos = p.get("position") or {}
        x, y, z = float(ppos.get("x", x0)), float(ppos.get("y", y0)), float(ppos.get("z", z0))
        out["end"] = (x, y, z)
        out["minX"] = min(out["minX"], x)
        out["maxX"] = max(out["maxX"], x)
        out["minY"] = min(out["minY"], y)
        out["maxDrift"] = max(out["maxDrift"], math.hypot(x - x0, z - z0))
        out["minHealth"] = min(out["minHealth"], float(p.get("actualHealth", p.get("health", 0.0)) or 0.0))
        out["samples"] += 1
        time.sleep(interval)
    return out


# =============================================================================
# Scenario 1: always-on scene sync with ModuleBaritone disabled
# =============================================================================

def scenario1_scene_sync(c: MCBridgeClient) -> None:
    print("\n--- Scenario 1: Always-on TungstenWorldSync scene (ModuleBaritone disabled) ---", flush=True)
    bx, bz = slot_x(1), ARENA_Z
    before = failures()
    box = floor_box(bx, bz, half_x=14, half_z=14)
    orig_radius: Optional[float] = None
    try:
        build_floor(c, box)
        teleport(c, bx + 0.5, ARENA_Y, bz + 0.5)
        time.sleep(1.5)
        synced = wait_for(lambda: scene(c).get("alwaysOnSync") is True and int(scene(c).get("loadedChunks", 0)) > 0,
                          timeout=8.0)
        sc = scene(c)
        baritone_on = module_enabled(c, BARITONE)
        check("scene sync: alwaysOnSync true while ModuleBaritone is disabled",
              synced and sc.get("alwaysOnSync") is True and baritone_on is False,
              f"alwaysOnSync={sc.get('alwaysOnSync')} baritoneEnabled={baritone_on} uploadMicros={sc.get('uploadMicros')}")
        check("scene sync: loadedChunks > 0", int(sc.get("loadedChunks", 0)) > 0, f"loadedChunks={sc.get('loadedChunks')}")

        # World border: 20000 diameter -> radius 10000 (keeps the arena well inside wherever the centre is)
        if sc.get("alwaysOnSync") is True and sc.get("worldBorderRadius") is not None:
            orig_radius = float(sc["worldBorderRadius"])
        cmd(c, "/worldborder set 20000")
        border_ok = wait_for(lambda: abs(float(scene(c).get("worldBorderRadius", 0.0)) - 10000.0) < 0.5, timeout=5.0)
        check("scene sync: /worldborder set 20000 -> worldBorderRadius 10000",
              border_ok, f"worldBorderRadius={scene(c).get('worldBorderRadius')} (was {orig_radius})")
    finally:
        diameter = DEFAULT_BORDER_DIAMETER if orig_radius is None else min(orig_radius * 2.0, DEFAULT_BORDER_DIAMETER)
        diameter_txt = f"{diameter:.0f}" if abs(diameter - round(diameter)) < 1e-6 else f"{diameter:.3f}"
        cmd(c, f"/worldborder set {diameter_txt}")
        restored = wait_for(lambda: abs(float(scene(c).get("worldBorderRadius", 0.0)) - diameter / 2.0) < 0.5, timeout=5.0)
        check("scene sync: world border restored", restored,
              f"worldBorderRadius={scene(c).get('worldBorderRadius')} expected={diameter / 2.0}")

    try:
        # Solid colliders: a boat and a shulker within 8 blocks
        base_colliders = int(scene(c).get("solidColliders", 0))
        c.spawn_entity("minecraft:oak_boat", bx + 3.5, ARENA_Y, bz + 3.5)
        c.spawn_entity("minecraft:shulker", bx - 3.5, ARENA_Y, bz + 3.5, "{NoAI:1b,PersistenceRequired:1b}")
        need = max(2, base_colliders + 2)
        got_colliders = wait_for(lambda: int(scene(c).get("solidColliders", 0)) >= need, timeout=5.0)
        check("scene sync: boat + shulker within 8 blocks -> solidColliders >= 2",
              got_colliders, f"solidColliders={scene(c).get('solidColliders')} (baseline {base_colliders})")
        cmd(c, "/kill @e[type=minecraft:oak_boat,distance=..32]")
        cmd(c, "/kill @e[type=minecraft:shulker,distance=..32]")

        # Fluid flow: a water source 3 blocks away spreads into flowing water on the floor
        cmd(c, f"/setblock {bx + 3} {ARENA_Y} {bz} minecraft:water")
        got_fluid = wait_for(lambda: int(scene(c).get("fluidFlowCells", 0)) > 0, timeout=6.0)
        check("scene sync: flowing water next to the player -> fluidFlowCells > 0",
              got_fluid, f"fluidFlowCells={scene(c).get('fluidFlowCells')}")
        fill(c, bx - 10, ARENA_Y, bz - 10, bx + 14, ARENA_Y + 1, bz + 10, "minecraft:air", "replace minecraft:water")
        wait_for(lambda: int(scene(c).get("fluidFlowCells", 0)) == 0, timeout=4.0)

        # Explosives: an end crystal (cannot explode unless damaged; /kill removes it silently)
        c.spawn_entity("minecraft:end_crystal", bx - 4.5, ARENA_Y, bz - 4.5, "{ShowBottom:0b}")
        got_explosive = wait_for(lambda: int(scene(c).get("activeExplosives", 0)) >= 1, timeout=5.0)
        check("scene sync: end crystal within 24 blocks -> activeExplosives >= 1",
              got_explosive, f"activeExplosives={scene(c).get('activeExplosives')}")
        cmd(c, "/kill @e[type=minecraft:end_crystal,distance=..32]")
    finally:
        screenshot_if_failed(c, "module_tick_sim_s1", before)
        kill_test_entities(c)
        to_lobby(c)
        fill(c, bx - 10, ARENA_Y, bz - 10, bx + 14, ARENA_Y + 1, bz + 10, "minecraft:air", "replace minecraft:water")
        clear_box(c, *box)


# =============================================================================
# Scenario 2: Tier 1 native PlayerSimulationCache + SafeWalk ledge
# =============================================================================

def scenario2_tier1_safewalk(c: MCBridgeClient) -> None:
    print("\n--- Scenario 2: Tier 1 native PlayerSimulationCache (Parkour / SafeWalk, Baritone off) ---", flush=True)
    bx, bz = slot_x(2), ARENA_Z
    before = failures()
    run_len = 20
    edge_x = bx + run_len + 1  # runway blocks bx..bx+20, void from bx+21
    box = (bx - 4, ARENA_Y - CATCH_DROP - 1, bz - 6, bx + run_len + 10, ARENA_Y + 4, bz + 6)
    restores: List[Callable[[], None]] = []
    try:
        clear_box(c, *box)
        fill(c, bx, ARENA_Y - 1, bz - 1, bx + run_len, ARENA_Y - 1, bz + 1, "minecraft:stone")
        fill(c, edge_x - 3, ARENA_Y - CATCH_DROP, bz - 5, edge_x + 8, ARENA_Y - CATCH_DROP, bz + 5, "minecraft:stone")
        quiesce(c)
        teleport(c, bx + 1.5, ARENA_Y, bz + 0.5, yaw=-90.0)
        time.sleep(2.0)

        restores.append(apply_settings(c, SAFEWALK, {("Mode",): "Safe"}))
        c.enable_module(SAFEWALK)

        # Idle baseline (nothing that simulates is running, Baritone is off)
        idle0 = sim_ticks(c)
        time.sleep(1.0)
        idle_delta = sim_ticks(c) - idle0

        # Walk with Parkour on: Parkour asks PlayerSimulationCache for tick 1 every input tick while moving
        c.enable_module(PARKOUR)
        sim0 = sim_ticks(c)
        c.enable_module(AUTOWALK)
        time.sleep(1.2)
        sim1 = sim_ticks(c)
        c.disable_module(PARKOUR)  # well before the ledge, so Parkour never jumps off it
        walk_delta = sim1 - sim0
        st = t_status(c)
        check("tier1: totalSimTicks rises with Parkour simulating while ModuleBaritone is disabled",
              walk_delta > 0 and walk_delta > idle_delta and module_enabled(c, BARITONE) is False,
              f"parkourWalkDelta={walk_delta} idleDelta={idle_delta} simTicks/s={st.get('simulatedTicksPerSecond')} "
              f"baritoneEnabled={module_enabled(c, BARITONE)}")

        # Keep walking into the ledge with SafeWalk on
        reached = wait_for(lambda: pos(c)[0] >= edge_x - 0.5, timeout=8.0, interval=0.1)
        s = sample_motion(c, 2.0)
        ex, ey, _ = s["end"]
        check("tier1: SafeWalk + AutoWalk into a 24-block ledge -> player does not fall",
              reached and s["minY"] >= ARENA_Y - 0.05 and s["maxX"] <= edge_x + 0.35,
              f"reachedEdge={reached} end=({ex:.2f}, {ey:.2f}) minY={s['minY']:.2f} maxX={s['maxX']:.2f} edgeX={edge_x}")
    finally:
        for name in (AUTOWALK, PARKOUR, SAFEWALK):
            try:
                c.disable_module(name)
            except Exception:
                pass
        for restore in reversed(restores):
            restore()
        screenshot_if_failed(c, "module_tick_sim_s2", before)
        to_lobby(c)
        clear_box(c, *box)


# =============================================================================
# Scenario 3: AutoDodge native evasion (wall occlusion, lava side)
# =============================================================================

def _summon_incoming_arrow(c: MCBridgeClient, px: float, pz: float) -> None:
    """Arrow 10 m to -Z of the player, flying +Z at 1.6 m/tick; arrives ~0.9 m above the feet."""
    cmd(c, f"/summon minecraft:arrow {px:.2f} {ARENA_Y + 1.5:.2f} {pz - 10.0:.2f} "
           "{Motion:[0.0,0.05,1.6],damage:2.0d}")


def scenario3_autododge(c: MCBridgeClient) -> None:
    print("\n--- Scenario 3: AutoDodge native evasion (wall occlusion + lava side) ---", flush=True)
    bx, bz = slot_x(3), ARENA_Z
    before = failures()
    px, pz = bx + 0.5, bz + 0.5
    box = (bx - 8, ARENA_Y - 3, bz - 14, bx + 8, ARENA_Y + 5, bz + 8)
    restores: List[Callable[[], None]] = []
    prev_idle_dodge = t_status(c).get("idleProjectileDodge")
    try:
        clear_box(c, *box)
        fill(c, bx - 8, ARENA_Y - 1, bz - 14, bx + 8, ARENA_Y - 1, bz + 8, "minecraft:stone")
        # 2-high wall across the arrow's path, 3.5 m in front of the player
        fill(c, bx - 3, ARENA_Y, bz - 3, bx + 3, ARENA_Y + 1, bz - 3, "minecraft:stone")
        quiesce(c)
        # The Tungsten idle dodge would also move the player; only AutoDodge may act here
        t_throttle(c, idleProjectileDodge=False)
        restores.append(apply_settings(c, AUTODODGE, {
            ("AllowRotationChange", "Enabled"): False,
            ("AllowTimer", "Enabled"): False,
        }))
        teleport(c, px, ARENA_Y, pz, yaw=180.0)  # facing -Z (toward the arrow): +X is a right strafe
        time.sleep(1.5)
        c.enable_module(AUTODODGE)
        time.sleep(0.6)

        # A: arrow blocked by the wall -> AutoDodge must not move
        _summon_incoming_arrow(c, px, pz)
        s = sample_motion(c, 1.5)
        check("autododge: arrow blocked by a 2-high wall -> horizontal drift < 0.05 m over 1.5 s",
              s["maxDrift"] < 0.05, f"maxDrift={s['maxDrift']:.3f} m samples={s['samples']}")

        c.disable_module(AUTODODGE)
        cmd(c, "/kill @e[type=minecraft:arrow,distance=..64]")
        clear_box(c, bx - 3, ARENA_Y, bz - 3, bx + 3, ARENA_Y + 1, bz - 3)

        # B: open arrow, lava trench on -X (stone bed so it cannot drain into the void)
        fill(c, bx - 4, ARENA_Y - 2, bz - 4, bx, ARENA_Y - 2, bz + 4, "minecraft:stone")
        fill(c, bx - 3, ARENA_Y - 1, bz - 3, bx - 1, ARENA_Y - 1, bz + 3, "minecraft:lava")
        lava_edge_x = float(bx)  # lava occupies x < bx; the player's box starts at x - 0.3
        teleport(c, px, ARENA_Y, pz, yaw=180.0)
        time.sleep(1.0)
        cmd(c, "/gamemode survival")
        cmd(c, "/effect clear @s")
        cmd(c, "/effect give @s minecraft:resistance 600 1 true")  # damage still registers (40% off)
        cmd(c, "/effect give @s minecraft:instant_health 1 10 true")
        time.sleep(1.0)
        c.enable_module(AUTODODGE)
        time.sleep(0.6)
        h0 = health(c)
        x0 = pos(c)[0]
        _summon_incoming_arrow(c, px, pz)
        s = sample_motion(c, 1.5)
        time.sleep(0.3)
        x1, y1, z1 = pos(c)
        moved = x1 - x0
        check("autododge: open arrow with lava on -X -> displaced >= 0.6 m toward +X",
              moved >= 0.6, f"dx={moved:+.2f} m end=({x1:.2f}, {y1:.2f}, {z1:.2f}) maxDrift={s['maxDrift']:.2f}")
        check("autododge: never touched the lava side",
              s["minX"] - 0.3 >= lava_edge_x and s["minY"] >= ARENA_Y - 0.05,
              f"minX={s['minX']:.2f} (box edge {s['minX'] - 0.3:.2f}, lava below x<{lava_edge_x:.0f}) minY={s['minY']:.2f}")
        check("autododge: not hit and no lava/fire damage (health never dropped)",
              s["minHealth"] >= h0 - 0.01, f"health {h0:.1f} -> min {s['minHealth']:.1f}")
    finally:
        try:
            c.disable_module(AUTODODGE)
        except Exception:
            pass
        cmd(c, "/gamemode creative")
        cmd(c, "/effect give @s minecraft:fire_resistance 10 0 true")
        for restore in reversed(restores):
            restore()
        if prev_idle_dodge is not None:
            t_throttle(c, idleProjectileDodge=bool(prev_idle_dodge))
        screenshot_if_failed(c, "module_tick_sim_s3", before)
        to_lobby(c)
        cmd(c, "/kill @e[type=minecraft:arrow,distance=..96]")
        fill(c, box[0], box[1], box[2], box[3], box[4], box[5], "minecraft:air", "replace minecraft:lava")
        clear_box(c, *box)


# =============================================================================
# Scenario 4: HoleSnap simulated-reachability ranking
# =============================================================================

def _build_safe_hole(c: MCBridgeClient, hx: int, hz: int) -> None:
    """1x1 pit at (hx, ARENA_Y - 1, hz): obsidian floor + 4 obsidian sides, feet and head air."""
    fill(c, hx - 1, ARENA_Y - 2, hz - 1, hx + 1, ARENA_Y - 1, hz + 1, "minecraft:obsidian")
    cmd(c, f"/setblock {hx} {ARENA_Y - 1} {hz} minecraft:air")
    cmd(c, f"/setblock {hx} {ARENA_Y} {hz} minecraft:air")


def scenario4_holesnap(c: MCBridgeClient) -> None:
    print("\n--- Scenario 4: HoleSnap ranks holes by simulated reachability ---", flush=True)
    bx, bz = slot_x(4), ARENA_Z
    before = failures()
    start = (bx + 0.5, ARENA_Y, bz + 0.5)
    walled = (bx + 3, bz)  # 3.0 m away, enclosed by a 2-high stone ring: never enterable
    open_hole = (bx - 4, bz)  # 4.0 m away, open
    hole_y = ARENA_Y - 1
    box = floor_box(bx, bz, half_x=9, half_z=7)
    try:
        build_floor(c, box)
        _build_safe_hole(c, *walled)
        _build_safe_hole(c, *open_hole)
        wx, wz = walled
        fill(c, wx - 2, ARENA_Y, wz - 2, wx + 2, ARENA_Y + 1, wz + 2, "minecraft:stone")
        fill(c, wx - 1, ARENA_Y, wz - 1, wx + 1, ARENA_Y + 1, wz + 1, "minecraft:air")
        quiesce(c)
        time.sleep(1.5)

        for mode in ("LegitInput", "VelocityPull"):
            teleport(c, *start, yaw=-90.0)  # facing the walled hole
            time.sleep(1.2)
            restore = apply_settings(c, HOLESNAP, {
                ("Mode",): mode,
                ("AutoDisable",): True,
                ("DisableIfNoHole",): False,
                ("SearchRange",): 6,
                # 4 m at ~0.22 m/tick walking + braking + the drop fits in 30 ticks; the ring never does
                ("PredictTicks",): 30,
            })
            try:
                c.enable_module(HOLESNAP)
                settled = wait_for(lambda: module_enabled(c, HOLESNAP) is False, timeout=10.0, interval=0.15)
                time.sleep(0.5)
                x, y, z = pos(c)
                d_open = math.hypot(x - (open_hole[0] + 0.5), z - (open_hole[1] + 0.5))
                d_walled = math.hypot(x - (walled[0] + 0.5), z - (walled[1] + 0.5))
                check(f"holesnap [{mode}]: ends in the farther open hole, not the walled closer one",
                      d_open < 0.25 and abs(y - hole_y) < 0.05,
                      f"end=({x:.2f}, {y:.2f}, {z:.2f}) dOpen={d_open:.2f} dWalled={d_walled:.2f} "
                      f"holeY={hole_y} autoDisabled={settled}")
            finally:
                try:
                    c.disable_module(HOLESNAP)
                except Exception:
                    pass
                restore()
    finally:
        try:
            c.disable_module(HOLESNAP)
        except Exception:
            pass
        screenshot_if_failed(c, "module_tick_sim_s4", before)
        to_lobby(c)
        clear_box(c, *box)


# =============================================================================
# Scenario 5: SmartUtility SafeWalkAssist on blue ice
# =============================================================================

def _slide_toward_edge(c: MCBridgeClient, sx: float, sz: float, edge_x: int) -> Dict[str, Any]:
    teleport(c, sx, ARENA_Y, sz, yaw=-90.0)
    time.sleep(1.2)
    # Blue ice keeps ~90% of horizontal speed per tick: 0.9 m/tick slides ~9 m, past the edge 6.5 m away
    c.set_motion(0.9, 0.0, 0.0)
    s = sample_motion(c, 3.5)
    s["edgeX"] = edge_x
    return s


def scenario5_smartutility_ice(c: MCBridgeClient) -> None:
    print("\n--- Scenario 5: SmartUtility SafeWalkAssist momentum lookahead on blue ice ---", flush=True)
    bx, bz = slot_x(5), ARENA_Z
    before = failures()
    run_len = 12
    edge_x = bx + run_len + 1  # blue ice bx..bx+12, void from bx+13
    sx, sz = edge_x - 6.5, bz + 0.5
    box = (bx - 4, ARENA_Y - CATCH_DROP - 1, bz - 6, bx + run_len + 12, ARENA_Y + 4, bz + 6)
    restores: List[Callable[[], None]] = []
    try:
        clear_box(c, *box)
        fill(c, bx, ARENA_Y - 1, bz - 1, bx + run_len, ARENA_Y - 1, bz + 1, "minecraft:blue_ice")
        fill(c, edge_x - 3, ARENA_Y - CATCH_DROP, bz - 5, edge_x + 10, ARENA_Y - CATCH_DROP, bz + 5, "minecraft:stone")
        quiesce(c)
        time.sleep(1.5)

        # Control: no assist at all -> the same push must carry the player off (proves the setup bites)
        ctrl = _slide_toward_edge(c, sx, sz, edge_x)
        check("smartutility control: same slide without SafeWalkAssist leaves the runway",
              ctrl["minY"] < ARENA_Y - 1.0,
              f"minY={ctrl['minY']:.2f} maxX={ctrl['maxX']:.2f} edgeX={edge_x}")

        restores.append(apply_settings(c, SMARTUTILITY, {("SafeWalkAssist",): True}))
        c.enable_module(SMARTUTILITY)
        time.sleep(0.5)
        s = _slide_toward_edge(c, sx, sz, edge_x)
        ex, ey, _ = s["end"]
        check("smartutility: blue-ice slide toward a 24-block drop is clamped at the edge (y unchanged)",
              s["minY"] >= ARENA_Y - 0.05 and s["maxX"] <= edge_x + 0.35,
              f"end=({ex:.2f}, {ey:.2f}) minY={s['minY']:.2f} maxX={s['maxX']:.2f} edgeX={edge_x} "
              f"slid={s['maxX'] - sx:.2f} m")
    finally:
        try:
            c.disable_module(SMARTUTILITY)
        except Exception:
            pass
        for restore in reversed(restores):
            restore()
        screenshot_if_failed(c, "module_tick_sim_s5", before)
        to_lobby(c)
        clear_box(c, *box)


# =============================================================================
# Main
# =============================================================================

SCENARIOS = {
    1: ("Scenario 1: always-on scene sync", scenario1_scene_sync),
    2: ("Scenario 2: Tier 1 sim ticks + SafeWalk ledge", scenario2_tier1_safewalk),
    3: ("Scenario 3: AutoDodge wall occlusion + lava", scenario3_autododge),
    4: ("Scenario 4: HoleSnap reachability", scenario4_holesnap),
    5: ("Scenario 5: SmartUtility blue ice", scenario5_smartutility_ice),
}


def main() -> int:
    parser = argparse.ArgumentParser(description="Live checks for always-on scene sync and module tick simulations")
    parser.add_argument("scenarios", nargs="*", type=int, help="Scenario numbers to run (1-5, default all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    parser.add_argument("--settle", type=float, default=10.0,
                        help="Seconds to wait after the client reports ready (adapters register late)")
    args = parser.parse_args()

    print("=" * 72, flush=True)
    print("MeteorBounce / Frankenstein: Module Tick Simulation Live Suite", flush=True)
    print("=" * 72, flush=True)

    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
        c.ping()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}", flush=True)
        return 1

    print(f"[*] Client ready; settling {args.settle:.0f} s for late adapter registration...", flush=True)
    time.sleep(max(0.0, args.settle))
    ensure_in_world(c, world=args.world)

    registered = {m.get("name") for m in (c.get_modules() or [])}
    missing = [m for m in TOUCHED_MODULES if m not in registered]
    if missing:
        check("required modules registered", False, f"missing={missing}")
        return 1

    start_player = player(c)
    start_pos = start_player.get("position") or {}
    start_mode = str(start_player.get("gameMode") or "creative").lower()
    module_states = {m: module_enabled(c, m) for m in TOUCHED_MODULES}
    module_states[BARITONE] = module_enabled(c, BARITONE)
    prev_idle_dodge = t_status(c).get("idleProjectileDodge")

    fx1, fx2 = ARENA_X - 32, slot_x(len(SCENARIOS)) + 48
    fz1, fz2 = ARENA_Z - 32, ARENA_Z + 32
    disabled: List[str] = []
    try:
        disabled = disable_interfering(c)
        if disabled:
            print(f"[*] Temporarily disabled interfering modules: {', '.join(disabled)}", flush=True)
        c.disable_module(BARITONE)
        quiesce(c)
        prepare_player(c)
        cmd(c, f"/forceload add {fx1} {fz1} {fx2} {fz2}")
        time.sleep(1.5)
        build_floor(c, lobby_box())
        to_lobby(c)
        time.sleep(3.0)

        selected = args.scenarios or sorted(SCENARIOS)
        for num in selected:
            if num not in SCENARIOS:
                print(f"[-] Unknown scenario number: {num}", flush=True)
                continue
            title, fn = SCENARIOS[num]
            try:
                prepare_player(c)
                fn(c)
            except Exception as exc:  # a crashed scenario counts as a failure; keep going
                check(f"{title} (uncaught exception)", False, repr(exc))
            finally:
                quiesce(c)
                kill_test_entities(c)
    finally:
        # Restore modules, Tungsten idle dodge, player and chunk loading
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
        if prev_idle_dodge is not None:
            try:
                t_throttle(c, idleProjectileDodge=bool(prev_idle_dodge))
            except Exception:
                pass
        cmd(c, "/effect clear @s")
        if start_pos:
            # Back where the run started, then remove the lobby pad (never while standing on it)
            yaw = float(start_player.get("yaw") or 0.0)
            pitch = float(start_player.get("pitch") or 0.0)
            teleport(c, float(start_pos.get("x", 0.0)), float(start_pos.get("y", 0.0)), float(start_pos.get("z", 0.0)),
                     yaw=yaw, pitch=pitch)
            time.sleep(1.0)
            clear_box(c, *lobby_box())
        if start_mode in ("survival", "creative", "adventure", "spectator"):
            cmd(c, f"/gamemode {start_mode}")
        cmd(c, f"/forceload remove {fx1} {fz1} {fx2} {fz2}")

    total = len(results)
    passed = sum(1 for r in results if r[1])
    failed = total - passed
    print("\n" + "=" * 72, flush=True)
    print(f"Summary: {passed}/{total} checks PASSED, {failed} FAILED", flush=True)
    print("=" * 72, flush=True)
    return 0 if failed == 0 and total > 0 else 1


if __name__ == "__main__":
    sys.exit(main())
