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

package net.ccbluex.liquidbounce.frankenstein.goals.exec

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.HuntMode
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.entity.interactEntity
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.AgeableMob
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.TamableAnimal
import net.minecraft.world.entity.animal.equine.AbstractHorse
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale

private const val MIN_HUNT_ATTACK_STRENGTH = 0.92f
private const val MAX_HUNT_AIM_ERROR_DEG = 18.0f
private const val MAX_HUNT_ATTACK_REACH = 2.95
private const val MIN_HUNT_ATTACK_SPACING_TICKS = 4L
private const val HUNT_HOTBAR_SIZE = 9
private const val HUNT_MAIN_INV_SIZE = 36
private const val KILL_CONFIRM_MAX_DIST = 12.0
private const val KILL_CONFIRM_MAX_DIST_SQ = KILL_CONFIRM_MAX_DIST * KILL_CONFIRM_MAX_DIST
private const val KILL_RECENT_HIT_WINDOW_TICKS = 40L

/**
 * Pure hunt target eligibility predicate rejecting players, baby passive mobs, custom-named
 * entities, tamed pets, and entities in lava/void hazards.
 */
@Suppress("LongParameterList")
fun isValidHuntTarget(
    isPlayer: Boolean,
    isBaby: Boolean,
    hasCustomName: Boolean,
    isTame: Boolean,
    inHazard: Boolean,
    entityTypeId: String,
    candidateTypes: Collection<String>,
): Boolean {
    if (isPlayer || isBaby || hasCustomName) return false
    if (isTame || inHazard) return false
    val canonicalType = GoalKnowledgeCatalog.canonicalizeItemId(entityTypeId)
    if (canonicalType.isEmpty()) return false
    return candidateTypes.any { GoalKnowledgeCatalog.canonicalizeItemId(it) == canonicalType }
}

/**
 * Pure anti-cheat-safe melee attack gate enforcing vanilla cooldown, aim alignment, reach,
 * and minimum inter-attack spacing.
 */
fun shouldAttackNow(
    attackStrength: Float,
    aimErrorDeg: Float,
    distanceSq: Double,
    ticksSinceLastAttack: Long,
): Boolean {
    if (!attackStrength.isFinite() || !aimErrorDeg.isFinite() || !distanceSq.isFinite()) return false
    val withinReach = distanceSq <= MAX_HUNT_ATTACK_REACH * MAX_HUNT_ATTACK_REACH
    return attackStrength >= MIN_HUNT_ATTACK_STRENGTH &&
        aimErrorDeg <= MAX_HUNT_AIM_ERROR_DEG &&
        withinReach &&
        ticksSinceLastAttack >= MIN_HUNT_ATTACK_SPACING_TICKS
}

/**
 * Pure slot selector preferring `minecraft:shears` for unsheared sheep when enabled, and
 * otherwise choosing the highest-tier melee weapon (`sword > axe`).
 */
fun selectBestWeaponSlot(
    slotIds: List<String?>,
    preferShears: Boolean,
    isUnshearedSheep: Boolean,
): Int? {
    if (preferShears && isUnshearedSheep) {
        val shearSlot = slotIds.indexOfFirst { id ->
            id != null && GoalKnowledgeCatalog.canonicalizeItemId(id) == "minecraft:shears"
        }
        if (shearSlot >= 0) return shearSlot
    }
    var bestSlot: Int? = null
    var bestScore = 0
    for (index in slotIds.indices) {
        val raw = slotIds[index] ?: continue
        val score = weaponPriorityScore(raw, isHotbar = index < HUNT_HOTBAR_SIZE)
        if (score > bestScore) {
            bestScore = score
            bestSlot = index
        }
    }
    return bestSlot
}

/**
 * Pure predicate deciding whether a missing (`level.getEntity(id) == null`) previously damaged
 * entity should count as a confirmed kill rather than a distant despawn or unload.
 */
internal fun shouldConfirmMissingEntityKill(
    lastDistSq: Double,
    wasDeadOrDying: Boolean,
    ticksSinceLastHit: Long,
): Boolean {
    if (!lastDistSq.isFinite() || lastDistSq > KILL_CONFIRM_MAX_DIST_SQ) return false
    return wasDeadOrDying || (ticksSinceLastHit in 0L..KILL_RECENT_HIT_WINDOW_TICKS)
}

