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
package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.GsonBuilder
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.McpStateChangeEvent
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionDiscovery
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.integration.interop.mcp.BuildJobStatus
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAuditEntry
import net.ccbluex.liquidbounce.integration.interop.mcp.McpBlueprintBuilder
import net.ccbluex.liquidbounce.integration.interop.mcp.McpScope
import net.ccbluex.liquidbounce.integration.interop.mcp.McpTier
import java.util.Locale

internal data class McpStatusView(
    val enabledByLaunchFlag: Boolean,
    val fullAgenticLaunch: Boolean,
    val tier: String,
    val paused: Boolean,
    val sessionUnlockAll: Boolean,
    val scopes: Map<String, Boolean>,
    val defaultDenylist: List<String>,
    val allowedDenylistModules: List<String>,
    val extraBlockedModules: List<String>,
    val mcpUrl: String?,
    val mcpConfigPath: String?,
    val bridgeScriptPath: String?,
    val activeBuildJob: BuildJobStatus,
    val recentCalls: List<McpAuditEntry>,
    val clientSnippet: String,
)

internal data class McpConfigUpdateRequest(
    val tier: String? = null,
    val scopes: Map<String, Boolean?>? = null,
    val paused: Boolean? = null,
    val sessionUnlockAll: Boolean? = null,
    val allowedDenylistModules: List<String?>? = null,
    val extraBlockedModules: List<String?>? = null,
)

private const val DEFAULT_BRIDGE_SNIPPET_PATH = "~/.frankenstein/meteorbounce_mcp_bridge.py"
private val WHITESPACE_REGEX = Regex("\\s+")
private val snippetGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
private val beaconRefreshLock = Any()

internal fun buildMcpClientSnippet(scriptPath: String?): String {
    val resolvedPath = scriptPath?.takeIf { it.isNotBlank() }
        ?: BridgeSessionDiscovery.defaultBridgeScriptFile()?.absolutePath
        ?: DEFAULT_BRIDGE_SNIPPET_PATH
    val payload = linkedMapOf(
        "mcpServers" to linkedMapOf(
            "meteorbounce" to linkedMapOf(
                "command" to "python3",
                "args" to listOf(resolvedPath),
            ),
        ),
    )
    return snippetGson.toJson(payload)
}

internal fun buildMcpStatusView(): McpStatusView {
    val snap = McpAccessPolicy.snapshot()
    val active = snap.enabledByLaunchFlag && !SelfDestruct.isDestructed
    if (!active) {
        return McpControlHelper.disabledStatusView(snap)
    }
    val scriptPath = BridgeSessionDiscovery.defaultBridgeScriptFile()?.absolutePath
    return McpStatusView(
        enabledByLaunchFlag = true,
        fullAgenticLaunch = snap.fullAgenticLaunch,
        tier = snap.tier.name,
        paused = snap.paused,
        sessionUnlockAll = snap.sessionUnlockAll,
        scopes = McpScope.entries.associate { it.name to (snap.scopes[it] == true) },
        defaultDenylist = snap.defaultDenylist,
        allowedDenylistModules = snap.allowedDenylistModules,
        extraBlockedModules = snap.extraBlockedModules,
        mcpUrl = if (ClientInteropServer.isSkipping) null else "${ClientInteropServer.url}/mcp",
        mcpConfigPath = BridgeSessionDiscovery.defaultMcpConfigFile()?.absolutePath,
        bridgeScriptPath = scriptPath,
        activeBuildJob = McpBlueprintBuilder.status(),
        recentCalls = snap.recentCalls,
        clientSnippet = buildMcpClientSnippet(scriptPath),
    )
}

internal fun parseEditableMcpTier(raw: String): McpTier {
    val normalized = raw.trim().uppercase(Locale.ROOT)
    return McpTier.entries.firstOrNull { it != McpTier.DISABLED && it.name == normalized }
        ?: throw IllegalArgumentException(
            "Unknown or disallowed MCP tier '$raw'. Expected: observe, survival, assisted, full",
        )
}

internal fun parseMcpScopeName(raw: String): McpScope {
    val compact = raw.trim().replace("_", "").replace("-", "").replace(" ", "").uppercase(Locale.ROOT)
    return McpScope.entries.firstOrNull {
        it.name.replace("_", "").equals(compact, ignoreCase = true)
    } ?: throw IllegalArgumentException(
        "Unknown MCP scope '$raw'. Valid scopes: ${McpScope.entries.joinToString(", ") { it.name }}",
    )
}

internal fun applyMcpConfigUpdate(request: McpConfigUpdateRequest): McpStatusView {
    McpControlHelper.ensureEnabled()

    val parsedTier = request.tier?.let(::parseEditableMcpTier)
    val parsedScopes = request.scopes?.map { (rawScope, enabled) ->
        val flag = enabled ?: throw IllegalArgumentException("Scope '$rawScope' value must be a boolean")
        parseMcpScopeName(rawScope) to flag
    }
    val targetAllowed = McpControlHelper.sanitizeModuleList(request.allowedDenylistModules)
    val targetBlocked = McpControlHelper.sanitizeModuleList(request.extraBlockedModules)
    val navWasEnabled = McpAccessPolicy.snapshot().scopes[McpScope.NAVIGATION] == true

    McpAccessPolicy.coalesceNotifications {
        if (request.sessionUnlockAll == false && McpAccessPolicy.sessionUnlockAll) {
            McpAccessPolicy.restoreSafeDefaults()
        }
        parsedTier?.let(McpAccessPolicy::setTier)
        parsedScopes?.forEach { (scope, enabled) -> McpAccessPolicy.setScope(scope, enabled) }
        if (targetAllowed != null) {
            McpControlHelper.syncModuleOverrides(
                current = McpAccessPolicy.snapshot().allowedDenylistModules,
                desired = targetAllowed,
                setter = McpAccessPolicy::allowDenylistModule,
            )
        }
        if (targetBlocked != null) {
            McpControlHelper.syncModuleOverrides(
                current = McpAccessPolicy.snapshot().extraBlockedModules,
                desired = targetBlocked,
                setter = McpAccessPolicy::setExtraBlockedModule,
            )
        }
        if (request.sessionUnlockAll == true) {
            McpAccessPolicy.enableSessionUnlockAll()
        }
        if (navWasEnabled && McpAccessPolicy.snapshot().scopes[McpScope.NAVIGATION] != true) {
            McpBlueprintBuilder.stopActiveNavigation()
        }
        request.paused?.let { paused ->
            McpAccessPolicy.setPaused(paused)
            if (paused) {
                McpBlueprintBuilder.emergencyStop()
            }
        }
    }

    return buildMcpStatusView()
}

