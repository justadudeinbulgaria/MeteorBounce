/*
 * Frankenstein / MeteorBounce Native C++ Hotpoint Engine Bridge.
 *
 * Provides ultra-fast SIMD raycasted hotpoint generation and targeting.
 */
@file:Suppress("UnusedParameter", "unused", "UNUSED_VARIABLE", "UNUSED_PARAMETER")

package net.ccbluex.liquidbounce.frankenstein.hotpoint

import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeLibraryLoader
import java.io.File
import java.lang.foreign.*
import java.lang.invoke.MethodHandle

object NativeHotpointEngine {

    private var isNativeLoaded = false
    private var solveMethodHandle: MethodHandle? = null
    private var solveRotationHandle: MethodHandle? = null

    enum class TargetStrategy(val id: Int) {
        LEAST_ROTATION_DELTA(0),
        MAX_DAMAGE_WEIGHT(1),
        NEAREST_DISTANCE(2),
        HYBRID_TACTICAL(3)
    }

    enum class GeneratorMode(val id: Int) {
        MINIMAL(0),
        STANDARD(1),
        AGGRESSIVE(2)
    }

    data class NativeSolveResult(
        val hasTarget: Boolean,
        val aimRotation: Rotation,
        val targetPos: Vec3,
        val hotpointTypeId: Int,
        val distance: Double,
        val isVisible: Boolean,
        val deltaLength: Float
    )

    private val arena = NativeLibraryLoader.arena
    private val paramsSegment: MemorySegment = arena.allocate(160L)
    private val outputSegment: MemorySegment = arena.allocate(64L)
    private val rotOutYawSeg: MemorySegment = arena.allocate(ValueLayout.JAVA_FLOAT)
    private val rotOutPitchSeg: MemorySegment = arena.allocate(ValueLayout.JAVA_FLOAT)

    init {
        tryLoadNativeLibrary()
    }

