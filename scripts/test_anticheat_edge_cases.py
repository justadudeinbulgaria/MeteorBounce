#!/usr/bin/env python3
"""
Comprehensive Live Edge-Case Test Suite for MeteorBounce Anti-Cheat Identification,
Active Adaptation, Approach C Packet Hygiene, Setback Watchdog, and MCP Integration.

Runs against TWO simultaneous real Paper 26.2 servers (GrimAC 2.3.75 on :25571 and
Updated-NoCheatPlus 3.17.1-b293 on :25572) to verify:
  1. Direct live server-to-server switching (GrimAC -> NCP) with zero signal leakage & exact restore
  2. Disconnect teardown with manual override active (WorldChangeEvent(null) must NOT re-apply on TitleScreen)
  3. Live dimension change (Overworld -> Nether -> Overworld) on real GrimAC (0 false flags, retains AC)
  4. Live player death & respawn on real GrimAC (0 false flags, clean post-respawn state)
  5. Live Chorus Fruit 1600ms consumption teleport on real GrimAC (0 false flags, real TP ignored)
  6. Rapid stress cycling across all 12 profiles x 3 strictness levels -> 100% bit-exact restore
  7. User manual pin + Exempt add/remove + Restore interaction
  8. Conservative auto-disable + user manual re-enable override (no tug-of-war)
  9. Individual packet hygiene toggle isolation (dedupSlot OFF vs ON + timerBudgetGuard on user-pinned 1.8x Timer)
 10. Watchdog culprit isolation + timed auto-resume (3s cooldown) on real GrimAC
"""

from __future__ import annotations

import json
import math
import os
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
SERVERS_BASE = Path(
    os.environ.get("MB_AC_SERVERS_DIR", str(Path.home() / ".frankenstein" / "local-ac-servers"))
)
LOG_PATH = REPO_ROOT / "LiquidBounce" / "run" / "logs" / "latest.log"
sys.path.insert(0, str(REPO_ROOT / "scripts"))
from mc_bridge import MCBridgeClient

PASSED = 0
FAILED = 0


def check(cond: bool, name: str, detail: str = "") -> bool:
    global PASSED, FAILED
    if cond:
        PASSED += 1
        print(f"[PASS] {name}" + (f": {detail}" if detail else ""), flush=True)
    else:
        FAILED += 1
        print(f"[FAIL] {name}" + (f": {detail}" if detail else ""), flush=True)
    return cond


class McpClient:
    def __init__(self, url: str, token: str) -> None:
        self.url = url
        self.token = token
        self._id = 0

    @classmethod
    def from_beacon(cls) -> "McpClient":
        candidates = [
            REPO_ROOT / "LiquidBounce" / "run" / "Meteor Bounce" / "mcp.json",
            Path.home() / ".frankenstein" / "mcp.json",
        ]
        try:
            import pwd

            owner_home = Path(pwd.getpwuid(os.stat(REPO_ROOT).st_uid).pw_dir)
            candidates.append(owner_home / ".frankenstein" / "mcp.json")
        except Exception:
            pass
        for p in candidates:
            if p.is_file():
                rec = json.loads(p.read_text(encoding="utf-8"))
                return cls(rec["mcpUrl"], rec["mcpToken"])
        raise RuntimeError("No mcp.json found")

    def rpc(self, method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        self._id += 1
        payload: dict[str, Any] = {"jsonrpc": "2.0", "id": self._id, "method": method}
        if params is not None:
            payload["params"] = params
        req = urllib.request.Request(
            self.url,
            data=json.dumps(payload).encode("utf-8"),
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json, text/event-stream",
                "Authorization": f"Bearer {self.token}",
            },
        )
        with urllib.request.urlopen(req, timeout=25) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def initialize(self) -> None:
        self.rpc(
            "initialize",
            {
                "protocolVersion": "2025-03-26",
                "capabilities": {},
                "clientInfo": {"name": "ac-edge-cases", "version": "1.0"},
            },
        )

    def call(self, name: str, arguments: dict[str, Any] | None = None) -> Any:
        res = self.rpc("tools/call", {"name": name, "arguments": arguments or {}})
        if "error" in res:
            raise RuntimeError(f"MCP error {name}: {res['error']}")
        result = res.get("result", {})
        if result.get("isError"):
            txt = "".join(c.get("text", "") for c in result.get("content", []) if c.get("type") == "text")
            raise RuntimeError(f"MCP tool {name} isError: {txt}")
        if result.get("structuredContent") is not None:
            return result["structuredContent"]
        for item in result.get("content", []):
            if item.get("type") == "text":
                try:
                    return json.loads(item["text"])
                except Exception:
                    return item["text"]
        return result


