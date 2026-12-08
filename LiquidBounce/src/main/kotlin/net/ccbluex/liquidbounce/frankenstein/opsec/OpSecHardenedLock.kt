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

package net.ccbluex.liquidbounce.frankenstein.opsec

import kotlinx.coroutines.launch
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.eventListenerScope
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.removeEventListenerScope
import net.ccbluex.liquidbounce.features.misc.Toggleable
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleProxy
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleOpSec
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.warning
import java.util.Locale

internal interface HardenedLockActions {
    fun onLockEngaged(ctx: ServerContextSnapshot, reason: String)
    fun onLockDisengaged()
    fun onSessionClearedWithoutRestore()
    fun notifyHardenedAcLocked(ctx: ServerContextSnapshot, summary: String)
    fun notifyModuleSuppressed(moduleName: String)
    fun onLockStateChanged()
}

private data class LockTransition(
    val engaged: Boolean,
    val disengaged: Boolean,
    val notifyHardened: Boolean,
    val stateChanged: Boolean,
    val reason: String?,
    val summary: String,
)

/**
 * Pure, zero-Minecraft state machine governing the Hardened-AC / `PROBING_JOIN` passive-only lock.
 */
internal class HardenedLockController(
    private val isOpSecEnabled: () -> Boolean,
    private val isLockSettingEnabled: () -> Boolean,
    private val actions: HardenedLockActions,
) {
    private val stateLock = Any()

    @Volatile
    var isLocked: Boolean = false
        private set

    @Volatile
    var isSessionOverridden: Boolean = false
        private set

    @Volatile
    private var activeReason: String? = null

    private var lastContext: ServerContextSnapshot = ServerContextSnapshot()
    private var lastOverrideEndpointKey: String? = null
    private var lastOverrideTransferEpoch: Long = -1L
    private var notifiedHardenedThisSession: Boolean = false
    private val notifiedModules: MutableSet<String> = HashSet()

    fun lockReason(): String? = activeReason

    fun onContextUpdated(ctx: ServerContextSnapshot) {
        evaluate(ctx)
    }

    fun setSessionOverride(enabled: Boolean) {
        val snapshotToEval = synchronized(stateLock) {
            if (isSessionOverridden == enabled) return
            isSessionOverridden = enabled
            if (enabled) {
                lastOverrideEndpointKey = lastContext.endpointKey
                lastOverrideTransferEpoch = lastContext.sessionTransferEpoch
            } else {
                lastOverrideEndpointKey = null
                lastOverrideTransferEpoch = -1L
            }
            lastContext
        }
        evaluate(snapshotToEval, forceStateChangeCallback = true)
    }

    fun onPolicySettingsChanged() {
        val ctx = synchronized(stateLock) { lastContext }
        evaluate(ctx)
    }

    fun onModuleToggledWhileLocked(moduleName: String, notify: Boolean) {
        if (!notify) return
        val shouldNotify = synchronized(stateLock) {
            isLocked && notifiedModules.add(moduleName.lowercase(Locale.ROOT))
        }
        if (shouldNotify) {
            actions.notifyModuleSuppressed(moduleName)
        }
    }

    fun resetSession(restoreSuppressed: Boolean = true) {
        var disengaged = false
        var changed = false
        synchronized(stateLock) {
            val wasLocked = isLocked
            val wasOverridden = isSessionOverridden
            isLocked = false
            isSessionOverridden = false
            lastOverrideEndpointKey = null
            lastOverrideTransferEpoch = -1L
            activeReason = null
            lastContext = ServerContextSnapshot()
            notifiedHardenedThisSession = false
            notifiedModules.clear()
            disengaged = wasLocked
            changed = wasLocked || wasOverridden
        }
        if (restoreSuppressed) {
            if (disengaged) {
                actions.onLockDisengaged()
            }
        } else {
            actions.onSessionClearedWithoutRestore()
        }
        if (changed) {
            actions.onLockStateChanged()
        }
    }

    fun isModuleBlocked(categoryName: String, moduleName: String): Boolean =
        isLocked && !PassiveAllowlist.isAllowed(categoryName, moduleName)

    private fun evaluate(ctx: ServerContextSnapshot, forceStateChangeCallback: Boolean = false) {
        val summary = LockPolicyFormat.formatAcSummary(ctx)
        val transition = updateStateLocked(
            ctx = ctx,
            summary = summary,
            forceStateChangeCallback = forceStateChangeCallback,
        )
        if (transition.engaged && transition.reason != null) {
            actions.onLockEngaged(ctx, transition.reason)
        } else if (transition.disengaged) {
            actions.onLockDisengaged()
        }
        if (transition.notifyHardened) {
            actions.notifyHardenedAcLocked(ctx, transition.summary)
        }
        if (transition.stateChanged) {
            actions.onLockStateChanged()
        }
    }

    private fun updateStateLocked(
        ctx: ServerContextSnapshot,
        summary: String,
        forceStateChangeCallback: Boolean,
    ): LockTransition = synchronized(stateLock) {
        var overrideCleared = false
        if (LockPolicyFormat.shouldResetOverride(
                overrideActive = isSessionOverridden,
                overrideEndpoint = lastOverrideEndpointKey,
                overrideEpoch = lastOverrideTransferEpoch,
                ctx = ctx,
            )
        ) {
            isSessionOverridden = false
            lastOverrideEndpointKey = null
            lastOverrideTransferEpoch = -1L
            notifiedHardenedThisSession = false
            notifiedModules.clear()
            overrideCleared = true
        }
        val shouldLock = LockPolicyFormat.shouldLock(
            ctx = ctx,
            opSecEnabled = isOpSecEnabled(),
            lockSettingEnabled = isLockSettingEnabled(),
            sessionOverridden = isSessionOverridden,
        )
        val reason = if (shouldLock) LockPolicyFormat.buildLockReason(ctx, summary) else null
        lastContext = ctx
        val wasLocked = isLocked
        isLocked = shouldLock
        activeReason = reason
        val engaged = !wasLocked && shouldLock
        val disengaged = wasLocked && !shouldLock
        if (disengaged) {
            notifiedModules.clear()
        }
        val notifyHardened = shouldLock &&
            ctx.posture == ServerPosture.HARDENED_ANTICHEAT &&
            !notifiedHardenedThisSession
        if (notifyHardened) {
            notifiedHardenedThisSession = true
        }
        LockTransition(
            engaged = engaged,
            disengaged = disengaged,
            notifyHardened = notifyHardened,
            stateChanged = forceStateChangeCallback || overrideCleared || engaged || disengaged,
            reason = reason,
            summary = summary,
        )
    }
}

