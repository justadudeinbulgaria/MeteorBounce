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
package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.api.services.client.UpdateInstaller
import net.ccbluex.liquidbounce.features.addon.AddonInstaller
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.companions.ActiveModIntegration
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionBatchResult
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionCatalog
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionCatalogService
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModManager
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModSpec
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionOperationResult
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionOverlapHint
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionStateFile
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionTier
import net.ccbluex.liquidbounce.frankenstein.companions.LoadedCatalog
import net.ccbluex.liquidbounce.frankenstein.companions.ManagedModEntry
import net.ccbluex.liquidbounce.frankenstein.companions.ModrinthClient
import net.ccbluex.liquidbounce.frankenstein.companions.ModrinthDependency
import net.ccbluex.liquidbounce.frankenstein.companions.ModrinthProjectInfo
import net.ccbluex.liquidbounce.frankenstein.companions.ModrinthResolvedVersion
import net.ccbluex.liquidbounce.frankenstein.companions.ModrinthSearchHit
import net.ccbluex.liquidbounce.frankenstein.companions.VersionConstraint
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.minecraft.util.Util
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Locale

private const val VERSION_CACHE_TTL_MS = 5L * 60L * 1000L
private const val MAX_CONCURRENT_LOOKUPS = 6
private const val DEFAULT_SEARCH_LIMIT = 20
private const val MAX_ROUTE_SEARCH_LIMIT = 25
private const val MAX_INSTALL_BATCH_SIZE = 64

private val KNOWN_DEPENDENCY_DISPLAY_NAMES = mapOf(
    "placeholder-api" to "Placeholder API",
    "malilib" to "MaLiLib",
    "cloth-config" to "Cloth Config",
    "yet_another_config_lib_v3" to "YetAnotherConfigLib",
)

private val defaultModrinthClient: ModrinthClient by lazy { ModrinthClient() }

private val defaultRouteHandler: CompanionModRouteHandler by lazy {
    CompanionModRouteHandler(
        catalogProvider = { forceRefresh -> CompanionCatalogService.loadCatalog(forceRefresh = forceRefresh) },
        modrinthClient = defaultModrinthClient,
        env = DefaultCompanionRuntimeEnv,
        versionCache = CompanionVersionCache(),
    )
}

internal interface CompanionRuntimeEnv {
    val isDisabled: Boolean
    val isLauncherManaged: Boolean
    val isRestartRequired: Boolean
    fun shouldPromptInitialSetup(): Boolean
    fun loadState(): CompanionStateFile
    fun markSetupCompleted()
    fun currentLoadedMods(): Map<String, String>
    fun currentEnabledModuleNames(): Set<String>
    fun resolveModsDir(): Path
    fun openDirectory(dir: File)
    suspend fun installProjects(projectIds: List<String>, markSetupCompleted: Boolean): CompanionBatchResult
    suspend fun removeProject(projectId: String, force: Boolean): CompanionOperationResult
}

private object DefaultCompanionRuntimeEnv : CompanionRuntimeEnv {
    override val isDisabled: Boolean
        get() = CompanionModManager.isDisabled() || SelfDestruct.isDestructed

    override val isLauncherManaged: Boolean
        get() = System.getProperty("minecraft.launcher.brand") == "LiquidLauncher" ||
            runCatching { AddonInstaller.launcherManaged }.getOrDefault(false)

    override val isRestartRequired: Boolean
        get() = CompanionModManager.restartRequired

    override fun shouldPromptInitialSetup(): Boolean = CompanionModManager.shouldPromptInitialSetup()

    override fun loadState(): CompanionStateFile = CompanionModManager.loadState()

    override fun markSetupCompleted() = CompanionModManager.markSetupCompleted()

    override fun currentLoadedMods(): Map<String, String> = CompanionModIntegrations.currentLoadedMods()

    override fun currentEnabledModuleNames(): Set<String> = CompanionModIntegrations.currentEnabledModuleNames()

    override fun resolveModsDir(): Path = UpdateInstaller.resolveModsDir()

    override fun openDirectory(dir: File) = Util.getPlatform().openFile(dir)

    override suspend fun installProjects(
        projectIds: List<String>,
        markSetupCompleted: Boolean,
    ): CompanionBatchResult = CompanionModManager.installProjects(
        projectIds = projectIds,
        markSetupCompleted = markSetupCompleted,
    )

