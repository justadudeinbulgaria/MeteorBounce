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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AntiCheatScorerTest {

    private fun pings(ids: List<Int>, intervalMs: Long = 50L, startMs: Long = 1_000L): List<PingSample> =
        ids.mapIndexed { index, id -> PingSample(id = id, timestampMs = startMs + index * intervalMs) }

    private fun score(signals: AntiCheatSignals): AntiCheatReport = AntiCheatScorer.score(signals)

    // --- GrimAC ---

    @Test
    fun `detects GrimAC from negative-1 pings near zero at 20Hz`() {
        val report = score(
            AntiCheatSignals(
                serverBrand = "Paper",
                pingHistory = pings(listOf(0, -1, -2, -3, -4, -5), intervalMs = 50L),
                connectedDurationMs = 2_000L,
                nowMs = 5_000L
            )
        )
        assertEquals(AntiCheatProfile.GRIM_AC, report.detectedProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, report.activeProfile)
        assertTrue(report.confidence in 70..100)
        assertEquals(6, report.pingCount)
        assertEquals(20.0, report.pingRateHz, 0.01)
        assertTrue(report.evidence.any { it.source == EvidenceSource.PING_PATTERN })

        val grim36Hz = score(
            AntiCheatSignals(
                serverBrand = "Paper",
                pingHistory = pings(listOf(0, -1, -2, -3, -4, -5), intervalMs = 27L),
                connectedDurationMs = 2_000L,
                nowMs = 5_000L
            )
        )
        assertEquals(AntiCheatProfile.GRIM_AC, grim36Hz.detectedProfile)
        assertTrue(grim36Hz.confidence >= 80, "Expected >= 80% for 37Hz GrimAC 2.3.75 cadence, got ${grim36Hz.confidence}")
    }

    @Test
    fun `detects GrimAC from negative short wrap-around including index 0 to 1 and zero reset`() {
        val midWrap = score(AntiCheatSignals(pingHistory = pings(listOf(-32766, -32767, -32768, 32767, 32766))))
        val zeroWrap = score(AntiCheatSignals(pingHistory = pings(listOf(-32766, -32767, -32768, 0, -1, -2))))
        val indexZeroMax = score(AntiCheatSignals(pingHistory = pings(listOf(-32768, 32767, 32766, 32765, 32764))))
        val indexZeroReset = score(AntiCheatSignals(pingHistory = pings(listOf(-32768, 0, -1, -2, -3))))

        for (report in listOf(midWrap, zeroWrap, indexZeroMax, indexZeroReset)) {
            assertEquals(AntiCheatProfile.GRIM_AC, report.detectedProfile)
            assertTrue(report.confidence >= 70)
        }
    }

    @Test
    fun `non-short-min large jump does not falsely match GrimAC and handles Int overflow safely`() {
        val polarJump = score(AntiCheatSignals(pingHistory = pings(listOf(-10000, 22768, 22767, 22766, 22765))))
        assertEquals(AntiCheatProfile.POLAR, polarJump.detectedProfile)

        val extremeDiff = score(
            AntiCheatSignals(
                pingHistory = pings(
                    listOf(Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE - 1, Int.MAX_VALUE - 2, Int.MAX_VALUE - 3)
                )
            )
        )
        assertNotEquals(AntiCheatProfile.GRIM_AC, extremeDiff.detectedProfile)
        assertEquals(AntiCheatProfile.POLAR, extremeDiff.detectedProfile)
    }

    @Test
    fun `retains GrimAC in long sessions and skips leading noisy login pings without false Intave`() {
        val longSession = score(
            AntiCheatSignals(
                initialPings = pings(listOf(0, -1, -2, -3, -4, -5), startMs = 1_000L),
                pingHistory = pings(listOf(-12000, -12001, -12002, -12003, -12004), startMs = 600_000L),
                connectedDurationMs = 600_000L
            )
        )
        assertEquals(AntiCheatProfile.GRIM_AC, longSession.detectedProfile)

        val noisyLogin = score(AntiCheatSignals(pingHistory = pings(listOf(12345, 0, -1, -2, -3, -4, -5, -6))))
        assertEquals(AntiCheatProfile.GRIM_AC, noisyLogin.detectedProfile)

        val noisyThenDeepNeg = score(
            AntiCheatSignals(
                initialPings = pings(listOf(1, 9, 2, 8, 3, 7), startMs = 1_000L),
                pingHistory = pings(listOf(-12000, -12001, -12002, -12003, -12004), startMs = 600_000L)
            )
        )
        assertNotEquals(AntiCheatProfile.INTAVE, noisyThenDeepNeg.detectedProfile)

        val noisyThenVulcan = score(
            AntiCheatSignals(
                initialPings = pings(listOf(1, 9, 2, 8, 3, 7), startMs = 1_000L),
                pingHistory = pings(listOf(-23770, -23769, -23768, -23767, -23766), startMs = 60_000L)
            )
        )
        assertEquals(AntiCheatProfile.VULCAN, noisyThenVulcan.detectedProfile)
    }

    @Test
    fun `detects GrimAC from channel, command tree, plugin list, setback resync, and chat`() {
        assertEquals(AntiCheatProfile.GRIM_AC, score(AntiCheatSignals(payloadChannels = setOf("grimac:register"))).detectedProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, score(AntiCheatSignals(commandRoots = setOf("grim", "help"))).detectedProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, score(AntiCheatSignals(plugins = setOf("GrimAC", "ViaVersion"))).detectedProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, score(AntiCheatSignals(chatHints = listOf("[Grim] Player failed Simulation"))).detectedProfile)

        val setbackReport = score(
            AntiCheatSignals(
                setbackHints = listOf(SetbackHint(10_000L, hadRecentBlockResync = true, hadPingTransactions = true))
            )
        )
        assertEquals(AntiCheatProfile.GRIM_AC, setbackReport.detectedProfile)
        assertTrue(setbackReport.evidence.any { it.source == EvidenceSource.SETBACK })
    }

    // --- NoCheatPlus / UpdatedNCP & Zero-Ping Servers ---

    @Test
    fun `detects NCP on zero-ping servers with command or setback and never stays UNKNOWN on Paper`() {
        val cmdReport = score(
            AntiCheatSignals(serverBrand = "Paper", commandRoots = setOf("ncp", "spawn"), connectedDurationMs = 8_000L)
        )
        assertEquals(AntiCheatProfile.NCP, cmdReport.detectedProfile)
        assertTrue(cmdReport.confidence >= 80)
        assertTrue(cmdReport.evidence.any { it.source == EvidenceSource.NO_PING })

        val setbackReport = score(
            AntiCheatSignals(
                serverBrand = "Spigot",
                connectedDurationMs = 9_000L,
                setbackHints = listOf(SetbackHint(8_500L, hadRecentBlockResync = false, hadPingTransactions = false))
            )
        )
        assertEquals(AntiCheatProfile.NCP, setbackReport.detectedProfile)
        assertTrue(setbackReport.confidence >= 60)

        val barePaper = score(AntiCheatSignals(serverBrand = "Paper", connectedDurationMs = 10_000L))
        assertEquals(AntiCheatProfile.VANILLA, barePaper.detectedProfile)
        assertTrue(barePaper.confidence in 1..40)
    }

    @Test
    fun `detects NCP from plugin, channel, chat, and themis command, and honors explicit noPing false`() {
        assertEquals(AntiCheatProfile.NCP, score(AntiCheatSignals(plugins = setOf("NoCheatPlus"))).detectedProfile)
        assertEquals(AntiCheatProfile.NCP, score(AntiCheatSignals(payloadChannels = setOf("ncp:info"))).detectedProfile)
        assertEquals(AntiCheatProfile.NCP, score(AntiCheatSignals(chatHints = listOf("[NCP] failed fly"))).detectedProfile)
        assertEquals(AntiCheatProfile.NCP, score(AntiCheatSignals(commandRoots = setOf("themis"))).detectedProfile)

        val suppressedNoPing = score(
            AntiCheatSignals(serverBrand = "Paper", connectedDurationMs = 15_000L, noPingTransactionsAfterGrace = false)
        )
        assertEquals(AntiCheatProfile.UNKNOWN, suppressedNoPing.detectedProfile)
        assertFalse(suppressedNoPing.evidence.any { it.source == EvidenceSource.NO_PING })
    }

    // --- Anarchy Strict ---

    @Test
    fun `detects Anarchy Strict on known anarchy hosts with zero pings after grace`() {
        for (host in listOf("2b2t.org", "2b2t.org.ru", "6b6t.org", "8b8t.me", "9b9t.com", "constantiam.net", "5b5t.org", "0b0t.org")) {
            val report = score(
                AntiCheatSignals(serverAddress = "$host:25565", serverBrand = "Folia", connectedDurationMs = 10_000L)
            )
            assertEquals(AntiCheatProfile.ANARCHY_STRICT, report.detectedProfile, "Failed for $host")
            assertTrue(report.confidence >= 30)
        }
    }

    @Test
    fun `detects Anarchy Strict hybrid on hardcoded and custom hosts with monotonic confidence`() {
        val weakHybrid = score(
            AntiCheatSignals(
                serverAddress = "2b2t.org",
                setbackHints = listOf(
                    SetbackHint(5_000L, hadRecentBlockResync = true, hadPingTransactions = true),
                    SetbackHint(6_000L, hadRecentBlockResync = false, hadPingTransactions = false)
                )
            )
        )
        val strongCustomHybrid = score(
            AntiCheatSignals(
                serverAddress = "play.custom-anarchy.net",
                pingHistory = pings(listOf(0, -1, -2, -3, -4)),
                payloadChannels = setOf("grimac:register"),
                commandRoots = setOf("ncp"),
                plugins = setOf("NoCheatPlus")
            )
        )
        assertEquals(AntiCheatProfile.ANARCHY_STRICT, weakHybrid.detectedProfile)
        assertEquals(AntiCheatProfile.ANARCHY_STRICT, strongCustomHybrid.detectedProfile)
        assertTrue(strongCustomHybrid.confidence > weakHybrid.confidence)
        assertTrue(strongCustomHybrid.confidence >= 90)
    }

    // --- Vulcan, Polar, Intave, Matrix, Spartan, Karhu, Verus, Hypixel ---

    @Test
    fun `detects Vulcan and Old Vulcan across pings, channel, command, and chat`() {
        assertEquals(AntiCheatProfile.VULCAN, score(AntiCheatSignals(pingHistory = pings(listOf(-23770, -23769, -23768, -23767, -23766)))).detectedProfile)
        val oldVulcan = score(AntiCheatSignals(pingHistory = pings(listOf(-30767, -30766, -25767, -25766, -25765))))
        assertEquals(AntiCheatProfile.VULCAN, oldVulcan.detectedProfile)
        assertTrue(oldVulcan.evidence.any { it.summary.contains("Old Vulcan", ignoreCase = true) })
        assertEquals(AntiCheatProfile.VULCAN, score(AntiCheatSignals(payloadChannels = setOf("vulcan:bungee"))).detectedProfile)
        assertEquals(AntiCheatProfile.VULCAN, score(AntiCheatSignals(commandRoots = setOf("vulcan"))).detectedProfile)
        assertEquals(AntiCheatProfile.VULCAN, score(AntiCheatSignals(chatHints = listOf("[Vulcan] Speed A"))).detectedProfile)
    }

    @Test
    fun `detects Polar from jump-then-minus-1, fallback -1, channel, command, and chat`() {
        assertEquals(AntiCheatProfile.POLAR, score(AntiCheatSignals(pingHistory = pings(listOf(100, 250, 249, 248, 247)))).detectedProfile)
        assertEquals(AntiCheatProfile.POLAR, score(AntiCheatSignals(pingHistory = pings(listOf(-500, -501, -502, -503, -504), intervalMs = 100L))).detectedProfile)
        assertEquals(AntiCheatProfile.POLAR, score(AntiCheatSignals(payloadChannels = setOf("polar:handshake"))).detectedProfile)
        assertEquals(AntiCheatProfile.POLAR, score(AntiCheatSignals(commandRoots = setOf("polar"))).detectedProfile)
        assertEquals(AntiCheatProfile.POLAR, score(AntiCheatSignals(chatHints = listOf("[Polar] Reach"))).detectedProfile)
    }

    @Test
    fun `detects Intave from negative pings, zero reset, channel, command, chat, and rotation setback`() {
        assertEquals(AntiCheatProfile.INTAVE, score(AntiCheatSignals(pingHistory = pings(listOf(-4500, -4501, -4502, -4503, -4504)))).detectedProfile)
        assertEquals(AntiCheatProfile.INTAVE, score(AntiCheatSignals(pingHistory = pings(listOf(-4000, -3999, 0, -1, -2)))).detectedProfile)
        assertEquals(AntiCheatProfile.INTAVE, score(AntiCheatSignals(payloadChannels = setOf("intave:main"))).detectedProfile)
        assertEquals(AntiCheatProfile.INTAVE, score(AntiCheatSignals(commandRoots = setOf("intave"))).detectedProfile)
        assertEquals(AntiCheatProfile.INTAVE, score(AntiCheatSignals(chatHints = listOf("[Intave] flagged"))).detectedProfile)

        val rotReport = score(
            AntiCheatSignals(setbackHints = listOf(SetbackHint(5_000L, forcedRotation = true, hadPingTransactions = true)))
        )
        assertTrue(rotReport.detectedProfile in setOf(AntiCheatProfile.INTAVE, AntiCheatProfile.MATRIX, AntiCheatProfile.VULCAN))

        val vanillaTpReport = score(
            AntiCheatSignals(
                serverBrand = "Paper",
                noPingTransactionsAfterGrace = true,
                setbackHints = listOf(SetbackHint(5_000L, forcedRotation = true, hadPingTransactions = false))
            )
        )
        assertEquals(AntiCheatProfile.VANILLA, vanillaTpReport.detectedProfile)
    }

    @Test
    fun `detects Matrix, Spartan, Karhu, Verus, Grizzly, and Hypixel Watchdog`() {
        assertEquals(AntiCheatProfile.MATRIX, score(AntiCheatSignals(pingHistory = pings(listOf(100, 101, 102, 103, 104)))).detectedProfile)
        assertEquals(AntiCheatProfile.MATRIX, score(AntiCheatSignals(pingHistory = pings(listOf(-20000, -19999, -19998, -19997, -19996)))).detectedProfile)
        assertEquals(AntiCheatProfile.MATRIX, score(AntiCheatSignals(payloadChannels = setOf("matrix:sync"))).detectedProfile)
        assertEquals(AntiCheatProfile.MATRIX, score(AntiCheatSignals(commandRoots = setOf("matrix"))).detectedProfile)
        assertEquals(AntiCheatProfile.MATRIX, score(AntiCheatSignals(chatHints = listOf("[Matrix] KillAura"))).detectedProfile)

        assertEquals(AntiCheatProfile.SPARTAN, score(AntiCheatSignals(payloadChannels = setOf("spartan:info"))).detectedProfile)
        assertEquals(AntiCheatProfile.SPARTAN, score(AntiCheatSignals(commandRoots = setOf("spartan"))).detectedProfile)
        assertEquals(AntiCheatProfile.SPARTAN, score(AntiCheatSignals(plugins = setOf("Spartan"))).detectedProfile)
        assertEquals(AntiCheatProfile.SPARTAN, score(AntiCheatSignals(chatHints = listOf("[Spartan] Speed"))).detectedProfile)

        assertEquals(AntiCheatProfile.KARHU, score(AntiCheatSignals(pingHistory = pings(listOf(-2998, -2999, -3000, -3001, -3002)))).detectedProfile)
        assertEquals(AntiCheatProfile.KARHU, score(AntiCheatSignals(payloadChannels = setOf("karhu:client"))).detectedProfile)
        assertEquals(AntiCheatProfile.KARHU, score(AntiCheatSignals(commandRoots = setOf("karhu"))).detectedProfile)
        assertEquals(AntiCheatProfile.KARHU, score(AntiCheatSignals(chatHints = listOf("[Karhu] Fly A"))).detectedProfile)

        assertEquals(AntiCheatProfile.VERUS, score(AntiCheatSignals(pingHistory = pings(listOf(1, 2, 3, 4, 5)))).detectedProfile)
        assertEquals(AntiCheatProfile.VERUS, score(AntiCheatSignals(pingHistory = pings(listOf(42, 42, 43, 44, 45)))).detectedProfile)
        val grizzly = score(AntiCheatSignals(pingHistory = pings(listOf(-32770, -32769, -32768, -32767, -32766))))
        assertEquals(AntiCheatProfile.VERUS, grizzly.detectedProfile)
        assertTrue(grizzly.evidence.any { it.summary.contains("Grizzly", ignoreCase = true) })

        assertEquals(AntiCheatProfile.HYPIXEL, score(AntiCheatSignals(serverAddress = "mc.hypixel.net")).detectedProfile)
        assertEquals(AntiCheatProfile.HYPIXEL, score(AntiCheatSignals(commandRoots = setOf("wdr", "play"))).detectedProfile)
    }

    // --- Vanilla, Singleplayer, Unknown ---

    @Test
    fun `handles singleplayer, multiplayer Vanilla, and pre-grace empty UNKNOWN`() {
        val sp = score(AntiCheatSignals(isSingleplayer = true, serverBrand = "fabric", nowMs = 12_345L))
        assertEquals(AntiCheatProfile.VANILLA, sp.detectedProfile)
        assertEquals(100, sp.confidence)
        assertEquals(12_345L, sp.updatedAtMs)

        val mpVanilla = score(AntiCheatSignals(serverBrand = "fabric", connectedDurationMs = 8_000L))
        assertEquals(AntiCheatProfile.VANILLA, mpVanilla.detectedProfile)
        assertTrue(mpVanilla.confidence in 45..85)

        val empty = score(AntiCheatSignals(connectedDurationMs = 1_000L))
        assertEquals(AntiCheatProfile.UNKNOWN, empty.detectedProfile)
        assertEquals(0, empty.confidence)
        assertTrue(empty.evidence.isEmpty())
    }

    // --- Conflicting Signals, False-Positive Guards & Override ---

    @Test
    fun `direct evidence overrides weak server priors and conflict lowers confidence`() {
        val grimOnAnarchy = score(
            AntiCheatSignals(
                serverAddress = "2b2t.org",
                payloadChannels = setOf("grimac:register"),
                pingHistory = pings(listOf(0, -1, -2, -3, -4))
            )
        )
        assertEquals(AntiCheatProfile.GRIM_AC, grimOnAnarchy.detectedProfile)
        assertTrue(grimOnAnarchy.confidence >= 70)

        val cleanVulcan = score(
            AntiCheatSignals(
                pingHistory = pings(listOf(-23770, -23769, -23768, -23767, -23766)),
                payloadChannels = setOf("vulcan:main")
            )
        )
        val contestedVulcan = score(
            AntiCheatSignals(
                serverAddress = "mc.hypixel.net",
                pingHistory = pings(listOf(-23770, -23769, -23768, -23767, -23766)),
                payloadChannels = setOf("vulcan:main")
            )
        )
        assertEquals(AntiCheatProfile.VULCAN, contestedVulcan.detectedProfile)
        assertTrue(contestedVulcan.confidence < cleanVulcan.confidence)
    }

    @Test
    fun `mod namespaces and casual player chat do not trigger false positives`() {
        val modded = score(
            AntiCheatSignals(
                payloadChannels = setOf("spartanweaponry:sync", "polaris:handshake", "grimoire:spell", "matrixlib:init")
            )
        )
        assertEquals(AntiCheatProfile.UNKNOWN, modded.detectedProfile)
        assertTrue(modded.evidence.isEmpty())
        assertEquals(AntiCheatProfile.GRIM_AC, score(AntiCheatSignals(payloadChannels = setOf("grim_ac:main"))).detectedProfile)

        assertNotNull(AntiCheatScorer.extractMatchingChatHint("[Grim] Player failed Timer"))
        assertNotNull(AntiCheatScorer.extractMatchingChatHint("[Watchdog] Cheat Detection"))
        assertNotNull(AntiCheatScorer.extractMatchingChatHint("Flying is not enabled on this server"))
        assertNull(AntiCheatScorer.extractMatchingChatHint("<Alex> does this server run grimac or watchdog?"))
        assertNull(AntiCheatScorer.extractMatchingChatHint("   "))

        val chatOnly = score(AntiCheatSignals(chatHints = listOf("<Alex> grimac and nocheatplus and watchdog")))
        assertEquals(AntiCheatProfile.UNKNOWN, chatOnly.detectedProfile)
    }

    @Test
    fun `manual override precedence, deterministic weights, evidence sorting, and model helpers`() {
        val autoReport = score(AntiCheatSignals(payloadChannels = setOf("grimac:register"), manualOverride = AntiCheatProfile.AUTO))
        val overrideReport = score(AntiCheatSignals(payloadChannels = setOf("grimac:register"), manualOverride = AntiCheatProfile.VULCAN))
        val unknownOverride = score(AntiCheatSignals(payloadChannels = setOf("grimac:register"), manualOverride = AntiCheatProfile.UNKNOWN))
        val spOverride = score(AntiCheatSignals(isSingleplayer = true, manualOverride = AntiCheatProfile.GRIM_AC))

        assertEquals(AntiCheatProfile.GRIM_AC, autoReport.activeProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, overrideReport.detectedProfile)
        assertEquals(AntiCheatProfile.VULCAN, overrideReport.activeProfile)
        assertEquals(autoReport.confidence, overrideReport.confidence)
        assertEquals(AntiCheatProfile.GRIM_AC, unknownOverride.activeProfile)
        assertEquals(AntiCheatProfile.VANILLA, spOverride.detectedProfile)
        assertEquals(AntiCheatProfile.GRIM_AC, spOverride.activeProfile)

        val orderA = score(AntiCheatSignals(plugins = linkedSetOf("Themis", "NoCheatPlus")))
        val orderB = score(AntiCheatSignals(plugins = linkedSetOf("NoCheatPlus", "Themis")))
        assertEquals(88, orderA.evidence.first().weight)
        assertEquals(orderA.evidence.first().weight, orderB.evidence.first().weight)

        val rotationReinforce = score(
            AntiCheatSignals(
                serverBrand = "IntaveProxy",
                payloadChannels = setOf("vulcan:main"),
                setbackHints = listOf(SetbackHint(5_000L, forcedRotation = true, hadPingTransactions = true))
            )
        )
        assertEquals(AntiCheatProfile.VULCAN, rotationReinforce.evidence.first { it.source == EvidenceSource.SETBACK }.suggestedProfile)

        val weights = rotationReinforce.evidence.map { it.weight }
        assertEquals(weights.sortedDescending(), weights)
        assertTrue(rotationReinforce.confidence in 0..100)

        assertEquals("GrimAC", AntiCheatProfile.GRIM_AC.tag)
        assertEquals(AntiCheatProfile.GRIM_AC, AntiCheatProfile.fromCliName("grim"))
        assertEquals(AntiCheatProfile.NCP, AntiCheatProfile.fromCliName("NoCheatPlus"))
        assertEquals(AntiCheatProfile.ANARCHY_STRICT, AntiCheatProfile.fromCliName("anarchy"))
        assertFalse(AntiCheatProfile.VANILLA.isRealAntiCheat)
        assertTrue(AntiCheatProfile.GRIM_AC.isRealAntiCheat)
        assertEquals(AdaptStrictness.ANARCHY_LOOSE, AdaptStrictness.fromCliName("loose"))

        val config = HygieneConfig().withRule(HygieneRule.DEDUP_SLOT, false)
        assertFalse(config.isEnabled(HygieneRule.DEDUP_SLOT))
        assertTrue(config.isEnabled(HygieneRule.ROTATION_SANITIZER))

        val stats = HygieneStats(
            dedupSlotCount = 4L,
            rotationSanitizedCount = 10L,
            actionOrderCount = 2L,
            setbackSettleCount = 1L,
            timerClampedCount = 3L
        )
        assertEquals(20L, stats.totalSanitized)
        assertEquals(10L, stats.countFor(HygieneRule.ROTATION_SANITIZER))
    }
}
