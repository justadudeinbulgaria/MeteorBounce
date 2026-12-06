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

import net.ccbluex.liquidbounce.LiquidBounce.logger
import java.io.File
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player

/**
 * Holds the rules (profiles, zones, triggers) for the running client and keeps Baritone in line
 * with them: publishes the danger field at the Planning rate, applies Planning's search budget,
 * and replans when a player (or mob) comes near the path. Changes come from the UI, commands and
 * evaluation; [onChange] stores them in the client config.
 */
internal object RulesService : EventListener {

    /** Planning level 1..5 (set by ModuleBaritone) */
    @Volatile
    var planningLevel: Int = Planning.DEFAULT

    /** Hazards for keep-away blocks (zone evaluation provides them) */
    @Volatile
    var hazards: HazardLookup = HazardLookup { _, _, _, _ -> 1.0 }

    fun planning(): PlanningParams = Planning.params(planningLevel)

    /** Parts of the rules switched off in the module settings (set by ModuleBaritone) */
    @Volatile
    var groups = RuleGroups()
        set(value) {
            field = value
            if (mc.player != null) rebuildField()
        }

    private const val PATH_LOOKAHEAD = 20
    private const val REPLAN_COOLDOWN_MS = 3_000L
    private const val ENTITY_MARGIN = 16

    private var ticks = 0
    private var lastReplanMs = 0L

    @Volatile
    var state: RulesState = Profiles.defaults()
        private set

    /** Saves the rules (set by ModuleBaritone) */
    var onChange: (RulesState) -> Unit = {}

    /** Game thread: the new rules apply to the very next search */
    fun update(newState: RulesState) {
        state = newState
        revision++
        onChange(newState)
        rebuildField()
    }

    /** Builds and publishes the danger field now (game thread) */
    init {
        BaritoneService.beforeTask = ::beforeTask
    }

    /** A task is about to start: fresh danger field, and never-break lets a mine task break what it asked for */
    private fun beforeTask(mineBlocks: List<String>) {
        val rules = groups.apply(activeProfile.rules)
        val allowed = BlockLayer.allowedWhileMining(rules.blocks, mineBlocks)
        if (allowed.isNotEmpty()) {
            chat(regular("Never break (${activeProfile.name}) allows ${allowed.joinToString()} while mining them"))
        }
        RuleOverrides.setLayer("blocks", BlockLayer.overrides(rules.blocks, mineBlocks))
        RuleOverrides.reconcile()
        rebuildField()
    }

    /**
     * The rules the last danger field was built from (profile, awareness, evaluated and marked zones);
     * Tungsten's native planner reads these so it avoids the same zones Baritone does
     */
    @Volatile
    internal var effectiveRules: RuleSet? = null
        private set

    fun rebuildField() {
        if (mc.level == null || mc.player == null) return
        val rules = rulesWithEvaluation()
        effectiveRules = rules
        val feet = mc.player!!.blockPosition()
        DangerFields.publish(DangerField(rules, dimension, entities(rules), hazards, planning(), Triple(feet.x, feet.y, feet.z)))
    }

    /** Loads saved rules without saving them again; bad text keeps the defaults */
    /** The text last written to or read from the module config, so the client's own writes are not decoded again */
    @Volatile
    internal var lastSaved: String? = null

    /** Counts rule changes; a page saving rules it read before a change made in game is refused (409) */
    @Volatile
    var revision = 0L
        private set

    fun restore(saved: String) {
        if (saved.isBlank() || saved == lastSaved) return
        RuleCodec.decode(saved)
            .onSuccess {
                state = it
                lastSaved = saved
                revision++
            }
            .onFailure { e ->
                // Never let the defaults silently replace rules that could not be read: keep a copy
                val copy = File(ConfigSystem.rootFolder, "baritone-rules-unreadable-${System.currentTimeMillis()}.json")
                runCatching { copy.writeText(saved) }
                logger.warn("[Baritone] Saved rules could not be read ({}); kept a copy in {}", e.message, copy.name)
            }
    }

    /** The dimension the player is in (the Overworld without a world, or without a client in unit tests) */
    val dimension: String
        get() = (Minecraft.getInstance() as Minecraft?)?.level?.dimension()?.identifier()?.toString() ?: "minecraft:overworld"

