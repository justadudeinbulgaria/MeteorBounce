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
package net.ccbluex.liquidbounce.frankenstein.goals

import com.mojang.brigadier.arguments.IntegerArgumentType
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.ClientShutdownEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.exec.CraftingGridDriver
import net.ccbluex.liquidbounce.frankenstein.goals.exec.GoalExecContext
import net.ccbluex.liquidbounce.frankenstein.goals.exec.GoalExecutorRegistry
import net.ccbluex.liquidbounce.frankenstein.goals.exec.LeafTickOutcome
import net.ccbluex.liquidbounce.frankenstein.goals.exec.WorkstationHelper
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalPlanResult
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.goals.planner.GoalPlanner
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleGoalPlanner
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenSurvivalBridge
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component

internal const val OPSEC_HARDENED_LOCK_ERROR: String =
    "Blocked by OpSec Hardened AC lock (run .mb opsec override on to unlock)"

data class GoalStartResult(
    val started: Boolean,
    val sessionId: Long? = null,
    val plan: GoalPlanResult? = null,
    val status: GoalStatusSnapshot? = null,
    val error: String? = null,
)

internal interface GoalSessionRuntime {
    val temporaryWorkstations: MutableMap<WorkstationType, BlockPos>
    val activeFurnacePos: BlockPos?
        get() = null

    fun startSession(config: PlannerConfig)
    fun buildSnapshot(blacklistedChests: Set<ChestKey>, blacklistedItems: Set<String>): PlannerWorldSnapshot
    fun plan(request: GoalRequest, snapshot: PlannerWorldSnapshot, config: PlannerConfig): GoalPlanResult
    fun tickLeaf(node: GoalNode, tick: Long): LeafTickOutcome
    fun tickReclaim(pos: BlockPos, tick: Long): LeafTickOutcome
    fun pauseForSurvival()
    fun abortActive()
    fun isSurvivalPreempting(): Boolean
    fun recordBlacklist(chest: ChestKey?, entityId: Int?)
    fun canMcpHunt(): Boolean = true
}

private class SessionState {
    var sessionSeq: Long = 0L
    var sessionId: Long? = null
    var source: GoalSource? = null
    var state: GoalSessionState = GoalSessionState.IDLE
    var request: GoalRequest? = null
    var config: PlannerConfig = PlannerConfig()
    var plan: GoalPlanResult? = null
    var activeStepDetail: String? = null
    var completedSteps: Int = 0
    var totalSteps: Int = 0
    var survivalPauseCount: Int = 0
    var replanCount: Int = 0
    var healthySurvivalTicks: Int = 0
    var lastError: String? = null
    var startedAtMs: Long = 0L
    var updatedAtMs: Long = 0L

    val blacklistedChests: MutableSet<ChestKey> = LinkedHashSet()
    val blacklistedItems: MutableSet<String> = LinkedHashSet()
    val leafRetryCounts: MutableMap<String, Int> = HashMap()
    val reclaimQueue: ArrayDeque<Pair<WorkstationType, BlockPos>> = ArrayDeque()
    var reclaimStationTicks: Int = 0

    fun isLiveSession(): Boolean = state == GoalSessionState.RUNNING ||
        state == GoalSessionState.PAUSED_SURVIVAL ||
        state == GoalSessionState.RECLAIMING ||
        state == GoalSessionState.PAUSED_USER

    fun isRunning(): Boolean = state == GoalSessionState.RUNNING ||
        state == GoalSessionState.PAUSED_SURVIVAL ||
        state == GoalSessionState.RECLAIMING

    fun checkCallerAccess(caller: GoalSource): String? =
        if (caller == GoalSource.MCP && isLiveSession() && source == GoalSource.USER) {
            "Cannot modify a user-started goal from MCP"
        } else {
            null
        }

    fun effectiveConfigFor(baseConfig: PlannerConfig, targetSource: GoalSource?, runtime: GoalSessionRuntime): PlannerConfig =
        if (targetSource == GoalSource.MCP) {
            baseConfig.copy(allowHunting = baseConfig.allowHunting && runtime.canMcpHunt())
        } else {
            baseConfig
        }

    fun canResumeActiveSmelt(runtime: GoalSessionRuntime): Boolean =
        runtime.activeFurnacePos != null && plan?.activeLeaf is GoalNode.SmeltNode

    fun beginSession(
        req: GoalRequest,
        src: GoalSource,
        cfg: PlannerConfig,
        initialPlan: GoalPlanResult,
        nowMs: Long,
    ): Long {
        val id = ++sessionSeq
        sessionId = id
        source = src
        request = req
        config = cfg
        plan = initialPlan
        state = GoalSessionState.RUNNING
        activeStepDetail = null
        completedSteps = 0
        totalSteps = initialPlan.orderedLeafSteps.size
        survivalPauseCount = 0
        replanCount = 0
        healthySurvivalTicks = 0
        lastError = null
        startedAtMs = nowMs
        updatedAtMs = nowMs
        blacklistedChests.clear()
        blacklistedItems.clear()
        leafRetryCounts.clear()
        reclaimQueue.clear()
        reclaimStationTicks = 0
        return id
    }

    fun markCancelled(runtime: GoalSessionRuntime, reason: String, nowMs: Long) {
        reclaimQueue.clear()
        runtime.abortActive()
        state = GoalSessionState.CANCELLED
        activeStepDetail = reason
        updatedAtMs = nowMs
    }

    fun toSnapshot(temporaryWorkstations: Map<WorkstationType, BlockPos>): GoalStatusSnapshot {
        val activeLabel = when (state) {
            GoalSessionState.RUNNING,
            GoalSessionState.PAUSED_SURVIVAL,
            GoalSessionState.PAUSED_USER -> plan?.activeLeaf?.label
            GoalSessionState.RECLAIMING -> reclaimQueue.firstOrNull()?.let { "Reclaim ${it.first.displayName}" }
            else -> null
        }
        return GoalStatusSnapshot(
            sessionId = sessionId,
            source = source,
            state = state,
            goalLabel = request?.label.orEmpty(),
            request = request,
            plan = plan,
            activeStepLabel = activeLabel,
            activeStepDetail = activeStepDetail,
            completedSteps = completedSteps,
            totalSteps = totalSteps,
            survivalPauseCount = survivalPauseCount,
            replanCount = replanCount,
            temporaryWorkstations = LinkedHashMap(temporaryWorkstations),
            lastError = lastError,
            startedAtMs = startedAtMs,
            updatedAtMs = updatedAtMs,
        )
    }
}

