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
package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraNative
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotItems
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotMachine
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotWorld
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** Snapshot of distance, gear, and world safety evaluated by [SmartTravel.decide]. */
data class TravelContext(
    val horizontalDistance: Double,
    val elytraMinDistance: Int,
    val elytraNativeAvailable: Boolean,
    val baritoneModuleEnabled: Boolean,
    val wornElytraPercent: Int,
    val bestSpareElytraPercent: Int,
    val autoEquipElytra: Boolean,
    val hotbarFireworks: Int,
    val totalFireworks: Int,
    val canReachTakeoff: Boolean,
    val criticalDanger: Boolean,
)

sealed interface TravelDecision {
    data class ElytraThenWalk(
        val needEquipElytra: Boolean,
        val needHotbarFireworks: Boolean,
        val estimatedRockets: Int,
    ) : TravelDecision

    data class GroundOrBoat(val reason: String) : TravelDecision
}

/**
 * Pure multi-modal travel planner deciding between ground/boat pathing and all-dimension
 * [net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot] flight + final-mile ground handoff.
 */
object SmartTravel {

    const val MIN_ELYTRA_PERCENT = 16
    private const val BLOCKS_PER_ROCKET = 65.0
    private const val ROCKET_RESERVE = 3
    private const val FINAL_WALK_MAX_HORIZ = 192.0

    fun estimatedRockets(horizontalDistance: Double): Int =
        ceil(horizontalDistance.coerceAtLeast(0.0) / BLOCKS_PER_ROCKET).toInt() + ROCKET_RESERVE

    @Suppress("ReturnCount")
    fun decide(ctx: TravelContext): TravelDecision {
        if (!ctx.baritoneModuleEnabled) return TravelDecision.GroundOrBoat("Baritone module disabled")
        if (ctx.criticalDanger) return TravelDecision.GroundOrBoat("critical danger active")
        if (ctx.horizontalDistance < ctx.elytraMinDistance) {
            return TravelDecision.GroundOrBoat("distance below elytra threshold")
        }
        if (!ctx.elytraNativeAvailable) return TravelDecision.GroundOrBoat("native elytra pathfinder unavailable")

        val wornReady = ctx.wornElytraPercent >= MIN_ELYTRA_PERCENT
        val spareReady = ctx.autoEquipElytra && ctx.bestSpareElytraPercent >= MIN_ELYTRA_PERCENT
        if (!wornReady && !spareReady) return TravelDecision.GroundOrBoat("no usable elytra")

        val neededRockets = estimatedRockets(ctx.horizontalDistance)
        val availableRockets = if (ctx.autoEquipElytra) ctx.totalFireworks else ctx.hotbarFireworks
        if (availableRockets < neededRockets) {
            return TravelDecision.GroundOrBoat("insufficient fireworks ($availableRockets/$neededRockets)")
        }
        if (!ctx.canReachTakeoff) return TravelDecision.GroundOrBoat("no reachable takeoff spot")

        val needHotbar = ctx.hotbarFireworks < neededRockets && ctx.totalFireworks > ctx.hotbarFireworks
        return TravelDecision.ElytraThenWalk(
            needEquipElytra = !wornReady,
            needHotbarFireworks = needHotbar,
            estimatedRockets = neededRockets,
        )
    }

    fun shouldChainFinalWalk(
        reachedFlight: Boolean,
        landedEarly: Boolean = false,
        cancelledOrHardFailed: Boolean,
        atGoalBlock: Boolean = false,
        distToGoalHoriz: Double,
        goalAbove: Double = 0.0,
    ): Boolean {
        if (cancelledOrHardFailed) return false
        if (!reachedFlight && !landedEarly) return false
        if (atGoalBlock) return false
        // Far under the goal is no walk: a tower to climb, not a last few blocks. A goal below is (the walk digs down)
        return distToGoalHoriz <= FINAL_WALK_MAX_HORIZ && goalAbove < PilotMachine.LAND_DISTANCE
    }

    /** How far [goal] is above a landing at [playerY] (negative below it); a goal without a height is level */
    internal fun goalAbove(goal: BaritoneGoal, playerY: Double): Double = when (goal) {
        is BaritoneGoal.Block -> goal.y - playerY
        is BaritoneGoal.XZ, is BaritoneGoal.Y -> 0.0
    }
}

/** The action feed line for an elytra flight that travel started: what it equipped and staged first. */
internal fun travelActionText(equipped: Boolean, stagedRockets: Int): String {
    val parts = listOfNotNull(
        "Elytra equipped".takeIf { equipped },
        "$stagedRockets rockets staged".takeIf { stagedRockets > 0 },
    )
    return parts.joinToString(", ").ifEmpty { "Elytra flight started" }
}

/** How long a final walk that was handed to Baritone still counts as pending (the Cruise leg hold). */
internal const val FINAL_WALK_HANDOFF_MS = 3000L

/**
 * A final walk was handed to Baritone at [handoffAtMs] (0: none) and may not be under way yet. The
 * hand-off happens while the pilot is still active, so nothing may drive for a tick or two after it.
 */
