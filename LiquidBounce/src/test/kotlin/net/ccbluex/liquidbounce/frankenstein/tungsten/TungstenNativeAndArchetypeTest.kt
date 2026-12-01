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

import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@Suppress("LongMethod")
class TungstenNativeAndArchetypeTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `VoxelArchetypeRegistry deduplicates vanilla BlockState registry below 512 archetypes`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()

        assertTrue(registry.archetypeCount in 16..511, "Expected < 512 archetypes, got ${registry.archetypeCount}")

        val airId = registry.archetypeIdOf(Blocks.AIR.defaultBlockState())
        assertEquals(0, airId, "AIR must map to archetype 0")

        val blueIce = registry.propsOf(Blocks.BLUE_ICE.defaultBlockState())
        assertEquals(0.989f, blueIce.slipperiness, 1e-4f)
        assertEquals(VoxelShapeKind.FULL_CUBE, blueIce.shapeKind)

        val soulSand = registry.propsOf(Blocks.SOUL_SAND.defaultBlockState())
        assertEquals(0.4f, soulSand.velMulXZ, 1e-4f)
        assertEquals(VoxelShapeKind.CUSTOM_BOX, soulSand.shapeKind)
        assertEquals(14, soulSand.customMaxY16)

        val powderSnow = registry.propsOf(Blocks.POWDER_SNOW.defaultBlockState())
        assertTrue((powderSnow.flags and VoxelFlags.POWDER_SNOW) != 0)
        assertEquals(0, powderSnow.flags and VoxelFlags.HAZARD_LETHAL, "Powder snow is escapable, not lethal")

        val mossCarpet = registry.propsOf(Blocks.MOSS_CARPET.defaultBlockState())
        assertEquals(VoxelShapeKind.CARPET, mossCarpet.shapeKind)
        assertEquals(0, mossCarpet.flags and VoxelFlags.REPLACEABLE, "Moss carpet is non-replaceable")

        val lava = registry.propsOf(Blocks.LAVA.defaultBlockState())
        assertTrue((lava.flags and VoxelFlags.LAVA) != 0)
        assertTrue((lava.flags and VoxelFlags.HAZARD_LETHAL) != 0)
    }

    @Test
    fun `TungstenNative FFM bridge runs MacroPlanner and 20Hz MPPI end to end`() {
        assertTrue(TungstenNative.isAvailable, "TungstenNative FFM handles must bind on macOS")
        assertFalse(TungstenNative.usesCriticalHeapPinning, "Macro/MPPI FFM handles must NOT pin Java heap")

        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()

        val ctx = TungstenNative.createContext(minY = -64, height = 384)
        assertTrue(ctx != 0L)
        try {
            registry.uploadToNative(ctx)

            val stoneId = registry.archetypeIdOf(Blocks.STONE.defaultBlockState())
            for (z in -2..2) {
                for (x in -2..0) TungstenNative.setBlock(ctx, x, 63, z, stoneId)
                for (x in 5..8) TungstenNative.setBlock(ctx, x, 63, z, stoneId)
            }

            val plan = TungstenNative.planMacro(
                ctx = ctx,
                request = MacroPlanRequest(
                    startX = -2,
                    startY = 64,
                    startZ = 0,
                    goalType = MacroGoalKind.EXACT_BLOCK,
                    goalX = 5,
                    goalY = 64,
                    goalZ = 0,
                    startFeetY = 64.0,
                    allowBreak = true,
                    allowPlace = true,
                    allowParkour = true,
                    allowSprint = true,
                    hasThrowaway = true,
                ),
            )
            assertNotNull(plan)
            assertTrue(plan!!.reachedGoal)
            assertTrue(plan.waypoints.any { it.moveKind == MacroMoveType.PARKOUR && it.needsPhysics })

            val startSnap = PlayerPhysicsSnapshot(
                x = -1.5f,
                y = 64.0f,
                z = 0.5f,
                vy = -0.0784f,
                yaw = -65.0f,
                pitch = 7.0f,
                onGround = true,
                sprinting = false,
            )
            val seededTicks = TungstenNative.warmstartTrajectory(
                ctx = ctx,
                state = startSnap,
                guide = plan.waypoints,
                goalX = 5.5f,
                goalY = 64.0f,
                goalZ = 0.5f,
                budgetMs = 25.0f,
                allowGpu = false,
            )
            assertTrue(seededTicks >= 6, "Expected physics warm-start to simulate >= 6 ticks, got $seededTicks")

            val mppi = TungstenNative.stepMppi(
                ctx = ctx,
                state = startSnap,
                corridorXYZ = floatArrayOf(0.5f, 64.0f, 0.5f, 5.5f, 64.0f, 0.5f),
                config = MppiRolloutConfig(
                    mode = TungstenRolloutMode.PLAYER,
                    numSamples = 256,
                    horizonTicks = 16,
                    allowGpu = true,
                    lockYaw = false,
                ),
                exportFan = true,
            )
            assertNotNull(mppi)
            assertFalse(mppi!!.allUnsafe)
            assertEquals(0.0f, mppi.action.pitchDelta, 1e-5f, "Dry-ground MPPI must never move camera pitch")
            assertTrue(mppi.fanVerticesXYZCost.isNotEmpty())

            val tel = TungstenNative.telemetry(ctx)
            assertTrue(tel.totalSimTicks > 0L)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    @Test
    fun `BlockMovementStep PillarUp clears G82 carpet at feet and records 60s refusal on timeout`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()
        val ctx = TungstenNative.createContext(minY = -64, height = 384)
        try {
            registry.uploadToNative(ctx)
            val stoneId = registry.archetypeIdOf(Blocks.STONE.defaultBlockState())
            for (x in -1..2) {
                for (z in -1..1) {
                    TungstenNative.setBlock(ctx, x, 63, z, stoneId)
                }
            }
            // Gap at (3, 63, 0) requiring bridge when parkour=false, plus alternative stone path via z=1
            TungstenNative.setBlock(ctx, 3, 63, 1, stoneId)
            TungstenNative.setBlock(ctx, 4, 63, 1, stoneId)
            TungstenNative.setBlock(ctx, 4, 63, 0, stoneId)

            val carpetProps = registry.propsOf(Blocks.MOSS_CARPET.defaultBlockState())
            val airProps = registry.propsOf(Blocks.AIR.defaultBlockState())

            var refusedPos: BlockPos? = null
            var refusedDuration = 0L

            val pillar = BlockMovementStep.PillarUp(
                src = BlockPos(0, 64, 0),
                dest = BlockPos(0, 65, 0),
                onRefusePlace = { pos, durMs ->
                    refusedPos = pos
                    refusedDuration = durMs
                    TungstenNative.refusePlace(ctx, pos.x, pos.y, pos.z, durMs)
                },
            )

            // Tick 1: moss carpet occupies feet cell (0, 64, 0) -> G82 clears feet cell BEFORE jumping/placing!
            val cmdCarpet = pillar.tick(
                MovementSensor(
                    feetX = 0.5,
                    feetY = 64.0625,
                    feetZ = 0.5,
                    onGround = true,
                    crouchingPose = false,
                    segmentLethal = false,
                    lookupProps = { pos -> if (pos == BlockPos(0, 64, 0)) carpetProps else airProps },
                ),
            )
            assertEquals(BlockPos(0, 64, 0), cmdCarpet.breakTarget, "G82 must break thin carpet at feet before placing")
            assertEquals(null, cmdCarpet.placeTarget)

            // Backplace Traverse step: refuses to click place until crouchingPose == true, then times out after maxTicks
            val bridge = BlockMovementStep.TraverseBreakPlace(
                src = BlockPos(2, 64, 0),
                dest = BlockPos(3, 64, 0),
                toBreak = emptyList(),
                placeTarget = BlockPos(3, 63, 0),
                maxPlaceTicks = 3,
                onRefusePlace = { pos, durMs ->
                    refusedPos = pos
                    refusedDuration = durMs
                    TungstenNative.refusePlace(ctx, pos.x, pos.y, pos.z, durMs)
                },
            )

            val cmdNotCrouched = bridge.tick(
                MovementSensor(
                    feetX = 2.75,
                    feetY = 64.0,
                    feetZ = 0.5,
                    onGround = true,
                    crouchingPose = false,
                    segmentLethal = false,
                    lookupProps = { airProps },
                ),
            )
            assertTrue(cmdNotCrouched.sneak, "Must hold sneak while approaching backplace edge")
            assertEquals(null, cmdNotCrouched.placeTarget, "Must wait for Pose.CROUCHING before clicking place")

            repeat(4) {
                bridge.tick(
                    MovementSensor(
                        feetX = 2.78,
                        feetY = 64.0,
                        feetZ = 0.5,
                        onGround = true,
                        crouchingPose = true,
                        segmentLethal = false,
                        lookupProps = { airProps },
                    ),
                )
            }
            assertEquals(BlockPos(3, 63, 0), refusedPos)
            assertEquals(60_000L, refusedDuration)

            // Verify native planner now detours around refused (3, 63, 0) via z=1!
            val detourPlan = TungstenNative.planMacro(
                ctx = ctx,
                request = MacroPlanRequest(
                    startX = 2,
                    startY = 64,
                    startZ = 0,
                    goalType = MacroGoalKind.EXACT_BLOCK,
                    goalX = 4,
                    goalY = 64,
                    goalZ = 0,
                    startFeetY = 64.0,
                    allowBreak = true,
                    allowPlace = true,
                    allowParkour = false,
                    allowSprint = true,
                    hasThrowaway = true,
                ),
            )
            assertNotNull(detourPlan)
            assertTrue(detourPlan!!.reachedGoal)
            assertTrue(detourPlan.waypoints.none { it.x == 3 && it.z == 0 }, "Planner must detour around 60s refused bridge cell")
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }
}
