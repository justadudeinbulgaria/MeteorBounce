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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis

import net.minecraft.core.BlockPos
import java.util.EnumMap
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Pure heuristic scoring and alert rate-limiting engine ported from Anubis `AntiVanishModule`
 * and `AntiVanishHeuristics`.
 *
 * Probe transaction IDs allocated via [allocateProbeId] stay strictly within `30000..39999`,
 * disjoint from `ModuleFastLatency`'s `13370+` range.
 */
@Suppress("TooManyFunctions")
class AntiVanishAnalyzer(private val sensorRange: Double = 64.0) {

    enum class SignalKind {
        VANISH,
        INVISIBLE,
        PARTICLE,
        SOUND,
        BLOCK,
    }

    data class WatcherAlert(
        val name: String,
        val reason: String,
        val score: Int,
        val critical: Boolean,
    )

    private data class Detection(
        var name: String,
        var reason: String,
        var score: Int,
        var expiresAtMs: Long,
    )

    private data class Signal(
        val kind: SignalKind,
        val subject: String,
        val score: Int,
        val timeMs: Long,
    )

    private data class PendingRemoval(
        val uuid: UUID,
        val name: String,
        val score: Int,
    )

    private data class QueuedAlert(
        val eventKey: String,
        val alert: WatcherAlert,
    )

    private class TrackerState {
        val knownPlayers = HashMap<UUID, String>()
        val confirmedDepartures = HashMap<String, Long>()
        val selfPlacedBlocks = HashMap<Long, Long>()
        val detections = LinkedHashMap<String, Detection>()
        val signalCooldowns = HashMap<String, Long>()
        val announceCooldowns = HashMap<String, Long>()
        val announceTimes = ArrayDeque<Long>()
        val signals = ArrayDeque<Signal>()
        val pendingRemovals = ArrayDeque<PendingRemoval>()
        val queuedAlerts = ArrayDeque<QueuedAlert>()
        val activeProbeIds = ArrayDeque<Int>()

        var nextProbeId = PROBE_ID_MIN
        var lastSelfActionMs = Long.MIN_VALUE / 4
        var serverSendsLeaveMessages = false
        var criticalUntilMs = 0L
        var criticalWatcher = ""

        fun clear() {
            knownPlayers.clear()
            confirmedDepartures.clear()
            selfPlacedBlocks.clear()
            detections.clear()
            signalCooldowns.clear()
            announceCooldowns.clear()
            announceTimes.clear()
            signals.clear()
            pendingRemovals.clear()
            queuedAlerts.clear()
            activeProbeIds.clear()
            nextProbeId = PROBE_ID_MIN
            lastSelfActionMs = Long.MIN_VALUE / 4
            serverSendsLeaveMessages = false
            criticalUntilMs = 0L
            criticalWatcher = ""
        }
    }

    private val state = TrackerState()

    /**
     * Allocates the next command-suggestion probe transaction ID strictly inside `30000..39999`.
     */
    fun allocateProbeId(): Int {
        val id = state.nextProbeId
        state.nextProbeId = if (id >= PROBE_ID_MAX) PROBE_ID_MIN else id + 1
        state.activeProbeIds.addLast(id)
        while (state.activeProbeIds.size > MAX_TRACKED_PROBES) {
            state.activeProbeIds.removeFirst()
        }
        return id
    }

    fun isOwnProbeId(id: Int, consume: Boolean = false): Boolean {
        if (id !in PROBE_ID_MIN..PROBE_ID_MAX) {
            return false
        }
        return if (consume) state.activeProbeIds.remove(id) else id in state.activeProbeIds
    }

    fun recordSelfAction(nowMs: Long, blockPos: BlockPos? = null) {
        state.lastSelfActionMs = nowMs
        if (blockPos != null) {
            state.selfPlacedBlocks[blockPos.asLong()] = nowMs + SELF_BLOCK_TTL_MS
        }
    }

    fun onTabPlayerSeen(uuid: UUID, name: String, @Suppress("UNUSED_PARAMETER") nowMs: Long) {
        if (name.isBlank()) {
            return
        }
        state.knownPlayers[uuid] = name
        state.confirmedDepartures.remove(nameKey(name))
    }

