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
package net.ccbluex.liquidbounce.frankenstein.companions

import com.google.gson.Gson
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.event.EventHook
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.CompanionModsProgressEvent
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val TEST_MC_VERSION = "26.2"

internal class CompanionModManagerTest {

    private val previousDestructed = SelfDestruct.isDestructed
    private val previousDisableProp = System.getProperty(CompanionModManager.DISABLE_PROPERTY)
    private val previousLauncherBrand = System.getProperty("minecraft.launcher.brand")
    private lateinit var server: FakeCompanionModrinthServer

    @BeforeEach
    fun setUp() {
        SelfDestruct.isDestructed = false
        CompanionModManager.restartRequired = false
        System.clearProperty(CompanionModManager.DISABLE_PROPERTY)
        System.clearProperty("minecraft.launcher.brand")
        server = FakeCompanionModrinthServer()
    }

    @AfterEach
    fun tearDown() {
        server.close()
        SelfDestruct.isDestructed = previousDestructed
        CompanionModManager.restartRequired = false
        restoreProperty(CompanionModManager.DISABLE_PROPERTY, previousDisableProp)
        restoreProperty("minecraft.launcher.brand", previousLauncherBrand)
    }

    @Test
    fun `fresh install verifies SHA-512, promotes JAR, updates state, and emits progress`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val jarBytes = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val jarSha512 = sha512Hex(jarBytes)
        server.registerProjectJar("AANobbMI", "vSodium065", "0.6.5", "sodium-0.6.5.jar", jarBytes, jarSha512)

        assertTrue(CompanionModManager.shouldPromptInitialSetup(harness.stateFile))
        assertEquals(CompanionModsProgressEvent::class.java, EventManager.eventClassByName("companionModsProgress"))

        val listener = object : EventListener {}
        val events = CopyOnWriteArrayList<CompanionModsProgressEvent>()
        EventManager.registerEventHook(
            CompanionModsProgressEvent::class.java,
            EventHook<CompanionModsProgressEvent>(listener) { events.add(it) },
        )

