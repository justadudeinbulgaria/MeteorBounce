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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.FoundZone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.HazardKind
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneSource
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.tags.ItemTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How a highlighted entity is drawn. */
internal enum class HighlightTone { PLAYER, THREAT_PLAYER, HOSTILE, PROJECTILE }

/** One entity to outline; [label] is drawn over players only. */
internal data class Mark(val entityId: Int, val tone: HighlightTone, val label: String?)

/**
 * What the cruise highlights in the world, and the nearest threat for the card. Cruise's own pass over
 * the entities and the known zones: it keeps nothing between scans but the travel heading and reads no other feature's
 * threat list. [CruiseHighlightRenderer] runs the scan and draws the result.
 */
internal object CruiseHighlights {

    /** A stranger this close is a threat whatever they hold. */
    const val THREAT_RADIUS = 16.0

    private const val AHEAD_DEGREES = 60.0
    private const val FULL_TURN = 360.0

    /** Slower than this (blocks per tick) a projectile is at rest: an arrow stuck in the ground. */
    private const val MIN_PROJECTILE_SPEED = 0.05

    /** A projectile counts when it flies within 60° of the line to the player. */
    private const val INCOMING_COSINE = 0.5

    private val HAZARD_KINDS = setOf(HazardKind.LAVA, HazardKind.DROP, HazardKind.TRAP)

    /** The id prefix of a zone made by `RuleEngine.markZone`. */
    private const val MARKED_ID_PREFIX = "marked-"

    @Volatile
    var marks: List<Mark> = emptyList()
        private set

    /** The zones in range, for the renderer. */
    @Volatile
    var zones: List<Zone> = emptyList()
        private set

    /** The card's nearest-threat row; null while nothing threatens. */
    @Volatile
    var nearest: String? = null
        private set

    /** Game thread only, like [scan] and [clear]. */
    private val travel = TravelHeading()

    /** The tone of another player [distance] blocks away; null beyond [range]. A friend is never a threat. */
    fun playerTone(distance: Double, friend: Boolean, armed: Boolean, range: Double): HighlightTone? = when {
        distance > range -> null
        friend -> HighlightTone.PLAYER
        distance <= THREAT_RADIUS || armed -> HighlightTone.THREAT_PLAYER
        else -> HighlightTone.PLAYER
    }

    /** [dx], [dy], [dz]: where the projectile is, seen from the player; [vx], [vy], [vz]: its velocity. */
    fun isIncoming(dx: Double, dy: Double, dz: Double, vx: Double, vy: Double, vz: Double): Boolean {
        val speed = sqrt(vx * vx + vy * vy + vz * vz)
        val distance = sqrt(dx * dx + dy * dy + dz * dz)
        if (speed < MIN_PROJECTILE_SPEED || distance == 0.0) return false
        val closing = -(dx * vx + dy * vy + dz * vz)
        return closing > INCOMING_COSINE * speed * distance
    }

    /**
     * The nearest of [candidates] (name and distance) as the card shows it; [aheadOf] tells whether the
     * candidate at an index lies in the way.
     */
    fun nearestLabel(candidates: List<Pair<String, Double>>, aheadOf: (Int) -> Boolean): String? {
        val index = candidates.indices.minByOrNull { candidates[it].second } ?: return null
        val (name, distance) = candidates[index]
        return "$name ${distance.roundToInt()} m" + if (aheadOf(index)) " ahead" else ""
    }

    /**
     * The zones cruise shows and names: the lava, drop and trap zones among [found] and the active
     * profile's own [profileZones], each with its name for the nearest-threat row. None while the rules'
     * zones group is off ([zonesOn]): routing ignores every zone then. The zones the rule engine marks
     * around a threat are left out: they are not the profile's, and the one around a close player would
     * put "Zone 0 m" in front of that player.
     */
    fun zoneCandidates(found: List<FoundZone>, profileZones: List<Zone>, zonesOn: Boolean): List<Pair<Zone, String>> {
        if (!zonesOn) return emptyList()
        val hazards = found.filter { it.kind in HAZARD_KINDS }
            .map { it.zone to it.kind.name.lowercase().replaceFirstChar(Char::uppercase) }
        val own = profileZones.filter { it.source == ZoneSource.USER && !it.id.startsWith(MARKED_ID_PREFIX) }
            .map { it to if (it.mode == ZoneMode.FORBID) "Forbidden zone" else "Zone" }
        return hazards + own
    }

    /** True when the point [dx], [dz] blocks from the player lies within 60° of [yaw], the way the player goes. */
    fun isAhead(dx: Double, dz: Double, yaw: Float): Boolean {
        if (dx == 0.0 && dz == 0.0) return false
        val off = ((bearing(dx, dz) - yaw) % FULL_TURN + FULL_TURN + FULL_TURN / 2) % FULL_TURN - FULL_TURN / 2
        return abs(off) <= AHEAD_DEGREES
    }

    /** The yaw, in degrees, that looks along [dx], [dz]: 0 along +Z, growing clockwise seen from above, toward -X. */
    fun bearing(dx: Double, dz: Double): Double = Math.toDegrees(atan2(-dx, dz))

    /** Reads the world once. Game thread only. */
    fun scan() {
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            clear()
            return
        }
        val pass = HighlightScan(player, CruiseSettings.highlightRange.toDouble())
        pass.entities(level)
        zones = pass.zones()
        marks = pass.marks
        val threats = pass.threats
        // The move of the last tick, so a ride in a boat counts as well
        val heading = travel.update(player.x - player.xo, player.z - player.zo, player.yRot)
        nearest = nearestLabel(threats.map { it.name to it.distance }) { i ->
            isAhead(threats[i].dx, threats[i].dz, heading)
        }
    }

    fun clear() {
        marks = emptyList()
        zones = emptyList()
        nearest = null
        travel.clear()
    }
}

