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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import java.util.concurrent.ConcurrentHashMap

/**
 * The last legacy-adapter answer per route (`game.local.PRE_TICK`, `offThread.local.FINAL_INPUT`, `game.entity`,
 * ...), read by the live suite through `GET /tungsten/prediction/debug` to see which source answered KillAura's
 * reach query and CrystalAura's off-thread reads. Any thread.
 */
internal class LegacyQueryLog {
    /**
     * [source] is the [TrajectorySource] name, or `JVM` for an off-thread read the snapshot could not serve (today's
     * JVM simulation); [fromSnapshot] marks an off-thread read served from the published snapshot.
     */
    data class Entry(
        val source: String,
        val fromSnapshot: Boolean,
        val fallbackReason: String?,
        val epoch: Long,
        val count: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun record(subject: Subject, phase: PredictionPhase, gameThread: Boolean, answer: Trajectory?, epoch: Long) {
        val thread = if (gameThread) "game" else "offThread"
        val route = when (subject) {
            Subject.Local -> "$thread.local.$phase"
            is Subject.Entity -> "$thread.entity"
        }
        entries.compute(route) { _, old ->
            Entry(
                answer?.source?.name ?: JVM, !gameThread && answer != null, answer?.fallbackReason, epoch,
                (old?.count ?: 0L) + 1L,
            )
        }
    }

    fun view(): Map<String, Entry> = entries.toSortedMap()

    companion object {
        private const val JVM = "JVM"

        /** The log of the running client's adapters. */
        val GAME = LegacyQueryLog()
    }
}
