#include <iostream>
#include <iomanip>
#include <vector>
#include <string>
#include <cassert>
#include <chrono>
#include <cmath>
#include <sstream>
#include <random>
#include <thread>
#include <atomic>
#include <cstring>
#include <algorithm>

#include "../include/math/Vec3.hpp"
#include "../include/math/Rotation.hpp"
#include "../include/math/AABB.hpp"
#include "../include/math/Ray.hpp"
#include "../include/hotpoint/HotpointType.hpp"
#include "../include/hotpoint/Hotpoint.hpp"
#include "../include/hotpoint/HotpointGenerator.hpp"
#include "../include/hotpoint/HotpointSolver.hpp"
#include "../include/bridge/NativeHotpointBridge.hpp"
#include "../include/bridge/NativeGraphicsBridge.hpp"
#include "../include/bridge/NativeImGuiBridge.hpp"
#include "../include/baritone/BaritoneCache.hpp"
#include "../include/elytra/ElytraPathfinder.hpp"
#include "elytra/ChunkStore.hpp"
#include "elytra/Raycast.hpp"
#include "../include/math/RotationEngine.hpp"
#include "../include/imgui/imgui.h"
#include "../include/tungsten/TungstenTypes.hpp"
#include "../include/tungsten/WorldMirror.hpp"
#include "../include/tungsten/SceneSnapshot.hpp"
#include "../include/tungsten/DangerSnapshot.hpp"
#include "../include/tungsten/PhysicsKernels.hpp"
#include "../include/tungsten/RouteHazards.hpp"
#include "../include/tungsten/MacroPlanner.hpp"
#include "../include/tungsten/ComputeBackend.hpp"
#include "../include/tungsten/TrajectoryPlanner.hpp"
#include "../include/tungsten/MppiController.hpp"
#include "../include/bridge/NativeTungstenBridge.hpp"

using namespace frankenstein::math;
using namespace frankenstein::hotpoint;

struct TestStats {
    int passed{0};
    int failed{0};

    void assert_true(bool condition, const std::string& testName) {
        if (condition) {
            std::cout << "  [\033[92mPASS\033[0m] " << testName << "\n";
            passed++;
        } else {
            std::cout << "  [\033[91mFAIL\033[0m] " << testName << "\n";
            failed++;
        }
    }
};

void testVectorMath(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 1] 3D Vector & Euler Rotation Math ===\n";

    Vec3 a{1.0, 2.0, 3.0};
    Vec3 b{4.0, 5.0, 6.0};

    // Vector ops
    Vec3 sum = a + b;
    stats.assert_true(sum == Vec3{5.0, 7.0, 9.0}, "Vec3 addition");

    Vec3 diff = b - a;
    stats.assert_true(diff == Vec3{3.0, 3.0, 3.0}, "Vec3 subtraction");

    Vec3 scaled = a * 2.0;
    stats.assert_true(scaled == Vec3{2.0, 4.0, 6.0}, "Vec3 scalar multiplication");

    double dot = a.dot(b);
    stats.assert_true(std::abs(dot - (1*4 + 2*5 + 3*6)) < 1e-7, "Vec3 dot product (32.0)");

    Vec3 cross = a.cross(b);
    stats.assert_true(cross == Vec3{-3.0, 6.0, -3.0}, "Vec3 cross product");

    double dist = Vec3{0, 0, 0}.distanceTo(Vec3{3, 4, 0});
    stats.assert_true(std::abs(dist - 5.0) < 1e-7, "Vec3 euclidean distance (3-4-5 triangle)");

    double hDist = Vec3{0, 10, 0}.horizontalDistanceTo(Vec3{3, 20, 4});
    stats.assert_true(std::abs(hDist - 5.0) < 1e-7, "Vec3 horizontal XZ distance (ignoring Y)");

    // Rotation & Angles
    // Looking North (negative Z) from origin
    Rotation rotNorth = Rotation::lookingAt(Vec3{0, 0, -10}, Vec3{0, 0, 0});
    stats.assert_true(std::abs(rotNorth.yaw - 180.0f) < 0.01f || std::abs(rotNorth.yaw - (-180.0f)) < 0.01f, "Rotation looking North (Yaw = 180 deg)");

    // Looking South (positive Z)
    Rotation rotSouth = Rotation::lookingAt(Vec3{0, 0, 10}, Vec3{0, 0, 0});
    stats.assert_true(std::abs(rotSouth.yaw - 0.0f) < 0.01f, "Rotation looking South (Yaw = 0 deg)");

    // Looking East (positive X)
    Rotation rotEast = Rotation::lookingAt(Vec3{10, 0, 0}, Vec3{0, 0, 0});
    stats.assert_true(std::abs(rotEast.yaw - (-90.0f)) < 0.01f, "Rotation looking East (Yaw = -90 deg)");

    // Looking Straight Up (positive Y)
    Rotation rotUp = Rotation::lookingAt(Vec3{0, 10, 0}, Vec3{0, 0, 0});
    stats.assert_true(std::abs(rotUp.pitch - (-90.0f)) < 0.01f, "Rotation looking straight Up (Pitch = -90 deg)");

    // Looking Straight Down (negative Y)
    Rotation rotDown = Rotation::lookingAt(Vec3{0, -10, 0}, Vec3{0, 0, 0});
    stats.assert_true(std::abs(rotDown.pitch - 90.0f) < 0.01f, "Rotation looking straight Down (Pitch = +90 deg)");

    // GCD grid quantization
    Rotation unsnapped{15.378f, -22.413f};
    Rotation snapped = unsnapped.snapToGcd(0.15f);
    stats.assert_true(std::abs(snapped.yaw - 15.45f) < 0.01f && std::abs(snapped.pitch - (-22.35f)) < 0.01f, "Mouse sensitivity GCD grid snapping");
}

void testRayAABBIntersection(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 2] Branchless Slab Ray-AABB Intersection ===\n";

    AABB box{1.0, 1.0, 1.0, 3.0, 3.0, 3.0};

    // 1. Direct hit along Z-axis
    Ray rayHit{Vec3{2.0, 2.0, -5.0}, Vec3{0.0, 0.0, 1.0}};
    double hitDist = 0.0;
    Vec3 hitPoint;
    bool isHit = box.intersectsRay(rayHit, 20.0, hitDist, hitPoint);
    stats.assert_true(isHit && std::abs(hitDist - 6.0) < 1e-5 && (hitPoint == Vec3{2.0, 2.0, 1.0}), "Direct ray hit on front face (Z=1.0, dist=6.0)");

    // 2. Ray missing above box
    Ray rayMiss{Vec3{2.0, 4.0, -5.0}, Vec3{0.0, 0.0, 1.0}};
    bool isMiss = box.intersectsRay(rayMiss, 20.0, hitDist, hitPoint);
    stats.assert_true(!isMiss, "Ray missing box above top face");

    // 3. Ray inside box
    Ray rayInside{Vec3{2.0, 2.0, 2.0}, Vec3{1.0, 0.0, 0.0}};
    bool isHitInside = box.intersectsRay(rayInside, 10.0, hitDist, hitPoint);
    stats.assert_true(isHitInside, "Ray starting inside box detects intersection at boundary");

    // 4. Max distance constraint
    Ray rayFar{Vec3{2.0, 2.0, -5.0}, Vec3{0.0, 0.0, 1.0}};
    bool isOutOfRange = box.intersectsRay(rayFar, 4.0, hitDist, hitPoint); // Hit is at 6.0, max is 4.0
    stats.assert_true(!isOutOfRange, "Ray hit rejected when beyond maxDistance constraint");
}

void testHotpointGenerationModes(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 3] Hotpoint Generator Modes & Motion Extrapolation ===\n";

    HotpointGenerator generator;
    AABB playerBox{10.0, 64.0, 10.0, 10.6, 65.8, 10.6}; // 0.6 x 1.8 x 0.6 standard Minecraft player box
    Vec3 observerEyes{10.3, 65.62, 5.0};

    // Minimal Mode (4 points)
    auto minPoints = generator.generate(playerBox, observerEyes, 1.62, Vec3::ZERO, 0.0, GeneratorMode::MINIMAL);
    stats.assert_true(minPoints.size() == 5, "Minimal mode generates exactly 5 essential hotpoints (Head, Eyes, Chest, Pelvis, ClosestSurface)");

    // Standard Mode (13 points)
    auto stdPoints = generator.generate(playerBox, observerEyes, 1.62, Vec3::ZERO, 0.0, GeneratorMode::STANDARD);
    stats.assert_true(stdPoints.size() == 13, "Standard mode generates 13 anatomical skeletal hotpoints");

    // Aggressive Mode (31 points)
    auto aggPoints = generator.generate(playerBox, observerEyes, 1.62, Vec3::ZERO, 0.0, GeneratorMode::AGGRESSIVE);
    stats.assert_true(aggPoints.size() == 31, "Aggressive mode generates 31 anatomical + surface grid hotpoints");

    // Motion Prediction / Extrapolation
    Vec3 velocity{0.5, 0.0, 0.2}; // Moving East-South
    double predictTicks = 2.0; // 2 ticks ahead => offset = (1.0, 0.0, 0.4)
    auto predPoints = generator.generate(playerBox, observerEyes, 1.62, velocity, predictTicks, GeneratorMode::MINIMAL);
    
    Vec3 expectedHead = Vec3{10.3 + 1.0, 64.0 + 1.8 * 0.92, 10.3 + 0.4};
    stats.assert_true(predPoints[0].position.distanceTo(expectedHead) < 1e-4, "Velocity extrapolation predicts target head position 2 ticks ahead");
}

void testObstacleOcclusionAndTactics(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 4] Line-of-Sight Occlusion & Targeting Strategies ===\n";

    Vec3 eyesPos{0.0, 65.62, 0.0};
    Rotation currentRot{0.0f, 0.0f}; // Looking straight forward (South)
    AABB targetBox{-0.3, 64.0, 5.0, 0.3, 65.8, 5.6}; // Standing 5.3m away

    // Obstacle: A 1-block wall covering lower half of target (Y: 64.0 -> 65.0)
    std::vector<AABB> lowerWall = {
        AABB{-1.0, 64.0, 2.5, 1.0, 65.0, 3.0}
    };

    // Obstacle: A 3-block wall covering full target (Y: 64.0 -> 67.0)
    std::vector<AABB> fullWall = {
        AABB{-1.0, 64.0, 2.5, 1.0, 67.0, 3.0}
    };

    // 1. Partial cover with LoS: Solver should ignore blocked feet/pelvis and aim at visible upper body
    SolverConfig cfgTactical;
    cfgTactical.strategy = TargetStrategy::HYBRID_TACTICAL;
    cfgTactical.throughWallsAllowed = false;
    HotpointSolver solverTactical(cfgTactical);

    SolvedHotpointResult resPartial = solverTactical.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, lowerWall);
    stats.assert_true(resPartial.hasTarget && resPartial.isVisible && (resPartial.selectedHotpoint.type == HotpointType::HEAD || resPartial.selectedHotpoint.type == HotpointType::EYES),
                      "Partial cover: Automatically selects visible upper anatomical hotpoint (HEAD/EYES)");

    // 2. Full cover with throughWallsAllowed = false: Must return NO_TARGET
    SolvedHotpointResult resBlocked = solverTactical.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, fullWall);
    stats.assert_true(!resBlocked.hasTarget, "Full cover with throughWalls=false: Correctly rejects all occluded points");

    // 3. Full cover with throughWallsAllowed = true (within maxWallRange)
    SolverConfig cfgWallhack;
    cfgWallhack.throughWallsAllowed = true;
    cfgWallhack.maxWallRange = 6.0;
    HotpointSolver solverWallhack(cfgWallhack);

    SolvedHotpointResult resWallhack = solverWallhack.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, fullWall);
    stats.assert_true(resWallhack.hasTarget && !resWallhack.isVisible, "Full cover with throughWalls=true: Resolves target through wall within wallRange");

    // 4. Strategy LEAST_ROTATION_DELTA
    SolverConfig cfgLeastDelta;
    cfgLeastDelta.strategy = TargetStrategy::LEAST_ROTATION_DELTA;
    HotpointSolver solverLeastDelta(cfgLeastDelta);
    SolvedHotpointResult resLeastDelta = solverLeastDelta.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, {});
    stats.assert_true(resLeastDelta.hasTarget && resLeastDelta.selectedHotpoint.type == HotpointType::EYES, "LEAST_ROTATION_DELTA: Picks point with minimum angular deviation (EYES)");

    // 5. Strategy MAX_DAMAGE_WEIGHT
    SolverConfig cfgMaxDamage;
    cfgMaxDamage.strategy = TargetStrategy::MAX_DAMAGE_WEIGHT;
    HotpointSolver solverMaxDamage(cfgMaxDamage);
    SolvedHotpointResult resMaxDamage = solverMaxDamage.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, {});
    stats.assert_true(resMaxDamage.hasTarget && resMaxDamage.selectedHotpoint.type == HotpointType::HEAD, "MAX_DAMAGE_WEIGHT: Prioritizes HEAD for critical strike");

    // 6. Strategy NEAREST_DISTANCE
    SolverConfig cfgNearest;
    cfgNearest.strategy = TargetStrategy::NEAREST_DISTANCE;
    HotpointSolver solverNearest(cfgNearest);
    SolvedHotpointResult resNearest = solverNearest.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, {});
    stats.assert_true(resNearest.hasTarget && resNearest.selectedHotpoint.type == HotpointType::CLOSEST_SURFACE, "NEAREST_DISTANCE: Selects dynamic closest surface projection");
}

void testRangeAndFOVFiltering(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 5] Range & Field-of-View (FOV) Filtering ===\n";

    Vec3 eyesPos{0.0, 65.62, 0.0};
    Rotation currentRot{0.0f, 0.0f}; // Looking South (Yaw=0)

    // Target at 10.0m away (beyond maxRange 6.0m)
    AABB farTarget{-0.3, 64.0, 10.0, 0.3, 65.8, 10.6};
    SolverConfig cfgRange;
    cfgRange.maxRange = 6.0;
    HotpointSolver solverRange(cfgRange);
    SolvedHotpointResult resFar = solverRange.solveTarget(eyesPos, currentRot, farTarget, Vec3::ZERO, 1.62, {});
    stats.assert_true(!resFar.hasTarget, "Target at 10m rejected by maxRange=6.0 limit");

    // Target behind player (Yaw=180, angular delta=180 deg) with FOV limit 90 deg
    AABB behindTarget{-0.3, 64.0, -4.0, 0.3, 65.8, -3.4};
    SolverConfig cfgFov;
    cfgFov.maxFov = 90.0f; // Max 90 degree cone
    HotpointSolver solverFov(cfgFov);
    SolvedHotpointResult resBehind = solverFov.solveTarget(eyesPos, currentRot, behindTarget, Vec3::ZERO, 1.62, {});
    stats.assert_true(!resBehind.hasTarget, "Target behind player rejected by FOV=90 deg cone limit");
}

void testCAbiBridgeFunction(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 6] Zero-Copy C-ABI Bridge (solve_hotpoint_native) ===\n";

    NativeSolverParams params{};
    params.playerX = 50.0;
    params.playerY = 66.0;
    params.playerZ = 50.0;
    params.playerYaw = 0.0f;
    params.playerPitch = 0.0f;

    params.targetMinX = 49.7;
    params.targetMinY = 65.0;
    params.targetMinZ = 53.0;
    params.targetMaxX = 50.3;
    params.targetMaxY = 66.8;
    params.targetMaxZ = 53.6;
    params.targetVelX = 0.0;
    params.targetVelY = 0.0;
    params.targetVelZ = 0.0;
    params.targetEyeHeight = 1.62;

    params.maxRange = 6.0;
    params.maxWallRange = 3.0;
    params.maxFov = 180.0f;
    params.strategy = 3; // Hybrid Tactical
    params.generatorMode = 1; // Standard
    params.throughWalls = 0;
    params.gcdSensitivity = 0.15f;
    params.predictionTicks = 0.0;

    double obstaclesFlat[6] = {49.0, 65.0, 51.5, 51.0, 65.5, 52.0}; // Half wall block

    NativeSolverOutput output{};
    int32_t success = solve_hotpoint_native(&params, obstaclesFlat, 1, &output);

    stats.assert_true(success == 1 && output.hasTarget == 1, "C-ABI solve_hotpoint_native returns success status 1");
    stats.assert_true(output.isVisible == 1, "C-ABI output confirms line-of-sight visibility");
    stats.assert_true(output.distance > 2.0 && output.distance < 4.0, "C-ABI output calculates correct physical distance");
    stats.assert_true(std::abs(output.aimYaw - 0.0f) < 5.0f, "C-ABI output provides accurate aim yaw");
}

void testDearImGuiMemoryHud(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 7] Dear ImGui Native Memory HUD & Telemetry Subsystem ===\n";

    // 1. Initialize native Dear ImGui context
    native_imgui_init(1920, 1080);
    stats.assert_true(ImGui::GetCurrentContext() != nullptr, "Dear ImGui context initialized successfully");

    // 2. Simulate 60 ticks of allocation: 1000MB to 2000MB
    for (int i = 0; i < 60; ++i) {
        double used = (1000.0 + i * 16.0) * 1024.0 * 1024.0;
        double maxM = 4096.0 * 1024.0 * 1024.0;
        native_imgui_push_memory_sample(used, maxM, maxM - used, 0.016);
    }

    // 3. Simulate a Garbage Collection (GC) drop: from 2000MB to 850MB
    double afterGc = 850.0 * 1024.0 * 1024.0;
    double maxM = 4096.0 * 1024.0 * 1024.0;
    native_imgui_push_memory_sample(afterGc, maxM, maxM - afterGc, 0.016);

    double usedMb = 0, maxMb = 0, percent = 0, allocRate = 0, minMb = 0, maxObsMb = 0, avgMb = 0;
    int32_t gcCount = 0;
    float samples[64];
    native_imgui_get_memory_stats(&usedMb, &maxMb, &percent, &allocRate, &minMb, &maxObsMb, &avgMb, &gcCount, samples, 64);

    stats.assert_true(std::abs(usedMb - 850.0) < 1.0, "Current used RAM reported accurately after GC (850 MB)");
    stats.assert_true(std::abs(maxMb - 4096.0) < 1.0, "Max JVM heap reported accurately (4096 MB)");
    stats.assert_true(gcCount == 1, "Native memory engine detected GC collection drop event");
    stats.assert_true(percent > 20.0 && percent < 21.5, "Memory percentage calculated correctly (~20.7%)");
    stats.assert_true(samples[0] > 900.0f && samples[63] < 900.0f, "Ring buffer ordered chronologically from oldest to latest sample");

    // 4. Render Dear ImGui Memory HUD
    native_imgui_render_memory_hud(10.0f, 10.0f, 220.0f, 75.0f, 1, 1, 1);

    // 5. Extract vertex and index draw data
    std::vector<float> vertices(4096);
    std::vector<uint32_t> indices(4096);
    int32_t vertCount = 0;
    int32_t idxCount = 0;
    int32_t cmdCount = native_imgui_get_draw_data(vertices.data(), 4096, indices.data(), 4096, &vertCount, &idxCount);

    stats.assert_true(cmdCount > 0, "Dear ImGui generated draw commands for Memory HUD");
    stats.assert_true(vertCount > 0 && idxCount > 0, "Dear ImGui produced valid vertex and index buffers");

    // 6. Direct primitive generation for zero-overhead Minecraft GuiGraphics
    std::vector<float> prims(1024);
    int32_t primCount = native_imgui_generate_memory_primitives(10.0f, 10.0f, 200.0f, 65.0f, prims.data(), 1024);

    stats.assert_true(primCount > 20, "Native primitive generator produced quads & sparkline segments");
}

void testGroup8_NativePerformanceHud(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 8] Native Performance HUD (Frametimes, 1% Lows, TPS, Ping) ===\n";

    // Push 100 frames at ~60 FPS (16.6ms) with two 50ms stutter spikes
    for (int i = 0; i < 98; ++i) {
        native_perf_push_frame(16.6667);
    }
    native_perf_push_frame(50.0); // Stutter spike 1
    native_perf_push_frame(45.0); // Stutter spike 2

    // Push 50 network samples: TPS 19.8, ping 28.5ms
    for (int i = 0; i < 50; ++i) {
        native_perf_push_network(19.8f, 28.5);
    }

    double curFps = 0.0, avgFps = 0.0, low1 = 0.0, low01 = 0.0, jitter = 0.0;
    int32_t stutters = 0;
    float curTps = 0.0f, avgTps = 0.0f;
    double curPing = 0.0, avgPing = 0.0, pingJitter = 0.0;
    float ftSamples[64];
    float tpsSamples[64];

    native_perf_get_stats(
        &curFps, &avgFps, &low1, &low01, &jitter, &stutters,
        &curTps, &avgTps, &curPing, &avgPing, &pingJitter,
        ftSamples, tpsSamples, 64
    );

    stats.assert_true(avgFps > 50.0 && avgFps < 65.0, "Average FPS correctly calculated (~57-60 FPS)");
    stats.assert_true(low1 < 25.0, "1% Low correctly detects slowest stutter spike frames (<25 FPS)");
    stats.assert_true(stutters >= 2, "Stutter detector captures 50ms frame spikes (stutters >= 2)");
    stats.assert_true(std::abs(curTps - 19.8f) < 0.1f, "Current TPS reported accurately (19.8 TPS)");
    stats.assert_true(std::abs(curPing - 28.5) < 0.5, "Ping reported accurately (28.5 ms)");

    std::vector<float> ftPrims(1024);
    int32_t ftPrimCount = native_imgui_generate_frametime_primitives(10.0f, 10.0f, 200.0f, 65.0f, ftPrims.data(), 1024);
    stats.assert_true(ftPrimCount > 10, "Native frametime primitive generator produced background and sparkline segments");
}

void testGroup9_SIMDProjectionAndHumanRotation(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 9] Vectorized SIMD Projection & Humanized Bezier GCD Rotation ===\n";

    // 1. Test SIMD World-to-Screen Projection (Column-Major / OpenGL standard)
    float viewProjColMajor[16] = {
        1.0f, 0.0f, 0.0f, 0.0f, // Col 0: X
        0.0f, 1.0f, 0.0f, 0.0f, // Col 1: Y
        0.0f, 0.0f, 1.0f, 1.0f, // Col 2: Z (Row 2 = Z, Row 3 = W = Z)
        0.0f, 0.0f, 0.0f, 0.0f  // Col 3: W
    };
    double coords[6] = {
        0.0, 0.0, 10.0,  // Entity 0: in front at Z=10
        0.0, 0.0, -5.0   // Entity 1: behind camera at Z=-5
    };
    float screenCoords[6];
    uint8_t visible[2];

    int32_t visCount = batch_project_entities_simd(viewProjColMajor, 0, 1920, 1080, coords, 2, screenCoords, visible);

    stats.assert_true(visCount == 1, "SIMD batch projection correctly identifies 1 visible entity in front (Column-Major)");
    stats.assert_true(visible[0] == 1 && visible[1] == 0, "Entity in front visible, entity behind culled");
    stats.assert_true(screenCoords[0] > 950.0f && screenCoords[0] < 970.0f, "Screen X centered at ~960px");
    stats.assert_true(screenCoords[1] > 530.0f && screenCoords[1] < 550.0f, "Screen Y centered at ~540px");

    // Also verify Row-Major mode
    float viewProjRowMajor[16] = {
        1.0f, 0.0f, 0.0f, 0.0f, // Row 0
        0.0f, 1.0f, 0.0f, 0.0f, // Row 1
        0.0f, 0.0f, 1.0f, 0.0f, // Row 2
        0.0f, 0.0f, 1.0f, 0.0f  // Row 3: W = Z
    };
    int32_t visCountRow = batch_project_entities_simd(viewProjRowMajor, 1, 1920, 1080, coords, 2, screenCoords, visible);
    stats.assert_true(visCountRow == 1, "SIMD batch projection correctly identifies 1 visible entity in front (Row-Major)");
    stats.assert_true(screenCoords[0] > 950.0f && screenCoords[0] < 970.0f, "Screen X centered at ~960px (Row-Major)");

    // 2. Test Humanized Rotation Smoother with GCD quantization
    float outYaw = 0.0f, outPitch = 0.0f;
    native_solve_human_rotation(0.0f, 0.0f, 90.0f, 45.0f, 0.5f, 0.5f, 0.0f, &outYaw, &outPitch);

    stats.assert_true(outYaw > 0.0f && outYaw < 90.0f, "Humanized rotation smoothly interpolates intermediate yaw");
    stats.assert_true(outPitch > 0.0f && outPitch < 45.0f, "Humanized rotation smoothly interpolates intermediate pitch");

    float gcd = frankenstein::math::RotationEngine::calculateGcd(0.5f);
    float remainderYaw = std::fmod(std::abs(outYaw), gcd);
    stats.assert_true(remainderYaw < 0.001f || std::abs(remainderYaw - gcd) < 0.001f,
                      "Rotation output snapped strictly to Minecraft mouse sensitivity GCD grid");
}

void runComparativePerformanceBenchmark() {
    std::cout << "\n=================================================================\n";
    std::cout << "  COMPREHENSIVE PERFORMANCE BENCHMARK & COMPARISON\n";
    std::cout << "=================================================================\n";

    Vec3 eyesPos{0.0, 65.62, 0.0};
    Rotation currentRot{10.0f, -5.0f};
    AABB targetBox{1.5, 64.0, 3.5, 2.1, 65.8, 4.1};
    Vec3 targetVel{0.04, 0.0, -0.01};

    std::vector<AABB> obstacles = {
        AABB{1.0, 64.0, 2.0, 2.0, 65.0, 2.5},
        AABB{0.0, 63.0, 0.0, 10.0, 64.0, 10.0},
        AABB{1.2, 64.0, 2.8, 1.8, 66.0, 3.2}
    };

    constexpr int ITERATIONS = 200000;

    // Benchmark 1: Minimal Mode (5 candidate points)
    {
        SolverConfig cfg;
        cfg.generatorMode = GeneratorMode::MINIMAL;
        HotpointSolver solver(cfg);

        auto start = std::chrono::high_resolution_clock::now();
        int hits = 0;
        for (int i = 0; i < ITERATIONS; ++i) {
            auto res = solver.solveTarget(eyesPos, currentRot, targetBox, targetVel, 1.62, obstacles);
            if (res.hasTarget) hits++;
        }
        (void)hits;
        auto end = std::chrono::high_resolution_clock::now();
        double ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double nsPerOp = (ms * 1000000.0) / ITERATIONS;
        double qps = (ITERATIONS / ms) * 1000.0;

        std::cout << " [1] Minimal Mode (5 Points + 3 Occluders):\n";
        std::cout << "     - Total Time: " << ms << " ms for " << ITERATIONS << " queries\n";
        std::cout << "     - Latency   : \033[92m" << std::fixed << std::setprecision(1) << nsPerOp << " ns\033[0m (" << (nsPerOp / 1000.0) << " µs) per solve\n";
        std::cout << "     - Throughput: \033[92m" << static_cast<int>(qps) << " queries/sec\033[0m\n\n";
    }

    // Benchmark 2: Standard Anatomical Mode (13 candidate points)
    {
        SolverConfig cfg;
        cfg.generatorMode = GeneratorMode::STANDARD;
        HotpointSolver solver(cfg);

        auto start = std::chrono::high_resolution_clock::now();
        int hits = 0;
        for (int i = 0; i < ITERATIONS; ++i) {
            auto res = solver.solveTarget(eyesPos, currentRot, targetBox, targetVel, 1.62, obstacles);
            if (res.hasTarget) hits++;
        }
        (void)hits;
        auto end = std::chrono::high_resolution_clock::now();
        double ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double nsPerOp = (ms * 1000000.0) / ITERATIONS;
        double qps = (ITERATIONS / ms) * 1000.0;

        std::cout << " [2] Standard Mode (13 Anatomical Points + 3 Occluders):\n";
        std::cout << "     - Total Time: " << ms << " ms for " << ITERATIONS << " queries\n";
        std::cout << "     - Latency   : \033[92m" << std::fixed << std::setprecision(1) << nsPerOp << " ns\033[0m (" << (nsPerOp / 1000.0) << " µs) per solve\n";
        std::cout << "     - Throughput: \033[92m" << static_cast<int>(qps) << " queries/sec\033[0m\n\n";
    }

    // Benchmark 3: Aggressive Mode (31 candidate points)
    {
        SolverConfig cfg;
        cfg.generatorMode = GeneratorMode::AGGRESSIVE;
        HotpointSolver solver(cfg);

        auto start = std::chrono::high_resolution_clock::now();
        int hits = 0;
        for (int i = 0; i < ITERATIONS; ++i) {
            auto res = solver.solveTarget(eyesPos, currentRot, targetBox, targetVel, 1.62, obstacles);
            if (res.hasTarget) hits++;
        }
        (void)hits;
        auto end = std::chrono::high_resolution_clock::now();
        double ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double nsPerOp = (ms * 1000000.0) / ITERATIONS;
        double qps = (ITERATIONS / ms) * 1000.0;

        std::cout << " [3] Aggressive Mode (31 Points + Grid Samples + 3 Occluders):\n";
        std::cout << "     - Total Time: " << ms << " ms for " << ITERATIONS << " queries\n";
        std::cout << "     - Latency   : \033[92m" << std::fixed << std::setprecision(1) << nsPerOp << " ns\033[0m (" << (nsPerOp / 1000.0) << " µs) per solve\n";
        std::cout << "     - Throughput: \033[92m" << static_cast<int>(qps) << " queries/sec\033[0m\n\n";
    }

    // Benchmark 4: Multi-Entity Combat Frame Simulation (50 entities around player in 1 game tick)
    {
        std::vector<AABB> entityBoxes;
        entityBoxes.reserve(50);
        for (int e = 0; e < 50; ++e) {
            double angle = (e / 50.0) * 2.0 * PI;
            double dist = 2.0 + (e % 5) * 1.0;
            double ex = std::cos(angle) * dist;
            double ez = std::sin(angle) * dist;
            entityBoxes.emplace_back(ex - 0.3, 64.0, ez - 0.3, ex + 0.3, 65.8, ez + 0.3);
        }

        SolverConfig cfg;
        cfg.generatorMode = GeneratorMode::STANDARD; // 13 points each
        HotpointSolver solver(cfg);

        constexpr int SIM_TICKS = 10000;
        auto start = std::chrono::high_resolution_clock::now();
        
        int totalEvaluations = 0;
        for (int t = 0; t < SIM_TICKS; ++t) {
            for (const auto& eb : entityBoxes) {
                auto res = solver.solveTarget(eyesPos, currentRot, eb, Vec3::ZERO, 1.62, obstacles);
                if (res.hasTarget) totalEvaluations++;
            }
        }
        (void)totalEvaluations;

        auto end = std::chrono::high_resolution_clock::now();
        double ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double usPerFrame = (ms * 1000.0) / SIM_TICKS;

        std::cout << " [4] Multi-Entity Frame Simulation (Scanning 50 Entities / 650 Hotpoints per Tick):\n";
        std::cout << "     - Evaluated 50 entities x " << SIM_TICKS << " ticks (" << (50 * SIM_TICKS) << " total entities) in " << ms << " ms\n";
        std::cout << "     - Per-Tick Latency (50 entities): \033[92m" << std::fixed << std::setprecision(2) << usPerFrame << " µs\033[0m (0.0" << static_cast<int>(usPerFrame) << " ms)\n";
        std::cout << "     - Max Theoretical Combat Tick Rate: \033[92m" << static_cast<int>(1000000.0 / usPerFrame) << " ticks/sec\033[0m (Minecraft runs at 20 ticks/sec)\n";
    }

    {
        std::cout << "\n [5] Dear ImGui Native Memory HUD & Telemetry Benchmark:\n";
        constexpr int BENCH_SAMPLES = 200000;
        auto start = std::chrono::high_resolution_clock::now();
        for (int i = 0; i < BENCH_SAMPLES; ++i) {
            double u = (1000.0 + (i % 500)) * 1024.0 * 1024.0;
            native_imgui_push_memory_sample(u, 4096.0 * 1024.0 * 1024.0, 0, 0.016);
        }
        auto end = std::chrono::high_resolution_clock::now();
        double ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double nsPerPush = (ms * 1000000.0) / BENCH_SAMPLES;
        std::cout << "     - Pushed " << BENCH_SAMPLES << " high-frequency memory samples in " << ms << " ms\n";
        std::cout << "     - Latency   : \033[92m" << std::fixed << std::setprecision(1) << nsPerPush << " ns\033[0m (" << (nsPerPush / 1000.0) << " µs) per sample push\n";
        std::cout << "     - Throughput: \033[92m" << static_cast<int>(1000000000.0 / nsPerPush) << " samples/sec\033[0m\n";

        // Benchmark primitive generator (simulating 60-144 FPS rendering)
        std::vector<float> prims(1024);
        constexpr int RENDER_FRAMES = 50000;
        start = std::chrono::high_resolution_clock::now();
        for (int i = 0; i < RENDER_FRAMES; ++i) {
            native_imgui_generate_memory_primitives(10.0f, 10.0f, 200.0f, 65.0f, prims.data(), 1024);
        }
        end = std::chrono::high_resolution_clock::now();
        ms = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count() / 1000.0;
        double usPerFrame = (ms * 1000.0) / RENDER_FRAMES;
        std::cout << "     - Rendered " << RENDER_FRAMES << " HUD frames in " << ms << " ms\n";
        std::cout << "     - Latency   : \033[92m" << std::fixed << std::setprecision(2) << usPerFrame << " µs\033[0m per full frame draw\n";
        std::cout << "     - Throughput: \033[92m" << static_cast<int>(1000000.0 / usPerFrame) << " FPS theoretical render cap\033[0m\n";
    }

    std::cout << "=================================================================\n";
}

// Packs 4096 palette indices the way Minecraft's SimpleBitStorage does (values never span longs)
static std::vector<int64_t> packStorage(const std::vector<int>& entries, int bits) {
    if (bits == 0) return {};
    int perLong = 64 / bits;
    std::vector<int64_t> data((4096 + perLong - 1) / perLong, 0);
    for (int i = 0; i < 4096; ++i) {
        data[i / perLong] |= static_cast<int64_t>(static_cast<uint64_t>(entries[i]) << ((i % perLong) * bits));
    }
    return data;
}

// Reference: 2 bits per block in java.util.BitSet order, flagged when class & 0x0C
static void referencePack(const std::vector<int>& entries, const std::vector<uint8_t>& cls,
                          std::vector<int64_t>& words, std::vector<int16_t>& flagged) {
    words.assign(128, 0);
    flagged.clear();
    for (int i = 0; i < 4096; ++i) {
        uint8_t c = cls[entries[i]];
        if ((c >> 1) & 1) words[(2 * i) >> 6] |= static_cast<int64_t>(1ULL << ((2 * i) & 63));
        if (c & 1) words[(2 * i + 1) >> 6] |= static_cast<int64_t>(1ULL << ((2 * i + 1) & 63));
        if (c & 0x0C) flagged.push_back(static_cast<int16_t>(i));
    }
}

void testGroup10_BaritoneSectionPacking(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 10] Baritone Chunk Cache Section Packing ===\n";
    std::mt19937 rng(1234);
    bool allMatch = true;
    for (int bits = 0; bits <= 15; ++bits) {
        int entryCount = bits == 0 ? 1 : std::min(1 << bits, 300);
        std::vector<uint8_t> cls(entryCount);
        for (auto& c : cls) c = static_cast<uint8_t>((rng() % 4) | (rng() % 6 == 0 ? 4 : 0) | (rng() % 8 == 0 ? 8 : 0));
        std::vector<int> entries(4096);
        for (auto& e : entries) e = bits == 0 ? 0 : static_cast<int>(rng() % entryCount);
        auto data = packStorage(entries, bits);

        std::vector<int64_t> out(128, 0), expected;
        std::vector<int16_t> flagged(4096), expectedFlagged;
        int32_t count = baritone_pack_section(data.data(), static_cast<int32_t>(data.size()), bits, cls.data(),
                                              entryCount, out.data(), flagged.data());
        referencePack(entries, cls, expected, expectedFlagged);
        bool match = count == static_cast<int32_t>(expectedFlagged.size()) && out == expected &&
                     std::equal(expectedFlagged.begin(), expectedFlagged.end(), flagged.begin());
        if (!match) {
            std::cout << "     mismatch at bits=" << bits << " (count " << count << " vs " << expectedFlagged.size() << ")\n";
            allMatch = false;
        }
    }
    stats.assert_true(allMatch, "Section packing matches the reference for storage widths 0-15");

    std::vector<int> bad(4096, 1);
    bad[100] = 9;
    auto badData = packStorage(bad, 4);
    std::vector<uint8_t> four(4, 3);
    std::vector<int64_t> out(128, 0);
    std::vector<int16_t> flagged(4096);
    stats.assert_true(baritone_pack_section(badData.data(), static_cast<int32_t>(badData.size()), 4, four.data(), 4,
                                            out.data(), flagged.data()) == -1,
                      "Palette index outside the palette is rejected");
    stats.assert_true(baritone_pack_section(badData.data(), 10, 4, four.data(), 4, out.data(), flagged.data()) == -1,
                      "Truncated storage is rejected");
    stats.assert_true(baritone_pack_section(nullptr, 0, 4, four.data(), 4, out.data(), flagged.data()) == -1,
                      "Null storage is rejected");
}

