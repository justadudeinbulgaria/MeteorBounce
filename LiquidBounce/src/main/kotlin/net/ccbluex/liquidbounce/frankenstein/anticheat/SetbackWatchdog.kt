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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Reason a `ClientboundPlayerPositionPacket` was classified as a legitimate server teleport
 * rather than an anti-cheat setback.
 */
enum class TeleportIgnoreReason(val displayName: String) {
    LOGIN_OR_RESPAWN_GRACE("Login/respawn grace"),
    ENDER_PEARL("Ender pearl"),
    CHORUS_FRUIT("Chorus fruit"),
    LARGE_TELEPORT("Large server teleport"),
    BED_WAKE("Bed wake"),
    DEAD_OR_SPECTATOR("Dead or spectator")
}

/**
 * Outcome of [TeleportContextFilter.evaluate] for a single incoming position packet.
 */
data class TeleportFilterResult(
    val isRealSetback: Boolean,
    val ignoreReason: TeleportIgnoreReason? = null
)

/**
 * Pure, clock-injectable filter distinguishing genuine anti-cheat setbacks from legitimate
 * server teleports (login/world-change/respawn grace, ender pearls, chorus fruit, bed wake,
 * cross-chunk `/tp`/`/spawn`/portal jumps, and dead/spectator state).
 */