        try {
            val batch = harness.install(
                projectIds = listOf("AANobbMI"),
                markSetupCompleted = true,
                loadedFabricModIds = setOf("fabric-api", "liquidbounce"),
            )

            assertTrue(batch.unresolvedErrors.isEmpty())
            assertTrue(batch.restartRequired && CompanionModManager.restartRequired)
            assertEquals("installed", batch.results.single().status)
            assertArrayEquals(jarBytes, Files.readAllBytes(harness.modsDir.resolve("sodium-0.6.5.jar")))
            assertNoPartFiles(harness.modsDir)

            val state = CompanionModManager.loadState(harness.stateFile)
            assertTrue(state.setupCompleted && state.setupCompletedAt != null)
            val entry = state.managed["AANobbMI"]!!
            assertEquals("sodium", entry.fabricModId)
            assertEquals("sodium-0.6.5.jar", entry.fileName)
            assertEquals(jarSha512, entry.sha512)
            assertFalse(CompanionModManager.shouldPromptInitialSetup(harness.stateFile))
            assertTrue(events.any { it.phase == "downloading" } && events.any { it.phase == "completed" })
        } finally {
            EventManager.unregisterEventHandler(listener)
        }
    }

    @Test
    fun `tampered SHA-512 deletes part and returns failed`(@TempDir tempDir: Path) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val validJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val tamperedJar = validJar.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        server.registerProjectJar("AANobbMI", "vBadHash", "0.6.5", "sodium-bad.jar", tamperedJar, sha512Hex(validJar))

        val batch = harness.install(listOf("AANobbMI"))
        assertEquals("failed", batch.results.single().status)
        assertFalse(batch.restartRequired)
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-bad.jar")))
        assertNoPartFiles(harness.modsDir)
        assertTrue(CompanionModManager.loadState(harness.stateFile).managed.isEmpty())
    }

    @Test
    fun `payload exceeding MAX_COMPANION_JAR_BYTES deletes part and returns failed`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val streamPlan = singleFilePlan(
            projectId = "AANobbMI",
            slug = "sodium",
            name = "Sodium",
            fabricModId = "sodium",
            fileName = "sodium-huge.jar",
            sha512 = "a".repeat(128),
            sizeBytes = CompanionModManager.MAX_COMPANION_JAR_BYTES,
        )
        val oversizedBatch = harness.install(
            projectIds = listOf("AANobbMI"),
            planOverride = streamPlan,
            downloadStreamProvider = { ZeroFillInputStream(CompanionModManager.MAX_COMPANION_JAR_BYTES + 4096L) },
        )
        assertEquals("failed", oversizedBatch.results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-huge.jar")))
        assertNoPartFiles(harness.modsDir)

        val metaPlan = singleFilePlan(
            projectId = "AANobbMI",
            slug = "sodium",
            name = "Sodium",
            fabricModId = "sodium",
            fileName = "sodium-over.jar",
            sha512 = "a".repeat(128),
            sizeBytes = CompanionModManager.MAX_COMPANION_JAR_BYTES + 1L,
        )
        assertEquals("failed", harness.install(listOf("AANobbMI"), planOverride = metaPlan).results.single().status)
    }

    @Test
    fun `local fabric mod json blocks externally loaded root mod IDs`(@TempDir tempDir: Path) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val externalJar = buildMinimalFabricJar(modId = "custom-external-mod", version = "1.0.0")
        server.registerProject("extProj1", "custom-external", "Custom External", listOf("fabric"))
        server.registerProjectJar("extProj1", "vExt1", "1.0.0", "custom-external.jar", externalJar, sha512Hex(externalJar))

        val batch = harness.install(listOf("extProj1"), loadedFabricModIds = setOf("custom-external-mod"))
        assertEquals("already_installed_externally", batch.results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("custom-external.jar")))
        assertNoPartFiles(harness.modsDir)
    }

    @Test
    fun `local fabric mod json rejects bundled root and nested META-INF jars`(@TempDir tempDir: Path) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)

        val bundledRootJar = buildMinimalFabricJar(modId = "fabric-api", version = "0.100.0")
        server.registerProject("sneakyProj1", "sneaky-one", "Sneaky One", listOf("fabric"))
        server.registerProjectJar("sneakyProj1", "vS1", "0.100.0", "sneaky-fapi.jar", bundledRootJar, sha512Hex(bundledRootJar))
        assertEquals("failed", harness.install(listOf("sneakyProj1")).results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("sneaky-fapi.jar")))

        val nestedBundledJar = buildMinimalFabricJar(
            modId = "innocent-mod",
            version = "1.2.0",
            nestedJars = mapOf("META-INF/jars/fabric-api-nested.jar" to bundledRootJar),
        )
        val inspected = CompanionJarInspector.inspectJar(
            tempDir.resolve("inspect-nested.jar").also { Files.write(it, nestedBundledJar) },
        )
        assertEquals("innocent-mod", inspected.rootModId)
        assertTrue("fabric-api" in inspected.nestedModIds)

        server.registerProject("sneakyProj2", "innocent-mod", "Innocent Mod", listOf("fabric"))
        server.registerProjectJar("sneakyProj2", "vS2", "1.2.0", "innocent-mod.jar", nestedBundledJar, sha512Hex(nestedBundledJar))
        assertEquals("failed", harness.install(listOf("sneakyProj2")).results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("innocent-mod.jar")))
    }

    @Test
    fun `nested JARs with dot-slash, leading-slash, backslash, or declared jars paths are inspected and blocked`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val dotSlashFapi = buildMinimalFabricJar(modId = "fabric-api", version = "0.100.0")
        val slashFapi = buildMinimalFabricJar(modId = "liquidbounce", version = "1.0.0")
        val backslashDep = buildMinimalFabricJar(modId = "baritone-meteor", version = "1.0.0")
        val declaredFapi = buildMinimalFabricJar(modId = "fabric-language-kotlin", version = "1.12.0")

        val trickyJar = buildMinimalFabricJar(
            modId = "tricky-mod",
            version = "1.0.0",
            declaredJars = listOf("./META-INF/custom/declared-flk.jar"),
            nestedJars = mapOf(
                "./META-INF/jars/fabric-api.jar" to dotSlashFapi,
                "/META-INF/jars/liquidbounce.jar" to slashFapi,
                "META-INF\\jars\\baritone.jar" to backslashDep,
                "./META-INF/custom/declared-flk.jar" to declaredFapi,
            ),
        )
        val inspected = CompanionJarInspector.inspectJar(
            tempDir.resolve("tricky.jar").also { Files.write(it, trickyJar) },
        )
        assertEquals("tricky-mod", inspected.rootModId)
        assertEquals(
            setOf("fabric-api", "liquidbounce", "baritone-meteor", "fabric-language-kotlin"),
            inspected.nestedModIds,
        )

        server.registerProject("trickyProj", "tricky-mod", "Tricky Mod", listOf("fabric"))
        server.registerProjectJar("trickyProj", "vTricky", "1.0.0", "tricky-mod.jar", trickyJar, sha512Hex(trickyJar))
        assertEquals("failed", harness.install(listOf("trickyProj")).results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("tricky-mod.jar")))
    }

    @Test
    fun `CompanionJarInspector rejects corrupt archives, bad nested jars, and oversized fabric mod json`(
        @TempDir tempDir: Path,
    ) {
        val notAZip = tempDir.resolve("not-a-zip.jar").also { Files.writeString(it, "definitely-not-a-jar") }
        assertThrows(IOException::class.java) { CompanionJarInspector.inspectJar(notAZip) }

        val oversizedJsonJar = tempDir.resolve("oversized-fmj.jar")
        ZipOutputStream(Files.newOutputStream(oversizedJsonJar)).use { zos ->
            zos.putNextEntry(ZipEntry("fabric.mod.json"))
            zos.write(ByteArray(CompanionJarInspector.MAX_FABRIC_MOD_JSON_BYTES + 128) { ' '.code.toByte() })
            zos.closeEntry()
        }
        assertThrows(IOException::class.java) { CompanionJarInspector.inspectJar(oversizedJsonJar) }

        val badNestedJar = buildMinimalFabricJar(
            modId = "outer-mod",
            version = "1.0.0",
            nestedJars = mapOf("META-INF/jars/corrupt.jar" to "not-a-nested-zip".toByteArray(StandardCharsets.UTF_8)),
        )
        val badNestedPath = tempDir.resolve("bad-nested.jar").also { Files.write(it, badNestedJar) }
        assertThrows(IOException::class.java) { CompanionJarInspector.inspectJar(badNestedPath) }
    }

    @Test
    fun `Review Focus 3 - unsafe filenames including traversal and meteorbounce prefix are rejected`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val validJar = buildMinimalFabricJar(modId = "evil", version = "1.0.0")
        val validSha = sha512Hex(validJar)
        val badNames = listOf(
            "../evil.jar",
            "..\\evil.jar",
            "sub/evil.jar",
            "meteorbounce-0.99.jar",
            "METEORBOUNCE-1.0.jar",
            "has space.jar",
            ".hidden.jar",
        )
        for (badName in badNames) {
            assertFalse(CompanionModManager.isSafeCompanionJarFileName(badName), "Must reject: $badName")
            val plan = singleFilePlan("badFileProj", "bad-file", "Bad File", "evil", badName, validSha, validJar.size.toLong())
            val batch = harness.install(listOf("badFileProj"), planOverride = plan, downloadStreamProvider = { validJar.inputStream() })
            assertEquals("failed", batch.results.single().status, "Install must fail for $badName")
        }
        assertFalse(Files.exists(tempDir.resolve("evil.jar")))
        assertFalse(Files.exists(harness.modsDir.resolve("meteorbounce-0.99.jar")))
    }

    @Test
    fun `Review Focus 3 - symlinked target inside mods is rejected without modifying victim`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        Files.createDirectories(harness.modsDir)
        val externalDir = tempDir.resolve("external").also { Files.createDirectories(it) }
        val victimJar = externalDir.resolve("victim.jar").also { Files.writeString(it, "untouched-victim") }
        val symlinkTarget = harness.modsDir.resolve("sodium-0.6.5.jar")
        Files.createSymbolicLink(symlinkTarget, victimJar)

        val sodiumJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        server.registerProjectJar("AANobbMI", "vSodiumSym", "0.6.5", "sodium-0.6.5.jar", sodiumJar, sha512Hex(sodiumJar))

        val batch = harness.install(listOf("AANobbMI"))
        assertEquals("failed", batch.results.single().status)
        assertTrue(Files.isSymbolicLink(symlinkTarget))
        assertEquals("untouched-victim", Files.readString(victimJar))
        assertNoPartFiles(harness.modsDir)
    }

    @Test
    fun `Review Focus 3 - symlinked staging dir is rejected on locked update without modifying target`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        Files.createDirectories(harness.modsDir)
        val externalDir = tempDir.resolve("external").also { Files.createDirectories(it) }

        val oldSodium = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val oldFile = harness.modsDir.resolve("sodium-0.6.5.jar").also { Files.write(it, oldSodium) }
        writeSeedState(harness.stateFile, mapOf("AANobbMI" to seedSodiumEntry("0.6.5", "sodium-0.6.5.jar", sha512Hex(oldSodium))))

        val newSodium = buildMinimalFabricJar(modId = "sodium", version = "0.6.6")
        server.registerProjectJar("AANobbMI", "vSodium066", "0.6.6", "sodium-0.6.6.jar", newSodium, sha512Hex(newSodium))
        Files.createSymbolicLink(harness.modsDir.resolve(CompanionModManager.STAGING_DIR_NAME), externalDir)

        val batch = harness.install(
            projectIds = listOf("AANobbMI"),
            loadedFabricModIds = setOf("sodium"),
            deleteOldJar = { throw IOException("Windows file lock simulated") },
        )
        assertEquals("failed", batch.results.single().status)
        assertFalse(Files.exists(externalDir.resolve("sodium-0.6.6.jar")))
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-0.6.6.jar")))
        assertTrue(Files.exists(oldFile))
        assertEquals("sodium-0.6.5.jar", CompanionModManager.loadState(harness.stateFile).managed["AANobbMI"]?.fileName)
    }

    @Test
    fun `POSIX update deletes old JAR first, moves new JAR into mods, and updates state`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        Files.createDirectories(harness.modsDir)
        val oldJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val oldPath = harness.modsDir.resolve("sodium-0.6.5.jar").also { Files.write(it, oldJar) }
        val seeded = seedSodiumEntry("0.6.5", "sodium-0.6.5.jar", sha512Hex(oldJar), requiredBy = setOf("YL57xq9U"))
        writeSeedState(harness.stateFile, mapOf("AANobbMI" to seeded))

        val newJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.6")
        val newSha = sha512Hex(newJar)
        server.registerProjectJar("AANobbMI", "vSodium066", "0.6.6", "sodium-0.6.6.jar", newJar, newSha)

        val newExistsAtDeleteTime = AtomicBoolean(true)
        val batch = harness.install(
            projectIds = listOf("AANobbMI"),
            loadedFabricModIds = setOf("sodium"),
            deleteOldJar = { target ->
                newExistsAtDeleteTime.set(Files.exists(harness.modsDir.resolve("sodium-0.6.6.jar")))
                Files.deleteIfExists(target)
            },
        )

        val res = batch.results.single()
        assertEquals("installed", res.status)
        assertEquals("sodium-0.6.6.jar", res.fileName)
        assertEquals("sodium-0.6.5.jar", res.oldFileName)
        assertFalse(newExistsAtDeleteTime.get(), "Old JAR must be deleted before new JAR is placed in mods/")
        assertFalse(Files.exists(oldPath))
        assertArrayEquals(newJar, Files.readAllBytes(harness.modsDir.resolve("sodium-0.6.6.jar")))

        val updated = CompanionModManager.loadState(harness.stateFile).managed["AANobbMI"]!!
        assertEquals("sodium-0.6.6.jar", updated.fileName)
        assertEquals(newSha, updated.sha512)
        assertEquals(setOf("YL57xq9U"), updated.requiredBy)
        assertTrue(CompanionModManager.restartRequired)
    }

    @Test
    fun `Review Focus 4 - Windows locked-JAR update stages update without duplicating mod in mods directory`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        Files.createDirectories(harness.modsDir)
        val oldJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val oldPath = harness.modsDir.resolve("sodium-0.6.5.jar").also { Files.write(it, oldJar) }
        writeSeedState(harness.stateFile, mapOf("AANobbMI" to seedSodiumEntry("0.6.5", "sodium-0.6.5.jar", sha512Hex(oldJar))))

        val newJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.6")
        server.registerProjectJar("AANobbMI", "vSodium066", "0.6.6", "sodium-0.6.6.jar", newJar, sha512Hex(newJar))

        val batch = harness.install(
            projectIds = listOf("AANobbMI"),
            loadedFabricModIds = setOf("sodium"),
            deleteOldJar = { throw IOException("Windows file lock simulated") },
        )

        val res = batch.results.single()
        assertEquals("manual_swap_required", res.status)
        assertEquals("sodium-0.6.5.jar", res.oldFileName)
        assertEquals("sodium-0.6.6.jar", res.fileName)
        assertTrue(Files.exists(oldPath))
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-0.6.6.jar")))
        val stagedJar = harness.modsDir.resolve(CompanionModManager.STAGING_DIR_NAME).resolve("sodium-0.6.6.jar")
        assertArrayEquals(newJar, Files.readAllBytes(stagedJar))

        val entryAfter = CompanionModManager.loadState(harness.stateFile).managed["AANobbMI"]!!
        assertEquals("sodium-0.6.5.jar", entryAfter.fileName)
        assertEquals("vSodium065", entryAfter.versionId)
    }

    @Test
    fun `remove refuses unmanaged JARs`(@TempDir tempDir: Path) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        Files.createDirectories(harness.modsDir)
        val unmanagedJar = harness.modsDir.resolve("user-dropped.jar").also { Files.writeString(it, "user-mod") }

        assertEquals("failed", harness.remove("unmanagedProj").status)
        assertTrue(Files.exists(unmanagedJar))
    }

    @Test
    fun `remove warns on dependents unless force is true`(@TempDir tempDir: Path) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        registerIrisAndSodium(server)

        harness.install(listOf("AANobbMI"))
        harness.install(listOf("YL57xq9U"))

        val warning = harness.remove("AANobbMI", force = false, loadedFabricModIds = setOf("sodium", "iris"))
        assertEquals("dependency_warning", warning.status)
        assertTrue(warning.dependents.any { it.contains("Iris", ignoreCase = true) })
        assertTrue(Files.exists(harness.modsDir.resolve("sodium-0.6.5.jar")))

        val forced = harness.remove("AANobbMI", force = true, loadedFabricModIds = setOf("sodium", "iris"))
        assertEquals("removed", forced.status)
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-0.6.5.jar")))
        assertNull(CompanionModManager.loadState(harness.stateFile).managed["AANobbMI"])
    }

    @Test
    fun `Review Focus 4 - locked remove returns manual_remove_required and preserves manifest entry`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        registerIrisAndSodium(server)
        harness.install(listOf("YL57xq9U"))

        val locked = harness.remove(
            projectId = "YL57xq9U",
            loadedFabricModIds = setOf("iris"),
            deleteJar = { throw IOException("Windows file lock simulated") },
        )
        assertEquals("manual_remove_required", locked.status)
        assertEquals("iris-1.8.0.jar", locked.fileName)
        assertTrue(Files.exists(harness.modsDir.resolve("iris-1.8.0.jar")))
        assertNotNull(CompanionModManager.loadState(harness.stateFile).managed["YL57xq9U"])

        val unlocked = harness.remove("YL57xq9U", loadedFabricModIds = setOf("iris"))
        assertEquals("removed", unlocked.status)
        assertFalse(Files.exists(harness.modsDir.resolve("iris-1.8.0.jar")))
        assertNull(CompanionModManager.loadState(harness.stateFile).managed["YL57xq9U"])
    }

    @Test
    fun `SelfDestruct mid-stream cancellation aborts download and leaves no artifacts`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val jarBytes = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val plan = singleFilePlan(
            projectId = "AANobbMI",
            slug = "sodium",
            name = "Sodium",
            fabricModId = "sodium",
            fileName = "sodium-0.6.5.jar",
            sha512 = sha512Hex(jarBytes),
            sizeBytes = jarBytes.size.toLong(),
        )

        val cancelled = harness.install(
            projectIds = listOf("AANobbMI"),
            planOverride = plan,
            downloadStreamProvider = { SelfDestructTriggerInputStream(jarBytes) },
        )
        assertEquals("failed", cancelled.results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("sodium-0.6.5.jar")))
        assertNoPartFiles(harness.modsDir)
        assertFalse(Files.exists(harness.stateFile))
    }

    @Test
    fun `wipeStagingFiles removes staging and part files without following symlinks`(@TempDir tempDir: Path) {
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val normalMod = modsDir.resolve("keep-mod.jar").also { Files.writeString(it, "keep") }
        val leftoverPart = modsDir.resolve(".meteorbounce-companion-sodium-123.part").also { Files.writeString(it, "part") }
        val externalDir = tempDir.resolve("external").also { Files.createDirectories(it) }
        val externalKeep = externalDir.resolve("keep.txt").also { Files.writeString(it, "untouched") }

        val realStaging = modsDir.resolve(CompanionModManager.STAGING_DIR_NAME).also { Files.createDirectories(it) }
        Files.writeString(realStaging.resolve("staged-mod.jar"), "staged")
        Files.createSymbolicLink(realStaging.resolve("nested-link"), externalDir)

        CompanionModManager.wipeStagingFiles(modsDir)
        assertFalse(Files.exists(realStaging, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(leftoverPart, LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.exists(normalMod) && Files.exists(externalKeep))

        Files.createSymbolicLink(realStaging, externalDir)
        CompanionModManager.wipeStagingFiles(modsDir)
        assertFalse(Files.exists(realStaging, LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.exists(externalKeep))
    }

    @Test
    fun `launcherManaged and disableCompanionDownloader property refuse writes cleanly`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val requestCount = AtomicInteger(0)
        val jarBytes = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        server.registerProjectJar("AANobbMI", "vSodium", "0.6.5", "sodium-0.6.5.jar", jarBytes, sha512Hex(jarBytes))
        server.onRequest = { requestCount.incrementAndGet() }

        val launcherBatch = harness.install(listOf("AANobbMI"), markSetupCompleted = true, launcherManaged = true)
        assertTrue(launcherBatch.results.isEmpty() && launcherBatch.unresolvedErrors.isNotEmpty())
        assertEquals(0, requestCount.get())
        assertFalse(Files.exists(harness.modsDir) || Files.exists(harness.stateFile))

        System.setProperty("minecraft.launcher.brand", "LiquidLauncher")
        assertFalse(CompanionModManager.shouldPromptInitialSetup(harness.stateFile))
        assertEquals(
            "failed",
            CompanionModManager.removeProject("AANobbMI", modsDir = harness.modsDir, stateFile = harness.stateFile).status,
        )
        System.clearProperty("minecraft.launcher.brand")

        System.setProperty(CompanionModManager.DISABLE_PROPERTY, "true")
        assertTrue(CompanionModManager.isDisabled())
        assertFalse(CompanionModManager.shouldPromptInitialSetup(harness.stateFile))
        val disabledBatch = harness.install(listOf("AANobbMI"))
        assertTrue(disabledBatch.results.isEmpty() && disabledBatch.unresolvedErrors.isNotEmpty())
        assertEquals(0, requestCount.get())
    }

    @Test
    fun `concurrent markSetupCompleted during in-flight installProjects(markSetupCompleted=false) is preserved`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)
        val jarBytes = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
        val plan = singleFilePlan(
            projectId = "AANobbMI",
            slug = "sodium",
            name = "Sodium",
            fabricModId = "sodium",
            fileName = "sodium-0.6.5.jar",
            sha512 = sha512Hex(jarBytes),
            sizeBytes = jarBytes.size.toLong(),
        )

        assertFalse(CompanionModManager.loadState(harness.stateFile).setupCompleted)

        val concurrentMarkerRan = AtomicBoolean(false)
        val batch = harness.install(
            projectIds = listOf("AANobbMI"),
            markSetupCompleted = false,
            planOverride = plan,
            downloadStreamProvider = {
                // Simulate user clicking "Skip for Now" while installProjects(markSetupCompleted = false) is mid-download
                CompanionModManager.markSetupCompleted(harness.stateFile)
                concurrentMarkerRan.set(CompanionModManager.loadState(harness.stateFile).setupCompleted)
                jarBytes.inputStream()
            },
        )

        assertTrue(concurrentMarkerRan.get(), "markSetupCompleted must set setupCompleted=true during in-flight download")
        assertEquals("installed", batch.results.single().status)
        val finalState = CompanionModManager.loadState(harness.stateFile)
        assertTrue(finalState.setupCompleted, "In-flight install must not overwrite setupCompleted back to false")
        assertNotNull(finalState.setupCompletedAt)
        assertFalse(CompanionModManager.shouldPromptInitialSetup(harness.stateFile))
        assertNotNull(finalState.managed["AANobbMI"])
    }

    @Test
    fun `CompanionJarInspector and CompanionModManager reject duplicate normalized fabric mod json entries`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val harness = CompanionTestHarness(tempDir, server)

        // Outer JAR containing benign fabric.mod.json first + shadowing ./fabric.mod.json with fabric-api second
        val duplicateOuterBytes = buildDuplicateModJsonJar(
            firstModId = "innocent-mod",
            secondEntryName = "./fabric.mod.json",
            secondModId = "fabric-api",
        )
        val outerJarPath = tempDir.resolve("duplicate-outer.jar").also { Files.write(it, duplicateOuterBytes) }
        val outerException = assertThrows(IOException::class.java) {
            CompanionJarInspector.inspectJar(outerJarPath)
        }
        assertTrue(outerException.message?.contains("Duplicate fabric.mod.json") == true)

        server.registerProject("dupOuterProj", "dup-outer", "Duplicate Outer Mod", listOf("fabric"))
        server.registerProjectJar(
            "dupOuterProj",
            "vDupOuter",
            "1.0.0",
            "duplicate-outer.jar",
            duplicateOuterBytes,
            sha512Hex(duplicateOuterBytes),
        )
        val outerBatch = harness.install(listOf("dupOuterProj"))
        assertEquals("failed", outerBatch.results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("duplicate-outer.jar")))
        assertNoPartFiles(harness.modsDir)

        // Nested JAR containing duplicate normalized fabric.mod.json entries
        val duplicateNestedBytes = buildMinimalFabricJar(
            modId = "outer-wrapper",
            version = "1.0.0",
            nestedJars = mapOf("META-INF/jars/shadow-nested.jar" to duplicateOuterBytes),
        )
        val nestedJarPath = tempDir.resolve("duplicate-nested.jar").also { Files.write(it, duplicateNestedBytes) }
        val nestedException = assertThrows(IOException::class.java) {
            CompanionJarInspector.inspectJar(nestedJarPath)
        }
        assertTrue(nestedException.message?.contains("Duplicate fabric.mod.json") == true)

        server.registerProject("dupNestedProj", "dup-nested", "Duplicate Nested Mod", listOf("fabric"))
        server.registerProjectJar(
            "dupNestedProj",
            "vDupNested",
            "1.0.0",
            "duplicate-nested.jar",
            duplicateNestedBytes,
            sha512Hex(duplicateNestedBytes),
        )
        val nestedBatch = harness.install(listOf("dupNestedProj"))
        assertEquals("failed", nestedBatch.results.single().status)
        assertFalse(Files.exists(harness.modsDir.resolve("duplicate-nested.jar")))
    }
}

