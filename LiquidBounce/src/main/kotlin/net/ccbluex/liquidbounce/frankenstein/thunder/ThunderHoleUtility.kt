/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.thunder

import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import net.minecraft.core.SectionPos

/**
 * Fast hole detection and classification ported from ThunderHack-Recode's HoleUtility & HoleManager.
 *
 * Efficiently detects single bedrock, single obsidian, and 2-block safe holes for PvP/HvH combat
 * with strict world height bounds and chunk safety.
 */
object ThunderHoleUtility {

    val VECTOR_PATTERN = arrayOf(
        BlockPos(0, 0, 1),
        BlockPos(0, 0, -1),
        BlockPos(1, 0, 0),
        BlockPos(-1, 0, 0)
    )

    enum class HoleType {
        NONE, SINGLE_BEDROCK, SINGLE_OBSIDIAN, TWO_BLOCK
    }

    private const val SAFETY_NONE = 0
    private const val SAFETY_INDESTRUCTIBLE = 1
    private const val SAFETY_BEDROCK = 2

    fun isReplaceable(level: Level, pos: BlockPos): Boolean {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(pos.x), SectionPos.blockToSectionCoord(pos.z))) return false
        val state = level.getBlockState(pos)
        return state.isAir || state.canBeReplaced()
    }

    private fun getBlockSafety(state: BlockState): Int {
        val block = state.block
        return when {
            block == Blocks.BEDROCK -> SAFETY_BEDROCK
            block == Blocks.OBSIDIAN ||
            block == Blocks.CRYING_OBSIDIAN ||
            block == Blocks.RESPAWN_ANCHOR ||
            block == Blocks.NETHERITE_BLOCK ||
            block == Blocks.ENDER_CHEST ||
            block == Blocks.ANVIL ||
            block == Blocks.CHIPPED_ANVIL ||
            block == Blocks.DAMAGED_ANVIL -> SAFETY_INDESTRUCTIBLE
            else -> SAFETY_NONE
        }
    }

    fun checkHole(level: Level, pos: BlockPos): HoleType {
        // World height boundaries & chunk safety
        if (pos.y < level.minY + 1 || pos.y > level.maxY - 2) return HoleType.NONE
        if (!level.hasChunk(SectionPos.blockToSectionCoord(pos.x), SectionPos.blockToSectionCoord(pos.z))) return HoleType.NONE

        // Clearance: feet and head must be replaceable
        if (!isReplaceable(level, pos) || !isReplaceable(level, pos.above())) {
            return HoleType.NONE
        }

        // Check floor
        val downState = level.getBlockState(pos.below())
        val downSafety = getBlockSafety(downState)
        if (downSafety == SAFETY_NONE) return HoleType.NONE

        var bedrockCount = if (downSafety == SAFETY_BEDROCK) 1 else 0
        var indestructibleCount = 1

        for (vec in VECTOR_PATTERN) {
            val sideState = level.getBlockState(pos.offset(vec))
            val sideSafety = getBlockSafety(sideState)
            if (sideSafety == SAFETY_BEDROCK) {
                bedrockCount++
                indestructibleCount++
            } else if (sideSafety == SAFETY_INDESTRUCTIBLE) {
                indestructibleCount++
            }
        }

        if (bedrockCount == 5) return HoleType.SINGLE_BEDROCK
        if (indestructibleCount == 5) return HoleType.SINGLE_OBSIDIAN

        // Check 2-block hole
        for (vec in VECTOR_PATTERN) {
            val neighbor = pos.offset(vec)
            if (isReplaceable(level, neighbor) && isReplaceable(level, neighbor.above())) {
                val neighborDownState = level.getBlockState(neighbor.below())
                if (getBlockSafety(neighborDownState) == SAFETY_NONE) continue

                var valid2Block = true
                for (s in VECTOR_PATTERN) {
                    val s1 = pos.offset(s)
                    if (s1 != neighbor && getBlockSafety(level.getBlockState(s1)) == SAFETY_NONE) {
                        valid2Block = false
                        break
                    }
                    val s2 = neighbor.offset(s)
                    if (s2 != pos && getBlockSafety(level.getBlockState(s2)) == SAFETY_NONE) {
                        valid2Block = false
                        break
                    }
                }
                if (valid2Block) return HoleType.TWO_BLOCK
            }
        }

        return HoleType.NONE
    }

    fun isSingleHole(level: Level, pos: BlockPos): Boolean {
        val type = checkHole(level, pos)
        return type == HoleType.SINGLE_BEDROCK || type == HoleType.SINGLE_OBSIDIAN
    }

    fun isSafeHole(level: Level, pos: BlockPos): Boolean {
        val type = checkHole(level, pos)
        return type != HoleType.NONE
    }

    fun getSurroundPoses(from: Vec3): List<BlockPos> {
        val feet = BlockPos.containing(from.x, from.y, from.z)
        return listOf(
            feet.north(),
            feet.south(),
            feet.east(),
            feet.west()
        )
    }
}
