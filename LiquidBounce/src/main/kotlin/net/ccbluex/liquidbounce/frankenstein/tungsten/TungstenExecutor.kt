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
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import kotlin.math.roundToInt

enum class CombatArbitrationMode {
    NONE,
    CAMERA_LOCK_STRAFE,
    FULL_PAUSE,
}

enum class ActiveController {
    NONE,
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

    fun register() {
        // Touches EventListener singleton so handlers register on startup
    }

    fun evaluateTickDecision(
        automationTaskActive: Boolean,
        idleProjectileDodge: Boolean,
        incomingProjectileThreat: Boolean,
        hasBlockMovementStep: Boolean,
        baritoneStationaryInteraction: Boolean,
        combatMode: CombatArbitrationMode,
        arbiterPaused: Boolean,
    ): TickExecutionDecision {
        if (arbiterPaused || combatMode == CombatArbitrationMode.FULL_PAUSE) {
            return TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            )
        }
        if (!automationTaskActive) {
            return if (idleProjectileDodge && incomingProjectileThreat) {
                TickExecutionDecision(
                    shouldOverrideInputs = true,
                    controller = ActiveController.MPPI_CONTROLLER,
                    lockYaw = true,
                    triggersRenderThrottle = false,
                )
            } else {
                TickExecutionDecision(
                    shouldOverrideInputs = false,
                    controller = ActiveController.NONE,
                    lockYaw = false,
                    triggersRenderThrottle = false,
                )
            }
        }
        if (baritoneStationaryInteraction) {
            return TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.YIELD_TO_BARITONE_INTERACTION,
                lockYaw = false,
                triggersRenderThrottle = true,
            )
        }
        val lockYaw = combatMode == CombatArbitrationMode.CAMERA_LOCK_STRAFE
        val controller = if (hasBlockMovementStep) {
            ActiveController.BLOCK_MOVEMENT_CONTROLLER
        } else {
            ActiveController.MPPI_CONTROLLER
        }
        return TickExecutionDecision(
            shouldOverrideInputs = true,
            controller = controller,
            lockYaw = lockYaw,
            triggersRenderThrottle = true,
        )
    }

    fun currentGcdStepDeg(): Float {
        val sens = runCatching { mc.options.sensitivity().get() }.getOrDefault(0.5)
        val f = sens * 0.6 + 0.2
        val gcd = f * f * f * 8.0 * 0.15
        return gcd.toFloat().coerceIn(0.01f, 2.5f)
    }

    fun quantizeAngleDelta(deltaDeg: Float, stepDeg: Float): Float {
        if (stepDeg <= 1e-4f) return deltaDeg
        return (deltaDeg / stepDeg).roundToInt() * stepDeg
    }

    internal fun clearOutputs() {
        activeMppiInput = null
        activeBlockTick = null
        desiredYaw = null
        desiredPitch = null
        latchedHeadingYaw = null
    }

    @Suppress("LongParameterList")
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
    ): Pair<Float, Float>? {
        if (lockYaw) return null
        val dYaw = quantizeAngleDelta(yawDelta, gcdStepDeg)
        val dPitch = quantizeAngleDelta(pitchDelta, gcdStepDeg)
        val hasNewTurn = kotlin.math.abs(dYaw) >= 0.15f || kotlin.math.abs(dPitch) >= 0.15f
        val targetYaw = when {
            hasNewTurn -> baseYaw + dYaw
            latchedYaw != null && kotlin.math.abs(wrapDegrees(latchedYaw - rawPlayerYaw)) > 0.45f -> latchedYaw
            else -> return null
        }
        val targetPitch = if (kotlin.math.abs(dPitch) >= 0.15f) {
            (basePitch + dPitch).coerceIn(-89.0f, 89.0f)
        } else {
            rawPlayerPitch.coerceIn(-89.0f, 89.0f)
        }
        return targetYaw to targetPitch
    }

    internal fun publishMppiStep(
        decision: TickExecutionDecision,
        control: NativeControlInput,
        baseYaw: Float,
        basePitch: Float,
    ) {
        lastDecision = decision
        activeBlockTick = null
        activeMppiInput = control
        val p = mc.player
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
            gcdStepDeg = currentGcdStepDeg(),
        )
        if (target == null) {
            desiredYaw = null
            desiredPitch = null
            latchedHeadingYaw = null
        } else {
            desiredYaw = target.first
            desiredPitch = target.second
            latchedHeadingYaw = target.first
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

    private fun desiredSprintState(): Boolean? {
        val dec = lastDecision
        if (!dec.shouldOverrideInputs) return null
        return when (dec.controller) {
            ActiveController.MPPI_CONTROLLER -> {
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
        val dec = lastDecision
        if (!dec.shouldOverrideInputs) return@handler
        when (dec.controller) {
            ActiveController.MPPI_CONTROLLER -> {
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
    ): Boolean? {
        val desired = wantSprint ?: return null
        return when (source) {
            SprintEvent.Source.INPUT, SprintEvent.Source.MOVEMENT_TICK -> {
                desired && forwards && canSprintVanilla
            }
            SprintEvent.Source.NETWORK -> null
        }
    }

    @Suppress("unused")
    private val sprintHandler = handler<SprintEvent>(priority = CRITICAL_MODIFICATION) { event ->
        val p = mc.player
        val canSprintVanilla = p == null || (
            !p.isShiftKeyDown &&
                !p.horizontalCollision &&
                !p.isUsingItem &&
                (p.foodData.foodLevel > 6 || p.abilities.mayfly) &&
                (!p.isInWater || p.isUnderWater)
            )
        val resolved = resolveSprintOverride(
            source = event.source,
            wantSprint = desiredSprintState(),
            forwards = event.directionalInput.forwards,
            canSprintVanilla = canSprintVanilla,
        ) ?: return@handler
        event.sprint = resolved
    }

    @Suppress("unused")
    private val rotationHandler = handler<RotationUpdateEvent> {
        val dec = lastDecision
        if (!dec.shouldOverrideInputs || dec.lockYaw) return@handler
        val yaw = desiredYaw ?: return@handler
        val pitch = desiredPitch ?: 0f
        RotationManager.setRotationTarget(
            RotationTarget(
                Rotation(yaw, pitch),
                ticksUntilReset = 2,
                resetThreshold = 1.5f,
                movementCorrection = MovementCorrection.CHANGE_LOOK,
            ),
            Priority.IMPORTANT_FOR_USAGE_3,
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