class TeleportContextFilter(
    loginGraceTicks: Int = DEFAULT_LOGIN_GRACE_TICKS,
    respawnGraceMs: Long = DEFAULT_RESPAWN_GRACE_MS,
    enderPearlWindowMs: Long = DEFAULT_ENDER_PEARL_WINDOW_MS,
    chorusFruitWindowMs: Long = DEFAULT_CHORUS_FRUIT_WINDOW_MS,
    bedWakeWindowMs: Long = DEFAULT_BED_WAKE_WINDOW_MS,
    largeTeleportDistance: Double = DEFAULT_LARGE_TELEPORT_DISTANCE
) {

    private val safeLoginGraceTicks: Int = loginGraceTicks.coerceAtLeast(0)
    private val safeRespawnGraceMs: Long = respawnGraceMs.coerceAtLeast(0L)
    private val safeEnderPearlWindowMs: Long = enderPearlWindowMs.coerceAtLeast(0L)
    private val safeChorusFruitWindowMs: Long = chorusFruitWindowMs.coerceAtLeast(0L)
    private val safeBedWakeWindowMs: Long = bedWakeWindowMs.coerceAtLeast(0L)
    private val safeLargeTeleportDistance: Double =
        if (largeTeleportDistance.isFinite() && largeTeleportDistance >= 0.0) {
            largeTeleportDistance
        } else {
            DEFAULT_LARGE_TELEPORT_DISTANCE
        }

    private val lock = Any()
    private val ignoredCount = AtomicInteger(0)

    private var lastLoginOrRespawnMs: Long? = null
    private var lastEnderPearlMs: Long? = null
    private var lastChorusFruitMs: Long? = null
    private var lastBedWakeMs: Long? = null

    val ignoredTeleportsCount: Int
        get() = ignoredCount.get()

    fun onLoginOrWorldChange(nowMs: Long) {
        synchronized(lock) {
            lastLoginOrRespawnMs = nowMs
            lastEnderPearlMs = null
            lastChorusFruitMs = null
            lastBedWakeMs = null
        }
    }

    fun onRespawn(nowMs: Long) {
        synchronized(lock) {
            lastLoginOrRespawnMs = nowMs
            lastEnderPearlMs = null
            lastChorusFruitMs = null
            lastBedWakeMs = null
        }
    }

    fun onEnderPearlUsed(nowMs: Long) {
        synchronized(lock) {
            lastEnderPearlMs = nowMs
        }
    }

    fun onChorusFruitConsumed(nowMs: Long) {
        synchronized(lock) {
            lastChorusFruitMs = nowMs
        }
    }

    fun onBedWake(nowMs: Long) {
        synchronized(lock) {
            lastBedWakeMs = nowMs
        }
    }

    /**
     * Classifies an incoming server position teleport packet at [nowMs].
     *
     * One-shot item/action windows (`ENDER_PEARL`, `CHORUS_FRUIT`, `BED_WAKE`) are consumed on
     * match so a subsequent real setback within the remaining window is not wrongly swallowed.
     */
    fun evaluate(
        nowMs: Long,
        playerTickCount: Int,
        distance: Double,
        forcedRotationOnly: Boolean = false,
        isDeadOrSpectator: Boolean = false
    ): TeleportFilterResult = synchronized(lock) {
        val reason = findIgnoreReasonLocked(
            nowMs = nowMs,
            playerTickCount = playerTickCount,
            distance = distance,
            forcedRotationOnly = forcedRotationOnly,
            isDeadOrSpectator = isDeadOrSpectator
        )
        if (reason != null) {
            ignoredCount.incrementAndGet()
            TeleportFilterResult(isRealSetback = false, ignoreReason = reason)
        } else {
            TeleportFilterResult(isRealSetback = true, ignoreReason = null)
        }
    }

    fun reset() {
        synchronized(lock) {
            lastLoginOrRespawnMs = null
            lastEnderPearlMs = null
            lastChorusFruitMs = null
            lastBedWakeMs = null
            ignoredCount.set(0)
        }
    }

    private fun findIgnoreReasonLocked(
        nowMs: Long,
        playerTickCount: Int,
        distance: Double,
        forcedRotationOnly: Boolean,
        isDeadOrSpectator: Boolean
    ): TeleportIgnoreReason? {
        val safeDistance = if (distance.isFinite()) abs(distance) else 0.0
        val isInPlaceForcedRotation = forcedRotationOnly && safeDistance < FORCED_ROTATION_MAX_DISTANCE
        val isLargeTeleport = !isInPlaceForcedRotation && safeDistance > safeLargeTeleportDistance
        val inRespawnGrace = isRespawnGraceActiveLocked(nowMs)

        return when {
            isDeadOrSpectator -> TeleportIgnoreReason.DEAD_OR_SPECTATOR
            playerTickCount <= safeLoginGraceTicks || inRespawnGrace ->
                TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE
            !isInPlaceForcedRotation &&
                consumeWindowLocked(nowMs, lastEnderPearlMs, safeEnderPearlWindowMs) { lastEnderPearlMs = null } ->
                TeleportIgnoreReason.ENDER_PEARL
            !isInPlaceForcedRotation &&
                consumeWindowLocked(nowMs, lastChorusFruitMs, safeChorusFruitWindowMs) { lastChorusFruitMs = null } ->
                TeleportIgnoreReason.CHORUS_FRUIT
            consumeWindowLocked(nowMs, lastBedWakeMs, safeBedWakeWindowMs) { lastBedWakeMs = null } ->
                TeleportIgnoreReason.BED_WAKE
            isLargeTeleport -> TeleportIgnoreReason.LARGE_TELEPORT
            else -> null
        }
    }

    private fun isRespawnGraceActiveLocked(nowMs: Long): Boolean {
        val recordedMs = lastLoginOrRespawnMs ?: return false
        val elapsed = nowMs - recordedMs
        if (elapsed in -CLOCK_SKEW_TOLERANCE_MS..safeRespawnGraceMs) return true
        lastLoginOrRespawnMs = null
        return false
    }

    private inline fun consumeWindowLocked(
        nowMs: Long,
        recordedMs: Long?,
        windowMs: Long,
        clear: () -> Unit
    ): Boolean {
        if (recordedMs == null) return false
        val elapsed = nowMs - recordedMs
        if (elapsed in -CLOCK_SKEW_TOLERANCE_MS..windowMs) {
            clear()
            return true
        }
        clear()
        return false
    }

    companion object {
        const val DEFAULT_LOGIN_GRACE_TICKS: Int = 30
        const val DEFAULT_RESPAWN_GRACE_MS: Long = 2_500L
        const val DEFAULT_ENDER_PEARL_WINDOW_MS: Long = 3_500L
        const val DEFAULT_CHORUS_FRUIT_WINDOW_MS: Long = 1_500L
        const val DEFAULT_BED_WAKE_WINDOW_MS: Long = 1_000L
        const val DEFAULT_LARGE_TELEPORT_DISTANCE: Double = 16.0
        const val FORCED_ROTATION_MAX_DISTANCE: Double = 0.5
        const val CLOCK_SKEW_TOLERANCE_MS: Long = 500L
    }
}

