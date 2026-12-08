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

package net.ccbluex.liquidbounce.frankenstein.goals

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryCapture
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChestMemoryStoreTest {

    @BeforeEach
    fun resetBefore() {
        ChestMemoryStore.clear()
    }

    @AfterEach
    fun resetAfter() {
        ChestMemoryStore.clear()
    }

    @Test
    fun `canonicalizeChestPos produces identical primary key regardless of clicked double chest half`() {
        val leftToRight = ChestMemoryStore.canonicalizeChestPos(
            dimensionId = "minecraft:overworld",
            posA = Triple(10, 64, 5),
            posB = Triple(11, 64, 5),
        )
        val rightToLeft = ChestMemoryStore.canonicalizeChestPos(
            dimensionId = "minecraft:overworld",
            posA = Triple(11, 64, 5),
            posB = Triple(10, 64, 5),
        )

        assertEquals(ChestKey("minecraft:overworld", 10, 64, 5), leftToRight.first)
        assertEquals(Triple(11, 64, 5), leftToRight.second)
        assertEquals(leftToRight, rightToLeft)
    }

    @Test
    fun `syncing either half of a double chest updates one canonical entry accessible from both halves`() {
        val leftKey = ChestKey("minecraft:overworld", 10, 64, 5)
        val rightKey = ChestKey("minecraft:overworld", 11, 64, 5)

        ChestMemoryStore.syncContents(
            key = rightKey,
            blockId = "minecraft:chest",
            itemCounts = mapOf("iron_ingot" to 12),
            nowMs = 1_000L,
            secondaryPos = Triple(10, 64, 5),
        )
        assertEquals(1, ChestMemoryStore.count())

        ChestMemoryStore.syncContents(
            key = leftKey,
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:iron_ingot" to 20, "minecraft:coal" to 8),
            nowMs = 2_000L,
            secondaryPos = Triple(11, 64, 5),
        )

        assertEquals(1, ChestMemoryStore.count())
        val viaLeft = ChestMemoryStore.getAt("minecraft:overworld", 10, 64, 5)
        val viaRight = ChestMemoryStore.getAt("minecraft:overworld", 11, 64, 5)
        assertNotNull(viaLeft)
        assertEquals(viaLeft, viaRight)
        assertEquals(leftKey, viaLeft.key)
        assertEquals(Triple(11, 64, 5), viaLeft.secondaryPos)
        assertEquals(mapOf("minecraft:iron_ingot" to 20, "minecraft:coal" to 8), viaLeft.itemCounts)
    }

    @Test
    fun `upgrading single chest into double chest replaces stale single entry without duplicates`() {
        val rightKey = ChestKey("minecraft:overworld", 11, 64, 5)
        ChestMemoryStore.syncContents(
            key = rightKey,
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:oak_log" to 4),
            nowMs = 1_000L,
        )
        assertEquals(1, ChestMemoryStore.count())

        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 10, 64, 5),
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:oak_log" to 8),
            nowMs = 2_000L,
            secondaryPos = Triple(11, 64, 5),
        )
        assertEquals(1, ChestMemoryStore.count())
        assertEquals(8, ChestMemoryStore.getAt("minecraft:overworld", 11, 64, 5)?.itemCounts?.get("minecraft:oak_log"))
    }

    @Test
    fun `updateAfterWithdraw decrements counts removes depleted items and works via secondary half`() {
        val primary = ChestKey("minecraft:overworld", 4, 64, 4)
        val secondary = ChestKey("minecraft:overworld", 4, 64, 5)
        ChestMemoryStore.syncContents(
            key = primary,
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:diamond" to 5, "minecraft:coal" to 3),
            nowMs = 1_000L,
            secondaryPos = Triple(4, 64, 5),
        )

        ChestMemoryStore.updateAfterWithdraw(secondary, "diamond", 2)
        assertEquals(3, ChestMemoryStore.getAt("minecraft:overworld", 4, 64, 4)?.itemCounts?.get("minecraft:diamond"))

        ChestMemoryStore.updateAfterWithdraw(primary, "minecraft:coal", 5)
        val updated = ChestMemoryStore.getAt("minecraft:overworld", 4, 64, 4)
        assertNotNull(updated)
        assertNull(updated.itemCounts["minecraft:coal"])
        assertEquals(3, updated.itemCounts["minecraft:diamond"])
    }

    @Test
    fun `evictAt removes double chest when either half is broken`() {
        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 20, 64, 10),
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:cobblestone" to 64),
            nowMs = 1_000L,
            secondaryPos = Triple(21, 64, 10),
        )
        assertEquals(1, ChestMemoryStore.count())

        ChestMemoryStore.evictAt("minecraft:overworld", 21, 64, 10)
        assertEquals(0, ChestMemoryStore.count())
        assertNull(ChestMemoryStore.getAt("minecraft:overworld", 20, 64, 10))
        assertNull(ChestMemoryStore.getAt("minecraft:overworld", 21, 64, 10))
    }

    @Test
    fun `query filters by dimension radius allowed flag and item filter sorted nearest first`() {
        ChestMemoryStore.remember(
            RememberedChest(
                key = ChestKey("minecraft:overworld", 30, 64, 0),
                blockId = "minecraft:chest",
                itemCounts = mapOf("minecraft:iron_ingot" to 4),
                lastSeenMs = 1_000L,
            ),
        )
        ChestMemoryStore.remember(
            RememberedChest(
                key = ChestKey("minecraft:overworld", 5, 64, 0),
                blockId = "minecraft:barrel",
                itemCounts = mapOf("minecraft:iron_ingot" to 2),
                lastSeenMs = 2_000L,
            ),
        )
        ChestMemoryStore.remember(
            RememberedChest(
                key = ChestKey("minecraft:overworld", 3, 64, 0),
                blockId = "minecraft:chest",
                itemCounts = mapOf("minecraft:iron_ingot" to 9),
                lastSeenMs = 3_000L,
                explicitlyAllowed = false,
            ),
        )
        ChestMemoryStore.remember(
            RememberedChest(
                key = ChestKey("minecraft:the_nether", 2, 64, 0),
                blockId = "minecraft:shulker_box",
                itemCounts = mapOf("minecraft:iron_ingot" to 16),
                lastSeenMs = 4_000L,
            ),
        )

        val nearby = ChestMemoryStore.query(
            dimensionId = "minecraft:overworld",
            nearX = 0,
            nearY = 64,
            nearZ = 0,
            maxRadius = 40,
            itemFilter = "iron",
        )
        assertEquals(2, nearby.size)
        assertEquals(ChestKey("minecraft:overworld", 5, 64, 0), nearby[0].key)
        assertEquals(ChestKey("minecraft:overworld", 30, 64, 0), nearby[1].key)

        val tight = ChestMemoryStore.query(
            dimensionId = "minecraft:overworld",
            nearX = 0,
            nearY = 64,
            nearZ = 0,
            maxRadius = 10,
            itemFilter = "minecraft:iron_ingot",
        )
        assertEquals(1, tight.size)
        assertEquals(ChestKey("minecraft:overworld", 5, 64, 0), tight.single().key)
    }

    @Test
    fun `disconnect and null world change events clear remembered chest memory`() {
        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 1, 64, 1),
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:torch" to 16),
            nowMs = 1_000L,
        )
        assertEquals(1, ChestMemoryStore.count())

        EventManager.callEvent(DisconnectEvent)
        assertEquals(0, ChestMemoryStore.count())
        assertNull(ChestMemoryStore.getAt("minecraft:overworld", 1, 64, 1))

        ChestMemoryStore.syncContents(
            key = ChestKey("minecraft:overworld", 2, 64, 2),
            blockId = "minecraft:chest",
            itemCounts = mapOf("minecraft:torch" to 8),
            nowMs = 2_000L,
        )
        assertEquals(1, ChestMemoryStore.count())

        EventManager.callEvent(WorldChangeEvent(null))
        assertEquals(0, ChestMemoryStore.count())
    }

    @Test
    fun `unopened coordinates return null and concurrent access stays thread safe`() {
        assertNull(ChestMemoryStore.getAt("minecraft:overworld", 123, 64, 456))

        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        val failure = AtomicReference<Throwable?>(null)
        try {
            repeat(4) { worker ->
                pool.submit {
                    try {
                        start.await(5, TimeUnit.SECONDS)
                        repeat(50) { i ->
                            val key = ChestKey("minecraft:overworld", worker * 100 + i, 64, 0)
                            ChestMemoryStore.syncContents(key, "minecraft:chest", mapOf("minecraft:coal" to 8), i.toLong())
                            ChestMemoryStore.updateAfterWithdraw(key, "minecraft:coal", 2)
                            ChestMemoryStore.query("minecraft:overworld", 0, 64, 0, 500, "minecraft:coal")
                            if (i % 5 == 0) ChestMemoryStore.evictAt("minecraft:overworld", key.x, key.y, key.z)
                        }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertNull(failure.get(), "Unexpected concurrent failure: ${failure.get()}")
            assertEquals(160, ChestMemoryStore.count())
        } finally {
            pool.shutdownNow()
        }
    }

    @Nested
    inner class PendingInteractionTests {

        @Test
        fun `pendingInteraction is single use and cannot bind a subsequent virtual GUI after close`() {
            val chestKey = ChestKey("minecraft:overworld", 12, 64, -8)
            ChestMemoryCapture.recordPending(
                primaryKey = chestKey,
                secondaryPos = null,
                blockId = "minecraft:chest",
                nowMs = 1_000L,
            )

            val firstBind = ChestMemoryCapture.resolveActiveInteraction(
                containerId = 7,
                dimId = "minecraft:overworld",
                nowMs = 1_200L,
            )
            assertNotNull(firstBind)
            assertEquals(chestKey, firstBind.primaryKey)

            // Subsequent slot sync packets for the SAME open chest container stay bound even past TTL.
            val sameContainer = ChestMemoryCapture.resolveActiveInteraction(
                containerId = 7,
                dimId = "minecraft:overworld",
                nowMs = 15_000L,
            )
            assertNotNull(sameContainer)
            assertEquals(chestKey, sameContainer.primaryKey)

            // Closing the screen clears the active binding; opening a virtual /shop GUI (id 8) MUST NOT re-bind.
            ChestMemoryCapture.onUntrackableScreen(clearPending = true)
            val virtualGuiAfterClose = ChestMemoryCapture.resolveActiveInteraction(
                containerId = 8,
                dimId = "minecraft:overworld",
                nowMs = 1_500L,
            )
            assertNull(virtualGuiAfterClose)
        }

        @Test
        fun `pendingInteraction clears on untrackable screen and expires after 3s TTL`() {
            val chestKey = ChestKey("minecraft:overworld", 12, 64, -8)

            ChestMemoryCapture.recordPending(
                primaryKey = chestKey,
                secondaryPos = null,
                blockId = "minecraft:chest",
                nowMs = 2_000L,
            )
            ChestMemoryCapture.onUntrackableScreen(clearPending = true)
            assertNull(ChestMemoryCapture.resolveActiveInteraction(9, "minecraft:overworld", 2_100L))

            ChestMemoryCapture.recordPending(
                primaryKey = chestKey,
                secondaryPos = null,
                blockId = "minecraft:chest",
                nowMs = 3_000L,
            )
            assertNull(
                ChestMemoryCapture.resolveActiveInteraction(
                    containerId = 10,
                    dimId = "minecraft:overworld",
                    nowMs = 3_000L + ChestMemoryCapture.INTERACTION_BIND_TTL_MS + 1L,
                ),
            )
        }
    }
}
