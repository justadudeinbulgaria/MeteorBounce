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
package net.ccbluex.liquidbounce.integration.interop

import com.google.gson.GsonBuilder
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.utils.client.GitInfo
import net.ccbluex.liquidbounce.utils.client.env
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean

internal data class BridgeSessionRecord(
    val url: String,
    val mcpUrl: String,
    val apiPrefix: String,
    val host: String,
    val port: Int,
    val authCode: String,
    val pid: Long,
    val clientVersion: String,
    val startedAtEpochMs: Long,
)

internal data class McpSessionRecord(
    val mcpUrl: String,
    val mcpToken: String,
    val host: String,
    val port: Int,
    val tier: String,
    val fullAgentic: Boolean,
    val paused: Boolean,
    val pid: Long,
    val clientVersion: String,
    val mcVersion: String,
    val startedAtEpochMs: Long,
)

/**
 * Publishes atomic, owner-private JSON session beacons (`mcp.json` when MCP is enabled,
 * and `bridge.json` when legacy bridge publishing is explicitly requested or in Full Agentic mode)
 * and extracts the zero-dependency Python stdio bridge script when present in bundled resources.
 */
@Suppress("TooManyFunctions")
internal object BridgeSessionDiscovery {

    private const val DEFAULT_BRIDGE_SCRIPT_RESOURCE = "/resources/liquidbounce/mcp/meteorbounce_mcp_bridge.py"
    private const val BRIDGE_SCRIPT_NAME = "meteorbounce_mcp_bridge.py"

    private val OWNER_RW_PERMS = setOf(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
    )
    private val OWNER_RWX_PERMS = setOf(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE,
    )

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val shutdownHookInstalled = AtomicBoolean(false)

    @Volatile
    private var publishedFiles: List<File> = emptyList()

    @Volatile
    private var publishedMcpFiles: List<File> = emptyList()

    @Volatile
    private var extractedScriptFile: File? = null

    @Volatile
    private var lastMcpEndpoint: Triple<String, Int, String>? = null

    @Volatile
    private var lastMcpStartedAtMs: Long = 0L

    @Volatile
    private var lastPublishedMcpRecord: McpSessionRecord? = null

    fun shouldPublishLegacyBridge(fullAgenticLaunch: Boolean): Boolean {
        if (fullAgenticLaunch) return true
        val publishEnv = env("FRANKENSTEIN_BRIDGE_PUBLISH", "meteorbounce.bridge.publish")
            ?.trim()
            ?.lowercase()
        if (publishEnv in setOf("1", "true", "yes", "on")) return true
        return !env("FRANKENSTEIN_BRIDGE_FILE", "net.ccbluex.liquidbounce.interop.bridgeFile").isNullOrBlank()
    }

    fun publishLiveSession(host: String, port: Int, authCode: String) {
        val connectHost = normalizeConnectHost(host)
        val baseUrl = "http://$connectHost:$port"
        val pid = ProcessHandle.current().pid()
        val record = BridgeSessionRecord(
            url = baseUrl,
            mcpUrl = "$baseUrl/mcp",
            apiPrefix = "$baseUrl/api/v1/client",
            host = connectHost,
            port = port,
            authCode = authCode,
            pid = pid,
            clientVersion = resolveClientVersion(),
            startedAtEpochMs = System.currentTimeMillis(),
        )
        val targets = defaultTargetFiles()
        publishedFiles = targets
        writeSessionFiles(record, targets)
        installShutdownCleanup(pid)
        logger.info("[Interop] Direct session beacon written (${targets.size} path(s)); MCP endpoint ready at ${record.mcpUrl}")
    }

    fun publishMcpSession(host: String, port: Int, mcpToken: String): File? {
        val connectHost = normalizeConnectHost(host)
        val pid = ProcessHandle.current().pid()
        val startedAt = lastPublishedMcpRecord?.startedAtEpochMs
            ?: if (lastMcpStartedAtMs > 0L) lastMcpStartedAtMs else System.currentTimeMillis()
        lastMcpStartedAtMs = startedAt
        lastMcpEndpoint = Triple(connectHost, port, mcpToken)

        val record = buildMcpRecord(connectHost, port, mcpToken, pid, startedAt)
        val targets = defaultMcpTargetFiles()
        publishedMcpFiles = targets
        writeMcpSessionFiles(record, targets)
        lastPublishedMcpRecord = record
        val scriptFile = extractBridgeScript()
        if (scriptFile != null) {
            extractedScriptFile = scriptFile
        }
        installShutdownCleanup(pid)
        logger.info(
            "[Interop] MCP session beacon written (${targets.size} path(s)); " +
                "tier=${record.tier}, endpoint ready at ${record.mcpUrl}",
        )
        return targets.firstOrNull { it.exists() } ?: targets.firstOrNull()
    }

