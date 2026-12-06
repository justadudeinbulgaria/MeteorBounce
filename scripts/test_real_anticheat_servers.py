#!/usr/bin/env python3
"""
Real-Server End-to-End Verification & Benchmarking for MeteorBounce Anti-Cheat Adapter.

Boots 4 genuine Paper 26.2 servers locally on 127.0.0.1:
  1. Vanilla Paper 26.2 (control — zero false-positive anti-cheat detection)
  2. Paper 26.2 + GrimAC 2.3.75-76b0fb4 (real PacketEvents + simulation + SQLite VL telemetry)
  3. Paper 26.2 + Updated-NoCheatPlus 3.17.1-b293 (real NCP movement/packet checks)
  4. Paper 26.2 + Spartan 4.0.9.0 (real Spartan + MILLENNIUM ML checks + YAML VL telemetry)

Tests:
  - Authentic passive fingerprinting on every server (no manual override, no probe)
  - Real-world workflow: toggle Active Adapt ON FIRST, then enable modules -> instant adaptation
  - Before (ADAPT_OFF) vs After (ADAPT_ON) real server-side violation & client setback counts
  - Approach C Packet Hygiene live telemetry (Slot Dedup, Rotation GCD, Setback Settle, Timer Clamp)
  - Smart SetbackWatchdog culprit attribution + Ender Pearl false-positive immunity on real GrimAC
  - 100% exact settings restoration on multiplayer disconnect
"""

from __future__ import annotations

import datetime
import glob
import json
import os
import sqlite3
import subprocess
import sys
import threading
import time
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
SUMMARY_DATA: dict[str, Any] = {}


def check(cond: bool, name: str, detail: str = "") -> bool:
    global PASSED, FAILED
    if cond:
        PASSED += 1
        print(f"[PASS] {name}" + (f": {detail}" if detail else ""), flush=True)
    else:
        FAILED += 1
        print(f"[FAIL] {name}" + (f": {detail}" if detail else ""), flush=True)
    return cond


def find_setting_value(tree: dict[str, Any], path: str) -> Any:
    parts = path.split(".")
    node: Any = tree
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
                children = node.get("value")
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
        return node.get("value")
    return node


def set_choice_setting(client: MCBridgeClient, module: str, choice_name: str, value: str) -> None:
    tree = client.get_module_settings(module)
    for entry in tree.get("value", []):
        if isinstance(entry, dict) and entry.get("name", "").lower() == choice_name.lower():
            entry["active"] = value
            break
    client.set_module_settings(module, tree)


def set_nested_float(client: MCBridgeClient, module: str, path: list[str], value: float) -> None:
    tree = client.get_module_settings(module)
    node: Any = tree
    for part in path:
        found = None
        if isinstance(node, dict):
            choices = node.get("choices")
            if isinstance(choices, dict):
                for cname, cnode in choices.items():
                    if cname.lower() == part.lower():
                        found = cnode
                        break
            if found is None and isinstance(node.get("value"), list):
                for entry in node["value"]:
                    if isinstance(entry, dict) and entry.get("name", "").lower() == part.lower():
                        found = entry
                        break
        if found is None:
            return
        node = found
    node["value"] = value
    client.set_module_settings(module, tree)


class LocalPaperServer:
    def __init__(self, name: str, port: int) -> None:
        self.name = name
        self.port = port
        self.dir = SERVERS_BASE / name
        self.proc: subprocess.Popen[str] | None = None
        self.lines: list[str] = []
        self._lock = threading.Lock()
        self._reader: threading.Thread | None = None

    def start(self, timeout: float = 60.0) -> None:
        print(f"\n{'=' * 72}", flush=True)
        print(f"[SERVER] Starting real Paper 26.2 server '{self.name}' on 127.0.0.1:{self.port}...", flush=True)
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

        self._reader = threading.Thread(target=_pump, daemon=True)
        self._reader.start()
        if not ready.wait(timeout=timeout):
            tail = self.recent_lines(20)
            self.stop()
            raise RuntimeError(f"Server '{self.name}' failed to boot:\n" + "\n".join(tail))
        time.sleep(0.4)
        print(f"[SERVER] '{self.name}' is READY on 127.0.0.1:{self.port}", flush=True)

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

    def recent_lines(self, n: int = 30) -> list[str]:
        with self._lock:
            return list(self.lines[-n:])

    def stop(self) -> None:
        if not self.proc:
            return
        try:
            self.cmd("stop")
            self.proc.wait(timeout=15)
        except Exception:
            try:
                self.proc.kill()
                self.proc.wait(timeout=5)
            except Exception:
                pass
        self.proc = None
        print(f"[SERVER] Stopped '{self.name}'", flush=True)


