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
package net.ccbluex.liquidbounce.frankenstein.enchant

import net.ccbluex.liquidbounce.additions.drawBorder
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleEnchantPredictor
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.world.item.ItemStack
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Clamped screen-space rectangle for the Enchanting Table telemetry side panel.
 */
data class PanelRect @JvmOverloads constructor(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val placedOnLeft: Boolean = false,
)

/**
 * Cosmic Console obsidian-violet side panel renderer and tooltip builder for [EnchantmentScreen].
 *
 * Strictly renders and enhances tooltips only while `mc.gui.screen()` is an [EnchantmentScreen]
 * and [ModuleEnchantPredictor.running] is true.
 */
object EnchantScreenOverlay {

    internal const val BG_OBSIDIAN = 0xEE0B0614.toInt()
    internal const val SURFACE_CARD = 0xE6130C21.toInt()
    internal const val BORDER_VIOLET = 0x888641D9.toInt()
    internal const val BORDER_SUBTLE = 0x448641D9.toInt()
    internal const val ACCENT_VIOLET = 0xFF8641D9.toInt()
    internal const val ACCENT_LAVENDER = 0xFFC084FC.toInt()
    internal const val ACCENT_EMERALD = 0xFF34D399.toInt()
    internal const val ACCENT_AMBER = 0xFFFBBF24.toInt()
    internal const val ACCENT_RED = 0xFFF87171.toInt()
    internal const val TEXT_PRIMARY = 0xFFF3EEFF.toInt()
    internal const val TEXT_MUTED = 0xFFA79BBC.toInt()
    internal const val TEXT_SOFT_SLATE = 0xFF94A3B8.toInt()
    internal const val BAR_TRACK = 0xFF1F1633.toInt()

    internal const val RGB_LAVENDER = 0xC084FC
    internal const val RGB_EMERALD = 0x34D399
    internal const val RGB_AMBER = 0xFBBF24
    internal const val RGB_RED = 0xF87171
    internal const val RGB_MUTED = 0xA79BBC
    internal const val RGB_SOFT_SLATE = 0x94A3B8

    private const val PANEL_MARGIN = 6
    private const val PANEL_GAP = 8
    private const val DEFAULT_PANEL_WIDTH = 176
    private const val MIN_PANEL_WIDTH = 128
    private const val MAX_TOOLTIP_ENCHANTS = 8
    private const val MAX_HOVER_ENCHANTS = 6

