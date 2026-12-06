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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.tags.TagKey
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.AbstractFurnaceBlock
import net.minecraft.world.level.block.BarrelBlock
import net.minecraft.world.level.block.BaseFireBlock
import net.minecraft.world.level.block.BasePressurePlateBlock
import net.minecraft.world.level.block.BeaconBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.BrewingStandBlock
import net.minecraft.world.level.block.CampfireBlock
import net.minecraft.world.level.block.CarpetBlock
import net.minecraft.world.level.block.CaveVinesBlock
import net.minecraft.world.level.block.CaveVinesPlantBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.DispenserBlock
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.EnderChestBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.FenceBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.HoneyBlock
import net.minecraft.world.level.block.HopperBlock
import net.minecraft.world.level.block.LadderBlock
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.MossyCarpetBlock
import net.minecraft.world.level.block.PowderSnowBlock
import net.minecraft.world.level.block.ScaffoldingBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.SlimeBlock
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.level.block.SoulSandBlock
import net.minecraft.world.level.block.SpawnerBlock
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.TwistingVinesBlock
import net.minecraft.world.level.block.TwistingVinesPlantBlock
import net.minecraft.world.level.block.VineBlock
import net.minecraft.world.level.block.WallBlock
import net.minecraft.world.level.block.WebBlock
import net.minecraft.world.level.block.WeepingVinesBlock
import net.minecraft.world.level.block.WeepingVinesPlantBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Half
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.level.material.Fluid
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.level.material.Fluids
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.util.Locale
import kotlin.math.roundToInt

enum class VoxelShapeKind(val id: Int) {
    EMPTY(0),
    FULL_CUBE(1),
    BOTTOM_SLAB(2),
    TOP_SLAB(3),
    STAIR(4),
    FENCE_WALL_1_5(5),
    CARPET(6),
    SNOW_LAYER(7),
    TRAPDOOR_BOTTOM(8),
    TRAPDOOR_TOP(9),
    TRAPDOOR_OPEN(10),
    LADDER(11),
    CUSTOM_BOX(12),
}

@Suppress("MagicNumber")
object VoxelFlags {
    const val NONE = 0
    const val WATER = 1 shl 0
    const val LAVA = 1 shl 1
    const val CLIMBABLE = 1 shl 2
    const val SLIME = 1 shl 3
    const val HONEY = 1 shl 4
    const val SOUL_SAND = 1 shl 5
    const val COBWEB = 1 shl 6
    const val POWDER_SNOW = 1 shl 7
    const val HAZARD_LETHAL = 1 shl 8
    const val AVOID_BREAKING = 1 shl 9
    const val REPLACEABLE = 1 shl 10
    const val CAN_PLACE_AGAINST = 1 shl 11
    const val FALLING_BLOCK = 1 shl 12
    const val CACTUS = 1 shl 13
    const val BERRY_BUSH = 1 shl 14
    const val FIRE = 1 shl 15
    const val PRESSURE_PLATE = 1 shl 16
    const val MAGMA = 1 shl 17
    const val WITHER_ROSE = 1 shl 18
}

data class VoxelArchetypeProfile(
    val shapeKind: VoxelShapeKind,
    val shapeMeta: Int = 0,
    val fluidLevel: Int = 0,
    val flowX: Int = 0,
    val flowZ: Int = 0,
    val customMinX16: Int = 0,
    val customMinY16: Int = 0,
    val customMinZ16: Int = 0,
    val customMaxX16: Int = 0,
    val customMaxY16: Int = 0,
    val customMaxZ16: Int = 0,
    val flags: Int = VoxelFlags.NONE,
    val slipperiness: Float = 0.6f,
    val velMulXZ: Float = 1.0f,
    val velMulY: Float = 1.0f,
    val breakTicks: Float = Float.POSITIVE_INFINITY,
)

