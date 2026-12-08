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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.events.BlockBreakingProgressEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.HealthUpdateEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ClientModules
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.DeathPredictor
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Explosive
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ExplosiveKind
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.NativeThreatForecast
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.PlayerSnapshot
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Prediction
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleSnapshots
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.SelfSnapshot
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.VoidLimboTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.blockFallMultiplier
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.tags.FluidTags
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * What the player is doing and how much danger they are in, computed once per tick into an
 * immutable [SmartContextSnapshot] and shared by every smart feature (SmartVisuals, SmartUtility,
 * SurvivalSupervisor, ConflictMonitor, REST and MCP) even when Baritone is disabled.
 *
 * Activities use hold windows: entering is immediate, leaving waits until the window expires, so
 * the state doesn't flicker between ticks (e.g. between two sword swings).
 */
object SmartContext : EventListener {

    enum class Activity(val displayName: String) {
        COMBAT("Combat"),
        FLIGHT("Flight"),
        PATHING("Pathing"),
        MINING("Mining"),
        BUILDING("Building"),
        IDLE("Idle")
    }

    enum class Danger { NONE, ELEVATED, CRITICAL }

    private const val COMBAT_HOLD_MS = 4_500L
    private const val MINING_HOLD_MS = 2_500L
    private const val BUILDING_HOLD_MS = 2_500L

    @Volatile
    var snapshot: SmartContextSnapshot = SmartContextSnapshot.EMPTY
        private set

    val activity: Activity get() = snapshot.activity
    val danger: Danger get() = snapshot.danger
    val dangerReasons: List<String> get() = snapshot.dangerReasons

    /** Non-friend players within 8 blocks */
    val nearbyThreats: Int get() = snapshot.nearbyHostilePlayers

    val inCombat: Boolean get() = activity == Activity.COMBAT

    @Volatile
    private var lastCombatAt = 0L

    @Volatile
    private var lastMiningAt = 0L

    @Volatile
    private var lastBuildingAt = 0L

    private var tickCounter = 0L

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (event.entity is LivingEntity) lastCombatAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.OUTGOING) return@handler
        when (event.packet) {
            // Covers attacks sent by any engine's packet aura, which skip AttackEntityEvent
            is ServerboundAttackPacket -> lastCombatAt = System.currentTimeMillis()
            is ServerboundUseItemOnPacket -> {
                if (mc.player?.mainHandItem?.item is BlockItem) lastBuildingAt = System.currentTimeMillis()
            }
        }
    }

    @Suppress("unused")
    private val healthHandler = handler<HealthUpdateEvent> { event ->
        if (event.health < event.previousHealth) lastCombatAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val blockAttackHandler = handler<BlockAttackEvent> {
        lastMiningAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val blockBreakHandler = handler<BlockBreakingProgressEvent> {
        lastMiningAt = System.currentTimeMillis()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        lastCombatAt = 0L
        lastMiningAt = 0L
        lastBuildingAt = 0L
        VoidLimboTracker.reset()
        snapshot = SmartContextSnapshot.EMPTY
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = 100) {
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            snapshot = SmartContextSnapshot.EMPTY
            return@handler
        }
        val now = System.currentTimeMillis()
        val tick = ++tickCounter

        // Actual fighting only (packet auras still count via packetHandler)
        if (player.hurtTime > 0 || CombatManager.isInCombat || KillAuraTargetTracker.target != null) lastCombatAt = now
        if (mc.gameMode?.isDestroying == true) lastMiningAt = now

        val currentActivity = when {
            now - lastCombatAt < COMBAT_HOLD_MS -> Activity.COMBAT
            player.isFallFlying || player.abilities.flying -> Activity.FLIGHT
            BaritoneService.status.let { it.isActive && it.pausedBy.isEmpty() } -> Activity.PATHING
            now - lastMiningAt < MINING_HOLD_MS -> Activity.MINING
            now - lastBuildingAt < BUILDING_HOLD_MS -> Activity.BUILDING
            else -> Activity.IDLE
        }
        snapshot = SmartContextCollector.collect(
            player = player,
            level = level,
            meta = TickMeta(tick = tick, timestampMs = now, activity = currentActivity),
        )
    }
}

private data class TickMeta(
    val tick: Long,
    val timestampMs: Long,
    val activity: SmartContext.Activity,
)

