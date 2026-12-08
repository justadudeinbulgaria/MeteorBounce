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
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.BitSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal const val CANDIDATE_COUNT = 65536
internal const val SLOT_COUNT = 3

private const val MAX_BOOKSHELVES = 15
private const val LCG_MULTIPLIER = 0x5DEECE66DL
private const val LCG_INCREMENT = 0xBL
private const val LCG_MASK48 = (1L shl 48) - 1L
private const val FLOAT_MULTIPLIER = 5.9604645E-8f
private const val LOWER16_MASK = 0xFFFF
private const val UINT32_MASK = 0xFFFFFFFFL
private const val CRACK_MAX_STEPS = 32
private const val MAX_CRACK_CANDIDATES = 16
private const val BEAM_MAX_STEPS = 128
private const val DEFAULT_LOOKAHEAD_ROLLS = 16
private const val BLANK_QUERY_LOOKAHEAD_ROLLS = 6
private const val MAX_EXACT_DISTRIBUTION_SEEDS = 2048
private const val DEFAULT_PREVIEW_SEEDS = 32
private const val MAX_PREVIEW_CACHE_ENTRIES = 32
private const val PROGRESS_STRIDE = 4096

/**
 * Exact zero-allocation 48-bit Java LCG matching MC 26.2 `LegacyRandomSource` / `BitRandomSource`
 * bit-for-bit across all platforms.
 */
class JavaLcg48(initialSeed: Long = 0L) {

    private var state: Long = (initialSeed xor LCG_MULTIPLIER) and LCG_MASK48

    val rawState: Long
        get() = state

    fun setSeed(seed: Long) {
        state = (seed xor LCG_MULTIPLIER) and LCG_MASK48
    }

    fun setRawState(raw: Long) {
        state = raw and LCG_MASK48
    }

    fun advanceStep(): Long {
        state = (state * LCG_MULTIPLIER + LCG_INCREMENT) and LCG_MASK48
        return state
    }

    fun next(bits: Int): Int {
        state = (state * LCG_MULTIPLIER + LCG_INCREMENT) and LCG_MASK48
        return (state ushr (48 - bits)).toInt()
    }

    fun nextInt(): Int = next(32)

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "Bound must be positive" }
        if ((bound and (bound - 1)) == 0) {
            return ((bound.toLong() * next(31).toLong()) ushr 31).toInt()
        }
        var bits: Int
        var value: Int
        do {
            bits = next(31)
            value = bits % bound
        } while (bits - value + (bound - 1) < 0)
        return value
    }

    fun nextFloat(): Float = next(24).toFloat() * FLOAT_MULTIPLIER
}

/**
 * Exact vanilla roll output for a single enchanting table slot.
 */
data class SimulatedSlotRoll(
    val enchants: List<PredictedEnchant>,
    val clueRegistryId: Int,
    val clueLevel: Int,
)

/**
 * Pre-filtered enchanting table pool for one [ItemEnchantProfile] with O(1) symmetric
 * incompatibility checks.
 */
internal class PreparedItemPool(
    val specs: List<EnchantSpec>,
    val incompatible: Array<BooleanArray>,
)

/**
 * Pure-Kotlin MC 26.2 enchanting table simulation matching `EnchantmentMenu` and
 * `EnchantmentHelper` bytecode bit-for-bit.
 */
internal object EnchantmentRollMath {

    private val EMPTY_ROLL = SimulatedSlotRoll(emptyList(), -1, -1)

    fun preparePool(registry: EnchantRegistryTable, itemProfile: ItemEnchantProfile): PreparedItemPool {
        val specs = if (itemProfile.isBook) {
            registry.entries
        } else {
            registry.entries.filter { it.id in itemProfile.supportedEnchantIds }
        }
        val size = specs.size
        val incompatible = Array(size) { BooleanArray(size) }
        for (i in 0 until size) {
            incompatible[i][i] = true
            val specI = specs[i]
            for (j in i + 1 until size) {
                val specJ = specs[j]
                if (specJ.id in specI.incompatibleIds || specI.id in specJ.incompatibleIds) {
                    incompatible[i][j] = true
                    incompatible[j][i] = true
                }
            }
        }
        return PreparedItemPool(specs = specs, incompatible = incompatible)
    }

    fun computeEnchantmentCost(rng: JavaLcg48, slot: Int, bookshelves: Int, enchantability: Int): Int {
        if (enchantability <= 0) return 0
        val clamped = bookshelves.coerceIn(0, MAX_BOOKSHELVES)
        val base = rng.nextInt(8) + 1 + (clamped shr 1) + rng.nextInt(clamped + 1)
        return when (slot) {
            0 -> maxOf(base / 3, 1)
            1 -> base * 2 / 3 + 1
            else -> maxOf(base, clamped * 2)
        }
    }

    fun computeSlotCosts(
        xpSeed: Int,
        bookshelves: Int,
        enchantability: Int,
        rng: JavaLcg48,
        outCosts: IntArray,
    ) {
        rng.setSeed(xpSeed.toLong())
        for (slot in 0 until SLOT_COUNT) {
            val cost = computeEnchantmentCost(rng, slot, bookshelves, enchantability)
            outCosts[slot] = if (cost < slot + 1) 0 else cost
        }
    }

    fun simulateSlot(
        xpSeed: Int,
        slotIndex: Int,
        xpCost: Int,
        itemProfile: ItemEnchantProfile,
        pool: PreparedItemPool,
        rng: JavaLcg48,
    ): SimulatedSlotRoll {
        if (xpCost <= 0 || itemProfile.enchantability <= 0 || pool.specs.isEmpty()) return EMPTY_ROLL

        rng.setSeed((xpSeed + slotIndex).toLong())
        val halfBound = itemProfile.enchantability / 4 + 1
        val rawLevel = xpCost + 1 + rng.nextInt(halfBound) + rng.nextInt(halfBound)
        val amp = (rng.nextFloat() + rng.nextFloat() - 1.0f) * 0.15f
        val modifiedLevel = Math.round(rawLevel.toFloat() + rawLevel.toFloat() * amp).coerceIn(1, Int.MAX_VALUE)

        val maxSize = pool.specs.size
        val availSpecs = IntArray(maxSize)
        val availLevels = IntArray(maxSize)
        val availCount = collectAvailable(modifiedLevel, pool.specs, availSpecs, availLevels)
        if (availCount == 0) return EMPTY_ROLL

        val chosenSpecs = IntArray(maxSize)
        val chosenLevels = IntArray(maxSize)
        var chosenCount = rollChosenEnchantments(
            rng = rng,
            initialLevel = modifiedLevel,
            pool = pool,
            availSpecs = availSpecs,
            availLevels = availLevels,
            initialAvailCount = availCount,
            chosenSpecs = chosenSpecs,
            chosenLevels = chosenLevels,
        )
        if (itemProfile.isBook && chosenCount > 1) {
            val removeIdx = rng.nextInt(chosenCount)
            for (i in removeIdx until chosenCount - 1) {
                chosenSpecs[i] = chosenSpecs[i + 1]
                chosenLevels[i] = chosenLevels[i + 1]
            }
            chosenCount--
        }
        if (chosenCount == 0) return EMPTY_ROLL

        val clueIndex = rng.nextInt(chosenCount)
        val enchants = List(chosenCount) { idx ->
            val spec = pool.specs[chosenSpecs[idx]]
            PredictedEnchant(id = spec.id, displayName = spec.displayName, level = chosenLevels[idx])
        }
        return SimulatedSlotRoll(
            enchants = enchants,
            clueRegistryId = pool.specs[chosenSpecs[clueIndex]].registryId,
            clueLevel = chosenLevels[clueIndex],
        )
    }