def find_setting_value(tree: dict[str, Any], path: str) -> Any:
    parts = path.split(".")
    node: Any = tree.get("settings", tree) if isinstance(tree, dict) else tree
    for part in parts:
        found = None
        if isinstance(node, dict):
            choices = node.get("choices")
            if isinstance(choices, dict):
                for cname, cnode in choices.items():
                    if cname.lower() == part.lower():
                        found = cnode
                        break
            if found is None:
                children = node.get("value") or node.get("children") or node.get("settings")
                if isinstance(children, list):
                    for entry in children:
                        if isinstance(entry, dict) and entry.get("name", "").lower() == part.lower():
                            found = entry
                            break
        if found is None:
            return None
        node = found
    if isinstance(node, dict):
        if "active" in node:
            return node["active"]
        if "value" in node:
            return node["value"]
    return node


class LocalPaperServer:
    def __init__(self, name: str, port: int) -> None:
        self.name = name
        self.port = port
        self.dir = SERVERS_BASE / name
        self.proc: subprocess.Popen[str] | None = None
        self.lines: list[str] = []
        self._lock = threading.Lock()

    def start(self, timeout: float = 60.0) -> None:
        print(f"[SERVER] Booting Paper 26.2 '{self.name}' on :{self.port}...", flush=True)
        self.proc = subprocess.Popen(
            ["java", "-Xms512M", "-Xmx1024M", "-jar", "paper.jar", "--nogui"],
            cwd=str(self.dir),
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )
        ready = threading.Event()

        def _pump() -> None:
            assert self.proc and self.proc.stdout
            for raw in self.proc.stdout:
                line = raw.rstrip("\r\n")
                with self._lock:
                    self.lines.append(line)
                if "Done (" in line:
                    ready.set()

        threading.Thread(target=_pump, daemon=True).start()
        if not ready.wait(timeout=timeout):
            self.stop()
            raise RuntimeError(f"Server '{self.name}' failed to boot")
        time.sleep(0.4)
        print(f"[SERVER] '{self.name}' READY on :{self.port}", flush=True)

    def cmd(self, command: str) -> None:
        if self.proc and self.proc.stdin:
            self.proc.stdin.write(command.strip() + "\n")
            self.proc.stdin.flush()

    def stop(self) -> None:
        if not self.proc:
            return
        try:
            self.cmd("stop")
            self.proc.wait(timeout=15)
        except Exception:
            try:
                self.proc.kill()
            except Exception:
                pass
        self.proc = None
        print(f"[SERVER] Stopped '{self.name}'", flush=True)


def query_grim_sqlite(start_ms: int, end_ms: int) -> dict[str, int]:
    db_path = SERVERS_BASE / "grim" / "plugins" / "GrimAC" / "data" / "history.v1.db"
    if not db_path.exists():
        return {}
    con = sqlite3.connect(str(db_path))
    try:
        rows = con.execute(
            """
            SELECT c.display, COUNT(*)
            FROM grim_violations v
            JOIN grim_checks c ON v.check_id = c.check_id
            WHERE v.occurred_at >= ? AND v.occurred_at <= ?
            GROUP BY c.display
            """,
            (start_ms, end_ms),
        ).fetchall()
        return {str(disp): int(cnt) for disp, cnt in rows}
    finally:
        con.close()


def connect_server(bridge: MCBridgeClient, address: str, timeout: float = 35.0) -> str:
    bridge.request("POST", "/servers/connect", body={"address": address})
    t0 = time.time()
    while time.time() - t0 < timeout:
        gs = bridge.get_game_state()
        if gs.get("inGame") and not gs.get("screen"):
            p = bridge.get_player() or {}
            time.sleep(0.5)
            return str(p.get("name") or p.get("username") or "ACTester")
        time.sleep(0.35)
    raise RuntimeError(f"Timed out connecting to {address}; gs={bridge.get_game_state()}")


def wait_disconnect(bridge: MCBridgeClient, timeout: float = 15.0) -> None:
    t0 = time.time()
    while time.time() - t0 < timeout:
        if not bridge.get_game_state().get("inGame"):
            time.sleep(0.8)
            return
        time.sleep(0.25)


