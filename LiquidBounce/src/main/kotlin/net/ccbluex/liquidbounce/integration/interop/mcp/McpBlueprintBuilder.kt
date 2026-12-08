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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.integration.interop.mcp

import com.google.gson.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeybindIsPressedEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Input
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

internal data class BlueprintVoxel(
    val x: Int,
    val y: Int,
    val z: Int,
    val blockId: String,
    val facing: String? = null,
    val sneak: Boolean? = null,
)

internal data class BuildJobStatus(
    val active: Boolean,
    val jobType: String,
    val state: String,
    val totalBlocks: Int,
    val placedBlocks: Int,
    val skippedBlocks: Int,
    val failedBlocks: Int,
    val currentTarget: Map<String, Any?>?,
    val error: String?,
)

private enum class BuildPhase {
    READY_TO_PLACE,
    WALKING,
    AIMING,
    VERIFYING,
}

private data class BuildVoxelEntry(
    val worldX: Int,
    val worldY: Int,
    val worldZ: Int,
    val blockId: String,
    val facing: String? = null,
    val sneak: Boolean? = null,
    var deferredCount: Int = 0,
)

private class ActiveBuildJob(
    val queue: MutableList<BuildVoxelEntry>,
    val totalBlocks: Int,
) {
    var cursor: Int = 0
    var placedBlocks: Int = 0
    var skippedBlocks: Int = 0
    var failedBlocks: Int = 0
    var phase: BuildPhase = BuildPhase.READY_TO_PLACE
    var waitTicks: Int = 0
    var attempts: Int = 0
    var lastError: String? = null
    var aimedForAttempt: Boolean = false
    var pendingPlan: McpSurvivalActions.PlacementPlan? = null

    fun currentEntry(): BuildVoxelEntry? = queue.getOrNull(cursor)
}

private class ActiveMineJob(
    val pos: BlockPos,
    val autoTool: Boolean,
    val maxTicks: Int,
    val deferred: CompletableDeferred<Map<String, Any?>>,
) {
    var ticksElapsed: Int = 0
}

private class ActiveUseHold(
    val maxTicks: Int,
    val deferred: CompletableDeferred<Int>,
) {
    var elapsedTicks: Int = 0
    var observedUsing: Boolean = false
}

private class TickWaiter(
    var remainingTicks: Int,
    val deferred: CompletableDeferred<Unit>,
    val onTick: (() -> Unit)? = null,
)

/**
 * Tick-driven Survival mining, batched blueprint building, item-use holding, and emergency stop.
 */
internal object McpBlueprintBuilder : EventListener {

    private const val MAX_BLUEPRINT_VOXELS = 512
    private const val MAX_MINE_TICKS = 1200

    private val lock = Any()

    @Volatile
    private var activeBuild: ActiveBuildJob? = null

    @Volatile
    private var activeMine: ActiveMineJob? = null

    @Volatile
    private var activeUseHold: ActiveUseHold? = null

    @Volatile
    private var activeSneakHold: Boolean = false

    @Volatile
    private var lastStatus: BuildJobStatus = idleStatus()

    private val tickWaiters = ArrayList<TickWaiter>()

    init {
        ensureGoalMutualExclusionWired()
    }

    internal fun ensureGoalMutualExclusionWired() {
        GoalTaskManager.isExternalBuildActive = { isActive() }
        GoalTaskManager.cancelExternalBuild = { reason ->
            if (OpSecHardenedLock.isLocked || reason.startsWith("Locked by OpSec", ignoreCase = true)) {
                emergencyStop(reason)
            } else {
                cancel(reason)
            }
        }
    }

    internal fun isActive(): Boolean = synchronized(lock) {
        activeBuild != null || activeMine != null
    }

    @Suppress("unused")
    private val gameTickHandler = handler<GameTickEvent> {
        if (OpSecHardenedLock.isLocked && hasActiveMcpWork()) {
            emergencyStop(OpSecHardenedLock.lockReason() ?: McpOpSecTools.DEFAULT_HARDENED_LOCK_REASON)
            return@handler
        }
        tickPendingWaiters()
        if (enforceLivePolicyOnTick()) {
            return@handler
        }
        tickUseHold()
        advanceMineIfActive()
        advanceBuildIfActive()
    }

    internal fun enforceLivePolicyOnTick(): Boolean {
        if (OpSecHardenedLock.isLocked) {
            if (hasActiveMcpWork()) {
                emergencyStop(OpSecHardenedLock.lockReason() ?: McpOpSecTools.DEFAULT_HARDENED_LOCK_REASON)
            }
            return true
        }
        if (activeUseHold == null && activeMine == null && activeBuild == null) {
            return false
        }
        val snap = McpAccessPolicy.snapshot()
        if (!snap.enabledByLaunchFlag || snap.tier == McpTier.DISABLED || snap.paused || SelfDestruct.isDestructed) {
            emergencyStop()
            return true
        }
        if ((activeBuild != null || activeMine != null) && snap.scopes[McpScope.WORLD_BUILD] != true) {
            cancel("scope_revoked")
        }
        if (activeUseHold != null && snap.scopes[McpScope.COMBAT_ENTITY] != true) {
            releaseActiveUseHold()
        }
        return false
    }

