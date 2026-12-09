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
package net.ccbluex.liquidbounce.features.misc.proxy

import com.google.gson.Gson
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.socket.nio.NioDatagramChannel
import net.ccbluex.liquidbounce.api.thirdparty.IpInfoApi
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.toRestJson
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import okhttp3.Address
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

private const val REMOTE_TEST_DOMAIN = "remote-dns.test.invalid"
private const val PROBE_WAIT_TIMEOUT_SECONDS = 12L
private const val SOCKS5_VERSION = 0x05
private const val SOCKS5_ATYP_IPV4 = 0x01
private const val SOCKS5_ATYP_DOMAIN = 0x03
private const val SOCKS5_METHOD_NONE = 0x00
private const val SOCKS5_METHOD_USERPASS = 0x02

class ProxyManagerAndRoutingTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrapMinecraft() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    @AfterEach
    fun resetProxyManagerState() {
        ProxyManager.proxy = Proxy.NONE
        ProxyManager.clearProxiesForTest()
        ProxyManager.proxyServerListPings = true
        ProxyManager.allowDirectBedrockBypass = false
        ProxyManager.lookupIpInfo = false
        ProxyManager.probeTarget = ""
        ProxyManager.bedrockTargetDetector = { false }
        ProxyManager.autoDetectTargetDetector = { false }
        ProxyManager.onProxyChanged = null
        ProxyManager.clearSessionBypass()
        ProxyManager.clientConnections.clear()
        while (ProxyManager.isCurrentConnectBypassed()) {
            ProxyManager.exitConnectBypass()
        }
    }

    @Test
    fun `Proxy parse handles all supported schemes, credential formats, and IPv6`() {
        val defaultSocks5 = Proxy.parse("198.51.100.5:1080")
        assertEquals(Proxy.Type.SOCKS5, defaultSocks5.type)
        assertEquals("198.51.100.5", defaultSocks5.host)
        assertEquals(1080, defaultSocks5.port)
        assertNull(defaultSocks5.credentials)
        assertTrue(defaultSocks5.effectiveResolveDnsRemotely)

        val socks4 = Proxy.parse("socks4://alice@198.51.100.6:1080")
        assertEquals(Proxy.Type.SOCKS4, socks4.type)
        assertEquals("alice", socks4.credentials?.username)
        assertEquals(false, socks4.resolveDnsRemotely)
        assertFalse(socks4.effectiveResolveDnsRemotely)

        val socks5h = Proxy.parse("socks5h://user:p@ss@proxy.example.net:1085/")
        assertEquals(Proxy.Type.SOCKS5, socks5h.type)
        assertEquals("proxy.example.net", socks5h.host)
        assertEquals(1085, socks5h.port)
        assertEquals("user", socks5h.credentials?.username)
        assertEquals("p@ss", socks5h.credentials?.password)
        assertTrue(socks5h.effectiveResolveDnsRemotely)

        val httpProxy = Proxy.parse("http://proxy.example.net:8080:bob:secret99")
        assertEquals(Proxy.Type.HTTP, httpProxy.type)
        assertEquals("proxy.example.net", httpProxy.host)
        assertEquals(8080, httpProxy.port)
        assertEquals("bob", httpProxy.credentials?.username)
        assertEquals("secret99", httpProxy.credentials?.password)

        val httpsUserFirst = Proxy.parse("https://carol:pw123:proxy2.example.net:3128")
        assertEquals(Proxy.Type.HTTP, httpsUserFirst.type)
        assertEquals("proxy2.example.net", httpsUserFirst.host)
        assertEquals(3128, httpsUserFirst.port)
        assertEquals("carol", httpsUserFirst.credentials?.username)
        assertEquals("pw123", httpsUserFirst.credentials?.password)

        val ipv6 = Proxy.parse("socks5://[::1]:1080")
        assertEquals("::1", ipv6.host)
        assertEquals(1080, ipv6.port)
        assertNull(ipv6.credentials)

        val ipv6WithAuth = Proxy.parse("http://u1:p1@[2001:db8::1]:8080")
        assertEquals("2001:db8::1", ipv6WithAuth.host)
        assertEquals(8080, ipv6WithAuth.port)
        assertEquals("u1", ipv6WithAuth.credentials?.username)
        assertEquals("p1", ipv6WithAuth.credentials?.password)
    }

    @Test
    fun `Proxy parse rejects invalid ports, blank hosts, and unknown schemes`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "example.com:0",
            "example.com:-1",
            "example.com:65536",
            "example.com:abc",
            ":1080",
            "ftp://example.com:21",
            "bad host.com:1080",
            "::1:1080",
            "[::1]",
        )
        for (input in invalidInputs) {
            assertThrows(IllegalArgumentException::class.java, { Proxy.parse(input) }, "Expected rejection for '$input'")
        }

        // Parse error messages must never echo raw input tokens that could contain passwords
        val secretPortError = assertThrows(IllegalArgumentException::class.java) {
            Proxy.parse("user:SuperSecretPass999")
        }
        assertFalse("SuperSecretPass999" in secretPortError.message.orEmpty())

        val secretSchemeError = assertThrows(IllegalArgumentException::class.java) {
            Proxy.parse("SecretSchemeToken://example.com:1080")
        }
        assertFalse("SecretSchemeToken" in secretSchemeError.message.orEmpty())
    }

    @Test
    fun `credentials are redacted in toString, ProxySessionSnapshot, WebSocket events, and REST JSON`() {
        val secretUser = "secret_operator_user"
        val secretPass = "UltraSecretPassword!987"
        val proxy = Proxy(
            host = "198.51.100.42",
            port = 8080,
            credentials = Proxy.Credentials(secretUser, secretPass),
            type = Proxy.Type.HTTP,
            forwardAuthentication = true,
            resolveDnsRemotely = true,
            ipInfo = IpInfoApi.IpData(
                ip = "198.51.100.42",
                hostname = null,
                city = "Frankfurt",
                region = "HE",
                country = "DE",
                loc = null,
                org = "TestOrg",
                postal = null,
                timezone = null,
            ),
            lastPingMs = 37L,
        )

        assertFalse(secretPass in proxy.credentials.toString())
        assertFalse(secretUser in proxy.credentials.toString())
        assertFalse(secretPass in proxy.toString())
        assertFalse(secretUser in proxy.toString())

        val snapshot = proxy.toSessionSnapshot()
        assertTrue(snapshot.active)
        assertFalse(snapshot.bypassed)
        assertEquals("HTTP", snapshot.type)
        assertEquals("198.51.100.42", snapshot.host)
        assertEquals(8080, snapshot.port)
        assertTrue(snapshot.remoteDns)
        assertEquals("DE", snapshot.country)
        assertEquals(37L, snapshot.pingMs)
        assertFalse(secretPass in snapshot.toString())
        assertFalse(secretUser in snapshot.toString())

        val wsJson = interopGson.toJson(ProxyCheckResultEvent(proxy = proxy))
        assertFalse(secretPass in wsJson, "WebSocket event JSON must exclude raw password")
        assertFalse(secretUser in wsJson, "WebSocket event JSON must exclude credentials field")

        val restListJson = proxy.toRestJson(id = 0, includeUsername = true).toString()
        assertFalse(secretPass in restListJson, "REST proxy list JSON must never include password")
        assertTrue("\"hasCredentials\":true" in restListJson)
        assertTrue(secretUser in restListJson)

        val restStatusJson = proxy.toRestJson(id = 0, includeUsername = false).toString()
        assertFalse(secretPass in restStatusJson)
        assertFalse(secretUser in restStatusJson)

        val authHeader = proxy.httpProxyAuthorizationHeader()
        assertNotNull(authHeader)
        assertTrue(authHeader!!.startsWith("Basic "))
        val decoded = String(Base64.getDecoder().decode(authHeader.removePrefix("Basic ")), StandardCharsets.UTF_8)
        assertEquals("$secretUser:$secretPass", decoded)
    }

    @Test
    fun `Bedrock policy enforces fail-closed default and opt-in bypass reporting`() {
        val activeProxy = Proxy(
            host = "198.51.100.77",
            port = 1080,
            type = Proxy.Type.SOCKS5,
            forwardAuthentication = true,
            resolveDnsRemotely = true,
        )
        ProxyManager.proxy = activeProxy
        ProxyManager.bedrockTargetDetector = { true }

        // Default: fail closed
        ProxyManager.allowDirectBedrockBypass = false
        assertEquals(ProxyManager.BedrockProxyPolicy.FAIL_CLOSED_BEDROCK, ProxyManager.evaluateBedrockPolicy(null))
        assertFalse(ProxyManager.shouldResolveDnsRemotely(null))
        assertFalse(ProxyManager.shouldProxyServerListPing(null))

        // Opt-in bypass: reports Bypassed (Bedrock UDP) and disables activeJavaProxy/authJavaProxy
        ProxyManager.allowDirectBedrockBypass = true
        assertEquals(ProxyManager.BedrockProxyPolicy.BYPASS_BEDROCK, ProxyManager.evaluateBedrockPolicy(null))
        assertFalse(ProxyManager.shouldResolveDnsRemotely(null))
        assertFalse(ProxyManager.shouldProxyServerListPing(null))

        ProxyManager.markSessionBypass("Bedrock UDP")
        val bypassedSnapshot = ProxyManager.sessionSnapshot()
        assertFalse(bypassedSnapshot.active)
        assertTrue(bypassedSnapshot.bypassed)
        assertEquals("Bedrock UDP", bypassedSnapshot.bypassReason)
        assertEquals(java.net.Proxy.NO_PROXY, ProxyManager.activeJavaProxy())
        assertNull(ProxyManager.authJavaProxy())
    }

    @Test
    fun `pipeline handler guards local, duplicate, bypassed, and DatagramChannel connections`() {
        ProxyManager.proxy = Proxy(host = "127.0.0.1", port = 1080, type = Proxy.Type.SOCKS5)

        val tcpChannel = EmbeddedChannel()
        try {
            assertFalse(ProxyManager.applyProxyToPipeline(tcpChannel.pipeline(), local = true))
            assertNull(tcpChannel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))

            assertTrue(ProxyManager.applyProxyToPipeline(tcpChannel.pipeline(), local = false))
            assertNotNull(tcpChannel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))

            // Duplicate check should not override existing handler
            assertFalse(ProxyManager.applyProxyToPipeline(tcpChannel.pipeline(), local = false))
        } finally {
            runCatching { tcpChannel.pipeline().remove(ProxyManager.PROXY_HANDLER_NAME) }
            runCatching { tcpChannel.finishAndReleaseAll() }
        }

        val skippedChannel = EmbeddedChannel()
        try {
            skippedChannel.attr(ProxyManager.SKIP_PROXY_ATTR).set(true)
            assertFalse(ProxyManager.applyProxyToPipeline(skippedChannel.pipeline(), local = false))
            assertNull(skippedChannel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))
        } finally {
            skippedChannel.finishAndReleaseAll()
        }

        val udpChannel = NioDatagramChannel()
        try {
            assertTrue(ProxyManager.isNonTcpChannel(udpChannel))
            assertFalse(ProxyManager.applyProxyToPipeline(udpChannel.pipeline(), local = false))
            assertNull(udpChannel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))
        } finally {
            runCatching { udpChannel.unsafe().closeForcibly() }
        }
    }

    @Test
    fun `connection ticker keeps connected channels and prunes disconnected channels`() {
        val openConn = Connection(PacketFlow.CLIENTBOUND)
        val openChannel = EmbeddedChannel(openConn)
        val closedConn = Connection(PacketFlow.CLIENTBOUND)

        try {
            assertTrue(openConn.isConnected)
            assertFalse(closedConn.isConnected)

            ProxyManager.addClientConnection(openConn)
            ProxyManager.addClientConnection(closedConn)

            ProxyManager.tickClientConnections()

            assertEquals(1, ProxyManager.clientConnections.size)
            assertTrue(openConn in ProxyManager.clientConnections)
            assertFalse(closedConn in ProxyManager.clientConnections)

            openChannel.close().syncUninterruptibly()
            assertFalse(openConn.isConnected)

            ProxyManager.tickClientConnections()
            assertTrue(ProxyManager.clientConnections.isEmpty())
        } finally {
            if (openChannel.isOpen) {
                openChannel.finishAndReleaseAll()
            }
        }
    }

    @Test
    fun `unresolvedServerAddress exposes host without local DNS lookup`() {
        val resolved = ProxyManager.unresolvedServerAddress(REMOTE_TEST_DOMAIN, 25565)
        assertTrue(resolved.asInetSocketAddress().isUnresolved)
        assertEquals(REMOTE_TEST_DOMAIN, resolved.hostName)
        assertEquals(REMOTE_TEST_DOMAIN, resolved.hostIp)
        assertEquals(25565, resolved.port)
    }

    @Test
    fun `live in-process SOCKS5 no-auth and RFC 1929 auth routing with remote DNS ATYP=0x03`() {
        MockMinecraftSlpServer().use { slpServer ->
            MiniSocks5ProxyServer(requiredUser = null, requiredPass = null).use { noAuthSocks ->
                val proxy = Proxy(
                    host = "127.0.0.1",
                    port = noAuthSocks.port,
                    type = Proxy.Type.SOCKS5,
                    resolveDnsRemotely = true,
                )
                val checked = runProxyCheckBlocking(proxy, REMOTE_TEST_DOMAIN, slpServer.port)
                assertNotNull(checked.lastPingMs)
                assertTrue(checked.lastPingMs!! >= 0L)
                assertEquals(SOCKS5_ATYP_DOMAIN, noAuthSocks.lastAtyp.get(), "SOCKS5 must send ATYP=0x03 DOMAINNAME")
                assertEquals(REMOTE_TEST_DOMAIN, noAuthSocks.lastHost.get())
                assertEquals(slpServer.port, noAuthSocks.lastPort.get())
                assertTrue(ProxyManager.clientConnections.isEmpty(), "Validator must not leak connections")
            }

            MiniSocks5ProxyServer(requiredUser = "pilot", requiredPass = "cosmos42").use { authSocks ->
                val validProxy = Proxy(
                    host = "127.0.0.1",
                    port = authSocks.port,
                    credentials = Proxy.Credentials("pilot", "cosmos42"),
                    type = Proxy.Type.SOCKS5,
                    resolveDnsRemotely = true,
                )
                val checked = runProxyCheckBlocking(validProxy, REMOTE_TEST_DOMAIN, slpServer.port)
                assertNotNull(checked.lastPingMs)
                assertEquals(SOCKS5_ATYP_DOMAIN, authSocks.lastAtyp.get())
                assertEquals(REMOTE_TEST_DOMAIN, authSocks.lastHost.get())
                assertTrue(ProxyManager.clientConnections.isEmpty())

                // Wrong password fails cleanly with auth error
                val badAuthProxy = Proxy(
                    host = "127.0.0.1",
                    port = authSocks.port,
                    credentials = Proxy.Credentials("pilot", "wrongpass"),
                    type = Proxy.Type.SOCKS5,
                    resolveDnsRemotely = true,
                )
                val failure = runProxyCheckExpectingFailure(badAuthProxy, REMOTE_TEST_DOMAIN, slpServer.port)
                assertTrue(
                    failure.message.orEmpty().contains("Proxy auth failed", ignoreCase = true),
                    "Expected auth failure, got: ${failure.message}",
                )
                assertFalse("wrongpass" in failure.message.orEmpty())
                assertTrue(ProxyManager.clientConnections.isEmpty())
            }
        }
    }

    @Test
    fun `live in-process HTTP CONNECT routing succeeds and rejects bad credentials or closed ports`() {
        MockMinecraftSlpServer().use { slpServer ->
            MiniHttpConnectProxyServer(requiredUser = "httpuser", requiredPass = "httppass").use { httpProxyServer ->
                val validHttpProxy = Proxy(
                    host = "127.0.0.1",
                    port = httpProxyServer.port,
                    credentials = Proxy.Credentials("httpuser", "httppass"),
                    type = Proxy.Type.HTTP,
                    resolveDnsRemotely = true,
                )
                val checked = runProxyCheckBlocking(validHttpProxy, REMOTE_TEST_DOMAIN, slpServer.port)
                assertNotNull(checked.lastPingMs)
                assertEquals("$REMOTE_TEST_DOMAIN:${slpServer.port}", httpProxyServer.lastConnectTarget.get())
                assertTrue(ProxyManager.clientConnections.isEmpty())

                val badHttpProxy = Proxy(
                    host = "127.0.0.1",
                    port = httpProxyServer.port,
                    credentials = Proxy.Credentials("httpuser", "wrong"),
                    type = Proxy.Type.HTTP,
                    resolveDnsRemotely = true,
                )
                val authFailure = runProxyCheckExpectingFailure(badHttpProxy, REMOTE_TEST_DOMAIN, slpServer.port)
                assertTrue(
                    authFailure.message.orEmpty().contains("Proxy auth failed", ignoreCase = true),
                    "Expected HTTP 407 auth failure, got: ${authFailure.message}",
                )
                assertTrue(ProxyManager.clientConnections.isEmpty())

                val closedPort = allocateUnusedClosedPort()
                val unreachableFailure = runProxyCheckExpectingFailure(validHttpProxy, "127.0.0.1", closedPort)
                assertTrue(
                    unreachableFailure.message.orEmpty().contains("Target unreachable", ignoreCase = true),
                    "Expected unreachable target error, got: ${unreachableFailure.message}",
                )
                assertTrue(ProxyManager.clientConnections.isEmpty())
            }
        }
    }

    @Test
    fun `Auto Detect proxy block policy prevents direct socket leak when proxy is active`() {
        val activeProxy = Proxy(host = "198.51.100.88", port = 1080, type = Proxy.Type.SOCKS5)

        ProxyManager.autoDetectTargetDetector = { true }
        assertFalse(ProxyManager.shouldBlockAutoDetectWithProxy(null), "Direct connection must allow Auto Detect")

        ProxyManager.proxy = activeProxy
        assertTrue(ProxyManager.shouldBlockAutoDetectWithProxy(null), "Active proxy must block Auto Detect probe")

        ProxyManager.autoDetectTargetDetector = { false }
        assertFalse(ProxyManager.shouldBlockAutoDetectWithProxy(null), "Explicit protocol must be allowed with proxy")
    }

    @Test
    fun `DisconnectEvent clears sessionBypassed state automatically`() {
        ProxyManager.proxy = Proxy(host = "198.51.100.90", port = 1080, type = Proxy.Type.SOCKS5)
        ProxyManager.markSessionBypass("Bedrock UDP")
        assertTrue(ProxyManager.isSessionBypassed())
        assertTrue(ProxyManager.sessionSnapshot().bypassed)
        assertFalse(ProxyManager.sessionSnapshot().active)

        EventManager.callEvent(DisconnectEvent)

        assertFalse(ProxyManager.isSessionBypassed())
        assertFalse(ProxyManager.sessionSnapshot().bypassed)
        assertTrue(ProxyManager.sessionSnapshot().active)
    }

    @Test
    fun `mutable Proxy metadata changes preserve active identity across favorite, edit, and remove`() {
        val initial = Proxy(
            host = "198.51.100.50",
            port = 1080,
            credentials = Proxy.Credentials("op", "pw"),
            type = Proxy.Type.SOCKS5,
        )
        val saved = ProxyManager.addOrUpdateWithoutCheck(initial)
        assertNotNull(saved.uid)
        assertTrue(ProxyManager.selectProxyByIndex(0))
        assertEquals(0, ProxyManager.findActiveProxyIndex())

        // Mutate favorite & ping metadata via list operations
        assertTrue(ProxyManager.setProxyFavoriteAt(0, true))
        saved.lastPingMs = 55L
        assertEquals(0, ProxyManager.findActiveProxyIndex(), "Active index must stay stable after favorite/ping changes")
        assertTrue(ProxyManager.currentProxy!!.favorite)

        // Simulate editing host/port while active using stable target reference
        val edited = Proxy(
            host = "198.51.100.51",
            port = 1085,
            credentials = saved.credentials,
            type = Proxy.Type.SOCKS5,
            favorite = true,
            uid = saved.uid,
        )
        ProxyManager.addOrUpdateWithoutCheck(edited, index = 0, targetProxy = saved)
        assertEquals(0, ProxyManager.findActiveProxyIndex())
        assertEquals("198.51.100.51", ProxyManager.currentProxy?.host)
        assertEquals(1085, ProxyManager.currentProxy?.port)

        // Removing the active proxy clears ProxyManager.proxy even after metadata mutations
        assertTrue(ProxyManager.removeProxyAt(0))
        assertNull(ProxyManager.currentProxy)

        // Legacy JSON without resolveDnsRemotely defaults remote DNS to true for SOCKS5/HTTP, false for SOCKS4
        val gson = Gson()
        val legacySocks5 = gson.fromJson("""{"host":"198.51.100.60","port":1080,"type":"SOCKS5"}""", Proxy::class.java)
        val legacyHttp = gson.fromJson("""{"host":"198.51.100.61","port":8080,"type":"HTTP"}""", Proxy::class.java)
        val legacySocks4 = gson.fromJson("""{"host":"198.51.100.62","port":1080,"type":"SOCKS4"}""", Proxy::class.java)
        assertTrue(legacySocks5.effectiveResolveDnsRemotely)
        assertTrue(legacyHttp.effectiveResolveDnsRemotely)
        assertFalse(legacySocks4.effectiveResolveDnsRemotely)
    }

    @Test
    fun `ProxyValidator rejects mismatched Minecraft pong payload`() {
        MockMinecraftSlpServer(pongPayloadOverride = 0x1122334455667788L).use { badSlpServer ->
            MiniSocks5ProxyServer(requiredUser = null, requiredPass = null).use { socks ->
                val proxy = Proxy(
                    host = "127.0.0.1",
                    port = socks.port,
                    type = Proxy.Type.SOCKS5,
                    resolveDnsRemotely = true,
                )
                val failure = runProxyCheckExpectingFailure(proxy, REMOTE_TEST_DOMAIN, badSlpServer.port)
                assertTrue(
                    failure.message.orEmpty().contains("Mismatched Minecraft pong payload", ignoreCase = true),
                    "Expected pong mismatch failure, got: ${failure.message}",
                )
                assertTrue(ProxyManager.clientConnections.isEmpty())
            }
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `ProxiedHttpBridge never leaks Proxy-Authorization to origin servers and gates unsupported proxy types`() {
        // Unsupported Java HTTP proxy types return null from toJavaProxyForHttp()
        assertNull(Proxy.NONE.toJavaProxyForHttp())
        assertNull(Proxy(host = "127.0.0.1", port = 1080, type = Proxy.Type.SOCKS4).toJavaProxyForHttp())
        assertNull(
            Proxy(
                host = "127.0.0.1",
                port = 1080,
                credentials = Proxy.Credentials("u", "p"),
                type = Proxy.Type.SOCKS5,
            ).toJavaProxyForHttp()
        )
        assertNotNull(Proxy(host = "127.0.0.1", port = 1080, type = Proxy.Type.SOCKS5).toJavaProxyForHttp())
        assertNotNull(
            Proxy(
                host = "127.0.0.1",
                port = 8080,
                credentials = Proxy.Credentials("u", "p"),
                type = Proxy.Type.HTTP,
            ).toJavaProxyForHttp()
        )

        // Verify OkHttp proxyAuthenticator NEVER injects Proxy-Authorization on an HTTPS origin 407,
        // while still authenticating legitimate HTTPS CONNECT challenges
        val authHttpProxy = Proxy(
            host = "127.0.0.1",
            port = 8080,
            credentials = Proxy.Credentials("bridgeUser", "bridgeSecret42"),
            type = Proxy.Type.HTTP,
        )
        val okClient = ProxiedHttpBridge.buildClient(authHttpProxy, timeoutSeconds = 5L, followRedirects = false)
        val javaHttpProxy = authHttpProxy.toJavaProxyForHttp()!!
        val dummyAddress = Address(
            uriHost = "sessionserver.mojang.com",
            uriPort = 443,
            dns = Dns.SYSTEM,
            socketFactory = SocketFactory.getDefault(),
            sslSocketFactory = null,
            hostnameVerifier = null,
            certificatePinner = null,
            proxyAuthenticator = Authenticator.NONE,
            proxy = javaHttpProxy,
            protocols = listOf(Protocol.HTTP_1_1),
            connectionSpecs = listOf(ConnectionSpec.MODERN_TLS),
            proxySelector = ProxySelector.getDefault(),
        )
        val httpProxyRoute = Route(dummyAddress, javaHttpProxy, InetSocketAddress("127.0.0.1", 8080))

        val httpsOriginReq = Request.Builder()
            .url("https://sessionserver.mojang.com/session/minecraft/join")
            .get()
            .build()
        val maliciousHttpsOrigin407 = Response.Builder()
            .request(httpsOriginReq)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        assertNull(
            okClient.proxyAuthenticator.authenticate(httpProxyRoute, maliciousHttpsOrigin407),
            "Proxy-Authorization MUST NEVER be sent on an HTTPS origin GET/POST request",
        )

        val connectReq = Request.Builder()
            .url("https://sessionserver.mojang.com:443/")
            .method("CONNECT", null)
            .build()
        val proxyConnect407 = Response.Builder()
            .request(connectReq)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        val authedConnect = okClient.proxyAuthenticator.authenticate(httpProxyRoute, proxyConnect407)
        assertNotNull(authedConnect, "HTTP proxy CONNECT challenge must receive Proxy-Authorization")
        assertEquals(authHttpProxy.httpProxyAuthorizationHeader(), authedConnect!!.header("Proxy-Authorization"))

        // End-to-end live test: openProxiedUrlConnection POST through authenticated HTTP proxy to origin
        // verifies proxy receives Proxy-Authorization, origin NEVER receives Proxy-Authorization (even if
        // caller attempts setRequestProperty("Proxy-Authorization", ...)), and POST body arrives intact.
        MiniHttpOriginServer().use { origin ->
            MiniHttpForwardProxyServer(requiredUser = "bridgeUser", requiredPass = "bridgeSecret42").use { proxySrv ->
                val liveProxy = Proxy(
                    host = "127.0.0.1",
                    port = proxySrv.port,
                    credentials = Proxy.Credentials("bridgeUser", "bridgeSecret42"),
                    type = Proxy.Type.HTTP,
                )
                val targetUrl = URI("http://127.0.0.1:${origin.port}/session/minecraft/join").toURL()
                val conn = ProxiedHttpBridge.openProxiedUrlConnection(targetUrl, liveProxy)
                try {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.setRequestProperty("X-Test-Header", "allowed")
                    conn.setRequestProperty("Proxy-Authorization", "Basic ShouldBeIgnored")
                    conn.outputStream.use { out ->
                        out.write("""{"serverId":"test123"}""".toByteArray(StandardCharsets.UTF_8))
                    }
                    assertEquals(200, conn.responseCode)
                    val body = conn.inputStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                    assertEquals("OK", body)
                } finally {
                    conn.disconnect()
                }

                assertTrue(proxySrv.authenticatedRequests.get() >= 1, "Proxy must authenticate via 407 challenge")
                assertEquals("""{"serverId":"test123"}""", origin.lastBody.get())
                assertTrue(
                    origin.lastHeaders.none { it.startsWith("Proxy-Authorization:", ignoreCase = true) },
                    "Origin server must NEVER receive Proxy-Authorization header: ${origin.lastHeaders}",
                )
                assertTrue(
                    origin.lastHeaders.any { it.equals("X-Test-Header: allowed", ignoreCase = true) },
                    "Origin server must receive legitimate request headers",
                )
            }
        }
    }

    private fun runProxyCheckBlocking(proxy: Proxy, probeHost: String, probePort: Int): Proxy {
        val future = CompletableFuture<Proxy>()
        proxy.check(
            probeHost = probeHost,
            probePort = probePort,
            lookupIpInfo = false,
            success = { future.complete(it) },
            failure = { future.completeExceptionally(it) },
        )
        return future.get(PROBE_WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun runProxyCheckExpectingFailure(proxy: Proxy, probeHost: String, probePort: Int): Throwable {
        val future = CompletableFuture<Throwable>()
        proxy.check(
            probeHost = probeHost,
            probePort = probePort,
            lookupIpInfo = false,
            success = { future.completeExceptionally(AssertionError("Expected proxy check failure but succeeded")) },
            failure = { future.complete(it) },
        )
        return future.get(PROBE_WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun allocateUnusedClosedPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use {
        it.localPort
    }

}

private class MockMinecraftSlpServer(
    private val pongPayloadOverride: Long? = null,
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val port: Int
        get() = serverSocket.localPort

    init {
        pool.submit { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            pool.submit { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 5_000
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val output = DataOutputStream(sock.getOutputStream())

            // 1. Handshake packet (ID 0x00)
            readFramedPacket(input)
            // 2. Status Request packet (ID 0x00)
            readFramedPacket(input)

            // 3. Status Response packet (ID 0x00)
            val statusJson = """{"version":{"name":"26.2","protocol":776},"players":{"max":10,"online":1},"description":{"text":"Mock SLP"},"enforcesSecureChat":false}"""
            val jsonBytes = statusJson.toByteArray(StandardCharsets.UTF_8)
            val statusBody = ByteArrayOutputStream().apply {
                writeVarInt(this, 0x00)
                writeVarInt(this, jsonBytes.size)
                write(jsonBytes)
            }.toByteArray()
            writeFramedPacket(output, statusBody)

            // 4. Ping Request packet (ID 0x01 + 8-byte payload)
            val pingFrame = readFramedPacket(input)
            val pingPayload = DataInputStream(pingFrame.inputStream()).let { packetIn ->
                readVarInt(packetIn)
                packetIn.readLong()
            }

            // 5. Pong Response packet (ID 0x01 + echoed 8-byte payload)
            val pongBody = ByteArrayOutputStream().apply {
                writeVarInt(this, 0x01)
                DataOutputStream(this).writeLong(pongPayloadOverride ?: pingPayload)
            }.toByteArray()
            writeFramedPacket(output, pongBody)
        }
    }

    override fun close() {
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}

private class MiniSocks5ProxyServer(
    private val requiredUser: String?,
    private val requiredPass: String?,
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val lastAtyp = AtomicInteger(-1)
    val lastHost = AtomicReference<String?>(null)
    val lastPort = AtomicInteger(-1)

    val port: Int
        get() = serverSocket.localPort

    init {
        pool.submit { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            pool.submit { runCatching { handleClient(client) } }
        }
    }

    @Suppress("LongMethod", "CognitiveComplexMethod")
    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5_000
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val output = sock.getOutputStream()

            if (!negotiateAuth(input, output)) {
                return
            }
            val (targetHost, targetPort) = readConnectRequest(input) ?: return
            val dialHost = if (targetHost == REMOTE_TEST_DOMAIN) "127.0.0.1" else targetHost

            val upstream = runCatching { Socket(dialHost, targetPort) }.getOrNull()
            if (upstream == null) {
                output.write(byteArrayOf(SOCKS5_VERSION.toByte(), 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            upstream.use { remote ->
                output.write(byteArrayOf(SOCKS5_VERSION.toByte(), 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
                output.flush()
                relayBidirectional(pool, input, output, remote)
            }
        }
    }

    private fun negotiateAuth(input: DataInputStream, output: OutputStream): Boolean {
        val version = input.readUnsignedByte()
        if (version != SOCKS5_VERSION) {
            return false
        }
        val methodCount = input.readUnsignedByte()
        val methods = ByteArray(methodCount)
        input.readFully(methods)

        val needsAuth = requiredUser != null && requiredPass != null
        val chosen = if (needsAuth) SOCKS5_METHOD_USERPASS else SOCKS5_METHOD_NONE
        if (chosen.toByte() !in methods) {
            output.write(byteArrayOf(SOCKS5_VERSION.toByte(), 0xFF.toByte()))
            output.flush()
            return false
        }

        output.write(byteArrayOf(SOCKS5_VERSION.toByte(), chosen.toByte()))
        output.flush()

        return !needsAuth || verifyRfc1929Credentials(input, output)
    }

    private fun verifyRfc1929Credentials(input: DataInputStream, output: OutputStream): Boolean {
        val subVersion = input.readUnsignedByte()
        val userLen = input.readUnsignedByte()
        val userBytes = ByteArray(userLen)
        input.readFully(userBytes)
        val passLen = input.readUnsignedByte()
        val passBytes = ByteArray(passLen)
        input.readFully(passBytes)

        val user = String(userBytes, StandardCharsets.UTF_8)
        val pass = String(passBytes, StandardCharsets.UTF_8)
        val ok = subVersion == 0x01 && user == requiredUser && pass == requiredPass
        output.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
        output.flush()
        return ok
    }

    private fun readConnectRequest(input: DataInputStream): Pair<String, Int>? {
        val version = input.readUnsignedByte()
        val cmd = input.readUnsignedByte()
        input.readUnsignedByte() // RSV
        val atyp = input.readUnsignedByte()
        if (version != SOCKS5_VERSION || cmd != 0x01) {
            return null
        }

        val host = when (atyp) {
            SOCKS5_ATYP_IPV4 -> {
                val addr = ByteArray(4)
                input.readFully(addr)
                InetAddress.getByAddress(addr).hostAddress
            }
            SOCKS5_ATYP_DOMAIN -> {
                val len = input.readUnsignedByte()
                val domainBytes = ByteArray(len)
                input.readFully(domainBytes)
                String(domainBytes, StandardCharsets.UTF_8)
            }
            else -> return null
        }
        val port = input.readUnsignedShort()
        lastAtyp.set(atyp)
        lastHost.set(host)
        lastPort.set(port)
        return host to port
    }

    override fun close() {
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}

private class MiniHttpConnectProxyServer(
    private val requiredUser: String? = null,
    private val requiredPass: String? = null,
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val lastConnectTarget = AtomicReference<String?>(null)

    val port: Int
        get() = serverSocket.localPort

    init {
        pool.submit { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            pool.submit { runCatching { handleClient(client) } }
        }
    }

    @Suppress("LongMethod", "CognitiveComplexMethod")
    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headerLines = readHttpHeaders(input)
            val requestLine = headerLines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                writeHttpResponse(output, "405 Method Not Allowed")
                return
            }

            if (!checkBasicAuth(headerLines)) {
                writeHttpResponse(
                    output,
                    "407 Proxy Authentication Required",
                    "Proxy-Authenticate: Basic realm=\"test\"\r\n",
                )
                return
            }

            val target = parts[1]
            lastConnectTarget.set(target)
            val colonIdx = target.lastIndexOf(':')
            if (colonIdx <= 0) {
                writeHttpResponse(output, "400 Bad Request")
                return
            }
            val rawHost = target.substring(0, colonIdx)
            val targetPort = target.substring(colonIdx + 1).toIntOrNull() ?: return
            val dialHost = if (rawHost == REMOTE_TEST_DOMAIN) "127.0.0.1" else rawHost

            val upstream = runCatching { Socket(dialHost, targetPort) }.getOrNull()
            if (upstream == null) {
                writeHttpResponse(output, "502 Bad Gateway")
                return
            }

            upstream.use { remote ->
                writeHttpResponse(output, "200 Connection Established", includeContentLength = false)
                relayBidirectional(pool, input, output, remote)
            }
        }
    }

    private fun checkBasicAuth(headers: List<String>): Boolean {
        if (requiredUser == null || requiredPass == null) {
            return true
        }
        val expected = "Basic " + Base64.getEncoder().encodeToString(
            "$requiredUser:$requiredPass".toByteArray(StandardCharsets.UTF_8)
        )
        return headers.any { line ->
            line.startsWith("Proxy-Authorization:", ignoreCase = true) &&
                line.substringAfter(':').trim() == expected
        }
    }

    private fun writeHttpResponse(
        output: OutputStream,
        status: String,
        extraHeaders: String = "",
        includeContentLength: Boolean = true,
    ) {
        val lengthHeader = if (includeContentLength) "Content-Length: 0\r\n" else ""
        val response = "HTTP/1.1 $status\r\n$extraHeaders$lengthHeader\r\n"
        output.write(response.toByteArray(StandardCharsets.ISO_8859_1))
        output.flush()
    }

    private fun readHttpHeaders(input: InputStream): List<String> {
        val lines = mutableListOf<String>()
        val lineBuf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) {
                break
            }
            if (prev == '\r'.code && b == '\n'.code) {
                val raw = lineBuf.toByteArray()
                val text = String(raw, 0, (raw.size - 1).coerceAtLeast(0), StandardCharsets.ISO_8859_1)
                lineBuf.reset()
                if (text.isEmpty()) {
                    break
                }
                lines.add(text)
            } else {
                lineBuf.write(b)
            }
            prev = b
        }
        return lines
    }

    override fun close() {
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}

private fun relayBidirectional(
    pool: ExecutorService,
    clientIn: InputStream,
    clientOut: OutputStream,
    remote: Socket,
) {
    val upstreamIn = remote.getInputStream()
    val upstreamOut = remote.getOutputStream()

    val c2s = pool.submit {
        runCatching {
            clientIn.copyTo(upstreamOut)
            upstreamOut.flush()
        }
        runCatching { remote.shutdownOutput() }
    }
    val s2c = pool.submit {
        runCatching {
            upstreamIn.copyTo(clientOut)
            clientOut.flush()
        }
    }
    runCatching { c2s.get(5, TimeUnit.SECONDS) }
    runCatching { s2c.get(5, TimeUnit.SECONDS) }
}

private fun readFramedPacket(input: DataInputStream): ByteArray {
    val length = readVarInt(input)
    val bytes = ByteArray(length)
    input.readFully(bytes)
    return bytes
}

private fun writeFramedPacket(output: DataOutputStream, body: ByteArray) {
    writeVarInt(output, body.size)
    output.write(body)
    output.flush()
}

private fun readVarInt(input: InputStream): Int {
    var result = 0
    var shift = 0
    while (shift < 35) {
        val byteVal = input.read()
        if (byteVal < 0) {
            error("Unexpected EOF while reading VarInt")
        }
        result = result or ((byteVal and 0x7F) shl shift)
        if ((byteVal and 0x80) == 0) {
            return result
        }
        shift += 7
    }
    error("VarInt exceeds 5 bytes")
}

private fun writeVarInt(output: OutputStream, value: Int) {
    var remaining = value
    while (true) {
        if ((remaining and 0x7F.inv()) == 0) {
            output.write(remaining)
            return
        }
        output.write((remaining and 0x7F) or 0x80)
        remaining = remaining ushr 7
    }
}

private class MiniHttpOriginServer : AutoCloseable {

    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val lastHeaders = CopyOnWriteArrayList<String>()
    val lastBody = AtomicReference<String>("")

    val port: Int
        get() = serverSocket.localPort

    init {
        pool.submit { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            pool.submit { runCatching { handleClient(client) } }
        }
    }

    @Suppress("LongMethod", "CognitiveComplexMethod")
    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headers = readSimpleHttpHeaders(input)
            lastHeaders.clear()
            lastHeaders.addAll(headers)

            val contentLength = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?: 0
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            lastBody.set(String(bodyBytes, 0, read, StandardCharsets.UTF_8))

            val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK"
            output.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }
    }

    override fun close() {
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}

private class MiniHttpForwardProxyServer(
    private val requiredUser: String,
    private val requiredPass: String,
) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val authenticatedRequests = AtomicInteger(0)

    val port: Int
        get() = serverSocket.localPort

    init {
        pool.submit { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!serverSocket.isClosed) {
            val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
            pool.submit { runCatching { handleClient(client) } }
        }
    }

    @Suppress("LongMethod", "CognitiveComplexMethod")
    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val headers = readSimpleHttpHeaders(input)
            val requestLine = headers.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 3) return

            val contentLength = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?: 0
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n <= 0) break
                read += n
            }

            val expected = "Basic " + Base64.getEncoder().encodeToString(
                "$requiredUser:$requiredPass".toByteArray(StandardCharsets.UTF_8)
            )
            val hasValidProxyAuth = headers.any {
                it.startsWith("Proxy-Authorization:", ignoreCase = true) &&
                    it.substringAfter(':').trim() == expected
            }
            if (!hasValidProxyAuth) {
                val challenge = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                    "Proxy-Authenticate: Basic realm=\"bridge-test\"\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(challenge.toByteArray(StandardCharsets.ISO_8859_1))
                output.flush()
                return
            }

            authenticatedRequests.incrementAndGet()
            val targetUri = URI(parts[1])
            val targetPort = if (targetUri.port > 0) targetUri.port else 80
            val path = targetUri.rawPath.ifEmpty { "/" }

            Socket(targetUri.host, targetPort).use { upstream ->
                upstream.soTimeout = 5_000
                val upOut = upstream.getOutputStream()
                val forwarded = StringBuilder()
                forwarded.append("${parts[0]} $path HTTP/1.1\r\n")
                for (line in headers.drop(1)) {
                    if (line.startsWith("Proxy-Authorization:", ignoreCase = true) ||
                        line.startsWith("Proxy-Connection:", ignoreCase = true)
                    ) {
                        continue
                    }
                    forwarded.append(line).append("\r\n")
                }
                forwarded.append("Connection: close\r\n\r\n")
                upOut.write(forwarded.toString().toByteArray(StandardCharsets.ISO_8859_1))
                if (read > 0) {
                    upOut.write(bodyBytes, 0, read)
                }
                upOut.flush()

                upstream.getInputStream().copyTo(output)
                output.flush()
            }
        }
    }

    override fun close() {
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}

private fun readSimpleHttpHeaders(input: InputStream): List<String> {
    val lines = mutableListOf<String>()
    val lineBuf = ByteArrayOutputStream()
    var prev = -1
    while (true) {
        val b = input.read()
        if (b < 0) break
        if (prev == '\r'.code && b == '\n'.code) {
            val raw = lineBuf.toByteArray()
            val text = String(raw, 0, (raw.size - 1).coerceAtLeast(0), StandardCharsets.ISO_8859_1)
            lineBuf.reset()
            if (text.isEmpty()) break
            lines.add(text)
        } else {
            lineBuf.write(b)
        }
        prev = b
    }
    return lines
}
