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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat

/** The player's own state at one moment, for triggers and death prediction */
data class SelfSnapshot(
    val health: Float,
    val absorption: Float,
    val food: Int,
    val totemsHeld: Int,
    val totemsInventory: Int,
    val autoTotem: Boolean,
    val armour: Float,
    val toughness: Float,
    /** Blast protection levels over all armour pieces */
    val blastProtection: Int,
    val inLava: Boolean,
    val onFire: Boolean,
    val poison: Boolean,
    val wither: Boolean,
    val falling: Boolean,
    /** While falling: blocks fallen so far plus the air below (0 on the ground, see [DeathPredictor.fallHeight]) */
    val fallHeight: Int,
    val waterBelow: Boolean,
    val noFall: Boolean,
    val creativeOrSpectator: Boolean,
    val freeSlots: Int,
    val heldToolPercent: Int?,
    val armourPercent: Int?,
    val dimension: String,
    val y: Int,
    val inCombat: Boolean,
    val awayMs: Long,
    /** Resistance effect level (amplifier + 1); each level takes 20 % off all damage */
    val resistance: Int = 0,
    val fireResistance: Boolean = false,
    /** Protection enchantment levels over all armour pieces */
    val protection: Int = 0,
    /** Baritone is doing a fall it plans to break with a water bucket from the hotbar */
    val bucketClutch: Boolean = false,
    /** Gliding: the horizontal speed (blocks per tick) lost on hitting terrain soon at the current look, 0 when clear */
    val crashSpeed: Double = 0.0,
    /** Native curved-fall forecast: damage of what the fall lands in (lava, fire / cactus, the void), 0 when safe */
    val predictedLandingHazardDamage: Double = 0.0,
    /** What [predictedLandingHazardDamage] lands in, e.g. "lava landing" or [DeathPredictor.LANDING_VOID] */
    val predictedLandingHazardLabel: String? = null,
    /** Armour-reduced damage of in-flight projectiles whose wall-clipped paths reach the player's predicted body */
    val predictedProjectileDamage: Double = 0.0,
    /** Armour-reduced damage of primed TNT going off within 2 s, at the player's predicted position at its fuse tick */
    val predictedTntDamage: Double = 0.0,
    /** Players whose arrow is already counted in [predictedProjectileDamage] (their aiming is not counted again) */
    val inFlightArrowOwnerNames: Set<String> = emptySet(),
    /** Fall damage multiplier of the landing block (Honey/Hay = 0.2, Bed = 0.5, Slime = 0.0, default = 1.0) */
    val landingFallMultiplier: Double = DeathPredictor.FALL_MULT_DEFAULT,
    /** Synthetic empty-chunk proxy lobby (e.g. Velocity LimboAuth/queue) where falling deals no damage */
    val inVoidLimbo: Boolean = false,
)

enum class ExplosiveKind(val power: Float, val label: String) {
    CRYSTAL(6f, "End crystal"), ANCHOR(5f, "Respawn anchor"), BED(5f, "Bed"), TNT_PRIMED(4f, "Primed TNT")
}

data class Explosive(val kind: ExplosiveKind, val distance: Double)

data class Prediction(val dies: Boolean, val expectedDamage: Double, val effectiveHealth: Double, val reasons: List<String>)

/**
 * Estimates the damage the player could take in the next ~2 seconds and compares it with their
 * effective health (health + absorption + 20 per totem they will actually hold). Vanilla
 * explosion and armour maths at normal difficulty; errs towards caution.
 */
object DeathPredictor {

    /**
     * The fall the player is in: distance fallen plus air below, only while off the ground and going
     * down, once [FALL_STARTED] blocks are behind. Walking or standing next to an edge is never a fall
     * (Baritone bridges and mines at edges), nor are hops or the client briefly falling before blocks
     * arrive after a teleport; gliding with an elytra or slow falling takes no fall damage.
     */
    fun fallHeight(onGround: Boolean, fallDistance: Double, verticalSpeed: Double, airBelow: Int, gliding: Boolean): Int =
        if (onGround || gliding || verticalSpeed >= 0.0 || fallDistance < FALL_STARTED) 0 else fallDistance.toInt() + airBelow

