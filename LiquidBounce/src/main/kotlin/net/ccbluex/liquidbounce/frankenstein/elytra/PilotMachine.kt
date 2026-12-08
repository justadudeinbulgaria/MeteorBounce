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
package net.ccbluex.liquidbounce.frankenstein.elytra

enum class Phase(val label: String) {
    PREPARE("preparing"), WALK_TO_TAKEOFF("walking to a take-off spot"), TAKEOFF("taking off"), CRUISE("cruising"),
    RECOVER("recovering"), LAND("landing"), PAUSED("paused"), DONE("done"), FAILED("failed")
}

/** What the pilot sees this tick; [bumped] stays true for a while after a bump (the runtime decides how long) */
data class PilotInputs(
    val onGround: Boolean,
    val flying: Boolean,
    /** Blocks of air above the player's head */
    val headroom: Int,
    val bumped: Boolean,
    val distanceToGoal: Double,
    val fireworks: Int,
    val durabilityPercent: Int,
    val spareElytra: Boolean,
    val stopRequested: Boolean,
    val paused: Boolean,
    val landingFound: Boolean,
    val landed: Boolean,
    /** Jumps since the elytra last opened ([TakeoffAttempts.jumps]) */
    val takeoffTries: Int,
    val elytraWorn: Boolean,
    /** Blocks fallen since last on the ground (vanilla's own count) */
    val fallDistance: Double = 0.0,
    /**
     * Blocks the height the flight was asked to end at is above the player's feet: negative when it is below them, 0
     * when none was asked ([heightToTarget])
     */
    val heightToGoal: Double = 0.0,
    /** In water or lava, where no take-off works */
    val inLiquid: Boolean = false,
    /** Touches of the ground since the flight last settled in the air ([TakeoffAttempts.contacts]) */
    val groundContacts: Int = 0,
)

/**
 * What uses up a flight's take-offs. A jump counts until the elytra opens: only jumps that never deployed are failed
 * take-offs, so a touch at take-off speed after a good deploy (a graze of the runway) jumps again. Touches count on
 * their own, so a pilot that keeps coming down cannot take off for ever. Both start afresh once the flight settles.
 */
internal class TakeoffAttempts {
    var jumps = 0
        private set
    var contacts = 0
        private set

    fun jumped() {
        jumps++
    }

    /** The elytra opened: that jump was no failed take-off */
    fun deployed() {
        jumps = 0
    }

    fun touched() {
        contacts++
    }

    /** In the air a while (or resumed from a pause): every count starts afresh */
    fun settled() {
        jumps = 0
        contacts = 0
    }
}

/** [PilotInputs.heightToGoal] for feet at [playerY] and an asked [targetY] (none: 0) */
internal fun heightToTarget(playerY: Double, targetY: Int?): Double = targetY?.let { it - playerY } ?: 0.0

/**
 * Down from a landing: in water at all, or on the ground or in lava with the elytra closed. Vanilla keeps gliding in
 * water (the glide flag only clears on the floor), so waiting for the flag there sinks the player to the bottom.
 * Lava is never a chosen spot (a failed approach): it keeps the flag rule so the approach can still rocket out.
 */
internal fun touchedDown(onGround: Boolean, inWater: Boolean, inLiquid: Boolean, fallFlying: Boolean): Boolean =
    inWater || ((onGround || inLiquid) && !fallFlying)

/** [redeploy]: open the elytra again (it closed in the air) */
data class PilotStep(val phase: Phase, val swapElytra: Boolean = false, val reason: String? = null, val redeploy: Boolean = false)

/** The flight's phases as pure logic; the runtime ([ElytraPilot]) feeds inputs and carries out each step */
class PilotMachine(val reserve: Int = DEFAULT_RESERVE) {
    var phase = Phase.PREPARE

    /** Why the pilot is landing (stopped, paused, …), kept until the flight ends */
    private var landReason: String? = null

    /** Consecutive off-ground ticks spent in [Phase.TAKEOFF] without deploying */
    private var airborneTakeoffTicks = 0

    fun next(inputs: PilotInputs): PilotStep {
        val step = when (phase) {
            Phase.PREPARE -> prepare(inputs)
            Phase.WALK_TO_TAKEOFF -> walk(inputs)
            Phase.TAKEOFF -> takeoff(inputs)
            Phase.CRUISE, Phase.RECOVER -> flying(inputs)
            Phase.LAND -> landing(inputs)
            Phase.PAUSED -> paused(inputs)
            Phase.DONE, Phase.FAILED -> PilotStep(phase)
        }
        if (step.phase != Phase.TAKEOFF) {
            airborneTakeoffTicks = 0
        }
        phase = step.phase
        return if (reopens(step.phase, inputs)) step.copy(redeploy = true) else step
    }

