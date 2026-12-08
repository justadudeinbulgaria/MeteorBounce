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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

sealed interface LeafTickOutcome {
    data class InProgress(val detail: String) : LeafTickOutcome
    data class Completed(val summary: String) : LeafTickOutcome
    data class Retry(
        val reason: String,
        val blacklistChest: ChestKey? = null,
        val blacklistEntityId: Int? = null,
    ) : LeafTickOutcome
    data class Blocked(val reason: String) : LeafTickOutcome
}

@Suppress("LongParameterList")
class GoalExecContext(
    val config: PlannerConfig,
    val rotationOwner: EventListener,
    val temporaryWorkstations: MutableMap<WorkstationType, BlockPos> = LinkedHashMap(),
    var activeFurnacePos: BlockPos? = null,
    val blacklistedChests: MutableSet<ChestKey> = LinkedHashSet(),
    val blacklistedEntityIds: MutableSet<Int> = LinkedHashSet(),
    var currentTick: Long = 0L,
    val stallTimeoutTicks: Int = config.stepStallTimeoutSec * 20,
    val confirmedKillsByNodeId: MutableMap<String, Int> = LinkedHashMap(),
)

interface GoalLeafExecutor<T : GoalNode> {
    fun tick(ctx: GoalExecContext, node: T): LeafTickOutcome
    fun pauseForSurvival(ctx: GoalExecContext)
    fun abort(ctx: GoalExecContext)
}

class GoalExecutorRegistry {
    private val workstationExecutor = EnsureWorkstationExecutor()
    private val craftExecutor = GoalCraftExecutor()
    private val smeltExecutor = GoalSmeltExecutor()
    private val mineExecutor = GoalMineExecutor()
    private val withdrawExecutor = GoalChestWithdrawExecutor()
    private val huntExecutor = GoalMobHuntExecutor()

    private var activeExecutor: GoalLeafExecutor<*>? = null
    private var activeNodeId: String? = null

    fun tickLeaf(ctx: GoalExecContext, node: GoalNode): LeafTickOutcome {
        if (node is GoalNode.BlockedNode) return LeafTickOutcome.Blocked(node.reason)
        if (node is GoalNode.CompositeNode) {
            return LeafTickOutcome.Blocked("Composite node '${node.label}' cannot be executed directly")
        }
        if (activeNodeId != null && activeNodeId != node.id) {
            activeExecutor?.abort(ctx)
            activeExecutor = null
            activeNodeId = null
        }
        val (executor, outcome) = dispatchLeaf(ctx, node)
        if (outcome is LeafTickOutcome.InProgress) {
            activeExecutor = executor
            activeNodeId = node.id
        } else {
            activeExecutor = null
            activeNodeId = null
        }
        return outcome
    }

    fun pauseActiveForSurvival(ctx: GoalExecContext) {
        activeExecutor?.pauseForSurvival(ctx)
        activeExecutor = null
        activeNodeId = null
        WorkstationHelper.resetReclaimState()
        GoalExecSupport.releaseGoalLeases()
    }

    fun abortActive(ctx: GoalExecContext) {
        activeExecutor?.abort(ctx)
        activeExecutor = null
        activeNodeId = null
        ctx.confirmedKillsByNodeId.clear()
        WorkstationHelper.resetReclaimState()
        GoalExecSupport.stopGoalBaritone(startedByUs = false)
        GoalExecSupport.releaseGoalLeases()
    }

    private fun dispatchLeaf(ctx: GoalExecContext, node: GoalNode): Pair<GoalLeafExecutor<*>, LeafTickOutcome> =
        when (node) {
            is GoalNode.EnsureWorkstationNode -> workstationExecutor to workstationExecutor.tick(ctx, node)
            is GoalNode.CraftNode -> craftExecutor to craftExecutor.tick(ctx, node)
            is GoalNode.SmeltNode -> smeltExecutor to smeltExecutor.tick(ctx, node)
            is GoalNode.MineNode -> mineExecutor to mineExecutor.tick(ctx, node)
            is GoalNode.WithdrawChestNode -> withdrawExecutor to withdrawExecutor.tick(ctx, node)
            is GoalNode.HuntNode -> huntExecutor to huntExecutor.tick(ctx, node)
            is GoalNode.BlockedNode -> craftExecutor to LeafTickOutcome.Blocked(node.reason)
            is GoalNode.CompositeNode ->
                craftExecutor to LeafTickOutcome.Blocked("Composite node '${node.label}' cannot be executed directly")
        }
}

