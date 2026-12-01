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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.BallisticAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.lastPos
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.BedBlock
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3

/** [PredictionWorld] over the running client. */
internal object GamePredictionWorld : PredictionWorld {
    override fun ctx(): Long = TungstenWorldSync.nativeCtx

    override fun isGameThread(): Boolean = mc.isSameThread

    override fun isMirrored(x: Double, z: Double): Boolean =
        TungstenWorldSync.isChunkMirrored(Mth.floor(x) shr 4, Mth.floor(z) shr 4)

    override fun localStart(): StartState? {
        val player = mc.player ?: return null
        val state = PredictionInputTracker.preTickStart
            ?: NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = true)
        val pos = PredictionInputTracker.preTickPos ?: player.position()
        return StartState(state, pos.x, pos.y, pos.z, player.id)
    }

    override fun localInput(phase: PredictionPhase): LocalInput {
        val tracker = PredictionInputTracker
        val cameraYaw = tracker.preTickStart?.yaw ?: mc.player?.yRot ?: 0f
        return resolveLocalInput(
            phase, tracker.preTickControl ?: NEUTRAL_CONTROL, tracker.preTickYaw ?: cameraYaw,
            tracker.inInputControl, tracker.inInputYaw, tracker.currentFinalControl, tracker.finalYaw,
        )
    }

    override fun localNativeBlocker(excused: Set<String>): String? {
        val player = mc.player ?: return "no-player"
        return GameEntityObserver.playerBlocker(player) ?: "mutator".takeIf { NativeSimulationGate.localMutatorActive(player, excused) }
    }

    override fun localOverrides(): ProviderOverrides {
        val player = mc.player ?: return ProviderOverrides(SimOverrides.NONE, emptySet())
        return SimOverrideProviders.collect(player)
    }

    override fun entity(id: Int): EntityObservation? = mc.level?.getEntity(id)?.let(GameEntityObserver::observe)

    override fun landingSurface(x: Double, y: Double, z: Double): LandingSurface {
        val level = mc.level ?: return LandingSurface.SOLID
        val by = Mth.floor(y)
        val (bx, bz) = supportingColumn(x, z, Trajectory.HALF_WIDTH) { cx, cz ->
            val pos = BlockPos(cx, by, cz)
            !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty
        } ?: (Mth.floor(x) to Mth.floor(z))
        val state = level.getBlockState(BlockPos(bx, by, bz))
        return when {
            state.`is`(Blocks.SLIME_BLOCK) -> LandingSurface.SLIME
            state.`is`(Blocks.HAY_BLOCK) -> LandingSurface.HAY
            state.`is`(Blocks.HONEY_BLOCK) -> LandingSurface.HONEY
            state.block is BedBlock -> LandingSurface.BED
            else -> LandingSurface.SOLID
        }
    }

    override fun livePosition(subject: Subject): Vec3? = when (subject) {
        Subject.Local -> PredictionInputTracker.preTickPos ?: mc.player?.position()
        is Subject.Entity -> mc.level?.getEntity(subject.id)?.position()
    }

    override fun minY(): Int = mc.level?.minY ?: 0
}

/**
 * Spec §4 AUTO model of a non-player entity. Zero-size entities (displays, markers, interactions) have no box for the
 * native ballistic model, so they stay LINEAR and never reach native.
 */
internal fun autoModelOf(itemOrFallingBlock: Boolean, onGround: Boolean, width: Float, height: Float): EntityModel = when {
    width <= 0f || height <= 0f -> EntityModel.LINEAR
    itemOrFallingBlock || !onGround -> EntityModel.BALLISTIC
    else -> EntityModel.LINEAR
}

/** Builds [EntityObservation]s, including the AUTO model of spec §4. */
internal object GameEntityObserver {
    private const val FRICTION_PROBE_DEPTH = 0.500001
    private const val ITEM_GRAVITY = 0.04f
    private const val DRAG = 0.98f

    fun observe(entity: Entity): EntityObservation {
        val pos = entity.position()
        val id = entity.id
        if (entity is Player) {
            return EntityObservation(
                StartState(playerStart(entity), pos.x, pos.y, pos.z, id), entity.lastPos,
                NativePlayerTickSimulator.guessControl(entity), EntityModel.GUESSED_INPUT,
                playerBlocker(entity), ballisticOf(entity),
            )
        }
        val v = entity.deltaMovement
        val state = PlayerPhysicsSnapshot(
            x = pos.x.toFloat(), y = pos.y.toFloat(), z = pos.z.toFloat(),
            vx = v.x.toFloat(), vy = v.y.toFloat(), vz = v.z.toFloat(),
            yaw = entity.yRot, fallDistance = entity.fallDistance.toFloat(), onGround = entity.onGround(),
            eyeHeight = entity.eyeHeight,
        )
        return EntityObservation(
            StartState(state, pos.x, pos.y, pos.z, id), entity.lastPos, null, autoModel(entity),
            "passenger".takeIf { entity.isPassenger }, ballisticOf(entity),
        )
    }

    fun playerBlocker(player: Player): String? = when {
        player.isPassenger -> "passenger"
        player.isSpectator -> "spectator"
        player.abilities.flying -> "flying"
        player.hasEffect(MobEffects.DOLPHINS_GRACE) -> "dolphin"
        else -> null
    }

    /**
     * A remote player's velocity is only known as its position delta, which becomes vanilla's stored velocity. Gliding
     * has no friction step after the move, so there the delta already is the stored velocity.
     */
    private fun playerStart(player: Player): PlayerPhysicsSnapshot {
        val own = player === mc.player
        val observed = NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = own)
        return if (own || player.isFallFlying) observed else observed.withStoredVelocity(frictionBelow(player))
    }

    private fun frictionBelow(entity: Entity): Float = entity.level()
        .getBlockState(BlockPos.containing(entity.x, entity.y - FRICTION_PROBE_DEPTH, entity.z)).block.friction

    private fun autoModel(entity: Entity): EntityModel = autoModelOf(
        entity is ItemEntity || entity is FallingBlockEntity, entity.onGround(), entity.bbWidth, entity.bbHeight,
    )

    private fun ballisticOf(entity: Entity): BallisticAbi {
        val gravity = if (entity is ItemEntity || entity is FallingBlockEntity) ITEM_GRAVITY else entity.gravity.toFloat()
        return BallisticAbi(gravity, DRAG, frictionBelow(entity), entity.bbWidth / 2f, entity.bbHeight)
    }
}
