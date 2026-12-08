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

package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartProfiles
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import net.ccbluex.liquidbounce.frankenstein.util.keyName
import net.ccbluex.liquidbounce.utils.input.InputBind.BindAction

/** The live state every gate decision is taken from, read once per question. */
internal data class SmartSnapshot(
    val master: Boolean,
    val allowUnsafe: Boolean,
    val paused: Boolean,
    val activity: Activity,
    val danger: Danger,
    val pathing: Boolean,
)

private fun liveSnapshot(): SmartSnapshot {
    val master = ModuleSmartAutomation.enabled
    val ctx = SmartContext.snapshot
    return SmartSnapshot(
        master = master,
        allowUnsafe = ModuleSmartAutomation.allowUnsafe,
        paused = master && ModuleSmartAutomation.pauseActive,
        activity = ctx.activity,
        danger = ctx.danger,
        pathing = BaritoneService.status.let { it.isActive && it.pausedBy.isEmpty() },
    )
}

/**
 * Answers whether a smart feature may act right now. It holds no state and handles no events: the
 * master module, [SmartContext] and each feature's own switch are read when a question is asked.
 */
internal object SmartAutomation {

    /** Live state by default; replaced in tests. */
    internal var snapshot: () -> SmartSnapshot = ::liveSnapshot

    /** [SmartSwitches.isOn] by default; replaced in tests. */
    internal var switchOn: (SmartFeature) -> Boolean = { SmartSwitches.isOn(it) }

    val masterOn: Boolean get() = snapshot().master

    val paused: Boolean get() = snapshot().paused

    val allowUnsafe: Boolean get() = snapshot().allowUnsafe

    fun state(feature: SmartFeature): FeatureState = state(feature, snapshot())

    /**
     * The gate. Master off: [masterOff], true by default so the caller's existing conditions decide
     * as today. The live state is read once.
     */
    fun allows(feature: SmartFeature, masterOff: Boolean = true): Boolean {
        val now = snapshot()
        return if (now.master) state(feature, now) == FeatureState.ACTIVE else masterOff
    }

    /** Whether the feature could act now or when its situation comes. Master off: true. */
    fun available(feature: SmartFeature): Boolean {
        val now = snapshot()
        return !now.master || state(feature, now).canAct
    }

    /** Everything the Smart tab, the HUD card and REST show. Game thread. */
    fun view(): SmartAutomationView = buildView(
        snapshot(),
        switchOn,
        ViewExtras(
            showActions = ModuleSmartAutomation.showActions,
            pauseKey = ModuleSmartAutomation.pauseBind.let { if (it.isUnbound) "" else it.keyName },
            heldBack = ModuleSmartProfiles.heldBack,
        ),
        SmartActions.feed.snapshot(),
    )

    private fun state(feature: SmartFeature, now: SmartSnapshot): FeatureState =
        now.stateOf(feature, now.master && switchOn(feature))
}

/** The gate's answer for [feature] in this state, with its own switch at [switchOn]. */
internal fun SmartSnapshot.stateOf(feature: SmartFeature, switchOn: Boolean): FeatureState = SmartGate.decide(
    feature,
    GateInput(
        master = master,
        switchOn = master && switchOn,
        allowUnsafe = allowUnsafe,
        paused = paused,
        activity = activity,
        danger = danger,
        pathing = pathing,
    ),
)

/**
 * The pause state after one input event on the pause bind. TOGGLE and SMART flip on a press; HOLD is
 * paused on a press and unpaused on a release. A press wins over a release, and with neither the
 * state stays as it is.
 */
internal fun nextPause(action: BindAction, pressed: Boolean, released: Boolean, current: Boolean): Boolean = when {
    pressed -> action == BindAction.HOLD || !current
    released && action == BindAction.HOLD -> false
    else -> current
}

/**
 * The pause state after the world changed. Key events are not seen without a world, so a release can
 * be missed there: leaving the world ends any pause, and a held pause ends on every world change. A
 * toggled pause stays through a change of dimension.
 */
internal fun pauseAfterWorldChange(action: BindAction, worldLeft: Boolean, current: Boolean): Boolean =
    current && !worldLeft && action != BindAction.HOLD

/**
 * Whether an elytra flight the gated goto upgrade started has to land now: only when AllowUnsafe
 * goes from on to off while the master is on. There is no pause argument: the pause key never lands
 * a flight.
 */
internal fun shouldLandUpgradeFlight(
    wasUnsafeAllowed: Boolean,
    unsafeAllowed: Boolean,
    master: Boolean,
    upgradeFlightActive: Boolean,
): Boolean = wasUnsafeAllowed && !unsafeAllowed && master && upgradeFlightActive

/** What the smart features did, for the HUD card, the Smart tab and REST. */
internal object SmartActions {

    val feed = SmartActionFeed()

    /** Records the action when the master is on; does nothing when it is off. */
    fun report(feature: SmartFeature, text: String) {
        if (!SmartAutomation.masterOn) return
        feed.report(feature, text, System.currentTimeMillis())
    }
}
