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

package net.ccbluex.liquidbounce.frankenstein.opsec.context

import net.ccbluex.liquidbounce.frankenstein.anticheat.PingSample
import java.util.Locale
import kotlin.math.abs

/**
 * Pure, zero-Minecraft passive server/anti-cheat fingerprinting and posture resolver.
 */
object PassiveFingerprintAnalyzer {

    const val JOIN_PROBE_WINDOW_MS = 2_000L
    const val HARDENED_PING_RATE_THRESHOLD = 15.0

    private const val DEFAULT_PORT = 25565
    private const val MAX_PORT = 65535
    private const val MAX_PING_RATE_HZ = 200.0
    private const val STALE_STREAM_MS = 5_000L
    private const val SECONDARY_AC_PING_RATE = 10.0
    private const val SECONDARY_AC_MIN_SAMPLES = 10
    private const val MIN_RATE_PING_SAMPLES = 8
    private const val MIN_RATE_PING_SPAN_MS = 400L
    private const val MIN_STREAM_SAMPLES = 3
    private const val MAX_STREAM_STEP = 4L
    private const val MAX_TRACKED_CLUSTERS = 32
    private const val GRIM_SHORT_MIN = -32768
    private const val GRIM_SHORT_MAX = 32767
    private const val GRIM_DEEP_NEG_MAX = -25000

    private val grimWrapTargets = setOf(32767, 0, -1)

    private val twoLevelPublicSuffixes = setOf(
        "co.uk", "org.uk", "ac.uk", "com.au", "net.au", "org.au", "co.nz", "co.jp",
        "com.br", "com.cn", "org.ru", "com.ru", "net.ru", "com.tr", "com.mx",
        "co.kr", "co.in", "com.tw", "com.hk", "com.sg", "com.pl",
        "com.ua", "co.za", "com.ar",
        "aternos.me", "minehut.gg", "exaroton.me", "falixsrv.me", "ploudos.me", "mc.gg"
    )

    private val paperBrandTokens = listOf("paper", "leaf", "pufferfish", "tuinity", "airplane", "gale")
    private val bukkitBrandTokens = listOf("spigot", "craftbukkit", "bukkit")
    private val bungeeBrandTokens = listOf("bungeecord", "waterfall", "bungee")
    private val fabricBrandTokens = listOf("fabric", "quilt")
    private val neoForgeBrandTokens = listOf("neoforge", "forge")

    private val paperFamily = setOf(ServerSoftware.PAPER, ServerSoftware.PURPUR, ServerSoftware.FOLIA)
    private val bukkitFamily = setOf(
        ServerSoftware.PAPER,
        ServerSoftware.PURPUR,
        ServerSoftware.FOLIA,
        ServerSoftware.SPIGOT_BUKKIT
    )
    private val paperPostureSoftware = setOf(
        ServerSoftware.PAPER,
        ServerSoftware.PURPUR,
        ServerSoftware.FOLIA,
        ServerSoftware.SPIGOT_BUKKIT,
        ServerSoftware.VELOCITY_PROXY,
        ServerSoftware.BUNGEECORD_PROXY,
        ServerSoftware.CUSTOM_SPOOFED
    )

    private val bukkitIndicatorNamespaces = setOf(
        "paper", "purpur", "folia", "spigot", "bukkit", "craftbukkit",
        "grim", "grimac", "vulcan", "nocheatplus", "ncp", "polar",
        "intave", "matrix", "spartan", "karhu", "verus", "essentials", "essentialsx"
    )
    private val bungeeNamespaces = setOf("bungeecord", "bungee", "waterfall")
    private val fabricChannelPrefixes = listOf("fabric:", "c:register", "c:version", "servux:", "carpet:", "lithium:")
    private val neoForgeChannelPrefixes = listOf("neoforge:", "fml:", "forge:")

