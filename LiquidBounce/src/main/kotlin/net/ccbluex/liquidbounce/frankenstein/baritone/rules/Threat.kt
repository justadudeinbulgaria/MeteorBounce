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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

/** What a player holds, as far as threat goes */
enum class Held { NONE, MELEE, CRYSTAL, ANCHOR, RANGED }

/** A nearby player at one moment; [approachingSpeed] in blocks per second, positive when closing in */
data class PlayerSnapshot(
    val name: String,
    val friend: Boolean,
    val distance: Double,
    /** 0 none, 1 leather/gold/chain, 2 iron, 3 diamond, 4 netherite */
    val armourTier: Int,
    val holding: Held,
    val lookingAtMe: Boolean,
    val approachingSpeed: Double,
    /** How long ago they hit you, null if not recently */
    val hitMeWithinMs: Long?,
)

object Threat {

    private const val APPROACHING = 0.5
    private const val RECENT_HIT_MS = 5_000

    /** 0 (harmless) … 3 (dangerous); friends are always 0 */
    fun level(p: PlayerSnapshot): Int {
        if (p.friend) return 0
        var score = 0
        if (p.armourTier >= 3) score++
        score += when (p.holding) {
            Held.CRYSTAL, Held.ANCHOR -> 2
            Held.MELEE, Held.RANGED -> 1
            Held.NONE -> 0
        }
        if (p.lookingAtMe && p.approachingSpeed > APPROACHING) score++
        if (p.hitMeWithinMs != null && p.hitMeWithinMs < RECENT_HIT_MS) score += 2
        return minOf(3, score)
    }

    fun approaching(p: PlayerSnapshot) = p.approachingSpeed > APPROACHING

    /**
     * "In combat" for the rules means fighting a player: KillAura on a player, a hit from a player
     * within [PLAYER_HIT_MS], or fighting with a non-friend player within [COMBAT_RANGE]. Killing
     * mobs is not combat here (it would make Safe mode leave over a zombie).
     */
    fun inPlayerCombat(targetIsPlayer: Boolean, playerHitAgoMs: Long?, fighting: Boolean, nearestEnemyPlayer: Double?): Boolean =
        targetIsPlayer || playerHitAgoMs?.let { it <= PLAYER_HIT_MS } == true ||
            fighting && nearestEnemyPlayer != null && nearestEnemyPlayer <= COMBAT_RANGE

    private const val PLAYER_HIT_MS = 5_000L
    private const val COMBAT_RANGE = 8.0
}