private object GoalSessionLifecycle {
    fun checkResumePreconditions(
        session: SessionState,
        caller: GoalSource,
        isExternalBuildActive: () -> Boolean,
        isOpSecLocked: () -> Boolean = { false },
    ): String? = when {
        isOpSecLocked() -> OPSEC_HARDENED_LOCK_ERROR
        session.checkCallerAccess(caller) != null -> session.checkCallerAccess(caller)
        session.state != GoalSessionState.PAUSED_USER || session.request == null ->
            "No paused goal to resume."
        session.source == GoalSource.MCP && isExternalBuildActive() ->
            "An active blueprint or mine job is running; stop it before resuming."
        else -> null
    }

    fun applyResumeState(session: SessionState, runtime: GoalSessionRuntime, nowMs: Long) {
        session.healthySurvivalTicks = 0
        if (session.canResumeActiveSmelt(runtime)) {
            session.state = GoalSessionState.RUNNING
            session.activeStepDetail = "Resuming loaded furnace"
            session.updatedAtMs = nowMs
        } else if (GoalTickTransitions.replanAndAdvance(session, runtime, nowMs, fallbackError = null)) {
            session.state = GoalSessionState.RUNNING
            session.activeStepDetail = "Resumed"
            session.updatedAtMs = nowMs
        }
    }

    fun cancelPriorUserTargets(
        session: SessionState,
        runtime: GoalSessionRuntime,
        isExternalBuildActive: () -> Boolean,
        cancelExternalBuild: (String) -> Unit,
        nowMs: Long,
    ): GoalStatusSnapshot? {
        val updated = if (session.isLiveSession()) {
            session.markCancelled(runtime, "Replaced by new user goal", nowMs)
            session.toSnapshot(runtime.temporaryWorkstations)
        } else {
            null
        }
        if (isExternalBuildActive()) cancelExternalBuild("Replaced by user goal")
        return updated
    }
}

private object GoalTickTransitions {
    const val HEALTHY_RESUME_TICKS = 5

    fun checkContention(
        session: SessionState,
        source: GoalSource,
        isExternalBuildActive: () -> Boolean,
        isOpSecLocked: () -> Boolean = { false },
    ): String? = when {
        isOpSecLocked() -> OPSEC_HARDENED_LOCK_ERROR
        source != GoalSource.MCP -> null
        session.isLiveSession() && session.source == GoalSource.USER ->
            "A user-started goal is already active; wait for it to finish or cancel it manually."
        session.isLiveSession() && session.source == GoalSource.MCP ->
            "An MCP goal is already active; call cancelGoal first."
        isExternalBuildActive() ->
            "An active blueprint or mine job is running; stop it before starting a goal."
        else -> null
    }

    fun tickSession(session: SessionState, runtime: GoalSessionRuntime, currentTick: Long, nowMs: Long) {
        if (runtime.isSurvivalPreempting()) {
            handleSurvivalPreemption(session, runtime, nowMs)
            return
        }
        when (session.state) {
            GoalSessionState.PAUSED_SURVIVAL -> tickSurvivalRecovery(session, runtime, nowMs)
            GoalSessionState.RECLAIMING -> GoalReclaimHandler.tickReclaiming(session, runtime, currentTick, nowMs)
            GoalSessionState.RUNNING -> tickActiveLeaf(session, runtime, currentTick, nowMs)
            else -> Unit
        }
    }

    fun replanAndAdvance(
        session: SessionState,
        runtime: GoalSessionRuntime,
        nowMs: Long,
        fallbackError: String?,
    ): Boolean {
        val req = session.request ?: return false
        val snapshot = runtime.buildSnapshot(session.blacklistedChests, session.blacklistedItems)
        val effectiveConfig = session.effectiveConfigFor(session.config, session.source, runtime)
        val nextPlan = runtime.plan(req, snapshot, effectiveConfig)
        session.plan = nextPlan
        session.replanCount++
        session.updatedAtMs = nowMs
        if (!nextPlan.feasible) {
            val reason = GoalRetryHandler.chooseFailureReason(nextPlan, fallbackError)
            failSession(session, runtime, reason, nowMs)
            return false
        }
        if (nextPlan.alreadySatisfied) {
            GoalReclaimHandler.enterOrComplete(session, runtime, snapshot.playerPos, nowMs)
            return false
        }
        session.totalSteps = session.completedSteps + nextPlan.orderedLeafSteps.size
        return true
    }

    fun finishCompleted(session: SessionState, detail: String, nowMs: Long) {
        session.reclaimQueue.clear()
        session.state = GoalSessionState.COMPLETED
        session.totalSteps = maxOf(session.totalSteps, session.completedSteps)
        session.activeStepDetail = detail
        session.lastError = null
        session.updatedAtMs = nowMs
    }

    fun failSession(session: SessionState, runtime: GoalSessionRuntime, reason: String, nowMs: Long) {
        session.reclaimQueue.clear()
        runtime.abortActive()
        session.state = GoalSessionState.FAILED
        session.lastError = reason
        session.activeStepDetail = reason
        session.updatedAtMs = nowMs
    }

    private fun handleSurvivalPreemption(session: SessionState, runtime: GoalSessionRuntime, nowMs: Long) {
        session.healthySurvivalTicks = 0
        if (session.state == GoalSessionState.RUNNING) {
            runtime.pauseForSurvival()
            session.state = GoalSessionState.PAUSED_SURVIVAL
            session.survivalPauseCount++
            session.activeStepDetail = "Paused for SurvivalSupervisor"
            session.updatedAtMs = nowMs
        } else if (session.state == GoalSessionState.RECLAIMING) {
            session.reclaimQueue.clear()
            runtime.abortActive()
            finishCompleted(session, "Completed (skipped workstation reclaim for survival)", nowMs)
        }
    }

