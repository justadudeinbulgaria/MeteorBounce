#!/usr/bin/env python3
"""
Live In-Game Verification Suite for Cruise mode (ride along while Baritone / Tungsten drives).

Cruise: while an automation task drives the player, the mouse moves only a separate cruise camera,
V keeps working, and the trip is ended with the Disengage bind, the Disengage button or a movement key.

All input goes through POST /baritone/cruise/debug/input, which fires the client's real key and mouse
events. A key sent as pressed stays down until a release is sent, so every check releases its keys in
a `finally`.

Run with the client running in a world:
    python3 scripts/test_cruise.py [1..10]
"""

from __future__ import annotations

import argparse
import copy
import math
import sys
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Callable, Dict, Iterator, List, Optional, Sequence, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from mc_bridge import MCBridgeClient
import test_smart_baritone as sb

WORLD = sb.WORLD
ARENA_Y = sb.ARENA_Y
MODULE = "Baritone"
GROUP = "Cruise"
MOVEMENT_KEYS = ("FORWARD", "BACK", "LEFT", "RIGHT", "JUMP")
KEY_G = 71  # GLFW_KEY_G
BIND_G = "key.keyboard.g"
ANGLE_EPS = 0.5
# 400 mouse units turn the view by 60 degrees (MouseHandler's 0.15 degrees per unit)
MOUSE_DX = 400.0
MOUSE_TURN = 60.0
RUNWAY = 110
CLIENT_LOG = Path(__file__).resolve().parent.parent / "LiquidBounce" / "run" / "logs" / "latest.log"
EAT_BELOW = 15  # SmartEat's MinHunger: it starts a bite below this food level
# A bite is 32 ticks (1.6 s). Food that rises sooner than one bite after the goto means the bite began before
# it; a bite begun on the goto's first tick or later cannot end this early. mid_bite leaves about 0.5 s of the
# bite behind, so the rise is expected 1.0-1.3 s after the goto (with the 0.15 s sampling lag).
BITE_SECONDS = 1.5
TRIP = 100
# The runway runs east: the body faces yaw -90 on it
RUNWAY_YAW = -90.0

CHECKS_HELP = """\
checks:
  1  Settings present and off by default; with Cruise off a goto leaves the phase OFF
  2  Engage on goto; the camera stays while the body turns
  3  The mouse moves only the camera; the walk is the same with and without it
  4  V cycles the perspective while the cruise stays engaged
  5  Disengage by key, by button and by double-tap; a single tap does not
  6  Pause hands control back; resume takes it again
  7  Eating does not pause a cruise (Tungsten on and off)
  8  An elytra disengage holds cruise until landed; rule pause and FreeLook in flight
  9  Card data over REST, the nearest threat, a screenshot, and FreeCam blocking
 10  ChaseCamera: third person from behind on engage, first person again after; V and a pause are kept;
     in third person behind the camera follows the route while the mouse is left alone, a mouse movement
     holds the view for ChaseCameraDelay seconds, then it eases back; no following in other views
"""

results: List[Tuple[str, bool, str]] = []


def check(name: str, ok: Any, detail: Any = "") -> bool:
    """Records and prints a single verification assertion."""
    results.append((name, bool(ok), str(detail)))
    status_tag = "PASS" if ok else "FAIL"
    detail_str = f": {detail}" if detail else ""
    print(f"[{status_tag}] {name}{detail_str}")
    return bool(ok)


# =============================================================================
# Cruise REST helpers
# =============================================================================

def cruise(c: MCBridgeClient) -> Dict[str, Any]:
    """The cruise as the card shows it (GET /baritone/cruise)."""
    return c.request("GET", "/baritone/cruise") or {}


def inject(c: MCBridgeClient, **body: Any) -> Dict[str, Any]:
    """Sends mouse movement, a key press or release, or a perspective change; returns the cruise view."""
    return c.request("POST", "/baritone/cruise/debug/input", body) or {}


def disengage(c: MCBridgeClient) -> Dict[str, Any]:
    """What the Disengage button does (POST /baritone/cruise/disengage)."""
    return c.request("POST", "/baritone/cruise/disengage", {}) or {}


def tap(c: MCBridgeClient, key: str, hold: float = 0.05) -> None:
    """An injected press, a short sleep, an injected release."""
    try:
        inject(c, key=key, action="press")
        time.sleep(hold)
    finally:
        inject(c, key=key, action="release")


def release_all(c: MCBridgeClient) -> None:
    """Releases every movement key and G: an injected key stays down until released."""
    for key in MOVEMENT_KEYS:
        try:
            inject(c, key=key, action="release")
        except Exception as exc:
            print(f"[-] Could not release {key}: {exc}")
    try:
        inject(c, keyCode=KEY_G, action="release")
    except Exception as exc:
        print(f"[-] Could not release G: {exc}")


def group_node(tree: Dict[str, Any], group: str) -> Dict[str, Any]:
    node = next((e for e in tree.get("value", []) if isinstance(e, dict) and e.get("name") == group), None)
    if node is None or not isinstance(node.get("value"), list):
        raise RuntimeError(f"Module {MODULE} has no group {group}")
    return node


def group_values(c: MCBridgeClient, group: str = GROUP) -> Dict[str, Any]:
    """A copy of every setting of a Baritone value group, by name."""
    node = group_node(c.get_module_settings(MODULE) or {}, group)
    return {v.get("name"): copy.deepcopy(v.get("value")) for v in node["value"]}


def set_group(c: MCBridgeClient, group: str, **settings: Any) -> None:
    tree = c.get_module_settings(MODULE) or {}
    node = group_node(tree, group)
    for name, value in settings.items():
        entry = next((v for v in node["value"] if v.get("name") == name), None)
        if entry is None:
            raise RuntimeError(f"{MODULE} > {group} has no setting {name}")
        entry["value"] = value
    c.set_module_settings(MODULE, tree)


def set_cruise(c: MCBridgeClient, **settings: Any) -> None:
    """Sets Cruise settings by name, e.g. set_cruise(c, Enabled=True, MovementKeyDisengage="SingleTap")."""
    set_group(c, GROUP, **settings)


def wait_phase(c: MCBridgeClient, phase: Any, timeout: float, interval: float = 0.05) -> Dict[str, Any]:
    """Polls the cruise view until its phase is `phase` (a name or several); returns the last view."""
    wanted = (phase,) if isinstance(phase, str) else tuple(phase)
    deadline = time.time() + timeout
    view = cruise(c)
    while view.get("phase") not in wanted and time.time() < deadline:
        time.sleep(interval)
        view = cruise(c)
    return view


def wait_view(
    c: MCBridgeClient, predicate: Callable[[Dict[str, Any]], bool], timeout: float, interval: float = 0.05
) -> Dict[str, Any]:
    """Polls the cruise view until the predicate holds; returns the last view."""
    deadline = time.time() + timeout
    view = cruise(c)
    while not predicate(view) and time.time() < deadline:
        time.sleep(interval)
        view = cruise(c)
    return view


def yaw_diff(a: float, b: float) -> float:
    """The angle between two yaws, 0..180. The body yaw is not wrapped, so plain subtraction is wrong."""
    return abs((float(a) - float(b) + 180.0) % 360.0 - 180.0)


def position(c: MCBridgeClient) -> Tuple[float, float, float]:
    p = (c.get_player() or {}).get("position", {})
    return float(p.get("x", 0.0)), float(p.get("y", 0.0)), float(p.get("z", 0.0))


def at_rest(c: MCBridgeClient, timeout: float = 3.0) -> bool:
    """Waits until the player has stopped: two positions 0.2 s apart less than 0.005 blocks from each other."""
    deadline = time.time() + timeout
    before = position(c)
    while time.time() < deadline:
        time.sleep(0.2)
        now = position(c)
        if math.dist(before, now) < 0.005:
            return True
        before = now
    return False


def idle(c: MCBridgeClient, timeout: float = 5.0) -> Dict[str, Any]:
    return sb.wait_for(c, lambda st: st.get("process") == "IDLE", timeout=timeout, interval=0.1)


def end_trip(c: MCBridgeClient) -> None:
    """Releases the keys and stops whatever drives."""
    release_all(c)
    try:
        sb.command(c, "stop")
        idle(c, 5.0)
    except Exception as exc:
        print(f"[-] Could not stop the task: {exc}")


@contextmanager
def cruise_settings(c: MCBridgeClient, **settings: Any) -> Iterator[Dict[str, Any]]:
    """Sets Cruise settings for the block; afterwards ends the trip and puts the old values back.

    ChaseCamera is switched off unless the caller sets it: checks 1 to 9 are about other things and start
    their trips in first person (check 4 counts V presses from there). Check 10 covers the chase camera.
    """
    settings.setdefault("ChaseCamera", False)
    old = group_values(c)
    set_cruise(c, **settings)
    try:
        yield old
    finally:
        end_trip(c)
        try:
            set_cruise(c, **{name: old[name] for name in settings if name in old})
        except Exception as exc:
            print(f"[-] Could not restore the Cruise settings: {exc}")


def first_person(c: MCBridgeClient) -> str:
    """Cycles the perspective until it is first person (the render yaw is the camera yaw there)."""
    view = cruise(c)
    for _ in range(3):
        if view.get("perspective") == "FIRST_PERSON":
            break
        view = inject(c, perspective=True)
    return str(view.get("perspective"))


def back_to(c: MCBridgeClient, p: Dict[str, float], yaw: float = -90.0, dx: float = 0.0) -> None:
    """Puts the player on the runway, `dx` blocks from its west end, standing still."""
    c.execute_command(f"/tp @s {math.floor(p['x']) + dx + 0.5} {ARENA_Y} {math.floor(p['z']) + 0.5} {yaw} 0")
    time.sleep(0.8)


def goto_x(c: MCBridgeClient, p: Dict[str, float], dx: int) -> Dict[str, Any]:
    return sb.command(c, f"goto {math.floor(p['x']) + dx} {ARENA_Y} {math.floor(p['z'])}")


def engaged_trip(c: MCBridgeClient, p: Dict[str, float], label: str, dx: int = TRIP) -> Optional[Dict[str, Any]]:
    """A fresh goto along the runway from its west end; the engaged view, or None (recorded as a failure)."""
    release_all(c)
    sb.command(c, "stop")
    idle(c, 5.0)
    wait_phase(c, "OFF", 5.0)
    back_to(c, p)
    res = goto_x(c, p, dx)
    view = wait_phase(c, "ENGAGED", 3.0)
    ok = check(
        f"{label}: cruise engages on a fresh goto",
        res.get("success") is True and view.get("phase") == "ENGAGED",
        f"phase={view.get('phase')} blockedBy={view.get('blockedBy')} error={res.get('error')}",
    )
    return view if ok else None