    private const val FALL_STARTED = 4.0

    /** [SelfSnapshot.predictedLandingHazardLabel] for falling out of the world: fire resistance does not help */
    const val LANDING_VOID = "void"

    internal const val FALL_MULT_DEFAULT = 1.0
    internal const val FALL_MULT_BED = 0.5
    internal const val FALL_MULT_HAY_OR_HONEY = 0.2
    internal const val FALL_MULT_SLIME = 0.0

    internal fun fallDamageMultiplier(isSlime: Boolean, isHoneyOrHay: Boolean, isBed: Boolean): Double = when {
        isSlime -> FALL_MULT_SLIME
        isHoneyOrHay -> FALL_MULT_HAY_OR_HONEY
        isBed -> FALL_MULT_BED
        else -> FALL_MULT_DEFAULT
    }

    private const val SAFE_FALL = 3
    private const val RESISTANCE_PER_LEVEL = 0.2
    private const val MAX_RESISTANCE = 5
    private const val HOSTILE_HIT_MS = 5_000L
    private const val LAVA_DAMAGE = 16.0 // 4 every half second, two seconds
    private const val CRASH_DAMAGE_PER_SPEED = 10.0
    private const val CRASH_FREE_DAMAGE = 3.0
    private const val FIRE_DAMAGE = 2.0
    private const val EFFECT_DAMAGE = 2.0
    private const val MELEE_HIT = 9.0
    private const val MELEE_HITS = 2
    private const val MELEE_RANGE = 4.0
    private const val RANGED_HIT = 9.0

    /** Raw damage of one arrow / trident / fireball hit (before armour), shared with the native forecast */
    internal const val PROJECTILE_HIT = RANGED_HIT
    private const val RANGED_RANGE = 32.0
    private const val TOTEM_HEALTH = 20.0

    /** Running damage total plus the human-readable reason for each contribution */
    private class Tally {
        var damage = 0.0
            private set
        val reasons = ArrayList<String>()

        fun add(amount: Double, why: String) {
            if (amount <= 0.0) return
            damage += amount
            reasons += "$why: ${HudFormat.oneDecimal(amount)}"
        }
    }

    fun predict(self: SelfSnapshot, explosives: List<Explosive>, players: List<PlayerSnapshot>): Prediction {
        val effective = self.health + self.absorption + countUsableTotems(self) * TOTEM_HEALTH
        // Creative and spectator cannot die; a dead player (death screen) is not about to die again
        if (self.creativeOrSpectator || self.health <= 0f) return Prediction(false, 0.0, effective, emptyList())

        val tally = Tally()
        addEnvironment(tally, self, filterArmedExplosives(explosives, players))
        addPlayers(tally, self, players)
        val damage = tally.damage * (1.0 - RESISTANCE_PER_LEVEL * self.resistance.coerceIn(0, MAX_RESISTANCE))
        return Prediction(damage > 0.0 && damage >= effective, damage, effective, tally.reasons)
    }

    private fun addEnvironment(tally: Tally, self: SelfSnapshot, explosives: List<Explosive>) {
        for (e in explosives) {
            tally.add(
                protectFromExplosion(explosionDamage(e), self),
                "${e.kind.label} ${HudFormat.oneDecimal(e.distance)} m",
            )
        }
        if (self.fallHeight > SAFE_FALL && !self.waterBelow && !self.noFall && !self.bucketClutch && !self.inVoidLimbo) {
            val multiplier = self.landingFallMultiplier.coerceIn(0.0, FALL_MULT_DEFAULT)
            tally.add((self.fallHeight - SAFE_FALL).toDouble() * multiplier, "${self.fallHeight}-block fall")
        }
        // Flying into a wall: speed lost × 10 − 3, which armour does not reduce
        val crash = self.crashSpeed * CRASH_DAMAGE_PER_SPEED - CRASH_FREE_DAMAGE
        if (crash > 0) tally.add(crash, "crash at ${HudFormat.oneDecimal(self.crashSpeed)} blocks/tick")
        if (self.inLava && !self.fireResistance) tally.add(LAVA_DAMAGE, "lava")
        if (self.onFire && !self.inLava && !self.fireResistance) tally.add(FIRE_DAMAGE, "fire")
        addPredicted(tally, self)
        if (self.poison) tally.add(EFFECT_DAMAGE, "poison")
        if (self.wither) tally.add(EFFECT_DAMAGE, "wither")
    }

