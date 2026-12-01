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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.BallisticAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchJobSpec
import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchResult
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.SimOverridesAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.VoxelFlags
import net.ccbluex.liquidbounce.frankenstein.tungsten.isPredictionAvailable
import net.ccbluex.liquidbounce.frankenstein.tungsten.simulateBatch
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

/** Fakes and a native stone-floor context shared by the prediction service tests. */
internal val neutral = NativeControlInput(0, 0, false, false, false, false, false, false, 0f, 0f)
internal val sprint = neutral.copy(forward = 1, sprint = true)
internal val back = neutral.copy(forward = -1)
internal val sprintJump = sprint.copy(jump = true)

internal val groundState = PlayerPhysicsSnapshot(
    x = 0.5f, y = 64f, z = 0.5f, vy = -0.0784f, yaw = -90f, onGround = true,
)

internal class FakeJvm : JvmPrediction {
    var localCalls = 0
    var entityCalls = 0
    /** Runs inside every JVM call (tests advance a fake clock here). */
    var onCall: () -> Unit = {}

    private fun stub(ticks: Int, reason: String): Trajectory {
        val n = ticks + 1
        return Trajectory.of(
            TrajectorySource.JVM, 1.0, 2.0, 3.0,
            FloatArray(n) { 1f }, FloatArray(n) { 2f }, FloatArray(n) { 3f },
            fallbackReason = reason,
        )
    }

    override fun local(input: LocalInput, plan: ControlPlan, ticks: Int, reason: String): Trajectory {
        localCalls++
        onCall()
        return stub(ticks, reason)
    }

    override fun entity(observation: EntityObservation, model: EntityModel, ticks: Int, reason: String): Trajectory {
        entityCalls++
        onCall()
        return stub(ticks, reason)
    }
}

internal class FakeWorld(private val ctx: Long) : PredictionWorld {
    var gameThread = true
    /** When set, only this thread is the game thread (concurrency tests); otherwise [gameThread] decides. */
    @Volatile var gameThreadOwner: Thread? = null
    var mirrored = true
    var localState: PlayerPhysicsSnapshot? = groundState
    var control = sprint
    var blocker: String? = null
    var provided = ProviderOverrides(SimOverrides.NONE, emptySet())
    var surface = LandingSurface.SOLID
    val entities = HashMap<Int, EntityObservation>()
    val excusedSeen = ArrayList<Set<String>>()

    /** The client's level, entities and player are game-thread only: reading them elsewhere is a bug. */
    private fun <T> gameOnly(what: String, read: () -> T): T {
        check(isGameThread()) { "$what read off the game thread" }
        return read()
    }

    override fun ctx() = ctx
    override fun isGameThread() = gameThreadOwner?.let { Thread.currentThread() === it } ?: gameThread
    override fun isMirrored(x: Double, z: Double) = mirrored
    override fun localStart() = gameOnly("localStart") {
        localState?.let { StartState(it, it.x.toDouble(), it.y.toDouble(), it.z.toDouble(), LOCAL_ID) }
    }
    var inputOf: ((PredictionPhase) -> LocalInput)? = null
    override fun localInput(phase: PredictionPhase) = gameOnly("localInput") {
        inputOf?.invoke(phase) ?: LocalInput(control, localState?.yaw ?: 0f, phase)
    }
    override fun localNativeBlocker(excused: Set<String>): String? = gameOnly("localNativeBlocker") {
        excusedSeen += excused
        blocker
    }
    override fun localOverrides() = gameOnly("localOverrides") { provided }
    override fun entity(id: Int) = gameOnly("entity") { entities[id] }
    override fun landingSurface(x: Double, y: Double, z: Double) = gameOnly("landingSurface") { surface }
    override fun livePosition(subject: Subject): Vec3? = gameOnly("livePosition") {
        when (subject) {
            Subject.Local -> localState?.let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
            is Subject.Entity -> entities[subject.id]?.start?.let { Vec3(it.x, it.y, it.z) }
        }
    }
    override fun minY() = gameOnly("minY") { -64 }