def handed_back(c: MCBridgeClient, camera_yaw: float, timeout: float = 3.0) -> Dict[str, Any]:
    """Waits until the body has the camera yaw (the jump-free hand-back); returns the last view."""
    return wait_view(c, lambda v: yaw_diff(v.get("bodyYaw", 0.0), camera_yaw) < ANGLE_EPS, timeout)


def check_disengaged(c: MCBridgeClient, label: str, camera_yaw: float) -> None:
    """After a disengage: the phase leaves ENGAGED, Baritone goes idle, the body takes the camera yaw."""
    view = wait_view(c, lambda v: v.get("phase") != "ENGAGED", 2.0)
    check(f"{label}: phase leaves ENGAGED", view.get("phase") != "ENGAGED", f"phase={view.get('phase')}")
    st = idle(c, 5.0)
    check(f"{label}: Baritone goes idle", st.get("process") == "IDLE", f"process={st.get('process')}")
    view = handed_back(c, camera_yaw)
    check(
        f"{label}: the body takes the last camera yaw (jump-free hand-back)",
        yaw_diff(view.get("bodyYaw", 0.0), camera_yaw) < ANGLE_EPS,
        f"bodyYaw={view.get('bodyYaw')} lastCameraYaw={camera_yaw} phase={view.get('phase')}",
    )


def check_still_engaged(c: MCBridgeClient, label: str) -> bool:
    view = cruise(c)
    st = sb.status(c)
    return check(
        label,
        view.get("phase") == "ENGAGED" and st.get("process") != "IDLE",
        f"phase={view.get('phase')} process={st.get('process')}",
    )


# =============================================================================
# Check 1: Settings present and off by default
# =============================================================================

def check_1(c: MCBridgeClient) -> None:
    print("\n--- Check 1: Cruise settings and Cruise off ---")
    try:
        values = group_values(c)
    except RuntimeError as exc:
        check("Baritone has the Cruise group", False, exc)
        return
    check("Baritone has the Cruise group", True, f"settings={sorted(values)}")
    check("Cruise is off by default", values.get("Enabled") is False, f"Enabled={values.get('Enabled')}")
    check("Cruise.Disengage is a bind", isinstance(values.get("Disengage"), dict), f"value={values.get('Disengage')}")
    check(
        "Cruise.MovementKeyDisengage is DoubleTap",
        values.get("MovementKeyDisengage") == "DoubleTap",
        f"value={values.get('MovementKeyDisengage')}",
    )
    check("Cruise.DoubleTapWindowMs is 350", values.get("DoubleTapWindowMs") == 350, f"value={values.get('DoubleTapWindowMs')}")
    check("Cruise.Highlights is on", values.get("Highlights") is True, f"value={values.get('Highlights')}")
    check("Cruise.HighlightRange is 48", values.get("HighlightRange") == 48, f"value={values.get('HighlightRange')}")
    check("Cruise.ChaseCamera is on", values.get("ChaseCamera") is True, f"value={values.get('ChaseCamera')}")
    check("Cruise.ChaseCameraDelay is 3", values.get("ChaseCameraDelay") == 3, f"value={values.get('ChaseCameraDelay')}")

    with cruise_settings(c, Enabled=False):
        p = sb.arena(c, length=40)
        first_person(c)
        # From the east end back to the west end: the body has to turn around
        back_to(c, p, dx=25)
        res = goto_x(c, p, 0)
        check("goto accepted with Cruise off", res.get("success") is True, res.get("error") or "")
        sb.wait_for(c, lambda st: st.get("process") == "GOTO", timeout=5.0, interval=0.1)
        phases, worst = set(), 0.0
        deadline = time.time() + 30.0
        while time.time() < deadline and sb.status(c).get("process") != "IDLE":
            view = cruise(c)
            phases.add(view.get("phase"))
            worst = max(worst, yaw_diff(view.get("renderYaw", 0.0), view.get("bodyYaw", 0.0)))
            time.sleep(0.1)
        time.sleep(0.5)
        rest = cruise(c)
        check("with Cruise off the phase stays OFF over a goto", phases == {"OFF"}, f"phases={sorted(map(str, phases))}")
        # In motion the frame is drawn between two ticks, so the render yaw trails a turning body a little
        check(
            "with Cruise off renderYaw follows bodyYaw",
            worst < 45.0 and yaw_diff(rest.get("renderYaw", 0.0), rest.get("bodyYaw", 0.0)) < ANGLE_EPS,
            f"largest gap while walking={worst:.2f} at rest: renderYaw={rest.get('renderYaw')} bodyYaw={rest.get('bodyYaw')}",
        )


# =============================================================================
# Check 2: Engage on goto; the camera stays while the body turns
# =============================================================================

def check_2(c: MCBridgeClient) -> None:
    print("\n--- Check 2: Engage on goto, the camera stays ---")
    with cruise_settings(c, Enabled=True):
        p = sb.arena(c, length=40)
        first_person(c)
        sb.command(c, "stop")
        back_to(c, p, dx=30)
        before = cruise(c)
        res = goto_x(c, p, 0)  # behind the player, who faces east
        started = time.time()
        view = wait_phase(c, "ENGAGED", 2.0)
        if not check(
            "phase becomes ENGAGED within 2 s of the goto",
            res.get("success") is True and view.get("phase") == "ENGAGED",
            f"phase={view.get('phase')} after {time.time() - started:.2f}s error={res.get('error')}",
        ):
            return
        check(
            "no view jump on engage",
            yaw_diff(view.get("renderYaw", 0.0), before.get("renderYaw", 0.0)) < ANGLE_EPS,
            f"renderYaw {before.get('renderYaw')} -> {view.get('renderYaw')}",
        )
        body0, camera0, render0 = view.get("bodyYaw", 0.0), view.get("cameraYaw", 0.0), view.get("renderYaw", 0.0)
        turned = camera_moved = render_moved = 0.0
        samples = 0
        deadline = time.time() + 40.0
        while time.time() < deadline:
            view = cruise(c)
            if view.get("phase") != "ENGAGED":
                break
            samples += 1
            turned = max(turned, yaw_diff(view.get("bodyYaw", 0.0), body0))
            camera_moved = max(camera_moved, yaw_diff(view.get("cameraYaw", 0.0), camera0))
            render_moved = max(render_moved, yaw_diff(view.get("renderYaw", 0.0), render0))
            time.sleep(0.05)
        check("the body turns by more than 90 degrees over the walk", turned > 90.0, f"largest turn={turned:.1f} samples={samples}")
        check("cameraYaw stays at its engage value", camera_moved < ANGLE_EPS, f"largest change={camera_moved:.3f}")
        check("renderYaw stays at its engage value", render_moved < ANGLE_EPS, f"largest change={render_moved:.3f}")


# =============================================================================
# Check 3: The mouse moves only the camera
# =============================================================================

def traced_goto(c: MCBridgeClient, p: Dict[str, float], dx: int, mouse: bool) -> Dict[str, Any]:
    """One goto along the runway; samples the position, and with `mouse` moves the mouse every 200 ms."""
    release_all(c)
    sb.command(c, "stop")
    idle(c, 5.0)
    wait_phase(c, "OFF", 5.0)
    back_to(c, p)
    goto_x(c, p, dx)
    view = wait_phase(c, "ENGAGED", 3.0)
    out: Dict[str, Any] = {"engaged": view.get("phase") == "ENGAGED", "trace": [], "camera": [], "body": [], "heading": []}
    started = time.time()
    next_mouse = started
    while time.time() - started < 40.0 and sb.status(c).get("process") != "IDLE":
        out["trace"].append(position(c))
        # Read on its own, some ticks after the last injection: a turn that reaches the body late shows here
        sample = cruise(c)
        if sample.get("phase") == "ENGAGED":
            out["heading"].append(yaw_diff(sample.get("bodyYaw", 0.0), RUNWAY_YAW))
        if mouse and time.time() >= next_mouse:
            next_mouse = time.time() + 0.2
            was = cruise(c)
            now = inject(c, mouseDx=MOUSE_DX, mouseDy=-100.0)
            if was.get("phase") == "ENGAGED" and now.get("phase") == "ENGAGED":
                out["camera"].append((now.get("cameraYaw", 0.0) - was.get("cameraYaw", 0.0)) % 360.0)
                out["body"].append(yaw_diff(now.get("bodyYaw", 0.0), was.get("bodyYaw", 0.0)))
        time.sleep(0.05)
    out["seconds"] = time.time() - started
    out["end"] = position(c)
    return out


def distance_to_path(point: Tuple[float, float, float], path: Sequence[Tuple[float, float, float]]) -> float:
    """The horizontal distance from a point to a walked path (its nearest segment)."""
    px, _, pz = point
    best = float("inf")
    for (ax, _, az), (bx, _, bz) in zip(path, path[1:]):
        vx, vz = bx - ax, bz - az
        length = vx * vx + vz * vz
        t = 0.0 if length == 0.0 else max(0.0, min(1.0, ((px - ax) * vx + (pz - az) * vz) / length))
        best = min(best, math.hypot(px - (ax + t * vx), pz - (az + t * vz)))
    return best


def check_3(c: MCBridgeClient) -> None:
    print("\n--- Check 3: The mouse moves only the camera ---")
    dx = 30
    with cruise_settings(c, Enabled=True):
        p = sb.arena(c, length=40)
        first_person(c)
        plain = traced_goto(c, p, dx, mouse=False)
        moved = traced_goto(c, p, dx, mouse=True)
        check("both gotos engage cruise", plain["engaged"] and moved["engaged"], f"plain={plain['engaged']} mouse={moved['engaged']}")
        camera, body = moved["camera"], moved["body"]
        check(
            "each mouse injection turns cameraYaw by 60 degrees",
            len(camera) >= 5 and all(yaw_diff(step, MOUSE_TURN) < ANGLE_EPS for step in camera),
            f"injections={len(camera)} steps={[round(s, 2) for s in camera[:8]]}",
        )
        check(
            "bodyYaw does not follow the mouse",
            bool(body) and max(body) < MOUSE_TURN / 2,
            f"largest body change over an injection={max(body) if body else None}",
        )
        plain_off, moved_off = max(plain["heading"], default=None), max(moved["heading"], default=None)
        check(
            "over the whole walk the body leaves the runway heading no further with the mouse than without",
            plain_off is not None and moved_off is not None and len(moved["heading"]) >= 10 and moved_off < plain_off + 5.0,
            f"largest deviation plain={plain_off} mouse={moved_off} samples={len(plain['heading'])}/{len(moved['heading'])}",
        )
        target_x = math.floor(p["x"]) + dx + 0.5
        errors = [abs(run["end"][0] - target_x) for run in (plain, moved)]
        check("both runs arrive", all(e < 1.5 for e in errors), f"x error plain={errors[0]:.2f} mouse={errors[1]:.2f}")
        # The bridge has no tick counter to match samples by, so the traces are compared as paths
        # (each point of one run against the line the other run walked) and by how long they took
        apart = max((distance_to_path(pt, plain["trace"]) for pt in moved["trace"]), default=float("inf")) \
            if len(plain["trace"]) > 1 else float("inf")
        check("the two position traces differ by less than 0.5 blocks", apart < 0.5, f"largest distance={apart:.3f}")
        check(
            "the two runs take the same time",
            abs(plain["seconds"] - moved["seconds"]) < 1.0,
            f"plain={plain['seconds']:.2f}s mouse={moved['seconds']:.2f}s",
        )


