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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.LiquidBounce.logger
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.BaritoneTaskEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.MouseCursorEvent
import net.ccbluex.liquidbounce.event.events.MouseScrollEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.entity.player.Player

/** "Paused by rule: …" / "Stopped by rule: …" for the HUD card and the status */
object RuleHold {
    const val OWNER_PREFIX = "rule: "

    fun text(pausedBy: List<String>, stoppedBy: String?): String? {
        if (stoppedBy != null) return "Stopped by rule: $stoppedBy"
        val rule = pausedBy.firstOrNull { it.startsWith(OWNER_PREFIX) } ?: return null
        return "Paused by rule: ${rule.removePrefix(OWNER_PREFIX)}"
    }
}

/**
 * Keeps the reason screen up after leaving: the game passes through its own screens (saving,
 * disconnected, title), so the screen is opened again until it has stayed [settleTicks], unless the
 * player closed it (a key or click after it was shown, then another screen).
 */
class ReasonWatch(private val settleTicks: Int) {
    var active = false
        private set
    private var shownTicks = 0
    private var firstShownMs: Long? = null

    fun start() {
        active = true
        shownTicks = 0
        firstShownMs = null
    }

    fun stop() {
        active = false
    }

    /** One tick; true when the screen should be opened (again) */
    fun tick(shown: Boolean, nowMs: Long, lastActionMs: Long): Boolean {
        if (!active) return false
        if (shown) {
            if (firstShownMs == null) firstShownMs = nowMs
            if (++shownTicks >= settleTicks) active = false
            return false
        }
        shownTicks = 0
        val seen = firstShownMs
        if (seen != null && lastActionMs > seen) {
            active = false
            return false
        }
        return true
    }
}

/**
 * Runs the active profile's triggers every tick and carries out what they ask: leave (with the
 * reason screen), pause, stop, notify, run a command, switch profile, toggle a module, mark a zone.
 */
internal object RuleEngine : EventListener {

    private const val LEAVE_LOG_SIZE = 20
    private const val RECENT_SIZE = 20
    private const val PROGRESS_DISTANCE_SQ = 1.0
    private const val SETTLE_MS = 3_000L
    private const val MARK_TTL_MS = 120_000L

    /** Danger triggers leave instead of only notifying (set by ModuleBaritone) */
    @Volatile
    var safeMode = true
        set(value) {
            field = value
            if (!value) deferredActions.dropLeaves()
        }

    /** Triggers run at all (set by ModuleBaritone) */
    @Volatile
    var enabled = true
        set(value) {
            field = value
            if (!value) {
                releaseAllPauses()
                deferredActions.clear()
            }
        }

    /** Recent firings, newest first, for the Baritone screen */
    val recent = ArrayDeque<Fired>()

    private var evaluator = TriggerEvaluator()
    private val snapshots = RuleSnapshots()
    private var lastInputMs = System.currentTimeMillis()
    /** Keys and mouse buttons only (closing the reason screen), not cursor movement */
    private var lastActionMs = 0L
    private val pausedBy = HashMap<String, Long>()
    private val resumeAt = HashMap<String, Long>()
    private val deferredActions = DeferredActionTracker()
    private val reasonWatch = ReasonWatch(REASON_SETTLE_TICKS)
    private var progressAt = 0L
    private var progressPos: net.minecraft.world.phys.Vec3? = null
    private var taskStartMs = 0L
    private var joinedAt = 0L

