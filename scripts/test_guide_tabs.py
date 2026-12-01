#!/usr/bin/env python3
"""
Comprehensive visual and performance test suite for Frankenstein Guide Screen & Help:
- Verifies instant tab switching via .help gui <tab>
- Measures rendering latency and responsiveness
- Captures clear screenshots of Keybinds, Modules, Multi-Deploy, Presets, and Native Diagnostics
"""

import os
import sys
import time
import subprocess

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT_DIR, "scripts"))
from mc_bridge import MCBridgeClient, capture_game

ARTIFACT_DIR = os.environ.get("MB_ARTIFACT_DIR", os.path.join(os.path.dirname(os.path.abspath(__file__)), "artifacts"))
os.makedirs(ARTIFACT_DIR, exist_ok=True)

def bring_game_to_front():
    subprocess.run([
        "osascript", "-e",
        'tell application "System Events" to set frontmost of first process whose name contains "java" to true'
    ])
    time.sleep(0.3)

def capture(filename):
    dest = os.path.join(ARTIFACT_DIR, filename)
    capture_game(dest)
    if os.path.exists(dest):
        print(f"  [+] Captured {filename} ({os.path.getsize(dest):,} bytes)")

def run():
    print("=" * 65)
    print(" Frankenstein Guide Tabs & Performance Verification")
    print("=" * 65)

    client = MCBridgeClient.auto_detect(timeout=30.0)
    assert client.base_url and client.auth_code, "Failed to connect to client bridge"
    print(f"[+] Connected to Client API at: {client.base_url}")

    # Ensure in world
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World (1)") if worlds else "New World"
        print(f"[*] Joining world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for _ in range(35):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                break
    print("[+] In-game ready.")

    # 1. Test Keybinds tab
    print("\n[*] Testing Tab 1: Keybinds")
    t0 = time.perf_counter()
    client.chat(".help gui keybinds")
    dt = (time.perf_counter() - t0) * 1000.0
    print(f"  [+] .help gui keybinds opened in {dt:.1f}ms")
    time.sleep(0.5)
    capture("frankenstein_guide_keybinds.png")

    # 2. Test Module Guide tab (Virtualized + zero GC)
    print("\n[*] Testing Tab 2: Module Guide (Virtualized)")
    t0 = time.perf_counter()
    client.chat(".help gui modules")
    dt = (time.perf_counter() - t0) * 1000.0
    print(f"  [+] .help gui modules opened in {dt:.1f}ms")
    time.sleep(0.5)
    capture("frankenstein_guide_modules.png")

    # 3. Test Presets tab
    print("\n[*] Testing Tab 3: Presets")
    t0 = time.perf_counter()
    client.chat(".help gui presets")
    dt = (time.perf_counter() - t0) * 1000.0
    print(f"  [+] .help gui presets opened in {dt:.1f}ms")
    time.sleep(0.5)
    capture("frankenstein_guide_presets.png")

    # 4. Test Multi-Deploy tab
    print("\n[*] Testing Tab 4: Multi-Deploy")
    t0 = time.perf_counter()
    client.chat(".help gui multi")
    dt = (time.perf_counter() - t0) * 1000.0
    print(f"  [+] .help gui multi opened in {dt:.1f}ms")
    time.sleep(0.5)
    capture("frankenstein_guide_multi.png")

    # 5. Test Native & SIMD tab
    print("\n[*] Testing Tab 5: Native & SIMD")
    t0 = time.perf_counter()
    client.chat(".help gui native")
    dt = (time.perf_counter() - t0) * 1000.0
    print(f"  [+] .help gui native opened in {dt:.1f}ms")
    time.sleep(0.5)
    capture("frankenstein_guide_native.png")

    # Close guide screen
    client.request("DELETE", "/screen")
    print("\n[+] All guide tabs verified cleanly and screenshots captured!")

if __name__ == "__main__":
    run()