    private fun tickSurvivalRecovery(session: SessionState, runtime: GoalSessionRuntime, nowMs: Long) {
        session.healthySurvivalTicks++
        if (session.healthySurvivalTicks < HEALTHY_RESUME_TICKS) {
            val remaining = HEALTHY_RESUME_TICKS - session.healthySurvivalTicks
            session.activeStepDetail = "Waiting for survival clear (${remaining}t)"
            session.updatedAtMs = nowMs
            return
        }
        session.healthySurvivalTicks = 0
        if (session.canResumeActiveSmelt(runtime)) {
            session.state = GoalSessionState.RUNNING
            session.activeStepDetail = "Resuming loaded furnace after survival"
            session.updatedAtMs = nowMs
            return
        }
        val continued = replanAndAdvance(session = session, runtime = runtime, nowMs = nowMs, fallbackError = null)
        if (continued) {
            session.state = GoalSessionState.RUNNING
            session.activeStepDetail = "Resumed after survival"
            session.updatedAtMs = nowMs
        }
    }

    private fun tickActiveLeaf(session: SessionState, runtime: GoalSessionRuntime, currentTick: Long, nowMs: Long) {
        val activeLeaf = session.plan?.activeLeaf
        if (activeLeaf == null) {
            replanAndAdvance(session = session, runtime = runtime, nowMs = nowMs, fallbackError = null)
            return
        }
        when (val outcome = safeTickLeaf(runtime, activeLeaf, currentTick)) {
            is LeafTickOutcome.InProgress -> {
                session.activeStepDetail = outcome.detail
                session.updatedAtMs = nowMs
            }
            is LeafTickOutcome.Completed -> {
                session.completedSteps++
                session.leafRetryCounts.remove(GoalRetryHandler.leafRetryKey(activeLeaf))
                session.activeStepDetail = outcome.summary
                replanAndAdvance(session = session, runtime = runtime, nowMs = nowMs, fallbackError = null)
            }
            is LeafTickOutcome.Retry -> GoalRetryHandler.handleRetry(
                session = session,
                runtime = runtime,
                leaf = activeLeaf,
                outcome = outcome,
                nowMs = nowMs,
            )
            is LeafTickOutcome.Blocked -> GoalRetryHandler.handleBlocked(
                session = session,
                runtime = runtime,
                leaf = activeLeaf,
                reason = outcome.reason,
                nowMs = nowMs,
            )
        }
    }

    private fun safeTickLeaf(
        runtime: GoalSessionRuntime,
        activeLeaf: GoalNode,
        currentTick: Long,
    ): LeafTickOutcome = try {
        runtime.tickLeaf(activeLeaf, currentTick)
    } catch (error: VirtualMachineError) {
        runCatching { runtime.abortActive() }
        throw error
    } catch (t: Throwable) {
        logger.warn("[GoalTask] Executor threw while ticking '{}'", activeLeaf.label, t)
        runCatching { runtime.abortActive() }
        LeafTickOutcome.Retry("Executor error: ${t.message ?: t::class.simpleName}")
    }
}

private object GoalRetryHandler {
    const val MAX_LEAF_RETRIES = 3

    fun handleRetry(
        session: SessionState,
        runtime: GoalSessionRuntime,
        leaf: GoalNode,
        outcome: LeafTickOutcome.Retry,
        nowMs: Long,
    ) {
        val key = leafRetryKey(leaf)
        val retries = (session.leafRetryCounts[key] ?: 0) + 1
        session.leafRetryCounts[key] = retries
        if (outcome.blacklistChest != null) {
            session.blacklistedChests.add(outcome.blacklistChest)
        }
        if (outcome.blacklistChest != null || outcome.blacklistEntityId != null) {
            runtime.recordBlacklist(outcome.blacklistChest, outcome.blacklistEntityId)
        }
        if (retries >= MAX_LEAF_RETRIES) {
            handleRetryExhausted(
                session = session,
                runtime = runtime,
                leaf = leaf,
                reason = outcome.reason,
                nowMs = nowMs,
            )
            return
        }
        session.activeStepDetail = "Retrying ($retries/$MAX_LEAF_RETRIES): ${outcome.reason}"
        GoalTickTransitions.replanAndAdvance(
            session = session,
            runtime = runtime,
            nowMs = nowMs,
            fallbackError = outcome.reason,
        )
    }

    fun handleBlocked(
        session: SessionState,
        runtime: GoalSessionRuntime,
        leaf: GoalNode,
        reason: String,
        nowMs: Long,
    ) {
        if (leaf is GoalNode.WithdrawChestNode && session.blacklistedChests.add(leaf.chestKey)) {
            runtime.recordBlacklist(leaf.chestKey, null)
            GoalTickTransitions.replanAndAdvance(
                session = session,
                runtime = runtime,
                nowMs = nowMs,
                fallbackError = reason,
            )
            return
        }
        GoalTickTransitions.failSession(session, runtime, reason, nowMs)
    }

    fun chooseFailureReason(plan: GoalPlanResult, fallbackError: String?): String {
        val blocker = plan.blockers.firstOrNull()
        if (fallbackError != null && (blocker == null || blocker.contains("blacklisted", ignoreCase = true))) {
            return fallbackError
        }
        return blocker ?: fallbackError ?: "Goal is no longer feasible"
    }

    fun leafRetryKey(node: GoalNode): String = when (node) {
        is GoalNode.WithdrawChestNode ->
            "withdraw:${node.chestKey.dimensionId}:${node.chestKey.x},${node.chestKey.y},${node.chestKey.z}:${node.itemId}"
        is GoalNode.CraftNode -> "craft:${node.outputItemId}"
        is GoalNode.SmeltNode -> "smelt:${node.inputItemId}->${node.outputItemId}"
        is GoalNode.MineNode -> "mine:${node.targetItemId}"
        is GoalNode.HuntNode -> "hunt:${node.mode}:${node.targetItemId ?: node.candidateEntityTypes.joinToString(",")}"
        is GoalNode.EnsureWorkstationNode -> "station:${node.stationType.name}"
        else -> node.id
    }

