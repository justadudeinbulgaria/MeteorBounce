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

package net.ccbluex.liquidbounce.config.types.list

import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.clicking.ClickTechnique
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChoiceListValueLegacyTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private fun technique() = ChoiceListValue(
        "Technique",
        defaultValue = ClickTechnique.CONSTANT,
        choices = ClickTechnique.entries.toSet()
    ).apply {
        legacyChoices = mapOf("Stabilized" to "Human", "Spamming" to "Constant")
    }

    @Test
    fun `a renamed option loads as its replacement`() {
        val value = technique()
        value.deserializeFrom(Gson(), JsonPrimitive("Stabilized"))
        assertEquals(ClickTechnique.HUMAN, value.get())
    }

    @Test
    fun `current option names load unchanged`() {
        val value = technique()
        value.deserializeFrom(Gson(), JsonPrimitive("Human"))
        assertEquals(ClickTechnique.HUMAN, value.get())
    }

    @Test
    fun `unknown names still fail so the config system can report them`() {
        assertFailsWith<IllegalArgumentException> {
            technique().deserializeFrom(Gson(), JsonPrimitive("Teleport"))
        }
    }
}
