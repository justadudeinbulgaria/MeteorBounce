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

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.SplitHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SplitCliAndHudTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @AfterEach
    fun tearDown() {
        SplitClientManager.resetForTest()
    }

    @Test
    fun `mb split command tree registers cleanly without Brigadier collisions and parses all subcommands`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)

        val validInputs = listOf(
            "mb split",
            "mb split status",
            "mb split gui",
            "mb split launch",
            "mb split launch AltBob",
            "mb split launch AltBob side",
            "mb split launch AltBob top",
            "mb split launch AltBob pip",
            "mb split layout side",
            "mb split layout top swap",
            "mb split layout pip off",
            "mb split swap",
            "mb split bind f8",
            "mb split bind none",
            "mb split join",
            "mb split join lan",
            "mb split login",
            "mb split follow",
            "mb split follow 6.5",
            "mb split come",
            "mb split hold",
            "mb split stop",
            "mb split baritone goto 100 64 -200",
            "mb split say /home base",
            "mb split toggle KillAura",
            "mb split pair",
            "mb split pair 25666 ABC123",
            "mb split close",
        )

        for (input in validInputs) {
            val parsed = dispatcher.parse(input, ClientCommandSource)
            assertTrue(
                !parsed.reader.canRead() && parsed.exceptions.isEmpty(),
                "'$input' failed to parse cleanly: ${parsed.exceptions}",
            )
        }
    }

    @Test
    fun `mb split execution updates layout, keybind, pairing, dispatches peer commands, and closes`(@TempDir tempDir: Path) {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)

        val dispatched = mutableListOf<SplitPeerCommand>()
        SplitClientManager.installTestLinkedSession(
            linkSecret = "test-link-secret",
            secondaryPort = 19999,
            secondarySecret = "test-peer-secret",
            primaryGameDir = tempDir,
            commandDispatcher = { _, _, cmd ->
                dispatched += cmd
                SplitCommandResult(true, "OK", "Handled ${cmd.type}")
            },
        )

        dispatcher.execute("mb split layout pip swap", ClientCommandSource)
        val afterLayout = SplitClientManager.statusSnapshot()
        assertEquals(SplitLayout.MAIN_70_ALT_30, afterLayout.layout)
        assertTrue(afterLayout.swapSides)

        dispatcher.execute("mb split bind f8", ClientCommandSource)
        assertEquals("key.keyboard.f8", SplitClientManager.statusSnapshot().focusSwapKey)

        dispatcher.execute("mb split bind none", ClientCommandSource)
        assertEquals("key.keyboard.unknown", SplitClientManager.statusSnapshot().focusSwapKey)

        dispatcher.execute("mb split follow 5.5", ClientCommandSource)
        dispatcher.execute("mb split come", ClientCommandSource)
        dispatcher.execute("mb split hold", ClientCommandSource)
        dispatcher.execute("mb split stop", ClientCommandSource)
        dispatcher.execute("mb split baritone mine diamond_ore", ClientCommandSource)
        dispatcher.execute("mb split say hello split world", ClientCommandSource)
        dispatcher.execute("mb split toggle Fly", ClientCommandSource)

        val types = dispatched.map { it.type }
        assertEquals(
            listOf(
                SplitCommandType.FOLLOW_MAIN,
                SplitCommandType.COME_HERE,
                SplitCommandType.HOLD_POSITION,
                SplitCommandType.STOP_ALL,
                SplitCommandType.BARITONE_CMD,
                SplitCommandType.SEND_CHAT,
                SplitCommandType.TOGGLE_MODULE,
            ),
            types,
        )
        assertEquals(5.5, dispatched[0].followRadius)
        assertEquals("mine diamond_ore", dispatched[4].textArg)
        assertEquals("hello split world", dispatched[5].textArg)
        assertEquals("Fly", dispatched[6].textArg)

        dispatcher.execute("mb split pair", ClientCommandSource)
        assertNotNull(SplitClientManager.statusSnapshot().pairingCode)

        dispatcher.execute("mb split close", ClientCommandSource)
        assertEquals(SplitRole.STANDALONE, SplitClientManager.statusSnapshot().role)
        assertEquals(SplitLifecycleState.IDLE, SplitClientManager.statusSnapshot().state)
    }

    @Test
    fun `SplitHudComponent returns empty summary when STANDALONE and formats linked telemetry and OPSEC LOCK`() {
        val standalone = sampleSnapshot(role = SplitRole.STANDALONE, state = SplitLifecycleState.IDLE, peer = null)
        assertTrue(SplitHudComponent.formatSummaryLines(standalone).isEmpty())

        val linkedPeer = samplePeer(opSecLocked = false)
        val linkedSnapshot = sampleSnapshot(
            role = SplitRole.PRIMARY,
            state = SplitLifecycleState.LINKED,
            peer = linkedPeer,
        )
        val lines = SplitHudComponent.formatSummaryLines(
            snapshot = linkedSnapshot,
            primaryPose = Triple(0.0, 64.0, 0.0),
            primaryDimension = "minecraft:overworld",
        )
        assertEquals(
            "[ALT] AltScout · ❤ 20 · 🍖 20 · 14m · FOLLOW · SOCKS5",
            lines.firstOrNull(),
        )
        assertFalse(lines.any { "OPSEC LOCK" in it })

        val lockedSnapshot = linkedSnapshot.copy(peer = linkedPeer.copy(opSecLocked = true))
        val lockedLines = SplitHudComponent.formatSummaryLines(
            snapshot = lockedSnapshot,
            primaryPose = Triple(0.0, 64.0, 0.0),
            primaryDimension = "minecraft:overworld",
        )
        assertTrue(lockedLines.any { "OPSEC LOCK" in it }, "Expected OPSEC LOCK highlight in $lockedLines")
    }

    private fun sampleSnapshot(
        role: SplitRole,
        state: SplitLifecycleState,
        peer: SplitPeerTelemetry?,
    ) = SplitStatusSnapshot(
        role = role,
        state = state,
        slotId = "alt-1",
        layout = SplitLayout.SIDE_BY_SIDE_50_50,
        swapSides = false,
        borderless = false,
        focusFollowsAudio = true,
        focusSwapKey = "key.keyboard.right.alt",
        secondaryHeapMb = 3072,
        childPid = if (peer != null) 4242L else null,
        pairingCode = null,
        pairingExpiresAtMs = null,
        lastError = null,
        recentLogs = emptyList(),
        peer = peer,
    )

    private fun samplePeer(opSecLocked: Boolean) = SplitPeerTelemetry(
        pid = 4242L,
        username = "AltScout",
        onlineAccount = false,
        connectedServer = "smp.example.net:25565",
        isLanWorld = false,
        dimension = "minecraft:overworld",
        x = 14.0,
        y = 64.0,
        z = 0.0,
        health = 20f,
        maxHealth = 20f,
        absorption = 0f,
        hunger = 20,
        companionMode = SplitCompanionMode.FOLLOW_MAIN,
        activeTaskLabel = null,
        proxySummary = "SOCKS5",
        protocolSummary = "1.21.4",
        opSecLocked = opSecLocked,
        windowFocused = false,
        updatedAtMs = System.currentTimeMillis(),
    )

    @Test
    fun `SplitHudComponent spec is registered in HudDefaults, enabled by default, and respects role-based relevance`() {
        val spec = HudDefaults.all["SplitClient"]
        assertEquals(HudDefaults.SPLIT_CLIENT, spec)
        assertEquals("SplitClient", HudDefaults.SPLIT_CLIENT.name)
        assertTrue(HudDefaults.SPLIT_CLIENT.enabled)
        assertTrue(HudDefaults.SPLIT_CLIENT.width >= 140f)

        val rows = SplitHudComponent.formatPeerRows(
            peer = samplePeer(opSecLocked = false),
            primaryPose = Triple(0.0, 64.0, 0.0),
            primaryDimension = "minecraft:overworld",
        )
        assertEquals(3, rows.size)
        assertEquals("AltScout", rows[0].first)
        assertEquals("FOLLOW", rows[0].second)
        assertEquals("❤20 · 🍖20", rows[1].first)
        assertEquals("14m", rows[1].second)
        assertEquals("Proxy", rows[2].first)
        assertEquals("SOCKS5", rows[2].second)

        SplitClientManager.resetForTest()
        assertFalse(SplitHudComponent.shouldDisplay(SplitClientManager.statusSnapshot()))

        SplitClientManager.installTestPendingLaunch(
            linkSecret = "secret",
            primaryGameDir = Path.of("."),
            bootstrap = SplitBootstrapPayload(
                primaryPort = 15000,
                layout = SplitLayout.SIDE_BY_SIDE_50_50,
                swapSides = false,
                borderless = false,
                focusFollowsAudio = true,
                targetRect = null,
                proxy = null,
                account = SplitAccountBootstrap(
                    mode = SplitAccountMode.CRACKED,
                    username = "AltScout",
                    uuid = null,
                    accessToken = null,
                    accountType = "cracked",
                ),
                autoJoinServerAddress = null,
                autoJoinForcedProtocol = null,
                autoJoinLanPort = null,
                autoVaultLogin = false,
            ),
        )
        assertTrue(SplitHudComponent.shouldDisplay(SplitClientManager.statusSnapshot()))
    }

    @Test
    fun `en_us lang resource defines split command and HUD descriptions`() {
        val raw = checkNotNull(javaClass.getResourceAsStream("/resources/liquidbounce/lang/en_us.json")) {
            "en_us.json must exist on test classpath"
        }.bufferedReader().use { it.readText() }
        assertTrue(raw.contains("\"meteorbounce.command.meteorbounce.split.description\""))
        assertTrue(raw.contains("\"meteorbounce.hud.splitClient.description\""))
    }
}