private class CompanionTestHarness(
    tempDir: Path,
    server: FakeCompanionModrinthServer,
) {
    val modsDir: Path = tempDir.resolve("mods")
    val stateFile: Path = tempDir.resolve("config/companion-mods.json")
    private val client = ModrinthClient(
        apiBaseUrl = server.baseUrl,
        allowedHosts = setOf("127.0.0.1"),
        requireHttps = false,
    )

    @Suppress("LongParameterList")
    suspend fun install(
        projectIds: List<String>,
        markSetupCompleted: Boolean = false,
        loadedFabricModIds: Set<String> = emptySet(),
        deleteOldJar: (Path) -> Unit = { Files.deleteIfExists(it) },
        launcherManaged: Boolean = false,
        planOverride: InstallPlan? = null,
        downloadStreamProvider: (suspend (String) -> InputStream)? = null,
    ): CompanionBatchResult = CompanionModManager.installProjects(
        projectIds = projectIds,
        markSetupCompleted = markSetupCompleted,
        modsDir = modsDir,
        stateFile = stateFile,
        mcVersion = TEST_MC_VERSION,
        catalogProvider = { CompanionCatalogService.loadBundledCatalog() },
        modrinthClient = client,
        loadedFabricModIds = loadedFabricModIds,
        deleteOldJar = deleteOldJar,
        launcherManaged = launcherManaged,
        planOverride = planOverride,
        downloadStreamProvider = downloadStreamProvider,
    )

    suspend fun remove(
        projectId: String,
        force: Boolean = false,
        loadedFabricModIds: Set<String> = emptySet(),
        deleteJar: (Path) -> Unit = { Files.deleteIfExists(it) },
    ): CompanionOperationResult = CompanionModManager.removeProject(
        projectId = projectId,
        force = force,
        modsDir = modsDir,
        stateFile = stateFile,
        loadedFabricModIds = loadedFabricModIds,
        deleteJar = deleteJar,
        launcherManaged = false,
    )
}

