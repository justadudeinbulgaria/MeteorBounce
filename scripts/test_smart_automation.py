#!/usr/bin/env python3
"""
Live In-Game Verification Suite for Smart Automation (master switch, Unsafe, pause, action feed).

Every check starts from the master off with SmartUtility, SmartProfiles and SmartVisuals disabled,
and puts back the switches, modules and settings it changed.

- Check 1: REST state. GET /smart/automation shows the master off, the 12 features in registry
           order, the right risks, and an action list. A PUT that names an unknown feature answers
           400 and applies nothing from the same body. With the master off exactly the unsafe
           features are `locked`: a PUT that switches one on answers 400 and applies nothing.
- Check 2: Master off is today. With SmartUtility disabled, mining stone leaves the selected slot
           alone and reports nothing; with SmartUtility enabled the slot goes to the pickaxe, and
           still nothing is reported.
- Check 3: Master on, the situation toggles AutoTool. SmartUtility stays disabled: AutoTool waits
           while idle, engages while mining (slot, ACTIVE, MINING) and withdraws afterwards.
- Check 4: Unsafe is refused. AutoFish and SmartTravel report BLOCKED_UNSAFE without AllowUnsafe,
           a 300 block goto with an elytra and rockets stays a ground GOTO and reports no
           SmartTravel action; with AllowUnsafe on both leave BLOCKED_UNSAFE. The unsafe features
           are switched on in the body that turns the master on (nothing is locked then); back
           with the master off they stay on, are locked, and can still be switched off.
- Check 5: Pause blocks actions, not Baritone. Paused action features report PAUSED, alerts do
           not, AutoTool does nothing, a goto started before the pause keeps running unpaused;
           after the pause AutoTool switches again.
- Check 6: Profiles under pause and Unsafe. Sprint comes on, flaggable Speed waits for AllowUnsafe
           (heldBack), pause turns both off, a hand toggle during the pause keeps Sprint the
           user's, master off releases Speed.
- Check 7: Feed entries. An `AutoTool → ` entry and `Profile Idle: enabled Sprint` are listed, ten
           more tool switches coalesce into the same entry, the list never exceeds 20.
- Check 8: Keybind scan and card. The pause bind sharing a key with Sprint shows up in
           /bridge/status smart.keybindConflicts; /bridge/cev hudComponents has the key `smart`.

Run with client running:
    python3 scripts/test_smart_automation.py [1..8]
"""

from __future__ import annotations

import argparse
import copy
import math
import re
import sys
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Callable, Dict, Iterator, List, Optional, Set, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient
from test_smart_baritone import WORLD, arena, command, disable_interfering, ensure_in_world, status

SMART_PATH = "/smart/automation"
UNSAFE_IDS = {"autoFish", "smartTravel", "lavaWalkLink", "noFallLink"}
FEATURE_IDS = [
    "autoTool", "safeWalk", "fastPlace", "autoFish", "holeAlert", "totemOnDanger", "dangerAlerts",
    "activityProfiles", "smartTravel", "lavaWalkLink", "noFallLink", "smartVisuals",
]
HELPER_MODULES = ("SmartUtility", "SmartProfiles", "SmartVisuals")
PROFILE_MODULES = ("Sprint", "Speed")
# Base names that share a module family with a profile module. Toggling "Sprint" by hand switches its
# enabled siblings off while the family's Multi-Deploy is off ("AutoSprint - Wurst" is one of them).
FAMILY_BASES = {"sprint": {"sprint", "autosprint"}}
ENGINE_SUFFIXES = (" - Meteor", " - Wurst")
PROFILE_ENTRY = "Profile Idle: enabled Sprint"
AUTO_TOOL_PREFIX = "AutoTool → "
PAUSE_BINDING = "SmartAutomation: PauseAutomation"
SHARED_KEY = "key.keyboard.f9"
FEED_LIMIT = 20

HAND_SLOT = 0
PICK_SLOT = 3
PICKAXE = "minecraft:wooden_pickaxe"
STONE = "minecraft:stone"
AIR = "minecraft:air"

Block = Tuple[int, int, int]
results: List[Tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str = "") -> bool:
    """Records and prints a single verification assertion."""
    results.append((name, bool(ok), str(detail)))
    status_tag = "PASS" if ok else "FAIL"
    detail_str = f": {detail}" if detail else ""
    print(f"[{status_tag}] {name}{detail_str}")
    return bool(ok)


# =============================================================================
# Smart Automation REST helpers
# =============================================================================

def smart(c: MCBridgeClient) -> Dict[str, Any]:
    """Reads the Smart Automation state (GET /smart/automation)."""
    return c.request("GET", SMART_PATH) or {}


def put_smart(c: MCBridgeClient, **fields: Any) -> Dict[str, Any]:
    """Updates Smart Automation (PUT /smart/automation) and returns the new state. Raises on a refusal."""
    return c.request("PUT", SMART_PATH, fields) or {}


def put_smart_answer(c: MCBridgeClient, body: Dict[str, Any]) -> Tuple[int, str]:
    """Sends a PUT that may be refused; returns its HTTP status code (200 when applied) and the refusal text."""
    try:
        c.request("PUT", SMART_PATH, body)
        return 200, ""
    except RuntimeError as exc:
        match = re.search(r"\[(\d{3})\b", str(exc))
        if not match:
            raise
        return int(match.group(1)), str(exc)


