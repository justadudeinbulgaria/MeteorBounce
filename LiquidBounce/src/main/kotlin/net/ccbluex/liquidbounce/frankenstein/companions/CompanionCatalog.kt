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

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.api.services.client.ReleaseVerifier
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.apache.logging.log4j.LogManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

enum class CompanionTier(val id: String) {
    TESTED("tested"),
    CURATED("curated"),
    UNVERIFIED("unverified"),
}

enum class CatalogSource(val id: String) {
    SIGNED_REMOTE("signed_remote"),
    BUNDLED("bundled"),
}

data class VersionConstraint(
    val minInclusive: String?,
    val maxExclusive: String?,
    val allowBeta: Boolean,
)

@Suppress("LongParameterList")
data class CompanionModSpec(
    val slug: String,
    val projectId: String,
    val fabricModId: String,
    val name: String,
    val summary: String,
    val category: String,
    val tier: CompanionTier,
    val defaultSelected: Boolean,
    val versionConstraint: VersionConstraint?,
    val integrationNote: String?,
)

@Suppress("LongParameterList")
data class CompanionCatalog(
    val schema: String,
    val repo: String,
    val catalogVersion: Int,
    val updatedAt: String,
    val bundledModIds: Set<String>,
    val bundledProjectIds: Set<String>,
    val knownDependencyModIds: Map<String, String>,
    val mods: List<CompanionModSpec>,
)

data class LoadedCatalog(
    val catalog: CompanionCatalog,
    val source: CatalogSource,
    val keyFingerprint: String,
)

internal object CompanionCatalogVerifier {

    const val CATALOG_SCHEMA = "meteorbounce.companion-catalog.v1"
    const val MAX_CATALOG_BYTES = 262_144
    const val MAX_SIG_BYTES = 1_024

    private const val ALLOWED_CATALOG_HOST = "raw.githubusercontent.com"
    private val SLUG_REGEX = Regex("^[a-z0-9][a-z0-9_-]{1,63}$")
    private val REPO_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")

    fun parseCatalogJson(
        bytes: ByteArray,
        expectedRepo: String = ReleaseVerifier.REPO_SLUG,
    ): CompanionCatalog? {
        if (bytes.isEmpty() || bytes.size > MAX_CATALOG_BYTES) return null

        val jsonText = CatalogJsonFields.decodeUtf8Strict(bytes) ?: return null
        val root = runCatching { JsonParser.parseString(jsonText) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return null

        val schema = CatalogJsonFields.requiredNonBlankString(root, "schema")
        val repo = CatalogJsonFields.requiredNonBlankString(root, "repo")
        val catalogVersion = CatalogJsonFields.exactPositiveInt(root, "catalogVersion")
        val headerValid = schema == CATALOG_SCHEMA &&
            repo != null &&
            REPO_REGEX.matches(repo) &&
            repo == expectedRepo &&
            catalogVersion != null
        if (!headerValid) return null

        val updatedAtField = CatalogJsonFields.optionalString(root, "updatedAt") ?: return null
        val bundledModIds = CatalogJsonFields.optionalStringSet(root, "bundledModIds") ?: return null
        val bundledProjectIds = CatalogJsonFields.optionalStringSet(root, "bundledProjectIds") ?: return null
        val knownDepIds = CatalogJsonFields.optionalStringMap(root, "knownDependencyModIds") ?: return null
        val modsArray = root.get("mods")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val mods = parseModsList(modsArray) ?: return null

        return CompanionCatalog(
            schema = schema,
            repo = repo,
            catalogVersion = catalogVersion,
            updatedAt = updatedAtField.value.orEmpty(),
            bundledModIds = bundledModIds,
            bundledProjectIds = bundledProjectIds,
            knownDependencyModIds = knownDepIds,
            mods = mods,
        )
    }

    fun parseAndVerifyRemoteCatalog(
        bytes: ByteArray,
        signatureBase64: String,
        minCatalogVersion: Int,
        expectedRepo: String = ReleaseVerifier.REPO_SLUG,
        publicKeySpkiBase64: String = ReleaseVerifier.PINNED_PUBLIC_KEY_SPKI_BASE64,
    ): CompanionCatalog? {
        if (bytes.isEmpty() || bytes.size > MAX_CATALOG_BYTES) return null
        if (signatureBase64.toByteArray(StandardCharsets.UTF_8).size > MAX_SIG_BYTES) return null

        // Always verify the Ed25519 signature over raw bytes before parsing any JSON.
        if (!ReleaseVerifier.verifySignature(bytes, signatureBase64, publicKeySpkiBase64)) return null

        val catalog = parseCatalogJson(bytes, expectedRepo) ?: return null
        if (catalog.catalogVersion < minCatalogVersion) return null
        return catalog
    }

    fun isAllowedCatalogUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false

        val uriHost = uri.host?.lowercase(Locale.ROOT)
        val okHost = httpUrl.host.lowercase(Locale.ROOT)
        val schemeOk = uri.scheme.equals("https", ignoreCase = true) && httpUrl.isHttps
        val portOk = (uri.port == -1 || uri.port == 443) && httpUrl.port == 443
        val authOk = uri.rawUserInfo == null && httpUrl.username.isEmpty() && httpUrl.password.isEmpty()
        val pathOk = hasSafePath(uri, httpUrl.pathSegments)

        return schemeOk && portOk && authOk && pathOk && uriHost == okHost && okHost == ALLOWED_CATALOG_HOST
    }