void runBaritonePackingBenchmark() {
    std::cout << "\n  Baritone section packing (10000 sections each)\n";
    std::mt19937 rng(99);
    for (int bits : {4, 8, 15}) {
        int entryCount = std::min(1 << bits, 300);
        std::vector<uint8_t> cls(entryCount);
        for (auto& c : cls) c = static_cast<uint8_t>(rng() % 4);
        std::vector<int> entries(4096);
        for (auto& e : entries) e = static_cast<int>(rng() % entryCount);
        auto data = packStorage(entries, bits);
        std::vector<int64_t> out(128);
        std::vector<int16_t> flagged(4096);
        auto start = std::chrono::high_resolution_clock::now();
        volatile int64_t sink = 0;  // keeps the loop from being optimised away
        for (int n = 0; n < 10000; ++n) {
            std::fill(out.begin(), out.end(), 0);
            sink += baritone_pack_section(data.data(), static_cast<int32_t>(data.size()), bits, cls.data(), entryCount,
                                          out.data(), flagged.data());
            sink += out[n & 127];
        }
        auto end = std::chrono::high_resolution_clock::now();
        double ns = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count() / 10000.0;
        std::cout << "     - bits=" << std::setw(2) << bits << ": \033[92m" << std::fixed << std::setprecision(0) << ns
                  << " ns\033[0m per section\n";
    }
}

void testGroup11_BaritoneSectionScan(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 11] Baritone Block Scan ===\n";
    std::mt19937 rng(4321);
    bool allMatch = true;
    for (int bits = 1; bits <= 15; ++bits) {
        int entryCount = std::min(1 << bits, 300);
        std::vector<uint8_t> filter(entryCount);
        for (auto& f : filter) f = rng() % 7 == 0 ? 1 : 0;
        std::vector<int> entries(4096);
        for (auto& e : entries) e = static_cast<int>(rng() % entryCount);
        auto data = packStorage(entries, bits);

        std::vector<int16_t> out(4096), expected;
        for (int i = 0; i < 4096; ++i) if (filter[entries[i]]) expected.push_back(static_cast<int16_t>(i));
        int32_t count = baritone_scan_section(data.data(), static_cast<int32_t>(data.size()), bits, 4096,
                                              filter.data(), entryCount, out.data());
        bool match = count == static_cast<int32_t>(expected.size()) && std::equal(expected.begin(), expected.end(), out.begin());
        if (!match) {
            std::cout << "     mismatch at bits=" << bits << " (" << count << " vs " << expected.size() << ")\n";
            allMatch = false;
        }
    }
    stats.assert_true(allMatch, "Scan hits match the reference, in order, for storage widths 1-15");

    std::vector<int> entries(4096, 0);
    auto data = packStorage(entries, 4);
    std::vector<uint8_t> none(16, 0);
    std::vector<int16_t> out(4096);
    stats.assert_true(baritone_scan_section(data.data(), static_cast<int32_t>(data.size()), 4, 4096, none.data(), 16,
                                            out.data()) == 0, "Empty filter finds nothing");
    stats.assert_true(baritone_scan_section(data.data(), 3, 4, 4096, none.data(), 16, out.data()) == -1,
                      "Truncated storage is rejected");
    std::vector<uint8_t> shortFilter(2, 1);
    entries[5] = 9;
    auto beyond = packStorage(entries, 4);
    int32_t n = baritone_scan_section(beyond.data(), static_cast<int32_t>(beyond.size()), 4, 4096, shortFilter.data(), 2,
                                      out.data());
    stats.assert_true(n == 4095, "Entries beyond the filter count as no match");
}

void testGroup12_ElytraChunkStore(TestStats& stats) {
    using namespace frankenstein::elytra;
    std::cout << "\n=== [TEST GROUP 12] Elytra Pathfinder Chunk Store ===\n";
    int64_t ctx = elytra_new_context(1, 128);
    stats.assert_true(ctx != 0, "Context is created");

    auto* chunk = reinterpret_cast<uint8_t*>(elytra_allocate_chunk(ctx, 0, 0));
    bool allAir = true;
    for (int y = 0; y < 384 && allAir; ++y)
        for (int z = 0; z < 16 && allAir; ++z)
            for (int x = 0; x < 16; ++x) if (chunkGet(chunk, x, y, z)) { allAir = false; break; }
    stats.assert_true(chunk && allAir, "A new chunk is all air");

    chunkSet(chunk, 0, 0, 0, true);
    chunkSet(chunk, 15, 383, 15, true);
    stats.assert_true(chunkGet(chunk, 0, 0, 0) && chunkGet(chunk, 15, 383, 15) && !chunkGet(chunk, 1, 0, 0),
                      "Blocks round-trip at the corners");

    // Baritone writes 0xFF over the 2 bytes at offset 2 * section for a section without air
    std::memset(chunk + 2 * 5, 0xFF, 2);
    bool sectionSolid = chunkGet(chunk, 0, 80, 0) && chunkGet(chunk, 15, 95, 15) && chunkGet(chunk, 7, 88, 3);
    bool neighboursUntouched = !chunkGet(chunk, 7, 79, 3) && !chunkGet(chunk, 7, 96, 3);
    stats.assert_true(sectionSolid && neighboursUntouched, "Baritone's raw section write makes exactly that section solid");

    chunkSet(chunk, 7, 88, 3, false);
    stats.assert_true(!chunkGet(chunk, 7, 88, 3) && chunkGet(chunk, 7, 89, 3) && chunkGet(chunk, 0, 80, 0),
                      "Clearing a block in a solid section clears only that block");

    auto* replaced = reinterpret_cast<uint8_t*>(elytra_allocate_chunk(ctx, 0, 0));
    stats.assert_true(!chunkGet(replaced, 0, 0, 0) && elytra_get_chunk(ctx, 0, 0) == reinterpret_cast<int64_t>(replaced),
                      "Allocating again replaces the chunk with a fresh one");

    stats.assert_true(elytra_get_chunk(ctx, 3, 3) == 0, "A missing chunk has no address");
    auto* defSolid = reinterpret_cast<const uint8_t*>(elytra_get_chunk_or_default(ctx, 3, 3, 1));
    auto* defAir = reinterpret_cast<const uint8_t*>(elytra_get_chunk_or_default(ctx, 3, 3, 0));
    stats.assert_true(chunkGet(defSolid, 4, 200, 4) && !chunkGet(defAir, 4, 200, 4), "Default chunks are all solid or all air");
    stats.assert_true(elytra_has_chunk_from_java(ctx, 0, 0) == 1 && elytra_has_chunk_from_java(ctx, 3, 3) == 0,
                      "Only allocated chunks count as from Java");

    elytra_allocate_chunk(ctx, 10, 0);
    elytra_allocate_chunk(ctx, 5, 0);
    elytra_cull_far_chunks(ctx, 0, 0, 100);
    stats.assert_true(elytra_get_chunk(ctx, 10, 0) == 0 && elytra_get_chunk(ctx, 5, 0) != 0,
                      "Culling frees chunks farther than the distance and keeps nearer ones");
    elytra_free_context(ctx);
}

// Exact reference for raytraces: does the segment cross any solid block's box (slab test)?
static bool segmentHitsBox(const double* a, const double* b, int bx, int by, int bz) {
    double t0 = 0.0, t1 = 1.0;
    const double lo[3] = {double(bx), double(by), double(bz)};
    for (int i = 0; i < 3; ++i) {
        const double d = b[i] - a[i];
        if (std::fabs(d) < 1e-12) {
            if (a[i] < lo[i] || a[i] > lo[i] + 1) return false;
            continue;
        }
        double ta = (lo[i] - a[i]) / d, tb = (lo[i] + 1 - a[i]) / d;
        if (ta > tb) std::swap(ta, tb);
        t0 = std::max(t0, ta);
        t1 = std::min(t1, tb);
        if (t0 > t1) return false;
    }
    return true;
}

static bool referenceVisible(int64_t ctx, int mode, const double* a, const double* b) {
    using namespace frankenstein::elytra;
    const auto& context = *reinterpret_cast<const Context*>(ctx);
    for (int x = int(std::floor(std::min(a[0], b[0]))); x <= int(std::floor(std::max(a[0], b[0]))); ++x)
        for (int y = int(std::floor(std::min(a[1], b[1]))); y <= int(std::floor(std::max(a[1], b[1]))); ++y)
            for (int z = int(std::floor(std::min(a[2], b[2]))); z <= int(std::floor(std::max(a[2], b[2]))); ++z)
                if (solidAt(context, x, y, z, mode) && segmentHitsBox(a, b, x, y, z)) return false;
    return true;
}

void testGroup13_ElytraRaycast(TestStats& stats) {
    using namespace frankenstein::elytra;
    std::cout << "\n=== [TEST GROUP 13] Elytra Pathfinder Raytraces ===\n";
    int64_t ctx = elytra_new_context(1, 128);
    for (int cx = -1; cx <= 1; ++cx)
        for (int cz = -1; cz <= 1; ++cz) elytra_allocate_chunk(ctx, cx, cz);
    auto* origin = reinterpret_cast<uint8_t*>(elytra_get_chunk(ctx, 0, 0));

    stats.assert_true(elytra_is_visible(ctx, 2, 0.5, 64.5, 0.5, 10.5, 70.5, 12.5) == 1, "Open air is visible");

    chunkSet(origin, 5, 64, 0, true);
    stats.assert_true(elytra_is_visible(ctx, 2, 0.5, 64.5, 0.5, 10.5, 64.5, 0.5) == 0, "A block on the segment blocks it");
    double src[3] = {0.5, 64.5, 0.5}, dst[3] = {10.5, 64.5, 0.5}, hitPos[3] = {0, 0, 0};
    uint8_t hit = 0;
    elytra_raytrace(ctx, 2, 1, src, dst, &hit, hitPos);
    stats.assert_true(hit == 1 && std::fabs(hitPos[0] - 5.0) < 1e-9 && std::fabs(hitPos[1] - 64.5) < 1e-9,
                      "The hit position is where the segment enters the block");

    stats.assert_true(elytra_is_visible(ctx, 2, 0.5, 64.5, 0.5, 5.0, 64.5, 0.5) == 1,
                      "A segment ending on a block's face does not hit it");

    // Chunk (5, 5) is not loaded
    stats.assert_true(elytra_is_visible(ctx, 2, 40.5, 64.5, 40.5, 90.5, 64.5, 90.5) == 0 &&
                      elytra_is_visible(ctx, 1, 40.5, 64.5, 40.5, 90.5, 64.5, 90.5) == 1,
                      "Unloaded chunks are solid or air depending on the mode");

    double many[9] = {0.5, 70.5, 0.5, 0.5, 64.5, 0.5, 0.5, 70.5, 3.5};
    double ends[9] = {8.5, 70.5, 0.5, 10.5, 64.5, 0.5, 8.5, 70.5, 3.5};
    stats.assert_true(elytra_is_visible_multi(ctx, 2, 3, many, ends, 1) == 0 &&
                      elytra_is_visible_multi(ctx, 2, 3, many, ends, 0) == 1,
                      "isVisibleMulti: first visible with any, first blocked with all");
    double blockedStart[3] = {0.5, 64.5, 0.5}, blockedEnd[3] = {10.5, 64.5, 0.5};
    stats.assert_true(elytra_is_visible_multi(ctx, 2, 1, blockedStart, blockedEnd, 1) == -1,
                      "isVisibleMulti: -1 when no segment is visible");

    std::mt19937 rng(77);
    std::uniform_real_distribution<double> coord(-20.0, 36.0), height(40.0, 90.0);
    for (int cx = -1; cx <= 1; ++cx)
        for (int cz = -1; cz <= 1; ++cz) {
            auto* chunk = reinterpret_cast<uint8_t*>(elytra_get_chunk(ctx, cx, cz));
            for (int i = 0; i < 400; ++i) chunkSet(chunk, rng() % 16, 40 + rng() % 50, rng() % 16, true);
        }
    int agree = 0;
    constexpr int SEGMENTS = 2000;
    for (int i = 0; i < SEGMENTS; ++i) {
        double a[3] = {coord(rng), height(rng), coord(rng)}, b[3] = {coord(rng), height(rng), coord(rng)};
        const bool expected = referenceVisible(ctx, 2, a, b);
        if ((elytra_is_visible(ctx, 2, a[0], a[1], a[2], b[0], b[1], b[2]) == 1) == expected) ++agree;
    }
    if (agree != SEGMENTS) std::cout << "     agreed on " << agree << "/" << SEGMENTS << "\n";
    stats.assert_true(agree == SEGMENTS, "2000 random segments agree with the exact reference");
    elytra_free_context(ctx);
}

namespace elytratest {
using namespace frankenstein::elytra;

struct Pos { int x, y, z; };

Pos unpack(int64_t v) {
    return {static_cast<int>(v << (64 - 38 - 26) >> (64 - 26)), static_cast<int>(v << (64 - 26 - 12) >> (64 - 12)),
            static_cast<int>(v << (64 - 26) >> (64 - 26))};
}

bool blockSolid(int64_t ctx, int x, int y, int z, bool useAir) {
    const auto& context = *reinterpret_cast<const Context*>(ctx);
    if (y < 0 || y >= WORLD_HEIGHT) return false;
    const uint8_t* chunk = context.find(x >> 4, z >> 4);
    if (!chunk) return !useAir;
    return chunkGet(chunk, x & 15, y, z & 15);
}

bool cellFree(int64_t ctx, int maxHeight, Pos p, bool x4, bool useAir) {
    const int size = x4 ? 2 : 1;
    if (p.y < 0 || p.y + size - 1 > maxHeight - 1) return false;
    for (int dx = 0; dx < size; ++dx)
        for (int dy = 0; dy < size; ++dy)
            for (int dz = 0; dz < size; ++dz)
                if (blockSolid(ctx, p.x + dx, p.y + dy, p.z + dz, useAir)) return false;
    return true;
}

struct Result { int count; int finished; std::vector<Pos> path; double ms; };

Result find(int64_t ctx, Pos a, Pos b, bool x4, int timeoutMs, bool useAir, double fake) {
    std::vector<int64_t> packed(262144);
    int32_t finished = -1;
    auto start = std::chrono::steady_clock::now();
    int32_t n = elytra_path_find(ctx, a.x, a.y, a.z, b.x, b.y, b.z, x4, timeoutMs, useAir, fake, packed.data(),
                                 static_cast<int32_t>(packed.size()), &finished);
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    Result r{n, finished, {}, ms};
    for (int i = 0; i < n; ++i) r.path.push_back(unpack(packed[i]));
    return r;
}

bool adjacentAndFree(int64_t ctx, int maxHeight, const Result& r, bool x4, bool useAir) {
    for (size_t i = 0; i < r.path.size(); ++i) {
        if (!cellFree(ctx, maxHeight, r.path[i], x4, useAir)) return false;
        if (i > 0) {
            const Pos& p = r.path[i - 1];
            const Pos& q = r.path[i];
            if (std::abs(p.x - q.x) > 1 || std::abs(p.y - q.y) > 1 || std::abs(p.z - q.z) > 1) return false;
            if (p.x == q.x && p.y == q.y && p.z == q.z) return false;
        }
    }
    return !r.path.empty();
}

int64_t corridor(int maxHeight, int fromCx, int toCx, int fromCz, int toCz) {
    int64_t ctx = elytra_new_context(1, maxHeight);
    for (int cx = fromCx; cx <= toCx; ++cx)
        for (int cz = fromCz; cz <= toCz; ++cz) elytra_allocate_chunk(ctx, cx, cz);
    return ctx;
}

void setSolid(int64_t ctx, int x, int y, int z) {
    auto* chunk = reinterpret_cast<uint8_t*>(elytra_get_chunk(ctx, x >> 4, z >> 4));
    if (chunk) chunkSet(chunk, x & 15, y, z & 15, true);
}

void wallAtX(int64_t ctx, int wx, int yTo, int zFrom, int zTo) {
    for (int y = 0; y <= yTo; ++y)
        for (int z = zFrom; z <= zTo; ++z) setSolid(ctx, wx, y, z);
}

Result findEx(int64_t ctx, Pos a, Pos b, int margin, int timeoutMs, const std::vector<double>& zones = {},
              int lowY = 0, double lowFactor = 1.0) {
    std::vector<int64_t> packed(262144);
    int32_t finished = -1;
    auto start = std::chrono::steady_clock::now();
    int32_t n = elytra_path_find_ex(ctx, a.x, a.y, a.z, b.x, b.y, b.z, margin, timeoutMs, 0, 8.0, zones.data(),
                                    static_cast<int32_t>(zones.size() / 9), lowY, lowFactor, packed.data(),
                                    static_cast<int32_t>(packed.size()), &finished);
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
    Result r{n, finished, {}, ms};
    for (int i = 0; i < n; ++i) r.path.push_back(unpack(packed[i]));
    return r;
}

bool inBox(const Pos& p, int x0, int y0, int z0, int x1, int y1, int z1) {
    return p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1 && p.z >= z0 && p.z <= z1;
}

void clearBlock(int64_t ctx, int x, int y, int z) {
    auto* chunk = reinterpret_cast<uint8_t*>(elytra_get_chunk(ctx, x >> 4, z >> 4));
    if (chunk) chunkSet(chunk, x & 15, y, z & 15, false);
}
}  // namespace elytratest

void testGroup14_ElytraPathfinding(TestStats& stats) {
    using namespace elytratest;
    std::cout << "\n=== [TEST GROUP 14] Elytra Pathfinder Search ===\n";

    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        Result r = find(ctx, {0, 64, 0}, {200, 64, 0}, true, 2000, false, 8.0);
        bool ends = r.count > 0 && r.path.front().x == 0 && r.path.front().y == 64 && r.path.back().x == 200 &&
                    r.path.back().y == 64 && r.path.back().z == 0;
        stats.assert_true(r.finished == 1 && ends && adjacentAndFree(ctx, 128, r, true, false),
                          "Open flight: finished, from start to goal, 26-connected and free");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        wallAtX(ctx, 50, 127, -16, 31);
        for (int y = 63; y <= 65; ++y)
            for (int z = -1; z <= 1; ++z) clearBlock(ctx, 50, y, z);
        Result r = find(ctx, {0, 64, 0}, {100, 64, 0}, true, 2000, false, 8.0);
        bool throughHole = false;
        for (auto& p : r.path) if (p.x == 50 && p.y >= 63 && p.y <= 65 && p.z >= -1 && p.z <= 1) throughHole = true;
        stats.assert_true(r.finished == 1 && throughHole && adjacentAndFree(ctx, 128, r, true, false),
                          "A wall with a 3x3 hole: the path goes through the hole");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        wallAtX(ctx, 50, 127, -16, 31);
        clearBlock(ctx, 50, 64, 0);
        Result tight = find(ctx, {0, 64, 0}, {100, 64, 0}, true, 300, false, 8.0);
        Result loose = find(ctx, {0, 64, 0}, {100, 64, 0}, false, 2000, false, 8.0);
        stats.assert_true(tight.finished != 1 && loose.finished == 1 && adjacentAndFree(ctx, 128, loose, false, false),
                          "A 1x1 hole: closed with 2x2x2 clearance, open without");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        for (int x = 98; x <= 102; ++x)
            for (int y = 62; y <= 66; ++y)
                for (int z = -2; z <= 2; ++z) setSolid(ctx, x, y, z);
        Result r = find(ctx, {0, 64, 0}, {100, 64, 0}, true, 300, false, 8.0);
        stats.assert_true(r.finished == 1 && r.count >= 1 && r.ms < 400,
                          "A goal inside solid blocks: finished at the nearest free cell");
        Result inside = find(ctx, {100, 64, 0}, {0, 64, 0}, true, 300, false, 8.0);
        stats.assert_true(inside.count == -1, "A start inside solid blocks has no path");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, 0, 4, 0, 0);
        Result r = find(ctx, {200, 64, 200}, {0, 64, 0}, true, 300, false, 8.0);
        stats.assert_true(r.count == -1, "A start in an unloaded chunk without air fallback has no path");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = elytra_new_context(1, 128);
        for (int cx = 0; cx <= 4; ++cx)
            for (int cz = 0; cz <= 1; ++cz)
                if (!(cx == 2 && cz == 0)) elytra_allocate_chunk(ctx, cx, cz);
        auto touchesUnloaded = [](const Result& r) {
            for (auto& p : r.path) if ((p.x >> 4) == 2 && (p.z >> 4) == 0) return true;
            return false;
        };
        Result costly = find(ctx, {8, 64, 8}, {72, 64, 8}, true, 2000, true, 8.0);
        Result cheap = find(ctx, {8, 64, 8}, {72, 64, 8}, true, 2000, true, 1.0);
        stats.assert_true(costly.finished == 1 && !touchesUnloaded(costly) && cheap.finished == 1 && touchesUnloaded(cheap),
                          "Unloaded chunks are avoided when they cost more");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = elytra_new_context(1, 384);
        Result r = find(ctx, {0, 100, 0}, {2000000, 100, 0}, true, 300, true, 1.0);
        bool closer = r.count > 0 && std::abs(r.path.back().x - 2000000) < 2000000;
        stats.assert_true(r.finished == 0 && closer && r.ms < 500,
                          "A goal far out of reach: a partial path toward it within the timeout");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        wallAtX(ctx, 50, 120, -16, 31);
        Result r = find(ctx, {0, 64, 0}, {100, 64, 0}, true, 2000, false, 8.0);
        int top = 0;
        for (auto& p : r.path) top = std::max(top, p.y);
        stats.assert_true(r.finished == 1 && top <= 126 && top >= 121, "Over a wall under the roof: never above maxHeight - 2");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 126, -2, 2);
        std::mt19937 rng(9);
        for (int i = 0; i < 4000; ++i) {
            int x = int(rng() % 2000), z = -32 + int(rng() % 80), y0 = int(rng() % 100);
            for (int y = y0; y < y0 + 20 && y < 128; ++y) setSolid(ctx, x, y, z);
        }
        Result r = find(ctx, {0, 64, 0}, {1990, 64, 0}, true, 10000, false, 8.0);
        stats.assert_true(r.finished == 1 && r.ms < 1000 && adjacentAndFree(ctx, 128, r, true, false),
                          "2,000 blocks through 4,000 pillars: finished within 1 s, free and connected");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = elytra_new_context(1, 384);
        std::atomic<int> result{0};
        std::thread search([&] { result = find(ctx, {0, 100, 0}, {2000000, 100, 0}, true, 5000, true, 1.0).count; });
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        elytra_cancel(ctx);
        search.join();
        stats.assert_true(result == -2, "Cancelling stops a running search");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -2, 2, -2, 2);
        std::mt19937 rng(5);
        for (int cx = -2; cx <= 2; ++cx)
            for (int cz = -2; cz <= 2; ++cz)
                for (int i = 0; i < 300; ++i) setSolid(ctx, cx * 16 + int(rng() % 16), 30 + int(rng() % 60), cz * 16 + int(rng() % 16));
        std::uniform_real_distribution<double> c(-30.0, 30.0), h(30.0, 90.0);
        std::vector<double> src(3000), dst(3000);
        for (int i = 0; i < 3000; ++i) { src[i] = (i % 3 == 1) ? h(rng) : c(rng); dst[i] = (i % 3 == 1) ? h(rng) : c(rng); }
        std::vector<uint8_t> expected(1000), got1(1000), got2(1000);
        elytra_raytrace(ctx, 2, 1000, src.data(), dst.data(), expected.data(), nullptr);
        std::thread search([&] { find(ctx, {0, 60, 0}, {2000000, 60, 0}, false, 1000, true, 1.0); });
        std::thread t1([&] { for (int k = 0; k < 10; ++k) elytra_raytrace(ctx, 2, 1000, src.data(), dst.data(), got1.data(), nullptr); });
        std::thread t2([&] { for (int k = 0; k < 10; ++k) elytra_raytrace(ctx, 2, 1000, src.data(), dst.data(), got2.data(), nullptr); });
        t1.join(); t2.join(); search.join();
        stats.assert_true(got1 == expected && got2 == expected, "Raytraces during a search on the same context stay correct");
        elytra_free_context(ctx);
    }
    {
        // A crash landing between basalt pillars: the feet sit in a 1x1 shaft, open air starts 6 blocks up
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        for (int x = 0; x <= 16; ++x)
            for (int y = 60; y <= 69; ++y)
                for (int z = 0; z <= 16; ++z) setSolid(ctx, x, y, z);
        for (int y = 61; y <= 69; ++y) clearBlock(ctx, 8, y, 8);
        Result r = find(ctx, {8, 64, 8}, {150, 80, 8}, true, 2000, false, 8.0);
        bool fromFeet = r.count > 0 && r.path.front().x == 8 && r.path.front().y == 64 && r.path.front().z == 8;
        bool continuous = r.count > 0 && adjacentAndFree(ctx, 128, r, false, false);
        stats.assert_true(r.finished == 1 && fromFeet && continuous,
                          "A start in a narrow shaft: the path climbs out from the feet, step by step");
        for (int y = 70; y <= 75; ++y)
            for (int x = 0; x <= 16; ++x)
                for (int z = 0; z <= 16; ++z) setSolid(ctx, x, y, z);
        for (int y = 70; y <= 75; ++y) clearBlock(ctx, 8, y, 8);
        Result deep = find(ctx, {8, 64, 8}, {150, 80, 8}, true, 300, false, 8.0);
        stats.assert_true(deep.count == -1 && deep.ms < 100, "A shaft deeper than the escape reach still has no path, quickly");
        elytra_free_context(ctx);
    }
    auto wallWithHole = [](int half) {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        wallAtX(ctx, 50, 127, -16, 31);
        for (int y = 64 - half; y <= 64 + half; ++y)
            for (int z = -half; z <= half; ++z) clearBlock(ctx, 50, y, z);
        return ctx;
    };
    {
        int64_t ctx = wallWithHole(3);
        Result r = findEx(ctx, {0, 64, 0}, {100, 64, 0}, 2, 2000);
        bool centred = r.count > 0;
        for (auto& p : r.path) if (p.x == 50 && (std::abs(p.y - 64) > 1 || std::abs(p.z) > 1)) centred = false;
        stats.assert_true(r.finished == 1 && centred, "Margin 2 keeps two blocks from a wall when there is room");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = wallWithHole(1);
        Result wide = findEx(ctx, {0, 64, 0}, {100, 64, 0}, 2, 300);
        Result tight = findEx(ctx, {0, 64, 0}, {100, 64, 0}, 0, 2000);
        stats.assert_true(wide.finished != 1 && tight.finished == 1, "Margin 2 finds nothing through a 3x3 hole; margin 0 does");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        std::vector<double> zones{0, 40, 0, -16, 60, 127, 8, 0, 1e6};
        Result r = findEx(ctx, {0, 64, 0}, {100, 64, 0}, 0, 2000, zones);
        bool outside = r.count > 0;
        for (auto& p : r.path) if (inBox(p, 40, 0, -16, 60, 127, 8)) outside = false;
        stats.assert_true(r.finished == 1 && outside, "A forbidden zone is a wall to the route");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        std::vector<double> zones{0, 40, 0, -16, 60, 127, 4, 0, 50};
        Result r = findEx(ctx, {0, 64, 0}, {100, 64, 0}, 0, 2000, zones);
        bool outside = r.count > 0;
        for (auto& p : r.path) if (inBox(p, 40, 0, -16, 60, 127, 4)) outside = false;
        stats.assert_true(r.finished == 1 && outside, "An avoided zone costs its factor");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = corridor(128, -1, 13, -1, 1);
        Result r = findEx(ctx, {0, 34, 0}, {100, 34, 0}, 0, 2000, {}, 36, 4.0);
        bool high = r.count > 0;
        for (auto& p : r.path) if (p.x >= 33 && p.x <= 66 && p.y < 36) high = false;
        stats.assert_true(r.finished == 1 && high, "Low flight over the lava sea costs extra");
        elytra_free_context(ctx);
    }
}

namespace elytratest {
int64_t dimensionCorridor(int dimension, int maxHeight, int fromCx, int toCx, int fromCz, int toCz) {
    int64_t ctx = elytra_new_context(dimension, maxHeight);
    for (int cx = fromCx; cx <= toCx; ++cx)
        for (int cz = fromCz; cz <= toCz; ++cz) elytra_allocate_chunk(ctx, cx, cz);
    return ctx;
}

void fillBox(int64_t ctx, int x0, int y0, int z0, int x1, int y1, int z1, bool solid) {
    for (int x = x0; x <= x1; ++x)
        for (int y = y0; y <= y1; ++y)
            for (int z = z0; z <= z1; ++z) solid ? setSolid(ctx, x, y, z) : clearBlock(ctx, x, y, z);
}
}  // namespace elytratest

void testGroup14b_ElytraGoalRetarget(TestStats& stats) {
    using namespace elytratest;
    std::cout << "\n=== [TEST GROUP 14b] Elytra Pathfinder Goal Retargeting ===\n";
    {
        // Overworld: Baritone's x/z goal at y 64 lies in terrain whose surface is y 72, with a sealed
        // cave three blocks below: the goal goes to the surface, not into the cave
        int64_t ctx = dimensionCorridor(0, 128, -1, 13, -1, 1);
        fillBox(ctx, 176, 0, -16, 223, 71, 31, true);
        fillBox(ctx, 198, 60, -2, 202, 62, 2, false);
        Result r = find(ctx, {0, 100, 0}, {200, 64, 0}, true, 300, false, 8.0);
        bool surface = r.count > 0 && r.path.back().x == 200 && r.path.back().y == 72 && r.path.back().z == 0;
        stats.assert_true(r.finished == 1 && surface && adjacentAndFree(ctx, 128, r, true, false),
                          "Overworld goal in terrain: moved to the surface above, not a sealed cave below");
        elytra_free_context(ctx);
    }
    {
        // Nether (ceiling): a slab around the goal with a sealed cave nearer than its top face
        int64_t ctx = dimensionCorridor(1, 128, -1, 13, -1, 1);
        fillBox(ctx, 190, 40, -16, 210, 75, 31, true);
        fillBox(ctx, 198, 58, -2, 202, 60, 2, false);
        Result r = find(ctx, {0, 64, 0}, {200, 64, 0}, true, 300, false, 8.0);
        bool above = r.count > 0 && r.path.back().x == 200 && r.path.back().y == 76 && r.path.back().z == 0;
        stats.assert_true(r.finished == 1 && above && adjacentAndFree(ctx, 128, r, true, false),
                          "Nether goal in a slab: the sealed cave is skipped for a reachable cell");
        elytra_free_context(ctx);
    }
    for (int dimension : {1, 0}) {
        // Every free cell near the goal is a sealed cave: fail at once instead of searching to the timeout
        int64_t ctx = dimensionCorridor(dimension, 128, -1, 13, -1, 1);
        for (int cx = 9; cx <= 13; ++cx)
            for (int cz = -1; cz <= 1; ++cz)
                std::memset(reinterpret_cast<uint8_t*>(elytra_get_chunk(ctx, cx, cz)), 0xFF, HEADER_BYTES);
        fillBox(ctx, 198, 60, -2, 202, 62, 2, false);
        Result r = find(ctx, {0, 64, 0}, {200, 64, 0}, true, 2000, false, 8.0);
        stats.assert_true(r.count == -1 && r.ms < 500,
                          dimension == 1 ? "Nether goal with only a sealed cave nearby fails fast"
                                         : "Overworld goal buried to the build limit with only a sealed cave fails fast");
        elytra_free_context(ctx);
    }
    {
        // A goal in an unloaded chunk is left alone: the search still heads toward it
        int64_t ctx = dimensionCorridor(0, 128, -1, 4, -1, 1);
        Result r = find(ctx, {0, 64, 0}, {200, 64, 0}, true, 300, false, 8.0);
        stats.assert_true(r.count > 1 && r.finished == 0, "A goal in an unloaded chunk still gets a partial path toward it");
        elytra_free_context(ctx);
    }
}

void testGroup12b_ElytraChunkWrites(TestStats& stats) {
    using namespace frankenstein::elytra;
    std::cout << "\n=== [TEST GROUP 12b] Elytra Chunk Store Locked Writes ===\n";
    int64_t ctx = elytra_new_context(1, 128);
    std::vector<uint8_t> buf(CHUNK_BYTES, 0);
    chunkSet(buf.data(), 3, 70, 4, true);
    stats.assert_true(elytra_insert_chunk(ctx, 2, 2, buf.data(), static_cast<int64_t>(CHUNK_BYTES)) == 1,
                      "A whole chunk is inserted");
    auto* chunk = reinterpret_cast<const uint8_t*>(elytra_get_chunk(ctx, 2, 2));
    stats.assert_true(chunk && chunkGet(chunk, 3, 70, 4) && !chunkGet(chunk, 4, 70, 4) &&
                          elytra_has_chunk_from_java(ctx, 2, 2) == 1,
                      "The inserted chunk holds the given bytes");
    std::vector<uint8_t> other(CHUNK_BYTES, 0);
    chunkSet(other.data(), 9, 9, 9, true);
    elytra_insert_chunk(ctx, 2, 2, other.data(), static_cast<int64_t>(CHUNK_BYTES));
    auto* again = reinterpret_cast<const uint8_t*>(elytra_get_chunk(ctx, 2, 2));
    stats.assert_true(again == chunk && chunkGet(again, 9, 9, 9) && !chunkGet(again, 3, 70, 4),
                      "Inserting again overwrites the chunk in place");
    stats.assert_true(elytra_insert_chunk(ctx, 5, 5, buf.data(), 100) == 0 && elytra_insert_chunk(ctx, 5, 5, nullptr,
                          static_cast<int64_t>(CHUNK_BYTES)) == 0 && elytra_insert_chunk(0, 5, 5, buf.data(),
                          static_cast<int64_t>(CHUNK_BYTES)) == 0 && elytra_get_chunk(ctx, 5, 5) == 0,
                      "Bad sizes, buffers and contexts insert nothing");

    stats.assert_true(elytra_set_block(ctx, 37, 80, 38, 1) == 1 && chunkGet(again, 5, 80, 6), "A locked block write sets it");
    stats.assert_true(elytra_set_block(ctx, 37, 80, 38, 0) == 1 && !chunkGet(again, 5, 80, 6), "A locked block write clears it");
    elytra_allocate_chunk(ctx, -1, -1);
    elytra_set_block(ctx, -1, 10, -1, 1);
    stats.assert_true(chunkGet(reinterpret_cast<const uint8_t*>(elytra_get_chunk(ctx, -1, -1)), 15, 10, 15),
                      "Negative block coordinates land in the right chunk");
    stats.assert_true(elytra_set_block(ctx, 500, 10, 500, 1) == 0 && elytra_set_block(ctx, 37, 384, 38, 1) == 0 &&
                          elytra_set_block(ctx, 37, -1, 38, 1) == 0 && elytra_set_block(0, 0, 0, 0, 1) == 0,
                      "Block writes outside a chunk or the height do nothing");
    elytra_free_context(ctx);

    // A reader never sees a re-sent chunk half filled
    ctx = elytra_new_context(1, 128);
    for (int cx = 0; cx <= 2; ++cx) elytra_allocate_chunk(ctx, cx, 0);
    std::vector<uint8_t> solid(CHUNK_BYTES, 0);
    std::memset(solid.data() + HEADER_BYTES, 0xFF, CHUNK_BYTES - HEADER_BYTES);
    elytra_insert_chunk(ctx, 1, 0, solid.data(), static_cast<int64_t>(CHUNK_BYTES));
    std::atomic<bool> stop{false};
    std::atomic<int> seenAir{0};
    std::thread reader([&] {
        while (!stop) if (elytra_is_visible(ctx, 2, 0.5, 64.5, 8.5, 47.5, 64.5, 8.5) == 1) ++seenAir;
    });
    for (int i = 0; i < 100000; ++i) elytra_insert_chunk(ctx, 1, 0, solid.data(), static_cast<int64_t>(CHUNK_BYTES));
    stop = true;
    reader.join();
    stats.assert_true(seenAir == 0, "Concurrent readers never see a chunk insert half done");
    elytra_free_context(ctx);
}

void runElytraBenchmark() {
    using namespace elytratest;
    int64_t ctx = corridor(128, -1, 126, -2, 2);
    std::mt19937 rng(9);
    for (int i = 0; i < 4000; ++i) {
        int x = int(rng() % 2000), z = -32 + int(rng() % 80), y0 = int(rng() % 100);
        for (int y = y0; y < y0 + 20 && y < 128; ++y) setSolid(ctx, x, y, z);
    }
    Result r = find(ctx, {0, 64, 0}, {1990, 64, 0}, true, 10000, false, 8.0);
    std::cout << "\n  Elytra pathfinder: 2,000-block flight through pillars: \033[92m" << std::fixed << std::setprecision(1)
              << r.ms << " ms\033[0m, " << r.count << " positions, finished=" << r.finished << "\n";
    elytra_free_context(ctx);
}

