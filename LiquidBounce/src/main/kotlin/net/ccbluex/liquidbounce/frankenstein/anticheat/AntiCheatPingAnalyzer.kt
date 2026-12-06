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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import java.util.Locale

/**
 * Pure rolling ping transaction analyzer supporting login-start and mid-session sequences.
 */
internal object AntiCheatPingAnalyzer {

    private const val MIN_SAMPLES = 5
    private const val MAX_LEADING_NOISE_SKIP = 3
    private const val GRIM_CADENCE_MIN_HZ = 10.0
    private const val GRIM_CADENCE_MAX_HZ = 45.0

    private val oldVulcanPrefix = listOf(-30767, -30766, -25767)
    private val grimWrapTargets = setOf(32767, 0, -1)

    fun computePingRateHz(pings: List<PingSample>): Double {
        if (pings.size < 2) return 0.0
        val spanMs = pings.last().timestampMs - pings.first().timestampMs
        if (spanMs <= 0L) return 0.0
        return ((pings.size - 1) * 1000.0 / spanMs).coerceIn(0.0, 200.0)
    }

    fun evaluate(
        signals: AntiCheatSignals,
        pingRateHz: Double,
        evidence: MutableList<AntiCheatEvidence>
    ): String? {
        val rollingIds = signals.pingHistory.map { it.id }
        val hasInitialWindow = signals.initialPings.size >= MIN_SAMPLES
        val primaryIds = if (hasInitialWindow) signals.initialPings.map { it.id } else rollingIds
        if (primaryIds.size < MIN_SAMPLES) {
            return if (rollingIds.isEmpty()) null else "${rollingIds.size} ping(s) collected"
        }

        val match = matchWithLeadingTrim(primaryIds, pingRateHz, allowAmbiguousMinusOne = true)
            ?: if (hasInitialWindow) {
                matchWithLeadingTrim(rollingIds, pingRateHz, allowAmbiguousMinusOne = false)
            } else {
                null
            }
        if (match != null) {
            evidence.add(match)
            return match.summary
        }

        val diffs = computeDiffs(rollingIds)
        val dominantDiff = diffs.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return if (dominantDiff != null && pingRateHz > 0.0) {
            String.format(Locale.ROOT, "step %+d @ %.1fHz", dominantDiff, pingRateHz)
        } else {
            "${rollingIds.size} pings (irregular)"
        }
    }

    private fun matchWithLeadingTrim(
        ids: List<Int>,
        pingRateHz: Double,
        allowAmbiguousMinusOne: Boolean
    ): AntiCheatEvidence? {
        val maxSkip = (ids.size - MIN_SAMPLES).coerceAtMost(MAX_LEADING_NOISE_SKIP)
        for (skip in 0..maxSkip) {
            val slice = if (skip == 0) ids else ids.subList(skip, ids.size)
            val match = matchSignature(slice, pingRateHz, allowAmbiguousMinusOne)
            if (match != null) return match
        }
        return null
    }

    private fun matchSignature(
        ids: List<Int>,
        pingRateHz: Double,
        allowAmbiguousMinusOne: Boolean
    ): AntiCheatEvidence? {
        val diffs = computeDiffs(ids)
        val first = ids.first()
        val inGrimCadence = pingRateHz in GRIM_CADENCE_MIN_HZ..GRIM_CADENCE_MAX_HZ

        return when {
            ids.take(3) == oldVulcanPrefix && computeDiffs(ids.drop(3)).all { it == 1L } ->
                pingEvidence(AntiCheatProfile.VULCAN, 70, "Old Vulcan transaction signature [-30767, -30766, -25767]")

            ids[0] == ids[1] && computeDiffs(ids.drop(2)).all { it == 1L } ->
                pingEvidence(AntiCheatProfile.VERUS, 65, "Verus duplicate-initial +1 transactions")

            isGrimWrapSequence(ids, diffs) ->
                pingEvidence(AntiCheatProfile.GRIM_AC, if (inGrimCadence) 76 else 72, "GrimAC -1 short wrap-around")

            diffs[0] >= 100L && diffs.drop(1).all { it == -1L } ->
                pingEvidence(AntiCheatProfile.POLAR, 70, "Polar jump (>=100) then -1 transactions")

            allowAmbiguousMinusOne && first < -3000 && ids.contains(0) ->
                pingEvidence(AntiCheatProfile.INTAVE, 65, "Intave negative-to-zero transaction pattern")

            diffs.all { it == 1L } -> matchUniformPlusOne(first)
            diffs.all { it == -1L } -> matchUniformMinusOne(first, pingRateHz, inGrimCadence, allowAmbiguousMinusOne)
            else -> null
        }
    }

    private fun isGrimWrapSequence(ids: List<Int>, diffs: List<Long>): Boolean {
        var wrapCount = 0
        for (index in diffs.indices) {
            if (diffs[index] == -1L) continue
            val preWrap = ids[index]
            val postWrap = ids[index + 1]
            if (preWrap in -32768..-32767 && postWrap in grimWrapTargets) {
                wrapCount++
            } else {
                return false
            }
        }
        return wrapCount == 1
    }

    private fun matchUniformPlusOne(first: Int): AntiCheatEvidence = when (first) {
        in -23772..-23762 -> pingEvidence(AntiCheatProfile.VULCAN, 70, "Vulcan +1 transactions ($first)")
        in 95..105, in -20005..-19995 -> pingEvidence(AntiCheatProfile.MATRIX, 70, "Matrix +1 transactions ($first)")
        in -32773..-32762 -> pingEvidence(AntiCheatProfile.VERUS, 58, "Grizzly/Verus +1 transactions ($first)")
        else -> pingEvidence(AntiCheatProfile.VERUS, 60, "Verus +1 transactions ($first)")
    }

    private fun matchUniformMinusOne(
        first: Int,
        pingRateHz: Double,
        inGrimCadence: Boolean,
        allowAmbiguousMinusOne: Boolean
    ): AntiCheatEvidence? {
        val rateSuffix = if (pingRateHz > 0.0) String.format(Locale.ROOT, " @ %.1fHz", pingRateHz) else ""
        return when {
            first in -5..0 || (first in -32..-6 && inGrimCadence) -> pingEvidence(
                AntiCheatProfile.GRIM_AC,
                if (inGrimCadence) 75 else 70,
                "GrimAC -1 transactions near 0 ($first)$rateSuffix"
            )
            !allowAmbiguousMinusOne -> null
            first in -3000..-2995 -> pingEvidence(AntiCheatProfile.KARHU, 70, "Karhu -1 transactions ($first)")
            first < -3000 -> pingEvidence(AntiCheatProfile.INTAVE, 65, "Intave -1 transactions ($first)")
            else -> pingEvidence(AntiCheatProfile.POLAR, 58, "Polar -1 transactions ($first)")
        }
    }

    private fun computeDiffs(ids: List<Int>): List<Long> =
        ids.windowed(2) { it[1].toLong() - it[0].toLong() }

    private fun pingEvidence(profile: AntiCheatProfile, weight: Int, summary: String): AntiCheatEvidence =
        AntiCheatEvidence(EvidenceSource.PING_PATTERN, summary, profile, weight)
}
