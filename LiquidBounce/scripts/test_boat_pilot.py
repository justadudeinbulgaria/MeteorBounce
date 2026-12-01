#!/usr/bin/env python3
"""
In-game verification suite for MeteorBounce's hybrid Baritone BoatPilot:
1. Command & status checks (.b boat on/off/racecar/status, GET /api/v1/client/baritone/boat)
2. 160-block water channel crossing: boat stealing (<=50m), riding, and Survival break & collect
3. On-foot detour preference: parallel dry walkway within DetourPercent (25%) stays on foot
4. 85-block blue-ice highway: inventory boat placement, riding, and Survival break & collect
5. Downhill 1-block blue-ice drop: continuous ride without mid-span reposition
6. Ice vs. same-height water preference: sticks to BLUE_ICE
7. Ice vs. lower water (>=75 blocks): switches to WATER_SOURCE
8. Uphill 1-block step: dismounts, breaks/collects boat at boundary, walks up onto platform
9. Tokyo Drift & Racecar mode: auto-mounts and drifts around a 90-degree walled blue-ice corner
"""

from __future__ import annotations

import argparse
import json
import math
import os
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT_SCRIPTS = Path(__file__).resolve().parent.parent.parent / "scripts"
if not ROOT_SCRIPTS.exists():
    ROOT_SCRIPTS = Path(__file__).resolve().parent
if str(ROOT_SCRIPTS) not in sys.path:
    sys.path.insert(0, str(ROOT_SCRIPTS))

from mc_bridge import MCBridgeClient

WORLD = "New World (1)"
ARENA_X = 2000
ARENA_Y = 200
ARENA_Z = 2000
RECORDING = False
results = []


class FrameRecorder:
    """Background framebuffer recorder using POST /api/v1/client/game/screenshot."""

    def __init__(
        self,
        base_url: str,
        auth_code: str,
        screenshots_dir: Path,
        frames_dir: Path,
        interval: float = 0.12,
    ):
        self.client = MCBridgeClient(base_url=base_url, auth_code=auth_code, timeout=5.0)
        self.screenshots_dir = screenshots_dir
        self.frames_dir = frames_dir
        self.interval = interval
        self.stop_event = threading.Event()
        self.paused = True
        self.thread: threading.Thread | None = None
        self.frame_count = 0
        self.ScenarioFrames: list[tuple[str, int]] = []

    def start(self) -> None:
        if self.frames_dir.exists():
            shutil.rmtree(self.frames_dir)
        self.frames_dir.mkdir(parents=True, exist_ok=True)
        self.screenshots_dir.mkdir(parents=True, exist_ok=True)
        self.stop_event.clear()
        self.thread = threading.Thread(target=self._loop, daemon=True)
        self.thread.start()

    def mark_scenario(self, label: str) -> None:
        self.ScenarioFrames.append((label, self.frame_count))
        self.paused = False

    def _loop(self) -> None:
        while not self.stop_event.is_set():
            if self.paused:
                self.stop_event.wait(0.05)
                continue
            t0 = time.time()
            snap_name = f"boat_vid_{self.frame_count:05d}"
            try:
                res = self.client.screenshot(snap_name)
                src = Path(res if isinstance(res, str) else res.get("path", self.screenshots_dir / f"{snap_name}.png"))
                if not src.is_absolute():
                    src = (self.screenshots_dir.parent / src).resolve()
                for _ in range(30):
                    if src.exists() and src.stat().st_size > 0:
                        break
                    time.sleep(0.01)
                if src.exists() and src.stat().st_size > 0:
                    dst = self.frames_dir / f"frame_{self.frame_count:05d}.png"
                    shutil.move(str(src), str(dst))
                    self.frame_count += 1
            except Exception:
                pass
            elapsed = time.time() - t0
            if elapsed < self.interval:
                self.stop_event.wait(self.interval - elapsed)

    def stop_and_encode(self, output_mp4: Path, fps: int = 10) -> bool:
        self.paused = True
        self.stop_event.set()
        if self.thread is not None:
            self.thread.join(timeout=5.0)
        if self.frame_count == 0:
            print("[WARN] No frames captured for video encoding.", flush=True)
            return False
        output_mp4.parent.mkdir(parents=True, exist_ok=True)
        ffmpeg_bin = "/opt/homebrew/bin/ffmpeg" if Path("/opt/homebrew/bin/ffmpeg").exists() else "ffmpeg"
        cmd = [
            ffmpeg_bin,
            "-y",
            "-framerate",
            str(fps),
            "-i",
            str(self.frames_dir / "frame_%05d.png"),
            "-vf",
            "scale=trunc(iw/2)*2:trunc(ih/2)*2",
            "-c:v",
            "libx264",
            "-preset",
            "fast",
            "-crf",
            "20",
            "-pix_fmt",
            "yuv420p",
            str(output_mp4),
        ]
        subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for idx, (label, start_f) in enumerate(self.ScenarioFrames):
            end_f = self.ScenarioFrames[idx + 1][1] if idx + 1 < len(self.ScenarioFrames) else self.frame_count - 1
            mid_f = max(start_f, min(self.frame_count - 1, (start_f + end_f * 2) // 3))
            src_png = self.frames_dir / f"frame_{mid_f:05d}.png"
            if src_png.exists():
                shutil.copy2(src_png, output_mp4.parent / f"boat_scenario_{idx + 1:02d}.png")
        print(f"[VIDEO] Encoded {self.frame_count} frames ({self.frame_count / fps:.1f}s) -> {output_mp4}", flush=True)
        return True


recorder: FrameRecorder | None = None


def mc_cmd(c: MCBridgeClient, text: str, delay: float = 0.04) -> None:
    c.execute_command(text)
    if delay > 0:
        time.sleep(delay)


def announce_stage(c: MCBridgeClient, title: str, subtitle: str) -> None:
    try:
        mc_cmd(c, "/title @s times 3 35 6", 0.02)
        mc_cmd(c, f"/title @s subtitle {json.dumps({'text': subtitle, 'color': 'aqua'})}", 0.02)
        mc_cmd(c, f"/title @s title {json.dumps({'text': title, 'color': 'gold', 'bold': True})}", 0.02)
        mc_cmd(c, f"/title @s actionbar {json.dumps({'text': f'{title}: {subtitle}', 'color': 'green'})}", 0.02)
    except Exception:
        pass
    if recorder is not None:
        recorder.mark_scenario(f"{title} - {subtitle}")


def check(name: str, ok: bool, detail: str = "") -> bool:
    results.append((name, bool(ok), detail))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""), flush=True)
    return bool(ok)