private object GoalRotationBridge {

    private val proxyModule: ClientModule by lazy {
        object : ClientModule(
            name = "GoalPlannerRotation",
            category = ModuleCategories.PLAYER,
            notActivatable = true,
            hide = true,
        ) {
            override val running: Boolean
                get() = inGame && (delegateOwner?.running == true)
        }
    }

    @Volatile
    private var delegateOwner: EventListener? = null

    fun resolveProvider(owner: EventListener): ClientModule {
        if (owner is ClientModule) return owner
        delegateOwner = owner
        return proxyModule
    }

    fun clearDelegate() {
        delegateOwner = null
    }
}

internal object GoalExecSupport {

    const val GOAL_OWNER = "goal"
    const val REACH_DISTANCE = 4.5
    const val INTERACT_DISTANCE = 3.5
    const val DEFAULT_AIM_TOLERANCE_DEG = 18.0f
    private const val STATIONARY_LEASE_TTL_TICKS = 3

    fun acquireStationaryLeases(reason: String, vararg resources: ConflictMonitor.Resource): Boolean =
        ConflictMonitor.leases.acquireAll(
            resources = resources.toList(),
            owner = GOAL_OWNER,
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = reason,
            ttlTicks = STATIONARY_LEASE_TTL_TICKS,
        )

    fun releaseGoalLeases() {
        ConflictMonitor.leases.releaseOwner(GOAL_OWNER)
        GoalRotationBridge.clearDelegate()
    }

    fun stopGoalBaritone(startedByUs: Boolean): Boolean {
        if (startedByUs || BaritoneService.status.owner == GOAL_OWNER) {
            BaritoneService.stop(owner = GOAL_OWNER)
        }
        return false
    }

    fun aimAt(ctx: GoalExecContext, player: LocalPlayer, target: Vec3) {
        val (yaw, pitch) = computeLookAngles(player.eyePosition, target)
        val rotationTarget = TungstenExecutor.buildRotationTarget(
            yaw = yaw,
            pitch = pitch,
            smoothRotations = TungstenExecutor.isAntiCheatAdaptEnabled(),
            strictness = TungstenExecutor.currentAntiCheatStrictness(),
        )
        val provider = GoalRotationBridge.resolveProvider(ctx.rotationOwner)
        RotationManager.setRotationTarget(rotationTarget, Priority.IMPORTANT_FOR_USAGE_3, provider)
    }

    fun aimErrorDegrees(player: LocalPlayer, target: Vec3): Float {
        val (targetYaw, targetPitch) = computeLookAngles(player.eyePosition, target)
        val current = RotationManager.currentRotation ?: Rotation(player.yRot, player.xRot)
        val dYaw = wrapDegrees(targetYaw - current.yaw)
        val dPitch = targetPitch - current.pitch
        return hypot(dYaw.toDouble(), dPitch.toDouble()).toFloat()
    }

    fun distanceToBlockBox(eye: Vec3, pos: BlockPos): Double {
        val cx = eye.x.coerceIn(pos.x.toDouble(), pos.x + 1.0)
        val cy = eye.y.coerceIn(pos.y.toDouble(), pos.y + 1.0)
        val cz = eye.z.coerceIn(pos.z.toDouble(), pos.z + 1.0)
        return eye.distanceTo(Vec3(cx, cy, cz))
    }

    fun pickInteractFace(eye: Vec3, pos: BlockPos): Direction {
        val dx = eye.x - (pos.x + 0.5)
        val dy = eye.y - (pos.y + 0.5)
        val dz = eye.z - (pos.z + 0.5)
        val ax = abs(dx)
        val ay = abs(dy)
        val az = abs(dz)
        return when {
            ay >= ax && ay >= az -> if (dy >= 0.0) Direction.UP else Direction.DOWN
            ax >= ay && ax >= az -> if (dx >= 0.0) Direction.EAST else Direction.WEST
            else -> if (dz >= 0.0) Direction.SOUTH else Direction.NORTH
        }
    }

