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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.integration.interop.mcp

import com.google.gson.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeybindIsPressedEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.command.McpCommandContext
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.auth.AuthVaultScreen
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.ConfirmLinkScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.dialog.DialogScreen
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.core.registries.BuiltInRegistries
import org.lwjgl.glfw.GLFW
import kotlin.math.hypot

/**
 * MCP tools for rich chat click actions, generic GUI/screen inspection & interaction,
 * and bounded vanilla movement key input holds (`getOpenScreen`, `clickScreenButton`,
 * `typeScreenText`, `closeScreen`, `clickChatAction`, `moveInput`).
 */
internal object McpInteractionTools {

    internal const val MAX_MOVE_TICKS = 100
    internal const val DEFAULT_MOVE_TICKS = 10
    private const val MAX_WIDGET_DEPTH = 8
    private const val MAX_CONTAINER_SLOTS = 90
    private const val MAX_SIGN_LINES = 4
    private const val MAX_TEXT_LENGTH = 512

    private val BLOCKED_LINK_BUTTON_LABELS = setOf(
        "open link",
        "open in browser",
        "yes",
    )

    fun tools(): List<McpTool> = listOf(
        getOpenScreenTool(),
        clickScreenButtonTool(),
        typeScreenTextTool(),
        closeScreenTool(),
        clickChatActionTool(),
        moveInputTool(),
    )

    private fun getOpenScreenTool() = McpTool(
        name = "getOpenScreen",
        description = "Inspect the currently open Minecraft GUI screen: class, title, interactive widgets " +
            "(buttons & text boxes with index/label/value), container slots if a container is open, " +
            "sign lines, or chat draft.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = { withContext(Dispatchers.Minecraft) { readOpenScreen() } },
    )

