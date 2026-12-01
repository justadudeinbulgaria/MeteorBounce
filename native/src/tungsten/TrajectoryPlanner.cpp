#include "../../include/tungsten/TrajectoryPlanner.hpp"
#include <chrono>
#include <cmath>
#include <algorithm>
#include <unordered_map>

namespace frankenstein::tungsten {

namespace {

constexpr uint32_t PRIM_HORIZON = 6u;
constexpr uint32_t PRIM_COUNT = 20u;
constexpr uint32_t MAX_FRONTIER_BATCH = 64u;

struct TrajNode {
    PlayerSimState state{};
    int32_t parentIdx{-1};
    uint32_t ticksFromParent{0};
    ControlInput primControls[PRIM_HORIZON]{};
    float gTicks{0.0f};
    float fScore{0.0f};
    uint32_t guideCursor{0};
};

inline uint64_t quantizeStateKey(const PlayerSimState& s) noexcept {
    // 0.25-block XYZ + 30-deg yaw + grounded bit bucket
    const uint64_t qx = static_cast<uint64_t>(static_cast<int32_t>(std::floor(s.x * 4.0f))) & 0xFFFFFULL;
    const uint64_t qy = static_cast<uint64_t>(static_cast<int32_t>(std::floor(s.y * 4.0f))) & 0xFFFULL;
    const uint64_t qz = static_cast<uint64_t>(static_cast<int32_t>(std::floor(s.z * 4.0f))) & 0xFFFFFULL;
    const uint64_t qyaw = static_cast<uint64_t>(static_cast<int32_t>(std::floor((s.yaw + 180.0f) / 30.0f))) & 0xFULL;
    const uint64_t grd = ((s.flags & PSF_ON_GROUND) != 0u) ? 1ULL : 0ULL;
    return (qx << 44) | (qz << 24) | (qy << 12) | (qyaw << 1) | grd;
}

inline float desiredYawTo(float sx, float sz, float tx, float tz) noexcept {
    const float dx = tx - sx;
    const float dz = tz - sz;
    return static_cast<float>(std::atan2(-dx, dz) * (180.0 / 3.14159265358979323846));
}

// Generates 20 structured 6-tick motion primitives steered relative to targetYaw
inline void buildPrimitivesForNode(
    const PlayerSimState& s,
    float targetYaw,
    ControlInput outSeqs[PRIM_COUNT][PRIM_HORIZON]
) noexcept {
    const float yawErr = detail::wrapDegreesF(targetYaw - s.yaw);
    static constexpr float YAW_OFFSETS[5] = {0.0f, -12.0f, 12.0f, -28.0f, 28.0f};

    uint32_t idx = 0;
    for (int yi = 0; yi < 5; ++yi) {
        const float aimErr = detail::wrapDegreesF(yawErr + YAW_OFFSETS[yi]);
        // Mode A: pure sprint toward targetYaw + offset
        for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
            ControlInput u{};
            u.forward = 1;
            u.flags = CI_SPRINT;
            u.yawDelta = (t == 0) ? std::clamp(aimErr, -25.0f, 25.0f)
                       : ((t == 1) ? std::clamp(aimErr - std::clamp(aimErr, -25.0f, 25.0f), -25.0f, 25.0f) : 0.0f);
            outSeqs[idx][t] = u;
        }
        ++idx;

        // Mode B: sprint + immediate jump on tick 0
        for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
            outSeqs[idx][t] = outSeqs[idx - 1][t];
            if (t == 0) outSeqs[idx][t].flags |= CI_JUMP;
        }
        ++idx;

        // Mode C: sprint + delayed ledge jump on tick 2 (hits runway edge cleanly!)
        for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
            outSeqs[idx][t] = outSeqs[idx - 2][t];
            if (t == 2) outSeqs[idx][t].flags |= CI_JUMP;
        }
        ++idx;

