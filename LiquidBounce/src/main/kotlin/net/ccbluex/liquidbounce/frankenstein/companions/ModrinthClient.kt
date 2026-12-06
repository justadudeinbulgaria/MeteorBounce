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
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.coroutines.executeAsync
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

data class ModrinthVersionFile(
    val fileName: String,
    val downloadUrl: String,
    val sha512: String,
    val sizeBytes: Long,
)

data class ModrinthDependency(
    val projectId: String,
    val versionId: String?,
    val type: String,
)

@Suppress("LongParameterList")
data class ModrinthResolvedVersion(
    val projectId: String,
    val versionId: String,
    val versionNumber: String,
    val versionType: String,
    val datePublished: String,
    val loaders: List<String>,
    val file: ModrinthVersionFile,
    val dependencies: List<ModrinthDependency>,
)

data class ModrinthProjectInfo(
    val id: String,
    val slug: String,
    val title: String,
    val loaders: List<String>,
)

@Suppress("LongParameterList")
data class ModrinthSearchHit(
    val projectId: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String,
    val downloads: Long,
    val iconUrl: String?,
    val tier: CompanionTier,
    val fabricModId: String?,
    val versionConstraint: VersionConstraint?,
)

@Suppress("LongParameterList")
data class InstallPlanEntry(
    val projectId: String,
    val slug: String,
    val name: String,
    val tier: CompanionTier,
    val fabricModId: String?,
    val resolvedVersion: ModrinthResolvedVersion,
    val autoDependency: Boolean,
    val requiredBy: Set<String>,
)

data class InstallPlan(
    val entries: List<InstallPlanEntry>,
    val skippedBundled: List<String>,
    val skippedNonFabricDeps: List<String>,
    val unresolvedErrors: List<String>,
)

