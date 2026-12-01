#!/usr/bin/env python3
import time
import os
import subprocess
from mc_bridge import MCBridgeClient, capture_game

def main():
    print("[*] Waiting for MeteorBounce client API...")
    client = None
    for _ in range(40):
        try:
            client = MCBridgeClient.auto_detect(timeout=2.0)
            if client.base_url and client.auth_code:
                client.ping()
                print(f"[+] Connected to client at {client.base_url}")
                break
        except Exception:
            pass
        time.sleep(2.0)

    if not client:
        print("[-] Client API not detected within timeout.")
        return

    # Join world
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World (1)") if worlds else "New World"
        print(f"[*] Joining world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for i in range(25):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                print(f"[+] Loaded into world at tick {i+1}!")
                break

    # Unpause
    client.request("DELETE", "/screen")
    time.sleep(0.5)

    # Set gamemode creative
    print("[*] Setting gamemode creative...")
    client.chat("/gamemode creative")
    time.sleep(0.5)

    # Open creative inventory
    print("[*] Opening creative inventory via player_action OPEN_INVENTORY...")
    client.player_action("OPEN_INVENTORY")
    time.sleep(1.0)

    screen_state = client.get_screen()
    print(f"[+] Current Screen: {screen_state}")

    # Screenshot of the game frame (never the desktop)
    screenshot_path = os.path.join(os.environ.get("MB_ARTIFACT_DIR", os.path.join(os.path.dirname(os.path.abspath(__file__)), "artifacts")), "creative_inventory_test.png")
    os.makedirs(os.path.dirname(screenshot_path), exist_ok=True)
    print(f"[*] Taking screenshot to {screenshot_path}...")
    capture_game(screenshot_path)
    if os.path.exists(screenshot_path):
        size = os.path.getsize(screenshot_path)
        print(f"[+] Screenshot captured successfully ({size} bytes)")
    else:
        print("[-] Screenshot failed.")

if __name__ == "__main__":
    main()