    /**
     * The elytra closed in the air (a stall, a graze, sliding off a ledge): open it again before the fall goes on, as a
     * player would. Only once the player has fallen: the tick after gliding ends on the ground reads as off the ground.
     * Never attempts redeploy in liquid where vanilla blocks fall-flying.
     */
    private fun reopens(next: Phase, inputs: PilotInputs): Boolean {
        val airbornePhase = next == Phase.CRUISE || next == Phase.RECOVER || next == Phase.LAND
        if (!airbornePhase || inputs.onGround || inputs.flying || inputs.inLiquid) return false
        return inputs.fallDistance > REDEPLOY_FALL
    }

    /** Ticks in a row the player has been down while landing */
    private var landedTicks = 0

    /**
     * Landed (down for [LANDED_TICKS] in a row: a brush with a ledge, or sliding off its edge, is still landing): a
     * pause waits on the ground for the flight to go on; anything else ends it
     */
    private fun landing(inputs: PilotInputs): PilotStep {
        landedTicks = if (inputs.landed) landedTicks + 1 else 0
        if (landedTicks < LANDED_TICKS) return PilotStep(Phase.LAND, reason = landReason)
        landedTicks = 0
        return when {
            landReason == "paused" && !inputs.stopRequested -> PilotStep(Phase.PAUSED, reason = landReason)
            inputs.stopRequested -> PilotStep(Phase.DONE, reason = "stopped")
            landReason == null -> arrival(inputs)
            else -> PilotStep(Phase.DONE, reason = landReason)
        }
    }

    /** Take-offs again after an arrival landing that missed the goal */
    private var relaunches = 0

    /**
     * Down after arriving: arrived within [LAND_DISTANCE] of the goal across and not more than that under the asked
     * height (a goal below the landing is left to the walk, which digs down). Far under a raised goal it takes off
     * again for another approach while rockets last (at most [MAX_TAKEOFFS] times, never from a liquid, never into a
     * failed take-off); any other miss ends as [MISSED_GOAL]
     */
    private fun arrival(inputs: PilotInputs): PilotStep {
        val under = inputs.heightToGoal > LAND_DISTANCE
        if (inputs.distanceToGoal < LAND_DISTANCE && !under) return PilotStep(Phase.DONE)
        val missed = PilotStep(Phase.DONE, reason = MISSED_GOAL)
        if (!under || inputs.inLiquid || inputs.fireworks == 0 || relaunches >= MAX_TAKEOFFS) return missed
        val again = prepare(inputs)
        if (again.phase == Phase.FAILED) return missed
        relaunches++
        return again
    }

    private fun paused(inputs: PilotInputs): PilotStep = when {
        inputs.stopRequested -> PilotStep(Phase.DONE, reason = "stopped")
        // Knocked off where it waited: open the elytra and come down again
        !inputs.onGround && !inputs.flying && !inputs.inLiquid && inputs.fallDistance > REDEPLOY_FALL ->
            PilotStep(Phase.LAND, reason = landReason)
        inputs.paused -> PilotStep(Phase.PAUSED, reason = "paused")
        else -> {
            landReason = null
            prepare(inputs)
        }
    }

    private fun prepare(inputs: PilotInputs): PilotStep = when {
        !inputs.elytraWorn -> PilotStep(Phase.FAILED, reason = "no elytra")
        inputs.flying -> PilotStep(Phase.CRUISE)
        // A worn elytra (a broken one cannot glide at all) is swapped for the spare first; on the ground without one
        // the flight does not start
        inputs.durabilityPercent < WORN_PERCENT && inputs.spareElytra -> PilotStep(Phase.PREPARE, swapElytra = true)
        (inputs.onGround || inputs.inLiquid) && inputs.durabilityPercent < WORN_PERCENT ->
            PilotStep(Phase.FAILED, reason = "elytra worn")
        (inputs.onGround || inputs.inLiquid) && inputs.fireworks == 0 -> PilotStep(Phase.FAILED, reason = "no fireworks")
        // Cannot take off in water/lava or under a low roof: walk/swim to a dry, open takeoff spot first
        inputs.inLiquid || inputs.headroom < TAKEOFF_HEADROOM -> PilotStep(Phase.WALK_TO_TAKEOFF)
        else -> PilotStep(Phase.TAKEOFF)
    }