    fun onTabRemove(uuid: UUID, nowMs: Long) {
        val name = state.knownPlayers[uuid] ?: return
        if (!isPlausiblePlayerName(name) || isDeparted(state, name, nowMs)) {
            return
        }

        state.pendingRemovals.removeAll { it.uuid == uuid }
        val score = if (state.serverSendsLeaveMessages) SCORE_VANISH_CONFIRMED else SCORE_VANISH_SILENT_TAB
        state.pendingRemovals.addLast(PendingRemoval(uuid, name, score))
    }

    fun onTabUnlisted(uuid: UUID, name: String, nowMs: Long) {
        val resolvedName = name.ifBlank { state.knownPlayers[uuid].orEmpty() }
        if (!isPlausiblePlayerName(resolvedName) || isDeparted(state, resolvedName, nowMs)) {
            return
        }

        recordDetection(
            state = state,
            key = "unlisted:${nameKey(resolvedName)}",
            kind = SignalKind.VANISH,
            subject = resolvedName,
            reason = "Vanish Event: hidden from TAB",
            score = SCORE_VANISH_CONFIRMED,
            nowMs = nowMs,
        )
    }

    fun onLeaveChat(name: String, nowMs: Long) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return
        }

        state.serverSendsLeaveMessages = true
        state.confirmedDepartures[nameKey(trimmed)] = nowMs + DEPARTURE_TTL_MS

        state.pendingRemovals.removeAll { pending -> nameMatchesLeave(trimmed, pending.name) }
        state.detections.entries.removeIf { (_, detection) ->
            detection.reason.startsWith("Vanish Event:") && nameMatchesLeave(trimmed, detection.name)
        }
        state.signals.removeAll { signal ->
            signal.kind == SignalKind.VANISH && nameMatchesLeave(trimmed, signal.subject)
        }
        state.queuedAlerts.removeAll { queued ->
            queued.alert.reason.startsWith("Vanish Event:") && nameMatchesLeave(trimmed, queued.alert.name)
        }
        if (state.criticalWatcher.isNotBlank() && nameMatchesLeave(trimmed, state.criticalWatcher)) {
            state.criticalWatcher = ""
            state.criticalUntilMs = 0L
        }
    }

    fun onCommandSuggestions(
        names: Collection<String>,
        visibleTabNames: Set<String>,
        nowMs: Long,
    ) {
        if (names.isEmpty()) {
            return
        }
        val visibleLower = visibleTabNames.mapTo(HashSet()) { nameKey(it) }
        val hidden = names
            .asSequence()
            .map { it.trim() }
            .filter { isPlausiblePlayerName(it) }
            .filter { nameKey(it) !in visibleLower }
            .filter { !isDeparted(state, it, nowMs) }
            .distinctBy { nameKey(it) }
            .toList()

        if (hidden.isEmpty() || hidden.size > MAX_SUGGESTION_HIDDEN) {
            return
        }

        for (name in hidden) {
            recordDetection(
                state = state,
                key = "probe:${nameKey(name)}",
                kind = SignalKind.VANISH,
                subject = name,
                reason = "Vanish Event: hidden but targetable",
                score = SCORE_PROBE_HIDDEN,
                nowMs = nowMs,
            )
        }
    }

    fun onOrphanSignal(
        kind: SignalKind,
        label: String,
        dist: Double,
        nowMs: Long,
        blockPos: BlockPos? = null,
    ) {
        if (dist < 0.0 || dist > sensorRange || isSelfSuppressed(state, kind, nowMs, blockPos)) {
            return
        }

        val (subject, reason, score) = formatOrphanSignal(kind, label, dist)
        val cooldownKey = "${kind.name}|${nameKey(subject)}"
        val lastSignal = state.signalCooldowns[cooldownKey]
        if (lastSignal != null && nowMs - lastSignal < SIGNAL_COOLDOWN_MS) {
            return
        }
        state.signalCooldowns[cooldownKey] = nowMs
        recordDetection(state, cooldownKey, kind, subject, reason, score, nowMs)
    }

    /**
     * Drains pending alerts up to the 6-announcements-per-4-seconds rate limit and per-key cooldown.
     */
    fun pollAlerts(nowMs: Long): List<WatcherAlert> {
        pruneState(state, nowMs)
        promotePendingRemovals(state, nowMs)

        if (state.queuedAlerts.isEmpty()) {
            return emptyList()
        }

        while (state.announceTimes.isNotEmpty() && nowMs - state.announceTimes.first() > ANNOUNCE_WINDOW_MS) {
            state.announceTimes.removeFirst()
        }

        val emitted = ArrayList<WatcherAlert>()
        while (state.queuedAlerts.isNotEmpty()) {
            val next = state.queuedAlerts.removeFirst()
            val lastAnnounced = state.announceCooldowns[next.eventKey]
            val cooldownElapsed = lastAnnounced == null || nowMs - lastAnnounced >= ANNOUNCE_COOLDOWN_MS
            if (cooldownElapsed && state.announceTimes.size < MAX_ANNOUNCE_PER_WINDOW) {
                state.announceCooldowns[next.eventKey] = nowMs
                state.announceTimes.addLast(nowMs)
                emitted.add(next.alert)
            }
        }
        return emitted
    }

    fun activeSummary(nowMs: Long): String? {
        pruneState(state, nowMs)
        if (nowMs < state.criticalUntilMs && state.criticalWatcher.isNotBlank()) {
            return state.criticalWatcher
        }
        val activeNames = state.detections.values
            .filter { it.expiresAtMs > nowMs && it.name.isNotBlank() }
            .sortedWith(compareByDescending<Detection> { it.score }.thenBy { it.name.lowercase(Locale.ROOT) })
        if (activeNames.isEmpty()) {
            return null
        }
        val top = activeNames.first().name
        return if (activeNames.size == 1) top else "$top +${activeNames.size - 1}"
    }

    fun reset() {
        state.clear()
    }

    private fun promotePendingRemovals(s: TrackerState, nowMs: Long) {
        while (s.pendingRemovals.isNotEmpty()) {
            val pending = s.pendingRemovals.removeFirst()
            if (isDeparted(s, pending.name, nowMs)) {
                continue
            }
            recordDetection(
                state = s,
                key = "tabremove:${pending.uuid}",
                kind = SignalKind.VANISH,
                subject = pending.name,
                reason = "Vanish Event: silent TAB disappearance",
                score = pending.score,
                nowMs = nowMs,
            )
        }
    }

    private fun recordDetection(
        state: TrackerState,
        key: String,
        kind: SignalKind,
        subject: String,
        reason: String,
        score: Int,
        nowMs: Long,
    ) {
        state.signals.addLast(Signal(kind, subject, score, nowMs))
        val existing = state.detections[key]
        if (existing == null) {
            state.detections[key] = Detection(subject, reason, score, nowMs + DETECTION_TTL_MS)
        } else {
            existing.name = subject
            existing.expiresAtMs = maxOf(existing.expiresAtMs, nowMs + DETECTION_TTL_MS)
            if (score >= existing.score) {
                existing.reason = reason
                existing.score = score
            }
        }

        val critical = evaluateCritical(state, nowMs, subject) || score >= SCORE_PROBE_HIDDEN
        if (critical && isPlausiblePlayerName(subject)) {
            state.criticalWatcher = subject
            state.criticalUntilMs = nowMs + CRITICAL_DISPLAY_MS
        }

        state.queuedAlerts.addLast(QueuedAlert(key, WatcherAlert(subject, reason, score, critical)))
    }

    private fun evaluateCritical(s: TrackerState, nowMs: Long, fallbackSubject: String): Boolean {
        while (s.signals.isNotEmpty() && nowMs - s.signals.first().timeMs > SIGNAL_WINDOW_MS) {
            s.signals.removeFirst()
        }
        val strongest = EnumMap<SignalKind, Int>(SignalKind::class.java)
        for (signal in s.signals) {
            strongest.merge(signal.kind, signal.score, ::maxOf)
        }
        val totalScore = strongest.values.sum()
        if (strongest.size >= 2 && totalScore >= CRITICAL_SCORE) {
            if (isPlausiblePlayerName(fallbackSubject)) {
                s.criticalWatcher = fallbackSubject
            }
            s.criticalUntilMs = nowMs + CRITICAL_DISPLAY_MS
            return true
        }
        return false
    }

    private fun formatOrphanSignal(kind: SignalKind, label: String, dist: Double): Triple<String, String, Int> =
        when (kind) {
            SignalKind.INVISIBLE -> Triple(label.ifBlank { "Invisible" }, "Invisible Entity: $label", CRITICAL_SCORE)
            SignalKind.PARTICLE -> Triple("${dist.roundToInt()}m", "Ghost Particle: $label", SCORE_PARTICLE)
            SignalKind.SOUND -> Triple("${dist.roundToInt()}m", "Suspicious Sound: $label", SCORE_SOUND)
            SignalKind.BLOCK -> Triple("${dist.roundToInt()}m", "Ghost Block: $label", SCORE_BLOCK)
            SignalKind.VANISH -> Triple(label.ifBlank { "Unknown" }, "Vanish Event: $label", SCORE_PROBE_HIDDEN)
        }

    private fun isSelfSuppressed(s: TrackerState, kind: SignalKind, nowMs: Long, blockPos: BlockPos?): Boolean {
        if (kind != SignalKind.SOUND && kind != SignalKind.PARTICLE && kind != SignalKind.BLOCK) {
            return false
        }
        if (nowMs - s.lastSelfActionMs < SELF_ACTION_GRACE_MS) {
            return true
        }
        val until = blockPos?.let { s.selfPlacedBlocks[it.asLong()] }
        return until != null && until > nowMs
    }

    private fun isDeparted(s: TrackerState, name: String, nowMs: Long): Boolean {
        val directUntil = s.confirmedDepartures[nameKey(name)]
        if (directUntil != null && directUntil > nowMs) {
            return true
        }
        return s.confirmedDepartures.any { (leftName, until) ->
            until > nowMs && nameMatchesLeave(leftName, name)
        }
    }

    private fun pruneState(s: TrackerState, nowMs: Long) {
        s.detections.entries.removeIf { it.value.expiresAtMs <= nowMs }
        s.confirmedDepartures.entries.removeIf { it.value <= nowMs }
        s.selfPlacedBlocks.entries.removeIf { it.value <= nowMs }
        s.signalCooldowns.entries.removeIf { nowMs - it.value > COOLDOWN_PRUNE_MS }
        s.announceCooldowns.entries.removeIf { nowMs - it.value > COOLDOWN_PRUNE_MS }
        while (s.signals.isNotEmpty() && nowMs - s.signals.first().timeMs > SIGNAL_WINDOW_MS) {
            s.signals.removeFirst()
        }
    }

    companion object {
        const val PROBE_ID_MIN = 30_000
        const val PROBE_ID_MAX = 39_999
        private const val MAX_TRACKED_PROBES = 16
        private const val MAX_SUGGESTION_HIDDEN = 12

        private const val SIGNAL_WINDOW_MS = 15_000L
        private const val DETECTION_TTL_MS = 20_000L
        private const val CRITICAL_SCORE = 35
        private const val CRITICAL_DISPLAY_MS = 7_000L
        private const val SIGNAL_COOLDOWN_MS = 3_000L
        private const val ANNOUNCE_COOLDOWN_MS = 1_500L
        private const val ANNOUNCE_WINDOW_MS = 4_000L
        private const val MAX_ANNOUNCE_PER_WINDOW = 6
        private const val SELF_ACTION_GRACE_MS = 1_000L
        private const val SELF_BLOCK_TTL_MS = 6_000L
        private const val DEPARTURE_TTL_MS = 5_000L
        private const val COOLDOWN_PRUNE_MS = 60_000L

        private const val SCORE_VANISH_CONFIRMED = 100
        private const val SCORE_PROBE_HIDDEN = 90
        private const val SCORE_VANISH_SILENT_TAB = 30
        private const val SCORE_PARTICLE = 16
        private const val SCORE_SOUND = 14
        private const val SCORE_BLOCK = 14

        fun isPlausiblePlayerName(name: String?): Boolean {
            val trimmed = name?.trim() ?: return false
            return trimmed.length in 3..16 && !trimmed.contains(' ')
        }

        private fun nameMatchesLeave(leaveTextOrName: String, playerName: String): Boolean {
            val left = nameKey(leaveTextOrName)
            val target = nameKey(playerName)
            return left == target || left.startsWith("$target ") || " $left ".contains(" $target ")
        }

        private fun nameKey(name: String): String = name.trim().lowercase(Locale.ROOT)
    }
}
