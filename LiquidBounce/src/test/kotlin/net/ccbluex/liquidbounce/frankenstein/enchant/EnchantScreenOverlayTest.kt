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

import net.ccbluex.liquidbounce.frankenstein.modules.EnchantPacketSequenceTracker
import net.ccbluex.liquidbounce.frankenstein.modules.Slot0ResultAction
import net.ccbluex.liquidbounce.frankenstein.modules.Slot0Snapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("TooManyFunctions")
class EnchantScreenOverlayTest {

    private fun testState(
        activityLabel: String = "Locked \u00B7 Idle",
        isWorking: Boolean = false,
        progressFraction: Float = 1f,
        survivingSeedCount: Int = 1,
        lockedXpSeed: Int? = 0x1234ABCD,
        serverMode: ServerEnchantMode = ServerEnchantMode.EXACT_SEED,
        slotPredictions: List<SlotPrediction> = emptyList(),
    ): EnchantPredictorState = EnchantPredictorState(
        activityLabel = activityLabel,
        isWorking = isWorking,
        progressFraction = progressFraction,
        epochLower16 = 0xABCD,
        survivingSeedCount = survivingSeedCount,
        totalCandidateCount = 65_536,
        lockedXpSeed = lockedXpSeed,
        locked48BitSeed = null,
        beamStepOffset = 0,
        bookshelfCount = 15,
        registryEnchantCount = 42,
        serverMode = serverMode,
        slotPredictions = slotPredictions,
        lookaheadHits = emptyList(),
        observationCount = 2,
    )

    @Test
    fun `formatRoman formats levels 1 through 10 and handles boundary values`() {
        val expected = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")
        for (level in 1..10) {
            assertEquals(expected[level - 1], EnchantScreenOverlay.formatRoman(level))
        }
        assertEquals("", EnchantScreenOverlay.formatRoman(0))
        assertEquals("", EnchantScreenOverlay.formatRoman(-3))
        assertEquals("11", EnchantScreenOverlay.formatRoman(11))
    }

    @Test
    fun `formatPercent formats exact endpoints and one-decimal probabilities`() {
        assertEquals("100%", EnchantScreenOverlay.formatPercent(1.0))
        assertEquals("100%", EnchantScreenOverlay.formatPercent(0.9999))
        assertEquals("78.4%", EnchantScreenOverlay.formatPercent(0.784))
        assertEquals("41.2%", EnchantScreenOverlay.formatPercent(0.412))
        assertEquals("0%", EnchantScreenOverlay.formatPercent(0.0))
        assertEquals("0%", EnchantScreenOverlay.formatPercent(-0.5))
        assertEquals("100%", EnchantScreenOverlay.formatPercent(1.5))
    }

    @Test
    fun `computePanelBounds places panel on right when room exists and stays clamped`() {
        val rect = EnchantScreenOverlay.computePanelBounds(
            screenWidth = 640,
            screenHeight = 360,
            guiLeft = 232,
            guiTop = 97,
            imageWidth = 176,
            imageHeight = 166,
            contentHeight = 180,
        )

        assertFalse(rect.placedOnLeft)
        assertTrue(rect.x >= 232 + 176)
        assertTrue(rect.x + rect.width <= 640)
        assertTrue(rect.y >= 0)
        assertTrue(rect.y + rect.height <= 360)
        assertEquals(176, rect.width)
    }

    @Test
    fun `computePanelBounds auto-flips to left when right edge lacks room`() {
        val rect = EnchantScreenOverlay.computePanelBounds(
            screenWidth = 420,
            screenHeight = 300,
            guiLeft = 190,
            guiTop = 67,
            imageWidth = 176,
            imageHeight = 166,
            contentHeight = 170,
        )

        assertTrue(rect.placedOnLeft)
        assertTrue(rect.x >= 0)
        assertTrue(rect.x + rect.width <= 190)
        assertTrue(rect.y >= 0)
        assertTrue(rect.y + rect.height <= 300)
    }

    @Test
    fun `computePanelBounds clamps tall and tiny screens strictly inside viewport`() {
        val tall = EnchantScreenOverlay.computePanelBounds(
            screenWidth = 500,
            screenHeight = 240,
            guiLeft = 162,
            guiTop = 37,
            imageWidth = 176,
            imageHeight = 166,
            contentHeight = 420,
        )
        assertTrue(tall.y >= 0)
        assertTrue(tall.y + tall.height <= 240)

        val tiny = EnchantScreenOverlay.computePanelBounds(
            screenWidth = 240,
            screenHeight = 180,
            guiLeft = 32,
            guiTop = 7,
            imageWidth = 176,
            imageHeight = 166,
            contentHeight = 200,
        )
        assertTrue(tiny.width > 0)
        assertTrue(tiny.height > 0)
        assertTrue(tiny.x >= 0 && tiny.x + tiny.width <= 240)
        assertTrue(tiny.y >= 0 && tiny.y + tiny.height <= 180)
    }