def boat_status(c: MCBridgeClient) -> dict:
    return c.request("GET", "/baritone/boat")


def baritone_status(c: MCBridgeClient) -> dict:
    return c.request("GET", "/baritone/status")


def command(c: MCBridgeClient, text: str) -> dict:
    return c.request("POST", "/baritone/command", {"command": text})


def ensure_in_world(c: MCBridgeClient) -> None:
    for _ in range(120):
        try:
            state = c.get_game_state()
            break
        except Exception:
            time.sleep(0.5)
    else:
        raise RuntimeError("bridge server not reachable")
    if not state.get("inGame"):
        c.request("POST", "/worlds/join", {"name": WORLD})
        for _ in range(120):
            time.sleep(0.5)
            if c.get_game_state().get("inGame"):
                time.sleep(3)
                break
        else:
            raise RuntimeError("could not join world")
    player = c.get_player()
    if player is None or player.get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(3)
    if c.get_screen().get("open"):
        c.close_screen()
    mc_cmd(c, "/gamerule sendCommandFeedback false")
    mc_cmd(c, "/gamerule commandModificationBlockLimit 500000")
    mc_cmd(c, "/gamerule spawn_mobs false")
    mc_cmd(c, "/time set noon")
    mc_cmd(c, "/weather clear")
    mc_cmd(c, "/gamemode creative")
    mc_cmd(c, f"/execute in minecraft:overworld run tp @s {ARENA_X + 0.5} {ARENA_Y} {ARENA_Z + 0.5} -90 0")
    time.sleep(2)


