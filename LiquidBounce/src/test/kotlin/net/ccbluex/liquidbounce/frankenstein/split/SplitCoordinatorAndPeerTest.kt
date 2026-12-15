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

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.features.misc.proxy.Proxy
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVault
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVaults
import net.ccbluex.liquidbounce.frankenstein.auth.VaultTier
import net.ccbluex.liquidbounce.integration.interop.HttpStatusException
import net.ccbluex.liquidbounce.integration.interop.installGson
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.splitPeerRoutes
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.splitUiRoutes
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SplitCoordinatorAndPeerTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `SplitPeerAuth constantTimeEquals and isLoopbackHost enforce strict token and loopback checks`() {
        val secret = SplitPeerAuth.generateSecret()
        val decoded = Base64.getUrlDecoder().decode(secret)
        assertEquals(32, decoded.size, "Secret must decode to 256 bits (32 bytes)")
        assertFalse(secret.contains('='), "Secret must be Base64URL without padding")

        assertTrue(SplitPeerAuth.constantTimeEquals(secret, String(secret.toCharArray())))

        val flippedLastChar = secret.dropLast(1) + if (secret.last() == 'A') 'B' else 'A'
        val flippedByte = decoded.copyOf().apply { this[0] = (this[0].toInt() xor 0x01).toByte() }
        val oneBitFlipped = Base64.getUrlEncoder().withoutPadding().encodeToString(flippedByte)

        assertFalse(SplitPeerAuth.constantTimeEquals(secret, flippedLastChar))
        assertFalse(SplitPeerAuth.constantTimeEquals(secret, oneBitFlipped))
        assertFalse(SplitPeerAuth.constantTimeEquals(secret, secret + "x"))
        assertFalse(SplitPeerAuth.constantTimeEquals(secret, secret.dropLast(1)))
        assertFalse(SplitPeerAuth.constantTimeEquals(secret, ""))
        assertFalse(SplitPeerAuth.constantTimeEquals(secret, null))
        assertFalse(SplitPeerAuth.constantTimeEquals("", ""))
        assertFalse(SplitPeerAuth.constantTimeEquals(null, secret))

        assertTrue(SplitPeerAuth.isLoopbackHost("127.0.0.1"))
        assertTrue(SplitPeerAuth.isLoopbackHost("::1"))
        assertTrue(SplitPeerAuth.isLoopbackHost("0:0:0:0:0:0:0:1"))
        assertTrue(SplitPeerAuth.isLoopbackHost("[::1]"))

        assertFalse(SplitPeerAuth.isLoopbackHost("192.168.1.10"))
        assertFalse(SplitPeerAuth.isLoopbackHost("10.0.0.2"))
        assertFalse(SplitPeerAuth.isLoopbackHost("0.0.0.0"))
        assertFalse(SplitPeerAuth.isLoopbackHost("localhost"))
        assertFalse(SplitPeerAuth.isLoopbackHost(""))
        assertFalse(SplitPeerAuth.isLoopbackHost(null))
    }

    @Test
    fun `pairing code is 8-char uppercase alphanumeric, single-use, and expires after 5 minutes`() {
        var nowMs = 1_000_000L
        val store = SplitPeerAuth.PairingCodeStore(clockMs = { nowMs })

        val first = store.create()
        assertTrue(Regex("^[A-Z0-9]{8}$").matches(first.code), "Unexpected pairing code: ${first.code}")
        assertEquals(nowMs + SplitPeerAuth.PAIRING_CODE_TTL_MS, first.expiresAtMs)

        // Wrong code must fail without redeeming
        assertNull(store.redeem("WRONG123"))

        // Valid single-use redemption within 5 minutes succeeds once
        nowMs += 60_000L
        val redeemedSecret = store.redeem(first.code)
        assertNotNull(redeemedSecret)
        assertEquals(32, Base64.getUrlDecoder().decode(redeemedSecret).size)

        // Replay must fail immediately
        assertNull(store.redeem(first.code))

        // Expired code after 5 min TTL must fail
        val second = store.create()
        nowMs += SplitPeerAuth.PAIRING_CODE_TTL_MS
        assertNull(store.currentValid())
        assertNull(store.redeem(second.code))
    }

    @Test
    fun `same-account launch guard rejects matching name or UUID and accepts distinct alts`() {
        val primaryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val altId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val primary = PrimaryIdentity(username = "MainPlayer", profileId = primaryId)

        // Cracked matching username (case-insensitive)
        assertThrows(IllegalArgumentException::class.java) {
            SplitClientManager.validateAccountCollision(
                req = SplitLaunchRequest(
                    accountMode = SplitAccountMode.CRACKED,
                    offlineUsername = "mainplayer",
                ),
                primary = primary,
                savedAccount = null,
            )
        }

        // Saved Alt matching username (case-insensitive) even with different UUID
        assertThrows(IllegalArgumentException::class.java) {
            SplitClientManager.validateAccountCollision(
                req = SplitLaunchRequest(
                    accountMode = SplitAccountMode.SAVED_ALT,
                    savedAccountId = 0,
                ),
                primary = primary,
                savedAccount = AccountCandidate(0, "MAINPLAYER", altId, isCracked = false),
            )
        }

        // Saved Alt matching UUID even with different username
        assertThrows(IllegalArgumentException::class.java) {
            SplitClientManager.validateAccountCollision(
                req = SplitLaunchRequest(
                    accountMode = SplitAccountMode.SAVED_ALT,
                    savedAccountId = 1,
                ),
                primary = primary,
                savedAccount = AccountCandidate(1, "RenamedAlt", primaryId, isCracked = false),
            )
        }

        // Distinct accounts pass
        SplitClientManager.validateAccountCollision(
            req = SplitLaunchRequest(
                accountMode = SplitAccountMode.CRACKED,
                offlineUsername = "AltScout",
            ),
            primary = primary,
            savedAccount = null,
        )
        SplitClientManager.buildSavedAltBootstrap(
            req = SplitLaunchRequest(accountMode = SplitAccountMode.SAVED_ALT, savedAccountId = 2),
            primary = primary,
            candidate = AccountCandidate(2, "AltScout", altId, isCracked = false),
            accountType = "microsoft",
        ) {
            Triple("AltScout", altId, "valid-token")
        }.let { boot ->
            assertEquals("AltScout", boot.username)
            assertEquals(altId.toString(), boot.uuid)
            assertEquals("valid-token", boot.accessToken)
        }
    }

    @Test
    fun `post-login SAVED_ALT collision check rejects matching username or UUID resolved by login`() {
        val primaryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val altId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val primary = PrimaryIdentity(username = "MainPlayer", profileId = primaryId)
        val req = SplitLaunchRequest(accountMode = SplitAccountMode.SAVED_ALT, savedAccountId = 0)
        val unprofiledCandidate = AccountCandidate(0, "PendingAlt", profileId = null, isCracked = false)

        assertThrows(IllegalArgumentException::class.java) {
            SplitClientManager.buildSavedAltBootstrap(req, primary, unprofiledCandidate, "microsoft") {
                Triple("mainplayer", altId, "token-1")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SplitClientManager.buildSavedAltBootstrap(req, primary, unprofiledCandidate, "microsoft") {
                Triple("RenamedAlt", primaryId, "token-2")
            }
        }
    }

    @Test
    fun `autoVaultLogin waits until telemetry reports in-world coordinates and retries boundedly on NOT_CONNECTED`(
        @TempDir vaultDir: Path,
    ) {
        val vault = ServerAuthVault(vaultDir, pbkdf2Iterations = 1_000)
        vault.putEntry("play.example.net", "AltScout", "VaultPass!", VaultTier.MCP)
        ServerAuthVaults.setTestOverride(vault)
        SplitClientManager.resetForTest()

        try {
            val dispatched = CopyOnWriteArrayList<SplitPeerCommand>()
            var firstLatch = CountDownLatch(1)
            var secondLatch = CountDownLatch(1)
            SplitClientManager.installTestLinkedSession(
                linkSecret = SplitPeerAuth.generateSecret(),
                secondaryPort = 19999,
                secondarySecret = SplitPeerAuth.generateSecret(),
                primaryGameDir = vaultDir,
                pendingAutoVaultLogin = true,
                maxAutoVaultRetries = 3,
                commandDispatcher = { _, _, cmd ->
                    dispatched += cmd
                    if (dispatched.size == 1) {
                        firstLatch.countDown()
                        SplitCommandResult(false, "NOT_CONNECTED", "Still connecting")
                    } else {
                        secondLatch.countDown()
                        SplitCommandResult(true, "AUTHENTICATED", "ok")
                    }
                },
            )

            // Handshake telemetry (x == null) must NOT trigger VAULT_LOGIN
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = null))
            Thread.sleep(50)
            assertTrue(dispatched.isEmpty())
            assertTrue(SplitClientManager.isAutoVaultPendingForTest())

            // First in-world telemetry triggers attempt #1 -> NOT_CONNECTED -> stays pending
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 10.0))
            assertTrue(firstLatch.await(3, TimeUnit.SECONDS))
            awaitAutoVaultIdle()
            assertEquals(1, dispatched.size)
            assertTrue(SplitClientManager.isAutoVaultPendingForTest())

            // Second in-world telemetry triggers attempt #2 -> AUTHENTICATED -> clears pending
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 10.0))
            assertTrue(secondLatch.await(3, TimeUnit.SECONDS))
            awaitAutoVaultIdle()
            assertEquals(2, dispatched.size)
            assertEquals("VaultPass!", dispatched.last().vaultPassword)
            assertFalse(SplitClientManager.isAutoVaultPendingForTest())

            // Subsequent telemetry must NOT re-trigger
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 12.0))
            Thread.sleep(50)
            assertEquals(2, dispatched.size)
        } finally {
            ServerAuthVaults.setTestOverride(null)
            SplitClientManager.resetForTest()
        }
    }

    @Test
    fun `autoVaultLogin stops retrying after bounded NOT_CONNECTED cap`(
        @TempDir vaultDir: Path,
    ) {
        val vault = ServerAuthVault(vaultDir, pbkdf2Iterations = 1_000)
        vault.putEntry("play.example.net", "AltScout", "VaultPass!", VaultTier.MCP)
        ServerAuthVaults.setTestOverride(vault)
        SplitClientManager.resetForTest()

        try {
            val dispatched = CopyOnWriteArrayList<SplitPeerCommand>()
            val firstLatch = CountDownLatch(1)
            val secondLatch = CountDownLatch(1)
            SplitClientManager.installTestLinkedSession(
                linkSecret = SplitPeerAuth.generateSecret(),
                secondaryPort = 19999,
                secondarySecret = SplitPeerAuth.generateSecret(),
                primaryGameDir = vaultDir,
                pendingAutoVaultLogin = true,
                maxAutoVaultRetries = 2,
                commandDispatcher = { _, _, cmd ->
                    dispatched += cmd
                    if (dispatched.size == 1) firstLatch.countDown() else secondLatch.countDown()
                    SplitCommandResult(false, "NOT_CONNECTED", "Not connected")
                },
            )
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 1.0))
            assertTrue(firstLatch.await(3, TimeUnit.SECONDS))
            awaitAutoVaultIdle()
            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 2.0))
            assertTrue(secondLatch.await(3, TimeUnit.SECONDS))
            awaitAutoVaultIdle()
            assertFalse(SplitClientManager.isAutoVaultPendingForTest())

            SplitClientManager.handleIncomingPeerTelemetry(telemetrySnapshot(x = 3.0))
            Thread.sleep(50)
            assertEquals(2, dispatched.size)
        } finally {
            ServerAuthVaults.setTestOverride(null)
            SplitClientManager.resetForTest()
        }
    }

}