    /** The triggers whose conditions hold right now (with the timing so far), ignoring cooldowns */
    fun test(): List<Fired> {
        if (mc.player == null || mc.level == null) return emptyList()
        val now = System.currentTimeMillis()
        return evaluator.test(RulesService.activeProfile.rules.triggers, context(now), now, safeMode)
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player
        val level = mc.level
        if (player != null && level != null && !player.isDeadOrDying) {
            VoidLimboTracker.observe(player, level)
        }
        if (!enabled || !ModuleBaritone.running || OpSecHardenedLock.isLocked) {
            releaseAllPauses()
            deferredActions.clear()
            return@handler
        }
        // Rules belong to the Baritone module; a dead player (death screen) has nothing left to protect
        if (player == null || level == null || player.isDeadOrDying) {
            if (player?.isDeadOrDying == true) deferredActions.clear()
            return@handler
        }
        if (reasonWatch.active) return@handler
        val now = System.currentTimeMillis()
        // Right after joining, the world around is still loading (the player hangs in unloaded chunks)
        if (now - joinedAt < SETTLE_MS || !mc.level!!.hasChunkAt(mc.player!!.blockPosition())) return@handler
        val ctx = context(now)
        val result = evaluator.evaluate(RulesService.activeProfile.rules.triggers, ctx, now, safeMode)
        for (fired in result.fired) {
            recent.addFirst(fired)
            while (recent.size > RECENT_SIZE) recent.removeLast()
            fired.actions.forEach { run(it, fired, ctx) }
        }
        val pending = deferredActions.drainReady(
            activeTriggers = result.active,
            deferActive = SurvivalSupervisor.shouldDeferRuleEngineDisconnect(),
            safeMode = safeMode,
        )
        for ((fired, action) in pending) {
            executeAction(action, fired, ctx)
            if (action == Action.Leave) break
        }
        releasePauses(result.active, now)
    }

    private fun context(now: Long): TriggerContext {
        val self = snapshots.self(now - lastInputMs)
        val players = snapshots.players()
        val prediction = DeathPredictor.predict(self, snapshots.explosives(), players)
        trackProgress(now)
        return TriggerContext(
            self = self,
            players = players,
            mobs = snapshots.mobs(),
            prediction = prediction,
            lastHitMs = snapshots.lastHitMs,
            noProgressMs = if (BaritoneService.status.isActive) now - progressAt else 0,
            taskMs = if (BaritoneService.status.isActive) now - taskStartMs else 0,
            nearZone = findNearZoneSeverity(),
            highDanger = SmartContext.danger == SmartContext.Danger.CRITICAL,
        )
    }

    /** Progress = the player moved at least a block while Baritone works */
    private fun trackProgress(now: Long) {
        val pos = mc.player!!.position()
        val status = BaritoneService.status
        if (!status.isActive) {
            progressPos = pos
            progressAt = now
            taskStartMs = now
            return
        }
        val last = progressPos
        // Paused, following someone who stands still or farming is not being stuck
        if (!Progress.counts(status.process, status.pausedBy.isNotEmpty()) || last == null ||
            last.distanceToSqr(pos) >= PROGRESS_DISTANCE_SQ) {
            progressPos = pos
            progressAt = now
        }
    }

    private fun run(action: Action, fired: Fired, ctx: TriggerContext) {
        if (shouldDeferRuleAction(action, SurvivalSupervisor.shouldDeferRuleEngineDisconnect())) {
            val activeRescue = SurvivalSupervisor.statusSnapshot().activeAction ?: "rescue"
            if (deferredActions.record(action, fired)) {
                val kind = if (action == Action.Leave) "disconnect" else "task stop"
                logger.info("[Baritone] Deferring rule '{}' ({}) while SurvivalSupervisor runs: {}", fired.trigger, kind, activeRescue)
            }
            return
        }
        executeAction(action, fired, ctx)
    }

    private fun executeAction(action: Action, fired: Fired, ctx: TriggerContext) {
        when (action) {
            Action.Leave -> leave(fired, ctx)
            is Action.Pause -> {
                // A player cannot hover: a flight lands first
                ElytraPilot.requestLand("paused")
                BaritonePauseArbiter.pause(owner(fired.trigger), fired.why)
                pausedBy[fired.trigger] = action.resumeDelayMs
                resumeAt.remove(fired.trigger)
            }
            Action.StopTask -> {
                if (BaritoneService.status.isActive) stoppedBy = fired.trigger
                BaritoneService.queue.stop()
                BaritoneService.stop(owner(fired.trigger))
            }
            Action.Notify -> notifyRuleFired(fired)
            is Action.RunCommand -> runCatching { CommandManager.execute(action.command.removePrefix(CommandManager.GlobalSettings.prefix)) }
                .onFailure { logger.warn("[Baritone] Rule {} command failed: {}", fired.trigger, it.message) }
            is Action.SwitchProfile -> RulesService.state.let { s ->
                if (s.profiles.any { it.name == action.profile }) RulesService.update(s.copy(active = action.profile))
            }
            is Action.ToggleModule -> ModuleManager[action.module]?.let { it.enabled = action.on }
            is Action.MarkZone -> markAvoidZone(action, fired, ctx, marked)
        }
    }

