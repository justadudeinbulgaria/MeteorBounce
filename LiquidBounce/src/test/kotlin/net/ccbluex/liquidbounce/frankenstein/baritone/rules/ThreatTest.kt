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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun player(
    name: String = "p", friend: Boolean = false, distance: Double = 10.0, armour: Int = 0,
    held: Held = Held.NONE, looking: Boolean = false, approach: Double = 0.0, hitMs: Long? = null,
) = PlayerSnapshot(name, friend, distance, armour, held, looking, approach, hitMs)

internal fun self(
    health: Float = 20f, absorption: Float = 0f, totemsHeld: Int = 0, totemsInventory: Int = 0, autoTotem: Boolean = false,
    armour: Float = 0f, toughness: Float = 0f, blastProt: Int = 0, inLava: Boolean = false, onFire: Boolean = false,
    fallHeight: Int = 0, waterBelow: Boolean = false, noFall: Boolean = false, creative: Boolean = false,
    freeSlots: Int = 10, tool: Int? = null, armourDurability: Int? = null, dimension: String = "minecraft:overworld",
    y: Int = 64, inCombat: Boolean = false, awayMs: Long = 0, food: Int = 20, poison: Boolean = false,
    wither: Boolean = false, falling: Boolean = false, resistance: Int = 0, fireResistance: Boolean = false,
    protection: Int = 0, bucketClutch: Boolean = false, crashSpeed: Double = 0.0,
    predictedLandingHazardDamage: Double = 0.0, predictedLandingHazardLabel: String? = null,
    predictedProjectileDamage: Double = 0.0, predictedTntDamage: Double = 0.0,
    inFlightArrowOwnerNames: Set<String> = emptySet(),
    inVoidLimbo: Boolean = false,
) = SelfSnapshot(
    health, absorption, food, totemsHeld, totemsInventory, autoTotem, armour, toughness, blastProt, inLava, onFire,
    poison, wither, falling, fallHeight, waterBelow, noFall, creative, freeSlots, tool, armourDurability, dimension, y,
    inCombat, awayMs, resistance, fireResistance, protection, bucketClutch, crashSpeed = crashSpeed,
    predictedLandingHazardDamage = predictedLandingHazardDamage,
    predictedLandingHazardLabel = predictedLandingHazardLabel,
    predictedProjectileDamage = predictedProjectileDamage,
    predictedTntDamage = predictedTntDamage,
    inFlightArrowOwnerNames = inFlightArrowOwnerNames,
    inVoidLimbo = inVoidLimbo,
)

class ThreatTest {
    @Test
    fun `an unarmed, unarmoured player is no threat`() = assertEquals(0, Threat.level(player()))

    @Test
    fun `a netherite player with crystals coming at you is the top threat`() =
        assertEquals(3, Threat.level(player(armour = 4, held = Held.CRYSTAL, looking = true, approach = 4.0)))

    @Test
    fun `friends are never a threat`() =
        assertEquals(0, Threat.level(player(friend = true, armour = 4, held = Held.CRYSTAL, hitMs = 100)))

    @Test
    fun `fighting mobs is not combat for the rules, fighting players is`() {
        // KillAura on a zombie at full health: no player involved
        assertFalse(Threat.inPlayerCombat(targetIsPlayer = false, playerHitAgoMs = null, fighting = true, nearestEnemyPlayer = null))
        assertFalse(Threat.inPlayerCombat(targetIsPlayer = false, playerHitAgoMs = 20_000, fighting = true, nearestEnemyPlayer = 40.0))
        assertTrue(Threat.inPlayerCombat(targetIsPlayer = true, playerHitAgoMs = null, fighting = true, nearestEnemyPlayer = 3.0))
        assertTrue(Threat.inPlayerCombat(targetIsPlayer = false, playerHitAgoMs = 2_000, fighting = false, nearestEnemyPlayer = null))
        assertTrue(Threat.inPlayerCombat(targetIsPlayer = false, playerHitAgoMs = null, fighting = true, nearestEnemyPlayer = 6.0))
    }
}

class DeathPredictorTest {

    @Test
    fun `a crystal two blocks away kills an unarmoured player`() {
        val p = DeathPredictor.predict(self(), listOf(Explosive(ExplosiveKind.CRYSTAL, 2.0)), listOf(player(distance = 5.0)))
        assertTrue(p.dies, "$p")
        assertTrue(p.expectedDamage > 60, "$p")
    }