private object LockPolicyFormat {
    fun shouldResetOverride(
        overrideActive: Boolean,
        overrideEndpoint: String?,
        overrideEpoch: Long,
        ctx: ServerContextSnapshot,
    ): Boolean {
        if (!overrideActive) return false
        val endpointChanged = !overrideEndpoint.isNullOrEmpty() &&
            ctx.endpointKey.isNotEmpty() &&
            ctx.endpointKey != overrideEndpoint
        val epochAdvanced = overrideEpoch >= 0L && ctx.sessionTransferEpoch > overrideEpoch
        return endpointChanged || epochAdvanced
    }

    fun shouldLock(
        ctx: ServerContextSnapshot,
        opSecEnabled: Boolean,
        lockSettingEnabled: Boolean,
        sessionOverridden: Boolean,
    ): Boolean {
        val lockablePosture = ctx.posture == ServerPosture.PROBING_JOIN ||
            ctx.posture == ServerPosture.HARDENED_ANTICHEAT
        return !ctx.isSingleplayer &&
            opSecEnabled &&
            lockSettingEnabled &&
            !sessionOverridden &&
            lockablePosture
    }

    fun buildLockReason(ctx: ServerContextSnapshot, summary: String): String =
        if (ctx.posture == ServerPosture.PROBING_JOIN) {
            "Probing join window — provisionally locked to passive S2C overlays"
        } else {
            "Hardened AC detected ($summary) — passive S2C overlays only"
        }