def put_smart_code(c: MCBridgeClient, body: Dict[str, Any]) -> int:
    """Sends a PUT that may be refused and returns its HTTP status code (200 when it was applied)."""
    return put_smart_answer(c, body)[0]


def locked_ids(view: Dict[str, Any]) -> Set[str]:
    """Ids of the rows the client reports as locked."""
    return {row.get("id") for row in view.get("features") or [] if row.get("locked") is True}


def restore_switches(c: MCBridgeClient, before: Dict[str, Any]) -> None:
    """
    Puts AllowUnsafe, ShowActions and every feature switch back, and leaves the master off. With the
    master off the client refuses to switch an unsafe feature on, so when one has to come back on the
    update turns the master on in the same body, paused so that nothing acts, and off again after it.
    """
    wanted = {row["id"]: bool(row["enabled"]) for row in before.get("features") or []}
    put_smart(c, master=False)
    now = {row["id"]: bool(row["enabled"]) for row in smart(c).get("features") or []}
    relock = any(on and not now.get(fid) for fid, on in wanted.items() if fid in UNSAFE_IDS)
    switches: Dict[str, Any] = {
        "allowUnsafe": bool(before.get("allowUnsafe")),
        "showActions": bool(before.get("showActions")),
        "features": wanted,
    }
    if relock:
        put_smart(c, master=True, paused=True, **switches)
        put_smart(c, master=False)
    else:
        put_smart(c, **switches)


def feature(view: Dict[str, Any], feature_id: str) -> Dict[str, Any]:
    """The feature row with this id, or an empty dict."""
    for row in view.get("features") or []:
        if row.get("id") == feature_id:
            return row
    return {}


def state_of(view: Dict[str, Any], feature_id: str) -> Optional[str]:
    return feature(view, feature_id).get("state")


def action_seqs(view: Dict[str, Any], feature_id: Optional[str] = None) -> Set[int]:
    """Sequence numbers in the feed, of one feature or of all. A coalesced repeat adds none."""
    return {
        a.get("seq") for a in view.get("actions") or []
        if feature_id is None or a.get("feature") == feature_id
    }


def new_actions(before: Dict[str, Any], after: Dict[str, Any], feature_id: Optional[str] = None) -> List[str]:
    """Texts of the feed entries that were added between two views."""
    known = action_seqs(before)
    return [
        f"{a.get('feature')}: {a.get('text')}" for a in after.get("actions") or []
        if a.get("seq") not in known and (feature_id is None or a.get("feature") == feature_id)
    ]


# =============================================================================
# Module, setting and polling helpers
# =============================================================================

def wait_until(predicate: Callable[[], Any], timeout: float = 3.0, interval: float = 0.1) -> bool:
    """Polls until the predicate is truthy or the timeout expires."""
    deadline = time.time() + timeout
    while True:
        if predicate():
            return True
        if time.time() >= deadline:
            return False
        time.sleep(interval)


def enabled(c: MCBridgeClient, module: str) -> bool:
    return bool((c.get_module(module) or {}).get("enabled"))


def set_enabled(c: MCBridgeClient, module: str, on: bool) -> None:
    if enabled(c, module) != on:
        if on:
            c.enable_module(module)
        else:
            c.disable_module(module)


def base_name(module: str) -> str:
    """The module name without its engine suffix, letters and digits only, lower case."""
    for suffix in ENGINE_SUFFIXES:
        if module.endswith(suffix):
            module = module[: -len(suffix)]
            break
    return re.sub(r"[^A-Za-z0-9]", "", module).lower()


def family_states(c: MCBridgeClient, *modules: str) -> Dict[str, bool]:
    """
    The enabled state of every registered module that shares a base name (or a family, see
    FAMILY_BASES) with one of `modules`: "Sprint" also covers "Sprint - Meteor", "Sprint - Wurst"
    and "AutoSprint - Wurst".
    """
    bases: Set[str] = set()
    for name in modules:
        base = base_name(name)
        bases |= FAMILY_BASES.get(base, {base})
    if not bases:
        return {}
    return {
        str(row.get("name")): bool(row.get("enabled"))
        for row in c.get_modules() or []
        if row.get("name") and base_name(str(row.get("name"))) in bases
    }


def setting_node(tree: Any, name: str) -> Optional[Dict[str, Any]]:
    """Finds the setting with this name in a module settings tree, whatever type its value has."""
    if isinstance(tree, list):
        for item in tree:
            found = setting_node(item, name)
            if found is not None:
                return found
        return None
    if isinstance(tree, dict):
        if tree.get("name") == name and "value" in tree:
            return tree
        return setting_node(tree.get("value"), name)
    return None


def read_setting(c: MCBridgeClient, module: str, name: str) -> Any:
    """A copy of the setting's current value. Raises when the module has no such setting."""
    node = setting_node(c.get_module_settings(module), name)
    if node is None:
        raise RuntimeError(f"Module {module} has no setting {name}")
    return copy.deepcopy(node["value"])


