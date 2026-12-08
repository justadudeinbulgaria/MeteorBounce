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

import java.util.EnumMap
import java.util.EnumSet

/**
 * Pure, deterministic 7-tier survival rescue planner (zero Minecraft dependencies).
 *
 * Enforces:
 * - Strict priority ladder: `ARM_TOTEM > ELYTRA_FALL_DEPLOY > LAVA_ESCAPE > BLAST_RETREAT >
 *   SUFFOCATE_DIG > DROWN_SURFACE > EAT_RECOVERY` (with `ELYTRA_FALL_DEPLOY` prioritized ahead
 *   of `ARM_TOTEM` during imminent void falls, where a totem cannot save the player)
 * - Zero water-bucket clutches or water placements
 * - Anti-flicker hysteresis on enter vs exit
 * - Per-action max-duration watchdog + exhaustion latch until the hazard genuinely clears
 * - Honest worst-case `RuleEngine` feasibility (`UNRECOVERABLE` / `EXHAUSTED`)
 */
@Suppress("TooManyFunctions")
internal class SurvivalPlanner {

    private data class Candidate(
        val action: SurvivalAction,
        val detail: SurvivalActionDetail,
        val reason: String,
        val mode: SurvivalExecutionMode,
        val requiresVehicleDismount: Boolean,
        val threat: SurvivalBlastThreat? = null,
    )

    var activeAction: SurvivalAction? = null
        private set
    var activeDetail: SurvivalActionDetail = SurvivalActionDetail.NONE
        private set
    var activeStartTick: Long = 0L
        private set
    var rescuesCompleted: Int = 0
        private set
    var lastAction: SurvivalAction? = null
        private set
    var lastActionAtMs: Long = 0L
        private set

    private var eatStartEffectiveHealth: Float = Float.NaN
    private val cooldownUntilTick = EnumMap<SurvivalAction, Long>(SurvivalAction::class.java)
    private val exhaustedActions = EnumSet.noneOf(SurvivalAction::class.java)

    fun reset() {
        activeAction = null
        activeDetail = SurvivalActionDetail.NONE
        activeStartTick = 0L
        eatStartEffectiveHealth = Float.NaN
        cooldownUntilTick.clear()
        exhaustedActions.clear()
    }

    fun evaluate(input: SurvivalInput, config: SurvivalConfig, nowMs: Long): SurvivalPlan {
        if (input.vitals.creativeOrSpectator || input.vitals.isDeadOrDying) {
            reset()
            return SurvivalPlan()
        }

        pruneClearedExhausted(input, config)
        updateActiveLifecycle(input, config, nowMs)

        val rawCandidate = selectBestCandidate(input, config)
        val acuteExhausted = hasExhaustedAcuteHazard(input, config)
        val acuteSavingActive = rawCandidate?.action in ACUTE_SAVING_ACTIONS
        val candidate = if (acuteExhausted && !acuteSavingActive) null else rawCandidate
        syncActiveState(candidate, input)

        val unrecoverable = isUnrecoverableHazard(input, candidate)
        val exhausted = acuteExhausted && !acuteSavingActive || (candidate == null && hasExhaustedHazard(input, config))
        val feasibility = resolveFeasibility(unrecoverable, exhausted, candidate != null)

        if (candidate == null) {
            return SurvivalPlan(feasibility = feasibility)
        }
        return SurvivalPlan(
            action = candidate.action,
            detail = candidate.detail,
            reason = candidate.reason,
            mode = candidate.mode,
            feasibility = feasibility,
            requiresVehicleDismount = candidate.requiresVehicleDismount,
            threat = candidate.threat,
        )
    }

    fun shouldDeferRuleEngine(
        supervisorEnabled: Boolean,
        deferEnabled: Boolean,
        plan: SurvivalPlan,
    ): Boolean = supervisorEnabled && deferEnabled && plan.rescueFeasible

