/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object ModuleFastLatency : ClientModule("FastLatency", ModuleCategories.MISC), ThunderModule {

    private val delay by int("Delay", 100, 50..1000, "ms")
    private val timeoutMs by int("Timeout", 2500, 500..5000, "ms")

    private val pendingTransactions = ConcurrentHashMap<Int, Long>()
    private val transactionCounter = AtomicInteger(13370)
    private var lastSendTime: Long = 0L

    @Volatile
    var resolvedPing: Int = 50
        private set

    override fun onEnabled() {
        pendingTransactions.clear()
        lastSendTime = 0L
    }

    override fun onDisabled() {
        pendingTransactions.clear()
        lastSendTime = 0L
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val connection = mc.connection ?: return@handler
        val now = System.currentTimeMillis()

        // Prune timed-out requests
        val timeoutThreshold = now - timeoutMs
        pendingTransactions.entries.removeIf { (_, sentAt) ->
            if (sentAt < timeoutThreshold) {
                // If timed out, fall back to vanilla tablist ping
                val tabPing = mc.player?.uuid?.let { connection.getPlayerInfo(it)?.latency } ?: -1
                if (tabPing > 0) {
                    resolvedPing = tabPing
                }
                true
            } else {
                false
            }
        }

        // Only send if interval elapsed and not overloaded with unacknowledged requests
        if (now - lastSendTime >= delay && pendingTransactions.size < 3) {
            val txId = transactionCounter.getAndIncrement()
            pendingTransactions[txId] = now
            lastSendTime = now
            connection.send(ServerboundCommandSuggestionPacket(txId, "w "))
        }
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val packet = event.packet
        if (packet is ClientboundCommandSuggestionsPacket) {
            val sentTime = pendingTransactions.remove(packet.id()) ?: return@handler
            val now = System.currentTimeMillis()
            val sample = (now - sentTime).toInt()
            if (sample in 0..2000) {
                // Exponential moving average for smooth ping
                resolvedPing = if (resolvedPing <= 0) sample else ((resolvedPing * 0.7) + (sample * 0.3)).toInt()
            }
        }
    }
}
