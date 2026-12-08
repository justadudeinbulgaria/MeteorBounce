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

import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.Holder
import net.minecraft.core.HolderSet
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.EquipmentSlotGroup
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantable
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Nested
import java.util.BitSet
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val EPSILON = 1e-9

private object EnchantTestFixtures {

    class ObservedTablePacket(
        val lower16: Int,
        val costs: IntArray,
        val clueIds: IntArray,
        val clueLevels: IntArray,
    )

    val PICKAXE_PROFILE = ItemEnchantProfile(
        itemKey = "minecraft:diamond_pickaxe",
        enchantability = 10,
        isBook = false,
        supportedEnchantIds = setOf(
            "minecraft:efficiency",
            "minecraft:unbreaking",
            "minecraft:fortune",
            "minecraft:silk_touch",
        ),
    )

    val IRON_PICKAXE_PROFILE = ItemEnchantProfile(
        itemKey = "minecraft:iron_pickaxe",
        enchantability = 14,
        isBook = false,
        supportedEnchantIds = PICKAXE_PROFILE.supportedEnchantIds,
    )

    val GOLD_SWORD_PROFILE = ItemEnchantProfile(
        itemKey = "minecraft:golden_sword",
        enchantability = 22,
        isBook = false,
        supportedEnchantIds = setOf(
            "minecraft:sharpness",
            "minecraft:smite",
            "minecraft:bane_of_arthropods",
            "minecraft:knockback",
            "minecraft:fire_aspect",
            "minecraft:looting",
            "minecraft:sweeping_edge",
            "minecraft:unbreaking",
        ),
    )

    val BOOK_PROFILE = ItemEnchantProfile(
        itemKey = "minecraft:book",
        enchantability = 1,
        isBook = true,
        supportedEnchantIds = emptySet(),
    )

    fun createVanillaRegistryTable(): EnchantRegistryTable {
        val entries = listOf(
            spec(
                id = "minecraft:efficiency", registryId = 0, displayName = "Efficiency",
                weight = 10, maxLevel = 5, minRange = 1 to 10, maxRange = 51 to 10,
            ),
            spec(
                id = "minecraft:silk_touch", registryId = 1, displayName = "Silk Touch",
                weight = 1, maxLevel = 1, minRange = 15 to 0, maxRange = 65 to 0,
                incompatible = setOf("minecraft:fortune"),
            ),
            spec(
                id = "minecraft:unbreaking", registryId = 2, displayName = "Unbreaking",
                weight = 5, maxLevel = 3, minRange = 5 to 8, maxRange = 55 to 8,
            ),
            spec(
                id = "minecraft:fortune", registryId = 3, displayName = "Fortune",
                weight = 2, maxLevel = 3, minRange = 15 to 9, maxRange = 65 to 9,
                incompatible = setOf("minecraft:silk_touch"),
            ),
            spec(
                id = "minecraft:sharpness", registryId = 4, displayName = "Sharpness",
                weight = 10, maxLevel = 5, minRange = 1 to 11, maxRange = 21 to 11,
                incompatible = setOf("minecraft:smite", "minecraft:bane_of_arthropods"),
            ),
            spec(
                id = "minecraft:smite", registryId = 5, displayName = "Smite",
                weight = 5, maxLevel = 5, minRange = 5 to 8, maxRange = 25 to 8,
                incompatible = setOf("minecraft:sharpness", "minecraft:bane_of_arthropods"),
            ),
            spec(
                id = "minecraft:bane_of_arthropods", registryId = 6, displayName = "Bane of Arthropods",
                weight = 5, maxLevel = 5, minRange = 5 to 8, maxRange = 25 to 8,
                incompatible = setOf("minecraft:sharpness", "minecraft:smite"),
            ),
            spec(
                id = "minecraft:knockback", registryId = 7, displayName = "Knockback",
                weight = 5, maxLevel = 2, minRange = 5 to 20, maxRange = 55 to 20,
            ),
            spec(
                id = "minecraft:fire_aspect", registryId = 8, displayName = "Fire Aspect",
                weight = 2, maxLevel = 2, minRange = 10 to 20, maxRange = 60 to 20,
            ),
            spec(
                id = "minecraft:looting", registryId = 9, displayName = "Looting",
                weight = 2, maxLevel = 3, minRange = 15 to 9, maxRange = 65 to 9,
            ),
            spec(
                id = "minecraft:sweeping_edge", registryId = 10, displayName = "Sweeping Edge",
                weight = 2, maxLevel = 3, minRange = 5 to 9, maxRange = 20 to 9,
            ),
        )
        return EnchantRegistryTable.fromEntries(entries)
    }

