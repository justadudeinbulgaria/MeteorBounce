package net.ccbluex.liquidbounce.integration.theme.component.hud

import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.CruiseCardRows
import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Cruise card is off by default but switches itself on with Cruise, so it is seen together with
 * the default cards. Its default place must keep the hotbar, hearts, food, XP bar and armour row free on
 * every screen, small GUI-scaled ones included, and must not sit on a default card - also not on the
 * Baritone card at its tallest, which is the height [HudDefaults.BARITONE] has.
 */
class CruiseCardPlaceTest {

    private fun overlaps(a: BoundingBox2f, b: BoundingBox2f) =
        a.xMin < b.xMax && b.xMin < a.xMax && a.yMin < b.yMax && b.yMin < a.yMax

    /**
     * Vanilla's strip at the bottom: hotbar, XP bar, hearts and food, and above them the armour row (left)
     * and the air bubbles (right), 49 px with one row of hearts. The chat is the area of HudDefaultsTest.
     */
    private fun strip(w: Float, h: Float) = BoundingBox2f(w / 2 - 91, h - STRIP, w / 2 + 91, h)
    private fun chat(h: Float) = BoundingBox2f(0f, h - 130, 330f, h - 14)

    private val screens = listOf(960f to 540f, 640f to 360f, 480f to 270f, 427f to 240f)

    /** The card's default bounds with the height of its tallest content on that screen (compact on a low one) */
    private fun cruise(w: Float, h: Float, height: Float = CruiseCardRows.tallest(h)): BoundingBox2f =
        HudDefaults.CRUISE.bounds(w, h).let { BoundingBox2f(it.xMin, it.yMin, it.xMax, it.yMin + height) }

    /** The default cards and the Cruise card as auto-stack sees them, the Baritone card [baritone] px tall */
    private fun boxes(w: Float, h: Float, baritone: Float): List<HudLayout.Box> =
        HudDefaults.all.filterValues { it.enabled || it === HudDefaults.CRUISE }.map { (name, spec) ->
            val rect = when {
                spec === HudDefaults.CRUISE -> cruise(w, h)
                spec === HudDefaults.BARITONE -> spec.bounds(w, h).let {
                    BoundingBox2f(it.xMin, it.yMin, it.xMax, it.yMin + baritone)
                }
                else -> spec.bounds(w, h)
            }
            HudLayout.Box(name, spec.horizontal to spec.vertical, rect, spec.growsUp, spec.growsLeft)
        }

    @Test
    fun `the Cruise card stays inside the screen and clear of every default card`() {
        for ((w, h) in screens) {
            val cruise = cruise(w, h)
            assertTrue(
                cruise.xMin >= 0 && cruise.yMin >= 0 && cruise.xMax <= w && cruise.yMax <= h,
                "Cruise outside $w×$h: $cruise",
            )
            for ((name, spec) in HudDefaults.all.filterValues { it.enabled }) {
                assertTrue(!overlaps(cruise, spec.bounds(w, h)), "Cruise overlaps $name at $w×$h")
            }
        }
    }

    @Test
    fun `the Baritone card's default height is its tallest content`() {
        // Title, task, detail, rule-hold row, progress bar (3 px and the space below it), profile and safety
        val rows = 5 * HudCard.ROW + (3f + HudCard.ROW_GAP + 1f)
        val tallest = HudCard.PADDING + HudCard.TITLE_HEIGHT + rows - HudCard.ROW_GAP + HudCard.PADDING
        assertEquals(TALLEST_BARITONE, tallest)
        assertEquals(TALLEST_BARITONE, HudDefaults.BARITONE.height)
    }

    @Test
    fun `no default card and no Cruise card covers the hotbar, hearts, food, XP bar or armour`() {
        for ((w, h) in screens) {
            for (box in boxes(w, h, TALLEST_BARITONE)) {
                assertTrue(!overlaps(box.rect, strip(w, h)), "${box.key} covers the strip at $w×$h: ${box.rect}")
            }
        }
    }

    @Test
    fun `the Cruise card covers the chat only on the smallest screens`() {
        val covered = screens.associate { (w, h) -> "${w.toInt()}×${h.toInt()}" to overlaps(cruise(w, h), chat(h)) }
        assertEquals(
            mapOf("960×540" to false, "640×360" to false, "480×270" to true, "427×240" to true),
            covered,
        )
    }

    @Test
    fun `auto-stack leaves the default cards and the Cruise card where they are, whatever the Baritone card's height`() {
        for ((w, h) in screens) {
            // A finished task (title, one row, profile), the old default height, and the tallest
            for (baritone in listOf(45f, 51f, TALLEST_BARITONE)) {
                val boxes = boxes(w, h, baritone)
                val placed = HudLayout.resolve(boxes, w, h)
                for (box in boxes) {
                    assertEquals(box.rect, placed[box.key], "${box.key} moved at $w×$h with Baritone at $baritone")
                }
            }
        }
    }

    @Test
    fun `a screen too low for the full card gets the compact one, and no other`() {
        assertEquals(83f, CruiseCardRows.tallest(270f))
        assertEquals(61f, CruiseCardRows.tallest(240f))
        // 16:9 screens from GUI scale 6 at 1440p up to GUI scale 2 at 1080p
        for (height in 240..540) {
            val h = height.toFloat()
            val w = (h * 16 / 9).toInt().toFloat()
            assertTrue(!overlaps(cruise(w, h), strip(w, h)), "Cruise covers the strip at $w×$h")
            val fullFits = !overlaps(cruise(w, h, CruiseCardRows.TALLEST), strip(w, h))
            assertEquals(!fullFits, CruiseCardRows.compact(h), "compact at $w×$h")
        }
    }

    // That the default height is what the card really draws is pinned in CruiseCardRowsTest

    private companion object {
        const val STRIP = 49f
        const val TALLEST_BARITONE = 84f
    }
}