    @Test
    fun `buildSlotTooltipAdditions orders probabilities and applies color tiers`() {
        val slot = SlotPrediction(
            slotIndex = 2,
            xpCost = 30,
            clueName = "Unbreaking",
            clueLevel = 3,
            enchantProbabilities = listOf(
                EnchantProbability(PredictedEnchant("fortune", "Fortune", 3), 0.412),
                EnchantProbability(PredictedEnchant("unbreaking", "Unbreaking", 3), 1.0),
                EnchantProbability(PredictedEnchant("efficiency", "Efficiency", 4), 0.784),
            ),
            exactComboCount = 4,
        )
        val state = testState(
            survivingSeedCount = 64,
            lockedXpSeed = null,
            serverMode = ServerEnchantMode.PROBABILITIES,
            slotPredictions = listOf(slot),
        )

        val lines = EnchantScreenOverlay.buildSlotTooltipAdditions(state, slotIndex = 2)
        assertEquals(6, lines.size)
        assertTrue(lines[1].string.contains("Predicted Enchants"))
        assertTrue(lines[1].string.contains("64 seeds"))

        assertTrue(lines[2].string.contains("Unbreaking III") && lines[2].string.contains("100%"))
        assertEquals(EnchantScreenOverlay.RGB_EMERALD, lines[2].style.color?.value)

        assertTrue(lines[3].string.contains("Efficiency IV") && lines[3].string.contains("78.4%"))
        assertEquals(EnchantScreenOverlay.RGB_LAVENDER, lines[3].style.color?.value)

        assertTrue(lines[4].string.contains("Fortune III") && lines[4].string.contains("41.2%"))
        assertEquals(EnchantScreenOverlay.RGB_SOFT_SLATE, lines[4].style.color?.value)

        assertTrue(lines[5].string.contains("4 possible outcomes"))
    }

    @Test
    fun `buildSlotTooltipAdditions handles empty idle working and custom plugin override states`() {
        assertTrue(EnchantScreenOverlay.buildSlotTooltipAdditions(testState(), slotIndex = 0).isEmpty())

        val workingState = testState(
            activityLabel = "Narrowing 65,536 seeds\u2026 64%",
            isWorking = true,
            progressFraction = 0.64f,
            survivingSeedCount = 512,
            lockedXpSeed = null,
            serverMode = ServerEnchantMode.CALIBRATING,
        )
        val workingLines = EnchantScreenOverlay.buildSlotTooltipAdditions(workingState, slotIndex = 0)
        assertEquals(2, workingLines.size)
        assertTrue(workingLines[1].string.contains("Narrowing 65,536 seeds"))

        val overrideState = testState(
            activityLabel = "Custom plugin override",
            lockedXpSeed = null,
            serverMode = ServerEnchantMode.CUSTOM_PLUGIN_OVERRIDE,
        )
        val overrideLines = EnchantScreenOverlay.buildSlotTooltipAdditions(overrideState, slotIndex = 1)
        assertEquals(2, overrideLines.size)
        assertTrue(overrideLines[1].string.contains("Custom plugin override"))
        assertEquals(EnchantScreenOverlay.RGB_RED, overrideLines[1].style.color?.value)
    }

    @Test
    fun `buildInventoryHoverTooltipAdditions formats exact and probabilistic previews cleanly`() {
        assertTrue(
            EnchantScreenOverlay.buildInventoryHoverTooltipAdditions(
                probs = emptyList(),
                bookshelfCount = 15,
                survivingSeeds = 1,
            ).isEmpty(),
        )

        val probs = listOf(
            EnchantProbability(PredictedEnchant("sharpness", "Sharpness", 4), 1.0),
            EnchantProbability(PredictedEnchant("looting", "Looting", 3), 0.625),
        )
        val exactLines = EnchantScreenOverlay.buildInventoryHoverTooltipAdditions(
            probs = probs,
            bookshelfCount = 15,
            survivingSeeds = 1,
        )
        assertEquals(4, exactLines.size)
        assertTrue(exactLines[1].string.contains("15/15"))
        assertTrue(exactLines[1].string.contains("Exact"))
        assertTrue(exactLines[2].string.contains("Sharpness IV") && exactLines[2].string.contains("100%"))
        assertTrue(exactLines[3].string.contains("Looting III") && exactLines[3].string.contains("62.5%"))

        val multiLines = EnchantScreenOverlay.buildInventoryHoverTooltipAdditions(
            probs = probs,
            bookshelfCount = 12,
            survivingSeeds = 128,
        )
        assertTrue(multiLines[1].string.contains("12/15"))
        assertTrue(multiLines[1].string.contains("128 seeds"))
    }