    private fun clickScreenButtonTool() = McpTool(
        name = "clickScreenButton",
        description = "Click an active, visible widget/button on the currently open screen by widget `index` " +
            "(from getOpenScreen) or `label` substring match. Refuses external-link confirmation screens.",
        inputSchema = McpToolSupport.schema("index:int?", "label:string?", "button:int?"),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val index = McpToolSupport.argIntOpt(args, "index")
            val label = McpToolSupport.argStrOpt(args, "label")
            val mouseButton = McpToolSupport.argIntOpt(args, "button") ?: 0
            require(index != null || !label.isNullOrBlank()) {
                "Must specify either widget 'index' or 'label'"
            }
            val result = withContext(Dispatchers.Minecraft) {
                clickScreenButton(index, label, mouseButton)
            }
            if (result is Map<*, *> && result["clicked"] == true) {
                McpBlueprintBuilder.awaitTicks(1)
                val afterScreen = withContext(Dispatchers.Minecraft) { currentScreenLabel() }
                @Suppress("UNCHECKED_CAST")
                (result as Map<String, Any?>) + ("screenAfter" to afterScreen)
            } else {
                result
            }
        },
    )

    private fun typeScreenTextTool() = McpTool(
        name = "typeScreenText",
        description = "Type text into an open screen's EditBox/MultiLineEditBox, ChatScreen, or Sign editor " +
            "(`text` or `lines` array for signs). Set `submit=true` to submit (ChatScreen '/' or '.' " +
            "commands and command blocks still enforce COMMANDS scope).",
        inputSchema = McpToolSupport.schema(
            "text:string?",
            "lines:array?",
            "index:int?",
            "append:bool?",
            "submit:bool?",
        ),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val text = McpToolSupport.argStrOpt(args, "text")
            val lines = McpToolSupport.argStrListOpt(args, "lines")
            val index = McpToolSupport.argIntOpt(args, "index")
            val append = McpToolSupport.argBoolOpt(args, "append") ?: false
            val submit = McpToolSupport.argBoolOpt(args, "submit") ?: false
            require(text != null || lines.isNotEmpty()) {
                "Must specify 'text' or non-empty 'lines'"
            }
            val result = withContext(Dispatchers.Minecraft) {
                typeScreenText(text, lines, index, append, submit)
            }
            if (result is Map<*, *> && result["success"] == true && submit) {
                McpBlueprintBuilder.awaitTicks(1)
                val afterScreen = withContext(Dispatchers.Minecraft) { currentScreenLabel() }
                @Suppress("UNCHECKED_CAST")
                (result as Map<String, Any?>) + ("screenAfter" to afterScreen)
            } else {
                result
            }
        },
    )

    private fun closeScreenTool() = McpTool(
        name = "closeScreen",
        description = "Cleanly close the currently open GUI screen (sends container close packet for " +
            "chests/inventories, dismisses chat/books/dialogs).",
        inputSchema = McpToolSupport.schema("force:bool?"),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val force = McpToolSupport.argBoolOpt(args, "force") ?: false
            withContext(Dispatchers.Minecraft) { closeOpenScreen(force) }
        },
    )

    private fun clickChatActionTool() = McpTool(
        name = "clickChatAction",
        description = "Trigger a clickable chat component action captured by `getChatHistory` (matched by " +
            "`actionId` or `label`, e.g. '[No]' / 'Accept'). Executes RUN_COMMAND, opens SUGGEST_COMMAND " +
            "in chat, or returns COPY_TO_CLIPBOARD value. Refuses OPEN_URL/OPEN_FILE.",
        inputSchema = McpToolSupport.schema("actionId:int?", "label:string?"),
        requiredScopes = setOf(McpScope.COMMANDS),
        handler = { args ->
            val actionId = McpToolSupport.argIntOpt(args, "actionId")
            val label = McpToolSupport.argStrOpt(args, "label")
            require(actionId != null || !label.isNullOrBlank()) {
                "Must specify either 'actionId' or 'label'"
            }
            val found = McpChatHistory.findClickAction(actionId, label)
                ?: error("No matching clickable chat action found (actionId=$actionId, label=$label)")
            withContext(Dispatchers.Minecraft) { executeChatClickAction(found) }
        },
    )

    private fun moveInputTool() = McpTool(
        name = "moveInput",
        description = "Hold vanilla movement keys (forward/back/left/right/jump/sneak/sprint) for `ticks` " +
            "(1..100, default 10) with optional `yaw`/`pitch` camera orientation. Pure client input — " +
            "no Baritone/Tungsten pathfinder.",
        inputSchema = McpToolSupport.schema(
            "forward:bool?",
            "back:bool?",
            "left:bool?",
            "right:bool?",
            "jump:bool?",
            "sneak:bool?",
            "sprint:bool?",
            "ticks:int?",
            "yaw:num?",
            "pitch:num?",
        ),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = { args -> executeMoveInput(args) },
    )

    internal fun readOpenScreen(): Map<String, Any?> {
        val screen = mc.gui.screen() ?: return mapOf(
            "open" to false,
            "screenClass" to null,
            "title" to null,
            "widgets" to emptyList<Map<String, Any?>>(),
        )
        val widgets = collectWidgets(screen)
        val redactAll = screen is AuthVaultScreen || screen is DialogScreen<*>
        val chatPrefix = runCatching { CommandManager.GlobalSettings.prefix }.getOrDefault(".")
        val redactChatDraft = screen is ChatScreen &&
            McpCommandContext.isSensitiveChatOrCommand(
                widgets.filterIsInstance<EditBox>().firstOrNull()?.value ?: "",
                chatPrefix,
            )
        val widgetViews = widgets.mapIndexed { idx, widget ->
            describeWidget(idx, widget, redactAll || redactChatDraft)
        }
        return buildMap {
            put("open", true)
            put("untrustedGameText", true)
            if (screen is AuthVaultScreen) put("vaultScreen", true)
            put("screenClass", screen::class.simpleName ?: screen.javaClass.simpleName)
            put("customScreen", CustomScreenType.recognize(screen)?.routeName)
            put("title", screen.title.string)
            put("isPauseScreen", screen.isPauseScreen)
            put("widgets", widgetViews)
            if (screen is AbstractContainerScreen<*>) {
                put("container", describeContainer(screen))
            }
            if (screen is AbstractSignEditScreen) {
                put("signLines", screen.messages.toList())
            }
            if (screen is ChatScreen) {
                val draft = widgets.filterIsInstance<EditBox>().firstOrNull()?.value ?: ""
                put("chatDraft", if (redactChatDraft) "<redacted>" else draft)
            }
        }
    }

    internal fun clickScreenButton(index: Int?, label: String?, mouseButton: Int): Any {
        require(mouseButton in 0..2) { "Mouse button must be 0 (left), 1 (right), or 2 (middle)" }
        val screen = mc.gui.screen() ?: error("No screen is currently open")
        if (screen is ConfirmLinkScreen) {
            return McpPolicyDenialPayload(
                "Refusing to click external link confirmation screen (ConfirmLinkScreen) for security",
            )
        }
        if (screen is AuthVaultScreen) {
            return McpPolicyDenialPayload(
                "Refusing to interact with AuthVaultScreen from MCP; master password entry is human-only",
            )
        }
        val widgets = collectWidgets(screen)
        val targetIndex = resolveWidgetIndex(
            widgets = widgets.mapIndexed { i, w ->
                WidgetMatchCandidate(index = i, label = w.message.string, active = w.active, visible = w.visible)
            },
            requestedIndex = index,
            requestedLabel = label,
        )
        val target = widgets[targetIndex]
        val targetLabel = target.message.string
        if (isBlockedExternalLinkButton(screen::class.simpleName ?: "", targetLabel)) {
            return McpPolicyDenialPayload("Refusing to click external-link widget '$targetLabel'")
        }
        require(target.active && target.visible) {
            "Widget #$targetIndex ('$targetLabel') is not active and visible"
        }

        val cx = target.x + target.width / 2.0
        val cy = target.y + target.height / 2.0
        val event = MouseButtonEvent(cx, cy, MouseButtonInfo(mouseButton, 0))
        val clicked = if (target is AbstractButton && mouseButton == 0) {
            target.onPress(event)
            true
        } else {
            target.mouseClicked(event, false)
        }
        return mapOf(
            "clicked" to clicked,
            "index" to targetIndex,
            "label" to targetLabel,
            "screenClass" to (screen::class.simpleName ?: screen.javaClass.simpleName),
        )
    }

    internal fun typeScreenText(
        text: String?,
        lines: List<String>,
        index: Int?,
        append: Boolean,
        submit: Boolean,
    ): Any {
        val screen = mc.gui.screen() ?: error("No screen is currently open")
        if (screen is AuthVaultScreen) {
            return McpPolicyDenialPayload(
                "Refusing to type into AuthVaultScreen from MCP; master password entry is human-only",
            )
        }
        if (screen is AbstractCommandBlockEditScreen) {
            val check = McpAccessPolicy.checkScope(McpScope.COMMANDS, "typeScreenText")
            if (!check.allowed) {
                return McpPolicyDenialPayload(check.denialMessage ?: "Command block editing requires COMMANDS scope")
            }
        }
        if (screen is AbstractSignEditScreen) {
            return applySignText(screen, text, lines, submit)
        }
        val effectiveText = text ?: lines.joinToString("\n")
        require(effectiveText.length <= MAX_TEXT_LENGTH) {
            "Text exceeds maximum length of $MAX_TEXT_LENGTH characters"
        }
        if (screen is ChatScreen) {
            return applyChatScreenText(screen, effectiveText, append, submit)
        }
        return applyEditBoxText(screen, effectiveText, index, append, submit)
    }

    internal fun closeOpenScreen(force: Boolean): Map<String, Any?> {
        val screen = mc.gui.screen() ?: return mapOf(
            "closed" to false,
            "previousScreen" to null,
            "screenAfter" to null,
        )
        val previous = currentScreenLabel()
        if (screen is AbstractContainerScreen<*>) {
            mc.player?.closeContainer() ?: screen.onClose()
        } else {
            screen.onClose()
        }
        if (force && mc.gui.screen() === screen) {
            mc.gui.setScreen(null)
        }
        val after = currentScreenLabel()
        return mapOf(
            "closed" to (after == null || after != previous),
            "previousScreen" to previous,
            "screenAfter" to after,
        )
    }

    internal fun executeChatClickAction(action: ChatClickAction): Any {
        val validationError = validateChatClickAction(action)
        if (validationError != null) {
            return McpPolicyDenialPayload(validationError)
        }
        return when (action.action) {
            "RUN_COMMAND" -> {
                val cmd = action.value.trim()
                require(cmd.isNotEmpty()) { "Click action RUN_COMMAND has empty value" }
                val clientBody = stripMcpClientCommandPrefix(cmd, CommandManager.GlobalSettings.prefix)
                if (clientBody != null) {
                    CommandManager.executeFromMcp(clientBody)
                    mapOf("executed" to true, "action" to action.toMap(), "type" to "CLIENT")
                } else {
                    val player = mc.player ?: error("Not in world")
                    player.connection.sendCommand(cmd.removePrefix("/"))
                    mapOf("executed" to true, "action" to action.toMap(), "type" to "SERVER")
                }
            }
            "SUGGEST_COMMAND" -> {
                mc.gui.setScreen(ChatScreen(action.value, false))
                mapOf("executed" to true, "action" to action.toMap(), "openedChatDraft" to action.value)
            }
            "COPY_TO_CLIPBOARD" -> mapOf("executed" to true, "action" to action.toMap(), "value" to action.value)
            else -> error("Unsupported chat click action type: ${action.action}")
        }
    }

    internal suspend fun executeMoveInput(args: JsonObject): Map<String, Any?> {
        val parsed = parseMoveInputArgs(args)
        val startSnapshot = withContext(Dispatchers.Minecraft) {
            val player = mc.player ?: error("Not in world")
            val openScreen = mc.gui.screen()
            check(openScreen == null) {
                "Cannot move while screen '${currentScreenLabel()}' is open; call closeScreen first"
            }
            if (parsed.yaw != null || parsed.pitch != null) {
                val targetYaw = parsed.yaw ?: player.yRot
                val targetPitch = (parsed.pitch ?: player.xRot).coerceIn(-90f, 90f)
                McpSurvivalActions.applyPlayerLook(player, targetYaw, targetPitch)
            }
            val startPos = Triple(player.x, player.y, player.z)
            val deferred = if (parsed.spec.hasAnyKey()) {
                McpMoveHoldController.begin(parsed.spec, parsed.ticks)
            } else {
                null
            }
            startPos to deferred
        }
        val (startPos, deferred) = startSnapshot
        val elapsedTicks = if (deferred != null) {
            McpMoveHoldController.await(deferred, parsed.ticks)
        } else {
            McpBlueprintBuilder.awaitTicks(1)
            1
        }
        return withContext(Dispatchers.Minecraft) {
            val player = mc.player
            val endX = player?.x ?: startPos.first
            val endY = player?.y ?: startPos.second
            val endZ = player?.z ?: startPos.third
            val horizontalDist = hypot(endX - startPos.first, endZ - startPos.third)
            mapOf(
                "moved" to true,
                "ticks" to elapsedTicks,
                "startPos" to mapOf("x" to startPos.first, "y" to startPos.second, "z" to startPos.third),
                "endPos" to mapOf("x" to endX, "y" to endY, "z" to endZ),
                "distanceHorizontal" to horizontalDist,
                "yaw" to player?.yRot,
                "pitch" to player?.xRot,
            )
        }
    }

    internal data class ParsedMoveInput(
        val spec: MoveHoldSpec,
        val ticks: Int,
        val yaw: Float?,
        val pitch: Float?,
    )

    internal fun parseMoveInputArgs(args: JsonObject): ParsedMoveInput {
        val spec = MoveHoldSpec(
            forward = McpToolSupport.argBoolOpt(args, "forward") ?: false,
            back = McpToolSupport.argBoolOpt(args, "back") ?: false,
            left = McpToolSupport.argBoolOpt(args, "left") ?: false,
            right = McpToolSupport.argBoolOpt(args, "right") ?: false,
            jump = McpToolSupport.argBoolOpt(args, "jump") ?: false,
            sneak = McpToolSupport.argBoolOpt(args, "sneak") ?: false,
            sprint = McpToolSupport.argBoolOpt(args, "sprint") ?: false,
        )
        val rawTicks = McpToolSupport.argIntOpt(args, "ticks") ?: DEFAULT_MOVE_TICKS
        require(rawTicks in 1..MAX_MOVE_TICKS) {
            "ticks must be in 1..$MAX_MOVE_TICKS (got $rawTicks)"
        }
        val yawDouble = McpToolSupport.argDoubleOpt(args, "yaw")
        val pitchDouble = McpToolSupport.argDoubleOpt(args, "pitch")
        if (yawDouble != null) require(yawDouble.isFinite()) { "yaw must be finite" }
        if (pitchDouble != null) require(pitchDouble.isFinite()) { "pitch must be finite" }
        require(spec.hasAnyKey() || yawDouble != null || pitchDouble != null) {
            "Must specify at least one movement key (forward/back/left/right/jump/sneak/sprint) or yaw/pitch"
        }
        return ParsedMoveInput(
            spec = spec,
            ticks = rawTicks,
            yaw = yawDouble?.toFloat(),
            pitch = pitchDouble?.toFloat(),
        )
    }

    internal data class WidgetMatchCandidate(
        val index: Int,
        val label: String,
        val active: Boolean,
        val visible: Boolean,
    )

    internal fun resolveWidgetIndex(
        widgets: List<WidgetMatchCandidate>,
        requestedIndex: Int?,
        requestedLabel: String?,
    ): Int {
        if (requestedIndex != null) {
            require(requestedIndex in widgets.indices) {
                "Widget index $requestedIndex out of range (0..${widgets.lastIndex})"
            }
            return requestedIndex
        }
        val query = requireNotNull(requestedLabel?.trim()?.takeIf { it.isNotEmpty() }) {
            "Widget label cannot be blank"
        }
        val exact = widgets.firstOrNull { it.active && it.visible && it.label.trim().equals(query, ignoreCase = true) }
        if (exact != null) return exact.index
        val partial = widgets.firstOrNull { it.active && it.visible && it.label.contains(query, ignoreCase = true) }
        if (partial != null) return partial.index
        throw IllegalArgumentException("No active visible widget matching label '$query'")
    }

    internal fun isBlockedExternalLinkButton(screenClassName: String, buttonLabel: String): Boolean {
        val normalizedLabel = buttonLabel.trim().lowercase()
        if (normalizedLabel == "open link" || normalizedLabel == "open in browser") return true
        return screenClassName.contains("Link", ignoreCase = true) && normalizedLabel in BLOCKED_LINK_BUTTON_LABELS
    }

    internal fun validateChatClickAction(action: ChatClickAction): String? = when (action.action) {
        "OPEN_URL", "OPEN_FILE" ->
            "Refusing to trigger chat click action '${action.action}' (external URL/file opens are blocked)"
        "RUN_COMMAND", "SUGGEST_COMMAND", "COPY_TO_CLIPBOARD" -> null
        else -> "Unsupported chat click action '${action.action}'"
    }

    internal fun checkChatSubmissionPolicy(trimmedMessage: String, clientPrefix: String = "."): McpCheckResult {
        val isCommand = trimmedMessage.startsWith("/") ||
            trimmedMessage.startsWith(".") ||
            (clientPrefix.isNotEmpty() && trimmedMessage.startsWith(clientPrefix))
        return if (isCommand) {
            McpAccessPolicy.checkScope(McpScope.COMMANDS, "typeScreenText")
        } else {
            McpAccessPolicy.checkScope(McpScope.COMBAT_ENTITY, "typeScreenText")
        }
    }

    internal fun normalizeSignLines(text: String?, lines: List<String>): List<String> {
        val raw = if (lines.isNotEmpty()) lines else (text ?: "").split('\n')
        return List(MAX_SIGN_LINES) { idx -> raw.getOrElse(idx) { "" }.replace("\r", "") }
    }

    private fun applySignText(
        screen: AbstractSignEditScreen,
        text: String?,
        lines: List<String>,
        submit: Boolean,
    ): Map<String, Any?> {
        val normalized = normalizeSignLines(text, lines)
        for (i in 0 until minOf(screen.messages.size, normalized.size)) {
            screen.messages[i] = normalized[i]
        }
        if (submit) {
            screen.onDone()
        }
        return mapOf(
            "success" to true,
            "screenClass" to (screen::class.simpleName ?: screen.javaClass.simpleName),
            "lines" to normalized,
            "submitted" to submit,
        )
    }

    private fun applyChatScreenText(
        screen: ChatScreen,
        text: String,
        append: Boolean,
        submit: Boolean,
    ): Any {
        val editBox = collectWidgets(screen).filterIsInstance<EditBox>().firstOrNull()
        val finalText = if (append && editBox != null) editBox.value + text else text
        val trimmed = finalText.trim()
        if (submit) {
            return submitChatScreenText(trimmed)
        }
        if (editBox != null) {
            editBox.value = finalText
        } else {
            screen.insertText(text, !append)
        }
        return mapOf(
            "success" to true,
            "screenClass" to "ChatScreen",
            "submitted" to false,
            "draftLength" to finalText.length,
        )
    }

    private fun applyEditBoxText(
        screen: Screen,
        text: String,
        index: Int?,
        append: Boolean,
        submit: Boolean,
    ): Map<String, Any?> {
        val widgets = collectWidgets(screen)
        val target: AbstractWidget = if (index != null) {
            require(index in widgets.indices) { "Widget index $index out of range (0..${widgets.lastIndex})" }
            widgets[index]
        } else {
            widgets.firstOrNull { (it is EditBox || it is MultiLineEditBox) && it.isFocused && it.visible }
                ?: widgets.firstOrNull { (it is EditBox || it is MultiLineEditBox) && it.visible }
                ?: error("No visible text input widget found on '${currentScreenLabel()}'")
        }
        when (target) {
            is EditBox -> {
                target.isFocused = true
                if (append) target.insertText(text) else target.value = text
            }
            is MultiLineEditBox -> {
                target.isFocused = true
                val next = if (append) target.value + text else text
                target.value = next
            }
            else -> throw IllegalArgumentException(
                "Widget at index ${widgets.indexOf(target)} is ${target::class.simpleName}, not a text input",
            )
        }
        if (submit) {
            screen.keyPressed(KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0))
        }
        return mapOf(
            "success" to true,
            "screenClass" to (screen::class.simpleName ?: screen.javaClass.simpleName),
            "widgetIndex" to widgets.indexOf(target),
            "submitted" to submit,
        )
    }

    private fun currentScreenLabel(): String? {
        val screen = mc.gui.screen() ?: return null
        return CustomScreenType.recognize(screen)?.routeName ?: screen::class.simpleName ?: screen.javaClass.simpleName
    }

    private fun collectWidgets(screen: Screen): List<AbstractWidget> {
        val out = ArrayList<AbstractWidget>()
        val seen = HashSet<AbstractWidget>()
        fun walk(listener: GuiEventListener, depth: Int) {
            if (depth > MAX_WIDGET_DEPTH) return
            if (listener is AbstractWidget && seen.add(listener)) {
                out.add(listener)
            }
            if (listener is ContainerEventHandler) {
                for (child in listener.children()) {
                    walk(child, depth + 1)
                }
            }
        }
        for (child in screen.children()) {
            walk(child, 0)
        }
        return out
    }

    private fun describeWidget(
        index: Int,
        widget: AbstractWidget,
        redactInputs: Boolean = false,
    ): Map<String, Any?> = buildMap {
        put("index", index)
        put(
            "type",
            when (widget) {
                is EditBox -> "EDIT_BOX"
                is MultiLineEditBox -> "MULTI_LINE_EDIT_BOX"
                is AbstractButton -> "BUTTON"
                else -> widget::class.simpleName ?: "WIDGET"
            },
        )
        put("label", widget.message.string)
        if (widget is EditBox) {
            put("value", if (redactInputs) "<redacted>" else widget.value)
        } else if (widget is MultiLineEditBox) {
            put("value", if (redactInputs) "<redacted>" else widget.value)
        }
        put("active", widget.active)
        put("visible", widget.visible)
        put("focused", widget.isFocused)
        put("x", widget.x)
        put("y", widget.y)
        put("width", widget.width)
        put("height", widget.height)
    }

    private fun describeContainer(screen: AbstractContainerScreen<*>): Map<String, Any?> {
        val menu = screen.menu
        val nonEmpty = ArrayList<Map<String, Any?>>()
        val total = menu.slots.size
        for (slotId in 0 until minOf(total, MAX_CONTAINER_SLOTS)) {
            val stack = menu.slots[slotId].item
            if (stack.isEmpty) continue
            nonEmpty.add(
                mapOf(
                    "slotId" to slotId,
                    "itemId" to BuiltInRegistries.ITEM.getKey(stack.item).toString(),
                    "count" to stack.count,
                    "displayName" to stack.hoverName.string,
                ),
            )
        }
        return mapOf(
            "containerId" to menu.containerId,
            "menuClass" to (menu::class.simpleName ?: menu.javaClass.simpleName),
            "totalSlots" to total,
            "nonEmptySlots" to nonEmpty,
        )
    }
}

