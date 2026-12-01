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

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartSnapshot
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartUtilityGateTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val defaultSnapshot = SmartAutomation.snapshot
    private val defaultSwitchOn = SmartAutomation.switchOn

    @AfterEach
    fun restore() {
        SmartAutomation.snapshot = defaultSnapshot
        SmartAutomation.switchOn = defaultSwitchOn
    }

    private fun use(master: Boolean, paused: Boolean = false) {
        SmartAutomation.snapshot = {
            SmartSnapshot(master, false, paused, Activity.PATHING, Danger.NONE, pathing = true)
        }
    }

    @Test
    fun `master off keeps today's answer for a disabled module`() {
        use(master = false)
        assertFalse(ModuleSmartUtility.enabled)
        assertFalse(ModuleSmartUtility.isModuleActive("AutoTool"))
        assertFalse(SmartModulesManager.isSmartActive("AutoTool"))
    }

    @Test
    fun `master on runs helpers from their switch with the module disabled`() {
        use(master = true)
        assertTrue(ModuleSmartUtility.isModuleActive("AutoTool"))
        assertTrue(ModuleSmartUtility.isModuleActive("SafeWalk"))
        assertFalse(ModuleSmartUtility.isModuleActive("AutoFish")) // switch off by default
        assertTrue(SmartModulesManager.isSmartActive("AutoTool"))
    }

    @Test
    fun `a paused helper is not reported to Baritone as active`() {
        use(master = true, paused = true)
        assertFalse(ModuleSmartUtility.isModuleActive("AutoTool"))
        assertFalse(ModuleSmartUtility.isModuleActive("SafeWalk"))
        assertFalse(SmartModulesManager.isSmartActive("SafeWalk"))
    }

    @Test
    fun `the old alias is no longer a SmartUtility name`() {
        use(master = true)
        assertFalse(ModuleSmartUtility.isModuleActive("SmartAutomation"))
    }

    @Test
    fun `smart visuals follow their own switch while the master is on`() {
        use(master = false)
        assertFalse(ModuleSmartVisuals.enabled)
        assertFalse(ModuleSmartVisuals.active)
        assertFalse(SmartModulesManager.isSmartActive("TargetHUD"))
        use(master = true, paused = true) // a visual ignores pause
        assertTrue(ModuleSmartVisuals.active)
        assertTrue(SmartModulesManager.isSmartActive("TargetHUD"))
        SmartAutomation.switchOn = { false }
        assertFalse(ModuleSmartVisuals.active)
        assertFalse(SmartModulesManager.isSmartActive("TargetHUD"))
    }

    @Test
    fun `smart visuals read the live state once per question`() {
        var reads = 0
        for (master in listOf(false, true)) {
            SmartAutomation.snapshot = {
                reads++
                SmartSnapshot(master, false, false, Activity.IDLE, Danger.NONE, pathing = false)
            }
            reads = 0
            ModuleSmartVisuals.active
            assertEquals(1, reads, "master=$master")
        }
    }
}
