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

import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure, deterministic multi-signal anti-cheat scoring engine.
 * Evaluates passive and active signals without touching Minecraft singletons.
 */
object AntiCheatScorer {

    private const val FULL_CONFIDENCE_SCORE = 90.0
    private const val MAX_MULTIPLAYER_CONFIDENCE = 99
    private const val MIN_NONZERO_CONFIDENCE = 5
    private const val HYBRID_SUMMARY_PREFIX = "Hybrid GrimAC + NCP signals"
    private val rotationSetbackProfiles = setOf(AntiCheatProfile.INTAVE, AntiCheatProfile.MATRIX, AntiCheatProfile.VULCAN)
    private val hybridConstituents = setOf(AntiCheatProfile.GRIM_AC, AntiCheatProfile.NCP)

    /**
     * Returns the trimmed message if it contains an explicit anti-cheat chat/kick signature,
     * or `null` for ordinary chat traffic.
     */
    fun extractMatchingChatHint(message: String): String? {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return trimmed.takeIf { AntiCheatSignatures.chatHintMatchers.any { (needle, _) -> lower.contains(needle) } }
    }

    /**
     * Evaluates all collected server signals into an immutable [AntiCheatReport].
     */
    @JvmOverloads
    fun score(
        signals: AntiCheatSignals,
        serverContext: ServerContextSnapshot? = null
    ): AntiCheatReport {
        val pingRateHz = AntiCheatPingAnalyzer.computePingRateHz(signals.pingHistory)
        val effectiveOverride = signals.manualOverride?.takeIf {
            it != AntiCheatProfile.AUTO && it != AntiCheatProfile.UNKNOWN
        }

        if (signals.isSingleplayer) {
            return AntiCheatReport(
                detectedProfile = AntiCheatProfile.VANILLA,
                activeProfile = effectiveOverride ?: AntiCheatProfile.VANILLA,
                confidence = 100,
                serverBrand = signals.serverBrand,
                pingCount = signals.pingHistory.size,
                pingRateHz = pingRateHz,
                evidence = listOf(
                    AntiCheatEvidence(
                        EvidenceSource.BRAND,
                        "Singleplayer integrated server",
                        AntiCheatProfile.VANILLA,
                        100
                    )
                ),
                updatedAtMs = signals.nowMs,
                pingSummary = "Singleplayer"
            )
        }

        val evidence = mutableListOf<AntiCheatEvidence>()
        val pingSummary = collectAllEvidence(signals, pingRateHz, serverContext, evidence)
        val sortedEvidence = evidence.sortedWith(
            compareByDescending<AntiCheatEvidence> { it.weight }
                .thenBy { it.source.ordinal }
                .thenBy { it.summary }
        )

        val (detected, confidence) = resolveWinner(sortedEvidence)
        return AntiCheatReport(
            detectedProfile = detected,
            activeProfile = effectiveOverride ?: detected,
            confidence = confidence,
            serverBrand = signals.serverBrand,
            pingCount = signals.pingHistory.size,
            pingRateHz = pingRateHz,
            evidence = sortedEvidence,
            updatedAtMs = signals.nowMs,
            pingSummary = pingSummary
        )
    }

