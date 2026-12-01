/*
 * This file is part of MeteorBounce, licensed under the GNU General Public License v3.0.
 */
package dev.babbaj.pathfinder;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Reads and writes blocks in a chunk handed out by {@link NetherPathfinder}. Chunk memory: 24 16-bit
 * "section entirely solid" markers, then 24 section bitmaps of 512 bytes with bit
 * {@code (y & 15) << 8 | z << 4 | x} set for a solid block (see native/src/elytra/ChunkStore.hpp).
 */
public final class Octree {

    private static final int HEADER_BYTES = 48;
    private static final int SECTION_BYTES = 512;

    /** All of memory; chunk addresses come from the native library and stay valid while Baritone holds its lock */
    private static final MemorySegment MEMORY = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);

    private Octree() {
    }

    private static boolean sectionMarked(long chunk, int section) {
        return MEMORY.get(ValueLayout.JAVA_SHORT_UNALIGNED, chunk + section * 2L) != 0;
    }

    private static long byteAddress(long chunk, int x, int y, int z) {
        final int bit = (y & 15) << 8 | z << 4 | x;
        return chunk + HEADER_BYTES + (long) (y >> 4) * SECTION_BYTES + (bit >> 3);
    }

    public static boolean getBlock(long chunk, int x, int y, int z) {
        if (sectionMarked(chunk, y >> 4)) {
            return true;
        }
        final int bit = (y & 15) << 8 | z << 4 | x;
        return (MEMORY.get(ValueLayout.JAVA_BYTE, byteAddress(chunk, x, y, z)) >> (bit & 7) & 1) != 0;
    }

    public static void setBlock(long chunk, int x, int y, int z, boolean solid) {
        final int section = y >> 4;
        if (sectionMarked(chunk, section)) {
            if (solid) {
                return;
            }
            // Expand the marker into explicit bits before clearing one
            MEMORY.asSlice(chunk + HEADER_BYTES + (long) section * SECTION_BYTES, SECTION_BYTES).fill((byte) 0xFF);
            MEMORY.set(ValueLayout.JAVA_SHORT_UNALIGNED, chunk + section * 2L, (short) 0);
        }
        final int bit = (y & 15) << 8 | z << 4 | x;
        final long address = byteAddress(chunk, x, y, z);
        final byte current = MEMORY.get(ValueLayout.JAVA_BYTE, address);
        final int mask = 1 << (bit & 7);
        MEMORY.set(ValueLayout.JAVA_BYTE, address, (byte) (solid ? current | mask : current & ~mask));
    }
}
