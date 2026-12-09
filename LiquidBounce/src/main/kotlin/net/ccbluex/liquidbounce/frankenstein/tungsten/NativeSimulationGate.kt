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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.velocity.ModuleVelocity
import net.ccbluex.liquidbounce.features.module.modules.combat.velocity.mode.VelocityStrafe
import net.ccbluex.liquidbounce.features.module.modules.movement.ModuleAvoidHazards
import net.ccbluex.liquidbounce.features.module.modules.player.antivoid.ModuleAntiVoid
import net.ccbluex.liquidbounce.features.module.modules.player.antivoid.mode.AntiVoidGhostBlockMode
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionEpoch
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.world.entity.player.Player
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Memo of the mutator verdict per (client tick, prediction global generation, excused set): a module toggle bumps
 * the generation, so a toggle in the middle of a tick is seen at once. Entries of an older tick or generation are
 * dropped; the full key means a racing reader can never get a verdict made for another stamp.
 */
internal class MutatorVerdictCache {
    private data class Key(val tick: Int, val generation: Long, val excused: Set<String>)

    @Volatile
    private var stamp = Key(Int.MIN_VALUE, Long.MIN_VALUE, emptySet())
    private val verdicts = ConcurrentHashMap<Key, Boolean>()

    fun get(tick: Int, generation: Long, excused: Set<String>, compute: () -> Boolean): Boolean {
        if (tick != stamp.tick || generation != stamp.generation) {
            verdicts.clear()
            stamp = Key(tick, generation, emptySet())
        }
        return verdicts.getOrPut(Key(tick, generation, excused), compute)
    }
}

/**
 * Decides whether a player's future ticks may be rolled forward by the native WorldScene simulator
 * instead of the JVM [net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer].
 *
 * The native kernel models vanilla 26.2 movement only. Anything that rewrites the local player's
 * motion through `PlayerMoveEvent` (Speed, Strafe, Fly, ...) or block shapes through `BlockShapeEvent`
 * (Jesus, AirJump, Phase, AvoidHazards SHAPE, AntiVoid GhostBlock, ...) only exists on the JVM path,
 * so those cases fall back and keep their exact behaviour (e.g. SpeedPreventDeadlyJump).
 */
internal object NativeSimulationGate {

    /** `moduleBaseName` form (lowercase alphanumerics, Meteor/Wurst suffix removed). */
    internal val LOCAL_MOVEMENT_MUTATORS = setOf(
        // LiquidBounce
        "speed", "strafe", "targetstrafe", "terrainspeed", "fastclimb", "fly", "flight", "elytrafly",
        "elytraflight", "spider", "jesus", "liquidwalk", "airjump", "phase", "blockwalk", "clicktp",
        "freecam", "longjump", "anchor", "step", "highjump", "noclip",
        // Meteor / Wurst counterparts not covered above
        "slippy", "glide", "boatfly", "jetpack", "dolphin", "fastladder", "bunnyhop", "extraelytra",
        "antiwaterpush", "noweb", "parkourhack",
        // Meteor Collisions (UnloadedChunks zeroes PlayerMoveEvent), Wurst AntiCactus (cactus BlockShapeEvent)
        "collisions", "anticactus",
    )

    /**
     * Mutators only in their Meteor form: Meteor AutoWalk (WaitForChunks, on by default) zeroes
     * PlayerMoveEvent, while LiquidBounce's / Wurst's AutoWalk only press keys, which the native path
     * already receives as input.
     */
    private val METEOR_ONLY_MUTATORS = setOf("autowalk")

    private const val METEOR_SUFFIX = " - Meteor"

    /** float32 ulp is 2^-7 (~0.008) at 2^16; farther out the native kernel's absolute float coordinates drift. */
    private const val MAX_NATIVE_ABS_XZ = 65536.0

