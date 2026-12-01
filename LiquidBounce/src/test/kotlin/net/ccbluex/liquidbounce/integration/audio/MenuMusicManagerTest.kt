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
package net.ccbluex.liquidbounce.integration.audio

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class MenuMusicManagerTest {

    @Test
    fun `shouldPlayMenuMusic plays only in menus when initialized, enabled, and not self-destructed`() {
        assertTrue(
            MenuMusicManager.shouldPlayMenuMusic(
                enabled = true,
                selfDestructed = false,
                inWorld = false,
                initialized = true,
            )
        )
        assertFalse(
            MenuMusicManager.shouldPlayMenuMusic(
                enabled = false,
                selfDestructed = false,
                inWorld = false,
                initialized = true,
            )
        )
        assertFalse(
            MenuMusicManager.shouldPlayMenuMusic(
                enabled = true,
                selfDestructed = true,
                inWorld = false,
                initialized = true,
            )
        )
        assertFalse(
            MenuMusicManager.shouldPlayMenuMusic(
                enabled = true,
                selfDestructed = false,
                inWorld = true,
                initialized = true,
            )
        )
        assertFalse(
            MenuMusicManager.shouldPlayMenuMusic(
                enabled = true,
                selfDestructed = false,
                inWorld = false,
                initialized = false,
            )
        )
    }

    @Test
    fun `stepFadeVolume fades smoothly in and out without overshooting bounds`() {
        val up = MenuMusicManager.stepFadeVolume(current = 0.01f, target = 0.65f, fadingIn = true)
        assertTrue(up > 0.01f && up < 0.1f, "Fade-in step should rise gently: $up")

        val clampedUp = MenuMusicManager.stepFadeVolume(current = 0.64f, target = 0.65f, fadingIn = true)
        assertEquals(0.65f, clampedUp, 1e-5f)

        val down = MenuMusicManager.stepFadeVolume(current = 0.65f, target = 0f, fadingIn = false)
        assertTrue(down < 0.65f && down > 0.50f, "Fade-out step should decay smoothly: $down")

        val clampedDown = MenuMusicManager.stepFadeVolume(current = 0.02f, target = 0f, fadingIn = false)
        assertEquals(0f, clampedDown, 1e-5f)
    }

    @Test
    fun `shouldInterceptStream matches cosmic sound path only when no custom override is registered`() {
        val cosmicPath = MenuMusicManager.soundStreamPath
        assertTrue(cosmicPath.path.endsWith("sounds/menu_cosmos.ogg"))
        assertTrue(MenuMusicManager.shouldInterceptStream(cosmicPath, hasOverride = false))
        assertFalse(MenuMusicManager.shouldInterceptStream(cosmicPath, hasOverride = true))
        assertFalse(
            MenuMusicManager.shouldInterceptStream(
                Identifier.fromNamespaceAndPath("minecraft", "sounds/music/menu/menu1.ogg"),
                hasOverride = false,
            )
        )
    }

    @Test
    fun `computeSubmenuDuck stays wide open on title screen and warms down in submenus`() {
        assertEquals(0f, MenuMusicManager.computeSubmenuDuck(isTitleScreen = true), 1e-5f)
        val ducked = MenuMusicManager.computeSubmenuDuck(isTitleScreen = false)
        assertTrue(ducked in 0.4f..0.85f, "Expected cozy submenu duck factor in [0.4, 0.85], got $ducked")
    }
}
