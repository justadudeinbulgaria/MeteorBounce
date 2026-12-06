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

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.utils.client.chat
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.vehicle.minecart.MinecartChest
import java.util.concurrent.ConcurrentLinkedQueue

private const val SWEEP_INTERVAL_TICKS = 20

/**
 * Port of Anubis `AntiTrapModule` — removes client-side [ArmorStand] and [MinecartChest]
 * trap entities on enable and spawn so body-blocking traps cannot pin the player, while
 * never removing the player's own vehicle.
 */
object ModuleAntiTrap : ClientModule(
    name = "AntiTrap",
    category = ModuleCategories.MISC,
), AnubisModule {

    private val removeExisting by boolean("RemoveExisting", true)
    private val preventSpawn by boolean("PreventSpawn", true)
    private val armorStands by boolean("ArmorStands", true)
    private val chestMinecarts by boolean("ChestMinecarts", true)

    private val pendingEntityIds = ConcurrentLinkedQueue<Int>()

    override fun onEnabled() {
        pendingEntityIds.clear()
        if (removeExisting) {
            removeExistingTraps()
        }
    }

    override fun onDisabled() {
        pendingEntityIds.clear()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        pendingEntityIds.clear()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (!preventSpawn || event.origin != TransferOrigin.INCOMING || event.isCancelled) return@handler
        val packet = event.packet as? ClientboundAddEntityPacket ?: return@handler
        val entityType = packet.type
        if ((armorStands && entityType == EntityTypes.ARMOR_STAND) ||
            (chestMinecarts && entityType == EntityTypes.CHEST_MINECART)
        ) {
            val entityId = packet.id
            pendingEntityIds.add(entityId)
            mc.execute {
                if (running && preventSpawn) {
                    discardPendingById(entityId)
                }
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentWorld = mc.level
        val currentPlayer = mc.player
        if (currentWorld == null || currentPlayer == null) {
            pendingEntityIds.clear()
            return@handler
        }

        if (preventSpawn) {
            while (pendingEntityIds.isNotEmpty()) {
                val id = pendingEntityIds.poll() ?: break
                discardPendingById(id)
            }
        } else {
            pendingEntityIds.clear()
        }

        if (preventSpawn && currentPlayer.tickCount % SWEEP_INTERVAL_TICKS == 0) {
            for (entity in collectTrapEntities(currentWorld, currentPlayer)) {
                entity.discard()
            }
        }
    }

    private fun discardPendingById(id: Int) {
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        val entity = currentWorld.getEntity(id) ?: return
        if (!entity.isRemoved && isEntityRemovable(currentPlayer, entity)) {
            entity.discard()
        }
    }

    private fun removeExistingTraps() {
        val currentWorld = mc.level ?: return
        val currentPlayer = mc.player ?: return
        val traps = collectTrapEntities(currentWorld, currentPlayer)
        for (entity in traps) {
            entity.discard()
        }
        if (traps.isNotEmpty()) {
            val noun = if (traps.size == 1) "trap entity" else "trap entities"
            chat("Removed ${traps.size} $noun", this)
        }
    }

    private fun collectTrapEntities(world: ClientLevel, player: LocalPlayer): List<Entity> {
        val traps = ArrayList<Entity>()
        for (entity in world.entitiesForRendering()) {
            if (!entity.isRemoved && isEntityRemovable(player, entity)) {
                traps.add(entity)
            }
        }
        return traps
    }

    private fun isEntityRemovable(player: LocalPlayer, entity: Entity): Boolean {
        if (entity === mc.cameraEntity || entity === player) {
            return false
        }
        val isPlayerVehicle = entity === player.vehicle || entity.hasPassenger(player)
        return isRemovableTrap(
            isArmorStand = entity is ArmorStand,
            isChestMinecart = entity is MinecartChest,
            armorStandsEnabled = armorStands,
            chestMinecartsEnabled = chestMinecarts,
            isPlayerVehicle = isPlayerVehicle,
        )
    }

    fun isRemovableTrap(
        isArmorStand: Boolean,
        isChestMinecart: Boolean,
        armorStandsEnabled: Boolean,
        chestMinecartsEnabled: Boolean,
        isPlayerVehicle: Boolean,
    ): Boolean {
        if (isPlayerVehicle) return false
        return (isArmorStand && armorStandsEnabled) || (isChestMinecart && chestMinecartsEnabled)
    }
}