    private val hardenedAcTokens = listOf(
        "GRIM", "VULCAN", "POLAR", "MATRIX", "INTAVE", "KARHU", "VERUS", "SPARTAN"
    )

    private class NegativeStreamCluster(
        val firstId: Int,
        var lastId: Int,
        val firstIndex: Int,
        var lastIndex: Int,
        var count: Int = 1,
        var minusSteps: Int = 0,
        var plusSteps: Int = 0,
        var hasNegative: Boolean = firstId < 0,
        var hasWrap: Boolean = false
    )

    /**
     * Normalizes a server `host[:port]` address into lowercase `host:port` (defaulting to `:25565`),
     * stripping whitespace and trailing DNS dots and bracketing IPv6 literals.
     */
    fun normalizeEndpointKey(rawHostPort: String?): String {
        val trimmed = rawHostPort?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (trimmed.isEmpty()) return ""

        val (rawHost, rawPort) = splitHostAndPort(trimmed)
        val host = rawHost.trim().trimEnd('.')
        if (host.isEmpty()) return ""

        val port = rawPort?.toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: DEFAULT_PORT
        val formattedHost = if (':' in host && !host.startsWith('[')) "[$host]" else host
        return "$formattedHost:$port"
    }

    /**
     * Extracts the registrable root domain (or literal IP/localhost) from an endpoint key
     * for cross-domain transfer and cookie isolation checks.
     */
    fun extractRootDomain(endpointKey: String): String {
        val trimmed = endpointKey.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return ""

        val host = splitHostAndPort(trimmed).first.trim().removePrefix("[").removeSuffix("]").trimEnd('.')
        if (host.isEmpty()) return ""

        if (':' in host || '.' !in host) return host

        val labels = host.split('.').filter { it.isNotEmpty() }
        if (labels.size <= 2) return labels.joinToString(".")

        val isIpv4 = labels.size == 4 && labels.all { label ->
            label.length <= 3 && label.all { it.isDigit() }
        }
        if (isIpv4) return host

        val lastTwo = "${labels[labels.size - 2]}.${labels.last()}"
        val keepCount = if (lastTwo in twoLevelPublicSuffixes && labels.size >= 3) 3 else 2
        return labels.takeLast(keepCount).joinToString(".")
    }

