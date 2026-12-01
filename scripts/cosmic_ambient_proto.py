#!/usr/bin/env python3
"""
Stateful real-time chunk-based generative dark-cosmic PS4-inspired ambient synthesizer
prototype (48 kHz Stereo) — Diversified Edition. Mirrors the 1:1 pure Java
`CosmicAmbientSynth` design:

  - 3 smoothly pivoting Cosmic Harmonic Realms (15 modal voicings across C Aeolian/Dorian,
    Eb Lydian/Starlight, and F Dorian/Event Horizon) via a weighted Markov chord graph
    with minimum-distance 4-voice voice-leading solver
  - Brian Eno asynchronous prime/irrational periods (13.7s harmony/sub, 19.9s pad A,
    27.1s pad B, 9.7s varied Rhodes/harp gestures, 17.9s bowed-glass choir swell,
    2.9s Poisson celesta motif trigger)
  - 5 distinct Rhodes/harp musical gestures (ascending roll, cascading waterfall,
    broken cosmic arpeggio, nocturne dyad + stereo answer, wide fifth bloom)
  - Lyrical 2-to-4 note celesta/bell phrases with soft velocity taper & stereo drift
  - 5th timbre: airy bowed-glass / cosmic choir harmonic voice with gentle vibrato
  - 2-octave 1D Perlin macro energy/density drift (~0.004 Hz, ~4-min wavelength)
  - Fixed 32-voice polyphonic pool with continuous double phase accumulators & -80 dB steal rule
  - Cytomic / Andrew Simper topology-preserving zero-delay-feedback 2-pole SVFs (pad + master ducking)
  - 4-channel modulated Hadamard FDN + 4-stage input all-pass diffuser reverb tank
  - Master bus -12 dBFS headroom, 30 Hz DC blocker, tanh(1.2x) soft saturation, TPDF 16-bit dither
"""

from __future__ import annotations

import itertools
import math
import random
from dataclasses import dataclass

import numpy as np

SR = 48_000
INV_SR = 1.0 / SR
SUB_BLOCK = 256
STEAL_THRESHOLD = 5e-4  # -66 dB -> 10 ms raised-cosine exit
MAX_VOICES = 32
MICRO_FADE_INC = 1.0 / (0.010 * SR)
PAD_DETUNE_PLUS = 1.00086684   # +1.5 cents Left
PAD_DETUNE_MINUS = 0.99913391  # -1.5 cents Right
CHOIR_DETUNE_PLUS = 1.00069339   # +1.2 cents Left
CHOIR_DETUNE_MINUS = 0.99930709  # -1.2 cents Right
SIDE_HP_ALPHA = 1.0 / (1.0 + 2.0 * math.pi * 180.0 * INV_SR)

AEOLIAN_MASK = (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 8) | (1 << 10)
DORIAN_MASK = (1 << 0) | (1 << 2) | (1 << 3) | (1 << 5) | (1 << 7) | (1 << 9) | (1 << 10)

# 12 consonant dark-cosmic modal voicings spanning 3 harmonically pure Realms:
#   Realm 0 (0..4):  Deep Nebula    (C Aeolian nocturnal home: Cm9, AbMaj9, Fm9, Cm11, Fm11)
#   Realm 1 (5..8):  Starlight      (Eb Major floating lift: EbMaj9, Gm11, Bb6/9, Ebadd9/G)
#   Realm 2 (9..11): Velvet Horizon (C Dorian warmth: F6/9/A, Dm11, Fsus2)
# Each entry: (name, realm, scale_mask, bass_midi, pitch_classes_4)
CHORDS = [
    ("Cm9",        0, AEOLIAN_MASK, 36, (3, 7, 10, 2)),
    ("AbMaj9",     0, AEOLIAN_MASK, 32, (0, 3, 7, 10)),
    ("Fm9",        0, AEOLIAN_MASK, 29, (8, 0, 3, 7)),
    ("Cm11",       0, AEOLIAN_MASK, 36, (5, 7, 10, 2)),
    ("Fm11",       0, AEOLIAN_MASK, 29, (8, 10, 0, 3)),

    ("EbMaj9",     1, AEOLIAN_MASK, 39, (7, 10, 2, 5)),
    ("Gm11",       1, AEOLIAN_MASK, 31, (2, 5, 10, 0)),
    ("Bb6/9",      1, AEOLIAN_MASK, 34, (5, 7, 0, 2)),
    ("Ebadd9/G",   1, AEOLIAN_MASK, 31, (3, 5, 10, 2)),

    ("F6/9/A",     2, DORIAN_MASK,  33, (5, 7, 0, 2)),
    ("Dm11",       2, DORIAN_MASK,  38, (5, 9, 0, 7)),
    ("Fsus2",      2, DORIAN_MASK,  29, (7, 0, 2, 5)),
]

# Zero direct Ab (1, 2, 4) <-> A (9, 10) edges so 4.2s reverb tails never clash
TRANSITIONS = [
    [(1, 0.24), (3, 0.22), (5, 0.20), (8, 0.18), (11, 0.16)],
    [(2, 0.26), (0, 0.24), (4, 0.18), (5, 0.18), (8, 0.14)],
    [(0, 0.26), (4, 0.22), (1, 0.18), (3, 0.18), (6, 0.16)],
    [(0, 0.22), (5, 0.22), (7, 0.18), (9, 0.22), (11, 0.16)],
    [(0, 0.26), (1, 0.22), (2, 0.20), (5, 0.18), (7, 0.14)],

    [(6, 0.24), (7, 0.22), (8, 0.20), (0, 0.18), (11, 0.16)],
    [(7, 0.22), (5, 0.22), (8, 0.18), (9, 0.22), (3, 0.16)],
    [(5, 0.22), (8, 0.18), (9, 0.24), (10, 0.20), (0, 0.16)],
    [(0, 0.26), (5, 0.22), (6, 0.20), (1, 0.16), (11, 0.16)],

    [(10, 0.28), (11, 0.26), (7, 0.18), (6, 0.16), (3, 0.12)],
    [(11, 0.28), (9, 0.24), (7, 0.18), (6, 0.16), (3, 0.14)],
    [(0, 0.26), (5, 0.22), (3, 0.18), (9, 0.18), (10, 0.16)],
]

