#pragma once

#include "ChunkStore.hpp"

#include <cstdint>

namespace frankenstein::elytra {

struct PathRequest {
    int x1, y1, z1;
    int x2, y2, z2;
    bool atLeastX4;          // cells need 2x2x2 of air (Baritone's default "no tight spaces")
    int timeoutMs;
    bool useAirIfNotLoaded;  // unloaded chunks are air at fakeChunkCost, otherwise solid
    double fakeChunkCost;
    int margin = 0;                  // extra blocks of air around every cell, on every side
    const double* zones = nullptr;   // zoneCount records of ZONE_FIELDS doubles (see elytra_path_find_ex)
    int zoneCount = 0;
    int lowY = 0;                    // cells below this y cost lowFactor times as much
    double lowFactor = 1.0;
};

/** kind (0 box, 1 sphere), minX, minY, minZ, maxX, maxY, maxZ, radius, factor (FORBIDDEN_FACTOR+ = forbidden) */
constexpr int ZONE_FIELDS = 9;
constexpr double FORBIDDEN_FACTOR = 1e6;
/** The most an avoided zone multiplies a cost by (the danger field's MAX_COST) */
constexpr double MAX_ZONE_FACTOR = 1000.0;

constexpr int32_t PATH_NONE = -1;
constexpr int32_t PATH_CANCELLED = -2;

/**
 * Multi-resolution A* through free cells (see the design spec, section 3). Writes up to capacity
 * positions, packed as Baritone's BetterBlockPos longs, start first; returns their number or
 * PATH_NONE / PATH_CANCELLED. finished is 1 when the goal was reached.
 */
int32_t findPath(Context& context, const PathRequest& request, int64_t* out, int32_t capacity, int32_t* finished);

/** Baritone's BetterBlockPos.serializeToLong */
inline int64_t packPosition(int x, int y, int z) {
    constexpr uint64_t XZ_MASK = (1ULL << 26) - 1, Y_MASK = (1ULL << 12) - 1;
    return static_cast<int64_t>((static_cast<uint64_t>(x) & XZ_MASK) << 38 | (static_cast<uint64_t>(y) & Y_MASK) << 26 |
                                (static_cast<uint64_t>(z) & XZ_MASK));
}

}  // namespace frankenstein::elytra