/**
 * Deduplicates all ~28k Mojmap 1.21.11 [BlockState]s into `< 512` compact 64-byte `VoxelPhysicsProps`
 * archetypes so an entire 16-section chunk column fits in a 512 KB Unified Memory slab (`uint16_t` per block).
 *
 * Hazard & break/place classifications cite:
 * - Baritone `MovementHelper.java:108-235` (`avoidWalkingInto`, `canWalkThrough`, `canPlaceAgainst`)
 * - Tungsten `RouteHazards.java:36-92`, `BreakRules.java:24-68`, `PlaceRules.java:31-79`
 */
@Suppress("MagicNumber", "CyclomaticComplexMethod", "CognitiveComplexMethod", "ComplexCondition", "LongMethod", "TooManyFunctions")
class VoxelArchetypeRegistry {

    private val arena: Arena = Arena.ofAuto()
    private val profiles = ArrayList<VoxelArchetypeProfile>(256)
    private val profileToId = HashMap<VoxelArchetypeProfile, Int>(256)
    /** Published by reference (replaced wholesale, never mutated) so [registeredArchetypeIdOf] needs no lock. */
    @Volatile
    private var stateIdToArchetype = ShortArray(0)
    private var nativeTable: MemorySegment = arena.allocate(4096L * TungstenNative.VOXEL_PROPS_BYTES, 64L)

    @Volatile
    private var uploadedCount = 0
    @Volatile
    private var needsUpload = false
    private var registeredWithBoundTags = false
    private var disallowedBreakIds: Set<String> = emptySet()
    private var disallowedInitialized = false

    val archetypeCount: Int
        @Synchronized get() = profiles.size

    init {
        resetProfilesToAirOnly()
    }

    companion object {
        internal fun parseDisallowedBreakIds(setting: String?): Set<String> = setting
            ?.split(',')
            ?.asSequence()
            ?.map { it.trim().removePrefix("minecraft:").lowercase(Locale.ENGLISH) }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
    }

