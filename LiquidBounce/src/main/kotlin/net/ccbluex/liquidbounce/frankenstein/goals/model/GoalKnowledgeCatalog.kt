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

package net.ccbluex.liquidbounce.frankenstein.goals.model

import java.util.Locale

private const val DIM_OVERWORLD = "minecraft:overworld"
private const val DIM_NETHER = "minecraft:the_nether"
private const val DIM_END = "minecraft:the_end"

private object CatalogIngredients {
    val OVERWORLD_WOODS = listOf(
        "oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
        "mangrove", "cherry", "pale_oak",
    )
    val NETHER_WOODS = listOf("crimson", "warped")
    val ALL_WOODS = OVERWORLD_WOODS + NETHER_WOODS + "bamboo"
    val DYE_COLORS = listOf(
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
        "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
    )

    val ALL_PLANKS: Set<String> = ALL_WOODS.mapTo(LinkedHashSet()) { "minecraft:${it}_planks" }
    val FLAMMABLE_LOGS: Set<String> = buildSet {
        for (wood in OVERWORLD_WOODS) {
            add("minecraft:${wood}_log")
            add("minecraft:${wood}_wood")
            add("minecraft:stripped_${wood}_log")
            add("minecraft:stripped_${wood}_wood")
        }
    }
    val ALL_WOODEN_SLABS: Set<String> = ALL_WOODS.mapTo(LinkedHashSet()) { "minecraft:${it}_slab" }

    val ANY_PLANKS = CatalogIngredientSpec("minecraft:oak_planks (any planks)", ALL_PLANKS)
    val ANY_FLAMMABLE_LOG = CatalogIngredientSpec("minecraft:oak_log (any log)", FLAMMABLE_LOGS)
    val ANY_WOODEN_SLAB = CatalogIngredientSpec("minecraft:oak_slab (any wood slab)", ALL_WOODEN_SLABS)
    val ANY_COAL = CatalogIngredientSpec(
        "minecraft:coal|charcoal",
        setOf("minecraft:coal", "minecraft:charcoal"),
    )
    val ANY_COBBLE = CatalogIngredientSpec(
        "minecraft:cobblestone",
        setOf("minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:blackstone"),
    )
    val ANY_SAND = CatalogIngredientSpec(
        "minecraft:sand",
        setOf("minecraft:sand", "minecraft:red_sand"),
    )

    fun exact(id: String): CatalogIngredientSpec {
        val full = if (id.contains(':')) id else "minecraft:$id"
        return CatalogIngredientSpec(full, setOf(full))
    }

    fun recipe(
        output: String,
        count: Int,
        grid: Pair<Int, Int>,
        cells: List<CatalogIngredientSpec?>,
    ): CatalogCraftRecipe = CatalogCraftRecipe(
        outputItemId = output,
        outputPerCraft = count,
        width = grid.first,
        height = grid.second,
        cells = cells,
    )
}

private object WoodAndBedRecipeCatalog {
    fun registerAll(target: MutableMap<String, CatalogCraftRecipe>) {
        registerOverworldWood(target)
        registerNetherAndBambooWood(target)
        registerBeds(target)
    }

    private fun registerOverworldWood(target: MutableMap<String, CatalogCraftRecipe>) {
        for (wood in CatalogIngredients.OVERWORLD_WOODS) {
            val planks = "minecraft:${wood}_planks"
            val logs = CatalogIngredientSpec(
                "minecraft:${wood}_log",
                setOf(
                    "minecraft:${wood}_log",
                    "minecraft:${wood}_wood",
                    "minecraft:stripped_${wood}_log",
                    "minecraft:stripped_${wood}_wood",
                ),
            )
            target[planks] = CatalogIngredients.recipe(planks, 4, 1 to 1, listOf(logs))
            registerFurniture(target, wood, CatalogIngredients.exact(planks))
        }
    }

    private fun registerNetherAndBambooWood(target: MutableMap<String, CatalogCraftRecipe>) {
        for (wood in CatalogIngredients.NETHER_WOODS) {
            val planks = "minecraft:${wood}_planks"
            val stems = CatalogIngredientSpec(
                "minecraft:${wood}_stem",
                setOf(
                    "minecraft:${wood}_stem",
                    "minecraft:${wood}_hyphae",
                    "minecraft:stripped_${wood}_stem",
                    "minecraft:stripped_${wood}_hyphae",
                ),
            )
            target[planks] = CatalogIngredients.recipe(planks, 4, 1 to 1, listOf(stems))
            registerFurniture(target, wood, CatalogIngredients.exact(planks))
        }
        val bamboo = CatalogIngredients.exact("bamboo")
        val bambooPlanks = "minecraft:bamboo_planks"
        val bambooBlocks = CatalogIngredientSpec(
            "minecraft:bamboo_block",
            setOf("minecraft:bamboo_block", "minecraft:stripped_bamboo_block"),
        )
        target["minecraft:bamboo_block"] = CatalogIngredients.recipe(
            "minecraft:bamboo_block",
            1,
            3 to 3,
            List(9) { bamboo },
        )
        target[bambooPlanks] = CatalogIngredients.recipe(bambooPlanks, 2, 1 to 1, listOf(bambooBlocks))
        registerFurniture(target, "bamboo", CatalogIngredients.exact(bambooPlanks))
        val plank = CatalogIngredients.exact(bambooPlanks)
        target["minecraft:bamboo_raft"] = CatalogIngredients.recipe(
            "minecraft:bamboo_raft",
            1,
            3 to 2,
            listOf(plank, null, plank, plank, plank, plank),
        )
    }

