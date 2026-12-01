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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.minecraft.client.CameraType

/**
 * Whether the chase camera follows the travel heading: the setting is on ([enabled]), the trip runs
 * (ENGAGED, not while landing or waiting between two legs) and the view is from behind, whoever chose
 * that [perspective].
 */
internal fun chaseFollows(enabled: Boolean, phase: CruisePhase, perspective: CameraType): Boolean =
    enabled && phase == CruisePhase.ENGAGED && perspective == CameraType.THIRD_PERSON_BACK

/**
 * The travel heading the chase camera follows: the direction of a running average of the movement per
 * tick. The average keeps a zig-zag (a diagonal staircase, a strafe round a block) from swinging the
 * view, at the price of following a corner about half a second late. Only positions are read: the body
 * yaw snaps to blocks being broken and placed, and the planned path is not the way actually travelled.
 */
internal class ChaseHeading {

    private var hx = 0.0
    private var hz = 0.0

    /**
     * Takes the movement of one tick, ([dx], [dz]) blocks, and gives the yaw of the averaged travel;
     * null while that is no travel (see [CruiseAngles.travelYaw]). A server teleport or setback moves the
     * old position with the new one, so it arrives as a tick without movement and the average simply
     * decays. A sample of more than [MAX_SAMPLE] blocks is still not averaged and clears the average.
     */
    fun sample(dx: Double, dz: Double): Float? {
        if (dx * dx + dz * dz > MAX_SAMPLE * MAX_SAMPLE) {
            reset()
            return null
        }
        hx += SHARE * (dx - hx)
        hz += SHARE * (dz - hz)
        return CruiseAngles.travelYaw(hx, hz)
    }

    /** Forgets the travel so far: the view was taken anew, or the cruise is over. */
    fun reset() {
        hx = 0.0
        hz = 0.0
    }

    private companion object {
        /** The share of the newest tick in the average: about ten ticks of memory. */
        const val SHARE = 0.1

        /** Blocks in one tick beyond which a movement is a jump, not travel. Elytra and ice boats stay below. */
        const val MAX_SAMPLE = 5.0
    }
}
