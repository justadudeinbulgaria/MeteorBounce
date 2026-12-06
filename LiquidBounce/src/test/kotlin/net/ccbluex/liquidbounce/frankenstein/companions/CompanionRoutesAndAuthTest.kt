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

import com.google.gson.JsonParser
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.StringReader
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.interop.HttpStatusException
import net.ccbluex.liquidbounce.integration.interop.installGson
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.CompanionModRouteHandler
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.CompanionRuntimeEnv
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.CompanionVersionCache
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.companionModRoutes
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.resolveSafeModsDirectoryForOpen
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val TEST_MC_VERSION = "26.2"
private const val TEST_AUTH_CODE = "test-auth-secret-99"
private val TEST_SHA512 = "a".repeat(128)

internal class CompanionRoutesAndAuthTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val previousDestructed = SelfDestruct.isDestructed
    private val previousDisableProp = System.getProperty(CompanionModManager.DISABLE_PROPERTY)
    private lateinit var modrinthServer: FakeRouteModrinthServer

    @BeforeEach
    fun setUp() {
        SelfDestruct.isDestructed = false
        System.clearProperty(CompanionModManager.DISABLE_PROPERTY)
        modrinthServer = FakeRouteModrinthServer()
    }

    @AfterEach
    fun tearDown() {
        modrinthServer.close()
        SelfDestruct.isDestructed = previousDestructed
        if (previousDisableProp == null) {
            System.clearProperty(CompanionModManager.DISABLE_PROPERTY)
        } else {
            System.setProperty(CompanionModManager.DISABLE_PROPERTY, previousDisableProp)
        }
    }

    @Test
    fun `AuthPlugin marks companion routes and percent-encoded variants as sensitive`() {
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions/search?q=sodium"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions/install"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions/remove"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions/complete-setup"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/companions/open-mods-folder"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%63ompanions/install"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%43OMPANIONS/remove"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/foo%2fcompanions"))
        assertFalse(isSensitiveInteropUri("/api/v1/client/info"))
        assertFalse(isSensitiveInteropUri("/api/v1/client/modules"))
    }

    @Test
    fun `snapshot serializer produces exact top-level and catalogMod schema keys`(@TempDir tempDir: Path) =
        runBlocking {
            registerCoreSampleVersions(modrinthServer)
            val env = buildCoreSampleEnv(tempDir)
            val handler = testHandler(sampleCoreCatalog(), env)

            val snapshot = handler.buildSnapshotJson(forceRefresh = false)
            assertEquals(EXPECTED_SNAPSHOT_KEYS, snapshot.keySet())
            assertFalse(snapshot["disabled"].asBoolean)
            assertFalse(snapshot["launcherManaged"].asBoolean)
            assertTrue(snapshot["setupPromptPending"].asBoolean)
            assertTrue(snapshot["restartRequired"].asBoolean)
            assertEquals(TEST_MC_VERSION, snapshot["mcVersion"].asString)
            assertEquals("signed_remote", snapshot["catalogSource"].asString)
            assertEquals(1, snapshot["catalogVersion"].asInt)
            assertEquals("fp-123", snapshot["catalogKeyFingerprint"].asString)

            val catalogMods = snapshot.getAsJsonArray("catalogMods")
                .associate { it.asJsonObject["projectId"].asString to it.asJsonObject }
            assertEquals(EXPECTED_CATALOG_MOD_KEYS, catalogMods.getValue("AANobbMI").keySet())
            assertEquals(EXPECTED_CATALOG_MOD_KEYS, catalogMods.getValue("YL57xq9U").keySet())
        }

    @Test
    fun `snapshot serializer computes install flags, updates, autoDependencies, and integrations`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        registerCoreSampleVersions(modrinthServer)
        val snapshot = testHandler(sampleCoreCatalog(), buildCoreSampleEnv(tempDir)).buildSnapshotJson()
        val catalogMods = snapshot.getAsJsonArray("catalogMods")
            .associate { it.asJsonObject["projectId"].asString to it.asJsonObject }

        val sodium = catalogMods.getValue("AANobbMI")
        assertTrue(sodium["installed"].asBoolean)
        assertFalse(sodium["installedExternally"].asBoolean)
        assertTrue(sodium["managed"].asBoolean)
        assertEquals("mc26.2-0.9.2-fabric", sodium["installedVersion"].asString)
        assertEquals("mc26.2-0.9.3-fabric", sodium["latestVersion"].asString)
        assertTrue(sodium["updateAvailable"].asBoolean)

        val iris = catalogMods.getValue("YL57xq9U")
        assertEquals(emptyList<String>(), iris.getAsJsonArray("autoDependencies").map { it.asString })

        val modMenu = catalogMods.getValue("mOgUt4GM")
        assertEquals(listOf("Placeholder API"), modMenu.getAsJsonArray("autoDependencies").map { it.asString })

        val vfp = catalogMods.getValue("rIC2XJV4")
        assertTrue(vfp["installed"].asBoolean)
        assertTrue(vfp["installedExternally"].asBoolean)
        assertFalse(vfp["managed"].asBoolean)
        assertEquals("4.6.3", vfp["installedVersion"].asString)
        assertFalse(vfp["updateAvailable"].asBoolean)

        val managedMods = snapshot.getAsJsonArray("managedMods")
        assertEquals(1, managedMods.size())
        assertTrue(managedMods[0].asJsonObject["updateAvailable"].asBoolean)

        val integrations = snapshot.getAsJsonArray("activeIntegrations")
            .map { it.asJsonObject["modId"].asString }.toSet()
        assertEquals(setOf("sodium", "viafabricplus"), integrations)
    }

    @Test
    fun `overlapHints are included when overlapping client modules are enabled`(@TempDir tempDir: Path) =
        runBlocking {
            val env = FakeRuntimeEnv(
                modsDir = tempDir.resolve("mods"),
                loadedMods = mapOf("minecraft" to TEST_MC_VERSION, "zoomify" to "2.14.0"),
                enabledModules = setOf("Zoom"),
            )
            val snapshot = testHandler(testCatalog(emptyList()), env).buildSnapshotJson()
            val hints = snapshot.getAsJsonArray("overlapHints")
            assertEquals(1, hints.size())
            val hint = hints[0].asJsonObject
            assertEquals("zoomify", hint["modId"].asString)
            assertEquals(listOf("Zoom"), hint.getAsJsonArray("overlappingModules").map { it.asString })
        }

    @Test
    fun `version cache enforces 5-min TTL, refresh=true bypass, concurrency limit of 6, and disable guards`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val specs = registerBatchMods(modrinthServer, count = 12)
        modrinthServer.versionResponseDelayMs = 45L
        val fakeClockMs = AtomicLong(1_000_000L)
        val env = FakeRuntimeEnv(modsDir = tempDir.resolve("mods"))
        val handler = CompanionModRouteHandler(
            catalogProvider = { LoadedCatalog(testCatalog(specs), CatalogSource.BUNDLED, "fp") },
            modrinthClient = testModrinthClient(),
            env = env,
            versionCache = CompanionVersionCache(clockMs = { fakeClockMs.get() }),
        )

        val firstMods = handler.buildSnapshotJson(forceRefresh = false).modsById()
        assertEquals(12, modrinthServer.versionHits.get())
        assertTrue(modrinthServer.peakConcurrentVersionHits.get() <= 6)
        assertEquals("1.0.1", firstMods.getValue("proj1")["latestVersion"].asString)

        modrinthServer.registerVersion("proj1", "v2-1", "2.0.1", "mod-1-2.0.jar", 20_000L)
        fakeClockMs.addAndGet(4L * 60L * 1000L)
        assertEquals("1.0.1", handler.buildSnapshotJson(forceRefresh = false).modsById().getValue("proj1")["latestVersion"].asString)
        assertEquals(12, modrinthServer.versionHits.get())

        assertEquals("2.0.1", handler.buildSnapshotJson(forceRefresh = true).modsById().getValue("proj1")["latestVersion"].asString)
        assertEquals(24, modrinthServer.versionHits.get())

        fakeClockMs.addAndGet(5L * 60L * 1000L + 1L)
        handler.buildSnapshotJson(forceRefresh = false)
        assertEquals(36, modrinthServer.versionHits.get())

        env.disabled.set(true)
        handler.buildSnapshotJson(forceRefresh = true)
        env.disabled.set(false)
        SelfDestruct.isDestructed = true
        handler.buildSnapshotJson(forceRefresh = true)
        assertEquals(36, modrinthServer.versionHits.get())
    }

    @Test
    fun `version cache re-checks isNetworkAllowed on write-back and clears cache on SelfDestruct`() = runBlocking {
        modrinthServer.registerVersion("projWarm", "vWarm", "1.0.0", "warm-1.0.0.jar", 10_000L)
        modrinthServer.registerVersion("projRace", "vRace", "2.0.0", "race-2.0.0.jar", 20_000L)
        val cache = CompanionVersionCache()
        val client = testModrinthClient()

        // Warm cache with projWarm
        val warm = cache.resolveAll(
            specs = listOf(spec("warm", "projWarm", "warm", "Warm", "qol", CompanionTier.CURATED, false)),
            mcVersion = TEST_MC_VERSION,
            forceRefresh = false,
            isNetworkAllowed = { !SelfDestruct.isDestructed },
            modrinthClient = client,
        )
        assertEquals(1, warm.size)

        // Trigger SelfDestruct mid-flight during projRace fetch
        modrinthServer.onVersionRequest = { projectId ->
            if (projectId == "projRace") {
                SelfDestruct.isDestructed = true
            }
        }
        val race = cache.resolveAll(
            specs = listOf(spec("race", "projRace", "race", "Race", "qol", CompanionTier.CURATED, false)),
            mcVersion = TEST_MC_VERSION,
            forceRefresh = false,
            isNetworkAllowed = { !SelfDestruct.isDestructed },
            modrinthClient = client,
        )
        assertTrue(race.isEmpty(), "Post-fetch SelfDestruct must discard fetched results without caching")

        // Verify previously cached projWarm was also cleared by SelfDestruct write-back check
        SelfDestruct.isDestructed = false
        modrinthServer.onVersionRequest = null
        val hitsBefore = modrinthServer.versionHits.get()
        cache.resolveAll(
            specs = listOf(spec("warm", "projWarm", "warm", "Warm", "qol", CompanionTier.CURATED, false)),
            mcVersion = TEST_MC_VERSION,
            forceRefresh = false,
            isNetworkAllowed = { !SelfDestruct.isDestructed },
            modrinthClient = client,
        )
        assertEquals(hitsBefore + 1, modrinthServer.versionHits.get(), "Cleared cache must require fresh lookup")
    }

    @Test
    fun `overlapping resolveAll calls share instance lookupSemaphore and never exceed 6 concurrent lookups`() =
        runBlocking {
            val sharedActive = AtomicInteger(0)
            val sharedPeak = AtomicInteger(0)
            val secondServer = FakeRouteModrinthServer(
                bindAnyLoopback = true,
                sharedActive = sharedActive,
                sharedPeak = sharedPeak,
            )
            try {
                modrinthServer.attachSharedCounters(sharedActive, sharedPeak)
                val firstSpecs = registerBatchMods(modrinthServer, count = 6, prefix = "a")
                val secondSpecs = registerBatchMods(secondServer, count = 6, prefix = "b")
                modrinthServer.versionResponseDelayMs = 150L
                secondServer.versionResponseDelayMs = 150L
                val sharedCache = CompanionVersionCache()
                val client1 = testModrinthClient()
                val client2 = ModrinthClient(
                    apiBaseUrl = secondServer.baseUrl.replace("127.0.0.1", "localhost"),
                    allowedHosts = setOf("127.0.0.1", "localhost"),
                    requireHttps = false,
                )

                val (firstBatch, secondBatch) = coroutineScope {
                    val first = async { sharedCache.resolveAll(firstSpecs, TEST_MC_VERSION, false, { true }, client1) }
                    val second = async { sharedCache.resolveAll(secondSpecs, TEST_MC_VERSION, false, { true }, client2) }
                    first.await() to second.await()
                }
                assertEquals(6, firstBatch.size)
                assertEquals(6, secondBatch.size)
                assertTrue(
                    sharedPeak.get() <= 6,
                    "Expected <= 6 concurrent lookups across overlapping resolveAll calls, got ${sharedPeak.get()}",
                )
            } finally {
                secondServer.close()
            }
        }

    @Test
    fun `autoDependencies excludes non-Fabric deps like 1vrSzlao and resolves unknown Fabric dep titles`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        modrinthServer.registerVersion(
            projectId = "w7ThoJFB",
            versionId = "vZoom1",
            versionNumber = "2.14.0",
            fileName = "zoomify-2.14.0.jar",
            sizeBytes = 500_000L,
            dependencies = listOf(
                "1vrSzlao" to "required",
                "fabDep1" to "required",
                "bundledSlugDep" to "required",
            ),
        )
        modrinthServer.registerProjectSummary("1vrSzlao", "kotlinlangforge", "KotlinLangForge", listOf("forge", "neoforge"))
        modrinthServer.registerProjectSummary("fabDep1", "unknown-fabric-lib", "Unknown Fabric Lib", listOf("fabric"))
        modrinthServer.registerProjectSummary("bundledSlugDep", "fabric-api", "Fabric API", listOf("fabric"))

        val zoomifySpec = spec("zoomify", "w7ThoJFB", "zoomify", "Zoomify", "qol", CompanionTier.CURATED, false)
        val handler = testHandler(testCatalog(listOf(zoomifySpec)), FakeRuntimeEnv(modsDir = tempDir.resolve("mods")))

        val autoDeps = handler.buildSnapshotJson().modsById().getValue("w7ThoJFB")
            .getAsJsonArray("autoDependencies").map { it.asString }
        assertEquals(listOf("Unknown Fabric Lib"), autoDeps)
        val initialSummaryHits = modrinthServer.summaryHits.get()
        assertTrue(initialSummaryHits >= 3)

        // Second call within 5-minute TTL reuses cached summaries
        handler.buildSnapshotJson(forceRefresh = false)
        assertEquals(initialSummaryHits, modrinthServer.summaryHits.get())

        // ?refresh=true refreshes cached summaries
        handler.buildSnapshotJson(forceRefresh = true)
        assertTrue(modrinthServer.summaryHits.get() > initialSummaryHits)
    }

    @Test
    fun `search serializer skips blank queries, clamps limit 1 to 25, and sets tier and install flags`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        modrinthServer.searchHits = listOf(
            FakeSearchHit("AANobbMI", "sodium", "Sodium", "Fast renderer", "jellysquid3", 1_000_000L),
            FakeSearchHit("Unv3r1f", "random-mod", "Random Mod", "Community mod", "someone", 42L),
        )
        val env = FakeRuntimeEnv(
            modsDir = tempDir.resolve("mods"),
            state = CompanionStateFile(managed = mapOf("AANobbMI" to sampleManagedSodium())),
        )
        val catalog = testCatalog(listOf(spec("sodium", "AANobbMI", "sodium", "Sodium", "performance", CompanionTier.TESTED, true)))
        val handler = testHandler(catalog, env)

        val blankResult = handler.searchJson("   \t ", requestedLimit = 10)
        assertEquals("", blankResult["query"].asString)
        assertEquals(0, blankResult.getAsJsonArray("hits").size())
        assertEquals(0, modrinthServer.searchRequests.size)

        val clampedHigh = handler.searchJson("  sodium  ", requestedLimit = 100)
        assertEquals("sodium", clampedHigh["query"].asString)
        assertEquals("25", modrinthServer.searchRequests.last()["limit"])

        val hits = clampedHigh.getAsJsonArray("hits")
        assertEquals("tested", hits[0].asJsonObject["tier"].asString)
        assertTrue(hits[0].asJsonObject["installed"].asBoolean)
        assertTrue(hits[0].asJsonObject["managed"].asBoolean)
        assertEquals("unverified", hits[1].asJsonObject["tier"].asString)
        assertFalse(hits[1].asJsonObject["installed"].asBoolean)

        handler.searchJson("sodium", requestedLimit = -5)
        assertEquals("1", modrinthServer.searchRequests.last()["limit"])
        handler.searchJson("sodium", requestedLimit = null)
        assertEquals("20", modrinthServer.searchRequests.last()["limit"])
    }

    @Test
    fun `resolveSafeModsDirectoryForOpen creates real dir and rejects symlinks or regular files`(@TempDir tempDir: Path) {
        val freshDir = tempDir.resolve("new-mods")
        val resolved = resolveSafeModsDirectoryForOpen(freshDir)
        assertNotNull(resolved)
        assertTrue(Files.isDirectory(resolved!!))

        val targetDir = tempDir.resolve("real-target").also { Files.createDirectories(it) }
        val symlinkMods = tempDir.resolve("symlink-mods")
        Files.createSymbolicLink(symlinkMods, targetDir)
        assertNull(resolveSafeModsDirectoryForOpen(symlinkMods))

        val regularFile = tempDir.resolve("not-a-dir").also { Files.writeString(it, "nope") }
        assertNull(resolveSafeModsDirectoryForOpen(regularFile))

        // Regular file ancestor triggers IOException in createDirectories; must return null instead of throwing
        assertNull(resolveSafeModsDirectoryForOpen(regularFile.resolve("nested-mods")))
    }

    @Test
    fun `Ktor routes block unauthenticated and external-origin calls and serve GET companions and search`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        modrinthServer.registerVersion("AANobbMI", "v1", "0.9.2", "sodium-0.9.2.jar", 1_000L)
        modrinthServer.searchHits = listOf(FakeSearchHit("AANobbMI", "sodium", "Sodium", "Desc", "Author", 10L))
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val catalog = testCatalog(listOf(spec("sodium", "AANobbMI", "sodium", "Sodium", "performance", CompanionTier.TESTED, true)))
        val server = startInteropTestServer(testHandler(catalog, FakeRuntimeEnv(modsDir = modsDir)))
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client"
            val http = OkHttpClient()

            assertEquals(401, http.get("$base/companions").use { it.code })
            assertEquals(401, http.get("$base/companions", origin = "https://theme.example.com").use { it.code })
            assertEquals(401, http.post("$base/%63ompanions/install", "{}", origin = "https://theme.example.com").use { it.code })

            http.get("$base/companions", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                val body = JsonParser.parseString(resp.body.string()).asJsonObject
                assertTrue(body["setupPromptPending"].asBoolean)
                assertEquals(1, modrinthServer.versionHits.get())
            }
            http.get("$base/companions?refresh=true", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertEquals(2, modrinthServer.versionHits.get())
            }
            http.get("$base/companions/search?q=sodium&limit=50", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertEquals("25", modrinthServer.searchRequests.last()["limit"])
                assertEquals(1, JsonParser.parseString(resp.body.string()).asJsonObject.getAsJsonArray("hits").size())
            }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `Ktor POST routes validate payloads, mark setup completed, and safely open mods folder`(
        @TempDir tempDir: Path,
    ) = runBlocking {
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val openedDirs = CopyOnWriteArrayList<File>()
        val installed = CopyOnWriteArrayList<Pair<List<String>, Boolean>>()
        val removed = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val env = FakeRuntimeEnv(
            modsDir = modsDir,
            onOpenDirectory = { openedDirs.add(it) },
            onInstall = { ids, mark ->
                installed.add(ids to mark)
                CompanionBatchResult(emptyList(), restartRequired = true, unresolvedErrors = emptyList())
            },
            onRemove = { id, force ->
                removed.add(id to force)
                CompanionOperationResult(id, id, id, "removed", "Removed $id")
            },
        )
        val server = startInteropTestServer(testHandler(testCatalog(emptyList()), env))
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client"
            val http = OkHttpClient()

            assertEquals(400, http.post("$base/companions/install", "{}", auth = TEST_AUTH_CODE).use { it.code })
            assertEquals(400, http.post("$base/companions/remove", "{}", auth = TEST_AUTH_CODE).use { it.code })

            http.post("$base/companions/install", """{"projectIds":["AANobbMI"],"markSetupCompleted":true}""", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertTrue(JsonParser.parseString(resp.body.string()).asJsonObject["restartRequired"].asBoolean)
            }
            assertEquals(listOf(listOf("AANobbMI") to true), installed)

            http.post("$base/companions/remove", """{"projectId":"AANobbMI","force":true}""", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertEquals("removed", JsonParser.parseString(resp.body.string()).asJsonObject["status"].asString)
            }
            assertEquals(listOf("AANobbMI" to true), removed)

            http.post("$base/companions/complete-setup", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertFalse(JsonParser.parseString(resp.body.string()).asJsonObject["setupPromptPending"].asBoolean)
            }

            http.post("$base/companions/open-mods-folder", """{"path":"/etc/passwd"}""", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(204, resp.code)
            }
            assertEquals(listOf(modsDir.toRealPath().toFile()), openedDirs)
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `Ktor open-mods-folder rejects symlinked or invalid IOException modsDir with 403`(@TempDir tempDir: Path) = runBlocking {
        val realTarget = tempDir.resolve("real").also { Files.createDirectories(it) }
        val symlinkMods = tempDir.resolve("mods")
        Files.createSymbolicLink(symlinkMods, realTarget)
        val server = startInteropTestServer(testHandler(testCatalog(emptyList()), FakeRuntimeEnv(modsDir = symlinkMods)))
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client"
            OkHttpClient().post("$base/companions/open-mods-folder", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(403, resp.code)
            }
        } finally {
            server.stop(100, 500)
        }

        val blockingFile = tempDir.resolve("blocking-file").also { Files.writeString(it, "not a directory") }
        val ioErrorModsDir = blockingFile.resolve("mods")
        val ioServer = startInteropTestServer(testHandler(testCatalog(emptyList()), FakeRuntimeEnv(modsDir = ioErrorModsDir)))
        try {
            val base = "http://127.0.0.1:${ioServer.engine.resolvedConnectors().first().port}/api/v1/client"
            OkHttpClient().post("$base/companions/open-mods-folder", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(403, resp.code)
            }
        } finally {
            ioServer.stop(100, 500)
        }
    }

    @Test
    fun `CommandMeteorBounce registers mods and mods status commands and formats companion status`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)

        for (command in listOf("mb mods", "mb mods status", "meteorbounce mods", "meteorbounce mods status")) {
            val parse = dispatcher.parse(StringReader(command), ClientCommandSource)
            assertFalse(parse.reader.canRead(), "Expected '$command' to parse completely")
            assertTrue(parse.exceptions.isEmpty(), "Expected no parse exceptions for '$command'")
        }

        val statusLines = CommandMeteorBounce.buildCompanionModsStatusLines(
            state = CompanionStateFile(setupCompleted = true, managed = mapOf("AANobbMI" to sampleManagedSodium())),
            loadedMods = mapOf("sodium" to "0.9.2", "zoomify" to "2.14.0"),
            enabledModules = setOf("Zoom"),
            restartRequired = true,
            disabled = false,
        )
        val joined = statusLines.joinToString("\n")
        assertTrue(joined.contains("Sodium", ignoreCase = true))
        assertTrue(joined.contains("Zoomify", ignoreCase = true))
        assertTrue(joined.contains("Restart", ignoreCase = true))

        // Verify Locale.ROOT is used for modId matching even under Turkish default locale ('I' -> 'ı' bug)
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val irisEntry = ManagedModEntry(
                projectId = "YL57xq9U",
                slug = "iris",
                name = "Iris",
                fabricModId = "IRIS",
                fileName = "iris.jar",
                versionId = "vIris",
                versionNumber = "1.8.0",
                sha512 = TEST_SHA512,
                tier = "tested",
                requiredBy = emptySet(),
                installedAt = "2026-12-03T10:00:00Z",
            )
            val turkishLocaleLines = CommandMeteorBounce.buildCompanionModsStatusLines(
                state = CompanionStateFile(setupCompleted = true, managed = mapOf("YL57xq9U" to irisEntry)),
                loadedMods = mapOf("iris" to "1.8.0"),
                enabledModules = emptySet(),
                restartRequired = false,
                disabled = false,
            )
            assertTrue(
                turkishLocaleLines.any { it.contains("Iris 1.8.0") && it.contains("[LOADED]") },
                "Managed mod ID comparison must use Locale.ROOT: $turkishLocaleLines",
            )
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    private fun testModrinthClient(): ModrinthClient = ModrinthClient(
        apiBaseUrl = modrinthServer.baseUrl,
        allowedHosts = setOf("127.0.0.1"),
        requireHttps = false,
    )

    private fun testHandler(catalog: CompanionCatalog, env: CompanionRuntimeEnv): CompanionModRouteHandler =
        CompanionModRouteHandler(
            catalogProvider = { LoadedCatalog(catalog, CatalogSource.SIGNED_REMOTE, "fp-123") },
            modrinthClient = testModrinthClient(),
            env = env,
            versionCache = CompanionVersionCache(),
        )
}