private fun restoreProperty(key: String, value: String?) {
    if (value == null) {
        System.clearProperty(key)
    } else {
        System.setProperty(key, value)
    }
}

private fun assertNoPartFiles(modsDir: Path) {
    assertTrue(Files.list(modsDir).use { it.noneMatch { p -> p.fileName.toString().endsWith(".part") } })
}

private fun seedSodiumEntry(
    versionNumber: String,
    fileName: String,
    sha512: String,
    requiredBy: Set<String> = emptySet(),
): ManagedModEntry = ManagedModEntry(
    projectId = "AANobbMI",
    slug = "sodium",
    name = "Sodium",
    fabricModId = "sodium",
    fileName = fileName,
    versionId = "vSodium065",
    versionNumber = versionNumber,
    sha512 = sha512,
    tier = "tested",
    requiredBy = requiredBy,
    installedAt = "2026-12-03T00:00:00Z",
)

private fun writeSeedState(stateFile: Path, managed: Map<String, ManagedModEntry>) {
    Files.createDirectories(stateFile.parent)
    val payload = mapOf(
        "schemaVersion" to 1,
        "setupCompleted" to true,
        "setupCompletedAt" to "2026-12-03T00:00:00Z",
        "managed" to managed,
    )
    Files.writeString(stateFile, Gson().toJson(payload), StandardCharsets.UTF_8)
}

