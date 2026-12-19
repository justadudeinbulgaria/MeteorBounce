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

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** Where the player stands and how far along the current plan they are, as seen by a replan */
internal data class ReplanView(
    val target: InterceptedBaritoneTarget,
    val currentIndex: Int,
    val nearPartialEnd: Boolean,
    val x: Double,
    val y: Double,
    val z: Double,
    /** Ticks since the player last passed a waypoint of the current plan ([PlanProgress]) */
    val stalledTicks: Int = 0,
)

/** Pure rules for when [TungstenEngine] asks the native macro planner for a ground route and which route it keeps */
@Suppress("TooManyFunctions")
internal object GroundPlanPolicy {

    /**
     * Feet-to-node Y lift matching native `MacroPlanner` (`RouteHazards.hpp:101`): lifts feet standing on
     * bottom slabs (`y + 0.5`), 5+ snow layers, enchanting tables, soul sand (`y + 0.875`), mud, and chests
     * onto `cy = y + 1` so the planner treats that block as floor support instead of a feet obstruction.
     */
    private const val FEET_EPSILON = 0.5001

    /** Number of upcoming waypoints checked for live block-edit route invalidation */
    private const val ROUTE_EDIT_LOOKAHEAD = 32

    /** A partial replan must end at least this much closer to the goal to replace a partial route */
    private const val MIN_GOAL_GAIN = 1.0

    /** Squared distance from the remaining route beyond which the player counts as off it */
    private const val OFF_ROUTE_DIST_SQ = 9.0
    private const val OFF_ROUTE_SCAN = 8

    /**
     * Ticks without passing a waypoint after which the kept route counts as no longer usable (something new blocks
     * it: a placed block, a closed door, fallen gravel) and a replan replaces it whatever it reaches
     */
    const val STALL_TICKS = 30

    fun plannerFeetY(y: Double): Int = floor(y + FEET_EPSILON).toInt()

    /**
     * A replan needs a grounded start node (in the air the start cell has no floor) and must not swap the plan
     * under a running block step, whose completion advances the plan it was built from.
     */
    fun shouldDeferReplan(isInitialPlan: Boolean, stepActive: Boolean, grounded: Boolean): Boolean =
        !grounded || (stepActive && !isInitialPlan)

    /**
     * Keeps a complete route over a weaker partial one: a partial result only wins when the player left the route,
     * stopped making progress along it, the current partial route is nearly used up, or it ends measurably closer
     * to the goal.
     */
    fun shouldAdoptReplan(current: MacroPlanData?, computed: MacroPlanData?, view: ReplanView): Boolean = when {
        computed == null || computed.waypoints.isEmpty() -> false
        current == null || current.waypoints.isEmpty() || computed.reachedGoal -> true
        view.stalledTicks >= STALL_TICKS || isOffRoute(current, view) -> true
        current.reachedGoal -> false
        view.nearPartialEnd -> true
        else -> endDistance(computed, view.target) < endDistance(current, view.target) - MIN_GOAL_GAIN
    }

    /**
     * A kept complete route that the player still follows needs no periodic replan: [shouldAdoptReplan] would only
     * take a partial result on a stall or off-route, both known before the planner call, so the call is skipped.
     */
    fun shouldSkipPeriodicReplan(current: MacroPlanData?, view: ReplanView): Boolean =
        current != null && current.waypoints.isNotEmpty() && current.reachedGoal &&
            view.stalledTicks < STALL_TICKS && !isOffRoute(current, view)

    /**
     * True when a kept plan has stalled for `>= 2 * STALL_TICKS` and the native replan returned no
     * waypoints (`null` or empty [MacroPlanData.waypoints]), so the caller must drop it to recover/yield.
     */
    fun shouldDropStalledPlan(
        current: MacroPlanData?,
        computed: MacroPlanData?,
        stalledTicks: Int,
    ): Boolean = current != null &&
        (computed == null || computed.waypoints.isEmpty()) &&
        stalledTicks >= STALL_TICKS * 2

