#!/usr/bin/env python3
"""
MeteorBounce / Frankenstein Programmatic Client API Bridge.

A Python SDK for remote programmatic control and automated testing of the
MeteorBounce (LiquidBounce + Meteor + Wurst) merged client via its embedded
Ktor Interop REST and WebSocket APIs.

Inspired by MCAPIBridge, tailored directly to the Frankenstein client architecture.
"""

from __future__ import annotations

import json
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Dict, List, Optional, Tuple, Union


class MCBridgeClient:
    """Client for interacting with the MeteorBounce programmatic interop API."""

    def __init__(
        self,
        base_url: str = "http://127.0.0.1:19340",
        auth_code: str = "franken123",
        timeout: float = 10.0,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.auth_code = auth_code
        self.timeout = timeout
        self.api_prefix = f"{self.base_url}/api/v1/client"

    @classmethod
    def _candidate_beacon_files(cls, repo_root: str) -> List[str]:
        import glob
        import os
        import pwd

        candidates: List[str] = []
        env_file = os.environ.get("FRANKENSTEIN_BRIDGE_FILE", "").strip()
        if env_file:
            candidates.append(env_file)

        homes = {os.path.expanduser("~")}
        try:
            st = os.stat(repo_root)
            homes.add(pwd.getpwuid(st.st_uid).pw_dir)
        except Exception:
            pass

        for home in sorted(homes):
            candidates.append(os.path.join(home, ".frankenstein", "bridge.json"))
            candidates.append(
                os.path.join(home, "Library", "Application Support", "minecraft", "Meteor Bounce", "bridge.json")
            )
            candidates.append(os.path.join(home, ".minecraft", "Meteor Bounce", "bridge.json"))
            candidates.extend(
                glob.glob(
                    os.path.join(
                        home,
                        "Library",
                        "Application Support",
                        "PrismLauncher",
                        "instances",
                        "*",
                        ".minecraft",
                        "Meteor Bounce",
                        "bridge.json",
                    )
                )
            )
            candidates.extend(
                glob.glob(
                    os.path.join(
                        home,
                        "Library",
                        "Application Support",
                        "ModrinthApp",
                        "profiles",
                        "*",
                        "Meteor Bounce",
                        "bridge.json",
                    )
                )
            )

        candidates.append(os.path.join(repo_root, "LiquidBounce", "run", "Meteor Bounce", "bridge.json"))
        existing = [p for p in dict.fromkeys(candidates) if os.path.isfile(p)]
        return sorted(existing, key=os.path.getmtime, reverse=True)

    @classmethod
    def auto_detect(
        cls,
        log_path: str = "LiquidBounce/run/logs/latest.log",
        timeout: float = 10.0,
        ready_timeout: float = 60.0,
    ) -> MCBridgeClient:
        """Automatically detects a running client via live bridge.json beacon, env vars, or run log."""
        import os
        import re

        env_url = os.environ.get("FRANKENSTEIN_BRIDGE_URL", "").strip()
        env_token = os.environ.get("FRANKENSTEIN_BRIDGE_TOKEN", "").strip()
        if env_url and env_token:
            return cls(base_url=env_url, auth_code=env_token, timeout=timeout).wait_until_ready(ready_timeout)

        repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

        # 1. Primary path: live session beacon written by BridgeSessionDiscovery on startup
        for beacon_path in cls._candidate_beacon_files(repo_root):
            try:
                with open(beacon_path, "r", encoding="utf-8") as bf:
                    rec = json.load(bf)
                url = str(rec.get("url", "")).strip()
                code = str(rec.get("authCode", "")).strip()
                if url and code:
                    probe = cls(base_url=url, auth_code=code, timeout=min(timeout, 1.5))
                    probe.ping()
                    return cls(base_url=url, auth_code=code, timeout=timeout).wait_until_ready(ready_timeout)
            except Exception:
                continue

        # 2. Fallback path: scan run logs (legacy / pre-beacon instances)
        paths = [
            os.environ.get("MB_CLIENT_LOG", ""),
            log_path,
            os.path.join(repo_root, "LiquidBounce", "run", "logs", "latest.log"),
        ]

        # The newest log belongs to the running client; older ones point at dead ports
        paths = sorted({p for p in paths if os.path.exists(p)}, key=os.path.getmtime, reverse=True)

        pattern = re.compile(r"http://(127\.0\.0\.1:\d+)/.*lb_code=([a-zA-Z0-9_-]+)")
        for path in paths:
            if os.path.exists(path):
                try:
                    with open(path, "r", encoding="utf-8", errors="replace") as f:
                        for line in reversed(f.readlines()):
                            m = pattern.search(line)
                            if m:
                                url = f"http://{m.group(1)}"
                                code = m.group(2)
                                return cls(base_url=url, auth_code=code, timeout=timeout).wait_until_ready(ready_timeout)
                except Exception:
                    pass

        return cls(timeout=timeout)

    def wait_until_ready(self, timeout: float = 60.0) -> "MCBridgeClient":
        """Waits until the Meteor/Wurst modules are registered (the API starts before them).

        Returns immediately if the client is unreachable, so callers keep their own error handling.
        """
        import time

        deadline = time.time() + timeout
        while time.time() < deadline:
            try:
                if self.get_bridge_status().get("ready", True):
                    break
            except Exception:
                break
            time.sleep(1.0)
        return self

    def request(
        self,
        method: str,
        path: str,
        body: Optional[Dict[str, Any]] = None,
        params: Optional[Dict[str, Any]] = None,
    ) -> Any:
        """Sends an authenticated HTTP request to the client API."""
        query = {"lb_code": self.auth_code}
        if params:
            query.update({k: v for k, v in params.items() if v is not None})

        query_str = urllib.parse.urlencode(query)
        sep = "&" if "?" in path else "?"
        url = f"{self.api_prefix}{path}{sep}{query_str}" if query_str else f"{self.api_prefix}{path}"
        data = json.dumps(body).encode("utf-8") if body is not None else None

        req = urllib.request.Request(
            url,
            data=data,
            method=method,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self.auth_code}",
                "X-Auth-Code": self.auth_code,
            },
        )

        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                raw = resp.read()
                if not raw or resp.status == 204:
                    return None
                return json.loads(raw.decode("utf-8"))
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")
            raise RuntimeError(
                f"API Request Failed [{exc.code} {exc.reason}]: {method} {path}\n{err_body}"
            ) from exc

    # =========================================================================
    # Client & Bridge Status
    # =========================================================================

    def ping(self) -> Dict[str, Any]:
        """Gets client identity from the root interop endpoint."""
        url = f"{self.base_url}/?lb_code={self.auth_code}"
        req = urllib.request.Request(url, headers={"Authorization": f"Bearer {self.auth_code}"})
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def get_client_info(self) -> Dict[str, Any]:
        """Gets detailed client runtime info (FPS, memory, versions)."""
        return self.request("GET", "/info")

    def get_bridge_status(self) -> Dict[str, Any]:
        """Gets headless Meteor & Wurst sandbox states, ghost module sync, and module counts."""
        return self.request("GET", "/bridge/status")

    def get_cev_status(self) -> Dict[str, Any]:
        """Gets status of optional CevAPI features, AltGUI modes, and native HUD components."""
        return self.request("GET", "/bridge/cev")

    def trigger_cev_feature(self, action: str, mode: Optional[str] = None) -> Dict[str, Any]:
        """Triggers or toggles an optional CevAPI feature (worldmap, oppstats, xpgui, altgui, uiutils, serverintel, shulker, chestsearch, guimode)."""
        body: Dict[str, Any] = {"action": action}
        if mode:
            body["mode"] = mode
        return self.request("POST", "/bridge/cev/trigger", body=body)

    # =========================================================================
    # Game & World API
    # =========================================================================

    def get_game_state(self) -> Dict[str, Any]:
        """Gets game world state: inGame, dimension, dayTime, TPS, weather, FPS."""
        return self.request("GET", "/game/state")

    def get_block(self, x: float, y: float, z: float) -> Dict[str, Any]:
        """Inspects block properties, light level, hardness, biome, and state at (x, y, z)."""
        return self.request("GET", "/game/block", params={"x": x, "y": y, "z": z})

    def get_blocks_area(
        self,
        min_x: int,
        min_y: int,
        min_z: int,
        max_x: int,
        max_y: int,
        max_z: int,
        filter_str: Optional[str] = None,
    ) -> List[Dict[str, Any]]:
        """Queries all blocks within a bounding box (max 16,384 blocks)."""
        params = {
            "minX": min_x,
            "minY": min_y,
            "minZ": min_z,
            "maxX": max_x,
            "maxY": max_y,
            "maxZ": max_z,
            "filter": filter_str,
        }
        return self.request("GET", "/game/blocks", params=params)

    def break_block(
        self,
        x: int,
        y: int,
        z: int,
        instant: bool = False,
        side: str = "UP",
    ) -> bool:
        """Breaks or starts breaking a block at coordinates."""
        res = self.request("POST", "/game/block/break", {"x": x, "y": y, "z": z, "instant": instant, "side": side})
        return res.get("success", False) if res else True

    def place_block(
        self,
        x: int,
        y: int,
        z: int,
        face: str = "UP",
        hand: str = "MAIN_HAND",
    ) -> bool:
        """Simulates placing/using item on block face."""
        res = self.request("POST", "/game/block/place", {"x": x, "y": y, "z": z, "face": face, "hand": hand})
        return res.get("success", False) if res else True

    def set_block(self, x: int, y: int, z: int, block: str) -> bool:
        """Sets a block via command in singleplayer / creative."""
        res = self.request("POST", "/game/block/set", {"x": x, "y": y, "z": z, "block": block})
        return res.get("success", False) if res else True

    def raycast(self, range_blocks: float = 5.0) -> Dict[str, Any]:
        """Performs line-of-sight raycast from the player's eyes."""
        return self.request("GET", "/game/raycast", params={"range": range_blocks})

    def set_time(self, time_ticks: int) -> bool:
        """Sets world time in ticks."""
        res = self.request("POST", "/game/time", {"time": time_ticks})
        return res.get("success", False) if res else True

    def set_weather(self, weather: str) -> bool:
        """Sets world weather ('clear', 'rain', 'thunder')."""
        res = self.request("POST", "/game/weather", {"weather": weather})
        return res.get("success", False) if res else True

    # =========================================================================
    # Entities & Radar API
    # =========================================================================

    def get_entities(
        self,
        radius: float = 64.0,
        entity_type: str = "all",
        limit: int = 200,
    ) -> List[Dict[str, Any]]:
        """Gets list of loaded entities around the player with radar metadata."""
        return self.request("GET", "/game/entities", params={"radius": radius, "type": entity_type, "limit": limit})

    def get_entity(self, entity_id: int) -> Dict[str, Any]:
        """Gets detailed info for a specific entity ID."""
        return self.request("GET", f"/game/entity/{entity_id}")

    def attack_entity(self, entity_id: int) -> bool:
        """Attacks target entity with the currently held weapon."""
        res = self.request("POST", f"/game/entity/{entity_id}/attack")
        return res.get("success", False) if res else True

    def interact_entity(self, entity_id: int, hand: str = "MAIN_HAND") -> bool:
        """Right-clicks / interacts with target entity."""
        res = self.request("POST", f"/game/entity/{entity_id}/interact", {"hand": hand})
        return res.get("success", False) if res else True

    def spawn_entity(
        self,
        entity_type: str,
        x: Optional[float] = None,
        y: Optional[float] = None,
        z: Optional[float] = None,
        nbt: Optional[str] = None,
    ) -> bool:
        """Summons entity at coordinates in creative/singleplayer."""
        res = self.request("POST", "/game/entity/spawn", {"type": entity_type, "x": x, "y": y, "z": z, "nbt": nbt})
        return res.get("success", False) if res else True

    # =========================================================================
    # Player Control API
    # =========================================================================

    def get_player(self) -> Optional[Dict[str, Any]]:
        """Gets local player status (health, food, position, rotation, inventory summary)."""
        return self.request("GET", "/player")

    def get_player_inventory(self) -> Optional[Dict[str, Any]]:
        """Gets local player inventory items (main, armor, crafting, enderchest)."""
        return self.request("GET", "/player/inventory")

    def set_position(
        self,
        x: float,
        y: float,
        z: float,
        on_ground: bool = True,
        teleport: bool = False,
    ) -> bool:
        """Sets player position / coordinates."""
        res = self.request("POST", "/player/position", {"x": x, "y": y, "z": z, "onGround": on_ground, "teleport": teleport})
        return res.get("success", False) if res else True

    def set_rotation(self, yaw: float, pitch: float) -> bool:
        """Sets player look angles (yaw, pitch)."""
        res = self.request("POST", "/player/rotation", {"yaw": yaw, "pitch": pitch})
        return res.get("success", False) if res else True

    def look_at(
        self,
        x: Optional[float] = None,
        y: Optional[float] = None,
        z: Optional[float] = None,
        entity_id: Optional[int] = None,
    ) -> Dict[str, Any]:
        """Aims player crosshair towards target coordinate or entity."""
        return self.request("POST", "/player/lookAt", {"x": x, "y": y, "z": z, "entityId": entity_id})

    def set_motion(self, x: float, y: float, z: float) -> bool:
        """Sets player velocity / delta movement."""
        res = self.request("POST", "/player/motion", {"x": x, "y": y, "z": z})
        return res.get("success", False) if res else True

    def set_input(
        self,
        forward: bool = False,
        backward: bool = False,
        left: bool = False,
        right: bool = False,
        jump: bool = False,
        sneak: bool = False,
        sprint: bool = False,
    ) -> bool:
        """Sets simulated movement key presses."""
        res = self.request(
            "POST",
            "/player/input",
            {
                "forward": forward,
                "backward": backward,
                "left": left,
                "right": right,
                "jump": jump,
                "sneak": sneak,
                "sprint": sprint,
            },
        )
        return res.get("success", False) if res else True

    def player_action(self, action: str) -> bool:
        """
        Executes one-shot player action:
        'JUMP', 'SWING', 'USE_ITEM', 'STOP_USING', 'ATTACK', 'DROP', 'DROP_STACK',
        'SWAP_HANDS', 'OPEN_INVENTORY', 'PAUSE', 'CLOSE_SCREEN', 'RESPAWN'
        """
        res = self.request("POST", "/player/action", {"action": action})
        return res.get("success", False) if res else True

    def chat(self, message: str) -> bool:
        """Sends chat message or runs client ('.') or server ('/') command."""
        res = self.request("POST", "/player/chat", {"message": message})
        return res.get("success", False) if res else True

    def set_gamemode(self, gamemode: str) -> bool:
        """Sets player gamemode ('creative', 'survival', 'spectator', 'adventure')."""
        res = self.request("POST", "/player/gamemode", {"gamemode": gamemode})
        return res.get("success", False) if res else True

    def set_abilities(
        self,
        flying: Optional[bool] = None,
        fly_speed: Optional[float] = None,
        walk_speed: Optional[float] = None,
        invulnerable: Optional[bool] = None,
        instabuild: Optional[bool] = None,
        mayfly: Optional[bool] = None,
    ) -> bool:
        """Sets player flight and invulnerability abilities."""
        res = self.request(
            "POST",
            "/player/abilities",
            {
                "flying": flying,
                "flySpeed": fly_speed,
                "walkSpeed": walk_speed,
                "invulnerable": invulnerable,
                "instabuild": instabuild,
                "mayfly": mayfly,
            },
        )
        return res.get("success", False) if res else True

    def select_hotbar_slot(self, slot: int) -> bool:
        """Selects active hotbar slot (0..8)."""
        res = self.request("POST", "/player/inventory/select", {"slot": slot})
        return res.get("success", False) if res else True

    def click_inventory_slot(
        self,
        slot_id: int,
        button: int = 0,
        action: str = "PICKUP",
        container_id: int = 0,
    ) -> bool:
        """Performs container slot click."""
        res = self.request(
            "POST",
            "/player/inventory/click",
            {
                "slotId": slot_id,
                "button": button,
                "action": action,
                "containerId": container_id,
            },
        )
        return res.get("success", False) if res else True

    def swap_inventory_slots(self, from_slot: int, to_slot: int) -> bool:
        """Swaps two inventory slots."""
        res = self.request("POST", "/player/inventory/swap", {"fromSlot": from_slot, "toSlot": to_slot})
        return res.get("success", False) if res else True

    # =========================================================================
    # Modules & Commands API
    # =========================================================================

    def screenshot(self, name: str = "bridge") -> str:
        """Saves the game frame (only the game window's contents, never the desktop) and returns its path."""
        res = self.request("POST", "/game/screenshot", {"name": name})
        if not res or not res.get("success"):
            raise RuntimeError(f"screenshot failed: {res}")
        return res["path"]

    def execute_command(self, command: str) -> Dict[str, Any]:
        """Executes client command (e.g. '.toggle killaura') or server command (e.g. '/time set day')."""
        return self.request("POST", "/game/command", {"command": command})

    def get_modules(self) -> List[Dict[str, Any]]:
        """Gets list of all registered modules (LiquidBounce + adapted Meteor + adapted Wurst)."""
        return self.request("GET", "/modules")

    def get_module(self, name: str) -> Dict[str, Any]:
        """Gets info and state for a single module."""
        return self.request("GET", f"/module/{urllib.parse.quote(name)}")

    def get_module_settings(self, name: str) -> Dict[str, Any]:
        """Gets settings tree for a module."""
        return self.request("GET", "/modules/settings", params={"name": name})

    def set_module_settings(self, name: str, settings: Dict[str, Any]) -> None:
        """Updates settings tree for a module."""
        self.request("PUT", "/modules/settings", body=settings, params={"name": name})

    def toggle_module(self, name: str) -> None:
        """Toggles module state."""
        self.request("POST", "/modules/toggle", {"name": name})

    def enable_module(self, name: str) -> None:
        """Enables module."""
        self.request("PUT", "/modules/toggle", {"name": name})

    def disable_module(self, name: str) -> None:
        """Disables module."""
        self.request("DELETE", "/modules/toggle", {"name": name})

    def panic(self) -> None:
        """Disables all modules at once."""
        self.request("POST", "/modules/panic")

    def get_screen(self) -> Dict[str, Any]:
        """Gets current GUI screen status."""
        return self.request("GET", "/screen")

    def close_screen(self) -> None:
        """Closes current screen."""
        self.request("DELETE", "/screen")

    def get_interconnect_families(self) -> List[Dict[str, Any]]:
        """Gets all interconnected module families."""
        return self.request("GET", "/interconnect/families")

    def get_interconnect_family(self, module_or_id: str) -> Optional[Dict[str, Any]]:
        """Gets family for a module name or family id."""
        try:
            return self.request("GET", f"/interconnect/family?module={urllib.parse.quote(module_or_id)}")
        except Exception:
            try:
                return self.request("GET", f"/interconnect/family?id={urllib.parse.quote(module_or_id)}")
            except Exception:
                return None

    def set_family_multi_deploy(self, family: str, enabled: bool) -> Dict[str, Any]:
        """Toggles multi-deploy combination overwrite for a family."""
        return self.request("POST", "/interconnect/multi-deploy", {"family": family, "enabled": enabled})

    def set_family_sync_options(
        self, family: str, enabled: Optional[bool] = None, trigger_now: Optional[bool] = None, source_module: Optional[str] = None
    ) -> Dict[str, Any]:
        """Configures option synchronization across engines."""
        data: Dict[str, Any] = {"family": family}
        if enabled is not None:
            data["enabled"] = enabled
        if trigger_now is not None:
            data["triggerNow"] = trigger_now
        if source_module is not None:
            data["sourceModule"] = source_module
        return self.request("POST", "/interconnect/sync-options", data)

    def deploy_family_together(self, family: str) -> Dict[str, Any]:
        """Deploys all modules in a family simultaneously."""
        return self.request("POST", "/interconnect/deploy-together", {"family": family})

    def disarm_family(self, family: str) -> Dict[str, Any]:
        """Disarms all modules in a family."""
        return self.request("POST", "/interconnect/disarm", {"family": family})

    # =========================================================================
    # Direct MCP (Model Context Protocol over Streamable HTTP, POST /mcp)
    # =========================================================================

    @property
    def mcp_url(self) -> str:
        return f"{self.base_url}/mcp"

    def mcp_rpc(
        self,
        method: str,
        params: Optional[Dict[str, Any]] = None,
        req_id: Optional[Union[int, str]] = 1,
    ) -> Tuple[int, Optional[Dict[str, Any]]]:
        """Sends a JSON-RPC 2.0 request or notification to POST /mcp."""
        payload: Dict[str, Any] = {"jsonrpc": "2.0", "method": method}
        if req_id is not None:
            payload["id"] = req_id
        if params is not None:
            payload["params"] = params

        req = urllib.request.Request(
            self.mcp_url,
            data=json.dumps(payload).encode("utf-8"),
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self.auth_code}",
            },
        )
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            raw = resp.read()
            if not raw or resp.status == 202:
                return resp.status, None
            return resp.status, json.loads(raw.decode("utf-8"))

    def mcp_list_tools(self) -> List[Dict[str, Any]]:
        """Lists all MCP tools exposed by the running client."""
        _, body = self.mcp_rpc("tools/list")
        return (body or {}).get("result", {}).get("tools", [])

    def mcp_call_tool(self, name: str, arguments: Optional[Dict[str, Any]] = None) -> Any:
        """Calls an MCP tool on the live client and parses its JSON text payload."""
        _, body = self.mcp_rpc("tools/call", {"name": name, "arguments": arguments or {}})
        result = (body or {}).get("result", {})
        content = result.get("content", [])
        text = content[0].get("text", "") if content else ""
        if result.get("isError"):
            raise RuntimeError(f"MCP tool '{name}' returned error: {text}")
        try:
            return json.loads(text)
        except Exception:
            return text


