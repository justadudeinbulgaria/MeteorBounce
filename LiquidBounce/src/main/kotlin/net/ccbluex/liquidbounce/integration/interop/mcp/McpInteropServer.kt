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

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.view
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.TungstenThrottleRequest
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.applyTungstenThrottleRequest
import net.ccbluex.liquidbounce.utils.client.GitInfo
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot

internal data class McpImagePayload(
    val textSummary: String,
    val mimeType: String,
    val base64Data: String,
)

internal data class McpPolicyDenialPayload(
    val message: String,
)

internal class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val requiredScopes: Set<McpScope>,
    val handler: suspend (JsonObject) -> Any?,
)

internal object McpToolSupport {

    fun sanitizeSpecialNumbers(value: Any?): Any? = when (value) {
        is Double -> value.finiteOrNull()
        is Float -> value.finiteOrNull()
        is Map<*, *> -> value.entries.associate { (k, v) -> k to sanitizeSpecialNumbers(v) }
        is Iterable<*> -> value.map { sanitizeSpecialNumbers(it) }
        else -> value
    }

    fun schema(vararg specs: String): JsonObject {
        val props = JsonObject()
        val required = JsonArray()
        for (spec in specs) {
            val optional = spec.endsWith("?")
            val clean = spec.removeSuffix("?")
            val parts = clean.split(":", limit = 2)
            val propName = parts[0]
            val kind = parts.getOrElse(1) { "string" }
            val propSchema = JsonObject()
            when (kind) {
                "int" -> propSchema.addProperty("type", "integer")
                "num" -> propSchema.addProperty("type", "number")
                "bool" -> propSchema.addProperty("type", "boolean")
                "array" -> {
                    propSchema.addProperty("type", "array")
                    propSchema.add("items", JsonObject().apply { addProperty("type", "string") })
                }
                else -> propSchema.addProperty("type", "string")
            }
            props.add(propName, propSchema)
            if (!optional) {
                required.add(propName)
            }
        }
        return JsonObject().apply {
            addProperty("type", "object")
            add("properties", props)
            if (!required.isEmpty) {
                add("required", required)
            }
        }
    }

    fun argInt(args: JsonObject, key: String): Int =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asInt
            ?: throw IllegalArgumentException("Missing integer argument '$key'")

    fun argIntOpt(args: JsonObject, key: String): Int? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asInt

    fun argDoubleOpt(args: JsonObject, key: String): Double? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asDouble

    fun argBoolOpt(args: JsonObject, key: String): Boolean? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean

    fun argStr(args: JsonObject, key: String): String =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing string argument '$key'")

    fun argStrOpt(args: JsonObject, key: String): String? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asString

    fun argStrListOpt(args: JsonObject, key: String): List<String> {
        val elem = args.get(key) ?: return emptyList()
        return when {
            elem.isJsonArray -> elem.asJsonArray
                .filter { it.isJsonPrimitive }
                .map { it.asString }
            elem.isJsonPrimitive -> elem.asString.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
    }
}

internal data class McpHttpOutcome(
    val statusCode: Int,
    val jsonBody: String?,
)

/**
 * In-mod Model Context Protocol (MCP) server over Streamable HTTP (`POST /mcp`).
 *
 * Adapted from `unionclef` (`adris.altoclef.mcp.McpServer`, `src/main/java/adris/altoclef/mcp/McpServer.java:22-278`)
 * and integrated into [net.ccbluex.liquidbounce.integration.interop.ClientInteropServer] so cognitive
 * agents (Claude, Antigravity, MCP clients) and automation scripts can connect directly to any running
 * game session and drive perception, `TungstenEngine` physics navigation, `SmartTravel`, `BoatPilot`,
 * `ElytraPilot`, and Compute Boost render throttling over JSON-RPC 2.0.
 */
internal object McpInteropServer {

    const val PROTOCOL_VERSION = "2024-11-05"
    private const val SERVER_NAME = "meteorbounce"
    internal const val DISABLED_ERROR_JSON =
        """{"error":"MCP is disabled. Launch Minecraft with -Dmeteorbounce.mcp=observe|survival|assisted|full (or METEORBOUNCE_MCP=...) to enable AI agent access."}"""

    private const val RPC_PARSE_ERROR = -32700
    private const val RPC_INVALID_REQUEST = -32600
    private const val RPC_METHOD_NOT_FOUND = -32601
    private const val RPC_INVALID_PARAMS = -32602
    private const val RPC_INTERNAL_ERROR = -32603

    private val gson = Gson()

    private val tools: List<McpTool> = McpToolCatalog.buildTools()

    internal fun isEndpointDisabled(): Boolean =
        SelfDestruct.isDestructed || !McpAccessPolicy.enabledByLaunchFlag || McpAccessPolicy.tier == McpTier.DISABLED

    suspend fun dispatchJsonRpcPayload(
        rawBody: String,
        toolOverride: (suspend (String, JsonObject) -> Any?)? = null,
    ): McpHttpOutcome {
        if (isEndpointDisabled()) {
            return McpHttpOutcome(403, DISABLED_ERROR_JSON)
        }

        val parsed = runCatching { JsonParser.parseString(rawBody) }.getOrElse { err ->
            val errObj = buildError(null, RPC_PARSE_ERROR, "Parse error: ${err.message}")
            return McpHttpOutcome(200, gson.toJson(errObj))
        }

        val responseElement: JsonElement? = when {
            parsed.isJsonArray -> dispatchBatch(parsed.asJsonArray, toolOverride)
            parsed.isJsonObject -> handleSingleRpc(parsed.asJsonObject, toolOverride)
            else -> buildError(null, RPC_INVALID_REQUEST, "Expected JSON object or array")
        }

        return if (responseElement == null) {
            McpHttpOutcome(202, null)
        } else {
            McpHttpOutcome(200, gson.toJson(responseElement))
        }
    }