private val EXPECTED_SNAPSHOT_KEYS = setOf(
    "disabled",
    "launcherManaged",
    "setupPromptPending",
    "restartRequired",
    "mcVersion",
    "modsDir",
    "catalogSource",
    "catalogVersion",
    "catalogKeyFingerprint",
    "catalogMods",
    "managedMods",
    "activeIntegrations",
    "overlapHints",
)

private val EXPECTED_CATALOG_MOD_KEYS = setOf(
    "slug",
    "projectId",
    "fabricModId",
    "name",
    "summary",
    "category",
    "tier",
    "defaultSelected",
    "integrationNote",
    "installed",
    "installedExternally",
    "managed",
    "installedVersion",
    "latestVersion",
    "latestFileName",
    "latestSizeBytes",
    "updateAvailable",
    "autoDependencies",
)

private fun com.google.gson.JsonObject.modsById(): Map<String, com.google.gson.JsonObject> =
    getAsJsonArray("catalogMods").associate { it.asJsonObject["projectId"].asString to it.asJsonObject }

private fun OkHttpClient.get(url: String, auth: String? = null, origin: String? = null) =
    newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (auth != null) header("Authorization", "Bearer $auth")
                if (origin != null) header("Origin", origin)
            }
            .get()
            .build(),
    ).execute()

