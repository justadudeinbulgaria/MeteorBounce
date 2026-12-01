/*
 * This file is part of MeteorBounce / Frankenstein.
 * In-game configuration screen for Cev UI elements, XP GUI styles, and Native Graphics optimizations.
 */
package net.ccbluex.liquidbounce.frankenstein.screens

import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.AntiCheatDiagnosticsHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.DurabilityStatusHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ElytraTelemetryHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GameStatsDashboardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.UnifiedModulesHudComponent
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.wurstclient.WurstClient

import net.ccbluex.liquidbounce.render.withPush
import net.ccbluex.liquidbounce.frankenstein.WurstBridge
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.input.KeyEvent
import org.lwjgl.glfw.GLFW
import kotlin.math.max
import kotlin.math.min

class CevUiSettingsScreen(private val prevScreen: Screen?) : Screen(Component.literal("Cev UI & Graphics Settings")) {

    private var scrollOffset = 0
    private val settingWidgets = mutableListOf<AbstractWidget>()
    private val totalContentHeight = 8 * 24

    override fun init() {
        settingWidgets.clear()
        val centerX = width / 2
        val btnW = min(150, (width - 40) / 2)
        val col1X = centerX - btnW - 5
        val col2X = centerX + 5
        val btnH = 20

        var rowY = 34

        fun addRow(w1: Button, w2: Button) {
            settingWidgets.add(w1)
            settingWidgets.add(w2)
            addRenderableWidget(w1)
            addRenderableWidget(w2)
            rowY += 24
        }

        // Row 1: XP Style Layout & Keyboard Layout
        addRow(
            Button.builder(Component.literal("XP Style: ${CevFeatures.preferredAltGui.name}")) { btn ->
                val nextMode = CevFeatures.cycleAltGuiMode()
                btn.message = Component.literal("XP Style: ${nextMode.name}")
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("Visual Keymap UI...")) {
                CevFeatures.openKeyboardBinds(this)
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 2: Native HUDs (Elytra Telemetry & Game Stats)
        addRow(
            Button.builder(Component.literal("Elytra Telemetry: " + if (ElytraTelemetryHudComponent.enabled) "ON" else "OFF")) { btn ->
                ElytraTelemetryHudComponent.enabled = !ElytraTelemetryHudComponent.enabled
                btn.message = Component.literal("Elytra Telemetry: " + if (ElytraTelemetryHudComponent.enabled) "ON" else "OFF")
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("Game Stats Dashboard: " + if (GameStatsDashboardHudComponent.enabled) "ON" else "OFF")) { btn ->
                GameStatsDashboardHudComponent.enabled = !GameStatsDashboardHudComponent.enabled
                btn.message = Component.literal("Game Stats Dashboard: " + if (GameStatsDashboardHudComponent.enabled) "ON" else "OFF")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 3: Native HUDs (Durability & Unified Modules)
        addRow(
            Button.builder(Component.literal("Durability Status: " + if (DurabilityStatusHudComponent.enabled) "ON" else "OFF")) { btn ->
                DurabilityStatusHudComponent.enabled = !DurabilityStatusHudComponent.enabled
                btn.message = Component.literal("Durability Status: " + if (DurabilityStatusHudComponent.enabled) "ON" else "OFF")
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("Unified Modules HUD: " + if (UnifiedModulesHudComponent.enabled) "ON" else "OFF")) { btn ->
                UnifiedModulesHudComponent.enabled = !UnifiedModulesHudComponent.enabled
                btn.message = Component.literal("Unified Modules HUD: " + if (UnifiedModulesHudComponent.enabled) "ON" else "OFF")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 4: AntiCheat Diagnostics & ChestSearch Preview
        addRow(
            Button.builder(Component.literal("AntiCheat Diagnostics: " + if (AntiCheatDiagnosticsHudComponent.enabled) "ON" else "OFF")) { btn ->
                AntiCheatDiagnosticsHudComponent.enabled = !AntiCheatDiagnosticsHudComponent.enabled
                btn.message = Component.literal("AntiCheat Diagnostics: " + if (AntiCheatDiagnosticsHudComponent.enabled) "ON" else "OFF")
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("ChestSearch Preview: " + (if (isWurstReady() && WurstClient.INSTANCE.hax.chestSearchHack.isEnabled) "ON" else "OFF"))) { btn ->
                CevFeatures.toggleChestSearch()
                val state = if (isWurstReady() && WurstClient.INSTANCE.hax.chestSearchHack.isEnabled) "ON" else "OFF"
                btn.message = Component.literal("ChestSearch Preview: $state")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 5: Quick Shulker Trigger & UI-Utils Container Hack
        addRow(
            Button.builder(Component.literal("Trigger Quick Shulker")) {
                CevFeatures.openQuickShulker()
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("UI-Utils Suite: " + (if (isWurstReady() && WurstClient.INSTANCE.hax.uiUtilsHack.isEnabled) "ON" else "OFF"))) { btn ->
                CevFeatures.toggleUiUtils()
                val state = if (isWurstReady() && WurstClient.INSTANCE.hax.uiUtilsHack.isEnabled) "ON" else "OFF"
                btn.message = Component.literal("UI-Utils Suite: $state")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 6: Graphics Handling (Native SIMD Math & BBox Projection Cache)
        addRow(
            Button.builder(Component.literal("Native SIMD Math: " + if (NativeGraphicsOptimizer.enabled) "ON" else "OFF")) { btn ->
                NativeGraphicsOptimizer.enabled = !NativeGraphicsOptimizer.enabled
                btn.message = Component.literal("Native SIMD Math: " + if (NativeGraphicsOptimizer.enabled) "ON" else "OFF")
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("BBox Matrix Cache: " + if (NativeGraphicsOptimizer.cacheBoundingBoxes) "ON" else "OFF")) { btn ->
                NativeGraphicsOptimizer.cacheBoundingBoxes = !NativeGraphicsOptimizer.cacheBoundingBoxes
                btn.message = Component.literal("BBox Matrix Cache: " + if (NativeGraphicsOptimizer.cacheBoundingBoxes) "ON" else "OFF")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 7: Launchers (Dynamic WorldMap & Opponent Inspector)
        addRow(
            Button.builder(Component.literal("Open WorldMap Screen")) {
                CevFeatures.openWorldMap()
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("Open Opponent Inspector")) {
                CevFeatures.openOpponentInspector(this)
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Row 8: Launchers (UI-Utils Scanner & Server Intel)
        addRow(
            Button.builder(Component.literal("UI-Utils Scanner Screen")) {
                CevFeatures.openUiUtilsScanner(this)
            }.bounds(col1X, rowY, btnW, btnH).build(),
            Button.builder(Component.literal("Server Intel: " + (if (isWurstReady() && WurstClient.INSTANCE.hax.serverIntelHack.isEnabled) "ON" else "OFF"))) { btn ->
                CevFeatures.toggleServerIntel()
                val state = if (isWurstReady() && WurstClient.INSTANCE.hax.serverIntelHack.isEnabled) "ON" else "OFF"
                btn.message = Component.literal("Server Intel: $state")
            }.bounds(col2X, rowY, btnW, btnH).build()
        )

        // Footer Done button
        addRenderableWidget(
            Button.builder(Component.literal("Done")) {
                onClose()
            }.bounds(centerX - 100, height - 26, 200, 20).build()
        )

        updatePositions()
    }

    private fun updatePositions() {
        val availableHeight = height - 64
        val maxScroll = max(0, totalContentHeight - availableHeight)
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)

        val startY = 34
        for (i in settingWidgets.indices step 2) {
            val rowIndex = i / 2
            val targetY = startY + rowIndex * 24 - scrollOffset
            val w1 = settingWidgets[i]
            val w2 = settingWidgets[i + 1]

            w1.y = targetY
            w2.y = targetY

            val isVisible = targetY in 30..(height - 50)
            w1.visible = isVisible
            w2.visible = isVisible
        }
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        val availableHeight = height - 64
        val maxScroll = max(0, totalContentHeight - availableHeight)
        if (maxScroll > 0) {
            scrollOffset = (scrollOffset - verticalAmount * 24).toInt().coerceIn(0, maxScroll)
            updatePositions()
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
    }

    override fun keyPressed(input: KeyEvent): Boolean {
        if (input.key == GLFW.GLFW_KEY_ESCAPE) {
            onClose()
            return true
        }

        val availableHeight = height - 64
        val maxScroll = max(0, totalContentHeight - availableHeight)
        if (maxScroll > 0) {
            when (input.key) {
                GLFW.GLFW_KEY_UP -> {
                    scrollOffset = (scrollOffset - 24).coerceIn(0, maxScroll)
                    updatePositions()
                    return true
                }
                GLFW.GLFW_KEY_DOWN -> {
                    scrollOffset = (scrollOffset + 24).coerceIn(0, maxScroll)
                    updatePositions()
                    return true
                }
                GLFW.GLFW_KEY_PAGE_UP -> {
                    scrollOffset = (scrollOffset - availableHeight).coerceIn(0, maxScroll)
                    updatePositions()
                    return true
                }
                GLFW.GLFW_KEY_PAGE_DOWN -> {
                    scrollOffset = (scrollOffset + availableHeight).coerceIn(0, maxScroll)
                    updatePositions()
                    return true
                }
            }
        }
        return super.keyPressed(input)
    }

    // INSTANCE and hax are never null, so checking them said "ready" even when the sandbox failed to start
    private fun isWurstReady(): Boolean = WurstBridge.sandboxState == WurstBridge.SandboxState.ONLINE

    override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        super.extractRenderState(context, mouseX, mouseY, delta)

        // Title at y=8, stats subtitle at y=20 (eliminates overlap completely on narrow widths)
        context.centeredText(font, title, width / 2, 8, 0xFFFFFFFF.toInt())

        val savedOps = NativeGraphicsOptimizer.savedMatrixOpsCount.get()
        val culled = NativeGraphicsOptimizer.culledEntitiesCount.get()
        val statsText = "Saved Matrix Ops: $savedOps | Culled: $culled".asPlainText()
        context.centeredText(font, statsText, width / 2, 20, 0xFF00FF88.toInt())

        // Scrollbar if content exceeds available height
        val availableHeight = height - 64
        val maxScroll = max(0, totalContentHeight - availableHeight)
        if (maxScroll > 0) {
            val startY = 34
            val scrollRatio = availableHeight.toFloat() / totalContentHeight.toFloat()
            val barH = max(16, (availableHeight * scrollRatio).toInt())
            val barY = startY + ((scrollOffset.toFloat() / maxScroll) * (availableHeight - barH)).toInt()
            val barX = width - 12
            context.fill(barX, startY, barX + 4, startY + availableHeight, 0x40000000)
            context.fill(barX, barY, barX + 4, barY + barH, 0xFF00FF88.toInt())
        }
    }

    override fun isPauseScreen() = false

    override fun onClose() {
        minecraft.gui.setScreen(prevScreen)
    }
}