    fun formatAcSummary(ctx: ServerContextSnapshot): String {
        val acLabel = when {
            ctx.pingAnalysis.hasInterleavedDualStream -> "GrimAC/Vulcan"
            !ctx.detectedAntiCheat.isNullOrBlank() -> ctx.detectedAntiCheat
            ctx.pingAnalysis.hasGrimPattern -> "GrimAC"
            ctx.pingAnalysis.hasVulcanPattern -> "Vulcan"
            else -> "Transaction AC"
        }
        val rate = String.format(Locale.ROOT, "%.1f", ctx.pingAnalysis.pingsPerSecond)
        return "$acLabel, $rate pings/s"
    }
}

internal object PassiveAllowlist {
    private val ACTIVE_RENDER_BLOCKLIST = setOf(
        "freecam",
        "remoteview",
    )

    private val PASSIVE_CATEGORIES = setOf(
        "render",
        "render - wurst",
        "wurst render",
        "wurstrender",
    )

    private val PASSIVE_MODULES = setOf(
        "hud",
        "clickgui",
        "opsec",
        "enchantpredictor",
        "anticheatdetect",
        "flagcheck",
        "security",
        "antiexploit",
        "antivanish",
        "antibot",
        "antistaff",
        "textfieldprotect",
        "antireduceddebuginfo",
        "nameprotect",
        "playerdetection",
        "coordsnapper",
        "spawnernametags",
        "netheritefinder",
        "primechunkfinder",
        "serverintel",
        "oppstats",
        "opponentinspector",
        "mapa",
        "worldmap",
        "chestsearch",
    )

    fun isAllowed(categoryName: String, moduleName: String): Boolean {
        val normModule = normalizeModuleName(moduleName)
        if (normModule in ACTIVE_RENDER_BLOCKLIST) return false
        val normCategory = categoryName.trim().lowercase(Locale.ROOT)
        if (normCategory in PASSIVE_CATEGORIES) return true
        return normModule in PASSIVE_MODULES
    }

    private fun normalizeModuleName(rawName: String): String {
        val stripped = rawName.trim().lowercase(Locale.ROOT)
            .removeSuffix(" - meteor")
            .removeSuffix(" - wurst")
            .trim()
        return buildString(stripped.length) {
            for (ch in stripped) {
                if (ch.isLetterOrDigit()) {
                    append(ch)
                }
            }
        }
    }
}

private object ExternalEngineLockBridge {
    private val suppressorLock = Any()
    private val suppressedMeteor = LinkedHashSet<MeteorModuleAdapter>()
    private val suppressedWurst = LinkedHashSet<WurstHackAdapter>()

    fun pauseExternalModules(modules: List<ClientModule>) {
        for (module in modules) {
            if (PassiveAllowlist.isAllowed(module.category.tag, module.name)) continue
            when (module) {
                is MeteorModuleAdapter -> pauseMeteorAdapter(module, forceTrack = false)
                is WurstHackAdapter -> pauseWurstAdapter(module, forceTrack = false)
            }
        }
    }

    fun recordAdapterToggle(module: ClientModule, state: Boolean) {
        if (!state) {
            synchronized(suppressorLock) {
                suppressedMeteor.remove(module)
                suppressedWurst.remove(module)
            }
            return
        }
        when (module) {
            is MeteorModuleAdapter -> pauseMeteorAdapter(module, forceTrack = true)
            is WurstHackAdapter -> pauseWurstAdapter(module, forceTrack = true)
        }
    }

    fun isSuppressed(module: ClientModule): Boolean = synchronized(suppressorLock) {
        module in suppressedMeteor || module in suppressedWurst
    }

    fun clearWithoutRestore() {
        synchronized(suppressorLock) {
            suppressedMeteor.clear()
            suppressedWurst.clear()
        }
    }