# =============================================================================
# Check 4: V cycles the perspective
# =============================================================================

def check_4(c: MCBridgeClient) -> None:
    print("\n--- Check 4: V cycles the perspective ---")
    with cruise_settings(c, Enabled=True):
        p = sb.arena(c, length=RUNWAY)
        try:
            check("first person before the trip", first_person(c) == "FIRST_PERSON", "")
            if engaged_trip(c, p, "perspective") is None:
                return
            # With the camera on the body's heading a frame drawn from the body would pass as well
            # 90 degrees, not 60: under Tungsten the body weaves up to 40 degrees around the path, and the
            # front view adds 180, so both stay well over 30 degrees from the body
            turned_camera(c)
            inject(c, mouseDx=MOUSE_DX / 2)
            for wanted in ("THIRD_PERSON_BACK", "THIRD_PERSON_FRONT", "FIRST_PERSON"):
                inject(c, perspective=True)
                time.sleep(0.25)  # a frame has to be drawn with the new perspective
                view = cruise(c)
                check(
                    f"V gives {wanted} and the cruise stays engaged",
                    view.get("perspective") == wanted and view.get("phase") == "ENGAGED",
                    f"perspective={view.get('perspective')} phase={view.get('phase')}",
                )
                expected = view.get("cameraYaw", 0.0) + (180.0 if wanted == "THIRD_PERSON_FRONT" else 0.0)
                check(
                    f"renderYaw in {wanted} is cameraYaw" + (" + 180" if wanted == "THIRD_PERSON_FRONT" else ""),
                    yaw_diff(view.get("renderYaw", 0.0), expected) < ANGLE_EPS,
                    f"renderYaw={view.get('renderYaw')} cameraYaw={view.get('cameraYaw')}",
                )
                away = yaw_diff(view.get("renderYaw", 0.0), view.get("bodyYaw", 0.0))
                check(
                    f"renderYaw in {wanted} is more than 30 degrees from bodyYaw",
                    away > 30.0,
                    f"renderYaw={view.get('renderYaw')} bodyYaw={view.get('bodyYaw')} apart={away:.1f}",
                )
        finally:
            first_person(c)


# =============================================================================
# Check 5: Disengage by key, by button and by double-tap
# =============================================================================

def turned_camera(c: MCBridgeClient) -> float:
    """Turns the camera 60 degrees away from the body, so a hand-back is visible; returns its yaw."""
    return float(inject(c, mouseDx=MOUSE_DX).get("cameraYaw", 0.0))


def taps_keep_cruise(c: MCBridgeClient, p: Dict[str, float]) -> None:
    if engaged_trip(c, p, "single tap") is None:
        return
    tap(c, "FORWARD")
    time.sleep(1.0)
    check_still_engaged(c, "one FORWARD tap: still ENGAGED after 1 s")
    tap(c, "FORWARD")
    time.sleep(0.5)
    tap(c, "FORWARD")
    time.sleep(0.3)
    check_still_engaged(c, "two taps 500 ms apart: still ENGAGED")


def double_tap_disengages(c: MCBridgeClient, p: Dict[str, float]) -> None:
    if engaged_trip(c, p, "double-tap") is None:
        return
    camera = turned_camera(c)
    try:
        tap(c, "FORWARD")
        time.sleep(0.15)
        inject(c, key="FORWARD", action="press")  # held on purpose: the key must not move the player yet
        check_disengaged(c, "double-tap", camera)
        # The stop lands mid sprint-jump: the player coasts, lands and slides for about 0.8 s on momentum
        # alone. That is not the key. A key that leaked would keep the player moving, so the wait runs out
        # and the second below still measures it.
        at_rest(c)
        a = position(c)
        time.sleep(1.0)
        b = position(c)
        held = math.dist(a, b)
        check("with the disengaging key still held the player stays put for 1 s", held < 0.05, f"moved {held:.3f} blocks")
        inject(c, key="FORWARD", action="release")
        time.sleep(0.1)
        inject(c, key="FORWARD", action="press")
        time.sleep(1.0)
        walked = math.dist(b, position(c))
        check("after a release, a new press moves the player", walked > 0.5, f"moved {walked:.2f} blocks")
    finally:
        inject(c, key="FORWARD", action="release")


def button_disengages(c: MCBridgeClient, p: Dict[str, float]) -> None:
    if engaged_trip(c, p, "button") is None:
        return
    camera = turned_camera(c)
    disengage(c)
    check_disengaged(c, "POST /cruise/disengage", camera)


def bind_disengages(c: MCBridgeClient, p: Dict[str, float], old_bind: Any) -> None:
    if not isinstance(old_bind, dict):
        check("the Disengage bind can be set", False, f"value={old_bind}")
        return
    bound = dict(old_bind, boundKey=BIND_G)
    bound.pop("modifiers", None)
    set_cruise(c, Disengage=bound)
    try:
        if engaged_trip(c, p, "bind") is None:
            return
        camera = turned_camera(c)
        try:
            inject(c, keyCode=KEY_G, action="press")
            time.sleep(0.05)
        finally:
            inject(c, keyCode=KEY_G, action="release")
        check_disengaged(c, "the Disengage bind (G)", camera)
    finally:
        set_cruise(c, Disengage=old_bind)
        back = group_values(c).get("Disengage")
        check("the Disengage bind is back to its old value", back == old_bind, f"value={back}")


def tap_modes(c: MCBridgeClient, p: Dict[str, float]) -> None:
    set_cruise(c, MovementKeyDisengage="SingleTap")
    if engaged_trip(c, p, "SingleTap") is not None:
        camera = turned_camera(c)
        tap(c, "FORWARD")
        check_disengaged(c, "SingleTap: one tap", camera)
    set_cruise(c, MovementKeyDisengage="Off")
    if engaged_trip(c, p, "Off") is not None:
        for _ in range(4):
            tap(c, "FORWARD")
            time.sleep(0.1)
        time.sleep(0.3)
        check_still_engaged(c, "MovementKeyDisengage Off: four taps do not disengage")


def check_5(c: MCBridgeClient) -> None:
    print("\n--- Check 5: Disengage by key, button and double-tap ---")
    with cruise_settings(c, Enabled=True, MovementKeyDisengage="DoubleTap", DoubleTapWindowMs=350) as old:
        p = sb.arena(c, length=RUNWAY)
        first_person(c)
        try:
            taps_keep_cruise(c, p)
            double_tap_disengages(c, p)
            button_disengages(c, p)
            bind_disengages(c, p, old.get("Disengage"))
            tap_modes(c, p)
        finally:
            release_all(c)


# =============================================================================
# Check 6: Pause hands control back; resume takes it again
# =============================================================================

def check_6(c: MCBridgeClient) -> None:
    print("\n--- Check 6: Pause hands control back ---")
    with cruise_settings(c, Enabled=True, MovementKeyDisengage="DoubleTap", DoubleTapWindowMs=350):
        p = sb.arena(c, length=RUNWAY)
        first_person(c)
        try:
            if engaged_trip(c, p, "pause") is None:
                return
            time.sleep(1.0)
            camera = turned_camera(c)
            res = sb.command(c, "pause")
            view = wait_phase(c, "PAUSED", 3.0)
            check(
                ".b pause gives phase PAUSED",
                res.get("success") is True and view.get("phase") == "PAUSED",
                f"phase={view.get('phase')} error={res.get('error')}",
            )
            check("status starts with 'Paused:'", str(view.get("status") or "").startswith("Paused:"), f"status={view.get('status')!r}")
            view = handed_back(c, camera)
            check(
                "bodyYaw equals the cruise yaw at the hand-back",
                yaw_diff(view.get("bodyYaw", 0.0), camera) < ANGLE_EPS,
                f"bodyYaw={view.get('bodyYaw')} cameraYaw at the pause={camera}",
            )
            time.sleep(0.3)
            was = cruise(c).get("bodyYaw", 0.0)
            now = inject(c, mouseDx=MOUSE_DX / 2).get("bodyYaw", 0.0)
            check(
                "while paused the mouse turns the body",
                yaw_diff((now - was) % 360.0, MOUSE_TURN / 2) < 1.0,
                f"bodyYaw {was} -> {now} for a 30 degree mouse move",
            )
            tap(c, "FORWARD")
            time.sleep(0.15)
            tap(c, "FORWARD")
            time.sleep(0.5)
            view, st = cruise(c), sb.status(c)
            check(
                "a double-tap does not disengage a paused trip",
                view.get("phase") == "PAUSED" and st.get("process") != "IDLE",
                f"phase={view.get('phase')} process={st.get('process')}",
            )
            first = cruise(c).get("trip") or {}
            time.sleep(1.0)
            second = cruise(c).get("trip") or {}
            check(
                "trip.pausedMs grows and trip.cruisedMs does not",
                second.get("pausedMs", 0) - first.get("pausedMs", 0) > 500
                and second.get("cruisedMs") is not None and second.get("cruisedMs") == first.get("cruisedMs"),
                f"pausedMs {first.get('pausedMs')} -> {second.get('pausedMs')} cruisedMs {first.get('cruisedMs')} -> {second.get('cruisedMs')}",
            )
            body = cruise(c).get("bodyYaw", 0.0)
            res = sb.command(c, "resume")
            view = wait_phase(c, "ENGAGED", 3.0)
            check(
                ".b resume gives phase ENGAGED again",
                res.get("success") is True and view.get("phase") == "ENGAGED",
                f"phase={view.get('phase')} error={res.get('error')}",
            )
            check(
                "cameraYaw is seeded from the body yaw at the resume",
                yaw_diff(view.get("cameraYaw", 0.0), body) < ANGLE_EPS,
                f"cameraYaw={view.get('cameraYaw')} bodyYaw before the resume={body}",
            )
        finally:
            release_all(c)
            sb.command(c, "resume")


# =============================================================================
# Check 7: Eating does not pause a cruise
# =============================================================================

def log_size() -> Optional[int]:
    try:
        return CLIENT_LOG.stat().st_size
    except OSError:
        return None


def log_count(start: Optional[int], needle: str) -> Optional[int]:
    """How many client log lines written since [start] carry [needle]; None when the log cannot be read."""
    if start is None:
        return None
    try:
        with CLIENT_LOG.open("rb") as log:
            if CLIENT_LOG.stat().st_size < start:
                return None  # rotated: the lines of this run are not all here
            log.seek(start)
            text = log.read().decode("utf-8", "replace")
    except OSError:
        return None
    # The same text echoed into the chat is not a second pause
    return sum(1 for line in text.splitlines() if needle in line and "[CHAT]" not in line)