private fun registerIrisAndSodium(server: FakeCompanionModrinthServer) {
    val irisJar = buildMinimalFabricJar(modId = "iris", version = "1.8.0")
    val sodiumJar = buildMinimalFabricJar(modId = "sodium", version = "0.6.5")
    server.registerProjectJar(
        projectId = "YL57xq9U",
        versionId = "vIris180",
        versionNumber = "1.8.0",
        fileName = "iris-1.8.0.jar",
        jarBytes = irisJar,
        sha512 = sha512Hex(irisJar),
        dependencies = listOf("AANobbMI" to "required"),
    )
    server.registerProjectJar(
        projectId = "AANobbMI",
        versionId = "vSodium065",
        versionNumber = "0.6.5",
        fileName = "sodium-0.6.5.jar",
        jarBytes = sodiumJar,
        sha512 = sha512Hex(sodiumJar),
    )
}

@Suppress("LongParameterList")
private fun singleFilePlan(
    projectId: String,
    slug: String,
    name: String,
    fabricModId: String?,
    fileName: String,
    sha512: String,
    sizeBytes: Long,
): InstallPlan = InstallPlan(
    entries = listOf(
        InstallPlanEntry(
            projectId = projectId,
            slug = slug,
            name = name,
            tier = CompanionTier.TESTED,
            fabricModId = fabricModId,
            resolvedVersion = ModrinthResolvedVersion(
                projectId = projectId,
                versionId = "vOverride",
                versionNumber = "1.0.0",
                versionType = "release",
                datePublished = "2026-05-01T00:00:00Z",
                loaders = listOf("fabric"),
                file = ModrinthVersionFile(
                    fileName = fileName,
                    downloadUrl = "https://cdn.modrinth.com/data/$fileName",
                    sha512 = sha512,
                    sizeBytes = sizeBytes,
                ),
                dependencies = emptyList(),
            ),
            autoDependency = false,
            requiredBy = emptySet(),
        ),
    ),
    skippedBundled = emptyList(),
    skippedNonFabricDeps = emptyList(),
    unresolvedErrors = emptyList(),
)

