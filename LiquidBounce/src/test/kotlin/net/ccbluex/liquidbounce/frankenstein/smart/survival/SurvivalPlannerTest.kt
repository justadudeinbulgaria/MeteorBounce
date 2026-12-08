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
package net.ccbluex.liquidbounce.frankenstein.smart.survival

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Action
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.DeathPredictor
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.DeferredActionTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Fired
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.SelfSnapshot
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.shouldDeferRuleAction
import net.ccbluex.liquidbounce.frankenstein.elytra.shouldPauseForArbiter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("TooManyFunctions")
class SurvivalPlannerTest {

    private val defaultConfig = SurvivalConfig()

    private val fullInventory = SurvivalInventoryState(
        hasTotemInOffhand = false,
        hasTotemInInventory = true,
        elytraEquippedUsable = true,
        hasFireResistancePotionInHotbar = true,
        hasGoldenAppleInHotbar = true,
        hasFoodInHotbar = true,
    )

    private fun testSelfSnapshot(
        health: Float = 20f,
        fallHeight: Int = 0,
        landingFallMultiplier: Double = DeathPredictor.FALL_MULT_DEFAULT,
    ): SelfSnapshot = SelfSnapshot(
        health = health,
        absorption = 0f,
        food = 20,
        totemsHeld = 0,
        totemsInventory = 0,
        autoTotem = false,
        armour = 0f,
        toughness = 0f,
        blastProtection = 0,
        inLava = false,
        onFire = false,
        poison = false,
        wither = false,
        falling = fallHeight > 3,
        fallHeight = fallHeight,
        waterBelow = false,
        noFall = false,
        creativeOrSpectator = false,
        freeSlots = 20,
        heldToolPercent = 100,
        armourPercent = 100,
        dimension = "minecraft:overworld",
        y = 64,
        inCombat = false,
        awayMs = 0L,
        landingFallMultiplier = landingFallMultiplier,
    )

    @Test
    fun `upper priority tiers order totem elytra lava and blast deterministically`() {
        val planner = SurvivalPlanner()
        val creeper = SurvivalBlastThreat(
            distance = 4.0,
            x = 4.0,
            y = 64.0,
            z = 0.0,
            label = "fusing creeper",
            isCreeper = true,
        )
        val allHazards = SurvivalInput(
            tick = 1L,
            vitals = SurvivalVitals(effectiveHealth = 8f, foodLevel = 6, airSupply = 40, isUnderWater = true),
            hazards = SurvivalHazardState(isInLava = true, isInWall = true, fallHeight = 12),
            fall = SurvivalFallState(onGround = false, predictedLethal = true),
            inventory = fullInventory,
            blastThreat = creeper,
            tungstenAvailable = true,
        )

        val p1 = planner.evaluate(allHazards, defaultConfig, nowMs = 1_000L)
        assertEquals(SurvivalAction.ARM_TOTEM, p1.action)
        assertFalse(p1.requiresVehicleDismount)

        val armed = fullInventory.copy(hasTotemInOffhand = true)
        val p2 = planner.evaluate(allHazards.copy(tick = 2L, inventory = armed), defaultConfig, nowMs = 1_050L)
        assertEquals(SurvivalAction.ELYTRA_FALL_DEPLOY, p2.action)
        assertTrue(p2.requiresVehicleDismount)

        val grounded = allHazards.copy(
            tick = 3L,
            hazards = allHazards.hazards.copy(fallHeight = 0),
            fall = SurvivalFallState(onGround = true),
            inventory = armed,
        )
        val p3 = planner.evaluate(grounded, defaultConfig, nowMs = 1_100L)
        assertEquals(SurvivalAction.LAVA_ESCAPE, p3.action)
        assertEquals(SurvivalActionDetail.DRINK_FIRE_RES, p3.detail)
        assertTrue(p3.requiresVehicleDismount)

        val p4 = planner.evaluate(
            grounded.copy(tick = 4L, hazards = grounded.hazards.copy(hasFireResistance = true)),
            defaultConfig,
            nowMs = 1_150L,
        )
        assertEquals(SurvivalAction.BLAST_RETREAT, p4.action)
        assertEquals(SurvivalExecutionMode.TUNGSTEN_DIRECTIVE, p4.mode)
        assertTrue(p4.requiresVehicleDismount)
    }