def mid_bite(c: MCBridgeClient, timeout: float = 15.0) -> bool:
    """
    Waits, under the hunger effect, until the player has eaten once and is below SmartEat's MinHunger
    again, then half a second more: the next bite (32 ticks) is then under way. False on a timeout.
    """
    last = (c.get_player() or {}).get("food")
    ate = False
    started = time.time()
    while time.time() - started < timeout:
        food = (c.get_player() or {}).get("food")
        if food is not None and last is not None and food > last:
            ate = True
        last = food
        if ate and food is not None and food < EAT_BELOW:
            time.sleep(0.5)
            return True
        time.sleep(0.02)
    return False


def eat_run(c: MCBridgeClient, p: Dict[str, float], seconds: float = 12.0) -> Dict[str, Any]:
    """A goto while hungry with SmartEat on. Reports who paused, whether food went up, the longest stall."""
    sb.command(c, "stop")
    idle(c, 5.0)
    back_to(c, p)
    c.execute_command("/effect give @s minecraft:hunger 30 255 true")
    out: Dict[str, Any] = {"pausedBy": set(), "phases": set(), "ate": False, "stall": 0.0, "firstRise": None}
    # The goto has to start in the middle of a bite: a pause taken on the first tick of the task is the
    # one that is easy to miss, and with full bars the player would not eat for seconds
    out["midBite"] = mid_bite(c)
    log_from = log_size()
    # Food just before the goto: its first rise after the goto, and when, says whether a bite was under way
    food = (c.get_player() or {}).get("food")
    out["foodAtGoto"] = food
    goto_at = time.time()

    def sample_food() -> None:
        nonlocal food
        now_food = (c.get_player() or {}).get("food")
        if now_food is None:
            return
        if food is not None and now_food > food:
            out["ate"] = True
            if out["firstRise"] is None:
                out["firstRise"] = time.time() - goto_at
        food = now_food

    goto_x(c, p, TRIP)
    # A pause on the first ticks lasts one tick (50 ms): sample without sleeping for the first half second
    burst = time.time()
    while time.time() - burst < 0.5:
        out["pausedBy"].update(sb.status(c).get("pausedBy") or [])
        out["phases"].add(cruise(c).get("phase"))
        sample_food()
    sb.wait_for(c, lambda st: st.get("process") == "GOTO", timeout=5.0, interval=0.1)
    best = None
    fell_at = started = time.time()
    while time.time() - started < seconds:
        st = sb.status(c)
        if st.get("process") == "IDLE":
            break
        out["pausedBy"].update(st.get("pausedBy") or [])
        out["phases"].add(cruise(c).get("phase"))
        sample_food()
        dist = st.get("distance")
        if dist is not None and (best is None or dist < best - 0.01):
            best, fell_at = dist, time.time()
        out["stall"] = max(out["stall"], time.time() - fell_at)
        time.sleep(0.15)
    sb.command(c, "stop")
    c.execute_command("/effect clear @s minecraft:hunger")
    time.sleep(0.2)  # the log is written behind the game
    # Sampling can miss a one-tick pause; the client log cannot. None when the log could not be read.
    out["eatPausesLogged"] = log_count(log_from, "[Baritone] Paused by eat")
    return out


def eat_runs(c: MCBridgeClient, p: Dict[str, float], tungsten: bool) -> None:
    label = "Tungsten on" if tungsten else "Tungsten off"
    set_group(c, "Tungsten", Enabled=tungsten)
    set_cruise(c, Enabled=True)
    on = eat_run(c, p)
    check(f"{label}, Cruise on: the cruise is engaged during the goto", "ENGAGED" in on["phases"], f"phases={sorted(map(str, on['phases']))}")
    check(f"{label}, Cruise on: the player eats during the goto", on["ate"], "food went up" if on["ate"] else "food never went up")
    rise = on["firstRise"]
    check(
        f"{label}, Cruise on: the goto starts in the middle of a bite",
        on["midBite"] and rise is not None and rise <= BITE_SECONDS,
        (f"food {on['foodAtGoto']} at the goto, first rise "
         + ("never" if rise is None else f"{rise:.2f}s after it")
         + f" (a bite begun before the goto ends within {BITE_SECONDS}s of it; a whole bite takes 1.6s)"
         + ("" if on["midBite"] else "; the player never got hungry again after a first bite")),
    )
    check(
        f"{label}, Cruise on: pausedBy never contains 'eat'",
        "eat" not in on["pausedBy"] and on["eatPausesLogged"] == 0,
        f"pausedBy seen={sorted(on['pausedBy'])} 'Paused by eat' lines in the client log={on['eatPausesLogged']}",
    )
    check(f"{label}, Cruise on: the cruise is never PAUSED while eating", "PAUSED" not in on["phases"], f"phases={sorted(map(str, on['phases']))}")
    check(f"{label}, Cruise on: the distance keeps falling while eating", on["ate"] and on["stall"] < 1.0, f"longest stall={on['stall']:.2f}s")
    set_cruise(c, Enabled=False)
    off = eat_run(c, p)
    check(f"{label}, Cruise off: 'eat' pauses the goto as before", "eat" in off["pausedBy"], f"pausedBy seen={sorted(off['pausedBy'])} ate={off['ate']}")


def check_7(c: MCBridgeClient) -> None:
    print("\n--- Check 7: Eating does not pause a cruise ---")
    smart_eat = "SmartEat"
    was_eating = bool((c.get_module(smart_eat) or {}).get("enabled", False))
    was_tungsten = group_values(c, "Tungsten").get("Enabled")
    # Meteor's eaters pause Baritone through Meteor's own path manager, not through the "eat" pause
    meteor = [m.get("name", "") for m in (c.get_modules() or [])
              if m.get("enabled") and m.get("name", "").endswith(" - Meteor")
              and m.get("name", "").split(" - ")[0] in ("AutoEat", "AutoGap")]
    with cruise_settings(c, Enabled=True):
        try:
            for name in meteor:
                c.disable_module(name)
            links = sb.awareness(c).get("links", [])
            check("the 'eat' link is registered", "eat" in links, f"links={links}")
            p = sb.arena(c, length=RUNWAY)
            c.execute_command("/gamemode survival")
            c.execute_command("/clear @s")
            c.execute_command("/give @s minecraft:cooked_beef 64")
            c.execute_command("/effect clear @s minecraft:saturation")
            c.enable_module(smart_eat)
            modes = [False]
            if (c.request("GET", "/tungsten/status") or {}).get("available"):
                modes.insert(0, True)
            else:
                # Both paths are required: a run without the Tungsten half must not read as all passed
                check("Tungsten on: eating under Tungsten", False, "not run: Tungsten natives are not available")
            for tungsten in modes:
                eat_runs(c, p, tungsten)
        finally:
            sb.command(c, "stop")
            if not was_eating:
                c.disable_module(smart_eat)
            for name in meteor:
                c.enable_module(name)
            if was_tungsten is not None:
                set_group(c, "Tungsten", Enabled=was_tungsten)
            c.execute_command("/effect clear @s")
            c.execute_command("/clear @s")
            c.execute_command("/gamemode creative")


# =============================================================================
# Check 8: Elytra: landing hold, one trip over flight and walk, rule pause, FreeLook
# =============================================================================

def pilot(c: MCBridgeClient) -> Dict[str, Any]:
    """The elytra pilot (GET /elytra/debug/state): active, phase, flying."""
    return c.request("GET", "/elytra/debug/state") or {}


def pilot_steers(state: Dict[str, Any]) -> bool:
    return bool(state.get("active")) and str(state.get("phase") or "").upper() != "PAUSED"


class Flight:
    """The pad, the target 300 blocks east of it, and the kit for one elytra flight."""

    def __init__(self, c: MCBridgeClient) -> None:
        self.c = c
        p = sb.arena(c, length=35)
        self.x, self.z = int(math.floor(p["x"])), int(math.floor(p["z"]))
        self.tx, self.ty, self.tz = self.x + 300, ARENA_Y, self.z
        self.area = f"{self.x - 16} {self.z - 16} {self.tx + 32} {self.tz + 16}"
        c.execute_command(f"/forceload add {self.area}")
        time.sleep(1.0)
        c.execute_command(f"/fill {self.tx - 7} {self.ty - 1} {self.tz - 7} {self.tx + 7} {self.ty - 1} {self.tz + 7} minecraft:polished_andesite")
        c.execute_command(f"/fill {self.tx - 7} {self.ty} {self.tz - 7} {self.tx + 7} {self.ty + 12} {self.tz + 7} minecraft:air")
        self.roofed = False

    def remaining(self) -> float:
        x, _, z = position(self.c)
        return math.hypot(self.tx + 0.5 - x, self.tz + 0.5 - z)

    def bearing(self) -> float:
        """The yaw from the player to the target (east is -90)."""
        x, _, z = position(self.c)
        return math.degrees(math.atan2(-(self.tx + 0.5 - x), self.tz + 0.5 - z))

    def _roof(self, block: str) -> None:
        self.c.execute_command(
            f"/fill {self.tx - 6} {self.ty + 3} {self.tz - 7} {self.tx + 7} {self.ty + 40} {self.tz + 7} minecraft:{block}"
        )

    def roof_target(self) -> None:
        """
        Makes the flight end in a real walk. On the open pad the pilot lands on the target itself and the
        final walk is 0 to 1.4 blocks (2 to 4 ticks, or none at all). With solid stone over the target and
        an open strip west of it the pilot lands on the strip, 8 blocks short, and the walk goes in under
        the stone. A thin roof does not do it: the pilot lands on top of it.
        """
        if self.roofed:
            return
        c = self.c
        c.execute_command(f"/fill {self.tx - 30} {self.ty - 1} {self.tz - 7} {self.tx - 8} {self.ty - 1} {self.tz + 7} minecraft:polished_andesite")
        c.execute_command(f"/fill {self.tx - 30} {self.ty} {self.tz - 7} {self.tx - 8} {self.ty + 12} {self.tz + 7} minecraft:air")
        self._roof("stone")
        self.roofed = True
        time.sleep(1.0)

    def open_target(self) -> None:
        """Takes the stone over the target away again: the other flights never get that far."""
        if self.roofed:
            self._roof("air")
            self.roofed = False

    def launch(self, label: str) -> Optional[Dict[str, Any]]:
        """Back on the pad with a fresh kit, `.b smart` to the target; the view once in the air, or None."""
        c = self.c
        sb.command(c, "stop")
        sb.wait_for_condition(lambda: not pilot(c).get("active") and sb.status(c).get("process") == "IDLE", timeout=60.0)
        wait_phase(c, "OFF", 5.0)
        c.execute_command("/gamemode survival")
        c.execute_command("/clear @s")
        c.execute_command("/item replace entity @s armor.chest with minecraft:elytra")
        c.execute_command("/give @s minecraft:firework_rocket 64")
        c.execute_command("/give @s minecraft:cobblestone 64")
        for effect in ("resistance 600 4", "fire_resistance 600 0", "saturation 600 0"):
            c.execute_command(f"/effect give @s minecraft:{effect} true")
        c.execute_command(f"/tp @s {self.x + 0.5} {ARENA_Y} {self.z + 0.5} -90 0")
        time.sleep(1.0)
        self.launched_at = time.time()
        res = sb.command(c, f"smart {self.tx} {self.ty} {self.tz}")
        flying = sb.wait_for_condition(lambda: pilot(c).get("active") and pilot(c).get("flying"), timeout=20.0, interval=0.1)
        time.sleep(1.5)
        view = cruise(c)
        ok = check(
            f"{label}: .b smart flies and cruise is engaged with driver 'Flying'",
            res.get("success") is True and flying and view.get("phase") == "ENGAGED" and view.get("driver") == "Flying",
            f"flying={flying} phase={view.get('phase')} driver={view.get('driver')} error={res.get('error')}",
        )
        return view if ok else None

    def close(self) -> None:
        c = self.c
        sb.command(c, "stop")
        self.open_target()
        c.execute_command(f"/forceload remove {self.area}")
        c.execute_command("/gamemode creative")
        c.execute_command("/effect clear @s")
        c.execute_command("/clear @s")


