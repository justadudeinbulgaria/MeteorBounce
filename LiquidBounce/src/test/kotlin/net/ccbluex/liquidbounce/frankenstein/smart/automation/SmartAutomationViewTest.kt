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

package net.ccbluex.liquidbounce.frankenstein.smart.automation

import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartAutomationViewTest {

    private val snap = SmartSnapshot(
        master = true, allowUnsafe = false, paused = false,
        activity = Activity.MINING, danger = Danger.ELEVATED, pathing = false,
    )
    private val extras = ViewExtras(showActions = true, pauseKey = "", heldBack = listOf("Speed"))

    private fun view(
        s: SmartSnapshot = snap,
        on: (SmartFeature) -> Boolean = { it != SmartFeature.FAST_PLACE },
    ) = buildView(s, on, extras, listOf(SmartAction(7, "autoTool", "AutoTool → Diamond Pickaxe", 100, 900, 3)))

    @Test
    fun `the view lists every feature in registry order with its state`() {
        val v = view()
        assertEquals(SmartFeature.entries.map { it.id }, v.features.map { it.id })
        val byId = v.features.associateBy { it.id }
        assertEquals("ACTIVE", byId.getValue("autoTool").state)
        assertEquals("AutoTool", byId.getValue("autoTool").name)
        assertEquals("OFF", byId.getValue("fastPlace").state)
        assertFalse(byId.getValue("fastPlace").enabled)
        assertEquals("BLOCKED_UNSAFE", byId.getValue("autoFish").state)
        assertEquals("FLAG", byId.getValue("autoFish").risk)
        assertEquals("HURT", byId.getValue("smartTravel").risk)
        assertEquals("VISUAL", byId.getValue("smartVisuals").kind)
        assertEquals("ACTIVE", byId.getValue("survivalSupervisor").state)
        assertEquals("Survival Supervisor", byId.getValue("survivalSupervisor").name)
        assertEquals("SAFE", byId.getValue("survivalSupervisor").risk)
        assertEquals("ACTION", byId.getValue("survivalSupervisor").kind)
        assertEquals("Any", byId.getValue("survivalSupervisor").situations)
        assertEquals("Mining, Building, Pathing", byId.getValue("autoTool").situations)
        assertTrue(v.master)
        assertFalse(v.allowUnsafe)
        assertFalse(v.paused)
        assertTrue(v.showActions)
        assertEquals("", v.pauseKey)
        assertEquals("MINING", v.activity)
        assertEquals("ELEVATED", v.danger)
        assertEquals(listOf("Speed"), v.heldBack)
        assertEquals(SmartActionView(7, "autoTool", "AutoTool → Diamond Pickaxe", 100, 100), v.actions.single())
    }

    @Test
    fun `an action carries its latest repeat in ten second steps`() {
        fun shown(at: Long, lastAt: Long) =
            buildView(snap, { true }, extras, listOf(SmartAction(1, "autoTool", "x", at, lastAt, 2))).actions.single()
        // Never before the entry itself, also when the entry was made late in a step
        assertEquals(17_500, shown(17_500, 17_500).lastAt)
        assertEquals(17_500, shown(17_500, 19_999).lastAt)
        assertEquals(20_000, shown(17_500, 20_000).lastAt)
        assertEquals(20_000, shown(17_500, 29_999).lastAt)
        assertEquals(30_000, shown(17_500, 30_001).lastAt)
        assertEquals(17_500, shown(17_500, 30_001).at)
        // Repeats inside one step leave the view equal, so the throttled event is not sent for them
        assertEquals(shown(17_500, 21_000), shown(17_500, 28_000))
        assertEquals(20_000, shownLastAt(at = 0, lastAt = 20_000))
    }

    @Test
    fun `master off shows every feature off but keeps its switch`() {
        val v = view(snap.copy(master = false))
        assertTrue(v.features.all { it.state == "OFF" })
        assertTrue(v.features.first { it.id == "autoTool" }.enabled)
    }

    @Test
    fun `master off locks the unsafe features, on or off, and no safe one`() {
        val unsafe = setOf("autoFish", "smartTravel", "lavaWalkLink", "noFallLink")
        val off = view(snap.copy(master = false))
        assertEquals(unsafe, off.features.filter { it.locked }.map { it.id }.toSet())
        assertTrue(off.features.first { it.id == "noFallLink" }.enabled)
        // AllowUnsafe does not open the lock: with the master off nothing asks the gate
        assertEquals(unsafe, view(snap.copy(master = false, allowUnsafe = true)).features.filter { it.locked }
            .map { it.id }.toSet())
        assertTrue(view().features.none { it.locked })
    }

    @Test
    fun `pause shows on actions only`() {
        val v = view(snap.copy(paused = true))
        val byId = v.features.associateBy { it.id }
        assertTrue(v.paused)
        assertEquals("PAUSED", byId.getValue("autoTool").state)
        assertEquals("PAUSED", byId.getValue("survivalSupervisor").state)
        assertEquals("ACTIVE", byId.getValue("dangerAlerts").state)
    }

    @Test
    fun `toSummaryMap serializes automation state features and actions cleanly`() {
        val summary = view().toSummaryMap()
        assertEquals(true, summary["master"])
        assertEquals("MINING", summary["activity"])
        assertEquals("ELEVATED", summary["danger"])
        @Suppress("UNCHECKED_CAST")
        val features = summary["features"] as List<Map<String, Any?>>
        val supervisor = features.first { it["id"] == "survivalSupervisor" }
        assertEquals("Survival Supervisor", supervisor["name"])
        assertEquals("ACTIVE", supervisor["state"])
        assertEquals(false, supervisor["locked"])
    }

    @Test
    fun `an update names its unknown features`() {
        val mixed = SmartUpdate(master = true, features = mapOf("autoTool" to false, "nope" to true))
        assertEquals(listOf("nope"), mixed.unknownFeatures())
        assertTrue(SmartUpdate(features = mapOf("autoTool" to false)).unknownFeatures().isEmpty())
        assertTrue(SmartUpdate().unknownFeatures().isEmpty())
        assertEquals("Unknown smart feature: nope", mixed.rejection())
        assertEquals(null, SmartUpdate(master = false, features = mapOf("autoTool" to false)).rejection())
    }

    @Test
    fun `a feature given without a value is refused`() {
        val valueless = SmartUpdate(features = mapOf("autoTool" to null, "autoFish" to true))
        assertTrue(valueless.unknownFeatures().isEmpty())
        assertEquals(listOf("autoTool"), valueless.valuelessFeatures())
        assertEquals("Smart feature needs true or false: autoTool", valueless.rejection())
    }

    @Test
    fun `changes go out at most four times a second`() {
        val t = ChangeThrottle<String>()
        assertTrue(t.offer("a", 1_000))
        assertFalse(t.offer("a", 5_000)) // unchanged: never sent again
        assertTrue(t.offer("b", 5_000)) // changed, and 4 s after the last send
        assertFalse(t.offer("c", 5_100)) // changed, but only 100 ms after the last send
        assertTrue(t.offer("c", 5_250)) // the tick keeps offering; sent once 250 ms have passed
        assertFalse(t.offer("c", 9_000))
    }

    private fun body(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun `a body is read with real booleans only`() {
        val full = body(
            """{"master":true,"allowUnsafe":false,"showActions":true,"paused":false,
                "features":{"autoTool":false,"nope":true,"autoFish":null},"other":"ignored"}""",
        )
        assertTrue(nonBooleanFields(full).isEmpty())
        assertEquals(
            SmartUpdate(
                master = true, allowUnsafe = false, showActions = true, paused = false,
                features = mapOf("autoTool" to false, "nope" to true, "autoFish" to null),
            ),
            smartUpdateFrom(full),
        )
        assertEquals(SmartUpdate(), smartUpdateFrom(body("""{"master":null,"features":null}""")))
        assertEquals(SmartUpdate(), smartUpdateFrom(body("{}")))
    }

    @Test
    fun `a value that is not true or false is refused, not read as false`() {
        val wrong = body("""{"master":"on","paused":1,"allowUnsafe":true,"features":{"autoTool":"yes","autoFish":true}}""")
        assertEquals(listOf("master", "paused", "features.autoTool"), nonBooleanFields(wrong))
        assertNull(smartUpdateFrom(wrong))
        assertEquals(listOf("features"), nonBooleanFields(body("""{"features":[true]}""")))
        assertEquals(listOf("showActions"), nonBooleanFields(body("""{"showActions":{}}""")))
        assertNull(smartUpdateFrom(body("""{"features":"autoTool"}""")))
    }
}
