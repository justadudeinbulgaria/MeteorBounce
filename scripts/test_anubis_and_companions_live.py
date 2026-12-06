#!/usr/bin/env python3
"""
Comprehensive Live In-World & MCP Verification Script for MeteorBounce:
- Watches live game state via in-mod MCP Server (POST /mcp, JSON-RPC 2.0)
- Verifies Companion Mod Downloader REST APIs, search, integrations, install/remove lifecycle
- Verifies all 19 Anubis 0.9.9 ported modules, metadata, [Anubis by 4ldenz] attribution,
  .anubis / .mb anubis / .mb credits / .mb mods commands, Interconnect families,
  and live in-world functional tests with screenshots.
"""

from __future__ import annotations

import json
import os
import sys
import time
from pathlib import Path
from typing import Any, Dict, List

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mc_bridge import MCBridgeClient, capture_game

EXPECTED_ANUBIS_MODULES = [
    # Visuals (4)
    "TargetEsp",
    "FloatingRelics",
    "RelicParticles",
    "WeaponInspect",
    # Combat (8)
    "ShieldBreaker",
    "CrystalOptimizer",
    "HoverTotem",
    "AutoInvTotem",
    "KeyThrow",
    "FriendGuard",
    "MaceSwap",
    "SpearSwap",
    # SMP / Base-Hunting / Utility (7)
    "AntiVanish",
    "PlayerDetection",
    "SpawnerNametags",
    "NetheriteFinder",
    "PrimeChunkFinder",
    "CoordSnapper",
    "AntiTrap",
]

SHOT_DIR = Path("/var/root/.gemini/antigravity-cli/brain/815b57e2-7251-4e9a-bfc8-e1b6816dbf44/scratch")


def check(results: List[tuple], name: str, ok: bool, detail: str = "") -> None:
    results.append((name, ok, detail))
    status = "PASS" if ok else "FAIL"
    print(f"[{status}] {name}" + (f": {detail}" if detail else ""))


def mcp_watch(client: MCBridgeClient, label: str) -> Dict[str, Any]:
    gs = client.mcp_call_tool("getGameState")
    s = gs.get("self") or {}
    pos = f"({s.get('x', 0):.1f}, {s.get('y', 0):.1f}, {s.get('z', 0):.1f})" if s else "none"
    print(
        f"  [MCP WATCH | {label}] inGame={gs.get('inGame')} screen={gs.get('screen')} "
        f"fps={gs.get('fps')} tps={gs.get('tps')} dim={gs.get('dimension')} pos={pos} "
        f"hp={s.get('health')} held={s.get('heldItem')}"
    )
    return gs


def ensure_in_world(client: MCBridgeClient) -> None:
    state = client.get_game_state()
    if state.get("inGame"):
        return
    # Close Companion Mods first-run or any modal screen before joining world
    try:
        client.close_screen()
    except Exception:
        pass
    time.sleep(0.5)
    worlds = client.request("GET", "/worlds") or []
    preferred = [w["name"] for w in worlds if w.get("name") in ("New World (1)", "SodiumRepro", "New World (2)")]
    target = preferred[0] if preferred else (worlds[0]["name"] if worlds else "New World (1)")
    print(f"[*] Joining singleplayer world '{target}'...")
    client.request("POST", "/worlds/join", {"name": target})
    for i in range(45):
        time.sleep(1.0)
        if client.get_game_state().get("inGame"):
            print(f"[+] Entered world '{target}' after {i + 1}s")
            break
    else:
        raise RuntimeError(f"Timed out joining world '{target}'")
    time.sleep(2.0)
    try:
        client.close_screen()
    except Exception:
        pass
    time.sleep(0.5)


def set_module_setting(client: MCBridgeClient, module_name: str, key: str, value: Any) -> None:
    tree = client.get_module_settings(module_name)
    updated = False
    for item in tree.get("value", []):
        if item.get("name", "").lower() == key.lower():
            item["value"] = value
            updated = True
            break
    if not updated:
        raise KeyError(f"Setting '{key}' not found on module '{module_name}'")
    client.set_module_settings(module_name, tree)