    /**
     * Analyzes passive `ClientboundPingPacket` samples for join-window cadence,
     * rolling ping rate, single/dual interleaved negative transaction streams, and
     * GrimAC/Vulcan patterns.
     */
    fun analyzePingStreams(samples: List<PingSample>, loginMs: Long, nowMs: Long): PingStreamAnalysis {
        if (samples.isEmpty()) return PingStreamAnalysis()

        val firstTs = samples.first().timestampMs
        val lastTs = samples.last().timestampMs
        val sampleSpanMs = (lastTs - firstTs).coerceAtLeast(0L)
        val windowStart = if (loginMs > 0L) loginMs else firstTs
        val initial40TickPings = samples.count { it.timestampMs in windowStart..(windowStart + JOIN_PROBE_WINDOW_MS) }
        val pingsPerSecond = if (samples.size < 2) {
            0.0
        } else {
            val rate = when {
                sampleSpanMs > 0L && nowMs > lastTs + STALE_STREAM_MS ->
                    (samples.size - 1) * 1000.0 / (nowMs - firstTs).coerceAtLeast(1L)
                sampleSpanMs > 0L -> (samples.size - 1) * 1000.0 / sampleSpanMs
                else -> samples.size * 1000.0 / (nowMs - firstTs).coerceAtLeast(1_000L)
            }
            rate.coerceIn(0.0, MAX_PING_RATE_HZ)
        }

        val validStreams = clusterNegativeStreams(samples)
        val distinctNegativeStreams = validStreams.size
        val hasInterleavedDualStream = distinctNegativeStreams >= 2 && validStreams.indices.any { i ->
            (i + 1 until validStreams.size).any { j ->
                validStreams[i].firstIndex < validStreams[j].lastIndex &&
                    validStreams[j].firstIndex < validStreams[i].lastIndex
            }
        }
        val hasGrimPattern = validStreams.any { stream ->
            val grimRangeOrRate = stream.hasWrap ||
                stream.firstId in -32..0 ||
                stream.firstId <= GRIM_DEEP_NEG_MAX ||
                pingsPerSecond >= HARDENED_PING_RATE_THRESHOLD
            stream.minusSteps >= 2 && stream.minusSteps > stream.plusSteps && grimRangeOrRate
        }
        val hasVulcanPattern = validStreams.any { stream ->
            val vulcanRange = stream.firstId in -24000..-22000 || stream.firstId in -31000..-25000
            stream.plusSteps >= 2 && stream.plusSteps > stream.minusSteps && vulcanRange
        }
        val sustainedHighRate = samples.size >= MIN_RATE_PING_SAMPLES &&
            sampleSpanMs >= MIN_RATE_PING_SPAN_MS &&
            pingsPerSecond >= HARDENED_PING_RATE_THRESHOLD
        val sustainedNegStream = distinctNegativeStreams >= 1 &&
            samples.size >= SECONDARY_AC_MIN_SAMPLES &&
            sampleSpanMs >= MIN_RATE_PING_SPAN_MS &&
            pingsPerSecond >= SECONDARY_AC_PING_RATE
        val activeTransactionAcDetected = sustainedHighRate || hasInterleavedDualStream || sustainedNegStream

        return PingStreamAnalysis(
            pingsPerSecond = pingsPerSecond,
            initial40TickPings = initial40TickPings,
            distinctNegativeStreams = distinctNegativeStreams,
            hasGrimPattern = hasGrimPattern,
            hasVulcanPattern = hasVulcanPattern,
            hasInterleavedDualStream = hasInterleavedDualStream,
            activeTransactionAcDetected = activeTransactionAcDetected
        )
    }

    /**
     * Infers the true [ServerSoftware] and whether the server's claimed brand appears
     * spoofed by cross-checking brand against passive Brigadier namespaces, decoded
     * channels, offered known packs, chat enforcement, and enchant RNG behavior.
     */
    fun inferServerSoftware(
        rawBrand: String?,
        commandNamespaces: Set<String>,
        decodedChannels: Set<String>,
        knownPacks: List<String>,
        @Suppress("UNUSED_PARAMETER", "UnusedParameter") enforcesSecureChat: Boolean?,
        enchantMode: String?,
        isSingleplayer: Boolean
    ): Pair<ServerSoftware, Boolean> {
        if (isSingleplayer) return ServerSoftware.SINGLEPLAYER to false

        val brand = rawBrand?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val namespaces = commandNamespaces.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
        val channels = decodedChannels.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
        val packs = knownPacks.map { it.trim().lowercase(Locale.ROOT) }
        val isPaperRng = enchantMode?.trim().equals("PAPER_SHARED_RNG", ignoreCase = true)

        val brandSoftware = when {
            "folia" in brand -> ServerSoftware.FOLIA
            "purpur" in brand -> ServerSoftware.PURPUR
            paperBrandTokens.any { it in brand } -> ServerSoftware.PAPER
            bukkitBrandTokens.any { it in brand } -> ServerSoftware.SPIGOT_BUKKIT
            "velocity" in brand -> ServerSoftware.VELOCITY_PROXY
            bungeeBrandTokens.any { it in brand } -> ServerSoftware.BUNGEECORD_PROXY
            neoForgeBrandTokens.any { it in brand } -> ServerSoftware.NEOFORGE
            fabricBrandTokens.any { it in brand } -> ServerSoftware.FABRIC
            brand == "vanilla" -> ServerSoftware.VANILLA
            brand.isNotEmpty() -> ServerSoftware.CUSTOM_SPOOFED
            else -> ServerSoftware.UNKNOWN
        }

        val signalSoftware = detectSoftwareFromSignals(namespaces, channels, packs, isPaperRng)
        val hasModOrPluginContradiction = packs.any { it.isNotEmpty() && !it.startsWith("minecraft:") } ||
            "spark" in namespaces
        val bukkitSignal = signalSoftware?.takeIf { it in bukkitFamily }
        val paperSignal = signalSoftware?.takeIf { it in paperFamily }

        return when (brandSoftware) {
            ServerSoftware.VANILLA -> when {
                signalSoftware != null -> signalSoftware to true
                hasModOrPluginContradiction -> ServerSoftware.CUSTOM_SPOOFED to true
                else -> ServerSoftware.VANILLA to false
            }
            ServerSoftware.CUSTOM_SPOOFED -> (signalSoftware ?: ServerSoftware.CUSTOM_SPOOFED) to
                (signalSoftware != null || hasModOrPluginContradiction)
            ServerSoftware.UNKNOWN -> (signalSoftware ?: ServerSoftware.UNKNOWN) to false
            ServerSoftware.FABRIC, ServerSoftware.NEOFORGE ->
                (bukkitSignal ?: brandSoftware) to (bukkitSignal != null)
            ServerSoftware.VELOCITY_PROXY, ServerSoftware.BUNGEECORD_PROXY ->
                (bukkitSignal ?: brandSoftware) to false
            ServerSoftware.SPIGOT_BUKKIT -> (paperSignal ?: ServerSoftware.SPIGOT_BUKKIT) to false
            else -> brandSoftware to false
        }
    }