    fun restoreAdapters() {
        val meteorToRestore: List<MeteorModuleAdapter>
        val wurstToRestore: List<WurstHackAdapter>
        synchronized(suppressorLock) {
            meteorToRestore = suppressedMeteor.toList()
            wurstToRestore = suppressedWurst.toList()
            suppressedMeteor.clear()
            suppressedWurst.clear()
        }
        if (!inGame) return
        meteorToRestore.forEach(::restoreMeteorAdapter)
        wurstToRestore.forEach(::restoreWurstAdapter)
    }

    private fun pauseMeteorAdapter(adapter: MeteorModuleAdapter, forceTrack: Boolean) {
        runCatching {
            val active = adapter.meteorModule.isActive
            if (forceTrack || active) {
                synchronized(suppressorLock) { suppressedMeteor.add(adapter) }
            }
            if (active) {
                adapter.meteorModule.disable()
            }
        }.onFailure { logger.warn("[OpSec] Failed pausing Meteor module {}", adapter.name, it) }
    }

    private fun pauseWurstAdapter(adapter: WurstHackAdapter, forceTrack: Boolean) {
        runCatching {
            val active = adapter.hack.isEnabled
            if (forceTrack || active) {
                synchronized(suppressorLock) { suppressedWurst.add(adapter) }
            }
            if (active) {
                adapter.hack.setEnabled(false)
            }
        }.onFailure { logger.warn("[OpSec] Failed pausing Wurst hack {}", adapter.name, it) }
    }

    private fun restoreMeteorAdapter(adapter: MeteorModuleAdapter) {
        if (!adapter.enabled) return
        runCatching {
            if (!adapter.meteorModule.isActive) {
                adapter.meteorModule.enable()
            }
        }.onFailure { logger.warn("[OpSec] Failed restoring Meteor module {}", adapter.name, it) }
    }

    private fun restoreWurstAdapter(adapter: WurstHackAdapter) {
        if (!adapter.enabled) return
        runCatching {
            if (!adapter.hack.isEnabled) {
                adapter.hack.setEnabled(true)
            }
        }.onFailure { logger.warn("[OpSec] Failed restoring Wurst hack {}", adapter.name, it) }
    }
}

private object StatefulLbLockBridge {
    private val suppressorLock = Any()
    private val suppressedLbModules = LinkedHashSet<ClientModule>()

    fun pauseEnabledLbModules(modules: List<ClientModule>) {
        if (!inGame) return
        for (module in modules) {
            if (module is MeteorModuleAdapter || module is WurstHackAdapter || !module.enabled) continue
            if (PassiveAllowlist.isAllowed(module.category.tag, module.name)) continue
            pauseSingleLbModule(module)
        }
    }

    fun recordLbToggle(module: ClientModule, state: Boolean) {
        synchronized(suppressorLock) {
            if (state) {
                suppressedLbModules.add(module)
            } else {
                suppressedLbModules.remove(module)
            }
        }
    }

    fun clearWithoutRestore() {
        synchronized(suppressorLock) {
            suppressedLbModules.clear()
        }
    }

    fun restoreLbModules() {
        val toRestore = synchronized(suppressorLock) {
            suppressedLbModules.toList().also { suppressedLbModules.clear() }
        }
        if (toRestore.isEmpty() || !inGame) return
        toRestore.forEach(::restoreSingleLbModule)
    }

    private fun pauseSingleLbModule(module: ClientModule) {
        val newlyTracked = synchronized(suppressorLock) { suppressedLbModules.add(module) }
        if (!newlyTracked) return
        runCatching { module.removeEventListenerScope() }
        runCatching { module.onDisabled() }
            .onFailure { logger.warn("[OpSec] Failed running onDisabled for {}", module.name, it) }
        updateChildLifecycle(module, enable = false)
        runCatching { ModuleProxy.syncFromLiquidBounce(module.name, false) }
    }

    private fun restoreSingleLbModule(module: ClientModule) {
        if (!module.enabled || OpSecHardenedLock.isModuleBlocked(module)) return
        runCatching { module.onEnabled() }
            .onFailure { logger.warn("[OpSec] Failed running onEnabled for {}", module.name, it) }
        updateChildLifecycle(module, enable = true)
        runCatching { module.eventListenerScope.launch { module.enabledEffect() } }
            .onFailure { logger.warn("[OpSec] Failed launching enabledEffect for {}", module.name, it) }
        runCatching { ModuleProxy.syncFromLiquidBounce(module.name, true) }
    }

