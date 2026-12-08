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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.enchant.EnchantPredictorSession
import net.ccbluex.liquidbounce.frankenstein.enchant.ServerEnchantMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.inventory.EnchantmentMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.EnchantingTableBlock
import kotlin.math.abs

/**
 * Predicts Enchanting Table outcomes via seed narrowing and optional 48-bit player LCG sync.
 *
 * All UI enhancements (side panel, slot tooltips, and in-table inventory hover previews) are
 * strictly scoped to [EnchantmentScreen] while this module is running.
 */
object ModuleEnchantPredictor : ClientModule("EnchantPredictor", ModuleCategories.MISC) {

    val showSidePanel by boolean("ShowSidePanel", true)
    val enhanceSlotTooltips by boolean("EnhanceSlotTooltips", true)
    val inTableInventoryHover by boolean("InTableInventoryHover", true)
    val enable48BitLcgSync by boolean("Enable48BitLcgSync", true)
    val desiredEnchants by text("DesiredEnchants", "fortune,silk_touch,mending,protection,sharpness,unbreaking")

    private const val TABLE_SCAN_RADIUS = 6
    private const val BOOKSHELF_WATCH_RADIUS = 3
    private const val ENCHANT_PROPERTY_MAX = 9

    private val tracking = EnchantTrackingState()
    private val rngNoiseTracker = PlayerRngNoiseTracker()

    override val tag: String
        get() = EnchantPredictorSession.state.serverMode.label

