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

import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.FlightController
import net.ccbluex.liquidbounce.frankenstein.elytra.FlightParams
import net.ccbluex.liquidbounce.frankenstein.elytra.FlightState
import net.ccbluex.liquidbounce.frankenstein.elytra.Phase
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotItems
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotWorld
import net.ccbluex.liquidbounce.frankenstein.elytra.V3
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Turns the game into the plain snapshots triggers and death prediction work on (game thread).
 * Keeps the little history needed for approach speeds and hits.
 */
internal class RuleSnapshots {

    private val lastDistance = HashMap<String, Pair<Long, Double>>()
    private val lastHitBy = HashMap<String, Long>()
    var lastHitMs: Long? = null
        private set
    private var lastHurtTime = 0
    private val nativeForecast = NativeThreatForecast()

    internal companion object {
        const val PLAYER_RANGE = 64.0
        const val MOB_RANGE = 32.0
        const val CRYSTAL_RANGE = 12.0
        const val BLOCK_EXPLOSIVE_RANGE = 6
        const val LOOK_ANGLE_DEGREES = 15.0
        const val FALL_SCAN = 64
        val MELEE = setOf("sword", "_axe", "mace", "trident")

        fun quickThreatLevel(other: Player, self: Player, friend: Boolean): Int {
            if (friend) return 0
            val prevDist = sqrt(
                (self.xo - other.xo).let { it * it } +
                    (self.yo - other.yo).let { it * it } +
                    (self.zo - other.zo).let { it * it }
            )
            val currDist = other.distanceTo(self).toDouble()
            val approachBps = ((prevDist - currDist) * 20.0).takeIf { it.isFinite() } ?: 0.0
            val hitRecent = self.lastHurtByMob === other && self.hurtTime > 0
            return Threat.level(
                PlayerSnapshot(
                    name = other.gameProfile.name,
                    friend = false,
                    distance = currDist,
                    armourTier = chestArmourTier(other.getItemBySlot(EquipmentSlot.CHEST)),
                    holding = heldItemKind(other.mainHandItem),
                    lookingAtMe = isLookingAt(other, self),
                    approachingSpeed = approachBps,
                    hitMeWithinMs = if (hitRecent) 0L else null,
                )
            )
        }

        internal fun chestArmourTier(chest: ItemStack): Int {
            val id = BuiltInRegistries.ITEM.getKey(chest.item).path
            return when {
                id.startsWith("netherite") -> 4
                id.startsWith("diamond") -> 3
                id.startsWith("iron") -> 2
                chest.isEmpty -> 0
                else -> 1
            }
        }

        internal fun heldItemKind(stack: ItemStack): Held {
            val id = BuiltInRegistries.ITEM.getKey(stack.item).path
            return when {
                stack.`is`(Items.END_CRYSTAL) -> Held.CRYSTAL
                stack.`is`(Items.RESPAWN_ANCHOR) || stack.`is`(Items.GLOWSTONE) -> Held.ANCHOR
                stack.`is`(Items.BOW) || stack.`is`(Items.CROSSBOW) -> Held.RANGED
                MELEE.any { id.endsWith(it) || id == it } -> Held.MELEE
                else -> Held.NONE
            }
        }

        internal fun isLookingAt(other: Player, target: Player): Boolean {
            val look = other.getViewVector(1f)
            val to = target.eyePosition.subtract(other.eyePosition).normalize()
            val dot = (look.x * to.x + look.y * to.y + look.z * to.z).coerceIn(-1.0, 1.0)
            return Math.toDegrees(acos(dot)) <= LOOK_ANGLE_DEGREES
        }
    }

