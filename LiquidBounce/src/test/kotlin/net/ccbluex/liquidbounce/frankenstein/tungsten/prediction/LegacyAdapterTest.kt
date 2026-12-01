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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.PlayerSafeWalkEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.ccbluex.liquidbounce.utils.entity.LegacyJvm
import net.ccbluex.liquidbounce.utils.entity.LocalPlayerJvm
import net.ccbluex.liquidbounce.utils.entity.PlayerSimulationExtrapolation
import net.ccbluex.liquidbounce.utils.entity.ResolvedLocalJvm
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayerCache
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.function.Consumer

/** Spec §6: the legacy adapters over the prediction service, driven through a [PredictionEngine] over fakes. */
class LegacyAdapterTest {

    /** [LegacyPredictionPort] over a test engine, counting which service queries the adapters make. */
    private class RecordingPort(private val f: Fixture) : LegacyPredictionPort {
        var localCalls = 0
        var entityCalls = 0
        val localPhases = ArrayList<PredictionPhase>()

        override val epochs: EpochView get() = f.epochs
        override fun isGameThread() = f.world.isGameThread()
        override fun local(phase: PredictionPhase, horizon: Int): Trajectory {
            localCalls++
            localPhases += phase
            return f.engine.local(phase, horizon)
        }
        override fun localInput(phase: PredictionPhase) = f.world.localInput(phase)
        override fun entity(id: Int, horizon: Int): Trajectory {
            entityCalls++
            return f.engine.entity(id, horizon, EntityModel.GUESSED_INPUT)
        }
        override fun declareInterest(subject: Subject, horizon: Int, phase: PredictionPhase) =
            f.engine.declareInterest(PredictionInterest(subject, horizon, phase = phase))
        override fun snapshot() = f.engine.snapshot()
    }

    /** A JVM fallback that cannot run headless: it only counts how often the adapters fall back to it. */
    private class CountingJvm(private val marker: SimulatedPlayerCache? = null) : LegacyJvm {
        var caches = 0
        var continuations = 0
        val allowNative = ArrayList<Boolean>()
        override fun cache(allowNative: Boolean): SimulatedPlayerCache? {
            caches++
            this.allowNative += allowNative
            return marker
        }
        override fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer? {
            continuations++
            return null
        }
    }

    /**
     * The local JVM as the legacy predictor sees it: [resolved] goes through [LocalPlayerJvm] (the real binding, its
     * memo key and simulator input), and each bound cache is a fresh marker since the simulator needs a live player.
     */
    private class ResolvingJvm : LegacyJvm by LocalPlayerJvm {
        val bound = ArrayList<ResolvedLocalJvm>()
        var unboundCaches = 0
        override fun resolved(input: LocalInput): LegacyJvm {
            val real = LocalPlayerJvm.resolved(input) as ResolvedLocalJvm
            bound += real
            return object : LegacyJvm by real {
                override fun cache(allowNative: Boolean) = SimulatedPlayerCache(Trajectory.constant(0.0, 0.0, 0.0, 1, "bound"))
            }
        }
        override fun cache(allowNative: Boolean): SimulatedPlayerCache {
            unboundCaches++
            return SimulatedPlayerCache(Trajectory.constant(0.0, 0.0, 0.0, 1, "unbound"))
        }
    }

    private fun Fixture.port() = RecordingPort(this)

    private fun Vec3.distance(o: Vec3) = distanceTo(o)

    @Test
    fun `local player never uses guessed input`() = fixture {
        // The local player is also visible as an entity; its guessed input (walking back) must never be used.
        world.addPlayer(LOCAL_ID, groundState, guess = back)
        world.control = sprint
        val port = port()
        val predictor = LegacyPredictor(port)

        assertEquals(LegacyRoute.LOCAL, legacyRouteOf(isPlayer = true, isLocalPlayer = true))
        val cache = predictor.cacheFor(LegacyRoute.LOCAL, LOCAL_ID, CountingJvm())
        assertNotNull(cache)
        val at5 = cache!!.getSnapshotAt(5).pos

        assertEquals(0, port.entityCalls, "the local player must not go through entity() (guessed input)")
        assertTrue(port.localCalls > 0)
        assertEquals(listOf(PredictionPhase.PRE_TICK), port.localPhases.distinct(), "getBestForEntity is PRE_TICK")
        assertTrue(at5.x > groundState.x + 0.3, "real input (sprint along +x), not the guessed back input: $at5")
        assertEquals(engine.local(PredictionPhase.PRE_TICK, 5).pos(5), at5)
    }

