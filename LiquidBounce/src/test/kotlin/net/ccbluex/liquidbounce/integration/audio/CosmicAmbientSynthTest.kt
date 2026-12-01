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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

internal class CosmicAmbientSynthTest {

    @Test
    fun `voice leading minimizes total semitone motion across modal transitions`() {
        val current = intArrayOf(55, 58, 62, 63) // Cm9
        val targetPcs = intArrayOf(7, 10, 0, 2) // AbMaj9#11
        val next = CosmicAmbientSynth.solveVoiceLeading(current, targetPcs)

        assertEquals(4, next.size)
        assertEquals(4, next.toSet().size, "Voicing should stay open without unison collisions")
        for (i in 0 until 3) {
            assertTrue(next[i] < next[i + 1], "Voicing should be sorted ascending: ${next.contentToString()}")
        }
        for (note in next) {
            assertTrue(note in 50..74, "Voicing note $note outside velvet register [50..74]")
        }
        val totalMotion = current.indices.sumOf { abs(next[it] - current[it]) }
        assertTrue(totalMotion <= 5, "Expected <= 5 semitones voice-leading motion, got $totalMotion")
    }

    @Test
    fun `stateful chunk synthesis produces finite non-clipping audio with zero block-boundary clicks`() {
        val synth = CosmicAmbientSynth(20260504L)
        val chunkFrames = 4096
        val numChunks = 60 // ~5.12 seconds
        val pcmBuf = ByteBuffer.allocateDirect(chunkFrames * 4).order(ByteOrder.LITTLE_ENDIAN)

        val totalFrames = chunkFrames * numChunks
        val left = DoubleArray(totalFrames)
        val right = DoubleArray(totalFrames)

        var peak = 0.0
        var sumSq = 0.0
        for (c in 0 until numChunks) {
            pcmBuf.clear()
            synth.renderPcm16(pcmBuf, chunkFrames)
            pcmBuf.flip()
            assertEquals(chunkFrames * 4, pcmBuf.remaining())

            val base = c * chunkFrames
            for (i in 0 until chunkFrames) {
                val l = pcmBuf.short.toDouble() / 32768.0
                val r = pcmBuf.short.toDouble() / 32768.0
                left[base + i] = l
                right[base + i] = r
                val aL = abs(l)
                val aR = abs(r)
                if (aL > peak) peak = aL
                if (aR > peak) peak = aR
                sumSq += l * l + r * r
            }
        }

        val rms = sqrt(sumSq / (2.0 * totalFrames))
        assertTrue(peak < 0.96, "Peak too hot (risk of clipping): $peak")
        assertTrue(rms in 0.03..0.40, "Unexpected ambient RMS level: $rms")

        // Compare 4096-frame block-boundary seam steps against 99.9th percentile interior sample deltas
        val interiorDiffs = DoubleArray((totalFrames - 1) * 2)
        var idx = 0
        for (i in 1 until totalFrames) {
            interiorDiffs[idx++] = abs(left[i] - left[i - 1])
            interiorDiffs[idx++] = abs(right[i] - right[i - 1])
        }
        interiorDiffs.sort()
        val p999 = interiorDiffs[(interiorDiffs.size * 0.999).toInt()]

        var maxSeam = 0.0
        for (c in 1 until numChunks) {
            val b = c * chunkFrames
            val dL = abs(left[b] - left[b - 1])
            val dR = abs(right[b] - right[b - 1])
            if (dL > maxSeam) maxSeam = dL
            if (dR > maxSeam) maxSeam = dR
        }
        assertTrue(
            maxSeam < 0.035 && maxSeam <= p999 * 3.5,
            "Block-boundary click detected: maxSeam=$maxSeam, p99.9=$p999"
        )
    }

    @Test
    fun `macro Perlin energy drifts across low space pockets and high swells over 10 minutes`() {
        val synth = CosmicAmbientSynth(20260504L)
        var minE = 1.0
        var maxE = 0.0
        for (sec in 0..600 step 2) {
            val e = synth.macroEnergyAt(sec.toDouble())
            assertTrue(e in 0.0..1.0, "Energy out of [0, 1] range: $e")
            if (e < minE) minE = e
            if (e > maxE) maxE = e
        }
        assertTrue(minE < 0.25 && maxE > 0.75, "Expected full macro breathing range, got [$minE, $maxE]")
    }