    override fun onDisabled() {
        tracking.clearAll()
        rngNoiseTracker.reset()
        EnchantPredictorSession.reset()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        tracking.clearAll()
        rngNoiseTracker.reset()
        EnchantPredictorSession.onWorldJoinOrChange()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        tracking.clearAll()
        rngNoiseTracker.reset()
        EnchantPredictorSession.onWorldJoinOrChange()
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent> { event ->
        if (event.screen is EnchantmentScreen) {
            onEnchantScreenOpened()
        } else if (tracking.wasEnchantScreenOpen) {
            tracking.onScreenClosed()
        }
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin == TransferOrigin.OUTGOING) {
            handleOutgoingPacket(event.packet)
        } else {
            handleIncomingPacket(event.packet)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentPlayer = mc.player ?: return@handler
        val level = mc.level ?: return@handler

        if (rngNoiseTracker.tick(currentPlayer)) {
            EnchantPredictorSession.onPlayerRngNoiseObserved()
        }
        syncObservedEnchantMode(tracking)

        if (mc.gui.screen() !is EnchantmentScreen) {
            tracking.wasEnchantScreenOpen = false
            return@handler
        }
        if (!tracking.wasEnchantScreenOpen) {
            onEnchantScreenOpened()
        }

        if (tracking.pendingBookshelfRefresh) {
            tracking.pendingBookshelfRefresh = false
            val updatedBookshelves = EnchantTableWorldHelper.countValidBookshelves(level, tracking.activeTablePos)
            EnchantPredictorSession.updateBookshelfCount(updatedBookshelves)
            tracking.sequence.onBookshelfChanged()
        }

        val menu = currentPlayer.containerMenu as? EnchantmentMenu ?: return@handler
        val hasUnsettled = EnchantTableWorldHelper.hasUnsettledClues(menu.costs, menu.enchantClue, menu.levelClue)
        if (tracking.sequence.tickAndCheckReady(hasUnsettled)) {
            val bookshelves = EnchantTableWorldHelper.countValidBookshelves(level, tracking.activeTablePos)
            tracking.lastObservedBookshelfCount = bookshelves
            flushObservation(level, menu, bookshelves)
            return@handler
        }

        val effective48Bit = resolveEffective48BitSync(enable48BitLcgSync, ServerObserver.serverContext.posture)
        val configKey = "$effective48Bit|$desiredEnchants"
        if (tracking.lastConfigKey != null && configKey != tracking.lastConfigKey && tracking.lastObservationSignature != null) {
            tracking.lastConfigKey = configKey
            flushObservation(level, menu, tracking.lastObservedBookshelfCount)
        }
    }

    private fun onEnchantScreenOpened() {
        val currentPlayer = mc.player ?: return
        val level = mc.level ?: return

        val resolvedPos = EnchantTableWorldHelper.resolveTablePos(
            level = level,
            origin = currentPlayer.blockPosition(),
            existing = tracking.activeTablePos,
            radius = TABLE_SCAN_RADIUS,
        )
        tracking.activeTablePos = resolvedPos
        tracking.wasEnchantScreenOpen = true
        tracking.pendingBookshelfRefresh = false
        tracking.lastObservedBookshelfCount = EnchantTableWorldHelper.countValidBookshelves(level, resolvedPos)
        tracking.lastObservationSignature = null
        val effective48Bit = resolveEffective48BitSync(enable48BitLcgSync, ServerObserver.serverContext.posture)
        tracking.lastConfigKey = "$effective48Bit|$desiredEnchants"

        val menu = currentPlayer.containerMenu as? EnchantmentMenu
        val initialSlot0 = menu?.getSlot(0)?.item
        tracking.sequence.onScreenOpened(initialSlot0?.let { EnchantTableWorldHelper.slotStateKey(it) })
        EnchantPredictorSession.onTableOpened(level, resolvedPos)
    }

    private fun handleOutgoingPacket(packet: Packet<*>) {
        when (packet) {
            is ServerboundUseItemOnPacket -> {
                val targetPos = packet.hitResult.blockPos.immutable()
                runOnClientThread(mc) {
                    if (mc.level?.getBlockState(targetPos)?.block == Blocks.ENCHANTING_TABLE) {
                        tracking.activeTablePos = targetPos
                    }
                }
            }
            is ServerboundContainerButtonClickPacket -> dispatchEnchantButtonClick(mc, packet, tracking)
            is ServerboundPlayerActionPacket -> {
                val action = packet.action
                if (action == ServerboundPlayerActionPacket.Action.DROP_ITEM ||
                    action == ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS
                ) {
                    runOnClientThread(mc) { EnchantPredictorSession.onPlayerRngNoiseObserved() }
                }
            }
        }
    }

    private fun handleIncomingPacket(packet: Packet<*>) {
        when (packet) {
            is ClientboundContainerSetDataPacket -> handleContainerSetData(packet)
            is ClientboundContainerSetSlotPacket -> handleContainerSetSlot(packet)
            is ClientboundContainerSetContentPacket -> handleContainerSetContent(packet)
            is ClientboundBlockUpdatePacket, is ClientboundSectionBlocksUpdatePacket -> handleBlockUpdatePacket(packet)
        }
    }

    private fun handleContainerSetData(packet: ClientboundContainerSetDataPacket) {
        if (packet.id !in 0..ENCHANT_PROPERTY_MAX) return
        val containerId = packet.containerId
        mc.execute {
            val menu = mc.player?.containerMenu as? EnchantmentMenu ?: return@execute
            if (menu.containerId != containerId) return@execute
            tracking.sequence.onContainerDataPacket()
        }
    }

    private fun handleContainerSetSlot(packet: ClientboundContainerSetSlotPacket) {
        if (packet.slot != 0) return
        val containerId = packet.containerId
        val stackCopy = packet.item.copy()
        mc.execute { handleSlot0Received(containerId, stackCopy) }
    }

    private fun handleContainerSetContent(packet: ClientboundContainerSetContentPacket) {
        val containerId = packet.containerId()
        val slot0Copy = packet.items().firstOrNull()?.copy() ?: return
        mc.execute { handleSlot0Received(containerId, slot0Copy) }
    }

    private fun handleBlockUpdatePacket(packet: Packet<*>) {
        if (packet is ClientboundBlockUpdatePacket) {
            val updatedPos = packet.pos.immutable()
            mc.execute {
                if (EnchantTableWorldHelper.isNearTable(tracking.activeTablePos, updatedPos, BOOKSHELF_WATCH_RADIUS)) {
                    tracking.pendingBookshelfRefresh = true
                }
            }
        } else if (packet is ClientboundSectionBlocksUpdatePacket) {
            mc.execute {
                if (EnchantTableWorldHelper.sectionTouchesTable(packet, tracking.activeTablePos, BOOKSHELF_WATCH_RADIUS)) {
                    tracking.pendingBookshelfRefresh = true
                }
            }
        }
    }

    private fun handleSlot0Received(containerId: Int, stackCopy: ItemStack) {
        if (mc.gui.screen() !is EnchantmentScreen) return
        val level = mc.level ?: return
        val menu = mc.player?.containerMenu as? EnchantmentMenu ?: return
        if (menu.containerId != containerId) return

        val snapshot = Slot0Snapshot(
            containerId = containerId,
            itemKey = if (stackCopy.isEmpty) null else EnchantTableWorldHelper.itemRegistryKey(stackCopy),
            stateKey = if (stackCopy.isEmpty) null else EnchantTableWorldHelper.slotStateKey(stackCopy),
            isEmpty = stackCopy.isEmpty,
            hasEnchants = EnchantTableWorldHelper.hasAnyEnchantments(stackCopy),
        )
        if (tracking.sequence.onSlot0Updated(snapshot) == Slot0ResultAction.VERIFY_RESULT) {
            EnchantPredictorSession.onSlot0ResultReceived(level, stackCopy)
            syncObservedEnchantMode(tracking)
        }
    }

    private fun flushObservation(level: ClientLevel, menu: EnchantmentMenu, bookshelves: Int) {
        val costs = menu.costs.copyOf()
        val clueIds = menu.enchantClue.copyOf()
        val clueLevels = menu.levelClue.copyOf()
        val slot0Copy = menu.getSlot(0).item.copy()
        val lower16 = menu.getEnchantmentSeed() and 0xFFFF

        val signature = buildSignature(
            containerId = menu.containerId,
            lower16 = lower16,
            bookshelves = bookshelves,
            slot0 = slot0Copy,
            costs = costs,
            clueIds = clueIds,
            clueLevels = clueLevels,
        )
        if (signature == tracking.lastObservationSignature) return

        val effective48Bit = resolveEffective48BitSync(enable48BitLcgSync, ServerObserver.serverContext.posture)
        tracking.lastObservationSignature = signature
        tracking.lastConfigKey = "$effective48Bit|$desiredEnchants"
        EnchantPredictorSession.onObservationAsync(
            level = level,
            lower16 = lower16,
            slot0Stack = slot0Copy,
            bookshelfCount = bookshelves,
            costs = costs,
            clueIds = clueIds,
            clueLevels = clueLevels,
            enable48BitSync = effective48Bit,
            desiredEnchantQuery = desiredEnchants,
        )
    }
}

private class EnchantTrackingState {
    val sequence = EnchantPacketSequenceTracker()
    var activeTablePos: BlockPos? = null
    var wasEnchantScreenOpen = false
    var pendingBookshelfRefresh = false
    var lastObservedBookshelfCount = 0
    var lastObservationSignature: ObservationSignature? = null
    var lastConfigKey: String? = null
    var lastReportedServerMode: ServerEnchantMode? = null