internal class ModrinthClient(
    apiBaseUrl: String = DEFAULT_API_BASE_URL,
    allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS,
    private val requireHttps: Boolean = true,
) {

    private val normalizedAllowedHosts: Set<String> = allowedHosts
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .toSet()

    private val downloadAllowedHosts: Set<String> = if (normalizedAllowedHosts == DEFAULT_ALLOWED_HOSTS) {
        setOf("cdn.modrinth.com")
    } else {
        normalizedAllowedHosts
    }

    private val normalizedApiBaseUrl: String = apiBaseUrl.trim().trimEnd('/')

    init {
        require(normalizedAllowedHosts.isNotEmpty()) { "allowedHosts must not be empty" }
        if (!requireHttps) {
            require(normalizedAllowedHosts.all { it in LOOPBACK_HOSTS }) {
                "Non-HTTPS ModrinthClient test mode is restricted to loopback hosts"
            }
        }
        require(isAllowedModrinthUrl(normalizedApiBaseUrl)) {
            "Invalid or disallowed Modrinth API base URL: $apiBaseUrl"
        }
    }

    fun isAllowedModrinthUrl(url: String): Boolean =
        ModrinthUrlSupport.isAllowedUrl(url, normalizedAllowedHosts, requireHttps)

    private fun isAllowedDownloadUrl(url: String): Boolean =
        ModrinthUrlSupport.isAllowedUrl(url, downloadAllowedHosts, requireHttps)

    fun extractSemVerCore(versionNumber: String): Triple<Int, Int, Int>? {
        val trimmed = versionNumber.trim()
        if (trimmed.isEmpty()) return null
        val stripped = LEADING_MC_OR_LOADER_PREFIX.replaceFirst(trimmed, "")
        val match = SEMVER_CORE_REGEX.find(stripped) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    fun matchesConstraint(
        versionNumber: String,
        versionType: String,
        constraint: VersionConstraint?,
    ): Boolean {
        val normalizedType = versionType.trim().lowercase(Locale.ROOT)
        if (constraint == null) {
            return normalizedType in OPEN_ALLOWED_TYPES
        }
        val typeAllowed = when (normalizedType) {
            "release" -> true
            "beta" -> constraint.allowBeta
            else -> false
        }
        if (!typeAllowed) return false

        val minInclusive = constraint.minInclusive
        val maxExclusive = constraint.maxExclusive
        if (minInclusive == null && maxExclusive == null) return true

        val candidate = extractSemVerCore(versionNumber) ?: return false
        val minCore = minInclusive?.let { extractSemVerCore(it) ?: return false }
        val maxCore = maxExclusive?.let { extractSemVerCore(it) ?: return false }
        val aboveMin = minCore == null || ModrinthVersionSelector.compareSemVerCore(candidate, minCore) >= 0
        val belowMax = maxCore == null || ModrinthVersionSelector.compareSemVerCore(candidate, maxCore) < 0
        return aboveMin && belowMax
    }

    suspend fun resolveLatestVersion(
        idOrSlug: String,
        mcVersion: String,
        constraint: VersionConstraint? = null,
    ): ModrinthResolvedVersion? {
        if (ModrinthUrlSupport.isNetworkBlocked()) return null
        val cleanId = idOrSlug.trim().takeIf { ModrinthJsonFields.isSafeIdentifier(it) } ?: return null
        val cleanMc = mcVersion.trim().takeIf { it.isNotEmpty() } ?: return null
        val base = normalizedApiBaseUrl.toHttpUrlOrNull() ?: return null

        val url = base.newBuilder()
            .addPathSegments("v2/project")
            .addPathSegment(cleanId)
            .addPathSegments("version")
            .addQueryParameter("loaders", """["fabric"]""")
            .addQueryParameter("game_versions", gson.toJson(listOf(cleanMc)))
            .build()
            .toString()

        val jsonText = ModrinthUrlSupport.fetchBoundedApiText(
            httpClient = sharedHttpClient,
            url = url,
            urlValidator = ::isAllowedModrinthUrl,
            logger = logger,
        ) ?: return null
        val versions = ModrinthJsonSupport.parseVersionsArray(
            jsonText = jsonText,
            mcVersion = cleanMc,
            isAllowedFileUrl = ::isAllowedDownloadUrl,
        )
        return ModrinthVersionSelector.selectPreferredVersion(versions, constraint, ::matchesConstraint)
    }

    suspend fun fetchProjectSummary(idOrSlug: String): ModrinthProjectInfo? {
        if (ModrinthUrlSupport.isNetworkBlocked()) return null
        val cleanId = idOrSlug.trim().takeIf { ModrinthJsonFields.isSafeIdentifier(it) } ?: return null
        val base = normalizedApiBaseUrl.toHttpUrlOrNull() ?: return null

        val url = base.newBuilder()
            .addPathSegments("v2/project")
            .addPathSegment(cleanId)
            .build()
            .toString()

        val jsonText = ModrinthUrlSupport.fetchBoundedApiText(
            httpClient = sharedHttpClient,
            url = url,
            urlValidator = ::isAllowedModrinthUrl,
            logger = logger,
        ) ?: return null
        return ModrinthJsonSupport.parseProjectSummary(jsonText)
    }

    suspend fun searchMods(
        query: String,
        mcVersion: String,
        catalog: CompanionCatalog,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): List<ModrinthSearchHit> {
        if (ModrinthUrlSupport.isNetworkBlocked()) return emptyList()
        val cleanMc = mcVersion.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        val base = normalizedApiBaseUrl.toHttpUrlOrNull() ?: return emptyList()
        val clampedLimit = limit.coerceIn(1, MAX_SEARCH_LIMIT)
        val facets = gson.toJson(
            listOf(
                listOf("project_type:mod"),
                listOf("categories:fabric"),
                listOf("versions:$cleanMc"),
            ),
        )

        val url = base.newBuilder()
            .addPathSegments("v2/search")
            .addQueryParameter("query", query.trim())
            .addQueryParameter("facets", facets)
            .addQueryParameter("limit", clampedLimit.toString())
            .build()
            .toString()

        val jsonText = ModrinthUrlSupport.fetchBoundedApiText(
            httpClient = sharedHttpClient,
            url = url,
            urlValidator = ::isAllowedModrinthUrl,
            logger = logger,
        ) ?: return emptyList()
        return ModrinthJsonSupport.parseSearchHits(jsonText, catalog, ::isAllowedModrinthUrl)
    }

    suspend fun buildInstallPlan(
        projectIds: List<String>,
        mcVersion: String,
        catalog: CompanionCatalog,
        loadedFabricModIds: Set<String>,
        managedProjectIds: Set<String>,
    ): InstallPlan {
        if (ModrinthUrlSupport.isNetworkBlocked()) {
            return InstallPlan(
                entries = emptyList(),
                skippedBundled = emptyList(),
                skippedNonFabricDeps = emptyList(),
                unresolvedErrors = listOf("Companion mod downloader is disabled."),
            )
        }
        return InstallPlanResolver(
            client = this,
            mcVersion = mcVersion.trim(),
            catalog = catalog,
            loadedFabricModIds = loadedFabricModIds,
            managedProjectIds = managedProjectIds,
        ).resolve(projectIds)
    }

    suspend fun openVerifiedDownloadStream(downloadUrl: String): InputStream = withContext(Dispatchers.IO) {
        if (ModrinthUrlSupport.isNetworkBlocked()) {
            throw IOException("Companion mod download aborted")
        }
        val response = ModrinthUrlSupport.executeWithValidatedRedirects(
            httpClient = sharedHttpClient,
            initialUrl = downloadUrl,
            urlValidator = ::isAllowedDownloadUrl,
        )
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw IOException("Modrinth download failed with HTTP $code")
        }
        val declaredLength = response.body.contentLength()
        if (declaredLength > MAX_FILE_SIZE) {
            response.close()
            throw IOException("Modrinth file exceeds maximum allowed size ($MAX_FILE_SIZE bytes)")
        }
        ModrinthUrlSupport.BoundedDownloadInputStream(response.body.byteStream(), response, MAX_FILE_SIZE)
    }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://api.modrinth.com"
        const val MAX_API_BYTES = 2_097_152
        const val MAX_FILE_SIZE = 134_217_728L
        const val MAX_REDIRECTS = 5
        const val MAX_DEPENDENCY_DEPTH = 4
        const val DEFAULT_SEARCH_LIMIT = 20
        const val MAX_SEARCH_LIMIT = 100
        val DEFAULT_ALLOWED_HOSTS: Set<String> = setOf("api.modrinth.com", "cdn.modrinth.com")
        val SHA512_REGEX = Regex("^[0-9a-f]{128}$")

        private val LOOPBACK_HOSTS: Set<String> = setOf("127.0.0.1", "localhost", "::1")
        private val OPEN_ALLOWED_TYPES: Set<String> = setOf("release", "beta", "alpha")
        private val LEADING_MC_OR_LOADER_PREFIX = Regex(
            "^(?:(?:fabric-)?mc\\d+\\.\\d+(?:\\.\\d+)?[-+_](?:fabric[-+_])?|fabric-\\d+\\.\\d+(?:\\.\\d+)?[-+_])",
            RegexOption.IGNORE_CASE,
        )
        private val SEMVER_CORE_REGEX = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?")
        private val logger = LogManager.getLogger("MeteorBounce/ModrinthClient")
        private val gson = Gson()

        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .cache(null)
                .proxy(Proxy.NO_PROXY)
                .build()
        }
    }
}