    @Test
    fun `pre tick start equals live player position`() = fixture {
        // 64.0000031 is not a float: a float round trip lands 3.1e-6 away.
        val live = Vec3(0.5, 64.0000031, 0.5)
        val exact = object : PredictionWorld by world {
            override fun localStart() = StartState(groundState, live.x, live.y, live.z, LOCAL_ID)
            override fun livePosition(subject: Subject) = if (subject == Subject.Local) live else world.livePosition(subject)
        }
        val f = Fixture(ctx)
        val engine = PredictionEngine(exact, f.jvm, f.epochs) { PredictionBackend.NATIVE }
        val port = object : LegacyPredictionPort by RecordingPort(f) {
            override fun local(phase: PredictionPhase, horizon: Int) = engine.local(phase, horizon)
        }
        val start = LegacyPredictor(port).localCache(PredictionPhase.PRE_TICK, CountingJvm()).getSnapshotAt(0).pos
        assertTrue(start.distance(live) < 1e-6, "start $start must be the live position $live")
    }

    @Test
    fun `non-player stays linear`() {
        val pos = Vec3(10.0, 64.0, -3.0)
        val lastPos = Vec3(9.8, 64.1, -3.05)
        assertEquals(LegacyRoute.LINEAR, legacyRouteOf(isPlayer = false, isLocalPlayer = false))
        val extrapolation = legacyExtrapolationOf(LegacyRoute.LINEAR, pos, lastPos) { fail("mobs are never simulated") }
        val expected = pos.add(pos.subtract(lastPos).scale(10.0))
        val actual = extrapolation.getPositionInTicks(10.0)
        assertTrue(actual.distance(expected) < 1e-12, "expected $expected, got $actual")
    }

