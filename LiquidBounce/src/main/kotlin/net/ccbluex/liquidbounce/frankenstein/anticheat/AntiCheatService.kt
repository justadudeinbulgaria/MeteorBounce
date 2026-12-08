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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import com.google.gson.TypeAdapter
import com.google.gson.annotations.JsonAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.AntiCheatStatusEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.ValueChangedEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleFlagCheck
import net.ccbluex.liquidbounce.frankenstein.smart.automation.FlaggableModules
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Relative
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

data class AntiCheatEvidenceDto(
    val source: String,
    val summary: String,
    val suggestedProfile: String,
    val weight: Int,
)

data class HygieneTogglesDto(
    val dedupSlot: Boolean,
    val rotationSanitizer: Boolean,
    val actionOrderGuard: Boolean,
    val setbackSettle: Boolean,
    val timerBudgetGuard: Boolean,
)

data class HygieneStatsDto(
    val dedupedSlots: Long,
    val sanitizedRotations: Long,
    val dedupedStatePackets: Long,
    val fixedSwingOrders: Long,
    val settleTriggers: Long,
    val timerClamps: Long,
    val totalSanitized: Long,
)

data class AdaptationRecordDto(
    val module: String,
    val setting: String,
    val originalValue: String,
    val appliedValue: String,
    val userPinned: Boolean,
)

data class PausedModuleDto(
    val module: String,
    val pausedAtMs: Long,
    val resumeAtMs: Long?,
    val reason: String,
)

data class WatchdogEventDto(
    val timestampMs: Long,
    val stage: String,
    val culpritModule: String?,
    val detail: String,
)

/**
 * Exact wire DTO matching `src-theme/src/integration/anticheat.ts#AntiCheatStatusPayload`.
 *
 * Uses [AntiCheatStatusDtoTypeAdapter] so nullable fields (`serverBrand`, `resumeAtMs`,
 * `culpritModule`) always emit explicit JSON `null` across REST, WebSocket, and MCP responses.
 */
@Suppress("LongParameterList")
@JsonAdapter(AntiCheatStatusDtoTypeAdapter::class)
data class AntiCheatStatusDto(
    val adaptEnabled: Boolean,
    val detectedProfile: String,
    val detectedProfileId: String,
    val activeProfile: String,
    val activeProfileId: String,
    val manualProfileId: String,
    val confidence: Int,
    val strictness: String,
    val strictnessLabel: String,
    val serverBrand: String?,
    val pingCount: Int,
    val pingRateHz: Double,
    val evidence: List<AntiCheatEvidenceDto>,
    val hygiene: HygieneTogglesDto,
    val hygieneStats: HygieneStatsDto,
    val activeAdaptations: List<AdaptationRecordDto>,
    val flagsTotal: Int,
    val flagRatePerMinute: Float,
    val ignoredTeleports: Int,
    val watchdogEnabled: Boolean,
    val autoResumeCooldownSec: Int,
    val exemptModules: List<String>,
    val pausedModules: List<PausedModuleDto>,
    val recentEvents: List<WatchdogEventDto>,
    val updatedAtMs: Long,
)

data class HygienePatch(
    val dedupSlot: Boolean? = null,
    val rotationSanitizer: Boolean? = null,
    val actionOrderGuard: Boolean? = null,
    val setbackSettle: Boolean? = null,
    val timerBudgetGuard: Boolean? = null,
)

data class PositionPacketOutcome(
    val isRealSetback: Boolean,
    val ignoreReason: TeleportIgnoreReason? = null,
    val deltaPos: Vec3 = Vec3.ZERO,
    val deltaYaw: Float = 0f,
    val deltaPitch: Float = 0f,
    val forcedRotation: Boolean = false,
    val decision: WatchdogDecision? = null,
    val stepDownSummary: String? = null,
)

internal data class AntiCheatHudSummary(
    val detectedProfile: AntiCheatProfile,
    val activeProfile: AntiCheatProfile,
    val manualProfile: AntiCheatProfile,
    val confidence: Int,
    val adaptEnabled: Boolean,
    val strictness: AdaptStrictness,
    val flagsTotal: Int,
    val flagRatePerMinute: Float,
    val totalSanitized: Long,
    val watchdogEnabled: Boolean,
    val firstPausedModule: String?,
)

/**
 * Custom Gson [TypeAdapter] guaranteeing exact field names, finite floating-point numbers,
 * and explicit JSON `null` serialization for nullable properties required by `anticheat.ts`.
 */
internal class AntiCheatStatusDtoTypeAdapter : TypeAdapter<AntiCheatStatusDto>() {

    override fun write(out: JsonWriter, value: AntiCheatStatusDto?) {
        if (value == null) {
            out.nullValue()
            return
        }
        val prevSerializeNulls = out.serializeNulls
        out.serializeNulls = true
        try {
            out.beginObject()
            writeProfileFields(out, value)
            writeEvidenceArray(out, value.evidence)
            writeHygieneObjects(out, value.hygiene, value.hygieneStats)
            writeAdaptationsArray(out, value.activeAdaptations)
            writeWatchdogFields(out, value)
            out.name("updatedAtMs").value(value.updatedAtMs)
            out.endObject()
        } finally {
            out.serializeNulls = prevSerializeNulls
        }
    }

    override fun read(reader: JsonReader): AntiCheatStatusDto {
        throw UnsupportedOperationException("AntiCheatStatusDto deserialization is not supported")
    }

    private fun writeProfileFields(out: JsonWriter, dto: AntiCheatStatusDto) {
        out.name("adaptEnabled").value(dto.adaptEnabled)
        out.name("detectedProfile").value(dto.detectedProfile)
        out.name("detectedProfileId").value(dto.detectedProfileId)
        out.name("activeProfile").value(dto.activeProfile)
        out.name("activeProfileId").value(dto.activeProfileId)
        out.name("manualProfileId").value(dto.manualProfileId)
        out.name("confidence").value(dto.confidence)
        out.name("strictness").value(dto.strictness)
        out.name("strictnessLabel").value(dto.strictnessLabel)
        writeNullableString(out, "serverBrand", dto.serverBrand)
        out.name("pingCount").value(dto.pingCount)
        out.name("pingRateHz").value(if (dto.pingRateHz.isFinite()) dto.pingRateHz else 0.0)
    }

    private fun writeEvidenceArray(out: JsonWriter, items: List<AntiCheatEvidenceDto>) {
        out.name("evidence").beginArray()
        for (item in items) {
            out.beginObject()
            out.name("source").value(item.source)
            out.name("summary").value(item.summary)
            out.name("suggestedProfile").value(item.suggestedProfile)
            out.name("weight").value(item.weight)
            out.endObject()
        }
        out.endArray()
    }

