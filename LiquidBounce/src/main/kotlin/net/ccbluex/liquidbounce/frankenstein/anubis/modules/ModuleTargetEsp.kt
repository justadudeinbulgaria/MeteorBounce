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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisCombatTarget
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawBand3D
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawGlyphBillboard
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawLine3D
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawRing3D
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.lerpArgb
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.withAlpha
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphShapes
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.util.ARGB
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import java.awt.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

internal enum class AnubisColorMode(override val tag: String) : Tagged {
    THEME("Theme"),
    MANUAL("Manual"),
}

/**
 * Shared procedural palette resolver ported from Anubis `GlyphTint`.
 */
internal class AnubisVisualPalette {

    var primary: Int = AnubisGlyphRenderer.THEME_MAIN_COLOR.argb
        private set
    var secondary: Int = AnubisGlyphRenderer.THEME_SECOND_COLOR.argb
        private set
    var highlight: Int = AnubisGlyphRenderer.THEME_SECOND_COLOR.argb
        private set
    var companion: Int = AnubisGlyphRenderer.THEME_MAIN_COLOR.argb
        private set
    var dust: Int = AnubisGlyphRenderer.THEME_SECOND_COLOR.argb
        private set
    var flash: Int = Color4b.WHITE.argb
        private set
    var shade: Int = Color4b.BLACK.argb
        private set
    var shine: Int = Color4b.WHITE.argb
        private set

    fun resolve(mode: AnubisColorMode, manualMain: Color4b, manualSecond: Color4b) {
        val isManual = mode == AnubisColorMode.MANUAL
        primary = opaque(if (isManual) manualMain.argb else AnubisGlyphRenderer.THEME_MAIN_COLOR.argb)
        secondary = opaque(if (isManual) manualSecond.argb else AnubisGlyphRenderer.THEME_SECOND_COLOR.argb)
        companion = lerpArgb(primary, secondary, 0.5f)

        val hsb = Color.RGBtoHSB(ARGB.red(primary), ARGB.green(primary), ARGB.blue(primary), null)
        val hue = hsb[0]
        val sat = hsb[1]
        val bri = hsb[2]

        highlight = Color4b.ofHSB(
            hue = towardHue(hue, WARM_HUE, 0.03f),
            saturation = (sat * 0.5f).coerceIn(0f, 1f),
            brightness = (bri + (1f - bri) * 0.85f).coerceIn(0f, 1f),
        ).argb
        dust = Color4b.ofHSB(
            hue = towardHue(hue, WARM_HUE, 0.02f),
            saturation = (sat * 0.34f).coerceIn(0f, 1f),
            brightness = (0.5f + bri * 0.4f).coerceIn(0f, 1f),
        ).argb
        flash = lerpArgb(highlight, Color4b.WHITE.argb, 0.6f)
        shade = if (isManual) secondary else lerpArgb(primary, Color4b.BLACK.argb, 0.55f)
        shine = lerpArgb(primary, Color4b.WHITE.argb, 0.6f)
    }

    companion object {
        private const val WARM_HUE = 1f / 6f

        fun opaque(argb: Int): Int = argb or (0xFF shl 24)

        fun lift(argb: Int, amount: Float): Int = lerpArgb(opaque(argb), Color4b.WHITE.argb, amount)

        private fun towardHue(from: Float, target: Float, step: Float): Float {
            var delta = target - from
            delta -= floor(delta + 0.5f)
            return if (abs(delta) <= step) target else (from + step * sign(delta) + 1f) % 1f
        }
    }
}

/**
 * Port of Anubis `TargetEspModule` — draws animated 3D Egyptian marks around the active combat target.
 */
