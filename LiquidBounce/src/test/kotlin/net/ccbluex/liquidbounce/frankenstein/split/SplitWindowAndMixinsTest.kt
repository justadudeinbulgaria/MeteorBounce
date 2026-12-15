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
package net.ccbluex.liquidbounce.frankenstein.split

import io.netty.channel.embedded.EmbeddedChannel
import net.ccbluex.liquidbounce.features.misc.proxy.ProxiedHttpBridge
import net.ccbluex.liquidbounce.features.misc.proxy.Proxy
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.client.multiplayer.ServerData
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress

class SplitWindowAndMixinsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `computeTilePair covers 100 percent without overlap for all layouts on odd and negative monitors`() {
        val workAreas = listOf(
            SplitRect(0, 25, 1512, 945),
            SplitRect(0, 0, 1513, 945),
            SplitRect(-1920, 0, 1920, 1040),
        )

        for (workArea in workAreas) {
            for (layout in SplitLayout.entries) {
                val (r1, r2) = SplitWindowGeometry.computeTilePair(workArea, layout, swapSides = false)
                val (s1, s2) = SplitWindowGeometry.computeTilePair(workArea, layout, swapSides = true)

                assertExactPartition(workArea, r1, r2, "$layout swap=false on $workArea")
                assertExactPartition(workArea, s1, s2, "$layout swap=true on $workArea")

                when (layout) {
                    SplitLayout.SIDE_BY_SIDE_50_50 -> {
                        assertEquals(workArea.x, r1.x)
                        assertEquals(r1.x + r1.width, r2.x)
                        assertEquals(workArea.x, s2.x)
                        assertEquals(s2.x + s2.width, s1.x)
                    }
                    SplitLayout.TOP_BOTTOM_50_50 -> {
                        assertEquals(workArea.y, r1.y)
                        assertEquals(r1.y + r1.height, r2.y)
                        assertEquals(workArea.y, s2.y)
                        assertEquals(s2.y + s2.height, s1.y)
                    }
                    SplitLayout.MAIN_70_ALT_30 -> {
                        assertTrue(r1.width > r2.width, "Primary must be 70% wider than Secondary")
                        assertTrue(s1.width > s2.width, "Primary must remain 70% wider when swapped to right")
                        assertEquals(workArea.x, r1.x)
                        assertEquals(r1.x + r1.width, r2.x)
                        assertEquals(workArea.x, s2.x)
                        assertEquals(s2.x + s2.width, s1.x)
                        assertEquals(r1.width, s1.width)
                        assertEquals(r2.width, s2.width)
                    }
                }
            }
        }
    }

    @Test
    fun `insetForWindowDecorations handles decorated, borderless, and 320x240 clamping`() {
        val outer = SplitRect(x = 100, y = 25, width = 756, height = 945)

        val decorated = SplitWindowGeometry.insetForWindowDecorations(
            outer = outer,
            frameLeft = 4,
            frameTop = 28,
            frameRight = 4,
            frameBottom = 8,
            borderless = false,
        )
        assertEquals(SplitRect(x = 104, y = 53, width = 748, height = 909), decorated)

        val borderless = SplitWindowGeometry.insetForWindowDecorations(
            outer = outer,
            frameLeft = 4,
            frameTop = 28,
            frameRight = 4,
            frameBottom = 8,
            borderless = true,
        )
        assertEquals(outer, borderless)

        val tiny = SplitWindowGeometry.insetForWindowDecorations(
            outer = SplitRect(x = 10, y = 20, width = 300, height = 220),
            frameLeft = 8,
            frameTop = 32,
            frameRight = 8,
            frameBottom = 8,
            borderless = false,
        )
        assertEquals(SplitRect(x = 18, y = 52, width = 320, height = 240), tiny)

        val tinyBorderless = SplitWindowGeometry.insetForWindowDecorations(
            outer = SplitRect(x = 10, y = 20, width = 200, height = 100),
            frameLeft = 8,
            frameTop = 32,
            frameRight = 8,
            frameBottom = 8,
            borderless = true,
        )
        assertEquals(SplitRect(x = 10, y = 20, width = 320, height = 240), tinyBorderless)
    }

    @Test
    fun `selectBestMonitorIndex picks containing monitor or closest center when off-edge`() {
        val monitors = listOf(
            SplitRect(-1920, 0, 1920, 1040),
            SplitRect(0, 25, 1512, 945),
            SplitRect(1512, 0, 2560, 1440),
        )

        assertEquals(0, SplitWindowGeometry.selectBestMonitorIndex(-800 to 500, monitors))
        assertEquals(1, SplitWindowGeometry.selectBestMonitorIndex(750 to 400, monitors))
        assertEquals(2, SplitWindowGeometry.selectBestMonitorIndex(2000 to 800, monitors))

        // Off-edge point near the top-left of monitor 0 (-2100, -50) -> closest to monitor 0 center (-960, 520)
        assertEquals(0, SplitWindowGeometry.selectBestMonitorIndex(-2100 to -50, monitors))

        // Off-edge point slightly above monitor 1 (756, -10) -> closest to monitor 1 center (756, 497)
        assertEquals(1, SplitWindowGeometry.selectBestMonitorIndex(756 to -10, monitors))
    }

    @Test
    fun `ensureAuthForwardingSupported fails closed for SOCKS4 and auth SOCKS5, allows HTTP and unauth SOCKS5`() {
        val socks4 = Proxy(
            host = "198.51.100.10",
            port = 1080,
            type = Proxy.Type.SOCKS4,
            forwardAuthentication = true,
        )
        val socks4Err = assertThrows(IOException::class.java) {
            ProxiedHttpBridge.ensureAuthForwardingSupported(socks4)
        }
        assertTrue(socks4Err.message.orEmpty().contains("SOCKS4"))
        assertTrue(socks4Err.message.orEmpty().contains("fail-closed", ignoreCase = true))

        val authSocks5 = Proxy(
            host = "198.51.100.11",
            port = 1080,
            credentials = Proxy.Credentials("user", "pass"),
            type = Proxy.Type.SOCKS5,
            forwardAuthentication = true,
        )
        val socks5Err = assertThrows(IOException::class.java) {
            ProxiedHttpBridge.ensureAuthForwardingSupported(authSocks5)
        }
        assertTrue(socks5Err.message.orEmpty().contains("SOCKS5"))
        assertTrue(socks5Err.message.orEmpty().contains("fail-closed", ignoreCase = true))

        val unconfigured = Proxy.NONE.copy(forwardAuthentication = true)
        assertThrows(IOException::class.java) {
            ProxiedHttpBridge.ensureAuthForwardingSupported(unconfigured)
        }

        val httpNoAuth = Proxy(
            host = "198.51.100.12",
            port = 8080,
            type = Proxy.Type.HTTP,
            forwardAuthentication = true,
        )
        val httpWithAuth = Proxy(
            host = "198.51.100.13",
            port = 8080,
            credentials = Proxy.Credentials("u", "p"),
            type = Proxy.Type.HTTP,
            forwardAuthentication = true,
        )
        val unauthSocks5 = Proxy(
            host = "198.51.100.14",
            port = 1080,
            type = Proxy.Type.SOCKS5,
            forwardAuthentication = true,
        )
        val disabledForwardAuth = authSocks5.copy(forwardAuthentication = false)

        assertDoesNotThrow { ProxiedHttpBridge.ensureAuthForwardingSupported(httpNoAuth) }
        assertDoesNotThrow { ProxiedHttpBridge.ensureAuthForwardingSupported(httpWithAuth) }
        assertDoesNotThrow { ProxiedHttpBridge.ensureAuthForwardingSupported(unauthSocks5) }
        assertDoesNotThrow { ProxiedHttpBridge.ensureAuthForwardingSupported(disabledForwardAuth) }
    }

    @Test
    fun `shouldAcceptOfflineLoopbackLogin accepts published loopback matching username`() {
        val ipv4Loopback: SocketAddress = InetSocketAddress(InetAddress.getByName("127.0.0.1"), 54321)
        val ipv6Loopback: SocketAddress = InetSocketAddress(InetAddress.getByName("::1"), 54321)

        assertTrue(
            SplitLocalLanAuthorizer.shouldAcceptOfflineLoopbackLogin(
                isLocalSplitPublished = true,
                remoteAddress = ipv4Loopback,
                requestedUsername = "AltScout",
                allowedOfflineUsername = "AltScout",
            ),
        )
        assertTrue(
            SplitLocalLanAuthorizer.shouldAcceptOfflineLoopbackLogin(
                isLocalSplitPublished = true,
                remoteAddress = ipv6Loopback,
                requestedUsername = "altscout",
                allowedOfflineUsername = "AltScout",
            ),
        )
    }

    @Test
    fun `shouldAcceptOfflineLoopbackLogin rejects unpublished, non-loopback, and mismatched logins`() {
        val ipv4Loopback: SocketAddress = InetSocketAddress(InetAddress.getByName("127.0.0.1"), 54321)
        val lanRemote: SocketAddress = InetSocketAddress(InetAddress.getByName("192.168.1.50"), 54321)
        val unresolved: SocketAddress = InetSocketAddress.createUnresolved("127.0.0.1", 54321)

        val cases = listOf(
            // Not published in split mode
            Triple(false, ipv4Loopback, "AltScout" to "AltScout"),
            // Non-loopback LAN client
            Triple(true, lanRemote, "AltScout" to "AltScout"),
            // Wrong username
            Triple(true, ipv4Loopback, "OtherPlayer" to "AltScout"),
            // Null / unresolved / blank
            Triple(true, null, "AltScout" to "AltScout"),
            Triple(true, unresolved, "AltScout" to "AltScout"),
            Triple(true, ipv4Loopback, "" to "AltScout"),
            Triple(true, ipv4Loopback, "AltScout" to null),
        )

        for ((published, addr, names) in cases) {
            assertFalse(
                SplitLocalLanAuthorizer.shouldAcceptOfflineLoopbackLogin(
                    isLocalSplitPublished = published,
                    remoteAddress = addr,
                    requestedUsername = names.first,
                    allowedOfflineUsername = names.second,
                ),
                "Expected rejection for published=$published addr=$addr names=$names",
            )
        }
    }

    @Test
    fun `SplitWindowController toggles and resets Focus-Follows-Audio mute state cleanly`() {
        SplitWindowController.resetMuteStateForTest()
        var refreshCount = 0
        try {
            assertFalse(SplitWindowController.isMutedBySplit())

            // Unfocused while split + focusFollowsAudio active -> mutes and refreshes MASTER once
            assertTrue(SplitWindowController.applyFocusAudioTransition(true, true, false) { refreshCount++ })
            assertTrue(SplitWindowController.isMutedBySplit())
            assertEquals(1, refreshCount)

            // Repeated unfocused ticks are idempotent
            assertFalse(SplitWindowController.applyFocusAudioTransition(true, true, false) { refreshCount++ })
            assertEquals(1, refreshCount)

            // Regaining focus unmutes and refreshes MASTER
            assertTrue(SplitWindowController.applyFocusAudioTransition(true, true, true) { refreshCount++ })
            assertFalse(SplitWindowController.isMutedBySplit())
            assertEquals(2, refreshCount)

            // Disabling focusFollowsAudio while muted resets mute and refreshes MASTER
            assertTrue(SplitWindowController.applyFocusAudioTransition(true, true, false) { refreshCount++ })
            assertTrue(SplitWindowController.isMutedBySplit())
            assertTrue(SplitWindowController.applyFocusAudioTransition(true, false, false) { refreshCount++ })
            assertFalse(SplitWindowController.isMutedBySplit())
            assertEquals(4, refreshCount)
        } finally {
            SplitWindowController.resetMuteStateForTest()
        }
    }

    @Test
    fun `isLoopbackTargetHost and DNS or ping policies bypass loopback addresses`() {
        assertTrue(ProxyManager.isLoopbackTargetHost("127.0.0.1"))
        assertTrue(ProxyManager.isLoopbackTargetHost("127.0.0.1:25565"))
        assertTrue(ProxyManager.isLoopbackTargetHost("localhost"))
        assertTrue(ProxyManager.isLoopbackTargetHost("LOCALHOST:54321"))
        assertTrue(ProxyManager.isLoopbackTargetHost("::1"))
        assertTrue(ProxyManager.isLoopbackTargetHost("[::1]"))
        assertTrue(ProxyManager.isLoopbackTargetHost("[::1]:54321"))

        assertFalse(ProxyManager.isLoopbackTargetHost("play.example.net"))
        assertFalse(ProxyManager.isLoopbackTargetHost("198.51.100.10:25565"))
        assertFalse(ProxyManager.isLoopbackTargetHost("0.0.0.0"))
        assertFalse(ProxyManager.isLoopbackTargetHost(""))
        assertFalse(ProxyManager.isLoopbackTargetHost(null))

        val prevProxy = ProxyManager.proxy
        try {
            ProxyManager.proxy = Proxy(
                host = "198.51.100.20",
                port = 1080,
                type = Proxy.Type.SOCKS5,
                resolveDnsRemotely = true,
            )

            val loopbackLan = ServerData("LAN", "127.0.0.1:54321", ServerData.Type.LAN)
            val loopbackHost = ServerData("LAN", "localhost:54321", ServerData.Type.OTHER)
            val loopbackV6 = ServerData("LAN", "[::1]:54321", ServerData.Type.OTHER)
            val remoteServer = ServerData("Remote", "play.example.net:25565", ServerData.Type.OTHER)

            assertFalse(ProxyManager.shouldResolveDnsRemotely(loopbackLan))
            assertFalse(ProxyManager.shouldResolveDnsRemotely(loopbackHost))
            assertFalse(ProxyManager.shouldResolveDnsRemotely(loopbackV6))
            assertTrue(ProxyManager.shouldResolveDnsRemotely(remoteServer))

            assertFalse(ProxyManager.shouldProxyServerListPing(loopbackLan))
            assertFalse(ProxyManager.shouldProxyServerListPing(loopbackHost))
            assertTrue(ProxyManager.shouldProxyServerListPing(remoteServer))

            assertFalse(ProxyManager.shouldUseUnresolvedBootstrap(InetSocketAddress.createUnresolved("127.0.0.1", 54321)))
            assertFalse(ProxyManager.shouldUseUnresolvedBootstrap(InetSocketAddress.createUnresolved("localhost", 54321)))
            assertFalse(ProxyManager.shouldUseUnresolvedBootstrap(InetSocketAddress.createUnresolved("::1", 54321)))
            assertTrue(ProxyManager.shouldUseUnresolvedBootstrap(InetSocketAddress.createUnresolved("play.example.net", 25565)))
        } finally {
            ProxyManager.proxy = prevProxy
        }
    }

    @Test
    fun `applyProxyToPipeline bypasses SOCKS5 and HTTP injection for loopback targets while proxying remote hosts`() {
        val socksAndHttpProxies = listOf(
            Proxy(host = "198.51.100.20", port = 1080, type = Proxy.Type.SOCKS5, resolveDnsRemotely = true),
            Proxy(host = "198.51.100.21", port = 8080, type = Proxy.Type.HTTP, resolveDnsRemotely = true),
        )
        val loopbackAddresses = listOf(
            InetSocketAddress(InetAddress.getByName("127.0.0.1"), 54321),
            InetSocketAddress.createUnresolved("localhost", 54321),
            InetSocketAddress(InetAddress.getByName("::1"), 54321),
        )
        val prevProxy = ProxyManager.proxy
        try {
            for (activeProxy in socksAndHttpProxies) {
                ProxyManager.proxy = activeProxy
                for (addr in loopbackAddresses) {
                    val channel = object : EmbeddedChannel() {
                        override fun remoteAddress() = addr
                        override fun isActive() = false
                    }
                    try {
                        assertFalse(
                            ProxyManager.applyProxyToPipeline(channel.pipeline(), local = false),
                            "Expected proxy bypass for $addr under ${activeProxy.type}",
                        )
                        assertNull(channel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))
                    } finally {
                        runCatching { channel.finishAndReleaseAll() }
                    }
                }

                val remoteAddr = InetSocketAddress.createUnresolved("play.example.net", 25565)
                val remoteChannel = object : EmbeddedChannel() {
                    override fun remoteAddress() = remoteAddr
                    override fun isActive() = false
                }
                try {
                    assertTrue(
                        ProxyManager.applyProxyToPipeline(remoteChannel.pipeline(), local = false),
                        "Expected proxy injection for non-loopback host under ${activeProxy.type}",
                    )
                    assertNotNull(remoteChannel.pipeline().get(ProxyManager.PROXY_HANDLER_NAME))
                } finally {
                    runCatching { remoteChannel.pipeline().remove(ProxyManager.PROXY_HANDLER_NAME) }
                    runCatching { remoteChannel.finishAndReleaseAll() }
                }
            }
        } finally {
            ProxyManager.proxy = prevProxy
        }
    }

    private fun assertExactPartition(workArea: SplitRect, rect1: SplitRect, rect2: SplitRect, context: String) {
        assertTrue(rect1.width > 0 && rect1.height > 0, "$context: rect1 positive size")
        assertTrue(rect2.width > 0 && rect2.height > 0, "$context: rect2 positive size")

        // Both rects lie completely within workArea
        assertTrue(rect1.x >= workArea.x && rect1.y >= workArea.y, "$context: rect1 inside origin")
        assertTrue(
            rect1.x + rect1.width <= workArea.x + workArea.width &&
                rect1.y + rect1.height <= workArea.y + workArea.height,
            "$context: rect1 inside bounds",
        )
        assertTrue(rect2.x >= workArea.x && rect2.y >= workArea.y, "$context: rect2 inside origin")
        assertTrue(
            rect2.x + rect2.width <= workArea.x + workArea.width &&
                rect2.y + rect2.height <= workArea.y + workArea.height,
            "$context: rect2 inside bounds",
        )

        // Zero overlap
        val overlapX = minOf(rect1.x + rect1.width, rect2.x + rect2.width) - maxOf(rect1.x, rect2.x)
        val overlapY = minOf(rect1.y + rect1.height, rect2.y + rect2.height) - maxOf(rect1.y, rect2.y)
        assertTrue(overlapX <= 0 || overlapY <= 0, "$context: rects must not overlap ($rect1 vs $rect2)")

        // 100% area coverage
        val area1 = rect1.width.toLong() * rect1.height.toLong()
        val area2 = rect2.width.toLong() * rect2.height.toLong()
        val totalArea = workArea.width.toLong() * workArea.height.toLong()
        assertEquals(totalArea, area1 + area2, "$context: must cover 100% of workArea")
    }
}
