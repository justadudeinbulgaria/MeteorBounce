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
package net.ccbluex.liquidbounce.integration.interop.mcp

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.McpConfigUpdateRequest
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.applyMcpConfigUpdate
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.math.sqrt

class McpBlueprintBuilderTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    @AfterEach
    fun resetBuilder() {
        McpBlueprintBuilder.emergencyStop()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `sortVoxelsBottomUp orders dy 0 before dy 1 before dy 2 and center before corners`() {
        val shuffled = listOf(
            BlueprintVoxel(2, 2, 2, "minecraft:oak_planks"),
            BlueprintVoxel(0, 1, 0, "minecraft:oak_planks"),
            BlueprintVoxel(2, 0, 2, "minecraft:cobblestone"),
            BlueprintVoxel(1, 0, 1, "minecraft:cobblestone"),
            BlueprintVoxel(1, 2, 1, "minecraft:oak_slab"),
            BlueprintVoxel(2, 1, 0, "minecraft:oak_planks"),
        )

        val sorted = McpBlueprintBuilder.sortVoxelsBottomUp(shuffled)
        assertEquals(shuffled.size, sorted.size)

        val dyZero = sorted.subList(0, 2)
        val dyOne = sorted.subList(2, 4)
        val dyTwo = sorted.subList(4, 6)

        assertTrue(dyZero.all { it.y == 0 })
        assertTrue(dyOne.all { it.y == 1 })
        assertTrue(dyTwo.all { it.y == 2 })

        // Within y=0, center (1,0,1) should come before corner (2,0,2)
        assertEquals(BlueprintVoxel(1, 0, 1, "minecraft:cobblestone"), dyZero[0])
        assertEquals(BlueprintVoxel(2, 0, 2, "minecraft:cobblestone"), dyZero[1])
        // Within y=2, center (1,2,1) should come before corner (2,2,2)
        assertEquals(BlueprintVoxel(1, 2, 1, "minecraft:oak_slab"), dyTwo[0])
        assertEquals(BlueprintVoxel(2, 2, 2, "minecraft:oak_planks"), dyTwo[1])
    }

    @Test
    fun `validateBlueprint rejects empty and over 512 voxels and accepts boundary sizes`() {
        assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.validateBlueprint(emptyList())
        }

        val tooMany = List(513) { i -> BlueprintVoxel(i % 16, i / 256, (i / 16) % 16, "minecraft:cobblestone") }
        val err = assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.validateBlueprint(tooMany)
        }
        assertTrue(err.message?.contains("512") == true)

        assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.validateBlueprint(listOf(BlueprintVoxel(0, 0, 0, "   ")))
        }

        val maxValid = List(512) { i -> BlueprintVoxel(i % 16, i / 256, (i / 16) % 16, "minecraft:oak_planks") }
        McpBlueprintBuilder.validateBlueprint(maxValid)
    }

    @Test
    fun `self intersection guard rejects player hitbox overlap and allows outside positions`() {
        // Player standing centered at (10.5, 64.0, 10.5) with width 0.6, height 1.8
        val minX = 10.2
        val minY = 64.0
        val minZ = 10.2
        val maxX = 10.8
        val maxY = 65.8
        val maxZ = 10.8

        // Feet and head blocks intersect
        assertTrue(McpBlueprintBuilder.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, 10, 64, 10))
        assertTrue(McpBlueprintBuilder.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, 10, 65, 10))

        // Floor below feet and blocks adjacent in X/Z/above head do NOT intersect
        assertFalse(McpBlueprintBuilder.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, 10, 63, 10))
        assertFalse(McpBlueprintBuilder.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, 10, 66, 10))
        assertFalse(McpBlueprintBuilder.isSelfIntersectingBlock(minX, minY, minZ, maxX, maxY, maxZ, 11, 64, 10))
    }

    @Test
    fun `findSafeStandPosition computes standable tile 1_8 to 3_8m away without intersecting target`() {
        val targetX = 10
        val targetY = 64
        val targetZ = 10

        // Flat ground at y=63 (player stands with feet at y=64), except target block itself will be placed at (10,64,10)
        val stand = McpBlueprintBuilder.findSafeStandPosition(
            targetX = targetX,
            targetY = targetY,
            targetZ = targetZ,
            playerX = 10.5,
            playerY = 64.0,
            playerZ = 10.5,
        ) { sx, sy, sz ->
            val onGroundPlane = sy == 64
            val notTarget = !(sx == targetX && sy == targetY && sz == targetZ)
            onGroundPlane && notTarget
        }

        assertNotNull(stand)
        val pos = requireNotNull(stand)
        assertFalse(
            McpBlueprintBuilder.isSelfIntersectingBlock(
                pos.x + 0.2,
                pos.y.toDouble(),
                pos.z + 0.2,
                pos.x + 0.8,
                pos.y + 1.8,
                pos.z + 0.8,
                targetX,
                targetY,
                targetZ,
            ),
        )
        val dx = (targetX + 0.5) - (pos.x + 0.5)
        val dy = (targetY + 0.5) - (pos.y + 1.62)
        val dz = (targetZ + 0.5) - (pos.z + 0.5)
        val eyeDist = sqrt(dx * dx + dy * dy + dz * dz)
        assertTrue(eyeDist in 1.8..3.8, "Expected stand distance in 1.8..3.8m, got $eyeDist at $pos")

        val impossible = McpBlueprintBuilder.findSafeStandPosition(
            targetX = targetX,
            targetY = targetY,
            targetZ = targetZ,
            playerX = 10.5,
            playerY = 64.0,
            playerZ = 10.5,
        ) { _, _, _ -> false }
        assertNull(impossible)
    }

    @Test
    fun `status cancel emergencyStop and startMineBlock argument checks stay safe headless`() {
        val idle = McpBlueprintBuilder.status()
        assertFalse(idle.active)
        assertEquals("IDLE", idle.state)

        val cancelled = McpBlueprintBuilder.cancel("test-cancel")
        assertFalse(cancelled.active)

        assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.startMineBlock(0, 64, 0, autoTool = true, maxTicks = 0)
        }
    }

    @Test
    fun `isTargetBlockVerified rejects mismatched non-air block and beginUseHold registers atomically`() {
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:stone", "minecraft:stone"))
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:redstone", "minecraft:redstone_wire"))
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:redstone_torch", "minecraft:redstone_wall_torch"))
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:torch", "minecraft:wall_torch"))
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:soul_torch", "minecraft:soul_wall_torch"))
        assertTrue(McpBlueprintBuilder.isTargetBlockVerified("minecraft:string", "minecraft:tripwire"))
        assertFalse(McpBlueprintBuilder.isTargetBlockVerified("minecraft:stone", "minecraft:stone_bricks"))
        assertFalse(McpBlueprintBuilder.isTargetBlockVerified("minecraft:oak_fence", "minecraft:oak_fence_gate"))
        assertFalse(McpBlueprintBuilder.isTargetBlockVerified("minecraft:stone", "minecraft:air"))

        val holdDeferred = McpBlueprintBuilder.beginUseHoldOnMinecraftThread(35)
        assertTrue(McpBlueprintBuilder.hasActiveUseHold())
        assertFalse(holdDeferred.isCompleted)
        McpBlueprintBuilder.emergencyStop()
        assertFalse(McpBlueprintBuilder.hasActiveUseHold())
        assertTrue(holdDeferred.isCompleted)
    }

    @Test
    fun `live scope revocation cancels active build and useHold on tick and clears MCP navigation`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:oak_planks")))
        assertTrue(McpBlueprintBuilder.status().active)

        // Revoke WORLD_BUILD while paused == false; GameTickEvent cancels the active blueprint
        McpAccessPolicy.setScope(McpScope.WORLD_BUILD, false)
        EventManager.callEvent(GameTickEvent)
        val afterBuildRevoke = McpBlueprintBuilder.status()
        assertFalse(afterBuildRevoke.active)
        assertEquals("CANCELLED", afterBuildRevoke.state)
        assertEquals("scope_revoked", afterBuildRevoke.error)

        // Revoke COMBAT_ENTITY while an active use-hold exists
        McpAccessPolicy.setScope(McpScope.COMBAT_ENTITY, true)
        val holdDeferred = McpBlueprintBuilder.beginUseHoldOnMinecraftThread(40)
        assertTrue(McpBlueprintBuilder.hasActiveUseHold())
        McpAccessPolicy.setScope(McpScope.COMBAT_ENTITY, false)
        McpBlueprintBuilder.enforceLivePolicyOnTick()
        assertFalse(McpBlueprintBuilder.hasActiveUseHold())
        assertTrue(holdDeferred.isCompleted)

        // Revoking NAVIGATION directly or via applyMcpConfigUpdate clears MCP navigation goal
        McpToolCatalog.setLastGoal(BlockPos(10, 64, 20))
        assertEquals(
            true,
            McpToolCatalog.computePathStatus(Vec3(10.5, 64.0, 20.5), null, null, false)["arrived"],
        )
        McpAccessPolicy.setScope(McpScope.NAVIGATION, false)
        assertNull(McpToolCatalog.computePathStatus(Vec3(10.5, 64.0, 20.5), null, null, false)["goal"])

        McpAccessPolicy.setScope(McpScope.NAVIGATION, true)
        McpToolCatalog.setLastGoal(BlockPos(10, 64, 20))
        applyMcpConfigUpdate(McpConfigUpdateRequest(tier = "OBSERVE"))
        assertNull(McpToolCatalog.computePathStatus(Vec3(10.5, 64.0, 20.5), null, null, false)["goal"])
    }

    @Test
    fun `parseBlueprintVoxels parses optional facing and sneak fields and validates facing`() {
        val payload = JsonParser.parseString(
            """
            {
              "originX": 0,
              "originY": 64,
              "originZ": 0,
              "voxels": [
                {"dx": 0, "dy": 0, "dz": 0, "block": "minecraft:stone"},
                {"dx": 1, "dy": 0, "dz": 0, "block": "minecraft:sticky_piston", "facing": "north", "sneak": true},
                {"dx": 2, "dy": 0, "dz": 0, "block": "minecraft:repeater", "facing": "east", "sneak": false}
              ]
            }
            """.trimIndent(),
        ).asJsonObject

        val parsed = McpBlueprintBuilder.parseBlueprintVoxels(payload)
        assertEquals(3, parsed.size)
        assertEquals(BlueprintVoxel(0, 0, 0, "minecraft:stone", facing = null, sneak = null), parsed[0])
        assertEquals(BlueprintVoxel(1, 0, 0, "minecraft:sticky_piston", facing = "north", sneak = true), parsed[1])
        assertEquals(BlueprintVoxel(2, 0, 0, "minecraft:repeater", facing = "east", sneak = false), parsed[2])
        McpBlueprintBuilder.validateBlueprint(parsed)

        assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.validateBlueprint(
                listOf(BlueprintVoxel(0, 0, 0, "minecraft:observer", facing = "diagonal")),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpBlueprintBuilder.validateBlueprint(
                listOf(BlueprintVoxel(0, 0, 0, "minecraft:repeater", facing = "up")),
            )
        }
    }

    @Test
    fun `awaitClientTicks resolves after requested GameTickEvents and invokes onTick`() = runBlocking {
        var tickCallbacks = 0
        val job = async {
            McpBlueprintBuilder.awaitClientTicks(2) {
                tickCallbacks += 1
            }
        }
        while (McpBlueprintBuilder.pendingTickWaiterCount() == 0) {
            yield()
        }
        EventManager.callEvent(GameTickEvent)
        assertFalse(job.isCompleted)
        EventManager.callEvent(GameTickEvent)
        job.await()
        assertEquals(2, tickCallbacks)
    }

    @Test
    fun `worldChange and disconnect skip emergencyStop when MCP has no active work`() {
        val originalStopper = McpBlueprintBuilder.navigationStopper
        var navStops = 0
        McpBlueprintBuilder.navigationStopper = { navStops += 1 }
        try {
            McpToolCatalog.clearLastGoal()
            assertFalse(McpBlueprintBuilder.hasActiveMcpWork())

            EventManager.callEvent(WorldChangeEvent(null))
            EventManager.callEvent(DisconnectEvent)

            assertEquals(0, navStops, "Idle MCP must not stop navigation on world change or disconnect")
        } finally {
            McpBlueprintBuilder.navigationStopper = originalStopper
        }
    }

    @Test
    fun `emergencyStop calls stopActiveNavigation at most once and aborts pending tick waiters`() = runBlocking {
        val originalStopper = McpBlueprintBuilder.navigationStopper
        var navStops = 0
        McpBlueprintBuilder.navigationStopper = {
            navStops += 1
            McpToolCatalog.clearLastGoal()
        }
        try {
            McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            assertTrue(McpBlueprintBuilder.hasActiveMcpWork())

            val waiter = async {
                runCatching { McpBlueprintBuilder.awaitClientTicks(10, timeoutMs = 5_000L) }
            }
            while (McpBlueprintBuilder.pendingTickWaiterCount() == 0) {
                yield()
            }

            EventManager.callEvent(WorldChangeEvent(null))

            val outcome = waiter.await()
            assertTrue(outcome.isFailure, "Pending tick waiter must wake up aborted on emergencyStop")
            assertEquals(0, McpBlueprintBuilder.pendingTickWaiterCount())
            assertEquals(1, navStops, "emergencyStop must invoke stopActiveNavigation exactly once (no duplicate call)")
            assertFalse(McpBlueprintBuilder.status().active)
        } finally {
            McpBlueprintBuilder.navigationStopper = originalStopper
        }
    }

    @Test
    fun `cancel while idle and emergencyStop without MCP work do not stop user navigation`() {
        val originalStopper = McpBlueprintBuilder.navigationStopper
        var navStops = 0
        McpBlueprintBuilder.navigationStopper = { navStops += 1 }
        try {
            McpToolCatalog.clearLastGoal()
            val cancelled = McpBlueprintBuilder.cancel("agent-cancel-idle")
            assertFalse(cancelled.active)
            assertEquals(0, navStops, "cancel() with no active build/mine job must not stop user navigation")

            McpBlueprintBuilder.emergencyStop()
            assertEquals(0, navStops, "emergencyStop() without MCP job or MCP goal must not stop user navigation")
        } finally {
            McpBlueprintBuilder.navigationStopper = originalStopper
        }
    }
}