    fun observeFromTrueSeed(
        simulator: EnchantmentSeedSimulator,
        xpSeed: Int,
        profile: ItemEnchantProfile,
        bookshelves: Int,
    ): ObservedTablePacket {
        val costs = simulator.computeCosts(xpSeed, bookshelves, profile.enchantability)
        val clueIds = IntArray(SLOT_COUNT) { -1 }
        val clueLevels = IntArray(SLOT_COUNT) { -1 }
        for (slot in 0 until SLOT_COUNT) {
            if (costs[slot] <= 0) continue
            val roll = simulator.simulateSlot(xpSeed, slot, costs[slot], profile)
            clueIds[slot] = roll.clueRegistryId
            clueLevels[slot] = roll.clueLevel
        }
        return ObservedTablePacket(
            lower16 = xpSeed.toShort().toInt(),
            costs = costs,
            clueIds = clueIds,
            clueLevels = clueLevels,
        )
    }

    fun directEnchantableHolder(item: Item, enchantability: Int): Holder<Item> {
        val components = DataComponentMap.builder()
            .set(DataComponents.ENCHANTABLE, Enchantable(enchantability))
            .build()
        return Holder.direct(item, components)
    }

    fun buildMinecraftPickaxeHolders(
        pickHolder: Holder<Item> = directEnchantableHolder(Items.DIAMOND_PICKAXE, 10),
    ): Pair<List<Holder<Enchantment>>, EnchantRegistryTable> {
        val pickaxeSet = HolderSet.direct(listOf(pickHolder))
        val efficiency = directEnchant(
            name = "Efficiency", items = pickaxeSet, weight = 10, maxLevel = 5,
            minCost = Enchantment.dynamicCost(1, 10), maxCost = Enchantment.dynamicCost(51, 10),
        )
        val silkTouch = directEnchant(
            name = "Silk Touch", items = pickaxeSet, weight = 1, maxLevel = 1,
            minCost = Enchantment.constantCost(15), maxCost = Enchantment.constantCost(65),
        )
        val unbreaking = directEnchant(
            name = "Unbreaking", items = pickaxeSet, weight = 5, maxLevel = 3,
            minCost = Enchantment.dynamicCost(5, 8), maxCost = Enchantment.dynamicCost(55, 8),
        )
        val fortune = directEnchant(
            name = "Fortune", items = pickaxeSet, weight = 2, maxLevel = 3,
            minCost = Enchantment.dynamicCost(15, 9), maxCost = Enchantment.dynamicCost(65, 9),
            exclusive = HolderSet.direct(listOf(silkTouch)),
        )
        val holders = listOf(efficiency, silkTouch, unbreaking, fortune)
        val table = EnchantRegistryTable.fromEntries(createVanillaRegistryTable().entries.take(4))
        return holders to table
    }

    fun narrowSeedToExact(
        simulator: EnchantmentSeedSimulator,
        xpSeed: Int,
        enable48BitSync: Boolean,
    ): EnchantPredictorState {
        val sequence = listOf(
            PICKAXE_PROFILE to 15,
            GOLD_SWORD_PROFILE to 15,
            IRON_PICKAXE_PROFILE to 7,
            BOOK_PROFILE to 12,
            PICKAXE_PROFILE to 3,
            GOLD_SWORD_PROFILE to 0,
        )
        var lastState = EnchantPredictorState.IDLE
        for ((profile, shelves) in sequence) {
            val pkt = observeFromTrueSeed(simulator, xpSeed, profile, shelves)
            lastState = simulator.onNextEpochObservation(
                lower16 = pkt.lower16,
                itemProfile = profile,
                bookshelfCount = shelves,
                costs = pkt.costs,
                clueIds = pkt.clueIds,
                clueLevels = pkt.clueLevels,
                enable48BitSync = enable48BitSync,
            )
            if (lastState.survivingSeedCount == 1) break
        }
        return lastState
    }

    @Suppress("LongParameterList")
    fun feedTrueEpoch(
        simulator: EnchantmentSeedSimulator,
        xpSeed: Int,
        profile: ItemEnchantProfile,
        bookshelves: Int,
        interveningNoise: Int = 0,
        desiredTokens: List<String> = emptyList(),
        progressCallback: (String, Float) -> Unit = { _, _ -> },
    ): EnchantPredictorState {
        val pkt = observeFromTrueSeed(simulator, xpSeed, profile, bookshelves)
        return simulator.onNextEpochObservation(
            lower16 = pkt.lower16,
            itemProfile = profile,
            bookshelfCount = bookshelves,
            costs = pkt.costs,
            clueIds = pkt.clueIds,
            clueLevels = pkt.clueLevels,
            interveningPlayerRngTicks = interveningNoise,
            enable48BitSync = true,
            desiredEnchantTokens = desiredTokens,
            progressCallback = progressCallback,
        )
    }

    @Suppress("LongParameterList")
    fun feedTrueEpochUntilSynced(
        simulator: EnchantmentSeedSimulator,
        xpSeed: Int,
        interveningNoise: Int = 0,
        desiredTokens: List<String> = emptyList(),
        progressCallback: (String, Float) -> Unit = { _, _ -> },
    ): EnchantPredictorState {
        var state = feedTrueEpoch(
            simulator = simulator, xpSeed = xpSeed, profile = PICKAXE_PROFILE, bookshelves = 15,
            interveningNoise = interveningNoise, desiredTokens = desiredTokens, progressCallback = progressCallback,
        )
        if (state.serverMode != ServerEnchantMode.VANILLA_48BIT_SYNC) {
            state = feedTrueEpoch(
                simulator = simulator, xpSeed = xpSeed, profile = GOLD_SWORD_PROFILE, bookshelves = 15,
                interveningNoise = 0, desiredTokens = desiredTokens, progressCallback = progressCallback,
            )
        }
        return state
    }

