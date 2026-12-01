/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
package net.ccbluex.liquidbounce.frankenstein.thunder

import net.minecraft.core.BlockPos
import java.util.concurrent.ConcurrentHashMap

/**
 * Crystal state & attack tracking ported from ThunderHack-Recode's CrystalManager.
 *
 * Prevents crystal attack packet flooding on dead/already-detonated crystals and tracks awaiting placement positions.
 */
object ThunderCrystalTracker {

    private val deadCrystals = ConcurrentHashMap<Int, Long>()
    private val attackedCrystals = ConcurrentHashMap<Int, Long>()
    private val awaitingPositions = ConcurrentHashMap<BlockPos, Long>()

    fun onAttack(crystalId: Int) {
        val now = System.currentTimeMillis()
        deadCrystals[crystalId] = now
        attackedCrystals[crystalId] = now
    }

    fun isDead(crystalId: Int, pingMs: Long = 100L): Boolean {
        val deathTime = deadCrystals[crystalId] ?: return false
        return System.currentTimeMillis() - deathTime < (pingMs * 2).coerceAtLeast(200L)
    }

    fun addAwaitingPos(pos: BlockPos) {
        awaitingPositions[pos] = System.currentTimeMillis()
    }

    fun confirmSpawn(pos: BlockPos) {
        awaitingPositions.remove(pos)
    }

    fun isPositionBlocked(pos: BlockPos, timeoutMs: Long = 300L): Boolean {
        val time = awaitingPositions[pos] ?: return false
        return System.currentTimeMillis() - time < timeoutMs
    }

    fun prune(pingMs: Long = 100L) {
        val now = System.currentTimeMillis()
        val limit = (pingMs * 2).coerceAtLeast(300L)
        deadCrystals.entries.removeIf { now - it.value > limit }
        attackedCrystals.entries.removeIf { now - it.value > limit }
        awaitingPositions.entries.removeIf { now - it.value > limit }
    }

    fun reset() {
        deadCrystals.clear()
        attackedCrystals.clear()
        awaitingPositions.clear()
    }
}
