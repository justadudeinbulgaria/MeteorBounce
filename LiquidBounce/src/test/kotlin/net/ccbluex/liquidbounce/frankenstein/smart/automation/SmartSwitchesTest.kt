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

import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import net.ccbluex.liquidbounce.config.autoconfig.IncludeConfiguration
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartProfiles
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartUtility
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartSwitchesTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `every feature reads its existing default`() {
        val on = SmartFeature.entries.filter(SmartSwitches::isOn).toSet()
        val offByDefault = setOf(SmartFeature.AUTO_FISH, SmartFeature.TOTEM_ON_DANGER, SmartFeature.SMART_TRAVEL)
        assertEquals(SmartFeature.entries.toSet() - offByDefault, on)
    }

    @Test
    fun `setting a feature writes the one existing switch`() {
        SmartSwitches.set(SmartFeature.AUTO_FISH, true)
        assertTrue(ModuleSmartUtility.smartAutoFish)
        SmartSwitches.set(SmartFeature.NO_FALL_LINK, false)
        assertFalse("noFall" in ModuleBaritone.ModuleLinks.on)
        SmartSwitches.set(SmartFeature.AUTO_FISH, false)
        SmartSwitches.set(SmartFeature.NO_FALL_LINK, true)
    }

    @Test
    fun `every feature can be switched off and back on through its own switch`() {
        for (feature in SmartFeature.entries) {
            val before = SmartSwitches.isOn(feature)
            val others = (SmartFeature.entries - feature).associateWith(SmartSwitches::isOn)
            SmartSwitches.set(feature, !before)
            assertEquals(!before, SmartSwitches.isOn(feature), feature.id)
            assertEquals(others, (SmartFeature.entries - feature).associateWith(SmartSwitches::isOn), feature.id)
            SmartSwitches.set(feature, before)
            assertEquals(before, SmartSwitches.isOn(feature), feature.id)
        }
        assertFalse(ModuleSmartProfiles.totemOnDanger)
    }

    @Test
    fun `the master module owns the name and is off by default`() {
        assertEquals("SmartAutomation", ModuleSmartAutomation.name)
        assertFalse(ModuleSmartAutomation.enabled)
        assertFalse(ModuleSmartAutomation.allowUnsafe)
        assertTrue(ModuleSmartAutomation.showActions)
        assertFalse(ModuleSmartAutomation.pauseActive)
        assertTrue(ModuleSmartAutomation.pauseBind.isUnbound)
        assertTrue(ModuleSmartUtility.aliases.none { it.equals("SmartAutomation", ignoreCase = true) })
    }

    @Test
    fun `the live snapshot at the shipped default allows everything and ignores a stale pause`() {
        assertFalse(ModuleSmartAutomation.enabled)
        assertFalse(SmartAutomation.masterOn)
        assertFalse(SmartAutomation.paused)
        assertTrue(SmartFeature.entries.all(SmartAutomation::allows))
        ModuleSmartAutomation.pauseActive = true
        try {
            assertFalse(SmartAutomation.paused)
            assertTrue(SmartFeature.entries.all(SmartAutomation::allows))
        } finally {
            ModuleSmartAutomation.pauseActive = false
        }
    }

    @Test
    fun `the pause bind is left out of a config saved without binds`() {
        val pause = ModuleSmartAutomation.containedValues.single { it.name == "PauseAutomation" }
        val before = AutoConfig.includeConfiguration
        try {
            AutoConfig.includeConfiguration = IncludeConfiguration(includeBinds = false)
            assertTrue(pause.doNotInclude.asBoolean)
            AutoConfig.includeConfiguration = IncludeConfiguration(includeBinds = true)
            assertFalse(pause.doNotInclude.asBoolean)
        } finally {
            AutoConfig.includeConfiguration = before
        }
    }

    @Test
    fun `the settings sit in a Features and an Unsafe group`() {
        fun names(group: ValueGroup) = group.containedValues.map { it.name }
        val top = names(ModuleSmartAutomation)
        assertTrue(top.containsAll(listOf("PauseAutomation", "ShowActions", "Features", "Unsafe")), top.toString())
        val grouped = listOf("ActivityProfiles", "SmartVisuals", "SurvivalSupervisor", "AllowUnsafe", "LavaWalkLink")
        assertTrue(top.none { it in grouped }, top.toString())
        val features = ModuleSmartAutomation.containedValues.single { it.name == "Features" } as ValueGroup
        val unsafe = ModuleSmartAutomation.containedValues.single { it.name == "Unsafe" } as ValueGroup
        assertEquals(listOf("ActivityProfiles", "SmartVisuals", "SurvivalSupervisor"), names(features))
        assertEquals(listOf("AllowUnsafe", "LavaWalkLink"), names(unsafe))
        // The Features group holds no feature that needs AllowUnsafe, the Unsafe group no safe one
        assertFalse(
            SmartFeature.ACTIVITY_PROFILES.risk.unsafe ||
                SmartFeature.SMART_VISUALS.risk.unsafe ||
                SmartFeature.SURVIVAL_SUPERVISOR.risk.unsafe,
        )
        assertTrue(SmartFeature.LAVA_WALK_LINK.risk.unsafe)
    }

    @Test
    fun `every grouped setting and both groups have an en_us description`() {
        ModuleSmartAutomation.walkKeyPath()
        val lang = checkNotNull(javaClass.getResourceAsStream("/resources/liquidbounce/lang/en_us.json")) {
            "en_us.json is not on the test classpath"
        }.bufferedReader().use { it.readText() }
        val own = setOf("PauseAutomation", "ShowActions", "Features", "Unsafe")
        val values = ModuleSmartAutomation.containedValues.filter { it.name in own }.flatMap {
            if (it is ValueGroup) listOf(it) + it.containedValues else listOf(it)
        }
        assertEquals(9, values.size)
        for (value in values) {
            val key = checkNotNull(value.descriptionKey).replaceFirst("liquidbounce.", "meteorbounce.")
            assertTrue("\"$key\"" in lang, key)
        }
        val unsafe = ModuleSmartAutomation.containedValues.single { it.name == "Unsafe" } as ValueGroup
        assertEquals(
            "liquidbounce.module.smartAutomation.unsafe.allowUnsafe.description",
            unsafe.containedValues.first().descriptionKey,
        )
    }

    @Test
    fun `an update naming an unknown feature changes nothing`() {
        val bad = SmartUpdate(allowUnsafe = true, features = mapOf("totemOnDanger" to true, "nope" to true))
        assertEquals("Unknown smart feature: nope", SmartSwitches.apply(bad))
        assertFalse(ModuleSmartAutomation.allowUnsafe)
        assertFalse(ModuleSmartProfiles.totemOnDanger)
        val valueless = SmartUpdate(allowUnsafe = true, features = mapOf("totemOnDanger" to true, "autoTool" to null))
        assertEquals("Smart feature needs true or false: autoTool", SmartSwitches.apply(valueless))
        assertFalse(ModuleSmartAutomation.allowUnsafe)
        assertFalse(ModuleSmartProfiles.totemOnDanger)
        try {
            assertNull(SmartSwitches.apply(SmartUpdate(features = mapOf("totemOnDanger" to true))))
            assertTrue(ModuleSmartProfiles.totemOnDanger)
        } finally {
            SmartSwitches.set(SmartFeature.TOTEM_ON_DANGER, false)
        }
    }

    @Test
    fun `master off refuses an update that switches an unsafe feature on, whole`() {
        assertFalse(ModuleSmartAutomation.enabled)
        val update = SmartUpdate(
            showActions = false,
            features = mapOf("autoTool" to false, "autoFish" to true, "smartTravel" to true),
        )
        try {
            assertEquals(
                "Smart Automation is off: turn the master on to switch on autoFish, smartTravel",
                SmartSwitches.apply(update),
            )
            assertTrue(ModuleSmartAutomation.showActions)
            assertTrue(ModuleSmartUtility.autoTool)
            assertFalse(ModuleSmartUtility.smartAutoFish)
            assertFalse(ModuleBaritone.SmartSettings.autoUpgradeGoto)
            // Saying so in the body does not help either: the master is still off after it
            assertNotNull(SmartSwitches.apply(SmartUpdate(master = false, features = mapOf("autoFish" to true))))
            assertFalse(ModuleSmartUtility.smartAutoFish)
        } finally {
            ModuleSmartAutomation.showActions = true
            SmartSwitches.set(SmartFeature.AUTO_TOOL, true)
            SmartSwitches.set(SmartFeature.AUTO_FISH, false)
            SmartSwitches.set(SmartFeature.SMART_TRAVEL, false)
        }
    }

    @Test
    fun `master off still switches an unsafe feature off, and leaves one that is on alone`() {
        assertFalse(ModuleSmartAutomation.enabled)
        assertTrue(SmartSwitches.isOn(SmartFeature.NO_FALL_LINK))
        try {
            // On already: nothing is switched on, so nothing is refused
            assertNull(SmartSwitches.apply(SmartUpdate(features = mapOf("noFallLink" to true, "lavaWalkLink" to true))))
            assertTrue(SmartSwitches.isOn(SmartFeature.NO_FALL_LINK))
            assertNull(SmartSwitches.apply(SmartUpdate(features = mapOf("noFallLink" to false))))
            assertFalse(SmartSwitches.isOn(SmartFeature.NO_FALL_LINK))
            // Off now, and so locked like any other unsafe feature
            assertNotNull(SmartSwitches.apply(SmartUpdate(features = mapOf("noFallLink" to true))))
            assertFalse(SmartSwitches.isOn(SmartFeature.NO_FALL_LINK))
        } finally {
            SmartSwitches.set(SmartFeature.NO_FALL_LINK, true)
        }
    }

    // The master cannot be switched on in a test (see below), so the rule is asked directly
    @Test
    fun `the lock looks at the master as it is after the update`() {
        val off: (SmartFeature) -> Boolean = { false }
        val fish = mapOf("autoFish" to true, "autoTool" to true, "smartTravel" to false)
        assertEquals(listOf("autoFish"), SmartUpdate(features = fish).lockedFeatures(masterOn = false, off))
        assertTrue(SmartUpdate(master = true, features = fish).lockedFeatures(masterOn = false, off).isEmpty())
        assertTrue(SmartUpdate(features = fish).lockedFeatures(masterOn = true, off).isEmpty())
        assertEquals(
            listOf("autoFish"),
            SmartUpdate(master = false, features = fish).lockedFeatures(masterOn = true, off),
        )
        assertTrue(SmartUpdate(features = fish).lockedFeatures(masterOn = false) { true }.isEmpty())
        assertTrue(SmartUpdate(master = false).lockedFeatures(masterOn = true, off).isEmpty())
        // An unknown or valueless feature is named first
        val mixed = SmartUpdate(features = mapOf("autoFish" to true, "nope" to true))
        assertEquals("Unknown smart feature: nope", mixed.refusal(masterOn = false, off))
        assertNull(SmartUpdate(master = true, features = fish).refusal(masterOn = false, off))
    }

    @Test
    fun `pause is taken only while the master is on after the update`() {
        assertTrue(pauseAfterUpdate(requested = true, masterOn = true, current = false))
        assertFalse(pauseAfterUpdate(requested = false, masterOn = true, current = true))
        assertFalse(pauseAfterUpdate(requested = true, masterOn = false, current = false))
        assertTrue(pauseAfterUpdate(requested = null, masterOn = true, current = true))
        assertFalse(pauseAfterUpdate(requested = null, masterOn = false, current = false))
    }

    // The master cannot be switched on here: enabling a module launches on a scope that needs the
    // running client. These are the branches of apply that work without it.
    @Test
    fun `an update with the master off sets showActions and leaves pause alone`() {
        try {
            assertNull(SmartSwitches.apply(SmartUpdate(paused = true, showActions = false)))
            assertFalse(ModuleSmartAutomation.pauseActive)
            assertFalse(ModuleSmartAutomation.showActions)
            assertNull(SmartSwitches.apply(SmartUpdate(master = false, paused = true, showActions = true)))
            assertFalse(ModuleSmartAutomation.enabled)
            assertFalse(ModuleSmartAutomation.pauseActive)
            assertTrue(ModuleSmartAutomation.showActions)
        } finally {
            ModuleSmartAutomation.pauseActive = false
            ModuleSmartAutomation.showActions = true
        }
    }
}