def flight_disengage(c: MCBridgeClient, flight: Flight) -> None:
    view = flight.launch("disengage in the air")
    if view is None:
        return
    camera, render = view.get("cameraYaw", 0.0), view.get("renderYaw", 0.0)
    disengage(c)
    time.sleep(0.2)
    landing = wrong = early_off = 0
    camera_moved = render_moved = 0.0
    seen: List[str] = []
    deadline = time.time() + 70.0
    while time.time() < deadline:
        before = pilot(c)
        view = cruise(c)
        after = pilot(c)
        if not after.get("active"):
            break
        if before.get("active"):
            if view.get("phase") == "LANDING" and view.get("status") == "Landing…":
                landing += 1
            else:
                wrong += 1
                seen.append(f"{view.get('phase')}/{view.get('status')}")
            early_off += view.get("phase") == "OFF"
            camera_moved = max(camera_moved, yaw_diff(view.get("cameraYaw", 0.0), camera))
            render_moved = max(render_moved, yaw_diff(view.get("renderYaw", 0.0), render))
        time.sleep(0.1)
    check(
        "a disengage in the air gives LANDING and 'Landing…' while the pilot is active",
        landing > 0 and wrong == 0,
        f"LANDING samples={landing} others={seen[:5]}",
    )
    check(
        "the camera does not jump while landing",
        landing > 0 and camera_moved < ANGLE_EPS and render_moved < ANGLE_EPS,
        f"cameraYaw moved {camera_moved:.3f} renderYaw moved {render_moved:.3f}",
    )
    view = wait_phase(c, "OFF", 10.0)
    flight.off_at = time.time()
    check(
        "phase reaches OFF only after the pilot has ended",
        early_off == 0 and view.get("phase") == "OFF" and not pilot(c).get("active"),
        f"OFF samples with the pilot active={early_off} final phase={view.get('phase')}",
    )


def flight_then_walk(c: MCBridgeClient, flight: Flight) -> None:
    flight.roof_target()
    try:
        flown_then_walked(c, flight)
    finally:
        sb.command(c, "stop")
        flight.open_target()


def flown_then_walked(c: MCBridgeClient, flight: Flight) -> None:
    view = flight.launch("flight and final walk")
    if view is None:
        return
    # The flight before this one was disengaged, which ends its trip for good: this one counts from zero
    # although it starts within the 3 s in which a trip can be continued. The reading is taken about
    # 1.5 s into the flight (45 blocks); a trip that went on would start above the distance flown before.
    start = float((view.get("trip") or {}).get("travelled", 0.0))
    gap = getattr(flight, "launched_at", 0.0) - getattr(flight, "off_at", 0.0)
    # Only inside the 3 s window does this guard anything: later, a trip that continued would reset too
    check(
        "a flight after a disengaged one is a new trip",
        start < 80.0 and 0.0 < gap < 2.5,
        f"trip.travelled 1.5 s into the flight={start:.1f}, {gap:.2f} s after the disengaged cruise went OFF"
        + ("" if 0.0 < gap < 2.5 else " (not measured: outside the 3 s window)"),
    )
    drivers: List[str] = []
    resets: List[str] = []
    rockets = 0
    flew = False
    samples = walk_samples = 0
    walk_from: Optional[float] = None
    walk_to = 0.0
    last: Dict[str, Any] = {}
    deadline = time.time() + 120.0
    while time.time() < deadline:
        view = cruise(c)
        trip = view.get("trip")
        process = sb.status(c).get("process")
        if view.get("phase") == "OFF" and process == "IDLE" and not pilot(c).get("active"):
            break
        near = False
        if trip:
            samples += 1
            driver = str(view.get("driver"))
            if not drivers or drivers[-1] != driver:
                drivers.append(driver)
            flew = flew or driver == "Flying"
            # Between the flight and the walk the phase is HOLDING and the driver already reads "Walking"
            # with Baritone idle: that is not the walk. The walk is an engaged cruise on a ground process.
            if flew and view.get("phase") == "ENGAGED" and driver == "Walking" and process not in (None, "IDLE", "ELYTRA"):
                walk_samples += 1
                travelled = float(trip.get("travelled", 0.0))
                walk_from = travelled if walk_from is None else walk_from
                walk_to = max(walk_to, travelled)
            rockets = max(rockets, int((trip.get("counters") or {}).get("rockets", 0)))
            for field in ("travelled", "cruisedMs"):
                if last and trip.get(field, 0) < last.get(field, 0):
                    resets.append(f"{field} {last.get(field)} -> {trip.get(field)} ({driver})")
            last = trip
            remaining = trip.get("remaining")
            near = flew and (driver != "Flying" or (remaining is not None and remaining < 40.0))
        # The walk is about 7 blocks, a second and a half: near the target the loop samples without a pause
        time.sleep(0.02 if near else 0.2)
    walk_grew = walk_from is not None and walk_to - walk_from > 0.5
    walked = flew and walk_samples >= 2 and walk_grew
    check(
        "the trip goes from the flight into the final walk (engaged, on a ground process, trip.travelled growing)",
        walked,
        f"drivers={drivers} engaged walk samples={walk_samples} travelled over the walk={walk_from} -> {walk_to}",
    )
    # Every sample of the leg is compared with the one before it, across the hand-off and across any gap in
    # which the trip was not shown. The distance is counted from the reading at the launch, so what an
    # earlier trip left behind cannot stand in for this flight (it is about 280 blocks from there).
    grown = float(last.get("travelled", 0.0)) - start
    check(
        "trip.travelled and trip.cruisedMs do not reset between the flight and the walk",
        flew and walk_samples >= 1 and samples >= 20 and not resets and grown > 250,
        f"resets={resets[:3]} samples={samples} walk samples={walk_samples} travelled={last.get('travelled')} "
        f"since the launch={grown:.1f} cruisedMs={last.get('cruisedMs')}",
    )
    check("trip.counters.rockets is at least 1", rockets >= 1, f"rockets={rockets}")


def flight_rule_pause(c: MCBridgeClient, flight: Flight) -> None:
    import test_baritone_rules as rules

    pause = {"name": "Cruise test hold", "condition": {"type": "healthAtMost", "health": 100.0},
             "actions": [{"type": "pause", "resumeDelayMs": 0}], "enabled": True, "cooldownMs": 1000, "builtIn": False}
    old = rules.test_profile(c)
    try:
        if flight.launch("rule pause in flight") is None:
            return
        state = rules.rules_get(c)
        rules.active_profile(state)["rules"]["triggers"] = [pause]
        rules.rules_put(c, state)
        steering = wrong = 0
        seen: List[str] = []
        view: Dict[str, Any] = {}
        deadline = time.time() + 70.0
        while time.time() < deadline:
            before = pilot(c)
            view = cruise(c)
            after = pilot(c)
            if view.get("phase") == "PAUSED" or not after.get("active"):
                break
            if pilot_steers(before) and pilot_steers(after):
                steering += 1
                if view.get("phase") != "ENGAGED":
                    wrong += 1
                    seen.append(str(view.get("phase")))
            time.sleep(0.1)
        check(
            "phase stays ENGAGED while the pilot comes down after a rule pause",
            steering > 0 and wrong == 0,
            f"samples={steering} other phases={seen[:5]}",
        )
        view = wait_phase(c, "PAUSED", 5.0)
        state_now = pilot(c)
        check(
            "phase becomes PAUSED once the pilot is paused on the ground",
            view.get("phase") == "PAUSED" and str(state_now.get("phase") or "").upper() == "PAUSED",
            f"phase={view.get('phase')} pilot phase={state_now.get('phase')} flying={state_now.get('flying')}",
        )
        time.sleep(0.7)  # the hand-back write comes first
        was = cruise(c).get("bodyYaw", 0.0)
        now = inject(c, mouseDx=MOUSE_DX / 2).get("bodyYaw", 0.0)
        check(
            "while the rule holds the pause the mouse turns the body",
            yaw_diff((now - was) % 360.0, MOUSE_TURN / 2) < 1.0,
            f"bodyYaw {was} -> {now} for a 30 degree mouse move",
        )
        state = rules.rules_get(c)
        rules.active_profile(state)["rules"]["triggers"] = []
        rules.rules_put(c, state)
        view = wait_phase(c, "ENGAGED", 30.0)
        again = sb.wait_for_condition(lambda: pilot_steers(pilot(c)) and pilot(c).get("flying"), timeout=20.0, interval=0.1)
        check(
            "ENGAGED returns after the rule releases its pause and the pilot takes off again",
            view.get("phase") == "ENGAGED" and again,
            f"phase={view.get('phase')} pilot={pilot(c).get('phase')} flying again={again}",
        )
    finally:
        sb.command(c, "stop")
        rules.rules_put(c, old)


