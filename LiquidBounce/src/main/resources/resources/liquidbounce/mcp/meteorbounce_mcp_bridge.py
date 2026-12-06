#!/usr/bin/env python3
"""Zero-config stdio <-> Streamable HTTP MCP bridge for MeteorBounce.

Uses Python 3 standard library only (zero third-party packages). Dynamically
discovers the live Minecraft MCP session beacon (`~/.frankenstein/mcp.json`) on
every JSON-RPC request so port and token rotations across client restarts work
transparently without restarting Claude Desktop, Claude Code, Cursor,
Antigravity, or Windsurf.
"""

from __future__ import annotations

import argparse
import glob
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

DEFAULT_TIMEOUT_SECONDS = 120.0
LAUNCH_GUIDANCE = (
    "Launch Minecraft with -Dmeteorbounce.mcp=survival "
    "(tiers: observe|survival|assisted|full), METEORBOUNCE_MCP=survival, "
    "./launch_test.sh --mcp survival, or ./launch_agentic.sh."
)

# Bypass system HTTP proxies for local 127.0.0.1 MCP calls.
_DIRECT_HTTP_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def _read_timeout_seconds() -> float:
    raw = os.environ.get("METEORBOUNCE_MCP_TIMEOUT", "").strip()
    if not raw:
        return DEFAULT_TIMEOUT_SECONDS
    try:
        val = float(raw)
        return val if val > 0.0 else DEFAULT_TIMEOUT_SECONDS
    except ValueError:
        return DEFAULT_TIMEOUT_SECONDS


def _candidate_beacon_paths() -> List[Path]:
    explicit_file = os.environ.get("METEORBOUNCE_MCP_FILE", "").strip()
    if explicit_file:
        return [Path(os.path.expanduser(explicit_file))]

    candidates: List[Path] = []
    home = Path(os.path.expanduser("~"))
    candidates.append(home / ".frankenstein" / "mcp.json")

    script_root = Path(__file__).resolve().parent.parent
    cwd = Path.cwd()
    for base in (script_root, cwd):
        candidates.append(base / "LiquidBounce" / "run" / "Meteor Bounce" / "mcp.json")
        candidates.append(base / "run" / "Meteor Bounce" / "mcp.json")

    # macOS launcher paths
    candidates.append(home / "Library" / "Application Support" / "minecraft" / "Meteor Bounce" / "mcp.json")
    for pattern in (
        str(home / "Library" / "Application Support" / "PrismLauncher" / "instances" / "*" / ".minecraft" / "Meteor Bounce" / "mcp.json"),
        str(home / "Library" / "Application Support" / "ModrinthApp" / "profiles" / "*" / "Meteor Bounce" / "mcp.json"),
    ):
        candidates.extend(Path(p) for p in glob.glob(pattern))

    # Linux launcher paths
    candidates.append(home / ".minecraft" / "Meteor Bounce" / "mcp.json")
    for pattern in (
        str(home / ".local" / "share" / "PrismLauncher" / "instances" / "*" / ".minecraft" / "Meteor Bounce" / "mcp.json"),
        str(home / ".var" / "app" / "org.prismlauncher.PrismLauncher" / "data" / "PrismLauncher" / "instances" / "*" / ".minecraft" / "Meteor Bounce" / "mcp.json"),
        str(home / ".config" / "ModrinthApp" / "profiles" / "*" / "Meteor Bounce" / "mcp.json"),
        str(home / ".local" / "share" / "ModrinthApp" / "profiles" / "*" / "Meteor Bounce" / "mcp.json"),
    ):
        candidates.extend(Path(p) for p in glob.glob(pattern))

    # Windows launcher paths
    appdata = os.environ.get("APPDATA", "").strip()
    if appdata:
        app_path = Path(appdata)
        candidates.append(app_path / ".minecraft" / "Meteor Bounce" / "mcp.json")
        for pattern in (
            str(app_path / "PrismLauncher" / "instances" / "*" / ".minecraft" / "Meteor Bounce" / "mcp.json"),
            str(app_path / "ModrinthApp" / "profiles" / "*" / "Meteor Bounce" / "mcp.json"),
        ):
            candidates.extend(Path(p) for p in glob.glob(pattern))

    deduped: List[Path] = []
    seen = set()
    for path in candidates:
        key = str(path)
        if key not in seen:
            seen.add(key)
            deduped.append(path)
    return deduped


def _load_beacon_file(path: Path) -> Optional[Dict[str, Any]]:
    if not path.is_file():
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(data, dict):
        return None
    mcp_url = str(data.get("mcpUrl", "")).strip()
    mcp_token = str(data.get("mcpToken", "")).strip()
    if not mcp_url or not mcp_token:
        return None
    data["mcpUrl"] = mcp_url
    data["mcpToken"] = mcp_token
    data["_sourcePath"] = str(path)
    return data