    fun refreshMcpSessionMetadata() {
        val endpoint = lastMcpEndpoint ?: return
        if (!McpAccessPolicy.enabledByLaunchFlag) return
        val pid = ProcessHandle.current().pid()
        val cached = lastPublishedMcpRecord
        val startedAt = cached?.startedAtEpochMs
            ?: if (lastMcpStartedAtMs > 0L) lastMcpStartedAtMs else System.currentTimeMillis()
        lastMcpStartedAtMs = startedAt
        val record = buildMcpRecord(endpoint.first, endpoint.second, endpoint.third, pid, startedAt)
        if (record == cached) return
        val targets = publishedMcpFiles.ifEmpty { defaultMcpTargetFiles() }
        writeMcpSessionFiles(record, targets)
        lastPublishedMcpRecord = record
    }

    fun cleanupStaleBeacons() {
        for (file in defaultTargetFiles()) {
            val pid = readSessionFile(file)?.pid ?: continue
            if (pid > 0L && !isProcessAlive(pid)) {
                runCatching { Files.deleteIfExists(file.toPath()) }
            }
        }
        for (file in defaultMcpTargetFiles()) {
            val pid = readMcpSessionFile(file)?.pid ?: continue
            if (pid > 0L && !isProcessAlive(pid)) {
                runCatching { Files.deleteIfExists(file.toPath()) }
            }
        }
    }

    fun clearLiveSession(removeBridgeScript: Boolean = false) {
        val pid = ProcessHandle.current().pid()
        removeSessionFiles(pid, publishedFiles.ifEmpty { defaultTargetFiles() })
        removeMcpSessionFiles(pid, publishedMcpFiles.ifEmpty { defaultMcpTargetFiles() })
        lastPublishedMcpRecord = null
        lastMcpEndpoint = null
        lastMcpStartedAtMs = 0L
        if (removeBridgeScript) {
            val scriptTarget = extractedScriptFile ?: defaultBridgeScriptFile()
            if (scriptTarget != null) {
                runCatching { Files.deleteIfExists(scriptTarget.toPath()) }
            }
            extractedScriptFile = null
        }
    }

    fun defaultMcpConfigFile(): File? =
        publishedMcpFiles.firstOrNull() ?: defaultMcpTargetFiles().firstOrNull()

    fun defaultBridgeScriptFile(): File? {
        val dir = defaultFrankensteinDir() ?: return null
        return File(dir, BRIDGE_SCRIPT_NAME)
    }

    fun extractBridgeScript(
        targetDir: File? = defaultFrankensteinDir(),
        resourcePath: String = DEFAULT_BRIDGE_SCRIPT_RESOURCE,
    ): File? {
        if (targetDir == null) return null
        val stream = BridgeSessionDiscovery::class.java.getResourceAsStream(resourcePath) ?: return null
        val payload = stream.use { it.readBytes() }
        val target = File(targetDir, BRIDGE_SCRIPT_NAME)
        return runCatching {
            writeAtomicPrivateBytes(target, payload, ProcessHandle.current().pid(), OWNER_RWX_PERMS)
            target
        }.onFailure { err ->
            logger.warn("[Interop] Failed extracting MCP stdio bridge to ${target.absolutePath}: ${err.message}")
        }.getOrNull()
    }

    fun writeSessionFiles(record: BridgeSessionRecord, files: List<File>) {
        val payload = gson.toJson(record).toByteArray(StandardCharsets.UTF_8)
        writeFilesForPid(payload, record.pid, files, "bridge")
    }

    fun writeMcpSessionFiles(record: McpSessionRecord, files: List<File>) {
        val payload = gson.toJson(record).toByteArray(StandardCharsets.UTF_8)
        writeFilesForPid(payload, record.pid, files, "MCP")
    }

    fun readSessionFile(file: File): BridgeSessionRecord? =
        readJsonFile(file, BridgeSessionRecord::class.java)

    fun readMcpSessionFile(file: File): McpSessionRecord? =
        readJsonFile(file, McpSessionRecord::class.java)

    fun removeSessionFiles(expectedPid: Long, files: List<File>) {
        removeFilesByPid(expectedPid, files) { readSessionFile(it)?.pid }
    }

    fun removeMcpSessionFiles(expectedPid: Long, files: List<File>) {
        removeFilesByPid(expectedPid, files) { readMcpSessionFile(it)?.pid }
    }

    private fun buildMcpRecord(
        connectHost: String,
        port: Int,
        mcpToken: String,
        pid: Long,
        startedAtEpochMs: Long,
    ): McpSessionRecord {
        val snap = McpAccessPolicy.snapshot()
        return McpSessionRecord(
            mcpUrl = "http://$connectHost:$port/mcp",
            mcpToken = mcpToken,
            host = connectHost,
            port = port,
            tier = snap.tier.name,
            fullAgentic = snap.fullAgenticLaunch,
            paused = snap.paused,
            pid = pid,
            clientVersion = resolveClientVersion(),
            mcVersion = resolveMcVersion(),
            startedAtEpochMs = startedAtEpochMs,
        )
    }