    /** The trigger that last stopped Baritone, until the next task starts (HUD card, status) */
    @Volatile
    var stoppedBy: String? = null
        private set

    internal fun releaseAllPauses() {
        if (pausedBy.isEmpty() && resumeAt.isEmpty()) return
        pausedBy.keys.forEach { BaritonePauseArbiter.resume(owner(it)) }
        pausedBy.clear()
        resumeAt.clear()
    }

    internal fun holdPauseForTest(triggerName: String, resumeDelayMs: Long = 5_000L) {
        BaritonePauseArbiter.pause(owner(triggerName), "test pause")
        pausedBy[triggerName] = resumeDelayMs
        resumeAt.remove(triggerName)
    }

    private fun releasePauses(active: Set<String>, now: Long) {
        for ((trigger, delay) in pausedBy.toList()) {
            if (trigger in active) {
                resumeAt.remove(trigger)
                continue
            }
            val at = resumeAt.getOrPut(trigger) { now + delay }
            if (now >= at) {
                BaritonePauseArbiter.resume(owner(trigger))
                pausedBy.remove(trigger)
                resumeAt.remove(trigger)
            }
        }
    }

    /** Zones triggers marked recently (they expire; see [MarkedZones]) */
    val marked = MarkedZones(MARK_TTL_MS)

    private fun leave(fired: Fired, ctx: TriggerContext) {
        val p = mc.player!!
        val status = BaritoneService.status
        val record = LeaveRecord(
            timeMs = System.currentTimeMillis(),
            reason = "${fired.trigger}: ${fired.why}",
            details = ctx.prediction.reasons,
            players = ctx.players.filter { !it.friend }.map { ThreatEntry(it.name, Threat.level(it)) }.sortedByDescending { it.threat },
            health = p.health,
            totems = ctx.self.totemsHeld + ctx.self.totemsInventory,
            position = "${p.blockX}, ${p.blockY}, ${p.blockZ}",
            dimension = RulesService.dimension,
            task = if (status.isActive) status.headline() else null,
        )
        val state = RulesService.state
        RulesService.update(state.copy(leaveLog = (listOf(record) + state.leaveLog).take(LEAVE_LOG_SIZE)))
        logger.warn("[Baritone] Leaving the server: {}", record.reason)
        if (BaritoneService.status.isActive) stoppedBy = fired.trigger
        BaritoneService.queue.stop()
        BaritoneService.stop(owner(fired.trigger))
        reasonWatch.start()
        mc.level?.disconnect(Component.literal("MeteorBounce left: ${fired.trigger}"))
    }

    /** Once the client has left, the reason screen (see [ReasonWatch]) */
    @Suppress("unused")
    private val reasonScreenHandler = handler<GameTickEvent> {
        if (!reasonWatch.active || mc.level != null) return@handler
        val screen = mc.gui.screen()
        val shown = screen is CustomSharedMinecraftScreen && screen.screenType == CustomScreenType.BARITONE_LEFT
        if (reasonWatch.tick(shown, System.currentTimeMillis(), lastActionMs)) CustomScreenType.BARITONE_LEFT.open()
    }

    private const val REASON_SETTLE_TICKS = 40

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> { event ->
        // Joining a world again ends the reason screen's watch
        if (event.world != null) {
            reasonWatch.stop()
            joinedAt = System.currentTimeMillis()
        }
        evaluator = TriggerEvaluator()
        VoidLimboTracker.reset()
        marked.clear()
        deferredActions.clear()
        releaseAllPauses()
    }

    @Suppress("unused")
    private val taskHandler = handler<BaritoneTaskEvent> { event ->
        if (event.transition == BaritoneTransition.STARTED) stoppedBy = null
    }

    @Suppress("unused")
    private val keyHandler = handler<KeyboardKeyEvent> {
        lastInputMs = System.currentTimeMillis()
        lastActionMs = lastInputMs
    }

    @Suppress("unused")
    private val mouseHandler = handler<MouseButtonEvent> {
        lastInputMs = System.currentTimeMillis()
        lastActionMs = lastInputMs
    }

