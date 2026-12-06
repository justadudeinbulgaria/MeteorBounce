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
package net.ccbluex.liquidbounce.integration.interop

import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.isGithubTargetConfigured
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.parseAllowedUrlTargets
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.Properties

internal class ClientUrlsAndTitlePolishTest {

    @Test
    fun `client_urls properties defines all CREDIT targets and published METEORBOUNCE GitHub targets`() {
        val stream = LiquidBounce::class.java.getResourceAsStream("/resources/liquidbounce/client_urls.properties")
        assertNotNull(stream, "client_urls.properties must exist in resources")

        val props = Properties().apply { stream!!.use(::load) }
        assertTrue(props.containsKey("METEORBOUNCE_GITHUB"), "METEORBOUNCE_GITHUB key must exist")
        assertTrue(props.containsKey("METEORBOUNCE_RELEASES"), "METEORBOUNCE_RELEASES key must exist")

        val targets = parseAllowedUrlTargets(props)
        assertTrue(
            isGithubTargetConfigured(targets),
            "Published METEORBOUNCE_GITHUB must be active in the URI allowlist"
        )
        assertEquals(
            "https://github.com/justadudeinbulgaria/MeteorBounce",
            targets["METEORBOUNCE_GITHUB"]?.toString()
        )
        assertEquals(
            "https://github.com/justadudeinbulgaria/MeteorBounce/releases",
            targets["METEORBOUNCE_RELEASES"]?.toString()
        )

        val expectedCredits = mapOf(
            "CREDIT_LIQUIDBOUNCE" to "https://github.com/CCBlueX/LiquidBounce",
            "CREDIT_METEOR" to "https://github.com/MeteorDevelopment/meteor-client",
            "CREDIT_WURST" to "https://github.com/Wurst-Imperium/Wurst7",
            "CREDIT_WURST_CEVAPI" to "https://github.com/cev-api/Wurst7-CevAPI",
            "CREDIT_THUNDERHACK" to "https://github.com/Pan4ur/ThunderHack-Recode",
            "CREDIT_ANUBIS" to "https://github.com/4ldenz/Anubis-client",
            "CREDIT_BARITONE" to "https://github.com/cabaletta/baritone",
            "CREDIT_TUNGSTEN" to "https://github.com/KaptainWutax/Tungsten",
            "CREDIT_UNIONCLEF" to "https://github.com/3ndetz/unionclef",
            "CREDIT_IMGUI" to "https://github.com/ocornut/imgui",
            "CREDIT_FABRIC" to "https://fabricmc.net",
        )
        for ((key, expectedUrl) in expectedCredits) {
            assertEquals(expectedUrl, targets[key]?.toString(), "Expected allowlisted credit URL for $key")
        }

        val blankGithub = Properties().apply {
            setProperty("METEORBOUNCE_GITHUB", "   ")
            setProperty("BLANK_KEY", "   ")
        }
        val parsedBlank = parseAllowedUrlTargets(blankGithub)
        assertFalse(isGithubTargetConfigured(parsedBlank), "Blank METEORBOUNCE_GITHUB must stay excluded")
        assertFalse(parsedBlank.containsKey("BLANK_KEY"))
    }

    @Test
    fun `parseAllowedUrlTargets skips malformed or non-http(s) URIs without throwing`() {
        val bad = Properties().apply {
            setProperty("METEORBOUNCE_GITHUB", "TBD")
            setProperty("BAD_SPACES", "https://example.com/has spaces")
            setProperty("BAD_SCHEME", "javascript:alert(1)")
            setProperty("BAD_FTP", "ftp://example.com/file")
            setProperty("GOOD_HTTP", "http://example.org/docs")
        }
        val parsed = parseAllowedUrlTargets(bad)
        assertFalse(isGithubTargetConfigured(parsed), "Schemeless placeholder 'TBD' must not count as configured")
        assertFalse(parsed.containsKey("BAD_SPACES"))
        assertFalse(parsed.containsKey("BAD_SCHEME"))
        assertFalse(parsed.containsKey("BAD_FTP"))
        assertEquals("http://example.org/docs", parsed["GOOD_HTTP"]?.toString())
    }

    @Test
    fun `CustomSharedMinecraftScreen does not embed a vanilla FrankensteinGuideScreen widget on TITLE`() {
        val classPath = CustomSharedMinecraftScreen::class.java.name.replace('.', '/') + ".class"
        val bytes = CustomSharedMinecraftScreen::class.java.classLoader
            .getResourceAsStream(classPath)!!
            .use { it.readBytes() }
        val poolText = String(bytes, StandardCharsets.ISO_8859_1)

        assertFalse(
            poolText.contains("FrankensteinGuideScreen"),
            "CustomSharedMinecraftScreen must not inject the overlapping vanilla FrankensteinGuideScreen button"
        )
    }

    @Test
    fun `CustomSharedMinecraftScreen disables Escape screen close on TITLE but keeps it for sub-screens`() {
        assertFalse(
            CustomSharedMinecraftScreen.allowsEscapeClose(CustomScreenType.TITLE),
            "TITLE screen must not close/remount on Escape so Credits modal can dismiss cleanly"
        )
        for (screenType in CustomScreenType.entries) {
            if (screenType != CustomScreenType.TITLE) {
                assertTrue(
                    CustomSharedMinecraftScreen.allowsEscapeClose(screenType),
                    "Sub-screen $screenType must still allow Escape closing"
                )
            }
        }
    }

    @Test
    fun `CustomSharedMinecraftScreen handleClose restores non-client parent like Mod Menu without dropping to super`() {
        val modMenuScreen = Any()

        var closedVirtual = 0
        var grabbedMouse = 0
        var calledSuper = 0
        var restoredScreen: Any? = null

        // Non-client parent (e.g., Mod Menu ModsScreen): closes virtual overlay AND restores parent
        CustomSharedMinecraftScreen.handleClose(
            parentScreen = modMenuScreen,
            closeVirtualScreen = { closedVirtual++ },
            setScreen = { restoredScreen = it },
            grabMouse = { grabbedMouse++ },
            superClose = { calledSuper++ },
        )
        assertEquals(1, closedVirtual)
        assertSame(modMenuScreen, restoredScreen)
        assertEquals(0, grabbedMouse)
        assertEquals(0, calledSuper)

        // Client parent (CustomSharedMinecraftScreen): restores parent directly without closing virtual screen
        closedVirtual = 0
        restoredScreen = null
        CustomSharedMinecraftScreen.handleClose(
            parentScreen = modMenuScreen,
            closeVirtualScreen = { closedVirtual++ },
            setScreen = { restoredScreen = it },
            grabMouse = { grabbedMouse++ },
            superClose = { calledSuper++ },
            isClientParent = { true },
        )
        assertEquals(0, closedVirtual)
        assertSame(modMenuScreen, restoredScreen)
        assertEquals(0, grabbedMouse)
        assertEquals(0, calledSuper)

        // Null parent (in-game ClickGUI): closes virtual screen, grabs mouse, and calls super.onClose()
        restoredScreen = modMenuScreen
        CustomSharedMinecraftScreen.handleClose<Any>(
            parentScreen = null,
            closeVirtualScreen = { closedVirtual++ },
            setScreen = { restoredScreen = it },
            grabMouse = { grabbedMouse++ },
            superClose = { calledSuper++ },
        )
        assertEquals(1, closedVirtual)
        assertSame(modMenuScreen, restoredScreen)
        assertEquals(1, grabbedMouse)
        assertEquals(1, calledSuper)
    }
}
