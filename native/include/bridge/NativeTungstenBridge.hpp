#pragma once

#include "../tungsten/TungstenTypes.hpp"
#include "../tungsten/MacroPlanner.hpp"
#include "../tungsten/ComputeBackend.hpp"
#include "../tungsten/MppiController.hpp"
#include "../tungsten/SceneSnapshot.hpp"
#include <cstddef>
#include <cstdint>

#if defined(_WIN32) || defined(__CYGWIN__)
  #ifndef FRANKEN_EXPORT
    #define FRANKEN_EXPORT __declspec(dllexport)
  #endif
#else
  #ifndef FRANKEN_EXPORT
    #define FRANKEN_EXPORT __attribute__((visibility("default")))
  #endif
#endif

namespace frankenstein::tungsten {

struct TungstenMacroRequestPod {
    int32_t startX;
    int32_t startY;
    int32_t startZ;
    int32_t goalType; // 0=EXACT, 1=NEAR, 2=XZ, 3=Y_LEVEL
    int32_t goalX;
    int32_t goalY;
    int32_t goalZ;
    int32_t radiusSq;
    double  startFeetY;
    float   primaryTimeoutMs;
    float   failureTimeoutMs;
    int32_t maxFallNoWater;
    int32_t worldBorderMinX;
    int32_t worldBorderMaxX;
    int32_t worldBorderMinZ;
    int32_t worldBorderMaxZ;
    int32_t maxNodeExpansions;
    uint8_t allowBreak;
    uint8_t allowPlace;
    uint8_t allowParkour;
    uint8_t allowSprint;
    uint8_t hasThrowaway;
    uint8_t hasWaterBucket;
    uint8_t hasBoat;
    uint8_t canSwimLava;
    // Appended (not inserted after hasThrowaway) so offsets 0..79 stay stable for the Kotlin FFM writer.
    int32_t throwawayCount; // hotbar throwaway blocks; <= 0 with hasThrowaway = unlimited
    uint8_t pad[4];
};
static_assert(sizeof(TungstenMacroRequestPod) == 88, "TungstenMacroRequestPod must be 88 bytes");
static_assert(offsetof(TungstenMacroRequestPod, throwawayCount) == 80, "throwawayCount must sit at offset 80");

// Per-search placement budget from the pod: none without blocks; a zeroed count keeps the old "unlimited" meaning.
constexpr int32_t macroThrowawayBudget(uint8_t hasThrowaway, int32_t throwawayCount) noexcept {
    if (hasThrowaway == 0) return 0;
    return throwawayCount > 0 ? throwawayCount : INT32_MAX;
}

struct TungstenMacroSummaryPod {
    int32_t waypointCount;
    int32_t nodesExpanded;
    float   elapsedMs;
    float   totalTicks;
    uint8_t reachedGoal;
    uint8_t isPartial;
    uint8_t pad[2];
};
static_assert(sizeof(TungstenMacroSummaryPod) == 20, "TungstenMacroSummaryPod must be 20 bytes");

struct TungstenDangerBlobHeader {
    uint32_t zoneCount;
    uint32_t playerCapCount;
    uint32_t mobCapCount;
    uint32_t keepAwayCount;
    uint32_t projectileCount;
    int32_t  playerBaseRadius;
    int32_t  mobBaseRadius;
    float    playerBaseCost;
    float    mobBaseCost;
    uint32_t reserved;
};
static_assert(sizeof(TungstenDangerBlobHeader) == 40, "TungstenDangerBlobHeader must be 40 bytes");

// One wall-clipped projectile pre-simulated by SceneSnapshot (tungsten_query_projectiles).
struct TungstenProjectileSummaryPod {
    int32_t  entityId;
    int32_t  ownerId;
    uint32_t kind;          // SceneProjectileKind
    int32_t  stopTick;      // first tick the projectile hits a block / collider / border, else MAX_PROJECTILE_SIM_TICKS
    float    radius;
    float    initialSpeed;  // blocks per tick at upload time
    uint32_t pad[2];
};
static_assert(sizeof(TungstenProjectileSummaryPod) == 32, "TungstenProjectileSummaryPod must be 32 bytes");

// One rollout in a tungsten_simulate_batch call. Offsets index the caller's arrays.
struct TungstenBatchJob {
    int32_t  startIndex;             //  0  index into starts[]
    int32_t  model;                  //  4  0 PLAYER (PSF_GLIDING in the start selects the glide branch), 2 BALLISTIC
    int32_t  ticks;                  //  8  1..1200
    int32_t  inputOffset;            // 12  index into inputs[]
    int32_t  inputCount;             // 16  1 = hold, else per tick (last repeats)
    int32_t  ignoreEntityId;         // 20  0 = local player (scene selfEntityId)
    int32_t  outOffset;              // 24  index into outStates[]; the job writes `ticks` states
    uint32_t overrideFlags;          // 28  SimOverrideFlags
    float    jumpImpulse;            // 32
    float    stepHeight;             // 36
    float    velX, velY, velZ;       // 40  applied before tick 0 when OV_VELOCITY
    float    ballisticGravity;       // 52  BALLISTIC only
    float    ballisticDrag;          // 56
    float    ballisticGroundFriction;// 60
    float    halfWidth;              // 64
    float    height;                 // 68
    uint32_t reserved[2];            // 72
};
static_assert(sizeof(TungstenBatchJob) == 80, "TungstenBatchJob must be 80 bytes");

// Best dodge found by tungsten_plan_evasion.
struct TungstenDodgeResultPod {
    int8_t  forward;            // -1, 0, +1
    int8_t  strafe;             // -1 (left), 0, +1 (right)
    uint8_t jump;
    uint8_t sprint;
    uint8_t useYawOverride;     // 1 = rotate to targetYaw before applying forward/strafe
    uint8_t needTimer;          // 1 = best clearance stays below 80% of safeMargin
    uint8_t threatened;         // 1 = holding the current input gets within safeMargin of a projectile
    uint8_t evaded;             // 1 = best candidate never touches a projectile and avoids hazards
    float   targetYaw;          // absolute yaw (degrees) when useYawOverride == 1
    int32_t hitTickWithoutDodge;// first tick the current input comes within safeMargin, or -1
    float   minClearance;       // best candidate's minimum projectile clearance (metres)
    float   terminalX;
    float   terminalY;
    float   terminalZ;
};
static_assert(sizeof(TungstenDodgeResultPod) == 32, "TungstenDodgeResultPod must be 32 bytes");

} // namespace frankenstein::tungsten