    private fun tryLoadNativeLibrary() {
        if (!NativeLibraryLoader.isLoaded) return

        try {
            val linker = Linker.nativeLinker()

            val rotSym = NativeLibraryLoader.findSymbol("native_solve_human_rotation")
            if (rotSym != null) {
                solveRotationHandle = linker.downcallHandle(
                    rotSym,
                    FunctionDescriptor.ofVoid(
                        ValueLayout.JAVA_FLOAT, // curYaw
                        ValueLayout.JAVA_FLOAT, // curPitch
                        ValueLayout.JAVA_FLOAT, // targetYaw
                        ValueLayout.JAVA_FLOAT, // targetPitch
                        ValueLayout.JAVA_FLOAT, // progress
                        ValueLayout.JAVA_FLOAT, // sensitivity
                        ValueLayout.JAVA_FLOAT, // jitterAmplitude
                        ValueLayout.ADDRESS,    // outYaw
                        ValueLayout.ADDRESS     // outPitch
                    )
                )
            }

            val solveSym = NativeLibraryLoader.findSymbol("solve_hotpoint_native")
            if (solveSym != null) {
                solveMethodHandle = linker.downcallHandle(
                    solveSym,
                    FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS,  // params
                        ValueLayout.ADDRESS,  // obstaclesFlat
                        ValueLayout.JAVA_INT, // obstacleCount
                        ValueLayout.ADDRESS   // output
                    )
                )
            }

            // Only report native when the library was found and exported the solvers
            isNativeLoaded = solveMethodHandle != null || solveRotationHandle != null
            if (isNativeLoaded) {
                logger.info("[Frankenstein] NativeHotpointEngine initialized via shared loader (rotation & hotpoint solvers active)")
            } else {
                logger.info("[Frankenstein] NativeHotpointEngine: native library unavailable, using Kotlin fallback")
            }
        } catch (t: Throwable) {
            logger.warn("[Frankenstein] Failed binding NativeHotpointEngine: {}", t.message)
        }
    }

    val isAvailable: Boolean
        get() = isNativeLoaded

    /**
     * Solves humanized Bezier smoothed rotation with Minecraft mouse sensitivity GCD quantization.
     */
    @Synchronized
    fun solveHumanRotation(
        current: Rotation,
        target: Rotation,
        progress: Float = 0.5f,
        sensitivity: Float = 0.5f,
        jitterAmplitude: Float = 0.05f
    ): Rotation {
        val handle = solveRotationHandle
        if (isNativeLoaded && handle != null) {
            try {
                handle.invokeExact(
                    current.yaw, current.pitch,
                    target.yaw, target.pitch,
                    progress,
                    sensitivity,
                    jitterAmplitude,
                    rotOutYawSeg,
                    rotOutPitchSeg
                )

                val y = rotOutYawSeg.get(ValueLayout.JAVA_FLOAT, 0)
                val p = rotOutPitchSeg.get(ValueLayout.JAVA_FLOAT, 0)
                return Rotation(y, p, true)
            } catch (_: Throwable) {}
        }

        // Pure Kotlin Bezier fallback
        val delta = current.rotationDeltaTo(target)
        val f = sensitivity * 0.6f + 0.2f
        val gcd = f * f * f * 1.2f
        val snappedYaw = if (gcd > 0f) Math.round((current.yaw + delta.deltaYaw * progress) / gcd) * gcd else current.yaw + delta.deltaYaw * progress
        val snappedPitch = if (gcd > 0f) Math.round((current.pitch + delta.deltaPitch * progress) / gcd) * gcd else current.pitch + delta.deltaPitch * progress
        return Rotation(snappedYaw, snappedPitch.coerceIn(-90f, 90f), true)
    }

    /**
     * Solves for the optimal hotpoint to aim at given player and target entity parameters.
     */
    @Synchronized
    fun solveTarget(
        eyesPos: Vec3,
        currentRotation: Rotation,
        target: LivingEntity,
        obstacles: List<AABB> = emptyList(),
        strategy: TargetStrategy = TargetStrategy.HYBRID_TACTICAL,
        maxRange: Double = 6.0,
        maxWallRange: Double = 3.0,
        throughWalls: Boolean = false,
        gcdSensitivity: Float = 0.0f,
        predictionTicks: Double = 0.0
    ): NativeSolveResult? {
        val box = target.boundingBox
        val vel = target.deltaMovement

        // Fast-path: Execute ultra-fast SIMD raycasted C++ hotpoint solver
        val handle = solveMethodHandle
        if (isNativeLoaded && handle != null) {
            try {
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 0, eyesPos.x)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 8, eyesPos.y)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 16, eyesPos.z)
                paramsSegment.set(ValueLayout.JAVA_FLOAT, 24, currentRotation.yaw)
                paramsSegment.set(ValueLayout.JAVA_FLOAT, 28, currentRotation.pitch)

                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 32, box.minX)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 40, box.minY)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 48, box.minZ)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 56, box.maxX)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 64, box.maxY)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 72, box.maxZ)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 80, vel.x)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 88, vel.y)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 96, vel.z)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 104, target.eyeHeight.toDouble())

                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 112, maxRange)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 120, maxWallRange)
                paramsSegment.set(ValueLayout.JAVA_FLOAT, 128, 180.0f)
                paramsSegment.set(ValueLayout.JAVA_INT, 132, strategy.id)
                paramsSegment.set(ValueLayout.JAVA_INT, 136, GeneratorMode.STANDARD.id)
                paramsSegment.set(ValueLayout.JAVA_INT, 140, if (throughWalls) 1 else 0)
                paramsSegment.set(ValueLayout.JAVA_FLOAT, 144, gcdSensitivity)
                paramsSegment.set(ValueLayout.JAVA_DOUBLE, 152, predictionTicks)

                // Obstacles drive the native line-of-sight test; they used to be passed as NULL, 0,
                // so throughWalls/maxWallRange had no effect
                val status = Arena.ofConfined().use { arena ->
                    val obstacleSegment = if (obstacles.isEmpty()) {
                        MemorySegment.NULL
                    } else {
                        arena.allocate(ValueLayout.JAVA_DOUBLE, obstacles.size * 6L).also { segment ->
                            obstacles.forEachIndexed { i, b ->
                                val base = i * 6L
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base, b.minX)
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base + 1, b.minY)
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base + 2, b.minZ)
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base + 3, b.maxX)
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base + 4, b.maxY)
                                segment.setAtIndex(ValueLayout.JAVA_DOUBLE, base + 5, b.maxZ)
                            }
                        }
                    }
                    handle.invokeExact(paramsSegment, obstacleSegment, obstacles.size, outputSegment) as Int
                }

                // 0 = native rejected the target (range, FOV or walls); don't let the
                // fallback below resurrect it with a fabricated line of sight
                if (status != 1 || outputSegment.get(ValueLayout.JAVA_INT, 0) != 1) return null

                val aimYaw = outputSegment.get(ValueLayout.JAVA_FLOAT, 4)
                val aimPitch = outputSegment.get(ValueLayout.JAVA_FLOAT, 8)
                val tx = outputSegment.get(ValueLayout.JAVA_DOUBLE, 16)
                val ty = outputSegment.get(ValueLayout.JAVA_DOUBLE, 24)
                val tz = outputSegment.get(ValueLayout.JAVA_DOUBLE, 32)
                val hpType = outputSegment.get(ValueLayout.JAVA_INT, 40)
                val dist = outputSegment.get(ValueLayout.JAVA_DOUBLE, 48)
                val vis = outputSegment.get(ValueLayout.JAVA_INT, 56) == 1
                val deltaLen = outputSegment.get(ValueLayout.JAVA_FLOAT, 60)

                return NativeSolveResult(
                    hasTarget = true,
                    aimRotation = Rotation(aimYaw, aimPitch, true),
                    targetPos = Vec3(tx, ty, tz),
                    hotpointTypeId = hpType,
                    distance = dist,
                    isVisible = vis,
                    deltaLength = deltaLen
                )
            } catch (_: Throwable) {}
        }

        // Pure Kotlin fallback if native library is inactive or downcall failed
        val targetCenter = Vec3(
            (box.minX + box.maxX) * 0.5,
            box.minY + (if (strategy == TargetStrategy.MAX_DAMAGE_WEIGHT) box.ysize * 0.92 else box.ysize * 0.62),
            (box.minZ + box.maxZ) * 0.5
        )

        val aimRot = Rotation.lookingAt(targetCenter, eyesPos)
        val dist = eyesPos.distanceTo(targetCenter)

        // Same range and wall rules as the native solver, instead of always claiming line of sight
        val blocked = obstacles.any { it.clip(eyesPos, targetCenter).isPresent }
        if (dist > maxRange || blocked && (!throughWalls || dist > maxWallRange)) return null

        return NativeSolveResult(
            hasTarget = true,
            aimRotation = if (gcdSensitivity > 0f) aimRot.snapToGcd(gcdSensitivity) else aimRot,
            targetPos = targetCenter,
            hotpointTypeId = if (strategy == TargetStrategy.MAX_DAMAGE_WEIGHT) 0 else 3,
            distance = dist,
            isVisible = !blocked,
            deltaLength = currentRotation.rotationDeltaLengthTo(aimRot)
        )
    }

    private fun Rotation.snapToGcd(gcd: Float): Rotation {
        if (gcd <= 0f) return this
        val snappedYaw = Math.round(yaw / gcd) * gcd
        val snappedPitch = Math.round(pitch / gcd) * gcd
        return Rotation(snappedYaw, snappedPitch.coerceIn(-90f, 90f), true)
    }
}
