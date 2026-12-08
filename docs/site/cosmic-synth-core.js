/**
 * MeteorBounce CosmicAmbientSynth — Real-time zero-allocation generative dark-cosmic
 * ambient synthesizer ported 1:1 from LiquidBounce's CosmicAmbientSynth.java (GPL-3.0).
 *
 * Features:
 * - 3 harmonically pure Cosmic Realms (Deep Nebula, Starlight Drift, Velvet Horizon)
 *   across 12 consonant open voicings with zero-cross-relation Markov transitions
 *   and globally optimal dissonance-free 4-voice open voice leading.
 * - Brian Eno asynchronous prime/irrational periods (13.7s sub/harmony, 19.9s Pad A,
 *   27.1s Pad B, 9.7s 5-gesture Rhodes/harp, 17.9s velvet bowed-glass choir swell,
 *   6.7s cello-marimba pulse, 2.9s Poisson celesta motifs).
 * - 2-octave 1D Perlin macro energy drift (~0.004 Hz, ~4-minute wavelength).
 * - Fixed 32-voice pool with raised-cosine attacks and 10 ms micro-fade voice exit.
 * - Cytomic topology-preserving 2-pole zero-delay-feedback SVFs (pad + 380 Hz modal duck).
 * - 4-stage stereo all-pass diffusers + 4-channel modulated Hadamard FDN reverb tank.
 * - 30 Hz DC blocker, 180 Hz elliptical bass-mono crossover, Pade [7/6] tanh(1.2x) limiter.
 */

const TWO_PI = Math.PI * 2.0;
const INV_TWO_PI = 1.0 / TWO_PI;
const SIN_TABLE_BITS = 12;
const SIN_TABLE_SIZE = 1 << SIN_TABLE_BITS;
const SIN_TABLE_MASK = SIN_TABLE_SIZE - 1;
const SUB_BLOCK = 128;
const MICRO_FADE_THRESHOLD = 5e-4;
const MAX_VOICES = 32;
const MAX_PENDING_NOTES = 32;
const TANH_NORM = 1.0 / Math.tanh(1.2);
const PAD_DETUNE_PLUS = 1.00086684;
const PAD_DETUNE_MINUS = 0.99913391;
const CHOIR_DETUNE_PLUS = 1.00069339;
const CHOIR_DETUNE_MINUS = 0.99930709;

const VOICE_OFF = 0;
const VOICE_ATTACK = 1;
const VOICE_DECAY = 2;
const VOICE_SUSTAIN = 3;
const VOICE_RELEASE = 4;
const VOICE_MICRO_FADE = 5;

const KIND_SUB = 0;
const KIND_PAD = 1;
const KIND_RHODES = 2;
const KIND_BELL = 3;
const KIND_CHOIR = 4;
const KIND_PULSE = 5;

const GESTURE_ASC_ROLL = 0;
const GESTURE_DESC_WATERFALL = 1;
const GESTURE_BROKEN_ARP = 2;
const GESTURE_NOCTURNE_DYAD = 3;
const GESTURE_OCTAVE_BLOOM = 4;

const AEOLIAN_MASK =
    (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 8) | (1 << 10);
const DORIAN_MASK =
    (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 9) | (1 << 10);

const CHORD_REALM = [0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2];
const CHORD_SCALE_MASK = [
    AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK,
    AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK, AEOLIAN_MASK,
    DORIAN_MASK, DORIAN_MASK, DORIAN_MASK,
];
const CHORD_BASS = [36, 32, 29, 36, 29, 39, 31, 34, 31, 33, 38, 29];
const CHORD_PCS = [
    [3, 7, 10, 2],
    [0, 3, 7, 10],
    [8, 0, 3, 7],
    [5, 7, 10, 2],
    [8, 10, 0, 3],
    [7, 10, 2, 5],
    [2, 5, 10, 0],
    [5, 7, 0, 2],
    [3, 5, 10, 2],
    [5, 7, 0, 2],
    [5, 9, 0, 7],
    [7, 0, 2, 5],
];

const TRANS_TARGETS = [
    [1, 3, 5, 8, 11],
    [2, 0, 4, 5, 8],
    [0, 4, 1, 3, 6],
    [0, 5, 7, 9, 11],
    [0, 1, 2, 5, 7],
    [6, 7, 8, 0, 11],
    [7, 5, 8, 9, 3],
    [5, 8, 9, 10, 0],
    [0, 5, 6, 1, 11],
    [10, 11, 7, 6, 3],
    [11, 9, 7, 6, 3],
    [0, 5, 3, 9, 10],
];

const TRANS_WEIGHTS = [
    [0.24, 0.22, 0.20, 0.18, 0.16],
    [0.26, 0.24, 0.18, 0.18, 0.14],
    [0.26, 0.22, 0.18, 0.18, 0.16],
    [0.22, 0.22, 0.18, 0.22, 0.16],
    [0.26, 0.22, 0.20, 0.18, 0.14],
    [0.24, 0.22, 0.20, 0.18, 0.16],
    [0.22, 0.22, 0.18, 0.22, 0.16],
    [0.22, 0.18, 0.24, 0.20, 0.16],
    [0.26, 0.22, 0.20, 0.16, 0.16],
    [0.28, 0.26, 0.18, 0.16, 0.12],
    [0.28, 0.24, 0.18, 0.16, 0.14],
    [0.26, 0.22, 0.18, 0.18, 0.16],
];

const BELL_POOL = [72, 74, 75, 77, 79, 80, 81, 82, 84, 86, 87];
const GESTURE_LOW_POOL = [GESTURE_NOCTURNE_DYAD, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM];
const GESTURE_HIGH_POOL = [GESTURE_BROKEN_ARP, GESTURE_DESC_WATERFALL, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM];
const GESTURE_ALL_POOL = [
    GESTURE_ASC_ROLL,
    GESTURE_DESC_WATERFALL,
    GESTURE_BROKEN_ARP,
    GESTURE_NOCTURNE_DYAD,
    GESTURE_OCTAVE_BLOOM,
];

const SIN_TABLE = new Float64Array(SIN_TABLE_SIZE + 1);
for (let i = 0; i <= SIN_TABLE_SIZE; i++) {
    SIN_TABLE[i] = Math.sin((TWO_PI * i) / SIN_TABLE_SIZE);
}

function fastSinTurns(turns) {
    const pos = turns * SIN_TABLE_SIZE;
    const idx = Math.floor(pos);
    const frac = pos - idx;
    const i0 = idx & SIN_TABLE_MASK;
    return SIN_TABLE[i0] + frac * (SIN_TABLE[i0 + 1] - SIN_TABLE[i0]);
}

function fastTanh(x) {
    if (x > 3.5) return 1.0;
    if (x < -3.5) return -1.0;
    const x2 = x * x;
    const num = x * (135135.0 + x2 * (17325.0 + x2 * (378.0 + x2)));
    const den = 135135.0 + x2 * (62370.0 + x2 * (3150.0 + 28.0 * x2));
    return num / den;
}

function clamp(v, min, max) {
    return v < min ? min : (v > max ? max : v);
}

