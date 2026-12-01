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

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena

class PredictionServiceTest {

    @Test
    fun `local uses observed input`() = fixture {
        val t = engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(TrajectorySource.NATIVE, t.source)
        assertSamePositions(direct(groundState, listOf(sprint), 20), t, 20)
        assertEquals(0.5, t.startX)
    }

    @Test
    fun `memo hit within epoch`() = fixture {
        val a = engine.local(PredictionPhase.PRE_TICK, 20)
        val b = engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(1, stats.nativeCalls)
        assertTrue(a === b)
        epochs.bumpTick(1L)
        engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(2, stats.nativeCalls, "a new epoch never hits the memo")
    }

    @Test
    fun `changing the observed input is a new memo key`() = fixture {
        engine.local(PredictionPhase.IN_INPUT, 20)
        world.control = back
        engine.local(PredictionPhase.IN_INPUT, 20)
        assertEquals(2, stats.nativeCalls)
    }

    @Test
    fun `longer horizon extends constant plan`() = fixture {
        val plan = ControlPlan.Constant(sprintJump)
        val short = engine.local(PredictionPhase.PRE_TICK, 20, plan)
        val long = engine.local(PredictionPhase.PRE_TICK, 40, plan)
        assertEquals(20, short.ticks)
        assertEquals(2, stats.nativeCalls)
        assertEquals(40L, stats.simulatedTicks, "the second call simulates only the 20 missing ticks")
        assertSamePositions(direct(groundState, listOf(sprintJump), 40), long, 40)
    }

    @Test
    fun `longer horizon extends a per tick plan from the right input`() = fixture {
        val controls = Array(30) { if (it < 25) sprint else back }
        val plan = ControlPlan.PerTick(controls)
        engine.local(PredictionPhase.PRE_TICK, 20, plan)
        val long = engine.local(PredictionPhase.PRE_TICK, 40, plan)
        assertEquals(40L, stats.simulatedTicks)
        assertSamePositions(direct(groundState, controls.toList(), 40), long, 40)
    }

    @Test
    fun `longer horizon extends a piecewise plan from the right input`() = fixture {
        val plan = ControlPlan.Piecewise(listOf(0 to sprint, 25 to back))
        engine.local(PredictionPhase.PRE_TICK, 20, plan)
        val long = engine.local(PredictionPhase.PRE_TICK, 40, plan)
        val expected = List(40) { if (it < 25) sprint else back }
        assertEquals(40L, stats.simulatedTicks)
        assertSamePositions(direct(groundState, expected, 40), long, 40)
    }

    @Test
    fun `extension does not re-apply the velocity override`() = fixture {
        val ov = SimOverrides(velocity = Vec3(0.0, 0.6, 0.0))
        engine.local(PredictionPhase.PRE_TICK, 20, ControlPlan.Constant(neutral), ov)
        val long = engine.local(PredictionPhase.PRE_TICK, 40, ControlPlan.Constant(neutral), ov)
        assertEquals(40L, stats.simulatedTicks)
        assertSamePositions(direct(groundState, listOf(neutral), 40, ov.toAbi()), long, 40)
    }

    @Test
    fun `extension keeps the jump override`() = fixture {
        val ov = SimOverrides(jumpImpulse = 0.2f)
        val plan = ControlPlan.PerTick(Array(40) { if (it < 22) neutral else neutral.copy(jump = true) })
        engine.local(PredictionPhase.PRE_TICK, 20, plan, ov)
        val long = engine.local(PredictionPhase.PRE_TICK, 40, plan, ov)
        assertSamePositions(direct(groundState, plan.c.toList(), 40, ov.toAbi()), long, 40)
    }

    @Test
    fun `shorter request after a longer one is a memo hit of bucket length`() = fixture {
        engine.local(PredictionPhase.PRE_TICK, 40)
        val short = engine.local(PredictionPhase.PRE_TICK, 7)
        assertEquals(1, stats.nativeCalls)
        assertEquals(20, short.ticks)
    }