    fun clearAll() {
        activeTablePos = null
        wasEnchantScreenOpen = false
        pendingBookshelfRefresh = false
        lastObservedBookshelfCount = 0
        lastObservationSignature = null
        lastConfigKey = null
        lastReportedServerMode = null
        sequence.reset()
    }

    fun onScreenClosed() {
        wasEnchantScreenOpen = false
        lastObservationSignature = null
        lastConfigKey = null
        sequence.reset()
    }
}

internal data class PendingEnchantExpectation(
    val containerId: Int,
    val expectedItemKey: String,
)

internal data class Slot0Snapshot(
    val containerId: Int,
    val itemKey: String?,
    val stateKey: String?,
    val isEmpty: Boolean,
    val hasEnchants: Boolean,
)

internal enum class Slot0ResultAction {
    IGNORE,
    VERIFY_RESULT,
    CLEAR_PENDING,
}

/**
 * Pure-Kotlin state machine governing 2-tick packet burst debouncing, direct Slot 0 swap protection,
 * bookshelf-update non-dirtying, and `pendingEnchantClick` validation/timeout.
 */
internal class EnchantPacketSequenceTracker {

    var pendingDataDirty: Boolean = false
        private set

    var pendingSettleTicks: Int = 0
        private set

    var slot0ChangedWithoutFreshData: Boolean = false
        private set

