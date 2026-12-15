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

import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

private const val MIN_HEAP_MB = 1536
private const val MAX_HEAP_MB = 12288
private const val DEFAULT_SLOT_ID = "alt-1"

private val STRIPPED_JVM_PREFIXES = listOf(
    "-Xmx",
    "-Xms",
    "-agentlib:jdwp",
    "-Xrunjdwp",
    "-Dnet.ccbluex.liquidbounce.interop.",
    "-Dmeteorbounce.mcp",
    "-Dnet.ccbluex.liquidbounce.browser.libraries=",
    "-Dfabric.log.file=",
)

private val STRIPPED_VALUE_GAME_FLAGS = setOf(
    "--accessToken",
    "--uuid",
    "--xuid",
    "--clientId",
    "--userProperties",
    "--profileProperties",
    "--quickPlayMultiplayer",
    "--quickPlaySingleplayer",
    "--quickPlayRealms",
    "--quickPlayPath",
    "--gameDir",
    "--username",
    "--width",
    "--height",
)

private val STRIPPED_STANDALONE_GAME_FLAGS = setOf(
    "--fullscreen",
)

private val TWO_TOKEN_JVM_FLAGS = setOf(
    "-cp",
    "-classpath",
    "--class-path",
    "-p",
    "--module-path",
    "-m",
    "--module",
    "--add-opens",
    "--add-exports",
    "--add-reads",
    "--add-modules",
    "--patch-module",
    "--limit-modules",
    "--enable-native-access",
    "--upgrade-module-path",
)

private val STRIPPED_ENV_KEYS = setOf(
    "FRANKENSTEIN_BRIDGE_PUBLISH",
)

private val STRIPPED_ENV_PREFIXES = listOf(
    "LB_INTEROP_",
    "METEORBOUNCE_MCP",
    "MB_SPLIT_",
    "JAVA_STARTED_ON_FIRST_THREAD_",
    "APP_ICON_",
)

/**
 * Snapshot of the running Primary JVM command line and environment captured for safe Secondary spawning.
 */
@Suppress("LongParameterList")
data class HostJvmSnapshot(
    val javaExecutable: String,
    val jvmArgs: List<String>,
    val classPath: String,
    val mainClassOrJar: String,
    val isJarLaunch: Boolean,
    val gameArgs: List<String>,
    val environment: Map<String, String>,
    val primaryGameDir: Path,
    val primaryAssetsDir: Path?,
    val primaryMcefLibrariesDir: Path?,
) {
    companion object {
        /**
         * Captures the current JVM executable, input flags, classpath, launch target, game args, and environment.
         */
        fun captureCurrent(
            primaryGameDir: Path,
            primaryAssetsDir: Path?,
            primaryMcefLibrariesDir: Path?,
        ): HostJvmSnapshot {
            val processInfo = ProcessHandle.current().info()
            val javaExecutable = resolveJavaExecutable(processInfo.command().orElse(null))
            val jvmArgs = ManagementFactory.getRuntimeMXBean().inputArguments.toList()
            val classPath = System.getProperty("java.class.path").orEmpty()
            val sunJavaCommand = System.getProperty("sun.java.command").orEmpty()
            val processArgs = processInfo.arguments().orElse(null)
            val (mainClassOrJar, isJarLaunch, gameArgs) = parseMainAndGameArgs(sunJavaCommand, processArgs)

            return HostJvmSnapshot(
                javaExecutable = javaExecutable,
                jvmArgs = jvmArgs,
                classPath = classPath,
                mainClassOrJar = mainClassOrJar,
                isJarLaunch = isJarLaunch,
                gameArgs = gameArgs,
                environment = System.getenv(),
                primaryGameDir = primaryGameDir,
                primaryAssetsDir = primaryAssetsDir,
                primaryMcefLibrariesDir = primaryMcefLibrariesDir,
            )
        }
    }
}

/**
 * Fully sanitized process launch specification ready for [ProcessBuilder].
 */
data class SpawnProcessSpec(
    val command: List<String>,
    val workingDirectory: Path,
    val environment: Map<String, String>,
)