private data class FallScan(
    val fallHeight: Int,
    val waterBelow: Boolean,
    val voidImminent: Boolean,
    val landingFallMultiplier: Double = DeathPredictor.FALL_MULT_DEFAULT,
)

private class ThreatScan {
    var nearbyHostilePlayers: Int = 0
    var nearbyHostileMobs: Int = 0
    var nearestCreeperFuseDist: Double? = null
    var nearestCreeperPos: Vec3? = null
    var nearestArmedExplosiveDist: Double? = null
    var nearestExplosivePos: Vec3? = null
    val players: MutableList<PlayerSnapshot> = ArrayList(4)
    val explosives: MutableList<Explosive> = ArrayList(4)

    fun recordArmed(dist: Double, pos: Vec3) {
        val best = nearestArmedExplosiveDist
        if (best == null || dist < best) {
            nearestArmedExplosiveDist = dist
            nearestExplosivePos = pos
        }
    }
}

private object SmartContextCollector {

    private const val HOSTILE_PLAYER_RANGE_SQ = 8.0 * 8.0
    private const val THREAT_SCAN_RANGE = 12.0
    private const val THREAT_SCAN_RANGE_SQ = THREAT_SCAN_RANGE * THREAT_SCAN_RANGE
    private const val BLOCK_EXPLOSIVE_RANGE = 6
    private const val FALL_SCAN_BLOCKS = 48
    private const val VOID_FALL_SPEED = -0.1
    private val ARMOR_SLOTS = listOf(
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET,
    )
    private val nativeForecast = NativeThreatForecast()

    fun collect(player: LocalPlayer, level: ClientLevel, meta: TickMeta): SmartContextSnapshot {
        val armorPieces = ARMOR_SLOTS.map(player::getItemBySlot)
        val inVoidLimbo = VoidLimboTracker.isVoidLimbo(player, level)
        val gliding = VoidLimboTracker.isFloatingOrGliding(player) || inVoidLimbo
        val forecast = runCatching { nativeForecast.forecastFor(player, gliding) }.getOrNull()
        val fall = scanFall(player, level, inVoidLimbo)
        val vitals = collectVitals(player, armorPieces, fall, forecast, inVoidLimbo)

        val scan = ThreatScan()
        scanNearbyPlayers(player, level, scan)
        scanNearbyEntities(player, level, skipTimedTnt = forecast != null, scan = scan)
        if (scan.nearbyHostilePlayers > 0) scanBlockExplosives(player, level, scan)

        val inCombat = meta.activity == SmartContext.Activity.COMBAT
        val selfSnap = buildSelfSnapshot(
            player = player,
            level = level,
            vitals = vitals,
            armorPieces = armorPieces,
            fall = fall,
            forecast = forecast,
            inCombat = inCombat,
            inVoidLimbo = inVoidLimbo,
        )
        val prediction = DeathPredictor.predict(selfSnap, scan.explosives, scan.players)
        val threats = SmartThreatsInput(
            inCombat = inCombat,
            nearbyHostilePlayers = scan.nearbyHostilePlayers,
            nearbyHostileMobs = scan.nearbyHostileMobs,
            nearestCreeperFuseDist = scan.nearestCreeperFuseDist,
            nearestArmedExplosiveDist = scan.nearestArmedExplosiveDist,
            predictedLethal = prediction.dies,
            predictedDamage = prediction.expectedDamage,
            predictedReasons = prediction.reasons,
        )
        val dangerEval = evaluateSmartDanger(vitals, threats)
        return buildSnapshot(meta = meta, vitals = vitals, scan = scan, prediction = prediction, dangerEval = dangerEval)
    }

