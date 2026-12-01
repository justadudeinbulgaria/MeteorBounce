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

/** Where the player is and how things stand, for situation adjustments */
data class Situation(val dimension: String, val highDanger: Boolean, val lowTps: Boolean)

/** Client modules Baritone should know about (any engine's counterpart counts) */
data class ActiveModules(
    val noFall: Boolean,
    val waterWalk: Boolean,
    /** A water-walk module with its lava option on */
    val lavaWalk: Boolean,
    val safeWalk: Boolean,
    val step: Boolean,
    val autoTool: Boolean,
    val fastBreak: Boolean,
    /** Whether the player currently carries usable throwaway blocks for Baritone placement */
    val hasThrowaway: Boolean = true,
)

/**
 * The modules as Baritone may be told about them: a link Smart Automation refuses is sampled as off,
 * so its settings are withdrawn like those of a module that was switched off.
 */
internal fun ActiveModules.gated(noFall: Boolean, lavaWalk: Boolean): ActiveModules =
    copy(noFall = this.noFall && noFall, lavaWalk = this.lavaWalk && lavaWalk)

/** The Smart Automation state that decides which links Baritone is told about. */
internal data class LinkGate(val masterOn: Boolean, val paused: Boolean, val allowUnsafe: Boolean)

/**
 * Whether the links have to be worked out again at once instead of on the next regular update. With
 * the master off before and after, the gate allows everything, so nothing asks for an update.
 */
internal fun linkGateChanged(last: LinkGate, now: LinkGate): Boolean =
    (last.masterOn || now.masterOn) && last != now

/** One Baritone setting a link changes, and why (listed in the Baritone screen) */
data class Adjustment(val setting: String, val value: String, val because: String)

/**
 * What the client's modules and the player's situation change in Baritone. Each link can be
 * switched off by name ([LINKS]).
 */
object Awareness {

    const val NETHER = "minecraft:the_nether"
    private const val FAST_BREAK_PENALTY = "0.5"
    private const val NETHER_LAVA_FACTOR = 2.0

    /** Link names: module links, the module pauses, eating, situations and Auto load */
    val LINKS = setOf(
        "noFall", "waterWalk", "safeWalk", "step", "autoTool", "fastBreak", "throwaway",
        "pauseModules", "eat", "nether", "danger", "autoLoad",
    )

    fun adjustments(m: ActiveModules, s: Situation, p: PlanningParams, links: Set<String>): List<Adjustment> {
        val out = ArrayList<Adjustment>()
        fun add(link: String, on: Boolean, because: String, vararg settings: Pair<String, String>) {
            if (on && link in links) settings.forEach { (name, value) -> out += Adjustment(name, value, because) }
        }
        add("noFall", m.noFall, "NoFall: drops instead of stairs",
            "maxFallHeightNoWater" to p.noFallHeight.toString(), "allowWaterBucketFall" to "false")
        add("waterWalk", m.waterWalk, "Water walk: walks across water", "assumeWalkOnWater" to "true")
        add("waterWalk", m.waterWalk && m.lavaWalk, "Water walk (lava option): walks across lava", "assumeWalkOnLava" to "true")
        add("safeWalk", m.safeWalk, "SafeWalk: edges are safe", "assumeSafeWalk" to "true")
        add("step", m.step, "Step: ledges cost as flat", "assumeStep" to "true")
        add("autoTool", m.autoTool, "AutoTool picks tools: no hotbar fight", "autoTool" to "false")
        add("fastBreak", m.fastBreak, "FastBreak: digs through", "blockBreakAdditionalPenalty" to FAST_BREAK_PENALTY)
        add("throwaway", !m.hasThrowaway, "No throwaway blocks: avoids bridging/pillaring", "allowPlace" to "false")
        add("nether", s.dimension == NETHER, "Nether: no water-bucket falls", "allowWaterBucketFall" to "false")
        add("danger", s.highDanger, "High danger: no parkour", "allowParkour" to "false")
        return merge(out)
    }

    /** One entry per setting: the last value wins (layers work that way too), reasons are joined */
    private fun merge(adjustments: List<Adjustment>): List<Adjustment> =
        adjustments.groupBy { it.setting }.map { (setting, list) ->
            Adjustment(setting, list.last().value, list.joinToString("; ") { it.because })
        }

    /** Situation changes to the danger field: Nether lava ×2, high danger widens player avoidance ×1.5 */
    fun situationRules(rules: RuleSet, s: Situation, links: Set<String>): RuleSet {
        var result = rules
        if (s.dimension == NETHER && "nether" in links) {
            result = result.copy(blocks = result.blocks.copy(keepAway = result.blocks.keepAway.map {
                if ("lava" in it.block) it.copy(cost = it.cost * NETHER_LAVA_FACTOR) else it
            }))
        }
        if (s.highDanger && "danger" in links) {
            result = result.copy(players = result.players.copy(radius = (result.players.radius * 3 + 1) / 2))
        }
        return result
    }
}

/**
 * The Auto load profile: High load turns on after TPS stays below [LOW] for [HOLD_MS] and off after
 * it stays at [HIGH] or more for as long. Unknown TPS changes nothing.
 */
class AutoLoad {

    var highLoad = false
        private set
    private var since: Long? = null

    fun update(tps: Double?, nowMs: Long): Boolean {
        if (tps == null) return highLoad
        val pushing = if (highLoad) tps >= HIGH else tps < LOW
        if (!pushing) {
            since = null
            return highLoad
        }
        val start = since ?: nowMs.also { since = it }
        if (nowMs - start >= HOLD_MS) {
            highLoad = !highLoad
            since = null
        }
        return highLoad
    }

    private companion object {
        const val LOW = 15.0
        const val HIGH = 18.0
        const val HOLD_MS = 10_000L
    }
}

/**
 * Holds the latest sampled [ActiveModules], [Situation], [PlanningParams], enabled [links], and
 * [suppressedLinks] so mid-tick suppression changes (such as `SmartRecovery` reacting to a server
 * lagback right before `replanIfSafe()`) immediately recompute and publish the `"awareness"` layer
 * instead of waiting for the 10-tick poll cadence.
 */
internal class AwarenessLayerState(
    private val publishLayer: (List<Adjustment>) -> Unit,
) {

    @Volatile
    var links: Set<String> = Awareness.LINKS
        private set

    @Volatile
    var suppressedLinks: Set<String> = emptySet()
        private set

    @Volatile
    var current: List<Adjustment> = emptyList()
        private set

    private var lastSampled: Triple<ActiveModules, Situation, PlanningParams>? = null

    fun updateSample(modules: ActiveModules, situation: Situation, planning: PlanningParams) {
        lastSampled = Triple(modules, situation, planning)
        recompute(modules, situation, planning)
    }

    fun updateLinks(newLinks: Set<String>) {
        if (links == newLinks) return
        links = newLinks
        lastSampled?.let { (m, s, p) -> recompute(m, s, p) }
    }

    fun updateSuppressedLinks(suppressed: Set<String>) {
        if (suppressedLinks == suppressed) return
        suppressedLinks = suppressed
        lastSampled?.let { (m, s, p) -> recompute(m, s, p) }
    }

    fun setSuppressedLinksSilently(suppressed: Set<String>) {
        suppressedLinks = suppressed
    }

    private fun recompute(modules: ActiveModules, situation: Situation, planning: PlanningParams) {
        val adjustments = Awareness.adjustments(modules, situation, planning, links - suppressedLinks)
        current = adjustments
        publishLayer(adjustments)
    }
}
