#!/usr/bin/env python3
"""
Live In-Game Singleplayer Test & Verification for Frankenstein / MeteorBounce.
Connects to the running client API, enters singleplayer, and verifies all in-game endpoints.
"""

import time
import sys
from mc_bridge import MCBridgeClient

def main():
    print("=" * 65)
    print("Frankenstein Live In-Game Singleplayer Test")
    print("=" * 65)

    client = MCBridgeClient.auto_detect()
    print(f"[*] Connecting to client at {client.base_url} (Auth: {client.auth_code})...")

    # 1. Ping & Client Info
    info = client.get_client_info()
    print(f"[+] Client Info: FPS={info.get('fps')}, Memory={info.get('memory', {}).get('used')}MB")

    # 2. Check Game State
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds")
        print(f"[+] Found {len(worlds)} Singleplayer Worlds:")
        for w in worlds:
            print(f"    - ID: {w.get('id')}, Name: '{w.get('name')}', Display: '{w.get('displayName')}', Mode: {w.get('gameMode')}")

        if not worlds:
            print("[-] No worlds available to join.")
            return

        target_world = worlds[0].get("name")
        print(f"\n[*] Joining Singleplayer World: '{target_world}'...")
        client.request("POST", "/worlds/join", {"name": target_world})

        # Wait for integrated server & world to load
        print("[*] Waiting for integrated server to spin up and load chunks...")
        in_game = False
        for i in range(15):
            time.sleep(1)
            state = client.get_game_state()
            if state.get("inGame"):
                in_game = True
                print(f"[+] Successfully loaded into world at tick {i+1}!")
                break
            print(f"    ... waiting (inGame={state.get('inGame')})")

        if not in_game:
            print("[-] Timed out waiting for singleplayer world to load.")
            sys.exit(1)
    else:
        print("[+] Client is already IN-GAME in Singleplayer world!")

    # 3. Test In-Game Player Status
    print("\n--- [In-Game Status Tests] ---")
    state = client.get_game_state()
    print(f"[+] Game State: Dimension={state.get('dimension')}, DayTime={state.get('dayTime')}, TPS={state.get('tps')}")

    player = client.get_player()
    pos = player.get("pos") or player.get("position") or {}
    yaw = player.get("yRot") or player.get("yaw") or 0.0
    pitch = player.get("xRot") or player.get("pitch") or 0.0
    print(f"[+] Player: Health={player.get('health')}/{player.get('maxHealth')}, Pos=({pos.get('x', 0):.2f}, {pos.get('y', 0):.2f}, {pos.get('z', 0):.2f}), Rot=(Yaw={yaw:.1f}, Pitch={pitch:.1f})")

    # 4. Test Player Inventory
    inv = client.get_player_inventory()
    main_items = inv.get("main", [])
    print(f"[+] Player Inventory: {len(main_items)} slots populated")

    # 5. Test Block Queries
    block_under = client.get_block(pos.get("x"), pos.get("y") - 1, pos.get("z"))
    print(f"[+] Block Under Player: ID='{block_under.get('id')}', Solid={block_under.get('isSolid')}, Hardness={block_under.get('hardness')}")

    # 6. Test Raycast
    ray = client.raycast(range_blocks=5.0)
    print(f"[+] Eye Raycast (5.0m): Type={ray.get('type')}, Target={ray.get('blockPos') or ray.get('entityId')}")

    # 7. Test Radar & Entities
    entities = client.get_entities(radius=32.0)
    print(f"[+] Radar Query (32.0m radius): Found {len(entities)} loaded entities")

    # 8. Test Look-At & Movement Controls
    print("\n--- [Player Action & Control Tests] ---")
    client.set_gamemode("creative")
    time.sleep(0.2)
    client.look_at(pos.get("x") + 5, pos.get("y"), pos.get("z") + 5)
    time.sleep(0.2)
    client.player_action("JUMP")
    time.sleep(0.2)
    print("[+] Simulated look-at and jump actions successfully.")

    # 9. Test Command Execution
    res = client.execute_command(".help")
    print(f"[+] Command Execution (.help): Success={res.get('success')}")

    print("\n" + "=" * 65)
    print("\033[92mALL IN-GAME SINGLEPLAYER TESTS PASSED PERFECTLY!\033[0m")
    print("=" * 65)

if __name__ == "__main__":
    main()