    private val ROMAN_NUMERALS = arrayOf("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

    @JvmStatic
    fun formatRoman(level: Int): String = when {
        level <= 0 -> ""
        level < ROMAN_NUMERALS.size -> ROMAN_NUMERALS[level]
        else -> level.toString()
    }

    @JvmStatic
    fun formatPercent(prob: Double): String {
        val pct = prob.coerceIn(0.0, 1.0) * 100.0
        return when {
            pct >= 99.95 -> "100%"
            pct <= 0.04 -> "0%"
            else -> String.format(Locale.US, "%.1f%%", pct)
        }
    }

    @JvmStatic
    fun buildSlotTooltipAdditions(state: EnchantPredictorState, slotIndex: Int): List<Component> {
        val slot = state.slotPredictions.firstOrNull { it.slotIndex == slotIndex }
        if (slot == null || slot.enchantProbabilities.isEmpty()) {
            return EnchantOverlayFormat.buildEmptySlotNotice(state)
        }

        val lines = ArrayList<Component>(slot.enchantProbabilities.size + 3)
        lines.add(Component.empty())
        lines.add(EnchantOverlayFormat.buildSlotTooltipHeader(state, slot))

        val sorted = slot.enchantProbabilities.sortedByDescending { it.probability }
        val limit = sorted.size.coerceAtMost(MAX_TOOLTIP_ENCHANTS)
        for (i in 0 until limit) {
            val entry = sorted[i]
            val line = "  \u2022 ${EnchantOverlayFormat.formatEnchantLabel(entry.enchant)}  ${formatPercent(entry.probability)}"
            lines.add(Component.literal(line).withColor(EnchantOverlayFormat.probabilityColorRgb(entry.probability)))
        }

        if (slot.exactComboCount > 1 && state.lockedXpSeed == null) {
            lines.add(Component.literal("  (${slot.exactComboCount} possible outcomes)").withColor(RGB_MUTED))
        }
        return lines
    }

    @JvmStatic
    fun buildInventoryHoverTooltipAdditions(
        probs: List<EnchantProbability>,
        bookshelfCount: Int,
        survivingSeeds: Int,
    ): List<Component> {
        if (probs.isEmpty()) return emptyList()

        val lines = ArrayList<Component>(probs.size + 2)
        lines.add(Component.empty())
        val seedTag = if (survivingSeeds == 1) "Exact" else "${EnchantOverlayFormat.formatGroupedInt(survivingSeeds)} seeds"
        val header = "\u2726 Table Preview (Slot 3 \u00B7 $bookshelfCount/15 \u00B7 $seedTag)"
        lines.add(Component.literal(header).withStyle(Style.EMPTY.withColor(RGB_LAVENDER).withBold(true)))

        val sorted = probs.sortedByDescending { it.probability }
        val limit = sorted.size.coerceAtMost(MAX_HOVER_ENCHANTS)
        for (i in 0 until limit) {
            val entry = sorted[i]
            val line = "  \u2022 ${EnchantOverlayFormat.formatEnchantLabel(entry.enchant)}  ${formatPercent(entry.probability)}"
            lines.add(Component.literal(line).withColor(EnchantOverlayFormat.probabilityColorRgb(entry.probability)))
        }
        return lines
    }

    @JvmStatic
    fun computePanelBounds(
        screenWidth: Int,
        screenHeight: Int,
        guiLeft: Int,
        guiTop: Int,
        imageWidth: Int,
        imageHeight: Int,
        contentHeight: Int,
    ): PanelRect {
        val safeW = screenWidth.coerceAtLeast(1)
        val safeH = screenHeight.coerceAtLeast(1)
        val usableW = (safeW - PANEL_MARGIN * 2).coerceAtLeast(1)
        val usableH = (safeH - PANEL_MARGIN * 2).coerceAtLeast(1)

        val rightEdgeStart = guiLeft + imageWidth + PANEL_GAP
        val rightSpace = safeW - rightEdgeStart - PANEL_MARGIN
        val leftSpace = guiLeft - PANEL_GAP - PANEL_MARGIN

        val placeLeft = rightSpace < DEFAULT_PANEL_WIDTH && leftSpace > rightSpace
        val rawWidth = if (placeLeft) {
            leftSpace.coerceIn(MIN_PANEL_WIDTH, DEFAULT_PANEL_WIDTH)
        } else {
            rightSpace.coerceIn(MIN_PANEL_WIDTH, DEFAULT_PANEL_WIDTH)
        }
        val width = rawWidth.coerceAtMost(usableW)

        val desiredX = if (placeLeft) guiLeft - PANEL_GAP - width else rightEdgeStart
        val maxX = (safeW - PANEL_MARGIN - width).coerceAtLeast(0)
        val minX = PANEL_MARGIN.coerceAtMost(maxX)
        val x = desiredX.coerceIn(minX, maxX)

        val desiredHeight = contentHeight.coerceAtLeast(imageHeight.coerceAtMost(usableH))
        val height = desiredHeight.coerceIn(1, usableH)
        val maxY = (safeH - PANEL_MARGIN - height).coerceAtLeast(0)
        val minY = PANEL_MARGIN.coerceAtMost(maxY)
        val y = guiTop.coerceIn(minY, maxY)

        return PanelRect(x = x, y = y, width = width, height = height, placedOnLeft = placeLeft)
    }

    @JvmStatic
    fun enhanceSlotTooltip(original: List<Component>, slotIndex: Int): List<Component> {
        if (!ModuleEnchantPredictor.running || mc.gui.screen() !is EnchantmentScreen || !ModuleEnchantPredictor.enhanceSlotTooltips) {
            return original
        }
        val additions = buildSlotTooltipAdditions(EnchantPredictorSession.state, slotIndex)
        if (additions.isEmpty()) return original

        val merged = ArrayList<Component>(original.size + additions.size)
        merged.addAll(original)
        merged.addAll(additions)
        return merged
    }

    @JvmStatic
    fun buildInventoryHoverPreview(level: ClientLevel, stack: ItemStack): List<Component> {
        if (!ModuleEnchantPredictor.running || mc.gui.screen() !is EnchantmentScreen || !ModuleEnchantPredictor.inTableInventoryHover) {
            return emptyList()
        }
        if (stack.isEmpty || !stack.isEnchantable) return emptyList()

        val probs = EnchantPredictorSession.previewInventoryStack(level, stack) ?: return emptyList()
        if (probs.isEmpty()) return emptyList()

        val state = EnchantPredictorSession.state
        return buildInventoryHoverTooltipAdditions(
            probs = probs,
            bookshelfCount = state.bookshelfCount,
            survivingSeeds = state.survivingSeedCount,
        )
    }

    @JvmStatic
    fun renderSidePanel(
        graphics: GuiGraphicsExtractor,
        font: Font,
        screenWidth: Int,
        screenHeight: Int,
        tableRect: PanelRect,
    ) {
        if (!ModuleEnchantPredictor.running || mc.gui.screen() !is EnchantmentScreen || !ModuleEnchantPredictor.showSidePanel) {
            return
        }

        val state = EnchantPredictorSession.state
        val contentHeight = EnchantOverlayFormat.measureContentHeight(state)
        val rect = computePanelBounds(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            guiLeft = tableRect.x,
            guiTop = tableRect.y,
            imageWidth = tableRect.width,
            imageHeight = tableRect.height,
            contentHeight = contentHeight,
        )
        EnchantPanelPainter.paint(graphics, font, rect, state)
    }

    internal fun measurePanelHeight(state: EnchantPredictorState): Int =
        EnchantOverlayFormat.measureContentHeight(state)

    internal fun canEnableScissor(rect: PanelRect): Boolean =
        rect.width > 2 && rect.height > 4
}

private object EnchantOverlayFormat {

