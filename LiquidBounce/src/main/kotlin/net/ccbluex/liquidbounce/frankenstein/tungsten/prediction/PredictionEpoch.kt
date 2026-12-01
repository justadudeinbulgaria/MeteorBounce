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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldEntityRemoveEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.tungsten.AttachedRockets
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Epoch and generation counters behind [PredictionEpoch] (spec §5.3). Generation values come from one monotonic
 * counter, so a value never repeats: forgetting an entity's entry (cap or world change) reads as "changed".
 */
internal class EpochState : EpochView {
    private val epochCounter = AtomicLong(0L)
    private val global = AtomicLong(0L)
    private val genCounter = AtomicLong(0L)
    @Volatile private var localGen = 0L
    private val entityGen = ConcurrentHashMap<Int, Long>()

    @Volatile var lastGameTime: Long = 0L
        private set

    override val epoch: Long get() = epochCounter.get()
    override val globalGeneration: Long get() = global.get()

    fun bumpTick(gameTime: Long): Long {
        lastGameTime = gameTime
        return epochCounter.incrementAndGet()
    }

    fun bumpGlobal() {
        global.incrementAndGet()
        entityGen.clear()
    }

    override fun subjectGeneration(s: Subject): Long = when (s) {
        Subject.Local -> localGen
        is Subject.Entity -> entityGen[s.id] ?: 0L
    }

    fun bumpSubject(s: Subject) {
        val next = genCounter.incrementAndGet()
        when (s) {
            Subject.Local -> localGen = next
            is Subject.Entity -> {
                if (entityGen.size >= MAX_TRACKED_GENERATIONS) entityGen.clear()
                entityGen[s.id] = next
            }
        }
    }

    /** `ClientboundSetEntityMotionPacket`: the local player's own velocity bumps [Subject.Local] only. */
    fun onVelocityPacket(entityId: Int, localId: Int) =
        bumpSubject(if (entityId == localId) Subject.Local else Subject.Entity(entityId))

    companion object {
        const val MAX_TRACKED_GENERATIONS = 8192
    }
}

/** Monotonic prediction epoch (one per client tick) plus invalidation generations. */
internal object PredictionEpoch : EventListener, EpochView {

    /** Before [net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync]'s scene upload (+30). */
    val EPOCH_PRIORITY: Short = (EventPriorityConvention.FIRST_PRIORITY + 40).toShort()

    private val state = EpochState()

    override val epoch: Long get() = state.epoch
    override val globalGeneration: Long get() = state.globalGeneration
    val lastGameTime: Long get() = state.lastGameTime

    override fun subjectGeneration(s: Subject): Long = state.subjectGeneration(s)
    fun bumpSubject(s: Subject) = state.bumpSubject(s)

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = EPOCH_PRIORITY) {
        val e = state.bumpTick(mc.level?.gameTime ?: 0L)
        // Before the epoch's local start is captured: observed snapshots carry attached rocket boosts.
        AttachedRockets.refresh(mc.level)
        PredictionInputTracker.beginEpoch(e)
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> { state.bumpGlobal() }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> { state.bumpGlobal() }

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { state.bumpGlobal() }

    @Suppress("unused")
    private val removeHandler = handler<WorldEntityRemoveEvent> { state.bumpSubject(Subject.Entity(it.entity.id)) }

    /** Packets arrive on the network thread; generation bumps are marshalled to the game thread. */
    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.INCOMING) return@handler
        when (val packet = event.packet) {
            is ClientboundPlayerPositionPacket, is ClientboundExplodePacket ->
                mc.execute { state.bumpSubject(Subject.Local) }
            is ClientboundSetEntityMotionPacket -> {
                val id = packet.id
                mc.execute { state.onVelocityPacket(id, mc.player?.id ?: Int.MIN_VALUE) }
            }
            else -> Unit
        }
    }
}
