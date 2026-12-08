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

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

/**
 * Byte-level codecs for the Tungsten C ABI structs (`TungstenTypes.hpp`): `PlayerSimState`,
 * `BoatSimState`, `ElytraSimState` (64 B each) and `ControlInput` (12 B). Kept apart from
 * [TungstenNative] so the downcall bridge stays small; offsets must match the native layout.
 */
@Suppress("MagicNumber")
internal object TungstenAbi {

    // PlayerSimState.flags (TungstenTypes.hpp)
    const val PSF_ON_GROUND = 1 shl 0
    const val PSF_SPRINTING = 1 shl 1
    const val PSF_SNEAKING = 1 shl 2
    const val PSF_TOUCHING_WATER = 1 shl 3
    const val PSF_SUBMERGED_WATER = 1 shl 4
    const val PSF_SWIMMING = 1 shl 5
    const val PSF_HORIZ_COLLISION = 1 shl 6
    const val PSF_VERT_COLLISION = 1 shl 7
    const val PSF_HIT_LETHAL_HAZARD = 1 shl 9
    const val PSF_TOUCHED_LAVA = 1 shl 10
    const val PSF_CLIMBING = 1 shl 11
    const val PSF_FALL_DAMAGED = 1 shl 12
    const val PSF_CLIP_LEDGED = 1 shl 13
    const val PSF_SLOW_FALLING = 1 shl 14
    const val PSF_GLIDING = 1 shl 15
    const val PSF_HAS_LEVITATION = 1 shl 16
    const val PSF_SUPPORTED = 1 shl 17
    const val BATCH_JOB_BYTES = 80L

    // PlayerSimState.effectFlags (offset 58, zero-init safe inside 64-byte POD)
    const val PEF_DOLPHINS_GRACE = 1 shl 0
    const val PEF_USING_ITEM = 1 shl 1
    const val PEF_STUCK_WEB = 1 shl 2
    const val PEF_STUCK_BERRY = 1 shl 3
    const val PEF_STUCK_POWDER = 1 shl 4
    private const val PEF_STUCK_MASK = PEF_STUCK_WEB or PEF_STUCK_BERRY or PEF_STUCK_POWDER

    // BoatSimState.boatStatus / oldBoatStatus (offsets 35..36, zero-init safe inside 64-byte POD)
    const val BOAT_STATUS_AUTO = 0
    const val BOAT_STATUS_IN_WATER = 1
    const val BOAT_STATUS_UNDER_WATER = 2
    const val BOAT_STATUS_UNDER_FLOWING_WATER = 3
    const val BOAT_STATUS_ON_LAND = 4
    const val BOAT_STATUS_IN_AIR = 5

    /** `TungstenMacroRequestPod`: throwawayCount appended at offset 80, so offsets 0..79 never move */
    const val MACRO_REQ_BYTES = 88L

    // ControlInput.flags
    const val CI_JUMP = 0x01
    const val CI_SNEAK = 0x02
    const val CI_SPRINT = 0x04
    const val CI_PADDLE_L = 0x08
    const val CI_PADDLE_R = 0x10
    const val CI_BOOST = 0x20
    const val CI_FORCE_SAFE_WALK = 0x40
    const val CI_IGNORE_LEDGE_CLIP = 0x80