private fun buildMinimalFabricJar(
    modId: String,
    version: String,
    nestedJars: Map<String, ByteArray> = emptyMap(),
    declaredJars: List<String> = emptyList(),
): ByteArray {
    val baos = ByteArrayOutputStream()
    val payload = linkedMapOf<String, Any>(
        "schemaVersion" to 1,
        "id" to modId,
        "version" to version,
    )
    if (declaredJars.isNotEmpty()) {
        payload["jars"] = declaredJars.map { mapOf("file" to it) }
    }
    ZipOutputStream(baos).use { zos ->
        zos.putNextEntry(ZipEntry("fabric.mod.json"))
        zos.write(Gson().toJson(payload).toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()

        for ((entryName, bytes) in nestedJars) {
            zos.putNextEntry(ZipEntry(entryName))
            zos.write(bytes)
            zos.closeEntry()
        }
    }
    return baos.toByteArray()
}

private fun buildDuplicateModJsonJar(
    firstModId: String,
    secondEntryName: String,
    secondModId: String,
): ByteArray {
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
        zos.putNextEntry(ZipEntry("fabric.mod.json"))
        zos.write(
            Gson().toJson(mapOf("schemaVersion" to 1, "id" to firstModId, "version" to "1.0.0"))
                .toByteArray(StandardCharsets.UTF_8),
        )
        zos.closeEntry()

        zos.putNextEntry(ZipEntry(secondEntryName))
        zos.write(
            Gson().toJson(mapOf("schemaVersion" to 1, "id" to secondModId, "version" to "0.100.0"))
                .toByteArray(StandardCharsets.UTF_8),
        )
        zos.closeEntry()
    }
    return baos.toByteArray()
}