    private fun writeHygieneObjects(out: JsonWriter, hygiene: HygieneTogglesDto, stats: HygieneStatsDto) {
        out.name("hygiene").beginObject()
        out.name("dedupSlot").value(hygiene.dedupSlot)
        out.name("rotationSanitizer").value(hygiene.rotationSanitizer)
        out.name("actionOrderGuard").value(hygiene.actionOrderGuard)
        out.name("setbackSettle").value(hygiene.setbackSettle)
        out.name("timerBudgetGuard").value(hygiene.timerBudgetGuard)
        out.endObject()

        out.name("hygieneStats").beginObject()
        out.name("dedupedSlots").value(stats.dedupedSlots)
        out.name("sanitizedRotations").value(stats.sanitizedRotations)
        out.name("dedupedStatePackets").value(stats.dedupedStatePackets)
        out.name("fixedSwingOrders").value(stats.fixedSwingOrders)
        out.name("settleTriggers").value(stats.settleTriggers)
        out.name("timerClamps").value(stats.timerClamps)
        out.name("totalSanitized").value(stats.totalSanitized)
        out.endObject()
    }

    private fun writeAdaptationsArray(out: JsonWriter, items: List<AdaptationRecordDto>) {
        out.name("activeAdaptations").beginArray()
        for (item in items) {
            out.beginObject()
            out.name("module").value(item.module)
            out.name("setting").value(item.setting)
            out.name("originalValue").value(item.originalValue)
            out.name("appliedValue").value(item.appliedValue)
            out.name("userPinned").value(item.userPinned)
            out.endObject()
        }
        out.endArray()
    }

    private fun writeWatchdogFields(out: JsonWriter, dto: AntiCheatStatusDto) {
        out.name("flagsTotal").value(dto.flagsTotal)
        val safeRate = if (dto.flagRatePerMinute.isFinite()) dto.flagRatePerMinute.toDouble() else 0.0
        out.name("flagRatePerMinute").value(safeRate)
        out.name("ignoredTeleports").value(dto.ignoredTeleports)
        out.name("watchdogEnabled").value(dto.watchdogEnabled)
        out.name("autoResumeCooldownSec").value(dto.autoResumeCooldownSec)

        out.name("exemptModules").beginArray()
        for (mod in dto.exemptModules) {
            out.value(mod)
        }
        out.endArray()

        out.name("pausedModules").beginArray()
        for (paused in dto.pausedModules) {
            out.beginObject()
            out.name("module").value(paused.module)
            out.name("pausedAtMs").value(paused.pausedAtMs)
            out.name("resumeAtMs")
            if (paused.resumeAtMs != null) out.value(paused.resumeAtMs) else out.nullValue()
            out.name("reason").value(paused.reason)
            out.endObject()
        }
        out.endArray()

        out.name("recentEvents").beginArray()
        for (ev in dto.recentEvents) {
            out.beginObject()
            out.name("timestampMs").value(ev.timestampMs)
            out.name("stage").value(ev.stage)
            writeNullableString(out, "culpritModule", ev.culpritModule)
            out.name("detail").value(ev.detail)
            out.endObject()
        }
        out.endArray()
    }

    private fun writeNullableString(out: JsonWriter, name: String, value: String?) {
        out.name(name)
        if (value != null) out.value(value) else out.nullValue()
    }
}

internal data class PositionSnapshot(
    val nowMs: Long,
    val tickCount: Int,
    val deltaPos: Vec3,
    val distance: Double,
    val targetYaw: Float,
    val targetPitch: Float,
    val deltaYaw: Float,
    val deltaPitch: Float,
    val forcedRotation: Boolean,
    val forcedRotationOnly: Boolean,
    val isDeadOrSpectator: Boolean,
)

/**
 * Central coordinator orchestrating multi-signal anti-cheat detection, reversible Active Adapt,
 * Approach C packet hygiene, smart per-module setback watchdog recovery, HUD telemetry,
 * WebSocket event publishing, `.mb ac` commands, and `SelfDestruct` cleanup.
 *
 * Uses a private [EventListener] helper ([AntiCheatServiceListener]) to keep `@AddonApi` ABI clean.
 */
@Suppress("TooManyFunctions")
object AntiCheatService {

    const val DEFAULT_AUTO_RESUME_COOLDOWN_SEC: Int = 8
    const val MIN_AUTO_RESUME_COOLDOWN_SEC: Int = 0
    const val MAX_AUTO_RESUME_COOLDOWN_SEC: Int = 120

    private const val WS_MIN_INTERVAL_MS: Long = 250L
    private const val WS_SAN_POLL_INTERVAL_MS: Long = 500L
    private const val MAIN_THREAD_TIMEOUT_MS: Long = 5_000L

    private val stateLock = Any()
    private val pendingEnabledAdaptModules = LinkedHashSet<String>()

    internal val adapter: AntiCheatAdapter = AntiCheatAdapter(SafeRuntimeAdaptationTarget)
    internal val watchdogFilter: TeleportContextFilter = TeleportContextFilter()
    internal val culpritTracker: SetbackCulpritTracker = SetbackCulpritTracker()

    @Volatile
    internal var onConfirmedSetbackResetHook: () -> Unit = { TungstenEngine.onRubberbandReset() }

    @Volatile
    private var manualProfileState: AntiCheatProfile = AntiCheatProfile.AUTO

    @Volatile
    private var strictnessState: AdaptStrictness = AdaptStrictness.BALANCED

    @Volatile
    private var hygieneConfigState: HygieneConfig = HygieneConfig()

    @Volatile
    private var autoResumeCooldownSecState: Int = DEFAULT_AUTO_RESUME_COOLDOWN_SEC

    @Volatile
    var currentReport: AntiCheatReport = AntiCheatReport.EMPTY
        private set

    @Volatile
    private var applyingInternal: Boolean = false

    @Volatile
    private var disconnectedSession: Boolean = false

    @Volatile
    private var lastWsPublishMs: Long = 0L

    @Volatile
    private var lastObservedSanitizedTotal: Long = 0L

    @Suppress("unused")
    private val runtimeListener: EventListener = AntiCheatServiceListener

    val adaptEnabled: Boolean
        get() = adapter.adaptEnabled

    val manualProfile: AntiCheatProfile
        get() = manualProfileState

    val strictness: AdaptStrictness
        get() = strictnessState

    val hygieneConfig: HygieneConfig
        get() = hygieneConfigState

    val autoResumeCooldownSec: Int
        get() = autoResumeCooldownSecState

    val activeProfile: AntiCheatProfile
        get() = currentReport.activeProfile

    val detectedProfile: AntiCheatProfile
        get() = currentReport.detectedProfile

    init {
        AntiCheatPacketHygiene.ensureInitialized()
        syncHygieneRuntimeState()
        ServerObserver.onSignalsUpdated.add {
            onServerSignalsUpdated()
        }
    }

    fun ensureInitialized() {
        runtimeListener.running
        AntiCheatPacketHygiene.ensureInitialized()
        syncHygieneRuntimeState()
    }

    /**
     * Returns the full wire-compatible status snapshot matching `src-theme/src/integration/anticheat.ts`.
     */
    fun statusPayload(): AntiCheatStatusDto {
        val nowMs = System.currentTimeMillis()
        val report = synchronized(stateLock) { refreshReportLocked() }
        return AntiCheatDtoMapper.buildStatusDto(
            report = report,
            nowMs = nowMs,
            adaptEnabled = adapter.adaptEnabled,
            manualProfile = manualProfileState,
            strictness = strictnessState,
            hygieneConfig = hygieneConfigState,
            autoResumeCooldownSec = autoResumeCooldownSecState,
            adaptations = adapter.activeAdaptations(),
            culpritTracker = culpritTracker,
            watchdogFilter = watchdogFilter,
        )
    }