internal fun finalWalkHandoffRecent(handoffAtMs: Long, nowMs: Long): Boolean =
    handoffAtMs != 0L && nowMs - handoffAtMs < FINAL_WALK_HANDOFF_MS

/**
 * Coordinates multi-modal travel: stages Elytra/fireworks when needed, launches `ElytraPilot`,
 * and chains final-mile Baritone ground `goto` upon landing near the destination.
 */
internal object SmartTravelCoordinator : EventListener {

    internal const val OWNER = "smart"

    private const val TAKEOFF_HEADROOM_MIN = 4
    private const val TAKEOFF_SEARCH_RADIUS = 32
    private const val EXACT_CENTER_TOLERANCE = 0.6

    private data class PendingFinalWalk(val goal: BaritoneGoal, val owner: String)

    @Volatile
    private var pending: PendingFinalWalk? = null

    /** The last [travel] call launched a flight (it did not take the ground) and that flight has not ended */
    internal val flightLaunched: Boolean get() = pending != null

    /** When the final walk was handed to Baritone; 0 when none was, or it has been seen under way. */
    @Volatile
    private var finalWalkHandoffAtMs = 0L

    /**
     * A ground walk to the goal follows the flight: the trip has another leg (read by Cruise). True
     * during the flight, and after it until the walk is seen under way ([finalWalkUnderWay]) or
     * [FINAL_WALK_HANDOFF_MS] have passed.
     */
    internal val hasPendingFinalWalk: Boolean
        get() = pending != null || finalWalkHandoffRecent(finalWalkHandoffAtMs, System.currentTimeMillis())

    /** The walk that followed the flight drives now: the hand-off is over, a short walk leaves no hold behind. */
    internal fun finalWalkUnderWay() {
        finalWalkHandoffAtMs = 0L
    }

    /** The current flight was started by the gated goto upgrade while Smart Automation was on */
    @Volatile
    internal var automationFlight = false

    fun register() {
        // Touching the object registers its EventListener handlers
    }

    fun cancel() {
        pending = null
        finalWalkHandoffAtMs = 0L
    }

    internal fun setPendingForTest(goal: BaritoneGoal, owner: String = BaritoneService.OWNER_USER) {
        pending = PendingFinalWalk(goal, owner)
    }

    /** [report]: the gated goto upgrade asked, so a launch goes to the action feed; a typed `.b smart` does not */
    fun travel(goal: BaritoneGoal, owner: String = BaritoneService.OWNER_USER, report: Boolean = false): Boolean {
        pending = null
        finalWalkHandoffAtMs = 0L
        val player = mc.player ?: return BaritoneService.goto(goal, owner, allowSmartUpgrade = false)
        val level = mc.level ?: return BaritoneService.goto(goal, owner, allowSmartUpgrade = false)
        val (goalX, goalZ) = when (goal) {
            is BaritoneGoal.Block -> goal.x to goal.z
            is BaritoneGoal.XZ -> goal.x to goal.z
            is BaritoneGoal.Y -> return BaritoneService.goto(goal, owner, allowSmartUpgrade = false)
        }

        val horizDist = hypot((goalX + 0.5) - player.x, (goalZ + 0.5) - player.z)
        val settings = ModuleBaritone.SmartSettings
        val canTakeoff = player.isFallFlying ||
            PilotWorld.headroom(level, player) >= TAKEOFF_HEADROOM_MIN ||
            PilotWorld.takeoffSpot(level, player.blockPosition(), TAKEOFF_SEARCH_RADIUS) != null

        val ctx = TravelContext(
            horizontalDistance = horizDist,
            elytraMinDistance = settings.elytraMinDistance,
            elytraNativeAvailable = ElytraNative.available,
            baritoneModuleEnabled = ModuleBaritone.enabled,
            wornElytraPercent = PilotItems.wornPercent(player),
            bestSpareElytraPercent = bestSparePercent(player),
            autoEquipElytra = settings.autoEquipElytra,
            hotbarFireworks = PilotItems.fireworks(player),
            totalFireworks = PilotItems.allFireworks(player),
            canReachTakeoff = canTakeoff,
            criticalDanger = SmartContext.danger == SmartContext.Danger.CRITICAL,
        )

        return when (val decision = SmartTravel.decide(ctx)) {
            is TravelDecision.GroundOrBoat -> {
                logger.info("[SmartTravel] Ground/Boat to {} ({})", goal.describe(), decision.reason)
                BaritoneService.goto(goal, owner, allowSmartUpgrade = false)
            }
            is TravelDecision.ElytraThenWalk -> {
                val prepared = prepareFlight(player, decision)
                val targetY = (goal as? BaritoneGoal.Block)?.y
                val started = BaritoneService.elytra(goalX, goalZ, owner, targetY)
                if (!started) {
                    logger.info("[SmartTravel] Elytra launch declined; falling back to ground goto {}", goal.describe())
                    BaritoneService.goto(goal, owner, allowSmartUpgrade = false)
                } else {
                    // Only now: ending a flight this one superseded must not take the new flight's final walk
                    pending = PendingFinalWalk(goal, owner)
                    logger.info("[SmartTravel] Flying to {}, {} (~{} rockets), then final walk", goalX, goalZ, decision.estimatedRockets)
                    if (report) SmartActions.report(SmartFeature.SMART_TRAVEL, prepared)
                    true
                }
            }
        }
    }