    const val PAD = 7
    const val LINE_H = 10
    const val SECTION_GAP = 5
    const val CARD_PAD = 4
    const val HEADER_HEIGHT = (LINE_H + 2) + (LINE_H + 2) + LINE_H + 3 + SECTION_GAP
    const val MAX_PANEL_SLOT_ENCHANTS = 3
    const val MAX_LOOKAHEAD_HITS = 3

    private const val CERTAIN_THRESHOLD = 0.9995
    private const val MID_THRESHOLD = 0.50

    fun formatEnchantLabel(enchant: PredictedEnchant): String {
        val roman = EnchantScreenOverlay.formatRoman(enchant.level)
        if (roman.isEmpty() || enchant.displayName.endsWith(" $roman")) return enchant.displayName
        return "${enchant.displayName} $roman"
    }

    fun probabilityColorRgb(probability: Double): Int = when {
        probability >= CERTAIN_THRESHOLD -> EnchantScreenOverlay.RGB_EMERALD
        probability >= MID_THRESHOLD -> EnchantScreenOverlay.RGB_LAVENDER
        else -> EnchantScreenOverlay.RGB_SOFT_SLATE
    }

    fun formatGroupedInt(value: Int): String = String.format(Locale.US, "%,d", value)

    fun buildEmptySlotNotice(state: EnchantPredictorState): List<Component> = when {
        state.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE -> listOf(
            Component.empty(),
            Component.literal("\u2726 Enchant Predictor: Custom plugin override").withColor(EnchantScreenOverlay.RGB_RED),
        )
        state.isWorking -> listOf(
            Component.empty(),
            Component.literal("\u2726 ${state.activityLabel}").withColor(EnchantScreenOverlay.RGB_LAVENDER),
        )
        else -> emptyList()
    }

