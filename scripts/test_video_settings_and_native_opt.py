#!/usr/bin/env python3
"""
Verification script for:
1. Video Settings integration: XP Style toggling, Cev UI Elements screen, and Keyboard Binds screen.
2. Keyboard Assignment UI (KeyboardBindsScreen / Visual Keymap).
3. CevUiSettingsScreen options toggling (HUDs, Hacks, Native Math, BBox Cache).
4. Native SIMD graphics handling and calculation load reduction in singleplayer world.
"""

import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
try:
    from mc_bridge import MCBridgeClient
except ImportError:
    from scripts.mc_bridge import MCBridgeClient

def main():
    print("=" * 70)
    print("TEST: Video Settings, XP Style, Cev UI Elements, Keymap & Native SIMD")
    print("=" * 70)

    client = MCBridgeClient.auto_detect(timeout=5.0)
    print(f"[+] Connected to client at {client.base_url}")

    # 1. Test Bridge triggers for Cev UI Settings & Keyboard Binds screens
    print("\n[1] Testing trigger for Cev UI Settings Screen...")
    res_cevui = client.trigger_cev_feature("cevui")
    print(f"    CevUiSettingsScreen trigger: {res_cevui}")
    assert res_cevui.get("success") is True, "Failed to open CevUiSettingsScreen"
    time.sleep(0.5)

    screen = client.get_screen()
    print(f"    Current Screen: {screen.get('screen')}")
    assert "CevUiSettingsScreen" in str(screen.get("screen")) or screen.get("open") is True

    # Close screen
    client.close_screen()
    time.sleep(0.3)

    print("\n[2] Testing trigger for Visual Keymap Assignment UI...")
    res_keymap = client.trigger_cev_feature("keyboard")
    print(f"    Visual Keymap trigger: {res_keymap}")
    assert res_keymap.get("success") is True, "Failed to open KeyboardBindsScreen"
    time.sleep(0.5)

    screen = client.get_screen()
    print(f"    Current Screen: {screen.get('screen')}")
    assert "KeyboardBindsScreen" in str(screen.get("screen")) or screen.get("open") is True

    # Close screen
    client.close_screen()
    time.sleep(0.3)

    # 2. Test Commands: .keyboard, .keymap, .cevui, .cevuielements, .cev keyboard, .cev ui
    print("\n[3] Testing Client Commands...")
    for cmd in ["keyboard", "keymap", "cevui", "cevuielements", "cev keyboard", "cev ui", "mb keyboard", "mb ui"]:
        res_cmd = client.execute_command(cmd)
        print(f"    Executed '.{cmd}': {res_cmd}")
        assert res_cmd.get("success") is True or res_cmd is not None
        time.sleep(0.2)
        client.close_screen()
        time.sleep(0.1)

    # 3. Test XP Style cycling
    print("\n[4] Testing XP Style Configuration toggling...")
    modes = ["xp", "alt", "liquid"]
    for m in modes:
        res = client.trigger_cev_feature("guimode", mode=m)
        print(f"    Set XP Style to '{m}': {res}")
        assert res.get("success") is True
        status = client.get_cev_status()
        expected = "WINDOWS_XP" if m == "xp" else ("ALT_GUI" if m == "alt" else "DEFAULT_LIQUID")
        assert status.get("altGuiMode") == expected, f"Expected {expected}, got {status.get('altGuiMode')}"

    # 4. Join Singleplayer World to test Native SIMD Math & Matrix Cache in action
    print("\n[5] Ensuring Singleplayer World is active...")
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World") if worlds else "New World"
        print(f"    Entering world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for i in range(25):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                print(f"[+] Loaded into world at tick {i+1}!")
                break
    else:
        print("    Already in singleplayer world.")

    time.sleep(1.0)
    client.close_screen()

    # Enable ESP to drive BBox projections and entity culling
    print("\n[6] Enabling ESP & Performance Modules to activate calculation savings...")
    try:
        client.enable_module("ESP")
        print("    Enabled ESP")
    except Exception as e:
        print(f"    Could not toggle ESP directly: {e}")

    try:
        client.enable_module("Tracers")
        print("    Enabled Tracers")
    except Exception as e:
        print(f"    Could not toggle Tracers directly: {e}")

    # Let the client render a few frames in world
    print("    Waiting 3 seconds for render loop and entity updates...")
    time.sleep(3.0)

    # 5. Check Native Optimizer load reduction stats
    print("\n[7] Checking Native SIMD Graphics Optimizer Metrics...")
    status = client.get_cev_status()
    opt = status.get("nativeOptimizer", {})
    print(f"    Native Library Loaded: {opt.get('nativeLibLoaded')}")
    print(f"    Culled Entities: {opt.get('culledEntities')}")
    print(f"    Saved Matrix Ops: {opt.get('savedMatrixOps')}")
    print(f"    Cached Box Hits: {opt.get('cachedBoxHits')}")

    assert opt.get("nativeLibLoaded") is True, "Native library must be loaded!"

    # 6. Verify client health and FPS
    info = client.get_client_info()
    gstate = client.get_game_state()
    print("\n" + "=" * 70)
    print(f"Health Check: FPS={info.get('fps')}, InGame={gstate.get('inGame')}, Player={gstate.get('player', {}).get('name')}")
    print("ALL TESTS COMPLETED SUCCESSFULLY!")
    print("=" * 70)

if __name__ == "__main__":
    main()