    @Test
    fun `lower priority tiers order suffocate drown and eat recovery deterministically`() {
        val planner = SurvivalPlanner()
        val armed = fullInventory.copy(hasTotemInOffhand = true)
        val base = SurvivalInput(
            tick = 5L,
            vitals = SurvivalVitals(effectiveHealth = 8f, foodLevel = 6, airSupply = 40, isUnderWater = true),
            hazards = SurvivalHazardState(isInLava = false, isInWall = true),
            fall = SurvivalFallState(onGround = true),
            inventory = armed,
            tungstenAvailable = true,
        )

        val p5 = planner.evaluate(base, defaultConfig, nowMs = 1_200L)
        assertEquals(SurvivalAction.SUFFOCATE_DIG, p5.action)
        assertEquals(SurvivalActionDetail.DIG_SUFFOCATE, p5.detail)
        assertTrue(p5.requiresVehicleDismount)

        val p6 = planner.evaluate(
            base.copy(tick = 6L, hazards = SurvivalHazardState(isInWall = false)),
            defaultConfig,
            nowMs = 1_250L,
        )
        assertEquals(SurvivalAction.DROWN_SURFACE, p6.action)
        assertEquals(SurvivalExecutionMode.TUNGSTEN_DIRECTIVE, p6.mode)
        assertTrue(p6.requiresVehicleDismount)

        val p7 = planner.evaluate(
            base.copy(
                tick = 7L,
                vitals = base.vitals.copy(isUnderWater = false, airSupply = 300),
                hazards = SurvivalHazardState(isInWall = false),
            ),
            defaultConfig,
            nowMs = 1_300L,
        )
        assertEquals(SurvivalAction.EAT_RECOVERY, p7.action)
        assertEquals(SurvivalActionDetail.EAT_GOLDEN_APPLE, p7.detail)
        assertFalse(p7.requiresVehicleDismount)
    }

    @Test
    fun `zero water-bucket clutches exist and lethal falls without elytra escalate to unrecoverable`() {
        assertTrue(SurvivalAction.entries.none { it.name.contains("BUCKET", ignoreCase = true) || it.name.contains("MLG", ignoreCase = true) })
        assertTrue(SurvivalActionDetail.entries.none { it.name.contains("BUCKET", ignoreCase = true) || it.name.contains("MLG", ignoreCase = true) })

        val planner = SurvivalPlanner()
        val fallWithoutElytra = SurvivalInput(
            tick = 1L,
            vitals = SurvivalVitals(effectiveHealth = 14f),
            hazards = SurvivalHazardState(fallHeight = 25, waterBelow = false),
            fall = SurvivalFallState(onGround = false, isFallFlying = false, predictedLethal = true),
            inventory = SurvivalInventoryState(),
        )
        val plan = planner.evaluate(fallWithoutElytra, defaultConfig, nowMs = 1_000L)
        assertNull(plan.action)
        assertEquals(RescueFeasibility.UNRECOVERABLE, plan.feasibility)
        assertFalse(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = plan))

