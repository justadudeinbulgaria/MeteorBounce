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

package net.ccbluex.liquidbounce.frankenstein.opsec

import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatProfile
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatScorer
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatSignals
import net.ccbluex.liquidbounce.frankenstein.anticheat.EvidenceSource
import net.ccbluex.liquidbounce.frankenstein.anticheat.PingSample
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecStatusFeed
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PingStreamAnalysis
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounterKind
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import org.junit.jupiter.api.AfterEach
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PassiveFingerprintAnalyzerTest {

    @AfterEach
    fun resetObserverHooks() {
        ServerObserver.opSecContextBridge = null
        ServerObserver.onServerContextUpdated = null
        ServerObserver.reportEnchantMode("")
        ServerObserver.recordTransferReset("", 25565)
        OpSecCounters.resetSession()
        ServerObserver.serverContext = ServerContextSnapshot()
    }

    private fun buildPings(
        ids: List<Int>,
        intervalMs: Long = 50L,
        startMs: Long = 1_000L
    ): List<PingSample> = ids.mapIndexed { index, id ->
        PingSample(id = id, timestampMs = startMs + index * intervalMs)
    }

    @Test
    fun `detects GrimAC single negative stream at 20Hz and short wrap-around`() {
        val grimIds = (0 downTo -19).toList()
        val samples = buildPings(grimIds, intervalMs = 50L, startMs = 1_000L)
        val analysis = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = samples,
            loginMs = 1_000L,
            nowMs = 2_000L
        )

        assertEquals(20.0, analysis.pingsPerSecond, 0.01)
        assertEquals(20, analysis.initial40TickPings)
        assertEquals(1, analysis.distinctNegativeStreams)
        assertTrue(analysis.hasGrimPattern)
        assertFalse(analysis.hasVulcanPattern)
        assertFalse(analysis.hasInterleavedDualStream)
        assertTrue(analysis.activeTransactionAcDetected)

        val wrappedIds = listOf(-32764, -32765, -32766, -32767, -32768, 32767, 32766, 32765, 32764)
        val wrappedSamples = buildPings(wrappedIds, intervalMs = 50L, startMs = 1_000L)
        val wrapped = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = wrappedSamples,
            loginMs = 1_000L,
            nowMs = 1_450L
        )
        assertEquals(1, wrapped.distinctNegativeStreams)
        assertTrue(wrapped.hasGrimPattern)
        assertTrue(wrapped.activeTransactionAcDetected)
    }

    @Test
    fun `separates GrimAC and Vulcan interleaved dual negative streams and feeds AntiCheatScorer`() {
        val interleavedIds = buildList {
            for (step in 0 until 8) {
                add(-1 - step)
                add(-23768 + step)
            }
        }
        val samples = buildPings(interleavedIds, intervalMs = 25L, startMs = 1_000L)
        val analysis = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = samples,
            loginMs = 1_000L,
            nowMs = 1_450L
        )

        assertEquals(2, analysis.distinctNegativeStreams)
        assertTrue(analysis.hasInterleavedDualStream)
        assertTrue(analysis.hasGrimPattern)
        assertTrue(analysis.hasVulcanPattern)
        assertEquals(40.0, analysis.pingsPerSecond, 0.01)
        assertEquals(16, analysis.initial40TickPings)
        assertTrue(analysis.activeTransactionAcDetected)

        val deepGrimVulcanIds = buildList {
            for (step in 0 until 6) {
                add(-30000 - step)
                add(-23768 + step)
            }
        }
        val deepAnalysis = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = buildPings(deepGrimVulcanIds, intervalMs = 40L, startMs = 5_000L),
            loginMs = 5_000L,
            nowMs = 5_500L
        )
        assertEquals(2, deepAnalysis.distinctNegativeStreams)
        assertTrue(deepAnalysis.hasInterleavedDualStream)
        assertTrue(deepAnalysis.hasGrimPattern)
        assertTrue(deepAnalysis.hasVulcanPattern)

        val report = AntiCheatScorer.score(
            AntiCheatSignals(serverBrand = "Paper", pingHistory = samples, nowMs = 1_450L)
        )
        assertEquals(AntiCheatProfile.GRIM_AC, report.detectedProfile)
        assertTrue(report.evidence.any { it.suggestedProfile == AntiCheatProfile.GRIM_AC && it.source == EvidenceSource.PING_PATTERN })
        assertTrue(report.evidence.any { it.suggestedProfile == AntiCheatProfile.VULCAN && it.source == EvidenceSource.PING_PATTERN })
    }

    @Test
    fun `clean servers with zero or slow positive pings do not trigger active transaction AC`() {
        val empty = PassiveFingerprintAnalyzer.analyzePingStreams(emptyList(), loginMs = 1_000L, nowMs = 3_500L)
        assertEquals(0.0, empty.pingsPerSecond, 0.001)
        assertEquals(0, empty.initial40TickPings)
        assertEquals(0, empty.distinctNegativeStreams)
        assertFalse(empty.activeTransactionAcDetected)

        val slowPositive = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = buildPings(listOf(1, 2, 3, 4), intervalMs = 1_000L, startMs = 1_000L),
            loginMs = 1_000L,
            nowMs = 4_000L
        )
        assertEquals(1.0, slowPositive.pingsPerSecond, 0.01)
        assertEquals(3, slowPositive.initial40TickPings)
        assertEquals(0, slowPositive.distinctNegativeStreams)
        assertFalse(slowPositive.activeTransactionAcDetected)
    }

    @Test
    fun `short positive ping bursts do not false-positive hardened lock until sustained sample count and span`() {
        val twoPingBurst = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = buildPings(listOf(10, 11), intervalMs = 20L, startMs = 1_000L),
            loginMs = 1_000L,
            nowMs = 1_040L
        )
        assertEquals(50.0, twoPingBurst.pingsPerSecond, 0.01)
        assertFalse(twoPingBurst.activeTransactionAcDetected)

        val fourPingBurst = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = buildPings(listOf(10, 11, 12, 13), intervalMs = 20L, startMs = 1_000L),
            loginMs = 1_000L,
            nowMs = 1_080L
        )
        assertEquals(50.0, fourPingBurst.pingsPerSecond, 0.01)
        assertFalse(fourPingBurst.activeTransactionAcDetected)
        assertEquals(
            ServerPosture.PAPER_OR_PURPUR,
            PassiveFingerprintAnalyzer.resolvePosture(
                software = ServerSoftware.PAPER,
                pingAnalysis = fourPingBurst,
                detectedAcName = null,
                isSingleplayer = false,
                isTrustedFabricServer = false,
                elapsedSinceLoginMs = 3_000L,
                lockOnHardenedAc = true
            )
        )

        val sustainedBurst = PassiveFingerprintAnalyzer.analyzePingStreams(
            samples = buildPings((1..8).toList(), intervalMs = 58L, startMs = 1_000L),
            loginMs = 1_000L,
            nowMs = 1_450L
        )
        assertTrue(sustainedBurst.pingsPerSecond >= PassiveFingerprintAnalyzer.HARDENED_PING_RATE_THRESHOLD)
        assertTrue(sustainedBurst.activeTransactionAcDetected)
        assertEquals(
            ServerPosture.HARDENED_ANTICHEAT,
            PassiveFingerprintAnalyzer.resolvePosture(
                software = ServerSoftware.PAPER,
                pingAnalysis = sustainedBurst,
                detectedAcName = null,
                isSingleplayer = false,
                isTrustedFabricServer = false,
                elapsedSinceLoginMs = 1_500L,
                lockOnHardenedAc = true
            )
        )
    }

    @Test
    fun `enforces PROBING_JOIN 40-tick window and auto-unlocks cleanly on non-hardened servers`() {
        val cleanPings = PingStreamAnalysis()

        val probingEarly = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.VANILLA,
            pingAnalysis = cleanPings,
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = 0L,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.PROBING_JOIN, probingEarly)

        val probingBoundary = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.PAPER,
            pingAnalysis = cleanPings,
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = PassiveFingerprintAnalyzer.JOIN_PROBE_WINDOW_MS - 1L,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.PROBING_JOIN, probingBoundary)

        val unlockedVanilla = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.FABRIC,
            pingAnalysis = cleanPings,
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = true,
            elapsedSinceLoginMs = PassiveFingerprintAnalyzer.JOIN_PROBE_WINDOW_MS,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.VANILLA_OR_TRUSTED_FABRIC, unlockedVanilla)

        val unlockedPaper = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.PAPER,
            pingAnalysis = cleanPings,
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = PassiveFingerprintAnalyzer.JOIN_PROBE_WINDOW_MS,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.PAPER_OR_PURPUR, unlockedPaper)
    }

    @Test
    fun `promotes active transaction ACs to HARDENED_ANTICHEAT while respecting lockOnHardenedAc`() {
        val cleanPings = PingStreamAnalysis()

        val noLockDuringJoin = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.VANILLA,
            pingAnalysis = cleanPings,
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = 500L,
            lockOnHardenedAc = false
        )
        assertEquals(ServerPosture.VANILLA_OR_TRUSTED_FABRIC, noLockDuringJoin)

        val hardenedByPing = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.PAPER,
            pingAnalysis = PingStreamAnalysis(pingsPerSecond = 20.0, activeTransactionAcDetected = true),
            detectedAcName = null,
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = 300L,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.HARDENED_ANTICHEAT, hardenedByPing)

        for (acName in listOf("GrimAC", "Vulcan", "Polar", "Matrix", "Intave", "Karhu", "Verus", "Spartan")) {
            val posture = PassiveFingerprintAnalyzer.resolvePosture(
                software = ServerSoftware.PAPER,
                pingAnalysis = cleanPings,
                detectedAcName = acName,
                isSingleplayer = false,
                isTrustedFabricServer = false,
                elapsedSinceLoginMs = 5_000L,
                lockOnHardenedAc = true
            )
            assertEquals(ServerPosture.HARDENED_ANTICHEAT, posture, "Expected HARDENED_ANTICHEAT for $acName")
        }

        val ncpOnlyPaper = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.PAPER,
            pingAnalysis = cleanPings,
            detectedAcName = "NoCheatPlus",
            isSingleplayer = false,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = 5_000L,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.PAPER_OR_PURPUR, ncpOnlyPaper)
    }

    @Test
    fun `singleplayer is always exempt from PROBING_JOIN and HARDENED_ANTICHEAT`() {
        val (software, spoofed) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "fabric",
            commandNamespaces = setOf("paper", "grim"),
            decodedChannels = emptySet(),
            knownPacks = emptyList(),
            enforcesSecureChat = false,
            enchantMode = "PAPER_SHARED_RNG",
            isSingleplayer = true
        )
        assertEquals(ServerSoftware.SINGLEPLAYER, software)
        assertFalse(spoofed)

        val posture = PassiveFingerprintAnalyzer.resolvePosture(
            software = ServerSoftware.SINGLEPLAYER,
            pingAnalysis = PingStreamAnalysis(pingsPerSecond = 30.0, activeTransactionAcDetected = true),
            detectedAcName = "GrimAC",
            isSingleplayer = true,
            isTrustedFabricServer = false,
            elapsedSinceLoginMs = 0L,
            lockOnHardenedAc = true
        )
        assertEquals(ServerPosture.VANILLA_OR_TRUSTED_FABRIC, posture)
    }

    @Test
    fun `detects spoofed brands via command namespaces and PAPER_SHARED_RNG`() {
        val (paperSpoof, paperSpoofFlag) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "vanilla",
            commandNamespaces = setOf("paper", "grim"),
            decodedChannels = emptySet(),
            knownPacks = listOf("minecraft:core@26.2"),
            enforcesSecureChat = false,
            enchantMode = null,
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.PAPER, paperSpoof)
        assertTrue(paperSpoofFlag)

        val (rngSpoof, rngSpoofFlag) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "vanilla",
            commandNamespaces = emptySet(),
            decodedChannels = emptySet(),
            knownPacks = listOf("minecraft:core@26.2"),
            enforcesSecureChat = false,
            enchantMode = "PAPER_SHARED_RNG",
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.PAPER, rngSpoof)
        assertTrue(rngSpoofFlag)

        val (customSpoof, customSpoofFlag) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "MyCustomNetwork",
            commandNamespaces = setOf("spigot", "vulcan"),
            decodedChannels = emptySet(),
            knownPacks = emptyList(),
            enforcesSecureChat = false,
            enchantMode = null,
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.SPIGOT_BUKKIT, customSpoof)
        assertTrue(customSpoofFlag)
    }

    @Test
    fun `identifies honest Fabric, Velocity-Paper, and Vanilla servers without false spoof flags`() {
        val (honestFabric, fabricSpoof) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "fabric",
            commandNamespaces = emptySet(),
            decodedChannels = setOf("fabric:registry/sync", "servux:structures"),
            knownPacks = listOf("minecraft:core@26.2", "fabric:fabric-api@0.153.0"),
            enforcesSecureChat = false,
            enchantMode = "VANILLA_48BIT_SYNC",
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.FABRIC, honestFabric)
        assertFalse(fabricSpoof)

        val (velocityPaper, velocitySpoof) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "Velocity",
            commandNamespaces = setOf("paper"),
            decodedChannels = setOf("velocity:player_info"),
            knownPacks = listOf("minecraft:core@26.2"),
            enforcesSecureChat = false,
            enchantMode = "PAPER_SHARED_RNG",
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.PAPER, velocityPaper)
        assertFalse(velocitySpoof)

        val (honestVanilla, vanillaSpoof) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = "vanilla",
            commandNamespaces = emptySet(),
            decodedChannels = emptySet(),
            knownPacks = listOf("minecraft:core@26.2"),
            enforcesSecureChat = true,
            enchantMode = "VANILLA_48BIT_SYNC",
            isSingleplayer = false
        )
        assertEquals(ServerSoftware.VANILLA, honestVanilla)
        assertFalse(vanillaSpoof)
    }

    @Test
    fun `AntiCheatScorer incorporates ServerContext PAPER_SHARED_RNG and command namespaces`() {
        val spoofedCtx = ServerContextSnapshot(
            rawBrand = "vanilla",
            inferredSoftware = ServerSoftware.PAPER,
            brandSpoofSuspected = true,
            commandNamespaces = setOf("paper", "grim"),
            enchantMode = "PAPER_SHARED_RNG"
        )
        val report = AntiCheatScorer.score(
            signals = AntiCheatSignals(
                serverBrand = "vanilla",
                connectedDurationMs = 8_000L,
                nowMs = 10_000L
            ),
            serverContext = spoofedCtx
        )
        assertEquals(AntiCheatProfile.GRIM_AC, report.detectedProfile)
        assertFalse(report.evidence.any { it.suggestedProfile == AntiCheatProfile.VANILLA && it.source == EvidenceSource.BRAND })

        val barePaperRngCtx = ServerContextSnapshot(
            rawBrand = "vanilla",
            inferredSoftware = ServerSoftware.PAPER,
            brandSpoofSuspected = true,
            enchantMode = "PAPER_SHARED_RNG"
        )
        val barePaperReport = AntiCheatScorer.score(
            signals = AntiCheatSignals(
                serverBrand = "vanilla",
                connectedDurationMs = 10_000L,
                nowMs = 12_000L
            ),
            serverContext = barePaperRngCtx
        )
        assertEquals(AntiCheatProfile.VANILLA, barePaperReport.detectedProfile)
        assertTrue(barePaperReport.confidence in 1..40)
    }

    @Test
    fun `normalizes endpoints and extracts root domains across subdomains, IPv4, IPv6, and ccTLDs`() {
        assertEquals("play.example.net:25565", PassiveFingerprintAnalyzer.normalizeEndpointKey("  Play.Example.Net.  "))
        assertEquals("play.example.net:25565", PassiveFingerprintAnalyzer.normalizeEndpointKey("play.example.net:25565"))
        assertEquals("play.example.net:25570", PassiveFingerprintAnalyzer.normalizeEndpointKey("PLAY.EXAMPLE.NET.:25570"))
        assertEquals("127.0.0.1:25565", PassiveFingerprintAnalyzer.normalizeEndpointKey("127.0.0.1"))
        assertEquals("127.0.0.1:25580", PassiveFingerprintAnalyzer.normalizeEndpointKey("127.0.0.1:25580"))
        assertEquals("[::1]:25565", PassiveFingerprintAnalyzer.normalizeEndpointKey("::1"))
        assertEquals("[::1]:25565", PassiveFingerprintAnalyzer.normalizeEndpointKey("[::1]:25565"))
        assertEquals("[2001:db8::1]:25577", PassiveFingerprintAnalyzer.normalizeEndpointKey("[2001:DB8::1]:25577"))
        assertEquals("", PassiveFingerprintAnalyzer.normalizeEndpointKey(null))
        assertEquals("", PassiveFingerprintAnalyzer.normalizeEndpointKey("   "))
        assertEquals("", PassiveFingerprintAnalyzer.normalizeEndpointKey("..."))

        assertEquals("example.net", PassiveFingerprintAnalyzer.extractRootDomain("play.example.net:25565"))
        assertEquals("example.net", PassiveFingerprintAnalyzer.extractRootDomain("lobby.us.example.net:25570"))
        assertEquals("other.org", PassiveFingerprintAnalyzer.extractRootDomain("play.other.org:25565"))
        assertEquals("2b2t.org.ru", PassiveFingerprintAnalyzer.extractRootDomain("play.2b2t.org.ru:25565"))
        assertEquals("example.co.uk", PassiveFingerprintAnalyzer.extractRootDomain("mc.example.co.uk:25565"))
        assertEquals("127.0.0.1", PassiveFingerprintAnalyzer.extractRootDomain("127.0.0.1:25565"))
        assertEquals("::1", PassiveFingerprintAnalyzer.extractRootDomain("[::1]:25565"))
        assertEquals("localhost", PassiveFingerprintAnalyzer.extractRootDomain("localhost:25565"))
        assertEquals("", PassiveFingerprintAnalyzer.extractRootDomain(""))
    }

    @Test
    fun `extractRootDomain isolates shared Minecraft hosting providers and multi-part ccSLDs`() {
        val aternosA = PassiveFingerprintAnalyzer.extractRootDomain("a.aternos.me:25565")
        val aternosB = PassiveFingerprintAnalyzer.extractRootDomain("b.aternos.me:25565")
        assertEquals("a.aternos.me", aternosA)
        assertEquals("b.aternos.me", aternosB)
        assertNotEquals(aternosA, aternosB)
        assertEquals("a.aternos.me", PassiveFingerprintAnalyzer.extractRootDomain("lobby.a.aternos.me:25565"))

        assertEquals("alpha.minehut.gg", PassiveFingerprintAnalyzer.extractRootDomain("alpha.minehut.gg:25565"))
        assertEquals("beta.minehut.gg", PassiveFingerprintAnalyzer.extractRootDomain("beta.minehut.gg:25565"))
        assertEquals("smp.exaroton.me", PassiveFingerprintAnalyzer.extractRootDomain("smp.exaroton.me:25565"))
        assertEquals("node1.falixsrv.me", PassiveFingerprintAnalyzer.extractRootDomain("node1.falixsrv.me:25565"))
        assertEquals("world.ploudos.me", PassiveFingerprintAnalyzer.extractRootDomain("world.ploudos.me:25565"))
        assertEquals("pvp.mc.gg", PassiveFingerprintAnalyzer.extractRootDomain("pvp.mc.gg:25565"))
        assertEquals("example.com.ua", PassiveFingerprintAnalyzer.extractRootDomain("play.example.com.ua:25565"))
        assertEquals("example.co.za", PassiveFingerprintAnalyzer.extractRootDomain("play.example.co.za:25565"))
        assertEquals("example.com.ar", PassiveFingerprintAnalyzer.extractRootDomain("play.example.com.ar:25565"))
    }

    @Test
    fun `ServerObserver recordTransferReset clears Server A state and markMemoryConnection detects singleplayer`() {
        ServerObserver.markMemoryConnection()
        assertTrue(ServerObserver.serverContext.isSingleplayer)
        assertEquals(ServerSoftware.SINGLEPLAYER, ServerObserver.serverContext.inferredSoftware)
        assertEquals(ServerPosture.VANILLA_OR_TRUSTED_FABRIC, ServerObserver.serverContext.posture)
        assertEquals("singleplayer", ServerObserver.serverContext.endpointKey)
        // Fast-path repeat call remains singleplayer cleanly
        ServerObserver.markMemoryConnection()
        assertTrue(ServerObserver.serverContext.isSingleplayer)

        ServerObserver.recordTransferReset("Hub.Example.Net.", 25565)
        ServerObserver.reportEnchantMode("PAPER_SHARED_RNG")
        assertEquals("hub.example.net:25565", ServerObserver.activeEndpointKey)
        assertEquals("PAPER_SHARED_RNG", ServerObserver.serverContext.enchantMode)
        OpSecCounters.increment(OpSecCounterKind.STRIPPED_KNOWN_PACKS, 5L)
        val epochBefore = ServerObserver.serverContext.sessionTransferEpoch

        ServerObserver.recordTransferReset("play.other.org", 25566)
        assertEquals("play.other.org:25566", ServerObserver.activeEndpointKey)
        assertEquals("play.other.org:25566", ServerObserver.serverContext.endpointKey)
        assertNull(ServerObserver.previousEndpointKey)
        assertNull(ServerObserver.serverContext.enchantMode)
        assertFalse(ServerObserver.serverContext.isSingleplayer)
        assertEquals(epochBefore + 1L, ServerObserver.serverContext.sessionTransferEpoch)
        assertEquals(0L, OpSecCounters.snapshot().strippedKnownPacks)
    }

    @Test
    fun `ServerObserver rejects stale concurrent refresh snapshots via monotonic stateGeneration`() {
        ServerObserver.recordTransferReset("old.server.net", 25565)
        val bridgeEntered = CountDownLatch(1)
        val releaseStaleThread = CountDownLatch(1)
        val blockFirstCall = AtomicBoolean(true)
        val observedEndpoints = mutableListOf<String>()

        ServerObserver.onServerContextUpdated = { snapshot ->
            synchronized(observedEndpoints) { observedEndpoints.add(snapshot.endpointKey) }
        }
        ServerObserver.opSecContextBridge = {
            if (blockFirstCall.compareAndSet(true, false)) {
                bridgeEntered.countDown()
                releaseStaleThread.await(2, TimeUnit.SECONDS)
            }
            OpSecStatusFeed(
                lockOnHardenedAc = true,
                hardenedLockActive = true,
                hardenedLockOverridden = false,
                isTrustedFabricServer = false,
                counters = OpSecCountersSnapshot(strippedKnownPacks = 4, blockedSsrfUrls = 1)
            )
        }

        val staleThread = Thread { ServerObserver.refreshServerContext() }
        staleThread.start()
        assertTrue(bridgeEntered.await(2, TimeUnit.SECONDS))

        ServerObserver.recordTransferReset("new.server.org", 25566)
        assertEquals("new.server.org:25566", ServerObserver.serverContext.endpointKey)

        releaseStaleThread.countDown()
        staleThread.join(2_000L)

        assertEquals("new.server.org:25566", ServerObserver.serverContext.endpointKey)
        assertEquals("new.server.org:25566", observedEndpoints.last())
        assertEquals("VanillaStealth", OpSecMode.VANILLA_STEALTH.tag)
    }
}