    /** Walking out from under a roof or swimming to a dry shore: on until dry with room to jump */
    private fun walk(inputs: PilotInputs): PilotStep = when {
        inputs.stopRequested -> PilotStep(Phase.DONE, reason = "stopped")
        inputs.paused -> PilotStep(Phase.PAUSED, reason = "paused")
        inputs.flying -> PilotStep(Phase.CRUISE)
        inputs.inLiquid || inputs.headroom < TAKEOFF_HEADROOM -> PilotStep(Phase.WALK_TO_TAKEOFF)
        else -> takeoff(inputs)
    }

    private fun takeoff(inputs: PilotInputs): PilotStep {
        airborneTakeoffTicks = if (inputs.onGround || inputs.flying) 0 else airborneTakeoffTicks + 1
        return when {
            // Stopped on ground or floating in liquid ends at once; stuck off-ground mid-takeoff terminates after timeout
            inputs.stopRequested && (inputs.onGround || inputs.inLiquid || airborneTakeoffTicks >= TAKEOFF_STOP_TIMEOUT_TICKS) ->
                PilotStep(Phase.DONE, reason = "stopped")
            inputs.paused && (inputs.onGround || inputs.inLiquid) -> PilotStep(Phase.PAUSED, reason = "paused")
            inputs.flying -> PilotStep(Phase.CRUISE)
            // Cannot jump or deploy fall-flying while floating in water/lava: exit to dry shore instead of deadlocking
            inputs.inLiquid -> PilotStep(Phase.WALK_TO_TAKEOFF)
            inputs.onGround && inputs.headroom < TAKEOFF_HEADROOM -> PilotStep(Phase.WALK_TO_TAKEOFF)
            // The last jump still gets to deploy; only back on the ground are the attempts used up
            inputs.onGround && inputs.takeoffTries >= MAX_TAKEOFFS -> PilotStep(Phase.FAILED, reason = "could not take off again")
            !inputs.onGround && airborneTakeoffTicks >= MAX_AIRBORNE_TAKEOFF_TICKS ->
                PilotStep(Phase.FAILED, reason = "could not take off")
            else -> PilotStep(Phase.TAKEOFF)
        }
    }

    private fun flying(inputs: PilotInputs): PilotStep {
        if ((inputs.onGround || inputs.inLiquid) && !inputs.flying) {
            return when {
                inputs.stopRequested -> PilotStep(Phase.DONE, reason = "stopped")
                inputs.paused -> PilotStep(Phase.PAUSED, reason = "paused")
                inputs.inLiquid || inputs.headroom < TAKEOFF_HEADROOM -> PilotStep(Phase.WALK_TO_TAKEOFF)
                inputs.takeoffTries >= MAX_TAKEOFFS -> PilotStep(Phase.FAILED, reason = "could not take off again")
                inputs.groundContacts >= MAX_GROUND_CONTACTS -> PilotStep(Phase.FAILED, reason = KEPT_TOUCHING)
                else -> PilotStep(Phase.TAKEOFF)
            }
        }
        landingReason(inputs)?.let { reason ->
            landReason = reason.ifEmpty { null }
            return PilotStep(Phase.LAND, reason = landReason)
        }
        val worn = inputs.durabilityPercent < WORN_PERCENT
        val next = if (inputs.bumped) Phase.RECOVER else Phase.CRUISE
        return PilotStep(next, swapElytra = worn && inputs.spareElytra)
    }

    /** Why to land now ("" for having arrived), or null to keep flying */
    private fun landingReason(inputs: PilotInputs): String? = when {
        inputs.stopRequested -> "stopped"
        inputs.paused -> "paused"
        inputs.durabilityPercent < WORN_PERCENT && !inputs.spareElytra -> "elytra worn"
        inputs.distanceToGoal < LAND_DISTANCE -> ""
        inputs.fireworks <= reserve -> "few fireworks"
        else -> null
    }

    companion object {
        const val DEFAULT_RESERVE = 3
        const val TAKEOFF_HEADROOM = 3
        const val MAX_TAKEOFFS = 2
        const val TAKEOFF_STOP_TIMEOUT_TICKS = 30
        const val MAX_AIRBORNE_TAKEOFF_TICKS = 60
        /** Touches of the ground (each after a deploy) a flight that has not settled yet takes off again from */
        const val MAX_GROUND_CONTACTS = 3
        const val KEPT_TOUCHING = "kept touching the ground"
        const val WORN_PERCENT = 10
        const val LAND_DISTANCE = 24.0
        const val LANDED_TICKS = 10
        /** Why an arrival that came down out of the landing tolerance (wide of the goal, or far under it) ends */
        const val MISSED_GOAL = "away from the goal"
        /** Blocks of fall before a closed elytra is opened again */
        const val REDEPLOY_FALL = 0.5
    }
}
