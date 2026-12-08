#include "../../include/tungsten/ComputeBackend.hpp"
#include <thread>
#include <mutex>
#include <condition_variable>
#include <functional>
#include <chrono>

namespace frankenstein::tungsten {

namespace {

inline void evalSingleRollout(
    uint32_t k,
    const WorldViewPod& worldPod,
    const DangerPod& dangerPod,
    const TrajectoryRef& ref,
    const BatchRolloutRequest& req,
    const SceneViewPod* scenePod,
    int32_t ignoreEntityId
) noexcept {
    const uint32_t H = req.horizonTicks;
    const ControlInput* uSeq = req.controlSequences + static_cast<size_t>(k) * H;
    float* pathOut = (req.outSampledPathsXYZ != nullptr && k < req.maxExportedPaths)
        ? (req.outSampledPathsXYZ + static_cast<size_t>(k) * H * 3u)
        : nullptr;

    float totalCost = 0.0f;
    bool lethal = false;

    if (req.mode == RolloutMode::PLAYER) {
        const auto* initArr = static_cast<const PlayerSimState*>(req.initialStates);
        PlayerSimState s = req.singleInitialState ? initArr[0] : initArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSq(ref, s.x, s.y, s.z, prevArc);
        float prevYawDelta = 0.0f;

        for (uint32_t t = 0; t < H; ++t) {
            const ControlInput& u = uSeq[t];
            detail::applyExplosiveKnockbackForTick(s, scenePod, static_cast<int32_t>(t));
            stepPlayerTick(s, u, worldPod, scenePod, ignoreEntityId);
            if (pathOut != nullptr) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if ((s.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u ||
                s.y < ref.minSafeY || !worldPod.isInWindowWorld(detail::fastFloor(s.x), detail::fastFloor(s.z))) {
                lethal = true;
                break;
            }
            const float dFactor = dangerPod.costFactorBlock(
                detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
            if (dFactor >= static_cast<float>(DANGER_FORBID)) {
                lethal = true;
                break;
            }
            float curArc = 0.0f;
            const float trackSq = computeRibbonTrackSq(ref, s.x, s.y, s.z, curArc);
            const float dProg = curArc - prevArc;
            prevArc = curArc;
            const float arrowCost = (scenePod != nullptr && scenePod->projectileCount > 0)
                ? scenePod->projectileThreatCost(s.x, s.y, s.z, static_cast<int>(t + 1u), 0.6f, 1.8f)
                : dangerPod.arrowThreatCost(s.x, s.y, s.z, static_cast<int>(t + 1u), 0.6f, 1.8f);
            const float jerkYaw = u.yawDelta - prevYawDelta;
            prevYawDelta = u.yawDelta;
            const float ctrlCost = u.yawDelta * u.yawDelta + u.pitchDelta * u.pitchDelta + 0.15f * jerkYaw * jerkYaw;
            const float backwardCost = ref.wBackward * (((u.forward < 0) ? 1.0f : 0.0f) + ((u.strafe != 0) ? 0.5f : 0.0f));

            totalCost += ref.wTrack * trackSq
                       - ref.wProgress * dProg
                       + ref.wDanger * (dFactor - 1.0f)
                       + ref.wArrow * arrowCost
                       + ref.wControl * ctrlCost
                       + backwardCost;
        }

        // Optional coasting settle verification (ProjectileDodge.java:78 SETTLE_TICKS = 6)
        if (!lethal && ref.settleTicks > 0) {
            PlayerSimState coast = s;
            ControlInput zeroU{};
            for (uint32_t st = 0; st < ref.settleTicks; ++st) {
                detail::applyExplosiveKnockbackForTick(coast, scenePod, static_cast<int32_t>(H + st));
                stepPlayerTick(coast, zeroU, worldPod, scenePod, ignoreEntityId);
                if ((coast.flags & (PSF_HIT_LETHAL_HAZARD | PSF_TOUCHED_LAVA | PSF_FALL_DAMAGED)) != 0u ||
                    coast.y < ref.minSafeY ||
                    !worldPod.isInWindowWorld(detail::fastFloor(coast.x), detail::fastFloor(coast.z))) {
                    lethal = true;
                    break;
                }
            }
            // Reject mid-air unsupported fall over deep drop after coasting
            if (!lethal && (coast.flags & (PSF_ON_GROUND | PSF_TOUCHING_WATER | PSF_CLIMBING)) == 0u && coast.fallDistance > 3.2f) {
                lethal = true;
            }
        }

        if (!lethal) {
            const float dx = s.x - ref.goalX;
            const float dy = s.y - ref.goalY;
            const float dz = s.z - ref.goalZ;
            totalCost += ref.wTerminal * (dx * dx + dy * dy + dz * dz);
        } else {
            totalCost = LETHAL_ROLLOUT_COST;
        }

        if (req.outTerminalStates != nullptr) {
            static_cast<PlayerSimState*>(req.outTerminalStates)[k] = s;
        }
    } else if (req.mode == RolloutMode::BOAT) {
        const auto* initArr = static_cast<const BoatSimState*>(req.initialStates);
        BoatSimState s = req.singleInitialState ? initArr[0] : initArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSq(ref, s.x, s.y, s.z, prevArc);

        for (uint32_t t = 0; t < H; ++t) {
            const ControlInput& u = uSeq[t];
            stepBoatTick(s, u, worldPod, scenePod, ignoreEntityId);
            if (pathOut != nullptr) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if (s.hitHazard != 0u || s.y < ref.minSafeY ||
                !worldPod.isInWindowWorld(detail::fastFloor(s.x), detail::fastFloor(s.z))) {
                lethal = true;
                break;
            }
            const float dFactor = dangerPod.costFactorBlock(
                detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
            if (dFactor >= static_cast<float>(DANGER_FORBID)) {
                lethal = true;
                break;
            }
            float curArc = 0.0f;
            const float trackSq = computeRibbonTrackSq(ref, s.x, s.y, s.z, curArc);
            const float dProg = curArc - prevArc;
            prevArc = curArc;
            const float bumpPenalty = (s.collided != 0u) ? 25.0f : 0.0f;
            totalCost += ref.wTrack * trackSq
                       - ref.wProgress * dProg
                       + ref.wDanger * (dFactor - 1.0f)
                       + bumpPenalty;
        }

        if (!lethal) {
            const float dx = s.x - ref.goalX;
            const float dz = s.z - ref.goalZ;
            totalCost += ref.wTerminal * (dx * dx + dz * dz);
        } else {
            totalCost = LETHAL_ROLLOUT_COST;
        }

        if (req.outTerminalStates != nullptr) {
            static_cast<BoatSimState*>(req.outTerminalStates)[k] = s;
        }
    } else {
        const auto* initArr = static_cast<const ElytraSimState*>(req.initialStates);
        ElytraSimState s = req.singleInitialState ? initArr[0] : initArr[k];
        float prevArc = 0.0f;
        computeRibbonTrackSq(ref, s.x, s.y, s.z, prevArc);

        for (uint32_t t = 0; t < H; ++t) {
            const ControlInput& u = uSeq[t];
            stepElytraTick(s, u, worldPod, ref.minSafeY, scenePod, ignoreEntityId);
            if (pathOut != nullptr) {
                pathOut[t * 3u + 0u] = s.x;
                pathOut[t * 3u + 1u] = s.y;
                pathOut[t * 3u + 2u] = s.z;
            }
            if (s.collided != 0u || s.belowMinY != 0u ||
                !worldPod.isInWindowWorld(detail::fastFloor(s.x), detail::fastFloor(s.z))) {
                lethal = true;
                break;
            }
            const float dFactor = dangerPod.costFactorBlock(
                detail::fastFloor(s.x), detail::fastFloor(s.y), detail::fastFloor(s.z));
            if (dFactor >= static_cast<float>(DANGER_FORBID)) {
                lethal = true;
                break;
            }
            float curArc = 0.0f;
            const float trackSq = computeRibbonTrackSq(ref, s.x, s.y, s.z, curArc);
            const float dProg = curArc - prevArc;
            prevArc = curArc;
            const float ctrlCost = u.yawDelta * u.yawDelta + u.pitchDelta * u.pitchDelta +
                                   (((u.flags & CI_BOOST) != 0u) ? 65.0f : 0.0f);
            totalCost += ref.wTrack * trackSq
                       - ref.wProgress * dProg
                       + ref.wDanger * (dFactor - 1.0f)
                       + ref.wControl * ctrlCost;
        }

        if (!lethal) {
            const float dx = s.x - ref.goalX;
            const float dy = s.y - ref.goalY;
            const float dz = s.z - ref.goalZ;
            totalCost += ref.wTerminal * (dx * dx + dy * dy + dz * dz);
        } else {
            totalCost = LETHAL_ROLLOUT_COST;
        }

        if (req.outTerminalStates != nullptr) {
            static_cast<ElytraSimState*>(req.outTerminalStates)[k] = s;
        }
    }

    req.outCosts[k] = totalCost;
}

} // namespace

struct TungstenSimdBackend::PoolImpl {
    std::vector<std::thread> workers;
    std::mutex mtx;
    std::condition_variable cvStart;
    std::condition_variable cvDone;
    bool stop{false};
    uint64_t jobEpoch{0};
    uint32_t activeWorkers{0};
    std::function<void(uint32_t, uint32_t)> currentJob;

    explicit PoolImpl(uint32_t nThreads) {
        if (nThreads == 0) {
            const unsigned int hc = std::thread::hardware_concurrency();
            nThreads = hc > 2 ? std::min<unsigned int>(hc - 1u, 6u) : 2u;
        }
        workers.reserve(nThreads);
        for (uint32_t tid = 0; tid < nThreads; ++tid) {
            workers.emplace_back([this, tid, nThreads]() {
                uint64_t seenEpoch = 0;
                while (true) {
                    std::function<void(uint32_t, uint32_t)> job;
                    {
                        std::unique_lock<std::mutex> lk(mtx);
                        cvStart.wait(lk, [&]() { return stop || jobEpoch > seenEpoch; });
                        if (stop) return;
                        seenEpoch = jobEpoch;
                        job = currentJob;
                    }
                    job(tid, nThreads);
                    {
                        std::lock_guard<std::mutex> lk(mtx);
                        if (--activeWorkers == 0) {
                            cvDone.notify_one();
                        }
                    }
                }
            });
        }
    }

    ~PoolImpl() {
        {
            std::lock_guard<std::mutex> lk(mtx);
            stop = true;
        }
        cvStart.notify_all();
        for (auto& w : workers) {
            if (w.joinable()) w.join();
        }
    }

    void runParallel(uint32_t totalItems, const std::function<void(uint32_t, uint32_t)>& fn) {
        const uint32_t nThreads = static_cast<uint32_t>(workers.size());
        if (nThreads <= 1 || totalItems < 64u) {
            fn(0, 1);
            return;
        }
        {
            std::lock_guard<std::mutex> lk(mtx);
            currentJob = fn;
            activeWorkers = nThreads;
            ++jobEpoch;
        }
        cvStart.notify_all();
        std::unique_lock<std::mutex> lk(mtx);
        cvDone.wait(lk, [&]() { return activeWorkers == 0; });
    }
};

TungstenSimdBackend::TungstenSimdBackend(uint32_t workerThreads)
    : pool_(std::make_unique<PoolImpl>(workerThreads)) {}

TungstenSimdBackend::~TungstenSimdBackend() = default;

bool TungstenSimdBackend::evaluateBatch(
    const WorldViewPod& worldPod,
    const DangerPod& dangerPod,
    const TrajectoryRef& ref,
    const BatchRolloutRequest& req,
    const SceneViewPod* scenePod,
    int32_t ignoreEntityId
) {
    if (req.numRollouts == 0 || req.horizonTicks == 0 || req.initialStates == nullptr ||
        req.controlSequences == nullptr || req.outCosts == nullptr) {
        return false;
    }

    pool_->runParallel(req.numRollouts, [&](uint32_t tid, uint32_t numWorkers) {
        const uint32_t chunk = (req.numRollouts + numWorkers - 1u) / numWorkers;
        const uint32_t begin = tid * chunk;
        const uint32_t end = std::min(req.numRollouts, begin + chunk);
        for (uint32_t k = begin; k < end; ++k) {
            evalSingleRollout(k, worldPod, dangerPod, ref, req, scenePod, ignoreEntityId);
        }
    });
    return true;
}

#ifndef __APPLE__
// Non-Apple stub so SimdBackend.cpp links cleanly on Linux & Windows without MetalBackend.mm
struct TungstenMetalBackend::MetalImpl {};
TungstenMetalBackend::TungstenMetalBackend() = default;
TungstenMetalBackend::~TungstenMetalBackend() = default;
bool TungstenMetalBackend::isAvailable() const noexcept { return false; }
bool TungstenMetalBackend::evaluateBatch(
    const WorldMirror&, const WorldViewPod&, const DangerPod&, const TrajectoryRef&, const BatchRolloutRequest&,
    const SceneViewPod*, int32_t
) {
    return false;
}
#endif

TungstenComputeRouter::TungstenComputeRouter(uint32_t simdThreads)
    : simd_(simdThreads), metal_(std::make_unique<TungstenMetalBackend>()) {}

TungstenComputeRouter::~TungstenComputeRouter() = default;

bool TungstenComputeRouter::evaluateBatch(
    const WorldMirror& world,
    const DangerSnapshot& danger,
    const TrajectoryRef& ref,
    const BatchRolloutRequest& req,
    const SceneSnapshot* scene,
    int32_t ignoreEntityId
) {
    if (req.numRollouts == 0 || req.horizonTicks == 0) return false;
    const auto t0 = std::chrono::steady_clock::now();

    std::vector<uint32_t> secHandles;
    std::vector<const uint16_t*> slabPtrs;
    const WorldViewPod worldPod = world.buildWindowPod(
        ref.originX, ref.originY, ref.originZ, std::max<int32_t>(2, ref.chunkRadius), secHandles, slabPtrs);

    std::vector<DangerZone> zBuf;
    std::vector<DangerCapsule> pBuf;
    std::vector<DangerCapsule> mBuf;
    std::vector<DangerKeepAwayPoint> kBuf;
    std::vector<DangerProjectile> projBuf;
    const DangerPod dangerPod = danger.buildPod(zBuf, pBuf, mBuf, kBuf, projBuf);

    SceneScratchBuffers sceneScratch;
    SceneViewPod scenePodVal{};
    const SceneViewPod* scenePodPtr = nullptr;
    if (scene != nullptr) {
        scenePodVal = scene->buildPod(sceneScratch);
        scenePodPtr = &scenePodVal;
    }

    const uint64_t workTicks = static_cast<uint64_t>(req.numRollouts) * static_cast<uint64_t>(req.horizonTicks);
    bool ok = false;
    bool usedMetal = false;

    if (req.allowGpuDispatch && metal_ && metal_->isAvailable() && workTicks >= GPU_DISPATCH_MIN_TICKS) {
        ok = metal_->evaluateBatch(world, worldPod, dangerPod, ref, req, scenePodPtr, ignoreEntityId);
        if (ok) usedMetal = true;
    }
    if (!ok) {
        ok = simd_.evaluateBatch(worldPod, dangerPod, ref, req, scenePodPtr, ignoreEntityId);
    }

    const uint32_t elapsedUs = static_cast<uint32_t>(
        std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - t0).count());

    totalSimTicks_.fetch_add(workTicks, std::memory_order_relaxed);
    if (usedMetal) {
        metalSimTicks_.fetch_add(workTicks, std::memory_order_relaxed);
        metalDispatches_.fetch_add(1, std::memory_order_relaxed);
    } else {
        simdSimTicks_.fetch_add(workTicks, std::memory_order_relaxed);
        simdDispatches_.fetch_add(1, std::memory_order_relaxed);
    }
    lastDispatchMicros_.store(elapsedUs, std::memory_order_relaxed);
    activeSlabs_.store(worldPod.slabCount, std::memory_order_relaxed);
    return ok;
}

ComputeTelemetry TungstenComputeRouter::telemetry() const noexcept {
    ComputeTelemetry t{};
    t.totalSimTicks = totalSimTicks_.load(std::memory_order_relaxed);
    t.metalSimTicks = metalSimTicks_.load(std::memory_order_relaxed);
    t.simdSimTicks = simdSimTicks_.load(std::memory_order_relaxed);
    t.metalDispatches = metalDispatches_.load(std::memory_order_relaxed);
    t.simdDispatches = simdDispatches_.load(std::memory_order_relaxed);
    t.lastDispatchMicros = lastDispatchMicros_.load(std::memory_order_relaxed);
    t.activeSlabs = activeSlabs_.load(std::memory_order_relaxed);
    t.metalAvailable = (metal_ && metal_->isAvailable()) ? 1u : 0u;
    return t;
}

} // namespace frankenstein::tungsten