    fun buildSlotTooltipHeader(state: EnchantPredictorState, slot: SlotPrediction): Component {
        val badgeColor = when {
            state.lockedXpSeed != null || slot.exactComboCount == 1 -> EnchantScreenOverlay.RGB_EMERALD
            state.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE -> EnchantScreenOverlay.RGB_RED
            else -> EnchantScreenOverlay.RGB_AMBER
        }
        val badgeText = when {
            state.lockedXpSeed != null || slot.exactComboCount == 1 -> " \u00B7 Exact"
            state.survivingSeedCount > 1 -> " \u00B7 ${formatGroupedInt(state.survivingSeedCount)} seeds"
            else -> " \u00B7 ${state.serverMode.label}"
        }
        return Component.literal("\u2726 Predicted Enchants")
            .withStyle(Style.EMPTY.withColor(EnchantScreenOverlay.RGB_LAVENDER).withBold(true))
            .append(Component.literal(badgeText).withStyle(Style.EMPTY.withColor(badgeColor).withBold(false)))
    }

    fun measureSeedCardHeight(state: EnchantPredictorState): Int {
        var rows = 3
        if (state.lockedXpSeed != null) rows++
        if (state.serverMode == ServerEnchantMode.VANILLA_48BIT_SYNC && state.locked48BitSeed != null) rows += 2
        return CARD_PAD * 2 + rows * LINE_H + 5
    }

    fun measureSlotCardHeight(state: EnchantPredictorState): Int {
        if (state.slotPredictions.isEmpty()) return CARD_PAD * 2 + LINE_H
        var height = CARD_PAD * 2
        for (i in state.slotPredictions.indices) {
            val slot = state.slotPredictions[i]
            val visible = slot.enchantProbabilities.size.coerceAtMost(MAX_PANEL_SLOT_ENCHANTS)
            val extra = if (slot.enchantProbabilities.size > MAX_PANEL_SLOT_ENCHANTS) 1 else 0
            height += (1 + visible + extra) * LINE_H
            if (i < state.slotPredictions.lastIndex) height += 3
        }
        return height
    }

    fun measureContentHeight(state: EnchantPredictorState): Int {
        var h = 2 + PAD + HEADER_HEIGHT + measureSeedCardHeight(state) + SECTION_GAP + measureSlotCardHeight(state) + PAD
        if (state.serverMode == ServerEnchantMode.VANILLA_48BIT_SYNC && state.lookaheadHits.isNotEmpty()) {
            val lookaheadRows = 1 + state.lookaheadHits.size.coerceAtMost(MAX_LOOKAHEAD_HITS)
            h += SECTION_GAP + CARD_PAD * 2 + lookaheadRows * LINE_H
        }
        return h
    }

    fun modeAccentArgb(mode: ServerEnchantMode): Int = when (mode) {
        ServerEnchantMode.EXACT_SEED, ServerEnchantMode.VANILLA_48BIT_SYNC -> EnchantScreenOverlay.ACCENT_EMERALD
        ServerEnchantMode.PROBABILITIES, ServerEnchantMode.PAPER_SHARED_RNG -> EnchantScreenOverlay.ACCENT_AMBER
        ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE -> EnchantScreenOverlay.ACCENT_RED
        ServerEnchantMode.CALIBRATING -> EnchantScreenOverlay.ACCENT_LAVENDER
    }

    fun fitText(font: Font, text: String, maxWidth: Int): String {
        if (maxWidth <= 0) return ""
        if (font.width(text) <= maxWidth) return text
        val ellipsis = "\u2026"
        return font.plainSubstrByWidth(text, (maxWidth - font.width(ellipsis)).coerceAtLeast(0)) + ellipsis
    }
}

private class PanelPaintContext(
    val graphics: GuiGraphicsExtractor,
    val font: Font,
    val rect: PanelRect,
    val state: EnchantPredictorState,
) {
    val innerX: Int get() = rect.x + EnchantOverlayFormat.PAD
    val innerW: Int get() = (rect.width - EnchantOverlayFormat.PAD * 2).coerceAtLeast(16)
}

private object EnchantPanelPainter {