    @Test
    fun `cosmic console palette uses obsidian-violet emerald amber and red tokens`() {
        assertEquals(0x0B0614, EnchantScreenOverlay.BG_OBSIDIAN and 0x00FFFFFF)
        assertEquals(0x130C21, EnchantScreenOverlay.SURFACE_CARD and 0x00FFFFFF)
        assertEquals(0x8641D9, EnchantScreenOverlay.ACCENT_VIOLET and 0x00FFFFFF)
        assertEquals(0xC084FC, EnchantScreenOverlay.ACCENT_LAVENDER and 0x00FFFFFF)
        assertEquals(0x34D399, EnchantScreenOverlay.ACCENT_EMERALD and 0x00FFFFFF)
        assertEquals(0xFBBF24, EnchantScreenOverlay.ACCENT_AMBER and 0x00FFFFFF)
        assertEquals(0xF87171, EnchantScreenOverlay.ACCENT_RED and 0x00FFFFFF)
    }

    @Test
    fun `panel height matches exact header telemetry slot and lookahead geometry and guards scissor`() {
        val idleHeight = EnchantScreenOverlay.measurePanelHeight(EnchantPredictorState.IDLE)
        // 2 accent + 7 top pad + 42 header + 43 seed card + 5 gap + 18 empty slot card + 7 bottom pad = 124
        assertEquals(124, idleHeight)

        val lockedSyncState = testState(
            lockedXpSeed = 0x1234ABCD,
            serverMode = ServerEnchantMode.VANILLA_48BIT_SYNC,
        ).copy(
            locked48BitSeed = 0x112233445566L,
            beamStepOffset = 3,
            lookaheadHits = listOf(
                LookaheadHit(rollOffset = 1, slotIndex = 2, enchants = listOf(PredictedEnchant("fortune", "Fortune", 3))),
                LookaheadHit(rollOffset = 2, slotIndex = 2, enchants = listOf(PredictedEnchant("silk_touch", "Silk Touch", 1))),
            ),
        )
        // +10 (xpSeed) + 20 (LCG48 + Beam) + 43 (5 gap + 8 card pad + 30 lookahead rows) = 197
        assertEquals(197, EnchantScreenOverlay.measurePanelHeight(lockedSyncState))

        assertFalse(EnchantScreenOverlay.canEnableScissor(PanelRect(x = 0, y = 0, width = 2, height = 20)))
        assertFalse(EnchantScreenOverlay.canEnableScissor(PanelRect(x = 0, y = 0, width = 40, height = 4)))
        assertFalse(EnchantScreenOverlay.canEnableScissor(PanelRect(x = 0, y = 0, width = 1, height = 1)))
        assertTrue(EnchantScreenOverlay.canEnableScissor(PanelRect(x = 6, y = 6, width = 3, height = 5)))
        assertTrue(EnchantScreenOverlay.canEnableScissor(PanelRect(x = 6, y = 6, width = 176, height = 166)))
    }

    @Test
    fun `bookshelf change alone never marks observation dirty for narrowMask`() {
        val tracker = EnchantPacketSequenceTracker()
        tracker.onScreenOpened(initialSlot0StateKey = "minecraft:diamond_pickaxe:1:false:0")
        assertFalse(tracker.tickAndCheckReady(hasUnsettledClues = false))
        assertTrue(tracker.tickAndCheckReady(hasUnsettledClues = false))
        assertFalse(tracker.pendingDataDirty)

        tracker.onBookshelfChanged()
        assertFalse(tracker.pendingDataDirty)
        assertFalse(tracker.tickAndCheckReady(hasUnsettledClues = false))
    }

