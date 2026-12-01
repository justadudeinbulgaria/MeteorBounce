/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeLibraryLoader
import net.ccbluex.liquidbounce.utils.client.logger
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

/** Simulation overrides for one batch job (`SimOverrideFlags`); null = not overridden. */
internal data class SimOverridesAbi(
    val jumpImpulse: Float? = null,
    val stepHeight: Float? = null,
    val velX: Float? = null,
    val velY: Float? = null,
    val velZ: Float? = null,
) {
    val flags: Int
        get() = (if (jumpImpulse != null) 1 else 0) or (if (stepHeight != null) 2 else 0) or
            (if (velX != null || velY != null || velZ != null) 4 else 0)

    companion object {
        val NONE = SimOverridesAbi()
    }
}

/** Ballistic parameters for `model = 2` jobs (items, falling blocks, airborne non-players). */
internal data class BallisticAbi(
    val gravity: Float,
    val drag: Float,
    val groundFriction: Float,
    val halfWidth: Float,
    val height: Float,
)

/**
 * One rollout of a `tungsten_simulate_batch` call. [outOffset] is assigned by [simulateBatch]
 * (jobs are laid out contiguously); it is only meaningful when encoding a job directly.
 */
internal data class BatchJobSpec(
    val startIndex: Int,
    val model: Int,
    val ticks: Int,
    val inputOffset: Int,
    val inputCount: Int,
    val ignoreEntityId: Int = 0,
    val outOffset: Int = 0,
    val overrides: SimOverridesAbi = SimOverridesAbi.NONE,
    val ballistic: BallisticAbi? = null,
)

/** Struct-of-arrays view of a batch result: job j, tick t (0 = first simulated tick). */
internal class BatchResult(
    private val offsets: IntArray,
    val ticks: IntArray,
    private val px: FloatArray, private val py: FloatArray, private val pz: FloatArray,
    private val pvx: FloatArray, private val pvy: FloatArray, private val pvz: FloatArray,
    private val pfall: FloatArray, private val peye: FloatArray,
    private val pflags: IntArray, private val phazard: IntArray,
    /** Each job's complete final state, the start of a continuation. */
    val lastStates: List<PlayerPhysicsSnapshot>,
) {
    private fun i(job: Int, t: Int) = offsets[job] + t
    fun x(job: Int, t: Int) = px[i(job, t)]
    fun y(job: Int, t: Int) = py[i(job, t)]
    fun z(job: Int, t: Int) = pz[i(job, t)]
    fun vx(job: Int, t: Int) = pvx[i(job, t)]
    fun vy(job: Int, t: Int) = pvy[i(job, t)]
    fun vz(job: Int, t: Int) = pvz[i(job, t)]
    fun fallDistance(job: Int, t: Int) = pfall[i(job, t)]
    fun eyeHeight(job: Int, t: Int) = peye[i(job, t)]
    fun flags(job: Int, t: Int) = pflags[i(job, t)]
    fun hazardBits(job: Int, t: Int) = phazard[i(job, t)]
}

/** Weighted alternative inputs for one tracked player (`tungsten_query_hypotheses`). */
internal class HypothesisSet(
    val start: PlayerPhysicsSnapshot,
    val controls: List<NativeControlInput>,
    val weights: FloatArray,
    val kinds: ByteArray,
)

/** Handles and scratch for the prediction-core C ABI (kept apart from [TungstenNative] to keep it small). */
@Suppress("MagicNumber")
internal object TungstenPredictionNative {
    const val MAX_JOBS = 64
    const val MAX_STATES = MAX_JOBS * TungstenNative.MAX_FORWARD_SIM_TICKS
    const val MAX_INPUTS = 4096
    const val MAX_HYP_IDS = 32
    const val MAX_HYP_K = 6

    private fun bind(symbol: String, descriptor: FunctionDescriptor): MethodHandle? = runCatching {
        if (!NativeLibraryLoader.isLoaded) return null
        val address = NativeLibraryLoader.findSymbol(symbol) ?: return null
        Linker.nativeLinker().downcallHandle(address, descriptor)
    }.onFailure {
        logger.warn("[Tungsten] Native symbol {} unavailable: {}", symbol, it.message)
    }.getOrNull()

    private val A = ValueLayout.ADDRESS
    private val I = ValueLayout.JAVA_INT

