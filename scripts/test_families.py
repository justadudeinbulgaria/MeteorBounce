#!/usr/bin/env python3
"""
Interconnect family test harness for Frankenstein / MeteorBounce.

Checks that every engine's implementation of a family actually works in-game, one member at a
time, by measuring an effect:

  killaura   - a NoAI zombie standing behind the player loses health
  autototem  - a totem in the inventory ends up in the offhand
  autoarmor  - armor in the inventory gets equipped
  nofall     - falling 12 blocks in survival costs no health

Run it from scripts/ with the client in a singleplayer world (it joins one if needed). Uses the
test world: it summons zombies, gives/clears items and switches game mode, then restores creative.
"""

import sys
import time

from mc_bridge import MCBridgeClient

WORLD = "New World (1)"
FAMILIES = ("killaura", "autototem", "autoarmor", "nofall")

# Members whose defaults don't express the family's behaviour (Meteor AutoTotem's Smart mode only
# holds a totem near death; Meteor Offhand defaults to crystals and ignores the hotbar). Applied for the test, then restored.
TEST_SETTINGS = {
    "Auto Totem - Meteor": {"mode": "Strict"},
    "Offhand - Meteor": {"item": "Totem", "hotbar": True},
}


def ensure_in_world(c: MCBridgeClient) -> None:
    if c.get_game_state().get("inGame"):
        return
    c.request("POST", "/worlds/join", {"name": WORLD})
    for _ in range(60):
        time.sleep(1)
        if c.get_game_state().get("inGame"):
            time.sleep(3)
            return
    raise RuntimeError("could not join a world")


def prepare_player(c: MCBridgeClient) -> None:
    """Alive, no screen open, in creative, on a small stone platform (survival tests must not start
    mid-air). An open screen stops input-driven modules (Killaura) and inventory modules from acting."""
    if c.get_player().get("actualHealth", 1) <= 0:
        c.player_action("RESPAWN")
        time.sleep(3)
    if c.get_screen().get("open"):
        c.close_screen()
        time.sleep(0.5)
    c.execute_command("/gamemode creative")
    c.execute_command("/fill ~-2 ~-1 ~-2 ~2 ~-1 ~2 minecraft:stone")
    time.sleep(0.5)


def apply_settings(c: MCBridgeClient, member: str, overrides: dict):
    """Applies setting overrides by name; returns a function restoring the previous values."""
    if not overrides:
        return lambda: None
    tree = c.get_module_settings(member)
    previous = {}
    for value in tree["value"]:
        if value["name"] in overrides:
            previous[value["name"]] = value["value"]
            value["value"] = overrides[value["name"]]
    c.set_module_settings(member, tree)

    def restore():
        restored = c.get_module_settings(member)
        for value in restored["value"]:
            if value["name"] in previous:
                value["value"] = previous[value["name"]]
        c.set_module_settings(member, restored)

    return restore


def members_of(c: MCBridgeClient, family_id: str) -> list:
    family = c.get_interconnect_family(family_id)
    if not family:
        return []
    registered = {m["name"] for m in c.get_modules()}
    names = [m["name"] if isinstance(m, dict) else m for m in family.get("members", [])]
    return [n for n in names if n in registered]


def disable_all(c: MCBridgeClient, names: list) -> None:
    for name in names:
        try:
            c.disable_module(name)
        except Exception:
            pass


def position(c: MCBridgeClient) -> dict:
    return c.get_player()["position"]


def zombie_health(c: MCBridgeClient):
    for e in c.get_entities(radius=40):
        if "zombie" in str(e.get("type", "")):
            return e.get("health")
    return None