def capture_game(dest: str, client: Optional["MCBridgeClient"] = None) -> bool:
    """Saves a screenshot of the game (not the desktop) to dest. Returns True on success."""
    import os
    import re as _re
    import shutil
    client = client or MCBridgeClient.auto_detect()
    name = _re.sub(r"[^A-Za-z0-9_-]", "_", os.path.splitext(os.path.basename(dest))[0])[:64] or "bridge"
    try:
        path = client.screenshot(name)
    except Exception as e:  # keep tests running when the endpoint is missing
        print(f"[-] Game screenshot failed: {e}")
        return False
    os.makedirs(os.path.dirname(os.path.abspath(dest)), exist_ok=True)
    shutil.copyfile(path, dest)
    return True


def _cli_main() -> int:
    import argparse
    import os

    parser = argparse.ArgumentParser(
        description="Direct CLI & MCP bridge to any running Frankenstein / Tungsten game session."
    )
    sub = parser.add_subparsers(dest="cmd")
    sub.add_parser("status", help="Auto-detect live game session and print identity + Tungsten telemetry")
    sub.add_parser("mcp-config", help="Print ready-to-paste .mcp.json and Claude MCP command for live session")
    sub.add_parser("tools", help="List all MCP tools exposed by the live game session")
    tool_p = sub.add_parser("tool", help="Invoke an MCP tool directly (e.g. tool getGameState or tool gotoXYZ '{\"x\":0,\"y\":64,\"z\":0}')")
    tool_p.add_argument("name", help="MCP tool name")
    tool_p.add_argument("args", nargs="?", default="{}", help="JSON object of tool arguments")

    args = parser.parse_args()
    cmd = args.cmd or "status"

    repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    beacons = MCBridgeClient._candidate_beacon_files(repo_root)
    client = MCBridgeClient.auto_detect(timeout=5.0, ready_timeout=5.0)
    ident = client.ping()

    if cmd == "mcp-config":
        cfg = {
            "mcpServers": {
                "frankenstein-tungsten": {
                    "type": "http",
                    "url": client.mcp_url,
                    "headers": {"Authorization": f"Bearer {client.auth_code}"},
                }
            }
        }
        print(json.dumps(cfg, indent=2))
        print(
            f"\n# Claude Code CLI:\n"
            f"claude mcp add --transport http frankenstein-tungsten {client.mcp_url} "
            f"--header \"Authorization: Bearer {client.auth_code}\""
        )
        return 0

    if cmd == "tools":
        for t in client.mcp_list_tools():
            print(f"- {t['name']}: {t['description']}")
        return 0

    if cmd == "tool":
        parsed_args = json.loads(args.args)
        out = client.mcp_call_tool(args.name, parsed_args)
        print(json.dumps(out, indent=2) if not isinstance(out, str) else out)
        return 0

    # default: status
    tungsten = client.request("GET", "/tungsten/status")
    print(
        json.dumps(
            {
                "connected": True,
                "url": client.base_url,
                "mcpUrl": client.mcp_url,
                "beaconFiles": beacons,
                "client": ident,
                "tungsten": tungsten,
            },
            indent=2,
        )
    )
    return 0


if __name__ == "__main__":
    import sys

    sys.exit(_cli_main())
