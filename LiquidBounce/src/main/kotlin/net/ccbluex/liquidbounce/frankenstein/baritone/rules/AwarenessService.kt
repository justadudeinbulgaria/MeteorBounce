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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.shouldAwarenessHandleEating
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseController
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartUtility
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.FallingBlock
import java.util.Locale

/** Whether a client module is on in any engine (LiquidBounce, Meteor, Wurst, …) */
internal object ClientModules {

    fun on(vararg names: String): Boolean = enabled(*names).isNotEmpty()

    /** Enabled modules that are one of [names] in any engine */
    fun enabled(vararg names: String): List<ClientModule> {
        val bases = names.map(::moduleBaseName).toSet()
        val members = names.flatMap { InterconnectManager.getFamilyByModule(it)?.memberNames ?: emptySet() }
            .map { it.lowercase(Locale.ENGLISH) }.toSet()
        return ModuleManager.filter { m ->
            m.enabled && (moduleBaseName(m.name) in bases || m.name.lowercase(Locale.ENGLISH) in members)
        }
    }

    /** A boolean option whose name contains [word] is on in [module] */
    fun optionOn(module: ClientModule, word: String): Boolean = module.collectValuesRecursively().any { v ->
        v !is ValueGroup && v.name.contains(word, ignoreCase = true) && v.get() == true
    }
}

/**
 * Makes Baritone use what the client is doing (spec §4): module links and situations become the
 * "awareness" override layer; Scaffold, Flight, ElytraFly and Freecam are switched off while
 * Baritone works and back on after; eating modules hold a short pause; the Auto load profile
 * follows server TPS.
 */
internal object AwarenessService : EventListener {

    private const val UPDATE_TICKS = 10
    private const val LOW_TPS = 15.0

    /** Settings only the NoFall link and only the lava option of the water-walk link set */
    private const val NO_FALL_SETTING = "maxFallHeightNoWater"
    private const val LAVA_WALK_SETTING = "assumeWalkOnLava"
    /** The owner of the pause held while an eating module eats. */
    internal const val EAT_OWNER = "eat"

    /** Above the boat pilot (FIRST_PRIORITY + 20) and the Tungsten engine (+ 10) */
    private const val EAT_RELEASE_PRIORITY: Short = (EventPriorityConvention.FIRST_PRIORITY + 25).toShort()

    private val WATER_WALK = arrayOf("LiquidWalk", "Jesus")
    private val PAUSED_MODULES = arrayOf("Scaffold", "Fly", "Flight", "ElytraFly", "FreeCam", "Spider", "Parkour", "Blink")
    private val AIRBORNE_MODULES = setOf("fly", "flight", "elytrafly")

    private val layerState = AwarenessLayerState { adjustments ->
        RuleOverrides.setLayer("awareness", adjustments.associate { a -> a.setting to { _: String -> a.value } })
        RuleOverrides.reconcile()
    }

    /** Link names that are on (set by ModuleBaritone; all by default) */
    var links: Set<String>
        get() = layerState.links
        set(value) {
            layerState.updateLinks(value)
        }

    /** Links temporarily suppressed by `SmartRecovery` after server lagbacks */
    var suppressedLinks: Set<String>
        get() = layerState.suppressedLinks
        set(value) {
            if (layerState.suppressedLinks == value) return
            val inWorld = BaritoneService.available &&
                (Minecraft.getInstance() as Minecraft?)?.let { it.player != null && it.level != null } == true
            if (inWorld) {
                layerState.setSuppressedLinksSilently(value)
                updateLayer()
            } else {
                layerState.updateSuppressedLinks(value)
            }
        }

    /** What the links change right now, for the Baritone screen */
    val current: List<Adjustment>
        get() = layerState.current

    @Volatile
    var situation = Situation("minecraft:overworld", highDanger = false, lowTps = false)
        private set

    /** Modules switched off while Baritone works, for the Baritone screen */
    val suspended: Set<String> get() = suspendedModules.toSet()

    /** Called when the Auto load profile decides High load on or off (set by ModuleBaritone) */
    var onAutoLoad: (Boolean) -> Unit = {}
    private val autoLoad = AutoLoad()
    val autoHighLoad: Boolean get() = autoLoad.highLoad

    private val suspendedModules = LinkedHashSet<String>()
    private val keptByUser = HashSet<String>()
    private var eating = false
    private var ticks = 0

    /** The gate as the last tick with Baritone available saw it */
    private var lastGate = LinkGate(masterOn = false, paused = false, allowUnsafe = false)