/**
 * Pure, unit-testable builder that constructs an isolated Secondary JVM launch command and environment.
 */
object SplitJvmCommandBuilder {

    /**
     * Builds a sanitized [SpawnProcessSpec] from [input], isolating game directory, log file, heap,
     * interop ports, credentials, and debugger flags while preserving spaced paths and shared read-only assets.
     */
    @Suppress("LongParameterList")
    fun buildSpawnSpec(
        input: HostJvmSnapshot,
        slotDir: Path,
        primaryPort: Int,
        linkSecret: String,
        initialUsername: String,
        heapMb: Int,
        initialSize: Pair<Int, Int>? = null,
        isMacOs: Boolean = isCurrentOsMac(),
    ): SpawnProcessSpec {
        val clampedHeapMb = heapMb.coerceIn(MIN_HEAP_MB, MAX_HEAP_MB)
        val command = buildList {
            add(input.javaExecutable)
            val sanitizedJvmArgs = sanitizeJvmArgs(input.jvmArgs)
            if (isMacOs && sanitizedJvmArgs.none { it == "-XstartOnFirstThread" }) {
                add("-XstartOnFirstThread")
            }
            addAll(sanitizedJvmArgs)
            add("-Xmx${clampedHeapMb}M")
            val modsDir = input.primaryGameDir.resolve("mods")
            if (Files.isDirectory(modsDir) &&
                sanitizedJvmArgs.none { it.startsWith("-Dfabric.modsFolder=") }
            ) {
                add("-Dfabric.modsFolder=$modsDir")
            }
            input.primaryMcefLibrariesDir?.let { mcefDir ->
                add("-Dnet.ccbluex.liquidbounce.browser.libraries=$mcefDir")
            }
            add("-Dfabric.log.file=${slotDir.resolve("logs").resolve("latest.log")}")

            if (input.isJarLaunch) {
                add("-jar")
                add(input.mainClassOrJar)
            } else {
                if (input.classPath.isNotBlank()) {
                    add("-cp")
                    add(input.classPath)
                }
                add(input.mainClassOrJar)
            }

            addAll(sanitizeGameArgs(input.gameArgs, stripAssetsDir = input.primaryAssetsDir != null))
            input.primaryAssetsDir?.let { assetsDir ->
                add("--assetsDir")
                add(assetsDir.toString())
            }
            add("--gameDir")
            add(slotDir.toString())
            add("--username")
            add(initialUsername)
            initialSize?.let { (width, height) ->
                add("--width")
                add(width.toString())
                add("--height")
                add(height.toString())
            }
        }

        val slotId = slotDir.fileName?.toString()?.takeIf { it.isNotBlank() } ?: DEFAULT_SLOT_ID
        val environment = sanitizeEnvironment(
            source = input.environment,
            slotId = slotId,
            primaryPort = primaryPort,
            linkSecret = linkSecret,
        )

        return SpawnProcessSpec(
            command = command,
            workingDirectory = slotDir,
            environment = environment,
        )
    }

    private fun sanitizeJvmArgs(jvmArgs: List<String>): List<String> =
        jvmArgs.filter { arg ->
            STRIPPED_JVM_PREFIXES.none { prefix -> arg.startsWith(prefix) }
        }

    private fun sanitizeGameArgs(gameArgs: List<String>, stripAssetsDir: Boolean): List<String> {
        val result = ArrayList<String>(gameArgs.size)
        var index = 0
        while (index < gameArgs.size) {
            val arg = gameArgs[index]
            val isValueFlag = arg in STRIPPED_VALUE_GAME_FLAGS || (stripAssetsDir && arg == "--assetsDir")
            val isEqualsValueFlag = hasStrippedEqualsPrefix(arg, stripAssetsDir)
            val isStandaloneFlag = arg in STRIPPED_STANDALONE_GAME_FLAGS

            when {
                isValueFlag -> index += 2
                isEqualsValueFlag || isStandaloneFlag -> index += 1
                else -> {
                    result.add(arg)
                    index += 1
                }
            }
        }
        return result
    }