    fun self(awayMs: Long): SelfSnapshot {
        val p = mc.player!!
        val inventory = p.inventory
        val totemsHeld = listOf(p.mainHandItem, p.offhandItem).count { it.`is`(Items.TOTEM_OF_UNDYING) }
        val totemsAll = (0 until inventory.containerSize).count { inventory.getItem(it).`is`(Items.TOTEM_OF_UNDYING) }
        val armourPieces = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET).map(p::getItemBySlot)
        val freeSlots = (0 until 36).count { inventory.getItem(it).isEmpty }
        if (p.hurtTime > lastHurtTime) {
            lastHitMs = System.currentTimeMillis()
            (p.lastHurtByMob as? Player)?.let { lastHitBy[it.gameProfile.name] = lastHitMs!! }
        }
        lastHurtTime = p.hurtTime
        val floatingOrGliding = glidingOrDeploying(p)
        val inVoidLimbo = mc.level?.let { VoidLimboTracker.isVoidLimbo(p, it) } == true
        val base = SelfSnapshot(
            health = p.health,
            absorption = p.absorptionAmount,
            food = p.foodData.foodLevel,
            totemsHeld = totemsHeld,
            totemsInventory = (totemsAll - totemsHeld).coerceAtLeast(0),
            autoTotem = ClientModules.on("AutoTotem"),
            armour = p.armorValue.toFloat(),
            toughness = p.getAttributeValue(Attributes.ARMOR_TOUGHNESS).toFloat(),
            blastProtection = armourPieces.sumOf { it.getEnchantment(Enchantments.BLAST_PROTECTION) },
            inLava = p.isInLava,
            onFire = p.isOnFire,
            poison = p.hasEffect(MobEffects.POISON),
            wither = p.hasEffect(MobEffects.WITHER),
            // The elytra pilot deploys before a fall can hurt: its take-off from the air is not a fall
            falling = !p.onGround() && !floatingOrGliding && !inVoidLimbo && p.fallDistance > 3.0,
            fallHeight = if (inVoidLimbo) {
                0
            } else {
                DeathPredictor.fallHeight(
                    p.onGround(), p.fallDistance, p.deltaMovement.y, airBelow(),
                    gliding = floatingOrGliding,
                )
            },
            waterBelow = waterBelow(),
            noFall = ClientModules.on("NoFall"),
            creativeOrSpectator = VoidLimboTracker.isInvulnerable(p),
            freeSlots = freeSlots,
            heldToolPercent = percent(p.mainHandItem),
            armourPercent = armourPieces.mapNotNull(::percent).minOrNull(),
            dimension = RulesService.dimension,
            y = p.blockY,
            inCombat = inPlayerCombat(),
            awayMs = awayMs,
            resistance = p.getEffect(MobEffects.RESISTANCE)?.let { it.amplifier + 1 } ?: 0,
            fireResistance = p.hasEffect(MobEffects.FIRE_RESISTANCE),
            protection = armourPieces.sumOf { it.getEnchantment(Enchantments.PROTECTION) },
            bucketClutch = bucketClutch(),
            crashSpeed = crashSpeed(),
            landingFallMultiplier = landingFallMultiplier(),
            inVoidLimbo = inVoidLimbo,
        )
        val forecast = nativeForecast.forecastFor(p, floatingOrGliding || inVoidLimbo) ?: return base
        return applyNativeForecast(base, forecast)
    }

    private fun inPlayerCombat(): Boolean {
        val self = mc.player!!
        val now = System.currentTimeMillis()
        val nearestEnemy = mc.level!!.players().filter { it !== self && !FriendManager.isFriend(it) }
            .minOfOrNull { it.distanceTo(self).toDouble() }
        return Threat.inPlayerCombat(
            targetIsPlayer = KillAuraTargetTracker.target is Player,
            playerHitAgoMs = lastHitBy.values.maxOrNull()?.let { now - it },
            fighting = CombatManager.isInCombat,
            nearestEnemyPlayer = nearestEnemy,
        )
    }

    fun players(): List<PlayerSnapshot> {
        val self = mc.player!!
        val now = System.currentTimeMillis()
        val seen = HashSet<String>()
        val result = mc.level!!.players().filter { it !== self && it.distanceTo(self) <= PLAYER_RANGE }.map { other ->
            val name = other.gameProfile.name
            seen += name
            val distance = other.distanceTo(self).toDouble()
            val previous = lastDistance.put(name, now to distance)
            val approach = previous?.let { (time, d) -> if (now > time) (d - distance) / ((now - time) / 1000.0) else 0.0 } ?: 0.0
            PlayerSnapshot(
                name = name,
                friend = FriendManager.isFriend(other),
                distance = distance,
                armourTier = chestArmourTier(other.getItemBySlot(EquipmentSlot.CHEST)),
                holding = heldItemKind(other.mainHandItem),
                lookingAtMe = isLookingAt(other, self),
                approachingSpeed = approach,
                hitMeWithinMs = lastHitBy[name]?.let { now - it },
            )
        }
        lastDistance.keys.retainAll(seen)
        return result
    }

    fun mobs(): List<Double> {
        val self = mc.player!!
        return mc.level!!.entitiesForRendering().filter { it is Enemy && it.distanceTo(self) <= MOB_RANGE }.map { it.distanceTo(self).toDouble() }
    }

    fun explosives(): List<Explosive> {
        val self = mc.player!!
        val level = mc.level!!
        val result = ArrayList<Explosive>()
        // With the native forecast primed TNT is timed (SelfSnapshot.predictedTntDamage), never counted twice
        val timedTnt = nativeForecast.forecastFor(self, glidingOrDeploying(self)) != null
        for (entity in level.entitiesForRendering()) {
            val d = entity.distanceTo(self).toDouble()
            when {
                entity is EndCrystal && d <= CRYSTAL_RANGE -> result += Explosive(ExplosiveKind.CRYSTAL, d)
                entity is PrimedTnt && d <= CRYSTAL_RANGE && !timedTnt -> result += Explosive(ExplosiveKind.TNT_PRIMED, d)
            }
        }
        val nether = RulesService.dimension == "minecraft:the_nether"
        val origin = self.blockPosition()
        for (pos in BlockPos.betweenClosed(origin.offset(-BLOCK_EXPLOSIVE_RANGE, -BLOCK_EXPLOSIVE_RANGE, -BLOCK_EXPLOSIVE_RANGE),
            origin.offset(BLOCK_EXPLOSIVE_RANGE, BLOCK_EXPLOSIVE_RANGE, BLOCK_EXPLOSIVE_RANGE))) {
            val block = level.getBlockState(pos).block
            val d = sqrt(pos.distToCenterSqr(self.x, self.y, self.z))
            when {
                block is BedBlock && !RulesService.dimension.endsWith("overworld") -> result += Explosive(ExplosiveKind.BED, d)
                block is RespawnAnchorBlock && !nether -> result += Explosive(ExplosiveKind.ANCHOR, d)
            }
        }
        return result
    }
}

