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
package net.ccbluex.liquidbounce.integration.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Real-time, zero-allocation stateful generative dark-cosmic ambient synthesizer (48 kHz Stereo).
 *
 * <ul>
 *   <li>3 harmonically pure Cosmic Harmonic Realms (12 consonant modal voicings across Deep Nebula,
 *       Starlight Drift, and Velvet Horizon) via a zero-cross-relation Markov chord graph with
 *       globally optimal dissonance-free 4-voice open voice-leading solver.</li>
 *   <li>Brian Eno asynchronous prime/irrational periods (13.7s harmony/sub, 19.9s pad A,
 *       27.1s pad B, 9.7s varied Rhodes/harp gestures, 17.9s velvet bowed-glass choir swell,
 *       6.7s sparse low-mid cosmic pulse, 2.9s Poisson celesta motif trigger).</li>
 *   <li>5 non-repeating Rhodes/harp gestures + lyrical 2-to-4 note celesta motifs.</li>
 *   <li>2-octave 1D Perlin macro density/energy drift (~0.004 Hz, ~4-minute wavelength).</li>
 *   <li>Fixed pre-allocated 32-voice polyphonic pool with continuous double phase accumulators
 *       and -80 dB voice-stealing threshold.</li>
 *   <li>Cytomic / Andrew Simper topology-preserving 2-pole zero-delay-feedback SVFs (pad + master ducking).</li>
 *   <li>4-stage input all-pass diffusers + 4-channel modulated Hadamard FDN reverb tank.</li>
 *   <li>Master bus -12 dBFS headroom, 30 Hz DC blocker, Padé tanh(1.2x) soft saturation, TPDF 16-bit dither.</li>
 * </ul>
 */
final class CosmicAmbientSynth {

    static final int SAMPLE_RATE = 48_000;
    private static final double INV_SR = 1.0 / SAMPLE_RATE;
    private static final double TWO_PI = Math.PI * 2.0;
    private static final double INV_TWO_PI = 1.0 / TWO_PI;
    private static final int SIN_TABLE_BITS = 12;
    private static final int SIN_TABLE_SIZE = 1 << SIN_TABLE_BITS;
    private static final int SIN_TABLE_MASK = SIN_TABLE_SIZE - 1;
    private static final double[] SIN_TABLE = buildSinTable();
    private static final int SUB_BLOCK = 256;
    private static final double MICRO_FADE_THRESHOLD = 5e-4; // -66 dB -> smooth 10 ms raised-cosine exit
    private static final double MICRO_FADE_INC = 1.0 / (0.010 * SAMPLE_RATE); // 10.0 ms (480 samples)
    private static final int MAX_VOICES = 32;
    private static final int MAX_PENDING_NOTES = 32;
    private static final double TANH_NORM = 1.0 / Math.tanh(1.2);
    private static final double DC_R = 1.0 - (TWO_PI * 30.0 * INV_SR);
    private static final double SIDE_HP_ALPHA = 1.0 / (1.0 + TWO_PI * 180.0 * INV_SR);
    private static final double PAD_DETUNE_PLUS = 1.00086684;  // +1.5 cents Left
    private static final double PAD_DETUNE_MINUS = 0.99913391; // -1.5 cents Right
    private static final double CHOIR_DETUNE_PLUS = 1.00069339;  // +1.2 cents Left
    private static final double CHOIR_DETUNE_MINUS = 0.99930709; // -1.2 cents Right
    private static final double LSB_16 = 1.0 / 32768.0;

    private static final int VOICE_OFF = 0;
    private static final int VOICE_ATTACK = 1;
    private static final int VOICE_DECAY = 2;
    private static final int VOICE_SUSTAIN = 3;
    private static final int VOICE_RELEASE = 4;
    private static final int VOICE_MICRO_FADE = 5;

    private static final int KIND_SUB = 0;
    private static final int KIND_PAD = 1;
    private static final int KIND_RHODES = 2;
    private static final int KIND_BELL = 3;
    private static final int KIND_CHOIR = 4;
    private static final int KIND_PULSE = 5;

    private static final int GESTURE_ASC_ROLL = 0;
    private static final int GESTURE_DESC_WATERFALL = 1;
    private static final int GESTURE_BROKEN_ARP = 2;
    private static final int GESTURE_NOCTURNE_DYAD = 3;
    private static final int GESTURE_OCTAVE_BLOOM = 4;

    // 12 consonant dark-cosmic modal voicings spanning 3 harmonically pure Realms:
    //   Realm 0 (0..4):  Deep Nebula    (C Aeolian nocturnal home: Cm9, AbMaj9, Fm9, Cm11, Fm11)
    //   Realm 1 (5..8):  Starlight      (Eb Major floating lift: EbMaj9, Gm11, Bb6/9, Ebadd9/G)
    //   Realm 2 (9..11): Velvet Horizon (C Dorian warmth: F6/9/A, Dm11, Fsus2)
    // Zero tritones, zero adjacent semitones/minor-9ths, and Ab-bearing chords never directly
    // connect to A-natural Dorian chords (all realm bridges pass through shared pivot chords).
    private static final int AEOLIAN_MASK =
        (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 8) | (1 << 10);
    private static final int DORIAN_MASK =
        (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 9) | (1 << 10);

    private static final int[] CHORD_REALM = {
        0, 0, 0, 0, 0,
        1, 1, 1, 1,
        2, 2, 2,
    };

    private static final int[] CHORD_SCALE_MASK = {
        AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK,
        AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK,
        DORIAN_MASK, DORIAN_MASK, DORIAN_MASK,
    };

    private static final int[] CHORD_BASS = {
        36, 32, 29, 36, 29, // Realm 0: Cm9, AbMaj9, Fm9, Cm11, Fm11
        39, 31, 34, 31,     // Realm 1: EbMaj9, Gm11, Bb6/9, Ebadd9/G
        33, 38, 29,         // Realm 2: F6/9/A, Dm11, Fsus2
    };

    private static final int[][] CHORD_PCS = {
        {3, 7, 10, 2},   // 0: Cm9 (Eb, G, Bb, D)
        {0, 3, 7, 10},   // 1: AbMaj9 (C, Eb, G, Bb)
        {8, 0, 3, 7},    // 2: Fm9 (Ab, C, Eb, G)
        {5, 7, 10, 2},   // 3: Cm11 quartal (F, G, Bb, D) — neutral pivot
        {8, 10, 0, 3},   // 4: Fm11 open (Ab, Bb, C, Eb)

        {7, 10, 2, 5},   // 5: EbMaj9 (G, Bb, D, F) — neutral pivot
        {2, 5, 10, 0},   // 6: Gm11 open (D, F, Bb, C) — neutral pivot
        {5, 7, 0, 2},    // 7: Bb6/9 (F, G, C, D) — neutral pivot
        {3, 5, 10, 2},   // 8: Ebadd9/G (Eb, F, Bb, D) — neutral pivot

        {5, 7, 0, 2},    // 9: F6/9/A Dorian halo (F, G, C, D over A)
        {5, 9, 0, 7},    // 10: Dm11 open Dorian (F, A, C, G)
        {7, 0, 2, 5},    // 11: Fsus2 horizon (G, C, D, F) — neutral pivot
    };

    // Transitions strictly forbid direct Ab (1, 2, 4) <-> A (9, 10) edges so reverb tails never clash
    private static final int[][] TRANS_TARGETS = {
        {1, 3, 5, 8, 11},      // 0: Cm9 -> Nebula / Starlight / Fsus2
        {2, 0, 4, 5, 8},       // 1: AbMaj9 (Ab) -> Aeolian & neutral pivots only
        {0, 4, 1, 3, 6},       // 2: Fm9 (Ab) -> Aeolian & neutral pivots only
        {0, 5, 7, 9, 11},      // 3: Cm11 (neutral) -> smooth doorway to Dorian Realm 2
        {0, 1, 2, 5, 7},       // 4: Fm11 (Ab) -> Aeolian & neutral pivots only

        {6, 7, 8, 0, 11},      // 5: EbMaj9 (neutral)
        {7, 5, 8, 9, 3},       // 6: Gm11 (neutral) -> smooth doorway to Dorian Realm 2
        {5, 8, 9, 10, 0},      // 7: Bb6/9 (neutral) -> smooth doorway to Dorian Realm 2
        {0, 5, 6, 1, 11},      // 8: Ebadd9/G (neutral)

        {10, 11, 7, 6, 3},     // 9: F6/9/A (A) -> Dorian & neutral pivots only
        {11, 9, 7, 6, 3},      // 10: Dm11 (A) -> Dorian & neutral pivots only
        {0, 5, 3, 9, 10},      // 11: Fsus2 (neutral) -> returns effortlessly anywhere
    };

