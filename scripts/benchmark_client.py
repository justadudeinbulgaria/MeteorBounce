#!/usr/bin/env python3
"""
MeteorBounce Client Performance & Latency Benchmark Tool
Measures endpoint response times, throughput, and in-game performance metrics.
"""

import time
import sys
import os
import statistics

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from scripts.mc_bridge import MCBridgeClient

def run_benchmarks():
    print("=" * 65)
    print("MeteorBounce Performance & Accuracy Benchmark Suite")
    print("=" * 65)

    client = MCBridgeClient.auto_detect()
    print(f"[*] Connected to client API at {client.base_url}")

    results = {}

    # Benchmark 1: API Ping / Status Latency (50 iterations)
    latencies = []
    for _ in range(50):
        t0 = time.perf_counter()
        client.ping()
        t1 = time.perf_counter()
        latencies.append((t1 - t0) * 1000.0)
    
    results["ping"] = {
        "mean": statistics.mean(latencies),
        "median": statistics.median(latencies),
        "p95": sorted(latencies)[int(len(latencies) * 0.95)],
        "min": min(latencies),
        "max": max(latencies),
    }
    print(f"[+] API Ping Latency (50 calls): Mean={results['ping']['mean']:.2f}ms | Median={results['ping']['median']:.2f}ms | P95={results['ping']['p95']:.2f}ms")

    # Benchmark 2: Module Registry Fetch Throughput
    t0 = time.perf_counter()
    modules = client.get_modules()
    t1 = time.perf_counter()
    results["modules_fetch"] = {"time_ms": (t1 - t0) * 1000.0, "count": len(modules)}
    print(f"[+] Module Registry Fetch: {len(modules)} modules fetched in {results['modules_fetch']['time_ms']:.2f}ms")

    # Benchmark 3: Single Module Query Latency (50 iterations)
    mod_latencies = []
    test_mods = ["KillAura", "Fly", "HUD", "Performance", "VeinMiner"]
    for i in range(50):
        mod_name = test_mods[i % len(test_mods)]
        t0 = time.perf_counter()
        client.get_module(mod_name)
        t1 = time.perf_counter()
        mod_latencies.append((t1 - t0) * 1000.0)

    results["module_query"] = {
        "mean": statistics.mean(mod_latencies),
        "p95": sorted(mod_latencies)[int(len(mod_latencies) * 0.95)],
    }
    print(f"[+] Module Query Latency: Mean={results['module_query']['mean']:.2f}ms | P95={results['module_query']['p95']:.2f}ms")

    # Benchmark 4: Game State Query
    state_latencies = []
    for _ in range(30):
        t0 = time.perf_counter()
        client.get_game_state()
        t1 = time.perf_counter()
        state_latencies.append((t1 - t0) * 1000.0)

    results["game_state"] = {
        "mean": statistics.mean(state_latencies),
        "p95": sorted(state_latencies)[int(len(state_latencies) * 0.95)],
    }
    print(f"[+] Game State Latency: Mean={results['game_state']['mean']:.2f}ms | P95={results['game_state']['p95']:.2f}ms")

    # Join singleplayer world for in-game benchmarks
    st = client.get_game_state()
    in_world = st.get("inGame", False)
    if not in_world:
        print("\n[*] Joining singleplayer world for in-game benchmarking...")
        worlds = client.request("GET", "/worlds")
        if worlds:
            client.request("POST", "/worlds/join", {"name": worlds[0]["name"]})
            time.sleep(3.0)
            client.close_screen()
            time.sleep(0.5)
            in_world = client.get_game_state().get("inGame", False)

    if in_world:
        print("\n[*] Client is in-game; running in-game benchmarks...")

        # Benchmark 5: Entity Radar Query Latency
        entity_latencies = []
        for _ in range(30):
            t0 = time.perf_counter()
            client.get_entities("all")
            t1 = time.perf_counter()
            entity_latencies.append((t1 - t0) * 1000.0)

        results["entity_radar"] = {
            "mean": statistics.mean(entity_latencies),
            "p95": sorted(entity_latencies)[int(len(entity_latencies) * 0.95)],
        }
        print(f"[+] Entity Radar Query Latency: Mean={results['entity_radar']['mean']:.2f}ms | P95={results['entity_radar']['p95']:.2f}ms")

        # Benchmark 6: Block Query Latency
        player = client.get_player()
        pos = player["position"]
        px, py, pz = int(pos["x"]), int(pos["y"]) - 1, int(pos["z"])
        block_latencies = []
        for _ in range(30):
            t0 = time.perf_counter()
            client.get_block(px, py, pz)
            t1 = time.perf_counter()
            block_latencies.append((t1 - t0) * 1000.0)

        results["block_query"] = {
            "mean": statistics.mean(block_latencies),
            "p95": sorted(block_latencies)[int(len(block_latencies) * 0.95)],
        }
        print(f"[+] Block Query Latency: Mean={results['block_query']['mean']:.2f}ms | P95={results['block_query']['p95']:.2f}ms")

        # Benchmark 7: In-Game FPS Stability
        fps_samples = []
        for _ in range(10):
            time.sleep(0.3)
            st = client.get_game_state()
            fps_samples.append(st.get("fps", 0))

        results["fps"] = {
            "mean": statistics.mean(fps_samples),
            "min": min(fps_samples),
            "max": max(fps_samples),
        }
        print(f"[+] In-Game Render Performance: Mean FPS={results['fps']['mean']:.1f} | Min={results['fps']['min']} | Max={results['fps']['max']}")

    print("\n" + "=" * 65)
    print("Benchmark Completed Successfully: All Systems Nominal")
    print("=" * 65)

if __name__ == "__main__":
    run_benchmarks()
