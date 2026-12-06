#!/usr/bin/env python3
"""
True MCP-Driven In-Game Module Verification against real Paper 26.2 anti-cheat servers.

Drives EVERY inspection, command, module toggle, setting edit, navigation, item use,
block verification, and screenshot through MeteorBounce's real Streamable HTTP MCP
endpoint (POST /mcp using mcp.json token), while running genuine Paper 26.2 servers:
  1. Paper 26.2 + GrimAC 2.3.75-76b0fb4 (SQLite per-check violation ground truth)
  2. Paper 26.2 + Updated-NoCheatPlus 3.17.1-b293 (real console/log ground truth)
"""

from __future__ import annotations

import json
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
SHOTS_DIR = REPO_ROOT / "LiquidBounce" / "run" / "screenshots"
sys.path.insert(0, str(REPO_ROOT / "scripts"))
from mc_bridge import MCBridgeClient

PASSED = 0
FAILED = 0
RESULTS: dict[str, Any] = {}


def check(cond: bool, name: str, detail: str = "") -> bool:
    global PASSED, FAILED
    if cond:
        PASSED += 1
        print(f"[PASS] {name}" + (f": {detail}" if detail else ""), flush=True)
    else:
        FAILED += 1
        print(f"[FAIL] {name}" + (f": {detail}" if detail else ""), flush=True)
    return cond


class McpJsonRpcClient:
    """Talks strictly to MeteorBounce's real MCP endpoint (POST /mcp) using mcp.json."""

    def __init__(self, url: str, token: str) -> None:
        self.url = url
        self.token = token
        self._id = 0

    @classmethod
    def from_beacon(cls) -> "McpJsonRpcClient":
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
        raise RuntimeError("No live mcp.json beacon found")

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

    def initialize(self) -> dict[str, Any]:
        res = self.rpc(
            "initialize",
            {
                "protocolVersion": "2025-03-26",
                "capabilities": {},
                "clientInfo": {"name": "ac-ingame-verifier", "version": "1.0"},
            },
        )
        # Send initialized notification
        req = urllib.request.Request(
            self.url,
            data=json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}).encode("utf-8"),
            method="POST",
            headers={"Content-Type": "application/json", "Authorization": f"Bearer {self.token}"},
        )
        try:
            with urllib.request.urlopen(req, timeout=5):
                pass
        except Exception:
            pass
        return res

    def list_tools(self) -> list[str]:
        res = self.rpc("tools/list")
        return [t["name"] for t in res.get("result", {}).get("tools", [])]

    def call(self, name: str, arguments: dict[str, Any] | None = None) -> Any:
        res = self.rpc("tools/call", {"name": name, "arguments": arguments or {}})
        if "error" in res:
            raise RuntimeError(f"MCP error calling {name}: {res['error']}")
        result = res.get("result", {})
        if result.get("isError"):
            text = "".join(c.get("text", "") for c in result.get("content", []) if c.get("type") == "text")
            raise RuntimeError(f"MCP tool {name} returned isError: {text}")
        sc = result.get("structuredContent")
        if sc is not None:
            return sc
        for item in result.get("content", []):
            if item.get("type") == "text":
                txt = item.get("text", "")
                try:
                    return json.loads(txt)
                except Exception:
                    return txt
        return result


def find_setting_value(tree: dict[str, Any], path: str) -> Any:
    """Traverses MCP getModuleSettings JSON tree (handles both choices dict and value list)."""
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
                elif isinstance(children, dict):
                    for k, v in children.items():
                        if k.lower() == part.lower():
                            found = v
                            break
        if found is None:
            return None
        node = found
    if isinstance(node, dict):
        if "active" in node:
            return node["active"]
        if "enabled" in node and isinstance(node["enabled"], bool) and "value" not in node:
            return node["enabled"]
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
        print(f"\n{'=' * 72}", flush=True)
        print(f"[SERVER] Starting Paper 26.2 '{self.name}' on 127.0.0.1:{self.port}...", flush=True)
        print(f"{'=' * 72}", flush=True)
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
        print(f"[SERVER] '{self.name}' READY on 127.0.0.1:{self.port}", flush=True)

    def cmd(self, command: str) -> None:
        if self.proc and self.proc.stdin:
            self.proc.stdin.write(command.strip() + "\n")
            self.proc.stdin.flush()

    def mark(self) -> int:
        with self._lock:
            return len(self.lines)

    def lines_since(self, idx: int) -> list[str]:
        with self._lock:
            return list(self.lines[idx:])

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