    private suspend fun dispatchBatch(
        arr: JsonArray,
        toolOverride: (suspend (String, JsonObject) -> Any?)?,
    ): JsonElement? {
        if (arr.isEmpty) {
            return buildError(null, RPC_INVALID_REQUEST, "Empty JSON-RPC batch")
        }
        val out = JsonArray()
        for (elem in arr) {
            val single = if (elem.isJsonObject) {
                handleSingleRpc(elem.asJsonObject, toolOverride)
            } else {
                buildError(null, RPC_INVALID_REQUEST, "Invalid batch element")
            }
            if (single != null) out.add(single)
        }
        return if (out.isEmpty) null else out
    }

    private suspend fun handleSingleRpc(
        req: JsonObject,
        toolOverride: (suspend (String, JsonObject) -> Any?)?,
    ): JsonObject? {
        val idElem = req.get("id")
        val isNotification = idElem == null || idElem.isJsonNull
        val method = req.get("method")?.takeIf { it.isJsonPrimitive }?.asString ?: ""

        if (method.isEmpty()) {
            return if (isNotification) null else buildError(idElem, RPC_INVALID_REQUEST, "Missing method")
        }
        if (isNotification) {
            return null
        }

        return try {
            val result: JsonObject = when (method) {
                "initialize" -> buildInitializeResult()
                "ping" -> JsonObject()
                "tools/list" -> buildToolsListResult()
                "tools/call" -> {
                    val params = req.get("params")?.takeIf { it.isJsonObject }?.asJsonObject
                        ?: return buildError(idElem, RPC_INVALID_PARAMS, "Missing params object for tools/call")
                    handleToolCall(params, toolOverride)
                }
                else -> return buildError(idElem, RPC_METHOD_NOT_FOUND, "Method not found: $method")
            }
            JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                add("id", idElem)
                add("result", result)
            }
        } catch (err: IllegalArgumentException) {
            buildError(idElem, RPC_INVALID_PARAMS, err.message ?: "Invalid params")
        } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
            buildError(idElem, RPC_INTERNAL_ERROR, "Internal error: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun buildInitializeResult(): JsonObject {
        val caps = JsonObject().apply {
            add("tools", JsonObject())
        }
        val info = JsonObject().apply {
            addProperty("name", SERVER_NAME)
            val version = if (Minecraft.getInstance() != null) {
                runCatching { LiquidBounce.clientVersion }.getOrElse { GitInfo.version() }
            } else {
                GitInfo.version()
            }
            addProperty("version", version)
        }
        return JsonObject().apply {
            addProperty("protocolVersion", PROTOCOL_VERSION)
            add("capabilities", caps)
            add("serverInfo", info)
            addProperty("instructions", McpAccessPolicy.buildInitializeInstructions())
        }
    }

    private fun buildToolsListResult(): JsonObject {
        val snap = McpAccessPolicy.snapshot()
        val arr = JsonArray()
        for (tool in tools) {
            val check = McpAccessPolicy.checkToolAccess(tool.name, tool.requiredScopes)
            val isMutating = tool.requiredScopes.any { it != McpScope.OBSERVE }
            val effectiveDescription = when {
                check.allowed -> tool.description
                snap.paused && isMutating -> "${tool.description} [PAUSED by player]"
                OpSecHardenedLock.isLocked && isMutating ->
                    "${tool.description} [LOCKED — Hardened Anti-Cheat passive-only lock]"
                else -> {
                    val missing = tool.requiredScopes.filter { snap.scopes[it] != true }
                    val scopeLabel = (missing.ifEmpty { tool.requiredScopes.toList() }).joinToString("+") { it.name }
                    "${tool.description} [LOCKED — requires $scopeLabel]"
                }
            }
            arr.add(
                JsonObject().apply {
                    addProperty("name", tool.name)
                    addProperty("description", effectiveDescription)
                    add("inputSchema", tool.inputSchema)
                },
            )
        }
        return JsonObject().apply {
            add("tools", arr)
        }
    }

    internal fun sanitizeSpecialNumbers(value: Any?): Any? = McpToolSupport.sanitizeSpecialNumbers(value)

    private suspend fun handleToolCall(
        params: JsonObject,
        toolOverride: (suspend (String, JsonObject) -> Any?)?,
    ): JsonObject {
        val startedMs = System.currentTimeMillis()
        val name = params.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing tool 'name'")
        val args = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val tool = tools.firstOrNull { it.name == name }
        if (tool == null) {
            McpAccessPolicy.recordAudit(name, allowed = false, summary = "unknown tool", durationMs = 0L)
            return buildToolContent("Unknown tool: $name", isError = true)
        }

        val (targetModName, targetModAliases) = resolveTargetModuleForPolicy(
            toolName = name,
            args = args,
            allowModuleLookup = toolOverride == null,
        )
        val access = McpAccessPolicy.checkToolAccess(
            toolName = name,
            requiredScopes = tool.requiredScopes,
            targetModuleName = targetModName,
            targetModuleAliases = targetModAliases,
        )
        if (!access.allowed) {
            val denial = access.denialMessage ?: "Tool '$name' is denied by MCP policy"
            val elapsedMs = System.currentTimeMillis() - startedMs
            McpAccessPolicy.recordAudit(name, allowed = false, summary = "denied: $denial", durationMs = elapsedMs)
            return buildToolContent(denial, isError = true)
        }

        return executeToolAndRecordAudit(tool, args, toolOverride, startedMs)
    }