    @Test
    fun `diversified compositional engine visits all 3 cosmic realms, multiple gestures, and new timbres`() {
        val synth = CosmicAmbientSynth(20260504L)
        val realmsSeen = mutableSetOf(synth.currentRealm())
        val chordsSeen = mutableSetOf(synth.currentChordIndex())
        val gesturesSeen = mutableSetOf(synth.lastGesture())
        var sawChoir = false
        var sawPulse = false

        // Walk 3 simulated minutes of composition state (256-sample sub-blocks)
        val steps = (180 * CosmicAmbientSynth.SAMPLE_RATE) / 256
        repeat(steps) {
            synth.advanceCompositionForTest(256)
            realmsSeen.add(synth.currentRealm())
            chordsSeen.add(synth.currentChordIndex())
            gesturesSeen.add(synth.lastGesture())
            if (synth.hasActiveChoirVoice()) sawChoir = true
            if (synth.hasActivePulseVoice()) sawPulse = true
        }

        assertEquals(setOf(0, 1, 2), realmsSeen, "Expected visits across all 3 cosmic realms, saw $realmsSeen")
        assertTrue(chordsSeen.size >= 6, "Expected >= 6 distinct chords over 3 min, saw ${chordsSeen.size}: $chordsSeen")
        assertTrue(gesturesSeen.size >= 4, "Expected >= 4 distinct Rhodes/harp gestures, saw $gesturesSeen")
        assertTrue(sawChoir, "Expected bowed-glass cosmic choir voice to trigger over 3 minutes")
        assertTrue(sawPulse, "Expected low-mid cosmic pulse layer to trigger over 3 minutes")
    }

    @Test
    fun `Fletcher-Munson presence compensation rolls off upper-register bells above 600 Hz`() {
        assertEquals(1.0, CosmicAmbientSynth.earPresenceCompensation(523.25), 1e-6) // C5 untouched
        assertEquals(1.0, CosmicAmbientSynth.earPresenceCompensation(600.0), 1e-6)
        val d6Comp = CosmicAmbientSynth.earPresenceCompensation(1174.66) // D6
        val ds6Comp = CosmicAmbientSynth.earPresenceCompensation(1244.51) // D#6
        assertTrue(d6Comp in 0.65..0.80, "Expected ~-2.5 dB compensation at D6, got $d6Comp")
        assertTrue(ds6Comp < d6Comp, "Expected monotonic roll-off above D6, got $ds6Comp vs $d6Comp")
    }

    @Test
    fun `elliptical bass-mono crossover keeps sub under 180 Hz mono while widening upper shimmer`() {
        val (lowSideRatio, hiSideRatio) = measureBandSideRatios(
            CosmicAmbientSynth(20261201L),
            CosmicAmbientSynth.SAMPLE_RATE * 6,
        )
        assertTrue(lowSideRatio < 0.16, "Sub-180 Hz bass should stay tight mono (lowSideRatio=$lowSideRatio)")
        assertTrue(hiSideRatio > 0.30, "Upper shimmer/reverb should have wide cosmic stereo (hiSideRatio=$hiSideRatio)")
        assertTrue(
            hiSideRatio > lowSideRatio * 2.5,
            "Upper band should be markedly wider than sub band (hi=$hiSideRatio vs low=$lowSideRatio)"
        )
    }

    @Test
    fun `filter smoothing and 5ms micro-fade prevent micro-clicks across quiet realm transitions`() {
        val synth = CosmicAmbientSynth(20261201L)
        advanceSynth(synth, 196 * CosmicAmbientSynth.SAMPLE_RATE)
        val maxSecondDiff = measureMaxSecondDiffWithDuckStep(synth, 8 * CosmicAmbientSynth.SAMPLE_RATE)
        assertTrue(
            maxSecondDiff < 0.015,
            "Detected sharp discontinuity tick in quiet stretch / filter step (maxSecondDiff=$maxSecondDiff)"
        )
    }

    @Test
    fun `active voices never mutate pitch mid-note or mid-release across chord shifts`() {
        val synth = CosmicAmbientSynth(77419083L)
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        val prevStage = IntArray(CosmicAmbientSynth.voicePoolSize())
        val prevGen = IntArray(CosmicAmbientSynth.voicePoolSize())
        val prevHz = DoubleArray(CosmicAmbientSynth.voicePoolSize())

        // Render 40 seconds spanning 3 chord changes, choir swells, and sub crossfades
        val chunks = (40 * CosmicAmbientSynth.SAMPLE_RATE) / chunk
        repeat(chunks) {
            buf.clear()
            synth.renderPcm16(buf, chunk)
            for (v in prevStage.indices) {
                val st = synth.voiceStageForTest(v)
                val gen = synth.voiceGenerationForTest(v)
                val hz = synth.voiceHzForTest(v)
                if (prevStage[v] != 0 && st != 0 && gen == prevGen[v]) {
                    assertEquals(
                        prevHz[v],
                        hz,
                        1e-9,
                        "Voice slot $v mutated pitch mid-flight from ${prevHz[v]} Hz to $hz Hz (tape-drop risk)"
                    )
                }
                prevStage[v] = st
                prevGen[v] = gen
                prevHz[v] = hz
            }
        }
    }

