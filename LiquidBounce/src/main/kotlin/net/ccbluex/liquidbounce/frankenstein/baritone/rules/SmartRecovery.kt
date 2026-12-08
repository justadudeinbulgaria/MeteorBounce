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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.anticheat.TeleportFilterResult
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.Relative
import kotlin.math.sqrt

sealed interface RecoveryAction {
    data object None : RecoveryAction

    data class MarkAndReplan(
        val x: Int,
        val y: Int,
        val z: Int,
        val suppressRiskyMoves: Boolean,
        val reason: String,
    ) : RecoveryAction

    /** Plan again from here and mark nothing: the way ahead is not known to be bad */
    data class Replan(val suppressRiskyMoves: Boolean, val reason: String) : RecoveryAction
}

/**
 * Pure lagback & movement-stall tracker. A lagback marks the waypoint ahead and replans; a stall only replans.
 *
 * Distinguishes anti-cheat rubberbands (`0.5..32.0` blocks during active unpaused ground pathing
 * after world settle) from world joins, portal teleports, tiny nudges, and paused tasks.
 */
class LagbackTracker {

    private val recentLagbacks = ArrayDeque<Long>()
    private var suppressUntilMs: Long = 0L

    private var anchorX: Double = Double.NaN
    private var anchorY: Double = Double.NaN
    private var anchorZ: Double = Double.NaN
    private var stallTicks: Int = 0
    private var lastStallTriggerMs: Long = Long.MIN_VALUE / 2

    var totalLagbacks: Int = 0
        private set

    /**
     * Evaluates a teleport after [TeleportContextFilter] classification so legitimate server
     * teleports (ender pearls, chorus fruit, respawns, bed wakes, dimension switches) are never
     * misclassified as anti-cheat setbacks.
     */
    fun onFilteredTeleport(
        filterResult: TeleportFilterResult?,
        setbackDist: Double,
        activeUnpaused: Boolean,
        ticksSinceWorldChange: Int,
        ahead: Triple<Int, Int, Int>,
        nowMs: Long,
    ): RecoveryAction {
        if (filterResult != null && !filterResult.isRealSetback) return RecoveryAction.None
        return onTeleport(
            setbackDist = setbackDist,
            activeUnpaused = activeUnpaused,
            ticksSinceWorldChange = ticksSinceWorldChange,
            aheadX = ahead.first,
            aheadY = ahead.second,
            aheadZ = ahead.third,
            nowMs = nowMs,
        )
    }

    fun onTeleport(
        setbackDist: Double,
        activeUnpaused: Boolean,
        ticksSinceWorldChange: Int,
        aheadX: Int,
        aheadY: Int,
        aheadZ: Int,
        nowMs: Long,
    ): RecoveryAction {
        if (!activeUnpaused || ticksSinceWorldChange < WORLD_SETTLE_TICKS) return RecoveryAction.None
        if (!setbackDist.isFinite() || setbackDist < MIN_SETBACK_DIST || setbackDist > MAX_SETBACK_DIST) {
            return RecoveryAction.None
        }

        totalLagbacks++
        while (recentLagbacks.isNotEmpty() && nowMs - recentLagbacks.first() > LAGBACK_WINDOW_MS) {
            recentLagbacks.removeFirst()
        }
        recentLagbacks.addLast(nowMs)

        if (recentLagbacks.size >= SUPPRESS_THRESHOLD) {
            suppressUntilMs = maxOf(suppressUntilMs, nowMs + SUPPRESS_DURATION_MS)
        }
        resetStallAnchor()
        val suppressing = isSuppressingLinks(nowMs)
        return RecoveryAction.MarkAndReplan(
            x = aheadX,
            y = aheadY,
            z = aheadZ,
            suppressRiskyMoves = suppressing,
            reason = if (suppressing) "Repeated lagback — disabling risky moves & rerouting" else "Lagback detected — rerouting",
        )
    }