    private suspend fun executeToolAndRecordAudit(
        tool: McpTool,
        args: JsonObject,
        toolOverride: (suspend (String, JsonObject) -> Any?)?,
        startedMs: Long,
    ): JsonObject {
        return try {
            val payload = if (toolOverride != null) toolOverride(tool.name, args) else tool.handler(args)
            val elapsedMs = System.currentTimeMillis() - startedMs
            if (payload is McpPolicyDenialPayload) {
                McpAccessPolicy.recordAudit(
                    tool = tool.name,
                    allowed = false,
                    summary = "denied: ${payload.message}",
                    durationMs = elapsedMs,
                )
                return buildToolContent(payload.message, isError = true)
            }
            McpAccessPolicy.recordAudit(
                tool = tool.name,
                allowed = true,
                summary = summarizeToolCall(tool.name, args),
                durationMs = elapsedMs,
            )
            when (payload) {
                is McpImagePayload -> buildImageToolContent(payload)
                is String -> buildToolContent(payload, isError = false)
                else -> buildToolContent(gson.toJson(sanitizeSpecialNumbers(payload)), isError = false)
            }
        } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
            val message = err.message ?: err.javaClass.simpleName
            val elapsedMs = System.currentTimeMillis() - startedMs
            McpAccessPolicy.recordAudit(tool.name, allowed = true, summary = "error: $message", durationMs = elapsedMs)
            buildToolContent("Tool error: $message", isError = true)
        }
    }

    private fun buildError(id: JsonElement?, code: Int, message: String): JsonObject =
        JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            if (id != null) add("id", id) else add("id", com.google.gson.JsonNull.INSTANCE)
            add(
                "error",
                JsonObject().apply {
                    addProperty("code", code)
                    addProperty("message", message)
                },
            )
        }
}

private fun buildToolContent(text: String, isError: Boolean): JsonObject {
    val contentItem = JsonObject().apply {
        addProperty("type", "text")
        addProperty("text", text)
    }
    return JsonObject().apply {
        add("content", JsonArray().apply { add(contentItem) })
        addProperty("isError", isError)
    }
}

private fun buildImageToolContent(payload: McpImagePayload): JsonObject {
    val textItem = JsonObject().apply {
        addProperty("type", "text")
        addProperty("text", payload.textSummary)
    }
    val imageItem = JsonObject().apply {
        addProperty("type", "image")
        addProperty("data", payload.base64Data)
        addProperty("mimeType", payload.mimeType)
    }
    return JsonObject().apply {
        add(
            "content",
            JsonArray().apply {
                add(textItem)
                add(imageItem)
            },
        )
        addProperty("isError", false)
    }
}

private fun Double.finiteOrNull(): Double? = if (isFinite()) this else null

private fun Float.finiteOrNull(): Float? = if (isFinite()) this else null

private fun resolveTargetModuleForPolicy(
    toolName: String,
    args: JsonObject,
    allowModuleLookup: Boolean,
): Pair<String?, List<String>> {
    if (toolName != "toggleModule" && toolName != "setModuleSetting") {
        return null to emptyList()
    }
    val rawName = extractModuleArg(toolName, args) ?: return null to emptyList()
    if (!allowModuleLookup || Minecraft.getInstance() == null) {
        return rawName to emptyList()
    }
    val trimmed = rawName.trim()
    val matched = runCatching {
        ModuleManager.firstOrNull { mod ->
            mod.name.equals(trimmed, ignoreCase = true) ||
                mod.aliases.any { alias -> alias.equals(trimmed, ignoreCase = true) }
        }
    }.getOrNull()
    return if (matched != null) matched.name to matched.aliases else rawName to emptyList()
}

private fun summarizeToolCall(toolName: String, args: JsonObject): String {
    val keys = args.keySet()
    if (keys.isEmpty()) return toolName
    return when (toolName) {
        "toggleModule", "setModuleSetting", "getModuleSettings" ->
            extractModuleArg(toolName, args) ?: keys.joinToString(",")
        "gotoXYZ", "smartGoto", "mineBlock", "placeBlock", "interactBlock" ->
            "(${args.get("x")},${args.get("y")},${args.get("z")})"
        "craftItem", "selectHotbarSlot" ->
            args.get("itemId")?.takeIf { it.isJsonPrimitive }?.asString
                ?: args.get("item")?.takeIf { it.isJsonPrimitive }?.asString
                ?: keys.joinToString(",")
        "buildBlueprint" ->
            "origin=(${args.get("originX")},${args.get("originY")},${args.get("originZ")})"
        "planGoal", "startGoal" ->
            McpToolSupport.argStrOpt(args, "item")
                ?: McpToolSupport.argStrOpt(args, "kit")
                ?: keys.joinToString(",")
        "withdrawFromChest" ->
            "${McpToolSupport.argStrOpt(args, "item") ?: "?"}@(${args.get("x")},${args.get("y")},${args.get("z")})"
        "smeltItem" ->
            McpToolSupport.argStrOpt(args, "output")
                ?: McpToolSupport.argStrOpt(args, "item")
                ?: McpToolSupport.argStrOpt(args, "input")
                ?: keys.joinToString(",")
        "huntMob" ->
            McpToolSupport.argStrOpt(args, "dropItem")
                ?: McpToolSupport.argStrOpt(args, "entityType")
                ?: keys.joinToString(",")
        "typeScreenText" ->
            "submit=${McpToolSupport.argBoolOpt(args, "submit") ?: false}"
        "clickChatAction" ->
            McpToolSupport.argIntOpt(args, "actionId")?.let { "actionId=$it" }
                ?: McpToolSupport.argStrOpt(args, "label")?.take(40)
                ?: keys.joinToString(",")
        "clickScreenButton" ->
            McpToolSupport.argIntOpt(args, "index")?.let { "index=$it" }
                ?: McpToolSupport.argStrOpt(args, "label")?.take(40)
                ?: keys.joinToString(",")
        "moveInput" ->
            "ticks=${McpToolSupport.argIntOpt(args, "ticks") ?: McpInteractionTools.DEFAULT_MOVE_TICKS}"
        "serverAuth" ->
            "mode=${McpToolSupport.argStrOpt(args, "mode") ?: "auto"}"
        "dispatchSplitCommand" ->
            McpToolSupport.argStrOpt(args, "command") ?: keys.joinToString(",")
        else -> keys.joinToString(",")
    }
}