    private fun collectAllEvidence(
        signals: AntiCheatSignals,
        pingRateHz: Double,
        serverContext: ServerContextSnapshot?,
        evidence: MutableList<AntiCheatEvidence>
    ): String? {
        var pingSummary = AntiCheatPingAnalyzer.evaluate(signals, pingRateHz, evidence)
        val pingAnalysis = serverContext?.pingAnalysis?.takeIf { it.hasInterleavedDualStream }
            ?: PassiveFingerprintAnalyzer.analyzePingStreams(signals.pingHistory, loginMs = 0L, nowMs = signals.nowMs)
        val dualStream = pingAnalysis.hasInterleavedDualStream
        val pingProfiles = if (dualStream) {
            evidence.mapNotNullTo(HashSet()) { it.suggestedProfile.takeIf { _ -> it.source == EvidenceSource.PING_PATTERN } }
        } else {
            emptySet()
        }
        if (dualStream && pingAnalysis.hasGrimPattern && AntiCheatProfile.GRIM_AC !in pingProfiles) {
            evidence.add(AntiCheatEvidence(EvidenceSource.PING_PATTERN, "Interleaved dual negative ping stream (GrimAC pattern)", AntiCheatProfile.GRIM_AC, 72))
        }
        if (dualStream && pingAnalysis.hasVulcanPattern && AntiCheatProfile.VULCAN !in pingProfiles) {
            evidence.add(AntiCheatEvidence(EvidenceSource.PING_PATTERN, "Interleaved dual negative ping stream (Vulcan pattern)", AntiCheatProfile.VULCAN, 68))
        }
        if (dualStream && (pingSummary == null || pingSummary.contains("irregular"))) {
            pingSummary = String.format(Locale.ROOT, "dual negative streams (%d) @ %.1fHz", pingAnalysis.distinctNegativeStreams, pingAnalysis.pingsPerSecond)
        }

        val rootNamespaces = signals.commandRoots.mapNotNullTo(HashSet()) { root ->
            root.takeIf { ':' in it }?.substringBefore(':')
        }
        val allNamespaces = rootNamespaces + serverContext?.commandNamespaces.orEmpty()
        val hasPaperOrBukkitContext = PassiveFingerprintAnalyzer.hasPaperOrBukkitIndicators(
            commandNamespaces = allNamespaces,
            enchantMode = serverContext?.enchantMode
        )

        evaluateBrandAndChannels(signals, serverContext, hasPaperOrBukkitContext, evidence)
        evaluateCommandsAndPlugins(signals, serverContext, evidence)
        evaluateChatHints(signals, evidence)
        evaluateSetbacks(signals, evidence)

        val normalizedHost = AntiCheatSignatures.normalizeHost(signals.serverAddress)
        val isAnarchyHost = AntiCheatSignatures.isKnownAnarchyHost(normalizedHost)
        val hasNoPingsAfterGrace = signals.pingHistory.isEmpty() && signals.noPingTransactionsAfterGrace

        evaluateServerPriorAndHybrid(normalizedHost, isAnarchyHost, evidence)
        if (hasNoPingsAfterGrace) {
            evaluateNoPing(signals, isAnarchyHost, hasPaperOrBukkitContext, evidence)
        }
        return pingSummary ?: if (hasNoPingsAfterGrace) "0 pings (after grace)" else null
    }

    private fun evaluateBrandAndChannels(
        signals: AntiCheatSignals,
        serverContext: ServerContextSnapshot?,
        hasPaperOrBukkitContext: Boolean,
        evidence: MutableList<AntiCheatEvidence>
    ) {
        val brand = signals.serverBrand?.trim().orEmpty()
        if (brand.isNotEmpty()) {
            val lower = brand.lowercase(Locale.ROOT)
            val direct = AntiCheatSignatures.brandAcMatchers.firstOrNull { (token, _) -> lower.contains(token) }
            if (direct != null) {
                val weight = if (direct.second == AntiCheatProfile.HYPIXEL) 55 else 45
                evidence.add(AntiCheatEvidence(EvidenceSource.BRAND, "Server brand mentions $brand", direct.second, weight))
            } else if (
                AntiCheatSignatures.isVanillaBrand(lower) &&
                !AntiCheatSignatures.isBukkitBrand(lower) &&
                !hasPaperOrBukkitContext
            ) {
                evidence.add(
                    AntiCheatEvidence(EvidenceSource.BRAND, "Vanilla/modded server brand ($brand)", AntiCheatProfile.VANILLA, 15)
                )
            }
        }

        val allChannels = signals.payloadChannels + serverContext?.decodedServerChannels.orEmpty()
        val matchedChannels = LinkedHashMap<AntiCheatProfile, MutableList<String>>()
        for (channel in allChannels) {
            val profile = AntiCheatSignatures.matchChannel(channel) ?: continue
            matchedChannels.getOrPut(profile) { mutableListOf() }.add(channel)
        }
        for ((profile, channels) in matchedChannels) {
            val weight = if (profile == AntiCheatProfile.HYPIXEL) 75 else 85
            evidence.add(AntiCheatEvidence(EvidenceSource.CHANNEL, "Payload channel ${channels.first()}", profile, weight))
        }
    }