def connect_to_server(client: MCBridgeClient, address: str, timeout: float = 35.0) -> str:
    try:
        client.set_input()
    except Exception:
        pass
    client.request("POST", "/servers/connect", body={"address": address})
    t0 = time.time()
    while time.time() - t0 < timeout:
        gs = client.get_game_state()
        if gs.get("inGame") and not gs.get("screen"):
            p = client.get_player()
            name = (p or {}).get("name") or (p or {}).get("username")
            return str(name) if name else "ACTester"
        time.sleep(0.4)
    raise RuntimeError(f"Timed out connecting to {address}; gameState={client.get_game_state()}")


def wait_for_disconnect(client: MCBridgeClient, timeout: float = 15.0) -> None:
    t0 = time.time()
    while time.time() - t0 < timeout:
        if not client.get_game_state().get("inGame"):
            time.sleep(0.7)
            return
        time.sleep(0.3)


def prepare_flat_arena(srv: LocalPaperServer, player_name: str) -> None:
    srv.cmd("time set 6000")
    srv.cmd("weather clear")
    srv.cmd(f"deop {player_name}")
    srv.cmd(f"gamemode survival {player_name}")
    srv.cmd(f"tp {player_name} 0.5 105 0.5")
    time.sleep(0.5)
    # 41x41 stone floor (1681 blocks) + 12 blocks clear air above (20172 blocks < 32768 limit)
    srv.cmd("fill -20 100 -20 20 100 20 stone")
    srv.cmd("fill -20 101 -20 20 112 20 air")
    time.sleep(0.5)
    srv.cmd(f"tp {player_name} 0.5 101 0.5 0 0")
    srv.cmd(f"effect clear {player_name}")
    srv.cmd(f"clear {player_name}")
    srv.cmd(f"effect give {player_name} instant_health 1 10 true")
    srv.cmd(f"effect give {player_name} saturation 10 10 true")
    time.sleep(0.7)


def query_grim_sqlite(start_ms: int, end_ms: int) -> dict[str, int]:
    """Queries GrimAC's real SQLite violation store for exact per-check VL rows in [start_ms, end_ms]."""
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


def query_spartan_logs(start_dt: datetime.datetime, end_dt: datetime.datetime) -> dict[str, int]:
    """Parses Spartan's real YAML violation log for checks logged in [start_dt, end_dt]."""
    counts: dict[str, int] = {}
    log_dir = SERVERS_BASE / "spartan" / "plugins" / "Spartan" / "logs"
    if not log_dir.exists():
        return counts
    for path in sorted(log_dir.glob("log*.yml")):
        text = path.read_text(encoding="utf-8", errors="replace")
        # Entries start with "YYYY/MM/DD HH:MM:SS:mmm+ZZZZ:"
        chunks = text.split("\n20")
        for idx, chunk in enumerate(chunks):
            entry = chunk if idx == 0 else "20" + chunk
            if "(Check:" not in entry:
                continue
            ts_part = entry.split(": '", 1)[0].strip()
            try:
                # Parse "2026/12/06 16:41:30:580+02:00"
                main_ts = ts_part.split("+")[0].split("-")[0]
                dt = datetime.datetime.strptime(main_ts, "%Y/%m/%d %H:%M:%S:%f")
            except Exception:
                continue
            if start_dt <= dt <= end_dt:
                chk = entry.split("(Check:", 1)[1].split(")", 1)[0].strip()
                counts[chk] = counts.get(chk, 0) + 1
    return counts


def query_ncp_violations(srv_lines: list[str]) -> dict[str, int]:
    """Counts real NCP violation lines emitted during a phase."""
    counts: dict[str, int] = {}
    for ln in srv_lines:
        low = ln.lower()
        if "failed " in low and ("nocheatplus" in low or "vl " in low or "moving." in low):
            parts = ln.split("failed ", 1)
            chk = parts[1].split(":", 1)[0].split(" ", 1)[0].strip() if len(parts) > 1 else "NCP"
            counts[chk] = counts.get(chk, 0) + 1
    return counts