    /** Equips the spare elytra and stages rockets as [decision] asks; returns the action feed line for it */
    private fun prepareFlight(player: LocalPlayer, decision: TravelDecision.ElytraThenWalk): String {
        val spare = if (decision.needEquipElytra) {
            PilotItems.spareElytra(player, maxOf(PilotMachine.WORN_PERCENT, SmartTravel.MIN_ELYTRA_PERCENT))
        } else {
            null
        }
        if (spare != null) PilotItems.swapElytra(player, spare)
        val staged = if (decision.needHotbarFireworks) stageFireworksToHotbar(player) else 0
        return travelActionText(spare != null, staged)
    }

    internal fun onElytraEnded(reached: Boolean, failure: String?) {
        val next = pending ?: return
        pending = null
        val player = mc.player ?: return
        val landedEarly = failure != null && failure.startsWith("landed early:")
        val cancelledOrHardFailed = !reached && !landedEarly
        val (gx, gy, gz) = when (val g = next.goal) {
            is BaritoneGoal.Block -> Triple(g.x + 0.5, g.y.toDouble(), g.z + 0.5)
            is BaritoneGoal.XZ -> Triple(g.x + 0.5, player.y, g.z + 0.5)
            is BaritoneGoal.Y -> return
        }
        val dx = gx - player.x
        val dy = gy - player.y
        val dz = gz - player.z
        val distHoriz = hypot(dx, dz)
        val dist3d = sqrt(dx * dx + dy * dy + dz * dz)
        val atGoalBlock = when (val g = next.goal) {
            is BaritoneGoal.Block ->
                player.blockX == g.x && player.blockY == g.y && player.blockZ == g.z && distHoriz <= EXACT_CENTER_TOLERANCE
            is BaritoneGoal.XZ ->
                player.blockX == g.x && player.blockZ == g.z && distHoriz <= EXACT_CENTER_TOLERANCE
            is BaritoneGoal.Y -> player.blockY == g.y
        }
        val goalAbove = SmartTravel.goalAbove(next.goal, player.y)
        if (SmartTravel.shouldChainFinalWalk(reached, landedEarly, cancelledOrHardFailed, atGoalBlock, distHoriz, goalAbove)) {
            logger.info("[SmartTravel] Handing off final {}m to Baritone goto {}", "%.1f".format(dist3d), next.goal.describe())
            if (BaritoneService.goto(next.goal, next.owner, allowSmartUpgrade = false)) {
                finalWalkHandoffAtMs = System.currentTimeMillis()
            }
        } else if (!cancelledOrHardFailed && goalAbove >= PilotMachine.LAND_DISTANCE) {
            logger.info("[SmartTravel] Not walking to {}: landed {}m below it", next.goal.describe(), "%.1f".format(goalAbove))
        }
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        pending = null
        finalWalkHandoffAtMs = 0L
    }

    private const val HOTBAR_SLOTS = 9
    private const val MAIN_INV_SLOTS = 36

    private fun bestSparePercent(player: LocalPlayer): Int {
        val inventory = player.inventory
        return (0 until MAIN_INV_SLOTS)
            .map { inventory.getItem(it) }
            .filter { it.`is`(Items.ELYTRA) }
            .maxOfOrNull(PilotItems::durabilityPercent) ?: 0
    }

    /** Swaps the largest rocket stack of the main inventory into the hotbar; returns its count, 0 when nothing moved */
    private fun stageFireworksToHotbar(player: LocalPlayer): Int {
        val gameMode = mc.gameMode ?: return 0
        val inventory = player.inventory
        val srcIndex = (HOTBAR_SLOTS until MAIN_INV_SLOTS)
            .filter { PilotItems.isSafeBoostFirework(inventory.getItem(it)) }
            .maxByOrNull { inventory.getItem(it).count } ?: return 0
        val staged = inventory.getItem(srcIndex).count
        val dstHotbar = (0 until HOTBAR_SLOTS).firstOrNull { inventory.getItem(it).isEmpty }
            ?: (HOTBAR_SLOTS - 1 downTo 0).firstOrNull { slot ->
                val st = inventory.getItem(slot)
                !st.`is`(Items.TOTEM_OF_UNDYING) &&
                    !st.`is`(Items.WATER_BUCKET) &&
                    !st.`is`(Items.ELYTRA) &&
                    st.get(DataComponents.FOOD) == null
            } ?: (HOTBAR_SLOTS - 1)
        gameMode.handleContainerInput(player.inventoryMenu.containerId, srcIndex, dstHotbar, ContainerInput.SWAP, player)
        return staged
    }
}
