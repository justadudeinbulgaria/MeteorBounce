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
package net.ccbluex.liquidbounce.integration.loading

import net.ccbluex.liquidbounce.common.ClientLogoTexture
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.util.ARGB
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal class MeteorParticle(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var size: Float,
    var bounces: Int,
    var maxBounces: Int,
)

internal class SplashRipple(
    val x: Float,
    val y: Float,
    var radius: Float,
    val maxRadius: Float,
    var alpha: Float,
)

/**
 * Lightweight deterministic red-meteor & purple-water physics simulation shared
 * by all pre-CEF and pre-ready native loading surfaces.
 */
internal class MeteorSimulation(
    val meteors: MutableList<MeteorParticle> = mutableListOf(),
    seed: Long = DEFAULT_SEED,
) {
    val ripples: MutableList<SplashRipple> = mutableListOf()
    private val rng = Random(seed)
    private var lastWidth = 0
    private var lastHeight = 0

    fun ensurePopulated(width: Int, height: Int, count: Int = DEFAULT_METEOR_COUNT) {
        if (width <= 0 || height <= 0) return
        val resized = lastWidth != width || lastHeight != height
        lastWidth = width
        lastHeight = height

        if (meteors.isEmpty()) {
            repeat(count) {
                meteors.add(createMeteor(width, height, staggered = true))
            }
        } else if (resized) {
            val waterY = waterlineY(height)
            meteors.forEach { meteor ->
                meteor.x = meteor.x.coerceIn(-40f, width + 40f)
                if (meteor.y > waterY) meteor.y = waterY - 2f
            }
        }
    }

    fun step(dtSeconds: Float, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val dt = dtSeconds.coerceIn(0f, MAX_DT_SECONDS)
        if (dt <= 0f) return

        val waterY = waterlineY(height)
        for (meteor in meteors) {
            stepMeteor(
                meteor = meteor,
                dt = dt,
                width = width,
                height = height,
                waterY = waterY,
            )
        }
        stepRipples(dt)
    }

    private fun stepMeteor(
        meteor: MeteorParticle,
        dt: Float,
        width: Int,
        height: Int,
        waterY: Float,
    ) {
        meteor.vy += GRAVITY * dt
        meteor.x += meteor.vx * dt
        meteor.y += meteor.vy * dt

        if (meteor.y >= waterY && meteor.vy > 0f) {
            handleWaterlineImpact(meteor, width, height, waterY)
            return
        }

        val outOfBounds = meteor.x < -OFFSCREEN_MARGIN ||
            meteor.x > width + OFFSCREEN_MARGIN ||
            meteor.y > height + OFFSCREEN_MARGIN
        if (outOfBounds) {
            respawn(meteor, width, height)
        }
    }

    private fun handleWaterlineImpact(
        meteor: MeteorParticle,
        width: Int,
        height: Int,
        waterY: Float,
    ) {
        spawnRipple(meteor.x, waterY, 24f + meteor.size * 9f)
        if (meteor.bounces < meteor.maxBounces) {
            meteor.y = waterY - 0.5f
            meteor.vy = -meteor.vy * RESTITUTION
            meteor.vx *= HORIZONTAL_DAMPING
            meteor.bounces += 1
        } else {
            respawn(meteor, width, height)
        }
    }

    private fun spawnRipple(x: Float, y: Float, maxRadius: Float) {
        if (ripples.size >= MAX_RIPPLES) {
            ripples.removeAt(0)
        }
        ripples.add(
            SplashRipple(
                x = x,
                y = y,
                radius = 3f,
                maxRadius = maxRadius,
                alpha = 0.85f,
            )
        )
    }

    private fun stepRipples(dt: Float) {
        val iterator = ripples.iterator()
        while (iterator.hasNext()) {
            val ripple = iterator.next()
            ripple.radius += RIPPLE_SPEED * dt
            ripple.alpha = (1f - ripple.radius / ripple.maxRadius).coerceAtLeast(0f)
            if (ripple.alpha <= 0.01f) {
                iterator.remove()
            }
        }
    }

    private fun respawn(meteor: MeteorParticle, width: Int, height: Int) {
        val fresh = createMeteor(width, height, staggered = false)
        meteor.x = fresh.x
        meteor.y = fresh.y
        meteor.vx = fresh.vx
        meteor.vy = fresh.vy
        meteor.size = fresh.size
        meteor.bounces = 0
        meteor.maxBounces = fresh.maxBounces
    }

    private fun createMeteor(width: Int, height: Int, staggered: Boolean): MeteorParticle {
        val wf = width.toFloat()
        val waterY = waterlineY(height)
        val x = rng.nextFloat() * (wf * 1.15f) + wf * 0.05f
        val y = if (staggered) {
            rng.nextFloat() * waterY * 0.92f - 40f
        } else {
            -(14f + rng.nextFloat() * 90f)
        }
        val vx = -(42f + rng.nextFloat() * 68f)
        val vy = 115f + rng.nextFloat() * 115f
        val size = 1.6f + rng.nextFloat() * 1.8f
        val maxBounces = 1 + rng.nextInt(2)
        return MeteorParticle(
            x = x,
            y = y,
            vx = vx,
            vy = vy,
            size = size,
            bounces = 0,
            maxBounces = maxBounces,
        )
    }

    companion object {
        const val DEFAULT_METEOR_COUNT = 12
        const val DEFAULT_SEED = 0x4D42_2026L
        const val WATERLINE_FRACTION = 0.68f
        private const val MAX_DT_SECONDS = 0.05f
        private const val GRAVITY = 310f
        private const val RESTITUTION = 0.56f
        private const val HORIZONTAL_DAMPING = 0.88f
        private const val OFFSCREEN_MARGIN = 64f
        private const val RIPPLE_SPEED = 72f
        private const val MAX_RIPPLES = 24

        fun waterlineY(height: Int): Float = height * WATERLINE_FRACTION
    }
}

