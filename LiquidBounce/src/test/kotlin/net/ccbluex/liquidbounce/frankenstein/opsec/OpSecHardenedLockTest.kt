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

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.frankenstein.goals.GoalSessionEngine
import net.ccbluex.liquidbounce.frankenstein.goals.GoalSessionRuntime
import net.ccbluex.liquidbounce.frankenstein.goals.OPSEC_HARDENED_LOCK_ERROR
import net.ccbluex.liquidbounce.frankenstein.goals.exec.LeafTickOutcome
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalPlanResult
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryPartitioner
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.goals.planner.GoalPlanner
import net.ccbluex.liquidbounce.frankenstein.modules.OpSecCliHandlers
import net.ccbluex.liquidbounce.frankenstein.modules.resolveEffective48BitSync
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PingStreamAnalysis
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ServerContextCardModel
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Nested
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpSecHardenedLockTest {

    private class RecordingActions : HardenedLockActions {
        var engageCalls = 0
        var disengageCalls = 0
        var clearWithoutRestoreCalls = 0
        var hardenedNotifications = 0
        val suppressedModuleNotifications = ArrayList<String>()
        var stateChangeCallbacks = 0
        var lastEngageReason: String? = null
        var lastHardenedSummary: String? = null

        override fun onLockEngaged(ctx: ServerContextSnapshot, reason: String) {
            engageCalls++
            lastEngageReason = reason
        }

        override fun onLockDisengaged() {
            disengageCalls++
        }

        override fun onSessionClearedWithoutRestore() {
            clearWithoutRestoreCalls++
        }

        override fun notifyHardenedAcLocked(ctx: ServerContextSnapshot, summary: String) {
            hardenedNotifications++
            lastHardenedSummary = summary
        }

        override fun notifyModuleSuppressed(moduleName: String) {
            suppressedModuleNotifications.add(moduleName)
        }

        override fun onLockStateChanged() {
            stateChangeCallbacks++
        }
    }

    private class StubGoalRuntime : GoalSessionRuntime {
        override val temporaryWorkstations: MutableMap<WorkstationType, BlockPos> = LinkedHashMap()
        var abortCalls = 0
        var pauseCalls = 0

        override fun startSession(config: PlannerConfig) = Unit

        override fun buildSnapshot(
            blacklistedChests: Set<ChestKey>,
            blacklistedItems: Set<String>,
        ): PlannerWorldSnapshot = PlannerWorldSnapshot(
            dimensionId = "minecraft:overworld",
            playerPos = BlockPos(0, 64, 0),
            blacklistedChestKeys = blacklistedChests,
            blacklistedItems = blacklistedItems,
        )

        override fun plan(
            request: GoalRequest,
            snapshot: PlannerWorldSnapshot,
            config: PlannerConfig,
        ): GoalPlanResult = GoalPlanner.plan(request, snapshot, config)

        override fun tickLeaf(node: GoalNode, tick: Long): LeafTickOutcome =
            LeafTickOutcome.InProgress("working")

        override fun tickReclaim(pos: BlockPos, tick: Long): LeafTickOutcome =
            LeafTickOutcome.Completed("reclaimed")

        override fun pauseForSurvival() {
            pauseCalls++
        }

        override fun abortActive() {
            abortCalls++
        }

        override fun isSurvivalPreempting(): Boolean = false

        override fun recordBlacklist(chest: ChestKey?, entityId: Int?) = Unit
    }

    @AfterEach
    fun tearDown() {
        ServerObserver.serverContext = ServerContextSnapshot()
        ChestMemoryStore.clear()
        OpSecHardenedLock.resetSession()
    }

    @Test
    fun `probing join locks silently and auto unlocks cleanly on clean server with zero config loss`() {
        val actions = RecordingActions()
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { true },
            actions = actions,
        )

        val probingCtx = ServerContextSnapshot(
            endpointKey = "play.clean-smp.net:25565",
            sessionTransferEpoch = 1L,
            posture = ServerPosture.PROBING_JOIN,
        )
        controller.onContextUpdated(probingCtx)

        assertTrue(controller.isLocked)
        assertEquals(1, actions.engageCalls)
        assertEquals(0, actions.hardenedNotifications, "PROBING_JOIN must remain silent")
        assertTrue(controller.isModuleBlocked("Combat", "KillAura"))
        assertFalse(controller.isModuleBlocked("Render", "ESP"))

        val cleanCtx = probingCtx.copy(
            inferredSoftware = ServerSoftware.VANILLA,
            posture = ServerPosture.VANILLA_OR_TRUSTED_FABRIC,
        )
        controller.onContextUpdated(cleanCtx)

        assertFalse(controller.isLocked)
        assertNull(controller.lockReason())
        assertEquals(1, actions.disengageCalls)
        assertEquals(0, actions.hardenedNotifications)
        assertFalse(controller.isModuleBlocked("Combat", "KillAura"))
    }

    @Test
    fun `hardened anticheat persists lock notifies once and ignores singleplayer`() {
        val actions = RecordingActions()
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { true },
            actions = actions,
        )

        val singleplayerCtx = ServerContextSnapshot(
            endpointKey = "singleplayer",
            isSingleplayer = true,
            posture = ServerPosture.HARDENED_ANTICHEAT,
        )
        controller.onContextUpdated(singleplayerCtx)
        assertFalse(controller.isLocked)
        assertEquals(0, actions.engageCalls)

        val probingCtx = ServerContextSnapshot(
            endpointKey = "play.hardened.gg:25565",
            posture = ServerPosture.PROBING_JOIN,
        )
        controller.onContextUpdated(probingCtx)
        assertTrue(controller.isLocked)
        assertEquals(0, actions.hardenedNotifications)

        val grimVulcanCtx = probingCtx.copy(
            inferredSoftware = ServerSoftware.PAPER,
            detectedAntiCheat = "GrimAC",
            pingAnalysis = PingStreamAnalysis(
                pingsPerSecond = 20.0,
                initial40TickPings = 40,
                distinctNegativeStreams = 2,
                hasGrimPattern = true,
                hasVulcanPattern = true,
                hasInterleavedDualStream = true,
                activeTransactionAcDetected = true,
            ),
            posture = ServerPosture.HARDENED_ANTICHEAT,
        )
        controller.onContextUpdated(grimVulcanCtx)
        controller.onContextUpdated(grimVulcanCtx.copy(capturedAtMs = 5_000L))

        assertTrue(controller.isLocked)
        assertEquals(1, actions.engageCalls)
        assertEquals(1, actions.hardenedNotifications, "Hardened AC notification must fire once per session")
        assertTrue(actions.lastHardenedSummary.orEmpty().contains("GrimAC/Vulcan"))
        assertTrue(controller.lockReason().orEmpty().contains("20.0 pings/s"))
    }

    @Test
    fun `passive allowlist permits render and read only diagnostic modules while locked`() {
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { true },
            actions = RecordingActions(),
        )
        controller.onContextUpdated(
            ServerContextSnapshot(
                endpointKey = "play.grim.gg:25565",
                posture = ServerPosture.HARDENED_ANTICHEAT,
            ),
        )

        val allowedPairs = listOf(
            "Render" to "ESP",
            "Render" to "Nametags",
            "Render" to "Tracers - Meteor",
            "Render - Wurst" to "ChestESP - Wurst",
            "Wurst Render" to "PlayerESP - Wurst",
            "Render" to "HUD",
            "Render" to "ClickGUI",
            "Misc" to "OpSec",
            "Misc" to "EnchantPredictor",
            "Security Features" to "AntiCheatDetect",
            "Misc" to "FlagCheck",
            "Security Features" to "Security",
            "Player" to "AntiExploit",
            "Misc" to "AntiVanish",
            "Security Features" to "AntiBot",
            "Security Features" to "AntiStaff",
            "Security Features" to "TextFieldProtect",
            "Security Features" to "AntiReducedDebugInfo",
            "Misc" to "NameProtect",
            "Misc" to "PlayerDetection",
            "Misc" to "CoordSnapper",
            "Misc" to "SpawnerNametags",
            "Misc" to "NetheriteFinder",
            "Misc" to "PrimeChunkFinder",
            "Other - Wurst" to "ServerIntel - Wurst",
            "Other - Wurst" to "OppStats - Wurst",
            "Other - Wurst" to "Mapa - Wurst",
            "Other - Wurst" to "ChestSearch - Wurst",
        )
        for ((category, name) in allowedPairs) {
            assertTrue(
                OpSecHardenedLock.isPassiveAllowlisted(category, name),
                "Expected passive allowlist to permit $category/$name",
            )
            assertFalse(
                controller.isModuleBlocked(category, name),
                "Expected locked controller not to block $category/$name",
            )
        }
    }

    @Test
    fun `hardened lock blocks active modules across LiquidBounce Meteor and Wurst categories`() {
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { true },
            actions = RecordingActions(),
        )
        controller.onContextUpdated(
            ServerContextSnapshot(
                endpointKey = "play.grim.gg:25565",
                posture = ServerPosture.HARDENED_ANTICHEAT,
            ),
        )

        val blockedPairs = listOf(
            "Combat" to "KillAura",
            "Movement" to "Speed",
            "Player" to "ChestStealer",
            "Player" to "Baritone",
            "Player" to "GoalPlanner",
            "World" to "Scaffold",
            "Combat - Meteor" to "Kill Aura - Meteor",
            "Movement - Meteor" to "Elytra Fly - Meteor",
            "Combat - Wurst" to "Killaura - Wurst",
            "Blocks - Wurst" to "Nuker - Wurst",
            "Movement - Wurst" to "Flight - Wurst",
            "Render" to "FreeCam",
            "Render - Wurst" to "Freecam - Wurst",
            "Render - Wurst" to "RemoteView - Wurst",
            "Render" to "Freecam - Meteor",
        )
        for ((category, name) in blockedPairs) {
            assertFalse(
                OpSecHardenedLock.isPassiveAllowlisted(category, name),
                "Expected passive allowlist to reject $category/$name",
            )
            assertTrue(
                controller.isModuleBlocked(category, name),
                "Expected locked controller to block $category/$name",
            )
        }
    }

    @Test
    fun `ephemeral session override unlocks until toggled off or disconnect resets session`() {
        val actions = RecordingActions()
        var lockSetting = true
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { lockSetting },
            actions = actions,
        )

        val hardenedCtx = ServerContextSnapshot(
            endpointKey = "play.polar.net:25565",
            posture = ServerPosture.HARDENED_ANTICHEAT,
        )
        controller.onContextUpdated(hardenedCtx)
        assertTrue(controller.isLocked)

        controller.onModuleToggledWhileLocked("KillAura", notify = true)
        controller.onModuleToggledWhileLocked("KillAura", notify = true)
        assertEquals(listOf("KillAura"), actions.suppressedModuleNotifications)

        controller.setSessionOverride(true)
        assertFalse(controller.isLocked)
        assertTrue(controller.isSessionOverridden)
        assertEquals(1, actions.disengageCalls)

        controller.setSessionOverride(false)
        assertTrue(controller.isLocked)
        assertFalse(controller.isSessionOverridden)
        assertEquals(2, actions.engageCalls)

        controller.setSessionOverride(true)
        assertFalse(controller.isLocked)
        assertTrue(controller.isSessionOverridden)

        // Disconnect clears ephemeral override so next Hardened AC join locks again
        controller.resetSession()
        assertFalse(controller.isLocked)
        assertFalse(controller.isSessionOverridden)

        controller.onContextUpdated(hardenedCtx)
        assertTrue(controller.isLocked)
        assertEquals(2, actions.hardenedNotifications)

        // Disabling LockOnHardenedAc immediately releases lock
        lockSetting = false
        controller.onPolicySettingsChanged()
        assertFalse(controller.isLocked)
    }

    @Test
    fun `GoalSessionEngine refuses start and resume while locked and cancels live goal on lock`() {
        val actions = RecordingActions()
        val controller = HardenedLockController(
            isOpSecEnabled = { true },
            isLockSettingEnabled = { true },
            actions = actions,
        )
        val runtime = StubGoalRuntime()
        val engine = GoalSessionEngine(
            runtime = runtime,
            isOpSecLocked = { controller.isLocked },
        )

        val hardenedCtx = ServerContextSnapshot(
            endpointKey = "play.grim.gg:25565",
            posture = ServerPosture.HARDENED_ANTICHEAT,
        )
        controller.onContextUpdated(hardenedCtx)

        val blockedStart = engine.start(
            request = GoalRequest.AcquireItem("minecraft:torch", 4),
            source = GoalSource.USER,
            config = PlannerConfig(),
        )
        assertFalse(blockedStart.started)
        assertEquals(OPSEC_HARDENED_LOCK_ERROR, blockedStart.error)

        // Override unlocks starting & pausing
        controller.setSessionOverride(true)
        val started = engine.start(
            request = GoalRequest.AcquireItem("minecraft:torch", 4),
            source = GoalSource.USER,
            config = PlannerConfig(),
        )
        assertTrue(started.started)
        engine.pause("user pause", GoalSource.USER)
        assertEquals(GoalSessionState.PAUSED_USER, engine.statusSnapshot().state)

        // Re-locking blocks resume
        controller.setSessionOverride(false)
        val blockedResume = engine.resume(GoalSource.USER)
        assertFalse(blockedResume.started)
        assertEquals(OPSEC_HARDENED_LOCK_ERROR, blockedResume.error)

        // Ticking while locked cancels any live session cleanly
        engine.tick(1L)
        assertEquals(GoalSessionState.CANCELLED, engine.statusSnapshot().state)
        assertTrue(runtime.abortCalls >= 1)
    }

    @Test
    fun `ChestMemoryStore preserves chests within same backend and clears across proxy epoch and transfer switches`() {
        val lobbyCtx = ServerContextSnapshot(
            endpointKey = "play.proxy.net:25565",
            sessionTransferEpoch = 1L,
        )
        ServerObserver.serverContext = lobbyCtx
        ChestMemoryPartitioner.onServerContextUpdated(lobbyCtx)

        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 10, 64, 10),
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:iron_ingot" to 16),
            nowMs = 1_000L,
        )
        assertEquals(1, ChestMemoryStore.count())

        // Same endpoint + same epoch (e.g. brand/ping update) must NOT clear chests
        val sameBackendUpdate = lobbyCtx.copy(rawBrand = "Paper", capturedAtMs = 2_000L)
        ServerObserver.serverContext = sameBackendUpdate
        ChestMemoryPartitioner.onServerContextUpdated(sameBackendUpdate)
        assertEquals(1, ChestMemoryStore.count())
        assertNotNull(ChestMemoryStore.getAt("minecraft:overworld", 10, 64, 10))

        // Velocity/Bungee backend switch increments sessionTransferEpoch -> clears lobby chests
        val survivalBackendCtx = lobbyCtx.copy(sessionTransferEpoch = 2L)
        ServerObserver.serverContext = survivalBackendCtx
        ChestMemoryPartitioner.onServerContextUpdated(survivalBackendCtx)
        assertEquals(0, ChestMemoryStore.count())
        assertNull(ChestMemoryStore.getAt("minecraft:overworld", 10, 64, 10))

        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 50, 64, 50),
            blockId = "minecraft:barrel",
            itemCounts = mapOf("minecraft:diamond" to 4),
            nowMs = 3_000L,
        )
        assertEquals(1, ChestMemoryStore.count())

        // Cross-host ClientboundTransferPacket changes endpointKey -> clears previous server chests
        val transferredCtx = survivalBackendCtx.copy(endpointKey = "game2.other.net:25565")
        ServerObserver.serverContext = transferredCtx
        assertEquals(0, ChestMemoryStore.count())
    }

    @Test
    fun `EnchantPredictor disables 48bit sync on Paper and Hardened AC postures`() {
        assertTrue(resolveEffective48BitSync(true, ServerPosture.VANILLA_OR_TRUSTED_FABRIC))
        assertTrue(resolveEffective48BitSync(true, ServerPosture.PROBING_JOIN))
        assertFalse(resolveEffective48BitSync(true, ServerPosture.PAPER_OR_PURPUR))
        assertFalse(resolveEffective48BitSync(true, ServerPosture.HARDENED_ANTICHEAT))
        assertFalse(resolveEffective48BitSync(false, ServerPosture.VANILLA_OR_TRUSTED_FABRIC))
    }

    @Test
    fun `ServerContextCardModel formats spoofed brand hardened lock RSA chat and probe counters`() {
        val ctx = ServerContextSnapshot(
            endpointKey = "play.grim.gg:25565",
            sessionTransferEpoch = 3L,
            rawBrand = "vanilla",
            inferredSoftware = ServerSoftware.PAPER,
            brandSpoofSuspected = true,
            serverVersion = "26.2",
            enforcesSecureChat = true,
            pingAnalysis = PingStreamAnalysis(
                pingsPerSecond = 20.0,
                initial40TickPings = 40,
                distinctNegativeStreams = 2,
                hasInterleavedDualStream = true,
                activeTransactionAcDetected = true,
            ),
            detectedAntiCheat = "GrimAC",
            posture = ServerPosture.HARDENED_ANTICHEAT,
            hardenedLockActive = true,
            blockedProbes = OpSecCountersSnapshot(
                strippedKnownPacks = 14,
                blockedSsrfUrls = 1,
                sandboxedTranslations = 2,
            ),
        )

        assertEquals("Passive Locked" to HudCard.BAD, ServerContextCardModel.postureBadge(ctx, OpSecMode.VANILLA_STEALTH))
        assertEquals("Paper 26.2 [Spoofed?]" to HudCard.WARN, ServerContextCardModel.softwareLine(ctx))
        assertEquals("20.0/s · Grim+Vulcan" to HudCard.BAD, ServerContextCardModel.pingAcLine(ctx))
        assertEquals("Signed (RSA)" to HudCard.WARN, ServerContextCardModel.chatLockLine(ctx))
        assertEquals("SSRF:1 · Sign:2 · Packs:14" to HudCard.WARN, ServerContextCardModel.blockedSummary(ctx))
        assertEquals(HudDefaults.SERVER_CONTEXT, HudDefaults.all[HudDefaults.SERVER_CONTEXT.name])

        val statusLines = OpSecCliHandlers.buildStatusLines(
            ctx = ctx,
            effectiveMode = OpSecMode.VANILLA_STEALTH,
            configuredMode = OpSecMode.VANILLA_STEALTH,
            lockReason = "Hardened AC detected (GrimAC/Vulcan, 20.0 pings/s)",
        )
        assertTrue(statusLines.any { "[Spoofed Brand?]" in it })
        assertTrue(statusLines.any { "Signed (RSA)" in it })
        assertTrue(statusLines.any { "ssrf=1" in it && "packs=14" in it && "sign=2" in it })
    }

    @Test
    fun `CommandMeteorBounce registers and parses all mb opsec subcommands`() {
        MinecraftBootstrap.ensureInitialized()
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)
        val commands = listOf(
            "mb opsec",
            "mb opsec status",
            "mb opsec override",
            "mb opsec override on",
            "mb opsec override off",
            "mb opsec trust",
            "mb opsec trust list",
            "mb opsec trust add",
            "mb opsec trust add smp.example.com",
            "mb opsec trust remove",
            "mb opsec trust remove smp.example.com",
            "mb opsec mode vanilla",
            "mb opsec mode trusted",
            "mb opsec mode passthrough",
        )
        for (cmd in commands) {
            val parsed = dispatcher.parse(cmd, ClientCommandSource)
            assertTrue(
                !parsed.reader.canRead() && parsed.exceptions.isEmpty(),
                "'$cmd' failed to parse: ${parsed.exceptions}",
            )
        }
    }

    @Nested
    inner class TransferOverrideResetTests {

        @Test
        fun `ephemeral session override resets when transfer epoch advances to a new endpoint`() {
            val actions = RecordingActions()
            val controller = HardenedLockController(
                isOpSecEnabled = { true },
                isLockSettingEnabled = { true },
                actions = actions,
            )

            val serverACtx = ServerContextSnapshot(
                endpointKey = "play.server-a.net:25565",
                sessionTransferEpoch = 1L,
                posture = ServerPosture.HARDENED_ANTICHEAT,
            )
            controller.onContextUpdated(serverACtx)
            assertTrue(controller.isLocked)

            controller.setSessionOverride(true)
            assertFalse(controller.isLocked)
            assertTrue(controller.isSessionOverridden)

            // Same endpoint and same epoch preserves the active session override
            controller.onContextUpdated(serverACtx.copy(capturedAtMs = 2_000L))
            assertFalse(controller.isLocked)
            assertTrue(controller.isSessionOverridden)

            // Cross-domain transfer advancing sessionTransferEpoch resets override and re-arms lock
            val serverBCtx = ServerContextSnapshot(
                endpointKey = "play.server-b.net:25565",
                sessionTransferEpoch = 2L,
                posture = ServerPosture.HARDENED_ANTICHEAT,
            )
            controller.onContextUpdated(serverBCtx)
            assertTrue(controller.isLocked, "Lock must re-engage on new endpoint after transfer")
            assertFalse(controller.isSessionOverridden, "Override from Server A must not leak into Server B")
            assertEquals(2, actions.engageCalls)
            assertEquals(2, actions.hardenedNotifications)
        }

        @Test
        fun `ephemeral session override resets on Velocity backend epoch increment even with same proxy host`() {
            val actions = RecordingActions()
            val controller = HardenedLockController(
                isOpSecEnabled = { true },
                isLockSettingEnabled = { true },
                actions = actions,
            )

            val lobbyCtx = ServerContextSnapshot(
                endpointKey = "play.proxy.gg:25565",
                sessionTransferEpoch = 1L,
                posture = ServerPosture.HARDENED_ANTICHEAT,
            )
            controller.onContextUpdated(lobbyCtx)
            controller.setSessionOverride(true)
            assertFalse(controller.isLocked)
            assertTrue(controller.isSessionOverridden)

            val survivalCtx = lobbyCtx.copy(sessionTransferEpoch = 2L, posture = ServerPosture.PROBING_JOIN)
            controller.onContextUpdated(survivalCtx)
            assertTrue(controller.isLocked)
            assertFalse(controller.isSessionOverridden)
        }

        @Test
        fun `disconnect resetSession clears suppressed state without invoking restore callbacks`() {
            val actions = RecordingActions()
            val controller = HardenedLockController(
                isOpSecEnabled = { true },
                isLockSettingEnabled = { true },
                actions = actions,
            )

            controller.onContextUpdated(
                ServerContextSnapshot(
                    endpointKey = "play.hardened.gg:25565",
                    posture = ServerPosture.HARDENED_ANTICHEAT,
                )
            )
            assertTrue(controller.isLocked)

            controller.resetSession(restoreSuppressed = false)
            assertFalse(controller.isLocked)
            assertFalse(controller.isSessionOverridden)
            assertEquals(0, actions.disengageCalls, "Disconnect reset must not re-enable suppressed modules")
            assertEquals(1, actions.clearWithoutRestoreCalls)
        }
    }
}