def prep_arena(srv: LocalPaperServer, player: str) -> None:
    srv.cmd("time set 6000")
    srv.cmd("weather clear")
    srv.cmd(f"deop {player}")
    srv.cmd(f"gamemode survival {player}")
    srv.cmd(f"tp {player} 0.5 105 0.5 0 0")
    time.sleep(0.4)
    srv.cmd("fill -20 100 -20 20 100 20 stone")
    srv.cmd("fill -20 101 -20 20 112 20 air")
    time.sleep(0.4)
    srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
    srv.cmd(f"effect clear {player}")
    srv.cmd(f"clear {player}")
    srv.cmd(f"effect give {player} instant_health 1 10 true")
    srv.cmd(f"effect give {player} saturation 60 10 true")
    time.sleep(0.6)


def snapshot_core_modes(mcp: McpClient) -> dict[str, Any]:
    return {
        "Velocity": find_setting_value(mcp.call("getModuleSettings", {"module": "Velocity"}), "Mode"),
        "Speed": find_setting_value(mcp.call("getModuleSettings", {"module": "Speed"}), "Mode"),
        "NoFall": find_setting_value(mcp.call("getModuleSettings", {"module": "NoFall"}), "Mode"),
        "LiquidWalk": find_setting_value(mcp.call("getModuleSettings", {"module": "LiquidWalk"}), "Mode"),
        "Scaffold.Tower": find_setting_value(mcp.call("getModuleSettings", {"module": "Scaffold"}), "Tower"),
        "Scaffold.AutoSpeed": find_setting_value(mcp.call("getModuleSettings", {"module": "Scaffold"}), "AutoSpeed"),
        "Timer.Classic.Speed": round(float(find_setting_value(mcp.call("getModuleSettings", {"module": "Timer"}), "Mode.Classic.Speed") or 0.0), 2),
    }


def set_clean_baseline(mcp: McpClient) -> dict[str, Any]:
    mcp.call("runCommand", {"command": ".mb ac adapt off"})
    mcp.call("runCommand", {"command": ".mb ac profile auto"})
    mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
    for mod in ("AutoWalk", "Sprint", "Velocity", "Speed", "NoSlow", "NoFall", "LiquidWalk", "Scaffold", "Fly", "Timer", "FlagCheck"):
        try:
            mcp.call("toggleModule", {"name": mod, "enabled": False})
        except Exception:
            pass
    mcp.call("setModuleSetting", {"module": "Velocity", "setting": "Mode", "value": "Modify"})
    mcp.call("setModuleSetting", {"module": "Speed", "setting": "Mode", "value": "VerusB3882"})
    mcp.call("setModuleSetting", {"module": "NoFall", "setting": "Mode", "value": "SpoofGround"})
    mcp.call("setModuleSetting", {"module": "LiquidWalk", "setting": "Mode", "value": "Vanilla"})
    mcp.call("setModuleSetting", {"module": "Scaffold", "setting": "Tower", "value": "None"})
    mcp.call("setModuleSetting", {"module": "Scaffold", "setting": "AutoSpeed", "value": True})
    mcp.call("setModuleSetting", {"module": "Timer", "setting": "Mode", "value": "Classic"})
    mcp.call("setModuleSetting", {"module": "Timer", "setting": "Mode.Classic.Speed", "value": 1.8})
    return snapshot_core_modes(mcp)


def wait_profile(mcp: McpClient, expected: str, timeout: float = 8.0) -> dict[str, Any]:
    t0 = time.time()
    st: dict[str, Any] = {}
    while time.time() - t0 < timeout:
        st = mcp.call("getAntiCheatStatus")
        if st.get("detectedProfile") == expected and st.get("confidence", 0) >= 70:
            return st
        time.sleep(0.3)
    return st