    @Test
    fun `a block edit on the path recomputes only that entry`() = fixture {
        engine.local(PredictionPhase.PRE_TICK, 20)
        TungstenNative.setBlock(ctx, -30, 70, -30, STONE)
        engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(1, stats.nativeCalls, "an edit far from the swept box keeps the entry")
        TungstenNative.setBlock(ctx, 3, 64, 0, STONE)
        engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(2, stats.nativeCalls, "an edit in the swept box recomputes")
    }

    @Test
    fun `removed entity id does not hit memo`() = fixture {
        world.addPlayer(5, groundState)
        engine.entity(5, 20)
        engine.entity(5, 20)
        assertEquals(1, stats.nativeCalls)
        epochs.bumpSubject(Subject.Entity(5))
        engine.entity(5, 20)
        assertEquals(2, stats.nativeCalls)
    }

    @Test
    fun `entity uses its guessed input and ignores itself`() = fixture {
        world.addPlayer(5, groundState, sprint)
        val t = engine.entity(5, 20)
        assertEquals(TrajectorySource.NATIVE, t.source)
        assertSamePositions(direct(groundState, listOf(sprint), 20, ignoreId = 5), t, 20)
    }

    @Test
    fun `local falls back to JVM when chunk not mirrored`() = fixture {
        world.mirrored = false
        val t = engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(TrajectorySource.JVM, t.source)
        assertTrue(t.ticks > 0)
        assertEquals(0, stats.nativeCalls)
        assertEquals(1L, stats.fallbacks["not-mirrored"])
    }

    @Test
    fun `local mutator falls back with excused providers passed to the gate`() = fixture {
        world.provided = ProviderOverrides(SimOverrides(stepHeight = 1f), setOf("Step"))
        world.blocker = "mutator"
        assertEquals(TrajectorySource.JVM, engine.local(PredictionPhase.PRE_TICK, 20).source)
        assertEquals(setOf("Step"), world.excusedSeen.single())
        assertEquals(1L, stats.fallbacks["mutator"])
    }

    @Test
    fun `explicit overrides have no JVM equivalent`() = fixture {
        world.mirrored = false
        val t = engine.local(PredictionPhase.PRE_TICK, 20, ov = SimOverrides(jumpImpulse = 0.3f))
        assertEquals(TrajectorySource.CONSTANT, t.source)
        assertEquals("jvm-unsupported", t.fallbackReason)
        assertEquals(0, jvm.localCalls)
    }

    @Test
    fun `horizon edge cases`() = fixture {
        val zero = engine.local(PredictionPhase.PRE_TICK, 0)
        assertEquals(0, zero.ticks)
        assertEquals(0.5, zero.startX)
        assertEquals(0, stats.nativeCalls)
        assertThrows(IllegalArgumentException::class.java) { engine.local(PredictionPhase.PRE_TICK, -1) }
        assertThrows(IllegalArgumentException::class.java) { engine.entity(5, -1) }
        assertEquals(1200, engine.local(PredictionPhase.PRE_TICK, 5000).ticks)
    }

    @Test
    fun `toggle storm recomputes once per toggle`() = fixture {
        repeat(3) {
            epochs.bumpGlobal()
            engine.local(PredictionPhase.PRE_TICK, 20)
            engine.local(PredictionPhase.PRE_TICK, 20)
        }
        assertEquals(3, stats.nativeCalls)
    }

    @Test
    fun `entities batches into one call`() = fixture {
        for (id in 5..7) world.addPlayer(id, groundState.copy(z = id.toFloat()))
        val all = engine.entities(intArrayOf(5, 6, 7), 20)
        assertEquals(1, stats.nativeCalls)
        assertEquals(3, all.size)
        all.forEachIndexed { i, t ->
            assertEquals(TrajectorySource.NATIVE, t.source)
            assertEquals(5.0 + i, t.startZ)
        }
        engine.entities(intArrayOf(5, 6, 7), 20)
        assertEquals(1, stats.nativeCalls, "second read is served by the memo")
    }

    @Test
    fun `entities splits on native capacity instead of failing`() = fixture {
        val ids = IntArray(70) { 100 + it }
        for (id in ids) world.addPlayer(id, groundState)
        val all = engine.entities(ids, 20)
        assertTrue(all.all { it.source == TrajectorySource.NATIVE })
        assertEquals(2, stats.nativeCalls)
    }

