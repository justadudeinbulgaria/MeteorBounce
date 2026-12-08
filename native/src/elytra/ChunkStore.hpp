#pragma once

#include <cstddef>
#include <atomic>
#include <cstdint>
#include <deque>
#include <shared_mutex>
#include <unordered_map>

namespace frankenstein::elytra {

/**
 * Chunk memory, 12,336 bytes: 24 16-bit "section entirely solid" markers (bytes 0-47), then 24
 * section bitmaps of 512 bytes, bit (y & 15) << 8 | z << 4 | x set for a solid block. Baritone
 * writes the markers directly (0xFF over 2 bytes) for sections without air.
 */
constexpr size_t SECTIONS = 24;
constexpr size_t HEADER_BYTES = SECTIONS * 2;
constexpr size_t SECTION_BYTES = 512;
constexpr size_t CHUNK_BYTES = HEADER_BYTES + SECTIONS * SECTION_BYTES;
constexpr int WORLD_HEIGHT = 384;
constexpr int DIMENSION_NETHER = 1;

inline bool sectionMarked(const uint8_t* chunk, int section) {
    return (chunk[section * 2] | chunk[section * 2 + 1]) != 0;
}

inline bool chunkGet(const uint8_t* chunk, int x, int y, int z) {
    const int section = y >> 4;
    if (sectionMarked(chunk, section)) return true;
    const int bit = (y & 15) << 8 | z << 4 | x;
    return (chunk[HEADER_BYTES + section * SECTION_BYTES + (bit >> 3)] >> (bit & 7)) & 1;
}

void chunkSet(uint8_t* chunk, int x, int y, int z, bool solid);

inline int64_t chunkKey(int32_t x, int32_t z) {
    return static_cast<int64_t>(x) << 32 | static_cast<uint32_t>(z);
}

/** One pathfinding context: the chunks Baritone has given it and its search settings. */
class Context {
public:
    /** dimension: 0 overworld, 1 nether, 2 end (Baritone's NetherPathfinder constants) */
    Context(int dimension, int maxHeight);
    ~Context();
    Context(const Context&) = delete;
    Context& operator=(const Context&) = delete;

    int maxHeight() const { return maxHeight_; }
    /** The nether has a bedrock roof: no cell there has open sky above it */
    bool hasCeiling() const { return dimension_ == DIMENSION_NETHER; }

    uint8_t* allocate(int32_t x, int32_t z);
    /** Copies a whole CHUNK_BYTES chunk into a fresh snapshot under the write lock; false when out of memory */
    bool insert(int32_t x, int32_t z, const uint8_t* bytes);
    /** Sets one block (block coordinates) under the write lock; false when its chunk is absent or y is out of range */
    bool setBlock(int32_t x, int32_t y, int32_t z, bool solid);
    /** nullptr when absent. Callers hold no lock across searches: Baritone serialises frees. */
    uint8_t* find(int32_t x, int32_t z) const;
    bool fromJava(int32_t x, int32_t z) const;
    void cull(int32_t chunkX, int32_t chunkZ, int32_t maxDistanceBlocks);

    /**
     * Set by elytra_cancel and never cleared: Baritone cancels only to destroy the context, and a
     * cancel that arrives just before a search starts must still stop it.
     */
    std::atomic<bool> cancelRequested{false};

    /** Shared lock for a whole read (a raytrace batch or a path search); chunk pointers stay valid under it */
    std::shared_lock<std::shared_mutex> readLock() const { return std::shared_lock(mutex_); }

    /** Lookup for callers already holding readLock() */
    uint8_t* findLocked(int32_t x, int32_t z) const {
        auto it = chunks_.find(chunkKey(x, z));
        return it == chunks_.end() ? nullptr : it->second;
    }

    /** Chunk-coordinate bounds of the chunks present (empty when minX > maxX); caller holds readLock() */
    void loadedBoundsLocked(int& minX, int& minZ, int& maxX, int& maxZ) const;

    static constexpr size_t MAX_RETIRED_BUFFERS = 256;
    size_t retiredCount() const {
        std::shared_lock lock(mutex_);
        return retired_.size();
    }

private:
    void retireBufferLocked(uint8_t* buf);

    int dimension_;
    int maxHeight_;
    mutable std::shared_mutex mutex_;
    std::unordered_map<int64_t, uint8_t*> chunks_;
    // Replaced/culled chunk buffers are retired here read-only (never mutated or recycled for
    // another coordinate) so concurrent find() readers suffer zero data races and zero ABA
    // aliasing, while FIFO eviction caps retained memory (~3 MB) on long flights.
    std::deque<uint8_t*> retired_;
};

const uint8_t* defaultChunk(bool solid);

}  // namespace frankenstein::elytra