    private static final double[][] TRANS_WEIGHTS = {
        {0.24, 0.22, 0.20, 0.18, 0.16},
        {0.26, 0.24, 0.18, 0.18, 0.14},
        {0.26, 0.22, 0.18, 0.18, 0.16},
        {0.22, 0.22, 0.18, 0.22, 0.16},
        {0.26, 0.22, 0.20, 0.18, 0.14},

        {0.24, 0.22, 0.20, 0.18, 0.16},
        {0.22, 0.22, 0.18, 0.22, 0.16},
        {0.22, 0.18, 0.24, 0.20, 0.16},
        {0.26, 0.22, 0.20, 0.16, 0.16},

        {0.28, 0.26, 0.18, 0.16, 0.12},
        {0.28, 0.24, 0.18, 0.16, 0.14},
        {0.26, 0.22, 0.18, 0.18, 0.16},
    };

    // Pure diatonic/modal bell register (C5..Eb6, zero harsh chromatic tones)
    private static final int[] BELL_POOL = {72, 74, 75, 77, 79, 80, 81, 82, 84, 86, 87};

    private static final int[] GESTURE_LOW_POOL = {
        GESTURE_NOCTURNE_DYAD, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM,
    };
    private static final int[] GESTURE_HIGH_POOL = {
        GESTURE_BROKEN_ARP, GESTURE_DESC_WATERFALL, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM,
    };
    private static final int[] GESTURE_ALL_POOL = {
        GESTURE_ASC_ROLL, GESTURE_DESC_WATERFALL, GESTURE_BROKEN_ARP,
        GESTURE_NOCTURNE_DYAD, GESTURE_OCTAVE_BLOOM,
    };

    // Fast XorShift64* PRNG state (composition + TPDF dither)
    private long rngState;
    private long ditherState;

    // 1D Perlin macro energy table
    private final double[] perlinGrads = new double[256];

    // Pre-allocated polyphonic voice pool
    private final Voice[] voices = new Voice[MAX_VOICES];

    // Pre-allocated staggered note roll/motif queue (zero allocation)
    private final boolean[] pendActive = new boolean[MAX_PENDING_NOTES];
    private final int[] pendSamplesLeft = new int[MAX_PENDING_NOTES];
    private final int[] pendKind = new int[MAX_PENDING_NOTES];
    private final int[] pendMidi = new int[MAX_PENDING_NOTES];
    private final double[] pendVel = new double[MAX_PENDING_NOTES];
    private final double[] pendPan = new double[MAX_PENDING_NOTES];

    // Pre-allocated scratch buffers (zero allocation)
    private final int[] currentVoicing = {51, 55, 58, 62};
    private final int[] voiceLeadScratch = new int[4];
    private final int[] voiceLeadCurScratch = new int[4];
    private final int[] voiceLeadCandScratch = new int[4];
    private final int[][] voiceLeadOptsScratch = new int[4][3];
    private final int[] voiceLeadCountsScratch = new int[4];
    private final int[] bellChoiceScratch = new int[BELL_POOL.length];
    private final int[] gestureChoiceScratch = new int[5];
    private double lastGestureOrPulseTime = -10.0;

    // Persistent DSP filters & reverb tank
    private final CytomicSvf padSvf = new CytomicSvf();
    private final CytomicSvf masterSvf = new CytomicSvf();
    private final CosmicFdnReverb reverb = new CosmicFdnReverb();

    // Compositional state & Brian Eno asynchronous timers
    private int chordIdx = 0;
    private int bassMidi = 36;
    private int lastGesture = -1;
    private double timeSeconds = 12.0; // Start on a warm rising Perlin slope
    private double subTimer = 0.0;
    private double padATimer = 0.0;
    private double padBTimer = 11.0;
    private double rhodesTimer = 7.1;  // First varied gesture lands ~2.6s in
    private double choirTimer = 11.5;  // First velvet bowed-glass choir ~6.4s in
    private double pulseTimer = 3.2;   // First sparse low-mid pulse ~3.5s in
    private double bellTimer = 1.4;

    // Live interactive submenu ducking & smooth realm brightness lag
    private volatile double submenuDuck = 0.0;
    private double duckSmooth = 0.0;
    private double realmFcSmooth = 1.0;

    // Prime-ratio pad SVF LFO phases (0.037 Hz, 0.061 Hz)
    private double lfo1 = 0.0;
    private double lfo2 = 1.3;

    // Master 30 Hz DC-blocking high-pass state
    private double dcXL = 0.0;
    private double dcYL = 0.0;
    private double dcXR = 0.0;
    private double dcYR = 0.0;

    // Master 2-pole 180 Hz elliptical bass-mono Side high-pass state
    private double sidePrev1 = 0.0;
    private double sideHp1 = 0.0;
    private double sidePrev2 = 0.0;
    private double sideHp2 = 0.0;

    private static double[] buildSinTable() {
        double[] table = new double[SIN_TABLE_SIZE + 1];
        for (int i = 0; i <= SIN_TABLE_SIZE; i++) {
            table[i] = Math.sin((TWO_PI * i) / SIN_TABLE_SIZE);
        }
        return table;
    }

    /**
     * Linearly-interpolated 4096-point sine lookup for non-negative phase in turns (0..1 = 0..2*pi).
     * Peak error < 3e-7 (-130 dB), ~34 dB below 16-bit PCM quantization floor.
     */
    private static double fastSinTurns(double turns) {
        double pos = turns * SIN_TABLE_SIZE;
        int idx = (int) pos;
        double frac = pos - idx;
        int i0 = idx & SIN_TABLE_MASK;
        return SIN_TABLE[i0] + frac * (SIN_TABLE[i0 + 1] - SIN_TABLE[i0]);
    }

    /**
     * Fast Padé [7/6] tanh approximant (error < 1e-10 across [-2, 2]).
     */
    private static double fastTanh(double x) {
        if (x > 3.5) {
            return 1.0;
        }
        if (x < -3.5) {
            return -1.0;
        }
        double x2 = x * x;
        double num = x * (135135.0 + x2 * (17325.0 + x2 * (378.0 + x2)));
        double den = 135135.0 + x2 * (62370.0 + x2 * (3150.0 + 28.0 * x2));
        return num / den;
    }

    CosmicAmbientSynth() {
        this(System.nanoTime() ^ 0x5DEECE66DL);
    }

    CosmicAmbientSynth(long seed) {
        this.rngState = seed == 0L ? 0x9E3779B97F4A7C15L : seed;
        this.ditherState = (seed ^ 0xD1B54A32D192ED03L) | 1L;

        // Initialize 1D Perlin lattice with alternating signs so 4-minute cycles breathe deeply
        long pState = (seed + 17L) == 0L ? 0xBF58476D1CE4E5B9L : (seed + 17L);
        for (int i = 0; i < perlinGrads.length; i++) {
            pState = mixXorShift64(pState);
            double u = (pState >>> 11) * 0x1.0p-53;
            double sign = (i & 1) == 0 ? 1.0 : -1.0;
            perlinGrads[i] = sign * (0.55 + u * 0.45);
        }

        for (int i = 0; i < MAX_VOICES; i++) {
            voices[i] = new Voice();
        }

        padSvf.snapParams(900.0, 0.707);
        masterSvf.snapParams(11_000.0, 0.707);

        // Trigger initial warm sub + Pad A + first varied gesture cleanly at startup
        triggerSub(bassMidi);
        triggerPadPair(currentVoicing[0], currentVoicing[1], 0.55);
        scheduleRhodesGesture(0.55);
    }

    void setSubmenuDuck(double duck) {
        this.submenuDuck = clamp(duck, 0.0, 1.0);
    }

    double macroEnergy() {
        return macroEnergyAt(this.timeSeconds);
    }

    double macroEnergyAt(double seconds) {
        double x = seconds * 0.004;
        double n = perlinRaw(x) * 2.2 + perlinRaw(x * 2.13 + 37.5) * 0.65;
        return clamp(0.52 + n, 0.0, 1.0);
    }

    int currentRealm() {
        return CHORD_REALM[chordIdx];
    }

    int currentChordIndex() {
        return chordIdx;
    }

    int lastGesture() {
        return lastGesture;
    }

    boolean hasActiveChoirVoice() {
        for (int i = 0; i < MAX_VOICES; i++) {
            if (voices[i].kind == KIND_CHOIR && voices[i].stage != VOICE_OFF) {
                return true;
            }
        }
        return false;
    }

    boolean hasActivePulseVoice() {
        for (int i = 0; i < MAX_VOICES; i++) {
            if (voices[i].kind == KIND_PULSE && voices[i].stage != VOICE_OFF) {
                return true;
            }
        }
        return false;
    }