def test_killaura(c: MCBridgeClient, member: str) -> tuple:
    c.execute_command("/gamemode creative")
    p = position(c)
    c.execute_command("/kill @e[type=zombie]")
    time.sleep(0.5)
    c.spawn_entity("minecraft:zombie", p["x"] + 2, p["y"], p["z"], "{NoAI:1b}")
    time.sleep(1)
    c.look_at(p["x"] - 5, p["y"], p["z"])  # target is behind the player
    before = zombie_health(c)
    c.enable_module(member)
    time.sleep(4)
    after = zombie_health(c)
    c.disable_module(member)
    c.execute_command("/kill @e[type=zombie]")
    ok = before is not None and (after is None or after < before)
    return ok, f"zombie {before} -> {after if after is not None else 'dead'}"


def test_autototem(c: MCBridgeClient, member: str) -> tuple:
    c.execute_command("/gamemode survival")
    c.execute_command("/clear @s minecraft:totem_of_undying")
    c.execute_command("/give @s minecraft:totem_of_undying 1")
    time.sleep(1)
    c.enable_module(member)
    time.sleep(3)
    offhand = str(c.get_player().get("offHandStack", "")).lower()
    c.disable_module(member)
    c.execute_command("/clear @s minecraft:totem_of_undying")
    c.execute_command("/gamemode creative")
    return "totem" in offhand, f"offhand: {offhand[:60] or 'empty'}"


def test_autoarmor(c: MCBridgeClient, member: str) -> tuple:
    c.execute_command("/gamemode survival")
    for slot in ("head", "chest", "legs", "feet"):
        c.execute_command(f"/item replace entity @s armor.{slot} with minecraft:air")
    c.execute_command("/give @s minecraft:iron_chestplate 1")
    time.sleep(1)
    before = c.get_player().get("armor", 0)
    c.enable_module(member)
    time.sleep(3)
    after = c.get_player().get("armor", 0)
    c.disable_module(member)
    c.execute_command("/clear @s minecraft:iron_chestplate")
    c.execute_command("/gamemode creative")
    return after > before, f"armor {before} -> {after}"


def test_nofall(c: MCBridgeClient, member: str) -> tuple:
    c.execute_command("/gamemode survival")
    c.execute_command("/effect clear @s")
    c.execute_command("/effect give @s minecraft:instant_health 1 10")
    time.sleep(1)
    p = position(c)
    c.enable_module(member)
    time.sleep(0.5)
    before = c.get_player()["actualHealth"]
    c.set_position(p["x"], p["y"] + 12, p["z"])
    time.sleep(3)
    after = c.get_player()["actualHealth"]
    c.disable_module(member)
    c.execute_command("/gamemode creative")
    return after >= before, f"health {before:.1f} -> {after:.1f}"


TESTS = {
    "killaura": test_killaura,
    "autototem": test_autototem,
    "autoarmor": test_autoarmor,
    "nofall": test_nofall,
}


def main() -> int:
    c = MCBridgeClient.auto_detect()
    ensure_in_world(c)

    results = []
    for family in FAMILIES:
        members = members_of(c, family)
        disable_all(c, members)
        for member in members:
            prepare_player(c)
            restore = apply_settings(c, member, TEST_SETTINGS.get(member, {}))
            try:
                ok, detail = TESTS[family](c, member)
            except Exception as e:  # keep going: one broken member must not hide the others
                ok, detail = False, f"error: {e}"
            finally:
                restore()
            disable_all(c, members)
            results.append((family, member, ok, detail))
            print(f"[{'PASS' if ok else 'FAIL'}] {family:<10} {member:<24} {detail}", flush=True)

    prepare_player(c)
    status = c.get_bridge_status()
    quarantined = status.get("smart", {}).get("quarantined", {})
    failures = {k: v[2] for k, v in status.get("wurst", {}).get("events", {}).items() if v[2]}

    passed = sum(1 for r in results if r[2])
    print(f"\n{passed}/{len(results)} family members passed")
    if quarantined:
        print("Quarantined by EngineGuard:", quarantined)
    if failures:
        print("Wurst event failures:", failures)
    return 0 if passed == len(results) and not quarantined else 1


if __name__ == "__main__":
    sys.exit(main())
