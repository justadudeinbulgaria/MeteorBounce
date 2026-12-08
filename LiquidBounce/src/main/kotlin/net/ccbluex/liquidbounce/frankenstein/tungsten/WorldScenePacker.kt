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

import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer
import net.ccbluex.liquidbounce.utils.entity.lastPos
import net.ccbluex.liquidbounce.utils.world.bedRule
import net.ccbluex.liquidbounce.utils.world.respawnAnchorWorks
import net.ccbluex.liquidbounce.utils.world.waterEvaporates
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.tags.FluidTags
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Shulker
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.entity.projectile.FishingHook
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.arrow.ThrownTrident
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.AbstractWindCharge
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidState
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** What the last always-on scene upload contained (REST `/tungsten/status`, MCP, Automation HUD). */
data class SceneTelemetry(
    val alwaysOnSync: Boolean = true,
    val solidColliders: Int = 0,
    val fluidFlowCells: Int = 0,
    val pushEntities: Int = 0,
    val trackedPlayers: Int = 0,
    val activeProjectiles: Int = 0,
    val approachingProjectiles: Int = 0,
    val activeExplosives: Int = 0,
    val worldBorderRadius: Double = 3.0e7,
    val ultrawarm: Boolean = false,
    val loadedChunks: Int = 0,
    val uploadMicros: Int = 0,
)

/** Pre-sorted `(dx, dy, dz)` triples in ascending squared-distance order from `(0, 0, 0)`. */
private val FLUID_SCAN_OFFSETS: IntArray = buildFluidScanOffsets(radiusXZ = 6, below = 3, above = 4)

private fun buildFluidScanOffsets(radiusXZ: Int, below: Int, above: Int): IntArray {
    val side = 2 * radiusXZ + 1
    val total = (below + above + 1) * side * side
    val coords = ArrayList<IntArray>(total)
    for (dy in -below..above) {
        for (dx in -radiusXZ..radiusXZ) {
            for (dz in -radiusXZ..radiusXZ) {
                coords.add(intArrayOf(dx, dy, dz))
            }
        }
    }
    coords.sortBy { it[0] * it[0] + it[1] * it[1] + it[2] * it[2] }
    val packed = IntArray(total * 3)
    for (i in coords.indices) {
        val c = coords[i]
        packed[i * 3] = c[0]
        packed[i * 3 + 1] = c[1]
        packed[i * 3 + 2] = c[2]
    }
    return packed
}

/**
 * Packs the dynamic 26.2 scene (world border, solid boats / shulkers / moving pistons, fluid currents,
 * cramming boxes, in-flight projectiles, explosives, nearby players) into the `WorldSceneHeader` blob
 * consumed by `tungsten_update_scene`. Layout mirrors `native/include/tungsten/SceneSnapshot.hpp`.
 *
 * The `write*` functions are pure (unit-testable without a game); [packAndUpload] runs on the game thread
 * into a preallocated off-heap buffer, so a tick allocates nothing natively.
 */
@Suppress("MagicNumber", "TooManyFunctions", "LongParameterList", "LargeClass")
object WorldScenePacker {

    const val HEADER_BYTES = 64L
    const val COLLIDER_BYTES = 32L
    const val FLUID_CELL_BYTES = 16L
    const val PUSH_ENTITY_BYTES = 32L
    const val PROJECTILE_BYTES = 48L
    const val EXPLOSIVE_BYTES = 32L
    const val TRACKED_PLAYER_BYTES = 64L

    const val MAX_COLLIDERS = 64
    const val MAX_FLUID_CELLS = 256
    const val MAX_PUSH_ENTITIES = 64
    const val MAX_PROJECTILES = 64
    const val MAX_EXPLOSIVES = 64
    const val MAX_TRACKED_PLAYERS = 32

    const val CAPACITY_BYTES = HEADER_BYTES +
        MAX_COLLIDERS * COLLIDER_BYTES +
        MAX_FLUID_CELLS * FLUID_CELL_BYTES +
        MAX_PUSH_ENTITIES * PUSH_ENTITY_BYTES +
        MAX_PROJECTILES * PROJECTILE_BYTES +
        MAX_EXPLOSIVES * EXPLOSIVE_BYTES +
        MAX_TRACKED_PLAYERS * TRACKED_PLAYER_BYTES

    // SceneColliderFlags / SceneProjectileKind / SceneExplosiveKind (SceneSnapshot.hpp)
    const val COLLIDER_BOAT = 1
    const val COLLIDER_SHULKER = 2
    const val COLLIDER_PISTON_MOVING = 3
    const val COLLIDER_OTHER = 4
    const val KIND_ARROW = 1
    const val KIND_TRIDENT = 2
    const val KIND_ENDER_PEARL = 3
    const val KIND_POTION = 4
    const val KIND_FIREBALL = 5
    /** Snowballs, eggs, experience bottles...: dodged, but never counted as damage */
    const val KIND_THROWABLE = 6
    const val EXPLOSIVE_END_CRYSTAL = 1
    const val EXPLOSIVE_PRIMED_TNT = 2
    const val EXPLOSIVE_RESPAWN_ANCHOR = 3
    const val EXPLOSIVE_BED = 4
    const val EXPLOSIVE_CREEPER = 5