private fun telemetrySnapshot(x: Double?): SplitPeerTelemetry = SplitPeerTelemetry(
        pid = 12345L,
        username = "AltScout",
        onlineAccount = false,
        connectedServer = "play.example.net",
        isLanWorld = false,
        dimension = if (x != null) "minecraft:overworld" else null,
        x = x,
        y = if (x != null) 64.0 else null,
        z = if (x != null) 0.0 else null,
        health = 20f,
        maxHealth = 20f,
        absorption = 0f,
        hunger = 20,
        companionMode = SplitCompanionMode.IDLE,
        activeTaskLabel = null,
        proxySummary = null,
        protocolSummary = null,
        opSecLocked = false,
        windowFocused = true,
        updatedAtMs = System.currentTimeMillis(),
    )

private fun awaitAutoVaultIdle() {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    while (SplitClientManager.isAutoVaultInFlightForTest() && System.nanoTime() < deadline) {
        Thread.sleep(5)
    }
    assertFalse(SplitClientManager.isAutoVaultInFlightForTest())
}

class SplitPeerLifecycleAndCommandTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `SplitCompanionAgent blocks active commands under OpSec lock while allowing safe lifecycle commands`() {
        val actions = RecordingCompanionActions(opSecLocked = true)
        val controller = SplitCompanionController(actions)