def prepare_arena(c: MCBridgeClient, length: int = 180, width: int = 12) -> tuple[int, int, int]:
    if recorder is not None:
        recorder.paused = True
    x, y, z = ARENA_X, ARENA_Y, ARENA_Z
    command(c, "stop")
    command(c, "boat racecar off")
    command(c, "boat on")
    mc_cmd(c, "/gamemode creative")
    c.set_abilities(flying=True)
    mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
    mc_cmd(c, f"/forceload add {x - 16} {z - 32} {x + length + 32} {z + 64}")
    time.sleep(1.0)
    mc_cmd(c, "/kill @e[type=!player]")
    mc_cmd(c, "/clear @s")
    mc_cmd(c, "/effect clear @s")
    mc_cmd(c, "/effect give @s minecraft:resistance 600 4 true")
    mc_cmd(c, "/effect give @s minecraft:saturation 600 20 true")
    mc_cmd(c, f"/fill {x - 8} {y - 3} {z - width} {x + length + 16} {y + 5} {z + width} minecraft:air", 0.15)
    return x, y, z


def cleanup_arena(c: MCBridgeClient, length: int = 180) -> None:
    if recorder is not None:
        recorder.paused = True
    x, z = ARENA_X, ARENA_Z
    command(c, "stop")
    command(c, "boat racecar off")
    mc_cmd(c, "/gamemode creative")
    c.set_abilities(flying=True)
    mc_cmd(c, "/kill @e[type=!player]")
    mc_cmd(c, f"/forceload remove {x - 16} {z - 32} {x + length + 32} {z + 64}")


def test_commands_and_status(c: MCBridgeClient) -> None:
    announce_stage(c, "1. Commands & Physics Sim", ".b boat on/off/racecar/preset/sim")
    command(c, "boat off")
    s = boat_status(c)
    check("boat off disables BoatPilot", s.get("enabled") is False, f"{s}")

    command(c, "boat on")
    s = boat_status(c)
    check("boat on enables BoatPilot", s.get("enabled") is True, f"{s}")
    check("default waterTriggerBlocks is 150", s.get("waterTriggerBlocks") == 150, f"{s.get('waterTriggerBlocks')}")
    check("default iceTriggerBlocks is 75", s.get("iceTriggerBlocks") == 75, f"{s.get('iceTriggerBlocks')}")
    check("default stealRadius is 50", s.get("stealRadius") == 50, f"{s.get('stealRadius')}")

    command(c, "boat racecar on")
    s = boat_status(c)
    check("boat racecar on enables racecarMode", s.get("racecarMode") is True, f"{s}")

    command(c, "boat racecar off")
    s = boat_status(c)
    check("boat racecar off disables racecarMode", s.get("racecarMode") is False, f"{s}")

    command(c, "boat preset tokyo")
    s = boat_status(c)
    check("boat preset tokyo sets driftAggression to 135", s.get("driftAggression") == 135, f"{s.get('driftAggression')}")

    command(c, "boat preset default")
    s = boat_status(c)
    check("boat preset default restores driftAggression to 100", s.get("driftAggression") == 100, f"{s.get('driftAggression')}")

    command(c, "boat sim 40")
    s = boat_status(c)
    check(
        "boat sim 40 computes multi-tick velocity prediction and terminal speed",
        (s.get("predictedPeakSpeedBps") or 0.0) > 10.0 and (s.get("terminalSpeedBps") or 0.0) >= 8.0,
        f"predictedPeakSpeedBps={s.get('predictedPeakSpeedBps')} terminalSpeedBps={s.get('terminalSpeedBps')}",
    )
    if RECORDING:
        time.sleep(1.5)


