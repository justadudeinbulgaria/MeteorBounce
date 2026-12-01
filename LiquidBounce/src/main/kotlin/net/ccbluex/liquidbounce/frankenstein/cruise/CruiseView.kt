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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.util.keyName
import net.ccbluex.liquidbounce.utils.client.mc

/**
 * The cruise as the card and the REST route show it.
 *
 * @property engaged the mouse moves the cruise view, not the body.
 * @property status the text of the card's status slot; null while there is nothing to say.
 * @property cameraYaw where the user looks while the view is held (the cruise angles).
 * @property bodyYaw the player's own rotation, steered by the automation.
 * @property renderYaw what the game camera was last drawn with.
 */
internal data class CruiseView(
    val enabled: Boolean,
    val engaged: Boolean,
    val phase: String,
    val blockedBy: String?,
    val driver: String?,
    val status: String?,
    val destination: String?,
    val pauseReason: String?,
    val trip: TripView?,
    val stats: String,
    val nearestThreat: String?,
    val hint: String?,
    val cameraYaw: Float,
    val cameraPitch: Float,
    val bodyYaw: Float,
    val bodyPitch: Float,
    val renderYaw: Float,
    val renderPitch: Float,
    val perspective: String,
)

private const val SEPARATOR = " · "

/** What happened on the trip, in a fixed order; a counter that is still zero is left out. */
internal fun statsRow(pauses: Int, c: TripCounters): String = joinStats(statParts(pauses, c))

/**
 * The same for the card, which cuts a row at its width: what went wrong comes first, and the
 * counters that grow on every normal trip come last.
 */
internal fun cardStatsRow(pauses: Int, c: TripCounters): String {
    val parts = statParts(pauses, c)
    return joinStats(CARD_ORDER.map { parts[it] })
}

/** Lagbacks, touches and pauses, then rockets, replans and blocks: indices into [statParts]. */
private val CARD_ORDER = listOf(4, 5, 2, 0, 1, 3)

private fun statParts(pauses: Int, c: TripCounters): List<String?> = listOf(
    "Rockets ${c.rockets}".takeIf { c.rockets > 0 },
    "Replans ${c.replans}".takeIf { c.replans > 0 },
    "Pauses $pauses".takeIf { pauses > 0 },
    "Blocks -${c.blocksBroken} +${c.blocksPlaced}".takeIf { c.blocksBroken > 0 || c.blocksPlaced > 0 },
    "Lagbacks ${c.lagbacks}".takeIf { c.lagbacks > 0 },
    "Touches ${c.groundContacts}".takeIf { c.groundContacts > 0 },
)

private fun joinStats(parts: List<String?>): String =
    parts.filterNotNull().ifEmpty { listOf("No incidents") }.joinToString(SEPARATOR)

/** How to disengage: the bind when one is set, and the movement-key rule when it is on. Null with neither. */
internal fun hintRow(bindName: String?, mode: MovementKeyDisengage, forwardKey: String): String? {
    val tap = when (mode) {
        MovementKeyDisengage.OFF -> null
        MovementKeyDisengage.DOUBLE_TAP -> "double-tap $forwardKey"
        MovementKeyDisengage.SINGLE_TAP -> "tap $forwardKey"
    }
    val parts = listOfNotNull(bindName, tap)
    return if (parts.isEmpty()) null else "Disengage: " + parts.joinToString(SEPARATOR)
}

/**
 * The hint for [phase]. Movement keys end the trip only while it runs: during a pause they are the
 * user's own and during a landing they are ignored, so only the bind is named then. A stopped trip
 * has nothing left to end.
 */
internal fun phaseHint(phase: CruisePhase, bindName: String?, mode: MovementKeyDisengage, forwardKey: String): String? =
    when (phase) {
        CruisePhase.STOPPED -> null
        CruisePhase.PAUSED, CruisePhase.LANDING -> hintRow(bindName, MovementKeyDisengage.OFF, forwardKey)
        CruisePhase.ENGAGED, CruisePhase.HOLDING, CruisePhase.OFF -> hintRow(bindName, mode, forwardKey)
    }

/** The card's status slot: the driver while cruising, else why the user has the controls. */
internal fun statusText(phase: CruisePhase, driver: String, pauseReason: String?, blockedBy: String?): String =
    when (phase) {
        CruisePhase.ENGAGED, CruisePhase.HOLDING -> driver
        CruisePhase.PAUSED -> pauseReason?.let { "Paused: $it" } ?: "Paused"
        CruisePhase.LANDING -> "Landing…"
        CruisePhase.STOPPED -> "Stopped"
        CruisePhase.OFF -> blockedBy?.let { "Off: $it active" } ?: "Off"
    }

/** Reads the game for [CruiseController.view]. Game thread only: it reads the player and the camera. */
internal fun cruiseView(phase: CruisePhase, blockedBy: String?, trip: TripView?, angles: CruiseAngles): CruiseView {
    val status = BaritoneService.status
    val player = mc.player
    val camera = mc.gameRenderer.mainCamera()
    val shown = phase != CruisePhase.OFF || blockedBy != null && CruiseDrive.driving
    val driver = CruiseDrive.driverLabel(status.process, TungstenEngine.activeModeLabel()).takeIf { shown }
    val pauseReason = CruiseDrive.pauseReason().takeIf { phase == CruisePhase.PAUSED }
    return CruiseView(
        enabled = CruiseDrive.enabled,
        engaged = phase.holdsView,
        phase = phase.name,
        blockedBy = blockedBy,
        driver = driver,
        status = driver?.let { statusText(phase, it, pauseReason, blockedBy) },
        destination = status.goalText.takeIf { shown },
        pauseReason = pauseReason,
        trip = trip,
        stats = statsRow(trip?.pauses ?: 0, trip?.counters ?: TripCounters()),
        nearestThreat = CruiseHighlights.nearest,
        hint = phaseHint(
            phase,
            CruiseSettings.disengage.takeUnless { it.isUnbound }?.keyName,
            CruiseSettings.movementKeyDisengage,
            mc.options.keyUp.translatedKeyMessage.string,
        ),
        cameraYaw = angles.yaw,
        cameraPitch = angles.pitch,
        bodyYaw = player?.yRot ?: 0f,
        bodyPitch = player?.xRot ?: 0f,
        renderYaw = camera.yRot(),
        renderPitch = camera.xRot(),
        perspective = mc.options.cameraType.name,
    )
}
