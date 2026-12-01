#include "../../include/bridge/NativeTungstenBridge.hpp"
#include "../../include/tungsten/WorldMirror.hpp"
#include "../../include/tungsten/DangerSnapshot.hpp"
#include "../../include/tungsten/TrajectoryPlanner.hpp"
#include <shared_mutex>
#include <mutex>
#include <chrono>
#include <cstring>
#include <algorithm>
#include <cmath>
#include <deque>

namespace {

using namespace frankenstein::tungsten;

struct TungstenNativeContext {
    WorldMirror world;
    DangerSnapshot danger;
    SceneSnapshot scene;
    PlaceRefusalTable refusals;
    TungstenComputeRouter router;
    TungstenMppiController mppi;
    mutable std::shared_mutex worldMutex;
    std::mutex mppiMutex;
    std::atomic<uint64_t> macroPlans{0};
    std::atomic<uint64_t> macroExpandedNodes{0};

    TungstenNativeContext(int32_t minY, int32_t height)
        : world(minY, height), router(0) {}
};

constexpr int32_t MAX_FORWARD_SIM_TICKS = 1200;
constexpr int32_t EVASION_SETTLE_TICKS = 6;
constexpr float   EVASION_SAFE_DISTANCE = 0.85f;
constexpr float   EVASION_CONTACT_EPS = 0.05f;
constexpr uint32_t EVASION_UNSAFE_FLAGS = PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED;

// Per-thread reusable pod scratch so per-tick module queries allocate nothing in steady state.
struct ForwardSimScratch {
    std::vector<uint32_t> handles;
    std::vector<const uint16_t*> slabs;
    SceneScratchBuffers scene;
};

ForwardSimScratch& threadScratch() {
    thread_local ForwardSimScratch scratch;
    return scratch;
}

struct CapturedPods {
    WorldViewPod world;
    SceneViewPod scene;
};

// Caller must hold c->worldMutex (shared) for as long as it steps with the returned pods: freed section
// slots are recycled by the chunk writer, so reads after the lock is released would race putSection.
CapturedPods capturePods(
    TungstenNativeContext* c,
    const PlayerSimState& s,
    int32_t radiusChunks,
    bool includeThreats,
    ForwardSimScratch& scr
) {
    CapturedPods pods{};
    pods.world = c->world.buildWindowPod(
        detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z), radiusChunks, scr.handles, scr.slabs);
    pods.scene = c->scene.buildPod(scr.scene, includeThreats);
    return pods;
}

// Window large enough for the fastest plausible ground motion (sprint-jump ~0.45 b/t plus current speed).
int32_t forwardSimChunkRadius(const PlayerSimState& s, int32_t ticks) {
    const float perTick = std::hypot(s.vx, s.vz) + 0.45f;
    const int32_t r = static_cast<int32_t>(std::ceil(perTick * static_cast<float>(ticks) / 16.0f)) + 1;
    return std::clamp(r, 2, 8);
}

float bodyHeightOf(const PlayerSimState& s) {
    switch (static_cast<PlayerSimPose>(s.pose)) {
        case PlayerSimPose::SWIMMING:  return 0.6f;
        case PlayerSimPose::CROUCHING: return 1.5f;
        default:                       return 1.8f;
    }
}

float wrapYaw(float deg) {
    float w = std::fmod(deg + 180.0f, 360.0f);
    if (w < 0.0f) w += 360.0f;
    return w - 180.0f;
}

struct EvasionCandidate {
    int8_t forward{0};
    int8_t strafe{0};
    bool sprint{false};
    bool jump{false};
    bool rotate{false};
    float yaw{0.0f};
};

struct EvasionOutcome {
    bool unsafe{false};
    float minClearance{1.0e6f};
    int32_t firstThreatTick{-1};
    PlayerSimState terminal{};
};

// Holds the candidate for driveTicks, then coasts until totalTicks, tracking projectile clearance.
EvasionOutcome rolloutCandidate(
    const PlayerSimState& start,
    const EvasionCandidate& cand,
    uint8_t passthroughFlags,
    int32_t driveTicks,
    int32_t totalTicks,
    float safeMargin,
    const CapturedPods& pods
) {
    EvasionOutcome out{};
    PlayerSimState s = start;
    const float minY = static_cast<float>(pods.world.minY);
    for (int32_t t = 0; t < totalTicks; ++t) {
        ControlInput u{};
        u.flags = passthroughFlags;
        if (t < driveTicks) {
            u.forward = cand.forward;
            u.strafe = cand.strafe;
            if (cand.sprint && cand.forward > 0) u.flags |= CI_SPRINT;
            if (cand.jump && (s.flags & PSF_ON_GROUND) != 0u) u.flags |= CI_JUMP;
            if (cand.rotate && t == 0) u.yawDelta = wrapYaw(cand.yaw - start.yaw);
        }
        stepPlayerTick(s, u, pods.world, &pods.scene, 0);
        if ((s.flags & EVASION_UNSAFE_FLAGS) != 0u || s.y < minY) {
            out.unsafe = true;
        }
        const float c = pods.scene.minProjectileClearance(s.x, s.y, s.z, t + 1, 0.6f, bodyHeightOf(s));
        if (c < safeMargin && out.firstThreatTick < 0) out.firstThreatTick = t + 1;
        out.minClearance = std::min(out.minClearance, c);
    }
    out.terminal = s;
    return out;
}