def write_setting(c: MCBridgeClient, module: str, name: str, value: Any) -> None:
    tree = c.get_module_settings(module)
    node = setting_node(tree, name)
    if node is None:
        raise RuntimeError(f"Module {module} has no setting {name}")
    node["value"] = value
    c.set_module_settings(module, tree)


@contextmanager
def setting(c: MCBridgeClient, module: str, name: str, value: Any) -> Iterator[Any]:
    """Sets a module setting for the block and puts the old value back afterwards."""
    old = read_setting(c, module, name)
    write_setting(c, module, name, value)
    try:
        yield old
    finally:
        try:
            write_setting(c, module, name, old)
        except Exception as exc:
            print(f"[-] Could not restore {module}.{name}: {exc}")


@contextmanager
def restoring(c: MCBridgeClient, *modules: str) -> Iterator[Dict[str, Any]]:
    """
    Remembers the Smart Automation switches and the enabled state of the helper modules (and of any
    extra modules named, together with the engine variants and family siblings of those), and puts
    all of it back after the block. Yields the state it remembered.
    """
    before = smart(c)
    module_states = family_states(c, *modules)
    module_states.update({name: enabled(c, name) for name in HELPER_MODULES + tuple(modules)})
    try:
        yield before
    finally:
        try:
            # Master off first: the profiles release the modules they own before those are restored
            restore_switches(c, before)
            # Off before on: switching a module on by hand can switch its family siblings off
            for name, on in sorted(module_states.items(), key=lambda item: item[1]):
                set_enabled(c, name, on)
            if before.get("master"):
                put_smart(c, master=True)
        except Exception as exc:
            print(f"[-] Could not restore the Smart Automation state: {exc}")


def baseline(c: MCBridgeClient, **features: bool) -> Dict[str, Any]:
    """
    The state every check starts from: master off, Unsafe off, helper modules disabled. [features]
    may switch safe features on or any feature off; an unsafe one cannot be switched on here.
    """
    command(c, "stop")
    put_smart(c, master=False)
    for name in HELPER_MODULES:
        set_enabled(c, name, False)
    return put_smart(c, allowUnsafe=False, features=features)


def wait_activity(c: MCBridgeClient, activity: str, timeout: float = 5.0) -> bool:
    return wait_until(lambda: smart(c).get("activity") == activity, timeout, 0.2)


# =============================================================================
# Mining helpers
# =============================================================================

def selected_slot(c: MCBridgeClient) -> int:
    return int((c.get_player() or {}).get("selectedSlot", -1))


def mining_kit(c: MCBridgeClient) -> bool:
    """Survival, an empty hand selected and a pickaxe in another hotbar slot. True when it is in place."""
    c.execute_command("/clear @s")
    c.execute_command(f"/item replace entity @s hotbar.{PICK_SLOT} with {PICKAXE}")
    c.execute_command("/gamemode survival")
    time.sleep(0.8)
    c.select_hotbar_slot(HAND_SLOT)
    time.sleep(0.2)
    hotbar = ((c.get_player_inventory() or {}).get("main") or [])[:9]
    held = [str(stack.get("identifier")) for stack in hotbar]
    in_place = len(held) == 9 and held[PICK_SLOT] == PICKAXE and selected_slot(c) == HAND_SLOT
    return check(
        "pickaxe is in another hotbar slot than the selected one",
        in_place,
        f"selected={selected_slot(c)} hotbar={held}",
    )


def stone_target(c: MCBridgeClient) -> Block:
    """Puts a stone block two blocks ahead (+X) at head height and aims the crosshair at it."""
    pos = (c.get_player() or {}).get("position") or {}
    target = (int(math.floor(pos["x"])) + 2, int(math.floor(pos["y"])) + 1, int(math.floor(pos["z"])))
    c.set_block(target[0], target[1], target[2], STONE)
    time.sleep(0.4)
    c.look_at(target[0] + 0.5, target[1] + 0.5, target[2] + 0.5)
    time.sleep(0.2)
    return target


def remove_target(c: MCBridgeClient, target: Optional[Block]) -> None:
    if target is not None:
        try:
            c.set_block(target[0], target[1], target[2], AIR)
        except Exception as exc:
            print(f"[-] Could not remove the stone at {target}: {exc}")


def mine(c: MCBridgeClient, target: Block, seconds: float, probe: Optional[Callable[[], Any]] = None) -> Any:
    """
    Keeps breaking the stone at `target` for up to `seconds` (the bridge mines one step per call).
    A block that broke is put back, so mining goes on. Stops early when `probe` returns a truthy
    value and returns that value; otherwise returns the last probe result (None without a probe).
    """
    deadline = time.time() + seconds
    step = 0
    seen: Any = None
    while time.time() < deadline:
        c.break_block(target[0], target[1], target[2])
        step += 1
        if step % 5 == 0 and (c.get_block(target[0], target[1], target[2]) or {}).get("id") == AIR:
            c.set_block(target[0], target[1], target[2], STONE)
        if probe is not None:
            seen = probe()
            if seen:
                return seen
        time.sleep(0.03)
    return seen


def mine_until_slot(c: MCBridgeClient, target: Block, slot: int, seconds: float = 1.0) -> Tuple[bool, float]:
    """Mines until the selected slot is `slot`. Returns whether it got there, and after how long."""
    started = time.time()
    reached = bool(mine(c, target, seconds, lambda: selected_slot(c) == slot))
    return reached, time.time() - started


