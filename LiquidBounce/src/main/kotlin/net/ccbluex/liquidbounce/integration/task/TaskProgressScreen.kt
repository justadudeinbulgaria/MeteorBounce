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

package net.ccbluex.liquidbounce.integration.task

import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.isBrowserDisabled
import net.ccbluex.liquidbounce.integration.loading.MeteorSimulation
import net.ccbluex.liquidbounce.integration.loading.NativeMeteorSplashRenderer
import net.ccbluex.liquidbounce.integration.task.type.ResourceTask
import net.ccbluex.liquidbounce.integration.task.type.Task
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.collection.Pools
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.ccbluex.liquidbounce.utils.text.formatAsCapacity
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.Component
import net.minecraft.util.ARGB
import java.text.DecimalFormat
import kotlin.math.roundToInt

/**
 * Screen that displays TaskManager progress
 */
class TaskProgressScreen(
    title: String,
    private val taskManager: TaskManager
) : Screen(title.asPlainText()) {

    private val percentFormat = DecimalFormat("0.0")

    override fun extractRenderState(context: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        context.fill(0, 0, width, height, NativeMeteorSplashRenderer.BACKDROP_COLOR)
        NativeMeteorSplashRenderer.renderBackdropAndMeteors(context, width, height, 1.0f)
        NativeMeteorSplashRenderer.renderLogo(context, width, height, -1)

        val cx = width / 2
        val waterY = MeteorSimulation.waterlineY(height).roundToInt()
        val progress = taskManager.progress
        val textLines = getTaskLines(progress)

        val barWidth = (width * 0.48f).roundToInt().coerceIn(180, 360)
        val barX = cx - barWidth / 2
        val neededBelow = 24 + font.lineHeight + 4 + textLines.size * (font.lineHeight + 2)
        val barY = (waterY + 18).coerceAtMost((height - neededBelow).coerceAtLeast(32))

        NativeMeteorSplashRenderer.renderProgressBar(
            graphics = context,
            x = barX,
            y = barY,
            width = barWidth,
            height = 5,
            progress = progress,
            alpha = 1.0f,
        )

        var yOffset = barY + 14
        context.centeredText(
            font,
            title.string,
            cx,
            yOffset,
            ARGB.color(245, 240, 230, 255),
        )
        yOffset += font.lineHeight + 4

        for ((index, line) in textLines.withIndex()) {
            val color = if (index == 0) {
                ARGB.color(230, 196, 138, 255)
            } else {
                ARGB.color(195, 176, 158, 212)
            }
            context.centeredText(font, line, cx, yOffset, color)
            yOffset += font.lineHeight + 2
        }
    }

    private fun getTaskLines(progress: Float): List<Component> {
        val activeTasks = taskManager.getActiveTasks()
        val speed = formatTotalSpeed(activeTasks)

        // Prepare text to display
        val textLines = mutableListOf<Component>()
        textLines.add("Total: ${percentFormat.format(progress * 100)}%$speed".asPlainText())

        activeTasks.take(3).forEach { task ->
            textLines.add(Pools.buildStringPooled {
                append(task.name)
                append(": ")
                append(percentFormat.format(task.progress * 100))
                append('%')
                append(formatTotalSpeed(listOf(task)))
            }.asPlainText(ChatFormatting.GRAY))
        }

        if (activeTasks.size > 3) {
            textLines.add("... and ${activeTasks.size - 3} more tasks".asPlainText(ChatFormatting.GRAY))
        }
        return textLines
    }

    private fun formatTotalSpeed(tasks: List<Task>): String {
        val total = calculateTotalSpeed(tasks)

        return if (total > 0) {
            " (${total.formatAsCapacity()}/s)"
        } else {
            ""
        }
    }

    private fun calculateTotalSpeed(tasks: List<Task>): Long {
        return tasks.filter { task ->
            !task.isCompleted
        }.sumOf { task ->
            ((task as? ResourceTask)?.speed ?: 0L) + calculateTotalSpeed(task.subTasks.values.toList())
        }
    }

    override fun tick() {
        if (taskManager.isCompleted && (BrowserBackendManager.backend?.isInitialized == true || isBrowserDisabled)) {
            mc.gui.setScreen(TitleScreen())
        }
    }

    override fun shouldCloseOnEsc() = false

    override fun isPauseScreen() = false

}
