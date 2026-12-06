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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisMeleeHelpers
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisSlotReturn
import net.ccbluex.liquidbounce.frankenstein.anubis.drop
import net.ccbluex.liquidbounce.frankenstein.anubis.take
import net.ccbluex.liquidbounce.frankenstein.anubis.tick
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.ccbluex.liquidbounce.utils.raytracing.hasLineOfSight
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import kotlin.math.roundToInt

/**
 * Port of Anubis `ShieldBreakerModule` — swaps to an axe when hitting into a raised shield,
 * and in `Auto` mode automatically breaks blocking players in crosshair reach.
 */
object ModuleShieldBreaker : ClientModule(
    name = "ShieldBreaker",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    enum class Mode(override val tag: String) : Tagged {
        PASSIVE("Passive"),
        AUTO("Auto"),
    }

    private const val REARM_TICKS = 10
    private const val MAX_LEAD_TICKS = 4
    private const val MS_PER_TICK = 50.0f

    private val mode by enumChoice("Mode", Mode.PASSIVE)
    private val switchBack by boolean("SwitchBack", true)
    private val autoRange by float("AutoRange", 3.2f, 2.5f..4.5f).visibleWhen { mode == Mode.AUTO }

    private val slots = AnubisSlotReturn(holdTicks = 1)
    private var ticks = 0
    private var rearmTick = 0
    private var actedTick = -1

    override fun onEnabled() {
        resetState()
        slots.reset()
    }

    override fun onDisabled() {
        slots.drop(mc.player, switchBack)
        resetState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        slots.reset()
        resetState()
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (event.isCancelled) return@handler
        val currentPlayer = mc.player ?: return@handler
        val target = event.entity as? Player ?: return@handler
        if (target === currentPlayer || !target.isAlive) return@handler
        if (AnubisMeleeHelpers.disablesShield(currentPlayer.mainHandItem)) return@handler
        if (AnubisMeleeHelpers.isShieldBroken(target.id) || !isBlockingSoon(currentPlayer, target)) return@handler

        val axeSlot = AnubisMeleeHelpers.bestAxeSlot(currentPlayer.inventory)
        if (axeSlot >= 0 && slots.take(currentPlayer, axeSlot)) {
            mc.gameMode?.ensureHasSentCarriedItem()
            AnubisMeleeHelpers.noteShieldBroken(target.id)
            actedTick = ticks
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        ticks++
        slots.tick(mc.player, switchBack)
        if (mode == Mode.AUTO) {
            tryAutoBreak()
        }
    }

    fun computeLeadTicks(latencyMs: Int): Int =
        (latencyMs.coerceAtLeast(0) / MS_PER_TICK).roundToInt().coerceIn(0, MAX_LEAD_TICKS)

    private fun resetState() {
        ticks = 0
        rearmTick = 0
        actedTick = -1
    }

    private fun tryAutoBreak() {
        if (ticks < rearmTick || actedTick == ticks || ModuleAutoInvTotem.wantsHotbar) return
        val currentPlayer = mc.player ?: return
        val currentLevel = mc.level ?: return
        val gameMode = mc.gameMode ?: return
        if (!canPerformAutoAttack(currentPlayer, gameMode)) return

        val target = findShieldedTarget(currentPlayer) ?: return
        if (!prepareWeaponForBreak(currentPlayer, currentLevel, gameMode)) return

        gameMode.attack(currentPlayer, target)
        currentPlayer.swing(InteractionHand.MAIN_HAND)
        AnubisMeleeHelpers.noteShieldBroken(target.id)
        actedTick = ticks
        rearmTick = ticks + REARM_TICKS
    }

    private fun canPerformAutoAttack(currentPlayer: LocalPlayer, gameMode: MultiPlayerGameMode): Boolean {
        if (mc.gui.screen() != null || mc.missTime > 0 || gameMode.isDestroying) return false
        if (currentPlayer.isSpectator || currentPlayer.isDeadOrDying) return false
        if (currentPlayer.isUsingItem || currentPlayer.isHandsBusy) return false
        return currentPlayer.isSprinting == currentPlayer.wasSprinting
    }

    private fun findShieldedTarget(currentPlayer: LocalPlayer): Player? {
        val rotation = Rotation(currentPlayer.yRot, currentPlayer.xRot)
        val hit = currentPlayer.findEntityInCrosshair(autoRange.toDouble(), rotation) { entity ->
            entity is Player &&
                entity !== currentPlayer &&
                entity.isAlive &&
                !entity.isSpectator &&
                !entity.isCreative &&
                !AnubisMeleeHelpers.isFriend(entity)
        } ?: return null

        val target = hit.entity as? Player ?: return null
        if (!hasLineOfSight(currentPlayer.eyePosition, hit.location, currentPlayer)) return null
        if (AnubisMeleeHelpers.isShieldBroken(target.id) || !isBlockingSoon(currentPlayer, target)) return null
        return target
    }

    private fun prepareWeaponForBreak(
        currentPlayer: LocalPlayer,
        currentLevel: ClientLevel,
        gameMode: MultiPlayerGameMode,
    ): Boolean {
        if (!AnubisMeleeHelpers.disablesShield(currentPlayer.mainHandItem)) {
            val axeSlot = AnubisMeleeHelpers.bestAxeSlot(currentPlayer.inventory)
            if (axeSlot < 0 || !slots.take(currentPlayer, axeSlot)) return false
            gameMode.ensureHasSentCarriedItem()
        }

        val weapon = currentPlayer.mainHandItem
        return weapon.isItemEnabled(currentLevel.enabledFeatures()) && !currentPlayer.cannotAttackWithItem(weapon, 0)
    }

    private fun isBlockingSoon(currentPlayer: LocalPlayer, target: Player): Boolean {
        val latencyMs = mc.connection?.getPlayerInfo(currentPlayer.uuid)?.latency ?: 0
        val leadTicks = computeLeadTicks(latencyMs)
        return AnubisMeleeHelpers.isShieldBlocking(target, currentPlayer.position(), leadTicks)
    }
}