def mine_expecting_no_switch(c: MCBridgeClient, target: Block, seconds: float = 1.5) -> Optional[int]:
    """Mines for `seconds`. Returns None when the slot never left the hand slot, else the slot seen."""
    def moved() -> Optional[Tuple[int]]:
        slot = selected_slot(c)
        return (slot,) if slot != HAND_SLOT else None

    seen = mine(c, target, seconds, moved)
    return seen[0] if seen else None


# =============================================================================
# Check 1: REST state
# =============================================================================

def test_check1_rest_state(c: MCBridgeClient) -> None:
    """GET shows the registry; a PUT with an unknown feature id or a locked feature is refused whole."""
    print("\n--- Check 1: REST state ---")
    with restoring(c):
        baseline(c, autoFish=False, smartTravel=False)
        view = smart(c)
        check("master is off", view.get("master") is False, f"master={view.get('master')}")

        ids = [row.get("id") for row in view.get("features") or []]
        check("12 features in registry order", ids == FEATURE_IDS, f"ids={ids}")
        check("actions is a list", isinstance(view.get("actions"), list), f"type={type(view.get('actions')).__name__}")
        check(
            "autoFish risks a flag and smartTravel risks health",
            feature(view, "autoFish").get("risk") == "FLAG" and feature(view, "smartTravel").get("risk") == "HURT",
            f"autoFish={feature(view, 'autoFish').get('risk')} smartTravel={feature(view, 'smartTravel').get('risk')}",
        )

        code = put_smart_code(c, {"allowUnsafe": True, "features": {"autoFish": True, "nope": True}})
        check("a PUT naming an unknown feature answers 400", code == 400, f"status={code}")

        after = smart(c)
        check(
            "nothing from the refused PUT was applied",
            after.get("allowUnsafe") is False and feature(after, "autoFish").get("enabled") is False,
            f"allowUnsafe={after.get('allowUnsafe')} autoFish.enabled={feature(after, 'autoFish').get('enabled')}",
        )

        check(
            "master off: exactly the unsafe features are locked",
            locked_ids(after) == UNSAFE_IDS,
            f"locked={sorted(locked_ids(after))}",
        )
        show = bool(after.get("showActions"))
        code, text = put_smart_answer(c, {"showActions": not show, "features": {"autoTool": False, "autoFish": True}})
        check(
            "master off: a PUT switching an unsafe feature on answers 400 and names it",
            code == 400 and "autoFish" in text and "master" in text,
            f"status={code} answer={text.splitlines()[-1] if text else ''}",
        )
        refused = smart(c)
        check(
            "nothing from the locked PUT was applied",
            refused.get("showActions") is show
            and feature(refused, "autoFish").get("enabled") is False
            and feature(refused, "autoTool").get("enabled") is feature(after, "autoTool").get("enabled"),
            f"showActions={refused.get('showActions')} autoFish.enabled={feature(refused, 'autoFish').get('enabled')} "
            f"autoTool.enabled={feature(refused, 'autoTool').get('enabled')}",
        )
        code = put_smart_code(c, {"master": False, "features": {"smartTravel": True}})
        check("master off in the same body does not open the lock (400)", code == 400, f"status={code}")


# =============================================================================
# Check 2: Master off is today
# =============================================================================

def test_check2_master_off_is_today(c: MCBridgeClient) -> None:
    """With the master off AutoTool follows SmartUtility alone, and nothing is reported."""
    print("\n--- Check 2: Master off is today ---")
    target: Optional[Block] = None
    with restoring(c):
        try:
            baseline(c, autoTool=True)
            arena(c, length=10)
            if not mining_kit(c):
                return
            target = stone_target(c)
            before = smart(c)

            moved_to = mine_expecting_no_switch(c, target)
            check(
                "master off, SmartUtility disabled: mining leaves the selected slot alone",
                moved_to is None,
                f"slot={selected_slot(c)}" if moved_to is None else f"slot went to {moved_to}",
            )
            added = new_actions(before, smart(c))
            check("master off, SmartUtility disabled: nothing is reported", not added, f"new={added}")

            c.enable_module("SmartUtility")
            time.sleep(0.3)
            reached, took = mine_until_slot(c, target, PICK_SLOT)
            check(
                "master off, SmartUtility enabled: the slot switches to the pickaxe",
                reached,
                f"slot={selected_slot(c)} after {took:.2f}s",
            )
            added = new_actions(before, smart(c))
            check("master off, SmartUtility enabled: still nothing is reported", not added, f"new={added}")

            # Disabled while the mining goes on: the tick handler holds the pickaxe for as long as
            # the block is attacked, so only the disable itself can give the slot back here
            disabled_at: List[float] = []

            def given_back() -> Optional[Tuple[float]]:
                slot = selected_slot(c)
                if not disabled_at:
                    if slot == PICK_SLOT:
                        c.disable_module("SmartUtility")
                        disabled_at.append(time.time())
                    return None
                return (time.time() - disabled_at[0],) if slot == HAND_SLOT else None

            given = mine(c, target, 2.0, given_back)
            check(
                "disabling SmartUtility while still mining gives the slot back",
                bool(given),
                f"slot={selected_slot(c)} after {given[0]:.2f}s" if given
                else f"slot={selected_slot(c)} SmartUtility disabled={bool(disabled_at)}",
            )
        finally:
            remove_target(c, target)