void testGroup15_ElytraBaritoneConditions(TestStats& stats) {
    using namespace elytratest;
    std::cout << "\n=== [TEST GROUP 15] Elytra Pathfinder Under Baritone's Arguments ===\n";
    // Baritone: useAirIfChunkNotLoaded = true, fakeChunkCost = 8, timeout 10 s; loaded area around the player only
    auto loadedAround = [](int radiusChunks) {
        int64_t ctx = elytra_new_context(1, 128);
        for (int cx = -radiusChunks; cx <= radiusChunks; ++cx)
            for (int cz = -radiusChunks; cz <= radiusChunks; ++cz) elytra_allocate_chunk(ctx, cx, cz);
        return ctx;
    };
    {
        int64_t ctx = loadedAround(4);
        for (int x = 40; x <= 50; ++x)
            for (int y = 55; y <= 70; ++y)
                for (int z = -5; z <= 5; ++z) setSolid(ctx, x, y, z);
        Result r = find(ctx, {0, 64, 0}, {45, 64, 0}, true, 10000, true, 8.0);
        const Pos& end = r.count > 0 ? r.path.back() : Pos{0, 0, 0};
        const double gap = std::sqrt(double((end.x - 45) * (end.x - 45) + (end.y - 64) * (end.y - 64) + end.z * end.z));
        stats.assert_true(r.finished == 1 && r.ms < 2000 && gap <= 12 && adjacentAndFree(ctx, 128, r, true, true),
                          "A goal inside solid blocks: finishes at the nearest free cell, quickly");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = loadedAround(4);
        setSolid(ctx, 0, 64, 0);  // e.g. crimson roots: Baritone packs every non-air block except mushrooms as solid
        Result r = find(ctx, {0, 64, 0}, {30, 70, 10}, true, 10000, true, 8.0);
        const Pos& first = r.path.empty() ? Pos{99, 99, 99} : r.path.front();
        const bool near = std::abs(first.x) <= 2 && std::abs(first.y - 64) <= 2 && std::abs(first.z) <= 2;
        stats.assert_true(r.finished == 1 && r.count > 1 && near && adjacentAndFree(ctx, 128, r, true, true),
                          "A start cell holding a solid plant: the path starts at the nearest free cell");
        elytra_free_context(ctx);
    }
    {
        // Flying under a ceiling: the player's cell lacks 2x2x2 clearance (seen in game near netherrack)
        int64_t ctx = loadedAround(4);
        for (int x = -3; x <= 3; ++x)
            for (int z = -3; z <= 3; ++z) setSolid(ctx, x, 81, z);
        setSolid(ctx, 1, 80, 0);
        Result r = find(ctx, {0, 80, 0}, {300, 64, 0}, true, 10000, true, 8.0);
        stats.assert_true(r.count > 1 && adjacentAndFree(ctx, 128, r, true, true),
                          "A start without clearance under a ceiling: a usable path, not just the start");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = loadedAround(2);
        elytra_cancel(ctx);
        Result r = find(ctx, {0, 64, 0}, {2000000, 64, 0}, true, 10000, true, 8.0);
        stats.assert_true(r.count == -2 && r.ms < 100, "A cancel before the search starts is not lost");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = loadedAround(8);
        std::mt19937 rng(21);
        for (int i = 0; i < 1500; ++i) {
            int x = -128 + int(rng() % 272), z = -128 + int(rng() % 272), y0 = int(rng() % 100);
            for (int y = y0; y < y0 + 20 && y < 128; ++y) setSolid(ctx, x, y, z);
        }
        Result near = find(ctx, {0, 64, 0}, {2000, 64, 300}, true, 10000, true, 8.0);
        Result far = find(ctx, {0, 64, 0}, {10000, 64, -2000}, true, 10000, true, 8.0);
        std::cout << "     2,000 blocks: " << near.ms << " ms (finished=" << near.finished << "), 10,000 blocks: " << far.ms
                  << " ms (finished=" << far.finished << ")\n";
        stats.assert_true(near.finished == 1 && near.ms < 1000, "2,000 blocks out of a loaded area: finished within 1 s");
        stats.assert_true(far.finished == 1 && far.ms < 3000, "10,000 blocks out of a loaded area: finished within 3 s");
        elytra_free_context(ctx);
    }
    {
        int64_t ctx = loadedAround(3);
        std::atomic<bool> stop{false};
        std::thread writer([&] {
            while (!stop) {
                for (int cx = -3; cx <= 3; ++cx) elytra_allocate_chunk(ctx, cx, 0);
                elytra_cull_far_chunks(ctx, 0, 0, 10000);
            }
        });
        bool consistent = true;
        for (int i = 0; i < 20000; ++i) {
            const int v = elytra_is_visible(ctx, 1, -40.5, 64.5, 8.5, 40.5, 70.5, 8.5);
            if (v != 0 && v != 1) consistent = false;
        }
        stop = true;
        writer.join();
        stats.assert_true(consistent, "Raytraces while chunks are replaced on another thread do not crash");
        elytra_free_context(ctx);
    }
}

void testTungstenWorldAndDanger(TestStats& stats) {
    std::cout << "\n=== [TEST GROUP 16] Tungsten WorldMirror, VoxelPhysicsProps & DangerSnapshot ===\n";
    using namespace frankenstein::tungsten;

    stats.assert_true(sizeof(VoxelPhysicsProps) == 64, "VoxelPhysicsProps is 64-byte cache-line sized");

    WorldMirror world(-64, 384);
    stats.assert_true(world.slabCount() == 0, "Fresh WorldMirror allocates zero slabs");
    stats.assert_true(world.getArchetype(-17, -60, -33) == 0, "Empty chunk returns archetype 0 (EMPTY)");

    VoxelPhysicsProps table[4]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].slipperiness = 0.6f;
    table[0].velMulXZ = 1.0f;
    table[0].velMulY = 1.0f;
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].slipperiness = 0.6f;
    table[1].velMulXZ = 1.0f;
    table[1].velMulY = 1.0f;
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[2].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[2].slipperiness = 0.989f; // Blue ice
    table[2].velMulXZ = 1.0f;
    table[2].velMulY = 1.0f;
    table[3].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[3].flags = VF_LAVA | VF_HAZARD_LETHAL;
    world.setArchetypeTable(table, 4);

    // All-zero section stays unallocated
    std::vector<uint16_t> emptySec(4096, 0);
    world.putSection(-2, -3, 0, emptySec.data());
    stats.assert_true(world.slabCount() == 0, "All-zero putSection reuses zero page without allocating slab");

    // Non-empty section at chunk (-2, -3), section 0 (y = -64..-49)
    std::vector<uint16_t> sec(4096, 0);
    // x = -17 => cx = -2, localX = 15; y = -60 => sec = 0, localY = 4; z = -33 => cz = -3, localZ = 15
    int idx = (4 << 8) | (15 << 4) | 15;
    sec[idx] = 2;
    world.putSection(-2, -3, 0, sec.data());
    stats.assert_true(world.slabCount() == 1, "Non-empty section allocates one 16KB-aligned slab");
    stats.assert_true((reinterpret_cast<uintptr_t>(world.slabData(0)) % 16384) == 0,
                      "WorldMirror slab base pointer is 16,384-byte page aligned for Metal zero-copy");
    stats.assert_true(world.getArchetype(-17, -60, -33) == 2,
                      "putSection negative coordinate (-17, -60, -33) round-trips archetype 2");
    stats.assert_true(std::abs(world.getProps(-17, -60, -33).slipperiness - 0.989f) < 1e-6f,
                      "getProps returns blue-ice slipperiness 0.989f");

    world.setBlock(-18, -55, -34, 3);
    stats.assert_true(world.getArchetype(-18, -55, -34) == 3, "setBlock updates negative coordinate in-place");
    world.unloadChunk(-2, -3);
    stats.assert_true(world.getArchetype(-17, -60, -33) == 0, "unloadChunk resets chunk lookups to 0");

    // DangerSnapshot parity with DangerField.kt
    DangerSnapshot danger;
    DangerZone zForbid{};
    zForbid.minX = 10; zForbid.minY = 60; zForbid.minZ = 10;
    zForbid.maxX = 20; zForbid.maxY = 70; zForbid.maxZ = 20;
    zForbid.isSphere = 0;
    zForbid.factor = DANGER_FORBID;

    DangerEntityInput enemy{};
    enemy.x = 0.5; enemy.y = 64.0; enemy.z = 0.5;
    enemy.vx = 0.3; enemy.vy = 0.0; enemy.vz = 0.0; // projects min(0.3*30, 12.0) = +9.0 along X
    enemy.threatLevel = 3; // scale: radius * 1.5, 1 + (cost-1)*2.5
    enemy.isPlayer = 1;
    enemy.isCreeper = 0;

    DangerEntityInput teleporter{};
    teleporter.x = -50.5; teleporter.y = 64.0; teleporter.z = 0.5;
    teleporter.vx = 5.0; teleporter.vy = 0.0; teleporter.vz = 0.0; // raw 150.0 -> clamped to +12.0!
    teleporter.threatLevel = 1;
    teleporter.isPlayer = 1;

    DangerProjectile arrow{};
    arrow.x = 0.5f; arrow.y = 65.0f; arrow.z = -5.0f;
    arrow.vx = 0.0f; arrow.vy = 0.0f; arrow.vz = 1.0f;
    arrow.gravity = 0.0f;

    danger.rebuild(&zForbid, 1, &enemy, 1, 4, 5.0, nullptr, 0, 0, 1.0, nullptr, 0, &arrow, 1);
    stats.assert_true(danger.costFactor(15, 64, 15) >= DANGER_FORBID, "Forbidden zone returns DANGER_FORBID");
    // Threat-3 player: baseRadius=4 * 1.5 = 6.0, baseCost=5 -> 1 + 4*2.5 = 11.0; projected to x=9.5, so x=14 (14.5 - 9.5 = 5.0 <= 6.0) is inside!
    stats.assert_true(std::abs(danger.costFactor(14, 64, 0) - 11.0) < 1e-5,
                      "Threat-3 moving player capsule projects 9 blocks forward and applies 11.0x cost");
    stats.assert_true(std::abs(danger.costFactor(20, 64, 0) - 1.0) < 1e-5,
                      "Point beyond projected capsule radius stays neutral 1.0x");

    DangerSnapshot clampCheck;
    clampCheck.rebuild(nullptr, 0, &teleporter, 1, 4, 5.0, nullptr, 0, 0, 1.0, nullptr, 0, &arrow, 1);
    // Teleporter at -50.5 clamped to -38.5 (radius 4): x=-35 (-34.5, dist 4.0) penalized, x=-20 (-19.5) must be 1.0!
    stats.assert_true(std::abs(clampCheck.costFactor(-35, 64, 0) - 5.0) < 1e-5, "Clamped 12m lookahead covers -35");
    stats.assert_true(std::abs(clampCheck.costFactor(-20, 64, 0) - 1.0) < 1e-5, "Teleport velocity spike vx=5.0 is clamped at 12m");
    stats.assert_true(clampCheck.arrowThreatCost(0.5f, 64.0f, 0.0f, 5, 0.6f, 1.8f) > 50.0f,
                      "Arrow at (0.5, 65, -5) moving +1Z/tick hits body at (0.5, 64, 0) on tick 5");
    stats.assert_true(clampCheck.arrowThreatCost(3.5f, 64.0f, 0.0f, 5, 0.6f, 1.8f) == 0.0f,
                      "Sidestepped body at x=3.5 clears arrow with 0 threat cost");
}

static void testTungstenPhysicsKernels(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 17] Tungsten Multi-Modal Physics Kernels (Player / Boat / Elytra) ===\n";

    // Build shared archetype palette:
    // 0 = AIR, 1 = STONE, 2 = BOTTOM_SLAB, 3 = WATER (level 8), 4 = LADDER + WALL, 5 = SLIME, 6 = BLUE_ICE
    VoxelPhysicsProps table[8]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].slipperiness = 0.6f;
    table[0].velMulXZ = 1.0f;
    table[0].velMulY = 1.0f;

    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);

    table[2] = table[0];
    table[2].shapeType = static_cast<uint8_t>(VoxelShapeType::BOTTOM_SLAB);

    table[3] = table[0];
    table[3].flags = VF_WATER;
    table[3].fluidLevel = 8;

    table[4] = table[0];
    table[4].shapeType = static_cast<uint8_t>(VoxelShapeType::LADDER);
    table[4].shapeMeta = 2; // West-side ladder sheet
    table[4].flags = VF_CLIMBABLE;

    table[5] = table[0];
    table[5].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[5].slipperiness = 0.8f;
    table[5].flags = VF_SLIME;

    table[6] = table[0];
    table[6].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[6].slipperiness = 0.989f;

    // 1. 4-block sprint-jump parkour (with vanilla momentum pre-jump) vs 5-block flat gap
    {
        auto runParkourGap = [&](int gapBlocks) -> PlayerSimState {
            WorldMirror wm(-64, 384);
            wm.setArchetypeTable(table, 7);
            // Runway x=-4..4 at y=63 (ledge at x=5.0; max supported center x = 5.299)
            for (int x = -4; x <= 4; ++x) {
                for (int z = -2; z <= 2; ++z) wm.setBlock(x, 63, z, 1);
            }
            // Landing platform after `gapBlocks` air cells (x = 5 .. 4 + gapBlocks are AIR)
            for (int x = 5 + gapBlocks; x <= 14 + gapBlocks; ++x) {
                for (int z = -2; z <= 2; ++z) wm.setBlock(x, 63, z, 1);
            }
            std::vector<uint32_t> handles;
            std::vector<const uint16_t*> slabs;
            WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 3, handles, slabs);

            // Try takeoff offsets on the runway so the momentum pre-jump lands right at the [5.05..5.28] takeoff edge
            PlayerSimState best{};
            for (int i = 0; i < 20; ++i) {
                PlayerSimState p{};
                p.x = -2.2f + static_cast<float>(i) * 0.05f;
                p.y = 64.0f;
                p.z = 0.5f;
                p.vy = -0.0784f;
                p.yaw = -90.0f; // +X direction
                p.flags = PSF_ON_GROUND | PSF_SPRINTING;
                p.speedAmp = -1;
                p.jumpBoostAmp = -1;

                int jumps = 0;
                for (int t = 0; t < 45; ++t) {
                    ControlInput u{};
                    u.forward = 1;
                    u.flags = CI_SPRINT;
                    if ((p.flags & PSF_ON_GROUND) != 0u) {
                        if (jumps == 0 && p.x >= 1.2f) {
                            u.flags |= CI_JUMP; // momentum pre-jump
                            jumps = 1;
                        } else if (jumps == 1 && p.x >= 4.95f && p.x <= 5.299f) {
                            u.flags |= CI_JUMP; // ledge takeoff jump
                            jumps = 2;
                        }
                    }
                    stepPlayerTick(p, u, pod);
                    if (jumps == 2 && (p.flags & PSF_ON_GROUND) != 0u && p.x >= static_cast<float>(5 + gapBlocks) - 0.299f) {
                        return p;
                    }
                    if (p.y < 62.0f) break;
                }
                best = p;
            }
            return best;
        };

        PlayerSimState p4 = runParkourGap(4);
        PlayerSimState p5 = runParkourGap(5);
        stats.assert_true((p4.flags & PSF_ON_GROUND) != 0 && std::abs(p4.y - 64.0f) < 1e-3f && p4.x >= 8.7f,
                          "4-block sprint-jump parkour lands safely on far platform at y=64");
        stats.assert_true(p5.y < 63.9f,
                          "5-block flat sprint-jump misses far platform (y < 64)");
    }

    // 2. MC 1.21.11 diagonal movement normalization (no sqrt(2) speed exploit)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        for (int x = -16; x <= 16; ++x)
            for (int z = -16; z <= 16; ++z)
                wm.setBlock(x, 63, z, 1);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 2, handles, slabs);

        PlayerSimState card{};
        card.x = 0.5f; card.y = 64.0f; card.z = 0.5f;
        card.flags = PSF_ON_GROUND;
        card.speedAmp = -1; card.jumpBoostAmp = -1;

        PlayerSimState diag = card;

        for (int t = 0; t < 10; ++t) {
            ControlInput uc{}; uc.forward = 1; uc.strafe = 0;
            ControlInput ud{}; ud.forward = 1; ud.strafe = 1;
            stepPlayerTick(card, uc, pod);
            stepPlayerTick(diag, ud, pod);
        }
        float cardSpeed = std::hypot(card.vx, card.vz);
        float diagSpeed = std::hypot(diag.vx, diag.vz);
        // MC 26.2 modifyInputSpeedForSquareMovement: a diagonal input reaches length 1.0, a cardinal one 0.98
        stats.assert_true(cardSpeed > 0.05f && std::abs(diagSpeed / cardSpeed - 1.0f / 0.98f) < 1e-3f,
                          "MC 26.2 diagonal walk speed is 1/0.98 of cardinal walk speed (square-movement input)");
    }

    // 3a. Sneak ledge clamp
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        wm.setBlock(0, 63, 0, 1);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 2, handles, slabs);

        PlayerSimState s{};
        s.x = 0.5f; s.y = 64.0f; s.z = 0.5f;
        s.yaw = -90.0f; // +X into air
        s.flags = PSF_ON_GROUND;
        s.speedAmp = -1; s.jumpBoostAmp = -1;
        for (int t = 0; t < 25; ++t) {
            ControlInput u{}; u.forward = 1; u.flags = CI_SNEAK;
            stepPlayerTick(s, u, pod);
        }
        stats.assert_true((s.flags & PSF_ON_GROUND) != 0 && std::abs(s.y - 64.0f) < 1e-4f && s.x <= 1.31f,
                          "Sneaking toward cliff edge clamps at ledge overhang without falling");
    }

    // 3b. Step-up onto 0.5m bottom slab (0.6f stepHeight)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        for (int x = -1; x <= 4; ++x) wm.setBlock(x, 63, 0, 1);
        wm.setBlock(2, 64, 0, 2); // bottom slab at x=2, y=64 (top = 64.5)
        wm.setBlock(3, 64, 0, 2);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 2, handles, slabs);

        PlayerSimState s{};
        s.x = 0.5f; s.y = 64.0f; s.z = 0.5f;
        s.yaw = -90.0f;
        s.flags = PSF_ON_GROUND;
        s.speedAmp = -1; s.jumpBoostAmp = -1;
        for (int t = 0; t < 20; ++t) {
            ControlInput u{}; u.forward = 1;
            stepPlayerTick(s, u, pod);
        }
        stats.assert_true(std::abs(s.y - 64.5f) < 1e-3f && s.x > 2.2f,
                          "Walking into 0.5m bottom slab steps up smoothly to y=64.5");
    }

    // 3c. Water buoyancy + 3d. Ladder climb + 3e. 7-block slime bounce
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        // Water pool at x=0, z=0, y=60..65
        wm.setBlock(0, 59, 0, 1);
        for (int y = 60; y <= 65; ++y) wm.setBlock(0, y, 0, 3);
        // Ladder wall at x=11, y=64..68 with ladder in x=10, y=64..68
        wm.setBlock(10, 63, 0, 1);
        for (int y = 64; y <= 68; ++y) {
            wm.setBlock(11, y, 0, 1);
            wm.setBlock(10, y, 0, 4);
        }
        // Slime landing pad at x=20, y=63, z=0
        for (int dx = -1; dx <= 1; ++dx)
            for (int dz = -1; dz <= 1; ++dz)
                wm.setBlock(20 + dx, 63, dz, 5);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(10, 64, 0, 3, handles, slabs);

        PlayerSimState swimmer{};
        swimmer.x = 0.5f; swimmer.y = 61.0f; swimmer.z = 0.5f;
        swimmer.speedAmp = -1; swimmer.jumpBoostAmp = -1;
        for (int t = 0; t < 15; ++t) {
            ControlInput u{}; u.flags = CI_JUMP;
            stepPlayerTick(swimmer, u, pod);
        }
        stats.assert_true((swimmer.flags & PSF_TOUCHING_WATER) != 0 && swimmer.y > 61.4f,
                          "Water jump buoyancy lifts submerged player upward");

        PlayerSimState climber{};
        climber.x = 10.5f; climber.y = 64.0f; climber.z = 0.5f;
        climber.yaw = -90.0f; // push +X into wall at x=11
        climber.flags = PSF_ON_GROUND;
        climber.speedAmp = -1; climber.jumpBoostAmp = -1;
        for (int t = 0; t < 15; ++t) {
            ControlInput u{}; u.forward = 1;
            stepPlayerTick(climber, u, pod);
        }
        stats.assert_true((climber.flags & PSF_CLIMBING) != 0 && climber.y > 65.5f,
                          "Ladder collision ascends climbable column cleanly");

        PlayerSimState bouncer{};
        bouncer.x = 20.5f; bouncer.y = 71.0f; bouncer.z = 0.5f; // 7 blocks above y=64 top face
        bouncer.speedAmp = -1; bouncer.jumpBoostAmp = -1;
        float maxReboundY = 64.0f;
        bool bounced = false;
        for (int t = 0; t < 40; ++t) {
            ControlInput u{};
            stepPlayerTick(bouncer, u, pod);
            if (bouncer.flags & PSF_SLIME_BOUNCE) bounced = true;
            if (bounced && bouncer.y > maxReboundY) maxReboundY = bouncer.y;
        }
        stats.assert_true(bounced && (maxReboundY - 64.0f) > 3.0f,
                          "7-block unsneaked drop onto VF_SLIME rebounds > 3.0 blocks upward");
    }

    // 4a. BoatModel blue-ice parity (< 1e-4f over 20 ticks)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        for (int x = -32; x <= 32; ++x)
            for (int z = -32; z <= 32; ++z)
                wm.setBlock(x, 63, z, 6); // BLUE_ICE
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 3, handles, slabs);

        BoatSimState b{};
        b.x = 0.5f; b.y = 64.0f; b.z = 0.5f;
        b.vx = 0.2f; b.vz = 0.5f;
        b.yaw = 15.0f; b.deltaRot = 2.0f;
        b.surface = static_cast<uint8_t>(BoatSimSurface::BLUE_ICE);

        // Exact BoatModel.kt double-precision reference
        double rx = 0.5, rz = 0.5, rvx = 0.2, rvz = 0.5;
        float ryaw = 15.0f, rdrot = 2.0f;
        auto wrapDeg = [](float a) {
            float d = std::fmod(a, 360.0f);
            if (d >= 180.0f) d -= 360.0f;
            if (d < -180.0f) d += 360.0f;
            return d;
        };

        for (int t = 0; t < 20; ++t) {
            bool up = (t < 14);
            bool down = (t >= 14 && t < 17);
            bool left = (t % 3 == 0);
            bool right = (t % 5 == 0);

            ControlInput u{};
            u.forward = up ? 1 : (down ? -1 : 0);
            if (left) u.flags |= CI_PADDLE_L;
            if (right) u.flags |= CI_PADDLE_R;
            stepBoatTick(b, u, pod);

            const double m = 0.989;
            float nextDrot = rdrot * static_cast<float>(m);
            if (left) nextDrot -= 1.0f;
            if (right) nextDrot += 1.0f;
            float nextYaw = wrapDeg(ryaw + nextDrot);
            double accel = 0.0;
            if (left != right && !up && !down) accel += 0.005;
            if (up) accel += 0.04;
            if (down) accel += -0.005;
            double rad = static_cast<double>(nextYaw) * (3.14159265358979323846 / 180.0);
            rvx = rvx * m + (-std::sin(rad)) * accel;
            rvz = rvz * m + std::cos(rad) * accel;
            rx += rvx;
            rz += rvz;
            ryaw = nextYaw;
            rdrot = nextDrot;
        }
        float posErr = static_cast<float>(std::hypot(b.x - rx, b.z - rz));
        stats.assert_true(posErr < 1e-4f,
                          "stepBoatTick on BLUE_ICE matches BoatModel.step within < 1e-4f over 20 ticks");
    }

    // 4b. FlightModel boosted-step parity (< 1e-4f over 20 ticks) + belowMinY void guard
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 7);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 120, 0, 3, handles, slabs);

        ElytraSimState e{};
        e.x = 0.0f; e.y = 120.0f; e.z = 0.0f;
        e.vx = 0.0f; e.vy = -0.1f; e.vz = 0.8f;
        e.yaw = 0.0f; e.pitch = 10.0f;

        double rx = 0.0, ry = 120.0, rz = 0.0;
        double rvx = 0.0, rvy = -0.1, rvz = 0.8;
        float ryaw = 0.0f, rpitch = 10.0f;
        int rBoostTicks = 0;
        const double DEG = 3.14159265358979323846 / 180.0;
        auto lookVec = [&](float yw, float pt, double& lx, double& ly, double& lz) {
            double y = yw * DEG, p = pt * DEG;
            lx = -std::sin(y) * std::cos(p);
            ly = -std::sin(p);
            lz = std::cos(y) * std::cos(p);
        };

        for (int t = 0; t < 20; ++t) {
            ControlInput u{};
            u.yawDelta = (t < 10) ? 2.5f : -1.5f;
            u.pitchDelta = (t == 5) ? -18.0f : 0.5f;
            if (t == 2) u.flags |= CI_BOOST; // trigger 20-tick rocket boost

            double prevLx, prevLy, prevLz;
            lookVec(ryaw, rpitch, prevLx, prevLy, prevLz);
            if (u.flags & CI_BOOST) {
                rBoostTicks = 20;
            }
            if (rBoostTicks > 0) {
                rvx += prevLx * 0.1 + (prevLx * 1.5 - rvx) * 0.5;
                rvy += prevLy * 0.1 + (prevLy * 1.5 - rvy) * 0.5;
                rvz += prevLz * 0.1 + (prevLz * 1.5 - rvz) * 0.5;
                --rBoostTicks;
            }
            ryaw += u.yawDelta;
            rpitch += u.pitchDelta;

            double lx, ly, lz;
            lookVec(ryaw, rpitch, lx, ly, lz);
            double pitchRad = rpitch * DEG;
            double hLook = std::sqrt(lx * lx + lz * lz);
            double flat = std::sqrt(rvx * rvx + rvz * rvz);
            double lookLen = std::sqrt(lx * lx + ly * ly + lz * lz);
            double lift = std::cos(pitchRad);
            lift = lift * lift * std::min(1.0, lookLen / 0.4);
            rvy += -0.08 + lift * 0.06;
            if (rvy < 0.0 && hLook > 0.0) {
                double speedUp = rvy * -0.1 * lift;
                rvy += speedUp;
                rvx += lx * speedUp / hLook;
                rvz += lz * speedUp / hLook;
            }
            if (pitchRad < 0.0 && hLook > 0.0) {
                double climb = flat * (-std::sin(pitchRad)) * 0.04;
                rvy += climb * 3.2;
                rvx -= lx * climb / hLook;
                rvz -= lz * climb / hLook;
            }
            if (hLook > 0.0) {
                rvx += (lx / hLook * flat - rvx) * 0.1;
                rvz += (lz / hLook * flat - rvz) * 0.1;
            }
            rvx *= 0.99;
            rvy *= 0.98;
            rvz *= 0.99;
            rx += rvx;
            ry += rvy;
            rz += rvz;

            stepElytraTick(e, u, pod, 10.0f);
        }
        float flightErr = static_cast<float>(std::sqrt((e.x - rx) * (e.x - rx) + (e.y - ry) * (e.y - ry) + (e.z - rz) * (e.z - rz)));
        stats.assert_true(flightErr < 1e-4f && e.rocketsUsed == 1 && e.belowMinY == 0,
                          "stepElytraTick matches FlightModel.boostedStep within < 1e-4f over 20 ticks");

        ElytraSimState voidCheck{};
        voidCheck.y = 13.5f; voidCheck.vy = -1.0f;
        ControlInput uZero{};
        stepElytraTick(voidCheck, uZero, pod, 13.0f);
        stats.assert_true(voidCheck.belowMinY == 1,
                          "stepElytraTick flags belowMinY = 1 when trajectory drops under minSafeY");
    }
}

