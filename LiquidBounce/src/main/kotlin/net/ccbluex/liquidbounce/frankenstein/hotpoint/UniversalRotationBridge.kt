/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.frankenstein.hotpoint

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.aiming.features.processors.ShortStopRotationProcessor
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.rotation
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Unified Rotation & Targeting Engine Bridge.
 *
 * Coordinates rotation requests and target discovery across LiquidBounce,
 * Meteor, and Wurst modules. Backed by the native C++ SIMD Hotpoint engine
 * and LiquidBounce's central RotationManager.
 */
object UniversalRotationBridge : EventListener {

    /**
     * Shared target cache for combat modules across all 3 client engines.
     * Refreshed once per tick to eliminate redundant raytraces and distance calculations.
     */
    data class TargetSnapshot(
        val entity: LivingEntity,
        val distanceSq: Double,
        val hitPoint: Vec3,
        val optimalRotation: Rotation,
        val hasLineOfSight: Boolean
    )

    private val targetCache = mutableListOf<TargetSnapshot>()

    @Volatile
    var activeTarget: LivingEntity? = null
        private set

    @Volatile
    var totalRotationsProcessed = 0L
        private set

    init {
        handler<GameTickEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) {
            updateTargetCache()
        }

        handler<WorldChangeEvent> {
            clearCache()
        }
    }

    fun clearCache() {
        targetCache.clear()
        activeTarget = null
    }

    /**
     * Retrieves all valid combat targets sorted by priority (closest / lowest health / FOV).
     */
    fun getCachedTargets(): List<TargetSnapshot> = targetCache

    /**
     * Submits a rotation request from any client engine into LiquidBounce's RotationManager.
     * Automatically applies GCD rounding, angle normalization, and movement correction.
     */
    @Volatile
    var humanSmoothingEnabled: Boolean = true
    @Volatile
    var jitterAmount: Float = 0.05f

    @Volatile
    var conflictResolutionsCount = 0L
        private set

    private var lastRequestTick = -1
    private var lastWinningPriority = Priority.NOT_IMPORTANT

    /**
     * Submits a rotation request from any client engine into LiquidBounce's RotationManager.
     * Automatically applies GCD rounding, humanized Bezier smoothing, and arbitration.
     */
    fun requestRotation(
        targetRotation: Rotation,
        priority: Priority = Priority.IMPORTANT_FOR_USAGE_2,
        provider: ClientModule,
        ticksUntilReset: Int = 2,
        resetThreshold: Float = 1.0f,
        movementCorrection: MovementCorrection = MovementCorrection.STRICT
    ) {
        if (!targetRotation.yaw.isFinite() || !targetRotation.pitch.isFinite()) return
        val player = mc.player ?: return

        // 1. Cross-engine arbitration: if multiple modules request rotation in same tick, resolve by priority
        val currentTick = player.tickCount
        if (currentTick == lastRequestTick) {
            if (priority.priority < lastWinningPriority.priority) {
                // Lower priority than current winning rotation this tick; drop to prevent conflicting camera jitter
                conflictResolutionsCount++
                return
            }
            conflictResolutionsCount++
        }
        lastRequestTick = currentTick
        lastWinningPriority = priority

        // 2. Humanized Bezier + GCD smoothing via Native C++ engine
        val finalRotation = if (humanSmoothingEnabled) {
            val mouseSens = mc.options.sensitivity().get().toFloat()
            NativeHotpointEngine.solveHumanRotation(
                current = player.rotation,
                target = targetRotation,
                progress = 0.70f, // Smooth rapid approach
                sensitivity = mouseSens,
                jitterAmplitude = jitterAmount
            ).normalize()
        } else {
            targetRotation.normalize()
        }

        val plan = RotationTarget(
            rotation = finalRotation,
            processors = listOf(ShortStopRotationProcessor()),
            ticksUntilReset = ticksUntilReset,
            resetThreshold = resetThreshold,
            considerInventory = true,
            movementCorrection = movementCorrection
        )

        RotationManager.setRotationTarget(plan, priority, provider)
        totalRotationsProcessed++
    }

    /**
     * Computes the exact rotation needed to aim at a 3D position from the player's eyes.
     */
    fun calculateAngleTo(targetPos: Vec3): Rotation {
        val player = mc.player ?: return Rotation.ZERO
        val eyePos = player.eyePosition

        val diffX = targetPos.x - eyePos.x
        val diffY = targetPos.y - eyePos.y
        val diffZ = targetPos.z - eyePos.z

        val diffXZ = sqrt(diffX * diffX + diffZ * diffZ)
        if (diffXZ < 1e-6) return player.rotation

        val yaw = (Math.toDegrees(atan2(diffZ, diffX)) - 90.0).toFloat()
        val pitch = (-Math.toDegrees(atan2(diffY, diffXZ))).toFloat().coerceIn(-90f, 90f)

        return Rotation(yaw, pitch, isNormalized = true)
    }

    private const val MAX_OBSTACLES = 64

    /**
     * Solid block boxes between the eyes and the target, for the solver's wall check. Capped: at the
     * 6 block search radius the swept volume is small, and the cap bounds the per-target cost.
     */
    private fun collisionBoxesBetween(eyePos: Vec3, target: LivingEntity): List<AABB> {
        val level = mc.level ?: return emptyList()
        val swept = AABB(eyePos, target.boundingBox.center).inflate(0.1)
        val boxes = ArrayList<AABB>()
        for (shape in level.getBlockCollisions(null, swept)) {
            for (box in shape.toAabbs()) {
                boxes += box
                if (boxes.size >= MAX_OBSTACLES) return boxes
            }
        }
        return boxes
    }

    private fun updateTargetCache() {
        targetCache.clear()
        val player = mc.player ?: return
        val level = mc.level ?: return

        val eyePos = player.eyePosition
        val maxDistSq = 36.0 // 6 blocks standard search

        val entities = level.entitiesForRendering()
        for (entity in entities) {
            if (entity !is LivingEntity || entity === player || !entity.isAlive || entity.isRemoved) {
                continue
            }

            val distSq = entity.distanceToSqr(player)
            if (distSq > maxDistSq) continue

            // Use NativeHotpointEngine for bone/hotpoint selection
            val solveResult = NativeHotpointEngine.solveTarget(
                eyesPos = eyePos,
                currentRotation = player.rotation,
                target = entity,
                obstacles = collisionBoxesBetween(eyePos, entity)
            )

            val bestPoint = solveResult?.targetPos ?: entity.eyePosition
            val rot = solveResult?.aimRotation ?: calculateAngleTo(bestPoint)
            val los = player.hasLineOfSight(entity)

            targetCache.add(TargetSnapshot(entity, distSq, bestPoint, rot, los))
        }

        targetCache.sortBy { it.distanceSq }
        activeTarget = targetCache.firstOrNull()?.entity
    }
}