    private fun resolveFeasibility(
        unrecoverable: Boolean,
        exhausted: Boolean,
        hasCandidate: Boolean,
    ): RescueFeasibility = when {
        unrecoverable -> RescueFeasibility.UNRECOVERABLE
        exhausted -> RescueFeasibility.EXHAUSTED
        hasCandidate -> RescueFeasibility.FEASIBLE
        else -> RescueFeasibility.NOT_NEEDED
    }

    private fun updateActiveLifecycle(input: SurvivalInput, config: SurvivalConfig, nowMs: Long) {
        val current = activeAction ?: return
        if (isActionResolved(current, activeDetail, input, config)) {
            rescuesCompleted++
            lastAction = current
            lastActionAtMs = nowMs
            exhaustedActions.remove(current)
            if (activeDetail == SurvivalActionDetail.EAT_GOLDEN_APPLE) {
                cooldownUntilTick[SurvivalAction.EAT_RECOVERY] = input.tick + GAPPLE_POST_EAT_COOLDOWN_TICKS
            }
            activeAction = null
            activeDetail = SurvivalActionDetail.NONE
            eatStartEffectiveHealth = Float.NaN
            return
        }
        if (input.tick - activeStartTick >= current.maxDurationTicks) {
            cooldownUntilTick[current] = input.tick + current.cooldownTicks
            exhaustedActions.add(current)
            activeAction = null
            activeDetail = SurvivalActionDetail.NONE
            eatStartEffectiveHealth = Float.NaN
        }
    }

    private fun syncActiveState(candidate: Candidate?, input: SurvivalInput) {
        if (candidate == null) {
            activeAction = null
            activeDetail = SurvivalActionDetail.NONE
            eatStartEffectiveHealth = Float.NaN
            return
        }
        val detailChangedFromPotionToMove = candidate.action == activeAction &&
            activeDetail == SurvivalActionDetail.DRINK_FIRE_RES &&
            candidate.detail == SurvivalActionDetail.ESCAPE_LAVA_MOVE
        if (candidate.action != activeAction || detailChangedFromPotionToMove) {
            activeAction = candidate.action
            activeDetail = candidate.detail
            activeStartTick = input.tick
            eatStartEffectiveHealth = if (candidate.detail == SurvivalActionDetail.EAT_GOLDEN_APPLE) {
                input.vitals.effectiveHealth
            } else {
                Float.NaN
            }
        } else {
            activeDetail = candidate.detail
        }
    }

    private fun pruneClearedExhausted(input: SurvivalInput, config: SurvivalConfig) {
        if (exhaustedActions.isEmpty()) return
        val iterator = exhaustedActions.iterator()
        while (iterator.hasNext()) {
            val action = iterator.next()
            if (!isHazardPresent(action, input, config)) {
                iterator.remove()
            }
        }
    }

    private fun hasExhaustedHazard(input: SurvivalInput, config: SurvivalConfig): Boolean =
        exhaustedActions.any { isHazardPresent(it, input, config) }

    private fun hasExhaustedAcuteHazard(input: SurvivalInput, config: SurvivalConfig): Boolean =
        exhaustedActions.any { it in ACUTE_SAVING_ACTIONS && isHazardPresent(it, input, config) }

    private fun isBlocked(action: SurvivalAction, tick: Long): Boolean {
        if (action in exhaustedActions) return true
        val until = cooldownUntilTick[action] ?: return false
        return tick < until
    }

    private fun selectBestCandidate(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        // A totem cannot save the player from void damage; prioritize Elytra deployment first.
        if (input.fall.fallVoidImminent) {
            evaluateElytraFallDeploy(input, config)?.let { return it }
        }
        return evaluateArmTotem(input, config)
            ?: evaluateElytraFallDeploy(input, config)
            ?: evaluateLavaEscape(input, config)
            ?: evaluateBlastRetreat(input, config)
            ?: evaluateSuffocateDig(input, config)
            ?: evaluateDrownSurface(input, config)
            ?: evaluateEatRecovery(input, config)
    }