    @Test
    fun `linear entities never reach native`() = fixture {
        val state = groundState
        world.entities[9] = EntityObservation(
            StartState(state, 1.0, 64.0, 1.0, 9), Vec3(0.75, 64.0, 1.0), null, EntityModel.LINEAR, null, ITEM_BALLISTIC,
        )
        val t = engine.entity(9, 20)
        assertEquals(TrajectorySource.LINEAR, t.source)
        assertEquals(3.5, t.posAt(10.0).x, 1e-5)
        assertEquals(0, stats.nativeCalls)
    }

    @Test
    fun `ballistic entities use model 2`() = fixture {
        val state = PlayerPhysicsSnapshot(x = 0.5f, y = 70f, z = 0.5f, onGround = false)
        world.entities[9] = EntityObservation(
            StartState(state, 0.5, 70.0, 0.5, 9), Vec3(0.5, 70.0, 0.5), null, EntityModel.BALLISTIC, null, ITEM_BALLISTIC,
        )
        val t = engine.entity(9, 40)
        assertEquals(TrajectorySource.NATIVE, t.source)
        assertTrue(t.pos(40).y < 66.0)
    }

    @Test
    fun `unknown entity is a counted constant`() = fixture {
        val t = engine.entity(404, 20)
        assertEquals(TrajectorySource.CONSTANT, t.source)
        assertEquals(1L, stats.fallbacks["unknown-entity"])
    }

    private fun Fixture.uploadTrackedPlayer(id: Int, ticks: Int) {
        Arena.ofConfined().use { arena ->
            val size = WorldScenePacker.HEADER_BYTES + WorldScenePacker.TRACKED_PLAYER_BYTES
            val buf = arena.allocate(size, 8L)
            for (t in 0 until ticks) {
                buf.fill(0)
                WorldScenePacker.writeHeader(
                    buf, borderMinX = -500.0, borderMaxX = 500.0, borderMinZ = -500.0, borderMaxZ = 500.0,
                    colliderCount = 0, fluidCellCount = 0, projectileCount = 0, explosiveCount = 0,
                    trackedPlayerCount = 1, pushEntityCount = 0, ultrawarm = false,
                )
                val state = groundState.copy(x = 0.5f + t * 0.28f, vx = 0.28f, vy = 0f)
                WorldScenePacker.writeTrackedPlayer(buf, WorldScenePacker.HEADER_BYTES, id, state, sprint)
                TungstenNative.updateScene(ctx, buf, size.toInt())
            }
        }
    }

    @Test
    fun `ensemble weights sum to 1 and k = 1 equals entity()`() = fixture {
        world.addPlayer(5, groundState)
        uploadTrackedPlayer(5, 6)
        val six = engine.ensemble(5, 20, 6)
        assertTrue(six.trajectories.size > 1, "hypotheses expected for a tracked player")
        assertEquals(1f, six.weights.sum(), 1e-4f)
        assertEquals(1, stats.nativeCalls)
        assertEquals(1, stats.hypothesisCalls)

        val one = engine.ensemble(5, 20, 1)
        val entity = engine.entity(5, 20)
        assertEquals(1, one.trajectories.size)
        assertEquals(1f, one.weights[0])
        for (t in 0..20) assertEquals(entity.pos(t), one.trajectories[0].pos(t))
    }

    @Test
    fun `ensemble without hypotheses is the entity itself`() = fixture {
        world.addPlayer(5, groundState)
        val e = engine.ensemble(5, 20, 6)
        assertEquals(1, e.trajectories.size)
        assertEquals(TrajectorySource.NATIVE, e.mostLikely.source)
    }