    private fun updateChildLifecycle(group: ValueGroup, enable: Boolean) {
        for (value in group.inner) {
            when (value) {
                is ToggleableValueGroup -> if (value.enabled) {
                    runCatching { value.onToggled(state = enable, isParentUpdate = true) }
                }
                is ModeValueGroup<*> -> {
                    val active = value.activeMode
                    if (!enable) {
                        runCatching { active.removeEventListenerScope() }
                    }
                    runCatching { value.updateChildState(enable) }
                    updateChildLifecycle(active, enable)
                }
                is ValueGroup -> updateChildLifecycle(value, enable)
                is Toggleable -> if (value.enabled) {
                    runCatching { value.onToggled(enable) }
                }
            }
        }
    }
}

private object LockRuntimeCoordinator {
    private val lockMetadata = MessageMetadata(id = "OpSecLock", remove = true)
    private val moduleMetadata = MessageMetadata(id = "OpSecModuleSuppressed", remove = true)

    fun engageLock() {
        runOnClientThreadOrHeadless { hasClient ->
            runCatching { GoalTaskManager.cancel("Locked by OpSec: Hardened AC detected — passive overlays only") }
            runCatching { GoalTaskManager.cancelExternalBuild("Locked by OpSec: Hardened AC detected") }
            runCatching { SurvivalSupervisor.releaseAll() }
            runCatching { TungstenEngine.cancel("OpSec Hardened-AC Lock") }
            if (!hasClient) return@runOnClientThreadOrHeadless
            runCatching { BaritoneService.queue.stop() }
            runCatching {
                if (BaritoneService.status.isActive || TungstenEngine.hasActiveTask) {
                    BaritoneService.stop("opsec")
                }
            }
            runCatching { BoatPilot.stop() }
            runCatching {
                if (ElytraPilot.active) {
                    ElytraPilot.requestLand("stopped")
                }
            }
            val allModules = runCatching { ModuleManager.toList() }.getOrDefault(emptyList())
            ExternalEngineLockBridge.pauseExternalModules(allModules)
            StatefulLbLockBridge.pauseEnabledLbModules(allModules)
        }
    }

    fun disengageLock() {
        runOnClientThreadIfPresent {
            ExternalEngineLockBridge.restoreAdapters()
            StatefulLbLockBridge.restoreLbModules()
        }
    }

    fun clearSuppressedWithoutRestore() {
        ExternalEngineLockBridge.clearWithoutRestore()
        StatefulLbLockBridge.clearWithoutRestore()
    }

    fun notifyHardenedLocked(summary: String) {
        val message = "Hardened AC detected ($summary) — Client locked to passive S2C overlays. " +
            "Run .mb opsec override on to unlock."
        runOnClientThreadIfPresent {
            runCatching { chat(warning(message), metadata = lockMetadata) }
            runCatching {
                notification("OpSec Hardened Lock", "Passive overlays only ($summary)", NotificationEvent.Severity.INFO)
            }
        }
    }

    fun notifySuppressedModule(moduleName: String) {
        val message = "$moduleName suppressed by OpSec Hardened AC lock — run .mb opsec override on to unlock"
        runOnClientThreadIfPresent {
            runCatching { chat(warning(message), metadata = moduleMetadata) }
            runCatching {
                notification("OpSec Lock", "$moduleName suppressed", NotificationEvent.Severity.INFO)
            }
        }
    }

    private fun runOnClientThreadIfPresent(action: () -> Unit) {
        val client = NullableBypass.mc() ?: return
        if (client.isSameThread) {
            action()
        } else {
            client.execute(action)
        }
    }

    private fun runOnClientThreadOrHeadless(action: (hasClient: Boolean) -> Unit) {
        val client = NullableBypass.mc()
        when {
            client == null -> action(false)
            client.isSameThread -> action(true)
            else -> client.execute { action(true) }
        }
    }
}