private fun OkHttpClient.post(url: String, jsonBody: String, auth: String? = null, origin: String? = null) =
    newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (auth != null) header("Authorization", "Bearer $auth")
                if (origin != null) header("Origin", origin)
            }
            .post(jsonBody.toRequestBody("application/json".toMediaType()))
            .build(),
    ).execute()

private fun startInteropTestServer(handler: CompanionModRouteHandler): EmbeddedServer<*, *> =
    embeddedServer(CIO, host = "127.0.0.1", port = 0) {
        install(StatusPages) {
            exception<HttpStatusException> { call, cause ->
                call.respond(cause.status, cause.body)
            }
        }
        installGson(interopGson)
        install(AuthPlugin) {
            authCode = TEST_AUTH_CODE
        }
        routing {
            route("/api/v1/client") {
                companionModRoutes(handler)
            }
        }
    }.apply { start(wait = false) }

private fun registerCoreSampleVersions(server: FakeRouteModrinthServer) {
    server.registerVersion("AANobbMI", "vSodiumNew", "mc26.2-0.9.3-fabric", "sodium-fabric-0.9.3.jar", 1_234_567L)
    server.registerVersion(
        projectId = "YL57xq9U",
        versionId = "vIris1",
        versionNumber = "1.11.4+26.2-fabric",
        fileName = "iris-fabric-1.11.4.jar",
        sizeBytes = 2_345_678L,
        dependencies = listOf("P7dR8mSH" to "required", "AANobbMI" to "required"),
    )
    server.registerVersion(
        projectId = "mOgUt4GM",
        versionId = "vModMenu1",
        versionNumber = "20.0.0-beta.4",
        fileName = "modmenu-20.0.0-beta.4.jar",
        sizeBytes = 345_678L,
        versionType = "beta",
        dependencies = listOf("P7dR8mSH" to "required", "eXts2L7r" to "required"),
    )
    server.registerVersion("rIC2XJV4", "vVfp463", "4.6.3", "viafabricplus-4.6.3.jar", 4_567_890L)
}