# =============================================================================
# Check 3: Master on, the situation toggles AutoTool
# =============================================================================

def test_check3_situation_toggles_autotool(c: MCBridgeClient) -> None:
    """SmartUtility disabled, master on: AutoTool waits while idle and engages while mining."""
    print("\n--- Check 3: Master on, the situation toggles AutoTool ---")
    target: Optional[Block] = None
    with restoring(c):
        try:
            baseline(c, autoTool=True)
            arena(c, length=10)
            if not mining_kit(c):
                return
            target = stone_target(c)
            wait_activity(c, "IDLE")

            put_smart(c, master=True)
            time.sleep(0.3)
            view = smart(c)
            check(
                "AutoTool waits while idle",
                state_of(view, "autoTool") == "WAITING" and not enabled(c, "SmartUtility"),
                f"state={state_of(view, 'autoTool')} activity={view.get('activity')} "
                f"SmartUtility.enabled={enabled(c, 'SmartUtility')}",
            )

            reached, took = mine_until_slot(c, target, PICK_SLOT)
            check("mining selects the pickaxe within 1 s", reached, f"slot={selected_slot(c)} after {took:.2f}s")

            def engaged() -> Optional[Dict[str, Any]]:
                now = smart(c)
                return now if state_of(now, "autoTool") == "ACTIVE" and now.get("activity") == "MINING" else None

            view = mine(c, target, 1.0, engaged) or smart(c)
            check(
                "AutoTool is ACTIVE and the activity is MINING while mining",
                state_of(view, "autoTool") == "ACTIVE" and view.get("activity") == "MINING",
                f"state={state_of(view, 'autoTool')} activity={view.get('activity')}",
            )

            stopped = time.time()
            withdrawn = wait_until(
                lambda: selected_slot(c) == HAND_SLOT and state_of(smart(c), "autoTool") == "WAITING", 4.0
            )
            view = smart(c)
            check(
                "after mining the slot is restored and AutoTool waits again within 4 s",
                withdrawn,
                f"slot={selected_slot(c)} state={state_of(view, 'autoTool')} activity={view.get('activity')} "
                f"after {time.time() - stopped:.2f}s",
            )
        finally:
            remove_target(c, target)


# =============================================================================
# Check 4: Unsafe is refused
# =============================================================================

def test_check4_unsafe_is_refused(c: MCBridgeClient) -> None:
    """Without AllowUnsafe, AutoFish and SmartTravel are refused and a long goto stays on the ground."""
    print("\n--- Check 4: Unsafe is refused ---")
    with restoring(c):
        try:
            baseline(c)
            p = arena(c, length=40)
            c.execute_command("/clear @s")
            c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
            c.execute_command("/give @s minecraft:firework_rocket 64")
            c.execute_command("/gamemode survival")
            time.sleep(1.0)

            # One body turns the master on and the unsafe features on: allowed, the gate applies from here
            code = put_smart_code(
                c, {"master": True, "allowUnsafe": False, "features": {"autoFish": True, "smartTravel": True}}
            )
            view = smart(c)
            check(
                "master and unsafe features switched on in one PUT: accepted, nothing is locked",
                code == 200 and feature(view, "autoFish").get("enabled") is True
                and feature(view, "smartTravel").get("enabled") is True and not locked_ids(view),
                f"status={code} autoFish.enabled={feature(view, 'autoFish').get('enabled')} "
                f"locked={sorted(locked_ids(view))}",
            )
            check(
                "AutoFish and SmartTravel report BLOCKED_UNSAFE without AllowUnsafe",
                state_of(view, "autoFish") == "BLOCKED_UNSAFE" and state_of(view, "smartTravel") == "BLOCKED_UNSAFE",
                f"autoFish={state_of(view, 'autoFish')} smartTravel={state_of(view, 'smartTravel')}",
            )

            goal = (int(math.floor(p["x"])) + 300, int(math.floor(p["y"])), int(math.floor(p["z"])))
            res = command(c, f"goto {goal[0]} {goal[1]} {goal[2]}")
            check("goto 300 blocks away accepted", res.get("success") is True, res.get("error") or "")

            seen: List[str] = []

            def sample() -> bool:
                seen.append(str(status(c).get("process")))
                return False

            wait_until(lambda: status(c).get("process") in ("GOTO", "ELYTRA"), 10.0, 0.2)
            wait_until(sample, 3.0, 0.25)
            processes = sorted(set(seen))
            check(
                "the goto walks (process GOTO) and never becomes an elytra flight",
                "GOTO" in processes and "ELYTRA" not in processes,
                f"processes seen over 3 s: {processes}",
            )
            added = new_actions(view, smart(c), "smartTravel")
            check("no smartTravel action is reported", not added, f"new={added}")

            command(c, "stop")
            wait_until(lambda: status(c).get("process") == "IDLE", 10.0, 0.25)

            view = put_smart(c, allowUnsafe=True)
            check(
                "with AllowUnsafe on both leave BLOCKED_UNSAFE",
                state_of(view, "autoFish") not in (None, "BLOCKED_UNSAFE")
                and state_of(view, "smartTravel") not in (None, "BLOCKED_UNSAFE"),
                f"autoFish={state_of(view, 'autoFish')} smartTravel={state_of(view, 'smartTravel')}",
            )

            view = put_smart(c, master=False, allowUnsafe=False)
            check(
                "master off again: AutoFish stays on and is locked",
                feature(view, "autoFish").get("enabled") is True and locked_ids(view) == UNSAFE_IDS,
                f"autoFish.enabled={feature(view, 'autoFish').get('enabled')} locked={sorted(locked_ids(view))}",
            )
            code = put_smart_code(c, {"features": {"autoFish": False, "smartTravel": False}})
            view = smart(c)
            check(
                "master off: a locked feature that is on can be switched off",
                code == 200 and feature(view, "autoFish").get("enabled") is False
                and feature(view, "smartTravel").get("enabled") is False,
                f"status={code} autoFish.enabled={feature(view, 'autoFish').get('enabled')}",
            )
            code = put_smart_code(c, {"features": {"autoFish": True}})
            check("master off: switching it back on answers 400", code == 400, f"status={code}")
        finally:
            command(c, "stop")
            c.execute_command("/clear @s")


