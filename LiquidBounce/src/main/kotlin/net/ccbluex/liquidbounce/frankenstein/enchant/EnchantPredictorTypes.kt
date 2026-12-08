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

/**
 * Operating mode detected or active for the current enchanting server session.
 */
enum class ServerEnchantMode(val label: String) {
    CALIBRATING("Calibrating"),
    PROBABILITIES("Probabilities"),
    EXACT_SEED("Exact Seed"),
    VANILLA_48BIT_SYNC("Vanilla 48-Bit Sync"),
    PAPER_SHARED_RNG("Paper / Shared RNG"),
    CUSTOM_PLUGIN_OVERRIDE("Custom Plugin Override"),
}

/**
 * Immutable snapshot of one enchanting-table-eligible enchantment from the synced registry.
 *
 * [minCosts] and [maxCosts] are 0-indexed lists of length [maxLevel] where index `level - 1`
 * holds `Enchantment.getMinCost(level)` and `Enchantment.getMaxCost(level)` respectively.
 */
@Suppress("LongParameterList")
data class EnchantSpec(
    val id: String,
    val registryId: Int,
    val displayName: String,
    val weight: Int,
    val maxLevel: Int,
    val minCosts: List<Int>,
    val maxCosts: List<Int>,
    val incompatibleIds: Set<String>,
) {
    fun minCost(level: Int): Int = minCosts[level - 1]

    fun maxCost(level: Int): Int = maxCosts[level - 1]
}

/**
 * A single predicted or observed enchantment paired with its integer level.
 */
data class PredictedEnchant(
    val id: String,
    val displayName: String,
    val level: Int,
)

/**
 * Probability (`0.0..1.0`) of rolling [enchant] across the surviving candidate seeds.
 */
data class EnchantProbability(
    val enchant: PredictedEnchant,
    val probability: Double,
)

/**
 * Prediction summary for one enchanting table slot (`0`, `1`, or `2`).
 */
data class SlotPrediction(
    val slotIndex: Int,
    val xpCost: Int,
    val clueName: String?,
    val clueLevel: Int,
    val enchantProbabilities: List<EnchantProbability>,
    val exactComboCount: Int,
)

/**
 * Future roll hit discovered via 48-bit player RNG lookahead (`rollOffset >= 1`).
 */
data class LookaheadHit(
    val rollOffset: Int,
    val slotIndex: Int,
    val enchants: List<PredictedEnchant>,
)

/**
 * Immutable UI-facing snapshot published atomically by [EnchantPredictorSession].
 */
@Suppress("LongParameterList")
data class EnchantPredictorState(
    val activityLabel: String,
    val isWorking: Boolean,
    val progressFraction: Float,
    val epochLower16: Int?,
    val survivingSeedCount: Int,
    val totalCandidateCount: Int,
    val lockedXpSeed: Int?,
    val locked48BitSeed: Long?,
    val beamStepOffset: Int,
    val bookshelfCount: Int,
    val registryEnchantCount: Int,
    val serverMode: ServerEnchantMode,
    val slotPredictions: List<SlotPrediction>,
    val lookaheadHits: List<LookaheadHit>,
    val observationCount: Int,
) {
    companion object {
        val IDLE = EnchantPredictorState(
            activityLabel = "Idle",
            isWorking = false,
            progressFraction = 0f,
            epochLower16 = null,
            survivingSeedCount = 0,
            totalCandidateCount = CANDIDATE_COUNT,
            lockedXpSeed = null,
            locked48BitSeed = null,
            beamStepOffset = 0,
            bookshelfCount = 0,
            registryEnchantCount = 0,
            serverMode = ServerEnchantMode.CALIBRATING,
            slotPredictions = emptyList(),
            lookaheadHits = emptyList(),
            observationCount = 0,
        )
    }
}
