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
package net.ccbluex.liquidbounce.api.services.client

import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.fabricmc.loader.api.FabricLoader
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal sealed interface UpdateInstallResult {

    val status: String
    val message: String

    data class Installed(
        val installedPath: Path,
        val version: String,
        override val message: String,
    ) : UpdateInstallResult {
        override val status: String = "installed"
    }

    data class ManualSwapRequired(
        val stagedPath: Path,
        val oldJarName: String,
        val newJarName: String,
        override val message: String,
    ) : UpdateInstallResult {
        override val status: String = "manual_swap_required"
    }

    data class Failed(
        override val message: String,
    ) : UpdateInstallResult {
        override val status: String = "failed"
    }
}

internal object UpdateInstaller {

    const val STAGING_DIR_NAME = "meteorbounce-updates"

    private const val TMP_PREFIX = ".meteorbounce-update-"
    private const val BUFFER_SIZE = 65_536

    private val managedJars: MutableSet<Path> = ConcurrentHashMap.newKeySet()

    fun resolveModsDir(): Path {
        val override = System.getProperty("fabric.modsFolder")?.trim()
        if (!override.isNullOrEmpty()) {
            return Path.of(override).toAbsolutePath().normalize()
        }
        return FabricLoader.getInstance().gameDir.resolve("mods").toAbsolutePath().normalize()
    }

    fun resolveCurrentModJars(): List<Path> = runCatching {
        val container = FabricLoader.getInstance().getModContainer("liquidbounce").orElse(null)
            ?: return emptyList()
        container.origin.paths.filter { path ->
            Files.exists(path, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
                path.fileName.toString().lowercase(Locale.ROOT).endsWith(".jar")
        }
    }.getOrDefault(emptyList())

    @Suppress("LongParameterList")
    suspend fun installFromStream(
        manifest: VerifiedReleaseManifest,
        modsDir: Path,
        oldJarCandidates: List<Path>,
        streamProvider: suspend () -> InputStream,
        deleteOldJar: (Path) -> Unit = { Files.deleteIfExists(it) },
        isCancelled: () -> Boolean = { SelfDestruct.isDestructed },
    ): UpdateInstallResult {
        if (isCancelled()) return UpdateInstallResult.Failed("Update cancelled.")
        val artifact = manifest.jarArtifact
        Files.createDirectories(modsDir)
        val modsDirReal = modsDir.toRealPath()
        val targetJar = modsDirReal.resolve(artifact.name).normalize()
        if (targetJar.parent != modsDirReal) {
            return UpdateInstallResult.Failed("Refused unsafe update target path.")
        }

        val tmpFile = modsDirReal.resolve("$TMP_PREFIX${manifest.version}-${System.nanoTime()}.tmp")
        return try {
            val downloadError = writeBoundedStream(streamProvider, tmpFile, artifact.sizeBytes, isCancelled)
            when {
                downloadError != null -> UpdateInstallResult.Failed(downloadError)
                isCancelled() -> UpdateInstallResult.Failed("Update cancelled.")
                !ReleaseVerifier.verifyFileIntegrity(tmpFile, artifact.sha256, artifact.sizeBytes) ->
                    UpdateInstallResult.Failed("Downloaded JAR failed SHA-256 verification against signed manifest.")
                else -> promoteVerifiedJar(
                    tmpFile, targetJar, modsDirReal, manifest, oldJarCandidates, deleteOldJar, isCancelled
                )
            }
        } catch (e: IOException) {
            UpdateInstallResult.Failed("Update download or staging failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { Files.deleteIfExists(tmpFile) }
        }
    }

    fun wipeManagedFiles(modsDir: Path = resolveModsDir()) {
        runCatching {
            val modsDirReal = if (Files.isDirectory(modsDir)) modsDir.toRealPath() else modsDir.toAbsolutePath().normalize()
            managedJars.removeIf { tracked ->
                val normalized = tracked.toAbsolutePath().normalize()
                val inModsTree = normalized.startsWith(modsDirReal)
                if (inModsTree) {
                    runCatching { Files.deleteIfExists(normalized) }
                }
                inModsTree
            }

            val stagingDir = modsDirReal.resolve(STAGING_DIR_NAME)
            if (Files.isSymbolicLink(stagingDir)) {
                Files.deleteIfExists(stagingDir)
            } else if (Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
                deleteDirectoryNoFollow(stagingDir)
            }

            if (Files.isDirectory(modsDirReal, LinkOption.NOFOLLOW_LINKS)) {
                Files.list(modsDirReal).use { entries ->
                    entries.filter { path ->
                        val name = path.fileName.toString()
                        name.startsWith(TMP_PREFIX) && name.endsWith(".tmp")
                    }.forEach { path ->
                        runCatching { Files.deleteIfExists(path) }
                    }
                }
            }
        }
    }

    private fun deleteDirectoryNoFollow(dir: Path) {
        Files.list(dir).use { entries ->
            entries.forEach { entry ->
                runCatching {
                    if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                        deleteDirectoryNoFollow(entry)
                    } else {
                        Files.deleteIfExists(entry)
                    }
                }
            }
        }
        runCatching { Files.deleteIfExists(dir) }
    }

    private suspend fun writeBoundedStream(
        streamProvider: suspend () -> InputStream,
        tmpFile: Path,
        expectedSizeBytes: Long,
        isCancelled: () -> Boolean,
    ): String? {
        var total = 0L
        var error: String? = null
        streamProvider().use { input ->
            Files.newOutputStream(tmpFile).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var read = input.read(buffer)
                while (read != -1 && error == null) {
                    total += read
                    error = when {
                        isCancelled() -> "Update cancelled."
                        total > expectedSizeBytes ->
                            "Downloaded JAR exceeded signed manifest size ($expectedSizeBytes bytes)."
                        else -> null
                    }
                    if (error == null) {
                        output.write(buffer, 0, read)
                        read = input.read(buffer)
                    }
                }
            }
        }
        return error ?: if (total != expectedSizeBytes) {
            "Downloaded JAR size mismatch: expected $expectedSizeBytes bytes, received $total bytes."
        } else {
            null
        }
    }