    @Test
    fun `netherite with blast protection and totems survives the same crystal`() {
        val p = DeathPredictor.predict(
            self(armour = 20f, toughness = 12f, blastProt = 16, totemsHeld = 1, totemsInventory = 1),
            listOf(Explosive(ExplosiveKind.CRYSTAL, 2.0)), listOf(player(distance = 5.0)),
        )
        assertFalse(p.dies, "$p")
    }

    @Test
    fun `a crash at speed is predicted`() {
        val p = DeathPredictor.predict(self(crashSpeed = 2.5), emptyList(), emptyList())
        assertTrue(p.dies && p.reasons.any { "crash" in it }, "$p")
    }

    @Test
    fun `a slow bump is not`() {
        assertFalse(DeathPredictor.predict(self(crashSpeed = 0.4), emptyList(), emptyList()).dies)
    }

    @Test
    fun `armour does not soften a crash`() {
        assertTrue(DeathPredictor.predict(self(armour = 20f, toughness = 12f, crashSpeed = 2.5), emptyList(), emptyList()).dies)
    }

    @Test
    fun `creative and spectator never die`() {
        val p = DeathPredictor.predict(self(creative = true, health = 1f), listOf(Explosive(ExplosiveKind.CRYSTAL, 1.0)), emptyList())
        assertFalse(p.dies)
    }

    @Test
    fun `NoFall or water takes the fall damage away`() {
        assertEquals(7.0, DeathPredictor.predict(self(fallHeight = 10), emptyList(), emptyList()).expectedDamage)
        assertEquals(0.0, DeathPredictor.predict(self(fallHeight = 10, noFall = true), emptyList(), emptyList()).expectedDamage)
        assertEquals(0.0, DeathPredictor.predict(self(fallHeight = 10, waterBelow = true), emptyList(), emptyList()).expectedDamage)
    }

    @Test
    fun `with nothing dangerous around nothing is predicted`() {
        val p = DeathPredictor.predict(self(health = 2f), emptyList(), listOf(player(distance = 3.0)))
        assertEquals(0.0, p.expectedDamage)
        assertFalse(p.dies)
    }

    @Test
    fun `explosions out of range do nothing`() {
        assertEquals(0.0, DeathPredictor.predict(self(), listOf(Explosive(ExplosiveKind.TNT_PRIMED, 9.0)), emptyList()).expectedDamage)
    }

    @Test
    fun `a threatening player in melee range counts`() {
        val p = DeathPredictor.predict(self(health = 10f), emptyList(),
            listOf(player(distance = 3.0, armour = 4, held = Held.MELEE, looking = true, approach = 1.0)))
        assertTrue(p.dies, "$p")
        assertTrue(p.reasons.any { "p" in it }, "${p.reasons}")
    }

    @Test
    fun `only a real fall counts, never walking next to an edge`() {
        // On the ground next to a 64-block drop (Baritone bridging, mining at an edge)
        assertEquals(0, DeathPredictor.fallHeight(onGround = true, fallDistance = 0.0, verticalSpeed = 0.0, airBelow = 64, gliding = false))
        // Jumping up (not falling yet)
        assertEquals(0, DeathPredictor.fallHeight(onGround = false, fallDistance = 0.0, verticalSpeed = 0.4, airBelow = 2, gliding = false))
        // Falling: fallen so far plus the air below
        assertEquals(24, DeathPredictor.fallHeight(onGround = false, fallDistance = 4.0, verticalSpeed = -0.8, airBelow = 20, gliding = false))
        // The first blocks of a drop are not a fall yet: hops, and the client briefly falling before
        // blocks arrive after a teleport
        assertEquals(0, DeathPredictor.fallHeight(onGround = false, fallDistance = 1.5, verticalSpeed = -0.5, airBelow = 64, gliding = false))
        assertEquals(69, DeathPredictor.fallHeight(onGround = false, fallDistance = 5.0, verticalSpeed = -1.0, airBelow = 64, gliding = false))
        // Gliding with an elytra or slow falling takes no fall damage
        assertEquals(0, DeathPredictor.fallHeight(onGround = false, fallDistance = 30.0, verticalSpeed = -0.8, airBelow = 64, gliding = true))
    }

    @Test
    fun `a bed or anchor counts only while someone could set it off`() {
        val anchor = listOf(Explosive(ExplosiveKind.ANCHOR, 2.0))
        assertEquals(0.0, DeathPredictor.predict(self(), anchor, emptyList()).expectedDamage)
        assertEquals(0.0, DeathPredictor.predict(self(), anchor, listOf(player(friend = true, distance = 3.0))).expectedDamage)
        assertEquals(0.0, DeathPredictor.predict(self(), anchor, listOf(player(distance = 20.0))).expectedDamage)
        assertTrue(DeathPredictor.predict(self(), anchor, listOf(player(distance = 5.0))).expectedDamage > 0.0)
        // Crystals too: nobody near to hit them (End pillars, your own CrystalAura's) is no threat
        assertEquals(0.0, DeathPredictor.predict(self(), listOf(Explosive(ExplosiveKind.CRYSTAL, 2.0)), emptyList()).expectedDamage)
        assertTrue(DeathPredictor.predict(self(), listOf(Explosive(ExplosiveKind.CRYSTAL, 2.0)), listOf(player(distance = 5.0))).expectedDamage > 0.0)
    }

