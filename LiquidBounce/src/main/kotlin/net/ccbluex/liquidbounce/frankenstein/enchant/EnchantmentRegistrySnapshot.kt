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

package net.ccbluex.liquidbounce.frankenstein.enchant

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.HolderSet
import net.minecraft.core.Registry
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.tags.EnchantmentTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.level.block.EnchantingTableBlock
import java.lang.ref.WeakReference
import java.util.Locale

private const val MAX_VALID_BOOKSHELVES = 15

/**
 * Pure-Kotlin enchantment profile for an item stack, safe to pass to background threads.
 */
data class ItemEnchantProfile(
    val itemKey: String,
    val enchantability: Int,
    val isBook: Boolean,
    val supportedEnchantIds: Set<String>,
)

/**
 * Ordered snapshot of `#minecraft:in_enchanting_table` enchantments captured from the live registry.
 */
data class EnchantRegistryTable(
    val entries: List<EnchantSpec>,
    val byRegistryId: Map<Int, EnchantSpec>,
    val byId: Map<String, EnchantSpec>,
) {
    companion object {
        val EMPTY = EnchantRegistryTable(
            entries = emptyList(),
            byRegistryId = emptyMap(),
            byId = emptyMap(),
        )

        fun fromEntries(entries: List<EnchantSpec>): EnchantRegistryTable = EnchantRegistryTable(
            entries = entries,
            byRegistryId = entries.associateBy { it.registryId },
            byId = entries.associateBy { it.id },
        )
    }
}

/**
 * Client-thread bridge that extracts pure-Kotlin snapshots from MC 26.2 registries, stacks,
 * and world blocks so the RNG predictor never touches live Minecraft objects off-thread.
 */
object EnchantmentRegistryBridge {

    private val cacheLock = Any()
    private var cachedRegistryRef: WeakReference<Registry<Enchantment>>? = null
    private var cachedTagRef: WeakReference<HolderSet.Named<Enchantment>>? = null
    private var cachedTagSize: Int = -1
    private var cachedTable: EnchantRegistryTable? = null

    /**
     * Captures `#minecraft:in_enchanting_table` from [level]'s synced enchantment registry,
     * preserving exact tag stream order for datapack parity.
     */
    fun captureFromLevel(level: ClientLevel): EnchantRegistryTable =
        captureFromRegistryAccess(level.registryAccess())

    /**
     * Captures `#minecraft:in_enchanting_table` from any [RegistryAccess], caching the built
     * table per live [Registry] instance identity so repeated observations skip $O(N^2)$ rebuilds.
     */
    internal fun captureFromRegistryAccess(registryAccess: RegistryAccess): EnchantRegistryTable {
        val registry = registryAccess.lookupOrThrow(Registries.ENCHANTMENT)
        val inTableOpt = registry.get(EnchantmentTags.IN_ENCHANTING_TABLE)
        if (inTableOpt.isEmpty) return EnchantRegistryTable.EMPTY

        val inTableTag = inTableOpt.get()
        val tagSize = inTableTag.size()
        synchronized(cacheLock) {
            if (cachedRegistryRef?.get() === registry &&
                cachedTagRef?.get() === inTableTag &&
                cachedTagSize == tagSize
            ) {
                cachedTable?.let { return it }
            }
        }

        val built = buildRegistryTable(registry, inTableTag)
        synchronized(cacheLock) {
            cachedRegistryRef = WeakReference(registry)
            cachedTagRef = WeakReference(inTableTag)
            cachedTagSize = tagSize
            cachedTable = built
        }
        return built
    }

    private fun buildRegistryTable(
        registry: Registry<Enchantment>,
        inTableTag: HolderSet.Named<Enchantment>,
    ): EnchantRegistryTable {
        val holderIdMap = registry.asHolderIdMap()
        val holders = inTableTag.stream().toList()
        if (holders.isEmpty()) return EnchantRegistryTable.EMPTY

        val idByHolder = LinkedHashMap<Holder<Enchantment>, String>(holders.size)
        for (holder in holders) {
            idByHolder[holder] = holderId(holder)
        }

        val entries = ArrayList<EnchantSpec>(holders.size)
        for (holder in holders) {
            val enchantment = holder.value()
            val id = idByHolder.getValue(holder)
            val maxLevel = enchantment.maxLevel.coerceAtLeast(1)
            val minCosts = List(maxLevel) { idx -> enchantment.getMinCost(idx + 1) }
            val maxCosts = List(maxLevel) { idx -> enchantment.getMaxCost(idx + 1) }
            entries.add(
                EnchantSpec(
                    id = id,
                    registryId = holderIdMap.getId(holder),
                    displayName = resolveDisplayName(enchantment, id),
                    weight = enchantment.weight,
                    maxLevel = maxLevel,
                    minCosts = minCosts,
                    maxCosts = maxCosts,
                    incompatibleIds = buildIncompatibleIds(holder, holders, idByHolder),
                )
            )
        }
        return EnchantRegistryTable.fromEntries(entries)
    }