static void testTungstenMacroPlanner(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 18] Tungsten MacroPlanner & Baritone-Cited Rules ===\n";

    // Palette:
    // 0 = AIR (replaceable)
    // 1 = STONE (breakable 15 ticks, canPlaceAgainst)
    // 2 = BEDROCK (unbreakable INFINITY, canPlaceAgainst)
    // 3 = LAVA (VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE)
    // 4 = POWDER_SNOW (EMPTY shape, VF_POWDER_SNOW, breakable 4 ticks)
    // 5 = MOSS_CARPET (CARPET shape 0.0625, non-replaceable, breakable 3 ticks)
    VoxelPhysicsProps table[8]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].flags = VF_REPLACEABLE;
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;

    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[1].breakTicks = 15.0f;

    table[2] = table[1];
    table[2].flags = VF_CAN_PLACE_AGAINST | VF_AVOID_BREAKING;
    table[2].breakTicks = INFINITY;

    table[3] = table[0];
    table[3].flags = VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE;
    table[3].fluidLevel = 8;

    table[4] = table[0];
    table[4].flags = VF_POWDER_SNOW;
    table[4].breakTicks = 4.0f;

    table[5] = table[0];
    table[5].shapeType = static_cast<uint8_t>(VoxelShapeType::CARPET);
    table[5].flags = VF_NONE; // non-replaceable thin carpet!
    table[5].breakTicks = 3.0f;

    DangerSnapshot noDanger;
    PlaceRefusalTable noRefusals;

    auto defaultCfg = [](double feetY = 64.0) {
        MacroPlanSettings c{};
        c.allowBreak = true;
        c.allowPlace = true;
        c.allowParkour = true;
        c.allowSprint = true;
        c.hasThrowaway = true;
        c.maxFallNoWater = 3;
        c.worldBorderMinX = -30000000;
        c.worldBorderMaxX = 30000000;
        c.worldBorderMinZ = -30000000;
        c.worldBorderMaxZ = 30000000;
        c.primaryTimeoutMs = 200.0f;
        c.failureTimeoutMs = 250.0f;
        c.startFeetY = feetY;
        return c;
    };

    // 1. 4-block parkour vs sneak-backplace bridge + PlaceRefusalTable detour
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        // Platform A: x=-2..0, z=-2..2 at y=63; Platform B: x=5..7, z=-2..2 at y=63 (4 air blocks x=1..4)
        for (int z = -2; z <= 2; ++z) {
            for (int x = -2; x <= 0; ++x) wm.setBlock(x, 63, z, 1);
            for (int x = 5; x <= 7; ++x) wm.setBlock(x, 63, z, 1);
        }

        MacroGoal goal = MacroGoal::exact(5, 64, 0);
        MacroPlanSettings parkourCfg = defaultCfg(64.0);
        parkourCfg.allowParkour = true;
        parkourCfg.allowPlace = false;
        MacroPlanResult rParkour = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, goal, parkourCfg, nullptr);
        stats.assert_true(!rParkour.reachedGoal,
                          "MacroPlanner refuses a 4-block flat parkour gap (Baritone MovementParkour max 3-gap)");

        MacroPlanSettings bridgeCfg = defaultCfg(64.0);
        bridgeCfg.allowParkour = false;
        MacroPlanResult rBridge = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, goal, bridgeCfg, nullptr);
        int placedCount = 0;
        for (const auto& wp : rBridge.waypoints) placedCount += wp.toPlaceCount;
        const double bridgeStep = ActionCosts::SNEAK_ONE_BLOCK_COST + ActionCosts::PLACE_ONE_BLOCK_COST;
        stats.assert_true(rBridge.reachedGoal && placedCount >= 4 &&
                          rBridge.waypoints.back().cumulativeTicks >= static_cast<float>(4.0 * bridgeStep) - 1e-3f,
                          "MacroPlanner bridges 4-block chasm when parkour disabled (>= 4 * (SNEAK + PLACE))");

        PlaceRefusalTable refusals;
        refusals.refuseForMs(2, 63, 0, 60000, 1000);
        MacroPlanResult rDetour = planMacroRoute(wm, noDanger, refusals, 0, 64, 0, goal, bridgeCfg, nullptr, 1500);
        bool touchedRefused = false;
        for (const auto& wp : rDetour.waypoints) {
            if (wp.toPlaceCount > 0 && wp.placePos[0] == 2 && wp.placePos[1] == 63 && wp.placePos[2] == 0) {
                touchedRefused = true;
            }
        }
        stats.assert_true(rDetour.reachedGoal && !touchedRefused,
                          "PlaceRefusalTable prices timed-out bridge cell at COST_INF within 60s window");
    }

    // 1b. Danger lookups use the node's own block, also in negative coordinates (no truncation toward zero)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -16; x <= 2; ++x)
            for (int z = -4; z <= 4; ++z)
                wm.setBlock(x, 63, z, 2);
        DangerZone row{};
        row.minX = -10; row.minY = 60; row.minZ = -4;
        row.maxX = -10; row.maxY = 70; row.maxZ = 4;
        row.isSphere = 0;
        row.factor = DANGER_FORBID;
        DangerSnapshot negDanger;
        negDanger.rebuild(&row, 1, nullptr, 0, 4, 5.0, nullptr, 0, 0, 1.0, nullptr, 0, nullptr, 0);
        MacroPlanResult before = planMacroRoute(wm, negDanger, noRefusals, 0, 64, 0, MacroGoal::exact(-9, 64, 0), defaultCfg(64.0), nullptr);
        MacroPlanResult inside = planMacroRoute(wm, negDanger, noRefusals, 0, 64, 0, MacroGoal::exact(-10, 64, 0), defaultCfg(64.0), nullptr);
        stats.assert_true(before.reachedGoal, "MacroPlanner reaches the block next to a forbidden row at negative x");
        stats.assert_true(!inside.reachedGoal, "MacroPlanner never enters a forbidden block at negative x");
    }

    // 2. Review Focus #2: holdsLavaBack — never mine a block holding lava beside or above it
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -2; x <= 8; ++x)
            for (int z = -4; z <= 4; ++z)
                wm.setBlock(x, 63, z, 2); // bedrock floor

        // Stone wall across z=-2..2 at x=2, y=64..65, with lava pool behind at x=3, z=-1..1, y=64 (and lava above at x=2, y=66, z=0)
        for (int z = -2; z <= 2; ++z) {
            wm.setBlock(2, 64, z, 1);
            wm.setBlock(2, 65, z, 1);
        }
        for (int z = -1; z <= 1; ++z) {
            wm.setBlock(3, 64, z, 3); // lava directly behind x=2 wall!
        }
        wm.setBlock(2, 66, 0, 3); // lava above center wall too

        stats.assert_true(holdsLavaBack(wm, 2, 64, 0), "holdsLavaBack detects adjacent lava at (3, 64, 0)");
        stats.assert_true(holdsLavaBack(wm, 2, 65, 0), "holdsLavaBack detects overhead lava at (2, 66, 0)");

        MacroGoal goal = MacroGoal::exact(6, 64, 0);
        MacroPlanResult res = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, goal, defaultCfg(64.0), nullptr);
        bool minedLavaDam = false;
        for (const auto& wp : res.waypoints) {
            for (uint8_t b = 0; b < wp.toBreakCount; ++b) {
                if (holdsLavaBack(wm, wp.breakPos[b][0], wp.breakPos[b][1], wp.breakPos[b][2])) {
                    minedLavaDam = true;
                }
            }
        }
        stats.assert_true(res.reachedGoal && !minedLavaDam,
                          "MacroPlanner refuses to break any wall block holding lava back and detours safely");
    }

    // 3. Powder snow rule: breakable escape when trapped, never walked onto as floor
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -2; x <= 6; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 63, z, 1);
        // Surround (0, 64..65, 0) with 2-high powder snow at x=1, z=-1..1 (and bedrock walls on other sides)
        for (int y = 64; y <= 65; ++y) {
            wm.setBlock(-1, y, 0, 2);
            wm.setBlock(0, y, -1, 2);
            wm.setBlock(0, y, 1, 2);
            wm.setBlock(1, y, 0, 4); // powder snow escape wall!
        }
        wm.setBlock(0, 66, 0, 2); // cap top so pillar cannot bypass

        MacroPlanSettings cfg = defaultCfg(64.0);
        cfg.allowPlace = false;
        MacroPlanResult escape = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(3, 64, 0), cfg, nullptr);
        int snowBreaks = 0;
        for (const auto& wp : escape.waypoints) snowBreaks += wp.toBreakCount;
        stats.assert_true(escape.reachedGoal && snowBreaks >= 2,
                          "MacroPlanner breaks out of 2-deep powder snow pocket instead of treating it as lethal wall");

        // Floor refusal: bridge of powder snow at x=1..2, y=63 with allowBreak=false, allowPlace=false, allowParkour=false
        WorldMirror snowFloor(-64, 384);
        snowFloor.setArchetypeTable(table, 6);
        snowFloor.setBlock(0, 63, 0, 1);
        snowFloor.setBlock(1, 63, 0, 4); // powder snow "floor" (no collision!)
        snowFloor.setBlock(2, 63, 0, 1);
        MacroPlanSettings walkOnly = defaultCfg(64.0);
        walkOnly.allowBreak = false;
        walkOnly.allowPlace = false;
        walkOnly.allowParkour = false;
        MacroPlanResult rSnowFloor = planMacroRoute(snowFloor, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(2, 64, 0), walkOnly, nullptr);
        stats.assert_true(!rSnowFloor.reachedGoal,
                          "MacroPlanner refuses to step onto VF_POWDER_SNOW as a walkable floor");
    }

    // 4. Review Focus #3 (G82 thin carpet pillar): clear feet carpet when standing on it, refuse when standing 0.35m below base
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        wm.setBlock(0, 63, 0, 2); // bedrock floor
        wm.setBlock(0, 64, 0, 5); // moss carpet in feet cell!
        // Bedrock chimney around (0, 64..67, 0) so ONLY vertical PILLAR can reach (0, 66, 0)
        for (int y = 64; y <= 67; ++y) {
            wm.setBlock(1, y, 0, 2);
            wm.setBlock(-1, y, 0, 2);
            wm.setBlock(0, y, 1, 2);
            wm.setBlock(0, y, -1, 2);
        }

        MacroPlanResult rValidCarpet = planMacroRoute(
            wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(0, 66, 0), defaultCfg(64.0625), nullptr);
        bool clearedCarpet = false;
        for (const auto& wp : rValidCarpet.waypoints) {
            if (wp.kind == MacroMoveKind::PILLAR) {
                for (uint8_t b = 0; b < wp.toBreakCount; ++b) {
                    if (wp.breakPos[b][0] == 0 && wp.breakPos[b][1] == 64 && wp.breakPos[b][2] == 0) {
                        clearedCarpet = true;
                    }
                }
            }
        }
        stats.assert_true(rValidCarpet.reachedGoal && clearedCarpet,
                          "G82: PILLAR from moss carpet (startFeetY = sy + 0.0625) clears carpet before placing");

        MacroPlanResult rBelowBase = planMacroRoute(
            wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(0, 66, 0), defaultCfg(64.0 - 0.35), nullptr);
        stats.assert_true(!rBelowBase.reachedGoal,
                          "G82: PILLAR refused when startFeetY = sy - 0.35 (standing inside cell below)");
    }

    // 5. PartialTracker 7-coefficient partial path on deep 60-block solid dig
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        // Wide walkable surface at y=63 (air above at y=64..66) AND solid stone underground y=0..63
        for (int x = -24; x <= 24; ++x) {
            for (int z = -24; z <= 24; ++z) {
                wm.setBlock(x, 0, z, 2);
                for (int y = 1; y <= 63; ++y) wm.setBlock(x, y, z, 1);
            }
        }
        MacroPlanSettings digCfg = defaultCfg(64.0);
        digCfg.primaryTimeoutMs = 50.0f;
        digCfg.failureTimeoutMs = 100.0f;
        digCfg.maxNodeExpansions = 2000; // deterministic cap: digs ~9 blocks down without reaching y=4
        MacroPlanResult rPartial = planMacroRoute(
            wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(0, 4, 0), digCfg, nullptr);
        stats.assert_true(!rPartial.reachedGoal && rPartial.usedPartial && !rPartial.waypoints.empty() &&
                          rPartial.waypoints.back().y <= 59,
                          "PartialTracker 7-coefficient rule picks deep dug partial (y <= 59) instead of surface disc");
    }

    // 6. Per-branch throwaway budget: the search never plans more placements than the hotbar holds
    {
        auto countPlaced = [](const MacroPlanResult& r) {
            int n = 0;
            for (const auto& wp : r.waypoints) n += wp.toPlaceCount;
            return n;
        };
        auto buildGap = [&](WorldMirror& wm, bool walkAround) {
            wm.setArchetypeTable(table, 6);
            for (int z = -2; z <= 2; ++z) {
                for (int x = -2; x <= 0; ++x) wm.setBlock(x, 63, z, 1);
                for (int x = 5; x <= 7; ++x) wm.setBlock(x, 63, z, 1);
            }
            if (!walkAround) return;
            // 1-wide U detour (~30 extra blocks): dearer than a 4-block bridge, so unlimited plans bridge
            for (int z = 3; z <= 15; ++z) {
                wm.setBlock(0, 63, z, 1);
                wm.setBlock(5, 63, z, 1);
            }
            for (int x = 1; x <= 4; ++x) wm.setBlock(x, 63, 15, 1);
        };
        const MacroGoal gapGoal = MacroGoal::exact(5, 64, 0);
        MacroPlanSettings cfg = defaultCfg(64.0);
        cfg.allowParkour = false;

        WorldMirror around(-64, 384);
        buildGap(around, true);
        MacroPlanResult rFree = planMacroRoute(around, noDanger, noRefusals, 0, 64, 0, gapGoal, cfg, nullptr);
        cfg.throwawayBudget = 2;
        MacroPlanResult rBudget = planMacroRoute(around, noDanger, noRefusals, 0, 64, 0, gapGoal, cfg, nullptr);
        stats.assert_true(rFree.reachedGoal && countPlaced(rFree) >= 4,
                          "Throwaway budget: unlimited budget bridges the 4-block gap instead of the long detour");
        stats.assert_true(rBudget.reachedGoal && countPlaced(rBudget) <= 2,
                          "Throwaway budget 2: planner walks around a 4-block gap instead of over-planning placements");

        WorldMirror noAround(-64, 384);
        buildGap(noAround, false);
        MacroPlanResult rStuck = planMacroRoute(noAround, noDanger, noRefusals, 0, 64, 0, gapGoal, cfg, nullptr);
        stats.assert_true(!rStuck.reachedGoal && countPlaced(rStuck) <= 2,
                          "Throwaway budget 2 with no detour: partial or empty route uses at most 2 placements");
        // The budget limits placing rather than disabling it: a 2-block gap fits budget 2 exactly, not budget 1
        WorldMirror gap2(-64, 384);
        gap2.setArchetypeTable(table, 6);
        for (int z = -2; z <= 2; ++z) {
            for (int x = -2; x <= 0; ++x) gap2.setBlock(x, 63, z, 1);
            for (int x = 3; x <= 5; ++x) gap2.setBlock(x, 63, z, 1);
        }
        const MacroGoal gap2Goal = MacroGoal::exact(4, 64, 0);
        MacroPlanResult rTwo = planMacroRoute(gap2, noDanger, noRefusals, 0, 64, 0, gap2Goal, cfg, nullptr);
        cfg.throwawayBudget = 1;
        MacroPlanResult rOne = planMacroRoute(gap2, noDanger, noRefusals, 0, 64, 0, gap2Goal, cfg, nullptr);
        cfg.throwawayBudget = 2;
        stats.assert_true(rTwo.reachedGoal && countPlaced(rTwo) == 2 && !rOne.reachedGoal && countPlaced(rOne) <= 1,
                          "Throwaway budget: a 2-block gap is bridged with budget 2 (2 placements), not with budget 1");

        // The same budget through the C ABI: the pod's throwawayCount reaches the search
        {
            void* bCtx = tungsten_create_context(-64, 384);
            tungsten_set_archetypes(bCtx, table, 6);
            for (int z = -2; z <= 15; ++z) {
                for (int x = -2; x <= 7; ++x) {
                    const bool pad = z <= 2 && (x <= 0 || x >= 5);
                    const bool arm = z >= 3 && (x == 0 || x == 5 || (z == 15 && x >= 1 && x <= 4));
                    if (pad || arm) tungsten_set_block(bCtx, x, 63, z, 1);
                }
            }
            auto planVia = [&](int32_t throwawayCount) {
                TungstenMacroRequestPod pod{};
                pod.goalType = 0;
                pod.goalX = 5; pod.goalY = 64; pod.goalZ = 0;
                pod.startY = 64;
                pod.startFeetY = 64.0;
                pod.primaryTimeoutMs = 200.0f;
                pod.failureTimeoutMs = 250.0f;
                pod.maxFallNoWater = 3;
                pod.worldBorderMinX = -30000000; pod.worldBorderMaxX = 30000000;
                pod.worldBorderMinZ = -30000000; pod.worldBorderMaxZ = 30000000;
                pod.allowBreak = 1; pod.allowPlace = 1; pod.allowSprint = 1;
                pod.hasThrowaway = 1;
                pod.throwawayCount = throwawayCount;
                std::vector<MacroWaypoint> wps(256);
                TungstenMacroSummaryPod sum{};
                const int32_t n = tungsten_plan_macro(bCtx, &pod, wps.data(), 256, &sum);
                int placed = 0;
                for (int32_t i = 0; i < n; ++i) placed += wps[static_cast<size_t>(i)].toPlaceCount;
                return std::pair<int32_t, int>(n, placed);
            };
            const auto [nFree, placedFree] = planVia(0);
            const auto [nTwo, placedTwo] = planVia(2);
            tungsten_destroy_context(bCtx);
            stats.assert_true(nFree > 0 && placedFree >= 4 && nTwo > 0 && placedTwo <= 2,
                              "tungsten_plan_macro: pod throwawayCount 2 walks around, a zeroed count bridges");
        }

        WorldMirror chimney(-64, 384);
        chimney.setArchetypeTable(table, 6);
        chimney.setBlock(0, 63, 0, 2);
        for (int y = 64; y <= 72; ++y) {
            chimney.setBlock(1, y, 0, 2);
            chimney.setBlock(-1, y, 0, 2);
            chimney.setBlock(0, y, 1, 2);
            chimney.setBlock(0, y, -1, 2);
        }
        MacroPlanSettings pCfg = defaultCfg(64.0);
        pCfg.throwawayBudget = 3;
        MacroPlanResult rPillar = planMacroRoute(
            chimney, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(0, 69, 0), pCfg, nullptr);
        int pillars = 0;
        for (const auto& wp : rPillar.waypoints) pillars += wp.kind == MacroMoveKind::PILLAR ? 1 : 0;
        stats.assert_true(!rPillar.reachedGoal && pillars <= 3 && countPlaced(rPillar) <= 3,
                          "Throwaway budget 3: a 5-high pillar is never planned past 3 placements");
        pCfg.throwawayBudget = 5;
        MacroPlanResult rPillar5 = planMacroRoute(
            chimney, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(0, 69, 0), pCfg, nullptr);
        stats.assert_true(rPillar5.reachedGoal && countPlaced(rPillar5) == 5,
                          "Throwaway budget 5: the 5-high pillar fits exactly");

        stats.assert_true(macroThrowawayBudget(1, 0) == INT32_MAX && macroThrowawayBudget(1, -3) == INT32_MAX &&
                          macroThrowawayBudget(1, 7) == 7 && macroThrowawayBudget(0, 7) == 0 &&
                          macroThrowawayBudget(0, 0) == 0,
                          "Macro pod throwawayCount: 0 (zeroed pod) means unlimited, hasThrowaway=0 means none");
        stats.assert_true(sizeof(TungstenMacroRequestPod) == 88 &&
                          offsetof(TungstenMacroRequestPod, throwawayCount) == 80 &&
                          offsetof(TungstenMacroRequestPod, canSwimLava) == 79,
                          "TungstenMacroRequestPod appends throwawayCount at offset 80 (88 bytes, old offsets kept)");
    }
}

// Group 18b: MacroPlanner ground-move parity with Baritone (diagonal hazards/terrain, bridge price, parkour limits)
static void testGroup18b_MacroPlannerBaritoneParity(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 18b] MacroPlanner Diagonal / Bridge / Parkour Baritone Parity ===\n";

    // 0 = AIR, 1 = STONE, 2 = LAVA, 3 = COBWEB, 4 = WATER, 5 = SOUL_SAND
    VoxelPhysicsProps table[6]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].flags = VF_REPLACEABLE;
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;
    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[1].breakTicks = 15.0f;
    table[2] = table[0];
    table[2].flags = VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE;
    table[2].fluidLevel = 8;
    table[3] = table[0];
    table[3].flags = VF_COBWEB;
    table[3].breakTicks = 20.0f;
    table[4] = table[0];
    table[4].flags = VF_WATER | VF_REPLACEABLE;
    table[4].fluidLevel = 8;
    table[5] = table[1];
    table[5].flags = VF_CAN_PLACE_AGAINST | VF_SOUL_SAND;

    DangerSnapshot noDanger;
    PlaceRefusalTable noRefusals;
    auto cfgOf = [](bool allowPlace, bool allowBreak) {
        MacroPlanSettings c{};
        c.allowPlace = allowPlace;
        c.allowBreak = allowBreak;
        c.primaryTimeoutMs = 200.0f;
        c.failureTimeoutMs = 250.0f;
        return c;
    };
    auto visits = [](const MacroPlanResult& r, int x, int y, int z) {
        for (const auto& wp : r.waypoints) {
            if (wp.x == x && wp.y == y && wp.z == z) return true;
        }
        return false;
    };
    // Cost of the first PARKOUR edge in the plan, or -1 when the plan has none.
    auto parkourEdgeCost = [](const MacroPlanResult& r) {
        for (size_t i = 1; i < r.waypoints.size(); ++i) {
            if (r.waypoints[i].kind == MacroMoveKind::PARKOUR) {
                return static_cast<double>(r.waypoints[i].cumulativeTicks - r.waypoints[i - 1].cumulativeTicks);
            }
        }
        return -1.0;
    };

    // 1. DIAGONAL must refuse a destination whose feet cell is lava or cobweb (finding 7)
    for (uint16_t hazard : {static_cast<uint16_t>(2), static_cast<uint16_t>(3)}) {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -2; x <= 3; ++x)
            for (int z = -2; z <= 3; ++z) wm.setBlock(x, 63, z, 1);
        wm.setBlock(1, 64, 1, hazard);
        const char* name = hazard == 2 ? "lava" : "cobweb";
        MacroPlanResult into = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(1, 64, 1),
                                              cfgOf(false, false), nullptr);
        stats.assert_true(!into.reachedGoal,
                          std::string("DIAGONAL refuses to step into a ") + name + " feet cell");
        MacroPlanResult past = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(2, 64, 2),
                                              cfgOf(false, false), nullptr);
        stats.assert_true(past.reachedGoal && !visits(past, 1, 64, 1),
                          std::string("Route around a ") + name + " cell never passes through it");
    }

    // 2. Bridge price includes the block placement; a 60-tick walk-around beats a 3-block bridge (findings 8, 20)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -1; x <= 7; ++x)
            for (int z = -8; z <= 8; ++z)
                if (!(x >= 2 && x <= 4 && z >= -6 && z <= 6)) wm.setBlock(x, 63, z, 1);
        MacroPlanSettings c = cfgOf(true, true);
        c.allowParkour = false;
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(6, 64, 0), c, nullptr);
        int placed = 0;
        for (const auto& wp : r.waypoints) placed += wp.toPlaceCount;
        stats.assert_true(r.reachedGoal && placed == 0,
                          "Walk-around detour (~60 ticks) beats a 3-block sneak bridge priced SNEAK + PLACE per block");
    }

    // 3. Parkour limits and costs (finding 9). 1-wide lane at z=0: takeoff floor x=-3..0, landing from x=landX.
    auto laneWorld = [&](WorldMirror& wm, int landX, int landFloorY, uint16_t takeoffFloor) {
        wm.setArchetypeTable(table, 6);
        for (int x = -3; x <= 0; ++x) wm.setBlock(x, 63, 0, takeoffFloor);
        for (int x = landX; x <= landX + 2; ++x) wm.setBlock(x, landFloorY, 0, 1);
    };
    const MacroPlanSettings noPlace = cfgOf(false, true);
    {
        WorldMirror wm(-64, 384);
        laneWorld(wm, 4, 63, 1); // 3 air blocks x=1..3
        MacroPlanResult runUp = planMacroRoute(wm, noDanger, noRefusals, -1, 64, 0, MacroGoal::exact(4, 64, 0), noPlace, nullptr);
        const double flatCost = parkourEdgeCost(runUp);
        stats.assert_true(runUp.reachedGoal &&
                          flatCost >= 4.0 * ActionCosts::SPRINT_ONE_BLOCK_COST + ActionCosts::JUMP_PENALTY - 1e-3,
                          "3-gap flat parkour with run-up costs 4 * SPRINT + JUMP_PENALTY (Baritone costFromJumpDistance)");
        MacroPlanResult standing = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(4, 64, 0), noPlace, nullptr);
        // A deliberate limit, not physics: the plan's start has no known speed, and the executor does not back up
        // for a run-up, so the longest jump is never planned from it even with a runway behind
        stats.assert_true(!standing.reachedGoal,
                          "3-gap flat parkour is not planned from the start node (deliberate limit: unknown run-up)");
    }
    {
        WorldMirror wm(-64, 384);
        laneWorld(wm, 3, 63, 1); // 2 air blocks x=1..2
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(3, 64, 0), noPlace, nullptr);
        const double cost = parkourEdgeCost(r);
        stats.assert_true(r.reachedGoal &&
                          cost >= 3.0 * ActionCosts::WALK_ONE_BLOCK_COST + ActionCosts::JUMP_PENALTY - 1e-3,
                          "2-gap flat parkour from standing costs 3 * WALK + JUMP_PENALTY");
    }
    {
        WorldMirror wm(-64, 384);
        laneWorld(wm, 3, 63, 5); // 2-gap but taking off from soul sand
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -1, 64, 0, MacroGoal::exact(3, 64, 0), noPlace, nullptr);
        stats.assert_true(!r.reachedGoal, "Parkour from soul sand is limited to a 1-block gap (Baritone maxJump = 2)");
    }
    {
        WorldMirror wm(-64, 384);
        laneWorld(wm, 3, 64, 1); // +1Y landing block at x=3, y=64: 2 air blocks x=1..2
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -1, 64, 0, MacroGoal::exact(3, 65, 0), noPlace, nullptr);
        const double cost = parkourEdgeCost(r);
        stats.assert_true(r.reachedGoal &&
                          cost >= 3.0 * ActionCosts::SPRINT_ONE_BLOCK_COST + ActionCosts::JUMP_PENALTY - 1e-3,
                          "2-gap +1Y parkour with run-up costs 3 * SPRINT + JUMP_PENALTY");
    }
    {
        WorldMirror wm(-64, 384);
        laneWorld(wm, 4, 64, 1); // +1Y landing block at x=4: 3 air blocks
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -1, 64, 0, MacroGoal::exact(4, 65, 0), noPlace, nullptr);
        stats.assert_true(!r.reachedGoal, "3-gap +1Y parkour refused (Baritone ascend limit i <= 3)");
    }

    // 3b. The run-up rule depends on position only: a takeoff first reached by a DIAGONAL still offers the longest
    // jumps when the cell behind it (against the jump) is walkable ground; one with no ground behind it does not
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -3; x <= 0; ++x)
            for (int z = -1; z <= 1; ++z) wm.setBlock(x, 63, z, 1);
        for (int x = 4; x <= 6; ++x) wm.setBlock(x, 63, 0, 1); // 3 air blocks x=1..3, 1-wide landing lane
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -3, 64, -1, MacroGoal::exact(4, 64, 0), noPlace, nullptr);
        stats.assert_true(r.reachedGoal, "3-gap flat parkour found over a pad first crossed diagonally");
    }
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -1; x <= 0; ++x)
            for (int z = -1; z <= 0; ++z) wm.setBlock(x, 63, z, 1);
        for (int x = 4; x <= 6; ++x) wm.setBlock(x, 63, 0, 1);
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -1, 64, -1, MacroGoal::exact(4, 64, 0), noPlace, nullptr);
        stats.assert_true(r.reachedGoal, "3-gap flat parkour found from a 2x2 pad whose takeoff is reached diagonally");
    }
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -3; x <= 0; ++x)
            for (int z = -1; z <= 1; ++z) wm.setBlock(x, 63, z, 1);
        for (int x = 3; x <= 5; ++x) wm.setBlock(x, 64, 0, 1); // +1Y landing, 2 air blocks x=1..2
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, -3, 64, -1, MacroGoal::exact(3, 65, 0), noPlace, nullptr);
        stats.assert_true(r.reachedGoal, "2-gap +1Y parkour found over a pad first crossed diagonally");
    }
    {
        // The takeoff (0,63,0) is reached only along z, with no ground behind it against the jump (x=-1): no run-up
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int z = -3; z <= 0; ++z) wm.setBlock(0, 63, z, 1);
        for (int x = 4; x <= 6; ++x) wm.setBlock(x, 63, 0, 1);
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, 0, 64, -3, MacroGoal::exact(4, 64, 0), noPlace, nullptr);
        stats.assert_true(!r.reachedGoal, "3-gap flat parkour refused from a takeoff with no ground behind it");
    }

    // 4. DIAGONAL terrain cost: shallow water and soul sand (finding 10, Baritone MovementDiagonal)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -2; x <= 3; ++x)
            for (int z = -2; z <= 3; ++z) {
                wm.setBlock(x, 63, z, 1);
                wm.setBlock(x, 64, z, 4);
            }
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(1, 64, 1),
                                           cfgOf(false, false), nullptr);
        stats.assert_true(r.reachedGoal &&
                          r.waypoints.back().cumulativeTicks >=
                              static_cast<float>(ActionCosts::WALK_ONE_IN_WATER_COST * 1.4142135623730951) - 1e-3f,
                          "DIAGONAL through shallow water costs WALK_ONE_IN_WATER_COST * SQRT2");
    }
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        for (int x = -2; x <= 3; ++x)
            for (int z = -2; z <= 3; ++z) wm.setBlock(x, 63, z, 5);
        MacroPlanResult r = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(1, 64, 1),
                                           cfgOf(false, false), nullptr);
        const double expect = ActionCosts::WALK_ONE_OVER_SOUL_SAND_COST * ActionCosts::SPRINT_MULTIPLIER * 1.4142135623730951;
        stats.assert_true(r.reachedGoal && r.waypoints.size() == 2 &&
                          std::fabs(r.waypoints.back().cumulativeTicks - static_cast<float>(expect)) < 1e-3f,
                          "DIAGONAL over soul sand costs SOUL_SAND * SPRINT_MULTIPLIER * SQRT2 (Baritone MovementDiagonal)");
    }
}

static void testComputeRouterParityAndTrajectoryPlanner(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 19] Metal 4 GPU vs C++20 SIMD Parity & TrajectoryPlanner ===\n";

    // Palette: 0=AIR, 1=STONE, 2=BLUE_ICE, 3=WATER, 4=LAVA
    VoxelPhysicsProps table[6]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].flags = VF_REPLACEABLE;
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;

    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[1].breakTicks = 15.0f;

    table[2] = table[1];
    table[2].slipperiness = 0.989f;

    table[3] = table[0];
    table[3].flags = VF_WATER | VF_REPLACEABLE;
    table[3].fluidLevel = 8;

    table[4] = table[0];
    table[4].flags = VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE;
    table[4].fluidLevel = 8;

    WorldMirror wm(-64, 384);
    wm.setArchetypeTable(table, 5);
    for (int x = -32; x <= 32; ++x) {
        for (int z = -32; z <= 32; ++z) {
            wm.setBlock(x, 63, z, (z > 10) ? 2 : 1);
        }
    }
    // Place a lava pit at (2..4, 63..64, -3..-1) so rollouts steering left hit lethal hazard within 20 ticks!
    for (int x = 2; x <= 4; ++x) {
        for (int z = -3; z <= -1; ++z) {
            wm.setBlock(x, 63, z, 4);
            wm.setBlock(x, 64, z, 4);
        }
    }
    DangerSnapshot danger;

    TungstenComputeRouter router(4);
#ifdef __APPLE__
    stats.assert_true(router.telemetry().metalAvailable == 1,
                      "Apple Metal 4 compute backend initializes on macOS Unified Memory");
#endif

    constexpr uint32_t K = 2048;
    constexpr uint32_t H = 20;
    std::vector<ControlInput> controls(static_cast<size_t>(K) * H);
    for (uint32_t k = 0; k < K; ++k) {
        for (uint32_t t = 0; t < H; ++t) {
            ControlInput u{};
            u.forward = (k % 7 == 0) ? 0 : 1;
            u.strafe = static_cast<int8_t>(static_cast<int>(k % 3) - 1);
            u.flags = CI_SPRINT;
            if ((k + t) % 9 == 0) u.flags |= CI_JUMP;
            if (k % 5 == 0) u.flags |= CI_PADDLE_L;
            if (k % 6 == 0) u.flags |= CI_PADDLE_R;
            if (t == 2 && (k % 4 == 0)) u.flags |= CI_BOOST;
            u.yawDelta = (static_cast<float>(static_cast<int>(k % 17) - 8)) * 1.25f;
            u.pitchDelta = (static_cast<float>(static_cast<int>(k % 9) - 4)) * 0.5f;
            controls[static_cast<size_t>(k) * H + t] = u;
        }
    }

    TrajectoryRef ref{};
    ref.originX = 0; ref.originY = 64; ref.originZ = 0;
    ref.goalX = 16.0f; ref.goalY = 64.0f; ref.goalZ = 0.0f;
    ref.minSafeY = 10.0f;

    // 2a. Player GPU vs SIMD 2,048 x 20 parity
    {
        PlayerSimState initP{};
        initP.x = 0.5f; initP.y = 64.0f; initP.z = 0.5f;
        initP.vy = -0.0784f;
        initP.yaw = -90.0f;
        initP.flags = PSF_ON_GROUND | PSF_SPRINTING;
        initP.speedAmp = -1; initP.jumpBoostAmp = -1;

        std::vector<PlayerSimState> initStates(K, initP);
        std::vector<PlayerSimState> termGpu(K), termSimd(K);
        std::vector<float> costGpu(K, 0.0f), costSimd(K, 0.0f);

        BatchRolloutRequest reqGpu{};
        reqGpu.mode = RolloutMode::PLAYER;
        reqGpu.numRollouts = K;
        reqGpu.horizonTicks = H;
        reqGpu.singleInitialState = false;
        reqGpu.allowGpuDispatch = true;
        reqGpu.initialStates = initStates.data();
        reqGpu.controlSequences = controls.data();
        reqGpu.outCosts = costGpu.data();
        reqGpu.outTerminalStates = termGpu.data();

        BatchRolloutRequest reqSimd = reqGpu;
        reqSimd.allowGpuDispatch = false;
        reqSimd.outCosts = costSimd.data();
        reqSimd.outTerminalStates = termSimd.data();

        bool okGpu = router.evaluateBatch(wm, danger, ref, reqGpu);
        bool okSimd = router.evaluateBatch(wm, danger, ref, reqSimd);

        float maxPosDiff = 0.0f;
        float maxCostDiff = 0.0f;
        int lethalMismatch = 0;
        int lethalSeen = 0;
        for (uint32_t k = 0; k < K; ++k) {
            float d = std::sqrt(
                (termGpu[k].x - termSimd[k].x) * (termGpu[k].x - termSimd[k].x) +
                (termGpu[k].y - termSimd[k].y) * (termGpu[k].y - termSimd[k].y) +
                (termGpu[k].z - termSimd[k].z) * (termGpu[k].z - termSimd[k].z));
            if (d > maxPosDiff) maxPosDiff = d;
            bool lGpu = costGpu[k] >= 1e8f;
            bool lSimd = costSimd[k] >= 1e8f;
            if (lGpu) ++lethalSeen;
            if (lGpu != lSimd) ++lethalMismatch;
            if (!lGpu && !lSimd) {
                float cd = std::fabs(costGpu[k] - costSimd[k]);
                if (cd > maxCostDiff) maxCostDiff = cd;
            }
        }
        if (!(okGpu && okSimd && maxPosDiff < 1e-3f && maxCostDiff < 5e-2f && lethalMismatch == 0 && lethalSeen > 0)) {
            std::cerr << "     [DIAG] okGpu=" << okGpu << " okSimd=" << okSimd
                      << " maxPosDiff=" << maxPosDiff << " maxCostDiff=" << maxCostDiff
                      << " lethalMismatch=" << lethalMismatch
                      << " lethalSeen=" << lethalSeen << "\n";
        }
        stats.assert_true(okGpu && okSimd && maxPosDiff < 1e-3f && maxCostDiff < 5e-2f && lethalMismatch == 0 && lethalSeen > 0,
                          "Player 2,048x20 Metal 4 GPU vs C++20 SIMD terminal & scalar cost parity");
    }

    // 2b. Boat GPU vs SIMD 2,048 x 20 parity
    {
        BoatSimState initB{};
        initB.x = 0.5f; initB.y = 64.0f; initB.z = 16.5f;
        initB.vx = 0.15f; initB.vz = 0.25f;
        initB.yaw = -90.0f;
        initB.surface = static_cast<uint8_t>(BoatSimSurface::BLUE_ICE);

        std::vector<BoatSimState> termGpu(K), termSimd(K);
        std::vector<float> costGpu(K, 0.0f), costSimd(K, 0.0f);

        BatchRolloutRequest reqGpu{};
        reqGpu.mode = RolloutMode::BOAT;
        reqGpu.numRollouts = K;
        reqGpu.horizonTicks = H;
        reqGpu.singleInitialState = true;
        reqGpu.allowGpuDispatch = true;
        reqGpu.initialStates = &initB;
        reqGpu.controlSequences = controls.data();
        reqGpu.outCosts = costGpu.data();
        reqGpu.outTerminalStates = termGpu.data();

        BatchRolloutRequest reqSimd = reqGpu;
        reqSimd.allowGpuDispatch = false;
        reqSimd.outCosts = costSimd.data();
        reqSimd.outTerminalStates = termSimd.data();

        router.evaluateBatch(wm, danger, ref, reqGpu);
        router.evaluateBatch(wm, danger, ref, reqSimd);

        float maxPosDiff = 0.0f;
        float maxCostDiff = 0.0f;
        for (uint32_t k = 0; k < K; ++k) {
            float d = std::sqrt(
                (termGpu[k].x - termSimd[k].x) * (termGpu[k].x - termSimd[k].x) +
                (termGpu[k].y - termSimd[k].y) * (termGpu[k].y - termSimd[k].y) +
                (termGpu[k].z - termSimd[k].z) * (termGpu[k].z - termSimd[k].z));
            if (d > maxPosDiff) maxPosDiff = d;
            if (costGpu[k] < 1e8f && costSimd[k] < 1e8f) {
                float cd = std::fabs(costGpu[k] - costSimd[k]);
                if (cd > maxCostDiff) maxCostDiff = cd;
            }
        }
        stats.assert_true(maxPosDiff < 1e-3f && maxCostDiff < 5e-2f,
                          "Boat 2,048x20 Metal 4 GPU vs C++20 SIMD terminal & scalar cost parity");
    }

    // 2c. Elytra GPU vs SIMD 2,048 x 20 parity
    {
        ElytraSimState initE{};
        initE.x = 0.5f; initE.y = 110.0f; initE.z = 0.5f;
        initE.vx = 0.8f; initE.vy = -0.05f; initE.vz = 0.1f;
        initE.yaw = -90.0f; initE.pitch = 5.0f;

        TrajectoryRef eRef = ref;
        eRef.originY = 110;
        eRef.goalX = 25.0f; eRef.goalY = 108.0f; eRef.goalZ = 0.0f;

        std::vector<ElytraSimState> termGpu(K), termSimd(K);
        std::vector<float> costGpu(K, 0.0f), costSimd(K, 0.0f);

        BatchRolloutRequest reqGpu{};
        reqGpu.mode = RolloutMode::ELYTRA;
        reqGpu.numRollouts = K;
        reqGpu.horizonTicks = H;
        reqGpu.singleInitialState = true;
        reqGpu.allowGpuDispatch = true;
        reqGpu.initialStates = &initE;
        reqGpu.controlSequences = controls.data();
        reqGpu.outCosts = costGpu.data();
        reqGpu.outTerminalStates = termGpu.data();

        BatchRolloutRequest reqSimd = reqGpu;
        reqSimd.allowGpuDispatch = false;
        reqSimd.outCosts = costSimd.data();
        reqSimd.outTerminalStates = termSimd.data();

        router.evaluateBatch(wm, danger, eRef, reqGpu);
        router.evaluateBatch(wm, danger, eRef, reqSimd);

        float maxPosDiff = 0.0f;
        float maxCostDiff = 0.0f;
        for (uint32_t k = 0; k < K; ++k) {
            float d = std::sqrt(
                (termGpu[k].x - termSimd[k].x) * (termGpu[k].x - termSimd[k].x) +
                (termGpu[k].y - termSimd[k].y) * (termGpu[k].y - termSimd[k].y) +
                (termGpu[k].z - termSimd[k].z) * (termGpu[k].z - termSimd[k].z));
            if (d > maxPosDiff) maxPosDiff = d;
            if (costGpu[k] < 1e8f && costSimd[k] < 1e8f) {
                float cd = std::fabs(costGpu[k] - costSimd[k]);
                if (cd > maxCostDiff) maxCostDiff = cd;
            }
        }
        stats.assert_true(maxPosDiff < 1e-3f && maxCostDiff < 5e-2f,
                          "Elytra 2,048x20 Metal 4 GPU vs C++20 SIMD terminal & scalar cost parity");
    }

    // 3. Small batch (16 x 10 = 160 < 2,048 ticks) routes to C++20 SIMD automatically
    {
        uint64_t metalBefore = router.telemetry().metalDispatches;
        uint64_t simdBefore = router.telemetry().simdDispatches;
        PlayerSimState initP{};
        initP.x = 0.5f; initP.y = 64.0f; initP.z = 0.5f;
        initP.flags = PSF_ON_GROUND; initP.speedAmp = -1; initP.jumpBoostAmp = -1;
        std::vector<PlayerSimState> term(16);
        std::vector<float> costs(16);

        BatchRolloutRequest smallReq{};
        smallReq.mode = RolloutMode::PLAYER;
        smallReq.numRollouts = 16;
        smallReq.horizonTicks = 10;
        smallReq.singleInitialState = true;
        smallReq.allowGpuDispatch = true;
        smallReq.initialStates = &initP;
        smallReq.controlSequences = controls.data();
        smallReq.outCosts = costs.data();
        smallReq.outTerminalStates = term.data();
        router.evaluateBatch(wm, danger, ref, smallReq);

        stats.assert_true(router.telemetry().metalDispatches == metalBefore &&
                          router.telemetry().simdDispatches == simdBefore + 1,
                          "Sub-2048-tick micro-batch auto-routes to C++20 SIMD without GPU launch overhead");
    }

    // 3b. WorldMirror epoch invalidates zeroCopySlabCache across clear() + re-upload on Metal GPU
    {
        WorldMirror reloadWm(-64, 384);
        reloadWm.setArchetypeTable(table, 5);
        for (int z = -2; z <= 2; ++z) {
            for (int x = -2; x <= 6; ++x) reloadWm.setBlock(x, 63, z, 1);
        }
        const uint64_t epochBefore = reloadWm.mirrorEpoch();
        PlayerSimState initP{};
        initP.x = 0.5f; initP.y = 64.0f; initP.z = 0.5f;
        initP.flags = PSF_ON_GROUND; initP.speedAmp = -1; initP.jumpBoostAmp = -1;
        std::vector<PlayerSimState> termGpu(256), termSimd(256);
        std::vector<float> costGpu(256, 0.0f), costSimd(256, 0.0f);

        BatchRolloutRequest reqGpu{};
        reqGpu.mode = RolloutMode::PLAYER;
        reqGpu.numRollouts = 256;
        reqGpu.horizonTicks = 12; // 3,072 >= 2,048 -> Metal GPU
        reqGpu.singleInitialState = true;
        reqGpu.allowGpuDispatch = true;
        reqGpu.initialStates = &initP;
        reqGpu.controlSequences = controls.data();
        reqGpu.outCosts = costGpu.data();
        reqGpu.outTerminalStates = termGpu.data();
        router.evaluateBatch(reloadWm, danger, ref, reqGpu);

        // Clear all slabs, rebuild with lethal lava at x=1..4, and verify Metal sees the new slab data!
        reloadWm.clear();
        const uint64_t epochAfter = reloadWm.mirrorEpoch();
        for (int z = -2; z <= 2; ++z) {
            reloadWm.setBlock(0, 63, z, 1);
            for (int x = 1; x <= 6; ++x) reloadWm.setBlock(x, 63, z, 4); // LAVA!
        }
        BatchRolloutRequest reqSimd = reqGpu;
        reqSimd.allowGpuDispatch = false;
        reqSimd.outCosts = costSimd.data();
        reqSimd.outTerminalStates = termSimd.data();

        router.evaluateBatch(reloadWm, danger, ref, reqGpu);
        router.evaluateBatch(reloadWm, danger, ref, reqSimd);

        int mismatchAfterClear = 0;
        int lavaHitsAfterClear = 0;
        for (uint32_t k = 0; k < 256; ++k) {
            bool lGpu = costGpu[k] >= 1e8f;
            bool lSimd = costSimd[k] >= 1e8f;
            if (lGpu) ++lavaHitsAfterClear;
            if (lGpu != lSimd) ++mismatchAfterClear;
        }
        stats.assert_true(epochAfter > epochBefore && mismatchAfterClear == 0 && lavaHitsAfterClear > 0,
                          "WorldMirror::clear advances mirrorEpoch and evicts cached Metal slab handles");
    }

    // 4. TrajectoryPlanner solves multi-jump parkour + water-entry course within < 0.5f blocks
    {
        WorldMirror course(-64, 384);
        course.setArchetypeTable(table, 5);
        // Platform 1: x=0..4, z=-1..1 at y=63; 3-block air gap x=5..7; Platform 2: x=8..11 at y=63;
        // 2-block air gap x=12..13; Water pool: x=14..18 at y=62 (stone floor) + y=63 (water)
        for (int z = -1; z <= 1; ++z) {
            for (int x = 0; x <= 4; ++x) course.setBlock(x, 63, z, 1);
            for (int x = 8; x <= 11; ++x) course.setBlock(x, 63, z, 1);
            for (int x = 14; x <= 18; ++x) {
                course.setBlock(x, 62, z, 1);
                course.setBlock(x, 63, z, 3); // water pool!
                course.setBlock(x, 63, 2, 1);
                course.setBlock(x, 63, -2, 1);
            }
        }
        course.setBlock(18, 63, 0, 1);
        course.setBlock(18, 63, 1, 1);
        course.setBlock(18, 63, -1, 1);

        MacroWaypoint guide[4]{};
        guide[0].x = 4;  guide[0].y = 64; guide[0].z = 0; guide[0].kind = MacroMoveKind::TRAVERSE;
        guide[1].x = 8;  guide[1].y = 64; guide[1].z = 0; guide[1].kind = MacroMoveKind::PARKOUR; guide[1].needsPhysics = 1;
        guide[2].x = 11; guide[2].y = 64; guide[2].z = 0; guide[2].kind = MacroMoveKind::TRAVERSE;
        guide[3].x = 15; guide[3].y = 63; guide[3].z = 0; guide[3].kind = MacroMoveKind::SWIM_DIVE; guide[3].needsPhysics = 1;

        PlayerSimState start{};
        start.x = 0.5f; start.y = 64.0f; start.z = 0.5f;
        start.vy = -0.0784f;
        start.yaw = -90.0f;
        start.flags = PSF_ON_GROUND | PSF_SPRINTING;
        start.speedAmp = -1; start.jumpBoostAmp = -1;

        TrajectoryPlanResult plan = planPhysicsTrajectory(
            router, course, danger, start, guide, 4, 15.5f, 63.5f, 0.5f, 150.0f, true);

        // Replay emitted ControlInput sequence deterministically through stepPlayerTick!
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = course.buildWindowPod(8, 64, 0, 3, handles, slabs);
        PlayerSimState replay = start;
        for (const auto& u : plan.controls) {
            stepPlayerTick(replay, u, pod);
        }
        float distXZ = std::hypot(replay.x - 15.5f, replay.z - 0.5f);
        stats.assert_true(plan.solved && !plan.controls.empty() && distXZ < 0.5f &&
                          (replay.flags & PSF_HIT_LETHAL_HAZARD) == 0u,
                          "TrajectoryPlanner solves multi-jump parkour + water entry within < 0.5f blocks");
    }
}

