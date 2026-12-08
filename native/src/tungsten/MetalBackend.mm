#ifdef __APPLE__

#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#include "../../include/tungsten/ComputeBackend.hpp"
#include <unordered_map>
#include <mutex>
#include <cstring>
#include <iostream>

namespace frankenstein::tungsten {

namespace {

struct GpuWorldUniformsHost {
    int32_t minY;
    int32_t height;
    int32_t minChunkX;
    int32_t minChunkZ;
    int32_t gridChunksX;
    int32_t gridChunksZ;
    int32_t sectionsPerChunk;
    uint32_t archetypeCount;
    uint32_t slabCount;
    uint32_t mode;
    uint32_t numRollouts;
    uint32_t horizonTicks;
    uint32_t singleInitialState;
    uint32_t writeTerminalStates;
    uint32_t maxExportedPaths;
    uint32_t settleTicks;

    float goalX;
    float goalY;
    float goalZ;
    float minSafeY;
    float wTrack;
    float wProgress;
    float wDanger;
    float wArrow;
    float wControl;
    float wTerminal;
    float wBackward;

    uint32_t refCount;
    uint32_t zoneCount;
    uint32_t playerCapCount;
    uint32_t mobCapCount;
    uint32_t keepAwayCount;
    uint32_t projectileCount;

    uint32_t hasScene;
    uint32_t ultrawarm;
    int32_t ignoreEntityId;
    uint32_t sceneColliderCount;
    uint32_t sceneFluidCellCount;
    uint32_t scenePushEntityCount;
    uint32_t sceneProjectileCount;
    uint32_t sceneExplosiveCount;
    float borderMinX;
    float borderMaxX;
    float borderMinZ;
    float borderMaxZ;
    uint32_t padUni[3];

    float refXYZ[64][4];
};
static_assert(offsetof(GpuWorldUniformsHost, refXYZ) == 192, "GpuWorldUniformsHost must match GpuWorldUniforms MSL layout");

struct GpuDangerZoneHost {
    int32_t minX, minY, minZ;
    int32_t maxX, maxY, maxZ;
    uint32_t isSphere;
    float factor;
};

struct SlabAddressTableHost {
    uint64_t slabs[MAX_GPU_SLABS]{};
};

static const char* kTungstenMslSource =
#include "MetalKernels.metal.inc"
;

} // namespace

struct TungstenMetalBackend::MetalImpl {
    id<MTLDevice> device{nil};
    id<MTLCommandQueue> queue{nil};
    id<MTLComputePipelineState> pipeline{nil};
    bool available{false};

    std::mutex dispatchMtx;
    uint64_t cachedMirrorEpoch{0};
    std::unordered_map<const uint16_t*, id<MTLBuffer>> zeroCopySlabCache;

    id<MTLBuffer> bufUniforms{nil};
    id<MTLBuffer> bufSectionHandles{nil};
    id<MTLBuffer> bufSlabTable{nil};
    id<MTLBuffer> bufArchetypes{nil};
    id<MTLBuffer> bufInitialStates{nil};
    id<MTLBuffer> bufControls{nil};
    id<MTLBuffer> bufOutCosts{nil};
    id<MTLBuffer> bufOutTerminals{nil};
    id<MTLBuffer> bufOutPaths{nil};
    id<MTLBuffer> bufZones{nil};
    id<MTLBuffer> bufPCaps{nil};
    id<MTLBuffer> bufMCaps{nil};
    id<MTLBuffer> bufKeep{nil};
    id<MTLBuffer> bufProjs{nil};
    id<MTLBuffer> bufSceneColliders{nil};
    id<MTLBuffer> bufSceneFluidCells{nil};
    id<MTLBuffer> bufScenePushEntities{nil};
    id<MTLBuffer> bufSceneProjs{nil};
    id<MTLBuffer> bufSceneExplosives{nil};

    id<MTLBuffer> ensureSharedBuffer(id<MTLBuffer> __strong &slot, size_t minBytes) {
        const size_t reqBytes = std::max<size_t>(minBytes, 64u);
        if (slot == nil || [slot length] < reqBytes) {
            const size_t allocBytes = ((reqBytes + 4095u) / 4096u) * 4096u;
            slot = [device newBufferWithLength:allocBytes options:MTLResourceStorageModeShared];
        }
        return slot;
    }

