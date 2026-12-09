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

package net.ccbluex.liquidbounce.frankenstein.scripts

import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchService
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private object LiveScriptHost : ScriptHost {

    private val scriptLogger = LoggerFactory.getLogger("MeteorBounceScripts")

    override fun registerModule(module: ClientModule) {
        ModuleManager.addModule(module)
        module.walkKeyPath()
    }

    override fun unregisterModule(module: ClientModule) {
        if (ModuleManager.any { it === module }) {
            ModuleManager.removeModule(module)
        } else {
            module.unregister()
        }
    }

    override fun findModule(name: String): ClientModule? = ModuleManager[name]

    override fun isHardenedLockActive(): Boolean = OpSecHardenedLock.isLocked

    override fun isModuleBlockedByHardenedLock(module: ClientModule): Boolean =
        OpSecHardenedLock.isModuleBlocked(module)

    override fun chat(scriptName: String, message: String) {
        val formatted = "[Script:$scriptName] $message"
        if (NullableBypass.mc() == null) {
            scriptLogger.info("(Chat) {}", formatted)
            return
        }
        runOnMainThread {
            runCatching { chat(formatted) }
        }
    }

    override fun notify(title: String, message: String) {
        runCatching {
            notification(title, message, NotificationEvent.Severity.INFO)
        }
    }

    override fun playerSnapshot(): Map<String, Any?>? {
        val client = NullableBypass.mc() ?: return null
        val player = client.player ?: return null
        val dimension = client.level?.dimension()?.identifier()?.toString()
        return linkedMapOf(
            "x" to player.x,
            "y" to player.y,
            "z" to player.z,
            "health" to player.health.toDouble(),
            "food" to player.foodData.foodLevel,
            "yaw" to player.yRot.toDouble(),
            "pitch" to player.xRot.toDouble(),
            "onGround" to player.onGround(),
            "dimension" to dimension,
        )
    }

    override fun serverSnapshot(): Map<String, Any?> {
        val ctx = ServerObserver.serverContext
        return linkedMapOf(
            "software" to ctx.inferredSoftware.displayName,
            "protocol" to ctx.protocol.activeVersionName,
            "isBedrock" to ctx.protocol.isBedrock,
            "posture" to ctx.posture.name,
            "hardenedLockActive" to (OpSecHardenedLock.isLocked || ctx.hardenedLockActive),
        )
    }

    override fun runOnMainThread(action: () -> Unit) {
        val client = NullableBypass.mc()
        when {
            client == null || client.isSameThread -> action()
            else -> client.execute(action)
        }
    }

    override fun onModulesChanged() {
        runCatching { EventManager.callEvent(RefreshArrayListEvent) }
    }
}

/**
 * Self-contained hot-reloadable Rhino JS script runtime engine.
 * Can be instantiated directly with a temporary directory and custom [ScriptHost] in unit tests.
 */
