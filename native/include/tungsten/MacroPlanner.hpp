#pragma once

#include "TungstenTypes.hpp"
#include "WorldMirror.hpp"
#include "DangerSnapshot.hpp"
#include "RouteHazards.hpp"
#include <vector>
#include <unordered_map>
#include <shared_mutex>
#include <atomic>
#include <cstdint>

namespace frankenstein::tungsten {

// ActionCosts ported verbatim from baritone/api/pathing/movement/ActionCosts.java:20-97
// and unionclef/tungsten/src/main/java/kaptainwutax/tungsten/path/calculators/ActionCosts.java:11-74.
namespace ActionCosts {
    constexpr double COST_INF = 1000000.0;
    constexpr double WALK_ONE_BLOCK_COST = 20.0 / 4.317;            // 4.6328
    constexpr double WALK_ONE_IN_WATER_COST = 20.0 / 2.2;           // 9.0909
    constexpr double WALK_ONE_OVER_SOUL_SAND_COST = WALK_ONE_BLOCK_COST * 2.0;
    constexpr double SNEAK_ONE_BLOCK_COST = 20.0 / 1.3;             // 15.3846 — bridge price
    constexpr double SPRINT_ONE_BLOCK_COST = 20.0 / 5.612;          // 3.5638
    constexpr double SPRINT_MULTIPLIER = SPRINT_ONE_BLOCK_COST / WALK_ONE_BLOCK_COST;
    constexpr double LADDER_UP_ONE_COST = 20.0 / 2.35;              // 8.5106
    constexpr double LADDER_DOWN_ONE_COST = 20.0 / 3.0;             // 6.6667
    constexpr double WALK_OFF_BLOCK_COST = WALK_ONE_BLOCK_COST * 0.8;
    constexpr double CENTER_AFTER_FALL_COST = WALK_ONE_BLOCK_COST - WALK_OFF_BLOCK_COST;
    constexpr double JUMP_PENALTY = 6.5;
    constexpr double PARKOUR_ONE_BLOCK_COST = WALK_ONE_BLOCK_COST * 0.8;
    constexpr double PLACE_ONE_BLOCK_COST = WALK_ONE_BLOCK_COST * 2.5;
    constexpr double BOAT_ICE_ONE_BLOCK_COST = 20.0 / 25.0;         // 0.8 ticks/block on ice
    constexpr double BOAT_WATER_ONE_BLOCK_COST = 20.0 / 8.0;        // 2.5 ticks/block in boat
    constexpr double HEURISTIC_WEIGHT = 3.563;                      // FastPlanner.java:46

    inline double fallVelocity(int ticks) noexcept {
        return (std::pow(0.98, ticks) - 1.0) * -3.92;
    }

    inline double distanceToTicks(double distance) noexcept {
        if (distance <= 0.0) return 0.0;
        double remaining = distance;
        int ticks = 0;
        while (ticks < 256) {
            const double step = fallVelocity(ticks);
            if (remaining <= step) return static_cast<double>(ticks) + remaining / step;
            remaining -= step;
            ++ticks;
        }
        return static_cast<double>(ticks);
    }

    inline double jumpOneBlockCost() noexcept {
        return distanceToTicks(1.25) - distanceToTicks(0.25); // 3.163
    }
} // namespace ActionCosts

enum class MacroMoveKind : uint8_t {
    TRAVERSE = 0,
    DIAGONAL = 1,
    ASCEND = 2,
    DESCEND_FALL = 3,
    PARKOUR = 4,
    PILLAR = 5,
    DOWNWARD = 6,
    SWIM_DIVE = 7,
    SLIME_BOUNCE = 8,
    BOAT_CORRIDOR = 9
};

struct MacroWaypoint {
    int32_t x{0};
    int32_t y{0};
    int32_t z{0};
    MacroMoveKind kind{MacroMoveKind::TRAVERSE};
    uint8_t needsPhysics{0};
    uint8_t toBreakCount{0};
    uint8_t toPlaceCount{0};
    int32_t breakPos[3][3]{};
    int32_t placePos[3]{};
    float cumulativeTicks{0.0f};
};

enum class MacroGoalType : uint8_t {
    EXACT_BLOCK = 0,
    NEAR_RADIUS = 1,
    XZ_COLUMN = 2,
    Y_LEVEL = 3
};

struct MacroGoal {
    MacroGoalType type{MacroGoalType::EXACT_BLOCK};
    int32_t x{0};
    int32_t y{0};
    int32_t z{0};
    int32_t radiusSq{0};

