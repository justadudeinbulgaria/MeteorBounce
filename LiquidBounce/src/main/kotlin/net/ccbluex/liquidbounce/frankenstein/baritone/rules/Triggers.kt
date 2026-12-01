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

import java.util.IdentityHashMap

/** Everything triggers look at, gathered once per tick */
data class TriggerContext(
    val self: SelfSnapshot,
    val players: List<PlayerSnapshot>,
    /** Distances to hostile mobs */
    val mobs: List<Double>,
    val prediction: Prediction,
    val lastHitMs: Long?,
    val noProgressMs: Long,
    val taskMs: Long,
    /** Highest severity of an evaluated zone the player is in or next to */
    val nearZone: Severity?,
    /** The smart layer's danger is high: built-in thresholds move earlier */
    val highDanger: Boolean,
)

/** A trigger that fired this tick, with the actions to run and why */
data class Fired(val trigger: String, val actions: List<Action>, val why: String)

data class TriggerResult(
    val fired: List<Fired>,
    /** Triggers whose conditions hold now (pauses last while they do) */
    val active: Set<String>,
)

/** Pure helpers for [TriggerEvaluator] */
private object TriggerSupport {

    private const val GUARD_WINDOW_MS = 1_000L

    /** Built-in triggers may only leave in safe mode; otherwise Leave degrades to a notification */
    fun actionsFor(trigger: Trigger, safeMode: Boolean): List<Action> {
        if (trigger.builtIn && !safeMode) {
            return trigger.actions.map { if (it == Action.Leave) Action.Notify else it }.distinct()
        }
        return trigger.actions
    }

    fun stopOverridesPause(fired: List<Fired>): List<Fired> {
        if (fired.none { f -> f.actions.any { it == Action.StopTask || it == Action.Leave } }) return fired
        return fired.map { f -> f.copy(actions = f.actions.filter { it !is Action.Pause }) }
    }

    fun dropExpired(stamps: ArrayDeque<Long>, now: Long) {
        while (stamps.isNotEmpty() && now - stamps.first() >= GUARD_WINDOW_MS) stamps.removeFirst()
    }

    /** True (and records [now]) while fewer than [max] such actions ran in the window */
    fun admit(stamps: ArrayDeque<Long>, max: Int, now: Long): Boolean {
        val allowed = stamps.size < max
        if (allowed) stamps.addLast(now)
        return allowed
    }

    fun approachedLongEnough(
        c: Condition.PlayerWithin,
        p: PlayerSnapshot,
        now: Long,
        approachingSince: Map<String, Long>,
    ): Boolean =
        c.approachingForMs == null || approachingSince[p.name]?.let { now - it >= c.approachingForMs } == true
}

/** Health over the last few seconds, for "health falling faster than" */
private class HealthTrend {
    private class Sample(val timeMs: Long, val health: Float)

    private val samples = ArrayDeque<Sample>()

    fun record(nowMs: Long, health: Float) {
        samples.addLast(Sample(nowMs, health))
        while (samples.size > 1 && nowMs - samples.first().timeMs > HISTORY_MS) samples.removeFirst()
    }

    /**
     * Health lost per second over the last [forMs]; null until the history covers that long. Health
     * must fall in both halves of the window: one big hit is a hit, not a trend.
     */
    fun fallingRate(now: Long, forMs: Long): Float? {
        val start = samples.lastOrNull { now - it.timeMs >= forMs } ?: return null
        val middle = samples.lastOrNull { now - it.timeMs >= forMs / 2 } ?: return null
        val current = samples.last()
        if (start.health <= middle.health || middle.health <= current.health) return 0f
        return (start.health - current.health) / ((now - start.timeMs) / 1000f)
    }

    fun copy() = HealthTrend().also { it.samples.addAll(samples) }

    private companion object {
        const val HISTORY_MS = 10_000L
    }
}

