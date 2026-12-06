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
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisMeleeHelpers
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.world.entity.player.Player

/**
 * Port of Anubis `FriendGuardModule` — cancels melee attacks against other players in
 * LiquidBounce's [FriendManager][net.ccbluex.liquidbounce.features.misc.FriendManager]
 * using the existing cancellable [AttackEntityEvent] (zero new mixins), with a 1.5s
 * throttled chat hint.
 */
object ModuleFriendGuard : ClientModule(
    name = "FriendGuard",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    private const val HINT_COOLDOWN_MS = 1_500L

    private val chatHint by boolean("ChatHint", true)
    private var lastHintAtMs = -1L

    override fun onEnabled() {
        resetHintCooldown()
    }

    override fun onDisabled() {
        resetHintCooldown()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetHintCooldown()
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { event ->
        if (event.isCancelled) return@handler
        val currentPlayer = mc.player ?: return@handler
        val targetPlayer = event.entity as? Player
        val isFriend = targetPlayer != null && AnubisMeleeHelpers.isFriend(targetPlayer)
        if (!shouldBlockAttack(targetPlayer != null, targetPlayer === currentPlayer, isFriend) || targetPlayer == null) {
            return@handler
        }

        event.cancelEvent()
        if (tryAcquireHintCooldown(System.currentTimeMillis(), chatHint)) {
            chat("Blocked attack on friend ${targetPlayer.gameProfile.name}", this)
        }
    }

    fun shouldBlockAttack(isPlayer: Boolean, isSelf: Boolean, isFriend: Boolean): Boolean =
        isPlayer && !isSelf && isFriend

    fun isHintCooldownElapsed(lastHintAtMs: Long, nowMs: Long): Boolean =
        lastHintAtMs < 0L || nowMs - lastHintAtMs >= HINT_COOLDOWN_MS

    fun tryAcquireHintCooldown(nowMs: Long = System.currentTimeMillis(), chatHintEnabled: Boolean = chatHint): Boolean {
        if (!chatHintEnabled || !isHintCooldownElapsed(lastHintAtMs, nowMs)) {
            return false
        }
        lastHintAtMs = nowMs
        return true
    }

    fun resetHintCooldown() {
        lastHintAtMs = -1L
    }
}
