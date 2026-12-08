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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeybindIsPressedEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenSurvivalBridge
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.effect.MobEffects

/**
 * Preemptive survival supervisor operating across both manual and autonomous play.
 *
 * Runs at `GameTickEvent(priority = 90)` right after [SmartContext] (`100`) and before
 * `RuleEngine` (`0`) / `ElytraPilot` (`0`), acquiring `EMERGENCY_SURVIVAL` leases on
 * [ConflictMonitor.leases], coordinating [BaritonePauseArbiter] under `"survival"`, and
 * synchronizing movement rescues with [TungstenSurvivalBridge] (with an independent direct
 * fallback whenever Tungsten is unavailable or its safeguard trips).
 */
@Suppress("TooManyFunctions")
object SurvivalSupervisor {

    const val PAUSE_OWNER: String = "survival"
    const val MODULE_PAUSE_OWNER: String = "SurvivalSupervisor"
    const val LEASE_OWNER: String = "survival"

    private const val TICK_PRIORITY: Short = 90
    private const val LEASE_TTL_TICKS: Int = 3

    /** Private [EventListener] carrier so [SurvivalSupervisor] stays out of the public `@AddonApi` surface. */
    private object EventBus : EventListener

    private val planner = SurvivalPlanner()
    private val executor = SurvivalExecutor()

    private var tickCounter: Long = 0L
    private var lastReportedAction: SurvivalAction? = null

    @Volatile
    private var currentPlan: SurvivalPlan = SurvivalPlan()

    @Volatile
    private var lastActiveFlag: Boolean = false

    @Volatile
    private var cachedStatus: SurvivalStatusSnapshot = SurvivalStatusSnapshot(
        enabled = false,
        activeAction = null,
        reason = null,
        tungstenSynced = false,
        rescueFeasible = false,
        rescuesCompleted = 0,
        lastAction = null,
        lastActionAtMs = 0L,
    )

    fun register() {
        // Touches EventBus so handlers register on client startup.
        EventBus.running
    }

    fun statusSnapshot(): SurvivalStatusSnapshot = cachedStatus

    fun releaseAll() {
        val player = runCatching { mc.player }.getOrNull()
        planner.reset()
        executor.releaseAll(player = player, restoreSlot = true)
        BaritonePauseArbiter.resume(PAUSE_OWNER)
        ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
        currentPlan = SurvivalPlan()
        lastReportedAction = null
        updateStatusSnapshot(enabled = isSupervisorActive(), plan = currentPlan)
    }

    fun shouldDeferRuleEngineDisconnect(): Boolean {
        val active = lastActiveFlag && isSupervisorActive()
        val deferOption = runCatching { ModuleSurvivalSupervisor.deferRuleEngineDuringRescue }.getOrDefault(true)
        return planner.shouldDeferRuleEngine(
            supervisorEnabled = active,
            deferEnabled = deferOption,
            plan = currentPlan,
        )
    }

    fun requiresVehicleDismount(): Boolean =
        lastActiveFlag && currentPlan.action != null && currentPlan.requiresVehicleDismount

    fun isPauseOwnedOnlyBySurvival(pausedBy: List<String>): Boolean =
        pausedBy.isNotEmpty() && pausedBy.all {
            it == PAUSE_OWNER || it == MODULE_PAUSE_OWNER
        }

    internal fun isSupervisorActive(): Boolean {
        if (OpSecHardenedLock.isLocked) return false
        if (runCatching { ModuleSurvivalSupervisor.enabled }.getOrDefault(false)) return true
        val masterRunning = runCatching { ModuleSmartAutomation.running }.getOrDefault(false)
        if (!masterRunning) return false
        val paused = runCatching { ModuleSmartAutomation.pauseActive }.getOrDefault(false)
        if (paused) return false
        return runCatching {
            SmartAutomation.allows(SmartFeature.SURVIVAL_SUPERVISOR, masterOff = false)
        }.getOrDefault(false)
    }

    @Suppress("unused")
    private val tickHandler = EventBus.handler<GameTickEvent>(priority = TICK_PRIORITY) {
        if (mc.isPaused) return@handler
        tickCounter++
        val active = isSupervisorActive()
        lastActiveFlag = active
        val player = mc.player
        val level = mc.level
        if (!active || player == null || level == null) {
            handleInactiveTick(active, player)
            return@handler
        }
        if (player.isDeadOrDying || player.isCreative || player.isSpectator) {
            handleIneligiblePlayer(active)
            return@handler
        }

        val config = ModuleSurvivalSupervisor.toConfig()
        val input = buildInput(player, tickCounter)
        val plan = planner.evaluate(input, config, System.currentTimeMillis())
        currentPlan = plan

        applyPauseArbiter(plan)
        executor.execute(plan, player, level, tickCounter)
        syncLeases(plan, player)
        reportActionChange(plan)
        updateStatusSnapshot(enabled = true, plan = plan)
    }