private object LiveHardenedLockActions : HardenedLockActions {
    override fun onLockEngaged(ctx: ServerContextSnapshot, reason: String) {
        logger.info("[OpSec] Engaging passive-only lock: {}", reason)
        LockRuntimeCoordinator.engageLock()
    }

    override fun onLockDisengaged() {
        logger.info("[OpSec] Disengaging passive-only lock")
        LockRuntimeCoordinator.disengageLock()
    }

    override fun onSessionClearedWithoutRestore() {
        logger.info("[OpSec] Clearing suppressed lock state on disconnect without restoring")
        LockRuntimeCoordinator.clearSuppressedWithoutRestore()
    }

    override fun notifyHardenedAcLocked(ctx: ServerContextSnapshot, summary: String) {
        LockRuntimeCoordinator.notifyHardenedLocked(summary)
    }

    override fun notifyModuleSuppressed(moduleName: String) {
        LockRuntimeCoordinator.notifySuppressedModule(moduleName)
    }

    override fun onLockStateChanged() {
        runCatching {
            ServerObserver.serverContext = ServerObserver.serverContext.copy(
                hardenedLockActive = OpSecHardenedLock.isLocked,
                hardenedLockOverridden = OpSecHardenedLock.isSessionOverridden,
            )
        }
        runCatching { EventManager.callEvent(RefreshArrayListEvent) }
    }
}

/**
 * Non-destructive Hardened Anti-Cheat passive-only execution lock across LiquidBounce, Meteor,
 * Wurst, Baritone, Tungsten, SurvivalSupervisor, GoalTaskManager, and MCP active tools.
 *
 * Uses a private [EventBus] carrier so [OpSecHardenedLock] stays outside the public `@AddonApi`
 * [EventListener] ABI surface.
 */
object OpSecHardenedLock {

    private object EventBus : EventListener

    private val controller = HardenedLockController(
        isOpSecEnabled = { runCatching { ModuleOpSec.enabled }.getOrDefault(true) },
        isLockSettingEnabled = { runCatching { ModuleOpSec.lockOnHardenedAc }.getOrDefault(true) },
        actions = LiveHardenedLockActions,
    )

    @Suppress("unused")
    private val disconnectHandler = EventBus.handler<DisconnectEvent> {
        resetSession(restoreSuppressed = false)
        runCatching { OpSecCounters.resetSession() }
    }

    val isLocked: Boolean
        get() = controller.isLocked

    val isSessionOverridden: Boolean
        get() = controller.isSessionOverridden

    fun isModuleBlocked(module: ClientModule): Boolean =
        controller.isModuleBlocked(module.category.tag, module.name)

    fun isPassiveAllowlisted(categoryName: String, moduleName: String): Boolean =
        PassiveAllowlist.isAllowed(categoryName, moduleName)

    fun setSessionOverride(enabled: Boolean) {
        controller.setSessionOverride(enabled)
    }

    fun lockReason(): String? = controller.lockReason()

    fun onContextUpdated(ctx: ServerContextSnapshot) {
        controller.onContextUpdated(ctx)
    }

    fun resetSession(restoreSuppressed: Boolean = true) {
        controller.resetSession(restoreSuppressed)
    }

    internal fun isExternalAdapterSuppressed(module: ClientModule): Boolean =
        ExternalEngineLockBridge.isSuppressed(module)

    internal fun onPolicySettingsChanged() {
        controller.onPolicySettingsChanged()
    }

    internal fun onModuleToggled(module: ClientModule, state: Boolean, notify: Boolean) {
        if (module is MeteorModuleAdapter || module is WurstHackAdapter) {
            ExternalEngineLockBridge.recordAdapterToggle(module, state)
        } else {
            StatefulLbLockBridge.recordLbToggle(module, state)
        }
        if (state) {
            controller.onModuleToggledWhileLocked(module.name, notify)
        }
    }

    internal fun ensureRegistered() {
        EventBus.running
    }
}
