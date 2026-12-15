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
package net.ccbluex.liquidbounce.frankenstein.split

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.sounds.SoundSource
import org.lwjgl.glfw.GLFW
import org.lwjgl.system.MemoryStack
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val RENDER_THREAD_TIMEOUT_MS = 2000L
private const val MAC_FOCUS_FALLBACK_DELAY_MS = 50L
private const val OSASCRIPT_TIMEOUT_MS = 1500L

private data class WindowBaseline(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val decorated: Boolean,
    val fullscreen: Boolean,
    val maximized: Boolean,
)

private data class FrameInsets(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/**
 * Manages GLFW window tiling, baseline capture/restore, focus handoff, and transient
 * Focus-Follows-Audio muting for Split Client instances.
 */
object SplitWindowController {

    @Volatile
    private var baseline: WindowBaseline? = null

    @Volatile
    private var mutedBySplit: Boolean = false

    private val focusFallbackExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SplitFocusFallback").apply {
            isDaemon = true
        }
    }

    /**
     * Returns whether Focus-Follows-Audio has transiently muted all game audio for this instance.
     */
    @JvmStatic
    fun isMutedBySplit(): Boolean = mutedBySplit

    /**
     * Captures the window's pre-split position, size, decoration flag, and fullscreen state once.
     */
    fun captureBaselineIfNeeded() {
        if (baseline != null) {
            return
        }
        runOnRenderThread { mc ->
            if (baseline != null) {
                return@runOnRenderThread
            }
            val window = mc.window ?: return@runOnRenderThread
            val handle = window.handle()
            if (handle == 0L) {
                return@runOnRenderThread
            }
            val currentRect = queryWindowRect(handle)
            val decorated = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_DECORATED) == GLFW.GLFW_TRUE
            val maximized = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE
            baseline = WindowBaseline(
                x = currentRect.x,
                y = currentRect.y,
                width = currentRect.width,
                height = currentRect.height,
                decorated = decorated,
                fullscreen = window.isFullscreen,
                maximized = maximized,
            )
        }
    }

    /**
     * Tiles this window according to [role], [layout], [swapSides], and [borderless] (or places
     * it into [explicitRect] when provided by Primary), returning the `(primaryOuter, secondaryOuter)`
     * outer tile pair for the selected monitor.
     */
    @Suppress("LongParameterList")
    fun applySplitWindow(
        role: SplitRole,
        altLabel: String?,
        layout: SplitLayout,
        swapSides: Boolean,
        borderless: Boolean,
        explicitRect: SplitRect? = null,
    ): Pair<SplitRect, SplitRect>? = computeOnRenderThread { mc ->
        captureBaselineIfNeeded()

        val window = mc.window ?: return@computeOnRenderThread null
        val handle = window.handle()
        if (handle == 0L) {
            return@computeOnRenderThread null
        }

        if (window.isFullscreen) {
            window.toggleFullScreen()
            window.updateFullscreenIfChanged()
        }
        if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE ||
            GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE
        ) {
            GLFW.glfwRestoreWindow(handle)
        }

        val pair = resolveTilePair(handle, layout, swapSides, explicitRect)
            ?: return@computeOnRenderThread null
        val targetOuter = explicitRect ?: when (role) {
            SplitRole.SECONDARY -> pair.second
            SplitRole.PRIMARY, SplitRole.STANDALONE -> pair.first
        }

        applyWindowPlacement(handle, targetOuter, borderless)
        applySplitTitle(mc, role, altLabel)
        pair
    }

    /**
     * Restores the window to its pre-split baseline geometry, decoration, fullscreen mode,
     * and standard title, and clears any transient split audio mute.
     */
    fun restoreBaseline() {
        runOnRenderThread { mc ->
            if (mutedBySplit) {
                mutedBySplit = false
                mc.soundManager.refreshCategoryVolume(SoundSource.MASTER)
            }

            val saved = baseline ?: return@runOnRenderThread
            baseline = null
            restoreSavedWindowState(mc, saved)
        }
    }

    /**
     * Releases a grabbed mouse cursor before handing focus to the peer window.
     */
    fun releaseMouseAndPrepareFocusHandoff() {
        runOnRenderThread { mc ->
            if (mc.mouseHandler.isMouseGrabbed) {
                mc.mouseHandler.releaseMouse()
            }
        }
    }

    /**
     * Requests OS focus for this client window via GLFW, scheduling an asynchronous macOS
     * `osascript` frontmost fallback by current PID if the window remains unfocused after 50 ms.
     */
    fun focusThisWindow() {
        runOnRenderThread { mc ->
            val handle = mc.window?.handle() ?: return@runOnRenderThread
            if (handle == 0L) {
                return@runOnRenderThread
            }
            if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE) {
                GLFW.glfwRestoreWindow(handle)
            }
            GLFW.glfwShowWindow(handle)
            GLFW.glfwFocusWindow(handle)
        }

        if (isMacOs()) {
            val currentPid = ProcessHandle.current().pid()
            focusFallbackExecutor.schedule(
                {
                    if (!isWindowFocused()) {
                        activateMacProcessByPid(currentPid)
                    }
                },
                MAC_FOCUS_FALLBACK_DELAY_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    /**
     * Applies transient Focus-Follows-Audio muting via [MixinSoundEngine] and
     * [net.minecraft.client.sounds.SoundManager.refreshCategoryVolume] without mutating `mc.options`.
     */
    fun tickFocusAndAudio(splitActive: Boolean, focusFollowsAudio: Boolean) {
        if (!splitActive || !focusFollowsAudio) {
            if (mutedBySplit) {
                runOnRenderThread { mc ->
                    applyFocusAudioTransition(
                        splitActive = false,
                        focusFollowsAudio = false,
                        windowFocused = true,
                    ) {
                        mc.soundManager.refreshCategoryVolume(SoundSource.MASTER)
                    }
                }
            }
            return
        }

        val focused = isWindowFocused()
        val shouldMute = !focused
        if (shouldMute != mutedBySplit) {
            runOnRenderThread { mc ->
                applyFocusAudioTransition(
                    splitActive = true,
                    focusFollowsAudio = true,
                    windowFocused = focused,
                ) {
                    mc.soundManager.refreshCategoryVolume(SoundSource.MASTER)
                }
            }
        }
    }

    internal inline fun applyFocusAudioTransition(
        splitActive: Boolean,
        focusFollowsAudio: Boolean,
        windowFocused: Boolean,
        refreshMasterVolume: () -> Unit,
    ): Boolean {
        val shouldMute = splitActive && focusFollowsAudio && !windowFocused
        if (shouldMute == mutedBySplit) {
            return false
        }
        mutedBySplit = shouldMute
        refreshMasterVolume()
        return true
    }

    internal fun resetMuteStateForTest() {
        mutedBySplit = false
    }

    /**
     * Returns whether this client window currently holds OS input focus.
     */
    fun isWindowFocused(): Boolean {
        val mc = Minecraft.getInstance() ?: return false
        val window = mc.window ?: return false
        if (RenderSystem.isOnRenderThread()) {
            val handle = window.handle()
            if (handle != 0L) {
                return GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE
            }
        }
        return mc.isWindowActive
    }
}

private inline fun runOnRenderThread(crossinline action: (Minecraft) -> Unit) {
    val mc = Minecraft.getInstance() ?: return
    if (RenderSystem.isOnRenderThread()) {
        action(mc)
    } else {
        mc.execute { action(mc) }
    }
}

private inline fun <T> computeOnRenderThread(crossinline action: (Minecraft) -> T?): T? {
    val mc = Minecraft.getInstance() ?: return null
    if (RenderSystem.isOnRenderThread()) {
        return action(mc)
    }
    val future = CompletableFuture<T?>()
    mc.execute {
        runCatching { action(mc) }
            .onSuccess { future.complete(it) }
            .onFailure { future.completeExceptionally(it) }
    }
    return runCatching { future.get(RENDER_THREAD_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
}

private fun resolveTilePair(
    handle: Long,
    layout: SplitLayout,
    swapSides: Boolean,
    explicitRect: SplitRect?,
): Pair<SplitRect, SplitRect>? {
    val monitorAreas = queryMonitorWorkAreas()
    if (monitorAreas.isEmpty()) {
        return explicitRect?.let { it to it }
    }
    val currentRect = queryWindowRect(handle)
    val center = (currentRect.x + currentRect.width / 2) to (currentRect.y + currentRect.height / 2)
    val bestIdx = SplitWindowGeometry.selectBestMonitorIndex(center, monitorAreas)
    return SplitWindowGeometry.computeTilePair(monitorAreas[bestIdx], layout, swapSides)
}

private fun applyWindowPlacement(
    handle: Long,
    targetOuter: SplitRect,
    borderless: Boolean,
) {
    GLFW.glfwSetWindowAttrib(
        handle,
        GLFW.GLFW_DECORATED,
        if (borderless) GLFW.GLFW_FALSE else GLFW.GLFW_TRUE,
    )

    val insets = if (borderless) {
        FrameInsets(0, 0, 0, 0)
    } else {
        queryWindowFrameInsets(handle)
    }

    val innerRect = SplitWindowGeometry.insetForWindowDecorations(
        outer = targetOuter,
        frameLeft = insets.left,
        frameTop = insets.top,
        frameRight = insets.right,
        frameBottom = insets.bottom,
        borderless = borderless,
    )

    GLFW.glfwSetWindowPos(handle, innerRect.x, innerRect.y)
    GLFW.glfwSetWindowSize(handle, innerRect.width, innerRect.height)
}

private fun restoreSavedWindowState(mc: Minecraft, saved: WindowBaseline) {
    val window = mc.window ?: return
    val handle = window.handle()
    if (handle == 0L) {
        return
    }

    GLFW.glfwSetWindowAttrib(
        handle,
        GLFW.GLFW_DECORATED,
        if (saved.decorated) GLFW.GLFW_TRUE else GLFW.GLFW_FALSE,
    )

    if (saved.fullscreen != window.isFullscreen) {
        window.toggleFullScreen()
        window.updateFullscreenIfChanged()
    }
    if (!saved.fullscreen) {
        if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_MAXIMIZED) == GLFW.GLFW_TRUE) {
            GLFW.glfwRestoreWindow(handle)
        }
        GLFW.glfwSetWindowPos(handle, saved.x, saved.y)
        GLFW.glfwSetWindowSize(handle, saved.width, saved.height)
        if (saved.maximized) {
            GLFW.glfwMaximizeWindow(handle)
        }
    }

    mc.updateTitle()
}

private fun applySplitTitle(mc: Minecraft, role: SplitRole, altLabel: String?) {
    val window = mc.window ?: return
    when (role) {
        SplitRole.PRIMARY -> window.setTitle("MeteorBounce [Main]")
        SplitRole.SECONDARY -> {
            val label = altLabel?.takeIf { it.isNotBlank() } ?: "Alt"
            window.setTitle("MeteorBounce [$label]")
        }
        SplitRole.STANDALONE -> mc.updateTitle()
    }
}

private fun queryMonitorWorkAreas(): List<SplitRect> {
    val monitors = GLFW.glfwGetMonitors() ?: return emptyList()
    val areas = ArrayList<SplitRect>(monitors.remaining())
    MemoryStack.stackPush().use { stack ->
        val xBuf = stack.mallocInt(1)
        val yBuf = stack.mallocInt(1)
        val wBuf = stack.mallocInt(1)
        val hBuf = stack.mallocInt(1)
        for (i in 0 until monitors.remaining()) {
            val monitorHandle = monitors.get(i)
            GLFW.glfwGetMonitorWorkarea(monitorHandle, xBuf, yBuf, wBuf, hBuf)
            val w = wBuf.get(0)
            val h = hBuf.get(0)
            if (w > 0 && h > 0) {
                areas.add(SplitRect(xBuf.get(0), yBuf.get(0), w, h))
            }
        }
    }
    return areas
}

private fun queryWindowRect(handle: Long): SplitRect =
    MemoryStack.stackPush().use { stack ->
        val xBuf = stack.mallocInt(1)
        val yBuf = stack.mallocInt(1)
        val wBuf = stack.mallocInt(1)
        val hBuf = stack.mallocInt(1)
        GLFW.glfwGetWindowPos(handle, xBuf, yBuf)
        GLFW.glfwGetWindowSize(handle, wBuf, hBuf)
        SplitRect(xBuf.get(0), yBuf.get(0), wBuf.get(0), hBuf.get(0))
    }

private fun queryWindowFrameInsets(handle: Long): FrameInsets =
    MemoryStack.stackPush().use { stack ->
        val leftBuf = stack.mallocInt(1)
        val topBuf = stack.mallocInt(1)
        val rightBuf = stack.mallocInt(1)
        val bottomBuf = stack.mallocInt(1)
        GLFW.glfwGetWindowFrameSize(handle, leftBuf, topBuf, rightBuf, bottomBuf)
        FrameInsets(leftBuf.get(0), topBuf.get(0), rightBuf.get(0), bottomBuf.get(0))
    }

private fun isMacOs(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("mac")

private fun activateMacProcessByPid(pid: Long) {
    runCatching {
        val script = "tell application \"System Events\" to set frontmost of " +
            "first process whose unix id is $pid to true"
        val process = ProcessBuilder("osascript", "-e", script)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(OSASCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
        }
    }
}
