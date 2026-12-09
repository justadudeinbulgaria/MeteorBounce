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

import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.integration.theme.component.components.minimap.MinimapHudComponent
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import java.util.Locale

data class ActiveModIntegration(
    val modId: String,
    val name: String,
    val version: String,
    val status: String,
)

data class CompanionOverlapHint(
    val modId: String,
    val modName: String,
    val overlappingModules: List<String>,
    val advice: String,
)

internal object CompanionModIntegrations {

    const val DYNAMIC_FPS_MOD_ID = "dynamic_fps"

    const val DYNAMIC_FPS_AUTOMATION_HINT =
        "Dynamic FPS is loaded alongside active automation. Set its unfocused FPS cap to at least 15-30 FPS " +
            "so Baritone/Tungsten stays responsive when minimized."

    private val VIAFABRICPLUS_PROTOCOL_SCREEN_CLASSES = setOf(
        "com.viaversion.viafabricplus.screen.impl.ProtocolSelectionScreen",
        "com.viaversion.viafabricplus.screen.base.ProtocolSelectionScreen",
        "de.florianmichael.viafabricplus.screen.base.ProtocolSelectionScreen",
    )

    private val VIAFABRICPLUS_SETTINGS_SCREEN_CLASSES = setOf(
        "com.viaversion.viafabricplus.screen.impl.SettingsScreen",
        "com.viaversion.viafabricplus.screen.base.SettingsScreen",
        "de.florianmichael.viafabricplus.screen.base.SettingsScreen",
    )

    private data class IntegrationHookSpec(
        val modId: String,
        val displayName: String,
        val activeStatus: String,
    )

    private data class OverlapRule(
        val modId: String,
        val modName: String,
        val matchingBaseNames: Set<String>,
        val advice: String,
    )

    private val INTEGRATION_HOOKS = listOf(
        IntegrationHookSpec(
            modId = "viafabricplus",
            displayName = "ViaFabricPlus",
            activeStatus = "Protocol switcher, per-server pins, ClickGUI settings bridge, compat guard & auto-adapter active",
        ),
        IntegrationHookSpec(
            modId = "sodium",
            displayName = "Sodium",
            activeStatus = "XRay & lighting compatibility mixins active",
        ),
        IntegrationHookSpec(
            modId = "lithium",
            displayName = "Lithium",
            activeStatus = "Block collision sweeper mixins active",
        ),
        IntegrationHookSpec(
            modId = "immediatelyfast",
            displayName = "ImmediatelyFast",
            activeStatus = "Batched GUI/HUD rendering active alongside JCEF overlays",
        ),
        IntegrationHookSpec(
            modId = "iris",
            displayName = "Iris Shaders",
            activeStatus = "Sodium shader compatibility active (check HUD blur if shader blur conflicts)",
        ),
        IntegrationHookSpec(
            modId = "modmenu",
            displayName = "Mod Menu",
            activeStatus = "ClickGUI Configure button, project links, and SelfDestruct hiding active",
        ),
        IntegrationHookSpec(
            modId = "exploitpreventer",
            displayName = "ExploitPreventer",
            activeStatus = "Security Features ClickGUI category & Spoofer modules active",
        ),
        IntegrationHookSpec(
            modId = DYNAMIC_FPS_MOD_ID,
            displayName = "Dynamic FPS",
            activeStatus = "Automation render throttle coordination & AFK unfocused FPS hint active",
        ),
        IntegrationHookSpec(
            modId = "litematica",
            displayName = "Litematica",
            activeStatus = "Client-side schematic overlays active (MaLiLib dependency coordinated)",
        ),
    )