/**
 * Native MC 26.2 `GuiGraphicsExtractor` renderer for MeteorBounce's purple
 * horizon + fiery red meteor splash. Zero custom GL state mutations (100%
 * Sodium/Iris safe).
 */
internal object NativeMeteorSplashRenderer {

    @JvmField
    val BACKDROP_COLOR: Int = ARGB.color(255, 4, 3, 14)

    private val simulation = MeteorSimulation()
    private var lastFrameNanos = 0L
    private val startNanos = System.nanoTime()

    fun indeterminateSweep(timeSeconds: Double): Float {
        val raw = ((timeSeconds * 0.58) % 1.0 + 1.0) % 1.0
        val eased = if (raw < 0.5) {
            4.0 * raw * raw * raw
        } else {
            val inv = -2.0 * raw + 2.0
            1.0 - (inv * inv * inv) / 2.0
        }
        return eased.toFloat().coerceIn(0f, 1f)
    }

    @JvmStatic
    fun renderBackdropAndMeteors(
        graphics: GuiGraphicsExtractor,
        width: Int,
        height: Int,
        alpha: Float,
    ) {
        val clampedAlpha = alpha.coerceIn(0f, 1f)
        if (clampedAlpha <= 0.01f || width <= 0 || height <= 0) return

        val elapsed = stepClock(width, height)
        val waterY = MeteorSimulation.waterlineY(height).roundToInt()

        drawPurpleHorizon(
            graphics = graphics,
            width = width,
            height = height,
            waterY = waterY,
            elapsedSeconds = elapsed,
            alpha = clampedAlpha,
        )
        drawSplashRipples(graphics, simulation.ripples, clampedAlpha)
        drawMeteors(graphics, simulation.meteors, waterY, clampedAlpha)
    }