/**
 * The yaw the player travels along, from one scan to the next: the direction of the horizontal motion.
 * The body need not look that way: Baritone's free look moves the player without turning it, and a
 * sneak-back bridge moves it backwards. The last heading is kept through short stops (a block to break
 * or place), so "ahead" does not jump to the body yaw and back on every slow tick; the body yaw stands
 * in only while no heading is known: before the first move and after [REST_SCANS] slow scans.
 */
internal class TravelHeading {

    private var last: Float? = null
    private var slowScans = 0

    /** [vx], [vz]: the horizontal move of the last tick, in blocks. Called once per scan. */
    fun update(vx: Double, vz: Double, bodyYaw: Float): Float {
        val speedSquared = vx * vx + vz * vz
        if (speedSquared > TRAVEL_SPEED * TRAVEL_SPEED) {
            slowScans = 0
            return CruiseHighlights.bearing(vx, vz).toFloat().also { last = it }
        }
        val kept = last
        if (kept != null && slowScans < REST_SCANS) {
            slowScans++
            return kept
        }
        last = null
        // Slow but steady, as when sneaking over soul sand: the motion still tells the way
        return if (speedSquared > MIN_SPEED * MIN_SPEED) CruiseHighlights.bearing(vx, vz).toFloat() else bodyYaw
    }

    fun clear() {
        last = null
        slowScans = 0
    }

    private companion object {
        /** Faster than this (blocks per tick, 1 m/s) the motion is the travel heading and is remembered. */
        const val TRAVEL_SPEED = 0.05

        /** Slower than this (blocks per tick) the motion says nothing: standing, or drifting a hair. */
        const val MIN_SPEED = 0.02

        /** Scans a remembered heading outlives: two seconds at one scan in five ticks. */
        const val REST_SCANS = 8
    }
}

/** A candidate for the nearest-threat row; [dx], [dz]: where it is, seen from the player. */
private class Threat(val name: String, val distance: Double, val dx: Double, val dz: Double)

/** One pass over the entities and the zones around [player], within [range] blocks. */
private class HighlightScan(private val player: LocalPlayer, private val range: Double) {

    val marks = ArrayList<Mark>()
    val threats = ArrayList<Threat>()

    fun entities(level: ClientLevel) {
        for (entity in level.entitiesForRendering()) {
            if (entity === player) continue
            val distance = entity.distanceTo(player).toDouble()
            if (distance > range) continue
            when (entity) {
                is Player -> player(entity, distance)
                is Enemy -> {
                    marks += Mark(entity.id, HighlightTone.HOSTILE, null)
                    threats += threat(entity.type.description.string, entity, distance)
                }

                is Projectile -> projectile(entity)
            }
        }
    }

    private fun player(other: Player, distance: Double) {
        val tone = CruiseHighlights.playerTone(distance, FriendManager.isFriend(other), armed(other.mainHandItem), range)
            ?: return
        val name = other.gameProfile.name
        marks += Mark(other.id, tone, "$name ${distance.roundToInt()} m")
        if (tone == HighlightTone.THREAT_PLAYER) {
            threats += threat("Player $name", other, distance)
        }
    }

    /** The user's own projectiles and firework rockets (the elytra boost) are not threats. */
    private fun projectile(projectile: Projectile) {
        if (projectile is FireworkRocketEntity || projectile.owner === player) return
        val v = projectile.deltaMovement
        val incoming = CruiseHighlights.isIncoming(
            projectile.x - player.x, projectile.y - player.y, projectile.z - player.z, v.x, v.y, v.z,
        )
        if (incoming) {
            marks += Mark(projectile.id, HighlightTone.PROJECTILE, null)
        }
    }

    private fun threat(name: String, entity: Entity, distance: Double) =
        Threat(name, distance, entity.x - player.x, entity.z - player.z)

    /** The zone candidates of this dimension in range; each one shown also joins [threats]. */
    fun zones(): List<Zone> {
        val dimension = RulesService.dimension
        val candidates = CruiseHighlights.zoneCandidates(
            EvaluationService.latest?.zones.orEmpty(),
            RulesService.activeProfile.rules.zones,
            RulesService.groups.zones,
        )
        val shown = ArrayList<Zone>()
        for ((zone, name) in candidates) {
            if (!zone.enabled || zone.dimension != dimension) continue
            // The nearest point of the box; all three are zero while the player stands in it
            val dx = player.x.coerceIn(zone.minX.toDouble(), zone.maxX + 1.0) - player.x
            val dy = player.y.coerceIn(zone.minY.toDouble(), zone.maxY + 1.0) - player.y
            val dz = player.z.coerceIn(zone.minZ.toDouble(), zone.maxZ + 1.0) - player.z
            val distance = sqrt(dx * dx + dy * dy + dz * dz)
            if (distance > range) continue
            shown += zone
            threats += Threat(name, distance, dx, dz)
        }
        return shown
    }

    private fun armed(stack: ItemStack): Boolean =
        stack.`is`(ItemTags.SWORDS) || stack.`is`(ItemTags.AXES) || stack.`is`(Items.TRIDENT) ||
            stack.`is`(Items.MACE) || stack.`is`(Items.BOW) || stack.`is`(Items.CROSSBOW)
}