float candidateEffort(const EvasionCandidate& cand, float startYaw) {
    float cost = 0.0f;
    if (cand.rotate) cost += std::abs(wrapYaw(cand.yaw - startYaw)) / 180.0f * 0.6f;
    if (cand.jump) cost += 0.25f;
    if (cand.sprint) cost += 0.05f;
    if (cand.forward < 0) cost += 0.15f;
    if (cand.forward != 0 && cand.strafe != 0) cost += 0.05f;
    return cost;
}

std::vector<EvasionCandidate> buildEvasionCandidates(float startYaw, bool allowRotations, bool allowJump, bool allowSprint) {
    std::vector<EvasionCandidate> cands;
    cands.reserve(64);
    for (int8_t f = -1; f <= 1; ++f) {
        for (int8_t st = -1; st <= 1; ++st) {
            if (f == 0 && st == 0) continue;
            for (int sp = 0; sp <= ((allowSprint && f > 0) ? 1 : 0); ++sp) {
                for (int j = 0; j <= (allowJump ? 1 : 0); ++j) {
                    EvasionCandidate c{};
                    c.forward = f; c.strafe = st; c.sprint = sp != 0; c.jump = j != 0; c.yaw = startYaw;
                    cands.push_back(c);
                }
            }
        }
    }
    if (allowRotations) {
        for (int i = 0; i < 16; ++i) {
            for (int j = 0; j <= (allowJump ? 1 : 0); ++j) {
                EvasionCandidate c{};
                c.forward = 1; c.sprint = allowSprint; c.jump = j != 0;
                c.rotate = true; c.yaw = wrapYaw(startYaw + 22.5f * static_cast<float>(i));
                cands.push_back(c);
            }
        }
    }
    return cands;
}

struct BatchWindow {
    int32_t ox, oy, oz, radius;
    std::vector<uint32_t> handles;
    std::vector<const uint16_t*> slabs;
    WorldViewPod pod;
};

bool batchArgsValid(
    const PlayerSimState* starts, int32_t startCount,
    const TungstenBatchJob* jobs, int32_t jobCount,
    const ControlInput* inputs, int32_t inputCapacity,
    const PlayerSimState* outStates, int32_t outCapacity
) {
    if (starts == nullptr || jobs == nullptr || inputs == nullptr || outStates == nullptr) return false;
    if (startCount <= 0 || jobCount <= 0 || inputCapacity <= 0 || outCapacity <= 0) return false;
    for (int32_t i = 0; i < jobCount; ++i) {
        const TungstenBatchJob& j = jobs[i];
        if (j.startIndex < 0 || j.startIndex >= startCount) return false;
        if (j.model != 0 && j.model != 2) return false;
        if (j.model == 2 && !(j.halfWidth > 0.0f && j.height > 0.0f)) return false;
        if (j.ticks < 1 || j.ticks > MAX_FORWARD_SIM_TICKS) return false;
        if (j.inputCount < 1 || j.inputOffset < 0 || static_cast<int64_t>(j.inputOffset) + j.inputCount > inputCapacity) return false;
        if (j.outOffset < 0 || static_cast<int64_t>(j.outOffset) + j.ticks > outCapacity) return false;
    }
    return true;
}

constexpr float HYP_SIGMA = 0.08f;
constexpr int32_t HYP_REPLAY_TICKS = 3;
constexpr int32_t HYP_MAX = 6;

// Observed position delta -> vanilla stored (post-friction) velocity, so a start built from observations steps
// like the real entity: horizontal * (slipperiness * 0.91 on ground, 0.91 in air), vertical (dy - 0.08) * 0.98.
void storedVelocityFromDelta(PlayerSimState& s, float dx, float dy, float dz, bool onGround, const WorldViewPod& pod) {
    float fr = 0.91f;
    if (onGround) {
        const VoxelPhysicsProps& below = pod.getPropsWorld(detail::fastFloor(s.x), detail::fastFloor(s.y - 0.500001f), detail::fastFloor(s.z));
        fr = (below.slipperiness > 0.0f ? below.slipperiness : 0.6f) * 0.91f;
    }
    s.vx = dx * fr;
    s.vz = dz * fr;
    s.vy = (dy - 0.08f) * 0.98f;
}

PlayerSimState stateFromTracked(const SceneTrackedPlayer& p) {
    PlayerSimState s{};
    s.x = p.x; s.y = p.y; s.z = p.z; s.vx = p.vx; s.vy = p.vy; s.vz = p.vz;
    s.yaw = p.yaw; s.pitch = p.pitch; s.fallDistance = p.fallDistance; s.flags = p.flags;
    s.pose = p.pose; s.speedAmp = p.speedAmp; s.jumpBoostAmp = p.jumpBoostAmp; s.levitationAmp = p.levitationAmp;
    s.depthStrider = p.depthStrider; s.hasLeatherBoots = p.hasLeatherBoots;
    return s;
}

struct Hypothesis {
    ControlInput u{};
    uint8_t kind{HK_KEEP};
    float prior{0.0f};
    float logW{0.0f};
};

bool sameControl(const ControlInput& a, const ControlInput& b) {
    return a.forward == b.forward && a.strafe == b.strafe && a.flags == b.flags;
}