    @Suppress("unused")
    private val keyBindIsPressedHandler = handler<KeybindIsPressedEvent> { event ->
        if (activeUseHold != null && event.keyBinding == mc.options.keyUse) {
            event.isPressed = true
        }
        if (activeSneakHold && event.keyBinding == mc.options.keyShift) {
            event.isPressed = true
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        if (hasActiveMcpWork()) {
            emergencyStop()
        }
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        if (hasActiveMcpWork()) {
            emergencyStop()
        }
    }

    internal fun hasActiveMcpWork(): Boolean {
        val hasLocalWork = synchronized(lock) {
            val hasJob = activeBuild != null || activeMine != null
            val hasHoldOrWaiter = activeUseHold != null ||
                McpMoveHoldController.hasActiveHold() ||
                activeSneakHold ||
                tickWaiters.isNotEmpty()
            hasJob || hasHoldOrWaiter
        }
        return hasLocalWork ||
            BaritoneService.status.owner == "mcp" ||
            McpToolCatalog.hasLastGoal()
    }

    fun sortVoxelsBottomUp(voxels: List<BlueprintVoxel>): List<BlueprintVoxel> {
        if (voxels.size <= 1) return voxels.toList()
        val centerX = (voxels.minOf { it.x } + voxels.maxOf { it.x }) / 2.0
        val centerZ = (voxels.minOf { it.z } + voxels.maxOf { it.z }) / 2.0
        return voxels.sortedWith(
            compareBy<BlueprintVoxel>(
                { it.y },
                { (it.x - centerX) * (it.x - centerX) + (it.z - centerZ) * (it.z - centerZ) },
                { it.x },
                { it.z },
            ),
        )
    }

    fun parseBlueprintVoxels(args: JsonObject): List<BlueprintVoxel> {
        val arr = requireNotNull(args.get("voxels")?.takeIf { it.isJsonArray }?.asJsonArray) {
            "Missing array argument 'voxels'"
        }
        return arr.mapIndexed { index, elem ->
            val obj = requireNotNull(elem.takeIf { it.isJsonObject }?.asJsonObject) {
                "Voxel at index $index must be a JSON object"
            }
            val dx = requireVoxelInt(obj, "dx", "x", index)
            val dy = requireVoxelInt(obj, "dy", "y", index)
            val dz = requireVoxelInt(obj, "dz", "z", index)
            val block = requireNotNull(
                McpToolSupport.argStrOpt(obj, "block") ?: McpToolSupport.argStrOpt(obj, "blockId"),
            ) { "Voxel $index missing string 'block'" }
            val facing = McpToolSupport.argStrOpt(obj, "facing")?.takeIf { it.isNotBlank() }
            val sneak = McpToolSupport.argBoolOpt(obj, "sneak")
            BlueprintVoxel(dx, dy, dz, block, facing = facing, sneak = sneak)
        }
    }

    private fun requireVoxelInt(obj: JsonObject, primary: String, fallback: String, index: Int): Int =
        requireNotNull(McpToolSupport.argIntOpt(obj, primary) ?: McpToolSupport.argIntOpt(obj, fallback)) {
            "Voxel $index missing integer '$primary'"
        }

    fun validateBlueprint(voxels: List<BlueprintVoxel>) {
        require(voxels.isNotEmpty()) { "Blueprint must contain at least 1 block" }
        require(voxels.size <= MAX_BLUEPRINT_VOXELS) {
            "Blueprint has ${voxels.size} blocks, exceeding the maximum of $MAX_BLUEPRINT_VOXELS"
        }
        val badIndex = voxels.indexOfFirst { it.blockId.isBlank() }
        require(badIndex == -1) { "Blueprint voxel at index $badIndex has a blank blockId" }
        for ((index, voxel) in voxels.withIndex()) {
            val facing = voxel.facing ?: continue
            require(facing.isNotBlank()) { "Blueprint voxel at index $index has a blank facing" }
            val parsedFace = McpSurvivalActions.BlockFace.parse(facing)
            McpSurvivalActions.computePlacementRotationForFacing(normalizeBlockId(voxel.blockId), parsedFace)
        }
    }

    fun startBlueprint(
        originX: Int,
        originY: Int,
        originZ: Int,
        voxels: List<BlueprintVoxel>,
    ): BuildJobStatus {
        if (OpSecHardenedLock.isLocked) {
            error(OpSecHardenedLock.lockReason() ?: McpOpSecTools.DEFAULT_HARDENED_LOCK_REASON)
        }
        validateBlueprint(voxels)
        check(!GoalTaskManager.isRunning()) {
            "Cannot start blueprint/mine job while GoalPlanner is active; cancelGoal first"
        }
        val ordered = sortVoxelsBottomUp(voxels)
        val entries = ordered.mapTo(ArrayList(ordered.size)) { v ->
            BuildVoxelEntry(
                worldX = originX + v.x,
                worldY = originY + v.y,
                worldZ = originZ + v.z,
                blockId = normalizeBlockId(v.blockId),
                facing = v.facing?.trim(),
                sneak = v.sneak,
            )
        }
        synchronized(lock) {
            check(activeBuild == null && activeMine == null) {
                "Another build or mine job is already active (${lastStatus.jobType})"
            }
            val job = ActiveBuildJob(entries, entries.size)
            activeBuild = job
            lastStatus = buildJobStatusSnapshot(job, "BUILDING")
            return lastStatus
        }
    }

    fun startMineBlock(
        x: Int,
        y: Int,
        z: Int,
        autoTool: Boolean,
        maxTicks: Int,
    ): CompletableDeferred<Map<String, Any?>> {
        if (OpSecHardenedLock.isLocked) {
            error(OpSecHardenedLock.lockReason() ?: McpOpSecTools.DEFAULT_HARDENED_LOCK_REASON)
        }
        require(maxTicks in 1..MAX_MINE_TICKS) {
            "maxTicks must be between 1 and $MAX_MINE_TICKS (got $maxTicks)"
        }
        check(!GoalTaskManager.isRunning()) {
            "Cannot start blueprint/mine job while GoalPlanner is active; cancelGoal first"
        }
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val gameMode = mc.gameMode ?: error("Not in world")
        val pos = BlockPos(x, y, z)
        val state = level.getBlockState(pos)

        if (state.isAir) {
            return CompletableDeferred(mineResultMap(broken = true, ticks = 0, finalId = "minecraft:air", pos = pos, alreadyAir = true))
        }
        if (!player.isCreative && state.getDestroySpeed(level, pos) < 0f) {
            error("Block at ($x, $y, $z) is unbreakable")
        }
        val dist = McpSurvivalActions.distanceToBlockBox(player.eyePosition, x, y, z)
        require(dist <= McpSurvivalActions.MAX_VANILLA_REACH) {
            "Target block ($x, $y, $z) is out of reach (${String.format(Locale.ENGLISH, "%.2f", dist)}m > ${McpSurvivalActions.MAX_VANILLA_REACH}m)"
        }

        val deferred = CompletableDeferred<Map<String, Any?>>()
        synchronized(lock) {
            check(activeBuild == null && activeMine == null) {
                "Another build or mine job is already active (${lastStatus.jobType})"
            }
            if (autoTool) McpSurvivalActions.selectBestHotbarTool(player, state)
            val face = McpSurvivalActions.pickFacingDirection(player.eyePosition, x, y, z)
            aimAtBlockFace(player, pos, face)
            gameMode.startDestroyBlock(pos, face.toDirection())
            player.swing(InteractionHand.MAIN_HAND)

            if (level.getBlockState(pos).isAir) {
                deferred.complete(mineResultMap(broken = true, ticks = 0, finalId = "minecraft:air", pos = pos))
                return deferred
            }
            val job = ActiveMineJob(pos, autoTool, maxTicks, deferred)
            activeMine = job
            lastStatus = mineJobStatusSnapshot(job, "MINING")
        }
        return deferred
    }

    fun status(): BuildJobStatus = synchronized(lock) {
        activeBuild?.let { return buildJobStatusSnapshot(it, it.phase.name) }
        activeMine?.let { return mineJobStatusSnapshot(it, "MINING") }
        return lastStatus
    }

    fun cancel(reason: String = "cancelled"): BuildJobStatus =
        cancelInternal(reason, allowStopNav = true)

    private fun cancelInternal(reason: String, allowStopNav: Boolean): BuildJobStatus {
        var hadActiveJob = false
        var wasWalkingBuild = false
        val statusAfter = synchronized(lock) {
            val build = activeBuild
            val mine = activeMine
            hadActiveJob = build != null || mine != null
            wasWalkingBuild = build?.phase == BuildPhase.WALKING
            activeBuild = null
            activeMine = null

            lastStatus = when {
                build != null -> buildJobStatusSnapshot(build, "CANCELLED", activeOverride = false, errorOverride = reason)
                mine != null -> {
                    mine.deferred.complete(
                        mapOf(
                            "broken" to false,
                            "cancelled" to true,
                            "reason" to reason,
                            "ticksElapsed" to mine.ticksElapsed,
                            "x" to mine.pos.x,
                            "y" to mine.pos.y,
                            "z" to mine.pos.z,
                        ),
                    )
                    mineJobStatusSnapshot(mine, "CANCELLED", activeOverride = false, errorOverride = reason)
                }
                else -> lastStatus.copy(active = false, state = "IDLE", error = null)
            }
            lastStatus
        }
        if (allowStopNav && hadActiveJob && (BaritoneService.status.owner == "mcp" || wasWalkingBuild)) {
            stopActiveNavigation()
        }
        releaseSneakHoldSafe()
        if (hadActiveJob) {
            runOnMinecraftIfRunning { mc.gameMode?.stopDestroyBlock() }
        }
        return statusAfter
    }

    fun emergencyStop(reason: String = "emergency_stop") {
        GoalTaskManager.cancelIfMcpOwned(reason)
        val hadActiveJob = synchronized(lock) { activeBuild != null || activeMine != null }
        val shouldStopNav = hadActiveJob ||
            BaritoneService.status.owner == "mcp" ||
            McpToolCatalog.hasLastGoal()
        val waiterReason = if (reason == "emergency_stop") "MCP emergency stop" else reason
        cancelPendingTickWaiters(waiterReason)
        releaseActiveUseHold()
        McpMoveHoldController.release()
        releaseSneakHoldSafe()
        cancelInternal(reason, allowStopNav = false)
        if (shouldStopNav) {
            stopActiveNavigation()
        }
        runOnMinecraftIfRunning {
            val client = mc
            client.options.keyUp.isDown = false
            client.options.keyDown.isDown = false
            client.options.keyLeft.isDown = false
            client.options.keyRight.isDown = false
            client.options.keyJump.isDown = false
            client.options.keyShift.isDown = false
            client.options.keySprint.isDown = false
            client.options.keyUse.isDown = false
            client.options.keyAttack.isDown = false
            client.player?.let { p ->
                p.input.keyPresses = Input.EMPTY
                p.stopUsingItem()
                client.gameMode?.releaseUsingItem(p)
            }
        }
    }

    private fun cancelPendingTickWaiters(reason: String = "MCP emergency stop") {
        val pending = synchronized(lock) {
            val copy = tickWaiters.toList()
            tickWaiters.clear()
            copy
        }
        for (waiter in pending) {
            waiter.deferred.completeExceptionally(IllegalStateException(reason))
        }
    }

    private fun releaseActiveUseHold() {
        val useHold = synchronized(lock) {
            val hold = activeUseHold
            activeUseHold = null
            hold
        } ?: return
        useHold.deferred.complete(useHold.elapsedTicks)
        runOnMinecraftIfRunning {
            val client = mc
            client.options.keyUse.isDown = false
            client.player?.let { p ->
                p.stopUsingItem()
                client.gameMode?.releaseUsingItem(p)
            }
        }
    }

    internal fun beginUseHoldOnMinecraftThread(holdTicks: Int): CompletableDeferred<Int> {
        val deferred = CompletableDeferred<Int>()
        synchronized(lock) {
            activeUseHold?.let { prev -> prev.deferred.complete(prev.elapsedTicks) }
            activeUseHold = ActiveUseHold(holdTicks, deferred)
        }
        return deferred
    }

    internal fun hasActiveUseHold(): Boolean = activeUseHold != null

    internal suspend fun awaitUseHold(deferred: CompletableDeferred<Int>, holdTicks: Int): Int {
        val resultTicks = try {
            withTimeoutOrNull(holdTicks * 100L + 1_500L) { deferred.await() } ?: holdTicks
        } finally {
            synchronized(lock) {
                if (activeUseHold?.deferred === deferred) activeUseHold = null
            }
            withContext(Dispatchers.Minecraft) {
                mc.player?.let { p ->
                    p.stopUsingItem()
                    mc.gameMode?.releaseUsingItem(p)
                }
            }
        }
        return resultTicks
    }

    internal fun hasActiveSneakHold(): Boolean = activeSneakHold

    internal fun beginSneakHold(player: LocalPlayer) {
        synchronized(lock) { activeSneakHold = true }
        player.isShiftKeyDown = true
        val cur = player.input.keyPresses
        player.connection.send(
            ServerboundPlayerInputPacket(
                Input(cur.forward, cur.backward, cur.left, cur.right, cur.jump, true, cur.sprint),
            ),
        )
    }

    internal fun releaseSneakHold(player: LocalPlayer?) {
        val wasHolding = synchronized(lock) {
            val prev = activeSneakHold
            activeSneakHold = false
            prev
        }
        if (!wasHolding) return
        sendSneakRelease(player)
    }

    internal fun releaseSneakHoldSafe() {
        val wasHolding = synchronized(lock) {
            val prev = activeSneakHold
            activeSneakHold = false
            prev
        }
        if (!wasHolding) return
        runOnMinecraftIfRunning { sendSneakRelease(mc.player) }
    }

    private fun sendSneakRelease(player: LocalPlayer?) {
        if (player == null) return
        val physicalShift = mc.options.keyShift.isDown
        player.isShiftKeyDown = physicalShift
        val cur = player.input.keyPresses
        player.connection.send(
            ServerboundPlayerInputPacket(
                Input(cur.forward, cur.backward, cur.left, cur.right, cur.jump, physicalShift, cur.sprint),
            ),
        )
    }

    internal fun isTargetBlockVerified(targetBlockId: String, actualBlockId: String): Boolean =
        actualBlockId != "minecraft:air" &&
            McpSurvivalActions.placedBlockMatchesRequested(actualBlockId, targetBlockId)

    internal suspend fun awaitClientTicks(
        ticks: Int,
        timeoutMs: Long = 1_500L,
        onTick: (() -> Unit)? = null,
    ) {
        if (ticks <= 0) return
        val deferred = CompletableDeferred<Unit>()
        synchronized(lock) { tickWaiters.add(TickWaiter(ticks, deferred, onTick)) }
        try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            synchronized(lock) { tickWaiters.removeAll { it.deferred === deferred } }
        }
    }

