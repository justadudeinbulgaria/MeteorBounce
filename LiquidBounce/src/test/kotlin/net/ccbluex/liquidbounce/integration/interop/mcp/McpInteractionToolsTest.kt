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
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ChatReceiveEvent
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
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
import java.net.URI
import java.util.function.UnaryOperator

class McpInteractionToolsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    @AfterEach
    fun resetState() {
        McpChatHistory.clear()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `chat history extracts nested ClickEvents, merges contiguous labels, and supports lookup by id or label`() {
        val yesBtn = Component.literal("[")
            .append(Component.literal("Yes"))
            .append(Component.literal("]"))
            .withStyle(Style.EMPTY.withClickEvent(ClickEvent.RunCommand("/premium yes")))
        val noBtn = Component.literal("[No]")
            .withStyle(Style.EMPTY.withClickEvent(ClickEvent.RunCommand("/premium no")))
        val copyBtn = Component.literal("Copy Code")
            .withStyle(Style.EMPTY.withClickEvent(ClickEvent.CopyToClipboard("ABC-123")))
        val suggestBtn = Component.literal("Reply")
            .withStyle(Style.EMPTY.withClickEvent(ClickEvent.SuggestCommand("/msg Alex ")))
        val urlBtn = Component.literal("Website")
            .withStyle(Style.EMPTY.withClickEvent(ClickEvent.OpenUrl(URI.create("https://example.com"))))

        val root = Component.literal("Are you premium? ")
            .append(yesBtn)
            .append(Component.literal(" "))
            .append(noBtn)
            .append(Component.literal(" "))
            .append(copyBtn)
            .append(Component.literal(" "))
            .append(suggestBtn)
            .append(Component.literal(" "))
            .append(urlBtn)

        EventManager.callEvent(
            ChatReceiveEvent(
                message = root.string,
                textData = root,
                type = ChatReceiveEvent.ChatType.GAME_MESSAGE,
                applyChatDecoration = UnaryOperator.identity(),
            ),
        )

        val history = McpChatHistory.recent(1)
        assertEquals(1, history.size)
        @Suppress("UNCHECKED_CAST")
        val clickActions = history.single()["clickActions"] as List<Map<String, Any?>>
        assertEquals(5, clickActions.size)
        assertEquals("[Yes]", clickActions[0]["label"])
        assertEquals("RUN_COMMAND", clickActions[0]["action"])
        assertEquals("/premium yes", clickActions[0]["value"])
        assertEquals("[No]", clickActions[1]["label"])
        assertEquals("/premium no", clickActions[1]["value"])
        assertEquals("COPY_TO_CLIPBOARD", clickActions[2]["action"])
        assertEquals("ABC-123", clickActions[2]["value"])
        assertEquals("SUGGEST_COMMAND", clickActions[3]["action"])
        assertEquals("/msg Alex ", clickActions[3]["value"])
        assertEquals("OPEN_URL", clickActions[4]["action"])

        // Unbracketed label match ("no" matches "[No]") and exact actionId lookup
        val foundByLabel = McpChatHistory.findClickAction(actionId = null, label = "no")
        assertNotNull(foundByLabel)
        assertEquals("/premium no", foundByLabel!!.value)

        val foundById = McpChatHistory.findClickAction(actionId = foundByLabel.actionId, label = null)
        assertEquals(foundByLabel, foundById)
    }

    @Test
    fun `clickChatAction blocks external URLs and files while permitting command, suggest, and clipboard`() {
        assertNotNull(
            McpInteractionTools.validateChatClickAction(
                ChatClickAction(1, "Site", "OPEN_URL", "https://evil.example"),
            ),
        )
        assertNotNull(
            McpInteractionTools.validateChatClickAction(
                ChatClickAction(2, "Log", "OPEN_FILE", "/etc/passwd"),
            ),
        )
        assertNull(
            McpInteractionTools.validateChatClickAction(
                ChatClickAction(3, "[No]", "RUN_COMMAND", "/premium no"),
            ),
        )
        assertNull(
            McpInteractionTools.validateChatClickAction(
                ChatClickAction(4, "Reply", "SUGGEST_COMMAND", "/msg bob "),
            ),
        )
        assertNull(
            McpInteractionTools.validateChatClickAction(
                ChatClickAction(5, "Code", "COPY_TO_CLIPBOARD", "1234"),
            ),
        )
    }

    @Test
    fun `typeScreenText enforces COMMANDS scope for slash and dot chat commands and COMBAT_ENTITY for plain chat`() {
        McpAccessPolicy.configureFromLaunchFlag("observe")
        assertFalse(McpInteractionTools.checkChatSubmissionPolicy("hello world").allowed)
        assertFalse(McpInteractionTools.checkChatSubmissionPolicy("/register pw pw").allowed)
        assertFalse(McpInteractionTools.checkChatSubmissionPolicy(".toggle KillAura").allowed)

        McpAccessPolicy.configureFromLaunchFlag("survival")
        assertTrue(McpInteractionTools.checkChatSubmissionPolicy("hello world").allowed)
        assertFalse(McpInteractionTools.checkChatSubmissionPolicy("/register pw pw").allowed)
        assertFalse(McpInteractionTools.checkChatSubmissionPolicy(".toggle KillAura").allowed)

        McpAccessPolicy.configureFromLaunchFlag("full")
        assertTrue(McpInteractionTools.checkChatSubmissionPolicy("hello world").allowed)
        assertTrue(McpInteractionTools.checkChatSubmissionPolicy("/register pw pw").allowed)
        assertTrue(McpInteractionTools.checkChatSubmissionPolicy(".toggle KillAura").allowed)
    }

    @Test
    fun `clickScreenButton widget matching prefers active visible exact label then substring and blocks link buttons`() {
        val widgets = listOf(
            McpInteractionTools.WidgetMatchCandidate(0, "Back", active = false, visible = true),
            McpInteractionTools.WidgetMatchCandidate(1, "Done", active = true, visible = true),
            McpInteractionTools.WidgetMatchCandidate(2, "Confirm Selection", active = true, visible = true),
        )
        assertEquals(1, McpInteractionTools.resolveWidgetIndex(widgets, null, "done"))
        assertEquals(2, McpInteractionTools.resolveWidgetIndex(widgets, null, "selection"))
        assertEquals(0, McpInteractionTools.resolveWidgetIndex(widgets, 0, null))
        assertThrows(IllegalArgumentException::class.java) {
            McpInteractionTools.resolveWidgetIndex(widgets, null, "back")
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpInteractionTools.resolveWidgetIndex(widgets, 99, null)
        }

        assertTrue(McpInteractionTools.isBlockedExternalLinkButton("ConfirmLinkScreen", "Yes"))
        assertTrue(McpInteractionTools.isBlockedExternalLinkButton("GenericScreen", "Open Link"))
        assertTrue(McpInteractionTools.isBlockedExternalLinkButton("GenericScreen", "Open in Browser"))
        assertFalse(McpInteractionTools.isBlockedExternalLinkButton("PauseScreen", "Back to Game"))
    }

    @Test
    fun `moveInput validates ticks, finite rotation, and requires at least one key or look change`() {
        val valid = McpInteractionTools.parseMoveInputArgs(
            JsonParser.parseString("""{"forward":true,"sprint":true,"ticks":25,"yaw":90.5,"pitch":-10.0}""").asJsonObject,
        )
        assertTrue(valid.spec.forward)
        assertTrue(valid.spec.sprint)
        assertFalse(valid.spec.back)
        assertEquals(25, valid.ticks)
        assertEquals(90.5f, valid.yaw)
        assertEquals(-10.0f, valid.pitch)

        assertThrows(IllegalArgumentException::class.java) {
            McpInteractionTools.parseMoveInputArgs(JsonParser.parseString("""{"ticks":10}""").asJsonObject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpInteractionTools.parseMoveInputArgs(JsonParser.parseString("""{"forward":true,"ticks":0}""").asJsonObject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpInteractionTools.parseMoveInputArgs(JsonParser.parseString("""{"forward":true,"ticks":101}""").asJsonObject)
        }
    }

    @Test
    fun `normalizeSignLines always produces 4 clean lines`() {
        assertEquals(
            listOf("Line 1", "Line 2", "", ""),
            McpInteractionTools.normalizeSignLines("Line 1\r\nLine 2", emptyList()),
        )
        assertEquals(
            listOf("A", "B", "C", "D"),
            McpInteractionTools.normalizeSignLines(null, listOf("A", "B", "C", "D", "E")),
        )
    }

    @Test
    fun `new interaction tools register in McpToolCatalog with expected tier lock matrix`() = runBlocking {
        val registered = McpToolCatalog.buildTools().associateBy { it.name }
        val expectedNames = listOf(
            "getOpenScreen",
            "clickScreenButton",
            "typeScreenText",
            "closeScreen",
            "clickChatAction",
            "moveInput",
        )
        for (name in expectedNames) {
            assertNotNull(registered[name], "Expected tool '$name' in McpToolCatalog")
        }

        // OBSERVE: only getOpenScreen unlocked
        McpAccessPolicy.configureFromLaunchFlag("observe")
        val observeTools = listToolsByName(1)
        assertFalse(observeTools.getValue("getOpenScreen").contains("[LOCKED"))
        for (mutating in expectedNames - "getOpenScreen") {
            assertTrue(observeTools.getValue(mutating).contains("[LOCKED"), "$mutating must lock in OBSERVE")
        }

        // SURVIVAL: screen + moveInput unlocked, clickChatAction still locked until COMMANDS
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val survivalTools = listToolsByName(2)
        for (unlocked in listOf("getOpenScreen", "clickScreenButton", "typeScreenText", "closeScreen", "moveInput")) {
            assertFalse(survivalTools.getValue(unlocked).contains("[LOCKED"), "$unlocked must unlock in SURVIVAL")
        }
        assertTrue(survivalTools.getValue("clickChatAction").contains("[LOCKED"))

        // FULL: clickChatAction unlocked
        McpAccessPolicy.configureFromLaunchFlag("full")
        val fullTools = listToolsByName(3)
        assertFalse(fullTools.getValue("clickChatAction").contains("[LOCKED"))
    }

    private suspend fun listToolsByName(id: Int): Map<String, String> {
        val outcome = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":$id,"method":"tools/list","params":{}}""",
        )
        val root = JsonParser.parseString(requireNotNull(outcome.jsonBody)).asJsonObject
        val arr = root.getAsJsonObject("result").getAsJsonArray("tools")
        return arr.associate { elem ->
            val obj = elem.asJsonObject
            obj.get("name").asString to obj.get("description").asString
        }
    }
}
