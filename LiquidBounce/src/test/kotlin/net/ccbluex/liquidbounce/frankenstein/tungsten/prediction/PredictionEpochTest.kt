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

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PredictionEpochTest {

    @Test
    fun `epoch is monotonic even with equal gameTime`() {
        val e = EpochState()
        e.bumpTick(gameTime = 500L)
        val first = e.epoch
        e.bumpTick(gameTime = 500L)
        assertTrue(e.epoch > first)
        assertEquals(500L, e.lastGameTime)
    }

    @Test
    fun `world change invalidates every entry`() {
        val e = EpochState()
        val g = e.globalGeneration
        e.bumpGlobal()
        assertTrue(e.globalGeneration > g)
    }

    @Test
    fun `module toggle bumps global generation`() {
        val g = PredictionEpoch.globalGeneration
        EventManager.callEvent(ModuleToggleEvent("PredictionEpochTest", hidden = true, enabled = true))
        assertTrue(PredictionEpoch.globalGeneration > g)
    }

    @Test
    fun `local velocity packet bumps only Local`() {
        val e = EpochState()
        val local = e.subjectGeneration(Subject.Local)
        val other = e.subjectGeneration(Subject.Entity(42))
        e.onVelocityPacket(entityId = 7, localId = 7)
        assertTrue(e.subjectGeneration(Subject.Local) > local)
        assertEquals(other, e.subjectGeneration(Subject.Entity(42)))
        e.onVelocityPacket(entityId = 42, localId = 7)
        assertTrue(e.subjectGeneration(Subject.Entity(42)) > other)
    }

    @Test
    fun `entity removal bumps that entity only`() {
        val e = EpochState()
        val a = e.subjectGeneration(Subject.Entity(1))
        val b = e.subjectGeneration(Subject.Entity(2))
        e.bumpSubject(Subject.Entity(1))
        assertTrue(e.subjectGeneration(Subject.Entity(1)) > a)
        assertEquals(b, e.subjectGeneration(Subject.Entity(2)))
    }

    @Test
    fun `plan hash stable and distinct`() {
        val walk = NativeControlInput(1, 0, false, false, false, false, false, false, 0f, 0f)
        val sprint = walk.copy(sprint = true)
        assertEquals(ControlPlan.Constant(walk).planHash, ControlPlan.Constant(walk.copy()).planHash)
        assertNotEquals(ControlPlan.Constant(walk).planHash, ControlPlan.Constant(sprint).planHash)
        assertNotEquals(ControlPlan.Observed.planHash, ControlPlan.Constant(walk).planHash)
        assertNotEquals(
            ControlPlan.PerTick(arrayOf(walk, sprint)).planHash,
            ControlPlan.PerTick(arrayOf(sprint, walk)).planHash,
        )
        assertEquals(SimOverrides.NONE.ovHash, SimOverrides().ovHash)
        assertNotEquals(SimOverrides.NONE.ovHash, SimOverrides(stepHeight = 1.0f).ovHash)
    }

    @Test
    fun `epoch bump precedes scene upload and final input handler runs last`() {
        assertTrue(PredictionEpoch.EPOCH_PRIORITY > (EventPriorityConvention.FIRST_PRIORITY + 30).toShort())
        assertEquals(EventPriorityConvention.READ_FINAL_STATE, PredictionInputTracker.FINAL_INPUT_PRIORITY)
        assertTrue(PredictionInputTracker.IN_INPUT_PRIORITY == EventPriorityConvention.FIRST_PRIORITY)
    }
}
