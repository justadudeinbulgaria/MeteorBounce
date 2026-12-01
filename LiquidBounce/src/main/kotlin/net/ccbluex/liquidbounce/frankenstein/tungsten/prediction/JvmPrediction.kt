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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.BallisticAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer.SimulatedPlayerInput
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** JVM side of the fallback paths (spec §7.1); null when the subject is gone. */
internal interface JvmPrediction {
    fun local(input: LocalInput, plan: ControlPlan, ticks: Int, reason: String): Trajectory?
    fun entity(observation: EntityObservation, model: EntityModel, ticks: Int, reason: String): Trajectory?
}

internal object GameJvmPrediction : JvmPrediction {

    override fun local(input: LocalInput, plan: ControlPlan, ticks: Int, reason: String): Trajectory? {
        mc.player ?: return null
        val inputs = inputSourceOf(plan, input.control)
        var held = inputs.inputs(0, 1)[0]
        val sim = SimulatedPlayer.fromClientPlayer(jvmInput(held))
        sim.yRot = input.yaw
        return record(sim, ticks, reason) { tick ->
            val next = inputs.inputs(tick, 1)[0]
            if (next != held) {
                held = next
                sim.input = jvmInput(next)
            }
        }
    }

    override fun entity(observation: EntityObservation, model: EntityModel, ticks: Int, reason: String): Trajectory? {
        val entity = mc.level?.getEntity(observation.start.ignoreEntityId) ?: return null
        return when {
            model == EntityModel.BALLISTIC -> JvmBallistic.simulate(entity, observation.ballistic, ticks, reason)
            entity is Player -> record(
                SimulatedPlayer.fromOtherPlayer(entity, SimulatedPlayerInput.guessInput(entity)), ticks, reason,
            ) { }
            else -> null
        }
    }

    private inline fun record(sim: SimulatedPlayer, ticks: Int, reason: String, beforeTick: (Int) -> Unit): Trajectory {
        val builder = TrajectoryBuilder(ticks, sim.pos.x, sim.pos.y, sim.pos.z)
        builder.set(0, sim.recordedState())
        for (t in 1..ticks) {
            beforeTick(t - 1)
            sim.tick()
            builder.set(t, sim.recordedState())
        }
        return builder.build(TrajectorySource.JVM, reason)
    }

    /** The JVM simulation has no support probe: standing on the ground counts as supported. */
    private fun SimulatedPlayer.recordedState(): PlayerPhysicsSnapshot = nativeState().let { it.copy(supported = it.onGround) }

    private fun jvmInput(c: NativeControlInput): SimulatedPlayerInput = simulatedInputOf(c)
}

/**
 * The JVM simulator input for a native control: WASD, jump, sprint, sneak, ignoreLedgeClip and forceSafeWalk. Shared
 * by the service's JVM rollout and the legacy JVM local cache, so both simulate the same input.
 */
internal fun simulatedInputOf(c: NativeControlInput): SimulatedPlayerInput {
    val direction = DirectionalInput(c.forward > 0, c.forward < 0, c.strafe < 0, c.strafe > 0)
    return SimulatedPlayerInput(direction, c.jump, c.sprint, c.sneak, c.ignoreLedgeClip).also {
        it.forceSafeWalk = c.forceSafeWalk
    }
}

/** JVM twin of the native ballistic kernel: gravity, swept block collision, drag, ground friction (spec N5). */
internal object JvmBallistic {
    private const val HIT_EPSILON = 1e-7
    private const val REST_SPEED = 0.003

    private class Body(private val entity: Entity, private val params: BallisticAbi) {
        var pos: Vec3 = entity.position()
        private var velocity = entity.deltaMovement
        private var box = entity.boundingBox
        private var onGround = entity.onGround()
        private var fall = entity.fallDistance

        fun step() {
            val wanted = velocity.subtract(0.0, params.gravity.toDouble(), 0.0)
            val moved = Entity.collideBoundingBox(entity, wanted, box, entity.level(), emptyList())
            val hitY = isBlocked(moved.y, wanted.y)
            val landed = hitY && wanted.y < 0.0
            pos = pos.add(moved)
            box = box.move(moved)
            if (landed) onGround = true else if (!hitY) onGround = false
            fall = when {
                landed -> 0.0
                moved.y < 0.0 -> fall - moved.y
                else -> fall
            }
            val horizontal = (params.drag * if (onGround) params.groundFriction else 1f).toDouble()
            velocity = Vec3(
                nextSpeed(moved.x, wanted.x, horizontal),
                nextSpeed(moved.y, wanted.y, params.drag.toDouble()),
                nextSpeed(moved.z, wanted.z, horizontal),
            )
        }

        private fun isBlocked(moved: Double, wanted: Double) = abs(moved - wanted) > HIT_EPSILON

        private fun nextSpeed(moved: Double, wanted: Double, scale: Double): Double {
            val next = if (isBlocked(moved, wanted)) 0.0 else wanted * scale
            return if (abs(next) < REST_SPEED) 0.0 else next
        }

        fun state() = PlayerPhysicsSnapshot(
            x = pos.x.toFloat(), y = pos.y.toFloat(), z = pos.z.toFloat(),
            vx = velocity.x.toFloat(), vy = velocity.y.toFloat(), vz = velocity.z.toFloat(),
            fallDistance = fall.toFloat(), onGround = onGround, supported = onGround,
        )
    }

    fun simulate(entity: Entity, params: BallisticAbi, ticks: Int, reason: String): Trajectory {
        val body = Body(entity, params)
        val builder = TrajectoryBuilder(ticks, body.pos.x, body.pos.y, body.pos.z)
        builder.set(0, body.state())
        for (t in 1..ticks) {
            body.step()
            builder.set(t, body.state())
        }
        return builder.build(TrajectorySource.JVM, reason)
    }
}