private fun registerBatchMods(
    server: FakeRouteModrinthServer,
    count: Int,
    prefix: String = "proj",
): List<CompanionModSpec> =
    (1..count).map { index ->
        val projectId = "$prefix$index"
        server.registerVersion(projectId, "v1-$index", "1.0.$index", "mod-$index-1.0.jar", 10_000L + index)
        spec("mod-$index", projectId, "mod_$index", "Mod $index", "qol", CompanionTier.CURATED, false)
    }

private fun sampleCoreCatalog(): CompanionCatalog = testCatalog(
    listOf(
        spec("sodium", "AANobbMI", "sodium", "Sodium", "performance", CompanionTier.TESTED, true, "XRay compatibility"),
        spec("iris", "YL57xq9U", "iris", "Iris Shaders", "visuals", CompanionTier.TESTED, false, "Needs Sodium"),
        spec("modmenu", "mOgUt4GM", "modmenu", "Mod Menu", "utility", CompanionTier.TESTED, true),
        spec("viafabricplus", "rIC2XJV4", "viafabricplus", "ViaFabricPlus", "network", CompanionTier.TESTED, true),
    ),
)

private fun buildCoreSampleEnv(tempDir: Path): FakeRuntimeEnv = FakeRuntimeEnv(
    modsDir = tempDir.resolve("mods"),
    state = CompanionStateFile(setupCompleted = false, managed = mapOf("AANobbMI" to sampleManagedSodium())),
    loadedMods = mapOf("minecraft" to TEST_MC_VERSION, "sodium" to "mc26.2-0.9.2-fabric", "viafabricplus" to "4.6.3"),
    enabledModules = setOf("KillAura"),
    isRestartRequired = true,
)