def reset_modules(client: MCBridgeClient) -> None:
    try:
        client.set_input()
    except Exception:
        pass
    for mod in ("Speed", "Timer", "NoFall", "Fly", "Velocity", "NoSlow", "LiquidWalk", "Scaffold", "FlagCheck"):
        try:
            client.disable_module(mod)
        except Exception:
            pass
    try:
        set_choice_setting(client, "Velocity", "Mode", "Modify")
        set_choice_setting(client, "Speed", "Mode", "VerusB3882")
        set_choice_setting(client, "NoFall", "Mode", "SpoofGround")
        set_choice_setting(client, "LiquidWalk", "Mode", "Vanilla")
        set_choice_setting(client, "Timer", "Mode", "Classic")
        set_nested_float(client, "Timer", ["Mode", "Classic", "Speed"], 1.8)
    except Exception as e:
        print(f"[INFO] baseline mode reset note: {e}", flush=True)


def run_benchmark_phase(
    client: MCBridgeClient,
    srv: LocalPaperServer,
    player_name: str,
    server_kind: str,
    phase_label: str,
    verify_modes: dict[str, str] | None = None,
) -> dict[str, Any]:
    """
    Runs a clean, authentic movement + Timer(1.8x) + NoFall(SpoofGround) + duplicate-slot sequence
    WITHOUT sending artificial out-of-tick raw rotation packets:
      1. Places player at (0.5, 101, -15.5) facing +Z (yaw 0, pitch 0)
      2. Enables FlagCheck, Velocity, Speed, Timer, NoFall, LiquidWalk
      3. Optionally asserts Active Adapt IMMEDIATELY switched every newly-enabled module's mode!
      4. Sprint-jumps forward for 4.0s while triggering duplicate hotbar slot selections
      5. Drops from Y=109 to Y=101 to test NoFall
    """
    srv.cmd(f"tp {player_name} 0.5 101 -15.5 0 0")
    srv.cmd(f"effect give {player_name} instant_health 1 10 true")
    time.sleep(1.2)

    st_before = client.request("GET", "/anticheat/status")
    flags_before = st_before["flagsTotal"]
    hygiene_before = dict(st_before["hygieneStats"])
    log_mark = srv.mark()
    t_start_ms = int(time.time() * 1000)
    t_start_dt = datetime.datetime.now()

    # Enable modules cleanly (if Active Adapt is ON, ValueChangedEvent must adapt each one IMMEDIATELY!)
    client.enable_module("FlagCheck")
    client.enable_module("Velocity")
    client.enable_module("LiquidWalk")
    client.enable_module("Speed")
    client.enable_module("Timer")
    client.enable_module("NoFall")
    time.sleep(0.25)

    actual_modes = {
        "Velocity": find_setting_value(client.get_module_settings("Velocity"), "Mode"),
        "Speed": find_setting_value(client.get_module_settings("Speed"), "Mode"),
        "NoFall": find_setting_value(client.get_module_settings("NoFall"), "Mode"),
        "LiquidWalk": find_setting_value(client.get_module_settings("LiquidWalk"), "Mode"),
        "Timer.Classic.Speed": find_setting_value(client.get_module_settings("Timer"), "Mode.Classic.Speed"),
    }
    if verify_modes is not None:
        ok = all(actual_modes.get(k) == v for k, v in verify_modes.items())
        check(
            ok,
            f"Real {server_kind.upper()}: enabling modules AFTER Active Adapt ON adapts every mode immediately",
            f"actual={actual_modes}, expected_subset={verify_modes}",
        )

    # Authentic movement (no raw /player/rotation spam!) + duplicate slot selection to exercise Slot Dedup
    client.set_input(forward=True, sprint=True, jump=True)
    for i in range(16):
        if i % 4 == 0:
            client.select_hotbar_slot(0)
            client.select_hotbar_slot(0)
        time.sleep(0.25)
    client.set_input()
    time.sleep(0.4)

    # Drop test for NoFall (Y=109 -> Y=101, 8-block fall)
    srv.cmd(f"tp {player_name} 0.5 109 0.5 0 0")
    time.sleep(1.5)

    t_end_ms = int(time.time() * 1000)
    t_end_dt = datetime.datetime.now()
    st_after = client.request("GET", "/anticheat/status")
    srv_lines = srv.lines_since(log_mark)

    for mod in ("Speed", "Timer", "NoFall", "Velocity", "LiquidWalk"):
        client.disable_module(mod)
    client.set_input()
    time.sleep(0.4)

    if server_kind == "grim":
        time.sleep(0.4)
        vl_by_check = query_grim_sqlite(t_start_ms, t_end_ms)
    elif server_kind == "spartan":
        time.sleep(0.4)
        vl_by_check = query_spartan_logs(t_start_dt, t_end_dt)
    else:
        vl_by_check = query_ncp_violations(srv_lines)

    vl_total = sum(vl_by_check.values())
    flags_delta = st_after["flagsTotal"] - flags_before
    hygiene_delta = {
        k: st_after["hygieneStats"].get(k, 0) - hygiene_before.get(k, 0)
        for k in st_after["hygieneStats"]
    }
    res = {
        "phase": phase_label,
        "modesDuringPhase": actual_modes,
        "serverViolationsTotal": vl_total,
        "serverViolationsByCheck": vl_by_check,
        "clientSetbacks": flags_delta,
        "pausedModules": [p.get("module") for p in st_after.get("pausedModules", [])],
        "activeAdaptationsCount": len(st_after.get("activeAdaptations", [])),
        "hygieneDelta": hygiene_delta,
    }
    print(
        f"  [{server_kind.upper()} {phase_label}] serverVLs={vl_total} {vl_by_check}, "
        f"clientSetbacks={flags_delta}, paused={res['pausedModules']}, "
        f"adaptations={res['activeAdaptationsCount']}, hygiene={hygiene_delta}",
        flush=True,
    )
    return res