@Suppress("TooManyFunctions")
class ScriptRuntimeEngine(
    val scriptsDir: Path,
    private val host: ScriptHost,
    private val sandbox: ScriptSandbox = ScriptSandbox(),
) {
    private val engineLock = Any()
    private val instances = LinkedHashMap<String, ScriptInstance>()
    private val suppressedWatchFiles = ConcurrentHashMap<String, Long>()
    private val watcherRunning = AtomicBoolean(false)

    @Volatile
    private var watchService: WatchService? = null

    @Volatile
    private var watcherThread: Thread? = null

    fun init(enableWatcher: Boolean = true): ScriptManagerSnapshot {
        ensureDirectoryAndTemplate()
        val snap = reloadAll()
        if (enableWatcher) {
            startWatcher()
        }
        return snap.copy(watchActive = isWatchActive())
    }

    fun isWatchActive(): Boolean = watcherRunning.get() && watcherThread?.isAlive == true

    fun reloadAll(): ScriptManagerSnapshot = synchronized(engineLock) {
        ensureDirectoryExists()
        for (instance in instances.values) {
            instance.unload()
        }
        instances.clear()

        for (file in discoverScriptFiles()) {
            val fileName = file.fileName.toString()
            val instance = createAndLoadInstance(fileName, file)
            instances[fileName] = instance
        }
        buildSnapshotLocked()
    }

    fun reloadScript(
        fileNameOrName: String,
        skipIfUnchanged: Boolean = false,
    ): ScriptManagerSnapshot = synchronized(engineLock) {
        ensureDirectoryExists()
        val existingKey = findExistingKeyLocked(fileNameOrName)
        val existing = existingKey?.let { instances[it] }
        val resolvedFile = resolveExistingFileOnDisk(fileNameOrName)

        if (skipIfUnchanged && isUnchangedLoadedScript(existing, resolvedFile)) {
            return@synchronized buildSnapshotLocked()
        }

        if (existingKey != null) {
            instances.remove(existingKey)?.unload()
        }

        if (resolvedFile != null) {
            val actualFileName = resolvedFile.fileName.toString()
            instances.remove(actualFileName)?.unload()
            instances[actualFileName] = createAndLoadInstance(actualFileName, resolvedFile)
        }
        buildSnapshotLocked()
    }

    private fun isUnchangedLoadedScript(existing: ScriptInstance?, resolvedFile: Path?): Boolean {
        if (existing == null || resolvedFile == null) return false
        if (existing.state != ScriptState.LOADED || existing.fileName != resolvedFile.fileName.toString()) return false
        val diskHash = ScriptInstance.computeFileSha256(resolvedFile)
        return diskHash != null && diskHash == existing.contentSha256
    }

    fun setScriptEnabled(name: String, enabled: Boolean): ScriptManagerSnapshot = synchronized(engineLock) {
        ensureDirectoryExists()
        val key = findExistingKeyLocked(name)
            ?: throw IllegalArgumentException("Unknown script '$name'")
        val current = instances[key]
            ?: throw IllegalArgumentException("Unknown script '$name'")
        val logicalName = current.name
        val targetFileName = if (enabled) "$logicalName.js" else "$logicalName.js.disabled"
        val targetPath = scriptsDir.resolve(targetFileName)

        if (targetFileName != current.fileName && Files.exists(targetPath)) {
            throw IllegalArgumentException(
                "Cannot toggle '${current.fileName}': '$targetFileName' already exists",
            )
        }

        if (current.fileName != targetFileName) {
            markWatchSuppressed(current.fileName)
            markWatchSuppressed(targetFileName)
            if (Files.exists(current.path)) {
                Files.move(current.path, targetPath)
            }
        }

        current.unload()
        instances.remove(key)

        if (Files.exists(targetPath)) {
            instances[targetFileName] = createAndLoadInstance(targetFileName, targetPath)
        }
        buildSnapshotLocked()
    }

    fun createStarterScript(name: String = DEFAULT_STARTER_SCRIPT_NAME): ScriptManagerSnapshot =
        synchronized(engineLock) {
            ensureDirectoryExists()
            val stem = validateStarterScriptStem(name)
            val targetFileName = pickAvailableStarterName(stem)
            val normalizedDir = scriptsDir.toAbsolutePath().normalize()
            val targetPath = normalizedDir.resolve(targetFileName).normalize()
            if (targetPath.parent != normalizedDir) {
                throw IllegalArgumentException("Invalid starter script path '$name'")
            }
            markWatchSuppressed(targetFileName)
            val logical = ScriptInstance.logicalNameFor(targetFileName)
            val moduleBaseName = logical
                .splitToSequence(NON_ALNUM_REGEX)
                .filter(String::isNotEmpty)
                .joinToString("") { part ->
                    part.replaceFirstChar { it.titlecase(Locale.ROOT) }
                }
                .ifEmpty { "HelloScript" }
            val cmdBaseName = logical
                .lowercase(Locale.ROOT)
                .replace(NON_LOWER_ALNUM_REGEX, "")
                .ifEmpty { "hello" }
            val content = buildStarterScriptContent(moduleBaseName, cmdBaseName)
            Files.writeString(targetPath, content, StandardCharsets.UTF_8)
            instances.remove(targetFileName)?.unload()
            instances[targetFileName] = createAndLoadInstance(targetFileName, targetPath)
            buildSnapshotLocked()
        }

    fun executeScriptCommand(cmdName: String, args: List<String> = emptyList()): ScriptCommandResult =
        synchronized(engineLock) {
            for (instance in instances.values) {
                val result = instance.executeCommand(cmdName, args)
                if (result != null) return@synchronized result
            }
            ScriptCommandResult(
                found = false,
                success = false,
                message = "Unknown script command '$cmdName'",
            )
        }

    fun registeredCommands(): List<Pair<String, String>> = synchronized(engineLock) {
        instances.values.flatMap { it.listCommands() }
    }

    fun snapshot(): ScriptManagerSnapshot = synchronized(engineLock) {
        buildSnapshotLocked()
    }

    fun shutdown() {
        stopWatcher()
        synchronized(engineLock) {
            for (instance in instances.values) {
                instance.unload()
            }
            instances.clear()
        }
    }

    private fun ensureDirectoryExists() {
        if (!Files.exists(scriptsDir)) {
            Files.createDirectories(scriptsDir)
        }
    }

    private fun ensureDirectoryAndTemplate() {
        ensureDirectoryExists()
        if (discoverScriptFiles().isEmpty()) {
            val examplePath = scriptsDir.resolve(EXAMPLE_TEMPLATE_FILE)
            if (!Files.exists(examplePath)) {
                markWatchSuppressed(EXAMPLE_TEMPLATE_FILE)
                Files.writeString(examplePath, EXAMPLE_TEMPLATE_CONTENT, StandardCharsets.UTF_8)
            }
        }
    }

    private fun discoverScriptFiles(): List<Path> {
        if (!Files.isDirectory(scriptsDir)) return emptyList()
        return Files.list(scriptsDir).use { stream ->
            stream
                .filter { Files.isRegularFile(it) }
                .filter { ScriptInstance.isScriptFileName(it.fileName.toString()) }
                .sorted(Comparator.comparing { it.fileName.toString().lowercase(Locale.ROOT) })
                .toList()
        }
    }

    private fun createAndLoadInstance(fileName: String, file: Path): ScriptInstance {
        val logicalName = ScriptInstance.logicalNameFor(fileName)
        val instance = ScriptInstance(
            name = logicalName,
            fileName = fileName,
            path = file,
            sandbox = sandbox,
            host = host,
        )
        instance.load()
        return instance
    }

    private fun findExistingKeyLocked(query: String): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed in instances) return trimmed
        return instances.entries.firstOrNull { (fileName, _) ->
            fileName.equals(trimmed, ignoreCase = true)
        }?.key ?: instances.entries.firstOrNull { (_, instance) ->
            instance.name.equals(trimmed, ignoreCase = true)
        }?.key
    }

    private fun resolveExistingFileOnDisk(fileNameOrName: String): Path? {
        val sanitized = sanitizeBaseName(fileNameOrName)
        if (sanitized.isEmpty()) return null
        val normalizedDir = scriptsDir.toAbsolutePath().normalize()
        val candidates = if (ScriptInstance.isScriptFileName(sanitized)) {
            listOf(sanitized)
        } else {
            listOf("$sanitized.js", "$sanitized.js.disabled")
        }
        return candidates
            .asSequence()
            .map { normalizedDir.resolve(it).normalize() }
            .filter { it.parent == normalizedDir }
            .firstOrNull { Files.isRegularFile(it) }
    }

    @Suppress("ThrowsCount")
    private fun validateStarterScriptStem(requestedName: String): String {
        val hasForbiddenChars = requestedName.indexOf('/') >= 0 ||
            requestedName.indexOf('\\') >= 0 ||
            requestedName.contains("..") ||
            requestedName.indexOf(':') >= 0 ||
            requestedName.indexOf('\u0000') >= 0
        if (hasForbiddenChars) {
            throw IllegalArgumentException(
                "Invalid script name '$requestedName': path separators, '..', ':', and NUL are not allowed",
            )
        }
        val trimmed = requestedName.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Script name must not be blank")
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val stem = when {
            lower.endsWith(".js.disabled") -> trimmed.dropLast(".js.disabled".length)
            lower.endsWith(".js") -> trimmed.dropLast(".js".length)
            else -> trimmed
        }
        if (!VALID_SCRIPT_STEM_REGEX.matches(stem)) {
            throw IllegalArgumentException(
                "Invalid script name '$requestedName': name must match ${VALID_SCRIPT_STEM_REGEX.pattern}",
            )
        }
        return stem
    }

    private fun pickAvailableStarterName(stem: String): String {
        val baseJs = "$stem.js"
        if (!Files.exists(scriptsDir.resolve(baseJs))) return baseJs
        for (index in 2..MAX_STARTER_SUFFIX) {
            val candidate = "${stem}_$index.js"
            if (!Files.exists(scriptsDir.resolve(candidate))) return candidate
        }
        return "${stem}_${System.currentTimeMillis()}.js"
    }

    private fun sanitizeBaseName(raw: String): String = raw
        .replace('\\', '/')
        .substringAfterLast('/')
        .replace("..", "")
        .trim()

    private fun markWatchSuppressed(fileName: String) {
        suppressedWatchFiles[fileName.lowercase(Locale.ROOT)] = System.currentTimeMillis() + SELF_WRITE_SUPPRESS_MS
    }

    private fun isWatchSuppressed(fileName: String, nowMs: Long): Boolean {
        val key = fileName.lowercase(Locale.ROOT)
        val expiry = suppressedWatchFiles[key] ?: return false
        if (nowMs <= expiry) return true
        suppressedWatchFiles.remove(key, expiry)
        return false
    }

    private fun startWatcher() {
        if (!watcherRunning.compareAndSet(false, true)) return
        val ws = try {
            FileSystems.getDefault().newWatchService().also { service ->
                scriptsDir.register(
                    service,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE,
                )
            }
        } catch (ex: Exception) {
            watcherRunning.set(false)
            logger.warn("[Scripts] Failed to start WatchService on {}", scriptsDir, ex)
            return
        }
        watchService = ws
        val thread = Thread({ runWatchLoop(ws) }, "MeteorBounce-ScriptWatcher").apply {
            isDaemon = true
        }
        watcherThread = thread
        thread.start()
    }

    private fun stopWatcher() {
        watcherRunning.set(false)
        runCatching { watchService?.close() }
        watchService = null
        val thread = watcherThread
        watcherThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            thread.interrupt()
            runCatching { thread.join(WATCHER_STOP_TIMEOUT_MS) }
        }
    }

    private fun runWatchLoop(service: WatchService) {
        val pendingFiles = LinkedHashSet<String>()
        var lastEventAtMs = 0L
        while (watcherRunning.get()) {
            val key = try {
                service.poll(WATCH_POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } catch (_: ClosedWatchServiceException) {
                break
            }
            val nowMs = System.currentTimeMillis()
            if (key != null) {
                collectWatchEvents(key, pendingFiles, nowMs)?.let { lastEventAtMs = it }
                if (!key.reset()) break
            }
            if (pendingFiles.isNotEmpty() && nowMs - lastEventAtMs >= WATCH_DEBOUNCE_MS) {
                val batch = pendingFiles.toList()
                pendingFiles.clear()
                dispatchHotReloadBatch(batch)
            }
        }
    }

    private fun collectWatchEvents(
        key: java.nio.file.WatchKey,
        pendingFiles: MutableSet<String>,
        nowMs: Long,
    ): Long? {
        var updatedTimestamp: Long? = null
        for (event in key.pollEvents()) {
            val targetName = when {
                event.kind() === StandardWatchEventKinds.OVERFLOW -> OVERFLOW_SENTINEL
                else -> (event.context() as? Path)?.fileName?.toString()
                    ?.takeIf { ScriptInstance.isScriptFileName(it) && !isWatchSuppressed(it, nowMs) }
            }
            if (targetName != null) {
                pendingFiles.add(targetName)
                updatedTimestamp = nowMs
            }
        }
        return updatedTimestamp
    }

    private fun dispatchHotReloadBatch(batch: List<String>) {
        host.runOnMainThread {
            if (!watcherRunning.get()) return@runOnMainThread
            runCatching {
                if (OVERFLOW_SENTINEL in batch) {
                    reloadAll()
                } else {
                    for (fileName in batch) {
                        reloadScript(fileName, skipIfUnchanged = true)
                    }
                }
            }.onFailure { ex ->
                logger.warn("[Scripts] Hot-reload batch failed: {}", ex.message, ex)
            }
        }
    }

    private fun buildSnapshotLocked(): ScriptManagerSnapshot {
        val ordered = instances.values
            .asSequence()
            .sortedBy { it.fileName.lowercase(Locale.ROOT) }
            .map { it.toInfo() }
            .toList()
        return ScriptManagerSnapshot(
            scriptsDir = scriptsDir.toAbsolutePath().toString(),
            watchActive = isWatchActive(),
            scripts = ordered,
        )
    }

    companion object {
        const val DEFAULT_STARTER_SCRIPT_NAME = "hello_meteorbounce.js"
        private const val EXAMPLE_TEMPLATE_FILE = "_example.js.disabled"
        private const val WATCH_POLL_INTERVAL_MS = 50L
        private const val WATCH_DEBOUNCE_MS = 250L
        private const val SELF_WRITE_SUPPRESS_MS = 400L
        private const val WATCHER_STOP_TIMEOUT_MS = 500L
        private const val MAX_STARTER_SUFFIX = 99
        private const val OVERFLOW_SENTINEL = "*"
        private val NON_ALNUM_REGEX = Regex("[^A-Za-z0-9]+")
        private val NON_LOWER_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val VALID_SCRIPT_STEM_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

        private val logger = LoggerFactory.getLogger("MeteorBounceScripts")

        private val EXAMPLE_TEMPLATE_CONTENT = """
            // MeteorBounce Rhino JS Script Template (disabled by default).
            // Rename to `_example.js` or enable via `.mb scripts enable _example` / ClickGUI.
            const mod = script.registerModule({
                name: "AutoGreeter",
                category: "Misc",
                description: "Example hot-reloadable MeteorBounce JS module",
                settings: {
                    delayTicks: { type: "int", default: 20, min: 1, max: 200 },
                    prefix: { type: "text", default: "[MB]" },
                    mode: { type: "choice", default: "Chat", choices: ["Chat", "Log"] },
                    enabledNotice: { type: "boolean", default: true }
                }
            });

            let ticks = 0;

            mod.on("enable", () => {
                ticks = 0;
                if (mod.get("enabledNotice")) {
                    client.chat(mod.get("prefix") + " AutoGreeter enabled!");
                }
            });

            mod.on("tick", () => {
                ticks += 1;
                if (ticks >= mod.get("delayTicks")) {
                    ticks = 0;
                    const p = client.player();
                    if (p && mod.get("mode") === "Log") {
                        client.log("Player Y=" + Math.round(p.y));
                    }
                }
            });

            mod.on("disable", () => {
                client.log("AutoGreeter disabled");
            });

            script.registerCommand({
                name: "hello",
                description: "Greets from Rhino JS",
                exec: (args) => {
                    const target = args.length > 0 ? args[0] : "world";
                    client.chat("Hello " + target + " from MeteorBounce JS!");
                }
            });
        """.trimIndent() + "\n"

        private fun buildStarterScriptContent(moduleName: String, commandName: String): String = """
            // MeteorBounce Hot-Reloadable Starter Script
            // Edit & save this file while Minecraft is running to hot-reload automatically.
            const mod = script.registerModule({
                name: "$moduleName",
                category: "Misc",
                description: "Starter hot-reloadable MeteorBounce JS module",
                settings: {
                    prefix: { type: "text", default: "[MB-JS]" },
                    intervalTicks: { type: "int", default: 40, min: 1, max: 400 },
                    announce: { type: "boolean", default: true }
                }
            });

            let tickCounter = 0;

            mod.on("enable", () => {
                tickCounter = 0;
                if (mod.get("announce")) {
                    const srv = client.server();
                    client.chat(mod.get("prefix") + " Enabled on " + srv.software + " (" + srv.protocol + ")");
                }
            });

            mod.on("tick", () => {
                tickCounter += 1;
                if (tickCounter >= mod.get("intervalTicks")) {
                    tickCounter = 0;
                }
            });

            mod.on("disable", () => {
                client.log("$moduleName disabled");
            });

            script.registerCommand({
                name: "$commandName",
                description: "Run starter JS command",
                exec: (args) => {
                    const who = args.length > 0 ? args[0] : "MeteorBounce";
                    client.chat(mod.get("prefix") + " Hello, " + who + "!");
                }
            });
        """.trimIndent() + "\n"
    }
}

