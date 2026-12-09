/*
 * Unified UI adapter for the headless Wurst sandbox.
 *
 * Wraps a Wurst Hack in a LiquidBounce ClientModule so that the native
 * ClickGUI can render and toggle it. Wurst settings are mirrored as
 * LiquidBounce Values, same approach as the Meteor adapter.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.list.Tagged.Companion.asTagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.logger
import net.wurstclient.Category
import net.wurstclient.addons.WurstAddonFolderLoader
import net.wurstclient.hack.Hack
import net.wurstclient.settings.CheckboxSetting
import net.wurstclient.settings.ColorSetting
import net.wurstclient.settings.EnumSetting
import net.wurstclient.settings.Setting
import net.wurstclient.settings.SliderSetting
import net.wurstclient.settings.TextFieldSetting
import java.util.Locale

@Suppress("TooManyFunctions")
class WurstHackAdapter(
    val hack: Hack,
    val addonName: String? = WurstAddonFolderLoader.getAddonNameForHack(hack),
) : ClientModule(
    name = "${hack.name} - Wurst",
    category = mapCategory(hack.category)
) {

    val isCev: Boolean = addonName == null && hack.javaClass.simpleName !in VANILLA_WURST_HACK_CLASSES
    private var syncingSetting = false

    init {
        this.description = java.util.function.Supplier {
            val base = hack.description.ifBlank { "Wurst Client hack: ${hack.name}" }
            when {
                addonName != null -> "$base [Wurst Add-on: $addonName]"
                isCev -> "$base [Wurst7-CevAPI by cev]"
                else -> base
            }
        }

        val usedNamesLower = HashSet<String>(RESERVED_SETTING_NAMES)
        for (existing in inner) {
            usedNamesLower.add(existing.name.lowercase(Locale.ROOT))
        }

        // Mirror each Wurst setting into an LB Value. A single broken setting
        // must not take the whole hack adapter down.
        for ((_, setting) in hack.settings) {
            runCatching { mirrorSetting(setting, usedNamesLower) }.onFailure {
                logger.warn(
                    "[Frankenstein] Skipping broken Wurst setting {} on {}: {}",
                    setting.name, hack.name, it.message
                )
            }
        }
    }

    override fun onEnabled() {
        runCatching {
            if (!hack.isEnabled) hack.setEnabled(true)
        }.onFailure {
            logger.error("[Frankenstein] Failed to enable Wurst hack {}", hack.name, it)
        }
    }

    override fun onDisabled() {
        runCatching {
            if (hack.isEnabled) hack.setEnabled(false)
        }.onFailure {
            logger.error("[Frankenstein] Failed to disable Wurst hack {}", hack.name, it)
        }
    }

    private fun safeSyncSetting(settingName: String, action: () -> Unit) {
        if (syncingSetting) return
        syncingSetting = true
        try {
            runCatching(action).onFailure {
                logger.warn(
                    "[Frankenstein] Ignoring error syncing Wurst setting '{}' on {}: {}",
                    settingName,
                    hack.name,
                    it.message ?: it.javaClass.simpleName,
                )
            }
        } finally {
            syncingSetting = false
        }
    }

    private fun mirrorSetting(setting: Setting, usedNamesLower: MutableSet<String>) {
        val allocName = { MeteorModuleAdapter.resolveUniqueSettingName(null, setting.name, usedNamesLower) }
        when (setting) {
            is CheckboxSetting -> mirrorCheckbox(setting, allocName())
            is SliderSetting -> mirrorSlider(setting, allocName())
            is EnumSetting<*> -> mirrorEnum(setting, allocName())
            is ColorSetting -> mirrorColor(setting, allocName())
            is TextFieldSetting -> mirrorTextField(setting, allocName())
            else -> {
                // Complex setting types (block lists, book offers, ...) are
                // left unmirrored, same as in the Meteor adapter.
                logger.debug(
                    "[Frankenstein] Skipping Wurst setting type {} for {}",
                    setting::class.simpleName, setting.name
                )
            }
        }
    }

    private fun mirrorCheckbox(setting: CheckboxSetting, valueName: String) {
        val value = boolean(valueName, setting.isChecked)
        value.onChanged { next ->
            safeSyncSetting(valueName) { setting.setChecked(next) }
        }
        applyDescription(value, setting)
    }

    private fun mirrorSlider(setting: SliderSetting, valueName: String) {
        val rawMin = setting.getMinimum().finiteFloatOr(0f)
        val rawMax = setting.getMaximum().finiteFloatOr(100f)
        val lo = minOf(rawMin, rawMax)
        val hi = maxOf(rawMin, rawMax)
        val initial = setting.getValue().finiteFloatOr(lo).coerceIn(lo, hi)
        val value = float(valueName, initial, lo..hi)
        value.onChanged { next ->
            if (next.isFinite()) {
                safeSyncSetting(valueName) { setting.setValue(next.toDouble()) }
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorEnum(setting: EnumSetting<*>, valueName: String) {
        val values = setting.values ?: return
        val selected = setting.getSelected() ?: values.firstOrNull() ?: return
        val choices = values.mapTo(LinkedHashSet(values.size)) { it.name.asTagged() }
        if (choices.isEmpty()) return
        val defaultTag = selected.name.asTagged()

        val value = enumChoice(valueName, defaultTag, choices)
        value.onChanged { taggedValue ->
            safeSyncSetting(valueName) {
                // EnumSetting has a String-based setter - no generics needed.
                setting.setSelected(taggedValue.tag)
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorColor(setting: ColorSetting, valueName: String) {
        val wurstColor = setting.getColor() ?: java.awt.Color.WHITE
        val value = color(
            valueName,
            Color4b(wurstColor.red, wurstColor.green, wurstColor.blue, wurstColor.alpha),
        )
        value.onChanged { next ->
            safeSyncSetting(valueName) {
                setting.setColor(java.awt.Color(next.r, next.g, next.b, next.a))
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorTextField(setting: TextFieldSetting, valueName: String) {
        val value = text(valueName, setting.getValue() ?: "")
        value.onChanged { next ->
            safeSyncSetting(valueName) { setting.setValue(next) }
        }
        applyDescription(value, setting)
    }

    private fun applyDescription(value: Value<*>, setting: Setting) {
        val desc = setting.description
        if (!desc.isNullOrBlank()) {
            value.description = java.util.function.Supplier { desc }
        }
    }

    companion object {
        private val RESERVED_SETTING_NAMES = setOf("enabled", "bind", "hidden")

        fun wrap(hack: Hack) {
            val adapter = WurstHackAdapter(hack)
            net.ccbluex.liquidbounce.features.module.ModuleManager.addModule(adapter)
        }

        val VANILLA_WURST_HACK_CLASSES = setOf(
            "AimAssistHack", "AirPlaceHack", "AnchorAuraHack", "AntiAfkHack", "AntiBlindHack", "AntiCactusHack",
            "AntiEntityPushHack", "AntiHungerHack", "AntiKnockbackHack", "AntiSpamHack", "AntiWaterPushHack", "AntiWobbleHack",
            "ArrowDmgHack", "AttributeSwapHack", "AutoArmorHack", "AutoBuildHack", "AutoCompleteHack", "AutoDropHack",
            "AutoEatHack", "AutoFarmHack", "AutoFishHack", "AutoLeaveHack", "AutoLibrarianHack", "AutoMineHack",
            "AutoPotionHack", "AutoReconnectHack", "AutoRespawnHack", "AutoSignHack", "AutoSoupHack", "AutoSprintHack",
            "AutoStealHack", "AutoSwimHack", "AutoSwitchHack", "AutoSwordHack", "AutoToolHack", "AutoTotemHack",
            "AutoWalkHack", "BarrierEspHack", "BaseFinderHack", "BlinkHack", "BoatFlyHack", "BonemealAuraHack",
            "BowAimbotHack", "BuildRandomHack", "BunnyHopHack", "CameraDistanceHack", "CameraNoClipHack", "CaveFinderHack",
            "ChatTranslatorHack", "ChestEspHack", "ClickAuraHack", "ClickGuiHack", "CrashChestHack", "CreativeFlightHack",
            "CriticalsHack", "CrystalAuraHack", "DerpHack", "DolphinHack", "ExcavatorHack", "ExtraElytraHack",
            "FancyChatHack", "FastBreakHack", "FastLadderHack", "FastPlaceHack", "FeedAuraHack", "FightBotHack",
            "FishHack", "FlightHack", "FollowHack", "ForceOpHack", "FreecamHack", "FullbrightHack",
            "GlideHack", "HandNoClipHack", "HeadRollHack", "HealthTagsHack", "HighJumpHack", "InfiniChatHack",
            "InstaBuildHack", "InstantBunkerHack", "InvWalkHack", "ItemEspHack", "ItemGeneratorHack", "JesusHack",
            "JetpackHack", "KaboomHack", "KillPotionHack", "KillauraHack", "KillauraLegitHack", "LiquidsHack",
            "LsdHack", "MaceDmgHack", "MassTpaHack", "MileyCyrusHack", "MobEspHack", "MobSpawnEspHack",
            "MultiAuraHack", "NameProtectHack", "NameTagsHack", "NavigatorHack", "NewChunksHack", "NoBackgroundHack",
            "NoClipHack", "NoFallHack", "NoFireOverlayHack", "NoFogHack", "NoHurtcamHack", "NoLevitationHack",
            "NoOverlayHack", "NoPumpkinHack", "NoShieldOverlayHack", "NoSlowdownHack", "NoVignetteHack", "NoWeatherHack",
            "NoWebHack", "NukerHack", "NukerLegitHack", "OpenWaterEspHack", "OverlayHack", "PanicHack",
            "ParkourHack", "PlayerEspHack", "PortalEspHack", "PortalGuiHack", "PotionSaverHack", "ProphuntEspHack",
            "ProtectHack", "RadarHack", "RainbowUiHack", "ReachHack", "RemoteViewHack", "RestockHack",
            "SafeWalkHack", "ScaffoldWalkHack", "SearchHack", "SkinDerpHack", "SneakHack", "SnowShoeHack",
            "SpeedHackHack", "SpeedNukerHack", "SpiderHack", "StepHack", "TemplateToolHack", "ThrowHack",
            "TillauraHack", "TimerHack", "TiredHack", "TooManyHaxHack", "TpAuraHack", "TrajectoriesHack",
            "TreeBotHack", "TriggerBotHack", "TrollPotionHack", "TrueSightHack", "TunnellerHack", "VeinMinerHack",
            "XRayHack"
        )

        private fun mapCategory(category: Category?) = when (category) {
            Category.BLOCKS -> ModuleCategories.WURST_BLOCKS
            Category.MOVEMENT -> ModuleCategories.WURST_MOVEMENT
            Category.COMBAT -> ModuleCategories.WURST_COMBAT
            Category.RENDER -> ModuleCategories.WURST_RENDER
            Category.CHAT -> ModuleCategories.WURST_CHAT
            Category.FUN -> ModuleCategories.WURST_FUN
            Category.ITEMS -> ModuleCategories.WURST_ITEMS
            else -> ModuleCategories.WURST_OTHER
        }
    }
}