    internal suspend fun awaitTicks(ticks: Int) {
        if (ticks <= 0) return
        awaitClientTicks(ticks, timeoutMs = ticks * 100L + 300L)
    }

    internal fun pendingTickWaiterCount(): Int = synchronized(lock) { tickWaiters.size }

    @Suppress("LongParameterList")
    fun isSelfIntersectingBlock(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        blockX: Int,
        blockY: Int,
        blockZ: Int,
    ): Boolean = McpStandPlanner.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, blockX, blockY, blockZ)

    fun distanceToBlockCenter(
        eyeX: Double,
        eyeY: Double,
        eyeZ: Double,
        blockX: Int,
        blockY: Int,
        blockZ: Int,
    ): Double = McpStandPlanner.distanceToBlockCenter(eyeX, eyeY, eyeZ, blockX, blockY, blockZ)

    @Suppress("LongParameterList")
    fun findSafeStandPosition(
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        isStandable: (x: Int, y: Int, z: Int) -> Boolean,
    ): BlockPos? = McpStandPlanner.findSafeStandPosition(targetX, targetY, targetZ, playerX, playerY, playerZ, isStandable)

    private fun tickPendingWaiters() {
        val ticked = ArrayList<TickWaiter>()
        val ready = ArrayList<TickWaiter>()
        synchronized(lock) {
            val iter = tickWaiters.iterator()
            while (iter.hasNext()) {
                val waiter = iter.next()
                if (waiter.onTick != null) ticked.add(waiter)
                waiter.remainingTicks -= 1
                if (waiter.remainingTicks <= 0) {
                    iter.remove()
                    ready.add(waiter)
                }
            }
        }
        for (waiter in ticked) runCatching { waiter.onTick?.invoke() }
        for (waiter in ready) waiter.deferred.complete(Unit)
    }

    private fun tickUseHold() {
        val hold = activeUseHold ?: return
        val player = mc.player
        if (player == null) {
            synchronized(lock) { activeUseHold = null }
            hold.deferred.complete(hold.elapsedTicks)
            return
        }
        hold.elapsedTicks += 1
        if (player.isUsingItem) hold.observedUsing = true
        val finishedEarly = hold.observedUsing && hold.elapsedTicks >= 2 && !player.isUsingItem
        if (finishedEarly || hold.elapsedTicks >= hold.maxTicks) {
            synchronized(lock) {
                if (activeUseHold === hold) activeUseHold = null
            }
            player.stopUsingItem()
            mc.gameMode?.releaseUsingItem(player)
            hold.deferred.complete(hold.elapsedTicks)
        }
    }

    private fun advanceMineIfActive() {
        val job = activeMine ?: return
        val level = mc.level ?: return
        val player = mc.player ?: return
        val gameMode = mc.gameMode ?: return

        val state = level.getBlockState(job.pos)
        if (state.isAir) {
            finishMineJob(job, broken = true, timedOut = false, finalBlockId = "minecraft:air")
            return
        }
        job.ticksElapsed += 1
        if (job.ticksElapsed > job.maxTicks) {
            gameMode.stopDestroyBlock()
            finishMineJob(job, broken = false, timedOut = true, finalBlockId = BuiltInRegistries.BLOCK.getKey(state.block).toString())
            return
        }
        val dist = McpSurvivalActions.distanceToBlockBox(player.eyePosition, job.pos.x, job.pos.y, job.pos.z)
        if (dist > McpSurvivalActions.MAX_VANILLA_REACH) {
            gameMode.stopDestroyBlock()
            finishMineJob(
                job,
                broken = false,
                timedOut = false,
                finalBlockId = BuiltInRegistries.BLOCK.getKey(state.block).toString(),
                error = "Moved out of reach",
            )
            return
        }
        if (job.autoTool) McpSurvivalActions.selectBestHotbarTool(player, state)
        val face = McpSurvivalActions.pickFacingDirection(player.eyePosition, job.pos.x, job.pos.y, job.pos.z)
        aimAtBlockFace(player, job.pos, face)
        gameMode.continueDestroyBlock(job.pos, face.toDirection())
        player.swing(InteractionHand.MAIN_HAND)

        if (level.getBlockState(job.pos).isAir) {
            finishMineJob(job, broken = true, timedOut = false, finalBlockId = "minecraft:air")
        } else {
            synchronized(lock) { lastStatus = mineJobStatusSnapshot(job, "MINING") }
        }
    }

    private fun finishMineJob(
        job: ActiveMineJob,
        broken: Boolean,
        timedOut: Boolean,
        finalBlockId: String,
        error: String? = null,
    ) {
        synchronized(lock) {
            if (activeMine === job) activeMine = null
            lastStatus = mineJobStatusSnapshot(
                job,
                state = if (broken) "COMPLETED" else "FAILED",
                activeOverride = false,
                errorOverride = error ?: if (timedOut) "Timed out after ${job.maxTicks} ticks" else null,
            )
        }
        val payload = buildMap<String, Any?> {
            put("broken", broken)
            put("timedOut", timedOut)
            put("ticksElapsed", job.ticksElapsed)
            put("finalBlockId", finalBlockId)
            put("x", job.pos.x)
            put("y", job.pos.y)
            put("z", job.pos.z)
            if (error != null) put("error", error)
        }
        job.deferred.complete(payload)
    }

    private fun advanceBuildIfActive() {
        val job = activeBuild ?: return
        val level = mc.level ?: return
        val player = mc.player ?: return
        val finished = McpBuildJobStepper.step(job, level, player)
        synchronized(lock) {
            if (activeBuild === job) {
                if (finished) activeBuild = null
                lastStatus = buildJobStatusSnapshot(
                    job,
                    state = if (finished) "COMPLETED" else job.phase.name,
                    activeOverride = !finished,
                )
            }
        }
    }

    /** Overridable in unit tests to observe navigation stops without a live Minecraft client. */
    internal var navigationStopper: () -> Unit = ::defaultStopActiveNavigation

    internal fun stopActiveNavigation() {
        navigationStopper()
    }
}