/**
 * Global singleton manager wired into client startup/shutdown, `.mb scripts`, and REST `/scripts`.
 *
 * Intentionally does NOT implement `EventListener` so it remains outside the `@AddonApi` binary
 * surface.
 */
@Suppress("TooManyFunctions")
object ScriptManager {

    private val lifecycleLock = Any()

    @Volatile
    private var engine: ScriptRuntimeEngine? = null

    fun isInitialized(): Boolean = engine != null

    fun init(customScriptsDir: Path? = null, enableWatcher: Boolean = true): ScriptManagerSnapshot =
        synchronized(lifecycleLock) {
            engine?.shutdown()
            engine = null
            val dir = customScriptsDir ?: defaultScriptsDir()
            val runtime = ScriptRuntimeEngine(scriptsDir = dir, host = LiveScriptHost)
            val snapshot = runtime.init(enableWatcher = enableWatcher)
            engine = runtime
            snapshot
        }

    fun shutdown() = synchronized(lifecycleLock) {
        engine?.shutdown()
        engine = null
    }

    fun reloadAll(): ScriptManagerSnapshot = requireOrInitEngine().reloadAll()

    fun reloadScript(fileName: String): ScriptManagerSnapshot = requireOrInitEngine().reloadScript(fileName)

    fun setScriptEnabled(name: String, enabled: Boolean): ScriptManagerSnapshot =
        requireOrInitEngine().setScriptEnabled(name, enabled)