    @Suppress("unused")
    private val movementInputHandler = EventBus.handler<MovementInputEvent>(priority = EventPriorityConvention.SAFETY_FEATURE) { event ->
        if (OpSecHardenedLock.isLocked) return@handler
        executor.onMovementInput(event)
    }

    @Suppress("unused")
    private val sprintHandler = EventBus.handler<SprintEvent>(priority = EventPriorityConvention.SAFETY_FEATURE) { event ->
        if (OpSecHardenedLock.isLocked) return@handler
        executor.onSprint(event)
    }

    @Suppress("unused")
    private val rotationHandler = EventBus.handler<RotationUpdateEvent> {
        if (OpSecHardenedLock.isLocked) return@handler
        executor.onRotationUpdate()
    }

    @Suppress("unused")
    private val keybindHandler = EventBus.handler<KeybindIsPressedEvent> { event ->
        if (OpSecHardenedLock.isLocked) return@handler
        executor.onKeybindIsPressed(event)
    }

    @Suppress("unused")
    private val worldChangeHandler = EventBus.handler<WorldChangeEvent> {
        planner.reset()
        executor.onWorldOrDeathReset()
        BaritonePauseArbiter.resume(PAUSE_OWNER)
        ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
        currentPlan = SurvivalPlan()
        lastReportedAction = null
        lastActiveFlag = false
        updateStatusSnapshot(enabled = isSupervisorActive(), plan = currentPlan)
    }

    private fun handleInactiveTick(active: Boolean, player: LocalPlayer?) {
        if (currentPlan.action != null || BaritonePauseArbiter.isHeldBy(PAUSE_OWNER) || executor.hasPendingCleanup()) {
            planner.reset()
            executor.releaseAll(player = player, restoreSlot = player != null, tick = tickCounter)
            BaritonePauseArbiter.resume(PAUSE_OWNER)
            ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
            currentPlan = SurvivalPlan()
            lastReportedAction = null
        }
        updateStatusSnapshot(enabled = active, plan = currentPlan)
    }

    private fun handleIneligiblePlayer(active: Boolean) {
        if (currentPlan.action != null || BaritonePauseArbiter.isHeldBy(PAUSE_OWNER) || executor.hasPendingCleanup()) {
            planner.reset()
            executor.onWorldOrDeathReset()
            BaritonePauseArbiter.resume(PAUSE_OWNER)
            ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
            currentPlan = SurvivalPlan()
            lastReportedAction = null
        }
        updateStatusSnapshot(enabled = active, plan = currentPlan)
    }

    private fun buildInput(player: LocalPlayer, tick: Long): SurvivalInput {
        val snap = SmartContext.snapshot
        val effectiveHealth = player.health + player.absorptionAmount
        val inventory = executor.inspectInventory(player, effectiveHealth)
        val tungstenAvailable = isTungstenSurvivalAvailable()
        val vitals = SurvivalVitals(
            effectiveHealth = effectiveHealth,
            foodLevel = player.foodData.foodLevel,
            airSupply = player.airSupply,
            maxAirSupply = player.maxAirSupply,
            isUnderWater = player.isUnderWater,
            isDeadOrDying = player.isDeadOrDying,
            creativeOrSpectator = player.isCreative || player.isSpectator,
        )
        val hazards = SurvivalHazardState(
            isInLava = player.isInLava,
            isOnFire = player.isOnFire,
            hasFireResistance = player.hasEffect(MobEffects.FIRE_RESISTANCE),
            isInWall = player.isInWall,
            freezingFraction = player.percentFrozen,
            fallHeight = snap.fallHeight,
            waterBelow = snap.waterBelow,
        )
        val fall = SurvivalFallState(
            fallVoidImminent = snap.fallVoidImminent,
            isFallFlying = player.isFallFlying,
            onGround = player.onGround(),
            predictedLethal = snap.predictedLethal,
            lethalReason = snap.predictedReasons.firstOrNull(),
            hasCriticalDanger = snap.danger == SmartContext.Danger.CRITICAL,
        )
        return SurvivalInput(
            tick = tick,
            vitals = vitals,
            hazards = hazards,
            fall = fall,
            inventory = inventory,
            blastThreat = nearestBlastThreat(snap),
            tungstenAvailable = tungstenAvailable,
        )
    }

    private fun nearestBlastThreat(snap: SmartContextSnapshot): SurvivalBlastThreat? {
        val creeper = snap.nearestCreeperFuseDist?.let { dist ->
            snap.nearestCreeperPos?.let { pos ->
                SurvivalBlastThreat(
                    distance = dist,
                    x = pos.x,
                    y = pos.y,
                    z = pos.z,
                    label = "fusing creeper",
                    isCreeper = true,
                )
            }
        }
        val explosive = snap.nearestArmedExplosiveDist?.let { dist ->
            snap.nearestExplosivePos?.let { pos ->
                SurvivalBlastThreat(
                    distance = dist,
                    x = pos.x,
                    y = pos.y,
                    z = pos.z,
                    label = "armed explosive",
                    isCreeper = false,
                )
            }
        }
        return when {
            creeper == null -> explosive
            explosive == null -> creeper
            creeper.distance <= explosive.distance -> creeper
            else -> explosive
        }
    }