    private fun directEnchant(
        name: String,
        items: HolderSet<Item>,
        weight: Int,
        maxLevel: Int,
        minCost: Enchantment.Cost,
        maxCost: Enchantment.Cost,
        exclusive: HolderSet<Enchantment> = HolderSet.empty(),
    ): Holder<Enchantment> = Holder.direct(
        Enchantment(
            Component.literal(name),
            Enchantment.definition(items, weight, maxLevel, minCost, maxCost, 1, EquipmentSlotGroup.MAINHAND),
            exclusive,
            DataComponentMap.EMPTY,
        )
    )

    @Suppress("LongParameterList")
    private fun spec(
        id: String,
        registryId: Int,
        displayName: String,
        weight: Int,
        maxLevel: Int,
        minRange: Pair<Int, Int>,
        maxRange: Pair<Int, Int>,
        incompatible: Set<String> = emptySet(),
    ): EnchantSpec = EnchantSpec(
        id = id,
        registryId = registryId,
        displayName = displayName,
        weight = weight,
        maxLevel = maxLevel,
        minCosts = List(maxLevel) { i -> minRange.first + i * minRange.second },
        maxCosts = List(maxLevel) { i -> maxRange.first + i * maxRange.second },
        incompatibleIds = incompatible,
    )
}

class EnchantPredictorEngineTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `pure Kotlin LCG and cost computation match MC 26_2 RandomSource and EnchantmentHelper bit-for-bit`() {
        val testSeeds = intArrayOf(
            0, 1, -1, 42, 0x13579BDF, -0x76543210, Int.MIN_VALUE, Int.MAX_VALUE, -32768, 32767,
        )
        val pickaxeStack = ItemStack(EnchantTestFixtures.directEnchantableHolder(Items.DIAMOND_PICKAXE, 10))
        val bookStack = ItemStack(EnchantTestFixtures.directEnchantableHolder(Items.BOOK, 1))
        val lcg = JavaLcg48()