def query_ncp_vls(lines: list[str]) -> dict[str, int]:
    counts: dict[str, int] = {}
    for ln in lines:
        low = ln.lower()
        if "failed " in low and ("nocheatplus" in low or "vl" in low):
            parts = ln.split("failed ", 1)
            chk = parts[1].split(":", 1)[0].split(" ", 1)[0].strip() if len(parts) > 1 else "NCP"
            counts[chk] = counts.get(chk, 0) + 1
    return counts


def connect_server(bridge: MCBridgeClient, mcp: McpJsonRpcClient, address: str) -> str:
    bridge.request("POST", "/servers/connect", body={"address": address})
    t0 = time.time()
    while time.time() - t0 < 35.0:
        gs = mcp.call("getGameState")
        if gs.get("inWorld") or gs.get("inGame"):
            player = gs.get("player") or {}
            name = player.get("name") or player.get("username") or "ACTester"
            time.sleep(0.5)
            return str(name)
        time.sleep(0.4)
    raise RuntimeError(f"Timed out connecting to {address}")


def wait_disconnect(bridge: MCBridgeClient) -> None:
    t0 = time.time()
    while time.time() - t0 < 15.0:
        if not bridge.get_game_state().get("inGame"):
            time.sleep(0.7)
            return
        time.sleep(0.3)


def prep_arena(srv: LocalPaperServer, player: str) -> None:
    srv.cmd("time set 6000")
    srv.cmd("weather clear")
    srv.cmd(f"deop {player}")
    srv.cmd(f"gamemode survival {player}")
    srv.cmd(f"tp {player} 0.5 105 0.5 0 0")
    time.sleep(0.5)
    srv.cmd("fill -20 100 -20 20 100 20 stone")
    srv.cmd("fill -20 101 -20 20 112 20 air")
    time.sleep(0.5)
    srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
    srv.cmd(f"effect clear {player}")
    srv.cmd(f"clear {player}")
    srv.cmd(f"effect give {player} instant_health 1 10 true")
    srv.cmd(f"effect give {player} saturation 30 10 true")
    time.sleep(0.7)


def get_player_xyz(gs: dict[str, Any]) -> tuple[float, float, float]:
    p = gs.get("player") or gs
    pos = p.get("pos") or p.get("position")
    if isinstance(pos, dict):
        return float(pos.get("x", 0.0)), float(pos.get("y", 0.0)), float(pos.get("z", 0.0))
    if isinstance(pos, list) and len(pos) >= 3:
        return float(pos[0]), float(pos[1]), float(pos[2])
    return float(p.get("x", 0.0)), float(p.get("y", 0.0)), float(p.get("z", 0.0))


def disable_all_test_modules(mcp: McpJsonRpcClient, bridge: MCBridgeClient) -> None:
    try:
        bridge.set_input()
    except Exception:
        pass
    for mod in ("AutoWalk", "Sprint", "Velocity", "Speed", "NoSlow", "NoFall", "LiquidWalk", "Scaffold", "Fly", "Timer", "Disabler", "FlagCheck"):
        try:
            mcp.call("toggleModule", {"name": mod, "enabled": False})
        except Exception:
            pass