    private fun hasSafePath(uri: URI, pathSegments: List<String>): Boolean {
        val rawPath = uri.rawPath ?: return false
        if (rawPath.contains('\\')) return false
        return uri.normalize().rawPath == rawPath && pathSegments.none { it == "." || it == ".." }
    }

    private fun parseModsList(modsArray: JsonArray): List<CompanionModSpec>? {
        val mods = ArrayList<CompanionModSpec>(modsArray.size())
        val seenSlugs = HashSet<String>(modsArray.size())
        val seenProjectIds = HashSet<String>(modsArray.size())

        for (item in modsArray) {
            val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val spec = parseModSpec(obj) ?: return null
            if (!seenSlugs.add(spec.slug) || !seenProjectIds.add(spec.projectId)) return null
            mods.add(spec)
        }
        return mods
    }

    private fun parseModSpec(obj: JsonObject): CompanionModSpec? {
        val slug = CatalogJsonFields.requiredNonBlankString(obj, "slug")
            ?.takeIf { SLUG_REGEX.matches(it) } ?: return null
        val projectId = CatalogJsonFields.requiredSafeIdentifier(obj, "projectId") ?: return null
        val fabricModId = CatalogJsonFields.requiredSafeIdentifier(obj, "fabricModId") ?: return null
        val name = CatalogJsonFields.requiredNonBlankString(obj, "name") ?: return null
        val tier = parseCatalogTier(CatalogJsonFields.requiredNonBlankString(obj, "tier")) ?: return null
        val summaryField = CatalogJsonFields.optionalString(obj, "summary") ?: return null
        val categoryField = CatalogJsonFields.optionalString(obj, "category") ?: return null
        val defaultSelected = CatalogJsonFields.optionalBoolean(obj, "defaultSelected") ?: return null
        val versionConstraintField = parseOptionalVersionConstraint(obj) ?: return null
        val integrationNoteField = CatalogJsonFields.optionalString(obj, "integrationNote") ?: return null

        return CompanionModSpec(
            slug = slug,
            projectId = projectId,
            fabricModId = fabricModId,
            name = name,
            summary = summaryField.value.orEmpty(),
            category = categoryField.value.orEmpty(),
            tier = tier,
            defaultSelected = defaultSelected,
            versionConstraint = versionConstraintField.value,
            integrationNote = integrationNoteField.value?.takeIf { it.isNotEmpty() },
        )
    }