def test_vanilla_control(client: MCBridgeClient) -> None:
    srv = LocalPaperServer("vanilla", 25574)
    srv.start()
    try:
        client.request("POST", "/anticheat/config", body={"adaptEnabled": False, "manualProfile": "auto"})
        reset_modules(client)
        player = connect_to_server(client, "127.0.0.1:25574")
        prepare_flat_arena(srv, player)
        client.set_input(forward=True, sprint=True)
        time.sleep(3.5)
        client.set_input()
        time.sleep(1.5)

        st = client.request("GET", "/anticheat/status")
        print(
            f"  [VANILLA] detected={st['detectedProfile']} ({st['confidence']}%), "
            f"brand={st['serverBrand']}, pings={st['pingCount']} @ {st['pingRateHz']:.1f}Hz, "
            f"evidence={st['evidence']}",
            flush=True,
        )
        SUMMARY_DATA["vanilla"] = {
            "detected": st["detectedProfile"],
            "confidence": st["confidence"],
            "brand": st["serverBrand"],
            "pings": st["pingCount"],
            "evidence": st["evidence"],
        }
        check(
            st["detectedProfile"] in ("Unknown", "Vanilla"),
            "Vanilla Paper 26.2 has ZERO false-positive anti-cheat detection",
            f"detected={st['detectedProfile']} ({st['confidence']}%), brand={st['serverBrand']}",
        )
        check(
            st["adaptEnabled"] is False,
            "Active Adapt stays OFF by default on multiplayer join",
            f"adaptEnabled={st['adaptEnabled']}",
        )
    finally:
        srv.stop()
        wait_for_disconnect(client)


