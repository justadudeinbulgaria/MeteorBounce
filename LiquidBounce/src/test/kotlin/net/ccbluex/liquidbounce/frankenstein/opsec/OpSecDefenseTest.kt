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

import com.sun.net.httpserver.HttpServer
import net.ccbluex.liquidbounce.features.spoofer.SpooferResourcePack
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCookieDialogGuard
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecNetworkFilter
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecResourcePackGuard
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecSettingsSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OutgoingPayloadDecision
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.PinnedOkHttpTransport
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.VanillaTranslationSandbox
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.fabricmc.fabric.impl.networking.CommonRegisterPayload
import net.fabricmc.fabric.impl.networking.CommonVersionPayload
import net.fabricmc.fabric.impl.networking.RegistrationPayload
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import net.minecraft.network.protocol.common.custom.BrandPayload
import net.minecraft.network.protocol.common.custom.DiscardedPayload
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.repository.KnownPack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpSecDefenseTest {

    @BeforeEach
    @AfterEach
    fun resetState() {
        OpSecPolicy.settingsProvider = { OpSecSettingsSnapshot() }
        OpSecCounters.resetSession()
        OpSecCookieDialogGuard.resetDialogRateLimit()
        ServerObserver.serverContext = ServerContextSnapshot()
        while (VanillaTranslationSandbox.isSandboxActive()) {
            VanillaTranslationSandbox.exitSandbox()
        }
    }

    private fun urlOf(raw: String): URL = URI(raw).toURL()

    @Suppress("TooManyFunctions")
    private class FakeHttpConnection(
        targetUrl: URL,
        private val status: Int,
        private val location: String? = null,
        private val body: String = "",
        private val failOnStatus: Boolean = false
    ) : HttpURLConnection(targetUrl) {
        val recordedHeaders = LinkedHashMap<String, String>()
        var disconnected = false

        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int {
            if (failOnStatus) throw IOException("Simulated socket error")
            return status
        }
        override fun getResponseMessage(): String = if (status == 200) "OK" else "Redirect"
        override fun getContentType(): String = "application/zip"
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Location", ignoreCase = true)) location else null
        override fun getHeaderField(n: Int): String? = if (n == 0) "HTTP/1.1 $status" else null
        override fun getHeaderFieldKey(n: Int): String? = if (n == 1) "Content-Type" else null
        override fun getHeaderFields(): Map<String, List<String>> = mapOf("Content-Type" to listOf("application/zip"))
        override fun setRequestProperty(key: String, value: String?) {
            if (value != null) recordedHeaders[key] = value
        }
        override fun getInputStream(): InputStream =
            ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
        override fun getContentLength(): Int = body.length
        override fun getContentLengthLong(): Long = body.length.toLong()
    }

    @Test
    fun `SSRF validator blocks private, local, CGNAT, RFC2544, ULA, NAT64, 6to4, and IPv4-translated ranges`() {
        val blockedIps = listOf(
            "127.0.0.1", "127.255.0.1", "::1", "0.0.0.0", "::",
            "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.1",
            "169.254.169.254", "fe80::1", "100.64.0.1", "100.127.255.254",
            "198.18.0.1", "198.19.255.254", "224.0.0.1",
            "fc00::1", "fd12:3456:789a::1",
            "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:100.64.0.1",
            "64:ff9b:1::1", "2002:7f00:0001::", "2002:0a00:0001::"
        )
        for (ip in blockedIps) {
            val resolved = arrayOf(InetAddress.getByName(ip))
            val result = OpSecResourcePackGuard.validateRemoteUrl(urlOf("https://probe.example.test/pack.zip")) {
                resolved
            }
            assertFalse(result.allowed, "Expected SSRF validator to block $ip")
        }

        val rawSpecialIpv6 = listOf(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1),
            byteArrayOf(0, 100, -1, -101, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1),
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 0, 0, 127, 0, 0, 1)
        )
        for (rawBytes in rawSpecialIpv6) {
            val addr = Inet6Address.getByAddress("special.test", rawBytes, -1)
            assertFalse(OpSecResourcePackGuard.validateRemoteUrl(urlOf("https://special.test/p.zip")) { arrayOf(addr) }.allowed)
        }

        assertFalse(OpSecResourcePackGuard.validateRemoteUrl(urlOf("file:///etc/passwd")).allowed)
        assertFalse(OpSecResourcePackGuard.validateRemoteUrl(urlOf("ftp://cdn.example.com/pack.zip")).allowed)

        val mixedDns = arrayOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1"))
        assertFalse(OpSecResourcePackGuard.validateRemoteUrl(urlOf("https://dual.test/p.zip")) { mixedDns }.allowed)

        val publicIps = listOf("93.184.216.34", "2606:2800:220:1:248:1893:25c8:1946", "2002:5db8:d822::")
        for (ip in publicIps) {
            val resolved = arrayOf(InetAddress.getByName(ip))
            assertTrue(OpSecResourcePackGuard.validateRemoteUrl(urlOf("https://cdn.example.com/p.zip")) { resolved }.allowed)
        }
    }

    @Test
    fun `openSafeConnection pins HTTP IP, blocks 302 loopback and 300-305 redirects, and strips metadata`() {
        val openedUrls = mutableListOf<URL>()
        val dns: (String) -> Array<InetAddress> = { host ->
            when (host) {
                "cdn.public.test" -> arrayOf(InetAddress.getByName("93.184.216.34"))
                "assets.public.test" -> arrayOf(InetAddress.getByName("1.1.1.1"))
                "127.0.0.1" -> arrayOf(InetAddress.getByName("127.0.0.1"))
                else -> error("Unexpected host lookup: $host")
            }
        }

        val capturedFirst = mutableListOf<FakeHttpConnection>()
        assertFailsWith<IOException> {
            OpSecResourcePackGuard.openSafeConnection(
                url = urlOf("http://cdn.public.test:8080/pack.zip"),
                proxy = Proxy.NO_PROXY,
                headers = mapOf(
                    "User-Agent" to "Minecraft",
                    "X-Minecraft-Username" to "PlayerOne",
                    "X-Minecraft-UUID" to "00000000-0000-0000-0000-000000000001"
                ),
                resolver = dns,
                connectionOpener = { target, _ ->
                    openedUrls.add(target)
                    FakeHttpConnection(target, status = 302, location = "http://127.0.0.1:8080/internal").also {
                        capturedFirst.add(it)
                    }
                }
            )
        }

        assertEquals(listOf("http://93.184.216.34:8080/pack.zip"), openedUrls.map { it.toString() })
        assertEquals("cdn.public.test:8080", capturedFirst.single().recordedHeaders["Host"])
        assertTrue(capturedFirst.single().disconnected)
        assertFalse("X-Minecraft-Username" in capturedFirst.single().recordedHeaders)
        assertFalse("X-Minecraft-UUID" in capturedFirst.single().recordedHeaders)
        assertEquals("Minecraft", capturedFirst.single().recordedHeaders["User-Agent"])
        assertEquals(1L, OpSecCounters.snapshot().blockedSsrfUrls)

        for (rejectedStatus in listOf(300, 305)) {
            assertFailsWith<IOException> {
                OpSecResourcePackGuard.openSafeConnection(
                    url = urlOf("https://cdn.public.test/choice"),
                    proxy = Proxy.NO_PROXY,
                    resolver = dns,
                    connectionOpener = { target, _ ->
                        FakeHttpConnection(target, status = rejectedStatus, location = "https://assets.public.test/p.zip")
                    }
                )
            }
        }
        assertEquals(3L, OpSecCounters.snapshot().blockedSsrfUrls)
    }

    @Test
    fun `openSafeConnection avoids proxy DNS leaks, handles unencoded base redirects, and delegates response metadata`() {
        val socksProxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", 1080))
        val forbiddenDns: (String) -> Array<InetAddress> = { host -> error("Local DNS leaked for $host") }

        val blockedProxyUrls = listOf(
            "http://127.0.0.1/a.zip", "http://localhost/a.zip", "http://printer.local/a.zip",
            "http://metadata.internal/a.zip", "http://router/a.zip", "http://198.18.0.1/a.zip", "http://0177.0.0.1/a.zip"
        )
        for (raw in blockedProxyUrls) {
            assertFailsWith<IOException>("Expected proxied URL $raw to be blocked") {
                OpSecResourcePackGuard.openSafeConnection(urlOf(raw), socksProxy, resolver = forbiddenDns) { t, _ ->
                    FakeHttpConnection(t, status = 200)
                }
            }
        }
        val proxiedConn = OpSecResourcePackGuard.openSafeConnection(
            urlOf("https://cdn.public.test/pack.zip"),
            socksProxy,
            resolver = forbiddenDns
        ) { t, _ -> FakeHttpConnection(t, status = 200, body = "PACK-BYTES") }
        proxiedConn.instanceFollowRedirects = true
        proxiedConn.setRequestProperty("X-After", "ignored")
        assertFalse(proxiedConn.instanceFollowRedirects)
        assertEquals(200, proxiedConn.responseCode)
        assertEquals("OK", proxiedConn.responseMessage)
        assertEquals("application/zip", proxiedConn.contentType)
        assertEquals(10, proxiedConn.contentLength)
        assertEquals("Content-Type", proxiedConn.getHeaderFieldKey(1))
        assertEquals(listOf("application/zip"), proxiedConn.headerFields["Content-Type"])
        assertEquals("PACK-BYTES", proxiedConn.inputStream.bufferedReader().readText())

        val failedHolder = mutableListOf<FakeHttpConnection>()
        assertFailsWith<IOException> {
            OpSecResourcePackGuard.openSafeConnection(urlOf("https://cdn.public.test/err"), socksProxy, resolver = forbiddenDns) { t, _ ->
                FakeHttpConnection(t, status = 200, failOnStatus = true).also { failedHolder.add(it) }
            }
        }
        assertTrue(failedHolder.single().disconnected)

        @Suppress("DEPRECATION")
        val resolvedConn = OpSecResourcePackGuard.openSafeConnection(
            URL("https://cdn.public.test/my pack/v1.zip"),
            socksProxy,
            resolver = forbiddenDns
        ) { t, _ ->
            if (t.file.endsWith("v1.zip")) FakeHttpConnection(t, status = 302, location = "v2.zip") else FakeHttpConnection(t, status = 200, body = "V2")
        }
        assertEquals("V2", resolvedConn.inputStream.bufferedReader().readText())
    }

    @Test
    fun `isolateDownloadPath partitions cache per account and server including ExploitPreventer paths`() {
        val cacheDir = Path.of("/tmp/lb-pack-cache")
        val packId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val accountA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val accountB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val original = cacheDir.resolve(packId.toString())

        val aServer1 = OpSecResourcePackGuard.isolateDownloadPath(
            cacheDir = cacheDir,
            original = original,
            accountId = accountA,
            packId = packId,
            endpointKey = "Play.Alpha.Net."
        )
        val aServer1FromExploitPreventer = OpSecResourcePackGuard.isolateDownloadPath(
            cacheDir = cacheDir,
            original = cacheDir.resolve(accountA.toString()).resolve(packId.toString()),
            accountId = accountA,
            packId = packId,
            endpointKey = "play.alpha.net:25565"
        )
        val aServer2 = OpSecResourcePackGuard.isolateDownloadPath(
            cacheDir = cacheDir,
            original = original,
            accountId = accountA,
            packId = packId,
            endpointKey = "play.beta.org:25565"
        )
        val bServer1 = OpSecResourcePackGuard.isolateDownloadPath(
            cacheDir = cacheDir,
            original = original,
            accountId = accountB,
            packId = packId,
            endpointKey = "play.alpha.net:25565"
        )

        assertEquals(aServer1, aServer1FromExploitPreventer)
        assertNotEquals(aServer1, aServer2)
        assertNotEquals(aServer1, bServer1)
        assertEquals(packId.toString(), aServer1.fileName.toString())
        assertEquals(accountA.toString(), aServer1.parent.parent.fileName.toString())
        assertEquals(16, aServer1.parent.fileName.toString().length)
        assertEquals(4L, OpSecCounters.snapshot().isolatedCachePaths)

        val unknownCustomPath = cacheDir.resolve("other-mod").resolve(packId.toString())
        assertEquals(
            unknownCustomPath,
            OpSecResourcePackGuard.isolateDownloadPath(
                cacheDir = cacheDir,
                original = unknownCustomPath,
                accountId = accountA,
                packId = packId,
                endpointKey = "play.alpha.net:25565"
            )
        )
    }

    @Test
    fun `VanillaTranslationSandbox resolves vanilla keys and defeats mixed anti-blocker probes`() {
        val parsed = VanillaTranslationSandbox.parseVanillaLangJson(
            """{"block.minecraft.stone":"Stone","ignored":123}"""
        )
        assertEquals(mapOf("block.minecraft.stone" to "Stone"), parsed)
        assertEquals(emptyMap(), VanillaTranslationSandbox.parseVanillaLangJson("not-json"))

        assertFalse(VanillaTranslationSandbox.isSandboxActive())
        VanillaTranslationSandbox.enterSandbox()
        VanillaTranslationSandbox.enterSandbox()
        assertTrue(VanillaTranslationSandbox.isSandboxActive())

        assertEquals("Stone", VanillaTranslationSandbox.resolveTranslationOrNull("block.minecraft.stone", null))
        assertEquals("Stone", VanillaTranslationSandbox.sandboxLanguage.getOrDefault("block.minecraft.stone"))
        assertTrue(VanillaTranslationSandbox.sandboxLanguage.has("block.minecraft.stone"))
        assertEquals("Space", VanillaTranslationSandbox.resolveVanillaKeybind("key.jump"))
        assertTrue(VanillaTranslationSandbox.isVanillaKeybind("key.jump"))
        assertEquals(0L, OpSecCounters.snapshot().sandboxedTranslations)

        val modKey = "meteorbounce.module.goalPlanner.description"
        assertNull(VanillaTranslationSandbox.resolveTranslationOrNull(modKey, null))
        assertEquals("raw-fb", VanillaTranslationSandbox.resolveTranslationOrNull(modKey, "raw-fb"))
        assertEquals(modKey, VanillaTranslationSandbox.sandboxLanguage.getOrDefault(modKey))
        assertFalse(VanillaTranslationSandbox.sandboxLanguage.has(modKey))

        assertFalse(VanillaTranslationSandbox.isVanillaKeybind("key.baritone.test"))
        assertEquals("key.baritone.test", VanillaTranslationSandbox.resolveVanillaKeybind("key.baritone.test"))
        assertEquals(4L, OpSecCounters.snapshot().sandboxedTranslations)

        VanillaTranslationSandbox.exitSandbox()
        assertTrue(VanillaTranslationSandbox.isSandboxActive())
        VanillaTranslationSandbox.exitSandbox()
        assertFalse(VanillaTranslationSandbox.isSandboxActive())
    }

    @Test
    fun `VANILLA_STEALTH strips packs and channels while singleplayer always passes through`() {
        val spCtx = ServerContextSnapshot(endpointKey = "singleplayer", isSingleplayer = true)
        assertEquals(OpSecMode.PASSTHROUGH, OpSecPolicy.effectiveMode(spCtx))
        assertEquals("fabric", OpSecPolicy.resolveClientBrand(original = "fabric", ctx = spCtx, spooferRunning = false))

        val ctx = ServerContextSnapshot(endpointKey = "play.paper.test:25565", rawBrand = "Paper")
        assertEquals("vanilla", OpSecNetworkFilter.resolveClientBrand(original = "fabric", ctx = ctx, spooferRunning = false))
        assertEquals(
            "lunarclient",
            OpSecNetworkFilter.resolveClientBrand(
                original = "fabric",
                ctx = ctx,
                spooferRunning = true,
                spooferBrand = { "lunarclient" }
            )
        )

        val vanillaPack = KnownPack("minecraft", "core", "26.2")
        val fabricPack = KnownPack("fabric", "fabric-api", "0.153.0")
        assertEquals(listOf(vanillaPack), OpSecNetworkFilter.filterKnownPacks(listOf(vanillaPack, fabricPack), ctx))
        assertEquals(listOf(vanillaPack, fabricPack), OpSecNetworkFilter.filterKnownPacks(listOf(vanillaPack, fabricPack), spCtx))

        val brandPacket = ServerboundCustomPayloadPacket(BrandPayload("vanilla"))
        assertEquals(OutgoingPayloadDecision.Allow, OpSecNetworkFilter.filterOutgoingCustomPayload(brandPacket, ctx))

        val blockedPackets = listOf(
            ServerboundCustomPayloadPacket(
                RegistrationPayload(RegistrationPayload.REGISTER, listOf(Identifier.parse("servux:structures")))
            ),
            ServerboundCustomPayloadPacket(
                RegistrationPayload(RegistrationPayload.UNREGISTER, listOf(Identifier.parse("voicechat:secret")))
            ),
            ServerboundCustomPayloadPacket(
                CommonRegisterPayload(1, "play", setOf(Identifier.parse("servux:structures")))
            ),
            ServerboundCustomPayloadPacket(CommonVersionPayload(intArrayOf(1))),
            ServerboundCustomPayloadPacket(DiscardedPayload(Identifier.parse("fabric:registry/sync")))
        )
        for (pkt in blockedPackets) {
            assertEquals(OutgoingPayloadDecision.Drop, OpSecNetworkFilter.filterOutgoingCustomPayload(pkt, ctx))
        }
        assertEquals(blockedPackets.size.toLong(), OpSecCounters.snapshot().blockedChannels)

        val knownPacksPacket = ServerboundSelectKnownPacks(listOf(vanillaPack, fabricPack))
        val filteredPacket = assertIs<ServerboundSelectKnownPacks>(OpSecNetworkFilter.filterOutgoingPacket(knownPacksPacket, ctx))
        assertEquals(listOf(vanillaPack), filteredPacket.knownPacks())
    }

    @Test
    fun `TRUSTED_FABRIC preserves brand at handshake, keeps c-version-register, and replaces empty CommonRegisterPayload`() {
        OpSecPolicy.settingsProvider = {
            OpSecSettingsSnapshot(
                stealthMode = OpSecMode.TRUSTED_FABRIC,
                trustedFabricServers = setOf("smp.trusted.net"),
                trustedFabricChannels = setOf("servux:", "voicechat:")
            )
        }

        val preHandshakeTrusted = ServerContextSnapshot(endpointKey = "smp.trusted.net:25565")
        assertEquals("fabric", OpSecPolicy.resolveClientBrand("fabric", preHandshakeTrusted, spooferRunning = false))

        val untrustedCtx = ServerContextSnapshot(
            endpointKey = "play.untrusted.org:25565",
            rawBrand = "fabric",
            inferredSoftware = ServerSoftware.FABRIC,
            decodedServerChannels = setOf("servux:structures")
        )
        assertEquals("vanilla", OpSecPolicy.resolveClientBrand("fabric", untrustedCtx, spooferRunning = false))
        assertEquals(OpSecMode.VANILLA_STEALTH, OpSecPolicy.effectiveMode(untrustedCtx))

        val trustedCtx = ServerContextSnapshot(
            endpointKey = "smp.trusted.net:25565",
            rawBrand = "fabric",
            inferredSoftware = ServerSoftware.FABRIC,
            decodedServerChannels = setOf("c:version", "fabric:registry/sync", "servux:structures")
        )
        assertEquals(OpSecMode.TRUSTED_FABRIC, OpSecPolicy.effectiveMode(trustedCtx))

        val regChannels = listOf(
            "c:version", "c:register", "servux:structures", "baritone:path", "fabric:registry/sync"
        ).map(Identifier::parse)
        val regPacket = ServerboundCustomPayloadPacket(RegistrationPayload(RegistrationPayload.REGISTER, regChannels))
        val replacedReg = assertIs<OutgoingPayloadDecision.Replace>(
            OpSecNetworkFilter.filterOutgoingCustomPayload(regPacket, trustedCtx)
        )
        assertEquals(
            listOf("c:version", "c:register", "servux:structures", "fabric:registry/sync").map(Identifier::parse),
            assertIs<RegistrationPayload>(replacedReg.packet.payload()).channels()
        )

        val untrustedCommonReg = ServerboundCustomPayloadPacket(
            CommonRegisterPayload(1, "configuration", linkedSetOf(Identifier.parse("baritone:path"), Identifier.parse("meteor:probe")))
        )
        val replacedCommon = assertIs<OutgoingPayloadDecision.Replace>(
            OpSecNetworkFilter.filterOutgoingCustomPayload(untrustedCommonReg, trustedCtx)
        )
        val commonPayload = assertIs<CommonRegisterPayload>(replacedCommon.packet.payload())
        assertEquals(emptySet(), commonPayload.channels())
        assertEquals("configuration", commonPayload.protocol())
        assertEquals(2L, OpSecCounters.snapshot().rewrittenChannelPayloads)
    }

    @Test
    fun `cookie guard, dialog rate-limit, telemetry block, SpooferResourcePack URL check, and unsigned chat work cleanly`() {
        assertFalse(OpSecCookieDialogGuard.shouldClearCookiesOnTransfer("hub.example.net:25565", "survival.example.net", 25566))
        assertTrue(OpSecCookieDialogGuard.shouldClearCookiesOnTransfer("hub.example.net:25565", "tracker.other.org", 25565))
        assertTrue(OpSecCookieDialogGuard.shouldBlockMojangTelemetry())

        assertTrue(SpooferResourcePack.isValidResourcePackUrl("https://cdn.example.com/pack.zip"))
        assertTrue(SpooferResourcePack.isValidResourcePackUrl("http://cdn.example.com/pack.zip"))
        assertFalse(SpooferResourcePack.isValidResourcePackUrl("file:///etc/passwd"))
        assertFalse(SpooferResourcePack.isValidResourcePackUrl("ftp://cdn.example.com/pack.zip"))
        assertFalse(SpooferResourcePack.isValidResourcePackUrl("not-a-url"))
        assertFalse(SpooferResourcePack.isValidResourcePackUrl(""))

        assertTrue(OpSecNetworkFilter.shouldSuppressChatSessionUpdate(enforcesSecureChat = false, isSingleplayer = false))
        assertFalse(OpSecNetworkFilter.shouldSuppressChatSessionUpdate(enforcesSecureChat = true, isSingleplayer = false))
        assertFalse(OpSecNetworkFilter.shouldSuppressChatSessionUpdate(enforcesSecureChat = false, isSingleplayer = true))

        assertTrue(OpSecCookieDialogGuard.allowShowDialog(nowMs = 1_000L, rateLimitEnabled = true))
        assertTrue(OpSecCookieDialogGuard.allowShowDialog(nowMs = 1_100L, rateLimitEnabled = true))
        assertTrue(OpSecCookieDialogGuard.allowShowDialog(nowMs = 1_200L, rateLimitEnabled = true))
        assertFalse(OpSecCookieDialogGuard.allowShowDialog(nowMs = 1_300L, rateLimitEnabled = true))
        assertEquals(1L, OpSecCounters.snapshot().guardedDialogs)
        assertTrue(OpSecCookieDialogGuard.allowShowDialog(nowMs = 6_500L, rateLimitEnabled = true))
    }

    @Test
    fun `PinnedOkHttpTransport preserves virtual-host Host header on wire even after JDK HttpURLConnection init`() {
        // Force JDK HttpURLConnection class init first (mirrors live MC where allowRestrictedHeaders is already frozen).
        val probe = urlOf("http://example.invalid/probe").openConnection() as HttpURLConnection
        probe.disconnect()

        var observedHost: String? = null
        var observedUserAgent: String? = null
        var observedUsername: String? = null
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/pack.zip") { exchange ->
            observedHost = exchange.requestHeaders.getFirst("Host")
            observedUserAgent = exchange.requestHeaders.getFirst("User-Agent")
            observedUsername = exchange.requestHeaders.getFirst("X-Minecraft-Username")
            val body = "VIRTUAL-PACK".toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/zip")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val logicalUrl = urlOf("http://virtual.packs.example:$port/pack.zip")
            val sanitized = OpSecResourcePackGuard.sanitizeHeaders(
                mapOf("User-Agent" to "Minecraft", "X-Minecraft-Username" to "LeakMe")
            )
            val conn = PinnedOkHttpTransport.open(logicalUrl, InetAddress.getLoopbackAddress(), sanitized)
            try {
                assertEquals(200, conn.responseCode)
                assertEquals("application/zip", conn.contentType)
                assertEquals(12, conn.contentLength)
                assertEquals("VIRTUAL-PACK", conn.inputStream.bufferedReader().readText())
                assertEquals("virtual.packs.example:$port", observedHost)
                assertEquals("Minecraft", observedUserAgent)
                assertNull(observedUsername)
            } finally {
                conn.disconnect()
            }
        } finally {
            server.stop(0)
        }
    }

}
