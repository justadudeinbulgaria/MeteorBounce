package net.ccbluex.liquidbounce.integration.theme.component.hud

import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HudColumnsTest {

    private fun overlaps(a: BoundingBox2f, b: BoundingBox2f) =
        a.xMin < b.xMax && b.xMin < a.xMax && a.yMin < b.yMax && b.yMin < a.yMax

    /** Cards of the given sizes, all wanting the same corner */
    private fun boxes(vararg sizes: Pair<Float, Float>) = sizes.mapIndexed { i, (w, h) ->
        HudLayout.Box("card$i", "tl", BoundingBox2f(4f, 4f, 4f + w, 4f + h), growsUp = false)
    }

    private fun assertPacked(boxes: List<HudLayout.Box>, placed: Map<Any, BoundingBox2f>, w: Float, h: Float, gap: Float) {
        assertEquals(boxes.map { it.key }.toSet(), placed.keys)
        for (box in boxes) {
            val rect = placed.getValue(box.key)
            assertEquals(box.rect.width, rect.width, "${box.key} keeps its width")
            assertEquals(box.rect.height, rect.height, "${box.key} keeps its height")
            assertTrue(rect.xMin >= 0 && rect.yMin >= 0 && rect.xMax <= w && rect.yMax <= h, "${box.key} outside: $rect")
        }
        val rects = placed.values.toList()
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                // Not even closer than the gap
                val grown = rects[i].let { BoundingBox2f(it.xMin - gap, it.yMin - gap, it.xMax + gap, it.yMax + gap) }
                assertTrue(!overlaps(grown, rects[j]), "${rects[i]} and ${rects[j]} are closer than $gap")
            }
        }
    }

    @Test
    fun `cards that only fit in one combination are sorted into full columns`() {
        // Two columns of 100 px, 200 px high. By size the first column would take 120 + 70 and leave 10 px,
        // and then 110 + 50 + 40 has no room: only 120 + 40 + 36 and 110 + 50 + 34 uses the screen
        val boxes = boxes(100f to 120f, 100f to 110f, 100f to 70f, 100f to 50f, 100f to 40f)
        assertNull(HudColumns.pack(boxes, 202f, 200f, 2f))
        val fitting = boxes(100f to 120f, 100f to 110f, 100f to 50f, 100f to 40f, 100f to 36f, 100f to 34f)
        val placed = assertNotNull(HudColumns.pack(fitting, 202f, 200f, 2f))
        assertPacked(fitting, placed, 202f, 200f, 2f)
    }

    @Test
    fun `a narrow card shares the column of a wide one, and columns go from the left, widest first`() {
        val boxes = boxes(60f to 90f, 150f to 100f, 100f to 190f)
        val placed = assertNotNull(HudColumns.pack(boxes, 252f, 200f, 2f))
        assertEquals(BoundingBox2f(0f, 0f, 150f, 100f), placed["card1"])
        assertEquals(BoundingBox2f(152f, 0f, 252f, 190f), placed["card2"])
        assertEquals(BoundingBox2f(0f, 102f, 60f, 192f), placed["card0"])
    }

    @Test
    fun `no place is given when the cards cannot fit`() {
        assertNull(HudColumns.pack(boxes(100f to 150f, 100f to 150f, 100f to 150f), 250f, 200f, 2f))
        assertNull(HudColumns.pack(boxes(300f to 50f), 250f, 200f, 2f))
        assertNull(HudColumns.pack(emptyList(), 250f, 200f, 2f))
    }

    @Test
    fun `a hopeless search ends`() {
        // Forty cards for a screen that holds twelve: the search stops at its step limit
        val boxes = boxes(*Array(40) { (90f + it % 7) to (55f + it % 11) })
        assertNull(HudColumns.pack(boxes, 300f, 240f, 2f))
    }

    @Test
    fun `auto-stack uses the columns when stacking and the largest-first fallback leave overlaps`() {
        val boxes = boxes(100f to 120f, 100f to 110f, 100f to 50f, 100f to 40f, 100f to 36f, 100f to 34f)
        val placed = HudLayout.resolve(boxes, 202f, 200f, 2f)
        assertEquals(HudColumns.pack(boxes, 202f, 200f, 2f), placed)
        assertPacked(boxes, placed, 202f, 200f, 2f)
    }
}