private fun aimAtBlockFace(player: LocalPlayer, pos: BlockPos, face: McpSurvivalActions.BlockFace) {
    val aim = McpSurvivalActions.computeLookRotation(
        player.x,
        player.eyeY,
        player.z,
        pos.x + 0.5 + face.stepX * 0.5,
        pos.y + 0.5 + face.stepY * 0.5,
        pos.z + 0.5 + face.stepZ * 0.5,
    )
    McpSurvivalActions.applyPlayerLook(player, aim.first, aim.second)
}

private fun mineResultMap(
    broken: Boolean,
    ticks: Int,
    finalId: String,
    pos: BlockPos,
    alreadyAir: Boolean = false,
): Map<String, Any?> = buildMap {
    put("broken", broken)
    if (alreadyAir) put("alreadyAir", true)
    put("ticksElapsed", ticks)
    put("finalBlockId", finalId)
    put("x", pos.x)
    put("y", pos.y)
    put("z", pos.z)
}

private fun defaultStopActiveNavigation() {
    runCatching { BaritoneService.stop(owner = "mcp") }
    runCatching { TungstenEngine.stopStandalone() }
    runCatching { BoatPilot.stop() }
    runCatching { ElytraPilot.requestLand("mcp_stop") }
    runCatching { McpToolCatalog.clearLastGoal() }
}

