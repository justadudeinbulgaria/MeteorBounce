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

package net.ccbluex.liquidbounce.frankenstein.boat

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

enum class BoatPhase {
    IDLE,
    STEAL_WALK,
    PLACE,
    MOUNT,
    RIDE,
    DISMOUNT,
    BREAK,
    COLLECT
}

data class BoatCandidate(
    val id: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val occupied: Boolean
)

data class BoatMachineInputs(
    val posX: Double,
    val posY: Double,
    val posZ: Double,
    val inBoat: Boolean,
    val currentBoatId: Int?,
    val hasBoatInInventory: Boolean,
    val creativeMode: Boolean,
    val activeSpan: BoatSpan?,
    val nearbyBoats: List<BoatCandidate>,
    val targetBoatAlive: Boolean,
    val targetBoatPos: PathPoint?,
    val droppedBoatPos: PathPoint?,
    val stopRequested: Boolean,
    val paused: Boolean,
    val config: BoatConfig,
    val inventoryBoatCount: Int = if (hasBoatInInventory) 1 else 0
)

data class BoatMachineStep(
    val phase: BoatPhase,
    val targetBoatId: Int? = null,
    val walkTarget: PathPoint? = null,
    val placeTarget: PathPoint? = null,
    val attackBoatId: Int? = null,
    val dismount: Boolean = false,
    val yieldToBaritoneWalk: Boolean = true,
    val timedOut: Boolean = false
)

class BoatMachine {

    companion object {
        internal const val MOUNT_REACH = 3.2
        internal const val MAX_VERTICAL_REACH = 2.5
        private const val MAX_COLLECT_TICKS = 40
        internal const val PLACE_TIMEOUT_TICKS = 40
        internal const val MOUNT_TIMEOUT_TICKS = 40
        internal const val BREAK_TIMEOUT_TICKS = 60
    }

    var phase: BoatPhase = BoatPhase.IDLE
        set(value) {
            if (field != value) {
                field = value
                phaseTicks = 0
            }
        }
    var targetBoatId: Int? = null
    var lastBoatPos: PathPoint? = null
    var inventoryBoatsAtBreak: Int = 0
    var collectTicks: Int = 0
    var phaseTicks: Int = 0
        private set

    fun reset() {
        phase = BoatPhase.IDLE
        targetBoatId = null
        lastBoatPos = null
        inventoryBoatsAtBreak = 0
        collectTicks = 0
        phaseTicks = 0
    }

    fun step(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.paused) {
            return BoatMachineStep(phase = phase, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
        }
        if (inputs.stopRequested || !inputs.config.enabled) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
        if (inputs.config.racecarMode) {
            return stepRacecar(inputs)
        }
        return when (phase) {
            BoatPhase.IDLE -> stepIdle(inputs)
            BoatPhase.STEAL_WALK -> stepStealWalk(inputs)
            BoatPhase.PLACE -> stepPlace(inputs)
            BoatPhase.MOUNT -> stepMount(inputs)
            BoatPhase.RIDE -> stepRide(inputs)
            BoatPhase.DISMOUNT -> stepDismount(inputs)
            BoatPhase.BREAK -> stepBreak(inputs)
            BoatPhase.COLLECT -> stepCollect(inputs)
        }
    }

