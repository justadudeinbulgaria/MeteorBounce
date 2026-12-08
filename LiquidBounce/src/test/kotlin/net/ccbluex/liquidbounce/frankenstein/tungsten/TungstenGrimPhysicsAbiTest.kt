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

import net.ccbluex.liquidbounce.features.module.modules.movement.autododge.ModuleAutoDodge
import net.ccbluex.liquidbounce.frankenstein.boat.BoatSurface
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import org.junit.jupiter.api.BeforeAll
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Suppress("LongMethod")
class TungstenGrimPhysicsAbiTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `TungstenLinearRotationProcessor quantizes every intermediate step to GCD and quantizeAngleDelta rejects non-finite`() {
        // Non-finite or zero-step deltas must return 0f cleanly without throwing
        assertEquals(0.0f, TungstenExecutor.quantizeAngleDelta(Float.NaN, 0.15f))
        assertEquals(0.0f, TungstenExecutor.quantizeAngleDelta(Float.POSITIVE_INFINITY, 0.15f))
        assertEquals(0.0f, TungstenExecutor.quantizeAngleDelta(12.0f, Float.NaN))
        assertEquals(0.0f, TungstenExecutor.quantizeAngleDelta(12.0f, 0.0f))

        val gcd = 0.15f
        val processor = TungstenLinearRotationProcessor(
            maxHorizontalSpeed = 28.0f,
            maxVerticalSpeed = 22.0f,
            gcdStepProvider = { gcd },
        )
        val dummyTarget = RotationTarget(
            rotation = Rotation(125.3f, 41.7f),
            processors = listOf(processor),
            ticksUntilReset = 2,
            resetThreshold = 1.5f,
            movementCorrection = MovementCorrection.CHANGE_LOOK,
        )

        var cur = Rotation(0.0f, 0.0f)
        repeat(8) { tickIdx ->
            val next = processor.process(dummyTarget, cur, dummyTarget.rotation)
            val dYaw = next.yaw - cur.yaw
            val dPitch = next.pitch - cur.pitch
            assertTrue(abs(dYaw) <= 28.001f, "Tick $tickIdx exceeded maxHorizontalSpeed: $dYaw")
            assertTrue(abs(dPitch) <= 22.001f, "Tick $tickIdx exceeded maxVerticalSpeed: $dPitch")
            val yawSteps = dYaw / gcd
            val pitchSteps = dPitch / gcd
            assertEquals(
                yawSteps.roundToInt().toFloat(),
                yawSteps,
                1e-3f,
                "Tick $tickIdx yaw delta $dYaw must lie on GCD grid $gcd",
            )
            assertEquals(
                pitchSteps.roundToInt().toFloat(),
                pitchSteps,
                1e-3f,
                "Tick $tickIdx pitch delta $dPitch must lie on GCD grid $gcd",
            )
            cur = next
        }
        assertTrue(abs(cur.yaw - 125.3f) <= gcd)
        assertTrue(abs(cur.pitch - 41.7f) <= gcd)