static void testTungstenMppiAndBridge(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 20] Tungsten 20Hz Unified MPPI Controller & extern C ABI ===\n";

    // Palette: 0=AIR, 1=STONE, 2=BLUE_ICE, 3=WATER, 4=LAVA
    VoxelPhysicsProps table[6]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].flags = VF_REPLACEABLE;
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;

    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[1].breakTicks = 15.0f;

    table[2] = table[1];
    table[2].slipperiness = 0.989f;

    table[3] = table[0];
    table[3].flags = VF_WATER | VF_REPLACEABLE;
    table[3].fluidLevel = 8;

    table[4] = table[0];
    table[4].flags = VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE;
    table[4].fluidLevel = 8;

    table[5] = table[1];
    table[5].flags |= VF_SLIME;
    table[5].slipperiness = 0.8f;

    TungstenComputeRouter router(4);

    // 1. Review Focus #1: Bimodal obstacle split (1x2 lava column directly ahead on centerline)
    // Symmetric left/right rollouts MUST NOT average into strafe=0/yaw=0 straight into the lava!
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 5);
        for (int x = -6; x <= 6; ++x) {
            for (int z = -2; z <= 16; ++z) {
                wm.setBlock(x, 63, z, 1);
            }
        }
        // 1x2 lava column directly on centerline x=0, z=4..5
        wm.setBlock(0, 64, 4, 4);
        wm.setBlock(0, 65, 4, 4);
        wm.setBlock(0, 64, 5, 4);
        wm.setBlock(0, 65, 5, 4);

        DangerSnapshot noDanger;
        TungstenMppiController mppi;

        MppiConfig cfg{};
        cfg.mode = RolloutMode::PLAYER;
        cfg.numSamples = 512;
        cfg.horizonTicks = 22;
        cfg.lambda = 6.0f;
        cfg.yawNoiseDeg = 14.0f;
        cfg.pitchNoiseDeg = 0.0f;
        cfg.gcdStepDeg = 0.15f;
        cfg.minSafeY = 50.0f;
        cfg.allowGpu = true;
        cfg.lockYaw = false;
        cfg.allowJump = false;
        cfg.allowSprint = true;

        const float corridor[6] = {
            0.5f, 64.0f, 0.5f,
            0.5f, 64.0f, 12.5f
        };

        PlayerSimState p{};
        p.x = 0.5f; p.y = 64.0f; p.z = 0.5f;
        p.vy = -0.0784f;
        p.yaw = 0.0f; // facing +Z directly toward lava column!
        p.flags = PSF_ON_GROUND | PSF_SPRINTING;
        p.speedAmp = -1; p.jumpBoostAmp = -1;

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 6, 2, handles, slabs);

        bool touchedLava = false;
        for (int tick = 0; tick < 55; ++tick) {
            MppiStepOutput out{};
            mppi.step(router, wm, noDanger, &p, corridor, 2, cfg, out, nullptr, 0);
            stepPlayerTick(p, out.optimalAction, pod);
            if ((p.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA)) != 0u) {
                touchedLava = true;
                break;
            }
            if (std::hypot(p.x - 0.5f, p.z - 12.5f) < 0.8f) break;
        }
        float finalDist = std::hypot(p.x - 0.5f, p.z - 12.5f);
        stats.assert_true(!touchedLava && finalDist < 1.2f,
                          "Review Focus #1: Bimodal lava-pillar obstacle split detours safely without averaging into lava");
    }

    // 2. Incoming arrow dodge next to lava ledge with lockYaw = true (combat camera-lock strafe mode)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 5);
        for (int x = -5; x <= 6; ++x) {
            for (int z = -6; z <= 8; ++z) {
                // Lava sea on x < 0, solid stone floor on x >= 0!
                wm.setBlock(x, 63, z, (x < 0) ? 4 : 1);
                if (x < 0) wm.setBlock(x, 64, z, 4);
            }
        }

        DangerSnapshot arrowDanger;
        // Fast bow arrow along +Z (vz=1.8 blocks/tick): cannot be outrun along +Z, must sidestep +X!
        DangerProjectile arrow{0.5f, 65.0f, -7.2f, 0.0f, 0.12f, 1.8f, 0.05f, 0.0f};
        arrowDanger.rebuild(nullptr, 0, nullptr, 0, 12, 6.0, nullptr, 0, 8, 5.0, nullptr, 0, &arrow, 1);

        TungstenMppiController mppi;
        MppiConfig cfg{};
        cfg.mode = RolloutMode::PLAYER;
        cfg.numSamples = 256;
        cfg.horizonTicks = 16;
        cfg.lambda = 5.0f;
        cfg.yawNoiseDeg = 15.0f;
        cfg.pitchNoiseDeg = 4.0f;
        cfg.gcdStepDeg = 0.15f;
        cfg.minSafeY = 60.0f;
        cfg.allowGpu = true;
        cfg.lockYaw = true; // Combat/Aiming lock: MUST NOT rotate camera!
        cfg.allowJump = true;
        cfg.allowSprint = true;

        const float holdCorridor[6] = {
            0.5f, 64.0f, 0.5f,
            0.5f, 64.0f, 0.5f
        };

        PlayerSimState p{};
        p.x = 0.5f; p.y = 64.0f; p.z = 0.5f;
        p.vy = -0.0784f;
        p.yaw = 0.0f; // facing +Z (+X is left strafe u.strafe = -1, -X toward lava is right strafe u.strafe = +1)
        p.flags = PSF_ON_GROUND;
        p.speedAmp = -1; p.jumpBoostAmp = -1;

        MppiStepOutput firstStep{};
        mppi.step(router, wm, arrowDanger, &p, holdCorridor, 2, cfg, firstStep, nullptr, 0);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(0, 64, 0, 2, handles, slabs);

        bool zeroYawEveryTick = (firstStep.optimalAction.yawDelta == 0.0f && firstStep.optimalAction.pitchDelta == 0.0f);
        bool hitArrowOrLava = false;
        for (int t = 1; t <= 10; ++t) {
            DangerProjectile curArrow = arrow;
            // Advance arrow t-1 ticks for live closed-loop step
            for (int a = 0; a < t - 1; ++a) {
                curArrow.x += curArrow.vx; curArrow.y += curArrow.vy; curArrow.z += curArrow.vz;
                curArrow.vx *= 0.99f; curArrow.vy = curArrow.vy * 0.99f - curArrow.gravity; curArrow.vz *= 0.99f;
            }
            DangerSnapshot tickDanger;
            tickDanger.rebuild(nullptr, 0, nullptr, 0, 12, 6.0, nullptr, 0, 8, 5.0, nullptr, 0, &curArrow, 1);

            MppiStepOutput stepOut{};
            mppi.step(router, wm, tickDanger, &p, holdCorridor, 2, cfg, stepOut, nullptr, 0);
            if (stepOut.optimalAction.yawDelta != 0.0f || stepOut.optimalAction.pitchDelta != 0.0f) {
                zeroYawEveryTick = false;
            }
            stepPlayerTick(p, stepOut.optimalAction, pod);
            if ((p.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA)) != 0u) hitArrowOrLava = true;
            if (arrowDanger.arrowThreatCost(p.x, p.y, p.z, t, 0.6f, 1.8f) >= 400.0f) hitArrowOrLava = true;
        }
        stats.assert_true(zeroYawEveryTick && !hitArrowOrLava && p.x > 1.15f,
                          "lockYaw=true arrow dodge sidesteps onto +X stone without rotating camera or touching -X lava");
    }

    // 3. Unthrottled K=256 CPU-SIMD Boat 90-degree blue-ice corner & Elytra corridor + extern "C" ABI round-trip
    {
        void* ctx = tungsten_create_context(-64, 384);
        stats.assert_true(ctx != nullptr, "tungsten_create_context allocates native Tungsten context");
        tungsten_set_archetypes(ctx, table, 5);

        // Build blue-ice L-corridor via tungsten_put_section & tungsten_set_block
        std::vector<uint16_t> emptySec(4096, 0);
        tungsten_put_section(ctx, 0, 0, 4, emptySec.data());
        for (int x = -8; x <= 28; ++x) {
            for (int z = -8; z <= 28; ++z) {
                tungsten_set_block(ctx, x, 63, z, 2); // BLUE_ICE
            }
        }

        // 90-degree blue-ice turn: (0.5, 64, 0.5) -> (0.5, 64, 10.5) -> (12.5, 64, 10.5)
        const float boatCorridor[9] = {
            0.5f,  64.0f, 0.5f,
            0.5f,  64.0f, 10.5f,
            12.5f, 64.0f, 10.5f
        };

        BoatSimState boat{};
        boat.x = 0.5f; boat.y = 64.0f; boat.z = 0.5f;
        boat.vz = 0.35f;
        boat.yaw = 0.0f;
        boat.surface = static_cast<uint8_t>(BoatSimSurface::BLUE_ICE);

        MppiConfig bCfg{};
        bCfg.mode = RolloutMode::BOAT;
        bCfg.numSamples = 256;
        bCfg.horizonTicks = 20;
        bCfg.lambda = 5.0f;
        bCfg.yawNoiseDeg = 0.0f;
        bCfg.pitchNoiseDeg = 0.0f;
        bCfg.gcdStepDeg = 0.0f;
        bCfg.minSafeY = 60.0f;
        bCfg.allowGpu = false; // Unthrottled render mode: CPU-SIMD with 16 analytical anchors!
        bCfg.lockYaw = false;
        bCfg.allowJump = false;
        bCfg.allowSprint = true;

        std::vector<float> fanBuf(32 * 20 * 4, 0.0f);
        float maxCrossTrack = 0.0f;
        WorldMirror refWm(-64, 384);
        refWm.setArchetypeTable(table, 5);
        for (int x = -8; x <= 28; ++x)
            for (int z = -8; z <= 28; ++z)
                refWm.setBlock(x, 63, z, 2);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod bPod = refWm.buildWindowPod(6, 64, 6, 3, handles, slabs);

        for (int t = 0; t < 65; ++t) {
            MppiStepOutput bOut{};
            int32_t rc = tungsten_step_mppi(ctx, &boat, boatCorridor, 3, &bCfg, &bOut, fanBuf.data());
            if (rc != 0) break;
            stepBoatTick(boat, bOut.optimalAction, bPod);

            // Distance to L-corridor segments
            float dSeg1 = (boat.z <= 10.5f)
                ? std::abs(boat.x - 0.5f)
                : std::hypot(boat.x - 0.5f, boat.z - 10.5f);
            float dSeg2 = (boat.x >= 0.5f)
                ? std::abs(boat.z - 10.5f)
                : std::hypot(boat.x - 0.5f, boat.z - 10.5f);
            float cross = std::min(dSeg1, dSeg2);
            if (cross > maxCrossTrack) maxCrossTrack = cross;
            if (std::hypot(boat.x - 12.5f, boat.z - 10.5f) < 1.5f) break;
        }
        stats.assert_true(maxCrossTrack < 2.5f && std::hypot(boat.x - 12.5f, boat.z - 10.5f) < 2.5f,
                          "Unthrottled K=256 CPU-SIMD Boat MPPI tracks 90-degree blue-ice corner within 2.5m");

        // Elytra 3D corridor MPPI via tungsten_step_mppi
        ElytraSimState ely{};
        ely.x = 0.5f; ely.y = 120.0f; ely.z = 0.5f;
        ely.vz = 0.9f; ely.vy = -0.02f;
        ely.yaw = 0.0f; ely.pitch = 2.0f;

        const float elyCorridor[6] = {
            0.5f, 120.0f, 0.5f,
            6.5f, 118.0f, 20.5f
        };
        MppiConfig eCfg = bCfg;
        eCfg.mode = RolloutMode::ELYTRA;
        eCfg.yawNoiseDeg = 10.0f;
        eCfg.pitchNoiseDeg = 5.0f;
        eCfg.gcdStepDeg = 0.15f;

        MppiStepOutput eOut{};
        int32_t eRc = tungsten_step_mppi(ctx, &ely, elyCorridor, 2, &eCfg, &eOut, fanBuf.data());
        stats.assert_true(eRc == 0 && !eOut.allUnsafe && eOut.exportedFanCount > 0,
                          "Unthrottled K=256 Elytra MPPI evaluates safe 3D glide step and exports HUD fan");

        // MacroPlanner via tungsten_plan_macro + telemetry check
        TungstenMacroRequestPod mReq{};
        mReq.startX = 0; mReq.startY = 64; mReq.startZ = 0;
        mReq.goalType = 0;
        mReq.goalX = 6; mReq.goalY = 64; mReq.goalZ = 4;
        mReq.startFeetY = 64.0;
        mReq.primaryTimeoutMs = 100.0f;
        mReq.failureTimeoutMs = 150.0f;
        mReq.maxFallNoWater = 3;
        mReq.worldBorderMinX = -30000000; mReq.worldBorderMaxX = 30000000;
        mReq.worldBorderMinZ = -30000000; mReq.worldBorderMaxZ = 30000000;
        mReq.allowBreak = 1; mReq.allowPlace = 1; mReq.allowParkour = 1; mReq.allowSprint = 1; mReq.hasThrowaway = 1;

        std::vector<MacroWaypoint> wps(64);
        TungstenMacroSummaryPod summary{};
        int32_t wpCount = tungsten_plan_macro(ctx, &mReq, wps.data(), 64, &summary);

        ComputeTelemetry tel{};
        tungsten_get_telemetry(ctx, &tel);

        stats.assert_true(wpCount > 0 && summary.reachedGoal == 1 && tel.simdDispatches > 0 && tel.totalSimTicks > 0,
                          "extern C tungsten_plan_macro & tungsten_get_telemetry round-trip end-to-end");

        tungsten_destroy_context(ctx);
    }

    // 4. Unthrottled CPU-SIMD 4-block sprint-jump parkour over non-lethal slime floor (ledge-jump preservation)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 6);
        // Non-lethal slime catch floor 4 blocks below (y=65) so falling deals 0 fallDamage!
        for (int x = -2; x <= 16; ++x) {
            for (int z = -3; z <= 3; ++z) {
                wm.setBlock(x, 65, z, 5); // SLIME_BLOCK
            }
        }
        // Takeoff runway x=0..4 at y=69, 4-block gap x=5..8, landing runway x=9..13 at y=69
        for (int x = 0; x <= 4; ++x) {
            for (int z = -1; z <= 1; ++z) wm.setBlock(x, 69, z, 1);
        }
        for (int x = 9; x <= 13; ++x) {
            for (int z = -1; z <= 1; ++z) wm.setBlock(x, 69, z, 1);
        }

        const float parkourCorridor[9] = {
            0.5f,  70.0f, 0.5f,
            4.5f,  70.0f, 0.5f,
            11.5f, 70.0f, 0.5f
        };

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod pod = wm.buildWindowPod(6, 70, 0, 2, handles, slabs);
        DangerSnapshot noDanger;

        bool allTrialsLanded = true;
        const float startXs[6] = {0.50f, 0.68f, 0.83f, 4.05f, 4.18f, 4.26f};
        const float startYaws[6] = {-90.0f, -82.0f, -97.0f, -90.0f, -87.0f, -93.0f};
        for (int trial = 0; trial < 6; ++trial) {
            TungstenMppiController mppi;
            MppiConfig pCfg{};
            pCfg.mode = RolloutMode::PLAYER;
            pCfg.numSamples = 384;
            pCfg.horizonTicks = 20;
            pCfg.lambda = 3.5f;
            pCfg.yawNoiseDeg = 14.0f;
            pCfg.pitchNoiseDeg = 0.0f;
            pCfg.gcdStepDeg = 0.15f;
            pCfg.minSafeY = 60.0f;
            pCfg.allowGpu = false; // Unthrottled CPU-SIMD!
            pCfg.lockYaw = false;
            pCfg.allowJump = true;
            pCfg.allowSprint = true;

            PlayerSimState p{};
            p.x = startXs[trial]; p.y = 70.0f; p.z = 0.5f;
            p.vx = (trial >= 3) ? 0.28f : 0.0f;
            p.vy = -0.0784f;
            p.yaw = startYaws[trial];
            p.flags = PSF_ON_GROUND | ((trial >= 3) ? PSF_SPRINTING : 0u);
            p.speedAmp = -1; p.jumpBoostAmp = -1;

            bool fellBelow = false;
            bool reachedLanding = false;
            for (int tick = 0; tick < 80; ++tick) {
                MppiStepOutput out{};
                mppi.step(router, wm, noDanger, &p, parkourCorridor, 3, pCfg, out, nullptr, 0);
                stepPlayerTick(p, out.optimalAction, pod);
                if (p.y < 69.2f) {
                    fellBelow = true;
                    break;
                }
                if (std::hypot(p.x - 11.5f, p.z - 0.5f) < 0.70f && (p.flags & PSF_ON_GROUND) != 0u) {
                    reachedLanding = true;
                    break;
                }
            }
            if (fellBelow || !reachedLanding) {
                allTrialsLanded = false;
            }
        }
        stats.assert_true(allTrialsLanded,
                          "Unthrottled CPU-SIMD MPPI clears 4-block sprint-jump over non-lethal slime floor on 4/4 phase trials");

        // Final-meter precision braking: starting 0.85m short of goal (x=10.65 -> goal 11.50) with H=24
        // must step smoothly onto [11.20, 11.80] instead of hesitating outside the goal block!
        TungstenMppiController brakeMppi;
        MppiConfig gCfg{};
        gCfg.mode = RolloutMode::PLAYER;
        gCfg.numSamples = 256;
        gCfg.horizonTicks = 24;
        gCfg.lambda = 3.5f;
        gCfg.yawNoiseDeg = 12.0f;
        gCfg.gcdStepDeg = 0.15f;
        gCfg.minSafeY = 60.0f;
        gCfg.allowGpu = false;
        gCfg.allowJump = true;
        gCfg.allowSprint = true;

        const float shortGoalCorridor[6] = {
            10.5f, 70.0f, 0.5f,
            11.5f, 70.0f, 0.5f
        };
        PlayerSimState gp{};
        gp.x = 10.65f; gp.y = 70.0f; gp.z = 0.5f;
        gp.vy = -0.0784f;
        gp.yaw = -90.0f;
        gp.flags = PSF_ON_GROUND;
        gp.speedAmp = -1; gp.jumpBoostAmp = -1;
        for (int tick = 0; tick < 18; ++tick) {
            MppiStepOutput gOut{};
            brakeMppi.step(router, wm, noDanger, &gp, shortGoalCorridor, 2, gCfg, gOut, nullptr, 0);
            stepPlayerTick(gp, gOut.optimalAction, pod);
            if (std::hypot(gp.x - 11.5f, gp.z - 0.5f) <= 0.35f) break;
        }
        stats.assert_true(std::hypot(gp.x - 11.5f, gp.z - 0.5f) <= 0.40f,
                          "Final-meter Anchor 1 goal braking steps cleanly from 0.85m into exact goal center");

        // Overshot landing recovery (exact Check 4 geometry: x=12.14 facing +X (-90 deg), goal=11.50 behind player!)
        TungstenMppiController revMppi;
        PlayerSimState rp{};
        rp.x = 12.14f; rp.y = 70.0f; rp.z = 0.5f;
        rp.vy = -0.0784f;
        rp.yaw = -90.0f; // 180 degrees away from 11.50f!
        rp.flags = PSF_ON_GROUND;
        rp.speedAmp = -1; rp.jumpBoostAmp = -1;
        for (int tick = 0; tick < 25; ++tick) {
            MppiStepOutput rOut{};
            revMppi.step(router, wm, noDanger, &rp, shortGoalCorridor, 2, gCfg, rOut, nullptr, 0);
            stepPlayerTick(rp, rOut.optimalAction, pod);
            if (std::hypot(rp.x - 11.5f, rp.z - 0.5f) <= 0.30f && std::hypot(rp.vx, rp.vz) < 0.08f) break;
        }
        stats.assert_true(std::hypot(rp.x - 11.5f, rp.z - 0.5f) <= 0.38f,
                          "Overshot 180-deg facing recovery returns cleanly into goal bullseye (<= 0.38m)");

        // 7a. Ground camera stability (aim_jitter_test.py parity):
        //     - pitchDelta MUST be 0.0f on every dry-ground tick even if pitchNoiseDeg == 5.0f
        //     - yaw sign-reversal rate MUST stay <= 1.5 reversals/s
        //     - straight-corridor aligned |yawDelta| MUST settle < 0.5 deg/tick with zero crab-walk strafe
        {
            WorldMirror camWm(-64, 384);
            camWm.setArchetypeTable(table, 6);
            for (int x = -2; x <= 34; ++x) {
                for (int z = -3; z <= 3; ++z) {
                    camWm.setBlock(x, 69, z, 1); // flat stone runway y=69 (feet at y=70)
                }
            }
            std::vector<uint32_t> camH;
            std::vector<const uint16_t*> camS;
            const WorldViewPod camPod = camWm.buildWindowPod(15, 70, 0, 4, camH, camS);

            float straightCorridor[18];
            for (int i = 0; i < 6; ++i) {
                straightCorridor[i * 3 + 0] = 0.5f + static_cast<float>(i * 6);
                straightCorridor[i * 3 + 1] = 70.0f;
                straightCorridor[i * 3 + 2] = 0.5f;
            }

            TungstenMppiController camMppi;
            MppiConfig cCfg{};
            cCfg.mode = RolloutMode::PLAYER;
            cCfg.numSamples = 256;
            cCfg.horizonTicks = 20;
            cCfg.lambda = 6.0f;
            cCfg.yawNoiseDeg = 12.0f;
            cCfg.pitchNoiseDeg = 5.0f; // caller leaves non-zero default -> dry ground MUST still keep pitch 0!
            cCfg.gcdStepDeg = 0.15f;
            cCfg.minSafeY = 60.0f;
            cCfg.allowGpu = false;
            cCfg.allowJump = true;
            cCfg.allowSprint = true;

            PlayerSimState cp{};
            cp.x = 0.5f; cp.y = 70.0f; cp.z = 0.5f;
            cp.vy = -0.0784f;
            cp.yaw = -55.0f; // 35 deg off-axis from +X (-90 deg)
            cp.pitch = 6.0f;
            cp.flags = PSF_ON_GROUND;
            cp.speedAmp = -1; cp.jumpBoostAmp = -1;

            bool anyPitchDrift = false;
            bool anyAlignedCrabStrafe = false;
            int yawSignReversals = 0;
            int prevYawSign = 0;
            double alignedAbsYawSum = 0.0;
            int alignedTicks = 0;
            int totalTicks = 0;

            for (int tick = 0; tick < 90; ++tick) {
                if (std::hypot(cp.x - 30.5f, cp.z - 0.5f) <= 2.5f) break;
                MppiStepOutput cOut{};
                camMppi.step(router, camWm, noDanger, &cp, straightCorridor, 6, cCfg, cOut, nullptr, 0);
                ++totalTicks;

                if (std::abs(cOut.optimalAction.pitchDelta) > 1e-5f) {
                    anyPitchDrift = true;
                }
                const float dy = cOut.optimalAction.yawDelta;
                if (std::abs(dy) >= 0.30f) {
                    const int sgn = (dy > 0.0f) ? 1 : -1;
                    if (prevYawSign != 0 && sgn != prevYawSign) {
                        ++yawSignReversals;
                    }
                    prevYawSign = sgn;
                }
                if (tick >= 12) {
                    alignedAbsYawSum += std::abs(dy);
                    ++alignedTicks;
                    if (cOut.optimalAction.strafe != 0) {
                        anyAlignedCrabStrafe = true;
                    }
                }
                stepPlayerTick(cp, cOut.optimalAction, camPod);
            }

            const double elapsedSec = std::max(0.05, totalTicks * 0.05);
            const double revPerSec = yawSignReversals / elapsedSec;
            const double meanAlignedYaw = (alignedTicks > 0) ? (alignedAbsYawSum / alignedTicks) : 99.0;

            stats.assert_true(!anyPitchDrift,
                              "Ground MPPI emits exact 0.0 pitchDelta on every non-swimming tick");
            stats.assert_true(revPerSec <= 1.5 && meanAlignedYaw < 0.5 && !anyAlignedCrabStrafe,
                              "Ground MPPI turns smoothly onto corridor without yaw jitter or crab-walk strafe");
        }

        // 7b. Initial physics-simulated trajectory warm-start via C ABI prevents rough starts:
        {
            void* wCtx = tungsten_create_context(-64, 384);
            tungsten_set_archetypes(wCtx, table, 6);
            for (int x = -2; x <= 16; ++x) {
                for (int z = -4; z <= 4; ++z) {
                    // 3-block parkour gap at x = 4, 5, 6 along z = 0..1!
                    if (x >= 4 && x <= 6) continue;
                    tungsten_set_block(wCtx, x, 69, z, 1);
                }
            }

            TungstenMacroRequestPod mReq{};
            mReq.startX = 0; mReq.startY = 70; mReq.startZ = 0;
            mReq.goalType = 0;
            mReq.goalX = 11; mReq.goalY = 70; mReq.goalZ = 0;
            mReq.startFeetY = 70.0;
            mReq.primaryTimeoutMs = 45.0f;
            mReq.failureTimeoutMs = 65.0f;
            mReq.maxFallNoWater = 3;
            mReq.worldBorderMinX = -1000; mReq.worldBorderMaxX = 1000;
            mReq.worldBorderMinZ = -1000; mReq.worldBorderMaxZ = 1000;
            mReq.maxNodeExpansions = 16384;
            mReq.allowParkour = 1;
            mReq.allowSprint = 1;

            std::vector<MacroWaypoint> mWps(64);
            TungstenMacroSummaryPod mSum{};
            const int32_t wpCnt = tungsten_plan_macro(wCtx, &mReq, mWps.data(), 64, &mSum);

            PlayerSimState startSt{};
            startSt.x = 0.5f; startSt.y = 70.0f; startSt.z = 0.5f;
            startSt.vy = -0.0784f;
            startSt.yaw = -60.0f; // 30 deg off-axis at start
            startSt.flags = PSF_ON_GROUND;
            startSt.speedAmp = -1; startSt.jumpBoostAmp = -1;

            const int32_t seededTicks = tungsten_warmstart_trajectory(
                wCtx, &startSt, mWps.data(), wpCnt, 11.5f, 70.0f, 0.5f, 25.0f, 0);

            std::vector<float> corr(static_cast<size_t>(std::max(wpCnt, 1)) * 3u);
            for (int32_t i = 0; i < wpCnt; ++i) {
                corr[static_cast<size_t>(i) * 3u + 0u] = static_cast<float>(mWps[static_cast<size_t>(i)].x) + 0.5f;
                corr[static_cast<size_t>(i) * 3u + 1u] = static_cast<float>(mWps[static_cast<size_t>(i)].y);
                corr[static_cast<size_t>(i) * 3u + 2u] = static_cast<float>(mWps[static_cast<size_t>(i)].z) + 0.5f;
            }

            MppiConfig wCfg{};
            wCfg.mode = RolloutMode::PLAYER;
            wCfg.numSamples = 128;
            wCfg.horizonTicks = 20;
            wCfg.lambda = 5.0f;
            wCfg.yawNoiseDeg = 10.0f;
            wCfg.pitchNoiseDeg = 0.0f;
            wCfg.gcdStepDeg = 0.15f;
            wCfg.minSafeY = 65.0f;
            wCfg.allowGpu = false;
            wCfg.allowJump = true;
            wCfg.allowSprint = true;

            MppiStepOutput firstOut{};
            const int32_t rc = tungsten_step_mppi(wCtx, &startSt, corr.data(), wpCnt, &wCfg, &firstOut, nullptr);
            tungsten_destroy_context(wCtx);

            stats.assert_true(wpCnt >= 2 && seededTicks >= 12 && rc == 0 &&
                              firstOut.optimalAction.forward == 1 &&
                              std::abs(firstOut.optimalAction.pitchDelta) < 1e-5f,
                              "tungsten_warmstart_trajectory simulates multi-tick initial physics path before tick 1");
        }

        // 7c. Unthrottled K=256, H=16 parkour + moss-carpet step + goal braking keeps camera smooth (<= 2 yaw reversals, no S-curve swerve):
        {
            WorldMirror wm(-64, 384);
            VoxelPhysicsProps cTable[3] = {table[0], table[1], table[0]};
            cTable[2].shapeType = static_cast<uint8_t>(VoxelShapeType::CARPET);
            cTable[2].flags = 0;
            cTable[2].slipperiness = 0.6f; cTable[2].velMulXZ = 1.0f; cTable[2].velMulY = 1.0f; cTable[2].breakTicks = 2.0f;
            wm.setArchetypeTable(cTable, 3);

            for (int x = -2; x <= 30; ++x) {
                for (int z = -5; z <= 5; ++z) {
                    if (x >= 6 && x <= 8) continue;
                    wm.setBlock(x, 199, z, 1);
                }
            }
            for (int x = 14; x <= 20; ++x) {
                for (int z = -2; z <= 2; ++z) wm.setBlock(x, 200, z, 1);
            }
            for (int x = 15; x <= 19; ++x) {
                for (int z = -1; z <= 1; ++z) wm.setBlock(x, 201, z, 2);
            }

            DangerSnapshot dng;
            PlaceRefusalTable refs;
            MacroPlanSettings pcfg{};
            pcfg.allowParkour = true; pcfg.allowSprint = true; pcfg.allowBreak = true; pcfg.allowPlace = true; pcfg.hasThrowaway = true;
            pcfg.startFeetY = 200.0;
            MacroGoal goal{MacroGoalType::EXACT_BLOCK, 18, 201, 0, 0};
            auto plan = planMacroRoute(wm, dng, refs, 1, 200, 0, goal, pcfg, nullptr, 0);

            TungstenComputeRouter rtr;
            TungstenMppiController ctrl;
            PlayerSimState ps{};
            ps.x = 1.5f; ps.y = 200.0f; ps.z = 0.5f; ps.vy = -0.0784f;
            ps.yaw = -60.0f; ps.pitch = 4.0f;
            ps.flags = PSF_ON_GROUND;
            ps.speedAmp = -1; ps.jumpBoostAmp = -1;

            MppiConfig uCfg{};
            uCfg.mode = RolloutMode::PLAYER;
            uCfg.numSamples = 256;
            uCfg.horizonTicks = 16;
            uCfg.pitchNoiseDeg = 0.0f;
            uCfg.gcdStepDeg = 0.15f;
            uCfg.minSafeY = -64.0f;
            uCfg.allowGpu = false;
            uCfg.allowJump = true;
            uCfg.allowSprint = true;

            std::vector<uint32_t> secH;
            std::vector<const uint16_t*> slabP;
            const WorldViewPod wpod = wm.buildWindowPod(10, 200, 0, 3, secH, slabP);

            size_t wpIdx = 0;
            int reversals = 0;
            int prevSign = 0;
            float maxApproachOffAxisDeg = 0.0f;
            bool arrived = false;
            for (int tick = 0; tick < 95; ++tick) {
                while (wpIdx + 1 < plan.waypoints.size()) {
                    const auto& wp = plan.waypoints[wpIdx];
                    if (std::hypot((wp.x + 0.5f) - ps.x, (wp.z + 0.5f) - ps.z) <= 0.85f && std::abs(wp.y - ps.y) <= 1.25f) {
                        ++wpIdx;
                    } else break;
                }
                const size_t start = wpIdx > 0 ? wpIdx - 1 : 0;
                float corr[48];
                int cnt = 0;
                for (size_t i = start; i < plan.waypoints.size() && cnt < 16; ++i, ++cnt) {
                    corr[cnt * 3 + 0] = static_cast<float>(plan.waypoints[i].x) + 0.5f;
                    corr[cnt * 3 + 1] = static_cast<float>(plan.waypoints[i].y);
                    corr[cnt * 3 + 2] = static_cast<float>(plan.waypoints[i].z) + 0.5f;
                }
                // Also simulate transient airborne graze on the 1/16th moss-carpet lip at x~14.7
                if (ps.x >= 14.55f && ps.x <= 14.85f && (ps.flags & PSF_ON_GROUND) == 0u) {
                    ps.flags |= PSF_HORIZ_COLLISION;
                }
                MppiStepOutput out{};
                ctrl.step(rtr, wm, dng, &ps, corr, cnt, uCfg, out, nullptr, 0);
                const float dy = out.optimalAction.yawDelta;
                if (std::abs(dy) >= 0.6f) {
                    const int sgn = (dy > 0.0f) ? 1 : -1;
                    if (prevSign != 0 && sgn != prevSign) ++reversals;
                    prevSign = sgn;
                }
                const float rem = std::hypot(18.5f - ps.x, 0.5f - ps.z);
                stepPlayerTick(ps, out.optimalAction, wpod);
                if (tick >= 10 && rem > 1.2f) {
                    maxApproachOffAxisDeg = std::max(maxApproachOffAxisDeg, std::abs(detail::wrapDegreesF(ps.yaw - (-90.0f))));
                }
                if (std::hypot(ps.x - 18.5f, ps.z - 0.5f) <= 0.60f && std::abs(ps.y - 201.0625f) <= 0.2f) {
                    arrived = true;
                    break;
                }
            }
            stats.assert_true(arrived && reversals <= 2 && maxApproachOffAxisDeg <= 4.0f,
                              "Unthrottled K=256 H=16 parkour + moss-carpet arrival brakes straight without S-curve yaw reversals");
        }
    }
}