object ModuleTargetEsp : ClientModule(
    name = "TargetEsp",
    category = ModuleCategories.RENDER,
    aliases = listOf("TargetESP", "AnubisTargetEsp"),
), AnubisModule {

    enum class Style(override val tag: String) : Tagged {
        ANKH_CIRCLE("AnkhCircle"),
        HORUS_HALO("HorusHalo"),
        SAND_VORTEX("SandVortex"),
        CAPSTONE("Capstone"),
    }

    private const val APPEAR_SECONDS = 0.3f
    private const val VANISH_SECONDS = 0.38f
    private const val HURT_TICKS = 10.0f
    private const val MAX_DISTANCE_SQR = 16384.0

    private val style by enumChoice("Style", Style.ANKH_CIRCLE)
    private val colorMode by enumChoice("ColorMode", AnubisColorMode.THEME)
    private val mainColor by color("MainColor", AnubisGlyphRenderer.DEFAULT_MAIN_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }
    private val secondColor by color("SecondColor", AnubisGlyphRenderer.DEFAULT_SECOND_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }
    private val hitColor by color("HitColor", AnubisGlyphRenderer.DEFAULT_HIT_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL && hitFlash }
    private val scale by float("Scale", 1.0f, 0.6f..1.8f)
    private val tempo by float("Tempo", 1.0f, 0.3f..2.4f)
    private val opacity by float("Opacity", 0.9f, 0.2f..1.0f)
    private val memory by float("Memory", 4.0f, 0.5f..15.0f, "s")
    private val crosshairPick by boolean("CrosshairPick", true)
    private val playersOnly by boolean("PlayersOnly", false)
    private val hitFlash by boolean("HitFlash", true)
    private val throughWalls by boolean("ThroughWalls", false)

    private val palette = AnubisVisualPalette()
    private val styleRenderer = TargetEspRenderer()
    private var current = TargetMark()
    private var previous = TargetMark()
    private var boundLevel: ClientLevel? = null
    private var lastFrameNs: Long = 0L
    private var phase: Double = 0.0

    init {
        // Ensure AnubisCombatTarget registers its AttackEntityEvent listener at startup even before TargetEsp is enabled.
        AnubisCombatTarget
    }

    override fun onEnabled() {
        resetState()
    }

    override fun onDisabled() {
        resetState()
    }

    private fun resetState() {
        current.assign(null)
        previous.assign(null)
        boundLevel = null
        lastFrameNs = 0L
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (boundLevel != null && mc.level !== boundLevel) {
            resetState()
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val level = mc.level
        if (level == null || mc.player == null) {
            if (boundLevel != null) resetState()
            return@handler
        }

        if (level !== boundLevel) {
            resetState()
            boundLevel = level
        }

        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else min(0.1f, (now - lastFrameNs) / 1.0e9f)
        lastFrameNs = now
        phase += dt * tempo

        retarget(pickTarget(), event.partialTicks, level)
        current.presence = if (current.entity != null) min(1f, current.presence + dt / APPEAR_SECONDS) else 0f
        previous.presence = max(0f, previous.presence - dt / VANISH_SECONDS)
        if (previous.presence <= 0f) previous.entity = null

        current.follow(event.partialTicks, level)
        previous.follow(event.partialTicks, level)
        if (current.entity == null && previous.entity == null) {
            return@handler
        }

        palette.resolve(colorMode, mainColor, secondColor)
        val hitArgb = if (colorMode == AnubisColorMode.MANUAL) hitColor.argb else palette.flash
        styleRenderer.prepare(palette, hitArgb, phase, throughWalls)

        val env = event.environment
        if (previous.entity != null) {
            drawMark(env, previous, leaving = true)
        }
        if (current.entity != null) {
            drawMark(env, current, leaving = false)
        }
    }

    private fun pickTarget(): LivingEntity? {
        val self = mc.player ?: return null
        val candidate = AnubisCombatTarget.resolveTarget(
            memoryMs = (memory * 1000f).toLong(),
            crosshairPick = crosshairPick,
            playersOnly = playersOnly,
        ) ?: return null

        if (candidate === self || !candidate.isAlive || candidate.isSpectator || candidate is ArmorStand) {
            return null
        }
        return if (playersOnly && candidate !is Player) null else candidate
    }

    private fun retarget(wanted: LivingEntity?, partialTicks: Float, level: ClientLevel) {
        if (wanted === current.entity) {
            return
        }

        if (wanted != null && wanted === previous.entity) {
            val swap = current
            current = previous
            previous = swap
            return
        }

        if (current.entity != null && current.presence > 0.02f) {
            val swap = previous
            previous = current
            current = swap
        }
        current.assign(wanted)
        current.follow(partialTicks, level)
    }

    private fun drawMark(env: WorldRenderEnvironment, mark: TargetMark, leaving: Boolean) {
        val camPos = env.camera.position()
        val dx = mark.x - camPos.x
        val dy = mark.y - camPos.y
        val dz = mark.z - camPos.z
        if (dx * dx + dy * dy + dz * dz > MAX_DISTANCE_SQR) {
            return
        }

        val p = mark.presence
        val visible = if (leaving) p * p else 1f - (1f - p) * (1f - p) * (1f - p)
        val grow = if (leaving) 1f + 0.3f * (1f - p) else 0.55f + 0.45f * styleRenderer.unfurl(p)
        val flash = if (hitFlash) mark.hurt else 0f
        val alpha = opacity * visible
        if (alpha < 0.01f) {
            return
        }

        styleRenderer.applyFlash(palette, flash)
        val size = scale * grow * (1f + 0.1f * flash)
        val radius = (mark.width * 0.5f + 0.4f) * size

        with(styleRenderer) {
            when (style) {
                Style.ANKH_CIRCLE -> env.drawAnkhCircle(mark, size, radius, alpha)
                Style.HORUS_HALO -> env.drawHorusHalo(mark, size, alpha)
                Style.SAND_VORTEX -> env.drawSandVortex(mark, size, radius, alpha)
                Style.CAPSTONE -> capstoneRenderer.drawCapstone(env, mark, size, alpha, phase, throughWalls, gold, lapis, light)
            }
        }
    }

    private class TargetEspRenderer {
        val capstoneRenderer = CapstoneRenderer()
        private val grainSeeds = scatterSeeds(count = 120, salt = 1515036955L)

        private var phase: Double = 0.0
        private var throughWalls: Boolean = false
        private var hitArgb: Int = 0
        var gold: Int = 0
            private set
        var lapis: Int = 0
            private set
        var light: Int = 0
            private set

        fun prepare(palette: AnubisVisualPalette, hitColor: Int, currentPhase: Double, noDepth: Boolean) {
            phase = currentPhase
            throughWalls = noDepth
            hitArgb = hitColor
            gold = palette.primary
            lapis = palette.secondary
            light = palette.highlight
        }

        fun applyFlash(palette: AnubisVisualPalette, flash: Float) {
            gold = lerpArgb(palette.primary, hitArgb, flash * 0.8f)
            lapis = lerpArgb(palette.secondary, hitArgb, flash * 0.45f)
            light = lerpArgb(palette.highlight, hitArgb, flash * 0.6f)
        }

        fun WorldRenderEnvironment.drawAnkhCircle(m: TargetMark, size: Float, r: Float, a: Float) {
            val groundCenter = Vec3(m.x, m.y + 0.02, m.z)
            drawRing3D(groundCenter, r * 0.62f, r * 0.86f, 40, withAlpha(lapis, a * 0.1f), throughWalls)
            drawRing3D(groundCenter, r * 0.86f, r * 0.965f, 40, withAlpha(gold, a * 0.22f), throughWalls)
            drawRing3D(groundCenter, r * 0.965f, r * 1.035f, 48, withAlpha(light, a * 0.9f), throughWalls)
            drawRing3D(groundCenter, r * 1.035f, r * 1.14f, 48, withAlpha(gold, a * 0.2f), throughWalls)

            val dash = (PI / 6.0).toFloat()
            val drift = ((-phase * 0.7) % TWO_PI).toFloat()
            for (i in 0 until CARTOUCHE_DASHES) {
                val from = drift + i * dash
                drawBand3D(
                    groundCenter,
                    AnubisGlyphRenderer.RingBandSpec(r * 0.74f, r * 0.8f, from, from + dash * 0.62f, 3),
                    withAlpha(lapis, a * 0.85f),
                    throughWalls,
                )
            }

            val orbit = ((phase * 0.9) % TWO_PI).toFloat()
            val markSize = 0.12f * size
            for (i in 0 until GLYPH_MARKS) {
                val angle = orbit + i * TWO_PI / GLYPH_MARKS
                val pos = Vec3(
                    m.x + cos(angle) * r,
                    m.y + 0.2 * size + 0.045 * size * sin(phase * 2.6 + i * 1.3),
                    m.z + sin(angle) * r,
                )
                val isAnkh = (i and 1) == 0
                drawGlyphBillboard(
                    AnubisGlyphShapes.OCTAGON,
                    pos,
                    markSize * 2.1f,
                    argb = withAlpha(if (isAnkh) gold else lapis, a * 0.14f),
                    noDepthTest = throughWalls,
                )
                if (isAnkh) {
                    drawGlyphBillboard(AnubisGlyphShapes.ANKH, pos, markSize, argb = withAlpha(gold, a), noDepthTest = throughWalls)
                } else {
                    drawGlyphBillboard(AnubisGlyphShapes.SCARAB, pos, markSize * 0.9f, argb = withAlpha(lapis, a), noDepthTest = throughWalls)
                    drawGlyphBillboard(
                        AnubisGlyphShapes.DISK,
                        pos,
                        AnubisGlyphRenderer.BillboardSpec(markSize * 0.3f, markSize * 0.3f, shiftV = 4.2f),
                        withAlpha(light, a),
                        throughWalls,
                    )
                }
            }
        }

        fun WorldRenderEnvironment.drawHorusHalo(m: TargetMark, size: Float, a: Float) {
            val top = m.y + m.height
            val hr = (m.width * 0.5f + 0.2f) * size
            val haloCenter = Vec3(m.x, top + 0.08, m.z)

            drawRing3D(haloCenter, hr * 0.9f, hr, 32, withAlpha(gold, a * 0.85f), throughWalls)
            drawRing3D(haloCenter, hr, hr * 1.18f, 32, withAlpha(gold, a * 0.18f), throughWalls)

            val spin = ((phase * 1.2) % TWO_PI).toFloat()
            for (i in 0 until 8) {
                val from = spin + i * TWO_PI / 8f
                drawBand3D(
                    haloCenter,
                    AnubisGlyphRenderer.RingBandSpec(hr * 1.22f, hr * 1.44f, from, from + 0.13f, 1),
                    withAlpha(lapis, a * 0.8f),
                    throughWalls,
                )
            }

            val eyeSize = 0.26f * size
            val eyePos = Vec3(m.x, top + 0.52 * size + 0.05 * size * sin(phase * 1.8), m.z)
            val eyeSpec = AnubisGlyphRenderer.BillboardSpec(width = eyeSize, height = eyeSize * blinkScale())

            drawGlyphBillboard(AnubisGlyphShapes.OCTAGON, eyePos, eyeSize * 1.95f, argb = withAlpha(lapis, a * 0.16f), noDepthTest = throughWalls)
            drawGlyphBillboard(
                AnubisGlyphShapes.DISK,
                eyePos,
                eyeSize * 1.3f,
                argb = withAlpha(lerpArgb(lapis, Color4b.BLACK.argb, 0.45f), a * 0.6f),
                noDepthTest = throughWalls,
            )
            drawGlyphBillboard(AnubisGlyphShapes.HALO, eyePos, eyeSize * 1.36f, argb = withAlpha(gold, a), noDepthTest = throughWalls)
            drawGlyphBillboard(AnubisGlyphShapes.EYE, eyePos, eyeSpec, argb = withAlpha(gold, a), noDepthTest = throughWalls)
            drawGlyphBillboard(AnubisGlyphShapes.EYE_PUPIL, eyePos, eyeSpec, argb = withAlpha(light, a), noDepthTest = throughWalls)
        }

        fun WorldRenderEnvironment.drawSandVortex(m: TargetMark, size: Float, r: Float, a: Float) {
            val base = m.y + 0.03
            val top = m.y + m.height + 0.3 * size
            val span = top - base
            val waistY = m.y + m.height * 0.5
            val waist = ((waistY - base) / span).toFloat().coerceIn(0.15f, 0.85f)
            val neck = (m.width * 0.5f + 0.12f) * size
            val fall = ((phase * VORTEX_FALL) % 1.0).toFloat()
            val turn = ((phase * VORTEX_SPIN) % TWO_PI).toFloat()
            val tumble = ((phase * 4.0) % TWO_PI).toFloat()

            val topCenter = Vec3(m.x, top, m.z)
            val baseCenter = Vec3(m.x, base, m.z)
            drawRing3D(topCenter, r * 0.9f, r * 0.98f, 40, withAlpha(gold, a * 0.8f), throughWalls)
            drawRing3D(topCenter, r * 0.98f, r * 1.1f, 40, withAlpha(gold, a * 0.16f), throughWalls)

            for (i in 0 until 6) {
                val from = -turn * 1.5f + i * TWO_PI / 6f
                drawBand3D(
                    topCenter,
                    AnubisGlyphRenderer.RingBandSpec(r * 0.76f, r * 0.84f, from, from + 0.5f, 2),
                    withAlpha(lapis, a * 0.7f),
                    throughWalls,
                )
            }

            drawRing3D(Vec3(m.x, waistY, m.z), neck * 0.9f, neck, 24, withAlpha(light, a * 0.3f), throughWalls)
            drawRing3D(baseCenter, r * 0.92f, r, 40, withAlpha(lapis, a * 0.6f), throughWalls)
            drawRing3D(baseCenter, 0f, r * 0.92f, 32, withAlpha(gold, a * 0.08f), throughWalls)

            val wave = ((phase * VORTEX_RIPPLE) % 1.0).toFloat()
            val swell = neck + (r * 1.12f - neck) * wave
            drawRing3D(Vec3(m.x, base + 0.005, m.z), swell * 0.93f, swell, 36, withAlpha(gold, a * 0.55f * (1f - wave)), throughWalls)

            val postColor = withAlpha(gold, a * 0.35f)
            for (i in 0 until VORTEX_POSTS) {
                val angle = turn * 0.5f + i * TWO_PI / VORTEX_POSTS
                val px = m.x + cos(angle) * r * 1.04
                val pz = m.z + sin(angle) * r * 1.04
                drawLine3D(Vec3(px, base, pz), Vec3(px, top, pz), postColor, throughWalls)
            }

            drawVortexGrains(m, size, r, neck, top, span, waist, fall, turn, tumble, a)
        }

        @Suppress("LongParameterList")
        private fun WorldRenderEnvironment.drawVortexGrains(
            m: TargetMark,
            size: Float,
            r: Float,
            neck: Float,
            top: Double,
            span: Double,
            waist: Float,
            fall: Float,
            turn: Float,
            tumble: Float,
            a: Float,
        ) {
            for (i in 0 until VORTEX_GRAINS) {
                val lead = grainSeeds[i * 3]
                val spread = grainSeeds[i * 3 + 1]
                val grit = grainSeeds[i * 3 + 2]
                val u = Mth.frac(fall + lead)
                val drop = u * (0.4f + 0.6f * u)
                val h = 1f - drop
                val k = if (h >= waist) (h - waist) / (1f - waist) else (waist - h) / waist
                val bulge = k * (2f - k)
                val reach = neck + (r - neck) * bulge
                val angle = spread * TWO_PI + turn + drop * VORTEX_SWIRL
                val pos = Vec3(m.x + cos(angle) * reach, top - drop * span, m.z + sin(angle) * reach)
                val grainAlpha = a * min(1f, u * 10f) * min(1f, (1f - u) * 8f)
                val mote = 0.042f * size * (0.7f + 0.6f * grit)
                var color = lerpArgb(light, gold, bulge)
                if (i % 5 == 0) {
                    color = lerpArgb(color, lapis, 0.6f)
                }
                if (k < 0.3f) {
                    drawGlyphBillboard(
                        AnubisGlyphShapes.OCTAGON,
                        pos,
                        mote * 2.6f,
                        argb = withAlpha(light, grainAlpha * 0.6f * (0.3f - k)),
                        noDepthTest = throughWalls,
                    )
                }
                drawGlyphBillboard(
                    AnubisGlyphShapes.GRAIN,
                    pos,
                    mote,
                    tumble + grit * TWO_PI,
                    withAlpha(color, grainAlpha),
                    throughWalls,
                )
            }
        }

        private fun blinkScale(): Float {
            val cycle = phase % BLINK_PERIOD
            return if (cycle > BLINK_LENGTH) 1f else 1f - 0.88f * sin(cycle / BLINK_LENGTH * PI).toFloat()
        }

        fun unfurl(t: Float): Float {
            val u = 1f - t
            return 1f - u * u * (1f + 1.6f * t) * (1f - 0.6f * t)
        }

        private fun scatterSeeds(count: Int, salt: Long): FloatArray {
            val random = RandomSource.create(salt)
            return FloatArray(count) { random.nextFloat() }
        }

        private companion object {
            const val GLYPH_MARKS = 6
            const val CARTOUCHE_DASHES = 12
            const val VORTEX_GRAINS = 40
            const val VORTEX_POSTS = 3
            const val VORTEX_FALL = 0.48f
            const val VORTEX_SPIN = 0.8f
            const val VORTEX_SWIRL = 3.1f
            const val VORTEX_RIPPLE = 0.96f
            const val BLINK_PERIOD = 4.6
            const val BLINK_LENGTH = 0.22
            const val TWO_PI = (PI * 2.0).toFloat()
        }
    }

    private class CapstoneRenderer {
        private val capX = DoubleArray(4)
        private val capZ = DoubleArray(4)

        @Suppress("LongParameterList")
        fun drawCapstone(
            env: WorldRenderEnvironment,
            m: TargetMark,
            size: Float,
            a: Float,
            phase: Double,
            throughWalls: Boolean,
            gold: Int,
            lapis: Int,
            light: Int,
        ) {
            val top = m.y + m.height
            val apex = top + 0.28 * size + 0.06 * size * sin(phase * 2.1)
            val depth = 0.34f * size
            val half = 0.17f * size * Mth.SQRT_OF_TWO
            val rim = apex + depth
            val core = apex + depth * 0.6
            val spin = ((phase * 1.3) % TWO_PI).toFloat()

            for (k in 0 until 4) {
                val angle = spin + k * HALF_PI
                capX[k] = m.x + cos(angle) * half
                capZ[k] = m.z + sin(angle) * half
            }

            env.drawGlyphBillboard(
                AnubisGlyphShapes.OCTAGON,
                Vec3(m.x, core, m.z),
                depth * 1.7f,
                argb = withAlpha(gold, a * 0.12f),
                noDepthTest = throughWalls,
            )
            drawCapstoneFaces(env, m, apex, depth, a, throughWalls, gold, lapis)
            drawCapstoneWireAndSparks(env, m, top, apex, rim, depth, half, size, a, phase, throughWalls, gold, light)
        }

        @Suppress("LongParameterList")
        private fun drawCapstoneFaces(
            env: WorldRenderEnvironment,
            m: TargetMark,
            apex: Double,
            depth: Float,
            a: Float,
            throughWalls: Boolean,
            gold: Int,
            lapis: Int,
        ) {
            val origin = Vec3(m.x, apex, m.z)
            env.withPositionRelativeToCamera(origin) {
                env.drawCustomMesh(ClientRenderPipelines.triangles(throughWalls)) { pose ->
                    val coreY = depth * 0.6f
                    for (k in 0 until 4) {
                        val n = (k + 1) and 3
                        val faceColor = withAlpha(if ((k and 1) == 0) gold else lerpArgb(gold, lapis, 0.35f), a * 0.5f)
                        emitOutwardTriangle(
                            pose,
                            (capX[k] - m.x).toFloat(), depth, (capZ[k] - m.z).toFloat(),
                            (capX[n] - m.x).toFloat(), depth, (capZ[n] - m.z).toFloat(),
                            0f, 0f, 0f,
                            0f, coreY, 0f,
                            faceColor,
                        )
                    }
                    val capBaseColor = withAlpha(lapis, a * 0.65f)
                    emitOutwardTriangle(
                        pose,
                        (capX[0] - m.x).toFloat(), depth, (capZ[0] - m.z).toFloat(),
                        (capX[1] - m.x).toFloat(), depth, (capZ[1] - m.z).toFloat(),
                        (capX[2] - m.x).toFloat(), depth, (capZ[2] - m.z).toFloat(),
                        0f, coreY, 0f,
                        capBaseColor,
                    )
                    emitOutwardTriangle(
                        pose,
                        (capX[0] - m.x).toFloat(), depth, (capZ[0] - m.z).toFloat(),
                        (capX[2] - m.x).toFloat(), depth, (capZ[2] - m.z).toFloat(),
                        (capX[3] - m.x).toFloat(), depth, (capZ[3] - m.z).toFloat(),
                        0f, coreY, 0f,
                        capBaseColor,
                    )
                }
            }
        }

        @Suppress("LongParameterList")
        private fun drawCapstoneWireAndSparks(
            env: WorldRenderEnvironment,
            m: TargetMark,
            top: Double,
            apex: Double,
            rim: Double,
            depth: Float,
            half: Float,
            size: Float,
            a: Float,
            phase: Double,
            throughWalls: Boolean,
            gold: Int,
            light: Int,
        ) {
            val origin = Vec3(m.x, apex, m.z)
            val edge = withAlpha(light, a * 0.95f)
            for (k in 0 until 4) {
                val n = (k + 1) and 3
                env.drawLine3D(Vec3(capX[k], rim, capZ[k]), Vec3(capX[n], rim, capZ[n]), edge, throughWalls)
                env.drawLine3D(Vec3(capX[k], rim, capZ[k]), origin, edge, throughWalls)
            }

            val drop = apex - top
            val plumb = withAlpha(gold, a * 0.45f)
            for (i in 0 until 3) {
                val fromY = apex - drop * (0.12 + i * 0.3)
                env.drawLine3D(Vec3(m.x, fromY, m.z), Vec3(m.x, fromY - drop * 0.14, m.z), plumb, throughWalls)
            }

            val orbit = ((-phase * 1.9) % TWO_PI).toFloat()
            val reach = half * 1.7f
            for (i in 0 until 4) {
                val angle = orbit + i * HALF_PI + (PI / 4.0).toFloat()
                val twinkle = 0.6f + 0.4f * sin(phase * 7.0 + i * 2.1).toFloat()
                env.drawGlyphBillboard(
                    AnubisGlyphShapes.SPARK,
                    Vec3(m.x + cos(angle) * reach, rim - depth * 0.15, m.z + sin(angle) * reach),
                    0.06f * size * twinkle,
                    angle,
                    withAlpha(light, a * twinkle),
                    throughWalls,
                )
            }
        }

        @Suppress("LongParameterList")
        private fun VertexConsumer.emitOutwardTriangle(
            pose: PoseStack.Pose,
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            cx: Float, cy: Float, cz: Float,
            ox: Float, oy: Float, oz: Float,
            argb: Int,
        ) {
            if (ARGB.alpha(argb) < 3) return
            val ux = bx - ax
            val uy = by - ay
            val uz = bz - az
            val vx = cx - ax
            val vy = cy - ay
            val vz = cz - az
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val mx = (ax + bx + cx) / 3f - ox
            val my = (ay + by + cy) / 3f - oy
            val mz = (az + bz + cz) / 3f - oz
            addVertex(pose, ax, ay, az).setColor(argb)
            if (nx * mx + ny * my + nz * mz >= 0f) {
                addVertex(pose, bx, by, bz).setColor(argb)
                addVertex(pose, cx, cy, cz).setColor(argb)
            } else {
                addVertex(pose, cx, cy, cz).setColor(argb)
                addVertex(pose, bx, by, bz).setColor(argb)
            }
        }

        private companion object {
            const val TWO_PI = (PI * 2.0).toFloat()
            const val HALF_PI = (PI / 2.0).toFloat()
        }
    }

    private class TargetMark {
        var entity: LivingEntity? = null
        var x: Double = 0.0
        var y: Double = 0.0
        var z: Double = 0.0
        var width: Float = 0.6f
        var height: Float = 1.8f
        var presence: Float = 0f
        var hurt: Float = 0f

        fun assign(target: LivingEntity?) {
            entity = target
            presence = 0f
            hurt = 0f
        }

        fun follow(partialTicks: Float, level: ClientLevel) {
            val e = entity ?: return
            if (e.isRemoved || e.level() !== level) {
                hurt = 0f
                return
            }
            val pt = partialTicks.toDouble()
            x = Mth.lerp(pt, e.xo, e.x)
            y = Mth.lerp(pt, e.yo, e.y)
            z = Mth.lerp(pt, e.zo, e.z)
            width = e.bbWidth
            height = e.bbHeight
            hurt = if (e.hurtTime > 0) ((e.hurtTime - partialTicks) / HURT_TICKS).coerceIn(0f, 1f) else 0f
        }
    }
}
