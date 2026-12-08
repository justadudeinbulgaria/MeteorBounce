#include "ChunkStore.hpp"
#include "../../include/elytra/ElytraPathfinder.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <climits>
#include <mutex>

namespace frankenstein::elytra {

void chunkSet(uint8_t* chunk, int x, int y, int z, bool solid) {
    const int section = y >> 4;
    uint8_t* bitmap = chunk + HEADER_BYTES + section * SECTION_BYTES;
    if (sectionMarked(chunk, section)) {
        if (solid) return;
        // Expand the marker into explicit bits before clearing one
        std::memset(bitmap, 0xFF, SECTION_BYTES);
        chunk[section * 2] = 0;
        chunk[section * 2 + 1] = 0;
    }
    const int bit = (y & 15) << 8 | z << 4 | x;
    if (solid) {
        bitmap[bit >> 3] |= static_cast<uint8_t>(1 << (bit & 7));
    } else {
        bitmap[bit >> 3] &= static_cast<uint8_t>(~(1 << (bit & 7)));
    }
}

Context::Context(int dimension, int maxHeight)
    : dimension_(dimension), maxHeight_(std::clamp(maxHeight, 1, WORLD_HEIGHT)) {}

Context::~Context() {
    for (auto& [key, chunk] : chunks_) std::free(chunk);
    for (uint8_t* old : retired_) std::free(old);
}

void Context::retireBufferLocked(uint8_t* buf) {
    if (!buf) return;
    retired_.push_back(buf);
    while (retired_.size() > MAX_RETIRED_BUFFERS) {
        std::free(retired_.front());
        retired_.pop_front();
    }
}

uint8_t* Context::allocate(int32_t x, int32_t z) {
    // Allocate and zero-initialize outside the write lock before publishing so concurrent
    // find() readers never observe in-place mutation or ABA reuse of an older buffer.
    auto* fresh = static_cast<uint8_t*>(std::calloc(1, CHUNK_BYTES));
    if (!fresh) return nullptr;
    std::unique_lock lock(mutex_);
    const int64_t key = chunkKey(x, z);
    auto [it, inserted] = chunks_.try_emplace(key, fresh);
    if (!inserted) {
        uint8_t* old = it->second;
        it->second = fresh;
        retireBufferLocked(old);
    }
    return fresh;
}

bool Context::insert(int32_t x, int32_t z, const uint8_t* bytes) {
    // Allocate and copy the full snapshot outside the write lock, then atomically swap the
    // published pointer under unique_lock and retire any previous buffer read-only.
    auto* fresh = static_cast<uint8_t*>(std::malloc(CHUNK_BYTES));
    if (!fresh) return false;
    std::memcpy(fresh, bytes, CHUNK_BYTES);
    std::unique_lock lock(mutex_);
    const int64_t key = chunkKey(x, z);
    auto [it, inserted] = chunks_.try_emplace(key, fresh);
    if (!inserted) {
        uint8_t* old = it->second;
        it->second = fresh;
        retireBufferLocked(old);
    }
    return true;
}

bool Context::setBlock(int32_t x, int32_t y, int32_t z, bool solid) {
    if (y < 0 || y >= WORLD_HEIGHT) return false;
    std::unique_lock lock(mutex_);
    auto it = chunks_.find(chunkKey(x >> 4, z >> 4));
    if (it == chunks_.end()) return false;
    chunkSet(it->second, x & 15, y, z & 15, solid);
    return true;
}

uint8_t* Context::find(int32_t x, int32_t z) const {
    std::shared_lock lock(mutex_);
    auto it = chunks_.find(chunkKey(x, z));
    return it == chunks_.end() ? nullptr : it->second;
}

void Context::loadedBoundsLocked(int& minX, int& minZ, int& maxX, int& maxZ) const {
    minX = minZ = INT32_MAX;
    maxX = maxZ = INT32_MIN;
    for (const auto& [key, chunk] : chunks_) {
        const auto x = static_cast<int32_t>(key >> 32);
        const auto z = static_cast<int32_t>(static_cast<uint32_t>(key));
        minX = std::min(minX, x);
        maxX = std::max(maxX, x);
        minZ = std::min(minZ, z);
        maxZ = std::max(maxZ, z);
    }
}

bool Context::fromJava(int32_t x, int32_t z) const {
    return find(x, z) != nullptr;
}

void Context::cull(int32_t chunkX, int32_t chunkZ, int32_t maxDistanceBlocks) {
    const double centreX = chunkX * 16.0 + 8.0;
    const double centreZ = chunkZ * 16.0 + 8.0;
    const double maxSq = static_cast<double>(maxDistanceBlocks) * maxDistanceBlocks;
    std::unique_lock lock(mutex_);
    for (auto it = chunks_.begin(); it != chunks_.end();) {
        const auto x = static_cast<int32_t>(it->first >> 32);
        const auto z = static_cast<int32_t>(static_cast<uint32_t>(it->first));
        const double dx = x * 16.0 + 8.0 - centreX;
        const double dz = z * 16.0 + 8.0 - centreZ;
        if (dx * dx + dz * dz > maxSq) {
            // Retire read-only into bounded FIFO deque rather than freeing immediately or recycling.
            retireBufferLocked(it->second);
            it = chunks_.erase(it);
        } else {
            ++it;
        }
    }
}

const uint8_t* defaultChunk(bool solid) {
    static const auto* air = static_cast<uint8_t*>(std::calloc(1, CHUNK_BYTES));
    static const uint8_t* full = [] {
        auto* chunk = static_cast<uint8_t*>(std::calloc(1, CHUNK_BYTES));
        std::memset(chunk, 0xFF, HEADER_BYTES);
        return chunk;
    }();
    return solid ? full : air;
}

}  // namespace frankenstein::elytra