    MetalImpl() {
        @autoreleasepool {
            device = MTLCreateSystemDefaultDevice();
            if (device == nil) return;

            queue = [device newCommandQueue];
            if (queue == nil) return;

            MTLCompileOptions* opts = [[MTLCompileOptions alloc] init];
            if (@available(macOS 13.0, *)) {
                opts.languageVersion = MTLLanguageVersion3_0;
            }
            if (@available(macOS 15.0, *)) {
                opts.mathMode = MTLMathModeFast;
            } else {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
                opts.fastMathEnabled = YES;
#pragma clang diagnostic pop
            }

            NSError* err = nil;
            NSString* src = [NSString stringWithUTF8String:kTungstenMslSource];
            id<MTLLibrary> lib = [device newLibraryWithSource:src options:opts error:&err];
            if (lib == nil) {
                std::cerr << "[TungstenMetal] Shader compile failed: "
                          << (err ? [[err localizedDescription] UTF8String] : "unknown") << "\n";
                return;
            }

            id<MTLFunction> fn = [lib newFunctionWithName:@"tungstenEvaluateRollouts"];
            if (fn == nil) return;

            pipeline = [device newComputePipelineStateWithFunction:fn error:&err];
            if (pipeline == nil) {
                std::cerr << "[TungstenMetal] Pipeline state failed: "
                          << (err ? [[err localizedDescription] UTF8String] : "unknown") << "\n";
                return;
            }
            available = true;
        }
    }
};

TungstenMetalBackend::TungstenMetalBackend()
    : impl_(std::make_unique<MetalImpl>()) {}

TungstenMetalBackend::~TungstenMetalBackend() = default;

bool TungstenMetalBackend::isAvailable() const noexcept {
    return impl_ && impl_->available;
}

bool TungstenMetalBackend::evaluateBatch(
    const WorldMirror& world,
    const WorldViewPod& worldPod,
    const DangerPod& dangerPod,
    const TrajectoryRef& ref,
    const BatchRolloutRequest& req,
    const SceneViewPod* scenePod,
    int32_t ignoreEntityId
) {
    if (!isAvailable() || worldPod.slabCount > MAX_GPU_SLABS) return false;
    if (req.numRollouts == 0 || req.horizonTicks == 0) return false;

    std::lock_guard<std::mutex> lock(impl_->dispatchMtx);
    @autoreleasepool {
        // 1. Populate uniforms
        GpuWorldUniformsHost uni{};
        uni.minY = worldPod.minY;
        uni.height = worldPod.height;
        uni.minChunkX = worldPod.minChunkX;
        uni.minChunkZ = worldPod.minChunkZ;
        uni.gridChunksX = worldPod.gridChunksX;
        uni.gridChunksZ = worldPod.gridChunksZ;
        uni.sectionsPerChunk = worldPod.sectionsPerChunk;
        uni.archetypeCount = worldPod.archetypeCount;
        uni.slabCount = worldPod.slabCount;
        uni.mode = static_cast<uint32_t>(req.mode);
        uni.numRollouts = req.numRollouts;
        uni.horizonTicks = req.horizonTicks;
        uni.singleInitialState = req.singleInitialState ? 1u : 0u;
        uni.writeTerminalStates = (req.outTerminalStates != nullptr) ? 1u : 0u;
        uni.maxExportedPaths = (req.outSampledPathsXYZ != nullptr) ? req.maxExportedPaths : 0u;
        uni.settleTicks = ref.settleTicks;

        uni.goalX = ref.goalX;
        uni.goalY = ref.goalY;
        uni.goalZ = ref.goalZ;
        uni.minSafeY = ref.minSafeY;
        uni.wTrack = ref.wTrack;
        uni.wProgress = ref.wProgress;
        uni.wDanger = ref.wDanger;
        uni.wArrow = ref.wArrow;
        uni.wControl = ref.wControl;
        uni.wTerminal = ref.wTerminal;
        uni.wBackward = ref.wBackward;

        uni.refCount = std::min(ref.refCount, MAX_REF_POLYLINE_POINTS);
        uni.zoneCount = dangerPod.zoneCount;
        uni.playerCapCount = dangerPod.playerCapsuleCount;
        uni.mobCapCount = dangerPod.mobCapsuleCount;
        uni.keepAwayCount = dangerPod.keepAwayCount;
        uni.projectileCount = dangerPod.projectileCount;

        if (scenePod != nullptr) {
            uni.hasScene = 1u;
            uni.ultrawarm = scenePod->ultrawarm;
            uni.ignoreEntityId = scenePod->effectiveIgnore(ignoreEntityId);
            uni.sceneColliderCount = scenePod->colliderCount;
            uni.sceneFluidCellCount = scenePod->fluidCellCount;
            uni.scenePushEntityCount = scenePod->pushEntityCount;
            uni.sceneProjectileCount = scenePod->projectileCount;
            uni.sceneExplosiveCount = scenePod->explosiveCount;
            uni.borderMinX = static_cast<float>(scenePod->borderMinX);
            uni.borderMaxX = static_cast<float>(scenePod->borderMaxX);
            uni.borderMinZ = static_cast<float>(scenePod->borderMinZ);
            uni.borderMaxZ = static_cast<float>(scenePod->borderMaxZ);
        } else {
            uni.hasScene = 0u;
            uni.borderMinX = -3.0e7f;
            uni.borderMaxX =  3.0e7f;
            uni.borderMinZ = -3.0e7f;
            uni.borderMaxZ =  3.0e7f;
        }
        std::memcpy(uni.refXYZ, ref.refXYZ, sizeof(uni.refXYZ));

        id<MTLBuffer> bUni = impl_->ensureSharedBuffer(impl_->bufUniforms, sizeof(GpuWorldUniformsHost));
        std::memcpy([bUni contents], &uni, sizeof(GpuWorldUniformsHost));

        // 2. Window section handles + archetypes
        const size_t secCount = static_cast<size_t>(worldPod.gridChunksX) *
                                static_cast<size_t>(worldPod.gridChunksZ) *
                                static_cast<size_t>(worldPod.sectionsPerChunk);
        id<MTLBuffer> bSec = impl_->ensureSharedBuffer(impl_->bufSectionHandles, secCount * sizeof(uint32_t));
        if (secCount > 0 && worldPod.windowSectionHandles != nullptr) {
            std::memcpy([bSec contents], worldPod.windowSectionHandles, secCount * sizeof(uint32_t));
        }

        const size_t archBytes = static_cast<size_t>(worldPod.archetypeCount) * sizeof(VoxelPhysicsProps);
        id<MTLBuffer> bArch = impl_->ensureSharedBuffer(impl_->bufArchetypes, archBytes);
        std::memcpy([bArch contents], world.archetypeTablePtr(), archBytes);

        // 3. Map only 16KB-aligned 512KB WorldMirror slabs referenced by the active local window zero-copy
        if (impl_->cachedMirrorEpoch != worldPod.mirrorEpoch) {
            impl_->zeroCopySlabCache.clear();
            impl_->cachedMirrorEpoch = worldPod.mirrorEpoch;
        }
        SlabAddressTableHost slabTable{};
        std::vector<uint8_t> slabUsed(worldPod.slabCount, 0u);
        if (secCount > 0 && worldPod.windowSectionHandles != nullptr) {
            for (size_t i = 0; i < secCount; ++i) {
                const uint32_t h = worldPod.windowSectionHandles[i];
                if (h == 0u) continue;
                const uint32_t sIdx = (h - 1u) >> 6u;
                if (sIdx < worldPod.slabCount) {
                    slabUsed[sIdx] = 1u;
                }
            }
        }
        std::vector<id<MTLBuffer>> activeSlabBufs;
        activeSlabBufs.reserve(64);
        for (uint32_t s = 0; s < worldPod.slabCount; ++s) {
            if (!slabUsed[s]) continue;
            const uint16_t* ptr = worldPod.slabPointers[s];
            id<MTLBuffer> sBuf = nil;
            auto it = impl_->zeroCopySlabCache.find(ptr);
            if (it != impl_->zeroCopySlabCache.end()) {
                sBuf = it->second;
            } else {
                sBuf = [impl_->device newBufferWithBytesNoCopy:const_cast<uint16_t*>(ptr)
                                                        length:TUNGSTEN_SLAB_BYTES
                                                       options:MTLResourceStorageModeShared
                                                   deallocator:nil];
                if (sBuf == nil) return false;
                impl_->zeroCopySlabCache[ptr] = sBuf;
            }
            if (@available(macOS 13.0, *)) {
                slabTable.slabs[s] = [sBuf gpuAddress];
            } else {
                return false;
            }
            activeSlabBufs.push_back(sBuf);
        }
        id<MTLBuffer> bSlabTbl = impl_->ensureSharedBuffer(impl_->bufSlabTable, sizeof(SlabAddressTableHost));
        std::memcpy([bSlabTbl contents], &slabTable, sizeof(SlabAddressTableHost));

        // 4. Initial states & control sequences (all 3 state types are 64 bytes!)
        constexpr size_t STATE_BYTES = 64u;
        const size_t initBytes = (req.singleInitialState ? 1u : static_cast<size_t>(req.numRollouts)) * STATE_BYTES;
        id<MTLBuffer> bInit = impl_->ensureSharedBuffer(impl_->bufInitialStates, initBytes);
        std::memcpy([bInit contents], req.initialStates, initBytes);

        const size_t ctrlBytes = static_cast<size_t>(req.numRollouts) * static_cast<size_t>(req.horizonTicks) * sizeof(ControlInput);
        id<MTLBuffer> bCtrl = impl_->ensureSharedBuffer(impl_->bufControls, ctrlBytes);
        std::memcpy([bCtrl contents], req.controlSequences, ctrlBytes);

        // 5. Output buffers
        const size_t costBytes = static_cast<size_t>(req.numRollouts) * sizeof(float);
        id<MTLBuffer> bCost = impl_->ensureSharedBuffer(impl_->bufOutCosts, costBytes);

        const size_t termBytes = (req.outTerminalStates != nullptr)
            ? (static_cast<size_t>(req.numRollouts) * STATE_BYTES)
            : 64u;
        id<MTLBuffer> bTerm = impl_->ensureSharedBuffer(impl_->bufOutTerminals, termBytes);

        const size_t pathBytes = (req.outSampledPathsXYZ != nullptr && req.maxExportedPaths > 0)
            ? (static_cast<size_t>(req.maxExportedPaths) * static_cast<size_t>(req.horizonTicks) * 3u * sizeof(float))
            : 64u;
        id<MTLBuffer> bPaths = impl_->ensureSharedBuffer(impl_->bufOutPaths, pathBytes);

        // 6. Danger buffers
        id<MTLBuffer> bZones = impl_->ensureSharedBuffer(
            impl_->bufZones, std::max<size_t>(1u, dangerPod.zoneCount) * sizeof(GpuDangerZoneHost));
        if (dangerPod.zoneCount > 0) {
            auto* dst = static_cast<GpuDangerZoneHost*>([bZones contents]);
            for (uint32_t i = 0; i < dangerPod.zoneCount; ++i) {
                const auto& z = dangerPod.zones[i];
                dst[i] = {z.minX, z.minY, z.minZ, z.maxX, z.maxY, z.maxZ, z.isSphere, static_cast<float>(z.factor)};
            }
        }
        id<MTLBuffer> bPCaps = impl_->ensureSharedBuffer(
            impl_->bufPCaps, std::max<size_t>(1u, dangerPod.playerCapsuleCount) * sizeof(DangerCapsule));
        if (dangerPod.playerCapsuleCount > 0) {
            std::memcpy([bPCaps contents], dangerPod.playerCapsules, dangerPod.playerCapsuleCount * sizeof(DangerCapsule));
        }
        id<MTLBuffer> bMCaps = impl_->ensureSharedBuffer(
            impl_->bufMCaps, std::max<size_t>(1u, dangerPod.mobCapsuleCount) * sizeof(DangerCapsule));
        if (dangerPod.mobCapsuleCount > 0) {
            std::memcpy([bMCaps contents], dangerPod.mobCapsules, dangerPod.mobCapsuleCount * sizeof(DangerCapsule));
        }
        id<MTLBuffer> bKeep = impl_->ensureSharedBuffer(
            impl_->bufKeep, std::max<size_t>(1u, dangerPod.keepAwayCount) * sizeof(DangerKeepAwayPoint));
        if (dangerPod.keepAwayCount > 0) {
            std::memcpy([bKeep contents], dangerPod.keepAwayPoints, dangerPod.keepAwayCount * sizeof(DangerKeepAwayPoint));
        }
        id<MTLBuffer> bProjs = impl_->ensureSharedBuffer(
            impl_->bufProjs, std::max<size_t>(1u, dangerPod.projectileCount) * sizeof(DangerProjectile));
        if (dangerPod.projectileCount > 0) {
            std::memcpy([bProjs contents], dangerPod.projectiles, dangerPod.projectileCount * sizeof(DangerProjectile));
        }

        const uint32_t scColCnt  = scenePod ? scenePod->colliderCount : 0u;
        const uint32_t scFlCnt   = scenePod ? scenePod->fluidCellCount : 0u;
        const uint32_t scPushCnt = scenePod ? scenePod->pushEntityCount : 0u;
        const uint32_t scProjCnt = scenePod ? scenePod->projectileCount : 0u;
        const uint32_t scExpCnt  = scenePod ? scenePod->explosiveCount  : 0u;

        id<MTLBuffer> bScCols = impl_->ensureSharedBuffer(
            impl_->bufSceneColliders, std::max<size_t>(1u, scColCnt) * sizeof(SceneColliderBox));
        if (scColCnt > 0) {
            std::memcpy([bScCols contents], scenePod->colliders, scColCnt * sizeof(SceneColliderBox));
        }
        id<MTLBuffer> bScFluid = impl_->ensureSharedBuffer(
            impl_->bufSceneFluidCells, std::max<size_t>(1u, scFlCnt) * sizeof(SceneFluidFlowCell));
        if (scFlCnt > 0) {
            std::memcpy([bScFluid contents], scenePod->fluidCells, scFlCnt * sizeof(SceneFluidFlowCell));
        }
        id<MTLBuffer> bScPush = impl_->ensureSharedBuffer(
            impl_->bufScenePushEntities, std::max<size_t>(1u, scPushCnt) * sizeof(ScenePushEntity));
        if (scPushCnt > 0) {
            std::memcpy([bScPush contents], scenePod->pushEntities, scPushCnt * sizeof(ScenePushEntity));
        }
        id<MTLBuffer> bScProj = impl_->ensureSharedBuffer(
            impl_->bufSceneProjs, std::max<size_t>(1u, scProjCnt) * sizeof(PrecomputedProjectilePath));
        if (scProjCnt > 0) {
            std::memcpy([bScProj contents], scenePod->projectiles, scProjCnt * sizeof(PrecomputedProjectilePath));
        }
        id<MTLBuffer> bScExp = impl_->ensureSharedBuffer(
            impl_->bufSceneExplosives, std::max<size_t>(1u, scExpCnt) * sizeof(SceneExplosive));
        if (scExpCnt > 0) {
            std::memcpy([bScExp contents], scenePod->explosives, scExpCnt * sizeof(SceneExplosive));
        }

        // 7. Encode & dispatch on Unified Memory
        id<MTLCommandBuffer> cmd = [impl_->queue commandBuffer];
        id<MTLComputeCommandEncoder> enc = [cmd computeCommandEncoder];
        [enc setComputePipelineState:impl_->pipeline];
        [enc setBuffer:bUni     offset:0 atIndex:0];
        [enc setBuffer:bSec     offset:0 atIndex:1];
        [enc setBuffer:bSlabTbl offset:0 atIndex:2];
        [enc setBuffer:bArch    offset:0 atIndex:3];
        [enc setBuffer:bInit    offset:0 atIndex:4];
        [enc setBuffer:bCtrl    offset:0 atIndex:5];
        [enc setBuffer:bCost    offset:0 atIndex:6];
        [enc setBuffer:bTerm    offset:0 atIndex:7];
        [enc setBuffer:bPaths   offset:0 atIndex:8];
        [enc setBuffer:bZones   offset:0 atIndex:9];
        [enc setBuffer:bPCaps   offset:0 atIndex:10];
        [enc setBuffer:bMCaps   offset:0 atIndex:11];
        [enc setBuffer:bKeep    offset:0 atIndex:12];
        [enc setBuffer:bProjs   offset:0 atIndex:13];
        [enc setBuffer:bScCols  offset:0 atIndex:14];
        [enc setBuffer:bScFluid offset:0 atIndex:15];
        [enc setBuffer:bScPush  offset:0 atIndex:16];
        [enc setBuffer:bScProj  offset:0 atIndex:17];
        [enc setBuffer:bScExp   offset:0 atIndex:18];

        if (!activeSlabBufs.empty()) {
            [enc useResources:activeSlabBufs.data()
                        count:activeSlabBufs.size()
                        usage:MTLResourceUsageRead];
        }

        const NSUInteger tgWidth = std::min<NSUInteger>([impl_->pipeline maxTotalThreadsPerThreadgroup], 128u);
        const MTLSize gridSize = MTLSizeMake(req.numRollouts, 1, 1);
        const MTLSize tgSize   = MTLSizeMake(tgWidth, 1, 1);
        [enc dispatchThreads:gridSize threadsPerThreadgroup:tgSize];
        [enc endEncoding];
        [cmd commit];
        [cmd waitUntilCompleted];

        if ([cmd status] != MTLCommandBufferStatusCompleted) {
            return false;
        }

        // 8. Copy results out of shared memory
        std::memcpy(req.outCosts, [bCost contents], costBytes);
        if (req.outTerminalStates != nullptr) {
            std::memcpy(req.outTerminalStates, [bTerm contents], static_cast<size_t>(req.numRollouts) * STATE_BYTES);
        }
        if (req.outSampledPathsXYZ != nullptr && req.maxExportedPaths > 0) {
            std::memcpy(req.outSampledPathsXYZ, [bPaths contents], pathBytes);
        }
        return true;
    }
}

} // namespace frankenstein::tungsten

#endif // __APPLE__