    @JvmStatic
    fun renderLogo(
        graphics: GuiGraphicsExtractor,
        width: Int,
        height: Int,
        color: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val waterY = MeteorSimulation.waterlineY(height)
        val scaleFactor = min(
            width * 0.44f / ClientLogoTexture.WIDTH,
            height * 0.28f / ClientLogoTexture.HEIGHT,
        )
        val displayWidth = max(1, (ClientLogoTexture.WIDTH * scaleFactor).toInt())
        val displayHeight = max(1, (ClientLogoTexture.HEIGHT * scaleFactor).toInt())
        val x = (width - displayWidth) / 2
        val y = (waterY * 0.54f - displayHeight * 0.5f).toInt().coerceAtLeast(16)

        graphics.blit(
            ClientRenderPipelines.JCEF.SMOOTH_TEXTURE,
            ClientLogoTexture.CLIENT_LOGO,
            x,
            y,
            0.0f,
            0.0f,
            displayWidth,
            displayHeight,
            ClientLogoTexture.WIDTH,
            ClientLogoTexture.HEIGHT,
            ClientLogoTexture.WIDTH,
            ClientLogoTexture.HEIGHT,
            color,
        )
    }

    @JvmStatic
    fun renderProgressBar(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        progress: Float?,
        alpha: Float,
    ) {
        val clampedAlpha = alpha.coerceIn(0f, 1f)
        if (clampedAlpha <= 0.01f || width <= 4 || height <= 1) return

        // Track background + subtle lavender border
        graphics.fill(x - 1, y - 1, x + width + 1, y + height + 1, rgba(134, 65, 217, 0.24f * clampedAlpha))
        graphics.fill(x, y, x + width, y + height, rgba(14, 7, 28, 0.92f * clampedAlpha))

        if (progress == null) {
            drawIndeterminateComet(
                graphics = graphics,
                x = x,
                y = y,
                width = width,
                height = height,
                alpha = clampedAlpha,
            )
            return
        }

        val clampedProgress = progress.coerceIn(0f, 1f)
        val fillWidth = (width * clampedProgress).roundToInt().coerceIn(0, width)
        if (fillWidth <= 0) return

        drawDeterminateFill(
            graphics = graphics,
            x = x,
            y = y,
            fillWidth = fillWidth,
            height = height,
            alpha = clampedAlpha,
        )
    }

    @JvmStatic
    fun renderSnapshotSplash(
        graphics: GuiGraphicsExtractor,
        width: Int,
        height: Int,
        snapshot: LoadingSnapshot,
        font: Font,
    ) {
        graphics.fill(0, 0, width, height, BACKDROP_COLOR)
        renderBackdropAndMeteors(graphics, width, height, 1.0f)
        renderLogo(graphics, width, height, -1)

        val waterY = MeteorSimulation.waterlineY(height).roundToInt()
        val centerX = width / 2
        val barWidth = (width * 0.42f).roundToInt().coerceIn(180, 340)
        val barX = centerX - barWidth / 2
        val barY = (waterY + 26).coerceAtMost(height - 54)

        renderProgressBar(
            graphics = graphics,
            x = barX,
            y = barY,
            width = barWidth,
            height = 5,
            progress = snapshot.progress,
            alpha = 1.0f,
        )

        val titleText = snapshot.title.ifBlank { "MeteorBounce" }
        graphics.centeredText(font, titleText, centerX, barY + 14, rgba(240, 230, 255, 0.96f))

        if (snapshot.status.isNotBlank()) {
            graphics.centeredText(font, snapshot.status, centerX, barY + 27, rgba(182, 132, 255, 0.88f))
        }
        val substatus = snapshot.substatus
        if (!substatus.isNullOrBlank()) {
            graphics.centeredText(font, substatus, centerX, barY + 39, rgba(170, 152, 204, 0.72f))
        }
    }

    private fun stepClock(width: Int, height: Int): Double {
        val now = System.nanoTime()
        val dt = if (lastFrameNanos == 0L) {
            0.016f
        } else {
            ((now - lastFrameNanos) / 1_000_000_000.0).toFloat()
        }
        lastFrameNanos = now
        simulation.ensurePopulated(width, height)
        simulation.step(dt, width, height)
        return (now - startNanos) / 1_000_000_000.0
    }
}

private fun rgba(r: Int, g: Int, b: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    return ARGB.color(a, r, g, b)
}