    @Suppress("unused")
    private val cursorHandler = handler<MouseCursorEvent> { lastInputMs = System.currentTimeMillis() }

    @Suppress("unused")
    private val scrollHandler = handler<MouseScrollEvent> { lastInputMs = System.currentTimeMillis() }
}

private const val NEAR_ZONE_RADIUS = 3

private fun owner(trigger: String) = RuleHold.OWNER_PREFIX + trigger

private fun findNearZoneSeverity(): Severity? {
    val feet = mc.player!!.blockPosition()
    return EvaluationService.activeZones.filter { z ->
        z.dimension == RulesService.dimension &&
            feet.x in z.minX - NEAR_ZONE_RADIUS..z.maxX + NEAR_ZONE_RADIUS &&
            feet.y in z.minY - NEAR_ZONE_RADIUS..z.maxY + NEAR_ZONE_RADIUS &&
            feet.z in z.minZ - NEAR_ZONE_RADIUS..z.maxZ + NEAR_ZONE_RADIUS
    }.mapNotNull { it.severity }.maxOrNull()
}

private fun notifyRuleFired(fired: Fired) {
    notification("Baritone rule: ${fired.trigger}", fired.why, NotificationEvent.Severity.ERROR)
    chat("§c[Rule] ${fired.trigger}§7: ${fired.why}")
    mc.player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.5f)
}

private fun markAvoidZone(action: Action.MarkZone, fired: Fired, ctx: TriggerContext, marked: MarkedZones) {
    val self = mc.player!!
    val centre = if (action.aroundThreat) {
        val worst = ctx.players.filter { !it.friend }.maxByOrNull { Threat.level(it) }
        worst?.let { w -> mc.level!!.players().firstOrNull { it.gameProfile.name == w.name } } ?: self
    } else {
        self
    }
    val pos = centre.blockPosition()
    val source = if (centre === self) "${fired.trigger}: here" else "${fired.trigger}: ${(centre as Player).gameProfile.name}"
    val zone = Zone.sphere(
        "marked-${source.hashCode()}", "Marked: $source", RulesService.dimension,
        pos.x, pos.y, pos.z, action.radius, ZoneMode.AVOID, action.cost,
    )
    // In memory for a while, one per trigger and player: marks never pile up in the saved profile
    marked.mark(source, zone, System.currentTimeMillis())
    RulesService.rebuildField()
}

internal fun shouldDeferRuleAction(action: Action, deferActive: Boolean): Boolean =
    deferActive && (action == Action.Leave || action == Action.StopTask)

internal class DeferredActionTracker {
    private data class Entry(val fired: Fired, val actions: List<Action>)

    private val entries = LinkedHashMap<String, Entry>()

    /** Records [action] for [fired]; returns `true` only on the first deferral for this trigger. */
    fun record(action: Action, fired: Fired): Boolean {
        val existing = entries[fired.trigger]
        if (existing == null) {
            entries[fired.trigger] = Entry(fired, listOf(action))
            return true
        }
        if (action !in existing.actions) {
            entries[fired.trigger] = existing.copy(actions = existing.actions + action)
        }
        return false
    }

    fun dropLeaves() {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val mapEntry = iterator.next()
            val remaining = mapEntry.value.actions.filter { it != Action.Leave }
            if (remaining.isEmpty()) {
                iterator.remove()
            } else {
                mapEntry.setValue(mapEntry.value.copy(actions = remaining))
            }
        }
    }

    fun clear() {
        entries.clear()
    }

    fun drainReady(
        activeTriggers: Set<String>,
        deferActive: Boolean,
        safeMode: Boolean,
    ): List<Pair<Fired, Action>> {
        if (entries.isEmpty()) return emptyList()
        entries.keys.retainAll(activeTriggers)
        if (entries.isEmpty() || deferActive) return emptyList()
        val snapshot = entries.values.toList()
        entries.clear()
        val ready = ArrayList<Pair<Fired, Action>>()
        for (entry in snapshot) {
            for (action in entry.actions) {
                if (action == Action.Leave && !safeMode) continue
                ready += entry.fired to action
            }
        }
        return ready
    }
}
