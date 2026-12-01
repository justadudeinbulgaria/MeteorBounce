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

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.EdECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

internal data class VerifiedJarArtifact(
    val name: String,
    val sha256: String,
    val sizeBytes: Long,
)

internal data class VerifiedReleaseManifest(
    val version: String,
    val minecraftVersion: String,
    val jarArtifact: VerifiedJarArtifact,
    val releaseUrl: String,
    val releasedAt: String,
    val notes: String,
)

internal object ReleaseVerifier {

    const val REPO_SLUG = "justadudeinbulgaria/MeteorBounce"
    const val PINNED_PUBLIC_KEY_SPKI_BASE64 = "MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o="
    const val MAX_JAR_SIZE_BYTES = 268_435_456L

    private const val ED25519_SIGNATURE_BYTES = 64
    private const val STREAM_BUFFER_SIZE = 65_536

    private val ALLOWED_GITHUB_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )

    private val SEMVER_REGEX = Regex("^v?([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:-([0-9A-Za-z.-]+))?$")
    private val MC_VERSION_REGEX = Regex("^([0-9]+)\\.([0-9]+)(?:\\.([0-9]+))?$")
    private val JAR_NAME_REGEX = Regex("^meteorbounce-[0-9A-Za-z._-]+\\.jar$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    fun publicKeyFingerprint(publicKeySpkiBase64: String = PINNED_PUBLIC_KEY_SPKI_BASE64): String {
        val spki = Base64.getDecoder().decode(publicKeySpkiBase64.trim())
        val digest = MessageDigest.getInstance("SHA-256").digest(spki)
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "SHA256:$hex"
    }

    fun verifySignature(
        payload: ByteArray,
        signatureBase64: String,
        publicKeySpkiBase64: String = PINNED_PUBLIC_KEY_SPKI_BASE64,
    ): Boolean = runCatching {
        val sigBytes = Base64.getDecoder().decode(signatureBase64.trim())
        if (sigBytes.size != ED25519_SIGNATURE_BYTES) return false

        val spkiBytes = Base64.getDecoder().decode(publicKeySpkiBase64.trim())
        val publicKey = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spkiBytes))
        if (publicKey !is EdECPublicKey) return false

        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(publicKey)
        verifier.update(payload)
        verifier.verify(sigBytes)
    }.getOrDefault(false)

    fun parseAndVerifyManifest(
        manifestBytes: ByteArray,
        signatureBase64: String,
        expectedRepo: String = REPO_SLUG,
        publicKeySpkiBase64: String = PINNED_PUBLIC_KEY_SPKI_BASE64,
    ): VerifiedReleaseManifest? {
        if (!verifySignature(manifestBytes, signatureBase64, publicKeySpkiBase64)) return null

        val root = runCatching {
            JsonParser.parseString(String(manifestBytes, StandardCharsets.UTF_8))
        }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null

        return extractValidatedManifest(root, expectedRepo)
    }

    private fun extractValidatedManifest(
        root: JsonObject,
        expectedRepo: String,
    ): VerifiedReleaseManifest? {
        fun str(key: String): String? =
            (root.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }

        fun exactLong(key: String): Long? {
            val prim = (root.get(key) as? JsonPrimitive)?.takeIf { it.isNumber } ?: return null
            val text = prim.asString
            return if (text.contains('.') || text.contains('e', ignoreCase = true)) null else text.toLongOrNull()
        }

        val schemaVersion = exactLong("schemaVersion")
        val repo = str("repo")
        val version = str("version")
        val mcVersion = str("minecraftVersion")
        val releaseUrl = str("releaseUrl")
        val releasedAt = str("releasedAt")
        val notes = str("notes") ?: ""
        val jarName = str("jarName")
        val jarSha256 = str("jarSha256")
        val jarSize = exactLong("jarSizeBytes")

        val headerValid = schemaVersion == 1L &&
            repo == expectedRepo &&
            version != null && parseSemVer(version) != null &&
            mcVersion != null && MC_VERSION_REGEX.matches(mcVersion)
        val urlValid = releaseUrl != null &&
            releasedAt != null &&
            isAllowedReleaseDownloadUrl(releaseUrl, expectedRepo, "/$expectedRepo/releases/")
        val artifactValid = jarName != null &&
            JAR_NAME_REGEX.matches(jarName) &&
            !jarName.contains("..") &&
            !jarName.contains('/') &&
            !jarName.contains('\\') &&
            jarSha256 != null &&
            SHA256_REGEX.matches(jarSha256) &&
            jarSize != null &&
            jarSize in 1L..MAX_JAR_SIZE_BYTES

        if (!headerValid || !urlValid || !artifactValid) return null

        return VerifiedReleaseManifest(
            version = version!!,
            minecraftVersion = mcVersion!!,
            jarArtifact = VerifiedJarArtifact(jarName!!, jarSha256!!, jarSize!!),
            releaseUrl = releaseUrl!!,
            releasedAt = releasedAt!!,
            notes = notes,
        )
    }

    fun isCompatibleMinecraftVersion(manifestMcVersion: String, currentMcVersion: String): Boolean {
        val manifestMatch = MC_VERSION_REGEX.matchEntire(manifestMcVersion.trim()) ?: return false
        val currentMatch = MC_VERSION_REGEX.matchEntire(currentMcVersion.trim()) ?: return false
        return manifestMatch.groupValues[1] == currentMatch.groupValues[1] &&
            manifestMatch.groupValues[2] == currentMatch.groupValues[2]
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val candidateSemVer = parseSemVer(candidate) ?: return false
        val currentSemVer = parseSemVer(current) ?: return false
        return candidateSemVer > currentSemVer
    }

    fun isAllowedGitHubAssetUrl(url: String): Boolean {
        val trimmed = url.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false

        val uriHost = uri.host?.lowercase(Locale.ROOT)
        val okHost = httpUrl.host.lowercase(Locale.ROOT)
        val schemeOk = uri.scheme.equals("https", ignoreCase = true) && httpUrl.isHttps
        val portOk = (uri.port == -1 || uri.port == 443) && httpUrl.port == 443
        val authOk = uri.rawUserInfo == null && httpUrl.username.isEmpty() && httpUrl.password.isEmpty()
        return schemeOk && portOk && authOk && uriHost == okHost && okHost in ALLOWED_GITHUB_HOSTS
    }

    fun isAllowedReleaseDownloadUrl(
        url: String,
        expectedRepo: String = REPO_SLUG,
        requiredPathPrefix: String = "/$expectedRepo/releases/download/",
    ): Boolean {
        val trimmed = url.trim()
        if (!isAllowedGitHubAssetUrl(trimmed)) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false
        val noDotSegments = uri.rawPath != null &&
            uri.normalize().rawPath == uri.rawPath &&
            httpUrl.pathSegments.none { it == "." || it == ".." }
        return noDotSegments &&
            httpUrl.host.equals("github.com", ignoreCase = true) &&
            httpUrl.encodedPath.startsWith(requiredPathPrefix)
    }

    fun verifyFileIntegrity(file: Path, expectedSha256Hex: String, expectedSizeBytes: Long): Boolean {
        if (!SHA256_REGEX.matches(expectedSha256Hex) || expectedSizeBytes !in 1L..MAX_JAR_SIZE_BYTES) {
            return false
        }
        return runCatching {
            if (!Files.isRegularFile(file) || Files.size(file) != expectedSizeBytes) {
                return false
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            Files.newInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            val expectedDigest = ByteArray(expectedSha256Hex.length / 2) { i ->
                val hi = Character.digit(expectedSha256Hex[i * 2], 16)
                val lo = Character.digit(expectedSha256Hex[i * 2 + 1], 16)
                ((hi shl 4) or lo).toByte()
            }
            MessageDigest.isEqual(expectedDigest, digest.digest())
        }.getOrDefault(false)
    }

    private data class SemVer(
        val major: Long,
        val minor: Long,
        val patch: Long,
        val prerelease: List<String>,
    ) : Comparable<SemVer> {

        override fun compareTo(other: SemVer): Int {
            val core = when {
                major != other.major -> major.compareTo(other.major)
                minor != other.minor -> minor.compareTo(other.minor)
                else -> patch.compareTo(other.patch)
            }
            if (core != 0) return core
            return comparePrerelease(prerelease, other.prerelease)
        }
    }

    private fun parseSemVer(raw: String): SemVer? {
        val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
        val major = match.groupValues[1].toLongOrNull() ?: return null
        val minor = match.groupValues[2].toLongOrNull() ?: return null
        val patch = match.groupValues[3].toLongOrNull() ?: return null
        val prereleaseRaw = match.groupValues[4]
        val prerelease = if (prereleaseRaw.isEmpty()) emptyList() else prereleaseRaw.split('.')
        return SemVer(major, minor, patch, prerelease)
    }

    private fun comparePrerelease(left: List<String>, right: List<String>): Int {
        if (left.isEmpty() && right.isEmpty()) return 0
        if (left.isEmpty()) return 1
        if (right.isEmpty()) return -1

        val count = minOf(left.size, right.size)
        for (i in 0 until count) {
            val numA = left[i].toLongOrNull()
            val numB = right[i].toLongOrNull()
            val cmp = when {
                numA != null && numB != null -> numA.compareTo(numB)
                numA != null -> -1
                numB != null -> 1
                else -> left[i].compareTo(right[i])
            }
            if (cmp != 0) return cmp
        }
        return left.size.compareTo(right.size)
    }
}
