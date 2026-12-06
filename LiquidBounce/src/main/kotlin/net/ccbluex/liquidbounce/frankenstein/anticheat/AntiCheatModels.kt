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

import net.ccbluex.liquidbounce.config.types.list.Tagged

/**
 * Canonical server anti-cheat profiles shared across fingerprinting, active adaptation,
 * packet hygiene, setback watchdog, HUD, commands, REST/WS, and ClickGUI.
 */
enum class AntiCheatProfile(
    val displayName: String,
    val cliName: String,
    val isRealAntiCheat: Boolean
) : Tagged {
    AUTO("Auto", "auto", isRealAntiCheat = false),
    GRIM_AC("GrimAC", "grim", isRealAntiCheat = true),
    NCP("NoCheatPlus", "ncp", isRealAntiCheat = true),
    ANARCHY_STRICT("Anarchy Strict", "anarchy", isRealAntiCheat = true),
    VULCAN("Vulcan", "vulcan", isRealAntiCheat = true),
    POLAR("Polar", "polar", isRealAntiCheat = true),
    INTAVE("Intave", "intave", isRealAntiCheat = true),
    MATRIX("Matrix", "matrix", isRealAntiCheat = true),
    SPARTAN("Spartan", "spartan", isRealAntiCheat = true),
    KARHU("Karhu", "karhu", isRealAntiCheat = true),
    VERUS("Verus", "verus", isRealAntiCheat = true),
    HYPIXEL("Watchdog", "hypixel", isRealAntiCheat = true),
    VANILLA("Vanilla", "vanilla", isRealAntiCheat = false),
    UNKNOWN("Unknown", "unknown", isRealAntiCheat = false);

    override val tag: String
        get() = displayName

    companion object {
        private val aliases = mapOf(
            "grimac" to GRIM_AC,
            "nocheatplus" to NCP,
            "updatedncp" to NCP,
            "anarchy_strict" to ANARCHY_STRICT,
            "anarchystrict" to ANARCHY_STRICT,
            "watchdog" to HYPIXEL
        )

        fun fromCliName(input: String): AntiCheatProfile? {
            val normalized = input.trim().lowercase()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.cliName.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true) ||
                    it.displayName.equals(normalized, ignoreCase = true)
            } ?: aliases[normalized]
        }
    }
}

/**
 * Strictness levels controlling how conservatively Active Adapt constrains modules.
 */
enum class AdaptStrictness(
    val displayName: String,
    val cliName: String
) : Tagged {
    CONSERVATIVE("Conservative", "conservative"),
    BALANCED("Balanced", "balanced"),
    ANARCHY_LOOSE("Anarchy Loose", "loose");

    override val tag: String
        get() = displayName

    companion object {
        private val aliases = mapOf(
            "anarchy_loose" to ANARCHY_LOOSE,
            "anarchyloose" to ANARCHY_LOOSE,
            "anarchy" to ANARCHY_LOOSE
        )

        fun fromCliName(input: String): AdaptStrictness? {
            val normalized = input.trim().lowercase()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.cliName.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true) ||
                    it.displayName.equals(normalized, ignoreCase = true)
            } ?: aliases[normalized]
        }
    }
}

/**
 * Origin of an individual piece of anti-cheat identification evidence.
 */
enum class EvidenceSource {
    PING_PATTERN,
    NO_PING,
    BRAND,
    CHANNEL,
    COMMAND_TREE,
    PLUGIN_LIST,
    SETBACK,
    CHAT_HINT,
    SERVER_HINT
}

/**
 * Weighted, user-inspectable piece of evidence backing an [AntiCheatReport].
 */
data class AntiCheatEvidence(
    val source: EvidenceSource,
    val summary: String,
    val suggestedProfile: AntiCheatProfile,
    val weight: Int
)

/**
 * Timestamped server transaction ping packet sample.
 */
data class PingSample(
    val id: Int,
    val timestampMs: Long
)

/**
 * Context of a confirmed anti-cheat setback used to correlate AC behavior.
 */
data class SetbackHint(
    val timestampMs: Long,
    val hadRecentBlockResync: Boolean = false,
    val forcedRotation: Boolean = false,
    val hadPingTransactions: Boolean = false
)

/**
 * Immutable snapshot of passive/active server signals fed into [AntiCheatScorer].
 */
data class AntiCheatSignals(
    val serverAddress: String? = null,
    val serverBrand: String? = null,
    val isSingleplayer: Boolean = false,
    val payloadChannels: Set<String> = emptySet(),
    val pingHistory: List<PingSample> = emptyList(),
    val initialPings: List<PingSample> = emptyList(),
    val commandRoots: Set<String> = emptySet(),
    val plugins: Set<String> = emptySet(),
    val setbackHints: List<SetbackHint> = emptyList(),
    val chatHints: List<String> = emptyList(),
    val connectedDurationMs: Long = 0L,
    val noPingTransactionsAfterGrace: Boolean = !isSingleplayer &&
        pingHistory.isEmpty() &&
        connectedDurationMs >= NO_PING_GRACE_MS,
    val manualOverride: AntiCheatProfile? = null,
    val nowMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val NO_PING_GRACE_MS: Long = 6_000L
    }
}