    var pendingEnchantClick: PendingEnchantExpectation? = null
        private set

    val awaitingEnchantResult: Boolean
        get() = pendingEnchantClick != null

    private var lastSlot0StateKey: String = EMPTY_STATE_KEY
    private var awaitingResultTicks: Int = 0
    private var extraUnsettledTicks: Int = 0

    fun reset() {
        pendingDataDirty = false
        pendingSettleTicks = 0
        slot0ChangedWithoutFreshData = false
        pendingEnchantClick = null
        lastSlot0StateKey = EMPTY_STATE_KEY
        awaitingResultTicks = 0
        extraUnsettledTicks = 0
    }

    fun onScreenOpened(initialSlot0StateKey: String?) {
        reset()
        lastSlot0StateKey = initialSlot0StateKey ?: EMPTY_STATE_KEY
        pendingDataDirty = true
        pendingSettleTicks = SETTLE_DEBOUNCE_TICKS
    }

    fun onBookshelfChanged() {
        // Vanilla EnchantmentMenu does not re-roll costs or clues when bookshelves change while Slot 0
        // already holds an item; never dirty the observation queue for a bookshelf-only world change.
    }

    fun onContainerDataPacket() {
        pendingDataDirty = true
        pendingSettleTicks = SETTLE_DEBOUNCE_TICKS
        slot0ChangedWithoutFreshData = false
        extraUnsettledTicks = 0
    }

    fun onEnchantButtonClicked(containerId: Int, itemKey: String) {
        pendingEnchantClick = PendingEnchantExpectation(containerId = containerId, expectedItemKey = itemKey)
        awaitingResultTicks = 0
    }

    fun onSlot0Updated(snapshot: Slot0Snapshot): Slot0ResultAction {
        val nextStateKey = if (snapshot.isEmpty || snapshot.stateKey == null) EMPTY_STATE_KEY else snapshot.stateKey
        val slotChanged = nextStateKey != lastSlot0StateKey
        val swappedDirectly = lastSlot0StateKey != EMPTY_STATE_KEY && nextStateKey != EMPTY_STATE_KEY && slotChanged

        if (swappedDirectly) {
            slot0ChangedWithoutFreshData = true
        } else if (snapshot.isEmpty) {
            slot0ChangedWithoutFreshData = false
        }
        lastSlot0StateKey = nextStateKey

        if (slotChanged || snapshot.isEmpty) {
            pendingDataDirty = true
            pendingSettleTicks = SETTLE_DEBOUNCE_TICKS
            extraUnsettledTicks = 0
        }

        return evaluatePendingClick(snapshot)
    }

    fun tickAndCheckReady(hasUnsettledClues: Boolean): Boolean {
        if (pendingEnchantClick != null) {
            awaitingResultTicks++
            if (awaitingResultTicks > AWAITING_RESULT_TIMEOUT_TICKS) {
                pendingEnchantClick = null
                awaitingResultTicks = 0
            }
        }

        if (!pendingDataDirty) return false

        if (pendingSettleTicks > 0) {
            pendingSettleTicks--
        }
        if (pendingSettleTicks > 0) return false

        if (hasUnsettledClues && extraUnsettledTicks < MAX_EXTRA_UNSETTLED_TICKS) {
            extraUnsettledTicks++
            return false
        }

        pendingDataDirty = false
        slot0ChangedWithoutFreshData = false
        extraUnsettledTicks = 0
        return true
    }

    private fun evaluatePendingClick(snapshot: Slot0Snapshot): Slot0ResultAction {
        val pending = pendingEnchantClick ?: return Slot0ResultAction.IGNORE
        if (pending.containerId != snapshot.containerId) return Slot0ResultAction.IGNORE

        if (snapshot.isEmpty || snapshot.itemKey == null ||
            !isCompatibleEnchantResult(pending.expectedItemKey, snapshot.itemKey)
        ) {
            pendingEnchantClick = null
            awaitingResultTicks = 0
            return Slot0ResultAction.CLEAR_PENDING
        }

        if (snapshot.hasEnchants) {
            pendingEnchantClick = null
            awaitingResultTicks = 0
            return Slot0ResultAction.VERIFY_RESULT
        }
        return Slot0ResultAction.IGNORE
    }