    /** Encodes `TungstenMacroRequestPod` (`NativeTungstenBridge.hpp`, [MACRO_REQ_BYTES] bytes) into [req] */
    fun writeMacroRequest(req: MemorySegment, request: MacroPlanRequest) {
        req.fill(0)
        req.set(ValueLayout.JAVA_INT, 0L, request.startX)
        req.set(ValueLayout.JAVA_INT, 4L, request.startY)
        req.set(ValueLayout.JAVA_INT, 8L, request.startZ)
        req.set(ValueLayout.JAVA_INT, 12L, request.goalType.id)
        req.set(ValueLayout.JAVA_INT, 16L, request.goalX)
        req.set(ValueLayout.JAVA_INT, 20L, request.goalY)
        req.set(ValueLayout.JAVA_INT, 24L, request.goalZ)
        req.set(ValueLayout.JAVA_INT, 28L, request.radius)
        req.set(ValueLayout.JAVA_DOUBLE, 32L, request.startFeetY)
        req.set(ValueLayout.JAVA_FLOAT, 40L, request.primaryTimeoutMs)
        req.set(ValueLayout.JAVA_FLOAT, 44L, request.failureTimeoutMs)
        req.set(ValueLayout.JAVA_INT, 48L, request.maxFallNoWater)
        req.set(ValueLayout.JAVA_INT, 52L, request.worldBorderMinX)
        req.set(ValueLayout.JAVA_INT, 56L, request.worldBorderMaxX)
        req.set(ValueLayout.JAVA_INT, 60L, request.worldBorderMinZ)
        req.set(ValueLayout.JAVA_INT, 64L, request.worldBorderMaxZ)
        req.set(ValueLayout.JAVA_INT, 68L, request.maxNodeExpansions)
        req.set(ValueLayout.JAVA_BYTE, 72L, if (request.allowBreak) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 73L, if (request.allowPlace) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 74L, if (request.allowParkour) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 75L, if (request.allowSprint) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 76L, if (request.hasThrowaway) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 77L, if (request.hasWaterBucket) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 78L, if (request.hasBoat) 1 else 0)
        req.set(ValueLayout.JAVA_BYTE, 79L, if (request.canSwimLava) 1 else 0)
        req.set(ValueLayout.JAVA_INT, 80L, request.throwawayCount)
    }

    fun controlFlagsOf(u: NativeControlInput): Int {
        var f = 0
        if (u.jump) f = f or CI_JUMP
        if (u.sneak) f = f or CI_SNEAK
        if (u.sprint) f = f or CI_SPRINT
        if (u.paddleLeft) f = f or CI_PADDLE_L
        if (u.paddleRight) f = f or CI_PADDLE_R
        if (u.boost) f = f or CI_BOOST
        if (u.forceSafeWalk) f = f or CI_FORCE_SAFE_WALK
        if (u.ignoreLedgeClip) f = f or CI_IGNORE_LEDGE_CLIP
        return f
    }

