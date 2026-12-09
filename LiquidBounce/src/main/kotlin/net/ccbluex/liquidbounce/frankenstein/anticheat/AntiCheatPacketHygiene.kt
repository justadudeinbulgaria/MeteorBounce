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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.Timer
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.isOlderThanOrEqual1_8
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket
import net.minecraft.network.protocol.common.ServerboundPongPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundSpectatorActionPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Relative
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

enum class PacketDecision {
    ALLOW,
    CANCEL
}

sealed interface SlotDecision {
    data object Allow : SlotDecision
    data object CancelDuplicate : SlotDecision
    data class Clamp(val clampedSlot: Int) : SlotDecision
}

enum class StateCommand {
    START_SPRINTING,
    STOP_SPRINTING,
    START_SNEAKING,
    STOP_SNEAKING
}

data class PlayerInputSnapshot(
    val forward: Boolean,
    val backward: Boolean,
    val left: Boolean,
    val right: Boolean,
    val jump: Boolean,
    val shift: Boolean,
    val sprint: Boolean
)

enum class InteractionDecision {
    ALLOW,
    PREPEND_SWING_THEN_ALLOW
}

enum class OutgoingPacketKind {
    TELEPORT_CONFIRM,
    PONG,
    KEEP_ALIVE,
    MOVE_PLAYER,
    SPRINT_START,
    OTHER
}

data class SanitizedRotation(
    val yaw: Float,
    val pitch: Float,
    val modified: Boolean
)

/**
 * Pure, headless-testable Approach C outbound packet hygiene state machine.
 *
 * Every guard is strictly gated on [adaptEnabled] AND its individual toggle in [config].
 * Never touches Minecraft singletons directly.
 */
@Suppress("TooManyFunctions")
class PacketHygieneEngine {

    @Volatile
    var adaptEnabled: Boolean = false

    @Volatile
    var activeProfile: AntiCheatProfile = AntiCheatProfile.UNKNOWN

    @Volatile
    var strictness: AdaptStrictness = AdaptStrictness.BALANCED

    @Volatile
    var config: HygieneConfig = HygieneConfig()

