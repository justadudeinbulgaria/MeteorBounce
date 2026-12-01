/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.notFound
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private data class MultiDeployRequest(val family: String, val enabled: Boolean)
private data class SyncOptionsRequest(
    val family: String,
    val enabled: Boolean? = null,
    val triggerNow: Boolean? = null,
    val sourceModule: String? = null
)
private data class FamilyActionRequest(val family: String)

// GET /api/v1/client/interconnect/families
private fun Route.getFamilies() = get("/families") {
    val families = InterconnectManager.getAllFamilies()
    val arr = JsonArray()
    for (f in families) {
        arr.add(f.toJsonObject())
    }
    call.respond(arr)
}

// GET /api/v1/client/interconnect/family?module=KillAura OR ?id=killaura
private fun Route.getFamily() = get("/family") {
    val moduleParam = call.queryParameters["module"]
    val idParam = call.queryParameters["id"]

    val query = moduleParam ?: idParam ?: call.badRequest("Must specify either 'module' or 'id' parameter")
    val family = InterconnectManager.getFamilyByModule(query) ?: InterconnectManager.getFamily(query)

    if (family != null) {
        call.respond(family.toJsonObject())
    } else {
        call.notFound(moduleParam ?: idParam ?: "", "No interconnect family found")
    }
}

// POST /api/v1/client/interconnect/multi-deploy
private fun Route.postMultiDeploy() = post("/multi-deploy") {
    val req = call.receive<MultiDeployRequest>()
    val success = InterconnectManager.setMultiDeploy(req.family, req.enabled)
    if (!success) {
        call.notFound(req.family, "Family not found")
    }

    val fam = InterconnectManager.getFamily(req.family)
    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("family", req.family)
        addProperty("multiDeploy", fam?.multiDeploy ?: req.enabled)
    })
}

// POST /api/v1/client/interconnect/sync-options
private fun Route.postSyncOptions() = post("/sync-options") {
    val req = call.receive<SyncOptionsRequest>()
    val fam = InterconnectManager.getFamily(req.family) ?: call.notFound(req.family, "Family not found")

    if (req.enabled != null) {
        InterconnectManager.setSyncOptions(req.family, req.enabled)
    }

    var synced = 0
    if (req.triggerNow == true || req.enabled == true) {
        withContext(Dispatchers.Minecraft) {
            synced = InterconnectManager.syncFamilySettings(req.family, req.sourceModule)
        }
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("family", req.family)
        addProperty("syncOptions", fam.syncOptions)
        addProperty("syncedValues", synced)
    })
}

// POST /api/v1/client/interconnect/deploy-together
private fun Route.postDeployTogether() = post("/deploy-together") {
    val req = call.receive<FamilyActionRequest>()
    val fam = InterconnectManager.getFamily(req.family) ?: call.notFound(req.family, "Family not found")

    val deployed = withContext(Dispatchers.Minecraft) {
        InterconnectManager.deployTogether(req.family)
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("family", req.family)
        addProperty("multiDeploy", fam.multiDeploy)
        val arr = JsonArray()
        for (m in deployed) arr.add(m)
        add("deployedModules", arr)
    })
}

// POST /api/v1/client/interconnect/disarm
private fun Route.postDisarm() = post("/disarm") {
    val req = call.receive<FamilyActionRequest>()
    val disabled = withContext(Dispatchers.Minecraft) {
        InterconnectManager.disarmFamily(req.family)
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("family", req.family)
        val arr = JsonArray()
        for (m in disabled) arr.add(m)
        add("disarmedModules", arr)
    })
}

internal fun Route.interconnectRoutes() = route("/interconnect") {
    getFamilies()
    getFamily()
    postMultiDeploy()
    postSyncOptions()
    postDeployTogether()
    postDisarm()
}