    private fun evaluateCommandsAndPlugins(
        signals: AntiCheatSignals,
        serverContext: ServerContextSnapshot?,
        evidence: MutableList<AntiCheatEvidence>
    ) {
        val commandTokens = if (serverContext == null || serverContext.commandNamespaces.isEmpty()) {
            signals.commandRoots
        } else {
            signals.commandRoots + serverContext.commandNamespaces
        }
        val cmdMatches = AntiCheatSignatures.collectTokenMatches(commandTokens, AntiCheatSignatures.commandMatchers)
        for ((profile, hits) in cmdMatches) {
            val weight = if (profile == AntiCheatProfile.HYPIXEL) 75 else 80
            evidence.add(AntiCheatEvidence(EvidenceSource.COMMAND_TREE, "Command tree root /${hits.first()}", profile, weight))
        }
        val hasGenericAc = signals.commandRoots.any { AntiCheatSignatures.normalizeToken(it) == "anticheat" }
        if (hasGenericAc && signals.pingHistory.isEmpty() && cmdMatches.isEmpty()) {
            evidence.add(AntiCheatEvidence(EvidenceSource.COMMAND_TREE, "Generic /anticheat command root", AntiCheatProfile.NCP, 20))
        }

        val pluginMatches = AntiCheatSignatures.collectTokenMatches(signals.plugins, AntiCheatSignatures.pluginMatchers)
        for ((profile, hits) in pluginMatches) {
            val allSoftPlugins = hits.all {
                it.equals("themis", ignoreCase = true) || it.equals("anticheatreloaded", ignoreCase = true)
            }
            val weight = if (allSoftPlugins) 65 else 88
            evidence.add(AntiCheatEvidence(EvidenceSource.PLUGIN_LIST, "Server plugin ${hits.first()}", profile, weight))
        }
    }

