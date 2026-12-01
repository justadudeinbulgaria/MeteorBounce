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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

class NativePlayerTickSimulatorTest {

    @Test
    fun `NativeSimulationGate blocks local native path when move or block-shape mutators are active`() {
        // Review Focus #3: Speed, Strafe, Fly, Jesus, Phase, AirJump, Step, abilities.flying,
        // AvoidHazards(SHAPE), AntiVoid(GhostBlock), and their Meteor / Wurst counterparts
        val g = NativeSimulationGate
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("Parkour", "SafeWalk", "AutoDodge", "Scaffold"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(true, emptySet(), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Speed"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Strafe"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("TargetStrafe"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Jesus"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Flight - Meteor"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Step - Wurst"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Air Jump - Meteor"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("AvoidHazards"), avoidHazardsShapeMode = true, antiVoidGhostBlockMode = false))
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("AvoidHazards"), avoidHazardsShapeMode = false, antiVoidGhostBlockMode = false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("AntiVoid"), avoidHazardsShapeMode = false, antiVoidGhostBlockMode = true))
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("AntiVoid"), avoidHazardsShapeMode = false, antiVoidGhostBlockMode = false))
        // Meteor Collisions (PlayerMoveEvent) and Wurst AntiCactus (cactus BlockShapeEvent)
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("Collisions - Meteor"), false, false))
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("AntiCactus - Wurst"), false, false))
        // AutoWalk: only Meteor's (WaitForChunks rewrites PlayerMoveEvent); LiquidBounce's / Wurst's are input only
        assertTrue(g.hasLocalPhysicsMutator(false, setOf("AutoWalk - Meteor"), false, false))
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("Parkour", "AutoWalk"), false, false))
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("AutoWalk - Wurst"), false, false))
        // Velocity only while its Strafe mode (PlayerMoveEvent rewrite) is the active mode
        assertFalse(g.hasLocalPhysicsMutator(false, setOf("Velocity"), false, false))
        assertFalse(
            g.hasLocalPhysicsMutator(
                abilitiesFlying = false,
                activeModuleNames = setOf("Velocity"),
                avoidHazardsShapeMode = false,
                antiVoidGhostBlockMode = false,
                velocityStrafeMode = false,
            ),
        )
        assertTrue(
            g.hasLocalPhysicsMutator(
                abilitiesFlying = false,
                activeModuleNames = setOf("Velocity"),
                avoidHazardsShapeMode = false,
                antiVoidGhostBlockMode = false,
                velocityStrafeMode = true,
            ),
        )
    }

    private fun stoneAndSlabContext(block: (Long) -> Unit) {
        val ctx = TungstenNative.createContext(-64, 384)
        assertTrue(ctx != 0L, "native context")
        try {
            Arena.ofConfined().use { arena ->
                val props = arena.allocate(TungstenNative.VOXEL_PROPS_BYTES * 3, 64L)
                props.fill(0)
                // 1 = FULL_CUBE
                val s1 = TungstenNative.VOXEL_PROPS_BYTES
                props.set(ValueLayout.JAVA_BYTE, s1 + 0L, 1)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 16L, 0.6f)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 20L, 1.0f)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 24L, 1.0f)
                // 2 = 9/16 (0.5625 m) CUSTOM_AABB: above the old 0.5 step height, below 26.2's 0.6
                val s2 = TungstenNative.VOXEL_PROPS_BYTES * 2
                props.set(ValueLayout.JAVA_BYTE, s2 + 0L, 12) // CUSTOM_AABB
                props.set(ValueLayout.JAVA_BYTE, s2 + 5L, 0)
                props.set(ValueLayout.JAVA_BYTE, s2 + 6L, 0)
                props.set(ValueLayout.JAVA_BYTE, s2 + 7L, 0)
                props.set(ValueLayout.JAVA_BYTE, s2 + 8L, 16)
                props.set(ValueLayout.JAVA_BYTE, s2 + 9L, 9)
                props.set(ValueLayout.JAVA_BYTE, s2 + 10L, 16)
                props.set(ValueLayout.JAVA_FLOAT, s2 + 16L, 0.6f)
                props.set(ValueLayout.JAVA_FLOAT, s2 + 20L, 1.0f)
                props.set(ValueLayout.JAVA_FLOAT, s2 + 24L, 1.0f)
                TungstenNative.setArchetypes(ctx, props, 3)
            }
            for (x in -2..2) for (z in -2..6) TungstenNative.setBlock(ctx, x, 63, z, 1)
            block(ctx)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    @Test
    fun `NativePlayerTickSimulator steps a 0_5625 block with the 0_6 step height`() = stoneAndSlabContext { ctx ->
        TungstenNative.setBlock(ctx, 0, 64, 2, 2) // 0.5625 m obstacle at z=2

        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, yaw = 0f, onGround = true)
        val input = NativeControlInput(1, 0, false, false, true, false, false, false, 0f, 0f)
        val out = NativePlayerTickSimulator.simulateTicks(ctx, start, input, ticks = 12, ignoreEntityId = 0)
        assertEquals(12, out.size)
        assertEquals(64.5625f, out.maxOf { it.y }, 1e-3f)
        assertTrue(out.last().z > 2.2f, "Player must keep walking over the step, z=${out.last().z}")
    }

    @Test
    fun `controlFromKeys maps WASD, sneak, sprint and SafeWalk flags`() {
        val c = NativePlayerTickSimulator.controlFromKeys(
            forward = true, backward = false, left = true, right = false,
            jump = true, sneak = false, sprint = true, forceSafeWalk = true, ignoreLedgeClip = false,
        )
        assertEquals(1, c.forward)
        assertEquals(-1, c.strafe, "left is strafe -1 in the native ABI")
        assertTrue(c.jump && c.sprint && c.forceSafeWalk)
        assertFalse(c.sneak || c.ignoreLedgeClip)

        val back = NativePlayerTickSimulator.controlFromKeys(
            forward = false, backward = true, left = false, right = true,
            jump = false, sneak = true, sprint = false, forceSafeWalk = false, ignoreLedgeClip = true,
        )
        assertEquals(-1, back.forward)
        assertEquals(1, back.strafe)
        assertTrue(back.sneak && back.ignoreLedgeClip)
    }

    @Test
    fun `batched native ticks equal one-call rollout and stop being sticky across continuation`() = stoneAndSlabContext { ctx ->
        // PlayerSimulationCache continues from the last native state when a module asks for more ticks:
        // two 6-tick batches must land exactly where one 12-tick batch does.
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = -1.5f, yaw = 0f, onGround = true)
        val input = NativeControlInput(1, 0, false, false, true, false, false, false, 0f, 0f)
        val whole = NativePlayerTickSimulator.simulateTicks(ctx, start, input, ticks = 12, ignoreEntityId = 0)
        val first = NativePlayerTickSimulator.simulateTicks(ctx, start, input, ticks = 6, ignoreEntityId = 0)
        val second = NativePlayerTickSimulator.simulateTicks(ctx, first.last(), input, ticks = 6, ignoreEntityId = 0)
        assertEquals(whole.last().x, second.last().x, 1e-5f)
        assertEquals(whole.last().z, second.last().z, 1e-5f)
        assertEquals(whole.last().vz, second.last().vz, 1e-5f)
    }
}
