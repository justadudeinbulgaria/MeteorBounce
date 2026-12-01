#!/usr/bin/env python3
"""In-game HUD checks: persistence of native cards, the web overlay, defaults and layout.

Run with the client in a singleplayer world (./launch_test.sh). Prints [PASS]/[FAIL] lines and a
summary; exits non-zero when a check fails.
"""
import sys
import time

from mc_bridge import MCBridgeClient

NATIVE_CARDS = [
    "Minimap", "MeteorBounce Status", "Target HUD", "Network & FPS Graph", "Unified Active Modules",
    "Anti-Cheat Diagnostics", "Elytra Flight Telemetry", "Game Stats Dashboard",
    "Equipment Durability Status", "Consumed Memory", "Frame Time & 1% Low", "Server TPS & Network",
    "Dear ImGui Debug Overlay", "Baritone", "Performance", "Automation Simulation",
]

results = []


def check(name, ok, detail=""):
    results.append(ok)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""))


def wait_for(predicate, timeout=5.0, step=0.25):
    end = time.time() + timeout
    while time.time() < end:
        value = predicate()
        if value:
            return value
        time.sleep(step)
    return predicate()


def settings_tree(client, module):
    return client.get_module_settings(module)


def find_group(tree, name):
    for value in tree.get("value", []):
        if value.get("name") == name:
            return value
    return None


def test_persistence(client):
    """Every native card is part of the HUD module's settings, so it is saved and restored."""
    tree = settings_tree(client, "HUD")
    group = find_group(tree, "AdditionalComponents") or {}
    names = {v.get("name") for v in group.get("value", [])}
    missing = [card for card in NATIVE_CARDS if card not in names]
    check("every native card is saved with the HUD module", not missing, f"missing {missing}" if missing else "")


def overlay_visible(client):
    return client.get_bridge_status().get("ui", {}).get("hudOverlayVisible")


def test_overlay_on_enable(client):
    """Turning the HUD on while in a world shows the web HUD without a screen change."""
    client.disable_module("HUD")
    time.sleep(1)
    client.enable_module("HUD")
    visible = wait_for(lambda: overlay_visible(client), timeout=4)
    check("enabling the HUD in a world shows the web HUD", visible is True, f"hudOverlayVisible={visible}")


def native_component(client, name):
    return next(c for c in client.request("GET", "/components/native") if c["name"] == name)


def test_reset_layout(client):
    """Reset layout puts a moved card back to its default place."""
    card = native_component(client, "Performance")
    default = dict(card["settings"]["alignment"])
    moved = dict(default, horizontalOffset=default["horizontalOffset"] + 300, verticalOffset=default["verticalOffset"] + 200)
    client.request("POST", f"/components/{card['id']}/alignment", body=moved)
    after_move = native_component(client, "Performance")["settings"]["alignment"]
    client.request("POST", "/components/reset-layout")
    after_reset = native_component(client, "Performance")["settings"]["alignment"]
    check("reset layout restores a moved card",
          after_move["horizontalOffset"] == moved["horizontalOffset"] and after_reset == default,
          f"moved={after_move} reset={after_reset} default={default}")


def set_cards(client, names, state):
    client.set_module_settings("HUD", {"name": "HUD", "value": [{"name": "AdditionalComponents", "value": [
        {"name": n, "value": [{"name": "Enabled", "value": state}]} for n in names]}]})


def test_editor_sees_stacked_positions(client):
    """The HUD editor gets where auto-stack draws a card, not just its stored spot."""
    client.request("POST", "/components/reset-layout")
    set_cards(client, ["Performance", "Consumed Memory"], True)
    time.sleep(1.5)
    perf = native_component(client, "Performance")
    memory = native_component(client, "Consumed Memory")
    stored = memory["settings"]["alignment"]["verticalOffset"]
    placed = (memory.get("placedAlignment") or {}).get("verticalOffset")
    perf_bottom = perf["settings"]["alignment"]["verticalOffset"] + perf["height"]
    set_cards(client, ["Consumed Memory"], False)
    check("the editor gets the stacked position of a card", placed is not None and placed >= perf_bottom,
          f"stored={stored} placed={placed} performance ends at {perf_bottom}")


def main():
    client = MCBridgeClient.auto_detect().wait_until_ready()
    tests = [test_persistence, test_overlay_on_enable, test_reset_layout, test_editor_sees_stacked_positions]
    only = sys.argv[1:]
    for test in tests:
        if only and test.__name__ not in only:
            continue
        try:
            test(client)
        except Exception as e:  # a crashed check counts as a failure
            check(test.__name__, False, repr(e))
    print(f"{sum(results)}/{len(results)} checks passed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
