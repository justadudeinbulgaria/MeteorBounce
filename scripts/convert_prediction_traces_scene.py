#!/usr/bin/env python3
"""
One-off migration of the committed prediction traces to the scene-carrying trace format (spec 2026-11-15
tungsten-prediction-core, 9.2): adds the header `scene` and a `{epoch, sections: [], scene}` line before every tick
whose scene differs from the previous tick's, as PredictionTraceRecorder now records them.

The live engine gets horizontal fluid currents only from WorldScenePacker's fluid-flow cells (the archetype table
carries flow 0), so traces recorded before the change replay without any current. This script rebuilds the cells the
recorder would have written: for each tick it scans the same window around the tick's start block (dy -3..4,
dx/dz -6..6, at most 256 cells) and evaluates vanilla `FlowingFluid.getFlow` on the recorded sections and archetypes.

Limits of the reconstruction (the archetype table is all that survives of the block states):
  * a level-8 cell is taken to be a source; falling water (also level 8) only differs when the cell has the same
    fluid above it, a non-zero gradient and a sturdy side face. Such cells are counted and reported per trace.
  * `blocksMotion()` is approximated by "shape kind is not EMPTY and the block is not a cobweb".
  * the world border is the vanilla default (+-29999984) and ultrawarm is false (overworld recordings).

Usage (from scripts/):  python3 convert_prediction_traces_scene.py [fixture.jsonl ...]
Default: every LiquidBounce/src/test/resources/prediction-traces/live/*.jsonl. Already converted files are skipped.
"""

from __future__ import annotations

import base64
import json
import math
import struct
import sys
from pathlib import Path
from typing import Dict, List, Optional, Tuple

FIXTURE_DIR = Path(__file__).resolve().parent.parent / "LiquidBounce" / "src" / "test" / "resources" / "prediction-traces" / "live"

PROPS_BYTES = 64
VF_WATER = 1 << 0
VF_LAVA = 1 << 1
VF_COBWEB = 1 << 6
SHAPE_EMPTY = 0
SHAPE_FULL_CUBE = 1
FLUID_RADIUS_XZ = 6
FLUID_BELOW = 3
FLUID_ABOVE = 4
MAX_FLUID_CELLS = 256
VANILLA_BORDER = 29999984.0
# Direction.Plane.HORIZONTAL: NORTH, EAST, SOUTH, WEST as (stepX, stepZ)
HORIZONTAL = ((0, -1), (1, 0), (0, 1), (-1, 0))


def f32(v: float) -> float:
    return struct.unpack("<f", struct.pack("<f", v))[0]


class Props:
    def __init__(self, raw: bytes) -> None:
        self.shape, _meta, self.level = struct.unpack_from("<BBB", raw, 0)
        self.flags = struct.unpack_from("<I", raw, 12)[0]

    @property
    def fluid(self) -> int:
        """0 none, 1 water, 2 lava."""
        if self.level == 0:
            return 0
        return 1 if self.flags & VF_WATER else (2 if self.flags & VF_LAVA else 0)


class World:
    def __init__(self, header: Dict) -> None:
        raw = base64.b64decode(header["archetypes"])
        self.props = [Props(raw[i:i + PROPS_BYTES]) for i in range(0, len(raw), PROPS_BYTES)]
        self.air = self.props[0]
        self.min_y = header["minY"]
        self.sections: Dict[Tuple[int, int, int], Tuple[int, ...]] = {}
        self.put(header["sections"])

    def put(self, sections: List[Dict]) -> None:
        for s in sections:
            self.sections[(s["cx"], s["cz"], s["sec"])] = struct.unpack("<4096H", base64.b64decode(s["ids"]))

    def at(self, x: int, y: int, z: int) -> Props:
        ids = self.sections.get((x >> 4, z >> 4, (y - self.min_y) >> 4))
        if ids is None:
            return self.air
        i = ids[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)]
        return self.props[i] if i < len(self.props) else self.air


def own_height(p: Props) -> float:
    return f32(p.level / 9.0) if p.fluid else 0.0


def blocks_motion(p: Props) -> bool:
    return p.shape != SHAPE_EMPTY and not (p.flags & VF_COBWEB)


def normalize(x: float, y: float, z: float) -> Tuple[float, float, float]:
    d = math.sqrt(x * x + y * y + z * z)
    return (0.0, 0.0, 0.0) if d < f32(1.0e-5) else (x / d, y / d, z / d)