    fun createStarterScript(
        name: String = ScriptRuntimeEngine.DEFAULT_STARTER_SCRIPT_NAME,
    ): ScriptManagerSnapshot = requireOrInitEngine().createStarterScript(name)

    fun executeScriptCommand(cmdName: String, args: List<String> = emptyList()): ScriptCommandResult =
        requireOrInitEngine().executeScriptCommand(cmdName, args)

    fun registeredCommandNames(): List<String> =
        engine?.registeredCommands()?.map { it.first }.orEmpty()

    fun registeredCommands(): List<Pair<String, String>> =
        engine?.registeredCommands().orEmpty()

    fun snapshot(): ScriptManagerSnapshot =
        engine?.snapshot() ?: ScriptManagerSnapshot(
            scriptsDir = defaultScriptsDir().toAbsolutePath().toString(),
            watchActive = false,
            scripts = emptyList(),
        )

    private fun requireOrInitEngine(): ScriptRuntimeEngine = synchronized(lifecycleLock) {
        engine ?: run {
            val runtime = ScriptRuntimeEngine(scriptsDir = defaultScriptsDir(), host = LiveScriptHost)
            runtime.init(enableWatcher = true)
            engine = runtime
            runtime
        }
    }

    private fun defaultScriptsDir(): Path = ConfigSystem.rootFolder.toPath().resolve("scripts")
}
