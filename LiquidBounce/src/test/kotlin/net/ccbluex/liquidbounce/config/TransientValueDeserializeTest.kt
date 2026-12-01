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

package net.ccbluex.liquidbounce.config

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Values that are not saved to the config file (such as the Baritone module's mirrors of Baritone's
 * own settings) must still be changeable through the ClickGUI, which writes settings with the same
 * JSON the config file uses.
 */
class TransientValueDeserializeTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private fun group() = ValueGroup("Test").apply {
        boolean("Saved", false)
        boolean("Mirror", false).notPersistent()
    }

    private val json = """{"name":"Test","value":[{"name":"Saved","value":true},{"name":"Mirror","value":true}]}"""

    @Test
    fun `loading the config file leaves values that are not saved alone`() {
        val group = group()
        ValueGroupDeserializer.deserializeValueGroup(group, JsonParser.parseString(json), includeTransient = false)
        assertEquals(true, group.inner.first { it.name == "Saved" }.inner)
        assertEquals(false, group.inner.first { it.name == "Mirror" }.inner)
    }

    @Test
    fun `settings from the user interface apply to values that are not saved`() {
        val group = group()
        ValueGroupDeserializer.deserializeValueGroup(group, JsonParser.parseString(json), includeTransient = true)
        assertEquals(true, group.inner.first { it.name == "Saved" }.inner)
        assertEquals(true, group.inner.first { it.name == "Mirror" }.inner)
    }
}