    fun computeSlotPredictions(
        registry: EnchantRegistryTable,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        sampledSeeds: IntArray,
        observedCosts: IntArray?,
        observedClueIds: IntArray?,
        observedClueLevels: IntArray?,
    ): List<SlotPrediction> {
        if (sampledSeeds.isEmpty()) return emptyList()
        val pool = preparePool(registry, itemProfile)
        val rng = JavaLcg48()
        val tmpCosts = IntArray(SLOT_COUNT)
        val accumulators = Array(SLOT_COUNT) { SlotAccumulator() }

        for (xpSeed in sampledSeeds) {
            computeSlotCosts(
                xpSeed = xpSeed,
                bookshelves = bookshelfCount,
                enchantability = itemProfile.enchantability,
                rng = rng,
                outCosts = tmpCosts,
            )
            for (slot in 0 until SLOT_COUNT) {
                val slotCost = observedCosts?.get(slot) ?: tmpCosts[slot]
                if (slotCost <= 0) continue
                val roll = simulateSlot(
                    xpSeed = xpSeed,
                    slotIndex = slot,
                    xpCost = slotCost,
                    itemProfile = itemProfile,
                    pool = pool,
                    rng = rng,
                )
                accumulators[slot].record(slotCost, roll)
            }
        }

        val totalSeeds = sampledSeeds.size.toDouble()
        return List(SLOT_COUNT) { slot ->
            accumulators[slot].toPrediction(
                slotIndex = slot,
                totalSeeds = totalSeeds,
                registry = registry,
                observedCost = observedCosts?.get(slot),
                observedClueId = observedClueIds?.get(slot),
                observedClueLevel = observedClueLevels?.get(slot),
            )
        }
    }

    fun enchantSetEquals(predicted: List<PredictedEnchant>, actual: List<PredictedEnchant>): Boolean {
        if (predicted.size != actual.size) return false
        val predictedMap = HashMap<String, Int>(predicted.size)
        for (item in predicted) {
            predictedMap[item.id] = item.level
        }
        val actualMap = HashMap<String, Int>(actual.size)
        for (item in actual) {
            actualMap[item.id] = item.level
        }
        return predictedMap.size == predicted.size &&
            actualMap.size == actual.size &&
            predictedMap == actualMap
    }

    @Suppress("LongParameterList")
    private fun rollChosenEnchantments(
        rng: JavaLcg48,
        initialLevel: Int,
        pool: PreparedItemPool,
        availSpecs: IntArray,
        availLevels: IntArray,
        initialAvailCount: Int,
        chosenSpecs: IntArray,
        chosenLevels: IntArray,
    ): Int {
        var availCount = initialAvailCount
        var modifiedLevel = initialLevel
        var chosenCount = 0

        val firstPick = pickWeighted(rng, availSpecs, availCount, pool.specs)
        if (firstPick >= 0) {
            chosenSpecs[0] = availSpecs[firstPick]
            chosenLevels[0] = availLevels[firstPick]
            chosenCount = 1
        }

        while (rng.nextInt(50) <= modifiedLevel) {
            if (chosenCount > 0) {
                availCount = filterIncompatible(
                    availSpecs = availSpecs,
                    availLevels = availLevels,
                    availCount = availCount,
                    lastSpecIdx = chosenSpecs[chosenCount - 1],
                    incompatible = pool.incompatible,
                )
            }
            if (availCount == 0) break
            val nextPick = pickWeighted(rng, availSpecs, availCount, pool.specs)
            if (nextPick >= 0) {
                chosenSpecs[chosenCount] = availSpecs[nextPick]
                chosenLevels[chosenCount] = availLevels[nextPick]
                chosenCount++
            }
            modifiedLevel /= 2
        }
        return chosenCount
    }

    private fun collectAvailable(
        modifiedLevel: Int,
        specs: List<EnchantSpec>,
        outSpecs: IntArray,
        outLevels: IntArray,
    ): Int {
        var count = 0
        for (i in specs.indices) {
            val spec = specs[i]
            for (lvl in spec.maxLevel downTo 1) {
                if (modifiedLevel >= spec.minCost(lvl) && modifiedLevel <= spec.maxCost(lvl)) {
                    outSpecs[count] = i
                    outLevels[count] = lvl
                    count++
                    break
                }
            }
        }
        return count
    }

    private fun pickWeighted(
        rng: JavaLcg48,
        availSpecs: IntArray,
        availCount: Int,
        specs: List<EnchantSpec>,
    ): Int {
        var totalWeight = 0
        for (i in 0 until availCount) {
            totalWeight += specs[availSpecs[i]].weight
        }
        if (totalWeight <= 0) return -1
        var roll = rng.nextInt(totalWeight)
        for (i in 0 until availCount) {
            roll -= specs[availSpecs[i]].weight
            if (roll < 0) return i
        }
        return -1
    }

    private fun filterIncompatible(
        availSpecs: IntArray,
        availLevels: IntArray,
        availCount: Int,
        lastSpecIdx: Int,
        incompatible: Array<BooleanArray>,
    ): Int {
        var write = 0
        val row = incompatible[lastSpecIdx]
        for (read in 0 until availCount) {
            val candIdx = availSpecs[read]
            if (!row[candIdx]) {
                availSpecs[write] = candIdx
                availLevels[write] = availLevels[read]
                write++
            }
        }
        return write
    }

    private class SlotAccumulator {
        private val combos = HashSet<List<PredictedEnchant>>()
        private val enchantCounts = LinkedHashMap<PredictedEnchant, Int>()
        private val costCounts = LinkedHashMap<Int, Int>()
        private val clueCounts = LinkedHashMap<Pair<Int, Int>, Int>()

        fun record(cost: Int, roll: SimulatedSlotRoll) {
            costCounts[cost] = (costCounts[cost] ?: 0) + 1
            if (roll.clueRegistryId >= 0) {
                val clueKey = roll.clueRegistryId to roll.clueLevel
                clueCounts[clueKey] = (clueCounts[clueKey] ?: 0) + 1
            }
            if (roll.enchants.isEmpty()) return
            val canonical = roll.enchants.sortedWith(
                compareBy<PredictedEnchant> { it.id }.thenBy { it.level }
            )
            combos.add(canonical)
            for (enchant in roll.enchants) {
                enchantCounts[enchant] = (enchantCounts[enchant] ?: 0) + 1
            }
        }

        fun toPrediction(
            slotIndex: Int,
            totalSeeds: Double,
            registry: EnchantRegistryTable,
            observedCost: Int?,
            observedClueId: Int?,
            observedClueLevel: Int?,
        ): SlotPrediction {
            val resolvedCost = observedCost ?: costCounts.maxByOrNull { it.value }?.key ?: 0
            if (resolvedCost <= 0) {
                return SlotPrediction(
                    slotIndex = slotIndex,
                    xpCost = 0,
                    clueName = null,
                    clueLevel = -1,
                    enchantProbabilities = emptyList(),
                    exactComboCount = 0,
                )
            }
            val topClue = clueCounts.maxByOrNull { it.value }?.key
            val resolvedClueId = observedClueId ?: topClue?.first ?: -1
            val resolvedClueLevel = observedClueLevel ?: topClue?.second ?: -1
            val clueName = if (resolvedClueId >= 0) registry.byRegistryId[resolvedClueId]?.displayName else null

            val probs = ArrayList<EnchantProbability>(enchantCounts.size)
            for ((enchant, count) in enchantCounts) {
                probs.add(
                    EnchantProbability(
                        enchant = enchant,
                        probability = (count.toDouble() / totalSeeds).coerceIn(0.0, 1.0),
                    )
                )
            }
            probs.sortWith(
                compareByDescending<EnchantProbability> { it.probability }
                    .thenBy { it.enchant.displayName }
                    .thenByDescending { it.enchant.level }
            )
            return SlotPrediction(
                slotIndex = slotIndex,
                xpCost = resolvedCost,
                clueName = clueName,
                clueLevel = resolvedClueLevel,
                enchantProbabilities = probs,
                exactComboCount = combos.size,
            )
        }
    }
}