    private fun resetProfilesToAirOnly() {
        profiles.clear()
        profileToId.clear()
        uploadedCount = 0
        needsUpload = false
        // Archetype 0 is unconditionally pure replaceable AIR
        registerProfile(
            VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.EMPTY,
                flags = VoxelFlags.REPLACEABLE,
                slipperiness = 0.6f,
                velMulXZ = 1.0f,
                velMulY = 1.0f,
                breakTicks = 0.0f,
            ),
        )
    }

    private fun areBlockTagsBound(): Boolean =
        runCatching { Blocks.STONE.defaultBlockState().`is`(BlockTags.CLIMBABLE); true }.getOrDefault(false)

    @Synchronized
    fun ensureAllRegistered() {
        val totalStates = Block.BLOCK_STATE_REGISTRY.size()
        val tagsNowBound = areBlockTagsBound()
        if (stateIdToArchetype.size >= totalStates && totalStates > 0 && (registeredWithBoundTags || !tagsNowBound)) {
            return
        }
        if (!disallowedInitialized) {
            disallowedBreakIds = runCatching {
                parseDisallowedBreakIds(BaritoneService.getSetting("blocksToDisallowBreaking"))
            }.getOrDefault(emptySet())
            disallowedInitialized = true
        }
        if (stateIdToArchetype.isNotEmpty() && tagsNowBound && !registeredWithBoundTags) {
            resetProfilesToAirOnly()
        }
        val map = ShortArray(totalStates)
        for (rawId in 0 until totalStates) {
            val state = Block.BLOCK_STATE_REGISTRY.byId(rawId) ?: continue
            val profile = classifyBlockState(state, tagsNowBound)
            val id = registerProfile(profile)
            map[rawId] = id.toShort()
        }
        stateIdToArchetype = map
        registeredWithBoundTags = tagsNowBound
        needsUpload = true
    }

    /**
     * Reconciles user-protected blocks from Baritone's `blocksToDisallowBreaking` without
     * renumbering existing archetype IDs. Returns `true` when any block state mapping changed.
     */
    @Synchronized
    fun syncDisallowedBreakBlocks(setting: String?): Boolean {
        val parsed = parseDisallowedBreakIds(setting)
        disallowedInitialized = true
        if (parsed == disallowedBreakIds) return false
        val changedIds = (disallowedBreakIds - parsed) + (parsed - disallowedBreakIds)
        disallowedBreakIds = parsed
        if (stateIdToArchetype.isEmpty()) return true
        val totalStates = Block.BLOCK_STATE_REGISTRY.size()
        val tagsNowBound = registeredWithBoundTags
        val updated = stateIdToArchetype.copyOf()
        var anyStateChanged = false
        for (rawId in 0 until minOf(totalStates, updated.size)) {
            val state = Block.BLOCK_STATE_REGISTRY.byId(rawId) ?: continue
            val path = BuiltInRegistries.BLOCK.getKey(state.block).path.lowercase(Locale.ENGLISH)
            if (path !in changedIds) continue
            val newId = registerProfile(classifyBlockState(state, tagsNowBound)).toShort()
            if (updated[rawId] != newId) {
                updated[rawId] = newId
                anyStateChanged = true
            }
        }
        if (anyStateChanged) {
            stateIdToArchetype = updated
            needsUpload = true
        }
        return anyStateChanged
    }

    fun archetypeIdOf(state: BlockState): Int {
        ensureAllRegistered()
        return registeredArchetypeIdOf(state)
    }

    /**
     * Lock-free lookup for hot loops: the caller must have called [ensureAllRegistered] first
     * (once per chunk / packet, not per block). Unknown states map to AIR (0), like [archetypeIdOf].
     */
    fun registeredArchetypeIdOf(state: BlockState): Int {
        val raw = Block.getId(state)
        val table = stateIdToArchetype
        return if (raw in table.indices) table[raw].toInt() and 0xFFFF else 0
    }

    @Synchronized
    fun propsOf(state: BlockState): VoxelArchetypeProfile {
        val id = archetypeIdOf(state)
        return profiles.getOrElse(id) { profiles[0] }
    }

    @Synchronized
    fun propsById(id: Int): VoxelArchetypeProfile = profiles.getOrElse(id) { profiles[0] }

    @Synchronized
    fun uploadToNative(ctx: Long) {
        ensureAllRegistered()
        if (ctx == 0L || profiles.isEmpty()) return
        TungstenNative.setArchetypes(ctx, nativeTable, profiles.size)
        uploadedCount = profiles.size
        needsUpload = false
    }

    /** The registered `VoxelPhysicsProps` table exactly as [uploadToNative] sends it (prediction traces). */
    @Synchronized
    fun tableBytes(): ByteArray {
        ensureAllRegistered()
        return nativeTable.asSlice(0L, profiles.size * TungstenNative.VOXEL_PROPS_BYTES).toArray(ValueLayout.JAVA_BYTE)
    }

    @Synchronized
    fun uploadIfDirty(ctx: Long) {
        if (needsUpload || uploadedCount != profiles.size) {
            uploadToNative(ctx)
        }
    }

    private fun registerProfile(profile: VoxelArchetypeProfile): Int {
        profileToId[profile]?.let { return it }
        val nextId = profiles.size.coerceAtMost(4095)
        if (profiles.size >= 4096) return nextId
        profiles.add(profile)
        profileToId[profile] = nextId
        writeProfile(nativeTable, nextId, profile)
        return nextId
    }

    private fun writeProfile(seg: MemorySegment, index: Int, p: VoxelArchetypeProfile) {
        val base = index * TungstenNative.VOXEL_PROPS_BYTES
        seg.asSlice(base, TungstenNative.VOXEL_PROPS_BYTES).fill(0)
        seg.set(ValueLayout.JAVA_BYTE, base + 0L, p.shapeKind.id.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 1L, p.shapeMeta.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 2L, p.fluidLevel.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 3L, p.flowX.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 4L, p.flowZ.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 5L, p.customMinX16.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 6L, p.customMinY16.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 7L, p.customMinZ16.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 8L, p.customMaxX16.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 9L, p.customMaxY16.toByte())
        seg.set(ValueLayout.JAVA_BYTE, base + 10L, p.customMaxZ16.toByte())
        seg.set(ValueLayout.JAVA_INT, base + 12L, p.flags)
        seg.set(ValueLayout.JAVA_FLOAT, base + 16L, p.slipperiness)
        seg.set(ValueLayout.JAVA_FLOAT, base + 20L, p.velMulXZ)
        seg.set(ValueLayout.JAVA_FLOAT, base + 24L, p.velMulY)
        seg.set(ValueLayout.JAVA_FLOAT, base + 28L, p.breakTicks)
    }

    private fun safeBlockTag(state: BlockState, tag: TagKey<Block>, tagsBound: Boolean): Boolean =
        tagsBound && runCatching { state.`is`(tag) }.getOrDefault(false)

    private fun safeFluidTag(fluid: FluidState, tag: TagKey<Fluid>, tagsBound: Boolean): Boolean =
        tagsBound && runCatching { fluid.`is`(tag) }.getOrDefault(false)

    private fun isWaterFluid(fluid: FluidState, tagsBound: Boolean): Boolean =
        fluid.type === Fluids.WATER || fluid.type === Fluids.FLOWING_WATER || safeFluidTag(fluid, FluidTags.WATER, tagsBound)

    private fun isLavaFluid(fluid: FluidState, tagsBound: Boolean): Boolean =
        fluid.type === Fluids.LAVA || fluid.type === Fluids.FLOWING_LAVA || safeFluidTag(fluid, FluidTags.LAVA, tagsBound)

    private fun isClimbableBlock(state: BlockState, block: Block, tagsBound: Boolean): Boolean =
        block is LadderBlock ||
            block is VineBlock ||
            block is ScaffoldingBlock ||
            block is CaveVinesBlock ||
            block is CaveVinesPlantBlock ||
            block is TwistingVinesBlock ||
            block is TwistingVinesPlantBlock ||
            block is WeepingVinesBlock ||
            block is WeepingVinesPlantBlock ||
            safeBlockTag(state, BlockTags.CLIMBABLE, tagsBound)

    private fun classifyBlockState(state: BlockState, tagsBound: Boolean): VoxelArchetypeProfile {
        if (state.isAir) {
            return profiles[0]
        }

        val block = state.block
        val fluid = state.fluidState
        var flags = VoxelFlags.NONE
        var fluidLevel = 0

        if (!fluid.isEmpty) {
            fluidLevel = if (fluid.isSource) 8 else fluid.amount.coerceIn(1, 8)
            if (isWaterFluid(fluid, tagsBound)) {
                flags = flags or VoxelFlags.WATER
            } else if (isLavaFluid(fluid, tagsBound)) {
                flags = flags or VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL
            }
        }

        if (state.canBeReplaced()) {
            flags = flags or VoxelFlags.REPLACEABLE
        }
        if (isClimbableBlock(state, block, tagsBound)) {
            flags = flags or VoxelFlags.CLIMBABLE
        }
        if (block is SlimeBlock) flags = flags or VoxelFlags.SLIME
        if (block is HoneyBlock) flags = flags or VoxelFlags.HONEY
        if (block is SoulSandBlock) flags = flags or VoxelFlags.SOUL_SAND
        if (block is WebBlock) flags = flags or VoxelFlags.COBWEB
        if (block is PowderSnowBlock) flags = flags or VoxelFlags.POWDER_SNOW
        if (block is FallingBlock) flags = flags or VoxelFlags.FALLING_BLOCK

        // Baritone MovementHelper.java:108-145 & RouteHazards.java:36-74 — contact/fire/portal hazards
        // Note: PowderSnowBlock is intentionally NOT marked HAZARD_LETHAL so trapped agents break out!
        if (isContactLethal(state, block, tagsBound)) {
            flags = flags or VoxelFlags.HAZARD_LETHAL
        }
        flags = flags or hazardKindFlags(state, block, tagsBound)

        // PlaceRules.java:31-58 & Baritone MovementHelper.canPlaceAgainst
        val isFullBlock = runCatching {
            state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
        }.getOrDefault(false)
        if (isFullBlock || block is SlabBlock || block is StairBlock) {
            flags = flags or VoxelFlags.CAN_PLACE_AGAINST
        }

        // BreakRules.java:24-52 — unbreakable or container/spawner blocks to avoid mining through
        val destroySpeed = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
        val breakTicks = quantizeBreakTicks(state, block, destroySpeed)
        if (!breakTicks.isFinite()) {
            flags = flags or VoxelFlags.AVOID_BREAKING
        }

        val slip = quantizeSlipperiness(block.friction)
        val velXZ = quantizeFactor(block.speedFactor)
        val velY = if (block is WebBlock) 0.05f else quantizeFactor(block.jumpFactor)

        return buildShapeProfile(state, block, flags, fluidLevel, slip, velXZ, velY, breakTicks)
    }

    /** Fine-grained hazard kinds reported per tick as native `hazardBits` (prediction core). */
    private fun hazardKindFlags(state: BlockState, block: Block, tagsBound: Boolean): Int {
        var f = 0
        if (block === Blocks.CACTUS) f = f or VoxelFlags.CACTUS
        if (block === Blocks.SWEET_BERRY_BUSH) f = f or VoxelFlags.BERRY_BUSH
        if (block is BaseFireBlock || block is CampfireBlock || safeBlockTag(state, BlockTags.FIRE, tagsBound)) {
            f = f or VoxelFlags.FIRE
        }
        if (block is BasePressurePlateBlock) f = f or VoxelFlags.PRESSURE_PLATE
        if (block === Blocks.MAGMA_BLOCK) f = f or VoxelFlags.MAGMA
        if (block === Blocks.WITHER_ROSE) f = f or VoxelFlags.WITHER_ROSE
        return f
    }

    private fun isContactLethal(state: BlockState, block: Block, tagsBound: Boolean): Boolean =
        block is BaseFireBlock ||
            block is CampfireBlock ||
            safeBlockTag(state, BlockTags.FIRE, tagsBound) ||
            safeBlockTag(state, BlockTags.CAMPFIRES, tagsBound) ||
            block === Blocks.LAVA ||
            block === Blocks.CACTUS ||
            block === Blocks.SWEET_BERRY_BUSH ||
            block === Blocks.WITHER_ROSE ||
            block === Blocks.MAGMA_BLOCK ||
            block === Blocks.NETHER_PORTAL ||
            block === Blocks.END_PORTAL

    private fun isProtectedContainerOrSpawner(block: Block): Boolean =
        block is ChestBlock ||
            block is BarrelBlock ||
            block is ShulkerBoxBlock ||
            block is SpawnerBlock ||
            block is AbstractFurnaceBlock ||
            block is HopperBlock ||
            block is DispenserBlock ||
            block is BrewingStandBlock ||
            block is BeaconBlock ||
            block is EnderChestBlock

    private fun isDisallowedToBreak(block: Block): Boolean {
        if (disallowedBreakIds.isEmpty()) return false
        val path = BuiltInRegistries.BLOCK.getKey(block).path.lowercase(Locale.ENGLISH)
        return path in disallowedBreakIds
    }

    private fun quantizeBreakTicks(state: BlockState, block: Block, destroySpeed: Float): Float {
        if (destroySpeed < 0f ||
            block === Blocks.BEDROCK ||
            block === Blocks.BARRIER ||
            block === Blocks.END_PORTAL_FRAME ||
            block === Blocks.REINFORCED_DEEPSLATE ||
            block is LiquidBlock ||
            isProtectedContainerOrSpawner(block) ||
            isDisallowedToBreak(block)
        ) {
            return Float.POSITIVE_INFINITY
        }
        if (destroySpeed == 0f) return 1.0f
        // Quantize mining durations into coarse buckets so 28k decorative variants share archetypes (< 512 total!)
        val baseTicks = if (state.requiresCorrectToolForDrops()) destroySpeed * 6.0f else destroySpeed * 4.0f
        return when {
            baseTicks <= 3.0f -> 2.0f
            baseTicks <= 10.0f -> 8.0f
            baseTicks <= 30.0f -> 20.0f
            else -> 60.0f
        }
    }

    private fun quantizeSlipperiness(raw: Float): Float = when {
        raw >= 0.985f -> 0.989f
        raw >= 0.95f -> 0.98f
        raw >= 0.75f -> 0.8f
        else -> 0.6f
    }

    private fun quantizeFactor(raw: Float): Float = ((raw * 20.0f).roundToInt()) / 20.0f

    private fun facingMeta(dir: Direction): Int = when (dir) {
        Direction.NORTH -> 0
        Direction.SOUTH -> 1
        Direction.WEST -> 2
        Direction.EAST -> 3
        else -> 0
    }

    private fun buildShapeProfile(
        state: BlockState,
        block: Block,
        flags: Int,
        fluidLevel: Int,
        slip: Float,
        velXZ: Float,
        velY: Float,
        breakTicks: Float,
    ): VoxelArchetypeProfile {
        if (block is CarpetBlock || block is MossyCarpetBlock) {
            // G82: thin 1/16th block carpet (moss carpet, wool carpet)
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.CARPET,
                fluidLevel = fluidLevel,
                flags = flags and VoxelFlags.REPLACEABLE.inv(),
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = if (breakTicks.isFinite()) minOf(breakTicks, 3.0f) else 3.0f,
            )
        }
        if (block is SnowLayerBlock) {
            val layers = state.getValue(SnowLayerBlock.LAYERS)
            val snowFlags = if (layers == 1) flags or VoxelFlags.REPLACEABLE else flags
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.SNOW_LAYER,
                shapeMeta = layers,
                fluidLevel = fluidLevel,
                flags = snowFlags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is SoulSandBlock || block is HoneyBlock) {
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.CUSTOM_BOX,
                fluidLevel = fluidLevel,
                customMinX16 = if (block is HoneyBlock) 1 else 0,
                customMinY16 = 0,
                customMinZ16 = if (block is HoneyBlock) 1 else 0,
                customMaxX16 = if (block is HoneyBlock) 15 else 16,
                customMaxY16 = if (block is SoulSandBlock) 14 else 15,
                customMaxZ16 = if (block is HoneyBlock) 15 else 16,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is SlabBlock) {
            return when (state.getValue(SlabBlock.TYPE)) {
                SlabType.BOTTOM -> VoxelArchetypeProfile(
                    shapeKind = VoxelShapeKind.BOTTOM_SLAB,
                    fluidLevel = fluidLevel,
                    flags = flags,
                    slipperiness = slip,
                    velMulXZ = velXZ,
                    velMulY = velY,
                    breakTicks = breakTicks,
                )
                SlabType.TOP -> VoxelArchetypeProfile(
                    shapeKind = VoxelShapeKind.TOP_SLAB,
                    fluidLevel = fluidLevel,
                    flags = flags,
                    slipperiness = slip,
                    velMulXZ = velXZ,
                    velMulY = velY,
                    breakTicks = breakTicks,
                )
                SlabType.DOUBLE -> VoxelArchetypeProfile(
                    shapeKind = VoxelShapeKind.FULL_CUBE,
                    fluidLevel = fluidLevel,
                    flags = flags,
                    slipperiness = slip,
                    velMulXZ = velXZ,
                    velMulY = velY,
                    breakTicks = breakTicks,
                )
            }
        }
        if (block is StairBlock) {
            val facing = facingMeta(state.getValue(StairBlock.FACING))
            val topBit = if (state.getValue(StairBlock.HALF) == Half.TOP) 4 else 0
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.STAIR,
                shapeMeta = facing or topBit,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is DoorBlock && (state.getValue(DoorBlock.OPEN) || block.type().canOpenByHand())) {
            // Open doors are walkable; closed hand-openable doors (wooden/copper) are passable to the
            // planner and auto-opened by TungstenEngine on approach, while closed iron doors stay solid.
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.EMPTY,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is FenceGateBlock) {
            // Fence gates are always hand-openable in vanilla; TungstenEngine opens closed gates on approach.
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.EMPTY,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is FenceBlock || block is WallBlock) {
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.FENCE_WALL_1_5,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is TrapDoorBlock) {
            val open = state.getValue(TrapDoorBlock.OPEN)
            val kind = when {
                open -> VoxelShapeKind.TRAPDOOR_OPEN
                state.getValue(TrapDoorBlock.HALF) == Half.TOP -> VoxelShapeKind.TRAPDOOR_TOP
                else -> VoxelShapeKind.TRAPDOOR_BOTTOM
            }
            return VoxelArchetypeProfile(
                shapeKind = kind,
                shapeMeta = facingMeta(state.getValue(TrapDoorBlock.FACING)),
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is LadderBlock) {
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.LADDER,
                shapeMeta = facingMeta(state.getValue(LadderBlock.FACING)),
                fluidLevel = fluidLevel,
                flags = flags or VoxelFlags.CLIMBABLE,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (block is PowderSnowBlock) {
            // Leather-boots support handled dynamically in getVoxelBoxes / Metal kernel via VF_POWDER_SNOW!
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.EMPTY,
                fluidLevel = fluidLevel,
                flags = flags or VoxelFlags.POWDER_SNOW,
                slipperiness = slip,
                velMulXZ = 0.9f,
                velMulY = 1.5f,
                breakTicks = 4.0f,
            )
        }

        val shape = runCatching {
            state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
        }.getOrNull()
        if (shape == null || shape.isEmpty) {
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.EMPTY,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }
        if (Block.isShapeFullBlock(shape)) {
            return VoxelArchetypeProfile(
                shapeKind = VoxelShapeKind.FULL_CUBE,
                fluidLevel = fluidLevel,
                flags = flags,
                slipperiness = slip,
                velMulXZ = velXZ,
                velMulY = velY,
                breakTicks = breakTicks,
            )
        }

        val bounds = shape.bounds()
        val x0 = ((bounds.minX * 8.0).roundToInt() * 2).coerceIn(0, 16)
        val y0 = ((bounds.minY * 8.0).roundToInt() * 2).coerceIn(0, 16)
        val z0 = ((bounds.minZ * 8.0).roundToInt() * 2).coerceIn(0, 16)
        val x1 = ((bounds.maxX * 8.0).roundToInt() * 2).coerceIn(x0.coerceAtLeast(2), 16)
        val y1 = ((bounds.maxY * 8.0).roundToInt() * 2).coerceIn(y0.coerceAtLeast(2), 24)
        val z1 = ((bounds.maxZ * 8.0).roundToInt() * 2).coerceIn(z0.coerceAtLeast(2), 16)
        return VoxelArchetypeProfile(
            shapeKind = VoxelShapeKind.CUSTOM_BOX,
            fluidLevel = fluidLevel,
            customMinX16 = x0,
            customMinY16 = y0,
            customMinZ16 = z0,
            customMaxX16 = x1,
            customMaxY16 = y1,
            customMaxZ16 = z1,
            flags = flags,
            slipperiness = slip,
            velMulXZ = velXZ,
            velMulY = velY,
            breakTicks = breakTicks,
        )
    }
}
