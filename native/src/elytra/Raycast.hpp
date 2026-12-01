#pragma once

#include "ChunkStore.hpp"

namespace frankenstein::elytra {

/** Raytrace modes for chunks that are not loaded (NetherPathfinder.CACHE_MISS_*) */
constexpr int MODE_GENERATE = 0;  // no terrain prediction: behaves as MODE_AIR
constexpr int MODE_AIR = 1;
constexpr int MODE_SOLID = 2;

/** Whether the block is solid. Outside y 0-383 is air; unloaded chunks follow the mode. Caller holds readLock(). */
inline bool solidAt(const Context& context, int x, int y, int z, int mode) {
    if (y < 0 || y >= WORLD_HEIGHT) return false;
    const uint8_t* chunk = context.findLocked(x >> 4, z >> 4);
    if (!chunk) return mode == MODE_SOLID;
    return chunkGet(chunk, x & 15, y, z & 15);
}

/**
 * Walks the blocks the segment from a to b passes through (Amanatides-Woo). Returns true when a
 * solid block is hit and, if hitPos is given, writes the point where the segment enters it.
 * Caller holds readLock(). Non-finite or out-of-world coordinates count as blocked.
 */
bool raycast(const Context& context, int mode, const double* a, const double* b, double* hitPos);

}  // namespace frankenstein::elytra