/**
 * Outcome of [EnchantmentCandidateFilter.narrowMask].
 */
internal data class NarrowResult(
    val recovered: Boolean,
    val ignoredImpossible: Boolean,
)

/**
 * Two-phase `BitSet(65536)` candidate filtering (costs first, clues second) and outcome checks.
 */
internal object EnchantmentCandidateFilter {

    @Suppress("LongParameterList")
    fun narrowMask(
        survivingUpper16: BitSet,
        hasPriorObservations: Boolean,
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        pool: PreparedItemPool,
        progressCallback: (String, Float) -> Unit,
    ): NarrowResult {
        val filtered = filterObservationMask(
            sourceMask = survivingUpper16,
            lower16 = lower16,
            itemProfile = itemProfile,
            bookshelfCount = bookshelfCount,
            costs = costs,
            clueIds = clueIds,
            clueLevels = clueLevels,
            pool = pool,
            progressCallback = progressCallback,
        )
        if (filtered.isEmpty && hasPriorObservations) {
            val fullMask = BitSet(CANDIDATE_COUNT).apply { set(0, CANDIDATE_COUNT) }
            val recovered = filterObservationMask(
                sourceMask = fullMask,
                lower16 = lower16,
                itemProfile = itemProfile,
                bookshelfCount = bookshelfCount,
                costs = costs,
                clueIds = clueIds,
                clueLevels = clueLevels,
                pool = pool,
                progressCallback = progressCallback,
            )
            if (!recovered.isEmpty) {
                survivingUpper16.clear()
                survivingUpper16.or(recovered)
                return NarrowResult(recovered = true, ignoredImpossible = false)
            }
            if (!survivingUpper16.isEmpty) {
                return NarrowResult(recovered = false, ignoredImpossible = true)
            }
        }
        survivingUpper16.and(filtered)
        return NarrowResult(recovered = false, ignoredImpossible = false)
    }

    @Suppress("LongParameterList")
    fun filterObservationMask(
        sourceMask: BitSet,
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        pool: PreparedItemPool,
        progressCallback: (String, Float) -> Unit,
    ): BitSet {
        val result = BitSet(CANDIDATE_COUNT)
        val rng = JavaLcg48()
        val tmpCosts = IntArray(SLOT_COUNT)
        val reportProgress = sourceMask.cardinality() >= PROGRESS_STRIDE * 2
        var tested = 0

        var upper = sourceMask.nextSetBit(0)
        while (upper >= 0) {
            if (reportProgress && (tested and (PROGRESS_STRIDE - 1)) == 0) {
                progressCallback("Sweeping 65,536 seeds...", upper.toFloat() / CANDIDATE_COUNT.toFloat())
            }
            tested++
            val xpSeed = (upper shl 16) or lower16
            EnchantmentRollMath.computeSlotCosts(
                xpSeed = xpSeed,
                bookshelves = bookshelfCount,
                enchantability = itemProfile.enchantability,
                rng = rng,
                outCosts = tmpCosts,
            )
            if (tmpCosts[0] == costs[0] && tmpCosts[1] == costs[1] && tmpCosts[2] == costs[2] &&
                matchesAllClues(
                    xpSeed = xpSeed,
                    costs = costs,
                    clueIds = clueIds,
                    clueLevels = clueLevels,
                    itemProfile = itemProfile,
                    pool = pool,
                    rng = rng,
                )
            ) {
                result.set(upper)
            }
            upper = sourceMask.nextSetBit(upper + 1)
        }
        return result
    }

    @Suppress("LongParameterList")
    fun filterOutcomeMask(
        sourceMask: BitSet,
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        clickedSlot: Int,
        xpCost: Int,
        finalEnchants: List<PredictedEnchant>,
        pool: PreparedItemPool,
    ): BitSet {
        val matched = BitSet(CANDIDATE_COUNT)
        val rng = JavaLcg48()
        val tmpCosts = IntArray(SLOT_COUNT)

        var upper = sourceMask.nextSetBit(0)
        while (upper >= 0) {
            val xpSeed = (upper shl 16) or lower16
            EnchantmentRollMath.computeSlotCosts(
                xpSeed = xpSeed,
                bookshelves = bookshelfCount,
                enchantability = itemProfile.enchantability,
                rng = rng,
                outCosts = tmpCosts,
            )
            if (tmpCosts[clickedSlot] == xpCost) {
                val roll = EnchantmentRollMath.simulateSlot(
                    xpSeed = xpSeed,
                    slotIndex = clickedSlot,
                    xpCost = xpCost,
                    itemProfile = itemProfile,
                    pool = pool,
                    rng = rng,
                )
                if (EnchantmentRollMath.enchantSetEquals(roll.enchants, finalEnchants)) {
                    matched.set(upper)
                }
            }
            upper = sourceMask.nextSetBit(upper + 1)
        }
        return matched
    }

    private fun matchesAllClues(
        xpSeed: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        itemProfile: ItemEnchantProfile,
        pool: PreparedItemPool,
        rng: JavaLcg48,
    ): Boolean {
        for (slot in 0 until SLOT_COUNT) {
            val slotCost = costs[slot]
            if (slotCost <= 0) continue
            val roll = EnchantmentRollMath.simulateSlot(
                xpSeed = xpSeed,
                slotIndex = slot,
                xpCost = slotCost,
                itemProfile = itemProfile,
                pool = pool,
                rng = rng,
            )
            if (roll.clueRegistryId != clueIds[slot] || roll.clueLevel != clueLevels[slot]) {
                return false
            }
        }
        return true
    }
}

/**
 * 48-bit player LCG state recovery (`2^16 * 32`), 128-step passive beam tracking,
 * and multi-roll lookahead query evaluation.
 */
internal object EnchantLookaheadScanner {

    data class LcgMatch(
        val state48: Long,
        val xpSeed: Int,
        val stepOffset: Int,
        val unique: Boolean,
    )

    private val ROMAN_LEVELS = mapOf(
        "i" to 1,
        "ii" to 2,
        "iii" to 3,
        "iv" to 4,
        "v" to 5,
    )

    fun trackBeam128(
        locked48BitSeed: Long,
        newLower16: Int,
        survivingUpper16: BitSet,
    ): LcgMatch? {
        var state = locked48BitSeed and LCG_MASK48
        for (step in 1..BEAM_MAX_STEPS) {
            state = (state * LCG_MULTIPLIER + LCG_INCREMENT) and LCG_MASK48
            val candidateXpSeed = (state ushr 16).toInt()
            if ((candidateXpSeed and LOWER16_MASK) == newLower16 &&
                survivingUpper16.get((candidateXpSeed ushr 16) and LOWER16_MASK)
            ) {
                return LcgMatch(
                    state48 = state,
                    xpSeed = candidateXpSeed,
                    stepOffset = step,
                    unique = true,
                )
            }
        }
        return null
    }

    fun crackTransition32(
        oldXpSeed: Int,
        newLower16: Int,
        survivingUpper16: BitSet,
        maxSteps: Int = CRACK_MAX_STEPS,
        progressCallback: (String, Float) -> Unit = { _, _ -> },
    ): LcgMatch? {
        val base48 = (oldXpSeed.toLong() and UINT32_MASK) shl 16
        val search = CrackSearchState()
        for (low16 in 0 until CANDIDATE_COUNT) {
            if ((low16 and (PROGRESS_STRIDE - 1)) == 0) {
                progressCallback("Syncing 48-bit LCG...", low16.toFloat() / CANDIDATE_COUNT.toFloat())
            }
            search.probeLow16(
                startState = base48 or low16.toLong(),
                newLower16 = newLower16,
                survivingUpper16 = survivingUpper16,
                maxSteps = maxSteps,
            )
        }
        return search.toMatchOrNull()
    }

