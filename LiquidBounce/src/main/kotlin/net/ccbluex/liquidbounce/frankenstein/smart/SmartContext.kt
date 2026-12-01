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

package net.ccbluex.liquidbounce.frankenstein.smart

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.events.BlockBreakingProgressEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.HealthUpdateEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.BlockItem

/**
 * What the player is doing and how much danger they are in, computed once per tick and shared by
 * every smart feature (SmartVisuals, SmartUtility, the conflict monitor and the REST API) instead
 * of each re-deriving it with its own timers.
 *
 * Activities use hold windows: entering is immediate, leaving waits until the window expires, so
 * the state doesn't flicker between ticks (e.g. between two sword swings).
 */
object SmartContext : EventListener {

    enum class Activity(val displayName: String) {
        COMBAT("Combat"),
        FLIGHT("Flight"),
        PATHING("Pathing"),
        MINING("Mining"),
        BUILDING("Building"),
        IDLE("Idle")
    }

    enum class Danger { NONE, ELEVATED, CRITICAL }

    private const val COMBAT_HOLD_MS = 4_500L
    private const val MINING_HOLD_MS = 2_500L
    private const val BUILDING_HOLD_MS = 2_500L
    private const val THREAT_RANGE_SQ = 8.0 * 8.0

    var activity = Activity.IDLE
        private set
    var danger = Danger.NONE
        private set
    var dangerReasons: List<String> = emptyList()
        private set

    /** Non-friend players within 8 blocks */
    var nearbyThreats = 0
        private set

    @Volatile
    private var lastCombatAt = 0L

    @Volatile
    private var lastMiningAt = 0L

    @Volatile
    private var lastBuildingAt = 0L

    val inCombat get() = activity == Activity.COMBAT

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (event.entity is LivingEntity) lastCombatAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.OUTGOING) return@handler
        when (event.packet) {
            // Covers attacks sent by any engine's packet aura, which skip AttackEntityEvent
            is ServerboundAttackPacket -> lastCombatAt = System.currentTimeMillis()
            is ServerboundUseItemOnPacket -> {
                if (mc.player?.mainHandItem?.item is BlockItem) lastBuildingAt = System.currentTimeMillis()
            }
        }
    }

    @Suppress("unused")
    private val healthHandler = handler<HealthUpdateEvent> { event ->
        if (event.health < event.previousHealth) lastCombatAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val blockAttackHandler = handler<BlockAttackEvent> {
        lastMiningAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val blockBreakHandler = handler<BlockBreakingProgressEvent> {
        lastMiningAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        lastCombatAt = 0L
        lastMiningAt = 0L
        lastBuildingAt = 0L
        activity = Activity.IDLE
        danger = Danger.NONE
        dangerReasons = emptyList()
        nearbyThreats = 0
    }

    /**
     * Actual fighting only. A combat module merely being enabled is not combat: an idle crystal aura
     * left on kept the activity at COMBAT forever. Packet-based auras still count through the attack
     * packets they send (see [packetHandler]).
     */
    private fun hasCombatSignal(player: net.minecraft.client.player.LocalPlayer) =
        player.hurtTime > 0 || CombatManager.isInCombat || KillAuraTargetTracker.target != null

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = 100) {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler
        val now = System.currentTimeMillis()

        if (hasCombatSignal(player)) lastCombatAt = now
        if (mc.gameMode?.isDestroying == true) lastMiningAt = now

        activity = when {
            now - lastCombatAt < COMBAT_HOLD_MS -> Activity.COMBAT
            player.isFallFlying || player.abilities.flying -> Activity.FLIGHT
            BaritoneService.status.let { it.isActive && it.pausedBy.isEmpty() } -> Activity.PATHING
            now - lastMiningAt < MINING_HOLD_MS -> Activity.MINING
            now - lastBuildingAt < BUILDING_HOLD_MS -> Activity.BUILDING
            else -> Activity.IDLE
        }

        nearbyThreats = level.players().count {
            it !== player && it.isAlive && !it.isSpectator && !FriendManager.isFriend(it) &&
                it.distanceToSqr(player) <= THREAT_RANGE_SQ
        }

        val reasons = ArrayList<String>(4)
        var level0 = Danger.NONE
        fun raise(to: Danger, reason: String) {
            reasons += reason
            if (to > level0) level0 = to
        }

        val effectiveHealth = player.health + player.absorptionAmount
        when {
            effectiveHealth <= 6f -> raise(Danger.CRITICAL, "low health")
            effectiveHealth <= 12f -> raise(Danger.ELEVATED, "health below 12")
        }
        if (player.isInLava) raise(Danger.CRITICAL, "in lava")
        if (player.y < level.minY && player.deltaMovement.y < 0) raise(Danger.CRITICAL, "falling into the void")
        if (player.isOnFire && !player.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE)) {
            raise(Danger.ELEVATED, "on fire")
        }
        if (nearbyThreats > 0 && inCombat) raise(Danger.ELEVATED, "$nearbyThreats player(s) nearby")

        danger = level0
        dangerReasons = reasons
    }
}