/**
 * Snapshot of an active module eligible for setback culprit attribution.
 */
data class ActiveModuleCandidate(
    val name: String,
    val isMovementCategory: Boolean,
    val isHighRisk: Boolean,
    val isFlaggable: Boolean,
    val lastEnabledMs: Long = 0L
)

/**
 * Record of a single module temporarily paused by the setback watchdog.
 */
data class PausedModule(
    val moduleName: String,
    val pausedAtMs: Long,
    val resumeAtMs: Long?,
    val reason: String
)

/**
 * Escalation stage chosen by [SetbackCulpritTracker.onRealSetback].
 */
enum class WatchdogStage {
    SETTLE_ONLY,
    STEP_DOWN,
    PAUSE_CULPRIT,
    ALERT_ONLY
}

/**
 * Actionable decision produced by [SetbackCulpritTracker.onRealSetback].
 */
data class WatchdogDecision(
    val stage: WatchdogStage,
    val culpritModule: String?,
    val shouldSettle: Boolean,
    val shouldRequestStepDown: Boolean,
    val shouldPauseCulprit: Boolean,
    val windowCount: Int,
    val ratePerMinute: Float,
    val record: WatchdogEventRecord
)

/**
 * Pure, thread-safe setback culprit ranker and escalating recovery tracker.
 *
 * Replaces unconditional full-category disables with progressive escalation:
 * 1st setback → settle only, 2nd..(< threshold) → settle + step down culprit,
 * threshold reached → pause ONLY the highest-scoring non-exempt culprit with optional
 * auto-resume cooldown and burst reset so remaining modules do not cascade-disable.
 */
