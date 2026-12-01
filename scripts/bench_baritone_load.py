#!/usr/bin/env python3
"""
Baritone chunk-caching load benchmark for MeteorBounce.

Flies the player through freshly generated terrain (teleporting 16 blocks every 0.25 s, so new
chunks stream in constantly, as on an anarchy server) twice: with Performance > NativeBaritone off
and on. A JFR recording of the client counts CPU samples inside Baritone's chunk packing, and the
client's FPS is sampled throughout. Set a high render distance in LiquidBounce/run/options.txt
first (the numbers below were taken at 32).

Usage (client running, in a singleplayer world):  python3 bench_baritone_load.py [seconds]
MB_BENCH_X picks fresh terrain (default 200000), MB_BENCH_NATIVE_FIRST=1 runs the native pass first.
"""

import os
import re
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

from mc_bridge import MCBridgeClient

SECONDS = int(sys.argv[1]) if len(sys.argv) > 1 else 60
JAVA_HOME = subprocess.run(["/usr/libexec/java_home", "-v", "25"], capture_output=True, text=True).stdout.strip() \
    if sys.platform == "darwin" else os.environ.get("JAVA_HOME", "")
JCMD = str(Path(JAVA_HOME, "bin", "jcmd")) if JAVA_HOME else "jcmd"
JFR = str(Path(JAVA_HOME, "bin", "jfr")) if JAVA_HOME else "jfr"
OUT = Path(os.environ.get("MB_ARTIFACT_DIR", Path(__file__).resolve().parent / "artifacts"))


def client_pid() -> str:
    listing = subprocess.run([JCMD, "-l"], capture_output=True, text=True).stdout
    for line in listing.splitlines():
        if "devlaunchinjector" in line or "KnotClient" in line:
            return line.split()[0]
    raise RuntimeError("client JVM not found")


def set_native(c: MCBridgeClient, on: bool) -> None:
    tree = c.get_module_settings("Performance")
    for value in tree["value"]:
        if value["name"] == "NativeBaritone":
            value["value"] = on
    c.set_module_settings("Performance", tree)


def percentile(values, p):
    values = sorted(values)
    return values[max(0, min(len(values) - 1, int(len(values) * p)))] if values else 0


def packing_samples(jfr_file: Path) -> Counter:
    """CPU samples whose stack is inside Baritone's ChunkPacker.pack, split by Java/native path."""
    text = subprocess.run([JFR, "print", "--events", "jdk.ExecutionSample", "--stack-depth", "64", str(jfr_file)],
                          capture_output=True, text=True).stdout
    counts = Counter()
    for event in text.split("jdk.ExecutionSample")[1:]:
        if "baritone.cache.ChunkPacker.pack" not in event:
            continue
        counts["packing"] += 1
        if "NativeChunkPacker" in event:
            counts["native path"] += 1
    counts["all"] = len(re.findall(r"jdk\.ExecutionSample", text))
    return counts


def run(c: MCBridgeClient, pid: str, native: bool, start_x: int) -> dict:
    set_native(c, native)
    c.execute_command("/gamemode creative")
    c.execute_command(f"/tp @s {start_x} 220 0")
    c.set_abilities(flying=True)
    time.sleep(5)
    before = c.request("GET", "/baritone/debug/pack-compare", params={"radius": "0"}).get("liveNativePacks", 0)

    jfr_file = OUT / f"baritone_load_{'native' if native else 'java'}.jfr"
    subprocess.run([JCMD, pid, "JFR.start", "name=baritone", "settings=profile", f"filename={jfr_file}"],
                   capture_output=True)
    fps, x, deadline = [], start_x, time.time() + SECONDS
    while time.time() < deadline:
        x += 16
        c.execute_command(f"/tp @s {x} 220 0")
        fps.append(c.get_client_info().get("fps", 0))
        time.sleep(0.25)
    subprocess.run([JCMD, pid, "JFR.stop", "name=baritone"], capture_output=True)
    after = c.request("GET", "/baritone/debug/pack-compare", params={"radius": "0"}).get("liveNativePacks", 0)

    samples = packing_samples(jfr_file)
    return {
        "mode": "native" if native else "java",
        "blocks flown": x - start_x,
        "packing samples": samples["packing"],
        "of all samples": samples["all"],
        "native packs": after - before,
        "fps median": percentile(fps, 0.5),
        "fps 1% low": percentile(fps, 0.01),
    }


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    c = MCBridgeClient.auto_detect().wait_until_ready()
    pid = client_pid()
    base = int(os.environ.get("MB_BENCH_X", "200000"))
    order = [False, True] if os.environ.get("MB_BENCH_NATIVE_FIRST") != "1" else [True, False]
    results = [run(c, pid, native=mode, start_x=base if i == 0 else -base) for i, mode in enumerate(order)]
    results.sort(key=lambda r: r["mode"] != "java")
    set_native(c, True)
    for r in results:
        print("  ".join(f"{k}={v}" for k, v in r.items()))
    java, native = results
    if java["packing samples"]:
        print(f"packing CPU samples: java {java['packing samples']} -> native {native['packing samples']} "
              f"({native['packing samples'] / java['packing samples']:.0%} of Java)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