        // Wraparound across +/-180 deg takes shortest arc and stays GCD-quantized
        val wrapPrev = Rotation(179.0f, 0.0f)
        val wrapNext = processor.process(dummyTarget, wrapPrev, Rotation(-179.0f, 0.0f))
        val wrapDelta = wrapNext.yaw - wrapPrev.yaw
        assertTrue(wrapDelta in 1.5f..2.2f, "Wraparound must step +2 deg, got $wrapDelta")
        assertEquals((wrapDelta / gcd).roundToInt().toFloat(), wrapDelta / gcd, 1e-3f)
    }

    @Test
    fun `ModuleAutoDodge projects tick-T dodge heading into relative 8-way strafe and quantizes yaw to GCD`() {
        val gcd = 0.15f
        val dodgedYaw = ModuleAutoDodge.quantizeDodgeYaw(currentYaw = 10.0f, targetYaw = 55.37f, gcdStepDeg = gcd)
        val dodgeDelta = dodgedYaw - 10.0f
        assertEquals((dodgeDelta / gcd).roundToInt().toFloat(), dodgeDelta / gcd, 1e-3f)

        // Facing South (0 deg), dodge plan wants FORWARDS toward East (-90 deg) -> tick T must strafe LEFT immediately!
        val eastFromSouth = ModuleAutoDodge.projectDodgeInputForCurrentYaw(
            plannedInput = DirectionalInput.FORWARDS,
            targetYaw = -90.0f,
            currentMovementYaw = 0.0f,
        )
        assertEquals(DirectionalInput.LEFT, eastFromSouth)

        // Facing South (0 deg), dodge plan wants FORWARDS toward West (+90 deg) -> tick T must strafe RIGHT!
        val westFromSouth = ModuleAutoDodge.projectDodgeInputForCurrentYaw(
            plannedInput = DirectionalInput.FORWARDS,
            targetYaw = 90.0f,
            currentMovementYaw = 0.0f,
        )
        assertEquals(DirectionalInput.RIGHT, westFromSouth)

        // Facing South (0 deg), dodge plan wants FORWARDS toward SW (+45 deg) -> FORWARDS + RIGHT!
        val swFromSouth = ModuleAutoDodge.projectDodgeInputForCurrentYaw(
            plannedInput = DirectionalInput.FORWARDS,
            targetYaw = 45.0f,
            currentMovementYaw = 0.0f,
        )
        assertEquals(DirectionalInput(forwards = true, backwards = false, left = false, right = true), swFromSouth)

        // Facing South (0 deg), dodge plan wants FORWARDS toward North (180 deg) -> BACKWARDS!
        val northFromSouth = ModuleAutoDodge.projectDodgeInputForCurrentYaw(
            plannedInput = DirectionalInput.FORWARDS,
            targetYaw = 180.0f,
            currentMovementYaw = 0.0f,
        )
        assertEquals(DirectionalInput.BACKWARDS, northFromSouth)

        // Wraparound: facing +170 deg, dodging toward -100 deg (+90 deg clockwise -> RIGHT)
        val wrappedRight = ModuleAutoDodge.projectDodgeInputForCurrentYaw(
            plannedInput = DirectionalInput.FORWARDS,
            targetYaw = -100.0f,
            currentMovementYaw = 170.0f,
        )
        assertEquals(DirectionalInput.RIGHT, wrappedRight)
    }

    @Test
    fun `PlayerSimState and BoatSimState keep exact 64B ABI layout with Track 2 physics offsets`() {
        assertEquals(64L, TungstenNative.SIM_STATE_BYTES)

        Arena.ofConfined().use { arena ->
            val playerBuf = arena.allocate(TungstenNative.SIM_STATE_BYTES, 64L)
            val stuck = TungstenAbi.PEF_STUCK_WEB or TungstenAbi.PEF_STUCK_POWDER
            val snapshot = PlayerPhysicsSnapshot(
                x = 12.5f,
                y = 64.0f,
                z = -3.25f,
                slownessAmp = 2,
                swiftSneak = 3,
                dolphinsGrace = true,
                usingItem = true,
                stuckFlags = stuck,
                soulSpeed = 2,
            )
            TungstenAbi.writeSimState(playerBuf, snapshot)

            assertEquals(3, playerBuf.get(ValueLayout.JAVA_BYTE, 56L).toInt() and 0xFF)
            assertEquals(3, playerBuf.get(ValueLayout.JAVA_BYTE, 57L).toInt() and 0xFF)
            val expectedEffectFlags = TungstenAbi.PEF_DOLPHINS_GRACE or
                TungstenAbi.PEF_USING_ITEM or
                TungstenAbi.PEF_STUCK_WEB or
                TungstenAbi.PEF_STUCK_POWDER
            assertEquals(expectedEffectFlags, playerBuf.get(ValueLayout.JAVA_BYTE, 58L).toInt() and 0xFF)
            assertEquals(2, playerBuf.get(ValueLayout.JAVA_BYTE, 59L).toInt() and 0xFF)
            for (padOffset in 60L..63L) {
                assertEquals(0, playerBuf.get(ValueLayout.JAVA_BYTE, padOffset).toInt())
            }

            val roundTripped = TungstenAbi.readPlayerState(playerBuf, 0L)
            assertEquals(2, roundTripped.slownessAmp)
            assertEquals(3, roundTripped.swiftSneak)
            assertTrue(roundTripped.dolphinsGrace)
            assertTrue(roundTripped.usingItem)
            assertEquals(stuck, roundTripped.stuckFlags)
            assertEquals(2, roundTripped.soulSpeed)

            TungstenAbi.writeSimState(playerBuf, PlayerPhysicsSnapshot(x = 0f, y = 64f, z = 0f))
            for (offset in 56L..59L) {
                assertEquals(0, playerBuf.get(ValueLayout.JAVA_BYTE, offset).toInt())
            }
            val zeroRead = TungstenAbi.readPlayerState(playerBuf, 0L)
            assertEquals(-1, zeroRead.slownessAmp)
            assertEquals(0, zeroRead.swiftSneak)
            assertFalse(zeroRead.dolphinsGrace)
            assertFalse(zeroRead.usingItem)
            assertEquals(0, zeroRead.stuckFlags)
            assertEquals(0, zeroRead.soulSpeed)

            val boatBuf = arena.allocate(TungstenNative.SIM_STATE_BYTES, 64L)
            TungstenAbi.writeSimState(
                boatBuf,
                BoatPhysicsSnapshot(
                    x = 1f,
                    y = 63f,
                    z = 2f,
                    vx = 0.2f,
                    vy = 0f,
                    vz = 0.1f,
                    yaw = 45f,
                    deltaRot = 0.5f,
                    surface = 0,
                    boatStatus = TungstenAbi.BOAT_STATUS_UNDER_FLOWING_WATER,
                    oldBoatStatus = TungstenAbi.BOAT_STATUS_IN_WATER,
                ),
            )
            assertEquals(
                TungstenAbi.BOAT_STATUS_UNDER_FLOWING_WATER,
                boatBuf.get(ValueLayout.JAVA_BYTE, 35L).toInt() and 0xFF,
            )
            assertEquals(
                TungstenAbi.BOAT_STATUS_IN_WATER,
                boatBuf.get(ValueLayout.JAVA_BYTE, 36L).toInt() and 0xFF,
            )
        }

        assertEquals(
            TungstenAbi.BOAT_STATUS_UNDER_WATER,
            TungstenEngine.resolveBoatStatus(
                isUnderWater = true,
                isInWater = true,
                onGround = false,
                surface = BoatSurface.WATER_SOURCE,
            ),
        )
        assertEquals(
            TungstenAbi.BOAT_STATUS_ON_LAND,
            TungstenEngine.resolveBoatStatus(
                isUnderWater = false,
                isInWater = false,
                onGround = true,
                surface = BoatSurface.BLUE_ICE,
            ),
        )
    }

    @Test
    fun `VoxelArchetypeRegistry flags, Creeper explosive packing, NativeSimulationGate, and thin ledge probe match Track 2 parity`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()
        assertTrue(registry.archetypeCount in 16..511, "Expected < 512 archetypes, got ${registry.archetypeCount}")

        val scaffolding = registry.propsOf(Blocks.SCAFFOLDING.defaultBlockState())
        assertTrue((scaffolding.flags and VoxelFlags.SCAFFOLDING) != 0)
        assertTrue((scaffolding.flags and VoxelFlags.CLIMBABLE) != 0)

        val lilyPad = registry.propsOf(Blocks.LILY_PAD.defaultBlockState())
        assertTrue((lilyPad.flags and VoxelFlags.LILY_PAD) != 0)

        val bed = registry.propsOf(Blocks.BED.red().defaultBlockState())
        assertTrue((bed.flags and VoxelFlags.BED) != 0)

        assertTrue(WorldScenePacker.shouldPackCreeperExplosive(isIgnited = true, swellDir = 0, swelling = 0.0f, distSq = 100.0))
        assertTrue(WorldScenePacker.shouldPackCreeperExplosive(isIgnited = false, swellDir = 1, swelling = 0.2f, distSq = 25.0))
        assertTrue(WorldScenePacker.shouldPackCreeperExplosive(isIgnited = false, swellDir = -1, swelling = 0.0f, distSq = 36.0))
        assertFalse(WorldScenePacker.shouldPackCreeperExplosive(isIgnited = false, swellDir = -1, swelling = 0.0f, distSq = 100.0))
        assertEquals(15, WorldScenePacker.estimateCreeperFuseTicks(fusing = true, swelling = 0.5f))
        assertEquals(-1, WorldScenePacker.estimateCreeperFuseTicks(fusing = false, swelling = 0.0f))

        assertEquals(
            TungstenAbi.PEF_STUCK_WEB,
            WorldScenePacker.classifyStuckFlags(stuckX = 0.25, stuckY = 0.05, stuckZ = 0.25),
        )
        assertEquals(
            TungstenAbi.PEF_STUCK_BERRY,
            WorldScenePacker.classifyStuckFlags(stuckX = 0.8, stuckY = 0.75, stuckZ = 0.8),
        )
        assertEquals(
            TungstenAbi.PEF_STUCK_POWDER,
            WorldScenePacker.classifyStuckFlags(stuckX = 0.9, stuckY = 1.5, stuckZ = 0.9),
        )

        assertTrue(
            NativeSimulationGate.isPlayerStateNativelySimulatable(
                isPassenger = false,
                isSpectator = false,
                isFallFlying = false,
                abilitiesFlying = false,
                absX = 100.0,
                absZ = 200.0,
            ),
        )
        assertFalse(
            NativeSimulationGate.isPlayerStateNativelySimulatable(
                isPassenger = true,
                isSpectator = false,
                isFallFlying = false,
                abilitiesFlying = false,
                absX = 0.0,
                absZ = 0.0,
            ),
        )
        assertFalse(
            NativeSimulationGate.isPlayerStateNativelySimulatable(
                isPassenger = false,
                isSpectator = false,
                isFallFlying = false,
                abilitiesFlying = false,
                absX = 70_000.0,
                absZ = 0.0,
            ),
        )

        // MC 1.20.5+ / GrimAC Collisions.canFallAtLeast thin under-feet slab probe
        val playerBox = AABB(0.2, 64.0, 0.2, 0.8, 65.8, 0.8)
        val probe = SimulatedPlayer.underFeetLedgeProbe(box = playerBox, dx = 0.2, dz = 0.0, height = 0.6)
        assertEquals(0.4 + 1.0E-7, probe.minX, 1e-12)
        assertEquals(1.0 - 1.0E-7, probe.maxX, 1e-12)
        assertEquals(64.0 - 0.6 - 1.0E-7, probe.minY, 1e-12)
        assertEquals(64.0, probe.maxY, 1e-12, "Thin slab probe MUST stop at feet minY, never probing 1.8m torso!")
        assertNotNull(probe)
    }
}
