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
package net.ccbluex.liquidbounce.config

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.gson.util.parseTree
import net.ccbluex.liquidbounce.config.types.Config
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.client.clientLogger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.io.createZipArchive
import net.ccbluex.liquidbounce.utils.io.extractZip
import java.io.File
import java.io.Reader
import java.io.Writer

/**
 * A hierarchy config system
 */
@Suppress("TooManyFunctions")
object ConfigSystem {

    const val KEY_PREFIX = "liquidbounce"

    private val logger = clientLogger("ConfigSystem")

    var isFirstLaunch: Boolean = false
        private set

    // Config directory folder
    val rootFolder = File(
        mc.gameDirectory, LiquidBounce.CLIENT_NAME
    ).apply {
        // Check if there is already a config folder and if not create new folder
        // (mkdirs not needed - .minecraft should always exist)
        if (!exists()) {
            isFirstLaunch = true
            mkdir()
        }
    }

    // User config directory folder
    val userConfigsFolder = File(
        rootFolder, "configs"
    ).apply {
        // Check if there is already a config folder and if not create new folder
        // (mkdirs not needed - .minecraft should always exist)
        if (!exists()) {
            mkdir()
        }
    }

    internal val backupFolder = File(
        rootFolder, "backups"
    ).apply {
        // Check if there is already a config folder and if not create new folder
        // (mkdirs not needed - .minecraft should always exist)
        if (!exists()) {
            mkdir()
        }
    }

    val configs = ArrayList<Config>()

    fun findValueByKey(key: String): Value<*>? {
        ensureRootKeys()
        val normalizedKey = normalizeKeyInput(key)
        return configs.asSequence()
            .flatMap { it.collectValuesRecursively(normalizedKey) }
            .firstOrNull { it.key?.equals(normalizedKey, true) == true }
    }

    fun findValueGroupByKey(key: String): ValueGroup? {
        ensureRootKeys()
        val normalizedKey = normalizeKeyInput(key)
        return configs.asSequence()
            .flatMap { it.collectValueGroupsRecursively(normalizedKey) }
            .firstOrNull { it.key?.equals(normalizedKey, true) == true }
    }

    fun valueKeySequence(prefix: String): Sequence<String> = sequence {
        ensureRootKeys()
        for (valueGroup in configs) {
            for (value in valueGroup.collectValuesRecursively(prefix)) {
                value.key?.let { yield(it) }
            }
        }
    }

    fun valueGroupsKeySequence(prefix: String): Sequence<String> = sequence {
        ensureRootKeys()
        for (valueGroup in configs) {
            for (child in valueGroup.collectValueGroupsRecursively(prefix)) {
                child.key?.let { yield(it) }
            }
        }
    }

    /**
     * Create an config based on an existing tree
     */
    fun root(name: String, tree: MutableCollection<out ValueGroup> = mutableListOf()): Config {
        @Suppress("UNCHECKED_CAST")
        return root(Config(name, value = tree as MutableCollection<Value<*>>))
    }

    /**
     * Add an existing config instance
     */
    fun root(config: Config): Config {
        require(configs.none { it.loweredName == config.loweredName }) {
            "A config named '${config.loweredName}' is already registered"
        }

        config.walkInit()
        configs.add(config)
        return config
    }

    fun remove(config: Config): Boolean = configs.remove(config)

    /**
     * Create a ZIP file backup of configs
     */
    fun backup(fileName: String, groups: Iterable<Config> = this.configs) {
        var zipFile = File(backupFolder, "$fileName.zip")
        var suffix = 1
        while (zipFile.exists()) {
            zipFile = File(backupFolder, "${fileName}_${suffix++}.zip")
        }

        groups.map { valueGroup -> valueGroup.jsonFile }.createZipArchive(zipFile)
    }

    /**
     * Restore a backup from a ZIP file to the configs
     */
    fun restore(fileName: String) {
        val zipFile = File(backupFolder, "$fileName.zip")
        check(zipFile.exists()) { "Backup file does not exist" }

        // Store all configs to make sure they are up to date,
        // before we overwrite some of them through [extractZip]
        storeAll()
        extractZip(zipFile, rootFolder)
        loadAll()
    }

    /**
     * Loads all registered configs.
     */
    fun loadAll() {
        for (valueGroup in configs) { // Make a new .json file to save our root config
            load(valueGroup)
        }
    }

