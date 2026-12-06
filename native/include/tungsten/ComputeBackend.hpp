#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include "DangerSnapshot.hpp"
#include "SceneSnapshot.hpp"
#include "PhysicsKernels.hpp"
#include <cstdint>
#include <vector>
#include <atomic>
#include <memory>
#include <cmath>
#include <algorithm>

namespace frankenstein::tungsten {

constexpr float LETHAL_ROLLOUT_COST = 1.0e9f;
constexpr uint32_t GPU_DISPATCH_MIN_TICKS = 2048u;
constexpr uint32_t MAX_REF_POLYLINE_POINTS = 64u;
constexpr uint32_t MAX_GPU_SLABS = 2048u;

struct TrajectoryRef {
    int32_t originX{0};
    int32_t originY{64};
    int32_t originZ{0};
    int32_t chunkRadius{4};
    float goalX{0.0f};
    float goalY{64.0f};
    float goalZ{0.0f};
    float minSafeY{-64.0f};

    float wTrack{1.5f};
    float wProgress{2.0f};
    float wDanger{6.0f};
    float wArrow{1.0f};
    float wControl{0.005f};
    float wTerminal{8.0f};
    float wBackward{0.0f};
    uint32_t settleTicks{0}; // coasting ticks appended to verify safe landing support (ProjectileDodge.java:78)

    uint32_t refCount{0};
    float refXYZ[MAX_REF_POLYLINE_POINTS][4]{}; // [i] = {x, y, z, cumulativeArcLen}
};

struct BatchRolloutRequest {
    RolloutMode mode{RolloutMode::PLAYER};
    uint32_t numRollouts{0};
    uint32_t horizonTicks{0};
    bool singleInitialState{true}; // true: initialStates points to 1 state shared by all K; false: array of K states
    bool allowGpuDispatch{true};
    const void* initialStates{nullptr};
    const ControlInput* controlSequences{nullptr}; // length = numRollouts * horizonTicks
    float* outCosts{nullptr};                      // length = numRollouts
    void* outTerminalStates{nullptr};              // length = numRollouts (optional if nullptr)
    float* outSampledPathsXYZ{nullptr};            // optional: [maxExportedPaths * horizonTicks * 3]
    uint32_t maxExportedPaths{0};
};

// Shared polyline distance helper (returns squared perpendicular distance and writes progress arc-length)
inline float computeRibbonTrackSq(
    const TrajectoryRef& ref,
    float x, float y, float z,
    float& outArcProgress
) noexcept {
    if (ref.refCount < 2) {
        const float dx = ref.goalX - x;
        const float dy = ref.goalY - y;
        const float dz = ref.goalZ - z;
        outArcProgress = -std::sqrt(dx * dx + dy * dy + dz * dz);
        return 0.0f;
    }
    float bestDistSq = 1.0e12f;
    float bestArc = 0.0f;
    const uint32_t n = std::min(ref.refCount, MAX_REF_POLYLINE_POINTS);
    for (uint32_t i = 0; i + 1 < n; ++i) {
        const float ax = ref.refXYZ[i][0], ay = ref.refXYZ[i][1], az = ref.refXYZ[i][2];
        const float bx = ref.refXYZ[i + 1][0], by = ref.refXYZ[i + 1][1], bz = ref.refXYZ[i + 1][2];
        const float abx = bx - ax, aby = by - ay, abz = bz - az;
        const float lenSq = abx * abx + aby * aby + abz * abz;
        float t = 0.0f;
        if (lenSq > 1e-6f) {
            t = std::clamp(((x - ax) * abx + (y - ay) * aby + (z - az) * abz) / lenSq, 0.0f, 1.0f);
        }
        const float px = ax + abx * t;
        const float py = ay + aby * t;
        const float pz = az + abz * t;
        const float dSq = (x - px) * (x - px) + 0.5f * (y - py) * (y - py) + (z - pz) * (z - pz);
        if (dSq < bestDistSq) {
            bestDistSq = dSq;
            bestArc = ref.refXYZ[i][3] + t * (ref.refXYZ[i + 1][3] - ref.refXYZ[i][3]);
        }
    }
    outArcProgress = bestArc;
    return bestDistSq;
}

class TungstenSimdBackend {
public:
    explicit TungstenSimdBackend(uint32_t workerThreads = 0);
    ~TungstenSimdBackend();

    bool evaluateBatch(
        const WorldViewPod& worldPod,
        const DangerPod& dangerPod,
        const TrajectoryRef& ref,
        const BatchRolloutRequest& req,
        const SceneViewPod* scenePod = nullptr,
        int32_t ignoreEntityId = 0
    );

private:
    struct PoolImpl;
    std::unique_ptr<PoolImpl> pool_;
};

class TungstenMetalBackend {
public:
    TungstenMetalBackend();
    ~TungstenMetalBackend();

    bool isAvailable() const noexcept;

    bool evaluateBatch(
        const WorldMirror& world,
        const WorldViewPod& worldPod,
        const DangerPod& dangerPod,
        const TrajectoryRef& ref,
        const BatchRolloutRequest& req,
        const SceneViewPod* scenePod = nullptr,
        int32_t ignoreEntityId = 0
    );

private:
    struct MetalImpl;
    std::unique_ptr<MetalImpl> impl_;
};

class TungstenComputeRouter {
public:
    explicit TungstenComputeRouter(uint32_t simdThreads = 0);
    ~TungstenComputeRouter();

    bool evaluateBatch(
        const WorldMirror& world,
        const DangerSnapshot& danger,
        const TrajectoryRef& ref,
        const BatchRolloutRequest& req,
        const SceneSnapshot* scene = nullptr,
        int32_t ignoreEntityId = 0
    );

    ComputeTelemetry telemetry() const noexcept;

    // Accounts scalar CPU ticks stepped outside evaluateBatch (forward-tick module queries, evasion search).
    void recordExternalSimTicks(uint64_t ticks) noexcept {
        totalSimTicks_.fetch_add(ticks, std::memory_order_relaxed);
        simdSimTicks_.fetch_add(ticks, std::memory_order_relaxed);
    }

private:
    TungstenSimdBackend simd_;
    std::unique_ptr<TungstenMetalBackend> metal_;

    std::atomic<uint64_t> totalSimTicks_{0};
    std::atomic<uint64_t> metalSimTicks_{0};
    std::atomic<uint64_t> simdSimTicks_{0};
    std::atomic<uint64_t> metalDispatches_{0};
    std::atomic<uint64_t> simdDispatches_{0};
    std::atomic<uint32_t> lastDispatchMicros_{0};
    std::atomic<uint32_t> activeSlabs_{0};
};

} // namespace frankenstein::tungsten