function floorMod12(n) {
    const m = n % 12;
    return m < 0 ? m + 12 : m;
}

function midiToHz(midi) {
    return 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0);
}

function earPresenceCompensation(hz) {
    return hz <= 600.0 ? 1.0 : Math.pow(600.0 / hz, 0.42);
}

function isSustainingStage(stage) {
    return stage === VOICE_ATTACK || stage === VOICE_DECAY || stage === VOICE_SUSTAIN;
}

function chordToneMask(idx) {
    const pcs = CHORD_PCS[idx];
    return (
        (1 << (CHORD_BASS[idx] % 12)) |
        (1 << pcs[0]) |
        (1 << pcs[1]) |
        (1 << pcs[2]) |
        (1 << pcs[3])
    );
}

function clampToVelvetChoirRegister(midi) {
    let m = midi;
    while (m < 62) m += 12;
    while (m > 74) m -= 12;
    return m;
}

function sort4(a) {
    let t;
    if (a[0] > a[1]) { t = a[0]; a[0] = a[1]; a[1] = t; }
    if (a[2] > a[3]) { t = a[2]; a[2] = a[3]; a[3] = t; }
    if (a[0] > a[2]) { t = a[0]; a[0] = a[2]; a[2] = t; }
    if (a[1] > a[3]) { t = a[1]; a[1] = a[3]; a[3] = t; }
    if (a[1] > a[2]) { t = a[1]; a[1] = a[2]; a[2] = t; }
}