    private fun registerFurniture(
        target: MutableMap<String, CatalogCraftRecipe>,
        wood: String,
        plank: CatalogIngredientSpec,
    ) {
        val stick = CatalogIngredients.exact("stick")
        target["minecraft:${wood}_door"] =
            CatalogIngredients.recipe("minecraft:${wood}_door", 3, 2 to 3, List(6) { plank })
        target["minecraft:${wood}_slab"] =
            CatalogIngredients.recipe("minecraft:${wood}_slab", 6, 3 to 1, listOf(plank, plank, plank))
        target["minecraft:${wood}_stairs"] = CatalogIngredients.recipe(
            "minecraft:${wood}_stairs",
            4,
            3 to 3,
            listOf(plank, null, null, plank, plank, null, plank, plank, plank),
        )
        target["minecraft:${wood}_fence"] = CatalogIngredients.recipe(
            "minecraft:${wood}_fence",
            3,
            3 to 2,
            listOf(plank, stick, plank, plank, stick, plank),
        )
        target["minecraft:${wood}_fence_gate"] = CatalogIngredients.recipe(
            "minecraft:${wood}_fence_gate",
            1,
            3 to 2,
            listOf(stick, plank, stick, stick, plank, stick),
        )
        target["minecraft:${wood}_pressure_plate"] =
            CatalogIngredients.recipe("minecraft:${wood}_pressure_plate", 1, 2 to 1, listOf(plank, plank))
        target["minecraft:${wood}_button"] =
            CatalogIngredients.recipe("minecraft:${wood}_button", 1, 1 to 1, listOf(plank))
        target["minecraft:${wood}_sign"] = CatalogIngredients.recipe(
            "minecraft:${wood}_sign",
            3,
            3 to 3,
            listOf(plank, plank, plank, plank, plank, plank, null, stick, null),
        )
        if (wood != "crimson" && wood != "warped" && wood != "bamboo") {
            target["minecraft:${wood}_boat"] = CatalogIngredients.recipe(
                "minecraft:${wood}_boat",
                1,
                3 to 2,
                listOf(plank, null, plank, plank, plank, plank),
            )
        }
    }

    private fun registerBeds(target: MutableMap<String, CatalogCraftRecipe>) {
        val planks = CatalogIngredients.ANY_PLANKS
        for (color in CatalogIngredients.DYE_COLORS) {
            val wool = CatalogIngredients.exact("${color}_wool")
            target["minecraft:${color}_bed"] = CatalogIngredients.recipe(
                "minecraft:${color}_bed",
                1,
                3 to 2,
                listOf(wool, wool, wool, planks, planks, planks),
            )
        }
    }
}

private object CoreAndGearRecipeCatalog {
    fun registerAll(target: MutableMap<String, CatalogCraftRecipe>) {
        registerCoreSurvival(target)
        registerToolsAndArmor(target)
        registerBuildingBlocks(target)
        registerStorageBlocks(target)
    }

    private fun registerCoreSurvival(target: MutableMap<String, CatalogCraftRecipe>) {
        val planks = CatalogIngredients.ANY_PLANKS
        val cobble = CatalogIngredients.ANY_COBBLE
        val stick = CatalogIngredients.exact("stick")
        val iron = CatalogIngredients.exact("iron_ingot")
        val slab = CatalogIngredients.ANY_WOODEN_SLAB
        target["minecraft:stick"] = CatalogIngredients.recipe("minecraft:stick", 4, 1 to 2, listOf(planks, planks))
        target["minecraft:crafting_table"] =
            CatalogIngredients.recipe("minecraft:crafting_table", 1, 2 to 2, List(4) { planks })
        target["minecraft:torch"] =
            CatalogIngredients.recipe("minecraft:torch", 4, 1 to 2, listOf(CatalogIngredients.ANY_COAL, stick))
        target["minecraft:chest"] = CatalogIngredients.recipe(
            "minecraft:chest",
            1,
            3 to 3,
            listOf(planks, planks, planks, planks, null, planks, planks, planks, planks),
        )
        target["minecraft:barrel"] = CatalogIngredients.recipe(
            "minecraft:barrel",
            1,
            3 to 3,
            listOf(planks, slab, planks, planks, null, planks, planks, slab, planks),
        )
        target["minecraft:furnace"] = CatalogIngredients.recipe(
            "minecraft:furnace",
            1,
            3 to 3,
            listOf(cobble, cobble, cobble, cobble, null, cobble, cobble, cobble, cobble),
        )
        target["minecraft:ladder"] = CatalogIngredients.recipe(
            "minecraft:ladder",
            3,
            3 to 3,
            listOf(stick, null, stick, stick, stick, stick, stick, null, stick),
        )
        target["minecraft:bread"] = CatalogIngredients.recipe(
            "minecraft:bread",
            1,
            3 to 1,
            List(3) { CatalogIngredients.exact("wheat") },
        )
        target["minecraft:bucket"] =
            CatalogIngredients.recipe("minecraft:bucket", 1, 3 to 2, listOf(iron, null, iron, null, iron, null))
        target["minecraft:shears"] =
            CatalogIngredients.recipe("minecraft:shears", 1, 2 to 2, listOf(null, iron, iron, null))
        target["minecraft:flint_and_steel"] = CatalogIngredients.recipe(
            "minecraft:flint_and_steel",
            1,
            2 to 2,
            listOf(iron, null, null, CatalogIngredients.exact("flint")),
        )
        target["minecraft:shield"] = CatalogIngredients.recipe(
            "minecraft:shield",
            1,
            3 to 3,
            listOf(planks, iron, planks, planks, planks, planks, null, planks, null),
        )
    }

    private fun registerToolsAndArmor(target: MutableMap<String, CatalogCraftRecipe>) {
        registerToolSet(target, "wooden", CatalogIngredients.ANY_PLANKS)
        registerToolSet(target, "stone", CatalogIngredients.ANY_COBBLE)
        registerToolSet(target, "iron", CatalogIngredients.exact("iron_ingot"))
        registerToolSet(target, "golden", CatalogIngredients.exact("gold_ingot"))
        registerToolSet(target, "diamond", CatalogIngredients.exact("diamond"))
        registerArmorSet(target, "leather", CatalogIngredients.exact("leather"))
        registerArmorSet(target, "iron", CatalogIngredients.exact("iron_ingot"))
        registerArmorSet(target, "golden", CatalogIngredients.exact("gold_ingot"))
        registerArmorSet(target, "diamond", CatalogIngredients.exact("diamond"))
    }

    private fun registerToolSet(
        target: MutableMap<String, CatalogCraftRecipe>,
        tier: String,
        mat: CatalogIngredientSpec,
    ) {
        val stick = CatalogIngredients.exact("stick")
        target["minecraft:${tier}_pickaxe"] = CatalogIngredients.recipe(
            "minecraft:${tier}_pickaxe",
            1,
            3 to 3,
            listOf(mat, mat, mat, null, stick, null, null, stick, null),
        )
        target["minecraft:${tier}_axe"] = CatalogIngredients.recipe(
            "minecraft:${tier}_axe",
            1,
            2 to 3,
            listOf(mat, mat, mat, stick, null, stick),
        )
        target["minecraft:${tier}_shovel"] =
            CatalogIngredients.recipe("minecraft:${tier}_shovel", 1, 1 to 3, listOf(mat, stick, stick))
        target["minecraft:${tier}_sword"] =
            CatalogIngredients.recipe("minecraft:${tier}_sword", 1, 1 to 3, listOf(mat, mat, stick))
        target["minecraft:${tier}_hoe"] =
            CatalogIngredients.recipe("minecraft:${tier}_hoe", 1, 2 to 3, listOf(mat, mat, null, stick, null, stick))
    }

