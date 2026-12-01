/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.features.module.ClientModule

object SmartModulesManager {

    /**
     * Checks if a module is actively managed or enhanced by SmartUtility or SmartVisuals.
     */
    fun isSmartActive(module: ClientModule): Boolean {
        return isSmartActive(module.name)
    }

    /**
     * Checks if a module name is actively managed or enhanced by SmartUtility or SmartVisuals.
     */
    fun isSmartActive(name: String): Boolean {
        return ModuleSmartUtility.isModuleActive(name) ||
            (ModuleSmartVisuals.active && ModuleSmartVisuals.isModuleActive(name))
    }
}