internal fun unlockAllMcpSession(): McpStatusView {
    McpControlHelper.ensureEnabled()
    McpAccessPolicy.enableSessionUnlockAll()
    return buildMcpStatusView()
}

internal fun killMcpSession(): McpStatusView {
    McpControlHelper.ensureEnabled()
    McpAccessPolicy.coalesceNotifications {
        McpAccessPolicy.restoreSafeDefaults()
        McpAccessPolicy.setPaused(true)
        McpBlueprintBuilder.emergencyStop()
    }
    return buildMcpStatusView()
}

internal fun pauseMcpSession(): McpStatusView {
    McpControlHelper.ensureEnabled()
    McpAccessPolicy.coalesceNotifications {
        McpAccessPolicy.setPaused(true)
        McpBlueprintBuilder.emergencyStop()
    }
    return buildMcpStatusView()
}

internal fun resumeMcpSession(): McpStatusView {
    McpControlHelper.ensureEnabled()
    McpAccessPolicy.setPaused(false)
    return buildMcpStatusView()
}

internal fun installMcpPolicyChangeListener() {
    McpAccessPolicy.onStateChanged = {
        synchronized(beaconRefreshLock) {
            BridgeSessionDiscovery.refreshMcpSessionMetadata()
        }
        EventManager.callEvent(McpStateChangeEvent(buildMcpStatusView()))
    }
}

internal fun Route.mcpControlRoutes() = route("/mcp") {
    get("/status") {
        call.respond(buildMcpStatusView())
    }

    put("/config") {
        val body = McpControlHelper.receiveOrBadRequest<McpConfigUpdateRequest>(call, "Invalid MCP config request body")
        val updated = try {
            applyMcpConfigUpdate(body)
        } catch (e: IllegalStateException) {
            call.forbidden(e.message ?: "MCP is disabled")
        } catch (e: IllegalArgumentException) {
            call.badRequest(e.message ?: "Invalid MCP config update")
        }
        call.respond(updated)
    }

    post("/unlock-all") {
        val updated = try {
            unlockAllMcpSession()
        } catch (e: IllegalStateException) {
            call.forbidden(e.message ?: "MCP is disabled")
        }
        call.respond(updated)
    }

    post("/kill") {
        val updated = try {
            killMcpSession()
        } catch (e: IllegalStateException) {
            call.forbidden(e.message ?: "MCP is disabled")
        }
        call.respond(updated)
    }

    post("/resume") {
        val updated = try {
            resumeMcpSession()
        } catch (e: IllegalStateException) {
            call.forbidden(e.message ?: "MCP is disabled")
        }
        call.respond(updated)
    }
}

private object McpControlHelper {

    fun disabledStatusView(snap: net.ccbluex.liquidbounce.integration.interop.mcp.McpPolicySnapshot): McpStatusView =
        McpStatusView(
            enabledByLaunchFlag = false,
            fullAgenticLaunch = false,
            tier = McpTier.DISABLED.name,
            paused = false,
            sessionUnlockAll = false,
            scopes = McpScope.entries.associate { it.name to false },
            defaultDenylist = snap.defaultDenylist,
            allowedDenylistModules = emptyList(),
            extraBlockedModules = emptyList(),
            mcpUrl = null,
            mcpConfigPath = null,
            bridgeScriptPath = null,
            activeBuildJob = McpBlueprintBuilder.status(),
            recentCalls = emptyList(),
            clientSnippet = buildMcpClientSnippet(null),
        )

    fun ensureEnabled() {
        check(!SelfDestruct.isDestructed && McpAccessPolicy.enabledByLaunchFlag) {
            "MCP is disabled. Launch with -Dmeteorbounce.mcp=observe|survival|assisted|full to enable."
        }
    }

    fun sanitizeModuleList(rawList: List<String?>?): List<String>? {
        if (rawList == null) return null
        return rawList.mapNotNull { entry ->
            entry?.trim()?.takeIf(String::isNotEmpty)
        }
    }

    fun syncModuleOverrides(
        current: List<String>,
        desired: List<String>,
        setter: (String, Boolean) -> Unit,
    ) {
        val desiredKeys = desired.mapTo(HashSet()) { normalizeKey(it) }
        val currentKeys = current.mapTo(HashSet()) { normalizeKey(it) }
        for (existing in current) {
            if (normalizeKey(existing) !in desiredKeys) {
                setter(existing, false)
            }
        }
        for (target in desired) {
            if (normalizeKey(target) !in currentKeys) {
                setter(target, true)
            }
        }
    }

    suspend inline fun <reified T : Any> receiveOrBadRequest(call: ApplicationCall, reason: String): T =
        try {
            call.receive<T>()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            call.badRequest(reason)
        }

    private fun normalizeKey(raw: String): String =
        raw.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)
}