    static int voicePoolSize() {
        return MAX_VOICES;
    }

    int voiceStageForTest(int slot) {
        return voices[slot].stage;
    }

    int voiceGenerationForTest(int slot) {
        return voices[slot].generation;
    }

    double voiceHzForTest(int slot) {
        return voices[slot].hz;
    }

    int[] currentVoicingForTest() {
        return Arrays.copyOf(currentVoicing, 4);
    }

    static boolean verifyHarmonicGraphPureForTest() {
        for (int c = 0; c < CHORD_PCS.length; c++) {
            int mask = chordToneMask(c);
            // Zero tritones within any chord
            for (int pcA = 0; pcA < 12; pcA++) {
                if ((mask & (1 << pcA)) == 0) {
                    continue;
                }
                int tritone = (pcA + 6) % 12;
                if ((mask & (1 << tritone)) != 0) {
                    return false;
                }
            }
            // Zero chromatic cross-relations (Ab vs A, D vs Db, Eb vs E, etc.) on any direct Markov edge
            boolean hasAb = (mask & (1 << 8)) != 0;
            boolean hasA = (mask & (1 << 9)) != 0;
            for (int nxt : TRANS_TARGETS[c]) {
                int nxtMask = chordToneMask(nxt);
                boolean nxtAb = (nxtMask & (1 << 8)) != 0;
                boolean nxtA = (nxtMask & (1 << 9)) != 0;
                if ((hasAb && nxtA) || (hasA && nxtAb)) {
                    return false;
                }
            }
        }
        return true;
    }

