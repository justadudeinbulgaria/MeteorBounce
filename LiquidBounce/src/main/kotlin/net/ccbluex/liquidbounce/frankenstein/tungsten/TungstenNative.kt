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
import net.minecraft.core.BlockPos
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

enum class TungstenRolloutMode(val id: Int) {
    PLAYER(0),
    BOAT(1),
    ELYTRA(2),
}

enum class MacroGoalKind(val id: Int) {
    EXACT_BLOCK(0),
    NEAR_RADIUS(1),
    XZ_COLUMN(2),
    Y_LEVEL(3),
}

enum class MacroMoveType(val id: Int) {
    TRAVERSE(0),
    DIAGONAL(1),
    ASCEND(2),
    DESCEND_FALL(3),
    PARKOUR(4),
    PILLAR(5),
    DOWNWARD(6),
    SWIM_DIVE(7),
    SLIME_BOUNCE(8),
    BOAT_CORRIDOR(9),
    ;

    companion object {
        fun fromId(id: Int): MacroMoveType = entries.firstOrNull { it.id == id } ?: TRAVERSE
    }
}

sealed interface SimStatePayload

@Suppress("LongParameterList")
data class PlayerPhysicsSnapshot(
    val x: Float,
    val y: Float,
    val z: Float,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val vz: Float = 0f,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val fallDistance: Float = 0f,
    val onGround: Boolean = true,
    val sprinting: Boolean = false,
    val sneaking: Boolean = false,
    val touchingWater: Boolean = false,
    val submergedWater: Boolean = false,
    val swimming: Boolean = false,
    val horizCollision: Boolean = false,
    val pose: Int = 0,
    val jumpCooldown: Int = 0,
    val hurtTicks: Int = 0,
    val speedAmp: Int = -1,
    val jumpBoostAmp: Int = -1,
    val depthStrider: Int = 0,
    val hasLeatherBoots: Boolean = false,
    val vertCollision: Boolean = false,
    val clipLedged: Boolean = false,
    val hitLethalHazard: Boolean = false,
    val touchedLava: Boolean = false,
    val climbing: Boolean = false,
    val fallDamaged: Boolean = false,
    val slowFalling: Boolean = false,
    val gliding: Boolean = false,
    /** `-1` = no Levitation; `0` = Levitation I, `1` = II ... */
    val levitationAmp: Int = -1,
    /** Native output: this tick's hazard contacts (`HazardBit`). */
    val hazardBits: Int = 0,
    /** Native output: pose-aware eye height. */
    val eyeHeight: Float = 1.62f,
    /** Native output: solid support within 0.05 under the feet. */
    val supported: Boolean = false,
    /** Elytra rocket boost ticks remaining (carried through the glide branch). */
    val boostTicks: Int = 0,
    /** `-1` = no Slowness; `0` = Slowness I, `1` = II ... */
    val slownessAmp: Int = -1,
    /** Leggings Swift Sneak enchantment level (`0..3`). */
    val swiftSneak: Int = 0,
    /** True when the player has Dolphin's Grace active. */
    val dolphinsGrace: Boolean = false,
    /** True when actively using an item (0.2x movement input multiplier in vanilla). */
    val usingItem: Boolean = false,
    /** Carried swept-block stuck flags (`PEF_STUCK_WEB`, `PEF_STUCK_BERRY`, `PEF_STUCK_POWDER`). */
    val stuckFlags: Int = 0,
    /** Boots Soul Speed enchantment level (`0..3`). */
    val soulSpeed: Int = 0,
) : SimStatePayload

@Suppress("LongParameterList")
data class BoatPhysicsSnapshot(
    val x: Float,
    val y: Float,
    val z: Float,
    val vx: Float,
    val vy: Float,
    val vz: Float,
    val yaw: Float,
    val deltaRot: Float,
    val surface: Int,
    /** `0=AUTO, 1=IN_WATER, 2=UNDER_WATER, 3=UNDER_FLOWING_WATER, 4=ON_LAND, 5=IN_AIR`. */
    val boatStatus: Int = 0,
    val oldBoatStatus: Int = 0,
) : SimStatePayload

data class ElytraPhysicsSnapshot(
    val x: Float,
    val y: Float,
    val z: Float,
    val vx: Float,
    val vy: Float,
    val vz: Float,
    val yaw: Float,
    val pitch: Float,
    val boostTicks: Int = 0,
    val rocketsUsed: Int = 0,
) : SimStatePayload

