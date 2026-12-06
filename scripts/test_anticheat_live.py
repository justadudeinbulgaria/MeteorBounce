#!/usr/bin/env python3
"""
End-to-end live verification for MeteorBounce Anti-Cheat Identification, Active Adaptation,
Approach C Packet Hygiene, Smart Setback Watchdog, ClickGUI Chip/Panel, .mb ac, and MCP on MC 26.2.
"""

from __future__ import annotations

import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

from playwright.sync_api import sync_playwright

REPO_ROOT = Path(__file__).resolve().parent.parent
SCRATCH_DIR = Path(
    os.environ.get("MB_AC_SCRATCH_DIR", str(REPO_ROOT / "scripts" / "artifacts" / "ac-verify"))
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


def http_req(
    method: str,
    url: str,
    headers: dict[str, str] | None = None,
    body: dict[str, Any] | None = None,
) -> tuple[int, str]:
    data = json.dumps(body).encode("utf-8") if body is not None else None
    hdrs = dict(headers or {})
    if data is not None:
        hdrs.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", errors="replace")


def find_setting_value(tree: dict[str, Any], path: str) -> Any:
    """Walk nested LiquidBounce ValueGroup JSON tree by dot path (e.g. 'Mode' or 'Tower')."""
    parts = path.split(".")
    node: Any = tree
    for part in parts:
        found = None
        children = node.get("value") if isinstance(node, dict) else None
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


def ensure_in_world(client: MCBridgeClient) -> None:
    gs = client.get_game_state()
    if gs.get("inGame"):
        if gs.get("screen"):
            client.close_screen()
            time.sleep(0.5)
        return
    worlds = client.request("GET", "/worlds") or []
    target = next((w["name"] for w in worlds if w.get("name") == "New World (1)"), worlds[0]["name"])
    print(f"[*] Joining singleplayer world {target!r}...", flush=True)
    client.request("POST", "/worlds/join", body={"name": target})
    for _ in range(90):
        st = client.get_game_state()
        if st.get("inGame") and not st.get("screen"):
            time.sleep(2.5)
            return
        time.sleep(0.5)
    client.close_screen()
    time.sleep(1.0)


def verify_playwright_ui(base_url: str, auth_code: str) -> None:
    SCRATCH_DIR.mkdir(parents=True, exist_ok=True)
    theme_url = f"{base_url}/resource/liquidbounce/?lb_code={auth_code}#/clickgui?static"
    page_errors: list[str] = []

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)

        # 1. Check 1920x1080 ClickGUI toolbar chip placement & panel interactions
        ctx = browser.new_context(viewport={"width": 1920, "height": 1080}, device_scale_factor=1)
        page = ctx.new_page()
        page.on("pageerror", lambda e: page_errors.append(str(e)))
        page.add_init_script("""
            sessionStorage.setItem('mb_booted', '1');
            sessionStorage.setItem('mb_companion_setup_prompted', '1');
        """)
        page.goto(theme_url, wait_until="domcontentloaded")
        ac_chip = page.locator("button[data-anticheat-chip], .ac-chip, button:has-text('AC')").first
        ac_chip.wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(700)

        baritone_chip = page.locator("button[title*='Baritone']").first
        b_box = baritone_chip.bounding_box() if baritone_chip.count() > 0 else None
        ac_box = ac_chip.bounding_box()
        check(
            ac_box is not None and ac_box["width"] >= 75 and ac_box["height"] >= 28,
            "AntiCheatChip renders uncrushed at 1920x1080",
            f"ac_box={ac_box}, baritone_box={b_box}",
        )
        if b_box is not None and ac_box is not None:
            check(
                ac_box["x"] >= b_box["x"] + b_box["width"] - 2 and abs(ac_box["y"] - b_box["y"]) < 10,
                "AntiCheatChip sits immediately beside BaritoneChip on toolbar",
                f"baritone_right={b_box['x'] + b_box['width']:.1f}, ac_x={ac_box['x']:.1f}",
            )
        page.screenshot(path=str(SCRATCH_DIR / "pw_clickgui_ac_chip_1920.png"))

        # Open AntiCheatPanel via left-click
        ac_chip.click()
        modal = page.locator(".ac-modal").first
        modal.wait_for(state="visible", timeout=8000)
        page.wait_for_timeout(400)
        m_box = modal.bounding_box()
        modal_text = modal.inner_text()
        check(
            m_box is not None and m_box["y"] >= 0 and m_box["y"] + m_box["height"] <= 1080,
            "AntiCheatPanel fits cleanly inside 1920x1080 viewport",
            f"modal_box={m_box}",
        )
        check(
            "cannot guarantee" in modal_text.lower() or "guarantee" in modal_text.lower(),
            "AntiCheatPanel displays honesty disclaimer",
        )
        for label in ("Slot Deduplication", "Rotation GCD", "Action & Sprint Order", "Post-Setback Settle", "Timer Budget"):
            check(label.lower() in modal_text.lower(), f"AntiCheatPanel shows Approach C rule: {label}")
        page.screenshot(path=str(SCRATCH_DIR / "pw_ac_panel_off.png"))

        # Toggle Active Adapt ON and pick GrimAC via UI controls
        adapt_btn = modal.locator("button:has-text('Active Adapt'), .adapt-toggle, input[type='checkbox']").first
        adapt_btn.click()
        page.wait_for_timeout(450)
        grim_btn = modal.locator("button:has-text('GrimAC')").first
        grim_btn.click()
        page.wait_for_timeout(500)
        page.screenshot(path=str(SCRATCH_DIR / "pw_ac_panel_grim_on.png"))

        # Close via Escape key
        page.keyboard.press("Escape")
        page.wait_for_timeout(350)
        check(modal.count() == 0 or not modal.is_visible(), "Escape key closes AntiCheatPanel cleanly")

        # Right-click chip toggles Active Adapt OFF
        ac_chip.click(button="right")
        page.wait_for_timeout(450)

        # 2. Check 1600x960 layout (no chip crush or overflow!)
        ctx2 = browser.new_context(viewport={"width": 1600, "height": 960}, device_scale_factor=1)
        page2 = ctx2.new_page()
        page2.on("pageerror", lambda e: page_errors.append(str(e)))
        page2.add_init_script("""
            sessionStorage.setItem('mb_booted', '1');
            sessionStorage.setItem('mb_companion_setup_prompted', '1');
        """)
        page2.goto(theme_url, wait_until="domcontentloaded")
        ac_chip2 = page2.locator("button[data-anticheat-chip], .ac-chip, button:has-text('AC')").first
        ac_chip2.wait_for(state="visible", timeout=15000)
        page2.wait_for_timeout(600)
        ac_box2 = ac_chip2.bounding_box()
        check(
            ac_box2 is not None and ac_box2["width"] >= 75 and ac_box2["x"] + ac_box2["width"] <= 1600,
            "AntiCheatChip renders uncrushed and inside bounds at 1600x960",
            f"ac_box_1600={ac_box2}",
        )
        page2.screenshot(path=str(SCRATCH_DIR / "pw_clickgui_ac_chip_1600.png"))

        browser.close()

    check(len(page_errors) == 0, "Zero Playwright JS errors across ClickGUI & AntiCheatPanel", f"errors={page_errors}")


