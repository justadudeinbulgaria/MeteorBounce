#include "../../include/bridge/NativeHotpointBridge.hpp"
#include "../../include/hotpoint/HotpointSolver.hpp"
#include "../../include/math/RotationEngine.hpp"
#include <vector>

using namespace frankenstein;
using namespace frankenstein::math;
using namespace frankenstein::hotpoint;

static RotationEngine g_rotationEngine;

extern "C" {

FRANKEN_EXPORT int32_t solve_hotpoint_native(
    const NativeSolverParams* params,
    const double* obstaclesFlat,
    int32_t obstacleCount,
    NativeSolverOutput* output
) {
    if (!params || !output) return 0;

    // 1. Setup Solver Config
    SolverConfig config;
    config.maxRange = params->maxRange > 0 ? params->maxRange : 6.0;
    config.maxWallRange = params->maxWallRange > 0 ? params->maxWallRange : 3.0;
    config.maxFov = params->maxFov > 0 ? params->maxFov : 180.0f;
    config.strategy = static_cast<TargetStrategy>(params->strategy);
    config.generatorMode = static_cast<GeneratorMode>(params->generatorMode);
    config.throughWallsAllowed = params->throughWalls != 0;
    config.gcdSensitivity = params->gcdSensitivity;
    config.predictionTicks = params->predictionTicks;

    HotpointSolver solver(config);

    // 2. Unpack Player & Target Data
    Vec3 eyesPos{params->playerX, params->playerY, params->playerZ};
    Rotation currentRot{params->playerYaw, params->playerPitch};

    AABB targetBox{
        params->targetMinX, params->targetMinY, params->targetMinZ,
        params->targetMaxX, params->targetMaxY, params->targetMaxZ
    };
    Vec3 targetVel{params->targetVelX, params->targetVelY, params->targetVelZ};
    double targetEyeHeight = params->targetEyeHeight > 0 ? params->targetEyeHeight : 1.62;

    // 3. Unpack Obstacles
    std::vector<AABB> obstacles;
    if (obstaclesFlat && obstacleCount > 0) {
        obstacles.reserve(obstacleCount);
        for (int32_t i = 0; i < obstacleCount; ++i) {
            int32_t base = i * 6;
            obstacles.emplace_back(
                obstaclesFlat[base + 0], obstaclesFlat[base + 1], obstaclesFlat[base + 2],
                obstaclesFlat[base + 3], obstaclesFlat[base + 4], obstaclesFlat[base + 5]
            );
        }
    }

    // 4. Solve
    SolvedHotpointResult res = solver.solveTarget(
        eyesPos,
        currentRot,
        targetBox,
        targetVel,
        targetEyeHeight,
        obstacles
    );

    // 5. Populate Output
    if (res.hasTarget) {
        output->hasTarget = 1;
        output->aimYaw = res.targetRotation.yaw;
        output->aimPitch = res.targetRotation.pitch;
        output->targetX = res.selectedHotpoint.position.x;
        output->targetY = res.selectedHotpoint.position.y;
        output->targetZ = res.selectedHotpoint.position.z;
        output->hotpointType = static_cast<int32_t>(res.selectedHotpoint.type);
        output->distance = res.targetDistance;
        output->isVisible = res.isVisible ? 1 : 0;
        output->deltaLength = res.rotationDelta.deltaLengthTo(Rotation(0, 0));
        return 1;
    } else {
        output->hasTarget = 0;
        return 0;
    }
}

FRANKEN_EXPORT void native_solve_human_rotation(
    float curYaw, float curPitch,
    float targetYaw, float targetPitch,
    float progress,
    float sensitivity,
    float jitterAmplitude,
    float* outYaw, float* outPitch
) {
    if (!outYaw || !outPitch) return;

    Rotation cur(curYaw, curPitch, true);
    Rotation tgt(targetYaw, targetPitch, true);

    Rotation result = g_rotationEngine.stepHumanRotation(cur, tgt, progress, sensitivity, jitterAmplitude);
    *outYaw = result.yaw;
    *outPitch = result.pitch;
}

} // extern "C"
