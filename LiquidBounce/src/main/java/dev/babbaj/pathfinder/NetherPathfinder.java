/*
 * This file is part of MeteorBounce, licensed under the GNU General Public License v3.0.
 */
package dev.babbaj.pathfinder;

import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeLibraryLoader;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The calls Baritone's elytra autopilot makes, implemented by MeteorBounce's native elytra pathfinder
 * (native/src/elytra). Coordinates are block coordinates with y counted from the dimension's lowest
 * block. See LiquidBounce/docs/superpowers/specs/2026-10-16-elytra-pathfinder-design.md.
 */
public final class NetherPathfinder {

    /** How raytraces treat chunks that are not loaded; GENERATE behaves as AIR (no terrain prediction) */
    public static final int CACHE_MISS_GENERATE = 0;
    public static final int CACHE_MISS_AIR = 1;
    public static final int CACHE_MISS_SOLID = 2;

    public static final int DIMENSION_OVERWORLD = 0;
    public static final int DIMENSION_NETHER = 1;
    public static final int DIMENSION_END = 2;

    /** Most positions one path may return; a longer path is cut and reported unfinished */
    private static final int PATH_CAPACITY = 262_144;

    private NetherPathfinder() {
    }

    /** Native entry points, bound on first use; null members when the library lacks them */
    private static final class Native {
        static final MethodHandle NEW_CONTEXT = bind("elytra_new_context", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_INT));
        // Not critical: every call below takes the chunk store's lock, which a running search holds (shared) for up to
        // its whole timeout. Waiting for it inside a critical call (a writer behind the search, a reader behind a
        // waiting writer) keeps the thread from a safepoint, and the next garbage collection stops every thread
        static final MethodHandle FREE_CONTEXT = bind("elytra_free_context", FunctionDescriptor.ofVoid(JAVA_LONG), false);
        static final MethodHandle ALLOCATE_CHUNK = bind("elytra_allocate_chunk", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT),
                false);
        static final MethodHandle GET_CHUNK = bind("elytra_get_chunk", FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT), false);
        static final MethodHandle GET_CHUNK_OR_DEFAULT = bind("elytra_get_chunk_or_default",
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT), false);
        static final MethodHandle HAS_CHUNK = bind("elytra_has_chunk_from_java", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT),
                false);
        static final MethodHandle CULL = bind("elytra_cull_far_chunks", FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT), false);
        static final MethodHandle IS_VISIBLE = bind("elytra_is_visible", FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_INT,
                JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE), false);
        static final MethodHandle IS_VISIBLE_MULTI = bind("elytra_is_visible_multi",
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT), false);
        static final MethodHandle RAYTRACE = bind("elytra_raytrace",
                FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS), false);
        // Not critical: a search runs up to Baritone's 10 s timeout, and a critical call would hold up
        // safepoints and garbage collection (and so the whole game) for that long
        static final MethodHandle PATH_FIND = bind("elytra_path_find", FunctionDescriptor.of(JAVA_INT, JAVA_LONG,
                JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_DOUBLE,
                ADDRESS, JAVA_INT, ADDRESS), false);
        static final MethodHandle CANCEL = bind("elytra_cancel", FunctionDescriptor.of(JAVA_INT, JAVA_LONG));
        // MeteorBounce's own pilot (not called by Baritone): margin, zones and low-flight cost
        static final MethodHandle PATH_FIND_EX = bind("elytra_path_find_ex", FunctionDescriptor.of(JAVA_INT, JAVA_LONG,
                JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_DOUBLE,
                ADDRESS, JAVA_INT, JAVA_INT, JAVA_DOUBLE, ADDRESS, JAVA_INT, ADDRESS), false);
        // MeteorBounce's own pilot: a whole chunk copied in, and one block written, under the store's unique lock
        static final MethodHandle INSERT_CHUNK = bind("elytra_insert_chunk",
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG), false);
        static final MethodHandle SET_BLOCK = bind("elytra_set_block",
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT), false);

        static final boolean AVAILABLE = NEW_CONTEXT != null && FREE_CONTEXT != null && ALLOCATE_CHUNK != null
                && GET_CHUNK != null && GET_CHUNK_OR_DEFAULT != null && HAS_CHUNK != null && CULL != null
                && IS_VISIBLE != null && IS_VISIBLE_MULTI != null && RAYTRACE != null && PATH_FIND != null && CANCEL != null;

        /** Short calls that take no lock are critical */
        private static MethodHandle bind(String name, FunctionDescriptor descriptor) {
            return bind(name, descriptor, true);
        }

        private static MethodHandle bind(String name, FunctionDescriptor descriptor, boolean critical) {
            try {
                if (!NativeLibraryLoader.INSTANCE.isLoaded()) {
                    return null;
                }
                MemorySegment symbol = NativeLibraryLoader.INSTANCE.findSymbol(name);
                if (symbol == null) {
                    return null;
                }
                return critical
                        ? Linker.nativeLinker().downcallHandle(symbol, descriptor, Linker.Option.critical(true))
                        : Linker.nativeLinker().downcallHandle(symbol, descriptor);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** Per-thread off-heap scratch for array arguments: a call that is not critical cannot take heap arrays */
    private static final ThreadLocal<MemorySegment[]> SCRATCH = ThreadLocal.withInitial(() -> new MemorySegment[]{MemorySegment.NULL});

    private static MemorySegment scratch(long bytes) {
        final MemorySegment[] held = SCRATCH.get();
        if (held[0].byteSize() < bytes) {
            held[0] = Arena.ofAuto().allocate(Math.max(bytes, 4096), Double.BYTES);
        }
        return held[0];
    }

    /** Off-heap output for a non-critical search call: positions, then the finished flag */
    private static final ThreadLocal<MemorySegment> PATH_BUFFER = ThreadLocal.withInitial(
            () -> Arena.ofAuto().allocate(PATH_CAPACITY * Long.BYTES + Long.BYTES, Long.BYTES));

    /** Rethrows what a native call cannot throw: downcall handles only declare Throwable */
    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) return e;
        if (t instanceof Error e) throw e;
        return new IllegalStateException(t);
    }

    public static boolean isThisSystemSupported() {
        return Native.AVAILABLE;
    }

    /** seed, cache directory and allocator are not used: no terrain prediction, no disk cache */
    public static long newContext(long seed, String baritoneCacheDirCanBeNull, int dimension, int maxHeight, boolean allocator) {
        try {
            return (long) Native.NEW_CONTEXT.invokeExact(dimension, maxHeight);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static void freeContext(long context) {
        try {
            Native.FREE_CONTEXT.invokeExact(context);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long allocateAndInsertChunk(long context, int x, int z) {
        try {
            return (long) Native.ALLOCATE_CHUNK.invokeExact(context, x, z);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long getChunk(long context, int x, int z) {
        try {
            return (long) Native.GET_CHUNK.invokeExact(context, x, z);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long getChunkOrDefault(long context, int x, int z, boolean solid) {
        try {
            return (long) Native.GET_CHUNK_OR_DEFAULT.invokeExact(context, x, z, solid ? 1 : 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static boolean hasChunkFromJava(long context, int x, int z) {
        try {
            return (int) Native.HAS_CHUNK.invokeExact(context, x, z) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static void cullFarChunks(long context, int chunkX, int chunkZ, int maxDistanceBlocks) {
        try {
            Native.CULL.invokeExact(context, chunkX, chunkZ, maxDistanceBlocks);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * A path from (x1, y1, z1) to (x2, y2, z2), or null when there is none or the search was cancelled.
     * refine is ignored (Baritone always passes false).
     */
    public static PathSegment pathFind(long context, int x1, int y1, int z1, int x2, int y2, int z2,
                                       boolean atLeastX4, boolean refine, int timeoutMs,
                                       boolean useAirIfChunkNotLoaded, double fakeChunkCost) {
        final MemorySegment buffer = PATH_BUFFER.get();
        final MemorySegment positions = buffer.asSlice(0, PATH_CAPACITY * (long) Long.BYTES);
        final MemorySegment finished = buffer.asSlice(PATH_CAPACITY * (long) Long.BYTES, Integer.BYTES);
        final int count;
        try {
            count = (int) Native.PATH_FIND.invokeExact(context, x1, y1, z1, x2, y2, z2, atLeastX4 ? 1 : 0, timeoutMs,
                    useAirIfChunkNotLoaded ? 1 : 0, fakeChunkCost, positions, PATH_CAPACITY, finished);
        } catch (Throwable t) {
            throw rethrow(t);
        }
        // No path (-1) or cancelled (-2): Baritone treats null as a failed calculation
        if (count <= 0) {
            return null;
        }
        final long[] packed = positions.asSlice(0, count * (long) Long.BYTES).toArray(JAVA_LONG);
        return new PathSegment(packed, finished.get(JAVA_INT, 0) != 0);
    }

    /** The pilot's search is available (the library may predate it) */
    public static boolean hasPathFindEx() {
        return Native.AVAILABLE && Native.PATH_FIND_EX != null;
    }

    /**
     * elytra_path_find_ex: margin blocks of air around each 2x2x2 cell (unloaded chunks are air costing 8x,
     * as Baritone asks), zones (9 doubles each, see the
     * native header) and low-flight cost; packed positions as {@link #pathFind}, or null.
     */
    public static PathSegment pathFindEx(long context, int x1, int y1, int z1, int x2, int y2, int z2, int margin,
                                         int timeoutMs, double[] zones, int lowY, double lowFactor) {
        final MemorySegment buffer = PATH_BUFFER.get();
        final MemorySegment positions = buffer.asSlice(0, PATH_CAPACITY * (long) Long.BYTES);
        final MemorySegment finished = buffer.asSlice(PATH_CAPACITY * (long) Long.BYTES, Integer.BYTES);
        // Off-heap: the call is not critical, so heap arrays cannot be passed
        final MemorySegment zoneMemory = Arena.ofAuto().allocate(Math.max(zones.length, 1) * (long) Double.BYTES, Double.BYTES);
        MemorySegment.copy(zones, 0, zoneMemory, JAVA_DOUBLE, 0, zones.length);
        final int count;
        try {
            count = (int) Native.PATH_FIND_EX.invokeExact(context, x1, y1, z1, x2, y2, z2, margin, timeoutMs, 1, 8.0,
                    zoneMemory, zones.length / 9, lowY, lowFactor, positions, PATH_CAPACITY, finished);
        } catch (Throwable t) {
            throw rethrow(t);
        }
        if (count <= 0) {
            return null;
        }
        final long[] packed = positions.asSlice(0, count * (long) Long.BYTES).toArray(JAVA_LONG);
        return new PathSegment(packed, finished.get(JAVA_INT, 0) != 0);
    }

    /** The pilot's locked chunk writes are available (the library may predate them) */
    public static boolean hasLockedWrites() {
        return Native.AVAILABLE && Native.INSERT_CHUNK != null && Native.SET_BLOCK != null;
    }

    /**
     * elytra_insert_chunk: copies a whole packed chunk (chunk coordinates) into the store under its unique lock,
     * replacing any old one, so a search never sees it half written. False when the native call refuses it.
     */
    public static boolean insertChunk(long context, int x, int z, MemorySegment bytes) {
        try {
            return (int) Native.INSERT_CHUNK.invokeExact(context, x, z, bytes, bytes.byteSize()) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** elytra_set_block: one block (y from the dimension's lowest block) under the store's unique lock; false when the chunk is absent */
    public static boolean setBlock(long context, int x, int y, int z, boolean solid) {
        try {
            return (int) Native.SET_BLOCK.invokeExact(context, x, y, z, solid ? 1 : 0) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static boolean isVisible(long context, int fakeChunkMode, double x1, double y1, double z1,
                                    double x2, double y2, double z2) {
        try {
            return (int) Native.IS_VISIBLE.invokeExact(context, fakeChunkMode, x1, y1, z1, x2, y2, z2) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** With anyIfTrueElseAll the index of the first visible segment, otherwise of the first one that is not; -1 when none */
    public static int isVisibleMulti(long context, int fakeChunkMode, int inputs, double[] start, double[] end,
                                     boolean anyIfTrueElseAll) {
        final long bytes = inputs * 3L * Double.BYTES;
        final MemorySegment memory = scratch(2 * bytes);
        final MemorySegment src = memory.asSlice(0, bytes);
        final MemorySegment dst = memory.asSlice(bytes, bytes);
        MemorySegment.copy(start, 0, src, JAVA_DOUBLE, 0, inputs * 3);
        MemorySegment.copy(end, 0, dst, JAVA_DOUBLE, 0, inputs * 3);
        try {
            return (int) Native.IS_VISIBLE_MULTI.invokeExact(context, fakeChunkMode, inputs, src, dst, anyIfTrueElseAll ? 1 : 0);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static void raytrace(long context, int fakeChunkMode, int inputs, double[] start, double[] end,
                                boolean[] hitsOut, double[] hitPosOutCanBeNull) {
        final long bytes = inputs * 3L * Double.BYTES;
        final MemorySegment memory = scratch(3 * bytes + inputs);
        final MemorySegment src = memory.asSlice(0, bytes);
        final MemorySegment dst = memory.asSlice(bytes, bytes);
        final MemorySegment positions = memory.asSlice(2 * bytes, bytes);
        final MemorySegment hits = memory.asSlice(3 * bytes, inputs);
        MemorySegment.copy(start, 0, src, JAVA_DOUBLE, 0, inputs * 3);
        MemorySegment.copy(end, 0, dst, JAVA_DOUBLE, 0, inputs * 3);
        // A typed local: inside invokeExact a conditional expression would be typed Object
        final MemorySegment hitPos = hitPosOutCanBeNull == null ? MemorySegment.NULL : positions;
        try {
            Native.RAYTRACE.invokeExact(context, fakeChunkMode, inputs, src, dst, hits, hitPos);
        } catch (Throwable t) {
            throw rethrow(t);
        }
        for (int i = 0; i < inputs; i++) {
            hitsOut[i] = hits.get(JAVA_BYTE, i) != 0;
        }
        if (hitPosOutCanBeNull != null) {
            MemorySegment.copy(positions, JAVA_DOUBLE, 0, hitPosOutCanBeNull, 0, inputs * 3);
        }
    }

    public static boolean cancel(long context) {
        try {
            return (int) Native.CANCEL.invokeExact(context) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }
}