private fun drawPurpleHorizon(
    graphics: GuiGraphicsExtractor,
    width: Int,
    height: Int,
    waterY: Int,
    elapsedSeconds: Double,
    alpha: Float,
) {
    // Soft blueish-purple atmospheric glow rising above the waterline
    val auraBands = 6
    val auraHeight = max(24, (height * 0.19f).roundToInt())
    for (i in 0 until auraBands) {
        val t = (i + 1).toFloat() / auraBands
        val bandTop = waterY - (auraHeight * (1f - i.toFloat() / auraBands)).roundToInt()
        val bandBottom = waterY - (auraHeight * (1f - t)).roundToInt()
        val bandAlpha = t * t * 0.24f * alpha
        graphics.fill(0, bandTop, width, bandBottom, rgba(96, 78, 224, bandAlpha))
    }

    // Lush blueish-purple twilight water body below the waterline
    val waterHeight = max(1, height - waterY)
    val waterBands = 8
    for (i in 0 until waterBands) {
        val y0 = waterY + (waterHeight * i) / waterBands
        val y1 = waterY + (waterHeight * (i + 1)) / waterBands
        val depth = i.toFloat() / waterBands
        val r = (34 - depth * 26).roundToInt()
        val g = (30 - depth * 24).roundToInt()
        val b = (112 - depth * 86).roundToInt()
        graphics.fill(0, y0, width, y1, rgba(r, g, b, 0.94f * alpha))
    }

    // Pulsing blueish-lavender water crest + subtle animated indigo-violet caustics
    val pulse = (0.74 + 0.26 * sin(elapsedSeconds * 2.4)).toFloat()
    graphics.fill(0, waterY - 1, width, waterY + 1, rgba(164, 158, 255, 0.72f * pulse * alpha))
    graphics.fill(0, waterY + 1, width, waterY + 3, rgba(102, 92, 236, 0.36f * alpha))

    val shimmerCount = 5
    for (i in 0 until shimmerCount) {
        val phase = elapsedSeconds * (0.45 + i * 0.12) + i * 1.3
        val sx = ((0.5 + 0.38 * cos(phase)) * width).roundToInt()
        val sy = waterY + 8 + i * max(6, waterHeight / 10)
        val halfW = max(18, width / (14 + i * 3))
        val shimmerAlpha = (0.14f - i * 0.02f).coerceAtLeast(0.03f) * alpha
        graphics.fill(sx - halfW, sy, sx + halfW, sy + 1, rgba(164, 166, 255, shimmerAlpha))
    }
}

private fun drawSplashRipples(
    graphics: GuiGraphicsExtractor,
    ripples: List<SplashRipple>,
    alpha: Float,
) {
    for (ripple in ripples) {
        val rx = ripple.x.roundToInt()
        val ry = ripple.y.roundToInt()
        val rad = ripple.radius.roundToInt().coerceAtLeast(2)
        val a = ripple.alpha * alpha
        graphics.fill(rx - rad, ry, rx + rad, ry + 1, rgba(255, 92, 82, 0.55f * a))
        val inner = (rad * 0.65f).roundToInt().coerceAtLeast(1)
        graphics.fill(rx - inner, ry + 2, rx + inner, ry + 3, rgba(182, 132, 255, 0.42f * a))
    }
}

