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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawGlyphBillboard
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawGlyphOriented
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.lerpArgb
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.withAlpha
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphShapes
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.withSign

/**
 * Port of Anubis `FloatingRelicsModule` — lightweight orbiting 3D relics with optional block-bounce physics.
 */
object ModuleFloatingRelics : ClientModule(
    name = "FloatingRelics",
    category = ModuleCategories.RENDER,
), AnubisModule {

    enum class Symbols(override val tag: String) : Tagged {
        ANUBIS("Anubis"),
        CURRENCY("Currency"),
    }

    private const val MAX_RELICS = 32
    private const val GRAVITY = 0.016f
    private const val BUOYANCY = 0.045f
    private const val AIR_DRAG = 0.982f
    private const val GROUND_GRIP = 0.86f
    private const val ORBIT_PULL = 0.012f
    private const val SWIRL = 0.0025f
    private const val FOLLOW = 0.035f
    private const val WANDER = 0.003f
    private const val MAX_SPEED = 0.9f
    private const val SPIN_SETTLE = 0.03f
    private const val ANGLE_WRAP = 512.0f
    private const val TILT_SPRING = 0.09f
    private const val TILT_DAMP = 0.9f
    private const val MAX_TILT = 0.55f
    private const val APPEAR_TICKS = 12f
    private const val STAGGER_TICKS = 3
    private const val GLYPH_SCALE = 1.25f
    private const val THICKNESS = 0.07f
    private const val SWAY = 0.12f
    private const val BOB = 0.2f
    private const val FACE_ALPHA = 0.94f
    private const val BACK_ALPHA = 0.9f
    private const val GLINT = 0.45f
    private const val HALO_PUSH = 0.6f
    private const val DETAIL_RANGE_SQR = 576.0
    private const val TWO_PI = (PI * 2.0).toFloat()

    private val ANUBIS_GLYPHS = arrayOf(
        AnubisGlyphShapes.ANKH,
        AnubisGlyphShapes.EYE_COMPLETE,
        AnubisGlyphShapes.SCARAB,
        AnubisGlyphShapes.DJED,
        AnubisGlyphShapes.FEATHER,
        AnubisGlyphShapes.WAS,
    )
    private val ANUBIS_FIT = floatArrayOf(1.0f, 0.84f, 0.94f, 1.0f, 1.0f, 1.0f)

    private val CURRENCY_GLYPHS = arrayOf(
        AnubisGlyphShapes.DOLLAR,
        AnubisGlyphShapes.EURO,
        AnubisGlyphShapes.BITCOIN,
    )
    private val CURRENCY_FIT = floatArrayOf(1.0f, 0.92f, 0.96f)

    private val HALO_SCALES = floatArrayOf(1.35f, 2.0f)
    private val HALO_WEIGHTS = floatArrayOf(1.0f, 0.5f)

    private val LIGHT_X: Float
    private val LIGHT_Y: Float
    private val LIGHT_Z: Float

    private val EPOCH_NS = System.nanoTime()

    init {
        val lx = 0.32f
        val ly = 0.87f
        val lz = 0.37f
        val len = sqrt(lx * lx + ly * ly + lz * lz)
        LIGHT_X = lx / len
        LIGHT_Y = ly / len
        LIGHT_Z = lz / len
    }

    private val symbols by enumChoice("Symbols", Symbols.ANUBIS)
    private val count by int("Count", 9, 1..MAX_RELICS)
    private val size by float("Size", 0.3f, 0.15f..0.75f)
    private val spread by float("Spread", 2.6f, 1.2f..6.0f)
    private val bounce by float("Bounce", 0.6f, 0.1f..0.95f)
    private val drift by float("Drift", 0.5f, 0.0f..2.5f)
    private val spin by float("Spin", 1.0f, 0.2f..3.0f)
    private val colorMode by enumChoice("ColorMode", AnubisColorMode.THEME)
    private val mainColor by color("MainColor", AnubisGlyphRenderer.DEFAULT_MAIN_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }
    private val secondColor by color("SecondColor", AnubisGlyphRenderer.DEFAULT_SECOND_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }
    private val halo by boolean("Halo", true)
    private val blockBounce by boolean("BlockBounce", true)

    private val relics = Array(MAX_RELICS) { Relic() }
    private val palette = AnubisVisualPalette()
    private val engine = RelicEngine()
    private val relicRenderer = RelicRenderer(palette)

    private var live: Int = 0
    private var age: Int = 0
    private var boundLevel: ClientLevel? = null

    override fun onEnabled() {
        resetState()
    }

    override fun onDisabled() {
        resetState()
    }

    private fun resetState() {
        live = 0
        age = 0
        boundLevel = null
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player
        val level = mc.level
        if (player == null || level == null) {
            resetState()
            return@handler
        }

        if (level !== boundLevel) {
            boundLevel = level
            live = 0
        }

        age++
        val want = min(MAX_RELICS, count)
        for (i in live until want) {
            engine.wake(relics[i], age + (i - live) * STAGGER_TICKS)
        }
        live = want

        val px = player.x
        val py = player.y
        val pz = player.z
        val stepCtx = StepContext(
            level,
            px,
            py,
            pz,
            player.bbHeight,
            (px - player.xo).toFloat(),
            (pz - player.zo).toFloat(),
            bounce,
            age,
            size,
            spread,
            drift,
            spin,
            blockBounce,
        )
        for (i in 0 until live) {
            engine.step(relics[i], stepCtx)
        }
        for (i in 0 until live) {
            for (j in i + 1 until live) {
                engine.knock(relics[i], relics[j], stepCtx)
            }
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (live == 0 || mc.level == null || mc.player == null) {
            return@handler
        }

        val pt = event.partialTicks
        val time = (System.nanoTime() - EPOCH_NS) / 1.0e9f
        val base = size * 0.5f * GLYPH_SCALE
        val isCurrency = symbols == Symbols.CURRENCY
        val glyphs = if (isCurrency) CURRENCY_GLYPHS else ANUBIS_GLYPHS
        val fits = if (isCurrency) CURRENCY_FIT else ANUBIS_FIT
        val showHalo = halo

        palette.resolve(colorMode, mainColor, secondColor)
        val env = event.environment

        for (i in 0 until live) {
            val r = relics[i]
            if (!r.placed) continue

            val kind = i % glyphs.size
            val since = age - r.placedAt + pt
            val extent = base * r.grain * fits[kind] * appearCurve(since / APPEAR_TICKS)
            if (extent < 0.004f) continue

            val x = Mth.lerp(pt.toDouble(), r.lastX, r.x)
            val y = Mth.lerp(pt.toDouble(), r.lastY, r.y) + extent * BOB * sin(time * 2.4f + r.phase * 3f)
            val z = Mth.lerp(pt.toDouble(), r.lastZ, r.z)
            val fade = min(1f, since / (APPEAR_TICKS * 0.6f))
            val yaw = Mth.lerp(pt, r.lastYaw, r.yaw)
            val tiltX = Mth.lerp(pt, r.lastTiltX, r.tiltX) + SWAY * sin(time * 1.3f + r.phase)
            val tiltZ = Mth.lerp(pt, r.lastTiltZ, r.tiltZ) + SWAY * sin(time * 0.9f + r.phase * 2.3f)
            val shimmer = if (showHalo) (0.1f + 0.07f * sin(time * 2.1f + r.phase)) * fade else 0f

            relicRenderer.drawRelic(env, glyphs[kind], Vec3(x, y, z), RelicOrientation(extent, yaw, tiltX, tiltZ, fade, shimmer))
        }
    }

    private fun appearCurve(t: Float): Float {
        if (t >= 1f) return 1f
        if (t <= 0f) return 0f
        val inv = 1f - t
        return 1f - inv * inv * inv + 0.22f * sin(t * PI).toFloat() * inv
    }

    private class RelicEngine {
        private val random = RandomSource.create()
        private val cursor = BlockPos.MutableBlockPos()

        fun wake(r: Relic, wakeAtTick: Int) {
            r.placed = false
            r.wakeAt = wakeAtTick
            r.orbit = 0.55f + 0.45f * random.nextFloat()
            r.lift = random.nextFloat()
            r.grain = 0.82f + 0.3f * random.nextFloat()
            r.phase = random.nextFloat() * TWO_PI
            r.restTurn = signedRandom(0.07f, 0.12f)
        }

        private fun signedRandom(minVal: Float, maxVal: Float): Float {
            val v = minVal + (maxVal - minVal) * random.nextFloat()
            return if (random.nextBoolean()) v else -v
        }

        private fun place(r: Relic, ctx: StepContext) {
            val angle = random.nextFloat() * TWO_PI
            val radius = ctx.spread * r.orbit.toDouble()
            r.x = ctx.px + cos(angle) * radius
            r.y = ctx.py + 0.15
            r.z = ctx.pz + sin(angle) * radius
            r.lastX = r.x
            r.lastY = r.y
            r.lastZ = r.z
            r.vx = -sin(angle) * 0.03f
            r.vy = 0.14f + 0.08f * random.nextFloat()
            r.vz = cos(angle) * 0.03f
            r.yaw = random.nextFloat() * TWO_PI
            r.lastYaw = r.yaw
            r.turn = r.restTurn * 3f
            r.tiltX = 0f
            r.tiltZ = 0f
            r.lastTiltX = 0f
            r.lastTiltZ = 0f
            r.swayX = signedRandom(0.02f, 0.05f)
            r.swayZ = signedRandom(0.02f, 0.05f)
            r.placed = true
            r.placedAt = ctx.age
        }

        fun step(r: Relic, ctx: StepContext) {
            if (!r.placed) {
                if (ctx.age < r.wakeAt) return
                place(r, ctx)
            }

            r.lastX = r.x
            r.lastY = r.y
            r.lastZ = r.z

            val dx = r.x - ctx.px
            val dz = r.z - ctx.pz
            val flat = sqrt(dx * dx + dz * dz)
            val hover = ctx.py + 0.35 + r.lift * (ctx.height + 0.2) + 0.16 * sin((ctx.age + r.phase * 16f) * 0.045f)
            val leash = ctx.spread * 3.0 + 8.0
            if (flat > leash || abs(r.y - hover) > leash) {
                place(r, ctx)
                return
            }

            applyForces(r, ctx, dx, dz, flat, hover)
            integrateWithCollisions(r, ctx)
            updateSpinAndTilt(r, ctx.spin)
        }

        private fun applyForces(
            r: Relic,
            ctx: StepContext,
            dx: Double,
            dz: Double,
            flat: Double,
            hover: Double,
        ) {
            val nx = if (flat > 1.0e-4) (dx / flat).toFloat() else 1f
            val nz = if (flat > 1.0e-4) (dz / flat).toFloat() else 0f
            val pull = (ctx.spread * r.orbit - flat).toFloat() * ORBIT_PULL
            val swirl = ctx.drift * SWIRL
            r.vx += nx * pull - nz * swirl + ctx.moveX * FOLLOW
            r.vz += nz * pull + nx * swirl + ctx.moveZ * FOLLOW

            val wander = (ctx.age + r.phase * 20f) * 0.06f
            r.vx += sin(wander) * WANDER
            r.vz += cos(wander * 1.31f) * WANDER
            r.vy -= GRAVITY

            val sink = hover - r.y
            if (sink > 0.0) {
                r.vy += min(sink, 1.5).toFloat() * BUOYANCY
            }

            r.vx *= AIR_DRAG
            r.vy *= AIR_DRAG
            r.vz *= AIR_DRAG

            val speedSq = r.vx * r.vx + r.vy * r.vy + r.vz * r.vz
            if (speedSq > MAX_SPEED * MAX_SPEED) {
                val k = MAX_SPEED / sqrt(speedSq)
                r.vx *= k
                r.vy *= k
                r.vz *= k
            }
        }

        private fun integrateWithCollisions(r: Relic, ctx: StepContext) {
            val collide = ctx.blockBounce
            val half = (ctx.size * r.grain * 0.5f).toDouble()

            val nextX = r.x + r.vx
            if (collide && isSolid(ctx.level, nextX + half.withSign(r.vx.toDouble()), r.y, r.z)) {
                r.vx = -r.vx * ctx.restitution
                tumble(r, 0.6f)
            } else {
                r.x = nextX
            }

            val nextY = r.y + r.vy
            if (collide && isSolid(ctx.level, r.x, nextY + half.withSign(r.vy.toDouble()), r.z)) {
                if (r.vy < 0f) {
                    r.vx *= GROUND_GRIP
                    r.vz *= GROUND_GRIP
                }
                r.vy = -r.vy * ctx.restitution
                tumble(r, 0.8f)
            } else {
                r.y = nextY
            }

            val nextZ = r.z + r.vz
            if (collide && isSolid(ctx.level, r.x, r.y, nextZ + half.withSign(r.vz.toDouble()))) {
                r.vz = -r.vz * ctx.restitution
                tumble(r, 0.6f)
            } else {
                r.z = nextZ
            }

            if (collide && isSolid(ctx.level, r.x, r.y, r.z)) {
                r.y += 0.2
                r.lastY = r.y
                r.vy = max(r.vy, 0.08f)
            }
        }

        private fun updateSpinAndTilt(r: Relic, spinSpeed: Float) {
            if (abs(r.yaw) > ANGLE_WRAP) {
                val cycles = floor(r.yaw / TWO_PI) * TWO_PI
                r.yaw -= cycles
                r.lastYaw -= cycles
            }
            r.lastYaw = r.yaw
            r.lastTiltX = r.tiltX
            r.lastTiltZ = r.tiltZ

            r.turn += (r.restTurn * spinSpeed - r.turn) * SPIN_SETTLE
            r.yaw += r.turn
            r.swayX = (r.swayX - r.tiltX * TILT_SPRING) * TILT_DAMP
            r.swayZ = (r.swayZ - r.tiltZ * TILT_SPRING) * TILT_DAMP
            r.tiltX = (r.tiltX + r.swayX).coerceIn(-MAX_TILT, MAX_TILT)
            r.tiltZ = (r.tiltZ + r.swayZ).coerceIn(-MAX_TILT, MAX_TILT)
        }

        fun knock(a: Relic, b: Relic, ctx: StepContext) {
            if (!a.placed || !b.placed) return
            val dx = b.x - a.x
            val dy = b.y - a.y
            val dz = b.z - a.z
            val reach = ctx.size * (a.grain + b.grain) * 0.5 * 0.95
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 >= reach * reach || d2 < 1.0e-8) return

            val d = sqrt(d2)
            val nx = (dx / d).toFloat()
            val ny = (dy / d).toFloat()
            val nz = (dz / d).toFloat()
            val push = (reach - d) * 0.5
            a.x -= nx * push
            a.y -= ny * push
            a.z -= nz * push
            b.x += nx * push
            b.y += ny * push
            b.z += nz * push

            val closing = (a.vx - b.vx) * nx + (a.vy - b.vy) * ny + (a.vz - b.vz) * nz
            if (closing <= 0f) return
            val impulse = closing * (1f + ctx.restitution) * 0.5f
            a.vx -= impulse * nx
            a.vy -= impulse * ny
            a.vz -= impulse * nz
            b.vx += impulse * nx
            b.vy += impulse * ny
            b.vz += impulse * nz
            tumble(a, 0.5f)
            tumble(b, 0.5f)
        }

        private fun tumble(r: Relic, strength: Float) {
            r.turn += (random.nextFloat() - 0.5f) * 0.3f * strength
            r.swayX += (random.nextFloat() - 0.5f) * 0.12f * strength
            r.swayZ += (random.nextFloat() - 0.5f) * 0.12f * strength
        }

        private fun isSolid(level: ClientLevel, x: Double, y: Double, z: Double): Boolean {
            cursor.set(Mth.floor(x), Mth.floor(y), Mth.floor(z))
            val state = level.getBlockState(cursor)
            if (state.isAir) return false
            val shape = state.getCollisionShape(level, cursor)
            if (shape.isEmpty) return false

            val lx = x - cursor.x
            val ly = y - cursor.y
            val lz = z - cursor.z
            val inX = lx >= shape.min(Direction.Axis.X) && lx <= shape.max(Direction.Axis.X)
            val inY = ly >= shape.min(Direction.Axis.Y) && ly <= shape.max(Direction.Axis.Y)
            val inZ = lz >= shape.min(Direction.Axis.Z) && lz <= shape.max(Direction.Axis.Z)
            return inX && inY && inZ
        }
    }

    private class RelicRenderer(private val palette: AnubisVisualPalette) {
        fun drawRelic(env: WorldRenderEnvironment, glyph: FloatArray, pos: Vec3, o: RelicOrientation) {
            val cy = cos(o.yaw)
            val sy = sin(o.yaw)
            val cx = cos(o.tiltX)
            val sx = sin(o.tiltX)
            val cz = cos(o.tiltZ)
            val sz = sin(o.tiltZ)

            var ux = cy * cz + sy * sx * sz
            var uy = cx * sz
            var uz = -sy * cz + cy * sx * sz
            val vx = -cy * sz + sy * sx * cz
            val vy = cx * cz
            val vz = sy * sz + cy * sx * cz
            var nx = sy * cx
            var ny = -sx
            var nz = cy * cx

            val cam = env.camera.position()
            val tx = cam.x - pos.x
            val ty = cam.y - pos.y
            val tz = cam.z - pos.z
            val distSqr = tx * tx + ty * ty + tz * tz
            if (distSqr < 1.0e-8) return

            val dist = sqrt(distSqr)
            var facing = ((nx * tx + ny * ty + nz * tz) / dist).toFloat()
            if (facing < 0f) {
                ux = -ux
                uy = -uy
                uz = -uz
                nx = -nx
                ny = -ny
                nz = -nz
                facing = -facing
            }

            if (o.shimmer > 0f) {
                val push = o.extent * HALO_PUSH / dist
                drawHalo(env, Vec3(pos.x - tx * push, pos.y - ty * push, pos.z - tz * push), o.extent, o.shimmer)
            }

            val axisU = Vec3((ux * o.extent).toDouble(), (uy * o.extent).toDouble(), (uz * o.extent).toDouble())
            val axisV = Vec3((vx * o.extent).toDouble(), (vy * o.extent).toDouble(), (vz * o.extent).toDouble())
            val depth = (o.extent * THICKNESS).toDouble()

            if (distSqr < DETAIL_RANGE_SQR && facing < 0.995f) {
                val backOrigin = Vec3(pos.x - nx * depth, pos.y - ny * depth, pos.z - nz * depth)
                env.drawGlyphOriented(glyph, backOrigin, axisU, axisV, withAlpha(palette.shade, BACK_ALPHA * o.fade))
            }

            val light = max(0f, nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z)
            var glint = facing * facing
            glint *= glint
            glint *= glint
            val litBase = lerpArgb(Color4b.BLACK.argb, palette.primary, 0.6f + 0.22f * light + 0.18f * facing)
            val faceRgb = lerpArgb(litBase, palette.shine, glint * GLINT)
            val frontOrigin = Vec3(pos.x + nx * depth, pos.y + ny * depth, pos.z + nz * depth)
            env.drawGlyphOriented(glyph, frontOrigin, axisU, axisV, withAlpha(faceRgb, FACE_ALPHA * o.fade))
        }

        private fun drawHalo(env: WorldRenderEnvironment, haloPos: Vec3, extent: Float, shimmer: Float) {
            for (layer in HALO_SCALES.indices) {
                env.drawGlyphBillboard(
                    AnubisGlyphShapes.DISK,
                    haloPos,
                    extent * HALO_SCALES[layer],
                    0f,
                    withAlpha(palette.primary, shimmer * HALO_WEIGHTS[layer]),
                )
            }
        }
    }

    private class StepContext(
        val level: ClientLevel,
        val px: Double,
        val py: Double,
        val pz: Double,
        val height: Float,
        val moveX: Float,
        val moveZ: Float,
        val restitution: Float,
        val age: Int,
        val size: Float,
        val spread: Float,
        val drift: Float,
        val spin: Float,
        val blockBounce: Boolean,
    )

    private class RelicOrientation(
        val extent: Float,
        val yaw: Float,
        val tiltX: Float,
        val tiltZ: Float,
        val fade: Float,
        val shimmer: Float,
    )

    private class Relic {
        var x: Double = 0.0
        var y: Double = 0.0
        var z: Double = 0.0
        var lastX: Double = 0.0
        var lastY: Double = 0.0
        var lastZ: Double = 0.0
        var vx: Float = 0f
        var vy: Float = 0f
        var vz: Float = 0f
        var yaw: Float = 0f
        var lastYaw: Float = 0f
        var turn: Float = 0f
        var restTurn: Float = 0f
        var tiltX: Float = 0f
        var tiltZ: Float = 0f
        var lastTiltX: Float = 0f
        var lastTiltZ: Float = 0f
        var swayX: Float = 0f
        var swayZ: Float = 0f
        var orbit: Float = 0f
        var lift: Float = 0f
        var grain: Float = 0f
        var phase: Float = 0f
        var placed: Boolean = false
        var wakeAt: Int = 0
        var placedAt: Int = 0
    }
}
