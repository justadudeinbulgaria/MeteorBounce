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
package net.ccbluex.liquidbounce.frankenstein.split

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

private const val PAUSE_ON_LOST_FOCUS_PREFIX = "pauseOnLostFocus:"
private const val PAUSE_ON_LOST_FOCUS_DISABLED = "pauseOnLostFocus:false"
private const val SPLIT_DIR_NAME = "split"

private val CLIENT_ARTIFACT_DIRS = listOf(
    "Meteor Bounce",
    "meteor-client",
    "wurst",
    "logs",
)

/**
 * Provisions and cleans isolated Secondary game directories under `<primaryGameDir>/split/<slotId>/`.
 */
object SplitProfileIsolator {

    val SLOT_ID_REGEX = Regex("^[a-z0-9_-]{1,24}$")

    /**
     * Validates [slotId], creates `<primaryGameDir>/split/<slotId>/` with `0700` POSIX permissions
     * where supported, seeds `options.txt` with `pauseOnLostFocus:false`, and optionally seeds `servers.dat`.
     * Never copies `Meteor Bounce/accounts.json` or `Meteor Bounce/auth/`.
     */
    fun prepareSlotDirectory(
        primaryGameDir: Path,
        slotId: String,
        seedServersDat: Boolean = true,
    ): Path {
        require(SLOT_ID_REGEX.matches(slotId)) {
            "Invalid split slotId '$slotId': must match ${SLOT_ID_REGEX.pattern}"
        }

        val normalizedPrimary = primaryGameDir.normalize()
        val splitRoot = normalizedPrimary.resolve(SPLIT_DIR_NAME).normalize()
        val slotDir = splitRoot.resolve(slotId).normalize()
        require(slotDir.parent == splitRoot) {
            "Resolved split slot directory escapes split root: $slotDir"
        }

        Files.createDirectories(splitRoot)
        Files.createDirectories(slotDir)
        Files.createDirectories(slotDir.resolve("logs"))
        applyOwnerOnlyPermissions(splitRoot)
        applyOwnerOnlyPermissions(slotDir)

        seedOptionsTxt(normalizedPrimary, slotDir)
        if (seedServersDat) {
            seedServersDat(normalizedPrimary, slotDir)
        }

        return slotDir
    }

    /**
     * Deletes client-only artifact directories (`Meteor Bounce/`, `meteor-client/`, `wurst/`, `logs/`)
     * inside `<primaryGameDir>/split/<slot>/` while preserving user `saves/`, `screenshots/`, and `options.txt`.
     */
    fun wipeSplitClientArtifacts(primaryGameDir: Path) {
        val splitRoot = primaryGameDir.normalize().resolve(SPLIT_DIR_NAME)
        if (!Files.isDirectory(splitRoot)) return

        Files.list(splitRoot).use { entries ->
            for (slotDir in entries) {
                if (!Files.isDirectory(slotDir, LinkOption.NOFOLLOW_LINKS)) continue
                for (artifactDir in CLIENT_ARTIFACT_DIRS) {
                    val target = slotDir.resolve(artifactDir)
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        deleteRecursively(target)
                    }
                }
            }
        }
    }

    private fun seedOptionsTxt(primaryGameDir: Path, slotDir: Path) {
        val targetOptions = slotDir.resolve("options.txt")
        val primaryOptions = primaryGameDir.resolve("options.txt")
        val sourceFile = when {
            Files.isRegularFile(targetOptions) -> targetOptions
            Files.isRegularFile(primaryOptions) -> primaryOptions
            else -> null
        }

        val existingLines = sourceFile?.let { Files.readAllLines(it, StandardCharsets.UTF_8) }.orEmpty()
        var foundPauseSetting = false
        val updatedLines = ArrayList<String>(existingLines.size + 1)

        for (line in existingLines) {
            if (line.startsWith(PAUSE_ON_LOST_FOCUS_PREFIX)) {
                if (!foundPauseSetting) {
                    updatedLines.add(PAUSE_ON_LOST_FOCUS_DISABLED)
                    foundPauseSetting = true
                }
            } else {
                updatedLines.add(line)
            }
        }

        if (!foundPauseSetting) {
            updatedLines.add(PAUSE_ON_LOST_FOCUS_DISABLED)
        }

        Files.write(targetOptions, updatedLines, StandardCharsets.UTF_8)
    }

    private fun seedServersDat(primaryGameDir: Path, slotDir: Path) {
        val sourceServers = primaryGameDir.resolve("servers.dat")
        val targetServers = slotDir.resolve("servers.dat")
        if (Files.isRegularFile(sourceServers) && !Files.exists(targetServers)) {
            Files.copy(sourceServers, targetServers)
        }
    }

    private fun applyOwnerOnlyPermissions(directory: Path) {
        val supportedViews = directory.fileSystem.supportedFileAttributeViews()
        if (!supportedViews.contains("posix")) return
        val permissions = PosixFilePermissions.fromString("rwx------")
        Files.setPosixFilePermissions(directory, permissions)
    }

    private fun deleteRecursively(root: Path) {
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }
}