    /**
     * The plan index after a block step completed; a plan the step was not built from is re-matched instead.
     * Advances to [planSize] when the final waypoint completes so `waypoints.getOrNull(index)` becomes `null`
     * instead of re-instantiating the completed final [BlockMovementStep] in an infinite loop.
     */
    fun indexAfterStepCompleted(samePlan: Boolean, currentIndex: Int, planSize: Int, closestIndex: Int): Int =
        if (samePlan) (currentIndex + 1).coerceAtMost(planSize.coerceAtLeast(0)) else closestIndex

    /**
     * The native search already limits placements per branch to the hotbar count; this safety net (also covering an
     * older native binary that ignores the count) cuts the plan before the first placement the hotbar cannot pay
     * for and marks it partial so it is replanned near its end.
     */
    fun clampToPlacementBudget(plan: MacroPlanData, budget: Int): MacroPlanData {
        var placements = 0
        val cut = plan.waypoints.indexOfFirst { it.placePos != null && ++placements > budget }
        if (cut < 0) return plan
        return plan.copy(waypoints = plan.waypoints.subList(0, cut), reachedGoal = false, isPartial = true)
    }

    /**
     * The order a plan is made in. The danger snapshot is shared: the controller's view sends an avoid zone the
     * current route crosses as free, and a plan made on it would take such a zone as free along its whole length.
     * So the planner's view (every zone at full cost) is synced first, native plans inside [plan] on that snapshot,
     * [adopt] takes or rejects the result, and the controller's view comes back along the route adopted or kept,
     * before this tick's warm start and step, also when the planner call throws.
     *
     * @return the plan [adopt] took, null when it kept the old one
     */
    inline fun <P : Any> planThenRestore(
        syncPlannerView: () -> Unit,
        plan: () -> P?,
        adopt: (P?) -> Boolean,
        syncControllerView: () -> Unit,
    ): P? {
        syncPlannerView()
        try {
            val computed = plan()
            return computed.takeIf { adopt(it) }
        } finally {
            syncControllerView()
        }
    }

    /**
     * Returns true when a world block delta at [pos] intersects or is directly adjacent to the remaining
     * portion of [plan] from [currentWaypointIndex], including planned floor/head cells and break/place targets.
     */
    fun isBlockEditNearRoute(
        plan: MacroPlanData?,
        currentWaypointIndex: Int,
        pos: BlockPos,
        lookahead: Int = ROUTE_EDIT_LOOKAHEAD,
    ): Boolean {
        val wps = plan?.waypoints ?: return false
        if (wps.isEmpty()) return false
        val from = (currentWaypointIndex - 1).coerceIn(0, wps.lastIndex)
        val to = minOf(wps.lastIndex, from + lookahead)
        for (i in from..to) {
            val wp = wps[i]
            val nearBodyOrFloor = abs(pos.x - wp.x) <= 1 &&
                abs(pos.z - wp.z) <= 1 &&
                pos.y in (wp.y - 1)..(wp.y + 2)
            if (nearBodyOrFloor || wp.placePos == pos || pos in wp.toBreak) {
                return true
            }
        }
        return false
    }

    private fun isOffRoute(plan: MacroPlanData, view: ReplanView): Boolean {
        val wps = plan.waypoints
        val from = (view.currentIndex - 1).coerceIn(0, wps.lastIndex)
        val to = minOf(wps.lastIndex, from + OFF_ROUTE_SCAN)
        return (from..to).none { i ->
            val wp = wps[i]
            val dx = wp.x + 0.5 - view.x
            val dy = wp.y - view.y
            val dz = wp.z + 0.5 - view.z
            dx * dx + dy * dy + dz * dz <= OFF_ROUTE_DIST_SQ
        }
    }

    private fun endDistance(plan: MacroPlanData, target: InterceptedBaritoneTarget): Double {
        val end = plan.waypoints.last()
        val dx = (target.x - end.x).toDouble()
        val dy = (target.y - end.y).toDouble()
        val dz = (target.z - end.z).toDouble()
        return when (target.kind) {
            MacroGoalKind.XZ_COLUMN -> hypot(dx, dz)
            MacroGoalKind.Y_LEVEL -> abs(dy)
            MacroGoalKind.EXACT_BLOCK, MacroGoalKind.NEAR_RADIUS -> sqrt(dx * dx + dy * dy + dz * dz)
        }
    }
}