    fun onTick(
        x: Double,
        y: Double,
        z: Double,
        activeUnpausedWalk: Boolean,
        hasUpcomingPath: Boolean,
        nowMs: Long,
    ): RecoveryAction {
        if (!activeUnpausedWalk || !hasUpcomingPath) {
            resetStallAnchor()
            return RecoveryAction.None
        }
        if (anchorX.isNaN()) {
            anchorX = x
            anchorY = y
            anchorZ = z
            stallTicks = 1
            return RecoveryAction.None
        }
        val dx = x - anchorX
        val dy = y - anchorY
        val dz = z - anchorZ
        if (dx * dx + dy * dy + dz * dz >= STALL_PROGRESS_SQ) {
            anchorX = x
            anchorY = y
            anchorZ = z
            stallTicks = 1
            return RecoveryAction.None
        }
        stallTicks++
        if (stallTicks >= STALL_TICKS && nowMs - lastStallTriggerMs >= STALL_COOLDOWN_MS) {
            anchorX = x
            anchorY = y
            anchorZ = z
            stallTicks = 0
            lastStallTriggerMs = nowMs
            // No avoid zone on the waypoint ahead: that is for setbacks, where the server refused the move.
            // A stall has many causes, and a zone on the only way on makes the next plan stall before it too
            return RecoveryAction.Replan(
                suppressRiskyMoves = isSuppressingLinks(nowMs),
                reason = "Movement stall detected — replanning",
            )
        }
        return RecoveryAction.None
    }

    fun isSuppressingLinks(nowMs: Long): Boolean = nowMs < suppressUntilMs

    val activeSuppressionUntilMs: Long get() = suppressUntilMs

    fun reset() {
        recentLagbacks.clear()
        suppressUntilMs = 0L
        totalLagbacks = 0
        lastStallTriggerMs = Long.MIN_VALUE / 2
        resetStallAnchor()
    }

    private fun resetStallAnchor() {
        anchorX = Double.NaN
        anchorY = Double.NaN
        anchorZ = Double.NaN
        stallTicks = 0
    }

    companion object {
        internal const val MIN_SETBACK_DIST = 0.5
        private const val MAX_SETBACK_DIST = 32.0
        private const val WORLD_SETTLE_TICKS = 40
        private const val LAGBACK_WINDOW_MS = 15_000L
        private const val SUPPRESS_THRESHOLD = 2
        private const val SUPPRESS_DURATION_MS = 30_000L
        private const val STALL_TICKS = 60
        private const val STALL_PROGRESS_SQ = 0.6 * 0.6
        private const val STALL_COOLDOWN_MS = 5_000L
    }
}

/**
 * Self-healing lagback and movement-stall recovery for Baritone ground pathing.
 */
internal object SmartRecovery : EventListener {