    private val stateLock = Any()
    private val sendingSyntheticSwing: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }

    // Atomic per-rule telemetry counters
    private val dedupSlotCounter = AtomicLong(0L)
    private val rotationSanitizedCounter = AtomicLong(0L)
    private val dedupedStateCounter = AtomicLong(0L)
    private val fixedSwingOrderCounter = AtomicLong(0L)
    private val setbackSettleCounter = AtomicLong(0L)
    private val timerClampedCounter = AtomicLong(0L)

    // Session state (guarded by stateLock)
    private var lastServerSlot: Int? = null
    private var lastSentYaw: Float? = null
    private var lastSentPitch: Float? = null
    private var serverSprinting: Boolean? = null
    private var serverSneaking: Boolean? = null
    private var lastInputState: PlayerInputSnapshot? = null
    private var lastOutgoingWasSwing: Boolean = false
    private var suppressNextSwing: Boolean = false
    private var settleTicksRemaining: Int = 0
    private var movePacketsThisTick: Int = 0
    private var expectingTeleportMoveConfirm: Boolean = false
    private var lastMoveWasTeleportConfirm: Boolean = false

    val dedupedStatePackets: Long
        get() = dedupedStateCounter.get()

    val fixedSwingOrders: Long
        get() = fixedSwingOrderCounter.get()

    val remainingSettleTicks: Int
        get() = synchronized(stateLock) { settleTicksRemaining }

    val isSettling: Boolean
        get() = synchronized(stateLock) {
            settleTicksRemaining > 0 && isRuleActive(HygieneRule.SETBACK_SETTLE)
        }

    fun isRuleActive(rule: HygieneRule): Boolean = adaptEnabled && config.isEnabled(rule)

    /**
     * Returns true while SetbackSettle recommends clearing client-side sprint (`player.isSprinting = false`)
     * instead of cancelling `START_SPRINTING` packets (which would desync `LocalPlayer.wasSprinting`).
     */
    fun shouldSuppressClientSprint(): Boolean = isSettling

    // --- Rule 1: DEDUP_SLOT ---

    fun onIncomingHeldSlot(slot: Int) {
        if (slot !in MIN_HOTBAR_SLOT..MAX_HOTBAR_SLOT) return
        synchronized(stateLock) {
            lastServerSlot = slot
        }
    }

    fun onOutgoingSlot(slot: Int): SlotDecision = synchronized(stateLock) {
        if (!isRuleActive(HygieneRule.DEDUP_SLOT)) {
            if (slot in MIN_HOTBAR_SLOT..MAX_HOTBAR_SLOT) {
                lastServerSlot = slot
            }
            return@synchronized SlotDecision.Allow
        }

        if (slot !in MIN_HOTBAR_SLOT..MAX_HOTBAR_SLOT) {
            val clamped = slot.coerceIn(MIN_HOTBAR_SLOT, MAX_HOTBAR_SLOT)
            dedupSlotCounter.incrementAndGet()
            if (clamped == lastServerSlot) {
                return@synchronized SlotDecision.CancelDuplicate
            }
            lastServerSlot = clamped
            return@synchronized SlotDecision.Clamp(clamped)
        }

        if (slot == lastServerSlot) {
            dedupSlotCounter.incrementAndGet()
            return@synchronized SlotDecision.CancelDuplicate
        }
        lastServerSlot = slot
        SlotDecision.Allow
    }

    // --- Rule 2: ROTATION_SANITIZER ---

    fun onIncomingRotation(
        yaw: Float,
        pitch: Float,
        isRelativeYaw: Boolean = false,
        isRelativePitch: Boolean = false
    ) {
        synchronized(stateLock) {
            if (yaw.isFinite()) {
                lastSentYaw = if (isRelativeYaw) (lastSentYaw ?: 0.0f) + yaw else yaw
            }
            if (pitch.isFinite()) {
                val nextPitch = if (isRelativePitch) (lastSentPitch ?: 0.0f) + pitch else pitch
                lastSentPitch = nextPitch.coerceIn(MIN_PITCH, MAX_PITCH)
            }
        }
    }

    fun onOutgoingRotation(
        yaw: Float,
        pitch: Float,
        mouseSensitivity: Float,
        hasPos: Boolean = true
    ): SanitizedRotation = synchronized(stateLock) {
        val isTeleportConfirm = lastMoveWasTeleportConfirm
        lastMoveWasTeleportConfirm = false
        if (!isRuleActive(HygieneRule.ROTATION_SANITIZER)) {
            recordRawRotationLocked(yaw, pitch)
            return@synchronized SanitizedRotation(yaw, pitch, modified = false)
        }

        val applyGcd = !isTeleportConfirm &&
            AntiCheatProfileRules.planFor(activeProfile, strictness).strictGcdRotations
        val result = sanitizeRotation(
            yaw = yaw,
            pitch = pitch,
            prevYaw = lastSentYaw ?: finiteOrZero(yaw),
            prevPitch = lastSentPitch ?: finiteOrZero(pitch).coerceIn(MIN_PITCH, MAX_PITCH),
            mouseSensitivity = mouseSensitivity,
            applyGcd = applyGcd,
            hasPos = hasPos
        )
        lastSentYaw = result.yaw
        lastSentPitch = result.pitch
        if (result.modified) {
            rotationSanitizedCounter.incrementAndGet()
        }
        result
    }

    private fun recordRawRotationLocked(yaw: Float, pitch: Float) {
        if (yaw.isFinite()) lastSentYaw = yaw
        if (pitch.isFinite()) lastSentPitch = pitch.coerceIn(MIN_PITCH, MAX_PITCH)
    }

    private fun finiteOrZero(value: Float): Float = if (value.isFinite()) value else 0.0f

    // --- Rule 3: ACTION_ORDER_GUARD ---

    fun onOutgoingStateCommand(command: StateCommand): PacketDecision = synchronized(stateLock) {
        if (!isRuleActive(HygieneRule.ACTION_ORDER_GUARD)) {
            updateStateWithoutCancel(command)
            return@synchronized PacketDecision.ALLOW
        }

        val duplicate = when (command) {
            StateCommand.START_SPRINTING -> serverSprinting == true
            StateCommand.STOP_SPRINTING -> serverSprinting == false
            StateCommand.START_SNEAKING -> serverSneaking == true
            StateCommand.STOP_SNEAKING -> serverSneaking == false
        }
        if (duplicate) {
            dedupedStateCounter.incrementAndGet()
            return@synchronized PacketDecision.CANCEL
        }
        updateStateWithoutCancel(command)
        PacketDecision.ALLOW
    }

    fun onOutgoingPlayerInput(input: PlayerInputSnapshot): PacketDecision = synchronized(stateLock) {
        if (!isRuleActive(HygieneRule.ACTION_ORDER_GUARD)) {
            lastInputState = input
            serverSneaking = input.shift
            return@synchronized PacketDecision.ALLOW
        }

        if (input == lastInputState) {
            dedupedStateCounter.incrementAndGet()
            return@synchronized PacketDecision.CANCEL
        }
        lastInputState = input
        serverSneaking = input.shift
        PacketDecision.ALLOW
    }

    fun isLegacySwingOrderActive(isOlderThanOrEqual18: Boolean): Boolean =
        isRuleActive(HygieneRule.ACTION_ORDER_GUARD) &&
            !isOlderThanOrEqual18 &&
            AntiCheatProfileRules.planFor(activeProfile, strictness).legacySwingOrder

    fun onOutgoingInteraction(isOlderThanOrEqual18: Boolean): InteractionDecision = synchronized(stateLock) {
        if (!isLegacySwingOrderActive(isOlderThanOrEqual18)) {
            lastOutgoingWasSwing = false
            return@synchronized InteractionDecision.ALLOW
        }
        if (!lastOutgoingWasSwing) {
            suppressNextSwing = true
            lastOutgoingWasSwing = false
            fixedSwingOrderCounter.incrementAndGet()
            return@synchronized InteractionDecision.PREPEND_SWING_THEN_ALLOW
        }
        lastOutgoingWasSwing = false
        InteractionDecision.ALLOW
    }

    fun onOutgoingSwing(isOlderThanOrEqual18: Boolean): PacketDecision = synchronized(stateLock) {
        if (sendingSyntheticSwing.get()) {
            return@synchronized PacketDecision.ALLOW
        }
        if (!isLegacySwingOrderActive(isOlderThanOrEqual18)) {
            lastOutgoingWasSwing = true
            return@synchronized PacketDecision.ALLOW
        }
        if (suppressNextSwing) {
            suppressNextSwing = false
            lastOutgoingWasSwing = false
            return@synchronized PacketDecision.CANCEL
        }
        lastOutgoingWasSwing = true
        PacketDecision.ALLOW
    }

    fun onOtherOutgoingPacket() {
        synchronized(stateLock) {
            lastOutgoingWasSwing = false
        }
    }

    fun withSyntheticSwingGuard(block: () -> Unit) {
        val previous = sendingSyntheticSwing.get()
        sendingSyntheticSwing.set(true)
        try {
            block()
        } finally {
            sendingSyntheticSwing.set(previous)
        }
    }

    // --- Rule 4: SETBACK_SETTLE ---

    fun onRealSetback(settleTicks: Int = config.settleTicks) {
        if (!isRuleActive(HygieneRule.SETBACK_SETTLE)) return
        val clamped = settleTicks.coerceIn(MIN_SETTLE_TICKS, MAX_SETTLE_TICKS)
        synchronized(stateLock) {
            settleTicksRemaining = maxOf(settleTicksRemaining, clamped)
            movePacketsThisTick = 0
        }
        setbackSettleCounter.incrementAndGet()
    }

    fun onGameTick() {
        synchronized(stateLock) {
            suppressNextSwing = false
            movePacketsThisTick = 0
            expectingTeleportMoveConfirm = false
            lastMoveWasTeleportConfirm = false
            if (settleTicksRemaining > 0) {
                settleTicksRemaining--
            }
        }
    }

    /**
     * Resets per-tick transient counters at the start of a tick without decrementing [settleTicksRemaining],
     * allowing a newly opened `settleTicks = N` window to protect all `N` full ticks.
     */
    internal fun resetPerTickCountersOnly() {
        synchronized(stateLock) {
            suppressNextSwing = false
            movePacketsThisTick = 0
            expectingTeleportMoveConfirm = false
            lastMoveWasTeleportConfirm = false
        }
    }

    fun evaluateSettlePacket(kind: OutgoingPacketKind): PacketDecision = synchronized(stateLock) {
        when (kind) {
            OutgoingPacketKind.TELEPORT_CONFIRM -> {
                expectingTeleportMoveConfirm = true
                PacketDecision.ALLOW
            }
            // SPRINT_START is intentionally NEVER cancelled during settle: cancelling it would leave
            // vanilla LocalPlayer.wasSprinting=true while the server thinks sprinting=false.
            OutgoingPacketKind.PONG,
            OutgoingPacketKind.KEEP_ALIVE,
            OutgoingPacketKind.SPRINT_START,
            OutgoingPacketKind.OTHER -> PacketDecision.ALLOW
            OutgoingPacketKind.MOVE_PLAYER -> evaluateSettleMoveLocked()
        }
    }

    // --- Rule 5: TIMER_BUDGET_GUARD ---

    /**
     * Non-counting live timer ceiling for hot-path reads (e.g. [Timer.timerSpeed]).
     * Returns `null` when no ceiling applies (Adapt OFF, rule disabled, or uncapped profile).
     */
    fun currentTimerCeiling(): Float? {
        if (!adaptEnabled) return null
        if (isSettling) return SETTLE_TIMER_CEILING
        if (!isRuleActive(HygieneRule.TIMER_BUDGET_GUARD)) return null
        val ceiling = AntiCheatProfileRules.planFor(activeProfile, strictness).timerCeiling
        return ceiling.takeIf { it < AntiCheatProfileRules.UNCAPPED_TIMER - TIMER_EPSILON }
    }

    fun effectiveTimerCeiling(): Float = currentTimerCeiling() ?: AntiCheatProfileRules.UNCAPPED_TIMER

    fun clampTimerSpeed(requestedSpeed: Float): Float {
        if (!requestedSpeed.isFinite()) return SETTLE_TIMER_CEILING
        val ceiling = currentTimerCeiling() ?: return requestedSpeed
        if (requestedSpeed > ceiling + TIMER_EPSILON) {
            timerClampedCounter.incrementAndGet()
            return ceiling
        }
        return requestedSpeed
    }

    // --- Stats & Lifecycle ---

    fun snapshotStats(): HygieneStats = HygieneStats(
        dedupSlotCount = dedupSlotCounter.get(),
        rotationSanitizedCount = rotationSanitizedCounter.get(),
        actionOrderCount = dedupedStateCounter.get() + fixedSwingOrderCounter.get(),
        setbackSettleCount = setbackSettleCounter.get(),
        timerClampedCount = timerClampedCounter.get()
    )

    fun resetStats() {
        dedupSlotCounter.set(0L)
        rotationSanitizedCounter.set(0L)
        dedupedStateCounter.set(0L)
        fixedSwingOrderCounter.set(0L)
        setbackSettleCounter.set(0L)
        timerClampedCounter.set(0L)
    }

    fun resetSession() {
        synchronized(stateLock) {
            lastServerSlot = null
            lastSentYaw = null
            lastSentPitch = null
            serverSprinting = null
            serverSneaking = null
            lastInputState = null
            lastOutgoingWasSwing = false
            suppressNextSwing = false
            settleTicksRemaining = 0
            movePacketsThisTick = 0
            expectingTeleportMoveConfirm = false
            lastMoveWasTeleportConfirm = false
        }
        sendingSyntheticSwing.set(false)
    }

    private fun updateStateWithoutCancel(command: StateCommand) {
        when (command) {
            StateCommand.START_SPRINTING -> serverSprinting = true
            StateCommand.STOP_SPRINTING -> serverSprinting = false
            StateCommand.START_SNEAKING -> serverSneaking = true
            StateCommand.STOP_SNEAKING -> serverSneaking = false
        }
    }

    private fun evaluateSettleMoveLocked(): PacketDecision {
        if (expectingTeleportMoveConfirm) {
            expectingTeleportMoveConfirm = false
            lastMoveWasTeleportConfirm = true
            return PacketDecision.ALLOW
        }
        lastMoveWasTeleportConfirm = false
        if (settleTicksRemaining <= 0 || !isRuleActive(HygieneRule.SETBACK_SETTLE)) {
            return PacketDecision.ALLOW
        }
        movePacketsThisTick++
        if (movePacketsThisTick > 1) {
            setbackSettleCounter.incrementAndGet()
            return PacketDecision.CANCEL
        }
        return PacketDecision.ALLOW
    }

    companion object {
        const val MIN_HOTBAR_SLOT: Int = 0
        const val MAX_HOTBAR_SLOT: Int = 8
        const val MIN_SETTLE_TICKS: Int = 1
        const val MAX_SETTLE_TICKS: Int = 8
        private const val MIN_PITCH: Float = -90.0f
        private const val MAX_PITCH: Float = 90.0f
        private const val SETTLE_TIMER_CEILING: Float = 1.0f
        private const val TIMER_EPSILON: Float = 1e-4f
        private const val ROTATION_EPSILON: Float = 1e-5f
        private const val MIN_GCD: Double = 1e-6

        /**
         * Wraps an angle in degrees into `[-180.0, 180.0)`, matching `Mth.wrapDegrees`.
         */
        fun wrapDegrees(degrees: Double): Double {
            if (!degrees.isFinite()) return 0.0
            var wrapped = degrees % 360.0
            if (wrapped >= 180.0) wrapped -= 360.0
            if (wrapped < -180.0) wrapped += 360.0
            return wrapped
        }

        /**
         * Exact Minecraft mouse sensitivity GCD (`f = sens * 0.6 + 0.2; gcd = f^3 * 1.2`).
         */
        fun computeRotationGcd(mouseSensitivity: Float): Double {
            val sens = if (mouseSensitivity.isFinite()) {
                mouseSensitivity.coerceIn(0.0f, 1.0f).toDouble()
            } else {
                0.5
            }
            val f = sens * 0.6 + 0.2
            return f * f * f * 1.2
        }

        /**
         * Pure rotation sanitizer: enforces finite values, strict `[-90, 90]` pitch bounds,
         * shortest-arc `±180°` yaw delta wrapping, optional Minecraft mouse-sensitivity GCD
         * quantization, and sub-GCD `Rot`-only (`!hasPos`) duplicate-look prevention.
         */
        fun sanitizeRotation(
            yaw: Float,
            pitch: Float,
            prevYaw: Float,
            prevPitch: Float,
            mouseSensitivity: Float,
            applyGcd: Boolean,
            hasPos: Boolean = true
        ): SanitizedRotation {
            val safePrevYaw = if (prevYaw.isFinite()) prevYaw else 0.0f
            val safePrevPitch = if (prevPitch.isFinite()) prevPitch.coerceIn(MIN_PITCH, MAX_PITCH) else 0.0f

            var outYaw = if (yaw.isFinite()) yaw else safePrevYaw
            var outPitch = (if (pitch.isFinite()) pitch else safePrevPitch).coerceIn(MIN_PITCH, MAX_PITCH)

            if (applyGcd) {
                val gcd = computeRotationGcd(mouseSensitivity)
                if (gcd > MIN_GCD && gcd.isFinite()) {
                    val quantized = quantizeWithGuard(
                        targetYaw = outYaw,
                        targetPitch = outPitch,
                        prevYaw = safePrevYaw,
                        prevPitch = safePrevPitch,
                        gcd = gcd,
                        hasPos = hasPos
                    )
                    outYaw = quantized.first
                    outPitch = quantized.second
                }
            }

            if (!outYaw.isFinite()) outYaw = safePrevYaw
            if (!outPitch.isFinite()) outPitch = safePrevPitch
            outPitch = outPitch.coerceIn(MIN_PITCH, MAX_PITCH)

            val modified = !yaw.isFinite() ||
                !pitch.isFinite() ||
                abs(outYaw - yaw) > ROTATION_EPSILON ||
                abs(outPitch - pitch) > ROTATION_EPSILON

            return SanitizedRotation(outYaw, outPitch, modified)
        }

        private fun quantizeWithGuard(
            targetYaw: Float,
            targetPitch: Float,
            prevYaw: Float,
            prevPitch: Float,
            gcd: Double,
            hasPos: Boolean
        ): Pair<Float, Float> {
            val rawYawDelta = wrapDegrees((targetYaw - prevYaw).toDouble())
            val rawPitchDelta = (targetPitch - prevPitch).toDouble()

            var qYawDelta = round(rawYawDelta / gcd) * gcd
            var qPitchDelta = boundedPitchDelta(rawPitchDelta, prevPitch.toDouble(), gcd)

            val rawMoved = abs(rawYawDelta) > ROTATION_EPSILON || abs(rawPitchDelta) > ROTATION_EPSILON
            val collapsedToZero = abs(qYawDelta) <= ROTATION_EPSILON && abs(qPitchDelta) <= ROTATION_EPSILON

            if (!hasPos && rawMoved && collapsedToZero) {
                val stepped = stepSubGcdRotation(rawYawDelta, rawPitchDelta, prevPitch.toDouble(), gcd)
                qYawDelta = stepped.first
                qPitchDelta = stepped.second
            }

            val finalYaw = (prevYaw.toDouble() + qYawDelta).let { if (it.isFinite()) it.toFloat() else targetYaw }
            val finalPitch = (prevPitch.toDouble() + qPitchDelta).let {
                if (it.isFinite()) it.toFloat().coerceIn(MIN_PITCH, MAX_PITCH) else targetPitch
            }
            return finalYaw to finalPitch
        }

        private fun boundedPitchDelta(rawPitchDelta: Double, prevPitch: Double, gcd: Double): Double {
            if (!rawPitchDelta.isFinite()) return 0.0
            val snapped = prevPitch + round(rawPitchDelta / gcd) * gcd
            return when {
                snapped > MAX_PITCH -> floor((MAX_PITCH - prevPitch) / gcd) * gcd
                snapped < MIN_PITCH -> ceil((MIN_PITCH - prevPitch) / gcd) * gcd
                else -> snapped - prevPitch
            }
        }

        private fun stepSubGcdRotation(
            rawYawDelta: Double,
            rawPitchDelta: Double,
            prevPitch: Double,
            gcd: Double
        ): Pair<Double, Double> {
            if (abs(rawYawDelta) >= abs(rawPitchDelta) && abs(rawYawDelta) > ROTATION_EPSILON) {
                val step = if (rawYawDelta >= 0.0) gcd else -gcd
                return step to 0.0
            }
            val pitchStep = if (rawPitchDelta >= 0.0) gcd else -gcd
            val candidatePitch = prevPitch + pitchStep
            if (candidatePitch in MIN_PITCH.toDouble()..MAX_PITCH.toDouble()) {
                return 0.0 to pitchStep
            }
            val fallbackYawStep = if (rawYawDelta < 0.0) -gcd else gcd
            return fallbackYawStep to 0.0
        }
    }
}