    @Test
    fun `resistance and fire resistance reduce what can hurt`() {
        val fall = DeathPredictor.predict(self(fallHeight = 40), emptyList(), emptyList())
        assertTrue(fall.dies)
        val resisted = DeathPredictor.predict(self(fallHeight = 40, resistance = 2), emptyList(), emptyList())
        assertEquals(fall.expectedDamage * 0.6, resisted.expectedDamage, 1e-9)
        assertEquals(0.0, DeathPredictor.predict(self(fallHeight = 140, resistance = 5), emptyList(), emptyList()).expectedDamage)
        assertEquals(0.0, DeathPredictor.predict(self(inLava = true, onFire = true, fireResistance = true), emptyList(), emptyList()).expectedDamage)
    }

    @Test
    fun `a dead player is never predicted dead again`() {
        assertFalse(DeathPredictor.predict(self(health = 0f), emptyList(), emptyList()).dies)
    }

    @Test
    fun `an armed player counts only when hostile`() {
        val idle = player(distance = 3.0, armour = 4, held = Held.MELEE)
        assertEquals(0.0, DeathPredictor.predict(self(), emptyList(), listOf(idle)).expectedDamage)
        assertTrue(DeathPredictor.predict(self(), emptyList(), listOf(idle.copy(hitMeWithinMs = 1_000))).expectedDamage > 0.0)
        assertTrue(DeathPredictor.predict(self(), emptyList(), listOf(idle.copy(approachingSpeed = 2.0))).expectedDamage > 0.0)
    }

    @Test
    fun `a planned water-bucket fall is safe`() {
        assertEquals(0.0, DeathPredictor.predict(self(fallHeight = 20, bucketClutch = true), emptyList(), emptyList()).expectedDamage)
    }

    @Test
    fun `protection reduces hits and explosions`() {
        val near = listOf(player(distance = 5.0))
        val crystal = listOf(Explosive(ExplosiveKind.CRYSTAL, 4.0))
        val bare = DeathPredictor.predict(self(armour = 10f), crystal, near).expectedDamage
        val protected = DeathPredictor.predict(self(armour = 10f, protection = 10), crystal, near).expectedDamage
        assertEquals(bare * 0.6, protected, 1e-6)
    }


    @Test
    fun `predicted landing hazard, timed TNT, and in-flight arrows avoid double counting`() {
        // 1) Curved fall into a lava pool: a 2-block fall is harmless, the landing is not (16 on 14 HP)
        val lavaFall = DeathPredictor.predict(
            self(health = 14f, falling = true, fallHeight = 2, predictedLandingHazardDamage = 16.0, predictedLandingHazardLabel = "lava landing"),
            emptyList(),
            emptyList(),
        )
        assertTrue(lavaFall.dies)
        assertTrue(lavaFall.reasons.any { it.contains("lava landing") })
        // Already in lava: the lava term covers it, the landing is not added again
        val alreadyIn = DeathPredictor.predict(
            self(health = 40f, inLava = true, predictedLandingHazardDamage = 16.0, predictedLandingHazardLabel = "lava landing"),
            emptyList(), emptyList(),
        )
        assertEquals(16.0, alreadyIn.expectedDamage, 1e-6)
        // Fire resistance ignores a lava landing but never the void
        assertEquals(
            0.0,
            DeathPredictor.predict(
                self(fireResistance = true, predictedLandingHazardDamage = 16.0, predictedLandingHazardLabel = "lava landing"),
                emptyList(), emptyList(),
            ).expectedDamage,
            1e-6,
        )
        assertTrue(
            DeathPredictor.predict(
                self(fireResistance = true, predictedLandingHazardDamage = 1000.0, predictedLandingHazardLabel = "void"),
                emptyList(), emptyList(),
            ).dies,
        )

        // 2) Review Focus #5: an archer whose arrow is already in flight is counted once (the arrow), not twice
        val archer = PlayerSnapshot(
            name = "Sniper", friend = false, distance = 15.0,
            armourTier = 3, holding = Held.RANGED, lookingAtMe = true,
            approachingSpeed = 0.0, hitMeWithinMs = null,
        )
        val aimingOnly = DeathPredictor.predict(self(health = 20f), emptyList(), listOf(archer))
        assertEquals(9.0, aimingOnly.expectedDamage, 0.01)
        val withArrowInFlight = DeathPredictor.predict(
            self(health = 20f, predictedProjectileDamage = 9.0, inFlightArrowOwnerNames = setOf("Sniper")),
            emptyList(),
            listOf(archer),
        )
        assertEquals(9.0, withArrowInFlight.expectedDamage, 0.01)
        assertTrue(withArrowInFlight.reasons.any { it.contains("incoming projectile") })

        // 3) Timed TNT damage predicted at t = fuse counts without anyone nearby
        val timedTnt = DeathPredictor.predict(self(health = 12f, predictedTntDamage = 15.0), emptyList(), emptyList())
        assertTrue(timedTnt.dies)
        assertTrue(timedTnt.reasons.any { it.contains("Primed TNT") })
    }