private fun extractModuleArg(toolName: String, args: JsonObject): String? = when (toolName) {
    "setModuleSetting", "getModuleSettings" ->
        McpToolSupport.argStrOpt(args, "module") ?: McpToolSupport.argStrOpt(args, "name")
    else ->
        McpToolSupport.argStrOpt(args, "name") ?: McpToolSupport.argStrOpt(args, "module")
}

@Suppress("LongParameterList")
internal data class PathStatusTelemetry(
    val activeMode: String = "IDLE",
    val baritoneProcess: String = BaritoneProcess.IDLE.name,
    val waypoints: Int = 0,
    val predictedDriftCm: Float = 0f,
    val boatActive: Boolean = false,
    val elytraActive: Boolean = false,
    val survivalAction: String? = null,
    val safeguardTripped: Boolean = false,
)

internal object McpToolCatalog {

    @Volatile
    private var lastMcpGoal: BlockPos? = null

    internal fun hasLastGoal(): Boolean = lastMcpGoal != null

    internal fun setLastGoal(goal: BlockPos?) {
        lastMcpGoal = goal
    }

    internal fun clearLastGoal() {
        lastMcpGoal = null
    }

    fun buildTools(): List<McpTool> {
        McpBlueprintBuilder.ensureGoalMutualExclusionWired()
        McpGoalTools.wirePolicyHooks()
        return McpPerceptionTools.tools() +
            McpNavigationToolDescriptors.tools() +
            McpSurvivalToolDescriptors.tools() +
            McpWorldBuildToolDescriptors.tools() +
            McpInteractionTools.tools() +
            McpGoalTools.tools() +
            McpClientToolDescriptors.tools() +
            McpOpSecTools.tools() +
            McpAuthTools.tools() +
            McpSplitTools.tools()
    }

    fun readPathStatus(): Map<String, Any?> {
        val player = mc.player
        val status = BaritoneService.status
        val target = TungstenEngine.activeTarget ?: TungstenEngine.standaloneTarget
        val busy = TungstenEngine.isActive || status.process != BaritoneProcess.IDLE
        return computePathStatus(
            playerPos = player?.let { Vec3(it.x, it.y, it.z) },
            targetPos = target?.let { BlockPos(it.x, it.y, it.z) },
            baritoneGoal = status.goal,
            busy = busy,
            telemetry = PathStatusTelemetry(
                activeMode = TungstenEngine.activeModeLabel(),
                baritoneProcess = status.process.name,
                waypoints = TungstenEngine.currentPlan?.waypoints?.size ?: 0,
                predictedDriftCm = TungstenEngine.lastMppiDecision?.predictedDriftCm ?: 0f,
                boatActive = BoatPilot.active,
                elytraActive = ElytraPilot.active,
                survivalAction = SurvivalSupervisor.statusSnapshot().activeAction,
                safeguardTripped = runCatching { TungstenEngine.safeguardSnapshot().tripped }.getOrDefault(false),
            ),
        )
    }

    internal fun computePathStatus(
        playerPos: Vec3?,
        targetPos: BlockPos?,
        baritoneGoal: BlockPos?,
        busy: Boolean,
        telemetry: PathStatusTelemetry = PathStatusTelemetry(),
    ): Map<String, Any?> {
        val goalPos = targetPos ?: baritoneGoal ?: lastMcpGoal
        val horizDist = if (playerPos != null && goalPos != null) {
            hypot(goalPos.x + 0.5 - playerPos.x, goalPos.z + 0.5 - playerPos.z)
        } else {
            null
        }
        val vertDist = if (playerPos != null && goalPos != null) {
            kotlin.math.abs(goalPos.y.toDouble() - playerPos.y)
        } else {
            null
        }
        val arrived = !busy && horizDist != null && vertDist != null && horizDist <= 0.85 && vertDist <= 1.25
        return mapOf(
            "busy" to busy,
            "activeMode" to telemetry.activeMode,
            "baritoneProcess" to telemetry.baritoneProcess,
            "pos" to playerPos?.let { mapOf("x" to it.x, "y" to it.y, "z" to it.z) },
            "goal" to goalPos?.let { mapOf("x" to it.x, "y" to it.y, "z" to it.z) },
            "distanceHorizontal" to horizDist,
            "distanceVertical" to vertDist,
            "arrived" to arrived,
            "waypoints" to telemetry.waypoints,
            "predictedDriftCm" to telemetry.predictedDriftCm,
            "boatActive" to telemetry.boatActive,
            "elytraActive" to telemetry.elytraActive,
            "survivalAction" to telemetry.survivalAction,
            "safeguardTripped" to telemetry.safeguardTripped,
        )
    }
}