private fun runOnMinecraftIfRunning(block: () -> Unit) {
    val client = net.minecraft.client.Minecraft.getInstance() ?: return
    if (client.isSameThread) runCatching(block) else client.execute { runCatching(block) }
}

private fun normalizeBlockId(raw: String): String {
    val trimmed = raw.trim().lowercase(Locale.ENGLISH)
    return if (trimmed.contains(':')) trimmed else "minecraft:$trimmed"
}

private fun idleStatus() = BuildJobStatus(
    active = false,
    jobType = "NONE",
    state = "IDLE",
    totalBlocks = 0,
    placedBlocks = 0,
    skippedBlocks = 0,
    failedBlocks = 0,
    currentTarget = null,
    error = null,
)

private fun buildJobStatusSnapshot(
    job: ActiveBuildJob,
    state: String,
    activeOverride: Boolean = true,
    errorOverride: String? = job.lastError,
): BuildJobStatus = BuildJobStatus(
    active = activeOverride,
    jobType = "BLUEPRINT",
    state = state,
    totalBlocks = job.totalBlocks,
    placedBlocks = job.placedBlocks,
    skippedBlocks = job.skippedBlocks,
    failedBlocks = job.failedBlocks,
    currentTarget = job.currentEntry()?.let {
        mapOf("x" to it.worldX, "y" to it.worldY, "z" to it.worldZ, "blockId" to it.blockId, "index" to job.cursor)
    },
    error = errorOverride,
)

