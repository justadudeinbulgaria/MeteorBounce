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
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawGlyphBillboard
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.lerpArgb
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.withAlpha
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphShapes
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.network.isDeathProtection
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.projectile.arrow.ThrownTrident
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Port of Anubis `RelicParticlesModule` — zero-alloc pooled 3D Egyptian glyph particles for
 * totem pops, projectile trails, and footsteps.
 */
object ModuleRelicParticles : ClientModule(
    name = "RelicParticles",
    category = ModuleCategories.RENDER,
    aliases = listOf("EgyptianParticles"),
), AnubisModule {

    enum class GlyphChoice(override val tag: String) : Tagged {
        MIXED("Mixed"),
        ANKH("Ankh"),
        SCARAB("Scarab"),
        SAND("Sand"),
        SPARK("Spark"),
    }

    private const val CAPACITY = 600
    private const val BASE_SIZE = 0.085f
    private const val PROJECTILE_RANGE_SQR = 6400.0
    private const val RESTING_SQR = 9.0e-4
    private const val STEP_MIN_SPEED = 0.07
    private const val CULL_DISTANCE_SQR = 9216.0
    private const val DETAIL_DISTANCE_SQR = 484.0
    private const val HALO_SCALE = 2.3f
    private const val HALO_ALPHA = 0.17f
    private const val TWO_PI = (PI * 2.0).toFloat()

    private const val KIND_ANKH: Byte = 0
    private const val KIND_SCARAB: Byte = 1
    private const val KIND_GRAIN: Byte = 2
    private const val KIND_SPARK: Byte = 3

    private const val ROLE_NONE = -1
    private const val ROLE_PEARL = 0
    private const val ROLE_ARROW = 1
    private const val ROLE_TRIDENT = 2

    private val MIXED_ORDER = byteArrayOf(KIND_ANKH, KIND_SPARK, KIND_SCARAB, KIND_SPARK, KIND_GRAIN, KIND_SPARK)

    private val totemPops by boolean("TotemPops", true)
    private val popGlyph by enumChoice("PopGlyph", GlyphChoice.MIXED).visibleWhen { totemPops }
    private val popBurst by int("PopBurst", 26, 4..80).visibleWhen { totemPops }
    private val ownPops by boolean("OwnPops", true).visibleWhen { totemPops }

    private val projectiles by boolean("Projectiles", true)
    private val pearls by boolean("Pearls", true).visibleWhen { projectiles }
    private val arrows by boolean("Arrows", true).visibleWhen { projectiles }
    private val tridents by boolean("Tridents", true).visibleWhen { projectiles }
    private val trailGlyph by enumChoice("TrailGlyph", GlyphChoice.SPARK).visibleWhen { projectiles }
    private val trailDensity by int("TrailDensity", 2, 1..6).visibleWhen { projectiles }

    private val footsteps by boolean("Footsteps", false)
    private val stepGlyph by enumChoice("StepGlyph", GlyphChoice.SAND).visibleWhen { footsteps }
    private val stepDensity by int("StepDensity", 2, 1..6).visibleWhen { footsteps }

    private val size by float("Size", 1.0f, 0.3f..2.5f)
    private val lifetime by float("Lifetime", 1.4f, 0.3f..4.0f, "s")
    private val limit by int("Limit", 240, 40..CAPACITY)
    private val halo by boolean("Halo", true)

    private val colorMode by enumChoice("ColorMode", AnubisColorMode.THEME)
    private val mainColor by color("MainColor", AnubisGlyphRenderer.DEFAULT_MAIN_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }
    private val secondColor by color("SecondColor", AnubisGlyphRenderer.DEFAULT_SECOND_COLOR)
        .visibleWhen { colorMode == AnubisColorMode.MANUAL }

    private val pool = ParticlePool(CAPACITY)
    private val palette = AnubisVisualPalette()
    private val emitter = ParticleEmitter(pool, palette)
    private var boundLevel: ClientLevel? = null
    private var lastFrameNs: Long = 0L

    override fun onEnabled() {
        resetState()
    }

    override fun onDisabled() {
        resetState()
    }

    private fun resetState() {
        pool.clear()
        boundLevel = null
        lastFrameNs = 0L
    }

    private fun bindLevel(level: ClientLevel?): Boolean {
        if (level == null) {
            if (boundLevel != null) resetState()
            return false
        }
        if (level !== boundLevel) {
            pool.clear()
            boundLevel = level
        }
        return true
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (!totemPops || event.origin != TransferOrigin.INCOMING) return@handler
        when (val packet = event.packet) {
            is ClientboundEntityEventPacket -> handleEntityEvent(packet)
            is ClientboundBundlePacket -> {
                for (inner in packet.subPackets()) {
                    if (inner is ClientboundEntityEventPacket) handleEntityEvent(inner)
                }
            }
        }
    }

    private fun handleEntityEvent(packet: ClientboundEntityEventPacket) {
        if (!packet.isDeathProtection) return
        mc.execute {
            if (!running) return@execute
            val level = mc.level ?: return@execute
            val entity = packet.getEntity(level) as? LivingEntity ?: return@execute
            if (!entity.isRemoved && bindLevel(level)) {
                if (entity === mc.player && !ownPops) return@execute
                palette.resolve(colorMode, mainColor, secondColor)
                emitter.spawnTotemBurst(entity, popGlyph, popBurst, emitConfig())
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level
        if (!bindLevel(level) || level == null) return@handler

        palette.resolve(colorMode, mainColor, secondColor)
        val cfg = emitConfig()
        if (projectiles) {
            emitter.emitProjectileTrails(level, player, trailGlyph, trailDensity, cfg) { entity -> projectileRole(entity) }
        }
        if (footsteps) {
            emitter.emitFootsteps(player, stepGlyph, stepDensity, cfg)
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!bindLevel(mc.level)) return@handler

        val now = System.nanoTime()
        var dt = if (lastFrameNs == 0L) 0f else min(0.1f, (now - lastFrameNs) / 1.0e9f)
        lastFrameNs = now
        if (mc.isPaused) dt = 0f

        pool.trim(limit)
        pool.step(dt)
        if (pool.count > 0) {
            pool.draw(event.environment, halo)
        }
    }

    private fun emitConfig(): EmitConfig = EmitConfig(size, lifetime, limit)

    private fun projectileRole(entity: Entity): Int {
        if (entity.isRemoved) return ROLE_NONE
        return when (entity) {
            is ThrownEnderpearl -> if (pearls) ROLE_PEARL else ROLE_NONE
            is ThrownTrident -> if (tridents) ROLE_TRIDENT else ROLE_NONE
            is AbstractArrow -> if (arrows) ROLE_ARROW else ROLE_NONE
            else -> ROLE_NONE
        }
    }

    private class EmitConfig(val size: Float, val lifetime: Float, val limit: Int)

    private class ParticleEmitter(
        private val pool: ParticlePool,
        private val palette: AnubisVisualPalette,
    ) {
        private val spawnSpec = SpawnSpec()
        private val random = RandomSource.create()

        fun spawnTotemBurst(entity: LivingEntity, mode: GlyphChoice, total: Int, cfg: EmitConfig) {
            val box = entity.boundingBox
            for (i in 0 until total) {
                val kind = pickKind(mode, i)
                val px = box.minX + box.xsize * random.nextDouble()
                val py = box.minY + box.ysize * (0.15 + 0.8 * random.nextDouble())
                val pz = box.minZ + box.zsize * random.nextDouble()
                val heading = random.nextFloat() * TWO_PI
                val out = outwardFor(kind) * (0.45f + random.nextFloat())
                val up = upwardFor(kind) * (0.55f + 0.8f * random.nextFloat())
                emitParticle(kind, px, py, pz, cos(heading) * out, up, sin(heading) * out, 1f, 1f, colorFor(kind, ROLE_NONE), cfg)
            }
        }

        fun emitProjectileTrails(
            level: ClientLevel,
            player: LocalPlayer,
            mode: GlyphChoice,
            density: Int,
            cfg: EmitConfig,
            roleOf: (Entity) -> Int,
        ) {
            for (entity in level.entitiesForRendering()) {
                val role = roleOf(entity)
                if (role == ROLE_NONE) continue

                val dx = entity.x - entity.xo
                val dy = entity.y - entity.yo
                val dz = entity.z - entity.zo
                if (dx * dx + dy * dy + dz * dz < RESTING_SQR) continue
                if (entity.distanceToSqr(player) > PROJECTILE_RANGE_SQR) continue

                val mid = entity.bbHeight * 0.5
                for (i in 0 until density) {
                    val f = (i + random.nextFloat()) / density
                    val kind = pickKind(mode, entity.tickCount * density + i)
                    emitParticle(
                        kind,
                        entity.xo + dx * f + jitter(0.06f),
                        entity.yo + dy * f + mid + jitter(0.06f),
                        entity.zo + dz * f + jitter(0.06f),
                        jitter(0.3f),
                        jitter(0.3f) + 0.15f,
                        jitter(0.3f),
                        0.55f,
                        0.8f,
                        colorFor(kind, role),
                        cfg,
                    )
                }
            }
        }

        fun emitFootsteps(player: LocalPlayer, mode: GlyphChoice, stepCount: Int, cfg: EmitConfig) {
            if (!player.onGround() || player.isSpectator || player.isPassenger || player.isInLiquid) {
                return
            }

            val dx = player.x - player.xo
            val dz = player.z - player.zo
            val speed = sqrt(dx * dx + dz * dz)
            if (speed < STEP_MIN_SPEED) return

            val total = stepCount + if (player.isSprinting) 1 else 0
            for (i in 0 until total) {
                val kind = pickKind(mode, player.tickCount * total + i)
                val back = 0.2 + 0.3 * random.nextDouble()
                emitParticle(
                    kind,
                    player.x - dx / speed * back + jitter(0.22f),
                    player.y + 0.04,
                    player.z - dz / speed * back + jitter(0.22f),
                    (-dx * 7.0).toFloat() + jitter(0.5f),
                    0.8f + random.nextFloat() * 1.1f,
                    (-dz * 7.0).toFloat() + jitter(0.5f),
                    0.7f,
                    0.75f,
                    colorFor(kind, ROLE_NONE),
                    cfg,
                )
            }
        }

        @Suppress("LongParameterList")
        private fun emitParticle(
            kind: Byte,
            x: Double,
            y: Double,
            z: Double,
            vx: Float,
            vy: Float,
            vz: Float,
            lifeScale: Float,
            sizeScale: Float,
            rgb: Int,
            cfg: EmitConfig,
        ) {
            val life = cfg.lifetime * lifeScale * (0.75f + 0.5f * random.nextFloat())
            val scale = BASE_SIZE * cfg.size * sizeScale * sizeOf(kind) * (0.8f + 0.4f * random.nextFloat())
            val turn = spinOf(kind) * (if (random.nextBoolean()) 1f else -1f) * (0.5f + random.nextFloat())
            val angle = if (kind == KIND_ANKH) jitter(0.35f) else random.nextFloat() * TWO_PI

            spawnSpec.kind = kind
            spawnSpec.x = x
            spawnSpec.y = y
            spawnSpec.z = z
            spawnSpec.vx = vx
            spawnSpec.vy = vy
            spawnSpec.vz = vz
            spawnSpec.lifetime = life
            spawnSpec.scale = scale
            spawnSpec.angle = angle
            spawnSpec.turn = turn
            spawnSpec.seed = random.nextFloat()
            spawnSpec.rgb = rgb
            pool.spawn(spawnSpec, cfg.limit)
        }

        private fun pickKind(choice: GlyphChoice, index: Int): Byte = when (choice) {
            GlyphChoice.ANKH -> KIND_ANKH
            GlyphChoice.SCARAB -> KIND_SCARAB
            GlyphChoice.SAND -> KIND_GRAIN
            GlyphChoice.SPARK -> KIND_SPARK
            GlyphChoice.MIXED -> MIXED_ORDER[Math.floorMod(index, MIXED_ORDER.size)]
        }

        private fun colorFor(kind: Byte, role: Int): Int {
            val r = random.nextFloat()
            val base = when (kind) {
                KIND_ANKH -> if (r < 0.6f) palette.primary else palette.highlight
                KIND_SCARAB -> if (r < 0.55f) palette.secondary else palette.companion
                KIND_GRAIN -> {
                    val dust = palette.dust
                    when {
                        r < 0.4f -> dust
                        r < 0.75f -> AnubisVisualPalette.lift(dust, 0.4f)
                        else -> lerpArgb(dust, palette.secondary, 0.3f)
                    }
                }
                else -> lerpArgb(palette.highlight, Color4b.WHITE.argb, r * 0.35f)
            }

            return when (role) {
                ROLE_PEARL -> lerpArgb(base, palette.companion, 0.55f)
                ROLE_TRIDENT -> lerpArgb(base, palette.secondary, 0.45f)
                else -> base
            }
        }

        private fun sizeOf(kind: Byte): Float = when (kind) {
            KIND_ANKH -> 1.35f
            KIND_SCARAB -> 1.15f
            KIND_GRAIN -> 0.5f
            else -> 0.9f
        }

        private fun spinOf(kind: Byte): Float = when (kind) {
            KIND_ANKH -> 0.5f
            KIND_SCARAB -> 1.1f
            KIND_GRAIN -> 5.0f
            else -> 2.8f
        }

        private fun outwardFor(kind: Byte): Float = when (kind) {
            KIND_ANKH -> 0.8f
            KIND_SCARAB -> 2.1f
            KIND_GRAIN -> 1.5f
            else -> 3.4f
        }

        private fun upwardFor(kind: Byte): Float = when (kind) {
            KIND_ANKH -> 1.1f
            KIND_SCARAB -> 1.7f
            KIND_GRAIN -> 2.6f
            else -> 2.4f
        }

        private fun jitter(amount: Float): Float = (random.nextFloat() * 2f - 1f) * amount
    }

    private class SpawnSpec {
        var kind: Byte = 0
        var x: Double = 0.0
        var y: Double = 0.0
        var z: Double = 0.0
        var vx: Float = 0f
        var vy: Float = 0f
        var vz: Float = 0f
        var lifetime: Float = 1f
        var scale: Float = 1f
        var angle: Float = 0f
        var turn: Float = 0f
        var seed: Float = 0f
        var rgb: Int = 0
    }

    private class ParticlePool(private val capacity: Int) {
        private val x = DoubleArray(capacity)
        private val y = DoubleArray(capacity)
        private val z = DoubleArray(capacity)
        private val vx = FloatArray(capacity)
        private val vy = FloatArray(capacity)
        private val vz = FloatArray(capacity)
        private val age = FloatArray(capacity)
        private val life = FloatArray(capacity)
        private val size = FloatArray(capacity)
        private val rot = FloatArray(capacity)
        private val spin = FloatArray(capacity)
        private val seed = FloatArray(capacity)
        private val kind = ByteArray(capacity)
        private val color = IntArray(capacity)

        var count: Int = 0
            private set

        fun clear() {
            count = 0
        }

        fun spawn(spec: SpawnSpec, limit: Int) {
            val cap = min(capacity, max(1, limit))
            val slot = if (count < cap) count++ else oldestIndex()
            x[slot] = spec.x
            y[slot] = spec.y
            z[slot] = spec.z
            vx[slot] = spec.vx
            vy[slot] = spec.vy
            vz[slot] = spec.vz
            age[slot] = 0f
            life[slot] = max(0.05f, spec.lifetime)
            size[slot] = spec.scale
            rot[slot] = spec.angle
            spin[slot] = spec.turn
            seed[slot] = spec.seed
            kind[slot] = spec.kind
            color[slot] = spec.rgb
        }

        fun trim(limit: Int) {
            val target = max(0, limit)
            while (count > target) {
                removeAt(oldestIndex())
            }
        }

        fun step(dt: Float) {
            if (dt <= 0f) return
            for (i in count - 1 downTo 0) {
                val a = age[i] + dt
                if (a >= life[i]) {
                    removeAt(i)
                    continue
                }
                age[i] = a
                stepParticle(i, a, dt)
            }
        }

        private fun stepParticle(i: Int, a: Float, dt: Float) {
            val drag: Float
            val lift: Float
            when (kind[i]) {
                KIND_ANKH -> {
                    drag = 1.6f
                    lift = 0.7f
                    vx[i] += sin(a * 2.3f + seed[i] * 6f) * 0.35f * dt
                    vz[i] += cos(a * 1.9f + seed[i] * 6f) * 0.35f * dt
                }
                KIND_SCARAB -> {
                    drag = 0.8f
                    lift = -1.1f
                    val turn = (if (seed[i] > 0.5f) 1.8f else -1.8f) * dt
                    val cosT = cos(turn)
                    val sinT = sin(turn)
                    val nx = vx[i] * cosT - vz[i] * sinT
                    vz[i] = vx[i] * sinT + vz[i] * cosT
                    vx[i] = nx
                }
                KIND_GRAIN -> {
                    drag = 0.9f
                    lift = -6.5f
                }
                else -> {
                    drag = 3.4f
                    lift = -1.6f
                }
            }

            val keep = max(0f, 1f - drag * dt)
            vx[i] *= keep
            vy[i] = vy[i] * keep + lift * dt
            vz[i] *= keep
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            z[i] += vz[i] * dt
            rot[i] += spin[i] * dt
        }

        fun draw(env: WorldRenderEnvironment, showHalo: Boolean) {
            val camPos = env.camera.position()
            val forward = env.camera.forwardVector()

            for (i in 0 until count) {
                val px = x[i]
                val py = y[i]
                val pz = z[i]
                val dx = px - camPos.x
                val dy = py - camPos.y
                val dz = pz - camPos.z
                val depth = dx * forward.x() + dy * forward.y() + dz * forward.z()
                if (depth < 0.05) continue

                val distSqr = dx * dx + dy * dy + dz * dz
                if (distSqr > CULL_DISTANCE_SQR) continue

                drawSingle(env, i, Vec3(px, py, pz), distSqr, showHalo)
            }
        }

        private fun drawSingle(
            env: WorldRenderEnvironment,
            i: Int,
            pos: Vec3,
            distSqr: Double,
            showHalo: Boolean,
        ) {
            val t = age[i] / life[i]
            var fade = min(1f, t * 9f) * (1f - t * t)
            var scale = size[i]
            var squash = 1f
            var shape = when (kind[i]) {
                KIND_ANKH -> {
                    scale *= bloomCurve(min(1f, t * 5f)) * (1f - 0.35f * t)
                    AnubisGlyphShapes.ANKH
                }
                KIND_SCARAB -> {
                    squash = 0.72f + 0.28f * abs(sin(age[i] * 15f + seed[i] * 9f))
                    AnubisGlyphShapes.SCARAB
                }
                KIND_GRAIN -> AnubisGlyphShapes.GRAIN
                else -> {
                    scale *= 1f - 0.6f * t
                    fade *= 0.75f + 0.25f * sin(age[i] * 23f + seed[i] * 12f)
                    AnubisGlyphShapes.SPARK
                }
            }

            if (fade < 0.012f) return
            val rgb = color[i]
            val detailed = distSqr < DETAIL_DISTANCE_SQR

            if (showHalo && detailed) {
                env.drawGlyphBillboard(
                    AnubisGlyphShapes.OCTAGON,
                    pos,
                    scale * HALO_SCALE,
                    argb = withAlpha(rgb, fade * HALO_ALPHA),
                )
            }
            if (!detailed && shape !== AnubisGlyphShapes.GRAIN) {
                shape = AnubisGlyphShapes.DIAMOND
            }

            env.drawGlyphBillboard(
                shape,
                pos,
                AnubisGlyphRenderer.BillboardSpec(scale * squash, scale, rot[i]),
                withAlpha(rgb, fade),
            )
        }

        private fun bloomCurve(t: Float): Float {
            val u = t - 1f
            return 1f + 2.2f * u * u * u + 1.2f * u * u
        }

        private fun oldestIndex(): Int {
            var best = 0
            var worst = -1f
            for (i in 0 until count) {
                val progress = age[i] / life[i]
                if (progress > worst) {
                    worst = progress
                    best = i
                }
            }
            return best
        }

        private fun removeAt(i: Int) {
            val last = --count
            if (i == last) return
            x[i] = x[last]
            y[i] = y[last]
            z[i] = z[last]
            vx[i] = vx[last]
            vy[i] = vy[last]
            vz[i] = vz[last]
            age[i] = age[last]
            life[i] = life[last]
            size[i] = size[last]
            rot[i] = rot[last]
            spin[i] = spin[last]
            seed[i] = seed[last]
            kind[i] = kind[last]
            color[i] = color[last]
        }
    }
}
