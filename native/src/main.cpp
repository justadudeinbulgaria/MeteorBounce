#include <iostream>
#include <iomanip>
#include <chrono>
#include <vector>
#include "../include/math/Vec3.hpp"
#include "../include/math/Rotation.hpp"
#include "../include/math/AABB.hpp"
#include "../include/math/Ray.hpp"
#include "../include/hotpoint/HotpointType.hpp"
#include "../include/hotpoint/Hotpoint.hpp"
#include "../include/hotpoint/HotpointGenerator.hpp"
#include "../include/hotpoint/HotpointSolver.hpp"
#include "../include/bridge/NativeHotpointBridge.hpp"

using namespace frankenstein::math;
using namespace frankenstein::hotpoint;

void printBanner() {
    std::cout << "=================================================================\n";
    std::cout << "  Frankenstein / MeteorBounce Native C++ Hotpoint Engine\n";
    std::cout << "  High-Performance SIMD Aim Targets, Hitboxes & Solver\n";
    std::cout << "=================================================================\n\n";
}

void testHotpointGeneration() {
    std::cout << "[1] Testing Anatomical Hotpoint Generation:\n";

    // Minecraft player bounding box (0.6 x 1.8 x 0.6) located at (10, 64, 10)
    AABB playerBox{9.7, 64.0, 9.7, 10.3, 65.8, 10.3};
    Vec3 observerEyes{10.0, 65.62, 7.0}; // 3 blocks South-North away

    HotpointGenerator generator;
    auto hotpoints = generator.generate(playerBox, observerEyes, 1.62, Vec3::ZERO, 0.0, GeneratorMode::STANDARD);

    std::cout << "  Target Bounding Box: " << playerBox.toString() << "\n";
    std::cout << "  Observer Position  : " << observerEyes.toString() << "\n";
    std::cout << "  Generated " << hotpoints.size() << " anatomical hotpoints:\n";

    for (const auto& hp : hotpoints) {
        std::cout << "   - " << std::left << std::setw(16) << getHotpointTypeName(hp.type)
                  << " Pos: " << std::setw(30) << hp.position.toString()
                  << " Weight: " << std::fixed << std::setprecision(2) << hp.weight
                  << " RelOffset: " << hp.relativeOffset.toString() << "\n";
    }
    std::cout << "\n";
}

void testOcclusionAndSolving() {
    std::cout << "[2] Testing Raycast Occlusion & Tactical Hotpoint Solving:\n";

    Vec3 eyesPos{0.0, 65.62, 0.0};
    Rotation currentRot{0.0f, 0.0f}; // Looking North

    // Target is behind a partial cover wall (e.g. cobblestone block covering lower body)
    AABB targetBox{-0.3, 64.0, 4.0, 0.3, 65.8, 4.6}; // Standing 4.3 blocks forward
    
    // Wall covering feet and pelvis (Y: 64.0 -> 65.0) at Z: 2.0
    std::vector<AABB> obstacles = {
        AABB{-1.0, 64.0, 1.8, 1.0, 65.0, 2.2} // Wall block
    };

    std::cout << "  Player Eyes: " << eyesPos.toString() << ", Current Aim: " << currentRot.toString() << "\n";
    std::cout << "  Target Box : " << targetBox.toString() << "\n";
    std::cout << "  Obstacle   : " << obstacles[0].toString() << " (Covering lower body)\n\n";

    // Test across strategies
    std::vector<std::pair<std::string, TargetStrategy>> strategies = {
        {"Least Rotation Delta", TargetStrategy::LEAST_ROTATION_DELTA},
        {"Maximum Damage Weight (Head/Chest)", TargetStrategy::MAX_DAMAGE_WEIGHT},
        {"Nearest Distance", TargetStrategy::NEAREST_DISTANCE},
        {"Hybrid Tactical", TargetStrategy::HYBRID_TACTICAL}
    };

    for (const auto& [name, strat] : strategies) {
        SolverConfig config;
        config.maxRange = 6.0;
        config.strategy = strat;
        config.generatorMode = GeneratorMode::STANDARD;
        config.throughWallsAllowed = false;

        HotpointSolver solver(config);
        SolvedHotpointResult res = solver.solveTarget(eyesPos, currentRot, targetBox, Vec3::ZERO, 1.62, obstacles);

        std::cout << "  [*] Strategy [" << name << "]:\n";
        if (res.hasTarget) {
            std::cout << "      -> Picked Hotpoint  : " << getHotpointTypeName(res.selectedHotpoint.type) << "\n";
            std::cout << "      -> World Coordinates: " << res.selectedHotpoint.position.toString() << "\n";
            std::cout << "      -> Target Aim Angles: Yaw=" << res.targetRotation.yaw 
                      << " deg, Pitch=" << res.targetRotation.pitch << " deg\n";
            std::cout << "      -> Angular Delta    : " << res.rotationDelta.deltaLengthTo(Rotation(0,0)) << " deg\n";
            std::cout << "      -> Visible / LoS    : " << (res.isVisible ? "YES (Unobstructed)" : "NO (Blocked)") << "\n";
            std::cout << "      -> Distance         : " << res.targetDistance << " blocks\n";
        } else {
            std::cout << "      -> No target found within range / constraints.\n";
        }
        std::cout << "\n";
    }
}