    /** Pure decision so it is unit-testable without a game. */
    fun hasLocalPhysicsMutator(
        abilitiesFlying: Boolean,
        activeModuleNames: Set<String>,
        avoidHazardsShapeMode: Boolean,
        antiVoidGhostBlockMode: Boolean,
        velocityStrafeMode: Boolean = false,
        excused: Set<String> = emptySet(),
        protocolPhysicsDivergent: Boolean = false,
    ): Boolean {
        if (abilitiesFlying || protocolPhysicsDivergent) return true
        // Modules that mutate movement / shapes only in one mode (VelocityStrafe rewrites PlayerMoveEvent)
        val modeDependent = mapOf(
            "avoidhazards" to avoidHazardsShapeMode,
            "antivoid" to antiVoidGhostBlockMode,
            "velocity" to velocityStrafeMode,
        )
        return activeModuleNames.any { name ->
            val base = moduleBaseName(name)
            name !in excused && (modeDependent[base] ?: (base in LOCAL_MOVEMENT_MUTATORS ||
                (base in METEOR_ONLY_MUTATORS && name.endsWith(METEOR_SUFFIX))))
        }
    }

    private val verdicts = MutatorVerdictCache()

    /**
     * Evaluated once per client tick, prediction global generation (bumped by every module toggle) and [excused]
     * set. [excused] holds the exact module names whose effect the caller models itself (prediction service only).
     */
    internal fun localMutatorActive(player: Player, excused: Set<String> = emptySet()): Boolean {
        return verdicts.get(player.tickCount, PredictionEpoch.globalGeneration, excused) {
            val active = HashSet<String>()
            for (module in ModuleManager) {
                if (module.running) active.add(module.name)
            }
            hasLocalPhysicsMutator(
                abilitiesFlying = player.abilities.flying,
                activeModuleNames = active,
                avoidHazardsShapeMode = ModuleAvoidHazards.rewritesBlockShapes,
                antiVoidGhostBlockMode = ModuleAntiVoid.mode.activeMode === AntiVoidGhostBlockMode,
                velocityStrafeMode = ModuleVelocity.running && ModuleVelocity.modes.activeMode === VelocityStrafe,
                excused = excused,
                protocolPhysicsDivergent = ModuleProtocolAutoAdapter.shouldForceJvmPhysics(),
            )
        }
    }

    /**
     * Legacy pre-Track-2 check kept for regression compatibility; Track 2's 64-byte `PlayerSimState`
     * (offsets `56..59`) models Slowness, Swift Sneak, Dolphin's Grace, Soul Speed, and Using-Item
     * natively on both CPU and Metal GPU.
     */
    internal fun hasUnsupportedNativeMovementEffect(
        hasSlowness: Boolean,
        hasDolphinsGrace: Boolean,
        isSneakingWithSwiftSneak: Boolean,
    ): Boolean = hasSlowness || hasDolphinsGrace || isSneakingWithSwiftSneak

    /** Pure helper for [canUseForPlayer]; Slowness, Swift Sneak, Dolphin's Grace, Soul Speed, and Using-Item are supported natively. */
    internal fun isPlayerStateNativelySimulatable(
        isPassenger: Boolean,
        isSpectator: Boolean,
        isFallFlying: Boolean,
        abilitiesFlying: Boolean,
        absX: Double,
        absZ: Double,
    ): Boolean = !isPassenger &&
        !isSpectator &&
        !isFallFlying &&
        !abilitiesFlying &&
        absX <= MAX_NATIVE_ABS_XZ &&
        absZ <= MAX_NATIVE_ABS_XZ

    /**
     * True when [player]'s next ticks can be simulated natively: the scene ABI is loaded, the player's chunk
     * is mirrored, the player walks/swims/falls normally (no vehicle, elytra, creative flight or spectator),
     * and for the local player no movement-rewriting module is active. Far from the origin (float32 precision)
     * the JVM path is used. Slowness, Swift Sneak, Dolphin's Grace, Soul Speed, and Using-Item are simulated
     * natively via `PlayerSimState` offsets `56..59`.
     */
    fun canUseForPlayer(player: Player, isLocalPlayer: Boolean = player === mc.player): Boolean {
        if (TungstenWorldSync.simulationContext() == 0L) return false
        if (ModuleProtocolAutoAdapter.shouldForceJvmPhysics()) return false
        if (!isPlayerStateNativelySimulatable(
                isPassenger = player.isPassenger,
                isSpectator = player.isSpectator,
                isFallFlying = player.isFallFlying,
                abilitiesFlying = player.abilities.flying,
                absX = abs(player.x),
                absZ = abs(player.z),
            )
        ) {
            return false
        }
        if (!TungstenWorldSync.isChunkMirrored(player.blockX shr 4, player.blockZ shr 4)) return false
        return !isLocalPlayer || !localMutatorActive(player)
    }
}