    private const val CREEPER_NEAR_THREAT_RANGE = 8.0
    private const val CREEPER_MAX_FUSE_TICKS = 30

    private const val COLLIDER_RANGE = 32.0
    private const val PUSH_RANGE = 8.0
    private const val PROJECTILE_RANGE = 64.0
    private const val EXPLOSIVE_RANGE = 24.0
    private const val PLAYER_RANGE = 64.0
    private const val BLOCK_EXPLOSIVE_RADIUS = 6
    private const val BLOCK_EXPLOSIVE_SCAN_INTERVAL = 10
    private const val MIN_PROJECTILE_SPEED_SQ = 0.0025
    /** 10 blocks/tick: faster (plugin) projectiles would blow up the native swept-voxel scan; skip them */
    private const val MAX_PROJECTILE_SPEED_SQ = 100.0
    /** `ownerAndKind` keeps a signed 24-bit owner id; ids outside it are written as 0 ("no owner") */
    private const val OWNER_ID_MIN = -(1 shl 23)
    private const val OWNER_ID_MAX = (1 shl 23) - 1

    // ---------------------------------------------------------------- pure layout writers

    fun writeHeader(
        buf: MemorySegment,
        borderMinX: Double,
        borderMaxX: Double,
        borderMinZ: Double,
        borderMaxZ: Double,
        colliderCount: Int,
        fluidCellCount: Int,
        projectileCount: Int,
        explosiveCount: Int,
        trackedPlayerCount: Int,
        pushEntityCount: Int,
        ultrawarm: Boolean,
        selfEntityId: Int = 0,
    ) {
        buf.asSlice(0L, HEADER_BYTES).fill(0)
        buf.set(ValueLayout.JAVA_DOUBLE, 0L, borderMinX)
        buf.set(ValueLayout.JAVA_DOUBLE, 8L, borderMaxX)
        buf.set(ValueLayout.JAVA_DOUBLE, 16L, borderMinZ)
        buf.set(ValueLayout.JAVA_DOUBLE, 24L, borderMaxZ)
        buf.set(ValueLayout.JAVA_INT, 32L, colliderCount)
        buf.set(ValueLayout.JAVA_INT, 36L, fluidCellCount)
        buf.set(ValueLayout.JAVA_INT, 40L, projectileCount)
        buf.set(ValueLayout.JAVA_INT, 44L, explosiveCount)
        buf.set(ValueLayout.JAVA_INT, 48L, trackedPlayerCount)
        buf.set(ValueLayout.JAVA_INT, 52L, pushEntityCount)
        buf.set(ValueLayout.JAVA_BYTE, 56L, if (ultrawarm) 1 else 0)
        // 57..59 stay 0. Local-player rollouts (ignoreEntityId = 0) skip this pusher / collider natively
        buf.set(ValueLayout.JAVA_INT, 60L, selfEntityId)
    }

