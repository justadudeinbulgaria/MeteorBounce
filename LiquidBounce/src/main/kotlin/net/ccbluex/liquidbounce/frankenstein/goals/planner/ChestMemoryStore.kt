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

package net.ccbluex.liquidbounce.frankenstein.goals.planner

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.typeOrNull
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.level.block.BarrelBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.EnderChestBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.ChestType
import java.util.concurrent.ConcurrentHashMap

object ChestMemoryStore {

    /** Private [EventListener] carrier so [ChestMemoryStore] stays out of the public `@AddonApi` surface. */
    private object EventBus : EventListener

    internal val storeLock = Any()
    internal val chests = ConcurrentHashMap<ChestKey, RememberedChest>()

    @Suppress("unused")
    private val packetHandler = EventBus.handler<PacketEvent> { event ->
        if (event.isCancelled) return@handler
        when (event.origin) {
            TransferOrigin.OUTGOING -> ChestMemoryCapture.onOutgoingPacket(event.packet)
            TransferOrigin.INCOMING -> ChestMemoryCapture.onIncomingPacket(event.packet)
        }
    }

    @Suppress("unused")
    private val screenHandler = EventBus.handler<ScreenEvent> {
        mc.schedule { ChestMemoryCapture.captureOpenContainerScreen(clearPendingOnUntrackable = true) }
    }

    @Suppress("unused")
    private val disconnectHandler = EventBus.handler<DisconnectEvent> {
        clear()
    }

    @Suppress("unused")
    private val worldChangeHandler = EventBus.handler<WorldChangeEvent> { event ->
        if (event.world == null) {
            clear()
        } else {
            ChestMemoryCapture.clearTracking()
        }
    }

    fun snapshotAll(): List<RememberedChest> {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        return synchronized(storeLock) {
            chests.values.toList()
        }
    }

    fun query(
        dimensionId: String,
        nearX: Int,
        nearY: Int,
        nearZ: Int,
        maxRadius: Int,
        itemFilter: String? = null,
    ): List<RememberedChest> {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        val maxDistSq = maxRadius.toLong() * maxRadius.toLong()
        val canonicalFilter = itemFilter?.let(GoalKnowledgeCatalog::canonicalizeItemId)?.takeIf { it.isNotEmpty() }
        val snapshot = synchronized(storeLock) { chests.values.toList() }
        return snapshot
            .filter { chest ->
                chest.key.dimensionId == dimensionId &&
                    chest.explicitlyAllowed &&
                    ChestMemoryMath.minDistanceSq(chest, nearX, nearY, nearZ) <= maxDistSq &&
                    (canonicalFilter == null || (chest.itemCounts[canonicalFilter] ?: 0) > 0)
            }
            .sortedWith(
                compareBy<RememberedChest>(
                    { ChestMemoryMath.minDistanceSq(it, nearX, nearY, nearZ) },
                    { it.key.x },
                    { it.key.y },
                    { it.key.z },
                ),
            )
    }

    fun getAt(dimensionId: String, x: Int, y: Int, z: Int): RememberedChest? {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        return synchronized(storeLock) {
            chests[ChestKey(dimensionId, x, y, z)] ?: run {
                val target = Triple(x, y, z)
                chests.values.firstOrNull { chest ->
                    chest.key.dimensionId == dimensionId && chest.secondaryPos == target
                }
            }
        }
    }

    fun remember(chest: RememberedChest) {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        val (canonicalKey, canonicalSecondary) = canonicalizeChestPos(
            dimensionId = chest.key.dimensionId,
            posA = Triple(chest.key.x, chest.key.y, chest.key.z),
            posB = chest.secondaryPos,
        )
        val cleanedItems = ChestMemoryMath.cleanItemCounts(chest.itemCounts)
        val normalized = chest.copy(
            key = canonicalKey,
            secondaryPos = canonicalSecondary,
            itemCounts = cleanedItems,
        )
        synchronized(storeLock) {
            ChestMemoryMath.removeOverlapping(chests, canonicalKey, canonicalSecondary)
            chests[canonicalKey] = normalized
        }
    }

    fun updateAfterWithdraw(key: ChestKey, itemId: String, withdrawnCount: Int) {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        if (withdrawnCount <= 0) return
        val canonicalItem = GoalKnowledgeCatalog.canonicalizeItemId(itemId)
        if (canonicalItem.isEmpty()) return
        synchronized(storeLock) {
            val existing = getAt(key.dimensionId, key.x, key.y, key.z) ?: return
            val currentCount = existing.itemCounts[canonicalItem] ?: 0
            if (currentCount <= 0) return
            val updatedMap = LinkedHashMap(existing.itemCounts)
            val remaining = currentCount - withdrawnCount
            if (remaining <= 0) updatedMap.remove(canonicalItem) else updatedMap[canonicalItem] = remaining
            chests[existing.key] = existing.copy(itemCounts = updatedMap)
        }
    }