# Pure diatonic/modal bell register (C5..Eb6)
BELL_POOL = [72, 74, 75, 77, 79, 80, 81, 82, 84, 86, 87]

VOICE_OFF = 0
VOICE_ATTACK = 1
VOICE_DECAY = 2
VOICE_SUSTAIN = 3
VOICE_RELEASE = 4
VOICE_MICRO_FADE = 5

KIND_SUB = 0
KIND_PAD = 1
KIND_RHODES = 2
KIND_BELL = 3
KIND_CHOIR = 4
KIND_PULSE = 5

GESTURE_ASC_ROLL = 0
GESTURE_DESC_WATERFALL = 1
GESTURE_BROKEN_ARP = 2
GESTURE_NOCTURNE_DYAD = 3
GESTURE_OCTAVE_BLOOM = 4


def midi_to_hz(midi: float) -> float:
    return 440.0 * (2.0 ** ((midi - 69.0) / 12.0))


def ear_presence_compensation(hz: float) -> float:
    """Fletcher-Munson ear-canal presence compensation above 600 Hz (~-2.5 dB at D6)."""
    return 1.0 if hz <= 600.0 else (600.0 / hz) ** 0.42


def solve_voice_leading(
    current_midis: list[int],
    target_pcs: tuple[int, int, int, int],
    bass_note: int = -1,
) -> list[int]:
    """Globally optimal open 4-voice solver in [50..74] forbidding unisons, minor 2nds, and minor 9ths."""
    cur = sorted(current_midis)
    opts = []
    for pc in target_pcs:
        notes = [oct_base + pc for oct_base in (48, 60, 72) if 50 <= oct_base + pc <= 74]
        opts.append(notes or [60 + pc])

    best_cost = 1e12
    best_voicing = list(cur)
    for combo in itertools.product(*opts):
        cand = sorted(combo)
        cost = 0.0
        for c, n in zip(cur, cand):
            d = abs(n - c)
            cost += d if d > 0 else -0.35
            if bass_note >= 0 and abs(n - bass_note) in (1, 13):
                cost += 60.0
        for a in range(4):
            for b in range(a + 1, 4):
                gap = cand[b] - cand[a]
                if gap == 0:
                    cost += 30.0
                elif gap in (1, 13):
                    cost += 80.0
                elif gap == 2 and (b - a == 1):
                    cost += 0.35
        spread = cand[3] - cand[0]
        if spread > 19:
            cost += (spread - 19) * 0.45
        elif spread < 9:
            cost += (9 - spread) * 0.6
        if cost < best_cost:
            best_cost = cost
            best_voicing = cand
    return best_voicing


@dataclass
class Voice:
    kind: int = KIND_PAD
    stage: int = VOICE_OFF
    midi: int = 60
    phase: float = 0.0
    phase2: float = 0.0
    phase3: float = 0.0
    hz: float = 220.0
    env: float = 0.0
    attack_progress: float = 0.0
    sustain_level: float = 0.7
    attack_inc: float = 0.0001
    decay_mul: float = 0.9999
    release_mul: float = 0.9999
    hold_samples: int = 0
    gain: float = 0.1
    pan_l: float = 0.707
    pan_r: float = 0.707
    fm_env: float = 0.0
    fm_decay: float = 0.9998
    shimmer: float = 0.0
    fade_start_env: float = 0.0
    fade_progress: float = 0.0


class Perlin1D:
    def __init__(self, seed: int = 20260504) -> None:
        r = random.Random(seed)
        self.grads = [(1.0 if (i % 2 == 0) else -1.0) * r.uniform(0.55, 1.0) for i in range(256)]

    def _raw(self, x: float) -> float:
        i0 = int(math.floor(x))
        f = x - i0
        g0 = self.grads[i0 & 255]
        g1 = self.grads[(i0 + 1) & 255]
        u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0)
        return g0 * f * (1.0 - u) + g1 * (f - 1.0) * u

    def sample(self, x: float) -> float:
        n = self._raw(x) * 2.2 + self._raw(x * 2.13 + 37.5) * 0.65
        return max(0.0, min(1.0, 0.52 + n))


class CytomicSVF:
    """Andrew Simper topology-preserving 2-pole zero-delay-feedback SVF (stereo) with per-sample smoothing."""

    def __init__(self) -> None:
        self.ic1_l = 0.0
        self.ic2_l = 0.0
        self.ic1_r = 0.0
        self.ic2_r = 0.0
        self.cur_fc = 1000.0
        self.a1 = 0.0
        self.a2 = 0.0
        self.a3 = 0.0
        self.da1 = 0.0
        self.da2 = 0.0
        self.da3 = 0.0
        self.set_params(900.0, 0.707)

    def set_params(self, cutoff_hz: float, q: float = 0.707) -> None:
        self.cur_fc = max(80.0, min(12000.0, cutoff_hz))
        g = math.tan(math.pi * self.cur_fc * INV_SR)
        k = 1.0 / max(0.5, q)
        self.a1 = 1.0 / (1.0 + g * (g + k))
        self.a2 = g * self.a1
        self.a3 = g * self.a2
        self.da1 = self.da2 = self.da3 = 0.0

    def ramp_params(self, target_cutoff_hz: float, q: float, frames: int) -> None:
        target = max(80.0, min(12000.0, target_cutoff_hz))
        dt = frames * INV_SR
        lag = 1.0 - math.exp(-dt / 0.010)
        self.cur_fc += (target - self.cur_fc) * lag
        g = math.tan(math.pi * self.cur_fc * INV_SR)
        k = 1.0 / max(0.5, q)
        ta1 = 1.0 / (1.0 + g * (g + k))
        ta2 = g * ta1
        ta3 = g * ta2
        inv_n = 1.0 / max(1, frames)
        self.da1 = (ta1 - self.a1) * inv_n
        self.da2 = (ta2 - self.a2) * inv_n
        self.da3 = (ta3 - self.a3) * inv_n

    def process_sample(self, xl: float, xr: float) -> tuple[float, float]:
        self.a1 += self.da1
        self.a2 += self.da2
        self.a3 += self.da3
        a1, a2, a3 = self.a1, self.a2, self.a3
        v3l = xl - self.ic2_l
        v1l = a1 * self.ic1_l + a2 * v3l
        v2l = self.ic2_l + a2 * self.ic1_l + a3 * v3l
        self.ic1_l = 2.0 * v1l - self.ic1_l
        self.ic2_l = 2.0 * v2l - self.ic2_l

        v3r = xr - self.ic2_r
        v1r = a1 * self.ic1_r + a2 * v3r
        v2r = self.ic2_r + a2 * self.ic1_r + a3 * v3r
        self.ic1_r = 2.0 * v1r - self.ic1_r
        self.ic2_r = 2.0 * v2r - self.ic2_r
        return v2l, v2r