    private const val RECOVERY_ZONE_TTL_MS = 45_000L
    private const val RECOVERY_ZONE_RADIUS = 2
    private const val RECOVERY_ZONE_COST = 25.0
    private val RISKY_LINKS = setOf("step", "waterWalk")

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) clearSuppression()
        }

    private val tracker = LagbackTracker()
    private var ticksSinceWorldChange = 0
    private var wasSuppressing = false

    val lagbackCount: Int get() = tracker.totalLagbacks
    val activeSuppressionUntilMs: Long get() = tracker.activeSuppressionUntilMs

    fun suppressedNow(nowMs: Long = System.currentTimeMillis()): Boolean = tracker.isSuppressingLinks(nowMs)

    fun reset() {
        tracker.reset()
        clearSuppression()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (!enabled || !ModuleBaritone.running || OpSecHardenedLock.isLocked ||
            event.origin != TransferOrigin.INCOMING
        ) {
            return@handler
        }
        val packet = event.packet as? ClientboundPlayerPositionPacket ?: return@handler
        val playerNow = mc.player ?: return@handler
        val preX = playerNow.x
        val preY = playerNow.y
        val preZ = playerNow.z
        val change = packet.change
        val relatives = packet.relatives
        val targetX = if (Relative.X in relatives) preX + change.position.x else change.position.x
        val targetY = if (Relative.Y in relatives) preY + change.position.y else change.position.y
        val targetZ = if (Relative.Z in relatives) preZ + change.position.z else change.position.z
        val dx = targetX - preX
        val dy = targetY - preY
        val dz = targetZ - preZ
        val setbackDist = sqrt(dx * dx + dy * dy + dz * dz)
        if (!setbackDist.isFinite() || setbackDist < LagbackTracker.MIN_SETBACK_DIST) return@handler

        val filterResult = AntiCheatService.classifyPositionPacket(packet)
        if (filterResult != null && !filterResult.isRealSetback) return@handler

        mc.execute {
            if (mc.player == null || mc.level == null || !ModuleBaritone.running || OpSecHardenedLock.isLocked) {
                return@execute
            }
            val status = BaritoneService.status
            val activeUnpaused = isGroundWalkActive(status)
            val ahead = aheadBlock()
            val now = System.currentTimeMillis()
            val action = tracker.onFilteredTeleport(
                filterResult = filterResult,
                setbackDist = setbackDist,
                activeUnpaused = activeUnpaused,
                ticksSinceWorldChange = ticksSinceWorldChange,
                ahead = Triple(ahead.x, ahead.y, ahead.z),
                nowMs = now,
            )
            applyAction(action, now)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!enabled || !ModuleBaritone.running || OpSecHardenedLock.isLocked) {
            if (wasSuppressing || AwarenessService.suppressedLinks.isNotEmpty() ||
                RuleOverrides.layerSettings["recovery"].orEmpty().isNotEmpty()
            ) {
                clearSuppression()
            }
            return@handler
        }
        val player = mc.player
        if (player == null || mc.level == null) return@handler
        ticksSinceWorldChange++
        val now = System.currentTimeMillis()
        syncSuppression(now)

        val status = BaritoneService.status
        val activeWalk = isGroundWalkActive(status) && mc.gameMode?.isDestroying != true
        val hasPath = activeWalk &&
            (TungstenEngine.upcomingWaypoints(1).isNotEmpty() || BaritoneService.upcomingPath(1).isNotEmpty())
        val action = tracker.onTick(
            x = player.x,
            y = player.y,
            z = player.z,
            activeUnpausedWalk = activeWalk,
            hasUpcomingPath = hasPath,
            nowMs = now,
        )
        applyAction(action, now)
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        ticksSinceWorldChange = 0
        reset()
    }

    private fun isGroundWalkActive(status: net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneStatus): Boolean =
        (TungstenEngine.ownsGroundMovement || Progress.counts(status.process, status.pausedBy.isNotEmpty())) &&
            status.pausedBy.isEmpty() &&
            status.process != BaritoneProcess.ELYTRA &&
            !ElytraPilot.active &&
            !BoatPilot.active

    private fun aheadBlock() =
        TungstenEngine.upcomingWaypoints(3).ifEmpty { BaritoneService.upcomingPath(3) }.let { path ->
            path.getOrNull(1) ?: path.firstOrNull() ?: mc.player!!.blockPosition()
        }

    private fun applyAction(action: RecoveryAction, nowMs: Long) {
        val reason = when (action) {
            RecoveryAction.None -> return
            is RecoveryAction.MarkAndReplan -> action.reason.also { markAhead(action, nowMs) }
            is RecoveryAction.Replan -> action.reason
        }
        syncSuppression(nowMs)
        RulesService.rebuildField()
        TungstenEngine.onRubberbandReset()
        BaritoneService.replanIfSafe()
        notification("Baritone recovery", reason, NotificationEvent.Severity.INFO)
    }

    /** A short-lived avoid zone on the waypoint a setback happened before, so the next plan goes around it */
    private fun markAhead(action: RecoveryAction.MarkAndReplan, nowMs: Long) {
        val source = "recovery:${action.x},${action.y},${action.z}"
        val zone = Zone.sphere(
            id = "recovery-${source.hashCode()}",
            name = "Recovery (${action.x}, ${action.y}, ${action.z})",
            dimension = RulesService.dimension,
            cx = action.x,
            cy = action.y,
            cz = action.z,
            radius = RECOVERY_ZONE_RADIUS,
            mode = ZoneMode.AVOID,
            cost = RECOVERY_ZONE_COST,
        )
        RuleEngine.marked.mark(source, zone, nowMs, customTtlMs = RECOVERY_ZONE_TTL_MS)
    }

    private fun syncSuppression(nowMs: Long) {
        val suppressing = tracker.isSuppressingLinks(nowMs)
        if (suppressing == wasSuppressing) return
        wasSuppressing = suppressing
        if (suppressing) {
            RuleOverrides.setLayer("recovery", mapOf("allowParkour" to { "false" }))
            AwarenessService.suppressedLinks = RISKY_LINKS
            RuleOverrides.reconcile()
        } else {
            clearSuppression()
        }
    }

    private fun clearSuppression() {
        wasSuppressing = false
        RuleOverrides.setLayer("recovery", emptyMap())
        if (AwarenessService.suppressedLinks.isNotEmpty()) {
            AwarenessService.suppressedLinks = emptySet()
        }
        RuleOverrides.reconcile()
    }
}