    fun parseDesiredTokens(query: String): List<String> {
        if (query.isBlank()) return emptyList()
        val parts = query.split(',', ';', '|')
        val result = ArrayList<String>(parts.size)
        for (raw in parts) {
            val cleaned = raw.trim().lowercase(Locale.ROOT)
            if (cleaned.isNotEmpty()) {
                result.add(cleaned)
            }
        }
        return result
    }

    fun computeLookaheadHits(
        registry: EnchantRegistryTable,
        locked48BitSeed: Long,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        desiredTokens: List<String>,
        maxRolls: Int = DEFAULT_LOOKAHEAD_ROLLS,
    ): List<LookaheadHit> {
        val pool = EnchantmentRollMath.preparePool(registry, itemProfile)
        if (pool.specs.isEmpty()) return emptyList()

        val rng = JavaLcg48()
        val costs = IntArray(SLOT_COUNT)
        val rollCount = if (desiredTokens.isEmpty()) minOf(maxRolls, BLANK_QUERY_LOOKAHEAD_ROLLS) else maxRolls
        val hits = ArrayList<LookaheadHit>()
        var playerState = locked48BitSeed and LCG_MASK48

        for (rollOffset in 1..rollCount) {
            playerState = (playerState * LCG_MULTIPLIER + LCG_INCREMENT) and LCG_MASK48
            val futureXpSeed = (playerState ushr 16).toInt()
            EnchantmentRollMath.computeSlotCosts(
                xpSeed = futureXpSeed,
                bookshelves = bookshelfCount,
                enchantability = itemProfile.enchantability,
                rng = rng,
                outCosts = costs,
            )
            if (desiredTokens.isEmpty()) {
                collectBestSlotHit(
                    rollOffset = rollOffset,
                    futureXpSeed = futureXpSeed,
                    costs = costs,
                    itemProfile = itemProfile,
                    pool = pool,
                    rng = rng,
                    outHits = hits,
                )
            } else {
                collectFilteredHits(
                    rollOffset = rollOffset,
                    futureXpSeed = futureXpSeed,
                    costs = costs,
                    itemProfile = itemProfile,
                    pool = pool,
                    rng = rng,
                    desiredTokens = desiredTokens,
                    outHits = hits,
                )
            }
        }
        return hits
    }

    private fun collectBestSlotHit(
        rollOffset: Int,
        futureXpSeed: Int,
        costs: IntArray,
        itemProfile: ItemEnchantProfile,
        pool: PreparedItemPool,
        rng: JavaLcg48,
        outHits: MutableList<LookaheadHit>,
    ) {
        for (slot in SLOT_COUNT - 1 downTo 0) {
            if (costs[slot] <= 0) continue
            val roll = EnchantmentRollMath.simulateSlot(
                xpSeed = futureXpSeed,
                slotIndex = slot,
                xpCost = costs[slot],
                itemProfile = itemProfile,
                pool = pool,
                rng = rng,
            )
            if (roll.enchants.isNotEmpty()) {
                outHits.add(LookaheadHit(rollOffset = rollOffset, slotIndex = slot, enchants = roll.enchants))
                return
            }
        }
    }

    @Suppress("LongParameterList")
    private fun collectFilteredHits(
        rollOffset: Int,
        futureXpSeed: Int,
        costs: IntArray,
        itemProfile: ItemEnchantProfile,
        pool: PreparedItemPool,
        rng: JavaLcg48,
        desiredTokens: List<String>,
        outHits: MutableList<LookaheadHit>,
    ) {
        for (slot in 0 until SLOT_COUNT) {
            if (costs[slot] <= 0) continue
            val roll = EnchantmentRollMath.simulateSlot(
                xpSeed = futureXpSeed,
                slotIndex = slot,
                xpCost = costs[slot],
                itemProfile = itemProfile,
                pool = pool,
                rng = rng,
            )
            if (roll.enchants.isNotEmpty() && matchesAnyClause(roll.enchants, desiredTokens)) {
                outHits.add(LookaheadHit(rollOffset = rollOffset, slotIndex = slot, enchants = roll.enchants))
            }
        }
    }

    internal fun matchesAnyClause(enchants: List<PredictedEnchant>, clauses: List<String>): Boolean {
        for (clause in clauses) {
            val parts = clause.split('+', '&')
            var hasAnyToken = false
            var allMatched = true
            for (part in parts) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                hasAnyToken = true
                if (enchants.none { matchesSingleToken(it, trimmed) }) {
                    allMatched = false
                    break
                }
            }
            if (hasAnyToken && allMatched) return true
        }
        return false
    }

    private fun matchesSingleToken(enchant: PredictedEnchant, token: String): Boolean {
        val words = token.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val trailingLevel = if (words.size > 1) {
            words.last().toIntOrNull() ?: ROMAN_LEVELS[words.last()]
        } else {
            null
        }
        val nameNeedle = if (trailingLevel != null) {
            words.dropLast(1).joinToString(" ")
        } else {
            words.joinToString(" ")
        }
        if (trailingLevel != null && enchant.level < trailingLevel) return false

        val normalizedDisplay = enchant.displayName.lowercase(Locale.ROOT)
        val normalizedId = enchant.id.lowercase(Locale.ROOT)
        val shortId = normalizedId.substringAfter(':').replace('_', ' ')
        return normalizedDisplay.contains(nameNeedle) ||
            normalizedId.contains(nameNeedle) ||
            shortId.contains(nameNeedle)
    }

    private class CrackSearchState {
        private var bestStep: Int = Int.MAX_VALUE
        private var bestMatches: Int = 0
        private var totalMatches: Int = 0
        private var bestState: Long = -1L
        private var bestSeed: Int = 0

        fun probeLow16(
            startState: Long,
            newLower16: Int,
            survivingUpper16: BitSet,
            maxSteps: Int,
        ) {
            var state = startState
            for (step in 1..maxSteps) {
                state = (state * LCG_MULTIPLIER + LCG_INCREMENT) and LCG_MASK48
                val candidateXpSeed = (state ushr 16).toInt()
                if ((candidateXpSeed and LOWER16_MASK) == newLower16 &&
                    survivingUpper16.get((candidateXpSeed ushr 16) and LOWER16_MASK)
                ) {
                    recordHit(step, state, candidateXpSeed)
                    return
                }
            }
        }

        fun toMatchOrNull(): LcgMatch? {
            if (totalMatches == 0) return null
            val unambiguous = totalMatches == 1 || (bestStep == 1 && bestMatches == 1)
            return LcgMatch(
                state48 = bestState,
                xpSeed = bestSeed,
                stepOffset = bestStep,
                unique = unambiguous,
            )
        }

        private fun recordHit(step: Int, state: Long, seed: Int) {
            totalMatches++
            if (step < bestStep) {
                bestStep = step
                bestMatches = 1
                bestState = state
                bestSeed = seed
            } else if (step == bestStep) {
                bestMatches++
            }
        }
    }
}

/**
 * Encapsulates 48-bit player LCG sync state, 128-step beam tracking, and Paper Shared RNG detection.
 */
private class LcgSyncState {
    var pendingCrackOldXpSeed: Int? = null
    var pendingCrackNoiseTicks: Int = 0
    var locked48BitSeed: Long? = null
    var beamStepOffset: Int = 0
    var paperSharedRngDetected: Boolean = false

    fun reset() {
        invalidateLock()
        pendingCrackNoiseTicks = 0
        paperSharedRngDetected = false
    }

    fun onEpochTransition(priorExactXpSeed: Int?, interveningNoiseTicks: Int) {
        if (priorExactXpSeed != null) {
            pendingCrackOldXpSeed = priorExactXpSeed
            pendingCrackNoiseTicks = interveningNoiseTicks
        }
    }

    fun invalidateLock() {
        locked48BitSeed = null
        beamStepOffset = 0
        pendingCrackOldXpSeed = null
    }