private fun percent(stack: ItemStack): Int? =
    if (stack.isDamageableItem) (stack.maxDamage - stack.damageValue) * 100 / stack.maxDamage else null

private fun applyNativeForecast(base: SelfSnapshot, forecast: NativeThreatForecast.Forecast): SelfSnapshot = base.copy(
    // A fall 4+ blocks old is followed along its curve; otherwise the straight-down scan stands
    fallHeight = forecast.landingFallHeight ?: base.fallHeight,
    waterBelow = if (forecast.landingFallHeight != null) forecast.landingInWater else base.waterBelow,
    landingFallMultiplier = if (forecast.landingFallHeight != null) {
        forecast.landingFallMultiplier
    } else {
        base.landingFallMultiplier
    },
    predictedLandingHazardDamage = forecast.landingDamage,
    predictedLandingHazardLabel = forecast.landingLabel,
    predictedTntDamage = forecast.timedTntDamage.sumOf { DeathPredictor.protectFromExplosion(it, base) },
    predictedProjectileDamage = forecast.projectileHits * DeathPredictor.protectFromHit(DeathPredictor.PROJECTILE_HIT, base),
    inFlightArrowOwnerNames = forecast.arrowOwnerNames,
)

/** Air blocks straight below the player's feet, up to [RuleSnapshots.FALL_SCAN]; an unloaded chunk is not air (unknown) */
private fun airBelow(): Int {
    val level = mc.level!!
    val feet = mc.player!!.blockPosition()
    if (!level.hasChunkAt(feet)) return 0
    var depth = 0
    while (depth < RuleSnapshots.FALL_SCAN && level.getBlockState(feet.below(depth + 1)).isAir) depth++
    return depth
}

private fun waterBelow(): Boolean {
    val p = mc.player!!
    val level = mc.level!!
    var pos = p.blockPosition().below()
    repeat(RuleSnapshots.FALL_SCAN) {
        val state = level.getBlockState(pos)
        if (!state.isAir) return state.fluidState.isSource && state.block == Blocks.WATER
        pos = pos.below()
    }
    return false
}

private fun landingFallMultiplier(): Double {
    val p = mc.player!!
    val level = mc.level!!
    val feetMult = blockFallMultiplier(level.getBlockState(p.blockPosition()).block)
    if (feetMult < DeathPredictor.FALL_MULT_DEFAULT) return feetMult
    var pos = p.blockPosition().below()
    repeat(RuleSnapshots.FALL_SCAN) {
        val state = level.getBlockState(pos)
        if (!state.isAir) return blockFallMultiplier(state.block)
        pos = pos.below()
    }
    return DeathPredictor.FALL_MULT_DEFAULT
}

internal fun blockFallMultiplier(block: Block): Double = DeathPredictor.fallDamageMultiplier(
    isSlime = block == Blocks.SLIME_BLOCK,
    isHoneyOrHay = block == Blocks.HONEY_BLOCK || block == Blocks.HAY_BLOCK,
    isBed = block is BedBlock,
)

/** Baritone is working, may break falls with a water bucket and has one in the hotbar */
/** A glide about to end in terrain: the pilot's own judgement, or one second ahead at the current look */
private val manualCrashCheck = FlightController(FlightParams(simTicks = 20))

/** Elytra glide, slow falling, flight/no-gravity, or the pilot about to deploy: no fall damage */
private fun glidingOrDeploying(p: Player): Boolean =
    VoidLimboTracker.isFloatingOrGliding(p) || pilotDeploys()

/** The pilot opens the elytra in these phases (not while walking out or waiting out a pause), when it can glide */
private fun pilotDeploys(): Boolean =
    ElytraPilot.phase in DEPLOYING && mc.player?.let(PilotItems::elytraGlides) == true

private val DEPLOYING = setOf(Phase.TAKEOFF, Phase.CRUISE, Phase.RECOVER, Phase.LAND)

private fun crashSpeed(): Double {
    val player = mc.player ?: return 0.0
    val level = mc.level ?: return 0.0
    if (!player.isFallFlying) return 0.0
    if (ElytraPilot.active) return ElytraPilot.crashSpeed
    val state = FlightState(V3(player.x, player.y, player.z), V3(player.deltaMovement.x, player.deltaMovement.y, player.deltaMovement.z),
        player.yRot, player.xRot, 0, 0)
    return manualCrashCheck.predictedCrash(state, PilotWorld.flight(level))
}

private fun bucketClutch(): Boolean {
    if (!BaritoneService.status.isActive || BaritoneService.getSetting("allowWaterBucketFall") != "true") return false
    val inventory = mc.player!!.inventory
    return (0 until HOTBAR_SLOTS).any { inventory.getItem(it).`is`(Items.WATER_BUCKET) }
}

private const val HOTBAR_SLOTS = 9