# =============================================================================
# Check 5: Pause blocks actions, not Baritone
# =============================================================================

def paused_states_ok(view: Dict[str, Any]) -> Tuple[bool, str]:
    """
    Every enabled action feature must be held by the pause. A feature that carries a risk reports
    BLOCKED_UNSAFE instead while AllowUnsafe is off, because the gate names that block first.
    """
    wrong: List[str] = []
    counted = 0
    for row in view.get("features") or []:
        if row.get("kind") != "ACTION" or not row.get("enabled"):
            continue
        counted += 1
        blocked_unsafe = row.get("risk") != "SAFE" and not view.get("allowUnsafe")
        expected = "BLOCKED_UNSAFE" if blocked_unsafe else "PAUSED"
        if row.get("state") != expected:
            wrong.append(f"{row.get('id')}={row.get('state')} (expected {expected})")
    return counted > 0 and not wrong, f"{counted} enabled action features, wrong={wrong}"


def test_check5_pause_blocks_actions_not_baritone(c: MCBridgeClient) -> None:
    """The pause holds back smart actions; a running Baritone task is neither paused nor stopped."""
    print("\n--- Check 5: Pause blocks actions, not Baritone ---")
    target: Optional[Block] = None
    with restoring(c):
        try:
            baseline(c, autoTool=True, dangerAlerts=True)
            p = arena(c, length=40)
            if not mining_kit(c):
                return
            put_smart(c, master=True)

            goal_x = int(math.floor(p["x"])) + 35
            res = command(c, f"goto {goal_x} {int(math.floor(p['y']))} {int(math.floor(p['z']))}")
            check("short goto accepted", res.get("success") is True, res.get("error") or "")
            started = wait_until(lambda: status(c).get("process") == "GOTO", 10.0, 0.2)
            check("the goto is running before the pause", started, f"process={status(c).get('process')}")

            view = put_smart(c, paused=True)
            x_at_pause = ((c.get_player() or {}).get("position") or {}).get("x", 0.0)
            check("the pause is on", view.get("paused") is True, f"paused={view.get('paused')}")
            ok, detail = paused_states_ok(view)
            check("every enabled action feature is held by the pause", ok, detail)
            check(
                "dangerAlerts is not paused",
                state_of(view, "dangerAlerts") in ("ACTIVE", "WAITING"),
                f"dangerAlerts={state_of(view, 'dangerAlerts')}",
            )

            time.sleep(1.0)
            s = status(c)
            x_later = ((c.get_player() or {}).get("position") or {}).get("x", 0.0)
            check(
                "the goto started before the pause keeps running with an empty pausedBy",
                s.get("process") == "GOTO" and not s.get("pausedBy") and x_later - x_at_pause > 1.0,
                f"process={s.get('process')} pausedBy={s.get('pausedBy')} walked {x_later - x_at_pause:.2f}m in 1 s",
            )

            command(c, "stop")
            wait_until(lambda: status(c).get("process") == "IDLE", 10.0, 0.25)
            time.sleep(0.5)
            c.select_hotbar_slot(HAND_SLOT)
            target = stone_target(c)
            before = smart(c)
            check("still paused after the goto was stopped", before.get("paused") is True, f"paused={before.get('paused')}")

            moved_to = mine_expecting_no_switch(c, target)
            check(
                "paused: mining leaves the selected slot alone",
                moved_to is None,
                f"slot={selected_slot(c)}" if moved_to is None else f"slot went to {moved_to}",
            )
            added = new_actions(before, smart(c))
            check("paused: no action is added", not added, f"new={added}")

            view = put_smart(c, paused=False)
            check("the pause is off", view.get("paused") is False, f"paused={view.get('paused')}")
            reached, took = mine_until_slot(c, target, PICK_SLOT, 2.0)
            check("unpaused: AutoTool switches again", reached, f"slot={selected_slot(c)} after {took:.2f}s")
        finally:
            command(c, "stop")
            remove_target(c, target)