using frankenstein::elytra::Context;

namespace {
Context* context(int64_t handle) { return reinterpret_cast<Context*>(handle); }
}  // namespace

extern "C" {

FRANKEN_EXPORT int64_t elytra_new_context(int32_t dimension, int32_t maxHeight) {
    return reinterpret_cast<int64_t>(new Context(dimension, maxHeight));
}

FRANKEN_EXPORT void elytra_free_context(int64_t ctx) {
    delete context(ctx);
}

FRANKEN_EXPORT int64_t elytra_allocate_chunk(int64_t ctx, int32_t x, int32_t z) {
    return ctx ? reinterpret_cast<int64_t>(context(ctx)->allocate(x, z)) : 0;
}

FRANKEN_EXPORT int32_t elytra_insert_chunk(int64_t ctx, int32_t x, int32_t z, const uint8_t* bytes, int64_t size) {
    if (!ctx || !bytes || size != static_cast<int64_t>(frankenstein::elytra::CHUNK_BYTES)) return 0;
    return context(ctx)->insert(x, z, bytes) ? 1 : 0;
}

FRANKEN_EXPORT int32_t elytra_set_block(int64_t ctx, int32_t x, int32_t y, int32_t z, int32_t solid) {
    return ctx && context(ctx)->setBlock(x, y, z, solid != 0) ? 1 : 0;
}

FRANKEN_EXPORT int64_t elytra_get_chunk(int64_t ctx, int32_t x, int32_t z) {
    return ctx ? reinterpret_cast<int64_t>(context(ctx)->find(x, z)) : 0;
}

FRANKEN_EXPORT int64_t elytra_get_chunk_or_default(int64_t ctx, int32_t x, int32_t z, int32_t solid) {
    const uint8_t* chunk = ctx ? context(ctx)->find(x, z) : nullptr;
    return reinterpret_cast<int64_t>(chunk ? chunk : frankenstein::elytra::defaultChunk(solid != 0));
}

FRANKEN_EXPORT int32_t elytra_has_chunk_from_java(int64_t ctx, int32_t x, int32_t z) {
    return ctx && context(ctx)->fromJava(x, z) ? 1 : 0;
}

FRANKEN_EXPORT void elytra_cull_far_chunks(int64_t ctx, int32_t chunkX, int32_t chunkZ, int32_t maxDistanceBlocks) {
    if (ctx) context(ctx)->cull(chunkX, chunkZ, maxDistanceBlocks);
}

}  // extern "C"
