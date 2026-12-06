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

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.api.services.client.UpdateInstaller
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.CompanionModsProgressEvent
import net.ccbluex.liquidbounce.features.addon.AddonInstaller
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.fabricmc.loader.api.FabricLoader
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

@Suppress("LongParameterList")
data class ManagedModEntry(
    val projectId: String,
    val slug: String,
    val name: String,
    val fabricModId: String?,
    val fileName: String,
    val versionId: String,
    val versionNumber: String,
    val sha512: String,
    val tier: String,
    val requiredBy: Set<String>,
    val installedAt: String,
)

data class CompanionStateFile(
    val schemaVersion: Int = 1,
    val setupCompleted: Boolean = false,
    val setupCompletedAt: String? = null,
    val managed: Map<String, ManagedModEntry> = emptyMap(),
)

@Suppress("LongParameterList")
data class CompanionOperationResult(
    val projectId: String,
    val slug: String,
    val name: String,
    val status: String,
    val message: String,
    val fileName: String? = null,
    val stagedPath: String? = null,
    val oldFileName: String? = null,
    val dependents: List<String> = emptyList(),
)

data class CompanionBatchResult(
    val results: List<CompanionOperationResult>,
    val restartRequired: Boolean,
    val unresolvedErrors: List<String>,
)

internal object CompanionModManager {

    const val STAGING_DIR_NAME = "meteorbounce-companion-updates"
    const val MAX_COMPANION_JAR_BYTES = 134_217_728L
    const val DISABLE_PROPERTY = CompanionCatalogService.DISABLE_PROPERTY
    const val STATE_FILE_NAME = "companion-mods.json"
    const val DEFAULT_MINECRAFT_VERSION = "26.2"

    private val operationMutex = Mutex()
    private val defaultModrinthClient: ModrinthClient by lazy { ModrinthClient() }

    @Volatile
    var restartRequired: Boolean = false

    fun isDisabled(): Boolean = CompanionCatalogService.isDisabled()

    fun defaultStateFile(): Path = ConfigSystem.rootFolder.toPath().resolve(STATE_FILE_NAME)

    fun isSafeCompanionJarFileName(fileName: String): Boolean = CompanionFileOps.isSafeJarFileName(fileName)

    fun loadState(stateFile: Path = defaultStateFile()): CompanionStateFile =
        CompanionStateStore.load(stateFile)

    fun markSetupCompleted(stateFile: Path = defaultStateFile()) {
        if (SelfDestruct.isDestructed || Files.isSymbolicLink(stateFile)) return
        CompanionStateStore.markSetupCompleted(stateFile)
    }

    fun shouldPromptInitialSetup(stateFile: Path = defaultStateFile()): Boolean {
        if (SelfDestruct.isDestructed || isDisabled() || CompanionEnv.isLauncherManaged()) return false
        return !loadState(stateFile).setupCompleted
    }

    @Suppress("LongParameterList")
    suspend fun installProjects(
        projectIds: List<String>,
        markSetupCompleted: Boolean = false,
        modsDir: Path = UpdateInstaller.resolveModsDir(),
        stateFile: Path = defaultStateFile(),
        mcVersion: String = CompanionEnv.currentMinecraftVersion(),
        catalogProvider: suspend () -> CompanionCatalog = { CompanionCatalogService.loadCatalog().catalog },
        modrinthClient: ModrinthClient = defaultModrinthClient,
        loadedFabricModIds: Set<String> = CompanionEnv.currentLoadedFabricModIds(),
        deleteOldJar: (Path) -> Unit = { Files.deleteIfExists(it) },
        isCancelled: () -> Boolean = { SelfDestruct.isDestructed },
        launcherManaged: Boolean = CompanionEnv.isLauncherManaged(),
        planOverride: InstallPlan? = null,
        downloadStreamProvider: (suspend (String) -> InputStream)? = null,
    ): CompanionBatchResult {
        val preflightError = CompanionEnv.preflightBlockReason(isCancelled, launcherManaged)
        if (preflightError != null) {
            return CompanionBatchResult(emptyList(), restartRequired, listOf(preflightError))
        }

        return operationMutex.withLock {
            val lockedError = CompanionEnv.preflightBlockReason(isCancelled, launcherManaged)
            if (lockedError != null) {
                return@withLock CompanionBatchResult(emptyList(), restartRequired, listOf(lockedError))
            }
            val modsDirReal = CompanionFileOps.resolveSafeModsDir(modsDir, createIfMissing = true)
                ?: return@withLock CompanionBatchResult(
                    results = emptyList(),
                    restartRequired = restartRequired,
                    unresolvedErrors = listOf("Refused unsafe or symlinked mods directory: $modsDir"),
                )
            if (Files.isSymbolicLink(stateFile)) {
                return@withLock CompanionBatchResult(
                    results = emptyList(),
                    restartRequired = restartRequired,
                    unresolvedErrors = listOf("Refused symlinked companion manifest: $stateFile"),
                )
            }

            CompanionInstallExecutor.executeBatch(
                InstallContext(
                    projectIds = projectIds,
                    markSetupCompleted = markSetupCompleted,
                    modsDirReal = modsDirReal,
                    stateFile = stateFile,
                    mcVersion = mcVersion,
                    catalogProvider = catalogProvider,
                    modrinthClient = modrinthClient,
                    loadedFabricModIds = loadedFabricModIds,
                    deleteOldJar = deleteOldJar,
                    isCancelled = isCancelled,
                    planOverride = planOverride,
                    downloadStreamProvider = downloadStreamProvider,
                ),
            )
        }
    }

