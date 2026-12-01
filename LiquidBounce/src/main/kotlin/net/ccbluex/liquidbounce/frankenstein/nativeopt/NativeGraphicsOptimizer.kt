/*
 * This file is part of MeteorBounce / Frankenstein.
 * Native graphics pipeline optimizer and calculation offloader.
 */
package net.ccbluex.liquidbounce.frankenstein.nativeopt

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.ccbluex.liquidbounce.render.engine.type.Rect
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.world.entity.Entity
import java.io.File
import java.lang.foreign.*
import java.lang.invoke.MethodHandle
import java.util.concurrent.atomic.AtomicLong

object NativeGraphicsOptimizer {

    var isNativeLoaded = false
    private var batchCullHandle: MethodHandle? = null
    private var batchFrustumCullHandle: MethodHandle? = null
    private var batchProjectHandle: MethodHandle? = null

    data class ProjectedEntity(
        val entity: Entity,
        val screenX: Float,
        val screenY: Float,
        val depth: Float,
        val isVisible: Boolean
    )

    // Per-frame cached bounding boxes: entityId -> Screen Rect
    private val frameBBoxCache = Int2ObjectOpenHashMap<Rect?>()

    // Real-time calculation load reduction counters
    val culledEntitiesCount = AtomicLong(0)
    val savedMatrixOpsCount = AtomicLong(0)
    val cachedBoxHitsCount = AtomicLong(0)

    var enabled = true
    var cacheBoundingBoxes = true
    var particleCulling = true

    init {
        tryLoadNativeLibrary()
    }

    private fun tryLoadNativeLibrary() {
        if (!NativeLibraryLoader.isLoaded) return

        try {
            val linker = Linker.nativeLinker()

            val batchCullSym = NativeLibraryLoader.findSymbol("batch_cull_entities_native")
            if (batchCullSym != null) {
                val descriptor = FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_DOUBLE, // px
                    ValueLayout.JAVA_DOUBLE, // py
                    ValueLayout.JAVA_DOUBLE, // pz
                    ValueLayout.ADDRESS,     // coords
                    ValueLayout.JAVA_INT,    // count
                    ValueLayout.JAVA_DOUBLE, // maxDistSq
                    ValueLayout.ADDRESS      // outVisible
                )
                batchCullHandle = linker.downcallHandle(batchCullSym, descriptor)
            }

            val frustumCullSym = NativeLibraryLoader.findSymbol("batch_frustum_cull_native")
            if (frustumCullSym != null) {
                batchFrustumCullHandle = linker.downcallHandle(
                    frustumCullSym,
                    FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, // planes
                        ValueLayout.ADDRESS, // boxes
                        ValueLayout.JAVA_INT, // count
                        ValueLayout.ADDRESS  // outVisible
                    )
                )
            }

            val projectSym = NativeLibraryLoader.findSymbol("batch_project_entities_simd")
            if (projectSym != null) {
                batchProjectHandle = linker.downcallHandle(
                    projectSym,
                    FunctionDescriptor.of(
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS,  // viewProjMatrix
                        ValueLayout.JAVA_INT, // isRowMajor
                        ValueLayout.JAVA_INT, // viewportWidth
                        ValueLayout.JAVA_INT, // viewportHeight
                        ValueLayout.ADDRESS,  // entityCoords
                        ValueLayout.JAVA_INT, // count
                        ValueLayout.ADDRESS,  // outScreenCoords
                        ValueLayout.ADDRESS   // outVisible
                    )
                )
            }