    val batchHandle: MethodHandle? = bind(
        "tungsten_simulate_batch", FunctionDescriptor.of(I, A, A, I, A, I, A, I, A, I),
    )
    val hypothesesHandle: MethodHandle? = bind(
        "tungsten_query_hypotheses", FunctionDescriptor.of(I, A, A, I, I, A, A, A, A, A),
    )
    val worldVersionHandle: MethodHandle? = bind(
        "tungsten_world_version", FunctionDescriptor.of(ValueLayout.JAVA_LONG, A),
    )
    val worldChangedHandle: MethodHandle? = bind(
        "tungsten_world_changed_since",
        FunctionDescriptor.of(ValueLayout.JAVA_BYTE, A, ValueLayout.JAVA_LONG, I, I, I, I, I, I),
    )

    val available: Boolean = TungstenNative.isAvailable && batchHandle != null && hypothesesHandle != null &&
        worldVersionHandle != null && worldChangedHandle != null

    class Scratch {
        private val arena: Arena = Arena.ofAuto()
        val starts: MemorySegment = arena.allocate(TungstenNative.SIM_STATE_BYTES * MAX_JOBS, 64L)
        val jobs: MemorySegment = arena.allocate(TungstenAbi.BATCH_JOB_BYTES * MAX_JOBS, 8L)
        val inputs: MemorySegment = arena.allocate(TungstenNative.CONTROL_INPUT_BYTES * MAX_INPUTS, 8L)
        val out: MemorySegment = arena.allocate(TungstenNative.SIM_STATE_BYTES * MAX_STATES, 64L)
        val ids: MemorySegment = arena.allocate(4L * MAX_HYP_IDS, 8L)
        val hStarts: MemorySegment = arena.allocate(TungstenNative.SIM_STATE_BYTES * MAX_HYP_IDS, 64L)
        val hControls: MemorySegment = arena.allocate(TungstenNative.CONTROL_INPUT_BYTES * MAX_HYP_IDS * MAX_HYP_K, 8L)
        val hWeights: MemorySegment = arena.allocate(4L * MAX_HYP_IDS * MAX_HYP_K, 8L)
        val hKinds: MemorySegment = arena.allocate(1L * MAX_HYP_IDS * MAX_HYP_K, 8L)
        val hCounts: MemorySegment = arena.allocate(4L * MAX_HYP_IDS, 8L)
    }

    val scratch: ThreadLocal<Scratch> = ThreadLocal.withInitial(::Scratch)
}

internal val TungstenNative.isPredictionAvailable: Boolean
    get() = TungstenPredictionNative.available

/**
 * Runs [jobs] in one native call (one world lock, one scene capture). Jobs are laid out contiguously in the output;
 * returns null on invalid arguments, a missing symbol, or more than [TungstenPredictionNative.MAX_JOBS] jobs /
 * [TungstenPredictionNative.MAX_STATES] states / [TungstenPredictionNative.MAX_INPUTS] inputs.
 */
@Suppress("ReturnCount")
internal fun TungstenNative.simulateBatch(
    ctx: Long,
    starts: List<PlayerPhysicsSnapshot>,
    jobs: List<BatchJobSpec>,
    inputs: List<NativeControlInput>,
): BatchResult? {
    val h = TungstenPredictionNative.batchHandle ?: return null
    if (ctx == 0L || starts.isEmpty() || jobs.isEmpty() || inputs.isEmpty()) return null
    val total = jobs.sumOf { it.ticks.coerceAtLeast(0) }
    if (jobs.size > TungstenPredictionNative.MAX_JOBS || starts.size > TungstenPredictionNative.MAX_JOBS ||
        inputs.size > TungstenPredictionNative.MAX_INPUTS || total > TungstenPredictionNative.MAX_STATES || total <= 0
    ) {
        return null
    }
    val s = TungstenPredictionNative.scratch.get()
    starts.forEachIndexed { i, st -> TungstenAbi.writeSimState(s.starts.asSlice(i * SIM_STATE_BYTES, SIM_STATE_BYTES), st) }
    inputs.forEachIndexed { i, u -> TungstenAbi.writeControl(s.inputs, i * CONTROL_INPUT_BYTES, u) }
    val offsets = IntArray(jobs.size)
    var cursor = 0
    jobs.forEachIndexed { i, j ->
        offsets[i] = cursor
        TungstenAbi.writeBatchJob(s.jobs, i * TungstenAbi.BATCH_JOB_BYTES, j.copy(outOffset = cursor))
        cursor += j.ticks.coerceAtLeast(0)
    }
    val n = h.invokeExact(
        MemorySegment.ofAddress(ctx), s.starts, starts.size, s.jobs, jobs.size, s.inputs, inputs.size, s.out, total,
    ) as Int
    if (n != total) return null
    // The ballistic step (model 2) never writes the eye height: such a job keeps its start's eye height.
    val heldEye = FloatArray(jobs.size) {
        if (jobs[it].model == BALLISTIC_MODEL) starts[jobs[it].startIndex].eyeHeight else Float.NaN
    }
    return readBatch(s.out, offsets, IntArray(jobs.size) { jobs[it].ticks }, total, heldEye)
}