private object McpNavigationToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        gotoTool(),
        smartGotoTool(),
        pathStatusTool(),
        stopPathingTool(),
        setRenderThrottleTool(),
        executeBaritoneTool(),
    )

    private fun gotoTool() = McpTool(
        name = "gotoXYZ",
        description = "Navigate to block coordinates (x, y, z) via Tungsten physics + Baritone macro planner. " +
            "Fire-and-poll: call pathStatus afterwards until arrived=true.",
        inputSchema = McpToolSupport.schema("x:int", "y:int", "z:int"),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = { args ->
            val x = McpToolSupport.argInt(args, "x")
            val y = McpToolSupport.argInt(args, "y")
            val z = McpToolSupport.argInt(args, "z")
            val walkOnly = McpAccessPolicy.snapshot().scopes[McpScope.MODULES] != true
            withContext(Dispatchers.Minecraft) {
                if (!ModuleBaritone.enabled) ModuleBaritone.enabled = true
                val started = BaritoneService.goto(
                    BaritoneGoal.Block(x, y, z),
                    owner = "mcp",
                    allowSmartUpgrade = false,
                    walkOnly = walkOnly,
                )
                McpToolCatalog.setLastGoal(if (started) BlockPos(x, y, z) else null)
                mapOf("started" to started, "walkOnly" to walkOnly, "goal" to mapOf("x" to x, "y" to y, "z" to z))
            }
        },
    )

    private fun smartGotoTool() = McpTool(
        name = "smartGoto",
        description = "Multi-modal SmartTravel to (x, y, z): automatically coordinates ElytraPilot, " +
            "BoatPilot, and TungstenEngine final-mile physics execution.",
        inputSchema = McpToolSupport.schema("x:int", "y:int", "z:int"),
        requiredScopes = setOf(McpScope.NAVIGATION, McpScope.MODULES),
        handler = { args ->
            val x = McpToolSupport.argInt(args, "x")
            val y = McpToolSupport.argInt(args, "y")
            val z = McpToolSupport.argInt(args, "z")
            withContext(Dispatchers.Minecraft) {
                if (!ModuleBaritone.enabled) ModuleBaritone.enabled = true
                val started = BaritoneService.smartTravel(BaritoneGoal.Block(x, y, z), owner = "mcp")
                McpToolCatalog.setLastGoal(if (started) BlockPos(x, y, z) else null)
                mapOf("started" to started, "goal" to mapOf("x" to x, "y" to y, "z" to z))
            }
        },
    )

    private fun pathStatusTool() = McpTool(
        name = "pathStatus",
        description = "Poll current navigation progress: active, activeMode, player position, goal, " +
            "distanceToGoal, arrived (< 0.85m horizontal & < 1.25m vertical), waypoints, and MPPI drift.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = { withContext(Dispatchers.Minecraft) { McpToolCatalog.readPathStatus() } },
    )

    private fun stopPathingTool() = McpTool(
        name = "stopPathing",
        description = "Immediately stop all active pathfinding and physics pilots (Tungsten, Baritone, " +
            "SmartTravel, BoatPilot, and ElytraPilot).",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = {
            withContext(Dispatchers.Minecraft) {
                BaritoneService.stop(owner = "mcp")
                TungstenEngine.stopStandalone()
                McpToolCatalog.clearLastGoal()
                mapOf("stopped" to true, "active" to TungstenEngine.isActive)
            }
        },
    )

    private fun setRenderThrottleTool() = McpTool(
        name = "setRenderThrottle",
        description = "Configure Compute Boost visual throttling and Tungsten toggles live (`enabled`, " +
            "`boostFpsCap`, `parkour`, `idleProjectileDodge`).",
        inputSchema = McpToolSupport.schema(
            "enabled:bool?",
            "boostFpsCap:int?",
            "parkour:bool?",
            "idleProjectileDodge:bool?",
        ),
        requiredScopes = setOf(McpScope.NAVIGATION, McpScope.MODULES),
        handler = { args ->
            val req = TungstenThrottleRequest(
                enabled = McpToolSupport.argBoolOpt(args, "enabled"),
                boostFpsCap = McpToolSupport.argIntOpt(args, "boostFpsCap"),
                idleProjectileDodge = McpToolSupport.argBoolOpt(args, "idleProjectileDodge"),
                parkour = McpToolSupport.argBoolOpt(args, "parkour"),
            )
            withContext(Dispatchers.Minecraft) { applyTungstenThrottleRequest(req) }
        },
    )

    private fun executeBaritoneTool() = McpTool(
        name = "executeBaritone",
        description = "Execute any `.baritone` / `.b` subcommand directly (e.g. 'mine diamond_ore', " +
            "'tungsten', 'boat 100 200', 'elytra 500 -300').",
        inputSchema = McpToolSupport.schema("command:string"),
        requiredScopes = setOf(McpScope.NAVIGATION, McpScope.MODULES),
        handler = { args ->
            val cmd = McpToolSupport.argStr(args, "command").trim()
                .removePrefix(".").removePrefix("baritone ").removePrefix("b ")
            require(cmd.isNotEmpty()) { "Baritone command cannot be empty" }
            withContext(Dispatchers.Minecraft) {
                CommandBaritone.ownerOverride.set("mcp")
                try {
                    CommandManager.executeFromMcp("baritone $cmd")
                    mapOf("success" to true, "status" to BaritoneService.status.view())
                } finally {
                    CommandBaritone.ownerOverride.remove()
                }
            }
        },
    )
}