    private fun handleRetryExhausted(
        session: SessionState,
        runtime: GoalSessionRuntime,
        leaf: GoalNode,
        reason: String,
        nowMs: Long,
    ) {
        session.leafRetryCounts.remove(leafRetryKey(leaf))
        if (leaf is GoalNode.WithdrawChestNode) {
            session.blacklistedChests.add(leaf.chestKey)
            runtime.recordBlacklist(leaf.chestKey, null)
            GoalTickTransitions.replanAndAdvance(
                session = session,
                runtime = runtime,
                nowMs = nowMs,
                fallbackError = reason,
            )
            return
        }
        val fallbackItem = fallbackBlacklistItem(leaf, session.request)
        val exhaustedMsg = "Step failed after $MAX_LEAF_RETRIES retries: $reason"
        if (fallbackItem != null && session.blacklistedItems.add(fallbackItem)) {
            GoalTickTransitions.replanAndAdvance(
                session = session,
                runtime = runtime,
                nowMs = nowMs,
                fallbackError = exhaustedMsg,
            )
            return
        }
        GoalTickTransitions.failSession(session, runtime, exhaustedMsg, nowMs)
    }

    private fun fallbackBlacklistItem(leaf: GoalNode, request: GoalRequest?): String? {
        val candidate = when (leaf) {
            is GoalNode.MineNode -> leaf.targetItemId
            is GoalNode.HuntNode -> leaf.targetItemId
            is GoalNode.CraftNode -> leaf.outputItemId
            is GoalNode.SmeltNode -> leaf.outputItemId
            else -> null
        } ?: return null
        val directTopLevel = (request as? GoalRequest.AcquireItem)?.itemId
            ?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        return if (directTopLevel == candidate) null else candidate
    }
}

private object GoalReclaimHandler {
    const val RECLAIM_MAX_TICKS_PER_STATION = 100
    const val RECLAIM_MAX_REACH_SQ = 4.5 * 4.5

    fun enterOrComplete(
        session: SessionState,
        runtime: GoalSessionRuntime,
        playerPos: BlockPos,
        nowMs: Long,
    ) {
        session.totalSteps = maxOf(session.totalSteps, session.completedSteps)
        val reachable = if (session.config.reclaimWorkstations) {
            runtime.temporaryWorkstations.entries
                .filter { (_, pos) -> isWithinReclaimReach(playerPos, pos) }
                .map { (type, pos) -> type to pos }
        } else {
            emptyList()
        }
        if (reachable.isEmpty()) {
            GoalTickTransitions.finishCompleted(session, "Goal completed", nowMs)
            return
        }
        session.reclaimQueue.clear()
        session.reclaimQueue.addAll(reachable)
        session.reclaimStationTicks = 0
        session.state = GoalSessionState.RECLAIMING
        session.activeStepDetail = "Reclaiming ${reachable.first().first.displayName}"
        session.updatedAtMs = nowMs
    }

    fun tickReclaiming(session: SessionState, runtime: GoalSessionRuntime, currentTick: Long, nowMs: Long) {
        val current = session.reclaimQueue.firstOrNull()
        if (current == null) {
            GoalTickTransitions.finishCompleted(session, "Goal completed", nowMs)
            return
        }
        session.reclaimStationTicks++
        if (session.reclaimStationTicks > RECLAIM_MAX_TICKS_PER_STATION) {
            runtime.abortActive()
            advanceQueue(session, removeFromWorkstations = false, runtime = runtime, nowMs = nowMs)
            return
        }
        when (val outcome = safeTickReclaim(runtime, current.second, currentTick)) {
            is LeafTickOutcome.InProgress -> {
                session.activeStepDetail = outcome.detail
                session.updatedAtMs = nowMs
            }
            is LeafTickOutcome.Completed ->
                advanceQueue(session, removeFromWorkstations = true, runtime = runtime, nowMs = nowMs)
            is LeafTickOutcome.Retry, is LeafTickOutcome.Blocked ->
                advanceQueue(session, removeFromWorkstations = false, runtime = runtime, nowMs = nowMs)
        }
    }

    private fun safeTickReclaim(
        runtime: GoalSessionRuntime,
        pos: BlockPos,
        currentTick: Long,
    ): LeafTickOutcome = try {
        runtime.tickReclaim(pos, currentTick)
    } catch (error: VirtualMachineError) {
        runCatching { runtime.abortActive() }
        throw error
    } catch (t: Throwable) {
        logger.warn("[GoalTask] Workstation reclaim threw at {}", pos, t)
        runCatching { runtime.abortActive() }
        LeafTickOutcome.Blocked("Reclaim error: ${t.message ?: t::class.simpleName}")
    }

    private fun advanceQueue(
        session: SessionState,
        removeFromWorkstations: Boolean,
        runtime: GoalSessionRuntime,
        nowMs: Long,
    ) {
        val finished = session.reclaimQueue.removeFirstOrNull()
        if (finished != null && removeFromWorkstations) {
            runtime.temporaryWorkstations.remove(finished.first)
        }
        session.reclaimStationTicks = 0
        val next = session.reclaimQueue.firstOrNull()
        if (next == null) {
            GoalTickTransitions.finishCompleted(session, "Goal completed", nowMs)
        } else {
            session.activeStepDetail = "Reclaiming ${next.first.displayName}"
            session.updatedAtMs = nowMs
        }
    }

    private fun isWithinReclaimReach(playerPos: BlockPos, stationPos: BlockPos): Boolean {
        val dx = (stationPos.x - playerPos.x).toDouble()
        val dy = (stationPos.y - playerPos.y).toDouble()
        val dz = (stationPos.z - playerPos.z).toDouble()
        return dx * dx + dy * dy + dz * dz <= RECLAIM_MAX_REACH_SQ
    }
}

