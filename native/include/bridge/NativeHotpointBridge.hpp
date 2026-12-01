#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32) || defined(__CYGWIN__)
  #define FRANKEN_EXPORT __declspec(dllexport)
#else
  #define FRANKEN_EXPORT __attribute__((visibility("default")))
#endif

/**
 * C-ABI Interface for Java/Kotlin JNI & Foreign Function Memory API.
 * High-performance, zero-garbage-collection native hotpoint solver call.
 */

struct NativeSolverParams {
    double playerX;
    double playerY;
    double playerZ;
    float playerYaw;
    float playerPitch;

    double targetMinX;
    double targetMinY;
    double targetMinZ;
    double targetMaxX;
    double targetMaxY;
    double targetMaxZ;
    double targetVelX;
    double targetVelY;
    double targetVelZ;
    double targetEyeHeight;

    double maxRange;
    double maxWallRange;
    float maxFov;
    int32_t strategy;       // 0: Least Delta, 1: Max Damage, 2: Nearest Dist, 3: Hybrid Tactical
    int32_t generatorMode;  // 0: Minimal, 1: Standard, 2: Aggressive
    int32_t throughWalls;   // 0: false, 1: true
    float gcdSensitivity;
    double predictionTicks;
};

struct NativeSolverOutput {
    int32_t hasTarget;
    float aimYaw;
    float aimPitch;
    double targetX;
    double targetY;
    double targetZ;
    int32_t hotpointType;
    double distance;
    int32_t isVisible;
    float deltaLength;
};

/**
 * Solves optimal hotpoint from raw parameter structures.
 * 
 * @param params Input player and target parameters
 * @param obstaclesFlat Flat array of obstacle AABBs (minX, minY, minZ, maxX, maxY, maxZ, ...)
 * @param obstacleCount Number of AABB boxes in obstaclesFlat
 * @param output Result structure
 * @return 1 on success, 0 on failure / no target
 */
FRANKEN_EXPORT int32_t solve_hotpoint_native(
    const NativeSolverParams* params,
    const double* obstaclesFlat,
    int32_t obstacleCount,
    NativeSolverOutput* output
);

/**
 * Computes humanized Bezier smoothed rotation with Minecraft mouse sensitivity GCD snapping.
 */
FRANKEN_EXPORT void native_solve_human_rotation(
    float curYaw, float curPitch,
    float targetYaw, float targetPitch,
    float progress,
    float sensitivity,
    float jitterAmplitude,
    float* outYaw, float* outPitch
);

#ifdef __cplusplus
}
#endif