    private fun stepRacecar(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.inBoat) {
            phase = BoatPhase.RIDE
            targetBoatId = inputs.currentBoatId
            return BoatMachineStep(
                phase = BoatPhase.RIDE,
                targetBoatId = targetBoatId,
                yieldToBaritoneWalk = false
            )
        }
        val candidate = findBestStealableBoat(inputs, inputs.config.stealRadius.toDouble().coerceAtLeast(MOUNT_REACH))
        if (candidate != null) {
            targetBoatId = candidate.id
            if (withinMountReach(candidate, inputs)) {
                phase = BoatPhase.MOUNT
                return BoatMachineStep(
                    phase = BoatPhase.MOUNT,
                    targetBoatId = candidate.id,
                    yieldToBaritoneWalk = false
                )
            }
            phase = BoatPhase.STEAL_WALK
            return BoatMachineStep(
                phase = BoatPhase.STEAL_WALK,
                targetBoatId = candidate.id,
                walkTarget = PathPoint(
                    floor(candidate.x).toInt(),
                    floor(candidate.y).toInt(),
                    floor(candidate.z).toInt()
                ),
                yieldToBaritoneWalk = false
            )
        }
        phase = BoatPhase.IDLE
        return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
    }

    private fun stepIdle(inputs: BoatMachineInputs): BoatMachineStep {
        val span = inputs.activeSpan ?: return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        if (inputs.inBoat) {
            phase = BoatPhase.RIDE
            targetBoatId = inputs.currentBoatId
            return BoatMachineStep(BoatPhase.RIDE, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
        }
        val stealCandidate = findBestStealableBoat(inputs, inputs.config.stealRadius.toDouble())
        if (stealCandidate != null) {
            targetBoatId = stealCandidate.id
            if (withinMountReach(stealCandidate, inputs)) {
                phase = BoatPhase.MOUNT
                return BoatMachineStep(BoatPhase.MOUNT, targetBoatId = stealCandidate.id, yieldToBaritoneWalk = false)
            }
            phase = BoatPhase.STEAL_WALK
            val walkPt = PathPoint(
                floor(stealCandidate.x).toInt(),
                floor(stealCandidate.y).toInt(),
                floor(stealCandidate.z).toInt()
            )
            return BoatMachineStep(
                phase = BoatPhase.STEAL_WALK,
                targetBoatId = stealCandidate.id,
                walkTarget = walkPt,
                yieldToBaritoneWalk = true
            )
        }
        if (inputs.hasBoatInInventory || inputs.inventoryBoatCount > 0) {
            val placePt = span.waypoints.firstOrNull() ?: PathPoint(
                floor(inputs.posX).toInt(),
                floor(inputs.posY).toInt(),
                floor(inputs.posZ).toInt()
            )
            val distToPlace = hypot((placePt.x + 0.5) - inputs.posX, (placePt.z + 0.5) - inputs.posZ)
            val vertOk = abs(placePt.y - inputs.posY) <= MAX_VERTICAL_REACH
            if (distToPlace <= MOUNT_REACH && vertOk) {
                phase = BoatPhase.PLACE
                return BoatMachineStep(BoatPhase.PLACE, placeTarget = placePt, yieldToBaritoneWalk = false)
            }
        }
        return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
    }

    private fun stepStealWalk(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.inBoat) {
            phase = BoatPhase.RIDE
            targetBoatId = inputs.currentBoatId
            return BoatMachineStep(BoatPhase.RIDE, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
        }
        val candidate = inputs.nearbyBoats.firstOrNull {
            it.id == targetBoatId && !it.occupied && withinVerticalReach(it.y, inputs.posY)
        } ?: findBestStealableBoat(inputs, inputs.config.stealRadius.toDouble())
        if (candidate == null) {
            phase = BoatPhase.IDLE
            return stepIdle(inputs)
        }
        targetBoatId = candidate.id
        if (withinMountReach(candidate, inputs)) {
            phase = BoatPhase.MOUNT
            return BoatMachineStep(BoatPhase.MOUNT, targetBoatId = candidate.id, yieldToBaritoneWalk = false)
        }
        val walkPt = PathPoint(floor(candidate.x).toInt(), floor(candidate.y).toInt(), floor(candidate.z).toInt())
        return BoatMachineStep(
            phase = BoatPhase.STEAL_WALK,
            targetBoatId = candidate.id,
            walkTarget = walkPt,
            yieldToBaritoneWalk = true
        )
    }

    private fun stepPlace(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.inBoat) {
            phase = BoatPhase.RIDE
            targetBoatId = inputs.currentBoatId
            return BoatMachineStep(BoatPhase.RIDE, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
        }
        val nearby = findBestStealableBoat(inputs, MOUNT_REACH)
        if (nearby != null) {
            phase = BoatPhase.MOUNT
            targetBoatId = nearby.id
            return BoatMachineStep(BoatPhase.MOUNT, targetBoatId = nearby.id, yieldToBaritoneWalk = false)
        }
        if (!inputs.hasBoatInInventory) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
        if (++phaseTicks >= PLACE_TIMEOUT_TICKS) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true, timedOut = true)
        }
        val placePt = inputs.activeSpan?.waypoints?.firstOrNull()
            ?: PathPoint(floor(inputs.posX).toInt(), floor(inputs.posY).toInt(), floor(inputs.posZ).toInt())
        return BoatMachineStep(BoatPhase.PLACE, placeTarget = placePt, yieldToBaritoneWalk = false)
    }

    private fun stepMount(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.inBoat) {
            phase = BoatPhase.RIDE
            targetBoatId = inputs.currentBoatId ?: targetBoatId
            return BoatMachineStep(BoatPhase.RIDE, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
        }
        if (++phaseTicks >= MOUNT_TIMEOUT_TICKS) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true, timedOut = true)
        }
        val boat = inputs.nearbyBoats.firstOrNull {
            it.id == targetBoatId && !it.occupied && withinMountReach(it, inputs)
        } ?: findBestStealableBoat(inputs, MOUNT_REACH)
        if (boat != null) {
            targetBoatId = boat.id
            return BoatMachineStep(BoatPhase.MOUNT, targetBoatId = boat.id, yieldToBaritoneWalk = false)
        }
        phase = BoatPhase.IDLE
        return stepIdle(inputs)
    }

    private fun stepRide(inputs: BoatMachineInputs): BoatMachineStep {
        if (!inputs.inBoat) {
            val remount = findBestStealableBoat(inputs, MOUNT_REACH)
            if (remount != null && inputs.activeSpan != null) {
                phase = BoatPhase.MOUNT
                targetBoatId = remount.id
                return BoatMachineStep(BoatPhase.MOUNT, targetBoatId = remount.id, yieldToBaritoneWalk = false)
            }
            phase = BoatPhase.IDLE
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
        targetBoatId = inputs.currentBoatId ?: targetBoatId
        if (inputs.targetBoatPos != null) {
            lastBoatPos = inputs.targetBoatPos
        }
        val span = inputs.activeSpan
        if (span == null || reachedSpanEnd(inputs.posX, inputs.posZ, span)) {
            phase = BoatPhase.DISMOUNT
            return BoatMachineStep(
                phase = BoatPhase.DISMOUNT,
                targetBoatId = targetBoatId,
                dismount = true,
                yieldToBaritoneWalk = false
            )
        }
        return BoatMachineStep(BoatPhase.RIDE, targetBoatId = targetBoatId, yieldToBaritoneWalk = false)
    }

    private fun stepDismount(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.targetBoatPos != null) {
            lastBoatPos = inputs.targetBoatPos
        }
        if (inputs.inBoat) {
            inventoryBoatsAtBreak = inputs.inventoryBoatCount
            return BoatMachineStep(
                phase = BoatPhase.DISMOUNT,
                targetBoatId = targetBoatId,
                dismount = true,
                yieldToBaritoneWalk = false
            )
        }
        if (!inputs.config.autoBreakCollect) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
        phase = BoatPhase.BREAK
        return stepBreak(inputs)
    }

    private fun stepBreak(inputs: BoatMachineInputs): BoatMachineStep {
        if (inputs.targetBoatPos != null) {
            lastBoatPos = inputs.targetBoatPos
        }
        if (inputs.targetBoatAlive && targetBoatId != null) {
            if (++phaseTicks >= BREAK_TIMEOUT_TICKS) {
                reset()
                return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true, timedOut = true)
            }
            inventoryBoatsAtBreak = inputs.inventoryBoatCount
            phase = BoatPhase.BREAK
            return BoatMachineStep(
                phase = BoatPhase.BREAK,
                targetBoatId = targetBoatId,
                attackBoatId = targetBoatId,
                walkTarget = inputs.targetBoatPos,
                yieldToBaritoneWalk = false
            )
        }
        val dropTarget = inputs.droppedBoatPos ?: lastBoatPos
        val pickedUpNewBoat = inputs.inventoryBoatCount > inventoryBoatsAtBreak && inputs.droppedBoatPos == null
        if (!inputs.creativeMode && dropTarget != null && !pickedUpNewBoat) {
            phase = BoatPhase.COLLECT
            collectTicks = 0
            return BoatMachineStep(
                phase = BoatPhase.COLLECT,
                walkTarget = dropTarget,
                yieldToBaritoneWalk = false
            )
        }
        reset()
        return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
    }

    private fun stepCollect(inputs: BoatMachineInputs): BoatMachineStep {
        collectTicks++
        val dropTarget = inputs.droppedBoatPos ?: lastBoatPos
        val pickedUpNewBoat = inputs.inventoryBoatCount > inventoryBoatsAtBreak
        if (pickedUpNewBoat || dropTarget == null || collectTicks > MAX_COLLECT_TICKS) {
            reset()
            return BoatMachineStep(BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
        return BoatMachineStep(
            phase = BoatPhase.COLLECT,
            walkTarget = dropTarget,
            yieldToBaritoneWalk = false
        )
    }
}

private const val END_ARRIVAL_DIST = 3.5

private fun reachedSpanEnd(posX: Double, posZ: Double, span: BoatSpan): Boolean {
    val last = span.waypoints.lastOrNull() ?: return true
    return hypot(last.x + 0.5 - posX, last.z + 0.5 - posZ) <= END_ARRIVAL_DIST
}

private fun withinVerticalReach(boatY: Double, playerY: Double): Boolean =
    abs(boatY - playerY) <= BoatMachine.MAX_VERTICAL_REACH

private fun withinMountReach(boat: BoatCandidate, inputs: BoatMachineInputs): Boolean =
    hypot(boat.x - inputs.posX, boat.z - inputs.posZ) <= BoatMachine.MOUNT_REACH &&
        withinVerticalReach(boat.y, inputs.posY)

private fun findBestStealableBoat(inputs: BoatMachineInputs, maxRadius: Double): BoatCandidate? {
    if (maxRadius <= 0.0) return null
    return inputs.nearbyBoats
        .asSequence()
        .filter { !it.occupied }
        .filter { withinVerticalReach(it.y, inputs.posY) }
        .filter { hypot(it.x - inputs.posX, it.z - inputs.posZ) <= maxRadius }
        .minByOrNull { hypot(it.x - inputs.posX, it.z - inputs.posZ) }
}