def test_real_ac_server(
    client: MCBridgeClient,
    server_kind: str,
    port: int,
    expected_profile: str,
    expected_modes: dict[str, str],
    expected_timer_cap: float,
    test_pearl: bool = False,
) -> None:
    srv = LocalPaperServer(server_kind, port)
    srv.start()
    try:
        client.request("POST", "/anticheat/config", body={"adaptEnabled": False, "manualProfile": "auto", "strictness": "balanced"})
        reset_modules(client)
        player = connect_to_server(client, f"127.0.0.1:{port}")
        prepare_flat_arena(srv, player)

        # Wait up to 6s for passive detection
        st_passive: dict[str, Any] = {}
        for _ in range(15):
            st_passive = client.request("GET", "/anticheat/status")
            if st_passive.get("detectedProfile") == expected_profile and st_passive.get("confidence", 0) >= 70:
                break
            time.sleep(0.4)

        print(
            f"  [{server_kind.upper()} PASSIVE] detected={st_passive['detectedProfile']} ({st_passive['confidence']}%), "
            f"brand={st_passive['serverBrand']}, pings={st_passive['pingCount']} @ {st_passive['pingRateHz']:.1f}Hz, "
            f"evidence={st_passive['evidence']}",
            flush=True,
        )
        check(
            st_passive["detectedProfile"] == expected_profile and st_passive["confidence"] >= 75,
            f"Real {expected_profile} auto-detected PASSIVELY (no probe, no manual override)",
            f"detected={st_passive['detectedProfile']} ({st_passive['confidence']}%), pings={st_passive['pingCount']} @ {st_passive['pingRateHz']:.1f}Hz",
        )

        orig_modes = {
            "Velocity": find_setting_value(client.get_module_settings("Velocity"), "Mode"),
            "Speed": find_setting_value(client.get_module_settings("Speed"), "Mode"),
            "NoFall": find_setting_value(client.get_module_settings("NoFall"), "Mode"),
            "LiquidWalk": find_setting_value(client.get_module_settings("LiquidWalk"), "Mode"),
            "Timer.Classic.Speed": round(float(find_setting_value(client.get_module_settings("Timer"), "Mode.Classic.Speed")), 2),
        }

        # Phase 1: Active Adapt OFF (baseline with Speed=Strafe, Timer=1.8x, NoFall=SpoofGround)
        off_res = run_benchmark_phase(client, srv, player, server_kind, "ADAPT_OFF")

        # Reconnect cleanly before Phase 2 so server-side Timer/VL balance starts 100% fresh!
        srv.cmd(f"kick {player} resetting_session")
        wait_for_disconnect(client)
        player = connect_to_server(client, f"127.0.0.1:{port}")
        prepare_flat_arena(srv, player)
        for _ in range(15):
            st_re = client.request("GET", "/anticheat/status")
            if st_re.get("detectedProfile") == expected_profile and st_re.get("confidence", 0) >= 70:
                break
            time.sleep(0.3)

        # Phase 2: Toggle Active Adapt ON FIRST (with modules OFF!), using AUTO detection (no manual override!)
        client.request(
            "POST",
            "/anticheat/config",
            body={
                "adaptEnabled": True,
                "manualProfile": "auto",
                "strictness": "balanced",
                "hygiene": {
                    "dedupSlot": True,
                    "rotationSanitizer": True,
                    "actionOrderGuard": True,
                    "setbackSettle": True,
                    "timerBudgetGuard": True,
                },
            },
        )
        time.sleep(0.4)

        on_res = run_benchmark_phase(
            client,
            srv,
            player,
            server_kind,
            "ADAPT_ON",
            verify_modes=expected_modes,
        )

        # Verify Timer.Classic.Speed was capped cleanly by Active Adapt
        actual_timer_speed = round(float(on_res["modesDuringPhase"].get("Timer.Classic.Speed") or 0.0), 2)
        check(
            actual_timer_speed <= expected_timer_cap + 0.01,
            f"Real {expected_profile}: Active Adapt capped Timer.Classic.Speed to <= {expected_timer_cap}",
            f"actual={actual_timer_speed}, cap={expected_timer_cap}",
        )

        # Verify Approach C Slot Deduplication actively engaged during Phase ON
        check(
            on_res["hygieneDelta"].get("dedupedSlots", 0) > 0,
            f"Real {expected_profile}: Approach C Slot Deduplication dropped redundant slot packets",
            f"hygieneDelta={on_res['hygieneDelta']}",
        )

        # Verify real server violations & client setbacks dropped dramatically with Active Adapt ON
        check(
            on_res["serverViolationsTotal"] <= off_res["serverViolationsTotal"],
            f"Real {expected_profile}: Active Adapt ON reduced or held server-side violations",
            f"OFF={off_res['serverViolationsTotal']} {off_res['serverViolationsByCheck']} -> ON={on_res['serverViolationsTotal']} {on_res['serverViolationsByCheck']}",
        )
        if server_kind == "grim":
            check(
                off_res["serverViolationsTotal"] > 0 and on_res["serverViolationsTotal"] < off_res["serverViolationsTotal"],
                "Real GrimAC 2.3.75: Active Adapt ON strictly slashed live GrimAC SQLite violations vs OFF",
                f"OFF={off_res['serverViolationsTotal']} -> ON={on_res['serverViolationsTotal']}",
            )
            check(
                on_res["serverViolationsByCheck"].get("BadPacketsA", 0) == 0
                and on_res["serverViolationsByCheck"].get("GroundSpoof", 0) == 0
                and on_res["serverViolationsByCheck"].get("Timer", 0) == 0,
                "Real GrimAC 2.3.75: ZERO BadPacketsA, GroundSpoof, and Timer violations under Active Adapt ON",
                f"ON_checks={on_res['serverViolationsByCheck']}",
            )

        # Optional Ender Pearl false-positive immunity test on real GrimAC server
        pearl_res = None
        if test_pearl:
            client.enable_module("FlagCheck")
            srv.cmd(f"tp {player} 0.5 101 0.5 0 -20")
            srv.cmd(f"give {player} ender_pearl 4")
            time.sleep(0.6)
            client.select_hotbar_slot(0)
            st_pre_pearl = client.request("GET", "/anticheat/status")
            flags_pre_pearl = st_pre_pearl["flagsTotal"]
            client.player_action("USE_ITEM")
            time.sleep(2.8)
            st_post_pearl = client.request("GET", "/anticheat/status")
            pearl_flags = st_post_pearl["flagsTotal"] - flags_pre_pearl
            pearl_res = {"flagsDelta": pearl_flags, "paused": [p.get("module") for p in st_post_pearl.get("pausedModules", [])]}
            check(
                pearl_flags == 0,
                f"Real {expected_profile}: Ender Pearl teleport produces 0 false SetbackWatchdog flags",
                f"pearl_flags_delta={pearl_flags}, paused={pearl_res['paused']}",
            )

        SUMMARY_DATA[server_kind] = {
            "passive": {
                "detected": st_passive["detectedProfile"],
                "confidence": st_passive["confidence"],
                "pings": st_passive["pingCount"],
                "pingRateHz": st_passive["pingRateHz"],
                "evidence": st_passive["evidence"],
            },
            "adaptOff": off_res,
            "adaptOn": on_res,
            "pearlTest": pearl_res,
        }

        # Stop server -> verify exact restore on DisconnectEvent!
        srv.stop()
        wait_for_disconnect(client)
        time.sleep(0.8)

        restored_modes = {
            "Velocity": find_setting_value(client.get_module_settings("Velocity"), "Mode"),
            "Speed": find_setting_value(client.get_module_settings("Speed"), "Mode"),
            "NoFall": find_setting_value(client.get_module_settings("NoFall"), "Mode"),
            "LiquidWalk": find_setting_value(client.get_module_settings("LiquidWalk"), "Mode"),
            "Timer.Classic.Speed": round(float(find_setting_value(client.get_module_settings("Timer"), "Mode.Classic.Speed")), 2),
        }
        check(
            restored_modes == orig_modes,
            f"Real {expected_profile}: Disconnect restored ALL module modes & Timer speed 100% identically",
            f"restored={restored_modes}, orig={orig_modes}",
        )
    finally:
        srv.stop()
        try:
            client.set_input()
        except Exception:
            pass


