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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

class SplitJvmAndProfileTest {

    @Test
    fun `buildSpawnSpec preserves spaced paths and injects shared read-only directories`(@TempDir tempDir: Path) {
        val gameDir = Files.createDirectories(tempDir.resolve("Application Support/minecraft"))
        val modsDir = Files.createDirectories(gameDir.resolve("mods"))
        val snapshot = createLoomSnapshot(gameDir)
        val slotDir = gameDir.resolve("split/alt-1")
        val spec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 43210,
            linkSecret = TEST_LINK_SECRET,
            initialUsername = "AltScout",
            heapMb = 3072,
            initialSize = 756 to 900,
        )

        val cmd = spec.command
        assertEquals(slotDir, spec.workingDirectory)
        assertEquals(snapshot.javaExecutable, cmd.first())
        assertTrue(cmd.contains("-Djava.library.path=$gameDir/natives"))
        assertTrue(cmd.contains("-Dfabric.modsFolder=$modsDir"))
        assertTrue(
            cmd.contains(
                "-Dnet.ccbluex.liquidbounce.browser.libraries=$gameDir/Meteor Bounce/mcef/libraries",
            ),
        )
        assertTrue(
            cmd.contains(
                "-Dfabric.log.file=$slotDir/logs/latest.log",
            ),
        )
        assertEquals(slotDir.toString(), argValue(cmd, "--gameDir"))
        assertEquals(snapshot.primaryAssetsDir.toString(), argValue(cmd, "--assetsDir"))
        assertEquals("AltScout", argValue(cmd, "--username"))
        assertEquals("756", argValue(cmd, "--width"))
        assertEquals("900", argValue(cmd, "--height"))
        assertEquals("26.2", argValue(cmd, "--version"))
        assertEquals("26", argValue(cmd, "--assetIndex"))
        assertEquals(snapshot.classPath, argValue(cmd, "-cp"))
        assertTrue(cmd.contains("net.fabricmc.devlaunchinjector.Main"))
        assertTrue(cmd.contains("-Xmx3072M"))
        assertTrue(cmd.contains("-XX:+UseZGC"))
        assertTrue(cmd.contains("-Dfabric.development=true"))
    }

    @Test
    fun `buildSpawnSpec strips sensitive tokens, debugger flags, and interop environment variables`() {
        val snapshot = createLoomSnapshot()
        val slotDir = snapshot.primaryGameDir.resolve("split/alt-1")
        val spec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 43210,
            linkSecret = TEST_LINK_SECRET,
            initialUsername = "AltScout",
            heapMb = 3072,
            initialSize = 756 to 900,
        )

        val cmd = spec.command
        assertFalse(cmd.any { it.startsWith("-Xmx") && it != "-Xmx3072M" })
        assertFalse(cmd.any { it.startsWith("-Xms") })
        assertFalse(cmd.any { it.startsWith("-agentlib:jdwp") })
        assertFalse(cmd.any { it.startsWith("-Dnet.ccbluex.liquidbounce.interop.") })
        assertFalse(cmd.any { it.startsWith("-Dmeteorbounce.mcp") })

        val forbiddenFlags = listOf(
            "--accessToken",
            "--uuid",
            "--xuid",
            "--clientId",
            "--userProperties",
            "--profileProperties",
            "--quickPlayMultiplayer",
            "--fullscreen",
        )
        for (flag in forbiddenFlags) {
            assertFalse(cmd.any { it == flag || it.startsWith("$flag=") }, "Should strip $flag")
        }
        assertFalse(cmd.any { it.contains("super-secret-token") })
        assertFalse(cmd.any { it.contains("PrimaryPlayer") })
        assertFalse(cmd.any { it.contains("play.example.com") })
        assertFalse(cmd.any { it.contains(TEST_LINK_SECRET) }, "Link secret must never appear in CLI args")

        assertEquals("SECONDARY", spec.environment["MB_SPLIT_ROLE"])
        assertEquals("alt-1", spec.environment["MB_SPLIT_SLOT"])
        assertEquals("43210", spec.environment["MB_SPLIT_PRIMARY_PORT"])
        assertEquals(TEST_LINK_SECRET, spec.environment["MB_SPLIT_LINK_SECRET"])
        assertEquals("/usr/bin:/bin", spec.environment["PATH"])
        assertFalse(spec.environment.keys.any { it.startsWith("LB_INTEROP_") })
        assertFalse(spec.environment.keys.any { it.startsWith("METEORBOUNCE_MCP") })
        assertFalse(spec.environment.containsKey("FRANKENSTEIN_BRIDGE_PUBLISH"))
    }

    @Test
    fun `buildSpawnSpec handles packaged KnotClient and clamps heap bounds`() {
        val primaryGameDir = Path.of("/tmp/mc-prod")
        val slotDir = primaryGameDir.resolve("split/alt-1")

        val snapshot = HostJvmSnapshot(
            javaExecutable = "/usr/bin/java",
            jvmArgs = listOf("-Xmx8G", "-XX:+UseG1GC"),
            classPath = "/opt/mc/fabric-loader.jar:/opt/mc/intermediary.jar",
            mainClassOrJar = "net.fabricmc.loader.impl.launch.knot.KnotClient",
            isJarLaunch = false,
            gameArgs = listOf(
                "--version",
                "26.2",
                "--accessToken=inline-secret",
                "--username",
                "MainAccount",
            ),
            environment = emptyMap(),
            primaryGameDir = primaryGameDir,
            primaryAssetsDir = null,
            primaryMcefLibrariesDir = null,
        )

        val lowHeapSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 50001,
            linkSecret = "secret-token-xyz",
            initialUsername = "WorkerTwo",
            heapMb = 512,
            initialSize = null,
        )

        assertTrue(lowHeapSpec.command.contains("net.fabricmc.loader.impl.launch.knot.KnotClient"))
        assertTrue(lowHeapSpec.command.contains("-Xmx1536M"))
        assertFalse(lowHeapSpec.command.any { it.startsWith("-Dnet.ccbluex.liquidbounce.browser.libraries=") })
        assertFalse(lowHeapSpec.command.contains("--width"))
        assertFalse(lowHeapSpec.command.contains("--height"))
        assertEquals("WorkerTwo", argValue(lowHeapSpec.command, "--username"))

        val highHeapSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 50001,
            linkSecret = "secret-token-xyz",
            initialUsername = "WorkerTwo",
            heapMb = 32768,
            initialSize = null,
        )
        assertTrue(highHeapSpec.command.contains("-Xmx12288M"))
        assertFalse(
            lowHeapSpec.command.any { it.startsWith("-Dfabric.modsFolder=") },
            "Must omit -Dfabric.modsFolder when mods directory does not exist",
        )
    }

    @Test
    fun `buildSpawnSpec preserves existing -Dfabric_modsFolder flag without duplicating`(@TempDir tempDir: Path) {
        val gameDir = Files.createDirectories(tempDir.resolve("mc"))
        Files.createDirectories(gameDir.resolve("mods"))
        val customModsFlag = "-Dfabric.modsFolder=/opt/custom-mods"
        val snapshot = createLoomSnapshot(gameDir).copy(
            jvmArgs = LOOM_JVM_ARGS + customModsFlag,
        )
        val spec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = gameDir.resolve("split/alt-1"),
            primaryPort = 43210,
            linkSecret = TEST_LINK_SECRET,
            initialUsername = "AltScout",
            heapMb = 3072,
        )
        val modsFlags = spec.command.filter { it.startsWith("-Dfabric.modsFolder=") }
        assertEquals(listOf(customModsFlag), modsFlags)
    }

    @Test
    fun `prepareSlotDirectory rejects invalid and path-traversal slotIds`(@TempDir tempDir: Path) {
        val invalidSlotIds = listOf("../evil", "a/b", "", "   ", "ALT_UPPER", "slot-id-exceeding-twenty-five-chars")
        for (slotId in invalidSlotIds) {
            assertThrows(IllegalArgumentException::class.java) {
                SplitProfileIsolator.prepareSlotDirectory(tempDir, slotId)
            }
        }
    }

    @Test
    fun `prepareSlotDirectory seeds options and servers while isolating secrets`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("options.txt"),
            "version:4325\nguiScale:3\npauseOnLostFocus:true\nkey_key.attack:key.mouse.left\n",
        )
        Files.write(tempDir.resolve("servers.dat"), byteArrayOf(0x0A, 0x00, 0x00))

        val p1Accounts = tempDir.resolve("Meteor Bounce/accounts.json")
        Files.createDirectories(p1Accounts.parent)
        Files.writeString(p1Accounts, "{\"accounts\":[{\"token\":\"secret\"}]}")
        val p1AuthDir = tempDir.resolve("Meteor Bounce/auth")
        Files.createDirectories(p1AuthDir)
        Files.writeString(p1AuthDir.resolve("vault.dat"), "sensitive-vault-data")

        val slotDir = SplitProfileIsolator.prepareSlotDirectory(tempDir, "alt-1", seedServersDat = true)
        assertEquals(tempDir.resolve("split/alt-1"), slotDir)
        assertTrue(Files.isDirectory(slotDir))
        assertTrue(Files.isDirectory(slotDir.resolve("logs")))

        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            val expectedPerms = setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            )
            assertEquals(expectedPerms, Files.getPosixFilePermissions(slotDir))
        }

        val seededOptions = Files.readAllLines(slotDir.resolve("options.txt"))
        assertTrue(seededOptions.contains("pauseOnLostFocus:false"))
        assertFalse(seededOptions.contains("pauseOnLostFocus:true"))
        assertTrue(seededOptions.contains("guiScale:3"))
        assertTrue(seededOptions.contains("key_key.attack:key.mouse.left"))

        assertTrue(Files.isRegularFile(slotDir.resolve("servers.dat")))
        assertFalse(Files.exists(slotDir.resolve("Meteor Bounce/accounts.json")))
        assertFalse(Files.exists(slotDir.resolve("Meteor Bounce/auth")))
        assertFalse(Files.exists(slotDir.resolve("Meteor Bounce")))

        val slot2 = SplitProfileIsolator.prepareSlotDirectory(tempDir, "alt-2", seedServersDat = false)
        assertFalse(Files.exists(slot2.resolve("servers.dat")))
        assertTrue(Files.readAllLines(slot2.resolve("options.txt")).contains("pauseOnLostFocus:false"))
    }

    @Test
    fun `wipeSplitClientArtifacts removes client directories while preserving saves and screenshots`(
        @TempDir tempDir: Path,
    ) {
        val slotDir = SplitProfileIsolator.prepareSlotDirectory(tempDir, "alt-1")

        val mbDir = slotDir.resolve("Meteor Bounce/config")
        val meteorDir = slotDir.resolve("meteor-client")
        val wurstDir = slotDir.resolve("wurst")
        val logsDir = slotDir.resolve("logs")
        val savesDir = slotDir.resolve("saves/MyWorld")
        val screenshotsDir = slotDir.resolve("screenshots")

        listOf(mbDir, meteorDir, wurstDir, logsDir, savesDir, screenshotsDir).forEach {
            Files.createDirectories(it)
        }
        Files.writeString(mbDir.resolve("modules.json"), "{}")
        Files.writeString(meteorDir.resolve("config.json"), "{}")
        Files.writeString(wurstDir.resolve("settings.json"), "{}")
        Files.writeString(logsDir.resolve("latest.log"), "client log")
        Files.writeString(savesDir.resolve("level.dat"), "world-data")
        Files.writeString(screenshotsDir.resolve("shot.png"), "png-data")

        SplitProfileIsolator.wipeSplitClientArtifacts(tempDir)

        assertFalse(Files.exists(slotDir.resolve("Meteor Bounce")))
        assertFalse(Files.exists(slotDir.resolve("meteor-client")))
        assertFalse(Files.exists(slotDir.resolve("wurst")))
        assertFalse(Files.exists(slotDir.resolve("logs")))

        assertTrue(Files.isRegularFile(savesDir.resolve("level.dat")))
        assertTrue(Files.isRegularFile(screenshotsDir.resolve("shot.png")))
        assertTrue(Files.isRegularFile(slotDir.resolve("options.txt")))
    }

    @Test
    fun `buildSpawnSpec supports jar launches and HostJvmSnapshot captureCurrent populates fields`(
        @TempDir tempDir: Path,
    ) {
        val jarSnapshot = HostJvmSnapshot(
            javaExecutable = "/usr/bin/java",
            jvmArgs = listOf("-Xmx2G"),
            classPath = "/ignored/classpath.jar",
            mainClassOrJar = "/opt/launcher/fabric server.jar",
            isJarLaunch = true,
            gameArgs = listOf("--assetsDir=/old/assets", "--version", "26.2"),
            environment = emptyMap(),
            primaryGameDir = tempDir,
            primaryAssetsDir = tempDir.resolve("shared assets"),
            primaryMcefLibrariesDir = null,
        )

        val jarSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = jarSnapshot,
            slotDir = tempDir.resolve("split/alt-1"),
            primaryPort = 40000,
            linkSecret = "jar-secret",
            initialUsername = "JarAlt",
            heapMb = 2048,
        )

        assertEquals("/opt/launcher/fabric server.jar", argValue(jarSpec.command, "-jar"))
        assertFalse(jarSpec.command.contains("-cp"))
        assertEquals(tempDir.resolve("shared assets").toString(), argValue(jarSpec.command, "--assetsDir"))
        assertTrue(jarSpec.command.contains("-Xmx2048M"))
        assertFalse(jarSpec.command.any { it == "--assetsDir=/old/assets" })

        val captured = HostJvmSnapshot.captureCurrent(
            primaryGameDir = tempDir,
            primaryAssetsDir = tempDir.resolve("assets"),
            primaryMcefLibrariesDir = tempDir.resolve("mcef"),
        )
        assertTrue(captured.javaExecutable.isNotBlank())
        assertEquals(tempDir, captured.primaryGameDir)
        assertEquals(tempDir.resolve("assets"), captured.primaryAssetsDir)
        assertEquals(tempDir.resolve("mcef"), captured.primaryMcefLibrariesDir)

        val defaultLaunch = SplitLaunchRequest()
        assertEquals("alt-1", defaultLaunch.slotId)
        assertEquals(SplitLayout.SIDE_BY_SIDE_50_50, defaultLaunch.layout)
        assertEquals(3072, defaultLaunch.secondaryHeapMb)
        assertEquals(SplitAccountMode.CRACKED, defaultLaunch.accountMode)
    }

    @Test
    fun `parseMainAndGameArgs handles module flags, argfiles, and Loom main class in processArgs`() {
        val processArgs = arrayOf(
            "-Xmx4G",
            "--add-opens",
            "java.base/java.lang=ALL-UNNAMED",
            "--add-exports",
            "java.base/sun.nio.ch=ALL-UNNAMED",
            "--enable-native-access",
            "ALL-UNNAMED",
            "-cp",
            "/Users/sk/dev/loom/fabric.jar",
            "@/tmp/gradle-argfile.txt",
            "net.fabricmc.devlaunchinjector.Main",
            "--gameDir",
            "/Users/sk/Library/Application Support/minecraft",
            "--username",
            "PrimaryPlayer",
        )
        val sunJavaCmd =
            "net.fabricmc.devlaunchinjector.Main --gameDir /Users/sk/Library/Application Support/minecraft"

        val (mainClass, isJar, gameArgs) = parseMainAndGameArgs(sunJavaCmd, processArgs)

        assertEquals("net.fabricmc.devlaunchinjector.Main", mainClass)
        assertFalse(isJar)
        assertEquals(
            listOf("--gameDir", "/Users/sk/Library/Application Support/minecraft", "--username", "PrimaryPlayer"),
            gameArgs,
        )
    }

    @Test
    fun `parseMainAndGameArgs uses sunJavaCommand hint and supports jar and argfile launches`() {
        val unknownFlagArgs = arrayOf(
            "--add-opens",
            "java.base/java.lang=ALL-UNNAMED",
            "--custom-jvm-opt",
            "some-opt-value",
            "net.fabricmc.devlaunchinjector.Main",
            "--version",
            "26.2",
        )
        val (hintMain, hintJar, hintGameArgs) = parseMainAndGameArgs(
            "net.fabricmc.devlaunchinjector.Main --version 26.2",
            unknownFlagArgs,
        )
        assertEquals("net.fabricmc.devlaunchinjector.Main", hintMain)
        assertFalse(hintJar)
        assertEquals(listOf("--version", "26.2"), hintGameArgs)

        val jarArgs = arrayOf(
            "--add-opens",
            "java.base/java.lang=ALL-UNNAMED",
            "@/tmp/gradle-argfile.txt",
            "-jar",
            "/opt/my launcher/fabric server.jar",
            "--gameDir",
            "/Users/sk/Library/Application Support/minecraft",
        )
        val (jarPath, isJar, jarGameArgs) = parseMainAndGameArgs(
            "/opt/my launcher/fabric server.jar --gameDir /Users/sk/Library/Application Support/minecraft",
            jarArgs,
        )
        assertEquals("/opt/my launcher/fabric server.jar", jarPath)
        assertTrue(isJar)
        assertEquals(listOf("--gameDir", "/Users/sk/Library/Application Support/minecraft"), jarGameArgs)

        val argfileOnlyArgs = arrayOf("@/tmp/all-flags-and-main.argfile", "--version", "26.2")
        val (fallbackMain, fallbackJar, fallbackGameArgs) = parseMainAndGameArgs(
            "net.fabricmc.loader.impl.launch.knot.KnotClient --version 26.2",
            argfileOnlyArgs,
        )
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", fallbackMain)
        assertFalse(fallbackJar)
        assertEquals(listOf("--version", "26.2"), fallbackGameArgs)
    }

    @Test
    fun `buildSpawnSpec injects -XstartOnFirstThread on macOS and strips JAVA_STARTED_ON_FIRST_THREAD env`() {
        val snapshot = createLoomSnapshot().copy(
            environment = LOOM_ENV + mapOf(
                "JAVA_STARTED_ON_FIRST_THREAD_12345" to "1",
                "APP_ICON_12345" to "/tmp/icon.icns",
            ),
        )
        val slotDir = snapshot.primaryGameDir.resolve("split/alt-1")

        val macSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 43210,
            linkSecret = TEST_LINK_SECRET,
            initialUsername = "AltScout",
            heapMb = 2048,
            isMacOs = true,
        )
        assertEquals(1, macSpec.command.count { it == "-XstartOnFirstThread" })
        assertFalse(macSpec.environment.keys.any { it.startsWith("JAVA_STARTED_ON_FIRST_THREAD_") })
        assertFalse(macSpec.environment.keys.any { it.startsWith("APP_ICON_") })

        val linuxSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = snapshot,
            slotDir = slotDir,
            primaryPort = 43210,
            linkSecret = TEST_LINK_SECRET,
            initialUsername = "AltScout",
            heapMb = 2048,
            isMacOs = false,
        )
        assertFalse(linuxSpec.command.contains("-XstartOnFirstThread"))
    }

    private fun createLoomSnapshot(
        primaryGameDir: Path = Path.of("/Users/sk/Library/Application Support/minecraft"),
    ): HostJvmSnapshot {
        val assetsDir = primaryGameDir.resolve("assets")
        val mcefLibs = primaryGameDir.resolve("Meteor Bounce/mcef/libraries")

        return HostJvmSnapshot(
            javaExecutable = "/Library/Java/JavaVirtualMachines/jdk-25/Contents/Home/bin/java",
            jvmArgs = listOf(
                "-Xmx4G",
                "-Xms512M",
                "-XX:+UseZGC",
                "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005",
                "-Djava.library.path=$primaryGameDir/natives",
                "-Dnet.ccbluex.liquidbounce.interop.port=15000",
                "-Dnet.ccbluex.liquidbounce.interop.authCode=secret-lb-code",
                "-Dmeteorbounce.mcp=true",
                "-Dmeteorbounce.mcp.token=secret-mcp-token",
                "-Dfabric.development=true",
            ),
            classPath = "/Users/sk/dev/loom/fabric.jar:/Users/sk/dev/loom/mods.jar",
            mainClassOrJar = "net.fabricmc.devlaunchinjector.Main",
            isJarLaunch = false,
            gameArgs = loomGameArgs(primaryGameDir, assetsDir),
            environment = LOOM_ENV,
            primaryGameDir = primaryGameDir,
            primaryAssetsDir = assetsDir,
            primaryMcefLibrariesDir = mcefLibs,
        )
    }

    private fun loomGameArgs(primaryGameDir: Path, assetsDir: Path): List<String> = listOf(
        "--version", "26.2",
        "--gameDir", primaryGameDir.toString(),
        "--assetsDir", assetsDir.toString(),
        "--assetIndex", "26",
        "--username", "PrimaryPlayer",
        "--accessToken", "super-secret-token-1",
        "--accessToken=super-secret-token-2",
        "--uuid", "11111111-2222-3333-4444-555555555555",
        "--xuid=999999",
        "--clientId", "client-123",
        "--userProperties", "{}",
        "--profileProperties={\"textures\":[]}",
        "--quickPlayMultiplayer", "play.example.com:25565",
        "--fullscreen",
        "--width", "1920",
        "--height", "1080",
    )

    private fun argValue(args: List<String>, flag: String): String? {
        val index = args.indexOf(flag)
        assertNotEquals(-1, index, "Expected flag $flag in $args")
        return args.getOrNull(index + 1)
    }

    companion object {
        private const val TEST_LINK_SECRET = "aB3dE5fG7hI9jK1lM3nO5pQ7rS9tU1vW3xY5zA7bC9dE"

        private val LOOM_JVM_ARGS = listOf(
            "-Xmx4G",
            "-Xms512M",
            "-XX:+UseZGC",
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005",
            "-Djava.library.path=/Users/sk/Library/Application Support/minecraft/natives",
            "-Dnet.ccbluex.liquidbounce.interop.port=15000",
            "-Dnet.ccbluex.liquidbounce.interop.authCode=secret-lb-code",
            "-Dmeteorbounce.mcp=true",
            "-Dmeteorbounce.mcp.token=secret-mcp-token",
            "-Dfabric.development=true",
        )

        private val LOOM_ENV = mapOf(
            "PATH" to "/usr/bin:/bin",
            "LB_INTEROP_PORT" to "15000",
            "LB_INTEROP_AUTH_CODE" to "secret-lb-code",
            "LB_INTEROP_SKIP" to "false",
            "METEORBOUNCE_MCP" to "true",
            "METEORBOUNCE_MCP_TOKEN" to "secret-mcp-token",
            "FRANKENSTEIN_BRIDGE_PUBLISH" to "true",
        )
    }
}
