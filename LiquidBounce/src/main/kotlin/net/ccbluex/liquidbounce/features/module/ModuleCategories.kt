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
package net.ccbluex.liquidbounce.features.module

import net.ccbluex.liquidbounce.config.OptionalInclusion
import net.ccbluex.liquidbounce.features.addon.AddonApi
import java.util.concurrent.ConcurrentSkipListMap

@AddonApi
object ModuleCategories {

    private val registry = ConcurrentSkipListMap<String, ModuleCategory>(String.CASE_INSENSITIVE_ORDER)

    @JvmField
    val COMBAT = register(ModuleCategory("Combat"))

    @JvmField
    val PLAYER = register(ModuleCategory("Player"))

    @JvmField
    val MOVEMENT = register(ModuleCategory("Movement"))

    @JvmField
    val RENDER = register(ModuleCategory("Render", inclusionGroup = OptionalInclusion.RENDER))

    @JvmField
    val WORLD = register(ModuleCategory("World"))

    @JvmField
    val MISC = register(ModuleCategory("Misc"))

    @JvmField
    val EXPLOIT = register(ModuleCategory("Exploit"))

    @JvmField
    val FUN = register(ModuleCategory("Fun", inclusionGroup = OptionalInclusion.FUN))

    @JvmField
    val SECURITY_FEATURES = register(ModuleCategory("Security Features"))

    // Meteor Client headless-sandbox categories (red panels in ClickGUI)
    @JvmField
    val METEOR_COMBAT = register(ModuleCategory("Combat - Meteor"))

    @JvmField
    val METEOR_MOVEMENT = register(ModuleCategory("Movement - Meteor"))

    @JvmField
    val METEOR_PLAYER = register(ModuleCategory("Player - Meteor"))

    @JvmField
    val METEOR_WORLD = register(ModuleCategory("World - Meteor"))

    @JvmField
    val METEOR_MISC = register(ModuleCategory("Misc - Meteor"))

    // Wurst Client headless-sandbox categories (orange panels in ClickGUI)
    @JvmField
    val WURST_BLOCKS = register(ModuleCategory("Blocks - Wurst"))

    @JvmField
    val WURST_MOVEMENT = register(ModuleCategory("Movement - Wurst"))

    @JvmField
    val WURST_COMBAT = register(ModuleCategory("Combat - Wurst"))

    @JvmField
    val WURST_RENDER = register(ModuleCategory("Render - Wurst"))

    @JvmField
    val WURST_CHAT = register(ModuleCategory("Chat - Wurst"))

    @JvmField
    val WURST_FUN = register(ModuleCategory("Fun - Wurst"))

    @JvmField
    val WURST_ITEMS = register(ModuleCategory("Items - Wurst"))

    @JvmField
    val WURST_OTHER = register(ModuleCategory("Other - Wurst"))

    @JvmStatic
    val entries: Collection<ModuleCategory> get() = registry.sequencedValues()

    @JvmStatic
    fun register(category: ModuleCategory): ModuleCategory {
        if (registry.putIfAbsent(category.tag, category) != null) {
            error("A module category with the name '${category.tag}' is already registered!")
        }

        return category
    }

    /**
     * Modules filed under [category] must be removed first.
     */
    @JvmStatic
    fun unregister(category: ModuleCategory): Boolean = registry.remove(category.tag, category)

    @JvmStatic
    fun byName(name: String): ModuleCategory? {
        return registry[name]
    }

}