def main() -> int:
    bridge_rec = json.loads((Path.home() / ".frankenstein" / "bridge.json").read_text(encoding="utf-8"))
    mcp_rec = json.loads((Path.home() / ".frankenstein" / "mcp.json").read_text(encoding="utf-8"))
    base_url = bridge_rec["url"].rstrip("/")
    auth_code = bridge_rec["authCode"]
    mcp_token = mcp_rec["mcpToken"]
    auth_headers = {"Authorization": f"Bearer {auth_code}"}

    client = MCBridgeClient(base_url=base_url, auth_code=auth_code).wait_until_ready()
    ensure_in_world(client)

    # 1. AuthPlugin security checks
    st_unauth, _ = http_req("GET", f"{base_url}/api/v1/client/anticheat/status")
    check(st_unauth == 401, "Unauthenticated GET /api/v1/client/anticheat/status returns 401", f"http={st_unauth}")

    st_mcp_tok, _ = http_req(
        "GET",
        f"{base_url}/api/v1/client/anticheat/status",
        headers={"Authorization": f"Bearer {mcp_token}"},
    )
    check(st_mcp_tok == 401, "MCP token rejected on /api/v1/client/anticheat/status (401)", f"http={st_mcp_tok}")

    st_ok, body_ok = http_req("GET", f"{base_url}/api/v1/client/anticheat/status", headers=auth_headers)
    check(st_ok == 200, "Authenticated GET /api/v1/client/anticheat/status returns 200", f"http={st_ok}")
    status0 = json.loads(body_ok)
    check(status0.get("adaptEnabled") is False, "Active Adapt defaults to OFF", f"adaptEnabled={status0.get('adaptEnabled')}")
    check(
        status0.get("detectedProfileId") == "vanilla" and status0.get("confidence", 0) == 100,
        "Singleplayer detected as Vanilla (100%)",
        f"detected={status0.get('detectedProfile')} ({status0.get('confidence')}%)",
    )

    # 2. Playwright ClickGUI & AntiCheatPanel UI verification
    verify_playwright_ui(base_url, auth_code)

    # Ensure UI right-click turned adapt back OFF and reset profile to auto
    _, st_after_ui_raw = http_req("GET", f"{base_url}/api/v1/client/anticheat/status", headers=auth_headers)
    st_after_ui = json.loads(st_after_ui_raw)
    check(st_after_ui.get("adaptEnabled") is False, "Right-clicking AntiCheatChip toggled Active Adapt OFF")

    # 3. Live sub-mode adaptation & exact restore across GrimAC -> NCP -> Vulcan -> Exempt -> Restore
    test_mods = ["Velocity", "Speed", "NoFall", "LiquidWalk", "Scaffold"]
    orig_enabled = {m: bool(client.get_module(m).get("enabled")) for m in test_mods}
    try:
        for m in test_mods:
            client.enable_module(m)
        time.sleep(0.4)

        orig_modes = {
            "Velocity": find_setting_value(client.get_module_settings("Velocity"), "Mode"),
            "Speed": find_setting_value(client.get_module_settings("Speed"), "Mode"),
            "NoFall": find_setting_value(client.get_module_settings("NoFall"), "Mode"),
            "LiquidWalk": find_setting_value(client.get_module_settings("LiquidWalk"), "Mode"),
            "Scaffold.Tower": find_setting_value(client.get_module_settings("Scaffold"), "Tower"),
            "Scaffold.AutoSpeed": find_setting_value(client.get_module_settings("Scaffold"), "AutoSpeed"),
        }
        print(f"[*] Captured original modes before adapt: {orig_modes}", flush=True)

        # Apply GrimAC Balanced
        st, body = http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/config",
            headers=auth_headers,
            body={"adaptEnabled": True, "manualProfile": "grim", "strictness": "balanced"},
        )
        grim_st = json.loads(body)
        time.sleep(0.3)
        vel_grim = find_setting_value(client.get_module_settings("Velocity"), "Mode")
        spd_grim = find_setting_value(client.get_module_settings("Speed"), "Mode")
        nf_grim = find_setting_value(client.get_module_settings("NoFall"), "Mode")
        check(
            st == 200 and vel_grim == "Grim2371" and spd_grim == "GrimCollide" and nf_grim == "Grim2371-1.9+",
            "GrimAC Balanced live-adapts Velocity/Speed/NoFall sub-modes",
            f"Velocity={vel_grim}, Speed={spd_grim}, NoFall={nf_grim}, activeAdaptations={len(grim_st.get('activeAdaptations', []))}",
        )

        # Switch to NCP Anarchy Loose
        st, body = http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/config",
            headers=auth_headers,
            body={"manualProfile": "ncp", "strictness": "loose"},
        )
        time.sleep(0.3)
        spd_ncp = find_setting_value(client.get_module_settings("Speed"), "Mode")
        lw_ncp = find_setting_value(client.get_module_settings("LiquidWalk"), "Mode")
        nf_ncp = find_setting_value(client.get_module_settings("NoFall"), "Mode")
        check(
            st == 200 and spd_ncp == "NCP" and lw_ncp == "NoCheatPlus" and nf_ncp in ("Packet", "MLG"),
            "NCP Anarchy Loose live-switches Speed/LiquidWalk/NoFall sub-modes",
            f"Speed={spd_ncp}, LiquidWalk={lw_ncp}, NoFall={nf_ncp}",
        )

        # Switch to Vulcan Balanced
        st, body = http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/config",
            headers=auth_headers,
            body={"manualProfile": "vulcan", "strictness": "balanced"},
        )
        time.sleep(0.3)
        spd_vul = find_setting_value(client.get_module_settings("Speed"), "Mode")
        lw_vul = find_setting_value(client.get_module_settings("LiquidWalk"), "Mode")
        nf_vul = find_setting_value(client.get_module_settings("NoFall"), "Mode")
        tw_vul = find_setting_value(client.get_module_settings("Scaffold"), "Tower")
        check(
            st == 200 and spd_vul == "Vulcan288" and lw_vul == "Vulcan291" and nf_vul == "Vulcan277" and tw_vul == "Vulcan",
            "Vulcan Balanced live-switches Speed/LiquidWalk/NoFall/Scaffold.Tower",
            f"Speed={spd_vul}, LiquidWalk={lw_vul}, NoFall={nf_vul}, Tower={tw_vul}",
        )

        # Exempt Speed -> immediately restores Speed while keeping other modules adapted
        st_ex, body_ex = http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/exempt",
            headers=auth_headers,
            body={"module": "Speed", "exempt": True},
        )
        time.sleep(0.25)
        spd_after_ex = find_setting_value(client.get_module_settings("Speed"), "Mode")
        lw_after_ex = find_setting_value(client.get_module_settings("LiquidWalk"), "Mode")
        check(
            st_ex == 200 and spd_after_ex == orig_modes["Speed"] and lw_after_ex == "Vulcan291",
            "Exempting Speed restores Speed immediately while keeping Vulcan LiquidWalk adapted",
            f"Speed={spd_after_ex} (orig={orig_modes['Speed']}), LiquidWalk={lw_after_ex}",
        )

        # Live Approach C packet hygiene exercise in-world (GrimAC + rotations + duplicate slot packets)
        http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/config",
            headers=auth_headers,
            body={"adaptEnabled": True, "manualProfile": "grim", "strictness": "balanced"},
        )
        time.sleep(0.2)
        client.mcp_call_tool("selectHotbarSlot", {"slot": 2})
        client.mcp_call_tool("selectHotbarSlot", {"slot": 2})
        client.mcp_call_tool("selectHotbarSlot", {"slot": 2})
        client.mcp_call_tool("lookAt", {"x": 10.123456, "y": 200.789123, "z": 10.654321})
        time.sleep(0.5)
        _, body_hyg = http_req("GET", f"{base_url}/api/v1/client/anticheat/status", headers=auth_headers)
        hyg_st = json.loads(body_hyg)
        stats = hyg_st.get("hygieneStats", {})
        check(
            stats.get("totalSanitized", 0) > 0,
            "Approach C Packet Hygiene actively sanitizes live in-world packets",
            f"stats={stats}",
        )

        # Disable Active Adapt -> EVERY single original mode/value must restore cleanly!
        http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/exempt",
            headers=auth_headers,
            body={"module": "Speed", "exempt": False},
        )
        st_off, body_off = http_req(
            "POST",
            f"{base_url}/api/v1/client/anticheat/config",
            headers=auth_headers,
            body={"adaptEnabled": False, "manualProfile": "auto"},
        )
        off_st = json.loads(body_off)
        time.sleep(0.3)
        restored = {
            "Velocity": find_setting_value(client.get_module_settings("Velocity"), "Mode"),
            "Speed": find_setting_value(client.get_module_settings("Speed"), "Mode"),
            "NoFall": find_setting_value(client.get_module_settings("NoFall"), "Mode"),
            "LiquidWalk": find_setting_value(client.get_module_settings("LiquidWalk"), "Mode"),
            "Scaffold.Tower": find_setting_value(client.get_module_settings("Scaffold"), "Tower"),
            "Scaffold.AutoSpeed": find_setting_value(client.get_module_settings("Scaffold"), "AutoSpeed"),
        }
        check(
            st_off == 200 and restored == orig_modes and len(off_st.get("activeAdaptations", [])) == 0,
            "Disabling Active Adapt restores ALL module modes/settings 100% identically",
            f"restored={restored}, orig={orig_modes}",
        )
    finally:
        for m, was_on in orig_enabled.items():
            if not was_on:
                client.disable_module(m)

    # 4. .mb ac commands & MCP getAntiCheatStatus
    for cmd in (
        ".mb ac status",
        ".mb ac adapt on",
        ".mb ac profile anarchy",
        ".mb ac strictness loose",
        ".mb ac hygiene",
        ".mb ac exempt add Speed",
        ".mb ac exempt list",
        ".mb ac exempt remove Speed",
        ".mb ac restore",
        ".mb ac profile auto",
        ".mb ac adapt off",
    ):
        res = client.mcp_call_tool("runCommand", {"command": cmd})
        check(res.get("success") is True, f"Command {cmd!r} succeeds", str(res)[:100])

    mcp_ac = client.mcp_call_tool("getAntiCheatStatus", {})
    check(
        isinstance(mcp_ac, dict) and "detectedProfile" in mcp_ac and "hygieneStats" in mcp_ac and mcp_ac.get("adaptEnabled") is False,
        "MCP getAntiCheatStatus returns full structured payload",
        f"detected={mcp_ac.get('detectedProfile')}, keys={len(mcp_ac)}",
    )

    # Check latest.log for zero AntiCheat exceptions
    log_text = LOG_PATH.read_text(encoding="utf-8", errors="replace") if LOG_PATH.is_file() else ""
    ac_errors = [ln for ln in log_text.splitlines() if "anticheat" in ln.lower() and ("exception" in ln.lower() or "error" in ln.lower())]
    check(len(ac_errors) == 0, "Zero AntiCheat errors/exceptions in latest.log", f"errors={ac_errors[:3]}")

    print("\n" + "=" * 72, flush=True)
    print(f"ANTICHEAT LIVE VERIFICATION SUMMARY: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
    print("=" * 72, flush=True)
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