static void testGroup21_TungstenWorldSceneAndFlags(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 21] WorldScene Colliders, Border, Fluid Flow, Push & SafeWalk Flags ===\n";

    // 1. Review Focus #1: Zero-init PlayerSimState (levitationAmp==0 without PSF_HAS_LEVITATION) does NOT levitate,
    //    while PSF_HAS_LEVITATION and PSF_SLOW_FALLING apply exact 1.21.11 vertical curves
    {
        WorldMirror wm(-64, 384);
        VoxelPhysicsProps stone{};
        stone.shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
        stone.slipperiness = 0.6f; stone.velMulXZ = 1.0f; stone.velMulY = 1.0f;
        VoxelPhysicsProps table[2] = {VoxelPhysicsProps{}, stone};
        wm.setArchetypeTable(table, 2);
        for (int x = -2; x <= 2; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 63, z, 1);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod view = wm.buildWindowPod(0, 64, 0, 1, handles, slabs);

        PlayerSimState zeroInit{};
        zeroInit.x = 0.5f; zeroInit.y = 66.0f; zeroInit.z = 0.5f;
        ControlInput idle{};
        stepPlayerTick(zeroInit, idle, view);

        PlayerSimState lev{};
        lev.x = 0.5f; lev.y = 66.0f; lev.z = 0.5f; lev.fallDistance = 9.0f;
        lev.flags = PSF_HAS_LEVITATION;
        lev.levitationAmp = 1; // Levitation II
        stepPlayerTick(lev, idle, view);

        PlayerSimState sf{};
        sf.x = 0.5f; sf.y = 68.0f; sf.z = 0.5f;
        sf.flags = PSF_SLOW_FALLING;
        stepPlayerTick(sf, idle, view);

        stats.assert_true(zeroInit.vy < -0.07f && lev.vy > 0.015f && lev.fallDistance == 0.0f &&
                          std::abs(sf.vy - (-0.0098f)) < 1e-4f,
                          "Review Focus #1: Zero-init PlayerSimState falls normally while PSF_HAS_LEVITATION & PSF_SLOW_FALLING match 1.21.11");
    }

    // 2. CI_FORCE_SAFE_WALK + PSF_CLIP_LEDGED vs CI_IGNORE_LEDGE_CLIP
    {
        WorldMirror wm(-64, 384);
        VoxelPhysicsProps stone{};
        stone.shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
        stone.slipperiness = 0.6f; stone.velMulXZ = 1.0f; stone.velMulY = 1.0f;
        VoxelPhysicsProps table[2] = {VoxelPhysicsProps{}, stone};
        wm.setArchetypeTable(table, 2);
        wm.setBlock(0, 63, 0, 1);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod view = wm.buildWindowPod(0, 64, 0, 1, handles, slabs);

        PlayerSimState sw{};
        sw.x = 0.5f; sw.y = 64.0f; sw.z = 0.95f; sw.yaw = 0.0f;
        sw.flags = PSF_ON_GROUND; sw.speedAmp = -1; sw.jumpBoostAmp = -1; sw.levitationAmp = -1;
        ControlInput walkSafe{1, 0, CI_FORCE_SAFE_WALK, 0, 0.0f, 0.0f};
        bool sawClip = false;
        for (int t = 0; t < 8; ++t) {
            stepPlayerTick(sw, walkSafe, view);
            if ((sw.flags & PSF_CLIP_LEDGED) != 0u) sawClip = true;
        }

        PlayerSimState unclipped{};
        unclipped.x = 0.5f; unclipped.y = 64.0f; unclipped.z = 0.95f; unclipped.yaw = 0.0f;
        unclipped.flags = PSF_ON_GROUND; unclipped.speedAmp = -1; unclipped.jumpBoostAmp = -1; unclipped.levitationAmp = -1;
        ControlInput sneakOff{1, 0, static_cast<uint8_t>(CI_SNEAK | CI_IGNORE_LEDGE_CLIP), 0, 0.0f, 0.0f};
        bool sawSneakClip = false;
        for (int t = 0; t < 15; ++t) {
            stepPlayerTick(unclipped, sneakOff, view);
            if ((unclipped.flags & PSF_CLIP_LEDGED) != 0u) sawSneakClip = true;
        }

        // Like SimulatedPlayer.clipLedged, the ledge is reported even when CI_IGNORE_LEDGE_CLIP lets the player walk off
        stats.assert_true(sawClip && (sw.flags & PSF_SNEAKING) == 0u && sw.y >= 64.0f &&
                          sawSneakClip && unclipped.z > 1.31f,
                          "CI_FORCE_SAFE_WALK clamps at ledge & sets PSF_CLIP_LEDGED without sneaking; CI_IGNORE_LEDGE_CLIP walks off but reports the ledge");

        // Jumping off a ledge is never clamped (vanilla maybeBackOffFromEdge needs movement.y <= 0)
        PlayerSimState jumper{};
        jumper.x = 0.5f; jumper.y = 64.0f; jumper.z = 0.95f; jumper.yaw = 0.0f;
        jumper.flags = PSF_ON_GROUND; jumper.speedAmp = -1; jumper.jumpBoostAmp = -1; jumper.levitationAmp = -1;
        ControlInput jumpSafe{1, 0, static_cast<uint8_t>(CI_FORCE_SAFE_WALK | CI_JUMP), 0, 0.0f, 0.0f};
        float maxZ = jumper.z;
        for (int t = 0; t < 12; ++t) { stepPlayerTick(jumper, jumpSafe, view); maxZ = std::max(maxZ, jumper.z); }
        // Same input without the jump stays clamped on the pillar
        stats.assert_true(maxZ > 1.31f, "SafeWalk does not clamp a jump off the ledge");
    }

    // 3. SceneSnapshot: WorldBorder, Boat collider step-up, FluidFlow overlay, PushEntity ignoreEntityId, & wall-clipped arrow
    {
        WorldMirror wm(-64, 384);
        VoxelPhysicsProps stone{}, water{};
        stone.shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
        stone.slipperiness = 0.6f; stone.velMulXZ = 1.0f; stone.velMulY = 1.0f;
        water.shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
        water.flags = VF_WATER; water.fluidLevel = 8;
        water.slipperiness = 0.6f; water.velMulXZ = 1.0f; water.velMulY = 1.0f;
        VoxelPhysicsProps table[3] = {VoxelPhysicsProps{}, stone, water};
        wm.setArchetypeTable(table, 3);
        for (int x = -4; x <= 4; ++x)
            for (int z = -4; z <= 8; ++z)
                wm.setBlock(x, 63, z, 1);
        wm.setBlock(0, 64, 0, 2); // water at (0,64,0)
        wm.setBlock(0, 65, 5, 1); // wall at (0,65,5) blocking arrow from z=8

        std::vector<uint8_t> blob(
            sizeof(WorldSceneHeader) + sizeof(SceneColliderBox) + sizeof(SceneFluidFlowCell) +
            sizeof(ScenePushEntity) + sizeof(SceneProjectile), 0);
        auto* hdr = reinterpret_cast<WorldSceneHeader*>(blob.data());
        hdr->borderMinX = -10.0; hdr->borderMaxX = 1.8; hdr->borderMinZ = -10.0; hdr->borderMaxZ = 10.0;
        hdr->colliderCount = 1; hdr->fluidCellCount = 1; hdr->pushEntityCount = 1; hdr->projectileCount = 1;
        size_t off = sizeof(WorldSceneHeader);
        auto* col = reinterpret_cast<SceneColliderBox*>(blob.data() + off); off += sizeof(SceneColliderBox);
        *col = {-0.5f, 64.0f, 2.0f, 1.5f, 64.5625f, 3.0f, 77, 1u};
        auto* fl = reinterpret_cast<SceneFluidFlowCell*>(blob.data() + off); off += sizeof(SceneFluidFlowCell);
        *fl = {0, 64, 0, 100, 0, 8, 0};
        auto* pe = reinterpret_cast<ScenePushEntity*>(blob.data() + off); off += sizeof(ScenePushEntity);
        *pe = {0.25f, 64.0f, 0.2f, 0.85f, 65.8f, 0.8f, 77, 0u};
        auto* pr = reinterpret_cast<SceneProjectile*>(blob.data() + off);
        *pr = {0.5f, 65.5f, 8.0f, 0.0f, 0.0f, -1.5f, 0.05f, 0.99f, 0.6f, 0.3f, 501, 1};

        SceneSnapshot scene;
        scene.rebuild(blob.data(), blob.size(), wm);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        WorldViewPod view = wm.buildWindowPod(0, 64, 0, 2, handles, slabs);
        SceneScratchBuffers sBuf;
        SceneViewPod sPod = scene.buildPod(sBuf);

        // Review Focus #2: ignoreEntityId=77 skips self push/collider while fluid current pushes +X!
        PlayerSimState p{};
        p.x = 0.5f; p.y = 64.0f; p.z = 0.5f; p.flags = PSF_ON_GROUND;
        p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;
        ControlInput idle{};
        stepPlayerTick(p, idle, view, &sPod, 77);
        const bool fluidPushedEast = p.vx > 0.01f;

        // WorldBorder maxX=1.8 clamps player center x <= 1.5
        p.yaw = -90.0f;
        ControlInput runEast{1, 0, CI_SPRINT, 0, 0.0f, 0.0f};
        for (int t = 0; t < 20; ++t) stepPlayerTick(p, runEast, view, &sPod, 0);
        const bool clampedByBorder = p.x <= 1.501f && (p.flags & PSF_HORIZ_COLLISION) != 0u;

        // Boat collider (0.5625m <= 0.6m stepHeight) stepped onto when ignoreEntityId == 0
        PlayerSimState stepBoat{};
        stepBoat.x = 0.5f; stepBoat.y = 64.0f; stepBoat.z = 1.5f; stepBoat.yaw = 0.0f;
        stepBoat.flags = PSF_ON_GROUND; stepBoat.speedAmp = -1; stepBoat.jumpBoostAmp = -1; stepBoat.levitationAmp = -1;
        ControlInput walkSouth{1, 0, 0, 0, 0.0f, 0.0f};
        for (int t = 0; t < 10; ++t) stepPlayerTick(stepBoat, walkSouth, view, &sPod, 0);

        stats.assert_true(sPod.projectiles[0].stopTick <= 3 &&
                          sPod.projectileThreatCost(0.5f, 64.0f, 0.5f, 5, 0.6f, 1.8f, 1.5f) == 0.0f &&
                          fluidPushedEast && clampedByBorder && std::abs(stepBoat.y - 64.5625f) < 1e-3f,
                          "SceneSnapshot enforces WorldBorder, 0.5625m boat step-up, fluid flow, ignoreEntityId, and wall-clipped arrows");

        // 4. Metal 4 GPU vs C++20 SIMD SceneSnapshot + new flags parity (256 x 10 = 2,560 >= GPU_DISPATCH_MIN_TICKS)
        TungstenComputeRouter router(4);
        DangerSnapshot noDanger;
        constexpr uint32_t K = 256;
        constexpr uint32_t H = 10;
        std::vector<PlayerSimState> initStates(K);
        std::vector<ControlInput> ctrls(K * H);
        for (uint32_t k = 0; k < K; ++k) {
            PlayerSimState init{};
            init.x = 0.5f; init.y = 64.0f; init.z = 0.5f;
            init.yaw = (k % 2 == 0) ? -90.0f : 0.0f;
            init.flags = PSF_ON_GROUND;
            init.speedAmp = -1; init.jumpBoostAmp = -1; init.levitationAmp = -1;
            if (k % 7 == 0) init.flags |= PSF_SLOW_FALLING;
            if (k % 11 == 0) { init.flags |= PSF_HAS_LEVITATION; init.levitationAmp = 0; }
            initStates[k] = init;
            for (uint32_t t = 0; t < H; ++t) {
                ControlInput u{};
                u.forward = 1;
                u.strafe = static_cast<int8_t>(static_cast<int>(k % 3) - 1);
                u.flags = (k % 4 == 0) ? CI_FORCE_SAFE_WALK
                        : ((k % 4 == 1) ? static_cast<uint8_t>(CI_SNEAK | CI_IGNORE_LEDGE_CLIP) : CI_SPRINT);
                if (t == 0 && (k % 5 == 0)) u.flags |= CI_JUMP;
                ctrls[k * H + t] = u;
            }
        }
        TrajectoryRef ref{};
        ref.originX = 0; ref.originY = 64; ref.originZ = 0;
        ref.goalX = 1.0f; ref.goalY = 64.0f; ref.goalZ = 3.0f;
        ref.minSafeY = 0.0f;

        std::vector<PlayerSimState> termGpu(K), termSimd(K);
        std::vector<float> costGpu(K, 0.0f), costSimd(K, 0.0f);
        BatchRolloutRequest reqGpu{};
        reqGpu.mode = RolloutMode::PLAYER;
        reqGpu.numRollouts = K;
        reqGpu.horizonTicks = H;
        reqGpu.singleInitialState = false;
        reqGpu.allowGpuDispatch = true;
        reqGpu.initialStates = initStates.data();
        reqGpu.controlSequences = ctrls.data();
        reqGpu.outCosts = costGpu.data();
        reqGpu.outTerminalStates = termGpu.data();

        BatchRolloutRequest reqSimd = reqGpu;
        reqSimd.allowGpuDispatch = false;
        reqSimd.outCosts = costSimd.data();
        reqSimd.outTerminalStates = termSimd.data();

        bool okG = router.evaluateBatch(wm, noDanger, ref, reqGpu, &scene, 77);
        bool okS = router.evaluateBatch(wm, noDanger, ref, reqSimd, &scene, 77);
        float maxDiff = 0.0f;
        float maxCDiff = 0.0f;
        for (uint32_t k = 0; k < K; ++k) {
            float d = std::sqrt((termGpu[k].x - termSimd[k].x) * (termGpu[k].x - termSimd[k].x) +
                                (termGpu[k].y - termSimd[k].y) * (termGpu[k].y - termSimd[k].y) +
                                (termGpu[k].z - termSimd[k].z) * (termGpu[k].z - termSimd[k].z));
            if (d > maxDiff) maxDiff = d;
            if (costGpu[k] < 1e8f && costSimd[k] < 1e8f) {
                maxCDiff = std::max(maxCDiff, std::fabs(costGpu[k] - costSimd[k]));
            }
        }
        stats.assert_true(okG && okS && maxDiff < 1e-3f && maxCDiff < 5e-2f,
                          "Metal 4 GPU vs C++20 SIMD 256x10 parity with active SceneSnapshot & SafeWalk/Levitation flags");
    }
}

static void testGroup22_TungstenForwardTickAndEvasionCAbi(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 22] Forward-Tick, Projectile Query & Batch Evasion C ABI ===\n";

    static_assert(sizeof(TungstenProjectileSummaryPod) == 32, "TungstenProjectileSummaryPod ABI");
    static_assert(sizeof(TungstenDodgeResultPod) == 32, "TungstenDodgeResultPod ABI");

    void* ctx = tungsten_create_context(-64, 384);
    stats.assert_true(ctx != nullptr, "tungsten_create_context returns a live context");
    if (ctx == nullptr) return;

    VoxelPhysicsProps table[3]{};
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].slipperiness = 0.6f; table[1].velMulXZ = 1.0f; table[1].velMulY = 1.0f;
    table[2].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[2].flags = VF_LAVA | VF_HAZARD_LETHAL; table[2].fluidLevel = 8;
    table[2].slipperiness = 0.6f; table[2].velMulXZ = 1.0f; table[2].velMulY = 1.0f;
    tungsten_set_archetypes(ctx, table, 3);

    for (int x = -6; x <= 6; ++x)
        for (int z = -6; z <= 12; ++z)
            tungsten_set_block(ctx, x, 63, z, 1);
    // Lethal lava pool on the -X side so a dodge MUST go +X
    for (int x = -3; x <= -1; ++x)
        for (int z = -2; z <= 2; ++z)
            tungsten_set_block(ctx, x, 64, z, 2);

    // Case A: arrow blocked by a 2-high wall at z=5 -> never false-dodge through walls
    tungsten_set_block(ctx, 0, 64, 5, 1);
    tungsten_set_block(ctx, 0, 65, 5, 1);

    std::vector<uint8_t> sceneBlob(sizeof(WorldSceneHeader) + sizeof(SceneProjectile), 0);
    auto* hdr = reinterpret_cast<WorldSceneHeader*>(sceneBlob.data());
    hdr->borderMinX = -100.0; hdr->borderMaxX = 100.0; hdr->borderMinZ = -100.0; hdr->borderMaxZ = 100.0;
    hdr->projectileCount = 1;
    auto* proj = reinterpret_cast<SceneProjectile*>(sceneBlob.data() + sizeof(WorldSceneHeader));
    *proj = {0.5f, 65.0f, 10.0f, 0.0f, 0.05f, -1.6f, 0.05f, 0.99f, 0.6f, 0.3f, 900, (7 << 8) | 1};
    tungsten_update_scene(ctx, sceneBlob.data(), static_cast<int32_t>(sceneBlob.size()));

    PlayerSimState start{};
    start.x = 0.5f; start.y = 64.0f; start.z = 0.5f; start.yaw = 0.0f; start.flags = PSF_ON_GROUND;
    start.speedAmp = -1; start.jumpBoostAmp = -1; start.levitationAmp = -1;
    ControlInput idle{};

    TungstenProjectileSummaryPod summaries[4]{};
    std::vector<float> paths(4 * (20 + 1) * 3, -999.0f);
    const int32_t nProj = tungsten_query_projectiles(ctx, summaries, paths.data(), 4, 20);
    stats.assert_true(nProj == 1 && summaries[0].entityId == 900 && summaries[0].ownerId == 7 &&
                      summaries[0].kind == SPK_ARROW && summaries[0].stopTick >= 1 && summaries[0].stopTick <= 4 &&
                      std::abs(paths[0] - 0.5f) < 1e-4f && std::abs(paths[2] - 10.0f) < 1e-4f &&
                      paths[20 * 3 + 2] > 5.5f && summaries[0].initialSpeed > 1.5f,
                      "tungsten_query_projectiles reports wall-clipped arrow path, owner, kind and stopTick");

    TungstenDodgeResultPod resBlocked{};
    const int32_t rcBlocked = tungsten_plan_evasion(ctx, &start, &idle, 1, 1, 1, 1.5f, &resBlocked);
    stats.assert_true(rcBlocked == 0 && resBlocked.threatened == 0u && resBlocked.evaded == 0u,
                      "tungsten_plan_evasion ignores an arrow that hits a wall first (no false dodge)");

    // Case B: remove wall -> arrow threatens; dodge must move +X away from -X lava
    tungsten_set_block(ctx, 0, 64, 5, 0);
    tungsten_set_block(ctx, 0, 65, 5, 0);
    tungsten_update_scene(ctx, sceneBlob.data(), static_cast<int32_t>(sceneBlob.size()));

    TungstenDodgeResultPod resOpen{};
    const int32_t rcOpen = tungsten_plan_evasion(ctx, &start, &idle, 1, 1, 1, 1.5f, &resOpen);
    stats.assert_true(rcOpen == 1 && resOpen.threatened == 1u && resOpen.evaded == 1u &&
                      resOpen.terminalX > 1.2f && resOpen.minClearance > 0.0f &&
                      resOpen.hitTickWithoutDodge >= 1 && resOpen.hitTickWithoutDodge <= 12,
                      "tungsten_plan_evasion dodges an open arrow toward +X, away from -X lava");

    // Without rotations/jump/sprint the planner still finds a WASD-only dodge
    TungstenDodgeResultPod resWasd{};
    const int32_t rcWasd = tungsten_plan_evasion(ctx, &start, &idle, 0, 0, 0, 1.5f, &resWasd);
    stats.assert_true(rcWasd == 1 && resWasd.threatened == 1u && resWasd.useYawOverride == 0u &&
                      resWasd.jump == 0u && resWasd.sprint == 0u && resWasd.terminalX > 0.0f,
                      "tungsten_plan_evasion respects allowRotations/allowJump/allowSprint = false");

    // Forward multi-tick simulation: constant input, per-tick inputs, and telemetry accounting
    ComputeTelemetry before{};
    tungsten_get_telemetry(ctx, &before);
    PlayerSimState steps[10]{};
    ControlInput sprintFwd{1, 0, CI_SPRINT, 0, 0.0f, 0.0f};
    const int32_t nSim = tungsten_simulate_player_ticks(ctx, &start, &sprintFwd, 10, 1, 0, steps);
    ComputeTelemetry after{};
    tungsten_get_telemetry(ctx, &after);
    stats.assert_true(nSim == 10 && steps[9].z > start.z + 1.5f && steps[0].z > start.z &&
                      after.totalSimTicks >= before.totalSimTicks + 10u,
                      "tungsten_simulate_player_ticks writes tickCount states and records sim ticks");

    ControlInput perTick[6]{};
    for (int t = 0; t < 6; ++t) perTick[t] = (t < 3) ? ControlInput{1, 0, 0, 0, 0.0f, 0.0f} : ControlInput{0, 0, 0, 0, 0.0f, 0.0f};
    PlayerSimState perTickOut[6]{};
    const int32_t nPer = tungsten_simulate_player_ticks(ctx, &start, perTick, 6, 0, 0, perTickOut);
    stats.assert_true(nPer == 6 && perTickOut[2].vz > 0.05f && perTickOut[5].vz < perTickOut[2].vz,
                      "tungsten_simulate_player_ticks honours per-tick input sequences");

    stats.assert_true(tungsten_simulate_player_ticks(nullptr, &start, &sprintFwd, 10, 1, 0, steps) == -1 &&
                      tungsten_simulate_player_ticks(ctx, &start, &sprintFwd, 0, 1, 0, steps) == -1 &&
                      tungsten_plan_evasion(ctx, nullptr, &idle, 1, 1, 1, 1.5f, &resOpen) == -1 &&
                      tungsten_query_projectiles(nullptr, summaries, nullptr, 4, 20) == 0,
                      "C ABI rejects null contexts/states and non-positive tick counts");

    // Empty scene clears projectiles: no threat after a header-only update
    std::vector<uint8_t> emptyBlob(sizeof(WorldSceneHeader), 0);
    tungsten_update_scene(ctx, emptyBlob.data(), static_cast<int32_t>(emptyBlob.size()));
    TungstenDodgeResultPod resEmpty{};
    stats.assert_true(tungsten_plan_evasion(ctx, &start, &idle, 1, 1, 1, 1.5f, &resEmpty) == 0 &&
                      tungsten_query_projectiles(ctx, summaries, nullptr, 4, 20) == 0,
                      "tungsten_update_scene with an empty scene clears projectile threats");

    // Review fixes: the local player's own pusher box (header selfEntityId) never pushes its own rollouts
    {
        std::vector<uint8_t> blob(sizeof(WorldSceneHeader) + sizeof(ScenePushEntity), 0);
        auto* h = reinterpret_cast<WorldSceneHeader*>(blob.data());
        h->borderMinX = -100.0; h->borderMaxX = 100.0; h->borderMinZ = -100.0; h->borderMaxZ = 100.0;
        h->pushEntityCount = 1;
        auto* pe = reinterpret_cast<ScenePushEntity*>(blob.data() + sizeof(WorldSceneHeader));
        *pe = {0.25f, 64.0f, 0.25f, 0.85f, 65.8f, 0.85f, 77, 0u}; // self box, offset +0.05 so it would push -X/-Z
        PlayerSimState still{};
        still.x = 0.5f; still.y = 64.0f; still.z = 0.5f; still.flags = PSF_ON_GROUND;
        still.speedAmp = -1; still.jumpBoostAmp = -1; still.levitationAmp = -1;
        ControlInput none{};
        PlayerSimState outA[4]{}, outB[4]{};
        h->selfEntityId = 0;
        tungsten_update_scene(ctx, blob.data(), static_cast<int32_t>(blob.size()));
        tungsten_simulate_player_ticks(ctx, &still, &none, 4, 1, 0, outA);
        h->selfEntityId = 77;
        tungsten_update_scene(ctx, blob.data(), static_cast<int32_t>(blob.size()));
        tungsten_simulate_player_ticks(ctx, &still, &none, 4, 1, 0, outB);
        stats.assert_true(std::abs(outA[3].x - 0.5f) > 1e-3f && std::abs(outB[3].x - 0.5f) < 1e-5f &&
                          std::abs(outB[3].z - 0.5f) < 1e-5f,
                          "Header selfEntityId stops the local player's own push box from pushing its rollouts");
    }

    // Review fixes: absurd-speed projectiles are ignored; fireballs accelerate; an exact hit has zero clearance
    {
        std::vector<uint8_t> blob(sizeof(WorldSceneHeader) + 2 * sizeof(SceneProjectile), 0);
        auto* h = reinterpret_cast<WorldSceneHeader*>(blob.data());
        h->borderMinX = -1000.0; h->borderMaxX = 1000.0; h->borderMinZ = -1000.0; h->borderMaxZ = 1000.0;
        h->projectileCount = 2;
        auto* pr = reinterpret_cast<SceneProjectile*>(blob.data() + sizeof(WorldSceneHeader));
        pr[0] = {0.5f, 70.0f, 0.5f, 0.0f, 0.0f, -500.0f, 0.05f, 0.99f, 0.6f, 0.3f, 1001, 1};
        pr[1] = {0.5f, 70.0f, 0.5f, 0.0f, 0.0f, 0.1f, 0.0f, 1.0f, 1.0f, 0.5f, 1002, 5};
        tungsten_update_scene(ctx, blob.data(), static_cast<int32_t>(blob.size()));
        TungstenProjectileSummaryPod sums[2]{};
        std::vector<float> path(2 * 21 * 3, 0.0f);
        const int32_t n = tungsten_query_projectiles(ctx, sums, path.data(), 2, 20);
        const float fireballZ20 = path[21 * 3 + 20 * 3 + 2];
        // Constant 0.1 b/t would reach z = 2.5; vanilla acceleration (v + 0.1*dir) * 0.95 converges to 1.9 b/t
        stats.assert_true(n == 2 && sums[0].stopTick == 0 && sums[1].stopTick == MAX_PROJECTILE_SIM_TICKS && fireballZ20 > 10.0f,
                          "Projectiles faster than 10 b/t are ignored and fireballs accelerate like AbstractHurtingProjectile");

        SceneViewPod pod{};
        PrecomputedProjectilePath straight{};
        straight.radius = 0.1f; straight.stopTick = 5;
        for (int t = 0; t <= MAX_PROJECTILE_SIM_TICKS; ++t) {
            straight.posXYZ[t * 3 + 0] = 0.5f; straight.posXYZ[t * 3 + 1] = 64.9f; straight.posXYZ[t * 3 + 2] = 3.0f - t;
        }
        pod.projectiles = &straight; pod.projectileCount = 1;
        // Tick 3 segment z 1 -> 0 passes straight through a body at z = 0.5
        stats.assert_true(pod.minProjectileClearance(0.5f, 64.0f, 0.5f, 3, 0.6f, 1.8f) == 0.0f &&
                          pod.minProjectileClearance(3.5f, 64.0f, 0.5f, 3, 0.6f, 1.8f) > 2.0f,
                          "minProjectileClearance is exactly 0 for a segment through the body and positive when clear");
    }

    tungsten_destroy_context(ctx);
}

static bool statesEqual(const frankenstein::tungsten::PlayerSimState* a, const frankenstein::tungsten::PlayerSimState* b, int n) {
    return std::memcmp(a, b, sizeof(frankenstein::tungsten::PlayerSimState) * static_cast<size_t>(n)) == 0;
}

static void testGroup23_PredictionBatch(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 23] Prediction Core: Batch Simulation, Overrides, Glide Boost ===\n";
    static_assert(sizeof(TungstenBatchJob) == 80, "TungstenBatchJob ABI");
    static_assert(sizeof(PlayerSimState) == 64, "PlayerSimState ABI");

    void* ctx = tungsten_create_context(-64, 384);
    if (ctx == nullptr) { stats.assert_true(false, "context"); return; }
    VoxelPhysicsProps table[3]{};
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].slipperiness = 0.6f; table[1].velMulXZ = 1.0f; table[1].velMulY = 1.0f;
    table[2].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[2].flags = VF_WATER; table[2].fluidLevel = 8;
    table[2].slipperiness = 0.6f; table[2].velMulXZ = 1.0f; table[2].velMulY = 1.0f;
    tungsten_set_archetypes(ctx, table, 3);
    for (int x = -8; x <= 8; ++x) for (int z = -8; z <= 8; ++z) tungsten_set_block(ctx, x, 63, z, 1);
    for (int x = 292; x <= 308; ++x) for (int z = -8; z <= 8; ++z) tungsten_set_block(ctx, x, 63, z, 1);
    for (int x = 3; x <= 5; ++x) for (int z = 3; z <= 5; ++z) tungsten_set_block(ctx, x, 64, z, 2);
    tungsten_set_block(ctx, 2, 64, -4, 1); // single full block for the step-height override

    auto mk = [](float x, float y, float z, float yaw) {
        PlayerSimState s{};
        s.x = x; s.y = y; s.z = z; s.yaw = yaw; s.flags = PSF_ON_GROUND;
        s.speedAmp = -1; s.jumpBoostAmp = -1; s.levitationAmp = -1;
        return s;
    };
    const ControlInput sprint{1, 0, CI_SPRINT, 0, 0.0f, 0.0f};
    const ControlInput sneakFwd{1, 0, CI_SNEAK, 0, 0.0f, 0.0f};
    const ControlInput walk{1, 0, 0, 0, 0.0f, 0.0f};
    const ControlInput idle{};

    // 1. Each batch job equals the matching single call bit-for-bit (incl. two jobs 300 blocks apart)
    {
        PlayerSimState starts[4] = {mk(0.5f, 64.0f, 0.5f, -90.0f), mk(6.5f, 64.0f, 6.5f, -90.0f),
                                    mk(4.5f, 64.0f, 4.5f, 0.0f), mk(300.5f, 64.0f, 0.5f, 0.0f)};
        ControlInput inputs[1 + 12 + 1 + 1];
        inputs[0] = sprint;
        for (int t = 0; t < 12; ++t) inputs[1 + t] = (t % 2 == 0) ? sneakFwd : walk;
        inputs[13] = idle;
        inputs[14] = sprint;
        TungstenBatchJob jobs[4]{};
        const int ticks[4] = {20, 12, 10, 20};
        const int inOff[4] = {0, 1, 13, 14};
        const int inCnt[4] = {1, 12, 1, 1};
        int out = 0;
        for (int j = 0; j < 4; ++j) {
            jobs[j].startIndex = j; jobs[j].model = 0; jobs[j].ticks = ticks[j];
            jobs[j].inputOffset = inOff[j]; jobs[j].inputCount = inCnt[j];
            jobs[j].outOffset = out; out += ticks[j];
        }
        std::vector<PlayerSimState> batchOut(static_cast<size_t>(out));
        const int32_t n = tungsten_simulate_batch(ctx, starts, 4, jobs, 4, inputs, 15, batchOut.data(), out);
        bool allEqual = (n == out);
        for (int j = 0; j < 4 && allEqual; ++j) {
            std::vector<PlayerSimState> single(static_cast<size_t>(ticks[j]));
            tungsten_simulate_player_ticks(ctx, &starts[j], &inputs[inOff[j]], ticks[j], inCnt[j] == 1 ? 1 : 0, 0, single.data());
            allEqual = statesEqual(single.data(), &batchOut[static_cast<size_t>(jobs[j].outOffset)], ticks[j]);
        }
        stats.assert_true(allEqual && batchOut[19].x > 4.0f && batchOut[61].z > 3.0f,
                          "Batch jobs equal single calls bit-for-bit, including two jobs 300 blocks apart");
    }

    // 2. Invalid arguments: -1 and nothing written
    {
        PlayerSimState start = mk(0.5f, 64.0f, 0.5f, 0.0f);
        PlayerSimState sentinel{};
        sentinel.x = 12345.0f;
        std::vector<PlayerSimState> outBuf(8, sentinel);
        auto run = [&](TungstenBatchJob j, int32_t startCount, int32_t inCap, int32_t outCap) {
            for (auto& s : outBuf) s = sentinel;
            const int32_t rc = tungsten_simulate_batch(ctx, &start, startCount, &j, 1, &walk, inCap, outBuf.data(), outCap);
            bool untouched = true;
            for (auto& s : outBuf) untouched = untouched && s.x == 12345.0f;
            return rc == -1 && untouched;
        };
        TungstenBatchJob ok{}; ok.ticks = 4; ok.inputCount = 1;
        TungstenBatchJob badOut = ok; badOut.outOffset = 6;
        TungstenBatchJob badStart = ok; badStart.startIndex = 1;
        TungstenBatchJob zeroTicks = ok; zeroTicks.ticks = 0;
        TungstenBatchJob tooMany = ok; tooMany.ticks = 1201;
        TungstenBatchJob badInput = ok; badInput.inputCount = 2;
        stats.assert_true(run(badOut, 1, 1, 8) && run(badStart, 1, 1, 8) && run(zeroTicks, 1, 1, 8) &&
                          run(tooMany, 1, 1, 8) && run(badInput, 1, 1, 8) &&
                          tungsten_simulate_batch(nullptr, &start, 1, &ok, 1, &walk, 1, outBuf.data(), 8) == -1,
                          "Invalid batch arguments return -1 and write nothing");
    }

    // 3. Overrides: jump impulse, step height, tick-0 velocity
    {
        PlayerSimState start = mk(0.5f, 64.0f, 0.5f, 0.0f);
        const ControlInput jumpIn{0, 0, CI_JUMP, 0, 0.0f, 0.0f};
        TungstenBatchJob j{}; j.ticks = 12; j.inputCount = 1;
        PlayerSimState outA[12]{}, outB[12]{};
        tungsten_simulate_batch(ctx, &start, 1, &j, 1, &jumpIn, 1, outA, 12);
        j.overrideFlags = OV_JUMP_IMPULSE; j.jumpImpulse = 0.2f;
        tungsten_simulate_batch(ctx, &start, 1, &j, 1, &jumpIn, 1, outB, 12);
        float apexA = 0.0f, apexB = 0.0f;
        for (int t = 0; t < 12; ++t) { apexA = std::max(apexA, outA[t].y - 64.0f); apexB = std::max(apexB, outB[t].y - 64.0f); }
        // Vanilla apex for a 0.2 impulse: 0.2 + 0.1176 + 0.0368 ... ~= 0.354 m (0.42 gives ~1.25 m)
        const bool jumpOk = apexA > 1.1f && apexB > 0.30f && apexB < 0.40f;

        // Block at (2,64,-4): walking +X from x=0.5 is blocked without, stepped onto with stepHeight 1.0
        PlayerSimState stepStart = mk(0.5f, 64.0f, -3.5f, -90.0f);
        TungstenBatchJob s{}; s.ticks = 20; s.inputCount = 1;
        PlayerSimState sA[20]{}, sB[20]{};
        tungsten_simulate_batch(ctx, &stepStart, 1, &s, 1, &walk, 1, sA, 20);
        s.overrideFlags = OV_STEP_HEIGHT; s.stepHeight = 1.0f;
        tungsten_simulate_batch(ctx, &stepStart, 1, &s, 1, &walk, 1, sB, 20);
        float maxYB = 0.0f;
        for (auto& st : sB) maxYB = std::max(maxYB, st.y);
        const bool stepOk = sA[19].x < 1.75f && maxYB >= 64.999f && sB[19].x > 2.5f;

        TungstenBatchJob v{}; v.ticks = 1; v.inputCount = 1;
        v.overrideFlags = OV_VELOCITY; v.velX = 0.5f; v.velY = 0.4f; v.velZ = 0.0f;
        PlayerSimState vOut[1]{};
        tungsten_simulate_batch(ctx, &start, 1, &v, 1, &idle, 1, vOut, 1);
        const bool velOk = vOut[0].x > start.x + 0.25f && vOut[0].y > 64.2f && vOut[0].vy < 0.4f;
        stats.assert_true(jumpOk && stepOk && velOk, "Jump impulse, step height and tick-0 velocity overrides apply");
    }

    // 4. Glide: a one-tick rocket boost persists for its full duration (boostTicks carried in PlayerSimState)
    {
        PlayerSimState g = mk(0.5f, 150.0f, 0.5f, 0.0f);
        g.flags = PSF_GLIDING; g.vz = 0.6f; g.pitch = 0.0f;
        ControlInput in[16]{};
        in[0].flags = CI_BOOST;
        TungstenBatchJob j{}; j.ticks = 16; j.inputCount = 16;
        PlayerSimState out[16]{};
        tungsten_simulate_batch(ctx, &g, 1, &j, 1, in, 16, out, 16);

        WorldMirror air(-64, 384);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        const WorldViewPod airPod = air.buildWindowPod(0, 150, 0, 2, handles, slabs);
        ElytraSimState es{};
        es.x = g.x; es.y = g.y; es.z = g.z; es.vx = g.vx; es.vy = g.vy; es.vz = g.vz; es.yaw = g.yaw; es.pitch = g.pitch;
        bool same = true;
        for (int t = 0; t < 16; ++t) {
            stepElytraTick(es, in[t], airPod, static_cast<float>(-64 - 64), nullptr);
            same = same && std::abs(es.z - out[t].z) < 1e-4f && std::abs(es.y - out[t].y) < 1e-4f;
        }
        const float sp1 = std::hypot(out[1].vx, out[1].vz);
        const float sp10 = std::hypot(out[10].vx, out[10].vz);
        stats.assert_true(same && sp10 > sp1 && out[10].boostTicks > 0,
                          "Glide rocket boost persists across ticks and equals stepElytraTick driven with the same boostTicks");
    }

    tungsten_destroy_context(ctx);
}