    private const val PULSE_CYCLE_MS = 1400L

    fun paint(graphics: GuiGraphicsExtractor, font: Font, rect: PanelRect, state: EnchantPredictorState) {
        graphics.fill(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height, EnchantScreenOverlay.BG_OBSIDIAN)
        graphics.drawBorder(
            x = rect.x,
            y = rect.y,
            width = rect.width,
            height = rect.height,
            color = EnchantScreenOverlay.BORDER_VIOLET,
        )
        graphics.fillGradient(
            rect.x + 1,
            rect.y + 1,
            rect.x + rect.width - 1,
            rect.y + 3,
            EnchantScreenOverlay.ACCENT_LAVENDER,
            EnchantScreenOverlay.ACCENT_VIOLET,
        )

        val ctx = PanelPaintContext(graphics, font, rect, state)
        val useScissor = EnchantScreenOverlay.canEnableScissor(rect)
        if (useScissor) {
            graphics.enableScissor(rect.x + 1, rect.y + 3, rect.x + rect.width - 1, rect.y + rect.height - 1)
        }
        try {
            var y = paintHeader(ctx)
            y = paintSeedTelemetry(ctx, y)
            y = paintSlotBreakdown(ctx, y)
            if (state.serverMode == ServerEnchantMode.VANILLA_48BIT_SYNC && state.lookaheadHits.isNotEmpty()) {
                paintLookahead(ctx, y)
            }
        } finally {
            if (useScissor) {
                graphics.disableScissor()
            }
        }
    }

    private fun paintHeader(ctx: PanelPaintContext): Int {
        val g = ctx.graphics
        val font = ctx.font
        var y = ctx.rect.y + EnchantOverlayFormat.PAD + 2

        g.text(
            font,
            EnchantOverlayFormat.fitText(font, "\u2726 Enchant Predictor", ctx.innerW),
            ctx.innerX,
            y,
            EnchantScreenOverlay.TEXT_PRIMARY,
            true,
        )

        y += EnchantOverlayFormat.LINE_H + 2
        val badgeColor = EnchantOverlayFormat.modeAccentArgb(ctx.state.serverMode)
        val badgeLabel = EnchantOverlayFormat.fitText(font, ctx.state.serverMode.label, (ctx.innerW - 8).coerceAtLeast(16))
        val badgeW = (font.width(badgeLabel) + 6).coerceAtMost(ctx.innerW)
        val pillBg = (badgeColor and 0x00FFFFFF) or 0x26000000
        g.fill(ctx.innerX, y - 1, ctx.innerX + badgeW, y + 9, pillBg)
        g.drawBorder(x = ctx.innerX, y = y - 1, width = badgeW, height = 10, color = badgeColor)
        g.text(font, badgeLabel, ctx.innerX + 3, y, badgeColor, false)

        y += EnchantOverlayFormat.LINE_H + 2
        val statusColor = if (ctx.state.isWorking) EnchantScreenOverlay.ACCENT_LAVENDER else EnchantScreenOverlay.TEXT_MUTED
        g.text(font, EnchantOverlayFormat.fitText(font, ctx.state.activityLabel, ctx.innerW), ctx.innerX, y, statusColor, false)

        y += EnchantOverlayFormat.LINE_H
        paintProgressBar(ctx, y)
        return ctx.rect.y + 2 + EnchantOverlayFormat.PAD + EnchantOverlayFormat.HEADER_HEIGHT
    }

