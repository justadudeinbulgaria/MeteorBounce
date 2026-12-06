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
package net.ccbluex.liquidbounce.frankenstein.anubis

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAntiTrap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAntiVanish
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleAutoInvTotem
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleCoordSnapper
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleCrystalOptimizer
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleFloatingRelics
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleFriendGuard
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleHoverTotem
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleKeyThrow
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleMaceSwap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleNetheriteFinder
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModulePlayerDetection
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModulePrimeChunkFinder
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleRelicParticles
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleShieldBreaker
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleSpawnerNametags
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleSpearSwap
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleTargetEsp
import net.ccbluex.liquidbounce.frankenstein.anubis.modules.ModuleWeaponInspect
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.text.toLowerCamelCase
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AnubisCreditsAndRosterTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private val EXPECTED_CAMEL_NAMES = listOf(
            "targetEsp",
            "floatingRelics",
            "relicParticles",
            "weaponInspect",
            "shieldBreaker",
            "crystalOptimizer",
            "hoverTotem",
            "autoInvTotem",
            "keyThrow",
            "friendGuard",
            "maceSwap",
            "spearSwap",
            "antiVanish",
            "playerDetection",
            "spawnerNametags",
            "netheriteFinder",
            "primeChunkFinder",
            "coordSnapper",
            "antiTrap",
        )

        private val ANUBIS_MODULES: List<ClientModule> by lazy {
            listOf(
                ModuleTargetEsp,
                ModuleFloatingRelics,
                ModuleRelicParticles,
                ModuleWeaponInspect,
                ModuleShieldBreaker,
                ModuleCrystalOptimizer,
                ModuleHoverTotem,
                ModuleAutoInvTotem,
                ModuleKeyThrow,
                ModuleFriendGuard,
                ModuleMaceSwap,
                ModuleSpearSwap,
                ModuleAntiVanish,
                ModulePlayerDetection,
                ModuleSpawnerNametags,
                ModuleNetheriteFinder,
                ModulePrimeChunkFinder,
                ModuleCoordSnapper,
                ModuleAntiTrap,
            )
        }
    }

    @Test
    fun `all 19 Anubis modules exist, report isAnubis, and match the expected roster`() {
        assertEquals(19, ANUBIS_MODULES.size)
        ANUBIS_MODULES.forEach { module ->
            assertTrue(module is AnubisModule, "${module.name} must implement AnubisModule")
            assertTrue(module.isAnubis, "${module.name} must report isAnubis == true")
        }
        assertEquals(EXPECTED_CAMEL_NAMES, ANUBIS_MODULES.map { it.name.toLowerCamelCase() })
    }

    @Test
    fun `en_us json is valid and defines Anubis descriptions for all 19 modules, their settings, and command`() {
        val langJson = parseEnUsJson()

        for (camelName in EXPECTED_CAMEL_NAMES) {
            val descKey = "meteorbounce.module.$camelName.description"
            val description = langJson.get(descKey)?.asString
            assertNotNull(description, "Missing en_us.json key $descKey")
            assertTrue(description.isNotBlank(), "Blank description for $descKey")
            assertTrue(
                description.contains("[Anubis by 4ldenz]"),
                "Description for $descKey must contain '[Anubis by 4ldenz]', got: $description",
            )
        }

        for (module in ANUBIS_MODULES) {
            module.walkKeyPath()
            for (value in module.containedValues) {
                if (value.independentDescription || value.notAnOption) continue
                val key = checkNotNull(value.descriptionKey)
                    .replaceFirst("liquidbounce.", "meteorbounce.")
                val settingDesc = langJson.get(key)?.asString
                assertNotNull(settingDesc, "Missing setting description key $key for ${module.name}.${value.name}")
                assertTrue(settingDesc.isNotBlank(), "Blank setting description for $key")
            }
        }

        val cmdDesc = langJson.get("meteorbounce.command.anubis.description")?.asString
        assertNotNull(cmdDesc, "Missing meteorbounce.command.anubis.description in en_us.json")
        assertTrue(cmdDesc.isNotBlank(), "Blank meteorbounce.command.anubis.description in en_us.json")
    }

    @Test
    fun `fabric mod json attributes Anubis by 4ldenz and includes Mod Menu link`() {
        val raw = Files.readString(Path.of("src/main/resources/fabric.mod.json"))
        val normalized = raw.replace(Regex(":\\s*\\\$contributors"), ": []")
        val root = JsonParser.parseString(normalized).asJsonObject

        val description = root.get("description")?.asString ?: ""
        assertTrue(description.contains("Anubis"), "fabric.mod.json description must mention Anubis")
        assertTrue(description.contains("4ldenz"), "fabric.mod.json description must mention 4ldenz")

        val links = root.getAsJsonObject("custom")
            .getAsJsonObject("modmenu")
            .getAsJsonObject("links")
        assertEquals(
            "https://github.com/4ldenz/Anubis-client",
            links.get("Anubis by 4ldenz")?.asString,
            "fabric.mod.json Mod Menu links must include 'Anubis by 4ldenz'",
        )
    }

    @Test
    fun `CREDITS md documents Anubis 0_9_9 GPL-3_0 attribution and source archive`() {
        val credits = Files.readString(Path.of("CREDITS.md"))
        assertTrue(credits.contains("Anubis"), "CREDITS.md must mention Anubis")
        assertTrue(credits.contains("4ldenz"), "CREDITS.md must mention 4ldenz")
        assertTrue(credits.contains("GPL-3.0"), "CREDITS.md must mention GPL-3.0")
        assertTrue(
            credits.contains("Anubis-0.9.9-source.zip"),
            "CREDITS.md must mention Anubis-0.9.9-source.zip",
        )
    }

    private fun parseEnUsJson(): JsonObject {
        val raw = checkNotNull(javaClass.getResourceAsStream("/resources/liquidbounce/lang/en_us.json")) {
            "en_us.json must exist on classpath"
        }.bufferedReader().use { it.readText() }
        return JsonParser.parseString(raw).asJsonObject
    }
}