    @Suppress("LongParameterList")
    suspend fun removeProject(
        projectId: String,
        force: Boolean = false,
        modsDir: Path = UpdateInstaller.resolveModsDir(),
        stateFile: Path = defaultStateFile(),
        loadedFabricModIds: Set<String> = CompanionEnv.currentLoadedFabricModIds(),
        deleteJar: (Path) -> Unit = { Files.deleteIfExists(it) },
        isCancelled: () -> Boolean = { SelfDestruct.isDestructed },
        launcherManaged: Boolean = CompanionEnv.isLauncherManaged(),
    ): CompanionOperationResult {
        val preflightError = CompanionEnv.preflightBlockReason(isCancelled, launcherManaged)
        if (preflightError != null) {
            return CompanionOperationResult(projectId, projectId, projectId, "failed", preflightError)
        }

        return operationMutex.withLock {
            val lockedError = CompanionEnv.preflightBlockReason(isCancelled, launcherManaged)
            if (lockedError != null) {
                return@withLock CompanionOperationResult(projectId, projectId, projectId, "failed", lockedError)
            }
            if (Files.isSymbolicLink(modsDir) || Files.isSymbolicLink(stateFile)) {
                return@withLock CompanionOperationResult(
                    projectId = projectId,
                    slug = projectId,
                    name = projectId,
                    status = "failed",
                    message = "Refused symlinked mods directory or companion manifest.",
                )
            }
            val modsDirReal = CompanionFileOps.resolveSafeModsDir(modsDir, createIfMissing = false)
            CompanionRemoveExecutor.remove(
                RemoveContext(
                    projectId = projectId,
                    force = force,
                    modsDirReal = modsDirReal,
                    stateFile = stateFile,
                    loadedFabricModIds = loadedFabricModIds,
                    deleteJar = deleteJar,
                ),
            )
        }
    }

    fun wipeStagingFiles(modsDir: Path = UpdateInstaller.resolveModsDir()) {
        CompanionFileOps.wipeStagingFiles(modsDir)
    }
}

private object CompanionEnv {

    fun isLauncherManaged(): Boolean =
        System.getProperty("minecraft.launcher.brand") == "LiquidLauncher" ||
            runCatching { AddonInstaller.launcherManaged }.getOrDefault(false)

    fun currentMinecraftVersion(): String = runCatching {
        FabricLoader.getInstance().getModContainer("minecraft").orElse(null)?.metadata?.version?.friendlyString
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: CompanionModManager.DEFAULT_MINECRAFT_VERSION

    fun currentLoadedFabricModIds(): Set<String> = runCatching {
        FabricLoader.getInstance().allMods.map { it.metadata.id }.toSet()
    }.getOrDefault(emptySet())

    fun preflightBlockReason(isCancelled: () -> Boolean, launcherManaged: Boolean): String? = when {
        isCancelled() || SelfDestruct.isDestructed -> "Companion mod operation cancelled."
        CompanionModManager.isDisabled() -> "Companion mod downloader is disabled."
        launcherManaged -> "Mods folder is managed by LiquidLauncher; direct companion mod changes are disabled."
        else -> null
    }

    @Suppress("LongParameterList")
    fun emitProgress(
        phase: String,
        currentMod: String?,
        completedCount: Int,
        totalCount: Int,
        bytesDownloaded: Long,
        totalBytes: Long,
    ) {
        if (SelfDestruct.isDestructed) return
        EventManager.callEvent(
            CompanionModsProgressEvent(
                phase = phase,
                currentMod = currentMod,
                completedCount = completedCount,
                totalCount = totalCount,
                bytesDownloaded = bytesDownloaded,
                totalBytes = totalBytes,
            ),
        )
    }
}

@Suppress("LongParameterList")
private class InstallContext(
    val projectIds: List<String>,
    val markSetupCompleted: Boolean,
    val modsDirReal: Path,
    val stateFile: Path,
    val mcVersion: String,
    val catalogProvider: suspend () -> CompanionCatalog,
    val modrinthClient: ModrinthClient,
    val loadedFabricModIds: Set<String>,
    val deleteOldJar: (Path) -> Unit,
    val isCancelled: () -> Boolean,
    val planOverride: InstallPlan?,
    val downloadStreamProvider: (suspend (String) -> InputStream)?,
)

@Suppress("LongParameterList")
private class RemoveContext(
    val projectId: String,
    val force: Boolean,
    val modsDirReal: Path?,
    val stateFile: Path,
    val loadedFabricModIds: Set<String>,
    val deleteJar: (Path) -> Unit,
)

private object CompanionInstallExecutor {

    private const val PART_PREFIX = ".meteorbounce-companion-"
    private const val PART_SUFFIX = ".part"
    private val UNSAFE_SLUG_CHARS = Regex("[^A-Za-z0-9_-]")