    /** The NoFall and lava-walk links as last reported to the action feed */
    private var dropsReported = false
    private var lavaReported = false

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        if (mc.level == null) return@handler
        situation = Situation(RulesService.dimension, SmartContext.danger == SmartContext.Danger.CRITICAL,
            HudTelemetry.tps?.let { it < LOW_TPS } ?: false)
        updateAutoLoad()
        val baritoneAvailable = BaritoneService.available
        if (baritoneAvailable) {
            // A change of the master, the pause or AllowUnsafe reaches Baritone on this tick, not up to
            // UPDATE_TICKS later: its assumptions (safe walk, auto tool, drops, lava) follow the gate
            val gate = SmartAutomation.snapshot().let { LinkGate(it.master, it.paused, it.allowUnsafe) }
            val gateChanged = linkGateChanged(lastGate, gate)
            lastGate = gate
            if (ticks++ % UPDATE_TICKS == 0 || gateChanged) updateLayer()
        }
        if (baritoneAvailable || ElytraPilot.active || TungstenEngine.isActive || suspendedModules.isNotEmpty()) {
            suspendModules(onGround = player.onGround(), isDeadOrDying = player.isDeadOrDying)
        }
        if (baritoneAvailable) {
            updateEating(player.isUsingItem && player.useItem.has(DataComponents.FOOD))
        }
    }

    /**
     * On the tick cruise takes a trip, a bite's pause is gone before anything reads it: this runs ahead of
     * the boat pilot and the Tungsten engine, which look at the pause earlier in the tick than [tickHandler].
     * With Cruise off it does nothing.
     */
    @Suppress("unused")
    private val eatReleaseHandler = handler<GameTickEvent>(priority = EAT_RELEASE_PRIORITY) {
        if (eating && CruiseController.suppressesEatPause) updateEating(false)
    }

    private fun updateAutoLoad() {
        if ("autoLoad" !in links) return
        val before = autoLoad.highLoad
        if (autoLoad.update(HudTelemetry.tps, System.currentTimeMillis()) != before) onAutoLoad(autoLoad.highLoad)
    }

    private fun updateLayer() {
        val player = mc.player ?: return
        val modules = ActiveModules(
            noFall = ClientModules.on("NoFall"),
            waterWalk = ClientModules.on(*WATER_WALK),
            lavaWalk = ClientModules.enabled(*WATER_WALK).any { ClientModules.optionOn(it, "lava") },
            safeWalk = ClientModules.on("SafeWalk", "Eagle") || ModuleSmartUtility.isModuleActive("SafeWalk"),
            step = ClientModules.on("Step"),
            autoTool = ClientModules.on("AutoTool") || ModuleSmartUtility.isModuleActive("AutoTool"),
            fastBreak = ClientModules.on("FastBreak", "SpeedMine"),
            hasThrowaway = hasUsableThrowaway(player),
        ).gated(
            noFall = SmartAutomation.allows(SmartFeature.NO_FALL_LINK),
            lavaWalk = SmartAutomation.allows(SmartFeature.LAVA_WALK_LINK),
        )
        layerState.updateSample(modules, situation, RulesService.planning())
        // Reported when Baritone is first told; with the master off nothing is told, so the edge waits for it
        val told = layerState.current.map { it.setting }
        val drops = NO_FALL_SETTING in told && SmartAutomation.masterOn
        val lava = LAVA_WALK_SETTING in told && SmartAutomation.masterOn
        if (drops && !dropsReported) SmartActions.report(SmartFeature.NO_FALL_LINK, "Baritone may drop with NoFall")
        if (lava && !lavaReported) SmartActions.report(SmartFeature.LAVA_WALK_LINK, "Baritone may walk on lava")
        dropsReported = drops
        lavaReported = lava
    }

    /**
     * Checks whether the player holds any usable throwaway block in inventory/offhand.
     * Prefers Baritone's configured `acceptableThrowawayItems` when available, falling back to
     * full-cube solid non-container, non-gravity blocks.
     */
    internal fun hasUsableThrowaway(player: LocalPlayer): Boolean {
        val level = mc.level ?: return true
        val configured = BaritoneService.getSetting("acceptableThrowawayItems")
            ?.split(',')
            ?.map { it.trim().removePrefix("minecraft:").lowercase(Locale.ENGLISH) }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
        val stacks = (0 until player.inventory.containerSize).asSequence().map { player.inventory.getItem(it) } +
            sequenceOf(player.offhandItem)
        return stacks.any { stack ->
            if (stack.isEmpty) return@any false
            val blockItem = stack.item as? BlockItem ?: return@any false
            val block = blockItem.block
            if (configured != null && configured.isNotEmpty()) {
                val id = BuiltInRegistries.BLOCK.getKey(block).path.lowercase(Locale.ENGLISH)
                id in configured
            } else {
                block !is EntityBlock && block !is FallingBlock &&
                    block.defaultBlockState().isCollisionShapeFullBlock(level, BlockPos.ZERO)
            }
        }
    }

    internal fun shouldSuspendModules(
        pauseModulesLinkOn: Boolean,
        baritoneActive: Boolean,
        rawProcess: BaritoneProcess,
        elytraPilotActive: Boolean,
        tungstenActive: Boolean,
    ): Boolean {
        if (!pauseModulesLinkOn) return false
        val baritoneGround = baritoneActive && rawProcess != BaritoneProcess.ELYTRA
        return baritoneGround || elytraPilotActive || tungstenActive
    }

    internal fun canSuspendModuleNow(
        moduleName: String,
        onGround: Boolean,
        elytraPilotActive: Boolean,
    ): Boolean = moduleBaseName(moduleName) !in AIRBORNE_MODULES || onGround || elytraPilotActive

    /**
     * While Baritone, ElytraPilot, or Tungsten works, modules that fight its movement are off.
     * Flight-like modules wait until the player stands on the ground unless [ElytraPilot] owns flight
     * (in which case ElytraFly/Fly must be suspended immediately even mid-air). A module the user
     * turns back on stays on for the rest of the task. Never releases modules on the death screen.
     */
    private fun suspendModules(onGround: Boolean, isDeadOrDying: Boolean) {
        val status = BaritoneService.status
        val elytraActive = ElytraPilot.active
        val working = shouldSuspendModules(
            pauseModulesLinkOn = "pauseModules" in links,
            baritoneActive = status.isActive,
            rawProcess = BaritoneService.rawProcess,
            elytraPilotActive = elytraActive,
            tungstenActive = TungstenEngine.isActive,
        )
        if (!working) {
            if (!isDeadOrDying) {
                releaseModules()
            }
            return
        }
        for (name in suspendedModules.toList()) {
            if (ModuleManager[name]?.enabled == true) {
                suspendedModules -= name
                keptByUser += name
            }
        }
        val switched = ArrayList<String>()
        for (module in ClientModules.enabled(*PAUSED_MODULES)) {
            if (module.name in keptByUser) continue
            if (!canSuspendModuleNow(module.name, onGround, elytraActive)) continue
            module.enabled = false
            suspendedModules += module.name
            switched += module.name
        }
        if (switched.isNotEmpty()) {
            notification("Baritone", "Turned off ${switched.joinToString()} while Baritone works", NotificationEvent.Severity.INFO)
        }
    }

    private fun releaseModules() {
        for (name in suspendedModules) ModuleManager[name]?.let { if (!it.enabled) it.enabled = true }
        suspendedModules.clear()
        keptByUser.clear()
    }

    private fun updateEating(now: Boolean) {
        // Meteor's AutoEat/AutoGap pause Baritone through Meteor's PathManagers; LiquidBounce's SmartEat
        // and Wurst's AutoEat have no Baritone hook of their own, so AwarenessService pauses for them.
        val eaters = ClientModules.enabled("SmartEat", "AutoEat", "AutoGap")
        val want = now && "eat" in links && BaritoneService.status.isActive &&
            shouldAwarenessHandleEating(eaters.map { it.name }) && !CruiseController.suppressesEatPause
        if (want == eating) return
        eating = want
        if (want) BaritonePauseArbiter.pause(EAT_OWNER, "eating") else BaritonePauseArbiter.resume(EAT_OWNER)
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> { event ->
        if (event.world != null) {
            // Switching dimensions while alive: restore suspended modules cleanly instead of dropping them.
            // If dead/respawning across dimensions, keep suspendedModules so the first alive tick restores them.
            val dead = (Minecraft.getInstance() as Minecraft?)?.player?.isDeadOrDying == true
            if (!dead) {
                releaseModules()
            }
        } else {
            // Leaving to title screen: modules like FreeCam disable on disconnect; drop tracking cleanly.
            suspendedModules.clear()
            keptByUser.clear()
        }
        suppressedLinks = emptySet()
        if (eating) BaritonePauseArbiter.resume(EAT_OWNER)
        eating = false
    }
}