void testNativeCBridge() {
    std::cout << "[3] Testing C-ABI Bridge Function (solve_hotpoint_native):\n";

    NativeSolverParams params{};
    params.playerX = 100.0;
    params.playerY = 66.0;
    params.playerZ = 100.0;
    params.playerYaw = 45.0f;
    params.playerPitch = 0.0f;

    params.targetMinX = 103.0;
    params.targetMinY = 65.0;
    params.targetMinZ = 103.0;
    params.targetMaxX = 103.6;
    params.targetMaxY = 66.8;
    params.targetMaxZ = 103.6;
    params.targetVelX = 0.1;
    params.targetVelY = 0.0;
    params.targetVelZ = 0.05;
    params.targetEyeHeight = 1.62;

    params.maxRange = 6.0;
    params.maxWallRange = 3.0;
    params.maxFov = 180.0f;
    params.strategy = 3; // Hybrid Tactical
    params.generatorMode = 1; // Standard
    params.throughWalls = 0;
    params.gcdSensitivity = 0.15f;
    params.predictionTicks = 1.0;

    NativeSolverOutput output{};
    int32_t status = solve_hotpoint_native(&params, nullptr, 0, &output);

    std::cout << "  Bridge invocation status: " << (status ? "SUCCESS" : "NO_TARGET") << "\n";
    if (status) {
        std::cout << "  - Target Point: (" << output.targetX << ", " << output.targetY << ", " << output.targetZ << ")\n";
        std::cout << "  - Aim Rotation: Yaw=" << output.aimYaw << ", Pitch=" << output.aimPitch << "\n";
        std::cout << "  - Hotpoint Type ID: " << output.hotpointType << "\n";
        std::cout << "  - Distance: " << output.distance << "m, LoS Visible: " << (output.isVisible ? "YES" : "NO") << "\n";
    }
    std::cout << "\n";
}

void runBenchmark() {
    std::cout << "[4] Running Native Benchmark (100,000 Hotpoint Solve Iterations):\n";

    Vec3 eyesPos{0.0, 65.62, 0.0};
    Rotation currentRot{15.0f, -5.0f};
    AABB targetBox{2.0, 64.0, 3.5, 2.6, 65.8, 4.1};
    Vec3 targetVel{0.05, 0.0, -0.02};

    std::vector<AABB> obstacles = {
        AABB{1.5, 64.0, 2.0, 1.9, 66.0, 2.5},
        AABB{0.0, 63.0, 0.0, 10.0, 64.0, 10.0}
    };

    SolverConfig config;
    config.maxRange = 8.0;
    config.strategy = TargetStrategy::HYBRID_TACTICAL;
    config.generatorMode = GeneratorMode::AGGRESSIVE; // 28+ points per iteration
    config.predictionTicks = 2.0;

    HotpointSolver solver(config);

    constexpr int ITERATIONS = 100000;
    auto start = std::chrono::high_resolution_clock::now();

    int solvedCount = 0;
    for (int i = 0; i < ITERATIONS; ++i) {
        SolvedHotpointResult res = solver.solveTarget(eyesPos, currentRot, targetBox, targetVel, 1.62, obstacles);
        if (res.hasTarget) solvedCount++;
    }

    auto end = std::chrono::high_resolution_clock::now();
    auto durationUs = std::chrono::duration_cast<std::chrono::microseconds>(end - start).count();
    double totalMs = durationUs / 1000.0;
    double usPerSolve = static_cast<double>(durationUs) / ITERATIONS;
    double solvesPerSec = (ITERATIONS / totalMs) * 1000.0;

    std::cout << "  -> Solved " << solvedCount << " / " << ITERATIONS << " queries in " << totalMs << " ms\n";
    std::cout << "  -> Average latency: \033[92m" << usPerSolve << " microseconds\033[0m per 28-point query\n";
    std::cout << "  -> Throughput     : \033[92m" << static_cast<int>(solvesPerSec) << " queries/sec\033[0m\n";
    std::cout << "=================================================================\n";
}

int main() {
    printBanner();
    testHotpointGeneration();
    testOcclusionAndSolving();
    testNativeCBridge();
    runBenchmark();
    return 0;
}
