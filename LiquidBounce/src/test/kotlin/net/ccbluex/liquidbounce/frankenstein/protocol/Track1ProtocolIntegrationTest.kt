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

import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolCompatSummary
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolEra
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ProtocolCardModel
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.utils.client.getVfpSettingsSnapshot
import net.ccbluex.liquidbounce.utils.client.isEqual1_8
import net.ccbluex.liquidbounce.utils.client.isNewerThanOrEquals1_16
import net.ccbluex.liquidbounce.utils.client.isNewerThanOrEquals1_21_5
import net.ccbluex.liquidbounce.utils.client.isNewerThanOrEquals1_21_6
import net.ccbluex.liquidbounce.utils.client.isNewerThanOrEquals1_21_9
import net.ccbluex.liquidbounce.utils.client.isOlderThanOrEqual1_8
import net.ccbluex.liquidbounce.utils.client.usesViaFabricPlus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Track1ProtocolIntegrationTest {

    @Test
    fun `native 26_2 fallback returns true for all isNewerThanOrEquals checks when ViaFabricPlus is absent`() {
        assertTrue(ProtocolEraClassifier.evaluateNewerOrEqual(viaFabricPlusLoaded = false) { false })
        assertFalse(ProtocolEraClassifier.evaluateNewerOrEqual(viaFabricPlusLoaded = true) { false })
        assertTrue(ProtocolEraClassifier.evaluateNewerOrEqual(viaFabricPlusLoaded = true) { true })
        assertFalse(ProtocolEraClassifier.evaluateOlderOrEqual(viaFabricPlusLoaded = false) { true })

        if (!usesViaFabricPlus) {
            assertTrue(isNewerThanOrEquals1_16, "isNewerThanOrEquals1_16 must be true on native 26.2 without VFP")
            assertTrue(isNewerThanOrEquals1_21_5, "isNewerThanOrEquals1_21_5 must be true on native 26.2 without VFP")
            assertTrue(isNewerThanOrEquals1_21_6, "isNewerThanOrEquals1_21_6 must be true on native 26.2 without VFP")
            assertTrue(isNewerThanOrEquals1_21_9, "isNewerThanOrEquals1_21_9 must be true on native 26.2 without VFP")
            assertFalse(isOlderThanOrEqual1_8)
            assertFalse(isEqual1_8)
        }
    }

    @Test
    fun `ProtocolEraClassifier accurately maps 26_2 through 1_7_10 and Bedrock`() {
        assertEquals(
            ProtocolEra.NATIVE_26_2,
            ProtocolEraClassifier.classify(protocolId = 776, versionName = "26.2", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.MODERN_1_21,
            ProtocolEraClassifier.classify(protocolId = 769, versionName = "1.21.4", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.POST_1_16,
            ProtocolEraClassifier.classify(protocolId = 765, versionName = "1.20.4", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.SWIM_1_13_TO_1_15,
            ProtocolEraClassifier.classify(protocolId = 578, versionName = "1.15.2", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.COMBAT_1_9_TO_1_12,
            ProtocolEraClassifier.classify(protocolId = 340, versionName = "1.12.2", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.LEGACY_1_8_OR_OLDER,
            ProtocolEraClassifier.classify(protocolId = 47, versionName = "1.8.9", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.LEGACY_1_8_OR_OLDER,
            ProtocolEraClassifier.classify(protocolId = 5, versionName = "1.7.10", isBedrock = false),
        )
        assertEquals(
            ProtocolEra.BEDROCK,
            ProtocolEraClassifier.classify(protocolId = 898, versionName = "Bedrock 1.21.130", isBedrock = true),
        )
        assertEquals(
            ProtocolEra.BEDROCK,
            ProtocolEraClassifier.classify(protocolId = 748, versionName = "Bedrock Edition", isBedrock = false),
        )
    }

    @Test
    fun `connection-first protocol resolution overrides global target and falls back cleanly on Auto Detect`() {
        val resolvedPinned = ProtocolEraClassifier.resolveConnectionFirst(
            connectionProtocol = "1.8.x",
            globalProtocol = "26.2",
            nativeFallback = "26.2",
            isUsable = { !it.startsWith("Auto Detect") },
        )
        assertEquals("1.8.x", resolvedPinned)

        val resolvedAutoDetectFallback = ProtocolEraClassifier.resolveConnectionFirst(
            connectionProtocol = "Auto Detect (1.7+ servers)",
            globalProtocol = "Auto Detect (1.7+ servers)",
            nativeFallback = "26.2",
            isUsable = { !it.startsWith("Auto Detect") },
        )
        assertEquals("26.2", resolvedAutoDetectFallback)

        val resolvedGlobalWhenDisconnected = ProtocolEraClassifier.resolveConnectionFirst(
            connectionProtocol = null,
            globalProtocol = "1.20.4",
            nativeFallback = "26.2",
            isUsable = { !it.startsWith("Auto Detect") },
        )
        assertEquals("1.20.4", resolvedGlobalWhenDisconnected)
    }

    @Test
    fun `ProtocolCompatEvaluator clamps chat, respects WARN_ONLY, blocks oversized slash commands, and ignores dot commands`() {
        val longMessage = "a".repeat(140)

        // CLAMP mode trims cleanly to 100 chars on 1.8.9
        val clamped = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = longMessage,
            maxChatLength = 100,
            guardEnabled = true,
            overflowMode = ChatOverflowMode.CLAMP,
        )
        assertIs<ChatGuardDecision.Clamped>(clamped)
        assertEquals(100, clamped.clampedMessage.length)
        assertEquals(40, clamped.trimmedChars)

        // WARN_ONLY warns without modifying message
        val warned = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = longMessage,
            maxChatLength = 100,
            guardEnabled = true,
            overflowMode = ChatOverflowMode.WARN_ONLY,
        )
        assertIs<ChatGuardDecision.WarnOnly>(warned)
        assertEquals(longMessage, warned.message)

        // Client dot-commands are NEVER clamped or blocked
        val dotCommand = "." + "x".repeat(200)
        val dotChat = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = dotCommand,
            maxChatLength = 100,
            guardEnabled = true,
            overflowMode = ChatOverflowMode.CLAMP,
        )
        assertIs<ChatGuardDecision.Allow>(dotChat)
        assertEquals(dotCommand, dotChat.message)

        // Oversized server /command is BLOCKED (never truncated mid-argument!)
        val longPay = "pay PlayerName " + "9".repeat(110)
        val blocked = ProtocolCompatEvaluator.evaluateOutgoingCommand(
            rawCommand = longPay,
            maxChatLength = 100,
            guardEnabled = true,
            guardServerCommands = true,
        )
        assertIs<ChatGuardDecision.Blocked>(blocked)
        assertTrue(blocked.reason.contains("/pay"))
        assertEquals(longPay.length + 1, blocked.originalLength)

        // Short server command fits cleanly
        val shortCmd = ProtocolCompatEvaluator.evaluateOutgoingCommand(
            rawCommand = "tp 0 64 0",
            maxChatLength = 100,
            guardEnabled = true,
            guardServerCommands = true,
        )
        assertIs<ChatGuardDecision.Allow>(shortCmd)
    }

    @Test
    fun `ProtocolCompatEvaluator avoids splitting UTF-16 surrogate pairs, counts WorldEdit double-slash accurately, and never bypasses server commands via client prefix`() {
        // Emoji U+1F600 is 2 UTF-16 code units: high surrogate at index 9, low at index 10
        val emoji = "\uD83D\uDE00"
        val boundaryMsg = "123456789" + emoji + "z"
        val clampedSurrogate = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = boundaryMsg,
            maxChatLength = 10,
            guardEnabled = true,
            overflowMode = ChatOverflowMode.CLAMP,
        )
        assertIs<ChatGuardDecision.Clamped>(clampedSurrogate)
        assertEquals("123456789", clampedSurrogate.clampedMessage)
        assertFalse(Character.isHighSurrogate(clampedSurrogate.clampedMessage.last()))
        assertEquals(3, clampedSurrogate.trimmedChars)

        // If dropping trailing high surrogate leaves empty string, block cleanly instead of sending empty/broken text
        val singleCharLimit = ProtocolCompatEvaluator.evaluateOutgoingChat(
            message = emoji,
            maxChatLength = 1,
            guardEnabled = true,
            overflowMode = ChatOverflowMode.CLAMP,
        )
        assertIs<ChatGuardDecision.Blocked>(singleCharLimit)

        // WorldEdit //set arrives in sendCommand as "/set ..." -> wire length is rawCommand.length + 1
        val worldEditExact100 = "/set " + "a".repeat(94) // 99 + 1 leading '/' = 100
        assertIs<ChatGuardDecision.Allow>(
            ProtocolCompatEvaluator.evaluateOutgoingCommand(
                rawCommand = worldEditExact100,
                maxChatLength = 100,
                guardEnabled = true,
                guardServerCommands = true,
            )
        )
        val worldEditOverflow101 = "/set " + "a".repeat(95) // 100 + 1 leading '/' = 101 > 100
        val blockedWorldEdit = ProtocolCompatEvaluator.evaluateOutgoingCommand(
            rawCommand = worldEditOverflow101,
            maxChatLength = 100,
            guardEnabled = true,
            guardServerCommands = true,
        )
        assertIs<ChatGuardDecision.Blocked>(blockedWorldEdit)
        assertEquals(101, blockedWorldEdit.originalLength)
        assertTrue(blockedWorldEdit.reason.contains("//set"))

        // Server commands starting with the client command prefix (e.g. "/.pay ..." or "//set" with "/" prefix)
        // must NEVER bypass command length guarding
        val dotPrefixedServerCmd = ".pay player " + "9".repeat(100)
        val blockedDotServerCmd = ProtocolCompatEvaluator.evaluateOutgoingCommand(
            rawCommand = dotPrefixedServerCmd,
            maxChatLength = 100,
            guardEnabled = true,
            guardServerCommands = true,
            clientCommandPrefix = ".",
        )
        assertIs<ChatGuardDecision.Blocked>(blockedDotServerCmd)
    }

    @Test
    fun `getVfpSettingsSnapshot returns standalone DTO without loading VfpSettingsBridge when VFP is absent`() {
        val snapshot = getVfpSettingsSnapshot()
        if (!usesViaFabricPlus) {
            assertFalse(snapshot.available)
            assertNull(snapshot.version)
            assertNull(snapshot.implVersion)
            assertTrue(snapshot.groups.isEmpty())
        }
    }

    @Test
    fun `ProtocolCompatReport builds accurate summary and join notification message`() {
        val report = ProtocolCompatReport(
            protocolName = "1.8.9",
            isTranslated = true,
            maxChatLength = 100,
            unsupportedItems = listOf(
                ProtocolCompatFinding("ITEM", "hotbar:1", "Mace", "Downgraded"),
                ProtocolCompatFinding("ITEM", "hotbar:2", "Wind Charge", "Downgraded"),
            ),
            unsupportedEnchants = listOf(
                ProtocolCompatFinding("ENCHANT", "hotbar:1", "minecraft:wind_burst", "Missing"),
            ),
            unsupportedEffects = listOf(
                ProtocolCompatFinding("EFFECT", "active", "minecraft:trial_omen", "Missing"),
            ),
            lastClampedChatCount = 2L,
            lastBlockedCommandCount = 1L,
            capturedAtMs = 1234L,
        )

        val summary = report.toSummary()
        assertEquals(2, summary.unsupportedItems)
        assertEquals(1, summary.unsupportedEnchants)
        assertEquals(1, summary.unsupportedEffects)
        assertEquals(2L, summary.clampedChatCount)
        assertEquals(1L, summary.blockedCommandCount)

        val joinMsg = ProtocolCompatEvaluator.buildJoinSummaryMessage(report)
        assertEquals("1.8.9: 2 unsupported items, 1 enchant, 1 effect", joinMsg)

        val nativeReport = ProtocolCompatReport(protocolName = "26.2", isTranslated = false)
        assertNull(ProtocolCompatEvaluator.buildJoinSummaryMessage(nativeReport))
    }

    @Test
    @Suppress("LongMethod")
    fun `NativeSimulationGate and TungstenEngine yield rules respond accurately to protocol physics divergence`() {
        // NativeSimulationGate pure check: stays native when protocolPhysicsDivergent = false
        assertFalse(
            NativeSimulationGate.hasLocalPhysicsMutator(
                abilitiesFlying = false,
                activeModuleNames = emptySet(),
                avoidHazardsShapeMode = false,
                antiVoidGhostBlockMode = false,
                protocolPhysicsDivergent = false,
            )
        )
        // Forces JVM fallback when protocolPhysicsDivergent = true
        assertTrue(
            NativeSimulationGate.hasLocalPhysicsMutator(
                abilitiesFlying = false,
                activeModuleNames = emptySet(),
                avoidHazardsShapeMode = false,
                antiVoidGhostBlockMode = false,
                protocolPhysicsDivergent = true,
            )
        )

        val snapNative = ProtocolSessionSnapshot(
            viaFabricPlusLoaded = true,
            activeVersionName = "26.2",
            activeProtocolId = 776,
            isTranslated = false,
            isBedrock = false,
            era = ProtocolEra.NATIVE_26_2,
        )
        val snap1204 = ProtocolSessionSnapshot(
            viaFabricPlusLoaded = true,
            activeVersionName = "1.20.4",
            activeProtocolId = 765,
            isTranslated = true,
            isBedrock = false,
            era = ProtocolEra.POST_1_16,
        )
        val snap1122 = ProtocolSessionSnapshot(
            viaFabricPlusLoaded = true,
            activeVersionName = "1.12.2",
            activeProtocolId = 340,
            isTranslated = true,
            isBedrock = false,
            era = ProtocolEra.COMBAT_1_9_TO_1_12,
        )
        val snapBedrock = ProtocolSessionSnapshot(
            viaFabricPlusLoaded = true,
            activeVersionName = "Bedrock 1.21.130",
            activeProtocolId = 898,
            isTranslated = true,
            isBedrock = true,
            era = ProtocolEra.BEDROCK,
        )

        val dNative = ProtocolAdaptationPolicy.evaluate(snapNative, adapterEnabled = true, guardTungstenPhysics = true, opSecProtocolAwareness = true)
        assertFalse(dNative.forceJvmPhysics)
        assertFalse(dNative.yieldTungstenGround)
        assertFalse(dNative.suppressLegacyOpSecWarnings)
        assertEquals("Metal/SIMD", dNative.physicsModeLabel)
        assertNull(dNative.sessionToast)

        // 1.20.4 (< 1.21.2, >= 1.13): JVM sim forced, Tungsten ground stays active!
        val d1204 = ProtocolAdaptationPolicy.evaluate(snap1204, adapterEnabled = true, guardTungstenPhysics = true, opSecProtocolAwareness = true)
        assertTrue(d1204.forceJvmPhysics)
        assertFalse(d1204.yieldTungstenGround)
        assertTrue(d1204.suppressLegacyOpSecWarnings)
        assertEquals("JVM Sim", d1204.physicsModeLabel)
        assertFalse(TungstenEngine.shouldYieldGroundForProtocol(guardEnabled = true, caps = d1204.physicsCaps))

        // 1.12.2 (<= 1.12.2): BOTH JVM sim AND Tungsten Baritone yield!
        val d1122 = ProtocolAdaptationPolicy.evaluate(snap1122, adapterEnabled = true, guardTungstenPhysics = true, opSecProtocolAwareness = true)
        assertTrue(d1122.forceJvmPhysics)
        assertTrue(d1122.yieldTungstenGround)
        assertEquals("Baritone Yield / JVM Sim", d1122.physicsModeLabel)
        assertTrue(TungstenEngine.shouldYieldGroundForProtocol(guardEnabled = true, caps = d1122.physicsCaps))

        // Bedrock: BOTH JVM sim AND Tungsten Baritone yield + conservative AntiCheat interaction ordering!
        val dBedrock = ProtocolAdaptationPolicy.evaluate(snapBedrock, adapterEnabled = true, guardTungstenPhysics = true, opSecProtocolAwareness = true)
        assertTrue(dBedrock.forceJvmPhysics)
        assertTrue(dBedrock.yieldTungstenGround)
        assertTrue(dBedrock.suppressLegacyOpSecWarnings)
        assertTrue(TungstenEngine.shouldYieldGroundForProtocol(guardEnabled = true, caps = dBedrock.physicsCaps))
        assertTrue(ProtocolAdaptationPolicy.shouldUseConservativeInteractionOrder(snapBedrock, syncAntiCheatHygiene = true))
        assertNotNull(dBedrock.sessionToast)
    }

    @Test
    fun `CompanionModIntegrations recognizes ViaFabricPlus settings and protocol screens`() {
        assertTrue(
            CompanionModIntegrations.isViaFabricPlusSettingsScreenClassName(
                "com.viaversion.viafabricplus.screen.impl.SettingsScreen"
            )
        )
        assertTrue(
            CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(
                "com.viaversion.viafabricplus.screen.impl.ProtocolSelectionScreen"
            )
        )
        assertFalse(
            CompanionModIntegrations.isViaFabricPlusSettingsScreenClassName(
                "net.minecraft.client.gui.screens.TitleScreen"
            )
        )
    }

    @Test
    fun `ProtocolHudComponent model formats protocol, compat, and credential-free proxy status`() {
        assertEquals(HudDefaults.PROTOCOL_DIAGNOSTICS, HudDefaults.all[HudDefaults.PROTOCOL_DIAGNOSTICS.name])
        assertFalse(HudDefaults.PROTOCOL_DIAGNOSTICS.enabled)

        val proto = ProtocolSessionSnapshot(
            viaFabricPlusLoaded = true,
            nativeVersionName = "26.2",
            activeVersionName = "1.8.9",
            activeProtocolId = 47,
            isTranslated = true,
            isBedrock = false,
            isPerServerPinned = true,
            era = ProtocolEra.LEGACY_1_8_OR_OLDER,
            maxChatLength = 100,
            compat = ProtocolCompatSummary(unsupportedItems = 2, unsupportedEnchants = 1),
        )
        val (badge, badgeColor) = ProtocolCardModel.protocolBadge(proto)
        assertEquals("26.2 → 1.8.9", badge)
        assertEquals(HudCard.INFO, badgeColor)

        val (chatText, chatColor) = ProtocolCardModel.chatLimitLine(proto)
        assertEquals("100ch · Pinned", chatText)
        assertEquals(HudCard.WARN, chatColor)

        val compatLine = ProtocolCardModel.compatWarningsLine(proto.compat)
        assertNotNull(compatLine)
        assertEquals("2 items · 1 enchant", compatLine.first)

        val proxyActive = ProtocolCardModel.proxyLine(
            ProxySessionSnapshot(
                active = true,
                type = "SOCKS5",
                host = "127.0.0.1",
                port = 1080,
                remoteDns = true,
                country = "DE",
            )
        )
        assertNotNull(proxyActive)
        assertEquals("SOCKS5 · DE · Remote DNS", proxyActive.first)

        val proxyBypass = ProtocolCardModel.proxyLine(
            ProxySessionSnapshot(
                active = false,
                bypassed = true,
                bypassReason = "Bedrock UDP",
            )
        )
        assertNotNull(proxyBypass)
        assertEquals("Bypassed (Bedrock UDP)", proxyBypass.first)
        assertEquals(HudCard.WARN, proxyBypass.second)
    }
}