// Deltas on KEEP in fixed order; identical controls merge into the first survivor (prior summed).
int32_t buildHypotheses(const SceneTrackedPlayer& p, Hypothesis* out) {
    ControlInput keep{p.forward, p.strafe, p.inputFlags, 0, 0.0f, 0.0f};
    const uint8_t keepSneak = static_cast<uint8_t>(keep.flags & CI_SNEAK);
    Hypothesis cand[HYP_MAX];
    int32_t n = 0;
    cand[n++] = {keep, HK_KEEP, 0.45f, 0.0f};
    cand[n++] = {ControlInput{0, 0, keepSneak, 0, 0.0f, 0.0f}, HK_STOP, 0.15f, 0.0f};
    int8_t reverseStrafe = static_cast<int8_t>(-keep.strafe);
    if (keep.strafe == 0) {
        const float yr = p.yaw * detail::DEG_TO_RAD_F;
        const float lateral = p.vx * -std::cos(yr) + p.vz * -std::sin(yr); // + = moving right
        reverseStrafe = (std::abs(lateral) < 0.03f) ? 0 : static_cast<int8_t>(lateral > 0.0f ? -1 : 1);
    }
    if (reverseStrafe != 0) {
        ControlInput r = keep; r.strafe = reverseStrafe;
        cand[n++] = {r, HK_STRAFE_REVERSE, 0.10f, 0.0f};
    }
    ControlInput j = keep; j.flags = static_cast<uint8_t>(j.flags | CI_JUMP);
    cand[n++] = {j, HK_JUMP, 0.10f, 0.0f};
    ControlInput sj = keep; sj.forward = 1; sj.flags = static_cast<uint8_t>(sj.flags | CI_SPRINT | CI_JUMP);
    cand[n++] = {sj, HK_SPRINT_JUMP, 0.10f, 0.0f};
    ControlInput back{-1, 0, keepSneak, 0, 0.0f, 0.0f};
    cand[n++] = {back, HK_BACK, 0.10f, 0.0f};

    int32_t m = 0;
    for (int32_t i = 0; i < n; ++i) {
        bool merged = false;
        for (int32_t q = 0; q < m; ++q) {
            if (sameControl(out[q].u, cand[i].u)) { out[q].prior += cand[i].prior; merged = true; break; }
        }
        if (!merged) out[m++] = cand[i];
    }
    return m;
}

// log-weights from replaying each hypothesis over the last HYP_REPLAY_TICKS observed ticks
void weighHypotheses(Hypothesis* h, int32_t n, const SceneTrackedPlayer& cur, const TrackedHistoryEntry* hist,
                     int32_t histCount, const WorldViewPod& pod, const SceneViewPod& scene) {
    const bool replay = histCount >= HYP_REPLAY_TICKS + 1;
    for (int32_t i = 0; i < n; ++i) {
        h[i].logW = std::log(h[i].prior);
        if (!replay) continue;
        const TrackedHistoryEntry& from = hist[histCount - 1 - HYP_REPLAY_TICKS];
        const TrackedHistoryEntry& to = hist[histCount - 1];
        PlayerSimState s = stateFromTracked(cur);
        s.x = from.x; s.y = from.y; s.z = from.z; s.yaw = from.yaw;
        s.flags = (s.flags & ~PSF_ON_GROUND) | (from.onGround != 0 ? PSF_ON_GROUND : 0u);
        storedVelocityFromDelta(s, from.dx, from.dy, from.dz, from.onGround != 0, pod);
        for (int32_t t = 0; t < HYP_REPLAY_TICKS; ++t) stepPlayerTick(s, h[i].u, pod, &scene, cur.entityId);
        const float ex = s.x - to.x, ey = s.y - to.y, ez = s.z - to.z;
        h[i].logW -= (ex * ex + ey * ey + ez * ez) / (2.0f * HYP_SIGMA * HYP_SIGMA);
    }
}

// k subset: 1 = KEEP; 2 = KEEP, STOP; >= 3 = KEEP, STOP, then the rest by weight. Writes normalised weights.
int32_t emitHypotheses(Hypothesis* h, int32_t n, int32_t k, ControlInput* outU, float* outW, uint8_t* outK) {
    int32_t order[HYP_MAX];
    int32_t m = 0;
    order[m++] = 0; // KEEP is always first
    for (int32_t i = 1; i < n; ++i) if (h[i].kind == HK_STOP) { order[m++] = i; break; }
    int32_t rest[HYP_MAX]; int32_t r = 0;
    for (int32_t i = 1; i < n; ++i) if (h[i].kind != HK_STOP) rest[r++] = i;
    std::stable_sort(rest, rest + r, [&](int32_t a, int32_t b) { return h[a].logW > h[b].logW; });
    for (int32_t i = 0; i < r; ++i) order[m++] = rest[i];
    const int32_t take = std::min(std::max(k, 1), m);
    float maxLog = -1.0e30f;
    for (int32_t i = 0; i < take; ++i) maxLog = std::max(maxLog, h[order[i]].logW);
    float sum = 0.0f;
    for (int32_t i = 0; i < take; ++i) sum += std::exp(h[order[i]].logW - maxLog);
    for (int32_t i = 0; i < take; ++i) {
        const Hypothesis& x = h[order[i]];
        outU[i] = x.u;
        outW[i] = std::exp(x.logW - maxLog) / sum;
        outK[i] = x.kind;
    }
    return take;
}

} // namespace

extern "C" {

void* tungsten_create_context(int32_t minY, int32_t height) {
    if (height <= 0 || (height & 15) != 0) {
        height = 384;
    }
    return new (std::nothrow) TungstenNativeContext(minY, height);
}

void tungsten_destroy_context(void* ctx) {
    if (ctx == nullptr) return;
    delete static_cast<TungstenNativeContext*>(ctx);
}

void tungsten_set_archetypes(
    void* ctx,
    const frankenstein::tungsten::VoxelPhysicsProps* props,
    int32_t count
) {
    if (ctx == nullptr || props == nullptr || count <= 0) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::unique_lock<std::shared_mutex> lk(c->worldMutex);
    c->world.setArchetypeTable(props, static_cast<size_t>(count));
}

void tungsten_put_section(
    void* ctx,
    int32_t cx,
    int32_t cz,
    int32_t secIdx,
    const uint16_t* ids4096
) {
    if (ctx == nullptr || ids4096 == nullptr || secIdx < 0) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::unique_lock<std::shared_mutex> lk(c->worldMutex);
    c->world.putSection(cx, cz, static_cast<uint32_t>(secIdx), ids4096);
}

void tungsten_set_block(
    void* ctx,
    int32_t x,
    int32_t y,
    int32_t z,
    uint16_t id
) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::unique_lock<std::shared_mutex> lk(c->worldMutex);
    c->world.setBlock(x, y, z, id);
}