    private fun evaluateArmTotem(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.autoTotemRescue || isBlocked(SurvivalAction.ARM_TOTEM, input.tick)) return null
        if (input.inventory.hasTotemInOffhand || !input.inventory.hasTotemInInventory) return null
        val reason = totemTriggerReason(input) ?: return null
        return Candidate(
            action = SurvivalAction.ARM_TOTEM,
            detail = SurvivalActionDetail.EQUIP_TOTEM,
            reason = reason,
            mode = SurvivalExecutionMode.LOCAL_ACTION,
            requiresVehicleDismount = false,
        )
    }

    private fun totemTriggerReason(input: SurvivalInput): String? = when {
        input.fall.predictedLethal -> input.fall.lethalReason ?: "lethal damage predicted"
        input.vitals.effectiveHealth <= TOTEM_CRITICAL_HEALTH -> "critical health"
        isDangerousFall(input) -> "dangerous fall"
        input.hazards.isInLava && !input.hazards.hasFireResistance -> "in lava"
        isBlastInEnterRange(input.blastThreat) -> input.blastThreat?.label ?: "blast threat"
        input.fall.hasCriticalDanger -> "critical danger"
        else -> null
    }

    private fun evaluateElytraFallDeploy(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.elytraFallRescue || isBlocked(SurvivalAction.ELYTRA_FALL_DEPLOY, input.tick)) return null
        val hasUsableElytra = input.inventory.elytraEquippedUsable || input.inventory.elytraInHotbarOrInvUsable
        if (!hasUsableElytra || input.fall.isFallFlying || input.fall.onGround || input.hazards.waterBelow) return null
        val active = activeAction == SurvivalAction.ELYTRA_FALL_DEPLOY
        val needed = input.fall.fallVoidImminent ||
            input.hazards.fallHeight >= (if (active) FALL_HYSTERESIS_EXIT_HEIGHT else FALL_DEPLOY_HEIGHT)
        if (!needed) return null
        val reason = if (input.fall.fallVoidImminent) "void fall" else "${input.hazards.fallHeight}-block fall"
        return Candidate(
            action = SurvivalAction.ELYTRA_FALL_DEPLOY,
            detail = SurvivalActionDetail.DEPLOY_ELYTRA,
            reason = reason,
            mode = SurvivalExecutionMode.LOCAL_ACTION,
            requiresVehicleDismount = true,
        )
    }

    private fun evaluateLavaEscape(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.lavaFireRescue || isBlocked(SurvivalAction.LAVA_ESCAPE, input.tick)) return null
        if (input.hazards.hasFireResistance) return null
        val needsFireResPotion = (input.hazards.isInLava || input.hazards.isOnFire) &&
            input.inventory.hasFireResistancePotionInHotbar
        if (needsFireResPotion) {
            return Candidate(
                action = SurvivalAction.LAVA_ESCAPE,
                detail = SurvivalActionDetail.DRINK_FIRE_RES,
                reason = if (input.hazards.isInLava) "in lava (Fire Res potion)" else "on fire (Fire Res potion)",
                mode = SurvivalExecutionMode.LOCAL_ACTION,
                requiresVehicleDismount = input.hazards.isInLava,
            )
        }
        if (!input.hazards.isInLava) return null
        val mode = if (input.tungstenAvailable) {
            SurvivalExecutionMode.TUNGSTEN_DIRECTIVE
        } else {
            SurvivalExecutionMode.DIRECT_FALLBACK
        }
        return Candidate(
            action = SurvivalAction.LAVA_ESCAPE,
            detail = SurvivalActionDetail.ESCAPE_LAVA_MOVE,
            reason = "in lava",
            mode = mode,
            requiresVehicleDismount = true,
        )
    }

    private fun evaluateBlastRetreat(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.blastRetreat || isBlocked(SurvivalAction.BLAST_RETREAT, input.tick)) return null
        val threat = input.blastThreat ?: return null
        val holding = activeAction == SurvivalAction.BLAST_RETREAT
        val trigger = if (holding) threat.distance < BLAST_SAFE_EXIT_DIST else isBlastInEnterRange(threat)
        if (!trigger) return null
        val mode = if (input.tungstenAvailable) {
            SurvivalExecutionMode.TUNGSTEN_DIRECTIVE
        } else {
            SurvivalExecutionMode.DIRECT_FALLBACK
        }
        return Candidate(
            action = SurvivalAction.BLAST_RETREAT,
            detail = SurvivalActionDetail.RETREAT_BLAST,
            reason = "${threat.label} (${formatTenths(threat.distance)}m)",
            mode = mode,
            requiresVehicleDismount = true,
            threat = threat,
        )
    }

    private fun evaluateSuffocateDig(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.suffocateRescue || isBlocked(SurvivalAction.SUFFOCATE_DIG, input.tick)) return null
        val holding = activeAction == SurvivalAction.SUFFOCATE_DIG
        val freezeThreshold = if (holding) FREEZE_EXIT_FRACTION else FREEZE_ENTER_FRACTION
        val needed = input.hazards.isInWall || input.hazards.freezingFraction >= freezeThreshold
        if (!needed) return null
        val reason = if (input.hazards.isInWall) "suffocating in block" else "freezing in powder snow"
        return Candidate(
            action = SurvivalAction.SUFFOCATE_DIG,
            detail = SurvivalActionDetail.DIG_SUFFOCATE,
            reason = reason,
            mode = SurvivalExecutionMode.LOCAL_ACTION,
            requiresVehicleDismount = true,
        )
    }

    private fun evaluateDrownSurface(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.drownRescue || isBlocked(SurvivalAction.DROWN_SURFACE, input.tick)) return null
        val holding = activeAction == SurvivalAction.DROWN_SURFACE
        val airThreshold = if (holding) DROWN_EXIT_AIR - 1 else DROWN_ENTER_AIR
        val needed = input.vitals.isUnderWater && input.vitals.airSupply <= airThreshold
        if (!needed) return null
        val mode = if (input.tungstenAvailable) {
            SurvivalExecutionMode.TUNGSTEN_DIRECTIVE
        } else {
            SurvivalExecutionMode.DIRECT_FALLBACK
        }
        return Candidate(
            action = SurvivalAction.DROWN_SURFACE,
            detail = SurvivalActionDetail.SURFACE_WATER,
            reason = "low air (${input.vitals.airSupply}/${input.vitals.maxAirSupply})",
            mode = mode,
            requiresVehicleDismount = true,
        )
    }

    private fun evaluateEatRecovery(input: SurvivalInput, config: SurvivalConfig): Candidate? {
        if (!config.toggles.autoEatRescue || isBlocked(SurvivalAction.EAT_RECOVERY, input.tick)) return null
        val holding = activeAction == SurvivalAction.EAT_RECOVERY
        val healthCutoff = if (holding) config.criticalEatHealth + EAT_HEALTH_HYSTERESIS else config.criticalEatHealth
        val foodCutoff = if (holding) {
            minOf(MAX_FOOD_LEVEL - 1, config.minEatFoodLevel + EAT_FOOD_HYSTERESIS)
        } else {
            config.minEatFoodLevel
        }
        val criticalHealth = input.vitals.effectiveHealth <= healthCutoff
        val hungry = input.vitals.foodLevel <= foodCutoff
        if (!criticalHealth && !hungry) return null

        val detail = chooseFoodDetail(criticalHealth, input, config) ?: return null
        val reason = if (criticalHealth) {
            "low health (${input.vitals.effectiveHealth.toInt()} HP)"
        } else {
            "low food (${input.vitals.foodLevel}/20)"
        }
        return Candidate(
            action = SurvivalAction.EAT_RECOVERY,
            detail = detail,
            reason = reason,
            mode = SurvivalExecutionMode.LOCAL_ACTION,
            requiresVehicleDismount = false,
        )
    }

    private fun chooseFoodDetail(
        criticalHealth: Boolean,
        input: SurvivalInput,
        config: SurvivalConfig,
    ): SurvivalActionDetail? = when {
        criticalHealth && input.inventory.hasGoldenAppleInHotbar -> SurvivalActionDetail.EAT_GOLDEN_APPLE
        input.inventory.hasFoodInHotbar && input.vitals.foodLevel < MAX_FOOD_LEVEL -> SurvivalActionDetail.EAT_FOOD
        input.vitals.foodLevel <= config.minEatFoodLevel && input.inventory.hasGoldenAppleInHotbar ->
            SurvivalActionDetail.EAT_GOLDEN_APPLE
        else -> null
    }

    private fun isActionResolved(
        action: SurvivalAction,
        detail: SurvivalActionDetail,
        input: SurvivalInput,
        config: SurvivalConfig,
    ): Boolean = when (action) {
        SurvivalAction.ARM_TOTEM -> input.inventory.hasTotemInOffhand
        SurvivalAction.ELYTRA_FALL_DEPLOY -> isElytraFallResolved(input)
        SurvivalAction.LAVA_ESCAPE -> isLavaEscapeResolved(detail, input)
        SurvivalAction.BLAST_RETREAT ->
            input.blastThreat == null || input.blastThreat.distance >= BLAST_SAFE_EXIT_DIST
        SurvivalAction.SUFFOCATE_DIG ->
            !input.hazards.isInWall && input.hazards.freezingFraction < FREEZE_EXIT_FRACTION
        SurvivalAction.DROWN_SURFACE ->
            !input.vitals.isUnderWater || input.vitals.airSupply >= DROWN_EXIT_AIR
        SurvivalAction.EAT_RECOVERY -> isEatResolved(detail, input, config)
    }

    private fun isElytraFallResolved(input: SurvivalInput): Boolean {
        val safePosition = input.fall.isFallFlying || input.fall.onGround || input.hazards.waterBelow
        val fallEnded = input.hazards.fallHeight < FALL_HYSTERESIS_EXIT_HEIGHT && !input.fall.fallVoidImminent
        return safePosition || fallEnded
    }

    private fun isLavaEscapeResolved(detail: SurvivalActionDetail, input: SurvivalInput): Boolean {
        if (input.hazards.hasFireResistance) return true
        val stillBurningForPotion = detail == SurvivalActionDetail.DRINK_FIRE_RES && input.hazards.isOnFire
        return !input.hazards.isInLava && !stillBurningForPotion
    }

    private fun isEatResolved(
        detail: SurvivalActionDetail,
        input: SurvivalInput,
        config: SurvivalConfig,
    ): Boolean = when (detail) {
        SurvivalActionDetail.EAT_GOLDEN_APPLE -> {
            val healedAboveCutoff = input.vitals.effectiveHealth > config.criticalEatHealth + EAT_HEALTH_HYSTERESIS
            val absorbedOneApple = !eatStartEffectiveHealth.isNaN() &&
                input.vitals.effectiveHealth >= eatStartEffectiveHealth + GAPPLE_ABSORPTION_GAIN
            healedAboveCutoff || absorbedOneApple
        }
        else ->
            input.vitals.foodLevel >= minOf(MAX_FOOD_LEVEL, config.minEatFoodLevel + EAT_FOOD_HYSTERESIS)
    }

    private fun isHazardPresent(action: SurvivalAction, input: SurvivalInput, config: SurvivalConfig): Boolean = when (action) {
        SurvivalAction.ARM_TOTEM -> !input.inventory.hasTotemInOffhand && totemTriggerReason(input) != null
        SurvivalAction.ELYTRA_FALL_DEPLOY -> isDangerousFall(input)
        SurvivalAction.LAVA_ESCAPE -> input.hazards.isInLava && !input.hazards.hasFireResistance
        SurvivalAction.BLAST_RETREAT -> isBlastInEnterRange(input.blastThreat)
        SurvivalAction.SUFFOCATE_DIG -> input.hazards.isInWall || input.hazards.freezingFraction >= FREEZE_ENTER_FRACTION
        SurvivalAction.DROWN_SURFACE -> input.vitals.isUnderWater && input.vitals.airSupply <= DROWN_ENTER_AIR
        SurvivalAction.EAT_RECOVERY ->
            input.vitals.effectiveHealth <= config.criticalEatHealth || input.vitals.foodLevel <= config.minEatFoodLevel
    }

    private fun isUnrecoverableHazard(input: SurvivalInput, candidate: Candidate?): Boolean {
        if (input.fall.fallVoidImminent && candidate?.action != SurvivalAction.ELYTRA_FALL_DEPLOY) {
            return true
        }
        val acuteSavingActive = candidate?.action in ACUTE_SAVING_ACTIONS
        if (input.fall.predictedLethal && !acuteSavingActive) {
            return true
        }
        val lethalFallNoSave = isDangerousFall(input) &&
            (input.hazards.fallHeight - SAFE_FALL_BLOCKS).toFloat() >= input.vitals.effectiveHealth &&
            !input.inventory.hasTotemInOffhand &&
            !acuteSavingActive
        return lethalFallNoSave
    }

    private fun isDangerousFall(input: SurvivalInput): Boolean {
        val airborneUnsafe = !input.fall.onGround && !input.fall.isFallFlying && !input.hazards.waterBelow
        val lethalDrop = input.fall.fallVoidImminent || input.hazards.fallHeight >= FALL_DEPLOY_HEIGHT
        return airborneUnsafe && lethalDrop
    }

    private fun isBlastInEnterRange(threat: SurvivalBlastThreat?): Boolean {
        if (threat == null) return false
        val limit = if (threat.isCreeper) CREEPER_ENTER_DIST else EXPLOSIVE_ENTER_DIST
        return threat.distance <= limit
    }

    private fun formatTenths(value: Double): String = "%.1f".format(value)

    companion object {
        internal const val TOTEM_CRITICAL_HEALTH = 10f
        internal const val FALL_DEPLOY_HEIGHT = 6
        internal const val FALL_HYSTERESIS_EXIT_HEIGHT = 3
        internal const val SAFE_FALL_BLOCKS = 3
        internal const val CREEPER_ENTER_DIST = 5.5
        internal const val EXPLOSIVE_ENTER_DIST = 6.0
        internal const val BLAST_SAFE_EXIT_DIST = 8.5
        internal const val FREEZE_ENTER_FRACTION = 0.5f
        internal const val FREEZE_EXIT_FRACTION = 0.2f
        internal const val DROWN_ENTER_AIR = 60
        internal const val DROWN_EXIT_AIR = 240
        internal const val EAT_HEALTH_HYSTERESIS = 4f
        internal const val EAT_FOOD_HYSTERESIS = 6
        internal const val MAX_FOOD_LEVEL = 20
        internal const val GAPPLE_ABSORPTION_GAIN = 3.5f
        internal const val GAPPLE_POST_EAT_COOLDOWN_TICKS = 40L

        private val ACUTE_SAVING_ACTIONS = EnumSet.of(
            SurvivalAction.ARM_TOTEM,
            SurvivalAction.ELYTRA_FALL_DEPLOY,
            SurvivalAction.LAVA_ESCAPE,
            SurvivalAction.BLAST_RETREAT,
            SurvivalAction.SUFFOCATE_DIG,
            SurvivalAction.DROWN_SURFACE,
        )
    }
}
