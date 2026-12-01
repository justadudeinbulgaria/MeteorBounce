/*
 * This file is part of MeteorBounce / Frankenstein.
 * High-performance Dear ImGui native HUD engine & memory telemetry binding.
 */
package net.ccbluex.liquidbounce.frankenstein.nativeopt

import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.io.File
import java.lang.foreign.*
import java.lang.invoke.MethodHandle
import java.nio.ByteOrder

object NativeImGuiEngine {

    var isLoaded = false
        private set

    private var initHandle: MethodHandle? = null
    private var shutdownHandle: MethodHandle? = null
    private var resizeHandle: MethodHandle? = null
    private var pushSampleHandle: MethodHandle? = null
    private var getStatsHandle: MethodHandle? = null
    private var generatePrimitivesHandle: MethodHandle? = null

    // Performance telemetry handles
    private var pushFrameHandle: MethodHandle? = null
    private var pushNetworkHandle: MethodHandle? = null
    private var getPerfStatsHandle: MethodHandle? = null
    private var genFrametimePrimsHandle: MethodHandle? = null

    // Direct pre-allocated buffers for zero-garbage data transfer
    private val arena = NativeLibraryLoader.arena
    private val statsBuffer: MemorySegment = arena.allocate(64L + 64L * 4L)
    private val perfBuffer: MemorySegment = arena.allocate(1024L)
    private val memoryPrimitivesBuffer: MemorySegment = arena.allocate(1024L * 9L * 4L)
    private val frametimePrimitivesBuffer: MemorySegment = arena.allocate(1024L * 9L * 4L)

    private val statsUsedSeg = statsBuffer.asSlice(0, 8)
    private val statsMaxSeg = statsBuffer.asSlice(8, 8)
    private val statsPctSeg = statsBuffer.asSlice(16, 8)
    private val statsRateSeg = statsBuffer.asSlice(24, 8)
    private val statsMinSeg = statsBuffer.asSlice(32, 8)
    private val statsMaxObsSeg = statsBuffer.asSlice(40, 8)
    private val statsAvgSeg = statsBuffer.asSlice(48, 8)
    private val statsGcSeg = statsBuffer.asSlice(56, 4)
    private val statsSamplesSeg = statsBuffer.asSlice(64, 64 * 4)

    private val perfCurFpsSeg = perfBuffer.asSlice(0, 8)
    private val perfAvgFpsSeg = perfBuffer.asSlice(8, 8)
    private val perfLow1Seg = perfBuffer.asSlice(16, 8)
    private val perfLow01Seg = perfBuffer.asSlice(24, 8)
    private val perfJitterSeg = perfBuffer.asSlice(32, 8)
    private val perfStuttersSeg = perfBuffer.asSlice(40, 4)
    private val perfCurTpsSeg = perfBuffer.asSlice(48, 4)
    private val perfAvgTpsSeg = perfBuffer.asSlice(52, 4)
    private val perfCurPingSeg = perfBuffer.asSlice(56, 8)
    private val perfAvgPingSeg = perfBuffer.asSlice(64, 8)
    private val perfPingJitterSeg = perfBuffer.asSlice(72, 8)
    private val perfFtSamplesSeg = perfBuffer.asSlice(80, 64 * 4)
    private val perfTpsSamplesSeg = perfBuffer.asSlice(336, 64 * 4)

    private val samplesArray = FloatArray(64)
    private val frametimeSamplesArray = FloatArray(64)
    private val tpsSamplesArray = FloatArray(64)
    private var lastSampleTime = System.nanoTime()

    data class MemoryStats(
        val usedMb: Double,
        val maxMb: Double,
        val percent: Double,
        val allocRateMbPerSec: Double,
        val minMb: Double,
        val maxObservedMb: Double,
        val avgMb: Double,
        val gcCount: Int,
        val samples: FloatArray
    )

    data class PerformanceStats(
        val currentFps: Double,
        val avgFps: Double,
        val onePercentLowFps: Double,
        val pointOnePercentLowFps: Double,
        val jitterMs: Double,
        val stutterCount: Int,
        val currentTps: Float,
        val avgTps: Float,
        val currentPingMs: Double,
        val avgPingMs: Double,
        val pingJitterMs: Double,
        val frametimeSamples: FloatArray,
        val tpsSamples: FloatArray
    )