static void testGroup23_PredictionStateAndWorld(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 23b] Prediction Core: Hazard Bits, Support, Eye Height, Ballistic, World Version ===\n";

    WorldMirror wm(-64, 384);
    VoxelPhysicsProps t[5]{};
    t[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE); // stone
    t[1].slipperiness = 0.6f; t[1].velMulXZ = 1.0f; t[1].velMulY = 1.0f;
    t[2] = t[1]; t[2].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY); // cactus contact volume (vanilla damages
    t[2].flags = VF_CACTUS;                                                     // through the inset outline)
    t[3].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);      // lava
    t[3].flags = VF_LAVA | VF_HAZARD_LETHAL; t[3].fluidLevel = 8;
    t[3].slipperiness = 0.6f; t[3].velMulXZ = 1.0f; t[3].velMulY = 1.0f;
    t[4] = t[1]; t[4].flags = VF_MAGMA;                                // magma floor
    wm.setArchetypeTable(t, 5);
    for (int x = -6; x <= 6; ++x) for (int z = -6; z <= 6; ++z) wm.setBlock(x, 63, z, 1);
    wm.setBlock(2, 64, 0, 2);                                          // cactus east of the player
    wm.setBlock(-3, 64, 0, 3);                                         // lava west
    wm.setBlock(0, 63, 4, 4);                                          // magma under (0,4)
    std::vector<uint32_t> h; std::vector<const uint16_t*> sl;
    const WorldViewPod view = wm.buildWindowPod(0, 64, 0, 2, h, sl);
    // Resting players carry vanilla's resting velocity (gravity is applied after each move): vy = -0.0784
    auto mk = [](float x, float z, float yaw) {
        PlayerSimState s{}; s.x = x; s.y = 64.0f; s.z = z; s.yaw = yaw; s.flags = PSF_ON_GROUND; s.vy = -0.0784f;
        s.speedAmp = -1; s.jumpBoostAmp = -1; s.levitationAmp = -1; return s;
    };
    const ControlInput walk{1, 0, 0, 0, 0.0f, 0.0f};
    const ControlInput idle{};

    // 1. Hazard bits are this tick's contacts only
    {
        PlayerSimState s = mk(0.5f, 0.5f, -90.0f); // walk +X into the cactus
        bool sawCactus = false;
        for (int i = 0; i < 20; ++i) { stepPlayerTick(s, walk, view); sawCactus = sawCactus || (s.hazardBits & HZ_CACTUS) != 0u; }
        PlayerSimState away = s;
        away.x = 0.5f; away.vx = 0.0f; away.vz = 0.0f;
        stepPlayerTick(away, idle, view);
        PlayerSimState lava = mk(-2.5f, 0.5f, 0.0f);
        stepPlayerTick(lava, idle, view);
        PlayerSimState magma = mk(0.5f, 4.5f, 0.0f);
        stepPlayerTick(magma, idle, view);
        stats.assert_true(sawCactus && away.hazardBits == 0u && (lava.hazardBits & HZ_LAVA) != 0u &&
                          (magma.hazardBits & HZ_MAGMA) != 0u,
                          "Hazard bits report this tick's cactus / lava / magma contacts and clear afterwards");
    }

    // 2. Support flag and pose-aware eye height
    {
        PlayerSimState s = mk(0.5f, 0.5f, 0.0f);
        stepPlayerTick(s, idle, view);
        const bool standOk = (s.flags & PSF_SUPPORTED) != 0u && std::abs(s.eyeHeight - 1.62f) < 1e-4f;
        PlayerSimState sn = mk(0.5f, 0.5f, 0.0f);
        const ControlInput sneak{0, 0, CI_SNEAK, 0, 0.0f, 0.0f};
        for (int i = 0; i < 3; ++i) stepPlayerTick(sn, sneak, view);
        const bool sneakOk = std::abs(sn.eyeHeight - 1.27f) < 1e-4f;
        PlayerSimState air = mk(0.5f, 0.5f, 0.0f);
        air.y = 70.0f; air.flags = 0u;
        stepPlayerTick(air, idle, view);
        stats.assert_true(standOk && sneakOk && (air.flags & PSF_SUPPORTED) == 0u,
                          "PSF_SUPPORTED set on the floor and clear in the air; eye height follows pose");
    }

    // 3. BALLISTIC item: falls, lands on the floor, comes to rest; a thrown item slides and stops
    {
        PlayerSimState item{}; item.x = 0.5f; item.y = 70.0f; item.z = -3.5f;
        int restTick = -1;
        for (int i = 0; i < 60; ++i) {
            stepBallisticTick(item, view, 0.04f, 0.98f, 0.6f, 0.125f, 0.25f);
            if (restTick < 0 && std::abs(item.y - 64.0f) < 1e-3f && std::abs(item.vy) < 0.01f) restTick = i;
        }
        PlayerSimState thrown{}; thrown.x = 0.5f; thrown.y = 64.0f; thrown.z = -3.5f; thrown.vz = -0.3f; thrown.flags = PSF_ON_GROUND;
        for (int i = 0; i < 40; ++i) stepBallisticTick(thrown, view, 0.04f, 0.98f, 0.6f, 0.125f, 0.25f);
        stats.assert_true(restTick >= 0 && restTick <= 40 && std::abs(item.y - 64.0f) < 1e-3f &&
                          thrown.z < -3.6f && std::hypot(thrown.vx, thrown.vz) < 0.01f,
                          "BALLISTIC item lands and rests; a thrown item slides and stops");
    }

    // 4. World version ring
    {
        WorldMirror w2(-64, 384);
        w2.setArchetypeTable(t, 5);
        const uint64_t v0 = w2.editVersion();
        w2.setBlock(100, 64, 100, 1);
        const bool outside = !w2.changedSince(v0, 0, 60, 0, 10, 70, 10);
        const uint64_t v1 = w2.editVersion();
        w2.setBlock(5, 65, 5, 1);
        const bool inside = w2.changedSince(v1, 0, 60, 0, 10, 70, 10);
        const uint64_t v2 = w2.editVersion();
        for (int i = 0; i < 300; ++i) w2.setBlock(500 + i, 64, 500, 1);
        const bool overflow = w2.changedSince(v2, 0, 60, 0, 10, 70, 10);
        stats.assert_true(outside && inside && overflow && v1 > v0,
                          "World edit ring: edits outside the box do not count, inside do, ring overflow counts");
    }

    // 5. C ABI world version + layout round trip
    {
        void* ctx = tungsten_create_context(-64, 384);
        tungsten_set_archetypes(ctx, t, 5);
        const uint64_t v = tungsten_world_version(ctx);
        tungsten_set_block(ctx, 1, 64, 1, 1);
        const bool changed = tungsten_world_changed_since(ctx, v, 0, 60, 0, 4, 70, 4) == 1u;
        tungsten_destroy_context(ctx);
        PlayerSimState p{}; p.hazardBits = 0xABCDu; p.boostTicks = 7; p.eyeHeight = 1.27f;
        uint8_t raw[64]; std::memcpy(raw, &p, 64);
        uint16_t hb; float eh; std::memcpy(&hb, raw + 48, 2); std::memcpy(&eh, raw + 52, 4);
        stats.assert_true(changed && hb == 0xABCDu && raw[50] == 7 && eh == 1.27f,
                          "tungsten_world_changed_since and PlayerSimState byte layout 48/50/52");
    }
}

namespace hyptest {
using namespace frankenstein::tungsten;

// Uploads one tracked player per tick from a kernel-generated track and returns the hypothesis query.
struct TrackResult { int32_t count; ControlInput controls[6]; float weights[6]; uint8_t kinds[6]; };

inline SceneTrackedPlayer tracked(int32_t id, const PlayerSimState& s, const ControlInput& guess) {
    SceneTrackedPlayer p{};
    p.entityId = id; p.x = s.x; p.y = s.y; p.z = s.z; p.vx = s.vx; p.vy = s.vy; p.vz = s.vz;
    p.yaw = s.yaw; p.pitch = s.pitch; p.fallDistance = s.fallDistance; p.flags = s.flags;
    p.forward = guess.forward; p.strafe = guess.strafe; p.inputFlags = guess.flags; p.pose = s.pose;
    p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;
    return p;
}

inline void upload(void* ctx, const SceneTrackedPlayer& p) {
    std::vector<uint8_t> blob(sizeof(WorldSceneHeader) + sizeof(SceneTrackedPlayer), 0);
    auto* h = reinterpret_cast<WorldSceneHeader*>(blob.data());
    h->borderMinX = -1000.0; h->borderMaxX = 1000.0; h->borderMinZ = -1000.0; h->borderMaxZ = 1000.0;
    h->trackedPlayerCount = 1;
    std::memcpy(blob.data() + sizeof(WorldSceneHeader), &p, sizeof(SceneTrackedPlayer));
    tungsten_update_scene(ctx, blob.data(), static_cast<int32_t>(blob.size()));
}

// Generates `phases` (input, ticks) through the kernel, uploading each tick with the given guessed control.
inline TrackResult run(void* ctx, int32_t id, PlayerSimState s, const std::vector<std::pair<ControlInput, int>>& phases,
                       const ControlInput& guess, int32_t k) {
    upload(ctx, tracked(id, s, guess));
    for (const auto& ph : phases) {
        for (int t = 0; t < ph.second; ++t) {
            PlayerSimState next{};
            tungsten_simulate_player_ticks(ctx, &s, &ph.first, 1, 1, id, &next);
            s = next;
            upload(ctx, tracked(id, s, guess));
        }
    }
    TrackResult r{};
    PlayerSimState start{};
    int32_t ids[1] = {id};
    tungsten_query_hypotheses(ctx, ids, 1, k, &start, r.controls, r.weights, r.kinds, &r.count);
    return r;
}

inline int topKind(const TrackResult& r) {
    int best = 0;
    for (int i = 1; i < r.count; ++i) if (r.weights[i] > r.weights[best]) best = i; // ties keep the earlier (KEEP first)
    return r.count > 0 ? r.kinds[best] : -1;
}

inline float weightSum(const TrackResult& r) {
    float sum = 0.0f;
    for (int i = 0; i < r.count; ++i) sum += r.weights[i];
    return sum;
}
} // namespace hyptest

static void testGroup23_PredictionHypotheses(TestStats& stats) {
    using namespace frankenstein::tungsten;
    using namespace hyptest;
    std::cout << "\n=== [TEST GROUP 23c] Prediction Core: Tracked History & Weighted Hypotheses ===\n";
    void* ctx = tungsten_create_context(-64, 384);
    VoxelPhysicsProps table[2]{};
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].slipperiness = 0.6f; table[1].velMulXZ = 1.0f; table[1].velMulY = 1.0f;
    tungsten_set_archetypes(ctx, table, 2);
    for (int x = -40; x <= 40; ++x) for (int z = -40; z <= 40; ++z) tungsten_set_block(ctx, x, 63, z, 1);
    PlayerSimState s0{};
    s0.x = 0.5f; s0.y = 64.0f; s0.z = 0.5f; s0.yaw = 0.0f; s0.flags = PSF_ON_GROUND; s0.vy = -0.0784f;
    s0.speedAmp = -1; s0.jumpBoostAmp = -1; s0.levitationAmp = -1;
    const ControlInput sprint{1, 0, CI_SPRINT, 0, 0.0f, 0.0f};
    const ControlInput walk{1, 0, 0, 0, 0.0f, 0.0f};
    const ControlInput none{};
    const ControlInput left{0, -1, 0, 0, 0.0f, 0.0f};
    const ControlInput right{0, 1, 0, 0, 0.0f, 0.0f};
    const ControlInput walkJump{1, 0, CI_JUMP, 0, 0.0f, 0.0f};

    const TrackResult straight = run(ctx, 101, s0, {{sprint, 8}}, sprint, 6);
    const TrackResult stop = run(ctx, 102, s0, {{sprint, 6}, {none, 3}}, sprint, 6);
    const TrackResult reversal = run(ctx, 103, s0, {{left, 6}, {right, 3}}, left, 6);
    const TrackResult jump = run(ctx, 104, s0, {{walk, 6}, {walkJump, 1}, {walk, 2}}, walk, 6);
    stats.assert_true(topKind(straight) == HK_KEEP && topKind(stop) == HK_STOP &&
                      topKind(reversal) == HK_STRAFE_REVERSE && topKind(jump) == HK_JUMP,
                      "Top hypothesis: straight sprint KEEP, sudden stop STOP, strafe reversal STRAFE_REVERSE, jump JUMP");
    stats.assert_true(std::abs(weightSum(straight) - 1.0f) < 1e-5f && std::abs(weightSum(stop) - 1.0f) < 1e-5f &&
                      std::abs(weightSum(reversal) - 1.0f) < 1e-5f && std::abs(weightSum(jump) - 1.0f) < 1e-5f,
                      "Hypothesis weights are normalised");

    const TrackResult three = run(ctx, 105, s0, {{sprint, 6}, {none, 3}}, sprint, 3);
    stats.assert_true(three.count == 3 && three.kinds[0] == HK_KEEP && three.kinds[1] == HK_STOP &&
                      std::abs(weightSum(three) - 1.0f) < 1e-5f,
                      "k = 3 returns KEEP, STOP and the best other hypothesis");

    // Airborne guessed control already jumping: KEEP == JUMP merge into one entry
    const ControlInput airGuess{1, 0, CI_JUMP, 0, 0.0f, 0.0f};
    const TrackResult merged = run(ctx, 106, s0, {{walk, 5}}, airGuess, 6);
    int jumpEntries = 0;
    for (int i = 0; i < merged.count; ++i) if (merged.kinds[i] == HK_JUMP) ++jumpEntries;
    stats.assert_true(merged.count >= 1 && merged.kinds[0] == HK_KEEP && jumpEntries == 0,
                      "Identical hypothesis controls merge into the first survivor");

    // < 4 history entries -> normalised priors (KEEP 0.45 of the merged total)
    PlayerSimState fresh = s0; fresh.x = 20.5f;
    upload(ctx, tracked(107, fresh, walk));
    TrackResult early{};
    PlayerSimState st{};
    int32_t id107[1] = {107};
    tungsten_query_hypotheses(ctx, id107, 1, 6, &st, early.controls, early.weights, early.kinds, &early.count);
    float priorSum = 0.0f;
    for (int i = 0; i < early.count; ++i) priorSum += (early.kinds[i] == HK_KEEP) ? 0.45f : (early.kinds[i] == HK_STOP ? 0.15f : 0.10f);
    stats.assert_true(early.count >= 2 && std::abs(early.weights[0] - 0.45f / priorSum) < 1e-4f,
                      "Fewer than 4 history entries fall back to normalised priors");

    int32_t unknown[1] = {999};
    TrackResult none999{};
    tungsten_query_hypotheses(ctx, unknown, 1, 6, &st, none999.controls, none999.weights, none999.kinds, &none999.count);
    stats.assert_true(none999.count == 0 && tungsten_query_hypotheses(nullptr, unknown, 1, 6, &st, none999.controls,
                      none999.weights, none999.kinds, &none999.count) == -1,
                      "Unknown tracked id yields no hypotheses; null context returns -1");
    tungsten_destroy_context(ctx);
}

static void testGroup23_VanillaFidelityFixes(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 23d] Vanilla 26.2 Fidelity: Square-Movement Input & Fluid Surface Height ===\n";
    void* ctx = tungsten_create_context(-64, 384);
    VoxelPhysicsProps table[3]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;
    table[1] = table[0]; table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[2] = table[0]; table[2].flags = VF_WATER; table[2].fluidLevel = 8;
    tungsten_set_archetypes(ctx, table, 3);
    for (int x = -60; x <= 60; ++x) for (int z = -60; z <= 60; ++z) tungsten_set_block(ctx, x, 63, z, 1);

    PlayerSimState s0{};
    s0.x = 0.5f; s0.y = 64.0f; s0.z = 0.5f; s0.yaw = 0.0f; s0.flags = PSF_ON_GROUND; s0.vy = -0.0784f;
    s0.speedAmp = -1; s0.jumpBoostAmp = -1; s0.levitationAmp = -1;
    auto speedAfter = [&](const ControlInput& u, int ticks) {
        std::vector<PlayerSimState> out(ticks);
        tungsten_simulate_player_ticks(ctx, &s0, &u, ticks, 1, 0, out.data());
        const PlayerSimState& a = out[ticks - 2];
        const PlayerSimState& b = out[ticks - 1];
        return std::hypot(b.x - a.x, b.z - a.z);
    };
    // Vanilla: KeyboardInput normalises, modifyInput scales by 0.98, modifyInputSpeedForSquareMovement brings a
    // diagonal back to length min(0.98 * sqrt 2, 1) = 1.0 while a straight input stays at 0.98.
    const float straight = speedAfter(ControlInput{1, 0, 0, 0, 0.0f, 0.0f}, 40);
    const float diagonal = speedAfter(ControlInput{1, 1, 0, 0, 0.0f, 0.0f}, 40);
    stats.assert_true(std::abs(diagonal / straight - 1.0f / 0.98f) < 1e-3f,
                      "Diagonal walk reaches vanilla speed (1.0 / 0.98 of a straight walk)");
    // Sneaking: 0.98 * 0.3 = 0.294 per axis-normalised input; diagonal 0.294 * sqrt 2 (below the cap of 1)
    const float sneakStraight = speedAfter(ControlInput{1, 0, CI_SNEAK, 0, 0.0f, 0.0f}, 40);
    const float sneakDiagonal = speedAfter(ControlInput{1, 1, CI_SNEAK, 0, 0.0f, 0.0f}, 40);
    stats.assert_true(std::abs(sneakDiagonal / sneakStraight - std::sqrt(2.0f)) < 2e-3f,
                      "Sneaking diagonal is sqrt 2 times a sneaking straight walk (square-movement, uncapped)");

    // Fluid surface: a source block with air above is 8/9 high (FlowingFluid.getHeight), 1.0 with water above.
    tungsten_set_block(ctx, 20, 64, 20, 2);
    PlayerSimState w = s0;
    w.x = 20.5f; w.z = 20.5f; w.y = 64.95f; w.vy = 0.0f; w.flags = 0;
    PlayerSimState out{};
    const ControlInput idle{};
    tungsten_simulate_player_ticks(ctx, &w, &idle, 1, 1, 0, &out);
    const bool dryAbove = (out.flags & PSF_TOUCHING_WATER) == 0u;
    w.y = 64.80f;
    tungsten_simulate_player_ticks(ctx, &w, &idle, 1, 1, 0, &out);
    const bool wetBelow = (out.flags & PSF_TOUCHING_WATER) != 0u;
    stats.assert_true(dryAbove && wetBelow,
                      "Source block surface is at y + 8/9: feet at +0.95 are dry, feet at +0.80 touch water");

    // Eyes: in a 1-deep pool (air above) eyes at block y + 0.95 are not submerged; with water above they are.
    for (int y = 64; y <= 66; ++y) tungsten_set_block(ctx, 30, y, 30, 2);
    PlayerSimState e = s0;
    e.x = 30.5f; e.z = 30.5f; e.vy = 0.0f; e.flags = 0;
    e.y = 66.0f + 0.95f - 1.62f; // eyes at y 66.95, the top water block (air above, 8/9 high)
    tungsten_simulate_player_ticks(ctx, &e, &idle, 1, 1, 0, &out);
    const float eyeTop = out.y + 1.62f;
    const bool eyesDry = (out.flags & PSF_SUBMERGED_WATER) == 0u || eyeTop <= 66.0f + 8.0f / 9.0f;
    e.y = 65.0f + 0.95f - 1.62f; // eyes at y 65.95, a water block with water above (1.0 high)
    tungsten_simulate_player_ticks(ctx, &e, &idle, 1, 1, 0, &out);
    const bool eyesWet = (out.flags & PSF_SUBMERGED_WATER) != 0u;
    stats.assert_true(eyesDry && eyesWet,
                      "Eye submersion uses the same fluid height: 8/9 under air, 1.0 under the same fluid");
    tungsten_destroy_context(ctx);
}

namespace predbench {
using namespace frankenstein::tungsten;
using Clock = std::chrono::steady_clock;

struct Pct { double p50; double p99; double max; };

inline Pct percentiles(std::vector<double> v) {
    std::sort(v.begin(), v.end());
    auto at = [&](double q) {
        const size_t i = static_cast<size_t>(std::ceil(q * static_cast<double>(v.size()))) - 1u;
        return v[std::min(i, v.size() - 1u)];
    };
    return {at(0.50), at(0.99), v.back()};
}

template <class F> Pct timeRuns(int warmup, int runs, F&& f) {
    for (int i = 0; i < warmup; ++i) f();
    std::vector<double> ms;
    ms.reserve(static_cast<size_t>(runs));
    for (int i = 0; i < runs; ++i) {
        const auto t0 = Clock::now();
        f();
        ms.push_back(std::chrono::duration<double, std::milli>(Clock::now() - t0).count());
    }
    return percentiles(std::move(ms));
}

inline void report(const char* label, const Pct& p) {
    std::cout << "  " << std::left << std::setw(58) << label << std::right << std::fixed << std::setprecision(1)
              << " p50 " << std::setw(7) << p.p50 * 1000.0 << " us   p99 " << std::setw(7) << p.p99 * 1000.0
              << " us   max " << std::setw(7) << p.max * 1000.0 << " us\n";
}

constexpr int AREA_CHUNKS = 6; // chunks -6..5 on both axes (192 x 192 blocks)
constexpr int REMOTES = 32;
constexpr int MOBS = 30;

// Stone below y = 64, scattered 1-3 high pillars and slabs of water above it: terrain the rollouts collide with.
inline void fillSections(uint16_t* lowSec, uint16_t* topSec, int cx, int cz, std::mt19937& rng) {
    for (int i = 0; i < 4096; ++i) lowSec[i] = 1;
    std::fill(topSec, topSec + 4096, uint16_t{0});
    for (int n = 0; n < 6; ++n) {
        const int x = static_cast<int>(rng() % 16u), z = static_cast<int>(rng() % 16u), h = 1 + static_cast<int>(rng() % 3u);
        for (int y = 0; y < h; ++y) topSec[(y << 8) | (z << 4) | x] = 1;
    }
    if (((cx + cz) & 3) == 0) {
        for (int x = 2; x < 6; ++x) for (int z = 2; z < 6; ++z) topSec[(0 << 8) | (z << 4) | x] = 2;
    }
}

inline void buildWorld(void* ctx, WorldMirror* mirror) {
    VoxelPhysicsProps table[3]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;
    table[1] = table[0]; table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[2] = table[0]; table[2].flags = VF_WATER; table[2].fluidLevel = 8;
    if (ctx != nullptr) tungsten_set_archetypes(ctx, table, 3);
    if (mirror != nullptr) mirror->setArchetypeTable(table, 3);
    std::mt19937 rng(23);
    std::vector<uint16_t> low(4096), top(4096);
    for (int cx = -AREA_CHUNKS; cx < AREA_CHUNKS; ++cx) {
        for (int cz = -AREA_CHUNKS; cz < AREA_CHUNKS; ++cz) {
            fillSections(low.data(), top.data(), cx, cz, rng);
            // minY -64: section 7 holds y 48..63, section 8 y 64..79
            if (ctx != nullptr) {
                tungsten_put_section(ctx, cx, cz, 7, low.data());
                tungsten_put_section(ctx, cx, cz, 8, top.data());
            }
            if (mirror != nullptr) {
                mirror->putSection(cx, cz, 7, low.data());
                mirror->putSection(cx, cz, 8, top.data());
            }
        }
    }
}

inline PlayerSimState remoteState(int i, int tick) {
    PlayerSimState s{};
    const float yaw = static_cast<float>((i * 47) % 360) - 180.0f;
    const float rad = yaw * 0.017453292f;
    const float vx = -std::sin(rad) * 0.28f, vz = std::cos(rad) * 0.28f;
    s.x = -40.0f + static_cast<float>(i % 8) * 11.0f + 0.5f + vx * static_cast<float>(tick);
    s.z = -40.0f + static_cast<float>(i / 8) * 19.0f + 0.5f + vz * static_cast<float>(tick);
    s.y = 64.0f; s.vx = vx; s.vy = -0.0784f; s.vz = vz; s.yaw = yaw;
    s.flags = PSF_ON_GROUND | PSF_SPRINTING;
    s.speedAmp = -1; s.jumpBoostAmp = -1; s.levitationAmp = -1;
    return s;
}

// 32 tracked players, 30 mob pushers and 8 colliders, uploaded `ticks` times so every history ring is full.
inline void uploadScene(void* ctx, int ticks) {
    const size_t bytes = sizeof(WorldSceneHeader) + 8 * sizeof(SceneColliderBox) + MOBS * sizeof(ScenePushEntity) +
                         REMOTES * sizeof(SceneTrackedPlayer);
    std::vector<uint8_t> blob(bytes);
    for (int t = 0; t < ticks; ++t) {
        std::fill(blob.begin(), blob.end(), uint8_t{0});
        auto* h = reinterpret_cast<WorldSceneHeader*>(blob.data());
        h->borderMinX = -1000.0; h->borderMaxX = 1000.0; h->borderMinZ = -1000.0; h->borderMaxZ = 1000.0;
        h->colliderCount = 8; h->pushEntityCount = MOBS; h->trackedPlayerCount = REMOTES; h->selfEntityId = 1;
        uint8_t* cur = blob.data() + sizeof(WorldSceneHeader);
        for (int i = 0; i < 8; ++i) {
            SceneColliderBox b{};
            b.minX = -30.0f + static_cast<float>(i) * 8.0f; b.minY = 64.0f; b.minZ = 12.0f;
            b.maxX = b.minX + 1.4f; b.maxY = 64.6f; b.maxZ = 13.4f; b.entityId = 500 + i; b.flags = SCF_BOAT;
            std::memcpy(cur, &b, sizeof(b)); cur += sizeof(b);
        }
        for (int i = 0; i < MOBS; ++i) {
            ScenePushEntity p{};
            p.minX = -35.0f + static_cast<float>(i % 10) * 7.0f; p.minY = 64.0f; p.minZ = -20.0f + static_cast<float>(i / 10) * 15.0f;
            p.maxX = p.minX + 0.6f; p.maxY = 65.95f; p.maxZ = p.minZ + 0.6f; p.entityId = 600 + i;
            std::memcpy(cur, &p, sizeof(p)); cur += sizeof(p);
        }
        for (int i = 0; i < REMOTES; ++i) {
            const PlayerSimState s = remoteState(i, t);
            SceneTrackedPlayer p{};
            p.entityId = 100 + i; p.x = s.x; p.y = s.y; p.z = s.z; p.vx = s.vx; p.vy = s.vy; p.vz = s.vz;
            p.yaw = s.yaw; p.flags = s.flags; p.forward = 1; p.inputFlags = CI_SPRINT;
            p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;
            std::memcpy(cur, &p, sizeof(p)); cur += sizeof(p);
        }
        tungsten_update_scene(ctx, blob.data(), static_cast<int32_t>(blob.size()));
    }
}

// One synthetic worst tick (spec §8): every phase / query kind as its own native call, as the service issues them.
struct WorstTick {
    void* ctx;
    PlayerSimState local{};
    std::vector<PlayerSimState> remoteStarts;
    std::vector<ControlInput> inputs;
    std::vector<PlayerSimState> out;
    std::vector<TungstenBatchJob> jobs;
    PlayerSimState hypStarts[2]{};
    ControlInput hypControls[12]{};
    float hypWeights[12]{};
    uint8_t hypKinds[12]{};
    int32_t hypCounts[2]{};
    int64_t simulated{0};

    explicit WorstTick(void* c) : ctx(c), out(4096) {
        local.x = 0.5f; local.y = 64.0f; local.z = 0.5f; local.vy = -0.0784f; local.yaw = -90.0f;
        local.flags = PSF_ON_GROUND | PSF_SPRINTING; local.speedAmp = -1; local.jumpBoostAmp = -1; local.levitationAmp = -1;
        for (int i = 0; i < REMOTES; ++i) remoteStarts.push_back(remoteState(i, 10));
        inputs.resize(17);
        inputs[0] = ControlInput{1, 0, CI_SPRINT, 0, 0.0f, 0.0f};
        for (int i = 0; i < 16; ++i) {
            const int8_t fwd = static_cast<int8_t>((i % 3) - 1), str = static_cast<int8_t>(((i / 3) % 3) - 1);
            inputs[1 + static_cast<size_t>(i)] = ControlInput{fwd, str, static_cast<uint8_t>(i & 1 ? CI_JUMP : 0), 0, 0.0f, 0.0f};
        }
    }

    TungstenBatchJob job(int start, int ticks, int inOff, int ignore, int& outOff) {
        TungstenBatchJob j{};
        j.startIndex = start; j.model = 0; j.ticks = ticks; j.inputOffset = inOff; j.inputCount = 1;
        j.ignoreEntityId = ignore; j.outOffset = outOff; outOff += ticks;
        return j;
    }

    int64_t batch(const PlayerSimState* starts, int startCount, int inputCount) {
        const int32_t n = tungsten_simulate_batch(ctx, starts, startCount, jobs.data(), static_cast<int32_t>(jobs.size()),
                                                  inputs.data(), inputCount, out.data(), static_cast<int32_t>(out.size()));
        return n;
    }

    /** N remote 40-tick rollouts in one call. */
    int64_t remotes(int n) {
        jobs.clear();
        int o = 0;
        for (int i = 0; i < n; ++i) jobs.push_back(job(i, 40, 0, 100 + i, o));
        return batch(remoteStarts.data(), n, 1);
    }

    int64_t localPhase() {
        jobs.clear();
        int o = 0;
        jobs.push_back(job(0, 40, 0, 0, o));
        return batch(&local, 1, 1);
    }

    int64_t ensembles() {
        const int32_t ids[2] = {100, 101};
        tungsten_query_hypotheses(ctx, ids, 2, 6, hypStarts, hypControls, hypWeights, hypKinds, hypCounts);
        jobs.clear();
        int o = 0;
        std::vector<ControlInput> saved = inputs;
        inputs.resize(12);
        for (int e = 0; e < 2; ++e) {
            for (int h = 0; h < 6; ++h) {
                const int slot = e * 6 + h;
                inputs[static_cast<size_t>(slot)] = h < hypCounts[e] ? hypControls[slot] : hypControls[e * 6];
                jobs.push_back(job(e, 30, slot, ids[e], o));
            }
        }
        const int64_t n = batch(hypStarts, 2, 12);
        inputs = std::move(saved);
        return n;
    }

    int64_t candidates() {
        jobs.clear();
        int o = 0;
        for (int i = 0; i < 16; ++i) jobs.push_back(job(0, 10, 1 + i, 0, o));
        return batch(&local, 1, static_cast<int>(inputs.size()));
    }

    int64_t landing() {
        PlayerSimState fall = local;
        fall.y = 90.0f; fall.flags = 0; fall.vy = 0.0f;
        jobs.clear();
        int o = 0;
        jobs.push_back(job(0, 60, 0, 0, o));
        return tungsten_simulate_batch(ctx, &fall, 1, jobs.data(), 1, inputs.data(), 1, out.data(), static_cast<int32_t>(out.size()));
    }

    void run() {
        simulated = localPhase() + localPhase() + remotes(REMOTES) + ensembles() + candidates() + landing();
    }
};
} // namespace predbench

// Spec §8 budget: native-only synthetic worst tick (local 2 x 40, 32 remote x 40, 2 ensembles x 6 x 30,
// 16 candidates x 10, landing x 60) p99 <= 1.0 ms over 500 runs; plus pod-capture cost and batch scaling.
static void testGroup24_PredictionBenchmark(TestStats& stats) {
    using namespace frankenstein::tungsten;
    using namespace predbench;
    std::cout << "\n=== [TEST GROUP 24] Prediction Core Benchmark (spec §8, 500 runs) ===\n";
    void* ctx = tungsten_create_context(-64, 384);
    if (ctx == nullptr) { stats.assert_true(false, "context"); return; }
    buildWorld(ctx, nullptr);
    uploadScene(ctx, 12);
    WorstTick tick(ctx);
    constexpr int WARMUP = 50, RUNS = 500;

    {
        WorldMirror mirror(-64, 384);
        buildWorld(nullptr, &mirror);
        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        for (int r : {2, 3, 8}) {
            const Pct p = timeRuns(WARMUP, RUNS, [&] { (void)mirror.buildWindowPod(0, 64, 0, r, handles, slabs); });
            const std::string label = "pod capture: world window radius " + std::to_string(r) + " (" +
                                      std::to_string((2 * r + 1) * (2 * r + 1)) + " chunks)";
            report(label.c_str(), p);
        }
    }
    {
        int64_t n = 0;
        TungstenBatchJob j{};
        j.ticks = 1; j.inputCount = 1;
        PlayerSimState o{};
        const Pct p = timeRuns(WARMUP, RUNS, [&] {
            n += tungsten_simulate_batch(ctx, &tick.local, 1, &j, 1, tick.inputs.data(), 1, &o, 1);
        });
        report("pod capture: 1-tick batch call (scene pod + window r=2)", p);
    }
    for (int n : {1, 8, 32}) {
        const Pct p = timeRuns(WARMUP, RUNS, [&] { tick.remotes(n); });
        const std::string label = "batch N = " + std::to_string(n) + " remote x 40 ticks";
        report(label.c_str(), p);
    }
    report("  part: local phase x 40 (one call)", timeRuns(WARMUP, RUNS, [&] { tick.localPhase(); }));
    report("  part: 2 ensembles (hypotheses + 12 x 30)", timeRuns(WARMUP, RUNS, [&] { tick.ensembles(); }));
    report("  part: 16 candidates x 10", timeRuns(WARMUP, RUNS, [&] { tick.candidates(); }));
    report("  part: landing x 60", timeRuns(WARMUP, RUNS, [&] { tick.landing(); }));

    const Pct worst = timeRuns(WARMUP, RUNS, [&] { tick.run(); });
    report("synthetic worst tick (7 native calls)", worst);
    std::cout << "  simulated ticks per worst tick: " << tick.simulated << "\n";
    stats.assert_true(tick.simulated == 80 + 32 * 40 + 12 * 30 + 16 * 10 + 60 && tick.hypCounts[0] > 1,
                      "Worst tick simulates 1,940 ticks with real hypotheses");
#if defined(__APPLE__) && defined(__aarch64__)
    stats.assert_true(worst.p99 <= 1.0, "Synthetic worst tick p99 <= 1.0 ms (spec §8, Apple Silicon)");
#else
    // The §8 target is defined on Apple Silicon; cross builds run under Wine / Rosetta and only report.
    std::cout << "  (timing target asserted on Apple Silicon only; p99 here " << worst.p99 << " ms)\n";
#endif
    tungsten_destroy_context(ctx);
}

