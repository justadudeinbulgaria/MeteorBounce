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

package net.ccbluex.liquidbounce.frankenstein.smart

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor.Resource
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResourceLeaseArbiterTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @AfterEach
    fun clearGlobalLeases() {
        ConflictMonitor.leases.clearAll()
    }

    @Test
    fun `acquire holderOf activeLeases and owner-scoped release work`() {
        val arbiter = ResourceLeaseArbiter()
        assertTrue(
            arbiter.acquire(
                resource = Resource.HOTBAR,
                owner = "SmartUtility:AutoTool",
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "mining",
                ttlTicks = 4,
                nowTick = 10L,
            ),
        )

        val held = arbiter.holderOf(Resource.HOTBAR, nowTick = 10L)
        assertNotNull(held)
        assertEquals("SmartUtility:AutoTool", held.owner)
        assertEquals(LeasePriority.UTILITY_ASSIST, held.priority)
        assertEquals(10L, held.acquiredTick)
        assertEquals(14L, held.expiresAtTick)
        assertEquals(listOf(held), arbiter.activeLeases(nowTick = 10L))

        assertFalse(arbiter.release(Resource.HOTBAR, "OtherModule"))
        assertNotNull(arbiter.holderOf(Resource.HOTBAR, nowTick = 10L))

        assertTrue(arbiter.release(Resource.HOTBAR, "SmartUtility:AutoTool"))
        assertNull(arbiter.holderOf(Resource.HOTBAR, nowTick = 10L))
        assertTrue(arbiter.activeLeases(nowTick = 10L).isEmpty())
    }

    @Test
    fun `lower and equal priority rivals are blocked without oscillation`() {
        val arbiter = ResourceLeaseArbiter()
        assertTrue(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "Tungsten",
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "pathing",
                ttlTicks = 5,
                nowTick = 1L,
            ),
        )

        assertTrue(arbiter.isBlockedFor(Resource.MOVEMENT, "SmartUtility:SafeWalk", LeasePriority.UTILITY_ASSIST, 1L))
        assertFalse(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "SmartUtility:SafeWalk",
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "edge",
                ttlTicks = 3,
                nowTick = 1L,
            ),
        )

        assertTrue(arbiter.isBlockedFor(Resource.MOVEMENT, "BoatPilot", LeasePriority.AUTONOMOUS_ACTION, 1L))
        assertFalse(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "BoatPilot",
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "boat",
                ttlTicks = 3,
                nowTick = 1L,
            ),
        )
        assertEquals(0L, arbiter.totalPreemptions)
        assertEquals("Tungsten", arbiter.holderOf(Resource.MOVEMENT, 1L)?.owner)
    }

    @Test
    fun `same owner renews without preemption and strict higher priority preempts`() {
        val arbiter = ResourceLeaseArbiter()
        assertTrue(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "Tungsten",
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "pathing",
                ttlTicks = 5,
                nowTick = 1L,
            ),
        )

        assertFalse(arbiter.isBlockedFor(Resource.MOVEMENT, "Tungsten", LeasePriority.AUTONOMOUS_ACTION, 2L))
        assertTrue(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "Tungsten",
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "renewed",
                ttlTicks = 5,
                nowTick = 2L,
            ),
        )
        assertEquals(0L, arbiter.totalPreemptions)
        assertEquals(7L, arbiter.holderOf(Resource.MOVEMENT, 2L)?.expiresAtTick)

        assertFalse(arbiter.isBlockedFor(Resource.MOVEMENT, "SurvivalSupervisor", LeasePriority.EMERGENCY_SURVIVAL, 2L))
        assertTrue(
            arbiter.acquire(
                resource = Resource.MOVEMENT,
                owner = "SurvivalSupervisor",
                priority = LeasePriority.EMERGENCY_SURVIVAL,
                reason = "lava escape",
                ttlTicks = 4,
                nowTick = 2L,
            ),
        )
        assertEquals(1L, arbiter.totalPreemptions)
        assertEquals("SurvivalSupervisor", arbiter.holderOf(Resource.MOVEMENT, 2L)?.owner)
        assertTrue(arbiter.isBlockedFor(Resource.MOVEMENT, LeasePriority.COMBAT_DEFENSE, 2L))
    }

    @Test
    fun `acquireAll is strictly atomic and rolls back completely if any resource is blocked`() {
        val arbiter = ResourceLeaseArbiter()
        arbiter.acquire(
            resource = Resource.HOTBAR,
            owner = "SurvivalSupervisor",
            priority = LeasePriority.EMERGENCY_SURVIVAL,
            reason = "totem",
            ttlTicks = 5,
            nowTick = 10L,
        )
        arbiter.acquire(
            resource = Resource.MOVEMENT,
            owner = "BackgroundHelper",
            priority = LeasePriority.BACKGROUND,
            reason = "idle",
            ttlTicks = 5,
            nowTick = 10L,
        )

        val granted = arbiter.acquireAll(
            resources = listOf(Resource.MOVEMENT, Resource.ROTATION, Resource.HOTBAR),
            owner = "Tungsten",
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = "block step",
            ttlTicks = 4,
            nowTick = 10L,
        )
        assertFalse(granted)
        assertEquals("BackgroundHelper", arbiter.holderOf(Resource.MOVEMENT, 10L)?.owner)
        assertNull(arbiter.holderOf(Resource.ROTATION, 10L))
        assertEquals("SurvivalSupervisor", arbiter.holderOf(Resource.HOTBAR, 10L)?.owner)
        assertEquals(0L, arbiter.totalPreemptions)

        assertTrue(arbiter.release(Resource.HOTBAR, "SurvivalSupervisor"))
        val retry = arbiter.acquireAll(
            resources = setOf(Resource.MOVEMENT, Resource.ROTATION, Resource.HOTBAR),
            owner = "Tungsten",
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = "block step",
            ttlTicks = 4,
            nowTick = 10L,
        )
        assertTrue(retry)
        assertEquals(1L, arbiter.totalPreemptions)
        assertEquals(3, arbiter.activeLeases(10L).size)
        assertTrue(arbiter.activeLeases(10L).all { it.owner == "Tungsten" })
    }

    @Test
    fun `ttl is clamped to 1 through 20 ticks and expires via pruneExpired and advanceTick`() {
        val arbiter = ResourceLeaseArbiter()
        assertTrue(
            arbiter.acquire(
                resource = Resource.INTERACTION,
                owner = "ZeroTtl",
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "fastplace",
                ttlTicks = 0,
                nowTick = 5L,
            ),
        )
        assertEquals(6L, arbiter.holderOf(Resource.INTERACTION, 5L)?.expiresAtTick)

        assertTrue(
            arbiter.acquire(
                resource = Resource.ROTATION,
                owner = "HugeTtl",
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "look",
                ttlTicks = 999,
                nowTick = 5L,
            ),
        )
        assertEquals(25L, arbiter.holderOf(Resource.ROTATION, 5L)?.expiresAtTick)

        assertEquals(6L, arbiter.advanceTick())
        assertNull(arbiter.holderOf(Resource.INTERACTION))
        assertNotNull(arbiter.holderOf(Resource.ROTATION))

        assertEquals(1, arbiter.pruneExpired(25L))
        assertTrue(arbiter.activeLeases().isEmpty())
    }

    @Test
    fun `releaseOwner and clearAll clean up targeted or all leases`() {
        val arbiter = ResourceLeaseArbiter()
        arbiter.acquireAll(
            resources = listOf(Resource.MOVEMENT, Resource.ROTATION),
            owner = "BoatPilot",
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = "ride",
            ttlTicks = 5,
            nowTick = 1L,
        )
        arbiter.acquire(
            resource = Resource.INTERACTION,
            owner = "SmartUtility:FastPlace",
            priority = LeasePriority.UTILITY_ASSIST,
            reason = "build",
            ttlTicks = 5,
            nowTick = 1L,
        )

        assertEquals(2, arbiter.releaseOwner("BoatPilot"))
        assertNull(arbiter.holderOf(Resource.MOVEMENT, 1L))
        assertNull(arbiter.holderOf(Resource.ROTATION, 1L))
        assertNotNull(arbiter.holderOf(Resource.INTERACTION, 1L))

        arbiter.clearAll()
        assertTrue(arbiter.activeLeases(1L).isEmpty())
    }

    @Test
    fun `ConflictMonitor exposes INTERACTION and cleans leases on toggle off and world change`() {
        assertTrue(Resource.INTERACTION in Resource.entries)
        assertTrue(Resource.INTERACTION in RESOURCE_CLAIMS)
        assertTrue(RESOURCE_CLAIMS.getValue(Resource.INTERACTION).isEmpty())

        assertTrue(
            ConflictMonitor.leases.acquire(
                resource = Resource.INTERACTION,
                owner = "TestModuleA",
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "testA",
                ttlTicks = 10,
            ),
        )
        assertTrue(
            ConflictMonitor.leases.acquire(
                resource = Resource.MOVEMENT,
                owner = "TestModuleB",
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "testB",
                ttlTicks = 10,
            ),
        )

        // Enabling does not release; disabling releases only the toggled module's leases
        EventManager.callEvent(ModuleToggleEvent("TestModuleA", hidden = false, enabled = true))
        assertEquals("TestModuleA", ConflictMonitor.leases.holderOf(Resource.INTERACTION)?.owner)

        EventManager.callEvent(ModuleToggleEvent("TestModuleA", hidden = false, enabled = false))
        assertNull(ConflictMonitor.leases.holderOf(Resource.INTERACTION))
        assertEquals("TestModuleB", ConflictMonitor.leases.holderOf(Resource.MOVEMENT)?.owner)

        // WorldChangeEvent clears all remaining leases
        EventManager.callEvent(WorldChangeEvent(null))
        assertTrue(ConflictMonitor.leases.activeLeases().isEmpty())
    }

    @Test
    fun `concurrent lease operations remain thread safe without exceptions`() {
        val arbiter = ResourceLeaseArbiter()
        val threads = 4
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        val priorities = LeasePriority.entries
        val resources = Resource.entries

        try {
            for (worker in 0 until threads) {
                pool.execute {
                    try {
                        start.await()
                        val owner = "Worker$worker"
                        for (i in 0 until 200) {
                            val res = resources[(i + worker) % resources.size]
                            val prio = priorities[(i + worker) % priorities.size]
                            arbiter.acquire(
                                resource = res,
                                owner = owner,
                                priority = prio,
                                reason = "work",
                                ttlTicks = 3,
                            )
                            arbiter.acquireAll(
                                resources = listOf(Resource.MOVEMENT, Resource.ROTATION),
                                owner = owner,
                                priority = prio,
                                reason = "pair",
                                ttlTicks = 2,
                            )
                            arbiter.isBlockedFor(res, owner, prio)
                            arbiter.holderOf(res)
                            arbiter.activeLeases()
                            arbiter.advanceTick()
                            arbiter.releaseOwner(owner)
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
            assertNull(failure.get())
            arbiter.clearAll()
            assertTrue(arbiter.activeLeases().isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }
}