internal class GoalSessionEngine(
    private val runtime: GoalSessionRuntime,
    private val isExternalBuildActive: () -> Boolean = { false },
    private val cancelExternalBuild: (String) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val isOpSecLocked: () -> Boolean = { false },
) {
    private val lock = Any()
    private val session = SessionState()

    @Volatile
    private var cachedStatus: GoalStatusSnapshot = GoalStatusSnapshot()

    fun plan(request: GoalRequest, config: PlannerConfig): GoalPlanResult {
        val snapshot = runtime.buildSnapshot(emptySet(), emptySet())
        return runtime.plan(request, snapshot, config)
    }

    fun start(request: GoalRequest, source: GoalSource, config: PlannerConfig): GoalStartResult = synchronized(lock) {
        val contention = GoalTickTransitions.checkContention(
            session = session,
            source = source,
            isExternalBuildActive = isExternalBuildActive,
            isOpSecLocked = isOpSecLocked,
        )
        if (contention != null) {
            return@synchronized GoalStartResult(started = false, status = cachedStatus, error = contention)
        }
        val snapshot = runtime.buildSnapshot(emptySet(), emptySet())
        val effectiveConfig = session.effectiveConfigFor(config, source, runtime)
        val initialPlan = runtime.plan(request, snapshot, effectiveConfig)
        if (!initialPlan.feasible) {
            val reason = initialPlan.blockers.firstOrNull() ?: "Goal is not feasible"
            return@synchronized GoalStartResult(
                started = false,
                plan = initialPlan,
                status = cachedStatus,
                error = reason,
            )
        }
        if (initialPlan.alreadySatisfied && session.isLiveSession()) {
            return@synchronized GoalStartResult(started = true, plan = initialPlan, status = cachedStatus)
        }
        val now = nowMs()
        if (!initialPlan.alreadySatisfied && source == GoalSource.USER) {
            GoalSessionLifecycle.cancelPriorUserTargets(
                session = session,
                runtime = runtime,
                isExternalBuildActive = isExternalBuildActive,
                cancelExternalBuild = cancelExternalBuild,
                nowMs = now,
            )?.let { cachedStatus = it }
        }
        val id = session.beginSession(
            req = request,
            src = source,
            cfg = config,
            initialPlan = initialPlan,
            nowMs = now,
        )
        runtime.startSession(effectiveConfig)
        if (initialPlan.alreadySatisfied) {
            GoalTickTransitions.finishCompleted(session, "Already satisfied", now)
        }
        val status = session.toSnapshot(runtime.temporaryWorkstations).also { cachedStatus = it }
        GoalStartResult(started = true, sessionId = id, plan = initialPlan, status = status)
    }

    fun tick(currentTick: Long) = synchronized(lock) {
        if (isOpSecLocked()) {
            if (session.isLiveSession()) {
                session.markCancelled(
                    runtime = runtime,
                    reason = "Locked by OpSec: Hardened AC detected — passive overlays only",
                    nowMs = nowMs(),
                )
                cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
            }
            return@synchronized
        }
        if (!session.isRunning()) return@synchronized
        GoalTickTransitions.tickSession(session, runtime, currentTick, nowMs())
        cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
    }

    fun pause(reason: String = "paused", caller: GoalSource = GoalSource.USER): GoalStartResult = synchronized(lock) {
        val denied = session.checkCallerAccess(caller)
        if (denied != null) {
            return@synchronized GoalStartResult(
                started = false,
                sessionId = session.sessionId,
                plan = session.plan,
                status = cachedStatus,
                error = denied,
            )
        }
        if (session.isRunning()) {
            session.reclaimQueue.clear()
            runtime.pauseForSurvival()
            session.state = GoalSessionState.PAUSED_USER
            session.activeStepDetail = reason
            session.updatedAtMs = nowMs()
            cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
        }
        GoalStartResult(started = true, sessionId = session.sessionId, plan = session.plan, status = cachedStatus)
    }

    fun resume(caller: GoalSource = GoalSource.USER): GoalStartResult = synchronized(lock) {
        val blocked = GoalSessionLifecycle.checkResumePreconditions(
            session = session,
            caller = caller,
            isExternalBuildActive = isExternalBuildActive,
            isOpSecLocked = isOpSecLocked,
        )
        if (blocked != null) {
            return@synchronized GoalStartResult(
                started = false,
                sessionId = session.sessionId,
                plan = session.plan,
                status = cachedStatus,
                error = blocked,
            )
        }
        if (session.source == GoalSource.USER && isExternalBuildActive()) {
            cancelExternalBuild("Resumed user goal")
        }
        GoalSessionLifecycle.applyResumeState(session, runtime, nowMs())
        val status = session.toSnapshot(runtime.temporaryWorkstations).also { cachedStatus = it }
        val resumedOk = status.state != GoalSessionState.FAILED
        GoalStartResult(
            started = resumedOk,
            sessionId = session.sessionId,
            plan = session.plan,
            status = status,
            error = if (resumedOk) null else status.lastError,
        )
    }

    fun cancel(reason: String = "cancelled", caller: GoalSource = GoalSource.USER): GoalStartResult = synchronized(lock) {
        val denied = session.checkCallerAccess(caller)
        if (denied != null) {
            return@synchronized GoalStartResult(
                started = false,
                sessionId = session.sessionId,
                plan = session.plan,
                status = cachedStatus,
                error = denied,
            )
        }
        if (session.isLiveSession()) {
            session.markCancelled(runtime, reason, nowMs())
            cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
        }
        GoalStartResult(started = true, sessionId = session.sessionId, plan = session.plan, status = cachedStatus)
    }

    fun cancelIfMcpOwned(reason: String): Boolean = synchronized(lock) {
        if (session.source == GoalSource.MCP && session.isLiveSession()) {
            session.markCancelled(runtime, reason, nowMs())
            cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
            return@synchronized true
        }
        false
    }

    fun onLifecycleReset(reason: String) = synchronized(lock) {
        if (session.isLiveSession()) {
            session.markCancelled(runtime, reason, nowMs())
            cachedStatus = session.toSnapshot(runtime.temporaryWorkstations)
        }
        runtime.temporaryWorkstations.clear()
    }

    fun statusSnapshot(): GoalStatusSnapshot = cachedStatus

    fun isRunning(): Boolean {
        val state = cachedStatus.state
        return state == GoalSessionState.RUNNING ||
            state == GoalSessionState.PAUSED_SURVIVAL ||
            state == GoalSessionState.RECLAIMING
    }
}

