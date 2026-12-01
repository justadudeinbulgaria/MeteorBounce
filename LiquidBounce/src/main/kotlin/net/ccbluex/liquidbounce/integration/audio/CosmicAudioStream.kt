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

import net.minecraft.client.sounds.AudioStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import kotlin.math.min

/**
 * Infinite real-time [AudioStream] backed by [CosmicAmbientSynth].
 *
 * Streams 48 kHz 16-bit little-endian stereo PCM (`AL_FORMAT_STEREO16`) on demand into a single
 * reused direct [ByteBuffer], giving zero disk footprint, zero per-chunk GC allocations, automatic
 * Minecraft Music volume slider integration, and seamless OpenAL device hot-swap recovery.
 */
internal class CosmicAudioStream(
    private val synth: CosmicAmbientSynth = CosmicAmbientSynth(),
    private val duckSupplier: () -> Float = { MenuMusicManager.submenuDuckTarget },
) : AudioStream {

    private var reusableBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(MAX_CHUNK_BYTES).order(ByteOrder.LITTLE_ENDIAN)

    @Volatile
    private var closed: Boolean = false

    override fun getFormat(): AudioFormat = FORMAT

    override fun read(size: Int): ByteBuffer {
        if (closed || size <= 0) {
            reusableBuffer.clear()
            reusableBuffer.limit(0)
            return reusableBuffer
        }

        val cappedBytes = min(size, MAX_CHUNK_BYTES)
        val frames = (cappedBytes / BYTES_PER_FRAME).coerceAtLeast(1)
        val requiredBytes = frames * BYTES_PER_FRAME
        if (reusableBuffer.capacity() < requiredBytes) {
            reusableBuffer = ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.LITTLE_ENDIAN)
        }

        reusableBuffer.clear()
        synth.setSubmenuDuck(duckSupplier().toDouble())
        synth.renderPcm16(reusableBuffer, frames)
        reusableBuffer.flip()
        return reusableBuffer
    }

    override fun close() {
        closed = true
    }

    companion object {
        const val BYTES_PER_FRAME = 4
        const val MAX_CHUNK_FRAMES = 16_384 // ~341 ms per OpenAL buffer (4 buffers = ~1.36s underrun runway)
        const val MAX_CHUNK_BYTES = MAX_CHUNK_FRAMES * BYTES_PER_FRAME

        val FORMAT: AudioFormat = AudioFormat(
            CosmicAmbientSynth.SAMPLE_RATE.toFloat(),
            16,
            2,
            true,
            false,
        )
    }
}