private fun weaponPriorityScore(rawId: String, isHotbar: Boolean): Int {
    val canonical = GoalKnowledgeCatalog.canonicalizeItemId(rawId)
    val tierRank = GoalKnowledgeCatalog.weaponTierOf(canonical).rank
    if (tierRank <= 0) return 0
    val swordBonus = if (canonical.endsWith("_sword")) 100 else 0
    val hotbarBonus = if (isHotbar) 1 else 0
    return swordBonus + tierRank * 2 + hotbarBonus
}

internal data class DamagedTargetRecord(
    var lastHitTick: Long,
    var lastDistSq: Double,
    var wasDeadOrDying: Boolean,
)

class GoalMobHuntExecutor : GoalLeafExecutor<GoalNode.HuntNode> {

    private companion object {
        const val LOOT_PICKUP_RADIUS = 10.0
        const val MAX_LOW_HEALTH_WAIT_TICKS = 100
        const val GOTO_REISSUE_TICKS = 8L
        const val GOTO_MOVE_DELTA_SQ = 6.25
        const val TARGET_UNREACHABLE_TICKS = 160L
        const val MAX_OBSTRUCTED_TICKS = 40L
        const val WEAPON_SWITCH_COOLDOWN_TICKS = 2L
    }

    private var activeNodeId: String? = null
    private var baselineDropCount: Int = 0
    private var lastDropCount: Int = 0
    private var trackedTargetId: Int? = null
    private var targetTrackedSinceTick: Long = 0L
    private var obstructedSinceTick: Long? = null
    private var lastProgressTick: Long = 0L
    private var lastAttackTick: Long = -100L
    private var lastWeaponSwitchTick: Long = -100L
    private var lastGotoTick: Long = -100L
    private var lastGotoPos: BlockPos? = null
    private var lowHealthWaitTicks: Int = 0
    private var startedBaritone: Boolean = false
    private var exploring: Boolean = false
    private val damagedTargets = HashMap<Int, DamagedTargetRecord>()

    override fun tick(ctx: GoalExecContext, node: GoalNode.HuntNode): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        val canonicalDrop = node.targetItemId?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        if (activeNodeId != node.id) {
            cleanup()
            activeNodeId = node.id
            baselineDropCount = canonicalDrop?.let { CraftingGridDriver.countPlayerInventory(player)[it] ?: 0 } ?: 0
            lastDropCount = baselineDropCount
            lastProgressTick = ctx.currentTick
            GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        }
        val safetyResult = checkSafetyGate(ctx, node, player)
        if (safetyResult != null) return safetyResult

        val completion = checkCompletionAndKills(
            ctx = ctx,
            node = node,
            player = player,
            level = level,
            canonicalDrop = canonicalDrop,
        )
        if (completion != null) {
            ctx.confirmedKillsByNodeId.remove(node.id)
            cleanup()
            return completion
        }