    private fun registerArmorSet(
        target: MutableMap<String, CatalogCraftRecipe>,
        tier: String,
        mat: CatalogIngredientSpec,
    ) {
        target["minecraft:${tier}_helmet"] =
            CatalogIngredients.recipe("minecraft:${tier}_helmet", 1, 3 to 2, listOf(mat, mat, mat, mat, null, mat))
        target["minecraft:${tier}_chestplate"] = CatalogIngredients.recipe(
            "minecraft:${tier}_chestplate",
            1,
            3 to 3,
            listOf(mat, null, mat, mat, mat, mat, mat, mat, mat),
        )
        target["minecraft:${tier}_leggings"] = CatalogIngredients.recipe(
            "minecraft:${tier}_leggings",
            1,
            3 to 3,
            listOf(mat, mat, mat, mat, null, mat, mat, null, mat),
        )
        target["minecraft:${tier}_boots"] =
            CatalogIngredients.recipe("minecraft:${tier}_boots", 1, 3 to 2, listOf(mat, null, mat, mat, null, mat))
    }

    private fun registerBuildingBlocks(target: MutableMap<String, CatalogCraftRecipe>) {
        val cobble = CatalogIngredients.exact("cobblestone")
        val stone = CatalogIngredients.exact("stone")
        target["minecraft:cobblestone_slab"] =
            CatalogIngredients.recipe("minecraft:cobblestone_slab", 6, 3 to 1, listOf(cobble, cobble, cobble))
        target["minecraft:cobblestone_stairs"] = CatalogIngredients.recipe(
            "minecraft:cobblestone_stairs",
            4,
            3 to 3,
            listOf(cobble, null, null, cobble, cobble, null, cobble, cobble, cobble),
        )
        target["minecraft:cobblestone_wall"] =
            CatalogIngredients.recipe("minecraft:cobblestone_wall", 6, 3 to 2, List(6) { cobble })
        target["minecraft:stone_slab"] =
            CatalogIngredients.recipe("minecraft:stone_slab", 6, 3 to 1, listOf(stone, stone, stone))
        target["minecraft:stone_stairs"] = CatalogIngredients.recipe(
            "minecraft:stone_stairs",
            4,
            3 to 3,
            listOf(stone, null, null, stone, stone, null, stone, stone, stone),
        )
        target["minecraft:stone_bricks"] =
            CatalogIngredients.recipe("minecraft:stone_bricks", 4, 2 to 2, List(4) { stone })
        target["minecraft:bricks"] =
            CatalogIngredients.recipe("minecraft:bricks", 1, 2 to 2, List(4) { CatalogIngredients.exact("brick") })
        target["minecraft:nether_bricks"] = CatalogIngredients.recipe(
            "minecraft:nether_bricks",
            1,
            2 to 2,
            List(4) { CatalogIngredients.exact("nether_brick") },
        )
        target["minecraft:quartz_block"] = CatalogIngredients.recipe(
            "minecraft:quartz_block",
            1,
            2 to 2,
            List(4) { CatalogIngredients.exact("quartz") },
        )
    }

    private fun registerStorageBlocks(target: MutableMap<String, CatalogCraftRecipe>) {
        val pairs = listOf(
            "minecraft:coal" to "minecraft:coal_block",
            "minecraft:iron_ingot" to "minecraft:iron_block",
            "minecraft:gold_ingot" to "minecraft:gold_block",
            "minecraft:diamond" to "minecraft:diamond_block",
            "minecraft:wheat" to "minecraft:hay_block",
        )
        for ((unitId, blockId) in pairs) {
            val unit = CatalogIngredients.exact(unitId)
            val block = CatalogIngredients.exact(blockId)
            target[blockId] = CatalogIngredients.recipe(blockId, 1, 3 to 3, List(9) { unit })
            target[unitId] = CatalogIngredients.recipe(unitId, 9, 1 to 1, listOf(block))
        }
    }
}

private object UtilityAndRedstoneRecipeCatalog {
    fun registerAll(target: MutableMap<String, CatalogCraftRecipe>) {
        registerWorkstationsAndBooks(target)
        registerRedstone(target)
        registerTransportAndInstruments(target)
        registerCombatAndMiscUtility(target)
    }

    private fun registerWorkstationsAndBooks(target: MutableMap<String, CatalogCraftRecipe>) {
        val iron = CatalogIngredients.exact("iron_ingot")
        val furnace = CatalogIngredients.exact("furnace")
        val smoothStone = CatalogIngredients.exact("smooth_stone")
        val log = CatalogIngredients.ANY_FLAMMABLE_LOG
        val ironBlock = CatalogIngredients.exact("iron_block")
        val diamond = CatalogIngredients.exact("diamond")
        val obsidian = CatalogIngredients.exact("obsidian")
        val book = CatalogIngredients.exact("book")
        val paper = CatalogIngredients.exact("paper")
        val planks = CatalogIngredients.ANY_PLANKS

        target["minecraft:blast_furnace"] = CatalogIngredients.recipe(
            "minecraft:blast_furnace",
            1,
            3 to 3,
            listOf(iron, iron, iron, iron, furnace, iron, smoothStone, smoothStone, smoothStone),
        )
        target["minecraft:smoker"] = CatalogIngredients.recipe(
            "minecraft:smoker",
            1,
            3 to 3,
            listOf(null, log, null, log, furnace, log, null, log, null),
        )
        target["minecraft:anvil"] = CatalogIngredients.recipe(
            "minecraft:anvil",
            1,
            3 to 3,
            listOf(ironBlock, ironBlock, ironBlock, null, iron, null, iron, iron, iron),
        )
        target["minecraft:enchanting_table"] = CatalogIngredients.recipe(
            "minecraft:enchanting_table",
            1,
            3 to 3,
            listOf(null, book, null, diamond, obsidian, diamond, obsidian, obsidian, obsidian),
        )
        target["minecraft:bookshelf"] = CatalogIngredients.recipe(
            "minecraft:bookshelf",
            1,
            3 to 3,
            listOf(planks, planks, planks, book, book, book, planks, planks, planks),
        )
        target["minecraft:book"] = CatalogIngredients.recipe(
            "minecraft:book",
            1,
            2 to 2,
            listOf(paper, paper, paper, CatalogIngredients.exact("leather")),
        )
        target["minecraft:paper"] = CatalogIngredients.recipe(
            "minecraft:paper",
            3,
            3 to 1,
            List(3) { CatalogIngredients.exact("sugar_cane") },
        )
    }