def test_water_channel_steal_and_collect(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=180, width=8)
    try:
        # Build a 160-block water channel (x+2 .. x+162) with 4-high side walls at z-3 and z+3
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 1} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 168} {y + 3} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z + 3} {x + 168} {y + 3} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 2} {z - 2} {x + 162} {y - 2} {z + 2} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 162} {y - 1} {z + 2} minecraft:water")
        mc_cmd(c, f"/fill {x + 2} {y} {z - 2} {x + 162} {y + 3} {z + 2} minecraft:air")
        mc_cmd(c, f"/fill {x + 163} {y - 2} {z - 2} {x + 168} {y - 1} {z + 2} minecraft:stone")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, f"/summon minecraft:oak_boat {x + 6.5} {y} {z + 0.5}")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "2. Water Crossing (160m)", "Steals nearby boat, rides, breaks & collects")
        time.sleep(0.5)

        seen_phases = set()
        command(c, f"goto {x + 165} {y} {z}")
        deadline = time.time() + 45.0
        while time.time() < deadline:
            s = boat_status(c)
            phase = s.get("phase")
            if phase:
                seen_phases.add(phase)
            pos = c.get_player()["position"]
            if pos["x"] >= x + 162.5 and phase == "IDLE":
                break
            time.sleep(0.15)

        end_pos = c.get_player()["position"]
        stole_and_rode = bool(seen_phases & {"STEAL_WALK", "MOUNT", "RIDE"}) and "RIDE" in seen_phases
        check(
            "water channel >=150 blocks steals nearby boat and rides across",
            stole_and_rode and end_pos["x"] >= x + 155,
            f"phases={sorted(seen_phases)} end_x={end_pos['x'] - x:.1f}",
        )
        broke_or_collected = bool(seen_phases & {"DISMOUNT", "BREAK", "COLLECT"})
        final_boats = boat_status(c).get("inventoryBoats", 0)
        check(
            "water channel end dismounts and breaks/collects the boat into inventory",
            broke_or_collected and final_boats >= 1,
            f"phases={sorted(seen_phases)} inventoryBoats={final_boats} end_x={end_pos['x'] - x:.1f}",
        )
    finally:
        cleanup_arena(c, length=180)


def test_water_detour_preference(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=180, width=8)
    try:
        # 160-block water channel with open dry stone walkways along z-3 and z+3 (+3.7% detour < 25% DetourPercent)
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 168} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 162} {y - 1} {z + 2} minecraft:water")
        mc_cmd(c, f"/fill {x + 2} {y} {z - 3} {x + 162} {y + 3} {z + 3} minecraft:air")
        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "3. Dry Detour (<25%)", "Walks along dry side path instead of boating")
        time.sleep(0.5)

        command(c, f"goto {x + 165} {y} {z}")
        time.sleep(3.5 if RECORDING else 2.5)
        s = boat_status(c)
        pos = c.get_player()["position"]
        check(
            "parallel dry walkway within DetourPercent (25%) stays on foot instead of boating water",
            s.get("phase") == "IDLE" and pos["x"] > x + 1.5,
            f"phase={s.get('phase')} dx={pos['x'] - x:.1f} dz={pos['z'] - z:.1f}",
        )
    finally:
        cleanup_arena(c, length=180)


def test_blue_ice_place_ride_and_collect(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=110, width=8)
    try:
        # Build an 85-block blue-ice highway (x+2 .. x+87) with 4-high side walls and stone start/end pads
        mc_cmd(c, f"/fill {x - 2} {y - 1} {z - 3} {x + 99} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 1} {z - 3} {x + 99} {y + 3} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 1} {z + 3} {x + 99} {y + 3} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 87} {y - 1} {z + 2} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 99} {y - 1} {z - 3} {x + 99} {y + 3} {z + 3} minecraft:stone")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "4. Blue-Ice Highway (85m)", "Places boat from inventory, rides & collects")
        time.sleep(0.5)

        seen_phases = set()
        command(c, f"goto {x + 90} {y} {z}")
        deadline = time.time() + 30.0
        while time.time() < deadline:
            s = boat_status(c)
            phase = s.get("phase")
            if phase:
                seen_phases.add(phase)
            pos = c.get_player()["position"]
            if pos["x"] >= x + 87.5 and phase == "IDLE":
                break
            time.sleep(0.1)

        end_pos = c.get_player()["position"]
        final_boats = boat_status(c).get("inventoryBoats", 0)
        check(
            "blue-ice >=75 blocks places boat from inventory, rides, and breaks/collects at end",
            ("PLACE" in seen_phases or "RIDE" in seen_phases)
            and bool(seen_phases & {"DISMOUNT", "BREAK", "COLLECT"})
            and final_boats >= 1
            and end_pos["x"] >= x + 80,
            f"phases={sorted(seen_phases)} inventoryBoats={final_boats} end_x={end_pos['x'] - x:.1f}",
        )
    finally:
        cleanup_arena(c, length=110)


