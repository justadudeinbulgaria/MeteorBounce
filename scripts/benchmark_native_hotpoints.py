#!/usr/bin/env python3
"""
Comparative Benchmark: Native C++ SIMD Hotpoint Solver vs Pure Python/JVM Math.
Measures latency, throughput, and speedup factor.
"""

import ctypes
import math
import os
import sys
import time

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIB_PATH = os.path.join(ROOT_DIR, "native", "libfrankenstein_native.dylib")

# -----------------------------------------------------------------------------
# C-ABI Structures
# -----------------------------------------------------------------------------

class NativeSolverParams(ctypes.Structure):
    _fields_ = [
        ("playerX", ctypes.c_double),
        ("playerY", ctypes.c_double),
        ("playerZ", ctypes.c_double),
        ("playerYaw", ctypes.c_float),
        ("playerPitch", ctypes.c_float),
        ("targetMinX", ctypes.c_double),
        ("targetMinY", ctypes.c_double),
        ("targetMinZ", ctypes.c_double),
        ("targetMaxX", ctypes.c_double),
        ("targetMaxY", ctypes.c_double),
        ("targetMaxZ", ctypes.c_double),
        ("targetVelX", ctypes.c_double),
        ("targetVelY", ctypes.c_double),
        ("targetVelZ", ctypes.c_double),
        ("targetEyeHeight", ctypes.c_double),
        ("maxRange", ctypes.c_double),
        ("maxWallRange", ctypes.c_double),
        ("maxFov", ctypes.c_float),
        ("strategy", ctypes.c_int32),
        ("generatorMode", ctypes.c_int32),
        ("throughWalls", ctypes.c_int32),
        ("gcdSensitivity", ctypes.c_float),
        ("predictionTicks", ctypes.c_double),
    ]

class NativeSolverOutput(ctypes.Structure):
    _fields_ = [
        ("hasTarget", ctypes.c_int32),
        ("aimYaw", ctypes.c_float),
        ("aimPitch", ctypes.c_float),
        ("targetX", ctypes.c_double),
        ("targetY", ctypes.c_double),
        ("targetZ", ctypes.c_double),
        ("hotpointType", ctypes.c_int32),
        ("distance", ctypes.c_double),
        ("isVisible", ctypes.c_int32),
        ("deltaLength", ctypes.c_float),
    ]

# -----------------------------------------------------------------------------
# Pure Baseline Implementation (Emulating standard unoptimized math loop)
# -----------------------------------------------------------------------------

def pure_math_solve(px, py, pz, pyaw, ppitch, tmin_x, tmin_y, tmin_z, tmax_x, tmax_y, tmax_z, obstacles):
    # Candidate anatomical points (13 points)
    sx = tmax_x - tmin_x
    sy = tmax_y - tmin_y
    sz = tmax_z - tmin_z

    proportions = [
        (0.5, 0.92, 0.5, 1.35), # HEAD
        (0.5, 0.90, 0.5, 1.20), # EYES
        (0.5, 0.62, 0.5, 1.25), # CHEST
        (0.5, 0.42, 0.5, 1.10), # PELVIS
        (0.5, 0.78, 0.5, 1.05), # NECK
        (0.18, 0.74, 0.5, 0.95),
        (0.82, 0.74, 0.5, 0.95),
        (0.12, 0.40, 0.5, 0.85),
        (0.88, 0.40, 0.5, 0.85),
        (0.32, 0.22, 0.5, 0.90),
        (0.68, 0.22, 0.5, 0.90),
        (0.50, 0.05, 0.5, 0.80),
    ]

    best_score = -1e9
    best_target = None
    best_yaw = 0.0
    best_pitch = 0.0

    for rx, ry, rz, weight in proportions:
        tx = tmin_x + sx * rx
        ty = tmin_y + sy * ry
        tz = tmin_z + sz * rz

        dx = tx - px
        dy = ty - py
        dz = tz - pz
        dist_sq = dx*dx + dy*dy + dz*dz
        dist = math.sqrt(dist_sq)
        if dist > 6.0:
            continue

        # LoS check
        inv_dx = 1.0 / dx if abs(dx) > 1e-6 else 1e9
        inv_dy = 1.0 / dy if abs(dy) > 1e-6 else 1e9
        inv_dz = 1.0 / dz if abs(dz) > 1e-6 else 1e9

        visible = True
        for (ox1, oy1, oz1, ox2, oy2, oz2) in obstacles:
            tx1 = (ox1 - px) * inv_dx
            tx2 = (ox2 - px) * inv_dx
            tmin = min(tx1, tx2)
            tmax = max(tx1, tx2)

            ty1 = (oy1 - py) * inv_dy
            ty2 = (oy2 - py) * inv_dy
            tmin = max(tmin, min(ty1, ty2))
            tmax = min(tmax, max(ty1, ty2))

            tz1 = (oz1 - pz) * inv_dz
            tz2 = (oz2 - pz) * inv_dz
            tmin = max(tmin, min(tz1, tz2))
            tmax = min(tmax, max(tz1, tz2))

            if tmax >= tmin and tmax > 0.0 and tmin < (dist - 0.05):
                visible = False
                break

        if not visible:
            continue

        dist_xz = math.sqrt(dx*dx + dz*dz)
        yaw = math.degrees(math.atan2(dz, dx)) - 90.0
        pitch = -math.degrees(math.atan2(dy, dist_xz))

        delta_yaw = (yaw - pyaw + 180.0) % 360.0 - 180.0
        delta_pitch = pitch - ppitch
        delta_len = math.sqrt(delta_yaw*delta_yaw + delta_pitch*delta_pitch)

        score = (weight * 20.0) + (80.0 if visible else 0.0) - (delta_len * 1.2) - (dist * 1.5)
        if score > best_score:
            best_score = score
            best_target = (tx, ty, tz)
            best_yaw = yaw
            best_pitch = pitch

    return best_target, best_yaw, best_pitch

