#pragma once

#include "TungstenTypes.hpp"
#include <cstdint>
#include <cstddef>
#include <array>
#include <vector>
#include <unordered_map>
#include <shared_mutex>

namespace frankenstein::tungsten {

constexpr size_t TUNGSTEN_PAGE_ALIGNMENT = 16384;
constexpr size_t TUNGSTEN_SECTION_VOXELS = 4096; // 16 * 16 * 16
constexpr size_t TUNGSTEN_SECTION_BYTES = TUNGSTEN_SECTION_VOXELS * sizeof(uint16_t); // 8,192 B
constexpr size_t TUNGSTEN_SECTIONS_PER_SLAB = 64; // 512 KB per 16KB-aligned slab
constexpr size_t TUNGSTEN_SLAB_BYTES = TUNGSTEN_SECTIONS_PER_SLAB * TUNGSTEN_SECTION_BYTES;
constexpr int32_t TUNGSTEN_MAX_SECTIONS_PER_CHUNK = 32; // up to 512 world height
constexpr uint32_t TUNGSTEN_MAX_ARCHETYPES = 4096;

/**
 * Lock-free flat window view over a bounded chunk grid (e.g. 32x32 chunks = 512x512 blocks)
 * around a search/MPPI origin. Both C++20 SIMD workers and Apple Metal 4 GPU compute shaders
 * consume this POD structure directly with zero hash lookups.
 */
struct WorldViewPod {
    int32_t originX{0};
    int32_t originY{0};
    int32_t originZ{0};
    int32_t minY{-64};
    int32_t height{384};
    int32_t minChunkX{0};
    int32_t minChunkZ{0};
    int32_t gridChunksX{0};
    int32_t gridChunksZ{0};
    int32_t sectionsPerChunk{24};
    uint32_t archetypeCount{1};
    // Section handle = 0 means empty air; otherwise (slabIdx << 6) | slotInSlab + 1 encoded as 1-based slot index:
    // globalSlot = handle - 1; slabIdx = globalSlot >> 6; slot = globalSlot & 63.
    const uint32_t* windowSectionHandles{nullptr};
    const uint16_t* const* slabPointers{nullptr};
    uint32_t slabCount{0};
    const VoxelPhysicsProps* archetypes{nullptr};
    uint64_t mirrorEpoch{0};

    inline bool isInWindowWorld(int32_t wx, int32_t wz) const noexcept {
        const int32_t gx = (wx >> 4) - minChunkX;
        const int32_t gz = (wz >> 4) - minChunkZ;
        return static_cast<uint32_t>(gx) < static_cast<uint32_t>(gridChunksX) &&
               static_cast<uint32_t>(gz) < static_cast<uint32_t>(gridChunksZ);
    }

    inline uint16_t getArchetypeWorld(int32_t wx, int32_t wy, int32_t wz) const noexcept {
        if (wy < minY || wy >= minY + height) return 0;
        const int32_t cx = wx >> 4;
        const int32_t cz = wz >> 4;
        const int32_t gx = cx - minChunkX;
        const int32_t gz = cz - minChunkZ;
        if (static_cast<uint32_t>(gx) >= static_cast<uint32_t>(gridChunksX) ||
            static_cast<uint32_t>(gz) >= static_cast<uint32_t>(gridChunksZ)) {
            return 0;
        }
        const int32_t sec = (wy - minY) >> 4;
        const size_t idx = (static_cast<size_t>(gz) * static_cast<size_t>(gridChunksX) + static_cast<size_t>(gx))
                         * static_cast<size_t>(sectionsPerChunk) + static_cast<size_t>(sec);
        const uint32_t handle = windowSectionHandles[idx];
        if (handle == 0) return 0;
        const uint32_t globalSlot = handle - 1u;
        const uint32_t slabIdx = globalSlot >> 6;
        const uint32_t slot = globalSlot & 63u;
        if (slabIdx >= slabCount) return 0;
        const int32_t voxel = (((wy - minY) & 15) << 8) | ((wz & 15) << 4) | (wx & 15);
        return slabPointers[slabIdx][static_cast<size_t>(slot) * TUNGSTEN_SECTION_VOXELS + static_cast<size_t>(voxel)];
    }

