/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
package net.ccbluex.liquidbounce.frankenstein.thunder

import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.Subject
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.gameLegacyPredictor
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.VoxelShape
import net.minecraft.core.SectionPos
import kotlin.math.abs
import kotlin.math.max

/**
 * Player motion and position extrapolation utility ported from ThunderHack-Recode.
 *
 * Simulates future target movement ticks incorporating vertical gravity, terminal velocity,
 * status effects (Levitation/Slow Falling), step-height obstacle navigation, bounding box
 * collisions, and block friction decay.
 */
object ThunderPredictUtility {

    /**
     * Native multi-tick trajectory of [player] (ticks 1..[ticks]) from the prediction service (spec §6.3): the local
     * player from the live tick start with its real input (PRE_TICK), others with their guessed input, through the
     * mirrored world + scene. Empty unless the service answered natively with all [ticks] ticks ("no native
     * forecast"). Memoised per epoch on the game thread; off it only a published snapshot entry is used.
     */
    fun predictTrajectoryCached(player: Player, ticks: Int): List<PlayerPhysicsSnapshot> =
        gameLegacyPredictor.thunderTrajectory(subjectOf(player), ticks)

    /**
     * [predictPosition] memoised per epoch (and generations) on the game thread. Damage searches evaluate the same
     * player hundreds of times per tick, and each prediction runs several collision checks.
     */
    fun predictPositionCached(player: Player, ticks: Int): Vec3 =
        gameLegacyPredictor.thunderPosition(subjectOf(player), ticks) { predictPositionJvm(player, ticks) }

    private fun subjectOf(player: Player): Subject =
        if (player === mc.player) Subject.Local else Subject.Entity(player.id)

    /** Native-first prediction; falls back to the collision-box extrapolation below. */
    fun predictPosition(player: Player, ticks: Int): Vec3 {
        if (ticks <= 0) return player.position()
        predictTrajectoryCached(player, ticks).lastOrNull()?.let { s ->
            return Vec3(s.x.toDouble(), s.y.toDouble(), s.z.toDouble())
        }
        return predictPositionJvm(player, ticks)
    }

    // Unchanged ThunderHack port (baselined under its old name `predictPosition`)
    @Suppress("CognitiveComplexMethod", "LongMethod")
    private fun predictPositionJvm(player: Player, ticks: Int): Vec3 {
        var pos = player.position()
        if (ticks <= 0) return pos

        var delta = player.deltaMovement
        if (abs(delta.x) < 0.001 && abs(delta.y) < 0.001 && abs(delta.z) < 0.001) return pos

        val level = player.level()
        var currentBox = player.boundingBox
        var onGround = player.onGround()
        val stepHeight = player.maxUpStep().toDouble()
        val entityCollisionList = emptyList<VoxelShape>()

        for (i in 0 until ticks) {
            var my = delta.y

            // 1. Vertical acceleration (Gravity & Status Effects)
            if (player.hasEffect(MobEffects.LEVITATION)) {
                val amp = player.getEffect(MobEffects.LEVITATION)!!.amplifier + 1
                my += (0.05 * amp - my) * 0.2
            } else if (!player.isNoGravity) {
                val effGravity = if (player.hasEffect(MobEffects.SLOW_FALLING)) 0.01 else 0.08
                my -= effGravity
            }

            // 2. Vertical terminal velocity / drag
            my = max(my * 0.98, -3.92)

            // 3. Movement with Bounding Box Collision and Step Height
            val proposed = Vec3(delta.x, my, delta.z)

            var adjusted = Entity.collideBoundingBox(
                player, proposed, currentBox, level, entityCollisionList
            )

            val collidedX = proposed.x != adjusted.x
            val collidedY = proposed.y != adjusted.y
            val collidedZ = proposed.z != adjusted.z

            onGround = onGround || (collidedY && proposed.y < 0.0)

            // Step up slabs / stairs if colliding horizontally on ground
            if (stepHeight > 0.0 && onGround && (collidedX || collidedZ)) {
                var stepped = Entity.collideBoundingBox(
                    player, Vec3(proposed.x, stepHeight, proposed.z), currentBox, level, entityCollisionList
                )
                val stepUp = Entity.collideBoundingBox(
                    player, Vec3(0.0, stepHeight, 0.0), currentBox.expandTowards(proposed.x, 0.0, proposed.z), level, entityCollisionList
                )
                val stepDown = Entity.collideBoundingBox(
                    player, Vec3(proposed.x, 0.0, proposed.z), currentBox.move(stepUp), level, entityCollisionList
                ).add(stepUp)

                if (stepUp.y < stepHeight && stepDown.horizontalDistanceSqr() > stepped.horizontalDistanceSqr()) {
                    stepped = stepDown
                }
                if (stepped.horizontalDistanceSqr() > adjusted.horizontalDistanceSqr()) {
                    adjusted = stepped.add(
                        Entity.collideBoundingBox(
                            player, Vec3(0.0, -stepped.y + proposed.y, 0.0), currentBox.move(stepped), level, entityCollisionList
                        )
                    )
                }
            }

            pos = pos.add(adjusted)
            currentBox = currentBox.move(adjusted)

            // 4. Ground Friction & Air Resistance Decay
            val blockBelow = BlockPos.containing(pos.x, currentBox.minY - 0.5000001, pos.z)
            val slipperiness = if (onGround && level.hasChunk(SectionPos.blockToSectionCoord(blockBelow.x), SectionPos.blockToSectionCoord(blockBelow.z))) {
                level.getBlockState(blockBelow).block.friction
            } else {
                0.6f
            }
            val friction = if (onGround) slipperiness * 0.91f else 0.91f

            val newMx = if (collidedX) 0.0 else adjusted.x * friction
            val newMy = if (collidedY) 0.0 else adjusted.y * 0.98
            val newMz = if (collidedZ) 0.0 else adjusted.z * friction

            delta = Vec3(newMx, newMy, newMz)
            if (abs(delta.x) < 0.0005 && abs(delta.y) < 0.0005 && abs(delta.z) < 0.0005) break
        }

        return pos
    }

    fun predictBox(player: Player, ticks: Int): AABB {
        val predictedPos = predictPosition(player, ticks)
        val delta = predictedPos.subtract(player.position())
        return player.boundingBox.move(delta)
    }
}