    private fun registerRedstone(target: MutableMap<String, CatalogCraftRecipe>) {
        val iron = CatalogIngredients.exact("iron_ingot")
        val redstone = CatalogIngredients.exact("redstone")
        val stick = CatalogIngredients.exact("stick")
        val stone = CatalogIngredients.exact("stone")
        val cobble = CatalogIngredients.exact("cobblestone")
        val rTorch = CatalogIngredients.exact("redstone_torch")
        val quartz = CatalogIngredients.exact("quartz")
        val planks = CatalogIngredients.ANY_PLANKS
        val sand = CatalogIngredients.ANY_SAND
        val gunpowder = CatalogIngredients.exact("gunpowder")

        target["minecraft:hopper"] = CatalogIngredients.recipe(
            "minecraft:hopper",
            1,
            3 to 3,
            listOf(iron, null, iron, iron, CatalogIngredients.exact("chest"), iron, null, iron, null),
        )
        target["minecraft:piston"] = CatalogIngredients.recipe(
            "minecraft:piston",
            1,
            3 to 3,
            listOf(planks, planks, planks, cobble, iron, cobble, cobble, redstone, cobble),
        )
        target["minecraft:observer"] = CatalogIngredients.recipe(
            "minecraft:observer",
            1,
            3 to 3,
            listOf(cobble, cobble, cobble, redstone, redstone, quartz, cobble, cobble, cobble),
        )
        target["minecraft:redstone_torch"] =
            CatalogIngredients.recipe("minecraft:redstone_torch", 1, 1 to 2, listOf(redstone, stick))
        target["minecraft:repeater"] = CatalogIngredients.recipe(
            "minecraft:repeater",
            1,
            3 to 2,
            listOf(rTorch, redstone, rTorch, stone, stone, stone),
        )
        target["minecraft:comparator"] = CatalogIngredients.recipe(
            "minecraft:comparator",
            1,
            3 to 3,
            listOf(null, rTorch, null, rTorch, quartz, rTorch, stone, stone, stone),
        )
        target["minecraft:tnt"] = CatalogIngredients.recipe(
            "minecraft:tnt",
            1,
            3 to 3,
            listOf(gunpowder, sand, gunpowder, sand, gunpowder, sand, gunpowder, sand, gunpowder),
        )
    }

    private fun registerTransportAndInstruments(target: MutableMap<String, CatalogCraftRecipe>) {
        val iron = CatalogIngredients.exact("iron_ingot")
        val gold = CatalogIngredients.exact("gold_ingot")
        val redstone = CatalogIngredients.exact("redstone")
        val stick = CatalogIngredients.exact("stick")
        target["minecraft:rail"] = CatalogIngredients.recipe(
            "minecraft:rail",
            16,
            3 to 3,
            listOf(iron, null, iron, iron, stick, iron, iron, null, iron),
        )
        target["minecraft:minecart"] =
            CatalogIngredients.recipe("minecraft:minecart", 1, 3 to 2, listOf(iron, null, iron, iron, iron, iron))
        target["minecraft:compass"] = CatalogIngredients.recipe(
            "minecraft:compass",
            1,
            3 to 3,
            listOf(null, iron, null, iron, redstone, iron, null, iron, null),
        )
        target["minecraft:clock"] = CatalogIngredients.recipe(
            "minecraft:clock",
            1,
            3 to 3,
            listOf(null, gold, null, gold, redstone, gold, null, gold, null),
        )
    }

    private fun registerCombatAndMiscUtility(target: MutableMap<String, CatalogCraftRecipe>) {
        val iron = CatalogIngredients.exact("iron_ingot")
        val gold = CatalogIngredients.exact("gold_ingot")
        val ironNugget = CatalogIngredients.exact("iron_nugget")
        val stick = CatalogIngredients.exact("stick")
        val string = CatalogIngredients.exact("string")

        target["minecraft:iron_nugget"] = CatalogIngredients.recipe("minecraft:iron_nugget", 9, 1 to 1, listOf(iron))
        target["minecraft:gold_nugget"] = CatalogIngredients.recipe("minecraft:gold_nugget", 9, 1 to 1, listOf(gold))
        target["minecraft:lantern"] = CatalogIngredients.recipe(
            "minecraft:lantern",
            1,
            3 to 3,
            listOf(
                ironNugget, ironNugget, ironNugget,
                ironNugget, CatalogIngredients.exact("torch"), ironNugget,
                ironNugget, ironNugget, ironNugget,
            ),
        )
        target["minecraft:glass_pane"] = CatalogIngredients.recipe(
            "minecraft:glass_pane",
            16,
            3 to 2,
            List(6) { CatalogIngredients.exact("glass") },
        )
        target["minecraft:iron_bars"] = CatalogIngredients.recipe("minecraft:iron_bars", 16, 3 to 2, List(6) { iron })
        target["minecraft:golden_apple"] = CatalogIngredients.recipe(
            "minecraft:golden_apple",
            1,
            3 to 3,
            listOf(gold, gold, gold, gold, CatalogIngredients.exact("apple"), gold, gold, gold, gold),
        )
        target["minecraft:bow"] = CatalogIngredients.recipe(
            "minecraft:bow",
            1,
            3 to 3,
            listOf(null, stick, string, stick, null, string, null, stick, string),
        )
        target["minecraft:arrow"] = CatalogIngredients.recipe(
            "minecraft:arrow",
            4,
            1 to 3,
            listOf(CatalogIngredients.exact("flint"), stick, CatalogIngredients.exact("feather")),
        )
        target["minecraft:fishing_rod"] = CatalogIngredients.recipe(
            "minecraft:fishing_rod",
            1,
            3 to 3,
            listOf(null, null, stick, null, stick, string, stick, null, string),
        )
        target["minecraft:white_wool"] = CatalogIngredients.recipe("minecraft:white_wool", 1, 2 to 2, List(4) { string })
    }
}