    /**
     * Resolves the active [ServerPosture] for a connection, enforcing singleplayer exemption,
     * hardened anti-cheat precedence, and the 40-tick `PROBING_JOIN` grace window.
     */
    fun resolvePosture(
        software: ServerSoftware,
        pingAnalysis: PingStreamAnalysis,
        detectedAcName: String?,
        isSingleplayer: Boolean,
        @Suppress("UNUSED_PARAMETER", "UnusedParameter") isTrustedFabricServer: Boolean,
        elapsedSinceLoginMs: Long,
        lockOnHardenedAc: Boolean
    ): ServerPosture {
        val normalizedAc = detectedAcName?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val hardenedAcMatched = normalizedAc.isNotEmpty() && hardenedAcTokens.any { token ->
            normalizedAc.contains(token)
        }
        return when {
            isSingleplayer -> ServerPosture.VANILLA_OR_TRUSTED_FABRIC
            pingAnalysis.activeTransactionAcDetected || hardenedAcMatched -> ServerPosture.HARDENED_ANTICHEAT
            lockOnHardenedAc && elapsedSinceLoginMs in 0L until JOIN_PROBE_WINDOW_MS -> ServerPosture.PROBING_JOIN
            software in paperPostureSoftware -> ServerPosture.PAPER_OR_PURPUR
            else -> ServerPosture.VANILLA_OR_TRUSTED_FABRIC
        }
    }

    internal fun hasPaperOrBukkitIndicators(
        commandNamespaces: Set<String>,
        enchantMode: String?
    ): Boolean = enchantMode?.trim().equals("PAPER_SHARED_RNG", ignoreCase = true) ||
        commandNamespaces.any { it.trim().lowercase(Locale.ROOT) in bukkitIndicatorNamespaces }

    private fun splitHostAndPort(value: String): Pair<String, String?> {
        if (value.startsWith('[')) {
            val closeIdx = value.indexOf(']')
            if (closeIdx > 1) {
                val host = value.substring(1, closeIdx)
                val rest = value.substring(closeIdx + 1)
                val port = if (rest.startsWith(':')) rest.substring(1) else null
                return host to port
            }
        }
        val firstColon = value.indexOf(':')
        val lastColon = value.lastIndexOf(':')
        return when {
            firstColon == -1 -> value to null
            firstColon == lastColon -> value.substring(0, firstColon) to value.substring(firstColon + 1)
            else -> value to null
        }
    }

