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
package net.ccbluex.liquidbounce.frankenstein.companions

import com.google.gson.JsonParser
import com.terraformersmc.modmenu.api.ModMenuApi
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ValueChangedEvent
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.frankenstein.tungsten.RenderSettingsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.RenderThrottleStateController
import net.ccbluex.liquidbounce.integration.backend.isBrowserDisabled
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.client.modmenu.MeteorBounceModMenuApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

internal class CompanionModIntegrationsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `isViaFabricPlusProtocolScreenClassName recognizes both current and legacy packages`() {
        assertTrue(
            CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(
                "com.viaversion.viafabricplus.screen.base.ProtocolSelectionScreen",
            ),
        )
        assertTrue(
            CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(
                "de.florianmichael.viafabricplus.screen.base.ProtocolSelectionScreen",
            ),
        )
        assertFalse(
            CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(
                "net.minecraft.client.gui.screens.TitleScreen",
            ),
        )
        assertFalse(
            CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(
                "com.viaversion.viafabricplus.screen.base.OtherScreen",
            ),
        )
        assertFalse(CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(""))
    }

    @Test
    fun `detectActiveIntegrations reports expected active hooks for supported companion mods`() {
        val loaded = mapOf(
            "viafabricplus" to "4.6.3",
            "sodium" to "mc26.2-0.9.2-fabric",
            "lithium" to "mc26.2-0.25.0-fabric",
            "immediatelyfast" to "1.16.0+26.2-fabric",
            "iris" to "1.11.4+26.2-fabric",
            "modmenu" to "20.0.0-beta.4",
            "exploitpreventer" to "1.1.0+26.2",
            "dynamic_fps" to "3.9.0",
            "litematica" to "0.22.0",
            "minecraft" to "26.2",
            "fabric-api" to "0.153.0+26.2",
        )

        val integrations = CompanionModIntegrations.detectActiveIntegrations(loaded)
        val byModId = integrations.associateBy { it.modId }

        val expectedModIds = listOf(
            "viafabricplus",
            "sodium",
            "lithium",
            "immediatelyfast",
            "iris",
            "modmenu",
            "exploitpreventer",
            "dynamic_fps",
            "litematica",
        )
        assertEquals(expectedModIds.toSet(), byModId.keys)

        for (modId in expectedModIds) {
            val item = byModId.getValue(modId)
            assertEquals(loaded[modId], item.version)
            assertTrue(item.name.isNotBlank(), "Integration name for $modId must not be blank")
            assertTrue(item.status.isNotBlank(), "Integration status for $modId must not be blank")
        }

        assertTrue(byModId.getValue("sodium").status.contains("XRay", ignoreCase = true))
        assertTrue(byModId.getValue("lithium").status.contains("collision", ignoreCase = true))
        assertTrue(byModId.getValue("viafabricplus").status.contains("protocol", ignoreCase = true))
        assertTrue(byModId.getValue("exploitpreventer").status.contains("Security", ignoreCase = true))
        assertTrue(byModId.getValue("modmenu").status.contains("ClickGUI", ignoreCase = true))
        assertTrue(byModId.getValue("dynamic_fps").status.contains("FPS", ignoreCase = true))
        assertTrue(byModId.getValue("litematica").status.contains("schematic", ignoreCase = true))

        assertTrue(CompanionModIntegrations.detectActiveIntegrations(emptyMap()).isEmpty())
    }

    @Test
    fun `computeOverlapHints flags soft hints only when overlapping modules are enabled`() {
        val allOverlapMods = setOf("zoomify", "xaerominimap", "shulkerboxtooltip", "iris")

        assertTrue(
            CompanionModIntegrations.computeOverlapHints(allOverlapMods, emptySet()).isEmpty(),
            "No overlap hints should be returned when no modules are enabled",
        )
        assertTrue(
            CompanionModIntegrations.computeOverlapHints(allOverlapMods, setOf("KillAura", "Speed", "HUD")).isEmpty(),
            "Unrelated enabled modules must not produce overlap hints",
        )

        val zoomHints = CompanionModIntegrations.computeOverlapHints(setOf("zoomify"), setOf("Zoom"))
        assertEquals(1, zoomHints.size)
        assertEquals("zoomify", zoomHints.single().modId)
        assertEquals(listOf("Zoom"), zoomHints.single().overlappingModules)
        assertTrue(zoomHints.single().advice.isNotBlank())

        val wurstZoomHints = CompanionModIntegrations.computeOverlapHints(setOf("zoomify"), setOf("Zoom - Wurst"))
        assertEquals(listOf("Zoom - Wurst"), wurstZoomHints.single().overlappingModules)

        val nativeMinimapHints = CompanionModIntegrations.computeOverlapHints(setOf("xaerominimap"), setOf("Minimap"))
        assertEquals(1, nativeMinimapHints.size)
        assertEquals("xaerominimap", nativeMinimapHints.single().modId)
        assertEquals(listOf("Minimap"), nativeMinimapHints.single().overlappingModules)

        val minimapHints = CompanionModIntegrations.computeOverlapHints(setOf("xaerominimap"), setOf("Minimap - Wurst"))
        assertEquals(1, minimapHints.size)
        assertEquals("xaerominimap", minimapHints.single().modId)
        assertEquals(listOf("Minimap - Wurst"), minimapHints.single().overlappingModules)

        val mapaHints = CompanionModIntegrations.computeOverlapHints(setOf("xaerominimap"), setOf("Mapa - Wurst"))
        assertEquals(1, mapaHints.size)
        assertEquals(listOf("Mapa - Wurst"), mapaHints.single().overlappingModules)

        val tooltipHints = CompanionModIntegrations.computeOverlapHints(
            setOf("shulkerboxtooltip"),
            setOf("Better Tooltips - Meteor"),
        )
        assertEquals(1, tooltipHints.size)
        assertEquals("shulkerboxtooltip", tooltipHints.single().modId)
        assertEquals(listOf("Better Tooltips - Meteor"), tooltipHints.single().overlappingModules)

        val bareTooltipHints = CompanionModIntegrations.computeOverlapHints(
            setOf("shulkerboxtooltip"),
            setOf("BetterTooltips"),
        )
        assertEquals(1, bareTooltipHints.size)

        val irisHints = CompanionModIntegrations.computeOverlapHints(setOf("iris"), setOf("HudBlur"))
        assertEquals(1, irisHints.size)
        assertEquals("iris", irisHints.single().modId)
        assertEquals(listOf("HudBlur"), irisHints.single().overlappingModules)
        assertTrue(irisHints.single().advice.contains("shader", ignoreCase = true))

        // ConflictMonitor exposes read-only companionOverlapHints refreshed cleanly in headless tests
        val refreshed = ConflictMonitor.refreshCompanionOverlapHints(
            loadedModIds = allOverlapMods,
            enabledModuleNames = setOf("Zoom", "Minimap - Wurst", "BetterTooltips", "HudBlur"),
        )
        assertEquals(4, refreshed.size)
        assertEquals(refreshed, ConflictMonitor.companionOverlapHints)

        // Default headless refresh must never throw if FabricLoader/ModuleManager are uninitialized
        val defaultRefreshed = ConflictMonitor.refreshCompanionOverlapHints()
        assertEquals(defaultRefreshed, ConflictMonitor.companionOverlapHints)
    }

    @Test
    fun `fabric mod json declares modmenu entrypoint, links, and MeteorBounceModMenuApi`() {
        val raw = Files.readString(Path.of("src/main/resources/fabric.mod.json"))
        val normalized = raw.replace(Regex(":\\s*\\\$contributors"), ": []")
        val root = JsonParser.parseString(normalized).asJsonObject

        val entrypoints = root.getAsJsonObject("entrypoints")
        assertNotNull(entrypoints)
        val modmenuEntrypoints = entrypoints.getAsJsonArray("modmenu").map { it.asString }
        assertEquals(
            listOf("net.ccbluex.liquidbounce.utils.client.modmenu.MeteorBounceModMenuApi"),
            modmenuEntrypoints,
        )

        val links = root.getAsJsonObject("custom")
            .getAsJsonObject("modmenu")
            .getAsJsonObject("links")
        val linkValuesByName = links.entrySet().associate { (k, v) -> k to v.asString }

        // Keep existing links intact
        assertTrue(linkValuesByName.containsValue("https://github.com/justadudeinbulgaria/MeteorBounce"))
        assertTrue(linkValuesByName.containsValue("https://github.com/CCBlueX/LiquidBounce"))
        assertTrue(linkValuesByName.containsValue("https://github.com/MeteorDevelopment/meteor-client"))
        assertTrue(linkValuesByName.containsValue("https://github.com/Wurst-Imperium/Wurst7"))
        assertTrue(linkValuesByName.containsValue("https://github.com/cev-api/Wurst7-CevAPI"))

        // Expanded links
        assertTrue(linkValuesByName.containsValue("https://github.com/justadudeinbulgaria/MeteorBounce/wiki"))
        assertTrue(linkValuesByName.containsValue("https://github.com/justadudeinbulgaria/MeteorBounce/releases"))
        assertTrue(linkValuesByName.containsValue("https://github.com/KaptainWutax/Tungsten"))
        assertTrue(linkValuesByName.containsValue("https://github.com/3ndetz/unionclef"))
        assertTrue(linkValuesByName.containsValue("https://github.com/cabaletta/baritone"))
        assertTrue(linkValuesByName.containsValue("https://github.com/Pan4ur/ThunderHack-Recode"))

        val api: ModMenuApi = MeteorBounceModMenuApi()
        assertNotNull(api.modConfigScreenFactory)
        // Must not crash when invoked without an initialized Minecraft/ThemeManager instance
        api.modConfigScreenFactory.create(null)
    }

    @Test
    fun `CustomScreenType exposes COMPANION_MODS route`() {
        assertEquals(CustomScreenType.COMPANION_MODS, CustomScreenType.byName("companion_mods"))
        assertEquals("companion_mods", CustomScreenType.COMPANION_MODS.routeName)
        assertEquals(
            CustomScreenType.VIAFABRICPLUS_PROTOCOL_SELECTION,
            CustomScreenType.byName("viafabricplus_protocol_selection"),
        )
        // Runtime probes must stay safe even when FabricLoader/ModuleManager are uninitialized
        assertNotNull(CompanionModIntegrations.currentLoadedMods())
        assertNotNull(CompanionModIntegrations.currentEnabledModuleNames())
    }

    @Test
    fun `ConflictMonitor marks dirty and refreshes companionOverlapHints when HUD Blur changes`() {
        ConflictMonitor.evaluate()
        assertFalse(ConflictMonitor.dirty)

        val unrelatedValue = Value("Enabled", defaultValue = true, valueType = ValueType.BOOLEAN).apply {
            key = "liquidbounce.module.killaura.enabled"
        }
        EventManager.callEvent(ValueChangedEvent(unrelatedValue))
        assertFalse(ConflictMonitor.dirty, "Unrelated value changes must not mark ConflictMonitor dirty")

        val seeded = ConflictMonitor.refreshCompanionOverlapHints(
            loadedModIds = setOf("iris"),
            enabledModuleNames = setOf("HudBlur"),
        )
        assertEquals(1, seeded.size)

        val hudBlurValue = Value("Enabled", defaultValue = false, valueType = ValueType.BOOLEAN).apply {
            key = "liquidbounce.module.hud.blur.enabled"
        }
        EventManager.callEvent(ValueChangedEvent(hudBlurValue))
        assertTrue(ConflictMonitor.dirty, "Toggling HUD Blur must mark ConflictMonitor dirty")
        assertTrue(
            ConflictMonitor.companionOverlapHints.isEmpty(),
            "HUD Blur toggle must immediately refresh companionOverlapHints",
        )
    }

    @Test
    fun `ConflictMonitor marks dirty and refreshes companionOverlapHints when MinimapHudComponent changes`() {
        ConflictMonitor.evaluate()
        assertFalse(ConflictMonitor.dirty)

        val seeded = ConflictMonitor.refreshCompanionOverlapHints(
            loadedModIds = setOf("xaerominimap"),
            enabledModuleNames = setOf("Minimap"),
        )
        assertEquals(1, seeded.size)
        assertEquals(listOf("Minimap"), seeded.single().overlappingModules)

        val minimapValue = Value("Enabled", defaultValue = false, valueType = ValueType.BOOLEAN).apply {
            key = "liquidbounce.module.hud.additionalComponents.minimap.enabled"
        }
        EventManager.callEvent(ValueChangedEvent(minimapValue))
        assertTrue(ConflictMonitor.dirty, "Toggling MinimapHudComponent must mark ConflictMonitor dirty")
        assertTrue(
            ConflictMonitor.companionOverlapHints.isEmpty(),
            "MinimapHudComponent toggle must immediately refresh companionOverlapHints",
        )
    }

    @Test
    fun `MeteorBounceModMenuApi handles SelfDestruct, browser disabled, and Basic Mode cleanly`() {
        val prevDestructed = SelfDestruct.isDestructed
        val prevBrowserDisabled = isBrowserDisabled
        try {
            // Post-SelfDestruct returns parent directly (cannot reopen ClickGUI or guide screen)
            SelfDestruct.isDestructed = true
            isBrowserDisabled = false
            assertEquals(
                MeteorBounceModMenuApi.ConfigScreenAction.RETURN_PARENT,
                MeteorBounceModMenuApi.resolveConfigScreenAction({ true }, { false }),
            )
            assertNull(MeteorBounceModMenuApi().modConfigScreenFactory.create(null))

            // Browser disabled routes to fallback guide screen even with Minecraft present
            SelfDestruct.isDestructed = false
            isBrowserDisabled = true
            assertEquals(
                MeteorBounceModMenuApi.ConfigScreenAction.OPEN_FALLBACK_GUIDE,
                MeteorBounceModMenuApi.resolveConfigScreenAction({ true }, { false }),
            )

            // Basic Mode routes to fallback guide screen even when browser is enabled
            isBrowserDisabled = false
            assertEquals(
                MeteorBounceModMenuApi.ConfigScreenAction.OPEN_FALLBACK_GUIDE,
                MeteorBounceModMenuApi.resolveConfigScreenAction({ true }, { true }),
            )

            // Missing Minecraft instance routes to fallback guide screen without touching ThemeManager
            assertEquals(
                MeteorBounceModMenuApi.ConfigScreenAction.OPEN_FALLBACK_GUIDE,
                MeteorBounceModMenuApi.resolveConfigScreenAction({ false }, { false }),
            )

            // Normal runtime with Minecraft, browser enabled, and non-Basic Mode opens ClickGUI
            assertEquals(
                MeteorBounceModMenuApi.ConfigScreenAction.OPEN_CLICK_GUI,
                MeteorBounceModMenuApi.resolveConfigScreenAction({ true }, { false }),
            )
        } finally {
            SelfDestruct.isDestructed = prevDestructed
            isBrowserDisabled = prevBrowserDisabled
        }
    }

    @Test
    fun `dynamic fps hint skips probe when unthrottled and fires at most once per session`() {
        assertFalse(CompanionModIntegrations.isDynamicFpsLoaded())
        assertTrue(CompanionModIntegrations.isDynamicFpsLoaded(setOf("dynamic_fps", "sodium")))
        assertFalse(CompanionModIntegrations.isDynamicFpsLoaded(setOf("sodium")))
        assertTrue(CompanionModIntegrations.DYNAMIC_FPS_AUTOMATION_HINT.contains("Dynamic FPS", ignoreCase = true))

        val emitted = mutableListOf<String>()
        var probeCalls = 0
        val loadedProbe = { probeCalls++; true }
        val missingProbe = { probeCalls++; false }

        assertFalse(AutomationRenderThrottle.maybeEmitDynamicFpsHint(false, loadedProbe) { emitted.add(it) })
        assertEquals(0, probeCalls)

        assertFalse(AutomationRenderThrottle.maybeEmitDynamicFpsHint(true, missingProbe) { emitted.add(it) })
        assertEquals(1, probeCalls)
        assertTrue(emitted.isEmpty())

        assertTrue(AutomationRenderThrottle.maybeEmitDynamicFpsHint(true, loadedProbe) { emitted.add(it) })
        assertEquals(2, probeCalls)
        assertEquals(listOf(CompanionModIntegrations.DYNAMIC_FPS_AUTOMATION_HINT), emitted)

        assertFalse(AutomationRenderThrottle.maybeEmitDynamicFpsHint(true, loadedProbe) { emitted.add(it) })
        assertEquals(2, probeCalls, "dynamicFpsLoaded probe must not run once dynamicFpsHintShown is true")
        assertEquals(1, emitted.size)
    }

    @Test
    fun `RenderThrottleStateController snapshot and restore behavior remains unchanged`() {
        var fps = 240
        var vsync = true
        var mobDist = 64f
        val controller = RenderThrottleStateController(
            readState = { RenderSettingsSnapshot(fps, vsync, mobDist) },
            writeState = { snap ->
                fps = snap.fpsLimit
                vsync = snap.vsync
                mobDist = snap.maxMobDistance
            },
        )
        controller.sync(shouldThrottle = true, boostFpsCap = 30, boostMobDist = 24f)
        assertTrue(controller.isThrottlingActive)
        assertEquals(30, fps)
        assertFalse(vsync)
        assertEquals(24f, mobDist)

        controller.onAutomationPaused()
        assertFalse(controller.isThrottlingActive)
        assertEquals(240, fps)
        assertTrue(vsync)
        assertEquals(64f, mobDist)
    }
}
