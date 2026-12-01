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
package net.ccbluex.liquidbounce.integration.theme.component.hud

import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** Look shared by every native card; see `ModuleHud.NativeCards`. */
data class HudCardStyle(
    val background: Color4b,
    val accent: Color4b,
    val radius: Float,
    val showTitles: Boolean,
)

/**
 * Lays out one native HUD card: a title row, label/value rows, bars and sparklines. Content is
 * recorded first, so the card's height is known before its background is drawn; [draw] then
 * paints everything at the card's final position. Every colour is multiplied by the card's
 * opacity, so a fading card fades as a whole, and text is cut to the card's width.
 */
class HudCard(
    private val font: Font,
    private val style: HudCardStyle,
    private val opacity: Float,
    val width: Float,
) {

    private sealed interface Op
    private class TextOp(val text: String, val x: Float, val y: Float, val color: Int) : Op
    private class FillOp(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: Int) : Op

    private val ops = ArrayList<Op>(16)
    private var cursor = PADDING

    /** Replaces the outline colour, e.g. for an alert */
    var outline: Color4b? = null

    val innerWidth: Float get() = width - 2 * PADDING

    /** Height the card needs for what was added so far */
    val measuredHeight: Float get() = cursor - ROW_GAP + PADDING

    /** Title row with an accent dot; [status] sits on the right. Hidden when titles are off. */
    fun title(text: String, status: String? = null, statusColor: Int = MUTED): HudCard {
        if (!style.showTitles) return this
        ops += FillOp(PADDING, cursor + 2.5f, PADDING + 3f, cursor + 5.5f, style.accent.argb or OPAQUE)
        val statusWidth = status?.let { font.width(it) + 4 } ?: 0
        ops += TextOp(fit(text, innerWidth - 6f - statusWidth), PADDING + 6f, cursor, TITLE)
        status?.let { ops += TextOp(it, width - PADDING - font.width(it), cursor, statusColor) }
        // Thin divider between the title and the rows
        ops += FillOp(PADDING, cursor + TITLE_HEIGHT - 3f, width - PADDING, cursor + TITLE_HEIGHT - 2f, DIVIDER)
        cursor += TITLE_HEIGHT
        return this
    }

    /** Label on the left, value right-aligned */
    fun row(label: String, value: String, valueColor: Int = VALUE): HudCard {
        val valueText = fit(value, innerWidth)
        val valueWidth = font.width(valueText)
        ops += TextOp(fit(label, innerWidth - valueWidth - 4f), PADDING, cursor, MUTED)
        ops += TextOp(valueText, width - PADDING - valueWidth, cursor, valueColor)
        cursor += ROW
        return this
    }

    /** A short coloured tag followed by text, e.g. an engine badge and a module name */
    fun tagged(tag: String, tagColor: Int, text: String, color: Int = VALUE): HudCard {
        val tagWidth = font.width(tag) + 4
        ops += TextOp(tag, PADDING, cursor, tagColor)
        ops += TextOp(fit(text, innerWidth - tagWidth), PADDING + tagWidth, cursor, color)
        cursor += ROW
        return this
    }

    /** Width [text] needs, for cards that size themselves to their content */
    fun widthOf(text: String): Int = font.width(text)

    fun text(line: String, color: Int = VALUE): HudCard {
        ops += TextOp(fit(line, innerWidth), PADDING, cursor, color)
        cursor += ROW
        return this
    }

    /** Horizontal bar filled to [fraction] */
    fun bar(fraction: Float, color: Int, height: Float = 3f): HudCard {
        val top = cursor
        ops += FillOp(PADDING, top, width - PADDING, top + height, TRACK)
        val filled = innerWidth * fraction.coerceIn(0f, 1f)
        if (filled >= 0.5f) {
            ops += FillOp(PADDING, top, PADDING + filled, top + height, color)
        }
        cursor += height + ROW_GAP + 1f
        return this
    }

    /**
     * Columns for [count] samples between [min] and [max]: a soft area with a 1 px top line, two
     * fills per sample instead of one per pixel.
     */
    fun sparkline(
        count: Int,
        sample: (Int) -> Float,
        min: Float,
        max: Float,
        colorOf: (Float) -> Int,
        height: Float = 14f,
    ): HudCard {
        val top = cursor
        val bottom = top + height
        ops += FillOp(PADDING, top, width - PADDING, bottom, TRACK)
        if (count > 0) {
            val range = (max - min).coerceAtLeast(0.0001f)
            val column = innerWidth / count
            for (i in 0 until count) {
                val value = sample(i)
                val level = ((value - min) / range).coerceIn(0f, 1f)
                val x1 = PADDING + i * column
                val x2 = x1 + column
                val y = bottom - level * (height - 1f) - 1f
                val color = colorOf(value)
                ops += FillOp(x1, y, x2, bottom, (color and 0x00FFFFFF) or AREA_ALPHA)
                ops += FillOp(x1, y, x2, y + 1f, color)
            }
        }
        cursor += height + ROW_GAP + 1f
        return this
    }

    fun gap(height: Float): HudCard {
        cursor += height
        return this
    }

    fun draw(ctx: GuiGraphicsExtractor, x: Float, y: Float) {
        val height = measuredHeight
        // Soft drop shadow, so cards stay readable over bright terrain; a see-through background
        // gets a see-through shadow
        val shadowStrength = opacity * style.background.a / 255f
        for ((offset, alpha) in SHADOW_LAYERS) {
            ctx.drawRoundedRect(
                x + offset, y + offset * 1.5f, x + width + offset, y + height + offset * 1.5f,
                radius = style.radius + offset,
                fillColor = Color4b(0, 0, 0, (alpha * shadowStrength).toInt()),
                outlineColor = null,
            )
        }
        ctx.drawRoundedRect(
            x, y, x + width, y + height,
            radius = style.radius,
            fillColor = style.background.fade(opacity),
            outlineColor = (outline ?: style.accent).fade(opacity),
            outlineWidth = 1f,
        )
        for (op in ops) {
            when (op) {
                is FillOp -> ctx.fill(
                    (x + op.x1).toInt(), (y + op.y1).toInt(), (x + op.x2).toInt(), (y + op.y2).toInt(),
                    fade(op.color),
                )
                is TextOp -> {
                    val color = fade(op.color)
                    // Text with almost no alpha is drawn opaque by the font renderer
                    if (color ushr 24 >= MIN_TEXT_ALPHA) {
                        ctx.text(font, op.text, (x + op.x).toInt(), (y + op.y).toInt(), color)
                    }
                }
            }
        }
    }

    private fun fade(argb: Int): Int {
        val alpha = ((argb ushr 24) * opacity).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (argb and 0x00FFFFFF)
    }

    private fun fit(text: String, maxWidth: Float): String {
        val limit = maxWidth.toInt()
        if (limit <= 0) return ""
        if (font.width(text) <= limit) return text
        return font.plainSubstrByWidth(text, (limit - font.width(ELLIPSIS)).coerceAtLeast(0)) + ELLIPSIS
    }

    companion object {
        const val PADDING = 6f
        const val ROW = 11f
        const val ROW_GAP = 2f
        /** Title text, divider and the space below it */
        const val TITLE_HEIGHT = 13f

        const val TITLE = 0xFFF8F4FF.toInt()
        const val VALUE = 0xFFEFE6FF.toInt()
        const val MUTED = 0xFFB8A6D4.toInt()
        const val GOOD = 0xFF4ADE80.toInt()
        const val WARN = 0xFFFBBF24.toInt()
        const val BAD = 0xFFF87171.toInt()
        const val INFO = 0xFFC084FC.toInt()

        private const val TRACK = 0x40A855F7
        private const val DIVIDER = 0x36A855F7

        /** Offset and alpha of the shadow layers under a card */
        private val SHADOW_LAYERS = arrayOf(2f to 40, 1f to 55)
        private const val AREA_ALPHA = 0x40000000
        private const val OPAQUE = 0xFF000000.toInt()
        private const val MIN_TEXT_ALPHA = 4
        private const val ELLIPSIS = "…"

        /** Good / warning / bad colour for a value where higher is better */
        fun levelColor(value: Double, good: Double, warn: Double): Int = when {
            value >= good -> GOOD
            value >= warn -> WARN
            else -> BAD
        }

        /** Good / warning / bad colour for a value where lower is better */
        fun loadColor(value: Double, warnAbove: Double, badAbove: Double): Int = when {
            value > badAbove -> BAD
            value > warnAbove -> WARN
            else -> GOOD
        }
    }
}
