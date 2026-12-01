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

package net.ccbluex.liquidbounce.frankenstein.smart

import net.ccbluex.liquidbounce.frankenstein.bridge.EngineGuard
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleCostTracker
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable

/**
 * Chat reports for `.mb smart` and `.mb perf`.
 */
object SmartReports {

    fun reportSmart(metadata: MessageMetadata) {
        chat(regular("=== Smart Layer ==="), metadata = metadata)
        chat(regular("Activity: ").append(variable(SmartContext.activity.displayName))
            .append(regular("  Danger: ")).append(variable(SmartContext.danger.name))
            .append(regular(SmartContext.dangerReasons.joinToString(prefix = " (", postfix = ")").takeIf {
                SmartContext.dangerReasons.isNotEmpty()
            } ?: "")), metadata = metadata)

        val conflicts = ConflictMonitor.conflicts
        val keybinds = ConflictMonitor.keybindConflicts
        if (conflicts.isEmpty() && keybinds.isEmpty()) {
            chat(regular("No conflicts between modules."), metadata = metadata)
        }
        for (conflict in conflicts) {
            chat(variable("${conflict.resource.displayName}: ").append(regular(conflict.modules.joinToString(", ")))
                .append(regular(" - ${conflict.resource.effect}")), metadata = metadata)
        }
        for (conflict in keybinds) {
            val effect = if (conflict.togglesTwice) "toggles the same module twice" else "toggles all of them"
            chat(variable("Key ${conflict.key}: ").append(regular(conflict.bindings.joinToString(", ")))
                .append(regular(" - $effect")), metadata = metadata)
        }
        for ((module, reason) in EngineGuard.quarantined) {
            chat(variable("Disabled $module: ").append(regular("kept crashing ($reason)")), metadata = metadata)
        }
    }

    fun reportCosts(metadata: MessageMetadata) {
        val costs = ModuleCostTracker.snapshot(10)
        chat(regular("=== Meteor/Wurst handler time (ms per second, last ~5s) ==="), metadata = metadata)
        if (costs.isEmpty()) {
            chat(regular("No samples yet; run it again in a few seconds."), metadata = metadata)
        }
        for (cost in costs) {
            chat(variable("%.2f ms/s".format(cost.msPerSecond)).append(regular("  ${cost.module} (${cost.calls} calls)")), metadata = metadata)
        }
    }
}
