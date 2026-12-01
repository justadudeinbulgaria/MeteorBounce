#!/usr/bin/env python3
"""Offline unit tests for record_prediction_traces.py (no client): run `python3 -m unittest test_record_prediction_traces_offline`."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))

import record_prediction_traces as rpt  # noqa: E402


class FakeClient:
    """Records trace actions; `set_motion` can be made to raise."""

    def __init__(self, motion_error: bool = False, stop_error: bool = False) -> None:
        self.actions: list[str] = []
        self.recording: str | None = None
        self.motion_error = motion_error
        self.stop_error = stop_error

    def execute_command(self, text: str):
        return {"success": True}

    def set_abilities(self, **_):
        pass

    def set_motion(self, *_):
        if self.motion_error:
            raise TimeoutError("REST call timed out")

    def request(self, method: str, path: str, body):
        action = body["action"]
        self.actions.append(action)
        if action == "start":
            if self.recording:
                return {"error": f"already recording '{self.recording}'"}
            self.recording = body["name"]
        elif action == "stop":
            if self.stop_error:
                raise ConnectionError("stop failed")
            self.recording = None
            return {"ticks": 0, "path": None}
        elif action == "status":
            return {"scriptTicksLeft": 0}
        return {}


class RecordCleanupTest(unittest.TestCase):

    def setUp(self) -> None:
        patcher = mock.patch.object(rpt.time, "sleep", lambda *_: None)
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_session_is_stopped_when_the_scenario_raises(self) -> None:
        c = FakeClient(motion_error=True)
        with self.assertRaises(TimeoutError):
            rpt.record(c, 0, "knockback", install=False)
        self.assertIsNone(c.recording, f"session left open: {c.actions}")
        # The next scenario can start.
        rpt.record(c, 1, "sprint-jump", install=False)
        self.assertIsNone(c.recording)

    def test_a_failing_stop_does_not_mask_the_original_error(self) -> None:
        c = FakeClient(motion_error=True, stop_error=True)
        with self.assertRaises(TimeoutError):
            rpt.record(c, 0, "knockback", install=False)

    def test_a_stop_that_errors_once_is_retried(self) -> None:
        c = FakeClient()
        real = c.request
        failures = iter([True])

        def flaky(method, path, body):
            if body["action"] == "stop" and next(failures, False):
                c.actions.append("stop")
                raise ConnectionError("stop failed")
            return real(method, path, body)

        c.request = flaky
        with self.assertRaises(ConnectionError):
            rpt.record(c, 0, "sprint-jump", install=False)
        self.assertIsNone(c.recording, f"session left open: {c.actions}")

    def test_a_normal_run_stops_exactly_once(self) -> None:
        c = FakeClient()
        rpt.record(c, 0, "sprint-jump", install=False)
        self.assertEqual(1, c.actions.count("stop"), c.actions)
        self.assertIsNone(c.recording)


if __name__ == "__main__":
    unittest.main()