    companion object {
        const val SETTLE_DEBOUNCE_TICKS = 2
        const val AWAITING_RESULT_TIMEOUT_TICKS = 40
        private const val MAX_EXTRA_UNSETTLED_TICKS = 2
        private const val EMPTY_STATE_KEY = "<empty>"

        fun isCompatibleEnchantResult(expectedItemKey: String, resultItemKey: String): Boolean =
            expectedItemKey == resultItemKey ||
                (expectedItemKey == "minecraft:book" && resultItemKey == "minecraft:enchanted_book")
    }
}

private class PlayerRngNoiseTracker {
    private var lastHurtTime = 0
    private var wasUsingConsumable = false
    private var lastUseRemaining = Int.MAX_VALUE

    fun reset() {
        lastHurtTime = 0
        wasUsingConsumable = false
        lastUseRemaining = Int.MAX_VALUE
    }

    fun tick(currentPlayer: LocalPlayer): Boolean {
        var noise = false
        val hurt = currentPlayer.hurtTime
        if (hurt > 0 && lastHurtTime == 0) noise = true
        lastHurtTime = hurt

        val usingNow = currentPlayer.isUsingItem
        val remaining = if (usingNow) currentPlayer.useItemRemainingTicks else Int.MAX_VALUE
        if (wasUsingConsumable && !usingNow && lastUseRemaining in 0..2) noise = true
        wasUsingConsumable = usingNow && currentPlayer.useItem.has(DataComponents.CONSUMABLE)
        lastUseRemaining = remaining
        return noise
    }
}

private object EnchantTableWorldHelper {

    private const val MAX_BOOKSHELVES = 15

    fun resolveTablePos(level: ClientLevel, origin: BlockPos, existing: BlockPos?, radius: Int): BlockPos? {
        val maxDistSq = (radius * radius).toDouble()
        if (existing != null &&
            existing.distSqr(origin) <= maxDistSq &&
            level.getBlockState(existing).block == Blocks.ENCHANTING_TABLE
        ) {
            return existing
        }

        var nearest: BlockPos? = null
        var bestDistSq = Double.MAX_VALUE
        val minPos = origin.offset(-radius, -radius, -radius)
        val maxPos = origin.offset(radius, radius, radius)
        for (candidate in BlockPos.betweenClosed(minPos, maxPos)) {
            if (level.getBlockState(candidate).block != Blocks.ENCHANTING_TABLE) continue
            val distSq = candidate.distSqr(origin)
            if (distSq <= maxDistSq && distSq < bestDistSq) {
                bestDistSq = distSq
                nearest = candidate.immutable()
            }
        }
        return nearest
    }

    fun countValidBookshelves(level: ClientLevel, tablePos: BlockPos?): Int {
        if (tablePos == null) return 0
        var count = 0
        for (offset in EnchantingTableBlock.BOOKSHELF_OFFSETS) {
            if (EnchantingTableBlock.isValidBookShelf(level, tablePos, offset)) count++
        }
        return count.coerceAtMost(MAX_BOOKSHELVES)
    }

    fun isNearTable(tablePos: BlockPos?, pos: BlockPos, radius: Int): Boolean {
        if (tablePos == null) return false
        return abs(pos.x - tablePos.x) <= radius &&
            abs(pos.y - tablePos.y) <= radius &&
            abs(pos.z - tablePos.z) <= radius
    }

    fun sectionTouchesTable(packet: ClientboundSectionBlocksUpdatePacket, tablePos: BlockPos?, radius: Int): Boolean {
        if (tablePos == null) return false
        var touched = false
        packet.runUpdates { pos, _ ->
            if (!touched && isNearTable(tablePos, pos, radius)) touched = true
        }
        return touched
    }

