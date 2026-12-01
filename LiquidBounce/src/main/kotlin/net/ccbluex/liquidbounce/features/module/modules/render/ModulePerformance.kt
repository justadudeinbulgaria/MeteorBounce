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

@file:Suppress("CognitiveComplexMethod", "ReturnCount", "UnusedParameter", "LongMethod")

package net.ccbluex.liquidbounce.features.module.modules.render

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import net.ccbluex.liquidbounce.event.events.GameRenderEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeFastMath
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.backends.cef.CefBrowser
import net.ccbluex.liquidbounce.integration.backend.browser.IntegrationBrowserSettings
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.raytracing.hasLineOfSight
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.decoration.HangingEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import kotlin.time.Duration.Companion.seconds

/**
 * High-performance rendering & memory optimizer providing dynamic entity distance culling,
 * occlusion culling, off-screen projection optimizations, fast Meteor pipeline passes,
 * and background memory trims.
 */
object ModulePerformance : ClientModule("Performance", ModuleCategories.RENDER) {

    val entityCulling by boolean("EntityCulling", true)
    val maxMobDistance by float("MaxMobDistance", 48f, 16f..128f)
    val maxItemDistance by float("MaxItemDistance", 24f, 8f..64f)
    val maxDecorativeDistance by float("MaxDecorativeDistance", 24f, 8f..64f)
    val cullOccluded by boolean("CullOccluded", false)
    val cullInvisible by boolean("CullInvisible", true)
    val fastMeteor by boolean("FastMeteorPipeline", true)

    val throttleBrowserWhenInGame by boolean("ThrottleBrowserWhenInGame", false)
    val browserIdleFps by int("BrowserIdleFPS", 60, 15..144, "fps")
    val autoMemoryTrim by boolean("AutoMemoryTrim", true)
    val trimIntervalSeconds by int("TrimInterval", 120, 30..600, "s")

    val uncapFps by boolean("UncapFps", true).onChanged {
        if (it) applyUncappedFps()
    }

    var nativeOptimizer by boolean("NativeOptimizer", true)
        .onChanged { NativeGraphicsOptimizer.enabled = it }
    val fastMath by boolean("FastMathLookup", true)
    val fastExplosionExposure by boolean("FastExplosionExposure", true)
    var bboxCache by boolean("BboxProjectionCache", true)
        .onChanged { NativeGraphicsOptimizer.cacheBoundingBoxes = it }

    /** Baritone's chunk caching and block scans through the native library (falls back to Java) */
    var nativeBaritone by boolean("NativeBaritone", true)

    @Volatile
    private var syncingAutomationToggle = false

    var throttleRenderForAutomation by boolean("ThrottleRenderForAutomation", true).onChanged { next ->
        if (!syncingAutomationToggle) {
            syncingAutomationToggle = true
            try {
                net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.ComputeBoostSettings
                    .setThrottleFromMirror(next)
            } finally {
                syncingAutomationToggle = false
            }
        }
    }

    internal fun syncThrottleMirror(next: Boolean) {
        if (syncingAutomationToggle || throttleRenderForAutomation == next) return
        syncingAutomationToggle = true
        try {
            throttleRenderForAutomation = next
        } finally {
            syncingAutomationToggle = false
        }
    }

    @Volatile
    var automationMobDistanceOverride: Float? = null

    val effectiveMaxMobDistance: Float
        get() = automationMobDistanceOverride ?: maxMobDistance

    override fun onEnabled() {
        applyUncappedFps()
        updateBrowserThrottling(mc.gui.screen() != null)
    }

    private fun applyUncappedFps() {
        mc.execute {
            if (running && uncapFps && !AutomationRenderThrottle.isThrottlingActive) {
                mc.options.enableVsync().set(false)
                mc.options.framerateLimit().set(260)
            }
        }
    }

    @Suppress("unused")
    private val renderStartHandler = handler<GameRenderEvent> {
        NativeGraphicsOptimizer.onRenderFrameStart()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        UniversalRotationBridge.clearCache()
        NativeGraphicsOptimizer.onRenderFrameStart()
        applyUncappedFps()
        updateBrowserThrottling(false)
    }

    @Suppress("unused")
    private val screenThrottleHandler = handler<ScreenEvent> { event ->
        if (!running || !throttleBrowserWhenInGame) return@handler
        updateBrowserThrottling(event.screen != null)
    }

    fun updateBrowserThrottling(hasScreen: Boolean) {
        val backend = BrowserBackendManager.backend ?: return
        val inWorld = mc.player != null && mc.level != null
        for (browser in backend.browsers) {
            val api = (browser as? CefBrowser)?.browserApi ?: continue
            try {
                if (!browser.visible) {
                    api.setWindowlessFrameRate(5)
                } else if (!inWorld || hasScreen) {
                    api.setWindowlessFrameRate(60)
                } else {
                    // In-game HUD overlay: keep fluid 60 FPS to prevent HUD jitter/stutter
                    val targetFps = if (throttleBrowserWhenInGame) browserIdleFps.coerceAtLeast(30) else 60
                    api.setWindowlessFrameRate(targetFps)
                }
            } catch (_: Throwable) {}
        }
    }

    @Suppress("unused")
    private val memoryCleaner = tickHandler(Dispatchers.Default) {
        if (!autoMemoryTrim || !running) {
            delay(10.seconds)
            return@tickHandler
        }

        val runtime = Runtime.getRuntime()
        val usedMem = runtime.totalMemory() - runtime.freeMemory()
        val maxMem = runtime.maxMemory()
        val usageRatio = usedMem.toDouble() / maxMem.toDouble()

        // Only suggest GC if memory usage is critically high (>92%) to avoid stuttering
        if (usageRatio > 0.92) {
            System.gc()
        }

        delay(trimIntervalSeconds.seconds)
    }

    @JvmStatic
    fun shouldCullEntity(entity: Entity, x: Double, y: Double, z: Double): Boolean {
        if (!running || !entityCulling) return false

        val localPlayer = mc.player ?: return false
        if (entity === localPlayer) return false

        // Always render players
        if (entity is Player) return false

        // Type-based distance culling
        val maxDist = when (entity) {
            is ItemEntity -> maxItemDistance
            is ArmorStand, is HangingEntity -> maxDecorativeDistance
            is LivingEntity -> {
                if (cullInvisible && entity.isInvisible && !entity.hasGlowingTag() && !ModuleTrueSight.running) {
                    NativeGraphicsOptimizer.culledEntitiesCount.incrementAndGet()
                    return true
                }
                effectiveMaxMobDistance
            }
            else -> effectiveMaxMobDistance
        }

        val maxDistSq = (maxDist * maxDist).toDouble()

        if (fastMath) {
            if (!NativeFastMath.isWithinDistanceSq(entity.x, entity.y, entity.z, localPlayer.x, localPlayer.y, localPlayer.z, maxDistSq)) {
                NativeGraphicsOptimizer.culledEntitiesCount.incrementAndGet()
                return true
            }
        } else {
            val distSq = entity.distanceToSqr(localPlayer)
            if (distSq > maxDistSq) {
                NativeGraphicsOptimizer.culledEntitiesCount.incrementAndGet()
                return true
            }
        }

        // Occlusion culling for distant entities obstructed by opaque blocks
        if (cullOccluded) {
            val distSq = entity.distanceToSqr(localPlayer)
            if (distSq > 16.0 && !hasLineOfSight(localPlayer.eyePosition, entity.eyePosition, localPlayer)) {
                NativeGraphicsOptimizer.culledEntitiesCount.incrementAndGet()
                return true
            }
        }

        return false
    }
}