    private fun parseCatalogTier(raw: String?): CompanionTier? = when (raw) {
        CompanionTier.TESTED.id -> CompanionTier.TESTED
        CompanionTier.CURATED.id -> CompanionTier.CURATED
        else -> null
    }

    private fun parseOptionalVersionConstraint(obj: JsonObject): CatalogJsonFields.ParsedField<VersionConstraint?>? {
        val element = obj.get("versionConstraint")
        if (element == null || element.isJsonNull) {
            return CatalogJsonFields.ParsedField(null)
        }
        val vcObj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val minInclusiveField = CatalogJsonFields.optionalString(vcObj, "minInclusive") ?: return null
        val maxExclusiveField = CatalogJsonFields.optionalString(vcObj, "maxExclusive") ?: return null
        val allowBeta = CatalogJsonFields.optionalBoolean(vcObj, "allowBeta") ?: return null
        return CatalogJsonFields.ParsedField(
            VersionConstraint(
                minInclusive = minInclusiveField.value?.takeIf { it.isNotEmpty() },
                maxExclusive = maxExclusiveField.value?.takeIf { it.isNotEmpty() },
                allowBeta = allowBeta,
            )
        )
    }
}

private object CatalogJsonFields {

    class ParsedField<T>(val value: T)

    fun decodeUtf8Strict(bytes: ByteArray): String? = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    fun requiredNonBlankString(obj: JsonObject, key: String): String? =
        (obj.get(key) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.asString
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun requiredSafeIdentifier(obj: JsonObject, key: String): String? =
        requiredNonBlankString(obj, key)?.takeIf { value ->
            !value.contains('/') &&
                !value.contains('\\') &&
                !value.contains("..") &&
                value.none { it.isWhitespace() }
        }

    fun exactPositiveInt(obj: JsonObject, key: String): Int? {
        val prim = (obj.get(key) as? JsonPrimitive)?.takeIf { it.isNumber } ?: return null
        val text = prim.asString
        if (text.contains('.') || text.contains('e', ignoreCase = true)) return null
        return text.toIntOrNull()?.takeIf { it >= 1 }
    }

    /**
     * Distinguishes a missing/null optional field (`ParsedField(null)`) from a field present with a wrong JSON type (`null`).
     */
    fun optionalString(obj: JsonObject, key: String): ParsedField<String?>? {
        val elem: JsonElement = obj.get(key) ?: return ParsedField(null)
        if (elem.isJsonNull) return ParsedField(null)
        val prim = (elem as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        return ParsedField(prim.asString.trim())
    }

    fun optionalBoolean(obj: JsonObject, key: String, default: Boolean = false): Boolean? {
        val elem = obj.get(key) ?: return default
        if (elem.isJsonNull) return default
        return (elem as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
    }

    fun optionalStringSet(obj: JsonObject, key: String): Set<String>? {
        val elem = obj.get(key) ?: return emptySet()
        if (elem.isJsonNull) return emptySet()
        val array = elem.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val result = LinkedHashSet<String>(array.size())
        for (item in array) {
            val value = (item as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.asString
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            result.add(value)
        }
        return result
    }

    fun optionalStringMap(obj: JsonObject, key: String): Map<String, String>? {
        val elem = obj.get(key) ?: return emptyMap()
        if (elem.isJsonNull) return emptyMap()
        val mapObj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val result = LinkedHashMap<String, String>(mapObj.size())
        for ((entryKey, entryVal) in mapObj.entrySet()) {
            val k = entryKey.trim()
            val v = (entryVal as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.asString
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            if (k.isEmpty()) return null
            result[k] = v
        }
        return result
    }
}

internal object CompanionCatalogService {

    const val DISABLE_PROPERTY = "meteorbounce.disableCompanionDownloader"

    private const val BUNDLED_RESOURCE_PATH = "/resources/liquidbounce/companion-catalog.json"
    private const val REMOTE_CATALOG_URL =
        "https://raw.githubusercontent.com/${ReleaseVerifier.REPO_SLUG}/main/docs/companion-catalog.json"
    private const val REMOTE_CATALOG_SIG_URL =
        "https://raw.githubusercontent.com/${ReleaseVerifier.REPO_SLUG}/main/docs/companion-catalog.json.sig"
    private const val CACHE_TTL_MS = 5L * 60L * 1000L
    private const val MAX_REDIRECTS = 5
    private const val STREAM_CHUNK_SIZE = 16_384
    private const val USER_AGENT = "MeteorBounce-CompanionCatalog"
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    private val logger = LogManager.getLogger("MeteorBounce/CompanionCatalog")

    private val catalogHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    private val cachedBundledCatalog: CompanionCatalog by lazy {
        val stream = CompanionCatalogService::class.java.getResourceAsStream(BUNDLED_RESOURCE_PATH)
            ?: Thread.currentThread().contextClassLoader
                ?.getResourceAsStream(BUNDLED_RESOURCE_PATH.removePrefix("/"))
            ?: error("Missing bundled companion catalog resource: $BUNDLED_RESOURCE_PATH")
        val bytes = stream.use { readBounded(it, CompanionCatalogVerifier.MAX_CATALOG_BYTES) }
            ?: error("Bundled companion catalog exceeds maximum size")
        CompanionCatalogVerifier.parseCatalogJson(bytes)
            ?: error("Bundled companion catalog failed schema validation")
    }

    private data class CachedCatalogEntry(
        val loaded: LoadedCatalog,
        val expiresAtMs: Long,
    )

    private val loadMutex = Mutex()

    @Volatile
    private var cachedRemote: CachedCatalogEntry? = null

    internal fun clearCache() {
        cachedRemote = null
    }

    internal fun isDisabled(): Boolean =
        System.getProperty(DISABLE_PROPERTY).equals("true", ignoreCase = true)

    fun loadBundledCatalog(): CompanionCatalog = cachedBundledCatalog

    suspend fun loadCatalog(
        forceRefresh: Boolean = false,
        remoteFetcher: (suspend () -> Pair<ByteArray, String>?)? = null,
        publicKeySpkiBase64: String = ReleaseVerifier.PINNED_PUBLIC_KEY_SPKI_BASE64,
    ): LoadedCatalog {
        val bundled = loadBundledCatalog()
        val fingerprint = safeKeyFingerprint(publicKeySpkiBase64)
        val bundledFallback = LoadedCatalog(
            catalog = bundled,
            source = CatalogSource.BUNDLED,
            keyFingerprint = fingerprint,
        )

        if (SelfDestruct.isDestructed || isDisabled()) {
            if (SelfDestruct.isDestructed) {
                cachedRemote = null
            }
            return bundledFallback
        }

        return loadMutex.withLock {
            loadCatalogLocked(
                forceRefresh = forceRefresh,
                remoteFetcher = remoteFetcher,
                publicKeySpkiBase64 = publicKeySpkiBase64,
                bundledFallback = bundledFallback,
            )
        }
    }

    private suspend fun loadCatalogLocked(
        forceRefresh: Boolean,
        remoteFetcher: (suspend () -> Pair<ByteArray, String>?)?,
        publicKeySpkiBase64: String,
        bundledFallback: LoadedCatalog,
    ): LoadedCatalog {
        if (SelfDestruct.isDestructed || isDisabled()) {
            if (SelfDestruct.isDestructed) {
                cachedRemote = null
            }
            return bundledFallback
        }

        val now = System.currentTimeMillis()
        val cached = cachedRemote
        val cacheValid = !forceRefresh &&
            cached != null &&
            now < cached.expiresAtMs &&
            cached.loaded.keyFingerprint == bundledFallback.keyFingerprint
        if (cacheValid) return cached.loaded

        if (forceRefresh) {
            cachedRemote = null
        }

        val verified = fetchAndVerifyRemote(
            remoteFetcher = remoteFetcher,
            minCatalogVersion = bundledFallback.catalog.catalogVersion,
            publicKeySpkiBase64 = publicKeySpkiBase64,
        ) ?: return bundledFallback

        val loaded = LoadedCatalog(
            catalog = verified,
            source = CatalogSource.SIGNED_REMOTE,
            keyFingerprint = bundledFallback.keyFingerprint,
        )
        cachedRemote = CachedCatalogEntry(
            loaded = loaded,
            expiresAtMs = System.currentTimeMillis() + CACHE_TTL_MS,
        )
        return loaded
    }

    private suspend fun fetchAndVerifyRemote(
        remoteFetcher: (suspend () -> Pair<ByteArray, String>?)?,
        minCatalogVersion: Int,
        publicKeySpkiBase64: String,
    ): CompanionCatalog? {
        val fetched = try {
            remoteFetcher?.invoke() ?: fetchRemoteCatalogBytes()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logger.warn("Remote companion catalog fetch failed; falling back to bundled catalog", e)
            null
        } ?: return null

        if (SelfDestruct.isDestructed || isDisabled()) return null

        val (catalogBytes, sigText) = fetched
        val verified = CompanionCatalogVerifier.parseAndVerifyRemoteCatalog(
            bytes = catalogBytes,
            signatureBase64 = sigText,
            minCatalogVersion = minCatalogVersion,
            expectedRepo = ReleaseVerifier.REPO_SLUG,
            publicKeySpkiBase64 = publicKeySpkiBase64,
        )
        if (verified == null) {
            logger.warn("Remote companion catalog failed Ed25519 verification or validation; using bundled fallback")
        }
        return verified
    }

    private suspend fun fetchRemoteCatalogBytes(): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        val catalogBytes = fetchBoundedBytes(REMOTE_CATALOG_URL, CompanionCatalogVerifier.MAX_CATALOG_BYTES)
            ?: return@withContext null
        val sigBytes = fetchBoundedBytes(REMOTE_CATALOG_SIG_URL, CompanionCatalogVerifier.MAX_SIG_BYTES)
            ?: return@withContext null
        catalogBytes to String(sigBytes, StandardCharsets.UTF_8)
    }

    private fun fetchBoundedBytes(initialUrl: String, maxBytes: Int): ByteArray? = runCatching {
        executeWithValidatedRedirects(initialUrl).use { response ->
            if (!response.isSuccessful) return null
            val declaredLength = response.body.contentLength()
            if (declaredLength > maxBytes) return null
            readBounded(response.body.byteStream(), maxBytes)
        }
    }.getOrNull()

    private fun executeWithValidatedRedirects(initialUrl: String): Response {
        var currentUrl: String? = initialUrl
        var failureReason = "Companion catalog redirect loop exceeded limit"

        for (hop in 0..MAX_REDIRECTS) {
            val url = currentUrl
            if (url == null || !CompanionCatalogVerifier.isAllowedCatalogUrl(url)) {
                failureReason = "Blocked companion catalog request to disallowed host: $url"
                break
            }
            val request = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("User-Agent", USER_AGENT)
                .build()

            val response = catalogHttpClient.newCall(request).execute()
            val location = response.header("Location")
            if (response.code !in REDIRECT_CODES || location.isNullOrBlank()) {
                return response
            }
            val nextUrl = response.request.url.resolve(location)?.toString()
            response.close()
            currentUrl = nextUrl
            if (nextUrl == null) {
                failureReason = "Malformed redirect target from companion catalog endpoint"
                break
            }
            if (hop == MAX_REDIRECTS) {
                failureReason = "Too many redirects while fetching companion catalog"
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

    private fun safeKeyFingerprint(publicKeySpkiBase64: String): String =
        runCatching { ReleaseVerifier.publicKeyFingerprint(publicKeySpkiBase64) }
            .getOrElse { ReleaseVerifier.publicKeyFingerprint() }
}