    /**
     * Lightweight per-frame HUD snapshot avoiding redundant scoring allocations on render thread.
     */
    internal fun hudSummary(): AntiCheatHudSummary {
        val report = currentReport
        val nowMs = System.currentTimeMillis()
        return AntiCheatHudSummary(
            detectedProfile = report.detectedProfile,
            activeProfile = report.activeProfile,
            manualProfile = manualProfileState,
            confidence = report.confidence.coerceIn(0, 100),
            adaptEnabled = adapter.adaptEnabled,
            strictness = strictnessState,
            flagsTotal = ModuleFlagCheck.totalFlags,
            flagRatePerMinute = culpritTracker.getFlagRatePerMinute(nowMs),
            totalSanitized = AntiCheatPacketHygiene.engine.snapshotStats().totalSanitized,
            watchdogEnabled = ModuleFlagCheck.enabled && ModuleFlagCheck.autoDisableMovement,
            firstPausedModule = culpritTracker.getPausedModules().firstOrNull()?.moduleName,
        )
    }

    /**
     * Atomically applies configuration updates, re-applying or restoring module adaptations as needed.
     */
    fun updateConfig(
        adaptEnabled: Boolean? = null,
        manualProfile: AntiCheatProfile? = null,
        strictness: AdaptStrictness? = null,
        hygienePatch: HygienePatch? = null,
        autoResumeCooldownSec: Int? = null,
    ): AntiCheatStatusDto = runOnClientThreadSync {
        synchronized(stateLock) {
            disconnectedSession = false
            applyConfigFieldsLocked(manualProfile, strictness, hygienePatch, autoResumeCooldownSec)
            val report = refreshReportLocked()
            ModuleFlagCheck.syncPresetFromService(report.activeProfile)

            withInternalGuard {
                if (adaptEnabled != null) {
                    adapter.adaptEnabled = adaptEnabled
                    if (!adaptEnabled) {
                        pendingEnabledAdaptModules.clear()
                    }
                }
                if (adapter.adaptEnabled) {
                    adapter.apply(report.activeProfile, strictnessState)
                }
            }
            syncHygieneRuntimeState()
        }

        val dto = statusPayload()
        publishStatusDto(dto, force = true)
        dto
    }

    /**
     * Immediately turns off Active Adapt and restores every non-pinned snapshotted module setting.
     */
    fun restoreAll(): AntiCheatStatusDto = runOnClientThreadSync {
        synchronized(stateLock) {
            withInternalGuard {
                adapter.adaptEnabled = false
                adapter.restoreAll()
            }
            syncHygieneRuntimeState()
        }
        val dto = statusPayload()
        publishStatusDto(dto, force = true)
        dto
    }

    /**
     * Pins or unpins a module in the exempt set (protected from both Active Adapt and watchdog pauses).
     */
    fun setExempt(moduleName: String, exempt: Boolean): AntiCheatStatusDto = runOnClientThreadSync {
        val trimmed = moduleName.trim()
        require(trimmed.isNotEmpty()) { "Module name cannot be empty" }
        val canonical = resolveCanonicalModuleName(trimmed)

        synchronized(stateLock) {
            culpritTracker.setExempt(canonical, exempt)
            if (exempt) {
                culpritTracker.cancelAutoResume(canonical)
            }
            withInternalGuard {
                adapter.setExemptModules(culpritTracker.getExemptModules().toSet())
                if (!exempt && adapter.adaptEnabled) {
                    adapter.apply(currentReport.activeProfile, strictnessState)
                }
            }
        }
        val dto = statusPayload()
        publishStatusDto(dto, force = true)
        dto
    }

    /**
     * Opt-in plugin suggestion probe (`ServerObserver.captureCommandSuggestions`), followed by report refresh.
     */
    suspend fun probePlugins(): Boolean {
        val client = NullableBypass.mc()
        if (client?.connection == null) {
            return false
        }
        val found = runCatching { ServerObserver.captureCommandSuggestions(5.seconds) }.getOrDefault(false)
        onServerSignalsUpdated(forcePublish = true)
        return found
    }

    /**
     * Cleans up all active adaptation overlays, packet hygiene state, and watchdog history on `SelfDestruct`.
     */
    fun onSelfDestruct() {
        synchronized(stateLock) {
            pendingEnabledAdaptModules.clear()
            withInternalGuard {
                adapter.adaptEnabled = false
                adapter.restoreAll(clearUserPins = true)
                adapter.setExemptModules(emptySet())
            }
            AntiCheatPacketHygiene.engine.adaptEnabled = false
            AntiCheatPacketHygiene.engine.activeProfile = AntiCheatProfile.UNKNOWN
            AntiCheatPacketHygiene.resetSession()
            AntiCheatPacketHygiene.resetStats()
            watchdogFilter.reset()
            culpritTracker.clear()
            AntiCheatSetbackCoordinator.resetContext()
            manualProfileState = AntiCheatProfile.AUTO
            currentReport = AntiCheatReport.EMPTY
            lastObservedSanitizedTotal = 0L
        }
    }

    /**
     * Classifies an incoming `ClientboundPlayerPositionPacket`, filtering legitimate server teleports
     * and executing progressive per-module setback recovery on confirmed real setbacks.
     */
    fun handlePositionPacket(
        packet: ClientboundPlayerPositionPacket,
        allowAutoDisable: Boolean = ModuleFlagCheck.autoDisableMovement,
        onRealSetbackOnClientThread: ((PositionPacketOutcome) -> Unit)? = null,
    ): PositionPacketOutcome? = AntiCheatSetbackCoordinator.handlePositionPacket(
        packet = packet,
        allowAutoDisable = allowAutoDisable,
        onRealSetbackOnClientThread = onRealSetbackOnClientThread,
    )

    internal fun classifyPositionPacket(packet: ClientboundPlayerPositionPacket): TeleportFilterResult? =
        AntiCheatSetbackCoordinator.classifyPositionPacket(packet)

    internal fun classifyPositionPacketForTest(
        packet: ClientboundPlayerPositionPacket,
        snapshot: PositionSnapshot,
    ): TeleportFilterResult? = AntiCheatSetbackCoordinator.classifyPositionPacket(packet, snapshot)

    internal fun handlePositionPacketForTest(
        packet: ClientboundPlayerPositionPacket,
        snapshot: PositionSnapshot,
        allowAutoDisable: Boolean = ModuleFlagCheck.autoDisableMovement,
    ): PositionPacketOutcome? = AntiCheatSetbackCoordinator.handlePositionPacket(
        packet = packet,
        allowAutoDisable = allowAutoDisable,
        onRealSetbackOnClientThread = null,
        snapshotOverride = snapshot,
    )