private fun mineJobStatusSnapshot(
    job: ActiveMineJob,
    state: String,
    activeOverride: Boolean = true,
    errorOverride: String? = null,
): BuildJobStatus = BuildJobStatus(
    active = activeOverride,
    jobType = "MINE",
    state = state,
    totalBlocks = 1,
    placedBlocks = 0,
    skippedBlocks = 0,
    failedBlocks = 0,
    currentTarget = mapOf(
        "x" to job.pos.x,
        "y" to job.pos.y,
        "z" to job.pos.z,
        "ticksElapsed" to job.ticksElapsed,
        "maxTicks" to job.maxTicks,
    ),
    error = errorOverride,
)

private object McpStandPlanner {

    private const val PREFERRED_STAND_DIST = 2.6
    private const val PLAYER_HALF_WIDTH = 0.3
    private const val PLAYER_EYE_HEIGHT = 1.62
    private const val PLAYER_HEIGHT = 1.8

    @Suppress("LongParameterList")
    fun isSelfIntersectingBlock(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        blockX: Int,
        blockY: Int,
        blockZ: Int,
    ): Boolean = maxX > blockX && minX < blockX + 1.0 &&
        maxY > blockY && minY < blockY + 1.0 &&
        maxZ > blockZ && minZ < blockZ + 1.0

    fun distanceToBlockCenter(
        eyeX: Double,
        eyeY: Double,
        eyeZ: Double,
        blockX: Int,
        blockY: Int,
        blockZ: Int,
    ): Double {
        val dx = (blockX + 0.5) - eyeX
        val dy = (blockY + 0.5) - eyeY
        val dz = (blockZ + 0.5) - eyeZ
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    @Suppress("LongParameterList")
    fun findSafeStandPosition(
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        isStandable: (Int, Int, Int) -> Boolean,
    ): BlockPos? =
        selectStandCandidate(targetX, targetY, targetZ, playerX, playerY, playerZ, 2.0..3.6, isStandable)
            ?: selectStandCandidate(targetX, targetY, targetZ, playerX, playerY, playerZ, 1.8..3.8, isStandable)

    @Suppress("LongParameterList")
    private fun selectStandCandidate(
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        eyeDistRange: ClosedFloatingPointRange<Double>,
        isStandable: (Int, Int, Int) -> Boolean,
    ): BlockPos? {
        var bestPos: BlockPos? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (dy in -4..2) {
            for (dx in -3..3) {
                for (dz in -3..3) {
                    val sx = targetX + dx
                    val sy = targetY + dy
                    val sz = targetZ + dz
                    val score = scoreCandidate(sx, sy, sz, targetX, targetY, targetZ, playerX, playerY, playerZ, eyeDistRange, isStandable)
                    if (score < bestScore) {
                        bestScore = score
                        bestPos = BlockPos(sx, sy, sz)
                    }
                }
            }
        }
        return bestPos
    }

    @Suppress("LongParameterList")
    private fun scoreCandidate(
        sx: Int,
        sy: Int,
        sz: Int,
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        eyeDistRange: ClosedFloatingPointRange<Double>,
        isStandable: (Int, Int, Int) -> Boolean,
    ): Double {
        if (isSelfIntersectingBlock(
                sx + 0.5 - PLAYER_HALF_WIDTH,
                sy.toDouble(),
                sz + 0.5 - PLAYER_HALF_WIDTH,
                sx + 0.5 + PLAYER_HALF_WIDTH,
                sy + PLAYER_HEIGHT,
                sz + 0.5 + PLAYER_HALF_WIDTH,
                targetX,
                targetY,
                targetZ,
            )
        ) {
            return Double.POSITIVE_INFINITY
        }
        val eyeDist = distanceToBlockCenter(sx + 0.5, sy + PLAYER_EYE_HEIGHT, sz + 0.5, targetX, targetY, targetZ)
        if (eyeDist !in eyeDistRange || !isStandable(sx, sy, sz)) return Double.POSITIVE_INFINITY
        val travelDist = hypot(sx + 0.5 - playerX, sz + 0.5 - playerZ) + abs(sy - playerY) * 1.5
        return travelDist + abs(eyeDist - PREFERRED_STAND_DIST) * 0.25
    }
}

private object McpBuildJobStepper {

    private const val MAX_WALK_WAIT_TICKS = 80
    private const val AIM_WAIT_TICKS = 2
    private const val VERIFY_WAIT_TICKS = 2
    private const val MAX_PLACE_ATTEMPTS = 3
    private const val MAX_LAYER_DEFERS = 2
    private const val MAX_SKIPS_PER_TICK = 32
    private const val BUILD_REACH_LIMIT = 4.2
    private const val SETTLE_WALK_REACH = 3.6

    fun step(job: ActiveBuildJob, level: ClientLevel, player: LocalPlayer): Boolean {
        when (job.phase) {
            BuildPhase.READY_TO_PLACE -> advanceReady(job, level, player)
            BuildPhase.WALKING -> advanceWalking(job, player)
            BuildPhase.AIMING -> advanceAiming(job, player)
            BuildPhase.VERIFYING -> advanceVerifying(job, level)
        }
        val done = job.cursor >= job.queue.size
        if (done) {
            McpBlueprintBuilder.releaseSneakHold(player)
            McpBlueprintBuilder.stopActiveNavigation()
        }
        return done
    }