private class InstallPlanResolver(
    private val client: ModrinthClient,
    private val mcVersion: String,
    private val catalog: CompanionCatalog,
    private val loadedFabricModIds: Set<String>,
    private val managedProjectIds: Set<String>,
) {

    private data class PlannedEntryDraft(
        val projectId: String,
        val slug: String,
        val name: String,
        val tier: CompanionTier,
        val fabricModId: String?,
        val resolvedVersion: ModrinthResolvedVersion,
    )

    private val byProjectId = catalog.mods.associateBy { it.projectId }
    private val bySlug = catalog.mods.associateBy { it.slug }
    private val rootIds = LinkedHashSet<String>()
    private val queue = ArrayDeque<Pair<String, Int>>()
    private val enqueuedOrVisited = HashSet<String>()
    private val requiredByMap = LinkedHashMap<String, LinkedHashSet<String>>()
    private val resolvedDrafts = LinkedHashMap<String, PlannedEntryDraft>()
    private val skippedBundled = LinkedHashSet<String>()
    private val skippedNonFabricDeps = LinkedHashSet<String>()
    private val unresolvedErrors = ArrayList<String>()

    suspend fun resolve(projectIds: List<String>): InstallPlan {
        enqueueRoots(projectIds)

        while (queue.isNotEmpty()) {
            if (SelfDestruct.isDestructed || CompanionCatalogService.isDisabled()) {
                unresolvedErrors.add("Companion mod operation cancelled.")
                break
            }
            val (currentId, depth) = queue.removeFirst()
            resolveNode(currentId, depth)
        }

        val entries = resolvedDrafts.values.map { draft ->
            InstallPlanEntry(
                projectId = draft.projectId,
                slug = draft.slug,
                name = draft.name,
                tier = draft.tier,
                fabricModId = draft.fabricModId,
                resolvedVersion = draft.resolvedVersion,
                autoDependency = draft.projectId !in rootIds,
                requiredBy = requiredByMap[draft.projectId]?.toSet() ?: emptySet(),
            )
        }
        return InstallPlan(
            entries = entries,
            skippedBundled = skippedBundled.toList(),
            skippedNonFabricDeps = skippedNonFabricDeps.toList(),
            unresolvedErrors = unresolvedErrors.toList(),
        )
    }

    private fun enqueueRoots(projectIds: List<String>) {
        for (rawId in projectIds) {
            val clean = rawId.trim()
            if (!ModrinthJsonFields.isSafeIdentifier(clean)) {
                if (clean.isNotEmpty()) {
                    unresolvedErrors.add("Invalid Modrinth project identifier '$clean'.")
                }
                continue
            }
            val spec = findSpec(clean)
            val canonicalId = spec?.projectId ?: clean
            if (isBundled(canonicalId, spec?.fabricModId, clean)) {
                skippedBundled.add(canonicalId)
                continue
            }
            if (rootIds.add(canonicalId) && enqueuedOrVisited.add(canonicalId)) {
                queue.addLast(canonicalId to 0)
            }
        }
    }

    private suspend fun resolveNode(currentId: String, depth: Int) {
        val spec = findSpec(currentId)
        val resolved = client.resolveLatestVersion(currentId, mcVersion, spec?.versionConstraint)
        if (resolved == null) {
            handleUnresolvedNode(currentId, depth, spec)
            return
        }

        val canonicalId = resolved.projectId
        val effectiveSpec = spec ?: findSpec(canonicalId)
        val mappedModId = effectiveSpec?.fabricModId ?: catalog.knownDependencyModIds[canonicalId]
        if (isBundled(canonicalId, mappedModId)) {
            markResolvedBundled(currentId, canonicalId)
            return
        }

        val summary = if (effectiveSpec == null) client.fetchProjectSummary(canonicalId) else null
        if (isBundled(canonicalId, mappedModId, summary?.slug)) {
            markResolvedBundled(currentId, canonicalId)
            return
        }
        val alreadyInstalledDep = depth > 0 &&
            canonicalId !in rootIds &&
            (canonicalId in managedProjectIds || (mappedModId != null && mappedModId in loadedFabricModIds))
        if (alreadyInstalledDep) return

        propagateCanonicalId(currentId, canonicalId)
        if (canonicalId !in resolvedDrafts) {
            resolvedDrafts[canonicalId] = PlannedEntryDraft(
                projectId = canonicalId,
                slug = effectiveSpec?.slug ?: summary?.slug ?: canonicalId,
                name = effectiveSpec?.name ?: summary?.title ?: mappedModId ?: canonicalId,
                tier = effectiveSpec?.tier ?: CompanionTier.UNVERIFIED,
                fabricModId = mappedModId,
                resolvedVersion = resolved,
            )
        }

        enqueueDependencies(canonicalId, depth, resolved.dependencies)
    }

    private fun markResolvedBundled(originalId: String, canonicalId: String) {
        skippedBundled.add(canonicalId)
        rootIds.remove(originalId)
        rootIds.remove(canonicalId)
        requiredByMap.remove(originalId)
        requiredByMap.remove(canonicalId)
    }

    private fun propagateCanonicalId(originalId: String, canonicalId: String) {
        if (canonicalId == originalId) return
        enqueuedOrVisited.add(canonicalId)
        val existingRequirers = requiredByMap.remove(originalId)
        if (existingRequirers != null) {
            requiredByMap.getOrPut(canonicalId) { LinkedHashSet() }.addAll(existingRequirers)
        }
        if (rootIds.remove(originalId)) {
            rootIds.add(canonicalId)
        }
    }

    private suspend fun handleUnresolvedNode(
        currentId: String,
        depth: Int,
        spec: CompanionModSpec?,
    ) {
        val summary = client.fetchProjectSummary(currentId)
        if (summary != null) {
            val mappedModId = spec?.fabricModId ?: catalog.knownDependencyModIds[summary.id]
            if (isBundled(summary.id, mappedModId, summary.slug)) {
                markResolvedBundled(currentId, summary.id)
                return
            }
        }
        val isNonFabricDep = depth > 0 &&
            summary != null &&
            summary.loaders.none { it.equals("fabric", ignoreCase = true) }
        if (isNonFabricDep) {
            skippedNonFabricDeps.add(currentId)
            return
        }
        val displayName = spec?.name ?: summary?.title ?: currentId
        unresolvedErrors.add("No compatible Fabric $mcVersion release found for $displayName ($currentId).")
    }

    private fun enqueueDependencies(
        parentId: String,
        parentDepth: Int,
        dependencies: List<ModrinthDependency>,
    ) {
        for (dep in dependencies) {
            if (dep.type != "required") continue
            enqueueSingleRequiredDep(parentId, parentDepth, dep.projectId)
        }
    }

    private fun enqueueSingleRequiredDep(parentId: String, parentDepth: Int, depId: String) {
        val spec = findSpec(depId)
        val canonicalId = spec?.projectId ?: depId
        val mappedModId = spec?.fabricModId ?: catalog.knownDependencyModIds[canonicalId]

        if (isBundled(canonicalId, mappedModId, depId)) {
            skippedBundled.add(canonicalId)
            return
        }
        val alreadyInstalled = canonicalId !in rootIds &&
            (canonicalId in managedProjectIds || (mappedModId != null && mappedModId in loadedFabricModIds))
        if (alreadyInstalled) return

        requiredByMap.getOrPut(canonicalId) { LinkedHashSet() }.add(parentId)
        if (!enqueuedOrVisited.add(canonicalId)) return

        if (parentDepth >= ModrinthClient.MAX_DEPENDENCY_DEPTH) {
            unresolvedErrors.add(
                "Dependency depth limit (${ModrinthClient.MAX_DEPENDENCY_DEPTH}) exceeded for '$canonicalId' " +
                    "required by '$parentId'.",
            )
            return
        }
        queue.addLast(canonicalId to (parentDepth + 1))
    }

    private fun findSpec(idOrSlug: String): CompanionModSpec? = byProjectId[idOrSlug] ?: bySlug[idOrSlug]

    private fun isBundled(idOrSlug: String, fabricModId: String?, resolvedSlug: String? = null): Boolean =
        idOrSlug in catalog.bundledProjectIds ||
            idOrSlug in catalog.bundledModIds ||
            (fabricModId != null && fabricModId in catalog.bundledModIds) ||
            (resolvedSlug != null && resolvedSlug in catalog.bundledModIds)
}