    @Test
    fun `candidates summary`() = fixture {
        val nearEdge = groundState.copy(x = 30.5f)
        world.localState = nearEdge
        TungstenNative.setBlock(ctx, 29, 64, 0, CACTUS)
        val summaries = engine.candidates(
            StartRef.Local(PredictionPhase.PRE_TICK),
            listOf(ControlPlan.Constant(sprint), ControlPlan.Constant(back)),
            20,
        )
        assertEquals(1, stats.nativeCalls)
        assertTrue(summaries[0].leftSupportTick >= 0, "walking off the ledge leaves support")
        assertEquals(-1, summaries[1].leftSupportTick, "walking away keeps support")
        assertEquals(-1, summaries[0].firstHazardTick)
        assertTrue(summaries[1].firstHazardTick >= 1, "the plan into the cactus reports it")
        assertTrue(summaries[1].hazardBits and HAZARD_CACTUS != 0)
        assertTrue(summaries[0].minEdgeDist in 2.8..3.2, "support ends once the box clears x = 33")
        assertEquals(Double.POSITIVE_INFINITY, summaries[1].minEdgeDist)
        assertTrue(summaries[0].endPos.x > 31.0)
    }

    @Test
    fun `candidates are not memoised`() = fixture {
        val plans = listOf(ControlPlan.Constant(sprint))
        engine.candidates(StartRef.Local(PredictionPhase.PRE_TICK), plans, 10)
        engine.candidates(StartRef.Local(PredictionPhase.PRE_TICK), plans, 10)
        assertEquals(2, stats.nativeCalls)
    }

    @Test
    fun `landing kind`() = fixture {
        for (y in 64..66) TungstenNative.setBlock(ctx, 10, y, 10, WATER)
        val overWater = PlayerPhysicsSnapshot(x = 10.5f, y = 75f, z = 10.5f, onGround = false)
        val water = engine.landing(StartRef.Snapshot(overWater, 0), ControlPlan.Constant(neutral), 80)
        assertEquals(LandingKind.WATER, water.kind)
        assertEquals(0.0, water.expectedFallDamage)

        val overStone = PlayerPhysicsSnapshot(x = 0.5f, y = 74f, z = 0.5f, onGround = false)
        val stone = engine.landing(StartRef.Snapshot(overStone, 0), ControlPlan.Constant(neutral), 80)
        assertEquals(LandingKind.SOLID, stone.kind)
        assertEquals(64.0, stone.pos.y, 1e-3)
        assertEquals(10.0, stone.fallDistance, 1e-2)
        assertEquals(7.0, stone.expectedFallDamage)
        assertTrue(stone.tick > 0)
    }

    @Test
    fun `landing over nothing is void and a short fall is none`() = fixture {
        val outside = PlayerPhysicsSnapshot(x = 500.5f, y = -60f, z = 500.5f, onGround = false)
        assertEquals(LandingKind.VOID, engine.landing(StartRef.Snapshot(outside, 0), ControlPlan.Constant(neutral), 40).kind)
        val high = PlayerPhysicsSnapshot(x = 0.5f, y = 200f, z = 0.5f, onGround = false)
        val none = engine.landing(StartRef.Snapshot(high, 0), ControlPlan.Constant(neutral), 5)
        assertEquals(LandingKind.NONE, none.kind)
        assertEquals(-1, none.tick)
    }