static void testGroup25_Wave1NativePhysicsFixes(TestStats& stats) {
    using namespace frankenstein::tungsten;
    std::cout << "\n=== [TEST GROUP 25] Wave 1 Native Physics & Metal Fixes ===\n";

    // Palette:
    // 0=AIR, 1=STONE, 2=WATER, 3=LAVA, 4=SLIME, 5=TRAPDOOR_OPEN, 6=TRAPDOOR_BOTTOM,
    // 7=SNOW_3LAYERS, 8=BOTTOM_SLAB, 9=BEDROCK
    VoxelPhysicsProps table[10]{};
    table[0].shapeType = static_cast<uint8_t>(VoxelShapeType::EMPTY);
    table[0].flags = VF_REPLACEABLE;
    table[0].slipperiness = 0.6f; table[0].velMulXZ = 1.0f; table[0].velMulY = 1.0f;

    table[1] = table[0];
    table[1].shapeType = static_cast<uint8_t>(VoxelShapeType::FULL_CUBE);
    table[1].flags = VF_CAN_PLACE_AGAINST;
    table[1].breakTicks = 15.0f;

    table[2] = table[0];
    table[2].flags = VF_WATER | VF_REPLACEABLE;
    table[2].fluidLevel = 8;

    table[3] = table[0];
    table[3].flags = VF_LAVA | VF_HAZARD_LETHAL | VF_REPLACEABLE;
    table[3].fluidLevel = 8;

    table[4] = table[1];
    table[4].flags = VF_CAN_PLACE_AGAINST | VF_SLIME;
    table[4].slipperiness = 0.8f;

    table[5] = table[0];
    table[5].shapeType = static_cast<uint8_t>(VoxelShapeType::TRAPDOOR_OPEN);
    table[5].shapeMeta = 0;
    table[5].flags = VF_NONE;
    table[5].breakTicks = 15.0f;

    table[6] = table[0];
    table[6].shapeType = static_cast<uint8_t>(VoxelShapeType::TRAPDOOR_BOTTOM);
    table[6].flags = VF_NONE;
    table[6].breakTicks = 15.0f;

    table[7] = table[0];
    table[7].shapeType = static_cast<uint8_t>(VoxelShapeType::SNOW_LAYER);
    table[7].shapeMeta = 3; // 3 layers -> collision height 0.25
    table[7].flags = VF_NONE;
    table[7].breakTicks = 4.0f;

    table[8] = table[0];
    table[8].shapeType = static_cast<uint8_t>(VoxelShapeType::BOTTOM_SLAB);
    table[8].flags = VF_NONE;
    table[8].breakTicks = 15.0f;

    table[9] = table[1];
    table[9].flags = VF_CAN_PLACE_AGAINST | VF_AVOID_BREAKING;
    table[9].breakTicks = INFINITY;

    DangerSnapshot noDanger;
    PlaceRefusalTable noRefusals;

    // 25.1 (C1): Ground MPPI 180-deg / large-angle reversal turns cleanly with zero moonwalking (CPU SIMD + Metal GPU)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        for (int x = -6; x <= 36; ++x)
            for (int z = -5; z <= 5; ++z)
                wm.setBlock(x, 63, z, 1);

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        const WorldViewPod pod = wm.buildWindowPod(15, 64, 0, 4, handles, slabs);
        TungstenComputeRouter router(4);

        const float corridor[6] = {0.5f, 64.0f, 0.5f, 30.5f, 64.0f, 0.5f};
        // Desired yaw toward +X is -90 deg. Test yawErr = 180, +179, -179, +150, -150 across H=16 (CPU) and H=20 (GPU)
        const float startYaws[5] = {90.0f, 91.0f, 89.0f, 120.0f, 60.0f};
        const uint32_t horizons[2] = {16u, 20u};
        int trialsPassed = 0;
        int totalMoonwalkTicks = 0;

        for (int hi = 0; hi < 2; ++hi) {
            for (int ti = 0; ti < 5; ++ti) {
                TungstenMppiController mppi;
                MppiConfig cfg{};
                cfg.mode = RolloutMode::PLAYER;
                cfg.numSamples = 256;
                cfg.horizonTicks = horizons[hi];
                cfg.lambda = 6.0f;
                cfg.yawNoiseDeg = 12.0f;
                cfg.pitchNoiseDeg = 0.0f;
                cfg.gcdStepDeg = 0.15f;
                cfg.minSafeY = 50.0f;
                cfg.allowGpu = (hi == 1); // H=16 on CPU SIMD, H=20 on Metal GPU!
                cfg.lockYaw = false;
                cfg.allowJump = (ti % 2 == 0);
                cfg.allowSprint = true;

                PlayerSimState p{};
                p.x = 0.5f; p.y = 64.0f; p.z = 0.5f;
                p.vy = -0.0784f;
                p.yaw = startYaws[ti];
                p.flags = PSF_ON_GROUND;
                p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;

                int moonwalkTicks = 0;
                int alignedTick = -1;
                float maxLatDrift = 0.0f;
                for (int tick = 0; tick < 120; ++tick) {
                    MppiStepOutput out{};
                    mppi.step(router, wm, noDanger, &p, corridor, 2, cfg, out, nullptr, 0);
                    if (out.optimalAction.forward < 0) ++moonwalkTicks;
                    stepPlayerTick(p, out.optimalAction, pod);
                    maxLatDrift = std::max(maxLatDrift, std::abs(p.z - 0.5f));
                    const float yawErr = std::abs(detail::wrapDegreesF(-90.0f - p.yaw));
                    if (alignedTick < 0 && yawErr < 25.0f) alignedTick = tick;
                    if (std::hypot(p.x - 30.5f, p.z - 0.5f) < 1.2f) break;
                }
                totalMoonwalkTicks += moonwalkTicks;
                if (moonwalkTicks == 0 && alignedTick >= 0 && alignedTick <= 12 &&
                    maxLatDrift < 1.5f && std::hypot(p.x - 30.5f, p.z - 0.5f) < 1.5f) {
                    ++trialsPassed;
                } else {
                    std::cerr << "     [DIAG C1] H=" << horizons[hi] << " yaw=" << startYaws[ti]
                              << " jump=" << cfg.allowJump << " moon=" << moonwalkTicks
                              << " align=" << alignedTick << " drift=" << maxLatDrift
                              << " endX=" << p.x << " endZ=" << p.z << " endYaw=" << p.yaw << "\n";
                }
            }
        }
        stats.assert_true(trialsPassed == 10 && totalMoonwalkTicks == 0,
                          "C1: Ground MPPI 180/179/150-deg reversals turn cleanly with 0 moonwalk ticks (10/10 trials, CPU & Metal)");

        // Medium-range 2.8m 180-deg reversal must also turn cleanly without freezing on Anchor 15
        {
            const float medCorridor[6] = {0.5f, 64.0f, 0.5f, 3.3f, 64.0f, 0.5f};
            TungstenMppiController mppi;
            MppiConfig cfg{};
            cfg.mode = RolloutMode::PLAYER;
            cfg.numSamples = 256;
            cfg.horizonTicks = 20;
            cfg.lambda = 5.0f;
            cfg.yawNoiseDeg = 12.0f;
            cfg.pitchNoiseDeg = 0.0f;
            cfg.gcdStepDeg = 0.15f;
            cfg.minSafeY = 50.0f;
            cfg.allowGpu = false;
            cfg.lockYaw = false;
            cfg.allowJump = false;
            cfg.allowSprint = true;

            PlayerSimState p{};
            p.x = 0.5f; p.y = 64.0f; p.z = 0.5f; p.vy = -0.0784f; p.yaw = 90.0f;
            p.flags = PSF_ON_GROUND; p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;
            int backTicks = 0;
            for (int tick = 0; tick < 35; ++tick) {
                MppiStepOutput out{};
                mppi.step(router, wm, noDanger, &p, medCorridor, 2, cfg, out, nullptr, 0);
                if (out.optimalAction.forward < 0) ++backTicks;
                stepPlayerTick(p, out.optimalAction, pod);
                if (std::hypot(p.x - 3.3f, p.z - 0.5f) < 0.35f) break;
            }
            stats.assert_true(backTicks == 0 && std::hypot(p.x - 3.3f, p.z - 0.5f) < 0.5f,
                              "C1: Medium-range 2.8m 180-deg turnaround reaches goal with 0 moonwalk ticks");
        }

        // lockYaw = true backward walk still works when facing away from goal
        {
            const float lockCorridor[6] = {0.5f, 64.0f, 0.5f, 10.5f, 64.0f, 0.5f};
            TungstenMppiController mppi;
            MppiConfig cfg{};
            cfg.mode = RolloutMode::PLAYER;
            cfg.numSamples = 256;
            cfg.horizonTicks = 16;
            cfg.lambda = 5.0f;
            cfg.yawNoiseDeg = 12.0f;
            cfg.gcdStepDeg = 0.15f;
            cfg.minSafeY = 50.0f;
            cfg.allowGpu = false;
            cfg.lockYaw = true;
            cfg.allowJump = false;
            cfg.allowSprint = true;

            PlayerSimState p{};
            p.x = 0.5f; p.y = 64.0f; p.z = 0.5f; p.vy = -0.0784f; p.yaw = 90.0f;
            p.flags = PSF_ON_GROUND; p.speedAmp = -1; p.jumpBoostAmp = -1; p.levitationAmp = -1;
            bool zeroYaw = true;
            for (int tick = 0; tick < 25; ++tick) {
                MppiStepOutput out{};
                mppi.step(router, wm, noDanger, &p, lockCorridor, 2, cfg, out, nullptr, 0);
                if (out.optimalAction.yawDelta != 0.0f) zeroYaw = false;
                stepPlayerTick(p, out.optimalAction, pod);
            }
            stats.assert_true(zeroYaw && p.x > 4.0f,
                              "C1: lockYaw=true preserves backward-walking strafe toward rear goal");
        }

        // wBackward Metal GPU vs CPU SIMD exact cost parity
        {
            constexpr uint32_t K = 256, H = 10; // 2560 ticks -> Metal GPU
            PlayerSimState initP{};
            initP.x = 0.5f; initP.y = 64.0f; initP.z = 0.5f; initP.vy = -0.0784f;
            initP.yaw = 90.0f; initP.flags = PSF_ON_GROUND;
            initP.speedAmp = -1; initP.jumpBoostAmp = -1; initP.levitationAmp = -1;
            std::vector<ControlInput> ctrls(K * H);
            for (uint32_t k = 0; k < K; ++k) {
                for (uint32_t t = 0; t < H; ++t) {
                    ctrls[k * H + t].forward = (k < K / 2) ? -1 : 1;
                }
            }
            TrajectoryRef ref{};
            ref.originX = 0; ref.originY = 64; ref.originZ = 0;
            ref.goalX = 0.5f; ref.goalY = 64.0f; ref.goalZ = 0.5f; ref.minSafeY = 50.0f;
            ref.wBackward = 16.0f;

            std::vector<float> cG(K), cS(K);
            BatchRolloutRequest reqG{};
            reqG.mode = RolloutMode::PLAYER; reqG.numRollouts = K; reqG.horizonTicks = H;
            reqG.singleInitialState = true; reqG.allowGpuDispatch = true;
            reqG.initialStates = &initP; reqG.controlSequences = ctrls.data(); reqG.outCosts = cG.data();
            BatchRolloutRequest reqS = reqG;
            reqS.allowGpuDispatch = false; reqS.outCosts = cS.data();
            router.evaluateBatch(wm, noDanger, ref, reqG);
            router.evaluateBatch(wm, noDanger, ref, reqS);
            float maxDiff = 0.0f;
            for (uint32_t k = 0; k < K; ++k) maxDiff = std::max(maxDiff, std::abs(cG[k] - cS[k]));
            stats.assert_true(maxDiff < 5e-2f && (cG[0] - cG[K - 1]) > 140.0f,
                              "C1: Metal GPU vs CPU SIMD wBackward cost parity");
        }
    }

    // 25.2 (H1): MacroPlanner refuses unexecutable 6-block dry cliff drop even with hasWaterBucket=true
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        for (int z = -2; z <= 2; ++z) {
            for (int x = -2; x <= 2; ++x) wm.setBlock(x, 69, z, 1); // high ledge (feet y=70)
            for (int x = 3; x <= 6; ++x) wm.setBlock(x, 63, z, 1);  // dry stone 6 blocks below (feet y=64)
        }
        MacroPlanSettings cfg{};
        cfg.allowBreak = false;
        cfg.allowPlace = false;
        cfg.allowParkour = false;
        cfg.hasWaterBucket = true;
        cfg.maxFallNoWater = 3;
        cfg.primaryTimeoutMs = 100.0f;
        cfg.failureTimeoutMs = 150.0f;

        MacroPlanResult dryCliff = planMacroRoute(wm, noDanger, noRefusals, 0, 70, 0, MacroGoal::exact(4, 64, 0), cfg);
        stats.assert_true(!dryCliff.reachedGoal,
                          "H1: MacroPlanner refuses unexecutable 6-block dry cliff drop even when hasWaterBucket=true");

        // Water pool landing still allowed
        wm.setBlock(3, 64, 0, 2); // water pool
        MacroPlanResult waterDrop = planMacroRoute(wm, noDanger, noRefusals, 0, 70, 0, MacroGoal::exact(4, 64, 0), cfg);
        stats.assert_true(waterDrop.reachedGoal,
                          "H1: MacroPlanner still allows 6-block drop into an existing VF_WATER pool");

        // Slime bounce landing still allowed
        wm.setBlock(3, 64, 0, 0);
        wm.setBlock(3, 63, 0, 4); // slime block
        MacroPlanResult slimeDrop = planMacroRoute(wm, noDanger, noRefusals, 0, 70, 0, MacroGoal::exact(4, 64, 0), cfg);
        stats.assert_true(slimeDrop.reachedGoal,
                          "H1: MacroPlanner still allows 6-block drop onto VF_SLIME");
    }

    // 25.3 (H2): RouteHazards::segmentLethal checks vertical steps (PillarUp & DigDownward)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        wm.setBlock(0, 63, 0, 1); // safe stone floor

        const bool safeUp = segmentLethal(wm, 0.5, 64.0, 0.5, 0.5, 65.0, 0.5, false);

        // Overhead lava at srcY + 2 = 66 (destY + 1)
        wm.setBlock(0, 66, 0, 3);
        const bool lavaOverhead = segmentLethal(wm, 0.5, 64.0, 0.5, 0.5, 65.0, 0.5, false);
        wm.setBlock(0, 66, 0, 0);

        // Dest feet lava at destY = 65
        wm.setBlock(0, 65, 0, 3);
        const bool lavaAtDest = segmentLethal(wm, 0.5, 64.0, 0.5, 0.5, 65.0, 0.5, false);
        wm.setBlock(0, 65, 0, 0);

        // DigDownward into lava beneath floor: stone at 63, lava at 62
        wm.setBlock(0, 62, 0, 3);
        const bool lavaUnderDig = segmentLethal(wm, 0.5, 64.0, 0.5, 0.5, 63.0, 0.5, false);

        stats.assert_true(!safeUp && lavaOverhead && lavaAtDest && lavaUnderDig,
                          "H2: RouteHazards::segmentLethal detects overhead, dest, and under-floor hazards on vertical steps");
    }

    // 25.4 (H3): MacroPlanner never expands into unloaded chunks (positive & negative chunk coords)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        // Load ONLY chunk (0, 0): x=0..15, z=0..15
        for (int x = 0; x <= 15; ++x)
            for (int z = 0; z <= 15; ++z)
                wm.setBlock(x, 63, z, 1);

        MacroPlanSettings cfg{};
        cfg.allowBreak = true;
        cfg.allowPlace = true;
        cfg.allowParkour = true;
        cfg.allowSprint = true;
        cfg.hasThrowaway = true;
        cfg.primaryTimeoutMs = 100.0f;
        cfg.failureTimeoutMs = 150.0f;

        MacroPlanResult east = planMacroRoute(wm, noDanger, noRefusals, 14, 64, 8, MacroGoal::exact(18, 64, 8), cfg);
        bool enteredEastUnloaded = false;
        for (const auto& wp : east.waypoints) {
            if ((wp.x >> 4) != 0 || (wp.z >> 4) != 0) enteredEastUnloaded = true;
        }
        MacroPlanResult west = planMacroRoute(wm, noDanger, noRefusals, 1, 64, 8, MacroGoal::exact(-2, 64, 8), cfg);
        bool enteredWestUnloaded = false;
        for (const auto& wp : west.waypoints) {
            if ((wp.x >> 4) != 0 || (wp.z >> 4) != 0) enteredWestUnloaded = true;
        }
        stats.assert_true(!east.reachedGoal && !enteredEastUnloaded && !west.reachedGoal && !enteredWestUnloaded,
                          "H3: MacroPlanner refuses to bridge or walk into unloaded chunks across +X and -X boundaries");
    }

    // 25.5 (H5 & M1): TRAPDOOR_OPEN passable & non-floor; TRAPDOOR_BOTTOM / thin SNOW_LAYER refused for +1Y ASCEND
    {
        stats.assert_true(!blocksBodyPassage(table[5]) && !canStandOnFloor(table[5]) && voxelCollisionHeight(table[5]) == 0.0f,
                          "H5: TRAPDOOR_OPEN is passable (blocksBodyPassage=false) and not standable floor");

        // Corridor with TRAPDOOR_OPEN at (2, 64, 0) walled in bedrock so planner must walk through open trapdoor
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        for (int x = 0; x <= 4; ++x) {
            wm.setBlock(x, 63, 0, 1);
            wm.setBlock(x, 64, -1, 9);
            wm.setBlock(x, 64, 1, 9);
            wm.setBlock(x, 65, -1, 9);
            wm.setBlock(x, 65, 1, 9);
            wm.setBlock(x, 66, 0, 9);
        }
        wm.setBlock(2, 64, 0, 5); // TRAPDOOR_OPEN
        MacroPlanSettings cfg{};
        cfg.allowBreak = false; cfg.allowPlace = false; cfg.allowParkour = false;
        cfg.primaryTimeoutMs = 100.0f; cfg.failureTimeoutMs = 150.0f;

        MacroPlanResult throughOpen = planMacroRoute(wm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(4, 64, 0), cfg);
        stats.assert_true(throughOpen.reachedGoal,
                          "H5: MacroPlanner routes cleanly through an open trapdoor without breaking");

        // M1: ASCEND (+1Y) refused onto TRAPDOOR_BOTTOM (0.1875) and 3-layer SNOW_LAYER (0.25), allowed onto BOTTOM_SLAB (0.5)
        WorldMirror ascWm(-64, 384);
        ascWm.setArchetypeTable(table, 10);
        for (int x = 0; x <= 3; ++x) ascWm.setBlock(x, 63, 0, 1);

        ascWm.setBlock(2, 64, 0, 6); // TRAPDOOR_BOTTOM
        MacroPlanResult ascTrap = planMacroRoute(ascWm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(2, 65, 0), cfg);

        ascWm.setBlock(2, 64, 0, 7); // 3-layer SNOW_LAYER
        MacroPlanResult ascSnow = planMacroRoute(ascWm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(2, 65, 0), cfg);

        ascWm.setBlock(2, 64, 0, 8); // BOTTOM_SLAB (0.5 >= 0.45)
        MacroPlanResult ascSlab = planMacroRoute(ascWm, noDanger, noRefusals, 0, 64, 0, MacroGoal::exact(2, 65, 0), cfg);

        stats.assert_true(!ascTrap.reachedGoal && !ascSnow.reachedGoal && ascSlab.reachedGoal,
                          "M1: ASCEND (+1Y) rejects TRAPDOOR_BOTTOM and 3-layer snow (<0.45) while allowing BOTTOM_SLAB (0.5)");
    }

    // 25.6 (H8a): Elytra treats VF_WATER as collision hazard & midpoint check catches 1-block water/lava curtains (CPU & Metal)
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        // 1-block water curtain at x=2, y=99..102, z=-2..2
        for (int y = 99; y <= 102; ++y)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(2, y, z, 2); // VF_WATER
        // 1-block lava curtain at x=2, y=99..102, z=6..10
        for (int y = 99; y <= 102; ++y)
            for (int z = 6; z <= 10; ++z)
                wm.setBlock(2, y, z, 3); // VF_LAVA

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        const WorldViewPod pod = wm.buildWindowPod(2, 100, 4, 2, handles, slabs);
        ControlInput level{};

        // Direct water entry
        ElytraSimState directW{};
        directW.x = 1.5f; directW.y = 100.5f; directW.z = 0.5f;
        directW.vx = 0.6f; directW.yaw = -90.0f; directW.pitch = 0.0f;
        stepElytraTick(directW, level, pod, 10.0f);

        // Fast tunnel through 1-block water curtain (1.2 -> ~2.8, midpoint ~2.0 inside x=2 water!)
        ElytraSimState fastW{};
        fastW.x = 1.2f; fastW.y = 100.5f; fastW.z = 0.5f;
        fastW.vx = 1.6f; fastW.yaw = -90.0f; fastW.pitch = 0.0f;
        stepElytraTick(fastW, level, pod, 10.0f);

        // Fast tunnel through 1-block lava curtain (z=8.5)
        ElytraSimState fastL{};
        fastL.x = 1.2f; fastL.y = 100.5f; fastL.z = 8.5f;
        fastL.vx = 1.6f; fastL.yaw = -90.0f; fastL.pitch = 0.0f;
        stepElytraTick(fastL, level, pod, 10.0f);

        stats.assert_true(directW.collided == 1u && fastW.collided == 1u && fastL.collided == 1u,
                          "H8a: stepElytraTick flags collided on VF_WATER and fast midpoint-tunneled water/lava curtains");

        // Metal GPU vs CPU SIMD parity on fast water/lava curtains
        TungstenComputeRouter router(4);
        constexpr uint32_t K = 256, H = 8; // 2048 ticks -> Metal GPU
        std::vector<ElytraSimState> inits(K);
        std::vector<ControlInput> ctrls(K * H);
        for (uint32_t k = 0; k < K; ++k) {
            ElytraSimState es{};
            es.x = 1.2f; es.y = 100.5f;
            es.z = (k % 3 == 0) ? 0.5f : ((k % 3 == 1) ? 8.5f : -6.5f); // water, lava, clear air
            es.vx = (k % 2 == 0) ? 1.6f : 0.6f;
            es.yaw = -90.0f; es.pitch = 0.0f;
            inits[k] = es;
        }
        TrajectoryRef ref{};
        ref.originX = 2; ref.originY = 100; ref.originZ = 4;
        ref.goalX = 20.0f; ref.goalY = 100.0f; ref.goalZ = 0.5f; ref.minSafeY = 10.0f;

        std::vector<float> cGpu(K), cSimd(K);
        std::vector<ElytraSimState> tGpu(K), tSimd(K);
        BatchRolloutRequest reqG{};
        reqG.mode = RolloutMode::ELYTRA; reqG.numRollouts = K; reqG.horizonTicks = H;
        reqG.singleInitialState = false; reqG.allowGpuDispatch = true;
        reqG.initialStates = inits.data(); reqG.controlSequences = ctrls.data();
        reqG.outCosts = cGpu.data(); reqG.outTerminalStates = tGpu.data();
        BatchRolloutRequest reqS = reqG;
        reqS.allowGpuDispatch = false; reqS.outCosts = cSimd.data(); reqS.outTerminalStates = tSimd.data();

        router.evaluateBatch(wm, noDanger, ref, reqG);
        router.evaluateBatch(wm, noDanger, ref, reqS);
        int mismatch = 0, waterLethal = 0;
        for (uint32_t k = 0; k < K; ++k) {
            bool lG = cGpu[k] >= 1e8f, lS = cSimd[k] >= 1e8f;
            if (lG != lS || tGpu[k].collided != tSimd[k].collided) ++mismatch;
            if ((k % 3 == 0) && lG) ++waterLethal;
        }
        stats.assert_true(mismatch == 0 && waterLethal > 0,
                          "H8a: Metal GPU vs CPU SIMD parity on Elytra water hazard & midpoint curtain collision");
    }

    // 25.7 (H8b): Metal GPU evalSceneProjM 3D swept segmentHitsBox parity on steep corner-grazing projectile
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        for (int x = -4; x <= 4; ++x)
            for (int z = -4; z <= 4; ++z)
                wm.setBlock(x, 63, z, 1);

        // Steep 45-deg projectile passing through (0.5, 65.85, 0.85) inside expanded player AABB,
        // while closest point to torso center (0.5, 64.9, 0.5) lies outside at z=1.15!
        std::vector<uint8_t> blob(sizeof(WorldSceneHeader) + sizeof(SceneProjectile), 0);
        auto* hdr = reinterpret_cast<WorldSceneHeader*>(blob.data());
        hdr->borderMinX = -100.0; hdr->borderMaxX = 100.0; hdr->borderMinZ = -100.0; hdr->borderMaxZ = 100.0;
        hdr->projectileCount = 1;
        auto* pr = reinterpret_cast<SceneProjectile*>(blob.data() + sizeof(WorldSceneHeader));
        *pr = {0.5f, 67.35f, -0.65f, 0.0f, -3.0f, 3.0f, 0.0f, 1.0f, 1.0f, 0.1f, 701, 1};
        SceneSnapshot scene;
        scene.rebuild(blob.data(), blob.size(), wm);

        TungstenComputeRouter router(4);
        constexpr uint32_t K = 256, H = 8; // 2048 ticks -> Metal GPU
        PlayerSimState initP{};
        initP.x = 0.5f; initP.y = 64.0f; initP.z = 0.5f; initP.vy = -0.0784f;
        initP.flags = PSF_ON_GROUND; initP.speedAmp = -1; initP.jumpBoostAmp = -1; initP.levitationAmp = -1;
        std::vector<ControlInput> ctrls(K * H); // idle
        TrajectoryRef ref{};
        ref.originX = 0; ref.originY = 64; ref.originZ = 0;
        ref.goalX = 0.5f; ref.goalY = 64.0f; ref.goalZ = 0.5f; ref.minSafeY = 0.0f;
        ref.wArrow = 2.0f;

        std::vector<float> cGpu(K), cSimd(K);
        BatchRolloutRequest reqG{};
        reqG.mode = RolloutMode::PLAYER; reqG.numRollouts = K; reqG.horizonTicks = H;
        reqG.singleInitialState = true; reqG.allowGpuDispatch = true;
        reqG.initialStates = &initP; reqG.controlSequences = ctrls.data(); reqG.outCosts = cGpu.data();
        BatchRolloutRequest reqS = reqG;
        reqS.allowGpuDispatch = false; reqS.outCosts = cSimd.data();

        router.evaluateBatch(wm, noDanger, ref, reqG, &scene);
        router.evaluateBatch(wm, noDanger, ref, reqS, &scene);
        stats.assert_true(cSimd[0] >= 900.0f && std::abs(cGpu[0] - cSimd[0]) < 1.0f,
                          "H8b: Metal GPU evalSceneProjM matches CPU segmentHitsBox 500-pt direct hit on corner-grazing projectile");
    }

    // 25.8 (H8c): Metal GPU stepPlayerM glide branch preserves boostTicks parity with CPU SIMD
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        wm.setBlock(0, 63, 0, 1);

        TungstenComputeRouter router(4);
        constexpr uint32_t K = 256, H = 12; // 3072 ticks -> Metal GPU
        PlayerSimState initG{};
        initG.x = 0.5f; initG.y = 150.0f; initG.z = 0.5f;
        initG.vz = 0.6f; initG.yaw = 0.0f; initG.pitch = 0.0f;
        initG.flags = PSF_GLIDING; initG.boostTicks = 15;
        initG.speedAmp = -1; initG.jumpBoostAmp = -1; initG.levitationAmp = -1;

        std::vector<ControlInput> ctrls(K * H);
        TrajectoryRef ref{};
        ref.originX = 0; ref.originY = 150; ref.originZ = 0;
        ref.goalX = 0.5f; ref.goalY = 150.0f; ref.goalZ = 30.5f; ref.minSafeY = 0.0f;

        std::vector<float> cGpu(K), cSimd(K);
        std::vector<PlayerSimState> tGpu(K), tSimd(K);
        BatchRolloutRequest reqG{};
        reqG.mode = RolloutMode::PLAYER; reqG.numRollouts = K; reqG.horizonTicks = H;
        reqG.singleInitialState = true; reqG.allowGpuDispatch = true;
        reqG.initialStates = &initG; reqG.controlSequences = ctrls.data();
        reqG.outCosts = cGpu.data(); reqG.outTerminalStates = tGpu.data();
        BatchRolloutRequest reqS = reqG;
        reqS.allowGpuDispatch = false; reqS.outCosts = cSimd.data(); reqS.outTerminalStates = tSimd.data();

        router.evaluateBatch(wm, noDanger, ref, reqG);
        router.evaluateBatch(wm, noDanger, ref, reqS);
        const float posDiff = std::sqrt(
            (tGpu[0].x - tSimd[0].x) * (tGpu[0].x - tSimd[0].x) +
            (tGpu[0].y - tSimd[0].y) * (tGpu[0].y - tSimd[0].y) +
            (tGpu[0].z - tSimd[0].z) * (tGpu[0].z - tSimd[0].z));
        stats.assert_true(posDiff < 1e-3f && tGpu[0].boostTicks == tSimd[0].boostTicks && tGpu[0].boostTicks == 3u,
                          "H8c: Metal GPU stepPlayerM glide branch preserves boostTicks and matches CPU trajectory");
    }

    // 25.9 (M4): WorldMirror recycles & compacts slabs under chunk churn so slabCount stays <= MAX_GPU_SLABS
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        std::vector<uint16_t> sec(4096, 1);

        // 1. Load 10 chunks x 16 sections = 160 sections (3 slabs), unload all -> 0 slabs
        for (int cx = 0; cx < 10; ++cx)
            for (int s = 0; s < 16; ++s)
                wm.putSection(cx, 0, s, sec.data());
        for (int cx = 0; cx < 10; ++cx) wm.unloadChunk(cx, 0);
        const size_t slabsAfterEmpty = wm.slabCount();

        // 2. Load 720 chunks x 24 sections = 17,280 sections (270 slabs > 256 old GPU limit!)
        for (int cx = 0; cx < 720; ++cx) {
            for (int s = 0; s < 24; ++s) {
                sec[0] = static_cast<uint16_t>((cx % 3) + 1); // distinct marker per chunk
                wm.putSection(cx, 0, s, sec.data());
            }
        }
        const size_t peakSlabs = wm.slabCount();
        // Verify Metal GPU ALREADY dispatches at 270 live slabs (> old 256 limit, <= 2048 MAX_GPU_SLABS)
        TungstenComputeRouter router(4);
        const uint64_t metalBeforePeak = router.telemetry().metalDispatches;
        PlayerSimState initP{};
        initP.x = 705.5f * 16.0f; initP.y = 64.0f; initP.z = 0.5f;
        initP.flags = PSF_ON_GROUND; initP.speedAmp = -1; initP.jumpBoostAmp = -1; initP.levitationAmp = -1;
        std::vector<ControlInput> ctrls(256 * 8);
        std::vector<float> costs(256);
        TrajectoryRef ref{};
        ref.originX = 705 * 16; ref.originY = 64; ref.originZ = 0;
        ref.goalX = 706.0f * 16.0f; ref.goalY = 64.0f; ref.goalZ = 0.5f;
        BatchRolloutRequest req{};
        req.mode = RolloutMode::PLAYER; req.numRollouts = 256; req.horizonTicks = 8;
        req.singleInitialState = true; req.allowGpuDispatch = true;
        req.initialStates = &initP; req.controlSequences = ctrls.data(); req.outCosts = costs.data();
        router.evaluateBatch(wm, noDanger, ref, req);
        const bool metalAtPeak = (router.telemetry().metalAvailable == 0u) ||
                                 (router.telemetry().metalDispatches > metalBeforePeak);

        // Unload first 700 chunks -> remaining 20 chunks (480 sections = 8 slabs) compact back down <= 256!
        for (int cx = 0; cx < 700; ++cx) wm.unloadChunk(cx, 0);
        const size_t slabsAfterUnload = wm.slabCount();

        bool dataIntact = true;
        for (int cx = 700; cx < 720; ++cx) {
            const uint16_t expect = static_cast<uint16_t>((cx % 3) + 1);
            if (wm.getArchetype(cx * 16, -64, 0) != expect || wm.getArchetype(cx * 16, 64, 0) != expect) {
                dataIntact = false;
            }
        }
        const uint64_t metalBeforeCompact = router.telemetry().metalDispatches;
        router.evaluateBatch(wm, noDanger, ref, req);
        const bool metalAfterCompact = (router.telemetry().metalAvailable == 0u) ||
                                       (router.telemetry().metalDispatches > metalBeforeCompact);

        stats.assert_true(slabsAfterEmpty == 0 && peakSlabs > 256u && peakSlabs <= MAX_GPU_SLABS &&
                          slabsAfterUnload <= 256u && dataIntact && metalAtPeak && metalAfterCompact,
                          "M4: Metal GPU dispatches past 256 live slabs (up to 2048) & WorldMirror compacts slabs cleanly on unload");
    }

    // 25.10 (L2): Intra-section Y offset uses (wy - minY) & 15 consistently across WorldMirror, WorldViewPod, and Metal GPU
    {
        WorldMirror wm(-8, 64); // minY = -8 (NOT a multiple of 16!)
        wm.setArchetypeTable(table, 10);
        std::vector<uint16_t> sec0(4096, 0);
        // Local y = 3 in section 0 -> world y = minY + 3 = -5! Fill entire ly=3 plane with STONE(1).
        for (int lz = 0; lz < 16; ++lz)
            for (int lx = 0; lx < 16; ++lx)
                sec0[(3 << 8) | (lz << 4) | lx] = 1;
        wm.putSection(0, 0, 0, sec0.data());

        std::vector<uint32_t> handles;
        std::vector<const uint16_t*> slabs;
        const WorldViewPod pod = wm.buildWindowPod(4, -4, 4, 1, handles, slabs);

        const bool cpuMatch = (wm.getArchetype(4, -5, 4) == 1u) && (wm.getArchetype(4, 3, 4) == 0u);
        const bool podMatch = (pod.getArchetypeWorld(4, -5, 4) == 1u) && (pod.getArchetypeWorld(4, 3, 4) == 0u);

        // Metal GPU parity: player standing on the y=-5 floor (feet at y=-4.0) stays grounded on both CPU and Metal!
        TungstenComputeRouter router(4);
        constexpr uint32_t K = 256, H = 8;
        PlayerSimState initP{};
        initP.x = 4.5f; initP.y = -4.0f; initP.z = 4.5f; initP.vy = -0.0784f;
        initP.flags = PSF_ON_GROUND; initP.speedAmp = -1; initP.jumpBoostAmp = -1; initP.levitationAmp = -1;
        std::vector<ControlInput> ctrls(K * H);
        TrajectoryRef ref{};
        ref.originX = 4; ref.originY = -4; ref.originZ = 4;
        ref.goalX = 4.5f; ref.goalY = -4.0f; ref.goalZ = 4.5f; ref.minSafeY = -8.0f;
        std::vector<float> cG(K), cS(K);
        std::vector<PlayerSimState> tG(K), tS(K);
        BatchRolloutRequest reqG{};
        reqG.mode = RolloutMode::PLAYER; reqG.numRollouts = K; reqG.horizonTicks = H;
        reqG.singleInitialState = true; reqG.allowGpuDispatch = true;
        reqG.initialStates = &initP; reqG.controlSequences = ctrls.data();
        reqG.outCosts = cG.data(); reqG.outTerminalStates = tG.data();
        BatchRolloutRequest reqS = reqG;
        reqS.allowGpuDispatch = false; reqS.outCosts = cS.data(); reqS.outTerminalStates = tS.data();
        router.evaluateBatch(wm, noDanger, ref, reqG);
        router.evaluateBatch(wm, noDanger, ref, reqS);
        const bool gpuGrounded = std::abs(tG[0].y - (-4.0f)) < 1e-3f && std::abs(tS[0].y - (-4.0f)) < 1e-3f;

        stats.assert_true(cpuMatch && podMatch && gpuGrounded,
                          "L2: Intra-section Y uses (wy - minY) & 15 across WorldMirror, WorldViewPod, and Metal GPU");
    }

    // 25.10 (Lava Chasm Bridge): MacroPlanner plans a flat sneak-backplace bridge across air above lava
    {
        WorldMirror wm(-64, 384);
        wm.setArchetypeTable(table, 10);
        for (int x = 0; x <= 12; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 60, z, 1); // solid basin floor
        for (int x = 0; x <= 2; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 63, z, 1); // start ledge
        for (int x = 3; x <= 7; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 61, z, 3); // lava 2 blocks below bridge deck!
        for (int x = 8; x <= 12; ++x)
            for (int z = -2; z <= 2; ++z)
                wm.setBlock(x, 63, z, 1); // landing ledge

        MacroPlanSettings cfg{};
        cfg.allowPlace = true;
        cfg.hasThrowaway = true;
        cfg.throwawayBudget = 32;
        cfg.allowParkour = false;
        cfg.primaryTimeoutMs = 150.0f;
        cfg.failureTimeoutMs = 200.0f;
        MacroPlanResult res = planMacroRoute(wm, noDanger, noRefusals, 1, 64, 0, MacroGoal::exact(10, 64, 0), cfg);
        int bridgePlacements = 0;
        bool stayedFlat = res.reachedGoal;
        for (const auto& wp : res.waypoints) {
            if (wp.y != 64) stayedFlat = false;
            if (wp.toPlaceCount > 0) ++bridgePlacements;
        }
        stats.assert_true(stayedFlat && bridgePlacements == 5,
                          "BridgeOverLava: MacroPlanner plans 5-block flat sneak-backplace bridge across air above lava");
    }
}

int main() {
    std::cout << "=================================================================\n";
    std::cout << " Frankenstein / MeteorBounce Native C++ Hotpoint Full Test Suite\n";
    std::cout << "=================================================================\n";

    TestStats stats;

    testVectorMath(stats);
    testRayAABBIntersection(stats);
    testHotpointGenerationModes(stats);
    testObstacleOcclusionAndTactics(stats);
    testRangeAndFOVFiltering(stats);
    testCAbiBridgeFunction(stats);
    testDearImGuiMemoryHud(stats);
    testGroup8_NativePerformanceHud(stats);
    testGroup9_SIMDProjectionAndHumanRotation(stats);
    testGroup10_BaritoneSectionPacking(stats);
    testGroup11_BaritoneSectionScan(stats);
    testGroup12_ElytraChunkStore(stats);
    testGroup12b_ElytraChunkWrites(stats);
    testGroup13_ElytraRaycast(stats);
    testGroup14_ElytraPathfinding(stats);
    testGroup14b_ElytraGoalRetarget(stats);
    testGroup15_ElytraBaritoneConditions(stats);
    testTungstenWorldAndDanger(stats);
    testTungstenPhysicsKernels(stats);
    testTungstenMacroPlanner(stats);
    testGroup18b_MacroPlannerBaritoneParity(stats);
    testComputeRouterParityAndTrajectoryPlanner(stats);
    testTungstenMppiAndBridge(stats);
    testGroup21_TungstenWorldSceneAndFlags(stats);
    testGroup22_TungstenForwardTickAndEvasionCAbi(stats);
    testGroup23_PredictionBatch(stats);
    testGroup23_PredictionStateAndWorld(stats);
    testGroup23_PredictionHypotheses(stats);
    testGroup23_VanillaFidelityFixes(stats);
    testGroup24_PredictionBenchmark(stats);
    testGroup25_Wave1NativePhysicsFixes(stats);

    std::cout << "\n=================================================================\n";
    std::cout << " TEST RESULTS SUMMARY: " << stats.passed << " PASSED, " << stats.failed << " FAILED\n";
    std::cout << "=================================================================\n";

    if (stats.failed == 0) {
        runComparativePerformanceBenchmark();
        runBaritonePackingBenchmark();
        runElytraBenchmark();
    }

    return stats.failed == 0 ? 0 : 1;
}