    private fun buildSnapshot(
        meta: TickMeta,
        vitals: SmartVitalsInput,
        scan: ThreatScan,
        prediction: Prediction,
        dangerEval: SmartDangerEvaluation,
    ): SmartContextSnapshot = SmartContextSnapshot(
        tick = meta.tick,
        timestampMs = meta.timestampMs,
        inWorld = true,
        creativeOrSpectator = vitals.creativeOrSpectator,
        activity = meta.activity,
        danger = dangerEval.danger,
        dangerReasons = dangerEval.reasons,
        health = vitals.health,
        maxHealth = vitals.maxHealth,
        absorption = vitals.absorption,
        effectiveHealth = vitals.effectiveHealth,
        foodLevel = vitals.foodLevel,
        saturation = vitals.saturation,
        airSupply = vitals.airSupply,
        maxAirSupply = vitals.maxAirSupply,
        isUnderWater = vitals.isUnderWater,
        isInWater = vitals.isInWater,
        isInLava = vitals.isInLava,
        isOnFire = vitals.isOnFire,
        hasFireResistance = vitals.hasFireResistance,
        isInWall = vitals.isInWall,
        freezingFraction = vitals.freezingFraction,
        hasPoison = vitals.hasPoison,
        hasWither = vitals.hasWither,
        isFallFlying = vitals.isFallFlying,
        fallHeight = vitals.fallHeight,
        waterBelow = vitals.waterBelow,
        fallVoidImminent = vitals.fallVoidImminent,
        lowestArmorDurabilityPct = vitals.lowestArmorDurabilityPct,
        elytraDurabilityRemaining = vitals.elytraDurabilityRemaining,
        nearbyHostilePlayers = scan.nearbyHostilePlayers,
        nearbyHostileMobs = scan.nearbyHostileMobs,
        nearestCreeperFuseDist = scan.nearestCreeperFuseDist,
        nearestCreeperPos = scan.nearestCreeperPos,
        nearestArmedExplosiveDist = scan.nearestArmedExplosiveDist,
        nearestExplosivePos = scan.nearestExplosivePos,
        predictedLethal = prediction.dies,
        predictedDamage = prediction.expectedDamage,
        predictedReasons = prediction.reasons,
    )

    private fun collectVitals(
        player: LocalPlayer,
        armorPieces: List<ItemStack>,
        fall: FallScan,
        forecast: NativeThreatForecast.Forecast?,
        inVoidLimbo: Boolean,
    ): SmartVitalsInput {
        val lowestArmorPct = armorPieces.mapNotNull { stack ->
            if (stack.isDamageableItem && stack.maxDamage > 0) {
                (stack.maxDamage - stack.damageValue).coerceAtLeast(0) * 100 / stack.maxDamage
            } else {
                null
            }
        }.minOrNull()
        val chest = player.getItemBySlot(EquipmentSlot.CHEST)
        val elytraRemaining = if (chest.`is`(Items.ELYTRA) && chest.maxDamage > 0) {
            (chest.maxDamage - chest.damageValue).coerceAtLeast(0)
        } else {
            null
        }
        val curvedFallHeight = forecast?.landingFallHeight
        val waterBelow = if (curvedFallHeight != null) forecast.landingInWater else fall.waterBelow
        val voidImminent = !inVoidLimbo && (fall.voidImminent || forecast?.landingLabel == DeathPredictor.LANDING_VOID)
        return SmartVitalsInput(
            inWorld = true,
            creativeOrSpectator = VoidLimboTracker.isInvulnerable(player),
            isDeadOrDying = player.isDeadOrDying,
            health = player.health,
            maxHealth = player.maxHealth,
            absorption = player.absorptionAmount,
            foodLevel = player.foodData.foodLevel,
            saturation = player.foodData.saturationLevel,
            airSupply = player.airSupply,
            maxAirSupply = player.maxAirSupply,
            isUnderWater = player.isUnderWater,
            isInWater = player.isInWater,
            isInLava = player.isInLava,
            isOnFire = player.isOnFire,
            hasFireResistance = player.hasEffect(MobEffects.FIRE_RESISTANCE),
            isInWall = player.isInWall,
            freezingFraction = player.percentFrozen,
            hasPoison = player.hasEffect(MobEffects.POISON),
            hasWither = player.hasEffect(MobEffects.WITHER),
            isFallFlying = player.isFallFlying,
            fallHeight = curvedFallHeight ?: fall.fallHeight,
            waterBelow = waterBelow,
            fallVoidImminent = voidImminent,
            lowestArmorDurabilityPct = lowestArmorPct,
            elytraDurabilityRemaining = elytraRemaining,
        )
    }