    fun faceCenter(pos: BlockPos, face: Direction): Vec3 = Vec3(
        pos.x + 0.5 + face.stepX * 0.5,
        pos.y + 0.5 + face.stepY * 0.5,
        pos.z + 0.5 + face.stepZ * 0.5,
    )

    private fun computeLookAngles(eye: Vec3, target: Vec3): Pair<Float, Float> {
        val dx = target.x - eye.x
        val dy = target.y - eye.y
        val dz = target.z - eye.z
        val horiz = hypot(dx, dz).coerceAtLeast(1e-6)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = (-Math.toDegrees(atan2(dy, horiz))).toFloat().coerceIn(-90f, 90f)
        return yaw to pitch
    }

    private fun wrapDegrees(deg: Float): Float {
        var wrapped = deg % 360f
        if (wrapped >= 180f) wrapped -= 360f
        if (wrapped < -180f) wrapped += 360f
        return wrapped
    }
}

internal object GoalContainerSupport {

    private const val HOTBAR_SIZE = 9
    private const val MAIN_INV_SIZE = 36
    private val FURNACE_BLOCK_IDS = setOf(
        "minecraft:furnace",
        "minecraft:blast_furnace",
        "minecraft:smoker",
    )

    fun itemIdOf(stack: ItemStack): String = BuiltInRegistries.ITEM.getKey(stack.item).toString()

    fun blockIdAt(level: ClientLevel, pos: BlockPos): String =
        BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).block).toString()

    fun isFurnaceBlockId(blockId: String): Boolean = blockId in FURNACE_BLOCK_IDS

    fun clickPacingTicks(): Long = if (TungstenExecutor.isAntiCheatAdaptEnabled()) 2L else 1L

    fun selectHotbarSlotSafe(player: LocalPlayer, slot: Int) {
        if (slot !in 0 until HOTBAR_SIZE) return
        if (player.inventory.selectedSlot != slot) {
            player.inventory.selectedSlot = slot
            player.connection.send(ServerboundSetCarriedItemPacket(slot))
        }
    }

    fun selectItemIntoHotbar(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalItemId: String,
    ): Boolean {
        val target = GoalKnowledgeCatalog.canonicalizeItemId(canonicalItemId)
        val inv = player.inventory
        for (slot in 0 until HOTBAR_SIZE) {
            val st = inv.getItem(slot)
            if (!st.isEmpty && itemIdOf(st) == target) {
                selectHotbarSlotSafe(player, slot)
                return true
            }
        }
        val mainSlot = (HOTBAR_SIZE until MAIN_INV_SIZE).firstOrNull { idx ->
            val st = inv.getItem(idx)
            !st.isEmpty && itemIdOf(st) == target
        } ?: return false
        val targetHotbar = (0 until HOTBAR_SIZE).firstOrNull { inv.getItem(it).isEmpty } ?: inv.selectedSlot
        val menu = player.containerMenu
        val menuSlot = menu.slots.firstOrNull { it.container === inv && it.containerSlot == mainSlot } ?: return false
        gameMode.handleContainerInput(menu.containerId, menuSlot.index, targetHotbar, ContainerInput.SWAP, player)
        selectHotbarSlotSafe(player, targetHotbar)
        return true
    }

    fun returnCarriedItem(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        preferredSlot: Int? = null,
    ) {
        if (menu.carried.isEmpty) return
        if (preferredSlot != null && preferredSlot in 0 until menu.slots.size) {
            gameMode.handleContainerInput(menu.containerId, preferredSlot, 0, ContainerInput.PICKUP, player)
        }
        if (menu.carried.isEmpty) return
        menu.slots.firstOrNull { it.container === player.inventory && it.item.isEmpty }?.let { empty ->
            gameMode.handleContainerInput(menu.containerId, empty.index, 0, ContainerInput.PICKUP, player)
        }
    }

    fun closeNonInventoryContainer(player: LocalPlayer, gameMode: MultiPlayerGameMode?) {
        val menu = player.containerMenu
        if (menu !is InventoryMenu) {
            if (gameMode != null) returnCarriedItem(player, gameMode, menu)
            player.closeContainer()
        }
    }
}