    @Test
    fun `players keep 30-tick clamp and integer rounding`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        assertEquals(LegacyRoute.PLAYER, legacyRouteOf(isPlayer = true, isLocalPlayer = false))
        val predictor = LegacyPredictor(port())
        val extrapolation = legacyExtrapolationOf(LegacyRoute.PLAYER, Vec3.ZERO, Vec3.ZERO) {
            predictor.cacheFor(LegacyRoute.PLAYER, OTHER_ID, CountingJvm())!!
        }
        val t = engine.entity(OTHER_ID, 40, EntityModel.GUESSED_INPUT)
        assertTrue(t.ticks >= 31)
        assertEquals(t.pos(30), extrapolation.getPositionInTicks(45.0), "clamped to 30 ticks")
        assertEquals(t.pos(30), extrapolation.getPositionInTicks(30.4))
        assertEquals(t.pos(2), extrapolation.getPositionInTicks(2.4), "rounded down")
        assertEquals(t.pos(3), extrapolation.getPositionInTicks(2.6), "rounded up")
        assertEquals(t.pos(0), extrapolation.getPositionInTicks(-3.0), "negative is the start")
        assertTrue(extrapolation is PlayerSimulationExtrapolation)
    }

    @Test
    fun `thunder trajectory empty unless native`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        backend = PredictionBackend.JVM
        val predictor = LegacyPredictor(port())
        assertTrue(predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 10).isEmpty(), "JVM backend: no native forecast")
        assertTrue(predictor.thunderTrajectory(Subject.Local, 10).isEmpty(), "JVM backend: no native forecast (local)")
        assertTrue(jvm.entityCalls + jvm.localCalls > 0, "the service did answer, from the JVM side")
    }

    @Test
    fun `thunder drops index 0 and length equals ticks`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        val predictor = LegacyPredictor(port())
        for (ticks in listOf(1, 10, 25)) {
            val states = predictor.thunderTrajectory(Subject.Entity(OTHER_ID), ticks)
            val t = engine.entity(OTHER_ID, ticks, EntityModel.GUESSED_INPUT)
            assertEquals(ticks, states.size, "one state per tick 1..$ticks")
            for (i in 1..ticks) {
                val s = states[i - 1]
                assertEquals(t.pos(i), Vec3(s.x.toDouble(), s.y.toDouble(), s.z.toDouble()), "states[${i - 1}] is tick $i")
                assertEquals(t.flags(i) and TungstenAbi.PSF_ON_GROUND != 0, s.onGround)
            }
        }
        assertTrue(predictor.thunderTrajectory(Subject.Local, 40).size == 40)
        assertTrue(predictor.thunderTrajectory(Subject.Local, 0).isEmpty())
    }

    @Test
    fun `local cache phase selection`() {
        val seen = LinkedHashMap<String, PredictionPhase>()
        val listener = object : EventListener {}
        val hooks = listOf(
            listener.on(RotationUpdateEvent::class.java, Consumer { seen["rotation"] = PredictionInputTracker.legacyPhase }),
            listener.on(MovementInputEvent::class.java, 0, Consumer { seen["input 0"] = PredictionInputTracker.legacyPhase }),
            listener.on(MovementInputEvent::class.java, -100, Consumer {
                seen["input -100"] = PredictionInputTracker.legacyPhase
            }),
        )
        try {
            EventManager.callEvent(RotationUpdateEvent)
            EventManager.callEvent(MovementInputEvent(DirectionalInput.FORWARDS, jump = false, sneak = false))
            assertEquals(PredictionPhase.PRE_TICK, seen["rotation"], "RotationUpdate runs before any input")
            assertEquals(PredictionPhase.IN_INPUT, seen["input 0"])
            assertEquals(PredictionPhase.IN_INPUT, seen["input -100"])
            assertEquals(PredictionPhase.PRE_TICK, PredictionInputTracker.legacyPhase, "the IN_INPUT window closed")
            // The SprintEvent capture itself needs a player; publishing the capture is what it does.
            PredictionInputTracker.capture.publish(sprint, 0f, "test")
            assertEquals(PredictionPhase.FINAL_INPUT, PredictionInputTracker.legacyPhase)
        } finally {
            hooks.forEach(AutoCloseable::close)
        }
        assertEquals(PredictionPhase.PRE_TICK, legacyLocalPhase(inInputActive = false, finalCaptured = false))
        assertEquals(PredictionPhase.IN_INPUT, legacyLocalPhase(inInputActive = true, finalCaptured = false))
        assertEquals(PredictionPhase.FINAL_INPUT, legacyLocalPhase(inInputActive = false, finalCaptured = true))
    }

    @Test
    fun `safe walk clipLedged preserved`() = fixture {
        // Stone ends at x = 33: at x = 33.25 the box (32.95..33.55) still stands on it; one sprint step leaves it.
        val edge = groundState.copy(x = 33.25f)
        world.localState = edge
        val port = port()
        val predictor = LegacyPredictor(port)

        world.control = sprint.copy(forceSafeWalk = true)
        val held = predictor.localCache(PredictionPhase.PRE_TICK, CountingJvm()).getSnapshotAt(1)
        assertTrue(held.clipLedged, "SafeWalk at the edge clips like SimulatedPlayer.maybeBackOffFromEdge")
        assertTrue(held.pos.x < 33.3 + 1e-6, "the clip keeps the box on the block: ${held.pos}")
        assertTrue(held.onGround)

        // SimulatedPlayer.maybeBackOffFromEdge sets clipLedged whenever the move would be clipped and only applies
        // the clip under sneak / SafeWalk (ScaffoldGodBridge reads the flag while walking normally).
        world.control = sprint
        val free = predictor.localCache(PredictionPhase.PRE_TICK, CountingJvm()).getSnapshotAt(1)
        assertTrue(free.clipLedged, "the ledge is reported without SafeWalk too, as on the JVM path")
        assertTrue(free.pos.x > 33.3, "without SafeWalk the player walks off: ${free.pos}")
    }

    @Test
    fun `off-thread adapter call without snapshot entry uses JVM`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        val port = port()
        val predictor = LegacyPredictor(port)
        val marker = SimulatedPlayerCache(Trajectory.constant(7.0, 8.0, 9.0, 3, "marker"))
        val jvm = CountingJvm(marker)

        world.gameThread = false
        assertSame(marker, predictor.entityCache(OTHER_ID, jvm), "no snapshot entry: today's JVM simulation")
        assertSame(marker, predictor.entityCache(OTHER_ID, jvm), "memoised for the epoch")
        assertSame(marker, predictor.localCache(PredictionPhase.FINAL_INPUT, CountingJvm(marker)))
        assertEquals(1, jvm.caches)
        assertEquals(0, port.entityCalls + port.localCalls, "never a service query off-thread")
        assertTrue(predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 5).isEmpty(), "Thunder: still no forecast")
    }

    @Test
    fun `off-thread adapter call reads the declared snapshot entry`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        val port = port()
        val predictor = LegacyPredictor(port)
        // Game thread: the adapter call itself declares the interest (spec §6.4), the publish carries it.
        predictor.entityCache(OTHER_ID, CountingJvm()).getSnapshotAt(4)
        val published = engine.publishSnapshot()
        assertNotNull(published.trajectory(Subject.Entity(OTHER_ID)), "auto-declared interest is published")

        world.gameThread = false
        val jvm = CountingJvm()
        val cache = predictor.entityCache(OTHER_ID, jvm)
        val expected = published.trajectory(Subject.Entity(OTHER_ID))!!
        assertEquals(expected.pos(4), cache.getSnapshotAt(4).pos)
        assertEquals(0, jvm.caches, "the snapshot carries the entry: no JVM")
        // Past the published horizon the cache continues on the JVM from the last state, as SimulatedPlayerCache did.
        cache.getSnapshotAt(expected.ticks + 2)
        assertEquals(1, jvm.continuations)
        assertEquals(5, predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 5).size, "Thunder reads it too")
    }

    @Test
    fun `trajectory-backed cache keeps the legacy snapshot semantics`() {
        val t = Trajectory.of(
            TrajectorySource.NATIVE, 1.25, 64.0, 2.5,
            floatArrayOf(1.25f, 1.5f, 1.75f), floatArrayOf(64f, 64f, 63.5f), floatArrayOf(2.5f, 2.5f, 2.5f),
            vys = floatArrayOf(-0.0784f, -0.0784f, -0.5f), falls = floatArrayOf(0f, 0f, 0.5f),
            flags = intArrayOf(
                TungstenAbi.PSF_ON_GROUND,
                TungstenAbi.PSF_ON_GROUND or
                    TungstenAbi.PSF_CLIP_LEDGED,
                0,
            ),
        )
        val cache = SimulatedPlayerCache(t)
        val steps = cache.getSnapshotsBetween(0..2)
        assertEquals(3, steps.size)
        assertEquals(Vec3(1.25, 64.0, 2.5), steps[0].pos)
        assertTrue(steps[0].onGround && !steps[0].clipLedged)
        assertTrue(steps[1].onGround && steps[1].clipLedged)
        assertFalse(steps[2].onGround)
        assertEquals(0.5, steps[2].fallDistance, 1e-9)
        assertEquals(-0.5, steps[2].velocity.y, 1e-6)
        assertEquals(steps.drop(1), cache.simulateBetween(1..2).toList())
        // No game: past the end the last state is held.
        assertEquals(steps[2].pos, cache.getSnapshotAt(5).pos)
    }

    @Test
    fun `off-thread local JVM input comes from the game thread and fires no event`() {
        var fired = 0
        val listener = object : EventListener {}
        val hook = listener.on(PlayerSafeWalkEvent::class.java, Consumer { fired++ })
        try {
            val wasd = DirectionalInput(forwards = true, backwards = false, left = true, right = false)
            EventManager.callEvent(MovementInputEvent(wasd, jump = true, sneak = true))
            PredictionInputTracker.capture.publish(sprint.copy(forceSafeWalk = true), 0f, "test")
            fired = 0
            var input: SimulatedPlayer.SimulatedPlayerInput? = null
            var error: Throwable? = null
            val worker = Thread {
                runCatching { LocalPlayerJvm.input(onGameThread = false) }
                    .onSuccess { input = it }.onFailure { error = it }
            }
            worker.start()
            worker.join()
            assertNull(error, "off-thread the live player and its input are not read")
            assertEquals(0, fired, "PlayerSafeWalkEvent must never fire off the game thread")
            val got = input!!
            assertEquals(wasd, got.directionalInput, "the input the last MovementInputEvent ended with")
            assertTrue(got.keyPresses.jump && got.keyPresses.shift)
            assertTrue(got.sprinting, "sprint from the game thread's final input capture")
            assertTrue(got.forceSafeWalk, "safe walk from the game thread's evaluation")
        } finally {
            hook.close()
        }
    }

    @Test
    fun `jvm answers keep the legacy JVM simulation in double`() = fixture {
        // Native unavailable (here Backend = JVM, in game |x| or |z| > 65536): the service's JVM rollout is float;
        // the legacy adapters keep today's SimulatedPlayer, exact doubles, memoised per epoch.
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        backend = PredictionBackend.JVM
        val predictor = LegacyPredictor(port())
        val marker = SimulatedPlayerCache(Trajectory.constant(7.0, 8.0, 9.0, 3, "marker"))
        val jvm = CountingJvm(marker)
        assertSame(marker, predictor.entityCache(OTHER_ID, jvm))
        assertSame(marker, predictor.entityCache(OTHER_ID, jvm), "memoised for the epoch")
        assertEquals(1, jvm.caches)
        assertEquals(listOf(false), jvm.allowNative, "the service said no native: the legacy path stays JVM")
        val local = CountingJvm(marker)
        assertSame(marker, predictor.localCache(PredictionPhase.PRE_TICK, local))
        assertEquals(1, local.caches)

        // Off-thread, a JVM-sourced snapshot entry is float too: today's JVM simulation instead.
        engine.publishSnapshot()
        world.gameThread = false
        val off = CountingJvm(marker)
        assertSame(marker, predictor.entityCache(OTHER_ID, off))
        assertEquals(listOf(false), off.allowNative, "never native off the game thread")
    }

    @Test
    fun `legacy JVM local cache follows the resolved input and movement yaw`() = fixture {
        // Speed / Fly / Backend = JVM: the service answers the local player from its JVM side. With SILENT / STRICT /
        // CHANGE_LOOK the resolved movement yaw (90) differs from the camera yaw (0), and the MovementInputEvent
        // jumps while the player's raw keys do not (headless there are no raw keys: reading them would throw).
        backend = PredictionBackend.JVM
        world.localState = groundState.copy(yaw = 0f)
        var eventJump = true
        world.inputOf = { phase -> LocalInput(sprint.copy(jump = eventJump), 90f, phase) }
        val predictor = LegacyPredictor(port())
        val jvm = ResolvingJvm()

        val first = predictor.localCache(PredictionPhase.IN_INPUT, jvm)
        assertEquals(0, jvm.unboundCaches, "the camera-yaw / player.input simulation must not back the cache")
        val bound = jvm.bound.lastOrNull() ?: fail("the resolved local input never reached the legacy JVM cache")
        assertEquals(90f, bound.yaw, "the resolved movement yaw, not the camera yaw")
        assertTrue(bound.input.keyPresses.jump, "the event's jump, not the raw keys")
        assertTrue(bound.input.sprinting && bound.input.directionalInput.forwards)
        assertSame(first, predictor.localCache(PredictionPhase.IN_INPUT, jvm), "memoised while the input holds")

        eventJump = false
        val second = predictor.localCache(PredictionPhase.IN_INPUT, jvm)
        assertFalse(first === second, "a handler changing event.jump mid-dispatch gets its own cache")
        assertFalse(jvm.bound.last().input.keyPresses.jump)

        world.inputOf = { phase -> LocalInput(sprint, 45f, phase) }
        val turned = predictor.localCache(PredictionPhase.IN_INPUT, jvm)
        assertFalse(second === turned, "the yaw bits are part of the key")
    }

    @Test
    fun `thunder answers are memoised per epoch`() = fixture {
        world.addPlayer(OTHER_ID, groundState, guess = sprint)
        val port = port()
        val predictor = LegacyPredictor(port)
        val first = predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 10)
        assertSame(first, predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 10))
        assertEquals(1, port.entityCalls, "one service query per subject, horizon and epoch")
        var fallbacks = 0
        val expected = first.last().let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
        repeat(300) {
            assertEquals(expected, predictor.thunderPosition(Subject.Entity(OTHER_ID), 10) { fallbacks++; Vec3.ZERO })
        }
        assertEquals(0, fallbacks)
        assertEquals(1, port.entityCalls)

        // No native forecast (unknown entity): the JVM fallback runs once per epoch, not per call.
        repeat(300) { predictor.thunderPosition(Subject.Entity(UNKNOWN_ID), 10) { fallbacks++; Vec3.ZERO } }
        assertEquals(1, fallbacks)

        val before = port.entityCalls
        epochs.bumpTick(1)
        predictor.thunderTrajectory(Subject.Entity(OTHER_ID), 10)
        assertEquals(before + 1, port.entityCalls, "a new epoch queries again")
    }

    private companion object {
        const val OTHER_ID = 42
        const val UNKNOWN_ID = 77
    }
}