    @Test
    fun `quiet outro stays free of sharp high-frequency discontinuity ticks`() {
        val synth = CosmicAmbientSynth(77419083L)
        advanceSynth(synth, 199 * CosmicAmbientSynth.SAMPLE_RATE) // Settle HPF at 03:19 before measuring 03:20..04:15
        val peakHp = measurePeakHighPassTransient(
            synth,
            warmupFrames = CosmicAmbientSynth.SAMPLE_RATE,
            measureFrames = 55 * CosmicAmbientSynth.SAMPLE_RATE,
        )
        assertTrue(
            peakHp < 0.0013,
            "Detected sharp >2.5 kHz transient tick in quiet outro (peakHp=$peakHp)"
        )
    }

    @Test
    fun `voice leading and chord graph never emit minor-second, minor-ninth, or cross-chord chromatic clashes`() {
        // Direct stress test: Cm9 pitch classes {7, 10, 2, 3} contain D(2) and Eb(3) — solver must separate them by >1 semitone
        val cm9 = CosmicAmbientSynth.solveVoiceLeading(intArrayOf(51, 55, 58, 62), intArrayOf(7, 10, 2, 3))
        for (i in cm9.indices) {
            for (j in i + 1 until cm9.size) {
                val interval = abs(cm9[j] - cm9[i])
                assertTrue(
                    interval != 1 && interval != 13,
                    "Voice-leading produced harsh dissonance ($interval st) in ${cm9.contentToString()}"
                )
            }
        }

        // Verify full Markov graph has zero chromatic cross-relations (e.g., Ab vs A, D vs Db) on any direct edge
        assertTrue(
            CosmicAmbientSynth.verifyHarmonicGraphPureForTest(),
            "Markov chord graph contains discordant semitone/tritone or cross-chord chromatic clash"
        )

        // Walk 6 simulated minutes across multiple seeds: no active non-releasing notes may clash by 1 or 13 semitones
        for (seed in listOf(20260504L, 20261201L, 77419083L)) {
            val synth = CosmicAmbientSynth(seed)
            val steps = (360 * CosmicAmbientSynth.SAMPLE_RATE) / 256
            repeat(steps) {
                synth.advanceCompositionForTest(256)
                val voicing = synth.currentVoicingForTest()
                for (i in voicing.indices) {
                    for (j in i + 1 until voicing.size) {
                        val gap = abs(voicing[j] - voicing[i])
                        assertTrue(
                            gap != 1 && gap != 13,
                            "Seed $seed chord ${synth.currentChordIndex()} emitted semitone/m9 clash ($gap st) in ${voicing.contentToString()}"
                        )
                    }
                }
                val clash = synth.findActiveVoiceDissonanceForTest()
                assertEquals(
                    null,
                    clash,
                    "Seed $seed emitted discordant overlapping active voice at chord ${synth.currentChordIndex()}: $clash"
                )
            }
        }
    }

    private fun measurePeakHighPassTransient(
        synth: CosmicAmbientSynth,
        warmupFrames: Int,
        measureFrames: Int,
    ): Double {
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        val alpha = 1.0 / (1.0 + 2.0 * Math.PI * 2500.0 / CosmicAmbientSynth.SAMPLE_RATE)
        val prev = DoubleArray(4)
        val state = DoubleArray(4)
        var peak = 0.0
        var seen = 0
        var rem = warmupFrames + measureFrames
        while (rem > 0) {
            val n = minOf(chunk, rem)
            buf.clear()
            synth.renderPcm16(buf, n)
            buf.flip()
            for (i in 0 until n) {
                val mono = (buf.short.toDouble() + buf.short.toDouble()) * (0.5 / 32768.0)
                val y = abs(cascadeHighPass(mono, alpha, prev, state))
                if (seen >= warmupFrames && y > peak) peak = y
                seen++
            }
            rem -= n
        }
        return peak
    }

