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

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.StringReader
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.event.ALL_EVENT_CLASSES
import net.ccbluex.liquidbounce.event.EventHook
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.eventName
import net.ccbluex.liquidbounce.event.events.AntiCheatStatusEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.features.command.commands.client.buildAcHygieneLines
import net.ccbluex.liquidbounce.features.command.commands.client.buildAcStatusLines
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleFlagCheck
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import net.ccbluex.liquidbounce.integration.interop.HttpStatusException
import net.ccbluex.liquidbounce.integration.interop.installGson
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.integration.interop.mcp.McpInteropServer
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import net.ccbluex.liquidbounce.integration.interop.protocol.event.WebSocketEvent
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.antiCheatRoutes
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.phys.Vec3
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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

private const val TEST_AC_AUTH_CODE = "ac-test-internal-auth-16"
private const val TEST_AC_MCP_TOKEN = "ac-test-mcp-token-24chars"

private val EXPECTED_STATUS_TOP_KEYS = setOf(
    "adaptEnabled", "detectedProfile", "detectedProfileId", "activeProfile", "activeProfileId",
    "manualProfileId", "confidence", "strictness", "strictnessLabel", "serverBrand",
    "pingCount", "pingRateHz", "evidence", "hygiene", "hygieneStats", "activeAdaptations",
    "flagsTotal", "flagRatePerMinute", "ignoredTeleports", "watchdogEnabled",
    "autoResumeCooldownSec", "exemptModules", "pausedModules", "recentEvents", "updatedAtMs",
)

private val VALID_AC_COMMANDS = listOf(
    "mb ac", "mb ac status", "mb anticheat", "meteorbounce ac status",
    "mb ac adapt on", "mb ac adapt off",
    "mb ac profile auto", "mb ac profile grim", "mb ac profile ncp", "mb ac profile anarchy",
    "mb ac profile vulcan", "mb ac profile polar", "mb ac profile intave", "mb ac profile matrix",
    "mb ac profile spartan", "mb ac profile karhu", "mb ac profile verus", "mb ac profile hypixel",
    "mb ac profile vanilla",
    "mb ac strictness conservative", "mb ac strictness balanced", "mb ac strictness loose",
    "mb ac hygiene", "mb ac restore", "mb ac probe",
    "mb ac exempt", "mb ac exempt list", "mb ac exempt add Speed",
    "mb ac exempt add Elytra Fly - Meteor", "mb ac exempt remove Speed",
)

class AntiCheatRoutesAndCommandTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private var savedHumanSmoothing: Boolean = true
    private var savedJitterAmount: Float = 0.05f

    @BeforeEach
    fun setUp() {
        savedHumanSmoothing = UniversalRotationBridge.humanSmoothingEnabled
        savedJitterAmount = UniversalRotationBridge.jitterAmount
        UniversalRotationBridge.humanSmoothingEnabled = false
        UniversalRotationBridge.jitterAmount = 0.05f
        SelfDestruct.isDestructed = false
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
        AntiCheatService.resetForTesting()
    }

    @AfterEach
    fun tearDown() {
        AntiCheatService.resetForTesting()
        UniversalRotationBridge.humanSmoothingEnabled = savedHumanSmoothing
        UniversalRotationBridge.jitterAmount = savedJitterAmount
        SelfDestruct.isDestructed = false
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `AuthPlugin marks anticheat routes sensitive and rejects unauthenticated requests with 401`() = runBlocking {
        assertTrue(isSensitiveInteropUri("/api/v1/client/anticheat/status"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/anticheat/config"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/anticheat/restore"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/anticheat/exempt"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/anticheat/probe"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%61nticheat/config"))

        val server = startAntiCheatTestServer()
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client/anticheat"
            val http = OkHttpClient()

            http.getReq("$base/status").use { assertEquals(401, it.code) }
            http.postReq("$base/config", """{"adaptEnabled":true}""").use { assertEquals(401, it.code) }
            http.postReq("$base/restore", "{}").use { assertEquals(401, it.code) }
            http.postReq("$base/exempt", """{"module":"Speed","exempt":true}""").use { assertEquals(401, it.code) }
            http.postReq("$base/probe", "{}").use { assertEquals(401, it.code) }

            http.getReq("$base/status", bearer = TEST_AC_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.postReq("$base/config", """{"adaptEnabled":true}""", bearer = TEST_AC_MCP_TOKEN).use {
                assertEquals(401, it.code)
            }
            http.getReq("$base/status", origin = "http://127.0.0.1:4173").use { assertEquals(401, it.code) }
            http.postReq("$base/config", """{"adaptEnabled":true}""", origin = "http://127.0.0.1:4173").use {
                assertEquals(401, it.code)
            }

            http.getReq("$base/status", bearer = TEST_AC_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertFalse(JsonParser.parseString(resp.body.string()).asJsonObject.get("adaptEnabled").asBoolean)
            }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `statusPayload JSON matches every field and null contract in anticheat ts`() {
        seedRichStatusState()
        val json = JsonParser.parseString(interopGson.toJson(AntiCheatService.statusPayload())).asJsonObject

        assertEquals(EXPECTED_STATUS_TOP_KEYS, json.keySet(), "Top-level keys must match anticheat.ts exactly")
        assertEquals(true, json.get("adaptEnabled").asBoolean)
        assertEquals("GrimAC", json.get("activeProfile").asString)
        assertEquals("grim", json.get("activeProfileId").asString)
        assertEquals("grim", json.get("manualProfileId").asString)
        assertEquals("balanced", json.get("strictness").asString)
        assertEquals("Balanced", json.get("strictnessLabel").asString)
        assertTrue(json.get("serverBrand").isJsonNull, "serverBrand must serialize as explicit JSON null")

        assertHygieneAndAdaptationSchema(json)
        assertWatchdogEventAndPauseSchema(json)
    }

    @Test
    fun `updateConfig restoreAll setExempt and onSelfDestruct enforce reversible adaptation and clamping`() {
        assertFalse(AntiCheatService.adaptEnabled)
        assertEquals(AntiCheatProfile.AUTO, AntiCheatService.manualProfile)
        assertEquals(AdaptStrictness.BALANCED, AntiCheatService.strictness)

        val updated = AntiCheatService.updateConfig(
            adaptEnabled = true,
            manualProfile = AntiCheatProfile.GRIM_AC,
            strictness = AdaptStrictness.CONSERVATIVE,
            hygienePatch = HygienePatch(dedupSlot = false, timerBudgetGuard = false),
            autoResumeCooldownSec = 999,
        )
        assertTrue(updated.adaptEnabled)
        assertEquals("grim", updated.activeProfileId)
        assertEquals("conservative", updated.strictness)
        assertEquals(120, updated.autoResumeCooldownSec)
        assertFalse(updated.hygiene.dedupSlot)
        assertTrue(updated.hygiene.rotationSanitizer)
        assertFalse(updated.hygiene.timerBudgetGuard)
        assertEquals(ModuleFlagCheck.AntiCheatPreset.GRIM_AC, ModuleFlagCheck.currentPreset)
        assertTrue(UniversalRotationBridge.humanSmoothingEnabled)
        assertEquals(0.08f, UniversalRotationBridge.jitterAmount, 1e-4f)
        assertEquals(0, AntiCheatService.updateConfig(autoResumeCooldownSec = -5).autoResumeCooldownSec)

        assertTrue("Speed" in AntiCheatService.setExempt("Speed", true).exemptModules)
        assertFalse("Speed" in AntiCheatService.setExempt("Speed", false).exemptModules)
        assertThrows(IllegalArgumentException::class.java) { AntiCheatService.setExempt("   ", true) }

        val restored = AntiCheatService.restoreAll()
        assertFalse(restored.adaptEnabled)
        assertTrue(restored.activeAdaptations.isEmpty())
        assertFalse(UniversalRotationBridge.humanSmoothingEnabled)
        assertEquals(0.05f, UniversalRotationBridge.jitterAmount, 1e-4f)
    }

    @Test
    fun `onSelfDestruct disables adapt wipes exempt and user pins and clears hygiene and watchdog state`() {
        AntiCheatService.updateConfig(adaptEnabled = true, manualProfile = AntiCheatProfile.VULCAN)
        AntiCheatService.setExempt("Speed", true)
        AntiCheatService.setExempt("ElytraFly", true)
        UniversalRotationBridge.jitterAmount = 0.09f
        AntiCheatService.adapter.markUserPinned("UniversalRotationBridge.Jitter")
        assertTrue(UniversalRotationBridge.humanSmoothingEnabled)
        AntiCheatPacketHygiene.engine.onOutgoingSlot(2)
        AntiCheatPacketHygiene.engine.onOutgoingSlot(2)
        AntiCheatService.culpritTracker.onRealSetback(10_000L, 1.2)
        assertTrue(AntiCheatService.statusPayload().flagsTotal > 0)

        AntiCheatService.onSelfDestruct()
        assertEquals(AntiCheatReport.EMPTY, AntiCheatService.currentReport)
        assertEquals(AntiCheatProfile.AUTO, AntiCheatService.manualProfile)
        assertFalse(AntiCheatService.adaptEnabled)
        assertFalse(AntiCheatPacketHygiene.engine.adaptEnabled)
        assertEquals(AntiCheatProfile.UNKNOWN, AntiCheatPacketHygiene.engine.activeProfile)
        assertFalse(UniversalRotationBridge.humanSmoothingEnabled)
        assertEquals(0.09f, UniversalRotationBridge.jitterAmount, 1e-4f)
        assertEquals(0L, AntiCheatPacketHygiene.engine.snapshotStats().totalSanitized)
        assertEquals(0, AntiCheatService.culpritTracker.getRealFlagsTotal())
        assertTrue(AntiCheatService.culpritTracker.getRecentEvents().isEmpty())
        assertTrue(AntiCheatService.culpritTracker.getExemptModules().isEmpty())
        assertTrue(AntiCheatService.statusPayload().exemptModules.isEmpty())
        assertFalse(AntiCheatService.adapter.isExempt("Speed"))

        // User pins must have been cleared by SelfDestruct so a future session adapts Jitter again
        AntiCheatService.updateConfig(
            adaptEnabled = true,
            manualProfile = AntiCheatProfile.GRIM_AC,
            strictness = AdaptStrictness.CONSERVATIVE,
        )
        assertEquals(0.08f, UniversalRotationBridge.jitterAmount, 1e-4f)
    }

    @Test
    fun `watchdogEnabled reflects ModuleFlagCheck enabled state and toggles push WS immediately`() {
        val savedEnabled = ModuleFlagCheck.enabled
        val events = mutableListOf<AntiCheatStatusEvent>()
        val listener = object : EventListener {}
        EventManager.registerEventHook(
            AntiCheatStatusEvent::class.java,
            EventHook<AntiCheatStatusEvent>(listener) { events.add(it) },
        )
        try {
            ModuleFlagCheck.enabled = false
            assertFalse(AntiCheatService.statusPayload().watchdogEnabled)
            assertFalse(AntiCheatService.hudSummary().watchdogEnabled)

            // Prime throttle timestamp via an unrelated update, then immediately toggle FlagCheck
            AntiCheatService.updateConfig(strictness = AdaptStrictness.BALANCED)
            events.clear()

            ModuleFlagCheck.enabled = true
            AntiCheatService.handleModuleToggle(ModuleToggleEvent(ModuleFlagCheck.name, hidden = false, enabled = true))
            assertTrue(AntiCheatService.statusPayload().watchdogEnabled)
            assertTrue(AntiCheatService.hudSummary().watchdogEnabled)
            assertEquals(1, events.size, "Toggling FlagCheck must bypass WS throttle and publish immediately")
            assertTrue(events.single().status.watchdogEnabled)
        } finally {
            ModuleFlagCheck.enabled = savedEnabled
            EventManager.unregisterEventHandler(listener)
        }
    }

    @Test
    fun `WorldChangeEvent reapplies Active Adapt preserving user pins while DisconnectEvent clears pins`() {
        AntiCheatService.ensureInitialized()
        AntiCheatService.updateConfig(
            adaptEnabled = true,
            manualProfile = AntiCheatProfile.GRIM_AC,
            strictness = AdaptStrictness.CONSERVATIVE,
        )
        assertTrue(UniversalRotationBridge.humanSmoothingEnabled)
        assertEquals(0.08f, UniversalRotationBridge.jitterAmount, 1e-4f)

        // Manual user tweak pins Jitter during the current server session
        UniversalRotationBridge.jitterAmount = 0.12f
        assertTrue(AntiCheatService.statusPayload().activeAdaptations.any { it.setting == "Jitter" && it.userPinned })

        // Dimension/lobby switch (WorldChangeEvent) keeps Active Adapt applied and preserves user pin
        EventManager.callEvent(WorldChangeEvent(null))
        assertTrue(AntiCheatService.adaptEnabled)
        assertTrue(UniversalRotationBridge.humanSmoothingEnabled)
        assertEquals(0.12f, UniversalRotationBridge.jitterAmount, 1e-4f)
        assertEquals(ModuleFlagCheck.AntiCheatPreset.GRIM_AC, ModuleFlagCheck.currentPreset)

        // DisconnectEvent restores non-pinned overrides and clears user pins so Server B starts fresh
        EventManager.callEvent(DisconnectEvent)
        assertFalse(UniversalRotationBridge.humanSmoothingEnabled)

        AntiCheatService.updateConfig(
            adaptEnabled = true,
            manualProfile = AntiCheatProfile.GRIM_AC,
            strictness = AdaptStrictness.CONSERVATIVE,
        )
        assertEquals(0.08f, UniversalRotationBridge.jitterAmount, 1e-4f)
    }

    @Test
    fun `handlePositionPacket deduplicates identical packet instance and aligns HUD and DTO flagsTotal`() {
        val pkt1 = ClientboundPlayerPositionPacket(
            1,
            PositionMoveRotation(Vec3(1.0, 0.0, 0.0), Vec3.ZERO, 0f, 0f),
            emptySet(),
        )
        val snap = PositionSnapshot(
            nowMs = 20_000L,
            tickCount = 100,
            deltaPos = Vec3(1.5, 0.0, 0.0),
            distance = 1.5,
            targetYaw = 0f,
            targetPitch = 0f,
            deltaYaw = 0f,
            deltaPitch = 0f,
            forcedRotation = false,
            forcedRotationOnly = false,
            isDeadOrSpectator = false,
        )

        val first = AntiCheatService.handlePositionPacketForTest(pkt1, snap)
        assertNotNull(first)
        assertTrue(first!!.isRealSetback)
        assertEquals(1, AntiCheatService.statusPayload().flagsTotal)
        assertEquals(1, AntiCheatService.hudSummary().flagsTotal)

        // Same packet instance (TOCTOU double-delivery) must be dropped cleanly
        val duplicate = AntiCheatService.handlePositionPacketForTest(pkt1, snap)
        assertNull(duplicate)
        assertEquals(1, AntiCheatService.statusPayload().flagsTotal)

        // Distinct packet instance is processed normally
        val pkt2 = ClientboundPlayerPositionPacket(
            2,
            PositionMoveRotation(Vec3(1.0, 0.0, 0.0), Vec3.ZERO, 0f, 0f),
            emptySet(),
        )
        val second = AntiCheatService.handlePositionPacketForTest(pkt2, snap.copy(nowMs = 20_500L))
        assertNotNull(second)
        assertEquals(2, AntiCheatService.statusPayload().flagsTotal)
        assertEquals(2, AntiCheatService.hudSummary().flagsTotal)
    }

    @Test
    fun `AntiCheatPacketHygiene onRealSetback protects all N full game ticks before expiring`() {
        AntiCheatService.updateConfig(adaptEnabled = true, manualProfile = AntiCheatProfile.GRIM_AC)

        AntiCheatPacketHygiene.onRealSetback(3)
        AntiCheatPacketHygiene.handleGameTick()
        assertTrue(AntiCheatPacketHygiene.engine.isSettling)
        assertEquals(3, AntiCheatPacketHygiene.engine.remainingSettleTicks)
        AntiCheatPacketHygiene.handleGameTick()
        assertEquals(2, AntiCheatPacketHygiene.engine.remainingSettleTicks)
        AntiCheatPacketHygiene.handleGameTick()
        assertEquals(1, AntiCheatPacketHygiene.engine.remainingSettleTicks)
        AntiCheatPacketHygiene.handleGameTick()
        assertFalse(AntiCheatPacketHygiene.engine.isSettling)
        assertEquals(0, AntiCheatPacketHygiene.engine.remainingSettleTicks)

        AntiCheatPacketHygiene.onRealSetback(1)
        AntiCheatPacketHygiene.handleGameTick()
        assertTrue(AntiCheatPacketHygiene.engine.isSettling)
        assertEquals(1, AntiCheatPacketHygiene.engine.remainingSettleTicks)
        AntiCheatPacketHygiene.handleGameTick()
        assertFalse(AntiCheatPacketHygiene.engine.isSettling)
        assertEquals(0, AntiCheatPacketHygiene.engine.remainingSettleTicks)
    }

    @Test
    fun `REST routes apply config exempt restore probe and emit AntiCheatStatusEvent over WebSocket`() = runBlocking {
        assertTrue(AntiCheatStatusEvent::class.java in ALL_EVENT_CLASSES)
        assertTrue(WebSocketEvent::class.java.isAssignableFrom(AntiCheatStatusEvent::class.java))
        assertEquals("antiCheatStatus", AntiCheatStatusEvent::class.java.eventName)

        val events = mutableListOf<AntiCheatStatusEvent>()
        val listener = object : EventListener {}
        EventManager.registerEventHook(
            AntiCheatStatusEvent::class.java,
            EventHook<AntiCheatStatusEvent>(listener) { events.add(it) },
        )

        val server = startAntiCheatTestServer()
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client/anticheat"
            verifyRestTransitions(OkHttpClient(), base)
            assertTrue(events.size >= 3, "Expected AntiCheatStatusEvent emissions on config/exempt/restore")
        } finally {
            server.stop(100, 500)
            EventManager.unregisterEventHandler(listener)
        }
    }

    @Test
    fun `mb ac subcommands parse execute and format status and hygiene reports`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)

        for (cmd in VALID_AC_COMMANDS) {
            val parse = dispatcher.parse(StringReader(cmd), ClientCommandSource)
            assertFalse(parse.reader.canRead(), "Expected '$cmd' to parse completely")
            assertTrue(parse.exceptions.isEmpty(), "Expected no parse errors for '$cmd': ${parse.exceptions}")
        }

        dispatcher.execute("mb ac profile grim", ClientCommandSource)
        dispatcher.execute("mb ac strictness loose", ClientCommandSource)
        dispatcher.execute("mb ac adapt on", ClientCommandSource)
        dispatcher.execute("mb ac exempt add Speed", ClientCommandSource)
        assertEquals(AntiCheatProfile.GRIM_AC, AntiCheatService.manualProfile)
        assertEquals(AdaptStrictness.ANARCHY_LOOSE, AntiCheatService.strictness)
        assertTrue(AntiCheatService.adaptEnabled)
        assertTrue("Speed" in AntiCheatService.statusPayload().exemptModules)

        dispatcher.execute("mb ac exempt remove Speed", ClientCommandSource)
        assertFalse("Speed" in AntiCheatService.statusPayload().exemptModules)

        val statusLines = buildAcStatusLines().joinToString("\n")
        assertTrue(statusLines.contains("GrimAC") && statusLines.contains("Active Adapt: ON"))
        val hygieneLines = buildAcHygieneLines().joinToString("\n")
        for (rule in listOf("Slot Dedup", "Rotation GCD", "Action & Sprint Order", "Post-Setback Settle", "Timer Budget Ceiling")) {
            assertTrue(hygieneLines.contains(rule), "Missing hygiene line for $rule")
        }

        dispatcher.execute("mb ac restore", ClientCommandSource)
        assertFalse(AntiCheatService.adaptEnabled)
    }

    @Test
    fun `MCP getAntiCheatStatus is read-only under OBSERVE scope even while paused`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("observe")
        McpAccessPolicy.setPaused(true)
        AntiCheatService.updateConfig(manualProfile = AntiCheatProfile.ANARCHY_STRICT)

        val listOut = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        assertEquals(200, listOut.statusCode)
        val tools = JsonParser.parseString(requireNotNull(listOut.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        val acTool = tools.firstOrNull { it.asJsonObject.get("name").asString == "getAntiCheatStatus" }?.asJsonObject
        assertTrue(acTool != null, "getAntiCheatStatus must be present in MCP tools/list")
        assertFalse(acTool!!.get("description").asString.contains("[LOCKED"))
        assertFalse(acTool.get("description").asString.contains("[PAUSED"))

        val callOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"getAntiCheatStatus","arguments":{}}}""",
        )
        assertEquals(200, callOut.statusCode)
        val result = JsonParser.parseString(requireNotNull(callOut.jsonBody)).asJsonObject.getAsJsonObject("result")
        assertFalse(result.get("isError").asBoolean)
        val payload = JsonParser.parseString(result.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
            .asJsonObject
        assertEquals("Anarchy Strict", payload.get("activeProfile").asString)
        assertEquals("anarchy", payload.get("activeProfileId").asString)
        assertFalse(payload.get("adaptEnabled").asBoolean)
        assertTrue(payload.get("serverBrand").isJsonNull)
    }

    private fun seedRichStatusState() {
        AntiCheatService.updateConfig(
            adaptEnabled = true,
            manualProfile = AntiCheatProfile.GRIM_AC,
            strictness = AdaptStrictness.BALANCED,
        )
        AntiCheatService.setExempt("ElytraFly", true)
        AntiCheatService.culpritTracker.recordIgnoredTeleport(1_000L, TeleportIgnoreReason.LARGE_TELEPORT, 42.5)
        val candidates = listOf(
            ActiveModuleCandidate("Speed", isMovementCategory = true, isHighRisk = true, isFlaggable = true),
        )
        AntiCheatService.culpritTracker.onRealSetback(2_000L, 1.5, activeCandidates = candidates, autoResumeCooldownMs = 0L)
        AntiCheatService.culpritTracker.onRealSetback(2_200L, 1.8, activeCandidates = candidates, autoResumeCooldownMs = 0L)
        AntiCheatService.culpritTracker.onRealSetback(2_400L, 2.0, activeCandidates = candidates, autoResumeCooldownMs = 0L)
        AntiCheatPacketHygiene.engine.onOutgoingSlot(0)
        AntiCheatPacketHygiene.engine.onOutgoingSlot(0)
    }

    private fun assertHygieneAndAdaptationSchema(json: JsonObject) {
        assertEquals(
            setOf("dedupSlot", "rotationSanitizer", "actionOrderGuard", "setbackSettle", "timerBudgetGuard"),
            json.getAsJsonObject("hygiene").keySet(),
        )
        val hygieneStats = json.getAsJsonObject("hygieneStats")
        assertEquals(
            setOf(
                "dedupedSlots", "sanitizedRotations", "dedupedStatePackets",
                "fixedSwingOrders", "settleTriggers", "timerClamps", "totalSanitized",
            ),
            hygieneStats.keySet(),
        )
        assertEquals(1L, hygieneStats.get("dedupedSlots").asLong)
        assertEquals(1L, hygieneStats.get("totalSanitized").asLong)

        val adaptations = json.getAsJsonArray("activeAdaptations")
        assertTrue(adaptations.size() >= 1)
        assertEquals(
            setOf("module", "setting", "originalValue", "appliedValue", "userPinned"),
            adaptations[0].asJsonObject.keySet(),
        )
    }

    private fun assertWatchdogEventAndPauseSchema(json: JsonObject) {
        val paused = json.getAsJsonArray("pausedModules")
        assertEquals(1, paused.size())
        val pausedObj = paused[0].asJsonObject
        assertEquals(setOf("module", "pausedAtMs", "resumeAtMs", "reason"), pausedObj.keySet())
        assertEquals("Speed", pausedObj.get("module").asString)
        assertTrue(pausedObj.get("resumeAtMs").isJsonNull, "Manual pause resumeAtMs must serialize as explicit JSON null")

        val events = json.getAsJsonArray("recentEvents")
        assertTrue(events.size() >= 4)
        val ignoredEv = events[0].asJsonObject
        assertEquals(setOf("timestampMs", "stage", "culpritModule", "detail"), ignoredEv.keySet())
        assertEquals("IGNORED", ignoredEv.get("stage").asString)
        assertTrue(ignoredEv.get("culpritModule").isJsonNull)
        val pausedEv = events[events.size() - 1].asJsonObject
        assertEquals("PAUSED", pausedEv.get("stage").asString)
        assertEquals("Speed", pausedEv.get("culpritModule").asString)
    }

    private fun verifyRestTransitions(http: OkHttpClient, base: String) {
        http.postReq(
            "$base/config",
            """{"adaptEnabled":true,"manualProfile":"ncp","strictness":"loose","hygiene":{"dedupSlot":false},"autoResumeCooldownSec":15}""",
            bearer = TEST_AC_AUTH_CODE,
        ).use { resp ->
            assertEquals(200, resp.code)
            val obj = JsonParser.parseString(resp.body.string()).asJsonObject
            assertTrue(obj.get("adaptEnabled").asBoolean)
            assertEquals("ncp", obj.get("activeProfileId").asString)
            assertEquals("loose", obj.get("strictness").asString)
            assertEquals(15, obj.get("autoResumeCooldownSec").asInt)
            assertFalse(obj.getAsJsonObject("hygiene").get("dedupSlot").asBoolean)
        }
        http.postReq("$base/exempt", """{"module":"ElytraFly","exempt":true}""", bearer = TEST_AC_AUTH_CODE).use { resp ->
            assertEquals(200, resp.code)
            val arr = JsonParser.parseString(resp.body.string()).asJsonObject.getAsJsonArray("exemptModules")
            assertEquals("ElytraFly", arr[0].asString)
        }
        http.postReq("$base/restore", "{}", bearer = TEST_AC_AUTH_CODE).use { resp ->
            assertEquals(200, resp.code)
            val obj = JsonParser.parseString(resp.body.string()).asJsonObject
            assertFalse(obj.get("adaptEnabled").asBoolean)
            assertEquals(0, obj.getAsJsonArray("activeAdaptations").size())
        }
        http.postReq("$base/probe", "{}", bearer = TEST_AC_AUTH_CODE).use { resp ->
            assertEquals(200, resp.code)
            assertTrue(JsonParser.parseString(resp.body.string()).asJsonObject.has("activeProfile"))
        }
        http.postReq("$base/config", """{"manualProfile":"nonexistent"}""", bearer = TEST_AC_AUTH_CODE).use {
            assertEquals(400, it.code)
        }
        http.postReq("$base/config", """{"strictness":"ultra"}""", bearer = TEST_AC_AUTH_CODE).use {
            assertEquals(400, it.code)
        }
        http.postReq("$base/exempt", """{"module":"   ","exempt":true}""", bearer = TEST_AC_AUTH_CODE).use {
            assertEquals(400, it.code)
        }
    }

    private fun startAntiCheatTestServer(): EmbeddedServer<*, *> =
        embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(StatusPages) {
                exception<HttpStatusException> { call, cause -> call.respond(cause.status, cause.body) }
            }
            installGson(interopGson)
            install(AuthPlugin) {
                authCode = TEST_AC_AUTH_CODE
                mcpAuthToken = TEST_AC_MCP_TOKEN
            }
            routing {
                route("/api/v1/client") {
                    antiCheatRoutes()
                }
            }
        }.apply { start(wait = false) }

    private fun OkHttpClient.getReq(
        url: String,
        bearer: String? = null,
        origin: String? = null,
    ) = newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (bearer != null) header("Authorization", "Bearer $bearer")
                if (origin != null) header("Origin", origin)
            }
            .get()
            .build(),
    ).execute()

    private fun OkHttpClient.postReq(
        url: String,
        body: String,
        bearer: String? = null,
        origin: String? = null,
    ) = newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (bearer != null) header("Authorization", "Bearer $bearer")
                if (origin != null) header("Origin", origin)
            }
            .post(body.toRequestBody("application/json".toMediaType()))
            .build(),
    ).execute()
}
