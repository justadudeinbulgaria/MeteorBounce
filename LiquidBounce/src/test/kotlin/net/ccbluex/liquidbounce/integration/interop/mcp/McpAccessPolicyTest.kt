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

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class McpAccessPolicyTest {

    @BeforeEach
    @AfterEach
    fun resetPolicy() {
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `parseLaunchFlag maps disabled, observe, survival, assisted, and full flags`() {
        val disabledInputs = listOf(null, "", "   ", "false", "0", "off", "disabled", "FALSE", "unknown-value")
        for (input in disabledInputs) {
            assertEquals(McpTier.DISABLED to false, McpAccessPolicy.parseLaunchFlag(input), "Input '$input'")
        }

        val observeInputs = listOf("true", "1", "on", "guarded", "observe", "OBSERVE")
        for (input in observeInputs) {
            assertEquals(McpTier.OBSERVE to false, McpAccessPolicy.parseLaunchFlag(input), "Input '$input'")
        }

        assertEquals(McpTier.SURVIVAL to false, McpAccessPolicy.parseLaunchFlag("survival"))
        assertEquals(McpTier.SURVIVAL to false, McpAccessPolicy.parseLaunchFlag("SURVIVAL"))
        assertEquals(McpTier.ASSISTED to false, McpAccessPolicy.parseLaunchFlag("assisted"))
        assertEquals(McpTier.ASSISTED to false, McpAccessPolicy.parseLaunchFlag("ASSISTED"))
        assertEquals(McpTier.FULL to true, McpAccessPolicy.parseLaunchFlag("full"))
        assertEquals(McpTier.FULL to true, McpAccessPolicy.parseLaunchFlag("agentic"))
        assertEquals(McpTier.FULL to true, McpAccessPolicy.parseLaunchFlag("FULL"))
    }

    @Test
    fun `disabled and observe tiers enforce strict read-only permissions`() {
        val disabledSnap = McpAccessPolicy.snapshot()
        assertFalse(disabledSnap.enabledByLaunchFlag)
        assertFalse(disabledSnap.fullAgenticLaunch)
        assertEquals(McpTier.DISABLED, disabledSnap.tier)
        assertTrue(disabledSnap.scopes.values.none { it })
        assertFalse(McpAccessPolicy.checkToolAccess("getGameState", setOf(McpScope.OBSERVE)).allowed)

        McpAccessPolicy.configureFromLaunchFlag("observe")
        val observeSnap = McpAccessPolicy.snapshot()
        assertTrue(observeSnap.enabledByLaunchFlag)
        assertFalse(observeSnap.fullAgenticLaunch)
        assertEquals(setOf(McpScope.OBSERVE), observeSnap.scopes.filterValues { it }.keys)
        assertTrue(McpAccessPolicy.checkToolAccess("getGameState", setOf(McpScope.OBSERVE)).allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("gotoXYZ", setOf(McpScope.NAVIGATION)).allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("placeBlock", setOf(McpScope.WORLD_BUILD)).allowed)
    }

    @Test
    fun `survival, assisted, and full tiers enforce progressive scope matrix`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val survivalSnap = McpAccessPolicy.snapshot()
        assertEquals(
            setOf(
                McpScope.OBSERVE,
                McpScope.INVENTORY,
                McpScope.WORLD_BUILD,
                McpScope.COMBAT_ENTITY,
                McpScope.NAVIGATION,
            ),
            survivalSnap.scopes.filterValues { it }.keys,
        )
        assertTrue(McpAccessPolicy.checkToolAccess("gotoXYZ", setOf(McpScope.NAVIGATION)).allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("smartGoto", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed)
        assertFalse(
            McpAccessPolicy.checkToolAccess("executeBaritone", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed,
        )
        assertFalse(
            McpAccessPolicy.checkToolAccess("setRenderThrottle", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed,
        )
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)

        McpAccessPolicy.configureFromLaunchFlag("assisted")
        val assistedSnap = McpAccessPolicy.snapshot()
        assertEquals(McpScope.entries.toSet() - McpScope.COMMANDS, assistedSnap.scopes.filterValues { it }.keys)
        assertTrue(McpAccessPolicy.checkToolAccess("smartGoto", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed)
        assertTrue(
            McpAccessPolicy.checkToolAccess("executeBaritone", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed,
        )
        assertTrue(
            McpAccessPolicy.checkToolAccess("setRenderThrottle", setOf(McpScope.NAVIGATION, McpScope.MODULES)).allowed,
        )
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)

        McpAccessPolicy.configureFromLaunchFlag("full")
        val fullSnap = McpAccessPolicy.snapshot()
        assertTrue(fullSnap.fullAgenticLaunch)
        assertEquals(McpScope.entries.toSet(), fullSnap.scopes.filterValues { it }.keys)
        assertTrue(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "Macros").allowed)
    }

    @Test
    fun `protected denylist blocks sensitive modules by name, case, and alias with user remediation`() {
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        val blockedModules = listOf(
            "Macros",
            "mAcRoS",
            "HUD",
            "Spammer",
            "AutoChatGame",
            "SelfDestruct",
            "Spam - Meteor",
            "Auto Reconnect - Meteor",
            "Panic - Wurst",
            "AutoReconnect",
        )
        for (modName in blockedModules) {
            val res = McpAccessPolicy.checkToolAccess(
                toolName = "toggleModule",
                requiredScopes = setOf(McpScope.MODULES),
                targetModuleName = modName,
            )
            assertFalse(res.allowed, "Expected '$modName' to be blocked under ASSISTED")
            val msg = requireNotNull(res.denialMessage)
            assertTrue(
                msg.contains("ClickGUI", ignoreCase = true) &&
                    msg.contains("Global Settings", ignoreCase = true) &&
                    msg.contains("AI Agent / MCP Bridge", ignoreCase = true) &&
                    msg.contains("Enable All (No Denylist)", ignoreCase = true) &&
                    msg.contains(".mb mcp", ignoreCase = true),
                "Denial for '$modName' should explain remediation paths, got: $msg",
            )
            assertTrue(
                msg.contains("risk", ignoreCase = true) ||
                    msg.contains("ban", ignoreCase = true) ||
                    msg.contains("command", ignoreCase = true),
                "Denial for '$modName' should warn of specific risks, got: $msg",
            )
        }

        val aliasMatch = McpAccessPolicy.checkToolAccess(
            toolName = "toggleModule",
            requiredScopes = setOf(McpScope.MODULES),
            targetModuleName = "WrappedHelper",
            targetModuleAliases = listOf("MacroAlias", "Macros"),
        )
        assertFalse(aliasMatch.allowed, "Alias matching a denylisted module must be blocked")

        val permanentCheck = McpAccessPolicy.checkToolAccess(
            toolName = "toggleModule",
            requiredScopes = setOf(McpScope.MODULES),
            targetModuleName = "AutoAccount",
        )
        assertFalse(permanentCheck.allowed, "AutoAccount must always be blocked")
        assertTrue(requireNotNull(permanentCheck.denialMessage).contains("serverAuth"))
    }

    @Test
    fun `module overrides, custom blocks, session unlock all, and restore safe defaults work`() {
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        McpAccessPolicy.allowDenylistModule("HUD", true)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "HUD").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "Macros").allowed)

        McpAccessPolicy.setExtraBlockedModule("KillAura", true)
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "killaura").allowed)

        McpAccessPolicy.enableSessionUnlockAll()
        val unlockedSnap = McpAccessPolicy.snapshot()
        assertTrue(unlockedSnap.sessionUnlockAll)
        assertEquals(McpScope.entries.toSet(), unlockedSnap.scopes.filterValues { it }.keys)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "Macros").allowed)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)
        assertTrue(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)

        McpAccessPolicy.restoreSafeDefaults()
        val restoredSnap = McpAccessPolicy.snapshot()
        assertFalse(restoredSnap.sessionUnlockAll)
        assertEquals(McpTier.ASSISTED, restoredSnap.tier)
        assertTrue(restoredSnap.allowedDenylistModules.isEmpty())
        assertTrue(restoredSnap.extraBlockedModules.isEmpty())
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "HUD").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)
    }

    @Test
    fun `disabled launch prevents runtime escalation via setters`() {
        McpAccessPolicy.setTier(McpTier.FULL)
        McpAccessPolicy.setScope(McpScope.COMMANDS, true)
        McpAccessPolicy.enableSessionUnlockAll()

        val snap = McpAccessPolicy.snapshot()
        assertFalse(snap.enabledByLaunchFlag)
        assertEquals(McpTier.DISABLED, snap.tier)
        assertFalse(snap.sessionUnlockAll)
        assertTrue(snap.scopes.values.none { it })
    }

    @Test
    fun `isSensitiveSetting always protects AutoAccount and credential settings across all tiers`() {
        McpAccessPolicy.configureFromLaunchFlag("full")
        McpAccessPolicy.enableSessionUnlockAll()

        assertTrue(McpAccessPolicy.isSensitiveSetting("AutoAccount", "anything"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("autoaccount", "username"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("AnyMod", "apiToken"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("AnyMod", "password"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("AnyMod", "clientSecret"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("AnyMod", "authKey"))
        assertTrue(McpAccessPolicy.isSensitiveSetting("AnyMod", "credentialId"))
        assertFalse(McpAccessPolicy.isSensitiveSetting("KillAura", "Range"))
    }

    @Test
    fun `redactAuthCodeInUrl redacts lb_code while preserving fragment and other params`() {
        assertEquals(
            "http://127.0.0.1:53834/resource/liquidbounce/?lb_code=<redacted>#/title",
            redactAuthCodeInUrl("http://127.0.0.1:53834/resource/liquidbounce/?lb_code=Secret123#/title"),
        )
        assertEquals(
            "url='http://127.0.0.1:53834/?lb_code=<redacted>&static'",
            redactAuthCodeInUrl("url='http://127.0.0.1:53834/?lb_code=Abc999Secret&static'"),
        )
        assertEquals(
            "http://127.0.0.1:53834/#/hud",
            redactAuthCodeInUrl("http://127.0.0.1:53834/#/hud"),
        )
    }

    @Test
    fun `audit ring buffer caps at 30 and paused blocks mutating tools only`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        for (i in 1..35) {
            McpAccessPolicy.recordAudit("tool-$i", allowed = true, summary = "call-$i", durationMs = i.toLong())
        }
        val calls = McpAccessPolicy.snapshot().recentCalls
        assertEquals(30, calls.size)
        assertEquals("tool-6", calls.first().tool)
        assertEquals("tool-35", calls.last().tool)

        McpAccessPolicy.setPaused(true)
        assertTrue(McpAccessPolicy.checkToolAccess("getMcpPolicy", setOf(McpScope.OBSERVE)).allowed)
        val gotoCheck = McpAccessPolicy.checkToolAccess("gotoXYZ", setOf(McpScope.NAVIGATION))
        assertFalse(gotoCheck.allowed)
        assertTrue(requireNotNull(gotoCheck.denialMessage).contains("paused", ignoreCase = true))
    }
}