    fun syncContents(
        key: ChestKey,
        blockId: String,
        itemCounts: Map<String, Int>,
        nowMs: Long,
        secondaryPos: Triple<Int, Int, Int>? = null,
    ) {
        val (canonicalKey, canonicalSecondary) = canonicalizeChestPos(
            dimensionId = key.dimensionId,
            posA = Triple(key.x, key.y, key.z),
            posB = secondaryPos,
        )
        remember(
            RememberedChest(
                key = canonicalKey,
                secondaryPos = canonicalSecondary,
                blockId = blockId,
                itemCounts = itemCounts,
                lastSeenMs = nowMs,
                explicitlyAllowed = true,
            ),
        )
    }

    fun evictAt(dimensionId: String, x: Int, y: Int, z: Int) {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        val target = Triple(x, y, z)
        synchronized(storeLock) {
            val matchingKeys = chests.values
                .filter { chest ->
                    chest.key.dimensionId == dimensionId && (
                        (chest.key.x == x && chest.key.y == y && chest.key.z == z) ||
                            chest.secondaryPos == target
                        )
                }
                .map { it.key }
            for (k in matchingKeys) {
                chests.remove(k)
            }
        }
        ChestMemoryCapture.evictTrackingIfMatches(dimensionId, x, y, z)
    }

    fun clear() {
        synchronized(storeLock) {
            chests.clear()
            ChestMemoryPartitioner.resetToLiveContextLocked()
        }
        ChestMemoryCapture.clearTracking()
    }

    fun count(): Int {
        ChestMemoryPartitioner.syncFromLiveServerContext()
        return synchronized(storeLock) {
            chests.size
        }
    }

    fun canonicalizeChestPos(
        dimensionId: String,
        posA: Triple<Int, Int, Int>,
        posB: Triple<Int, Int, Int>?,
    ): Pair<ChestKey, Triple<Int, Int, Int>?> {
        if (posB == null || posA == posB) {
            return ChestKey(dimensionId, posA.first, posA.second, posA.third) to null
        }
        val cmp = compareValuesBy(posA, posB, { it.first }, { it.second }, { it.third })
        val primary = if (cmp <= 0) posA else posB
        val secondary = if (cmp <= 0) posB else posA
        return ChestKey(dimensionId, primary.first, primary.second, primary.third) to secondary
    }
}

private object ChestMemoryMath {
    fun cleanItemCounts(raw: Map<String, Int>): Map<String, Int> {
        val cleaned = LinkedHashMap<String, Int>()
        for ((rawId, count) in raw) {
            if (count <= 0) continue
            val canonical = GoalKnowledgeCatalog.canonicalizeItemId(rawId)
            if (canonical.isEmpty() || canonical == "minecraft:air") continue
            cleaned[canonical] = (cleaned[canonical] ?: 0) + count
        }
        return cleaned
    }

    fun minDistanceSq(chest: RememberedChest, x: Int, y: Int, z: Int): Long {
        val d1 = distSq(chest.key.x - x, chest.key.y - y, chest.key.z - z)
        val sec = chest.secondaryPos ?: return d1
        val d2 = distSq(sec.first - x, sec.second - y, sec.third - z)
        return minOf(d1, d2)
    }

    fun removeOverlapping(
        store: ConcurrentHashMap<ChestKey, RememberedChest>,
        canonicalKey: ChestKey,
        canonicalSecondary: Triple<Int, Int, Int>?,
    ) {
        val primaryTriple = Triple(canonicalKey.x, canonicalKey.y, canonicalKey.z)
        val toRemove = store.values
            .filter { existing ->
                existing.key.dimensionId == canonicalKey.dimensionId && (
                    existing.key == canonicalKey ||
                        existing.secondaryPos == primaryTriple ||
                        (canonicalSecondary != null && (
                            Triple(existing.key.x, existing.key.y, existing.key.z) == canonicalSecondary ||
                                existing.secondaryPos == canonicalSecondary
                            ))
                    )
            }
            .map { it.key }
        for (k in toRemove) {
            store.remove(k)
        }
    }

    private fun distSq(dx: Int, dy: Int, dz: Int): Long =
        dx.toLong() * dx.toLong() + dy.toLong() * dy.toLong() + dz.toLong() * dz.toLong()
}

private object ContainerBlockMatcher {
    fun extractTrackableScreen(screen: Screen?): AbstractContainerScreen<*>? = when (screen) {
        is ShulkerBoxScreen -> screen
        is ContainerScreen -> if (isEnderChestScreen(screen)) null else screen
        else -> null
    }

