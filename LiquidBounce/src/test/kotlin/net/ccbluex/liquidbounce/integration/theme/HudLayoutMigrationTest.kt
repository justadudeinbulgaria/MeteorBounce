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
package net.ccbluex.liquidbounce.integration.theme

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class HudLayoutMigrationTest {

    @Test
    fun `migrates untouched legacy KeyBinds, Effects, Notifications, and Scoreboard entries to non-overlapping positions`() {
        val root = componentsJson(
            componentEntry("KeyBinds", true, "Left", 10, "Top", 236),
            componentEntry("Effects", true, "Right", 15, "Bottom", 15),
            componentEntry("Notifications", true, "Right", 15, "Bottom", 5),
            componentEntry("Scoreboard", true, "Left", 15, "CenterTranslated", 0),
        )

        assertTrue(migrateLegacyHudComponentJson(root))

        val components = indexComponents(root)
        val keybinds = components.getValue("KeyBinds")
        assertFalse(keybinds.getValue("Enabled").asBoolean)

        val kbAlign = indexAlignment(keybinds)
        assertEquals("Right", kbAlign.getValue("Horizontal").asString)
        assertEquals(15, kbAlign.getValue("HorizontalOffset").asInt)
        assertEquals("Bottom", kbAlign.getValue("Vertical").asString)
        assertEquals(260, kbAlign.getValue("VerticalOffset").asInt)

        assertEquals(164, indexAlignment(components.getValue("Effects")).getValue("VerticalOffset").asInt)
        assertEquals(12, indexAlignment(components.getValue("Notifications")).getValue("VerticalOffset").asInt)

        val sbAlign = indexAlignment(components.getValue("Scoreboard"))
        assertEquals("Right", sbAlign.getValue("Horizontal").asString)
        assertEquals(15, sbAlign.getValue("HorizontalOffset").asInt)
        assertEquals("CenterTranslated", sbAlign.getValue("Vertical").asString)
        assertEquals(-40, sbAlign.getValue("VerticalOffset").asInt)
    }

    @Test
    fun `preserves customized user HUD layouts untouched`() {
        val root = componentsJson(
            componentEntry("KeyBinds", true, "Left", 22, "Top", 236),
            componentEntry("Effects", true, "Right", 15, "Bottom", 80),
            componentEntry("Scoreboard", true, "Left", 30, "CenterTranslated", 0),
        )

        val snapshot = root.toString()
        assertFalse(migrateLegacyHudComponentJson(root))
        assertEquals(snapshot, root.toString())
    }

    @Test
    fun `handles missing or malformed Alignment and Enabled blocks without throwing`() {
        val malformed = JsonParser.parseString(
            """
            {
              "name": "Components",
              "value": [
                {"name": "KeyBinds", "value": [{"name": "Enabled", "value": true}]},
                {"name": "Effects", "value": "not-an-array"},
                {"name": "Notifications"}
              ]
            }
            """.trimIndent()
        ).asJsonObject

        assertFalse(migrateLegacyHudComponentJson(malformed))
    }

    @Test
    fun `ignores non-numeric primitives and fractional offsets without throwing or corrupting custom positions`() {
        val tricky = JsonParser.parseString(
            """
            {
              "name": "Components",
              "value": [
                {
                  "name": "KeyBinds",
                  "value": [
                    {"name": "Enabled", "value": "true"},
                    {"name": "Alignment", "value": [
                      {"name": "Horizontal", "value": "Left"},
                      {"name": "HorizontalOffset", "value": "10px"},
                      {"name": "Vertical", "value": "Top"},
                      {"name": "VerticalOffset", "value": true}
                    ]}
                  ]
                },
                {
                  "name": "Effects",
                  "value": [
                    {"name": "Enabled", "value": true},
                    {"name": "Alignment", "value": [
                      {"name": "Horizontal", "value": "Right"},
                      {"name": "HorizontalOffset", "value": 15.5},
                      {"name": "Vertical", "value": "Bottom"},
                      {"name": "VerticalOffset", "value": 15}
                    ]}
                  ]
                }
              ]
            }
            """.trimIndent()
        ).asJsonObject

        val snapshot = tricky.toString()
        assertFalse(migrateLegacyHudComponentJson(tricky))
        assertEquals(snapshot, tricky.toString())
    }

    private fun componentEntry(
        name: String,
        enabled: Boolean,
        h: String,
        ho: Int,
        v: String,
        vo: Int,
    ): String = """
        {
          "name": "$name",
          "value": [
            {"name": "Enabled", "value": $enabled},
            {"name": "Alignment", "value": [
              {"name": "Horizontal", "value": "$h"},
              {"name": "HorizontalOffset", "value": $ho},
              {"name": "Vertical", "value": "$v"},
              {"name": "VerticalOffset", "value": $vo}
            ]}
          ]
        }
    """.trimIndent()

    private fun componentsJson(vararg entries: String): JsonObject =
        JsonParser.parseString("""{"name": "Components", "value": [${entries.joinToString(",")}]}""").asJsonObject

    private fun indexComponents(root: JsonObject): Map<String, Map<String, JsonElement>> =
        root.getAsJsonArray("value").associate {
            val obj = it.asJsonObject
            obj["name"].asString to obj.getAsJsonArray("value").associate { entry ->
                val e = entry.asJsonObject
                e["name"].asString to e["value"]
            }
        }

    private fun indexAlignment(component: Map<String, JsonElement>): Map<String, JsonElement> =
        component.getValue("Alignment").asJsonArray.associate {
            it.asJsonObject["name"].asString to it.asJsonObject["value"]
        }
}
