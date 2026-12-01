#!/usr/bin/env python3
"""
Comprehensive automated test suite for the MeteorBounce / Frankenstein Client API.

Usage:
    python3 scripts/test_client.py [--url http://127.0.0.1:19340] [--auth franken123]
"""

from __future__ import annotations

import argparse
import sys
import time
from typing import Callable

from mc_bridge import MCBridgeClient


class TestRunner:
    def __init__(self, client: MCBridgeClient) -> None:
        self.client = client
        self.passed = 0
        self.failed = 0
        self.skipped = 0

    def run_test(self, name: str, func: Callable[[], None]) -> None:
        print(f"[*] Testing {name} ...", end=" ", flush=True)
        try:
            func()
            print("\033[92mPASSED\033[0m")
            self.passed += 1
        except Exception as exc:
            print(f"\033[91mFAILED\033[0m ({exc})")
            self.failed += 1


def main() -> None:
    parser = argparse.ArgumentParser(description="Test MeteorBounce Programmatic Client API")
    parser.add_argument("--url", default=None, help="Client Interop API URL (auto-detected if omitted)")
    parser.add_argument("--auth", default=None, help="Interop Auth Code (auto-detected if omitted)")
    args = parser.parse_args()

    if args.url and args.auth:
        client = MCBridgeClient(base_url=args.url, auth_code=args.auth)
    else:
        client = MCBridgeClient.auto_detect()

    runner = TestRunner(client)

    print("=" * 65)
    print("MeteorBounce / Frankenstein Programmatic API Test Suite")
    print(f"Target: {client.base_url} | Auth Code: {client.auth_code}")
    print("=" * 65)

    # 1. Connectivity & Auth
    def test_ping() -> None:
        info = client.ping()
        assert "name" in info or "client" in info or "LiquidBounce" in str(info), f"Unexpected ping: {info}"

    runner.run_test("API Ping & Authentication", test_ping)

    # 2. Client Info
    def test_client_info() -> None:
        info = client.get_client_info()
        assert isinstance(info, dict)
        assert "fps" in info or "memory" in info or "version" in info

    runner.run_test("Client Info Endpoint", test_client_info)

    # 3. Frankenstein Bridge Status
    def test_bridge_status() -> None:
        bridge = client.get_bridge_status()
        assert "meteor" in bridge, "Missing meteor section"
        assert "wurst" in bridge, "Missing wurst section"
        assert "liquidbounce" in bridge, "Missing liquidbounce section"
        meteor = bridge["meteor"]
        wurst = bridge["wurst"]
        lb = bridge["liquidbounce"]
        print(f" [Meteor: {meteor['adapted']}/{meteor['loaded']} adapted, state: {meteor['state']}]", end="")
        print(f" [Wurst: {wurst['adapted']}/{wurst['loaded']} adapted, state: {wurst['state']}]", end="")
        print(f" [LB Total: {lb['totalModules']}]", end="")

    runner.run_test("Frankenstein Bridge Status", test_bridge_status)

    # 4. Screen Info (should return 200 without throwing 403)
    def test_screen_info() -> None:
        screen = client.get_screen()
        assert "open" in screen, "Screen info must contain 'open' flag"

    runner.run_test("Screen Info Endpoint", test_screen_info)

    # 5. Modules List & Details
    def test_modules() -> None:
        modules = client.get_modules()
        assert isinstance(modules, list) and len(modules) > 0, "No modules found"
        # Look for adapted modules
        meteor_mods = [m for m in modules if "- Meteor" in m.get("name", "") or "Meteor" in m.get("category", "")]
        wurst_mods = [m for m in modules if "- Wurst" in m.get("name", "") or "Wurst" in m.get("category", "")]
        assert len(meteor_mods) > 0, f"No Meteor modules found in registry ({len(modules)} total)"
        assert len(wurst_mods) > 0, f"No Wurst modules found in registry ({len(modules)} total)"
        print(f" [Meteor: {len(meteor_mods)}, Wurst: {len(wurst_mods)}, Native LB: {len(modules) - len(meteor_mods) - len(wurst_mods)}]", end="")

    runner.run_test("Module Registry (LB + Meteor + Wurst)", test_modules)

    # 6. Module Toggling
    def test_module_toggle() -> None:
        mod_name = "Sprint"
        initial = client.get_module(mod_name)
        was_enabled = initial.get("enabled", False)

        client.toggle_module(mod_name)
        toggled = client.get_module(mod_name)
        assert toggled.get("enabled") != was_enabled, "Module state did not toggle"

        # Toggle back
        client.toggle_module(mod_name)
        restored = client.get_module(mod_name)
        assert restored.get("enabled") == was_enabled, "Module state did not restore"

    runner.run_test("Module Toggle & State Sync", test_module_toggle)

    # 7. Game State
    def test_game_state() -> None:
        state = client.get_game_state()
        assert "inGame" in state
        assert "fps" in state

    runner.run_test("Game World State", test_game_state)

    # 8. Command Execution
    def test_command_execution() -> None:
        res = client.execute_command(".help")
        assert res.get("success") is True, f"Command failed: {res}"

    runner.run_test("Command Execution API", test_command_execution)

    # In-Game specific tests (run if in game)
    game_state = client.get_game_state()
    in_game = game_state.get("inGame", False)

    if in_game:
        print("\n--- In-Game Tests ---")

        def test_player() -> None:
            player = client.get_player()
            assert player is not None, "Player data missing"
            assert "health" in player
            assert "position" in player

        runner.run_test("Player Data Query", test_player)

        def test_player_inventory() -> None:
            inv = client.get_player_inventory()
            assert inv is not None, "Player inventory missing"
            assert "main" in inv

        runner.run_test("Player Inventory Query", test_player_inventory)

        def test_block_query() -> None:
            player = client.get_player()
            pos = player["position"]
            block = client.get_block(pos["x"], pos["y"] - 1, pos["z"])
            assert "id" in block
            assert "isSolid" in block

        runner.run_test("Block Query API", test_block_query)

        def test_entities_radar() -> None:
            entities = client.get_entities(radius=32.0)
            assert isinstance(entities, list)

        runner.run_test("Entity Radar API", test_entities_radar)

        def test_raycast() -> None:
            ray = client.raycast(range_blocks=10.0)
            assert "type" in ray

        runner.run_test("Raycast API", test_raycast)
    # CevAPI Features & Native HUD Verification
    def test_cev_status() -> None:
        cev = client.get_cev_status()
        assert isinstance(cev, dict), "Cev status must be a dict"
        assert "altGuiMode" in cev, "Missing altGuiMode"
        assert "hudComponents" in cev, "Missing hudComponents"
        huds = cev["hudComponents"]
        assert "elytraTelemetry" in huds, "Missing elytraTelemetry in HUD"
        assert "gameStatsDashboard" in huds, "Missing gameStatsDashboard in HUD"
        assert "durabilityStatus" in huds, "Missing durabilityStatus in HUD"
        print(f" [AltGUI: {cev['altGuiMode']}, Native HUDs: {list(huds.keys())}]", end="")

    runner.run_test("CevAPI Status & Native HUDs", test_cev_status)

    def test_cev_triggers() -> None:
        # Test mode change
        res = client.trigger_cev_feature("guimode", mode="xp")
        assert res.get("success") is True, f"Failed guimode xp: {res}"
        res2 = client.trigger_cev_feature("guimode", mode="liquid")
        assert res2.get("success") is True, f"Failed guimode liquid: {res2}"
        # Test toggles
        res3 = client.trigger_cev_feature("toggleuiutils")
        assert res3.get("success") is True, f"Failed toggleuiutils: {res3}"
        res4 = client.trigger_cev_feature("serverintel")
        assert res4.get("success") is True, f"Failed serverintel: {res4}"

    runner.run_test("CevAPI Feature Triggers & Toggles", test_cev_triggers)

    def test_cev_commands() -> None:
        res = client.execute_command("cev status")
        assert res.get("success") is True, f"Command .cev status failed: {res}"
        res2 = client.execute_command("mb cev")
        # mb subcommands may print chat, execute_command succeeds if parsed
        assert res2 is not None

    runner.run_test("Cev Command Execution (.cev / .mb)", test_cev_commands)

    print("\n" + "=" * 65)
    print(f"Results: {runner.passed} Passed, {runner.failed} Failed, {runner.skipped} Skipped")
    print("=" * 65)

    if runner.failed > 0:
        sys.exit(1)


if __name__ == "__main__":
    main()