    fun isEnderChestScreen(screen: ContainerScreen): Boolean =
        screen.menu.typeOrNull === MenuType.GENERIC_9x3 &&
            screen.title.string == Component.translatable("container.enderchest").string

    fun isTrackableContainerState(state: BlockState): Boolean {
        val block = state.block
        if (block is EnderChestBlock) return false
        return block is ChestBlock || block is BarrelBlock || block is ShulkerBoxBlock
    }

    fun matchesScreenAndState(screen: AbstractContainerScreen<*>, state: BlockState): Boolean {
        val block = state.block
        return when (screen) {
            is ShulkerBoxScreen -> block is ShulkerBoxBlock
            is ContainerScreen -> block is ChestBlock || block is BarrelBlock
            else -> false
        }
    }

    fun findDoubleChestPartner(
        level: net.minecraft.client.multiplayer.ClientLevel,
        pos: BlockPos,
        state: BlockState,
    ): Triple<Int, Int, Int>? {
        if (state.block !is ChestBlock) return null
        if (state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) return null
        val partner = ChestBlock.getConnectedBlockPos(pos, state)
        val partnerState = level.getBlockState(partner)
        if (partnerState.block !is ChestBlock) return null
        return Triple(partner.x, partner.y, partner.z)
    }
}

internal data class PendingContainerInteraction(
    val primaryKey: ChestKey,
    val secondaryPos: Triple<Int, Int, Int>?,
    val blockId: String,
    val timestampMs: Long,
) {
    fun matches(target: ChestKey): Boolean {
        if (primaryKey.dimensionId != target.dimensionId) return false
        if (primaryKey == target) return true
        return secondaryPos == Triple(target.x, target.y, target.z)
    }
}

internal object ChestMemoryCapture {

    internal const val INTERACTION_BIND_TTL_MS = 3_000L

    @Volatile
    private var pendingInteraction: PendingContainerInteraction? = null

    @Volatile
    private var boundContainerId: Int = -1

    @Volatile
    private var boundInteraction: PendingContainerInteraction? = null

    fun clearTracking() {
        pendingInteraction = null
        boundContainerId = -1
        boundInteraction = null
    }

    fun onUntrackableScreen(clearPending: Boolean) {
        boundContainerId = -1
        boundInteraction = null
        if (clearPending) pendingInteraction = null
    }

    fun evictTrackingIfMatches(dimensionId: String, x: Int, y: Int, z: Int) {
        val target = ChestKey(dimensionId, x, y, z)
        if (pendingInteraction?.matches(target) == true) pendingInteraction = null
        if (boundInteraction?.matches(target) == true) {
            boundInteraction = null
            boundContainerId = -1
        }
    }

    fun onOutgoingPacket(packet: Any) {
        if (packet !is ServerboundUseItemOnPacket) return
        val pos = packet.hitResult.blockPos.immutable()
        mc.execute { recordContainerClick(pos) }
    }

    fun onIncomingPacket(packet: Any) {
        when (packet) {
            is ClientboundContainerSetContentPacket, is ClientboundContainerSetSlotPacket ->
                mc.schedule { captureOpenContainerScreen(clearPendingOnUntrackable = false) }
            is ClientboundBlockUpdatePacket -> {
                if (!ContainerBlockMatcher.isTrackableContainerState(packet.blockState)) {
                    val pos = packet.pos.immutable()
                    mc.execute { evictInCurrentLevel(pos) }
                }
            }
            is ClientboundSectionBlocksUpdatePacket -> {
                val evicted = ArrayList<BlockPos>()
                packet.runUpdates { pos, state ->
                    if (!ContainerBlockMatcher.isTrackableContainerState(state)) evicted.add(pos.immutable())
                }
                if (evicted.isNotEmpty()) {
                    mc.execute { evicted.forEach(::evictInCurrentLevel) }
                }
            }
        }
    }