void tungsten_unload_chunk(void* ctx, int32_t cx, int32_t cz) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::unique_lock<std::shared_mutex> lk(c->worldMutex);
    c->world.unloadChunk(cx, cz);
}

void tungsten_update_danger(void* ctx, const void* dangerBlob, int32_t byteLen) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::unique_lock<std::shared_mutex> lk(c->worldMutex);

    if (dangerBlob == nullptr || byteLen < static_cast<int32_t>(sizeof(TungstenDangerBlobHeader))) {
        c->danger.rebuild(nullptr, 0, nullptr, 0, 12, 6.0, nullptr, 0, 8, 5.0, nullptr, 0, nullptr, 0);
        return;
    }

    const auto* hdr = static_cast<const TungstenDangerBlobHeader*>(dangerBlob);
    const size_t zBytes = static_cast<size_t>(hdr->zoneCount) * sizeof(DangerZone);
    const size_t pBytes = static_cast<size_t>(hdr->playerCapCount) * sizeof(DangerEntityInput);
    const size_t mBytes = static_cast<size_t>(hdr->mobCapCount) * sizeof(DangerEntityInput);
    const size_t kBytes = static_cast<size_t>(hdr->keepAwayCount) * sizeof(DangerKeepAwayPoint);
    const size_t aBytes = static_cast<size_t>(hdr->projectileCount) * sizeof(DangerProjectile);
    const size_t needed = sizeof(TungstenDangerBlobHeader) + zBytes + pBytes + mBytes + kBytes + aBytes;
    if (needed > static_cast<size_t>(byteLen)) {
        return;
    }

    const auto* cursor = static_cast<const uint8_t*>(dangerBlob) + sizeof(TungstenDangerBlobHeader);
    const auto* zones = reinterpret_cast<const DangerZone*>(cursor);          cursor += zBytes;
    const auto* pCaps = reinterpret_cast<const DangerEntityInput*>(cursor);   cursor += pBytes;
    const auto* mCaps = reinterpret_cast<const DangerEntityInput*>(cursor);   cursor += mBytes;
    const auto* keep  = reinterpret_cast<const DangerKeepAwayPoint*>(cursor); cursor += kBytes;
    const auto* projs = reinterpret_cast<const DangerProjectile*>(cursor);

    c->danger.rebuild(
        zones, hdr->zoneCount,
        pCaps, hdr->playerCapCount, hdr->playerBaseRadius > 0 ? hdr->playerBaseRadius : 12,
        hdr->playerBaseCost > 1.0f ? static_cast<double>(hdr->playerBaseCost) : 6.0,
        mCaps, hdr->mobCapCount, hdr->mobBaseRadius > 0 ? hdr->mobBaseRadius : 8,
        hdr->mobBaseCost > 1.0f ? static_cast<double>(hdr->mobBaseCost) : 5.0,
        keep,  hdr->keepAwayCount,
        projs, hdr->projectileCount
    );
}

void tungsten_refuse_place(void* ctx, int32_t x, int32_t y, int32_t z, int64_t durationMs) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    const int64_t dur = (durationMs > 0) ? durationMs : 60000;
    c->refusals.refuseForMs(x, y, z, dur);
}