private fun sha512Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

private class ZeroFillInputStream(private var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0L) return -1
        remaining--
        return 0
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val count = minOf(len.toLong(), remaining).toInt()
        b.fill(0, off, off + count)
        remaining -= count.toLong()
        return count
    }
}

private class SelfDestructTriggerInputStream(private val payload: ByteArray) : InputStream() {
    private var sent = false

    override fun read(): Int {
        if (sent) return -1
        sent = true
        SelfDestruct.isDestructed = true
        return payload[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (sent) return -1
        sent = true
        val chunk = minOf(len, payload.size)
        System.arraycopy(payload, 0, b, off, chunk)
        SelfDestruct.isDestructed = true
        return chunk
    }
}

private class FakeCompanionModrinthServer : AutoCloseable {
    private val gson = Gson()
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).also {
        it.executor = executor
    }
    private val versionsByProject = ConcurrentHashMap<String, String>()
    private val projectsById = ConcurrentHashMap<String, String>()
    private val jarsByFileName = ConcurrentHashMap<String, ByteArray>()
    var onRequest: (() -> Unit)? = null

    val baseUrl: String
        get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    @Suppress("LongParameterList")
    fun registerProjectJar(
        projectId: String,
        versionId: String,
        versionNumber: String,
        fileName: String,
        jarBytes: ByteArray,
        sha512: String,
        dependencies: List<Pair<String, String>> = emptyList(),
    ) {
        jarsByFileName[fileName] = jarBytes
        versionsByProject[projectId] = gson.toJson(
            listOf(
                mapOf(
                    "id" to versionId,
                    "project_id" to projectId,
                    "version_number" to versionNumber,
                    "version_type" to "release",
                    "date_published" to "2026-05-01T00:00:00Z",
                    "loaders" to listOf("fabric"),
                    "game_versions" to listOf(TEST_MC_VERSION),
                    "dependencies" to dependencies.map { (depId, depType) ->
                        mapOf("project_id" to depId, "dependency_type" to depType)
                    },
                    "files" to listOf(
                        mapOf(
                            "primary" to true,
                            "url" to "$baseUrl/cdn/$fileName",
                            "filename" to fileName,
                            "size" to jarBytes.size.toLong(),
                            "hashes" to mapOf("sha512" to sha512),
                        ),
                    ),
                ),
            ),
        )
    }

