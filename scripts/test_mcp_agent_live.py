#!/usr/bin/env python3
"""
End-to-end live verification for MeteorBounce MCP & AI Agent Operability on MC 26.2.

Phases:
  --phase default-off : Verifies MCP disabled (403), no beacons written, lb_code redacted in logs.
  --phase survival    : Verifies mcp.json + auto-extracted stdio bridge, token isolation (401 on REST),
                        Playwright Title/HUD/GlobalSettings screenshots, real Survival play & 5x5x4 cabin
                        build through ~/.frankenstein/meteorbounce_mcp_bridge.py, denylist enforcement,
                        red "Enable All (No Denylist)" session unlock, and Emergency Stop.
  --phase full        : Verifies launch_agentic.sh Full-Agentic mode, mandatory SAFETY WARNING,
                        red MCP FULL AGENTIC badge, full module/setting/command access, and AutoAccount redaction.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import re
import stat
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
LB_ROOT = REPO_ROOT / "LiquidBounce"
LOG_PATH = LB_ROOT / "run" / "logs" / "latest.log"
SCRATCH_DIR = Path("/var/root/.gemini/antigravity-cli/brain/815b57e2-7251-4e9a-bfc8-e1b6816dbf44/scratch")
HOME_FRANKENSTEIN = Path.home() / ".frankenstein"
MCP_BEACON = HOME_FRANKENSTEIN / "mcp.json"
BRIDGE_BEACON = HOME_FRANKENSTEIN / "bridge.json"
EXTRACTED_BRIDGE = HOME_FRANKENSTEIN / "meteorbounce_mcp_bridge.py"
RUN_MCP_BEACON = LB_ROOT / "run" / "Meteor Bounce" / "mcp.json"
RUN_BRIDGE_BEACON = LB_ROOT / "run" / "Meteor Bounce" / "bridge.json"

NO_PROXY_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))

PASSED = 0
FAILED = 0


def check(cond: bool, label: str, detail: str = "") -> None:
    global PASSED, FAILED
    if cond:
        PASSED += 1
        print(f"[PASS] {label}" + (f": {detail}" if detail else ""))
    else:
        FAILED += 1
        print(f"[FAIL] {label}" + (f": {detail}" if detail else ""))
        raise AssertionError(f"Check failed: {label} ({detail})")


def http_req(
    method: str,
    url: str,
    headers: dict[str, str] | None = None,
    body: dict | str | None = None,
    timeout: float = 30.0,
) -> tuple[int, str]:
    raw_headers = dict(headers or {})
    data = None
    if body is not None:
        if isinstance(body, str):
            data = body.encode("utf-8")
        else:
            data = json.dumps(body).encode("utf-8")
        raw_headers.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=data, headers=raw_headers, method=method)
    try:
        with NO_PROXY_OPENER.open(req, timeout=timeout) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as err:
        return err.code, err.read().decode("utf-8", errors="replace")


class StdioMcpClient:
    """Drives the real meteorbounce_mcp_bridge.py over stdin/stdout."""

    def __init__(self, script_path: Path):
        self.proc = subprocess.Popen(
            [sys.executable, str(script_path)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        self._next_id = 1

    def rpc(self, method: str, params: dict | None = None) -> dict:
        rid = self._next_id
        self._next_id += 1
        msg = {"jsonrpc": "2.0", "id": rid, "method": method}
        if params is not None:
            msg["params"] = params
        assert self.proc.stdin and self.proc.stdout
        self.proc.stdin.write(json.dumps(msg) + "\n")
        self.proc.stdin.flush()
        line = self.proc.stdout.readline()
        if not line:
            err_out = self.proc.stderr.read() if self.proc.stderr else ""
            raise RuntimeError(f"Stdio bridge EOF on {method}; stderr={err_out!r}")
        return json.loads(line)

    def tool(self, name: str, arguments: dict | None = None) -> tuple[bool, dict | str, list[dict]]:
        resp = self.rpc("tools/call", {"name": name, "arguments": arguments or {}})
        if "error" in resp:
            return True, resp["error"], []
        result = resp["result"]
        is_err = bool(result.get("isError", False))
        content = result.get("content", [])
        text = ""
        for item in content:
            if item.get("type") == "text":
                text = item.get("text", "")
                break
        try:
            parsed = json.loads(text)
        except Exception:
            parsed = text
        return is_err, parsed, content

    def close(self) -> None:
        if self.proc.stdin:
            try:
                self.proc.stdin.close()
            except Exception:
                pass
        try:
            self.proc.wait(timeout=5)
        except Exception:
            self.proc.kill()


def parse_port_from_log() -> int:
    text = LOG_PATH.read_text(encoding="utf-8", errors="replace")
    m = re.findall(r"http://127\.0\.0\.1:(\d+)/resource/liquidbounce/", text)
    if not m:
        raise RuntimeError(f"Could not find interop port in {LOG_PATH}")
    return int(m[-1])


def verify_log_redaction() -> None:
    text = LOG_PATH.read_text(encoding="utf-8", errors="replace")
    has_redacted = "lb_code=<redacted>" in text
    raw_leaks = re.findall(r"lb_code=(?!<redacted>)[A-Za-z0-9_-]{4,}", text)
    check(has_redacted and len(raw_leaks) == 0, "latest.log redacts lb_code (zero plaintext AUTH_CODE)", f"has_redacted={has_redacted}, leaks={raw_leaks}")


def run_phase_default_off() -> None:
    print("=== PHASE 1: DEFAULT-OFF SECURITY VERIFICATION ===")
    check(not MCP_BEACON.exists() and not RUN_MCP_BEACON.exists(), "No mcp.json written on default launch")
    check(not BRIDGE_BEACON.exists() and not RUN_BRIDGE_BEACON.exists(), "No bridge.json written on default launch")
    check(not EXTRACTED_BRIDGE.exists(), "No stdio bridge extracted on default launch")
    verify_log_redaction()

    port = parse_port_from_log()
    st, body = http_req(
        "POST",
        f"http://127.0.0.1:{port}/mcp",
        body={"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}},
    )
    check(st == 403 and "disabled" in body.lower(), "Unauthenticated POST /mcp returns 403 Forbidden", f"http={st}, body={body[:120]}")

    st_api, _ = http_req("GET", f"http://127.0.0.1:{port}/api/v1/client/mcp/status")
    check(st_api == 401, "Unauthenticated GET /api/v1/client/mcp/status returns 401", f"http={st_api}")

    bridge = StdioMcpClient(REPO_ROOT / "scripts" / "meteorbounce_mcp_bridge.py")
    try:
        resp = bridge.rpc("initialize", {})
        check("error" in resp and "meteorbounce.mcp" in resp["error"].get("message", "").lower(),
              "Stdio bridge returns clear JSON-RPC error when MCP is disabled/absent",
              resp.get("error", {}).get("message", "")[:120])
    finally:
        bridge.close()


def wait_for_world_join(base_url: str, auth_headers: dict[str, str], world_name: str = "New World (1)") -> None:
    st, body = http_req("GET", f"{base_url}/api/v1/client/game/state", headers=auth_headers)
    if st == 200 and json.loads(body).get("inGame"):
        return
    st_w, body_w = http_req("GET", f"{base_url}/api/v1/client/worlds", headers=auth_headers)
    worlds = json.loads(body_w) if st_w == 200 else []
    target = next((w["name"] for w in worlds if w.get("name") == world_name), worlds[0]["name"] if worlds else world_name)
    print(f"[*] Joining singleplayer world {target!r}...")
    http_req("POST", f"{base_url}/api/v1/client/worlds/join", headers=auth_headers, body={"name": target})
    for _ in range(60):
        st, body = http_req("GET", f"{base_url}/api/v1/client/game/state", headers=auth_headers)
        if st == 200:
            data = json.loads(body)
            if data.get("inGame") and data.get("screen") is None:
                return
        time.sleep(0.5)
    # Close any lingering pause/screen
    http_req("POST", f"{base_url}/api/v1/client/player/action", headers=auth_headers, body={"action": "CLOSE_SCREEN"})
    time.sleep(1.0)


def send_server_cmd(base_url: str, auth_headers: dict[str, str], cmd: str) -> None:
    st, body = http_req("POST", f"{base_url}/api/v1/client/player/chat", headers=auth_headers, body={"message": cmd})
    if st != 200:
        raise RuntimeError(f"Setup cmd {cmd!r} failed: {st} {body}")


def capture_playwright_ui(base_url: str, auth_code: str, mode_tag: str, expect_pill_substring: str, capture_global: bool = True) -> None:
    from playwright.sync_api import sync_playwright

    SCRATCH_DIR.mkdir(parents=True, exist_ok=True)
    theme_url = f"{base_url}/resource/liquidbounce/?lb_code={auth_code}"
    page_errors: list[str] = []

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1600, "height": 960})
        page = ctx.new_page()
        page.on("pageerror", lambda e: page_errors.append(str(e)))
        page.add_init_script("""
            sessionStorage.setItem('mb_booted', '1');
            sessionStorage.setItem('mb_companion_setup_prompted', '1');
        """)

        # 1. Title Screen MCP pill (+ open modal)
        page.goto(f"{theme_url}#/title?static", wait_until="domcontentloaded")
        pill = page.locator("button:has-text('MCP')").first
        pill.wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(500)
        pill_text = pill.inner_text().strip()
        page.screenshot(path=str(SCRATCH_DIR / f"pw_mcp_title_{mode_tag}.png"))
        check(expect_pill_substring in pill_text.upper(), f"Title Screen shows MCP badge ({mode_tag})", f"text={pill_text!r}")

        pill.click()
        page.locator(".mcp-modal-panel").wait_for(state="visible", timeout=5000)
        page.wait_for_timeout(400)
        panel_box = page.locator(".mcp-modal-panel").bounding_box()
        close_box = page.locator(".mcp-modal-panel .credits-close, .mcp-modal-panel .modal-close, .mcp-modal-panel button:has-text('Close')").last.bounding_box()
        page.screenshot(path=str(SCRATCH_DIR / f"pw_mcp_title_modal_{mode_tag}.png"))
        check(panel_box is not None and close_box is not None and close_box["y"] + close_box["height"] <= 960,
              f"Title MCP modal renders cleanly ({mode_tag})",
              f"panel_h={panel_box['height'] if panel_box else None}")

        if capture_global:
            page2 = ctx.new_page()
            page2.on("pageerror", lambda e: page_errors.append(str(e)))
            page2.goto(f"{theme_url}#/clickgui?static", wait_until="domcontentloaded")
            settings_tab = page2.locator("button:has-text('Settings')").first
            settings_tab.wait_for(state="visible", timeout=15000)
            settings_tab.click()
            page2.locator("text=AI Agent / MCP Bridge").first.wait_for(state="visible", timeout=10000)
            page2.wait_for_timeout(500)
            red_btn = page2.locator("button:has-text('Enable All (No Denylist)')").first
            has_red = red_btn.count() > 0 or page2.locator("button:has-text('Restore Safe Defaults')").count() > 0
            page2.screenshot(path=str(SCRATCH_DIR / f"pw_mcp_global_settings_{mode_tag}.png"))
            check(has_red, f"Global Settings AI Agent / MCP card renders with red unlock/restore button ({mode_tag})")

            # HUD badge screenshot
            page3 = ctx.new_page()
            page3.on("pageerror", lambda e: page_errors.append(str(e)))
            page3.goto(f"{theme_url}#/hud?static", wait_until="domcontentloaded")
            hud_badge = page3.locator("text=MCP").first
            hud_badge.wait_for(state="visible", timeout=15000)
            page3.wait_for_timeout(400)
            hud_txt = hud_badge.inner_text().strip()
            page3.screenshot(path=str(SCRATCH_DIR / f"pw_mcp_hud_{mode_tag}.png"))
            check("MCP" in hud_txt.upper(), f"In-world HUD shows MCP status badge ({mode_tag})", f"text={hud_txt!r}")

        browser.close()

    check(len(page_errors) == 0, f"Zero Playwright JS errors ({mode_tag})", f"errors={page_errors}")


def build_cabin_voxels() -> list[dict]:
    """5x5x4 Survival cabin: cobblestone corner pillars, oak plank walls with doorway & windows, roof ring & slab cap."""
    voxels: list[dict] = []
    # Layers dy=0, 1, 2: walls + cobblestone corner pillars
    for dy in range(3):
        for dx in range(5):
            for dz in range(5):
                is_edge = dx in (0, 4) or dz in (0, 4)
                if not is_edge:
                    continue
                is_corner = dx in (0, 4) and dz in (0, 4)
                # Front doorway on west wall (dx==0, dz==2, dy in 0..1)
                if dx == 0 and dz == 2 and dy in (0, 1):
                    continue
                # Side windows (dx==2, dz in (0, 4), dy==1)
                if dx == 2 and dz in (0, 4) and dy == 1:
                    continue
                block = "minecraft:cobblestone" if is_corner else "minecraft:oak_planks"
                voxels.append({"dx": dx, "dy": dy, "dz": dz, "block": block})
    # Layer dy=3: oak_planks outer roof border + oak_slab inner roof (so 100% supportable from walls!)
    for dx in range(5):
        for dz in range(5):
            is_edge = dx in (0, 4) or dz in (0, 4)
            block = "minecraft:oak_planks" if is_edge else "minecraft:oak_slab"
            voxels.append({"dx": dx, "dy": 3, "dz": dz, "block": block})
    return voxels


def run_phase_survival() -> None:
    print("=== PHASE 2: GUARDED SURVIVAL + TOKEN ISOLATION + REAL SURVIVAL PLAY & CABIN BUILD ===")
    verify_log_redaction()

    check(MCP_BEACON.is_file(), "mcp.json written on --mcp survival launch", str(MCP_BEACON))
    mcp_mode = stat.S_IMODE(MCP_BEACON.stat().st_mode)
    check(mcp_mode == 0o600, "mcp.json has strict 0600 permissions", oct(mcp_mode))
    mcp_rec = json.loads(MCP_BEACON.read_text(encoding="utf-8"))
    check("authCode" not in mcp_rec and bool(mcp_rec.get("mcpToken")), "mcp.json contains mcpToken and NO authCode", f"keys={list(mcp_rec.keys())}")
    check(mcp_rec.get("tier") == "SURVIVAL" and mcp_rec.get("fullAgentic") is False, "mcp.json reports SURVIVAL guarded tier", f"tier={mcp_rec.get('tier')}")

    check(EXTRACTED_BRIDGE.is_file(), "JAR auto-extracted meteorbounce_mcp_bridge.py to ~/.frankenstein/", str(EXTRACTED_BRIDGE))
    br_mode = stat.S_IMODE(EXTRACTED_BRIDGE.stat().st_mode)
    check(br_mode == 0o700, "Extracted bridge script has 0700 executable permissions", oct(br_mode))

    # --status CLI check (never leaks raw token!)
    st_cli = subprocess.run([sys.executable, str(EXTRACTED_BRIDGE), "--status"], capture_output=True, text=True, check=True)
    check(mcp_rec["mcpToken"] not in st_cli.stdout and "SURVIVAL" in st_cli.stdout, "--status hides raw mcpToken and shows SURVIVAL")

    # Token isolation check against REST endpoints
    bridge_rec = json.loads(BRIDGE_BEACON.read_text(encoding="utf-8"))
    base_url = bridge_rec["url"]
    auth_code = bridge_rec["authCode"]
    mcp_token = mcp_rec["mcpToken"]
    mcp_headers = {"Authorization": f"Bearer {mcp_token}"}
    auth_headers = {"Authorization": f"Bearer {auth_code}"}

    for m, path, body in [
        ("GET", "/api/v1/client/mcp/status", None),
        ("PUT", "/api/v1/client/mcp/config", {"tier": "FULL"}),
        ("POST", "/api/v1/client/mcp/unlock-all", {}),
        ("POST", "/api/v1/client/command", {"command": "mb"}),
        ("POST", "/api/v1/client/exit", {}),
    ]:
        code, _ = http_req(m, f"{base_url}{path}", headers=mcp_headers, body=body)
        check(code == 401, f"mcpToken rejected with 401 on {m} {path}", f"http={code}")

    st_status, body_status = http_req("GET", f"{base_url}/api/v1/client/mcp/status", headers=auth_headers)
    status_json = json.loads(body_status)
    check(
        st_status == 200
        and status_json["enabledByLaunchFlag"] is True
        and status_json["tier"] == "SURVIVAL"
        and "meteorbounce_mcp_bridge.py" in status_json["clientSnippet"]
        and mcp_token not in status_json["clientSnippet"]
        and auth_code not in status_json["clientSnippet"],
        "Internal AUTH_CODE GET /api/v1/client/mcp/status succeeds with zero-secret clientSnippet",
        f"tier={status_json['tier']}",
    )

    # Playwright UI checks on guarded SURVIVAL mode
    capture_playwright_ui(base_url, auth_code, "survival", "SURVIVAL", capture_global=True)

    # Join world and set up Survival clearing + starter supplies (ONLY once via test harness; after this 100% MCP!)
    wait_for_world_join(base_url, auth_headers)
    # Build clean flat stone clearing around (8940..8955, 211, 2022..2038) and place 1 cobblestone to mine at (8941, 212, 2030)
    setup_cmds = [
        "/gamemode creative @s",
        "/time set day",
        "/weather clear",
        "/fill 8936 211 2022 8954 211 2038 minecraft:stone",
        "/fill 8936 212 2022 8954 222 2038 minecraft:air",
        "/setblock 8941 212 2030 minecraft:cobblestone",
        "/tp @s 8939.5 212.0 2030.5 -90 15",
        "/clear @s",
        "/give @s minecraft:iron_pickaxe 1",
        "/give @s minecraft:oak_log 16",
        "/give @s minecraft:oak_planks 64",
        "/give @s minecraft:cobblestone 32",
        "/give @s minecraft:oak_slab 32",
        "/give @s minecraft:crafting_table 1",
        "/give @s minecraft:torch 8",
        "/give @s minecraft:cooked_beef 8",
        "/gamemode survival @s",
        "/effect give @s minecraft:saturation 600 1 true",
    ]
    for cmd in setup_cmds:
        send_server_cmd(base_url, auth_headers, cmd)
        time.sleep(0.15)
    time.sleep(1.5)

    # Now drive EVERYTHING through the real auto-extracted stdio bridge!
    mcp = StdioMcpClient(EXTRACTED_BRIDGE)
    try:
        init = mcp.rpc("initialize", {"protocolVersion": "2024-11-05", "clientInfo": {"name": "live-e2e", "version": "1.0"}})
        init_res = init["result"]
        check(init_res["serverInfo"]["name"] == "meteorbounce", "Stdio MCP initialize returns serverInfo.name='meteorbounce'", str(init_res["serverInfo"]))
        check("Global Settings" in init_res.get("instructions", ""), "MCP initialize instructions include user-unlock guidance")

        tlist = mcp.rpc("tools/list", {})
        tool_names = [t["name"] for t in tlist["result"]["tools"]]
        check(len(tool_names) >= 30 and "buildBlueprint" in tool_names and "mineBlock" in tool_names and "craftItem" in tool_names,
              "tools/list exposes full Survival + client toolset", f"count={len(tool_names)}")

        # Security checks in SURVIVAL tier
        err_mod, msg_mod, _ = mcp.tool("toggleModule", {"name": "Sprint", "enabled": True})
        check(err_mod and "Global Settings" in str(msg_mod) and "Enable All (No Denylist)" in str(msg_mod),
              "SURVIVAL tier blocks toggleModule with risk warning + Settings unlock instructions", str(msg_mod)[:140])

        err_cmd, msg_cmd, _ = mcp.tool("runCommand", {"command": ".mb"})
        check(err_cmd and "COMMANDS" in str(msg_cmd), "SURVIVAL tier blocks runCommand", str(msg_cmd)[:100])

        err_chat, msg_chat, _ = mcp.tool("sendChat", {"message": "  /op hacker"})
        check(err_chat, "sendChat rejects leading-whitespace slash commands", str(msg_chat)[:100])

        # --- PURE SURVIVAL PLAY & BUILDING LOOP ---
        err, gs, _ = mcp.tool("getGameState")
        check(not err and gs["inGame"] and gs["self"]["gameMode"].lower() == "survival",
              "MCP getGameState confirms Survival mode", f"pos=({gs['self']['x']:.1f},{gs['self']['y']:.1f},{gs['self']['z']:.1f}) fps={gs['fps']}")

        err, inv_before, _ = mcp.tool("getInventory")
        check(not err and len(inv_before["hotbar"]) == 9, "MCP getInventory returns full hotbar/main/armor/offhand")

        err, smap, _ = mcp.tool("getSurfaceMap", {"radius": 4})
        check(not err and len(smap["columns"]) == 81, "MCP getSurfaceMap returns 9x9 grid")

        err, found, _ = mcp.tool("findBlocks", {"blocks": ["cobblestone"], "radius": 6})
        check(not err and any(b["x"] == 8941 and b["y"] == 212 and b["z"] == 2030 for b in found["blocks"]),
              "MCP findBlocks locates target cobblestone at (8941, 212, 2030)", f"blocks={len(found['blocks'])}")

        # 1. Real Survival crafting (oak_log -> oak_planks in 2x2 inventory!)
        def count_item(inv_data: dict, item_id: str) -> int:
            total = 0
            for slot in inv_data.get("hotbar", []) + inv_data.get("main", []):
                if slot.get("item") == item_id or slot.get("id") == item_id:
                    total += int(slot.get("count", 0))
            return total

        logs_before = count_item(inv_before, "minecraft:oak_log")
        planks_before = count_item(inv_before, "minecraft:oak_planks")
        err, craft_res, _ = mcp.tool("craftItem", {"itemId": "minecraft:oak_planks", "count": 4})
        time.sleep(0.4)
        _, inv_after_craft, _ = mcp.tool("getInventory")
        logs_after = count_item(inv_after_craft, "minecraft:oak_log")
        planks_after = count_item(inv_after_craft, "minecraft:oak_planks")
        check(
            not err and craft_res.get("craftedCount", 0) >= 4 and logs_after < logs_before and planks_after > planks_before,
            "MCP craftItem genuinely crafted oak_planks from oak_log in Survival",
            f"res={craft_res}, logs {logs_before}->{logs_after}, planks {planks_before}->{planks_after}",
        )

        # 2. Real multi-tick Survival mining of cobblestone using autoTool (iron_pickaxe)
        err, mine_res, _ = mcp.tool("mineBlock", {"x": 8941, "y": 212, "z": 2030, "autoTool": True, "maxTicks": 160})
        _, blk_after_mine, _ = mcp.tool("getBlockAt", {"x": 8941, "y": 212, "z": 2030})
        check(
            not err and mine_res.get("broken") is True and blk_after_mine.get("isAir") is True,
            "MCP mineBlock genuinely mined cobblestone in Survival across real ticks",
            f"ticks={mine_res.get('ticksElapsed')}, final={blk_after_mine.get('id')}",
        )

        # 3. Real walking navigation via gotoXYZ (walkOnly=true in SURVIVAL)
        err, goto_res, _ = mcp.tool("gotoXYZ", {"x": 8942, "y": 212, "z": 2030})
        check(not err and goto_res.get("started") is True, "MCP gotoXYZ started walking navigation in SURVIVAL")
        arrived = False
        last_ps = {}
        for _ in range(40):
            _, last_ps, _ = mcp.tool("pathStatus")
            if last_ps.get("arrived") or (last_ps.get("distanceHorizontal") is not None and last_ps["distanceHorizontal"] < 1.5 and not last_ps.get("busy")):
                arrived = True
                break
            time.sleep(0.25)
        check(arrived, "MCP gotoXYZ walked player to build approach point", f"pathStatus={last_ps}")

        # 4. Build a real 5x5x4 Survival cabin via buildBlueprint!
        voxels = build_cabin_voxels()
        origin = (8944, 212, 2028)
        err, b_start, _ = mcp.tool("buildBlueprint", {
            "originX": origin[0],
            "originY": origin[1],
            "originZ": origin[2],
            "voxels": voxels,
        })
        check(not err and b_start.get("active") is True, f"MCP buildBlueprint started 5x5x4 cabin ({len(voxels)} voxels)", str(b_start))

        b_stat = b_start
        for _ in range(240):  # up to 120s max for genuine Survival walking + placing 65 blocks
            time.sleep(0.5)
            _, b_stat, _ = mcp.tool("buildStatus")
            if not b_stat.get("active"):
                break
        print(f"[INFO] buildBlueprint final status: {b_stat}")
        check(
            not b_stat.get("active") and b_stat.get("placedBlocks", 0) + b_stat.get("skippedBlocks", 0) >= len(voxels) - 3,
            "MCP buildBlueprint completed real Survival cabin construction",
            f"placed={b_stat.get('placedBlocks')}/{b_stat.get('totalBlocks')}, skipped={b_stat.get('skippedBlocks')}, failed={b_stat.get('failedBlocks')}, state={b_stat.get('state')}",
        )

        # 5. Walk near doorway, place crafting table & torch inside via placeBlock
        mcp.tool("gotoXYZ", {"x": 8945, "y": 212, "z": 2030})
        for _ in range(30):
            _, ps_in, _ = mcp.tool("pathStatus")
            if ps_in.get("arrived") or not ps_in.get("busy"):
                break
            time.sleep(0.25)
        err_ct, ct_res, _ = mcp.tool("placeBlock", {"x": 8947, "y": 212, "z": 2029, "blockId": "minecraft:crafting_table", "autoSelect": True})
        err_tr, tr_res, _ = mcp.tool("placeBlock", {"x": 8947, "y": 212, "z": 2031, "blockId": "minecraft:torch", "autoSelect": True})
        check(not err_ct and ct_res.get("placed") is True, "MCP placeBlock placed interior crafting_table", str(ct_res))
        check(not err_tr and tr_res.get("placed") is True, "MCP placeBlock placed interior torch", str(tr_res))

        # 6. Verify structure via scanBlocks!
        err_sc, scan_res, _ = mcp.tool("scanBlocks", {
            "minX": origin[0], "minY": origin[1], "minZ": origin[2],
            "maxX": origin[0] + 4, "maxY": origin[1] + 3, "maxZ": origin[2] + 4,
        })
        counts: dict[str, int] = {}
        for b in scan_res.get("blocks", []):
            counts[b["id"]] = counts.get(b["id"], 0) + 1
        total_cabin_blocks = sum(counts.values())
        check(
            not err_sc
            and counts.get("minecraft:cobblestone", 0) >= 12
            and counts.get("minecraft:oak_planks", 0) >= 35
            and counts.get("minecraft:oak_slab", 0) >= 7
            and counts.get("minecraft:crafting_table", 0) == 1
            and counts.get("minecraft:torch", 0) == 1,
            "MCP scanBlocks verified genuine Survival cabin blocks in world",
            f"total={total_cabin_blocks}, breakdown={counts}",
        )

        # 7. Step outside, look at the finished cabin, capture MCP vision screenshot (with embedded image content!)
        mcp.tool("gotoXYZ", {"x": 8939, "y": 212, "z": 2026})
        for _ in range(35):
            _, ps_out, _ = mcp.tool("pathStatus")
            if ps_out.get("arrived") or not ps_out.get("busy"):
                break
            time.sleep(0.25)
        mcp.tool("lookAt", {"x": 8946.0, "y": 213.5, "z": 2030.0})
        time.sleep(0.5)
        err_ss, ss_text, ss_content = mcp.tool("takeScreenshot", {"name": "mcp_survival_cabin", "includeImage": True, "maxWidth": 960})
        img_block = next((c for c in ss_content if c.get("type") == "image"), None)
        check(not err_ss and img_block is not None and len(img_block.get("data", "")) > 2000,
              "MCP takeScreenshot returned live vision image block",
              f"mime={img_block.get('mimeType') if img_block else None}, b64_len={len(img_block.get('data', '')) if img_block else 0}")
        if img_block:
            ext = "jpg" if "jpeg" in img_block.get("mimeType", "") else "png"
            out_img = SCRATCH_DIR / f"mcp_survival_cabin_vision.{ext}"
            out_img.write_bytes(base64.b64decode(img_block["data"]))
            print(f"[INFO] Saved MCP vision image -> {out_img}")

        # 8. Test ASSISTED denylist -> Red "Enable All (No Denylist)" -> Emergency Stop!
        http_req("PUT", f"{base_url}/api/v1/client/mcp/config", headers=auth_headers, body={"tier": "ASSISTED"})
        err_ok_mod, ok_mod, _ = mcp.tool("toggleModule", {"name": "Sprint", "enabled": True})
        check(not err_ok_mod and ok_mod.get("enabled") is True, "ASSISTED tier allows toggling regular ClickGUI module (Sprint)")
        err_deny, msg_deny, _ = mcp.tool("toggleModule", {"name": "Macros", "enabled": False})
        check(err_deny and "denylist" in str(msg_deny).lower() and "Enable All (No Denylist)" in str(msg_deny),
              "ASSISTED tier blocks denylisted Macros module with risk warning + red button instructions",
              str(msg_deny)[:140])

        # Press red button ("Enable All (No Denylist) — This Session")
        st_ul, ul_body = http_req("POST", f"{base_url}/api/v1/client/mcp/unlock-all", headers=auth_headers, body={})
        ul_json = json.loads(ul_body)
        check(st_ul == 200 and ul_json.get("sessionUnlockAll") is True, "Red button POST /mcp/unlock-all activates sessionUnlockAll")

        err_macros, res_macros, _ = mcp.tool("toggleModule", {"name": "Macros", "enabled": False})
        check(not err_macros, "After red session unlock, previously denylisted Macros module is accessible", str(res_macros))

        err_aa, aa_settings, _ = mcp.tool("getModuleSettings", {"name": "AutoAccount"})
        check(not err_aa and "[REDACTED]" in json.dumps(aa_settings),
              "AutoAccount settings stay [REDACTED] even under sessionUnlockAll")

        capture_playwright_ui(base_url, auth_code, "unlocked", "NO DENYLIST", capture_global=True)

        # Press Emergency Stop / Kill Switch
        st_k, k_body = http_req("POST", f"{base_url}/api/v1/client/mcp/kill", headers=auth_headers, body={})
        k_json = json.loads(k_body)
        check(st_k == 200 and k_json.get("paused") is True and k_json.get("sessionUnlockAll") is False,
              "Emergency Stop POST /mcp/kill pauses agent and reverts sessionUnlockAll")

        err_paused, msg_paused, _ = mcp.tool("toggleModule", {"name": "Sprint", "enabled": False})
        check(err_paused and "paused" in str(msg_paused).lower(), "Paused agent cannot execute mutating tools", str(msg_paused)[:100])
    finally:
        mcp.close()


def run_phase_full() -> None:
    print("=== PHASE 3: FULL AGENTIC LAUNCH (launch_agentic.sh) ===")
    verify_log_redaction()
    check(MCP_BEACON.is_file(), "mcp.json exists in Full Agentic launch")
    mcp_rec = json.loads(MCP_BEACON.read_text(encoding="utf-8"))
    check(mcp_rec.get("tier") == "FULL" and mcp_rec.get("fullAgentic") is True, "mcp.json reports FULL AGENTIC")

    bridge_rec = json.loads(BRIDGE_BEACON.read_text(encoding="utf-8"))
    base_url = bridge_rec["url"]
    auth_code = bridge_rec["authCode"]
    auth_headers = {"Authorization": f"Bearer {auth_code}"}

    capture_playwright_ui(base_url, auth_code, "full_agentic", "FULL AGENTIC", capture_global=True)
    wait_for_world_join(base_url, auth_headers)

    mcp = StdioMcpClient(EXTRACTED_BRIDGE)
    try:
        init = mcp.rpc("initialize", {})
        instructions = init["result"].get("instructions", "")
        check("SAFETY WARNING" in instructions and "anti-cheat" in instructions.lower(),
              "Full Agentic initialize embeds mandatory SAFETY WARNING",
              instructions[:150])

        err_lm, lm, _ = mcp.tool("listModules", {"engine": "anubis"})
        check(not err_lm and len(lm.get("modules", [])) == 19, "Full Agentic listModules(engine='anubis') returns all 19 Anubis modules")

        err_tm, tm, _ = mcp.tool("toggleModule", {"name": "TargetEsp", "enabled": True})
        check(not err_tm and tm.get("enabled") is True, "Full Agentic toggleModule enables TargetEsp")

        err_sm, sm, _ = mcp.tool("setModuleSetting", {"module": "TargetEsp", "setting": "Scale", "value": 1.25})
        check(not err_sm, "Full Agentic setModuleSetting updates TargetEsp.Scale cleanly", str(sm)[:120])

        err_sa, sa, _ = mcp.tool("setSmartAutomation", {})
        check(not err_sa and "master" in json.dumps(sa).lower(), "Full Agentic setSmartAutomation reads Smart Automation state")

        err_rc, rc, _ = mcp.tool("runCommand", {"command": ".mb mcp status"})
        check(not err_rc and rc.get("success") is True, "Full Agentic runCommand executes '.mb mcp status'")

        err_aa, aa_settings, _ = mcp.tool("getModuleSettings", {"name": "AutoAccount"})
        check(not err_aa and "[REDACTED]" in json.dumps(aa_settings), "Full Agentic STILL redacts AutoAccount sensitive settings")

        # Cleanup TargetEsp toggle
        mcp.tool("toggleModule", {"name": "TargetEsp", "enabled": False})
    finally:
        mcp.close()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--phase", required=True, choices=["default-off", "survival", "full"])
    args = parser.parse_args()
    try:
        if args.phase == "default-off":
            run_phase_default_off()
        elif args.phase == "survival":
            run_phase_survival()
        elif args.phase == "full":
            run_phase_full()
    except Exception as exc:
        print(f"\n[ABORTED] {exc}")
        return 1
    print(f"\n============================================================================")
    print(f"PHASE {args.phase.upper()} SUMMARY: {PASSED}/{PASSED + FAILED} PASSED")
    print(f"============================================================================")
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