private fun stripMcpClientCommandPrefix(raw: String, configuredPrefix: String): String? = when {
    configuredPrefix.isNotEmpty() && raw.startsWith(configuredPrefix) -> raw.removePrefix(configuredPrefix)
    raw.startsWith(".") -> raw.removePrefix(".")
    else -> null
}

private fun submitChatScreenText(trimmed: String): Any {
    require(trimmed.isNotEmpty()) { "Cannot submit blank chat message" }
    val prefix = CommandManager.GlobalSettings.prefix
    val policyCheck = McpInteractionTools.checkChatSubmissionPolicy(trimmed, prefix)
    if (!policyCheck.allowed) {
        return McpPolicyDenialPayload(policyCheck.denialMessage ?: "Chat submission denied by MCP policy")
    }
    val clientBody = stripMcpClientCommandPrefix(trimmed, prefix)
    when {
        trimmed.startsWith("/") -> {
            val player = mc.player ?: error("Not in world")
            player.connection.sendCommand(trimmed.substring(1))
        }
        clientBody != null -> CommandManager.executeFromMcp(clientBody)
        else -> McpSurvivalActions.sendChat(trimmed)
    }
    mc.gui.setScreen(null)
    return mapOf(
        "success" to true,
        "screenClass" to "ChatScreen",
        "submitted" to true,
        "isCommand" to (trimmed.startsWith("/") || clientBody != null),
    )
}

