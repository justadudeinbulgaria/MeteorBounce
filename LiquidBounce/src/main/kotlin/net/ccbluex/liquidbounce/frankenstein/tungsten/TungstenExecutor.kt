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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatPacketHygiene
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.aiming.features.processors.RotationProcessor
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.effect.MobEffects
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

enum class CombatArbitrationMode {
    NONE,
    CAMERA_LOCK_STRAFE,
    FULL_PAUSE,
}

enum class ActiveController {
    NONE,
    SURVIVAL_CONTROLLER,
    MPPI_CONTROLLER,
    BLOCK_MOVEMENT_CONTROLLER,
    YIELD_TO_BARITONE_INTERACTION,
}

data class TickExecutionDecision(
    val shouldOverrideInputs: Boolean,
    val controller: ActiveController,
    val lockYaw: Boolean,
    val triggersRenderThrottle: Boolean,
)

private val FULL_PAUSE_MODULE_BASES = setOf(
    "holesnap",
    "surround",
    "selftrap",
    "bedaura",
    "freecam",
    "pistonaura",
    "autoanchor",
    "anchoraura",
    "crystalaura",
    "thundercrystal",
    "scaffold",
)

private val CAMERA_LOCK_STRAFE_MODULE_BASES = setOf(
    "killaura",
    "killauralegit",
    "multiaura",
    "tpaura",
    "bowaimbot",
    "aimassist",
    "bowpop",
)

/**
 * Splits combat/aiming arbitration into stationary/eating [CombatArbitrationMode.FULL_PAUSE] vs
 * mobile crosshair-preserving [CombatArbitrationMode.CAMERA_LOCK_STRAFE] (§5.4).
 */
fun classifyCombatArbitration(
    activeModuleNames: Collection<String>,
    isEating: Boolean,
): CombatArbitrationMode {
    if (isEating) {
        return CombatArbitrationMode.FULL_PAUSE
    }
    var sawStrafe = false
    for (rawName in activeModuleNames) {
        val base = moduleBaseName(rawName)
        if (base in FULL_PAUSE_MODULE_BASES) {
            return CombatArbitrationMode.FULL_PAUSE
        }
        if (base in CAMERA_LOCK_STRAFE_MODULE_BASES) {
            sawStrafe = true
        }
    }
    return if (sawStrafe) CombatArbitrationMode.CAMERA_LOCK_STRAFE else CombatArbitrationMode.NONE
}

/**
 * Smooth linear per-tick rotation step processor using LiquidBounce's [Rotation.towardsLinear],
 * attached to [RotationTarget] whenever Anti-Cheat Active Adapt is enabled so Tungsten never
 * emits raw snap rotations against Grim/Intave/Polar/Vulcan rotation checks.
 *
 * Every intermediate stepped yaw/pitch delta is quantized to the player's vanilla mouse-sensitivity
 * GCD grid (`GrimAC AimProcessor` parity) AFTER `towardsLinear` clamping.
 */
@Suppress("MagicNumber")
internal class TungstenLinearRotationProcessor(
    val maxHorizontalSpeed: Float,
    val maxVerticalSpeed: Float,
    private val gcdStepProvider: () -> Float = TungstenExecutor::currentGcdStepDeg,
) : RotationProcessor {
    override fun process(
        rotationTarget: RotationTarget,
        currentRotation: Rotation,
        targetRotation: Rotation,
    ): Rotation {
        val gcd = gcdStepProvider()
        val next = if (currentRotation.isRotationDeltaCloseTo(targetRotation, 1e-4f)) {
            targetRotation
        } else {
            currentRotation.towardsLinear(targetRotation, maxHorizontalSpeed, maxVerticalSpeed)
        }
        return quantizeStepFrom(currentRotation, next, gcd)
    }

    private fun quantizeStepFrom(prev: Rotation, next: Rotation, gcd: Float): Rotation {
        val diff = prev.rotationDeltaTo(next)
        var qDYaw = TungstenExecutor.quantizeAngleDelta(diff.deltaYaw, gcd)
        var qDPitch = TungstenExecutor.quantizeAngleDelta(diff.deltaPitch, gcd)
        if (gcd > 1e-4f && abs(qDYaw) > maxHorizontalSpeed) {
            qDYaw -= sign(qDYaw) * gcd
        }
        if (gcd > 1e-4f && abs(qDPitch) > maxVerticalSpeed) {
            qDPitch -= sign(qDPitch) * gcd
        }
        val newYaw = prev.yaw + qDYaw
        val newPitch = (prev.pitch + qDPitch).coerceIn(-90.0f, 90.0f)
        return Rotation(newYaw, newPitch)
    }
}