    fun writeControl(buf: MemorySegment, offset: Long, u: NativeControlInput) {
        buf.set(ValueLayout.JAVA_BYTE, offset, u.forward.coerceIn(-1, 1).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 1L, u.strafe.coerceIn(-1, 1).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 2L, controlFlagsOf(u).toByte())
        buf.set(ValueLayout.JAVA_BYTE, offset + 3L, 0)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 4L, u.yawDelta)
        buf.set(ValueLayout.JAVA_FLOAT, offset + 8L, u.pitchDelta)
    }

    fun playerFlagsOf(state: PlayerPhysicsSnapshot): Int {
        var flags = 0
        if (state.onGround) flags = flags or PSF_ON_GROUND
        if (state.sprinting) flags = flags or PSF_SPRINTING
        if (state.sneaking) flags = flags or PSF_SNEAKING
        if (state.touchingWater) flags = flags or PSF_TOUCHING_WATER
        if (state.submergedWater) flags = flags or PSF_SUBMERGED_WATER
        if (state.swimming) flags = flags or PSF_SWIMMING
        if (state.horizCollision) flags = flags or PSF_HORIZ_COLLISION
        if (state.vertCollision) flags = flags or PSF_VERT_COLLISION
        if (state.hitLethalHazard) flags = flags or PSF_HIT_LETHAL_HAZARD
        if (state.touchedLava) flags = flags or PSF_TOUCHED_LAVA
        if (state.climbing) flags = flags or PSF_CLIMBING
        if (state.fallDamaged) flags = flags or PSF_FALL_DAMAGED
        if (state.clipLedged) flags = flags or PSF_CLIP_LEDGED
        if (state.slowFalling) flags = flags or PSF_SLOW_FALLING
        if (state.gliding) flags = flags or PSF_GLIDING
        if (state.levitationAmp >= 0) flags = flags or PSF_HAS_LEVITATION
        return flags
    }

    fun playerEffectFlagsOf(state: PlayerPhysicsSnapshot): Int {
        var flags = state.stuckFlags and PEF_STUCK_MASK
        if (state.dolphinsGrace) flags = flags or PEF_DOLPHINS_GRACE
        if (state.usingItem) flags = flags or PEF_USING_ITEM
        return flags
    }

    fun readPlayerState(buf: MemorySegment, base: Long): PlayerPhysicsSnapshot {
        val flags = buf.get(ValueLayout.JAVA_INT, base + 36L)
        val slownessLevel = buf.get(ValueLayout.JAVA_BYTE, base + 56L).toInt() and 0xFF
        val swiftSneakLevel = buf.get(ValueLayout.JAVA_BYTE, base + 57L).toInt() and 0xFF
        val effectFlags = buf.get(ValueLayout.JAVA_BYTE, base + 58L).toInt() and 0xFF
        val soulSpeedLevel = buf.get(ValueLayout.JAVA_BYTE, base + 59L).toInt() and 0xFF
        fun has(bit: Int) = (flags and bit) != 0
        return PlayerPhysicsSnapshot(
            x = buf.get(ValueLayout.JAVA_FLOAT, base),
            y = buf.get(ValueLayout.JAVA_FLOAT, base + 4L),
            z = buf.get(ValueLayout.JAVA_FLOAT, base + 8L),
            vx = buf.get(ValueLayout.JAVA_FLOAT, base + 12L),
            vy = buf.get(ValueLayout.JAVA_FLOAT, base + 16L),
            vz = buf.get(ValueLayout.JAVA_FLOAT, base + 20L),
            yaw = buf.get(ValueLayout.JAVA_FLOAT, base + 24L),
            pitch = buf.get(ValueLayout.JAVA_FLOAT, base + 28L),
            fallDistance = buf.get(ValueLayout.JAVA_FLOAT, base + 32L),
            onGround = has(PSF_ON_GROUND),
            sprinting = has(PSF_SPRINTING),
            sneaking = has(PSF_SNEAKING),
            touchingWater = has(PSF_TOUCHING_WATER),
            submergedWater = has(PSF_SUBMERGED_WATER),
            swimming = has(PSF_SWIMMING),
            horizCollision = has(PSF_HORIZ_COLLISION),
            pose = buf.get(ValueLayout.JAVA_BYTE, base + 40L).toInt() and 0xFF,
            jumpCooldown = buf.get(ValueLayout.JAVA_BYTE, base + 41L).toInt() and 0xFF,
            hurtTicks = buf.get(ValueLayout.JAVA_BYTE, base + 42L).toInt() and 0xFF,
            speedAmp = buf.get(ValueLayout.JAVA_BYTE, base + 43L).toInt(),
            jumpBoostAmp = buf.get(ValueLayout.JAVA_BYTE, base + 44L).toInt(),
            depthStrider = buf.get(ValueLayout.JAVA_BYTE, base + 45L).toInt() and 0xFF,
            hasLeatherBoots = buf.get(ValueLayout.JAVA_BYTE, base + 46L).toInt() != 0,
            vertCollision = has(PSF_VERT_COLLISION),
            clipLedged = has(PSF_CLIP_LEDGED),
            hitLethalHazard = has(PSF_HIT_LETHAL_HAZARD),
            touchedLava = has(PSF_TOUCHED_LAVA),
            climbing = has(PSF_CLIMBING),
            fallDamaged = has(PSF_FALL_DAMAGED),
            slowFalling = has(PSF_SLOW_FALLING),
            gliding = has(PSF_GLIDING),
            levitationAmp = if (has(PSF_HAS_LEVITATION)) buf.get(ValueLayout.JAVA_BYTE, base + 47L).toInt() else -1,
            hazardBits = buf.get(ValueLayout.JAVA_SHORT, base + 48L).toInt() and 0xFFFF,
            eyeHeight = buf.get(ValueLayout.JAVA_FLOAT, base + 52L),
            supported = has(PSF_SUPPORTED),
            boostTicks = buf.get(ValueLayout.JAVA_BYTE, base + 50L).toInt() and 0xFF,
            slownessAmp = if (slownessLevel > 0) slownessLevel - 1 else -1,
            swiftSneak = swiftSneakLevel,
            dolphinsGrace = (effectFlags and PEF_DOLPHINS_GRACE) != 0,
            usingItem = (effectFlags and PEF_USING_ITEM) != 0,
            stuckFlags = effectFlags and PEF_STUCK_MASK,
            soulSpeed = soulSpeedLevel,
        )
    }

    /** `TungstenBatchJob` (80 bytes, `NativeTungstenBridge.hpp`). */
    fun writeBatchJob(buf: MemorySegment, base: Long, job: BatchJobSpec) {
        buf.asSlice(base, BATCH_JOB_BYTES).fill(0)
        buf.set(ValueLayout.JAVA_INT, base, job.startIndex)
        buf.set(ValueLayout.JAVA_INT, base + 4L, job.model)
        buf.set(ValueLayout.JAVA_INT, base + 8L, job.ticks)
        buf.set(ValueLayout.JAVA_INT, base + 12L, job.inputOffset)
        buf.set(ValueLayout.JAVA_INT, base + 16L, job.inputCount)
        buf.set(ValueLayout.JAVA_INT, base + 20L, job.ignoreEntityId)
        buf.set(ValueLayout.JAVA_INT, base + 24L, job.outOffset)
        val ov = job.overrides
        buf.set(ValueLayout.JAVA_INT, base + 28L, ov.flags)
        buf.set(ValueLayout.JAVA_FLOAT, base + 32L, ov.jumpImpulse ?: 0f)
        buf.set(ValueLayout.JAVA_FLOAT, base + 36L, ov.stepHeight ?: 0f)
        buf.set(ValueLayout.JAVA_FLOAT, base + 40L, ov.velX ?: 0f)
        buf.set(ValueLayout.JAVA_FLOAT, base + 44L, ov.velY ?: 0f)
        buf.set(ValueLayout.JAVA_FLOAT, base + 48L, ov.velZ ?: 0f)
        job.ballistic?.let { b ->
            buf.set(ValueLayout.JAVA_FLOAT, base + 52L, b.gravity)
            buf.set(ValueLayout.JAVA_FLOAT, base + 56L, b.drag)
            buf.set(ValueLayout.JAVA_FLOAT, base + 60L, b.groundFriction)
            buf.set(ValueLayout.JAVA_FLOAT, base + 64L, b.halfWidth)
            buf.set(ValueLayout.JAVA_FLOAT, base + 68L, b.height)
        }
    }

    fun readControl(buf: MemorySegment, offset: Long): NativeControlInput {
        val f = buf.get(ValueLayout.JAVA_BYTE, offset + 2L).toInt() and 0xFF
        return NativeControlInput(
            forward = buf.get(ValueLayout.JAVA_BYTE, offset).toInt(),
            strafe = buf.get(ValueLayout.JAVA_BYTE, offset + 1L).toInt(),
            jump = f and CI_JUMP != 0,
            sneak = f and CI_SNEAK != 0,
            sprint = f and CI_SPRINT != 0,
            paddleLeft = f and CI_PADDLE_L != 0,
            paddleRight = f and CI_PADDLE_R != 0,
            boost = f and CI_BOOST != 0,
            yawDelta = buf.get(ValueLayout.JAVA_FLOAT, offset + 4L),
            pitchDelta = buf.get(ValueLayout.JAVA_FLOAT, offset + 8L),
            forceSafeWalk = f and CI_FORCE_SAFE_WALK != 0,
            ignoreLedgeClip = f and CI_IGNORE_LEDGE_CLIP != 0,
        )
    }

    fun writeSimState(buf: MemorySegment, state: SimStatePayload) {
        buf.fill(0)
        when (state) {
            is PlayerPhysicsSnapshot -> {
                buf.set(ValueLayout.JAVA_FLOAT, 0L, state.x)
                buf.set(ValueLayout.JAVA_FLOAT, 4L, state.y)
                buf.set(ValueLayout.JAVA_FLOAT, 8L, state.z)
                buf.set(ValueLayout.JAVA_FLOAT, 12L, state.vx)
                buf.set(ValueLayout.JAVA_FLOAT, 16L, state.vy)
                buf.set(ValueLayout.JAVA_FLOAT, 20L, state.vz)
                buf.set(ValueLayout.JAVA_FLOAT, 24L, state.yaw)
                buf.set(ValueLayout.JAVA_FLOAT, 28L, state.pitch)
                buf.set(ValueLayout.JAVA_FLOAT, 32L, state.fallDistance)
                buf.set(ValueLayout.JAVA_INT, 36L, playerFlagsOf(state))
                buf.set(ValueLayout.JAVA_BYTE, 40L, state.pose.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 41L, state.jumpCooldown.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 42L, state.hurtTicks.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 43L, state.speedAmp.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 44L, state.jumpBoostAmp.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 45L, state.depthStrider.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 46L, if (state.hasLeatherBoots) 1 else 0)
                buf.set(ValueLayout.JAVA_BYTE, 47L, state.levitationAmp.coerceIn(-1, 127).toByte())
                buf.set(ValueLayout.JAVA_BYTE, 50L, state.boostTicks.coerceIn(0, 255).toByte())
                buf.set(ValueLayout.JAVA_FLOAT, 52L, state.eyeHeight)
                val slownessLevel = if (state.slownessAmp >= 0) (state.slownessAmp + 1).coerceIn(1, 255) else 0
                buf.set(ValueLayout.JAVA_BYTE, 56L, slownessLevel.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 57L, state.swiftSneak.coerceIn(0, 3).toByte())
                buf.set(ValueLayout.JAVA_BYTE, 58L, playerEffectFlagsOf(state).toByte())
                buf.set(ValueLayout.JAVA_BYTE, 59L, state.soulSpeed.coerceIn(0, 3).toByte())
            }
            is BoatPhysicsSnapshot -> {
                buf.set(ValueLayout.JAVA_FLOAT, 0L, state.x)
                buf.set(ValueLayout.JAVA_FLOAT, 4L, state.y)
                buf.set(ValueLayout.JAVA_FLOAT, 8L, state.z)
                buf.set(ValueLayout.JAVA_FLOAT, 12L, state.vx)
                buf.set(ValueLayout.JAVA_FLOAT, 16L, state.vy)
                buf.set(ValueLayout.JAVA_FLOAT, 20L, state.vz)
                buf.set(ValueLayout.JAVA_FLOAT, 24L, state.yaw)
                buf.set(ValueLayout.JAVA_FLOAT, 28L, state.deltaRot)
                buf.set(ValueLayout.JAVA_BYTE, 32L, state.surface.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 35L, state.boatStatus.coerceIn(0, 5).toByte())
                buf.set(ValueLayout.JAVA_BYTE, 36L, state.oldBoatStatus.coerceIn(0, 5).toByte())
            }
            is ElytraPhysicsSnapshot -> {
                buf.set(ValueLayout.JAVA_FLOAT, 0L, state.x)
                buf.set(ValueLayout.JAVA_FLOAT, 4L, state.y)
                buf.set(ValueLayout.JAVA_FLOAT, 8L, state.z)
                buf.set(ValueLayout.JAVA_FLOAT, 12L, state.vx)
                buf.set(ValueLayout.JAVA_FLOAT, 16L, state.vy)
                buf.set(ValueLayout.JAVA_FLOAT, 20L, state.vz)
                buf.set(ValueLayout.JAVA_FLOAT, 24L, state.yaw)
                buf.set(ValueLayout.JAVA_FLOAT, 28L, state.pitch)
                buf.set(ValueLayout.JAVA_BYTE, 32L, state.boostTicks.toByte())
                buf.set(ValueLayout.JAVA_BYTE, 33L, state.rocketsUsed.toByte())
            }
        }
    }
}
