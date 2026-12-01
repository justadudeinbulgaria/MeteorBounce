/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Hole snapping and tactical puller ported from ThunderHack-Recode's HoleSnap.
 *
 * Scans for nearby safe bedrock and obsidian holes, aligning horizontal motion vectors
 * to smoothly pull the player into safety during intense HvH combat, auto-disabling once safe.
 */
object ModuleHoleSnap : ClientModule("HoleSnap", ModuleCategories.MOVEMENT), ThunderModule {

    enum class HoleSnapMode(override val tag: String) : Tagged {
        /** Writes horizontal velocity toward the hole centre (original ThunderHack behaviour). */
        VELOCITY_PULL("VelocityPull"),
        /** Presses WASD / jump only; never writes velocity. */
        LEGIT_INPUT("LegitInput"),
    }

    private val mode by enumChoice("Mode", HoleSnapMode.VELOCITY_PULL)
    private val searchRange by int("SearchRange", 5, 1..15, "blocks")
    private val speed by float("Speed", 1.2f, 0.5f..3.0f)
    private val predictTicks by int("PredictTicks", 25, 4..40, "ticks")
    private val autoDisable by boolean("AutoDisable", true)
    private val disableIfNoHole by boolean("DisableIfNoHole", false)

    var targetHole: BlockPos? = null
        private set
    private var scanDelay = 0

    override fun onEnabled() {
        scanDelay = 0
        targetHole = findClosestSafeHole()
    }

    override fun onDisabled() {
        targetHole = null
        scanDelay = 0
        val player = mc.player ?: return
        // Dampen horizontal velocity when disabling to avoid sliding out
        player.deltaMovement = Vec3(0.0, player.deltaMovement.y, 0.0)
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler

        if (!player.isAlive) {
            enabled = false
            return@handler
        }

        var hole = targetHole
        if (hole != null && !ThunderHoleUtility.isSafeHole(level, hole)) {
            // Stop steering into a hole that is no longer safe
            hole = null
            targetHole = null
        }

        // Rescan at most every 5 ticks; a full scan covers thousands of blocks
        if (hole == null && --scanDelay <= 0) {
            scanDelay = 5
            hole = findClosestSafeHole()
            targetHole = hole
        }

        if (hole == null) {
            if (disableIfNoHole) enabled = false
            return@handler
        }

        val targetCenterX = hole.x + 0.5
        val targetCenterZ = hole.z + 0.5
        val diffX = targetCenterX - player.x
        val diffZ = targetCenterZ - player.z
        val distHoriz = sqrt(diffX * diffX + diffZ * diffZ)

        // Settle check: reached hole center
        val isInHole = distHoriz < 0.25 && player.blockPosition().y <= hole.y && (player.onGround() || player.y <= hole.y + 0.1)
        if (isInHole) {
            // Settle player in hole center and kill horizontal drift
            if (mode == HoleSnapMode.VELOCITY_PULL) {
                player.deltaMovement = Vec3(0.0, player.deltaMovement.y, 0.0)
            }
            if (autoDisable) enabled = false
            return@handler
        }

        // LegitInput steers from MovementInputEvent below
        if (mode == HoleSnapMode.LEGIT_INPUT) return@handler

        // Handle stepped lip / obstacle collision: jump over ledge into hole
        if (player.horizontalCollision && player.onGround()) {
            player.jumpFromGround()
        }

        // Velocity steering with distance-clamped magnitude to prevent overshoot jitter
        if (distHoriz > 0.03) {
            val maxStep = 0.28 * speed
            val moveStep = min(distHoriz, maxStep)
            val factor = moveStep / distHoriz
            player.deltaMovement = Vec3(
                diffX * factor,
                player.deltaMovement.y,
                diffZ * factor
            )
        } else {
            // Center column alignment while falling into hole
            player.deltaMovement = Vec3(0.0, player.deltaMovement.y, 0.0)
        }
    }

    /**
     * LegitInput: the same closed-loop WASD steering the native planner simulates, so what it predicted
     * reachable is what the keys do.
     */
    @Suppress("unused")
    private val inputHandler = handler<MovementInputEvent> { event ->
        if (mode != HoleSnapMode.LEGIT_INPUT) return@handler
        val player = mc.player ?: return@handler
        val hole = targetHole ?: return@handler
        val state = NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = true)
        val control = HoleSnapPlanner.steerControl(state, hole.x + 0.5, hole.z + 0.5)
        event.directionalInput = DirectionalInput(
            control.forward > 0,
            control.forward < 0,
            control.strafe < 0,
            control.strafe > 0,
        )
        event.jump = control.jump
        event.sneak = false
    }

    /**
     * Nearest safe holes, re-ranked by native simulated time-to-enter when available so a hole behind a
     * wall or across lava loses to a slightly farther reachable one. Falls back to the nearest hole.
     */
    private fun findClosestSafeHole(): BlockPos? {
        val player = mc.player ?: return null
        val candidates = nearestSafeHoles(searchRange, MAX_RANKED_CANDIDATES)
        if (candidates.isEmpty()) return null
        if (candidates.size > 1 && NativeSimulationGate.canUseForPlayer(player, isLocalPlayer = true)) {
            val ctx = TungstenWorldSync.simulationContext()
            if (ctx != 0L) {
                val start = NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = true)
                HoleSnapPlanner.rankCandidateHoles(ctx, start, candidates, predictTicks)?.let { return it }
            }
        }
        return candidates.first()
    }

    /** Safe holes within [range], nearest first, at most [limit]. */
    fun nearestSafeHoles(range: Int, limit: Int): List<BlockPos> {
        val player = mc.player ?: return emptyList()
        val level = mc.level ?: return emptyList()
        val origin = player.blockPosition()
        val found = ArrayList<Pair<BlockPos, Double>>()
        for (x in -range..range) {
            for (y in -4..1) {
                for (z in -range..range) {
                    val pos = origin.offset(x, y, z)
                    if (ThunderHoleUtility.isSafeHole(level, pos)) {
                        found.add(pos to player.distanceToSqr(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5))
                    }
                }
            }
        }
        found.sortBy { it.second }
        return found.take(limit).map { it.first }
    }

    private const val MAX_RANKED_CANDIDATES = 6
}