    private fun advanceReady(job: ActiveBuildJob, level: ClientLevel, player: LocalPlayer) {
        var skips = 0
        while (job.cursor < job.queue.size && skips < MAX_SKIPS_PER_TICK) {
            val entry = job.queue[job.cursor]
            val state = level.getBlockState(BlockPos(entry.worldX, entry.worldY, entry.worldZ))
            val currentId = BuiltInRegistries.BLOCK.getKey(state.block).toString()

            if (McpBlueprintBuilder.isTargetBlockVerified(entry.blockId, currentId)) {
                McpBlueprintBuilder.releaseSneakHold(player)
                job.skippedBlocks += 1
                job.cursor += 1
                job.attempts = 0
                job.aimedForAttempt = false
                job.pendingPlan = null
                skips += 1
                continue
            }
            if (!state.canBeReplaced()) {
                failVoxel(job, "Target (${entry.worldX},${entry.worldY},${entry.worldZ}) occupied by $currentId")
                return
            }
            val itemQuery = McpSurvivalActions.resolveItemIdForBlockQuery(entry.blockId)
            if (!McpSurvivalActions.trySelectHotbarItem(itemQuery, exactOnly = true)) {
                failVoxel(job, "Missing block '${entry.blockId}' in inventory")
                return
            }
            if (needsReposition(player, entry)) {
                startWalk(job, level, player, entry)
                return
            }
            prepareOrAttemptPlacement(job, level, player, entry)
            return
        }
    }

    private fun prepareOrAttemptPlacement(
        job: ActiveBuildJob,
        level: ClientLevel,
        player: LocalPlayer,
        entry: BuildVoxelEntry,
    ) {
        val support = McpSurvivalActions.findSupportFace(entry.worldX, entry.worldY, entry.worldZ) { sx, sy, sz ->
            val st = level.getBlockState(BlockPos(sx, sy, sz))
            !st.isAir && st.fluidState.isEmpty && !st.canBeReplaced()
        }
        if (support == null) {
            if (deferWithinLayer(job, entry)) {
                job.aimedForAttempt = false
                job.pendingPlan = null
                return
            }
            failVoxel(job, "No solid adjacent support around (${entry.worldX},${entry.worldY},${entry.worldZ})")
            return
        }
        val plan = job.pendingPlan ?: runCatching {
            McpSurvivalActions.preparePlacement(
                x = entry.worldX,
                y = entry.worldY,
                z = entry.worldZ,
                blockId = entry.blockId,
                face = null,
                autoSelect = true,
                facing = entry.facing,
                sneak = entry.sneak,
            )
        }.onFailure { err ->
            job.lastError = err.message
        }.getOrNull()
        if (plan == null) {
            recordAttemptFailure(job, entry, null)
            return
        }
        if (!job.aimedForAttempt && (plan.needsRotationSync || plan.shouldSneak)) {
            McpBlueprintBuilder.stopActiveNavigation()
            McpSurvivalActions.applyPlayerLook(player, plan.targetYaw, plan.targetPitch)
            if (plan.shouldSneak) {
                McpBlueprintBuilder.beginSneakHold(player)
            }
            job.pendingPlan = plan
            job.phase = BuildPhase.AIMING
            job.waitTicks = 0
            return
        }
        attemptPlacement(job, player, entry, plan)
    }

    private fun advanceAiming(job: ActiveBuildJob, player: LocalPlayer) {
        val plan = job.pendingPlan
        if (plan == null) {
            job.phase = BuildPhase.READY_TO_PLACE
            job.waitTicks = 0
            return
        }
        McpSurvivalActions.applyPlayerLook(player, plan.targetYaw, plan.targetPitch)
        if (plan.shouldSneak) {
            player.isShiftKeyDown = true
        }
        job.waitTicks += 1
        if (job.waitTicks >= AIM_WAIT_TICKS) {
            job.aimedForAttempt = true
            job.phase = BuildPhase.READY_TO_PLACE
            job.waitTicks = 0
        }
    }

    private fun attemptPlacement(
        job: ActiveBuildJob,
        player: LocalPlayer,
        entry: BuildVoxelEntry,
        plan: McpSurvivalActions.PlacementPlan,
    ) {
        McpBlueprintBuilder.stopActiveNavigation()
        val placedOk = runCatching {
            McpSurvivalActions.executePreparedInteraction(plan)
            true
        }.onFailure { err ->
            job.lastError = err.message
        }.getOrDefault(false)
        if (plan.shouldSneak) {
            McpBlueprintBuilder.releaseSneakHold(player)
        }
        job.pendingPlan = null
        job.aimedForAttempt = false

        if (placedOk) {
            job.phase = BuildPhase.VERIFYING
            job.waitTicks = 0
        } else {
            recordAttemptFailure(job, entry, null)
        }
    }

    private fun deferWithinLayer(job: ActiveBuildJob, entry: BuildVoxelEntry): Boolean {
        if (entry.deferredCount >= MAX_LAYER_DEFERS) return false
        var lastSameY = job.cursor
        for (i in (job.cursor + 1) until job.queue.size) {
            if (job.queue[i].worldY != entry.worldY) break
            lastSameY = i
        }
        if (lastSameY <= job.cursor) return false
        entry.deferredCount += 1
        job.queue.removeAt(job.cursor)
        job.queue.add(lastSameY, entry)
        job.attempts = 0
        return true
    }

    private fun startWalk(job: ActiveBuildJob, level: ClientLevel, player: LocalPlayer, entry: BuildVoxelEntry) {
        McpBlueprintBuilder.releaseSneakHold(player)
        val stand = McpStandPlanner.findSafeStandPosition(
            entry.worldX,
            entry.worldY,
            entry.worldZ,
            player.x,
            player.y,
            player.z,
        ) { sx, sy, sz -> isStandable(level, sx, sy, sz) }
        if (stand == null) {
            failVoxel(job, "No safe stand position for (${entry.worldX},${entry.worldY},${entry.worldZ})")
            return
        }
        if (!ModuleBaritone.enabled) ModuleBaritone.enabled = true
        val started = BaritoneService.goto(
            BaritoneGoal.Block(stand.x, stand.y, stand.z),
            owner = "mcp",
            allowSmartUpgrade = false,
            walkOnly = true,
        )
        if (!started) {
            recordAttemptFailure(
                job,
                entry,
                BaritoneService.lastActionError ?: "Unable to pathfind to stand tile (${stand.x},${stand.y},${stand.z})",
            )
            return
        }
        job.phase = BuildPhase.WALKING
        job.waitTicks = 0
        job.aimedForAttempt = false
        job.pendingPlan = null
    }