private fun sampleManagedSodium(): ManagedModEntry = ManagedModEntry(
    projectId = "AANobbMI",
    slug = "sodium",
    name = "Sodium",
    fabricModId = "sodium",
    fileName = "sodium-fabric-0.9.2.jar",
    versionId = "vSodiumOld",
    versionNumber = "mc26.2-0.9.2-fabric",
    sha512 = TEST_SHA512,
    tier = "tested",
    requiredBy = emptySet(),
    installedAt = "2026-12-03T10:00:00Z",
)

private fun testCatalog(mods: List<CompanionModSpec>): CompanionCatalog = CompanionCatalog(
    schema = CompanionCatalogVerifier.CATALOG_SCHEMA,
    repo = "justadudeinbulgaria/MeteorBounce",
    catalogVersion = 1,
    updatedAt = "2026-12-03T00:00:00Z",
    bundledModIds = setOf("fabric-api", "fabric-language-kotlin", "baritone-meteor", "liquidbounce"),
    bundledProjectIds = setOf("P7dR8mSH", "Ha28R6CL"),
    knownDependencyModIds = mapOf("eXts2L7r" to "placeholder-api"),
    mods = mods,
)

@Suppress("LongParameterList")
private fun spec(
    slug: String,
    projectId: String,
    fabricModId: String,
    name: String,
    category: String,
    tier: CompanionTier,
    defaultSelected: Boolean,
    integrationNote: String? = null,
): CompanionModSpec = CompanionModSpec(
    slug = slug,
    projectId = projectId,
    fabricModId = fabricModId,
    name = name,
    summary = "Summary for $name",
    category = category,
    tier = tier,
    defaultSelected = defaultSelected,
    versionConstraint = null,
    integrationNote = integrationNote,
)

