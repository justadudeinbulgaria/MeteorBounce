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

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.ProtocolVersionChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolAdaptationDecision
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolAdaptationPolicy
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolPhysicsCaps
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.activeProtocolSnapshot as resolveClientProtocolSnapshot

/**
 * Passive cross-version protocol awareness & safety adapter feeding live ViaFabricPlus protocol
 * state into `NativeSimulationGate`, `TungstenEngine`, `AntiCheatPacketHygiene`, `ServerObserver`,
 * OpSec, HUD, REST, and MCP.
 */
object ModuleProtocolAutoAdapter : ClientModule("ProtocolAutoAdapter", ModuleCategories.MISC, state = true) {

    val syncAntiCheatHygiene by boolean("SyncAntiCheatHygiene", true)
    val guardTungstenPhysics by boolean("GuardTungstenPhysics", true)
    val opSecProtocolAwareness by boolean("OpSecProtocolAwareness", true)
    val notifyOnSessionProtocol by boolean("NotifyOnSessionProtocol", true)

    @Volatile
    private var sessionToastSent = false

    override val tag: String?
        get() = activeProtocolSnapshot().takeIf { it.isTranslated || it.isBedrock }?.activeVersionName

    fun activeProtocolSnapshot(): ProtocolSessionSnapshot = runCatching {
        resolveClientProtocolSnapshot(compat = ModuleProtocolCompatGuard.currentSummary())
    }.getOrDefault(ProtocolSessionSnapshot())

    fun physicsCaps(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): ProtocolPhysicsCaps =
        ProtocolPhysicsCaps.from(snapshot)

    fun currentDecision(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): ProtocolAdaptationDecision =
        ProtocolAdaptationPolicy.evaluate(
            snapshot = snapshot,
            adapterEnabled = enabled,
            guardTungstenPhysics = guardTungstenPhysics,
            opSecProtocolAwareness = opSecProtocolAwareness,
        )

    fun shouldForceJvmPhysics(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): Boolean =
        currentDecision(snapshot).forceJvmPhysics

    fun shouldYieldTungstenGround(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): Boolean =
        currentDecision(snapshot).yieldTungstenGround

    fun shouldSuppressLegacyOpSecWarnings(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): Boolean =
        currentDecision(snapshot).suppressLegacyOpSecWarnings

    fun shouldUseConservativeInteractionOrder(snapshot: ProtocolSessionSnapshot = activeProtocolSnapshot()): Boolean =
        enabled && ProtocolAdaptationPolicy.shouldUseConservativeInteractionOrder(snapshot, syncAntiCheatHygiene)

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        sessionToastSent = false
        runCatching { ServerObserver.refreshServerContext() }
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        sessionToastSent = false
        runCatching { ServerObserver.refreshServerContext() }
    }

    @Suppress("unused")
    private val protocolChangeHandler = handler<ProtocolVersionChangeEvent> {
        runCatching { ServerObserver.refreshServerContext() }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (sessionToastSent || !notifyOnSessionProtocol || !inGame) return@handler
        sessionToastSent = true
        val decision = currentDecision()
        val toast = decision.sessionToast ?: return@handler
        runCatching {
            notification("Protocol Adapter", toast, NotificationEvent.Severity.INFO)
        }
    }
}