    fun load(config: Config) {
        config.jsonFile.runCatching {
            if (!exists()) {
                // Do not try to load a non-existing file
                return@runCatching
            }

            logger.debug("Reading config ${config.loweredName}...")
            deserializeValueGroup(config, bufferedReader())
        }.onSuccess {
            logger.info("Successfully loaded config '${config.loweredName}'.")
        }.onFailure {
            logger.error("Unable to load config ${config.loweredName}", it)
        }

        // After loading the config, we need to store it again to make sure all values are up to date
        store(config)
    }

    /**
     * All configs known to the config system should be stored now.
     * This will overwrite all existing files with the new values.
     *
     * These configs are root configs, which always create a new file with their name.
     */
    fun storeAll() {
        configs.forEach(::store)
    }

    /**
     * Store config to a file (will be created if not exists).
     *
     * The config should be known to the config system.
     */
    fun store(config: Config) {
        config.jsonTmpFile.runCatching {
            // Write to temp file
            logger.debug("Writing config ${config.loweredName}...")
            if (!exists()) {
                createNewFile().let { logger.debug("Created new file (status: $it)") }
            }
            serializeValueGroup(config, bufferedWriter())
            logger.debug("Writing config ${config.loweredName}... done")

            // Move temp file to final file
            if (config.jsonFile.exists() && !config.jsonFile.delete()) {
                error("Unable to delete old file for config ${config.loweredName}")
            }

            if (!renameTo(config.jsonFile)) {
                error("Unable to rename temp file to final file for config ${config.loweredName}")
            }
            logger.info("Successfully stored config '${config.loweredName}'.")
        }.onFailure {
            logger.error("Unable to store config ${config.loweredName}", it)
        }
    }

    /**
     * Serialize a config to a writer and close it
     */
    private fun serializeValueGroup(valueGroup: ValueGroup, writer: Writer, gson: Gson = fileGson) {
        gson.newJsonWriter(writer).use {
            gson.toJson(valueGroup, ValueGroup::class.javaObjectType, it)
        }
    }

    /**
     * Serialize a config to a [JsonObject].
     */
    fun serializeValueGroup(valueGroup: ValueGroup, gson: Gson = fileGson): JsonObject =
        gson.toJsonTree(valueGroup, ValueGroup::class.javaObjectType) as JsonObject

    /**
     * Deserialize a config from a reader, and close it
     */
    fun deserializeValueGroup(valueGroup: ValueGroup, reader: Reader, gson: Gson = fileGson) =
        deserializeValueGroup(valueGroup, reader, includeTransient = false, gson = gson)

    /**
     * Deserialize a config from a reader, and close it. With [includeTransient], values that are not
     * saved to the config file ([Value.notPersistent]) are applied too: settings changed in the user
     * interface arrive as the same JSON and must reach those values.
     */
    fun deserializeValueGroup(valueGroup: ValueGroup, reader: Reader, includeTransient: Boolean, gson: Gson = fileGson) {
        gson.newJsonReader(reader).use { reader ->
            deserializeValueGroup(valueGroup, reader.parseTree(), includeTransient)
        }
    }

    /**
     * Deserialize a config from a [JsonElement]. It should be [JsonObject].
     */
    fun deserializeValueGroup(valueGroup: ValueGroup, jsonElement: JsonElement) =
        deserializeValueGroup(valueGroup, jsonElement, includeTransient = false)

    /** As above; with [includeTransient], values that are not saved to the config file are applied too. */
    fun deserializeValueGroup(valueGroup: ValueGroup, jsonElement: JsonElement, includeTransient: Boolean) =
        ValueGroupDeserializer.deserializeValueGroup(valueGroup, jsonElement, includeTransient)

    /**
     * Deserialize a value from a json object
     */
    fun deserializeValue(value: Value<*>, jsonObject: JsonObject) =
        ValueGroupDeserializer.deserializeValue(value, jsonObject, includeTransient = false)

    private fun ensureRootKeys() {
        for (valueGroup in configs) {
            if (valueGroup.key == null) {
                valueGroup.walkKeyPath()
            }
        }
    }

    private fun normalizeKeyInput(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isBlank()) {
            return trimmed
        }
        val prefix = "$KEY_PREFIX."
        return if (trimmed.startsWith(prefix, ignoreCase = true)) {
            trimmed
        } else {
            prefix + trimmed
        }
    }

}