private object ModrinthVersionSelector {

    fun selectPreferredVersion(
        versions: List<ModrinthResolvedVersion>,
        constraint: VersionConstraint?,
        matcher: (String, String, VersionConstraint?) -> Boolean,
    ): ModrinthResolvedVersion? {
        val matching = versions.filter { matcher(it.versionNumber, it.versionType, constraint) }
        if (matching.isEmpty()) return null

        val allowedOrder = if (constraint == null) listOf("release", "beta", "alpha") else listOf("release", "beta")
        for (preferredType in allowedOrder) {
            val best = matching
                .filter { it.versionType == preferredType }
                .maxWithOrNull(
                    compareBy<ModrinthResolvedVersion> { parsePublishedInstant(it.datePublished) }
                        .thenBy { it.datePublished },
                )
            if (best != null) return best
        }
        return null
    }

    private fun parsePublishedInstant(raw: String): Instant =
        runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrDefault(Instant.EPOCH)

    fun compareSemVerCore(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int {
        if (a.first != b.first) return a.first.compareTo(b.first)
        if (a.second != b.second) return a.second.compareTo(b.second)
        return a.third.compareTo(b.third)
    }
}

private object ModrinthUrlSupport {

    private const val STREAM_CHUNK_SIZE = 16_384
    private const val USER_AGENT = "MeteorBounce-CompanionMods"
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    fun isNetworkBlocked(): Boolean =
        SelfDestruct.isDestructed || CompanionCatalogService.isDisabled()