/**
 * Single-owner tick input & GCD-quantized rotation arbiter for Unified `TungstenEngine`.
 *
 * Guarantees at most ONE controller (`MPPI_CONTROLLER` or `BLOCK_MOVEMENT_CONTROLLER`) writes
 * `MovementInputEvent` / `RotationManager` on any tick, never touching `player.setPosition()`
 * or `player.setDeltaMovement()`.
 */
@Suppress("MagicNumber", "LongParameterList", "TooManyFunctions")
internal object TungstenExecutor : EventListener {

    @Volatile
    var lastDecision: TickExecutionDecision = TickExecutionDecision(
        shouldOverrideInputs = false,
        controller = ActiveController.NONE,
        lockYaw = false,
        triggersRenderThrottle = false,
    )
        private set

    @Volatile
    private var activeMppiInput: NativeControlInput? = null

    @Volatile
    private var activeBlockTick: BlockMovementCommand? = null

    @Volatile
    private var desiredYaw: Float? = null

    @Volatile
    private var desiredPitch: Float? = null

    @Volatile
    private var latchedHeadingYaw: Float? = null

    @Volatile
    private var latchedHeadingPitch: Float? = null

    fun register() {
        // Touches EventListener singleton so handlers register on startup
    }

    internal fun isAntiCheatSettling(): Boolean =
        runCatching { AntiCheatPacketHygiene.engine.isSettling }.getOrDefault(false)

    internal fun isAntiCheatAdaptEnabled(): Boolean =
        runCatching {
            AntiCheatService.adaptEnabled || AntiCheatPacketHygiene.engine.adaptEnabled
        }.getOrDefault(false)

    internal fun currentAntiCheatStrictness(): AdaptStrictness =
        runCatching { AntiCheatService.strictness }.getOrDefault(AdaptStrictness.BALANCED)

    internal fun buildRotationTarget(
        yaw: Float,
        pitch: Float,
        smoothRotations: Boolean,
        strictness: AdaptStrictness = AdaptStrictness.BALANCED,
    ): RotationTarget {
        val processors = if (smoothRotations) {
            val (hSpeed, vSpeed) = when (strictness) {
                AdaptStrictness.CONSERVATIVE -> 28.0f to 22.0f
                AdaptStrictness.BALANCED -> 42.0f to 34.0f
                AdaptStrictness.ANARCHY_LOOSE -> 65.0f to 50.0f
            }
            listOf(TungstenLinearRotationProcessor(hSpeed, vSpeed))
        } else {
            emptyList()
        }
        return RotationTarget(
            rotation = Rotation(yaw, pitch),
            processors = processors,
            ticksUntilReset = 2,
            resetThreshold = 1.5f,
            movementCorrection = MovementCorrection.CHANGE_LOOK,
        )
    }

    private val idleDecision = TickExecutionDecision(
        shouldOverrideInputs = false,
        controller = ActiveController.NONE,
        lockYaw = false,
        triggersRenderThrottle = false,
    )