private object GoalControlReleaser {
    private const val GOAL_OWNER = "goal"

    fun release(closeOpenContainer: Boolean) {
        runCatching { ConflictMonitor.leases.releaseOwner(GOAL_OWNER) }
        runCatching {
            if (BaritoneService.status.owner == GOAL_OWNER) {
                BaritoneService.stop(GOAL_OWNER)
            }
        }
        if (closeOpenContainer) {
            scheduleCloseNonInventoryContainer()
        }
    }

    private fun scheduleCloseNonInventoryContainer() {
        val client = NullableBypass.mc() ?: return
        val closeAction = {
            runCatching {
                val screen = client.gui.screen()
                if (screen is AbstractContainerScreen<*> && screen !is InventoryScreen) {
                    client.player?.closeContainer()
                }
            }
        }
        if (client.isSameThread) {
            closeAction()
        } else {
            client.schedule { closeAction() }
        }
    }
}

private object LiveGoalSessionRuntime : GoalSessionRuntime {

    private val PREEMPTED_RESOURCES = setOf(
        ConflictMonitor.Resource.MOVEMENT,
        ConflictMonitor.Resource.ROTATION,
        ConflictMonitor.Resource.HOTBAR,
    )

    private val registry = GoalExecutorRegistry()
    private val fallbackWorkstations = LinkedHashMap<WorkstationType, BlockPos>()

    @Volatile
    private var activeContext: GoalExecContext? = null

    override val temporaryWorkstations: MutableMap<WorkstationType, BlockPos>
        get() = activeContext?.temporaryWorkstations ?: fallbackWorkstations

    override val activeFurnacePos: BlockPos?
        get() = activeContext?.activeFurnacePos

    override fun startSession(config: PlannerConfig) {
        fallbackWorkstations.clear()
        activeContext = GoalExecContext(
            config = config,
            rotationOwner = GoalTaskManager.rotationOwner,
        )
    }

    override fun buildSnapshot(
        blacklistedChests: Set<ChestKey>,
        blacklistedItems: Set<String>,
    ): PlannerWorldSnapshot {
        val player = runCatching { mc.player }.getOrNull()
        val level = runCatching { mc.level }.getOrNull()
        if (player == null || level == null) {
            return PlannerWorldSnapshot(
                rememberedChests = ChestMemoryStore.snapshotAll(),
                blacklistedChestKeys = blacklistedChests.toSet(),
                blacklistedItems = blacklistedItems.toSet(),
            )
        }
        val playerPos = player.blockPosition().immutable()
        val inventory = CraftingGridDriver.countPlayerInventory(player)
        return PlannerWorldSnapshot(
            dimensionId = level.dimension().identifier().toString(),
            playerPos = playerPos,
            inventoryCounts = inventory,
            equippedArmorPoints = player.armorValue,
            effectiveHealth = player.health + player.absorptionAmount,
            nearbyWorkstations = WorkstationHelper.findNearbyWorkstations(level, playerPos),
            rememberedChests = ChestMemoryStore.snapshotAll(),
            blacklistedChestKeys = blacklistedChests.toSet(),
            blacklistedItems = blacklistedItems.toSet(),
        )
    }

    override fun plan(
        request: GoalRequest,
        snapshot: PlannerWorldSnapshot,
        config: PlannerConfig,
    ): GoalPlanResult = GoalPlanner.plan(request, snapshot, config)

    override fun tickLeaf(node: GoalNode, tick: Long): LeafTickOutcome {
        val ctx = activeContext ?: return LeafTickOutcome.Blocked("Goal execution context unavailable")
        ctx.currentTick = tick
        return registry.tickLeaf(ctx, node)
    }

    override fun tickReclaim(pos: BlockPos, tick: Long): LeafTickOutcome {
        val ctx = activeContext ?: return LeafTickOutcome.Blocked("Goal execution context unavailable")
        ctx.currentTick = tick
        return WorkstationHelper.tickReclaimStation(ctx, pos)
    }

    override fun pauseForSurvival() {
        val ctx = activeContext
        if (ctx != null) {
            runCatching { registry.pauseActiveForSurvival(ctx) }
        }
        GoalControlReleaser.release(closeOpenContainer = true)
    }

    override fun abortActive() {
        val ctx = activeContext
        if (ctx != null) {
            runCatching { registry.abortActive(ctx) }
        }
        GoalControlReleaser.release(closeOpenContainer = true)
    }

    override fun isSurvivalPreempting(): Boolean {
        val survivalActive = runCatching { SurvivalSupervisor.statusSnapshot().activeAction != null }.getOrDefault(false)
        if (survivalActive || TungstenSurvivalBridge.isSurvivalSteeringActive) return true
        val pausedBySurvival = runCatching { BaritonePauseArbiter.isHeldBy(SurvivalSupervisor.PAUSE_OWNER) }
            .getOrDefault(false)
        if (pausedBySurvival) return true
        return runCatching {
            ConflictMonitor.leases.activeLeases().any { lease ->
                lease.resource in PREEMPTED_RESOURCES &&
                    lease.priority.rank > LeasePriority.AUTONOMOUS_ACTION.rank
            }
        }.getOrDefault(false)
    }

    override fun recordBlacklist(chest: ChestKey?, entityId: Int?) {
        val ctx = activeContext ?: return
        if (chest != null) ctx.blacklistedChests.add(chest)
        if (entityId != null) ctx.blacklistedEntityIds.add(entityId)
    }