    @Test
    fun `synthetic void limbo suppresses false fall and void disconnects without hiding real combat`() {
        val limboFall = DeathPredictor.predict(
            self(
                fallHeight = 137,
                predictedLandingHazardDamage = 1000.0,
                predictedLandingHazardLabel = DeathPredictor.LANDING_VOID,
                inVoidLimbo = true,
            ),
            emptyList(),
            emptyList(),
        )
        assertFalse(limboFall.dies, "$limboFall")
        assertEquals(0.0, limboFall.expectedDamage, 1e-6)

        // Outside a synthetic limbo, the exact same fall/void still triggers imminent death
        val realVoid = DeathPredictor.predict(
            self(
                fallHeight = 137,
                predictedLandingHazardDamage = 1000.0,
                predictedLandingHazardLabel = DeathPredictor.LANDING_VOID,
                inVoidLimbo = false,
            ),
            emptyList(),
            emptyList(),
        )
        assertTrue(realVoid.dies, "$realVoid")

        // Real TNT/combat threats are still evaluated even if chunks are empty
        val realAttack = DeathPredictor.predict(
            self(health = 10f, predictedTntDamage = 15.0, inVoidLimbo = true),
            emptyList(),
            emptyList(),
        )
        assertTrue(realAttack.dies, "$realAttack")
    }

    @Test
    fun `void limbo state clears immediately on terrain, ground contact, or first tick of damage`() {
        val state = VoidLimboState()
        // Fresh join in empty Velocity LimboAuth lobby: never touched ground, never damaged
        state.observe(onGround = false, health = 20f, hurtTime = 0)
        assertTrue(state.isVoidLimbo(allNearbyChunksEmpty = true))
        // Any non-air chunk nearby immediately means a real world
        assertFalse(state.isVoidLimbo(allNearbyChunksEmpty = false))

        // Walking off an End or Skyblock island: prior ground contact disables limbo guard permanently
        val endJump = VoidLimboState()
        endJump.observe(onGround = true, health = 20f, hurtTime = 0)
        endJump.observe(onGround = false, health = 20f, hurtTime = 0)
        assertFalse(endJump.isVoidLimbo(allNearbyChunksEmpty = true))

        // AuthMe handoff: a single transient tick of void damage at high HP (20 -> 16) does NOT
        // immediately kick before the spawn teleport arrives, while a 2nd hit (16 -> 12) or low HP
        // (<= 8) clears the limbo guard with plenty of health to spare
        val midVoidLogin = VoidLimboState()
        midVoidLogin.observe(onGround = false, health = 20f, hurtTime = 0)
        assertTrue(midVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))
        midVoidLogin.observe(onGround = false, health = 16f, hurtTime = 10)
        assertTrue(midVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))
        midVoidLogin.observe(onGround = false, health = 16f, hurtTime = 5)
        assertTrue(midVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))
        midVoidLogin.observe(onGround = false, health = 12f, hurtTime = 10)
        assertFalse(midVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))

        // Low-HP mid-void login clears immediately on the very first damage tick
        val lowHpVoidLogin = VoidLimboState()
        lowHpVoidLogin.observe(onGround = false, health = 10f, hurtTime = 0)
        lowHpVoidLogin.observe(onGround = false, health = 6f, hurtTime = 10)
        assertFalse(lowHpVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))

        // World switch resets state cleanly for a subsequent limbo lobby
        midVoidLogin.reset()
        midVoidLogin.observe(onGround = false, health = 20f, hurtTime = 0)
        assertTrue(midVoidLogin.isVoidLimbo(allNearbyChunksEmpty = true))
    }

}