/**
 * Evaluates triggers every tick: nested groups, timing (For, Times) and trends (health falling,
 * players approaching) from its own history. A trigger fires when its conditions become true and
 * its cooldown has passed. Then: Safe mode decides built-in Leave actions, a stop or leave cancels
 * pauses, and the loop guard allows per second one leave, three commands or changes (module toggles,
 * profile switches, marked zones) and two notifications.
 */
class TriggerEvaluator {

    private var health = HealthTrend()
    private val approachingSince = HashMap<String, Long>()
    private val holdingSince = IdentityHashMap<Condition, Long>()
    private val edges = IdentityHashMap<Condition, ArrayDeque<Long>>()
    private val lastValue = IdentityHashMap<Condition, Boolean>()
    private val triggerWasTrue = HashMap<String, Boolean>()
    private val lastFired = HashMap<String, Long>()
    private val guardLeaves = ArrayDeque<Long>()
    private val guardCommands = ArrayDeque<Long>()
    private val guardNotices = ArrayDeque<Long>()

    fun evaluate(triggers: List<Trigger>, ctx: TriggerContext, nowMs: Long, safeMode: Boolean): TriggerResult {
        record(ctx, nowMs)
        val fired = ArrayList<Fired>()
        val active = HashSet<String>()
        for (trigger in triggers) {
            if (!trigger.enabled) continue
            val escalate = trigger.builtIn && safeMode && ctx.highDanger
            val value = holds(trigger.condition, ctx, nowMs, escalate)
            val was = triggerWasTrue.put(trigger.name, value) ?: false
            if (value) active += trigger.name
            if (value && !was && offCooldown(trigger, nowMs)) {
                lastFired[trigger.name] = nowMs
                fired += Fired(trigger.name, TriggerSupport.actionsFor(trigger, safeMode), TriggerText.describe(trigger.condition, ctx))
            }
        }
        // A trigger not evaluated now (removed, off, other profile) starts fresh when it comes back
        triggerWasTrue.keys.retainAll(triggers.filter { it.enabled }.map { it.name }.toSet())
        return TriggerResult(guard(TriggerSupport.stopOverridesPause(fired), nowMs), active)
    }

    /**
     * The triggers whose conditions hold now, with the timing history so far (held for, counted,
     * approaching) but ignoring cooldowns and whether they already held; changes nothing here.
     */
    fun test(triggers: List<Trigger>, ctx: TriggerContext, nowMs: Long, safeMode: Boolean): List<Fired> {
        val copy = copy()
        copy.record(ctx, nowMs)
        return triggers.filter { it.enabled }.mapNotNull { t ->
            val escalate = t.builtIn && safeMode && ctx.highDanger
            if (!copy.holds(t.condition, ctx, nowMs, escalate)) return@mapNotNull null
            Fired(t.name, TriggerSupport.actionsFor(t, safeMode), TriggerText.describe(t.condition, ctx))
        }
    }

    /** The timing history, for [test] */
    private fun copy() = TriggerEvaluator().also { c ->
        c.health = health.copy()
        c.approachingSince.putAll(approachingSince)
        c.holdingSince.putAll(holdingSince)
        edges.forEach { (condition, times) -> c.edges[condition] = ArrayDeque(times) }
        c.lastValue.putAll(lastValue)
    }

    private fun offCooldown(trigger: Trigger, nowMs: Long): Boolean {
        val last = lastFired[trigger.name]
        return last == null || nowMs - last >= trigger.cooldownMs
    }

    private fun record(ctx: TriggerContext, nowMs: Long) {
        health.record(nowMs, ctx.self.health)
        val names = ctx.players.map { it.name }.toSet()
        approachingSince.keys.retainAll(names)
        for (p in ctx.players) {
            if (Threat.approaching(p)) approachingSince.putIfAbsent(p.name, nowMs) else approachingSince.remove(p.name)
        }
    }