    fun writeBox(
        buf: MemorySegment,
        offset: Long,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        entityId: Int,
        flags: Int,
    ) {
        buf.set(ValueLayout.JAVA_FLOAT, offset, minX)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 4L, minY)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 8L, minZ)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 12L, maxX)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 16L, maxY)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 20L, maxZ)
        buf.set(ValueLayout.JAVA_INT, offset + 24L, entityId)
        buf.set(ValueLayout.JAVA_INT, offset + 28L, flags)
    }

    /** [flowX] / [flowZ] are the normalized `FluidState.getFlow` components scaled by 100 (native reads `raw * 0.01`). */
    fun writeFluidCell(
        buf: MemorySegment,
        offset: Long,
        x: Int, y: Int, z: Int,
        flowX: Int, flowZ: Int,
        level: Int,
        isLava: Boolean,
    ) {
        buf.set(ValueLayout.JAVA_INT, offset, x)
        buf.set(ValueLayout.JAVA_INT, offset + 4L, y)
        buf.set(ValueLayout.JAVA_INT, offset + 8L, z)
        buf.set(ValueLayout.JAVA_BYTE, offset + 12L, flowX.coerceIn(-127, 127).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 13L, flowZ.coerceIn(-127, 127).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 14L, level.coerceIn(0, 255).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 15L, if (isLava) 1 else 0)
    }

    fun writeProjectile(
        buf: MemorySegment,
        offset: Long,
        x: Float, y: Float, z: Float,
        vx: Float, vy: Float, vz: Float,
        gravity: Float,
        drag: Float,
        waterDrag: Float,
        radius: Float,
        entityId: Int,
        ownerId: Int,
        kind: Int,
    ) {
        buf.set(ValueLayout.JAVA_FLOAT, offset, x)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 4L, y)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 8L, z)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 12L, vx)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 16L, vy)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 20L, vz)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 24L, gravity)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 28L, drag)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 32L, waterDrag)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 36L, radius)
        buf.set(ValueLayout.JAVA_INT, offset + 40L, entityId)
        buf.set(ValueLayout.JAVA_INT, offset + 44L, packOwnerAndKind(ownerId, kind))
    }

    /**
     * bits 0..7 = kind, bits 8..31 = signed owner entity id (native decodes `ownerAndKind >> 8`).
     * An owner id that does not fit 24 signed bits is written as 0 instead of silently aliasing another id.
     */
    fun packOwnerAndKind(ownerId: Int, kind: Int): Int {
        val owner = if (ownerId in OWNER_ID_MIN..OWNER_ID_MAX) ownerId else 0
        return (owner shl 8) or (kind and 0xFF)
    }

    fun writeExplosive(
        buf: MemorySegment,
        offset: Long,
        x: Float, y: Float, z: Float,
        power: Float,
        fuseTicks: Int,
        entityOrBlockId: Int,
        kind: Int,
    ) {
        buf.set(ValueLayout.JAVA_FLOAT, offset, x)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 4L, y)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 8L, z)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 12L, power)
        buf.set(ValueLayout.JAVA_INT, offset + 16L, fuseTicks)
        buf.set(ValueLayout.JAVA_INT, offset + 20L, entityOrBlockId)
        buf.set(ValueLayout.JAVA_INT, offset + 24L, kind)
        buf.set(ValueLayout.JAVA_INT, offset + 28L, 0)
    }

    fun writeTrackedPlayer(buf: MemorySegment, offset: Long, entityId: Int, s: PlayerPhysicsSnapshot, input: NativeControlInput) {
        buf.asSlice(offset, TRACKED_PLAYER_BYTES).fill(0)
        buf.set(ValueLayout.JAVA_INT, offset, entityId)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 4L, s.x)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 8L, s.y)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 12L, s.z)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 16L, s.vx)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 20L, s.vy)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 24L, s.vz)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 28L, s.yaw)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 32L, s.pitch)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 36L, s.fallDistance)
        buf.set(ValueLayout.JAVA_INT, offset + 40L, TungstenAbi.playerFlagsOf(s))
        buf.set(ValueLayout.JAVA_BYTE, offset + 44L, input.forward.coerceIn(-1, 1).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 45L, input.strafe.coerceIn(-1, 1).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 46L, TungstenAbi.controlFlagsOf(input).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 47L, s.pose.toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 48L, s.speedAmp.toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 49L, s.jumpBoostAmp.toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 50L, s.levitationAmp.coerceIn(-1, 127).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 51L, s.depthStrider.toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 52L, if (s.hasLeatherBoots) 1 else 0)
    }

    // ---------------------------------------------------------------- live game-thread packing

    private val arena: Arena = Arena.ofAuto()
    private val sceneBuf: MemorySegment = arena.allocate(CAPACITY_BYTES, 8L)

    private val colliders = ArrayList<Entity>(MAX_COLLIDERS)
    private val pushers = ArrayList<LivingEntity>(MAX_PUSH_ENTITIES)
    private val projectiles = ArrayList<Projectile>(MAX_PROJECTILES)
    private val entityExplosives = ArrayList<Entity>(MAX_EXPLOSIVES)
    private val players = ArrayList<Player>(MAX_TRACKED_PLAYERS)
    private val fluidCells = ArrayList<FluidCell>(MAX_FLUID_CELLS)
    private val pistonBoxes = ArrayList<FloatArray>(16)

    /** Bed / respawn-anchor explosives are block scans, refreshed every [BLOCK_EXPLOSIVE_SCAN_INTERVAL] ticks. */
    private var blockExplosives: List<BlockExplosive> = emptyList()
    private var blockScanTick = 0

    internal fun fluidScanOffsetsCount(): Int = FLUID_SCAN_OFFSETS.size / 3

    internal fun fluidScanOffsetAt(index: Int): Triple<Int, Int, Int> {
        val base = index * 3
        return Triple(FLUID_SCAN_OFFSETS[base], FLUID_SCAN_OFFSETS[base + 1], FLUID_SCAN_OFFSETS[base + 2])
    }

    /**
     * Sorts [items] in ascending order of [distanceSq] and trims any entries beyond [maxCount]
     * so fixed native buffer caps always preserve the closest threats/colliders/fluid cells.
     */
    internal fun <T> capByDistanceSq(
        items: MutableList<T>,
        maxCount: Int,
        distanceSq: (T) -> Double,
    ) {
        if (maxCount <= 0) {
            items.clear()
            return
        }
        if (items.size > 1) {
            items.sortBy(distanceSq)
        }
        if (items.size > maxCount) {
            items.subList(maxCount, items.size).clear()
        }
    }

    internal class FluidCell(val x: Int, val y: Int, val z: Int, val flowX: Int, val flowZ: Int, val level: Int, val lava: Boolean)

    private class BlockExplosive(val pos: BlockPos, val kind: Int)

    private class CollectedCounts(var approaching: Int = 0)

    /**
     * Collects the scene around [self] and uploads it with one `tungsten_update_scene` call.
     * Must run on the game thread (reads live entities and chunks).
     */
    fun packAndUpload(ctx: Long, level: ClientLevel, self: Player, mirroredChunks: Int): SceneTelemetry {
        val t0 = System.nanoTime()
        val counts = collectEntities(level, self)
        collectFluidCells(level, self)
        collectPistonBoxes(level, self)
        if (blockScanTick++ % BLOCK_EXPLOSIVE_SCAN_INTERVAL == 0) {
            blockExplosives = scanBlockExplosives(level, self)
        }

        val border = level.worldBorder
        val ultrawarm = level.waterEvaporates
        val colliderCount = minOf(colliders.size + pistonBoxes.size, MAX_COLLIDERS)
        val explosiveCount = minOf(entityExplosives.size + blockExplosives.size, MAX_EXPLOSIVES)
        writeHeader(
            sceneBuf,
            // Vanilla's border collision shape uses floor(min) / ceil(max) (WorldBorder.StaticBorderExtent)
            borderMinX = floor(border.minX), borderMaxX = ceil(border.maxX),
            borderMinZ = floor(border.minZ), borderMaxZ = ceil(border.maxZ),
            colliderCount = colliderCount,
            fluidCellCount = fluidCells.size,
            projectileCount = projectiles.size,
            explosiveCount = explosiveCount,
            trackedPlayerCount = players.size,
            pushEntityCount = pushers.size,
            ultrawarm = ultrawarm,
            selfEntityId = self.id,
        )

        var cursor = HEADER_BYTES
        cursor = writeColliders(cursor, colliderCount)
        cursor = writeFluidCells(cursor)
        cursor = writePushers(cursor)
        cursor = writeProjectiles(cursor)
        cursor = writeExplosives(cursor, explosiveCount)
        cursor = writePlayers(cursor)

        TungstenNative.updateScene(ctx, sceneBuf, cursor.toInt())

        return SceneTelemetry(
            alwaysOnSync = true,
            solidColliders = colliderCount,
            fluidFlowCells = fluidCells.size,
            pushEntities = pushers.size,
            trackedPlayers = players.size,
            activeProjectiles = projectiles.size,
            approachingProjectiles = counts.approaching,
            activeExplosives = explosiveCount,
            worldBorderRadius = (border.maxX - border.minX) * 0.5,
            ultrawarm = ultrawarm,
            loadedChunks = mirroredChunks,
            uploadMicros = ((System.nanoTime() - t0) / 1_000L).toInt(),
        )
    }

    private fun collectEntities(level: ClientLevel, self: Player): CollectedCounts {
        colliders.clear()
        pushers.clear()
        projectiles.clear()
        entityExplosives.clear()
        players.clear()
        val counts = CollectedCounts()
        val vehicle = self.vehicle

        for (entity in level.entitiesForRendering()) {
            if (!entity.isAlive) continue
            val distSq = entity.distanceToSqr(self)
            if (distSq > PLAYER_RANGE * PLAYER_RANGE) continue
            collectSingleEntity(entity, self, vehicle, distSq)
        }
        capByDistanceSq(players, MAX_TRACKED_PLAYERS) { it.distanceToSqr(self) }
        capByDistanceSq(colliders, MAX_COLLIDERS) { it.distanceToSqr(self) }
        capByDistanceSq(pushers, MAX_PUSH_ENTITIES - 1) { it.distanceToSqr(self) }
        capByDistanceSq(projectiles, MAX_PROJECTILES) { it.distanceToSqr(self) }
        capByDistanceSq(entityExplosives, MAX_EXPLOSIVES) { it.distanceToSqr(self) }

        for (proj in projectiles) {
            if (isProjectileApproaching(proj, self)) counts.approaching++
        }
        // The local player pushes tracked players; simulations of self pass ignoreEntityId = self.id
        if (self.isPushable && pushers.size < MAX_PUSH_ENTITIES) pushers.add(self)
        return counts
    }

    private fun collectSingleEntity(entity: Entity, self: Player, vehicle: Entity?, distSq: Double) {
        when {
            entity is Projectile -> collectProjectile(entity, self, distSq)
            entity is EndCrystal || entity is PrimedTnt -> {
                if (distSq <= EXPLOSIVE_RANGE * EXPLOSIVE_RANGE) {
                    entityExplosives.add(entity)
                }
            }
            entity is Creeper -> {
                collectCreeperExplosive(entity, distSq)
                collectBody(entity, self, vehicle, distSq)
            }
            else -> collectBody(entity, self, vehicle, distSq)
        }
    }

    private fun collectCreeperExplosive(creeper: Creeper, distSq: Double) {
        if (shouldPackCreeperExplosive(
                isIgnited = creeper.isIgnited,
                swellDir = creeper.swellDir,
                swelling = creeper.getSwelling(0f),
                distSq = distSq,
            )
        ) {
            entityExplosives.add(creeper)
        }
    }

    private fun collectBody(entity: Entity, self: Player, vehicle: Entity?, distSq: Double) {
        if (entity === self) return
        if (entity is Player && !entity.isSpectator) {
            players.add(entity)
        }
        val solid = entity is AbstractBoat || entity is Shulker || entity.canBeCollidedWith(self)
        if (solid && entity !== vehicle && distSq <= COLLIDER_RANGE * COLLIDER_RANGE) {
            colliders.add(entity)
        } else if (entity is LivingEntity && entity.isPushable && distSq <= PUSH_RANGE * PUSH_RANGE) {
            pushers.add(entity)
        }
    }

    private fun collectProjectile(proj: Projectile, self: Player, distSq: Double) {
        if (proj.owner === self || isNeverAThreat(proj)) return
        val v = proj.deltaMovement
        val speedSq = v.lengthSqr()
        if (speedSq < MIN_PROJECTILE_SPEED_SQ || speedSq > MAX_PROJECTILE_SPEED_SQ) return
        if (distSq > PROJECTILE_RANGE * PROJECTILE_RANGE) return
        projectiles.add(proj)
    }

    private fun isProjectileApproaching(proj: Projectile, self: Player): Boolean {
        val v = proj.deltaMovement
        val toX = self.x - proj.x
        val toY = (self.y + 0.9) - proj.y
        val toZ = self.z - proj.z
        return toX * v.x + toY * v.y + toZ * v.z > -0.5
    }

    /** Stuck arrows, fishing hooks, fireworks (rocket boosts / crossbow rockets) and tridents flying home. */
    private fun isNeverAThreat(proj: Projectile): Boolean = when (proj) {
        is FishingHook, is FireworkRocketEntity -> true
        is ThrownTrident -> proj.isInGround || proj.clientSideReturnTridentTickCount != 0
        is AbstractArrow -> proj.isInGround
        else -> false
    }

    private fun collectFluidCells(level: ClientLevel, self: Player) {
        fluidCells.clear()
        scanFluidFlow(level, self.blockX, self.blockY, self.blockZ, fluidCells::add)
    }

    /**
     * The fluid cells with a non-zero current around block ([bx], [by], [bz]), at most [MAX_FLUID_CELLS],
     * ordered by ascending squared distance from `(bx, by, bz)` so cells nearest the player are never dropped.
     * Shared with the prediction trace recorder so traces carry the live scene's cells.
     */
    internal fun scanFluidFlow(level: ClientLevel, bx: Int, by: Int, bz: Int, sink: (FluidCell) -> Unit) {
        val pos = BlockPos.MutableBlockPos()
        var count = 0
        var idx = 0
        while (idx < FLUID_SCAN_OFFSETS.size && count < MAX_FLUID_CELLS) {
            val dx = FLUID_SCAN_OFFSETS[idx]
            val dy = FLUID_SCAN_OFFSETS[idx + 1]
            val dz = FLUID_SCAN_OFFSETS[idx + 2]
            idx += 3
            pos.set(bx + dx, by + dy, bz + dz)
            val fluid = level.getFluidState(pos)
            val cell = if (fluid.isEmpty) null else fluidCell(level, pos, fluid)
            if (cell != null) {
                sink(cell)
                count++
            }
        }
    }

    private fun fluidCell(level: ClientLevel, pos: BlockPos, fluid: FluidState): FluidCell? {
        val flow = fluid.getFlow(level, pos)
        val fx = (flow.x * 100.0).roundToInt()
        val fz = (flow.z * 100.0).roundToInt()
        if (fx == 0 && fz == 0) return null
        return FluidCell(pos.x, pos.y, pos.z, fx, fz, fluid.amount, fluid.`is`(FluidTags.LAVA))
    }

    private fun collectPistonBoxes(level: ClientLevel, self: Player) {
        pistonBoxes.clear()
        val cx0 = self.blockX shr 4
        val cz0 = self.blockZ shr 4
        for (cx in cx0 - 1..cx0 + 1) {
            for (cz in cz0 - 1..cz0 + 1) {
                val chunk = level.chunkSource.getChunk(cx, cz, false) ?: continue
                for (be in chunk.blockEntities.values) {
                    if (be !is PistonMovingBlockEntity) continue
                    val shape = be.getCollisionShape(level, be.blockPos)
                    if (shape.isEmpty) continue
                    val b = shape.bounds()
                    val p = be.blockPos
                    pistonBoxes.add(
                        floatArrayOf(
                            (p.x + b.minX).toFloat(), (p.y + b.minY).toFloat(), (p.z + b.minZ).toFloat(),
                            (p.x + b.maxX).toFloat(), (p.y + b.maxY).toFloat(), (p.z + b.maxZ).toFloat(),
                        ),
                    )
                }
            }
        }
        capByDistanceSq(pistonBoxes, 16) { box ->
            val dx = (box[0] + box[3]) * 0.5 - self.x
            val dy = (box[1] + box[4]) * 0.5 - self.y
            val dz = (box[2] + box[5]) * 0.5 - self.z
            dx * dx + dy * dy + dz * dz
        }
    }

    private fun scanBlockExplosives(level: ClientLevel, self: Player): List<BlockExplosive> {
        val bedsExplode = level.bedRule.explodes
        val anchorsExplode = !level.respawnAnchorWorks
        if (!bedsExplode && !anchorsExplode) return emptyList()
        val found = ArrayList<BlockExplosive>(4)
        val r = BLOCK_EXPLOSIVE_RADIUS
        val pos = BlockPos.MutableBlockPos()
        for (dx in -r..r) for (dy in -r..r) for (dz in -r..r) {
            pos.set(self.blockX + dx, self.blockY + dy, self.blockZ + dz)
            val kind = blockExplosiveKind(level.getBlockState(pos), bedsExplode, anchorsExplode)
            if (kind != 0) found.add(BlockExplosive(pos.immutable(), kind))
        }
        capByDistanceSq(found, MAX_EXPLOSIVES / 2) { b ->
            val dx = (b.pos.x + 0.5) - self.x
            val dy = (b.pos.y + 0.5) - self.y
            val dz = (b.pos.z + 0.5) - self.z
            dx * dx + dy * dy + dz * dz
        }
        return found
    }

    private fun blockExplosiveKind(state: BlockState, bedsExplode: Boolean, anchorsExplode: Boolean): Int {
        val block = state.block
        return when {
            bedsExplode && block is BedBlock -> EXPLOSIVE_BED
            anchorsExplode && block is RespawnAnchorBlock && state.getValue(RespawnAnchorBlock.CHARGE) > 0 ->
                EXPLOSIVE_RESPAWN_ANCHOR
            else -> 0
        }
    }

    private fun writeColliders(start: Long, count: Int): Long {
        var cursor = start
        var written = 0
        for (e in colliders) {
            if (written >= count) break
            val b = e.boundingBox
            val flags = when (e) {
                is AbstractBoat -> COLLIDER_BOAT
                is Shulker -> COLLIDER_SHULKER
                else -> COLLIDER_OTHER
            }
            writeBox(
                sceneBuf, cursor,
                b.minX.toFloat(), b.minY.toFloat(), b.minZ.toFloat(),
                b.maxX.toFloat(), b.maxY.toFloat(), b.maxZ.toFloat(),
                e.id, flags,
            )
            cursor += COLLIDER_BYTES
            written++
        }
        for ((i, box) in pistonBoxes.withIndex()) {
            if (written >= count) break
            // Negative synthetic ids: never 0 (0 means "no id") and never a real entity id
            writeBox(sceneBuf, cursor, box[0], box[1], box[2], box[3], box[4], box[5], -(i + 1), COLLIDER_PISTON_MOVING)
            cursor += COLLIDER_BYTES
            written++
        }
        return cursor
    }

    private fun writeFluidCells(start: Long): Long {
        var cursor = start
        for (c in fluidCells) {
            writeFluidCell(sceneBuf, cursor, c.x, c.y, c.z, c.flowX, c.flowZ, c.level, c.lava)
            cursor += FLUID_CELL_BYTES
        }
        return cursor
    }

    private fun writePushers(start: Long): Long {
        var cursor = start
        for (e in pushers) {
            val b = e.boundingBox
            writeBox(
                sceneBuf, cursor,
                b.minX.toFloat(), b.minY.toFloat(), b.minZ.toFloat(),
                b.maxX.toFloat(), b.maxY.toFloat(), b.maxZ.toFloat(),
                e.id, 0,
            )
            cursor += PUSH_ENTITY_BYTES
        }
        return cursor
    }

    private fun writeProjectiles(start: Long): Long {
        var cursor = start
        for (p in projectiles) {
            val v = p.deltaMovement
            val phys = ballisticsOf(p)
            writeProjectile(
                sceneBuf, cursor,
                p.x.toFloat(), p.y.toFloat(), p.z.toFloat(),
                v.x.toFloat(), v.y.toFloat(), v.z.toFloat(),
                gravity = if (p.isNoGravity) 0f else phys.gravity,
                drag = phys.drag,
                waterDrag = phys.waterDrag,
                radius = (p.bbWidth * 0.5f).coerceAtLeast(0.1f),
                entityId = p.id,
                ownerId = p.owner?.id ?: 0,
                kind = phys.kind,
            )
            cursor += PROJECTILE_BYTES
        }
        return cursor
    }

    private class Ballistics(val kind: Int, val gravity: Float, val drag: Float, val waterDrag: Float)

    private val ARROW = Ballistics(KIND_ARROW, 0.05f, 0.99f, 0.6f)
    private val TRIDENT = Ballistics(KIND_TRIDENT, 0.05f, 0.99f, 0.99f)
    private val PEARL = Ballistics(KIND_ENDER_PEARL, 0.03f, 0.99f, 0.8f)
    private val POTION = Ballistics(KIND_POTION, 0.05f, 0.99f, 0.8f)
    private val FIREBALL = Ballistics(KIND_FIREBALL, 0.0f, 1.0f, 1.0f)
    private val THROWN = Ballistics(KIND_THROWABLE, 0.03f, 0.99f, 0.8f)
    /** Flies like a fireball (constant velocity) but knocks back without damage: dodged, never counted as damage */
    private val WIND_CHARGE = Ballistics(KIND_THROWABLE, 0.0f, 1.0f, 1.0f)

    private fun ballisticsOf(p: Projectile): Ballistics = when (p) {
        is ThrownTrident -> TRIDENT
        is AbstractArrow -> ARROW
        is ThrownEnderpearl -> PEARL
        is AbstractThrownPotion -> POTION
        is AbstractWindCharge -> WIND_CHARGE
        // Fireballs keep accelerating along their heading: model them as constant velocity
        is AbstractHurtingProjectile -> FIREBALL
        else -> THROWN
    }

    internal fun shouldPackCreeperExplosive(
        isIgnited: Boolean,
        swellDir: Int,
        swelling: Float,
        distSq: Double,
    ): Boolean {
        if (distSq > EXPLOSIVE_RANGE * EXPLOSIVE_RANGE) return false
        val fusing = isIgnited || swellDir > 0 || swelling > 0.05f
        return fusing || distSq <= CREEPER_NEAR_THREAT_RANGE * CREEPER_NEAR_THREAT_RANGE
    }

    internal fun estimateCreeperFuseTicks(fusing: Boolean, swelling: Float): Int {
        if (!fusing) return -1
        return ((1.0f - swelling.coerceIn(0f, 1f)) * CREEPER_MAX_FUSE_TICKS)
            .roundToInt()
            .coerceIn(1, CREEPER_MAX_FUSE_TICKS)
    }

    private fun writeEntityExplosive(offset: Long, entity: Entity) {
        when (entity) {
            is PrimedTnt -> writeExplosive(
                buf = sceneBuf,
                offset = offset,
                x = entity.x.toFloat(),
                y = entity.y.toFloat(),
                z = entity.z.toFloat(),
                power = 4f,
                fuseTicks = entity.fuse,
                entityOrBlockId = entity.id,
                kind = EXPLOSIVE_PRIMED_TNT,
            )
            is Creeper -> {
                val swelling = entity.getSwelling(0f)
                val fusing = entity.isIgnited || entity.swellDir > 0 || swelling > 0.05f
                val power = entity.explosionRadius.toFloat() * (if (entity.isPowered) 2f else 1f)
                writeExplosive(
                    buf = sceneBuf,
                    offset = offset,
                    x = entity.x.toFloat(),
                    y = entity.y.toFloat(),
                    z = entity.z.toFloat(),
                    power = power,
                    fuseTicks = estimateCreeperFuseTicks(fusing, swelling),
                    entityOrBlockId = entity.id,
                    kind = EXPLOSIVE_CREEPER,
                )
            }
            else -> writeExplosive(
                buf = sceneBuf,
                offset = offset,
                x = entity.x.toFloat(),
                y = entity.y.toFloat(),
                z = entity.z.toFloat(),
                power = 6f,
                fuseTicks = -1,
                entityOrBlockId = entity.id,
                kind = EXPLOSIVE_END_CRYSTAL,
            )
        }
    }

    private fun writeExplosives(start: Long, count: Int): Long {
        var cursor = start
        var written = 0
        for (e in entityExplosives) {
            if (written >= count) break
            writeEntityExplosive(cursor, e)
            cursor += EXPLOSIVE_BYTES
            written++
        }
        for (b in blockExplosives) {
            if (written >= count) break
            writeExplosive(
                buf = sceneBuf,
                offset = cursor,
                x = b.pos.x + 0.5f,
                y = b.pos.y + 0.5f,
                z = b.pos.z + 0.5f,
                power = 5f,
                fuseTicks = -1,
                entityOrBlockId = 0,
                kind = b.kind,
            )
            cursor += EXPLOSIVE_BYTES
            written++
        }
        return cursor
    }

    private fun writePlayers(start: Long): Long {
        var cursor = start
        for (p in players) {
            writeTrackedPlayer(sceneBuf, cursor, p.id, observedSnapshot(p), guessedControl(p))
            cursor += TRACKED_PLAYER_BYTES
        }
        return cursor
    }

    /**
     * Physics snapshot of any player as other clients see it: velocity from the position delta
     * (remote `deltaMovement` is not synced), potion amplifiers, pose and armour-dependent flags.
     */
    fun observedSnapshot(p: Player, useOwnVelocity: Boolean = false): PlayerPhysicsSnapshot {
        val v = if (useOwnVelocity) p.deltaMovement else p.position().subtract(p.lastPos)
        val rawSpeedAmp = p.getEffect(MobEffects.SPEED)?.amplifier ?: -1
        val slownessAmp = p.getEffect(MobEffects.SLOWNESS)?.amplifier ?: -1
        return PlayerPhysicsSnapshot(
            x = p.x.toFloat(), y = p.y.toFloat(), z = p.z.toFloat(),
            vx = v.x.toFloat(), vy = v.y.toFloat(), vz = v.z.toFloat(),
            yaw = p.yRot, pitch = p.xRot,
            fallDistance = p.fallDistance.toFloat(),
            onGround = p.onGround(),
            sprinting = p.isSprinting,
            sneaking = p.isShiftKeyDown,
            touchingWater = p.isInWater,
            submergedWater = p.isUnderWater,
            swimming = p.isSwimming,
            touchedLava = p.isInLava,
            horizCollision = p.horizontalCollision,
            vertCollision = p.verticalCollision,
            pose = when {
                p.isSwimming || p.isVisuallyCrawling -> 2
                p.isShiftKeyDown -> 1
                else -> 0
            },
            speedAmp = rawSpeedAmp,
            jumpBoostAmp = p.getEffect(MobEffects.JUMP_BOOST)?.amplifier ?: -1,
            hasLeatherBoots = p.getItemBySlot(EquipmentSlot.FEET).`is`(Items.LEATHER_BOOTS),
            climbing = p.onClimbable(),
            slowFalling = p.hasEffect(MobEffects.SLOW_FALLING),
            gliding = p.isFallFlying,
            levitationAmp = p.getEffect(MobEffects.LEVITATION)?.amplifier ?: -1,
            depthStrider = depthStriderOf(p),
            eyeHeight = p.eyeHeight,
            boostTicks = AttachedRockets.boostTicksOf(p),
            jumpCooldown = if (useOwnVelocity) p.noJumpDelay.coerceIn(0, 255) else 0,
            slownessAmp = slownessAmp,
            swiftSneak = swiftSneakOf(p),
            dolphinsGrace = p.hasEffect(MobEffects.DOLPHINS_GRACE),
            usingItem = p.isUsingItem,
            stuckFlags = stuckFlagsOf(p),
            soulSpeed = soulSpeedOf(p),
        )
    }

    /** WATER_MOVEMENT_EFFICIENCY is `level / 3` per Depth Strider level; the kernel takes the level (0..3). */
    private fun depthStriderOf(p: Player): Int =
        (p.getAttributeValue(Attributes.WATER_MOVEMENT_EFFICIENCY) * 3.0).roundToInt().coerceIn(0, 3)

    /** SNEAKING_SPEED base is 0.3, +0.15 per Swift Sneak level (0..3). */
    private fun swiftSneakOf(p: Player): Int =
        ((p.getAttributeValue(Attributes.SNEAKING_SPEED) - 0.3) / 0.15).roundToInt().coerceIn(0, 3)

    /** Boots Soul Speed enchantment level (`0..3`), falling back to `MOVEMENT_EFFICIENCY` when active. */
    private fun soulSpeedOf(p: Player): Int {
        val fromEnchant = runCatching {
            val reg = p.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
            val holder = reg.getOrThrow(Enchantments.SOUL_SPEED)
            EnchantmentHelper.getItemEnchantmentLevel(holder, p.getItemBySlot(EquipmentSlot.FEET))
        }.getOrDefault(0)
        if (fromEnchant > 0) return fromEnchant.coerceIn(0, 3)
        return (p.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY) * 3.0).roundToInt().coerceIn(0, 3)
    }

    internal fun classifyStuckFlags(
        stuckX: Double,
        stuckY: Double,
        stuckZ: Double,
        inCobweb: Boolean = false,
        inBerryBush: Boolean = false,
        inPowderSnow: Boolean = false,
    ): Int {
        var flags = 0
        if (stuckX * stuckX + stuckY * stuckY + stuckZ * stuckZ > 1.0e-7) {
            when {
                stuckY <= 0.30 -> flags = flags or TungstenAbi.PEF_STUCK_WEB
                stuckY >= 1.20 -> flags = flags or TungstenAbi.PEF_STUCK_POWDER
                stuckX <= 0.85 && stuckY <= 0.85 -> flags = flags or TungstenAbi.PEF_STUCK_BERRY
            }
        }
        if (inCobweb) flags = flags or TungstenAbi.PEF_STUCK_WEB
        if (inBerryBush) flags = flags or TungstenAbi.PEF_STUCK_BERRY
        if (inPowderSnow) flags = flags or TungstenAbi.PEF_STUCK_POWDER
        return flags
    }

    internal fun stuckFlagsOf(p: Player): Int {
        val s = p.stuckSpeedMultiplier
        val feetPos = p.blockPosition()
        val level = p.level()
        val feetBlock = level.getBlockState(feetPos).block
        val headBlock = level.getBlockState(feetPos.above()).block
        return classifyStuckFlags(
            stuckX = s.x,
            stuckY = s.y,
            stuckZ = s.z,
            inCobweb = feetBlock === Blocks.COBWEB || headBlock === Blocks.COBWEB,
            inBerryBush = feetBlock === Blocks.SWEET_BERRY_BUSH || headBlock === Blocks.SWEET_BERRY_BUSH,
            inPowderSnow = feetBlock === Blocks.POWDER_SNOW,
        )
    }

    /** WASD / jump / sprint / sneak inferred from motion (`SimulatedPlayerInput.guessInput`). */
    fun guessedControl(p: Player): NativeControlInput {
        val guess = SimulatedPlayer.SimulatedPlayerInput.guessInput(p)
        val dir = guess.directionalInput
        return NativeControlInput(
            forward = (if (dir.forwards) 1 else 0) - (if (dir.backwards) 1 else 0),
            strafe = (if (dir.right) 1 else 0) - (if (dir.left) 1 else 0),
            jump = guess.keyPresses.jump,
            sneak = guess.keyPresses.shift,
            sprint = guess.sprinting,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0f,
            pitchDelta = 0f,
        )
    }
}