    @Test
    fun `hay reduces fall damage and slime removes it`() = fixture {
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 74f, z = 0.5f, onGround = false)
        world.surface = LandingSurface.HAY
        val hay = engine.landing(StartRef.Snapshot(start, 0), ControlPlan.Constant(neutral), 80)
        assertEquals(LandingKind.HAY, hay.kind)
        assertEquals(1.0, hay.expectedFallDamage, "vanilla floor((10 - 3) * 0.2)")
        world.surface = LandingSurface.SLIME
        assertEquals(0.0, engine.landing(StartRef.Snapshot(start, 0), ControlPlan.Constant(neutral), 80).expectedFallDamage)
    }

    @Test
    fun `snapshot start has no JVM equivalent`() = fixture {
        world.mirrored = false
        val summary = engine.candidates(StartRef.Snapshot(groundState, 0), listOf(ControlPlan.Constant(sprint)), 10)
        assertEquals(0.5, summary[0].endPos.x, 1e-6)
        assertEquals(1L, stats.fallbacks["jvm-unsupported"])
        assertEquals(0, jvm.localCalls)
    }

    @Test
    fun `step instant provider lifts gate only for Instant`() {
        val gate = NativeSimulationGate
        assertTrue(gate.hasLocalPhysicsMutator(false, setOf("Step"), false, false))
        assertFalse(gate.hasLocalPhysicsMutator(false, setOf("Step"), false, false, excused = setOf("Step")))
        assertTrue(
            gate.hasLocalPhysicsMutator(false, setOf("Step", "Speed"), false, false, excused = setOf("Step")),
            "other mutators stay",
        )
        assertTrue(gate.hasLocalPhysicsMutator(true, setOf("Step"), false, false, excused = setOf("Step")), "flying stays")

        assertEquals(SimOverrides(stepHeight = 1.5f), stepInstantOverride(instantRunning = true, ticksWait = 0, height = 1.5f))
        assertNull(stepInstantOverride(instantRunning = false, ticksWait = 0, height = 1.5f), "other Step modes")
        assertNull(stepInstantOverride(instantRunning = true, ticksWait = 3, height = 1.5f), "waiting")
    }

    @Test
    fun `criticals jump override only for its own pending jump`() {
        assertEquals(
            SimOverrides(jumpImpulse = 0.2f),
            criticalsJumpOverride(running = true, active = true, adjustNextJump = true, height = 0.2f),
            "the module's own pending auto-jump is modelled at its height",
        )
        assertNull(
            criticalsJumpOverride(running = true, active = true, adjustNextJump = false, height = 0.2f),
            "a player-initiated jump is not changed by the module: predicted at 0.42",
        )
        assertNull(criticalsJumpOverride(running = false, active = true, adjustNextJump = true, height = 0.2f), "mode off")
        assertNull(criticalsJumpOverride(running = true, active = false, adjustNextJump = true, height = 0.2f), "inactive")
    }

    @Test
    fun `providers merge and name only those that answered`() {
        val merged = mergeProviderResults(
            listOf(
                "Step" to SimOverrides(stepHeight = 1f),
                "CriticalsJump" to SimOverrides(jumpImpulse = 0.2f),
                "Silent - Meteor" to null,
            ),
        )
        assertEquals(SimOverrides(jumpImpulse = 0.2f, stepHeight = 1f), merged.overrides)
        assertEquals(setOf("Step", "CriticalsJump"), merged.excused, "exact module names, never the base name")
    }

    @Test
    fun `explicit overrides win over providers`() = fixture {
        world.provided = ProviderOverrides(SimOverrides(jumpImpulse = 0.2f, stepHeight = 1f), setOf("Step"))
        val plan = ControlPlan.Constant(sprintJump)
        val t = engine.local(PredictionPhase.PRE_TICK, 20, plan, SimOverrides(jumpImpulse = 0.3f))
        val expected = SimOverrides(jumpImpulse = 0.3f, stepHeight = 1f)
        assertSamePositions(direct(groundState, listOf(sprintJump), 20, expected.toAbi()), t, 20)
    }

    @Test
    fun `backend JVM routes everything to JVM`() = fixture {
        backend = PredictionBackend.JVM
        world.addPlayer(5, groundState)
        assertEquals(TrajectorySource.JVM, engine.local(PredictionPhase.PRE_TICK, 20).source)
        assertEquals(TrajectorySource.JVM, engine.entity(5, 20).source)
        assertEquals(TrajectorySource.JVM, engine.entities(intArrayOf(5), 20)[0].source)
        assertEquals(TrajectorySource.JVM, engine.ensemble(5, 20, 6).mostLikely.source)
        engine.candidates(StartRef.Local(PredictionPhase.PRE_TICK), listOf(ControlPlan.Constant(sprint)), 10)
        engine.landing(StartRef.Local(PredictionPhase.PRE_TICK), ControlPlan.Constant(sprint), 10)
        assertEquals(0, stats.nativeCalls)
        assertEquals(0, stats.hypothesisCalls)
        assertTrue(jvm.localCalls >= 3)
        assertTrue(jvm.entityCalls >= 1)
        assertTrue(stats.fallbacks.getValue("backend-jvm") >= 3L)
    }

    @Test
    fun `backend switch does not serve the other backend's memo`() = fixture {
        engine.local(PredictionPhase.PRE_TICK, 20)
        backend = PredictionBackend.JVM
        assertEquals(TrajectorySource.JVM, engine.local(PredictionPhase.PRE_TICK, 20).source)
    }

    @Test
    fun `backend compare returns native results`() = fixture {
        backend = PredictionBackend.COMPARE
        assertEquals(TrajectorySource.NATIVE, engine.local(PredictionPhase.PRE_TICK, 20).source)
    }

    @Test
    fun `missing native context falls back to JVM`() = fixture {
        val broken = Fixture(0L)
        assertEquals(TrajectorySource.JVM, broken.engine.local(PredictionPhase.PRE_TICK, 20).source)
        assertEquals(1L, broken.stats.fallbacks["native-unavailable"])
    }

    @Test
    fun `off-thread queries never simulate`() = fixture {
        val live = engine.local(PredictionPhase.PRE_TICK, 20)
        assertEquals(1, stats.nativeCalls)
        // Off-thread readers are served from the published snapshot of the declared interest set (spec §5.4).
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.publishSnapshot()
        assertEquals(1, stats.nativeCalls, "the snapshot entry is the memoised query")
        epochs.bumpTick(1L)
        world.gameThread = false

        // Last epoch's 20-tick entry shifted holds 19 ticks, so a 19-tick read is the one it can serve.
        val shifted = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.STALE_SHIFTED, shifted.source)
        assertEquals(live.pos(2), shifted.pos(1))

        epochs.bumpSubject(Subject.Local)
        val constant = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.CONSTANT, constant.source)
        assertEquals("off-thread", constant.fallbackReason)
        assertEquals(1, stats.nativeCalls)
        assertEquals(1L, stats.fallbacks["off-thread"], "only the CONSTANT answer is an off-thread fallback")
        assertEquals(1L, stats.offThreadServed, "the STALE_SHIFTED serve is counted apart")
    }

    @Test
    fun `phases not reached yet resolve as the spec says`() {
        val final = sprintJump
        val live = back
        fun resolve(phase: PredictionPhase, inInput: NativeControlInput?, finalInput: NativeControlInput?) =
            resolveLocalInput(phase, sprint, preTickYaw = 30f, inInput, inInputYaw = 20f, finalInput, finalYaw = 45f)

        val pre = resolve(PredictionPhase.PRE_TICK, live, final)
        assertEquals(sprint, pre.control, "PRE_TICK keeps the last final input even while later phases exist")
        assertEquals(PredictionPhase.PRE_TICK, pre.phase)
        assertEquals(30f, pre.yaw, "PRE_TICK replays the previous final input with the yaw it was captured with")

        assertEquals(PredictionPhase.IN_INPUT, resolve(PredictionPhase.IN_INPUT, live, null).phase)
        assertEquals(live, resolve(PredictionPhase.IN_INPUT, live, null).control)
        assertEquals(20f, resolve(PredictionPhase.IN_INPUT, live, null).yaw, "IN_INPUT pairs with its movement yaw")
        assertEquals(PredictionPhase.PRE_TICK, resolve(PredictionPhase.IN_INPUT, null, final).phase)

        val captured = resolve(PredictionPhase.FINAL_INPUT, null, final)
        assertEquals(PredictionPhase.FINAL_INPUT, captured.phase)
        assertEquals(final, captured.control)
        assertEquals(45f, captured.yaw, "the final input pairs with its movement yaw")

        assertEquals(PredictionPhase.IN_INPUT, resolve(PredictionPhase.FINAL_INPUT, live, null).phase)
        assertEquals(PredictionPhase.PRE_TICK, resolve(PredictionPhase.FINAL_INPUT, null, null).phase)
        assertEquals(PredictionPhase.PRE_TICK, resolve(PredictionPhase.POST_MOVE, live, final).phase)
    }

    @Test
    fun `PRE_TICK and IN_INPUT move along the movement yaw, not the camera yaw`() = fixture {
        // Camera yaw 0 (+Z), managed rotation yaw 90 (-X) under STRICT, W held; the previous final input is forward.
        world.localState = groundState.copy(yaw = 0f)
        val forward = neutral.copy(forward = 1)
        world.inputOf = { phase ->
            resolveLocalInput(
                phase, forward, preTickYaw = 90f, forward, inInputMovementYaw(0f, 90f, MovementCorrection.STRICT),
                null, finalYaw = 90f,
            )
        }
        for (phase in listOf(PredictionPhase.PRE_TICK, PredictionPhase.IN_INPUT)) {
            val t = engine.local(phase, 20)
            assertEquals(TrajectorySource.NATIVE, t.source)
            val end = t.pos(20)
            assertTrue(end.x < t.startX - 1.0, "$phase must walk towards -X, ended at $end")
            assertEquals(t.startZ, end.z, 0.05, "$phase must not walk along the camera yaw (+Z)")
        }
    }

    @Test
    fun `IN_INPUT yaw follows the movement correction`() {
        assertEquals(0f, inInputMovementYaw(0f, 90f, MovementCorrection.SILENT), "SILENT keys are raw, camera yaw")
        assertEquals(90f, inInputMovementYaw(0f, 90f, MovementCorrection.STRICT))
        assertEquals(90f, inInputMovementYaw(0f, 90f, MovementCorrection.CHANGE_LOOK))
        assertEquals(0f, inInputMovementYaw(0f, 90f, MovementCorrection.OFF))
        assertEquals(0f, inInputMovementYaw(0f, 90f, null))
        assertEquals(0f, inInputMovementYaw(0f, Float.NaN, MovementCorrection.STRICT))
    }

    @Test
    fun `ballistic trajectories keep the start eye height`() = fixture {
        val state = PlayerPhysicsSnapshot(x = 0.5f, y = 70f, z = 0.5f, onGround = false, eyeHeight = 1.74f)
        world.entities[9] = EntityObservation(
            StartState(state, 0.5, 70.0, 0.5, 9), Vec3(0.5, 70.0, 0.5), null, EntityModel.BALLISTIC, null, ITEM_BALLISTIC,
        )
        val short = engine.entity(9, 20)
        val long = engine.entity(9, 40)
        for (t in listOf(short, long)) {
            assertEquals(TrajectorySource.NATIVE, t.source)
            for (i in 0..t.ticks) assertEquals(1.74f, t.eyeHeight(i), "eye height at tick $i of ${t.ticks}")
            assertEquals(t.posAt(5.0).y + 1.74, t.eyeAt(5.0).y, 1e-4)
            assertEquals(t.posAt(0.5).y + 1.74, t.eyeAt(0.5).y, 1e-4)
            val box = t.boxAt(5.0)
            assertEquals(1.8, box.maxY - box.minY, 1e-6)
        }
    }

    @Test
    fun `stored velocity conversion matches the native bridge`() {
        val delta = PlayerPhysicsSnapshot(x = 0f, y = 0f, z = 0f, vx = 0.2f, vy = 0.1f, vz = -0.1f, onGround = true)
        val ground = delta.withStoredVelocity(slipperiness = 0.6f)
        assertEquals(0.2f * 0.6f * 0.91f, ground.vx, 1e-6f)
        assertEquals(-0.1f * 0.6f * 0.91f, ground.vz, 1e-6f)
        assertEquals((0.1f - 0.08f) * 0.98f, ground.vy, 1e-6f)

        val ice = delta.withStoredVelocity(slipperiness = 0.98f)
        assertEquals(0.2f * 0.98f * 0.91f, ice.vx, 1e-6f)

        val noFriction = delta.withStoredVelocity(slipperiness = 0f)
        assertEquals(ground.vx, noFriction.vx, 1e-6f, "unset slipperiness defaults to 0.6")

        val air = delta.copy(onGround = false).withStoredVelocity(slipperiness = 0.6f)
        assertEquals(0.2f * 0.91f, air.vx, 1e-6f)
        assertEquals(-0.1f * 0.91f, air.vz, 1e-6f)
        assertEquals((0.1f - 0.08f) * 0.98f, air.vy, 1e-6f)
    }
}