data class MacroPlanRequest(
    val startX: Int,
    val startY: Int,
    val startZ: Int,
    val goalType: MacroGoalKind,
    val goalX: Int,
    val goalY: Int,
    val goalZ: Int,
    val radius: Int = 0,
    val startFeetY: Double = startY.toDouble(),
    val primaryTimeoutMs: Float = 120f,
    val failureTimeoutMs: Float = 200f,
    val maxFallNoWater: Int = 3,
    val worldBorderMinX: Int = -30_000_000,
    val worldBorderMaxX: Int = 30_000_000,
    val worldBorderMinZ: Int = -30_000_000,
    val worldBorderMaxZ: Int = 30_000_000,
    val maxNodeExpansions: Int = 65_536,
    val allowBreak: Boolean = true,
    val allowPlace: Boolean = true,
    val allowParkour: Boolean = true,
    val allowSprint: Boolean = true,
    val hasThrowaway: Boolean = true,
    val hasWaterBucket: Boolean = false,
    val hasBoat: Boolean = false,
    val canSwimLava: Boolean = false,
    /** Hotbar throwaway blocks; the native search never plans more placements along one branch */
    val throwawayCount: Int = Int.MAX_VALUE,
)

data class PlannedMacroWaypoint(
    val x: Int,
    val y: Int,
    val z: Int,
    val moveKind: MacroMoveType,
    val needsPhysics: Boolean,
    val toBreak: List<BlockPos>,
    val placePos: BlockPos?,
    val cumulativeTicks: Float,
)

data class MacroPlanData(
    val waypoints: List<PlannedMacroWaypoint>,
    val nodesExpanded: Int,
    val elapsedMs: Float,
    val totalTicks: Float,
    val reachedGoal: Boolean,
    val isPartial: Boolean,
)

data class MppiRolloutConfig(
    val mode: TungstenRolloutMode = TungstenRolloutMode.PLAYER,
    val numSamples: Int = 512,
    val horizonTicks: Int = 20,
    val lambda: Float = 6.0f,
    val yawNoiseDeg: Float = 12.0f,
    val pitchNoiseDeg: Float = 5.0f,
    val gcdStepDeg: Float = 0.15f,
    val minSafeY: Float = -64.0f,
    val allowGpu: Boolean = true,
    val lockYaw: Boolean = false,
    val allowJump: Boolean = true,
    val allowSprint: Boolean = true,
)

data class NativeControlInput(
    val forward: Int,
    val strafe: Int,
    val jump: Boolean,
    val sneak: Boolean,
    val sprint: Boolean,
    val paddleLeft: Boolean,
    val paddleRight: Boolean,
    val boost: Boolean,
    val yawDelta: Float,
    val pitchDelta: Float,
    /** SafeWalk ledge clamping without the sneak pose / 0.3x slowdown (`CI_FORCE_SAFE_WALK`) */
    val forceSafeWalk: Boolean = false,
    /** Sneak without ledge clamping, e.g. ModuleSneak (`CI_IGNORE_LEDGE_CLIP`) */
    val ignoreLedgeClip: Boolean = false,
)

/** One wall-clipped projectile pre-simulated natively (`tungsten_query_projectiles`). */
data class NativeProjectileSummary(
    val entityId: Int,
    val ownerId: Int,
    val kind: Int,
    val stopTick: Int,
    val radius: Float,
    val initialSpeed: Float,
    /** `(ticks + 1) * 3` floats: x, y, z for tick 0 .. ticks */
    val pathXYZ: FloatArray,
) {
    val ticks: Int get() = pathXYZ.size / 3 - 1

    fun x(tick: Int): Float = pathXYZ[tick.coerceIn(0, ticks) * 3]
    fun y(tick: Int): Float = pathXYZ[tick.coerceIn(0, ticks) * 3 + 1]
    fun z(tick: Int): Float = pathXYZ[tick.coerceIn(0, ticks) * 3 + 2]

    override fun equals(other: Any?): Boolean = this === other ||
        other is NativeProjectileSummary && entityId == other.entityId && stopTick == other.stopTick &&
        pathXYZ.contentEquals(other.pathXYZ)

    override fun hashCode(): Int = 31 * entityId + pathXYZ.contentHashCode()
}

/** Best dodge from `tungsten_plan_evasion`; [threatened] = false means the current input is already safe. */
data class NativeDodgeDecision(
    val threatened: Boolean,
    val evaded: Boolean,
    val forward: Int,
    val strafe: Int,
    val jump: Boolean,
    val sprint: Boolean,
    val useYawOverride: Boolean,
    val targetYaw: Float,
    val needTimer: Boolean,
    val hitTickWithoutDodge: Int,
    val minClearance: Float,
    val terminalX: Float,
    val terminalY: Float,
    val terminalZ: Float,
)

data class MppiDecision(
    val action: NativeControlInput,
    val minCost: Float,
    val meanCost: Float,
    val predictedDriftCm: Float,
    val exportedFanCount: Int,
    val exportedHorizon: Int,
    val allUnsafe: Boolean,
    val usedBestFallback: Boolean,
    val usedMetal: Boolean,
    val fanVerticesXYZCost: FloatArray,
)