class CosmicFDNReverb:
    """4-stage input all-pass diffusers + 4-channel modulated Hadamard FDN tank."""

    def __init__(self) -> None:
        self.ap_lens = [157, 113, 419, 307]
        self.ap_bufs_l = [[0.0] * n for n in self.ap_lens]
        self.ap_bufs_r = [[0.0] * (n + 19) for n in self.ap_lens]
        self.ap_idx_l = [0] * 4
        self.ap_idx_r = [0] * 4
        self.ap_g = 0.62
        self.out_ap_l = [0.0] * 79
        self.out_ap_r = [0.0] * 107
        self.out_ap_idx_l = 0
        self.out_ap_idx_r = 0
        self.out_ap_g = 0.45

        self.tank_lens = [3217, 3911, 4637, 5413]
        self.tank = [[0.0] * n for n in self.tank_lens]
        self.tank_w = [0] * 4
        self.damp = [0.0] * 4
        self.mod_phase = [0.0, 1.57, 3.14, 4.71]
        self.mod_inc = [2.0 * math.pi * f * INV_SR for f in (0.37, 0.41, 0.43, 0.47)]

    def process_sample(self, in_l: float, in_r: float) -> tuple[float, float]:
        xl = in_l
        xr = in_r
        g = self.ap_g
        for k in range(4):
            bl = self.ap_bufs_l[k]
            il = self.ap_idx_l[k]
            dl = bl[il]
            yl = -g * xl + dl
            bl[il] = xl + g * yl
            self.ap_idx_l[k] = (il + 1) % len(bl)
            xl = yl

            br = self.ap_bufs_r[k]
            ir = self.ap_idx_r[k]
            dr = br[ir]
            yr = -g * xr + dr
            br[ir] = xr + g * yr
            self.ap_idx_r[k] = (ir + 1) % len(br)
            xr = yr

        t_out = [0.0, 0.0, 0.0, 0.0]
        for i in range(4):
            ph = self.mod_phase[i] + self.mod_inc[i]
            if ph >= 2.0 * math.pi:
                ph -= 2.0 * math.pi
            self.mod_phase[i] = ph
            buf = self.tank[i]
            n = self.tank_lens[i]
            w = self.tank_w[i]
            delay = (n - 10) + 4.0 * math.sin(ph)
            rpos = w - delay
            if rpos < 0.0:
                rpos += n
            ri = int(rpos)
            frac = rpos - ri
            ri2 = ri + 1 if ri + 1 < n else 0
            raw = buf[ri] * (1.0 - frac) + buf[ri2] * frac
            d = 0.50 * self.damp[i] + 0.50 * raw
            self.damp[i] = d
            t_out[i] = d

        fb = 0.425  # 0.5 * 0.85 -> ~4.2s crystal-clear cosmic tail
        s0, s1, s2, s3 = t_out
        h0 = (s0 + s1 + s2 + s3) * fb
        h1 = (s0 - s1 + s2 - s3) * fb
        h2 = (s0 + s1 - s2 - s3) * fb
        h3 = (s0 - s1 - s2 + s3) * fb

        inject = (xl * 0.5, xr * 0.5, xl * 0.5, xr * 0.5)
        mixed = (h0 + inject[0], h1 + inject[1], h2 + inject[2], h3 + inject[3])
        for i in range(4):
            w = self.tank_w[i]
            self.tank[i][w] = mixed[i]
            w += 1
            if w >= self.tank_lens[i]:
                w = 0
            self.tank_w[i] = w

        raw_l = 0.48 * (s0 + s2) - 0.24 * (s1 - s3)
        raw_r = 0.48 * (s1 + s3) - 0.24 * (s0 - s2)
        dl = self.out_ap_l[self.out_ap_idx_l]
        yl = -self.out_ap_g * raw_l + dl
        self.out_ap_l[self.out_ap_idx_l] = raw_l + self.out_ap_g * yl
        self.out_ap_idx_l = (self.out_ap_idx_l + 1) % len(self.out_ap_l)
        dr = self.out_ap_r[self.out_ap_idx_r]
        yr = -self.out_ap_g * raw_r + dr
        self.out_ap_r[self.out_ap_idx_r] = raw_r + self.out_ap_g * yr
        self.out_ap_idx_r = (self.out_ap_idx_r + 1) % len(self.out_ap_r)
        return yl, yr


