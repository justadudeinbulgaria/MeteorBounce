/*
 * This file is part of MeteorBounce / Frankenstein.
 *
 * High-performance module encyclopedia and metadata cache for the Guide Screen & Command Help.
 * Eliminates per-frame localization lookups, lowercasing, and String allocations.
 */
package net.ccbluex.liquidbounce.frankenstein.screens

import net.ccbluex.liquidbounce.frankenstein.util.keyName
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.minecraft.network.chat.Component

object GuideModuleCache {

    data class Entry(
        val module: ClientModule,
        val name: String,
        val nameComponent: Component,
        val engineName: String,
        val engineBadgeComponent: Component,
        val engineColor: Int,
        val category: ModuleCategory,
        val categoryTag: String,
        val fullDescription: String,
        val cardDescriptionComponent: Component,
        val searchIndex: String,
        val familyName: String?,
        val keyName: String = "",
        val keyComponent: Component? = null
    )

    @Volatile
    private var cachedEntries: List<Entry> = emptyList()
    @Volatile
    private var lastModuleCount: Int = -1

    fun invalidate() {
        synchronized(this) {
            cachedEntries = emptyList()
            lastModuleCount = -1
        }
    }

    fun getEntries(): List<Entry> {
        val currentModules = ModuleManager.toList()
        if (cachedEntries.isNotEmpty() && currentModules.size == lastModuleCount) {
            return cachedEntries
        }

        synchronized(this) {
            if (cachedEntries.isNotEmpty() && currentModules.size == lastModuleCount) {
                return cachedEntries
            }

            lastModuleCount = currentModules.size
            InterconnectManager.discoverFamilies()
            cachedEntries = currentModules.map { mod ->
                val engine = when {
                    mod is MeteorModuleAdapter -> "Meteor"
                    mod is WurstHackAdapter -> "Wurst"
                    mod.isThunder -> "Thunder"
                    else -> "LiquidBounce"
                }

                val engineColor = when (engine) {
                    "Meteor" -> 0xFFBB66FF.toInt()
                    "Wurst" -> 0xFFFFAA00.toInt()
                    "Thunder" -> 0xFF55FF55.toInt()
                    else -> 0xFF00E5FF.toInt()
                }

                val rawDesc = (mod.description.get() ?: "").ifBlank { "Client feature module for ${mod.category.tag}." }
                val displayDesc = if (rawDesc.length > 78) rawDesc.take(75) + "..." else rawDesc
                val fam = InterconnectManager.getFamilyByModule(mod.name)
                val keyName = if (!mod.bind.isUnbound) mod.bind.keyName else ""
                val keyComp = if (keyName.isNotEmpty() && keyName != "None") Component.literal("§e[$keyName]") else null

                Entry(
                    module = mod,
                    name = mod.name,
                    nameComponent = Component.literal(mod.name),
                    engineName = engine,
                    engineBadgeComponent = Component.literal("[$engine]"),
                    engineColor = engineColor,
                    category = mod.category,
                    categoryTag = mod.category.tag,
                    fullDescription = rawDesc,
                    cardDescriptionComponent = Component.literal("§7$displayDesc"),
                    searchIndex = "${mod.name} $engine ${mod.category.tag} $rawDesc $keyName ${fam?.displayName ?: ""}".lowercase(),
                    familyName = fam?.displayName,
                    keyName = keyName,
                    keyComponent = keyComp
                )
            }
            return cachedEntries
        }
    }
}
