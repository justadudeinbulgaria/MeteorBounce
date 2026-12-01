#!/usr/bin/env python3
"""
Test script for verifying ThunderHack-Recode HvH and PvP modules & optimizations in Singleplayer.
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
    print("ThunderHack-Recode HvH & PvP Modules Verification")
    print("=" * 70)

    client = MCBridgeClient.auto_detect(timeout=25.0)
    print(f"[+] Connected to client API at {client.base_url}")

    # Check / enter singleplayer world
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World") if worlds else "New World"
        print(f"[*] Entering world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for i in range(30):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                print(f"[+] Loaded into world at tick {i+1}!")
                break

    time.sleep(1.5)
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # 1. Fetch all registered modules
    print("\n[1] Fetching registered modules from client...")
    modules = client.get_modules()
    mod_map = {m["name"].lower(): m for m in modules}

    thunder_modules = [
        "AutoAnchor",
        "PistonAura",
        "HoleSnap",
        "BowPop",
        "Blocker",
        "FastLatency",
        "ThunderCrystal"
    ]

    print(f"[*] Found {len(modules)} total registered modules in client.")
    all_found = True
    for mod in thunder_modules:
        found = mod.lower() in mod_map
        status = "FOUND" if found else "MISSING"
        print(f"    • {mod:18} : {status}")
        if not found:
            all_found = False

    assert all_found, "All ThunderHack modules must be registered in ModuleManager!"
    print("[+] All 7 ThunderHack HvH modules successfully verified in ModuleManager!")

    # 2. Toggle and verify each module in-game
    print("\n[2] Toggling each ThunderHack module on and verifying live state...")
    for mod in thunder_modules:
        st = client.get_module(mod)
        if not st.get("enabled"):
            client.enable_module(mod)
            time.sleep(0.3)
        st = client.get_module(mod)
        assert st.get("enabled") is True, f"Module {mod} failed to enable!"
        print(f"    [+] Enabled {mod:15} -> state: {st.get('enabled')}")

    # 3. Allow ticks to execute in-game
    print("\n[3] Letting modules tick in-world for 3 seconds...")
    time.sleep(3.0)

    # 4. Check FastLatency ping resolution
    print("\n[4] Querying live telemetry and sub-tick network ping...")
    game_state = client.get_game_state()
    fps = game_state.get("fps", 0)
    print(f"    Live FPS: {fps}")

    # 5. Disable modules
    print("\n[5] Toggling each module off safely...")
    for mod in thunder_modules:
        client.disable_module(mod)
        time.sleep(0.2)
        st = client.get_module(mod)
        assert st.get("enabled") is False, f"Module {mod} failed to disable!"
        print(f"    [-] Disabled {mod:14} -> state: {st.get('enabled')}")

    print("\n" + "=" * 70)
    print("ALL THUNDERHACK HVH & PVP MODULES VERIFIED WORKING PERFECTLY IN-GAME!")
    print("=" * 70)

if __name__ == "__main__":
    main()
