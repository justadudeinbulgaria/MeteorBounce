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
package net.ccbluex.liquidbounce.integration.audio

import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ResourceReloadEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.clientIdentifier
import net.ccbluex.liquidbounce.utils.client.clientLogger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.client.resources.sounds.Sound
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.AudioStream
import net.minecraft.client.sounds.WeighedSoundEvents
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.resources.Resource
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.util.RandomSource
import net.minecraft.util.valueproviders.ConstantFloat
import java.io.FileInputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Streams MeteorBounce's infinite real-time generative dark-cosmic PS4-inspired ambient menu
 * soundtrack via [CosmicAudioStream] (or an optional user override at `<clientRoot>/menu_music.ogg`)
 * while in menus, smoothly ducking filter warmth in submenus, fading out upon entering a world,
 * and suppressing overlapping vanilla menu music.
 */
internal object MenuMusicManager : EventListener {

    private val logger = clientLogger("MenuMusicManager")

    private const val SOUND_NAME = "menu_cosmos"
    private const val OVERRIDE_FILE_NAME = "menu_music.ogg"
    private const val FADE_IN_PER_TICK = 0.03f
    private const val FADE_OUT_PER_TICK = 0.06f
    private const val MIN_ACTIVE_VOLUME = 0.005f
    private const val SUBMENU_DUCK_AMOUNT = 0.65f

    private val soundLocation: Identifier = clientIdentifier(SOUND_NAME)
    internal val soundStreamPath: Identifier = Sound.SOUND_LISTER.idToFile(soundLocation)
    private val soundEvent: SoundEvent = SoundEvent.createVariableRangeEvent(soundLocation)

    private var activeTrack: MenuMusicSoundInstance? = null

    @Volatile
    private var overrideRegistered: Boolean = false

    @Volatile
    internal var submenuDuckTarget: Float = 0f

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val shouldPlay = shouldBePlaying()
        submenuDuckTarget = computeSubmenuDuck(isOnTitleScreen)
        val current = activeTrack

        if (shouldPlay) {
            if (current == null || current.isStopped || !mc.soundManager.isActive(current)) {
                val fresh = MenuMusicSoundInstance()
                activeTrack = fresh
                mc.soundManager.play(fresh)
            }
        } else if (current != null) {
            if (SelfDestruct.isDestructed) {
                mc.soundManager.stop(current)
                activeTrack = null
            } else if (current.isStopped || !mc.soundManager.isActive(current)) {
                activeTrack = null
            }
        }
    }

    @Suppress("unused")
    private val resourceReloadHandler = handler<ResourceReloadEvent> {
        activeTrack = null
    }

    @JvmStatic
    fun registerSounds(
        registry: MutableMap<Identifier, WeighedSoundEvents>,
        cache: MutableMap<Identifier, Resource>,
    ) {
        val sound = Sound(
            soundLocation,
            ConstantFloat.of(1f),
            ConstantFloat.of(1f),
            1,
            Sound.Type.FILE,
            true,
            false,
            16,
        )

        registry.putIfAbsent(soundLocation, WeighedSoundEvents(soundLocation, null).apply { addSound(sound) })

        val overrideFile = ConfigSystem.rootFolder.resolve(OVERRIDE_FILE_NAME)
            .takeIf { it.isFile && it.canRead() }
        if (overrideFile != null) {
            overrideRegistered = true
            cache.putIfAbsent(sound.path, Resource(mc.vanillaPackResources) { FileInputStream(overrideFile) })
            logger.info("Registered custom MeteorBounce menu music override '{}'.", overrideFile.name)
        } else {
            overrideRegistered = false
            logger.info("Registered MeteorBounce real-time generative cosmic ambient music '{}'.", soundLocation)
        }
    }

    @JvmStatic
    fun shouldInterceptStream(path: Identifier): Boolean =
        shouldInterceptStream(path, hasOverride = overrideRegistered)

    internal fun shouldInterceptStream(path: Identifier, hasOverride: Boolean): Boolean =
        !hasOverride && path == soundStreamPath

    @JvmStatic
    fun createLiveStream(): AudioStream {
        logger.debug("Starting real-time generative CosmicAudioStream for '{}'.", soundLocation)
        return CosmicAudioStream()
    }

    @JvmStatic
    fun shouldSuppressVanillaMusic(): Boolean = shouldBePlaying()

    fun shouldBePlaying(): Boolean = shouldPlayMenuMusic(
        enabled = ThemeManager.menuMusic,
        selfDestructed = SelfDestruct.isDestructed,
        inWorld = mc.level != null,
        initialized = LiquidBounce.isInitialized,
    )

    fun shouldPlayMenuMusic(
        enabled: Boolean,
        selfDestructed: Boolean,
        inWorld: Boolean,
        initialized: Boolean,
    ): Boolean = initialized && enabled && !selfDestructed && !inWorld

    fun stepFadeVolume(current: Float, target: Float, fadingIn: Boolean): Float {
        val clampedTarget = target.coerceIn(0f, 1f)
        return if (fadingIn) {
            min(clampedTarget, current + FADE_IN_PER_TICK).coerceIn(0f, 1f)
        } else {
            max(clampedTarget, current - FADE_OUT_PER_TICK).coerceIn(0f, 1f)
        }
    }

    internal fun computeSubmenuDuck(isTitleScreen: Boolean): Float =
        if (isTitleScreen) 0f else SUBMENU_DUCK_AMOUNT

    internal fun isTrackPlaying(): Boolean {
        val current = activeTrack ?: return false
        return !current.isStopped && mc.soundManager.isActive(current)
    }

    private val isOnTitleScreen: Boolean
        get() {
            val screen = mc.gui.screen()
            val customType = (screen as? CustomSharedMinecraftScreen)?.screenType
            return screen == null ||
                screen is TitleScreen ||
                customType == CustomScreenType.TITLE ||
                customType == CustomScreenType.BASIC_MENU
        }

    private class MenuMusicSoundInstance : AbstractTickableSoundInstance(
        soundEvent,
        SoundSource.MUSIC,
        RandomSource.create(),
    ) {
        init {
            this.looping = true
            this.delay = 0
            this.attenuation = SoundInstance.Attenuation.NONE
            this.relative = true
            this.volume = 0.01f
            this.pitch = 1.0f
        }

        override fun tick() {
            val shouldPlay = shouldBePlaying()
            val target = if (shouldPlay) ThemeManager.menuMusicVolume.coerceIn(0.05f, 1.0f) else 0f
            this.volume = stepFadeVolume(this.volume, target, shouldPlay)
            if (!shouldPlay && this.volume <= MIN_ACTIVE_VOLUME) {
                this.stop()
                if (activeTrack === this) {
                    activeTrack = null
                }
            }
        }
    }
}