internal data class MoveHoldSpec(
    val forward: Boolean = false,
    val back: Boolean = false,
    val left: Boolean = false,
    val right: Boolean = false,
    val jump: Boolean = false,
    val sneak: Boolean = false,
    val sprint: Boolean = false,
) {
    fun hasAnyKey(): Boolean = forward || back || left || right || jump || sneak || sprint
}

/**
 * Tick-driven vanilla keyboard movement hold controller for MCP `moveInput`.
 * Automatically releases keys on policy revocation, OpSec lock, screen open, world change, or disconnect.
 */
internal object McpMoveHoldController : EventListener {

    private class ActiveMoveHold(
        val spec: MoveHoldSpec,
        val maxTicks: Int,
        val deferred: CompletableDeferred<Int>,
    ) {
        var elapsedTicks: Int = 0
    }

    private val lock = Any()

    @Volatile
    private var activeHold: ActiveMoveHold? = null

    fun hasActiveHold(): Boolean = activeHold != null

    fun begin(spec: MoveHoldSpec, holdTicks: Int): CompletableDeferred<Int> {
        val deferred = CompletableDeferred<Int>()
        synchronized(lock) {
            activeHold?.let { prev -> prev.deferred.complete(prev.elapsedTicks) }
            activeHold = ActiveMoveHold(spec, holdTicks, deferred)
        }
        return deferred
    }

