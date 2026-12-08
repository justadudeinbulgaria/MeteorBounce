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

import java.util.EnumMap

/**
 * Priority tiers for short-lived exclusive resource leases in [ResourceLeaseArbiter].
 * Strict higher [rank] preempts; equal or lower [rank] yields to prevent per-tick oscillation.
 */
enum class LeasePriority(val rank: Int) {
    BACKGROUND(10),
    UTILITY_ASSIST(20),
    AUTONOMOUS_ACTION(30),
    COMBAT_DEFENSE(40),
    EMERGENCY_SURVIVAL(50),
}

/** An active short-lived lease granting [owner] exclusive control over [resource]. */
data class ResourceLease(
    val resource: ConflictMonitor.Resource,
    val owner: String,
    val priority: LeasePriority,
    val reason: String,
    val acquiredTick: Long,
    val expiresAtTick: Long,
)

/**
 * Thread-safe, TTL-bounded priority resource lease arbiter backing [ConflictMonitor.leases].
 *
 * Every lease expires automatically after `ttlTicks` (clamped to `1..20`), so a crashing or
 * forgotten caller can never lock a resource indefinitely.
 */
@Suppress("TooManyFunctions")
class ResourceLeaseArbiter {

    companion object {
        const val MIN_TTL_TICKS = 1
        const val MAX_TTL_TICKS = 20
        const val DEFAULT_TTL_TICKS = 3
    }

    private val lock = Any()
    private val leases = EnumMap<ConflictMonitor.Resource, ResourceLease>(ConflictMonitor.Resource::class.java)
    private var tick: Long = 0L
    private var preemptions: Long = 0L

    val currentTick: Long
        get() = synchronized(lock) { tick }

    val totalPreemptions: Long
        get() = synchronized(lock) { preemptions }

    /** Advances the internal tick counter by 1 and prunes all expired leases. */
    fun advanceTick(): Long = synchronized(lock) {
        tick++
        pruneExpiredLocked(tick)
        tick
    }

