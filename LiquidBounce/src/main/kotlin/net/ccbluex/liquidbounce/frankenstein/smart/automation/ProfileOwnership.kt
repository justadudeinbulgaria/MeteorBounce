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

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger

/** Module names to switch off, then module names to switch on. */
internal data class ProfilePlan(val disable: List<String>, val enable: List<String>)

/**
 * Remembers which modules the activity profiles switched on, so only those are ever switched off
 * again. It toggles nothing itself: each call returns the [ProfilePlan] for the caller to apply.
 */
internal class ProfileOwnership {

    private val ownedNames = LinkedHashSet<String>()
    private val suspendedNames = LinkedHashSet<String>()

    /** Switched on by the profile; it may switch these off again. */
    val owned: Set<String> get() = ownedNames

    /**
     * Wanted by the profile but kept off by a block (pause, Unsafe, switch off); turned on when the
     * block lifts.
     */
    val suspended: Set<String> get() = suspendedNames

    /**
     * Activity changed. Releases owned names not in [wanted], forgets old suspended names, then for
     * each wanted name that is off: enables and owns it, or suspends it when [blocked]. Names already
     * on stay the user's.
     */
    fun switchTo(wanted: List<String>, isEnabled: (String) -> Boolean, blocked: (String) -> Boolean): ProfilePlan {
        val disable = ownedNames.filter { it !in wanted }
        ownedNames -= disable.toSet()
        suspendedNames.clear()

        val enable = ArrayList<String>()
        for (name in wanted) {
            when {
                name in ownedNames || isEnabled(name) -> Unit
                blocked(name) -> suspendedNames += name
                else -> {
                    ownedNames += name
                    enable += name
                }
            }
        }
        return ProfilePlan(disable, enable)
    }

    /**
     * Blocks changed. Owned names now blocked are disabled and suspended; suspended names no longer
     * blocked are enabled and owned.
     */
    fun reblock(blocked: (String) -> Boolean): ProfilePlan {
        val disable = ownedNames.filter(blocked)
        val enable = suspendedNames.filterNot(blocked)
        ownedNames -= disable.toSet()
        suspendedNames -= enable.toSet()
        suspendedNames += disable
        ownedNames += enable
        return ProfilePlan(disable, enable)
    }

    /** The user toggled [name] by hand: it leaves both sets. */
    fun handBack(name: String) {
        ownedNames -= name
        suspendedNames -= name
    }

    /** Returns the owned names to disable and clears both sets. */
    fun releaseAll(): List<String> {
        val release = ownedNames.toList()
        ownedNames.clear()
        suspendedNames.clear()
        return release
    }
}

internal enum class TotemStep { NONE, ARM, RELEASE, SUSPEND }

internal data class TotemInput(
    val previous: Danger,
    val danger: Danger,
    val wasPaused: Boolean,
    val paused: Boolean,
    /** A totem module switched on for danger is still held. */
    val armed: Boolean,
    /** A pause took the totem module away while danger lasted. */
    val suspended: Boolean,
)

/**
 * What to do with the danger totem this tick. Without a pause it arms on the edge to CRITICAL and
 * releases at NONE. A pause takes an armed totem away and arms none; when the pause ends the totem
 * comes back if danger is critical, or if the pause took one away and danger has not passed.
 */
internal fun totemStep(i: TotemInput): TotemStep {
    val pauseEnded = i.wasPaused && !i.paused
    val critical = i.danger == Danger.CRITICAL
    return when {
        i.paused -> if (i.armed) TotemStep.SUSPEND else TotemStep.NONE
        i.armed -> if (i.danger == Danger.NONE) TotemStep.RELEASE else TotemStep.NONE
        critical && (i.previous != Danger.CRITICAL || pauseEnded) -> TotemStep.ARM
        pauseEnded && i.suspended && i.danger != Danger.NONE -> TotemStep.ARM
        else -> TotemStep.NONE
    }
}