    override fun canMcpHunt(): Boolean = runCatching { GoalTaskManager.canMcpHunt() }.getOrDefault(false)
}

@Suppress("TooManyFunctions")
object GoalTaskManager {

    /** Private [EventListener] carrier so [GoalTaskManager] stays out of the public `@AddonApi` surface. */
    private object EventBus : EventListener

    /** Dedicated [RotationManager] owner whose `running` mirrors [isRunning] without requiring ClickGUI enablement. */
    private object GoalRotationOwner : EventListener {
        override val running: Boolean
            get() = isRunning()
    }

    internal val rotationOwner: EventListener
        get() = GoalRotationOwner

    @Volatile
    var isExternalBuildActive: () -> Boolean = { false }

    @Volatile
    var cancelExternalBuild: (String) -> Unit = {}

    @Volatile
    var canMcpHunt: () -> Boolean = { true }

    private var tickCounter: Long = 0L

    private val engine = GoalSessionEngine(
        runtime = LiveGoalSessionRuntime,
        isExternalBuildActive = { isExternalBuildActive() },
        cancelExternalBuild = { reason -> cancelExternalBuild(reason) },
        isOpSecLocked = { OpSecHardenedLock.isLocked },
    )

    @Suppress("unused")
    private val tickHandler = EventBus.handler<GameTickEvent> {
        if (mc.isPaused) return@handler
        tickCounter++
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            engine.onLifecycleReset("Left world")
            return@handler
        }
        if (player.isDeadOrDying) {
            engine.onLifecycleReset("Player died")
            return@handler
        }
        engine.tick(tickCounter)
    }

    @Suppress("unused")
    private val disconnectHandler = EventBus.handler<DisconnectEvent> {
        engine.onLifecycleReset("Disconnected")
    }

    @Suppress("unused")
    private val worldChangeHandler = EventBus.handler<WorldChangeEvent> {
        engine.onLifecycleReset("World changed")
    }

    @Suppress("unused")
    private val shutdownHandler = EventBus.handler<ClientShutdownEvent> {
        engine.onLifecycleReset("Client shutdown")
    }

    fun plan(request: GoalRequest, configOverride: PlannerConfig? = null): GoalPlanResult =
        engine.plan(request, configOverride ?: currentConfig())

    fun start(request: GoalRequest, source: GoalSource, configOverride: PlannerConfig? = null): GoalStartResult {
        val result = engine.start(request, source, configOverride ?: currentConfig())
        if (result.started) {
            logger.info("[GoalTask] Started {} (source={}, session={})", request.label, source, result.sessionId)
        }
        return result
    }

    fun pause(reason: String = "paused", caller: GoalSource = GoalSource.USER): GoalStatusSnapshot =
        pauseForCaller(reason, caller).status ?: statusSnapshot()

    fun pauseForCaller(reason: String = "paused", caller: GoalSource = GoalSource.USER): GoalStartResult =
        engine.pause(reason, caller)

    fun resume(): GoalStartResult = engine.resume(GoalSource.USER)

    fun resumeForCaller(caller: GoalSource = GoalSource.USER): GoalStartResult = engine.resume(caller)

    fun cancel(reason: String = "cancelled", caller: GoalSource = GoalSource.USER): GoalStatusSnapshot =
        cancelForCaller(reason, caller).status ?: statusSnapshot()

    fun cancelForCaller(reason: String = "cancelled", caller: GoalSource = GoalSource.USER): GoalStartResult =
        engine.cancel(reason, caller)

    fun cancelIfMcpOwned(reason: String): Boolean = engine.cancelIfMcpOwned(reason)

    fun statusSnapshot(): GoalStatusSnapshot = engine.statusSnapshot()

    fun isRunning(): Boolean = engine.isRunning()

    fun currentConfig(): PlannerConfig = runCatching { ModuleGoalPlanner.toPlannerConfig() }.getOrElse { PlannerConfig() }
}

internal object GoalCommandRegistrar {
    private val kitSuggestions = suggestions<ClientCommandSource> {
        GoalKnowledgeCatalog.presetKitIds()
    }
    private val itemSuggestions = suggestions<ClientCommandSource> {
        listOf(
            "iron_pickaxe", "diamond_pickaxe", "stone_pickaxe", "torch", "furnace",
            "crafting_table", "white_wool", "cooked_beef", "shield", "bucket",
            "flint_and_steel", "iron_chestplate", "obsidian",
        )
    }

    fun register(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("goal") {
            exec {
                GoalCliHandlers.reportStatus(say)
                1
            }
            literal("get") {
                argument("item", ClientStringArgumentType.word(), itemSuggestions) { itemArg ->
                    optional("count", IntegerArgumentType.integer(1, 6400), default = 1) { countArg ->
                        exec { ctx ->
                            GoalCliHandlers.startItem(ctx.get(itemArg), ctx.get(countArg), say)
                            1
                        }
                    }
                }
            }
            literal("kit") {
                argument("kitId", ClientStringArgumentType.word(), kitSuggestions) { kitArg ->
                    exec { ctx ->
                        GoalCliHandlers.startKit(ctx.get(kitArg), say)
                        1
                    }
                }
            }
            literal("plan") {
                argument("item", ClientStringArgumentType.word(), itemSuggestions) { itemArg ->
                    optional("count", IntegerArgumentType.integer(1, 6400), default = 1) { countArg ->
                        exec { ctx ->
                            GoalCliHandlers.planItem(ctx.get(itemArg), ctx.get(countArg), say)
                            1
                        }
                    }
                }
            }
            registerControlSubcommands(this, say)
        }
    }

    private fun registerControlSubcommands(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("status") {
            exec {
                GoalCliHandlers.reportStatus(say)
                1
            }
        }
        scope.literal("pause") {
            exec {
                GoalCliHandlers.pause(say)
                1
            }
        }
        scope.literal("resume") {
            exec {
                GoalCliHandlers.resume(say)
                1
            }
        }
        scope.literal("cancel") {
            exec {
                GoalCliHandlers.cancel(say)
                1
            }
        }
        scope.literal("chests") {
            exec {
                GoalCliHandlers.reportChests(say)
                1
            }
            literal("clear") {
                exec {
                    GoalCliHandlers.clearChests(say)
                    1
                }
            }
        }
    }
}

