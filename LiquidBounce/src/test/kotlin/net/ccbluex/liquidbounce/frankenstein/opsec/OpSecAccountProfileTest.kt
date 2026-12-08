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

import net.ccbluex.liquidbounce.frankenstein.modules.OpSecCliHandlers
import net.ccbluex.liquidbounce.frankenstein.opsec.context.EffectiveOpSecAccountProfile
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecAccountProfileMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecNetworkFilter
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecResourcePackGuard
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecSettingsSnapshot
import net.ccbluex.liquidbounce.integration.interop.mcp.McpOpSecTools
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.buildServerContextJson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class OpSecAccountProfileTest {

    private lateinit var prevSettingsProvider: () -> OpSecSettingsSnapshot
    private lateinit var prevOfficialAccountProvider: () -> Boolean

    @BeforeEach
    fun captureProviders() {
        prevSettingsProvider = OpSecPolicy.settingsProvider
        prevOfficialAccountProvider = OpSecPolicy.officialAccountProvider
    }

    @AfterEach
    fun resetProviders() {
        OpSecPolicy.settingsProvider = prevSettingsProvider
        OpSecPolicy.officialAccountProvider = prevOfficialAccountProvider
    }

    @Test
    fun `AUTO profile blends into Vanilla on official accounts without clobbering offline anti-tracking`(
        @TempDir cacheDir: Path,
    ) {
        OpSecPolicy.settingsProvider = {
            OpSecSettingsSnapshot(
                enabled = true,
                accountProfileMode = OpSecAccountProfileMode.AUTO,
                isolatePackCachePerServer = true,
                stripPackHttpMetadata = true,
                opportunisticUnsignedChat = true,
                blockResourcePackSsrf = true,
            )
        }
        val accountId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val packId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val rawPath = cacheDir.resolve(packId.toString())
        val rawHeaders = mapOf(
            "X-Minecraft-Username" to "OfficialPlayer",
            "X-Minecraft-UUID" to accountId.toString(),
            "User-Agent" to "Minecraft Java/26.2",
        )

        // 1) Official Microsoft account -> OFFICIAL_VANILLA blend
        OpSecPolicy.officialAccountProvider = { true }
        assertEquals(EffectiveOpSecAccountProfile.OFFICIAL_VANILLA, OpSecPolicy.effectiveAccountProfile())
        assertFalse(OpSecPolicy.shouldIsolatePackCachePerServer())
        assertFalse(OpSecPolicy.shouldStripPackHttpMetadata())
        assertFalse(OpSecNetworkFilter.shouldSuppressChatSessionUpdate(enforcesSecureChat = false, isSingleplayer = false))

        // Pack HTTP headers preserved for official CDN compatibility
        assertEquals(rawHeaders, OpSecResourcePackGuard.sanitizeHeaders(rawHeaders))
        // Cache path stays stock vanilla (or per-account if SpooferFingerprint is enabled), never split by server hash
        assertEquals(
            rawPath,
            OpSecResourcePackGuard.isolateDownloadPath(
                cacheDir = cacheDir,
                original = rawPath,
                accountId = accountId,
                packId = packId,
                endpointKey = "mc.hypixel.net:25565",
                spooferFingerprintActive = false,
            ),
        )
        // Core SSRF protection stays active on official accounts
        assertTrue(OpSecResourcePackGuard.shouldGuardDownloads(ServerContextSnapshot(isSingleplayer = false)))

        // 2) Switching to offline account immediately restores OFFLINE_PRIVACY with zero config mutation
        OpSecPolicy.officialAccountProvider = { false }
        assertEquals(EffectiveOpSecAccountProfile.OFFLINE_PRIVACY, OpSecPolicy.effectiveAccountProfile())
        assertTrue(OpSecPolicy.shouldIsolatePackCachePerServer())
        assertTrue(OpSecPolicy.shouldStripPackHttpMetadata())
        assertTrue(OpSecNetworkFilter.shouldSuppressChatSessionUpdate(enforcesSecureChat = false, isSingleplayer = false))

        val stripped = OpSecResourcePackGuard.sanitizeHeaders(rawHeaders)
        assertFalse("X-Minecraft-Username" in stripped)
        assertFalse("X-Minecraft-UUID" in stripped)
        assertEquals("Minecraft Java/26.2", stripped["User-Agent"])

        val isolated = OpSecResourcePackGuard.isolateDownloadPath(
            cacheDir = cacheDir,
            original = rawPath,
            accountId = accountId,
            packId = packId,
            endpointKey = "8b8t.me:25565",
            spooferFingerprintActive = false,
        )
        assertEquals(packId.toString(), isolated.fileName.toString())
        assertEquals(accountId.toString(), isolated.parent.parent.fileName.toString())
    }

    @Test
    fun `explicit OFFICIAL_VANILLA and OFFLINE_PRIVACY overrides supersede AUTO detection`() {
        OpSecPolicy.officialAccountProvider = { true }
        OpSecPolicy.settingsProvider = {
            OpSecSettingsSnapshot(accountProfileMode = OpSecAccountProfileMode.OFFLINE_PRIVACY)
        }
        assertEquals(EffectiveOpSecAccountProfile.OFFLINE_PRIVACY, OpSecPolicy.effectiveAccountProfile())
        assertTrue(OpSecPolicy.shouldStripPackHttpMetadata())

        OpSecPolicy.officialAccountProvider = { false }
        OpSecPolicy.settingsProvider = {
            OpSecSettingsSnapshot(accountProfileMode = OpSecAccountProfileMode.OFFICIAL_VANILLA)
        }
        assertEquals(EffectiveOpSecAccountProfile.OFFICIAL_VANILLA, OpSecPolicy.effectiveAccountProfile())
        assertFalse(OpSecPolicy.shouldStripPackHttpMetadata())
        assertFalse(OpSecPolicy.shouldIsolatePackCachePerServer())
    }

    @Test
    fun `CLI status, REST bridge, and MCP getServerContext expose officialAccount and accountProfile`() {
        val ctx = ServerContextSnapshot(
            endpointKey = "mc.hypixel.net:25565",
            officialAccount = true,
            accountProfile = EffectiveOpSecAccountProfile.OFFICIAL_VANILLA,
        )
        val cliLines = OpSecCliHandlers.buildStatusLines(
            ctx = ctx,
            effectiveMode = OpSecMode.VANILLA_STEALTH,
            configuredMode = OpSecMode.VANILLA_STEALTH,
            lockReason = null,
        )
        assertTrue(cliLines.any { it.contains("Official (Vanilla Blend)") && it.contains("official=true") })

        val rest = buildServerContextJson(ctx)
        assertTrue(rest.get("officialAccount").asBoolean)
        assertEquals("OFFICIAL_VANILLA", rest.get("accountProfile").asString)

        val mcpFull = McpOpSecTools.serializeContext(ctx)
        assertEquals(true, mcpFull["officialAccount"])
        assertEquals("OFFICIAL_VANILLA", mcpFull["accountProfile"])

        val mcpCompact = McpOpSecTools.serializeCompactSummary(ctx)
        assertEquals(true, mcpCompact["officialAccount"])
        assertEquals("OFFICIAL_VANILLA", mcpCompact["accountProfile"])
    }
}
