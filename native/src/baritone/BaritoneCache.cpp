#include "../../include/baritone/BaritoneCache.hpp"

#include <cstring>

namespace {

constexpr int32_t SECTION_BLOCKS = 4096;
constexpr int32_t SECTION_WORDS = 128;
constexpr uint8_t FLAG_MASK = 0x0C;

/** Path type (bits 0-1 of the class) as it sits in the BitSet: high bit first, at the lower position */
inline uint64_t cacheBits(uint8_t cls) {
    return static_cast<uint64_t>(((cls >> 1) & 1) | ((cls & 1) << 1));
}

}  // namespace

extern "C" {

FRANKEN_EXPORT int32_t baritone_pack_section(
    const int64_t* data,
    int32_t dataLen,
    int32_t bits,
    const uint8_t* entryClass,
    int32_t entryCount,
    int64_t* out128,
    int16_t* outFlagged
) {
    if (!entryClass || !out128 || !outFlagged || entryCount <= 0 || bits < 0 || bits > 32) return -1;

    // Single value: every block is entry 0
    if (bits == 0) {
        const uint8_t cls = entryClass[0];
        uint64_t word = 0;
        const uint64_t v = cacheBits(cls);
        for (int s = 0; s < 64; s += 2) word |= v << s;
        for (int32_t w = 0; w < SECTION_WORDS; ++w) out128[w] |= static_cast<int64_t>(word);
        if (!(cls & FLAG_MASK)) return 0;
        for (int32_t i = 0; i < SECTION_BLOCKS; ++i) outFlagged[i] = static_cast<int16_t>(i);
        return SECTION_BLOCKS;
    }

    const int32_t perLong = 64 / bits;
    const int32_t needed = (SECTION_BLOCKS + perLong - 1) / perLong;
    if (!data || dataLen < needed) return -1;

    // Per-entry cache bits and flags, so the block loop is one table lookup each
    uint8_t localClass[1024];
    const uint8_t* classes = entryClass;
    if (entryCount <= 1024) {
        std::memcpy(localClass, entryClass, static_cast<size_t>(entryCount));
        classes = localClass;
    }

    const uint64_t mask = (bits == 64) ? ~0ULL : ((1ULL << bits) - 1);
    int32_t flagged = 0;
    int32_t index = 0;
    uint64_t word = 0;

    for (int32_t l = 0; l < needed && index < SECTION_BLOCKS; ++l) {
        uint64_t value = static_cast<uint64_t>(data[l]);
        for (int32_t k = 0; k < perLong && index < SECTION_BLOCKS; ++k, ++index, value >>= bits) {
            const uint64_t entry = value & mask;
            if (entry >= static_cast<uint64_t>(entryCount)) return -1;
            const uint8_t cls = classes[entry];
            word |= cacheBits(cls) << ((index & 31) * 2);
            if ((index & 31) == 31) {
                out128[index >> 5] |= static_cast<int64_t>(word);
                word = 0;
            }
            if (cls & FLAG_MASK) outFlagged[flagged++] = static_cast<int16_t>(index);
        }
    }
    return flagged;
}

FRANKEN_EXPORT int32_t baritone_scan_section(
    const int64_t* data,
    int32_t dataLen,
    int32_t bits,
    int32_t arraySize,
    const uint8_t* filter,
    int32_t filterLen,
    int16_t* outIndices
) {
    if (!data || !filter || !outIndices || bits < 1 || bits > 32 || arraySize <= 0 || arraySize > 32768 ||
        filterLen <= 0) {
        return -1;
    }
    const int32_t perLong = 64 / bits;
    const int32_t needed = (arraySize + perLong - 1) / perLong;
    if (dataLen < needed) return -1;

    const uint64_t mask = (1ULL << bits) - 1;
    int32_t hits = 0;
    int32_t index = 0;
    for (int32_t l = 0; l < needed && index < arraySize; ++l) {
        uint64_t value = static_cast<uint64_t>(data[l]);
        if (value == 0 && !filter[0]) {  // a long of entry 0 (usually air) that is not wanted
            index += perLong;
            continue;
        }
        for (int32_t k = 0; k < perLong && index < arraySize; ++k, ++index, value >>= bits) {
            const uint64_t entry = value & mask;
            if (entry < static_cast<uint64_t>(filterLen) && filter[entry]) {
                outIndices[hits++] = static_cast<int16_t>(index);
            }
        }
    }
    return hits;
}

}  // extern "C"