private object SmeltAndFuelCatalog {
    val smeltRecipes: List<CatalogSmeltRecipe> = listOf(
        CatalogSmeltRecipe(
            inputItemId = "minecraft:raw_iron",
            outputItemId = "minecraft:iron_ingot",
            acceptedInputs = setOf("minecraft:raw_iron", "minecraft:iron_ore", "minecraft:deepslate_iron_ore"),
        ),
        CatalogSmeltRecipe(
            inputItemId = "minecraft:raw_gold",
            outputItemId = "minecraft:gold_ingot",
            acceptedInputs = setOf(
                "minecraft:raw_gold",
                "minecraft:gold_ore",
                "minecraft:deepslate_gold_ore",
                "minecraft:nether_gold_ore",
            ),
        ),
        CatalogSmeltRecipe(
            inputItemId = "minecraft:raw_copper",
            outputItemId = "minecraft:copper_ingot",
            acceptedInputs = setOf("minecraft:raw_copper", "minecraft:copper_ore", "minecraft:deepslate_copper_ore"),
        ),
        CatalogSmeltRecipe("minecraft:cobblestone", "minecraft:stone"),
        CatalogSmeltRecipe("minecraft:stone", "minecraft:smooth_stone"),
        CatalogSmeltRecipe(
            inputItemId = "minecraft:sand",
            outputItemId = "minecraft:glass",
            acceptedInputs = setOf("minecraft:sand", "minecraft:red_sand"),
        ),
        CatalogSmeltRecipe("minecraft:clay_ball", "minecraft:brick"),
        CatalogSmeltRecipe("minecraft:netherrack", "minecraft:nether_brick"),
        CatalogSmeltRecipe(
            inputItemId = "minecraft:oak_log",
            outputItemId = "minecraft:charcoal",
            acceptedInputs = CatalogIngredients.FLAMMABLE_LOGS,
        ),
        CatalogSmeltRecipe("minecraft:beef", "minecraft:cooked_beef"),
        CatalogSmeltRecipe("minecraft:porkchop", "minecraft:cooked_porkchop"),
        CatalogSmeltRecipe("minecraft:chicken", "minecraft:cooked_chicken"),
        CatalogSmeltRecipe("minecraft:mutton", "minecraft:cooked_mutton"),
        CatalogSmeltRecipe("minecraft:cod", "minecraft:cooked_cod"),
        CatalogSmeltRecipe("minecraft:salmon", "minecraft:cooked_salmon"),
        CatalogSmeltRecipe("minecraft:potato", "minecraft:baked_potato"),
        CatalogSmeltRecipe("minecraft:rabbit", "minecraft:cooked_rabbit"),
        CatalogSmeltRecipe("minecraft:kelp", "minecraft:dried_kelp"),
        CatalogSmeltRecipe("minecraft:ancient_debris", "minecraft:netherite_scrap"),
    )

    val byOutput: Map<String, CatalogSmeltRecipe> = smeltRecipes.associateBy { it.outputItemId }
    val byInput: Map<String, CatalogSmeltRecipe> = buildMap {
        for (recipe in smeltRecipes) {
            for (input in recipe.acceptedInputs) {
                putIfAbsent(input, recipe)
            }
        }
    }

    val fuelRates: Map<String, Double> = buildMap {
        put("minecraft:lava_bucket", 100.0)
        put("minecraft:coal_block", 80.0)
        put("minecraft:dried_kelp_block", 20.0)
        put("minecraft:blaze_rod", 12.0)
        put("minecraft:coal", 8.0)
        put("minecraft:charcoal", 8.0)
        put("minecraft:stick", 0.5)
        for (wood in CatalogIngredients.OVERWORLD_WOODS) {
            put("minecraft:${wood}_planks", 1.5)
            put("minecraft:${wood}_log", 1.5)
            put("minecraft:${wood}_wood", 1.5)
            put("minecraft:stripped_${wood}_log", 1.5)
            put("minecraft:stripped_${wood}_wood", 1.5)
            put("minecraft:${wood}_slab", 0.75)
        }
        put("minecraft:bamboo_planks", 1.5)
        put("minecraft:bamboo_slab", 0.75)
    }
}

private object WorldSourceCatalog {
    val mineSources: Map<String, CatalogMineSource> = buildMap {
        registerWoodMineSources(this)
        registerOreAndMineralSources(this)
        registerSurfaceAndNetherSources(this)
    }

    val mobDropSources: Map<String, CatalogMobDropSource> = buildMap {
        registerPassiveMobDrops(this)
        registerHostileMobDrops(this)
    }

    val hostileEntities: Set<String> = setOf(
        "minecraft:zombie", "minecraft:husk", "minecraft:drowned", "minecraft:skeleton",
        "minecraft:stray", "minecraft:bogged", "minecraft:creeper", "minecraft:spider",
        "minecraft:cave_spider", "minecraft:enderman", "minecraft:blaze", "minecraft:slime",
        "minecraft:magma_cube", "minecraft:witch", "minecraft:phantom", "minecraft:pillager",
        "minecraft:vindicator", "minecraft:evoker", "minecraft:ravager", "minecraft:ghast",
        "minecraft:wither_skeleton", "minecraft:piglin", "minecraft:piglin_brute",
        "minecraft:hoglin", "minecraft:zoglin", "minecraft:zombified_piglin", "minecraft:guardian",
        "minecraft:elder_guardian", "minecraft:shulker", "minecraft:silverfish",
        "minecraft:endermite", "minecraft:vex", "minecraft:warden", "minecraft:breeze",
    )

    private fun MutableMap<String, CatalogMineSource>.addMine(
        drop: String,
        blocks: List<String>,
        tierAndYield: Pair<ToolTier, Double>,
        dims: Set<String> = setOf(DIM_OVERWORLD),
    ) {
        put(
            drop,
            CatalogMineSource(
                dropItemId = drop,
                candidateBlocks = blocks,
                minPickaxeTier = tierAndYield.first,
                yieldPerBlock = tierAndYield.second,
                dimensions = dims,
            ),
        )
    }

    private fun MutableMap<String, CatalogMobDropSource>.addPassiveDrop(
        drop: String,
        entity: String,
        avgDrop: Double,
        preferShears: Boolean = false,
    ) {
        put(
            drop,
            CatalogMobDropSource(
                dropItemId = drop,
                candidateEntities = listOf(entity),
                isHostile = false,
                preferShears = preferShears,
                avgDropPerKill = avgDrop,
                minWeaponTier = ToolTier.NONE,
                dimensions = setOf(DIM_OVERWORLD),
            ),
        )
    }