    fun isAllowedUrl(url: String, allowedHosts: Set<String>, requireHttps: Boolean): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false

        val uriHost = uri.host?.lowercase(Locale.ROOT) ?: return false
        val okHost = httpUrl.host.lowercase(Locale.ROOT)
        val schemeOk = if (requireHttps) {
            uri.scheme.equals("https", ignoreCase = true) && httpUrl.isHttps
        } else {
            uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
        }
        val portOk = if (requireHttps || httpUrl.isHttps) {
            (uri.port == -1 || uri.port == 443) && httpUrl.port == 443
        } else {
            uri.port == -1 || uri.port in 1..65535
        }
        val authOk = uri.rawUserInfo == null && httpUrl.username.isEmpty() && httpUrl.password.isEmpty()
        val pathOk = hasSafePath(uri, httpUrl.pathSegments)

        return schemeOk && portOk && authOk && pathOk && uriHost == okHost && okHost in allowedHosts
    }

    private fun hasSafePath(uri: URI, pathSegments: List<String>): Boolean {
        val rawPath = uri.rawPath ?: return false
        if (rawPath.contains('\\')) return false
        return uri.normalize().rawPath == rawPath && pathSegments.none { it == "." || it == ".." }
    }

    suspend fun fetchBoundedApiText(
        httpClient: OkHttpClient,
        url: String,
        urlValidator: (String) -> Boolean,
        logger: Logger,
    ): String? = withContext(Dispatchers.IO) {
        if (isNetworkBlocked()) return@withContext null
        val bytes = try {
            executeWithValidatedRedirects(
                httpClient = httpClient,
                initialUrl = url,
                urlValidator = urlValidator,
                acceptHeader = "application/json",
            ).use { response ->
                if (!response.isSuccessful) return@use null
                val declaredLength = response.body.contentLength()
                if (declaredLength > ModrinthClient.MAX_API_BYTES) return@use null
                readBounded(response.body.byteStream(), ModrinthClient.MAX_API_BYTES)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            logger.warn("Modrinth API request failed for $url", e)
            null
        } ?: return@withContext null

        ModrinthJsonFields.decodeUtf8Strict(bytes)
    }

    suspend fun executeWithValidatedRedirects(
        httpClient: OkHttpClient,
        initialUrl: String,
        urlValidator: (String) -> Boolean,
        acceptHeader: String? = null,
    ): Response {
        var currentUrl = initialUrl
        var failureReason = "Modrinth redirect loop exceeded limit"

        for (hop in 0..ModrinthClient.MAX_REDIRECTS) {
            if (isNetworkBlocked()) {
                failureReason = "Modrinth network request aborted"
                break
            }
            if (!urlValidator(currentUrl)) {
                failureReason = "Blocked Modrinth request to disallowed host: $currentUrl"
                break
            }
            val response = httpClient.newCall(buildRequest(currentUrl, acceptHeader)).executeAsync()
            val nextUrl = resolveRedirectTarget(response) ?: return response
            currentUrl = nextUrl
            if (hop == ModrinthClient.MAX_REDIRECTS) {
                failureReason = "Too many redirects from Modrinth endpoint"
            }
        }
        throw IOException(failureReason)
    }

    private fun buildRequest(url: String, acceptHeader: String?): Request =
        Request.Builder()
            .url(url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", USER_AGENT)
            .apply {
                if (acceptHeader != null) {
                    header("Accept", acceptHeader)
                }
            }
            .build()

    private fun resolveRedirectTarget(response: Response): String? {
        val location = response.header("Location")
        if (response.code !in REDIRECT_CODES || location.isNullOrBlank()) {
            return null
        }
        val nextUrl = response.request.url.resolve(location)?.toString()
        response.close()
        return nextUrl ?: throw IOException("Malformed redirect target from Modrinth endpoint")
    }

    fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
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

    class BoundedDownloadInputStream(
        private val delegate: InputStream,
        private val response: Response,
        private val maxBytes: Long,
    ) : InputStream() {
        private var bytesRead = 0L

        override fun read(): Int {
            if (SelfDestruct.isDestructed) {
                runCatching { close() }
                throw IOException("Companion mod download aborted")
            }
            val value = delegate.read()
            if (value != -1) {
                bytesRead += 1L
                if (bytesRead > maxBytes) {
                    runCatching { close() }
                    throw IOException("Modrinth download stream exceeded maximum allowed size ($maxBytes bytes)")
                }
            }
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (SelfDestruct.isDestructed) {
                runCatching { close() }
                throw IOException("Companion mod download aborted")
            }
            val count = delegate.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
                if (bytesRead > maxBytes) {
                    runCatching { close() }
                    throw IOException("Modrinth download stream exceeded maximum allowed size ($maxBytes bytes)")
                }
            }
            return count
        }

        override fun close() {
            try {
                delegate.close()
            } finally {
                response.close()
            }
        }
    }
}

private object ModrinthJsonSupport {

