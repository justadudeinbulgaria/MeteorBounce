/*
 * This file is part of MeteorBounce / Frankenstein.
 * Cross-Engine Server Preset System coordinating LiquidBounce, Meteor, and Wurst.
 */
package net.ccbluex.liquidbounce.frankenstein.preset

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.frankenstein.hotpoint.NativeHotpointEngine
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import java.io.File

object PresetManager {

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val presetDir = File("frankenstein/presets").apply { mkdirs() }

    /** Preset names become file names; reject anything that could escape [presetDir]. */
    private val validPresetName = Regex("[A-Za-z0-9_-]{1,32}")

    var activePresetName: String? = null
        private set

    data class ServerPreset(
        val name: String,
        val description: String,
        val modulesToEnable: List<String>,
        val modulesToDisable: List<String>,
        val multiDeployFamilies: List<String>,
        val humanRotations: Boolean = true,
        val rotationJitter: Float = 0.05f
    )

    private val builtInPresets = linkedMapOf<String, ServerPreset>()

    /** Built-in presets in display order. */
    val builtIns: Collection<ServerPreset> get() = builtInPresets.values

    /** Earlier names of renamed presets, so saved selections and old commands keep working. */
    private val legacyNames = mapOf(
        "GRIM_AC_STRICT" to "SMOOTH_STRICT",
        "VULCAN_COMBAT" to "LIGHT_COMBAT"
    )

    init {
        registerBuiltInPresets()
    }

    private fun registerBuiltInPresets() {
        builtInPresets["2B2T_ANARCHY"] = ServerPreset(
            name = "2B2T_ANARCHY",
            description = "For anarchy servers: runs LiquidBounce and Meteor KillAura together and enables " +
                "AutoTotem, FastLatency, Blocker, ThunderCrystal and Scaffold. Rotation smoothing off.",
            modulesToEnable = listOf(
                "KillAura",
                "KillAura - Meteor",
                "AutoTotem",
                "FastLatency",
                "Blocker",
                "ThunderCrystal",
                "Scaffold"
            ),
            modulesToDisable = listOf("AimAssist", "GhostKillAura"),
            multiDeployFamilies = listOf("killaura", "autototem"),
            humanRotations = false,
            rotationJitter = 0.0f
        )

        builtInPresets["SMOOTH_STRICT"] = ServerPreset(
            name = "SMOOTH_STRICT",
            description = "Only KillAura, Velocity and FastBreak, one engine per module, with smoothed " +
                "rotations and light jitter; disables Fly and Blocker. Meant for servers with strict " +
                "anticheats, but it does not prevent flags.",
            modulesToEnable = listOf(
                "KillAura",
                "Velocity",
                "FastBreak"
            ),
            modulesToDisable = listOf("Fly", "Flight - Meteor", "Flight - Wurst", "Blocker"),
            multiDeployFamilies = emptyList(),
            humanRotations = true,
            rotationJitter = 0.03f
        )

        builtInPresets["LIGHT_COMBAT"] = ServerPreset(
            name = "LIGHT_COMBAT",
            description = "KillAura and NoFall with smoothed rotations and a little more jitter; " +
                "disables Fly and Speed.",
            modulesToEnable = listOf(
                "KillAura",
                "NoFall"
            ),
            modulesToDisable = listOf("Fly", "Speed"),
            multiDeployFamilies = emptyList(),
            humanRotations = true,
            rotationJitter = 0.05f
        )

        builtInPresets["PRACTICE_LEGIT"] = ServerPreset(
            name = "PRACTICE_LEGIT",
            description = "AimAssist and FastPlace instead of KillAura, with smoothed rotations and the " +
                "most jitter; disables Fly and Scaffold.",
            modulesToEnable = listOf(
                "AimAssist",
                "FastPlace"
            ),
            modulesToDisable = listOf("KillAura", "KillAura - Meteor", "Killaura - Wurst", "Fly", "Scaffold"),
            multiDeployFamilies = emptyList(),
            humanRotations = true,
            rotationJitter = 0.08f
        )

        builtInPresets["HIGH_PERFORMANCE"] = ServerPreset(
            name = "HIGH_PERFORMANCE",
            description = "Turns on the native graphics optimizer with particle culling and cached " +
                "bounding boxes and switches Baritone to its High load profile; leaves modules as they are.",
            modulesToEnable = emptyList(),
            modulesToDisable = emptyList(),
            multiDeployFamilies = emptyList(),
            humanRotations = true,
            rotationJitter = 0.04f
        )
    }

    fun getAvailablePresets(): List<String> {
        val list = builtInPresets.keys.toMutableList()
        val customFiles = presetDir.listFiles { f -> f.extension == "json" } ?: emptyArray()
        for (f in customFiles) {
            val name = f.nameWithoutExtension.uppercase()
            if (!list.contains(name)) list.add(name)
        }
        return list
    }