        for (xpSeed in testSeeds) {
            val vanillaRng = RandomSource.create(xpSeed.toLong())
            lcg.setSeed(xpSeed.toLong())
            for (i in 0 until 24) {
                assertEquals(vanillaRng.nextInt(), lcg.nextInt(), "nextInt mismatch seed=$xpSeed step=$i")
                assertEquals(vanillaRng.nextInt(50), lcg.nextInt(50), "nextInt(50) mismatch")
                assertEquals(vanillaRng.nextInt(8), lcg.nextInt(8), "nextInt(8) mismatch")
                assertEquals(vanillaRng.nextFloat(), lcg.nextFloat(), "nextFloat mismatch")
            }

            for (shelves in intArrayOf(0, 1, 5, 10, 15, 22)) {
                val costRngVanilla = RandomSource.create(xpSeed.toLong())
                val costRngKotlin = JavaLcg48(xpSeed.toLong())
                for (slot in 0 until SLOT_COUNT) {
                    val expectedPick = EnchantmentHelper.getEnchantmentCost(costRngVanilla, slot, shelves, pickaxeStack)
                    val actualPick = EnchantmentRollMath.computeEnchantmentCost(costRngKotlin, slot, shelves, 10)
                    assertEquals(expectedPick, actualPick, "pickaxe cost mismatch seed=$xpSeed shelves=$shelves")
                }
                val bookRngVanilla = RandomSource.create(xpSeed.toLong())
                val bookRngKotlin = JavaLcg48(xpSeed.toLong())
                for (slot in 0 until SLOT_COUNT) {
                    val expectedBook = EnchantmentHelper.getEnchantmentCost(bookRngVanilla, slot, shelves, bookStack)
                    val actualBook = EnchantmentRollMath.computeEnchantmentCost(bookRngKotlin, slot, shelves, 1)
                    assertEquals(expectedBook, actualBook, "book cost mismatch seed=$xpSeed shelves=$shelves")
                }
            }
        }
    }

    @Test
    fun `pure Kotlin selectEnchantment and book drop match MC 26_2 EnchantmentHelper bit-for-bit`() {
        val pickHolder = EnchantTestFixtures.directEnchantableHolder(Items.DIAMOND_PICKAXE, 10)
        val (holders, table) = EnchantTestFixtures.buildMinecraftPickaxeHolders(pickHolder)
        val simulator = EnchantmentSeedSimulator(table)
        val pickStack = ItemStack(pickHolder)
        val bookStack = ItemStack(EnchantTestFixtures.directEnchantableHolder(Items.BOOK, 1))
        val seeds = intArrayOf(0, 17, -999123, 0x5A3C19F2, -0x22446688, Int.MAX_VALUE, Int.MIN_VALUE)

        for (xpSeed in seeds) {
            for (slot in 0 until SLOT_COUNT) {
                val xpCost = 8 + slot * 11
                val vanillaPickRng = RandomSource.create((xpSeed + slot).toLong())
                val vanillaPick = EnchantmentHelper.selectEnchantment(
                    vanillaPickRng, pickStack, xpCost, holders.stream(),
                )
                val kotlinPick = simulator.simulateSlot(xpSeed, slot, xpCost, EnchantTestFixtures.PICKAXE_PROFILE)
                assertEquals(
                    vanillaPick.map { it.enchantment().value().description().string to it.level() },
                    kotlinPick.enchants.map { it.displayName to it.level },
                    "pickaxe selectEnchantment mismatch seed=$xpSeed slot=$slot",
                )
                if (vanillaPick.isNotEmpty()) {
                    val expectedClue = vanillaPick[vanillaPickRng.nextInt(vanillaPick.size)]
                    assertEquals(expectedClue.level(), kotlinPick.clueLevel, "pickaxe clue level mismatch")
                    assertEquals(
                        expectedClue.enchantment().value().description().string,
                        table.byRegistryId[kotlinPick.clueRegistryId]?.displayName,
                        "pickaxe clue enchant mismatch",
                    )
                }

                val vanillaBookRng = RandomSource.create((xpSeed + slot).toLong())
                val vanillaBook = ArrayList(
                    EnchantmentHelper.selectEnchantment(vanillaBookRng, bookStack, xpCost, holders.stream())
                )
                if (vanillaBook.size > 1) {
                    vanillaBook.removeAt(vanillaBookRng.nextInt(vanillaBook.size))
                }
                val kotlinBook = simulator.simulateSlot(xpSeed, slot, xpCost, EnchantTestFixtures.BOOK_PROFILE)
                assertEquals(
                    vanillaBook.map { it.enchantment().value().description().string to it.level() },
                    kotlinBook.enchants.map { it.displayName to it.level },
                    "book selectEnchantment mismatch seed=$xpSeed slot=$slot",
                )
            }
        }
    }

    @Test
    fun `persistent BitSet narrows across Slot 0 swaps and bookshelf changes to one exact seed`() {
        val table = EnchantTestFixtures.createVanillaRegistryTable()
        val simulator = EnchantmentSeedSimulator(table)
        val trueXpSeed = -0x3C4D_9A1B

        val pkt1 = EnchantTestFixtures.observeFromTrueSeed(simulator, trueXpSeed, EnchantTestFixtures.BOOK_PROFILE, 0)
        val state1 = simulator.onNextEpochObservation(
            lower16 = pkt1.lower16,
            itemProfile = EnchantTestFixtures.BOOK_PROFILE,
            bookshelfCount = 0,
            costs = pkt1.costs,
            clueIds = pkt1.clueIds,
            clueLevels = pkt1.clueLevels,
            enable48BitSync = false,
        )
        assertEquals(trueXpSeed and 0xFFFF, state1.epochLower16)
        assertTrue(state1.survivingSeedCount in 1 until CANDIDATE_COUNT)

        val pkt2 = EnchantTestFixtures.observeFromTrueSeed(
            simulator, trueXpSeed, EnchantTestFixtures.PICKAXE_PROFILE, 15,
        )
        val state2 = simulator.onNextEpochObservation(
            lower16 = pkt2.lower16,
            itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelfCount = 15,
            costs = pkt2.costs,
            clueIds = pkt2.clueIds,
            clueLevels = pkt2.clueLevels,
            enable48BitSync = false,
        )
        assertTrue(state2.survivingSeedCount <= state1.survivingSeedCount)
        assertEquals(2, state2.observationCount)

        val finalState = EnchantTestFixtures.narrowSeedToExact(simulator, trueXpSeed, enable48BitSync = false)
        assertEquals(1, finalState.survivingSeedCount)
        assertEquals(trueXpSeed, finalState.lockedXpSeed)
        assertEquals(ServerEnchantMode.EXACT_SEED, finalState.serverMode)
        assertTrue(finalState.slotPredictions.any { it.exactComboCount == 1 })

        val preview = simulator.previewForItem(EnchantTestFixtures.GOLD_SWORD_PROFILE, 15)
        assertNotNull(preview)
        assertEquals(SLOT_COUNT, preview.size)
        for (slotPred in preview) {
            if (slotPred.xpCost > 0) {
                assertTrue(slotPred.enchantProbabilities.all { abs(it.probability - 1.0) < EPSILON })
            }
        }
    }

    @Test
    fun `exact probability distribution matches surviving seed frequencies when cardinality exceeds one`() {
        val table = EnchantTestFixtures.createVanillaRegistryTable()
        val simulator = EnchantmentSeedSimulator(table)
        val trueXpSeed = 0x1A2B_3C4D

        val pkt = EnchantTestFixtures.observeFromTrueSeed(simulator, trueXpSeed, EnchantTestFixtures.PICKAXE_PROFILE, 0)
        val state = simulator.onNextEpochObservation(
            lower16 = pkt.lower16,
            itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelfCount = 0,
            costs = pkt.costs,
            clueIds = pkt.clueIds,
            clueLevels = pkt.clueLevels,
            enable48BitSync = false,
        )
        assertTrue(state.survivingSeedCount > 1, "Expected multiple surviving seeds at 0 bookshelves")
        assertEquals(ServerEnchantMode.PROBABILITIES, state.serverMode)
        assertNull(state.lockedXpSeed)

        val allSurviving = simulator.sampleSurvivingSeeds(state.survivingSeedCount)
        assertEquals(state.survivingSeedCount, allSurviving.size)

        val slot2Pred = state.slotPredictions[2]
        assertTrue(slot2Pred.enchantProbabilities.isNotEmpty())
        assertTrue(slot2Pred.exactComboCount >= 1)

        val expectedCounts = HashMap<PredictedEnchant, Int>()
        for (seed in allSurviving) {
            val roll = simulator.simulateSlot(seed, 2, pkt.costs[2], EnchantTestFixtures.PICKAXE_PROFILE)
            for (enchant in roll.enchants) {
                expectedCounts[enchant] = (expectedCounts[enchant] ?: 0) + 1
            }
        }
        assertEquals(expectedCounts.size, slot2Pred.enchantProbabilities.size)
        for (entry in slot2Pred.enchantProbabilities) {
            val expectedProb = expectedCounts.getValue(entry.enchant).toDouble() / allSurviving.size.toDouble()
            assertTrue(abs(entry.probability - expectedProb) < EPSILON)
        }
        for (i in 0 until slot2Pred.enchantProbabilities.size - 1) {
            val curr = slot2Pred.enchantProbabilities[i]
            val next = slot2Pred.enchantProbabilities[i + 1]
            assertTrue(curr.probability >= next.probability - EPSILON)
        }
    }

    @Test
    fun `verifyEnchantOutcome flags CUSTOM_PLUGIN_OVERRIDE when zero seeds can produce result`() {
        val table = EnchantTestFixtures.createVanillaRegistryTable()
        val simulator = EnchantmentSeedSimulator(table)
        val trueXpSeed = 0x4E12_7788

        val pkt = EnchantTestFixtures.observeFromTrueSeed(
            simulator, trueXpSeed, EnchantTestFixtures.PICKAXE_PROFILE, 15,
        )
        simulator.onNextEpochObservation(
            lower16 = pkt.lower16,
            itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelfCount = 15,
            costs = pkt.costs,
            clueIds = pkt.clueIds,
            clueLevels = pkt.clueLevels,
            enable48BitSync = false,
        )

        val trueRoll = simulator.simulateSlot(trueXpSeed, 2, pkt.costs[2], EnchantTestFixtures.PICKAXE_PROFILE)
        val validMatch = simulator.verifyEnchantOutcome(
            itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelfCount = 15,
            clickedSlot = 2,
            xpCost = pkt.costs[2],
            finalEnchants = trueRoll.enchants.reversed(),
        )
        assertTrue(validMatch, "Order-independent genuine vanilla enchant must verify cleanly")
        assertTrue(simulator.serverMode != ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE)

        val impossiblePluginResult = listOf(
            PredictedEnchant("minecraft:silk_touch", "Silk Touch", 1),
            PredictedEnchant("minecraft:fortune", "Fortune", 3),
            PredictedEnchant("custom:telekinesis", "Telekinesis", 1),
        )
        val pluginMatch = simulator.verifyEnchantOutcome(
            itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelfCount = 15,
            clickedSlot = 2,
            xpCost = pkt.costs[2],
            finalEnchants = impossiblePluginResult,
        )
        assertFalse(pluginMatch)
        assertEquals(ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE, simulator.serverMode)
        assertNull(simulator.locked48BitSeed)
        assertNull(simulator.previewForItem(EnchantTestFixtures.PICKAXE_PROFILE, 15))
    }

    @Test
    fun `unreachable LCG transition with zero noise detects PAPER_SHARED_RNG while keeping probabilities`() {
        val table = EnchantTestFixtures.createVanillaRegistryTable()
        val simulator = EnchantmentSeedSimulator(table)
        val xpSeed1 = 0x2468_ACE0

        val locked1 = EnchantTestFixtures.narrowSeedToExact(simulator, xpSeed1, enable48BitSync = true)
        assertEquals(ServerEnchantMode.EXACT_SEED, locked1.serverMode)
        assertEquals(xpSeed1, locked1.lockedXpSeed)

        var paperSeed2 = 0x1357_9BDF
        while (true) {
            val mask = BitSet(CANDIDATE_COUNT).apply { set((paperSeed2 ushr 16) and 0xFFFF) }
            val hit = EnchantLookaheadScanner.crackTransition32(
                oldXpSeed = xpSeed1,
                newLower16 = paperSeed2 and 0xFFFF,
                survivingUpper16 = mask,
                maxSteps = 32,
            )
            if (hit == null && (paperSeed2 and 0xFFFF) != (xpSeed1 and 0xFFFF)) break
            paperSeed2 += 0x0001_0007
        }

        var state2 = EnchantTestFixtures.feedTrueEpoch(
            simulator = simulator,
            xpSeed = paperSeed2,
            profile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelves = 15,
            interveningNoise = 0,
            desiredTokens = listOf("efficiency", "fortune"),
        )
        if (state2.survivingSeedCount > 16) {
            state2 = EnchantTestFixtures.feedTrueEpoch(
                simulator = simulator,
                xpSeed = paperSeed2,
                profile = EnchantTestFixtures.GOLD_SWORD_PROFILE,
                bookshelves = 15,
                interveningNoise = 0,
                desiredTokens = listOf("efficiency", "fortune"),
            )
        }
        assertEquals(ServerEnchantMode.PAPER_SHARED_RNG, state2.serverMode)
        assertNull(state2.locked48BitSeed)
        assertTrue(state2.lookaheadHits.isEmpty(), "Lookahead must remain hidden in PAPER_SHARED_RNG")
        assertTrue(state2.survivingSeedCount >= 1)
        assertTrue(state2.slotPredictions.any { it.enchantProbabilities.isNotEmpty() })
    }

    @Test
    fun `vanilla 48-bit LCG crack syncs and 128-step beam tracker holds across Unbreaking and drop noise`() {
        val table = EnchantTestFixtures.createVanillaRegistryTable()
        val simulator = EnchantmentSeedSimulator(table)
        val serverPlayerRng = RandomSource.create(0x7F3A_192C_55D1L)

        val xpSeed1 = serverPlayerRng.nextInt()
        val epoch1 = EnchantTestFixtures.narrowSeedToExact(simulator, xpSeed1, enable48BitSync = true)
        assertEquals(ServerEnchantMode.EXACT_SEED, epoch1.serverMode)
        assertEquals(xpSeed1, epoch1.lockedXpSeed)

        repeat(3) { serverPlayerRng.nextFloat() }
        val xpSeed2 = serverPlayerRng.nextInt()
        var progressUpdates = 0
        val epoch2 = EnchantTestFixtures.feedTrueEpochUntilSynced(
            simulator = simulator,
            xpSeed = xpSeed2,
            interveningNoise = 3,
            desiredTokens = listOf("efficiency", "fortune 3", "silk touch", "sharpness", "looting"),
            progressCallback = { _, _ -> progressUpdates++ },
        )
        assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, epoch2.serverMode)
        assertEquals(xpSeed2, epoch2.lockedXpSeed)
        assertNotNull(epoch2.locked48BitSeed)
        assertEquals(4, epoch2.beamStepOffset)
        assertTrue(progressUpdates > 0)
        assertTrue(epoch2.lookaheadHits.isNotEmpty())

        // Simulate 42 Unbreaking/drop/XP RNG calls (> 32, within 128-step passive beam).
        val probeLcg = JavaLcg48().apply { setRawState(epoch2.locked48BitSeed!!) }
        repeat(42) { assertEquals(serverPlayerRng.nextInt(), probeLcg.nextInt()) }
        val xpSeed3 = serverPlayerRng.nextInt()
        assertEquals(xpSeed3, probeLcg.nextInt())

        val epoch3 = EnchantTestFixtures.feedTrueEpoch(
            simulator = simulator,
            xpSeed = xpSeed3,
            profile = EnchantTestFixtures.PICKAXE_PROFILE,
            bookshelves = 15,
            interveningNoise = 42,
            desiredTokens = listOf("efficiency"),
        )
        assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, epoch3.serverMode)
        assertEquals(xpSeed3, epoch3.lockedXpSeed)
        assertEquals(43, epoch3.beamStepOffset)

        // Second drift wave of 75 calls (stepOffset = 76 <= 128) must still hold passive beam sync.
        repeat(75) { serverPlayerRng.nextFloat() }
        val xpSeed4 = serverPlayerRng.nextInt()
        val epoch4 = EnchantTestFixtures.feedTrueEpoch(
            simulator = simulator,
            xpSeed = xpSeed4,
            profile = EnchantTestFixtures.GOLD_SWORD_PROFILE,
            bookshelves = 15,
            interveningNoise = 75,
        )
        assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, epoch4.serverMode)
        assertEquals(xpSeed4, epoch4.lockedXpSeed)
        assertEquals(76, epoch4.beamStepOffset)
    }

    @Nested
    inner class SessionAndGuardTests {

        @Test
        fun `narrowMask preserves valid BitSet on impossible observation and recovered resets 48-bit lock`() {
            val table = EnchantTestFixtures.createVanillaRegistryTable()
            val simulator = EnchantmentSeedSimulator(table)
            val serverPlayerRng = RandomSource.create(0x55AA_33CC_1122L)

            val xpSeed1 = serverPlayerRng.nextInt()
            EnchantTestFixtures.narrowSeedToExact(simulator, xpSeed1, enable48BitSync = true)
            val xpSeed2 = serverPlayerRng.nextInt()
            val synced = EnchantTestFixtures.feedTrueEpochUntilSynced(simulator = simulator, xpSeed = xpSeed2)
            assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, synced.serverMode)
            assertNotNull(synced.locked48BitSeed)
            val obsBefore = synced.observationCount

            // Impossible observation in the same epoch must NOT wipe the valid BitSet or 48-bit lock.
            val afterImpossible = simulator.onNextEpochObservation(
                lower16 = xpSeed2.toShort().toInt(),
                itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
                bookshelfCount = 15,
                costs = intArrayOf(99, 99, 99),
                clueIds = intArrayOf(999, 999, 999),
                clueLevels = intArrayOf(99, 99, 99),
                enable48BitSync = true,
            )
            assertEquals(1, afterImpossible.survivingSeedCount)
            assertEquals(xpSeed2, afterImpossible.lockedXpSeed)
            assertEquals(obsBefore, afterImpossible.observationCount)
            assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, afterImpossible.serverMode)

            // Valid observation from a DIFFERENT upper16 (same lower16) triggers recovery and drops 48-bit lock.
            val differentUpperSeed = ((xpSeed2 ushr 16) xor 0x1234) shl 16 or (xpSeed2 and 0xFFFF)
            val recoveredState = EnchantTestFixtures.feedTrueEpoch(
                simulator = simulator, xpSeed = differentUpperSeed,
                profile = EnchantTestFixtures.PICKAXE_PROFILE, bookshelves = 15,
            )
            assertTrue(recoveredState.survivingSeedCount >= 1)
            assertNull(recoveredState.locked48BitSeed)
            assertEquals(0, recoveredState.beamStepOffset)
            assertTrue(recoveredState.serverMode != ServerEnchantMode.VANILLA_48BIT_SYNC)
            assertTrue(recoveredState.lookaheadHits.isEmpty())
        }

        @Test
        fun `high cardinality BitSet defers 48-bit crack until narrowed to 16 or fewer seeds`() {
            val table = EnchantTestFixtures.createVanillaRegistryTable()
            val simulator = EnchantmentSeedSimulator(table)
            val serverPlayerRng = RandomSource.create(0x9876_5432_10FCL)

            val xpSeed1 = serverPlayerRng.nextInt()
            val epoch1 = EnchantTestFixtures.narrowSeedToExact(simulator, xpSeed1, enable48BitSync = true)
            assertEquals(ServerEnchantMode.EXACT_SEED, epoch1.serverMode)

            // At 0 bookshelves on a Book, many upper16 candidates survive (> 16).
            val xpSeed2 = serverPlayerRng.nextInt()
            val deferred = EnchantTestFixtures.feedTrueEpoch(
                simulator = simulator, xpSeed = xpSeed2,
                profile = EnchantTestFixtures.BOOK_PROFILE, bookshelves = 0,
            )
            assertTrue(deferred.survivingSeedCount > 16, "Expected > 16 candidates at 0 bookshelves on Book")
            assertNull(deferred.locked48BitSeed, "48-bit crack must defer while cardinality > 16")
            assertEquals(ServerEnchantMode.PROBABILITIES, deferred.serverMode)
            assertTrue(deferred.lookaheadHits.isEmpty())

            // Narrowing in the SAME epoch via Slot 0 swap to Pickaxe at 15 bookshelves unlocks the deferred crack.
            val unlocked = EnchantTestFixtures.feedTrueEpoch(
                simulator = simulator, xpSeed = xpSeed2,
                profile = EnchantTestFixtures.PICKAXE_PROFILE, bookshelves = 15,
            )
            assertEquals(ServerEnchantMode.VANILLA_48BIT_SYNC, unlocked.serverMode)
            assertEquals(xpSeed2, unlocked.lockedXpSeed)
            assertNotNull(unlocked.locked48BitSeed)
            assertEquals(1, unlocked.beamStepOffset)
        }

        @Test
        fun `session clear cancels stale async jobs preserves plugin mode and bookshelf updates keep BitSet`() {
            val table = EnchantTestFixtures.createVanillaRegistryTable()
            val helperSim = EnchantmentSeedSimulator(table)
            val trueSeed = 0x3141_5926
            val pkt = EnchantTestFixtures.observeFromTrueSeed(
                helperSim, trueSeed, EnchantTestFixtures.PICKAXE_PROFILE, 15,
            )

            EnchantPredictorSession.reset()
            try {
                val coord = EnchantPredictorSession.coordinator
                coord.submitObservation(
                    registry = table, lower16 = pkt.lower16 and 0xFFFF,
                    itemProfile = EnchantTestFixtures.PICKAXE_PROFILE, shelves = 15,
                    costs = pkt.costs, clueIds = pkt.clueIds, clueLevels = pkt.clueLevels,
                    enable48BitSync = false, desiredTokens = emptyList(),
                )
                coord.awaitWorkerForTest()
                val seedsBeforeBookshelf = EnchantPredictorSession.state.survivingSeedCount
                assertTrue(seedsBeforeBookshelf >= 1)
                assertTrue(EnchantPredictorSession.state.slotPredictions.isNotEmpty())

                // Lightweight bookshelf update must not wipe BitSet or slot predictions.
                EnchantPredictorSession.updateBookshelfCount(9)
                assertEquals(9, EnchantPredictorSession.state.bookshelfCount)
                assertEquals(seedsBeforeBookshelf, EnchantPredictorSession.state.survivingSeedCount)
                assertTrue(EnchantPredictorSession.state.slotPredictions.isNotEmpty())

                // Clearing Slot 0 immediately after submitting an observation cancels stale worker overwrite.
                val genBefore = coord.currentGeneration
                coord.submitObservation(
                    registry = table, lower16 = pkt.lower16 and 0xFFFF,
                    itemProfile = EnchantTestFixtures.GOLD_SWORD_PROFILE, shelves = 9,
                    costs = pkt.costs, clueIds = pkt.clueIds, clueLevels = pkt.clueLevels,
                    enable48BitSync = false, desiredTokens = emptyList(),
                )
                coord.onClearedOrZeroCost(table, pkt.lower16 and 0xFFFF, 9)
                coord.awaitWorkerForTest()
                assertTrue(coord.currentGeneration > genBefore + 1)
                assertTrue(EnchantPredictorSession.state.slotPredictions.isEmpty())
                assertFalse(EnchantPredictorSession.state.isWorking)

                // CUSTOM_PLUGIN_OVERRIDE label must survive post-enchant zero-cost clearing until reset().
                coord.submitVerifyOutcome(
                    registry = table, itemProfile = EnchantTestFixtures.PICKAXE_PROFILE,
                    bookshelfCount = 15, slotIndex = 2, xpCost = pkt.costs[2],
                    appliedEnchants = listOf(PredictedEnchant("custom:impossible", "Impossible", 9)),
                )
                coord.awaitWorkerForTest()
                assertEquals(ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE, EnchantPredictorSession.state.serverMode)
                coord.onClearedOrZeroCost(table, pkt.lower16 and 0xFFFF, 9)
                assertEquals(ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE, EnchantPredictorSession.state.serverMode)
                assertEquals(
                    ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE.label,
                    EnchantPredictorSession.state.activityLabel,
                )
            } finally {
                EnchantPredictorSession.reset()
                EnchantPredictorSession.coordinator.awaitWorkerForTest()
            }
        }

        @Test
        fun `matchesAnyClause rejects delimiter-only queries and preview cache avoids recomputation`() {
            val sampleEnchants = listOf(
                PredictedEnchant("minecraft:efficiency", "Efficiency", 4),
                PredictedEnchant("minecraft:unbreaking", "Unbreaking", 3),
            )
            assertFalse(EnchantLookaheadScanner.matchesAnyClause(sampleEnchants, listOf("+")))
            assertFalse(
                EnchantLookaheadScanner.matchesAnyClause(
                    sampleEnchants,
                    EnchantLookaheadScanner.parseDesiredTokens(", +"),
                )
            )
            assertFalse(
                EnchantLookaheadScanner.matchesAnyClause(
                    sampleEnchants,
                    EnchantLookaheadScanner.parseDesiredTokens("mending, + & "),
                )
            )
            assertTrue(
                EnchantLookaheadScanner.matchesAnyClause(
                    sampleEnchants,
                    EnchantLookaheadScanner.parseDesiredTokens("efficiency 4 + unbreaking 3"),
                )
            )

            val table = EnchantTestFixtures.createVanillaRegistryTable()
            val helperSim = EnchantmentSeedSimulator(table)
            val trueSeed = 0x2718_2818
            val pkt = EnchantTestFixtures.observeFromTrueSeed(
                helperSim, trueSeed, EnchantTestFixtures.PICKAXE_PROFILE, 15,
            )

            EnchantPredictorSession.reset()
            try {
                val coord = EnchantPredictorSession.coordinator
                coord.submitObservation(
                    registry = table, lower16 = pkt.lower16 and 0xFFFF,
                    itemProfile = EnchantTestFixtures.PICKAXE_PROFILE, shelves = 15,
                    costs = pkt.costs, clueIds = pkt.clueIds, clueLevels = pkt.clueLevels,
                    enable48BitSync = false, desiredTokens = emptyList(),
                )
                coord.awaitWorkerForTest()

                val key = ItemProfileCacheKey("minecraft:golden_sword", 22, false)
                val beforeCalls = coord.previewCache.computeCount
                val first = coord.previewItem(key) { EnchantTestFixtures.GOLD_SWORD_PROFILE }
                val second = coord.previewItem(key) { EnchantTestFixtures.GOLD_SWORD_PROFILE }
                assertNotNull(first)
                assertEquals(first, second)
                assertEquals(beforeCalls + 1, coord.previewCache.computeCount, "Second hover must hit LRU cache")

                // Bookshelf update creates a new snapshot identity, invalidating the hover cache.
                EnchantPredictorSession.updateBookshelfCount(7)
                val afterShelfChange = coord.previewItem(key) { EnchantTestFixtures.GOLD_SWORD_PROFILE }
                assertNotNull(afterShelfChange)
                assertEquals(beforeCalls + 2, coord.previewCache.computeCount)
            } finally {
                EnchantPredictorSession.reset()
                EnchantPredictorSession.coordinator.awaitWorkerForTest()
            }
        }
    }
}