int32_t tungsten_plan_macro(
    void* ctx,
    const void* req,
    void* outWaypoints,
    int32_t maxWaypoints,
    void* outSummary
) {
    if (ctx == nullptr || req == nullptr) return -1;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    const auto& r = *static_cast<const TungstenMacroRequestPod*>(req);

    MacroGoal goal{};
    switch (r.goalType) {
        case 1:  goal = MacroGoal::nearBlock(r.goalX, r.goalY, r.goalZ, r.radiusSq); break;
        case 2:  goal = MacroGoal::columnXZ(r.goalX, r.goalZ); break;
        case 3:  goal = MacroGoal::yLevel(r.goalY); break;
        default: goal = MacroGoal::exact(r.goalX, r.goalY, r.goalZ); break;
    }

    MacroPlanSettings cfg{};
    cfg.allowBreak        = r.allowBreak != 0;
    cfg.allowPlace        = r.allowPlace != 0;
    cfg.allowParkour      = r.allowParkour != 0;
    cfg.allowSprint       = r.allowSprint != 0;
    cfg.hasThrowaway      = r.hasThrowaway != 0;
    cfg.throwawayBudget   = macroThrowawayBudget(r.hasThrowaway, r.throwawayCount);
    cfg.hasWaterBucket    = r.hasWaterBucket != 0;
    cfg.hasBoat           = r.hasBoat != 0;
    cfg.canSwimLava       = r.canSwimLava != 0;
    cfg.maxFallNoWater    = r.maxFallNoWater > 0 ? r.maxFallNoWater : 3;
    cfg.worldBorderMinX   = r.worldBorderMinX;
    cfg.worldBorderMaxX   = r.worldBorderMaxX;
    cfg.worldBorderMinZ   = r.worldBorderMinZ;
    cfg.worldBorderMaxZ   = r.worldBorderMaxZ;
    cfg.maxNodeExpansions = r.maxNodeExpansions > 0 ? static_cast<uint32_t>(r.maxNodeExpansions) : 65536u;
    cfg.primaryTimeoutMs  = r.primaryTimeoutMs > 0.0f ? r.primaryTimeoutMs : 150.0f;
    cfg.failureTimeoutMs  = r.failureTimeoutMs > 0.0f ? r.failureTimeoutMs : 250.0f;
    cfg.startFeetY        = r.startFeetY;

    MacroPlanResult plan;
    {
        std::shared_lock<std::shared_mutex> lk(c->worldMutex);
        plan = planMacroRoute(c->world, c->danger, c->refusals, r.startX, r.startY, r.startZ, goal, cfg, nullptr);
    }

    c->macroPlans.fetch_add(1, std::memory_order_relaxed);
    c->macroExpandedNodes.fetch_add(static_cast<uint64_t>(plan.nodesExpanded), std::memory_order_relaxed);

    const int32_t copyCount = (outWaypoints != nullptr && maxWaypoints > 0)
        ? std::min<int32_t>(static_cast<int32_t>(plan.waypoints.size()), maxWaypoints)
        : 0;
    if (copyCount > 0) {
        std::memcpy(outWaypoints, plan.waypoints.data(), static_cast<size_t>(copyCount) * sizeof(MacroWaypoint));
    }

    if (outSummary != nullptr) {
        auto* sum = static_cast<TungstenMacroSummaryPod*>(outSummary);
        sum->waypointCount = copyCount;
        sum->nodesExpanded = static_cast<int32_t>(plan.nodesExpanded);
        sum->elapsedMs     = plan.elapsedMs;
        sum->totalTicks    = plan.waypoints.empty() ? 0.0f : plan.waypoints.back().cumulativeTicks;
        sum->reachedGoal   = plan.reachedGoal ? 1u : 0u;
        sum->isPartial     = plan.usedPartial ? 1u : 0u;
        sum->pad[0] = 0; sum->pad[1] = 0;
    }

    return copyCount;
}

int32_t tungsten_step_mppi(
    void* ctx,
    const void* state,
    const void* refCorridor,
    int32_t refLen,
    const frankenstein::tungsten::MppiConfig* cfg,
    frankenstein::tungsten::MppiStepOutput* outStep,
    float* outFanXYZCost
) {
    if (ctx == nullptr || state == nullptr || cfg == nullptr || outStep == nullptr) {
        return -1;
    }
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::lock_guard<std::mutex> mppiLk(c->mppiMutex);
    std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
    return c->mppi.step(
        c->router,
        c->world,
        c->danger,
        state,
        static_cast<const float*>(refCorridor),
        refLen,
        *cfg,
        *outStep,
        outFanXYZCost,
        24u,
        &c->scene
    );
}

void tungsten_reset_mppi(void* ctx) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    std::lock_guard<std::mutex> mppiLk(c->mppiMutex);
    c->mppi.resetWarmStart();
}

int32_t tungsten_warmstart_trajectory(
    void* ctx,
    const void* startState,
    const void* guideWaypoints,
    int32_t guideLen,
    float goalX,
    float goalY,
    float goalZ,
    float budgetMs,
    uint8_t allowGpu
) {
    if (ctx == nullptr || startState == nullptr) return 0;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    const auto& start = *static_cast<const PlayerSimState*>(startState);
    const auto* guide = static_cast<const MacroWaypoint*>(guideWaypoints);
    const uint32_t gLen = (guide != nullptr && guideLen > 0) ? static_cast<uint32_t>(guideLen) : 0u;

    // Pick a local 9..12m physics subgoal along the macro guide (stopping before any block break/place step)
    // so TrajectoryPlanner simulates the exact launch trajectory + first parkour/turn within ~5-15ms!
    float subGoalX = goalX;
    float subGoalY = goalY;
    float subGoalZ = goalZ;
    uint32_t subGuideLen = gLen;
    if (gLen > 0) {
        uint32_t chosenIdx = gLen - 1u;
        for (uint32_t i = 0; i < gLen; ++i) {
            if (guide[i].toBreakCount > 0u || guide[i].toPlaceCount > 0u) {
                chosenIdx = (i > 0u) ? (i - 1u) : 0u;
                break;
            }
            const float wx = static_cast<float>(guide[i].x) + 0.5f;
            const float wz = static_cast<float>(guide[i].z) + 0.5f;
            const float dist = std::hypot(wx - start.x, wz - start.z);
            chosenIdx = i;
            if (dist >= 9.5f && guide[i].kind != MacroMoveKind::PARKOUR) {
                break;
            }
            if (dist >= 12.5f) {
                break;
            }
        }
        subGoalX = static_cast<float>(guide[chosenIdx].x) + 0.5f;
        subGoalY = static_cast<float>(guide[chosenIdx].y);
        subGoalZ = static_cast<float>(guide[chosenIdx].z) + 0.5f;
        subGuideLen = chosenIdx + 1u;
    }

    const float effBudget = std::clamp(budgetMs > 0.0f ? budgetMs : 18.0f, 3.0f, 80.0f);
    TrajectoryPlanResult simPlan;
    {
        std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
        simPlan = planPhysicsTrajectory(
            c->router,
            c->world,
            c->danger,
            start,
            guide,
            subGuideLen,
            subGoalX,
            subGoalY,
            subGoalZ,
            effBudget,
            allowGpu != 0u,
            &c->scene
        );
    }

    if (simPlan.controls.empty()) {
        return 0;
    }

    const bool suppressPitch = ((start.flags & PSF_SWIMMING) == 0u);
    std::vector<ControlInput> seeded = simPlan.controls;
    for (auto& u : seeded) {
        if (suppressPitch) u.pitchDelta = 0.0f;
        u.yawDelta = std::clamp(u.yawDelta, -22.0f, 22.0f);
    }

    // Pad short subgoal trajectories out to 24 ticks so H=16..24 MPPI nominalSeq_ doesn't reset due to length mismatch
    const bool subGoalIsFinal = (std::hypot(subGoalX - goalX, subGoalZ - goalZ) < 0.75f);
    while (seeded.size() < 24u) {
        ControlInput padU{};
        if (subGoalIsFinal) {
            padU.flags = CI_SNEAK;
        } else {
            padU.forward = 1;
            padU.flags = CI_SPRINT;
        }
        seeded.push_back(padU);
    }

    {
        std::lock_guard<std::mutex> mppiLk(c->mppiMutex);
        c->mppi.seedNominal(RolloutMode::PLAYER, seeded.data(), static_cast<uint32_t>(seeded.size()));
    }
    return static_cast<int32_t>(simPlan.controls.size());
}

