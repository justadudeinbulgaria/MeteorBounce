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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.FORBID
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Severity
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneSource
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DangerZoneSelectionTest {

    private val overworld = "minecraft:overworld"

    private fun box(id: String, x: Int, mode: ZoneMode, source: ZoneSource = ZoneSource.USER) =
        Zone.box(id, id, overworld, x, 60, -4, x + 2, 66, 4, mode, cost = 20.0, source = source)

    @Test
    fun `evaluated drop boxes do not crowd other zones out of the cap, nor the other way round`() {
        val drops = (0 until 300).map { box("eval-DROP@run:$it,64,0", 2 + it % 20, ZoneMode.AVOID, ZoneSource.EVALUATED) }
        val lava = (0 until 5).map { box("eval-LAVA@$it,8,0", 80 + it * 4, ZoneMode.AVOID, ZoneSource.EVALUATED) }
        val picked = DangerZoneSelection.select(drops + lava, overworld, 0, 64, 0, 128)
        assertEquals(128, picked.size)
        assertEquals(5, picked.count { it.id.startsWith("eval-LAVA") })

        // Many of both: half each
        val users = (0 until 300).map { box("user$it", 100 + it * 4, ZoneMode.AVOID) }
        val both = DangerZoneSelection.select(drops + users, overworld, 0, 64, 0, 128)
        assertEquals(64, both.count { it.id.startsWith("eval-DROP") })
        assertEquals(64, both.count { it.id.startsWith("user") })
        // Drops alone fill the cap; a kept drop is the user's zone
        assertEquals(128, DangerZoneSelection.select(drops, overworld, 0, 64, 0, 128).size)
    }

    @Test
    fun `select keeps enabled zones in the dimension, forbidden first`() {
        val evaluated = box("lava", 10, ZoneMode.FORBID, ZoneSource.EVALUATED)
        val user = box("user", 30, ZoneMode.AVOID)
        val nether = user.copy(id = "nether", dimension = "minecraft:the_nether")
        val off = user.copy(id = "off", enabled = false)
        val picked = DangerZoneSelection.select(listOf(user, evaluated, nether, off), overworld, 0, 64, 0, 128)
        assertEquals(listOf("lava", "user"), picked.map { it.id })
    }

    @Test
    fun `past the cap, forbidden and nearby zones are kept first`() {
        val far = (0 until 200).map { box("avoid$it", 1000 + it * 4, ZoneMode.AVOID) }
        val nearAvoid = box("nearAvoid", 4, ZoneMode.AVOID)
        val farForbid = box("farForbid", 5000, ZoneMode.FORBID, ZoneSource.EVALUATED)
        val nearForbid = box("nearForbid", 20, ZoneMode.FORBID, ZoneSource.EVALUATED)
        val picked = DangerZoneSelection.select(far + nearAvoid + farForbid + nearForbid, overworld, 0, 64, 0, 128)
        assertEquals(128, picked.size)
        assertEquals(listOf("nearForbid", "farForbid", "nearAvoid"), picked.take(3).map { it.id })
        assertTrue(picked.none { it.id == "avoid199" })
    }

    @Test
    fun `standing inside a forbidden zone softens it to medium so the start is not stuck`() {
        val zone = box("lava", -1, ZoneMode.FORBID, ZoneSource.EVALUATED)
        assertEquals(Severity.MEDIUM.cost, DangerZoneSelection.nativeFactor(zone, 0, 64, 0))
        assertEquals(FORBID, DangerZoneSelection.nativeFactor(zone, 50, 64, 0))
        assertEquals(20.0, DangerZoneSelection.nativeFactor(box("a", 10, ZoneMode.AVOID), 0, 64, 0))
    }

    @Test
    fun `a sphere reaches native as its centre and radius, a box as its corners`() {
        val sphere = Zone.sphere("s", "s", overworld, 100, 64, -20, 5, ZoneMode.AVOID, cost = 20.0)
        assertEquals(listOf(100, 64, -20, 5, 69, -15), DangerZoneSelection.nativeBounds(sphere).toList())
        val cube = box("b", 10, ZoneMode.AVOID)
        assertEquals(listOf(10, 60, -4, 12, 66, 4), DangerZoneSelection.nativeBounds(cube).toList())
    }

    @Test
    fun `an avoid zone the route itself crosses costs nothing, so the controller does not stop before it`() {
        val avoid = box("drop", 10, ZoneMode.AVOID, ZoneSource.EVALUATED)
        val through = listOf(BlockPos(8, 64, 0), BlockPos(11, 64, 0))
        val past = listOf(BlockPos(8, 64, 0), BlockPos(8, 64, 9))
        assertEquals(1.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, through))
        assertEquals(20.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, past))
        assertEquals(20.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, emptyList()))
        assertEquals(1.0, DangerZoneSelection.nativeFactor(avoid, 11, 64, 0, through))
        val sphere = Zone.sphere("s", "s", overworld, 100, 64, 0, 2, ZoneMode.AVOID, cost = 25.0)
        assertEquals(1.0, DangerZoneSelection.nativeFactor(sphere, 0, 64, 0, listOf(BlockPos(101, 64, 0))))
        assertEquals(25.0, DangerZoneSelection.nativeFactor(sphere, 0, 64, 0, listOf(BlockPos(102, 66, 2))))
    }

    @Test
    fun `a forbidden zone stays forbidden whatever the route`() {
        val lava = box("lava", 10, ZoneMode.FORBID, ZoneSource.EVALUATED)
        val through = listOf(BlockPos(11, 64, 0))
        assertEquals(FORBID, DangerZoneSelection.nativeFactor(lava, 0, 64, 0, through))
        assertEquals(Severity.MEDIUM.cost, DangerZoneSelection.nativeFactor(lava, 11, 64, 0, through))
    }

    private fun planAlongX(xs: IntRange) = MacroPlanData(
        xs.map { PlannedMacroWaypoint(it, 64, 0, MacroMoveType.TRAVERSE, false, emptyList(), null, it.toFloat()) },
        10, 1f, 1f, reachedGoal = true, isPartial = false,
    )

    @Test
    fun `the controller's route is the next waypoints of the plan, from the current one on`() {
        val plan = planAlongX(0..40)
        val route = DangerZoneSelection.controllerRoute(plan, 5, 24, ownsGround = true)
        assertEquals(24, route.size)
        assertEquals(BlockPos(5, 64, 0), route.first())
        assertEquals(BlockPos(28, 64, 0), route.last())
        assertEquals(listOf(BlockPos(40, 64, 0)), DangerZoneSelection.controllerRoute(plan, 99, 24, ownsGround = true))
        assertTrue(DangerZoneSelection.controllerRoute(null, 0, 24, ownsGround = true).isEmpty())
        assertTrue(DangerZoneSelection.controllerRoute(planAlongX(IntRange.EMPTY), 0, 24, ownsGround = true).isEmpty())
    }

    @Test
    fun `a stale ground plan softens nothing while a boat or elytra leg has the movement`() {
        val avoid = box("drop", 10, ZoneMode.AVOID, ZoneSource.EVALUATED)
        val stale = planAlongX(0..40)
        val flying = DangerZoneSelection.controllerRoute(stale, 5, 24, ownsGround = false)
        assertTrue(flying.isEmpty())
        assertEquals(20.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, flying))
        val walking = DangerZoneSelection.controllerRoute(stale, 5, 24, ownsGround = true)
        assertEquals(1.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, walking))
    }

    private fun sequence(computed: MacroPlanData?, adopts: Boolean): Pair<List<String>, MacroPlanData?> {
        val calls = mutableListOf<String>()
        val result = GroundPlanPolicy.planThenRestore(
            syncPlannerView = { calls += "planner view" },
            plan = { calls += "plan"; computed },
            adopt = { calls += "adopt"; adopts },
            syncControllerView = { calls += "controller view" },
        )
        return calls to result
    }

    @Test
    fun `a plan is made on the planner's view and the controller's view is back before the step, adopted or not`() {
        val order = listOf("planner view", "plan", "adopt", "controller view")
        val computed = planAlongX(0..5)
        assertEquals(order to computed, sequence(computed, adopts = true))
        assertEquals(order to null, sequence(computed, adopts = false))
        assertEquals(order to null, sequence(null, adopts = false))
        // The planner's view is the one without a route: a zone the old plan crosses keeps its full cost
        val avoid = box("drop", 10, ZoneMode.AVOID, ZoneSource.EVALUATED)
        assertEquals(20.0, DangerZoneSelection.nativeFactor(avoid, 0, 64, 0, DangerZoneSelection.PLANNER_ROUTE))
    }

    @Test
    fun `a planner call that throws still leaves the controller's view behind`() {
        val calls = mutableListOf<String>()
        val thrown = runCatching {
            GroundPlanPolicy.planThenRestore<MacroPlanData>(
                syncPlannerView = { calls += "planner view" },
                plan = { error("native") },
                adopt = { calls += "adopt"; true },
                syncControllerView = { calls += "controller view" },
            )
        }
        assertTrue(thrown.isFailure)
        assertEquals(listOf("planner view", "controller view"), calls)
    }
}
