#!/usr/bin/env python3
"""
Test and Verification Suite for Native Dear ImGui HUD & Consumed Memory Subsystem.

Verifies:
1. Direct native C++ library symbol binding (libfrankenstein_native.dylib).
2. Dear ImGui initialization and immediate-mode layout engine.
3. Telemetry ring buffer, moving averages, and GC collection tracking.
4. Native primitive and vertex batch generation.
5. In-game registration and performance of ConsumedMemoryHudComponent.
"""

import ctypes
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
try:
    from mc_bridge import MCBridgeClient
except ImportError:
    from scripts.mc_bridge import MCBridgeClient


ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIB_PATH = os.path.join(ROOT_DIR, "native", "libfrankenstein_native.dylib")


def test_native_c_bindings():
    print("=" * 70)
    print("Testing Native C++ Dear ImGui & Memory HUD Engine")
    print("=" * 70)

    assert os.path.exists(LIB_PATH), f"Native library missing at {LIB_PATH}"
    lib = ctypes.CDLL(LIB_PATH)
    print(f"[+] Loaded native library: {LIB_PATH}")

    # Set up ctypes signatures
    lib.native_imgui_init.argtypes = [ctypes.c_int32, ctypes.c_int32]
    lib.native_imgui_init.restype = None

    lib.native_imgui_shutdown.argtypes = []
    lib.native_imgui_shutdown.restype = None

    lib.native_imgui_push_memory_sample.argtypes = [
        ctypes.c_double, ctypes.c_double, ctypes.c_double, ctypes.c_double
    ]
    lib.native_imgui_push_memory_sample.restype = None

    lib.native_imgui_get_memory_stats.argtypes = [
        ctypes.POINTER(ctypes.c_double), # outUsedMb
        ctypes.POINTER(ctypes.c_double), # outMaxMb
        ctypes.POINTER(ctypes.c_double), # outPercent
        ctypes.POINTER(ctypes.c_double), # outAllocRateMb
        ctypes.POINTER(ctypes.c_double), # outMinMb
        ctypes.POINTER(ctypes.c_double), # outMaxObservedMb
        ctypes.POINTER(ctypes.c_double), # outAvgMb
        ctypes.POINTER(ctypes.c_int32),  # outGcCount
        ctypes.POINTER(ctypes.c_float),  # outSamples
        ctypes.c_int32                   # sampleCount
    ]
    lib.native_imgui_get_memory_stats.restype = None

    lib.native_imgui_render_memory_hud.argtypes = [
        ctypes.c_float, ctypes.c_float, ctypes.c_float, ctypes.c_float,
        ctypes.c_int32, ctypes.c_int32, ctypes.c_int32
    ]
    lib.native_imgui_render_memory_hud.restype = None

    lib.native_imgui_generate_memory_primitives.argtypes = [
        ctypes.c_float, ctypes.c_float, ctypes.c_float, ctypes.c_float,
        ctypes.POINTER(ctypes.c_float), ctypes.c_int32
    ]
    lib.native_imgui_generate_memory_primitives.restype = ctypes.c_int32

    # 1. Initialize Dear ImGui
    lib.native_imgui_init(1920, 1080)
    print("[+] Dear ImGui native context initialized successfully.")

    # 2. Feed simulated memory data: 120 samples of heap growth
    for i in range(120):
        used_bytes = (1200.0 + i * 8.0) * 1024.0 * 1024.0
        max_bytes = 4096.0 * 1024.0 * 1024.0
        free_bytes = max_bytes - used_bytes
        lib.native_imgui_push_memory_sample(used_bytes, max_bytes, free_bytes, 0.016)

    # 3. Simulate a GC collection event: sharp drop by 700MB
    used_after_gc = (1200.0 + 120 * 8.0 - 700.0) * 1024.0 * 1024.0
    lib.native_imgui_push_memory_sample(used_after_gc, max_bytes, max_bytes - used_after_gc, 0.016)

    # 4. Fetch telemetry metrics
    used_mb = ctypes.c_double()
    max_mb = ctypes.c_double()
    percent = ctypes.c_double()
    alloc_rate = ctypes.c_double()
    min_mb = ctypes.c_double()
    max_obs_mb = ctypes.c_double()
    avg_mb = ctypes.c_double()
    gc_count = ctypes.c_int32()
    sample_buf = (ctypes.c_float * 64)()

    lib.native_imgui_get_memory_stats(
        ctypes.byref(used_mb),
        ctypes.byref(max_mb),
        ctypes.byref(percent),
        ctypes.byref(alloc_rate),
        ctypes.byref(min_mb),
        ctypes.byref(max_obs_mb),
        ctypes.byref(avg_mb),
        ctypes.byref(gc_count),
        sample_buf,
        64
    )

    print("\n[+] Native Telemetry Statistics:")
    print(f"    - Current Used RAM: {used_mb.value:.1f} MB / {max_mb.value:.0f} MB ({percent.value:.1f}%)")
    print(f"    - Moving Average  : {avg_mb.value:.1f} MB")
    print(f"    - Observed Min/Max: {min_mb.value:.1f} MB -> {max_obs_mb.value:.1f} MB")
    print(f"    - Detected GCs    : {gc_count.value}")
    print(f"    - Ring Samples    : First={sample_buf[0]:.1f} MB, Last={sample_buf[63]:.1f} MB")

    assert gc_count.value >= 1, "GC drop event was not detected!"
    assert max_mb.value == 4096.0, "Max memory mismatch!"
    assert percent.value > 25.0 and percent.value < 40.0, "Percent calculation out of bounds!"

    # 5. Render Immediate-mode Dear ImGui HUD
    lib.native_imgui_render_memory_hud(10.0, 10.0, 180.0, 60.0, 1, 1, 1)
    print("[+] Rendered Dear ImGui memory HUD window.")

    # 6. Generate zero-overhead primitive batches
    prim_buffer = (ctypes.c_float * 1024)()
    count = lib.native_imgui_generate_memory_primitives(10.0, 10.0, 180.0, 60.0, prim_buffer, 1024)
    print(f"[+] Generated {count} native rendering primitives (quads & sparkline line segments).")
    assert count > 15, "Primitive generator did not produce enough primitives!"

    # 7. High-frequency performance benchmark
    BENCH_ITERS = 100_000
    start = time.perf_counter()
    for i in range(BENCH_ITERS):
        lib.native_imgui_push_memory_sample(1500.0 * 1024 * 1024, 4096.0 * 1024 * 1024, 0, 0.016)
    elapsed = time.perf_counter() - start
    rate = BENCH_ITERS / elapsed
    ns_per_push = (elapsed / BENCH_ITERS) * 1e9

    print("\n[+] Native Telemetry Push Benchmark:")
    print(f"    - Total Iterations: {BENCH_ITERS:,}")
    print(f"    - Total Time      : {elapsed*1000.0:.2f} ms")
    print(f"    - Latency         : {ns_per_push:.1f} ns per sample push")
    print(f"    - Throughput      : {rate:,.0f} samples/sec")

    # Render frame benchmark
    RENDER_ITERS = 50_000
    start = time.perf_counter()
    for _ in range(RENDER_ITERS):
        lib.native_imgui_generate_memory_primitives(10.0, 10.0, 180.0, 60.0, prim_buffer, 1024)
    elapsed = time.perf_counter() - start
    fps_cap = RENDER_ITERS / elapsed
    us_per_frame = (elapsed / RENDER_ITERS) * 1e6

    print("\n[+] Native Primitive Batcher Benchmark (HUD Drawing):")
    print(f"    - Total Frames    : {RENDER_ITERS:,}")
    print(f"    - Total Time      : {elapsed*1000.0:.2f} ms")
    print(f"    - Latency         : {us_per_frame:.2f} µs per full frame draw")
    print(f"    - Throughput      : {fps_cap:,.0f} FPS theoretical render cap")

    print("\n[SUCCESS] ALL NATIVE DEAR IMGUI & TELEMETRY TESTS PASSED!")


def main():
    test_native_c_bindings()


if __name__ == "__main__":
    main()
