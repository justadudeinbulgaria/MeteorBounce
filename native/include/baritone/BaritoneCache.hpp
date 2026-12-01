#pragma once

#include <cstdint>

#if defined(_WIN32) || defined(__CYGWIN__)
  #define FRANKEN_EXPORT __declspec(dllexport)
#else
  #define FRANKEN_EXPORT __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Packs one 16x16x16 chunk section into Baritone's 2-bit navigation cache.
 *
 * @param data        Raw longs of Minecraft's SimpleBitStorage (values never span two longs).
 *                    May be null when bits == 0 (single-value section).
 * @param dataLen     Number of longs in data.
 * @param bits        Bits per entry (0 = every block is palette entry 0).
 * @param entryClass  One byte per palette entry: bits 0-1 the path type written to the cache
 *                    (AIR 0, WATER 1, AVOID 2, SOLID 3); bit 2 (4) = needs Baritone's Java check
 *                    (water, which depends on neighbours); bit 3 (8) = block Baritone keeps track of.
 * @param entryCount  Number of palette entries in entryClass.
 * @param out128      The section's 128 words of the chunk's java.util.BitSet: block i (index
 *                    y << 8 | z << 4 | x) sets bit 2i to the type's high bit and 2i + 1 to its low
 *                    bit. Bits are OR-ed in, so the words must start zeroed.
 * @param outFlagged  Room for 4096 block indices; receives, ascending, every block whose class has
 *                    bit 2 or 3 set.
 * @return            Number of flagged blocks, or -1 for invalid input (null pointers, storage
 *                    shorter than 4096 entries, a palette index >= entryCount).
 */
FRANKEN_EXPORT int32_t baritone_pack_section(
    const int64_t* data,
    int32_t dataLen,
    int32_t bits,
    const uint8_t* entryClass,
    int32_t entryCount,
    int64_t* out128,
    int16_t* outFlagged
);

/**
 * Finds the blocks of one section whose palette entry is in a filter (Baritone's block scan for
 * mining, StashFinder and similar).
 *
 * @param data       Raw longs of Minecraft's SimpleBitStorage (values never span two longs).
 * @param dataLen    Number of longs in data.
 * @param bits       Bits per entry, 1-32.
 * @param arraySize  Number of entries stored (4096 for block states).
 * @param filter     One byte per palette entry, non-zero = wanted. Entries at or beyond
 *                   filterLen count as not wanted.
 * @param filterLen  Number of bytes in filter.
 * @param outIndices Room for arraySize indices; receives, ascending, every wanted entry index
 *                   (y << 8 | z << 4 | x for block states).
 * @return           Number of hits, or -1 for invalid input.
 */
FRANKEN_EXPORT int32_t baritone_scan_section(
    const int64_t* data,
    int32_t dataLen,
    int32_t bits,
    int32_t arraySize,
    const uint8_t* filter,
    int32_t filterLen,
    int16_t* outIndices
);

#ifdef __cplusplus
}
#endif