def discover_mcp_session() -> Tuple[Optional[Dict[str, Any]], List[str]]:
    """Dynamically locate the active MeteorBounce MCP endpoint and token."""
    env_url = os.environ.get("METEORBOUNCE_MCP_URL", "").strip()
    env_token = os.environ.get("METEORBOUNCE_MCP_TOKEN", "").strip()
    if env_url and env_token:
        return (
            {
                "mcpUrl": env_url,
                "mcpToken": env_token,
                "tier": "ENV_OVERRIDE",
                "fullAgentic": False,
                "paused": False,
                "_sourcePath": "env(METEORBOUNCE_MCP_URL)",
            },
            ["env(METEORBOUNCE_MCP_URL)"],
        )

    candidates = _candidate_beacon_paths()
    primary_path = str(Path(os.path.expanduser("~")) / ".frankenstein" / "mcp.json")
    existing: List[Tuple[int, float, Path]] = []
    for path in candidates:
        if path.is_file():
            try:
                mtime = path.stat().st_mtime
            except OSError:
                mtime = 0.0
            is_primary = 1 if str(path) == primary_path else 0
            existing.append((is_primary, mtime, path))

    existing.sort(key=lambda item: (item[1], item[0]), reverse=True)
    for _, _, path in existing:
        loaded = _load_beacon_file(path)
        if loaded is not None:
            return loaded, [str(p) for p in candidates]

    return None, [str(p) for p in candidates]


def _make_jsonrpc_error(
    req_id: Any,
    code: int,
    message: str,
    data: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    err: Dict[str, Any] = {"code": code, "message": message}
    if data is not None:
        err["data"] = data
    return {"jsonrpc": "2.0", "id": req_id, "error": err}


def _error_response_for_parsed(
    parsed: Any,
    code: int,
    message: str,
    data: Optional[Dict[str, Any]] = None,
) -> Optional[str]:
    if isinstance(parsed, dict):
        if parsed.get("id") is None and "method" in parsed:
            return None
        return json.dumps(
            _make_jsonrpc_error(parsed.get("id"), code, message, data),
            separators=(",", ":"),
        )
    if isinstance(parsed, list):
        replies: List[Dict[str, Any]] = []
        for elem in parsed:
            if isinstance(elem, dict) and elem.get("id") is None and "method" in elem:
                continue
            req_id = elem.get("id") if isinstance(elem, dict) else None
            replies.append(_make_jsonrpc_error(req_id, code, message, data))
        if not replies:
            return None
        return json.dumps(replies, separators=(",", ":"))
    return json.dumps(
        _make_jsonrpc_error(None, code, message, data),
        separators=(",", ":"),
    )


def _is_pure_notification(parsed: Any) -> bool:
    if isinstance(parsed, dict):
        return parsed.get("id") is None and "method" in parsed
    if isinstance(parsed, list):
        return bool(parsed) and all(
            isinstance(elem, dict) and elem.get("id") is None and "method" in elem
            for elem in parsed
        )
    return False


def _extract_server_error_detail(raw_body: str) -> str:
    if not raw_body.strip():
        return ""
    try:
        obj = json.loads(raw_body)
        if isinstance(obj, dict) and obj.get("error"):
            return str(obj["error"])
    except ValueError:
        pass
    return raw_body.strip()[:300]


def forward_jsonrpc_payload(raw_text: str) -> Optional[str]:
    """Forward a single JSON-RPC line or batch to the live `/mcp` HTTP server."""
    try:
        parsed = json.loads(raw_text)
    except ValueError as err:
        return json.dumps(
            _make_jsonrpc_error(None, -32700, f"Invalid JSON-RPC payload: {err}"),
            separators=(",", ":"),
        )

    session, checked_paths = discover_mcp_session()
    if session is None:
        return _error_response_for_parsed(
            parsed,
            -32001,
            (
                "MeteorBounce MCP session beacon (~/.frankenstein/mcp.json) was not found. "
                f"{LAUNCH_GUIDANCE}"
            ),
            data={"reason": "beacon_missing", "checkedPaths": checked_paths[:6]},
        )

    mcp_url = session["mcpUrl"]
    mcp_token = session["mcpToken"]
    body_bytes = raw_text.encode("utf-8")
    req = urllib.request.Request(
        mcp_url,
        data=body_bytes,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
            "Authorization": f"Bearer {mcp_token}",
        },
    )

    try:
        with _DIRECT_HTTP_OPENER.open(req, timeout=_read_timeout_seconds()) as resp:
            status = getattr(resp, "status", resp.getcode())
            resp_bytes = resp.read()
    except urllib.error.HTTPError as err:
        detail = _extract_server_error_detail(err.read().decode("utf-8", errors="replace"))
        if err.code == 403:
            msg = (
                f"MeteorBounce /mcp returned HTTP 403 Forbidden ({detail or 'MCP is disabled'}). "
                f"{LAUNCH_GUIDANCE}"
            )
            return _error_response_for_parsed(parsed, -32003, msg, data={"httpStatus": 403})
        if err.code == 401:
            msg = (
                "MeteorBounce /mcp returned HTTP 401 Unauthorized (token rejected or client restarted). "
                "The bridge re-reads mcp.json automatically on the next request."
            )
            return _error_response_for_parsed(parsed, -32001, msg, data={"httpStatus": 401})
        return _error_response_for_parsed(
            parsed,
            -32000,
            f"MeteorBounce /mcp returned HTTP {err.code}: {detail or err.reason}",
            data={"httpStatus": err.code},
        )
    except (urllib.error.URLError, OSError, TimeoutError) as err:
        if _is_pure_notification(parsed):
            return None
        return _error_response_for_parsed(
            parsed,
            -32002,
            f"Failed to reach MeteorBounce MCP endpoint at {mcp_url}: {err}. {LAUNCH_GUIDANCE}",
            data={"reason": "connection_failed", "mcpUrl": mcp_url},
        )

    if status in (202, 204) or not resp_bytes.strip():
        return None

    resp_text = resp_bytes.decode("utf-8", errors="replace").strip()
    try:
        resp_obj = json.loads(resp_text)
        return json.dumps(resp_obj, separators=(",", ":"))
    except ValueError:
        return resp_text.replace("\r", " ").replace("\n", " ")