        return stepHunt(
            ctx = ctx,
            node = node,
            player = player,
            level = level,
            gameMode = gameMode,
            canonicalDrop = canonicalDrop,
        )
    }

    override fun pauseForSurvival(ctx: GoalExecContext) {
        // Preserve ctx.confirmedKillsByNodeId so KILL_COUNT progress survives survival/user pause.
        cleanup()
    }

    override fun abort(ctx: GoalExecContext) {
        ctx.confirmedKillsByNodeId.clear()
        cleanup()
    }

    private fun checkSafetyGate(ctx: GoalExecContext, node: GoalNode.HuntNode, player: LocalPlayer): LeafTickOutcome? {
        if (node.isHostile && !ctx.config.allowHostileHunting) {
            cleanup()
            return LeafTickOutcome.Blocked("Hostile hunting disabled (enable AllowHostileHunting)")
        }
        val snap = SmartContext.snapshot
        val effectiveHealth = if (snap.inWorld) snap.effectiveHealth else (player.health + player.absorptionAmount)
        val unsafe = effectiveHealth < ctx.config.minHuntHealth || snap.danger == SmartContext.Danger.CRITICAL
        if (!unsafe) {
            lowHealthWaitTicks = 0
            return null
        }
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        lowHealthWaitTicks++
        return if (lowHealthWaitTicks > MAX_LOW_HEALTH_WAIT_TICKS) {
            val formattedHp = String.format(Locale.ROOT, "%.1f", effectiveHealth)
            cleanup()
            LeafTickOutcome.Blocked("Health too low to hunt ($formattedHp < ${ctx.config.minHuntHealth})")
        } else {
            LeafTickOutcome.InProgress("Waiting for safe health before hunting")
        }
    }

    private fun checkCompletionAndKills(
        ctx: GoalExecContext,
        node: GoalNode.HuntNode,
        player: LocalPlayer,
        level: ClientLevel,
        canonicalDrop: String?,
    ): LeafTickOutcome? {
        val newlyKilled = HuntEntitySupport.reapConfirmedKills(
            level = level,
            player = player,
            currentTick = ctx.currentTick,
            damagedTargets = damagedTargets,
        )
        if (newlyKilled.isNotEmpty()) {
            val updatedKills = (ctx.confirmedKillsByNodeId[node.id] ?: 0) + newlyKilled.size
            ctx.confirmedKillsByNodeId[node.id] = updatedKills
            if (trackedTargetId in newlyKilled) {
                trackedTargetId = null
                obstructedSinceTick = null
            }
            lastProgressTick = ctx.currentTick
        }
        if (node.mode == HuntMode.COLLECT_DROP && canonicalDrop != null) {
            val count = CraftingGridDriver.countPlayerInventory(player)[canonicalDrop] ?: 0
            if (count > lastDropCount) {
                lastDropCount = count
                lastProgressTick = ctx.currentTick
            }
            val gained = (count - baselineDropCount).coerceAtLeast(0)
            if (gained >= node.targetCount) {
                return LeafTickOutcome.Completed("Collected $gained x ${canonicalDrop.substringAfter(':')}")
            }
        }
        val totalKills = ctx.confirmedKillsByNodeId[node.id] ?: 0
        if (node.mode == HuntMode.KILL_COUNT && totalKills >= node.targetCount) {
            return LeafTickOutcome.Completed("Hunted $totalKills matching mob(s)")
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun stepHunt(
        ctx: GoalExecContext,
        node: GoalNode.HuntNode,
        player: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
        canonicalDrop: String?,
    ): LeafTickOutcome {
        if (node.mode == HuntMode.COLLECT_DROP && canonicalDrop != null) {
            val loot = HuntEntitySupport.findNearestDrop(level, player, canonicalDrop, LOOT_PICKUP_RADIUS)
            if (loot != null) {
                exploring = false
                navigateToward(ctx, loot.blockPosition())
                return LeafTickOutcome.InProgress("Collecting dropped ${canonicalDrop.substringAfter(':')}")
            }
        }
        val radius = minOf(node.maxRadius, ctx.config.huntSearchRadius).coerceAtLeast(8)
        val hasShears = (CraftingGridDriver.countPlayerInventory(player)["minecraft:shears"] ?: 0) > 0
        val target = HuntEntitySupport.resolveTarget(
            level = level,
            player = player,
            node = node,
            ctx = ctx,
            trackedId = trackedTargetId,
            searchRadius = radius,
            preferUnshearedOnly = node.preferShears && hasShears,
        )
        if (target == null) {
            trackedTargetId = null
            obstructedSinceTick = null
            val mobLabel = node.candidateEntityTypes.firstOrNull()?.substringAfter(':') ?: "mob"
            if (ctx.currentTick - lastProgressTick > ctx.stallTimeoutTicks) {
                cleanup()
                return LeafTickOutcome.Blocked("No $mobLabel found nearby")
            }
            if (!exploring || BaritoneService.status.process == BaritoneProcess.IDLE) {
                GoalExecSupport.releaseGoalLeases()
                exploring = BaritoneService.explore(owner = GoalExecSupport.GOAL_OWNER)
                startedBaritone = startedBaritone || exploring
            }
            return LeafTickOutcome.InProgress("Searching for $mobLabel")
        }
        exploring = false
        if (trackedTargetId != target.id) {
            trackedTargetId = target.id
            targetTrackedSinceTick = ctx.currentTick
            obstructedSinceTick = null
        }
        return engageTarget(ctx = ctx, node = node, player = player, gameMode = gameMode, target = target)
    }

    private fun engageTarget(
        ctx: GoalExecContext,
        node: GoalNode.HuntNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        target: LivingEntity,
    ): LeafTickOutcome {
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        val dist = HuntEntitySupport.distanceToEntityBox(player, target)
        return when {
            dist > MAX_HUNT_ATTACK_REACH -> {
                obstructedSinceTick = null
                GoalExecSupport.releaseGoalLeases()
                if (ctx.currentTick - targetTrackedSinceTick > TARGET_UNREACHABLE_TICKS) {
                    cleanup()
                    LeafTickOutcome.Retry("Hunt target unreachable", blacklistEntityId = target.id)
                } else {
                    navigateToward(ctx, target.blockPosition())
                    LeafTickOutcome.InProgress("Approaching ${target.name.string}")
                }
            }
            !player.hasLineOfSight(target) -> {
                GoalExecSupport.releaseGoalLeases()
                val since = obstructedSinceTick ?: ctx.currentTick.also { obstructedSinceTick = it }
                if (ctx.currentTick - since > MAX_OBSTRUCTED_TICKS) {
                    cleanup()
                    LeafTickOutcome.Retry("Hunt target obstructed (no line of sight)", blacklistEntityId = target.id)
                } else {
                    navigateToward(ctx, target.blockPosition())
                    LeafTickOutcome.InProgress("Moving around obstacle to ${target.name.string}")
                }
            }
            else -> {
                obstructedSinceTick = null
                startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
                lastGotoPos = null
                if (!GoalExecSupport.acquireStationaryLeases(
                        "hunt_engage",
                        ConflictMonitor.Resource.ROTATION,
                        ConflictMonitor.Resource.HOTBAR,
                        ConflictMonitor.Resource.INTERACTION,
                    )
                ) {
                    LeafTickOutcome.InProgress("Waiting for leases to engage ${target.name.string}")
                } else {
                    strikeOrShear(ctx = ctx, node = node, player = player, gameMode = gameMode, target = target, dist = dist)
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun strikeOrShear(
        ctx: GoalExecContext,
        node: GoalNode.HuntNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        target: LivingEntity,
        dist: Double,
    ): LeafTickOutcome {
        val isUnshearedSheep = target is Sheep && !target.isSheared
        if (ctx.currentTick - lastWeaponSwitchTick >= WEAPON_SWITCH_COOLDOWN_TICKS) {
            if (HuntEntitySupport.equipBestHuntTool(player, gameMode, node.preferShears, isUnshearedSheep)) {
                lastWeaponSwitchTick = ctx.currentTick
            }
        }
        val aimPoint = target.boundingBox.center
        GoalExecSupport.aimAt(ctx, player, aimPoint)
        val aimError = GoalExecSupport.aimErrorDegrees(player, aimPoint)
        val ticksSince = ctx.currentTick - lastAttackTick
        val holdingShears = GoalContainerSupport.itemIdOf(player.mainHandItem) == "minecraft:shears"
        if (node.preferShears && isUnshearedSheep && holdingShears) {
            if (aimError <= MAX_HUNT_AIM_ERROR_DEG && ticksSince >= MIN_HUNT_ATTACK_SPACING_TICKS) {
                interactEntity(target, EntityHitResult(target, aimPoint), InteractionHand.MAIN_HAND)
                lastAttackTick = ctx.currentTick
                lastProgressTick = ctx.currentTick
                trackedTargetId = null
            }
            return LeafTickOutcome.InProgress("Shearing ${target.name.string}")
        }
        val strength = player.getAttackStrengthScale(0.0f)
        if (shouldAttackNow(strength, aimError, dist * dist, ticksSince)) {
            gameMode.attack(player, target)
            player.swing(InteractionHand.MAIN_HAND)
            damagedTargets[target.id] = DamagedTargetRecord(
                lastHitTick = ctx.currentTick,
                lastDistSq = target.distanceToSqr(player),
                wasDeadOrDying = !target.isAlive || target.isDeadOrDying,
            )
            lastAttackTick = ctx.currentTick
            lastProgressTick = ctx.currentTick
            targetTrackedSinceTick = ctx.currentTick
            return LeafTickOutcome.InProgress("Attacking ${target.name.string}")
        }
        return LeafTickOutcome.InProgress("Aiming at ${target.name.string}")
    }

    private fun navigateToward(ctx: GoalExecContext, dest: BlockPos) {
        val prev = lastGotoPos
        val movedFar = prev == null || prev.distSqr(dest) >= GOTO_MOVE_DELTA_SQ
        val idle = BaritoneService.status.process == BaritoneProcess.IDLE
        val readyToReissue = ctx.currentTick - lastGotoTick >= GOTO_REISSUE_TICKS
        if (idle || (movedFar && readyToReissue)) {
            GoalExecSupport.releaseGoalLeases()
            val started = BaritoneService.goto(
                goal = BaritoneGoal.Block(dest.x, dest.y, dest.z),
                owner = GoalExecSupport.GOAL_OWNER,
                allowSmartUpgrade = false,
            )
            startedBaritone = startedBaritone || started
            lastGotoTick = ctx.currentTick
            lastGotoPos = dest
        }
    }

    private fun cleanup() {
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        activeNodeId = null
        baselineDropCount = 0
        lastDropCount = 0
        trackedTargetId = null
        targetTrackedSinceTick = 0L
        obstructedSinceTick = null
        lastProgressTick = 0L
        lastAttackTick = -100L
        lastWeaponSwitchTick = -100L
        lastGotoTick = -100L
        lastGotoPos = null
        lowHealthWaitTicks = 0
        exploring = false
        damagedTargets.clear()
    }
}

private object HuntEntitySupport {

    fun reapConfirmedKills(
        level: ClientLevel,
        player: LocalPlayer,
        currentTick: Long,
        damagedTargets: MutableMap<Int, DamagedTargetRecord>,
    ): Set<Int> {
        if (damagedTargets.isEmpty()) return emptySet()
        val confirmed = HashSet<Int>()
        val iterator = damagedTargets.entries.iterator()
        while (iterator.hasNext()) {
            val (id, record) = iterator.next()
            val entity = level.getEntity(id)
            if (entity != null) {
                record.lastDistSq = entity.distanceToSqr(player)
                if (!entity.isAlive || (entity is LivingEntity && entity.isDeadOrDying)) {
                    record.wasDeadOrDying = true
                    confirmed.add(id)
                    iterator.remove()
                }
            } else {
                val ticksSinceHit = currentTick - record.lastHitTick
                if (shouldConfirmMissingEntityKill(record.lastDistSq, record.wasDeadOrDying, ticksSinceHit)) {
                    confirmed.add(id)
                }
                iterator.remove()
            }
        }
        return confirmed
    }

    fun findNearestDrop(
        level: ClientLevel,
        player: LocalPlayer,
        canonicalItemId: String,
        maxRadius: Double,
    ): ItemEntity? {
        val maxDistSq = maxRadius * maxRadius
        var best: ItemEntity? = null
        var bestDistSq = maxDistSq
        for (entity in level.entitiesForRendering()) {
            if (entity !is ItemEntity || entity.isRemoved || !entity.isAlive) continue
            val safeAndMatching = !entity.isInLava &&
                entity.y >= level.minY + 1 &&
                GoalContainerSupport.itemIdOf(entity.item) == canonicalItemId
            if (!safeAndMatching) continue
            val distSq = entity.distanceToSqr(player)
            if (distSq <= bestDistSq) {
                bestDistSq = distSq
                best = entity
            }
        }
        return best
    }

    @Suppress("LongParameterList")
    fun resolveTarget(
        level: ClientLevel,
        player: LocalPlayer,
        node: GoalNode.HuntNode,
        ctx: GoalExecContext,
        trackedId: Int?,
        searchRadius: Int,
        preferUnshearedOnly: Boolean,
    ): LivingEntity? {
        val maxDistSq = searchRadius.toDouble() * searchRadius.toDouble()
        if (trackedId != null) {
            val tracked = level.getEntity(trackedId) as? LivingEntity
            if (tracked != null && isEligibleLiveEntity(
                    entity = tracked,
                    level = level,
                    player = player,
                    node = node,
                    ctx = ctx,
                    maxDistSq = maxDistSq,
                    preferUnshearedOnly = preferUnshearedOnly,
                )
            ) {
                return tracked
            }
        }
        var best: LivingEntity? = null
        var bestDistSq = maxDistSq
        for (entity in level.entitiesForRendering()) {
            if (entity !is LivingEntity) continue
            if (!isEligibleLiveEntity(
                    entity = entity,
                    level = level,
                    player = player,
                    node = node,
                    ctx = ctx,
                    maxDistSq = bestDistSq,
                    preferUnshearedOnly = preferUnshearedOnly,
                )
            ) {
                continue
            }
            bestDistSq = entity.distanceToSqr(player)
            best = entity
        }
        return best
    }

    fun distanceToEntityBox(player: LocalPlayer, entity: Entity): Double {
        val eye = player.eyePosition
        val box = entity.boundingBox
        val cx = eye.x.coerceIn(box.minX, box.maxX)
        val cy = eye.y.coerceIn(box.minY, box.maxY)
        val cz = eye.z.coerceIn(box.minZ, box.maxZ)
        return eye.distanceTo(Vec3(cx, cy, cz))
    }

    fun equipBestHuntTool(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        preferShears: Boolean,
        isUnshearedSheep: Boolean,
    ): Boolean {
        val inv = player.inventory
        val slotIds = List(HUNT_MAIN_INV_SIZE) { idx ->
            val stack = inv.getItem(idx)
            if (stack.isEmpty) null else GoalContainerSupport.itemIdOf(stack)
        }
        val bestSlot = selectBestWeaponSlot(slotIds, preferShears, isUnshearedSheep) ?: return false
        if (bestSlot < HUNT_HOTBAR_SIZE) {
            val changed = inv.selectedSlot != bestSlot
            GoalContainerSupport.selectHotbarSlotSafe(player, bestSlot)
            return changed
        }
        val targetHotbar = (0 until HUNT_HOTBAR_SIZE).firstOrNull { inv.getItem(it).isEmpty } ?: inv.selectedSlot
        val menu = player.containerMenu
        val menuSlot = menu.slots.firstOrNull { it.container === inv && it.containerSlot == bestSlot } ?: return false
        gameMode.handleContainerInput(menu.containerId, menuSlot.index, targetHotbar, ContainerInput.SWAP, player)
        GoalContainerSupport.selectHotbarSlotSafe(player, targetHotbar)
        return true
    }

    @Suppress("LongParameterList")
    private fun isEligibleLiveEntity(
        entity: LivingEntity,
        level: ClientLevel,
        player: LocalPlayer,
        node: GoalNode.HuntNode,
        ctx: GoalExecContext,
        maxDistSq: Double,
        preferUnshearedOnly: Boolean,
    ): Boolean {
        if (entity === player || !entity.isAlive || entity.isDeadOrDying) return false
        if (entity.id in ctx.blacklistedEntityIds || entity.distanceToSqr(player) > maxDistSq) return false
        if (preferUnshearedOnly && entity is Sheep && entity.isSheared) return false

        val isTame = (entity is TamableAnimal && entity.isTame) || (entity is AbstractHorse && entity.isTamed)
        val inHazard = entity.isInLava || entity.y < level.minY + 1 || isLavaAt(level, entity.blockPosition())
        val entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()
        return isValidHuntTarget(
            isPlayer = entity is Player,
            isBaby = entity is AgeableMob && entity.isBaby,
            hasCustomName = entity.hasCustomName(),
            isTame = isTame,
            inHazard = inHazard,
            entityTypeId = entityTypeId,
            candidateTypes = node.candidateEntityTypes,
        )
    }

    private fun isLavaAt(level: ClientLevel, pos: BlockPos): Boolean =
        GoalContainerSupport.blockIdAt(level, pos) == "minecraft:lava" ||
            GoalContainerSupport.blockIdAt(level, pos.below()) == "minecraft:lava"
}
