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
import net.ccbluex.liquidbounce.utils.client.env
import net.ccbluex.liquidbounce.utils.client.logger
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

/**
 * Publishes an atomic, owner-private JSON session beacon (`bridge.json`) whenever
 * [ClientInteropServer] starts so external MCP clients, CLI tools, and test scripts
 * can attach directly to any live Minecraft instance (including external launchers)
 * without scraping `latest.log` or restarting the game.
 */
internal object BridgeSessionDiscovery {

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val shutdownHookInstalled = AtomicBoolean(false)

    @Volatile
    private var publishedFiles: List<File> = emptyList()

    fun publishLiveSession(host: String, port: Int, authCode: String) {
        val connectHost = if (host == "0.0.0.0" || host == "::") "127.0.0.1" else host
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
            clientVersion = LiquidBounce.clientVersion,
            startedAtEpochMs = System.currentTimeMillis(),
        )
        val targets = defaultTargetFiles()
        publishedFiles = targets
        writeSessionFiles(record, targets)
        installShutdownCleanup(pid)
        logger.info("[Interop] Direct session beacon written (${targets.size} path(s)); MCP endpoint ready at ${record.mcpUrl}")
    }

    fun clearLiveSession() {
        val files = publishedFiles.ifEmpty { defaultTargetFiles() }
        removeSessionFiles(ProcessHandle.current().pid(), files)
    }

    fun writeSessionFiles(record: BridgeSessionRecord, files: List<File>) {
        val payload = gson.toJson(record).toByteArray(StandardCharsets.UTF_8)
        for (target in files.distinctBy { it.absolutePath }) {
            runCatching {
                ensurePrivateParentDir(target.parentFile)
                val tmp = File(target.parentFile, "${target.name}.${record.pid}.tmp")
                writeOwnerPrivateBytes(tmp, payload)
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                restrictOwnerOnlyPermissions(target)
            }.recoverCatching {
                // Fallback when filesystem does not support ATOMIC_MOVE across mounts
                ensurePrivateParentDir(target.parentFile)
                writeOwnerPrivateBytes(target, payload)
            }.onFailure { err ->
                logger.warn("[Interop] Failed writing bridge beacon ${target.absolutePath}: ${err.message}")
            }
        }
    }

    fun readSessionFile(file: File): BridgeSessionRecord? = runCatching {
        if (!file.isFile) return null
        val text = Files.readString(file.toPath(), StandardCharsets.UTF_8)
        gson.fromJson(text, BridgeSessionRecord::class.java)
    }.getOrNull()

    fun removeSessionFiles(expectedPid: Long, files: List<File>) {
        for (target in files.distinctBy { it.absolutePath }) {
            runCatching {
                val existing = readSessionFile(target) ?: return@runCatching
                if (existing.pid == expectedPid) {
                    Files.deleteIfExists(target.toPath())
                }
            }
        }
    }

    private fun defaultTargetFiles(): List<File> = buildList {
        env("FRANKENSTEIN_BRIDGE_FILE", "net.ccbluex.liquidbounce.interop.bridgeFile")
            ?.takeIf(String::isNotBlank)
            ?.let { add(File(it)) }

        System.getProperty("user.home")
            ?.takeIf(String::isNotBlank)
            ?.let { add(File(File(it, ".frankenstein"), "bridge.json")) }

        runCatching { File(ConfigSystem.rootFolder, "bridge.json") }
            .getOrNull()
            ?.let(::add)
    }

    private fun ensurePrivateParentDir(parent: File?) {
        if (parent == null) return
        parent.mkdirs()
        if (parent.name == ".frankenstein") {
            runCatching {
                Files.setPosixFilePermissions(
                    parent.toPath(),
                    setOf(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                    ),
                )
            }
        }
    }

    private fun writeOwnerPrivateBytes(file: File, payload: ByteArray) {
        val writtenPosix = runCatching {
            val attr = PosixFilePermissions.asFileAttribute(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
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
            restrictOwnerOnlyPermissions(file)
        }
    }

    private fun restrictOwnerOnlyPermissions(file: File) {
        runCatching {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private fun installShutdownCleanup(pid: Long) {
        if (!shutdownHookInstalled.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(
                Thread(
                    { removeSessionFiles(pid, publishedFiles) },
                    "Frankenstein-Bridge-Beacon-Cleanup",
                ),
            )
        }
    }
}