    private fun MutableMap<String, CatalogMobDropSource>.addHostileDrop(
        drop: String,
        entities: List<String>,
        tierAndYield: Pair<ToolTier, Double>,
        dims: Set<String> = setOf(DIM_OVERWORLD),
    ) {
        put(
            drop,
            CatalogMobDropSource(
                dropItemId = drop,
                candidateEntities = entities,
                isHostile = true,
                preferShears = false,
                avgDropPerKill = tierAndYield.second,
                minWeaponTier = tierAndYield.first,
                dimensions = dims,
            ),
        )
    }

    private fun registerWoodMineSources(target: MutableMap<String, CatalogMineSource>) {
        for (wood in CatalogIngredients.OVERWORLD_WOODS) {
            val logId = "minecraft:${wood}_log"
            target.addMine(logId, listOf(logId), ToolTier.NONE to 1.0)
        }
        for (wood in CatalogIngredients.NETHER_WOODS) {
            val stemId = "minecraft:${wood}_stem"
            target.addMine(stemId, listOf(stemId), ToolTier.NONE to 1.0, setOf(DIM_NETHER))
        }
        target.addMine("minecraft:bamboo", listOf("minecraft:bamboo"), ToolTier.NONE to 1.0)
    }

    private fun registerOreAndMineralSources(target: MutableMap<String, CatalogMineSource>) {
        target.addMine("minecraft:cobblestone", listOf("minecraft:stone", "minecraft:cobblestone"), ToolTier.WOOD to 1.0)
        target.addMine(
            "minecraft:cobbled_deepslate",
            listOf("minecraft:deepslate", "minecraft:cobbled_deepslate"),
            ToolTier.WOOD to 1.0,
        )
        target.addMine("minecraft:coal", listOf("minecraft:coal_ore", "minecraft:deepslate_coal_ore"), ToolTier.WOOD to 1.0)
        target.addMine(
            "minecraft:raw_iron",
            listOf("minecraft:iron_ore", "minecraft:deepslate_iron_ore"),
            ToolTier.STONE to 1.0,
        )
        target.addMine(
            "minecraft:raw_copper",
            listOf("minecraft:copper_ore", "minecraft:deepslate_copper_ore"),
            ToolTier.STONE to 3.0,
        )
        target.addMine(
            "minecraft:raw_gold",
            listOf("minecraft:gold_ore", "minecraft:deepslate_gold_ore"),
            ToolTier.IRON to 1.0,
        )
        target.addMine(
            "minecraft:diamond",
            listOf("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"),
            ToolTier.IRON to 1.0,
        )
        target.addMine(
            "minecraft:redstone",
            listOf("minecraft:redstone_ore", "minecraft:deepslate_redstone_ore"),
            ToolTier.IRON to 4.5,
        )
        target.addMine(
            "minecraft:lapis_lazuli",
            listOf("minecraft:lapis_ore", "minecraft:deepslate_lapis_ore"),
            ToolTier.STONE to 6.0,
        )
        target.addMine(
            "minecraft:obsidian",
            listOf("minecraft:obsidian"),
            ToolTier.DIAMOND to 1.0,
            setOf(DIM_OVERWORLD, DIM_NETHER, DIM_END),
        )
    }

    private fun registerSurfaceAndNetherSources(target: MutableMap<String, CatalogMineSource>) {
        val nether = setOf(DIM_NETHER)
        val overworldAndNether = setOf(DIM_OVERWORLD, DIM_NETHER)
        target.addMine("minecraft:sand", listOf("minecraft:sand"), ToolTier.NONE to 1.0)
        target.addMine("minecraft:red_sand", listOf("minecraft:red_sand"), ToolTier.NONE to 1.0)
        target.addMine("minecraft:gravel", listOf("minecraft:gravel"), ToolTier.NONE to 1.0, overworldAndNether)
        target.addMine("minecraft:flint", listOf("minecraft:gravel"), ToolTier.NONE to 0.1, overworldAndNether)
        target.addMine("minecraft:dirt", listOf("minecraft:dirt", "minecraft:grass_block"), ToolTier.NONE to 1.0)
        target.addMine("minecraft:clay_ball", listOf("minecraft:clay"), ToolTier.NONE to 4.0)
        target.addMine("minecraft:sugar_cane", listOf("minecraft:sugar_cane"), ToolTier.NONE to 1.0)
        target.addMine("minecraft:wheat", listOf("minecraft:wheat"), ToolTier.NONE to 1.0)
        target.addMine("minecraft:blackstone", listOf("minecraft:blackstone"), ToolTier.WOOD to 1.0, nether)
        target.addMine("minecraft:netherrack", listOf("minecraft:netherrack"), ToolTier.WOOD to 1.0, nether)
        target.addMine("minecraft:glowstone_dust", listOf("minecraft:glowstone"), ToolTier.NONE to 3.0, nether)
        target.addMine("minecraft:quartz", listOf("minecraft:nether_quartz_ore"), ToolTier.WOOD to 1.0, nether)
        target.addMine("minecraft:ancient_debris", listOf("minecraft:ancient_debris"), ToolTier.DIAMOND to 1.0, nether)
    }

    private fun registerPassiveMobDrops(target: MutableMap<String, CatalogMobDropSource>) {
        target.addPassiveDrop("minecraft:white_wool", "minecraft:sheep", 1.5, preferShears = true)
        target.addPassiveDrop("minecraft:mutton", "minecraft:sheep", 1.5)
        target.addPassiveDrop("minecraft:beef", "minecraft:cow", 2.0)
        target.addPassiveDrop("minecraft:leather", "minecraft:cow", 1.0)
        target.addPassiveDrop("minecraft:porkchop", "minecraft:pig", 2.0)
        target.addPassiveDrop("minecraft:chicken", "minecraft:chicken", 1.0)
        target.addPassiveDrop("minecraft:feather", "minecraft:chicken", 1.0)
        target.addPassiveDrop("minecraft:ink_sac", "minecraft:squid", 2.0)
    }

