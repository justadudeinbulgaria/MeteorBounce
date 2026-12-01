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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.api.core.ioScope
import net.ccbluex.liquidbounce.api.models.client.Build
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.utils.client.logger
import net.fabricmc.loader.api.FabricLoader
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

internal data class VerifiedUpdate(
    val manifest: VerifiedReleaseManifest,
    val jarDownloadUrl: String,
    val keyFingerprint: String,
)

object ClientUpdate {

    private const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/${ReleaseVerifier.REPO_SLUG}/releases/latest"
    private const val MANIFEST_ASSET_NAME = "release-manifest.json"
    private const val SIGNATURE_ASSET_NAME = "release-manifest.json.sig"
    private const val MAX_REDIRECTS = 5
    private const val MAX_API_BYTES = 1_048_576
    private const val MAX_MANIFEST_BYTES = 65_536
    private const val MAX_SIGNATURE_BYTES = 1_024
    private const val STREAM_CHUNK_SIZE = 16_384
    private const val USER_AGENT = "MeteorBounce-Updater"
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    // Legacy CCBlueX build check stays disabled; MeteorBounce uses Ed25519-verified GitHub releases.
    val update: Deferred<Build?> = CompletableDeferred(null)

    private val updaterHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    private val installMutex = Mutex()

    @Volatile
    private var installedDigestKey: String? = null

    @Volatile
    internal var lastInstallResult: UpdateInstallResult? = null
        private set

    internal val verifiedUpdate: Deferred<VerifiedUpdate?> = ioScope.async(start = CoroutineStart.LAZY) {
        checkLatestVerifiedRelease()
    }

    internal suspend fun awaitVerifiedUpdateSafely(): VerifiedUpdate? {
        if (SelfDestruct.isDestructed || isDisabled()) return null
        return try {
            verifiedUpdate.await()
        } catch (_: CancellationException) {
            null
        } catch (e: Exception) {
            logger.debug("Verified update check failed cleanly", e)
            null
        }
    }

    internal suspend fun installVerifiedUpdate(): UpdateInstallResult = installMutex.withLock {
        if (SelfDestruct.isDestructed || isDisabled()) {
            return@withLock UpdateInstallResult.Failed("Updater is disabled.")
        }

        val verified = awaitVerifiedUpdateSafely()
            ?: return@withLock UpdateInstallResult.Failed("No cryptographically verified update is available.")

        val digestKey = "${verified.manifest.version}:${verified.manifest.jarArtifact.sha256}"
        val previous = lastInstallResult
        if (installedDigestKey == digestKey && previous != null && previous !is UpdateInstallResult.Failed) {
            return@withLock previous
        }

        val result = withContext(Dispatchers.IO) {
            UpdateInstaller.installFromStream(
                manifest = verified.manifest,
                modsDir = UpdateInstaller.resolveModsDir(),
                oldJarCandidates = UpdateInstaller.resolveCurrentModJars(),
                streamProvider = { openValidatedDownloadStream(verified.jarDownloadUrl) },
            )
        }
        if (result !is UpdateInstallResult.Failed) {
            installedDigestKey = digestKey
        }
        lastInstallResult = result
        result
    }

    private suspend fun checkLatestVerifiedRelease(): VerifiedUpdate? = withContext(Dispatchers.IO) {
        if (SelfDestruct.isDestructed || isDisabled()) return@withContext null

        val releaseJson = fetchLatestReleaseObject() ?: return@withContext null
        val assets = parseReleaseAssets(releaseJson)
        val manifestUrl = assets[MANIFEST_ASSET_NAME]
        val sigUrl = assets[SIGNATURE_ASSET_NAME]
        if (manifestUrl == null || sigUrl == null ||
            !ReleaseVerifier.isAllowedReleaseDownloadUrl(manifestUrl) ||
            !ReleaseVerifier.isAllowedReleaseDownloadUrl(sigUrl)
        ) {
            return@withContext null
        }

        val manifestBytes = fetchBoundedBytes(manifestUrl, MAX_MANIFEST_BYTES) ?: return@withContext null
        val sigBytes = fetchBoundedBytes(sigUrl, MAX_SIGNATURE_BYTES) ?: return@withContext null
        val manifest = ReleaseVerifier.parseAndVerifyManifest(
            manifestBytes = manifestBytes,
            signatureBase64 = String(sigBytes, StandardCharsets.UTF_8),
        ) ?: return@withContext null

        val jarUrl = assets[manifest.jarArtifact.name]
        val (clientVersion, mcVersion) = resolveRunningVersions()
        val upgradeValid = jarUrl != null &&
            ReleaseVerifier.isAllowedReleaseDownloadUrl(jarUrl) &&
            ReleaseVerifier.isCompatibleMinecraftVersion(manifest.minecraftVersion, mcVersion) &&
            ReleaseVerifier.isNewerVersion(manifest.version, clientVersion)

        if (!upgradeValid) return@withContext null

        VerifiedUpdate(
            manifest = manifest,
            jarDownloadUrl = jarUrl!!,
            keyFingerprint = ReleaseVerifier.publicKeyFingerprint(),
        )
    }