    fun hasUnsettledClues(costs: IntArray, clueIds: IntArray, clueLevels: IntArray): Boolean {
        for (i in costs.indices) {
            if (costs[i] > 0 && (clueIds[i] < 0 || clueLevels[i] <= 0)) return true
        }
        return false
    }

    fun itemRegistryKey(stack: ItemStack): String =
        BuiltInRegistries.ITEM.getKey(stack.item).toString()

    fun hasAnyEnchantments(stack: ItemStack): Boolean =
        stack.isEnchanted || stack.get(DataComponents.STORED_ENCHANTMENTS)?.isEmpty == false

    fun slotStateKey(stack: ItemStack): String =
        if (stack.isEmpty) {
            "<empty>"
        } else {
            "${itemRegistryKey(stack)}:${stack.count}:${hasAnyEnchantments(stack)}:${stack.damageValue}"
        }
}

private data class ObservationSignature(
    val containerId: Int,
    val lower16: Int,
    val bookshelves: Int,
    val slot0Key: String,
    val tableDataKey: String,
    val configKey: String,
)

private fun buildSignature(
    containerId: Int,
    lower16: Int,
    bookshelves: Int,
    slot0: ItemStack,
    costs: IntArray,
    clueIds: IntArray,
    clueLevels: IntArray,
): ObservationSignature = ObservationSignature(
    containerId = containerId,
    lower16 = lower16,
    bookshelves = bookshelves,
    slot0Key = EnchantTableWorldHelper.slotStateKey(slot0),
    tableDataKey = "${costs.joinToString(",")}|${clueIds.joinToString(",")}|${clueLevels.joinToString(",")}",
    configKey = "${resolveEffective48BitSync(ModuleEnchantPredictor.enable48BitLcgSync, ServerObserver.serverContext.posture)}|" +
        ModuleEnchantPredictor.desiredEnchants,
)

internal fun resolveEffective48BitSync(settingEnabled: Boolean, posture: ServerPosture): Boolean =
    settingEnabled &&
        posture != ServerPosture.PAPER_OR_PURPUR &&
        posture != ServerPosture.HARDENED_ANTICHEAT

private fun syncObservedEnchantMode(tracking: EnchantTrackingState) {
    val mode = EnchantPredictorSession.state.serverMode
    if (mode == tracking.lastReportedServerMode) return
    if (mode == ServerEnchantMode.PAPER_SHARED_RNG ||
        mode == ServerEnchantMode.VANILLA_48BIT_SYNC ||
        mode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
    ) {
        tracking.lastReportedServerMode = mode
        ServerObserver.reportEnchantMode(mode.name)
    }
}

private fun dispatchEnchantButtonClick(
    minecraft: Minecraft,
    packet: ServerboundContainerButtonClickPacket,
    tracking: EnchantTrackingState,
) {
    val containerId = packet.containerId()
    val slotIndex = packet.buttonId()
    if (slotIndex !in 0..2) return

    runOnClientThread(minecraft) {
        if (minecraft.gui.screen() !is EnchantmentScreen) return@runOnClientThread
        val level = minecraft.level ?: return@runOnClientThread
        val menu = minecraft.player?.containerMenu as? EnchantmentMenu ?: return@runOnClientThread
        if (menu.containerId != containerId) return@runOnClientThread

        val slot0Copy = menu.getSlot(0).item.copy()
        if (slot0Copy.isEmpty) return@runOnClientThread

        val bookshelves = EnchantTableWorldHelper.countValidBookshelves(level, tracking.activeTablePos)
        val itemKey = EnchantTableWorldHelper.itemRegistryKey(slot0Copy)
        tracking.sequence.onEnchantButtonClicked(containerId, itemKey)
        EnchantPredictorSession.onEnchantClicked(
            slotIndex = slotIndex,
            slot0Stack = slot0Copy,
            bookshelfCount = bookshelves,
            xpCost = menu.costs[slotIndex],
        )
    }
}

private inline fun runOnClientThread(minecraft: Minecraft, crossinline action: () -> Unit) {
    if (minecraft.isSameThread) {
        action()
    } else {
        minecraft.execute { action() }
    }
}