private object McpSurvivalToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        selectHotbarSlotTool(),
        clickContainerSlotTool(),
        craftItemTool(),
        lookAtTool(),
        useItemTool(),
        attackEntityTool(),
        interactEntityTool(),
        sendChatTool(),
    )

    private fun selectHotbarSlotTool() = McpTool(
        name = "selectHotbarSlot",
        description = "Select hotbar slot 0..8 directly or locate `itemId` in hotbar / pull from main " +
            "inventory via SWAP.",
        inputSchema = McpToolSupport.schema("slot:int?", "itemId:string?", "item:string?"),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val slot = McpToolSupport.argIntOpt(args, "slot")
            val itemId = McpToolSupport.argStrOpt(args, "itemId") ?: McpToolSupport.argStrOpt(args, "item")
            withContext(Dispatchers.Minecraft) { McpSurvivalActions.selectHotbarSlot(slot, itemId) }
        },
    )

    private fun clickContainerSlotTool() = McpTool(
        name = "clickContainerSlot",
        description = "Click a slot in the player inventory or open container (`PICKUP`, `QUICK_MOVE`, " +
            "`SWAP`, `THROW`, `CLONE`, `PICKUP_ALL`).",
        inputSchema = McpToolSupport.schema("slotId:int", "button:int?", "action:string?", "containerId:int?"),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val slotId = McpToolSupport.argInt(args, "slotId")
            val button = McpToolSupport.argIntOpt(args, "button") ?: 0
            val action = McpToolSupport.argStrOpt(args, "action") ?: "PICKUP"
            val containerId = McpToolSupport.argIntOpt(args, "containerId")
            withContext(Dispatchers.Minecraft) {
                McpSurvivalActions.clickContainerSlot(slotId, button, action, containerId)
            }
        },
    )

    private fun craftItemTool() = McpTool(
        name = "craftItem",
        description = "Craft items in 2x2 player inventory or open 3x3 CraftingMenu using real container " +
            "clicks (logs->planks, planks->sticks/crafting_table/chest/tools, coal+stick->torch, etc.).",
        inputSchema = McpToolSupport.schema("itemId:string?", "item:string?", "count:int?"),
        requiredScopes = setOf(McpScope.INVENTORY),
        handler = { args ->
            val itemId = requireNotNull(
                McpToolSupport.argStrOpt(args, "itemId") ?: McpToolSupport.argStrOpt(args, "item"),
            ) { "Missing string argument 'itemId'" }
            val count = McpToolSupport.argIntOpt(args, "count") ?: 1
            val result = withContext(Dispatchers.Minecraft) {
                McpSurvivalActions.craftItem(itemId, count)
            }
            if ((result["craftedCount"] as? Int ?: 0) > 0) {
                McpBlueprintBuilder.awaitTicks(2)
            }
            result
        },
    )

    private fun lookAtTool() = McpTool(
        name = "lookAt",
        description = "Aim player view at world coordinates (x, y, z) or an entity by `entityId`.",
        inputSchema = McpToolSupport.schema("x:num?", "y:num?", "z:num?", "entityId:int?"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val x = McpToolSupport.argDoubleOpt(args, "x")
            val y = McpToolSupport.argDoubleOpt(args, "y")
            val z = McpToolSupport.argDoubleOpt(args, "z")
            val entityId = McpToolSupport.argIntOpt(args, "entityId")
            withContext(Dispatchers.Minecraft) { McpSurvivalActions.lookAt(x, y, z, entityId) }
        },
    )

    private fun useItemTool() = McpTool(
        name = "useItem",
        description = "Use held item in MAIN_HAND or OFF_HAND; set `holdTicks` (e.g. 35) to eat food or " +
            "draw a bow over real game ticks.",
        inputSchema = McpToolSupport.schema("hand:string?", "holdTicks:int?"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val hand = McpToolSupport.argStrOpt(args, "hand") ?: "MAIN_HAND"
            val holdTicks = McpToolSupport.argIntOpt(args, "holdTicks") ?: 0
            McpSurvivalActions.useItem(hand, holdTicks)
        },
    )

    private fun attackEntityTool() = McpTool(
        name = "attackEntity",
        description = "Aim at and attack an entity by `entityId` within vanilla reach (<= 4.5m).",
        inputSchema = McpToolSupport.schema("entityId:int"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val entityId = McpToolSupport.argInt(args, "entityId")
            withContext(Dispatchers.Minecraft) { McpSurvivalActions.attackEntity(entityId) }
        },
    )

    private fun interactEntityTool() = McpTool(
        name = "interactEntity",
        description = "Right-click an entity by `entityId` within vanilla reach (<= 4.5m).",
        inputSchema = McpToolSupport.schema("entityId:int", "hand:string?"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val entityId = McpToolSupport.argInt(args, "entityId")
            val hand = McpToolSupport.argStrOpt(args, "hand") ?: "MAIN_HAND"
            withContext(Dispatchers.Minecraft) { McpSurvivalActions.interactEntity(entityId, hand) }
        },
    )

    private fun sendChatTool() = McpTool(
        name = "sendChat",
        description = "Send a plain chat message (rejects '/' and '.' command prefixes; use runCommand " +
            "for commands).",
        inputSchema = McpToolSupport.schema("message:string"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val raw = McpToolSupport.argStr(args, "message")
            McpSurvivalActions.validatePlainChatMessage(raw)
            withContext(Dispatchers.Minecraft) { McpSurvivalActions.sendChat(raw) }
        },
    )
}