    private fun scanFall(player: LocalPlayer, level: ClientLevel, inVoidLimbo: Boolean): FallScan {
        if (inVoidLimbo || VoidLimboTracker.isFloatingOrGliding(player)) {
            return FallScan(fallHeight = 0, waterBelow = false, voidImminent = false)
        }
        val belowMinY = player.y < level.minY && player.deltaMovement.y < 0.0
        val feet = player.blockPosition()
        if (!level.hasChunkAt(feet)) {
            return FallScan(fallHeight = 0, waterBelow = false, voidImminent = false)
        }

        val cursor = BlockPos.MutableBlockPos()
        var airBelow = 0
        var waterBelow = false
        var reachedVoid = false
        var landingMult = DeathPredictor.FALL_MULT_DEFAULT
        for (depth in 1..FALL_SCAN_BLOCKS) {
            val checkY = feet.y - depth
            if (checkY < level.minY) {
                reachedVoid = true
                break
            }
            cursor.set(feet.x, checkY, feet.z)
            val state = level.getBlockState(cursor)
            if (!state.isAir) {
                waterBelow = !state.fluidState.isEmpty && state.fluidState.`is`(FluidTags.WATER)
                landingMult = blockFallMultiplier(state.block)
                break
            }
            airBelow++
        }

        val gliding = player.isFallFlying || player.hasEffect(MobEffects.SLOW_FALLING)
        val fallHeight = DeathPredictor.fallHeight(
            onGround = player.onGround(),
            fallDistance = player.fallDistance,
            verticalSpeed = player.deltaMovement.y,
            airBelow = airBelow,
            gliding = gliding,
        )
        val voidFalling = !player.onGround() && !gliding && player.deltaMovement.y < VOID_FALL_SPEED && reachedVoid
        return FallScan(
            fallHeight = fallHeight,
            waterBelow = waterBelow,
            voidImminent = belowMinY || voidFalling,
            landingFallMultiplier = landingMult,
        )
    }

    private fun scanNearbyPlayers(player: LocalPlayer, level: ClientLevel, scan: ThreatScan) {
        for (other in level.players()) {
            if (other === player || !other.isAlive || other.isSpectator) continue
            val distSq = other.distanceToSqr(player)
            if (distSq > THREAT_SCAN_RANGE_SQ) continue
            val isFriend = FriendManager.isFriend(other)
            if (!isFriend && distSq <= HOSTILE_PLAYER_RANGE_SQ) scan.nearbyHostilePlayers++
            val dist = sqrt(distSq)
            val dx = player.xo - other.xo
            val dy = player.yo - other.yo
            val dz = player.zo - other.zo
            val approach = ((sqrt(dx * dx + dy * dy + dz * dz) - dist) * 20.0).takeIf { it.isFinite() } ?: 0.0
            val hitRecent = player.lastHurtByMob === other && player.hurtTime > 0
            scan.players += PlayerSnapshot(
                name = other.gameProfile.name,
                friend = isFriend,
                distance = dist,
                armourTier = RuleSnapshots.chestArmourTier(other.getItemBySlot(EquipmentSlot.CHEST)),
                holding = RuleSnapshots.heldItemKind(other.mainHandItem),
                lookingAtMe = RuleSnapshots.isLookingAt(other, player),
                approachingSpeed = approach,
                hitMeWithinMs = if (hitRecent) 0L else null,
            )
        }
    }

    private fun scanNearbyEntities(
        player: LocalPlayer,
        level: ClientLevel,
        skipTimedTnt: Boolean,
        scan: ThreatScan,
    ) {
        val someoneClose = scan.nearbyHostilePlayers > 0
        for (entity in level.entitiesForRendering()) {
            if (entity === player) continue
            val distSq = entity.distanceToSqr(player)
            if (distSq > THREAT_SCAN_RANGE_SQ) continue
            val dist = sqrt(distSq)
            if (entity is Enemy && entity.isAlive) scan.nearbyHostileMobs++
            inspectThreatEntity(
                entity = entity,
                dist = dist,
                someoneClose = someoneClose,
                skipTimedTnt = skipTimedTnt,
                scan = scan,
            )
        }
    }

    private fun inspectThreatEntity(
        entity: Entity,
        dist: Double,
        someoneClose: Boolean,
        skipTimedTnt: Boolean,
        scan: ThreatScan,
    ) {
        when (entity) {
            is Creeper -> {
                val fusing = entity.isAlive && (entity.isIgnited || entity.swellDir > 0 || entity.getSwelling(1f) > 0f)
                val best = scan.nearestCreeperFuseDist
                if (fusing && (best == null || dist < best)) {
                    scan.nearestCreeperFuseDist = dist
                    scan.nearestCreeperPos = entity.position()
                }
            }
            is PrimedTnt -> {
                if (!skipTimedTnt) scan.explosives += Explosive(ExplosiveKind.TNT_PRIMED, dist)
                scan.recordArmed(dist, entity.position())
            }
            is EndCrystal -> {
                scan.explosives += Explosive(ExplosiveKind.CRYSTAL, dist)
                if (someoneClose) scan.recordArmed(dist, entity.position())
            }
        }
    }