    override suspend fun removeProject(projectId: String, force: Boolean): CompanionOperationResult =
        CompanionModManager.removeProject(projectId = projectId, force = force)
}

internal class CompanionVersionCache(
    private val ttlMs: Long = VERSION_CACHE_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {

    private data class VersionCacheKey(
        val projectId: String,
        val mcVersion: String,
        val constraint: VersionConstraint?,
    )

    private data class TimedCacheEntry<V>(
        val value: V,
        val expiresAtMs: Long,
    )

    private val cacheLock = Mutex()
    private val lookupSemaphore = Semaphore(MAX_CONCURRENT_LOOKUPS)
    private val entries = HashMap<VersionCacheKey, TimedCacheEntry<ModrinthResolvedVersion>>()
    private val summaryEntries = HashMap<String, TimedCacheEntry<ModrinthProjectInfo>>()

    suspend fun clear() {
        cacheLock.withLock {
            entries.clear()
            summaryEntries.clear()
        }
    }

    suspend fun resolveAll(
        specs: List<CompanionModSpec>,
        mcVersion: String,
        forceRefresh: Boolean,
        isNetworkAllowed: () -> Boolean,
        modrinthClient: ModrinthClient,
    ): Map<String, ModrinthResolvedVersion> {
        val uniqueSpecs = specs.distinctBy { it.projectId }
        val keys = uniqueSpecs.map { VersionCacheKey(it.projectId, mcVersion, it.versionConstraint) }
        val byKey = resolveCachedBatch(
            keys = keys,
            cacheMap = entries,
            forceRefresh = forceRefresh,
            isNetworkAllowed = isNetworkAllowed,
        ) { key ->
            modrinthClient.resolveLatestVersion(
                idOrSlug = key.projectId,
                mcVersion = key.mcVersion,
                constraint = key.constraint,
            )
        }
        return buildMap(byKey.size) {
            for ((key, resolved) in byKey) {
                put(key.projectId, resolved)
            }
        }
    }

    suspend fun resolveProjectSummaries(
        projectIds: Collection<String>,
        forceRefresh: Boolean,
        isNetworkAllowed: () -> Boolean,
        modrinthClient: ModrinthClient,
    ): Map<String, ModrinthProjectInfo> = resolveCachedBatch(
        keys = projectIds.map { it.trim() }.filter { it.isNotEmpty() },
        cacheMap = summaryEntries,
        forceRefresh = forceRefresh,
        isNetworkAllowed = isNetworkAllowed,
    ) { projectId ->
        modrinthClient.fetchProjectSummary(projectId)
    }

    private suspend fun <K, V> resolveCachedBatch(
        keys: List<K>,
        cacheMap: MutableMap<K, TimedCacheEntry<V>>,
        forceRefresh: Boolean,
        isNetworkAllowed: () -> Boolean,
        fetcher: suspend (K) -> V?,
    ): Map<K, V> {
        if (!isNetworkAllowed()) {
            if (SelfDestruct.isDestructed) {
                clear()
            }
            return emptyMap()
        }

        val uniqueKeys = keys.distinct()
        val (cachedResults, misses) = partitionTimedCache(uniqueKeys, cacheMap, forceRefresh)
        if (misses.isEmpty()) {
            return cachedResults
        }

        val fetched = coroutineScope {
            misses.map { key ->
                async {
                    lookupSemaphore.withPermit {
                        key to safeFetch(key, isNetworkAllowed, fetcher)
                    }
                }
            }.awaitAll()
        }

        val committed = commitFetchedBatch(fetched, cacheMap, cachedResults, isNetworkAllowed)
        return if (committed) cachedResults else emptyMap()
    }

    private suspend fun <K, V> commitFetchedBatch(
        fetched: List<Pair<K, V?>>,
        cacheMap: MutableMap<K, TimedCacheEntry<V>>,
        cachedResults: MutableMap<K, V>,
        isNetworkAllowed: () -> Boolean,
    ): Boolean {
        val resolvedAt = clockMs()
        return cacheLock.withLock {
            if (!isNetworkAllowed()) {
                if (SelfDestruct.isDestructed) {
                    entries.clear()
                    summaryEntries.clear()
                }
                return@withLock false
            }
            for ((key, value) in fetched) {
                if (value != null) {
                    cacheMap[key] = TimedCacheEntry(value, resolvedAt + ttlMs)
                    cachedResults[key] = value
                } else {
                    cacheMap.remove(key)
                }
            }
            true
        }
    }

    private suspend fun <K, V> partitionTimedCache(
        keys: List<K>,
        cacheMap: MutableMap<K, TimedCacheEntry<V>>,
        forceRefresh: Boolean,
    ): Pair<MutableMap<K, V>, List<K>> {
        val now = clockMs()
        val cachedResults = LinkedHashMap<K, V>(keys.size)
        val misses = ArrayList<K>()

        cacheLock.withLock {
            for (key in keys) {
                if (forceRefresh) {
                    cacheMap.remove(key)
                    misses.add(key)
                    continue
                }
                val cached = cacheMap[key]
                if (cached != null && now < cached.expiresAtMs) {
                    cachedResults[key] = cached.value
                } else {
                    if (cached != null) {
                        cacheMap.remove(key)
                    }
                    misses.add(key)
                }
            }
        }
        return cachedResults to misses
    }

    private suspend fun <K, V> safeFetch(
        key: K,
        isNetworkAllowed: () -> Boolean,
        fetcher: suspend (K) -> V?,
    ): V? {
        if (!isNetworkAllowed()) return null
        return try {
            fetcher(key)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }
}

internal class CompanionModRouteHandler(
    private val catalogProvider: suspend (Boolean) -> LoadedCatalog,
    private val modrinthClient: ModrinthClient,
    private val env: CompanionRuntimeEnv,
    private val versionCache: CompanionVersionCache = CompanionVersionCache(),
) {

    suspend fun buildSnapshotJson(forceRefresh: Boolean = false): JsonObject {
        val loadedMods = env.currentLoadedMods()
        val mcVersion = resolveMcVersion(loadedMods)
        val loadedCatalog = catalogProvider(forceRefresh)
        val state = env.loadState()
        val ctx = buildSerializationContext(loadedCatalog.catalog, state, loadedMods, mcVersion, forceRefresh)
        val activeIntegrations = CompanionModIntegrations.detectActiveIntegrations(loadedMods)
        val overlapHints = CompanionModIntegrations.computeOverlapHints(
            loadedModIds = loadedMods.keys,
            enabledModuleNames = env.currentEnabledModuleNames(),
        )

        return JsonObject().apply {
            addProperty("disabled", env.isDisabled)
            addProperty("launcherManaged", env.isLauncherManaged)
            addProperty("setupPromptPending", env.shouldPromptInitialSetup())
            addProperty("restartRequired", env.isRestartRequired)
            addProperty("mcVersion", mcVersion)
            addProperty("modsDir", env.resolveModsDir().toString())
            addProperty("catalogSource", loadedCatalog.source.id)
            addProperty("catalogVersion", loadedCatalog.catalog.catalogVersion)
            addProperty("catalogKeyFingerprint", loadedCatalog.keyFingerprint)
            add("catalogMods", JsonArray().apply {
                loadedCatalog.catalog.mods.forEach { spec -> add(ctx.catalogModToJson(spec)) }
            })
            add("managedMods", JsonArray().apply {
                state.managed.values.forEach { entry -> add(ctx.managedModToJson(entry)) }
            })
            add("activeIntegrations", JsonArray().apply {
                activeIntegrations.forEach { integration -> add(integration.toJson()) }
            })
            add("overlapHints", JsonArray().apply {
                overlapHints.forEach { hint -> add(hint.toJson()) }
            })
        }
    }

    private suspend fun buildSerializationContext(
        catalog: CompanionCatalog,
        state: CompanionStateFile,
        loadedMods: Map<String, String>,
        mcVersion: String,
        forceRefresh: Boolean,
    ): SnapshotSerializationContext {
        val catalogProjectIds = catalog.mods.mapTo(HashSet()) { it.projectId }
        val extraManagedSpecs = state.managed.values
            .filter { it.projectId !in catalogProjectIds }
            .map { it.toLookupSpec() }

        val resolvedVersions = versionCache.resolveAll(
            specs = catalog.mods + extraManagedSpecs,
            mcVersion = mcVersion,
            forceRefresh = forceRefresh,
            isNetworkAllowed = { !env.isDisabled },
            modrinthClient = modrinthClient,
        )

        val loadedModsLower = loadedMods.entries.associate { (id, ver) -> id.lowercase(Locale.ENGLISH) to ver }
        val preCtx = SnapshotSerializationContext(catalog, state, loadedModsLower, resolvedVersions)
        val unknownDepIds = preCtx.collectUnknownRequiredDependencyIds()
        if (unknownDepIds.isEmpty()) return preCtx

        val resolvedDepSummaries = versionCache.resolveProjectSummaries(
            projectIds = unknownDepIds,
            forceRefresh = forceRefresh,
            isNetworkAllowed = { !env.isDisabled },
            modrinthClient = modrinthClient,
        )
        return preCtx.withResolvedSummaries(resolvedDepSummaries)
    }

    suspend fun searchJson(rawQuery: String, requestedLimit: Int?): JsonObject {
        val query = rawQuery.trim()
        val limit = (requestedLimit ?: DEFAULT_SEARCH_LIMIT).coerceIn(1, MAX_ROUTE_SEARCH_LIMIT)
        val loadedMods = env.currentLoadedMods()
        val mcVersion = resolveMcVersion(loadedMods)

        if (query.isEmpty() || env.isDisabled) {
            return JsonObject().apply {
                addProperty("query", query)
                addProperty("mcVersion", mcVersion)
                add("hits", JsonArray())
            }
        }

        val loadedCatalog = catalogProvider(false)
        val hits = modrinthClient.searchMods(
            query = query,
            mcVersion = mcVersion,
            catalog = loadedCatalog.catalog,
            limit = limit,
        )
        val state = env.loadState()
        val loadedModIdsLower = loadedMods.keys.mapTo(HashSet()) { it.lowercase(Locale.ENGLISH) }

        return JsonObject().apply {
            addProperty("query", query)
            addProperty("mcVersion", mcVersion)
            add("hits", JsonArray().apply {
                hits.forEach { hit -> add(hit.toJson(state, loadedModIdsLower)) }
            })
        }
    }

    suspend fun install(projectIds: List<String>, markSetupCompleted: Boolean): CompanionBatchResult =
        env.installProjects(projectIds, markSetupCompleted)

    suspend fun remove(projectId: String, force: Boolean): CompanionOperationResult =
        env.removeProject(projectId, force)

    suspend fun completeSetupJson(): JsonObject = withContext(Dispatchers.IO) {
        env.markSetupCompleted()
        JsonObject().apply {
            addProperty("setupPromptPending", env.shouldPromptInitialSetup())
        }
    }

    suspend fun openModsFolder(): Boolean {
        if (SelfDestruct.isDestructed) return false
        return withContext(Dispatchers.IO) {
            val dir = resolveSafeModsDirectoryForOpen(env.resolveModsDir()) ?: return@withContext false
            env.openDirectory(dir.toFile())
            true
        }
    }

    private fun resolveMcVersion(loadedMods: Map<String, String>): String =
        loadedMods["minecraft"]?.takeIf { it.isNotBlank() } ?: CompanionModManager.DEFAULT_MINECRAFT_VERSION

    private fun ManagedModEntry.toLookupSpec(): CompanionModSpec = CompanionModSpec(
        slug = slug,
        projectId = projectId,
        fabricModId = fabricModId ?: slug,
        name = name,
        summary = "",
        category = "",
        tier = CompanionTier.UNVERIFIED,
        defaultSelected = false,
        versionConstraint = null,
        integrationNote = null,
    )
}

private class SnapshotSerializationContext(
    private val catalog: CompanionCatalog,
    private val state: CompanionStateFile,
    private val loadedModsLower: Map<String, String>,
    private val resolvedVersions: Map<String, ModrinthResolvedVersion>,
    private val resolvedDepSummaries: Map<String, ModrinthProjectInfo> = emptyMap(),
) {
    private val byProjectId = catalog.mods.associateBy { it.projectId }
    private val bySlug = catalog.mods.associateBy { it.slug }
    private val bundledModIdsLower = catalog.bundledModIds.mapTo(HashSet()) { it.lowercase(Locale.ENGLISH) }

    fun withResolvedSummaries(summaries: Map<String, ModrinthProjectInfo>): SnapshotSerializationContext =
        if (summaries.isEmpty()) {
            this
        } else {
            SnapshotSerializationContext(catalog, state, loadedModsLower, resolvedVersions, summaries)
        }

    fun collectUnknownRequiredDependencyIds(): Set<String> {
        val unknown = LinkedHashSet<String>()
        for (spec in catalog.mods) {
            val latest = resolvedVersions[spec.projectId] ?: continue
            for (dep in latest.dependencies) {
                if (!dep.type.equals("required", ignoreCase = true)) continue
                if (needsSummaryLookup(dep.projectId, spec.projectId)) {
                    unknown.add(dep.projectId)
                }
            }
        }
        return unknown
    }

    private fun needsSummaryLookup(rawDepId: String, parentProjectId: String): Boolean {
        val depSpec = byProjectId[rawDepId] ?: bySlug[rawDepId]
        val canonicalId = depSpec?.projectId ?: rawDepId
        val mappedModId = depSpec?.fabricModId
            ?: catalog.knownDependencyModIds[canonicalId]
            ?: catalog.knownDependencyModIds[rawDepId]
        val knownLocally = canonicalId == parentProjectId ||
            depSpec != null ||
            mappedModId != null ||
            isBundledDependency(rawDepId, canonicalId, depSpec, mappedModId) ||
            isSatisfiedDependency(rawDepId, canonicalId, mappedModId)
        return !knownLocally
    }

    fun catalogModToJson(spec: CompanionModSpec): JsonObject {
        val managedEntry = state.managed[spec.projectId]
        val loadedVersion = loadedModsLower[spec.fabricModId.lowercase(Locale.ENGLISH)]
        val isManaged = managedEntry != null
        val isInstalled = isManaged || loadedVersion != null
        val isExternal = loadedVersion != null && !isManaged
        val installedVersion = managedEntry?.versionNumber ?: loadedVersion
        val latest = resolvedVersions[spec.projectId]
        val updateAvailable = isManaged && latest != null && latest.versionId != managedEntry.versionId
        val autoDependencies = computeAutoDependencies(spec, latest)

        return JsonObject().apply {
            addProperty("slug", spec.slug)
            addProperty("projectId", spec.projectId)
            addProperty("fabricModId", spec.fabricModId)
            addProperty("name", spec.name)
            addProperty("summary", spec.summary)
            addProperty("category", spec.category)
            addProperty("tier", spec.tier.id)
            addProperty("defaultSelected", spec.defaultSelected)
            addProperty("integrationNote", spec.integrationNote)
            addProperty("installed", isInstalled)
            addProperty("installedExternally", isExternal)
            addProperty("managed", isManaged)
            addProperty("installedVersion", installedVersion)
            addProperty("latestVersion", latest?.versionNumber)
            addProperty("latestFileName", latest?.file?.fileName)
            addProperty("latestSizeBytes", latest?.file?.sizeBytes)
            addProperty("updateAvailable", updateAvailable)
            add("autoDependencies", JsonArray().apply {
                autoDependencies.forEach(::add)
            })
        }
    }

    fun managedModToJson(entry: ManagedModEntry): JsonObject {
        val modIdLower = entry.fabricModId?.lowercase(Locale.ENGLISH)
        val isLoaded = modIdLower != null && modIdLower in loadedModsLower
        val latest = resolvedVersions[entry.projectId]
        val updateAvailable = latest != null && latest.versionId != entry.versionId

        return JsonObject().apply {
            addProperty("projectId", entry.projectId)
            addProperty("slug", entry.slug)
            addProperty("name", entry.name)
            addProperty("fabricModId", entry.fabricModId)
            addProperty("fileName", entry.fileName)
            addProperty("versionId", entry.versionId)
            addProperty("versionNumber", entry.versionNumber)
            addProperty("tier", entry.tier)
            add("requiredBy", JsonArray().apply {
                entry.requiredBy.forEach(::add)
            })
            addProperty("installedAt", entry.installedAt)
            addProperty("loaded", isLoaded)
            addProperty("latestVersion", latest?.versionNumber)
            addProperty("updateAvailable", updateAvailable)
        }
    }

    private fun computeAutoDependencies(
        spec: CompanionModSpec,
        latest: ModrinthResolvedVersion?,
    ): List<String> =
        latest?.dependencies
            ?.mapNotNull { dep -> resolveMissingDependencyLabel(dep, spec.projectId) }
            ?.distinct()
            ?: emptyList()

    private fun resolveMissingDependencyLabel(
        dep: ModrinthDependency,
        parentProjectId: String,
    ): String? {
        if (!dep.type.equals("required", ignoreCase = true)) return null
        val depSpec = byProjectId[dep.projectId] ?: bySlug[dep.projectId]
        val canonicalId = depSpec?.projectId ?: dep.projectId
        val mappedModId = depSpec?.fabricModId
            ?: catalog.knownDependencyModIds[canonicalId]
            ?: catalog.knownDependencyModIds[dep.projectId]
        val shouldSkip = canonicalId == parentProjectId ||
            isBundledDependency(dep.projectId, canonicalId, depSpec, mappedModId) ||
            isSatisfiedDependency(dep.projectId, canonicalId, mappedModId)
        if (shouldSkip) return null
        if (depSpec != null || mappedModId != null) {
            return formatDependencyLabel(canonicalId, depSpec, mappedModId)
        }
        val summary = resolvedDepSummaries[dep.projectId] ?: return canonicalId
        return resolveUnknownSummaryLabel(summary)
    }

    private fun resolveUnknownSummaryLabel(summary: ModrinthProjectInfo): String? {
        if (summary.loaders.none { it.equals("fabric", ignoreCase = true) }) return null
        val summarySpec = byProjectId[summary.id] ?: bySlug[summary.slug]
        val mappedModId = summarySpec?.fabricModId ?: catalog.knownDependencyModIds[summary.id]
        val bundled = isBundledDependency(summary.slug, summary.id, summarySpec, mappedModId) ||
            summary.slug.lowercase(Locale.ENGLISH) in bundledModIdsLower
        if (bundled || isSatisfiedDependency(summary.slug, summary.id, mappedModId)) return null
        return summarySpec?.name ?: summary.title
    }

    private fun isBundledDependency(
        rawId: String,
        canonicalId: String,
        depSpec: CompanionModSpec?,
        mappedModId: String?,
    ): Boolean {
        val idMatches = rawId in catalog.bundledProjectIds ||
            canonicalId in catalog.bundledProjectIds ||
            rawId in catalog.bundledModIds ||
            canonicalId in catalog.bundledModIds
        val modIdMatches = mappedModId != null && mappedModId.lowercase(Locale.ENGLISH) in bundledModIdsLower
        val slugMatches = depSpec != null && depSpec.slug.lowercase(Locale.ENGLISH) in bundledModIdsLower
        return idMatches || modIdMatches || slugMatches
    }

    private fun isSatisfiedDependency(
        rawId: String,
        canonicalId: String,
        mappedModId: String?,
    ): Boolean {
        if (rawId in state.managed || canonicalId in state.managed) return true
        return mappedModId != null && mappedModId.lowercase(Locale.ENGLISH) in loadedModsLower
    }

    private fun formatDependencyLabel(
        canonicalId: String,
        depSpec: CompanionModSpec?,
        mappedModId: String?,
    ): String {
        if (depSpec != null) return depSpec.name
        if (mappedModId != null) {
            return KNOWN_DEPENDENCY_DISPLAY_NAMES[mappedModId.lowercase(Locale.ENGLISH)] ?: mappedModId
        }
        return canonicalId
    }
}

private fun ActiveModIntegration.toJson(): JsonObject = JsonObject().apply {
    addProperty("modId", modId)
    addProperty("name", name)
    addProperty("version", version)
    addProperty("status", status)
}

private fun CompanionOverlapHint.toJson(): JsonObject = JsonObject().apply {
    addProperty("modId", modId)
    addProperty("modName", modName)
    add("overlappingModules", JsonArray().apply {
        overlappingModules.forEach(::add)
    })
    addProperty("advice", advice)
}

private fun ModrinthSearchHit.toJson(
    state: CompanionStateFile,
    loadedModIdsLower: Set<String>,
): JsonObject {
    val isManaged = projectId in state.managed
    val isLoaded = fabricModId != null && fabricModId.lowercase(Locale.ENGLISH) in loadedModIdsLower
    val isInstalled = isManaged || isLoaded
    val isExternal = isLoaded && !isManaged

    return JsonObject().apply {
        addProperty("projectId", projectId)
        addProperty("slug", slug)
        addProperty("title", title)
        addProperty("description", description)
        addProperty("author", author)
        addProperty("downloads", downloads)
        addProperty("iconUrl", iconUrl)
        addProperty("tier", tier.id)
        addProperty("fabricModId", fabricModId)
        addProperty("installed", isInstalled)
        addProperty("managed", isManaged)
        addProperty("installedExternally", isExternal)
    }
}

internal fun CompanionBatchResult.toJson(): JsonObject = JsonObject().apply {
    add("results", JsonArray().apply {
        results.forEach { result -> add(result.toJson()) }
    })
    addProperty("restartRequired", restartRequired)
    add("unresolvedErrors", JsonArray().apply {
        unresolvedErrors.forEach(::add)
    })
}

internal fun CompanionOperationResult.toJson(): JsonObject = JsonObject().apply {
    addProperty("projectId", projectId)
    addProperty("slug", slug)
    addProperty("name", name)
    addProperty("status", status)
    addProperty("message", message)
    addProperty("fileName", fileName)
    addProperty("stagedPath", stagedPath)
    addProperty("oldFileName", oldFileName)
    add("dependents", JsonArray().apply {
        dependents.forEach(::add)
    })
}

internal fun resolveSafeModsDirectoryForOpen(modsDir: Path): Path? = try {
    val exists = Files.exists(modsDir, LinkOption.NOFOLLOW_LINKS)
    when {
        Files.isSymbolicLink(modsDir) -> null
        exists && !Files.isDirectory(modsDir, LinkOption.NOFOLLOW_LINKS) -> null
        else -> {
            if (!exists) {
                Files.createDirectories(modsDir)
            }
            modsDir.toRealPath().takeIf { realDir ->
                !Files.isSymbolicLink(realDir) && Files.isDirectory(realDir, LinkOption.NOFOLLOW_LINKS)
            }
        }
    }
} catch (_: IOException) {
    null
}

private data class InstallCompanionsRequest(
    val projectIds: List<String?>? = null,
    val markSetupCompleted: Boolean = false,
)

private data class RemoveCompanionRequest(
    val projectId: String? = null,
    val force: Boolean = false,
)

private suspend inline fun <reified T : Any> ApplicationCall.receiveOrBadRequest(reason: String): T =
    try {
        receive<T>()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        badRequest(reason)
    }

internal fun Route.companionModRoutes(
    handler: CompanionModRouteHandler = defaultRouteHandler,
) = route("/companions") {
    get {
        val refresh = call.request.queryParameters["refresh"]?.equals("true", ignoreCase = true) == true
        call.respond(handler.buildSnapshotJson(forceRefresh = refresh))
    }

    get("/search") {
        val rawQuery = call.request.queryParameters["q"].orEmpty()
        val rawLimit = call.request.queryParameters["limit"]?.toIntOrNull()
        call.respond(handler.searchJson(rawQuery = rawQuery, requestedLimit = rawLimit))
    }

    post("/install") {
        val body = call.receiveOrBadRequest<InstallCompanionsRequest>("Invalid install request body")
        val rawIds = body.projectIds ?: call.badRequest("Missing 'projectIds'")
        val sanitizedIds = rawIds.mapNotNull { it?.trim() }.filter { it.isNotEmpty() }
        if (sanitizedIds.isEmpty() && !body.markSetupCompleted) {
            call.badRequest("No projectIds specified")
        }
        if (sanitizedIds.size > MAX_INSTALL_BATCH_SIZE) {
            call.badRequest("Too many projectIds in a single install batch (max $MAX_INSTALL_BATCH_SIZE)")
        }

        val result = handler.install(sanitizedIds, body.markSetupCompleted)
        call.respond(result.toJson())
    }

    post("/remove") {
        val body = call.receiveOrBadRequest<RemoveCompanionRequest>("Invalid remove request body")
        val projectId = body.projectId?.trim()?.takeIf { it.isNotEmpty() }
            ?: call.badRequest("Missing 'projectId'")
        val result = handler.remove(projectId, body.force)
        call.respond(result.toJson())
    }

    post("/complete-setup") {
        call.respond(handler.completeSetupJson())
    }

    post("/open-mods-folder") {
        if (!handler.openModsFolder()) {
            call.forbidden("Refused unsafe or symlinked mods directory")
        }
        call.respond(HttpStatusCode.NoContent)
    }
}
