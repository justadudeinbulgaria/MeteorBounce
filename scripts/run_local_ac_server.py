#!/usr/bin/env python3
"""
One-command local Paper 26.2 anti-cheat test server launcher for MeteorBounce.

Spins up an offline-mode Paper 26.2 server on localhost with real open-source
anti-cheat plugins so you can test Anti-Cheat Identification, Active Adapt,
Packet Hygiene, and SetbackWatchdog safely with full console violation logs.

Usage:
  python3 scripts/run_local_ac_server.py grim      # Paper 26.2 + GrimAC 2.3.75 on :25571
  python3 scripts/run_local_ac_server.py ncp       # Paper 26.2 + Updated-NoCheatPlus on :25572
  python3 scripts/run_local_ac_server.py spartan   # Paper 26.2 + Spartan 4.0.9.0 on :25573
  python3 scripts/run_local_ac_server.py vanilla   # Paper 26.2 Vanilla control on :25574
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

PAPER_26_2_URL = "https://fill-data.papermc.io/v1/objects/ef3dbc68b013deafdbbee3bebf1ba351671ebcda94a8f136809b7532d5ba2fe1/paper-26.2-135.jar"
PLUGINS: dict[str, tuple[int, str | None, str | None]] = {
    "grim": (25571, "grimac-2.3.75.jar", "https://cdn.modrinth.com/data/LJNGWSvH/versions/AVxCEvJq/grimac-bukkit-2.3.75-76b0fb4.jar"),
    "ncp": (25572, "NoCheatPlus-293.jar", "https://ci.codemc.io/job/Updated-NoCheatPlus/job/Updated-NoCheatPlus/293/artifact/target/NoCheatPlus.jar"),
    "spartan": (25573, "spartan-4.0.9.0.jar", "https://cdn.modrinth.com/data/CzhWXA8H/versions/pBXypzj8/Spartan.jar"),
    "vanilla": (25574, None, None),
}


def download(url: str, dest: Path) -> None:
    if dest.exists() and dest.stat().st_size > 10_000:
        return
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"[*] Downloading {dest.name}...", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": "MeteorBounce-LocalACServer/1.0"})
    with urllib.request.urlopen(req, timeout=60) as resp, dest.open("wb") as out:
        shutil.copyfileobj(resp, out)


def main() -> int:
    parser = argparse.ArgumentParser(description="Spin up a local Paper 26.2 anti-cheat test server")
    parser.add_argument("preset", choices=sorted(PLUGINS.keys()), help="Anti-cheat preset to launch")
    parser.add_argument("--port", type=int, default=0, help="Override server port")
    parser.add_argument(
        "--dir",
        type=Path,
        default=Path.home() / ".frankenstein" / "local-ac-servers",
        help="Root directory for local test server files",
    )
    args = parser.parse_args()

    default_port, plugin_name, plugin_url = PLUGINS[args.preset]
    port = args.port or default_port
    dl_dir = args.dir / "downloads"
    srv_dir = args.dir / args.preset
    plugins_dir = srv_dir / "plugins"
    plugins_dir.mkdir(parents=True, exist_ok=True)

    paper_jar = dl_dir / "paper-26.2.jar"
    download(PAPER_26_2_URL, paper_jar)
    shutil.copy2(paper_jar, srv_dir / "paper.jar")

    if plugin_name and plugin_url:
        p_jar = dl_dir / plugin_name
        download(plugin_url, p_jar)
        shutil.copy2(p_jar, plugins_dir / plugin_name)

    (srv_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    props = srv_dir / "server.properties"
    if not props.exists():
        props.write_text(
            f"""server-port={port}
online-mode=false
gamemode=survival
force-gamemode=true
difficulty=peaceful
spawn-monsters=false
spawn-animals=false
spawn-npcs=false
spawn-protection=0
view-distance=6
simulation-distance=6
allow-flight=false
pvp=true
enforce-secure-profile=false
motd=MeteorBounce Local AC Test ({args.preset})
""",
            encoding="utf-8",
        )

    print(f"[+] Starting Paper 26.2 ({args.preset}) on 127.0.0.1:{port} (online-mode=false)", flush=True)
    print("    Join in Minecraft Multiplayer -> Direct Connection -> 127.0.0.1:" + str(port), flush=True)
    print("    Keep yourself non-OP in Survival so the anti-cheat checks every packet!", flush=True)
    proc = subprocess.Popen(["java", "-Xms512M", "-Xmx1536M", "-jar", "paper.jar", "--nogui"], cwd=str(srv_dir))
    try:
        return proc.wait()
    except KeyboardInterrupt:
        proc.terminate()
        return proc.wait()


if __name__ == "__main__":
    raise SystemExit(main())