def _write_framed_response(response_text: str, use_content_length: bool) -> None:
    out_bytes = response_text.encode("utf-8")
    if use_content_length:
        header = f"Content-Length: {len(out_bytes)}\r\n\r\n".encode("ascii")
        sys.stdout.buffer.write(header + out_bytes)
    else:
        sys.stdout.buffer.write(out_bytes + b"\n")
    sys.stdout.buffer.flush()


def _read_content_length_frame(first_header_line: bytes) -> Optional[str]:
    headers: Dict[str, str] = {}
    line = first_header_line
    while True:
        decoded = line.decode("ascii", errors="replace").strip()
        if not decoded:
            break
        if ":" in decoded:
            key, val = decoded.split(":", 1)
            headers[key.strip().lower()] = val.strip()
        line = sys.stdin.buffer.readline()
        if not line:
            return None

    length_raw = headers.get("content-length", "0")
    try:
        length = int(length_raw)
    except ValueError:
        return ""
    if length <= 0:
        return ""
    payload = sys.stdin.buffer.read(length)
    if not payload:
        return None
    return payload.decode("utf-8", errors="replace")


def run_stdio_loop() -> int:
    while True:
        raw_line = sys.stdin.buffer.readline()
        if not raw_line:
            return 0
        if not raw_line.strip():
            continue

        if raw_line.lower().startswith(b"content-length:"):
            payload = _read_content_length_frame(raw_line)
            if payload is None:
                return 0
            if not payload.strip():
                continue
            reply = forward_jsonrpc_payload(payload)
            if reply is not None:
                _write_framed_response(reply, use_content_length=True)
        else:
            payload = raw_line.decode("utf-8", errors="replace").strip()
            if not payload:
                continue
            reply = forward_jsonrpc_payload(payload)
            if reply is not None:
                _write_framed_response(reply, use_content_length=False)


def print_status(as_json: bool = False) -> int:
    session, checked_paths = discover_mcp_session()
    if session is None:
        if as_json:
            print(
                json.dumps(
                    {
                        "active": False,
                        "checkedPaths": checked_paths,
                        "launchGuidance": LAUNCH_GUIDANCE,
                    },
                    indent=2,
                )
            )
        else:
            print("MeteorBounce MCP Status: INACTIVE (no live mcp.json beacon found)")
            print(f"Checked paths: {', '.join(checked_paths[:5])}")
            print(f"To enable: {LAUNCH_GUIDANCE}")
        return 0

    redacted = {
        "active": True,
        "source": session.get("_sourcePath"),
        "mcpUrl": session.get("mcpUrl"),
        "mcpToken": "<redacted>",
        "tier": session.get("tier"),
        "fullAgentic": session.get("fullAgentic"),
        "paused": session.get("paused"),
        "pid": session.get("pid"),
        "clientVersion": session.get("clientVersion"),
        "mcVersion": session.get("mcVersion"),
        "startedAtEpochMs": session.get("startedAtEpochMs"),
    }
    if as_json:
        print(json.dumps(redacted, indent=2))
    else:
        print("MeteorBounce MCP Status: ACTIVE")
        print(f"  Source        : {redacted['source']}")
        print(f"  Endpoint      : {redacted['mcpUrl']}")
        print("  Token         : <redacted>")
        print(f"  Tier          : {redacted['tier']}")
        print(f"  Full Agentic  : {redacted['fullAgentic']}")
        print(f"  Paused        : {redacted['paused']}")
        print(f"  PID           : {redacted['pid']}")
        print(f"  Versions      : MeteorBounce {redacted['clientVersion']} / MC {redacted['mcVersion']}")
    return 0


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="Zero-config stdio MCP bridge for a running MeteorBounce client.",
    )
    parser.add_argument(
        "--status",
        action="store_true",
        help="Print active MCP beacon discovery status (token redacted) and exit.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Format --status output as JSON.",
    )
    args = parser.parse_args(argv)
    if args.status:
        return print_status(as_json=args.json)
    return run_stdio_loop()


if __name__ == "__main__":
    raise SystemExit(main())