        val blockedCommands = listOf(
            SplitPeerCommand(
                type = SplitCommandType.FOLLOW_MAIN,
                targetX = 20.0,
                targetY = 64.0,
                targetZ = 0.0,
                targetDimension = "minecraft:overworld",
            ),
            SplitPeerCommand(
                type = SplitCommandType.COME_HERE,
                targetX = 20.0,
                targetY = 64.0,
                targetZ = 0.0,
                targetDimension = "minecraft:overworld",
            ),
            SplitPeerCommand(type = SplitCommandType.BARITONE_CMD, textArg = "mine diamond_ore"),
            SplitPeerCommand(type = SplitCommandType.GOAL_CMD, textArg = "get iron_pickaxe 1"),
            SplitPeerCommand(type = SplitCommandType.SEND_CHAT, textArg = "hello"),
            SplitPeerCommand(type = SplitCommandType.TOGGLE_MODULE, textArg = "KillAura", boolArg = true),
        )

        for (cmd in blockedCommands) {
            val res = controller.handleCommand(cmd)
            assertFalse(res.ok, "Expected ${cmd.type} to be rejected under OpSec lock")
            assertEquals("LOCKED_BY_OPSEC", res.status, "Unexpected status for ${cmd.type}")
        }
        assertTrue(actions.invokedCallbacks.isEmpty(), "No active callbacks may fire when LOCKED_BY_OPSEC")