    static MacroGoal exact(int32_t gx, int32_t gy, int32_t gz) noexcept {
        return {MacroGoalType::EXACT_BLOCK, gx, gy, gz, 0};
    }

    static MacroGoal nearBlock(int32_t gx, int32_t gy, int32_t gz, int32_t radius) noexcept {
        return {MacroGoalType::NEAR_RADIUS, gx, gy, gz, radius * radius};
    }

    static MacroGoal columnXZ(int32_t gx, int32_t gz) noexcept {
        return {MacroGoalType::XZ_COLUMN, gx, 0, gz, 0};
    }

    static MacroGoal yLevel(int32_t gy) noexcept {
        return {MacroGoalType::Y_LEVEL, 0, gy, 0, 0};
    }

    bool isInGoal(int32_t cx, int32_t cy, int32_t cz) const noexcept;
    double heuristicUnits(int32_t cx, int32_t cy, int32_t cz) const noexcept;
};

struct MacroPlanSettings {
    bool allowBreak{true};
    bool allowPlace{true};
    bool allowParkour{true};
    bool allowSprint{true};
    bool hasThrowaway{true};
    bool hasWaterBucket{false};
    bool hasBoat{false};
    bool canSwimLava{false};
    int32_t throwawayBudget{INT32_MAX}; // max placements along one search branch (INT32_MAX = unlimited)
    int32_t maxFallNoWater{3};
    int32_t worldBorderMinX{-30000000};
    int32_t worldBorderMaxX{30000000};
    int32_t worldBorderMinZ{-30000000};
    int32_t worldBorderMaxZ{30000000};
    float primaryTimeoutMs{150.0f};
    float failureTimeoutMs{250.0f};
    uint32_t maxNodeExpansions{65536};
    double startFeetY{64.0};
    float breakCostMultiplier{1.0f};
    float placeCostMultiplier{1.0f};
};

struct MacroPlanResult {
    std::vector<MacroWaypoint> waypoints;
    bool reachedGoal{false};
    bool usedPartial{false};
    uint32_t nodesExpanded{0};
    float elapsedMs{0.0f};
};

/**
 * Ported from unionclef PlaceRules.java:81-114 (G67: 60_000 ms refusal memory for timed-out bridge cells).
 */
class PlaceRefusalTable {
public:
    void refuseForMs(int32_t x, int32_t y, int32_t z, int64_t durationMs = 60000, int64_t nowMs = -1);
    bool isRefused(int32_t x, int32_t y, int32_t z, int64_t nowMs = -1) const;
    void clear();

    static uint64_t packBlockPos(int32_t x, int32_t y, int32_t z) noexcept {
        // 26 bits X, 26 bits Z, 12 bits Y (exact Minecraft BlockPos.asLong bit layout)
        return ((static_cast<uint64_t>(x) & 0x3FFFFFFULL) << 38) |
               ((static_cast<uint64_t>(z) & 0x3FFFFFFULL) << 12) |
               (static_cast<uint64_t>(y) & 0xFFFULL);
    }

private:
    static int64_t currentEpochMs() noexcept;
    mutable std::shared_mutex mutex_;
    mutable std::unordered_map<uint64_t, int64_t> refusedUntil_;
};

MacroPlanResult planMacroRoute(
    const WorldMirror& world,
    const DangerSnapshot& danger,
    const PlaceRefusalTable& refusals,
    int32_t sx, int32_t sy, int32_t sz,
    const MacroGoal& goal,
    const MacroPlanSettings& cfg,
    const std::atomic<bool>* cancelFlag = nullptr,
    int64_t nowMsOverride = -1
);

} // namespace frankenstein::tungsten
