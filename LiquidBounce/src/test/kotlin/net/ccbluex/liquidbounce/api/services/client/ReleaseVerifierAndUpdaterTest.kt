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

import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64

internal class ReleaseVerifierAndUpdaterTest {

    private fun generateKeyPair() = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun signBytes(payload: ByteArray, privateKey: PrivateKey): String {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(privateKey)
        sig.update(payload)
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sampleManifestJson(
        schemaVersion: Any = 1,
        repo: String = ReleaseVerifier.REPO_SLUG,
        version: String = "0.40.2",
        mcVersion: String = "26.2",
        jarName: String = "meteorbounce-0.40.2.jar",
        jarSha256: String = "a".repeat(64),
        jarSizeBytes: Any = 1024L,
        releaseUrl: String = "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2",
        releasedAt: String = "2026-12-01T21:00:00Z",
        notes: String = "Signed test release",
    ): ByteArray {
        val schemaLiteral = if (schemaVersion is String) "\"$schemaVersion\"" else schemaVersion.toString()
        val sizeLiteral = if (jarSizeBytes is String) "\"$jarSizeBytes\"" else jarSizeBytes.toString()
        return """
            {
              "schemaVersion": $schemaLiteral,
              "repo": "$repo",
              "version": "$version",
              "minecraftVersion": "$mcVersion",
              "jarName": "$jarName",
              "jarSha256": "$jarSha256",
              "jarSizeBytes": $sizeLiteral,
              "releaseUrl": "$releaseUrl",
              "releasedAt": "$releasedAt",
              "notes": "$notes"
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun `pinned public key decodes cleanly and matches official SHA-256 fingerprint`() {
        assertEquals(
            "SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2",
            ReleaseVerifier.publicKeyFingerprint()
        )
        assertFalse(ReleaseVerifier.verifySignature("hello".toByteArray(), Base64.getEncoder().encodeToString(ByteArray(64))))
    }

    @Test
    fun `verifySignature accepts valid Ed25519 signature with whitespace and rejects tampering or wrong key`() {
        val kp1 = generateKeyPair()
        val kp2 = generateKeyPair()
        val pub1 = Base64.getEncoder().encodeToString(kp1.public.encoded)
        val pub2 = Base64.getEncoder().encodeToString(kp2.public.encoded)

        val payload = sampleManifestJson()
        val sig = signBytes(payload, kp1.private)

        assertTrue(ReleaseVerifier.verifySignature(payload, "$sig\n", pub1))
        assertFalse(ReleaseVerifier.verifySignature(payload, sig, pub2))

        val tampered = payload.copyOf().also { it[it.size - 3] = 'X'.code.toByte() }
        assertFalse(ReleaseVerifier.verifySignature(tampered, sig, pub1))
        assertFalse(ReleaseVerifier.verifySignature(payload, "not-valid-base64!!!", pub1))
        assertFalse(
            ReleaseVerifier.verifySignature(payload, Base64.getEncoder().encodeToString(ByteArray(63)), pub1)
        )
    }

    @Test
    fun `parseAndVerifyManifest validates schema, repo, jarName path traversal, SHA-256, size, and URL`() {
        val kp = generateKeyPair()
        val pub = Base64.getEncoder().encodeToString(kp.public.encoded)

        val validBytes = sampleManifestJson()
        val valid = ReleaseVerifier.parseAndVerifyManifest(validBytes, signBytes(validBytes, kp.private), publicKeySpkiBase64 = pub)
        assertNotNull(valid)
        assertEquals("0.40.2", valid!!.version)
        assertEquals("26.2", valid.minecraftVersion)
        assertEquals("meteorbounce-0.40.2.jar", valid.jarArtifact.name)
        assertEquals(1024L, valid.jarArtifact.sizeBytes)

        val invalidManifests = listOf(
            sampleManifestJson(schemaVersion = 2),
            sampleManifestJson(schemaVersion = "1"),
            sampleManifestJson(repo = "attacker/MeteorBounce"),
            sampleManifestJson(version = "not-semver"),
            sampleManifestJson(mcVersion = "invalid-mc"),
            sampleManifestJson(jarName = "../evil.jar"),
            sampleManifestJson(jarName = "meteorbounce-../evil.jar"),
            sampleManifestJson(jarName = "sub/meteorbounce-0.40.2.jar"),
            sampleManifestJson(jarName = "evil-0.40.2.jar"),
            sampleManifestJson(jarSha256 = "z".repeat(64)),
            sampleManifestJson(jarSha256 = "abcd"),
            sampleManifestJson(jarSizeBytes = 0L),
            sampleManifestJson(jarSizeBytes = 300_000_000L),
            sampleManifestJson(jarSizeBytes = "1024"),
            sampleManifestJson(releaseUrl = "https://evil.example/releases/tag/v0.40.2"),
            sampleManifestJson(releaseUrl = "http://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2"),
        )

        for (bad in invalidManifests) {
            val sig = signBytes(bad, kp.private)
            assertNull(
                ReleaseVerifier.parseAndVerifyManifest(bad, sig, publicKeySpkiBase64 = pub),
                "Manifest must be rejected: ${String(bad, StandardCharsets.UTF_8)}"
            )
        }
    }

    @Test
    fun `isCompatibleMinecraftVersion enforces same major minor Minecraft release`() {
        assertTrue(ReleaseVerifier.isCompatibleMinecraftVersion("26.2", "26.2"))
        assertTrue(ReleaseVerifier.isCompatibleMinecraftVersion("26.2", "26.2.1"))
        assertTrue(ReleaseVerifier.isCompatibleMinecraftVersion("26.2.1", "26.2"))
        assertFalse(ReleaseVerifier.isCompatibleMinecraftVersion("26.3", "26.2"))
        assertFalse(ReleaseVerifier.isCompatibleMinecraftVersion("1.21.4", "26.2"))
        assertFalse(ReleaseVerifier.isCompatibleMinecraftVersion("", "26.2"))
        assertFalse(ReleaseVerifier.isCompatibleMinecraftVersion("26.2", "unofficial"))
    }

    @Test
    fun `isNewerVersion handles SemVer 2_0_0 ordering, prereleases, and unofficial builds safely`() {
        assertTrue(ReleaseVerifier.isNewerVersion("0.40.2", "0.40.1"))
        assertTrue(ReleaseVerifier.isNewerVersion("v0.40.2", "0.40.1"))
        assertTrue(ReleaseVerifier.isNewerVersion("0.40.10", "0.40.2"))
        assertTrue(ReleaseVerifier.isNewerVersion("1.0.0", "0.40.1"))
        assertTrue(ReleaseVerifier.isNewerVersion("0.40.2", "0.40.2-rc.1"))
        assertTrue(ReleaseVerifier.isNewerVersion("0.40.2-rc.2", "0.40.2-rc.1"))
        assertTrue(ReleaseVerifier.isNewerVersion("0.40.2-rc.10", "0.40.2-rc.2"))
        assertFalse(ReleaseVerifier.isNewerVersion("0.40.1", "0.40.1"))
        assertFalse(ReleaseVerifier.isNewerVersion("0.40.0", "0.40.1"))
        assertFalse(ReleaseVerifier.isNewerVersion("0.40.2-rc.1", "0.40.2"))
        assertFalse(ReleaseVerifier.isNewerVersion("0.40.2", "unofficial"))
        assertFalse(ReleaseVerifier.isNewerVersion("invalid", "0.40.1"))
    }

    @Test
    fun `URL allowlist validates HTTPS GitHub hosts, ports, userinfo, and repo download prefix`() {
        assertTrue(ReleaseVerifier.isAllowedGitHubAssetUrl("https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/download/v0.40.2/meteorbounce-0.40.2.jar"))
        assertTrue(ReleaseVerifier.isAllowedGitHubAssetUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(ReleaseVerifier.isAllowedGitHubAssetUrl("https://release-assets.githubusercontent.com/abc"))
        assertTrue(ReleaseVerifier.isAllowedGitHubAssetUrl("https://github.com:443/justadudeinbulgaria/MeteorBounce"))

        assertFalse(ReleaseVerifier.isAllowedGitHubAssetUrl("http://github.com/justadudeinbulgaria/MeteorBounce"))
        assertFalse(ReleaseVerifier.isAllowedGitHubAssetUrl("https://github.com.evil.com/file.jar"))
        assertFalse(ReleaseVerifier.isAllowedGitHubAssetUrl("https://github.com@evil.com/file.jar"))
        assertFalse(ReleaseVerifier.isAllowedGitHubAssetUrl("https://github.com:8443/file.jar"))
        assertFalse(ReleaseVerifier.isAllowedGitHubAssetUrl("https://evil.example/file.jar"))

        assertTrue(
            ReleaseVerifier.isAllowedReleaseDownloadUrl(
                "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/download/v0.40.2/meteorbounce-0.40.2.jar"
            )
        )
        assertFalse(
            ReleaseVerifier.isAllowedReleaseDownloadUrl(
                "https://github.com/attacker/MeteorBounce/releases/download/v0.40.2/meteorbounce-0.40.2.jar"
            )
        )
        assertFalse(
            ReleaseVerifier.isAllowedReleaseDownloadUrl(
                "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/download/../../attacker/repo/releases/download/v1/evil.jar"
            )
        )
    }

    @Test
    fun `UpdateInstaller replaces old JAR cleanly on POSIX when verified`(@TempDir tempDir: Path) = runBlocking {
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val oldJar = modsDir.resolve("meteorbounce-0.40.1.jar")
        Files.writeString(oldJar, "old-jar-payload")

        val newPayload = "genuine-new-meteorbounce-jar-bytes".toByteArray(StandardCharsets.UTF_8)
        val manifest = VerifiedReleaseManifest(
            version = "0.40.2",
            minecraftVersion = "26.2",
            jarArtifact = VerifiedJarArtifact(
                name = "meteorbounce-0.40.2.jar",
                sha256 = sha256Hex(newPayload),
                sizeBytes = newPayload.size.toLong(),
            ),
            releaseUrl = "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2",
            releasedAt = "2026-12-01T21:00:00Z",
            notes = "Test",
        )

        val result = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(oldJar, tempDir.resolve("unrelated/meteorbounce-dev.jar")),
            streamProvider = { ByteArrayInputStream(newPayload) },
        )

        assertTrue(result is UpdateInstallResult.Installed, "Expected Installed, got $result")
        assertFalse(Files.exists(oldJar), "Old JAR must be removed")
        val targetJar = modsDir.resolve("meteorbounce-0.40.2.jar")
        assertTrue(Files.isRegularFile(targetJar))
        assertTrue(ReleaseVerifier.verifyFileIntegrity(targetJar, manifest.jarArtifact.sha256, manifest.jarArtifact.sizeBytes))
        assertTrue(Files.list(modsDir).use { it.noneMatch { p -> p.fileName.toString().endsWith(".tmp") } })
    }

    @Test
    fun `UpdateInstaller rejects tampered or oversized payloads without touching old JAR`(@TempDir tempDir: Path) = runBlocking {
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val oldJar = modsDir.resolve("meteorbounce-0.40.1.jar")
        Files.writeString(oldJar, "old-jar-payload")

        val expectedPayload = "genuine-new-meteorbounce-jar-bytes".toByteArray(StandardCharsets.UTF_8)
        val manifest = VerifiedReleaseManifest(
            version = "0.40.2",
            minecraftVersion = "26.2",
            jarArtifact = VerifiedJarArtifact(
                name = "meteorbounce-0.40.2.jar",
                sha256 = sha256Hex(expectedPayload),
                sizeBytes = expectedPayload.size.toLong(),
            ),
            releaseUrl = "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2",
            releasedAt = "2026-12-01T21:00:00Z",
            notes = "Test",
        )

        // 1. Tampered bytes (same length, wrong SHA-256)
        val tampered = "tampered-new-meteorbounce-jar-byte".toByteArray(StandardCharsets.UTF_8)
        val badHash = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(oldJar),
            streamProvider = { ByteArrayInputStream(tampered) },
        )
        assertTrue(badHash is UpdateInstallResult.Failed)
        assertTrue(Files.exists(oldJar), "Old JAR must remain untouched on hash mismatch")
        assertFalse(Files.exists(modsDir.resolve("meteorbounce-0.40.2.jar")))

        // 2. Oversized stream
        val oversized = ByteArray(expectedPayload.size + 128) { 0x42 }
        val tooBig = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(oldJar),
            streamProvider = { ByteArrayInputStream(oversized) },
        )
        assertTrue(tooBig is UpdateInstallResult.Failed)
        assertTrue(Files.exists(oldJar))
        assertTrue(Files.list(modsDir).use { it.noneMatch { p -> p.fileName.toString().endsWith(".tmp") } })
    }

    @Test
    fun `UpdateInstaller stages into meteorbounce-updates when old JAR is locked on Windows`(@TempDir tempDir: Path) = runBlocking {
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val oldJar = modsDir.resolve("meteorbounce-0.40.1.jar")
        Files.writeString(oldJar, "locked-old-jar")

        val newPayload = "genuine-windows-update-jar".toByteArray(StandardCharsets.UTF_8)
        val manifest = VerifiedReleaseManifest(
            version = "0.40.2",
            minecraftVersion = "26.2",
            jarArtifact = VerifiedJarArtifact(
                name = "meteorbounce-0.40.2.jar",
                sha256 = sha256Hex(newPayload),
                sizeBytes = newPayload.size.toLong(),
            ),
            releaseUrl = "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2",
            releasedAt = "2026-12-01T21:00:00Z",
            notes = "Test",
        )

        val result = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(oldJar),
            streamProvider = { ByteArrayInputStream(newPayload) },
            deleteOldJar = { throw IOException("Windows file lock simulated") },
        )

        assertTrue(result is UpdateInstallResult.ManualSwapRequired, "Expected ManualSwapRequired, got $result")
        assertTrue(Files.exists(oldJar), "Old JAR stays in mods/")
        assertFalse(
            Files.exists(modsDir.resolve("meteorbounce-0.40.2.jar")),
            "Must NOT leave duplicate JAR in mods/ root when old JAR is locked"
        )
        val stagedJar = modsDir.resolve(UpdateInstaller.STAGING_DIR_NAME).resolve("meteorbounce-0.40.2.jar")
        assertTrue(Files.isRegularFile(stagedJar))

        // Wipe removes staging directory cleanly
        UpdateInstaller.wipeManagedFiles(modsDir)
        assertFalse(Files.exists(modsDir.resolve(UpdateInstaller.STAGING_DIR_NAME)))
    }

    @Test
    fun `AuthPlugin marks client update routes and percent-encoded or traversal variants as sensitive`() {
        assertTrue(isSensitiveInteropUri("/api/v1/client/update"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/update/install"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/update/install?foo=bar"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%75pdate/install"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%55PDATE/install"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%63ommand"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/%zz/info"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/.."))
        assertTrue(isSensitiveInteropUri("/api/v1/client/foo%2fupdate"))
        assertFalse(isSensitiveInteropUri("/api/v1/client/info"))
        assertFalse(isSensitiveInteropUri("/api/v1/client/modules"))
    }

    @Test
    fun `UpdateInstaller handles symlinked old JAR, refuses symlinked staging dir, respects cancellation, and wipes installed JAR`(@TempDir tempDir: Path) = runBlocking {
        val externalDir = tempDir.resolve("external").also { Files.createDirectories(it) }
        val externalTarget = externalDir.resolve("real-old.jar").also { Files.writeString(it, "old-real") }
        val modsDir = tempDir.resolve("mods").also { Files.createDirectories(it) }
        val symlinkOldJar = modsDir.resolve("meteorbounce-0.40.1.jar")
        Files.createSymbolicLink(symlinkOldJar, externalTarget)

        val newPayload = "genuine-symlink-test-jar".toByteArray(StandardCharsets.UTF_8)
        val manifest = VerifiedReleaseManifest(
            version = "0.40.2",
            minecraftVersion = "26.2",
            jarArtifact = VerifiedJarArtifact(
                name = "meteorbounce-0.40.2.jar",
                sha256 = sha256Hex(newPayload),
                sizeBytes = newPayload.size.toLong(),
            ),
            releaseUrl = "https://github.com/${ReleaseVerifier.REPO_SLUG}/releases/tag/v0.40.2",
            releasedAt = "2026-12-01T21:00:00Z",
            notes = "Test",
        )

        // 1. Cancellation aborts cleanly without removing symlinked old JAR
        val cancelled = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(symlinkOldJar),
            streamProvider = { ByteArrayInputStream(newPayload) },
            isCancelled = { true },
        )
        assertTrue(cancelled is UpdateInstallResult.Failed)
        assertTrue(Files.isSymbolicLink(symlinkOldJar))

        // 2. Normal install unlinks symlinked old JAR in mods/ (external target stays untouched)
        val installed = UpdateInstaller.installFromStream(
            manifest = manifest,
            modsDir = modsDir,
            oldJarCandidates = listOf(symlinkOldJar),
            streamProvider = { ByteArrayInputStream(newPayload) },
            isCancelled = { false },
        )
        assertTrue(installed is UpdateInstallResult.Installed, "Expected Installed, got $installed")
        assertFalse(Files.exists(symlinkOldJar, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.exists(externalTarget), "External symlink target must not be deleted")
        val targetJar = modsDir.resolve("meteorbounce-0.40.2.jar")
        assertTrue(Files.isRegularFile(targetJar))

        // 3. Symlinked staging directory is NOT traversed by wipeManagedFiles, while installed JAR is wiped
        val outsideKeep = externalDir.resolve("keep.txt").also { Files.writeString(it, "do-not-delete") }
        val symlinkStaging = modsDir.resolve(UpdateInstaller.STAGING_DIR_NAME)
        Files.createSymbolicLink(symlinkStaging, externalDir)
        UpdateInstaller.wipeManagedFiles(modsDir)
        assertFalse(Files.exists(targetJar), "Session-installed JAR must be wiped by SelfDestruct")
        assertFalse(Files.exists(symlinkStaging, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.exists(outsideKeep), "Symlinked staging dir target contents must NOT be deleted")
    }
}