    private fun advanceWalking(job: ActiveBuildJob, player: LocalPlayer) {
        val entry = job.currentEntry() ?: return
        job.waitTicks += 1
        val box = player.boundingBox
        val intersecting = McpStandPlanner.isSelfIntersectingBlock(
            box.minX,
            box.minY,
            box.minZ,
            box.maxX,
            box.maxY,
            box.maxZ,
            entry.worldX,
            entry.worldY,
            entry.worldZ,
        )
        val dist = McpStandPlanner.distanceToBlockCenter(player.x, player.eyeY, player.z, entry.worldX, entry.worldY, entry.worldZ)
        val navIdle = !TungstenEngine.isActive && BaritoneService.status.process == BaritoneProcess.IDLE
        if (!intersecting && dist <= SETTLE_WALK_REACH && (navIdle || job.waitTicks >= 5)) {
            McpBlueprintBuilder.stopActiveNavigation()
            job.phase = BuildPhase.READY_TO_PLACE
            job.waitTicks = 0
            return
        }
        if (job.waitTicks >= MAX_WALK_WAIT_TICKS) {
            McpBlueprintBuilder.stopActiveNavigation()
            if (!intersecting && dist <= BUILD_REACH_LIMIT) {
                job.phase = BuildPhase.READY_TO_PLACE
                job.waitTicks = 0
            } else {
                recordAttemptFailure(job, entry, "Timed out walking into reach of (${entry.worldX},${entry.worldY},${entry.worldZ})")
            }
        }
    }

    private fun advanceVerifying(job: ActiveBuildJob, level: ClientLevel) {
        val entry = job.currentEntry() ?: return
        job.waitTicks += 1
        if (job.waitTicks < VERIFY_WAIT_TICKS) return

        val state = level.getBlockState(BlockPos(entry.worldX, entry.worldY, entry.worldZ))
        val actualId = BuiltInRegistries.BLOCK.getKey(state.block).toString()
        if (McpBlueprintBuilder.isTargetBlockVerified(entry.blockId, actualId)) {
            job.placedBlocks += 1
            job.attempts = 0
            job.cursor += 1
            job.phase = BuildPhase.READY_TO_PLACE
            job.waitTicks = 0
        } else if (!state.isAir && !state.canBeReplaced()) {
            failVoxel(
                job,
                "Placed block mismatch at (${entry.worldX},${entry.worldY},${entry.worldZ}): " +
                    "expected ${entry.blockId}, found $actualId",
            )
        } else {
            recordAttemptFailure(job, entry, "Block verification failed at (${entry.worldX},${entry.worldY},${entry.worldZ})")
        }
    }

    private fun recordAttemptFailure(job: ActiveBuildJob, entry: BuildVoxelEntry, reason: String?) {
        job.attempts += 1
        job.aimedForAttempt = false
        job.pendingPlan = null
        McpBlueprintBuilder.releaseSneakHoldSafe()
        if (reason != null) job.lastError = reason
        if (job.attempts >= MAX_PLACE_ATTEMPTS) {
            failVoxel(job, job.lastError ?: "Failed to place ${entry.blockId} at (${entry.worldX},${entry.worldY},${entry.worldZ})")
        } else {
            job.phase = BuildPhase.READY_TO_PLACE
            job.waitTicks = 0
        }
    }

    private fun failVoxel(job: ActiveBuildJob, error: String) {
        job.failedBlocks += 1
        job.attempts = 0
        job.aimedForAttempt = false
        job.pendingPlan = null
        McpBlueprintBuilder.releaseSneakHoldSafe()
        job.lastError = error
        job.cursor += 1
        job.phase = BuildPhase.READY_TO_PLACE
        job.waitTicks = 0
    }

    private fun needsReposition(player: LocalPlayer, entry: BuildVoxelEntry): Boolean {
        val box = player.boundingBox
        val hitSelf = McpStandPlanner.isSelfIntersectingBlock(
            box.minX,
            box.minY,
            box.minZ,
            box.maxX,
            box.maxY,
            box.maxZ,
            entry.worldX,
            entry.worldY,
            entry.worldZ,
        )
        if (hitSelf) return true
        return McpStandPlanner.distanceToBlockCenter(player.x, player.eyeY, player.z, entry.worldX, entry.worldY, entry.worldZ) > BUILD_REACH_LIMIT
    }

    private fun isStandable(level: ClientLevel, sx: Int, sy: Int, sz: Int): Boolean {
        val floorPos = BlockPos(sx, sy - 1, sz)
        val feetPos = BlockPos(sx, sy, sz)
        val headPos = BlockPos(sx, sy + 1, sz)
        val floorState = level.getBlockState(floorPos)
        val feetState = level.getBlockState(feetPos)
        val headState = level.getBlockState(headPos)
        val floorSolid = !floorState.isAir && floorState.fluidState.isEmpty &&
            !floorState.getCollisionShape(level, floorPos).isEmpty
        val feetPassable = feetState.fluidState.isEmpty && feetState.getCollisionShape(level, feetPos).isEmpty
        val headPassable = headState.fluidState.isEmpty && headState.getCollisionShape(level, headPos).isEmpty
        return floorSolid && feetPassable && headPassable
    }
}