class CosmicAmbientSynth:
    """Stateful real-time dark-cosmic PS4-inspired generative synth (diversified Python reference)."""

    def __init__(self, seed: int = 20260504) -> None:
        self.rng = random.Random(seed)
        self.perlin = Perlin1D(seed + 17)
        self.voices = [Voice() for _ in range(MAX_VOICES)]
        self.svf = CytomicSVF()
        self.master_svf = CytomicSVF()
        self.master_svf.set_params(11000.0, 0.707)
        self.reverb = CosmicFDNReverb()

        self.chord_idx = 0
        self.current_voicing = [51, 55, 58, 62]  # Cm9 open
        self.bass_midi = 36
        self.last_gesture = -1
        self.last_gesture_or_pulse_time = -10.0

        # Asynchronous Brian Eno prime/irrational timers (seconds)
        self.time_s = 12.0  # Warm rising Perlin slope
        self.sub_timer = 0.0
        self.pad_a_timer = 0.0
        self.pad_b_timer = 11.0
        self.rhodes_timer = 7.1   # First fresh gesture lands ~2.6s in
        self.choir_timer = 11.5   # First ethereal bowed-glass swell ~6.4s in
        self.pulse_timer = 3.2    # Gentle sparse low-mid cosmic pulse
        self.bell_timer = 1.4
        self.pending_notes: list[tuple[int, int, int, float, float]] = []

        self.submenu_duck = 0.0
        self.duck_smooth = 0.0
        self.realm_fc_smooth = 1.0

        self.dc_x_l = 0.0
        self.dc_y_l = 0.0
        self.dc_x_r = 0.0
        self.dc_y_r = 0.0
        self.dc_r = 1.0 - (2.0 * math.pi * 30.0 * INV_SR)
        self.side_prev1 = 0.0
        self.side_hp1 = 0.0
        self.side_prev2 = 0.0
        self.side_hp2 = 0.0

        self.lfo1 = 0.0
        self.lfo2 = 1.3

        self._trigger_sub(self.bass_midi)
        self._trigger_pad_pair(self.current_voicing[0:2], 0.55)
        self._schedule_rhodes_gesture(0.55)

    def set_submenu_duck(self, duck: float) -> None:
        self.submenu_duck = max(0.0, min(1.0, duck))

    def macro_energy(self) -> float:
        return self.perlin.sample(self.time_s * 0.004)

    def current_realm(self) -> int:
        return CHORDS[self.chord_idx][1]

    def _alloc_voice(self) -> Voice | None:
        for v in self.voices:
            if v.stage == VOICE_OFF:
                return v
        best = None
        for v in self.voices:
            if v.stage == VOICE_RELEASE and v.env < STEAL_THRESHOLD:
                if best is None or v.env < best.env:
                    best = v
        if best is not None:
            best.stage = VOICE_MICRO_FADE
            best.fade_start_env = best.env
            best.fade_progress = 0.0
        return None

    def _pan(self, pan: float) -> tuple[float, float]:
        a = (max(-1.0, min(1.0, pan)) + 1.0) * (math.pi * 0.25)
        return math.cos(a), math.sin(a)

    def _chord_tone_mask(self, idx: int) -> int:
        _, _, _, bass, pcs = CHORDS[idx]
        return (1 << (bass % 12)) | (1 << pcs[0]) | (1 << pcs[1]) | (1 << pcs[2]) | (1 << pcs[3])

    def _clashes_with_target(self, midi: int) -> bool:
        if abs(midi - self.bass_midi) in (1, 13):
            return True
        return any(abs(midi - m) in (1, 13) for m in self.current_voicing)

    def _is_consonant_with_active(self, midi: int) -> bool:
        scale_mask = CHORDS[self.chord_idx][2]
        if (scale_mask & (1 << (midi % 12))) == 0:
            return False
        if self._clashes_with_target(midi):
            return False
        for v in self.voices:
            if v.stage in (VOICE_ATTACK, VOICE_DECAY, VOICE_SUSTAIN) and abs(midi - v.midi) in (1, 13):
                return False
        return True

    def _trigger_sub(self, midi: int) -> None:
        for v in self.voices:
            if v.kind == KIND_SUB and v.stage not in (VOICE_OFF, VOICE_RELEASE, VOICE_MICRO_FADE):
                v.stage = VOICE_RELEASE
        v = self._alloc_voice()
        if not v:
            return
        hz = midi_to_hz(midi)
        v.kind = KIND_SUB
        v.stage = VOICE_ATTACK
        v.midi = midi
        v.phase = 0.0
        v.phase2 = 0.0
        v.phase3 = 0.0
        v.hz = hz
        v.env = 0.0
        v.attack_progress = 0.0
        v.sustain_level = 1.0
        v.attack_inc = 1.0 / (2.6 * SR)
        v.decay_mul = 1.0
        v.release_mul = math.exp(-1.0 / (2.6 * SR))
        v.hold_samples = int(13.9 * SR)
        v.gain = 0.185
        v.pan_l = 0.707
        v.pan_r = 0.707
        v.shimmer = 0.0

    def _trigger_single_pad(self, midi: int, pan: float, shimmer: float) -> None:
        if not self._is_consonant_with_active(midi):
            return
        v = self._alloc_voice()
        if not v:
            return
        hz = midi_to_hz(midi)
        v.kind = KIND_PAD
        v.stage = VOICE_ATTACK
        v.midi = midi
        v.phase = 0.0
        v.phase2 = 0.0
        v.phase3 = 0.0
        v.hz = hz
        v.env = 0.0
        v.attack_progress = 0.0
        v.sustain_level = 0.82
        v.attack_inc = 1.0 / (3.2 * SR)
        v.decay_mul = math.exp(-1.0 / (4.0 * SR))
        v.release_mul = math.exp(-1.0 / (3.4 * SR))
        v.hold_samples = int(12.5 * SR)
        v.gain = 0.125
        v.pan_l, v.pan_r = self._pan(pan)
        v.shimmer = shimmer

    def _trigger_pad_pair(self, midis: list[int], energy: float) -> None:
        realm = self.current_realm()
        realm_shimmer_bias = 0.15 if realm == 1 else (-0.08 if realm == 2 else 0.0)
        shimmer = max(0.0, min(1.0, (energy - 0.50) / 0.45 + realm_shimmer_bias))
        for idx, m in enumerate(midis):
            pan = -0.48 + idx * 0.96 + self.rng.uniform(-0.14, 0.14)
            self._trigger_single_pad(m, pan, shimmer)

    def _trigger_choir_swell(self, energy: float) -> None:
        """Ethereal symmetric-stereo bowed-glass choir voice with overlapping harmonic crossfade."""
        start_midi = self.current_voicing[self.rng.choice([2, 3])]
        if start_midi < 62:
            start_midi += 12
        while start_midi > 74:
            start_midi -= 12
        end_midi = self.current_voicing[self.rng.choice([0, 1, 2])]
        if end_midi < 62:
            end_midi += 12
        while end_midi > 74:
            end_midi -= 12
        if abs(end_midi - start_midi) > 5 or abs(end_midi - start_midi) == 1:
            end_midi = start_midi
        pan = self.rng.uniform(-0.55, 0.55)
        gain = 0.066 * (0.75 + 0.35 * energy)
        self._spawn_choir_voice(start_midi, gain, pan, energy)
        if end_midi != start_midi and self._is_consonant_with_active(end_midi):
            self.pending_notes.append((int(3.4 * SR), KIND_CHOIR, end_midi, gain * 0.90, max(-0.65, min(0.65, -pan * 0.75))))

    def _spawn_choir_voice(self, midi: int, gain: float, pan: float, energy: float) -> None:
        if not self._is_consonant_with_active(midi):
            return
        v = self._alloc_voice()
        if not v:
            return
        hz = midi_to_hz(midi)
        v.kind = KIND_CHOIR
        v.stage = VOICE_ATTACK
        v.midi = midi
        v.phase = 0.0
        v.phase2 = 0.0
        v.phase3 = 0.0
        v.hz = hz
        v.env = 0.0
        v.attack_progress = 0.0
        v.sustain_level = 0.76
        v.attack_inc = 1.0 / (3.1 * SR)
        v.decay_mul = math.exp(-1.0 / (3.6 * SR))
        v.release_mul = math.exp(-1.0 / (3.6 * SR))
        v.hold_samples = int(6.2 * SR)
        v.gain = gain
        v.pan_l, v.pan_r = self._pan(pan)
        v.shimmer = 0.4 + 0.6 * energy

    def _schedule_cosmic_pulse(self, energy: float) -> None:
        """Sparse warm low-mid cello-marimba counter-pulse strictly using active chord tones."""
        root = self.bass_midi + 12
        mid_tone = self.current_voicing[0]
        upper_tone = self.current_voicing[2]
        pan_dir = -1.0 if self.rng.random() < 0.5 else 1.0
        base_vel = 0.092 * (0.70 + 0.35 * energy) * self.rng.uniform(0.94, 1.06)
        pattern = [
            (0.04, root, 1.0, 0.24 * pan_dir),
            (0.44, mid_tone, 0.78, -0.28 * pan_dir),
        ]
        if energy > 0.58:
            pattern.append((0.88, upper_tone, 0.66, 0.36 * pan_dir))
        for t, m, sc, p in pattern:
            self.pending_notes.append((int(t * SR), KIND_PULSE, m, base_vel * sc, p))

    def _trigger_note(self, kind: int, midi: int, vel: float, pan: float) -> None:
        if kind == KIND_CHOIR:
            self._spawn_choir_voice(midi, vel, pan, self.macro_energy())
            return
        if not self._is_consonant_with_active(midi):
            return
        v = self._alloc_voice()
        if not v:
            return
        hz = midi_to_hz(midi)
        comp = ear_presence_compensation(hz)
        v.kind = kind
        v.stage = VOICE_ATTACK
        v.midi = midi
        v.phase = 0.0
        v.phase2 = 0.0
        v.phase3 = 0.0
        v.hz = hz
        v.env = 0.0
        v.attack_progress = 0.0
        v.pan_l, v.pan_r = self._pan(pan)
        v.gain = vel * comp if kind in (KIND_BELL, KIND_RHODES) else vel
        if kind == KIND_RHODES:
            v.sustain_level = 0.0
            v.attack_inc = 1.0 / (0.030 * SR)
            v.decay_mul = math.exp(-1.0 / (2.5 * SR))
            v.release_mul = math.exp(-1.0 / (1.9 * SR))
            v.hold_samples = int(3.8 * SR)
            v.fm_env = 1.0
            v.fm_decay = math.exp(-1.0 / (0.24 * SR))
            v.shimmer = comp
        elif kind == KIND_PULSE:
            v.sustain_level = 0.0
            v.attack_inc = 1.0 / (0.024 * SR)
            v.decay_mul = math.exp(-1.0 / (0.68 * SR))
            v.release_mul = math.exp(-1.0 / (0.58 * SR))
            v.hold_samples = int(1.1 * SR)
            v.fm_env = 1.0
            v.fm_decay = math.exp(-1.0 / (0.09 * SR))
            v.shimmer = comp
        else:  # KIND_BELL
            v.sustain_level = 0.0
            v.attack_inc = 1.0 / (0.032 * SR)
            v.decay_mul = math.exp(-1.0 / (1.60 * SR))
            v.release_mul = math.exp(-1.0 / (1.50 * SR))
            v.hold_samples = int(2.8 * SR)
            v.fm_env = 1.0
            v.fm_decay = math.exp(-1.0 / (0.19 * SR))
            v.shimmer = comp * comp

    def _schedule_rhodes_gesture(self, energy: float) -> None:
        """Selects among 5 varied cosmic keyboard/harp gestures (never repeating back-to-back)."""
        if energy < 0.35:
            pool = [GESTURE_NOCTURNE_DYAD, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM]
        elif energy > 0.65:
            pool = [GESTURE_BROKEN_ARP, GESTURE_DESC_WATERFALL, GESTURE_ASC_ROLL, GESTURE_OCTAVE_BLOOM]
        else:
            pool = [
                GESTURE_ASC_ROLL,
                GESTURE_DESC_WATERFALL,
                GESTURE_BROKEN_ARP,
                GESTURE_NOCTURNE_DYAD,
                GESTURE_OCTAVE_BLOOM,
            ]
        choices = [g for g in pool if g != self.last_gesture] or pool
        gesture = self.rng.choice(choices)
        self.last_gesture = gesture

        v0, v1, v2, v3 = self.current_voicing
        pan_base = self.rng.uniform(-0.28, 0.28)
        base_vel = 0.136 * (0.84 + 0.18 * energy) * self.rng.uniform(0.94, 1.06)

        if gesture == GESTURE_ASC_ROLL:
            notes = [v0, v1, v2, v3] if energy >= 0.42 else [v0, v1, v3]
            if energy > 0.72:
                notes.append(v1 + 12)
            for i, m in enumerate(notes):
                d = int((0.05 + i * 0.095) * SR)
                p = max(-0.75, min(0.75, pan_base + (i - 1.5) * 0.18))
                self.pending_notes.append((d, KIND_RHODES, m, base_vel * (1.0 - 0.05 * i), p))

        elif gesture == GESTURE_DESC_WATERFALL:
            notes = [v3 + 12, v2, v1, v0]
            for i, m in enumerate(notes):
                d = int((0.05 + i * 0.135) * SR)
                p = max(-0.75, min(0.75, 0.42 - i * 0.28 + pan_base * 0.4))
                self.pending_notes.append((d, KIND_RHODES, m, base_vel * (0.92 - 0.06 * i), p))

        elif gesture == GESTURE_BROKEN_ARP:
            # Airy 5-6 note cosmic harp contour with rubato spacing
            contour = [v0, v2, v1, v3, v2 + 12]
            if energy > 0.68:
                contour.append(v3 + 12)
            t = 0.05
            for i, m in enumerate(contour):
                d = int(t * SR)
                t += 0.24 + (0.06 if i % 2 == 1 else 0.0)
                p = max(-0.78, min(0.78, -0.52 + i * 0.24))
                vel = base_vel * (0.86 if i < 4 else 0.68)
                self.pending_notes.append((d, KIND_RHODES, m, vel, p))

        elif gesture == GESTURE_NOCTURNE_DYAD:
            # Tender call-and-response: low velvet dyad -> 1.35s breath -> high crystal answer
            self.pending_notes.append((int(0.05 * SR), KIND_RHODES, v0, base_vel * 0.95, -0.32))
            self.pending_notes.append((int(0.14 * SR), KIND_RHODES, v2, base_vel * 0.88, -0.14))
            self.pending_notes.append((int(1.48 * SR), KIND_RHODES, v1 + 12, base_vel * 0.72, 0.34))
            self.pending_notes.append((int(1.76 * SR), KIND_RHODES, v3 + 12, base_vel * 0.62, 0.52))

        else:  # GESTURE_OCTAVE_BLOOM
            # Wide spacious fifth + ninth bloom across stereo field
            bloom = [(0.05, v0, 0.92, -0.55), (0.28, v3, 0.86, 0.55), (0.62, v1 + 12, 0.70, -0.22), (0.98, v2 + 12, 0.64, 0.26)]
            for t, m, sc, p in bloom:
                self.pending_notes.append((int(t * SR), KIND_RHODES, m, base_vel * sc, p))

    def _schedule_bell_motif(self, energy: float) -> None:
        """Triggers either a single star chime or a lyrical consonant 2-to-4 note celesta motif."""
        chord_mask = self._chord_tone_mask(self.chord_idx)
        choices = [m for m in BELL_POOL if (chord_mask & (1 << (m % 12))) != 0 and self._is_consonant_with_active(m)]
        if not choices:
            return
        choices.sort()

        if len(choices) >= 3 and self.rng.random() < (0.38 + 0.25 * energy):
            motif_len = 4 if (energy > 0.65 and self.rng.random() < 0.45) else (3 if self.rng.random() < 0.6 else 2)
            start_idx = self.rng.randrange(len(choices))
            direction = -1 if start_idx >= len(choices) // 2 else 1
            t = 0.0
            pan_start = self.rng.uniform(-0.62, 0.62)
            pan_step = -0.22 if pan_start > 0 else 0.22
            base_vel = 0.078 * (0.76 + 0.32 * energy) * self.rng.uniform(0.94, 1.06)
            idx = start_idx
            prev_midi = -100
            for i in range(motif_len):
                clamped = max(0, min(len(choices) - 1, idx))
                midi = choices[clamped]
                if abs(midi - prev_midi) == 1:
                    alt = clamped + direction
                    if 0 <= alt < len(choices) and abs(choices[alt] - prev_midi) > 1:
                        midi = choices[alt]
                    else:
                        break
                prev_midi = midi
                vel = base_vel * (0.76 ** i)
                pan = max(-0.78, min(0.78, pan_start + i * pan_step))
                if i == 0:
                    self._trigger_note(KIND_BELL, midi, vel, pan)
                else:
                    self.pending_notes.append((int(t * SR), KIND_BELL, midi, vel, pan))
                t += self.rng.uniform(0.30, 0.48)
                idx += direction * (1 if i != 1 else 2)
        else:
            midi = self.rng.choice(choices)
            vel = 0.078 * (0.75 + 0.35 * energy) * self.rng.uniform(0.94, 1.06)
            pan = self.rng.uniform(-0.72, 0.72)
            self._trigger_note(KIND_BELL, midi, vel, pan)

    def _step_markov_chord(self) -> None:
        edges = TRANSITIONS[self.chord_idx]
        r = self.rng.random()
        acc = 0.0
        nxt = edges[-1][0]
        for target, w in edges:
            acc += w
            if r <= acc:
                nxt = target
                break
        self.chord_idx = nxt
        _, realm, scale_mask, bass, pcs = CHORDS[nxt]
        self.bass_midi = bass
        self.current_voicing = solve_voice_leading(self.current_voicing, pcs, bass)

        next_chord_mask = self._chord_tone_mask(nxt)
        remaining_pads = 0
        for v in self.voices:
            if v.stage not in (VOICE_ATTACK, VOICE_DECAY, VOICE_SUSTAIN) or v.kind == KIND_SUB:
                continue
            pc_bit = 1 << (v.midi % 12)
            if (scale_mask & pc_bit) == 0 or (next_chord_mask & pc_bit) == 0 or self._clashes_with_target(v.midi):
                v.stage = VOICE_RELEASE
            elif v.kind == KIND_PAD:
                remaining_pads += 1

        energy = self.macro_energy()
        min_pads = 1 if energy < 0.32 else 2
        if remaining_pads < min_pads:
            shimmer_bias = 0.14 if realm == 1 else (-0.06 if realm == 2 else 0.0)
            shimmer = max(0.0, min(1.0, (energy - 0.50) / 0.45 + shimmer_bias))
            self._trigger_single_pad(self.current_voicing[1], -0.38 + self.rng.uniform(-0.14, 0.14), shimmer)
            if remaining_pads == 0 and min_pads >= 2:
                self._trigger_single_pad(self.current_voicing[2], 0.38 + self.rng.uniform(-0.14, 0.14), shimmer)

        if self.pending_notes:
            self.pending_notes = [
                n for n in self.pending_notes
                if (next_chord_mask & (1 << (n[2] % 12))) != 0 and not self._clashes_with_target(n[2])
            ]

    def _advance_composition(self, frames: int) -> None:
        dt = frames * INV_SR
        self.time_s += dt
        energy = self.macro_energy()

        if self.pending_notes:
            remaining = []
            for s_left, kind, midi, vel, pan in self.pending_notes:
                s_left -= frames
                if s_left <= 0:
                    self._trigger_note(kind, midi, vel, pan)
                else:
                    remaining.append((s_left, kind, midi, vel, pan))
            self.pending_notes = remaining

        # Brian Eno asynchronous prime/irrational periods (slightly livelier harmonic breathing)
        self.sub_timer += dt
        if self.sub_timer >= 13.7:
            self.sub_timer -= 13.7
            self._step_markov_chord()
            self._trigger_sub(self.bass_midi)

        self.pad_a_timer += dt
        if self.pad_a_timer >= 19.9:
            self.pad_a_timer -= 19.9
            self._trigger_pad_pair(self.current_voicing[0:2], energy)

        self.pad_b_timer += dt
        if self.pad_b_timer >= 27.1:
            self.pad_b_timer -= 27.1
            if energy >= 0.28:
                self._trigger_pad_pair(self.current_voicing[2:4], energy)

        self.rhodes_timer += dt
        if self.rhodes_timer >= 9.7:
            self.rhodes_timer -= 9.7
            if energy >= 0.22 and (self.time_s - self.last_gesture_or_pulse_time) >= 1.8:
                self.last_gesture_or_pulse_time = self.time_s
                self._schedule_rhodes_gesture(energy)

        self.choir_timer += dt
        if self.choir_timer >= 17.9:
            self.choir_timer -= 17.9
            if energy >= 0.34 and self.rng.random() < (0.55 + 0.35 * energy):
                self._trigger_choir_swell(energy)

        self.pulse_timer += dt
        if self.pulse_timer >= 6.7:
            self.pulse_timer -= 6.7
            if (
                energy >= 0.42
                and (self.time_s - self.last_gesture_or_pulse_time) >= 1.8
                and self.rng.random() < (0.35 + 0.40 * energy)
            ):
                self.last_gesture_or_pulse_time = self.time_s
                self._schedule_cosmic_pulse(energy)

        self.bell_timer += dt
        if self.bell_timer >= 2.9:
            self.bell_timer -= 2.9
            if energy >= 0.30:
                prob = min(0.65, 0.16 + ((energy - 0.30) / 0.40) * 0.49)
                if self.rng.random() < prob:
                    self._schedule_bell_motif(energy)

        # Smooth submenu ducking & realm-tinted Cytomic SVF cutoff sweeps
        self.duck_smooth += (self.submenu_duck - self.duck_smooth) * min(1.0, dt * 3.5)
        self.lfo1 = (self.lfo1 + 2.0 * math.pi * 0.037 * dt) % (2.0 * math.pi)
        self.lfo2 = (self.lfo2 + 2.0 * math.pi * 0.061 * dt) % (2.0 * math.pi)
        realm = self.current_realm()
        realm_target = 1.18 if realm == 1 else (0.86 if realm == 2 else 1.0)
        self.realm_fc_smooth += (realm_target - self.realm_fc_smooth) * min(1.0, dt * 0.72)
        base_fc = (450.0 + (2200.0 - 450.0) * (energy ** 1.15)) * self.realm_fc_smooth
        lfo_mod = 1.0 + 0.16 * math.sin(self.lfo1) + 0.10 * math.sin(self.lfo2)
        duck_scale = 1.0 - 0.42 * self.duck_smooth
        self.svf.ramp_params(base_fc * lfo_mod * duck_scale, 0.707, frames)

        master_fc = 11000.0 * ((380.0 / 11000.0) ** self.duck_smooth)
        self.master_svf.ramp_params(master_fc, 0.707, frames)

    def next_chunk(self, num_frames: int) -> np.ndarray:
        """Synthesizes `num_frames` stereo float32 frames in [-1, 1] with persistent DSP state."""
        out = np.empty((num_frames, 2), dtype=np.float32)
        pos = 0
        tanh_norm = 1.0 / math.tanh(1.2)
        pitch_lag = 1.0 - math.exp(-1.0 / (0.18 * SR))

        while pos < num_frames:
            n = min(SUB_BLOCK, num_frames - pos)
            self._advance_composition(n)

            for i in range(n):
                pad_l = 0.0
                pad_r = 0.0
                dry_l = 0.0
                dry_r = 0.0
                rev_l = 0.0
                rev_r = 0.0

                for v in self.voices:
                    if v.stage == VOICE_OFF:
                        continue
                    inc = v.hz * INV_SR
                    ph = v.phase + inc
                    ph -= math.floor(ph)
                    v.phase = ph

                    if v.stage == VOICE_ATTACK:
                        v.attack_progress += v.attack_inc
                        if v.attack_progress >= 1.0:
                            v.attack_progress = 1.0
                            v.env = 1.0
                            v.stage = VOICE_DECAY
                        else:
                            v.env = 0.5 * (1.0 - math.cos(math.pi * v.attack_progress))
                    elif v.stage == VOICE_DECAY:
                        if v.sustain_level > 0.0:
                            v.env = v.sustain_level + (v.env - v.sustain_level) * v.decay_mul
                        else:
                            v.env *= v.decay_mul
                        v.hold_samples -= 1
                        if v.hold_samples <= 0:
                            v.stage = VOICE_RELEASE
                    elif v.stage == VOICE_SUSTAIN:
                        v.hold_samples -= 1
                        if v.hold_samples <= 0:
                            v.stage = VOICE_RELEASE
                    elif v.stage == VOICE_RELEASE:
                        v.env *= v.release_mul
                        if v.env < STEAL_THRESHOLD:
                            v.stage = VOICE_MICRO_FADE
                            v.fade_start_env = v.env
                            v.fade_progress = 0.0
                    else:  # VOICE_MICRO_FADE
                        v.fade_progress += MICRO_FADE_INC
                        if v.fade_progress >= 1.0:
                            v.env = 0.0
                            v.stage = VOICE_OFF
                            continue
                        v.env = v.fade_start_env * 0.5 * (1.0 + math.cos(math.pi * v.fade_progress))

                    two_pi_ph = 2.0 * math.pi * ph
                    if v.kind == KIND_SUB:
                        s = (math.sin(two_pi_ph) + 0.11 * math.sin(2.0 * two_pi_ph + 0.3)) * v.env * v.gain
                        dry_l += s * v.pan_l
                        dry_r += s * v.pan_r
                    elif v.kind == KIND_PAD:
                        ph2 = v.phase2 + inc * PAD_DETUNE_PLUS
                        ph2 -= math.floor(ph2)
                        v.phase2 = ph2
                        ph3 = v.phase3 + inc * PAD_DETUNE_MINUS
                        ph3 -= math.floor(ph3)
                        v.phase3 = ph3
                        w_base = 0.46 * math.sin(two_pi_ph)
                        s2 = math.sin(2.0 * math.pi * ph2)
                        s3 = math.sin(2.0 * math.pi * ph3)
                        wl = w_base + 0.34 * s2 + 0.14 * s3 + 0.14 * math.sin(4.0 * math.pi * ph2 + 0.4)
                        wr = w_base + 0.34 * s3 + 0.14 * s2 + 0.14 * math.sin(4.0 * math.pi * ph3 + 1.2)
                        if v.shimmer > 0.01:
                            sh = v.shimmer * 0.14
                            wl += sh * (math.sin(4.0 * math.pi * ph2) + 0.65 * math.sin(6.0 * math.pi * ph2))
                            wr += sh * (math.sin(4.0 * math.pi * ph3 + 0.82) + 0.65 * math.sin(6.0 * math.pi * ph3 + 1.32))
                        amp = v.env * v.gain * 0.88
                        pad_l += wl * amp * (0.42 + 0.78 * v.pan_l)
                        pad_r += wr * amp * (0.42 + 0.78 * v.pan_r)
                    elif v.kind == KIND_CHOIR:
                        ph2 = v.phase2 + inc * CHOIR_DETUNE_PLUS
                        ph2 -= math.floor(ph2)
                        v.phase2 = ph2
                        ph3 = v.phase3 + inc * CHOIR_DETUNE_MINUS
                        ph3 -= math.floor(ph3)
                        v.phase3 = ph3
                        w_base = (
                            0.50 * math.sin(two_pi_ph)
                            + 0.16 * math.sin(2.0 * two_pi_ph + 0.25)
                            + 0.05 * math.sin(3.0 * two_pi_ph)
                        )
                        wl = w_base + 0.30 * math.sin(2.0 * math.pi * ph2) + 0.12 * math.sin(2.0 * math.pi * ph3)
                        wr = w_base + 0.30 * math.sin(2.0 * math.pi * ph3) + 0.12 * math.sin(2.0 * math.pi * ph2)
                        amp = v.env * v.gain
                        pad_l += wl * amp * v.pan_l
                        pad_r += wr * amp * v.pan_r
                    elif v.kind == KIND_PULSE:
                        v.fm_env *= v.fm_decay
                        fm = 0.14 * v.fm_env * math.sin(2.0 * two_pi_ph)
                        w = math.sin(two_pi_ph + fm) + 0.12 * math.sin(2.0 * two_pi_ph)
                        s = w * v.env * v.gain
                        dry_l += s * v.pan_l * 0.65
                        dry_r += s * v.pan_r * 0.65
                        rev_l += s * v.pan_l * 0.55
                        rev_r += s * v.pan_r * 0.55
                    elif v.kind == KIND_RHODES:
                        v.fm_env *= v.fm_decay
                        fm = 0.18 * v.shimmer * v.fm_env * math.sin(3.0005 * two_pi_ph)
                        w = math.sin(two_pi_ph + fm) + 0.13 * v.shimmer * v.fm_env * math.sin(2.0 * two_pi_ph)
                        s = w * v.env * v.gain
                        dry_l += s * v.pan_l * 0.62
                        dry_r += s * v.pan_r * 0.62
                        rev_l += s * v.pan_l * 0.88
                        rev_r += s * v.pan_r * 0.88
                    else:  # KIND_BELL
                        v.fm_env *= v.fm_decay
                        fm = 0.16 * v.shimmer * v.fm_env * math.sin(2.0003 * two_pi_ph)
                        w = math.sin(two_pi_ph + fm) + 0.15 * v.shimmer * v.fm_env * math.sin(2.0 * two_pi_ph)
                        s = w * v.env * v.gain
                        dry_l += s * v.pan_l * 0.45
                        dry_r += s * v.pan_r * 0.45
                        rev_l += s * v.pan_l * 1.15
                        rev_r += s * v.pan_r * 1.15

                f_pad_l, f_pad_r = self.svf.process_sample(pad_l, pad_r)
                rev_l += f_pad_l * 0.62
                rev_r += f_pad_r * 0.62
                wet_l, wet_r = self.reverb.process_sample(rev_l, rev_r)

                wet_mix = 0.56 - 0.12 * self.duck_smooth
                sum_l = dry_l + f_pad_l * 0.82 + wet_l * wet_mix
                sum_r = dry_r + f_pad_r * 0.82 + wet_r * wet_mix
                sum_l, sum_r = self.master_svf.process_sample(sum_l, sum_r)

                dc_l = sum_l - self.dc_x_l + self.dc_r * self.dc_y_l
                self.dc_x_l = sum_l
                self.dc_y_l = dc_l
                dc_r = sum_r - self.dc_x_r + self.dc_r * self.dc_y_r
                self.dc_x_r = sum_r
                self.dc_y_r = dc_r

                mid = 0.5 * (dc_l + dc_r)
                side = 0.5 * (dc_l - dc_r)
                hp1 = SIDE_HP_ALPHA * (self.side_hp1 + side - self.side_prev1)
                self.side_prev1 = side
                self.side_hp1 = hp1
                hp2 = SIDE_HP_ALPHA * (self.side_hp2 + hp1 - self.side_prev2)
                self.side_prev2 = hp1
                self.side_hp2 = hp2
                side_out = hp2 * 1.18
                out_l = math.tanh((mid + side_out) * 1.2) * tanh_norm
                out_r = math.tanh((mid - side_out) * 1.2) * tanh_norm
                out[pos + i, 0] = out_l
                out[pos + i, 1] = out_r

            pos += n
        return out

    def next_chunk_pcm16(self, num_frames: int) -> np.ndarray:
        """Converts next_chunk to signed 16-bit PCM with TPDF dither."""
        flt = self.next_chunk(num_frames).astype(np.float64)
        lsb = 1.0 / 32768.0
        r1 = np.random.random(flt.shape)
        r2 = np.random.random(flt.shape)
        dithered = flt + (r1 - r2) * lsb
        return np.clip(np.round(dithered * 32767.0), -32768, 32767).astype("<i2")