    fun captureOpenContainerScreen(clearPendingOnUntrackable: Boolean) {
        val screen = mc.gui.screen()
        val containerScreen = ContainerBlockMatcher.extractTrackableScreen(screen) ?: run {
            onUntrackableScreen(clearPending = clearPendingOnUntrackable)
            return
        }
        val player = mc.player ?: return
        val level = mc.level ?: return
        val nowMs = System.currentTimeMillis()
        val dimId = level.dimension().identifier().toString()
        val interaction = resolveActiveInteraction(containerScreen.menu.containerId, dimId, nowMs) ?: return
        val primaryPos = BlockPos(interaction.primaryKey.x, interaction.primaryKey.y, interaction.primaryKey.z)
        val liveState = level.getBlockState(primaryPos)
        if (!ContainerBlockMatcher.matchesScreenAndState(containerScreen, liveState)) return

        val counts = LinkedHashMap<String, Int>()
        for (slot in containerScreen.menu.slots) {
            if (slot.container === player.inventory) continue
            val stack = slot.item
            if (stack.isEmpty) continue
            val itemId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
            counts[itemId] = (counts[itemId] ?: 0) + stack.count
        }
        ChestMemoryStore.syncContents(
            key = interaction.primaryKey,
            blockId = BuiltInRegistries.BLOCK.getKey(liveState.block).toString(),
            itemCounts = counts,
            nowMs = nowMs,
            secondaryPos = interaction.secondaryPos,
        )
    }

    internal fun recordPending(
        primaryKey: ChestKey,
        secondaryPos: Triple<Int, Int, Int>?,
        blockId: String,
        nowMs: Long,
    ) {
        pendingInteraction = PendingContainerInteraction(
            primaryKey = primaryKey,
            secondaryPos = secondaryPos,
            blockId = blockId,
            timestampMs = nowMs,
        )
    }

    internal fun resolveActiveInteraction(containerId: Int, dimId: String, nowMs: Long): PendingContainerInteraction? {
        val existing = boundInteraction
        if (existing != null && boundContainerId == containerId && existing.primaryKey.dimensionId == dimId) {
            return existing
        }
        boundContainerId = -1
        boundInteraction = null
        val pending = pendingInteraction ?: return null
        pendingInteraction = null
        if (pending.primaryKey.dimensionId != dimId || nowMs - pending.timestampMs > INTERACTION_BIND_TTL_MS) {
            return null
        }
        boundContainerId = containerId
        boundInteraction = pending
        return pending
    }

    private fun recordContainerClick(pos: BlockPos) {
        val level = mc.level ?: return
        val state = level.getBlockState(pos)
        if (!ContainerBlockMatcher.isTrackableContainerState(state)) return
        val dimId = level.dimension().identifier().toString()
        val secondaryPos = ContainerBlockMatcher.findDoubleChestPartner(level, pos, state)
        val (canonicalKey, canonicalSecondary) = ChestMemoryStore.canonicalizeChestPos(
            dimensionId = dimId,
            posA = Triple(pos.x, pos.y, pos.z),
            posB = secondaryPos,
        )
        recordPending(
            primaryKey = canonicalKey,
            secondaryPos = canonicalSecondary,
            blockId = BuiltInRegistries.BLOCK.getKey(state.block).toString(),
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun evictInCurrentLevel(pos: BlockPos) {
        val dimId = mc.level?.dimension()?.identifier()?.toString() ?: return
        ChestMemoryStore.evictAt(dimId, pos.x, pos.y, pos.z)
    }
}

internal data class ChestSessionPartition(
    val endpointKey: String = "",
    val sessionTransferEpoch: Long = 0L,
)

/**
 * Partitions [ChestMemoryStore] across Velocity/Bungee/Transfer sub-server switches by tracking
 * `(endpointKey, sessionTransferEpoch)` from [ServerObserver.serverContext].
 */
internal object ChestMemoryPartitioner {

    @Volatile
    private var activePartition: ChestSessionPartition = ChestSessionPartition()

    fun currentPartition(): ChestSessionPartition = activePartition

    fun onServerContextUpdated(ctx: ServerContextSnapshot) {
        applyPartition(
            ChestSessionPartition(
                endpointKey = ctx.endpointKey,
                sessionTransferEpoch = ctx.sessionTransferEpoch,
            ),
        )
    }

    fun syncFromLiveServerContext() {
        val ctx = ServerObserver.serverContext
        val live = ChestSessionPartition(
            endpointKey = ctx.endpointKey,
            sessionTransferEpoch = ctx.sessionTransferEpoch,
        )
        if (live != activePartition) {
            applyPartition(live)
        }
    }

    fun resetToLiveContextLocked() {
        val ctx = ServerObserver.serverContext
        activePartition = ChestSessionPartition(
            endpointKey = ctx.endpointKey,
            sessionTransferEpoch = ctx.sessionTransferEpoch,
        )
    }

    internal fun applyPartition(next: ChestSessionPartition) {
        val cleared = synchronized(ChestMemoryStore.storeLock) {
            val previous = activePartition
            if (previous == next) {
                false
            } else {
                activePartition = next
                val shouldEvict = ChestMemoryStore.chests.isNotEmpty()
                if (shouldEvict) {
                    ChestMemoryStore.chests.clear()
                }
                shouldEvict
            }
        }
        if (cleared) {
            ChestMemoryCapture.clearTracking()
        }
    }
}