function solveVoiceLeadingInto(currentMidis, targetPcs, bassNote, out, cur, cand, opts, counts) {
    cur[0] = currentMidis[0];
    cur[1] = currentMidis[1];
    cur[2] = currentMidis[2];
    cur[3] = currentMidis[3];
    sort4(cur);

    for (let v = 0; v < 4; v++) {
        const pc = targetPcs[v];
        let k = 0;
        for (let octave = 48; octave <= 72; octave += 12) {
            const note = octave + pc;
            if (note >= 50 && note <= 74) {
                opts[v][k++] = note;
            }
        }
        if (k === 0) {
            opts[v][k++] = 60 + pc;
        }
        counts[v] = k;
    }

    let bestCost = 1e12;
    let b0 = cur[0];
    let b1 = cur[1];
    let b2 = cur[2];
    let b3 = cur[3];

    for (let i0 = 0; i0 < counts[0]; i0++) {
        for (let i1 = 0; i1 < counts[1]; i1++) {
            for (let i2 = 0; i2 < counts[2]; i2++) {
                for (let i3 = 0; i3 < counts[3]; i3++) {
                    cand[0] = opts[0][i0];
                    cand[1] = opts[1][i1];
                    cand[2] = opts[2][i2];
                    cand[3] = opts[3][i3];
                    sort4(cand);

                    let cost = 0.0;
                    for (let k = 0; k < 4; k++) {
                        const d = Math.abs(cand[k] - cur[k]);
                        cost += d > 0 ? d : -0.35;
                        if (bassNote >= 0) {
                            const bg = Math.abs(cand[k] - bassNote);
                            if (bg === 1 || bg === 13) cost += 60.0;
                        }
                    }

                    for (let a = 0; a < 4; a++) {
                        for (let b = a + 1; b < 4; b++) {
                            const gap = cand[b] - cand[a];
                            if (gap === 0) {
                                cost += 30.0;
                            } else if (gap === 1 || gap === 13) {
                                cost += 80.0;
                            } else if (gap === 2 && b - a === 1) {
                                cost += 0.35;
                            }
                        }
                    }

                    const spread = cand[3] - cand[0];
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

class Voice {
    constructor() {
        this.kind = KIND_PAD;
        this.stage = VOICE_OFF;
        this.midi = 60;
        this.generation = 0;
        this.phase = 0.0;
        this.phase2 = 0.0;
        this.phase3 = 0.0;
        this.hz = 220.0;
        this.env = 0.0;
        this.attackProgress = 0.0;
        this.sustainLevel = 0.7;
        this.attackInc = 0.0001;
        this.decayMul = 0.9999;
        this.releaseMul = 0.9999;
        this.holdSamples = 0;
        this.gain = 0.1;
        this.panL = 0.707;
        this.panR = 0.707;
        this.fmEnv = 0.0;
        this.fmDecay = 0.9998;
        this.shimmer = 0.0;
        this.fadeStartEnv = 0.0;
        this.fadeProgress = 0.0;
    }
}

class CytomicSvf {
    constructor(sampleRate) {
        this.invSr = 1.0 / sampleRate;
        this.maxFc = Math.min(12000.0, sampleRate * 0.42);
        this.ic1L = 0.0;
        this.ic2L = 0.0;
        this.ic1R = 0.0;
        this.ic2R = 0.0;
        this.curFc = 1000.0;
        this.a1 = 0.0;
        this.a2 = 0.0;
        this.a3 = 0.0;
        this.da1 = 0.0;
        this.da2 = 0.0;
        this.da3 = 0.0;
        this.outL = 0.0;
        this.outR = 0.0;
    }

    snapParams(cutoffHz, q) {
        this.curFc = clamp(cutoffHz, 80.0, this.maxFc);
        const g = Math.tan(Math.PI * this.curFc * this.invSr);
        const k = 1.0 / Math.max(0.5, q);
        this.a1 = 1.0 / (1.0 + g * (g + k));
        this.a2 = g * this.a1;
        this.a3 = g * this.a2;
        this.da1 = 0.0;
        this.da2 = 0.0;
        this.da3 = 0.0;
    }

    rampParams(targetCutoffHz, q, frames) {
        const target = clamp(targetCutoffHz, 80.0, this.maxFc);
        const dt = frames * this.invSr;
        const lag = 1.0 - Math.exp(-dt / 0.010);
        this.curFc += (target - this.curFc) * lag;

        const g = Math.tan(Math.PI * this.curFc * this.invSr);
        const k = 1.0 / Math.max(0.5, q);
        const ta1 = 1.0 / (1.0 + g * (g + k));
        const ta2 = g * ta1;
        const ta3 = g * ta2;

        const invN = frames > 0 ? 1.0 / frames : 1.0;
        this.da1 = (ta1 - this.a1) * invN;
        this.da2 = (ta2 - this.a2) * invN;
        this.da3 = (ta3 - this.a3) * invN;
    }

    process(xl, xr) {
        this.a1 += this.da1;
        this.a2 += this.da2;
        this.a3 += this.da3;

        const v3L = xl - this.ic2L;
        const v1L = this.a1 * this.ic1L + this.a2 * v3L;
        const v2L = this.ic2L + this.a2 * this.ic1L + this.a3 * v3L;
        this.ic1L = 2.0 * v1L - this.ic1L;
        this.ic2L = 2.0 * v2L - this.ic2L;
        this.outL = v2L;

        const v3R = xr - this.ic2R;
        const v1R = this.a1 * this.ic1R + this.a2 * v3R;
        const v2R = this.ic2R + this.a2 * this.ic1R + this.a3 * v3R;
        this.ic1R = 2.0 * v1R - this.ic1R;
        this.ic2R = 2.0 * v2R - this.ic2R;
        this.outR = v2R;
    }
}

class CosmicFdnReverb {
    constructor(sampleRate) {
        const scale = sampleRate / 48000.0;
        const scaleLen = (n, minVal) => Math.max(minVal, Math.round(n * scale));
        const apBase = [157, 113, 419, 307];
        const tankBase = [3217, 3911, 4637, 5413];

        this.apG = 0.62;
        this.outApG = 0.45;
        this.hadamardFb = 0.425;
        this.modDepth = 4.0 * scale;

        this.apBufsL = apBase.map((n) => new Float64Array(scaleLen(n, 16)));
        this.apBufsR = apBase.map((n) => new Float64Array(scaleLen(n + 19, 20)));
        this.apIdxL = new Int32Array(4);
        this.apIdxR = new Int32Array(4);

        this.outApL = new Float64Array(scaleLen(79, 16));
        this.outApR = new Float64Array(scaleLen(107, 20));
        this.outApIdxL = 0;
        this.outApIdxR = 0;

        this.tankLens = tankBase.map((n) => scaleLen(n, 128));
        this.tank = this.tankLens.map((len) => new Float64Array(len));
        this.tankW = new Int32Array(4);
        this.damp = new Float64Array(4);
        this.modPhase = new Float64Array([0.0, 0.25, 0.50, 0.75]);
        const invSr = 1.0 / sampleRate;
        this.modInc = new Float64Array([0.37 * invSr, 0.41 * invSr, 0.43 * invSr, 0.47 * invSr]);
        this.tOut = new Float64Array(4);
        this.wetL = 0.0;
        this.wetR = 0.0;
    }

    process(inL, inR) {
        let xl = inL;
        let xr = inR;
        const apG = this.apG;
        for (let k = 0; k < 4; k++) {
            const bl = this.apBufsL[k];
            let il = this.apIdxL[k];
            const dl = bl[il];
            const yl = -apG * xl + dl;
            bl[il] = xl + apG * yl;
            il += 1;
            if (il >= bl.length) il = 0;
            this.apIdxL[k] = il;
            xl = yl;

            const br = this.apBufsR[k];
            let ir = this.apIdxR[k];
            const dr = br[ir];
            const yr = -apG * xr + dr;
            br[ir] = xr + apG * yr;
            ir += 1;
            if (ir >= br.length) ir = 0;
            this.apIdxR[k] = ir;
            xr = yr;
        }

        for (let i = 0; i < 4; i++) {
            let ph = this.modPhase[i] + this.modInc[i];
            if (ph >= 1.0) ph -= 1.0;
            this.modPhase[i] = ph;

            const buf = this.tank[i];
            const n = this.tankLens[i];
            const w = this.tankW[i];
            const guard = Math.max(10, Math.ceil(this.modDepth) + 6);
            const delay = (n - guard) + this.modDepth * fastSinTurns(ph);
            let rpos = w - delay;
            if (rpos < 0.0) rpos += n;
            const ri = Math.floor(rpos);
            const frac = rpos - ri;
            const ri2 = ri + 1 < n ? ri + 1 : 0;
            const raw = buf[ri] * (1.0 - frac) + buf[ri2] * frac;

            const d = 0.50 * this.damp[i] + 0.50 * raw;
            this.damp[i] = d;
            this.tOut[i] = d;
        }

        const s0 = this.tOut[0];
        const s1 = this.tOut[1];
        const s2 = this.tOut[2];
        const s3 = this.tOut[3];
        const fb = this.hadamardFb;

        this.writeTank(0, (s0 + s1 + s2 + s3) * fb + xl * 0.5);
        this.writeTank(1, (s0 - s1 + s2 - s3) * fb + xr * 0.5);
        this.writeTank(2, (s0 + s1 - s2 - s3) * fb + xl * 0.5);
        this.writeTank(3, (s0 - s1 - s2 + s3) * fb + xr * 0.5);

        const rawL = 0.48 * (s0 + s2) - 0.24 * (s1 - s3);
        const rawR = 0.48 * (s1 + s3) - 0.24 * (s0 - s2);

        const outApG = this.outApG;
        const dl = this.outApL[this.outApIdxL];
        const yl = -outApG * rawL + dl;
        this.outApL[this.outApIdxL] = rawL + outApG * yl;
        this.outApIdxL += 1;
        if (this.outApIdxL >= this.outApL.length) this.outApIdxL = 0;

        const dr = this.outApR[this.outApIdxR];
        const yr = -outApG * rawR + dr;
        this.outApR[this.outApIdxR] = rawR + outApG * yr;
        this.outApIdxR += 1;
        if (this.outApIdxR >= this.outApR.length) this.outApIdxR = 0;

        this.wetL = yl;
        this.wetR = yr;
    }

    writeTank(i, sample) {
        let w = this.tankW[i];
        this.tank[i][w] = sample;
        w += 1;
        if (w >= this.tankLens[i]) w = 0;
        this.tankW[i] = w;
    }
}

export class CosmicAmbientSynth {
    constructor(sampleRate = 48000, seed = ((Date.now() ^ 0x5deece66) >>> 0)) {
        this.sampleRate = sampleRate > 8000 ? sampleRate : 48000;
        this.invSr = 1.0 / this.sampleRate;
        this.microFadeInc = 1.0 / (0.010 * this.sampleRate);
        this.dcR = 1.0 - TWO_PI * 30.0 * this.invSr;
        this.sideHpAlpha = 1.0 / (1.0 + TWO_PI * 180.0 * this.invSr);

        // Fast zero-allocation Mulberry32 PRNG
        this.rngState = (seed >>> 0) || 0x9e3779b9;

        // 1D Perlin macro energy table with alternating signs (~4-minute cycles)
        this.perlinGrads = new Float64Array(256);
        let pState = ((seed + 17) >>> 0) || 0xbf58476d;
        for (let i = 0; i < 256; i++) {
            pState = (pState + 0x6d2b79f5) >>> 0;
            let t = Math.imul(pState ^ (pState >>> 15), 1 | pState);
            t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
            const u = ((t ^ (t >>> 14)) >>> 0) / 4294967296.0;
            const sign = (i & 1) === 0 ? 1.0 : -1.0;
            this.perlinGrads[i] = sign * (0.55 + u * 0.45);
        }

        this.voices = Array.from({ length: MAX_VOICES }, () => new Voice());

        this.pendActive = new Uint8Array(MAX_PENDING_NOTES);
        this.pendSamplesLeft = new Int32Array(MAX_PENDING_NOTES);
        this.pendKind = new Int32Array(MAX_PENDING_NOTES);
        this.pendMidi = new Int32Array(MAX_PENDING_NOTES);
        this.pendVel = new Float64Array(MAX_PENDING_NOTES);
        this.pendPan = new Float64Array(MAX_PENDING_NOTES);

        this.currentVoicing = new Int32Array([51, 55, 58, 62]);
        this.voiceLeadScratch = new Int32Array(4);
        this.voiceLeadCurScratch = new Int32Array(4);
        this.voiceLeadCandScratch = new Int32Array(4);
        this.voiceLeadOptsScratch = [
            new Int32Array(3),
            new Int32Array(3),
            new Int32Array(3),
            new Int32Array(3),
        ];
        this.voiceLeadCountsScratch = new Int32Array(4);
        this.bellChoiceScratch = new Int32Array(BELL_POOL.length);
        this.gestureChoiceScratch = new Int32Array(5);

        this.padSvf = new CytomicSvf(this.sampleRate);
        this.masterSvf = new CytomicSvf(this.sampleRate);
        this.reverb = new CosmicFdnReverb(this.sampleRate);

        this.chordIdx = 0;
        this.bassMidi = 36;
        this.lastGesture = -1;
        this.lastGestureOrPulseTime = -10.0;
        this.timeSeconds = 12.0;
        this.subTimer = 0.0;
        this.padATimer = 0.0;
        this.padBTimer = 11.0;
        this.rhodesTimer = 7.1;
        this.choirTimer = 11.5;
        this.pulseTimer = 3.2;
        this.bellTimer = 1.4;

        this.submenuDuck = 0.0;
        this.duckSmooth = 0.0;
        this.realmFcSmooth = 1.0;

        this.lfo1 = 0.0;
        this.lfo2 = 1.3;

        this.dcXL = 0.0;
        this.dcYL = 0.0;
        this.dcXR = 0.0;
        this.dcYR = 0.0;
        this.sidePrev1 = 0.0;
        this.sideHp1 = 0.0;
        this.sidePrev2 = 0.0;
        this.sideHp2 = 0.0;

        this.padSvf.snapParams(900.0, 0.707);
        this.masterSvf.snapParams(11000.0, 0.707);

        this.triggerSub(this.bassMidi);
        this.triggerPadPair(this.currentVoicing[0], this.currentVoicing[1], 0.55);
        this.scheduleRhodesGesture(0.55);
    }

    setSubmenuDuck(duck) {
        this.submenuDuck = clamp(Number(duck) || 0.0, 0.0, 1.0);
    }

    currentRealm() {
        return CHORD_REALM[this.chordIdx];
    }

    currentChordIndex() {
        return this.chordIdx;
    }

    macroEnergy() {
        const x = this.timeSeconds * 0.004;
        const n = this.perlinRaw(x) * 2.2 + this.perlinRaw(x * 2.13 + 37.5) * 0.65;
        return clamp(0.52 + n, 0.0, 1.0);
    }

    renderStereo(outL, outR, numFrames) {
        const invSr = this.invSr;
        const microFadeInc = this.microFadeInc;
        const dcR = this.dcR;
        const sideHpAlpha = this.sideHpAlpha;

        let pos = 0;
        while (pos < numFrames) {
            const n = Math.min(SUB_BLOCK, numFrames - pos);
            this.advanceComposition(n);

            for (let i = 0; i < n; i++) {
                let padL = 0.0;
                let padR = 0.0;
                let dryL = 0.0;
                let dryR = 0.0;
                let revL = 0.0;
                let revR = 0.0;

                for (let vi = 0; vi < MAX_VOICES; vi++) {
                    const v = this.voices[vi];
                    const stage = v.stage;
                    if (stage === VOICE_OFF) continue;

                    const inc = v.hz * invSr;
                    let ph = v.phase + inc;
                    if (ph >= 1.0) ph -= 1.0;
                    v.phase = ph;

                    if (stage === VOICE_ATTACK) {
                        v.attackProgress += v.attackInc;
                        if (v.attackProgress >= 1.0) {
                            v.attackProgress = 1.0;
                            v.env = 1.0;
                            v.stage = VOICE_DECAY;
                        } else {
                            v.env = 0.5 * (1.0 - fastSinTurns(0.25 + 0.5 * v.attackProgress));
                        }
                    } else if (stage === VOICE_DECAY) {
                        if (v.sustainLevel > 0.0) {
                            v.env = v.sustainLevel + (v.env - v.sustainLevel) * v.decayMul;
                        } else {
                            v.env *= v.decayMul;
                        }
                        v.holdSamples -= 1;
                        if (v.holdSamples <= 0) v.stage = VOICE_RELEASE;
                    } else if (stage === VOICE_SUSTAIN) {
                        v.holdSamples -= 1;
                        if (v.holdSamples <= 0) v.stage = VOICE_RELEASE;
                    } else if (stage === VOICE_RELEASE) {
                        v.env *= v.releaseMul;
                        if (v.env < MICRO_FADE_THRESHOLD) {
                            v.stage = VOICE_MICRO_FADE;
                            v.fadeStartEnv = v.env;
                            v.fadeProgress = 0.0;
                        }
                    } else {
                        v.fadeProgress += microFadeInc;
                        if (v.fadeProgress >= 1.0) {
                            v.env = 0.0;
                            v.stage = VOICE_OFF;
                            continue;
                        }
                        v.env = v.fadeStartEnv * 0.5 * (1.0 + fastSinTurns(0.25 + 0.5 * v.fadeProgress));
                    }

                    const kind = v.kind;
                    if (kind === KIND_SUB) {
                        const s = (fastSinTurns(ph) + 0.11 * fastSinTurns(2.0 * ph + 0.0477464829275686)) * v.env * v.gain;
                        dryL += s * v.panL;
                        dryR += s * v.panR;
                    } else if (kind === KIND_PAD) {
                        let ph2 = v.phase2 + inc * PAD_DETUNE_PLUS;
                        if (ph2 >= 1.0) ph2 -= 1.0;
                        v.phase2 = ph2;
                        let ph3 = v.phase3 + inc * PAD_DETUNE_MINUS;
                        if (ph3 >= 1.0) ph3 -= 1.0;
                        v.phase3 = ph3;
                        const wBase = 0.46 * fastSinTurns(ph);
                        const s2 = fastSinTurns(ph2);
                        const s3 = fastSinTurns(ph3);
                        let wL = wBase + 0.34 * s2 + 0.14 * s3 + 0.14 * fastSinTurns(2.0 * ph2 + 0.06366197723675814);
                        let wR = wBase + 0.34 * s3 + 0.14 * s2 + 0.14 * fastSinTurns(2.0 * ph3 + 0.1912);
                        if (v.shimmer > 0.01) {
                            const sh = v.shimmer * 0.14;
                            wL += sh * (fastSinTurns(2.0 * ph2) + 0.65 * fastSinTurns(3.0 * ph2));
                            wR += sh * (fastSinTurns(2.0 * ph3 + 0.13) + 0.65 * fastSinTurns(3.0 * ph3 + 0.21));
                        }
                        const amp = v.env * v.gain * 0.88;
                        padL += wL * amp * (0.42 + 0.78 * v.panL);
                        padR += wR * amp * (0.42 + 0.78 * v.panR);
                    } else if (kind === KIND_CHOIR) {
                        let ph2 = v.phase2 + inc * CHOIR_DETUNE_PLUS;
                        if (ph2 >= 1.0) ph2 -= 1.0;
                        v.phase2 = ph2;
                        let ph3 = v.phase3 + inc * CHOIR_DETUNE_MINUS;
                        if (ph3 >= 1.0) ph3 -= 1.0;
                        v.phase3 = ph3;
                        const wBase =
                            0.50 * fastSinTurns(ph) +
                            0.16 * fastSinTurns(2.0 * ph + 0.039788735772973836) +
                            0.05 * fastSinTurns(3.0 * ph);
                        const wL = wBase + 0.30 * fastSinTurns(ph2) + 0.12 * fastSinTurns(ph3);
                        const wR = wBase + 0.30 * fastSinTurns(ph3) + 0.12 * fastSinTurns(ph2);
                        const amp = v.env * v.gain;
                        padL += wL * amp * v.panL;
                        padR += wR * amp * v.panR;
                    } else if (kind === KIND_PULSE) {
                        v.fmEnv *= v.fmDecay;
                        const fm = 0.14 * v.fmEnv * fastSinTurns(2.0 * ph);
                        const w = fastSinTurns(1.0 + ph + fm * INV_TWO_PI) + 0.12 * fastSinTurns(2.0 * ph);
                        const s = w * v.env * v.gain;
                        const sl = s * v.panL;
                        const sr = s * v.panR;
                        dryL += sl * 0.65;
                        dryR += sr * 0.65;
                        revL += sl * 0.55;
                        revR += sr * 0.55;
                    } else if (kind === KIND_RHODES) {
                        v.fmEnv *= v.fmDecay;
                        const fm = 0.18 * v.shimmer * v.fmEnv * fastSinTurns(3.0005 * ph);
                        const w =
                            fastSinTurns(1.0 + ph + fm * INV_TWO_PI) +
                            0.13 * v.shimmer * v.fmEnv * fastSinTurns(2.0 * ph);
                        const s = w * v.env * v.gain;
                        const sl = s * v.panL;
                        const sr = s * v.panR;
                        dryL += sl * 0.62;
                        dryR += sr * 0.62;
                        revL += sl * 0.88;
                        revR += sr * 0.88;
                    } else {
                        v.fmEnv *= v.fmDecay;
                        const fm = 0.16 * v.shimmer * v.fmEnv * fastSinTurns(2.0003 * ph);
                        const w =
                            fastSinTurns(1.0 + ph + fm * INV_TWO_PI) +
                            0.15 * v.shimmer * v.fmEnv * fastSinTurns(2.0 * ph);
                        const s = w * v.env * v.gain;
                        const sl = s * v.panL;
                        const sr = s * v.panR;
                        dryL += sl * 0.45;
                        dryR += sr * 0.45;
                        revL += sl * 1.15;
                        revR += sr * 1.15;
                    }
                }

                this.padSvf.process(padL, padR);
                const fPadL = this.padSvf.outL;
                const fPadR = this.padSvf.outR;

                revL += fPadL * 0.62;
                revR += fPadR * 0.62;
                this.reverb.process(revL, revR);

                const wetMix = 0.56 - 0.12 * this.duckSmooth;
                let sumL = dryL + fPadL * 0.82 + this.reverb.wetL * wetMix;
                let sumR = dryR + fPadR * 0.82 + this.reverb.wetR * wetMix;
                this.masterSvf.process(sumL, sumR);
                sumL = this.masterSvf.outL;
                sumR = this.masterSvf.outR;

                const dcL = sumL - this.dcXL + dcR * this.dcYL;
                this.dcXL = sumL;
                this.dcYL = dcL;
                const dcRVal = sumR - this.dcXR + dcR * this.dcYR;
                this.dcXR = sumR;
                this.dcYR = dcRVal;

                const mid = 0.5 * (dcL + dcRVal);
                const side = 0.5 * (dcL - dcRVal);
                const hp1 = sideHpAlpha * (this.sideHp1 + side - this.sidePrev1);
                this.sidePrev1 = side;
                this.sideHp1 = hp1;
                const hp2 = sideHpAlpha * (this.sideHp2 + hp1 - this.sidePrev2);
                this.sidePrev2 = hp1;
                this.sideHp2 = hp2;
                const sideOut = hp2 * 1.18;

                outL[pos + i] = fastTanh((mid + sideOut) * 1.2) * TANH_NORM;
                outR[pos + i] = fastTanh((mid - sideOut) * 1.2) * TANH_NORM;
            }

            pos += n;
        }
    }

    advanceComposition(frames) {
        const dt = frames * this.invSr;
        this.timeSeconds += dt;
        const energy = this.macroEnergy();

        for (let i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!this.pendActive[i]) continue;
            this.pendSamplesLeft[i] -= frames;
            if (this.pendSamplesLeft[i] <= 0) {
                this.pendActive[i] = 0;
                this.triggerNote(this.pendKind[i], this.pendMidi[i], this.pendVel[i], this.pendPan[i]);
            }
        }

        this.subTimer += dt;
        if (this.subTimer >= 13.7) {
            this.subTimer -= 13.7;
            this.stepMarkovChord();
            this.triggerSub(this.bassMidi);
        }

        this.padATimer += dt;
        if (this.padATimer >= 19.9) {
            this.padATimer -= 19.9;
            this.triggerPadPair(this.currentVoicing[0], this.currentVoicing[1], energy);
        }

        this.padBTimer += dt;
        if (this.padBTimer >= 27.1) {
            this.padBTimer -= 27.1;
            if (energy >= 0.28) {
                this.triggerPadPair(this.currentVoicing[2], this.currentVoicing[3], energy);
            }
        }

        this.rhodesTimer += dt;
        if (this.rhodesTimer >= 9.7) {
            this.rhodesTimer -= 9.7;
            if (energy >= 0.22 && this.timeSeconds - this.lastGestureOrPulseTime >= 1.8) {
                this.lastGestureOrPulseTime = this.timeSeconds;
                this.scheduleRhodesGesture(energy);
            }
        }

        this.choirTimer += dt;
        if (this.choirTimer >= 17.9) {
            this.choirTimer -= 17.9;
            if (energy >= 0.34 && this.nextRngUnit() < 0.55 + 0.35 * energy) {
                this.triggerChoirSwell(energy);
            }
        }

        this.pulseTimer += dt;
        if (this.pulseTimer >= 6.7) {
            this.pulseTimer -= 6.7;
            if (
                energy >= 0.42 &&
                this.timeSeconds - this.lastGestureOrPulseTime >= 1.8 &&
                this.nextRngUnit() < 0.35 + 0.40 * energy
            ) {
                this.lastGestureOrPulseTime = this.timeSeconds;
                this.scheduleCosmicPulse(energy);
            }
        }

        this.bellTimer += dt;
        if (this.bellTimer >= 2.9) {
            this.bellTimer -= 2.9;
            if (energy >= 0.30) {
                const prob = Math.min(0.65, 0.16 + ((energy - 0.30) / 0.40) * 0.49);
                if (this.nextRngUnit() < prob) {
                    this.scheduleBellMotif(energy);
                }
            }
        }

        this.duckSmooth += (this.submenuDuck - this.duckSmooth) * Math.min(1.0, dt * 3.5);
        this.lfo1 = (this.lfo1 + TWO_PI * 0.037 * dt) % TWO_PI;
        this.lfo2 = (this.lfo2 + TWO_PI * 0.061 * dt) % TWO_PI;

        const realm = CHORD_REALM[this.chordIdx];
        const realmTarget = realm === 1 ? 1.18 : (realm === 2 ? 0.86 : 1.0);
        this.realmFcSmooth += (realmTarget - this.realmFcSmooth) * Math.min(1.0, dt * 0.72);
        const baseFc = (450.0 + (2200.0 - 450.0) * Math.pow(energy, 1.15)) * this.realmFcSmooth;
        const lfoMod = 1.0 + 0.16 * Math.sin(this.lfo1) + 0.10 * Math.sin(this.lfo2);
        const duckScale = 1.0 - 0.42 * this.duckSmooth;
        this.padSvf.rampParams(baseFc * lfoMod * duckScale, 0.707, frames);

        const masterFc = 11000.0 * Math.pow(380.0 / 11000.0, this.duckSmooth);
        this.masterSvf.rampParams(masterFc, 0.707, frames);
    }

    stepMarkovChord() {
        const targets = TRANS_TARGETS[this.chordIdx];
        const weights = TRANS_WEIGHTS[this.chordIdx];
        const r = this.nextRngUnit();
        let acc = 0.0;
        let next = targets[targets.length - 1];
        for (let i = 0; i < targets.length; i++) {
            acc += weights[i];
            if (r <= acc) {
                next = targets[i];
                break;
            }
        }
        this.chordIdx = next;
        this.bassMidi = CHORD_BASS[next];
        solveVoiceLeadingInto(
            this.currentVoicing,
            CHORD_PCS[next],
            this.bassMidi,
            this.voiceLeadScratch,
            this.voiceLeadCurScratch,
            this.voiceLeadCandScratch,
            this.voiceLeadOptsScratch,
            this.voiceLeadCountsScratch,
        );
        for (let k = 0; k < 4; k++) this.currentVoicing[k] = this.voiceLeadScratch[k];

        const nextChordMask = chordToneMask(next);
        const nextScaleMask = CHORD_SCALE_MASK[next];
        let remainingPads = 0;
        for (let i = 0; i < MAX_VOICES; i++) {
            const v = this.voices[i];
            if (!isSustainingStage(v.stage) || v.kind === KIND_SUB) continue;
            const pc = floorMod12(v.midi);
            const outsideChord = (nextChordMask & (1 << pc)) === 0;
            const outsideScale = (nextScaleMask & (1 << pc)) === 0;
            if (outsideScale || outsideChord || this.clashesWithTargetChord(v.midi)) {
                v.stage = VOICE_RELEASE;
            } else if (v.kind === KIND_PAD) {
                remainingPads += 1;
            }
        }

        const energy = this.macroEnergy();
        const minPads = energy < 0.32 ? 1 : 2;
        if (remainingPads < minPads) {
            const realm = CHORD_REALM[next];
            const shimmerBias = realm === 1 ? 0.14 : (realm === 2 ? -0.06 : 0.0);
            const shimmer = clamp((energy - 0.50) / 0.45 + shimmerBias, 0.0, 1.0);
            this.triggerSinglePad(this.currentVoicing[1], -0.38 + this.nextRngRange(-0.14, 0.14), shimmer);
            if (remainingPads === 0 && minPads >= 2) {
                this.triggerSinglePad(this.currentVoicing[2], 0.38 + this.nextRngRange(-0.14, 0.14), shimmer);
            }
        }

        for (let i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!this.pendActive[i]) continue;
            const pc = floorMod12(this.pendMidi[i]);
            if ((nextChordMask & (1 << pc)) === 0 || this.clashesWithTargetChord(this.pendMidi[i])) {
                this.pendActive[i] = 0;
            }
        }
    }

    clashesWithTargetChord(midi) {
        const bg = Math.abs(midi - this.bassMidi);
        if (bg === 1 || bg === 13) return true;
        for (let i = 0; i < 4; i++) {
            const g = Math.abs(midi - this.currentVoicing[i]);
            if (g === 1 || g === 13) return true;
        }
        return false;
    }

    isConsonantWithActive(midi) {
        const pc = floorMod12(midi);
        if ((CHORD_SCALE_MASK[this.chordIdx] & (1 << pc)) === 0) return false;
        if (this.clashesWithTargetChord(midi)) return false;
        for (let i = 0; i < MAX_VOICES; i++) {
            const v = this.voices[i];
            if (!isSustainingStage(v.stage)) continue;
            const g = Math.abs(midi - v.midi);
            if (g === 1 || g === 13) return false;
        }
        return true;
    }

    allocVoice() {
        for (let i = 0; i < MAX_VOICES; i++) {
            if (this.voices[i].stage === VOICE_OFF) {
                this.voices[i].generation += 1;
                return this.voices[i];
            }
        }
        let best = null;
        for (let i = 0; i < MAX_VOICES; i++) {
            const v = this.voices[i];
            if (v.stage === VOICE_RELEASE && v.env < MICRO_FADE_THRESHOLD) {
                if (best === null || v.env < best.env) best = v;
            }
        }
        if (best !== null) {
            best.stage = VOICE_MICRO_FADE;
            best.fadeStartEnv = best.env;
            best.fadeProgress = 0.0;
        }
        return null;
    }

    triggerSub(midi) {
        const sr = this.sampleRate;
        for (let i = 0; i < MAX_VOICES; i++) {
            const v = this.voices[i];
            if (v.kind === KIND_SUB && v.stage !== VOICE_OFF && v.stage !== VOICE_RELEASE && v.stage !== VOICE_MICRO_FADE) {
                v.stage = VOICE_RELEASE;
            }
        }
        const v = this.allocVoice();
        if (!v) return;
        v.kind = KIND_SUB;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = midiToHz(midi);
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 1.0;
        v.attackInc = 1.0 / (2.6 * sr);
        v.decayMul = 1.0;
        v.releaseMul = Math.exp(-1.0 / (2.6 * sr));
        v.holdSamples = Math.floor(13.9 * sr);
        v.gain = 0.185;
        v.panL = 0.707;
        v.panR = 0.707;
        v.shimmer = 0.0;
    }

    triggerPadPair(midi0, midi1, energy) {
        const realm = CHORD_REALM[this.chordIdx];
        const shimmerBias = realm === 1 ? 0.15 : (realm === 2 ? -0.08 : 0.0);
        const shimmer = clamp((energy - 0.50) / 0.45 + shimmerBias, 0.0, 1.0);
        this.triggerSinglePad(midi0, -0.48 + this.nextRngRange(-0.14, 0.14), shimmer);
        this.triggerSinglePad(midi1, 0.48 + this.nextRngRange(-0.14, 0.14), shimmer);
    }

    triggerSinglePad(midi, pan, shimmer) {
        if (!this.isConsonantWithActive(midi)) return;
        const v = this.allocVoice();
        if (!v) return;
        const sr = this.sampleRate;
        v.kind = KIND_PAD;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = midiToHz(midi);
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 0.82;
        v.attackInc = 1.0 / (3.2 * sr);
        v.decayMul = Math.exp(-1.0 / (4.0 * sr));
        v.releaseMul = Math.exp(-1.0 / (3.4 * sr));
        v.holdSamples = Math.floor(12.5 * sr);
        v.gain = 0.125;
        this.setPan(v, pan);
        v.shimmer = shimmer;
    }

    triggerChoirSwell(energy) {
        const startMidi = clampToVelvetChoirRegister(this.currentVoicing[this.nextRngUnit() < 0.5 ? 2 : 3]);
        let endMidi = clampToVelvetChoirRegister(this.currentVoicing[Math.floor(this.nextRngUnit() * 3)]);
        const diff = Math.abs(endMidi - startMidi);
        if (diff > 5 || diff === 1) endMidi = startMidi;
        const pan = this.nextRngRange(-0.55, 0.55);
        const gain = 0.066 * (0.75 + 0.35 * energy);
        this.spawnSingleChoirVoice(startMidi, gain, pan, energy);

        if (endMidi !== startMidi && this.isConsonantWithActive(endMidi)) {
            this.enqueuePendingNote(
                Math.floor(3.4 * this.sampleRate),
                KIND_CHOIR,
                endMidi,
                gain * 0.90,
                clamp(-pan * 0.75, -0.65, 0.65),
            );
        }
    }

    spawnSingleChoirVoice(midi, gain, pan, energy) {
        if (!this.isConsonantWithActive(midi)) return;
        const v = this.allocVoice();
        if (!v) return;
        const sr = this.sampleRate;
        v.kind = KIND_CHOIR;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = midiToHz(midi);
        v.env = 0.0;
        v.attackProgress = 0.0;
        v.sustainLevel = 0.76;
        v.attackInc = 1.0 / (3.1 * sr);
        v.decayMul = Math.exp(-1.0 / (3.6 * sr));
        v.releaseMul = Math.exp(-1.0 / (3.6 * sr));
        v.holdSamples = Math.floor(6.2 * sr);
        v.gain = gain;
        this.setPan(v, pan);
        v.shimmer = 0.4 + 0.6 * energy;
    }

    scheduleCosmicPulse(energy) {
        const sr = this.sampleRate;
        const root = this.bassMidi + 12;
        const midTone = this.currentVoicing[0];
        const upperTone = this.currentVoicing[2];
        const panDir = this.nextRngUnit() < 0.5 ? -1.0 : 1.0;
        const baseVel = 0.092 * (0.70 + 0.35 * energy) * this.nextRngRange(0.94, 1.06);

        this.enqueuePendingNote(Math.floor(0.04 * sr), KIND_PULSE, root, baseVel, 0.24 * panDir);
        this.enqueuePendingNote(Math.floor(0.44 * sr), KIND_PULSE, midTone, baseVel * 0.78, -0.28 * panDir);
        if (energy > 0.58) {
            this.enqueuePendingNote(Math.floor(0.88 * sr), KIND_PULSE, upperTone, baseVel * 0.66, 0.36 * panDir);
        }
    }

    triggerNote(kind, midi, vel, pan) {
        if (kind === KIND_CHOIR) {
            this.spawnSingleChoirVoice(midi, vel, pan, this.macroEnergy());
            return;
        }
        if (!this.isConsonantWithActive(midi)) return;
        const v = this.allocVoice();
        if (!v) return;
        const sr = this.sampleRate;
        const hz = midiToHz(midi);
        const presenceComp = earPresenceCompensation(hz);
        v.kind = kind;
        v.stage = VOICE_ATTACK;
        v.midi = midi;
        v.phase = 0.0;
        v.phase2 = 0.0;
        v.phase3 = 0.0;
        v.hz = hz;
        v.env = 0.0;
        v.attackProgress = 0.0;
        this.setPan(v, pan);
        v.gain = kind === KIND_BELL || kind === KIND_RHODES ? vel * presenceComp : vel;
        if (kind === KIND_RHODES) {
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.030 * sr);
            v.decayMul = Math.exp(-1.0 / (2.5 * sr));
            v.releaseMul = Math.exp(-1.0 / (1.9 * sr));
            v.holdSamples = Math.floor(3.8 * sr);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.24 * sr));
            v.shimmer = presenceComp;
        } else if (kind === KIND_PULSE) {
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.024 * sr);
            v.decayMul = Math.exp(-1.0 / (0.68 * sr));
            v.releaseMul = Math.exp(-1.0 / (0.58 * sr));
            v.holdSamples = Math.floor(1.1 * sr);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.09 * sr));
            v.shimmer = presenceComp;
        } else {
            v.sustainLevel = 0.0;
            v.attackInc = 1.0 / (0.032 * sr);
            v.decayMul = Math.exp(-1.0 / (1.60 * sr));
            v.releaseMul = Math.exp(-1.0 / (1.50 * sr));
            v.holdSamples = Math.floor(2.8 * sr);
            v.fmEnv = 1.0;
            v.fmDecay = Math.exp(-1.0 / (0.19 * sr));
            v.shimmer = presenceComp * presenceComp;
        }
    }

    scheduleRhodesGesture(energy) {
        const sr = this.sampleRate;
        const pool = energy < 0.35 ? GESTURE_LOW_POOL : (energy > 0.65 ? GESTURE_HIGH_POOL : GESTURE_ALL_POOL);
        let count = 0;
        for (let i = 0; i < pool.length; i++) {
            if (pool[i] !== this.lastGesture) {
                this.gestureChoiceScratch[count++] = pool[i];
            }
        }
        const gesture = count > 0
            ? this.gestureChoiceScratch[Math.floor(this.nextRngUnit() * count)]
            : pool[Math.floor(this.nextRngUnit() * pool.length)];
        this.lastGesture = gesture;

        const v0 = this.currentVoicing[0];
        const v1 = this.currentVoicing[1];
        const v2 = this.currentVoicing[2];
        const v3 = this.currentVoicing[3];
        const panBase = this.nextRngRange(-0.28, 0.28);
        const baseVel = 0.136 * (0.84 + 0.18 * energy) * this.nextRngRange(0.94, 1.06);

        if (gesture === GESTURE_ASC_ROLL) {
            this.enqueuePendingNote(Math.floor(0.05 * sr), KIND_RHODES, v0, baseVel, clamp(panBase - 0.27, -0.75, 0.75));
            this.enqueuePendingNote(Math.floor(0.145 * sr), KIND_RHODES, v1, baseVel * 0.95, clamp(panBase - 0.09, -0.75, 0.75));
            if (energy >= 0.42) {
                this.enqueuePendingNote(Math.floor(0.24 * sr), KIND_RHODES, v2, baseVel * 0.90, clamp(panBase + 0.09, -0.75, 0.75));
                this.enqueuePendingNote(Math.floor(0.335 * sr), KIND_RHODES, v3, baseVel * 0.85, clamp(panBase + 0.27, -0.75, 0.75));
            } else {
                this.enqueuePendingNote(Math.floor(0.24 * sr), KIND_RHODES, v3, baseVel * 0.90, clamp(panBase + 0.09, -0.75, 0.75));
            }
            if (energy > 0.72) {
                this.enqueuePendingNote(Math.floor(0.43 * sr), KIND_RHODES, v1 + 12, baseVel * 0.80, clamp(panBase + 0.45, -0.75, 0.75));
            }
        } else if (gesture === GESTURE_DESC_WATERFALL) {
            this.enqueuePendingNote(Math.floor(0.05 * sr), KIND_RHODES, v3 + 12, baseVel * 0.92, clamp(0.42 + panBase * 0.4, -0.75, 0.75));
            this.enqueuePendingNote(Math.floor(0.185 * sr), KIND_RHODES, v2, baseVel * 0.86, clamp(0.14 + panBase * 0.4, -0.75, 0.75));
            this.enqueuePendingNote(Math.floor(0.32 * sr), KIND_RHODES, v1, baseVel * 0.80, clamp(-0.14 + panBase * 0.4, -0.75, 0.75));
            this.enqueuePendingNote(Math.floor(0.455 * sr), KIND_RHODES, v0, baseVel * 0.74, clamp(-0.42 + panBase * 0.4, -0.75, 0.75));
        } else if (gesture === GESTURE_BROKEN_ARP) {
            let t = 0.05;
            this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v0, baseVel * 0.86, -0.52);
            t += 0.24;
            this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v2, baseVel * 0.86, -0.28);
            t += 0.30;
            this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v1, baseVel * 0.86, -0.04);
            t += 0.24;
            this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v3, baseVel * 0.86, 0.20);
            t += 0.30;
            this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v2 + 12, baseVel * 0.68, 0.44);
            if (energy > 0.68) {
                t += 0.24;
                this.enqueuePendingNote(Math.floor(t * sr), KIND_RHODES, v3 + 12, baseVel * 0.68, 0.68);
            }
        } else if (gesture === GESTURE_NOCTURNE_DYAD) {
            this.enqueuePendingNote(Math.floor(0.05 * sr), KIND_RHODES, v0, baseVel * 0.95, -0.32);
            this.enqueuePendingNote(Math.floor(0.14 * sr), KIND_RHODES, v2, baseVel * 0.88, -0.14);
            this.enqueuePendingNote(Math.floor(1.48 * sr), KIND_RHODES, v1 + 12, baseVel * 0.72, 0.34);
            this.enqueuePendingNote(Math.floor(1.76 * sr), KIND_RHODES, v3 + 12, baseVel * 0.62, 0.52);
        } else {
            this.enqueuePendingNote(Math.floor(0.05 * sr), KIND_RHODES, v0, baseVel * 0.92, -0.55);
            this.enqueuePendingNote(Math.floor(0.28 * sr), KIND_RHODES, v3, baseVel * 0.86, 0.55);
            this.enqueuePendingNote(Math.floor(0.62 * sr), KIND_RHODES, v1 + 12, baseVel * 0.70, -0.22);
            this.enqueuePendingNote(Math.floor(0.98 * sr), KIND_RHODES, v2 + 12, baseVel * 0.64, 0.26);
        }
    }

    scheduleBellMotif(energy) {
        const sr = this.sampleRate;
        const chordMask = chordToneMask(this.chordIdx);
        let count = 0;
        for (let i = 0; i < BELL_POOL.length; i++) {
            const m = BELL_POOL[i];
            if ((chordMask & (1 << (m % 12))) !== 0 && this.isConsonantWithActive(m)) {
                this.bellChoiceScratch[count++] = m;
            }
        }
        if (count === 0) return;

        if (count >= 3 && this.nextRngUnit() < 0.38 + 0.25 * energy) {
            const motifLen =
                energy > 0.65 && this.nextRngUnit() < 0.45
                    ? 4
                    : (this.nextRngUnit() < 0.60 ? 3 : 2);
            let idx = Math.floor(this.nextRngUnit() * count);
            const direction = idx >= Math.floor(count / 2) ? -1 : 1;
            let t = 0.0;
            const panStart = this.nextRngRange(-0.62, 0.62);
            const panStep = panStart > 0.0 ? -0.22 : 0.22;
            const baseVel = 0.078 * (0.76 + 0.32 * energy) * this.nextRngRange(0.94, 1.06);
            let velScale = 1.0;
            let prevMidi = -100;

            for (let i = 0; i < motifLen; i++) {
                const clampedIdx = Math.max(0, Math.min(count - 1, idx));
                let midi = this.bellChoiceScratch[clampedIdx];
                if (Math.abs(midi - prevMidi) === 1) {
                    const alt = clampedIdx + direction;
                    if (alt >= 0 && alt < count && Math.abs(this.bellChoiceScratch[alt] - prevMidi) > 1) {
                        midi = this.bellChoiceScratch[alt];
                    } else {
                        break;
                    }
                }
                prevMidi = midi;
                const vel = baseVel * velScale;
                const pan = clamp(panStart + i * panStep, -0.78, 0.78);
                if (i === 0) {
                    this.triggerNote(KIND_BELL, midi, vel, pan);
                } else {
                    this.enqueuePendingNote(Math.floor(t * sr), KIND_BELL, midi, vel, pan);
                }
                t += this.nextRngRange(0.30, 0.48);
                idx += direction * (i === 1 ? 2 : 1);
                velScale *= 0.76;
            }
        } else {
            const midi = this.bellChoiceScratch[Math.floor(this.nextRngUnit() * count)];
            const vel = 0.078 * (0.75 + 0.35 * energy) * this.nextRngRange(0.94, 1.06);
            const pan = this.nextRngRange(-0.72, 0.72);
            this.triggerNote(KIND_BELL, midi, vel, pan);
        }
    }

    enqueuePendingNote(delaySamples, kind, midi, vel, pan) {
        for (let i = 0; i < MAX_PENDING_NOTES; i++) {
            if (!this.pendActive[i]) {
                this.pendActive[i] = 1;
                this.pendSamplesLeft[i] = delaySamples;
                this.pendKind[i] = kind;
                this.pendMidi[i] = midi;
                this.pendVel[i] = vel;
                this.pendPan[i] = pan;
                return;
            }
        }
    }

    perlinRaw(x) {
        const i0 = Math.floor(x);
        const f = x - i0;
        const g0 = this.perlinGrads[i0 & 255];
        const g1 = this.perlinGrads[(i0 + 1) & 255];
        const u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
        return g0 * f * (1.0 - u) + g1 * (f - 1.0) * u;
    }

    nextRngUnit() {
        this.rngState = (this.rngState + 0x6d2b79f5) >>> 0;
        let t = Math.imul(this.rngState ^ (this.rngState >>> 15), 1 | this.rngState);
        t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296.0;
    }

    nextRngRange(min, max) {
        return min + (max - min) * this.nextRngUnit();
    }

    setPan(v, pan) {
        const angle = (clamp(pan, -1.0, 1.0) + 1.0) * (Math.PI * 0.25);
        v.panL = Math.cos(angle);
        v.panR = Math.sin(angle);
    }
}