    String findActiveVoiceDissonanceForTest() {
        int scaleMask = CHORD_SCALE_MASK[chordIdx];
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice a = voices[i];
            if (!isSustainingStage(a.stage)) {
                continue;
            }
            int pcA = Math.floorMod(a.midi, 12);
            if ((scaleMask & (1 << pcA)) == 0) {
                return "voice " + i + " midi=" + a.midi + " outside active scale";
            }
            int bassGap = Math.abs(a.midi - bassMidi);
            if (bassGap == 1 || bassGap == 13) {
                return "voice " + i + " midi=" + a.midi + " clashes with bass=" + bassMidi;
            }
            for (int j = i + 1; j < MAX_VOICES; j++) {
                Voice b = voices[j];
                if (!isSustainingStage(b.stage)) {
                    continue;
                }
                int gap = Math.abs(a.midi - b.midi);
                if (gap == 1 || gap == 13) {
                    return "voices " + i + "(" + a.midi + ") & " + j + "(" + b.midi + ") gap=" + gap;
                }
            }
        }
        return null;
    }

    private static boolean isSustainingStage(int stage) {
        return stage == VOICE_ATTACK || stage == VOICE_DECAY || stage == VOICE_SUSTAIN;
    }

    private static int chordToneMask(int idx) {
        int[] pcs = CHORD_PCS[idx];
        return (1 << (CHORD_BASS[idx] % 12))
            | (1 << pcs[0])
            | (1 << pcs[1])
            | (1 << pcs[2])
            | (1 << pcs[3]);
    }

    void advanceCompositionForTest(int frames) {
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice v = voices[i];
            if (v.stage != VOICE_OFF) {
                v.holdSamples -= frames;
                if (v.holdSamples <= 0) {
                    v.stage = VOICE_OFF;
                    v.env = 0.0;
                }
            }
        }
        advanceComposition(frames);
    }

    /**
     * Fletcher-Munson ear-canal presence compensation above 600 Hz (~-2.5 dB at D6) so high
     * celesta/bell hits remain glassy and never ring hot in the 2.5-3.5 kHz resonance band.
     */
    static double earPresenceCompensation(double hz) {
        if (hz <= 600.0) {
            return 1.0;
        }
        return Math.pow(600.0 / hz, 0.42);
    }

    static int[] solveVoiceLeading(int[] currentMidis, int[] targetPcs) {
        int[] out = new int[4];
        solveVoiceLeadingInto(
            currentMidis,
            targetPcs,
            -1,
            out,
            new int[4],
            new int[4],
            new int[4][3],
            new int[4]
        );
        return out;
    }

    /**
     * Globally optimal, allocation-free 4-voice open voice-leading solver in [50..74].
     * Uses the L1 rearrangement theorem on sorted pitch sets across all valid octave choices
     * and enforces strict consonance (heavily rejecting unisons, minor 2nds, and minor 9ths).
     */
    private static void solveVoiceLeadingInto(
        int[] currentMidis,
        int[] targetPcs,
        int bassNote,
        int[] out,
        int[] cur,
        int[] cand,
        int[][] opts,
        int[] counts
    ) {
        System.arraycopy(currentMidis, 0, cur, 0, 4);
        sort4(cur);

        for (int v = 0; v < 4; v++) {
            int pc = targetPcs[v];
            int k = 0;
            for (int octave = 48; octave <= 72; octave += 12) {
                int note = octave + pc;
                if (note >= 50 && note <= 74) {
                    opts[v][k++] = note;
                }
            }
            if (k == 0) {
                opts[v][k++] = 60 + pc;
            }
            counts[v] = k;
        }

        double bestCost = 1e12;
        int b0 = cur[0];
        int b1 = cur[1];
        int b2 = cur[2];
        int b3 = cur[3];

        for (int i0 = 0; i0 < counts[0]; i0++) {
            for (int i1 = 0; i1 < counts[1]; i1++) {
                for (int i2 = 0; i2 < counts[2]; i2++) {
                    for (int i3 = 0; i3 < counts[3]; i3++) {
                        cand[0] = opts[0][i0];
                        cand[1] = opts[1][i1];
                        cand[2] = opts[2][i2];
                        cand[3] = opts[3][i3];
                        sort4(cand);

                        double cost = 0.0;
                        for (int k = 0; k < 4; k++) {
                            int d = Math.abs(cand[k] - cur[k]);
                            cost += d > 0 ? d : -0.35;
                            if (bassNote >= 0) {
                                int bg = Math.abs(cand[k] - bassNote);
                                if (bg == 1 || bg == 13) {
                                    cost += 60.0;
                                }
                            }
                        }

                        // Strict dissonance rejection: forbid unisons (0), minor 2nds (1), minor 9ths (13)
                        for (int a = 0; a < 4; a++) {
                            for (int b = a + 1; b < 4; b++) {
                                int gap = cand[b] - cand[a];
                                if (gap == 0) {
                                    cost += 30.0;
                                } else if (gap == 1 || gap == 13) {
                                    cost += 80.0;
                                } else if (gap == 2 && (b - a == 1)) {
                                    cost += 0.35; // Gently prefer airy 3rd/4th/5th spacing over tight M2s
                                }
                            }
                        }

                        int spread = cand[3] - cand[0];
                        if (spread > 19) {
                            cost += (spread - 19) * 0.45;
                        } else if (spread < 9) {
                            cost += (9 - spread) * 0.6;
                        }

                        if (cost < bestCost) {
                            bestCost = cost;
                            b0 = cand[0];
                            b1 = cand[1];
                            b2 = cand[2];
                            b3 = cand[3];
                        }
                    }
                }
            }
        }

        out[0] = b0;
        out[1] = b1;
        out[2] = b2;
        out[3] = b3;
    }

    private static void sort4(int[] a) {
        int t;
        if (a[0] > a[1]) { t = a[0]; a[0] = a[1]; a[1] = t; }
        if (a[2] > a[3]) { t = a[2]; a[2] = a[3]; a[3] = t; }
        if (a[0] > a[2]) { t = a[0]; a[0] = a[2]; a[2] = t; }
        if (a[1] > a[3]) { t = a[1]; a[1] = a[3]; a[3] = t; }
        if (a[1] > a[2]) { t = a[1]; a[1] = a[2]; a[2] = t; }
    }

    /**
     * Synthesizes {@code numFrames} stereo 16-bit little-endian signed PCM frames directly into {@code dst}
     * with persistent cross-chunk DSP state and zero heap allocation.
     */
    void renderPcm16(ByteBuffer dst, int numFrames) {
        if (dst.order() != ByteOrder.LITTLE_ENDIAN) {
            dst.order(ByteOrder.LITTLE_ENDIAN);
        }

        int pos = 0;
        while (pos < numFrames) {
            int n = Math.min(SUB_BLOCK, numFrames - pos);
            advanceComposition(n);

            for (int i = 0; i < n; i++) {
                double padL = 0.0;
                double padR = 0.0;
                double dryL = 0.0;
                double dryR = 0.0;
                double revL = 0.0;
                double revR = 0.0;

                for (int vi = 0; vi < MAX_VOICES; vi++) {
                    Voice v = voices[vi];
                    int stage = v.stage;
                    if (stage == VOICE_OFF) {
                        continue;
                    }

                    double inc = v.hz * INV_SR;
                    double ph = v.phase + inc;
                    if (ph >= 1.0) {
                        ph -= 1.0;
                    }
                    v.phase = ph;

                    if (stage == VOICE_ATTACK) {
                        v.attackProgress += v.attackInc;
                        if (v.attackProgress >= 1.0) {
                            v.attackProgress = 1.0;
                            v.env = 1.0;
                            v.stage = VOICE_DECAY;
                        } else {
                            // Raised-cosine S-curve attack (zero slope at both 0 and 1 -> zero corner click)
                            v.env = 0.5 * (1.0 - fastSinTurns(0.25 + 0.5 * v.attackProgress));
                        }
                    } else if (stage == VOICE_DECAY) {
                        if (v.sustainLevel > 0.0) {
                            v.env = v.sustainLevel + (v.env - v.sustainLevel) * v.decayMul;
                        } else {
                            v.env *= v.decayMul;
                        }
                        v.holdSamples--;
                        if (v.holdSamples <= 0) {
                            v.stage = VOICE_RELEASE;
                        }
                    } else if (stage == VOICE_SUSTAIN) {
                        v.holdSamples--;
                        if (v.holdSamples <= 0) {
                            v.stage = VOICE_RELEASE;
                        }
                    } else if (stage == VOICE_RELEASE) {
                        v.env *= v.releaseMul;
                        if (v.env < MICRO_FADE_THRESHOLD) {
                            v.stage = VOICE_MICRO_FADE;
                            v.fadeStartEnv = v.env;
                            v.fadeProgress = 0.0;
                        }
                    } else { // VOICE_MICRO_FADE (10 ms raised-cosine window to exact 0.0 -> zero tick)
                        v.fadeProgress += MICRO_FADE_INC;
                        if (v.fadeProgress >= 1.0) {
                            v.env = 0.0;
                            v.stage = VOICE_OFF;
                            continue;
                        }
                        v.env = v.fadeStartEnv * 0.5 * (1.0 + fastSinTurns(0.25 + 0.5 * v.fadeProgress));
                    }

                    int kind = v.kind;
                    if (kind == KIND_SUB) {
                        double s = (fastSinTurns(ph) + 0.11 * fastSinTurns(2.0 * ph + 0.0477464829275686))
                            * v.env * v.gain;
                        dryL += s * v.panL;
                        dryR += s * v.panR;
                    } else if (kind == KIND_PAD) {
                        // Solid fundamental + +/-1.5 cent stereo-detuned upper harmonics for wide cosmic soundstage
                        double ph2 = v.phase2 + inc * PAD_DETUNE_PLUS;
                        if (ph2 >= 1.0) {
                            ph2 -= 1.0;
                        }
                        v.phase2 = ph2;
                        double ph3 = v.phase3 + inc * PAD_DETUNE_MINUS;
                        if (ph3 >= 1.0) {
                            ph3 -= 1.0;
                        }
                        v.phase3 = ph3;
                        double wBase = 0.46 * fastSinTurns(ph);
                        double s2 = fastSinTurns(ph2);
                        double s3 = fastSinTurns(ph3);
                        double wL = wBase + 0.34 * s2 + 0.14 * s3 + 0.14 * fastSinTurns(2.0 * ph2 + 0.06366197723675814);
                        double wR = wBase + 0.34 * s3 + 0.14 * s2 + 0.14 * fastSinTurns(2.0 * ph3 + 0.1912);
                        if (v.shimmer > 0.01) {
                            double sh = v.shimmer * 0.14;
                            wL += sh * (fastSinTurns(2.0 * ph2) + 0.65 * fastSinTurns(3.0 * ph2));
                            wR += sh * (fastSinTurns(2.0 * ph3 + 0.13) + 0.65 * fastSinTurns(3.0 * ph3 + 0.21));
                        }
                        double amp = v.env * v.gain * 0.88;
                        padL += wL * amp * (0.42 + 0.78 * v.panL);
                        padR += wR * amp * (0.42 + 0.78 * v.panR);
                    } else if (kind == KIND_CHOIR) {
                        // Velvet symmetric stereo (+/-1.2c) bowed-glass cosmic choir routed through pad SVF
                        double ph2 = v.phase2 + inc * CHOIR_DETUNE_PLUS;
                        if (ph2 >= 1.0) {
                            ph2 -= 1.0;
                        }
                        v.phase2 = ph2;
                        double ph3 = v.phase3 + inc * CHOIR_DETUNE_MINUS;
                        if (ph3 >= 1.0) {
                            ph3 -= 1.0;
                        }
                        v.phase3 = ph3;
                        double wBase = 0.50 * fastSinTurns(ph)
                            + 0.16 * fastSinTurns(2.0 * ph + 0.039788735772973836)
                            + 0.05 * fastSinTurns(3.0 * ph);
                        double wL = wBase + 0.30 * fastSinTurns(ph2) + 0.12 * fastSinTurns(ph3);
                        double wR = wBase + 0.30 * fastSinTurns(ph3) + 0.12 * fastSinTurns(ph2);
                        double amp = v.env * v.gain;
                        padL += wL * amp * v.panL;
                        padR += wR * amp * v.panR;
                    } else if (kind == KIND_PULSE) {
                        // Sparse warm low-mid muted cello-marimba counter-pulse
                        v.fmEnv *= v.fmDecay;
                        double fm = 0.14 * v.fmEnv * fastSinTurns(2.0 * ph);
                        double w = fastSinTurns(1.0 + ph + fm * INV_TWO_PI) + 0.12 * fastSinTurns(2.0 * ph);
                        double s = w * v.env * v.gain;
                        double sl = s * v.panL;
                        double sr = s * v.panR;
                        dryL += sl * 0.65;
                        dryR += sr * 0.65;
                        revL += sl * 0.55;
                        revR += sr * 0.55;
                    } else if (kind == KIND_RHODES) {
                        v.fmEnv *= v.fmDecay;
                        double fm = 0.18 * v.shimmer * v.fmEnv * fastSinTurns(3.0005 * ph);
                        double w = fastSinTurns(1.0 + ph + fm * INV_TWO_PI)
                            + 0.13 * v.shimmer * v.fmEnv * fastSinTurns(2.0 * ph);
                        double s = w * v.env * v.gain;
                        double sl = s * v.panL;
                        double sr = s * v.panR;
                        dryL += sl * 0.62;
                        dryR += sr * 0.62;
                        revL += sl * 0.88;
                        revR += sr * 0.88;
                    } else { // KIND_BELL (pure glass celesta harmonic ratios, presence-compensated)
                        v.fmEnv *= v.fmDecay;
                        double fm = 0.16 * v.shimmer * v.fmEnv * fastSinTurns(2.0003 * ph);
                        double w = fastSinTurns(1.0 + ph + fm * INV_TWO_PI)
                            + 0.15 * v.shimmer * v.fmEnv * fastSinTurns(2.0 * ph);
                        double s = w * v.env * v.gain;
                        double sl = s * v.panL;
                        double sr = s * v.panR;
                        dryL += sl * 0.45;
                        dryR += sr * 0.45;
                        revL += sl * 1.15;
                        revR += sr * 1.15;
                    }
                }

                // Topology-preserving Cytomic 2-pole SVF on pad + velvet choir bus (per-sample smooth)
                padSvf.process(padL, padR);
                double fPadL = padSvf.outL;
                double fPadR = padSvf.outR;

                revL += fPadL * 0.62;
                revR += fPadR * 0.62;
                reverb.process(revL, revR);

                // Sum with generous headroom -> master SVF (per-sample smooth submenu cozy ducking)
                double wetMix = 0.56 - 0.12 * duckSmooth;
                double sumL = dryL + fPadL * 0.82 + reverb.wetL * wetMix;
                double sumR = dryR + fPadR * 0.82 + reverb.wetR * wetMix;
                masterSvf.process(sumL, sumR);
                sumL = masterSvf.outL;
                sumR = masterSvf.outR;

                // 30 Hz DC-blocking high-pass filter
                double dcL = sumL - dcXL + DC_R * dcYL;
                dcXL = sumL;
                dcYL = dcL;
                double dcR = sumR - dcXR + DC_R * dcYR;
                dcXR = sumR;
                dcYR = dcR;

                // Elliptical 180 Hz bass-mono crossover: <180 Hz dead mono, upper shimmer & reverb bloom wide
                double mid = 0.5 * (dcL + dcR);
                double side = 0.5 * (dcL - dcR);
                double hp1 = SIDE_HP_ALPHA * (sideHp1 + side - sidePrev1);
                sidePrev1 = side;
                sideHp1 = hp1;
                double hp2 = SIDE_HP_ALPHA * (sideHp2 + hp1 - sidePrev2);
                sidePrev2 = hp1;
                sideHp2 = hp2;
                double sideOut = hp2 * 1.18;
                double wideL = mid + sideOut;
                double wideR = mid - sideOut;

                // Soft saturation + 16-bit TPDF dither (four 16-bit uniforms from one 64-bit XorShift*)
                double outL = fastTanh(wideL * 1.2) * TANH_NORM;
                double outR = fastTanh(wideR * 1.2) * TANH_NORM;

                long r = nextDitherBits();
                double ditherL = (((r & 0xFFFFL) - ((r >>> 16) & 0xFFFFL)) * (1.0 / 65536.0)) * LSB_16;
                double ditherR = ((((r >>> 32) & 0xFFFFL) - (r >>> 48)) * (1.0 / 65536.0)) * LSB_16;

                double scaledL = (outL + ditherL) * 32767.0;
                double scaledR = (outR + ditherR) * 32767.0;
                int pcmL = (int) (scaledL >= 0.0 ? scaledL + 0.5 : scaledL - 0.5);
                int pcmR = (int) (scaledR >= 0.0 ? scaledR + 0.5 : scaledR - 0.5);
                if (pcmL < -32768) {
                    pcmL = -32768;
                } else if (pcmL > 32767) {
                    pcmL = 32767;
                }
                if (pcmR < -32768) {
                    pcmR = -32768;
                } else if (pcmR > 32767) {
                    pcmR = 32767;
                }

                dst.putShort((short) pcmL);
                dst.putShort((short) pcmR);
            }

            pos += n;
        }
    }

    private void advanceComposition(int frames) {
        double dt = frames * INV_SR;
        timeSeconds += dt;
        double energy = macroEnergy();

        // Drain pre-allocated staggered gesture/motif queue
        for (int i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!pendActive[i]) {
                continue;
            }
            pendSamplesLeft[i] -= frames;
            if (pendSamplesLeft[i] <= 0) {
                pendActive[i] = false;
                triggerNote(pendKind[i], pendMidi[i], pendVel[i], pendPan[i]);
            }
        }

        // Brian Eno asynchronous prime/irrational periods
        subTimer += dt;
        if (subTimer >= 13.7) {
            subTimer -= 13.7;
            stepMarkovChord();
            triggerSub(bassMidi);
        }

        padATimer += dt;
        if (padATimer >= 19.9) {
            padATimer -= 19.9;
            triggerPadPair(currentVoicing[0], currentVoicing[1], energy);
        }

        padBTimer += dt;
        if (padBTimer >= 27.1) {
            padBTimer -= 27.1;
            if (energy >= 0.28) {
                triggerPadPair(currentVoicing[2], currentVoicing[3], energy);
            }
        }

        rhodesTimer += dt;
        if (rhodesTimer >= 9.7) {
            rhodesTimer -= 9.7;
            if (energy >= 0.22 && (timeSeconds - lastGestureOrPulseTime) >= 1.8) {
                lastGestureOrPulseTime = timeSeconds;
                scheduleRhodesGesture(energy);
            }
        }

        choirTimer += dt;
        if (choirTimer >= 17.9) {
            choirTimer -= 17.9;
            if (energy >= 0.34 && nextRngUnit() < (0.55 + 0.35 * energy)) {
                triggerChoirSwell(energy);
            }
        }

        pulseTimer += dt;
        if (pulseTimer >= 6.7) {
            pulseTimer -= 6.7;
            if (energy >= 0.42
                && (timeSeconds - lastGestureOrPulseTime) >= 1.8
                && nextRngUnit() < (0.35 + 0.40 * energy)) {
                lastGestureOrPulseTime = timeSeconds;
                scheduleCosmicPulse(energy);
            }
        }

        bellTimer += dt;
        if (bellTimer >= 2.9) {
            bellTimer -= 2.9;
            if (energy >= 0.30) {
                double prob = Math.min(0.65, 0.16 + ((energy - 0.30) / 0.40) * 0.49);
                if (nextRngUnit() < prob) {
                    scheduleBellMotif(energy);
                }
            }
        }

        // Smooth submenu ducking, realm brightness lag & per-sample ramped Cytomic SVF cutoffs
        duckSmooth += (submenuDuck - duckSmooth) * Math.min(1.0, dt * 3.5);
        lfo1 = (lfo1 + TWO_PI * 0.037 * dt) % TWO_PI;
        lfo2 = (lfo2 + TWO_PI * 0.061 * dt) % TWO_PI;

        int realm = CHORD_REALM[chordIdx];
        double realmTarget = realm == 1 ? 1.18 : (realm == 2 ? 0.86 : 1.0);
        realmFcSmooth += (realmTarget - realmFcSmooth) * Math.min(1.0, dt * 0.72);
        double baseFc = (450.0 + (2200.0 - 450.0) * Math.pow(energy, 1.15)) * realmFcSmooth;
        double lfoMod = 1.0 + 0.16 * Math.sin(lfo1) + 0.10 * Math.sin(lfo2);
        double duckScale = 1.0 - 0.42 * duckSmooth;
        padSvf.rampParams(baseFc * lfoMod * duckScale, 0.707, frames);

        double masterFc = 11_000.0 * Math.pow(380.0 / 11_000.0, duckSmooth);
        masterSvf.rampParams(masterFc, 0.707, frames);
    }

    private void stepMarkovChord() {
        int[] targets = TRANS_TARGETS[chordIdx];
        double[] weights = TRANS_WEIGHTS[chordIdx];
        double r = nextRngUnit();
        double acc = 0.0;
        int next = targets[targets.length - 1];
        for (int i = 0; i < targets.length; i++) {
            acc += weights[i];
            if (r <= acc) {
                next = targets[i];
                break;
            }
        }
        chordIdx = next;
        bassMidi = CHORD_BASS[next];
        solveVoiceLeadingInto(
            currentVoicing,
            CHORD_PCS[next],
            bassMidi,
            voiceLeadScratch,
            voiceLeadCurScratch,
            voiceLeadCandScratch,
            voiceLeadOptsScratch,
            voiceLeadCountsScratch
        );
        System.arraycopy(voiceLeadScratch, 0, currentVoicing, 0, 4);

        // Gracefully release non-chord-tone / clashing sustaining voices while common tones glide smoothly
        int nextChordMask = chordToneMask(next);
        int nextScaleMask = CHORD_SCALE_MASK[next];
        int remainingPads = 0;
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice v = voices[i];
            if (!isSustainingStage(v.stage) || v.kind == KIND_SUB) {
                continue;
            }
            int pc = Math.floorMod(v.midi, 12);
            boolean outsideChord = (nextChordMask & (1 << pc)) == 0;
            boolean outsideScale = (nextScaleMask & (1 << pc)) == 0;
            if (outsideScale || outsideChord || clashesWithTargetChord(v.midi)) {
                v.stage = VOICE_RELEASE;
            } else if (v.kind == KIND_PAD) {
                remainingPads++;
            }
        }

        // Keep the warm cosmic pad bed continuous when chord pivots release moving tones
        double energy = macroEnergy();
        int minPads = energy < 0.32 ? 1 : 2;
        if (remainingPads < minPads) {
            int realm = CHORD_REALM[next];
            double shimmerBias = realm == 1 ? 0.14 : (realm == 2 ? -0.06 : 0.0);
            double shimmer = clamp((energy - 0.50) / 0.45 + shimmerBias, 0.0, 1.0);
            triggerSinglePad(currentVoicing[1], -0.38 + nextRngRange(-0.14, 0.14), shimmer);
            if (remainingPads == 0 && minPads >= 2) {
                triggerSinglePad(currentVoicing[2], 0.38 + nextRngRange(-0.14, 0.14), shimmer);
            }
        }

        // Cancel stale pending notes that would clash with the new harmony
        for (int i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!pendActive[i]) {
                continue;
            }
            int pc = Math.floorMod(pendMidi[i], 12);
            if ((nextChordMask & (1 << pc)) == 0 || clashesWithTargetChord(pendMidi[i])) {
                pendActive[i] = false;
            }
        }
    }

    private boolean clashesWithTargetChord(int midi) {
        int bg = Math.abs(midi - bassMidi);
        if (bg == 1 || bg == 13) {
            return true;
        }
        for (int i = 0; i < 4; i++) {
            int g = Math.abs(midi - currentVoicing[i]);
            if (g == 1 || g == 13) {
                return true;
            }
        }
        return false;
    }

    private boolean isConsonantWithActive(int midi) {
        int pc = Math.floorMod(midi, 12);
        if ((CHORD_SCALE_MASK[chordIdx] & (1 << pc)) == 0) {
            return false;
        }
        if (clashesWithTargetChord(midi)) {
            return false;
        }
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice v = voices[i];
            if (!isSustainingStage(v.stage)) {
                continue;
            }
            int g = Math.abs(midi - v.midi);
            if (g == 1 || g == 13) {
                return false;
            }
        }
        return true;
    }

    private Voice allocVoice() {
        for (int i = 0; i < MAX_VOICES; i++) {
            if (voices[i].stage == VOICE_OFF) {
                voices[i].generation++;
                return voices[i];
            }
        }
        // Never hard-steal a non-zero waveform: nudge the quietest releasing voice into 10 ms cosine micro-fade
        Voice best = null;
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice v = voices[i];
            if (v.stage == VOICE_RELEASE && v.env < MICRO_FADE_THRESHOLD) {
                if (best == null || v.env < best.env) {
                    best = v;
                }
            }
        }
        if (best != null) {
            best.stage = VOICE_MICRO_FADE;
            best.fadeStartEnv = best.env;
            best.fadeProgress = 0.0;
        }
        return null;
    }

    private void triggerSub(int midi) {
        // Crossfade smoothly: release existing sub at its original fixed pitch, spawn new sub on a free voice
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice v = voices[i];
            if (v.kind == KIND_SUB
                && v.stage != VOICE_OFF
                && v.stage != VOICE_RELEASE
                && v.stage != VOICE_MICRO_FADE) {
                v.stage = VOICE_RELEASE;
            }
        }
        Voice v = allocVoice();
        if (v == null) {
            return;
        }
        double hz = midiToHz(midi);
        v.kind = KIND_SUB;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = hz;
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 1.0;
        v.attackInc = 1.0 / (2.6 * SAMPLE_RATE);
        v.decayMul = 1.0;
        v.releaseMul = Math.exp(-1.0 / (2.6 * SAMPLE_RATE));
        v.holdSamples = (int) (13.9 * SAMPLE_RATE);
        v.gain = 0.185;
        v.panL = 0.707;
        v.panR = 0.707;
        v.shimmer = 0.0;
    }

    private void triggerPadPair(int midi0, int midi1, double energy) {
        int realm = CHORD_REALM[chordIdx];
        double shimmerBias = realm == 1 ? 0.15 : (realm == 2 ? -0.08 : 0.0);
        double shimmer = clamp((energy - 0.50) / 0.45 + shimmerBias, 0.0, 1.0);
        triggerSinglePad(midi0, -0.48 + nextRngRange(-0.14, 0.14), shimmer);
        triggerSinglePad(midi1, 0.48 + nextRngRange(-0.14, 0.14), shimmer);
    }

    private void triggerSinglePad(int midi, double pan, double shimmer) {
        if (!isConsonantWithActive(midi)) {
            return;
        }
        Voice v = allocVoice();
        if (v == null) {
            return;
        }
        double hz = midiToHz(midi);
        v.kind = KIND_PAD;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = hz;
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 0.82;
        v.attackInc = 1.0 / (3.2 * SAMPLE_RATE);
        v.decayMul = Math.exp(-1.0 / (4.0 * SAMPLE_RATE));
        v.releaseMul = Math.exp(-1.0 / (3.4 * SAMPLE_RATE));
        v.holdSamples = (int) (12.5 * SAMPLE_RATE);
        v.gain = 0.125;
        setPan(v, pan);
        v.shimmer = shimmer;
    }

    private void triggerChoirSwell(double energy) {
        int startMidi = clampToVelvetChoirRegister(currentVoicing[nextRngUnit() < 0.5 ? 2 : 3]);
        int endMidi = clampToVelvetChoirRegister(currentVoicing[(int) (nextRngUnit() * 3)]);
        int diff = Math.abs(endMidi - startMidi);
        if (diff > 5 || diff == 1) {
            endMidi = startMidi;
        }
        double pan = nextRngRange(-0.55, 0.55);
        double gain = 0.066 * (0.75 + 0.35 * energy);
        spawnSingleChoirVoice(startMidi, gain, pan, energy);

        // Overlapping harmonic crossfade on a separate free voice instead of mid-note pitch bending
        if (endMidi != startMidi && isConsonantWithActive(endMidi)) {
            enqueuePendingNote((int) (3.4 * SAMPLE_RATE), KIND_CHOIR, endMidi, gain * 0.90, clamp(-pan * 0.75, -0.65, 0.65));
        }
    }

    private void spawnSingleChoirVoice(int midi, double gain, double pan, double energy) {
        if (!isConsonantWithActive(midi)) {
            return;
        }
        Voice v = allocVoice();
        if (v == null) {
            return;
        }
        double hz = midiToHz(midi);
        v.kind = KIND_CHOIR;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = hz;
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 0.76;
        v.attackInc = 1.0 / (3.1 * SAMPLE_RATE);
        v.decayMul = Math.exp(-1.0 / (3.6 * SAMPLE_RATE));
        v.releaseMul = Math.exp(-1.0 / (3.6 * SAMPLE_RATE));
        v.holdSamples = (int) (6.2 * SAMPLE_RATE);
        v.gain = gain;
        setPan(v, pan);
        v.shimmer = 0.4 + 0.6 * energy;
    }

    private static int clampToVelvetChoirRegister(int midi) {
        int m = midi;
        while (m < 62) {
            m += 12;
        }
        while (m > 74) {
            m -= 12;
        }
        return m;
    }

    private void scheduleCosmicPulse(double energy) {
        // Strictly use chord tones of the active harmony (safe on every slash/inversion chord)
        int root = bassMidi + 12;
        int midTone = currentVoicing[0];
        int upperTone = currentVoicing[2];
        double panDir = nextRngUnit() < 0.5 ? -1.0 : 1.0;
        double baseVel = 0.092 * (0.70 + 0.35 * energy) * nextRngRange(0.94, 1.06);

        enqueuePendingNote((int) (0.04 * SAMPLE_RATE), KIND_PULSE, root, baseVel, 0.24 * panDir);
        enqueuePendingNote((int) (0.44 * SAMPLE_RATE), KIND_PULSE, midTone, baseVel * 0.78, -0.28 * panDir);
        if (energy > 0.58) {
            enqueuePendingNote((int) (0.88 * SAMPLE_RATE), KIND_PULSE, upperTone, baseVel * 0.66, 0.36 * panDir);
        }
    }

    private void triggerNote(int kind, int midi, double vel, double pan) {
        if (kind == KIND_CHOIR) {
            spawnSingleChoirVoice(midi, vel, pan, macroEnergy());
            return;
        }
        if (!isConsonantWithActive(midi)) {
            return;
        }
        Voice v = allocVoice();
        if (v == null) {
            return;
        }
        double hz = midiToHz(midi);
        double presenceComp = earPresenceCompensation(hz);
        v.kind = kind;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = hz;
        v.env = 0.0;
        v.attackProgress = 0.0;
        setPan(v, pan);
        v.gain = (kind == KIND_BELL || kind == KIND_RHODES) ? vel * presenceComp : vel;
        if (kind == KIND_RHODES) {
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.030 * SAMPLE_RATE);
            v.decayMul = Math.exp(-1.0 / (2.5 * SAMPLE_RATE));
            v.releaseMul = Math.exp(-1.0 / (1.9 * SAMPLE_RATE));
            v.holdSamples = (int) (3.8 * SAMPLE_RATE);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.24 * SAMPLE_RATE));
            v.shimmer = presenceComp;
        } else if (kind == KIND_PULSE) {
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.024 * SAMPLE_RATE);
            v.decayMul = Math.exp(-1.0 / (0.68 * SAMPLE_RATE));
            v.releaseMul = Math.exp(-1.0 / (0.58 * SAMPLE_RATE));
            v.holdSamples = (int) (1.1 * SAMPLE_RATE);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.09 * SAMPLE_RATE));
            v.shimmer = presenceComp;
        } else { // KIND_BELL
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.032 * SAMPLE_RATE);
            v.decayMul = Math.exp(-1.0 / (1.60 * SAMPLE_RATE));
            v.releaseMul = Math.exp(-1.0 / (1.50 * SAMPLE_RATE));
            v.holdSamples = (int) (2.8 * SAMPLE_RATE);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.19 * SAMPLE_RATE));
            // Quadratic upper-register overtone roll-off: highest celesta notes ring as pure silk glass
            v.shimmer = presenceComp * presenceComp;
        }
    }

    private void scheduleRhodesGesture(double energy) {
        int[] pool = energy < 0.35
            ? GESTURE_LOW_POOL
            : (energy > 0.65 ? GESTURE_HIGH_POOL : GESTURE_ALL_POOL);

        int count = 0;
        for (int g : pool) {
            if (g != lastGesture) {
                gestureChoiceScratch[count++] = g;
            }
        }
        int gesture = count > 0
            ? gestureChoiceScratch[(int) (nextRngUnit() * count)]
            : pool[(int) (nextRngUnit() * pool.length)];
        lastGesture = gesture;

        int v0 = currentVoicing[0];
        int v1 = currentVoicing[1];
        int v2 = currentVoicing[2];
        int v3 = currentVoicing[3];
        double panBase = nextRngRange(-0.28, 0.28);
        double baseVel = 0.136 * (0.84 + 0.18 * energy) * nextRngRange(0.94, 1.06);

        if (gesture == GESTURE_ASC_ROLL) {
            enqueuePendingNote((int) (0.05 * SAMPLE_RATE), KIND_RHODES, v0, baseVel, clamp(panBase - 0.27, -0.75, 0.75));
            enqueuePendingNote((int) (0.145 * SAMPLE_RATE), KIND_RHODES, v1, baseVel * 0.95, clamp(panBase - 0.09, -0.75, 0.75));
            if (energy >= 0.42) {
                enqueuePendingNote((int) (0.24 * SAMPLE_RATE), KIND_RHODES, v2, baseVel * 0.90, clamp(panBase + 0.09, -0.75, 0.75));
                enqueuePendingNote((int) (0.335 * SAMPLE_RATE), KIND_RHODES, v3, baseVel * 0.85, clamp(panBase + 0.27, -0.75, 0.75));
            } else {
                enqueuePendingNote((int) (0.24 * SAMPLE_RATE), KIND_RHODES, v3, baseVel * 0.90, clamp(panBase + 0.09, -0.75, 0.75));
            }
            if (energy > 0.72) {
                enqueuePendingNote((int) (0.43 * SAMPLE_RATE), KIND_RHODES, v1 + 12, baseVel * 0.80, clamp(panBase + 0.45, -0.75, 0.75));
            }
        } else if (gesture == GESTURE_DESC_WATERFALL) {
            enqueuePendingNote((int) (0.05 * SAMPLE_RATE), KIND_RHODES, v3 + 12, baseVel * 0.92, clamp(0.42 + panBase * 0.4, -0.75, 0.75));
            enqueuePendingNote((int) (0.185 * SAMPLE_RATE), KIND_RHODES, v2, baseVel * 0.86, clamp(0.14 + panBase * 0.4, -0.75, 0.75));
            enqueuePendingNote((int) (0.32 * SAMPLE_RATE), KIND_RHODES, v1, baseVel * 0.80, clamp(-0.14 + panBase * 0.4, -0.75, 0.75));
            enqueuePendingNote((int) (0.455 * SAMPLE_RATE), KIND_RHODES, v0, baseVel * 0.74, clamp(-0.42 + panBase * 0.4, -0.75, 0.75));
        } else if (gesture == GESTURE_BROKEN_ARP) {
            double t = 0.05;
            enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v0, baseVel * 0.86, -0.52);
            t += 0.24;
            enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v2, baseVel * 0.86, -0.28);
            t += 0.30;
            enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v1, baseVel * 0.86, -0.04);
            t += 0.24;
            enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v3, baseVel * 0.86, 0.20);
            t += 0.30;
            enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v2 + 12, baseVel * 0.68, 0.44);
            if (energy > 0.68) {
                t += 0.24;
                enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_RHODES, v3 + 12, baseVel * 0.68, 0.68);
            }
        } else if (gesture == GESTURE_NOCTURNE_DYAD) {
            enqueuePendingNote((int) (0.05 * SAMPLE_RATE), KIND_RHODES, v0, baseVel * 0.95, -0.32);
            enqueuePendingNote((int) (0.14 * SAMPLE_RATE), KIND_RHODES, v2, baseVel * 0.88, -0.14);
            enqueuePendingNote((int) (1.48 * SAMPLE_RATE), KIND_RHODES, v1 + 12, baseVel * 0.72, 0.34);
            enqueuePendingNote((int) (1.76 * SAMPLE_RATE), KIND_RHODES, v3 + 12, baseVel * 0.62, 0.52);
        } else { // GESTURE_OCTAVE_BLOOM
            enqueuePendingNote((int) (0.05 * SAMPLE_RATE), KIND_RHODES, v0, baseVel * 0.92, -0.55);
            enqueuePendingNote((int) (0.28 * SAMPLE_RATE), KIND_RHODES, v3, baseVel * 0.86, 0.55);
            enqueuePendingNote((int) (0.62 * SAMPLE_RATE), KIND_RHODES, v1 + 12, baseVel * 0.70, -0.22);
            enqueuePendingNote((int) (0.98 * SAMPLE_RATE), KIND_RHODES, v2 + 12, baseVel * 0.64, 0.26);
        }
    }

    private void scheduleBellMotif(double energy) {
        int chordMask = chordToneMask(chordIdx);
        int count = 0;
        for (int m : BELL_POOL) {
            int pc = m % 12;
            if ((chordMask & (1 << pc)) != 0 && isConsonantWithActive(m)) {
                bellChoiceScratch[count++] = m;
            }
        }
        if (count == 0) {
            return;
        }

        if (count >= 3 && nextRngUnit() < (0.38 + 0.25 * energy)) {
            int motifLen = (energy > 0.65 && nextRngUnit() < 0.45)
                ? 4
                : (nextRngUnit() < 0.60 ? 3 : 2);
            int idx = (int) (nextRngUnit() * count);
            int direction = idx >= (count / 2) ? -1 : 1;
            double t = 0.0;
            double panStart = nextRngRange(-0.62, 0.62);
            double panStep = panStart > 0.0 ? -0.22 : 0.22;
            double baseVel = 0.078 * (0.76 + 0.32 * energy) * nextRngRange(0.94, 1.06);
            double velScale = 1.0;
            int prevMidi = -100;

            for (int i = 0; i < motifLen; i++) {
                int clampedIdx = Math.max(0, Math.min(count - 1, idx));
                int midi = bellChoiceScratch[clampedIdx];
                // Never step a lyrical bell motif by a harsh 1-semitone half-step
                if (Math.abs(midi - prevMidi) == 1) {
                    int alt = clampedIdx + direction;
                    if (alt >= 0 && alt < count && Math.abs(bellChoiceScratch[alt] - prevMidi) > 1) {
                        midi = bellChoiceScratch[alt];
                    } else {
                        break;
                    }
                }
                prevMidi = midi;
                double vel = baseVel * velScale;
                double pan = clamp(panStart + i * panStep, -0.78, 0.78);
                if (i == 0) {
                    triggerNote(KIND_BELL, midi, vel, pan);
                } else {
                    enqueuePendingNote((int) (t * SAMPLE_RATE), KIND_BELL, midi, vel, pan);
                }
                t += nextRngRange(0.30, 0.48);
                idx += direction * (i == 1 ? 2 : 1);
                velScale *= 0.76;
            }
        } else {
            int midi = bellChoiceScratch[(int) (nextRngUnit() * count)];
            double vel = 0.078 * (0.75 + 0.35 * energy) * nextRngRange(0.94, 1.06);
            double pan = nextRngRange(-0.72, 0.72);
            triggerNote(KIND_BELL, midi, vel, pan);
        }
    }

    private void enqueuePendingNote(int delaySamples, int kind, int midi, double vel, double pan) {
        for (int i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!pendActive[i]) {
                pendActive[i] = true;
                pendSamplesLeft[i] = delaySamples;
                pendKind[i] = kind;
                pendMidi[i] = midi;
                pendVel[i] = vel;
                pendPan[i] = pan;
                return;
            }
        }
    }

    private double perlinRaw(double x) {
        int i0 = (int) Math.floor(x);
        double f = x - i0;
        double g0 = perlinGrads[i0 & 255];
        double g1 = perlinGrads[(i0 + 1) & 255];
        double u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
        return g0 * f * (1.0 - u) + g1 * (f - 1.0) * u;
    }

    private double nextRngUnit() {
        rngState = mixXorShift64(rngState);
        return (rngState >>> 11) * 0x1.0p-53;
    }

    private double nextRngRange(double min, double max) {
        return min + (max - min) * nextRngUnit();
    }

    private long nextDitherBits() {
        long x = ditherState;
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        ditherState = x;
        return x * 0x2545F4914F6CDD1DL;
    }

    private static long mixXorShift64(long x) {
        x ^= x >>> 12;
        x ^= x << 25;
        x ^= x >>> 27;
        return x * 0x2545F4914F6CDD1DL;
    }

    private static void setPan(Voice v, double pan) {
        double angle = (clamp(pan, -1.0, 1.0) + 1.0) * (Math.PI * 0.25);
        v.panL = Math.cos(angle);
        v.panR = Math.sin(angle);
    }

    private static double midiToHz(int midi) {
        return 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0);
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static final class Voice {
        int kind = KIND_PAD;
        int stage = VOICE_OFF;
        int midi = 60;
        int generation = 0;
        double phase = 0.0;
        double phase2 = 0.0;
        double phase3 = 0.0;
        double hz = 220.0;
        double env = 0.0;
        double attackProgress = 0.0;
        double sustainLevel = 0.7;
        double attackInc = 0.0001;
        double decayMul = 0.9999;
        double releaseMul = 0.9999;
        int holdSamples = 0;
        double gain = 0.1;
        double panL = 0.707;
        double panR = 0.707;
        double fmEnv = 0.0;
        double fmDecay = 0.9998;
        double shimmer = 0.0;
        double fadeStartEnv = 0.0;
        double fadeProgress = 0.0;
    }

    /**
     * Andrew Simper / Cytomic topology-preserving 2-pole zero-delay-feedback SVF (stereo)
     * with per-sample coefficient ramping & exponential cutoff smoothing (zero step clicks).
     */
    private static final class CytomicSvf {
        private double ic1L;
        private double ic2L;
        private double ic1R;
        private double ic2R;
        private double curFc = 1000.0;
        private double a1;
        private double a2;
        private double a3;
        private double da1;
        private double da2;
        private double da3;
        double outL;
        double outR;

        void snapParams(double cutoffHz, double q) {
            curFc = clamp(cutoffHz, 80.0, 12_000.0);
            double g = Math.tan(Math.PI * curFc * INV_SR);
            double k = 1.0 / Math.max(0.5, q);
            this.a1 = 1.0 / (1.0 + g * (g + k));
            this.a2 = g * this.a1;
            this.a3 = g * this.a2;
            this.da1 = 0.0;
            this.da2 = 0.0;
            this.da3 = 0.0;
        }

        void rampParams(double targetCutoffHz, double q, int frames) {
            double target = clamp(targetCutoffHz, 80.0, 12_000.0);
            // Smooth cutoff with ~10 ms one-pole lag, then linearly ramp SVF coefficients per sample
            double dt = frames * INV_SR;
            double lag = 1.0 - Math.exp(-dt / 0.010);
            curFc += (target - curFc) * lag;

            double g = Math.tan(Math.PI * curFc * INV_SR);
            double k = 1.0 / Math.max(0.5, q);
            double ta1 = 1.0 / (1.0 + g * (g + k));
            double ta2 = g * ta1;
            double ta3 = g * ta2;

            double invN = frames > 0 ? (1.0 / frames) : 1.0;
            this.da1 = (ta1 - this.a1) * invN;
            this.da2 = (ta2 - this.a2) * invN;
            this.da3 = (ta3 - this.a3) * invN;
        }

        void process(double xl, double xr) {
            a1 += da1;
            a2 += da2;
            a3 += da3;

            double v3L = xl - ic2L;
            double v1L = a1 * ic1L + a2 * v3L;
            double v2L = ic2L + a2 * ic1L + a3 * v3L;
            ic1L = 2.0 * v1L - ic1L;
            ic2L = 2.0 * v2L - ic2L;
            outL = v2L;

            double v3R = xr - ic2R;
            double v1R = a1 * ic1R + a2 * v3R;
            double v2R = ic2R + a2 * ic1R + a3 * v3R;
            ic1R = 2.0 * v1R - ic1R;
            ic2R = 2.0 * v2R - ic2R;
            outR = v2R;
        }
    }

    /**
     * 4-stage stereo input all-pass diffusers + 4-channel modulated Hadamard FDN reverb tank
     * with decorrelated stereo output all-pass taps for expansive outside-the-earcups shimmer.
     */
    private static final class CosmicFdnReverb {
        private static final int[] AP_LENS = {157, 113, 419, 307};
        private static final int[] TANK_LENS = {3217, 3911, 4637, 5413};
        private static final double AP_G = 0.62;
        private static final double OUT_AP_G = 0.45;
        private static final double HADAMARD_FB = 0.425; // 0.5 * 0.85 -> ~4.2s crystal-clear cosmic tail

        private final double[][] apBufsL = new double[4][];
        private final double[][] apBufsR = new double[4][];
        private final int[] apIdxL = new int[4];
        private final int[] apIdxR = new int[4];

        private final double[] outApL = new double[79];
        private final double[] outApR = new double[107];
        private int outApIdxL;
        private int outApIdxR;

        private final double[][] tank = new double[4][];
        private final int[] tankW = new int[4];
        private final double[] damp = new double[4];
        private final double[] modPhase = {0.0, 0.25, 0.50, 0.75};
        private final double[] modInc = {
            0.37 * INV_SR,
            0.41 * INV_SR,
            0.43 * INV_SR,
            0.47 * INV_SR,
        };
        private final double[] tOut = new double[4];

        double wetL;
        double wetR;

        CosmicFdnReverb() {
            for (int k = 0; k < 4; k++) {
                apBufsL[k] = new double[AP_LENS[k]];
                apBufsR[k] = new double[AP_LENS[k] + 19];
                tank[k] = new double[TANK_LENS[k]];
            }
        }

        void process(double inL, double inR) {
            double xl = inL;
            double xr = inR;
            for (int k = 0; k < 4; k++) {
                double[] bl = apBufsL[k];
                int il = apIdxL[k];
                double dl = bl[il];
                double yl = -AP_G * xl + dl;
                bl[il] = xl + AP_G * yl;
                il++;
                if (il >= bl.length) {
                    il = 0;
                }
                apIdxL[k] = il;
                xl = yl;

                double[] br = apBufsR[k];
                int ir = apIdxR[k];
                double dr = br[ir];
                double yr = -AP_G * xr + dr;
                br[ir] = xr + AP_G * yr;
                ir++;
                if (ir >= br.length) {
                    ir = 0;
                }
                apIdxR[k] = ir;
                xr = yr;
            }

            // Modulated read pointers (+/- 4 samples at ~0.4 Hz) -> analog chorus, zero metallic ring
            for (int i = 0; i < 4; i++) {
                double ph = modPhase[i] + modInc[i];
                if (ph >= 1.0) {
                    ph -= 1.0;
                }
                modPhase[i] = ph;

                double[] buf = tank[i];
                int n = TANK_LENS[i];
                int w = tankW[i];
                double delay = (n - 10) + 4.0 * fastSinTurns(ph);
                double rpos = w - delay;
                if (rpos < 0.0) {
                    rpos += n;
                }
                int ri = (int) rpos;
                double frac = rpos - ri;
                int ri2 = ri + 1 < n ? ri + 1 : 0;
                double raw = buf[ri] * (1.0 - frac) + buf[ri2] * frac;

                // One-pole HF damping for silky dark velvet cosmic tail
                double d = 0.50 * damp[i] + 0.50 * raw;
                damp[i] = d;
                tOut[i] = d;
            }

            double s0 = tOut[0];
            double s1 = tOut[1];
            double s2 = tOut[2];
            double s3 = tOut[3];

            double h0 = (s0 + s1 + s2 + s3) * HADAMARD_FB + xl * 0.5;
            double h1 = (s0 - s1 + s2 - s3) * HADAMARD_FB + xr * 0.5;
            double h2 = (s0 + s1 - s2 - s3) * HADAMARD_FB + xl * 0.5;
            double h3 = (s0 - s1 - s2 + s3) * HADAMARD_FB + xr * 0.5;

            writeTank(0, h0);
            writeTank(1, h1);
            writeTank(2, h2);
            writeTank(3, h3);

            double rawL = 0.48 * (s0 + s2) - 0.24 * (s1 - s3);
            double rawR = 0.48 * (s1 + s3) - 0.24 * (s0 - s2);

            // Decorrelated prime-length output all-pass taps widen wet upper shimmer
            double dl = outApL[outApIdxL];
            double yl = -OUT_AP_G * rawL + dl;
            outApL[outApIdxL] = rawL + OUT_AP_G * yl;
            if (++outApIdxL >= outApL.length) {
                outApIdxL = 0;
            }

            double dr = outApR[outApIdxR];
            double yr = -OUT_AP_G * rawR + dr;
            outApR[outApIdxR] = rawR + OUT_AP_G * yr;
            if (++outApIdxR >= outApR.length) {
                outApIdxR = 0;
            }

            wetL = yl;
            wetR = yr;
        }

        private void writeTank(int i, double sample) {
            int w = tankW[i];
            tank[i][w] = sample;
            w++;
            if (w >= TANK_LENS[i]) {
                w = 0;
            }
            tankW[i] = w;
        }
    }
}