@Suppress("TooManyFunctions") // cohesive public API for setback tracking, culprit attribution, cooldowns & exempt pins
class SetbackCulpritTracker(
    timeWindowMs: Long = DEFAULT_TIME_WINDOW_MS,
    flagThreshold: Int = DEFAULT_FLAG_THRESHOLD,
    initialExemptModules: Set<String> = emptySet()
) {

    private data class ScoredCandidate(
        val name: String,
        val score: Int,
        val enabledMs: Long
    )

    private val lock = Any()
    private val burstTimestamps = ArrayDeque<Long>()
    private val rateTimestamps = ArrayDeque<Long>()
    private val recentEvents = ArrayDeque<WatchdogEventRecord>(MAX_RECENT_EVENTS)
    private val enabledTimestamps = HashMap<String, Long>()
    private val exemptModules = LinkedHashMap<String, String>()
    private val pausedModules = LinkedHashMap<String, PausedModule>()

    private var realFlagsTotal: Int = 0
    private var lastPauseAtMs: Long? = null
    private var currentTimeWindowMs: Long = timeWindowMs.coerceAtLeast(MIN_TIME_WINDOW_MS)
    private var currentFlagThreshold: Int = flagThreshold.coerceIn(MIN_FLAG_THRESHOLD, MAX_FLAG_THRESHOLD)

    var timeWindowMs: Long
        get() = synchronized(lock) { currentTimeWindowMs }
        set(value) = synchronized(lock) {
            currentTimeWindowMs = value.coerceAtLeast(MIN_TIME_WINDOW_MS)
        }

    var flagThreshold: Int
        get() = synchronized(lock) { currentFlagThreshold }
        set(value) = synchronized(lock) {
            currentFlagThreshold = value.coerceIn(MIN_FLAG_THRESHOLD, MAX_FLAG_THRESHOLD)
        }

    init {
        setExemptModules(initialExemptModules)
    }

    /**
     * Records when [moduleName] was enabled (monotonically non-regressing) and cancels any
     * pending auto-resume entry that predates or coincides with [nowMs].
     */
    fun onModuleEnabled(moduleName: String, nowMs: Long) {
        val normalized = normalizeModuleName(moduleName)
        if (normalized.isEmpty()) return
        synchronized(lock) {
            val existing = enabledTimestamps[normalized]
            enabledTimestamps[normalized] = if (existing != null) maxOf(existing, nowMs) else nowMs
            val paused = pausedModules[normalized]
            if (paused != null && nowMs >= paused.pausedAtMs) {
                pausedModules.remove(normalized)
            }
        }
    }

    /**
     * Ranks active flaggable modules deterministically, excluding exempt and still-paused modules
     * as well as non-risk candidates (`!isFlaggable && !isMovementCategory && !isHighRisk`).
     */
    fun rankCulprit(activeFlaggableModules: List<ActiveModuleCandidate>, nowMs: Long): String? =
        synchronized(lock) {
            rankCulpritLocked(activeFlaggableModules, nowMs)
        }

    /**
     * Records a confirmed anti-cheat setback and returns the escalating recovery [WatchdogDecision].
     */
    fun onRealSetback(
        nowMs: Long,
        deltaDistance: Double,
        forcedRotation: Boolean = false,
        activeCandidates: List<ActiveModuleCandidate> = emptyList(),
        autoDisableMovement: Boolean = true,
        autoResumeCooldownMs: Long = 0L
    ): WatchdogDecision = synchronized(lock) {
        realFlagsTotal++
        val inPostPauseGrace = isInPostPauseGraceLocked(nowMs)
        recordBurstTimestampLocked(nowMs, inPostPauseGrace)
        appendTimestampMonotonicLocked(rateTimestamps, nowMs)

        val windowCount = burstTimestamps.size
        val ratePerMinute = computeRatePerMinuteLocked(rateTimestamps.size)
        val culprit = rankCulpritLocked(activeCandidates, nowMs)
        val safeDistance = if (deltaDistance.isFinite()) abs(deltaDistance) else 0.0

        val stage = resolveStageLocked(windowCount, autoDisableMovement, culprit, inPostPauseGrace)
        val shouldRequestStepDown = stage == WatchdogStage.STEP_DOWN && culprit != null
        val shouldPauseCulprit = stage == WatchdogStage.PAUSE_CULPRIT && culprit != null

        if (shouldPauseCulprit) {
            pauseCulpritLocked(
                culprit = checkNotNull(culprit),
                nowMs = nowMs,
                windowCount = windowCount,
                autoResumeCooldownMs = autoResumeCooldownMs
            )
        }

        val record = WatchdogEventRecord(
            timestampMs = nowMs,
            ignored = false,
            reason = if (forcedRotation) "Forced-rotation setback" else "Rubberband setback",
            culpritModule = culprit,
            actionTaken = formatActionTaken(stage, culprit),
            distance = safeDistance
        )
        appendEventLocked(record)

        WatchdogDecision(
            stage = stage,
            culpritModule = culprit,
            shouldSettle = true,
            shouldRequestStepDown = shouldRequestStepDown,
            shouldPauseCulprit = shouldPauseCulprit,
            windowCount = windowCount,
            ratePerMinute = ratePerMinute,
            record = record
        )
    }

    /**
     * Records a filtered legitimate teleport in the bounded event timeline without counting it
     * toward setback totals or escalation thresholds.
     */
    fun recordIgnoredTeleport(
        nowMs: Long,
        reason: TeleportIgnoreReason,
        distance: Double
    ): WatchdogEventRecord = synchronized(lock) {
        val safeDistance = if (distance.isFinite()) abs(distance) else 0.0
        val record = WatchdogEventRecord(
            timestampMs = nowMs,
            ignored = true,
            reason = reason.displayName,
            culpritModule = null,
            actionTaken = "Ignored",
            distance = safeDistance
        )
        appendEventLocked(record)
        record
    }

    /**
     * Returns and removes all paused modules whose auto-resume cooldown has elapsed at [nowMs].
     */
    fun pollDueResumes(nowMs: Long): List<String> = synchronized(lock) {
        val dueEntries = mutableListOf<PausedModule>()
        val iterator = pausedModules.entries.iterator()
        while (iterator.hasNext()) {
            val paused = iterator.next().value
            val resumeAt = paused.resumeAtMs
            if (resumeAt != null && nowMs >= resumeAt) {
                dueEntries.add(paused)
                iterator.remove()
            }
        }
        dueEntries.sortWith(
            compareBy<PausedModule> { it.pausedAtMs }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.moduleName }
                .thenBy { it.moduleName }
        )
        dueEntries.map { it.moduleName }
    }

    /**
     * Cancels any pending auto-resume for [moduleName] (e.g. when the user toggles it manually).
     */
    fun cancelAutoResume(moduleName: String) {
        val normalized = normalizeModuleName(moduleName)
        if (normalized.isEmpty()) return
        synchronized(lock) {
            pausedModules.remove(normalized)
        }
    }

    /**
     * Pins or unpins [moduleName] as exempt from watchdog culprit disabling using exact trimmed
     * case-insensitive name matching (consistent with `AntiCheatAdapter`; engine-suffixed names
     * such as `"Speed - Meteor"` are matched distinctly from `"Speed"`).
     */
    fun setExempt(moduleName: String, exempt: Boolean) {
        val trimmed = moduleName.trim()
        val normalized = normalizeModuleName(trimmed)
        if (normalized.isEmpty()) return
        synchronized(lock) {
            if (exempt) {
                exemptModules[normalized] = trimmed
            } else {
                exemptModules.remove(normalized)
            }
        }
    }

    /**
     * Atomically replaces the exempt module pin set with [modules] using exact trimmed
     * case-insensitive name matching.
     */
    fun setExemptModules(modules: Set<String>) {
        synchronized(lock) {
            exemptModules.clear()
            for (moduleName in modules) {
                val trimmed = moduleName.trim()
                if (trimmed.isNotEmpty()) {
                    exemptModules[normalizeModuleName(trimmed)] = trimmed
                }
            }
        }
    }

    /**
     * Returns `true` if [moduleName] is pinned exempt using exact trimmed case-insensitive name
     * matching (consistent with `AntiCheatAdapter`; `"Speed"` does not match `"Speed - Meteor"`).
     */
    fun isExempt(moduleName: String): Boolean {
        val normalized = normalizeModuleName(moduleName)
        if (normalized.isEmpty()) return false
        return synchronized(lock) { normalized in exemptModules }
    }

    fun getExemptModules(): List<String> = synchronized(lock) {
        exemptModules.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    fun getPausedModules(): List<PausedModule> = synchronized(lock) {
        pausedModules.values.toList()
    }

    fun getRecentEvents(): List<WatchdogEventRecord> = synchronized(lock) {
        recentEvents.toList()
    }

    fun getRealFlagsTotal(): Int = synchronized(lock) { realFlagsTotal }

    fun getFlagRatePerMinute(nowMs: Long): Float = synchronized(lock) {
        pruneTimestampsLocked(rateTimestamps, nowMs)
        computeRatePerMinuteLocked(rateTimestamps.size)
    }

    /**
     * Clears per-session setback history, totals, burst/rate windows, paused modules, and toggle
     * timestamps while preserving user-configured exempt module pins and tuning thresholds.
     */
    fun resetSession() {
        synchronized(lock) {
            realFlagsTotal = 0
            lastPauseAtMs = null
            burstTimestamps.clear()
            rateTimestamps.clear()
            recentEvents.clear()
            pausedModules.clear()
            enabledTimestamps.clear()
        }
    }

    /**
     * Full state wipe (including user exempt module pins) intended for `SelfDestruct`.
     */
    fun clear() {
        synchronized(lock) {
            realFlagsTotal = 0
            lastPauseAtMs = null
            burstTimestamps.clear()
            rateTimestamps.clear()
            recentEvents.clear()
            pausedModules.clear()
            enabledTimestamps.clear()
            exemptModules.clear()
        }
    }

    private fun rankCulpritLocked(activeCandidates: List<ActiveModuleCandidate>, nowMs: Long): String? {
        var best: ScoredCandidate? = null

        for (candidate in activeCandidates) {
            val normalized = normalizeModuleName(candidate.name)
            val eligible = normalized.isNotEmpty() &&
                (candidate.isFlaggable || candidate.isMovementCategory || candidate.isHighRisk)
            val excluded = normalized in exemptModules || isStillPausedLocked(normalized, candidate.lastEnabledMs)
            if (!eligible || excluded) continue

            val effectiveEnabledMs = resolveEffectiveEnabledMsLocked(normalized, candidate.lastEnabledMs)
            val scored = ScoredCandidate(
                name = candidate.name,
                score = scoreCandidate(candidate, effectiveEnabledMs, nowMs),
                enabledMs = effectiveEnabledMs ?: Long.MIN_VALUE
            )
            if (isHigherPriority(scored, best)) {
                best = scored
            }
        }
        return best?.name
    }

    private fun isStillPausedLocked(normalized: String, candidateLastEnabledMs: Long): Boolean {
        val paused = pausedModules[normalized] ?: return false
        if (candidateLastEnabledMs > paused.pausedAtMs) {
            pausedModules.remove(normalized)
            return false
        }
        return true
    }

    private fun resolveEffectiveEnabledMsLocked(normalizedName: String, candidateLastEnabledMs: Long): Long? {
        val trackedMs = enabledTimestamps[normalizedName]
        val candidateMs = candidateLastEnabledMs.takeIf { it > 0L }
        return when {
            trackedMs != null && candidateMs != null -> maxOf(trackedMs, candidateMs)
            trackedMs != null -> trackedMs
            else -> candidateMs
        }
    }

    private fun scoreCandidate(
        candidate: ActiveModuleCandidate,
        effectiveEnabledMs: Long?,
        nowMs: Long
    ): Int {
        var score = 0
        if (effectiveEnabledMs != null && (nowMs - effectiveEnabledMs) in 0L until RECENTLY_ENABLED_WINDOW_MS) {
            score += SCORE_RECENTLY_ENABLED
        }
        if (candidate.isHighRisk) score += SCORE_HIGH_RISK
        if (candidate.isMovementCategory) score += SCORE_MOVEMENT_CATEGORY
        if (candidate.isFlaggable) score += SCORE_FLAGGABLE
        return score
    }

    private fun isHigherPriority(candidate: ScoredCandidate, currentBest: ScoredCandidate?): Boolean = when {
        currentBest == null -> true
        candidate.score != currentBest.score -> candidate.score > currentBest.score
        candidate.enabledMs != currentBest.enabledMs -> candidate.enabledMs > currentBest.enabledMs
        else -> {
            val caseInsensitive = String.CASE_INSENSITIVE_ORDER.compare(candidate.name, currentBest.name)
            if (caseInsensitive != 0) caseInsensitive < 0 else candidate.name < currentBest.name
        }
    }

    private fun pauseCulpritLocked(
        culprit: String,
        nowMs: Long,
        windowCount: Int,
        autoResumeCooldownMs: Long
    ) {
        val resumeAtMs = when {
            autoResumeCooldownMs <= 0L -> null
            nowMs > Long.MAX_VALUE - autoResumeCooldownMs -> Long.MAX_VALUE
            else -> nowMs + autoResumeCooldownMs
        }
        pausedModules[normalizeModuleName(culprit)] = PausedModule(
            moduleName = culprit,
            pausedAtMs = nowMs,
            resumeAtMs = resumeAtMs,
            reason = "$windowCount setbacks in ${currentTimeWindowMs}ms"
        )
        lastPauseAtMs = nowMs
        burstTimestamps.clear()
    }

    private fun isInPostPauseGraceLocked(nowMs: Long): Boolean {
        val pausedAt = lastPauseAtMs ?: return false
        val elapsed = nowMs - pausedAt
        if (elapsed < 0L || elapsed >= DEFAULT_POST_PAUSE_GRACE_MS) {
            lastPauseAtMs = null
            burstTimestamps.clear()
            return false
        }
        return true
    }

    private fun recordBurstTimestampLocked(nowMs: Long, inPostPauseGrace: Boolean) {
        if (!inPostPauseGrace) {
            appendTimestampMonotonicLocked(burstTimestamps, nowMs)
            return
        }
        pruneTimestampsLocked(burstTimestamps, nowMs)
        if (burstTimestamps.isEmpty()) {
            appendTimestampMonotonicLocked(burstTimestamps, nowMs)
        }
    }

    private fun resolveStageLocked(
        windowCount: Int,
        autoDisableMovement: Boolean,
        culprit: String?,
        inPostPauseGrace: Boolean
    ): WatchdogStage = when {
        inPostPauseGrace -> WatchdogStage.SETTLE_ONLY
        windowCount >= currentFlagThreshold && autoDisableMovement && culprit != null -> WatchdogStage.PAUSE_CULPRIT
        windowCount >= currentFlagThreshold -> WatchdogStage.ALERT_ONLY
        culprit == null -> WatchdogStage.SETTLE_ONLY
        currentFlagThreshold == 2 && windowCount == 1 -> WatchdogStage.STEP_DOWN
        windowCount <= 1 -> WatchdogStage.SETTLE_ONLY
        else -> WatchdogStage.STEP_DOWN
    }

    private fun formatActionTaken(stage: WatchdogStage, culprit: String?): String = when (stage) {
        WatchdogStage.SETTLE_ONLY -> "Settle"
        WatchdogStage.STEP_DOWN -> if (culprit != null) "Step down $culprit" else "Settle"
        WatchdogStage.PAUSE_CULPRIT -> if (culprit != null) "Paused $culprit" else "Alert only"
        WatchdogStage.ALERT_ONLY -> "Alert only"
    }

    private fun appendTimestampMonotonicLocked(deque: ArrayDeque<Long>, nowMs: Long) {
        pruneTimestampsLocked(deque, nowMs)
        val monotonicTs = if (deque.isNotEmpty() && nowMs < deque.last()) deque.last() else nowMs
        deque.addLast(monotonicTs)
    }

    private fun pruneTimestampsLocked(deque: ArrayDeque<Long>, nowMs: Long) {
        val window = currentTimeWindowMs
        while (deque.isNotEmpty() && nowMs - deque.last() < -CLOCK_SKEW_TOLERANCE_MS) {
            deque.removeLast()
        }
        while (deque.isNotEmpty()) {
            val age = nowMs - deque.first()
            if (age > window || age < -CLOCK_SKEW_TOLERANCE_MS) {
                deque.removeFirst()
            } else {
                break
            }
        }
    }

    private fun computeRatePerMinuteLocked(countInWindow: Int): Float =
        countInWindow * (MS_PER_MINUTE / currentTimeWindowMs.coerceAtLeast(MIN_TIME_WINDOW_MS))

    private fun appendEventLocked(record: WatchdogEventRecord) {
        if (recentEvents.size >= MAX_RECENT_EVENTS) {
            recentEvents.removeFirst()
        }
        recentEvents.addLast(record)
    }

    companion object {
        const val DEFAULT_TIME_WINDOW_MS: Long = 5_000L
        const val DEFAULT_POST_PAUSE_GRACE_MS: Long = 1_200L
        const val MIN_TIME_WINDOW_MS: Long = 1_000L
        const val DEFAULT_FLAG_THRESHOLD: Int = 3
        const val MIN_FLAG_THRESHOLD: Int = 1
        const val MAX_FLAG_THRESHOLD: Int = 10
        const val MAX_RECENT_EVENTS: Int = 30
        const val RECENTLY_ENABLED_WINDOW_MS: Long = 10_000L
        const val CLOCK_SKEW_TOLERANCE_MS: Long = 500L

        const val SCORE_RECENTLY_ENABLED: Int = 40
        const val SCORE_HIGH_RISK: Int = 30
        const val SCORE_MOVEMENT_CATEGORY: Int = 15
        const val SCORE_FLAGGABLE: Int = 10

        private const val MS_PER_MINUTE: Float = 60_000.0f

        private val HIGH_RISK_TOKENS: Set<String> = setOf(
            "fly",
            "flight",
            "speed",
            "timer",
            "longjump",
            "step",
            "jesus",
            "liquidwalk",
            "scaffold",
            "phase",
            "blink",
            "noslow",
            "packetfly",
            "elytrafly",
            "boatfly",
            "airjump",
            "highjump",
            "fastclimb",
            "strafe",
            "freeze"
        )

        internal fun normalizeModuleName(name: String): String =
            name.trim().lowercase(Locale.ROOT)

        /**
         * Returns `true` when [moduleName] (with optional `" - Engine"` suffix) corresponds to a
         * high-risk movement/packet module commonly responsible for anti-cheat setbacks.
         */
        fun isHighRiskModule(moduleName: String): Boolean {
            val base = moduleName
                .substringBefore(" - ")
                .trim()
                .lowercase(Locale.ROOT)
                .replace(" ", "")
                .replace("_", "")
                .replace("-", "")
            if (base.isEmpty()) return false
            return base in HIGH_RISK_TOKENS
        }
    }
}