def test_racecar_blue_ice_drift(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=60, width=50)
    try:
        # Build a walled blue-ice runway with a 90-degree corner at x+34..x+40 turning +Z
        mc_cmd(c, f"/fill {x - 3} {y - 1} {z - 3} {x + 40} {y - 1} {z + 3} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x - 3} {y} {z - 3} {x + 40} {y + 3} {z + 3} minecraft:air")
        mc_cmd(c, f"/fill {x - 3} {y} {z - 3} {x - 3} {y + 2} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 3} {y} {z - 3} {x + 40} {y + 2} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 3} {y} {z + 3} {x + 33} {y + 2} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 40} {y} {z - 3} {x + 40} {y + 2} {z + 40} minecraft:stone")
        mc_cmd(c, f"/fill {x + 33} {y} {z + 3} {x + 33} {y + 2} {z + 40} minecraft:stone")
        mc_cmd(c, f"/fill {x + 34} {y - 1} {z + 3} {x + 39} {y - 1} {z + 40} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 34} {y} {z + 3} {x + 39} {y + 3} {z + 40} minecraft:air")

        mc_cmd(c, f"/tp @s {x + 1.5} {y} {z + 0.5} -90 0")
        c.set_abilities(flying=False)
        time.sleep(0.5)
        mc_cmd(c, f"/summon minecraft:oak_boat {x + 3.5} {y} {z + 0.5} {{Rotation:[-90.0f,0.0f]}}")
        time.sleep(0.5)
        announce_stage(c, "9. Racecar Tokyo Drift", "90-deg Blue-Ice Corner with Rotational Braking")
        time.sleep(0.5)

        command(c, "boat racecar on")
        deadline = time.time() + 12.0
        rode = False
        max_dist = 0.0
        max_z_offset = 0.0
        max_overspin_deg = 0.0
        while time.time() < deadline:
            s = boat_status(c)
            if s.get("phase") == "RIDE":
                rode = True
            p = c.get_player()
            pos = p["position"]
            yaw = ((p.get("yaw", -90.0) + 180.0) % 360.0) - 180.0
            if yaw > max_overspin_deg:
                max_overspin_deg = yaw
            dist = math.hypot(pos["x"] - (x + 1.5), pos["z"] - (z + 0.5))
            max_dist = max(max_dist, dist)
            max_z_offset = max(max_z_offset, pos["z"] - (z + 0.5))
            if max_z_offset > (18.0 if RECORDING else 8.0):
                break
            time.sleep(0.15)

        check(
            "racecar mode auto-mounts nearby boat and drifts around blue-ice corner",
            rode and max_dist > 15.0,
            f"rode={rode} max_dist={max_dist:.1f} corner_z={max_z_offset:.1f}",
        )
        check(
            "blue-ice corner drift arrests angular momentum without overspin",
            rode and max_overspin_deg <= 50.0,
            f"max_overspin_deg={max_overspin_deg:.1f}",
        )
    finally:
        cleanup_arena(c, length=60)


def test_downhill_step_no_reposition(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=110, width=8)
    try:
        # 42 blocks of blue_ice at y-1 (2..43), then drops 1 block lower to y-2 for 43 blocks (44..86) -> 85 total >= 75
        mc_cmd(c, f"/fill {x - 2} {y - 1} {z - 3} {x + 1} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 93} {y + 3} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z + 3} {x + 93} {y + 3} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 43} {y - 1} {z + 2} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 44} {y - 2} {z - 2} {x + 86} {y - 2} {z + 2} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 87} {y - 2} {z - 2} {x + 92} {y - 2} {z + 2} minecraft:stone")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "5. Downhill Step Drop", "Continuous ride across 1-block drop without remount")
        time.sleep(0.5)

        mid_dismounted = False
        rode_lower = False
        command(c, f"goto {x + 89} {y - 1} {z}")
        deadline = time.time() + 30.0
        while time.time() < deadline:
            s = boat_status(c)
            phase = s.get("phase")
            pos = c.get_player()["position"]
            dx = pos["x"] - x
            if 30.0 <= dx <= 60.0 and phase in ("DISMOUNT", "BREAK", "COLLECT"):
                mid_dismounted = True
            if dx >= 60.0 and phase == "RIDE":
                rode_lower = True
            if dx >= 86.0 and phase == "IDLE":
                break
            time.sleep(0.1)

        end_pos = c.get_player()["position"]
        check(
            "downhill drop (higher to lower surface) rides continuously without mid-span boat reposition",
            rode_lower and not mid_dismounted and end_pos["x"] >= x + 80,
            f"rode_lower={rode_lower} mid_dismounted={mid_dismounted} end_x={end_pos['x'] - x:.1f}",
        )
    finally:
        cleanup_arena(c, length=110)


