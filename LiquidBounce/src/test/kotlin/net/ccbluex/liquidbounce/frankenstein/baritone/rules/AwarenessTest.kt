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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwarenessTest {

    private val none = ActiveModules(
        noFall = false, waterWalk = false, lavaWalk = false, safeWalk = false,
        step = false, autoTool = false, fastBreak = false,
    )
    private val overworld = Situation("minecraft:overworld", highDanger = false, lowTps = false)

    private fun settings(adjustments: List<Adjustment>) = adjustments.associate { it.setting to it.value }

    @Test
    fun `NoFall raises the fall height with the Planning level`() {
        val at3 = settings(Awareness.adjustments(none.copy(noFall = true), overworld, Planning.params(3), Awareness.LINKS))
        assertEquals("20", at3["maxFallHeightNoWater"])
        assertEquals("false", at3["allowWaterBucketFall"])
        val at1 = settings(Awareness.adjustments(none.copy(noFall = true), overworld, Planning.params(1), Awareness.LINKS))
        assertEquals("8", at1["maxFallHeightNoWater"])
    }

    @Test
    fun `a disabled link adjusts nothing`() {
        val adjustments = Awareness.adjustments(none.copy(noFall = true), overworld, Planning.params(3), Awareness.LINKS - "noFall")
        assertTrue(adjustments.none { it.setting == "maxFallHeightNoWater" })
    }

    @Test
    fun `each module maps to its Baritone setting`() {
        val all = ActiveModules(true, true, true, true, true, true, true)
        val s = settings(Awareness.adjustments(all, overworld, Planning.params(3), Awareness.LINKS))
        assertEquals("true", s["assumeWalkOnWater"])
        assertEquals("true", s["assumeWalkOnLava"])
        assertEquals("true", s["assumeSafeWalk"])
        assertEquals("true", s["assumeStep"])
        assertEquals("false", s["autoTool"])
        assertEquals("0.5", s["blockBreakAdditionalPenalty"])
        val waterOnly = settings(Awareness.adjustments(none.copy(waterWalk = true), overworld, Planning.params(3), Awareness.LINKS))
        assertFalse("assumeWalkOnLava" in waterOnly)
    }

    @Test
    fun `the Nether allows no bucket falls and high danger no parkour`() {
        val nether = settings(Awareness.adjustments(none, overworld.copy(dimension = "minecraft:the_nether"), Planning.params(3), Awareness.LINKS))
        assertEquals("false", nether["allowWaterBucketFall"])
        assertTrue(Awareness.adjustments(none, overworld, Planning.params(3), Awareness.LINKS).isEmpty())
        val danger = settings(Awareness.adjustments(none, overworld.copy(highDanger = true), Planning.params(3), Awareness.LINKS))
        assertEquals("false", danger["allowParkour"])
    }

    @Test
    fun `a setting set by two links is listed once with both reasons`() {
        val adjustments = Awareness.adjustments(none.copy(noFall = true), overworld.copy(dimension = "minecraft:the_nether"),
            Planning.params(3), Awareness.LINKS)
        val bucket = adjustments.filter { it.setting == "allowWaterBucketFall" }
        assertEquals(1, bucket.size)
        assertTrue("NoFall" in bucket[0].because && "Nether" in bucket[0].because, bucket[0].because)
    }

    @Test
    fun `situations make lava costlier in the Nether and players wider in danger`() {
        val rules = Profiles.ANARCHY.rules
        val nether = Awareness.situationRules(rules, overworld.copy(dimension = "minecraft:the_nether"), Awareness.LINKS)
        val lava = { r: RuleSet -> r.blocks.keepAway.first { "lava" in it.block } }
        assertEquals(lava(rules).cost * 2, lava(nether).cost, 1e-9)
        val danger = Awareness.situationRules(rules, overworld.copy(highDanger = true), Awareness.LINKS)
        assertEquals((rules.players.radius * 3 + 1) / 2, danger.players.radius)
        assertEquals(rules, Awareness.situationRules(rules, overworld, Awareness.LINKS))
        assertEquals(rules, Awareness.situationRules(rules, overworld.copy(highDanger = true), Awareness.LINKS - "danger"))
    }

    @Test
    fun `removing a link keeps a value the user changed by hand`() {
        val layer = Awareness.adjustments(none.copy(noFall = true), overworld, Planning.params(3), Awareness.LINKS)
            .associate { a -> a.setting to { _: String -> a.value } }
        val baritone = mutableMapOf("maxFallHeightNoWater" to "3", "allowWaterBucketFall" to "true")
        val on = Overrides.reconcile(layer, baritone::get, Overrides.State.EMPTY)
        baritone.putAll(on.writes)
        baritone["maxFallHeightNoWater"] = "12"
        val off = Overrides.reconcile(emptyMap(), baritone::get, on.state)
        assertFalse("maxFallHeightNoWater" in off.writes)
        assertEquals("true", off.writes["allowWaterBucketFall"])
    }

    @Test
    fun `Auto load turns High load on after 10 s below 15 TPS and off after 10 s at 18`() {
        val auto = AutoLoad()
        assertFalse(auto.update(12.0, 0))
        assertFalse(auto.update(12.0, 9_000))
        assertTrue(auto.update(12.0, 10_000))
        assertTrue(auto.update(16.0, 11_000))
        assertTrue(auto.update(19.0, 12_000))
        assertTrue(auto.update(null, 15_000))
        assertTrue(auto.update(19.0, 21_000))
        assertFalse(auto.update(19.0, 22_000))
        assertFalse(auto.update(14.0, 23_000))
        assertFalse(auto.update(16.0, 30_000))
        assertFalse(auto.update(14.0, 39_000))
    }

    @Test
    fun `missing throwaway blocks disables allowPlace when throwaway link is on`() {
        val dry = settings(Awareness.adjustments(none.copy(hasThrowaway = false), overworld, Planning.params(3), Awareness.LINKS))
        assertEquals("false", dry["allowPlace"])
        val stocked = settings(Awareness.adjustments(none.copy(hasThrowaway = true), overworld, Planning.params(3), Awareness.LINKS))
        assertFalse("allowPlace" in stocked)
        val linkOff = settings(Awareness.adjustments(none.copy(hasThrowaway = false), overworld, Planning.params(3), Awareness.LINKS - "throwaway"))
        assertFalse("allowPlace" in linkOff)
    }

    @Test
    fun `suppressing risky links immediately refreshes awareness layer without waiting for next sample tick`() {
        val baritone = mutableMapOf(
            "assumeStep" to "false",
            "assumeWalkOnWater" to "false",
            "maxFallHeightNoWater" to "3",
            "allowWaterBucketFall" to "true",
        )
        var overrideState = Overrides.State.EMPTY
        val layerState = AwarenessLayerState { adjustments ->
            val layer = adjustments.associate { a -> a.setting to { _: String -> a.value } }
            val res = Overrides.reconcile(layer, baritone::get, overrideState)
            baritone.putAll(res.writes)
            overrideState = res.state
        }

        layerState.updateSample(
            none.copy(noFall = true, step = true, waterWalk = true),
            overworld,
            Planning.params(3),
        )
        assertEquals("true", baritone["assumeStep"])
        assertEquals("true", baritone["assumeWalkOnWater"])
        assertEquals("20", baritone["maxFallHeightNoWater"])

        // Lagback suppression arrives mid-tick between 10-tick awareness polls
        layerState.updateSuppressedLinks(setOf("step", "waterWalk"))
        assertEquals("false", baritone["assumeStep"])
        assertEquals("false", baritone["assumeWalkOnWater"])
        assertEquals("20", baritone["maxFallHeightNoWater"])

        // Suppression expiry restores risky links immediately
        layerState.updateSuppressedLinks(emptySet())
        assertEquals("true", baritone["assumeStep"])
        assertEquals("true", baritone["assumeWalkOnWater"])
    }

    @Test
    fun `a refused link is sampled as off and leaves the others alone`() {
        val all = ActiveModules(true, true, true, true, true, true, true)
        val refused = settings(
            Awareness.adjustments(all.gated(noFall = false, lavaWalk = false), overworld, Planning.params(3), Awareness.LINKS)
        )
        assertFalse("maxFallHeightNoWater" in refused)
        assertFalse("assumeWalkOnLava" in refused)
        assertEquals("true", refused["assumeWalkOnWater"])
        assertEquals(all, all.gated(noFall = true, lavaWalk = true))
        assertEquals(none, none.gated(noFall = true, lavaWalk = true))
        // Each link is refused on its own
        assertEquals(all.copy(noFall = false), all.gated(noFall = false, lavaWalk = true))
        assertEquals(all.copy(lavaWalk = false), all.gated(noFall = true, lavaWalk = false))
    }

    @Test
    fun `AwarenessService suspends airborne modules mid-air for ElytraPilot and works without Baritone`() {
        // Without Baritone active, ElytraPilot or Tungsten still activates module suspension
        assertTrue(
            AwarenessService.shouldSuspendModules(
                pauseModulesLinkOn = true,
                baritoneActive = false,
                rawProcess = BaritoneProcess.IDLE,
                elytraPilotActive = true,
                tungstenActive = false,
            ),
        )
        assertTrue(
            AwarenessService.shouldSuspendModules(
                pauseModulesLinkOn = true,
                baritoneActive = false,
                rawProcess = BaritoneProcess.IDLE,
                elytraPilotActive = false,
                tungstenActive = true,
            ),
        )
        assertFalse(
            AwarenessService.shouldSuspendModules(
                pauseModulesLinkOn = true,
                baritoneActive = true,
                rawProcess = BaritoneProcess.ELYTRA,
                elytraPilotActive = false,
                tungstenActive = false,
            ),
        )

        // ElytraFly / Fly suspended mid-air ONLY when ElytraPilot is active; ground modules suspended anytime
        assertFalse(AwarenessService.canSuspendModuleNow("ElytraFly", onGround = false, elytraPilotActive = false))
        assertFalse(AwarenessService.canSuspendModuleNow("Fly", onGround = false, elytraPilotActive = false))
        assertTrue(AwarenessService.canSuspendModuleNow("ElytraFly", onGround = false, elytraPilotActive = true))
        assertTrue(AwarenessService.canSuspendModuleNow("Fly", onGround = false, elytraPilotActive = true))
        assertTrue(AwarenessService.canSuspendModuleNow("ElytraFly", onGround = true, elytraPilotActive = false))
        assertTrue(AwarenessService.canSuspendModuleNow("Scaffold", onGround = false, elytraPilotActive = false))
    }
}