    fun sync(
        isNewEpoch: Boolean,
        lower16: Int,
        survivingUpper16: BitSet,
        enable48BitSync: Boolean,
        progressCallback: (String, Float) -> Unit,
    ): Int? {
        if (paperSharedRngDetected || survivingUpper16.isEmpty) return null
        if (!enable48BitSync) {
            locked48BitSeed = null
            beamStepOffset = 0
            return null
        }

        val active48 = locked48BitSeed
        val lockedSeed = when {
            active48 != null && isNewEpoch -> advanceBeam(active48, lower16, survivingUpper16)
            active48 == null && pendingCrackOldXpSeed != null ->
                attemptCrack(pendingCrackOldXpSeed!!, lower16, survivingUpper16, progressCallback)
            else -> null
        }
        if (lockedSeed != null) {
            survivingUpper16.clear()
            survivingUpper16.set((lockedSeed ushr 16) and LOWER16_MASK)
        }
        return lockedSeed
    }

    private fun advanceBeam(active48: Long, lower16: Int, survivingUpper16: BitSet): Int? {
        val hit = EnchantLookaheadScanner.trackBeam128(active48, lower16, survivingUpper16)
        if (hit == null) {
            locked48BitSeed = null
            beamStepOffset = 0
            return null
        }
        locked48BitSeed = hit.state48
        beamStepOffset = hit.stepOffset
        pendingCrackOldXpSeed = null
        return hit.xpSeed
    }

    private fun attemptCrack(
        oldXpSeed: Int,
        lower16: Int,
        survivingUpper16: BitSet,
        progressCallback: (String, Float) -> Unit,
    ): Int? {
        if (survivingUpper16.cardinality() > MAX_CRACK_CANDIDATES) return null
        val match = EnchantLookaheadScanner.crackTransition32(
            oldXpSeed = oldXpSeed,
            newLower16 = lower16,
            survivingUpper16 = survivingUpper16,
            maxSteps = CRACK_MAX_STEPS,
            progressCallback = progressCallback,
        )
        if (match == null) {
            if (pendingCrackNoiseTicks == 0) {
                paperSharedRngDetected = true
            }
            pendingCrackOldXpSeed = null
            return null
        }
        if (!match.unique) return null
        locked48BitSeed = match.state48
        beamStepOffset = match.stepOffset
        pendingCrackOldXpSeed = null
        return match.xpSeed
    }
}

/**
 * Stateful pure-Kotlin enchanting table RNG solver for one synced [EnchantRegistryTable].
 *
 * Maintains a persistent `BitSet(65536)` per `xpSeed & 0xFFFF` epoch that AND-intersects across
 * Slot 0 item swaps and bookshelf count changes, verifies real enchantment outcomes to detect
 * `CUSTOM_PLUGIN_OVERRIDE`, recovers the 48-bit player LCG state (`VANILLA_48BIT_SYNC`), tracks
 * up to 128 intervening player-RNG steps passively, and auto-detects `PAPER_SHARED_RNG`.
 */
class EnchantmentSeedSimulator(val registry: EnchantRegistryTable) {

    private val survivingUpper16 = BitSet(CANDIDATE_COUNT)
    private val syncState = LcgSyncState()
    private var epochLower16: Int? = null
    private var lockedXpSeedValue: Int? = null
    private var lastExactXpSeed: Int? = null
    private var serverModeValue: ServerEnchantMode = ServerEnchantMode.CALIBRATING
    private var customPluginDetected: Boolean = false
    private var observationCountValue: Int = 0
    private var epochTransitionPendingValue: Boolean = false

    val currentEpochLower16: Int?
        get() = epochLower16

    val survivingSeedCount: Int
        get() = survivingUpper16.cardinality()

    val lockedXpSeed: Int?
        get() = lockedXpSeedValue

    val locked48BitSeed: Long?
        get() = syncState.locked48BitSeed

    val beamStepOffset: Int
        get() = syncState.beamStepOffset

    val serverMode: ServerEnchantMode
        get() = serverModeValue

    val observationCount: Int
        get() = observationCountValue

    val isEpochTransitionPending: Boolean
        get() = epochTransitionPendingValue

    fun reset() {
        survivingUpper16.clear()
        syncState.reset()
        epochLower16 = null
        lockedXpSeedValue = null
        lastExactXpSeed = null
        serverModeValue = ServerEnchantMode.CALIBRATING
        customPluginDetected = false
        observationCountValue = 0
        epochTransitionPendingValue = false
    }

    fun markEpochTransitionPending() {
        epochTransitionPendingValue = true
    }

    fun computeCosts(xpSeed: Int, bookshelfCount: Int, enchantability: Int): IntArray {
        val out = IntArray(SLOT_COUNT)
        EnchantmentRollMath.computeSlotCosts(
            xpSeed = xpSeed,
            bookshelves = bookshelfCount,
            enchantability = enchantability,
            rng = JavaLcg48(),
            outCosts = out,
        )
        return out
    }

    fun simulateSlot(
        xpSeed: Int,
        slotIndex: Int,
        xpCost: Int,
        itemProfile: ItemEnchantProfile,
    ): SimulatedSlotRoll {
        val pool = EnchantmentRollMath.preparePool(registry, itemProfile)
        return EnchantmentRollMath.simulateSlot(
            xpSeed = xpSeed,
            slotIndex = slotIndex,
            xpCost = xpCost,
            itemProfile = itemProfile,
            pool = pool,
            rng = JavaLcg48(),
        )
    }

    /**
     * Checks whether ANY surviving candidate seed in the current epoch's [BitSet] can produce
     * [finalEnchants] (order-independent exact set match). If 0 seeds match, flags
     * [ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE].
     */
    fun verifyEnchantOutcome(
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        clickedSlot: Int,
        xpCost: Int,
        finalEnchants: List<PredictedEnchant>,
    ): Boolean {
        val lower16 = epochLower16 ?: return false
        val matchedMask = if (clickedSlot in 0 until SLOT_COUNT && xpCost > 0) {
            EnchantmentCandidateFilter.filterOutcomeMask(
                sourceMask = survivingUpper16,
                lower16 = lower16,
                itemProfile = itemProfile,
                bookshelfCount = bookshelfCount,
                clickedSlot = clickedSlot,
                xpCost = xpCost,
                finalEnchants = finalEnchants,
                pool = EnchantmentRollMath.preparePool(registry, itemProfile),
            )
        } else {
            BitSet(0)
        }

        if (matchedMask.isEmpty) {
            customPluginDetected = true
            syncState.invalidateLock()
            serverModeValue = ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
            return false
        }

        survivingUpper16.and(matchedMask)
        if (survivingUpper16.cardinality() == 1) {
            val exactSeed = (survivingUpper16.nextSetBit(0) shl 16) or lower16
            lockedXpSeedValue = exactSeed
            lastExactXpSeed = exactSeed
        }
        serverModeValue = resolveServerMode()
        return true
    }