private object GoalCliHandlers {
    private const val MAX_PLAN_PREVIEW_STEPS = 12
    private const val MAX_CHEST_PREVIEW_ITEMS = 4

    fun startItem(rawItem: String, count: Int, say: (Component) -> Unit) {
        val request = GoalRequest.AcquireItem(rawItem, count)
        reportStartResult(GoalTaskManager.start(request, GoalSource.USER), say)
    }

    fun startKit(kitId: String, say: (Component) -> Unit) {
        val request = GoalRequest.PresetKitGoal(kitId)
        reportStartResult(GoalTaskManager.start(request, GoalSource.USER), say)
    }

    fun planItem(rawItem: String, count: Int, say: (Component) -> Unit) {
        val result = GoalTaskManager.plan(GoalRequest.AcquireItem(rawItem, count))
        say(regular("Plan: ").append(variable(result.summaryText)))
        if (!result.feasible) {
            result.blockers.forEach { blocker -> say(markAsError("  Blocker: $blocker")) }
            return
        }
        val steps = result.orderedLeafSteps
        for ((index, step) in steps.take(MAX_PLAN_PREVIEW_STEPS).withIndex()) {
            say(regular("  ${index + 1}. ").append(variable(step.label)))
        }
        if (steps.size > MAX_PLAN_PREVIEW_STEPS) {
            say(regular("  ... and ${steps.size - MAX_PLAN_PREVIEW_STEPS} more step(s)"))
        }
    }

    fun reportStatus(say: (Component) -> Unit) {
        val status = GoalTaskManager.statusSnapshot()
        say(regular("=== Goal Planner ==="))
        val sourceText = status.source?.name ?: "none"
        say(
            regular("State: ").append(variable(status.state.name))
                .append(regular("  Source: ")).append(variable(sourceText))
                .append(regular("  Remembered chests: ")).append(variable("${ChestMemoryStore.count()}")),
        )
        if (status.goalLabel.isNotBlank()) {
            say(
                regular("Goal: ").append(variable(status.goalLabel))
                    .append(regular("  Progress: ")).append(variable("${status.completedSteps}/${status.totalSteps}")),
            )
        }
        status.activeStepLabel?.let { step ->
            val detailSuffix = status.activeStepDetail?.let { " ($it)" }.orEmpty()
            say(regular("Active step: ").append(variable("$step$detailSuffix")))
        }
        if (status.survivalPauseCount > 0 || status.replanCount > 0) {
            say(
                regular("Survival pauses: ").append(variable("${status.survivalPauseCount}"))
                    .append(regular("  Replans: ")).append(variable("${status.replanCount}")),
            )
        }
        status.lastError?.let { err -> say(markAsError("Last error: $err")) }
    }

    fun pause(say: (Component) -> Unit) {
        val status = GoalTaskManager.pause("Paused by user")
        if (status.state == GoalSessionState.PAUSED_USER) {
            say(warning("Paused goal '${status.goalLabel}'. Use '.mb goal resume' to continue."))
        } else {
            say(regular("No active goal to pause (state: ${status.state.name})."))
        }
    }

    fun resume(say: (Component) -> Unit) {
        val result = GoalTaskManager.resume()
        if (result.started) {
            say(regular("Resumed goal: ").append(variable(result.status?.goalLabel.orEmpty())))
        } else {
            say(markAsError(result.error ?: "Unable to resume goal."))
        }
    }

    fun cancel(say: (Component) -> Unit) {
        val before = GoalTaskManager.statusSnapshot()
        val after = GoalTaskManager.cancel("Cancelled by user")
        val wasActive = before.state == GoalSessionState.RUNNING ||
            before.state == GoalSessionState.PAUSED_SURVIVAL ||
            before.state == GoalSessionState.RECLAIMING ||
            before.state == GoalSessionState.PAUSED_USER
        if (!wasActive) {
            say(regular("No active goal to cancel."))
        } else {
            say(warning("Cancelled goal '${after.goalLabel}'."))
        }
    }

    fun reportChests(say: (Component) -> Unit) {
        val chests = ChestMemoryStore.snapshotAll()
        if (chests.isEmpty()) {
            say(regular("Remembered chests: none (open containers in-world to remember them)."))
            return
        }
        say(regular("=== Remembered Chests (${chests.size}) ==="))
        for (chest in chests) {
            val preview = chest.itemCounts.entries
                .asSequence()
                .sortedByDescending { it.value }
                .take(MAX_CHEST_PREVIEW_ITEMS)
                .joinToString(", ") { (id, qty) -> "${qty}x ${id.substringAfter(':')}" }
                .ifEmpty { "empty" }
            val key = chest.key
            say(
                variable("  (${key.x}, ${key.y}, ${key.z}) [${key.dimensionId.substringAfter(':')}] ")
                    .append(regular(preview)),
            )
        }
    }

    fun clearChests(say: (Component) -> Unit) {
        val count = ChestMemoryStore.count()
        ChestMemoryStore.clear()
        say(regular("Cleared ").append(variable("$count")).append(regular(" remembered chest(s).")))
    }

    private fun reportStartResult(result: GoalStartResult, say: (Component) -> Unit) {
        if (!result.started) {
            say(markAsError(result.error ?: "Unable to start goal."))
            return
        }
        val plan = result.plan
        if (plan != null && plan.alreadySatisfied) {
            say(regular("Goal already satisfied: ").append(variable(plan.request.label)))
            return
        }
        say(
            regular("Started goal: ").append(variable(result.status?.goalLabel.orEmpty()))
                .append(regular(" (${plan?.orderedLeafSteps?.size ?: 0} steps, next: ${plan?.activeLeaf?.label ?: "done"})")),
        )
    }
}
