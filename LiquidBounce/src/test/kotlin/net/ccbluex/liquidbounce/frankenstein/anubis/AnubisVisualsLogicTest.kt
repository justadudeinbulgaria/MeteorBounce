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
package net.ccbluex.liquidbounce.frankenstein.anubis

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleFloatingRelics
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleRelicParticles
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleTargetEsp
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleWeaponInspect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.input.InputBind
import org.lwjgl.glfw.GLFW
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AnubisVisualsLogicTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private const val FORBIDDEN_BLUE_RGB = 0x4677FF
    }

    @Test
    fun `weapon inspect consume decision returns true when all preconditions pass`() {
        assertTrue(
            ModuleWeaponInspect.evaluateConsumeDecision(
                running = true,
                action = GLFW.GLFW_PRESS,
                hasScreen = false,
                matchesKey = true,
                itemEligible = true,
                isSneaking = false,
                sneakSkipsInspect = true,
            ),
        )
        assertTrue(
            ModuleWeaponInspect.evaluateConsumeDecision(
                running = true,
                action = GLFW.GLFW_PRESS,
                hasScreen = false,
                matchesKey = true,
                itemEligible = true,
                isSneaking = true,
                sneakSkipsInspect = false,
            ),
        )
    }

    @Test
    fun `weapon inspect consume decision returns false when gated`() {
        data class GateCase(
            val running: Boolean = true,
            val action: Int = GLFW.GLFW_PRESS,
            val hasScreen: Boolean = false,
            val matchesKey: Boolean = true,
            val itemEligible: Boolean = true,
            val isSneaking: Boolean = false,
            val sneakSkips: Boolean = true,
            val hasOverlay: Boolean = false,
            val isDebugModifierDown: Boolean = false,
        )

        val gatedCases = listOf(
            GateCase(running = false),
            GateCase(hasScreen = true),
            GateCase(hasOverlay = true),
            GateCase(isDebugModifierDown = true),
            GateCase(isSneaking = true, sneakSkips = true),
            GateCase(itemEligible = false),
            GateCase(matchesKey = false),
            GateCase(action = GLFW.GLFW_RELEASE),
            GateCase(action = GLFW.GLFW_REPEAT),
        )

        for (case in gatedCases) {
            assertFalse(
                ModuleWeaponInspect.evaluateConsumeDecision(
                    case.running,
                    case.action,
                    case.hasScreen,
                    case.matchesKey,
                    case.itemEligible,
                    case.isSneaking,
                    case.sneakSkips,
                    case.hasOverlay,
                    case.isDebugModifierDown,
                ),
            )
        }

        assertFalse(
            ModuleWeaponInspect.shouldConsumeInput(
                key = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F),
                action = GLFW.GLFW_PRESS,
                hasScreen = true,
                isSneaking = false,
            ),
        )
    }

    @Test
    fun `weapon inspect shouldConsumeInput blocks overlays and F3 debug chords`() {
        val keyF = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F)
        assertFalse(
            ModuleWeaponInspect.shouldConsumeInput(
                key = keyF,
                action = GLFW.GLFW_PRESS,
                hasScreen = false,
                isSneaking = false,
                hasOverlay = true,
                isDebugModifierDown = false,
            ),
        )
        assertFalse(
            ModuleWeaponInspect.shouldConsumeInput(
                key = keyF,
                action = GLFW.GLFW_PRESS,
                hasScreen = false,
                isSneaking = false,
                hasOverlay = false,
                isDebugModifierDown = true,
            ),
        )
    }

    @Test
    fun `weapon inspect pose returns identity at bounds and finite bounded offsets mid-clip`() {
        for (style in ModuleWeaponInspect.Style.entries) {
            for (rightHand in listOf(true, false)) {
                assertTrue(ModuleWeaponInspect.computeInspectPose(0f, style, rightHand).isIdentity)
                assertTrue(ModuleWeaponInspect.computeInspectPose(-0.25f, style, rightHand).isIdentity)
                assertTrue(ModuleWeaponInspect.computeInspectPose(1f, style, rightHand).isIdentity)
                assertTrue(ModuleWeaponInspect.computeInspectPose(1.5f, style, rightHand).isIdentity)
                assertTrue(ModuleWeaponInspect.computeInspectPose(Float.NaN, style, rightHand).isIdentity)

                val mid = ModuleWeaponInspect.computeInspectPose(0.5f, style, rightHand)
                assertFalse(mid.isIdentity, "Expected non-identity pose at progress=0.5 for $style")

                val components = listOf(
                    mid.translateX,
                    mid.translateY,
                    mid.translateZ,
                    mid.yawDeg,
                    mid.pitchDeg,
                    mid.rollDeg,
                    mid.flipDeg,
                    mid.spinDeg,
                )
                assertTrue(components.all { it.isFinite() }, "Pose components must be finite: $mid")
                assertTrue(abs(mid.translateX) <= 1f && abs(mid.translateY) <= 1f && abs(mid.translateZ) <= 1f)
                assertTrue(
                    abs(mid.yawDeg) <= 180f &&
                        abs(mid.pitchDeg) <= 180f &&
                        abs(mid.rollDeg) <= 180f &&
                        abs(mid.flipDeg) <= 180f &&
                        abs(mid.spinDeg) <= 180f,
                )
            }
        }

        val classicRight = ModuleWeaponInspect.computeInspectPose(0.5f, ModuleWeaponInspect.Style.CLASSIC, rightHand = true)
        val classicLeft = ModuleWeaponInspect.computeInspectPose(0.5f, ModuleWeaponInspect.Style.CLASSIC, rightHand = false)
        assertEquals(-classicRight.translateX, classicLeft.translateX, 1e-4f)
        assertEquals(classicRight.translateY, classicLeft.translateY, 1e-4f)
        assertEquals(-classicRight.yawDeg, classicLeft.yawDeg, 1e-4f)
    }

    @Test
    fun `all four anubis visual modules report engine identity, metadata, and expected defaults`() {
        val modules: List<ClientModule> = listOf(
            ModuleTargetEsp,
            ModuleFloatingRelics,
            ModuleRelicParticles,
            ModuleWeaponInspect,
        )

        modules.forEach { module ->
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
            assertEquals(ModuleCategories.RENDER, module.category)
        }

        assertEquals("TargetEsp", ModuleTargetEsp.name)
        assertEquals(listOf("TargetESP", "AnubisTargetEsp"), ModuleTargetEsp.aliases)
        assertEquals("FloatingRelics", ModuleFloatingRelics.name)
        assertEquals("RelicParticles", ModuleRelicParticles.name)
        assertEquals(listOf("EgyptianParticles"), ModuleRelicParticles.aliases)
        assertEquals("WeaponInspect", ModuleWeaponInspect.name)

        val expectedMain = Color4b(0x10, 0xB9, 0x81, 0xFF)
        val expectedSecond = Color4b(0xF5, 0x9E, 0x0B, 0xFF)
        val expectedHit = Color4b(0xEF, 0x44, 0x44, 0xFF)

        assertEquals(expectedMain, ModuleTargetEsp.settings["MainColor"]?.get())
        assertEquals(expectedSecond, ModuleTargetEsp.settings["SecondColor"]?.get())
        assertEquals(expectedHit, ModuleTargetEsp.settings["HitColor"]?.get())

        assertEquals(expectedMain, ModuleFloatingRelics.settings["MainColor"]?.get())
        assertEquals(expectedSecond, ModuleFloatingRelics.settings["SecondColor"]?.get())

        assertEquals(expectedMain, ModuleRelicParticles.settings["MainColor"]?.get())
        assertEquals(expectedSecond, ModuleRelicParticles.settings["SecondColor"]?.get())

        val inspectBind = ModuleWeaponInspect.settings["InspectKey"]?.get() as? InputBind
        assertEquals(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F), inspectBind?.boundKey)
        assertEquals(1.0f, ModuleWeaponInspect.settings["Speed"]?.get())
        assertEquals(true, ModuleWeaponInspect.settings["DeployAnimation"]?.get())
        assertEquals(true, ModuleWeaponInspect.settings["SneakSkipsInspect"]?.get())

        for (module in modules) {
            for (value in module.settings.values) {
                val raw = value.get()
                if (raw is Color4b) {
                    assertNotEquals(
                        FORBIDDEN_BLUE_RGB,
                        raw.argb and 0xFFFFFF,
                        "${module.name}.${value.name} must never default to #4677ff",
                    )
                }
            }
        }
    }
}