    @Suppress("LongParameterList")
    private fun promoteVerifiedJar(
        tmpFile: Path,
        targetJar: Path,
        modsDirReal: Path,
        manifest: VerifiedReleaseManifest,
        oldJarCandidates: List<Path>,
        deleteOldJar: (Path) -> Unit,
        isCancelled: () -> Boolean,
    ): UpdateInstallResult {
        if (isCancelled()) return UpdateInstallResult.Failed("Update cancelled.")
        val oldJarsInMods = filterOldModJars(oldJarCandidates, modsDirReal, targetJar)
        val lockedJar = tryDeleteOldJarsFirst(oldJarsInMods, deleteOldJar)

        if (lockedJar != null) {
            return stageForManualSwap(tmpFile, modsDirReal, lockedJar, manifest)
        }

        moveFileSafely(tmpFile, targetJar)
        managedJars.add(targetJar)
        return UpdateInstallResult.Installed(
            installedPath = targetJar,
            version = manifest.version,
            message = "Verified MeteorBounce v${manifest.version} installed to mods/. Restart Minecraft to apply.",
        )
    }

    private fun filterOldModJars(
        candidates: List<Path>,
        modsDirReal: Path,
        targetJar: Path,
    ): List<Path> = candidates.mapNotNull { candidate ->
        runCatching {
            val normalized = candidate.toAbsolutePath().normalize()
            val exists = Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)
            val isDir = Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)
            val isJar = normalized.fileName.toString().lowercase(Locale.ROOT).endsWith(".jar")
            val parentReal = normalized.parent?.takeIf { Files.isDirectory(it) }?.toRealPath()
            if (exists && !isDir && isJar && parentReal == modsDirReal) {
                val canonical = modsDirReal.resolve(normalized.fileName)
                if (canonical != targetJar) canonical else null
            } else {
                null
            }
        }.getOrNull()
    }.distinct()

    private fun tryDeleteOldJarsFirst(
        oldJars: List<Path>,
        deleteOldJar: (Path) -> Unit,
    ): Path? {
        for (oldJar in oldJars) {
            try {
                deleteOldJar(oldJar)
            } catch (_: IOException) {
                return oldJar
            }
        }
        return null
    }

    private fun stageForManualSwap(
        tmpFile: Path,
        modsDirReal: Path,
        lockedJar: Path,
        manifest: VerifiedReleaseManifest,
    ): UpdateInstallResult {
        val stagingDir = modsDirReal.resolve(STAGING_DIR_NAME)
        if (Files.isSymbolicLink(stagingDir)) {
            throw IOException("Refused symlinked staging directory: $stagingDir")
        }
        Files.createDirectories(stagingDir)
        val stagingDirReal = stagingDir.toRealPath()
        if (stagingDirReal.parent != modsDirReal) {
            throw IOException("Staging directory escaped mods folder: $stagingDirReal")
        }
        val stagedJar = stagingDirReal.resolve(manifest.jarArtifact.name)
        moveFileSafely(tmpFile, stagedJar)
        managedJars.add(stagedJar)
        val oldName = lockedJar.fileName.toString()
        val newName = manifest.jarArtifact.name
        return UpdateInstallResult.ManualSwapRequired(
            stagedPath = stagedJar,
            oldJarName = oldName,
            newJarName = newName,
            message = "Verified $newName staged in mods/$STAGING_DIR_NAME/. Close Minecraft, remove $oldName, and move $newName into mods/.",
        )
    }

    private fun moveFileSafely(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
