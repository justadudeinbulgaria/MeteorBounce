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

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.client.Minecraft

/** The movement key bound to [pressed], or null. An unbound key matches nothing. */
internal fun cruiseKeyFor(bound: Map<CruiseKey, InputConstants.Key>, pressed: InputConstants.Key): CruiseKey? {
    if (pressed == InputConstants.UNKNOWN) return null
    return bound.entries.firstOrNull { it.value == pressed }?.key
}

/** The Disengage bind was pressed on the keyboard. It counts only with no screen open. */
internal fun disengagePressed(bind: InputBind, event: KeyboardKeyEvent, screenOpen: Boolean): Boolean =
    !screenOpen && bind.matchesKeyPress(event)

/** The Disengage bind was pressed on a mouse button (a bind may be one). It counts only with no screen open. */
internal fun disengagePressed(bind: InputBind, event: MouseButtonEvent, screenOpen: Boolean): Boolean =
    !screenOpen && bind.matchesMousePress(event)

/**
 * The user's side of a cruise: the mouse moves the view, the user's movement keys do not reach the
 * body, and the disengage bind or a movement key ends the trip. The handlers sit on this object, so
 * they do not depend on a module being on; each one does nothing unless a cruise is under way.
 */
internal object CruiseInput : EventListener {

    /** Ahead of every other handler: nobody else sees the mouse movement or the user's keys first. */
    const val PRIORITY: Short = EventPriorityConvention.FIRST_PRIORITY

    private val detector = CruiseTapDetector()
    private var wasHolding = false

    internal val suppressedKey: CruiseKey?
        get() = detector.suppressed

    @Suppress("unused")
    private val mouseHandler = handler<MouseRotationEvent>(PRIORITY) { event ->
        if (CruiseController.viewHeld) {
            CruiseController.angles.consume(event)
        }
    }

    @Suppress("unused")
    private val movementHandler = handler<MovementInputEvent>(PRIORITY) { event ->
        val screenOpen = (Minecraft.getInstance() as Minecraft?)?.gui?.screen() != null
        applyMovement(event, holding = CruiseController.viewHeld, screenOpen = screenOpen)
    }

    internal fun applyMovement(event: MovementInputEvent, holding: Boolean, screenOpen: Boolean) {
        // A hold that ended in any way but a movement key forgets a half-done double tap
        if (wasHolding && !holding && detector.suppressed == null) {
            detector.reset()
        }
        wasHolding = holding

        if (holding) {
            event.directionalInput = DirectionalInput.NONE
            event.jump = false
            event.sneak = false
            return
        }
        if (screenOpen && detector.suppressed != null) {
            detector.reset()
            return
        }
        detector.suppressed?.let { withhold(event, it) }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        detector.reset()
        wasHolding = false
    }

    @Suppress("unused")
    private val keyHandler = handler<KeyboardKeyEvent> { event ->
        if (!concerned) return@handler
        if (disengagePressed(CruiseSettings.disengage, event, event.screen != null)) {
            CruiseController.requestDisengage("key")
        }
        cruiseKeyFor(boundKeys(), event.key)?.let {
            onMovementKey(it, event.isPressed, event.isReleased, event.screen != null)
        }
    }

    @Suppress("unused")
    private val mouseButtonHandler = handler<MouseButtonEvent> { event ->
        if (!concerned) return@handler
        if (disengagePressed(CruiseSettings.disengage, event, event.screen != null)) {
            CruiseController.requestDisengage("key")
        }
        cruiseKeyFor(boundKeys(), event.key)?.let {
            onMovementKey(it, event.isPressed, event.isReleased, event.screen != null)
        }
    }

    /** False when no cruise runs and no key is withheld: key events are then not looked at. */
    private val concerned: Boolean
        get() = CruiseController.phase != CruisePhase.OFF || detector.suppressed != null

    /**
     * One event of a movement key; a repeat has neither flag. A press counts only while the view is
     * held and no screen is open, and not during a landing (the trip is already ending).
     */
    fun onMovementKey(
        key: CruiseKey,
        pressed: Boolean,
        released: Boolean,
        screenOpen: Boolean,
        mode: MovementKeyDisengage = CruiseSettings.movementKeyDisengage,
        doubleTapWindowMs: Int = CruiseSettings.doubleTapWindowMs,
    ) {
        if (released) {
            detector.onRelease(key)
            return
        }
        val phase = CruiseController.phase
        if (!pressed || screenOpen || !phase.holdsView || phase == CruisePhase.LANDING) return

        val ends = detector.onKey(key, true, System.currentTimeMillis(), mode, doubleTapWindowMs)
        if (ends) {
            CruiseController.requestDisengage("movement key")
        }
    }

    /** The key that ended the cruise is still down: it does not move the player until it is released. */
    private fun withhold(event: MovementInputEvent, key: CruiseKey) {
        val input = event.directionalInput
        when (key) {
            CruiseKey.FORWARD -> event.directionalInput = input.copy(forwards = false)
            CruiseKey.BACK -> event.directionalInput = input.copy(backwards = false)
            CruiseKey.LEFT -> event.directionalInput = input.copy(left = false)
            CruiseKey.RIGHT -> event.directionalInput = input.copy(right = false)
            CruiseKey.JUMP -> event.jump = false
        }
    }

    /** The key each movement key is bound to now. */
    fun boundKeys(): Map<CruiseKey, InputConstants.Key> = mapOf(
        CruiseKey.FORWARD to mc.options.keyUp.key,
        CruiseKey.BACK to mc.options.keyDown.key,
        CruiseKey.LEFT to mc.options.keyLeft.key,
        CruiseKey.RIGHT to mc.options.keyRight.key,
        CruiseKey.JUMP to mc.options.keyJump.key,
    )
}
