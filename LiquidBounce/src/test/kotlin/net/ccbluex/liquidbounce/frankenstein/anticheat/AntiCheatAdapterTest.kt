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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AntiCheatAdapterTest {

    private class FakeAdaptationTarget : AdaptationTarget {
        val enabledModules = mutableMapOf<String, Boolean>()
        val modes = mutableMapOf<Pair<String, String>, String>()
        val availableModes = mutableMapOf<Pair<String, String>, Set<String>>()
        val floats = mutableMapOf<Pair<String, String>, Float>()
        val floatFloors = mutableMapOf<Pair<String, String>, Float>()
        val booleans = mutableMapOf<Pair<String, String>, Boolean>()
        var onEnabledCallback: ((String) -> Unit)? = null
        override var rotationHumanSmoothing: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    mutationCount++
                }
            }

        override var rotationJitter: Float = 0.0f
            set(value) {
                if (field != value) {
                    field = value
                    mutationCount++
                }
            }

        var mutationCount: Int = 0

        fun addModule(name: String, enabled: Boolean = true) {
            enabledModules[name.lowercase()] = enabled
        }

        fun setInitialMode(
            moduleName: String,
            groupPath: String,
            current: String,
            allowed: Set<String> = emptySet()
        ) {
            val key = moduleName.lowercase() to groupPath.lowercase()
            modes[key] = current
            if (allowed.isNotEmpty()) {
                availableModes[key] = allowed + current
            }
        }

        fun setInitialFloat(moduleName: String, valuePath: String, value: Float) {
            floats[moduleName.lowercase() to valuePath.lowercase()] = value
        }

        fun setInitialBoolean(moduleName: String, valuePath: String, value: Boolean) {
            booleans[moduleName.lowercase() to valuePath.lowercase()] = value
        }

        override fun isModuleEnabled(moduleName: String): Boolean =
            enabledModules[moduleName.lowercase()] == true

        override fun setModuleEnabled(moduleName: String, enabled: Boolean): Boolean {
            val key = moduleName.lowercase()
            if (key !in enabledModules) return false
            if (enabledModules[key] != enabled) {
                enabledModules[key] = enabled
                mutationCount++
                if (enabled) {
                    onEnabledCallback?.invoke(moduleName)
                }
            }
            return true
        }

        override fun getMode(moduleName: String, groupPath: String): String? =
            modes[moduleName.lowercase() to groupPath.lowercase()]

        override fun setMode(moduleName: String, groupPath: String, modeTag: String): Boolean {
            val key = moduleName.lowercase() to groupPath.lowercase()
            if (key !in modes) return false
            val allowed = availableModes[key]
            if (allowed != null && allowed.none { it.equals(modeTag, ignoreCase = true) }) {
                return false
            }
            if (!modes[key].equals(modeTag, ignoreCase = true)) {
                modes[key] = modeTag
                mutationCount++
            }
            return true
        }

        override fun getFloat(moduleName: String, valuePath: String): Float? =
            floats[moduleName.lowercase() to valuePath.lowercase()]

        override fun setFloat(moduleName: String, valuePath: String, value: Float): Boolean {
            val key = moduleName.lowercase() to valuePath.lowercase()
            if (key !in floats) return false
            val floorVal = floatFloors[key]
            val stored = if (floorVal != null) maxOf(value, floorVal) else value
            if (floats[key] != stored) {
                floats[key] = stored
                mutationCount++
            }
            return true
        }

        override fun getBoolean(moduleName: String, valuePath: String): Boolean? =
            booleans[moduleName.lowercase() to valuePath.lowercase()]

        override fun setBoolean(moduleName: String, valuePath: String, value: Boolean): Boolean {
            val key = moduleName.lowercase() to valuePath.lowercase()
            if (key !in booleans) return false
            if (booleans[key] != value) {
                booleans[key] = value
                mutationCount++
            }
            return true
        }

        fun setInitialRotation(smoothing: Boolean, jitterVal: Float) {
            rotationHumanSmoothing = smoothing
            rotationJitter = jitterVal
            mutationCount = 0
        }
    }

    private fun fullTarget(): FakeAdaptationTarget = FakeAdaptationTarget().apply {
        addModule("Velocity", enabled = true)
        setInitialMode("Velocity", "Mode", "Modify")

        addModule("Speed", enabled = true)
        setInitialMode("Speed", "Mode", "Custom")

        addModule("NoSlow", enabled = true)
        setInitialMode("NoSlow", "Blocking.Choice", "Reuse")
        setInitialMode("NoSlow", "Consume.Mode", "None")
        setInitialMode("NoSlow", "Bow.Choice", "None")
        setInitialBoolean("NoSlow", "Sneaking", true)

        addModule("NoFall", enabled = true)
        setInitialMode("NoFall", "Mode", "SpoofGround")

        addModule("LiquidWalk", enabled = true)
        setInitialMode("LiquidWalk", "Mode", "Vanilla")

        addModule("Fly", enabled = true)
        setInitialMode("Fly", "Mode", "Vanilla")

        addModule("Scaffold", enabled = true)
        setInitialMode("Scaffold", "Tower", "Motion")
        setInitialBoolean("Scaffold", "AutoSpeed", true)
        setInitialFloat("Scaffold", "Timer", 1.5f)

        addModule("Timer", enabled = true)
        setInitialMode("Timer", "Mode", "Classic")
        setInitialFloat("Timer", "Mode.Classic.Speed", 2.0f)
        setInitialFloat("Timer", "Mode.Pulse.BoostSpeed", 2.0f)
        setInitialFloat("Timer", "Mode.Boost.BoostSpeed", 1.5f)

        addModule("Disabler", enabled = true)
        setInitialBoolean("Disabler", "SwingOrder", true)

        addModule("CrystalAura", enabled = true)
        addModule("KillAura", enabled = true)

        setInitialRotation(smoothing = false, jitterVal = 0.01f)
    }

    @Test
    fun `adapt defaults to false and makes zero mutations when disabled`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)

        assertFalse(adapter.adaptEnabled)
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)
        adapter.onModuleEnabled("Velocity")
        assertNull(adapter.stepDownModule("Velocity", AntiCheatProfile.GRIM_AC))

        assertEquals(0, target.mutationCount)
        assertTrue(adapter.activeAdaptations().isEmpty())
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals(2.0f, target.getFloat("Timer", "Mode.Classic.Speed"))
        assertTrue(target.isModuleEnabled("Fly"))
    }

    @Test
    fun `GrimAC balanced adapts modes, caps timer, disables SwingOrder and enables human rotations`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)

        assertEquals("Grim2371", target.getMode("Velocity", "Mode"))
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))
        assertEquals("Grim2371", target.getMode("NoSlow", "Blocking.Choice"))
        assertEquals("Grim2371", target.getMode("NoSlow", "Consume.Mode"))
        assertEquals("Grim2371", target.getMode("NoSlow", "Bow.Choice"))
        assertEquals("Grim2371-1.9+", target.getMode("NoFall", "Mode"))
        assertEquals("Grim2859-V", target.getMode("Fly", "Mode"))
        assertEquals("None", target.getMode("Scaffold", "Tower"))
        assertEquals(false, target.getBoolean("Scaffold", "AutoSpeed"))
        assertEquals(false, target.getBoolean("Disabler", "SwingOrder"))
        assertEquals(false, target.getBoolean("NoSlow", "Sneaking"))
        assertEquals(1.0f, target.getFloat("Timer", "Mode.Classic.Speed"))
        assertEquals(1.0f, target.getFloat("Scaffold", "Timer"))
        assertTrue(target.isModuleEnabled("Fly"))
        assertTrue(target.rotationHumanSmoothing)
        assertTrue(target.rotationJitter >= 0.05f)

        val plan = AntiCheatProfileRules.planFor(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertTrue(plan.strictGcdRotations)
        assertFalse(plan.legacySwingOrder)
        assertEquals(1.0f, plan.timerCeiling)
        assertTrue(HygieneRule.ROTATION_SANITIZER in plan.recommendedHygiene)
    }

    @Test
    fun `NCP adapts modes and timer ceilings across all three strictness levels`() {
        for ((strictness, expectedTimer, expectedSpeed) in listOf(
            Triple(AdaptStrictness.CONSERVATIVE, 1.0f, "LegitHop"),
            Triple(AdaptStrictness.BALANCED, 1.08f, "LegitHop"),
            Triple(AdaptStrictness.ANARCHY_LOOSE, 1.15f, "NCP")
        )) {
            val target = fullTarget()
            val adapter = AntiCheatAdapter(target)
            adapter.adaptEnabled = true

            adapter.apply(AntiCheatProfile.NCP, strictness)

            assertEquals(expectedSpeed, target.getMode("Speed", "Mode"))
            assertEquals("NoCheatPlus", target.getMode("LiquidWalk", "Mode"))
            assertEquals(false, target.getBoolean("Scaffold", "AutoSpeed"))

            if (strictness == AdaptStrictness.CONSERVATIVE) {
                assertFalse(target.isModuleEnabled("Fly"))
                assertFalse(target.isModuleEnabled("Timer"))
                assertEquals("MLG", target.getMode("NoFall", "Mode"))
                assertEquals("JumpReset", target.getMode("Velocity", "Mode"))
            } else {
                assertTrue(target.isModuleEnabled("Fly"))
                assertEquals("NcpClip", target.getMode("Fly", "Mode"))
                assertEquals("Packet", target.getMode("NoFall", "Mode"))
                assertEquals("Reduce", target.getMode("Velocity", "Mode"))
                assertEquals(expectedTimer, target.getFloat("Timer", "Mode.Classic.Speed"))
            }

            val plan = AntiCheatProfileRules.planFor(AntiCheatProfile.NCP, strictness)
            assertEquals(expectedTimer, plan.timerCeiling)
            assertTrue(plan.legacySwingOrder)
            assertFalse(plan.strictGcdRotations)
        }
    }

    @Test
    fun `Anarchy Strict hybrid combines Grim and NCP rules while leaving combat modules untouched`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.ANARCHY_STRICT, AdaptStrictness.BALANCED)
        assertEquals("Grim2371", target.getMode("Velocity", "Mode"))
        assertEquals("Grim2371", target.getMode("NoSlow", "Blocking.Choice"))
        assertEquals("Grim2371-1.9+", target.getMode("NoFall", "Mode"))
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))
        assertEquals("NoCheatPlus", target.getMode("LiquidWalk", "Mode"))
        assertEquals(1.02f, target.getFloat("Timer", "Mode.Classic.Speed"))
        assertEquals(false, target.getBoolean("Disabler", "SwingOrder"))
        assertEquals(false, target.getBoolean("NoSlow", "Sneaking"))
        assertTrue(target.isModuleEnabled("CrystalAura"))
        assertTrue(target.isModuleEnabled("KillAura"))

        adapter.apply(AntiCheatProfile.ANARCHY_STRICT, AdaptStrictness.ANARCHY_LOOSE)
        assertEquals(1.08f, target.getFloat("Timer", "Mode.Classic.Speed"))
        assertTrue(target.isModuleEnabled("Fly"))
        assertTrue(target.isModuleEnabled("Timer"))
    }

    private fun assertProfileModes(expectations: List<Pair<AntiCheatProfile, Map<Pair<String, String>, String>>>) {
        for ((profile, checks) in expectations) {
            val target = fullTarget()
            val adapter = AntiCheatAdapter(target)
            adapter.adaptEnabled = true
            adapter.apply(profile, AdaptStrictness.BALANCED)

            for ((moduleAndGroup, expectedMode) in checks) {
                assertEquals(
                    expectedMode,
                    target.getMode(moduleAndGroup.first, moduleAndGroup.second),
                    "Mismatch for $profile -> ${moduleAndGroup.first}.${moduleAndGroup.second}"
                )
            }
        }
    }

    @Test
    fun `Vulcan, Polar, Intave, and Matrix apply verified tags`() {
        assertProfileModes(
            listOf(
                AntiCheatProfile.VULCAN to mapOf(
                    ("Speed" to "Mode") to "Vulcan288",
                    ("Fly" to "Mode") to "Vulcan286-113",
                    ("LiquidWalk" to "Mode") to "Vulcan291",
                    ("NoFall" to "Mode") to "Vulcan277",
                    ("Scaffold" to "Tower") to "Vulcan",
                    ("Velocity" to "Mode") to "Reduce"
                ),
                AntiCheatProfile.POLAR to mapOf(
                    ("Velocity" to "Mode") to "JumpReset",
                    ("Speed" to "Mode") to "Intave14",
                    ("NoSlow" to "Blocking.Choice") to "Intave14",
                    ("NoSlow" to "Consume.Mode") to "Intave14"
                ),
                AntiCheatProfile.INTAVE to mapOf(
                    ("Velocity" to "Mode") to "Intave",
                    ("Speed" to "Mode") to "Intave14",
                    ("NoSlow" to "Blocking.Choice") to "Intave14",
                    ("NoSlow" to "Consume.Mode") to "Intave14"
                ),
                AntiCheatProfile.MATRIX to mapOf(
                    ("Speed" to "Mode") to "Matrix7",
                    ("Velocity" to "Mode") to "Reduce",
                    ("NoFall" to "Mode") to "MLG"
                )
            )
        )
    }

    @Test
    fun `Spartan, Karhu, Verus, and Hypixel apply verified tags`() {
        assertProfileModes(
            listOf(
                AntiCheatProfile.SPARTAN to mapOf(
                    ("Speed" to "Mode") to "Spartan-4.0.4.3",
                    ("Fly" to "Mode") to "Spartan524",
                    ("NoFall" to "Mode") to "MLG"
                ),
                AntiCheatProfile.KARHU to mapOf(
                    ("Scaffold" to "Tower") to "Karhu",
                    ("Velocity" to "Mode") to "JumpReset",
                    ("Speed" to "Mode") to "LegitHop"
                ),
                AntiCheatProfile.VERUS to mapOf(
                    ("Speed" to "Mode") to "VerusB3882",
                    ("Fly" to "Mode") to "VerusB3896Flat",
                    ("LiquidWalk" to "Mode") to "VerusB3901",
                    ("NoFall" to "Mode") to "Verus"
                ),
                AntiCheatProfile.HYPIXEL to mapOf(
                    ("Speed" to "Mode") to "HypixelLowHop",
                    ("Velocity" to "Mode") to "Hypixel",
                    ("NoFall" to "Mode") to "Hypixel",
                    ("Fly" to "Mode") to "Hypixel",
                    ("Scaffold" to "Tower") to "Hypixel"
                )
            )
        )
    }

    @Test
    fun `Vanilla, Unknown, and Auto profiles apply zero forced mutations`() {
        for (profile in listOf(AntiCheatProfile.VANILLA, AntiCheatProfile.UNKNOWN, AntiCheatProfile.AUTO)) {
            val target = fullTarget()
            val adapter = AntiCheatAdapter(target)
            adapter.adaptEnabled = true

            adapter.apply(profile, AdaptStrictness.CONSERVATIVE)

            assertEquals(0, target.mutationCount, "Expected zero mutations for $profile")
            assertTrue(adapter.activeAdaptations().isEmpty())
            assertFalse(target.rotationHumanSmoothing)
        }
    }

    @Test
    fun `switching profiles restores unneeded overrides and preserves original values for final restore`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("Grim2371", target.getMode("NoSlow", "Blocking.Choice"))
        assertEquals(false, target.getBoolean("Disabler", "SwingOrder"))
        assertEquals("Grim2371", target.getMode("Velocity", "Mode"))
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))

        // Switch from GrimAC to NCP: NoSlow & Disabler.SwingOrder should revert cleanly; Velocity/Speed update
        adapter.apply(AntiCheatProfile.NCP, AdaptStrictness.BALANCED)
        assertEquals("Reuse", target.getMode("NoSlow", "Blocking.Choice"))
        assertEquals(true, target.getBoolean("Disabler", "SwingOrder"))
        assertEquals("Reduce", target.getMode("Velocity", "Mode"))
        assertEquals("LegitHop", target.getMode("Speed", "Mode"))

        // Verify true original values were NOT lost across profile switch
        val velocityRecord = adapter.activeAdaptations().first { it.moduleName == "Velocity" }
        assertEquals("Modify", velocityRecord.originalValue)
        assertEquals("Reduce", velocityRecord.adaptedValue)

        // Toggle OFF restores EVERYTHING back to original pre-adapt values
        adapter.adaptEnabled = false
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals("Custom", target.getMode("Speed", "Mode"))
        assertEquals("Vanilla", target.getMode("LiquidWalk", "Mode"))
        assertEquals("SpoofGround", target.getMode("NoFall", "Mode"))
        assertEquals("Vanilla", target.getMode("Fly", "Mode"))
        assertEquals(true, target.getBoolean("Scaffold", "AutoSpeed"))
        assertEquals(2.0f, target.getFloat("Timer", "Mode.Classic.Speed"))
        assertFalse(target.rotationHumanSmoothing)
        assertEquals(0.01f, target.rotationJitter)
        assertTrue(adapter.activeAdaptations().isEmpty())
    }

    @Test
    fun `manual user edit while Adapt is ON pins setting against re-apply, profile switch, and restore`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))
        assertEquals("Grim2371", target.getMode("NoSlow", "Blocking.Choice"))

        // User manually changes Speed.Mode and NoSlow.Blocking.Choice directly
        target.setMode("Speed", "Mode", "Matrix7")
        target.setMode("NoSlow", "Blocking.Choice", "Blink")

        // Re-applying GrimAC must NOT overwrite user's manual edits
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("Matrix7", target.getMode("Speed", "Mode"))
        assertEquals("Blink", target.getMode("NoSlow", "Blocking.Choice"))
        assertTrue(adapter.activeAdaptations().first { it.key == "Speed.Mode" }.userPinned)

        // Switching to NCP must NOT overwrite Speed.Mode AND must NOT revert user-edited NoSlow.Blocking.Choice
        adapter.apply(AntiCheatProfile.NCP, AdaptStrictness.BALANCED)
        assertEquals("Matrix7", target.getMode("Speed", "Mode"))
        assertEquals("Blink", target.getMode("NoSlow", "Blocking.Choice"))
        assertEquals("Reduce", target.getMode("Velocity", "Mode"))

        // Restoring all must restore non-pinned Velocity.Mode but preserve user's Matrix7 & Blink!
        adapter.restoreAll()
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals("Matrix7", target.getMode("Speed", "Mode"))
        assertEquals("Blink", target.getMode("NoSlow", "Blocking.Choice"))
    }

    @Test
    fun `explicit markUserPinned prevents adaptation and restore clobbering`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.markUserPinned("Velocity.Mode")
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)

        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))

        adapter.restoreAll()
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals("Custom", target.getMode("Speed", "Mode"))
    }

    @Test
    fun `conservative disables high-risk modules only unless exempt and restores when switching to balanced`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true
        adapter.setExemptModules(setOf("Fly"))

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)

        // Fly is exempt -> stays enabled AND untouched
        assertTrue(target.isModuleEnabled("Fly"))
        assertEquals("Vanilla", target.getMode("Fly", "Mode"))
        // Timer is NOT exempt -> disabled on Conservative
        assertFalse(target.isModuleEnabled("Timer"))

        // Switching to BALANCED restores Timer cleanly and caps its speed
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertTrue(target.isModuleEnabled("Timer"))
        assertEquals(1.0f, target.getFloat("Timer", "Mode.Classic.Speed"))

        // Adding Timer to exempt list while Adapt is ON immediately restores Timer's speed
        adapter.setExemptModules(setOf("Fly", "Timer"))
        assertEquals(2.0f, target.getFloat("Timer", "Mode.Classic.Speed"))
    }

    @Test
    fun `onModuleEnabled adapts newly enabled module immediately while Adapt is ON`() {
        val target = FakeAdaptationTarget().apply {
            addModule("Velocity", enabled = false)
            setInitialMode("Velocity", "Mode", "Modify")
            addModule("Speed", enabled = false)
            setInitialMode("Speed", "Mode", "Custom")
        }
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)

        // Disabled modules were NOT mutated
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
        assertEquals("Custom", target.getMode("Speed", "Mode"))

        // User turns Velocity ON while Adapt is active
        target.setModuleEnabled("Velocity", true)
        adapter.onModuleEnabled("Velocity")

        assertEquals("Grim2371", target.getMode("Velocity", "Mode"))
        assertEquals("Custom", target.getMode("Speed", "Mode"))

        // Restore reverts Velocity cleanly
        adapter.restoreAll()
        assertEquals("Modify", target.getMode("Velocity", "Mode"))
    }

    @Test
    fun `restoreAll guards onModuleEnabled re-entrancy and preserves user pins while adapt stays ON`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        target.onEnabledCallback = { moduleName -> adapter.onModuleEnabled(moduleName) }
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)
        assertFalse(target.isModuleEnabled("Fly"))

        // User pins Velocity.Mode to a custom choice
        target.setMode("Velocity", "Mode", "Reduce")
        adapter.markUserPinned("Velocity.Mode")

        // Manual restoreAll while adaptEnabled stays TRUE must:
        // 1) Re-enable Fly without re-entrant onModuleEnabled re-adapting Fly.Mode or pinning Fly.Enabled
        // 2) Preserve Velocity.Mode pin on subsequent apply()
        adapter.restoreAll()
        assertTrue(target.isModuleEnabled("Fly"))
        assertEquals("Vanilla", target.getMode("Fly", "Mode"))
        assertEquals("Reduce", target.getMode("Velocity", "Mode"))
        assertTrue(adapter.activeAdaptations().isEmpty())

        // Re-applying GrimAC Conservative still respects preserved Velocity.Mode pin AND can still disable Fly
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)
        assertEquals("Reduce", target.getMode("Velocity", "Mode"))
        assertFalse(target.isModuleEnabled("Fly"))

        // Turning adaptEnabled OFF clears pins cleanly
        adapter.adaptEnabled = false
        assertTrue(target.isModuleEnabled("Fly"))
        assertEquals("Vanilla", target.getMode("Fly", "Mode"))
        assertEquals("Reduce", target.getMode("Velocity", "Mode"))
    }

    @Test
    fun `disabled modules restore stale overrides and user-enabled conservative modules stay on`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        // Apply GrimAC, then user turns Speed OFF, then switches to NCP -> stale Speed override restores
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("GrimCollide", target.getMode("Speed", "Mode"))
        target.setModuleEnabled("Speed", false)
        adapter.apply(AntiCheatProfile.NCP, AdaptStrictness.BALANCED)
        assertEquals("Custom", target.getMode("Speed", "Mode"))

        // In Conservative mode, if user deliberately turns Fly ON (even if previously OFF), apply won't turn it off
        target.setModuleEnabled("Fly", false)
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)
        target.setModuleEnabled("Fly", true)
        adapter.onModuleEnabled("Fly")
        assertEquals("Grim2859-V", target.getMode("Fly", "Mode"))

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.CONSERVATIVE)
        assertTrue(target.isModuleEnabled("Fly"))
        assertEquals("Grim2859-V", target.getMode("Fly", "Mode"))
    }

    @Test
    fun `clamped float read-back avoids false userPinned and stepDown prefers active Timer sub-mode`() {
        val target = fullTarget().apply {
            floatFloors["timer" to "mode.classic.speed"] = 1.05f
            setInitialMode("Timer", "Mode", "Pulse")
        }
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        // GrimAC tries to cap Classic.Speed to 1.0f, target clamps to 1.05f -> must NOT false-pin
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals(1.05f, target.getFloat("Timer", "Mode.Classic.Speed"))
        val classicRecord = adapter.activeAdaptations().first { it.key == "Timer.Mode.Classic.Speed" }
        assertFalse(classicRecord.userPinned)

        // Under NCP Anarchy Loose with Timer.Mode == Pulse, stepDownModule must step Pulse.BoostSpeed first
        adapter.apply(AntiCheatProfile.NCP, AdaptStrictness.ANARCHY_LOOSE)
        assertEquals(1.15f, target.getFloat("Timer", "Mode.Pulse.BoostSpeed"))
        val step = adapter.stepDownModule("Timer", AntiCheatProfile.NCP)
        assertNotNull(step)
        assertTrue(step.contains("Mode.Pulse.BoostSpeed"))
        assertEquals(1.0f, target.getFloat("Timer", "Mode.Pulse.BoostSpeed"))
        assertEquals(1.15f, target.getFloat("Timer", "Mode.Classic.Speed"))
    }

    @Test
    fun `stepDownModule tightens flagging module mode and timer cap without fighting user pins`() {
        val target = fullTarget()
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("Grim2371", target.getMode("Velocity", "Mode"))

        val stepDesc = adapter.stepDownModule("Velocity", AntiCheatProfile.GRIM_AC)
        assertNotNull(stepDesc)
        assertTrue(stepDesc.contains("JumpReset"))
        assertEquals("JumpReset", target.getMode("Velocity", "Mode"))

        // Already at safest step-down mode -> returns null
        assertNull(adapter.stepDownModule("Velocity", AntiCheatProfile.GRIM_AC))

        // Routine re-apply of same profile must NOT undo watchdog step-down
        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)
        assertEquals("JumpReset", target.getMode("Velocity", "Mode"))

        // Switching to a different profile clears step-down lock and applies new profile cleanly
        adapter.apply(AntiCheatProfile.HYPIXEL, AdaptStrictness.BALANCED)
        assertEquals("Hypixel", target.getMode("Velocity", "Mode"))

        // Restore still restores back to original pre-adapt "Modify"
        adapter.restoreAll()
        assertEquals("Modify", target.getMode("Velocity", "Mode"))

        // Numeric step-down on NCP Anarchy Loose Timer (1.15f -> 1.0f)
        adapter.adaptEnabled = true
        adapter.apply(AntiCheatProfile.NCP, AdaptStrictness.ANARCHY_LOOSE)
        assertEquals(1.15f, target.getFloat("Timer", "Mode.Classic.Speed"))

        val timerStep = adapter.stepDownModule("Timer", AntiCheatProfile.NCP)
        assertNotNull(timerStep)
        assertEquals(1.0f, target.getFloat("Timer", "Mode.Classic.Speed"))

        // User-pinned module cannot be stepped down
        target.setMode("Speed", "Mode", "Custom")
        assertNull(adapter.stepDownModule("Speed", AntiCheatProfile.NCP))
        assertEquals("Custom", target.getMode("Speed", "Mode"))
    }

    @Test
    fun `already compliant values are not needlessly snapshotted or mutated`() {
        val target = FakeAdaptationTarget().apply {
            addModule("Velocity", enabled = true)
            setInitialMode("Velocity", "Mode", "Grim2371")
            addModule("Timer", enabled = true)
            setInitialFloat("Timer", "Mode.Classic.Speed", 0.8f)
            setInitialRotation(smoothing = true, jitterVal = 0.06f)
        }
        val adapter = AntiCheatAdapter(target)
        adapter.adaptEnabled = true

        adapter.apply(AntiCheatProfile.GRIM_AC, AdaptStrictness.BALANCED)

        assertEquals(0, target.mutationCount)
        assertTrue(adapter.activeAdaptations().isEmpty())
        assertEquals(0.8f, target.getFloat("Timer", "Mode.Classic.Speed"))
    }
}