    private fun fetchLatestReleaseObject(): JsonObject? {
        val apiBytes = fetchBoundedBytes(LATEST_RELEASE_API_URL, MAX_API_BYTES) ?: return null
        val root = runCatching {
            JsonParser.parseString(String(apiBytes, StandardCharsets.UTF_8))
        }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null

        val isDraft = (root.get("draft") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
        val isPrerelease = (root.get("prerelease") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
        return if (isDraft || isPrerelease) null else root
    }

    private fun parseReleaseAssets(releaseObj: JsonObject): Map<String, String> = buildMap {
        val assets = releaseObj.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray ?: return@buildMap
        for (item in assets) {
            val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val name = (obj.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()
            val url = (obj.get("browser_download_url") as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()
            if (!name.isNullOrEmpty() && !url.isNullOrEmpty()) {
                this[name] = url
            }
        }
    }

    private fun fetchBoundedBytes(initialUrl: String, maxBytes: Int): ByteArray? = runCatching {
        executeWithValidatedRedirects(initialUrl).use { response ->
            if (!response.isSuccessful) return null
            readBounded(response.body.byteStream(), maxBytes)
        }
    }.getOrNull()

    private fun openValidatedDownloadStream(initialUrl: String): InputStream {
        val response = executeWithValidatedRedirects(initialUrl)
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw IOException("GitHub release asset request failed with HTTP $code")
        }
        val delegate = response.body.byteStream()
        return object : InputStream() {
            override fun read(): Int = delegate.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
            override fun close() = response.close()
        }
    }

    private fun executeWithValidatedRedirects(initialUrl: String): Response {
        var currentUrl: String? = initialUrl
        var failureReason = "Updater redirect loop exceeded limit"

        for (hop in 0..MAX_REDIRECTS) {
            val url = currentUrl
            if (url == null || !ReleaseVerifier.isAllowedGitHubAssetUrl(url)) {
                failureReason = "Blocked updater request to disallowed host: $url"
                break
            }
            val request = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("User-Agent", USER_AGENT)
                .apply {
                    if (url.startsWith("https://api.github.com/")) {
                        header("Accept", "application/vnd.github+json")
                    }
                }
                .build()

            val response = updaterHttpClient.newCall(request).execute()
            val location = response.header("Location")
            if (response.code !in REDIRECT_CODES || location.isNullOrBlank()) {
                return response
            }
            val nextUrl = response.request.url.resolve(location)?.toString()
            response.close()
            currentUrl = nextUrl
            if (nextUrl == null) {
                failureReason = "Malformed redirect target from updater endpoint"
                break
            }
            if (hop == MAX_REDIRECTS) {
                failureReason = "Too many redirects while downloading update"
            }
        }
        throw IOException(failureReason)
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_CHUNK_SIZE)
        var total = 0
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun resolveRunningVersions(): Pair<String, String> {
        val primary = LiquidBounce.clientVersion
        val clientVer = if (primary != "unofficial") {
            primary
        } else {
            runCatching {
                FabricLoader.getInstance().getModContainer("liquidbounce")
                    .orElse(null)?.metadata?.version?.friendlyString
            }.getOrNull() ?: primary
        }
        val mcVer = runCatching {
            FabricLoader.getInstance().getModContainer("minecraft")
                .orElse(null)?.metadata?.version?.friendlyString
        }.getOrNull().orEmpty()
        return clientVer to mcVer
    }

    private fun isDisabled(): Boolean =
        System.getProperty("meteorbounce.disableUpdater").equals("true", ignoreCase = true)
}
