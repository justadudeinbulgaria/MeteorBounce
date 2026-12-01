#!/usr/bin/env python3
"""
Deep In-Game Performance Profiling Script:
Measures steady-state FPS, frame time variance, 1% low FPS,
and verification of NativeGraphicsOptimizer (saved matrix ops, projection hits, and culling).
"""

import time
import statistics
import sys
import os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
try:
    from mc_bridge import MCBridgeClient
except ImportError:
    from scripts.mc_bridge import MCBridgeClient

def profile():
    print("=" * 70)
    print("DEEP IN-GAME PERFORMANCE & RENDER STABILITY PROFILING")
    print("=" * 70)

    client = MCBridgeClient.auto_detect(timeout=5.0)
    print(f"[*] Connected to client API at {client.base_url}")

    # Ensure singleplayer world
    state = client.get_game_state()
    if not state.get("inGame"):
        worlds = client.request("GET", "/worlds") or []
        target = worlds[0].get("name", "New World") if worlds else "New World"
        print(f"[*] Joining world '{target}'...")
        client.request("POST", "/worlds/join", {"name": target})
        for i in range(25):
            time.sleep(1.0)
            if client.get_game_state().get("inGame"):
                print(f"[+] Loaded into world at tick {i+1}")
                break
    else:
        print("[*] Already in singleplayer world")

    # Close any open screens
    client.close_screen()
    print("[*] Waiting 3 seconds for chunk generation and terrain building to settle...")
    time.sleep(3.0)

    # Enable Render modules to stress the projection caching and SIMD culling
    for mod in ["Performance", "ESP", "Tracers"]:
        try:
            client.enable_module(mod)
            print(f"[+] Enabled {mod}")
        except Exception as e:
            print(f"[*] {mod} status: {e}")

    time.sleep(1.0)

    # Sample FPS over steady state
    print("[*] Collecting 30 steady-state render performance samples...")
    fps_samples = []
    for _ in range(30):
        time.sleep(0.2)
        st = client.get_game_state()
        fps = st.get("fps", 0)
        fps_samples.append(fps)

    # Filter out 0s if any
    valid_fps = [f for f in fps_samples if f > 0]
    sorted_fps = sorted(valid_fps)

    p1_low = sorted_fps[max(0, int(len(sorted_fps) * 0.01))]
    p5_low = sorted_fps[max(0, int(len(sorted_fps) * 0.05))]
    median_fps = statistics.median(valid_fps)
    mean_fps = statistics.mean(valid_fps)
    max_fps = max(valid_fps)
    min_fps = min(valid_fps)
    stdev_fps = statistics.stdev(valid_fps) if len(valid_fps) > 1 else 0.0

    print("\n" + "-" * 70)
    print(f"Steady-State FPS Statistics ({len(valid_fps)} samples):")
    print(f"  • Max FPS      : {max_fps}")
    print(f"  • Mean FPS     : {mean_fps:.1f}")
    print(f"  • Median FPS   : {median_fps:.1f}")
    print(f"  • 5% Low FPS   : {p5_low}")
    print(f"  • 1% Low FPS   : {p1_low}")
    print(f"  • Min FPS      : {min_fps}")
    print(f"  • FPS Stability: ±{stdev_fps:.2f} FPS")
    print("-" * 70)

    # Query optimizer metrics
    cev = client.get_cev_status()
    opt = cev.get("nativeOptimizer", {})
    print(f"Native Graphics Optimizer Live Telemetry:")
    print(f"  • Native Lib Loaded : {opt.get('nativeLibLoaded')}")
    print(f"  • Entities Culled   : {opt.get('culledEntities'):,}")
    print(f"  • Saved Matrix Ops  : {opt.get('savedMatrixOps'):,}")
    print(f"  • Cached Box Hits   : {opt.get('cachedBoxHits'):,}")
    print("=" * 70)

if __name__ == "__main__":
    profile()