    private fun registerHostileMobDrops(target: MutableMap<String, CatalogMobDropSource>) {
        val overworldAndNether = setOf(DIM_OVERWORLD, DIM_NETHER)
        target.addHostileDrop("minecraft:bone", listOf("minecraft:skeleton"), ToolTier.STONE to 1.0, overworldAndNether)
        target.addHostileDrop("minecraft:arrow", listOf("minecraft:skeleton"), ToolTier.STONE to 1.0, overworldAndNether)
        target.addHostileDrop(
            "minecraft:string",
            listOf("minecraft:spider", "minecraft:cave_spider"),
            ToolTier.STONE to 1.0,
        )
        target.addHostileDrop(
            "minecraft:spider_eye",
            listOf("minecraft:spider", "minecraft:cave_spider"),
            ToolTier.STONE to 0.5,
        )
        target.addHostileDrop(
            "minecraft:rotten_flesh",
            listOf("minecraft:zombie", "minecraft:husk", "minecraft:drowned"),
            ToolTier.WOOD to 1.0,
        )
        target.addHostileDrop("minecraft:gunpowder", listOf("minecraft:creeper"), ToolTier.STONE to 1.0)
        target.addHostileDrop(
            "minecraft:ender_pearl",
            listOf("minecraft:enderman"),
            ToolTier.IRON to 0.5,
            setOf(DIM_OVERWORLD, DIM_NETHER, DIM_END),
        )
        target.addHostileDrop("minecraft:blaze_rod", listOf("minecraft:blaze"), ToolTier.IRON to 0.5, setOf(DIM_NETHER))
        target.addHostileDrop("minecraft:slime_ball", listOf("minecraft:slime"), ToolTier.STONE to 1.0)
    }
}

private object KitAndAliasCatalog {
    val presetKits: Map<String, List<ItemRequirement>> = linkedMapOf(
        "starter_tools" to listOf(
            ItemRequirement("minecraft:stone_pickaxe", 1),
            ItemRequirement("minecraft:stone_axe", 1),
            ItemRequirement("minecraft:stone_shovel", 1),
            ItemRequirement("minecraft:stone_sword", 1),
            ItemRequirement("minecraft:crafting_table", 1),
            ItemRequirement("minecraft:torch", 16),
        ),
        "iron_kit" to listOf(
            ItemRequirement("minecraft:iron_helmet", 1),
            ItemRequirement("minecraft:iron_chestplate", 1),
            ItemRequirement("minecraft:iron_leggings", 1),
            ItemRequirement("minecraft:iron_boots", 1),
            ItemRequirement("minecraft:iron_pickaxe", 1),
            ItemRequirement("minecraft:iron_sword", 1),
            ItemRequirement("minecraft:shield", 1),
            ItemRequirement("minecraft:bucket", 1),
            ItemRequirement("minecraft:torch", 16),
        ),
        "diamond_kit" to listOf(
            ItemRequirement("minecraft:diamond_pickaxe", 1),
            ItemRequirement("minecraft:diamond_sword", 1),
            ItemRequirement("minecraft:diamond_helmet", 1),
            ItemRequirement("minecraft:diamond_chestplate", 1),
            ItemRequirement("minecraft:diamond_leggings", 1),
            ItemRequirement("minecraft:diamond_boots", 1),
        ),
        "nether_kit" to listOf(
            ItemRequirement("minecraft:golden_boots", 1),
            ItemRequirement("minecraft:flint_and_steel", 1),
            ItemRequirement("minecraft:iron_pickaxe", 1),
            ItemRequirement("minecraft:shield", 1),
            ItemRequirement("minecraft:cobblestone", 64),
            ItemRequirement("minecraft:torch", 16),
        ),
    )

    val itemAliases: Map<String, String> = mapOf(
        "wood_pick" to "minecraft:wooden_pickaxe",
        "wood_pickaxe" to "minecraft:wooden_pickaxe",
        "wooden_pick" to "minecraft:wooden_pickaxe",
        "stone_pick" to "minecraft:stone_pickaxe",
        "iron_pick" to "minecraft:iron_pickaxe",
        "gold_pick" to "minecraft:golden_pickaxe",
        "gold_pickaxe" to "minecraft:golden_pickaxe",
        "golden_pick" to "minecraft:golden_pickaxe",
        "diamond_pick" to "minecraft:diamond_pickaxe",
        "netherite_pick" to "minecraft:netherite_pickaxe",
        "wood_sword" to "minecraft:wooden_sword",
        "wood_axe" to "minecraft:wooden_axe",
        "wood_shovel" to "minecraft:wooden_shovel",
        "wood_hoe" to "minecraft:wooden_hoe",
        "gold_sword" to "minecraft:golden_sword",
        "gold_axe" to "minecraft:golden_axe",
        "gold_shovel" to "minecraft:golden_shovel",
        "gold_hoe" to "minecraft:golden_hoe",
        "gold_helmet" to "minecraft:golden_helmet",
        "gold_chestplate" to "minecraft:golden_chestplate",
        "gold_leggings" to "minecraft:golden_leggings",
        "gold_boots" to "minecraft:golden_boots",
        "cobble" to "minecraft:cobblestone",
        "planks" to "minecraft:oak_planks",
        "any_planks" to "minecraft:oak_planks",
        "log" to "minecraft:oak_log",
        "any_log" to "minecraft:oak_log",
        "wood" to "minecraft:oak_log",
        "wool" to "minecraft:white_wool",
        "any_wool" to "minecraft:white_wool",
        "bed" to "minecraft:white_bed",
        "table" to "minecraft:crafting_table",
        "workbench" to "minecraft:crafting_table",
        "steak" to "minecraft:cooked_beef",
        "cooked_pork" to "minecraft:cooked_porkchop",
        "iron" to "minecraft:iron_ingot",
        "gold" to "minecraft:gold_ingot",
        "copper" to "minecraft:copper_ingot",
        "torches" to "minecraft:torch",
        "sticks" to "minecraft:stick",
        "arrows" to "minecraft:arrow",
        "pearl" to "minecraft:ender_pearl",
        "pearls" to "minecraft:ender_pearl",
        "rods" to "minecraft:blaze_rod",
        "blaze_rods" to "minecraft:blaze_rod",
    )

    val pickaxeTiers: Map<String, ToolTier> = mapOf(
        "minecraft:wooden_pickaxe" to ToolTier.WOOD,
        "minecraft:golden_pickaxe" to ToolTier.WOOD,
        "minecraft:stone_pickaxe" to ToolTier.STONE,
        "minecraft:iron_pickaxe" to ToolTier.IRON,
        "minecraft:diamond_pickaxe" to ToolTier.DIAMOND,
        "minecraft:netherite_pickaxe" to ToolTier.NETHERITE,
    )