    /**
     * Attempts to acquire or renew [resource] for [owner] at [priority].
     * Returns `true` if granted or renewed, `false` if held by another owner with `>= priority`.
     */
    fun acquire(
        resource: ConflictMonitor.Resource,
        owner: String,
        priority: LeasePriority,
        reason: String = "",
        ttlTicks: Int = DEFAULT_TTL_TICKS,
        nowTick: Long? = null,
    ): Boolean = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        pruneExpiredLocked(effectiveTick)
        if (!canAcquireLocked(resource, owner, priority, effectiveTick)) {
            return@synchronized false
        }
        grantLocked(
            resource = resource,
            owner = owner,
            priority = priority,
            reason = reason,
            ttlTicks = ttlTicks,
            effectiveTick = effectiveTick,
        )
        true
    }

    /**
     * Atomically acquires every resource in [resources], or acquires none if any single resource
     * is blocked by another owner with `>= priority`.
     */
    fun acquireAll(
        resources: Collection<ConflictMonitor.Resource>,
        owner: String,
        priority: LeasePriority,
        reason: String = "",
        ttlTicks: Int = DEFAULT_TTL_TICKS,
        nowTick: Long? = null,
    ): Boolean {
        if (resources.isEmpty()) return true
        val unique = if (resources is Set<ConflictMonitor.Resource>) resources else resources.toSet()
        return synchronized(lock) {
            val effectiveTick = resolveTickLocked(nowTick)
            pruneExpiredLocked(effectiveTick)
            val allAvailable = unique.all { canAcquireLocked(it, owner, priority, effectiveTick) }
            if (!allAvailable) {
                return@synchronized false
            }
            for (resource in unique) {
                grantLocked(
                    resource = resource,
                    owner = owner,
                    priority = priority,
                    reason = reason,
                    ttlTicks = ttlTicks,
                    effectiveTick = effectiveTick,
                )
            }
            true
        }
    }

    /** Releases [resource] only if currently held by [owner]. */
    fun release(resource: ConflictMonitor.Resource, owner: String): Boolean = synchronized(lock) {
        val existing = leases[resource] ?: return@synchronized false
        if (existing.owner != owner) return@synchronized false
        leases.remove(resource)
        true
    }

    /** Releases all leases held by [owner] and returns the number removed. */
    fun releaseOwner(owner: String): Int = synchronized(lock) {
        var removed = 0
        val iterator = leases.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.owner == owner) {
                iterator.remove()
                removed++
            }
        }
        removed
    }

    /** Returns `true` if [resource] is held by another owner whose priority is `>= priority`. */
    fun isBlockedFor(
        resource: ConflictMonitor.Resource,
        owner: String,
        priority: LeasePriority,
        nowTick: Long? = null,
    ): Boolean = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        !canAcquireLocked(resource, owner, priority, effectiveTick)
    }

    /** Returns `true` if [resource] is held by any owner whose priority is `>= priority`. */
    fun isBlockedFor(
        resource: ConflictMonitor.Resource,
        priority: LeasePriority,
        nowTick: Long? = null,
    ): Boolean = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        val existing = activeLeaseLocked(resource, effectiveTick) ?: return@synchronized false
        existing.priority.rank >= priority.rank
    }

    /** Returns the active lease for [resource], or `null` if free or expired. */
    fun holderOf(resource: ConflictMonitor.Resource, nowTick: Long? = null): ResourceLease? = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        activeLeaseLocked(resource, effectiveTick)
    }

    /** Returns an immutable snapshot of all active leases ordered by resource. */
    fun activeLeases(nowTick: Long? = null): List<ResourceLease> = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        pruneExpiredLocked(effectiveTick)
        leases.values.sortedBy { it.resource.ordinal }
    }

    /** Removes all leases whose `expiresAtTick <= nowTick` and returns the count removed. */
    fun pruneExpired(nowTick: Long? = null): Int = synchronized(lock) {
        val effectiveTick = resolveTickLocked(nowTick)
        pruneExpiredLocked(effectiveTick)
    }

    /** Clears all active leases immediately (e.g. on world change or disconnect). */
    fun clearAll() = synchronized(lock) {
        leases.clear()
    }

    private fun resolveTickLocked(nowTick: Long?): Long {
        if (nowTick == null) return tick
        if (nowTick > tick) tick = nowTick
        return nowTick
    }

    private fun activeLeaseLocked(resource: ConflictMonitor.Resource, effectiveTick: Long): ResourceLease? {
        val existing = leases[resource] ?: return null
        if (existing.expiresAtTick <= effectiveTick) {
            leases.remove(resource)
            return null
        }
        return existing
    }

    private fun canAcquireLocked(
        resource: ConflictMonitor.Resource,
        owner: String,
        priority: LeasePriority,
        effectiveTick: Long,
    ): Boolean {
        val existing = activeLeaseLocked(resource, effectiveTick) ?: return true
        return existing.owner == owner || priority.rank > existing.priority.rank
    }

    private fun grantLocked(
        resource: ConflictMonitor.Resource,
        owner: String,
        priority: LeasePriority,
        reason: String,
        ttlTicks: Int,
        effectiveTick: Long,
    ) {
        val existing = activeLeaseLocked(resource, effectiveTick)
        if (existing != null && existing.owner != owner) {
            preemptions++
        }
        val clampedTtl = ttlTicks.coerceIn(MIN_TTL_TICKS, MAX_TTL_TICKS)
        leases[resource] = ResourceLease(
            resource = resource,
            owner = owner,
            priority = priority,
            reason = reason,
            acquiredTick = effectiveTick,
            expiresAtTick = effectiveTick + clampedTtl,
        )
    }

    private fun pruneExpiredLocked(effectiveTick: Long): Int {
        var removed = 0
        val iterator = leases.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAtTick <= effectiveTick) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }
}