@Suppress("LongParameterList")
private class FakeRuntimeEnv(
    private val modsDir: Path,
    private var state: CompanionStateFile = CompanionStateFile(),
    private val loadedMods: Map<String, String> = mapOf("minecraft" to TEST_MC_VERSION),
    private val enabledModules: Set<String> = emptySet(),
    override val isRestartRequired: Boolean = false,
    private val onOpenDirectory: (File) -> Unit = {},
    private val onInstall: suspend (List<String>, Boolean) -> CompanionBatchResult = { _, _ ->
        CompanionBatchResult(emptyList(), false, emptyList())
    },
    private val onRemove: suspend (String, Boolean) -> CompanionOperationResult = { id, _ ->
        CompanionOperationResult(id, id, id, "removed", "Removed $id")
    },
) : CompanionRuntimeEnv {
    val disabled = AtomicBoolean(false)
    val launcherManaged = AtomicBoolean(false)

    override val isDisabled: Boolean
        get() = disabled.get() || SelfDestruct.isDestructed

    override val isLauncherManaged: Boolean
        get() = launcherManaged.get()

    override fun shouldPromptInitialSetup(): Boolean =
        !isDisabled && !isLauncherManaged && !state.setupCompleted

    override fun loadState(): CompanionStateFile = state

    override fun markSetupCompleted() {
        state = state.copy(setupCompleted = true, setupCompletedAt = "2026-12-03T12:00:00Z")
    }

    override fun currentLoadedMods(): Map<String, String> = loadedMods

    override fun currentEnabledModuleNames(): Set<String> = enabledModules

    override fun resolveModsDir(): Path = modsDir

    override fun openDirectory(dir: File) = onOpenDirectory(dir)

    override suspend fun installProjects(
        projectIds: List<String>,
        markSetupCompleted: Boolean,
    ): CompanionBatchResult = onInstall(projectIds, markSetupCompleted)

    override suspend fun removeProject(projectId: String, force: Boolean): CompanionOperationResult =
        onRemove(projectId, force)
}