    private fun paintProgressBar(ctx: PanelPaintContext, y: Int) {
        val g = ctx.graphics
        val barX = ctx.innerX
        val barW = ctx.innerW
        g.fill(barX, y, barX + barW, y + 3, EnchantScreenOverlay.BAR_TRACK)

        val state = ctx.state
        if (state.isWorking && state.progressFraction <= 0f) {
            val phase = (System.currentTimeMillis() % PULSE_CYCLE_MS).toFloat() / PULSE_CYCLE_MS.toFloat()
            val segW = (barW * 0.30f).roundToInt().coerceAtLeast(14)
            val segStart = barX + ((barW - segW) * phase).roundToInt()
            g.fill(segStart, y, (segStart + segW).coerceAtMost(barX + barW), y + 3, EnchantScreenOverlay.ACCENT_LAVENDER)
            return
        }

        val idleFraction = when {
            state.lockedXpSeed != null || state.locked48BitSeed != null -> 1f
            state.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE -> 1f
            state.totalCandidateCount > 0 && state.survivingSeedCount in 1 until state.totalCandidateCount ->
                (1f - state.survivingSeedCount.toFloat() / state.totalCandidateCount.toFloat()).coerceIn(0.08f, 0.98f)
            else -> 0f
        }
        val fraction = if (state.isWorking) state.progressFraction.coerceIn(0f, 1f) else idleFraction
        val fillW = (barW * fraction).roundToInt().coerceIn(0, barW)
        if (fillW <= 0) return

        val fillColor = if (state.isWorking) {
            EnchantScreenOverlay.ACCENT_VIOLET
        } else {
            EnchantOverlayFormat.modeAccentArgb(state.serverMode)
        }
        g.fill(barX, y, barX + fillW, y + 3, fillColor)
        if (state.isWorking && fillW >= 3) {
            g.fill(barX + fillW - 2, y, barX + fillW, y + 3, EnchantScreenOverlay.ACCENT_LAVENDER)
        }
    }

    private fun paintSeedTelemetry(ctx: PanelPaintContext, startY: Int): Int {
        val state = ctx.state
        val cardH = EnchantOverlayFormat.measureSeedCardHeight(state)
        drawCardSurface(ctx, startY, cardH)

        var y = startY + EnchantOverlayFormat.CARD_PAD
        val maskText = state.epochLower16?.let { String.format(Locale.US, "0x%04X", it and 0xFFFF) } ?: "----"
        y = drawKvRow(ctx, y, "Seed Mask" to maskText, EnchantScreenOverlay.ACCENT_LAVENDER)

        val total = state.totalCandidateCount.coerceAtLeast(1)
        val candText = "${EnchantOverlayFormat.formatGroupedInt(state.survivingSeedCount)} / " +
            EnchantOverlayFormat.formatGroupedInt(total)
        val candColor = if (state.survivingSeedCount == 1) {
            EnchantScreenOverlay.ACCENT_EMERALD
        } else {
            EnchantScreenOverlay.TEXT_PRIMARY
        }
        y = drawKvRow(ctx, y, "Candidates" to candText, candColor)
        y = paintCandidateFill(ctx, y, state.survivingSeedCount, total)

        state.lockedXpSeed?.let { seed ->
            y = drawKvRow(ctx, y, "xpSeed" to String.format(Locale.US, "0x%08X", seed), EnchantScreenOverlay.ACCENT_EMERALD)
        }

        if (state.serverMode == ServerEnchantMode.VANILLA_48BIT_SYNC && state.locked48BitSeed != null) {
            val lcgHex = String.format(Locale.US, "0x%012X", state.locked48BitSeed and 0xFFFFFFFFFFFFL)
            y = drawKvRow(ctx, y, "LCG48" to lcgHex, EnchantScreenOverlay.ACCENT_EMERALD)
            y = drawKvRow(ctx, y, "Beam" to "+${state.beamStepOffset} steps", EnchantScreenOverlay.ACCENT_LAVENDER)
        }

        val metaLong = "Bookshelves: ${state.bookshelfCount}/15 \u00B7 Registry: ${state.registryEnchantCount} enchants"
        val metaShort = "Shelves: ${state.bookshelfCount}/15 \u00B7 Reg: ${state.registryEnchantCount}"
        val innerPadW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)
        val metaLine = if (ctx.font.width(metaLong) <= innerPadW) {
            metaLong
        } else {
            EnchantOverlayFormat.fitText(ctx.font, metaShort, innerPadW)
        }
        ctx.graphics.text(
            ctx.font,
            metaLine,
            ctx.innerX + EnchantOverlayFormat.CARD_PAD,
            y,
            EnchantScreenOverlay.TEXT_MUTED,
            false,
        )
        return startY + cardH + EnchantOverlayFormat.SECTION_GAP
    }