    /**
     * Builds an immutable [ItemEnchantProfile] for [stack] matching MC 26.2
     * `EnchantmentHelper.getAvailableEnchantmentResults` (`isPrimaryItem(stack) || isBook`).
     */
    fun profileForItem(
        stack: ItemStack,
        level: ClientLevel,
        table: EnchantRegistryTable,
    ): ItemEnchantProfile? {
        if (stack.isEmpty || !stack.isEnchantable) return null
        val enchantable = stack.get(DataComponents.ENCHANTABLE) ?: return null
        val enchantability = enchantable.value()
        if (enchantability <= 0) return null

        val isBook = stack.`is`(Items.BOOK)
        val itemKey = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        val supportedIds = if (isBook) {
            table.byId.keys.toSet()
        } else {
            collectPrimaryEnchantIds(stack, level, table)
        }

        return ItemEnchantProfile(
            itemKey = itemKey,
            enchantability = enchantability,
            isBook = isBook,
            supportedEnchantIds = supportedIds,
        )
    }

    /**
     * Counts valid bookshelves around [tablePos] (`0..15`) using Vanilla's exact offset table
     * and transmitter check (`EnchantingTableBlock.isValidBookShelf`).
     */
    fun countValidBookshelves(level: ClientLevel, tablePos: BlockPos): Int {
        var count = 0
        for (offset in EnchantingTableBlock.BOOKSHELF_OFFSETS) {
            if (EnchantingTableBlock.isValidBookShelf(level, tablePos, offset)) {
                count++
            }
        }
        return count.coerceAtMost(MAX_VALID_BOOKSHELVES)
    }

    /**
     * Extracts applied enchantments from `STORED_ENCHANTMENTS` (enchanted books) or
     * `ENCHANTMENTS` (regular items).
     */
    fun extractAppliedEnchants(stack: ItemStack, table: EnchantRegistryTable): List<PredictedEnchant> {
        if (stack.isEmpty) return emptyList()
        val stored = stack.get(DataComponents.STORED_ENCHANTMENTS)
        val enchantments = if (stored != null && !stored.isEmpty) {
            stored
        } else {
            stack.get(DataComponents.ENCHANTMENTS)
        }
        if (enchantments == null || enchantments.isEmpty) return emptyList()

        val result = ArrayList<PredictedEnchant>(enchantments.entrySet().size)
        for (entry in enchantments.entrySet()) {
            val holder = entry.key
            val id = holderId(holder)
            val displayName = table.byId[id]?.displayName ?: resolveDisplayName(holder.value(), id)
            result.add(
                PredictedEnchant(
                    id = id,
                    displayName = displayName,
                    level = entry.intValue,
                )
            )
        }
        result.sortBy { it.id }
        return result
    }

    private fun collectPrimaryEnchantIds(
        stack: ItemStack,
        level: ClientLevel,
        table: EnchantRegistryTable,
    ): Set<String> {
        val registry = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
        val inTableTag = registry.get(EnchantmentTags.IN_ENCHANTING_TABLE)
        if (inTableTag.isEmpty) return emptySet()

        val supported = LinkedHashSet<String>()
        for (holder in inTableTag.get()) {
            val id = holderId(holder)
            if (id in table.byId && holder.value().isPrimaryItem(stack)) {
                supported.add(id)
            }
        }
        return supported
    }

    private fun buildIncompatibleIds(
        holder: Holder<Enchantment>,
        allHolders: List<Holder<Enchantment>>,
        idByHolder: Map<Holder<Enchantment>, String>,
    ): Set<String> {
        val incompatible = LinkedHashSet<String>()
        for (excluded in holder.value().exclusiveSet()) {
            incompatible.add(idByHolder[excluded] ?: holderId(excluded))
        }
        for (other in allHolders) {
            if (other != holder && other.value().exclusiveSet().contains(holder)) {
                incompatible.add(idByHolder.getValue(other))
            }
        }
        return incompatible
    }

    private fun holderId(holder: Holder<Enchantment>): String =
        holder.unwrapKey().map { it.identifier().toString() }.orElseGet { holder.registeredName }

    private fun resolveDisplayName(enchantment: Enchantment, id: String): String {
        val description = enchantment.description().string
        if (description.isNotBlank()) return description
        val path = id.substringAfter(':')
        return path.split('_').joinToString(" ") { part ->
            part.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
        }
    }
}
