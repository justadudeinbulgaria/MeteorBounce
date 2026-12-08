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


package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SmartGateTest {

    private val on = GateInput(
        master = true, switchOn = true, allowUnsafe = false, paused = false,
        activity = Activity.MINING, danger = Danger.NONE,
    )

    @Test
    fun `master off or switch off is OFF`() {
        assertEquals(FeatureState.OFF, SmartGate.decide(SmartFeature.AUTO_TOOL, on.copy(master = false)))
        assertEquals(FeatureState.OFF, SmartGate.decide(SmartFeature.AUTO_TOOL, on.copy(switchOn = false)))
    }

    @Test
    fun `a matching situation is ACTIVE and any other is WAITING`() {
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.AUTO_TOOL, on))
        assertEquals(FeatureState.WAITING, SmartGate.decide(SmartFeature.AUTO_TOOL, on.copy(activity = Activity.IDLE)))
    }

    @Test
    fun `unsafe features need AllowUnsafe whatever the risk kind`() {
        val idle = on.copy(activity = Activity.IDLE)
        assertEquals(FeatureState.BLOCKED_UNSAFE, SmartGate.decide(SmartFeature.AUTO_FISH, idle))
        assertEquals(FeatureState.BLOCKED_UNSAFE, SmartGate.decide(SmartFeature.SMART_TRAVEL, idle))
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.AUTO_FISH, idle.copy(allowUnsafe = true)))
    }

    @Test
    fun `pause refuses actions but not alerts or visuals`() {
        val paused = on.copy(paused = true)
        assertEquals(FeatureState.PAUSED, SmartGate.decide(SmartFeature.AUTO_TOOL, paused))
        assertFalse(SmartGate.decide(SmartFeature.AUTO_TOOL, paused).canAct)
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.DANGER_ALERTS, paused))
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.SMART_VISUALS, paused))
    }

    @Test
    fun `blocked by unsafe is reported before paused`() {
        assertEquals(
            FeatureState.BLOCKED_UNSAFE,
            SmartGate.decide(SmartFeature.AUTO_FISH, on.copy(paused = true, activity = Activity.IDLE)),
        )
    }

    @Test
    fun `danger and pathing satisfy a situation`() {
        val combat = on.copy(activity = Activity.COMBAT)
        assertEquals(
            FeatureState.WAITING,
            SmartGate.decide(SmartFeature.TOTEM_ON_DANGER, combat.copy(danger = Danger.ELEVATED)),
        )
        assertEquals(
            FeatureState.ACTIVE,
            SmartGate.decide(SmartFeature.TOTEM_ON_DANGER, combat.copy(danger = Danger.CRITICAL)),
        )
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.HOLE_ALERT, on.copy(danger = Danger.ELEVATED)))
        assertEquals(FeatureState.WAITING, SmartGate.decide(SmartFeature.AUTO_TOOL, combat))
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.AUTO_TOOL, combat.copy(pathing = true)))
    }

    @Test
    fun `ledge protection stays on in combat`() {
        val combat = on.copy(activity = Activity.COMBAT)
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.SAFE_WALK, combat))
        assertEquals(FeatureState.ACTIVE, SmartGate.decide(SmartFeature.SAFE_WALK, combat.copy(danger = Danger.CRITICAL)))
        assertEquals(FeatureState.WAITING, SmartGate.decide(SmartFeature.SAFE_WALK, on.copy(activity = Activity.FLIGHT)))
    }

    @Test
    fun `the registry holds the thirteen spec features with unique ids`() {
        assertEquals(13, SmartFeature.entries.size)
        assertEquals(13, SmartFeature.entries.map { it.id }.toSet().size)
        assertEquals(SmartFeature.FAST_PLACE, SmartFeature.byId("fastPlace"))
        assertEquals(SmartFeature.SURVIVAL_SUPERVISOR, SmartFeature.byId("survivalSupervisor"))
        assertNull(SmartFeature.byId("nope"))
        assertEquals(
            setOf(
                SmartFeature.AUTO_FISH, SmartFeature.SMART_TRAVEL, SmartFeature.LAVA_WALK_LINK,
                SmartFeature.NO_FALL_LINK,
            ),
            SmartFeature.entries.filter { it.risk.unsafe }.toSet(),
        )
        assertEquals("Mining, Building, Pathing", SmartFeature.AUTO_TOOL.situation.label)
        assertEquals("Any", SmartFeature.DANGER_ALERTS.situation.label)
        assertEquals("danger critical", SmartFeature.TOTEM_ON_DANGER.situation.label)
        assertEquals("Combat, danger elevated+", SmartFeature.HOLE_ALERT.situation.label)
    }
}