    init {
        tryLoad()
    }

    private fun tryLoad() {
        if (!NativeLibraryLoader.isLoaded) return

        try {
            val linker = Linker.nativeLinker()

            val initSym = NativeLibraryLoader.findSymbol("native_imgui_init")
            val shutdownSym = NativeLibraryLoader.findSymbol("native_imgui_shutdown")
            val resizeSym = NativeLibraryLoader.findSymbol("native_imgui_resize")
            val pushSym = NativeLibraryLoader.findSymbol("native_imgui_push_memory_sample")
            val getStatsSym = NativeLibraryLoader.findSymbol("native_imgui_get_memory_stats")
            val genPrimsSym = NativeLibraryLoader.findSymbol("native_imgui_generate_memory_primitives")

            if (initSym != null && pushSym != null && getStatsSym != null && genPrimsSym != null) {
                initHandle = linker.downcallHandle(
                    initSym,
                    FunctionDescriptor.ofVoid(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
                )
                if (shutdownSym != null) {
                    shutdownHandle = linker.downcallHandle(shutdownSym, FunctionDescriptor.ofVoid())
                }
                if (resizeSym != null) {
                    resizeHandle = linker.downcallHandle(
                        resizeSym,
                        FunctionDescriptor.ofVoid(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
                    )
                }
                pushSampleHandle = linker.downcallHandle(
                    pushSym,
                    FunctionDescriptor.ofVoid(
                        ValueLayout.JAVA_DOUBLE, // usedBytes
                        ValueLayout.JAVA_DOUBLE, // maxBytes
                        ValueLayout.JAVA_DOUBLE, // freeBytes
                        ValueLayout.JAVA_DOUBLE  // deltaTime
                    )
                )
                getStatsHandle = linker.downcallHandle(
                    getStatsSym,
                    FunctionDescriptor.ofVoid(
                        ValueLayout.ADDRESS, // outUsedMb
                        ValueLayout.ADDRESS, // outMaxMb
                        ValueLayout.ADDRESS, // outPercent
                        ValueLayout.ADDRESS, // outAllocRateMb
                        ValueLayout.ADDRESS, // outMinMb
                        ValueLayout.ADDRESS, // outMaxObservedMb
                        ValueLayout.ADDRESS, // outAvgMb
                        ValueLayout.ADDRESS, // outGcCount
                        ValueLayout.ADDRESS, // outSamples
                        ValueLayout.JAVA_INT // sampleCount
                    )
                )
                generatePrimitivesHandle = linker.downcallHandle(
                    genPrimsSym,
                    FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_FLOAT,  // x
                        ValueLayout.JAVA_FLOAT,  // y
                        ValueLayout.JAVA_FLOAT,  // width
                        ValueLayout.JAVA_FLOAT,  // height
                        ValueLayout.ADDRESS,     // outBuffer
                        ValueLayout.JAVA_INT     // maxFloats
                    )
                )

                val pushFrameSym = NativeLibraryLoader.findSymbol("native_perf_push_frame")
                val pushNetworkSym = NativeLibraryLoader.findSymbol("native_perf_push_network")
                val getPerfStatsSym = NativeLibraryLoader.findSymbol("native_perf_get_stats")
                val genFrametimePrimsSym = NativeLibraryLoader.findSymbol("native_imgui_generate_frametime_primitives")

                if (pushFrameSym != null) {
                    pushFrameHandle = linker.downcallHandle(pushFrameSym, FunctionDescriptor.ofVoid(ValueLayout.JAVA_DOUBLE))
                }
                if (pushNetworkSym != null) {
                    pushNetworkHandle = linker.downcallHandle(pushNetworkSym, FunctionDescriptor.ofVoid(ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_DOUBLE))
                }
                if (getPerfStatsSym != null) {
                    getPerfStatsHandle = linker.downcallHandle(
                        getPerfStatsSym,
                        FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        )
                    )
                }
                if (genFrametimePrimsSym != null) {
                    genFrametimePrimsHandle = linker.downcallHandle(
                        genFrametimePrimsSym,
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                            ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        )
                    )
                }

                // Initialize ImGui context with default resolution
                initHandle?.invoke(1920, 1080)

                isLoaded = true
                logger.info("[Frankenstein] Dear ImGui NativeEngine initialized via shared loader")
            }
        } catch (t: Throwable) {
            logger.warn("[Frankenstein] Failed binding Dear ImGui native symbols: {}", t.message)
        }
    }

    private var cachedMemoryStats: MemoryStats? = null

    /**
     * Samples the JVM heap and feeds high-frequency metrics into the native ImGui ring buffer.
     *
     * Several HUD components call this every frame. Pushing a sample per call would clamp dt to
     * the 1ms floor (inflating the allocation rate) and shrink the ring buffer's history, so
     * calls within 40ms share one sample.
     */
    fun sampleMemory(): MemoryStats? {
        val cached = cachedMemoryStats
        if (cached != null && System.nanoTime() - lastSampleTime < 40_000_000L) {
            return cached
        }
        return sampleMemoryUncached().also { cachedMemoryStats = it }
    }

    private fun sampleMemoryUncached(): MemoryStats? {
        val now = System.nanoTime()
        val dt = ((now - lastSampleTime) / 1_000_000_000.0).coerceIn(0.001, 1.0)
        lastSampleTime = now

        val runtime = Runtime.getRuntime()
        val total = runtime.totalMemory().toDouble()
        val free = runtime.freeMemory().toDouble()
        val used = (total - free).coerceAtLeast(0.0)
        val max = runtime.maxMemory().toDouble()

        if (isLoaded && pushSampleHandle != null && getStatsHandle != null) {
            try {
                pushSampleHandle?.invoke(used, max, free, dt)

                getStatsHandle?.invoke(
                    statsUsedSeg, statsMaxSeg, statsPctSeg, statsRateSeg, statsMinSeg, statsMaxObsSeg, statsAvgSeg, statsGcSeg,
                    statsSamplesSeg, 64
                )

                val usedMb = statsUsedSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val maxMb = statsMaxSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val percent = statsPctSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val allocRate = statsRateSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val minMb = statsMinSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val maxObsMb = statsMaxObsSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val avgMb = statsAvgSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val gcCount = statsGcSeg.get(ValueLayout.JAVA_INT, 0)

                for (i in 0 until 64) {
                    samplesArray[i] = statsSamplesSeg.get(ValueLayout.JAVA_FLOAT, i * 4L)
                }

                return MemoryStats(
                    usedMb = usedMb,
                    maxMb = maxMb,
                    percent = percent,
                    allocRateMbPerSec = allocRate,
                    minMb = minMb,
                    maxObservedMb = maxObsMb,
                    avgMb = avgMb,
                    gcCount = gcCount,
                    samples = samplesArray.copyOf()
                )
            } catch (t: Throwable) {
                logger.warn("[Frankenstein] ImGui native memory sampling error: {}", t.message)
            }
        }

        // Fallback if native library is not loaded
        val usedMb = used / (1024.0 * 1024.0)
        val maxMb = max / (1024.0 * 1024.0)
        val pct = if (maxMb > 0) (usedMb / maxMb * 100.0) else 0.0
        return MemoryStats(
            usedMb = usedMb,
            maxMb = maxMb,
            percent = pct,
            allocRateMbPerSec = 0.0,
            minMb = usedMb,
            maxObservedMb = usedMb,
            avgMb = usedMb,
            gcCount = 0,
            samples = samplesArray.copyOf()
        )
    }

    /**
     * Direct C++ primitive generator for zero-overhead rendering in Minecraft GuiGraphics.
     * Invokes native Dear ImGui math & layout pipeline to output pre-calculated quads and polyline segments.
     * @return Number of primitives written into primitivesBuffer. Each primitive occupies 9 floats (36 bytes).
     */
    fun generatePrimitives(x: Float, y: Float, width: Float, height: Float): Int {
        if (!isLoaded || generatePrimitivesHandle == null) return 0
        try {
            val win = mc.window
            updateViewport(win.width, win.height)
        } catch (_: Throwable) {}
        return try {
            val count = generatePrimitivesHandle?.invoke(
                x, y, width, height, memoryPrimitivesBuffer, 1024 * 9
            ) as? Int ?: 0
            count
        } catch (_: Throwable) {
            0
        }
    }

    fun pushFrameSample(deltaMs: Double) {
        if (!isLoaded || pushFrameHandle == null) {
            fallbackPerformance.pushFrame(deltaMs)
            return
        }
        try {
            pushFrameHandle?.invoke(deltaMs)
        } catch (_: Throwable) {}
    }

    fun pushNetworkSample(tps: Float, pingMs: Double) {
        if (!isLoaded || pushNetworkHandle == null) {
            fallbackPerformance.pushNetwork(tps, pingMs)
            return
        }
        try {
            pushNetworkHandle?.invoke(tps, pingMs)
        } catch (_: Throwable) {}
    }

    /** Pure-Kotlin statistics for platforms without the native library. */
    private val fallbackPerformance = FallbackPerformanceStats()

    private var lastSampleTimeMs = 0L
    private var cachedPerformanceStats: PerformanceStats? = null

    fun samplePerformance(): PerformanceStats {
        val now = System.currentTimeMillis()
        val cached = cachedPerformanceStats
        if (cached != null && now - lastSampleTimeMs < 40L) {
            return cached
        }

        if (isLoaded && getPerfStatsHandle != null) {
            try {
                getPerfStatsHandle?.invoke(
                    perfCurFpsSeg, perfAvgFpsSeg, perfLow1Seg, perfLow01Seg, perfJitterSeg, perfStuttersSeg,
                    perfCurTpsSeg, perfAvgTpsSeg, perfCurPingSeg, perfAvgPingSeg, perfPingJitterSeg,
                    perfFtSamplesSeg, perfTpsSamplesSeg, 64
                )

                val curFps = perfCurFpsSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val avgFps = perfAvgFpsSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val low1 = perfLow1Seg.get(ValueLayout.JAVA_DOUBLE, 0)
                val low01 = perfLow01Seg.get(ValueLayout.JAVA_DOUBLE, 0)
                val jitter = perfJitterSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val stutters = perfStuttersSeg.get(ValueLayout.JAVA_INT, 0)
                val curTps = perfCurTpsSeg.get(ValueLayout.JAVA_FLOAT, 0)
                val avgTps = perfAvgTpsSeg.get(ValueLayout.JAVA_FLOAT, 0)
                val curPing = perfCurPingSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val avgPing = perfAvgPingSeg.get(ValueLayout.JAVA_DOUBLE, 0)
                val pingJitter = perfPingJitterSeg.get(ValueLayout.JAVA_DOUBLE, 0)

                for (i in 0 until 64) {
                    frametimeSamplesArray[i] = perfFtSamplesSeg.get(ValueLayout.JAVA_FLOAT, i * 4L)
                    tpsSamplesArray[i] = perfTpsSamplesSeg.get(ValueLayout.JAVA_FLOAT, i * 4L)
                }

                val stats = PerformanceStats(
                    currentFps = curFps,
                    avgFps = avgFps,
                    onePercentLowFps = low1,
                    pointOnePercentLowFps = low01,
                    jitterMs = jitter,
                    stutterCount = stutters,
                    currentTps = curTps,
                    avgTps = avgTps,
                    currentPingMs = curPing,
                    avgPingMs = avgPing,
                    pingJitterMs = pingJitter,
                    frametimeSamples = frametimeSamplesArray.copyOf(),
                    tpsSamples = tpsSamplesArray.copyOf()
                )
                cachedPerformanceStats = stats
                lastSampleTimeMs = now
                return stats
            } catch (t: Throwable) {
                logger.warn("[Frankenstein] ImGui native perf sampling error: {}", t.message)
            }
        }

        return fallbackPerformance.stats(frametimeSamplesArray.copyOf(), tpsSamplesArray.copyOf()).also {
            cachedPerformanceStats = it
            lastSampleTimeMs = now
        }
    }

    @Volatile
    private var lastWidth = -1
    @Volatile
    private var lastHeight = -1

    fun updateViewport(width: Int, height: Int) {
        if (width > 0 && height > 0 && (width != lastWidth || height != lastHeight)) {
            lastWidth = width
            lastHeight = height
            resize(width, height)
        }
    }

    fun generateFrametimePrimitives(x: Float, y: Float, width: Float, height: Float): Int {
        if (!isLoaded || genFrametimePrimsHandle == null) return 0
        try {
            val win = mc.window
            updateViewport(win.width, win.height)
        } catch (_: Throwable) {}
        return try {
            val count = genFrametimePrimsHandle?.invoke(
                x, y, width, height, frametimePrimitivesBuffer, 1024 * 9
            ) as? Int ?: 0
            count
        } catch (_: Throwable) {
            0
        }
    }

    fun resize(width: Int, height: Int) {
        if (!isLoaded || resizeHandle == null) return
        try {
            resizeHandle?.invoke(width, height)
        } catch (_: Throwable) {}
    }

    fun getMemoryPrimitiveData(): MemorySegment = memoryPrimitivesBuffer
    fun getFrametimePrimitiveData(): MemorySegment = frametimePrimitivesBuffer

    fun renderMemoryPrimitives(ctx: GuiGraphicsExtractor, count: Int) {
        renderPrimitives(ctx, count, memoryPrimitivesBuffer)
    }

    fun renderFrametimePrimitives(ctx: GuiGraphicsExtractor, count: Int) {
        renderPrimitives(ctx, count, frametimePrimitivesBuffer)
    }

    fun renderPrimitives(
        ctx: GuiGraphicsExtractor,
        count: Int,
        buffer: MemorySegment = memoryPrimitivesBuffer
    ) {
        if (count <= 0) return
        for (i in 0 until count) {
            val base = (i * 9 * 4).toLong()
            val type = buffer.get(ValueLayout.JAVA_FLOAT, base)
            val x1 = buffer.get(ValueLayout.JAVA_FLOAT, base + 4)
            val y1 = buffer.get(ValueLayout.JAVA_FLOAT, base + 8)
            val x2 = buffer.get(ValueLayout.JAVA_FLOAT, base + 12)
            val y2 = buffer.get(ValueLayout.JAVA_FLOAT, base + 16)
            val r = (buffer.get(ValueLayout.JAVA_FLOAT, base + 20) * 255f).toInt().coerceIn(0, 255)
            val g = (buffer.get(ValueLayout.JAVA_FLOAT, base + 24) * 255f).toInt().coerceIn(0, 255)
            val b = (buffer.get(ValueLayout.JAVA_FLOAT, base + 28) * 255f).toInt().coerceIn(0, 255)
            val a = (buffer.get(ValueLayout.JAVA_FLOAT, base + 32) * 255f).toInt().coerceIn(0, 255)
            val color = (a shl 24) or (r shl 16) or (g shl 8) or b

            when (type) {
                1.0f -> {
                    ctx.fill(x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt(), color)
                }
                2.0f -> {
                    val left = x1.toInt()
                    val top = y1.toInt()
                    val right = x2.toInt()
                    val bottom = y2.toInt()
                    ctx.fill(left, top, right, top + 1, color)
                    ctx.fill(left, bottom - 1, right, bottom, color)
                    ctx.fill(left, top + 1, left + 1, bottom - 1, color)
                    ctx.fill(right - 1, top + 1, right, bottom - 1, color)
                }
                3.0f -> {
                    val dy = kotlin.math.abs(y2 - y1)
                    val dx = kotlin.math.abs(x2 - x1)
                    val steps = kotlin.math.max(dx, dy).toInt().coerceAtLeast(1)
                    for (s in 0..steps) {
                        val t = s.toFloat() / steps
                        val px = x1 + (x2 - x1) * t
                        val py = y1 + (y2 - y1) * t
                        ctx.fill(px.toInt(), py.toInt(), (px + 1.5f).toInt(), (py + 1.5f).toInt(), color)
                    }
                }
            }
        }
    }
}
