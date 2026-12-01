#pragma once

#include "TungstenTypes.hpp"
#include "MacroPlanner.hpp"
#include "ComputeBackend.hpp"
#include "SceneSnapshot.hpp"
#include <vector>
#include <cstdint>

namespace frankenstein::tungsten {

struct TrajectoryPlanResult {
    std::vector<ControlInput> controls;
    std::vector<PlayerSimState> states;
    bool solved{false};
    uint32_t wavesDispatched{0};
    uint32_t rolloutsSimulated{0};
    float elapsedMs{0.0f};
};

/**
 * Hybrid CPU-Queue + Batched GPU/SIMD Physics Rollout Trajectory Planner.
 * Expands up to B frontier nodes per wave x M action primitives over T ticks,
 * dispatching wide waves to Metal 4 GPU (when allowGpu == true and W >= 2,048)
 * and narrow waves to multithreaded C++20 SIMD.
 */
TrajectoryPlanResult planPhysicsTrajectory(
    TungstenComputeRouter& router,
    const WorldMirror& world,
    const DangerSnapshot& danger,
    const PlayerSimState& start,
    const MacroWaypoint* guide,
    uint32_t guideLen,
    float goalX,
    float goalY,
    float goalZ,
    float budgetMs = 80.0f,
    bool allowGpu = true,
    const SceneSnapshot* scene = nullptr
);

} // namespace frankenstein::tungsten
