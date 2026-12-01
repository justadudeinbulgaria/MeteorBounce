#pragma once

// MeteorBounce's elytra pathfinder: C interface behind the dev.babbaj.pathfinder Java classes that
// Baritone's elytra autopilot calls. Written from scratch from Baritone's usage of that interface;
// see LiquidBounce/docs/superpowers/specs/2026-10-16-elytra-pathfinder-design.md.

#include <cstdint>

#if defined(_WIN32) || defined(__CYGWIN__)
  #define FRANKEN_EXPORT __declspec(dllexport)
#else
  #define FRANKEN_EXPORT __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

/** New context; maxHeight (at most 384) caps where paths may go. Returns a non-zero handle. */
FRANKEN_EXPORT int64_t elytra_new_context(int32_t dimension, int32_t maxHeight);

/** Frees the context and all of its chunks. */
FRANKEN_EXPORT void elytra_free_context(int64_t ctx);

/** Inserts a fresh all-air chunk (replacing any existing one) and returns its memory address. */
FRANKEN_EXPORT int64_t elytra_allocate_chunk(int64_t ctx, int32_t x, int32_t z);

/**
 * Copies a whole pre-filled chunk (size must be the 12,336-byte chunk layout) into the context under
 * its write lock, so no search or raytrace sees it half written. An existing chunk is overwritten in
 * place (its address stays valid). Returns 1, or 0 for a bad context, buffer or size, or no memory.
 */
FRANKEN_EXPORT int32_t elytra_insert_chunk(int64_t ctx, int32_t x, int32_t z, const uint8_t* bytes, int64_t size);

/**
 * Sets the block at block coordinates (x, y, z), y from the dimension's lowest block, to solid
 * (solid != 0) or air under the context's write lock. Returns 1, or 0 when the chunk is absent or y
 * is outside 0..383.
 */
FRANKEN_EXPORT int32_t elytra_set_block(int64_t ctx, int32_t x, int32_t y, int32_t z, int32_t solid);

/** Address of the chunk at chunk coordinates (x, z), or 0. */
FRANKEN_EXPORT int64_t elytra_get_chunk(int64_t ctx, int32_t x, int32_t z);

/** Address of the chunk, or of a shared read-only all-solid (solid != 0) or all-air chunk. */
FRANKEN_EXPORT int64_t elytra_get_chunk_or_default(int64_t ctx, int32_t x, int32_t z, int32_t solid);

/** 1 when a chunk inserted with elytra_allocate_chunk is present, else 0. */
FRANKEN_EXPORT int32_t elytra_has_chunk_from_java(int64_t ctx, int32_t x, int32_t z);

/** Frees chunks whose centre is more than maxDistanceBlocks from the centre of chunk (chunkX, chunkZ). */
FRANKEN_EXPORT void elytra_cull_far_chunks(int64_t ctx, int32_t chunkX, int32_t chunkZ, int32_t maxDistanceBlocks);

/** Raytrace modes for chunks that are not loaded: 0 GENERATE (behaves as AIR), 1 AIR, 2 SOLID. */

/** 1 when the segment between the points passes through air only, else 0. */
FRANKEN_EXPORT int32_t elytra_is_visible(int64_t ctx, int32_t mode, double x1, double y1, double z1,
                                         double x2, double y2, double z2);

/**
 * Over count segments (xyz triples in src and dst): with anyIfTrueElseAll != 0 the index of the first
 * visible one, otherwise the index of the first one that is not visible; -1 when there is none.
 */
FRANKEN_EXPORT int32_t elytra_is_visible_multi(int64_t ctx, int32_t mode, int32_t count, const double* src,
                                               const double* dst, int32_t anyIfTrueElseAll);

/** Per segment: hitsOut[i] = 1 when something solid was hit; hitPosOut[3i..] = where (left unchanged otherwise). */
FRANKEN_EXPORT void elytra_raytrace(int64_t ctx, int32_t mode, int32_t count, const double* src, const double* dst,
                                    uint8_t* hitsOut, double* hitPosOutOrNull);

/**
 * Path from (x1, y1, z1) to (x2, y2, z2). Writes up to capacity positions (Baritone's packed
 * BetterBlockPos longs, start first, each 26-adjacent to the previous) and returns their number,
 * -1 when there is no path, -2 when cancelled. *outFinished is 1 when the goal was reached; on
 * timeout the path leads toward the goal and *outFinished is 0. atLeastX4 needs 2x2x2 of air per
 * cell; unloaded chunks are air costing fakeChunkCost times as much when useAirIfChunkNotLoaded,
 * otherwise solid.
 */
FRANKEN_EXPORT int32_t elytra_path_find(int64_t ctx, int32_t x1, int32_t y1, int32_t z1, int32_t x2, int32_t y2,
                                        int32_t z2, int32_t atLeastX4, int32_t timeoutMs,
                                        int32_t useAirIfChunkNotLoaded, double fakeChunkCost, int64_t* outPacked,
                                        int32_t capacity, int32_t* outFinished);

/**
 * elytra_path_find with 2x2x2 cells plus margin blocks of air on every side, zones and low-flight
 * cost. zones holds zoneCount records of 9 doubles: kind (0 box, 1 sphere centred in the box),
 * minX, minY, minZ, maxX, maxY, maxZ (blocks, inclusive, y from the dimension's lowest block),
 * radius, factor. A factor of 1e6 or more forbids the zone; smaller factors multiply the cost of
 * entering it (at most 1000). Cells below lowY cost lowFactor times as much.
 */
FRANKEN_EXPORT int32_t elytra_path_find_ex(int64_t ctx, int32_t x1, int32_t y1, int32_t z1, int32_t x2, int32_t y2,
                                           int32_t z2, int32_t margin, int32_t timeoutMs,
                                           int32_t useAirIfChunkNotLoaded, double fakeChunkCost, const double* zones,
                                           int32_t zoneCount, int32_t lowY, double lowFactor, int64_t* outPacked,
                                           int32_t capacity, int32_t* outFinished);

/** Makes a running elytra_path_find on this context return -2 soon. Returns 1. */
FRANKEN_EXPORT int32_t elytra_cancel(int64_t ctx);

#ifdef __cplusplus
}
#endif