def run_benchmark():
    print("=" * 65)
    print("Comparative Performance Benchmark: Native C++ vs Baseline")
    print("=" * 65)

    if not os.path.exists(LIB_PATH):
        print(f"Error: {LIB_PATH} not found. Run make in native/ first.")
        sys.exit(1)

    native_lib = ctypes.CDLL(LIB_PATH)
    solve_native = native_lib.solve_hotpoint_native
    solve_native.argtypes = [
        ctypes.POINTER(NativeSolverParams),
        ctypes.POINTER(ctypes.c_double),
        ctypes.c_int32,
        ctypes.POINTER(NativeSolverOutput),
    ]
    solve_native.restype = ctypes.c_int32

    # Benchmark parameters
    params = NativeSolverParams()
    params.playerX = 0.0
    params.playerY = 65.62
    params.playerZ = 0.0
    params.playerYaw = 10.0
    params.playerPitch = -5.0
    params.targetMinX = 1.5
    params.targetMinY = 64.0
    params.targetMinZ = 3.5
    params.targetMaxX = 2.1
    params.targetMaxY = 65.8
    params.targetMaxZ = 4.1
    params.targetVelX = 0.0
    params.targetVelY = 0.0
    params.targetVelZ = 0.0
    params.targetEyeHeight = 1.62
    params.maxRange = 8.0
    params.maxWallRange = 3.0
    params.maxFov = 180.0
    params.strategy = 3
    params.generatorMode = 1 # 13 points
    params.throughWalls = 0
    params.gcdSensitivity = 0.0
    params.predictionTicks = 0.0

    obstacles_raw = [
        1.0, 64.0, 2.0, 2.0, 65.0, 2.5,
        0.0, 63.0, 0.0, 10.0, 64.0, 10.0,
        1.2, 64.0, 2.8, 1.8, 66.0, 3.2
    ]
    obstacles_c = (ctypes.c_double * len(obstacles_raw))(*obstacles_raw)
    obstacles_tuples = [
        (1.0, 64.0, 2.0, 2.0, 65.0, 2.5),
        (0.0, 63.0, 0.0, 10.0, 64.0, 10.0),
        (1.2, 64.0, 2.8, 1.8, 66.0, 3.2)
    ]

    output = NativeSolverOutput()

    # 1. Warmup
    for _ in range(1000):
        solve_native(ctypes.byref(params), obstacles_c, 3, ctypes.byref(output))
        pure_math_solve(0.0, 65.62, 0.0, 10.0, -5.0, 1.5, 64.0, 3.5, 2.1, 65.8, 4.1, obstacles_tuples)

    # 2. Benchmark Native C++
    NATIVE_ITERS = 100000
    t0 = time.perf_counter()
    for _ in range(NATIVE_ITERS):
        solve_native(ctypes.byref(params), obstacles_c, 3, ctypes.byref(output))
    t1 = time.perf_counter()
    native_total_sec = t1 - t0
    native_us_per_op = (native_total_sec / NATIVE_ITERS) * 1e6
    native_qps = NATIVE_ITERS / native_total_sec

    # 3. Benchmark Baseline
    BASE_ITERS = 20000
    t0 = time.perf_counter()
    for _ in range(BASE_ITERS):
        pure_math_solve(0.0, 65.62, 0.0, 10.0, -5.0, 1.5, 64.0, 3.5, 2.1, 65.8, 4.1, obstacles_tuples)
    t1 = time.perf_counter()
    base_total_sec = t1 - t0
    base_us_per_op = (base_total_sec / BASE_ITERS) * 1e6
    base_qps = BASE_ITERS / base_total_sec

    speedup = base_us_per_op / native_us_per_op

    print(f"\n[+] Native C++ SIMD Hotpoint Engine:")
    print(f"    - Iterations : {NATIVE_ITERS:,}")
    print(f"    - Total Time : {native_total_sec*1000.0:.2f} ms")
    print(f"    - Latency    : \033[92m{native_us_per_op:.2f} µs\033[0m ({native_us_per_op*1000.0:.1f} ns) per solve")
    print(f"    - Throughput : \033[92m{native_qps:,.0f} queries/sec\033[0m")

    print(f"\n[+] Baseline Unoptimized Solver:")
    print(f"    - Iterations : {BASE_ITERS:,}")
    print(f"    - Total Time : {base_total_sec*1000.0:.2f} ms")
    print(f"    - Latency    : {base_us_per_op:.2f} µs per solve")
    print(f"    - Throughput : {base_qps:,.0f} queries/sec")

    print("\n" + "=" * 65)
    print(f"\033[92m>>> SPEEDUP FACTOR: {speedup:.1f}x FASTER WITH NATIVE C++ <<<\033[0m")
    print("=" * 65)

if __name__ == "__main__":
    run_benchmark()
