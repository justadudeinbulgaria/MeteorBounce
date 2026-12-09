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

package net.ccbluex.liquidbounce.frankenstein.protocol

import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolEra
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot

/**
 * Pure Kotlin capability matrix describing where the active server's movement physics diverges
 * from MeteorBounce's native MC 26.2 WorldScene / SIMD kernel.
 */
data class ProtocolPhysicsCaps(
    val supportsModernSwim: Boolean = true,
    val supportsCrawlPose: Boolean = true,
    val supportsSlimeSneakNoFallDamage: Boolean = true,
    val isBedrock: Boolean = false,
    val forceJvmSimulation: Boolean = false,
    val yieldGroundToBaritone: Boolean = false,
) {
    companion object {
        fun from(snapshot: ProtocolSessionSnapshot): ProtocolPhysicsCaps {
            val bedrock = snapshot.isBedrock || snapshot.era == ProtocolEra.BEDROCK
            val pre113 = !bedrock && snapshot.activeProtocolId < ProtocolEraClassifier.PROTOCOL_1_13
            val pre114 = !bedrock && snapshot.activeProtocolId < ProtocolEraClassifier.PROTOCOL_1_14
            val pre1212 = !bedrock && snapshot.activeProtocolId < ProtocolEraClassifier.PROTOCOL_1_21_2
            return ProtocolPhysicsCaps(
                supportsModernSwim = !bedrock && !pre113,
                supportsCrawlPose = !bedrock && !pre114,
                supportsSlimeSneakNoFallDamage = !bedrock && !pre1212,
                isBedrock = bedrock,
                forceJvmSimulation = bedrock || pre1212,
                yieldGroundToBaritone = bedrock || pre113,
            )
        }
    }
}

/**
 * Computed adaptation decision for Tungsten, NativeSimulationGate, OpSec, and session UI notices.
 */
data class ProtocolAdaptationDecision(
    val physicsCaps: ProtocolPhysicsCaps,
    val forceJvmPhysics: Boolean,
    val yieldTungstenGround: Boolean,
    val suppressLegacyOpSecWarnings: Boolean,
    val physicsModeLabel: String,
    val sessionToast: String?,
)

/**
 * Pure, headless-testable adaptation policy driving `ModuleProtocolAutoAdapter`,
 * `NativeSimulationGate`, `TungstenEngine`, `AntiCheatPacketHygiene`, and `ProtocolHudComponent`.
 */
object ProtocolAdaptationPolicy {

    fun evaluate(
        snapshot: ProtocolSessionSnapshot,
        adapterEnabled: Boolean,
        guardTungstenPhysics: Boolean,
        opSecProtocolAwareness: Boolean,
    ): ProtocolAdaptationDecision {
        val caps = ProtocolPhysicsCaps.from(snapshot)
        val forceJvm = adapterEnabled && guardTungstenPhysics && caps.forceJvmSimulation
        val yieldGround = adapterEnabled && guardTungstenPhysics && caps.yieldGroundToBaritone
        val suppressLegacyOpSec = adapterEnabled &&
            opSecProtocolAwareness &&
            (snapshot.isBedrock ||
                (snapshot.isTranslated && snapshot.activeProtocolId < ProtocolEraClassifier.PROTOCOL_1_20_5))

        val modeLabel = when {
            yieldGround -> "Baritone Yield / JVM Sim"
            forceJvm -> "JVM Sim"
            else -> "Metal/SIMD"
        }

        val toast = if (snapshot.isTranslated || snapshot.isBedrock) {
            "Protocol: ${snapshot.nativeVersionName} → ${snapshot.activeVersionName} " +
                "(${snapshot.era.displayName} · $modeLabel)"
        } else {
            null
        }

        return ProtocolAdaptationDecision(
            physicsCaps = caps,
            forceJvmPhysics = forceJvm,
            yieldTungstenGround = yieldGround,
            suppressLegacyOpSecWarnings = suppressLegacyOpSec,
            physicsModeLabel = modeLabel,
            sessionToast = toast,
        )
    }

    /**
     * Returns true when `AntiCheatPacketHygiene` should use conservative (non-1.9-prepended)
     * interaction ordering, covering both legacy `<= 1.8` servers and Bedrock sessions.
     */
    fun shouldUseConservativeInteractionOrder(
        snapshot: ProtocolSessionSnapshot,
        syncAntiCheatHygiene: Boolean,
    ): Boolean = syncAntiCheatHygiene &&
        (snapshot.isBedrock || snapshot.era == ProtocolEra.LEGACY_1_8_OR_OLDER)
}