# =============================================================================
# Check 6: Profiles under pause and Unsafe
# =============================================================================

def profile_states(c: MCBridgeClient) -> Dict[str, bool]:
    return {name: enabled(c, name) for name in PROFILE_MODULES}


def test_check6_profiles_under_pause_and_unsafe(c: MCBridgeClient) -> None:
    """Flaggable profile modules wait for AllowUnsafe; pause and master off hand modules back."""
    print("\n--- Check 6: Profiles under pause and Unsafe ---")
    with restoring(c, *PROFILE_MODULES):
        baseline(c, activityProfiles=True)
        arena(c, length=10)
        for name in PROFILE_MODULES:
            set_enabled(c, name, False)
        wait_activity(c, "IDLE")

        with setting(c, "SmartProfiles", "Idle", list(PROFILE_MODULES)):
            put_smart(c, master=True)
            wait_until(lambda: enabled(c, "Sprint"), 3.0)
            time.sleep(0.3)
            view = smart(c)
            states = profile_states(c)
            check(
                "Sprint turns on, Speed stays off and is held back",
                states == {"Sprint": True, "Speed": False} and "Speed" in (view.get("heldBack") or []),
                f"modules={states} heldBack={view.get('heldBack')} activity={view.get('activity')}",
            )
            check(
                f"the feed lists '{PROFILE_ENTRY}'",
                any(
                    a.get("feature") == "activityProfiles" and a.get("text") == PROFILE_ENTRY
                    for a in view.get("actions") or []
                ),
                f"activityProfiles entries={[a.get('text') for a in view.get('actions') or [] if a.get('feature') == 'activityProfiles']}",
            )

            put_smart(c, allowUnsafe=True)
            turned_on = wait_until(lambda: enabled(c, "Speed"), 3.0)
            check("AllowUnsafe on: Speed turns on", turned_on, f"modules={profile_states(c)} heldBack={smart(c).get('heldBack')}")

            put_smart(c, paused=True)
            both_off = wait_until(lambda: not any(profile_states(c).values()), 3.0)
            check("paused: both modules are off", both_off, f"modules={profile_states(c)}")

            # A hand toggle while paused: Sprint is the user's from here on
            c.enable_module("Sprint")
            time.sleep(0.3)
            c.disable_module("Sprint")
            time.sleep(0.3)

            put_smart(c, paused=False)
            speed_back = wait_until(lambda: enabled(c, "Speed"), 3.0)
            time.sleep(0.5)
            states = profile_states(c)
            check(
                "unpaused: Speed is back on, Sprint stays off",
                speed_back and states == {"Sprint": False, "Speed": True},
                f"modules={states}",
            )

            put_smart(c, master=False)
            released = wait_until(lambda: not enabled(c, "Speed"), 3.0)
            check("master off: Speed is off", released, f"modules={profile_states(c)}")


# =============================================================================
# Check 7: Feed entries
# =============================================================================

def auto_tool_entries(view: Dict[str, Any]) -> List[Dict[str, Any]]:
    return [
        a for a in view.get("actions") or []
        if a.get("feature") == "autoTool" and str(a.get("text", "")).startswith(AUTO_TOOL_PREFIX)
    ]


def test_check7_feed_entries(c: MCBridgeClient) -> None:
    """
    Entries carry the expected text, repeats coalesce, the ring holds 20 at most. The check makes the
    AutoTool and the profile entry itself, so it also passes when checks 3 and 6 did not run before.
    """
    print("\n--- Check 7: Feed entries ---")
    target: Optional[Block] = None
    longest = 0
    with restoring(c, "Sprint"):
        try:
            baseline(c, autoTool=True, activityProfiles=True)
            arena(c, length=10)
            if not mining_kit(c):
                return
            set_enabled(c, "Sprint", False)
            target = stone_target(c)
            wait_activity(c, "IDLE")

            with setting(c, "SmartProfiles", "Idle", ["Sprint"]):
                put_smart(c, master=True)
                wait_until(
                    lambda: any(a.get("text") == PROFILE_ENTRY for a in smart(c).get("actions") or []), 3.0
                )
                view = smart(c)
                longest = max(longest, len(view.get("actions") or []))
                check(
                    f"the feed has the activityProfiles entry '{PROFILE_ENTRY}'",
                    any(
                        a.get("feature") == "activityProfiles" and a.get("text") == PROFILE_ENTRY
                        for a in view.get("actions") or []
                    ),
                    f"texts={[a.get('text') for a in view.get('actions') or []]}",
                )

                reached, took = mine_until_slot(c, target, PICK_SLOT)
                first = smart(c)
                longest = max(longest, len(first.get("actions") or []))
                entries = auto_tool_entries(first)
                check(
                    f"the feed has an autoTool entry starting '{AUTO_TOOL_PREFIX}'",
                    reached and bool(entries),
                    f"switched={reached} after {took:.2f}s entries={[a.get('text') for a in entries]}",
                )

                # Ten more switches with the same tool, each within 10 s of the one before
                started = time.time()
                switches = 0
                for _ in range(10):
                    # Only a switch away from the restored slot counts: it is what AutoTool reports
                    restored = wait_until(lambda: selected_slot(c) == HAND_SLOT, 1.5, 0.05)
                    if restored and mine_until_slot(c, target, PICK_SLOT)[0]:
                        switches += 1
                    longest = max(longest, len(smart(c).get("actions") or []))
                took = time.time() - started
                last = smart(c)
                added = new_actions(first, last, "autoTool")
                check(
                    "ten more switches with the same tool add no autoTool entry",
                    switches == 10 and not added,
                    f"switches={switches}/10 in {took:.1f}s new={added}",
                )
                longest = max(longest, len(last.get("actions") or []))
                check(f"the feed never exceeds {FEED_LIMIT} entries", longest <= FEED_LIMIT, f"longest seen={longest}")
        finally:
            remove_target(c, target)