    private val OVERLAP_RULES = listOf(
        OverlapRule(
            modId = "zoomify",
            modName = "Zoomify",
            matchingBaseNames = setOf("zoom", "wurstzoom"),
            advice = "Zoomify and client Zoom are both enabled; bind them to separate keys or disable one to avoid double-zoom.",
        ),
        OverlapRule(
            modId = "xaerominimap",
            modName = "Xaero's Minimap",
            matchingBaseNames = setOf("minimap", "wurstminimap", "mapa"),
            advice = "Xaero's Minimap and built-in Minimap/Mapa are both active; hide one to avoid overlapping HUD maps.",
        ),
        OverlapRule(
            modId = "shulkerboxtooltip",
            modName = "ShulkerBoxTooltip",
            matchingBaseNames = setOf("bettertooltips"),
            advice = "ShulkerBoxTooltip and BetterTooltips are both active; disable shulker preview in one to avoid duplicate tooltips.",
        ),
        OverlapRule(
            modId = "iris",
            modName = "Iris Shaders",
            matchingBaseNames = setOf("hudblur", "blur"),
            advice = "Iris Shaders is loaded while HUD/shader blur is enabled; disable HUD Blur if shader post-processing flickers.",
        ),
    )

    fun currentLoadedMods(): Map<String, String> = runCatching {
        FabricLoader.getInstance().allMods.associate { mod ->
            mod.metadata.id to mod.metadata.version.friendlyString
        }
    }.getOrDefault(emptyMap())

    fun currentEnabledModuleNames(): Set<String> = runCatching {
        if (Minecraft.getInstance() == null) return@runCatching emptySet()
        buildSet {
            for (module in ModuleManager) {
                if (module.enabled) {
                    add(module.name)
                }
            }
            appendNativeOverlayModuleNames(this)
        }
    }.getOrDefault(emptySet())

    internal fun appendNativeOverlayModuleNames(target: MutableSet<String>) {
        if (Minecraft.getInstance() == null) return
        if (runCatching { ModuleHud.enabled && ModuleHud.Blur.enabled }.getOrDefault(false)) {
            target += "HudBlur"
        }
        if (runCatching { ModuleHud.enabled && MinimapHudComponent.enabled }.getOrDefault(false)) {
            target += "Minimap"
        }
    }

    fun isViaFabricPlusProtocolScreenClassName(className: String): Boolean =
        className in VIAFABRICPLUS_PROTOCOL_SCREEN_CLASSES

    fun isViaFabricPlusSettingsScreenClassName(className: String): Boolean =
        className in VIAFABRICPLUS_SETTINGS_SCREEN_CLASSES

    fun isDynamicFpsLoaded(): Boolean = runCatching {
        FabricLoader.getInstance().isModLoaded(DYNAMIC_FPS_MOD_ID)
    }.getOrDefault(false)

    fun isDynamicFpsLoaded(loadedModIds: Set<String>): Boolean =
        loadedModIds.any { it.equals(DYNAMIC_FPS_MOD_ID, ignoreCase = true) }

    fun detectActiveIntegrations(
        loadedMods: Map<String, String> = currentLoadedMods(),
    ): List<ActiveModIntegration> {
        if (loadedMods.isEmpty()) return emptyList()
        val normalizedVersions = loadedMods.entries.associate { (id, version) ->
            id.lowercase(Locale.ENGLISH) to version
        }
        return INTEGRATION_HOOKS.mapNotNull { hook ->
            val version = normalizedVersions[hook.modId] ?: return@mapNotNull null
            ActiveModIntegration(
                modId = hook.modId,
                name = hook.displayName,
                version = version,
                status = hook.activeStatus,
            )
        }
    }

    fun computeOverlapHints(
        loadedModIds: Set<String> = currentLoadedMods().keys,
        enabledModuleNames: Set<String> = currentEnabledModuleNames(),
    ): List<CompanionOverlapHint> {
        if (loadedModIds.isEmpty() || enabledModuleNames.isEmpty()) return emptyList()
        val normalizedModIds = loadedModIds.mapTo(HashSet()) { it.lowercase(Locale.ENGLISH) }
        val enabledByBase = enabledModuleNames.groupBy { moduleBaseName(it) }

        return OVERLAP_RULES.mapNotNull { rule ->
            if (rule.modId !in normalizedModIds) return@mapNotNull null
            val overlapping = rule.matchingBaseNames
                .flatMap { base -> enabledByBase[base].orEmpty() }
                .distinct()
                .sorted()
            if (overlapping.isEmpty()) return@mapNotNull null
            CompanionOverlapHint(
                modId = rule.modId,
                modName = rule.modName,
                overlappingModules = overlapping,
                advice = rule.advice,
            )
        }
    }
}