    suspend fun await(deferred: CompletableDeferred<Int>, holdTicks: Int): Int = try {
        withTimeoutOrNull(holdTicks * 100L + 1_500L) { deferred.await() } ?: holdTicks
    } finally {
        synchronized(lock) {
            if (activeHold?.deferred === deferred) activeHold = null
        }
    }

    fun release() {
        val hold = synchronized(lock) {
            val current = activeHold
            activeHold = null
            current
        } ?: return
        hold.deferred.complete(hold.elapsedTicks)
    }

    @Suppress("unused")
    private val keyBindHandler = handler<KeybindIsPressedEvent> { event ->
        val move = activeHold?.spec ?: return@handler
        val matched = (move.forward && event.keyBinding == mc.options.keyUp) ||
            (move.back && event.keyBinding == mc.options.keyDown) ||
            (move.left && event.keyBinding == mc.options.keyLeft) ||
            (move.right && event.keyBinding == mc.options.keyRight) ||
            (move.jump && event.keyBinding == mc.options.keyJump) ||
            (move.sneak && event.keyBinding == mc.options.keyShift) ||
            (move.sprint && event.keyBinding == mc.options.keySprint)
        if (matched) event.isPressed = true
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val hold = activeHold ?: return@handler
        val snap = McpAccessPolicy.snapshot()
        val policyOk = snap.enabledByLaunchFlag &&
            snap.tier != McpTier.DISABLED &&
            !snap.paused &&
            !SelfDestruct.isDestructed &&
            !OpSecHardenedLock.isLocked &&
            snap.scopes[McpScope.NAVIGATION] == true
        if (!policyOk || mc.player == null || mc.gui.screen() != null) {
            release()
            return@handler
        }
        hold.elapsedTicks += 1
        if (hold.elapsedTicks >= hold.maxTicks) {
            release()
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> { release() }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> { release() }
}