def main() -> int:
    bridge = MCBridgeClient.auto_detect(ready_timeout=90.0)
    mcp = McpClient.from_beacon()
    mcp.initialize()
    print(f"[*] Connected to MC 26.2 client (bridge={bridge.base_url}, mcp={mcp.url})", flush=True)

    grim = LocalPaperServer("grim", 25571)
    ncp = LocalPaperServer("ncp", 25572)
    grim.start()
    ncp.start()

    try:
        # =====================================================================
        # EDGE CASE 1: Direct GrimAC -> Updated-NCP server switch (Adapt ON!)
        # =====================================================================
        print("\n--- Edge Case 1: Direct Live Server-to-Server Switch (GrimAC -> NCP) ---", flush=True)
        player = connect_server(bridge, "127.0.0.1:25571")
        prep_arena(grim, player)
        orig = set_clean_baseline(mcp)
        st_grim = wait_profile(mcp, "GrimAC")
        check(st_grim.get("detectedProfile") == "GrimAC", "EC1a: GrimAC detected before switch", f"{st_grim.get('detectedProfile')} ({st_grim.get('confidence')}%)")

        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        for mod in ("Velocity", "Speed", "NoFall", "LiquidWalk", "Scaffold", "Timer"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        time.sleep(0.35)
        modes_grim = snapshot_core_modes(mcp)
        check(
            modes_grim["Velocity"] == "Grim2371" and modes_grim["Speed"] == "GrimCollide" and modes_grim["NoFall"] == "Grim2371-1.9+" and modes_grim["Timer.Classic.Speed"] == 1.0,
            "EC1b: GrimAC modes active before direct switch",
            f"modes={modes_grim}",
        )

        # Direct switch to NCP WITHOUT turning Active Adapt OFF!
        player = connect_server(bridge, "127.0.0.1:25572")
        prep_arena(ncp, player)
        st_ncp = wait_profile(mcp, "NoCheatPlus")
        # ModuleTimer has disableOnQuit=true in LiquidBounce, so re-enable Timer after server switch
        mcp.call("toggleModule", {"name": "Timer", "enabled": True})
        time.sleep(0.4)
        modes_ncp = snapshot_core_modes(mcp)
        check(
            st_ncp.get("detectedProfile") == "NoCheatPlus" and st_ncp.get("pingCount") == 0,
            "EC1c: Direct GrimAC->NCP switch wipes Grim pings (0 bleed) and detects NoCheatPlus",
            f"detected={st_ncp.get('detectedProfile')} ({st_ncp.get('confidence')}%), pings={st_ncp.get('pingCount')}",
        )
        check(
            modes_ncp["Velocity"] == "Reduce" and modes_ncp["Speed"] == "LegitHop" and modes_ncp["NoFall"] == "Packet" and modes_ncp["LiquidWalk"] == "NoCheatPlus" and modes_ncp["Timer.Classic.Speed"] == 1.08,
            "EC1d: Active Adapt seamlessly re-adapted modules from GrimAC -> NCP on switch",
            f"modes={modes_ncp}",
        )
        # Toggle OFF -> must restore true ORIGINAL pre-GrimAC settings!
        mcp.call("runCommand", {"command": ".mb ac adapt off"})
        time.sleep(0.3)
        restored_ec1 = snapshot_core_modes(mcp)
        check(
            restored_ec1 == orig,
            "EC1e: Adapt OFF after GrimAC->NCP switch restores true pre-GrimAC originals 100% identically",
            f"restored={restored_ec1}, orig={orig}",
        )

        # =====================================================================
        # EDGE CASE 2: Disconnect with Manual Override Active (WorldChangeEvent(null) guard)
        # =====================================================================
        print("\n--- Edge Case 2: Disconnect With Manual Override Active (TitleScreen Guard) ---", flush=True)
        player = connect_server(bridge, "127.0.0.1:25571")
        prep_arena(grim, player)
        orig2 = set_clean_baseline(mcp)
        for mod in ("Velocity", "Speed", "NoFall", "LiquidWalk", "Timer"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        mcp.call("runCommand", {"command": ".mb ac profile vulcan"})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        time.sleep(0.35)
        modes_vul = snapshot_core_modes(mcp)
        check(
            modes_vul["Speed"] == "Vulcan288" and modes_vul["LiquidWalk"] == "Vulcan291" and modes_vul["NoFall"] == "Vulcan277",
            "EC2a: Manual Vulcan override applied cleanly before kick",
            f"modes={modes_vul}",
        )
        # Kick player -> triggers DisconnectEvent + WorldChangeEvent(null)!
        grim.cmd(f"kick {player} edge_case_disconnect")
        wait_disconnect(bridge)
        time.sleep(0.8)
        modes_title = snapshot_core_modes(mcp)
        check(
            modes_title == orig2,
            "EC2b: Disconnect with manual Vulcan override restores originals and does NOT re-apply on TitleScreen",
            f"titleScreenModes={modes_title}, orig={orig2}",
        )
        # Reset profile back to auto
        bridge.request("POST", "/anticheat/config", body={"adaptEnabled": False, "manualProfile": "auto"})

        # =====================================================================
        # EDGE CASE 3: Live Dimension Change (Overworld -> Nether -> Overworld) on Real GrimAC
        # =====================================================================
        print("\n--- Edge Case 3: Dimension Change (Overworld -> Nether -> Overworld) on GrimAC ---", flush=True)
        player = connect_server(bridge, "127.0.0.1:25571")
        prep_arena(grim, player)
        orig3 = set_clean_baseline(mcp)
        wait_profile(mcp, "GrimAC")
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        mcp.call("toggleModule", {"name": "FlagCheck", "enabled": True})
        mcp.call("toggleModule", {"name": "Velocity", "enabled": True})
        mcp.call("toggleModule", {"name": "NoFall", "enabled": True})
        time.sleep(0.4)
        st_pre_dim = mcp.call("getAntiCheatStatus")
        flags_pre_dim = st_pre_dim["flagsTotal"]

        # Teleport into Nether & create safe stone pad there
        grim.cmd("execute in minecraft:the_nether run fill -4 64 -4 4 64 4 netherrack")
        grim.cmd("execute in minecraft:the_nether run fill -4 65 -4 4 70 4 air")
        grim.cmd(f"execute in minecraft:the_nether run tp {player} 0.5 65 0.5")
        time.sleep(2.2)
        st_nether = mcp.call("getAntiCheatStatus")
        modes_nether = snapshot_core_modes(mcp)
        # Return to Overworld
        grim.cmd(f"execute in minecraft:overworld run tp {player} 0.5 101 0.5")
        time.sleep(2.0)
        st_back_ow = mcp.call("getAntiCheatStatus")
        dim_flags_delta = st_back_ow["flagsTotal"] - flags_pre_dim
        check(
            dim_flags_delta == 0,
            "EC3a: Overworld -> Nether -> Overworld dimension transitions produce 0 false Watchdog flags",
            f"flagsDelta={dim_flags_delta}, ignoredTPs={st_back_ow.get('ignoredTeleports')}",
        )
        check(
            st_nether.get("detectedProfile") == "GrimAC" and modes_nether["Velocity"] == "Grim2371" and modes_nether["NoFall"] == "Grim2371-1.9+",
            "EC3b: GrimAC detection & Active Adapt stay intact inside the Nether",
            f"netherProfile={st_nether.get('detectedProfile')}({st_nether.get('confidence')}%), Velocity={modes_nether['Velocity']}, NoFall={modes_nether['NoFall']}",
        )

        # =====================================================================
        # EDGE CASE 4: Live Player Death & Respawn on Real GrimAC
        # =====================================================================
        print("\n--- Edge Case 4: Player Death & Respawn on GrimAC ---", flush=True)
        grim.cmd(f"spawnpoint {player} 0 101 0")
        time.sleep(0.4)
        flags_pre_death = mcp.call("getAntiCheatStatus")["flagsTotal"]
        grim.cmd(f"kill {player}")
        time.sleep(1.0)
        bridge.player_action("RESPAWN")
        time.sleep(1.8)
        grim.cmd(f"tp {player} 0.5 101 0.5")
        time.sleep(0.8)
        st_post_death = mcp.call("getAntiCheatStatus")
        death_flags = st_post_death["flagsTotal"] - flags_pre_death
        check(
            death_flags == 0 and len(st_post_death.get("pausedModules", [])) == 0,
            "EC4: Player death & respawn produces 0 false Watchdog flags and 0 paused modules",
            f"flagsDelta={death_flags}, paused={st_post_death.get('pausedModules')}",
        )

        # =====================================================================
        # EDGE CASE 5: Live Chorus Fruit 1600ms Eat Teleport on Real GrimAC
        # =====================================================================
        print("\n--- Edge Case 5: Live Chorus Fruit Teleport Immunity on GrimAC ---", flush=True)
        # Build solid floor & test on real flat terrain (Y=-60 -> Y=-59) so Chorus Fruit
        # teleports horizontally onto solid ground instead of dropping 160 blocks off the sky pad!
        grim.cmd("fill -18 -60 -18 18 -60 18 stone")
        grim.cmd("fill -18 -59 -18 18 -54 18 air")
        grim.cmd(f"clear {player}")
        grim.cmd(f"give {player} chorus_fruit 8")
        grim.cmd(f"tp {player} 0.5 -59 0.5 0 0")
        time.sleep(0.9)
        mcp.call("selectHotbarSlot", {"slot": 0})
        p_pre = bridge.get_player() or {}
        st_pre_chorus = mcp.call("getAntiCheatStatus")
        flags_pre_chorus = st_pre_chorus["flagsTotal"]
        ignored_pre_chorus = st_pre_chorus["ignoredTeleports"]
        # Hold for 38 ticks (>32 ticks = 1600ms eat time!)
        mcp.call("useItem", {"hand": "MAIN_HAND", "holdTicks": 38})
        time.sleep(1.5)
        p_post = bridge.get_player() or {}
        st_post_chorus = mcp.call("getAntiCheatStatus")
        pos_pre = p_pre.get("position") if isinstance(p_pre.get("position"), dict) else p_pre
        pos_post = p_post.get("position") if isinstance(p_post.get("position"), dict) else p_post
        chorus_dist = math.hypot(
            float(pos_post.get("x", 0)) - float(pos_pre.get("x", 0)),
            float(pos_post.get("z", 0)) - float(pos_pre.get("z", 0)),
        )
        chorus_flags = st_post_chorus["flagsTotal"] - flags_pre_chorus
        chorus_ignored = st_post_chorus["ignoredTeleports"] - ignored_pre_chorus
        # Return player back to Y=101 sky arena for remaining tests
        grim.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.5)
        check(
            chorus_dist > 0.5 and chorus_flags == 0 and chorus_ignored >= 1,
            "EC5: Live Chorus Fruit teleport (1600ms eat) actually teleported & produced 0 false Watchdog flags",
            f"dist={chorus_dist:.2f}m, flagsDelta={chorus_flags}, ignoredDelta={chorus_ignored}",
        )

        # =====================================================================
        # EDGE CASE 6: Rapid Stress Cycling Across All 12 Profiles x 3 Strictness
        # =====================================================================
        print("\n--- Edge Case 6: Rapid Stress Cycling (All 12 Profiles x 3 Strictness) ---", flush=True)
        orig6 = set_clean_baseline(mcp)
        for mod in ("Velocity", "Speed", "NoSlow", "NoFall", "LiquidWalk", "Scaffold", "Fly", "Timer"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        for prof in ("grim", "ncp", "anarchy", "vulcan", "polar", "intave", "matrix", "spartan", "karhu", "verus", "hypixel", "vanilla", "auto"):
            mcp.call("runCommand", {"command": f".mb ac profile {prof}"})
        for strict in ("conservative", "balanced", "loose", "conservative", "balanced"):
            mcp.call("runCommand", {"command": f".mb ac strictness {strict}"})
        time.sleep(0.4)
        mcp.call("runCommand", {"command": ".mb ac adapt off"})
        time.sleep(0.4)
        restored6 = snapshot_core_modes(mcp)
        check(
            restored6 == orig6,
            "EC6: Rapid 12-profile x 3-strictness stress cycle restores ALL original settings 100% identically",
            f"restored={restored6}, orig={orig6}",
        )

        # =====================================================================
        # EDGE CASE 7: User Manual Pin + Exempt Add/Remove + Restore Interaction
        # =====================================================================
        print("\n--- Edge Case 7: User Manual Pin + Exempt + Restore Interaction ---", flush=True)
        orig7 = set_clean_baseline(mcp)
        for mod in ("Velocity", "Speed", "NoFall", "Timer"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        mcp.call("runCommand", {"command": ".mb ac profile grim"})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        time.sleep(0.3)
        # User manually sets Speed -> Matrix7 (becomes userPinned)
        mcp.call("setModuleSetting", {"module": "Speed", "setting": "Mode", "value": "Matrix7"})
        time.sleep(0.25)
        # Exempt Speed -> must NOT overwrite user's Matrix7!
        mcp.call("runCommand", {"command": ".mb ac exempt add Speed"})
        time.sleep(0.25)
        spd_ex_add = find_setting_value(mcp.call("getModuleSettings", {"module": "Speed"}), "Mode")
        mcp.call("runCommand", {"command": ".mb ac exempt remove Speed"})
        time.sleep(0.25)
        spd_ex_rem = find_setting_value(mcp.call("getModuleSettings", {"module": "Speed"}), "Mode")
        # Restore All -> must restore non-pinned Velocity/NoFall/Timer while preserving pinned Speed=Matrix7!
        mcp.call("runCommand", {"command": ".mb ac restore"})
        time.sleep(0.3)
        post_restore7 = snapshot_core_modes(mcp)
        check(
            spd_ex_add == "Matrix7" and spd_ex_rem == "Matrix7"
            and post_restore7["Speed"] == "Matrix7"
            and post_restore7["Velocity"] == orig7["Velocity"]
            and post_restore7["NoFall"] == orig7["NoFall"]
            and post_restore7["Timer.Classic.Speed"] == orig7["Timer.Classic.Speed"],
            "EC7: User-pinned Speed=Matrix7 survives exempt add/remove AND restore while non-pinned restore cleanly",
            f"exAdd={spd_ex_add}, exRem={spd_ex_rem}, postRestore={post_restore7}",
        )

        # =====================================================================
        # EDGE CASE 8: Conservative Auto-Disable + User Manual Re-Enable Pin (No Tug-of-War)
        # =====================================================================
        print("\n--- Edge Case 8: Conservative Auto-Disable + Manual Re-Enable Override ---", flush=True)
        set_clean_baseline(mcp)
        mcp.call("toggleModule", {"name": "Fly", "enabled": True})
        mcp.call("runCommand", {"command": ".mb ac profile grim"})
        mcp.call("runCommand", {"command": ".mb ac strictness conservative"})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        time.sleep(0.3)
        en1 = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        # User deliberately re-enables Fly while in Conservative mode!
        mcp.call("toggleModule", {"name": "Fly", "enabled": True})
        time.sleep(0.25)
        # Trigger another apply cycle via config refresh
        mcp.call("runCommand", {"command": ".mb ac profile grim"})
        time.sleep(0.3)
        en2 = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        check(
            "Fly" not in en1 and "Fly" in en2,
            "EC8: Conservative disables Fly, and manual re-enable pins Fly.Enabled so Adapt stops fighting user",
            f"disabledByConservative={'Fly' not in en1}, stayedEnabledAfterReapply={'Fly' in en2}",
        )

        # =====================================================================
        # EDGE CASE 9: Individual Packet Hygiene Toggle Isolation on Real GrimAC
        # =====================================================================
        print("\n--- Edge Case 9: Individual Packet Hygiene Toggle Isolation (Real GrimAC) ---", flush=True)
        set_clean_baseline(mcp)
        grim.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.5)
        mcp.call("runCommand", {"command": ".mb ac profile grim"})
        mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        time.sleep(0.3)

        # 9A: dedupSlot OFF -> duplicate slots NOT dropped (GrimAC BadPacketsA fires!)
        bridge.request("POST", "/anticheat/config", body={"hygiene": {"dedupSlot": False}})
        time.sleep(0.2)
        dedup_before_off = mcp.call("getAntiCheatStatus")["hygieneStats"]["dedupedSlots"]
        t0 = int(time.time() * 1000)
        for _ in range(5):
            bridge.select_hotbar_slot(1)
            time.sleep(0.08)
        time.sleep(0.3)
        t1 = int(time.time() * 1000)
        dedup_delta_off = mcp.call("getAntiCheatStatus")["hygieneStats"]["dedupedSlots"] - dedup_before_off
        bp_off = query_grim_sqlite(t0, t1).get("BadPacketsA", 0)

        # 9B: dedupSlot ON -> duplicate slots dropped (GrimAC BadPacketsA == 0!)
        bridge.request("POST", "/anticheat/config", body={"hygiene": {"dedupSlot": True}})
        time.sleep(0.2)
        dedup_before_on = mcp.call("getAntiCheatStatus")["hygieneStats"]["dedupedSlots"]
        t2 = int(time.time() * 1000)
        for _ in range(5):
            bridge.select_hotbar_slot(1)
            time.sleep(0.08)
        time.sleep(0.3)
        t3 = int(time.time() * 1000)
        dedup_delta_on = mcp.call("getAntiCheatStatus")["hygieneStats"]["dedupedSlots"] - dedup_before_on
        bp_on = query_grim_sqlite(t2, t3).get("BadPacketsA", 0)
        check(
            dedup_delta_off == 0 and bp_off > 0 and dedup_delta_on >= 4 and bp_on == 0,
            "EC9a: dedupSlot toggle isolates BadPacketsA cleanly (OFF: VLs>0, ON: deduped>=4 & 0 VLs)",
            f"OFF(dedup={dedup_delta_off}, BadPacketsA={bp_off}) -> ON(dedup={dedup_delta_on}, BadPacketsA={bp_on})",
        )

        # 9C: TimerBudgetGuard clamps even when Timer.Mode.Classic.Speed is USER-PINNED to 1.8x!
        mcp.call("toggleModule", {"name": "Timer", "enabled": True})
        time.sleep(0.2)
        mcp.call("setModuleSetting", {"module": "Timer", "setting": "Mode.Classic.Speed", "value": 1.8})
        time.sleep(0.2)
        clamps_pre = mcp.call("getAntiCheatStatus")["hygieneStats"]["timerClamps"]
        t4 = int(time.time() * 1000)
        time.sleep(2.2)
        t5 = int(time.time() * 1000)
        clamps_delta = mcp.call("getAntiCheatStatus")["hygieneStats"]["timerClamps"] - clamps_pre
        timer_vls_clamped = query_grim_sqlite(t4, t5).get("Timer", 0)
        mcp.call("toggleModule", {"name": "Timer", "enabled": False})
        check(
            clamps_delta > 15 and timer_vls_clamped == 0,
            "EC9b: TimerBudgetGuard clamps runtime Timer even when user pins slider to 1.8x (0 GrimAC Timer VLs)",
            f"timerClampsDelta={clamps_delta}, grimTimerVLs={timer_vls_clamped}",
        )

        # =====================================================================
        # EDGE CASE 10: Watchdog Culprit Isolation + Timed Auto-Resume (3s) on Real GrimAC
        # =====================================================================
        print("\n--- Edge Case 10: Watchdog Culprit Isolation & 3s Auto-Resume on Real GrimAC ---", flush=True)
        set_clean_baseline(mcp)
        grim.cmd(f"tp {player} 0.5 101 -10.5 0 0")
        time.sleep(0.6)
        bridge.request("POST", "/anticheat/config", body={"adaptEnabled": False, "manualProfile": "auto", "autoResumeCooldownSec": 3})
        mcp.call("toggleModule", {"name": "FlagCheck", "enabled": True})
        mcp.call("toggleModule", {"name": "NoSlow", "enabled": True})  # innocent non-offending module
        mcp.call("setModuleSetting", {"module": "Fly", "setting": "Mode", "value": "Vanilla"})
        mcp.call("toggleModule", {"name": "Fly", "enabled": True})
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": True})
        time.sleep(2.5)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": False})

        st_wd = mcp.call("getAntiCheatStatus")
        paused_list = st_wd.get("pausedModules", [])
        paused_names = [p.get("module") for p in paused_list]
        en_during_pause = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        has_resume_ts = any(p.get("resumeAtMs") is not None for p in paused_list)
        check(
            len(paused_names) >= 1 and "NoSlow" in en_during_pause and has_resume_ts,
            "EC10a: Watchdog paused offending movement culprit with scheduled resumeAtMs while keeping innocent NoSlow ON",
            f"paused={paused_list}, NoSlow_enabled={'NoSlow' in en_during_pause}",
        )

        # Wait 4.2s (> 3s cooldown) and verify automatic resume!
        time.sleep(4.2)
        st_resumed = mcp.call("getAntiCheatStatus")
        en_after_resume = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        resumed_ok = len(st_resumed.get("pausedModules", [])) == 0 and any(name in en_after_resume for name in paused_names)
        check(
            resumed_ok,
            "EC10b: Watchdog automatically resumed paused culprit after 3s cooldown",
            f"previouslyPaused={paused_names}, stillPaused={st_resumed.get('pausedModules')}, reEnabled={[n for n in paused_names if n in en_after_resume]}",
        )

        # Clean up
        set_clean_baseline(mcp)
        bridge.request("POST", "/anticheat/config", body={"autoResumeCooldownSec": 8})

        # Verify zero exceptions in latest.log
        if LOG_PATH.exists():
            txt = LOG_PATH.read_text(encoding="utf-8", errors="replace")
            bad = [
                ln for ln in txt.splitlines()
                if ("anticheat" in ln.lower() or "setbackwatchdog" in ln.lower())
                and any(k in ln for k in ("Exception", "Error", "FATAL", "NullPointer"))
            ]
            check(len(bad) == 0, "Zero AntiCheat errors/exceptions in client latest.log", f"errors={bad[:5]}")

    finally:
        grim.stop()
        ncp.stop()

    print("\n" + "=" * 72, flush=True)
    print(f"ANTICHEAT EDGE-CASE SUITE SUMMARY: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
    print("=" * 72, flush=True)
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