void tungsten_get_telemetry(
    void* ctx,
    frankenstein::tungsten::ComputeTelemetry* outTelemetry
) {
    if (ctx == nullptr || outTelemetry == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    *outTelemetry = c->router.telemetry();
}

void tungsten_update_scene(void* ctx, const void* sceneBlob, int32_t byteLen) {
    if (ctx == nullptr) return;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    // Only reads the world (projectile pre-simulation); the scene swap is guarded by SceneSnapshot's own mutex,
    // so a running MPPI step never blocks the game-thread upload.
    std::shared_lock<std::shared_mutex> lk(c->worldMutex);
    if (sceneBlob == nullptr || byteLen <= 0) {
        c->scene.clear();
        return;
    }
    c->scene.rebuild(sceneBlob, static_cast<size_t>(byteLen), c->world);
}

int32_t tungsten_simulate_player_ticks(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* initialState,
    const frankenstein::tungsten::ControlInput* inputs,
    int32_t tickCount,
    uint8_t constantInput,
    int32_t ignoreEntityId,
    frankenstein::tungsten::PlayerSimState* outStates
) {
    if (ctx == nullptr || initialState == nullptr || inputs == nullptr || outStates == nullptr || tickCount <= 0) {
        return -1;
    }
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    const int32_t ticks = std::min(tickCount, MAX_FORWARD_SIM_TICKS);
    auto& scr = threadScratch();
    std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
    const CapturedPods pods = capturePods(c, *initialState, forwardSimChunkRadius(*initialState, ticks), false, scr);

    PlayerSimState s = *initialState;
    for (int32_t t = 0; t < ticks; ++t) {
        const ControlInput& u = (constantInput != 0u) ? inputs[0] : inputs[t];
        stepPlayerTick(s, u, pods.world, &pods.scene, ignoreEntityId);
        outStates[t] = s;
    }
    c->router.recordExternalSimTicks(static_cast<uint64_t>(ticks));
    return ticks;
}

int32_t tungsten_simulate_batch(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* starts, int32_t startCount,
    const frankenstein::tungsten::TungstenBatchJob* jobs, int32_t jobCount,
    const frankenstein::tungsten::ControlInput* inputs, int32_t inputCapacity,
    frankenstein::tungsten::PlayerSimState* outStates, int32_t outCapacity
) {
    if (ctx == nullptr || !batchArgsValid(starts, startCount, jobs, jobCount, inputs, inputCapacity, outStates, outCapacity)) {
        return -1;
    }
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    auto& scr = threadScratch();
    std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
    const SceneViewPod scenePod = c->scene.buildPod(scr.scene, false);
    std::deque<BatchWindow> windows; // deque: pods keep pointers into each window's vectors

    int64_t written = 0;
    for (int32_t i = 0; i < jobCount; ++i) {
        const TungstenBatchJob& j = jobs[i];
        PlayerSimState s = starts[j.startIndex];
        // Same window a single tungsten_simulate_player_ticks call builds for this start and tick count
        const int32_t ox = detail::fastFloor(s.x), oy = detail::fastFloor(s.y), oz = detail::fastFloor(s.z);
        const int32_t radius = forwardSimChunkRadius(s, j.ticks);
        const WorldViewPod* pod = nullptr;
        for (const auto& w : windows) {
            if (w.ox == ox && w.oy == oy && w.oz == oz && w.radius == radius) { pod = &w.pod; break; }
        }
        if (pod == nullptr) {
            windows.emplace_back();
            BatchWindow& w = windows.back();
            w.ox = ox; w.oy = oy; w.oz = oz; w.radius = radius;
            w.pod = c->world.buildWindowPod(ox, oy, oz, radius, w.handles, w.slabs);
            pod = &w.pod;
        }
        SimOverridesPod ov{};
        ov.flags = j.overrideFlags & (OV_JUMP_IMPULSE | OV_STEP_HEIGHT);
        ov.jumpImpulse = j.jumpImpulse;
        ov.stepHeight = j.stepHeight;
        if ((j.overrideFlags & OV_VELOCITY) != 0u) {
            s.vx = j.velX; s.vy = j.velY; s.vz = j.velZ;
        }
        const SimOverridesPod* ovPtr = (ov.flags != 0u) ? &ov : nullptr;
        if (j.model == 2) {
            for (int32_t t = 0; t < j.ticks; ++t) {
                stepBallisticTick(s, *pod, j.ballisticGravity, j.ballisticDrag, j.ballisticGroundFriction, j.halfWidth, j.height);
                outStates[j.outOffset + t] = s;
            }
            written += j.ticks;
            continue;
        }
        for (int32_t t = 0; t < j.ticks; ++t) {
            const ControlInput& u = inputs[j.inputOffset + std::min(t, j.inputCount - 1)];
            stepPlayerTick(s, u, *pod, &scenePod, j.ignoreEntityId, ovPtr);
            outStates[j.outOffset + t] = s;
        }
        written += j.ticks;
    }
    c->router.recordExternalSimTicks(static_cast<uint64_t>(written));
    return static_cast<int32_t>(written);
}

int32_t tungsten_query_hypotheses(
    void* ctx, const int32_t* entityIds, int32_t idCount, int32_t k,
    frankenstein::tungsten::PlayerSimState* outStarts, frankenstein::tungsten::ControlInput* outControls,
    float* outWeights, uint8_t* outKinds, int32_t* outCounts
) {
    if (ctx == nullptr || entityIds == nullptr || idCount <= 0 || k <= 0 || outStarts == nullptr ||
        outControls == nullptr || outWeights == nullptr || outKinds == nullptr || outCounts == nullptr) {
        return -1;
    }
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    auto& scr = threadScratch();
    std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
    const SceneViewPod scenePod = c->scene.buildPod(scr.scene, false);
    uint64_t simulated = 0;
    for (int32_t i = 0; i < idCount; ++i) {
        outCounts[i] = 0;
        outStarts[i] = PlayerSimState{};
        SceneTrackedPlayer cur{};
        if (!c->scene.trackedPlayer(entityIds[i], cur)) continue;
        TrackedHistoryEntry hist[TRACK_HISTORY_TICKS];
        const int32_t histCount = c->scene.historyFor(entityIds[i], hist, TRACK_HISTORY_TICKS);
        PlayerSimState start = stateFromTracked(cur);
        const WorldViewPod pod = c->world.buildWindowPod(
            detail::fastFloor(start.x), detail::fastFloor(start.y), detail::fastFloor(start.z), 2, scr.handles, scr.slabs);
        if (histCount > 0) {
            const TrackedHistoryEntry& last = hist[histCount - 1];
            storedVelocityFromDelta(start, last.dx, last.dy, last.dz, last.onGround != 0, pod);
        }
        outStarts[i] = start;
        Hypothesis hyps[HYP_MAX];
        const int32_t n = buildHypotheses(cur, hyps);
        weighHypotheses(hyps, n, cur, hist, histCount, pod, scenePod);
        if (histCount >= HYP_REPLAY_TICKS + 1) simulated += static_cast<uint64_t>(n * HYP_REPLAY_TICKS);
        const size_t base = static_cast<size_t>(i) * static_cast<size_t>(k);
        outCounts[i] = emitHypotheses(hyps, n, k, outControls + base, outWeights + base, outKinds + base);
    }
    c->router.recordExternalSimTicks(simulated);
    return idCount;
}

uint64_t tungsten_world_version(void* ctx) {
    if (ctx == nullptr) return 0;
    return static_cast<TungstenNativeContext*>(ctx)->world.editVersion();
}

uint8_t tungsten_world_changed_since(
    void* ctx, uint64_t version,
    int32_t minX, int32_t minY, int32_t minZ, int32_t maxX, int32_t maxY, int32_t maxZ
) {
    if (ctx == nullptr) return 1;
    return static_cast<TungstenNativeContext*>(ctx)->world.changedSince(version, minX, minY, minZ, maxX, maxY, maxZ) ? 1 : 0;
}

int32_t tungsten_query_projectiles(
    void* ctx,
    frankenstein::tungsten::TungstenProjectileSummaryPod* outSummaries,
    float* outPathXYZ,
    int32_t maxProjectiles,
    int32_t maxTicksPerProj
) {
    if (ctx == nullptr || outSummaries == nullptr || maxProjectiles <= 0) return 0;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    auto& scr = threadScratch();
    const SceneViewPod pod = c->scene.buildPod(scr.scene, true);

    const int32_t n = std::min<int32_t>(static_cast<int32_t>(pod.projectileCount), maxProjectiles);
    const int32_t pathTicks = std::max<int32_t>(0, maxTicksPerProj);
    const size_t stride = static_cast<size_t>(pathTicks + 1) * 3u;
    for (int32_t i = 0; i < n; ++i) {
        const auto& p = pod.projectiles[i];
        auto& sum = outSummaries[i];
        sum.entityId = p.entityId;
        sum.ownerId = p.ownerId;
        sum.kind = p.kind;
        sum.stopTick = p.stopTick;
        sum.radius = p.radius;
        sum.initialSpeed = p.initialSpeed;
        sum.pad[0] = 0u; sum.pad[1] = 0u;
        if (outPathXYZ != nullptr) {
            float* dst = outPathXYZ + static_cast<size_t>(i) * stride;
            for (int32_t t = 0; t <= pathTicks; ++t) {
                const int32_t src = std::min<int32_t>(t, MAX_PROJECTILE_SIM_TICKS);
                dst[t * 3 + 0] = p.posXYZ[src * 3 + 0];
                dst[t * 3 + 1] = p.posXYZ[src * 3 + 1];
                dst[t * 3 + 2] = p.posXYZ[src * 3 + 2];
            }
        }
    }
    return n;
}

int32_t tungsten_plan_evasion(
    void* ctx,
    const frankenstein::tungsten::PlayerSimState* startState,
    const frankenstein::tungsten::ControlInput* currentInput,
    uint8_t allowRotations,
    uint8_t allowJump,
    uint8_t allowSprint,
    float safeMargin,
    frankenstein::tungsten::TungstenDodgeResultPod* outResult
) {
    if (ctx == nullptr || startState == nullptr || outResult == nullptr) return -1;
    auto* c = static_cast<TungstenNativeContext*>(ctx);
    // Hazard flags are sticky outputs: a caller state that already carries them would mark every candidate unsafe
    PlayerSimState start = *startState;
    start.flags &= ~EVASION_UNSAFE_FLAGS;
    const float margin = std::clamp(safeMargin > 0.0f ? safeMargin : 1.25f, 0.3f, 4.0f);

    TungstenDodgeResultPod res{};
    res.targetYaw = start.yaw;
    res.hitTickWithoutDodge = -1;
    res.minClearance = 1.0e6f;
    res.terminalX = start.x; res.terminalY = start.y; res.terminalZ = start.z;

    auto& scr = threadScratch();
    std::shared_lock<std::shared_mutex> worldLk(c->worldMutex);
    const CapturedPods pods = capturePods(c, start, 3, true, scr);
    if (pods.scene.projectileCount == 0u) {
        *outResult = res;
        return 0;
    }

    int32_t window = 1;
    for (uint32_t i = 0; i < pods.scene.projectileCount; ++i) {
        window = std::max(window, pods.scene.projectiles[i].stopTick);
    }
    window = std::clamp(window, 1, MAX_PROJECTILE_SIM_TICKS);

    // 1. Baseline: keep the current movement keys (no rotation) for the whole projectile window.
    ControlInput hold = (currentInput != nullptr) ? *currentInput : ControlInput{};
    EvasionCandidate holdCand{};
    holdCand.forward = hold.forward;
    holdCand.strafe = hold.strafe;
    holdCand.sprint = (hold.flags & CI_SPRINT) != 0u;
    holdCand.jump = (hold.flags & CI_JUMP) != 0u;
    holdCand.yaw = start.yaw;
    const uint8_t passthrough = hold.flags & static_cast<uint8_t>(CI_FORCE_SAFE_WALK | CI_SNEAK);
    const EvasionOutcome baseline = rolloutCandidate(start, holdCand, passthrough, window, window, margin, pods);
    uint64_t simulated = static_cast<uint64_t>(window);

    if (baseline.minClearance >= margin) {
        res.minClearance = baseline.minClearance;
        res.terminalX = baseline.terminal.x; res.terminalY = baseline.terminal.y; res.terminalZ = baseline.terminal.z;
        c->router.recordExternalSimTicks(simulated);
        *outResult = res;
        return 0;
    }

    res.threatened = 1u;
    res.hitTickWithoutDodge = baseline.firstThreatTick;

    // 2. Candidate search: drive for horizon ticks, then coast so post-dodge falls / hazards are caught.
    const int32_t hitTick = std::max(1, baseline.firstThreatTick);
    const int32_t horizon = std::clamp(hitTick + 8, 12, 40);
    const int32_t total = std::max(horizon + EVASION_SETTLE_TICKS, std::min(window, 60));
    // Sneaking would slow every dodge to 30 %; only SafeWalk ledge clamping carries over.
    const uint8_t candFlags = hold.flags & static_cast<uint8_t>(CI_FORCE_SAFE_WALK);

    const auto cands = buildEvasionCandidates(start.yaw, allowRotations != 0u, allowJump != 0u, allowSprint != 0u);
    int32_t bestIdx = -1;
    float bestScore = -1.0e9f;
    EvasionOutcome bestOut{};
    for (size_t i = 0; i < cands.size(); ++i) {
        const EvasionOutcome o = rolloutCandidate(start, cands[i], candFlags, horizon, total, margin, pods);
        simulated += static_cast<uint64_t>(total);
        if (o.unsafe) continue;
        const float capped = std::min(o.minClearance, margin * 2.0f);
        const float score = capped * 10.0f + (o.minClearance >= EVASION_SAFE_DISTANCE ? 50.0f : 0.0f)
                          - candidateEffort(cands[i], start.yaw);
        if (score > bestScore) {
            bestScore = score;
            bestIdx = static_cast<int32_t>(i);
            bestOut = o;
        }
    }
    c->router.recordExternalSimTicks(simulated);

    if (bestIdx < 0) {
        // Every dodge walks into a hazard: report the threat, request timer help, keep the player still.
        res.needTimer = 1u;
        res.minClearance = baseline.minClearance;
        res.terminalX = baseline.terminal.x; res.terminalY = baseline.terminal.y; res.terminalZ = baseline.terminal.z;
        *outResult = res;
        return 1;
    }

    const EvasionCandidate& best = cands[static_cast<size_t>(bestIdx)];
    res.forward = best.forward;
    res.strafe = best.strafe;
    res.jump = best.jump ? 1u : 0u;
    res.sprint = (best.sprint && best.forward > 0) ? 1u : 0u;
    res.useYawOverride = best.rotate ? 1u : 0u;
    res.targetYaw = best.rotate ? best.yaw : start.yaw;
    res.evaded = (bestOut.minClearance > EVASION_CONTACT_EPS) ? 1u : 0u;
    res.needTimer = (bestOut.minClearance < margin * 0.8f) ? 1u : 0u;
    res.minClearance = bestOut.minClearance;
    res.terminalX = bestOut.terminal.x; res.terminalY = bestOut.terminal.y; res.terminalZ = bestOut.terminal.z;
    *outResult = res;
    return 1;
}

} // extern "C"