        val fireOnly = SurvivalInput(
            tick = 2L,
            hazards = SurvivalHazardState(isInLava = false, isOnFire = true, hasFireResistance = false),
            inventory = SurvivalInventoryState(hasFireResistancePotionInHotbar = false),
        )
        assertNull(planner.evaluate(fireOnly, defaultConfig, nowMs = 1_050L).action)
    }

    @Test
    fun `tungsten unavailability switches movement rescues seamlessly to direct fallback`() {
        val planner = SurvivalPlanner()

        val lavaPlan = planner.evaluate(
            SurvivalInput(tick = 10L, hazards = SurvivalHazardState(isInLava = true), tungstenAvailable = false),
            defaultConfig,
            nowMs = 1_000L,
        )
        assertEquals(SurvivalAction.LAVA_ESCAPE, lavaPlan.action)
        assertEquals(SurvivalActionDetail.ESCAPE_LAVA_MOVE, lavaPlan.detail)
        assertEquals(SurvivalExecutionMode.DIRECT_FALLBACK, lavaPlan.mode)
        assertTrue(lavaPlan.rescueFeasible)

        val tnt = SurvivalBlastThreat(distance = 5.0, x = 5.0, y = 64.0, z = 0.0, label = "Primed TNT", isCreeper = false)
        val blastPlan = planner.evaluate(
            SurvivalInput(tick = 11L, blastThreat = tnt, tungstenAvailable = false),
            defaultConfig,
            nowMs = 1_050L,
        )
        assertEquals(SurvivalAction.BLAST_RETREAT, blastPlan.action)
        assertEquals(SurvivalExecutionMode.DIRECT_FALLBACK, blastPlan.mode)

        val drownPlan = planner.evaluate(
            SurvivalInput(tick = 12L, vitals = SurvivalVitals(isUnderWater = true, airSupply = 45), tungstenAvailable = false),
            defaultConfig,
            nowMs = 1_100L,
        )
        assertEquals(SurvivalAction.DROWN_SURFACE, drownPlan.action)
        assertEquals(SurvivalExecutionMode.DIRECT_FALLBACK, drownPlan.mode)
    }

    @Test
    fun `hysteresis prevents flicker for blast retreat and drowning`() {
        val planner = SurvivalPlanner()
        val creeperClose = SurvivalBlastThreat(
            distance = 5.2,
            x = 5.2,
            y = 64.0,
            z = 0.0,
            label = "creeper",
            isCreeper = true,
        )

        assertEquals(
            SurvivalAction.BLAST_RETREAT,
            planner.evaluate(SurvivalInput(tick = 1L, blastThreat = creeperClose), defaultConfig, 1_000L).action,
        )
        assertEquals(
            SurvivalAction.BLAST_RETREAT,
            planner.evaluate(SurvivalInput(tick = 2L, blastThreat = creeperClose.copy(distance = 7.0)), defaultConfig, 1_050L).action,
        )
        assertNull(
            planner.evaluate(SurvivalInput(tick = 3L, blastThreat = creeperClose.copy(distance = 8.6)), defaultConfig, 1_100L).action,
        )
        assertEquals(1, planner.rescuesCompleted)

        assertEquals(
            SurvivalAction.DROWN_SURFACE,
            planner.evaluate(SurvivalInput(tick = 10L, vitals = SurvivalVitals(isUnderWater = true, airSupply = 55)), defaultConfig, 2_000L).action,
        )
        assertEquals(
            SurvivalAction.DROWN_SURFACE,
            planner.evaluate(SurvivalInput(tick = 11L, vitals = SurvivalVitals(isUnderWater = true, airSupply = 180)), defaultConfig, 2_050L).action,
        )
        assertNull(
            planner.evaluate(SurvivalInput(tick = 12L, vitals = SurvivalVitals(isUnderWater = true, airSupply = 240)), defaultConfig, 2_100L).action,
        )
        assertEquals(2, planner.rescuesCompleted)
    }

    @Test
    fun `suffocation freezing hysteresis and single golden apple completion prevent flicker and double bites`() {
        val planner = SurvivalPlanner()

        // Powder snow freezing enters >= 0.5, holds at 0.3, exits < 0.2
        assertEquals(
            SurvivalAction.SUFFOCATE_DIG,
            planner.evaluate(SurvivalInput(tick = 1L, hazards = SurvivalHazardState(freezingFraction = 0.52f)), defaultConfig, 1_000L).action,
        )
        assertEquals(
            SurvivalAction.SUFFOCATE_DIG,
            planner.evaluate(SurvivalInput(tick = 2L, hazards = SurvivalHazardState(freezingFraction = 0.30f)), defaultConfig, 1_050L).action,
        )
        assertNull(
            planner.evaluate(SurvivalInput(tick = 3L, hazards = SurvivalHazardState(freezingFraction = 0.15f)), defaultConfig, 1_100L).action,
        )
        assertEquals(1, planner.rescuesCompleted)

        // Single golden apple completion (+4 absorption) resolves and enters cooldown without biting a 2nd apple
        val gappleInv = SurvivalInventoryState(hasGoldenAppleInHotbar = true, hasFoodInHotbar = false)
        assertEquals(
            SurvivalActionDetail.EAT_GOLDEN_APPLE,
            planner.evaluate(
                SurvivalInput(tick = 20L, vitals = SurvivalVitals(effectiveHealth = 8f, foodLevel = 16), inventory = gappleInv),
                defaultConfig,
                2_000L,
            ).detail,
        )
        assertNull(
            planner.evaluate(
                SurvivalInput(tick = 52L, vitals = SurvivalVitals(effectiveHealth = 12f, foodLevel = 20), inventory = gappleInv),
                defaultConfig,
                3_600L,
            ).action,
        )
        assertEquals(2, planner.rescuesCompleted)
    }

    @Test
    fun `watchdog exhaustion stays EXHAUSTED despite lower-priority food and cooldown expiry until hazard clears`() {
        val planner = SurvivalPlanner()
        val stuckInLavaAndHungry = SurvivalInput(
            tick = 100L,
            vitals = SurvivalVitals(effectiveHealth = 11f, foodLevel = 6),
            hazards = SurvivalHazardState(isInLava = true, hasFireResistance = false),
            inventory = SurvivalInventoryState(hasFoodInHotbar = true, hasGoldenAppleInHotbar = true),
            tungstenAvailable = true,
        )

        val startPlan = planner.evaluate(stuckInLavaAndHungry, defaultConfig, nowMs = 1_000L)
        assertEquals(SurvivalAction.LAVA_ESCAPE, startPlan.action)
        assertTrue(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = startPlan))

        // Watchdog triggers at maxDurationTicks: EAT_RECOVERY MUST NOT mask EXHAUSTED!
        val timeoutTick = 100L + SurvivalAction.LAVA_ESCAPE.maxDurationTicks
        val timedOutPlan = planner.evaluate(stuckInLavaAndHungry.copy(tick = timeoutTick), defaultConfig, nowMs = 7_000L)
        assertNull(timedOutPlan.action)
        assertEquals(RescueFeasibility.EXHAUSTED, timedOutPlan.feasibility)
        assertFalse(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = timedOutPlan))

        // Even after cooldownTicks elapse while STILL stuck in lava, it stays EXHAUSTED (no infinite re-arm loop!)
        val afterCooldownTick = timeoutTick + SurvivalAction.LAVA_ESCAPE.cooldownTicks + 5L
        val stillStuck = planner.evaluate(stuckInLavaAndHungry.copy(tick = afterCooldownTick), defaultConfig, nowMs = 9_000L)
        assertNull(stillStuck.action)
        assertEquals(RescueFeasibility.EXHAUSTED, stillStuck.feasibility)
        assertFalse(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = stillStuck))

        // Once lava genuinely clears, exhaustion resets and a new lava hazard can be rescued again
        planner.evaluate(
            stuckInLavaAndHungry.copy(tick = afterCooldownTick + 1L, hazards = SurvivalHazardState(isInLava = false)),
            defaultConfig,
            nowMs = 9_050L,
        )
        val recovered = planner.evaluate(stuckInLavaAndHungry.copy(tick = afterCooldownTick + 2L), defaultConfig, nowMs = 9_100L)
        assertEquals(SurvivalAction.LAVA_ESCAPE, recovered.action)
        assertTrue(recovered.rescueFeasible)
    }

    @Test
    fun `void fall prioritizes Elytra over unarmed inventory Totem and escalates when no Elytra exists`() {
        val planner = SurvivalPlanner()

        // Void fall WITH usable Elytra AND unarmed inventory Totem -> ELYTRA_FALL_DEPLOY (FEASIBLE, NOT UNRECOVERABLE)
        val voidWithElytraAndTotem = SurvivalInput(
            tick = 1L,
            fall = SurvivalFallState(onGround = false, fallVoidImminent = true, predictedLethal = true),
            inventory = SurvivalInventoryState(
                hasTotemInOffhand = false,
                hasTotemInInventory = true,
                elytraInHotbarOrInvUsable = true,
            ),
        )
        val feasibleVoid = planner.evaluate(voidWithElytraAndTotem, defaultConfig, nowMs = 1_000L)
        assertEquals(SurvivalAction.ELYTRA_FALL_DEPLOY, feasibleVoid.action)
        assertEquals(RescueFeasibility.FEASIBLE, feasibleVoid.feasibility)
        assertTrue(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = feasibleVoid))
        assertFalse(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = false, plan = feasibleVoid))

        // Void fall WITHOUT Elytra (even with food & totem!) -> UNRECOVERABLE -> NEVER defer!
        val voidNoElytra = SurvivalInput(
            tick = 2L,
            vitals = SurvivalVitals(foodLevel = 6),
            fall = SurvivalFallState(onGround = false, fallVoidImminent = true, predictedLethal = true),
            inventory = SurvivalInventoryState(hasTotemInInventory = true, hasFoodInHotbar = true),
        )
        val unrecoverableVoid = planner.evaluate(voidNoElytra, defaultConfig, nowMs = 1_050L)
        assertEquals(RescueFeasibility.UNRECOVERABLE, unrecoverableVoid.feasibility)
        assertFalse(planner.shouldDeferRuleEngine(supervisorEnabled = true, deferEnabled = true, plan = unrecoverableVoid))
    }

    @Test
    fun `RuleEngine defer tracker flushes on rescue expiry drops Leave when safeMode off and clears on recovery`() {
        assertTrue(shouldDeferRuleAction(Action.Leave, deferActive = true))
        assertTrue(shouldDeferRuleAction(Action.StopTask, deferActive = true))
        assertFalse(shouldDeferRuleAction(Action.Notify, deferActive = true))
        assertFalse(shouldDeferRuleAction(Action.Leave, deferActive = false))

        val fired = Fired(trigger = "In lava", actions = listOf(Action.Leave, Action.StopTask), why = "lava")
        val tracker = DeferredActionTracker()

        assertTrue(tracker.record(Action.Leave, fired))
        assertFalse(tracker.record(Action.StopTask, fired))
        assertTrue(tracker.drainReady(activeTriggers = setOf("In lava"), deferActive = true, safeMode = true).isEmpty())

        // If safeMode was disabled before flush, cached Leave is dropped while StopTask remains
        val nonSafeFlush = tracker.drainReady(activeTriggers = setOf("In lava"), deferActive = false, safeMode = false)
        assertEquals(listOf(fired to Action.StopTask), nonSafeFlush)

        // When rescue succeeds (trigger no longer active), deferred disconnect is discarded cleanly
        tracker.record(Action.Leave, fired)
        assertTrue(tracker.drainReady(activeTriggers = emptySet(), deferActive = false, safeMode = true).isEmpty())

        // When rescue times out while trigger still active and safeMode is on, Leave fires immediately
        tracker.record(Action.Leave, fired)
        val escalated = tracker.drainReady(activeTriggers = setOf("In lava"), deferActive = false, safeMode = true)
        assertEquals(listOf(fired to Action.Leave), escalated)
    }

    @Test
    fun `creative spectator and dead states disable rescues and clear active state`() {
        val planner = SurvivalPlanner()
        val lava = SurvivalInput(tick = 1L, hazards = SurvivalHazardState(isInLava = true))
        assertEquals(SurvivalAction.LAVA_ESCAPE, planner.evaluate(lava, defaultConfig, 1_000L).action)

        val creative = planner.evaluate(
            lava.copy(tick = 2L, vitals = SurvivalVitals(creativeOrSpectator = true)),
            defaultConfig,
            1_050L,
        )
        assertNull(creative.action)
        assertEquals(RescueFeasibility.NOT_NEEDED, creative.feasibility)
        assertEquals(0, planner.rescuesCompleted)

        val dead = planner.evaluate(
            lava.copy(tick = 3L, vitals = SurvivalVitals(isDeadOrDying = true)),
            defaultConfig,
            1_100L,
        )
        assertNull(dead.action)
        assertEquals(RescueFeasibility.NOT_NEEDED, dead.feasibility)
    }

    @Test
    fun `survival pause ownership recognizes both survival and module name for ElytraPilot and Tungsten`() {
        assertTrue(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf(SurvivalSupervisor.PAUSE_OWNER)))
        assertTrue(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf(SurvivalSupervisor.MODULE_PAUSE_OWNER)))
        assertTrue(
            SurvivalSupervisor.isPauseOwnedOnlyBySurvival(
                listOf(SurvivalSupervisor.PAUSE_OWNER, SurvivalSupervisor.MODULE_PAUSE_OWNER),
            ),
        )
        assertFalse(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(emptyList()))
        assertFalse(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf(SurvivalSupervisor.PAUSE_OWNER, "user")))
        assertFalse(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf("rule: Low health")))

        assertFalse(shouldPauseForArbiter(listOf(SurvivalSupervisor.PAUSE_OWNER), isFallFlying = true))
        assertFalse(shouldPauseForArbiter(listOf(SurvivalSupervisor.MODULE_PAUSE_OWNER), isFallFlying = true))
        assertTrue(shouldPauseForArbiter(listOf(SurvivalSupervisor.PAUSE_OWNER), isFallFlying = false))
        assertTrue(shouldPauseForArbiter(listOf(SurvivalSupervisor.PAUSE_OWNER, "rule: Low health"), isFallFlying = true))
        assertFalse(shouldPauseForArbiter(emptyList(), isFallFlying = false))
    }

    @Test
    fun `DeathPredictor applies exact fall multipliers for honey hay bed and slime blocks`() {
        val stone = DeathPredictor.predict(
            testSelfSnapshot(health = 20f, fallHeight = 23, landingFallMultiplier = DeathPredictor.FALL_MULT_DEFAULT),
            emptyList(),
            emptyList(),
        )
        assertTrue(stone.dies)
        assertEquals(20.0, stone.expectedDamage, 1e-6)

        val honeyOrHay = DeathPredictor.predict(
            testSelfSnapshot(health = 20f, fallHeight = 23, landingFallMultiplier = DeathPredictor.FALL_MULT_HAY_OR_HONEY),
            emptyList(),
            emptyList(),
        )
        assertFalse(honeyOrHay.dies)
        assertEquals(4.0, honeyOrHay.expectedDamage, 1e-6)

        val bed = DeathPredictor.predict(
            testSelfSnapshot(health = 20f, fallHeight = 23, landingFallMultiplier = DeathPredictor.FALL_MULT_BED),
            emptyList(),
            emptyList(),
        )
        assertFalse(bed.dies)
        assertEquals(10.0, bed.expectedDamage, 1e-6)

        val slime = DeathPredictor.predict(
            testSelfSnapshot(health = 20f, fallHeight = 50, landingFallMultiplier = DeathPredictor.FALL_MULT_SLIME),
            emptyList(),
            emptyList(),
        )
        assertFalse(slime.dies)
        assertEquals(0.0, slime.expectedDamage, 1e-6)
        assertTrue(slime.reasons.isEmpty())
    }
}