    private fun advanceSynth(synth: CosmicAmbientSynth, frames: Int) {
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        var skip = frames
        while (skip > 0) {
            val n = minOf(chunk, skip)
            buf.clear()
            synth.renderPcm16(buf, n)
            skip -= n
        }
    }

    private fun measureBandSideRatios(synth: CosmicAmbientSynth, totalFrames: Int): Pair<Double, Double> {
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        val lpAlpha = (2.0 * Math.PI * 120.0 / CosmicAmbientSynth.SAMPLE_RATE).let { it / (1.0 + it) }
        val hpAlpha = 1.0 / (1.0 + 2.0 * Math.PI * 600.0 / CosmicAmbientSynth.SAMPLE_RATE)

        val lpMid = DoubleArray(2)
        val lpSide = DoubleArray(2)
        val hpMidPrev = DoubleArray(2)
        val hpMid = DoubleArray(2)
        val hpSidePrev = DoubleArray(2)
        val hpSide = DoubleArray(2)

        var lowMidSq = 0.0
        var lowSideSq = 0.0
        var hiMidSq = 0.0
        var hiSideSq = 0.0
        var counted = 0
        var remaining = totalFrames

        while (remaining > 0) {
            val n = minOf(chunk, remaining)
            buf.clear()
            synth.renderPcm16(buf, n)
            buf.flip()
            for (i in 0 until n) {
                val l = buf.short.toDouble() / 32768.0
                val r = buf.short.toDouble() / 32768.0
                val mid = 0.5 * (l + r)
                val side = 0.5 * (l - r)

                lpMid[0] += lpAlpha * (mid - lpMid[0])
                lpMid[1] += lpAlpha * (lpMid[0] - lpMid[1])
                lpSide[0] += lpAlpha * (side - lpSide[0])
                lpSide[1] += lpAlpha * (lpSide[0] - lpSide[1])

                val hm = cascadeHighPass(mid, hpAlpha, hpMidPrev, hpMid)
                val hs = cascadeHighPass(side, hpAlpha, hpSidePrev, hpSide)

                if (counted >= CosmicAmbientSynth.SAMPLE_RATE) {
                    lowMidSq += lpMid[1] * lpMid[1]
                    lowSideSq += lpSide[1] * lpSide[1]
                    hiMidSq += hm * hm
                    hiSideSq += hs * hs
                }
                counted++
            }
            remaining -= n
        }
        return sqrt(lowSideSq / (lowMidSq + 1e-18)) to sqrt(hiSideSq / (hiMidSq + 1e-18))
    }

    private fun cascadeHighPass(input: Double, alpha: Double, prev: DoubleArray, state: DoubleArray): Double {
        var x = input
        for (stage in prev.indices) {
            val y = alpha * (state[stage] + x - prev[stage])
            prev[stage] = x
            state[stage] = y
            x = y
        }
        return x
    }

    private fun measureMaxSecondDiffWithDuckStep(synth: CosmicAmbientSynth, scanFrames: Int): Double {
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
        var prevL = 0.0
        var prevR = 0.0
        var prevDiffL = 0.0
        var prevDiffR = 0.0
        var maxSecondDiff = 0.0
        var idx = 0
        var rem = scanFrames
        while (rem > 0) {
            if (rem == scanFrames / 2) {
                synth.setSubmenuDuck(1.0)
            }
            val n = minOf(chunk, rem)
            buf.clear()
            synth.renderPcm16(buf, n)
            buf.flip()
            for (i in 0 until n) {
                val l = buf.short.toDouble() / 32768.0
                val r = buf.short.toDouble() / 32768.0
                val dL = l - prevL
                val dR = r - prevR
                if (idx >= 2) {
                    maxSecondDiff = maxOf(maxSecondDiff, abs(dL - prevDiffL), abs(dR - prevDiffR))
                }
                prevDiffL = dL
                prevDiffR = dR
                prevL = l
                prevR = r
                idx++
            }
            rem -= n
        }
        return maxSecondDiff
    }

    @Test
    fun `submenu ducking smoothly attenuates high-frequency energy via Cytomic SVF`() {
        // Measure over [2.2s..4.2s], right across the t=2.5s rolled Rhodes chord + bells after duckSmooth settles
        val warmupFrames = (CosmicAmbientSynth.SAMPLE_RATE * 2.2).toInt()
        val measureFrames = CosmicAmbientSynth.SAMPLE_RATE * 2
        val openSynth = CosmicAmbientSynth(99L)
        val duckedSynth = CosmicAmbientSynth(99L)
        duckedSynth.setSubmenuDuck(1.0)

        val openHf = highBandRms(openSynth, warmupFrames, measureFrames)
        val duckedHf = highBandRms(duckedSynth, warmupFrames, measureFrames)
        val ratio = duckedHf / (openHf + 1e-12)

        assertTrue(
            ratio < 0.65,
            "Expected submenu master SVF ducking to strongly attenuate >1 kHz band (ratio=$ratio, open=$openHf, ducked=$duckedHf)"
        )
    }