    /**
     * Ingests a table observation (either narrowing the current `xpSeed & 0xFFFF` epoch or
     * transitioning into a new epoch after an enchant) and returns the resulting immutable
     * [EnchantPredictorState].
     */
    @Suppress("LongParameterList")
    fun onNextEpochObservation(
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        interveningPlayerRngTicks: Int = 0,
        enable48BitSync: Boolean = true,
        desiredEnchantTokens: List<String> = emptyList(),
        progressCallback: (String, Float) -> Unit = { _, _ -> },
    ): EnchantPredictorState {
        val normLower16 = lower16 and LOWER16_MASK
        val shelves = bookshelfCount.coerceIn(0, MAX_BOOKSHELVES)
        val isNewEpoch = epochLower16 == null || normLower16 != epochLower16 || epochTransitionPendingValue
        if (isNewEpoch) {
            epochLower16?.let {
                syncState.onEpochTransition(lockedXpSeedValue ?: lastExactXpSeed, interveningPlayerRngTicks)
            }
            epochLower16 = normLower16
            survivingUpper16.set(0, CANDIDATE_COUNT)
            lockedXpSeedValue = null
            observationCountValue = 0
            epochTransitionPendingValue = false
        }
        val narrowResult = EnchantmentCandidateFilter.narrowMask(
            survivingUpper16 = survivingUpper16, hasPriorObservations = observationCountValue > 0,
            lower16 = normLower16, itemProfile = itemProfile, bookshelfCount = shelves,
            costs = costs, clueIds = clueIds, clueLevels = clueLevels,
            pool = EnchantmentRollMath.preparePool(registry, itemProfile), progressCallback = progressCallback,
        )
        if (narrowResult.recovered) {
            syncState.invalidateLock()
            observationCountValue = 1
        } else if (!narrowResult.ignoredImpossible) {
            observationCountValue++
        }
        val canSync = !customPluginDetected && !narrowResult.ignoredImpossible && !narrowResult.recovered
        val synced = if (canSync) {
            syncState.sync(
                isNewEpoch = isNewEpoch, lower16 = normLower16, survivingUpper16 = survivingUpper16,
                enable48BitSync = enable48BitSync, progressCallback = progressCallback,
            )
        } else {
            null
        }
        if (!narrowResult.ignoredImpossible) {
            val exact = synced ?: survivingUpper16.takeIf { it.cardinality() == 1 }
                ?.let { (it.nextSetBit(0) shl 16) or normLower16 }
            lockedXpSeedValue = exact
            exact?.let { lastExactXpSeed = it }
        }
        serverModeValue = resolveServerMode()
        val useObserved = !narrowResult.ignoredImpossible
        return buildState(
            lower16 = normLower16, itemProfile = itemProfile, bookshelfCount = shelves,
            costs = costs.takeIf { useObserved },
            clueIds = clueIds.takeIf { useObserved },
            clueLevels = clueLevels.takeIf { useObserved },
            desiredEnchantTokens = desiredEnchantTokens,
        )
    }

    /**
     * Computes slot predictions for an unenchanted inventory item hovered while the table is open,
     * sampling up to [maxSeeds] surviving candidates from the current epoch [BitSet].
     */
    fun previewForItem(
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        maxSeeds: Int = DEFAULT_PREVIEW_SEEDS,
    ): List<SlotPrediction>? {
        if (customPluginDetected || epochLower16 == null || survivingUpper16.isEmpty) return null
        val sampled = sampleSurvivingSeeds(maxSeeds.coerceAtLeast(1))
        if (sampled.isEmpty()) return null
        return EnchantmentRollMath.computeSlotPredictions(
            registry = registry,
            itemProfile = itemProfile,
            bookshelfCount = bookshelfCount.coerceIn(0, MAX_BOOKSHELVES),
            sampledSeeds = sampled,
            observedCosts = null,
            observedClueIds = null,
            observedClueLevels = null,
        )
    }

    fun sampleSurvivingSeeds(maxSeeds: Int): IntArray {
        val lower16 = epochLower16 ?: return IntArray(0)
        val total = survivingUpper16.cardinality()
        if (total == 0) return IntArray(0)
        val limit = minOf(total, maxSeeds.coerceAtLeast(1))
        val out = IntArray(limit)
        var index = 0
        var upper = survivingUpper16.nextSetBit(0)
        while (upper >= 0 && index < limit) {
            out[index++] = (upper shl 16) or lower16
            upper = survivingUpper16.nextSetBit(upper + 1)
        }
        return out
    }

    private fun buildState(
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        costs: IntArray?,
        clueIds: IntArray?,
        clueLevels: IntArray?,
        desiredEnchantTokens: List<String>,
    ): EnchantPredictorState {
        val sampled = sampleSurvivingSeeds(MAX_EXACT_DISTRIBUTION_SEEDS)
        val slotPredictions = if (customPluginDetected || sampled.isEmpty()) {
            emptyList()
        } else {
            EnchantmentRollMath.computeSlotPredictions(
                registry = registry,
                itemProfile = itemProfile,
                bookshelfCount = bookshelfCount,
                sampledSeeds = sampled,
                observedCosts = costs,
                observedClueIds = clueIds,
                observedClueLevels = clueLevels,
            )
        }
        val active48 = syncState.locked48BitSeed
        val lookaheadHits = if (serverModeValue == ServerEnchantMode.VANILLA_48BIT_SYNC && active48 != null) {
            EnchantLookaheadScanner.computeLookaheadHits(
                registry = registry,
                locked48BitSeed = active48,
                itemProfile = itemProfile,
                bookshelfCount = bookshelfCount,
                desiredTokens = desiredEnchantTokens,
            )
        } else {
            emptyList()
        }

        return EnchantPredictorState(
            activityLabel = serverModeValue.label,
            isWorking = false,
            progressFraction = 1f,
            epochLower16 = lower16,
            survivingSeedCount = survivingUpper16.cardinality(),
            totalCandidateCount = CANDIDATE_COUNT,
            lockedXpSeed = lockedXpSeedValue,
            locked48BitSeed = active48,
            beamStepOffset = syncState.beamStepOffset,
            bookshelfCount = bookshelfCount,
            registryEnchantCount = registry.entries.size,
            serverMode = serverModeValue,
            slotPredictions = slotPredictions,
            lookaheadHits = lookaheadHits,
            observationCount = observationCountValue,
        )
    }

    private fun resolveServerMode(): ServerEnchantMode = when {
        customPluginDetected -> ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
        syncState.locked48BitSeed != null -> ServerEnchantMode.VANILLA_48BIT_SYNC
        syncState.paperSharedRngDetected -> ServerEnchantMode.PAPER_SHARED_RNG
        survivingUpper16.cardinality() == 1 -> ServerEnchantMode.EXACT_SEED
        survivingUpper16.cardinality() > 1 && observationCountValue > 0 -> ServerEnchantMode.PROBABILITIES
        else -> ServerEnchantMode.CALIBRATING
    }
}

/**
 * Cache key distinguishing items that share an item ID but carry custom `DataComponents.ENCHANTABLE`.
 */
internal data class ItemProfileCacheKey(
    val itemKey: String,
    val enchantability: Int,
    val isBook: Boolean,
)

/**
 * Immutable snapshot of surviving candidate seeds used for lock-free hover previews.
 */
internal class PreviewSeedSnapshot(
    val registry: EnchantRegistryTable,
    val bookshelfCount: Int,
    val sampledXpSeeds: IntArray,
    val serverMode: ServerEnchantMode,
)

/**
 * Bounded LRU cache (32 entries) eliminating per-frame render-thread allocations while hovering
 * inventory stacks. Automatically clears whenever [PreviewSeedSnapshot] identity changes.
 */
internal class PreviewHoverCache {

    private class CachedPreview(val value: List<EnchantProbability>?)

    private val lock = Any()
    private var snapshotRef: PreviewSeedSnapshot? = null
    private val lru = object : LinkedHashMap<ItemProfileCacheKey, CachedPreview>(
        MAX_PREVIEW_CACHE_ENTRIES,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<ItemProfileCacheKey, CachedPreview>,
        ): Boolean = size > MAX_PREVIEW_CACHE_ENTRIES
    }

    @Volatile
    var computeCount: Int = 0
        private set

    fun getOrCompute(
        snapshot: PreviewSeedSnapshot,
        key: ItemProfileCacheKey,
        compute: () -> List<EnchantProbability>?,
    ): List<EnchantProbability>? {
        synchronized(lock) {
            if (snapshot !== snapshotRef) {
                lru.clear()
                snapshotRef = snapshot
            }
            val existing = lru[key]
            if (existing != null) return existing.value
        }
        val computed = compute()
        synchronized(lock) {
            computeCount++
            if (snapshot === snapshotRef) {
                lru[key] = CachedPreview(computed)
            }
        }
        return computed
    }

    fun clear() {
        synchronized(lock) {
            lru.clear()
            snapshotRef = null
        }
    }

    fun size(): Int = synchronized(lock) { lru.size }
}