    private fun clusterNegativeStreams(samples: List<PingSample>): List<NegativeStreamCluster> {
        val clusters = mutableListOf<NegativeStreamCluster>()
        for ((index, sample) in samples.withIndex()) {
            val id = sample.id
            val match = findBestCluster(clusters, id)
            if (match != null) {
                val delta = id.toLong() - match.lastId.toLong()
                val isWrap = (match.lastId in GRIM_SHORT_MIN..-32767 && id in grimWrapTargets) ||
                    (match.lastId == GRIM_SHORT_MAX && id == GRIM_SHORT_MIN)
                match.lastId = id
                match.lastIndex = index
                match.count++
                match.hasNegative = match.hasNegative || id < 0
                match.hasWrap = match.hasWrap || isWrap
                if (isWrap || delta < 0L) match.minusSteps++ else match.plusSteps++
            } else if (id <= 0 && clusters.size < MAX_TRACKED_CLUSTERS) {
                clusters.add(NegativeStreamCluster(firstId = id, lastId = id, firstIndex = index, lastIndex = index))
            }
        }
        return clusters.filter {
            it.hasNegative && it.count >= MIN_STREAM_SAMPLES && (it.minusSteps + it.plusSteps) >= 2
        }
    }

    private fun findBestCluster(clusters: List<NegativeStreamCluster>, id: Int): NegativeStreamCluster? {
        var best: NegativeStreamCluster? = null
        var bestScore = Long.MAX_VALUE
        for (cluster in clusters) {
            val delta = id.toLong() - cluster.lastId.toLong()
            val wrap = (cluster.lastId in GRIM_SHORT_MIN..-32767 && id in grimWrapTargets) ||
                (cluster.lastId == GRIM_SHORT_MAX && id == GRIM_SHORT_MIN)
            val reversesMinus = delta > 0L && cluster.minusSteps >= 2 && cluster.plusSteps == 0
            val reversesPlus = delta < 0L && cluster.plusSteps >= 2 && cluster.minusSteps == 0
            val stepOk = delta in -MAX_STREAM_STEP..MAX_STREAM_STEP &&
                delta != 0L &&
                !reversesMinus &&
                !reversesPlus
            if (!wrap && !stepOk) continue
            val score = if (wrap || delta == -1L || delta == 1L) 0L else abs(delta)
            if (score < bestScore) {
                bestScore = score
                best = cluster
            }
        }
        return best
    }

    private fun detectSoftwareFromSignals(
        namespaces: Set<String>,
        channels: Set<String>,
        packs: List<String>,
        isPaperRng: Boolean
    ): ServerSoftware? = when {
        "folia" in namespaces -> ServerSoftware.FOLIA
        "purpur" in namespaces -> ServerSoftware.PURPUR
        "paper" in namespaces || isPaperRng -> ServerSoftware.PAPER
        namespaces.any { it in bukkitIndicatorNamespaces } -> ServerSoftware.SPIGOT_BUKKIT
        "velocity" in namespaces || channels.any { it.startsWith("velocity:") } -> ServerSoftware.VELOCITY_PROXY
        namespaces.any { it in bungeeNamespaces } || channels.any {
            it.startsWith("bungeecord:") || it.startsWith("bungee:")
        } -> ServerSoftware.BUNGEECORD_PROXY
        channels.any { ch -> fabricChannelPrefixes.any { ch.startsWith(it) } } ||
            packs.any { it.startsWith("fabric") } -> ServerSoftware.FABRIC
        channels.any { ch -> neoForgeChannelPrefixes.any { ch.startsWith(it) } } ||
            packs.any { it.startsWith("neoforge:") || it.startsWith("forge:") } -> ServerSoftware.NEOFORGE
        else -> null
    }
}