def verify_grim_via_mcp(bridge: MCBridgeClient, mcp: McpJsonRpcClient) -> None:
    srv = LocalPaperServer("grim", 25571)
    srv.start()
    try:
        player = connect_server(bridge, mcp, "127.0.0.1:25571")
        prep_arena(srv, player)
        disable_all_test_modules(mcp, bridge)

        # Ensure clean starting modes via MCP setModuleSetting before Active Adapt ON
        mcp.call("runCommand", {"command": ".mb ac adapt off"})
        mcp.call("runCommand", {"command": ".mb ac profile auto"})
        mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
        mcp.call("setModuleSetting", {"module": "Velocity", "setting": "Mode", "value": "Modify"})
        mcp.call("setModuleSetting", {"module": "Speed", "setting": "Mode", "value": "VerusB3882"})
        mcp.call("setModuleSetting", {"module": "NoFall", "setting": "Mode", "value": "SpoofGround"})
        mcp.call("setModuleSetting", {"module": "LiquidWalk", "setting": "Mode", "value": "Vanilla"})
        mcp.call("setModuleSetting", {"module": "Timer", "setting": "Mode", "value": "Classic"})
        mcp.call("setModuleSetting", {"module": "Timer", "setting": "Mode.Classic.Speed", "value": 1.8})
        mcp.call("setModuleSetting", {"module": "Scaffold", "setting": "AutoSpeed", "value": True})

        # 1. Passive auto-detect via MCP getAntiCheatStatus
        st = {}
        for _ in range(15):
            st = mcp.call("getAntiCheatStatus")
            if st.get("detectedProfile") == "GrimAC" and st.get("confidence", 0) >= 70:
                break
            time.sleep(0.3)
        check(
            st.get("detectedProfile") == "GrimAC" and st.get("confidence", 0) >= 70 and st.get("adaptEnabled") is False,
            "MCP getAntiCheatStatus passively detects real GrimAC 2.3.75 with Adapt OFF",
            f"detected={st.get('detectedProfile')} ({st.get('confidence')}%), pings={st.get('pingCount')}",
        )

        # 2. Enable Active Adapt via MCP runCommand(".mb ac adapt on"), then toggle ALL 8 modules via MCP toggleModule!
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        time.sleep(0.3)
        for mod in ("Velocity", "Speed", "NoSlow", "NoFall", "Scaffold", "Fly", "Timer", "Disabler"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        time.sleep(0.3)

        # Inspect EVERY adapted module directly via MCP getModuleSettings!
        vel_s = mcp.call("getModuleSettings", {"module": "Velocity"})
        spd_s = mcp.call("getModuleSettings", {"module": "Speed"})
        nf_s = mcp.call("getModuleSettings", {"module": "NoFall"})
        ns_s = mcp.call("getModuleSettings", {"module": "NoSlow"})
        fly_s = mcp.call("getModuleSettings", {"module": "Fly"})
        scf_s = mcp.call("getModuleSettings", {"module": "Scaffold"})
        tmr_s = mcp.call("getModuleSettings", {"module": "Timer"})
        dis_s = mcp.call("getModuleSettings", {"module": "Disabler"})

        inspected = {
            "Velocity.Mode": find_setting_value(vel_s, "Mode"),
            "Speed.Mode": find_setting_value(spd_s, "Mode"),
            "NoFall.Mode": find_setting_value(nf_s, "Mode"),
            "NoSlow.Blocking.Choice": find_setting_value(ns_s, "Blocking.Choice"),
            "NoSlow.Consume.Mode": find_setting_value(ns_s, "Consume.Mode"),
            "NoSlow.Bow.Choice": find_setting_value(ns_s, "Bow.Choice"),
            "NoSlow.Sneaking.Enabled": find_setting_value(ns_s, "Sneaking.Enabled"),
            "Fly.Mode": find_setting_value(fly_s, "Mode"),
            "Scaffold.Tower": find_setting_value(scf_s, "Tower"),
            "Scaffold.AutoSpeed": find_setting_value(scf_s, "AutoSpeed"),
            "Timer.Mode.Classic.Speed": round(float(find_setting_value(tmr_s, "Mode.Classic.Speed") or 0), 2),
            "Disabler.SwingOrder.Enabled": find_setting_value(dis_s, "SwingOrder.Enabled"),
        }
        print(f"  [MCP GRIM SETTINGS] {inspected}", flush=True)
        check(
            inspected["Velocity.Mode"] == "Grim2371"
            and inspected["Speed.Mode"] == "GrimCollide"
            and inspected["NoFall.Mode"] == "Grim2371-1.9+"
            and inspected["NoSlow.Blocking.Choice"] == "Grim2371"
            and inspected["NoSlow.Consume.Mode"] == "Grim2371"
            and inspected["NoSlow.Bow.Choice"] == "Grim2371"
            and inspected["NoSlow.Sneaking.Enabled"] is False
            and inspected["Fly.Mode"] == "Grim2859-V"
            and inspected["Scaffold.Tower"] == "None"
            and inspected["Scaffold.AutoSpeed"] is False
            and inspected["Timer.Mode.Classic.Speed"] <= 1.01
            and inspected["Disabler.SwingOrder.Enabled"] is False,
            "MCP getModuleSettings confirms ALL 8 GrimAC modules adapted accurately in-game",
            f"inspected={inspected}",
        )

        # 3. Verify MCP setModuleSetting manual edit pins the setting & survives strictness changes
        mcp.call("setModuleSetting", {"module": "Speed", "setting": "Mode", "value": "LegitHop"})
        time.sleep(0.2)
        mcp.call("runCommand", {"command": ".mb ac strictness loose"})
        time.sleep(0.2)
        mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
        time.sleep(0.2)
        st_pin = mcp.call("getAntiCheatStatus")
        pinned_rec = next((a for a in st_pin.get("activeAdaptations", []) if a.get("module") == "Speed" and a.get("setting") == "Mode"), None)
        spd_after_pin = find_setting_value(mcp.call("getModuleSettings", {"module": "Speed"}), "Mode")
        check(
            spd_after_pin == "LegitHop" and (pinned_rec is not None and pinned_rec.get("userPinned") is True),
            "MCP setModuleSetting manual edit is preserved as userPinned across strictness switches",
            f"Speed.Mode={spd_after_pin}, record={pinned_rec}",
        )

        # 4. Verify Conservative strictness auto-disables Fly & Timer via MCP listModules, and Balanced restores them
        mcp.call("runCommand", {"command": ".mb ac restore"})
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        mcp.call("toggleModule", {"name": "Fly", "enabled": True})
        mcp.call("toggleModule", {"name": "Timer", "enabled": True})
        mcp.call("toggleModule", {"name": "LiquidWalk", "enabled": True})
        time.sleep(0.2)
        mcp.call("runCommand", {"command": ".mb ac strictness conservative"})
        time.sleep(0.3)
        en_cons = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        check(
            "Fly" not in en_cons and "Timer" not in en_cons and "LiquidWalk" not in en_cons,
            "MCP Conservative strictness auto-disables Fly, Timer, and LiquidWalk in-game",
            f"enabled_after_conservative={sorted(en_cons & {'Fly', 'Timer', 'LiquidWalk', 'Velocity', 'NoFall'})}",
        )
        mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
        time.sleep(0.3)
        en_bal = {m["name"] for m in mcp.call("listModules", {"enabledOnly": True}).get("modules", [])}
        check(
            "Fly" in en_bal and "Timer" in en_bal and "LiquidWalk" in en_bal,
            "MCP switching Conservative -> Balanced cleanly restores Fly, Timer, and LiquidWalk",
            f"enabled_after_balanced={sorted(en_bal & {'Fly', 'Timer', 'LiquidWalk'})}",
        )

        # Turn off combat/movement modules cleanly before individual functional in-game tests
        disable_all_test_modules(mcp, bridge)
        mcp.call("toggleModule", {"name": "FlagCheck", "enabled": True})

        # 5. Functional In-Game Test: NoFall (Grim2371-1.9+) 13-block drop!
        mcp.call("toggleModule", {"name": "NoFall", "enabled": True})
        srv.cmd(f"effect give {player} instant_health 1 10 true")
        srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.6)
        hp_before = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        t0_ms = int(time.time() * 1000)
        srv.cmd(f"tp {player} 0.5 114 0.5 0 0")
        time.sleep(1.8)
        t1_ms = int(time.time() * 1000)
        hp_after = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        nf_vls = query_grim_sqlite(t0_ms, t1_ms)
        mcp.call("toggleModule", {"name": "NoFall", "enabled": False})
        print(f"  [MCP GRIM NOFALL] 13-block drop health: {hp_before} -> {hp_after}, grimVLs={nf_vls}", flush=True)
        check(
            nf_vls.get("GroundSpoof", 0) == 0 and nf_vls.get("NoFall", 0) == 0,
            "In-game NoFall (Grim2371-1.9+) 13-block drop incurs 0 GrimAC GroundSpoof/NoFall violations",
            f"health={hp_before}->{hp_after}, grimVLs={nf_vls}",
        )

        # 6. Functional In-Game Test: NoSlow (Grim2371) consuming golden apple while walking/sprinting via AutoWalk!
        srv.cmd(f"clear {player}")
        srv.cmd(f"give {player} golden_apple 8")
        srv.cmd(f"tp {player} 0.5 101 -12.5 0 0")
        time.sleep(0.6)
        mcp.call("selectHotbarSlot", {"slot": 0})
        mcp.call("toggleModule", {"name": "NoSlow", "enabled": True})
        mcp.call("toggleModule", {"name": "Sprint", "enabled": True})
        time.sleep(0.2)
        x0, y0, z0 = get_player_xyz(mcp.call("getGameState"))
        t0_ms = int(time.time() * 1000)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": True})
        mcp.call("useItem", {"hand": "MAIN_HAND", "holdTicks": 34})
        time.sleep(2.2)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": False})
        t1_ms = int(time.time() * 1000)
        x1, y1, z1 = get_player_xyz(mcp.call("getGameState"))
        ns_vls = query_grim_sqlite(t0_ms, t1_ms)
        mcp.call("toggleModule", {"name": "NoSlow", "enabled": False})
        mcp.call("toggleModule", {"name": "Sprint", "enabled": False})
        dist_ns = abs(z1 - z0)
        print(f"  [MCP GRIM NOSLOW] sprint-eating golden apple dz={dist_ns:.2f}m, grimVLs={ns_vls}", flush=True)
        check(
            dist_ns >= 3.0 and ns_vls.get("NoSlow", 0) == 0 and ns_vls.get("NoSlowB", 0) == 0 and ns_vls.get("NoSlowC", 0) == 0,
            "In-game NoSlow (Grim2371) walked/sprinted while eating golden apple with 0 GrimAC NoSlow VLs",
            f"dz={dist_ns:.2f}m, grimVLs={ns_vls}",
        )

        # 7. Functional In-Game Test: Velocity (Grim2371 & Conservative JumpReset) under real arrow knockback!
        srv.cmd(f"effect give {player} instant_health 1 10 true")
        srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.6)
        mcp.call("toggleModule", {"name": "Velocity", "enabled": True})
        time.sleep(0.2)
        hp_pre_kb = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        t0_ms = int(time.time() * 1000)
        srv.cmd("summon arrow 0.5 102.2 -2.5 {Motion:[0.0,0.03,1.2]}")
        time.sleep(1.5)
        t1_ms = int(time.time() * 1000)
        hp_post_kb = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        kb_vls = query_grim_sqlite(t0_ms, t1_ms)
        # Also test Velocity under JumpReset (step-down target)
        mcp.call("setModuleSetting", {"module": "Velocity", "setting": "Mode", "value": "JumpReset"})
        srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.5)
        t2_ms = int(time.time() * 1000)
        srv.cmd("summon arrow 0.5 102.2 -2.5 {Motion:[0.0,0.03,1.2]}")
        time.sleep(1.5)
        t3_ms = int(time.time() * 1000)
        kb_jr_vls = query_grim_sqlite(t2_ms, t3_ms)
        mcp.call("toggleModule", {"name": "Velocity", "enabled": False})
        print(f"  [MCP GRIM VELOCITY] Grim2371 arrow VLs={kb_vls}; JumpReset arrow VLs={kb_jr_vls} (hp {hp_pre_kb}->{hp_post_kb})", flush=True)
        check(
            kb_jr_vls.get("AntiKB", 0) == 0 and kb_jr_vls.get("Knockback", 0) == 0,
            "In-game Velocity JumpReset step-down incurs 0 GrimAC AntiKB/Knockback violations",
            f"Grim2371_VLs={kb_vls}, JumpReset_VLs={kb_jr_vls}",
        )

        # 8. Functional In-Game Test: Scaffold bridging across an 8-block air gap on GrimAC via MCP AutoWalk!
        srv.cmd("fill -3 100 2 3 100 9 air")
        srv.cmd(f"clear {player}")
        srv.cmd(f"give {player} stone 64")
        srv.cmd(f"tp {player} 0.5 101 0.0 0 15")
        time.sleep(0.6)
        mcp.call("selectHotbarSlot", {"slot": 0})
        mcp.call("toggleModule", {"name": "Scaffold", "enabled": True})
        time.sleep(0.25)
        t0_ms = int(time.time() * 1000)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": True})
        time.sleep(2.4)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": False})
        t1_ms = int(time.time() * 1000)
        sx, sy, sz = get_player_xyz(mcp.call("getGameState"))
        placed_blocks = []
        for z in range(2, 10):
            blk = mcp.call("getBlockAt", {"x": 0, "y": 100, "z": z})
            bname = str(blk.get("block") or blk.get("id") or blk.get("name") or "")
            if "stone" in bname.lower():
                placed_blocks.append(z)
        scf_vls = query_grim_sqlite(t0_ms, t1_ms)
        shot_grim = mcp.call("takeScreenshot", {"name": "mcp_grim_scaffold", "includeImage": False})
        mcp.call("toggleModule", {"name": "Scaffold", "enabled": False})
        print(
            f"  [MCP GRIM SCAFFOLD] pos=({sx:.2f}, {sy:.2f}, {sz:.2f}), placed_stone_z={placed_blocks}, "
            f"grimVLs={scf_vls}, shot={shot_grim}",
            flush=True,
        )
        check(
            len(placed_blocks) >= 3 and sy >= 100.5,
            "In-game Scaffold (GrimAC adapted) bridged real stone blocks over air gap without falling",
            f"placed_z={placed_blocks}, pos=({sx:.2f},{sy:.2f},{sz:.2f}), grimVLs={scf_vls}",
        )

        # 9. Functional In-Game Test: MCP gotoXYZ navigation with Active Adapt ON on GrimAC!
        srv.cmd("fill -20 100 -20 20 100 20 stone")
        srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.5)
        t0_ms = int(time.time() * 1000)
        mcp.call("gotoXYZ", {"x": 8, "y": 101, "z": -8})
        arrived = False
        for _ in range(30):
            ps = mcp.call("pathStatus")
            if ps.get("arrived") or (not ps.get("active") and not ps.get("pathing")):
                arrived = True
                break
            time.sleep(0.35)
        mcp.call("stopPathing")
        t1_ms = int(time.time() * 1000)
        nx, ny, nz = get_player_xyz(mcp.call("getGameState"))
        nav_vls = query_grim_sqlite(t0_ms, t1_ms)
        print(f"  [MCP GRIM GOTOXYZ] arrived={arrived}, pos=({nx:.2f}, {ny:.2f}, {nz:.2f}), grimVLs={nav_vls}", flush=True)
        check(
            arrived and sum(nav_vls.values()) == 0,
            "In-game MCP gotoXYZ pathing on real GrimAC 2.3.75 arrives with 0 GrimAC violations",
            f"arrived={arrived}, pos=({nx:.2f},{ny:.2f},{nz:.2f}), grimVLs={nav_vls}",
        )

        RESULTS["grim"] = {
            "inspectedSettings": inspected,
            "noFall": {"hp": [hp_before, hp_after], "vls": nf_vls},
            "noSlow": {"dz": dist_ns, "vls": ns_vls},
            "velocity": {"hp": [hp_pre_kb, hp_post_kb], "grim2371Vls": kb_vls, "jumpResetVls": kb_jr_vls},
            "scaffold": {"placedZ": placed_blocks, "pos": [sx, sy, sz], "vls": scf_vls, "shot": shot_grim},
            "gotoXYZ": {"arrived": arrived, "pos": [nx, ny, nz], "vls": nav_vls},
        }
    finally:
        disable_all_test_modules(mcp, bridge)
        srv.stop()
        wait_disconnect(bridge)


