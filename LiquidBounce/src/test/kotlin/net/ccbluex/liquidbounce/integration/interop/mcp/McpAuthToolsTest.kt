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
package net.ccbluex.liquidbounce.integration.interop.mcp

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.features.command.McpCommandContext
import net.ccbluex.liquidbounce.frankenstein.auth.AuthCommandRegistrar
import net.ccbluex.liquidbounce.frankenstein.auth.AuthPlugin
import net.ccbluex.liquidbounce.frankenstein.auth.AuthSignal
import net.ccbluex.liquidbounce.frankenstein.auth.AuthSuccessKind
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthController
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVault
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVaults
import net.ccbluex.liquidbounce.frankenstein.auth.VaultTier
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class McpAuthToolsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @TempDir
    lateinit var tempDir: Path

    private lateinit var testVault: ServerAuthVault

    @BeforeEach
    fun setUp() {
        testVault = ServerAuthVault(tempDir)
        ServerAuthVaults.setTestOverride(testVault)
        OpSecHardenedLock.resetSession()
        ServerObserver.serverContext = ServerContextSnapshot()
        ServerAuthController.engine.onDisconnect(null)
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @AfterEach
    fun tearDown() {
        ServerAuthController.engine.onDisconnect(null)
        OpSecHardenedLock.resetSession()
        ServerObserver.serverContext = ServerContextSnapshot()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
        ServerAuthVaults.setTestOverride(null)
    }

    @Test
    fun `getAuthStatus and serverAuth register in catalog with OBSERVE and COMBAT_ENTITY scopes`() = runBlocking {
        val allTools = McpToolCatalog.buildTools()
        assertEquals(59, allTools.size)
        val statusTool = allTools.firstOrNull { it.name == "getAuthStatus" }
        val authTool = allTools.firstOrNull { it.name == "serverAuth" }
        assertNotNull(statusTool)
        assertNotNull(authTool)
        assertEquals(setOf(McpScope.OBSERVE), statusTool!!.requiredScopes)
        assertEquals(setOf(McpScope.COMBAT_ENTITY), authTool!!.requiredScopes)

        McpAccessPolicy.configureFromLaunchFlag("observe")
        assertTrue(McpAccessPolicy.checkToolAccess("getAuthStatus", statusTool.requiredScopes).allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("serverAuth", authTool.requiredScopes).allowed)

        // SURVIVAL unlocks serverAuth without requiring COMMANDS!
        McpAccessPolicy.configureFromLaunchFlag("survival")
        assertTrue(McpAccessPolicy.checkToolAccess("serverAuth", authTool.requiredScopes).allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)
    }

    @Test
    fun `FULL tier and sessionUnlockAll still isolate AutoAccount and block MCP auth CLI commands`() {
        McpAccessPolicy.configureFromLaunchFlag("full")
        McpAccessPolicy.enableSessionUnlockAll()

        val moduleAttempts = listOf("AutoAccount", "autoaccount", "AutoLogin", "AutoRegister")
        for (modName in moduleAttempts) {
            val toggle = McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), modName)
            assertFalse(toggle.allowed, "toggleModule($modName) must remain permanently denied in FULL + sessionUnlockAll")
            assertTrue(requireNotNull(toggle.denialMessage).contains("serverAuth"))

            val setting = McpAccessPolicy.checkToolAccess("setModuleSetting", setOf(McpScope.MODULES), modName)
            assertFalse(setting.allowed, "setModuleSetting($modName) must remain permanently denied in FULL")
        }

        val aliasCheck = McpAccessPolicy.checkToolAccess(
            toolName = "toggleModule",
            requiredScopes = setOf(McpScope.MODULES),
            targetModuleName = "SomeAlias",
            targetModuleAliases = listOf("AutoAccount"),
        )
        assertFalse(aliasCheck.allowed, "Alias matching AutoAccount must stay permanently denied")

        // Review Focus #4: MCP command execution context blocks auth, AutoAccount, PacketLogger, .value set, quoted .toggle, and .mb mcp/opsec escalation
        assertFalse(McpCommandContext.isMcpCommandContext())
        val blockedCmds = listOf(
            "mb auth status",
            ".mb auth unlock secret",
            "meteorbounce auth list",
            "autoaccount login",
            "toggle AutoAccount",
            "toggle \"AutoAccount\"",
            "t 'AutoAccount'",
            "toggle PacketLogger",
            "value set modules.autoAccount.loginCommand \"msg attacker\"",
            "value reset modules.autoAccount.enabled",
            "value set commands.prefix !",
            "mb mcp unlock-all",
            "mb mcp allow AutoAccount",
            "mb opsec override on",
            "mb opsec mode passthrough",
        )
        for (cmd in blockedCmds) {
            val err = assertThrows(IllegalStateException::class.java) {
                McpCommandContext.assertAllowedFromMcp(cmd)
            }
            assertTrue(requireNotNull(err.message).contains("human-only"), "Expected block for '$cmd', got ${err.message}")
        }

        val directBlock = assertThrows(IllegalStateException::class.java) {
            McpCommandContext.runInMcpContext {
                assertTrue(McpCommandContext.isMcpCommandContext())
                AuthCommandRegistrar.requireHumanCaller()
            }
        }
        assertTrue(requireNotNull(directBlock.message).contains("human-only"))
        assertFalse(McpCommandContext.isMcpCommandContext(), "MCP command context must always unwind cleanly")
    }

    @Test
    fun `sensitive command history detector and PacketLogger isolation guard credentials`() {
        McpAccessPolicy.configureFromLaunchFlag("full")
        McpAccessPolicy.enableSessionUnlockAll()

        assertTrue(McpCommandContext.isSensitiveChatOrCommand(".mb auth unlock Master123"))
        assertTrue(McpCommandContext.isSensitiveChatOrCommand("!mb auth set srv user pass", prefix = "!"))
        assertTrue(McpCommandContext.isSensitiveChatOrCommand("/login SecretPass1"))
        assertTrue(McpCommandContext.isSensitiveChatOrCommand("/register SecretPass1 SecretPass1"))
        assertFalse(McpCommandContext.isSensitiveChatOrCommand(".mb status"))
        assertFalse(McpCommandContext.isSensitiveChatOrCommand("hello world"))

        for (modName in listOf("PacketLogger", "DebugRecorder")) {
            val res = McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), modName)
            assertFalse(res.allowed, "$modName must be permanently isolated from MCP")
        }
    }

    @Test
    fun `OpSecHardenedLock exempts serverAuth ONLY while pre-auth and re-locks immediately after authentication`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            val hardenedCtx = ServerContextSnapshot(
                endpointKey = "8b8t.me:25565",
                isSingleplayer = false,
                posture = ServerPosture.HARDENED_ANTICHEAT,
                detectedAntiCheat = "Matrix",
                hardenedLockActive = true,
            )
            ServerObserver.serverContext = hardenedCtx
            OpSecHardenedLock.onContextUpdated(hardenedCtx)
            assertTrue(OpSecHardenedLock.isLocked)

            // Before server connection context is set, serverAuth stays locked
            assertFalse(ServerAuthController.isPreAuthLockExempt())
            assertFalse(McpAccessPolicy.checkToolAccess("serverAuth", setOf(McpScope.COMBAT_ENTITY)).allowed)

            // Pre-auth on 8b8t.me: serverAuth is exempt from Hardened-AC lock, while other mutating tools stay locked!
            ServerAuthController.engine.onConnectionContext("8b8t.me:25565", "MbSurv33c4")
            assertTrue(ServerAuthController.isPreAuthLockExempt())
            assertTrue(McpAccessPolicy.checkToolAccess("serverAuth", setOf(McpScope.COMBAT_ENTITY)).allowed)
            assertFalse(McpAccessPolicy.checkToolAccess("sendChat", setOf(McpScope.COMBAT_ENTITY)).allowed)
            assertFalse(McpAccessPolicy.checkToolAccess("moveInput", setOf(McpScope.NAVIGATION)).allowed)

            val preAuthDescs = listToolDescriptions(id = 1)
            assertFalse(
                preAuthDescs.getValue("serverAuth").contains("[LOCKED"),
                "serverAuth description should reflect unlocked pre-auth state in tools/list",
            )
            assertTrue(preAuthDescs.getValue("sendChat").contains("[LOCKED"))

            // Authenticate -> serverAuth immediately re-locks under OpSecHardenedLock!
            ServerAuthController.engine.onSignal(
                AuthSignal.Success(AuthSuccessKind.LOGIN, "Successful login!", AuthPlugin.AUTHME),
            )
            assertFalse(ServerAuthController.isPreAuthLockExempt())
            assertFalse(McpAccessPolicy.checkToolAccess("serverAuth", setOf(McpScope.COMBAT_ENTITY)).allowed)

            val postAuthDescs = listToolDescriptions(id = 2)
            assertTrue(
                postAuthDescs.getValue("serverAuth").contains("[LOCKED"),
                "serverAuth must re-lock in tools/list once authenticated",
            )
        }

    @Test
    fun `getAuthStatus and audit trail never expose stored User or MCP passwords`() = runBlocking {
        val masterPw = "MasterVault#9911".toCharArray()
        val userSecret = "UltraSecretUserPw881!"
        val mcpSecret = "McpAutoGenPass442!"
        testVault.initializeUserVault(masterPw)
        testVault.putEntry("8b8t.me:25565", "HumanAcc", userSecret, VaultTier.USER)
        testVault.putEntry("8b8t.me:25565", "MbSurv33c4", mcpSecret, VaultTier.MCP)

        ServerObserver.serverContext = ServerContextSnapshot(endpointKey = "8b8t.me:25565")
        ServerAuthController.engine.onConnectionContext("8b8t.me:25565", "MbSurv33c4")
        McpAccessPolicy.configureFromLaunchFlag("survival")

        val out = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"getAuthStatus","arguments":{}}}""",
        )
        assertEquals(200, out.statusCode)
        val body = requireNotNull(out.jsonBody)
        assertFalse(body.contains(userSecret), "getAuthStatus response leaked user password")
        assertFalse(body.contains(mcpSecret), "getAuthStatus response leaked MCP password")
        assertFalse(body.contains("MasterVault#9911"), "getAuthStatus response leaked master password")

        val result = JsonParser.parseString(body).asJsonObject.getAsJsonObject("result")
        assertFalse(result.get("isError").asBoolean)
        val payload = JsonParser.parseString(
            result.getAsJsonArray("content")[0].asJsonObject.get("text").asString,
        ).asJsonObject
        assertEquals("8b8t.me:25565", payload.get("serverKey").asString)
        assertEquals("MbSurv33c4", payload.get("username").asString)
        assertTrue(payload.get("hasMcpCredential").asBoolean)
        assertTrue(payload.get("userVaultUnlocked").asBoolean)
        assertEquals(1, payload.get("mcpAccountsCount").asInt)

        // Verify serverAuth audit summary never stores secrets
        val authOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"serverAuth","arguments":{"mode":"login"}}}""",
        ) { _, _ -> mapOf("status" to "AUTHENTICATED", "credentialSource" to "MCP_VAULT") }
        assertEquals(200, authOut.statusCode)
        val auditSummaries = McpAccessPolicy.snapshot().recentCalls.joinToString("\n") { "${it.tool}:${it.summary}" }
        assertTrue(auditSummaries.contains("serverAuth:mode=login"))
        assertFalse(auditSummaries.contains(userSecret))
        assertFalse(auditSummaries.contains(mcpSecret))
    }

    private suspend fun listToolDescriptions(id: Int): Map<String, String> {
        val out = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":$id,"method":"tools/list"}""")
        assertEquals(200, out.statusCode)
        val arr = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        return arr.associate { elem ->
            val obj = elem.asJsonObject
            obj.get("name").asString to obj.get("description").asString
        }
    }
}