    fun applyPreset(name: String): Boolean {
        val upperName = name.uppercase().let { legacyNames[it] ?: it }

        // 1. Built-in preset
        val preset = builtInPresets[upperName]
        if (preset != null) {
            applyPresetInternal(preset)
            activePresetName = upperName
            logger.info("[Frankenstein] Applied server preset: {}", upperName)
            return true
        }

        // 2. Custom JSON preset
        if (!validPresetName.matches(name)) return false
        val file = presetDir.listFiles { f -> f.extension == "json" }
            ?.firstOrNull { it.nameWithoutExtension.equals(name, ignoreCase = true) }
            ?: File(presetDir, "$name.json")
        if (file.exists()) {
            return try {
                val json = JsonParser.parseString(file.readText()).asJsonObject
                val enableList = json.getAsJsonArray("modulesToEnable")?.map { it.asString } ?: emptyList()
                val disableList = json.getAsJsonArray("modulesToDisable")?.map { it.asString } ?: emptyList()
                val multiDeployList = json.getAsJsonArray("multiDeployFamilies")?.map { it.asString } ?: emptyList()
                val humanRot = json.get("humanRotations")?.asBoolean ?: true
                val jitter = json.get("rotationJitter")?.asFloat ?: 0.05f

                val customPreset = ServerPreset(
                    name = name,
                    description = "Custom User Preset",
                    modulesToEnable = enableList,
                    modulesToDisable = disableList,
                    multiDeployFamilies = multiDeployList,
                    humanRotations = humanRot,
                    rotationJitter = jitter
                )
                applyPresetInternal(customPreset)
                activePresetName = upperName
                logger.info("[Frankenstein] Applied custom preset: {}", name)
                true
            } catch (t: Throwable) {
                logger.error("[Frankenstein] Failed applying custom preset {}: {}", name, t.message)
                false
            }
        }

        return false
    }

    private fun applyPresetInternal(preset: ServerPreset) {
        // Multi-Deploy configuration
        for (family in InterconnectManager.getAllFamilies()) {
            family.multiDeploy = preset.multiDeployFamilies.any { it.equals(family.id, ignoreCase = true) }
        }

        // Rotation & anticheat smoothing
        UniversalRotationBridge.humanSmoothingEnabled = preset.humanRotations
        UniversalRotationBridge.jitterAmount = preset.rotationJitter

        // Module states
        for (modName in preset.modulesToDisable) {
            ModuleManager[modName]?.enabled = false
        }
        for (modName in preset.modulesToEnable) {
            ModuleManager[modName]?.enabled = true
        }

        // High performance optimizations
        if (preset.name == "HIGH_PERFORMANCE") {
            // Through the module, so the ClickGUI shows the change and it is saved
            ModulePerformance.nativeOptimizer = true
            ModulePerformance.bboxCache = true
            NativeGraphicsOptimizer.particleCulling = true
            ModuleBaritone.loadProfile = ModuleBaritone.LoadProfile.HIGH_LOAD
        }
    }

    fun saveCurrentAsPreset(name: String): Boolean {
        if (!validPresetName.matches(name)) {
            logger.warn("[Frankenstein] Invalid preset name '{}': use 1-32 letters, digits, '_' or '-'", name)
            return false
        }
        return try {
            val enabledMods = ModuleManager.filter { it.enabled }.map { it.name }
            val disabledMods = ModuleManager.filter { !it.enabled }.map { it.name }
            val multiFamilies = InterconnectManager.getAllFamilies().filter { it.multiDeploy }.map { it.id }

            val obj = JsonObject()
            obj.addProperty("name", name)
            obj.addProperty("humanRotations", UniversalRotationBridge.humanSmoothingEnabled)
            obj.addProperty("rotationJitter", UniversalRotationBridge.jitterAmount)

            val enableArray = com.google.gson.JsonArray()
            enabledMods.forEach { modName ->
                enableArray.add(com.google.gson.JsonPrimitive(modName))
            }
            obj.add("modulesToEnable", enableArray)

            val disableArray = com.google.gson.JsonArray()
            disabledMods.forEach { modName ->
                disableArray.add(com.google.gson.JsonPrimitive(modName))
            }
            obj.add("modulesToDisable", disableArray)

            val multiArray = com.google.gson.JsonArray()
            multiFamilies.forEach { famId ->
                multiArray.add(com.google.gson.JsonPrimitive(famId))
            }
            obj.add("multiDeployFamilies", multiArray)

            val file = File(presetDir, "$name.json")
            file.writeText(gson.toJson(obj))
            logger.info("[Frankenstein] Saved current configuration as preset: {}", file.absolutePath)
            true
        } catch (t: Throwable) {
            logger.error("[Frankenstein] Failed saving preset {}: {}", name, t.message)
            false
        }
    }
}