/**
 * Runtime Approach C packet hygiene hook wiring [PacketHygieneEngine] into LiquidBounce's
 * packet and tick pipelines via an internal [EventListener] (keeping `@AddonApi` ABI untouched).
 */
object AntiCheatPacketHygiene {

    val engine: PacketHygieneEngine = PacketHygieneEngine()

    private val skipFirstTickAfterSetback: AtomicBoolean = AtomicBoolean(false)

    private val runtimeListener: EventListener by lazy { AntiCheatPacketHygieneListener }

    fun ensureInitialized() {
        // Accessing runtimeListener guarantees AntiCheatPacketHygieneListener has registered its hooks.
        runtimeListener.running
    }

    /**
     * Non-counting hot-path timer ceiling queried directly by [Timer.timerSpeed].
     */
    fun currentTimerCeiling(): Float? = engine.currentTimerCeiling()

    /**
     * Opens a post-setback recovery window covering `settleTicks` full game ticks and clears client
     * sprint cleanly when called on the client render thread.
     */
    fun onRealSetback(settleTicks: Int = engine.config.settleTicks) {
        engine.onRealSetback(settleTicks)
        if (engine.isSettling) {
            skipFirstTickAfterSetback.set(true)
        }
        val client = NullableBypass.mc()
        if (engine.shouldSuppressClientSprint() && client != null && client.isSameThread) {
            client.player?.isSprinting = false
        }
    }

