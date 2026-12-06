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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.CrystalOptimizerTracker
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeInstance
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents
import net.minecraft.world.item.enchantment.effects.AddValue

private data class CrystalHeldSample(val stack: ItemStack, val tick: Int)

private const val CRYSTAL_SAMPLE_CAPACITY = 64

/**
 * Port of Anubis `CrystalOptimizerModule` — optimistically removes End Crystals client-side
 * on positive-damage attacks so rapid crystal placement is not blocked by server RTT.
 */
object ModuleCrystalOptimizer : ClientModule(
    name = "CrystalOptimizer",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    private val restoreGhostTicks by int("RestoreGhostTicks", 8, 4..20, "ticks").onChanged { newTicks ->
        restoreAndReset(newTicks)
    }

    private var tracker = CrystalOptimizerTracker(restoreGhostTicks)
    private val ghostCrystals = HashMap<Int, EndCrystal>()
    private val serverRemoved = HashSet<Int>()
    private val recentSamples = ArrayDeque<CrystalHeldSample>(CRYSTAL_SAMPLE_CAPACITY)

    private var ticks = 0
    private var trackedSince = 0
    private var trackedPlayer: LocalPlayer? = null
    private var trackedLevel: ClientLevel? = null
    private var armedCrystalId = -1
    private val pendingRemovals = ArrayDeque<EndCrystal>()

    override fun onEnabled() {
        resetState(restoreGhostTicks)
    }

    override fun onDisabled() {
        restoreAndReset(restoreGhostTicks)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState(restoreGhostTicks)
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = EventPriorityConvention.READ_FINAL_STATE) { event ->
        if (event.isCancelled) return@handler
        val crystal = event.entity as? EndCrystal ?: return@handler
        armedCrystalId = crystal.id
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent>(priority = EventPriorityConvention.READ_FINAL_STATE) { event ->
        when (event.origin) {
            TransferOrigin.OUTGOING -> if (!event.isCancelled && mc.isSameThread) {
                when (val packet = event.packet) {
                    is ServerboundAttackPacket -> handleOutgoingAttack(packet.entityId)
                    is ServerboundSetCarriedItemPacket -> handleCarriedSlotSync(packet.slot)
                }
            }
            TransferOrigin.INCOMING -> when (val packet = event.packet) {
                is ClientboundRemoveEntitiesPacket -> mc.execute { handleServerRemove(packet) }
                is ClientboundSetEntityDataPacket -> handleEntityUpdate(packet.id)
                is ClientboundEntityPositionSyncPacket -> handleEntityUpdate(packet.id)
                is ClientboundTeleportEntityPacket -> handleEntityUpdate(packet.id)
                is ClientboundAddEntityPacket -> handleEntityUpdate(packet.id)
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) {
        armedCrystalId = -1
        val currentPlayer = mc.player
        val currentLevel = mc.level
        if (currentPlayer == null || currentLevel == null) {
            if (trackedPlayer != null || recentSamples.isNotEmpty()) {
                resetState(restoreGhostTicks)
            }
            return@handler
        }

        if (currentPlayer !== trackedPlayer || currentLevel !== trackedLevel) {
            resetState(restoreGhostTicks)
            trackedPlayer = currentPlayer
            trackedLevel = currentLevel
        }

        flushPendingRemovals(currentLevel)
        ticks++
        serverRemoved.removeIf { id -> currentLevel.getEntity(id) == null }
        sampleHeld(currentPlayer.mainHandItem)

        for (timedOutId in tracker.tick(ticks)) {
            ghostCrystals.remove(timedOutId)?.let { reviveCrystal(currentLevel, it) }
        }
    }

    fun hasDamageEnchantment(weapon: ItemStack): Boolean {
        var bonus = 0f
        for (entry in weapon.enchantments.entrySet()) {
            val enchantment = entry.key.value()
            for (effect in enchantment.getEffects(EnchantmentEffectComponents.DAMAGE)) {
                if (effect.requirements().isPresent || effect.effect() !is AddValue) {
                    continue
                }
                bonus += (effect.effect() as AddValue).value().calculate(entry.intValue)
            }
        }
        return bonus > 0f
    }

    private fun handleOutgoingAttack(entityId: Int) {
        if (entityId != armedCrystalId) return
        armedCrystalId = -1
        val currentPlayer = mc.player ?: return
        val currentLevel = mc.level ?: return
        if (trackedPlayer == null && trackedLevel == null) {
            trackedPlayer = currentPlayer
            trackedLevel = currentLevel
        }
        if (currentPlayer !== trackedPlayer || currentLevel !== trackedLevel) return

        val crystal = currentLevel.getEntity(entityId) as? EndCrystal ?: return
        val canBreak = crystal.id !in serverRemoved &&
            tracker.canOptimize(crystal.id) &&
            canBreakCrystalOnServer(currentPlayer, currentLevel, crystal)
        if (canBreak &&
            (hasDamageEnchantment(currentPlayer.mainHandItem) ||
                recentHandsDealDamage(currentPlayer, currentPlayer.mainHandItem, recentSamples, ticks, trackedSince, restoreGhostTicks))
        ) {
            enqueuePendingCrystalRemoval(pendingRemovals, crystal) { it.id }
        }
    }

    private fun handleCarriedSlotSync(slot: Int) {
        val currentPlayer = mc.player ?: return
        if (currentPlayer === trackedPlayer && Inventory.isHotbarSlot(slot)) {
            sampleHeld(currentPlayer.inventory.getItem(slot))
        }
    }

    private fun handleServerRemove(packet: ClientboundRemoveEntitiesPacket) {
        val iterator = packet.entityIds.intIterator()
        while (iterator.hasNext()) {
            val id = iterator.nextInt()
            tracker.onServerConfirmRemove(id)
            ghostCrystals.remove(id)
            pendingRemovals.removeAll { it.id == id }
            if (trackedLevel?.getEntity(id) is EndCrystal) {
                serverRemoved.add(id)
            }
        }
    }

    private fun handleEntityUpdate(entityId: Int) {
        mc.execute {
            if (!tracker.hasGhost(entityId)) return@execute
            tracker.onServerEntityStillAlive(entityId)
            val level = mc.level
            val ghost = ghostCrystals.remove(entityId)
            if (level != null && level === trackedLevel && ghost != null) {
                reviveCrystal(level, ghost)
            }
        }
    }

    private fun flushPendingRemovals(level: ClientLevel) {
        while (pendingRemovals.isNotEmpty()) {
            val crystal = pendingRemovals.removeFirst()
            if (!crystal.isRemoved && crystal.level() === level && tracker.canOptimize(crystal.id)) {
                crystal.discard()
                tracker.recordOptimisticRemove(crystal.id, ticks)
                ghostCrystals[crystal.id] = crystal
            }
        }
    }

    private fun sampleHeld(stack: ItemStack) {
        if (recentSamples.size >= CRYSTAL_SAMPLE_CAPACITY) {
            recentSamples.removeFirst()
        }
        recentSamples.addLast(CrystalHeldSample(stack, ticks))
    }

    private fun restoreAndReset(newRestoreTicks: Int) {
        val currentLevel = mc.level
        if (currentLevel != null && currentLevel === trackedLevel) {
            for (ghost in ghostCrystals.values) {
                reviveCrystal(currentLevel, ghost)
            }
        }
        resetState(newRestoreTicks)
    }

    private fun resetState(newRestoreTicks: Int) {
        tracker = CrystalOptimizerTracker(newRestoreTicks)
        ghostCrystals.clear()
        serverRemoved.clear()
        recentSamples.clear()
        trackedSince = ticks
        trackedPlayer = null
        trackedLevel = null
        armedCrystalId = -1
        pendingRemovals.clear()
    }
}

private fun canBreakCrystalOnServer(currentPlayer: LocalPlayer, level: ClientLevel, crystal: EndCrystal): Boolean {
    if (crystal.isRemoved || currentPlayer.isSpectator || currentPlayer.isDeadOrDying || currentPlayer.isSleeping) {
        return false
    }
    val weapon = currentPlayer.mainHandItem
    if (!weapon.isItemEnabled(level.enabledFeatures()) || currentPlayer.cannotAttackWithItem(weapon, 0)) {
        return false
    }
    if (!level.worldBorder.isWithinBounds(crystal.blockPosition())) {
        return false
    }
    return currentPlayer.isWithinAttackRange(weapon, crystal.boundingBox, 0.0)
}

@Suppress("LongParameterList")
private fun recentHandsDealDamage(
    currentPlayer: LocalPlayer,
    held: ItemStack,
    recentSamples: ArrayDeque<CrystalHeldSample>,
    ticks: Int,
    trackedSince: Int,
    restoreGhostTicks: Int,
): Boolean {
    if (!dealsPositiveMeleeDamage(currentPlayer, held)) return false

    val window = restoreGhostTicks.coerceAtLeast(1)
    var complete = ticks - trackedSince >= window
    var lastChecked = held
    var walked = 0

    for (sample in recentSamples.asReversed()) {
        if (ticks - sample.tick > window) break
        walked++
        if (sample.stack !== lastChecked) {
            if (!dealsPositiveMeleeDamage(currentPlayer, sample.stack)) return false
            lastChecked = sample.stack
        }
    }

    if (walked >= CRYSTAL_SAMPLE_CAPACITY) {
        complete = false
    }
    return complete || dealsPositiveMeleeDamage(currentPlayer, ItemStack.EMPTY)
}

private fun dealsPositiveMeleeDamage(living: LivingEntity, mainHand: ItemStack): Boolean {
    val damage = AttributeInstance(Attributes.ATTACK_DAMAGE) {}
    damage.baseValue = living.getAttributeBaseValue(Attributes.ATTACK_DAMAGE)

    for (effect in living.activeEffects) {
        effect.effect.value().createModifiers(effect.amplifier) { attribute, modifier ->
            if (attribute == Attributes.ATTACK_DAMAGE) {
                damage.addTransientModifier(modifier)
            }
        }
    }

    for (slot in EquipmentSlot.VALUES) {
        val stack = if (slot == EquipmentSlot.MAINHAND) mainHand else living.getItemBySlot(slot)
        if (!stack.isEmpty && !stack.isBroken) {
            stack.forEachModifier(slot) { attribute, modifier ->
                if (attribute == Attributes.ATTACK_DAMAGE) {
                    damage.addTransientModifier(modifier)
                }
            }
        }
    }

    return damage.value.toFloat() > 0f
}

private fun reviveCrystal(level: ClientLevel, old: EndCrystal): Boolean {
    if (level.getEntity(old.id) != null) return false
    val copy = EndCrystal(level, old.x, old.y, old.z)
    copy.id = old.id
    copy.uuid = old.uuid
    copy.setShowBottom(old.showsBottom())
    copy.beamTarget = old.beamTarget
    copy.time = old.time
    level.addEntity(copy)
    return true
}

internal fun <T> enqueuePendingCrystalRemoval(queue: ArrayDeque<T>, item: T, idOf: (T) -> Int): Boolean {
    val itemId = idOf(item)
    if (queue.any { idOf(it) == itemId }) return false
    queue.addLast(item)
    return true
}