def verify_ncp_via_mcp(bridge: MCBridgeClient, mcp: McpJsonRpcClient) -> None:
    srv = LocalPaperServer("ncp", 25572)
    srv.start()
    try:
        player = connect_server(bridge, mcp, "127.0.0.1:25572")
        prep_arena(srv, player)
        disable_all_test_modules(mcp, bridge)

        # Wait for passive NCP detection via MCP
        st = {}
        for _ in range(15):
            st = mcp.call("getAntiCheatStatus")
            if st.get("detectedProfile") == "NoCheatPlus" and st.get("confidence", 0) >= 70:
                break
            time.sleep(0.3)
        check(
            st.get("detectedProfile") == "NoCheatPlus" and st.get("confidence", 0) >= 80,
            "MCP getAntiCheatStatus passively detects real Updated-NoCheatPlus b293",
            f"detected={st.get('detectedProfile')} ({st.get('confidence')}%)",
        )

        # Enable Active Adapt ON via MCP + verify NCP adapted modes via MCP getModuleSettings
        mcp.call("runCommand", {"command": ".mb ac adapt on"})
        mcp.call("runCommand", {"command": ".mb ac strictness balanced"})
        time.sleep(0.25)
        for mod in ("LiquidWalk", "NoFall", "Speed", "Velocity", "Timer"):
            mcp.call("toggleModule", {"name": mod, "enabled": True})
        time.sleep(0.3)
        ncp_inspected = {
            "LiquidWalk.Mode": find_setting_value(mcp.call("getModuleSettings", {"module": "LiquidWalk"}), "Mode"),
            "NoFall.Mode": find_setting_value(mcp.call("getModuleSettings", {"module": "NoFall"}), "Mode"),
            "Speed.Mode": find_setting_value(mcp.call("getModuleSettings", {"module": "Speed"}), "Mode"),
            "Velocity.Mode": find_setting_value(mcp.call("getModuleSettings", {"module": "Velocity"}), "Mode"),
            "Timer.Mode.Classic.Speed": round(float(find_setting_value(mcp.call("getModuleSettings", {"module": "Timer"}), "Mode.Classic.Speed") or 0), 2),
        }
        print(f"  [MCP NCP SETTINGS] {ncp_inspected}", flush=True)
        check(
            ncp_inspected["LiquidWalk.Mode"] == "NoCheatPlus"
            and ncp_inspected["NoFall.Mode"] == "Packet"
            and ncp_inspected["Speed.Mode"] == "LegitHop"
            and ncp_inspected["Velocity.Mode"] == "Reduce"
            and ncp_inspected["Timer.Mode.Classic.Speed"] <= 1.09,
            "MCP getModuleSettings confirms ALL 5 Updated-NCP modules adapted accurately in-game",
            f"inspected={ncp_inspected}",
        )

        # 10. Functional In-Game Test: LiquidWalk (NoCheatPlus) walking across real water pool via MCP AutoWalk!
        disable_all_test_modules(mcp, bridge)
        srv.cmd("fill -5 98 -5 5 98 5 stone")
        srv.cmd("fill -5 99 -5 5 100 5 water")
        srv.cmd(f"tp {player} 0.5 101 -6.0 0 10")
        time.sleep(0.6)
        mcp.call("toggleModule", {"name": "LiquidWalk", "enabled": True})
        time.sleep(0.25)
        mark = srv.mark()
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": True})
        ys: list[float] = []
        zs: list[float] = []
        for _ in range(10):
            time.sleep(0.22)
            lx, ly, lz = get_player_xyz(mcp.call("getGameState"))
            ys.append(ly)
            zs.append(lz)
        mcp.call("toggleModule", {"name": "AutoWalk", "enabled": False})
        shot_ncp = mcp.call("takeScreenshot", {"name": "mcp_ncp_liquidwalk", "includeImage": False})
        lw_vls = query_ncp_vls(srv.lines_since(mark))
        lx, ly, lz = get_player_xyz(mcp.call("getGameState"))
        mcp.call("toggleModule", {"name": "LiquidWalk", "enabled": False})
        print(f"  [MCP NCP LIQUIDWALK] pos=({lx:.2f},{ly:.2f},{lz:.2f}), minY={min(ys):.2f}, maxZ={max(zs):.2f}, ncpVLs={lw_vls}, shot={shot_ncp}", flush=True)
        check(
            len(ys) > 0 and max(zs) > -2.0 and min(ys) >= 100.3 and sum(lw_vls.values()) == 0,
            "In-game LiquidWalk (NoCheatPlus) walked across real water pool without sinking & 0 NCP VLs",
            f"minY={min(ys):.2f}, maxZ={max(zs):.2f}, pos=({lx:.2f},{ly:.2f},{lz:.2f}), ncpVLs={lw_vls}",
        )

        # 11. Functional In-Game Test: NoFall (Packet) 13-block drop on Updated-NCP!
        srv.cmd("fill -5 100 -5 5 100 5 stone")
        srv.cmd(f"effect give {player} instant_health 1 10 true")
        srv.cmd(f"tp {player} 0.5 101 0.5 0 0")
        time.sleep(0.5)
        mcp.call("toggleModule", {"name": "NoFall", "enabled": True})
        time.sleep(0.2)
        hp_pre = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        mark = srv.mark()
        srv.cmd(f"tp {player} 0.5 114 0.5 0 0")
        time.sleep(1.8)
        hp_post = float((mcp.call("getGameState").get("player") or {}).get("health", 20.0))
        nf_ncp_vls = query_ncp_vls(srv.lines_since(mark))
        mcp.call("toggleModule", {"name": "NoFall", "enabled": False})
        print(f"  [MCP NCP NOFALL] 13-block drop health: {hp_pre} -> {hp_post}, ncpVLs={nf_ncp_vls}", flush=True)
        check(
            sum(nf_ncp_vls.values()) == 0,
            "In-game NoFall (Packet) 13-block drop on Updated-NCP incurs 0 NCP violations",
            f"health={hp_pre}->{hp_post}, ncpVLs={nf_ncp_vls}",
        )

        RESULTS["ncp"] = {
            "inspectedSettings": ncp_inspected,
            "liquidWalk": {"minY": min(ys) if ys else 0, "maxZ": max(zs) if zs else 0, "pos": [lx, ly, lz], "vls": lw_vls, "shot": shot_ncp},
            "noFall": {"hp": [hp_pre, hp_post], "vls": nf_ncp_vls},
        }
    finally:
        disable_all_test_modules(mcp, bridge)
        srv.stop()
        wait_disconnect(bridge)