        // Passive module toggle is permitted even when locked
        val passiveToggle = controller.handleCommand(
            SplitPeerCommand(type = SplitCommandType.TOGGLE_MODULE, textArg = "HUD", boolArg = true),
        )
        assertTrue(passiveToggle.ok)

        val safeCommands = listOf(
            SplitPeerCommand(type = SplitCommandType.HOLD_POSITION),
            SplitPeerCommand(type = SplitCommandType.STOP_ALL),
            SplitPeerCommand(type = SplitCommandType.UPDATE_WINDOW, layout = SplitLayout.MAIN_70_ALT_30),
            SplitPeerCommand(type = SplitCommandType.FOCUS_WINDOW),
            SplitPeerCommand(type = SplitCommandType.DISCONNECT),
            SplitPeerCommand(type = SplitCommandType.PEER_DETACH),
            SplitPeerCommand(type = SplitCommandType.SHUTDOWN),
            SplitPeerCommand(type = SplitCommandType.PEER_SELF_DESTRUCT, boolArg = false),
        )
        for (cmd in safeCommands) {
            val res = controller.handleCommand(cmd)
            assertTrue(res.ok, "Expected safe command ${cmd.type} to succeed while OpSec locked (got ${res.status})")
        }
        val expected = listOf(
            "TOGGLE:HUD", "STOP_PATHING", "STOP_ALL", "UPDATE_WINDOW",
            "FOCUS_WINDOW", "DISCONNECT", "DETACH", "SHUTDOWN", "SELF_DESTRUCT:false",
        )
        assertEquals(expected, actions.invokedCallbacks)
    }

    @Test
    fun `FOLLOW_MAIN enforces stopRadius hysteresis and cancels pathing on dimension mismatch`() {
        val actions = RecordingCompanionActions(opSecLocked = false).apply {
            pose = CompanionPose(0.0, 64.0, 0.0, "minecraft:overworld")
        }
        val controller = SplitCompanionController(actions)

        // Within stopRadius (distance 2.5 <= 3.0) -> does NOT set GoalNear
        assertTrue(controller.handleCommand(followCommand(2.5, "minecraft:overworld")).ok)
        assertTrue(actions.followGoals.isEmpty())

        // Outside stopRadius (distance 10.0 > 3.0) -> sets GoalNear
        assertTrue(controller.handleCommand(followCommand(10.0, "minecraft:overworld")).ok)
        assertEquals(listOf(FollowGoalCall(10, 64, 0, 2)), actions.followGoals)

        // Small jitter (< 1.5 blocks from last GoalNear update) -> ignored by hysteresis
        assertTrue(controller.handleCommand(followCommand(11.0, "minecraft:overworld")).ok)
        assertEquals(1, actions.followGoals.size)

        // Significant movement (>= 1.5 blocks from 10.0 -> 12.0) -> updates GoalNear
        assertTrue(controller.handleCommand(followCommand(12.0, "minecraft:overworld")).ok)
        assertEquals(2, actions.followGoals.size)
        assertEquals(FollowGoalCall(12, 64, 0, 2), actions.followGoals.last())

        // Dimension mismatch -> cancels pathing and drops follow mode
        val mismatch = controller.handleCommand(followCommand(15.0, "minecraft:the_nether"))
        assertFalse(mismatch.ok)
        assertEquals("DIMENSION_MISMATCH", mismatch.status)
        assertEquals(SplitCompanionMode.IDLE, controller.currentMode())
        assertTrue("STOP_PATHING" in actions.invokedCallbacks)
    }

    @Test
    fun `SelfDestruct cascade dispatches PEER_SELF_DESTRUCT before wiping secrets and split artifacts`(
        @TempDir gameDir: Path,
    ) {
        val slotDir = SplitProfileIsolator.prepareSlotDirectory(gameDir, "alt-1", seedServersDat = false)
        val meteorBounceDir = Files.createDirectories(slotDir.resolve("Meteor Bounce"))
        Files.writeString(meteorBounceDir.resolve("config.json"), "{}", StandardCharsets.UTF_8)
        val logsDir = Files.createDirectories(slotDir.resolve("logs"))
        Files.writeString(logsDir.resolve("latest.log"), "secret log", StandardCharsets.UTF_8)
        val savesDir = Files.createDirectories(slotDir.resolve("saves").resolve("SoloWorld"))
        Files.writeString(savesDir.resolve("level.dat"), "world", StandardCharsets.UTF_8)

        val trace = ArrayList<String>()
        val secret = SplitPeerAuth.generateSecret()

        SplitClientManager.resetForTest()
        SplitClientManager.installTestLinkedSession(
            linkSecret = secret,
            secondaryPort = 19999,
            secondarySecret = SplitPeerAuth.generateSecret(),
            slotId = "alt-1",
            primaryGameDir = gameDir,
            commandDispatcher = { _, _, cmd ->
                trace += "CMD:${cmd.type}:wipe=${cmd.boolArg}:secretAlive=${SplitClientManager.verifyIncomingPeerSecret(secret)}"
                SplitCommandResult(ok = true, status = "DESTRUCTING", message = "ok")
            },
            windowRestoreAction = {
                trace += "RESTORE_WINDOW:secretAlive=${SplitClientManager.verifyIncomingPeerSecret(secret)}"
            },
        )
        SplitClientManager.createManualPairingCode()
        assertNotNull(SplitClientManager.statusSnapshot().pairingCode)

        SplitClientManager.onSelfDestruct(wipe = true)

        assertTrue(trace.isNotEmpty())
        assertEquals("CMD:PEER_SELF_DESTRUCT:wipe=true:secretAlive=true", trace.first())
        assertTrue(trace.any { it.startsWith("RESTORE_WINDOW:") })
        assertFalse(SplitClientManager.verifyIncomingPeerSecret(secret), "In-memory secret must be wiped")

        val snap = SplitClientManager.statusSnapshot()
        assertEquals(SplitRole.STANDALONE, snap.role)
        assertEquals(SplitLifecycleState.IDLE, snap.state)
        assertNull(snap.pairingCode)
        assertNull(snap.peer)

        assertFalse(Files.exists(meteorBounceDir))
        assertFalse(Files.exists(logsDir))
        assertTrue(Files.exists(savesDir.resolve("level.dat")), "User world saves must survive split artifact wipe")
    }

    @Test
    fun `loopback peer REST routes enforce X-MB-Split-Secret without exposing lb_code`(
        @TempDir tempDir: Path,
    ) {
        val secret = SplitPeerAuth.generateSecret()
        val authCode = "primary-browser-lb-code"

        SplitClientManager.resetForTest()
        SplitClientManager.installTestPendingLaunch(
            linkSecret = secret,
            slotId = "alt-1",
            primaryGameDir = tempDir,
            bootstrap = createTestBootstrap(),
        )

        val server = startSplitTestServer(authCode)
        try {
            val port = kotlinx.coroutines.runBlocking {
                server.engine.resolvedConnectors().first().port
            }
            verifyPeerRegisterAndTelemetryRoutes(port, secret, authCode)
        } finally {
            server.stop(200, 500)
            SplitClientManager.resetForTest()
        }
    }

    private fun followCommand(x: Double, dimension: String): SplitPeerCommand = SplitPeerCommand(
        type = SplitCommandType.FOLLOW_MAIN,
        targetX = x,
        targetY = 64.0,
        targetZ = 0.0,
        targetDimension = dimension,
        followRadius = 3.0,
    )

    private fun createTestBootstrap(): SplitBootstrapPayload = SplitBootstrapPayload(
        primaryPort = 0,
        layout = SplitLayout.SIDE_BY_SIDE_50_50,
        swapSides = false,
        borderless = false,
        focusFollowsAudio = true,
        targetRect = SplitRect(0, 0, 720, 900),
        proxy = Proxy(
            host = "198.51.100.10",
            port = 1080,
            credentials = Proxy.Credentials("proxyUser", "proxyPass"),
            type = Proxy.Type.SOCKS5,
        ),
        account = SplitAccountBootstrap(
            mode = SplitAccountMode.CRACKED,
            username = "AltScout",
            uuid = null,
            accessToken = null,
            accountType = null,
            onlineUuid = false,
        ),
        autoJoinServerAddress = null,
        autoJoinForcedProtocol = null,
        autoJoinLanPort = null,
        autoVaultLogin = false,
    )

    private fun startSplitTestServer(authCode: String) = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
        install(StatusPages) {
            exception<HttpStatusException> { call, cause ->
                call.respond(cause.status, cause.body)
            }
        }
        installGson(interopGson)
        install(AuthPlugin) {
            this.authCode = authCode
            this.mcpAuthToken = null
        }
        routing {
            splitPeerRoutes()
            splitUiRoutes()
        }
    }.also { it.start(wait = false) }

    private fun verifyPeerRegisterAndTelemetryRoutes(port: Int, secret: String, authCode: String) {
        val http = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val jsonType = "application/json".toMediaType()
        val registerBody = """{"pid":12345,"secondaryInteropPort":25001,"secondaryPeerSecret":"sec2","slotId":"alt-1"}"""
            .toRequestBody(jsonType)

        http.newCall(
            Request.Builder().url("http://127.0.0.1:$port/split-peer/register").post(registerBody).build(),
        ).execute().use { assertEquals(403, it.code) }

        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/register")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, "wrong-secret")
                .post(registerBody)
                .build(),
        ).execute().use { assertEquals(403, it.code) }

        http.newCall(
            Request.Builder().url("http://127.0.0.1:$port/api/v1/client/split/status").get().build(),
        ).execute().use { assertEquals(401, it.code) }

        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/register")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
                .post(registerBody)
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val bodyStr = resp.body.string()
            assertTrue(bodyStr.contains("proxyPass"), "Loopback register payload must preserve proxy credentials for P2")
            assertTrue(bodyStr.contains("AltScout"))
            assertFalse(bodyStr.contains(authCode), "Primary lb_code must never leak to P2")
            val decoded = fileGson.fromJson(bodyStr, SplitBootstrapPayload::class.java)
            assertEquals("proxyPass", decoded.proxy?.credentials?.password)
        }

        val telemetryJson = """{"pid":12345,"username":"AltScout","onlineAccount":false,"isLanWorld":false,"companionMode":"IDLE","opSecLocked":false,"windowFocused":true,"updatedAtMs":1000}"""
            .toRequestBody(jsonType)
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/telemetry")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, "bad")
                .post(telemetryJson)
                .build(),
        ).execute().use { assertEquals(403, it.code) }

        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/telemetry")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
                .post(telemetryJson)
                .build(),
        ).execute().use { assertEquals(204, it.code) }

        assertTrue(isSensitiveInteropUri("/api/v1/client/split/launch"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/split/status"))
    }

    @Test
    fun `vault lookup prefers unlocked User tier, reports VAULT_LOCKED_ON_PRIMARY, and commits registered password`(
        @TempDir vaultDir: Path,
    ) {
        val vault = ServerAuthVault(vaultDir, pbkdf2Iterations = 1_000)
        vault.initializeUserVault("MasterPass123!".toCharArray())
        vault.putEntry("play.example.net", "AltScout", "UserTierPass!", VaultTier.USER)
        vault.putEntry("play.example.net", "AltScout", "McpTierPass!", VaultTier.MCP)

        // Unlocked User Vault prefers USER tier
        val (userPw, userErr) = SplitClientManager.resolveVaultCredentialForPeer(vault, "play.example.net", "AltScout")
        assertNull(userErr)
        assertEquals("UserTierPass!", userPw)

        // Locked User Vault falls back to MCP when MCP entry exists
        vault.lockUserVault()
        val (mcpPw, mcpErr) = SplitClientManager.resolveVaultCredentialForPeer(vault, "play.example.net", "AltScout")
        assertNull(mcpErr)
        assertEquals("McpTierPass!", mcpPw)

        // Locked User Vault with NO MCP entry returns VAULT_LOCKED_ON_PRIMARY
        val (missingPw, lockedErr) = SplitClientManager.resolveVaultCredentialForPeer(vault, "play.example.net", "OtherAlt")
        assertNull(missingPw)
        assertNotNull(lockedErr)
        assertEquals("VAULT_LOCKED_ON_PRIMARY", lockedErr!!.status)

        // Commit newly registered password into MCP when User Vault is locked
        SplitClientManager.commitRegisteredVaultPassword(vault, "play.other.net", "NewAlt", "FreshRegPass99!")
        val mcpLookup = vault.lookup("play.other.net", "NewAlt", includeUserVault = false, includeMcpVault = true)
        assertEquals(VaultTier.MCP, mcpLookup?.source)
        assertEquals("FreshRegPass99!", mcpLookup?.entry?.password)

        // Commit newly registered password into USER when User Vault is unlocked
        assertTrue(vault.unlockUserVault("MasterPass123!".toCharArray()))
        SplitClientManager.commitRegisteredVaultPassword(vault, "play.third.net", "NewAlt2", "UserRegPass88!")
        val userLookup = vault.lookup("play.third.net", "NewAlt2", includeUserVault = true, includeMcpVault = false)
        assertEquals(VaultTier.USER, userLookup?.source)
        assertEquals("UserRegPass88!", userLookup?.entry?.password)
    }

    @Test
    fun `resolveAllowedOfflineLanUsername returns null for online P2 and username for cracked P2`() {
        assertNull(
            SplitClientManager.resolveAllowedOfflineLanUsername(
                telemetry = telemetrySnapshot(x = 0.0).copy(username = "OnlineAlt", onlineAccount = true),
                lastLaunchedUsername = "OnlineAlt",
                lastLaunchedOnlineAccount = true,
            ),
        )
        assertNull(
            SplitClientManager.resolveAllowedOfflineLanUsername(
                telemetry = null,
                lastLaunchedUsername = "OnlineAlt",
                lastLaunchedOnlineAccount = true,
            ),
        )
        assertEquals(
            "CrackedAlt",
            SplitClientManager.resolveAllowedOfflineLanUsername(
                telemetry = telemetrySnapshot(x = 0.0).copy(username = "CrackedAlt", onlineAccount = false),
                lastLaunchedUsername = "FallbackName",
                lastLaunchedOnlineAccount = false,
            ),
        )
        assertEquals(
            "FallbackOffline",
            SplitClientManager.resolveAllowedOfflineLanUsername(
                telemetry = null,
                lastLaunchedUsername = "FallbackOffline",
                lastLaunchedOnlineAccount = false,
            ),
        )
    }

    @Test
    fun `onInteropServerReady waits for onClientInitialized before registering Secondary`() {
        SplitClientManager.resetForTest()
        try {
            val registeredPorts = ArrayList<Int>()
            SplitClientManager.installTestHandshakingSecondaryForInitTest(
                primaryPort = 15000,
                linkSecret = SplitPeerAuth.generateSecret(),
                secondaryPeerSecret = SplitPeerAuth.generateSecret(),
            ) { params ->
                registeredPorts += params.secondaryInteropPort
            }

            SplitClientManager.onInteropServerReady(15001)
            assertTrue(registeredPorts.isEmpty(), "Registration must wait until ConfigSystem.loadAll() completes")

            SplitClientManager.onClientInitialized()
            assertEquals(listOf(15001), registeredPorts)
        } finally {
            SplitClientManager.resetForTest()
        }
    }

    @Test
    fun `buildSavedAltBootstrap wraps login failures in IllegalStateException without leaking tokens`() {
        val primary = PrimaryIdentity("MainPlayer", UUID.fromString("11111111-2222-3333-4444-555555555555"))
        val altId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val req = SplitLaunchRequest(accountMode = SplitAccountMode.SAVED_ALT, savedAccountId = 0)
        val candidate = AccountCandidate(0, "AltScout", altId, isCracked = false)

        val err = assertThrows(IllegalStateException::class.java) {
            SplitClientManager.buildSavedAltBootstrap(req, primary, candidate, "microsoft") {
                throw java.io.IOException("Refresh failed with access_token=secretJwt123")
            }
        }
        assertTrue(err.message.orEmpty().contains("AltScout"))
        assertFalse(err.message.orEmpty().contains("secretJwt123"))
    }

    @Test
    fun `Primary closeSecondary with killProcess=false dispatches PEER_DETACH and resets Primary`(@TempDir tempDir: Path) {
        val secret = SplitPeerAuth.generateSecret()
        val dispatched = CopyOnWriteArrayList<SplitPeerCommand>()
        var p1Restored = false

        SplitClientManager.resetForTest()
        try {
            SplitClientManager.installTestLinkedSession(
                linkSecret = secret,
                secondaryPort = 19999,
                secondarySecret = SplitPeerAuth.generateSecret(),
                primaryGameDir = tempDir,
                commandDispatcher = { _, _, cmd ->
                    dispatched += cmd
                    SplitCommandResult(true, "DETACHED", "ok")
                },
                windowRestoreAction = { p1Restored = true },
            )

            val snap = SplitClientManager.closeSecondary(killProcess = false)
            assertEquals(listOf(SplitCommandType.PEER_DETACH), dispatched.map { it.type })
            assertTrue(p1Restored)
            assertEquals(SplitRole.STANDALONE, snap.role)
            assertEquals(SplitLifecycleState.IDLE, snap.state)
        } finally {
            SplitClientManager.resetForTest()
        }
    }

    @Test
    fun `Secondary detach notifies Primary over loopback split-peer detach and resets both peers`(@TempDir tempDir: Path) {
        val secret = SplitPeerAuth.generateSecret()
        var p1Restored = false
        SplitClientManager.resetForTest()
        SplitClientManager.installTestLinkedSession(
            linkSecret = secret,
            secondaryPort = 19999,
            secondarySecret = SplitPeerAuth.generateSecret(),
            primaryGameDir = tempDir,
            windowRestoreAction = { p1Restored = true },
        )
        val server = startSplitTestServer("primary-browser-lb-code")
        try {
            val port = kotlinx.coroutines.runBlocking { server.engine.resolvedConnectors().first().port }
            verifyLoopbackDetachEndpoint(port, secret)
            assertTrue(p1Restored)
            val p1After = SplitClientManager.statusSnapshot()
            assertEquals(SplitRole.STANDALONE, p1After.role)
            assertEquals(SplitLifecycleState.IDLE, p1After.state)
            assertFalse(SplitClientManager.verifyIncomingPeerSecret(secret))

            var notifiedTarget: Pair<Int, String>? = null
            var p2Restored = false
            SplitClientManager.resetForTest()
            SplitClientManager.installTestSecondarySession(
                primaryPort = port,
                linkSecret = secret,
                secondaryPeerSecret = SplitPeerAuth.generateSecret(),
                windowRestoreAction = { p2Restored = true },
                detachNotifier = { p, s -> notifiedTarget = p to s },
            )
            val p2After = SplitClientManager.closeSecondary(killProcess = false)
            assertEquals(port to secret, notifiedTarget)
            assertTrue(p2Restored)
            assertEquals(SplitRole.STANDALONE, p2After.role)
            assertEquals(SplitLifecycleState.IDLE, p2After.state)
        } finally {
            server.stop(200, 500)
            SplitClientManager.resetForTest()
        }
    }

    private fun verifyLoopbackDetachEndpoint(port: Int, secret: String) {
        val http = OkHttpClient.Builder().build()
        val emptyJson = "{}".toRequestBody("application/json".toMediaType())

        http.newCall(Request.Builder().url("http://127.0.0.1:$port/split-peer/detach").post(emptyJson).build())
            .execute().use { assertEquals(403, it.code) }
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/detach")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, "wrong-secret")
                .post(emptyJson)
                .build(),
        ).execute().use { assertEquals(403, it.code) }
        assertEquals(SplitRole.PRIMARY, SplitClientManager.statusSnapshot().role)

        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:$port/split-peer/detach")
                .header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
                .post(emptyJson)
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val res = interopGson.fromJson(resp.body.string(), SplitCommandResult::class.java)
            assertTrue(res.ok)
            assertEquals("DETACHED", res.status)
        }
    }
}