def flight_freelook(c: MCBridgeClient, flight: Flight) -> None:
    freelook = "FreeLook"
    try:
        if flight.launch("FreeLook in flight") is None:
            return
        camera = inject(c, mouseDx=MOUSE_DX * 1.5).get("cameraYaw", 0.0)  # 90 degrees off the flight direction
        time.sleep(0.3)
        left = flight.remaining()
        c.enable_module(freelook)
        view = wait_view(c, lambda v: v.get("phase") == "OFF" and v.get("blockedBy") == "FreeLook", 2.0)
        check(
            "FreeLook switches cruise off and is named as the blocker",
            view.get("phase") == "OFF" and view.get("blockedBy") == "FreeLook",
            f"phase={view.get('phase')} blockedBy={view.get('blockedBy')}",
        )
        # The pilot weaves after the take-off: the body swings 30 to 70 degrees to either side of the way
        # to the target, with Cruise off just the same, so one reading of the body yaw says nothing. What
        # the pilot keeps is the mean heading and the course over the ground; the camera is 90 degrees off both.
        bearing = flight.bearing()
        yaws: List[float] = []
        track: List[Tuple[float, float, float]] = []
        to_camera = 180.0
        deadline = time.time() + 2.0
        while time.time() < deadline:
            now = cruise(c).get("bodyYaw", 0.0)
            x, _, z = position(c)
            yaws.append(now)
            track.append((time.time(), x, z))
            to_camera = min(to_camera, yaw_diff(now, camera))
            time.sleep(0.05)
        mean = math.degrees(math.atan2(
            sum(math.sin(math.radians(y)) for y in yaws), sum(math.cos(math.radians(y)) for y in yaws)
        ))
        off_course, legs = 0.0, 0
        for i, (t0, x0, z0) in enumerate(track):
            later = next(((x1, z1) for t1, x1, z1 in track[i:] if t1 - t0 >= 0.25), None)
            if later is not None and math.hypot(later[0] - x0, later[1] - z0) > 1.0:
                legs += 1
                off_course = max(off_course, yaw_diff(math.degrees(math.atan2(-(later[0] - x0), later[1] - z0)), bearing))
        check(
            "with FreeLook on the body keeps the pilot's heading, not the camera's",
            len(yaws) >= 10 and legs >= 3 and yaw_diff(mean, bearing) < 15.0 and off_course < 30.0 and to_camera > 20.0,
            f"mean body yaw {yaw_diff(mean, bearing):.1f} off the bearing {bearing:.1f} over {len(yaws)} samples, "
            f"course over ground at most {off_course:.1f} off it over {legs} legs, closest to the camera yaw={to_camera:.1f}",
        )
        check("the remaining distance keeps falling under FreeLook", flight.remaining() < left - 5.0, f"{left:.1f} -> {flight.remaining():.1f}")
        c.disable_module(freelook)
        view = wait_phase(c, "ENGAGED", 3.0)
        check("ENGAGED again once FreeLook is off", view.get("phase") == "ENGAGED", f"phase={view.get('phase')} blockedBy={view.get('blockedBy')}")
    finally:
        c.disable_module(freelook)


def check_8(c: MCBridgeClient) -> None:
    print("\n--- Check 8: Elytra cruise ---")
    with cruise_settings(c, Enabled=True):
        first_person(c)
        flight = Flight(c)
        # Built before the first flight, so it does not widen the gap between flights 1 and 2
        flight.roof_target()
        try:
            for part in (flight_disengage, flight_then_walk, flight_rule_pause, flight_freelook):
                try:
                    part(c, flight)
                except Exception as exc:
                    check(f"{part.__name__} (uncaught exception)", False, exc)
        finally:
            release_all(c)
            flight.close()


# =============================================================================
# Check 9: Card data over REST, highlights, FreeCam
# =============================================================================

def check_9(c: MCBridgeClient) -> None:
    print("\n--- Check 9: Card data, nearest threat, FreeCam ---")
    freecam = "FreeCam"
    zones_were = sb.find_setting_in_tree(c.get_module_settings(MODULE) or {}, "Zones")
    zones_restore = True if zones_were is None else zones_were
    with cruise_settings(c, Enabled=False, Highlights=True, HighlightRange=48) as old:
        p = sb.arena(c, length=RUNWAY)
        first_person(c)
        old_bind = old.get("Disengage")
        try:
            # Switching Cruise on in game switches its HUD card on, for the screenshot
            set_cruise(c, Enabled=True)
            if isinstance(old_bind, dict):
                bound = dict(old_bind, boundKey=BIND_G)
                bound.pop("modifiers", None)
                set_cruise(c, Disengage=bound)
            c.spawn_entity("minecraft:zombie", p["x"] + 9, p["y"], p["z"] + 2, "{NoAI:1b}")
            # The row names the nearest of all threats, and the runway's own edges are evaluated DROP zones
            # 0-3.5 m away once a scan has seen them. With Zones off the zombie is the only candidate.
            zones_off = sb.set_module_setting(c, MODULE, "Zones", False)
            check("Baritone > Zones is switched off for the nearest-threat row", zones_off, f"Zones was {zones_were!r}")
            if engaged_trip(c, p, "card") is None:
                return
            time.sleep(0.5)
            first = cruise(c)
            threat = wait_view(c, lambda v: bool(v.get("nearestThreat")), 3.0).get("nearestThreat")
            shot = None
            try:
                shot = c.screenshot("cruise")
            except Exception as exc:
                print(f"[-] Screenshot failed: {exc}")
            # Zones is needed off for that row and for the screenshot that shows it (with Zones on the card
            # could name a drop zone, not the zombie); the finally below restores it again as a backup
            zones_back = sb.set_module_setting(c, MODULE, "Zones", zones_restore)
            check("Baritone > Zones is restored once the row is read", zones_back, f"Zones={zones_restore!r}")
            time.sleep(1.0)
            second = cruise(c)
            trip1, trip2 = first.get("trip") or {}, second.get("trip") or {}
            check("the view has the destination", bool(second.get("destination")), f"destination={second.get('destination')!r}")
            check(
                "trip.remaining falls",
                trip1.get("remaining") is not None and trip2.get("remaining") is not None and trip2["remaining"] < trip1["remaining"],
                f"remaining {trip1.get('remaining')} -> {trip2.get('remaining')}",
            )
            check("trip.timeLeftSeconds is set", trip2.get("timeLeftSeconds") is not None, f"timeLeftSeconds={trip2.get('timeLeftSeconds')}")
            check("trip.speed is above zero", (trip2.get("speed") or 0) > 0, f"speed={trip2.get('speed')}")
            hint = str(second.get("hint") or "")
            names_bind = hint.startswith("Disengage:") and "g" in hint.split(":", 1)[1].split("·")[0].lower()
            check("the hint names the Disengage bind", names_bind, f"hint={hint!r}")
            check("a zombie within 10 blocks is the nearest threat", "zombie" in str(threat or "").lower(), f"nearestThreat={threat!r}")
            check("a screenshot with the Cruise card and the outlined mob was saved (for the lead to look at)", bool(shot), f"path={shot}")
            # The pauseModules link switches a FreeCam enabled during a task off on the next tick; one
            # the user switches on again stays on for the rest of the task. So: on, wait for off, on again.
            c.enable_module(freecam)
            suspended = sb.wait_for_condition(lambda: not (c.get_module(freecam) or {}).get("enabled"), timeout=1.5, interval=0.05)
            if suspended:
                c.enable_module(freecam)
            else:
                print("[*] FreeCam was not switched off by the pauseModules link; it stays on from the first enable")
            view = wait_view(c, lambda v: v.get("phase") == "OFF" and v.get("blockedBy") == "FreeCam", 2.0)
            time.sleep(0.5)  # it has to hold, not show for one tick
            held = cruise(c)
            check(
                "with FreeCam on the phase is OFF and FreeCam is named as the blocker",
                all(v.get("phase") == "OFF" and v.get("blockedBy") == "FreeCam" for v in (view, held)),
                f"phase={view.get('phase')}/{held.get('phase')} blockedBy={view.get('blockedBy')}/{held.get('blockedBy')} "
                f"switched off once by the link={suspended}",
            )
            c.disable_module(freecam)
            view = wait_phase(c, "ENGAGED", 3.0)
            check(
                "ENGAGED again once FreeCam is off",
                view.get("phase") == "ENGAGED",
                f"phase={view.get('phase')} blockedBy={view.get('blockedBy')} process={sb.status(c).get('process')}",
            )
        finally:
            c.disable_module(freecam)
            sb.command(c, "stop")
            # A FreeCam the link still holds as suspended is switched back on when the task ends
            idle(c, 5.0)
            time.sleep(0.2)
            c.disable_module(freecam)
            c.execute_command("/kill @e[type=zombie]")
            sb.set_module_setting(c, MODULE, "Zones", zones_restore)
            if isinstance(old_bind, dict):
                set_cruise(c, Disengage=old_bind)


# =============================================================================
# Check 10: ChaseCamera goes behind the player on engage and back to first person after
# =============================================================================

BACK, FRONT, FIRST = "THIRD_PERSON_BACK", "THIRD_PERSON_FRONT", "FIRST_PERSON"


def wait_perspective(c: MCBridgeClient, wanted: str, timeout: float = 2.0) -> Dict[str, Any]:
    return wait_view(c, lambda v: v.get("perspective") == wanted, timeout)


def check_perspective(c: MCBridgeClient, label: str, wanted: str, timeout: float = 2.0) -> Dict[str, Any]:
    """Waits for the perspective; records the check and returns the last view."""
    view = wait_perspective(c, wanted, timeout)
    check(label, view.get("perspective") == wanted, f"perspective={view.get('perspective')} phase={view.get('phase')}")
    return view


def stays(c: MCBridgeClient, label: str, wanted: str, seconds: float = 1.0) -> None:
    """The perspective is `wanted` on every reading for `seconds`."""
    seen = set()
    deadline = time.time() + seconds
    while time.time() < deadline:
        seen.add(cruise(c).get("perspective"))
        time.sleep(0.05)
    check(label, seen == {wanted}, f"seen={sorted(map(str, seen))}")


def cruise_over(c: MCBridgeClient, timeout: float = 8.0) -> Dict[str, Any]:
    """Waits until the cruise is OFF (after a disengage it is STOPPED until the task has ended)."""
    return wait_phase(c, "OFF", timeout)


def chase_engage_and_arrive(c: MCBridgeClient, p: Dict[str, float]) -> None:
    check("first person before the trip", first_person(c) == FIRST, "")
    if engaged_trip(c, p, "chase", dx=14) is None:
        return
    view = check_perspective(c, "engaging from first person gives THIRD_PERSON_BACK", BACK)
    time.sleep(1.0)  # the walk is under way, and a frame has been drawn with the new perspective
    view = cruise(c)
    travel = travel_yaw(c)
    check(
        "the camera sits behind the body: cameraYaw is the yaw the player travels along",
        travel is not None and yaw_diff(view.get("cameraYaw", 0.0), travel) < 45.0,
        f"cameraYaw={view.get('cameraYaw')} travel yaw={travel} bodyYaw={view.get('bodyYaw')}",
    )
    check(
        "renderYaw is cameraYaw in the chase view",
        yaw_diff(view.get("renderYaw", 0.0), view.get("cameraYaw", 0.0)) < ANGLE_EPS,
        f"renderYaw={view.get('renderYaw')} cameraYaw={view.get('cameraYaw')}",
    )
    stays(c, "the chase view stays while cruising", BACK, 0.5)
    view = cruise_over(c, 30.0)
    check("the short trip arrives and the cruise goes OFF", view.get("phase") == "OFF", f"phase={view.get('phase')}")
    check_perspective(c, "arrival returns to FIRST_PERSON", FIRST)