def get_flow(w: World, x: int, y: int, z: int, cell: Props, falling: bool) -> Tuple[float, float]:
    """FlowingFluid.getFlow (MC 26.2 Mojmap), on archetypes."""
    own = own_height(cell)
    affects = lambda p: p.fluid == 0 or p.fluid == cell.fluid  # noqa: E731
    fx = fz = 0.0
    for sx, sz in HORIZONTAL:
        n = w.at(x + sx, y, z + sz)
        if not affects(n):
            continue
        nh = own_height(n)
        d = 0.0
        if nh == 0.0:
            if not blocks_motion(n):
                below = w.at(x + sx, y - 1, z + sz)
                if affects(below):
                    bh = own_height(below)
                    if bh > 0.0:
                        d = f32(own - f32(bh - f32(0.8888889)))
        elif nh > 0.0:
            d = f32(own - nh)
        if d != 0.0:
            fx += sx * d
            fz += sz * d
    flow = (fx, 0.0, fz)
    if falling:
        for sx, sz in HORIZONTAL:
            if solid_face(w, x + sx, y, z + sz, cell) or solid_face(w, x + sx, y + 1, z + sz, cell):
                n = normalize(*flow)
                flow = (n[0], n[1] - 6.0, n[2])
                break
    n = normalize(*flow)
    return n[0], n[2]


def solid_face(w: World, x: int, y: int, z: int, cell: Props) -> bool:
    p = w.at(x, y, z)
    return p.fluid != cell.fluid and p.shape == SHAPE_FULL_CUBE


def quantize(v: float) -> int:
    return math.floor(v * 100.0 + 0.5)  # Kotlin roundToInt (Math.round)


class SceneBuilder:
    def __init__(self, world: World) -> None:
        self.w = world
        self.ambiguous = set()

    def scene(self, pos: Tuple[float, float, float]) -> Dict:
        bx, by, bz = (math.floor(v) for v in pos)
        fluids: List[int] = []
        count = 0
        for dy in range(-FLUID_BELOW, FLUID_ABOVE + 1):
            for dx in range(-FLUID_RADIUS_XZ, FLUID_RADIUS_XZ + 1):
                for dz in range(-FLUID_RADIUS_XZ, FLUID_RADIUS_XZ + 1):
                    if count >= MAX_FLUID_CELLS:
                        return self._scene(fluids)
                    cell = self._cell(bx + dx, by + dy, bz + dz)
                    if cell:
                        fluids += cell
                        count += 1
        return self._scene(fluids)

    def _cell(self, x: int, y: int, z: int) -> Optional[List[int]]:
        p = self.w.at(x, y, z)
        if not p.fluid:
            return None
        fx, fz = get_flow(self.w, x, y, z, p, falling=False)
        q = (quantize(fx), quantize(fz))
        if p.level == 8 and self.w.at(x, y + 1, z).fluid == p.fluid:
            ffx, ffz = get_flow(self.w, x, y, z, p, falling=True)
            if (quantize(ffx), quantize(ffz)) != q:
                self.ambiguous.add((x, y, z))
        if q == (0, 0):
            return None
        return [x, y, z, q[0], q[1], p.level, 1 if p.fluid == 2 else 0]

    @staticmethod
    def _scene(fluids: List[int]) -> Dict:
        return {"border": [-VANILLA_BORDER, VANILLA_BORDER, -VANILLA_BORDER, VANILLA_BORDER], "ultrawarm": False,
                "fluids": fluids}


def start_pos(row: Dict, last_post: Optional[Dict]) -> Tuple[float, float, float]:
    src = row.get("pre") or last_post
    return src["x"], src["y"], src["z"]


def convert(path: Path) -> str:
    raw = [line for line in path.read_text().splitlines() if line.strip()]
    header = json.loads(raw[0])
    if "scene" in header:
        return f"{path.name}: already converted"
    world = World(header)
    builder = SceneBuilder(world)
    out: List[str] = []
    pending: Optional[Dict] = None  # an update line waiting for its tick
    last_scene: Optional[Dict] = None
    last_post: Optional[Dict] = None
    changes = cells = 0
    for line in raw[1:]:
        row = json.loads(line)
        if "control" not in row:
            world.put(row.get("sections", []))
            if pending is not None:
                out.append(json.dumps(pending, separators=(",", ":")))
            pending = row
            continue
        scene = builder.scene(start_pos(row, last_post))
        cells = max(cells, len(scene["fluids"]) // 7)
        if last_scene is None:
            header["scene"] = scene
        elif scene != last_scene:
            changes += 1
            pending = pending or {"epoch": row["epoch"], "sections": []}
            pending["scene"] = scene
        if pending is not None:
            out.append(json.dumps(pending, separators=(",", ":")))
            pending = None
        out.append(line)
        last_scene = scene
        last_post = row["post"]
    if pending is not None:
        out.append(json.dumps(pending, separators=(",", ":")))
    path.write_text("\n".join([json.dumps(header, separators=(",", ":"))] + out) + "\n")
    return (f"{path.name}: {changes} scene changes, at most {cells} current cells, "
            f"{len(builder.ambiguous)} level-8 cells where falling vs source would differ")


def main(argv: List[str]) -> int:
    paths = [Path(a) for a in argv] or sorted(FIXTURE_DIR.glob("*.jsonl"))
    for p in paths:
        print(convert(p), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