    private fun isTungstenSurvivalAvailable(): Boolean {
        if (!TungstenNative.isAvailable || TungstenSurvivalBridge.isSafeguardTripped) return false
        return runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)
    }

    private fun applyPauseArbiter(plan: SurvivalPlan) {
        val action = plan.action
        if (action == null) {
            BaritonePauseArbiter.resume(PAUSE_OWNER)
            return
        }
        BaritonePauseArbiter.pause(PAUSE_OWNER, plan.reason ?: action.label)
    }

    private fun syncLeases(plan: SurvivalPlan, player: LocalPlayer) {
        val action = plan.action
        if (action == null) {
            ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
            return
        }
        val needed = leasesForPlan(plan, player)
        if (needed.isEmpty()) {
            ConflictMonitor.leases.releaseOwner(LEASE_OWNER)
            return
        }
        // Release any resources no longer needed (notably MOVEMENT/ROTATION when delegating to
        // TungstenEngine's "tungsten:survival" controller so equal-priority leases never collide).
        for (resource in ConflictMonitor.Resource.entries) {
            if (resource !in needed) {
                ConflictMonitor.leases.release(resource, LEASE_OWNER)
            }
        }
        ConflictMonitor.leases.acquireAll(
            resources = needed,
            owner = LEASE_OWNER,
            priority = LeasePriority.EMERGENCY_SURVIVAL,
            reason = "${action.label}: ${plan.reason.orEmpty()}",
            ttlTicks = LEASE_TTL_TICKS,
        )
    }

    private fun leasesForPlan(plan: SurvivalPlan, player: LocalPlayer): Set<ConflictMonitor.Resource> {
        if (player.isPassenger && plan.requiresVehicleDismount) {
            return setOf(ConflictMonitor.Resource.MOVEMENT)
        }
        return when (plan.detail) {
            SurvivalActionDetail.EQUIP_TOTEM -> setOf(ConflictMonitor.Resource.INTERACTION)
            SurvivalActionDetail.DEPLOY_ELYTRA -> setOf(
                ConflictMonitor.Resource.MOVEMENT,
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.INTERACTION,
            )
            SurvivalActionDetail.DRINK_FIRE_RES,
            SurvivalActionDetail.EAT_GOLDEN_APPLE,
            SurvivalActionDetail.EAT_FOOD -> setOf(
                ConflictMonitor.Resource.HOTBAR,
                ConflictMonitor.Resource.INTERACTION,
            )
            SurvivalActionDetail.DIG_SUFFOCATE -> setOf(
                ConflictMonitor.Resource.MOVEMENT,
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.HOTBAR,
                ConflictMonitor.Resource.INTERACTION,
            )
            SurvivalActionDetail.ESCAPE_LAVA_MOVE,
            SurvivalActionDetail.RETREAT_BLAST,
            SurvivalActionDetail.SURFACE_WATER -> {
                val delegatingToTungsten = plan.mode == SurvivalExecutionMode.TUNGSTEN_DIRECTIVE &&
                    !TungstenSurvivalBridge.isSafeguardTripped &&
                    !executor.isDirectFallbackActive
                if (delegatingToTungsten) {
                    // Yield MOVEMENT & ROTATION to TungstenEngine ("tungsten:survival") at EMERGENCY_SURVIVAL.
                    emptySet()
                } else {
                    setOf(ConflictMonitor.Resource.MOVEMENT, ConflictMonitor.Resource.ROTATION)
                }
            }
            SurvivalActionDetail.NONE -> emptySet()
        }
    }

    private fun reportActionChange(plan: SurvivalPlan) {
        val action = plan.action
        if (action != null && action != lastReportedAction) {
            val detail = plan.reason?.let { " ($it)" }.orEmpty()
            SmartActions.report(SmartFeature.SURVIVAL_SUPERVISOR, "${action.label}$detail")
        }
        lastReportedAction = action
    }

    private fun updateStatusSnapshot(enabled: Boolean, plan: SurvivalPlan) {
        cachedStatus = SurvivalStatusSnapshot(
            enabled = enabled,
            activeAction = plan.action?.label,
            reason = plan.reason,
            tungstenSynced = executor.isUsingTungstenDirective,
            rescueFeasible = plan.rescueFeasible,
            rescuesCompleted = planner.rescuesCompleted,
            lastAction = planner.lastAction?.label,
            lastActionAtMs = planner.lastActionAtMs,
        )
    }
}
