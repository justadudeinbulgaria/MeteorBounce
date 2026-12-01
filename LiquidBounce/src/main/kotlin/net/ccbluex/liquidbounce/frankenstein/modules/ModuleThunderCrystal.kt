/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderCrystalTracker
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderExplosionUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.sqrt

object ModuleThunderCrystal : ClientModule("ThunderCrystal", ModuleCategories.COMBAT), ThunderModule {

    private val targetRange by float("TargetRange", 10.0f, 1.0f..15.0f, "m")
    private val breakRange by float("BreakRange", 5.0f, 1.0f..6.0f, "m")
    private val placeRange by float("PlaceRange", 5.0f, 1.0f..6.0f, "m")
    private val minDamage by float("MinDamage", 6.0f, 1.0f..20.0f, "hp")
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..20.0f, "hp")
    private val predictTicks by int("PredictTicks", 2, 0..10, "ticks")
    private val sequential by boolean("Sequential", true)
    private val fastExposure by boolean("FastExposure", true)

    override fun onEnabled() {
        ThunderCrystalTracker.reset()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (!sequential) return@handler
        val packet = event.packet
        if (packet is ClientboundAddEntityPacket && packet.type == EntityTypes.END_CRYSTAL) {
            // Packet events fire on the netty thread; world access and sending must happen on the game thread
            mc.execute { onCrystalSpawn(packet) }
        }
    }

    private fun onCrystalSpawn(packet: ClientboundAddEntityPacket) {
        if (!running) return
        val player = mc.player ?: return
        val connection = mc.connection ?: return
        val crystalPos = Vec3(packet.x, packet.y, packet.z)

        ThunderCrystalTracker.confirmSpawn(BlockPos.containing(crystalPos).below())

        if (ThunderCrystalTracker.isDead(packet.id)) return
        if (player.distanceToSqr(crystalPos) > breakRange * breakRange) return

        val target = findTarget(player) ?: return
        val targetDmg = ThunderExplosionUtility.calculateDamage(crystalPos, target, power = 6f, predictTicks = predictTicks, optimized = fastExposure)
        val selfDmg = ThunderExplosionUtility.calculateDamage(crystalPos, player, power = 6f, predictTicks = 0, optimized = fastExposure)

        if (isSelfDamageSafe(player, selfDmg) && targetDmg >= minDamage) {
            // Grim-safe packet attack: aim towards crystal, attack, and swing hand
            val rot = calculateRotations(player.eyePosition, crystalPos)
            connection.send(ServerboundMovePlayerPacket.Rot(rot.first, rot.second, player.onGround(), player.horizontalCollision))

            connection.send(ServerboundAttackPacket(packet.id))
            // swing() already sends the swing packet
            player.swing(InteractionHand.MAIN_HAND)
            ThunderCrystalTracker.onAttack(packet.id)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler
        val connection = mc.connection ?: return@handler
        val gameMode = mc.gameMode ?: return@handler

        ThunderCrystalTracker.prune(ModuleFastLatency.resolvedPing.toLong())

        val target = findTarget(player) ?: return@handler

        // 1. Break existing crystals with strict euclidean distance check
        val crystals = level.getEntitiesOfClass(
            EndCrystal::class.java,
            player.boundingBox.inflate(breakRange.toDouble())
        )

        for (crystal in crystals) {
            if (!crystal.isAlive || crystal.isRemoved) continue
            if (ThunderCrystalTracker.isDead(crystal.id)) continue
            if (player.distanceToSqr(crystal) > (breakRange * breakRange)) continue

            val pos = crystal.position()
            val targetDmg = ThunderExplosionUtility.calculateDamage(pos, target, power = 6f, predictTicks = predictTicks, optimized = fastExposure)
            if (targetDmg < minDamage) continue

            val selfDmg = ThunderExplosionUtility.calculateDamage(pos, player, power = 6f, predictTicks = 0, optimized = fastExposure)
            if (!isSelfDamageSafe(player, selfDmg)) continue

            gameMode.attack(player, crystal)
            player.swing(InteractionHand.MAIN_HAND)
            ThunderCrystalTracker.onAttack(crystal.id)
            return@handler
        }

        // 2. Place new crystals
        val crystalSlot = findHotbarCrystal()
        if (crystalSlot == -1) return@handler

        val bestPos = findBestPlacementPos(player, target) ?: return@handler
        // Silent switch: gameMode syncs the slot itself and SilentHotbar restores it next tick
        if (!SilentHotbar.selectSlotSilently(this, crystalSlot, 1)) return@handler

        val hitResult = BlockHitResult(
            Vec3(bestPos.x + 0.5, bestPos.y + 1.0, bestPos.z + 0.5),
            Direction.UP,
            bestPos,
            false
        )
        gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hitResult)
        ThunderCrystalTracker.addAwaitingPos(bestPos)
    }

    private fun findHotbarCrystal(): Int {
        val player = mc.player ?: return -1
        for (i in 0..8) {
            if (player.inventory.getItem(i).`is`(Items.END_CRYSTAL)) return i
        }
        return -1
    }

    private fun findTarget(player: Player): Player? {
        val level = mc.level ?: return null
        var best: Player? = null
        var bestDistSq = (targetRange * targetRange).toDouble()

        for (p in level.players()) {
            if (p == player || p.isSpectator || !p.isAlive || FriendManager.isFriend(p)) continue
            val distSq = player.distanceToSqr(p)
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = p
            }
        }
        return best
    }

    private fun findBestPlacementPos(player: Player, target: Player): BlockPos? {
        val level = mc.level ?: return null
        val targetPos = target.blockPosition()
        val range = placeRange.toInt().coerceAtMost(6)

        var bestPos: BlockPos? = null
        var bestDamage = Float.NEGATIVE_INFINITY

        for (x in -range..range) {
            for (y in -2..2) {
                for (z in -range..range) {
                    val pos = targetPos.offset(x, y, z)
                    if (player.distanceToSqr(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5) > placeRange * placeRange) continue
                    // Already placed here and still waiting for the server to spawn it
                    if (ThunderCrystalTracker.isPositionBlocked(pos)) continue

                    // 1. Base block must be Obsidian or Bedrock
                    val baseState = level.getBlockState(pos)
                    if (!baseState.`is`(Blocks.OBSIDIAN) && !baseState.`is`(Blocks.BEDROCK)) continue

                    // 2. World height boundary check
                    val above1 = pos.above()
                    if (above1.y >= level.maxY || pos.y < level.minY) continue

                    // 3. Modern 1.20+ requirement: above block must be AIR (not water, grass, or snow)
                    if (!level.isEmptyBlock(above1)) continue

                    // 4. Entity collision check for crystal's 1x2x1 bounding box
                    val crystalBox = AABB(
                        pos.x.toDouble(), pos.y + 1.0, pos.z.toDouble(),
                        pos.x + 1.0, pos.y + 3.0, pos.z + 1.0
                    )
                    if (level.getEntities(null, crystalBox).isNotEmpty()) continue

                    val crystalCenter = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
                    val targetDmg = ThunderExplosionUtility.calculateDamage(crystalCenter, target, power = 6f, predictTicks = predictTicks, optimized = fastExposure)
                    if (targetDmg < minDamage) continue

                    val selfDmg = ThunderExplosionUtility.calculateDamage(crystalCenter, player, power = 6f, predictTicks = 0, optimized = fastExposure)
                    if (!isSelfDamageSafe(player, selfDmg)) continue

                    val score = targetDmg - selfDmg
                    if (score > bestDamage) {
                        bestDamage = score
                        bestPos = pos
                    }
                }
            }
        }
        return bestPos
    }

    private fun calculateRotations(from: Vec3, to: Vec3): Pair<Float, Float> {
        val diffX = to.x - from.x
        val diffY = to.y - from.y
        val diffZ = to.z - from.z
        val diffXZ = sqrt(diffX * diffX + diffZ * diffZ)
        val yaw = Math.toDegrees(atan2(diffZ, diffX)).toFloat() - 90f
        val pitch = (-Math.toDegrees(atan2(diffY, diffXZ))).toFloat()
        return Pair(yaw, pitch)
    }

    private fun isSelfDamageSafe(player: Player, selfDmg: Float) =
        selfDmg <= maxSelfDamage && !ThunderExplosionUtility.wouldKill(player, selfDmg)
}