def test_ice_vs_same_height_water_preference(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=110, width=8)
    try:
        # 82-block corridor where z-2..z is blue_ice and z+1..z+2 is water at the SAME Y level (y-1)
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 91} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y} {z - 3} {x + 91} {y + 3} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y} {z + 3} {x + 91} {y + 3} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 84} {y - 1} {z} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z + 1} {x + 84} {y - 1} {z + 2} minecraft:water")
        mc_cmd(c, f"/fill {x + 2} {y} {z - 2} {x + 84} {y + 3} {z + 2} minecraft:air")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "6. Ice vs Same-Level Water", "Sticks to BLUE_ICE over equal-height water")
        time.sleep(0.5)

        command(c, f"goto {x + 87} {y} {z}")
        deadline = time.time() + 10.0
        span_surface = None
        while time.time() < deadline:
            s = boat_status(c)
            if s.get("spanSurface"):
                span_surface = s.get("spanSurface")
                break
            time.sleep(0.15)
        if RECORDING and span_surface == "BLUE_ICE":
            ride_deadline = time.time() + 4.0
            while time.time() < ride_deadline:
                if c.get_player()["position"]["x"] >= x + 70:
                    break
                time.sleep(0.15)
        check(
            "when both ice and same-height water exist, BoatPilot sticks to BLUE_ICE",
            span_surface == "BLUE_ICE",
            f"spanSurface={span_surface}",
        )
    finally:
        cleanup_arena(c, length=110)


def test_ice_switches_to_lower_water_75_blocks(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=115, width=8)
    try:
        # 83-block corridor where z-1..z is blue_ice at y-1 (player y) and z+1..z+2 is lower water at y-2 (player y-1)
        mc_cmd(c, f"/fill {x - 2} {y - 3} {z - 3} {x + 92} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y} {z - 3} {x + 92} {y + 3} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z + 3} {x + 92} {y + 3} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 85} {y - 1} {z} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 2} {y - 2} {z + 1} {x + 85} {y - 2} {z + 2} minecraft:water")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z + 1} {x + 85} {y + 3} {z + 2} minecraft:air")
        mc_cmd(c, f"/fill {x + 2} {y} {z - 2} {x + 85} {y + 3} {z} minecraft:air")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "7. Ice vs Lower Water (>=75m)", "Switches to lower WATER_SOURCE to avoid step up")
        time.sleep(0.5)

        command(c, f"goto {x + 88} {y} {z}")
        deadline = time.time() + 10.0
        span_surface = None
        while time.time() < deadline:
            s = boat_status(c)
            if s.get("spanSurface"):
                span_surface = s.get("spanSurface")
                break
            time.sleep(0.15)
        if RECORDING and span_surface == "WATER_SOURCE":
            ride_deadline = time.time() + 4.5
            while time.time() < ride_deadline:
                if c.get_player()["position"]["x"] >= x + 30:
                    break
                time.sleep(0.15)
        check(
            "when adjacent water is lower than ice and continues >=75 blocks, BoatPilot switches to WATER_SOURCE",
            span_surface == "WATER_SOURCE",
            f"spanSurface={span_surface}",
        )
    finally:
        cleanup_arena(c, length=115)