    private fun holds(c: Condition, ctx: TriggerContext, now: Long, escalate: Boolean): Boolean = when (c) {
        is Condition.All -> c.conditions.all { holds(it, ctx, now, escalate) }
        is Condition.AnyOf -> c.conditions.map { holds(it, ctx, now, escalate) }.any { it }
        is Condition.Not -> !holds(c.condition, ctx, now, escalate)
        is Condition.For -> holdsFor(c, ctx, now, escalate)
        is Condition.Times -> holdsTimes(c, ctx, now, escalate)
        is Condition.PlayerWithin -> playerWithin(c, ctx, now, escalate)
        else -> holdsLeaf(c, ctx, now, escalate)
    }

    private fun holdsFor(c: Condition.For, ctx: TriggerContext, now: Long, escalate: Boolean): Boolean {
        val inner = holds(c.condition, ctx, now, escalate)
        if (inner) holdingSince.putIfAbsent(c, now) else holdingSince.remove(c)
        return inner && now - holdingSince.getValue(c) >= c.ms
    }

    private fun holdsTimes(c: Condition.Times, ctx: TriggerContext, now: Long, escalate: Boolean): Boolean {
        val inner = holds(c.condition, ctx, now, escalate)
        val times = edges.getOrPut(c) { ArrayDeque() }
        if (inner && lastValue[c.condition] != true) times.addLast(now)
        lastValue[c.condition] = inner
        while (times.isNotEmpty() && now - times.first() > c.withinMs) times.removeFirst()
        return times.size >= c.times
    }

