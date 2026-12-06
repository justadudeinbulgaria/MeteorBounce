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

import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.api.services.client.ReleaseVerifier
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class CompanionCatalogServiceTest {

    private val previousDestructed = SelfDestruct.isDestructed
    private val previousDisableProp = System.getProperty(CompanionCatalogService.DISABLE_PROPERTY)

    @BeforeEach
    fun setUp() {
        CompanionCatalogService.clearCache()
        SelfDestruct.isDestructed = false
        System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
    }

    @AfterEach
    fun tearDown() {
        CompanionCatalogService.clearCache()
        SelfDestruct.isDestructed = previousDestructed
        if (previousDisableProp == null) {
            System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        } else {
            System.setProperty(CompanionCatalogService.DISABLE_PROPERTY, previousDisableProp)
        }
    }

    private fun generateKeyPair() = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun signBytes(payload: ByteArray, privateKey: PrivateKey): String {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(privateKey)
        sig.update(payload)
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    private fun sampleCatalogJson(
        schema: String = CompanionCatalogVerifier.CATALOG_SCHEMA,
        repo: String = ReleaseVerifier.REPO_SLUG,
        catalogVersion: Any = 2,
        slug: String = "viafabricplus",
        projectId: String = "rIC2XJV4",
        fabricModId: String = "viafabricplus",
        name: String = "ViaFabricPlus",
        tier: String = "tested",
        minInclusive: String = "4.6.3",
        maxExclusive: String = "5.1.0",
        allowBeta: Boolean = false,
    ): ByteArray {
        val versionLiteral = if (catalogVersion is String) "\"$catalogVersion\"" else catalogVersion.toString()
        return """
            {
              "schema": "$schema",
              "repo": "$repo",
              "catalogVersion": $versionLiteral,
              "updatedAt": "2026-12-03T12:00:00Z",
              "bundledModIds": ["fabric-api", "fabric-language-kotlin", "baritone-meteor", "liquidbounce"],
              "bundledProjectIds": ["P7dR8mSH", "Ha28R6CL"],
              "knownDependencyModIds": {"eXts2L7r": "placeholder-api"},
              "mods": [
                {
                  "slug": "$slug",
                  "projectId": "$projectId",
                  "fabricModId": "$fabricModId",
                  "name": "$name",
                  "summary": "Multi-version server connector.",
                  "category": "network",
                  "tier": "$tier",
                  "defaultSelected": true,
                  "versionConstraint": {
                    "minInclusive": "$minInclusive",
                    "maxExclusive": "$maxExclusive",
                    "allowBeta": $allowBeta
                  },
                  "integrationNote": "Hooks into Multiplayer screen."
                }
              ]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun `loadBundledCatalog parses all 23 mods with expected tiers, ViaFabricPlus constraint, and bundled IDs`() {
        val bundled = CompanionCatalogService.loadBundledCatalog()

        assertEquals(CompanionCatalogVerifier.CATALOG_SCHEMA, bundled.schema)
        assertEquals(ReleaseVerifier.REPO_SLUG, bundled.repo)
        assertEquals(1, bundled.catalogVersion)
        assertEquals(23, bundled.mods.size)
        assertEquals(7, bundled.mods.count { it.tier == CompanionTier.TESTED })
        assertEquals(16, bundled.mods.count { it.tier == CompanionTier.CURATED })

        val vfp = bundled.mods.firstOrNull { it.slug == "viafabricplus" }
        assertNotNull(vfp)
        assertEquals("rIC2XJV4", vfp!!.projectId)
        assertEquals("viafabricplus", vfp.fabricModId)
        assertEquals(CompanionTier.TESTED, vfp.tier)
        assertTrue(vfp.defaultSelected)
        assertEquals(VersionConstraint("4.6.3", "5.0.0", allowBeta = false), vfp.versionConstraint)
        assertFalse(vfp.integrationNote.isNullOrBlank())

        val sodium = bundled.mods.first { it.slug == "sodium" }
        assertEquals(VersionConstraint(null, null, allowBeta = true), sodium.versionConstraint)

        val ferrite = bundled.mods.first { it.slug == "ferrite-core" }
        assertEquals(CompanionTier.CURATED, ferrite.tier)
        assertFalse(ferrite.defaultSelected)
        assertNull(ferrite.integrationNote)

        assertTrue(bundled.bundledProjectIds.contains("P7dR8mSH"))
        assertTrue(bundled.bundledProjectIds.contains("Ha28R6CL"))
        assertTrue(bundled.bundledModIds.contains("fabric-api"))
        assertTrue(bundled.bundledModIds.contains("fabric-language-kotlin"))
        assertEquals("placeholder-api", bundled.knownDependencyModIds["eXts2L7r"])
    }

    @Test
    fun `loadCatalog accepts validly Ed25519-signed remote catalog with catalogVersion greater or equal to bundled`() =
        runBlocking {
            val kp = generateKeyPair()
            val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
            val remoteBytes = sampleCatalogJson(catalogVersion = 2)
            val sig = signBytes(remoteBytes, kp.private)

            val loaded = CompanionCatalogService.loadCatalog(
                forceRefresh = true,
                remoteFetcher = { remoteBytes to "$sig\n" },
                publicKeySpkiBase64 = pub,
            )

            assertEquals(CatalogSource.SIGNED_REMOTE, loaded.source)
            assertEquals(2, loaded.catalog.catalogVersion)
            assertEquals(1, loaded.catalog.mods.size)
            assertEquals("5.1.0", loaded.catalog.mods.first().versionConstraint?.maxExclusive)
            assertEquals(ReleaseVerifier.publicKeyFingerprint(pub), loaded.keyFingerprint)

            val equalVersionBytes = sampleCatalogJson(catalogVersion = 1, maxExclusive = "5.0.5")
            val equalSig = signBytes(equalVersionBytes, kp.private)
            val equalLoaded = CompanionCatalogService.loadCatalog(
                forceRefresh = true,
                remoteFetcher = { equalVersionBytes to equalSig },
                publicKeySpkiBase64 = pub,
            )
            assertEquals(CatalogSource.SIGNED_REMOTE, equalLoaded.source)
            assertEquals(1, equalLoaded.catalog.catalogVersion)
        }

    private suspend fun assertFailsClosedToBundled(payload: ByteArray, signature: String, pubKey: String) {
        val loaded = CompanionCatalogService.loadCatalog(
            forceRefresh = true,
            remoteFetcher = { payload to signature },
            publicKeySpkiBase64 = pubKey,
        )
        assertEquals(CatalogSource.BUNDLED, loaded.source, "Expected fail-closed BUNDLED fallback")
        assertEquals(23, loaded.catalog.mods.size)
        val vfp = loaded.catalog.mods.first { it.slug == "viafabricplus" }
        assertEquals("5.0.0", vfp.versionConstraint?.maxExclusive)
    }

    @Test
    fun `Review Focus 2 - bad signature, wrong repo, malformed JSON, and downgrade replay fail closed to BUNDLED`() =
        runBlocking {
            val kp1 = generateKeyPair()
            val kp2 = generateKeyPair()
            val pub1 = Base64.getEncoder().encodeToString(kp1.public.encoded)

            val validRemote = sampleCatalogJson(catalogVersion = 3, maxExclusive = "9.9.9")
            val tamperedRemote = validRemote.copyOf().also { it[it.size - 10] = 'X'.code.toByte() }
            val wrongRepo = sampleCatalogJson(repo = "attacker/MeteorBounce", catalogVersion = 5)
            val wrongSchema = sampleCatalogJson(schema = "meteorbounce.companion-catalog.v2", catalogVersion = 5)
            val malformedJson = "{not-valid-json".toByteArray(StandardCharsets.UTF_8)
            val nonUtf8Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01)
            val downgradeZero = sampleCatalogJson(catalogVersion = 0, maxExclusive = "9.9.9")

            val cases = listOf(
                validRemote to signBytes(validRemote, kp2.private),
                tamperedRemote to signBytes(validRemote, kp1.private),
                validRemote to "not-base64!!!",
                wrongRepo to signBytes(wrongRepo, kp1.private),
                wrongSchema to signBytes(wrongSchema, kp1.private),
                malformedJson to signBytes(malformedJson, kp1.private),
                nonUtf8Bytes to signBytes(nonUtf8Bytes, kp1.private),
                downgradeZero to signBytes(downgradeZero, kp1.private),
            )
            for ((payload, signature) in cases) {
                assertFailsClosedToBundled(payload, signature, pub1)
            }

            // Explicit downgrade replay check even with valid Ed25519 signature: version 1 < minCatalogVersion 2
            val replayV1 = sampleCatalogJson(catalogVersion = 1, maxExclusive = "9.9.9")
            assertNull(
                CompanionCatalogVerifier.parseAndVerifyRemoteCatalog(
                    bytes = replayV1,
                    signatureBase64 = signBytes(replayV1, kp1.private),
                    minCatalogVersion = 2,
                    publicKeySpkiBase64 = pub1,
                ),
                "Validly signed older catalogVersion must be rejected as downgrade replay",
            )
        }

    @Test
    fun `parseAndVerifyRemoteCatalog rejects invalid mod fields, numeric versions, oversized payloads, and fetcher errors`() =
        runBlocking {
            val kp = generateKeyPair()
            val pub = Base64.getEncoder().encodeToString(kp.public.encoded)

            val invalidPayloads = listOf(
                sampleCatalogJson(catalogVersion = 2.5),
                sampleCatalogJson(catalogVersion = "2"),
                sampleCatalogJson(slug = "ViaFabricPlus"),
                sampleCatalogJson(slug = "a"),
                sampleCatalogJson(slug = "-viafabricplus"),
                sampleCatalogJson(tier = "unverified"),
                sampleCatalogJson(projectId = ""),
                sampleCatalogJson(fabricModId = "   "),
                sampleCatalogJson(name = ""),
            )
            for (payload in invalidPayloads) {
                assertFailsClosedToBundled(payload, signBytes(payload, kp.private), pub)
            }

            assertEquals(
                CatalogSource.BUNDLED,
                CompanionCatalogService.loadCatalog(forceRefresh = true, remoteFetcher = { null }, publicKeySpkiBase64 = pub).source,
            )
            assertEquals(
                CatalogSource.BUNDLED,
                CompanionCatalogService.loadCatalog(
                    forceRefresh = true,
                    remoteFetcher = { throw IOException("offline") },
                    publicKeySpkiBase64 = pub,
                ).source,
            )

            val oversized = ByteArray(CompanionCatalogVerifier.MAX_CATALOG_BYTES + 1) { ' '.code.toByte() }
            assertNull(
                CompanionCatalogVerifier.parseAndVerifyRemoteCatalog(
                    bytes = oversized,
                    signatureBase64 = signBytes(oversized, kp.private),
                    minCatalogVersion = 1,
                    publicKeySpkiBase64 = pub,
                ),
            )
        }

    @Test
    fun `isAllowedCatalogUrl accepts HTTPS raw githubusercontent and rejects HTTP, github, evil, userinfo, and traversal`() {
        assertTrue(
            CompanionCatalogVerifier.isAllowedCatalogUrl(
                "https://raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json"
            )
        )
        assertTrue(
            CompanionCatalogVerifier.isAllowedCatalogUrl(
                "https://raw.githubusercontent.com:443/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json"
            )
        )

        val rejected = listOf(
            "http://raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json",
            "https://github.com/justadudeinbulgaria/MeteorBounce/raw/main/docs/companion-catalog.json",
            "https://evil.com/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json",
            "https://raw.githubusercontent.com.evil.com/companion-catalog.json",
            "https://user@raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json",
            "https://user:pass@raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json",
            "https://raw.githubusercontent.com:8443/justadudeinbulgaria/MeteorBounce/main/docs/companion-catalog.json",
            "https://raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/../docs/companion-catalog.json",
            "",
            "   ",
        )
        for (url in rejected) {
            assertFalse(CompanionCatalogVerifier.isAllowedCatalogUrl(url), "URL must be rejected: $url")
        }
    }

    @Test
    fun `loadCatalog caches verified remote catalog and bypasses cache on forceRefresh`() = runBlocking {
        val kp = generateKeyPair()
        val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
        val fetchCount = AtomicInteger(0)

        val v2 = sampleCatalogJson(catalogVersion = 2)
        val v3 = sampleCatalogJson(catalogVersion = 3)
        val payloads = listOf(v2 to signBytes(v2, kp.private), v3 to signBytes(v3, kp.private))

        val fetcher: suspend () -> Pair<ByteArray, String>? = {
            val idx = fetchCount.getAndIncrement().coerceAtMost(payloads.lastIndex)
            payloads[idx]
        }

        val first = CompanionCatalogService.loadCatalog(
            forceRefresh = false,
            remoteFetcher = fetcher,
            publicKeySpkiBase64 = pub,
        )
        assertEquals(CatalogSource.SIGNED_REMOTE, first.source)
        assertEquals(2, first.catalog.catalogVersion)
        assertEquals(1, fetchCount.get())

        val second = CompanionCatalogService.loadCatalog(
            forceRefresh = false,
            remoteFetcher = fetcher,
            publicKeySpkiBase64 = pub,
        )
        assertEquals(CatalogSource.SIGNED_REMOTE, second.source)
        assertEquals(2, second.catalog.catalogVersion)
        assertEquals(1, fetchCount.get(), "Second call within TTL should hit in-memory cache")

        val refreshed = CompanionCatalogService.loadCatalog(
            forceRefresh = true,
            remoteFetcher = fetcher,
            publicKeySpkiBase64 = pub,
        )
        assertEquals(CatalogSource.SIGNED_REMOTE, refreshed.source)
        assertEquals(3, refreshed.catalog.catalogVersion)
        assertEquals(2, fetchCount.get(), "forceRefresh=true must bypass in-memory cache")
    }

    @Test
    fun `loadCatalog honors SelfDestruct and disableCompanionDownloader without network calls`() = runBlocking {
        val fetcherInvoked = AtomicBoolean(false)
        val guardFetcher: suspend () -> Pair<ByteArray, String>? = {
            fetcherInvoked.set(true)
            null
        }

        System.setProperty(CompanionCatalogService.DISABLE_PROPERTY, "true")
        val disabledLoaded = CompanionCatalogService.loadCatalog(
            forceRefresh = true,
            remoteFetcher = guardFetcher,
        )
        assertEquals(CatalogSource.BUNDLED, disabledLoaded.source)
        assertFalse(fetcherInvoked.get(), "Fetcher must not run when disabled via system property")

        System.clearProperty(CompanionCatalogService.DISABLE_PROPERTY)
        SelfDestruct.isDestructed = true
        val destructedLoaded = CompanionCatalogService.loadCatalog(
            forceRefresh = true,
            remoteFetcher = guardFetcher,
        )
        assertEquals(CatalogSource.BUNDLED, destructedLoaded.source)
        assertFalse(fetcherInvoked.get(), "Fetcher must not run when SelfDestruct.isDestructed is true")
    }
}