            isNativeLoaded = batchCullHandle != null || batchFrustumCullHandle != null || batchProjectHandle != null
            if (isNativeLoaded) {
                logger.info("[Frankenstein] NativeGraphicsOptimizer initialized via shared loader")
            }
        } catch (t: Throwable) {
            logger.warn("[Frankenstein] Failed binding NativeGraphicsOptimizer: {}", t.message)
        }
    }

    val isAvailable: Boolean
        get() = isNativeLoaded

    /**
     * Clears per-frame projection caches. Called on each render tick / camera update.
     */
    fun onRenderFrameStart() {
        frameBBoxCache.clear()
    }

    /**
     * Retrieves or computes the 2D screen bounding box of an entity.
     * Caches the result to prevent multiple passes (2D ESP, 3D ESP, Nametags, Tracers)
     * from repeating expensive 8-vertex 4x4 matrix projections on the same entity.
     */
    fun getOrComputeScreenBox(entityId: Int, compute: () -> Rect?): Rect? {
        if (!enabled || !cacheBoundingBoxes) {
            return compute()
        }

        if (frameBBoxCache.containsKey(entityId)) {
            cachedBoxHitsCount.incrementAndGet()
            savedMatrixOpsCount.addAndGet(8) // saved 8 matrix vertex multiplications
            return frameBBoxCache.get(entityId)
        }

        val result = compute()
        frameBBoxCache.put(entityId, result)
        return result
    }

    /**
     * Fast distance & horizontal vector check for particle and decorative effect culling.
     */
    fun shouldCullParticle(
        px: Double, py: Double, pz: Double,
        camX: Double, camY: Double, camZ: Double,
        maxDistSq: Double
    ): Boolean {
        if (!enabled || !particleCulling) return false
        val isNear = NativeFastMath.isWithinDistanceSq(px, py, pz, camX, camY, camZ, maxDistSq)
        if (!isNear) {
            culledEntitiesCount.incrementAndGet()
            return true
        }
        return false
    }

    /**
     * Batch distance culling check for multiple entities.
     */
    fun batchCullEntities(
        playerX: Double, playerY: Double, playerZ: Double,
        entities: List<Entity>,
        maxDistSq: Double
    ): List<Entity> {
        if (!enabled || entities.isEmpty()) return entities

        val handle = batchCullHandle
        if (isNativeLoaded && handle != null && entities.size >= 8) {
            try {
                Arena.ofConfined().use { arena ->
                    val count = entities.size
                    val coordsSegment = arena.allocate(ValueLayout.JAVA_DOUBLE, count.toLong() * 3)
                    for (i in 0 until count) {
                        val e = entities[i]
                        val base = (i * 3).toLong()
                        coordsSegment.set(ValueLayout.JAVA_DOUBLE, (base + 0) * 8, e.x)
                        coordsSegment.set(ValueLayout.JAVA_DOUBLE, (base + 1) * 8, e.y)
                        coordsSegment.set(ValueLayout.JAVA_DOUBLE, (base + 2) * 8, e.z)
                    }
                    val visibleSegment = arena.allocate(ValueLayout.JAVA_BYTE, count.toLong())

                    val visibleCount = handle.invokeExact(
                        playerX, playerY, playerZ,
                        coordsSegment,
                        count,
                        maxDistSq,
                        visibleSegment
                    ) as Int

                    val culled = count - visibleCount
                    culledEntitiesCount.addAndGet(culled.toLong())

                    val result = ArrayList<Entity>(visibleCount)
                    for (i in 0 until count) {
                        if (visibleSegment.get(ValueLayout.JAVA_BYTE, i.toLong()) == 1.toByte()) {
                            result.add(entities[i])
                        }
                    }
                    return result
                }
            } catch (t: Throwable) {
                // Fallback to JVM fast math
            }
        }

        // JVM fast math fallback
        val result = ArrayList<Entity>(entities.size)
        for (e in entities) {
            if (NativeFastMath.isWithinDistanceSq(e.x, e.y, e.z, playerX, playerY, playerZ, maxDistSq)) {
                result.add(e)
            } else {
                culledEntitiesCount.incrementAndGet()
            }
        }
        return result
    }

    /**
     * Batch SIMD projection of entities to screen space using 4x4 View-Projection Matrix.
     */
    fun batchProjectEntities(
        viewProjMatrix: FloatArray,
        isRowMajor: Boolean,
        viewportWidth: Int,
        viewportHeight: Int,
        entities: List<Entity>
    ): List<ProjectedEntity> {
        if (!enabled || entities.isEmpty()) return emptyList()

        val handle = batchProjectHandle
        if (isNativeLoaded && handle != null && viewProjMatrix.size >= 16) {
            try {
                Arena.ofConfined().use { arena ->
                    val count = entities.size
                    val matrixSeg = arena.allocate(ValueLayout.JAVA_FLOAT, 16)
                    for (i in 0 until 16) {
                        matrixSeg.set(ValueLayout.JAVA_FLOAT, i.toLong() * 4, viewProjMatrix[i])
                    }

                    val coordsSeg = arena.allocate(ValueLayout.JAVA_DOUBLE, count.toLong() * 3)
                    for (i in 0 until count) {
                        val e = entities[i]
                        val base = (i * 3).toLong()
                        coordsSeg.set(ValueLayout.JAVA_DOUBLE, (base + 0) * 8, e.x)
                        coordsSeg.set(ValueLayout.JAVA_DOUBLE, (base + 1) * 8, e.y + (e.bbHeight * 0.5))
                        coordsSeg.set(ValueLayout.JAVA_DOUBLE, (base + 2) * 8, e.z)
                    }

                    val outScreenSeg = arena.allocate(ValueLayout.JAVA_FLOAT, count.toLong() * 3)
                    val outVisSeg = arena.allocate(ValueLayout.JAVA_BYTE, count.toLong())

                    handle.invokeExact(
                        matrixSeg,
                        if (isRowMajor) 1 else 0,
                        viewportWidth,
                        viewportHeight,
                        coordsSeg,
                        count,
                        outScreenSeg,
                        outVisSeg
                    ) as Int

                    savedMatrixOpsCount.addAndGet(count.toLong())

                    val result = ArrayList<ProjectedEntity>(count)
                    for (i in 0 until count) {
                        val base = (i * 3).toLong()
                        val sx = outScreenSeg.get(ValueLayout.JAVA_FLOAT, (base + 0) * 4)
                        val sy = outScreenSeg.get(ValueLayout.JAVA_FLOAT, (base + 1) * 4)
                        val depth = outScreenSeg.get(ValueLayout.JAVA_FLOAT, (base + 2) * 4)
                        val vis = outVisSeg.get(ValueLayout.JAVA_BYTE, i.toLong()) == 1.toByte()

                        result.add(ProjectedEntity(entities[i], sx, sy, depth, vis))
                    }
                    return result
                }
            } catch (_: Throwable) {}
        }

        return entities.map { ProjectedEntity(it, -1f, -1f, 0f, false) }
    }
}
