/*
 * Unified UI adapter (Work Component C).
 *
 * Wraps a headless Meteor module in a LiquidBounce ClientModule so that the
 * native ClickGUI can render and toggle it. Meteor settings are mirrored as
 * LiquidBounce Values.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import meteordevelopment.meteorclient.settings.BoolSetting
import meteordevelopment.meteorclient.settings.DoubleSetting
import meteordevelopment.meteorclient.settings.IntSetting
import meteordevelopment.meteorclient.settings.Setting
import meteordevelopment.meteorclient.settings.SettingGroup
import meteordevelopment.meteorclient.systems.modules.Category
import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.meteorclient.systems.modules.Categories
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.list.Tagged.Companion.asTagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.utils.client.logger

class MeteorModuleAdapter(
    val meteorModule: Module
) : ClientModule(
    name = "${meteorModule.title} - Meteor",
    category = mapCategory(meteorModule.category)
) {

    init {
        this.description = java.util.function.Supplier {
            meteorModule.description.ifBlank {
                "Meteor Client module: ${meteorModule.title}"
            }
        }

        // Mirror each Meteor setting into an LB Value. A single broken setting
        // must not take the whole module adapter down.
        for (group: SettingGroup in meteorModule.settings) {
            for (setting: Setting<*> in group) {
                runCatching { mirrorSetting(setting) }.onFailure {
                    logger.warn(
                        "[Frankenstein] Skipping broken Meteor setting {} on {}: {}",
                        setting.name, meteorModule.name, it.message
                    )
                }
            }
        }
    }

    override fun onEnabled() {
        runCatching {
            if (!meteorModule.isActive) meteorModule.enable()
        }.onFailure {
            logger.error("[Frankenstein] Failed to enable Meteor module {}", meteorModule.name, it)
        }
    }

    override fun onDisabled() {
        runCatching {
            if (meteorModule.isActive) meteorModule.disable()
        }.onFailure {
            logger.error("[Frankenstein] Failed to disable Meteor module {}", meteorModule.name, it)
        }
    }

    @Suppress("LongMethod")
    private fun mirrorSetting(setting: Setting<*>) {
        when (setting) {
            is meteordevelopment.meteorclient.settings.BoolSetting -> {
                val value = boolean(setting.name, setting.get())
                value.onChanged { setting.set(it) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is meteordevelopment.meteorclient.settings.IntSetting -> {
                val value = int(setting.name, setting.get(), setting.sliderMin..setting.sliderMax)
                value.onChanged { setting.set(it) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is meteordevelopment.meteorclient.settings.DoubleSetting -> {
                val min = setting.sliderMin.finiteOr(-1000f)
                val max = setting.sliderMax.finiteOr(1000f)
                val lo = minOf(min, max)
                val hi = maxOf(min, max)
                val value = float(setting.name, setting.get().toFloat().coerceIn(lo, hi), lo..hi)
                value.onChanged { setting.set(it.toDouble()) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is meteordevelopment.meteorclient.settings.StringSetting -> {
                val value = text(setting.name, setting.get() ?: "")
                value.onChanged { setting.set(it) }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is meteordevelopment.meteorclient.settings.ColorSetting -> {
                val mColor = setting.get()
                val lbColor = net.ccbluex.liquidbounce.render.engine.type.Color4b(
                    mColor.r, mColor.g, mColor.b, mColor.a
                )
                val value = color(setting.name, lbColor)
                value.onChanged {
                    mColor.set(it.r, it.g, it.b, it.a)
                    @Suppress("UNCHECKED_CAST")
                    val castedSetting = setting as meteordevelopment.meteorclient.settings.Setting<
                        meteordevelopment.meteorclient.utils.render.color.SettingColor>
                    castedSetting.set(mColor)
                    Unit
                }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            is meteordevelopment.meteorclient.settings.EnumSetting<*> -> {
                val currentEnum = setting.get() as Enum<*>
                val enumConstants = currentEnum.javaClass.enumConstants as Array<Enum<*>>
                val choices = enumConstants.map {
                    it.name.asTagged()
                }.toSet()
                val defaultTag = currentEnum.name.asTagged()
                
                val value = enumChoice<net.ccbluex.liquidbounce.config.types.list.Tagged>(
                    setting.name, defaultTag, choices
                )
                value.onChanged { taggedValue ->
                    val newValue = enumConstants.firstOrNull { it.name == taggedValue.tag }
                    if (newValue != null) {
                        @Suppress("UNCHECKED_CAST")
                        (setting as meteordevelopment.meteorclient.settings.Setting<Any>).set(newValue)
                    }
                }
                if (setting.description.isNotBlank()) {
                    value.description = java.util.function.Supplier { setting.description }
                }
            }
            else -> {
                // Other setting types are left unmirrored in this proof-of-concept.
                logger.debug(
                    "[Frankenstein] Skipping setting type {} for {}", 
                    setting::class.simpleName, setting.name
                )
            }
        }
    }

    companion object {
        fun wrap(module: Module) {
            val adapter = MeteorModuleAdapter(module)
            ModuleManager.addModule(adapter)
        }

        private fun mapCategory(category: Category?): net.ccbluex.liquidbounce.features.module.ModuleCategory {
            return when (category) {
                Categories.Combat -> ModuleCategories.METEOR_COMBAT
                Categories.Movement -> ModuleCategories.METEOR_MOVEMENT
                Categories.Player -> ModuleCategories.METEOR_PLAYER
                Categories.Render -> ModuleCategories.RENDER
                Categories.World -> ModuleCategories.METEOR_WORLD
                Categories.Misc -> ModuleCategories.METEOR_MISC
                else -> ModuleCategories.METEOR_MISC
            }
        }
    }
}

private fun Double.finiteOr(default: Float) = if (isFinite()) toFloat() else default