private data class FollowGoalCall(val x: Int, val y: Int, val z: Int, val radius: Int)

private class RecordingCompanionActions(
    private val opSecLocked: Boolean,
) : CompanionActions {
    val invokedCallbacks = ArrayList<String>()
    val followGoals = ArrayList<FollowGoalCall>()
    var pose: CompanionPose? = CompanionPose(0.0, 64.0, 0.0, "minecraft:overworld")

    override fun isOpSecLocked(): Boolean = opSecLocked

    override fun currentPose(): CompanionPose? = pose

    override fun isModulePassive(moduleName: String): Boolean =
        moduleName.equals("HUD", ignoreCase = true)

    override fun joinServer(address: String, forcedProtocolVersion: Int?): SplitCommandResult {
        invokedCallbacks += "JOIN_SERVER:$address"
        return SplitCommandResult(true, "CONNECTING", "ok")
    }

    override fun joinLan(lanPort: Int): SplitCommandResult {
        invokedCallbacks += "JOIN_LAN:$lanPort"
        return SplitCommandResult(true, "CONNECTING", "ok")
    }

    override fun vaultLogin(serverAddress: String?, username: String?, password: String?): SplitCommandResult {
        invokedCallbacks += "VAULT_LOGIN"
        return SplitCommandResult(true, "AUTHENTICATED", "ok")
    }

    override fun setFollowGoalNear(x: Int, y: Int, z: Int, radius: Int): Boolean {
        invokedCallbacks += "FOLLOW:$x,$y,$z,$radius"
        followGoals += FollowGoalCall(x, y, z, radius)
        return true
    }

    override fun gotoBlock(x: Int, y: Int, z: Int): Boolean {
        invokedCallbacks += "GOTO:$x,$y,$z"
        return true
    }

    override fun stopPathing() {
        invokedCallbacks += "STOP_PATHING"
    }

    override fun stopAllTasks() {
        invokedCallbacks += "STOP_ALL"
    }

    override fun runBaritoneCommand(command: String): SplitCommandResult {
        invokedCallbacks += "BARITONE:$command"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun runGoalCommand(command: String): SplitCommandResult {
        invokedCallbacks += "GOAL:$command"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun toggleModule(moduleName: String, enabled: Boolean?): SplitCommandResult {
        invokedCallbacks += "TOGGLE:$moduleName"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun sendChatOrCommand(text: String): SplitCommandResult {
        invokedCallbacks += "CHAT:$text"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun updateWindow(cmd: SplitPeerCommand): SplitCommandResult {
        invokedCallbacks += "UPDATE_WINDOW"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun focusWindow(): SplitCommandResult {
        invokedCallbacks += "FOCUS_WINDOW"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun disconnect(): SplitCommandResult {
        invokedCallbacks += "DISCONNECT"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun shutdown(): SplitCommandResult {
        invokedCallbacks += "SHUTDOWN"
        return SplitCommandResult(true, "OK", "ok")
    }

    override fun detach(): SplitCommandResult {
        invokedCallbacks += "DETACH"
        return SplitCommandResult(true, "DETACHED", "ok")
    }

    override fun selfDestruct(wipe: Boolean): SplitCommandResult {
        invokedCallbacks += "SELF_DESTRUCT:$wipe"
        return SplitCommandResult(true, "DESTRUCTING", "ok")
    }
}