    private fun evaluateSetbacks(signals: AntiCheatSignals, evidence: MutableList<AntiCheatEvidence>) {
        if (signals.setbackHints.isEmpty()) return
        val grimCount = signals.setbackHints.count { it.hadRecentBlockResync && it.hadPingTransactions }
        val ncpCount = signals.setbackHints.count { !it.hadPingTransactions && !it.forcedRotation }
        val rotCount = signals.setbackHints.count { it.forcedRotation && it.hadPingTransactions }

        if (grimCount > 0) {
            val weight = (35 + (grimCount - 1) * 10).coerceAtMost(55)
            evidence.add(
                AntiCheatEvidence(
                    EvidenceSource.SETBACK,
                    "$grimCount ping-correlated setback(s) with block resync",
                    AntiCheatProfile.GRIM_AC,
                    weight
                )
            )
        }
        if (ncpCount > 0) {
            val weight = (30 + (ncpCount - 1) * 10).coerceAtMost(50)
            evidence.add(
                AntiCheatEvidence(
                    EvidenceSource.SETBACK,
                    "$ncpCount hard setback(s) without ping transactions",
                    AntiCheatProfile.NCP,
                    weight
                )
            )
        }
        if (rotCount > 0) {
            val target = evidence
                .filter { it.suggestedProfile in rotationSetbackProfiles }
                .groupBy { it.suggestedProfile }
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<AntiCheatProfile, List<AntiCheatEvidence>>> { entry ->
                        entry.value.sumOf { it.weight }
                    }.thenBy { it.key.ordinal }
                )
                .firstOrNull()?.key ?: AntiCheatProfile.INTAVE
            val weight = (22 + (rotCount - 1) * 8).coerceAtMost(40)
            evidence.add(
                AntiCheatEvidence(
                    EvidenceSource.SETBACK,
                    "$rotCount forced-rotation setback(s) (Intave/Matrix/Vulcan check)",
                    target,
                    weight
                )
            )
        }
    }

    private fun evaluateChatHints(signals: AntiCheatSignals, evidence: MutableList<AntiCheatEvidence>) {
        val matched = LinkedHashMap<AntiCheatProfile, String>()
        for (hint in signals.chatHints) {
            val lower = hint.lowercase(Locale.ROOT)
            val profile = AntiCheatSignatures.chatHintMatchers.firstOrNull { (needle, _) ->
                lower.contains(needle)
            }?.second ?: continue
            matched.putIfAbsent(profile, hint.trim().take(64))
        }
        for ((profile, excerpt) in matched) {
            val weight = if (profile == AntiCheatProfile.VANILLA) 30 else 60
            evidence.add(AntiCheatEvidence(EvidenceSource.CHAT_HINT, "System chat hint: $excerpt", profile, weight))
        }
    }

    private fun evaluateServerPriorAndHybrid(
        normalizedHost: String?,
        isAnarchyHost: Boolean,
        evidence: MutableList<AntiCheatEvidence>
    ) {
        if (!normalizedHost.isNullOrEmpty()) {
            if (normalizedHost == "hypixel.net" || normalizedHost.endsWith(".hypixel.net")) {
                evidence.add(
                    AntiCheatEvidence(
                        EvidenceSource.SERVER_HINT,
                        "Hypixel server host prior ($normalizedHost)",
                        AntiCheatProfile.HYPIXEL,
                        35
                    )
                )
            } else if (isAnarchyHost) {
                evidence.add(
                    AntiCheatEvidence(
                        EvidenceSource.SERVER_HINT,
                        "Known anarchy host prior ($normalizedHost)",
                        AntiCheatProfile.ANARCHY_STRICT,
                        24
                    )
                )
            }
        }

        val grimScore = evidence.filter { it.suggestedProfile == AntiCheatProfile.GRIM_AC }.sumOf { it.weight }
        val ncpScore = evidence.filter { it.suggestedProfile == AntiCheatProfile.NCP }.sumOf { it.weight }
        val grimDirect = evidence
            .filter { it.suggestedProfile == AntiCheatProfile.GRIM_AC && it.source != EvidenceSource.SERVER_HINT }
            .sumOf { it.weight }
        val ncpDirect = evidence
            .filter { it.suggestedProfile == AntiCheatProfile.NCP && it.source != EvidenceSource.SERVER_HINT }
            .sumOf { it.weight }

        val qualifiesHybrid = (isAnarchyHost && grimScore >= 30 && ncpScore >= 30) ||
            (grimDirect >= 45 && ncpDirect >= 45)
        if (qualifiesHybrid) {
            val summary = if (isAnarchyHost) {
                "$HYBRID_SUMMARY_PREFIX on anarchy server"
            } else {
                HYBRID_SUMMARY_PREFIX
            }
            evidence.add(
                AntiCheatEvidence(
                    EvidenceSource.SERVER_HINT,
                    summary,
                    AntiCheatProfile.ANARCHY_STRICT,
                    maxOf(grimScore, ncpScore) + 25
                )
            )
        }
    }

    private fun evaluateNoPing(
        signals: AntiCheatSignals,
        isAnarchyHost: Boolean,
        hasPaperOrBukkitContext: Boolean,
        evidence: MutableList<AntiCheatEvidence>
    ) {
        val brand = signals.serverBrand?.trim().orEmpty()
        val lower = brand.lowercase(Locale.ROOT)
        val serverEngine = AntiCheatSignatures.isBukkitBrand(lower) ||
            AntiCheatSignatures.isProxyBrand(lower) ||
            hasPaperOrBukkitContext
        val vanilla = AntiCheatSignatures.isVanillaBrand(lower) && !serverEngine
        val engineLabel = brand.ifEmpty { "Paper/Bukkit" }
        val hasNcpSignal = evidence.any {
            it.suggestedProfile == AntiCheatProfile.NCP && it.source != EvidenceSource.SERVER_HINT
        }
        val hasDirectRealAc = evidence.any {
            it.suggestedProfile.isRealAntiCheat && it.source != EvidenceSource.SERVER_HINT
        }
        val addNoPing = { profile: AntiCheatProfile, weight: Int, summary: String ->
            evidence.add(AntiCheatEvidence(EvidenceSource.NO_PING, summary, profile, weight))
        }

        when {
            serverEngine && hasNcpSignal ->
                addNoPing(AntiCheatProfile.NCP, 40, "Zero ping transactions after grace on $engineLabel")
            serverEngine && isAnarchyHost && !hasDirectRealAc -> {
                addNoPing(AntiCheatProfile.ANARCHY_STRICT, 32, "Zero ping transactions after grace on anarchy $engineLabel server")
                addNoPing(AntiCheatProfile.NCP, 18, "No transaction pings (NCP-style anarchy)")
            }
            vanilla && signals.setbackHints.isEmpty() && !hasDirectRealAc ->
                addNoPing(AntiCheatProfile.VANILLA, 48, "Zero ping transactions after grace on $brand with no setbacks")
            serverEngine && !hasDirectRealAc -> {
                addNoPing(AntiCheatProfile.VANILLA, 22, "No active transaction-based anti-cheat pings on $engineLabel")
                addNoPing(AntiCheatProfile.NCP, 14, "Zero ping transactions after grace on $engineLabel (possible NCP/Vanilla)")
            }
            isAnarchyHost && !hasDirectRealAc ->
                addNoPing(AntiCheatProfile.ANARCHY_STRICT, 25, "Zero ping transactions after grace on known anarchy host")
            !hasDirectRealAc ->
                addNoPing(AntiCheatProfile.VANILLA, 18, "Zero ping transactions after grace (no transaction AC)")
        }
    }

    private fun resolveWinner(evidence: List<AntiCheatEvidence>): Pair<AntiCheatProfile, Int> {
        val grouped = evidence
            .filter { it.suggestedProfile != AntiCheatProfile.AUTO && it.suggestedProfile != AntiCheatProfile.UNKNOWN }
            .groupBy { it.suggestedProfile }
        if (grouped.isEmpty()) return AntiCheatProfile.UNKNOWN to 0

        val ranked = grouped.entries.sortedWith(
            compareByDescending<Map.Entry<AntiCheatProfile, List<AntiCheatEvidence>>> { entry ->
                entry.value.sumOf { it.weight }
            }.thenByDescending { entry ->
                entry.value.maxOf { it.weight }
            }.thenBy { it.key.ordinal }
        )

        val winner = ranked[0]
        val isHybridAnarchy = winner.key == AntiCheatProfile.ANARCHY_STRICT &&
            winner.value.any { it.summary.startsWith(HYBRID_SUMMARY_PREFIX) }

        val effectiveTopScore = if (isHybridAnarchy) {
            val grimScore = grouped[AntiCheatProfile.GRIM_AC].orEmpty().sumOf { it.weight }
            val ncpScore = grouped[AntiCheatProfile.NCP].orEmpty().sumOf { it.weight }
            ((grimScore + ncpScore) / 2.0).roundToInt()
        } else {
            winner.value.sumOf { it.weight }
        }

        val runnerUpScore = ranked.drop(1)
            .firstOrNull { entry -> !isHybridAnarchy || entry.key !in hybridConstituents }
            ?.value?.sumOf { it.weight } ?: 0

        val distinctSources = if (isHybridAnarchy) {
            evidence.filter { it.suggestedProfile in hybridConstituents }.map { it.source }.toSet().size
        } else {
            winner.value.map { it.source }.toSet().size
        }

        val baseConfidence = ((effectiveTopScore.toDouble() / FULL_CONFIDENCE_SCORE) * 100.0).coerceAtMost(95.0)
        val corroborationBonus = if (distinctSources >= 2) 4.0 else 0.0
        val rawConfidence = (baseConfidence + corroborationBonus).coerceAtMost(MAX_MULTIPLAYER_CONFIDENCE.toDouble())

        val conflictFactor = if (runnerUpScore > 0 && effectiveTopScore > 0) {
            val dominance = ((effectiveTopScore - runnerUpScore).toDouble() / effectiveTopScore.toDouble())
                .coerceIn(0.0, 1.0)
            0.45 + 0.55 * dominance
        } else {
            1.0
        }

        val confidence = (rawConfidence * conflictFactor)
            .roundToInt()
            .coerceIn(MIN_NONZERO_CONFIDENCE, MAX_MULTIPLAYER_CONFIDENCE)
        return winner.key to confidence
    }
}