/**
 * Tracks both waypoint progress ([observe] / [stalledTicks]) and spatial progress ([observePosition] /
 * [spatialStalledTicks]) so repeated replans that oscillate around the same obstacle cannot reset stall
 * detection forever, and paused ticks ([pauseTick]) or fresh goals ([reset]) never cause premature expiry.
 */
internal class PlanProgress {
    private var plan: MacroPlanData? = null
    private var index = -1
    private var since = 0
    private var anchorX = Double.NaN
    private var anchorY = Double.NaN
    private var anchorZ = Double.NaN
    private var spatialSince = 0
    private var hasSpatialAnchor = false
    private var lastPauseTick = Int.MIN_VALUE

    fun reset(tick: Int) {
        plan = null
        index = -1
        since = tick
        anchorX = Double.NaN
        anchorY = Double.NaN
        anchorZ = Double.NaN
        spatialSince = tick
        hasSpatialAnchor = false
        lastPauseTick = Int.MIN_VALUE
    }

    fun pauseTick(tick: Int) {
        val delta = if (lastPauseTick == Int.MIN_VALUE) 1 else (tick - lastPauseTick).coerceAtLeast(0)
        lastPauseTick = tick
        since = (since + delta).coerceAtMost(tick)
        if (hasSpatialAnchor) {
            spatialSince = (spatialSince + delta).coerceAtMost(tick)
        } else {
            spatialSince = tick
        }
    }

    fun observe(plan: MacroPlanData?, index: Int, tick: Int) {
        lastPauseTick = Int.MIN_VALUE
        if (plan === this.plan && index == this.index) return
        this.plan = plan
        this.index = index
        since = tick
    }

    fun observePosition(x: Double, y: Double, z: Double, tick: Int) {
        if (!hasSpatialAnchor) {
            resetPositionAnchor(x, y, z, tick)
            return
        }
        val dx = x - anchorX
        val dy = y - anchorY
        val dz = z - anchorZ
        if (dx * dx + dy * dy + dz * dz >= SPATIAL_PROGRESS_DIST_SQ) {
            resetPositionAnchor(x, y, z, tick)
        }
    }

    fun resetPositionAnchor(x: Double, y: Double, z: Double, tick: Int) {
        anchorX = x
        anchorY = y
        anchorZ = z
        spatialSince = tick
        hasSpatialAnchor = true
    }

    fun stalledTicks(tick: Int): Int = (tick - since).coerceAtLeast(0)

    fun spatialStalledTicks(tick: Int): Int =
        if (hasSpatialAnchor) (tick - spatialSince).coerceAtLeast(0) else 0

    fun effectiveStalledTicks(tick: Int): Int = maxOf(stalledTicks(tick), spatialStalledTicks(tick))

    companion object {
        private const val SPATIAL_PROGRESS_DIST = 1.25
        private const val SPATIAL_PROGRESS_DIST_SQ = SPATIAL_PROGRESS_DIST * SPATIAL_PROGRESS_DIST
    }
}

/**
 * Backoff for a failed initial plan: the first attempt runs at once, each retry waits twice as long as the one
 * before, up to [MAX_DELAY_TICKS], so an unreachable goal costs one planner call every few seconds, not every tick.
 */
internal class InitialPlanBackoff {
    var failures = 0
        private set
    private var nextAttemptTick = Int.MIN_VALUE

    /** True until the first attempt for the current goal failed; only that attempt re-packs the neighbourhood */
    val firstAttempt: Boolean get() = failures == 0

    val statusLabel: String? get() = if (failures > 0) "NO_ROUTE" else null

    fun ready(tick: Int): Boolean = tick >= nextAttemptTick

    fun recordFailure(tick: Int) {
        failures++
        val delay = (BASE_DELAY_TICKS shl (failures - 1).coerceAtMost(MAX_SHIFT)).coerceAtMost(MAX_DELAY_TICKS)
        nextAttemptTick = tick + delay
    }

    fun reset() {
        failures = 0
        nextAttemptTick = Int.MIN_VALUE
    }

    companion object {
        const val BASE_DELAY_TICKS = 5
        const val MAX_DELAY_TICKS = 80
        private const val MAX_SHIFT = 8
    }
}