    internal fun onServerSignalsUpdated(forcePublish: Boolean = false, onLogin: Boolean = false) {
        synchronized(stateLock) {
            if (onLogin) {
                disconnectedSession = false
            }
            refreshReportLocked()
            syncHygieneRuntimeState()
        }

        runOnClientThreadAsync {
            val activeProfile = synchronized(stateLock) {
                val profile = currentReport.activeProfile
                if (adapter.adaptEnabled && !disconnectedSession) {
                    withInternalGuard {
                        adapter.apply(profile, strictnessState)
                    }
                }
                syncHygieneRuntimeState()
                profile
            }
            ModuleFlagCheck.syncPresetFromService(activeProfile)
            publishStatusThrottled(force = forcePublish)
        }
    }

    internal fun handleModuleToggle(event: ModuleToggleEvent) {
        if (applyingInternal) return
        val nowMs = System.currentTimeMillis()
        if (event.enabled) {
            culpritTracker.onModuleEnabled(event.moduleName, nowMs)
            scheduleModuleEnableAdaptation(event.moduleName)
        } else {
            culpritTracker.cancelAutoResume(event.moduleName)
            synchronized(stateLock) {
                pendingEnabledAdaptModules.remove(event.moduleName)
            }
        }
        val isFlagCheckToggle = event.moduleName.equals(ModuleFlagCheck.name, ignoreCase = true)
        publishStatusThrottled(force = isFlagCheckToggle)
    }

    private fun scheduleModuleEnableAdaptation(moduleName: String) {
        if (!adapter.adaptEnabled) return
        if (NullableBypass.mc() != null) {
            // ClientModule.onToggled fires ModuleToggleEvent inside Value.onChange BEFORE
            // Value.set commits `enabled = true`. Defer adaptation to the ValueChangedEvent
            // fired immediately on the next line of Value.set so `module.enabled` and
            // `activeMode.running` are both true when ModeValueGroup switches modes.
            synchronized(stateLock) {
                if (adapter.adaptEnabled && !disconnectedSession) {
                    pendingEnabledAdaptModules.add(moduleName)
                }
            }
            return
        }
        synchronized(stateLock) {
            if (adapter.adaptEnabled) {
                withInternalGuard { adapter.onModuleEnabled(moduleName) }
            }
        }
    }

    internal fun handleValueChanged() {
        drainPendingEnabledModules()
    }

    private fun drainPendingEnabledModules() {
        if (applyingInternal) return
        val modulesToAdapt: List<String> = synchronized(stateLock) {
            if (pendingEnabledAdaptModules.isEmpty()) return
            val snapshot = pendingEnabledAdaptModules.toList()
            pendingEnabledAdaptModules.clear()
            if (!adapter.adaptEnabled || disconnectedSession) return
            snapshot
        }
        var adaptedAny = false
        synchronized(stateLock) {
            if (!adapter.adaptEnabled || disconnectedSession) return
            withInternalGuard {
                for (moduleName in modulesToAdapt) {
                    adapter.onModuleEnabled(moduleName)
                    adaptedAny = true
                }
            }
            syncHygieneRuntimeState()
        }
        if (adaptedAny) {
            publishStatusThrottled(force = true)
        }
    }

    internal fun handleGameTick() {
        drainPendingEnabledModules()
        syncHygieneRuntimeState()
        val player = NullableBypass.mc()?.player ?: return
        val nowMs = System.currentTimeMillis()

        AntiCheatSetbackCoordinator.onGameTick(player, nowMs)

        val sanitizedNow = AntiCheatPacketHygiene.engine.snapshotStats().totalSanitized
        if (sanitizedNow != lastObservedSanitizedTotal && nowMs - lastWsPublishMs >= WS_SAN_POLL_INTERVAL_MS) {
            lastObservedSanitizedTotal = sanitizedNow
            publishStatusThrottled(force = false)
        }
    }

    internal fun handleSessionReset(isWorldChange: Boolean) {
        val nowMs = System.currentTimeMillis()
        runOnClientThreadAsync {
            synchronized(stateLock) {
                disconnectedSession = !isWorldChange
                pendingEnabledAdaptModules.clear()
                withInternalGuard {
                    if (isWorldChange) {
                        adapter.restoreAll()
                    } else {
                        adapter.restoreAll(clearUserPins = true)
                    }
                }
                AntiCheatPacketHygiene.resetSession()
                watchdogFilter.reset()
                if (isWorldChange) {
                    watchdogFilter.onLoginOrWorldChange(nowMs)
                }
                culpritTracker.resetSession()
                AntiCheatSetbackCoordinator.resetContext()
                val report = refreshReportLocked()
                if (isWorldChange) {
                    ModuleFlagCheck.syncPresetFromService(report.activeProfile)
                    if (adapter.adaptEnabled) {
                        withInternalGuard {
                            adapter.apply(report.activeProfile, strictnessState)
                        }
                    }
                }
                syncHygieneRuntimeState()
            }
            publishStatusThrottled(force = true)
        }
    }

    internal fun reapplyAdaptationsIfEnabled() {
        if (!adapter.adaptEnabled) return
        synchronized(stateLock) {
            if (adapter.adaptEnabled) {
                withInternalGuard {
                    adapter.apply(currentReport.activeProfile, strictnessState)
                }
            }
            syncHygieneRuntimeState()
        }
    }

    internal fun resetForTesting() {
        synchronized(stateLock) {
            pendingEnabledAdaptModules.clear()
            withInternalGuard {
                adapter.adaptEnabled = false
                adapter.restoreAll(clearUserPins = true)
                adapter.setExemptModules(emptySet())
            }
            manualProfileState = AntiCheatProfile.AUTO
            strictnessState = AdaptStrictness.BALANCED
            hygieneConfigState = HygieneConfig()
            autoResumeCooldownSecState = DEFAULT_AUTO_RESUME_COOLDOWN_SEC
            AntiCheatPacketHygiene.engine.adaptEnabled = false
            AntiCheatPacketHygiene.engine.activeProfile = AntiCheatProfile.UNKNOWN
            AntiCheatPacketHygiene.engine.strictness = AdaptStrictness.BALANCED
            AntiCheatPacketHygiene.engine.config = HygieneConfig()
            AntiCheatPacketHygiene.resetSession()
            AntiCheatPacketHygiene.resetStats()
            watchdogFilter.reset()
            culpritTracker.clear()
            AntiCheatSetbackCoordinator.resetContext()
            onConfirmedSetbackResetHook = { TungstenEngine.onRubberbandReset() }
            currentReport = AntiCheatReport.EMPTY
            disconnectedSession = false
            lastWsPublishMs = 0L
            lastObservedSanitizedTotal = 0L
        }
    }