    val activeProfile: Profile
        get() = Profiles.activeFor(state, dimension)

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (mc.level == null || mc.player == null) return@handler
        ticks++
        val params = planning()
        val rules = groups.apply(activeProfile.rules)
        if (ticks % maxOf(1, 20 / params.rebuildsPerSecond) == 0) rebuildField()
        if (ticks % 20 == 0) {
            RuleOverrides.setLayer("planning", planningOverrides(params))
            RuleOverrides.setLayer("blocks", BlockLayer.overrides(rules.blocks, BaritoneService.miningBlocks))
            RuleOverrides.reconcile()
        }
        if (ticks % 5 == 0) {
            replanIfDangerNearPath(rules, params)
        }
    }

    /** The active rules plus the zones the last evaluation found */
    fun rulesWithEvaluation(): RuleSet {
        val rules = Awareness.situationRules(groups.apply(activeProfile.rules), AwarenessService.situation, AwarenessService.links)
        val evaluated = if (groups.zones) EvaluationService.activeZones + RuleEngine.marked.active(System.currentTimeMillis()) else emptyList()
        return if (evaluated.isEmpty()) rules else rules.copy(zones = rules.zones + evaluated)
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        effectiveRules = null
        DangerFields.publish(DangerField.NEUTRAL)
    }

    private fun entities(rules: RuleSet): List<EntityPoint> {
        val self = mc.player ?: return emptyList()
        val level = mc.level ?: return emptyList()
        val range = maxOf(rules.players.radius, rules.mobs.radius) * 2 + ENTITY_MARGIN + PATH_LOOKAHEAD
        val rangeSq = range.toDouble() * range
        return level.entitiesForRendering().mapNotNull { entity ->
            if (entity === self || entity.distanceToSqr(self) > rangeSq) return@mapNotNull null
            when (entity) {
                is Player -> {
                    val friend = FriendManager.isFriend(entity)
                    EntityPoint(
                        x = entity.x,
                        y = entity.y,
                        z = entity.z,
                        player = true,
                        friend = friend,
                        threatLevel = RuleSnapshots.quickThreatLevel(entity, self, friend),
                        vx = entity.x - entity.xo,
                        vy = entity.y - entity.yo,
                        vz = entity.z - entity.zo,
                    )
                }
                is Enemy -> EntityPoint(
                    x = entity.x,
                    y = entity.y,
                    z = entity.z,
                    player = false,
                    friend = false,
                    vx = entity.x - entity.xo,
                    vy = entity.y - entity.yo,
                    vz = entity.z - entity.zo,
                    creeper = entity is Creeper,
                )
                else -> null
            }
        }
    }

    /** Planning's search budget as overrides of Baritone's own timeouts (none at factor 1) */
    private fun planningOverrides(params: PlanningParams): Map<String, (String) -> String> {
        val overrides = LinkedHashMap<String, (String) -> String>()
        if (params.searchTimeFactor != 1.0) {
            val scale = { base: String -> base.toLongOrNull()?.let { (it * params.searchTimeFactor).toLong().toString() } ?: base }
            for (name in listOf("primaryTimeoutMS", "failureTimeoutMS", "planAheadPrimaryTimeoutMS", "planAheadFailureTimeoutMS")) {
                overrides[name] = scale
            }
        }
        if (params.exactHeuristic) overrides["costHeuristic"] = { "3.0" }
        return overrides
    }

    internal fun pathHitsThreats(
        path: List<BlockPos>,
        rules: RuleSet,
        threats: List<EntityPoint>,
    ): Boolean = path.isNotEmpty() && threats.any { e ->
        val baseRadius = if (e.player) rules.players.radius else rules.mobs.radius
        path.any { p ->
            DangerField.pointNearEntity(
                px = p.x + 0.5,
                py = p.y.toDouble(),
                pz = p.z + 0.5,
                entity = e,
                baseRadius = baseRadius,
            )
        }
    }

    internal fun pathHitsZones(
        path: List<BlockPos>,
        zones: List<Zone>,
        dimension: String,
        playerPos: BlockPos?,
    ): Boolean {
        if (path.isEmpty() || zones.isEmpty()) return false
        return zones.any { z ->
            val activeInDim = z.enabled && z.dimension == dimension
            val playerOutside = playerPos == null || !z.contains(playerPos.x, playerPos.y, playerPos.z)
            activeInDim && playerOutside && path.any { p -> z.contains(p.x, p.y, p.z) }
        }
    }

    /** A player/mob (or active danger zone for Tungsten) intersecting the upcoming route triggers a replan. */
    private fun replanIfDangerNearPath(rules: RuleSet, params: PlanningParams) {
        val now = System.currentTimeMillis()
        if (now - lastReplanMs < REPLAN_COOLDOWN_MS) return
        val baritonePath = BaritoneService.upcomingPath(PATH_LOOKAHEAD)
        val tungstenPath = TungstenEngine.upcomingWaypoints(PATH_LOOKAHEAD)
        if (baritonePath.isEmpty() && tungstenPath.isEmpty()) return

        val threats = if (params.replanPlayers || params.replanMobs) {
            entities(rules).filter { isReplanThreat(it, rules, params) }
        } else {
            emptyList()
        }

        val baritoneHit = pathHitsThreats(baritonePath, rules, threats)
        val activeZones = effectiveRules?.zones ?: rulesWithEvaluation().zones
        val tungstenHit = pathHitsThreats(tungstenPath, rules, threats) ||
            pathHitsZones(tungstenPath, activeZones, dimension, mc.player?.blockPosition())

        if (baritoneHit) BaritoneService.replanIfSafe()
        if (tungstenHit) TungstenEngine.invalidatePlanForDanger()
        if (baritoneHit || tungstenHit) lastReplanMs = now
    }
}

private fun isReplanThreat(e: EntityPoint, rules: RuleSet, params: PlanningParams): Boolean =
    if (e.player) {
        !e.friend && params.replanPlayers && rules.players.enabled
    } else {
        params.replanMobs && rules.mobs.enabled
    }