# =============================================================================
# Check 8: Keybind scan and card
# =============================================================================

def pause_conflicts(c: MCBridgeClient) -> List[Dict[str, Any]]:
    conflicts = ((c.get_bridge_status() or {}).get("smart") or {}).get("keybindConflicts") or []
    return [entry for entry in conflicts if PAUSE_BINDING in (entry.get("bindings") or [])]


def test_check8_keybind_scan_and_card(c: MCBridgeClient) -> None:
    """The pause bind is part of the keybind conflict scan; the Smart card is registered."""
    print("\n--- Check 8: Keybind scan and card ---")
    with restoring(c):
        baseline(c)
        pause_bind = dict(read_setting(c, "SmartAutomation", "PauseAutomation"), boundKey=SHARED_KEY)
        sprint_bind = dict(read_setting(c, "Sprint", "Bind"), boundKey=SHARED_KEY)
        pause_bind.pop("modifiers", None)
        sprint_bind.pop("modifiers", None)

        with setting(c, "SmartAutomation", "PauseAutomation", pause_bind), setting(c, "Sprint", "Bind", sprint_bind):
            found = wait_until(lambda: any("Sprint" in entry.get("bindings", []) for entry in pause_conflicts(c)), 5.0, 0.25)
            listed = ((c.get_bridge_status() or {}).get("smart") or {}).get("keybindConflicts")
            check(
                f"keybindConflicts lists '{PAUSE_BINDING}' sharing a key with Sprint",
                found,
                f"keybindConflicts={listed}",
            )
            check(
                "the state shows the pause key",
                bool(smart(c).get("pauseKey")),
                f"pauseKey={smart(c).get('pauseKey')!r}",
            )

    cleared = wait_until(lambda: not pause_conflicts(c), 5.0, 0.25)
    check("the conflict is gone once the binds are put back", cleared, f"left={pause_conflicts(c)}")

    cards = (c.get_cev_status() or {}).get("hudComponents") or {}
    check(
        "hudComponents has the key 'smart' with a boolean value",
        "smart" in cards and isinstance(cards.get("smart"), bool),
        f"hudComponents={cards}",
    )


# =============================================================================
# CLI Main
# =============================================================================

def main() -> int:
    parser = argparse.ArgumentParser(description="Live verification suite for Smart Automation")
    parser.add_argument("checks", nargs="*", type=int, help="Check numbers to run (1-8, defaults to all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    args = parser.parse_args()

    print("=" * 70)
    print("MeteorBounce / Frankenstein: Smart Automation Live Suite")
    print("=" * 70)

    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}")
        return 1

    ensure_in_world(c, world=args.world)

    all_checks = {
        1: ("Check 1: REST state", test_check1_rest_state),
        2: ("Check 2: Master off is today", test_check2_master_off_is_today),
        3: ("Check 3: Situation toggles AutoTool", test_check3_situation_toggles_autotool),
        4: ("Check 4: Unsafe is refused", test_check4_unsafe_is_refused),
        5: ("Check 5: Pause blocks actions, not Baritone", test_check5_pause_blocks_actions_not_baritone),
        6: ("Check 6: Profiles under pause and Unsafe", test_check6_profiles_under_pause_and_unsafe),
        7: ("Check 7: Feed entries", test_check7_feed_entries),
        8: ("Check 8: Keybind scan and card", test_check8_keybind_scan_and_card),
    }

    selected = args.checks if args.checks else sorted(all_checks.keys())

    # Whatever the run leaves behind is put back at the end, also when a check stops half way
    with restoring(c):
        disabled_mods = disable_interfering(c)
        if disabled_mods:
            print(f"[*] Temporarily disabled steering modules: {', '.join(disabled_mods)}")
        try:
            for num in selected:
                if num not in all_checks:
                    check(f"Check {num} (unknown check number)", False, "valid numbers are 1 to 8")
                    continue
                title, fn = all_checks[num]
                try:
                    fn(c)
                except Exception as exc:
                    check(f"{title} (uncaught exception)", False, str(exc))
        finally:
            for name in disabled_mods:
                try:
                    c.enable_module(name)
                except Exception as exc:
                    print(f"[-] Could not re-enable {name}: {exc}")

    total = len(results)
    passed = sum(1 for r in results if r[1])
    failed = total - passed

    print("\n" + "=" * 70)
    print(f"Summary: {passed}/{total} checks PASSED, {failed} FAILED")
    print("=" * 70)

    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