    internal fun publishStatusThrottled(force: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastWsPublishMs < WS_MIN_INTERVAL_MS) {
            return
        }
        publishStatusDto(statusPayload(), force = true)
    }

    internal inline fun <T> withInternalGuard(block: () -> T): T {
        val previous = applyingInternal
        applyingInternal = true
        return try {
            block()
        } finally {
            applyingInternal = previous
        }
    }

    private fun applyConfigFieldsLocked(
        manualProfile: AntiCheatProfile?,
        strictness: AdaptStrictness?,
        hygienePatch: HygienePatch?,
        autoResumeCooldownSec: Int?,
    ) {
        manualProfile?.let { profile ->
            require(profile != AntiCheatProfile.UNKNOWN) { "Cannot set manual profile to UNKNOWN" }
            manualProfileState = profile
        }
        strictness?.let { strictnessState = it }
        hygienePatch?.let { patch ->
            hygieneConfigState = hygieneConfigState.copy(
                dedupSlot = patch.dedupSlot ?: hygieneConfigState.dedupSlot,
                rotationSanitizer = patch.rotationSanitizer ?: hygieneConfigState.rotationSanitizer,
                actionOrderGuard = patch.actionOrderGuard ?: hygieneConfigState.actionOrderGuard,
                setbackSettle = patch.setbackSettle ?: hygieneConfigState.setbackSettle,
                timerBudgetGuard = patch.timerBudgetGuard ?: hygieneConfigState.timerBudgetGuard,
            )
        }
        autoResumeCooldownSec?.let { seconds ->
            autoResumeCooldownSecState = seconds.coerceIn(
                MIN_AUTO_RESUME_COOLDOWN_SEC,
                MAX_AUTO_RESUME_COOLDOWN_SEC,
            )
        }
    }

    private fun resolveCanonicalModuleName(rawName: String): String {
        if (NullableBypass.mc() == null) return rawName
        return runCatching {
            ModuleManager.firstOrNull { mod ->
                mod.name.equals(rawName, ignoreCase = true)
            }?.name
        }.getOrNull() ?: rawName
    }

    private fun refreshReportLocked(): AntiCheatReport {
        val overrideProfile = manualProfileState.takeIf {
            it != AntiCheatProfile.AUTO && it != AntiCheatProfile.UNKNOWN
        }
        val computed = ServerObserver.analyzeAntiCheat(manualOverride = overrideProfile)
        currentReport = computed
        return computed
    }

    private fun syncHygieneRuntimeState() {
        val engine = AntiCheatPacketHygiene.engine
        engine.adaptEnabled = adapter.adaptEnabled
        engine.activeProfile = currentReport.activeProfile
        engine.strictness = strictnessState
        engine.config = hygieneConfigState
    }

    private fun publishStatusDto(dto: AntiCheatStatusDto, force: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastWsPublishMs < WS_MIN_INTERVAL_MS) {
            return
        }
        lastWsPublishMs = nowMs
        lastObservedSanitizedTotal = dto.hygieneStats.totalSanitized
        EventManager.callEvent(AntiCheatStatusEvent(dto))
    }

    private fun <T> runOnClientThreadSync(action: () -> T): T {
        val client = NullableBypass.mc()
        if (client == null || client.isSameThread) {
            return action()
        }
        val future = CompletableFuture<T>()
        client.execute {
            try {
                future.complete(action())
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
        return try {
            future.get(MAIN_THREAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    internal fun runOnClientThreadAsync(action: () -> Unit) {
        val client = NullableBypass.mc()
        if (client == null || client.isSameThread) {
            action()
        } else {
            client.execute(action)
        }
    }
}

/**
 * Coordinates teleport context tracking, block resync timestamps, culprit ranking,
 * step-down escalation, single-culprit pausing, and auto-resume polling.
 */
@Suppress("TooManyFunctions")
private object AntiCheatSetbackCoordinator {

    private const val FORCED_ROTATION_THRESHOLD: Float = 90.0f
    private const val BLOCK_RESYNC_RADIUS_SQ: Double = 25.0
    private const val BLOCK_RESYNC_WINDOW_MS: Long = 500L

    private data class CachedPacketClassification(
        val packet: ClientboundPlayerPositionPacket,
        val snapshot: PositionSnapshot,
        val result: TeleportFilterResult,
    )

    private val lastHandledPacket: AtomicReference<ClientboundPlayerPositionPacket?> = AtomicReference(null)
    private val lastClassifiedPacket: AtomicReference<CachedPacketClassification?> = AtomicReference(null)

    @Volatile
    private var lastBlockResyncNearPlayerMs: Long = 0L

    @Volatile
    private var wasPlayerSleeping: Boolean = false

    @Volatile
    private var wasEatingChorus: Boolean = false

    @Volatile
    private var lastKnownYaw: Float = 0f

    @Volatile
    private var lastKnownPitch: Float = 0f

    @Volatile
    private var hasKnownRotation: Boolean = false

    fun resetContext() {
        lastHandledPacket.set(null)
        lastClassifiedPacket.set(null)
        lastBlockResyncNearPlayerMs = 0L
        wasPlayerSleeping = false
        wasEatingChorus = false
        hasKnownRotation = false
    }

    fun handlePacket(event: PacketEvent) {
        if (event.origin == TransferOrigin.OUTGOING) {
            handleOutgoingPacket(event)
        } else {
            handleIncomingPacket(event)
        }
    }

    fun onGameTick(player: LocalPlayer, nowMs: Long) {
        lastKnownYaw = player.yHeadRot
        lastKnownPitch = player.xRot
        hasKnownRotation = true

        val sleepingNow = player.isSleeping
        if (wasPlayerSleeping && !sleepingNow) {
            AntiCheatService.watchdogFilter.onBedWake(nowMs)
        }
        wasPlayerSleeping = sleepingNow

        val eatingChorusNow = player.isUsingItem && player.useItem.item == Items.CHORUS_FRUIT
        if (eatingChorusNow || (wasEatingChorus && !eatingChorusNow)) {
            AntiCheatService.watchdogFilter.onChorusFruitConsumed(nowMs)
        }
        wasEatingChorus = eatingChorusNow

        AntiCheatService.culpritTracker.timeWindowMs = ModuleFlagCheck.timeWindowMs.toLong()
        AntiCheatService.culpritTracker.flagThreshold = ModuleFlagCheck.flagThreshold

        val dueResumes = AntiCheatService.culpritTracker.pollDueResumes(nowMs)
        if (dueResumes.isNotEmpty()) {
            resumePausedModules(dueResumes)
            AntiCheatService.publishStatusThrottled(force = true)
        }
    }

    fun classifyPositionPacket(
        packet: ClientboundPlayerPositionPacket,
        snapshotOverride: PositionSnapshot? = null,
    ): TeleportFilterResult? = classifyOrReuse(packet, snapshotOverride)?.result

    private fun classifyOrReuse(
        packet: ClientboundPlayerPositionPacket,
        snapshotOverride: PositionSnapshot?,
    ): CachedPacketClassification? {
        val cached = lastClassifiedPacket.get()
        if (cached != null && cached.packet === packet) {
            return cached
        }
        val snap = snapshotOverride ?: capturePositionSnapshot(packet) ?: return null
        val filterResult = AntiCheatService.watchdogFilter.evaluate(
            nowMs = snap.nowMs,
            playerTickCount = snap.tickCount,
            distance = snap.distance,
            forcedRotationOnly = snap.forcedRotationOnly,
            isDeadOrSpectator = snap.isDeadOrSpectator,
        )
        val entry = CachedPacketClassification(packet, snap, filterResult)
        lastClassifiedPacket.set(entry)
        return entry
    }

    fun handlePositionPacket(
        packet: ClientboundPlayerPositionPacket,
        allowAutoDisable: Boolean,
        onRealSetbackOnClientThread: ((PositionPacketOutcome) -> Unit)?,
        snapshotOverride: PositionSnapshot? = null,
    ): PositionPacketOutcome? {
        if (lastHandledPacket.getAndSet(packet) === packet) return null
        val classified = classifyOrReuse(packet, snapshotOverride) ?: return null
        val snap = classified.snapshot
        val filterResult = classified.result

        lastKnownYaw = snap.targetYaw
        lastKnownPitch = snap.targetPitch
        hasKnownRotation = true

        if (!filterResult.isRealSetback) {
            val reason = filterResult.ignoreReason ?: TeleportIgnoreReason.LARGE_TELEPORT
            AntiCheatService.culpritTracker.recordIgnoredTeleport(snap.nowMs, reason, snap.distance)
            AntiCheatService.runOnClientThreadAsync {
                AntiCheatService.publishStatusThrottled(force = false)
            }
            return PositionPacketOutcome(
                isRealSetback = false,
                ignoreReason = reason,
                deltaPos = snap.deltaPos,
                deltaYaw = snap.deltaYaw,
                deltaPitch = snap.deltaPitch,
                forcedRotation = snap.forcedRotation,
            )
        }

        recordRealSetbackTelemetry(snap)
        val client = NullableBypass.mc()
        return if (client == null || client.isSameThread) {
            processRealSetbackOnClientThread(snap, allowAutoDisable, onRealSetbackOnClientThread)
        } else {
            client.execute {
                processRealSetbackOnClientThread(snap, allowAutoDisable, onRealSetbackOnClientThread)
            }
            PositionPacketOutcome(
                isRealSetback = true,
                deltaPos = snap.deltaPos,
                deltaYaw = snap.deltaYaw,
                deltaPitch = snap.deltaPitch,
                forcedRotation = snap.forcedRotation,
            )
        }
    }

    private fun recordRealSetbackTelemetry(snap: PositionSnapshot) {
        val hadRecentBlockResync = (snap.nowMs - lastBlockResyncNearPlayerMs) in 0L..BLOCK_RESYNC_WINDOW_MS
        val hadPingTransactions = ServerObserver.pingHistory.isNotEmpty()
        ServerObserver.recordSetbackHint(
            SetbackHint(
                timestampMs = snap.nowMs,
                hadRecentBlockResync = hadRecentBlockResync,
                forcedRotation = snap.forcedRotation,
                hadPingTransactions = hadPingTransactions,
            ),
        )
        if (AntiCheatService.adaptEnabled && AntiCheatService.hygieneConfig.setbackSettle) {
            AntiCheatPacketHygiene.onRealSetback(AntiCheatService.hygieneConfig.settleTicks)
        }
    }

    private fun handleOutgoingPacket(event: PacketEvent) {
        val nowMs = System.currentTimeMillis()
        when (val packet = event.packet) {
            is ServerboundUseItemPacket -> {
                val item = runCatching {
                    NullableBypass.mc()?.player?.getItemInHand(packet.hand)?.item
                }.getOrNull()
                if (item == Items.ENDER_PEARL) {
                    AntiCheatService.watchdogFilter.onEnderPearlUsed(nowMs)
                } else if (item == Items.CHORUS_FRUIT) {
                    AntiCheatService.watchdogFilter.onChorusFruitConsumed(nowMs)
                }
            }
            is ServerboundPlayerCommandPacket -> {
                if (packet.action == ServerboundPlayerCommandPacket.Action.STOP_SLEEPING) {
                    AntiCheatService.watchdogFilter.onBedWake(nowMs)
                }
            }
        }
    }

    private fun handleIncomingPacket(event: PacketEvent) {
        val nowMs = System.currentTimeMillis()
        when (val packet = event.packet) {
            is ClientboundLoginPacket -> {
                AntiCheatService.watchdogFilter.onLoginOrWorldChange(nowMs)
                resetContext()
                AntiCheatService.onServerSignalsUpdated(forcePublish = true, onLogin = true)
            }
            is ClientboundRespawnPacket -> {
                AntiCheatService.watchdogFilter.onRespawn(nowMs)
                lastBlockResyncNearPlayerMs = 0L
                wasPlayerSleeping = false
                wasEatingChorus = false
            }
            is ClientboundBlockUpdatePacket -> {
                if (isBlockNearPlayer(packet.pos.x + 0.5, packet.pos.y + 0.5, packet.pos.z + 0.5)) {
                    lastBlockResyncNearPlayerMs = nowMs
                }
            }
            is ClientboundSectionBlocksUpdatePacket -> recordSectionResyncIfNear(packet, nowMs)
            is ClientboundPlayerPositionPacket -> {
                if (inGame && !ModuleFlagCheck.running) {
                    handlePositionPacket(packet, allowAutoDisable = false, onRealSetbackOnClientThread = null)
                }
            }
        }
    }

    private fun recordSectionResyncIfNear(packet: ClientboundSectionBlocksUpdatePacket, nowMs: Long) {
        var near = false
        runCatching {
            packet.runUpdates { pos, _ ->
                if (!near && isBlockNearPlayer(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)) {
                    near = true
                }
            }
        }
        if (near) {
            lastBlockResyncNearPlayerMs = nowMs
        }
    }

    private fun isBlockNearPlayer(x: Double, y: Double, z: Double): Boolean {
        val player = runCatching { NullableBypass.mc()?.player }.getOrNull() ?: return false
        val dx = x - player.x
        val dy = y - player.y
        val dz = z - player.z
        return dx * dx + dy * dy + dz * dz <= BLOCK_RESYNC_RADIUS_SQ
    }

    private fun capturePositionSnapshot(packet: ClientboundPlayerPositionPacket): PositionSnapshot? {
        val player = runCatching { NullableBypass.mc()?.player }.getOrNull() ?: return null
        val deltaPos = computeDeltaPos(player.position(), packet.change.position, packet.relatives)
        val distance = deltaPos.length()
        val prevYaw = if (hasKnownRotation) lastKnownYaw else player.yHeadRot
        val prevPitch = if (hasKnownRotation) lastKnownPitch else player.xRot
        val targetYaw = resolveTargetAngle(prevYaw, packet.change.yRot, Relative.Y_ROT in packet.relatives)
        val targetPitch = resolveTargetAngle(prevPitch, packet.change.xRot, Relative.X_ROT in packet.relatives)
        val deltaYaw = calculateAngleDelta(targetYaw, prevYaw)
        val deltaPitch = calculateAngleDelta(targetPitch, prevPitch)
        val forcedRotation = deltaYaw >= FORCED_ROTATION_THRESHOLD || deltaPitch >= FORCED_ROTATION_THRESHOLD

        return PositionSnapshot(
            nowMs = System.currentTimeMillis(),
            tickCount = player.tickCount,
            deltaPos = deltaPos,
            distance = distance,
            targetYaw = targetYaw,
            targetPitch = targetPitch,
            deltaYaw = deltaYaw,
            deltaPitch = deltaPitch,
            forcedRotation = forcedRotation,
            forcedRotationOnly = forcedRotation && distance < TeleportContextFilter.FORCED_ROTATION_MAX_DISTANCE,
            isDeadOrSpectator = player.isDeadOrDying || player.isSpectator,
        )
    }

    private fun computeDeltaPos(playerPos: Vec3, changePos: Vec3, relatives: Set<Relative>): Vec3 {
        val dx = if (Relative.X in relatives) changePos.x else changePos.x - playerPos.x
        val dy = if (Relative.Y in relatives) changePos.y else changePos.y - playerPos.y
        val dz = if (Relative.Z in relatives) changePos.z else changePos.z - playerPos.z
        return Vec3(dx, dy, dz)
    }

    private fun resolveTargetAngle(previous: Float, incoming: Float, isRelative: Boolean): Float =
        if (isRelative) previous + incoming else incoming

    private fun processRealSetbackOnClientThread(
        snap: PositionSnapshot,
        allowAutoDisable: Boolean,
        callback: ((PositionPacketOutcome) -> Unit)?,
    ): PositionPacketOutcome {
        if (AntiCheatPacketHygiene.engine.shouldSuppressClientSprint()) {
            NullableBypass.mc()?.player?.isSprinting = false
        }
        runCatching { AntiCheatService.onConfirmedSetbackResetHook.invoke() }
        AntiCheatService.culpritTracker.timeWindowMs = ModuleFlagCheck.timeWindowMs.toLong()
        AntiCheatService.culpritTracker.flagThreshold = ModuleFlagCheck.flagThreshold

        val candidates = buildActiveModuleCandidates()
        val cooldownMs = AntiCheatService.autoResumeCooldownSec.toLong() * 1_000L
        val decision = AntiCheatService.culpritTracker.onRealSetback(
            nowMs = snap.nowMs,
            deltaDistance = snap.distance,
            forcedRotation = snap.forcedRotation,
            activeCandidates = candidates,
            autoDisableMovement = allowAutoDisable,
            autoResumeCooldownMs = cooldownMs,
        )

        var stepDownSummary: String? = null
        val culprit = decision.culpritModule
        if (decision.shouldRequestStepDown && AntiCheatService.adaptEnabled && culprit != null) {
            stepDownSummary = AntiCheatService.withInternalGuard {
                AntiCheatService.adapter.stepDownModule(culprit, AntiCheatService.activeProfile)
            }
            if (stepDownSummary != null) {
                emitChatSafe("§d[Anti-Cheat] §7Stepped down §f$stepDownSummary §7after setback.")
            }
        } else if (decision.shouldPauseCulprit && culprit != null) {
            pauseSingleCulprit(culprit, decision.windowCount)
        }

        val outcome = PositionPacketOutcome(
            isRealSetback = true,
            deltaPos = snap.deltaPos,
            deltaYaw = snap.deltaYaw,
            deltaPitch = snap.deltaPitch,
            forcedRotation = snap.forcedRotation,
            decision = decision,
            stepDownSummary = stepDownSummary,
        )
        callback?.invoke(outcome)
        AntiCheatService.publishStatusThrottled(force = true)
        return outcome
    }

    private fun pauseSingleCulprit(culpritName: String, windowCount: Int) {
        if (NullableBypass.mc() != null) {
            AntiCheatService.withInternalGuard {
                ModuleManager[culpritName]?.let { mod ->
                    if (mod.enabled) mod.enabled = false
                }
            }
        }
        val cooldownSec = AntiCheatService.autoResumeCooldownSec
        val resumeHint = if (cooldownSec > 0) "auto-resumes in ${cooldownSec}s" else "manual re-enable"
        emitChatSafe(
            "§c[Anti-Cheat] §ePaused §f$culpritName §7($windowCount setbacks, $resumeHint) — " +
                "click Exempt in AC panel to keep on.",
        )
        if (NullableBypass.mc() != null) {
            notification(
                title = "Watchdog Paused $culpritName",
                message = "$windowCount setbacks ($resumeHint)",
                severity = NotificationEvent.Severity.ERROR,
            )
        }
    }

    private fun resumePausedModules(moduleNames: List<String>) {
        if (NullableBypass.mc() == null) return
        val resumed = mutableListOf<String>()
        AntiCheatService.withInternalGuard {
            for (name in moduleNames) {
                val mod = ModuleManager[name] ?: continue
                if (!mod.enabled) {
                    mod.enabled = true
                    resumed.add(mod.name)
                }
            }
        }
        if (resumed.isNotEmpty()) {
            AntiCheatService.reapplyAdaptationsIfEnabled()
            emitChatSafe("§a[Anti-Cheat] §7Auto-resumed §f${resumed.joinToString(", ")} §7after setback cooldown.")
        }
    }

    private fun buildActiveModuleCandidates(): List<ActiveModuleCandidate> {
        if (NullableBypass.mc() == null) return emptyList()
        return runCatching {
            ModuleManager
                .asSequence()
                .filter { it.enabled }
                .map { mod ->
                    ActiveModuleCandidate(
                        name = mod.name,
                        isMovementCategory = mod.category == ModuleCategories.MOVEMENT,
                        isHighRisk = SetbackCulpritTracker.isHighRiskModule(mod.name),
                        isFlaggable = FlaggableModules.isFlaggable(mod.name),
                    )
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    private fun emitChatSafe(text: String) {
        if (NullableBypass.mc() != null) {
            chat(regular(text))
        }
    }

    private fun calculateAngleDelta(newAngle: Float, oldAngle: Float): Float {
        var delta = newAngle - oldAngle
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        return abs(delta)
    }
}

private object AntiCheatDtoMapper {

    @Suppress("LongParameterList")
    fun buildStatusDto(
        report: AntiCheatReport,
        nowMs: Long,
        adaptEnabled: Boolean,
        manualProfile: AntiCheatProfile,
        strictness: AdaptStrictness,
        hygieneConfig: HygieneConfig,
        autoResumeCooldownSec: Int,
        adaptations: List<AdaptationRecord>,
        culpritTracker: SetbackCulpritTracker,
        watchdogFilter: TeleportContextFilter,
    ): AntiCheatStatusDto {
        val rawRate = culpritTracker.getFlagRatePerMinute(nowMs)
        return AntiCheatStatusDto(
            adaptEnabled = adaptEnabled,
            detectedProfile = report.detectedProfile.displayName,
            detectedProfileId = report.detectedProfile.cliName,
            activeProfile = report.activeProfile.displayName,
            activeProfileId = report.activeProfile.cliName,
            manualProfileId = manualProfile.cliName,
            confidence = report.confidence.coerceIn(0, 100),
            strictness = strictness.cliName,
            strictnessLabel = strictness.displayName,
            serverBrand = report.serverBrand,
            pingCount = report.pingCount,
            pingRateHz = if (report.pingRateHz.isFinite()) report.pingRateHz else 0.0,
            evidence = mapEvidence(report.evidence),
            hygiene = mapHygieneToggles(hygieneConfig),
            hygieneStats = mapHygieneStats(),
            activeAdaptations = mapAdaptations(adaptations),
            flagsTotal = ModuleFlagCheck.totalFlags,
            flagRatePerMinute = if (rawRate.isFinite()) rawRate else 0.0f,
            ignoredTeleports = watchdogFilter.ignoredTeleportsCount,
            watchdogEnabled = ModuleFlagCheck.enabled && ModuleFlagCheck.autoDisableMovement,
            autoResumeCooldownSec = autoResumeCooldownSec,
            exemptModules = culpritTracker.getExemptModules(),
            pausedModules = mapPausedModules(culpritTracker.getPausedModules()),
            recentEvents = culpritTracker.getRecentEvents().map(::mapWatchdogEvent),
            updatedAtMs = report.updatedAtMs.takeIf { it > 0L } ?: nowMs,
        )
    }

    private fun mapEvidence(evidence: List<AntiCheatEvidence>): List<AntiCheatEvidenceDto> =
        evidence.map { ev ->
            AntiCheatEvidenceDto(
                source = ev.source.name,
                summary = ev.summary,
                suggestedProfile = ev.suggestedProfile.displayName,
                weight = ev.weight,
            )
        }

    private fun mapHygieneToggles(config: HygieneConfig): HygieneTogglesDto =
        HygieneTogglesDto(
            dedupSlot = config.dedupSlot,
            rotationSanitizer = config.rotationSanitizer,
            actionOrderGuard = config.actionOrderGuard,
            setbackSettle = config.setbackSettle,
            timerBudgetGuard = config.timerBudgetGuard,
        )

    private fun mapHygieneStats(): HygieneStatsDto {
        val engine = AntiCheatPacketHygiene.engine
        val stats = engine.snapshotStats()
        return HygieneStatsDto(
            dedupedSlots = stats.dedupSlotCount,
            sanitizedRotations = stats.rotationSanitizedCount,
            dedupedStatePackets = engine.dedupedStatePackets,
            fixedSwingOrders = engine.fixedSwingOrders,
            settleTriggers = stats.setbackSettleCount,
            timerClamps = stats.timerClampedCount,
            totalSanitized = stats.totalSanitized,
        )
    }

    private fun mapAdaptations(adaptations: List<AdaptationRecord>): List<AdaptationRecordDto> =
        adaptations.map { rec ->
            AdaptationRecordDto(
                module = rec.moduleName,
                setting = rec.settingName,
                originalValue = rec.originalValue,
                appliedValue = rec.adaptedValue,
                userPinned = rec.userPinned,
            )
        }

    private fun mapPausedModules(paused: List<PausedModule>): List<PausedModuleDto> =
        paused.map { item ->
            PausedModuleDto(
                module = item.moduleName,
                pausedAtMs = item.pausedAtMs,
                resumeAtMs = item.resumeAtMs,
                reason = item.reason,
            )
        }

    private fun mapWatchdogEvent(record: WatchdogEventRecord): WatchdogEventDto {
        val stage = when {
            record.ignored -> "IGNORED"
            record.actionTaken?.startsWith("Paused", ignoreCase = true) == true -> "PAUSED"
            record.actionTaken?.startsWith("Step down", ignoreCase = true) == true -> "STEP_DOWN"
            record.actionTaken?.equals("Alert only", ignoreCase = true) == true -> "ALERT"
            else -> "SETTLE"
        }
        val distText = String.format(Locale.ROOT, "%.1fm", record.distance)
        val detail = if (record.ignored) {
            "${record.reason} ($distText)"
        } else {
            val action = record.actionTaken?.takeIf { it.isNotBlank() } ?: "Settle"
            "${record.reason} ($distText) — $action"
        }
        return WatchdogEventDto(
            timestampMs = record.timestampMs,
            stage = stage,
            culpritModule = record.culpritModule,
            detail = detail,
        )
    }
}

private object SafeRuntimeAdaptationTarget : AdaptationTarget {
    override var rotationHumanSmoothing: Boolean
        get() = LiveModuleAdaptationTarget.rotationHumanSmoothing
        set(value) {
            LiveModuleAdaptationTarget.rotationHumanSmoothing = value
        }

    override var rotationJitter: Float
        get() = LiveModuleAdaptationTarget.rotationJitter
        set(value) {
            LiveModuleAdaptationTarget.rotationJitter = value
        }

    override fun isModuleEnabled(moduleName: String): Boolean =
        if (NullableBypass.mc() == null) false else LiveModuleAdaptationTarget.isModuleEnabled(moduleName)

    override fun setModuleEnabled(moduleName: String, enabled: Boolean): Boolean =
        if (NullableBypass.mc() == null) false else LiveModuleAdaptationTarget.setModuleEnabled(moduleName, enabled)

    override fun getMode(moduleName: String, groupPath: String): String? =
        if (NullableBypass.mc() == null) null else LiveModuleAdaptationTarget.getMode(moduleName, groupPath)

    override fun setMode(moduleName: String, groupPath: String, modeTag: String): Boolean =
        if (NullableBypass.mc() == null) false else LiveModuleAdaptationTarget.setMode(moduleName, groupPath, modeTag)

    override fun getFloat(moduleName: String, valuePath: String): Float? =
        if (NullableBypass.mc() == null) null else LiveModuleAdaptationTarget.getFloat(moduleName, valuePath)

    override fun setFloat(moduleName: String, valuePath: String, value: Float): Boolean =
        if (NullableBypass.mc() == null) false else LiveModuleAdaptationTarget.setFloat(moduleName, valuePath, value)

    override fun getBoolean(moduleName: String, valuePath: String): Boolean? =
        if (NullableBypass.mc() == null) null else LiveModuleAdaptationTarget.getBoolean(moduleName, valuePath)

    override fun setBoolean(moduleName: String, valuePath: String, value: Boolean): Boolean =
        if (NullableBypass.mc() == null) false else LiveModuleAdaptationTarget.setBoolean(moduleName, valuePath, value)
}

private object AntiCheatServiceListener : EventListener {

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        AntiCheatSetbackCoordinator.handlePacket(event)
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        AntiCheatService.handleGameTick()
    }

    @Suppress("unused")
    private val moduleToggleHandler = handler<ModuleToggleEvent> { event ->
        AntiCheatService.handleModuleToggle(event)
    }

    @Suppress("unused")
    private val valueChangedHandler = handler<ValueChangedEvent> {
        AntiCheatService.handleValueChanged()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent>(priority = EventPriorityConvention.FINAL_DECISION) {
        AntiCheatService.handleSessionReset(isWorldChange = false)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> { event ->
        // Minecraft calls updateLevelInEngines(null) during disconnect teardown; treat null world
        // while live as disconnect so manual overrides are never re-applied on the TitleScreen.
        val isRealWorldLoad = event.world != null || NullableBypass.mc() == null
        AntiCheatService.handleSessionReset(isWorldChange = isRealWorldLoad)
    }
}