    private fun hasStrippedEqualsPrefix(arg: String, stripAssetsDir: Boolean): Boolean =
        STRIPPED_VALUE_GAME_FLAGS.any { flag -> arg.startsWith("$flag=") } ||
            STRIPPED_STANDALONE_GAME_FLAGS.any { flag -> arg.startsWith("$flag=") } ||
            (stripAssetsDir && arg.startsWith("--assetsDir="))

    private fun sanitizeEnvironment(
        source: Map<String, String>,
        slotId: String,
        primaryPort: Int,
        linkSecret: String,
    ): Map<String, String> {
        val env = LinkedHashMap<String, String>(source.size + 4)
        for ((key, value) in source) {
            val shouldStrip = key in STRIPPED_ENV_KEYS ||
                STRIPPED_ENV_PREFIXES.any { prefix -> key.startsWith(prefix) }
            if (!shouldStrip) {
                env[key] = value
            }
        }
        env["MB_SPLIT_ROLE"] = "SECONDARY"
        env["MB_SPLIT_SLOT"] = slotId
        env["MB_SPLIT_PRIMARY_PORT"] = primaryPort.toString()
        env["MB_SPLIT_LINK_SECRET"] = linkSecret
        return env
    }
}

private fun isCurrentOsMac(): Boolean {
    val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
    return osName.contains("mac") || osName.contains("darwin")
}

private fun resolveJavaExecutable(processCommand: String?): String {
    if (!processCommand.isNullOrBlank()) return processCommand

    val isWindows = System.getProperty("os.name")
        .orEmpty()
        .lowercase(Locale.ROOT)
        .contains("win")
    val binary = if (isWindows) "java.exe" else "java"
    return Path.of(System.getProperty("java.home"), "bin", binary).toString()
}

internal fun parseMainAndGameArgs(
    sunJavaCommand: String,
    processArgs: Array<String>?,
): Triple<String, Boolean, List<String>> {
    val commandTokens = sunJavaCommand.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val expectedMain = commandTokens.firstOrNull()

    if (processArgs != null && processArgs.isNotEmpty()) {
        val parsed = parseFromProcessArgs(processArgs, expectedMain)
        if (parsed != null) return parsed
    }

    if (commandTokens.isEmpty()) return Triple("", false, emptyList())
    val first = commandTokens.first()
    return Triple(first, first.endsWith(".jar", ignoreCase = true), commandTokens.drop(1))
}

private fun parseFromProcessArgs(
    processArgs: Array<String>,
    expectedMain: String?,
): Triple<String, Boolean, List<String>>? {
    val firstNonFlagIndex = findMainTokenIndex(processArgs)
    if (firstNonFlagIndex < 0) return null

    if (processArgs[firstNonFlagIndex] == "-jar") {
        val jarPath = processArgs.getOrNull(firstNonFlagIndex + 1) ?: return null
        return Triple(jarPath, true, processArgs.drop(firstNonFlagIndex + 2))
    }

    val resolvedIndex = resolveMainIndexWithHint(processArgs, firstNonFlagIndex, expectedMain) ?: return null
    val target = processArgs[resolvedIndex]
    return Triple(
        target,
        target.endsWith(".jar", ignoreCase = true),
        processArgs.drop(resolvedIndex + 1),
    )
}

private fun resolveMainIndexWithHint(
    processArgs: Array<String>,
    firstNonFlagIndex: Int,
    expectedMain: String?,
): Int? {
    if (expectedMain.isNullOrBlank() || expectedMain.endsWith(".jar", ignoreCase = true)) {
        return firstNonFlagIndex
    }
    if (processArgs[firstNonFlagIndex] == expectedMain) {
        return firstNonFlagIndex
    }
    for (i in firstNonFlagIndex until processArgs.size) {
        if (processArgs[i] == expectedMain) return i
    }
    return null
}

internal fun findMainTokenIndex(args: Array<String>): Int {
    var index = 0
    while (index < args.size) {
        val token = args[index]
        when {
            token == "-jar" -> return index
            token in TWO_TOKEN_JVM_FLAGS -> index += 2
            token.startsWith("-") || token.startsWith("@") -> index += 1
            else -> return index
        }
    }
    return -1
}