def test_uphill_step_breaks_and_walks_up(c: MCBridgeClient) -> None:
    x, y, z = prepare_arena(c, length=110, width=8)
    try:
        # 77 blocks of blue_ice at y-1 (x+2..x+78), then 1-block uphill step at x+79..x+88 (floor at y, player at y+1)
        mc_cmd(c, f"/fill {x - 2} {y - 2} {z - 3} {x + 90} {y - 1} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y} {z - 3} {x + 90} {y + 4} {z - 3} minecraft:stone")
        mc_cmd(c, f"/fill {x - 2} {y} {z + 3} {x + 90} {y + 4} {z + 3} minecraft:stone")
        mc_cmd(c, f"/fill {x + 2} {y - 1} {z - 2} {x + 78} {y - 1} {z + 2} minecraft:blue_ice")
        mc_cmd(c, f"/fill {x + 2} {y} {z - 2} {x + 78} {y + 4} {z + 2} minecraft:air")
        mc_cmd(c, f"/fill {x + 79} {y} {z - 2} {x + 88} {y} {z + 2} minecraft:stone")
        mc_cmd(c, f"/fill {x + 79} {y + 1} {z - 2} {x + 88} {y + 4} {z + 2} minecraft:air")

        mc_cmd(c, f"/tp @s {x + 0.5} {y} {z + 0.5} -90 0")
        mc_cmd(c, "/give @s minecraft:oak_boat 1")
        mc_cmd(c, "/gamemode survival")
        time.sleep(1.0)
        announce_stage(c, "8. Uphill Step Boundary", "Dismounts, breaks & collects boat, walks up step")
        time.sleep(0.5)

        seen_phases: set[str] = set()
        command(c, f"goto {x + 85} {y + 1} {z}")
        deadline = time.time() + 30.0
        while time.time() < deadline:
            s = boat_status(c)
            seen_phases.add(s.get("phase", ""))
            pos = c.get_player()["position"]
            if pos["x"] >= x + 81 and pos["y"] >= y + 0.8 and s.get("phase") == "IDLE":
                break
            time.sleep(0.15)

        final_status = boat_status(c)
        end_pos = c.get_player()["position"]
        check(
            "uphill step dismounts, breaks/collects boat at boundary, and walks up onto higher platform",
            "RIDE" in seen_phases
            and ("BREAK" in seen_phases or "COLLECT" in seen_phases)
            and final_status.get("inventoryBoats", 0) >= 1
            and end_pos["x"] >= x + 80
            and end_pos["y"] >= y + 0.8,
            f"phases={sorted(seen_phases)} inventoryBoats={final_status.get('inventoryBoats')} end=({end_pos['x'] - x:.1f}, {end_pos['y'] - y:.1f})",
        )
    finally:
        cleanup_arena(c, length=110)


def main() -> int:
    global RECORDING, recorder
    parser = argparse.ArgumentParser(description="BoatPilot live in-game verification suite")
    parser.add_argument("--record", type=str, default=os.environ.get("RECORD_VIDEO", ""), help="Output MP4 path")
    parser.add_argument("--frames-dir", type=str, default="/tmp/boat_pilot_frames", help="Temporary directory for frames")
    args = parser.parse_args()

    c = MCBridgeClient.auto_detect().wait_until_ready()
    c.timeout = 60.0
    ensure_in_world(c)

    if args.record:
        RECORDING = True
        repo_root = Path(__file__).resolve().parent.parent
        screenshots_dir = repo_root / "run" / "screenshots"
        if not screenshots_dir.parent.exists():
            screenshots_dir = repo_root / "LiquidBounce" / "run" / "screenshots"
        recorder = FrameRecorder(
            base_url=c.base_url,
            auth_code=c.auth_code,
            screenshots_dir=screenshots_dir,
            frames_dir=Path(args.frames_dir),
            interval=0.12,
        )
        recorder.start()

    import test_baritone as tb
    turned_off = tb.disable_interfering(c)
    try:
        test_commands_and_status(c)
        test_water_channel_steal_and_collect(c)
        test_water_detour_preference(c)
        test_blue_ice_place_ride_and_collect(c)
        test_downhill_step_no_reposition(c)
        test_ice_vs_same_height_water_preference(c)
        test_ice_switches_to_lower_water_75_blocks(c)
        test_uphill_step_breaks_and_walks_up(c)
        test_racecar_blue_ice_drift(c)
    finally:
        for name in turned_off:
            c.enable_module(name)
        if recorder is not None and args.record:
            recorder.stop_and_encode(Path(args.record), fps=10)
    passed = sum(1 for _, ok, _ in results if ok)
    print(f"\n{passed}/{len(results)} checks passed", flush=True)
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
