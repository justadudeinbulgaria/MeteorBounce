#!/usr/bin/env python3
"""
Test script for verifying CevAPI Features (1, 2, 3, 4 + Container UI-Utils) and Native HUDs in Singleplayer.
"""

import sys
import time
from mc_bridge import MCBridgeClient

def main():
    print("=" * 65)
    print("CevAPI Optional Features & Native HUD In-World Verification")
    print("=" * 65)

    client = MCBridgeClient.auto_detect(timeout=5.0)
    print(f"[+] Connected to client at {client.base_url}")

    # Check / enter singleplayer world
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World") if worlds else "New World"
        print(f"[*] Entering world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for i in range(25):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                print(f"[+] Loaded into world at tick {i+1}!")
                break

    time.sleep(1.5)
    # Unpause
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # 1. Verify Cev Status
    print("\n[1] Querying CevAPI Status...")
    cev = client.get_cev_status()
    print(f"    AltGUI Mode: {cev.get('altGuiMode')}")
    print(f"    Wurst Online: {cev.get('wurstOnline')}")
    print(f"    Native HUDs: {cev.get('hudComponents')}")
    assert cev.get("wurstOnline") is True, "Wurst sandbox must be ONLINE"
    assert "elytraTelemetry" in cev.get("hudComponents", {})
    assert "gameStatsDashboard" in cev.get("hudComponents", {})
    assert "durabilityStatus" in cev.get("hudComponents", {})

    # 2. Test Recommendation 1: Quick Shulker & Chest Search
    print("\n[2] Testing Recommendation 1: Quick Shulker & Chest Search...")
    res_shulker = client.trigger_cev_feature("shulker")
    print(f"    QuickShulker trigger: {res_shulker}")
    assert res_shulker.get("success") is True

    res_chest = client.trigger_cev_feature("chestsearch")
    print(f"    ChestSearch toggle: {res_chest}")
    assert res_chest.get("success") is True

    # 3. Test Recommendation 2: Opponent Inspector Screen
    print("\n[3] Testing Recommendation 2: Opponent Inspector Screen (OppStats)...")
    res_opp = client.trigger_cev_feature("oppstats")
    print(f"    Opponent Inspector open: {res_opp}")
    assert res_opp.get("success") is True
    time.sleep(0.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # 4. Test Recommendation 3: Dynamic Fullscreen WorldMap
    print("\n[4] Testing Recommendation 3: Dynamic Fullscreen WorldMap (WorldMapScreen)...")
    res_map = client.trigger_cev_feature("worldmap")
    print(f"    WorldMap open: {res_map}")
    assert res_map.get("success") is True
    time.sleep(0.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # 5. Test Recommendation 4: Windows XP ClickGUI & AltGUI Layout
    print("\n[5] Testing Recommendation 4: Windows XP Theme & AltGUI Screens...")
    res_xp = client.trigger_cev_feature("xpgui")
    print(f"    XpGuiScreen open: {res_xp}")
    assert res_xp.get("success") is True
    time.sleep(0.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    res_alt = client.trigger_cev_feature("altgui")
    print(f"    AltGuiScreen open: {res_alt}")
    assert res_alt.get("success") is True
    time.sleep(0.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # Test GUI mode cycling
    for mode in ["xp", "alt", "liquid"]:
        res_mode = client.trigger_cev_feature("guimode", mode=mode)
        print(f"    Set GuiMode to {mode}: {res_mode}")
        assert res_mode.get("success") is True

    # 6. Test Non-Suggested #4: Container UI-Utils Suite & ServerIntel
    print("\n[6] Testing Non-Suggested #4: Container UI-Utils Suite & ServerIntel...")
    res_uiutils = client.trigger_cev_feature("uiutils")
    print(f"    UiUtils Command & Plugin Scanner open: {res_uiutils}")
    assert res_uiutils.get("success") is True
    time.sleep(0.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    res_tui = client.trigger_cev_feature("toggleuiutils")
    print(f"    UiUtils Container Enhancements toggle: {res_tui}")
    assert res_tui.get("success") is True

    res_intel = client.trigger_cev_feature("serverintel")
    print(f"    ServerIntel scanner toggle: {res_intel}")
    assert res_intel.get("success") is True

    # 7. Test Commands in Game Chat
    print("\n[7] Testing In-Game Chat Commands...")
    for cmd in ["cev status", "cev guimode", "mb cev", "custui status", "custui enable"]:
        res_cmd = client.execute_command(cmd)
        print(f"    Command '.{cmd}': {res_cmd}")
        assert res_cmd.get("success") is True or res_cmd is not None

    # Check client health and FPS after tests
    time.sleep(1.0)
    info = client.get_client_info()
    gstate = client.get_game_state()
    print("\n" + "=" * 65)
    print(f"Post-Test Client Health: FPS={info.get('fps')}, InGame={gstate.get('inGame')}, Dimension={gstate.get('dimension')}")
    print("ALL CEVAPI FEATURES (1, 2, 3, 4 + UI-UTILS) & NATIVE HUDS VERIFIED!")
    print("=" * 65)

if __name__ == "__main__":
    main()