    fun registerProject(id: String, slug: String, title: String, loaders: List<String>) {
        projectsById[id] = gson.toJson(mapOf("id" to id, "slug" to slug, "title" to title, "loaders" to loaders))
    }

    private fun handle(exchange: HttpExchange) {
        onRequest?.invoke()
        val path = exchange.requestURI.path
        when {
            path.startsWith("/cdn/") -> {
                val bytes = jarsByFileName[path.removePrefix("/cdn/")]
                if (bytes == null) {
                    sendBytes(exchange, 404, "not found".toByteArray(), "text/plain")
                } else {
                    sendBytes(exchange, 200, bytes, "application/java-archive")
                }
            }
            path.startsWith("/v2/project/") && path.endsWith("/version") -> {
                val id = path.removePrefix("/v2/project/").removeSuffix("/version")
                val body = versionsByProject[id] ?: "[]"
                sendBytes(exchange, 200, body.toByteArray(StandardCharsets.UTF_8), "application/json")
            }
            path.startsWith("/v2/project/") -> {
                val body = projectsById[path.removePrefix("/v2/project/")]
                if (body == null) {
                    sendBytes(exchange, 404, """{"error":"not found"}""".toByteArray(), "application/json")
                } else {
                    sendBytes(exchange, 200, body.toByteArray(StandardCharsets.UTF_8), "application/json")
                }
            }
            else -> sendBytes(exchange, 404, """{"error":"unknown"}""".toByteArray(), "application/json")
        }
    }

    private fun sendBytes(exchange: HttpExchange, status: Int, bytes: ByteArray, contentType: String) {
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}