def travel_yaw(c: MCBridgeClient, seconds: float = 0.3) -> Optional[float]:
    """The yaw of the player's movement over `seconds` (Minecraft yaw: -90 is east, 90 west), or None at rest."""
    x0, _, z0 = position(c)
    time.sleep(seconds)
    x1, _, z1 = position(c)
    if math.hypot(x1 - x0, z1 - z0) < 0.2:
        return None
    return math.degrees(math.atan2(-(x1 - x0), z1 - z0))


# The chase camera rests within 12 degrees of the travel heading; 25 leaves room for the averaging lag
BEHIND_EPS = 25.0
# The fastest the chase camera turns: 6 degrees a tick
MAX_SLEW = 120.0
# Two readings are stamped when their replies arrive, so a turn can look up to a few ticks longer than it was
SLEW_MARGIN = 15.0
# The stretch over which the turn speed is measured, besides reading to reading
SLEW_WINDOW = 0.5
CHASE_DELAY = 3
WEST = 90.0

Samples = List[Tuple[float, Dict[str, Any]]]


def trip_behind(c: MCBridgeClient, p: Dict[str, float], label: str, length: int = TRIP) -> Optional[Dict[str, Any]]:
    """A fresh goto to the runway's west end from `length` blocks east of it, facing east: the goal lies behind
    the player, so a camera that does not follow shows the player from the front. None is a recorded failure."""
    release_all(c)
    sb.command(c, "stop")
    idle(c, 5.0)
    wait_phase(c, "OFF", 5.0)
    back_to(c, p, dx=length)
    res = goto_x(c, p, 0)
    view = wait_phase(c, "ENGAGED", 3.0)
    ok = check(
        f"{label}: cruise engages on a goto behind the player",
        res.get("success") is True and view.get("phase") == "ENGAGED",
        f"phase={view.get('phase')} blockedBy={view.get('blockedBy')} error={res.get('error')}",
    )
    return view if ok else None


def watch(c: MCBridgeClient, seconds: float, interval: float = 0.05) -> Samples:
    """Reads the cruise view every `interval` for `seconds`; each reading with the time its reply arrived."""
    samples: Samples = []
    deadline = time.time() + seconds
    while True:
        view = cruise(c)
        samples.append((time.time(), view))
        if time.time() >= deadline:
            return samples
        time.sleep(interval)


def check_slew(label: str, samples: Samples) -> None:
    """The camera never turns faster than the chase camera may: no jump between two readings, and no
    more than the allowed turn over any SLEW_WINDOW."""
    turns = [
        (yaw_diff(v1.get("cameraYaw", 0.0), v0.get("cameraYaw", 0.0)), t1 - t0)
        for (t0, v0), (t1, v1) in zip(samples, samples[1:])
    ]
    # Over a longer stretch the same limit holds much tighter: at 0.5s it is 75 degrees, and a camera
    # turning at 10 degrees a tick makes 100. A turn stays under 180 degrees, so yaw_diff is the turn made.
    for i, (t0, v0) in enumerate(samples):
        later = next(((t1, v1) for t1, v1 in samples[i + 1:] if t1 - t0 >= SLEW_WINDOW), None)
        if later is not None:
            turns.append((yaw_diff(later[1].get("cameraYaw", 0.0), v0.get("cameraYaw", 0.0)), later[0] - t0))
    over = [(turn - (MAX_SLEW * gap + SLEW_MARGIN), turn, gap) for turn, gap in turns]
    worst = max(over, default=None)
    check(
        f"{label}: the camera turns at no more than {MAX_SLEW:.0f} degrees a second",
        worst is not None and worst[0] <= 0.0,
        f"nearest the limit: {worst[1]:.1f} degrees in {worst[2]:.3f}s, over {len(samples)} readings" if worst else "fewer than two readings",
    )


def check_held(label: str, samples: Samples, wanted: float, phase: Optional[str] = "ENGAGED") -> None:
    """Every reading has the camera yaw `wanted` (and the phase, unless None): nothing turned the view."""
    off = max((yaw_diff(v.get("cameraYaw", 0.0), wanted) for _, v in samples), default=999.0)
    phases = sorted({str(v.get("phase")) for _, v in samples})
    check(
        label,
        off < ANGLE_EPS and (phase is None or phases == [phase]),
        f"cameraYaw within {off:.2f} of {wanted:.2f} over {len(samples)} readings, phases={phases}",
    )


def check_behind(c: MCBridgeClient, label: str, west: bool = True) -> Optional[float]:
    """The camera yaw is within BEHIND_EPS of the yaw the player travels along, on a trip still under way."""
    travel = travel_yaw(c)
    view = cruise(c)
    ok = check(
        label,
        travel is not None and view.get("phase") == "ENGAGED" and yaw_diff(view.get("cameraYaw", 0.0), travel) < BEHIND_EPS,
        f"cameraYaw={view.get('cameraYaw')} travel yaw={travel} bodyYaw={view.get('bodyYaw')} phase={view.get('phase')}",
    )
    if west:
        check(
            f"{label} (the travel yaw is west: the goto really lay behind the player)",
            travel is not None and yaw_diff(travel, WEST) < 45.0,
            f"travel yaw={travel}",
        )
    return travel if ok else None


def mouse_turn(c: MCBridgeClient, label: str) -> Optional[float]:
    """One injected mouse movement: the camera turns by its own 60 degrees at once and the body does not."""
    before = cruise(c)
    after = inject(c, mouseDx=MOUSE_DX)
    turned = float(after.get("cameraYaw", 0.0))
    # A camera that is still easing may have moved a step or two between the two requests
    ok = check(
        f"{label}: a mouse movement turns the camera by its own 60 degrees at once",
        yaw_diff(turned, float(before.get("cameraYaw", 0.0)) + MOUSE_TURN) < 8.0,
        f"cameraYaw {before.get('cameraYaw')} -> {turned}",
    )
    check(
        f"{label}: the body does not turn with the camera",
        yaw_diff(after.get("bodyYaw", 0.0), before.get("bodyYaw", 0.0)) < 30.0,
        f"bodyYaw {before.get('bodyYaw')} -> {after.get('bodyYaw')}",
    )
    return turned if ok else None


