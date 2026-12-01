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
import net.ccbluex.liquidbounce.frankenstein.tungsten.MutatorVerdictCache
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Regression tests for the fall damage, batch validation, off-thread and gate fixes. */
class PredictionFallbackTest {

    private fun Fixture.fallOnto(surface: LandingSurface, height: Float, sneak: Boolean = false): Landing {
        world.surface = surface
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f + height, z = 0.5f, onGround = false)
        return engine.landing(StartRef.Snapshot(start, 0), ControlPlan.Constant(neutral.copy(sneak = sneak)), 80)
    }

    @Test
    fun `fall damage is vanilla floor of the distance past the safe fall`() = fixture {
        assertEquals(7.0, fallOnto(LandingSurface.SOLID, 10f).expectedFallDamage, "10 m onto stone")
        assertEquals(0.0, fallOnto(LandingSurface.SOLID, 3.5f).expectedFallDamage, "3.5 m: floor(0.5) = 0")
        assertEquals(1.0, fallOnto(LandingSurface.SOLID, 4.5f).expectedFallDamage, "4.5 m: floor(1.5) = 1")
        assertEquals(1.0, fallOnto(LandingSurface.HAY, 10f).expectedFallDamage, "hay: floor(7 * 0.2) = 1")
        assertEquals(1.0, fallOnto(LandingSurface.HONEY, 10f).expectedFallDamage, "honey: floor(7 * 0.2) = 1")
        assertEquals(2.0, fallOnto(LandingSurface.BED, 10f).expectedFallDamage, "bed halves the distance: floor(5 - 3) = 2")
        assertEquals(0.0, fallOnto(LandingSurface.BED, 6f).expectedFallDamage, "bed: floor(3 - 3) = 0")
    }

    @Test
    fun `fall damage tolerates float32 fall distance error`() {
        // A 20 m drop accumulated in float32 at y ~ 300 lands a few ulps short of 20.0
        assertEquals(17.0, TrajectorySummaries.fallDamage(19.99998, 1.0, -1), "float error must not drop a point")
        assertEquals(16.0, TrajectorySummaries.fallDamage(19.99, 1.0, -1), "a real centimetre short still floors")
    }

    @Test
    fun `slime cancels fall damage unless the player sneaks`() = fixture {
        val bouncing = fallOnto(LandingSurface.SLIME, 10f)
        assertEquals(LandingKind.SLIME, bouncing.kind)
        assertEquals(0.0, bouncing.expectedFallDamage)
        assertEquals(7.0, fallOnto(LandingSurface.SLIME, 10f, sneak = true).expectedFallDamage, "sneaking suppresses the bounce")
    }

    @Test
    fun `the supporting column is found under the whole footprint`() {
        val solid = setOf(1 to 0)
        // Centre column (0, 0) is air; the footprint 0.65..1.25 reaches the block at x = 1.
        assertEquals(1 to 0, supportingColumn(0.95, 0.5, 0.3) { x, z -> (x to z) in solid })
        assertEquals(0 to 0, supportingColumn(0.95, 0.5, 0.3) { _, _ -> true }, "the centre column wins when solid")
        assertNull(supportingColumn(0.5, 0.5, 0.3) { x, z -> (x to z) in solid }, "the footprint misses x = 1")
        val corner = setOf(-1 to -1, 1 to 0)
        assertEquals(1 to 0, supportingColumn(0.8, 0.4, 0.3) { x, z -> (x to z) in corner }, "nearest to the centre")
    }

    @Test
    fun `a zero-size entity resolves to LINEAR`() {
        assertEquals(EntityModel.LINEAR, autoModelOf(false, false, 0f, 0f), "display / marker entities")
        assertEquals(EntityModel.LINEAR, autoModelOf(true, false, 0.25f, 0f))
        assertEquals(EntityModel.BALLISTIC, autoModelOf(true, true, 0.25f, 0.25f))
        assertEquals(EntityModel.BALLISTIC, autoModelOf(false, false, 0.6f, 1.8f))
        assertEquals(EntityModel.LINEAR, autoModelOf(false, true, 0.6f, 1.8f))
    }

    @Test
    fun `an invalid job falls back alone instead of poisoning the batch`() = fixture {
        world.addPlayer(5, groundState)
        world.addPlayer(6, groundState.copy(z = 6f))
        val air = PlayerPhysicsSnapshot(x = 0.5f, y = 70f, z = 0.5f, onGround = false)
        world.entities[9] = EntityObservation(
            StartState(air, 0.5, 70.0, 0.5, 9), Vec3(0.5, 70.0, 0.5), null, EntityModel.BALLISTIC, null,
            BallisticAbi(0.04f, 0.98f, 0.6f, 0f, 0f),
        )
        val all = engine.entities(intArrayOf(5, 9, 6), 20)
        assertEquals(TrajectorySource.NATIVE, all[0].source, "player 5")
        assertEquals(TrajectorySource.NATIVE, all[2].source, "player 6")
        assertTrue(all[1].source != TrajectorySource.NATIVE)
        assertEquals(1, stats.nativeCalls)
    }

    @Test
    fun `off-thread queries read only what the game thread published`() = fixture {
        val walking = groundState.copy(x = 4.5f)
        world.entities[9] = EntityObservation(
            StartState(walking, 4.5, 64.0, 0.5, 9), Vec3(4.25, 64.0, 0.5), null, EntityModel.LINEAR, null, ITEM_BALLISTIC,
        )
        engine.local(PredictionPhase.PRE_TICK, 20)
        val linear = engine.entity(9, 20)
        // Off-thread readers are served from the published snapshot of the declared interest set (spec §5.4).
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Entity(9), 20))
        engine.publishSnapshot()
        world.localState = groundState.copy(x = 2.5f)
        epochs.bumpTick(1L)
        engine.publishPositions()
        val calls = stats.nativeCalls
        world.gameThread = false

        val mob = engine.entity(9, 19) // the shifted 20-tick entry holds 19 ticks
        assertEquals(TrajectorySource.STALE_SHIFTED, mob.source, "a walking mob is servable off-thread")
        assertEquals(linear.pos(2), mob.pos(1))

        epochs.bumpSubject(Subject.Local)
        val local = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.CONSTANT, local.source)
        assertEquals(2.5, local.startX, 1e-6, "the position published at the epoch bump")

        val unknown = engine.entity(404, 20)
        assertEquals(TrajectorySource.CONSTANT, unknown.source)
        assertEquals("off-thread-unknown", unknown.fallbackReason)

        assertEquals(LandingKind.NONE, engine.landing(StartRef.Local(PredictionPhase.PRE_TICK), ControlPlan.Observed, 20).kind)
        engine.candidates(StartRef.Local(PredictionPhase.PRE_TICK), listOf(ControlPlan.Constant(sprint)), 10)
        engine.ensemble(9, 20, 6)
        engine.entities(intArrayOf(9, 404), 20)
        assertEquals(calls, stats.nativeCalls, "nothing simulated off-thread")
    }

    @Test
    fun `excusing LiquidBounce Step does not excuse other Step modules`() {
        val gate = NativeSimulationGate
        val excused = mergeProviderResults(listOf("Step" to SimOverrides(stepHeight = 1f))).excused
        assertTrue(
            gate.hasLocalPhysicsMutator(false, setOf("Step", "Step - Meteor"), false, false, excused = excused),
            "Meteor's Step is not modelled",
        )
        assertTrue(gate.hasLocalPhysicsMutator(false, setOf("Step", "Step - Meteor"), false, false, excused = setOf("Step")))
        assertTrue(gate.hasLocalPhysicsMutator(false, setOf("Step - Wurst"), false, false, excused = setOf("Step")))
        assertFalse(gate.hasLocalPhysicsMutator(false, setOf("Step"), false, false, excused = setOf("Step")))
    }

    @Test
    fun `the mutator verdict is recomputed after a module toggle within the tick`() {
        val cache = MutatorVerdictCache()
        var computed = 0
        fun verdict(tick: Int, generation: Long, excused: Set<String> = emptySet()) =
            cache.get(tick, generation, excused) { computed++; generation > 0 }
        assertFalse(verdict(10, 0L))
        assertFalse(verdict(10, 0L))
        assertEquals(1, computed, "same tick, generation and excused set is cached")
        assertTrue(verdict(10, 1L), "a toggle mid-tick bumps the generation")
        assertEquals(2, computed)
        verdict(10, 1L, setOf("Step"))
        assertEquals(3, computed, "another excused set is another verdict")
        verdict(11, 1L)
        assertEquals(4, computed)
    }
}