/**
 * Registry-identity-aware cache for item enchantment profiles keyed by `(itemKey, enchantability, isBook)`.
 */
internal class ItemProfileCache {
    private val profiles = ConcurrentHashMap<ItemProfileCacheKey, ItemEnchantProfile>()

    @Volatile
    private var cachedRegistry: EnchantRegistryTable? = null

    fun syncRegistry(registry: EnchantRegistryTable) {
        if (cachedRegistry !== registry) {
            cachedRegistry = registry
            profiles.clear()
        }
    }

    fun record(key: ItemProfileCacheKey, profile: ItemEnchantProfile) {
        profiles[key] = profile
    }

    fun lookup(key: ItemProfileCacheKey): ItemEnchantProfile? = profiles[key]

    fun clear() {
        cachedRegistry = null
        profiles.clear()
    }
}

/**
 * Pure-Kotlin thread-safe async coordinator backing [EnchantPredictorSession].
 *
 * Uses [AtomicReference] CAS updates and linearizable generation guards so stale daemon worker
 * jobs can never overwrite cleared Slot 0 state or race with client-thread bookshelf updates.
 */
internal class SessionCoordinator {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "frankenstein-enchant-rng").apply { isDaemon = true }
    }

    private val stateRef = AtomicReference(EnchantPredictorState.IDLE)
    private val generation = AtomicLong(0L)
    private val resetEpoch = AtomicLong(0L)
    private val playerRngNoiseCounter = AtomicInteger(0)
    internal val profileCache = ItemProfileCache()
    internal val previewCache = PreviewHoverCache()

    @Volatile
    var activeBookshelves: Int = 0

    @Volatile
    var previewSnapshot: PreviewSeedSnapshot? = null
        private set

    // Owned exclusively by the single-threaded worker executor.
    private var workerSimulator: EnchantmentSeedSimulator? = null

    val state: EnchantPredictorState
        get() = stateRef.get()

    val currentGeneration: Long
        get() = generation.get()

    fun updateBookshelfCount(bookshelves: Int, registry: EnchantRegistryTable? = null) {
        val clamped = bookshelves.coerceIn(0, MAX_BOOKSHELVES)
        activeBookshelves = clamped
        stateRef.updateAndGet { current ->
            current.copy(
                bookshelfCount = clamped,
                registryEnchantCount = registry?.entries?.size ?: current.registryEnchantCount,
            )
        }
        previewSnapshot?.let { existing ->
            previewSnapshot = PreviewSeedSnapshot(
                registry = registry ?: existing.registry,
                bookshelfCount = clamped,
                sampledXpSeeds = existing.sampledXpSeeds,
                serverMode = existing.serverMode,
            )
        }
    }

    fun onClearedOrZeroCost(registry: EnchantRegistryTable, lower16: Int, shelves: Int) {
        generation.incrementAndGet()
        stateRef.updateAndGet { current ->
            val keepPluginLabel = current.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
            current.copy(
                activityLabel = if (keepPluginLabel) current.activityLabel else "Place an enchantable item",
                isWorking = false,
                progressFraction = 0f,
                epochLower16 = lower16,
                bookshelfCount = shelves,
                registryEnchantCount = registry.entries.size,
                slotPredictions = emptyList(),
            )
        }
    }

    @Suppress("LongParameterList")
    fun submitObservation(
        registry: EnchantRegistryTable,
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        shelves: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        enable48BitSync: Boolean,
        desiredTokens: List<String>,
    ) {
        val gen = generation.incrementAndGet()
        stateRef.updateAndGet { current ->
            val keepPluginLabel = current.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
            current.copy(
                activityLabel = if (keepPluginLabel) current.activityLabel else "Analyzing enchanting seed...",
                isWorking = true,
                progressFraction = 0f,
                epochLower16 = lower16,
                bookshelfCount = shelves,
                registryEnchantCount = registry.entries.size,
            )
        }
        worker.execute {
            runObservationTask(
                gen = gen, registry = registry, lower16 = lower16, itemProfile = itemProfile,
                shelves = shelves, costs = costs, clueIds = clueIds, clueLevels = clueLevels,
                enable48BitSync = enable48BitSync, desiredTokens = desiredTokens,
            )
        }
    }

    fun submitVerifyOutcome(
        registry: EnchantRegistryTable,
        itemProfile: ItemEnchantProfile,
        bookshelfCount: Int,
        slotIndex: Int,
        xpCost: Int,
        appliedEnchants: List<PredictedEnchant>,
    ) {
        val epoch = resetEpoch.get()
        worker.execute {
            if (resetEpoch.get() != epoch) return@execute
            val sim = workerSimulator?.takeIf { it.registry === registry || it.registry == registry }
                ?: EnchantmentSeedSimulator(registry).also { workerSimulator = it }
            val matched = sim.verifyEnchantOutcome(
                itemProfile = itemProfile,
                bookshelfCount = bookshelfCount,
                clickedSlot = slotIndex,
                xpCost = xpCost,
                finalEnchants = appliedEnchants,
            )
            sim.markEpochTransitionPending()
            if (resetEpoch.get() != epoch) return@execute
            if (!matched) {
                previewSnapshot = null
                previewCache.clear()
                stateRef.updateAndGet { current ->
                    current.copy(
                        activityLabel = ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE.label,
                        isWorking = false,
                        locked48BitSeed = null,
                        beamStepOffset = 0,
                        serverMode = ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE,
                        slotPredictions = emptyList(),
                        lookaheadHits = emptyList(),
                    )
                }
            } else {
                stateRef.updateAndGet { current ->
                    current.copy(
                        survivingSeedCount = sim.survivingSeedCount,
                        lockedXpSeed = sim.lockedXpSeed,
                        serverMode = sim.serverMode,
                    )
                }
            }
        }
    }

    fun previewItem(
        key: ItemProfileCacheKey,
        profileProvider: (EnchantRegistryTable) -> ItemEnchantProfile?,
    ): List<EnchantProbability>? {
        val snapshot = previewSnapshot ?: return null
        if (snapshot.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE ||
            snapshot.sampledXpSeeds.isEmpty()
        ) {
            return null
        }
        return previewCache.getOrCompute(snapshot, key) {
            val profile = profileCache.lookup(key)
                ?: profileProvider(snapshot.registry)?.also { profileCache.record(key, it) }
                ?: return@getOrCompute null
            val predictions = EnchantmentRollMath.computeSlotPredictions(
                registry = snapshot.registry,
                itemProfile = profile,
                bookshelfCount = snapshot.bookshelfCount,
                sampledSeeds = snapshot.sampledXpSeeds,
                observedCosts = null,
                observedClueIds = null,
                observedClueLevels = null,
            )
            predictions.lastOrNull { it.xpCost > 0 && it.enchantProbabilities.isNotEmpty() }
                ?.enchantProbabilities
        }
    }

    fun recordRngNoise() {
        playerRngNoiseCounter.incrementAndGet()
    }

    fun reset() {
        generation.incrementAndGet()
        resetEpoch.incrementAndGet()
        playerRngNoiseCounter.set(0)
        activeBookshelves = 0
        profileCache.clear()
        previewSnapshot = null
        previewCache.clear()
        stateRef.set(EnchantPredictorState.IDLE)
        worker.execute {
            workerSimulator?.reset()
            workerSimulator = null
        }
    }

    internal fun awaitWorkerForTest() {
        worker.submit {}.get()
    }

    @Suppress("LongParameterList")
    private fun runObservationTask(
        gen: Long,
        registry: EnchantRegistryTable,
        lower16: Int,
        itemProfile: ItemEnchantProfile,
        shelves: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        enable48BitSync: Boolean,
        desiredTokens: List<String>,
    ) {
        if (generation.get() != gen) return
        val sim = workerSimulator?.takeIf { it.registry === registry || it.registry == registry }
            ?: EnchantmentSeedSimulator(registry).also { workerSimulator = it }
        val isEpochChange = sim.currentEpochLower16 == null ||
            lower16 != sim.currentEpochLower16 ||
            sim.isEpochTransitionPending
        val noiseTicks = if (isEpochChange) playerRngNoiseCounter.getAndSet(0) else 0
        val nextState = sim.onNextEpochObservation(
            lower16 = lower16, itemProfile = itemProfile, bookshelfCount = shelves,
            costs = costs, clueIds = clueIds, clueLevels = clueLevels,
            interveningPlayerRngTicks = noiseTicks, enable48BitSync = enable48BitSync,
            desiredEnchantTokens = desiredTokens,
            progressCallback = { label, fraction ->
                stateRef.updateAndGet { current ->
                    if (generation.get() != gen) {
                        current
                    } else {
                        current.copy(
                            activityLabel = label,
                            isWorking = true,
                            progressFraction = fraction.coerceIn(0f, 1f),
                        )
                    }
                }
            },
        )
        stateRef.updateAndGet { current ->
            if (generation.get() != gen) current else nextState.copy(bookshelfCount = current.bookshelfCount)
        }
        if (generation.get() == gen) {
            previewSnapshot = PreviewSeedSnapshot(
                registry = registry,
                bookshelfCount = activeBookshelves,
                sampledXpSeeds = sim.sampleSurvivingSeeds(DEFAULT_PREVIEW_SEEDS),
                serverMode = sim.serverMode,
            )
        }
    }
}

