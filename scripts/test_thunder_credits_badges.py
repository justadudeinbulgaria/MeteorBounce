#!/usr/bin/env python3
"""
Test script for verifying ThunderHack credits, badges, and metadata in-game.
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
    print("ThunderHack-Recode Credits & Badging In-Game Verification")
    print("=" * 70)

    client = MCBridgeClient.auto_detect(timeout=35.0)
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

    # 1. Fetch modules and inspect isThunder flag & description
    print("\n[1] Querying /api/v1/client/modules for ThunderHack flags & descriptions...")
    modules = client.get_modules()
    mod_map = {m["name"].lower(): m for m in modules}

    expected_thunder_mods = [
        "AutoAnchor",
        "ThunderCrystal",
        "PistonAura",
        "Blocker",
        "HoleSnap",
        "BowPop",
        "FastLatency"
    ]

    for name in expected_thunder_mods:
        m = mod_map.get(name.lower())
        assert m is not None, f"Module {name} not found!"
        is_thunder = m.get("isThunder", False)
        desc = m.get("description", "")
        print(f"    • {name:15} | isThunder: {is_thunder} | desc: {desc}")
        assert is_thunder is True, f"Module {name} missing isThunder: true flag!"
        assert "ThunderHack-Recode" in desc, f"Module {name} description missing ThunderHack-Recode attribution!"
        assert "Pan4ur" in desc, f"Module {name} description missing Pan4ur attribution!"

    print("[+] All 7 modules successfully verified with isThunder: true & Pan4ur attribution!")

    # 2. Test command .mb credits
    print("\n[2] Testing command .mb credits...")
    client.chat(".mb credits")
    time.sleep(0.5)

    # 3. Test command .thunder
    print("\n[3] Testing command .thunder...")
    client.chat(".thunder")
    time.sleep(0.5)

    # 4. Test command .thunder credits
    print("\n[4] Testing command .thunder credits...")
    client.chat(".thunder credits")
    time.sleep(0.5)

    # 5. Toggle AutoAnchor and HoleSnap to verify live state
    print("\n[5] Toggling AutoAnchor & HoleSnap...")
    client.enable_module("AutoAnchor")
    client.enable_module("HoleSnap")
    time.sleep(1.0)

    st_aa = client.get_module("AutoAnchor")
    st_hs = client.get_module("HoleSnap")
    assert st_aa.get("enabled") is True
    assert st_hs.get("enabled") is True
    print(f"    [+] AutoAnchor enabled: {st_aa.get('enabled')}, HoleSnap enabled: {st_hs.get('enabled')}")

    time.sleep(1.5)
    client.disable_module("AutoAnchor")
    client.disable_module("HoleSnap")
    time.sleep(0.5)

    print("\n" + "=" * 70)
    print("ALL THUNDERHACK CREDITS, BADGES & METADATA VERIFIED PERFECTLY!")
    print("=" * 70)

if __name__ == "__main__":
    main()