    fun addPlayer(id: Int, state: PlayerPhysicsSnapshot, guess: NativeControlInput = sprint) {
        entities[id] = EntityObservation(
            start = StartState(state, state.x.toDouble(), state.y.toDouble(), state.z.toDouble(), id),
            lastPos = Vec3(state.x.toDouble(), state.y.toDouble(), state.z.toDouble()),
            control = guess,
            model = EntityModel.GUESSED_INPUT,
            nativeBlocker = null,
            ballistic = ITEM_BALLISTIC,
        )
    }
}

internal class Fixture(val ctx: Long) {
    val world = FakeWorld(ctx)
    val jvm = FakeJvm()
    val epochs = EpochState()
    var backend = PredictionBackend.NATIVE
    /** Fake nanosecond clock: service time only passes when a test advances it. */
    @Volatile var nanos = 0L
    var budgetMicros = 1500
    var compareEvery = 20
    val engine = PredictionEngine(
        world, jvm, epochs, PredictionTuning({ nanos }, { budgetMicros }, { compareEvery }),
    ) { backend }
    val stats get() = engine.stats

    fun direct(
        start: PlayerPhysicsSnapshot,
        controls: List<NativeControlInput>,
        ticks: Int,
        ov: SimOverridesAbi = SimOverridesAbi.NONE,
        ignoreId: Int = LOCAL_ID,
    ): BatchResult = requireNotNull(
        TungstenNative.simulateBatch(
            ctx, listOf(start),
            listOf(BatchJobSpec(0, 0, ticks, 0, controls.size, ignoreEntityId = ignoreId, overrides = ov)),
            controls,
        ),
    )
}

/** Stone floor at y = 63 over x, z in -32..32; water (id 2) and a walk-through cactus (id 3) are placed per test. */
internal fun fixture(block: Fixture.() -> Unit) {
    assertTrue(TungstenNative.isPredictionAvailable, "prediction-core native ABI must load in JUnit")
    val ctx = TungstenNative.createContext(-64, 384)
    try {
        Arena.ofConfined().use { arena ->
            val size = TungstenNative.VOXEL_PROPS_BYTES
            val props = arena.allocate(size * 4, 64L)
            props.fill(0)
            props.set(ValueLayout.JAVA_BYTE, size, 1)
            props.set(ValueLayout.JAVA_FLOAT, size + 16L, 0.6f)
            props.set(ValueLayout.JAVA_FLOAT, size + 20L, 1.0f)
            props.set(ValueLayout.JAVA_FLOAT, size + 24L, 1.0f)
            val water = size * 2
            props.set(ValueLayout.JAVA_BYTE, water + 2L, 8)
            props.set(ValueLayout.JAVA_INT, water + 12L, VoxelFlags.WATER)
            val cactus = size * 3
            props.set(ValueLayout.JAVA_INT, cactus + 12L, VoxelFlags.CACTUS)
            TungstenNative.setArchetypes(ctx, props, 4)
        }
        for (x in -32..32) for (z in -32..32) TungstenNative.setBlock(ctx, x, 63, z, STONE)
        Fixture(ctx).block()
    } finally {
        TungstenNative.destroyContext(ctx)
    }
}

internal fun assertSamePositions(expected: BatchResult, actual: Trajectory, ticks: Int) {
    assertEquals(ticks, actual.ticks)
    for (t in 0 until ticks) {
        val p = actual.pos(t + 1)
        assertEquals(expected.x(0, t).toDouble(), p.x, "x at tick ${t + 1}")
        assertEquals(expected.y(0, t).toDouble(), p.y, "y at tick ${t + 1}")
        assertEquals(expected.z(0, t).toDouble(), p.z, "z at tick ${t + 1}")
    }
}

internal const val LOCAL_ID = 1
internal const val STONE = 1
internal const val WATER = 2
internal const val CACTUS = 3
internal const val HAZARD_CACTUS = 1
internal val ITEM_BALLISTIC = BallisticAbi(0.04f, 0.98f, 0.6f, 0.125f, 0.25f)
