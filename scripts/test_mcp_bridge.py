#!/usr/bin/env python3
"""Unit tests for the zero-config MeteorBounce stdio MCP bridge."""

from __future__ import annotations

import ast
import json
import os
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

SCRIPTS_DIR = Path(__file__).resolve().parent
BRIDGE_PATH = SCRIPTS_DIR / "meteorbounce_mcp_bridge.py"
RESOURCE_BRIDGE_PATH = (
    SCRIPTS_DIR.parent
    / "LiquidBounce"
    / "src"
    / "main"
    / "resources"
    / "resources"
    / "liquidbounce"
    / "mcp"
    / "meteorbounce_mcp_bridge.py"
)

KNOWN_STDLIB_MODULES = {
    "__future__",
    "argparse",
    "glob",
    "json",
    "os",
    "pathlib",
    "pwd",
    "sys",
    "typing",
    "urllib",
}


class _MockMcpState:
    def __init__(self, expected_token: str, server_tag: str) -> None:
        self.expected_token = expected_token
        self.server_tag = server_tag
        self.status_override: Optional[int] = None
        self.body_override: Optional[str] = None
        self.requests: List[Dict[str, Any]] = []
        self.lock = threading.Lock()


def _start_mock_mcp_server(
    expected_token: str,
    server_tag: str = "A",
) -> Tuple[ThreadingHTTPServer, _MockMcpState, int]:
    state = _MockMcpState(expected_token=expected_token, server_tag=server_tag)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:  # noqa: A003
            return

        def do_POST(self) -> None:  # noqa: N802
            length = int(self.headers.get("Content-Length", "0") or "0")
            raw_body = self.rfile.read(length).decode("utf-8")
            auth_header = self.headers.get("Authorization", "")
            content_type = self.headers.get("Content-Type", "")

            with state.lock:
                state.requests.append(
                    {
                        "path": self.path,
                        "auth": auth_header,
                        "content_type": content_type,
                        "body": raw_body,
                    }
                )
                status_override = state.status_override
                body_override = state.body_override

            if status_override is not None:
                payload = (body_override or "").encode("utf-8")
                self.send_response(status_override)
                if payload:
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                if payload:
                    self.wfile.write(payload)
                return

            if auth_header != f"Bearer {state.expected_token}":
                err = json.dumps({"error": "Authentication required"}).encode("utf-8")
                self.send_response(401)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(err)))
                self.end_headers()
                self.wfile.write(err)
                return

            parsed = json.loads(raw_body)
            if isinstance(parsed, dict) and parsed.get("id") is None:
                self.send_response(202)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return

            method = parsed.get("method")
            req_id = parsed.get("id")
            if method == "initialize":
                result: Dict[str, Any] = {
                    "protocolVersion": "2024-11-05",
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "meteorbounce", "version": "0.40.1"},
                    "instructions": f"mock-{state.server_tag}",
                }
            elif method == "ping":
                result = {}
            elif method == "tools/call":
                params = parsed.get("params") or {}
                tool_name = params.get("name", "")
                result = {
                    "content": [
                        {
                            "type": "text",
                            "text": json.dumps(
                                {
                                    "server": state.server_tag,
                                    "tool": tool_name,
                                    "args": params.get("arguments") or {},
                                }
                            ),
                        }
                    ],
                    "isError": False,
                }
            else:
                result = {"echoMethod": method}

            resp_bytes = json.dumps({"jsonrpc": "2.0", "id": req_id, "result": result}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(resp_bytes)))
            self.end_headers()
            self.wfile.write(resp_bytes)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    port = int(server.server_address[1])
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, state, port


def _write_mcp_beacon(
    path: Path,
    port: int,
    token: str,
    tier: str = "SURVIVAL",
    full_agentic: bool = False,
    paused: bool = False,
) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {
        "mcpUrl": f"http://127.0.0.1:{port}/mcp",
        "mcpToken": token,
        "host": "127.0.0.1",
        "port": port,
        "tier": tier,
        "fullAgentic": full_agentic,
        "paused": paused,
        "pid": os.getpid(),
        "clientVersion": "0.40.1",
        "mcVersion": "26.2",
        "startedAtEpochMs": 1764950000000,
    }
    tmp = path.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(payload), encoding="utf-8")
    tmp.replace(path)


class McpBridgeTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp_dir = tempfile.TemporaryDirectory()
        self.home_dir = Path(self.tmp_dir.name) / "home"
        self.home_dir.mkdir(parents=True, exist_ok=True)
        self.beacon_path = self.home_dir / ".frankenstein" / "mcp.json"

    def tearDown(self) -> None:
        self.tmp_dir.cleanup()

    def _clean_env(self, extra: Optional[Dict[str, str]] = None) -> Dict[str, str]:
        env = os.environ.copy()
        for key in (
            "METEORBOUNCE_MCP_FILE",
            "METEORBOUNCE_MCP_URL",
            "METEORBOUNCE_MCP_TOKEN",
            "METEORBOUNCE_MCP_TIMEOUT",
        ):
            env.pop(key, None)
        env["HOME"] = str(self.home_dir)
        env["PYTHONUNBUFFERED"] = "1"
        if extra:
            env.update(extra)
        return env

    def _spawn_bridge(self, extra_env: Optional[Dict[str, str]] = None) -> subprocess.Popen[bytes]:
        self.assertTrue(BRIDGE_PATH.is_file(), f"Missing bridge script: {BRIDGE_PATH}")
        return subprocess.Popen(
            [sys.executable, str(BRIDGE_PATH)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=self._clean_env(extra_env),
        )

    def test_bridge_files_exist_executable_and_use_stdlib_only(self) -> None:
        self.assertTrue(BRIDGE_PATH.is_file(), f"Missing {BRIDGE_PATH}")
        self.assertTrue(RESOURCE_BRIDGE_PATH.is_file(), f"Missing {RESOURCE_BRIDGE_PATH}")
        self.assertEqual(
            BRIDGE_PATH.read_bytes(),
            RESOURCE_BRIDGE_PATH.read_bytes(),
            "scripts/meteorbounce_mcp_bridge.py and bundled resource copy must be byte-identical",
        )
        mode = BRIDGE_PATH.stat().st_mode
        self.assertTrue(mode & stat.S_IXUSR, "scripts/meteorbounce_mcp_bridge.py must be executable")

        tree = ast.parse(BRIDGE_PATH.read_text(encoding="utf-8"))
        stdlib_names = getattr(sys, "stdlib_module_names", KNOWN_STDLIB_MODULES)
        imported: List[str] = []
        for node in ast.walk(tree):
            if isinstance(node, ast.Import):
                imported.extend(alias.name.split(".")[0] for alias in node.names)
            elif isinstance(node, ast.ImportFrom) and node.module:
                imported.append(node.module.split(".")[0])
        for mod_name in imported:
            self.assertIn(mod_name, stdlib_names, f"Non-stdlib import '{mod_name}' found in bridge")

    def test_forwards_initialize_tools_call_and_drops_202_notifications(self) -> None:
        token = "mcp-token-alpha-24chars"
        server, state, port = _start_mock_mcp_server(token, server_tag="live-1")
        try:
            _write_mcp_beacon(self.beacon_path, port=port, token=token)
            with self._spawn_bridge() as proc:
                assert proc.stdin is not None and proc.stdout is not None
                messages = [
                    {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2024-11-05"}},
                    {"jsonrpc": "2.0", "method": "notifications/initialized"},
                    {
                        "jsonrpc": "2.0",
                        "id": 2,
                        "method": "tools/call",
                        "params": {"name": "getGameState", "arguments": {"verbose": False}},
                    },
                ]
                for msg in messages:
                    proc.stdin.write((json.dumps(msg) + "\n").encode("utf-8"))
                proc.stdin.flush()
                proc.stdin.close()

                raw_lines = [line.decode("utf-8") for line in proc.stdout.readlines()]
                stderr_text = proc.stderr.read().decode("utf-8") if proc.stderr else ""
                rc = proc.wait(timeout=5)
                self.assertEqual(0, rc, f"Unexpected non-zero exit ({rc}); stderr={stderr_text}")

            # Notification (202) must NOT produce any line or empty line on stdout
            self.assertEqual(2, len(raw_lines), f"Expected exactly 2 stdout lines, got: {raw_lines}")
            for line in raw_lines:
                self.assertTrue(line.endswith("\n"))
                self.assertTrue(line.strip(), "Must never emit empty lines")

            init_resp = json.loads(raw_lines[0])
            self.assertEqual(1, init_resp["id"])
            self.assertEqual("meteorbounce", init_resp["result"]["serverInfo"]["name"])

            call_resp = json.loads(raw_lines[1])
            self.assertEqual(2, call_resp["id"])
            tool_payload = json.loads(call_resp["result"]["content"][0]["text"])
            self.assertEqual("getGameState", tool_payload["tool"])
            self.assertEqual("live-1", tool_payload["server"])

            self.assertEqual(3, len(state.requests))
            for req in state.requests:
                self.assertEqual("/mcp", req["path"])
                self.assertEqual(f"Bearer {token}", req["auth"])
                self.assertIn("application/json", req["content_type"])
        finally:
            server.shutdown()
            server.server_close()

    def test_rediscovers_port_and_token_across_minecraft_restart_without_bridge_restart(self) -> None:
        token_a = "token-before-restart-01"
        token_b = "token-after-restart-02"
        server_a, state_a, port_a = _start_mock_mcp_server(token_a, server_tag="session-A")
        server_b, state_b, port_b = _start_mock_mcp_server(token_b, server_tag="session-B")

        try:
            _write_mcp_beacon(self.beacon_path, port=port_a, token=token_a)
            with self._spawn_bridge() as proc:
                assert proc.stdin is not None and proc.stdout is not None
                req1 = {"jsonrpc": "2.0", "id": 10, "method": "tools/call", "params": {"name": "getMcpPolicy", "arguments": {}}}
                proc.stdin.write((json.dumps(req1) + "\n").encode("utf-8"))
                proc.stdin.flush()

                line1 = proc.stdout.readline().decode("utf-8")
                resp1 = json.loads(line1)
                self.assertEqual("session-A", json.loads(resp1["result"]["content"][0]["text"])["server"])

                # Simulate Minecraft shutdown + restart on new port & new token
                server_a.shutdown()
                server_a.server_close()
                _write_mcp_beacon(self.beacon_path, port=port_b, token=token_b)

                req2 = {"jsonrpc": "2.0", "id": 11, "method": "tools/call", "params": {"name": "getMcpPolicy", "arguments": {}}}
                proc.stdin.write((json.dumps(req2) + "\n").encode("utf-8"))
                proc.stdin.flush()

                line2 = proc.stdout.readline().decode("utf-8")
                resp2 = json.loads(line2)
                self.assertEqual("session-B", json.loads(resp2["result"]["content"][0]["text"])["server"])

                proc.stdin.close()
                self.assertEqual(0, proc.wait(timeout=5))

            self.assertEqual(1, len(state_a.requests))
            self.assertEqual(1, len(state_b.requests))
            self.assertEqual(f"Bearer {token_b}", state_b.requests[0]["auth"])
        finally:
            try:
                server_a.shutdown()
                server_a.server_close()
            except Exception:
                pass
            server_b.shutdown()
            server_b.server_close()

    def test_missing_beacon_and_403_return_structured_jsonrpc_error_with_launch_flag(self) -> None:
        # 1. Missing beacon (even with an explicit METEORBOUNCE_MCP_FILE that does not exist yet)
        missing_file = self.home_dir / "missing" / "mcp.json"
        with self._spawn_bridge({"METEORBOUNCE_MCP_FILE": str(missing_file)}) as proc:
            assert proc.stdin is not None and proc.stdout is not None
            # Notification when missing must produce no stdout output
            proc.stdin.write((json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n").encode("utf-8"))
            proc.stdin.write((json.dumps({"jsonrpc": "2.0", "id": 99, "method": "initialize"}) + "\n").encode("utf-8"))
            proc.stdin.flush()
            proc.stdin.close()

            lines = [line.decode("utf-8") for line in proc.stdout.readlines()]
            self.assertEqual(0, proc.wait(timeout=5))

        self.assertEqual(1, len(lines))
        err_obj = json.loads(lines[0])
        self.assertEqual("2.0", err_obj["jsonrpc"])
        self.assertEqual(99, err_obj["id"])
        self.assertIn("error", err_obj)
        msg = err_obj["error"]["message"]
        self.assertIn("-Dmeteorbounce.mcp=survival", msg)
        self.assertIn("launch_agentic.sh", msg)

        # 2. HTTP 403 disabled response from /mcp
        server, state, port = _start_mock_mcp_server("disabled-token", server_tag="disabled")
        try:
            state.status_override = 403
            state.body_override = json.dumps({"error": "MCP is disabled"})
            _write_mcp_beacon(self.beacon_path, port=port, token="disabled-token")
            with self._spawn_bridge() as proc2:
                assert proc2.stdin is not None and proc2.stdout is not None
                proc2.stdin.write((json.dumps({"jsonrpc": "2.0", "id": 100, "method": "initialize"}) + "\n").encode("utf-8"))
                proc2.stdin.flush()
                proc2.stdin.close()
                line_403 = proc2.stdout.readline().decode("utf-8")
                self.assertEqual(0, proc2.wait(timeout=5))

            err_403 = json.loads(line_403)
            self.assertEqual(100, err_403["id"])
            self.assertIn("error", err_403)
            self.assertIn("403", err_403["error"]["message"])
            self.assertIn("-Dmeteorbounce.mcp=", err_403["error"]["message"])
        finally:
            server.shutdown()
            server.server_close()

    def test_supports_content_length_framed_json_rpc(self) -> None:
        token = "content-length-token-99"
        server, state, port = _start_mock_mcp_server(token, server_tag="framed")
        try:
            _write_mcp_beacon(self.beacon_path, port=port, token=token)
            with self._spawn_bridge() as proc:
                assert proc.stdin is not None and proc.stdout is not None
                body = json.dumps({"jsonrpc": "2.0", "id": 7, "method": "ping"}).encode("utf-8")
                frame = f"Content-Length: {len(body)}\r\n\r\n".encode("ascii") + body
                proc.stdin.write(frame)
                proc.stdin.flush()
                proc.stdin.close()

                raw_out = proc.stdout.read()
                self.assertEqual(0, proc.wait(timeout=5))

            header_raw, sep, resp_body = raw_out.partition(b"\r\n\r\n")
            self.assertEqual(b"\r\n\r\n", sep, f"Expected Content-Length header framing, got {raw_out!r}")
            self.assertTrue(header_raw.lower().startswith(b"content-length:"))
            parsed = json.loads(resp_body.decode("utf-8"))
            self.assertEqual(7, parsed["id"])
            self.assertEqual({}, parsed["result"])
        finally:
            server.shutdown()
            server.server_close()

    def test_status_flag_reports_discovery_and_never_prints_raw_token(self) -> None:
        secret_token = "super-secret-mcp-token-xyz-999"
        _write_mcp_beacon(self.beacon_path, port=53834, token=secret_token, tier="ASSISTED", full_agentic=False)

        res_active = subprocess.run(
            [sys.executable, str(BRIDGE_PATH), "--status"],
            capture_output=True,
            text=True,
            env=self._clean_env(),
            timeout=5,
        )
        self.assertEqual(0, res_active.returncode, res_active.stderr)
        combined = res_active.stdout + res_active.stderr
        self.assertIn("http://127.0.0.1:53834/mcp", combined)
        self.assertIn("ASSISTED", combined)
        self.assertIn("redacted", combined.lower())
        self.assertNotIn(secret_token, combined)
        self.assertNotIn("super-secret", combined)

        # Missing beacon status should also exit cleanly and explain launch flags
        missing_file = self.home_dir / "missing" / "mcp.json"
        res_inactive = subprocess.run(
            [sys.executable, str(BRIDGE_PATH), "--status"],
            capture_output=True,
            text=True,
            env=self._clean_env({"METEORBOUNCE_MCP_FILE": str(missing_file)}),
            timeout=5,
        )
        self.assertEqual(0, res_inactive.returncode, res_inactive.stderr)
        self.assertIn("-Dmeteorbounce.mcp=survival", res_inactive.stdout)

    def test_env_url_and_token_override(self) -> None:
        token = "env-override-token-77"
        server, state, port = _start_mock_mcp_server(token, server_tag="env-mode")
        try:
            extra = {
                "METEORBOUNCE_MCP_URL": f"http://127.0.0.1:{port}/mcp",
                "METEORBOUNCE_MCP_TOKEN": token,
            }
            with self._spawn_bridge(extra) as proc:
                assert proc.stdin is not None and proc.stdout is not None
                req = {"jsonrpc": "2.0", "id": 55, "method": "tools/call", "params": {"name": "getMcpPolicy", "arguments": {}}}
                proc.stdin.write((json.dumps(req) + "\n").encode("utf-8"))
                proc.stdin.flush()
                proc.stdin.close()
                resp = json.loads(proc.stdout.readline().decode("utf-8"))
                self.assertEqual(0, proc.wait(timeout=5))
                self.assertEqual("env-mode", json.loads(resp["result"]["content"][0]["text"])["server"])
            self.assertEqual(f"Bearer {token}", state.requests[0]["auth"])
        finally:
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    unittest.main()