    @Suppress("LongParameterList", "ComplexCondition", "ReturnCount")
    fun evaluateTickDecision(
        automationTaskActive: Boolean,
        idleProjectileDodge: Boolean,
        incomingProjectileThreat: Boolean,
        hasBlockMovementStep: Boolean,
        baritoneStationaryInteraction: Boolean,
        combatMode: CombatArbitrationMode,
        arbiterPaused: Boolean,
        yieldingNoRouteFallback: Boolean = false,
        survivalDirectiveActive: Boolean = false,
        pauseOwnedOnlyBySurvival: Boolean = false,
        safeguardTripped: Boolean = false,
        isEating: Boolean = false,
    ): TickExecutionDecision {
        if (safeguardTripped) return idleDecision
        if (survivalDirectiveActive && !isEating && (!arbiterPaused || pauseOwnedOnlyBySurvival)) {
            return TickExecutionDecision(
                shouldOverrideInputs = true,
                controller = ActiveController.SURVIVAL_CONTROLLER,
                lockYaw = false,
                triggersRenderThrottle = false,
            )
        }
        return when {
            arbiterPaused || combatMode == CombatArbitrationMode.FULL_PAUSE -> idleDecision
            !automationTaskActive -> if (idleProjectileDodge && incomingProjectileThreat) {
                TickExecutionDecision(
                    shouldOverrideInputs = true,
                    controller = ActiveController.MPPI_CONTROLLER,
                    lockYaw = true,
                    triggersRenderThrottle = false,
                )
            } else {
                idleDecision
            }
            yieldingNoRouteFallback -> idleDecision
            baritoneStationaryInteraction -> TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.YIELD_TO_BARITONE_INTERACTION,
                lockYaw = false,
                triggersRenderThrottle = true,
            )
            else -> TickExecutionDecision(
                shouldOverrideInputs = true,
                controller = if (hasBlockMovementStep) {
                    ActiveController.BLOCK_MOVEMENT_CONTROLLER
                } else {
                    ActiveController.MPPI_CONTROLLER
                },
                lockYaw = combatMode == CombatArbitrationMode.CAMERA_LOCK_STRAFE,
                triggersRenderThrottle = true,
            )
        }
    }

    fun currentGcdStepDeg(): Float {
        val sens = runCatching { mc.options.sensitivity().get() }.getOrDefault(0.5)
        val f = sens * 0.6 + 0.2
        val gcd = f * f * f * 8.0 * 0.15
        return gcd.toFloat().coerceIn(0.009f, 2.5f)
    }

    fun quantizeAngleDelta(deltaDeg: Float, stepDeg: Float): Float {
        if (!deltaDeg.isFinite() || !stepDeg.isFinite() || stepDeg <= 1e-4f) return 0f
        val steps = deltaDeg / stepDeg
        if (!steps.isFinite()) return 0f
        return steps.roundToInt() * stepDeg
    }

    internal val hasActiveSyntheticOutputs: Boolean
        get() = activeMppiInput != null || activeBlockTick != null || desiredYaw != null || desiredPitch != null

    internal fun clearOutputs() {
        activeMppiInput = null
        activeBlockTick = null
        desiredYaw = null
        desiredPitch = null
        latchedHeadingYaw = null
        latchedHeadingPitch = null
    }

    @Suppress("LongParameterList", "CognitiveComplexMethod", "ReturnCount")
    internal fun resolveMppiCameraTarget(
        lockYaw: Boolean,
        yawDelta: Float,
        pitchDelta: Float,
        baseYaw: Float,
        basePitch: Float,
        rawPlayerYaw: Float,
        rawPlayerPitch: Float,
        latchedYaw: Float?,
        gcdStepDeg: Float,
        inWater: Boolean = false,
        latchedPitch: Float? = null,
    ): Pair<Float, Float>? {
        if (lockYaw) return null
        val dYaw = quantizeAngleDelta(yawDelta, gcdStepDeg)
        val dPitch = quantizeAngleDelta(pitchDelta, gcdStepDeg)
        val hasYawTurn = kotlin.math.abs(dYaw) >= 0.15f
        val hasPitchTurn = kotlin.math.abs(dPitch) >= 0.15f
        val yawSettling = latchedYaw != null && kotlin.math.abs(wrapDegrees(latchedYaw - rawPlayerYaw)) > 0.45f
        val pitchSettling = inWater && latchedPitch != null && kotlin.math.abs(latchedPitch - rawPlayerPitch) > 0.45f
        val targetYaw = when {
            hasYawTurn -> baseYaw + dYaw
            hasPitchTurn -> baseYaw
            latchedYaw != null && yawSettling -> latchedYaw
            pitchSettling -> latchedYaw ?: baseYaw
            else -> return null
        }
        val targetPitch = when {
            hasPitchTurn -> (basePitch + dPitch).coerceIn(-89.0f, 89.0f)
            inWater -> (latchedPitch ?: basePitch).coerceIn(-89.0f, 89.0f)
            else -> rawPlayerPitch.coerceIn(-89.0f, 89.0f)
        }
        return targetYaw to targetPitch
    }

    internal fun publishMppiStep(
        decision: TickExecutionDecision,
        control: NativeControlInput,
        baseYaw: Float,
        basePitch: Float,
        inWater: Boolean = false,
        overrideAim: Pair<Float, Float>? = null,
    ) {
        lastDecision = decision
        activeBlockTick = null
        activeMppiInput = control
        val gcd = currentGcdStepDeg()
        if (overrideAim != null && !decision.lockYaw) {
            val wrapped = wrapDegrees(overrideAim.first - baseYaw)
            desiredYaw = baseYaw + quantizeAngleDelta(wrapped, gcd)
            desiredPitch = (basePitch + quantizeAngleDelta(overrideAim.second - basePitch, gcd)).coerceIn(-89.0f, 89.0f)
            latchedHeadingYaw = desiredYaw
            latchedHeadingPitch = if (inWater) desiredPitch else null
            return
        }
        val p = NullableBypass.mc()?.player
        val rawYaw = p?.yRot ?: baseYaw
        val rawPitch = p?.xRot ?: basePitch
        val target = resolveMppiCameraTarget(
            lockYaw = decision.lockYaw,
            yawDelta = control.yawDelta,
            pitchDelta = control.pitchDelta,
            baseYaw = baseYaw,
            basePitch = basePitch,
            rawPlayerYaw = rawYaw,
            rawPlayerPitch = rawPitch,
            latchedYaw = latchedHeadingYaw,
            gcdStepDeg = gcd,
            inWater = inWater,
            latchedPitch = if (inWater) latchedHeadingPitch else null,
        )
        if (target == null) {
            desiredYaw = null
            desiredPitch = null
            latchedHeadingYaw = null
            latchedHeadingPitch = null
        } else {
            desiredYaw = target.first
            desiredPitch = target.second
            latchedHeadingYaw = target.first
            latchedHeadingPitch = if (inWater) target.second else null
        }
    }

    internal fun publishBlockMovementStep(
        decision: TickExecutionDecision,
        stepTick: BlockMovementCommand,
        baseYaw: Float,
        basePitch: Float,
    ) {
        lastDecision = decision
        activeMppiInput = null
        activeBlockTick = stepTick
        if (decision.lockYaw) {
            desiredYaw = null
            desiredPitch = null
        } else {
            val gcd = currentGcdStepDeg()
            val rawYaw = stepTick.targetYaw
            val rawPitch = stepTick.targetPitch
            desiredYaw = if (rawYaw != null) {
                val wrapped = wrapDegrees(rawYaw - baseYaw)
                baseYaw + quantizeAngleDelta(wrapped, gcd)
            } else {
                null
            }
            desiredPitch = if (rawPitch != null) {
                (basePitch + quantizeAngleDelta(rawPitch - basePitch, gcd)).coerceIn(-89.0f, 89.0f)
            } else {
                basePitch
            }
        }
    }

    internal fun publishIdleOrYield(decision: TickExecutionDecision) {
        lastDecision = decision
        clearOutputs()
    }

    /**
     * Converts native C++/Metal `ControlInput` axes (`forward`: `+1/-1`, `strafe`: `-1 = left, +1 = right`
     * per `PlayerPhysics.cpp:345-346` & `BoatPhysics.cpp:44-45`) into Mojmap [DirectionalInput].
     */
    fun toDirectionalInput(forward: Int, strafe: Int): DirectionalInput = DirectionalInput(
        forwards = forward > 0,
        backwards = forward < 0,
        left = strafe < 0,
        right = strafe > 0,
    )

    private fun isControllerSuppressed(dec: TickExecutionDecision): Boolean =
        !dec.shouldOverrideInputs ||
            (dec.controller != ActiveController.SURVIVAL_CONTROLLER && TungstenEngine.isYieldingNoRouteFallback)

    private fun checkStaleWatchdog(): Boolean {
        if (!hasActiveSyntheticOutputs) return false
        return TungstenEngine.checkExecutorWatchdog()
    }

    private fun desiredSprintState(): Boolean? {
        val dec = lastDecision
        if (isControllerSuppressed(dec)) return null
        return when (dec.controller) {
            ActiveController.SURVIVAL_CONTROLLER, ActiveController.MPPI_CONTROLLER -> {
                val ctrl = activeMppiInput ?: return null
                ctrl.sprint && ctrl.forward > 0 && !ctrl.sneak
            }
            ActiveController.BLOCK_MOVEMENT_CONTROLLER -> {
                val tick = activeBlockTick ?: return null
                tick.sprint && tick.forward > 0 && !tick.sneak
            }
            ActiveController.NONE, ActiveController.YIELD_TO_BARITONE_INTERACTION -> null
        }
    }

    @Suppress("unused")
    private val movementInputHandler = handler<MovementInputEvent> { event ->
        if (checkStaleWatchdog()) return@handler
        val dec = lastDecision
        if (isControllerSuppressed(dec)) return@handler
        when (dec.controller) {
            ActiveController.SURVIVAL_CONTROLLER, ActiveController.MPPI_CONTROLLER -> {
                val ctrl = activeMppiInput ?: return@handler
                event.directionalInput = toDirectionalInput(ctrl.forward, ctrl.strafe)
                event.jump = ctrl.jump
                event.sneak = ctrl.sneak
            }
            ActiveController.BLOCK_MOVEMENT_CONTROLLER -> {
                val tick = activeBlockTick ?: return@handler
                event.directionalInput = toDirectionalInput(tick.forward, tick.strafe)
                event.jump = tick.jump
                event.sneak = tick.sneak
            }
            ActiveController.NONE, ActiveController.YIELD_TO_BARITONE_INTERACTION -> Unit
        }
    }

    internal fun resolveSprintOverride(
        source: SprintEvent.Source,
        wantSprint: Boolean?,
        forwards: Boolean,
        canSprintVanilla: Boolean,
        isSettling: Boolean = false,
    ): Boolean? {
        val desired = wantSprint ?: return null
        return when (source) {
            SprintEvent.Source.INPUT, SprintEvent.Source.MOVEMENT_TICK -> {
                desired && forwards && canSprintVanilla && !isSettling
            }
            SprintEvent.Source.NETWORK -> null
        }
    }

    private fun canPlayerSprintVanilla(p: LocalPlayer?): Boolean {
        if (p == null) return true
        val postureOk = !p.isShiftKeyDown && !p.horizontalCollision && !p.isUsingItem
        val foodOk = p.foodData.foodLevel > 6 || p.abilities.mayfly
        val effectAndFluidOk = !p.hasEffect(MobEffects.BLINDNESS) && (!p.isInWater || p.isUnderWater)
        return postureOk && foodOk && effectAndFluidOk
    }

    @Suppress("unused")
    private val sprintHandler = handler<SprintEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (checkStaleWatchdog()) return@handler
        val dec = lastDecision
        if (isControllerSuppressed(dec)) return@handler
        val resolved = resolveSprintOverride(
            source = event.source,
            wantSprint = desiredSprintState(),
            forwards = event.directionalInput.forwards,
            canSprintVanilla = canPlayerSprintVanilla(mc.player),
            isSettling = isAntiCheatSettling(),
        ) ?: return@handler
        event.sprint = resolved
    }

    @Suppress("unused")
    private val rotationHandler = handler<RotationUpdateEvent> {
        if (checkStaleWatchdog()) return@handler
        val dec = lastDecision
        if (isControllerSuppressed(dec) || dec.lockYaw) return@handler
        val yaw = desiredYaw ?: return@handler
        val pitch = desiredPitch ?: 0f
        val priority = if (dec.controller == ActiveController.SURVIVAL_CONTROLLER) {
            Priority.IMPORTANT_FOR_PLAYER_LIFE
        } else {
            Priority.IMPORTANT_FOR_USAGE_3
        }
        RotationManager.setRotationTarget(
            buildRotationTarget(
                yaw = yaw,
                pitch = pitch,
                smoothRotations = isAntiCheatAdaptEnabled(),
                strictness = currentAntiCheatStrictness(),
            ),
            priority,
            ModuleBaritone,
        )
    }

    private fun wrapDegrees(deg: Float): Float {
        var d = deg % 360.0f
        if (d >= 180.0f) d -= 360.0f
        if (d < -180.0f) d += 360.0f
        return d
    }
}