private object McpWorldBuildToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        mineBlockTool(),
        placeBlockTool(),
        interactBlockTool(),
        buildBlueprintTool(),
        buildStatusTool(),
        cancelBuildTool(),
    )

    private fun mineBlockTool() = McpTool(
        name = "mineBlock",
        description = "Break block at (x, y, z) over real Survival game ticks within reach (<= 4.5m), " +
            "optionally auto-equipping the best hotbar tool.",
        inputSchema = McpToolSupport.schema("x:int", "y:int", "z:int", "autoTool:bool?", "maxTicks:int?"),
        requiredScopes = setOf(McpScope.WORLD_BUILD),
        handler = { args ->
            val x = McpToolSupport.argInt(args, "x")
            val y = McpToolSupport.argInt(args, "y")
            val z = McpToolSupport.argInt(args, "z")
            val autoTool = McpToolSupport.argBoolOpt(args, "autoTool") ?: true
            val maxTicks = McpToolSupport.argIntOpt(args, "maxTicks") ?: 200
            val deferred = withContext(Dispatchers.Minecraft) {
                McpBlueprintBuilder.startMineBlock(x, y, z, autoTool, maxTicks)
            }
            deferred.await()
        },
    )

    private fun placeBlockTool() = McpTool(
        name = "placeBlock",
        description = "Place a block at (x, y, z) within vanilla reach (<= 4.5m), checking replaceability, " +
            "player hitbox self-intersection, solid support face, hotbar/inventory selection, optional " +
            "directional `facing` (north/south/east/west/up/down with 2-tick server rotation sync), and `sneak`.",
        inputSchema = McpToolSupport.schema(
            "x:int",
            "y:int",
            "z:int",
            "blockId:string?",
            "block:string?",
            "face:string?",
            "autoSelect:bool?",
            "facing:string?",
            "sneak:bool?",
        ),
        requiredScopes = setOf(McpScope.WORLD_BUILD),
        handler = { args ->
            val x = McpToolSupport.argInt(args, "x")
            val y = McpToolSupport.argInt(args, "y")
            val z = McpToolSupport.argInt(args, "z")
            val blockId = McpToolSupport.argStrOpt(args, "blockId") ?: McpToolSupport.argStrOpt(args, "block")
            val face = McpToolSupport.argStrOpt(args, "face")
            val autoSelect = McpToolSupport.argBoolOpt(args, "autoSelect") ?: true
            val facing = McpToolSupport.argStrOpt(args, "facing")
            val sneak = McpToolSupport.argBoolOpt(args, "sneak")
            McpSurvivalActions.placeBlock(
                x = x,
                y = y,
                z = z,
                blockId = blockId,
                face = face,
                autoSelect = autoSelect,
                facing = facing,
                sneak = sneak,
            )
        },
    )

    private fun interactBlockTool() = McpTool(
        name = "interactBlock",
        description = "Right-click a block at (x, y, z) within vanilla reach (open crafting table, chest, " +
            "furnace, door, bed, lever).",
        inputSchema = McpToolSupport.schema("x:int", "y:int", "z:int", "face:string?", "hand:string?"),
        requiredScopes = setOf(McpScope.WORLD_BUILD),
        handler = { args ->
            val x = McpToolSupport.argInt(args, "x")
            val y = McpToolSupport.argInt(args, "y")
            val z = McpToolSupport.argInt(args, "z")
            val face = McpToolSupport.argStrOpt(args, "face")
            val hand = McpToolSupport.argStrOpt(args, "hand") ?: "MAIN_HAND"
            val result = withContext(Dispatchers.Minecraft) {
                McpSurvivalActions.interactBlock(x, y, z, face, hand)
            }
            if (result["success"] == true) {
                McpBlueprintBuilder.awaitTicks(2)
            }
            result
        },
    )

    private fun buildBlueprintTool() = McpTool(
        name = "buildBlueprint",
        description = "Start an asynchronous bottom-up Survival structure build from origin (originX, " +
            "originY, originZ) and `voxels` ([{dx, dy, dz, block, facing?, sneak?}], max 512). Poll via buildStatus.",
        inputSchema = buildBlueprintSchema(),
        requiredScopes = setOf(McpScope.WORLD_BUILD),
        handler = { args ->
            val originX = McpToolSupport.argInt(args, "originX")
            val originY = McpToolSupport.argInt(args, "originY")
            val originZ = McpToolSupport.argInt(args, "originZ")
            val voxels = McpBlueprintBuilder.parseBlueprintVoxels(args)
            val status = withContext(Dispatchers.Minecraft) {
                McpBlueprintBuilder.startBlueprint(originX, originY, originZ, voxels)
            }
            buildJobStatusToMap(status)
        },
    )

    private fun buildStatusTool() = McpTool(
        name = "buildStatus",
        description = "Poll active or last `buildBlueprint` / `mineBlock` job progress.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = { buildJobStatusToMap(McpBlueprintBuilder.status()) },
    )

    private fun cancelBuildTool() = McpTool(
        name = "cancelBuild",
        description = "Cancel an active `buildBlueprint` or `mineBlock` job.",
        inputSchema = McpToolSupport.schema("reason:string?"),
        requiredScopes = setOf(McpScope.WORLD_BUILD),
        handler = { args ->
            val reason = McpToolSupport.argStrOpt(args, "reason") ?: "cancelled"
            buildJobStatusToMap(McpBlueprintBuilder.cancel(reason))
        },
    )

    private fun buildBlueprintSchema(): JsonObject {
        val voxelProps = JsonObject().apply {
            add("dx", JsonObject().apply { addProperty("type", "integer") })
            add("dy", JsonObject().apply { addProperty("type", "integer") })
            add("dz", JsonObject().apply { addProperty("type", "integer") })
            add("block", JsonObject().apply { addProperty("type", "string") })
            add("facing", JsonObject().apply { addProperty("type", "string") })
            add("sneak", JsonObject().apply { addProperty("type", "boolean") })
        }
        val voxelsSchema = JsonObject().apply {
            addProperty("type", "array")
            add(
                "items",
                JsonObject().apply {
                    addProperty("type", "object")
                    add("properties", voxelProps)
                },
            )
        }
        val props = JsonObject().apply {
            add("originX", JsonObject().apply { addProperty("type", "integer") })
            add("originY", JsonObject().apply { addProperty("type", "integer") })
            add("originZ", JsonObject().apply { addProperty("type", "integer") })
            add("voxels", voxelsSchema)
        }
        val required = JsonArray().apply {
            add("originX")
            add("originY")
            add("originZ")
            add("voxels")
        }
        return JsonObject().apply {
            addProperty("type", "object")
            add("properties", props)
            add("required", required)
        }
    }

    private fun buildJobStatusToMap(status: BuildJobStatus): Map<String, Any?> = mapOf(
        "active" to status.active,
        "jobType" to status.jobType,
        "state" to status.state,
        "totalBlocks" to status.totalBlocks,
        "placedBlocks" to status.placedBlocks,
        "skippedBlocks" to status.skippedBlocks,
        "failedBlocks" to status.failedBlocks,
        "currentTarget" to status.currentTarget,
        "error" to status.error,
    )
}