    val weaponTiers: Map<String, ToolTier> = mapOf(
        "minecraft:wooden_sword" to ToolTier.WOOD,
        "minecraft:wooden_axe" to ToolTier.WOOD,
        "minecraft:golden_sword" to ToolTier.WOOD,
        "minecraft:golden_axe" to ToolTier.WOOD,
        "minecraft:stone_sword" to ToolTier.STONE,
        "minecraft:stone_axe" to ToolTier.STONE,
        "minecraft:iron_sword" to ToolTier.IRON,
        "minecraft:iron_axe" to ToolTier.IRON,
        "minecraft:diamond_sword" to ToolTier.DIAMOND,
        "minecraft:diamond_axe" to ToolTier.DIAMOND,
        "minecraft:netherite_sword" to ToolTier.NETHERITE,
        "minecraft:netherite_axe" to ToolTier.NETHERITE,
    )

    val entityDimensions: Map<String, Set<String>> = mapOf(
        "minecraft:blaze" to setOf(DIM_NETHER),
        "minecraft:ghast" to setOf(DIM_NETHER),
        "minecraft:wither_skeleton" to setOf(DIM_NETHER),
        "minecraft:magma_cube" to setOf(DIM_NETHER),
        "minecraft:piglin" to setOf(DIM_NETHER),
        "minecraft:piglin_brute" to setOf(DIM_NETHER),
        "minecraft:hoglin" to setOf(DIM_NETHER),
        "minecraft:zombified_piglin" to setOf(DIM_NETHER),
        "minecraft:shulker" to setOf(DIM_END),
        "minecraft:ender_dragon" to setOf(DIM_END),
        "minecraft:sheep" to setOf(DIM_OVERWORLD),
        "minecraft:cow" to setOf(DIM_OVERWORLD),
        "minecraft:pig" to setOf(DIM_OVERWORLD),
        "minecraft:chicken" to setOf(DIM_OVERWORLD),
        "minecraft:squid" to setOf(DIM_OVERWORLD),
        "minecraft:creeper" to setOf(DIM_OVERWORLD),
        "minecraft:spider" to setOf(DIM_OVERWORLD),
        "minecraft:cave_spider" to setOf(DIM_OVERWORLD),
        "minecraft:slime" to setOf(DIM_OVERWORLD),
    )
}

@Suppress("TooManyFunctions")
object GoalKnowledgeCatalog {

    private val craftRecipes: Map<String, CatalogCraftRecipe> = buildMap {
        WoodAndBedRecipeCatalog.registerAll(this)
        CoreAndGearRecipeCatalog.registerAll(this)
        UtilityAndRedstoneRecipeCatalog.registerAll(this)
    }

    internal val preferredFuelOrder: List<String> = buildList {
        add("minecraft:coal")
        add("minecraft:charcoal")
        add("minecraft:coal_block")
        add("minecraft:blaze_rod")
        addAll(CatalogIngredients.OVERWORLD_WOODS.map { "minecraft:${it}_planks" })
        add("minecraft:bamboo_planks")
        addAll(CatalogIngredients.OVERWORLD_WOODS.map { "minecraft:${it}_log" })
        add("minecraft:stick")
    }

    fun resolveItemAliases(raw: String): String {
        val cleaned = raw.trim().lowercase(Locale.ENGLISH).replace('-', '_').replace(' ', '_')
        if (cleaned.isEmpty()) return ""
        val withoutNamespace = cleaned.removePrefix("minecraft:")
        return KitAndAliasCatalog.itemAliases[withoutNamespace]
            ?: if (cleaned.contains(':')) cleaned else "minecraft:$cleaned"
    }

    fun canonicalizeItemId(raw: String): String = resolveItemAliases(raw)

    fun findCraftRecipe(outputItemId: String): CatalogCraftRecipe? =
        craftRecipes[canonicalizeItemId(outputItemId)]

    fun findSmeltByOutput(outputItemId: String): CatalogSmeltRecipe? =
        SmeltAndFuelCatalog.byOutput[canonicalizeItemId(outputItemId)]

    fun findSmeltByInput(inputItemId: String): CatalogSmeltRecipe? =
        SmeltAndFuelCatalog.byInput[canonicalizeItemId(inputItemId)]

    fun findMineSource(itemId: String): CatalogMineSource? =
        WorldSourceCatalog.mineSources[canonicalizeItemId(itemId)]

    fun findMobDropSource(itemId: String): CatalogMobDropSource? =
        WorldSourceCatalog.mobDropSources[canonicalizeItemId(itemId)]

    fun isHostileEntity(entityTypeId: String): Boolean =
        canonicalizeItemId(entityTypeId) in WorldSourceCatalog.hostileEntities

    fun fuelItemsPerUnit(itemId: String): Double =
        SmeltAndFuelCatalog.fuelRates[canonicalizeItemId(itemId)] ?: 0.0

    fun presetKit(kitId: String): List<ItemRequirement>? =
        KitAndAliasCatalog.presetKits[kitId.trim().lowercase(Locale.ENGLISH).replace('-', '_')]

    fun presetKitIds(): List<String> = KitAndAliasCatalog.presetKits.keys.toList()

    fun pickaxeTierOf(itemId: String): ToolTier =
        KitAndAliasCatalog.pickaxeTiers[canonicalizeItemId(itemId)] ?: ToolTier.NONE

    fun weaponTierOf(itemId: String): ToolTier =
        KitAndAliasCatalog.weaponTiers[canonicalizeItemId(itemId)] ?: ToolTier.NONE

    fun bestPickaxeTier(inventoryCounts: Map<String, Int>): ToolTier {
        var best = ToolTier.NONE
        for ((rawId, count) in inventoryCounts) {
            if (count <= 0) continue
            val tier = pickaxeTierOf(rawId)
            if (tier.rank > best.rank) best = tier
        }
        return best
    }

    fun bestWeaponTier(inventoryCounts: Map<String, Int>): ToolTier {
        var best = ToolTier.NONE
        for ((rawId, count) in inventoryCounts) {
            if (count <= 0) continue
            val tier = weaponTierOf(rawId)
            if (tier.rank > best.rank) best = tier
        }
        return best
    }

    internal fun validDimensionsForEntity(entityTypeId: String): Set<String>? =
        KitAndAliasCatalog.entityDimensions[canonicalizeItemId(entityTypeId)]
}
