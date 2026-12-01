/*
 * Unified UI adapter for the headless Wurst sandbox.
 *
 * Wraps a Wurst Hack in a LiquidBounce ClientModule so that the native
 * ClickGUI can render and toggle it. Wurst settings are mirrored as
 * LiquidBounce Values, same approach as the Meteor adapter.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import net.ccbluex.liquidbounce.config.types.list.Tagged.Companion.asTagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.logger
import net.wurstclient.Category
import net.wurstclient.hack.Hack
import net.wurstclient.settings.CheckboxSetting
import net.wurstclient.settings.ColorSetting
import net.wurstclient.settings.EnumSetting
import net.wurstclient.settings.Setting
import net.wurstclient.settings.SliderSetting
import net.wurstclient.settings.TextFieldSetting

class WurstHackAdapter(
    val hack: Hack
) : ClientModule(
    name = "${hack.name} - Wurst",
    category = mapCategory(hack.category)
) {

    val isCev: Boolean = hack.javaClass.simpleName !in VANILLA_WURST_HACK_CLASSES

    init {
        this.description = java.util.function.Supplier {
            val base = hack.description.ifBlank { "Wurst Client hack: ${hack.name}" }
            if (isCev) {
                "$base [Wurst7-CevAPI by cev]"
            } else {
                base
            }
        }

        // Mirror each Wurst setting into an LB Value. A single broken setting
        // must not take the whole hack adapter down.
        for ((_, setting) in hack.settings) {
            runCatching { mirrorSetting(setting) }.onFailure {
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

    @Suppress("LongMethod")
    private fun mirrorSetting(setting: Setting) {
        when (setting) {
            is CheckboxSetting -> {
                val value = boolean(setting.name, setting.isChecked)
                value.onChanged { setting.setChecked(it) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is SliderSetting -> {
                val value = float(
                    setting.name,
                    setting.getValue().toFloat(),
                    setting.getMinimum().toFloat()..setting.getMaximum().toFloat()
                )
                value.onChanged { setting.setValue(it.toDouble()) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is EnumSetting<*> -> {
                val values = setting.values
                val choices = values.map { it.name.asTagged() }.toSet()
                val defaultTag = setting.getSelected().name.asTagged()

                val value = enumChoice(setting.name, defaultTag, choices)
                value.onChanged { taggedValue ->
                    // EnumSetting has a String-based setter - no generics needed.
                    setting.setSelected(taggedValue.tag)
                    Unit
                }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is ColorSetting -> {
                val wurstColor = setting.getColor()
                val value = color(
                    setting.name,
                    Color4b(wurstColor.red, wurstColor.green, wurstColor.blue, wurstColor.alpha)
                )
                value.onChanged {
                    setting.setColor(java.awt.Color(it.r, it.g, it.b, it.a))
                    Unit
                }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is TextFieldSetting -> {
                val value = text(setting.name, setting.getValue() ?: "")
                value.onChanged { setting.setValue(it) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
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

    companion object {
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