    private fun paintSlotBreakdown(ctx: PanelPaintContext, startY: Int): Int {
        val state = ctx.state
        val cardH = EnchantOverlayFormat.measureSlotCardHeight(state)
        drawCardSurface(ctx, startY, cardH)

        var y = startY + EnchantOverlayFormat.CARD_PAD
        val textX = ctx.innerX + EnchantOverlayFormat.CARD_PAD
        val textW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)

        if (state.slotPredictions.isEmpty()) {
            val isPluginOverride = state.serverMode == ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE
            val msg = if (isPluginOverride) "Custom plugin override active" else "Place an item in the table"
            val color = if (isPluginOverride) EnchantScreenOverlay.ACCENT_RED else EnchantScreenOverlay.TEXT_MUTED
            ctx.graphics.text(ctx.font, EnchantOverlayFormat.fitText(ctx.font, msg, textW), textX, y, color, false)
            return startY + cardH + EnchantOverlayFormat.SECTION_GAP
        }

        val orderedSlots = state.slotPredictions.sortedBy { it.slotIndex }
        for (slotIdx in orderedSlots.indices) {
            y = paintSingleSlot(ctx, y, orderedSlots[slotIdx])
            if (slotIdx < orderedSlots.lastIndex) {
                ctx.graphics.fill(textX, y, textX + textW, y + 1, EnchantScreenOverlay.BORDER_SUBTLE)
                y += 3
            }
        }
        return startY + cardH + EnchantOverlayFormat.SECTION_GAP
    }

    private fun paintSingleSlot(ctx: PanelPaintContext, startY: Int, slot: SlotPrediction): Int {
        val g = ctx.graphics
        val font = ctx.font
        val textX = ctx.innerX + EnchantOverlayFormat.CARD_PAD
        val textW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)
        var y = startY

        val costLabel = "Lv ${slot.xpCost}"
        val costColor = if (slot.exactComboCount == 1) {
            EnchantScreenOverlay.ACCENT_EMERALD
        } else {
            EnchantScreenOverlay.ACCENT_AMBER
        }
        g.text(font, "Slot ${slot.slotIndex + 1}", textX, y, EnchantScreenOverlay.ACCENT_LAVENDER, false)
        g.text(font, costLabel, textX + textW - font.width(costLabel), y, costColor, false)
        y += EnchantOverlayFormat.LINE_H

        val sorted = slot.enchantProbabilities.sortedByDescending { it.probability }
        val visible = sorted.size.coerceAtMost(EnchantOverlayFormat.MAX_PANEL_SLOT_ENCHANTS)
        for (i in 0 until visible) {
            val entry = sorted[i]
            val pctText = EnchantScreenOverlay.formatPercent(entry.probability)
            val pctW = font.width(pctText)
            val nameMaxW = (textW - pctW - 6).coerceAtLeast(16)
            val color = EnchantOverlayFormat.probabilityColorRgb(entry.probability) or 0xFF000000.toInt()
            val label = EnchantOverlayFormat.fitText(font, EnchantOverlayFormat.formatEnchantLabel(entry.enchant), nameMaxW)
            g.text(font, label, textX + 2, y, color, false)
            g.text(font, pctText, textX + textW - pctW, y, color, false)
            y += EnchantOverlayFormat.LINE_H
        }

        if (sorted.size > EnchantOverlayFormat.MAX_PANEL_SLOT_ENCHANTS) {
            val more = "+${sorted.size - EnchantOverlayFormat.MAX_PANEL_SLOT_ENCHANTS} more"
            g.text(font, more, textX + 2, y, EnchantScreenOverlay.TEXT_MUTED, false)
            y += EnchantOverlayFormat.LINE_H
        }
        return y
    }

    private fun paintLookahead(ctx: PanelPaintContext, startY: Int) {
        val hits = ctx.state.lookaheadHits
        val rows = 1 + hits.size.coerceAtMost(EnchantOverlayFormat.MAX_LOOKAHEAD_HITS)
        val cardH = EnchantOverlayFormat.CARD_PAD * 2 + rows * EnchantOverlayFormat.LINE_H
        drawCardSurface(ctx, startY, cardH)

        var y = startY + EnchantOverlayFormat.CARD_PAD
        val textX = ctx.innerX + EnchantOverlayFormat.CARD_PAD
        val textW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)
        ctx.graphics.text(ctx.font, "48-Bit Lookahead", textX, y, EnchantScreenOverlay.ACCENT_EMERALD, false)
        y += EnchantOverlayFormat.LINE_H

        val limit = hits.size.coerceAtMost(EnchantOverlayFormat.MAX_LOOKAHEAD_HITS)
        for (i in 0 until limit) {
            val hit = hits[i]
            val summary = hit.enchants.joinToString(", ") { EnchantOverlayFormat.formatEnchantLabel(it) }
            val rollWord = if (hit.rollOffset == 1) "roll" else "rolls"
            val line = "+${hit.rollOffset} $rollWord \u00B7 Slot ${hit.slotIndex + 1}: $summary"
            ctx.graphics.text(
                ctx.font,
                EnchantOverlayFormat.fitText(ctx.font, line, textW),
                textX,
                y,
                EnchantScreenOverlay.ACCENT_LAVENDER,
                false,
            )
            y += EnchantOverlayFormat.LINE_H
        }
    }

    private fun drawCardSurface(ctx: PanelPaintContext, y: Int, height: Int) {
        ctx.graphics.fill(ctx.innerX, y, ctx.innerX + ctx.innerW, y + height, EnchantScreenOverlay.SURFACE_CARD)
        ctx.graphics.drawBorder(
            x = ctx.innerX,
            y = y,
            width = ctx.innerW,
            height = height,
            color = EnchantScreenOverlay.BORDER_SUBTLE,
        )
    }

    private fun drawKvRow(ctx: PanelPaintContext, y: Int, pair: Pair<String, String>, valueColor: Int): Int {
        val textX = ctx.innerX + EnchantOverlayFormat.CARD_PAD
        val textW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)
        val valW = ctx.font.width(pair.second)
        val labelMaxW = (textW - valW - 4).coerceAtLeast(16)
        ctx.graphics.text(
            ctx.font,
            EnchantOverlayFormat.fitText(ctx.font, pair.first, labelMaxW),
            textX,
            y,
            EnchantScreenOverlay.TEXT_MUTED,
            false,
        )
        ctx.graphics.text(ctx.font, pair.second, textX + textW - valW, y, valueColor, false)
        return y + EnchantOverlayFormat.LINE_H
    }

    private fun paintCandidateFill(ctx: PanelPaintContext, y: Int, surviving: Int, total: Int): Int {
        val barX = ctx.innerX + EnchantOverlayFormat.CARD_PAD
        val barW = (ctx.innerW - EnchantOverlayFormat.CARD_PAD * 2).coerceAtLeast(16)
        ctx.graphics.fill(barX, y, barX + barW, y + 2, EnchantScreenOverlay.BAR_TRACK)

        val narrowedFraction = when {
            surviving <= 0 -> 0f
            surviving == 1 -> 1f
            else -> (1f - surviving.toFloat() / total.toFloat()).coerceIn(0.04f, 1f)
        }
        val fillW = (barW * narrowedFraction).roundToInt().coerceIn(0, barW)
        val fillColor = if (surviving == 1) EnchantScreenOverlay.ACCENT_EMERALD else EnchantScreenOverlay.ACCENT_VIOLET
        if (fillW > 0) {
            ctx.graphics.fill(barX, y, barX + fillW, y + 2, fillColor)
        }
        return y + 5
    }
}