    @Test
    fun `CosmicAudioStream exposes 48kHz stereo16 format, reuses one direct ByteBuffer, and closes cleanly`() {
        val stream = CosmicAudioStream(CosmicAmbientSynth(1234L)) { 0f }
        val fmt = stream.format
        assertEquals(48_000f, fmt.sampleRate)
        assertEquals(16, fmt.sampleSizeInBits)
        assertEquals(2, fmt.channels)
        assertEquals(false, fmt.isBigEndian)

        val buf1 = stream.read(192_000)
        assertTrue(buf1.isDirect, "AudioStream must return a direct ByteBuffer for OpenAL")
        assertEquals(0, buf1.position())
        assertEquals(CosmicAudioStream.MAX_CHUNK_BYTES, buf1.limit())

        val buf2 = stream.read(192_000)
        assertSame(buf1, buf2, "CosmicAudioStream should reuse a single direct ByteBuffer with zero GC pressure")
        assertEquals(0, buf2.position())
        assertEquals(CosmicAudioStream.MAX_CHUNK_BYTES, buf2.limit())

        val small = stream.read(4096 * 4)
        assertSame(buf1, small)
        assertEquals(4096 * 4, small.limit())

        stream.close()
        val afterClose = stream.read(192_000)
        assertEquals(0, afterClose.remaining(), "Closed stream must return empty buffer")
    }

    @Test
    fun `synthesizing 10 seconds of 48kHz stereo audio stays well within real-time CPU budget`() {
        val synth = CosmicAmbientSynth(20260504L)
        val chunkFrames = 4096
        val buf = ByteBuffer.allocateDirect(chunkFrames * 4).order(ByteOrder.LITTLE_ENDIAN)

        // Short JIT warmup (~1s of audio)
        repeat(12) {
            buf.clear()
            synth.renderPcm16(buf, chunkFrames)
        }

        val targetFrames = CosmicAmbientSynth.SAMPLE_RATE * 10
        val chunks = targetFrames / chunkFrames
        val startNs = System.nanoTime()
        var checksum = 0
        repeat(chunks) {
            buf.clear()
            synth.renderPcm16(buf, chunkFrames)
            checksum = checksum xor buf.getShort(0).toInt()
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val cpuPercent = (elapsedMs / 10_000.0) * 100.0
        println("CosmicAmbientSynth 10s render: %.2f ms (%.2f%% of 1 core, checksum=%d)".format(elapsedMs, cpuPercent, checksum))
        assertTrue(
            elapsedMs < 350.0,
            "Real-time synth too slow: %.2f ms for 10s of audio (%.2f%% CPU)".format(elapsedMs, cpuPercent)
        )
    }

    private fun highBandRms(synth: CosmicAmbientSynth, warmupFrames: Int, measureFrames: Int): Double {
        val chunk = 4096
        val buf = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)

        // Discard initial ramp-in while duckSmooth converges
        var skip = warmupFrames
        while (skip > 0) {
            val n = minOf(chunk, skip)
            buf.clear()
            synth.renderPcm16(buf, n)
            skip -= n
        }

        // 4-pole cascaded 1 kHz high-pass (24 dB/oct) completely rejects 65-311 Hz fundamentals
        val alpha = 1.0 / (1.0 + 2.0 * Math.PI * 1000.0 / CosmicAmbientSynth.SAMPLE_RATE)
        val prevIn = DoubleArray(4)
        val hpOut = DoubleArray(4)
        var hpSq = 0.0
        var count = 0
        var remaining = measureFrames
        while (remaining > 0) {
            val n = minOf(chunk, remaining)
            buf.clear()
            synth.renderPcm16(buf, n)
            buf.flip()
            for (i in 0 until n) {
                var x = (buf.short.toDouble() + buf.short.toDouble()) * (0.5 / 32768.0)
                for (stage in 0 until 4) {
                    val y = alpha * (hpOut[stage] + x - prevIn[stage])
                    prevIn[stage] = x
                    hpOut[stage] = y
                    x = y
                }
                hpSq += x * x
                count++
            }
            remaining -= n
        }
        return sqrt(hpSq / count)
    }
}