def chase_follows_and_eases_back(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """A goto behind the player: the camera comes round behind it, a mouse movement holds the view for the
    delay, and with the mouse left alone it eases back behind the player."""
    first_person(c)
    if trip_behind(c, p, "follow run") is None:
        return
    engaged = time.time()
    samples = watch(c, 3.0)
    check_slew("follow run, coming round", samples)
    view = samples[-1][1]
    check("follow run: THIRD_PERSON_BACK while walking", view.get("perspective") == BACK, f"perspective={view.get('perspective')}")
    took = time.time() - engaged
    if check_behind(c, f"the camera has come round behind the player {took:.1f}s after engaging") is None:
        return
    view = cruise(c)
    check(
        "renderYaw is cameraYaw while the camera follows",
        yaw_diff(view.get("renderYaw", 0.0), view.get("cameraYaw", 0.0)) < 12.0,
        f"renderYaw={view.get('renderYaw')} cameraYaw={view.get('cameraYaw')}",
    )
    body = float(view.get("bodyYaw", 0.0))
    turned = mouse_turn(c, "follow run")
    if turned is None:
        return
    moved = time.time()
    time.sleep(0.5)
    samples = watch(c, CHASE_DELAY - 0.5 - (time.time() - moved))
    check_held(f"the camera keeps the user's yaw from 0.5s to {CHASE_DELAY - 0.5}s after the mouse moved", samples, turned)
    view = samples[-1][1]
    check(
        "the body keeps its own heading while the camera looks elsewhere",
        yaw_diff(view.get("bodyYaw", 0.0), body) < 30.0 and yaw_diff(view.get("bodyYaw", 0.0), turned) > 20.0,
        f"bodyYaw={view.get('bodyYaw')} before={body} cameraYaw={view.get('cameraYaw')}",
    )
    samples += watch(c, CHASE_DELAY + 3.0 - (time.time() - moved))
    check_slew("follow run, easing back", samples)
    check(
        "with the mouse left alone the camera has left the user's yaw again",
        yaw_diff(samples[-1][1].get("cameraYaw", 0.0), turned) > 20.0,
        f"cameraYaw={samples[-1][1].get('cameraYaw')} user's yaw={turned}",
    )
    check_behind(c, f"the camera is back behind the player {CHASE_DELAY + 3}s after the mouse moved")
    disengage(c)
    cruise_over(c)
    check_perspective(c, "follow run: FIRST_PERSON after the disengage", FIRST)


def chase_delay_zero(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """ChaseCameraDelay 0: after the first mouse movement the camera never turns by itself."""
    first_person(c)
    set_cruise(c, ChaseCameraDelay=0)
    try:
        if trip_behind(c, p, "delay 0") is None:
            return
        time.sleep(3.0)
        if check_behind(c, "delay 0: the untouched camera still comes round behind the player") is None:
            return
        turned = mouse_turn(c, "delay 0")
        if turned is None:
            return
        samples = watch(c, 5.0)
        check_held("delay 0: the camera keeps the user's yaw for 5s of travel", samples, turned)
        check("delay 0: the player still travels", travel_yaw(c) is not None, "")
    finally:
        set_cruise(c, ChaseCameraDelay=CHASE_DELAY)
    disengage(c)
    cruise_over(c)


def chase_other_views_do_not_follow(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """Third person from the front and first person never follow; V back to third person behind does."""
    first_person(c)
    set_cruise(c, ChaseCameraDelay=1)
    try:
        if trip_behind(c, p, "other views") is None:
            return
        check_perspective(c, "other views: THIRD_PERSON_BACK on engage", BACK)
        view = inject(c, perspective=True)
        check("other views: V gives THIRD_PERSON_FRONT", view.get("perspective") == FRONT, f"perspective={view.get('perspective')}")
        time.sleep(1.5)  # whatever turn was under way has been drawn; the walk west is under way
        turned = mouse_turn(c, "from the front")
        if turned is None:
            return
        check(
            "the user's yaw is well off the travel heading (else the next checks show nothing)",
            yaw_diff(turned, WEST) > 45.0,
            f"cameraYaw={turned}",
        )
        # Behind the player the camera would be eased back by now: the delay is 1s (the last part shows it)
        check_held("from the front the camera turns only by the mouse, 3s", watch(c, 3.0), turned)
        view = inject(c, perspective=True)
        check("other views: V again gives FIRST_PERSON", view.get("perspective") == FIRST, f"perspective={view.get('perspective')}")
        check_held("in first person the camera turns only by the mouse, 2s", watch(c, 2.0), turned)
        view = inject(c, perspective=True)
        check("other views: a third V gives THIRD_PERSON_BACK", view.get("perspective") == BACK, f"perspective={view.get('perspective')}")
        samples = watch(c, 4.0)
        check_slew("other views, back behind", samples)
        check(
            "back in third person behind the camera leaves the user's yaw",
            yaw_diff(samples[-1][1].get("cameraYaw", 0.0), turned) > 20.0,
            f"cameraYaw={samples[-1][1].get('cameraYaw')} user's yaw={turned}",
        )
        check_behind(c, "V back to third person behind follows again")
    finally:
        set_cruise(c, ChaseCameraDelay=CHASE_DELAY)
    disengage(c)
    cruise_over(c)
    first_person(c)


def chase_disengage(c: MCBridgeClient, p: Dict[str, float]) -> None:
    first_person(c)
    if engaged_trip(c, p, "chase disengage") is None:
        return
    check_perspective(c, "disengage run: THIRD_PERSON_BACK on engage", BACK)
    disengage(c)
    view = cruise_over(c)
    check("the disengaged cruise goes OFF", view.get("phase") == "OFF", f"phase={view.get('phase')}")
    check_perspective(c, "a disengage returns to FIRST_PERSON", FIRST)


def chase_v_is_kept(c: MCBridgeClient, p: Dict[str, float]) -> None:
    first_person(c)
    if engaged_trip(c, p, "chase V") is None:
        return
    check_perspective(c, "V run: THIRD_PERSON_BACK on engage", BACK)
    view = inject(c, perspective=True)
    check("V in the chase view gives THIRD_PERSON_FRONT", view.get("perspective") == FRONT, f"perspective={view.get('perspective')}")
    stays(c, "the perspective picked with V stays while cruising", FRONT, 0.5)
    disengage(c)
    cruise_over(c)
    stays(c, "the perspective picked with V is kept after the cruise", FRONT, 1.0)
    first_person(c)


def chase_v_first_person_within_trip(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """V back to first person, arrival, and a second goto at once: the same trip, so nothing is forced again."""
    first_person(c)
    if engaged_trip(c, p, "chase re-engage", dx=14) is None:
        return
    check_perspective(c, "re-engage run: THIRD_PERSON_BACK on engage", BACK)
    inject(c, perspective=True)
    view = inject(c, perspective=True)
    check("two V presses give FIRST_PERSON", view.get("perspective") == FIRST, f"perspective={view.get('perspective')}")
    view = cruise_over(c, 30.0)
    check("the first leg arrives", view.get("phase") == "OFF", f"phase={view.get('phase')}")
    # At once: a task that starts within 3 s of the last one continues the trip
    started = time.time()
    res = goto_x(c, p, 28)
    view = wait_phase(c, "ENGAGED", 3.0)
    gap = time.time() - started
    if not check(
        "a second goto right after the arrival engages",
        res.get("success") is True and view.get("phase") == "ENGAGED",
        f"phase={view.get('phase')} after {gap:.2f}s error={res.get('error')}",
    ):
        return
    stays(c, "first person picked with V is not forced back inside the same trip", FIRST, 1.0)
    disengage(c)
    cruise_over(c)
    stays(c, "and it is first person after the trip", FIRST, 0.5)


def chase_pause_keeps(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """A pause keeps the perspective and the camera yaw; the resume takes the view anew and goes behind."""
    first_person(c)
    if trip_behind(c, p, "chase pause") is None:
        return
    check_perspective(c, "pause run: THIRD_PERSON_BACK on engage", BACK)
    try:
        # Paused at once: the camera is still on its way round, so a follow that went on would show
        sb.command(c, "pause")
        view = wait_phase(c, "PAUSED", 3.0)
        check("the trip is paused", view.get("phase") == "PAUSED", f"phase={view.get('phase')}")
        time.sleep(0.2)  # the turn of the last engaged tick has been drawn
        paused_yaw = float(cruise(c).get("cameraYaw", 0.0))
        check(
            "the pause came before the camera was behind the player (else the next check shows nothing)",
            yaw_diff(paused_yaw, WEST) > BEHIND_EPS,
            f"cameraYaw={paused_yaw}",
        )
        check_held("while paused the camera does not turn without the mouse, 1.5s", watch(c, 1.5), paused_yaw, "PAUSED")
        stays(c, "a pause keeps the chase view", BACK, 0.5)
        sb.command(c, "resume")
        view = wait_phase(c, "ENGAGED", 3.0)
        check("the trip resumes", view.get("phase") == "ENGAGED", f"phase={view.get('phase')}")
        samples = watch(c, 3.5)
        check_slew("pause run, after the resume", samples)
        check("the resume keeps the chase view", {v.get("perspective") for _, v in samples} == {BACK}, "")
        check_behind(c, "after the resume the camera goes behind the player at once")
    finally:
        sb.command(c, "resume")
    disengage(c)
    cruise_over(c)
    check_perspective(c, "after the paused trip it is FIRST_PERSON again", FIRST)


def chase_from_third_person(c: MCBridgeClient, p: Dict[str, float]) -> None:
    """A user already in third person behind: the perspective is theirs, and the camera follows all the same."""
    first_person(c)
    view = inject(c, perspective=True)
    check("third person before the trip", view.get("perspective") == BACK, f"perspective={view.get('perspective')}")
    if trip_behind(c, p, "chase from third person", length=45) is None:
        return
    samples = watch(c, 3.0)
    check("engaging in third person leaves the perspective", {v.get("perspective") for _, v in samples} == {BACK}, "")
    check_slew("from third person, coming round", samples)
    check_behind(c, "engaged in third person behind, the camera comes round behind the player too")
    view = cruise_over(c, 30.0)
    check("the trip from third person arrives", view.get("phase") == "OFF", f"phase={view.get('phase')}")
    stays(c, "third person the user had before the trip is not put back to first person", BACK, 1.0)
    first_person(c)


def chase_off(c: MCBridgeClient, p: Dict[str, float]) -> None:
    set_cruise(c, ChaseCamera=False)
    first_person(c)
    if engaged_trip(c, p, "ChaseCamera off") is None:
        return
    stays(c, "with ChaseCamera off the cruise stays in FIRST_PERSON", FIRST, 1.0)
    disengage(c)
    cruise_over(c)
    stays(c, "and it is FIRST_PERSON after it", FIRST, 0.5)
    # Third person behind picked by the user, and a goto behind the player: with the setting off nothing follows
    view = inject(c, perspective=True)
    check("ChaseCamera off: third person before the trip", view.get("perspective") == BACK, f"perspective={view.get('perspective')}")
    engaged = trip_behind(c, p, "ChaseCamera off, third person", length=45)
    if engaged is None:
        return
    check_held(
        "with ChaseCamera off the camera stays at its engage yaw in third person behind, 3s",
        watch(c, 3.0),
        float(engaged.get("cameraYaw", 0.0)),
    )
    travel = travel_yaw(c)
    check("ChaseCamera off: the player travels west", travel is not None and yaw_diff(travel, WEST) < 45.0, f"travel yaw={travel}")
    disengage(c)
    cruise_over(c)
    stays(c, "ChaseCamera off: third person is kept after the trip", BACK, 0.5)
    first_person(c)


def check_10(c: MCBridgeClient) -> None:
    print("\n--- Check 10: ChaseCamera ---")
    with cruise_settings(c, Enabled=True, ChaseCamera=True, ChaseCameraDelay=CHASE_DELAY):
        p = sb.arena(c, length=RUNWAY)
        try:
            for part in (
                chase_engage_and_arrive,
                chase_follows_and_eases_back,
                chase_delay_zero,
                chase_other_views_do_not_follow,
                chase_disengage,
                chase_v_is_kept,
                chase_v_first_person_within_trip,
                chase_pause_keeps,
                chase_from_third_person,
                chase_off,
            ):
                part(c, p)
                end_trip(c)
                wait_phase(c, "OFF", 5.0)
        finally:
            end_trip(c)
            wait_phase(c, "OFF", 5.0)
            first_person(c)


# =============================================================================
# CLI Main
# =============================================================================

ALL_CHECKS: Dict[int, Tuple[str, Callable[[MCBridgeClient], None]]] = {
    1: ("Check 1: Settings present and off by default", check_1),
    2: ("Check 2: Engage on goto, the camera stays", check_2),
    3: ("Check 3: The mouse moves only the camera", check_3),
    4: ("Check 4: V cycles the perspective", check_4),
    5: ("Check 5: Disengage by key, button and double-tap", check_5),
    6: ("Check 6: Pause hands control back", check_6),
    7: ("Check 7: Eating does not pause a cruise", check_7),
    8: ("Check 8: Elytra cruise", check_8),
    9: ("Check 9: Card data, nearest threat, FreeCam", check_9),
    10: ("Check 10: ChaseCamera", check_10),
}


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Live verification suite for Cruise mode",
        epilog=CHECKS_HELP,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("checks", nargs="*", type=int, help="Check numbers to run (1-10, defaults to all)")
    parser.add_argument("--world", default=WORLD, help=f"Singleplayer world name (default: '{WORLD}')")
    args = parser.parse_args()

    print("=" * 70)
    print("MeteorBounce / Frankenstein: Cruise Mode Live Suite")
    print("=" * 70)

    try:
        c = MCBridgeClient.auto_detect().wait_until_ready()
    except Exception as exc:
        print(f"[-] Could not connect to MeteorBounce API bridge: {exc}")
        return 1

    sb.ensure_in_world(c, world=args.world)
    disabled_mods = sb.disable_interfering(c)
    if disabled_mods:
        print(f"[*] Temporarily disabled steering modules: {', '.join(disabled_mods)}")

    selected = args.checks if args.checks else sorted(ALL_CHECKS.keys())
    try:
        for num in selected:
            if num not in ALL_CHECKS:
                print(f"[-] Unknown check number: {num}")
                continue
            title, fn = ALL_CHECKS[num]
            try:
                fn(c)
            except Exception as exc:
                check(f"{title} (uncaught exception)", False, str(exc))
            finally:
                # An injected key stays down until released, whatever the check did
                try:
                    end_trip(c)
                except Exception as exc:
                    print(f"[-] Clean-up after {title} failed: {exc}")
    finally:
        for name in disabled_mods:
            try:
                c.enable_module(name)
            except Exception as exc:
                print(f"[-] Could not switch {name} back on: {exc}")

    total = len(results)
    passed = sum(1 for r in results if r[1])
    failed = total - passed

    print("\n" + "=" * 70)
    print(f"Summary: {passed}/{total} checks PASSED, {failed} FAILED")
    print("=" * 70)

    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