    suspend fun executeBatch(ctx: InstallContext): CompanionBatchResult {
        val catalog = ctx.catalogProvider()
        var currentState = CompanionStateStore.load(ctx.stateFile)
        val plan = ctx.planOverride ?: ctx.modrinthClient.buildInstallPlan(
            projectIds = ctx.projectIds,
            mcVersion = ctx.mcVersion,
            catalog = catalog,
            loadedFabricModIds = ctx.loadedFabricModIds,
            managedProjectIds = currentState.managed.keys,
        )

        val totalCount = plan.entries.size
        val totalBatchBytes = plan.entries.sumOf { it.resolvedVersion.file.sizeBytes.coerceAtLeast(0L) }
        CompanionEnv.emitProgress(
            phase = "resolving",
            currentMod = null,
            completedCount = 0,
            totalCount = totalCount,
            bytesDownloaded = 0L,
            totalBytes = totalBatchBytes,
        )

        val results = ArrayList<CompanionOperationResult>(totalCount)
        val extraErrors = ArrayList<String>()
        var cancelledMidBatch = false

        for ((index, entry) in plan.entries.withIndex()) {
            if (ctx.isCancelled() || SelfDestruct.isDestructed) {
                cancelledMidBatch = true
                extraErrors.add("Companion mod operation cancelled.")
                break
            }
            val (outcome, updatedState) = installSingleEntry(ctx, catalog, currentState, entry, index, totalCount)
            currentState = updatedState
            results.add(outcome)
            if (outcome.status == "failed") {
                extraErrors.add(outcome.message)
            }
        }

        if (ctx.markSetupCompleted && !cancelledMidBatch && !ctx.isCancelled() && !SelfDestruct.isDestructed) {
            currentState = CompanionStateStore.update(ctx.stateFile) { current ->
                current.copy(
                    setupCompleted = true,
                    setupCompletedAt = current.setupCompletedAt ?: Instant.now().toString(),
                )
            }
        }

        val completedCount = results.count { it.status == "installed" || it.status == "manual_swap_required" }
        CompanionEnv.emitProgress(
            phase = "completed",
            currentMod = null,
            completedCount = completedCount,
            totalCount = totalCount,
            bytesDownloaded = totalBatchBytes,
            totalBytes = totalBatchBytes,
        )

        return CompanionBatchResult(
            results = results,
            restartRequired = CompanionModManager.restartRequired,
            unresolvedErrors = plan.unresolvedErrors + extraErrors,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun installSingleEntry(
        ctx: InstallContext,
        catalog: CompanionCatalog,
        state: CompanionStateFile,
        entry: InstallPlanEntry,
        index: Int,
        totalCount: Int,
    ): Pair<CompanionOperationResult, CompanionStateFile> {
        val file = entry.resolvedVersion.file
        val targetJar = CompanionFileOps.resolveSafeJarTarget(ctx.modsDirReal, file.fileName)
            ?: return failResult(entry, "Refused unsafe or symlinked mod target '${file.fileName}'.") to state

        if (file.sizeBytes !in 1L..CompanionModManager.MAX_COMPANION_JAR_BYTES) {
            return failResult(entry, "Refused '${entry.name}': JAR size ${file.sizeBytes} exceeds 128 MB cap.") to state
        }
        val expectedSha512 = file.sha512.lowercase(Locale.ROOT)
        if (!ModrinthClient.SHA512_REGEX.matches(expectedSha512)) {
            return failResult(entry, "Refused '${entry.name}': missing valid SHA-512 hash.") to state
        }

        val existingManaged = state.managed[entry.projectId]
        val existingOldJar = existingManaged?.let { CompanionFileOps.resolveSafeJarTarget(ctx.modsDirReal, it.fileName) }
        if (existingManaged != null && existingOldJar == null) {
            return failResult(entry, "Refused update for '${entry.name}': existing JAR path is unsafe or symlinked.") to state
        }

        val safeSlug = entry.slug.replace(UNSAFE_SLUG_CHARS, "_").ifEmpty { "mod" }
        val partFile = ctx.modsDirReal.resolve("$PART_PREFIX$safeSlug-${System.nanoTime()}$PART_SUFFIX")
        return withContext(Dispatchers.IO) {
            try {
                downloadInspectAndPromote(
                    ctx = ctx,
                    catalog = catalog,
                    state = state,
                    entry = entry,
                    partFile = partFile,
                    targetJar = targetJar,
                    existingManaged = existingManaged,
                    existingOldJar = existingOldJar,
                    expectedSha512 = expectedSha512,
                    index = index,
                    totalCount = totalCount,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IOException) {
                failResult(entry, "Failed to install '${entry.name}': ${e.message ?: e.javaClass.simpleName}") to state
            } finally {
                runCatching { Files.deleteIfExists(partFile) }
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun downloadInspectAndPromote(
        ctx: InstallContext,
        catalog: CompanionCatalog,
        state: CompanionStateFile,
        entry: InstallPlanEntry,
        partFile: Path,
        targetJar: Path,
        existingManaged: ManagedModEntry?,
        existingOldJar: Path?,
        expectedSha512: String,
        index: Int,
        totalCount: Int,
    ): Pair<CompanionOperationResult, CompanionStateFile> {
        val downloadError = downloadToPartAndVerify(ctx, entry, partFile, expectedSha512, index, totalCount)
        if (downloadError != null) return failResult(entry, downloadError) to state

        if (ctx.isCancelled() || SelfDestruct.isDestructed) {
            return failResult(entry, "Companion mod operation cancelled.") to state
        }

        val fileSize = entry.resolvedVersion.file.sizeBytes
        CompanionEnv.emitProgress("verifying", entry.name, index, totalCount, fileSize, fileSize)
        val inspected = runCatching { CompanionJarInspector.inspectJar(partFile) }.getOrElse { err ->
            return failResult(entry, "Invalid JAR for '${entry.name}': ${err.message ?: "inspection failed"}") to state
        }

        val collisionResult = checkLocalCollisions(
            entry = entry,
            inspected = inspected,
            catalog = catalog,
            state = state,
            loadedFabricModIds = ctx.loadedFabricModIds,
            targetJar = targetJar,
            existingManaged = existingManaged,
            existingOldJar = existingOldJar,
        )
        if (collisionResult != null) return collisionResult to state

        CompanionEnv.emitProgress("installing", entry.name, index, totalCount, fileSize, fileSize)
        return promoteVerifiedPart(
            ctx = ctx,
            state = state,
            entry = entry,
            resolvedModId = inspected.rootModId ?: entry.fabricModId,
            partFile = partFile,
            targetJar = targetJar,
            existingManaged = existingManaged,
            existingOldJar = existingOldJar,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun downloadToPartAndVerify(
        ctx: InstallContext,
        entry: InstallPlanEntry,
        partFile: Path,
        expectedSha512: String,
        index: Int,
        totalCount: Int,
    ): String? {
        val file = entry.resolvedVersion.file
        return CompanionFileOps.downloadAndVerifySha512(
            streamProvider = {
                ctx.downloadStreamProvider?.invoke(file.downloadUrl)
                    ?: ctx.modrinthClient.openVerifiedDownloadStream(file.downloadUrl)
            },
            partFile = partFile,
            expectedSizeBytes = file.sizeBytes,
            expectedSha512 = expectedSha512,
            isCancelled = { ctx.isCancelled() || SelfDestruct.isDestructed },
        ) { bytesRead ->
            CompanionEnv.emitProgress(
                phase = "downloading",
                currentMod = entry.name,
                completedCount = index,
                totalCount = totalCount,
                bytesDownloaded = bytesRead,
                totalBytes = file.sizeBytes,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun checkLocalCollisions(
        entry: InstallPlanEntry,
        inspected: InspectedJarMods,
        catalog: CompanionCatalog,
        state: CompanionStateFile,
        loadedFabricModIds: Set<String>,
        targetJar: Path,
        existingManaged: ManagedModEntry?,
        existingOldJar: Path?,
    ): CompanionOperationResult? {
        val bundledRoot = inspected.rootModId?.takeIf { it in catalog.bundledModIds }
        val bundledNested = inspected.nestedModIds.firstOrNull { it in catalog.bundledModIds }
        val conflictingBundled = bundledRoot ?: bundledNested
        if (conflictingBundled != null) {
            return failResult(
                entry,
                "Rejected '${entry.name}': bundles '$conflictingBundled' which is already bundled inside MeteorBounce.",
            )
        }

        val resolvedModId = inspected.rootModId ?: entry.fabricModId
        val updatingSameManaged = existingManaged != null &&
            (existingManaged.fabricModId == null || resolvedModId == null || existingManaged.fabricModId == resolvedModId)

        if (resolvedModId != null && resolvedModId in loadedFabricModIds && !updatingSameManaged) {
            return CompanionOperationResult(
                projectId = entry.projectId,
                slug = entry.slug,
                name = entry.name,
                status = "already_installed_externally",
                message = "Mod '${entry.name}' (Fabric ID '$resolvedModId') is already installed externally.",
            )
        }

        val otherManaged = resolvedModId?.let { id ->
            state.managed.values.firstOrNull { it.projectId != entry.projectId && it.fabricModId == id }
        }
        if (otherManaged != null) {
            val status = if (resolvedModId in loadedFabricModIds) "already_installed_externally" else "failed"
            return CompanionOperationResult(
                projectId = entry.projectId,
                slug = entry.slug,
                name = entry.name,
                status = status,
                message = "Fabric mod ID '$resolvedModId' is already managed by '${otherManaged.name}'.",
            )
        }

        val unmanagedFileAtTarget = Files.exists(targetJar, LinkOption.NOFOLLOW_LINKS) &&
            (existingManaged == null || targetJar != existingOldJar)
        if (unmanagedFileAtTarget) {
            return CompanionOperationResult(
                projectId = entry.projectId,
                slug = entry.slug,
                name = entry.name,
                status = "already_installed_externally",
                message = "File '${entry.resolvedVersion.file.fileName}' already exists in mods/ as an unmanaged JAR.",
            )
        }

        return null
    }

    @Suppress("LongParameterList")
    private fun promoteVerifiedPart(
        ctx: InstallContext,
        state: CompanionStateFile,
        entry: InstallPlanEntry,
        resolvedModId: String?,
        partFile: Path,
        targetJar: Path,
        existingManaged: ManagedModEntry?,
        existingOldJar: Path?,
    ): Pair<CompanionOperationResult, CompanionStateFile> {
        if (ctx.isCancelled() || SelfDestruct.isDestructed) {
            return failResult(entry, "Companion mod operation cancelled.") to state
        }
        if (Files.isSymbolicLink(targetJar)) {
            return failResult(entry, "Refused symlinked mod target '${targetJar.fileName}'.") to state
        }

        if (existingManaged != null && existingOldJar != null && Files.exists(existingOldJar, LinkOption.NOFOLLOW_LINKS)) {
            try {
                ctx.deleteOldJar(existingOldJar)
            } catch (_: IOException) {
                return stageForManualSwap(partFile, ctx.modsDirReal, existingManaged.fileName, entry) to state
            }
        }

        CompanionFileOps.moveFileSafely(partFile, targetJar)
        val updatedState = CompanionStateStore.update(ctx.stateFile) { current ->
            recordInstalledEntry(current, entry, resolvedModId)
        }
        CompanionModManager.restartRequired = true

        val fileName = entry.resolvedVersion.file.fileName
        return CompanionOperationResult(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            status = "installed",
            message = "Installed ${entry.name} ${entry.resolvedVersion.versionNumber} ($fileName). Restart Minecraft to apply.",
            fileName = fileName,
            oldFileName = existingManaged?.fileName,
        ) to updatedState
    }

    private fun stageForManualSwap(
        partFile: Path,
        modsDirReal: Path,
        oldFileName: String,
        entry: InstallPlanEntry,
    ): CompanionOperationResult {
        val newFileName = entry.resolvedVersion.file.fileName
        val stagingDir = modsDirReal.resolve(CompanionModManager.STAGING_DIR_NAME)
        val invalidStaging = Files.isSymbolicLink(stagingDir) ||
            (Files.exists(stagingDir, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS))
        if (invalidStaging) {
            return failResult(entry, "Refused symlinked or invalid staging directory: $stagingDir")
        }

        Files.createDirectories(stagingDir)
        val stagingDirReal = stagingDir.toRealPath()
        if (stagingDirReal.parent != modsDirReal) {
            return failResult(entry, "Staging directory escaped mods folder: $stagingDirReal")
        }
        val stagedJar = stagingDirReal.resolve(newFileName).normalize()
        if (stagedJar.parent != stagingDirReal || Files.isSymbolicLink(stagedJar)) {
            return failResult(entry, "Refused unsafe or symlinked staging target: $stagedJar")
        }

        CompanionFileOps.moveFileSafely(partFile, stagedJar)
        CompanionModManager.restartRequired = true
        return CompanionOperationResult(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            status = "manual_swap_required",
            message = "Verified $newFileName staged in mods/${CompanionModManager.STAGING_DIR_NAME}/. " +
                "Close Minecraft, remove $oldFileName, and move $newFileName into mods/.",
            fileName = newFileName,
            stagedPath = stagedJar.toString(),
            oldFileName = oldFileName,
        )
    }

    private fun recordInstalledEntry(
        state: CompanionStateFile,
        entry: InstallPlanEntry,
        resolvedModId: String?,
    ): CompanionStateFile {
        val updatedMap = LinkedHashMap<String, ManagedModEntry>(state.managed)
        val existing = updatedMap[entry.projectId]
        val mergedRequiredBy = LinkedHashSet<String>().apply {
            existing?.requiredBy?.let(::addAll)
            addAll(entry.requiredBy)
        }
        val file = entry.resolvedVersion.file
        updatedMap[entry.projectId] = ManagedModEntry(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            fabricModId = resolvedModId,
            fileName = file.fileName,
            versionId = entry.resolvedVersion.versionId,
            versionNumber = entry.resolvedVersion.versionNumber,
            sha512 = file.sha512.lowercase(Locale.ROOT),
            tier = entry.tier.id,
            requiredBy = mergedRequiredBy,
            installedAt = Instant.now().toString(),
        )

        for (dep in entry.resolvedVersion.dependencies) {
            if (dep.type != "required" || dep.projectId == entry.projectId) continue
            val managedDep = updatedMap[dep.projectId] ?: continue
            if (entry.projectId !in managedDep.requiredBy) {
                updatedMap[dep.projectId] = managedDep.copy(requiredBy = managedDep.requiredBy + entry.projectId)
            }
        }
        return state.copy(managed = updatedMap)
    }

    private fun failResult(entry: InstallPlanEntry, message: String): CompanionOperationResult =
        CompanionOperationResult(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            status = "failed",
            message = message,
        )
}

private object CompanionRemoveExecutor {

    fun remove(ctx: RemoveContext): CompanionOperationResult {
        val state = CompanionStateStore.load(ctx.stateFile)
        val entry = state.managed[ctx.projectId]
            ?: return CompanionOperationResult(
                projectId = ctx.projectId,
                slug = ctx.projectId,
                name = ctx.projectId,
                status = "failed",
                message = "Mod '${ctx.projectId}' is not managed by MeteorBounce and cannot be removed.",
            )

        val warning = checkDependentWarning(state, entry, ctx.force)
        if (warning != null) return warning

        val deleteFailure = deleteManagedJarOnDisk(ctx.modsDirReal, entry, ctx.deleteJar)
        if (deleteFailure != null) return deleteFailure

        CompanionStateStore.update(ctx.stateFile) { current ->
            removeEntryFromState(current, entry.projectId)
        }
        if (entry.fabricModId != null && entry.fabricModId in ctx.loadedFabricModIds) {
            CompanionModManager.restartRequired = true
        }

        return CompanionOperationResult(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            status = "removed",
            message = "Removed ${entry.name} (${entry.fileName}).",
            fileName = entry.fileName,
        )
    }

    private fun checkDependentWarning(
        state: CompanionStateFile,
        entry: ManagedModEntry,
        force: Boolean,
    ): CompanionOperationResult? {
        if (force) return null
        val activeDependents = entry.requiredBy
            .filter { depId -> depId != entry.projectId && depId in state.managed }
            .mapNotNull { depId -> state.managed[depId] }
        if (activeDependents.isEmpty()) return null
        val names = activeDependents.map { it.name }
        return CompanionOperationResult(
            projectId = entry.projectId,
            slug = entry.slug,
            name = entry.name,
            status = "dependency_warning",
            message = "${entry.name} is required by: ${names.joinToString(", ")}. Remove anyway?",
            fileName = entry.fileName,
            dependents = names,
        )
    }

    private fun deleteManagedJarOnDisk(
        modsDirReal: Path?,
        entry: ManagedModEntry,
        deleteJar: (Path) -> Unit,
    ): CompanionOperationResult? {
        val dir = modsDirReal ?: return null
        val targetJar = CompanionFileOps.resolveSafeJarTarget(dir, entry.fileName)
            ?: return CompanionOperationResult(
                projectId = entry.projectId,
                slug = entry.slug,
                name = entry.name,
                status = "failed",
                message = "Refused unsafe or symlinked managed JAR path '${entry.fileName}'.",
            )
        if (!Files.exists(targetJar, LinkOption.NOFOLLOW_LINKS)) return null
        return try {
            deleteJar(targetJar)
            null
        } catch (_: IOException) {
            CompanionOperationResult(
                projectId = entry.projectId,
                slug = entry.slug,
                name = entry.name,
                status = "manual_remove_required",
                message = "Cannot delete '${entry.fileName}' while Minecraft is running. " +
                    "Close Minecraft and delete '${entry.fileName}' from '$dir'.",
                fileName = entry.fileName,
            )
        }
    }

    private fun removeEntryFromState(state: CompanionStateFile, removedProjectId: String): CompanionStateFile {
        val remaining = LinkedHashMap<String, ManagedModEntry>(state.managed.size)
        for ((id, managedEntry) in state.managed) {
            if (id == removedProjectId) continue
            remaining[id] = if (removedProjectId in managedEntry.requiredBy) {
                managedEntry.copy(requiredBy = managedEntry.requiredBy - removedProjectId)
            } else {
                managedEntry
            }
        }
        return state.copy(managed = remaining)
    }
}

private object CompanionFileOps {

    private const val STREAM_BUFFER_SIZE = 32_768
    private const val PROGRESS_EMIT_STEP_BYTES = 65_536L
    private const val PART_PREFIX = ".meteorbounce-companion-"
    private const val PART_SUFFIX = ".part"
    private val SAFE_JAR_FILENAME_REGEX = Regex("^[A-Za-z0-9._+-]+\\.jar$")

    fun isSafeJarFileName(fileName: String): Boolean {
        val trimmed = fileName.trim()
        val hasBadChars = trimmed != fileName ||
            trimmed.isEmpty() ||
            trimmed == "." ||
            trimmed == ".." ||
            trimmed.startsWith('.') ||
            trimmed.contains("..") ||
            trimmed.contains('/') ||
            trimmed.contains('\\')
        if (hasBadChars) return false
        if (trimmed.lowercase(Locale.ROOT).startsWith("meteorbounce-")) return false
        return SAFE_JAR_FILENAME_REGEX.matches(trimmed)
    }

    fun resolveSafeModsDir(modsDir: Path, createIfMissing: Boolean): Path? {
        if (Files.isSymbolicLink(modsDir)) return null
        val exists = Files.exists(modsDir, LinkOption.NOFOLLOW_LINKS)
        if (exists && !Files.isDirectory(modsDir, LinkOption.NOFOLLOW_LINKS)) return null
        if (!exists) {
            if (!createIfMissing) return null
            Files.createDirectories(modsDir)
        }
        return modsDir.toRealPath()
    }

    fun resolveSafeJarTarget(modsDirReal: Path, fileName: String): Path? {
        if (!isSafeJarFileName(fileName)) return null
        val target = modsDirReal.resolve(fileName).normalize()
        if (target.parent != modsDirReal) return null
        if (Files.isSymbolicLink(target)) return null
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) return null
        return target
    }

    fun moveFileSafely(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Suppress("LongParameterList")
    suspend fun downloadAndVerifySha512(
        streamProvider: suspend () -> InputStream,
        partFile: Path,
        expectedSizeBytes: Long,
        expectedSha512: String,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit,
    ): String? {
        val streamResult = streamAndHashToPart(streamProvider, partFile, isCancelled, onProgress)
        if (streamResult.error != null) return streamResult.error
        if (streamResult.bytesWritten != expectedSizeBytes) {
            return "Downloaded JAR size mismatch: expected $expectedSizeBytes bytes, " +
                "received ${streamResult.bytesWritten} bytes."
        }
        onProgress(streamResult.bytesWritten)

        val expectedBytes = decodeHex(expectedSha512)
        if (!MessageDigest.isEqual(streamResult.sha512Digest, expectedBytes)) {
            return "Downloaded JAR failed SHA-512 verification against Modrinth metadata."
        }
        return null
    }

    private class StreamPartOutcome(
        val bytesWritten: Long,
        val sha512Digest: ByteArray,
        val error: String?,
    )

    private suspend fun streamAndHashToPart(
        streamProvider: suspend () -> InputStream,
        partFile: Path,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit,
    ): StreamPartOutcome {
        val digest = MessageDigest.getInstance("SHA-512")
        onProgress(0L)
        var bytesWritten = 0L
        var abortReason: String? = null
        streamProvider().use { input ->
            Files.newOutputStream(partFile).use { output ->
                val result = copyAndDigestStream(input, output, digest, isCancelled, onProgress)
                bytesWritten = result.first
                abortReason = result.second
            }
        }
        val finalError = abortReason ?: if (isCancelled()) "Companion mod download cancelled." else null
        return StreamPartOutcome(bytesWritten, digest.digest(), finalError)
    }

    private fun copyAndDigestStream(
        input: InputStream,
        output: java.io.OutputStream,
        digest: MessageDigest,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit,
    ): Pair<Long, String?> {
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var bytesWritten = 0L
        var lastProgressEmit = -PROGRESS_EMIT_STEP_BYTES

        while (true) {
            if (isCancelled()) return bytesWritten to "Companion mod download cancelled."
            val read = input.read(buffer)
            if (read == -1) return bytesWritten to null
            bytesWritten += read.toLong()
            if (bytesWritten > CompanionModManager.MAX_COMPANION_JAR_BYTES) {
                return bytesWritten to "Downloaded JAR exceeded ${CompanionModManager.MAX_COMPANION_JAR_BYTES} byte limit."
            }
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            if (bytesWritten - lastProgressEmit >= PROGRESS_EMIT_STEP_BYTES) {
                lastProgressEmit = bytesWritten
                onProgress(bytesWritten)
            }
        }
    }

    fun wipeStagingFiles(modsDir: Path) {
        runCatching {
            val modsDirReal = resolveSafeModsDir(modsDir, createIfMissing = false) ?: return
            val stagingDir = modsDirReal.resolve(CompanionModManager.STAGING_DIR_NAME)
            if (Files.isSymbolicLink(stagingDir)) {
                Files.deleteIfExists(stagingDir)
            } else if (Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
                deleteDirectoryNoFollow(stagingDir)
            }

            if (Files.isDirectory(modsDirReal, LinkOption.NOFOLLOW_LINKS)) {
                Files.list(modsDirReal).use { entries ->
                    entries.filter { path ->
                        val name = path.fileName.toString()
                        !Files.isSymbolicLink(path) &&
                            name.startsWith(PART_PREFIX) &&
                            name.endsWith(PART_SUFFIX)
                    }.forEach { path ->
                        runCatching { Files.deleteIfExists(path) }
                    }
                }
            }
        }
    }

    private fun deleteDirectoryNoFollow(dir: Path) {
        Files.list(dir).use { entries ->
            entries.forEach { entry ->
                runCatching {
                    if (!Files.isSymbolicLink(entry) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                        deleteDirectoryNoFollow(entry)
                    } else {
                        Files.deleteIfExists(entry)
                    }
                }
            }
        }
        runCatching { Files.deleteIfExists(dir) }
    }

    private fun decodeHex(hex: String): ByteArray = ByteArray(hex.length / 2) { index ->
        val hi = Character.digit(hex[index * 2], 16)
        val lo = Character.digit(hex[index * 2 + 1], 16)
        ((hi shl 4) or lo).toByte()
    }
}

private object CompanionStateStore {

    private const val MAX_STATE_FILE_BYTES = 16_777_216L
    private val logger = LogManager.getLogger("MeteorBounce/CompanionModManager")
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val stateLock = Any()

    fun load(stateFile: Path): CompanionStateFile = synchronized(stateLock) {
        loadUnsafe(stateFile)
    }

    fun update(
        stateFile: Path,
        transform: (CompanionStateFile) -> CompanionStateFile,
    ): CompanionStateFile = synchronized(stateLock) {
        val current = loadUnsafe(stateFile)
        val transformed = transform(current)
        val merged = transformed.copy(
            setupCompleted = current.setupCompleted || transformed.setupCompleted,
            setupCompletedAt = current.setupCompletedAt ?: transformed.setupCompletedAt,
        )
        saveUnsafe(stateFile, merged)
        merged
    }

    fun markSetupCompleted(stateFile: Path) = synchronized(stateLock) {
        val current = loadUnsafe(stateFile)
        if (!current.setupCompleted || current.setupCompletedAt == null) {
            saveUnsafe(
                stateFile,
                current.copy(
                    setupCompleted = true,
                    setupCompletedAt = current.setupCompletedAt ?: Instant.now().toString(),
                ),
            )
        }
    }

    private fun loadUnsafe(stateFile: Path): CompanionStateFile {
        val canRead = !Files.isSymbolicLink(stateFile) &&
            Files.isRegularFile(stateFile, LinkOption.NOFOLLOW_LINKS)
        if (!canRead) return CompanionStateFile()

        return runCatching {
            if (Files.size(stateFile) > MAX_STATE_FILE_BYTES) {
                logger.warn("Companion manifest exceeds max size; ignoring: $stateFile")
                return CompanionStateFile()
            }
            val bytes = Files.readAllBytes(stateFile)
            val text = decodeUtf8Strict(bytes) ?: return CompanionStateFile()
            val obj = JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
                ?: return CompanionStateFile()
            parseStateObject(obj)
        }.getOrElse { err ->
            logger.warn("Failed to parse companion mods state file $stateFile; starting fresh", err)
            CompanionStateFile()
        }
    }

    private fun saveUnsafe(stateFile: Path, state: CompanionStateFile) {
        val parentReal = resolveSafeStateParent(stateFile)
        val tmp = Files.createTempFile(parentReal, ".companion-mods-", ".tmp")
        try {
            val payload = gson.toJson(state).toByteArray(StandardCharsets.UTF_8)
            Files.write(tmp, payload)
            CompanionFileOps.moveFileSafely(tmp, parentReal.resolve(stateFile.fileName))
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun resolveSafeStateParent(stateFile: Path): Path {
        val parent = stateFile.toAbsolutePath().normalize().parent
            ?: throw IOException("Companion manifest path has no parent: $stateFile")
        if (Files.isSymbolicLink(stateFile) || Files.isSymbolicLink(parent)) {
            throw IOException("Refused symlinked companion manifest or parent directory: $stateFile")
        }
        Files.createDirectories(parent)
        return parent.toRealPath()
    }

    private fun parseStateObject(root: JsonObject): CompanionStateFile {
        val schemaVersion = (root.get("schemaVersion") as? JsonPrimitive)
            ?.takeIf { it.isNumber }
            ?.asInt
            ?.takeIf { it >= 1 }
            ?: 1
        val setupCompleted = (root.get("setupCompleted") as? JsonPrimitive)
            ?.takeIf { it.isBoolean }
            ?.asBoolean
            ?: false
        val setupCompletedAt = optionalString(root.get("setupCompletedAt"))
        val managedObj = root.get("managed")?.takeIf { it.isJsonObject }?.asJsonObject
        val managed = LinkedHashMap<String, ManagedModEntry>()
        if (managedObj != null) {
            for ((key, value) in managedObj.entrySet()) {
                val entryObj = value.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val entry = parseManagedEntry(key, entryObj) ?: continue
                managed[entry.projectId] = entry
            }
        }
        return CompanionStateFile(
            schemaVersion = schemaVersion,
            setupCompleted = setupCompleted,
            setupCompletedAt = setupCompletedAt,
            managed = managed,
        )
    }

    private fun parseManagedEntry(key: String, obj: JsonObject): ManagedModEntry? {
        val projectId = optionalString(obj.get("projectId")) ?: key.trim().takeIf { it.isNotEmpty() } ?: return null
        val slug = optionalString(obj.get("slug")) ?: projectId
        val name = optionalString(obj.get("name")) ?: slug
        val fileName = optionalString(obj.get("fileName")) ?: return null
        val versionId = optionalString(obj.get("versionId")) ?: return null
        val versionNumber = optionalString(obj.get("versionNumber")) ?: return null
        val sha512 = optionalString(obj.get("sha512")) ?: ""
        val tier = optionalString(obj.get("tier")) ?: CompanionTier.UNVERIFIED.id
        val installedAt = optionalString(obj.get("installedAt")) ?: ""
        val fabricModId = optionalString(obj.get("fabricModId"))
        val requiredBy = stringSet(obj.get("requiredBy"))
        return ManagedModEntry(
            projectId = projectId,
            slug = slug,
            name = name,
            fabricModId = fabricModId,
            fileName = fileName,
            versionId = versionId,
            versionNumber = versionNumber,
            sha512 = sha512,
            tier = tier,
            requiredBy = requiredBy,
            installedAt = installedAt,
        )
    }

    private fun optionalString(elem: JsonElement?): String? {
        if (elem == null || elem.isJsonNull) return null
        return (elem as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun stringSet(elem: JsonElement?): Set<String> {
        val array: JsonArray = elem?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptySet()
        val out = LinkedHashSet<String>(array.size())
        for (item in array) {
            optionalString(item)?.let(out::add)
        }
        return out
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? = runCatching {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()
}
