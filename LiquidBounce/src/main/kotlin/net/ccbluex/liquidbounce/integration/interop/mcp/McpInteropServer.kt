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
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.view
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.TungstenThrottleRequest
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.applyTungstenThrottleRequest
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.buildTungstenStatusView
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import kotlin.math.hypot
import kotlin.math.sqrt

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
@Suppress("TooManyFunctions")
internal object McpInteropServer {

    const val PROTOCOL_VERSION = "2024-11-05"
    private const val SERVER_NAME = "frankenstein-tungsten"
    private const val SERVER_VERSION = "1.0.0"

    private const val RPC_PARSE_ERROR = -32700
    private const val RPC_INVALID_REQUEST = -32600
    private const val RPC_METHOD_NOT_FOUND = -32601
    private const val RPC_INVALID_PARAMS = -32602
    private const val RPC_INTERNAL_ERROR = -32603

    private val gson = Gson()

    private class McpTool(
        val name: String,
        val description: String,
        val inputSchema: JsonObject,
        val handler: suspend (JsonObject) -> Any?,
    )

    private val tools: List<McpTool> = buildToolCatalog()

    suspend fun dispatchJsonRpcPayload(
        rawBody: String,
        toolOverride: (suspend (String, JsonObject) -> Any?)? = null,
    ): McpHttpOutcome {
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
            addProperty("version", SERVER_VERSION)
        }
        return JsonObject().apply {
            addProperty("protocolVersion", PROTOCOL_VERSION)
            add("capabilities", caps)
            add("serverInfo", info)
            addProperty(
                "instructions",
                "Direct live bridge into Frankenstein / Tungsten 1.21.11. " +
                    "Loop: getGameState / getTungstenStatus (perceive) -> gotoXYZ / smartGoto (act) " +
                    "-> pathStatus (poll until arrived).",
            )
        }
    }

    private fun buildToolsListResult(): JsonObject {
        val arr = JsonArray()
        for (tool in tools) {
            arr.add(
                JsonObject().apply {
                    addProperty("name", tool.name)
                    addProperty("description", tool.description)
                    add("inputSchema", tool.inputSchema)
                },
            )
        }
        return JsonObject().apply {
            add("tools", arr)
        }
    }

    private suspend fun handleToolCall(
        params: JsonObject,
        toolOverride: (suspend (String, JsonObject) -> Any?)?,
    ): JsonObject {
        val name = params.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing tool 'name'")
        val args = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val tool = tools.firstOrNull { it.name == name }
            ?: return buildToolContent("Unknown tool: $name", isError = true)

        return try {
            val payload = if (toolOverride != null) {
                toolOverride(name, args)
            } else {
                tool.handler(args)
            }
            val serialized = if (payload is String) payload else gson.toJson(payload)
            buildToolContent(serialized, isError = false)
        } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
            buildToolContent("Tool error: ${err.message ?: err.javaClass.simpleName}", isError = true)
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

    // ---- Tool Schema & Argument Helpers (ported from unionclef McpServer.java:500-539) ----

    private fun schema(vararg specs: String): JsonObject {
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

    private fun argInt(args: JsonObject, key: String): Int =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asInt
            ?: throw IllegalArgumentException("Missing integer argument '$key'")

    private fun argIntOpt(args: JsonObject, key: String): Int? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asInt

    private fun argBoolOpt(args: JsonObject, key: String): Boolean? =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean

    private fun argStr(args: JsonObject, key: String): String =
        args.get(key)?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing string argument '$key'")

    // ---- Curated Tool Catalog ----

    @Suppress("LongMethod")
    private fun buildToolCatalog(): List<McpTool> = listOf(
        McpTool(
            name = "getGameState",
            description = "Live world & player perception: position, velocity, yaw/pitch, health, food, " +
                "onGround/swimming/fallFlying, held item, nearby players, FPS/TPS, open screen, and active engine.",
            inputSchema = schema(),
            handler = { withContext(Dispatchers.Minecraft) { readLiveGameState() } },
        ),
        McpTool(
            name = "getTungstenStatus",
            description = "Detailed Tungsten physics + Metal 4 / C++20 SIMD MPPI telemetry, active slabs, " +
                "rollouts/s, simulated ticks/s, predicted drift, Compute Boost render-throttle state, and a " +
                "`scene` object (always-on world mirror: colliders, fluid cells, projectiles, explosives, " +
                "tracked players, mirrored chunks, upload µs).",
            inputSchema = schema(),
            handler = { withContext(Dispatchers.Minecraft) { buildTungstenStatusView() } },
        ),
        McpTool(
            name = "getBlockAt",
            description = "Read the actual block at world coordinates (x, y, z): registry id, display name, " +
                "isAir, isLiquid, hardness, and cached Tungsten voxel archetype id.",
            inputSchema = schema("x:int", "y:int", "z:int"),
            handler = { args ->
                val x = argInt(args, "x")
                val y = argInt(args, "y")
                val z = argInt(args, "z")
                withContext(Dispatchers.Minecraft) { readBlockAt(x, y, z) }
            },
        ),
        McpTool(
            name = "getSurfaceMap",
            description = "Top-down surface map around the player within radius (1..6): highest non-air " +
                "surface dy relative to player feet and block id per (dx, dz) column.",
            inputSchema = schema("radius:int?"),
            handler = { args ->
                val radius = (argIntOpt(args, "radius") ?: 4).coerceIn(1, 6)
                withContext(Dispatchers.Minecraft) { readSurfaceMap(radius) }
            },
        ),
        McpTool(
            name = "gotoXYZ",
            description = "Navigate to block coordinates (x, y, z) via Tungsten physics + Baritone macro planner. " +
                "Fire-and-poll: call pathStatus afterwards until arrived=true.",
            inputSchema = schema("x:int", "y:int", "z:int"),
            handler = { args ->
                val x = argInt(args, "x")
                val y = argInt(args, "y")
                val z = argInt(args, "z")
                withContext(Dispatchers.Minecraft) {
                    if (!ModuleBaritone.enabled) ModuleBaritone.enabled = true
                    val started = BaritoneService.goto(
                        BaritoneGoal.Block(x, y, z),
                        owner = "mcp",
                        allowSmartUpgrade = false,
                    )
                    mapOf("started" to started, "goal" to mapOf("x" to x, "y" to y, "z" to z))
                }
            },
        ),
        McpTool(
            name = "smartGoto",
            description = "Multi-modal SmartTravel to (x, y, z): automatically coordinates ElytraPilot, " +
                "BoatPilot, and TungstenEngine final-mile physics execution.",
            inputSchema = schema("x:int", "y:int", "z:int"),
            handler = { args ->
                val x = argInt(args, "x")
                val y = argInt(args, "y")
                val z = argInt(args, "z")
                withContext(Dispatchers.Minecraft) {
                    if (!ModuleBaritone.enabled) ModuleBaritone.enabled = true
                    val started = BaritoneService.smartTravel(BaritoneGoal.Block(x, y, z), owner = "mcp")
                    mapOf("started" to started, "goal" to mapOf("x" to x, "y" to y, "z" to z))
                }
            },
        ),
        McpTool(
            name = "pathStatus",
            description = "Poll current navigation progress: active, activeMode, player position, goal, " +
                "distanceToGoal, arrived (< 0.85m horizontal & < 1.25m vertical), waypoints, and MPPI drift.",
            inputSchema = schema(),
            handler = { withContext(Dispatchers.Minecraft) { readPathStatus() } },
        ),
        McpTool(
            name = "stopPathing",
            description = "Immediately stop all active pathfinding and physics pilots (Tungsten, Baritone, " +
                "SmartTravel, BoatPilot, and ElytraPilot).",
            inputSchema = schema(),
            handler = {
                withContext(Dispatchers.Minecraft) {
                    BaritoneService.stop(owner = "mcp")
                    TungstenEngine.stopStandalone()
                    mapOf("stopped" to true, "active" to TungstenEngine.isActive)
                }
            },
        ),
        McpTool(
            name = "setRenderThrottle",
            description = "Configure Compute Boost visual throttling and Tungsten toggles live (`enabled`, " +
                "`boostFpsCap`, `parkour`, `idleProjectileDodge`).",
            inputSchema = schema(
                "enabled:bool?",
                "boostFpsCap:int?",
                "parkour:bool?",
                "idleProjectileDodge:bool?",
            ),
            handler = { args ->
                val req = TungstenThrottleRequest(
                    enabled = argBoolOpt(args, "enabled"),
                    boostFpsCap = argIntOpt(args, "boostFpsCap"),
                    idleProjectileDodge = argBoolOpt(args, "idleProjectileDodge"),
                    parkour = argBoolOpt(args, "parkour"),
                )
                withContext(Dispatchers.Minecraft) { applyTungstenThrottleRequest(req) }
            },
        ),
        McpTool(
            name = "executeBaritone",
            description = "Execute any `.baritone` / `.b` subcommand directly (e.g. 'mine diamond_ore', " +
                "'tungsten', 'boat 100 200', 'elytra 500 -300').",
            inputSchema = schema("command:string"),
            handler = { args ->
                val cmd = argStr(args, "command").trim()
                    .removePrefix(".").removePrefix("baritone ").removePrefix("b ")
                require(cmd.isNotEmpty()) { "Baritone command cannot be empty" }
                withContext(Dispatchers.Minecraft) {
                    CommandBaritone.ownerOverride.set("screen")
                    try {
                        CommandManager.execute("baritone $cmd")
                        mapOf("success" to true, "status" to BaritoneService.status.view())
                    } finally {
                        CommandBaritone.ownerOverride.remove()
                    }
                }
            },
        ),
        McpTool(
            name = "runCommand",
            description = "Run a client command (e.g. '.toggle Sprint') or in-world slash command (e.g. '/tp @s 0 64 0').",
            inputSchema = schema("command:string"),
            handler = { args ->
                val raw = argStr(args, "command").trim()
                require(raw.isNotEmpty()) { "Command cannot be empty" }
                withContext(Dispatchers.Minecraft) {
                    if (raw.startsWith("/")) {
                        val player = mc.player ?: error("Not in world")
                        player.connection.sendCommand(raw.substring(1))
                        mapOf("success" to true, "type" to "SERVER", "command" to raw)
                    } else {
                        val clean = raw.removePrefix(".")
                        CommandManager.execute(clean)
                        mapOf("success" to true, "type" to "CLIENT", "command" to raw)
                    }
                }
            },
        ),
        McpTool(
            name = "toggleModule",
            description = "Enable, disable, or toggle any module by name across LiquidBounce, Meteor, and Wurst.",
            inputSchema = schema("name:string", "enabled:bool?"),
            handler = { args ->
                val name = argStr(args, "name")
                val desired = argBoolOpt(args, "enabled")
                withContext(Dispatchers.Minecraft) {
                    val mod = ModuleManager.firstOrNull { it.name.equals(name, ignoreCase = true) }
                        ?: error("Module not found: $name")
                    mod.enabled = desired ?: !mod.enabled
                    mapOf("name" to mod.name, "enabled" to mod.enabled)
                }
            },
        ),
    )

    private fun readLiveGameState(): Map<String, Any?> {
        val level = mc.level
        val player = mc.player
        val screen = mc.gui.screen()
        val screenName = screen?.let { CustomScreenType.recognize(it)?.routeName ?: it::class.simpleName }

        val selfMap = player?.let { p ->
            mapOf(
                "x" to p.x,
                "y" to p.y,
                "z" to p.z,
                "vx" to p.deltaMovement.x,
                "vy" to p.deltaMovement.y,
                "vz" to p.deltaMovement.z,
                "yaw" to p.yRot,
                "pitch" to p.xRot,
                "health" to p.health,
                "maxHealth" to p.maxHealth,
                "food" to p.foodData.foodLevel,
                "onGround" to p.onGround(),
                "swimming" to p.isSwimming,
                "inWater" to p.isInWater,
                "fallFlying" to p.isFallFlying,
                "sprinting" to p.isSprinting,
                "heldItem" to BuiltInRegistries.ITEM.getKey(p.mainHandItem.item).toString(),
                "heldCount" to p.mainHandItem.count,
            )
        }

        val nearbyPlayers = if (level != null && player != null) {
            level.players()
                .filter { it !== player }
                .map { other ->
                    val dist = sqrt(other.distanceToSqr(player))
                    mapOf(
                        "name" to other.gameProfile.name,
                        "x" to other.x,
                        "y" to other.y,
                        "z" to other.z,
                        "distance" to dist,
                        "health" to other.health,
                    )
                }
                .sortedBy { it["distance"] as Double }
                .take(16)
        } else {
            emptyList()
        }

        return mapOf(
            "inGame" to inGame,
            "isPaused" to mc.isPaused,
            "screen" to screenName,
            "fps" to mc.fps,
            "tps" to ServerObserver.tps,
            "dimension" to level?.dimension()?.identifier()?.toString(),
            "self" to selfMap,
            "nearbyPlayers" to nearbyPlayers,
            "activeEngine" to TungstenEngine.activeModeLabel(),
            "automationActive" to TungstenEngine.isActive,
        )
    }

    private fun readBlockAt(x: Int, y: Int, z: Int): Map<String, Any?> {
        val level = mc.level ?: error("Not in world")
        val pos = BlockPos(x, y, z)
        val state = level.getBlockState(pos)
        val block = state.block
        val archId = TungstenWorldSync.archetypes.archetypeIdOf(state)
        return mapOf(
            "x" to x,
            "y" to y,
            "z" to z,
            "id" to BuiltInRegistries.BLOCK.getKey(block).toString(),
            "name" to block.name.string,
            "isAir" to state.isAir,
            "isLiquid" to !state.fluidState.isEmpty,
            "hardness" to state.getDestroySpeed(level, pos),
            "tungstenArchetypeId" to archId,
        )
    }

    private fun readSurfaceMap(radius: Int): Map<String, Any?> {
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val px = player.blockX
        val py = player.blockY
        val pz = player.blockZ
        val columns = ArrayList<Map<String, Any?>>((radius * 2 + 1) * (radius * 2 + 1))
        for (dz in -radius..radius) {
            for (dx in -radius..radius) {
                var topDy: Int? = null
                var topBlock = "minecraft:air"
                for (dy in 6 downTo -8) {
                    val pos = BlockPos(px + dx, py + dy, pz + dz)
                    val state = level.getBlockState(pos)
                    if (!state.isAir) {
                        topDy = dy
                        topBlock = BuiltInRegistries.BLOCK.getKey(state.block).toString()
                        break
                    }
                }
                columns.add(
                    mapOf(
                        "dx" to dx,
                        "dz" to dz,
                        "dy" to topDy,
                        "block" to topBlock,
                    ),
                )
            }
        }
        return mapOf(
            "origin" to mapOf("x" to px, "y" to py, "z" to pz),
            "radius" to radius,
            "columns" to columns,
        )
    }

    private fun readPathStatus(): Map<String, Any?> {
        val player = mc.player
        val status = BaritoneService.status
        val target = TungstenEngine.activeTarget ?: TungstenEngine.standaloneTarget
        val goalPos = target?.let { BlockPos(it.x, it.y, it.z) } ?: status.goal
        val horizDist = if (player != null && goalPos != null) {
            hypot(goalPos.x + 0.5 - player.x, goalPos.z + 0.5 - player.z)
        } else {
            null
        }
        val vertDist = if (player != null && goalPos != null) {
            kotlin.math.abs(goalPos.y.toDouble() - player.y)
        } else {
            null
        }
        val busy = TungstenEngine.isActive || status.process != BaritoneProcess.IDLE
        val arrived = !busy && horizDist != null && vertDist != null && horizDist <= 0.85 && vertDist <= 1.25
        return mapOf(
            "busy" to busy,
            "activeMode" to TungstenEngine.activeModeLabel(),
            "baritoneProcess" to status.process.name,
            "pos" to player?.let { mapOf("x" to it.x, "y" to it.y, "z" to it.z) },
            "goal" to goalPos?.let { mapOf("x" to it.x, "y" to it.y, "z" to it.z) },
            "distanceHorizontal" to horizDist,
            "distanceVertical" to vertDist,
            "arrived" to arrived,
            "waypoints" to (TungstenEngine.currentPlan?.waypoints?.size ?: 0),
            "predictedDriftCm" to (TungstenEngine.lastMppiDecision?.predictedDriftCm ?: 0f),
            "boatActive" to BoatPilot.active,
            "elytraActive" to ElytraPilot.active,
        )
    }
}

internal fun Route.mcpRoutes() = route("/mcp") {
    options {
        call.respond(HttpStatusCode.NoContent)
    }
    get {
        call.respond(HttpStatusCode.MethodNotAllowed)
    }
    post {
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