#ifdef __cplusplus
extern "C" {
#endif

FRANKEN_EXPORT void* tungsten_create_context(int32_t minY, int32_t height);

FRANKEN_EXPORT void tungsten_destroy_context(void* ctx);

FRANKEN_EXPORT void tungsten_set_archetypes(
    void* ctx,
    const frankenstein::tungsten::VoxelPhysicsProps* props,
    int32_t count
);

FRANKEN_EXPORT void tungsten_put_section(
    void* ctx,
    int32_t cx,
    int32_t cz,
    int32_t secIdx,
    const uint16_t* ids4096
);

FRANKEN_EXPORT void tungsten_set_block(
    void* ctx,
    int32_t x,
    int32_t y,
    int32_t z,
    uint16_t id
);

FRANKEN_EXPORT void tungsten_unload_chunk(
    void* ctx,
    int32_t cx,
    int32_t cz
);

FRANKEN_EXPORT void tungsten_update_danger(
    void* ctx,
    const void* dangerBlob,
    int32_t byteLen
);

FRANKEN_EXPORT void tungsten_refuse_place(
    void* ctx,
    int32_t x,
    int32_t y,
    int32_t z,
    int64_t durationMs
);

FRANKEN_EXPORT int32_t tungsten_plan_macro(
    void* ctx,
    const void* req,
    void* outWaypoints,
    int32_t maxWaypoints,
    void* outSummary
);

FRANKEN_EXPORT int32_t tungsten_step_mppi(
    void* ctx,
    const void* state,
    const void* refCorridor,
    int32_t refLen,
    const frankenstein::tungsten::MppiConfig* cfg,
    frankenstein::tungsten::MppiStepOutput* outStep,
    float* outFanXYZCost
);

FRANKEN_EXPORT void tungsten_reset_mppi(void* ctx);

FRANKEN_EXPORT int32_t tungsten_warmstart_trajectory(
    void* ctx,
    const void* startState,
    const void* guideWaypoints,
    int32_t guideLen,
    float goalX,
    float goalY,
    float goalZ,
    float budgetMs,
    uint8_t allowGpu
);

FRANKEN_EXPORT void tungsten_get_telemetry(
    void* ctx,
    frankenstein::tungsten::ComputeTelemetry* outTelemetry
);

// Replaces the dynamic WorldScene (border, colliders, fluid currents, push entities, projectiles,
// explosives, tracked players). A null / short blob clears it. Projectiles are pre-simulated
// (wall-clipped, up to MAX_PROJECTILE_SIM_TICKS) against the current WorldMirror.
FRANKEN_EXPORT void tungsten_update_scene(
    void* ctx,
    const void* sceneBlob,
    int32_t byteLen
);

// Steps one player tickCount (1..1200) ticks through the mirrored world + scene.
// constantInput != 0 repeats inputs[0]; otherwise inputs must hold tickCount entries.
// Returns tickCount, or -1 on invalid arguments.
FRANKEN_EXPORT int32_t tungsten_simulate_player_ticks(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* initialState,
    const frankenstein::tungsten::ControlInput* inputs,
    int32_t tickCount,
    uint8_t constantInput,
    int32_t ignoreEntityId,
    frankenstein::tungsten::PlayerSimState* outStates
);

// Runs jobCount rollouts under one shared world lock and one scene capture. Every job's states equal the
// matching single tungsten_simulate_player_ticks call bit-for-bit (each job gets that call's world window).
// Validates all jobs first; on any invalid argument returns -1 and writes nothing. Returns total states written.
FRANKEN_EXPORT int32_t tungsten_simulate_batch(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* starts, int32_t startCount,
    const frankenstein::tungsten::TungstenBatchJob* jobs, int32_t jobCount,
    const frankenstein::tungsten::ControlInput* inputs, int32_t inputCapacity,
    frankenstein::tungsten::PlayerSimState* outStates, int32_t outCapacity
);

// Weighted alternative-input hypotheses for tracked players (deltas on the scene's guessed control).
enum HypothesisKind : uint8_t {
    HK_KEEP = 0, HK_STOP = 1, HK_STRAFE_REVERSE = 2, HK_JUMP = 3, HK_SPRINT_JUMP = 4, HK_BACK = 5
};
// For each id: outStarts[i] = current state (velocity estimated from the position delta), up to k hypotheses at
// outControls/outWeights/outKinds[i*k ...], outCounts[i] = how many (0 for an id not in the scene).
// Returns idCount, or -1 on invalid arguments.
FRANKEN_EXPORT int32_t tungsten_query_hypotheses(
    void* ctx, const int32_t* entityIds, int32_t idCount, int32_t k,
    frankenstein::tungsten::PlayerSimState* outStarts, frankenstein::tungsten::ControlInput* outControls,
    float* outWeights, uint8_t* outKinds, int32_t* outCounts);

// Monotonic world edit counter and "did an edit after `version` touch this box" (1 = changed).
FRANKEN_EXPORT uint64_t tungsten_world_version(void* ctx);
FRANKEN_EXPORT uint8_t tungsten_world_changed_since(
    void* ctx, uint64_t version,
    int32_t minX, int32_t minY, int32_t minZ, int32_t maxX, int32_t maxY, int32_t maxZ);

// Copies up to maxProjectiles summaries; when outPathXYZ != null also writes
// (maxTicksPerProj + 1) * 3 floats per projectile (tick 0 .. maxTicksPerProj positions).
// Returns the number of projectiles written.
FRANKEN_EXPORT int32_t tungsten_query_projectiles(
    void* ctx,
    frankenstein::tungsten::TungstenProjectileSummaryPod* outSummaries,
    float* outPathXYZ,
    int32_t maxProjectiles,
    int32_t maxTicksPerProj
);

// Returns 0 when holding currentInput never comes within safeMargin of a scene projectile,
// 1 when threatened (outResult holds the best dodge), -1 on invalid arguments.
FRANKEN_EXPORT int32_t tungsten_plan_evasion(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* startState,
    const frankenstein::tungsten::ControlInput* currentInput,
    uint8_t allowRotations,
    uint8_t allowJump,
    uint8_t allowSprint,
    float safeMargin,
    frankenstein::tungsten::TungstenDodgeResultPod* outResult
);

#ifdef __cplusplus
}
#endif