    private fun writeFilesForPid(payload: ByteArray, pid: Long, files: List<File>, label: String) {
        for (target in files.distinctBy { it.absolutePath }) {
            runCatching {
                writeAtomicPrivateBytes(target, payload, pid, OWNER_RW_PERMS)
            }.onFailure { err ->
                logger.warn("[Interop] Failed writing $label beacon ${target.absolutePath}: ${err.message}")
            }
        }
    }

    private fun writeAtomicPrivateBytes(
        target: File,
        payload: ByteArray,
        pid: Long,
        permissions: Set<PosixFilePermission>,
    ) {
        val tmp = File(target.parentFile, "${target.name}.$pid.tmp")
        runCatching {
            ensurePrivateParentDir(target.parentFile)
            writeOwnerPrivateBytes(tmp, payload, permissions)
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            restrictPermissions(target, permissions)
        }.recoverCatching {
            // Fallback when filesystem does not support ATOMIC_MOVE across mounts
            runCatching { Files.deleteIfExists(tmp.toPath()) }
            ensurePrivateParentDir(target.parentFile)
            writeOwnerPrivateBytes(target, payload, permissions)
        }.getOrThrow()
    }

    private fun <T> readJsonFile(file: File, type: Class<T>): T? = runCatching {
        if (!file.isFile) return null
        val text = Files.readString(file.toPath(), StandardCharsets.UTF_8)
        gson.fromJson(text, type)
    }.getOrNull()

    private inline fun removeFilesByPid(expectedPid: Long, files: List<File>, readPid: (File) -> Long?) {
        for (target in files.distinctBy { it.absolutePath }) {
            runCatching {
                val existingPid = readPid(target) ?: return@runCatching
                if (existingPid == expectedPid) {
                    Files.deleteIfExists(target.toPath())
                }
            }
        }
    }

    private fun defaultTargetFiles(): List<File> = buildList {
        env("FRANKENSTEIN_BRIDGE_FILE", "net.ccbluex.liquidbounce.interop.bridgeFile")
            ?.takeIf(String::isNotBlank)
            ?.let { add(File(it)) }

        defaultFrankensteinDir()?.let { add(File(it, "bridge.json")) }

        if (Minecraft.getInstance() != null) {
            runCatching { File(ConfigSystem.rootFolder, "bridge.json") }
                .getOrNull()
                ?.let(::add)
        }
    }

    private fun defaultMcpTargetFiles(): List<File> = buildList {
        env("METEORBOUNCE_MCP_FILE", "meteorbounce.mcp.file")
            ?.takeIf(String::isNotBlank)
            ?.let { add(File(it)) }

        defaultFrankensteinDir()?.let { add(File(it, "mcp.json")) }

        if (Minecraft.getInstance() != null) {
            runCatching { File(ConfigSystem.rootFolder, "mcp.json") }
                .getOrNull()
                ?.let(::add)
        }
    }

    private fun defaultFrankensteinDir(): File? =
        System.getProperty("user.home")
            ?.takeIf(String::isNotBlank)
            ?.let { File(it, ".frankenstein") }

    private fun normalizeConnectHost(host: String): String =
        if (host == "0.0.0.0" || host == "::") "127.0.0.1" else host

    private fun resolveClientVersion(): String =
        if (Minecraft.getInstance() != null) {
            runCatching { LiquidBounce.clientVersion }.getOrElse { GitInfo.version() }
        } else {
            GitInfo.version()
        }

    private fun resolveMcVersion(): String =
        runCatching { SharedConstants.getCurrentVersion().name() }.getOrDefault("26.2")

    private fun isProcessAlive(pid: Long): Boolean =
        ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    private fun ensurePrivateParentDir(parent: File?) {
        if (parent == null) return
        parent.mkdirs()
        if (parent.name == ".frankenstein") {
            restrictPermissions(parent, OWNER_RWX_PERMS)
        }
    }

    private fun writeOwnerPrivateBytes(
        file: File,
        payload: ByteArray,
        permissions: Set<PosixFilePermission>,
    ) {
        val writtenPosix = runCatching {
            val attr = PosixFilePermissions.asFileAttribute(permissions)
            Files.deleteIfExists(file.toPath())
            Files.newByteChannel(
                file.toPath(),
                setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                attr,
            ).use { ch ->
                ch.write(java.nio.ByteBuffer.wrap(payload))
            }
            true
        }.getOrDefault(false)
        if (!writtenPosix) {
            Files.write(file.toPath(), payload)
            restrictPermissions(file, permissions)
        }
    }

    private fun restrictPermissions(file: File, permissions: Set<PosixFilePermission>) {
        runCatching {
            Files.setPosixFilePermissions(file.toPath(), permissions)
        }
    }

    private fun installShutdownCleanup(pid: Long) {
        if (!shutdownHookInstalled.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(
                Thread(
                    {
                        removeSessionFiles(pid, publishedFiles)
                        removeMcpSessionFiles(pid, publishedMcpFiles)
                    },
                    "Frankenstein-Bridge-Beacon-Cleanup",
                ),
            )
        }
    }
}