    private fun scanBlockExplosives(player: LocalPlayer, level: ClientLevel, scan: ThreatScan) {
        val dim = level.dimension().identifier().toString()
        val isOverworld = dim.endsWith("overworld")
        val isNether = dim == "minecraft:the_nether"
        val origin = player.blockPosition()
        val from = origin.offset(-BLOCK_EXPLOSIVE_RANGE, -BLOCK_EXPLOSIVE_RANGE, -BLOCK_EXPLOSIVE_RANGE)
        val to = origin.offset(BLOCK_EXPLOSIVE_RANGE, BLOCK_EXPLOSIVE_RANGE, BLOCK_EXPLOSIVE_RANGE)
        for (pos in BlockPos.betweenClosed(from, to)) {
            val block = level.getBlockState(pos).block
            val kind = when {
                block is BedBlock && !isOverworld -> ExplosiveKind.BED
                block is RespawnAnchorBlock && !isNether -> ExplosiveKind.ANCHOR
                else -> null
            } ?: continue
            val dist = sqrt(pos.distToCenterSqr(player.x, player.y, player.z))
            scan.explosives += Explosive(kind, dist)
            scan.recordArmed(dist, Vec3.atCenterOf(pos))
        }
    }

    @Suppress("LongParameterList")
    private fun buildSelfSnapshot(
        player: LocalPlayer, level: ClientLevel, vitals: SmartVitalsInput, armorPieces: List<ItemStack>,
        fall: FallScan, forecast: NativeThreatForecast.Forecast?, inCombat: Boolean, inVoidLimbo: Boolean,
    ): SelfSnapshot {
        val inv = player.inventory
        val totemsHeld = (if (player.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)) 1 else 0) +
            (if (player.offhandItem.`is`(Items.TOTEM_OF_UNDYING)) 1 else 0)
        val totemsAll = (0 until inv.containerSize).count { inv.getItem(it).`is`(Items.TOTEM_OF_UNDYING) }
        val base = SelfSnapshot(
            health = vitals.health, absorption = vitals.absorption, food = vitals.foodLevel,
            totemsHeld = totemsHeld, totemsInventory = (totemsAll - totemsHeld).coerceAtLeast(0),
            autoTotem = ClientModules.on("AutoTotem"), armour = player.armorValue.toFloat(),
            toughness = player.getAttribute(Attributes.ARMOR_TOUGHNESS)?.value?.toFloat() ?: 0f,
            blastProtection = armorPieces.sumOf { it.getEnchantment(Enchantments.BLAST_PROTECTION) },
            inLava = vitals.isInLava, onFire = vitals.isOnFire, poison = vitals.hasPoison, wither = vitals.hasWither,
            falling = !player.onGround() && !VoidLimboTracker.isFloatingOrGliding(player) &&
                !inVoidLimbo && player.fallDistance > 3.0,
            fallHeight = vitals.fallHeight, waterBelow = vitals.waterBelow, noFall = ClientModules.on("NoFall"),
            creativeOrSpectator = vitals.creativeOrSpectator, freeSlots = 0, heldToolPercent = null,
            armourPercent = vitals.lowestArmorDurabilityPct, dimension = level.dimension().identifier().toString(),
            y = player.blockY, inCombat = inCombat, awayMs = 0L,
            resistance = player.getEffect(MobEffects.RESISTANCE)?.let { it.amplifier + 1 } ?: 0,
            fireResistance = vitals.hasFireResistance,
            protection = armorPieces.sumOf { it.getEnchantment(Enchantments.PROTECTION) },
            landingFallMultiplier = fall.landingFallMultiplier,
            inVoidLimbo = inVoidLimbo,
        )
        if (forecast == null) return base
        return base.copy(
            landingFallMultiplier = if (forecast.landingFallHeight != null) forecast.landingFallMultiplier else base.landingFallMultiplier,
            predictedLandingHazardDamage = forecast.landingDamage,
            predictedLandingHazardLabel = forecast.landingLabel,
            predictedTntDamage = forecast.timedTntDamage.sumOf { DeathPredictor.protectFromExplosion(it, base) },
            predictedProjectileDamage = forecast.projectileHits *
                DeathPredictor.protectFromHit(DeathPredictor.PROJECTILE_HIT, base),
            inFlightArrowOwnerNames = forecast.arrowOwnerNames,
        )
    }
}
