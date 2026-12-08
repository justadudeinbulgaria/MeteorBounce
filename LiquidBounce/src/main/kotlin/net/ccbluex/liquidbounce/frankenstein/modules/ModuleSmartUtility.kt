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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.events.BlockBreakingProgressEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.PlayerSafeWalkEvent
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.event.events.UseCooldownEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.ccbluex.liquidbounce.utils.entity.getMovementDirectionOfInput
import net.ccbluex.liquidbounce.utils.entity.useItem
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findBestToolToMineBlock
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.tags.FluidTags
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.FishingRodItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.core.SectionPos
import kotlin.math.cos
import kotlin.math.sin

/**
 * Smart Context Utility Automation Module
 *
 * Context-aware utility helpers (auto tool, safe-walk assist, fast place, auto fish, hole alerts)
 * that activate based on what the player is doing.
 */
private const val VANILLA_MIN_MOTION = 0.003
private const val AUTO_TOOL_LEASE_OWNER = "SmartUtility:AutoTool"
private const val SAFE_WALK_LEASE_OWNER = "SmartUtility:SafeWalk"
private const val FAST_PLACE_LEASE_OWNER = "SmartUtility:FastPlace"
private const val UTILITY_LEASE_TTL_TICKS = 3

object ModuleSmartUtility : ClientModule(
    name = "SmartUtility",
    category = ModuleCategories.PLAYER
) {

    // Configurable options
    internal var autoTool by boolean("AutoTool", true)
    internal var safeWalkAssist by boolean("SafeWalkAssist", true)
    internal var smartFastPlace by boolean("SmartFastPlace", true)
    internal var smartAutoFish by boolean("SmartAutoFish", false)
    internal var combatHoleAlert by boolean("CombatHoleAlert", true)

    /**
     * While the SmartAutomation master is on, the helpers run from their own switches behind the gate,
     * whether or not this module is enabled.
     */
    override val running: Boolean
        get() = super.running || ModuleSmartAutomation.running

    /**
     * Checks if a module is managed or dynamically assisted by SmartUtility. A helper the gate holds back
     * (paused, or unsafe without AllowUnsafe) is not active, so nothing relies on it.
     */
    fun isModuleActive(name: String): Boolean {
        if (!enabled && !SmartAutomation.masterOn) return false
        val baseName = name.replace(" - Meteor", "").replace(" - Wurst", "").trim()
        return when {
            baseName.equals("AutoTool", ignoreCase = true) ->
                autoTool && SmartAutomation.available(SmartFeature.AUTO_TOOL)
            baseName.equals("SafeWalk", ignoreCase = true) ->
                safeWalkAssist && SmartAutomation.available(SmartFeature.SAFE_WALK)
            baseName.equals("FastPlace", ignoreCase = true) || baseName.equals("FastUse", ignoreCase = true) ->
                smartFastPlace && SmartAutomation.available(SmartFeature.FAST_PLACE)
            baseName.equals("AutoFish", ignoreCase = true) ->
                smartAutoFish && SmartAutomation.available(SmartFeature.AUTO_FISH)
            baseName.equals("HoleSnap", ignoreCase = true) || baseName.equals("Blocker", ignoreCase = true) ->
                combatHoleAlert && SmartAutomation.available(SmartFeature.HOLE_ALERT)
            baseName.equals("SmartUtility", ignoreCase = true) -> true
            else -> false
        }
    }

    // AutoTool state & hysteresis
    private var originalSlot: Int? = null
    private var miningHysteresisTicks: Int = 0
    private const val MINING_HYSTERESIS_MAX = 5

    // AutoFish state machine & hysteresis
    private enum class FishPhase {
        IDLE,
        REELING,
        RECASTING
    }

    private var fishPhase = FishPhase.IDLE
    private var fishTimer = 0
    private var caughtSplash = false

    // Combat Hole Alert state & hysteresis
    private var lastHolePos: BlockPos? = null
    private var holeAlertCooldown = 0

    override fun onEnabled() {
        EventManager.callEvent(RefreshArrayListEvent)
    }

    override fun onDisabled() {
        val player = mc.player
        if (player != null) {
            restoreSlot(player)
        }
        resetAllState()
        EventManager.callEvent(RefreshArrayListEvent)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetAllState()
    }

    private fun resetAllState() {
        ConflictMonitor.leases.releaseOwner(AUTO_TOOL_LEASE_OWNER)
        ConflictMonitor.leases.releaseOwner(SAFE_WALK_LEASE_OWNER)
        ConflictMonitor.leases.releaseOwner(FAST_PLACE_LEASE_OWNER)
        originalSlot = null
        miningHysteresisTicks = 0
        fishPhase = FishPhase.IDLE
        fishTimer = 0
        caughtSplash = false
        lastHolePos = null
        holeAlertCooldown = 0
    }

    /* -------------------------------------------------------------------------
     * 1. AutoTool
     * ------------------------------------------------------------------------- */

    @Suppress("unused")
    private val blockAttackHandler = handler<BlockAttackEvent> { event ->
        if (!autoTool || !SmartAutomation.allows(SmartFeature.AUTO_TOOL)) return@handler
        handleMiningTarget(event.pos)
    }

    @Suppress("unused")
    private val blockBreakingHandler = handler<BlockBreakingProgressEvent> { event ->
        if (!autoTool || !SmartAutomation.allows(SmartFeature.AUTO_TOOL)) return@handler
        handleMiningTarget(event.pos)
    }

    private fun handleMiningTarget(pos: BlockPos) {
        val player = mc.player ?: return
        val level = mc.level ?: return

        // Defer to a dedicated hotbar user (any engine's AutoTool, VeinMiner, crystal auras...),
        // a higher-priority lease (SurvivalSupervisor, Tungsten), or a silent switch in progress
        val hotbarBlocked = ConflictMonitor.leases.isBlockedFor(
            ConflictMonitor.Resource.HOTBAR,
            AUTO_TOOL_LEASE_OWNER,
            LeasePriority.UTILITY_ASSIST,
        )
        if (SilentHotbar.isSlotModified() ||
            hotbarBlocked ||
            ConflictMonitor.otherClaimants(ConflictMonitor.Resource.HOTBAR).isNotEmpty()
        ) {
            // Forget the remembered slot: restoring it later would override the other module's choice
            ConflictMonitor.leases.release(ConflictMonitor.Resource.HOTBAR, AUTO_TOOL_LEASE_OWNER)
            originalSlot = null
            miningHysteresisTicks = 0
            return
        }
        val state = level.getBlockState(pos)
        if (state.isAir || state.getDestroySpeed(level, pos) < 0f) return

        val bestSlot = Slots.Hotbar.findBestToolToMineBlock(state)?.hotbarIndex ?: return
        val leased = ConflictMonitor.leases.acquire(
            resource = ConflictMonitor.Resource.HOTBAR,
            owner = AUTO_TOOL_LEASE_OWNER,
            priority = LeasePriority.UTILITY_ASSIST,
            reason = "AutoTool mining",
            ttlTicks = MINING_HYSTERESIS_MAX + 1,
        )
        if (!leased) {
            originalSlot = null
            miningHysteresisTicks = 0
            return
        }

        // If not currently mining, remember previous slot
        if (originalSlot == null) {
            originalSlot = player.inventory.selectedSlot
        }

        // Switch to best tool
        if (player.inventory.selectedSlot != bestSlot) {
            player.inventory.selectedSlot = bestSlot
            SmartActions.report(
                SmartFeature.AUTO_TOOL,
                "AutoTool → ${player.inventory.getItem(bestSlot).hoverName.string}",
            )
        }

        // Keep hysteresis window active
        miningHysteresisTicks = MINING_HYSTERESIS_MAX
    }

    private fun restoreSlot(player: Player) {
        val targetSlot = originalSlot
        originalSlot = null
        miningHysteresisTicks = 0
        val blocked = ConflictMonitor.leases.isBlockedFor(
            ConflictMonitor.Resource.HOTBAR,
            AUTO_TOOL_LEASE_OWNER,
            LeasePriority.UTILITY_ASSIST,
        )
        ConflictMonitor.leases.release(ConflictMonitor.Resource.HOTBAR, AUTO_TOOL_LEASE_OWNER)
        if (!blocked && targetSlot != null && targetSlot in 0..8 && player.inventory.selectedSlot != targetSlot) {
            player.inventory.selectedSlot = targetSlot
        }
    }

    /* -------------------------------------------------------------------------
     * 2. SafeWalkAssist
     * ------------------------------------------------------------------------- */

    @Suppress("unused")
    private val safeWalkHandler = handler<PlayerSafeWalkEvent> { event ->
        if (!safeWalkAssist || !SmartAutomation.allows(SmartFeature.SAFE_WALK)) {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.MOVEMENT, SAFE_WALK_LEASE_OWNER)
            return@handler
        }
        // Simulated input construction fires PlayerSafeWalkEvent again: never recurse (Review Focus #4)
        SafeWalkReentrancyGuard.runIfNotEntered { assistSafeWalk(event) }
    }

    private fun assistSafeWalk(event: PlayerSafeWalkEvent) {
        val player = mc.player ?: return
        val level = mc.level ?: return

        // Only assist when standing on ground, not flying, swimming, or riding
        if (!player.onGround() || player.isInWater || player.isInLava || player.isFallFlying || player.abilities.flying) {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.MOVEMENT, SAFE_WALK_LEASE_OWNER)
            return
        }
        if (ConflictMonitor.leases.isBlockedFor(
                ConflictMonitor.Resource.MOVEMENT,
                SAFE_WALK_LEASE_OWNER,
                LeasePriority.UTILITY_ASSIST,
            )
        ) {
            return
        }

        val input = DirectionalInput(player.input)
        val hasInput = input.isMoving
        // Vanilla only zeroes a velocity component below 0.003 b/t: slower residual sliding (blue ice decays
        // ~10 %/tick) still carries a clamped player past the edge if the assist lets go too early
        val v = player.deltaMovement
        val hasMovement = kotlin.math.abs(v.x) >= VANILLA_MIN_MOTION || kotlin.math.abs(v.z) >= VANILLA_MIN_MOTION

        if (!hasInput && !hasMovement) {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.MOVEMENT, SAFE_WALK_LEASE_OWNER)
            return
        }

        val moveYaw = if (hasInput) {
            getMovementDirectionOfInput(player.yRot, input)
        } else {
            player.getMovementDirectionOfInput()
        }

        val rad = Math.toRadians(moveYaw.toDouble())
        val dirX = -sin(rad)
        val dirZ = cos(rad)

        if (isLethalDropOrVoidAhead(player, level, dirX, dirZ) || SafeWalkTrajectoryEvaluator.isLocalMomentumCarryingOffLedge(player, level.minY, input)) {
            val leased = ConflictMonitor.leases.acquire(
                resource = ConflictMonitor.Resource.MOVEMENT,
                owner = SAFE_WALK_LEASE_OWNER,
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "SafeWalk edge protection",
                ttlTicks = UTILITY_LEASE_TTL_TICKS,
            )
            if (leased) {
                event.isSafeWalk = true
                SmartActions.report(SmartFeature.SAFE_WALK, "SafeWalk stopped you at an edge")
            }
        } else {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.MOVEMENT, SAFE_WALK_LEASE_OWNER)
        }
    }


    private fun isLethalDropOrVoidAhead(player: LocalPlayer, level: ClientLevel, dirX: Double, dirZ: Double): Boolean {
        val stepDistances = doubleArrayOf(0.35, 0.65)
        for (dist in stepDistances) {
            val testX = player.x + dirX * dist
            val testZ = player.z + dirZ * dist
            val blockX = Mth.floor(testX)
            val blockZ = Mth.floor(testZ)
            val startY = Mth.floor(player.y)

            val groundPos = BlockPos(blockX, startY - 1, blockZ)
            val groundState = level.getBlockState(groundPos)
            if (!groundState.getCollisionShape(level, groundPos).isEmpty) {
                continue
            }

            var safeLanding = false
            for (dy in 1..4) {
                val checkY = startY - dy
                if (checkY < level.minY) {
                    return true
                }
                val checkPos = BlockPos(blockX, checkY, blockZ)
                val state = level.getBlockState(checkPos)
                val fluid = level.getFluidState(checkPos)

                if ((!fluid.isEmpty && fluid.`is`(FluidTags.WATER)) ||
                    state.`is`(Blocks.COBWEB) ||
                    state.`is`(Blocks.SLIME_BLOCK)
                ) {
                    safeLanding = true
                    break
                }

                val shape = state.getCollisionShape(level, checkPos)
                if (!shape.isEmpty) {
                    if (dy <= 3) {
                        safeLanding = true
                    }
                    break
                }
            }

            if (!safeLanding) {
                return true
            }
        }
        return false
    }

    /* -------------------------------------------------------------------------
     * 3. SmartFastPlace
     * ------------------------------------------------------------------------- */

    @Suppress("unused")
    private val useCooldownHandler = handler<UseCooldownEvent> { event ->
        if (!smartFastPlace || !SmartAutomation.allows(SmartFeature.FAST_PLACE)) return@handler

        val player = mc.player ?: return@handler
        if (ConflictMonitor.leases.isBlockedFor(
                ConflictMonitor.Resource.INTERACTION,
                FAST_PLACE_LEASE_OWNER,
                LeasePriority.UTILITY_ASSIST,
            )
        ) {
            return@handler
        }
        val mainHand = player.mainHandItem
        val offHand = player.offhandItem

        // Only speed up block placement when holding blocks. Keep normal speed for weapons and items.
        val isHoldingBlock = mainHand.item is BlockItem || (mainHand.isEmpty && offHand.item is BlockItem)
        if (isHoldingBlock) {
            val leased = ConflictMonitor.leases.acquire(
                resource = ConflictMonitor.Resource.INTERACTION,
                owner = FAST_PLACE_LEASE_OWNER,
                priority = LeasePriority.UTILITY_ASSIST,
                reason = "FastPlace block building",
                ttlTicks = UTILITY_LEASE_TTL_TICKS,
            )
            if (leased) {
                event.cooldown = 0
                SmartActions.report(SmartFeature.FAST_PLACE, "FastPlace on (building)")
            }
        }
    }

    /* -------------------------------------------------------------------------
     * 4. SmartAutoFish
     * ------------------------------------------------------------------------- */

    @Suppress("unused")
    private val soundPacketHandler = handler<PacketEvent> { event ->
        // Not gated: this can run on the netty thread and only sets a flag, the gated tick acts on it
        if (!smartAutoFish) return@handler
        val packet = event.packet as? ClientboundSoundPacket ?: return@handler
        val player = mc.player ?: return@handler
        val bobber = player.fishing?.takeIf { !it.isRemoved } ?: return@handler

        if (packet.sound.value() == SoundEvents.FISHING_BOBBER_SPLASH) {
            val distSq = bobber.position().distanceToSqr(packet.x, packet.y, packet.z)
            if (distSq <= 4.0 && fishPhase == FishPhase.IDLE) {
                caughtSplash = true
            }
        }
    }

    private fun findFishingRodHand(player: LocalPlayer): InteractionHand? {
        return when {
            player.mainHandItem.item is FishingRodItem -> InteractionHand.MAIN_HAND
            player.offhandItem.item is FishingRodItem -> InteractionHand.OFF_HAND
            else -> null
        }
    }

    /* -------------------------------------------------------------------------
     * 5. CombatHoleAlert & General Tick Handling
     * ------------------------------------------------------------------------- */

    @Suppress("unused")
    private val gameTickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler
        val gameMode = mc.gameMode

        // 1. AutoTool tick hysteresis & continuous mining tracking
        if (autoTool && SmartAutomation.allows(SmartFeature.AUTO_TOOL)) {
            val isAttackingBlock = (gameMode?.isDestroying == true || mc.options.keyAttack.isDown) &&
                (mc.hitResult as? BlockHitResult)?.type == HitResult.Type.BLOCK

            if (isAttackingBlock) {
                val hit = mc.hitResult as BlockHitResult
                handleMiningTarget(hit.blockPos)
            } else if (originalSlot != null) {
                val hotbarBlocked = ConflictMonitor.leases.isBlockedFor(
                    ConflictMonitor.Resource.HOTBAR,
                    AUTO_TOOL_LEASE_OWNER,
                    LeasePriority.UTILITY_ASSIST,
                )
                if (hotbarBlocked) {
                    originalSlot = null
                    miningHysteresisTicks = 0
                } else if (miningHysteresisTicks > 0) {
                    miningHysteresisTicks--
                } else {
                    restoreSlot(player)
                }
            }
        } else if (originalSlot != null) {
            restoreSlot(player)
        }

        // 2. SmartAutoFish state machine tick
        if (smartAutoFish && SmartAutomation.allows(SmartFeature.AUTO_FISH)) {
            val rodHand = findFishingRodHand(player)
            if (rodHand == null) {
                fishPhase = FishPhase.IDLE
                fishTimer = 0
                caughtSplash = false
            } else {
                when (fishPhase) {
                    FishPhase.IDLE -> {
                        if (caughtSplash) {
                            caughtSplash = false
                            fishPhase = FishPhase.REELING
                            fishTimer = 3 // Reaction delay
                        }
                    }
                    FishPhase.REELING -> {
                        if (fishTimer > 0) {
                            fishTimer--
                        } else {
                            useItem(rodHand)
                            SmartActions.report(SmartFeature.AUTO_FISH, "AutoFish reeled in")
                            fishPhase = FishPhase.RECASTING
                            fishTimer = 14 // Wait for bobber retraction before recasting
                        }
                    }
                    FishPhase.RECASTING -> {
                        if (fishTimer > 0) {
                            fishTimer--
                        } else {
                            useItem(rodHand)
                            fishPhase = FishPhase.IDLE
                        }
                    }
                }
            }
        } else if (fishPhase != FishPhase.IDLE || caughtSplash) {
            // A bite heard while the gate refuses must not reel in a later cast
            fishPhase = FishPhase.IDLE
            fishTimer = 0
            caughtSplash = false
        }

        // 3. CombatHoleAlert tick
        if (combatHoleAlert && SmartAutomation.allows(SmartFeature.HOLE_ALERT)) {
            if (holeAlertCooldown > 0) {
                holeAlertCooldown--
            }

            val inPvp = CombatManager.isInCombat || level.players().any { other ->
                other != player && other.isAlive && player.distanceToSqr(other) <= 400.0
            }

            if (!inPvp) {
                lastHolePos = null
            } else {
                val feetPos = player.blockPosition()
                val isUnsafeHole = checkIsUnsafeHole(level, feetPos)

                if (isUnsafeHole) {
                    if (feetPos != lastHolePos && holeAlertCooldown <= 0) {
                        lastHolePos = feetPos
                        holeAlertCooldown = 40 // 2 second hysteresis cooldown

                        // Sound ping
                        mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.0f))

                        // Chat notification (+ nearest physically reachable safe hole when native sim is up)
                        val escape = HoleSnapPlanner.nearestReachableSafeHole(player, range = 6, maxTicks = 25)?.let { (h, ticks) ->
                            " §7| Nearest safe hole: (${h.x}, ${h.y}, ${h.z}) (~${ticks}t)"
                        }.orEmpty()
                        chat("§c[SmartUtility] §eAlert: Entered unsafe hole! (§7Missing blast protection§e)$escape", this)
                    }
                } else if (lastHolePos != null) {
                    lastHolePos = null
                }
            }
        } else if (lastHolePos != null) {
            lastHolePos = null
            holeAlertCooldown = 0
        }
    }

    private fun checkIsUnsafeHole(level: Level, pos: BlockPos): Boolean {
        if (pos.y < level.minY + 1 || pos.y > level.maxY - 2) return false
        if (!level.hasChunk(SectionPos.blockToSectionCoord(pos.x), SectionPos.blockToSectionCoord(pos.z))) return false

        // Feet and head must be replaceable
        if (!ThunderHoleUtility.isReplaceable(level, pos) || !ThunderHoleUtility.isReplaceable(level, pos.above())) {
            return false
        }

        // Floor must be solid
        val floorPos = pos.below()
        if (ThunderHoleUtility.isReplaceable(level, floorPos)) {
            return false
        }

        // Count solid walls around feet
        val solidWalls = ThunderHoleUtility.VECTOR_PATTERN.count {
            !ThunderHoleUtility.isReplaceable(level, pos.offset(it))
        }

        // If at least 3 walls are solid, the player is inside a hole depression
        if (solidWalls >= 3) {
            return !ThunderHoleUtility.isSafeHole(level, pos)
        }

        // Check 2-block hole depression
        if (solidWalls == 2) {
            for (vec in ThunderHoleUtility.VECTOR_PATTERN) {
                val neighbor = pos.offset(vec)
                if (ThunderHoleUtility.isReplaceable(level, neighbor) && ThunderHoleUtility.isReplaceable(level, neighbor.above())) {
                    val neighborFloor = neighbor.below()
                    if (!ThunderHoleUtility.isReplaceable(level, neighborFloor)) {
                        val neighborSolidWalls = ThunderHoleUtility.VECTOR_PATTERN.count {
                            neighbor.offset(it) != pos && !ThunderHoleUtility.isReplaceable(level, neighbor.offset(it))
                        }
                        if (neighborSolidWalls >= 2) {
                            return !ThunderHoleUtility.isSafeHole(level, pos)
                        }
                    }
                }
            }
        }

        return false
    }
}
