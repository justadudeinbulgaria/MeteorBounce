/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.events.BlockBreakingProgressEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.HealthUpdateEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeImGuiEngine
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.integration.theme.component.HudComponent
import net.ccbluex.liquidbounce.integration.theme.component.HudComponentManager
import net.ccbluex.liquidbounce.integration.theme.component.components.NativeHudComponent
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawLines
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.engine.type.Vec3f
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.AABB
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.exp
import kotlin.math.sin

/**
 * Smart Visuals & Adaptive HUD system.
 * Dynamically adjusts HUD element visibility based on game state (combat, flight, mining, idle),
 * surfaces contextual telemetry alerts, and highlights tactical hole safety visuals.
 */
object ModuleSmartVisuals : ClientModule(
    name = "SmartVisuals",
    category = ModuleCategories.RENDER,
    aliases = listOf("SmartUI", "AdaptiveHUD")
), ThunderModule {

    // Settings
    val adaptiveHud by boolean("AdaptiveHud", true)
    val combatTargetHudOnly by boolean("CombatTargetHudOnly", true)
    val smartElytraHud by boolean("SmartElytraHud", true)
    val telemetryAlerts by boolean("TelemetryAlerts", true)
    val holeSafetyVisuals by boolean("HoleSafetyVisuals", true)

    /**
     * Whether the adaptive visuals apply: the feature's switch while the master is on, else this module.
     * Read several times per HUD card per frame, so it asks the gate once.
     */
    internal val active: Boolean
        get() = SmartAutomation.allows(SmartFeature.SMART_VISUALS, masterOff = enabled)

    /** While the SmartAutomation master is on, the visuals run from their switch there. */
    override val running: Boolean
        get() = (super.running || ModuleSmartAutomation.running) && active

    /**
     * Checks if a module is managed or dynamically assisted by SmartVisuals.
     */
    fun isModuleActive(name: String): Boolean {
        if (!active) return false
        val baseName = name.replace(" - Meteor", "").replace(" - Wurst", "").trim()
        return when {
            baseName.equals("TargetHUD", ignoreCase = true) || baseName.equals("Target Hud", ignoreCase = true) ->
                combatTargetHudOnly || adaptiveHud
            baseName.equals("ElytraFly", ignoreCase = true) || baseName.equals("Elytra", ignoreCase = true) || baseName.equals("Elytra Flight Telemetry", ignoreCase = true) ->
                smartElytraHud || adaptiveHud
            baseName.equals("ServerTPS", ignoreCase = true) || baseName.equals("Server TPS", ignoreCase = true) || baseName.equals("Server TPS & Network", ignoreCase = true) ->
                telemetryAlerts
            baseName.equals("Consumed Memory", ignoreCase = true) || baseName.equals("Memory", ignoreCase = true) ->
                telemetryAlerts
            baseName.equals("HoleESP", ignoreCase = true) || baseName.equals("HoleVisuals", ignoreCase = true) || baseName.equals("HoleSnap", ignoreCase = true) ->
                holeSafetyVisuals
            baseName.equals("SmartVisuals", ignoreCase = true) || baseName.equals("SmartUI", ignoreCase = true) || baseName.equals("AdaptiveHUD", ignoreCase = true) -> true
            else -> false
        }
    }

    private val fadeSpeed by float("FadeSpeed", 6.0f, 1.0f..20.0f)
    private val holeScanRadius by int("HoleScanRadius", 6, 3..12, "m")

    enum class GameState(val displayName: String) {
        COMBAT("Combat"),
        FLIGHT("Flight"),
        MINING("Mining"),
        IDLE("Idle")
    }

    var currentGameState: GameState = GameState.IDLE
        private set

    private var lastNanoTime: Long = System.nanoTime()
    private var scanTickCounter: Int = 0

    private val componentOpacities = ConcurrentHashMap<HudComponent, Float>()

    data class HoleVisual(val pos: BlockPos, val type: ThunderHoleUtility.HoleType)
    private val safeHoles = CopyOnWriteArrayList<HoleVisual>()

    override fun onEnabled() {
        EventManager.callEvent(RefreshArrayListEvent)
    }

    override fun onDisabled() {
        resetState()
        // Reset all component opacities to full visibility when module is disabled
        for (key in componentOpacities.keys) {
            componentOpacities[key] = 1.0f
        }
        EventManager.callEvent(RefreshArrayListEvent)
    }

    fun resetState() {
        lastNanoTime = System.nanoTime()
        scanTickCounter = 0
        safeHoles.clear()
        componentOpacities.clear()
        currentGameState = GameState.IDLE
    }

    fun isCombatState(): Boolean = SmartContext.inCombat

    fun isLookingAtEnemyWithin8m(): Boolean {
        val player = mc.player ?: return false
        val pick = mc.crosshairPickEntity
        if (pick is LivingEntity && pick !== player && pick.isAlive && player.distanceTo(pick) <= 8.0f) {
            return true
        }
        val hit = findEntityInCrosshair(
            range = 8.0,
            rotation = Rotation(player.yRot, player.xRot)
        ) { entity ->
            entity is LivingEntity && entity !== player && entity.isAlive && !entity.isSpectator
        }
        return hit != null
    }

    /** Shared detection lives in [SmartContext]; building and pathing have no HUD profile of their own. */
    private fun evaluateGameState(): GameState = when (SmartContext.activity) {
        SmartContext.Activity.COMBAT -> GameState.COMBAT
        SmartContext.Activity.FLIGHT -> GameState.FLIGHT
        SmartContext.Activity.MINING -> GameState.MINING
        SmartContext.Activity.BUILDING, SmartContext.Activity.PATHING, SmartContext.Activity.IDLE -> GameState.IDLE
    }

    /** Built once per frame by [preOverlayHandler]; the enemy raycast runs only when a rule asks */
    private var frameSituation: SmartVisualsRules.Situation? = null

    private fun situation(): SmartVisualsRules.Situation? {
        val player = mc.player ?: return null
        val looking by lazy { isLookingAtEnemyWithin8m() }
        return SmartVisualsRules.Situation(
            state = currentGameState,
            adaptiveHud = adaptiveHud,
            combatTargetHudOnly = combatTargetHudOnly,
            smartElytraHud = smartElytraHud,
            telemetryAlerts = telemetryAlerts,
            inCombat = isCombatState(),
            lookingAtEnemy = { looking },
            flying = player.isFallFlying || player.abilities.flying,
            tpsAlert = isTpsAlertActive(),
            memoryAlert = isMemoryAlertActive(),
        )
    }

    fun getTargetOpacityForComponent(component: HudComponent): Float {
        if (!active) return 1.0f
        val situation = frameSituation ?: return 1.0f
        return SmartVisualsRules.targetOpacity((component as? NativeHudComponent)?.smartRole, situation)
    }

    fun shouldRenderComponent(component: HudComponent): Boolean {
        if (!active) return component.enabled
        if (!component.enabled) return false

        val opacity = getComponentOpacity(component)
        val target = getTargetOpacityForComponent(component)
        // If it has faded out to near-zero and target is near-zero, stop rendering
        return !(opacity <= 0.005f && target <= 0.005f)
    }

    fun getComponentOpacity(component: HudComponent): Float {
        if (!active) return 1.0f
        return componentOpacities.getOrDefault(component, 1.0f)
    }

    fun isTpsAlertActive(): Boolean {
        if (!active || !telemetryAlerts) return false
        val tps = getCurrentTps()
        return tps < 18.0f
    }

    fun isMemoryAlertActive(): Boolean {
        if (!active || !telemetryAlerts) return false
        val pct = getMemoryUsagePercent()
        return pct > 80.0
    }

    fun getCurrentTps(): Float {
        if (NativeImGuiEngine.isLoaded) {
            val perf = NativeImGuiEngine.samplePerformance()
            if (perf.currentTps > 0f) return perf.currentTps
        }
        return if (!ServerObserver.tps.isNaN()) ServerObserver.tps.toFloat() else 20.0f
    }

    fun getMemoryUsagePercent(): Double {
        val stats = if (NativeImGuiEngine.isLoaded) NativeImGuiEngine.sampleMemory() else null
        if (stats != null && stats.percent > 0.0) {
            return stats.percent
        }
        val runtime = Runtime.getRuntime()
        val max = runtime.maxMemory()
        val total = runtime.totalMemory()
        val free = runtime.freeMemory()
        val used = total - free
        return (used.toDouble() / max.toDouble()) * 100.0
    }

    fun getTpsAlertOutlineColor(): Color4b {
        val pulse = (sin(System.currentTimeMillis() * 0.006f) * 0.5f + 0.5f)
        val a = (170 + 80 * pulse).toInt().coerceIn(0, 255)
        return Color4b(239, 68, 68, a)
    }

    fun getMemoryAlertOutlineColor(): Color4b {
        val pulse = (sin(System.currentTimeMillis() * 0.006f) * 0.5f + 0.5f)
        val a = (170 + 80 * pulse).toInt().coerceIn(0, 255)
        return Color4b(245, 158, 11, a)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler

        currentGameState = evaluateGameState()

        // Hole safety scan: update holes around player every 3 ticks
        if (holeSafetyVisuals && (ModuleHoleSnap.enabled || ModuleThunderCrystal.enabled || isCombatState())) {
            if (++scanTickCounter >= 3) {
                scanTickCounter = 0
                updateSafeHoles(player, level)
            }
        } else {
            scanTickCounter = 0
            if (safeHoles.isNotEmpty()) {
                safeHoles.clear()
            }
        }
    }

    private fun updateSafeHoles(player: net.minecraft.world.entity.player.Player, level: net.minecraft.world.level.Level) {
        val origin = player.blockPosition()
        val radius = holeScanRadius
        val newHoles = ArrayList<HoleVisual>()

        for (x in -radius..radius) {
            for (z in -radius..radius) {
                if (x * x + z * z > radius * radius) continue
                for (y in -3..1) {
                    val pos = origin.offset(x, y, z)
                    val type = ThunderHoleUtility.checkHole(level, pos)
                    if (type != ThunderHoleUtility.HoleType.NONE) {
                        newHoles.add(HoleVisual(pos, type))
                    }
                }
            }
        }

        safeHoles.clear()
        safeHoles.addAll(newHoles)
    }

    @Suppress("unused")
    private val preOverlayHandler = handler<OverlayRenderEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) { _ ->
        if (SelfDestruct.isDestructed) return@handler

        // 1. Delta time update for smooth animations
        val now = System.nanoTime()
        val dt = ((now - lastNanoTime) / 1_000_000_000.0f).coerceIn(0.001f, 0.1f)
        lastNanoTime = now

        // 2. Interpolate opacities towards targets
        frameSituation = if (active) situation() else null
        val factor = (1.0f - exp(-fadeSpeed * dt)).coerceIn(0.0f, 1.0f)
        for (component in HudComponentManager.nativeComponentList) {
            val target = getTargetOpacityForComponent(component)
            val current = componentOpacities.getOrDefault(component, 1.0f)
            componentOpacities[component] = current + (target - current) * factor
        }
    }

    @Suppress("unused")
    private val worldRenderHandler = handler<WorldRenderEvent> { event ->
        if (!holeSafetyVisuals) return@handler
        if (!ModuleHoleSnap.enabled && !ModuleThunderCrystal.enabled && !isCombatState()) return@handler
        if (safeHoles.isEmpty()) return@handler

        val snapHole = ModuleHoleSnap.targetHole
        val time = System.currentTimeMillis() * 0.005f
        val snapPulse = (sin(time * 1.5f) * 0.5f + 0.5f)

        event.renderEnvironment {
            for (hole in safeHoles) {
                val isTarget = (hole.pos == snapHole)
                val (fillColor, outlineColor) = when {
                    isTarget -> {
                        val alpha = (180 + 75 * snapPulse).toInt().coerceIn(0, 255)
                        Color4b(250, 204, 21, 50) to Color4b(250, 204, 21, alpha)
                    }
                    hole.type == ThunderHoleUtility.HoleType.SINGLE_BEDROCK -> {
                        Color4b(16, 185, 129, 35) to Color4b(16, 185, 129, 220)
                    }
                    hole.type == ThunderHoleUtility.HoleType.SINGLE_OBSIDIAN -> {
                        Color4b(6, 182, 212, 35) to Color4b(6, 182, 212, 220)
                    }
                    else -> { // TWO_BLOCK
                        Color4b(168, 85, 247, 35) to Color4b(168, 85, 247, 220)
                    }
                }

                withPositionRelativeToCamera(hole.pos) {
                    drawBox(
                        AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
                        faceColor = fillColor,
                        outlineColor = outlineColor,
                        noDepthTest = true
                    )
                    drawLines(
                        outlineColor.argb,
                        Vec3f(0f, 1f, 0f), Vec3f(1f, 1f, 0f),
                        Vec3f(1f, 1f, 0f), Vec3f(1f, 1f, 1f),
                        Vec3f(1f, 1f, 1f), Vec3f(0f, 1f, 1f),
                        Vec3f(0f, 1f, 1f), Vec3f(0f, 1f, 0f)
                    )

                    if (isTarget) {
                        drawBox(
                            AABB(0.0, 1.0, 0.0, 1.0, 2.0, 1.0),
                            faceColor = Color4b(250, 204, 21, 25),
                            outlineColor = outlineColor.with(a = (outlineColor.a * 0.6f).toInt()),
                            noDepthTest = true
                        )
                    }
                }
            }
        }
    }
}