    /** Native trajectory forecasts; each is computed once in RuleSnapshots, never alongside its classic twin */
    private fun addPredicted(tally: Tally, self: SelfSnapshot) {
        tally.add(self.predictedTntDamage, "Primed TNT (predicted)")
        tally.add(self.predictedProjectileDamage, "incoming projectile")
        // Already burning in lava: the lava term above covers it; synthetic void limbo lobbies deal no void damage
        val isVoid = self.predictedLandingHazardLabel == LANDING_VOID
        val landingHurts = !self.inLava &&
            !(self.inVoidLimbo && isVoid) &&
            (!self.fireResistance || isVoid)
        if (landingHurts) {
            tally.add(self.predictedLandingHazardDamage, self.predictedLandingHazardLabel ?: "landing hazard")
        }
    }

    private fun addPlayers(tally: Tally, self: SelfSnapshot, players: List<PlayerSnapshot>) {
        for (p in players) {
            // Gear alone is no attack: they must be hitting you, coming at you or aiming at you
            val hostile = p.hitMeWithinMs?.let { it <= HOSTILE_HIT_MS } == true || Threat.approaching(p) || p.lookingAtMe
            if (Threat.level(p) < 2 || !hostile) continue
            when {
                p.holding == Held.MELEE && p.distance <= MELEE_RANGE ->
                    tally.add(protectFromHit(MELEE_HIT, self) * MELEE_HITS, "${p.name} in melee range")
                // An arrow of theirs already in flight is in predictedProjectileDamage
                p.holding == Held.RANGED && p.distance <= RANGED_RANGE && p.name !in self.inFlightArrowOwnerNames ->
                    tally.add(protectFromHit(RANGED_HIT, self), "${p.name} aiming")
            }
        }
    }

    /** Vanilla: impact (1 - d/2p) with full exposure, damage ((i² + i)/2 · 7 · 2p + 1) */
    fun explosionDamage(e: Explosive): Double {
        val radius = 2.0 * e.kind.power
        if (e.distance >= radius) return 0.0
        val impact = 1.0 - e.distance / radius
        return (impact * impact + impact) / 2.0 * 7.0 * radius + 1.0
    }

    /** Armour, then Protection (1 point per level, at most 20 points, 4 % each) */
    internal fun protectFromHit(damage: Double, self: SelfSnapshot): Double =
        applyArmourReduction(damage, self) * (1.0 - minOf(20, self.protection) * 4.0 / 100.0)

    /** Armour, then Protection and Blast Protection (2 points per level) together */
    internal fun protectFromExplosion(damage: Double, self: SelfSnapshot): Double =
        applyArmourReduction(damage, self) * (1.0 - minOf(20, self.protection + self.blastProtection * 2) * 4.0 / 100.0)
}

private const val EXPLOSIVE_TRIGGER_RANGE = 8.0

/**
 * Primed TNT goes off on its own; a crystal, bed or anchor needs someone to hit or use it, so it
 * counts only while a non-friend player is within [EXPLOSIVE_TRIGGER_RANGE] of you.
 */
private fun filterArmedExplosives(explosives: List<Explosive>, players: List<PlayerSnapshot>): List<Explosive> {
    val someoneClose = players.any { !it.friend && it.distance <= EXPLOSIVE_TRIGGER_RANGE }
    return explosives.filter { someoneClose || it.kind == ExplosiveKind.TNT_PRIMED }
}

private fun countUsableTotems(self: SelfSnapshot): Int {
    val usable = self.totemsHeld > 0 || (self.autoTotem && self.totemsInventory > 0)
    if (!usable) return 0
    return self.totemsHeld + if (self.autoTotem) self.totemsInventory else 0
}

private fun applyArmourReduction(damage: Double, self: SelfSnapshot): Double {
    val armour = self.armour.toDouble()
    val absorbed = (armour - damage / (2.0 + self.toughness / 4.0)).coerceIn(armour * 0.2, 20.0)
    return damage * (1.0 - absorbed / 25.0)
}