private data class FakeSearchHit(
    val projectId: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String,
    val downloads: Long,
)

private class FakeRouteModrinthServer(
    bindAnyLoopback: Boolean = false,
    private var sharedActive: AtomicInteger? = null,
    private var sharedPeak: AtomicInteger? = null,
) : AutoCloseable {
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(
        if (bindAnyLoopback) InetSocketAddress(0) else InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
        0,
    )
    private val versionsByProject = ConcurrentHashMap<String, String>()
    private val summariesByProject = ConcurrentHashMap<String, String>()
    private val activeVersionHits = AtomicInteger(0)

    val versionHits = AtomicInteger(0)
    val summaryHits = AtomicInteger(0)
    val peakConcurrentVersionHits = AtomicInteger(0)
    val searchRequests = CopyOnWriteArrayList<Map<String, String>>()

    fun attachSharedCounters(active: AtomicInteger, peak: AtomicInteger) {
        sharedActive = active
        sharedPeak = peak
    }

    @Volatile
    var versionResponseDelayMs: Long = 0L

    @Volatile
    var onVersionRequest: ((String) -> Unit)? = null

    @Volatile
    var searchHits: List<FakeSearchHit> = emptyList()

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = executor
        server.createContext("/", ::handleRequest)
        server.start()
    }

    @Suppress("LongParameterList")
    fun registerVersion(
        projectId: String,
        versionId: String,
        versionNumber: String,
        fileName: String,
        sizeBytes: Long,
        versionType: String = "release",
        dependencies: List<Pair<String, String>> = emptyList(),
    ) {
        val depsJson = dependencies.joinToString(",") { (depId, depType) ->
            """{"project_id":"$depId","version_id":null,"dependency_type":"$depType"}"""
        }
        versionsByProject[projectId] = """
            [
              {
                "id": "$versionId",
                "project_id": "$projectId",
                "version_number": "$versionNumber",
                "version_type": "$versionType",
                "date_published": "2026-12-03T10:00:00Z",
                "loaders": ["fabric"],
                "game_versions": ["$TEST_MC_VERSION"],
                "files": [
                  {
                    "filename": "$fileName",
                    "url": "$baseUrl/cdn/$fileName",
                    "size": $sizeBytes,
                    "primary": true,
                    "hashes": { "sha512": "$TEST_SHA512" }
                  }
                ],
                "dependencies": [$depsJson]
              }
            ]
        """.trimIndent()
    }

    fun registerProjectSummary(
        projectId: String,
        slug: String,
        title: String,
        loaders: List<String>,
    ) {
        val loadersJson = loaders.joinToString(",") { """"$it"""" }
        summariesByProject[projectId] = """{"id":"$projectId","slug":"$slug","title":"$title","loaders":[$loadersJson]}"""
    }

    private fun handleRequest(exchange: HttpExchange) {
        val path = exchange.requestURI.rawPath
        when {
            path.startsWith("/v2/project/") && path.endsWith("/version") -> handleVersion(exchange, path)
            path.startsWith("/v2/project/") -> handleProjectSummary(exchange, path)
            path == "/v2/search" -> handleSearch(exchange)
            else -> respond(exchange, 404, "{}")
        }
    }

    private fun handleProjectSummary(exchange: HttpExchange, path: String) {
        val projectId = path.removePrefix("/v2/project/")
        summaryHits.incrementAndGet()
        val body = summariesByProject[projectId]
        if (body == null) {
            respond(exchange, 404, "{}")
        } else {
            respond(exchange, 200, body)
        }
    }

    private fun handleVersion(exchange: HttpExchange, path: String) {
        val projectId = path.removePrefix("/v2/project/").removeSuffix("/version")
        versionHits.incrementAndGet()
        onVersionRequest?.invoke(projectId)
        val concurrent = activeVersionHits.incrementAndGet()
        peakConcurrentVersionHits.accumulateAndGet(concurrent, ::maxOf)
        val extActive = sharedActive?.incrementAndGet()
        if (extActive != null) sharedPeak?.accumulateAndGet(extActive, ::maxOf)
        try {
            if (versionResponseDelayMs > 0L) {
                Thread.sleep(versionResponseDelayMs)
            }
            respond(exchange, 200, versionsByProject[projectId] ?: "[]")
        } finally {
            sharedActive?.decrementAndGet()
            activeVersionHits.decrementAndGet()
        }
    }

    private fun handleSearch(exchange: HttpExchange) {
        searchRequests.add(parseQuery(exchange.requestURI.rawQuery.orEmpty()))
        val hitsJson = searchHits.joinToString(",") { hit ->
            """
                {
                  "project_id": "${hit.projectId}",
                  "slug": "${hit.slug}",
                  "title": "${hit.title}",
                  "description": "${hit.description}",
                  "author": "${hit.author}",
                  "downloads": ${hit.downloads},
                  "icon_url": null
                }
            """.trimIndent()
        }
        respond(exchange, 200, """{"hits":[$hitsJson]}""")
    }

    private fun parseQuery(raw: String): Map<String, String> =
        raw.split('&')
            .filter { it.isNotEmpty() }
            .associate { pair ->
                val idx = pair.indexOf('=')
                if (idx < 0) {
                    URLDecoder.decode(pair, StandardCharsets.UTF_8) to ""
                } else {
                    URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8) to
                        URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
                }
            }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}