    fun resetSession() {
        skipFirstTickAfterSetback.set(false)
        engine.resetSession()
    }

    fun resetStats() {
        engine.resetStats()
    }

    internal fun handleIncomingPacketEvent(event: PacketEvent) {
        when (val packet = event.packet) {
            is ClientboundSetHeldSlotPacket -> engine.onIncomingHeldSlot(packet.slot)
            is ClientboundPlayerPositionPacket -> engine.onIncomingRotation(
                yaw = packet.change.yRot,
                pitch = packet.change.xRot,
                isRelativeYaw = Relative.Y_ROT in packet.relatives,
                isRelativePitch = Relative.X_ROT in packet.relatives
            )
            is ClientboundPlayerRotationPacket -> engine.onIncomingRotation(
                yaw = packet.yRot,
                pitch = packet.xRot,
                isRelativeYaw = packet.relativeY,
                isRelativePitch = packet.relativeX
            )
        }
    }

    internal fun handleOutgoingPacketEvent(event: PacketEvent) {
        OutgoingPacketSanitizer.handle(event, engine)
    }

    internal fun handleGameTick() {
        // On the first GameTickEvent after a setback, keep the full settle window alive for tick 1
        // so settleTicks = N protects N full ticks instead of N - 1 ticks.
        if (skipFirstTickAfterSetback.getAndSet(false)) {
            engine.resetPerTickCountersOnly()
        } else {
            engine.onGameTick()
        }
        if (engine.shouldSuppressClientSprint() && inGame) {
            mc.player?.isSprinting = false
        }
        if (engine.adaptEnabled && inGame) {
            engine.clampTimerSpeed(Timer.rawTimerSpeed)
        }
    }
}