    @Test
    fun `slot 0 swap and SetData burst wait for 2-tick debounce before flushing`() {
        val tracker = EnchantPacketSequenceTracker()
        tracker.onScreenOpened(initialSlot0StateKey = "minecraft:diamond_pickaxe:1:false:0")
        tracker.tickAndCheckReady(hasUnsettledClues = false)
        assertTrue(tracker.tickAndCheckReady(hasUnsettledClues = false))

        // Direct swap from pickaxe -> sword before SetData arrives
        tracker.onSlot0Updated(
            Slot0Snapshot(
                containerId = 4,
                itemKey = "minecraft:diamond_sword",
                stateKey = "minecraft:diamond_sword:1:false:0",
                isEmpty = false,
                hasEnchants = false,
            ),
        )
        assertTrue(tracker.pendingDataDirty)
        assertTrue(tracker.slot0ChangedWithoutFreshData)
        assertEquals(EnchantPacketSequenceTracker.SETTLE_DEBOUNCE_TICKS, tracker.pendingSettleTicks)

        // First tick does NOT flush (still debouncing for trailing SetData)
        assertFalse(tracker.tickAndCheckReady(hasUnsettledClues = false))

        // Server sends SetData burst on next tick -> resets 2-tick debounce & clears stale-data flag
        tracker.onContainerDataPacket()
        assertFalse(tracker.slot0ChangedWithoutFreshData)
        assertEquals(EnchantPacketSequenceTracker.SETTLE_DEBOUNCE_TICKS, tracker.pendingSettleTicks)

        assertFalse(tracker.tickAndCheckReady(hasUnsettledClues = false))
        assertTrue(tracker.tickAndCheckReady(hasUnsettledClues = false))
        assertFalse(tracker.pendingDataDirty)
    }

    @Test
    fun `pendingEnchantClick clears on empty slot mismatch or timeout and verifies matching results`() {
        val tracker = EnchantPacketSequenceTracker()

        // 1. Empty Slot 0 clears pending click -> subsequent enchanted item is ignored (no false override)
        tracker.onEnchantButtonClicked(containerId = 7, itemKey = "minecraft:diamond_pickaxe")
        assertTrue(tracker.awaitingEnchantResult)
        assertEquals(
            Slot0ResultAction.CLEAR_PENDING,
            tracker.onSlot0Updated(
                Slot0Snapshot(containerId = 7, itemKey = null, stateKey = null, isEmpty = true, hasEnchants = false),
            ),
        )
        assertFalse(tracker.awaitingEnchantResult)
        assertEquals(
            Slot0ResultAction.IGNORE,
            tracker.onSlot0Updated(
                Slot0Snapshot(
                    containerId = 7,
                    itemKey = "minecraft:diamond_pickaxe",
                    stateKey = "minecraft:diamond_pickaxe:1:true:0",
                    isEmpty = false,
                    hasEnchants = true,
                ),
            ),
        )

        // 2. Mismatched base item key clears pending click cleanly
        tracker.onEnchantButtonClicked(containerId = 7, itemKey = "minecraft:diamond_pickaxe")
        assertEquals(
            Slot0ResultAction.CLEAR_PENDING,
            tracker.onSlot0Updated(
                Slot0Snapshot(
                    containerId = 7,
                    itemKey = "minecraft:diamond_sword",
                    stateKey = "minecraft:diamond_sword:1:true:0",
                    isEmpty = false,
                    hasEnchants = true,
                ),
            ),
        )
        assertNull(tracker.pendingEnchantClick)

        // 3. Waiting > 40 client ticks times out and clears pending click
        tracker.onEnchantButtonClicked(containerId = 7, itemKey = "minecraft:diamond_pickaxe")
        for (tick in 1..EnchantPacketSequenceTracker.AWAITING_RESULT_TIMEOUT_TICKS) {
            tracker.tickAndCheckReady(hasUnsettledClues = false)
            assertTrue(tracker.awaitingEnchantResult)
        }
        tracker.tickAndCheckReady(hasUnsettledClues = false)
        assertFalse(tracker.awaitingEnchantResult)

        // 4. Book -> Enchanted Book transition matches and triggers VERIFY_RESULT
        tracker.onEnchantButtonClicked(containerId = 7, itemKey = "minecraft:book")
        assertEquals(
            Slot0ResultAction.VERIFY_RESULT,
            tracker.onSlot0Updated(
                Slot0Snapshot(
                    containerId = 7,
                    itemKey = "minecraft:enchanted_book",
                    stateKey = "minecraft:enchanted_book:1:true:0",
                    isEmpty = false,
                    hasEnchants = true,
                ),
            ),
        )
        assertFalse(tracker.awaitingEnchantResult)
    }
}