private object McpClientToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        toggleModuleTool(),
        setModuleSettingTool(),
        setSmartAutomationTool(),
        runCommandTool(),
    )

    private fun toggleModuleTool() = McpTool(
        name = "toggleModule",
        description = "Enable, disable, or toggle any module by name across all 6 engines (subject to " +
            "protected denylist).",
        inputSchema = McpToolSupport.schema("name:string", "enabled:bool?"),
        requiredScopes = setOf(McpScope.MODULES),
        handler = { args ->
            val name = McpToolSupport.argStr(args, "name")
            val desired = McpToolSupport.argBoolOpt(args, "enabled")
            withContext(Dispatchers.Minecraft) { McpClientTools.toggleModule(name, desired) }
        },
    )

    private fun setModuleSettingTool() = McpTool(
        name = "setModuleSetting",
        description = "Update a module setting by `module` and `setting` path (top-level like 'Range' or " +
            "dotted like 'Rotation.Speed') across all 6 engines.",
        inputSchema = setModuleSettingSchema(),
        requiredScopes = setOf(McpScope.MODULES),
        handler = { args ->
            val moduleName = requireNotNull(
                McpToolSupport.argStrOpt(args, "module") ?: McpToolSupport.argStrOpt(args, "name"),
            ) { "Missing string argument 'module'" }
            val settingPath = requireNotNull(
                McpToolSupport.argStrOpt(args, "setting") ?: McpToolSupport.argStrOpt(args, "settingPath"),
            ) { "Missing string argument 'setting'" }
            val value = requireNotNull(args.get("value")) { "Missing argument 'value'" }
            withContext(Dispatchers.Minecraft) {
                McpClientTools.setModuleSetting(moduleName, settingPath, value)
            }
        },
    )

    private fun setSmartAutomationTool() = McpTool(
        name = "setSmartAutomation",
        description = "Read or update MeteorBounce Smart Automation switches (`master`, `allowUnsafe`, " +
            "`showActions`, `paused`, `features: {autoTool, safeWalk, fastPlace, smartTravel, ...}`).",
        inputSchema = setSmartAutomationSchema(),
        requiredScopes = setOf(McpScope.MODULES),
        handler = { args ->
            val updates = if (args.size() == 0) null else args
            withContext(Dispatchers.Minecraft) { McpClientTools.setSmartAutomation(updates) }
        },
    )

    private fun runCommandTool() = McpTool(
        name = "runCommand",
        description = "Run a client command (e.g. '.toggle Sprint') or in-world slash command (e.g. '/tp @s 0 64 0').",
        inputSchema = McpToolSupport.schema("command:string"),
        requiredScopes = setOf(McpScope.COMMANDS),
        handler = { args ->
            val raw = McpToolSupport.argStr(args, "command").trim()
            require(raw.isNotEmpty()) { "Command cannot be empty" }
            withContext(Dispatchers.Minecraft) {
                if (raw.startsWith("/")) {
                    val player = mc.player ?: error("Not in world")
                    player.connection.sendCommand(raw.substring(1))
                    mapOf("success" to true, "type" to "SERVER", "command" to raw)
                } else {
                    val prefix = CommandManager.GlobalSettings.prefix
                    val clean = if (prefix.isNotEmpty() && raw.startsWith(prefix)) {
                        raw.removePrefix(prefix)
                    } else {
                        raw.removePrefix(".")
                    }
                    CommandManager.executeFromMcp(clean)
                    mapOf("success" to true, "type" to "CLIENT", "command" to raw)
                }
            }
        },
    )

    private fun setModuleSettingSchema(): JsonObject {
        val props = JsonObject().apply {
            add("module", JsonObject().apply { addProperty("type", "string") })
            add("setting", JsonObject().apply { addProperty("type", "string") })
            add(
                "value",
                JsonObject().apply {
                    addProperty("description", "Setting value (boolean, number, string, array, or object)")
                },
            )
        }
        val required = JsonArray().apply {
            add("module")
            add("setting")
            add("value")
        }
        return JsonObject().apply {
            addProperty("type", "object")
            add("properties", props)
            add("required", required)
        }
    }

    private fun setSmartAutomationSchema(): JsonObject {
        val props = JsonObject().apply {
            add("master", JsonObject().apply { addProperty("type", "boolean") })
            add("allowUnsafe", JsonObject().apply { addProperty("type", "boolean") })
            add("showActions", JsonObject().apply { addProperty("type", "boolean") })
            add("paused", JsonObject().apply { addProperty("type", "boolean") })
            add("features", JsonObject().apply { addProperty("type", "object") })
            add("updates", JsonObject().apply { addProperty("type", "object") })
        }
        return JsonObject().apply {
            addProperty("type", "object")
            add("properties", props)
        }
    }
}

internal fun Route.mcpRoutes() {
    route("/mcp") { mcpEndpoint() }
    route("/mcp/") { mcpEndpoint() }
}

private fun Route.mcpEndpoint() {
    options {
        call.respond(HttpStatusCode.NoContent)
    }
    get {
        if (McpInteropServer.isEndpointDisabled()) {
            call.respondText(
                text = McpInteropServer.DISABLED_ERROR_JSON,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Forbidden,
            )
            return@get
        }
        call.respond(HttpStatusCode.MethodNotAllowed)
    }
    post {
        if (McpInteropServer.isEndpointDisabled()) {
            call.respondText(
                text = McpInteropServer.DISABLED_ERROR_JSON,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Forbidden,
            )
            return@post
        }
        val rawBody = call.receiveText()
        val outcome = McpInteropServer.dispatchJsonRpcPayload(rawBody)
        if (outcome.jsonBody == null) {
            call.respond(HttpStatusCode.fromValue(outcome.statusCode))
        } else {
            call.respondText(
                text = outcome.jsonBody,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.fromValue(outcome.statusCode),
            )
        }
    }
}
