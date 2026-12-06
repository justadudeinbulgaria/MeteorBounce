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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class ModrinthClientTest {

    private val previousDestructed = SelfDestruct.isDestructed
    private val previousDisableProp = System.getProperty(CompanionCatalogService.DISABLE_PROPERTY)
    private lateinit var server: FakeModrinthServer

    @BeforeEach
    fun setUp() {
        SelfDestruct.isDestructed = false
        System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        server = FakeModrinthServer()
    }

    @AfterEach
    fun tearDown() {
        server.close()
        SelfDestruct.isDestructed = previousDestructed
        if (previousDisableProp == null) {
            System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        } else {
            System.setProperty(CompanionCatalogService.DISABLE_PROPERTY, previousDisableProp)
        }
    }

    private fun testClient(): ModrinthClient = ModrinthClient(
        apiBaseUrl = server.baseUrl,
        allowedHosts = setOf("127.0.0.1"),
        requireHttps = false,
    )

    @Test
    fun `extractSemVerCore parses mc prefixes, fabric prefixes, suffixes, and plain versions`() {
        val client = ModrinthClient()

        assertEquals(Triple(0, 9, 4), client.extractSemVerCore("mc26.2-0.9.4-beta.1-fabric"))
        assertEquals(Triple(26, 6, 2), client.extractSemVerCore("fabric-26.2-26.6.2"))
        assertEquals(Triple(1, 16, 5), client.extractSemVerCore("1.16.5+26.2-fabric"))
        assertEquals(Triple(4, 6, 3), client.extractSemVerCore("4.6.3"))
        assertEquals(Triple(4, 6, 0), client.extractSemVerCore("v4.6"))
        assertNull(client.extractSemVerCore("unversioned-build"))
        assertNull(client.extractSemVerCore("999999999999.1.0"))
    }

    @Test
    fun `matchesConstraint enforces minInclusive, maxExclusive, allowBeta, and alpha restriction`() {
        val client = ModrinthClient()
        val strict = VersionConstraint("4.6.3", "5.0.0", allowBeta = false)
        assertTrue(client.matchesConstraint("4.6.3", "release", strict))
        assertTrue(client.matchesConstraint("mc26.2-4.6.4-fabric", "release", strict))
        assertFalse(client.matchesConstraint("4.6.2", "release", strict))
        assertFalse(client.matchesConstraint("5.0.0", "release", strict))
        assertFalse(client.matchesConstraint("4.7.0-beta.1", "beta", strict))
        assertFalse(client.matchesConstraint("4.7.0-alpha.1", "alpha", strict))

        val betaAllowed = VersionConstraint(null, null, allowBeta = true)
        assertTrue(client.matchesConstraint("1.0.0-beta.1", "beta", betaAllowed))
        assertFalse(client.matchesConstraint("1.0.0-alpha.1", "alpha", betaAllowed))
        assertTrue(client.matchesConstraint("1.0.0-alpha.1", "alpha", null))
    }

    @Test
    fun `resolveLatestVersion honors ViaFabricPlus constraint skipping 5_0_3 and selecting 4_6_3`() = runBlocking {
        val client = testClient()
        server.registerVersions(
            "viafabricplus",
            listOf(
                server.versionJson("v503", "rIC2XJV4", "5.0.3", "release", "2026-06-01T10:00:00Z", "via-5.0.3.jar"),
                server.versionJson("v500", "rIC2XJV4", "5.0.0", "release", "2026-05-20T10:00:00Z", "via-5.0.0.jar"),
                server.versionJson("v470b", "rIC2XJV4", "4.7.0-beta.1", "beta", "2026-05-10T10:00:00Z", "via-4.7.0-b1.jar"),
                server.versionJson("v463", "rIC2XJV4", "4.6.3", "release", "2026-04-01T10:00:00Z", "via-4.6.3.jar"),
                server.versionJson("v462", "rIC2XJV4", "4.6.2", "release", "2026-03-01T10:00:00Z", "via-4.6.2.jar"),
            ),
        )

        val resolved = client.resolveLatestVersion(
            idOrSlug = "viafabricplus",
            mcVersion = "26.2",
            constraint = VersionConstraint("4.6.3", "5.0.0", allowBeta = false),
        )

        assertNotNull(resolved)
        assertEquals("4.6.3", resolved!!.versionNumber)
        assertEquals("v463", resolved.versionId)
        assertEquals("rIC2XJV4", resolved.projectId)
        assertEquals("via-4.6.3.jar", resolved.file.fileName)
        assertEquals("[\"$MC_VERSION\"]", server.lastQueryParam("/v2/project/viafabricplus/version", "game_versions"))
        assertEquals("[\"fabric\"]", server.lastQueryParam("/v2/project/viafabricplus/version", "loaders"))
    }

    @Test
    fun `resolveLatestVersion applies release beta alpha precedence and rejects invalid files`() = runBlocking {
        val client = testClient()
        server.registerVersions(
            "open-alpha-only",
            listOf(
                server.versionJson("va1", "alphaOnly", "0.1.0-alpha.1", "alpha", "2026-04-01T00:00:00Z", "alpha.jar"),
            ),
        )
        server.registerVersions(
            "bad-files-then-beta",
            listOf(
                server.versionJson(
                    id = "vBadHash",
                    projectId = "bftb",
                    versionNumber = "2.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "bad.jar",
                    sha512 = "not-a-valid-sha512",
                ),
                server.versionJson(
                    id = "vTooBig",
                    projectId = "bftb",
                    versionNumber = "1.9.0",
                    versionType = "release",
                    datePublished = "2026-04-20T00:00:00Z",
                    fileName = "huge.jar",
                    sizeBytes = ModrinthClient.MAX_FILE_SIZE + 1L,
                ),
                server.versionJson(
                    id = "vBeta",
                    projectId = "bftb",
                    versionNumber = "1.5.0-beta.2",
                    versionType = "beta",
                    datePublished = "2026-04-10T00:00:00Z",
                    fileName = "beta.jar",
                ),
            ),
        )

        assertNull(
            client.resolveLatestVersion("open-alpha-only", MC_VERSION, VersionConstraint(null, null, allowBeta = true)),
            "Alpha versions must never match when a catalog VersionConstraint is active",
        )
        assertEquals("0.1.0-alpha.1", client.resolveLatestVersion("open-alpha-only", MC_VERSION, null)?.versionNumber)
        assertEquals("1.5.0-beta.2", client.resolveLatestVersion("bad-files-then-beta", MC_VERSION, null)?.versionNumber)
    }

    @Test
    fun `buildInstallPlan for iris auto-adds sodium with autoDependency and requiredBy`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "YL57xq9U",
            listOf(
                server.versionJson(
                    id = "vIris",
                    projectId = "YL57xq9U",
                    versionNumber = "1.8.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "iris-1.8.0.jar",
                    dependencies = listOf(
                        FakeClientDep("AANobbMI", "required"),
                        FakeClientDep("optionalProj", "optional"),
                    ),
                ),
            ),
        )
        server.registerVersions(
            "AANobbMI",
            listOf(
                server.versionJson("vSodium", "AANobbMI", "0.6.5", "release", "2026-05-02T00:00:00Z", "sodium-0.6.5.jar"),
            ),
        )

        val plan = client.buildInstallPlan(
            projectIds = listOf("YL57xq9U"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = setOf("fabric-api", "liquidbounce"),
            managedProjectIds = emptySet(),
        )

        assertTrue(plan.unresolvedErrors.isEmpty(), "Expected zero errors: ${plan.unresolvedErrors}")
        val iris = plan.entries.firstOrNull { it.projectId == "YL57xq9U" }
        val sodium = plan.entries.firstOrNull { it.projectId == "AANobbMI" }
        assertNotNull(iris)
        assertNotNull(sodium)
        assertFalse(iris!!.autoDependency)
        assertTrue(sodium!!.autoDependency)
        assertEquals(setOf("YL57xq9U"), sodium.requiredBy)
        assertEquals(2, plan.entries.size)
    }

    @Test
    fun `buildInstallPlan for modmenu skips bundled fabric-api and pulls placeholder-api unless loaded`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "mOgUt4GM",
            listOf(
                server.versionJson(
                    id = "vModMenu",
                    projectId = "mOgUt4GM",
                    versionNumber = "14.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "modmenu-14.0.0.jar",
                    dependencies = listOf(
                        FakeClientDep("P7dR8mSH", "required"),
                        FakeClientDep("eXts2L7r", "required"),
                    ),
                ),
            ),
        )
        server.registerVersions(
            "eXts2L7r",
            listOf(
                server.versionJson("vPlaceholder", "eXts2L7r", "2.6.0", "release", "2026-05-01T00:00:00Z", "placeholder-api.jar"),
            ),
        )
        server.registerProject("eXts2L7r", "placeholder-api", "Placeholder API", listOf("fabric"))

        val withMissingDep = client.buildInstallPlan(
            projectIds = listOf("mOgUt4GM"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = setOf("fabric-api", "liquidbounce"),
            managedProjectIds = emptySet(),
        )
        assertTrue(withMissingDep.unresolvedErrors.isEmpty())
        assertTrue("P7dR8mSH" in withMissingDep.skippedBundled)
        val placeholderEntry = withMissingDep.entries.firstOrNull { it.projectId == "eXts2L7r" }
        assertNotNull(placeholderEntry)
        assertTrue(placeholderEntry!!.autoDependency)
        assertEquals(setOf("mOgUt4GM"), placeholderEntry.requiredBy)

        val withLoadedDep = client.buildInstallPlan(
            projectIds = listOf("mOgUt4GM"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = setOf("fabric-api", "liquidbounce", "placeholder-api"),
            managedProjectIds = emptySet(),
        )
        assertEquals(listOf("mOgUt4GM"), withLoadedDep.entries.map { it.projectId })
        assertTrue("P7dR8mSH" in withLoadedDep.skippedBundled)
    }

    @Test
    fun `Review Focus 1 - zoomify skips non-Fabric KotlinLangForge dep and bundled deps without errors`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "w7ThoJFB",
            listOf(
                server.versionJson(
                    id = "vZoomify",
                    projectId = "w7ThoJFB",
                    versionNumber = "2.15.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "zoomify-2.15.0.jar",
                    loaders = listOf("fabric", "neoforge"),
                    dependencies = listOf(
                        FakeClientDep("1vrSzlao", "required"),
                        FakeClientDep("P7dR8mSH", "required"),
                        FakeClientDep("Ha28R6CL", "required"),
                        FakeClientDep("1eAoo2KR", "required"),
                    ),
                ),
            ),
        )
        server.registerVersions("1vrSzlao", emptyList())
        server.registerProject("1vrSzlao", "kotlinlangforge", "KotlinLangForge", listOf("forge", "neoforge"))
        server.registerVersions(
            "1eAoo2KR",
            listOf(
                server.versionJson(
                    id = "vYacl",
                    projectId = "1eAoo2KR",
                    versionNumber = "3.6.6+26.2-fabric",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "yacl-3.6.6.jar",
                    dependencies = listOf(FakeClientDep("P7dR8mSH", "required")),
                ),
            ),
        )
        server.registerProject("1eAoo2KR", "yacl", "YetAnotherConfigLib", listOf("fabric"))

        val plan = client.buildInstallPlan(
            projectIds = listOf("w7ThoJFB"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = setOf("fabric-api", "fabric-language-kotlin", "liquidbounce"),
            managedProjectIds = emptySet(),
        )

        assertTrue(plan.unresolvedErrors.isEmpty(), "Expected zero unresolved errors: ${plan.unresolvedErrors}")
        assertTrue("P7dR8mSH" in plan.skippedBundled)
        assertTrue("Ha28R6CL" in plan.skippedBundled)
        assertEquals(listOf("1vrSzlao"), plan.skippedNonFabricDeps)
        assertEquals(setOf("w7ThoJFB", "1eAoo2KR"), plan.entries.map { it.projectId }.toSet())
        val yacl = plan.entries.first { it.projectId == "1eAoo2KR" }
        assertTrue(yacl.autoDependency)
        assertEquals(setOf("w7ThoJFB"), yacl.requiredBy)
    }

    @Test
    fun `buildInstallPlan reports genuine missing Fabric dependency in unresolvedErrors`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "rootMod",
            listOf(
                server.versionJson(
                    id = "vRoot",
                    projectId = "rootMod",
                    versionNumber = "1.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "root-1.0.0.jar",
                    dependencies = listOf(FakeClientDep("missingFab", "required")),
                ),
            ),
        )
        server.registerProject("rootMod", "root-mod", "Root Mod", listOf("fabric"))
        server.registerVersions("missingFab", emptyList())
        server.registerProject("missingFab", "missing-fab", "Missing Fabric Lib", listOf("fabric"))

        val plan = client.buildInstallPlan(
            projectIds = listOf("rootMod"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )

        assertTrue(plan.skippedNonFabricDeps.isEmpty())
        assertEquals(1, plan.unresolvedErrors.size)
        assertTrue(
            plan.unresolvedErrors.single().contains("missingFab") ||
                plan.unresolvedErrors.single().contains("Missing Fabric Lib"),
        )
    }

    @Test
    fun `buildInstallPlan terminates cleanly on cyclic dependencies A to B to A`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "cycA",
            listOf(
                server.versionJson(
                    id = "vA",
                    projectId = "cycA",
                    versionNumber = "1.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "cycA.jar",
                    dependencies = listOf(FakeClientDep("cycB", "required")),
                ),
            ),
        )
        server.registerProject("cycA", "cyc-a", "Cycle A", listOf("fabric"))
        server.registerVersions(
            "cycB",
            listOf(
                server.versionJson(
                    id = "vB",
                    projectId = "cycB",
                    versionNumber = "1.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "cycB.jar",
                    dependencies = listOf(FakeClientDep("cycA", "required")),
                ),
            ),
        )
        server.registerProject("cycB", "cyc-b", "Cycle B", listOf("fabric"))

        val cyclePlan = client.buildInstallPlan(
            projectIds = listOf("cycA"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )
        assertTrue(cyclePlan.unresolvedErrors.isEmpty())
        assertEquals(setOf("cycA", "cycB"), cyclePlan.entries.map { it.projectId }.toSet())
        assertEquals(1, server.hitCount("/v2/project/cycA/version"))
        assertEquals(1, server.hitCount("/v2/project/cycB/version"))
    }

    @Test
    fun `buildInstallPlan enforces dependency depth cap 4`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        for (i in 0..5) {
            val id = "chain$i"
            val deps = if (i < 5) listOf(FakeClientDep("chain${i + 1}", "required")) else emptyList()
            server.registerVersions(
                id,
                listOf(
                    server.versionJson("v$i", id, "1.0.0", "release", "2026-05-01T00:00:00Z", "$id.jar", dependencies = deps),
                ),
            )
            server.registerProject(id, id, "Chain $i", listOf("fabric"))
        }

        val deepPlan = client.buildInstallPlan(
            projectIds = listOf("chain0"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )
        assertEquals((0..4).map { "chain$it" }.toSet(), deepPlan.entries.map { it.projectId }.toSet())
        assertEquals(0, server.hitCount("/v2/project/chain5/version"))
        assertEquals(1, deepPlan.unresolvedErrors.size)
    }

    @Test
    fun `searchMods elevates catalog hits to TESTED or CURATED and stamps non-catalog hits as UNVERIFIED`() =
        runBlocking {
            val catalog = CompanionCatalogService.loadBundledCatalog()
            val client = testClient()

            server.registerSearchHits(
                listOf(
                    FakeClientSearchHit("rIC2XJV4", "viafabricplus", "ViaFabricPlus", "Multi-version", "FlorianMichael", 1_000_000L),
                    FakeClientSearchHit("w7ThoJFB", "zoomify", "Zoomify", "Zoom mod", "isXander", 900_000L),
                    FakeClientSearchHit("u9999999", "random-hud", "Random HUD", "Unverified community mod", "someone", 42L),
                ),
            )

            val hits = client.searchMods("hud", MC_VERSION, catalog, limit = 15)

            assertEquals(3, hits.size)
            assertEquals("15", server.lastQueryParam("/v2/search", "limit"))
            assertTrue(server.lastQueryParam("/v2/search", "facets")?.contains("versions:$MC_VERSION") == true)

            val vfp = hits[0]
            assertEquals(CompanionTier.TESTED, vfp.tier)
            assertEquals("viafabricplus", vfp.fabricModId)
            assertEquals(VersionConstraint("4.6.3", "5.0.0", allowBeta = false), vfp.versionConstraint)

            val zoomify = hits[1]
            assertEquals(CompanionTier.CURATED, zoomify.tier)
            assertEquals("zoomify", zoomify.fabricModId)

            val unknown = hits[2]
            assertEquals(CompanionTier.UNVERIFIED, unknown.tier)
            assertNull(unknown.fabricModId)
            assertNull(unknown.versionConstraint)
        }

    @Test
    fun `openVerifiedDownloadStream allows trusted redirect and rejects untrusted redirect with IOException`() =
        runBlocking {
            val client = testClient()
            val expectedBytes = "PK-fake-jar-bytes".toByteArray(StandardCharsets.UTF_8)
            server.registerBinary("/cdn/good.jar", expectedBytes)
            server.registerRedirect("/cdn/redirect-good.jar", "/cdn/good.jar")
            server.registerRedirect("/cdn/redirect-loop.jar", "/cdn/redirect-loop.jar")

            FakeModrinthServer().use { untrustedServer ->
                untrustedServer.registerBinary("/evil.jar", "EVIL".toByteArray(StandardCharsets.UTF_8))
                val evilTarget = "http://localhost:${untrustedServer.port}/evil.jar"
                server.registerRedirect("/cdn/redirect-evil.jar", evilTarget)

                val downloaded = client.openVerifiedDownloadStream("${server.baseUrl}/cdn/redirect-good.jar").use {
                    it.readBytes()
                }
                assertArrayEquals(expectedBytes, downloaded)

                var untrustedThrew = false
                try {
                    client.openVerifiedDownloadStream("${server.baseUrl}/cdn/redirect-evil.jar").close()
                } catch (_: IOException) {
                    untrustedThrew = true
                }
                assertTrue(untrustedThrew, "Untrusted redirect must throw IOException")
                assertEquals(0, untrustedServer.totalRequests(), "Untrusted host must never be contacted")

                var loopThrew = false
                try {
                    client.openVerifiedDownloadStream("${server.baseUrl}/cdn/redirect-loop.jar").close()
                } catch (_: IOException) {
                    loopThrew = true
                }
                assertTrue(loopThrew, "Redirect loop > 5 hops must throw IOException")
            }
        }

    @Test
    fun `default ModrinthClient enforces strict HTTPS allowlist, size bounds, and SelfDestruct`() =
        runBlocking {
            val prodClient = ModrinthClient()
            assertTrue(prodClient.isAllowedModrinthUrl("https://api.modrinth.com/v2/search"))
            assertTrue(prodClient.isAllowedModrinthUrl("https://cdn.modrinth.com/data/A/versions/B/mod.jar"))

            val disallowed = listOf(
                "http://api.modrinth.com/v2/search",
                "https://evil.com/mod.jar",
                "https://api.modrinth.com.evil.com/v2/search",
                "https://user:pass@cdn.modrinth.com/mod.jar",
                "https://cdn.modrinth.com:8443/mod.jar",
                "https://cdn.modrinth.com/data/../secret.jar",
                "http://127.0.0.1:8080/v2/search",
            )
            for (url in disallowed) {
                assertFalse(prodClient.isAllowedModrinthUrl(url), "Must reject URL: $url")
            }

            assertThrows(IllegalArgumentException::class.java) {
                ModrinthClient(apiBaseUrl = "http://api.modrinth.com", allowedHosts = setOf("api.modrinth.com"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                ModrinthClient(
                    apiBaseUrl = "http://evil.com",
                    allowedHosts = setOf("evil.com"),
                    requireHttps = false,
                )
            }

            val client = testClient()
            server.registerRawVersions("oversized", " ".repeat(ModrinthClient.MAX_API_BYTES + 16))
            assertNull(client.resolveLatestVersion("oversized", MC_VERSION))

            server.registerOversizedBinary("/cdn/oversized.jar", ModrinthClient.MAX_FILE_SIZE + 1L)
            var oversizedThrew = false
            try {
                client.openVerifiedDownloadStream("${server.baseUrl}/cdn/oversized.jar").close()
            } catch (_: IOException) {
                oversizedThrew = true
            }
            assertTrue(oversizedThrew, "Download exceeding MAX_FILE_SIZE must throw IOException")

            val requestsBeforeDestruct = server.totalRequests()
            server.registerVersions("sodium", emptyList())
            SelfDestruct.isDestructed = true
            assertNull(client.resolveLatestVersion("sodium", MC_VERSION))
            assertEquals(requestsBeforeDestruct, server.totalRequests())
        }
}

internal class ModrinthClientSafetyTest {

    private val previousDestructed = SelfDestruct.isDestructed
    private val previousDisableProp = System.getProperty(CompanionCatalogService.DISABLE_PROPERTY)
    private lateinit var server: FakeModrinthServer

    @BeforeEach
    fun setUp() {
        SelfDestruct.isDestructed = false
        System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        server = FakeModrinthServer()
    }

    @AfterEach
    fun tearDown() {
        server.close()
        SelfDestruct.isDestructed = previousDestructed
        if (previousDisableProp == null) {
            System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        } else {
            System.setProperty(CompanionCatalogService.DISABLE_PROPERTY, previousDisableProp)
        }
    }

    private fun testClient(): ModrinthClient = ModrinthClient(
        apiBaseUrl = server.baseUrl,
        allowedHosts = setOf("127.0.0.1"),
        requireHttps = false,
    )

    @Test
    fun `resolveLatestVersion propagates CancellationException during in-flight HTTP request`() = runBlocking {
        val client = testClient()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.registerGatedPath("/v2/project/slow-mod/version", arrived, release)
        server.registerVersions("slow-mod", emptyList())

        var caughtCancellation: CancellationException? = null
        try {
            coroutineScope {
                val job = launch(Dispatchers.Default) {
                    try {
                        client.resolveLatestVersion("slow-mod", MC_VERSION)
                    } catch (ce: CancellationException) {
                        caughtCancellation = ce
                        throw ce
                    }
                }
                assertTrue(arrived.await(5, TimeUnit.SECONDS), "Server must receive in-flight request")
                job.cancel(CancellationException("caller cancelled mid-flight"))
                job.join()
            }
        } finally {
            release.countDown()
        }
        assertNotNull(caughtCancellation, "In-flight resolveLatestVersion must throw CancellationException directly")
    }

    @Test
    fun `buildInstallPlan skips bundled mods passed by slug or resolved via alias`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()

        server.registerVersions(
            "fabric-api",
            listOf(server.versionJson("vFabApi", "P7dR8mSH", "0.145.0", "release", "2026-05-01T00:00:00Z", "fabric-api.jar")),
        )
        server.registerVersions(
            "fabric-api-alias",
            listOf(server.versionJson("vFabAlias", "P7dR8mSH", "0.145.0", "release", "2026-05-01T00:00:00Z", "fabric-api.jar")),
        )
        server.registerVersions(
            "kotlin-slug-alias",
            listOf(server.versionJson("vKotAlias", "customKotId", "1.13.0", "release", "2026-05-01T00:00:00Z", "flk.jar")),
        )
        server.registerProject("customKotId", "fabric-language-kotlin", "Fabric Language Kotlin", listOf("fabric"))
        server.registerVersions(
            "depParent",
            listOf(
                server.versionJson(
                    id = "vParent",
                    projectId = "depParent",
                    versionNumber = "1.0.0",
                    versionType = "release",
                    datePublished = "2026-05-01T00:00:00Z",
                    fileName = "parent.jar",
                    dependencies = listOf(
                        FakeClientDep("fabric-language-kotlin", "required"),
                        FakeClientDep("fabric-api-alias", "required"),
                    ),
                ),
            ),
        )
        server.registerProject("depParent", "dep-parent", "Dep Parent", listOf("fabric"))

        val rootBundledPlan = client.buildInstallPlan(
            projectIds = listOf("fabric-api", "liquidbounce", "fabric-api-alias", "kotlin-slug-alias"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )

        assertTrue(rootBundledPlan.entries.isEmpty(), "Bundled mods and aliases must never enter install plan")
        assertTrue(rootBundledPlan.unresolvedErrors.isEmpty(), "Expected zero errors: ${rootBundledPlan.unresolvedErrors}")
        assertEquals(0, server.hitCount("/v2/project/fabric-api/version"))
        assertTrue("fabric-api" in rootBundledPlan.skippedBundled)
        assertTrue("liquidbounce" in rootBundledPlan.skippedBundled)
        assertTrue("P7dR8mSH" in rootBundledPlan.skippedBundled)
        assertTrue("customKotId" in rootBundledPlan.skippedBundled)

        val depBundledPlan = client.buildInstallPlan(
            projectIds = listOf("depParent"),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )
        assertEquals(listOf("depParent"), depBundledPlan.entries.map { it.projectId })
        assertTrue("fabric-language-kotlin" in depBundledPlan.skippedBundled)
        assertTrue("P7dR8mSH" in depBundledPlan.skippedBundled)
        assertTrue(depBundledPlan.unresolvedErrors.isEmpty())
    }

    @Test
    fun `isSafeIdentifier rejects single-dot identifier before HTTP requests or JSON acceptance`() = runBlocking {
        val catalog = CompanionCatalogService.loadBundledCatalog()
        val client = testClient()
        val initialRequests = server.totalRequests()

        assertNull(client.resolveLatestVersion(".", MC_VERSION))
        assertNull(client.resolveLatestVersion("  .  ", MC_VERSION))
        assertNull(client.fetchProjectSummary("."))
        assertEquals(initialRequests, server.totalRequests(), "Single-dot identifier must never trigger HTTP")

        val plan = client.buildInstallPlan(
            projectIds = listOf("."),
            mcVersion = MC_VERSION,
            catalog = catalog,
            loadedFabricModIds = emptySet(),
            managedProjectIds = emptySet(),
        )
        assertTrue(plan.entries.isEmpty())
        assertEquals(listOf("Invalid Modrinth project identifier '.'."), plan.unresolvedErrors)
        assertEquals(initialRequests, server.totalRequests())

        server.registerVersions(
            "dotIdProj",
            listOf(server.versionJson(".", "dotIdProj", "1.0.0", "release", "2026-05-01T00:00:00Z", "dot.jar")),
        )
        server.registerProject("dotSummary", "dot-summary", "Dot Summary", listOf("fabric"))
        assertNull(client.resolveLatestVersion("dotIdProj", MC_VERSION))
    }
}

private const val MC_VERSION = "26.2"
private val VALID_SHA512 = "a".repeat(128)

private data class FakeClientDep(val projectId: String, val type: String)

private data class FakeClientSearchHit(
    val projectId: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String,
    val downloads: Long,
)

private class FakeModrinthServer : AutoCloseable {
        private val gson = Gson()
        private val executor = Executors.newCachedThreadPool()
        private val httpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        private val versionPayloads = ConcurrentHashMap<String, String>()
        private val projectPayloads = ConcurrentHashMap<String, String>()
        private val binaryPayloads = ConcurrentHashMap<String, ByteArray>()
        private val oversizedPaths = ConcurrentHashMap<String, Long>()
        private val gatedPaths = ConcurrentHashMap<String, Pair<CountDownLatch, CountDownLatch>>()
        private val redirects = ConcurrentHashMap<String, String>()
        private val hitCounts = ConcurrentHashMap<String, AtomicInteger>()
        private val queryParams = ConcurrentHashMap<String, Map<String, String>>()
        private val totalHits = AtomicInteger(0)
        @Volatile
        private var searchPayload: String = """{"hits":[],"offset":0,"limit":20,"total_hits":0}"""

        val port: Int get() = httpServer.address.port
        val baseUrl: String get() = "http://127.0.0.1:$port"

        init {
            httpServer.executor = executor
            httpServer.createContext("/") { exchange ->
                handle(exchange)
            }
            httpServer.start()
        }

        fun totalRequests(): Int = totalHits.get()

        fun hitCount(path: String): Int = hitCounts[path]?.get() ?: 0

        fun lastQueryParam(path: String, key: String): String? = queryParams[path]?.get(key)

        fun registerVersions(idOrSlug: String, versions: List<Map<String, Any?>>) {
            versionPayloads[idOrSlug] = gson.toJson(versions)
        }

        fun registerRawVersions(idOrSlug: String, rawBody: String) {
            versionPayloads[idOrSlug] = rawBody
        }

        fun registerProject(id: String, slug: String, title: String, loaders: List<String>) {
            projectPayloads[id] = gson.toJson(
                mapOf("id" to id, "slug" to slug, "title" to title, "loaders" to loaders),
            )
        }

        fun registerSearchHits(hits: List<FakeClientSearchHit>) {
            val mapped = hits.map { hit ->
                mapOf(
                    "project_id" to hit.projectId,
                    "slug" to hit.slug,
                    "title" to hit.title,
                    "description" to hit.description,
                    "author" to hit.author,
                    "downloads" to hit.downloads,
                    "icon_url" to "$baseUrl/cdn/${hit.slug}.png",
                )
            }
            searchPayload = gson.toJson(
                mapOf("hits" to mapped, "offset" to 0, "limit" to 20, "total_hits" to mapped.size),
            )
        }

        fun registerBinary(path: String, bytes: ByteArray) {
            binaryPayloads[path] = bytes
        }

        fun registerOversizedBinary(path: String, declaredLength: Long) {
            oversizedPaths[path] = declaredLength
        }

        fun registerGatedPath(path: String, arrived: CountDownLatch, release: CountDownLatch) {
            gatedPaths[path] = arrived to release
        }

        fun registerRedirect(path: String, location: String) {
            redirects[path] = location
        }

        @Suppress("LongParameterList")
        fun versionJson(
            id: String,
            projectId: String,
            versionNumber: String,
            versionType: String,
            datePublished: String,
            fileName: String,
            loaders: List<String> = listOf("fabric"),
            sha512: String = VALID_SHA512,
            sizeBytes: Long = 1024L,
            dependencies: List<FakeClientDep> = emptyList(),
        ): Map<String, Any?> = mapOf(
            "id" to id,
            "project_id" to projectId,
            "version_number" to versionNumber,
            "version_type" to versionType,
            "date_published" to datePublished,
            "loaders" to loaders,
            "game_versions" to listOf(MC_VERSION),
            "files" to listOf(
                mapOf(
                    "hashes" to mapOf("sha512" to sha512),
                    "url" to "$baseUrl/cdn/$fileName",
                    "filename" to fileName,
                    "primary" to true,
                    "size" to sizeBytes,
                ),
            ),
            "dependencies" to dependencies.map { dep ->
                mapOf(
                    "project_id" to dep.projectId,
                    "version_id" to null,
                    "dependency_type" to dep.type,
                )
            },
        )

        private fun handle(exchange: HttpExchange) {
            val path = exchange.requestURI.rawPath ?: "/"
            totalHits.incrementAndGet()
            hitCounts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
            queryParams[path] = parseQuery(exchange.requestURI.rawQuery)

            val gate = gatedPaths[path]
            if (gate != null) {
                gate.first.countDown()
                gate.second.await(5, TimeUnit.SECONDS)
            }

            val redirectTarget = redirects[path]
            if (redirectTarget != null) {
                exchange.responseHeaders.add("Location", redirectTarget)
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
                return
            }

            val binary = binaryPayloads[path]
            if (binary != null) {
                exchange.sendResponseHeaders(200, binary.size.toLong())
                exchange.responseBody.use { it.write(binary) }
                return
            }

            val oversizedLength = oversizedPaths[path]
            if (oversizedLength != null) {
                exchange.sendResponseHeaders(200, oversizedLength)
                exchange.close()
                return
            }

            val body = resolveJsonBody(path)
            if (body == null) {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
                return
            }
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        private fun resolveJsonBody(path: String): String? = when {
            path == "/v2/search" -> searchPayload
            path.startsWith("/v2/project/") && path.endsWith("/version") -> {
                val id = path.removePrefix("/v2/project/").removeSuffix("/version")
                versionPayloads[id]
            }
            path.startsWith("/v2/project/") -> {
                val id = path.removePrefix("/v2/project/")
                projectPayloads[id]
            }
            else -> null
        }

        private fun parseQuery(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            return rawQuery.split('&')
                .mapNotNull { part ->
                    val idx = part.indexOf('=')
                    if (idx <= 0) {
                        null
                    } else {
                        val k = URLDecoder.decode(part.substring(0, idx), StandardCharsets.UTF_8)
                        val v = URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8)
                        k to v
                    }
                }
                .toMap()
        }

    override fun close() {
        httpServer.stop(0)
        executor.shutdownNow()
    }
}