        // Mode D: sprint + delayed jump on tick 4, continuous water swim-rise,
        //         or (when yi == 4 and grounded at low speed) 6-tick runway backup to build parkour momentum!
        if (yi == 4 && (s.flags & PSF_ON_GROUND) != 0u && (s.flags & PSF_TOUCHING_WATER) == 0u &&
            std::hypot(s.vx, s.vz) < 0.16f) {
            for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
                ControlInput u{};
                u.forward = -1;
                u.yawDelta = (t == 0) ? std::clamp(yawErr, -25.0f, 25.0f)
                           : ((t == 1) ? std::clamp(yawErr - std::clamp(yawErr, -25.0f, 25.0f), -25.0f, 25.0f) : 0.0f);
                outSeqs[idx][t] = u;
            }
        } else {
            for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
                outSeqs[idx][t] = outSeqs[idx - 3][t];
                if ((s.flags & PSF_TOUCHING_WATER) != 0u || t == 4) {
                    outSeqs[idx][t].flags |= CI_JUMP;
                }
            }
        }
        ++idx;
    }
}

} // namespace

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
    float budgetMs,
    bool allowGpu,
    const SceneSnapshot* scene
) {
    const auto t0 = std::chrono::steady_clock::now();
    TrajectoryPlanResult res{};

    TrajectoryRef ref{};
    ref.originX = static_cast<int32_t>(std::floor(start.x));
    ref.originY = static_cast<int32_t>(std::floor(start.y));
    ref.originZ = static_cast<int32_t>(std::floor(start.z));
    ref.chunkRadius = 4;
    ref.goalX = goalX;
    ref.goalY = goalY;
    ref.goalZ = goalZ;
    ref.minSafeY = static_cast<float>(world.minY());

    // Build polyline ribbon from start -> guide -> goal
    ref.refXYZ[0][0] = start.x;
    ref.refXYZ[0][1] = start.y;
    ref.refXYZ[0][2] = start.z;
    ref.refXYZ[0][3] = 0.0f;
    uint32_t rp = 1;
    if (guide != nullptr && guideLen > 0) {
        for (uint32_t i = 0; i < guideLen && rp + 1 < MAX_REF_POLYLINE_POINTS; ++i) {
            const float wx = static_cast<float>(guide[i].x) + 0.5f;
            const float wy = static_cast<float>(guide[i].y);
            const float wz = static_cast<float>(guide[i].z) + 0.5f;
            const float dx = wx - ref.refXYZ[rp - 1][0];
            const float dy = wy - ref.refXYZ[rp - 1][1];
            const float dz = wz - ref.refXYZ[rp - 1][2];
            ref.refXYZ[rp][0] = wx;
            ref.refXYZ[rp][1] = wy;
            ref.refXYZ[rp][2] = wz;
            ref.refXYZ[rp][3] = ref.refXYZ[rp - 1][3] + std::sqrt(dx * dx + dy * dy + dz * dz);
            ++rp;
        }
    }
    {
        const float dx = goalX - ref.refXYZ[rp - 1][0];
        const float dy = goalY - ref.refXYZ[rp - 1][1];
        const float dz = goalZ - ref.refXYZ[rp - 1][2];
        ref.refXYZ[rp][0] = goalX;
        ref.refXYZ[rp][1] = goalY;
        ref.refXYZ[rp][2] = goalZ;
        ref.refXYZ[rp][3] = ref.refXYZ[rp - 1][3] + std::sqrt(dx * dx + dy * dy + dz * dz);
        ++rp;
    }
    ref.refCount = rp;

    std::vector<TrajNode> pool;
    pool.reserve(2048);

    auto heuristicTicks = [&](const PlayerSimState& s) noexcept -> float {
        const float dx = goalX - s.x;
        const float dy = goalY - s.y;
        const float dz = goalZ - s.z;
        return std::sqrt(dx * dx + dz * dz + 0.5f * dy * dy) * 3.4f;
    };

    TrajNode root{};
    root.state = start;
    root.fScore = heuristicTicks(start);
    pool.push_back(root);

    std::vector<int32_t> openHeap{0};
    auto cmpF = [&](int32_t a, int32_t b) noexcept {
        return pool[a].fScore > pool[b].fScore;
    };

    std::unordered_map<uint64_t, float> bestCellG;
    bestCellG.reserve(4096);
    bestCellG[quantizeStateKey(start)] = 0.0f;

    int32_t solvedIdx = -1;
    int32_t bestFallbackIdx = 0;
    float bestFallbackDist = std::hypot(start.x - goalX, start.z - goalZ);

    std::vector<PlayerSimState> batchInit;
    std::vector<ControlInput> batchControls;
    std::vector<float> batchCosts;
    std::vector<PlayerSimState> batchTerm;
    std::vector<int32_t> batchParentNode;

    std::vector<uint32_t> windowHandles;
    std::vector<const uint16_t*> windowSlabs;
    const WorldViewPod localPod = world.buildWindowPod(ref.originX, ref.originY, ref.originZ, 4, windowHandles, windowSlabs);
    SceneScratchBuffers sceneScratch;
    SceneViewPod scenePodVal{};
    const SceneViewPod* scenePod = nullptr;
    if (scene != nullptr) {
        scenePodVal = scene->buildPod(sceneScratch);
        scenePod = &scenePodVal;
    }

    while (!openHeap.empty() && solvedIdx < 0) {
        const float elapsed = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - t0).count();
        if (elapsed >= budgetMs) break;

        const uint32_t B = std::min<uint32_t>(static_cast<uint32_t>(openHeap.size()), MAX_FRONTIER_BATCH);
        const uint32_t K = B * PRIM_COUNT;

        batchInit.resize(K);
        batchControls.resize(static_cast<size_t>(K) * PRIM_HORIZON);
        batchCosts.resize(K);
        batchTerm.resize(K);
        batchParentNode.resize(B);

        for (uint32_t b = 0; b < B; ++b) {
            std::pop_heap(openHeap.begin(), openHeap.end(), cmpF);
            const int32_t nIdx = openHeap.back();
            openHeap.pop_back();
            batchParentNode[b] = nIdx;

            const TrajNode& parent = pool[nIdx];
            float tx = goalX, tz = goalZ;
            if (guide != nullptr && parent.guideCursor < guideLen) {
                tx = static_cast<float>(guide[parent.guideCursor].x) + 0.5f;
                tz = static_cast<float>(guide[parent.guideCursor].z) + 0.5f;
            }
            const float tYaw = desiredYawTo(parent.state.x, parent.state.z, tx, tz);
            ControlInput prims[PRIM_COUNT][PRIM_HORIZON];
            buildPrimitivesForNode(parent.state, tYaw, prims);

            for (uint32_t m = 0; m < PRIM_COUNT; ++m) {
                const uint32_t k = b * PRIM_COUNT + m;
                batchInit[k] = parent.state;
                for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
                    batchControls[static_cast<size_t>(k) * PRIM_HORIZON + t] = prims[m][t];
                }
            }
        }

        BatchRolloutRequest req{};
        req.mode = RolloutMode::PLAYER;
        req.numRollouts = K;
        req.horizonTicks = PRIM_HORIZON;
        req.singleInitialState = false;
        req.allowGpuDispatch = allowGpu;
        req.initialStates = batchInit.data();
        req.controlSequences = batchControls.data();
        req.outCosts = batchCosts.data();
        req.outTerminalStates = batchTerm.data();

        router.evaluateBatch(world, danger, ref, req, scene);
        ++res.wavesDispatched;
        res.rolloutsSimulated += K;

        for (uint32_t b = 0; b < B && solvedIdx < 0; ++b) {
            const int32_t pIdx = batchParentNode[b];
            for (uint32_t m = 0; m < PRIM_COUNT; ++m) {
                const uint32_t k = b * PRIM_COUNT + m;
                if (batchCosts[k] >= LETHAL_ROLLOUT_COST * 0.5f) continue;

                const PlayerSimState& term = batchTerm[k];
                const float distGoalXZ = std::hypot(term.x - goalX, term.z - goalZ);
                const float distGoalY  = std::abs(term.y - goalY);

                uint32_t nextCursor = pool[pIdx].guideCursor;
                while (guide != nullptr && nextCursor < guideLen) {
                    const float gx = static_cast<float>(guide[nextCursor].x) + 0.5f;
                    const float gz = static_cast<float>(guide[nextCursor].z) + 0.5f;
                    if (std::hypot(term.x - gx, term.z - gz) < 1.35f) ++nextCursor;
                    else break;
                }

                // Check if any sub-tick inside this primitive already crossed within < 0.45f of goal!
                PlayerSimState probe = pool[pIdx].state;
                uint32_t usedTicks = PRIM_HORIZON;
                bool hitGoal = false;
                for (uint32_t t = 0; t < PRIM_HORIZON; ++t) {
                    stepPlayerTick(probe, batchControls[static_cast<size_t>(k) * PRIM_HORIZON + t], localPod, scenePod);
                    if ((probe.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u) break;
                    if (std::hypot(probe.x - goalX, probe.z - goalZ) < 0.42f && std::abs(probe.y - goalY) < 1.25f) {
                        usedTicks = t + 1u;
                        hitGoal = true;
                        break;
                    }
                }

                const float newG = pool[pIdx].gTicks + static_cast<float>(usedTicks);
                if (!hitGoal && distGoalXZ < 0.42f && distGoalY < 1.25f) {
                    hitGoal = true;
                }

                if (!hitGoal) {
                    const uint64_t qKey = quantizeStateKey(term);
                    auto it = bestCellG.find(qKey);
                    if (it != bestCellG.end() && it->second <= newG + 0.1f) {
                        continue;
                    }
                    bestCellG[qKey] = newG;
                }

                TrajNode child{};
                child.state = hitGoal ? probe : term;
                child.parentIdx = pIdx;
                child.ticksFromParent = usedTicks;
                for (uint32_t t = 0; t < usedTicks; ++t) {
                    child.primControls[t] = batchControls[static_cast<size_t>(k) * PRIM_HORIZON + t];
                }
                child.gTicks = newG;
                child.guideCursor = nextCursor;
                child.fScore = newG + heuristicTicks(child.state) + 0.05f * std::max(0.0f, batchCosts[k]);

                const int32_t cIdx = static_cast<int32_t>(pool.size());
                pool.push_back(child);

                if (distGoalXZ < bestFallbackDist) {
                    bestFallbackDist = distGoalXZ;
                    bestFallbackIdx = cIdx;
                }
                if (hitGoal) {
                    solvedIdx = cIdx;
                    break;
                }

                openHeap.push_back(cIdx);
                std::push_heap(openHeap.begin(), openHeap.end(), cmpF);
            }
        }
    }

    const int32_t finalIdx = (solvedIdx >= 0) ? solvedIdx : bestFallbackIdx;
    res.solved = (solvedIdx >= 0);

    if (finalIdx > 0) {
        std::vector<int32_t> chain;
        int32_t cur = finalIdx;
        while (cur > 0) {
            chain.push_back(cur);
            cur = pool[cur].parentIdx;
        }
        std::reverse(chain.begin(), chain.end());

        PlayerSimState sim = start;
        res.states.push_back(sim);
        for (int32_t nIdx : chain) {
            const TrajNode& seg = pool[nIdx];
            for (uint32_t t = 0; t < seg.ticksFromParent; ++t) {
                res.controls.push_back(seg.primControls[t]);
                stepPlayerTick(sim, seg.primControls[t], localPod, scenePod);
                res.states.push_back(sim);
            }
        }
    }

    res.elapsedMs = std::chrono::duration<float, std::milli>(std::chrono::steady_clock::now() - t0).count();
    return res;
}

} // namespace frankenstein::tungsten