    private val ALLOWED_VERSION_TYPES = setOf("release", "beta", "alpha")

    fun parseVersionsArray(
        jsonText: String,
        mcVersion: String,
        isAllowedFileUrl: (String) -> Boolean,
    ): List<ModrinthResolvedVersion> {
        val array = runCatching { JsonParser.parseString(jsonText) }
            .getOrNull()
            ?.takeIf { it.isJsonArray }
            ?.asJsonArray
            ?: return emptyList()

        return array.mapNotNull { elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            parseVersionObject(obj, mcVersion, isAllowedFileUrl)
        }
    }

    fun parseProjectSummary(jsonText: String): ModrinthProjectInfo? {
        val obj = runCatching { JsonParser.parseString(jsonText) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return null

        val id = ModrinthJsonFields.requiredSafeId(obj, "id") ?: return null
        val slug = ModrinthJsonFields.requiredString(obj, "slug") ?: return null
        val title = ModrinthJsonFields.requiredString(obj, "title") ?: return null
        val loaders = ModrinthJsonFields.stringList(obj, "loaders")?.map { it.lowercase(Locale.ROOT) } ?: return null
        return ModrinthProjectInfo(id = id, slug = slug, title = title, loaders = loaders)
    }

    fun parseSearchHits(
        jsonText: String,
        catalog: CompanionCatalog,
        isAllowedIconUrl: (String) -> Boolean,
    ): List<ModrinthSearchHit> {
        val root = runCatching { JsonParser.parseString(jsonText) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return emptyList()
        val hitsArray = root.get("hits")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()

        val byProjectId = catalog.mods.associateBy { it.projectId }
        val bySlug = catalog.mods.associateBy { it.slug }

        return hitsArray.mapNotNull { elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            parseSearchHitObject(obj, byProjectId, bySlug, catalog.knownDependencyModIds, isAllowedIconUrl)
        }
    }

    private fun parseSearchHitObject(
        obj: JsonObject,
        byProjectId: Map<String, CompanionModSpec>,
        bySlug: Map<String, CompanionModSpec>,
        knownDepIds: Map<String, String>,
        isAllowedIconUrl: (String) -> Boolean,
    ): ModrinthSearchHit? {
        val projectId = ModrinthJsonFields.requiredSafeId(obj, "project_id") ?: return null
        val slug = ModrinthJsonFields.requiredString(obj, "slug") ?: return null
        val title = ModrinthJsonFields.requiredString(obj, "title") ?: return null
        val description = ModrinthJsonFields.optionalString(obj, "description").orEmpty()
        val author = ModrinthJsonFields.optionalString(obj, "author").orEmpty()
        val downloads = ModrinthJsonFields.exactNonNegativeLong(obj, "downloads") ?: 0L
        val iconUrl = ModrinthJsonFields.optionalString(obj, "icon_url")?.takeIf { isAllowedIconUrl(it) }

        val spec = byProjectId[projectId] ?: bySlug[slug]
        return ModrinthSearchHit(
            projectId = projectId,
            slug = slug,
            title = title,
            description = description,
            author = author,
            downloads = downloads,
            iconUrl = iconUrl,
            tier = spec?.tier ?: CompanionTier.UNVERIFIED,
            fabricModId = spec?.fabricModId ?: knownDepIds[projectId],
            versionConstraint = spec?.versionConstraint,
        )
    }

    private fun parseVersionObject(
        obj: JsonObject,
        mcVersion: String,
        isAllowedFileUrl: (String) -> Boolean,
    ): ModrinthResolvedVersion? {
        val versionId = ModrinthJsonFields.requiredSafeId(obj, "id") ?: return null
        val projectId = ModrinthJsonFields.requiredSafeId(obj, "project_id") ?: return null
        val versionNumber = ModrinthJsonFields.requiredString(obj, "version_number") ?: return null
        val versionType = ModrinthJsonFields.requiredString(obj, "version_type")?.lowercase(Locale.ROOT)
            ?.takeIf { it in ALLOWED_VERSION_TYPES } ?: return null
        val loaders = ModrinthJsonFields.stringList(obj, "loaders")?.map { it.lowercase(Locale.ROOT) }
            ?.takeIf { "fabric" in it } ?: return null
        if (!matchesGameVersion(obj, mcVersion)) return null

        val filesArray = obj.get("files")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val selectedFile = selectPrimaryJarFile(filesArray, isAllowedFileUrl) ?: return null
        val datePublished = ModrinthJsonFields.optionalString(obj, "date_published").orEmpty()
        val dependencies = parseDependencies(obj.get("dependencies"))

        return ModrinthResolvedVersion(
            projectId = projectId,
            versionId = versionId,
            versionNumber = versionNumber,
            versionType = versionType,
            datePublished = datePublished,
            loaders = loaders,
            file = selectedFile,
            dependencies = dependencies,
        )
    }

    private fun matchesGameVersion(obj: JsonObject, mcVersion: String): Boolean {
        val elem = obj.get("game_versions") ?: return true
        if (elem.isJsonNull) return true
        val array = elem.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        return array.any { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim() == mcVersion
        }
    }

    private fun selectPrimaryJarFile(
        filesArray: JsonArray,
        isAllowedFileUrl: (String) -> Boolean,
    ): ModrinthVersionFile? {
        var fallback: ModrinthVersionFile? = null
        for (item in filesArray) {
            val fileObj = item.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val parsed = parseVersionFile(fileObj, isAllowedFileUrl) ?: continue
            val isPrimary = (fileObj.get("primary") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean == true
            if (isPrimary) return parsed
            if (fallback == null) {
                fallback = parsed
            }
        }
        return fallback
    }

    private fun parseVersionFile(
        fileObj: JsonObject,
        isAllowedFileUrl: (String) -> Boolean,
    ): ModrinthVersionFile? {
        val fileName = ModrinthJsonFields.requiredString(fileObj, "filename")
            ?.takeIf { ModrinthJsonFields.isSafeFileName(it) && it.lowercase(Locale.ROOT).endsWith(".jar") }
            ?: return null
        val downloadUrl = ModrinthJsonFields.requiredString(fileObj, "url")?.takeIf(isAllowedFileUrl) ?: return null
        val sizeBytes = ModrinthJsonFields.exactNonNegativeLong(fileObj, "size")
            ?.takeIf { it in 1L..ModrinthClient.MAX_FILE_SIZE } ?: return null
        val hashesObj = fileObj.get("hashes")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val sha512 = ModrinthJsonFields.requiredString(hashesObj, "sha512")
            ?.takeIf { ModrinthClient.SHA512_REGEX.matches(it) } ?: return null

        return ModrinthVersionFile(
            fileName = fileName,
            downloadUrl = downloadUrl,
            sha512 = sha512,
            sizeBytes = sizeBytes,
        )
    }

    private fun parseDependencies(elem: JsonElement?): List<ModrinthDependency> {
        val array = elem?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val projectId = ModrinthJsonFields.requiredSafeId(obj, "project_id") ?: return@mapNotNull null
            val depType = ModrinthJsonFields.requiredString(obj, "dependency_type")
                ?.lowercase(Locale.ROOT) ?: return@mapNotNull null
            val versionId = ModrinthJsonFields.optionalString(obj, "version_id")
            ModrinthDependency(projectId = projectId, versionId = versionId, type = depType)
        }
    }
}

private object ModrinthJsonFields {

    fun isSafeFileName(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isNotEmpty() &&
            !trimmed.contains('/') &&
            !trimmed.contains('\\') &&
            !trimmed.contains("..") &&
            trimmed.none { it.isISOControl() }
    }

    fun isSafeIdentifier(value: String): Boolean {
        val trimmed = value.trim()
        return isSafeFileName(trimmed) &&
            trimmed != "." &&
            !trimmed.contains('?') &&
            !trimmed.contains('#') &&
            trimmed.none { it.isWhitespace() }
    }

    fun decodeUtf8Strict(bytes: ByteArray): String? = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    fun requiredString(obj: JsonObject, key: String): String? =
        (obj.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }

    fun requiredSafeId(obj: JsonObject, key: String): String? =
        requiredString(obj, key)?.takeIf { isSafeIdentifier(it) }

    fun optionalString(obj: JsonObject, key: String): String? =
        (obj.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }

    fun exactNonNegativeLong(obj: JsonObject, key: String): Long? {
        val prim = (obj.get(key) as? JsonPrimitive)?.takeIf { it.isNumber } ?: return null
        val text = prim.asString
        if (text.contains('.') || text.contains('e', ignoreCase = true)) return null
        return text.toLongOrNull()?.takeIf { it >= 0L }
    }

    fun stringList(obj: JsonObject, key: String): List<String>? {
        val array = obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val out = ArrayList<String>(array.size())
        for (item in array) {
            val value = (item as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            out.add(value)
        }
        return out
    }
}