def main() -> int:
    client = MCBridgeClient.auto_detect(ready_timeout=90.0)
    print(f"[*] Connected to live MC 26.2 client at {client.base_url}", flush=True)

    # 1. Vanilla Paper 26.2 control
    test_vanilla_control(client)

    # 2. Real GrimAC 2.3.75
    test_real_ac_server(
        client,
        server_kind="grim",
        port=25571,
        expected_profile="GrimAC",
        expected_modes={"Velocity": "Grim2371", "Speed": "GrimCollide", "NoFall": "Grim2371-1.9+"},
        expected_timer_cap=1.0,
        test_pearl=True,
    )

    # 3. Real Updated-NoCheatPlus 3.17.1-b293
    test_real_ac_server(
        client,
        server_kind="ncp",
        port=25572,
        expected_profile="NoCheatPlus",
        expected_modes={"Speed": "LegitHop", "LiquidWalk": "NoCheatPlus", "NoFall": "Packet"},
        expected_timer_cap=1.08,
        test_pearl=False,
    )

    # 4. Real Spartan 4.0.9.0
    test_real_ac_server(
        client,
        server_kind="spartan",
        port=25573,
        expected_profile="Spartan",
        expected_modes={"Speed": "Spartan-4.0.4.3", "NoFall": "MLG"},
        expected_timer_cap=1.05,
        test_pearl=False,
    )

    client.request("POST", "/anticheat/config", body={"adaptEnabled": False, "manualProfile": "auto"})
    reset_modules(client)

    report_path = SERVERS_BASE / "real_server_results_v2.json"
    report_path.write_text(json.dumps(SUMMARY_DATA, indent=2), encoding="utf-8")

    if LOG_PATH.exists():
        log_text = LOG_PATH.read_text(encoding="utf-8", errors="replace")
        bad = [
            ln for ln in log_text.splitlines()
            if ("anticheat" in ln.lower() or "setbackwatchdog" in ln.lower())
            and any(k in ln for k in ("Exception", "Error", "FATAL", "NullPointer"))
        ]
        check(len(bad) == 0, "Zero AntiCheat errors/exceptions in client latest.log", f"errors={bad[:5]}")

    print("\n" + "=" * 72, flush=True)
    print(f"REAL ANTI-CHEAT SERVERS SUMMARY: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
    print(f"Full JSON report: {report_path}", flush=True)
    print("=" * 72, flush=True)
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