private fun drawMeteors(
    graphics: GuiGraphicsExtractor,
    meteors: List<MeteorParticle>,
    waterY: Int,
    alpha: Float,
) {
    for (meteor in meteors) {
        val mx = meteor.x.roundToInt()
        val my = meteor.y.roundToInt()
        val coreSize = max(1, meteor.size.roundToInt())

        // Tapered fiery red -> ember -> violet trail
        val steps = 6
        for (s in 1..steps) {
            val t = s.toFloat() / steps
            val tx = (meteor.x - meteor.vx * (t * 0.085f)).roundToInt()
            val ty = (meteor.y - meteor.vy * (t * 0.085f)).roundToInt()
            val trailHalf = max(1, ((1f - t * 0.65f) * coreSize).roundToInt())
            val r = (255 - t * 55).roundToInt()
            val g = (78 - t * 52).roundToInt()
            val b = (66 + t * 80).roundToInt()
            val trailAlpha = (1f - t) * 0.65f * alpha
            graphics.fill(tx - trailHalf, ty - trailHalf, tx + trailHalf, ty + trailHalf, rgba(r, g, b, trailAlpha))
        }

        // Fiery red outer glow + bright hot-white meteor core
        val glow = coreSize + 2
        graphics.fill(mx - glow, my - 1, mx + glow + 1, my + 2, rgba(217, 28, 36, 0.42f * alpha))
        graphics.fill(mx - 1, my - glow, mx + 2, my + glow + 1, rgba(217, 28, 36, 0.42f * alpha))
        graphics.fill(mx - coreSize, my - coreSize, mx + coreSize + 1, my + coreSize + 1, rgba(255, 77, 66, 0.92f * alpha))
        graphics.fill(mx, my, mx + 1, my + 1, rgba(255, 242, 236, alpha))

        // Crimson specular reflection mirrored below waterline
        val distAbove = waterY - my
        if (distAbove in 2..140) {
            val refY = waterY + (distAbove * 0.42f).roundToInt()
            val refAlpha = (1f - distAbove / 140f) * 0.34f * alpha
            val refHalf = max(2, coreSize + 2)
            graphics.fill(mx - refHalf, refY, mx + refHalf, refY + 2, rgba(255, 77, 66, refAlpha))
        }
    }
}

private fun drawDeterminateFill(
    graphics: GuiGraphicsExtractor,
    x: Int,
    y: Int,
    fillWidth: Int,
    height: Int,
    alpha: Float,
) {
    val segments = min(fillWidth, 16)
    for (i in 0 until segments) {
        val sx0 = x + (fillWidth * i) / segments
        val sx1 = x + (fillWidth * (i + 1)) / segments
        val t = i.toFloat() / max(1, segments - 1)
        val r = (110 + t * 90).roundToInt()
        val g = (42 + t * 96).roundToInt()
        val b = (198 + t * 57).roundToInt()
        graphics.fill(sx0, y, sx1, y + height, rgba(r, g, b, alpha))
    }

    // Fiery red meteor tip at the leading edge
    val tipX = x + fillWidth
    graphics.fill(max(x, tipX - 6), y - 1, min(x + fillWidth + 2, tipX + 2), y + height + 1, rgba(255, 77, 66, 0.72f * alpha))
    graphics.fill(max(x, tipX - 2), y, tipX + 1, y + height, rgba(255, 242, 236, alpha))
}

private fun drawIndeterminateComet(
    graphics: GuiGraphicsExtractor,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    alpha: Float,
) {
    val elapsed = System.nanoTime() / 1_000_000_000.0
    val sweep = NativeMeteorSplashRenderer.indeterminateSweep(elapsed)
    val cometWidth = max(28, (width * 0.28f).roundToInt())
    val headX = x + ((width + cometWidth) * sweep).roundToInt() - cometWidth / 2
    val tailX = (headX - cometWidth).coerceIn(x, x + width)
    val clampedHead = headX.coerceIn(x, x + width)
    if (clampedHead <= tailX) return

    val span = clampedHead - tailX
    val segments = min(span, 12)
    for (i in 0 until segments) {
        val sx0 = tailX + (span * i) / segments
        val sx1 = tailX + (span * (i + 1)) / segments
        val t = (i + 1).toFloat() / segments
        val r = (134 + t * 121).roundToInt()
        val g = (65 + t * 24).roundToInt()
        val b = (217 - t * 151).roundToInt()
        graphics.fill(sx0, y, sx1, y + height, rgba(r, g, b, (0.25f + 0.75f * t) * alpha))
    }
    graphics.fill(max(x, clampedHead - 2), y - 1, min(x + width, clampedHead + 2), y + height + 1, rgba(255, 242, 236, 0.92f * alpha))
}