    private fun playerWithin(c: Condition.PlayerWithin, ctx: TriggerContext, now: Long, escalate: Boolean): Boolean {
        val radius = if (escalate) c.radius * ESCALATE_DISTANCE else c.radius.toDouble()
        return ctx.players.any { p ->
            val close = !p.friend && p.distance <= radius && Threat.level(p) >= c.minThreat
            close && TriggerSupport.approachedLongEnough(c, p, now, approachingSince)
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun holdsLeaf(c: Condition, ctx: TriggerContext, now: Long, escalate: Boolean): Boolean {
        val s = ctx.self
        return when (c) {
            is Condition.HealthAtMost -> s.health <= c.health + if (escalate) ESCALATE_HEALTH else 0f
            is Condition.FoodAtMost -> s.food <= c.food
            is Condition.HealthFallingFaster -> health.fallingRate(now, c.forMs)?.let { it > c.perSecond } ?: false
            is Condition.HitWithin -> ctx.lastHitMs?.let { now - it <= c.ms } ?: false
            is Condition.MobsWithin -> ctx.mobs.count { it <= c.radius } >= c.count
            Condition.DeathPredicted -> ctx.prediction.dies
            is Condition.Away -> s.awayMs >= c.ms
            is Condition.TotemsLeft -> s.totemsHeld + s.totemsInventory <= c.atMost
            Condition.InCombat -> s.inCombat
            Condition.OnFire -> s.onFire
            Condition.InLava -> s.inLava
            Condition.Falling -> s.falling
            is Condition.FreeSlots -> s.freeSlots <= c.atMost
            is Condition.ToolBelow -> s.heldToolPercent?.let { it < c.percent } ?: false
            is Condition.ArmourBelow -> s.armourPercent?.let { it < c.percent } ?: false
            is Condition.NearZone -> ctx.nearZone?.let { it.ordinal >= c.minSeverity.ordinal } ?: false
            is Condition.NoProgress -> ctx.noProgressMs >= c.ms
            is Condition.TaskLonger -> ctx.taskMs >= c.ms
            is Condition.InDimension -> s.dimension == c.dimension
            is Condition.HeightBelow -> s.y < c.y
            is Condition.HeightAbove -> s.y > c.y
            // Groups, timing and players are handled by holds(); listed so a new condition type fails to compile
            is Condition.All, is Condition.AnyOf, is Condition.Not, is Condition.For, is Condition.Times,
            is Condition.PlayerWithin -> holds(c, ctx, now, escalate)
        }
    }

    private fun guard(fired: List<Fired>, now: Long): List<Fired> {
        TriggerSupport.dropExpired(guardLeaves, now)
        TriggerSupport.dropExpired(guardCommands, now)
        TriggerSupport.dropExpired(guardNotices, now)
        return fired.map { f ->
            f.copy(actions = f.actions.filter { action ->
                when (action) {
                    Action.Leave -> TriggerSupport.admit(guardLeaves, MAX_LEAVES, now)
                    is Action.RunCommand, is Action.ToggleModule, is Action.SwitchProfile, is Action.MarkZone ->
                        TriggerSupport.admit(guardCommands, MAX_COMMANDS, now)
                    Action.Notify -> TriggerSupport.admit(guardNotices, MAX_NOTICES, now)
                    is Action.Pause, Action.StopTask -> true
                }
            })
        }
    }

    private companion object {
        const val MAX_LEAVES = 1
        const val MAX_COMMANDS = 3
        const val MAX_NOTICES = 2
        const val ESCALATE_HEALTH = 2f
        const val ESCALATE_DISTANCE = 4.0 / 3.0
    }
}

/** Why a trigger fired, in words */
object TriggerText {
    /** A short reason for the player, e.g. "health 5.0 ≤ 6 and hit 1.2 s ago" */
    fun describe(c: Condition, ctx: TriggerContext): String = when (c) {
        is Condition.All -> c.conditions.joinToString(" and ") { describe(it, ctx) }
        is Condition.AnyOf -> c.conditions.joinToString(" or ") { describe(it, ctx) }
        is Condition.Not -> "not (${describe(c.condition, ctx)})"
        is Condition.For -> "${describe(c.condition, ctx)} for ${c.ms / 1000} s"
        is Condition.Times -> "${describe(c.condition, ctx)} ${c.times}× in ${c.withinMs / 1000} s"
        is Condition.HealthAtMost -> "health ${ctx.self.health} ≤ ${c.health}"
        is Condition.FoodAtMost -> "food ${ctx.self.food} ≤ ${c.food}"
        is Condition.HealthFallingFaster -> "health falling faster than ${c.perSecond}/s"
        is Condition.HitWithin -> "hit within ${c.ms / 1000.0} s"
        is Condition.PlayerWithin -> {
            val names = ctx.players.filter { !it.friend && it.distance <= c.radius && Threat.level(it) >= c.minThreat }
                .joinToString { "${it.name} (threat ${Threat.level(it)}, ${it.distance.toInt()} m)" }
            "player within ${c.radius}: $names"
        }
        is Condition.MobsWithin -> "${ctx.mobs.count { it <= c.radius }} mobs within ${c.radius}"
        Condition.DeathPredicted -> "imminent death: " + ctx.prediction.reasons.joinToString(", ")
        is Condition.Away -> "away for ${ctx.self.awayMs / 1000} s"
        is Condition.TotemsLeft -> "${ctx.self.totemsHeld + ctx.self.totemsInventory} totems left"
        Condition.InCombat -> "in combat with a player"
        Condition.OnFire -> "on fire"
        Condition.InLava -> "in lava"
        Condition.Falling -> "falling"
        is Condition.FreeSlots -> "${ctx.self.freeSlots} free slots"
        is Condition.ToolBelow -> "tool at ${ctx.self.heldToolPercent} %"
        is Condition.ArmourBelow -> "armour at ${ctx.self.armourPercent} %"
        is Condition.NearZone -> "near a ${ctx.nearZone?.name?.lowercase()} zone"
        is Condition.NoProgress -> "no progress for ${ctx.noProgressMs / 1000} s"
        is Condition.TaskLonger -> "task running ${ctx.taskMs / 60_000} min"
        is Condition.InDimension -> "in ${c.dimension}"
        is Condition.HeightBelow -> "below y ${c.y}"
        is Condition.HeightAbove -> "above y ${c.y}"
    }
}