data class NativeComputeTelemetry(
    val totalSimTicks: Long = 0L,
    val metalSimTicks: Long = 0L,
    val simdSimTicks: Long = 0L,
    val metalDispatches: Long = 0L,
    val simdDispatches: Long = 0L,
    val lastDispatchMicros: Int = 0,
    val activeSlabs: Int = 0,
    val metalAvailable: Boolean = false,
)

/**
 * Safe FFM downcall bridge to Unified Tungsten C++20 SIMD + Metal 4 engine (`NativeTungstenBridge.hpp`).
 * Uses standard non-critical `Linker.downcallHandle` (never pinning JVM GC during A* or MPPI batches).
 */
@Suppress("MagicNumber", "TooManyFunctions", "CognitiveComplexMethod", "LongMethod")
object TungstenNative {

    const val VOXEL_PROPS_BYTES = 64L
    const val SIM_STATE_BYTES = 64L
    private const val MACRO_SUMMARY_BYTES = 20L
    private const val MACRO_WAYPOINT_BYTES = 68L
    private const val MPPI_CFG_BYTES = 36L
    private const val MPPI_OUT_BYTES = 36L
    private const val TELEMETRY_BYTES = 56L
    private const val MAX_WAYPOINTS = 1024
    private const val MAX_FAN_FLOATS = 32 * 64 * 4
    const val CONTROL_INPUT_BYTES = 12L
    const val MAX_FORWARD_SIM_TICKS = 1200
    const val PROJECTILE_SUMMARY_BYTES = 32L
    const val DODGE_RESULT_BYTES = 32L
    const val MAX_QUERY_PROJECTILES = 64
    const val MAX_PROJECTILE_PATH_TICKS = 80


    /** Guaranteed `false`: planner/rollout FFM calls never pass `Linker.Option.critical(true)` */
    const val usesCriticalHeapPinning: Boolean = false

