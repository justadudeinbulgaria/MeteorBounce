/*
 * Unified UI adapter (Work Component C).
 *
 * Wraps a headless Meteor module in a LiquidBounce ClientModule so that the
 * native ClickGUI can render and toggle it. Meteor settings are mirrored as
 * LiquidBounce Values.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import com.mojang.blaze3d.platform.InputConstants
import it.unimi.dsi.fastutil.objects.ObjectRBTreeSet
import meteordevelopment.meteorclient.settings.BlockListSetting
import meteordevelopment.meteorclient.settings.BlockPosSetting
import meteordevelopment.meteorclient.settings.BoolSetting
import meteordevelopment.meteorclient.settings.ColorSetting
import meteordevelopment.meteorclient.settings.DoubleSetting
import meteordevelopment.meteorclient.settings.EntityTypeListSetting
import meteordevelopment.meteorclient.settings.EnumSetting
import meteordevelopment.meteorclient.settings.IntSetting
import meteordevelopment.meteorclient.settings.ItemListSetting
import meteordevelopment.meteorclient.settings.KeybindSetting
import meteordevelopment.meteorclient.settings.Setting
import meteordevelopment.meteorclient.settings.SettingGroup
import meteordevelopment.meteorclient.settings.StringListSetting
import meteordevelopment.meteorclient.settings.StringSetting
import meteordevelopment.meteorclient.systems.modules.Categories
import meteordevelopment.meteorclient.systems.modules.Category
import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.meteorclient.utils.misc.Keybind
import meteordevelopment.meteorclient.utils.render.color.SettingColor
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.config.types.list.Tagged.Companion.asTagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.collection.asComparator
import net.ccbluex.liquidbounce.utils.collection.blockSortedSetOf
import net.ccbluex.liquidbounce.utils.collection.itemSortedSetOf
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block
import java.util.Locale
import java.util.SortedSet
import java.util.function.Supplier

@Suppress("TooManyFunctions")
class MeteorModuleAdapter(
    val meteorModule: Module,
) : ClientModule(
    name = "${meteorModule.title} - Meteor",
    category = mapCategory(meteorModule.category),
) {

    private var syncingSetting = false

    init {
        this.description = Supplier {
            meteorModule.description.ifBlank {
                "Meteor Client module: ${meteorModule.title}"
            }
        }

        val usedNamesLower = HashSet<String>(RESERVED_SETTING_NAMES)
        for (existing in inner) {
            usedNamesLower.add(existing.name.lowercase(Locale.ROOT))
        }

        // Mirror each Meteor setting into an LB Value. A single broken setting
        // must not take the whole module adapter down.
        for (group: SettingGroup in meteorModule.settings) {
            for (setting: Setting<*> in group) {
                runCatching { mirrorSetting(setting, group.name, usedNamesLower) }.onFailure {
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

    private fun safeSyncSetting(settingName: String, action: () -> Unit) {
        if (syncingSetting) return
        syncingSetting = true
        try {
            runCatching(action).onFailure {
                logger.warn(
                    "[Frankenstein] Ignoring error syncing Meteor setting '{}' on {}: {}",
                    settingName,
                    meteorModule.name,
                    it.message ?: it.javaClass.simpleName,
                )
            }
        } finally {
            syncingSetting = false
        }
    }

    private fun mirrorSetting(
        setting: Setting<*>,
        groupName: String?,
        usedNamesLower: MutableSet<String>,
    ) {
        val allocName = { resolveUniqueSettingName(groupName, setting.name, usedNamesLower) }
        when (setting) {
            is BoolSetting -> mirrorBool(setting, allocName())
            is IntSetting -> mirrorInt(setting, allocName())
            is DoubleSetting -> mirrorDouble(setting, allocName())
            is StringSetting -> mirrorString(setting, allocName())
            is StringListSetting -> mirrorStringList(setting, allocName())
            is BlockPosSetting -> mirrorBlockPos(setting, allocName())
            is KeybindSetting -> mirrorKeybind(setting, allocName())
            is ItemListSetting -> mirrorItemList(setting, allocName())
            is BlockListSetting -> mirrorBlockList(setting, allocName())
            is EntityTypeListSetting -> mirrorEntityTypeList(setting, allocName())
            is ColorSetting -> mirrorColor(setting, allocName())
            is EnumSetting<*> -> mirrorEnum(setting, allocName())
            else -> logger.debug(
                "[Frankenstein] Skipping setting type {} for {}",
                setting::class.simpleName, setting.name
            )
        }
    }

    private fun mirrorBool(setting: BoolSetting, valueName: String) {
        val value = boolean(valueName, setting.get() == true)
        value.onChanged { next ->
            safeSyncSetting(valueName) { setting.set(next) }
        }
        applyDescription(value, setting)
    }

    private fun mirrorInt(setting: IntSetting, valueName: String) {
        val lo = minOf(setting.sliderMin, setting.sliderMax)
        val hi = maxOf(setting.sliderMin, setting.sliderMax)
        val initial = (setting.get() ?: lo).coerceIn(lo, hi)
        val value = int(valueName, initial, lo..hi)
        value.onChanged { next ->
            safeSyncSetting(valueName) { setting.set(next) }
        }
        applyDescription(value, setting)
    }

    private fun mirrorDouble(setting: DoubleSetting, valueName: String) {
        val min = setting.sliderMin.finiteFloatOr(-1000f)
        val max = setting.sliderMax.finiteFloatOr(1000f)
        val lo = minOf(min, max)
        val hi = maxOf(min, max)
        val initial = setting.get().finiteFloatOr(lo).coerceIn(lo, hi)
        val value = float(valueName, initial, lo..hi)
        value.onChanged { next ->
            if (next.isFinite()) {
                safeSyncSetting(valueName) { setting.set(next.toDouble()) }
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorString(setting: StringSetting, valueName: String) {
        val value = text(valueName, setting.get() ?: "")
        value.onChanged { next ->
            safeSyncSetting(valueName) { setting.set(next) }
        }
        applyDescription(value, setting)
    }

    private fun mirrorStringList(setting: StringListSetting, valueName: String) {
        val initial = ArrayList<String>()
        for (entry in setting.get().orEmpty()) {
            if (entry != null) initial.add(entry)
        }
        val value = textList(valueName, initial)
        value.onChanged { updated ->
            safeSyncSetting(valueName) { setting.set(ArrayList(updated)) }
        }
        applyDescription(value, setting)
    }

    private fun mirrorBlockPos(setting: BlockPosSetting, valueName: String) {
        val value = text(valueName, formatBlockPos(setting.get()))
        value.onChanged { raw ->
            safeSyncSetting(valueName) {
                parseBlockPos(raw)?.let { parsed ->
                    setting.set(parsed)
                }
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorKeybind(setting: KeybindSetting, valueName: String) {
        val initialKey = setting.get()?.key ?: InputConstants.UNKNOWN
        val value = key(valueName, initialKey)
        value.onChanged { newKey ->
            safeSyncSetting(valueName) {
                val updated = if (newKey == InputConstants.UNKNOWN) Keybind.none() else Keybind.fromKey(newKey)
                setting.set(updated)
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorItemList(setting: ItemListSetting, valueName: String) {
        val initial = itemSortedSetOf()
        for (entry in setting.get().orEmpty()) {
            if (entry != null) initial.add(entry)
        }
        val value = items(valueName, initial)
        value.onChanged { updated ->
            safeSyncSetting(valueName) {
                val filter = setting.filter
                val next = ArrayList<Item>()
                for (item in updated) {
                    if (filter == null || filter.test(item)) next.add(item)
                }
                setting.set(next)
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorBlockList(setting: BlockListSetting, valueName: String) {
        val initial = blockSortedSetOf()
        for (entry in setting.get().orEmpty()) {
            if (entry != null) initial.add(entry)
        }
        val value = blocks(valueName, initial)
        value.onChanged { updated ->
            safeSyncSetting(valueName) {
                val filter = setting.filter
                val next = ArrayList<Block>()
                for (block in updated) {
                    if (filter == null || filter.test(block)) next.add(block)
                }
                setting.set(next)
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorEntityTypeList(setting: EntityTypeListSetting, valueName: String) {
        val initial: SortedSet<EntityType<*>> = ObjectRBTreeSet(BuiltInRegistries.ENTITY_TYPE.asComparator())
        for (entry in setting.get().orEmpty()) {
            if (entry != null) initial.add(entry)
        }
        val value = entityTypes(valueName, initial)
        value.onChanged { updated ->
            safeSyncSetting(valueName) {
                val filter = setting.filter
                val next = LinkedHashSet<EntityType<*>>()
                for (entityType in updated) {
                    if (filter == null || filter.test(entityType)) next.add(entityType)
                }
                setting.set(next)
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorColor(setting: ColorSetting, valueName: String) {
        val mColor = setting.get() ?: SettingColor(255, 255, 255, 255)
        val lbColor = Color4b(mColor.r, mColor.g, mColor.b, mColor.a)
        val value = color(valueName, lbColor)
        value.onChanged { next ->
            safeSyncSetting(valueName) {
                @Suppress("UNCHECKED_CAST")
                val castedSetting = setting as Setting<SettingColor>
                castedSetting.set(SettingColor(next.r, next.g, next.b, next.a))
            }
        }
        applyDescription(value, setting)
    }

    private fun mirrorEnum(setting: EnumSetting<*>, valueName: String) {
        val currentEnum = setting.get() as? Enum<*> ?: return
        val enumConstants = resolveEnumConstants(currentEnum) ?: return
        if (enumConstants.isEmpty()) return
        val choices = enumConstants.mapTo(LinkedHashSet(enumConstants.size)) { it.name.asTagged() }
        val defaultTag = currentEnum.name.asTagged()

        val value = enumChoice<Tagged>(valueName, defaultTag, choices)
        value.onChanged { taggedValue ->
            safeSyncSetting(valueName) {
                val newValue = enumConstants.firstOrNull { it.name == taggedValue.tag }
                if (newValue != null) {
                    @Suppress("UNCHECKED_CAST")
                    (setting as Setting<Any>).set(newValue)
                }
            }
        }
        applyDescription(value, setting)
    }

    private fun applyDescription(value: Value<*>, setting: Setting<*>) {
        val desc = setting.description
        if (!desc.isNullOrBlank()) {
            value.description = Supplier { desc }
        }
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val BLOCK_POS_SPLIT_REGEX = Regex("[,\\s]+")
        internal val RESERVED_SETTING_NAMES = setOf("enabled", "bind", "hidden")
        private val customCategories = HashMap<String, ModuleCategory>()

        fun wrap(module: Module) {
            val adapter = MeteorModuleAdapter(module)
            ModuleManager.addModule(adapter)
        }

        internal fun resolveEnumConstants(currentEnum: Enum<*>): Array<Enum<*>>? {
            val directClass = currentEnum.javaClass
            val declaringClass = if (directClass.isEnum) directClass else directClass.superclass
            @Suppress("UNCHECKED_CAST")
            return (declaringClass?.enumConstants ?: directClass.enumConstants) as? Array<Enum<*>>
        }

        internal fun resolveUniqueSettingName(
            groupName: String?,
            rawName: String?,
            usedNamesLower: MutableSet<String>,
        ): String {
            val baseName = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: "setting"
            if (usedNamesLower.add(baseName.lowercase(Locale.ROOT))) {
                return baseName
            }
            val cleanGroup = groupName?.trim()?.takeIf { it.isNotEmpty() }
            val primaryPrefix = when {
                cleanGroup != null -> "$cleanGroup: $baseName"
                baseName.lowercase(Locale.ROOT) in RESERVED_SETTING_NAMES -> "Setting: $baseName"
                else -> null
            }
            if (primaryPrefix != null && usedNamesLower.add(primaryPrefix.lowercase(Locale.ROOT))) {
                return primaryPrefix
            }
            var suffix = 2
            while (true) {
                val candidate = if (cleanGroup != null) {
                    "$cleanGroup: $baseName ($suffix)"
                } else {
                    "$baseName ($suffix)"
                }
                if (usedNamesLower.add(candidate.lowercase(Locale.ROOT))) {
                    return candidate
                }
                suffix++
            }
        }

        internal fun formatBlockPos(pos: BlockPos?): String {
            val resolved = pos ?: BlockPos.ZERO
            return "${resolved.x},${resolved.y},${resolved.z}"
        }

        internal fun parseBlockPos(raw: String): BlockPos? {
            val parts = raw.trim().split(BLOCK_POS_SPLIT_REGEX).filter { it.isNotEmpty() }
            if (parts.size != 3) return null
            val coords = parts.mapNotNull { it.toIntOrNull() }
            return if (coords.size == 3) BlockPos(coords[0], coords[1], coords[2]) else null
        }

        internal fun mapCategory(category: Category?): ModuleCategory {
            if (category == null) return ModuleCategories.METEOR_MISC
            return when (category) {
                Categories.Combat -> ModuleCategories.METEOR_COMBAT
                Categories.Movement -> ModuleCategories.METEOR_MOVEMENT
                Categories.Player -> ModuleCategories.METEOR_PLAYER
                Categories.Render -> ModuleCategories.RENDER
                Categories.World -> ModuleCategories.METEOR_WORLD
                Categories.Misc -> ModuleCategories.METEOR_MISC
                else -> registerCustomCategory(category.name)
            }
        }

        private fun registerCustomCategory(rawName: String?): ModuleCategory {
            val sanitized = rawName?.trim()?.replace(WHITESPACE_REGEX, " ").orEmpty()
            if (sanitized.isEmpty()) return ModuleCategories.METEOR_MISC
            val label = "Meteor: $sanitized"
            val key = label.lowercase(Locale.ROOT)
            synchronized(customCategories) {
                val existing = ModuleCategories.byName(label)
                if (existing != null) {
                    customCategories[key] = existing
                    return existing
                }
                val cached = customCategories[key]
                val created = if (cached != null) {
                    ModuleCategories.register(cached)
                } else {
                    ModuleCategories.register(ModuleCategory(label))
                }
                customCategories[key] = created
                return created
            }
        }
    }
}

internal fun Double?.finiteFloatOr(default: Float): Float {
    if (this == null || !isFinite()) return default
    val asFloat = toFloat()
    return if (asFloat.isFinite()) asFloat else default
}