private const val BALLISTIC_MODEL = 2

/** [heldEye] is NaN for jobs whose native eye height is valid, else the eye height every tick of that job has. */
private fun readBatch(
    out: MemorySegment, offsets: IntArray, ticks: IntArray, total: Int, heldEye: FloatArray,
): BatchResult {
    val px = FloatArray(total); val py = FloatArray(total); val pz = FloatArray(total)
    val vx = FloatArray(total); val vy = FloatArray(total); val vz = FloatArray(total)
    val fall = FloatArray(total); val eye = FloatArray(total)
    val flags = IntArray(total); val hazard = IntArray(total)
    for (i in 0 until total) {
        val b = i * TungstenNative.SIM_STATE_BYTES
        px[i] = out.get(ValueLayout.JAVA_FLOAT, b); py[i] = out.get(ValueLayout.JAVA_FLOAT, b + 4L)
        pz[i] = out.get(ValueLayout.JAVA_FLOAT, b + 8L); vx[i] = out.get(ValueLayout.JAVA_FLOAT, b + 12L)
        vy[i] = out.get(ValueLayout.JAVA_FLOAT, b + 16L); vz[i] = out.get(ValueLayout.JAVA_FLOAT, b + 20L)
        fall[i] = out.get(ValueLayout.JAVA_FLOAT, b + 32L); flags[i] = out.get(ValueLayout.JAVA_INT, b + 36L)
        hazard[i] = out.get(ValueLayout.JAVA_SHORT, b + 48L).toInt() and 0xFFFF
        eye[i] = out.get(ValueLayout.JAVA_FLOAT, b + 52L)
    }
    for (j in offsets.indices) if (!heldEye[j].isNaN()) eye.fill(heldEye[j], offsets[j], offsets[j] + ticks[j].coerceAtLeast(0))
    val last = offsets.indices.map { j ->
        val state = TungstenAbi.readPlayerState(out, (offsets[j] + ticks[j] - 1) * TungstenNative.SIM_STATE_BYTES)
        if (heldEye[j].isNaN()) state else state.copy(eyeHeight = heldEye[j])
    }
    return BatchResult(offsets, ticks, px, py, pz, vx, vy, vz, fall, eye, flags, hazard, last)
}

/** Weighted hypotheses for up to 32 tracked players; an id not in the scene yields an empty set. */
internal fun TungstenNative.queryHypotheses(ctx: Long, ids: IntArray, k: Int): Array<HypothesisSet>? {
    val h = TungstenPredictionNative.hypothesesHandle ?: return null
    if (ctx == 0L || ids.isEmpty() || ids.size > TungstenPredictionNative.MAX_HYP_IDS) return null
    val kk = k.coerceIn(1, TungstenPredictionNative.MAX_HYP_K)
    val s = TungstenPredictionNative.scratch.get()
    ids.forEachIndexed { i, id -> s.ids.set(ValueLayout.JAVA_INT, i * 4L, id) }
    val rc = h.invokeExact(
        MemorySegment.ofAddress(ctx), s.ids, ids.size, kk, s.hStarts, s.hControls, s.hWeights, s.hKinds, s.hCounts,
    ) as Int
    if (rc < 0) return null
    return Array(ids.size) { i ->
        val count = s.hCounts.get(ValueLayout.JAVA_INT, i * 4L).coerceIn(0, kk)
        val base = i * kk
        HypothesisSet(
            start = TungstenAbi.readPlayerState(s.hStarts, i * SIM_STATE_BYTES),
            controls = List(count) { c -> TungstenAbi.readControl(s.hControls, (base + c) * CONTROL_INPUT_BYTES) },
            weights = FloatArray(count) { c -> s.hWeights.get(ValueLayout.JAVA_FLOAT, (base + c) * 4L) },
            kinds = ByteArray(count) { c -> s.hKinds.get(ValueLayout.JAVA_BYTE, (base + c).toLong()) },
        )
    }
}

internal fun TungstenNative.worldVersion(ctx: Long): Long {
    val h = TungstenPredictionNative.worldVersionHandle ?: return 0L
    if (ctx == 0L) return 0L
    return h.invokeExact(MemorySegment.ofAddress(ctx)) as Long
}

@Suppress("LongParameterList")
internal fun TungstenNative.worldChangedSince(
    ctx: Long, version: Long, minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int,
): Boolean {
    val h = TungstenPredictionNative.worldChangedHandle ?: return true
    if (ctx == 0L) return true
    return (h.invokeExact(MemorySegment.ofAddress(ctx), version, minX, minY, minZ, maxX, maxY, maxZ) as Byte).toInt() != 0
}