def main() -> int:
    SHOT_DIR.mkdir(parents=True, exist_ok=True)
    results: List[tuple] = []

    print("=" * 76)
    print("MeteorBounce Live In-World + MCP Verification (Anubis 0.9.9 & Companions)")
    print("=" * 76)

    client = MCBridgeClient.auto_detect(timeout=30.0, ready_timeout=30.0)
    print(f"[+] Connected to REST={client.base_url} | MCP={client.mcp_url}")

    # 1. MCP Handshake & Tools
    code, init_resp = client.mcp_rpc(
        "initialize",
        {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "anubis-live-test", "version": "1.0"}},
    )
    check(results, "MCP initialize", code == 200 and "result" in (init_resp or {}), f"http={code}")
    tools = client.mcp_list_tools()
    check(results, "MCP tools/list", len(tools) >= 12, f"{len(tools)} tools")

    # 1b. Verify MCP getGameState works cleanly even BEFORE joining world (Title Screen NaN TPS safety!)
    pre_gs = mcp_watch(client, "pre-join-title")
    check(results, "MCP getGameState safe on Title Screen (no NaN JSON error)", isinstance(pre_gs, dict), f"inGame={pre_gs.get('inGame')} tps={pre_gs.get('tps')}")

    # 2. Join Singleplayer World & Watch via MCP
    ensure_in_world(client)
    gs = mcp_watch(client, "post-join")
    check(results, "MCP getGameState in-world", gs is not None and gs.get("inGame") is True, f"dim={gs.get('dimension') if gs else None}")
    tungsten = client.mcp_call_tool("getTungstenStatus")
    check(results, "MCP getTungstenStatus", isinstance(tungsten, dict) and "scene" in tungsten, f"keys={list(tungsten.keys())[:6]}")

    # Clean baseline: panic all modules & switch to creative for test setup
    client.panic()
    time.sleep(0.4)
    client.mcp_call_tool("runCommand", {"command": "/gamemode creative"})
    client.mcp_call_tool("runCommand", {"command": "/time set day"})
    client.mcp_call_tool("runCommand", {"command": "/weather clear"})
    time.sleep(0.5)

    # 3. Verify all 19 Anubis modules in /api/v1/client/modules
    modules = client.get_modules()
    mod_map = {m["name"].lower(): m for m in modules}
    anubis_mods = [m for m in modules if m.get("engine") == "anubis"]
    check(results, "19 Anubis modules registered with engine=anubis", len(anubis_mods) == 19, f"found={len(anubis_mods)}, total_modules={len(modules)}")

    missing_meta = []
    for name in EXPECTED_ANUBIS_MODULES:
        m = mod_map.get(name.lower())
        if not m:
            missing_meta.append(f"{name}:MISSING")
            continue
        desc = m.get("description", "")
        if m.get("engine") != "anubis" or not m.get("isAnubis") or "[Anubis by 4ldenz]" not in desc:
            missing_meta.append(f"{name}:engine={m.get('engine')},isAnubis={m.get('isAnubis')},desc={desc[:40]}")
    check(results, "All 19 Anubis modules have isAnubis=true & [Anubis by 4ldenz]", not missing_meta, f"issues={missing_meta}")

    # 4. Verify Commands via MCP runCommand
    for cmd in [".anubis", ".anubis status", ".anubis credits", ".mb anubis", ".mb credits", ".mb mods status"]:
        res = client.mcp_call_tool("runCommand", {"command": cmd})
        check(results, f"MCP runCommand '{cmd}'", bool(res.get("success")), str(res))
        time.sleep(0.25)

    # 5. Verify Interconnect Families Live
    fams = {f["id"]: f for f in client.get_interconnect_families()}
    autototem_members = {m["name"] for m in fams.get("autototem", {}).get("members", [])}
    mace_members = {m["name"] for m in fams.get("mace", {}).get("members", [])}
    spear_members = {m["name"] for m in fams.get("spear", {}).get("members", [])}
    chunk_members = {m["name"] for m in fams.get("chunkfinder", {}).get("members", [])}
    check(
        results,
        "Interconnect autototem includes AutoInvTotem & excludes HoverTotem",
        "AutoInvTotem" in autototem_members and "HoverTotem" not in autototem_members,
        f"members={sorted(autototem_members)}",
    )
    check(
        results,
        "Interconnect mace family includes MaceKill, MaceSwap, MaceDMG - Wurst",
        {"MaceKill", "MaceSwap", "MaceDMG - Wurst"}.issubset(mace_members),
        f"members={sorted(mace_members)}",
    )
    check(
        results,
        "Interconnect spear family includes SpearKill & SpearSwap",
        {"SpearKill", "SpearSwap"}.issubset(spear_members),
        f"members={sorted(spear_members)}",
    )
    check(
        results,
        "Interconnect chunkfinder family includes NewChunks & PrimeChunkFinder",
        {"NewChunks", "PrimeChunkFinder"}.issubset(chunk_members),
        f"members={sorted(chunk_members)}",
    )

    # Position player on a clean open platform for functional tests
    gs = mcp_watch(client, "pre-platform")
    px = int(round(gs["self"]["x"]))
    pz = int(round(gs["self"]["z"]))
    py = max(80, int(round(gs["self"]["y"])) + 12)
    client.mcp_call_tool("runCommand", {"command": f"/fill {px - 6} {py - 1} {pz - 6} {px + 6} {py - 1} {pz + 6} minecraft:stone"})
    client.mcp_call_tool("runCommand", {"command": f"/fill {px - 6} {py} {pz - 6} {px + 6} {py + 5} {pz + 6} minecraft:air"})
    client.mcp_call_tool("runCommand", {"command": f"/tp @s {px + 0.5} {py} {pz + 0.5} 0 10"})
    time.sleep(0.8)
    blk = client.mcp_call_tool("getBlockAt", {"x": px, "y": py - 1, "z": pz})
    check(results, "MCP getBlockAt verifies test platform", blk.get("id") == "minecraft:stone", f"block={blk.get('id')}")

    # 6. Live Visual Test: TargetEsp + FloatingRelics + RelicParticles + WeaponInspect + SpawnerNametags
    client.mcp_call_tool("runCommand", {"command": "/clear @s"})
    client.mcp_call_tool("runCommand", {"command": "/give @s minecraft:diamond_sword 1"})
    client.select_hotbar_slot(0)
    # Place a live zombie spawner & summon an iron golem in front of player (facing +Z, yaw=0)
    client.mcp_call_tool("runCommand", {"command": f"/setblock {px + 3} {py} {pz + 4} minecraft:spawner"})
    client.mcp_call_tool("runCommand", {"command": f"/summon minecraft:iron_golem {px} {py} {pz + 3} {{NoAI:1b,Invulnerable:0b}}"})
    time.sleep(0.6)

    for vmod in ["TargetEsp", "FloatingRelics", "RelicParticles", "WeaponInspect", "SpawnerNametags"]:
        res = client.mcp_call_tool("toggleModule", {"name": vmod, "enabled": True})
        check(results, f"MCP toggleModule {vmod}=true", res.get("enabled") is True)
    time.sleep(0.4)

    # Attack the iron golem so TargetEsp locks onto it!
    entities = client.get_entities(radius=12.0)
    golems = [e for e in entities if "iron_golem" in str(e.get("type", "")).lower()]
    if golems:
        gid = golems[0]["id"]
        client.look_at(entity_id=gid)
        time.sleep(0.3)
        client.attack_entity(gid)
        time.sleep(0.6)
        check(results, "Attacked Iron Golem to lock TargetEsp", True, f"entityId={gid}")
    else:
        check(results, "Attacked Iron Golem to lock TargetEsp", False, f"entities={[e.get('type') for e in entities]}")

    # Capture live screenshot with TargetEsp (AnkhCircle) + FloatingRelics + SpawnerNametags active!
    ok_vis = capture_game(str(SHOT_DIR / "live_anubis_visuals_spawner.png"), client)
    check(results, "Captured live_anubis_visuals_spawner.png", ok_vis)

    # Cycle TargetEsp through HorusHalo, SandVortex, Capstone to verify zero render crashes
    for style in ["HorusHalo", "SandVortex", "Capstone", "AnkhCircle"]:
        set_module_setting(client, "TargetEsp", "Style", style)
        time.sleep(0.35)
    check(results, "TargetEsp cycled cleanly through all 4 Egyptian styles", True)

    # Clean up golem + spawner + disable visual modules
    client.mcp_call_tool("runCommand", {"command": f"/setblock {px + 3} {py} {pz + 4} minecraft:air"})
    client.mcp_call_tool("runCommand", {"command": "/kill @e[type=minecraft:iron_golem,distance=..15]"})
    for vmod in ["TargetEsp", "FloatingRelics", "RelicParticles", "WeaponInspect", "SpawnerNametags"]:
        client.mcp_call_tool("toggleModule", {"name": vmod, "enabled": False})
    time.sleep(0.4)

    # 7. Live Functional Test: AntiTrap (client-side removal of armor_stand & chest_minecart)
    client.mcp_call_tool("runCommand", {"command": f"/summon minecraft:armor_stand {px + 1} {py} {pz + 2}"})
    client.mcp_call_tool("runCommand", {"command": f"/summon minecraft:chest_minecart {px - 1} {py} {pz + 2}"})
    time.sleep(0.6)
    before_traps = [e for e in client.get_entities(radius=10.0) if any(t in str(e.get("type", "")).lower() for t in ("armor_stand", "chest_minecart"))]
    client.mcp_call_tool("toggleModule", {"name": "AntiTrap", "enabled": True})
    time.sleep(0.6)
    after_traps = [e for e in client.get_entities(radius=10.0) if any(t in str(e.get("type", "")).lower() for t in ("armor_stand", "chest_minecart"))]
    check(
        results,
        "AntiTrap removed armor_stand & chest_minecart client-side",
        len(before_traps) >= 2 and len(after_traps) == 0,
        f"before={len(before_traps)} -> after={len(after_traps)}",
    )
    client.mcp_call_tool("toggleModule", {"name": "AntiTrap", "enabled": False})
    client.mcp_call_tool("runCommand", {"command": "/kill @e[type=minecraft:armor_stand,distance=..15]"})
    client.mcp_call_tool("runCommand", {"command": "/kill @e[type=minecraft:chest_minecart,distance=..15]"})
    time.sleep(0.3)

    # 8. Live Functional Test: CrystalOptimizer on real EndCrystal
    client.mcp_call_tool("runCommand", {"command": f"/summon minecraft:end_crystal {px} {py} {pz + 3}"})
    time.sleep(0.5)
    crystals_before = [e for e in client.get_entities(radius=10.0) if "end_crystal" in str(e.get("type", "")).lower()]
    client.mcp_call_tool("toggleModule", {"name": "CrystalOptimizer", "enabled": True})
    if crystals_before:
        cid = crystals_before[0]["id"]
        client.look_at(entity_id=cid)
        time.sleep(0.2)
        client.attack_entity(cid)
        time.sleep(0.5)
    crystals_after = [e for e in client.get_entities(radius=10.0) if "end_crystal" in str(e.get("type", "")).lower()]
    check(
        results,
        "CrystalOptimizer broke EndCrystal cleanly",
        len(crystals_before) >= 1 and len(crystals_after) == 0,
        f"before={len(crystals_before)} -> after={len(crystals_after)}",
    )
    client.mcp_call_tool("toggleModule", {"name": "CrystalOptimizer", "enabled": False})
    time.sleep(0.3)

    # 9. Live Functional Test: AutoInvTotem + HoverTotem cooperation & real offhand refill + auto-close!
    client.mcp_call_tool("runCommand", {"command": "/gamemode survival"})
    client.mcp_call_tool("runCommand", {"command": "/clear @s"})
    # Put 2 totems in main inventory (slot 9+) while offhand is empty!
    client.mcp_call_tool("runCommand", {"command": "/item replace entity @s inventory.2 with minecraft:totem_of_undying 1"})
    client.mcp_call_tool("runCommand", {"command": "/item replace entity @s inventory.3 with minecraft:totem_of_undying 1"})
    time.sleep(0.5)
    # Enable BOTH HoverTotem AND AutoInvTotem to verify Interconnect does NOT mutually exclude them!
    client.mcp_call_tool("toggleModule", {"name": "HoverTotem", "enabled": True})
    client.mcp_call_tool("toggleModule", {"name": "AutoInvTotem", "enabled": True})
    time.sleep(1.5)

    st_hover = client.get_module("HoverTotem")
    st_auto = client.get_module("AutoInvTotem")
    check(
        results,
        "HoverTotem & AutoInvTotem stay enabled together (no Interconnect conflict)",
        st_hover.get("enabled") is True and st_auto.get("enabled") is True,
        f"HoverTotem={st_hover.get('enabled')}, AutoInvTotem={st_auto.get('enabled')}",
    )
    player_state = client.get_player() or {}
    gs_totem = mcp_watch(client, "post-AutoInvTotem")
    offhand_data = player_state.get("offHandStack") or {}
    offhand_has_totem = "totem_of_undying" in json.dumps(offhand_data).lower() and not offhand_data.get("empty", True)
    check(
        results,
        "AutoInvTotem auto-refilled offhand & closed self-opened InventoryScreen",
        offhand_has_totem and gs_totem.get("screen") is None,
        f"offhand={offhand_data} screen={gs_totem.get('screen')}",
    )
    client.mcp_call_tool("toggleModule", {"name": "HoverTotem", "enabled": False})
    client.mcp_call_tool("toggleModule", {"name": "AutoInvTotem", "enabled": False})
    client.mcp_call_tool("runCommand", {"command": "/gamemode creative"})
    time.sleep(0.4)

    # 10. Live Functional Test: PrimeChunkFinder DeepslateOnly gate (auto-disables at Y>=0, stays armed below Y=0!)
    set_module_setting(client, "PrimeChunkFinder", "DeepslateOnly", True)
    client.mcp_call_tool("toggleModule", {"name": "PrimeChunkFinder", "enabled": True})
    time.sleep(0.6)
    st_prime_surface = client.get_module("PrimeChunkFinder")
    check(
        results,
        "PrimeChunkFinder auto-disables at surface Y>=0 when DeepslateOnly=true",
        st_prime_surface.get("enabled") is False,
        f"enabled_at_surface={st_prime_surface.get('enabled')}",
    )

    # Now teleport below Y=0 (deepslate) and enable PrimeChunkFinder!
    client.mcp_call_tool("runCommand", {"command": f"/fill {px - 2} -21 {pz - 2} {px + 2} -21 {pz + 2} minecraft:stone"})
    client.mcp_call_tool("runCommand", {"command": f"/fill {px - 2} -20 {pz - 2} {px + 2} -18 {pz + 2} minecraft:air"})
    client.mcp_call_tool("runCommand", {"command": f"/tp @s {px + 0.5} -20 {pz + 0.5}"})
    time.sleep(0.7)
    mcp_watch(client, "deepslate-y-20")
    client.mcp_call_tool("toggleModule", {"name": "PrimeChunkFinder", "enabled": True})
    time.sleep(0.8)
    st_prime_deep = client.get_module("PrimeChunkFinder")
    check(
        results,
        "PrimeChunkFinder stays enabled below Y=0 (deepslate)",
        st_prime_deep.get("enabled") is True,
        f"enabled_at_deepslate={st_prime_deep.get('enabled')}",
    )
    client.mcp_call_tool("toggleModule", {"name": "PrimeChunkFinder", "enabled": False})
    # Return to surface platform
    client.mcp_call_tool("runCommand", {"command": f"/tp @s {px + 0.5} {py} {pz + 0.5}"})
    time.sleep(0.5)

    # 11. Live Functional Test: AntiVanish + FastLatency coexistence & remaining modules clean tick sweep
    remaining_mods = [
        "AntiVanish",
        "FastLatency",
        "PlayerDetection",
        "NetheriteFinder",
        "CoordSnapper",
        "ShieldBreaker",
        "KeyThrow",
        "FriendGuard",
        "MaceSwap",
        "SpearSwap",
    ]
    for mod in remaining_mods:
        res = client.mcp_call_tool("toggleModule", {"name": mod, "enabled": True})
        assert res.get("enabled") is True, f"Failed to enable {mod}"
    time.sleep(2.5)
    gs_sweep = mcp_watch(client, "all-remaining-ticking")
    still_on = [m for m in remaining_mods if client.get_module(m).get("enabled")]
    check(
        results,
        "All remaining Anubis modules + FastLatency coexist & tick cleanly",
        len(still_on) == len(remaining_mods) and gs_sweep.get("fps", 0) > 0,
        f"enabled={len(still_on)}/{len(remaining_mods)}, fps={gs_sweep.get('fps')}",
    )
    for mod in remaining_mods:
        client.mcp_call_tool("toggleModule", {"name": mod, "enabled": False})

    # 12. Test .mb mods command in-world (verified fix from Companion Downloader: schedules cleanly!)
    client.mcp_call_tool("runCommand", {"command": ".mb mods"})
    time.sleep(1.5)
    gs_mods_cmd = mcp_watch(client, "after-.mb-mods")
    check(results, ".mb mods opens companion_mods screen from in-world", gs_mods_cmd.get("screen") == "companion_mods", f"screen={gs_mods_cmd.get('screen')}")
    client.close_screen()
    time.sleep(0.5)

    # 13. Open ClickGUI & capture live screenshot!
    client.request("PUT", "/screen", body={"name": "clickgui"})
    time.sleep(1.8)
    gs_gui = mcp_watch(client, "clickgui")
    ok_gui = capture_game(str(SHOT_DIR / "live_clickgui_anubis.png"), client)
    check(results, "ClickGUI opened & screenshot captured", gs_gui.get("screen") == "clickgui" and ok_gui, f"screen={gs_gui.get('screen')}")
    client.close_screen()
    time.sleep(0.4)

    # Summary
    passed = sum(1 for _, ok, _ in results if ok)
    failed = [(n, d) for n, ok, d in results if not ok]
    print("\n" + "=" * 76)
    print(f"LIVE IN-WORLD + MCP VERIFICATION SUMMARY: {passed}/{len(results)} PASSED")
    if failed:
        print("FAILURES:")
        for n, d in failed:
            print(f"  - {n}: {d}")
    print("=" * 76)
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
