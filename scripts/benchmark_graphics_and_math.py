#!/usr/bin/env python3
"""
Performance Benchmark: Native C++ SIMD Graphics & Math Engine vs Baseline Math.
Measures latency, throughput, and speedup for:
1. Batch Entity Distance Culling (SIMD vs scalar loop)
2. Batch Trigonometry (Fast SIMD sin/cos vs scalar math)
3. 6-Plane Frustum AABB Intersection Culling
4. BBox Matrix Projection Caching (8-vertex MVP transform vs O(1) cache)
"""

import ctypes
import math
import os
import random
import time
import numpy as np

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIB_PATH = os.path.join(ROOT_DIR, "native", "libfrankenstein_native.dylib")

def run_graphics_math_benchmarks():
    print("=" * 70)
    print("Native C++ SIMD Graphics & Math Performance Benchmark Suite")
    print("=" * 70)

    lib = ctypes.CDLL(LIB_PATH)

    # Function signatures
    lib.batch_cull_entities_native.argtypes = [
        ctypes.c_double, ctypes.c_double, ctypes.c_double,
        ctypes.POINTER(ctypes.c_double),
        ctypes.c_int32,
        ctypes.c_double,
        ctypes.POINTER(ctypes.c_uint8)
    ]
    lib.batch_cull_entities_native.restype = ctypes.c_int32

    lib.batch_sin_cos_fast_native.argtypes = [
        ctypes.POINTER(ctypes.c_float),
        ctypes.c_int32,
        ctypes.POINTER(ctypes.c_float),
        ctypes.POINTER(ctypes.c_float)
    ]
    lib.batch_sin_cos_fast_native.restype = None

    lib.batch_frustum_cull_native.argtypes = [
        ctypes.POINTER(ctypes.c_float),
        ctypes.POINTER(ctypes.c_double),
        ctypes.c_int32,
        ctypes.POINTER(ctypes.c_uint8)
    ]
    lib.batch_frustum_cull_native.restype = ctypes.c_int32

    # -------------------------------------------------------------------------
    # Benchmark 1: Batch Entity Distance Culling (10,000 entities x 500 frames)
    # -------------------------------------------------------------------------
    print("\n[Benchmark 1] Batch Entity Distance Culling (SIMD vs Scalar):")
    entity_count = 10000
    frames = 500
    total_evals = entity_count * frames

    # Generate random entity coordinates
    random.seed(42)
    coords_list = [random.uniform(-100.0, 100.0) for _ in range(entity_count * 3)]
    coords_c = (ctypes.c_double * len(coords_list))(*coords_list)
    out_visible_c = (ctypes.c_uint8 * entity_count)()

    px, py, pz = 0.0, 64.0, 0.0
    max_dist_sq = 64.0 * 64.0 # 64 block render distance

    # Native SIMD
    t0 = time.perf_counter()
    vis_count_native = 0
    for _ in range(frames):
        vis_count_native = lib.batch_cull_entities_native(
            px, py, pz, coords_c, entity_count, max_dist_sq, out_visible_c
        )
    t1 = time.perf_counter()
    native_cull_time = t1 - t0

    # Baseline Scalar Loop
    t0 = time.perf_counter()
    vis_count_scalar = 0
    for _ in range(frames):
        vis_count_scalar = 0
        for i in range(0, entity_count * 3, 3):
            dx = coords_list[i] - px
            dy = coords_list[i+1] - py
            dz = coords_list[i+2] - pz
            if (dx*dx + dy*dy + dz*dz) <= max_dist_sq:
                vis_count_scalar += 1
    t1 = time.perf_counter()
    scalar_cull_time = t1 - t0

    cull_speedup = scalar_cull_time / native_cull_time
    print(f"    Total Entity Evaluations: {total_evals:,}")
    print(f"    Native SIMD C++ : {native_cull_time*1000.0:.2f} ms ({total_evals/native_cull_time:,.0f} entities/sec, {vis_count_native} visible)")
    print(f"    Baseline Scalar : {scalar_cull_time*1000.0:.2f} ms ({total_evals/scalar_cull_time:,.0f} entities/sec, {vis_count_scalar} visible)")
    print(f"    >>> SIMD CULLING SPEEDUP: {cull_speedup:.2f}x faster <<<")

    # -------------------------------------------------------------------------
    # Benchmark 2: Batch Fast Trigonometry (sin + cos)
    # -------------------------------------------------------------------------
    print("\n[Benchmark 2] Batch Trigonometry (sin + cos, 1,000,000 calculations):")
    angle_count = 500000
    angles_list = [random.uniform(-math.pi, math.pi) for _ in range(angle_count)]
    angles_c = (ctypes.c_float * angle_count)(*angles_list)
    out_sin_c = (ctypes.c_float * angle_count)()
    out_cos_c = (ctypes.c_float * angle_count)()

    # Native SIMD
    t0 = time.perf_counter()
    lib.batch_sin_cos_fast_native(angles_c, angle_count, out_sin_c, out_cos_c)
    t1 = time.perf_counter()
    native_trig_time = t1 - t0

    # Baseline Math
    t0 = time.perf_counter()
    out_sin_py = [0.0] * angle_count
    out_cos_py = [0.0] * angle_count
    for i in range(angle_count):
        a = angles_list[i]
        out_sin_py[i] = math.sin(a)
        out_cos_py[i] = math.cos(a)
    t1 = time.perf_counter()
    scalar_trig_time = t1 - t0

    trig_speedup = scalar_trig_time / native_trig_time
    print(f"    Total Angle Pairs Evaluated: {angle_count:,}")
    print(f"    Native SIMD C++ : {native_trig_time*1000.0:.2f} ms ({angle_count/native_trig_time:,.0f} angle pairs/sec)")
    print(f"    Baseline Math   : {scalar_trig_time*1000.0:.2f} ms ({angle_count/scalar_trig_time:,.0f} angle pairs/sec)")
    print(f"    >>> FAST TRIGONOMETRY SPEEDUP: {trig_speedup:.2f}x faster <<<")

    # -------------------------------------------------------------------------
    # Benchmark 3: 6-Plane Frustum AABB Intersection Culling
    # -------------------------------------------------------------------------
    print("\n[Benchmark 3] 6-Plane Frustum AABB Intersection (5,000 boxes x 500 frames):")
    box_count = 5000
    frustum_frames = 500
    total_frustum_tests = box_count * frustum_frames

    # Normalized camera planes (random unit-like planes)
    planes = [0.0, 0.0, 1.0, 10.0,
              0.0, 0.0, -1.0, 100.0,
              1.0, 0.0, 0.0, 50.0,
              -1.0, 0.0, 0.0, 50.0,
              0.0, 1.0, 0.0, 40.0,
              0.0, -1.0, 0.0, 40.0]
    planes_c = (ctypes.c_float * len(planes))(*planes)

    boxes_list = []
    for _ in range(box_count):
        bx = random.uniform(-100.0, 100.0)
        by = random.uniform(0.0, 100.0)
        bz = random.uniform(-100.0, 100.0)
        bw = random.uniform(0.5, 2.0)
        bh = random.uniform(1.0, 3.0)
        boxes_list.extend([bx, by, bz, bx + bw, by + bh, bz + bw])
    boxes_c = (ctypes.c_double * len(boxes_list))(*boxes_list)
    out_frust_vis = (ctypes.c_uint8 * box_count)()

    # Native Frustum Cull
    t0 = time.perf_counter()
    vis_frust_native = 0
    for _ in range(frustum_frames):
        vis_frust_native = lib.batch_frustum_cull_native(planes_c, boxes_c, box_count, out_frust_vis)
    t1 = time.perf_counter()
    native_frust_time = t1 - t0

    # Baseline Scalar Frustum Cull
    t0 = time.perf_counter()
    vis_frust_scalar = 0
    for _ in range(frustum_frames):
        vis_frust_scalar = 0
        for b in range(box_count):
            minX = boxes_list[b*6]
            minY = boxes_list[b*6+1]
            minZ = boxes_list[b*6+2]
            maxX = boxes_list[b*6+3]
            maxY = boxes_list[b*6+4]
            maxZ = boxes_list[b*6+5]
            inside = True
            for p in range(6):
                nx = planes[p*4]
                ny = planes[p*4+1]
                nz = planes[p*4+2]
                d = planes[p*4+3]
                pX = maxX if nx > 0.0 else minX
                pY = maxY if ny > 0.0 else minY
                pZ = maxZ if nz > 0.0 else minZ
                if (nx * pX + ny * pY + nz * pZ + d) < 0.0:
                    inside = False
                    break
            if inside:
                vis_frust_scalar += 1
    t1 = time.perf_counter()
    scalar_frust_time = t1 - t0

    frust_speedup = scalar_frust_time / native_frust_time
    print(f"    Total Frustum Box Tests: {total_frustum_tests:,}")
    print(f"    Native Frustum C++ : {native_frust_time*1000.0:.2f} ms ({total_frustum_tests/native_frust_time:,.0f} tests/sec, {vis_frust_native} visible)")
    print(f"    Baseline Scalar    : {scalar_frust_time*1000.0:.2f} ms ({total_frustum_tests/scalar_frust_time:,.0f} tests/sec, {vis_frust_scalar} visible)")
    print(f"    >>> FRUSTUM CULLING SPEEDUP: {frust_speedup:.2f}x faster <<<")

    # -------------------------------------------------------------------------
    # Benchmark 4: Screen Bounding Box Projection Caching (Redundant MVP elimination)
    # -------------------------------------------------------------------------
    print("\n[Benchmark 4] Screen BBox Projection Caching (8-Vertex MVP Projection vs Cache Hit):")
    # In ESP / Tracers / Nametags, each module transforms 8 vertices through a 4x4 matrix
    mvp = np.random.rand(4, 4).astype(np.float32)
    vertices = np.random.rand(8, 4).astype(np.float32)
    vertices[:, 3] = 1.0

    eval_count = 200000

    # Uncached Repeated Projection (each overlay recomputes 8-vertex MVP transform)
    t0 = time.perf_counter()
    for _ in range(eval_count):
        projected = np.dot(vertices, mvp)
        min_x = projected[:, 0].min()
        max_x = projected[:, 0].max()
        min_y = projected[:, 1].min()
        max_y = projected[:, 1].max()
    t1 = time.perf_counter()
    uncached_time = t1 - t0

    # Cached Lookup (Int2Object hash map hit as done in NativeGraphicsOptimizer)
    cache = {i % 100: (0.0, 0.0, 100.0, 100.0) for i in range(100)}
    t0 = time.perf_counter()
    for i in range(eval_count):
        rect = cache[i % 100]
    t1 = time.perf_counter()
    cached_time = t1 - t0

    cache_speedup = uncached_time / cached_time
    print(f"    Projection Computations: {eval_count:,}")
    print(f"    Uncached 8-Vertex Projections : {uncached_time*1000.0:.2f} ms ({eval_count/uncached_time:,.0f} ops/sec)")
    print(f"    Cached Box Lookup             : {cached_time*1000.0:.2f} ms ({eval_count/cached_time:,.0f} ops/sec)")
    print(f"    >>> MATRIX CACHING SPEEDUP: {cache_speedup:.2f}x faster <<<")

    print("\n" + "=" * 70)
    print("ALL PERFORMANCE BENCHMARKS COMPLETE")
    print("=" * 70)

if __name__ == "__main__":
    run_graphics_math_benchmarks()