/**
 * Thread-safe async facade bridging client UI/packets to [SessionCoordinator] and
 * [EnchantmentSeedSimulator].
 *
 * All live Minecraft reads (`ClientLevel`, `ItemStack`) happen on the caller thread; all heavy
 * `BitSet(65536)` sweeps and `2^16 * 32` LCG searches execute on a single daemon worker thread.
 */
internal object EnchantPredictorSession {

    private class PendingEnchantClick(
        val slotIndex: Int,
        val itemProfile: ItemEnchantProfile,
        val bookshelfCount: Int,
        val xpCost: Int,
    )

    internal val coordinator = SessionCoordinator()

    @Volatile
    private var activeTablePos: BlockPos? = null

    @Volatile
    private var pendingEnchantClick: PendingEnchantClick? = null

    val state: EnchantPredictorState
        get() = coordinator.state

    fun onWorldJoinOrChange() {
        reset()
    }

    fun onTableOpened(level: ClientLevel, tablePos: BlockPos?) {
        val registry = EnchantmentRegistryBridge.captureFromLevel(level)
        coordinator.profileCache.syncRegistry(registry)
        activeTablePos = tablePos
        val bookshelves = if (tablePos != null) {
            EnchantmentRegistryBridge.countValidBookshelves(level, tablePos)
        } else {
            coordinator.activeBookshelves
        }
        coordinator.updateBookshelfCount(bookshelves, registry)
    }

    @Suppress("LongParameterList")
    fun onObservationAsync(
        level: ClientLevel,
        lower16: Int,
        slot0Stack: ItemStack,
        bookshelfCount: Int,
        costs: IntArray,
        clueIds: IntArray,
        clueLevels: IntArray,
        enable48BitSync: Boolean,
        desiredEnchantQuery: String,
    ) {
        val registry = EnchantmentRegistryBridge.captureFromLevel(level)
        coordinator.profileCache.syncRegistry(registry)
        val pos = activeTablePos
        val shelves = when {
            bookshelfCount >= 0 -> bookshelfCount.coerceIn(0, MAX_BOOKSHELVES)
            pos != null -> EnchantmentRegistryBridge.countValidBookshelves(level, pos)
            else -> coordinator.activeBookshelves
        }
        coordinator.activeBookshelves = shelves

        val profile = EnchantmentRegistryBridge.profileForItem(slot0Stack, level, registry)
        if (profile != null) {
            val key = ItemProfileCacheKey(profile.itemKey, profile.enchantability, profile.isBook)
            coordinator.profileCache.record(key, profile)
        }
        val costsCopy = costs.copyOf(SLOT_COUNT)
        val normLower16 = lower16 and LOWER16_MASK
        val hasAnyCost = costsCopy[0] > 0 || costsCopy[1] > 0 || costsCopy[2] > 0
        if (profile == null || !hasAnyCost) {
            coordinator.onClearedOrZeroCost(registry, normLower16, shelves)
            return
        }

        coordinator.submitObservation(
            registry = registry,
            lower16 = normLower16,
            itemProfile = profile,
            shelves = shelves,
            costs = costsCopy,
            clueIds = clueIds.copyOf(SLOT_COUNT),
            clueLevels = clueLevels.copyOf(SLOT_COUNT),
            enable48BitSync = enable48BitSync,
            desiredTokens = EnchantLookaheadScanner.parseDesiredTokens(desiredEnchantQuery),
        )
    }

    fun onEnchantClicked(slotIndex: Int, slot0Stack: ItemStack, bookshelfCount: Int, xpCost: Int) {
        if (slotIndex !in 0 until SLOT_COUNT || xpCost <= 0 || slot0Stack.isEmpty) return
        val enchantable = slot0Stack.get(DataComponents.ENCHANTABLE) ?: return
        val key = ItemProfileCacheKey(
            itemKey = BuiltInRegistries.ITEM.getKey(slot0Stack.item).toString(),
            enchantability = enchantable.value(),
            isBook = slot0Stack.`is`(Items.BOOK),
        )
        val profile = coordinator.profileCache.lookup(key) ?: return
        pendingEnchantClick = PendingEnchantClick(
            slotIndex = slotIndex,
            itemProfile = profile,
            bookshelfCount = bookshelfCount.coerceIn(0, MAX_BOOKSHELVES),
            xpCost = xpCost,
        )
    }

    fun onSlot0ResultReceived(level: ClientLevel, resultStack: ItemStack) {
        val pending = pendingEnchantClick ?: return
        if (resultStack.isEmpty) return
        val registry = EnchantmentRegistryBridge.captureFromLevel(level)
        val appliedEnchants = EnchantmentRegistryBridge.extractAppliedEnchants(resultStack, registry)
        if (appliedEnchants.isEmpty()) return
        pendingEnchantClick = null

        coordinator.submitVerifyOutcome(
            registry = registry,
            itemProfile = pending.itemProfile,
            bookshelfCount = pending.bookshelfCount,
            slotIndex = pending.slotIndex,
            xpCost = pending.xpCost,
            appliedEnchants = appliedEnchants,
        )
    }

    fun onBookshelfNearbyChanged(level: ClientLevel) {
        val pos = activeTablePos ?: return
        updateBookshelfCount(EnchantmentRegistryBridge.countValidBookshelves(level, pos))
    }

    fun updateBookshelfCount(bookshelves: Int) {
        coordinator.updateBookshelfCount(bookshelves)
    }

    fun onPlayerRngNoiseObserved() {
        coordinator.recordRngNoise()
    }

    fun previewInventoryStack(level: ClientLevel, stack: ItemStack): List<EnchantProbability>? {
        if (stack.isEmpty || !stack.isEnchantable) return null
        val enchantable = stack.get(DataComponents.ENCHANTABLE) ?: return null
        val enchantability = enchantable.value()
        if (enchantability <= 0) return null
        val key = ItemProfileCacheKey(
            itemKey = BuiltInRegistries.ITEM.getKey(stack.item).toString(),
            enchantability = enchantability,
            isBook = stack.`is`(Items.BOOK),
        )
        return coordinator.previewItem(key) { registry ->
            EnchantmentRegistryBridge.profileForItem(stack, level, registry)
        }
    }

    fun reset() {
        activeTablePos = null
        pendingEnchantClick = null
        coordinator.reset()
    }
}