/**
 * Deterministic scoring output from [AntiCheatScorer].
 */
data class AntiCheatReport(
    val detectedProfile: AntiCheatProfile,
    val activeProfile: AntiCheatProfile,
    val confidence: Int,
    val serverBrand: String?,
    val pingCount: Int,
    val pingRateHz: Double,
    val evidence: List<AntiCheatEvidence>,
    val updatedAtMs: Long,
    val pingSummary: String? = null
) {
    companion object {
        val EMPTY = AntiCheatReport(
            detectedProfile = AntiCheatProfile.UNKNOWN,
            activeProfile = AntiCheatProfile.UNKNOWN,
            confidence = 0,
            serverBrand = null,
            pingCount = 0,
            pingRateHz = 0.0,
            evidence = emptyList(),
            updatedAtMs = 0L,
            pingSummary = null
        )
    }
}

/**
 * Individually toggleable opt-in outbound packet hygiene guards (Approach C).
 */
enum class HygieneRule(
    val displayName: String,
    val cliName: String
) : Tagged {
    DEDUP_SLOT("Slot Dedup", "dedup_slot"),
    ROTATION_SANITIZER("Rotation GCD", "rotation_sanitizer"),
    ACTION_ORDER_GUARD("Action Order", "action_order"),
    SETBACK_SETTLE("Setback Settle", "setback_settle"),
    TIMER_BUDGET_GUARD("Timer Cap", "timer_budget");

    override val tag: String
        get() = displayName

    companion object {
        fun fromCliName(input: String): HygieneRule? {
            val normalized = input.trim().lowercase().replace('-', '_')
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.cliName.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true) ||
                    it.displayName.equals(normalized, ignoreCase = true)
            }
        }
    }
}

/**
 * User configuration for opt-in packet hygiene rules.
 */
data class HygieneConfig(
    val dedupSlot: Boolean = true,
    val rotationSanitizer: Boolean = true,
    val actionOrderGuard: Boolean = true,
    val setbackSettle: Boolean = true,
    val timerBudgetGuard: Boolean = true,
    val settleTicks: Int = 3
) {
    fun isEnabled(rule: HygieneRule): Boolean = when (rule) {
        HygieneRule.DEDUP_SLOT -> dedupSlot
        HygieneRule.ROTATION_SANITIZER -> rotationSanitizer
        HygieneRule.ACTION_ORDER_GUARD -> actionOrderGuard
        HygieneRule.SETBACK_SETTLE -> setbackSettle
        HygieneRule.TIMER_BUDGET_GUARD -> timerBudgetGuard
    }

    fun withRule(rule: HygieneRule, enabled: Boolean): HygieneConfig = when (rule) {
        HygieneRule.DEDUP_SLOT -> copy(dedupSlot = enabled)
        HygieneRule.ROTATION_SANITIZER -> copy(rotationSanitizer = enabled)
        HygieneRule.ACTION_ORDER_GUARD -> copy(actionOrderGuard = enabled)
        HygieneRule.SETBACK_SETTLE -> copy(setbackSettle = enabled)
        HygieneRule.TIMER_BUDGET_GUARD -> copy(timerBudgetGuard = enabled)
    }
}

/**
 * Live per-rule counters of sanitized/guarded packets during the active session.
 */
data class HygieneStats(
    val dedupSlotCount: Long = 0L,
    val rotationSanitizedCount: Long = 0L,
    val actionOrderCount: Long = 0L,
    val setbackSettleCount: Long = 0L,
    val timerClampedCount: Long = 0L
) {
    val totalSanitized: Long
        get() = dedupSlotCount + rotationSanitizedCount + actionOrderCount +
            setbackSettleCount + timerClampedCount

    fun countFor(rule: HygieneRule): Long = when (rule) {
        HygieneRule.DEDUP_SLOT -> dedupSlotCount
        HygieneRule.ROTATION_SANITIZER -> rotationSanitizedCount
        HygieneRule.ACTION_ORDER_GUARD -> actionOrderCount
        HygieneRule.SETBACK_SETTLE -> setbackSettleCount
        HygieneRule.TIMER_BUDGET_GUARD -> timerClampedCount
    }
}

/**
 * Transparent diff entry showing an original setting vs its active-adapted value.
 */
data class AdaptationRecord(
    val key: String,
    val moduleName: String,
    val settingName: String,
    val originalValue: String,
    val adaptedValue: String,
    val userPinned: Boolean = false,
    val reason: String = ""
)

/**
 * Watchdog timeline entry distinguishing real setbacks from ignored legitimate teleports.
 */
data class WatchdogEventRecord(
    val timestampMs: Long,
    val ignored: Boolean,
    val reason: String,
    val culpritModule: String? = null,
    val actionTaken: String? = null,
    val distance: Double = 0.0
)