def main() -> int:
    bridge = MCBridgeClient.auto_detect(ready_timeout=90.0)
    mcp = McpJsonRpcClient.from_beacon()
    init = mcp.initialize()
    tools = mcp.list_tools()
    print(f"[*] MCP initialized at {mcp.url} ({len(tools)} tools)", flush=True)
    required_tools = {
        "getAntiCheatStatus", "toggleModule", "setModuleSetting", "getModuleSettings",
        "listModules", "runCommand", "getGameState", "getBlockAt", "getInventory",
        "selectHotbarSlot", "useItem", "gotoXYZ", "pathStatus", "stopPathing", "takeScreenshot",
    }
    check(
        required_tools.issubset(set(tools)),
        "MCP tools/list exposes all 15 required in-game testing tools",
        f"total_tools={len(tools)}, missing={sorted(required_tools - set(tools))}",
    )

    verify_grim_via_mcp(bridge, mcp)
    verify_ncp_via_mcp(bridge, mcp)

    # Restore cleanly via MCP
    mcp.call("runCommand", {"command": ".mb ac adapt off"})
    mcp.call("runCommand", {"command": ".mb ac profile auto"})
    mcp.call("runCommand", {"command": ".mb ac strictness balanced"})

    out_path = SERVERS_BASE / "mcp_ingame_results.json"
    out_path.write_text(json.dumps(RESULTS, indent=2), encoding="utf-8")

    print("\n" + "=" * 72, flush=True)
    print(f"MCP IN-GAME MODULE VERIFICATION SUMMARY: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
    print(f"Report: {out_path}", flush=True)
    print("=" * 72, flush=True)
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