    private val createCtxHandle: MethodHandle? = bind(
        "tungsten_create_context",
        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
    )
    private val destroyCtxHandle: MethodHandle? = bind(
        "tungsten_destroy_context",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )
    private val setArchetypesHandle: MethodHandle? = bind(
        "tungsten_set_archetypes",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
    )
    private val putSectionHandle: MethodHandle? = bind(
        "tungsten_put_section",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
        ),
    )
    private val setBlockHandle: MethodHandle? = bind(
        "tungsten_set_block",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_SHORT,
        ),
    )
    private val unloadChunkHandle: MethodHandle? = bind(
        "tungsten_unload_chunk",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
    )
    private val updateDangerHandle: MethodHandle? = bind(
        "tungsten_update_danger",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
    )
    private val refusePlaceHandle: MethodHandle? = bind(
        "tungsten_refuse_place",
        FunctionDescriptor.ofVoid(
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_LONG,
        ),
    )
    private val planMacroHandle: MethodHandle? = bind(
        "tungsten_plan_macro",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
        ),
    )
    private val stepMppiHandle: MethodHandle? = bind(
        "tungsten_step_mppi",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
        ),
    )
    private val resetMppiHandle: MethodHandle? = bind(
        "tungsten_reset_mppi",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )
    private val warmstartTrajectoryHandle: MethodHandle? = bind(
        "tungsten_warmstart_trajectory",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.JAVA_BYTE,
        ),
    )
    private val getTelemetryHandle: MethodHandle? = bind(
        "tungsten_get_telemetry",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
    private val updateSceneHandle: MethodHandle? = bind(
        "tungsten_update_scene",
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
    )
    private val simulatePlayerTicksHandle: MethodHandle? = bind(
        "tungsten_simulate_player_ticks",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_BYTE,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
        ),
    )
    private val queryProjectilesHandle: MethodHandle? = bind(
        "tungsten_query_projectiles",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
        ),
    )
    private val planEvasionHandle: MethodHandle? = bind(
        "tungsten_plan_evasion",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_BYTE,
            ValueLayout.JAVA_BYTE,
            ValueLayout.JAVA_BYTE,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.ADDRESS,
        ),
    )

    val isAvailable: Boolean = createCtxHandle != null &&
        destroyCtxHandle != null &&
        setArchetypesHandle != null &&
        putSectionHandle != null &&
        setBlockHandle != null &&
        planMacroHandle != null &&
        stepMppiHandle != null &&
        getTelemetryHandle != null

    /** WorldScene + forward-tick ABI present (older native builds lack it; callers fall back to the JVM). */
    val isSceneAvailable: Boolean = isAvailable &&
        updateSceneHandle != null &&
        simulatePlayerTicksHandle != null &&
        queryProjectilesHandle != null &&
        planEvasionHandle != null

    private class Scratch {
        val arena: Arena = Arena.ofAuto()
        val sectionBuf: MemorySegment = arena.allocate(4096L * 2L, 16L)
        val macroReqBuf: MemorySegment = arena.allocate(TungstenAbi.MACRO_REQ_BYTES, 8L)
        val macroSumBuf: MemorySegment = arena.allocate(MACRO_SUMMARY_BYTES, 8L)
        val macroWpBuf: MemorySegment = arena.allocate(MACRO_WAYPOINT_BYTES * MAX_WAYPOINTS, 8L)
        val stateBuf: MemorySegment = arena.allocate(SIM_STATE_BYTES, 64L)
        val corridorBuf: MemorySegment = arena.allocate(64L * 3L * 4L, 16L)
        val mppiCfgBuf: MemorySegment = arena.allocate(MPPI_CFG_BYTES, 8L)
        val mppiOutBuf: MemorySegment = arena.allocate(MPPI_OUT_BYTES, 8L)
        val fanBuf: MemorySegment = arena.allocate(MAX_FAN_FLOATS * 4L, 16L)
        val telemetryBuf: MemorySegment = arena.allocate(TELEMETRY_BYTES, 8L)
        val simStartBuf: MemorySegment = arena.allocate(SIM_STATE_BYTES, 64L)
        val simInputsBuf: MemorySegment = arena.allocate(CONTROL_INPUT_BYTES * MAX_FORWARD_SIM_TICKS, 8L)
        val simOutBuf: MemorySegment = arena.allocate(SIM_STATE_BYTES * MAX_FORWARD_SIM_TICKS, 64L)
        val projSummaryBuf: MemorySegment = arena.allocate(PROJECTILE_SUMMARY_BYTES * MAX_QUERY_PROJECTILES, 8L)
        val projPathBuf: MemorySegment = arena.allocate(
            MAX_QUERY_PROJECTILES.toLong() * (MAX_PROJECTILE_PATH_TICKS + 1) * 3L * 4L,
            16L,
        )
        val dodgeBuf: MemorySegment = arena.allocate(DODGE_RESULT_BYTES, 8L)
        val controlBuf: MemorySegment = arena.allocate(CONTROL_INPUT_BYTES, 8L)
    }

    private val threadScratch = ThreadLocal.withInitial(::Scratch)

    private fun bind(symbol: String, descriptor: FunctionDescriptor): MethodHandle? = runCatching {
        if (!NativeLibraryLoader.isLoaded) return null
        val address = NativeLibraryLoader.findSymbol(symbol) ?: return null
        Linker.nativeLinker().downcallHandle(address, descriptor)
    }.onFailure {
        logger.warn("[Tungsten] Native symbol {} unavailable: {}", symbol, it.message)
    }.getOrNull()

    fun createContext(minY: Int, height: Int): Long {
        val h = createCtxHandle ?: return 0L
        val seg = h.invokeExact(minY, height) as MemorySegment
        return seg.address()
    }

    fun destroyContext(ctx: Long) {
        if (ctx == 0L) return
        destroyCtxHandle?.invokeExact(MemorySegment.ofAddress(ctx))
    }

    fun setArchetypes(ctx: Long, tableSegment: MemorySegment, count: Int) {
        if (ctx == 0L || count <= 0) return
        setArchetypesHandle?.invokeExact(MemorySegment.ofAddress(ctx), tableSegment, count)
    }

    fun putSection(ctx: Long, cx: Int, cz: Int, secIdx: Int, ids4096: ShortArray) {
        val h = putSectionHandle ?: return
        if (ctx == 0L || ids4096.size < 4096) return
        val scratch = threadScratch.get()
        MemorySegment.copy(ids4096, 0, scratch.sectionBuf, ValueLayout.JAVA_SHORT, 0L, 4096)
        h.invokeExact(MemorySegment.ofAddress(ctx), cx, cz, secIdx, scratch.sectionBuf)
    }

    fun setBlock(ctx: Long, x: Int, y: Int, z: Int, archetypeId: Int) {
        val h = setBlockHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx), x, y, z, archetypeId.toShort())
    }

    fun unloadChunk(ctx: Long, cx: Int, cz: Int) {
        val h = unloadChunkHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx), cx, cz)
    }

    fun updateDanger(ctx: Long, dangerBlob: MemorySegment, byteLen: Int) {
        val h = updateDangerHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx), dangerBlob, byteLen)
    }

    fun refusePlace(ctx: Long, x: Int, y: Int, z: Int, durationMs: Long = 60_000L) {
        val h = refusePlaceHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx), x, y, z, durationMs)
    }

    fun resetMppi(ctx: Long) {
        val h = resetMppiHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx))
    }

    @Suppress("LongParameterList")
    fun warmstartTrajectory(
        ctx: Long,
        state: PlayerPhysicsSnapshot,
        guide: List<PlannedMacroWaypoint>,
        goalX: Float,
        goalY: Float,
        goalZ: Float,
        budgetMs: Float = 16.0f,
        allowGpu: Boolean = true,
    ): Int {
        val h = warmstartTrajectoryHandle ?: return 0
        if (ctx == 0L) return 0
        val s = threadScratch.get()
        TungstenAbi.writeSimState(s.stateBuf, state)
        val count = minOf(guide.size, MAX_WAYPOINTS)
        if (count > 0) {
            writeMacroWaypoints(s.macroWpBuf, guide, count)
        }
        return h.invokeExact(
            MemorySegment.ofAddress(ctx),
            s.stateBuf,
            if (count > 0) s.macroWpBuf else MemorySegment.NULL,
            count,
            goalX,
            goalY,
            goalZ,
            budgetMs,
            (if (allowGpu) 1 else 0).toByte(),
        ) as Int
    }

    private fun writeMacroWaypoints(buf: MemorySegment, guide: List<PlannedMacroWaypoint>, count: Int) {
        buf.asSlice(0L, count * MACRO_WAYPOINT_BYTES).fill(0)
        for (i in 0 until count) {
            val wp = guide[i]
            val base = i * MACRO_WAYPOINT_BYTES
            buf.set(ValueLayout.JAVA_INT, base, wp.x)
            buf.set(ValueLayout.JAVA_INT, base + 4L, wp.y)
            buf.set(ValueLayout.JAVA_INT, base + 8L, wp.z)
            buf.set(ValueLayout.JAVA_BYTE, base + 12L, wp.moveKind.id.toByte())
            buf.set(ValueLayout.JAVA_BYTE, base + 13L, if (wp.needsPhysics) 1 else 0)
            val bCnt = minOf(wp.toBreak.size, 3)
            buf.set(ValueLayout.JAVA_BYTE, base + 14L, bCnt.toByte())
            buf.set(ValueLayout.JAVA_BYTE, base + 15L, if (wp.placePos != null) 1 else 0)
            for (b in 0 until bCnt) {
                val bp = wp.toBreak[b]
                val bOff = base + 16L + b * 12L
                buf.set(ValueLayout.JAVA_INT, bOff, bp.x)
                buf.set(ValueLayout.JAVA_INT, bOff + 4L, bp.y)
                buf.set(ValueLayout.JAVA_INT, bOff + 8L, bp.z)
            }
            wp.placePos?.let { pp ->
                buf.set(ValueLayout.JAVA_INT, base + 52L, pp.x)
                buf.set(ValueLayout.JAVA_INT, base + 56L, pp.y)
                buf.set(ValueLayout.JAVA_INT, base + 60L, pp.z)
            }
            buf.set(ValueLayout.JAVA_FLOAT, base + 64L, wp.cumulativeTicks)
        }
    }

    fun planMacro(ctx: Long, request: MacroPlanRequest): MacroPlanData? {
        val h = planMacroHandle ?: return null
        if (ctx == 0L) return null
        val s = threadScratch.get()
        val req = s.macroReqBuf
        TungstenAbi.writeMacroRequest(req, request)

        s.macroSumBuf.fill(0)
        val count = h.invokeExact(
            MemorySegment.ofAddress(ctx),
            req,
            s.macroWpBuf,
            MAX_WAYPOINTS,
            s.macroSumBuf,
        ) as Int
        if (count < 0) return null

        val waypoints = ArrayList<PlannedMacroWaypoint>(count)
        for (i in 0 until count) {
            val base = i * MACRO_WAYPOINT_BYTES
            val x = s.macroWpBuf.get(ValueLayout.JAVA_INT, base)
            val y = s.macroWpBuf.get(ValueLayout.JAVA_INT, base + 4L)
            val z = s.macroWpBuf.get(ValueLayout.JAVA_INT, base + 8L)
            val kind = MacroMoveType.fromId(s.macroWpBuf.get(ValueLayout.JAVA_BYTE, base + 12L).toInt() and 0xFF)
            val needsPhys = s.macroWpBuf.get(ValueLayout.JAVA_BYTE, base + 13L).toInt() != 0
            val breakCnt = (s.macroWpBuf.get(ValueLayout.JAVA_BYTE, base + 14L).toInt() and 0xFF).coerceAtMost(3)
            val placeCnt = (s.macroWpBuf.get(ValueLayout.JAVA_BYTE, base + 15L).toInt() and 0xFF).coerceAtMost(1)

            val breaks = if (breakCnt > 0) {
                List(breakCnt) { b ->
                    val bOff = base + 16L + b * 12L
                    BlockPos(
                        s.macroWpBuf.get(ValueLayout.JAVA_INT, bOff),
                        s.macroWpBuf.get(ValueLayout.JAVA_INT, bOff + 4L),
                        s.macroWpBuf.get(ValueLayout.JAVA_INT, bOff + 8L),
                    )
                }
            } else {
                emptyList()
            }
            val place = if (placeCnt > 0) {
                BlockPos(
                    s.macroWpBuf.get(ValueLayout.JAVA_INT, base + 52L),
                    s.macroWpBuf.get(ValueLayout.JAVA_INT, base + 56L),
                    s.macroWpBuf.get(ValueLayout.JAVA_INT, base + 60L),
                )
            } else {
                null
            }
            val cumTicks = s.macroWpBuf.get(ValueLayout.JAVA_FLOAT, base + 64L)
            waypoints.add(PlannedMacroWaypoint(x, y, z, kind, needsPhys, breaks, place, cumTicks))
        }

        return MacroPlanData(
            waypoints = waypoints,
            nodesExpanded = s.macroSumBuf.get(ValueLayout.JAVA_INT, 4L),
            elapsedMs = s.macroSumBuf.get(ValueLayout.JAVA_FLOAT, 8L),
            totalTicks = s.macroSumBuf.get(ValueLayout.JAVA_FLOAT, 12L),
            reachedGoal = s.macroSumBuf.get(ValueLayout.JAVA_BYTE, 16L).toInt() != 0,
            isPartial = s.macroSumBuf.get(ValueLayout.JAVA_BYTE, 17L).toInt() != 0,
        )
    }

    fun stepMppi(
        ctx: Long,
        state: SimStatePayload,
        corridorXYZ: FloatArray,
        config: MppiRolloutConfig,
        exportFan: Boolean = false,
    ): MppiDecision? {
        val h = stepMppiHandle ?: return null
        if (ctx == 0L) return null
        val s = threadScratch.get()
        TungstenAbi.writeSimState(s.stateBuf, state)

        val refPoints = (corridorXYZ.size / 3).coerceIn(0, 64)
        if (refPoints > 0) {
            MemorySegment.copy(corridorXYZ, 0, s.corridorBuf, ValueLayout.JAVA_FLOAT, 0L, refPoints * 3)
        }

        val cfg = s.mppiCfgBuf
        cfg.fill(0)
        cfg.set(ValueLayout.JAVA_BYTE, 0L, config.mode.id.toByte())
        cfg.set(ValueLayout.JAVA_INT, 4L, config.numSamples.coerceIn(16, 8192))
        cfg.set(ValueLayout.JAVA_INT, 8L, config.horizonTicks.coerceIn(4, 64))
        cfg.set(ValueLayout.JAVA_FLOAT, 12L, config.lambda)
        cfg.set(ValueLayout.JAVA_FLOAT, 16L, config.yawNoiseDeg)
        cfg.set(ValueLayout.JAVA_FLOAT, 20L, config.pitchNoiseDeg)
        cfg.set(ValueLayout.JAVA_FLOAT, 24L, config.gcdStepDeg)
        cfg.set(ValueLayout.JAVA_FLOAT, 28L, config.minSafeY)
        cfg.set(ValueLayout.JAVA_BYTE, 32L, if (config.allowGpu) 1 else 0)
        cfg.set(ValueLayout.JAVA_BYTE, 33L, if (config.lockYaw) 1 else 0)
        cfg.set(ValueLayout.JAVA_BYTE, 34L, if (config.allowJump) 1 else 0)
        cfg.set(ValueLayout.JAVA_BYTE, 35L, if (config.allowSprint) 1 else 0)

        s.mppiOutBuf.fill(0)
        val fanSeg = if (exportFan) s.fanBuf else MemorySegment.NULL
        val rc = h.invokeExact(
            MemorySegment.ofAddress(ctx),
            s.stateBuf,
            if (refPoints > 0) s.corridorBuf else MemorySegment.NULL,
            refPoints,
            cfg,
            s.mppiOutBuf,
            fanSeg,
        ) as Int
        if (rc != 0) return null

        val out = s.mppiOutBuf
        val fwd = out.get(ValueLayout.JAVA_BYTE, 0L).toInt()
        val str = out.get(ValueLayout.JAVA_BYTE, 1L).toInt()
        val flags = out.get(ValueLayout.JAVA_BYTE, 2L).toInt() and 0xFF
        val yawDelta = out.get(ValueLayout.JAVA_FLOAT, 4L)
        val pitchDelta = out.get(ValueLayout.JAVA_FLOAT, 8L)

        val fanCnt = out.get(ValueLayout.JAVA_INT, 24L).coerceIn(0, 32)
        val fanHor = out.get(ValueLayout.JAVA_INT, 28L).coerceIn(0, 64)
        val fanFloats = if (exportFan && fanCnt > 0 && fanHor > 0) {
            val len = fanCnt * fanHor * 4
            FloatArray(len).also { dst ->
                MemorySegment.copy(s.fanBuf, ValueLayout.JAVA_FLOAT, 0L, dst, 0, len)
            }
        } else {
            FloatArray(0)
        }

        return MppiDecision(
            action = NativeControlInput(
                forward = fwd,
                strafe = str,
                jump = (flags and 0x01) != 0,
                sneak = (flags and 0x02) != 0,
                sprint = (flags and 0x04) != 0,
                paddleLeft = (flags and 0x08) != 0,
                paddleRight = (flags and 0x10) != 0,
                boost = (flags and 0x20) != 0,
                yawDelta = yawDelta,
                pitchDelta = pitchDelta,
            ),
            minCost = out.get(ValueLayout.JAVA_FLOAT, 12L),
            meanCost = out.get(ValueLayout.JAVA_FLOAT, 16L),
            predictedDriftCm = out.get(ValueLayout.JAVA_FLOAT, 20L),
            exportedFanCount = fanCnt,
            exportedHorizon = fanHor,
            allUnsafe = out.get(ValueLayout.JAVA_BYTE, 32L).toInt() != 0,
            usedBestFallback = out.get(ValueLayout.JAVA_BYTE, 33L).toInt() != 0,
            usedMetal = out.get(ValueLayout.JAVA_BYTE, 34L).toInt() != 0,
            fanVerticesXYZCost = fanFloats,
        )
    }

    fun telemetry(ctx: Long): NativeComputeTelemetry {
        val h = getTelemetryHandle ?: return NativeComputeTelemetry()
        if (ctx == 0L) return NativeComputeTelemetry()
        val buf = threadScratch.get().telemetryBuf
        buf.fill(0)
        h.invokeExact(MemorySegment.ofAddress(ctx), buf)
        return NativeComputeTelemetry(
            totalSimTicks = buf.get(ValueLayout.JAVA_LONG, 0L),
            metalSimTicks = buf.get(ValueLayout.JAVA_LONG, 8L),
            simdSimTicks = buf.get(ValueLayout.JAVA_LONG, 16L),
            metalDispatches = buf.get(ValueLayout.JAVA_LONG, 24L),
            simdDispatches = buf.get(ValueLayout.JAVA_LONG, 32L),
            lastDispatchMicros = buf.get(ValueLayout.JAVA_INT, 40L),
            activeSlabs = buf.get(ValueLayout.JAVA_INT, 44L),
            metalAvailable = buf.get(ValueLayout.JAVA_BYTE, 48L).toInt() != 0,
        )
    }

    /** Replaces the native dynamic WorldScene; see [WorldScenePacker] for the blob layout. */
    fun updateScene(ctx: Long, blob: MemorySegment, byteLen: Int) {
        val h = updateSceneHandle ?: return
        if (ctx == 0L) return
        h.invokeExact(MemorySegment.ofAddress(ctx), blob, byteLen)
    }

    /**
     * Steps one player [tickCount] ticks (clamped to 1..[MAX_FORWARD_SIM_TICKS]) through the mirrored
     * world and scene. With [constantInput] the first input is held; otherwise [inputs] supplies one per tick
     * (the last one repeats if the list is short). Returns an empty list when the native ABI is unavailable.
     */
    @Suppress("LongParameterList")
    fun simulatePlayerTicks(
        ctx: Long,
        initial: PlayerPhysicsSnapshot,
        inputs: List<NativeControlInput>,
        tickCount: Int,
        constantInput: Boolean = true,
        ignoreEntityId: Int = 0,
    ): List<PlayerPhysicsSnapshot> {
        val h = simulatePlayerTicksHandle ?: return emptyList()
        if (ctx == 0L || inputs.isEmpty() || tickCount <= 0) return emptyList()
        val ticks = tickCount.coerceAtMost(MAX_FORWARD_SIM_TICKS)
        val s = threadScratch.get()
        TungstenAbi.writeSimState(s.simStartBuf, initial)
        val inputCount = if (constantInput) 1 else ticks
        for (i in 0 until inputCount) {
            TungstenAbi.writeControl(s.simInputsBuf, i * CONTROL_INPUT_BYTES, inputs[i.coerceAtMost(inputs.lastIndex)])
        }
        val n = h.invokeExact(
            MemorySegment.ofAddress(ctx),
            s.simStartBuf,
            s.simInputsBuf,
            ticks,
            (if (constantInput) 1 else 0).toByte(),
            ignoreEntityId,
            s.simOutBuf,
        ) as Int
        if (n <= 0) return emptyList()
        return List(n) { i -> TungstenAbi.readPlayerState(s.simOutBuf, i * SIM_STATE_BYTES) }
    }

    /** Wall-clipped projectile paths from the last [updateScene], each with `maxTicksPerProj + 1` points. */
    fun queryProjectiles(
        ctx: Long,
        maxProjectiles: Int = 32,
        maxTicksPerProj: Int = MAX_PROJECTILE_PATH_TICKS,
    ): List<NativeProjectileSummary> {
        val h = queryProjectilesHandle ?: return emptyList()
        if (ctx == 0L) return emptyList()
        val maxP = maxProjectiles.coerceIn(1, MAX_QUERY_PROJECTILES)
        val ticks = maxTicksPerProj.coerceIn(0, MAX_PROJECTILE_PATH_TICKS)
        val s = threadScratch.get()
        val n = h.invokeExact(
            MemorySegment.ofAddress(ctx),
            s.projSummaryBuf,
            s.projPathBuf,
            maxP,
            ticks,
        ) as Int
        if (n <= 0) return emptyList()
        val floatsPer = (ticks + 1) * 3
        return List(n) { i ->
            val base = i * PROJECTILE_SUMMARY_BYTES
            val path = FloatArray(floatsPer)
            MemorySegment.copy(s.projPathBuf, ValueLayout.JAVA_FLOAT, i.toLong() * floatsPer * 4L, path, 0, floatsPer)
            NativeProjectileSummary(
                entityId = s.projSummaryBuf.get(ValueLayout.JAVA_INT, base),
                ownerId = s.projSummaryBuf.get(ValueLayout.JAVA_INT, base + 4L),
                kind = s.projSummaryBuf.get(ValueLayout.JAVA_INT, base + 8L),
                stopTick = s.projSummaryBuf.get(ValueLayout.JAVA_INT, base + 12L),
                radius = s.projSummaryBuf.get(ValueLayout.JAVA_FLOAT, base + 16L),
                initialSpeed = s.projSummaryBuf.get(ValueLayout.JAVA_FLOAT, base + 20L),
                pathXYZ = path,
            )
        }
    }

    /** Searches WASD / sprint / jump (and yaw when allowed) for a projectile dodge; null when unavailable. */
    @Suppress("LongParameterList")
    fun planEvasion(
        ctx: Long,
        startState: PlayerPhysicsSnapshot,
        currentInput: NativeControlInput,
        allowRotations: Boolean,
        allowJump: Boolean,
        allowSprint: Boolean,
        safeMargin: Float,
    ): NativeDodgeDecision? {
        val h = planEvasionHandle ?: return null
        if (ctx == 0L) return null
        val s = threadScratch.get()
        TungstenAbi.writeSimState(s.simStartBuf, startState)
        TungstenAbi.writeControl(s.controlBuf, 0L, currentInput)
        s.dodgeBuf.fill(0)
        val rc = h.invokeExact(
            MemorySegment.ofAddress(ctx),
            s.simStartBuf,
            s.controlBuf,
            (if (allowRotations) 1 else 0).toByte(),
            (if (allowJump) 1 else 0).toByte(),
            (if (allowSprint) 1 else 0).toByte(),
            safeMargin,
            s.dodgeBuf,
        ) as Int
        if (rc < 0) return null
        val d = s.dodgeBuf
        return NativeDodgeDecision(
            threatened = d.get(ValueLayout.JAVA_BYTE, 6L).toInt() != 0,
            evaded = d.get(ValueLayout.JAVA_BYTE, 7L).toInt() != 0,
            forward = d.get(ValueLayout.JAVA_BYTE, 0L).toInt(),
            strafe = d.get(ValueLayout.JAVA_BYTE, 1L).toInt(),
            jump = d.get(ValueLayout.JAVA_BYTE, 2L).toInt() != 0,
            sprint = d.get(ValueLayout.JAVA_BYTE, 3L).toInt() != 0,
            useYawOverride = d.get(ValueLayout.JAVA_BYTE, 4L).toInt() != 0,
            needTimer = d.get(ValueLayout.JAVA_BYTE, 5L).toInt() != 0,
            targetYaw = d.get(ValueLayout.JAVA_FLOAT, 8L),
            hitTickWithoutDodge = d.get(ValueLayout.JAVA_INT, 12L),
            minClearance = d.get(ValueLayout.JAVA_FLOAT, 16L),
            terminalX = d.get(ValueLayout.JAVA_FLOAT, 20L),
            terminalY = d.get(ValueLayout.JAVA_FLOAT, 24L),
            terminalZ = d.get(ValueLayout.JAVA_FLOAT, 28L),
        )
    }
}