private object OutgoingPacketSanitizer {

    private val sendingSyntheticSlot: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }

    fun handle(event: PacketEvent, engine: PacketHygieneEngine) {
        when (val packet = event.packet) {
            is ServerboundAcceptTeleportationPacket -> {
                engine.evaluateSettlePacket(OutgoingPacketKind.TELEPORT_CONFIRM)
                engine.onOtherOutgoingPacket()
            }
            is ServerboundPongPacket -> {
                engine.evaluateSettlePacket(OutgoingPacketKind.PONG)
                engine.onOtherOutgoingPacket()
            }
            is ServerboundKeepAlivePacket -> {
                engine.evaluateSettlePacket(OutgoingPacketKind.KEEP_ALIVE)
                engine.onOtherOutgoingPacket()
            }
            is ServerboundSetCarriedItemPacket -> handleOutgoingSlotPacket(event, packet, engine)
            is ServerboundMovePlayerPacket -> handleOutgoingMovePacket(event, packet, engine)
            is ServerboundPlayerCommandPacket -> handleOutgoingCommandPacket(event, packet, engine)
            is ServerboundPlayerInputPacket -> handleOutgoingInputPacket(event, packet, engine)
            is ServerboundUseItemOnPacket -> handleLegacyInteraction(packet.hand, engine)
            is ServerboundInteractPacket, is ServerboundAttackPacket, is ServerboundSpectatorActionPacket ->
                handleLegacyInteraction(InteractionHand.MAIN_HAND, engine)
            is ServerboundSwingPacket -> {
                if (engine.onOutgoingSwing(isLegacyOrConservativeProtocol()) == PacketDecision.CANCEL) {
                    event.cancelEvent()
                }
            }
            else -> engine.onOtherOutgoingPacket()
        }
    }

    private fun handleOutgoingSlotPacket(
        event: PacketEvent,
        packet: ServerboundSetCarriedItemPacket,
        engine: PacketHygieneEngine
    ) {
        if (sendingSyntheticSlot.get()) return
        when (val decision = engine.onOutgoingSlot(packet.slot)) {
            SlotDecision.Allow -> Unit
            SlotDecision.CancelDuplicate -> event.cancelEvent()
            is SlotDecision.Clamp -> {
                event.cancelEvent()
                val previous = sendingSyntheticSlot.get()
                sendingSyntheticSlot.set(true)
                try {
                    mc.connection?.send(ServerboundSetCarriedItemPacket(decision.clampedSlot))
                } finally {
                    sendingSyntheticSlot.set(previous)
                }
            }
        }
        engine.onOtherOutgoingPacket()
    }

    private fun handleOutgoingMovePacket(
        event: PacketEvent,
        packet: ServerboundMovePlayerPacket,
        engine: PacketHygieneEngine
    ) {
        if (engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER) == PacketDecision.CANCEL) {
            event.cancelEvent()
            return
        }
        if (packet.hasRot) {
            val sensitivity = mc.options.sensitivity().get().toFloat()
            val sanitized = engine.onOutgoingRotation(
                yaw = packet.yRot,
                pitch = packet.xRot,
                mouseSensitivity = sensitivity,
                hasPos = packet.hasPos
            )
            if (sanitized.modified) {
                packet.yRot = sanitized.yaw
                packet.xRot = sanitized.pitch
            }
        }
        engine.onOtherOutgoingPacket()
    }

    private fun handleOutgoingCommandPacket(
        event: PacketEvent,
        packet: ServerboundPlayerCommandPacket,
        engine: PacketHygieneEngine
    ) {
        val cancelled = when (packet.action) {
            ServerboundPlayerCommandPacket.Action.START_SPRINTING ->
                engine.onOutgoingStateCommand(StateCommand.START_SPRINTING) == PacketDecision.CANCEL
            ServerboundPlayerCommandPacket.Action.STOP_SPRINTING ->
                engine.onOutgoingStateCommand(StateCommand.STOP_SPRINTING) == PacketDecision.CANCEL
            else -> false
        }
        if (cancelled) {
            event.cancelEvent()
            return
        }
        engine.onOtherOutgoingPacket()
    }

    private fun handleOutgoingInputPacket(
        event: PacketEvent,
        packet: ServerboundPlayerInputPacket,
        engine: PacketHygieneEngine
    ) {
        val raw = packet.input
        val snapshot = PlayerInputSnapshot(
            forward = raw.forward,
            backward = raw.backward,
            left = raw.left,
            right = raw.right,
            jump = raw.jump,
            shift = raw.shift,
            sprint = raw.sprint
        )
        if (engine.onOutgoingPlayerInput(snapshot) == PacketDecision.CANCEL) {
            event.cancelEvent()
            return
        }
        engine.onOtherOutgoingPacket()
    }

    private fun isLegacyOrConservativeProtocol(): Boolean =
        isOlderThanOrEqual1_8 || ModuleProtocolAutoAdapter.shouldUseConservativeInteractionOrder()

    private fun handleLegacyInteraction(hand: InteractionHand, engine: PacketHygieneEngine) {
        if (engine.onOutgoingInteraction(isLegacyOrConservativeProtocol()) == InteractionDecision.PREPEND_SWING_THEN_ALLOW) {
            engine.withSyntheticSwingGuard {
                mc.connection?.send(ServerboundSwingPacket(hand))
            }
        }
    }
}

private object AntiCheatPacketHygieneListener : EventListener {

    @Suppress("unused")
    private val incomingPacketHandler = handler<PacketEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { event ->
        if (event.origin == TransferOrigin.INCOMING) {
            AntiCheatPacketHygiene.handleIncomingPacketEvent(event)
        }
    }

    @Suppress("unused")
    private val outgoingPacketHandler = handler<PacketEvent>(priority = EventPriorityConvention.FINAL_DECISION) { event ->
        if (event.origin == TransferOrigin.OUTGOING && !event.isCancelled) {
            AntiCheatPacketHygiene.handleOutgoingPacketEvent(event)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = EventPriorityConvention.FINAL_DECISION) {
        AntiCheatPacketHygiene.handleGameTick()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        AntiCheatPacketHygiene.resetSession()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        AntiCheatPacketHygiene.resetSession()
    }
}