    inline const VoxelPhysicsProps& getPropsWorld(int32_t wx, int32_t wy, int32_t wz) const noexcept {
        uint16_t id = getArchetypeWorld(wx, wy, wz);
        if (id >= archetypeCount) id = 0;
        return archetypes[id];
    }
};

class WorldMirror {
public:
    WorldMirror(int32_t minY, int32_t height);
    ~WorldMirror();

    WorldMirror(const WorldMirror&) = delete;
    WorldMirror& operator=(const WorldMirror&) = delete;

    int32_t minY() const noexcept { return minY_; }
    int32_t height() const noexcept { return height_; }
    int32_t sectionsPerChunk() const noexcept { return sectionsPerChunk_; }

    void setArchetypeTable(const VoxelPhysicsProps* table, uint32_t count);
    uint32_t archetypeCount() const noexcept;
    const VoxelPhysicsProps* archetypeTablePtr() const noexcept { return archetypes_.data(); }

    void putSection(int32_t chunkX, int32_t chunkZ, int32_t sectionIndex, const uint16_t* ids4096);
    void setBlock(int32_t x, int32_t y, int32_t z, uint16_t id);
    void unloadChunk(int32_t chunkX, int32_t chunkZ);
    void clear();

    uint16_t getArchetype(int32_t x, int32_t y, int32_t z) const;
    VoxelPhysicsProps getProps(int32_t x, int32_t y, int32_t z) const;
    bool isChunkLoaded(int32_t chunkX, int32_t chunkZ) const;

    size_t slabCount() const;
    const uint16_t* slabData(size_t slabIndex) const;
    uint64_t mirrorEpoch() const noexcept;

    /** Monotonic count of block / section / chunk edits. */
    uint64_t editVersion() const;
    /** True when an edit after `version` touched the box, or more than EDIT_RING_SIZE edits happened since. */
    bool changedSince(uint64_t version, int32_t minX, int32_t minY, int32_t minZ,
                      int32_t maxX, int32_t maxY, int32_t maxZ) const;
    static constexpr uint64_t EDIT_RING_SIZE = 256;

    /**
     * Captures a snapshot window covering chunks [centerChunkX - radiusChunks .. centerChunkX + radiusChunks]
     * into caller-owned scratch vectors so rollouts run completely lock-free.
     */
    WorldViewPod buildWindowPod(
        int32_t originX,
        int32_t originY,
        int32_t originZ,
        int32_t radiusChunks,
        std::vector<uint32_t>& outSectionHandles,
        std::vector<const uint16_t*>& outSlabPtrs
    ) const;

private:
    struct ChunkEntry {
        std::array<uint32_t, TUNGSTEN_MAX_SECTIONS_PER_CHUNK> sectionHandles{}; // 0 = empty, else globalSlot + 1
    };

    static int64_t chunkKey(int32_t cx, int32_t cz) noexcept {
        return (static_cast<int64_t>(cx) << 32) | static_cast<uint32_t>(cz);
    }

    uint32_t allocateSlotLocked();
    void freeSlotLocked(uint32_t handle);
    void trimTrailingEmptySlabsLocked();
    void compactHighSlabsLocked(uint32_t maxSlabs = 256u);
    uint16_t* slotPtrLocked(uint32_t handle) noexcept;
    const uint16_t* slotPtrLocked(uint32_t handle) const noexcept;

    int32_t minY_;
    int32_t height_;
    int32_t sectionsPerChunk_;

    mutable std::shared_mutex mutex_;
    std::vector<uint16_t*> slabs_;
    std::vector<uint32_t> slabLiveCounts_;
    std::vector<uint32_t> freeHandles_;
    uint32_t nextSlotInBackSlab_{0};
    std::unordered_map<int64_t, ChunkEntry> chunks_;

    std::array<VoxelPhysicsProps, TUNGSTEN_MAX_ARCHETYPES> archetypes_{};
    uint32_t archetypeCount_{1};
    uint64_t mirrorEpoch_{1};

    struct EditRecord {
        uint64_t seq{0};
        int32_t minX{0}, minY{0}, minZ{0}, maxX{0}, maxY{0}, maxZ{0};
    };
    void recordEditLocked(int32_t minX, int32_t minY, int32_t minZ, int32_t maxX, int32_t maxY, int32_t maxZ);
    std::array<EditRecord, EDIT_RING_SIZE> edits_{};
    uint64_t editCount_{0};
};

} // namespace frankenstein::tungsten
