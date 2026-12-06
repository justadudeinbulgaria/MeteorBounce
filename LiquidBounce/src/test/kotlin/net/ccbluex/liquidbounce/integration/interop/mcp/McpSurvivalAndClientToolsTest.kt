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

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.config.types.group.Mode
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartSwitches
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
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

class McpSurvivalAndClientToolsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val registeredTestModules = mutableListOf<ClientModule>()

    @BeforeEach
    @AfterEach
    fun resetState() {
        McpClientTools.modulesProvider = { ModuleManager }
        registeredTestModules.clear()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `validatePlainChatMessage rejects blank slash and dot prefixes and accepts plain text`() {
        val rejected = listOf(
            "",
            "   ",
            "/tp @s 0 0 0",
            "  /op bot",
            ".toggle KillAura",
            " .mb mcp tier full",
        )
        for (msg in rejected) {
            assertThrows(IllegalArgumentException::class.java, {
                McpSurvivalActions.validatePlainChatMessage(msg)
            }, "Should reject '$msg'")
        }

        assertEquals(
            "Hello, I built a shelter!",
            McpSurvivalActions.validatePlainChatMessage("Hello, I built a shelter!"),
        )
        assertEquals(
            "Hello, I built a shelter!",
            McpSurvivalActions.validatePlainChatMessage("  Hello, I built a shelter!  "),
        )
    }

    @Test
    fun `findSupportFace picks adjacent solid neighbor face and returns null when surrounded by air`() {
        // Floor solid at y=63 under target (10, 64, 10) -> clicks UP face of (10, 63, 10)
        val floorSupport = McpSurvivalActions.findSupportFace(10, 64, 10) { x, y, z ->
            x == 10 && y == 63 && z == 10
        }
        assertNotNull(floorSupport)
        assertEquals(10, floorSupport!!.supportX)
        assertEquals(63, floorSupport.supportY)
        assertEquals(10, floorSupport.supportZ)
        assertEquals(McpSurvivalActions.BlockFace.UP, floorSupport.clickFace)

        // Side wall solid to the NORTH (10, 65, 9) -> clicks SOUTH face of (10, 65, 9)
        val wallSupport = McpSurvivalActions.findSupportFace(10, 65, 10) { x, y, z ->
            x == 10 && y == 65 && z == 9
        }
        assertNotNull(wallSupport)
        assertEquals(10, wallSupport!!.supportX)
        assertEquals(65, wallSupport.supportY)
        assertEquals(9, wallSupport.supportZ)
        assertEquals(McpSurvivalActions.BlockFace.SOUTH, wallSupport.clickFace)

        // Surrounded by air -> null
        val airOnly = McpSurvivalActions.findSupportFace(10, 70, 10) { _, _, _ -> false }
        assertNull(airOnly)
    }

    @Test
    fun `crafting recipe planner supports 2x2 inventory and 3x3 table recipes and reports missing items`() {
        // 2x2: oak_log -> 4 oak_planks
        val planksPlan = McpSurvivalActions.resolveCraftingPlan(
            targetItemId = "oak_planks",
            requestedCount = 4,
            isCraftingTableOpen = false,
            inventoryCounts = mapOf("minecraft:oak_log" to 2),
        )
        assertTrue(planksPlan.canCraft)
        assertEquals("minecraft:oak_planks", planksPlan.outputItemId)
        assertEquals(1, planksPlan.batches)
        assertEquals(4, planksPlan.outputCount)
        assertFalse(planksPlan.requiresCraftingTable)

        // 2x2: coal + stick -> torch
        val torchPlan = McpSurvivalActions.resolveCraftingPlan(
            targetItemId = "minecraft:torch",
            requestedCount = 8,
            isCraftingTableOpen = false,
            inventoryCounts = mapOf("minecraft:charcoal" to 2, "minecraft:stick" to 2),
        )
        assertTrue(torchPlan.canCraft)
        assertEquals(2, torchPlan.batches)
        assertEquals(8, torchPlan.outputCount)

        // 3x3 recipe rejected when only 2x2 inventory is open
        val pickaxeWithoutTable = McpSurvivalActions.resolveCraftingPlan(
            targetItemId = "wooden_pickaxe",
            requestedCount = 1,
            isCraftingTableOpen = false,
            inventoryCounts = mapOf("minecraft:oak_planks" to 3, "minecraft:stick" to 2),
        )
        assertFalse(pickaxeWithoutTable.canCraft)
        assertTrue(pickaxeWithoutTable.requiresCraftingTable)

        // 3x3 recipe succeeds when CraftingMenu is open
        val pickaxeWithTable = McpSurvivalActions.resolveCraftingPlan(
            targetItemId = "wooden_pickaxe",
            requestedCount = 1,
            isCraftingTableOpen = true,
            inventoryCounts = mapOf("minecraft:oak_planks" to 3, "minecraft:stick" to 2),
        )
        assertTrue(pickaxeWithTable.canCraft)
        assertEquals(1, pickaxeWithTable.batches)

        // Missing ingredients reports exact shortfall
        val missingCobble = McpSurvivalActions.resolveCraftingPlan(
            targetItemId = "furnace",
            requestedCount = 1,
            isCraftingTableOpen = true,
            inventoryCounts = mapOf("minecraft:cobblestone" to 3),
        )
        assertFalse(missingCobble.canCraft)
        assertTrue(missingCobble.missing.any { it["item"] == "minecraft:cobblestone" && it["missing"] == 5 })
    }

    @Test
    fun `McpClientTools enforces denylist on toggleModule and setModuleSetting and updates nested settings`() {
        val macrosMod = createTestModule("Macros", aliases = listOf("MacroAlias"))
        val hudMod = createTestModule("HUD")
        val combatMod = createTestModule("TestCombatHelper", aliases = listOf("CombatAlias"))
        registerTestModules(macrosMod, hudMod, combatMod)

        McpAccessPolicy.configureFromLaunchFlag("assisted")

        // Denylisted modules cannot be toggled or edited under ASSISTED
        assertThrows(IllegalStateException::class.java) {
            McpClientTools.toggleModule("Macros", true)
        }
        assertThrows(IllegalStateException::class.java) {
            McpClientTools.toggleModule("MacroAlias", true)
        }
        assertThrows(IllegalStateException::class.java) {
            McpClientTools.setModuleSetting("HUD", "Range", JsonPrimitive(4.5f))
        }

        // Normal module toggle + top-level + dotted nested setting updates work under ASSISTED
        val toggled = McpClientTools.toggleModule("TestCombatHelper", true)
        assertEquals(true, toggled["enabled"])
        assertTrue(combatMod.enabled)

        val rangeRes = McpClientTools.setModuleSetting("TestCombatHelper", "Range", JsonPrimitive(4.25f))
        assertEquals("Range", rangeRes["setting"])
        assertEquals(4.25f, combatMod.rangeVal)

        val nestedRes = McpClientTools.setModuleSetting("TestCombatHelper", "Rotation.Speed", JsonPrimitive(120))
        assertEquals("Rotation.Speed", nestedRes["setting"])
        assertEquals(120, combatMod.rotationGroup.speedVal)

        val modeRes = McpClientTools.setModuleSetting("TestCombatHelper", "Mode", JsonPrimitive("Fast"))
        assertEquals("Fast", modeRes["newValue"])
        assertEquals("Fast", combatMod.modeGroup.activeMode.name)

        val modeNestedRes = McpClientTools.setModuleSetting("TestCombatHelper", "Mode.Fast.Delay", JsonPrimitive(2))
        assertEquals(2, combatMod.fastMode.delayVal)

        // Allowing HUD individually unlocks HUD while keeping Macros blocked
        McpAccessPolicy.allowDenylistModule("HUD", true)
        val hudToggled = McpClientTools.toggleModule("HUD", true)
        assertEquals(true, hudToggled["enabled"])
        assertThrows(IllegalStateException::class.java) {
            McpClientTools.setModuleSetting("Macros", "Range", JsonPrimitive(3.0f))
        }

        // Session unlock-all unlocks Macros too, and restoreSafeDefaults re-locks it
        McpAccessPolicy.enableSessionUnlockAll()
        val macrosUnlocked = McpClientTools.setModuleSetting("Macros", "Range", JsonPrimitive(3.5f))
        assertEquals(3.5f, macrosUnlocked["newValue"])

        McpAccessPolicy.restoreSafeDefaults()
        assertThrows(IllegalStateException::class.java) {
            McpClientTools.toggleModule("Macros", false)
        }
    }

    @Test
    fun `McpClientTools setSmartAutomation reads and updates SmartSwitches`() {
        McpAccessPolicy.configureFromLaunchFlag("assisted")
        val beforeMaster = ModuleSmartAutomation.enabled
        val beforeAutoFish = SmartSwitches.isOn(SmartFeature.AUTO_FISH)
        try {
            val readView = McpClientTools.setSmartAutomation(null)
            assertEquals(beforeAutoFish, findSmartFeatureState(readView, "autoFish"))

            if (!beforeMaster && !beforeAutoFish) {
                assertThrows(IllegalArgumentException::class.java) {
                    McpClientTools.setSmartAutomation(
                        JsonParser.parseString("""{"features":{"autoFish":true}}""").asJsonObject,
                    )
                }
            }

            val updated = McpClientTools.setSmartAutomation(
                JsonParser.parseString("""{"master":true,"features":{"autoFish":${!beforeAutoFish}}}""").asJsonObject,
            )
            assertEquals(true, updated["master"])
            assertEquals(!beforeAutoFish, findSmartFeatureState(updated, "autoFish"))
            assertEquals(!beforeAutoFish, SmartSwitches.isOn(SmartFeature.AUTO_FISH))
        } finally {
            SmartSwitches.set(SmartFeature.AUTO_FISH, beforeAutoFish)
            ModuleSmartAutomation.enabled = beforeMaster
        }
    }

    @Test
    fun `survival tier allows gotoXYZ with walkOnly and survival tools while locking modules tools until assisted`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            val byName = fetchToolDescriptions(id = 1)

            val expectedSurvivalUnlocked = listOf(
                "gotoXYZ", "stopPathing", "pathStatus", "selectHotbarSlot", "clickContainerSlot",
                "craftItem", "lookAt", "useItem", "attackEntity", "interactEntity", "sendChat",
                "mineBlock", "placeBlock", "interactBlock", "buildBlueprint", "buildStatus", "cancelBuild",
            )
            for (name in expectedSurvivalUnlocked) {
                val desc = assertNotNull(byName[name], "Expected tool '$name' in tools/list").let { byName.getValue(name) }
                assertFalse(desc.contains("[LOCKED"), "Tool '$name' must be unlocked under SURVIVAL, got: $desc")
            }

            val expectedSurvivalLocked = listOf(
                "smartGoto", "executeBaritone", "setRenderThrottle",
                "toggleModule", "setModuleSetting", "setSmartAutomation", "runCommand",
            )
            for (name in expectedSurvivalLocked) {
                val desc = byName[name]
                assertNotNull(desc, "Expected tool '$name' in tools/list")
                assertTrue(desc!!.contains("[LOCKED"), "Tool '$name' must be locked under SURVIVAL, got: $desc")
            }

            McpAccessPolicy.setScope(McpScope.MODULES, true)
            val assistedTools = fetchToolDescriptions(id = 2)
            for (name in listOf("smartGoto", "executeBaritone", "setRenderThrottle", "setModuleSetting", "setSmartAutomation")) {
                assertFalse(assistedTools.getValue(name).contains("[LOCKED"), "Tool '$name' should unlock with MODULES")
            }
            assertTrue(assistedTools.getValue("runCommand").contains("[LOCKED"))

            assertFalse(BaritoneService.goto(BaritoneGoal.Block(10, 64, 10), owner = "mcp", allowSmartUpgrade = false, walkOnly = true))
        }

    @Test
    fun `setModuleSetting rejects non-finite scalars and range endpoints without mutating settings`() {
        val combatMod = createTestModule("TestFiniteCheck")
        registerTestModules(combatMod)
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        val badScalarInputs = listOf(
            JsonPrimitive(Float.NaN),
            JsonPrimitive(Double.POSITIVE_INFINITY),
            JsonPrimitive(Double.NEGATIVE_INFINITY),
            JsonParser.parseString("1e309"),
            JsonParser.parseString("-1e309"),
            JsonParser.parseString("1e39"),
        )
        for (bad in badScalarInputs) {
            assertThrows(IllegalArgumentException::class.java, {
                McpClientTools.setModuleSetting("TestFiniteCheck", "Range", bad)
            }, "Expected non-finite scalar '$bad' to be rejected")
            assertEquals(3.0f, combatMod.rangeVal)
        }

        val badRangeInputs = listOf(
            JsonPrimitive("NaN..5.0"),
            JsonPrimitive("Infinity..5.0"),
            JsonPrimitive("1e309..5.0"),
            JsonParser.parseString("[1e309, 5.0]"),
            JsonParser.parseString("""["NaN", 5.0]"""),
            JsonParser.parseString("""{"from": 1e309, "to": 5.0}"""),
            JsonParser.parseString("""{"from": 1e39, "to": 5.0}"""),
        )
        for (badRange in badRangeInputs) {
            assertThrows(IllegalArgumentException::class.java, {
                McpClientTools.setModuleSetting("TestFiniteCheck", "FovRange", badRange)
            }, "Expected non-finite range '$badRange' to be rejected")
            assertEquals(1.0f..5.0f, combatMod.fovRangeVal)
        }

        val badGroupInput = JsonParser.parseString(
            """{"name":"Rotation","value":[{"name":"Speed","value":1e309,"valueType":"INT"}]}""",
        )
        assertThrows(IllegalArgumentException::class.java) {
            McpClientTools.setModuleSetting("TestFiniteCheck", "Rotation", badGroupInput)
        }
        assertEquals(90, combatMod.rotationGroup.speedVal)
    }

    @Test
    fun `setModuleSetting rejects nested FLOAT and FLOAT_RANGE 1e39 overflow in ValueGroup`() {
        val combatMod = createTestModule("TestNestedFiniteCheck")
        registerTestModules(combatMod)
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        val badNestedFloat = JsonParser.parseString(
            """{"name":"Rotation","value":[{"name":"FloatSpeed","value":1e39,"valueType":"FLOAT"}]}""",
        )
        assertThrows(IllegalArgumentException::class.java) {
            McpClientTools.setModuleSetting("TestNestedFiniteCheck", "Rotation", badNestedFloat)
        }
        assertEquals(1.5f, combatMod.rotationGroup.floatSpeedVal)

        val badNestedFloatNoType = JsonParser.parseString(
            """{"name":"Rotation","value":[{"name":"FloatSpeed","value":1e39}]}""",
        )
        assertThrows(IllegalArgumentException::class.java) {
            McpClientTools.setModuleSetting("TestNestedFiniteCheck", "Rotation", badNestedFloatNoType)
        }
        assertEquals(1.5f, combatMod.rotationGroup.floatSpeedVal)

        val badNestedFloatRange = JsonParser.parseString(
            """{"name":"Rotation","value":[{"name":"NestedFov","value":{"from":1e39,"to":5.0},"valueType":"FLOAT_RANGE"}]}""",
        )
        assertThrows(IllegalArgumentException::class.java) {
            McpClientTools.setModuleSetting("TestNestedFiniteCheck", "Rotation", badNestedFloatRange)
        }
        assertEquals(1.0f..5.0f, combatMod.rotationGroup.nestedFovVal)
    }

    @Test
    fun `setModuleSetting on ValueGroup returns sanitized plain Kotlin map with nested secrets redacted`() {
        val mod = createTestModule("TestProfileMod")
        registerTestModules(mod)
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        val updatePayload = JsonParser.parseString(
            """
            {
              "name": "Profile",
              "value": [
                {"name": "Password", "value": "updated-secret-pw", "valueType": "TEXT"},
                {"name": "Timeout", "value": 30, "valueType": "INT"}
              ]
            }
            """.trimIndent(),
        )

        val res = McpClientTools.setModuleSetting("TestProfileMod", "Profile", updatePayload)
        assertEquals("updated-secret-pw", mod.profileGroup.passwordVal)
        assertEquals(30, mod.profileGroup.timeoutVal)

        assertTrue(res["previousValue"] is Map<*, *>, "previousValue must be serialized as a plain Map")
        assertTrue(res["newValue"] is Map<*, *>, "newValue must be serialized as a plain Map")

        val serializedJson = com.google.gson.Gson().toJson(res)
        assertFalse(serializedJson.contains("initial-secret-pw"), "Initial password must be redacted")
        assertFalse(serializedJson.contains("updated-secret-pw"), "Updated password must be redacted")
        assertFalse(serializedJson.contains("tok-initial-secret"), "Nested apiToken must be redacted")

        @Suppress("UNCHECKED_CAST")
        val newGroup = res["newValue"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val entries = newGroup["value"] as List<Map<String, Any?>>
        val pwEntry = entries.first { it["name"] == "Password" }
        val tokenEntry = entries.first { it["name"] == "ApiToken" }
        val userEntry = entries.first { it["name"] == "Username" }
        val timeoutEntry = entries.first { it["name"] == "Timeout" }
        assertEquals("[REDACTED]", pwEntry["value"])
        assertEquals("[REDACTED]", tokenEntry["value"])
        assertEquals("steve", userEntry["value"])
        assertEquals(30, (timeoutEntry["value"] as Number).toInt())
    }

    @Test
    fun `item query matching blocks substring collisions in exact mode and prefers exact over substring`() {
        assertFalse(McpSurvivalActions.matchesItemQuery("minecraft:stone_bricks", "minecraft:stone", exactOnly = true))
        assertFalse(McpSurvivalActions.matchesItemQuery("minecraft:stone_slab", "stone", exactOnly = true))
        assertFalse(McpSurvivalActions.matchesItemQuery("minecraft:oak_fence_gate", "minecraft:oak_fence", exactOnly = true))
        assertTrue(McpSurvivalActions.matchesItemQuery("minecraft:stone", "minecraft:stone", exactOnly = true))
        assertTrue(McpSurvivalActions.matchesItemQuery("minecraft:stone", "stone", exactOnly = true))
        assertTrue(McpSurvivalActions.matchesItemQuery("minecraft:stone_bricks", "minecraft:stone", exactOnly = false))

        // Slot 0 (selected) holds stone_bricks; slot 12 (main inv) holds exact stone
        val inventoryIds = MutableList<String?>(36) { null }
        inventoryIds[0] = "minecraft:stone_bricks"
        inventoryIds[12] = "minecraft:stone"

        // selectHotbarSlot mode (exactOnly = false) prefers exact slot 12 over held substring slot 0
        assertEquals(
            12,
            McpSurvivalActions.findBestInventorySlot(inventoryIds, selectedSlot = 0, query = "minecraft:stone", exactOnly = false),
        )
        // exactOnly = true finds exact slot 12
        assertEquals(
            12,
            McpSurvivalActions.findBestInventorySlot(inventoryIds, selectedSlot = 0, query = "minecraft:stone", exactOnly = true),
        )

        // When only stone_bricks exists, exactOnly = true returns null while exactOnly = false falls back to slot 0
        inventoryIds[12] = null
        assertNull(
            McpSurvivalActions.findBestInventorySlot(inventoryIds, selectedSlot = 0, query = "minecraft:stone", exactOnly = true),
        )
        assertEquals(
            0,
            McpSurvivalActions.findBestInventorySlot(inventoryIds, selectedSlot = 0, query = "minecraft:stone", exactOnly = false),
        )
    }

    @Test
    fun `resolveItemIdForBlockQuery and placedBlockMatchesRequested handle redstone and wall variants`() {
        assertEquals("minecraft:redstone", McpSurvivalActions.resolveItemIdForBlockQuery("minecraft:redstone"))
        assertEquals("minecraft:redstone", McpSurvivalActions.resolveItemIdForBlockQuery("minecraft:redstone_wire"))
        assertEquals("minecraft:redstone", McpSurvivalActions.resolveItemIdForBlockQuery("redstone_wire"))
        assertEquals("minecraft:torch", McpSurvivalActions.resolveItemIdForBlockQuery("wall_torch"))
        assertEquals("minecraft:torch", McpSurvivalActions.resolveItemIdForBlockQuery("minecraft:wall_torch"))
        assertEquals("minecraft:redstone_torch", McpSurvivalActions.resolveItemIdForBlockQuery("redstone_wall_torch"))
        assertEquals("minecraft:soul_torch", McpSurvivalActions.resolveItemIdForBlockQuery("soul_wall_torch"))
        assertEquals("minecraft:string", McpSurvivalActions.resolveItemIdForBlockQuery("tripwire"))
        assertEquals("minecraft:oak_sign", McpSurvivalActions.resolveItemIdForBlockQuery("minecraft:oak_wall_sign"))
        assertEquals("minecraft:stone", McpSurvivalActions.resolveItemIdForBlockQuery("stone"))

        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:redstone_wire", "minecraft:redstone"))
        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:redstone_wire", "minecraft:redstone_wire"))
        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:redstone_wall_torch", "minecraft:redstone_torch"))
        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:wall_torch", "minecraft:torch"))
        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:soul_wall_torch", "minecraft:soul_torch"))
        assertTrue(McpSurvivalActions.placedBlockMatchesRequested("minecraft:tripwire", "minecraft:string"))
        assertTrue(
            McpSurvivalActions.placedBlockMatchesRequested(
                "minecraft:custom_wire",
                "minecraft:custom_dust",
                heldItemBlockId = "minecraft:custom_wire",
            ),
        )

        assertFalse(McpSurvivalActions.placedBlockMatchesRequested("minecraft:stone_bricks", "minecraft:stone"))
        assertFalse(McpSurvivalActions.placedBlockMatchesRequested("minecraft:oak_fence_gate", "minecraft:oak_fence"))
        assertFalse(McpSurvivalActions.placedBlockMatchesRequested("minecraft:redstone_torch", "minecraft:torch"))
        assertFalse(
            McpSurvivalActions.placedBlockMatchesRequested(
                "minecraft:air",
                "minecraft:stone",
                heldItemBlockId = "minecraft:air",
            ),
        )
    }

    @Test
    fun `computePlacementRotationForFacing matches Minecraft placement facing rules`() {
        val oppositeAxisBlocks = listOf(
            "minecraft:sticky_piston",
            "minecraft:piston",
            "minecraft:dispenser",
            "minecraft:dropper",
            "minecraft:crafter",
        )
        for (block in oppositeAxisBlocks) {
            assertEquals(0f to 0f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.NORTH), block)
            assertEquals(180f to 0f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.SOUTH), block)
            assertEquals(90f to 0f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.EAST), block)
            assertEquals(-90f to 0f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.WEST), block)
            assertEquals(0f to 90f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.UP), block)
            assertEquals(0f to -90f, McpSurvivalActions.computePlacementRotationForFacing(block, McpSurvivalActions.BlockFace.DOWN), block)
        }

        assertEquals(180f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.NORTH))
        assertEquals(0f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.SOUTH))
        assertEquals(-90f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.EAST))
        assertEquals(90f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.WEST))
        assertEquals(0f to -90f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.UP))
        assertEquals(0f to 90f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:observer", McpSurvivalActions.BlockFace.DOWN))

        for (diode in listOf("minecraft:repeater", "minecraft:comparator")) {
            assertEquals(180f to 0f, McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.NORTH), diode)
            assertEquals(0f to 0f, McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.SOUTH), diode)
            assertEquals(-90f to 0f, McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.EAST), diode)
            assertEquals(90f to 0f, McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.WEST), diode)
            assertThrows(IllegalArgumentException::class.java) {
                McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.UP)
            }
            assertThrows(IllegalArgumentException::class.java) {
                McpSurvivalActions.computePlacementRotationForFacing(diode, McpSurvivalActions.BlockFace.DOWN)
            }
        }

        assertEquals(0f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:chest", McpSurvivalActions.BlockFace.NORTH))
        assertEquals(180f to 0f, McpSurvivalActions.computePlacementRotationForFacing("minecraft:furnace", McpSurvivalActions.BlockFace.SOUTH))
        assertThrows(IllegalArgumentException::class.java) {
            McpSurvivalActions.computePlacementRotationForFacing("minecraft:chest", McpSurvivalActions.BlockFace.UP)
        }
    }

    @Test
    fun `placeBlock and buildBlueprint tool schemas expose optional facing and sneak parameters`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val out = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":77,"method":"tools/list"}""")
        assertEquals(200, out.statusCode)
        val tools = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        val byName = tools.associate { it.asJsonObject.get("name").asString to it.asJsonObject }

        val placeProps = byName.getValue("placeBlock").getAsJsonObject("inputSchema").getAsJsonObject("properties")
        assertTrue(placeProps.has("facing"))
        assertTrue(placeProps.has("sneak"))

        val voxelProps = byName.getValue("buildBlueprint")
            .getAsJsonObject("inputSchema")
            .getAsJsonObject("properties")
            .getAsJsonObject("voxels")
            .getAsJsonObject("items")
            .getAsJsonObject("properties")
        assertTrue(voxelProps.has("facing"))
        assertTrue(voxelProps.has("sneak"))
    }

    @Test
    fun `checkPlaceBlockPolicyAfterSync rejects world change pause disable revoked scope and selfDestruct`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val okSnap = McpAccessPolicy.snapshot()
        assertNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(okSnap, sameWorld = true, selfDestructed = false))

        assertNotNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(okSnap, sameWorld = false, selfDestructed = false))
        assertNotNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(okSnap, sameWorld = true, selfDestructed = true))

        McpAccessPolicy.setPaused(true)
        assertNotNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(McpAccessPolicy.snapshot(), sameWorld = true, selfDestructed = false))

        McpAccessPolicy.setPaused(false)
        McpAccessPolicy.setScope(McpScope.WORLD_BUILD, false)
        assertNotNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(McpAccessPolicy.snapshot(), sameWorld = true, selfDestructed = false))

        McpAccessPolicy.configureFromLaunchFlag(null)
        assertNotNull(McpSurvivalActions.checkPlaceBlockPolicyAfterSync(McpAccessPolicy.snapshot(), sameWorld = true, selfDestructed = false))
    }

    private suspend fun fetchToolDescriptions(id: Int): Map<String, String> {
        val out = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":$id,"method":"tools/list"}""")
        assertEquals(200, out.statusCode)
        val tools = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        return tools.associate {
            val obj = it.asJsonObject
            obj.get("name").asString to obj.get("description").asString
        }
    }

    private fun findSmartFeatureState(view: Map<String, Any?>, featureId: String): Boolean? {
        @Suppress("UNCHECKED_CAST")
        val features = view["features"] as List<Map<String, Any?>>
        return features.firstOrNull { it["id"] == featureId }?.get("enabled") as? Boolean
    }

    private fun registerTestModules(vararg mods: ClientModule) {
        for (mod in mods) {
            mod.walkKeyPath()
            registeredTestModules += mod
        }
        McpClientTools.modulesProvider = { registeredTestModules }
    }

    private fun createTestModule(name: String, aliases: List<String> = emptyList()): TestConfigurableModule =
        TestConfigurableModule(name, aliases)

    private class TestConfigurableModule(
        name: String,
        aliases: List<String> = emptyList(),
    ) : ClientModule(name, ModuleCategories.MISC, aliases = aliases) {
        var rangeVal by float("Range", 3.0f, 1.0f..6.0f)
        var fovRangeVal by floatRange("FovRange", 1.0f..5.0f, 0.0f..10.0f)
        val rotationGroup = tree(TestRotationGroup())
        val profileGroup = tree(TestProfileGroup())
        lateinit var fastMode: TestFastMode
            private set
        val modeGroup = choices("Mode", 0) { parent ->
            fastMode = TestFastMode(parent)
            arrayOf(TestNormalMode(parent), fastMode)
        }
    }

    private class TestRotationGroup : ValueGroup("Rotation") {
        var speedVal by int("Speed", 90, 1..180)
        var floatSpeedVal by float("FloatSpeed", 1.5f, 0.1f..10.0f)
        var nestedFovVal by floatRange("NestedFov", 1.0f..5.0f, 0.0f..10.0f)
    }

    private class TestProfileGroup : ValueGroup("Profile") {
        var usernameVal by text("Username", "steve")
        var passwordVal by text("Password", "initial-secret-pw")
        var apiTokenVal by text("ApiToken", "tok-initial-secret")
        var timeoutVal by int("Timeout", 15, 1..60)
    }

    private class TestNormalMode(override val parent: ModeValueGroup<*>) : Mode("Normal")
    private class TestFastMode(override val parent: ModeValueGroup<*>) : Mode("Fast") {
        var delayVal by int("Delay", 5, 0..20)
    }

    @Suppress("unused")
    private enum class UnusedChoice(override val tag: String) : Tagged {
        A("A"),
    }
}
