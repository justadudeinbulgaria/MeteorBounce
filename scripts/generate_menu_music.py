#!/usr/bin/env python3
"""
Synthesizes an original, 100% copyright-free dark-cosmic PS4-inspired ambient menu track
for MeteorBounce ("menu_cosmos.ogg") using pure NumPy + SciPy DSP and ffmpeg Vorbis encoding.

Musical palette:
  - 60 BPM, 64.0-second mathematically seamless loop (circular delay + circular FFT reverb)
  - C minor / cosmic noir harmony (Cm9 -> AbMaj9#11 -> Fm11 -> EbMaj9/G -> DbMaj9#11 -> Cm11 -> AbMaj9 -> Gm11/b9)
  - Velvet sub-bass, detuned dark-analog cosmic pad with breathing filter,
    PS4-style glassy FM Rhodes rolled chords, sparse celestial star-chimes,
    subtle aurora air bed, circular stereo ping-pong echo, and 5.4s dark velvet cathedral reverb.
"""

from __future__ import annotations

import math
from pathlib import Path

import numpy as np
import soundfile as sf
from scipy.fft import irfft, rfft
from scipy.signal import butter, sosfilt

SR = 48_000
DURATION_S = 64.0
N = int(SR * DURATION_S)  # 3,072,000 samples exact

REPO_ROOT = Path(__file__).resolve().parents[1]
OUT_OGG = (
    REPO_ROOT / "LiquidBounce/src/main/resources/resources/liquidbounce/sounds/menu_cosmos.ogg"
)


def midi_to_hz(midi: float) -> float:
    return 440.0 * (2.0 ** ((midi - 69.0) / 12.0))


def add_circular(buf: np.ndarray, start_idx: int, sig: np.ndarray) -> None:
    """Adds a stereo signal (M, 2) into circular stereo buffer (N, 2) wrapping seamlessly."""
    m = sig.shape[0]
    start = start_idx % N
    end = start + m
    if end <= N:
        buf[start:end] += sig
    else:
        first = N - start
        buf[start:N] += sig[:first]
        rem = m - first
        buf[0:rem] += sig[first:]


def pan_gains(pan: float) -> tuple[float, float]:
    """Constant-power stereo pan in [-1, 1]."""
    angle = (max(-1.0, min(1.0, pan)) + 1.0) * (math.pi * 0.25)
    return math.cos(angle), math.sin(angle)


def synth_sub_pad_layers(rng: np.random.Generator) -> tuple[np.ndarray, np.ndarray]:
    """Synthesizes deep velvet sub-bass and lush 5-voice detuned dark cosmic pad."""
    chords = [
        # (bass_midi, pad_midis) — 8 chords x 8.0s = 64.0s
        (36, [43, 55, 58, 62, 63]),  # Cm9
        (32, [39, 55, 58, 60, 62]),  # AbMaj9(#11) — nostalgic PS4 lift
        (29, [36, 51, 55, 56, 58]),  # Fm11 — deep velvet dusk
        (31, [38, 53, 58, 62, 67]),  # EbMaj9/G — floating suspension
        (37, [44, 56, 60, 63, 67]),  # DbMaj9(#11) — dark purple cosmos
        (36, [43, 55, 58, 62, 65]),  # Cm11
        (32, [39, 55, 58, 60, 63]),  # AbMaj9
        (31, [38, 53, 56, 58, 62]),  # G7sus4(b9) -> Cm9 turnaround
    ]

    sub_buf = np.zeros((N, 2), dtype=np.float64)
    pad_buf = np.zeros((N, 2), dtype=np.float64)

    bar_len = int(8.0 * SR)
    overlap = int(2.6 * SR)  # Lush crossfade between chords so transitions dissolve seamlessly
    seg_len = bar_len + overlap
    t_seg = np.arange(seg_len, dtype=np.float64) / SR

    # Smooth raised-cosine fade-in / fade-out envelope (zero clicks)
    env_sub = np.ones(seg_len, dtype=np.float64)
    fade_in_n = int(2.2 * SR)
    fade_out_n = int(2.6 * SR)
    env_sub[:fade_in_n] = 0.5 - 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, fade_in_n))
    env_sub[-fade_out_n:] = 0.5 + 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, fade_out_n))

    env_pad = np.ones(seg_len, dtype=np.float64)
    p_in = int(2.5 * SR)
    p_out = int(2.6 * SR)
    env_pad[:p_in] = 0.5 - 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, p_in))
    env_pad[-p_out:] = 0.5 + 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, p_out))

    # Gentle organic swell across each 8s chord
    swell = 0.86 + 0.14 * np.sin(math.pi * (t_seg / (seg_len / SR)))
    env_sub *= swell
    env_pad *= swell

    detune_cents = [-7.5, -3.2, 0.0, 3.4, 7.8]
    detune_pans = [-0.72, -0.34, 0.0, 0.36, 0.74]
    detune_amps = [0.68, 0.86, 1.0, 0.86, 0.68]

    for idx, (bass_m, pad_notes) in enumerate(chords):
        start = idx * bar_len - int(0.8 * SR)

        # 1. Velvet Sub-Bass (pure fundamental + warm 2nd harmonic)
        f_bass = midi_to_hz(bass_m)
        ph_b = 2.0 * math.pi * f_bass * t_seg
        sub_mono = (np.sin(ph_b) + 0.14 * np.sin(2.0 * ph_b + 0.4) + 0.04 * np.sin(3.0 * ph_b)) * env_sub * 0.24
        sub_stereo = np.column_stack((sub_mono, sub_mono))
        add_circular(sub_buf, start, sub_stereo)

        # 2. Lush 5-Voice Detuned Dark Cosmic Pad
        chord_stereo = np.zeros((seg_len, 2), dtype=np.float64)
        for note_idx, midi_n in enumerate(pad_notes):
            f0 = midi_to_hz(midi_n)
            # Slightly softer upper voices so the pad stays dark and velvety
            note_weight = 1.0 / (1.0 + 0.14 * note_idx)
            for v_i, (cents, v_pan, v_amp) in enumerate(zip(detune_cents, detune_pans, detune_amps)):
                freq = f0 * (2.0 ** (cents / 1200.0))
                # Gentle analog pitch drift LFO
                lfo_rate = 0.11 + 0.037 * ((note_idx + v_i) % 5)
                lfo_phase = rng.uniform(0.0, 2.0 * math.pi)
                vib = 0.0014 * np.sin(2.0 * math.pi * lfo_rate * t_seg + lfo_phase)
                phase = 2.0 * math.pi * freq * (t_seg + vib / max(2.0 * math.pi * lfo_rate, 0.1)) + rng.uniform(0, 6.28)
                # Warm bandlimited analog waveform (rich fundamental + velvety 2nd/3rd/4th)
                wave = (
                    np.sin(phase)
                    + 0.36 * np.sin(2.0 * phase + 0.3)
                    + 0.15 * np.sin(3.0 * phase + 0.9)
                    + 0.06 * np.sin(4.0 * phase)
                )
                voice_pan = max(-0.88, min(0.88, v_pan + (note_idx - 2) * 0.09))
                gl, gr = pan_gains(voice_pan)
                scale = (v_amp * note_weight) / (len(pad_notes) * len(detune_cents)) * 1.65
                chord_stereo[:, 0] += wave * (gl * scale)
                chord_stereo[:, 1] += wave * (gr * scale)

        chord_stereo[:, 0] *= env_pad
        chord_stereo[:, 1] *= env_pad
        add_circular(pad_buf, start, chord_stereo)

    # Apply slow cosmic filter breathing to pad (blending warm LP 620Hz and luminous LP 1750Hz)
    sos_dark = butter(3, 620.0, btype="low", fs=SR, output="sos")
    sos_bright = butter(3, 1750.0, btype="low", fs=SR, output="sos")
    # Wrap pad slightly before filtering to eliminate any edge transient
    pad_ext = np.concatenate((pad_buf[-SR:], pad_buf), axis=0)
    dark_p = sosfilt(sos_dark, pad_ext, axis=0)[SR:]
    bright_p = sosfilt(sos_bright, pad_ext, axis=0)[SR:]

    t_full = np.arange(N, dtype=np.float64) / SR
    # Exact 2 cycles over 64s -> 100% seamless loop modulation!
    breath = 0.5 - 0.5 * np.cos(2.0 * math.pi * (2.0 / DURATION_S) * t_full)
    breath = (0.18 + 0.68 * (breath ** 1.3))[:, None]
    pad_shaped = dark_p * (1.0 - breath) + bright_p * breath

    return sub_buf, pad_shaped


def synth_glass_rhodes_note(freq: float, dur_s: float, vel: float) -> np.ndarray:
    """
    Signature PS4-inspired glassy electric-piano / celesta-Rhodes timbre:
    pillow-soft mallet attack, delicate bell-tine FM shimmer that dissolves into warm sine body.
    """
    m = int(dur_s * SR)
    t = np.arange(m, dtype=np.float64) / SR

    # Soft rounded attack (14ms) so there is zero harsh click
    atk = np.minimum(1.0, t / 0.014)
    atk = atk * atk * (3.0 - 2.0 * atk)

    body_env = atk * np.exp(-t / (dur_s * 0.34))
    tine_env = atk * np.exp(-t / 0.24)
    shimmer_env = atk * np.exp(-t / 0.95)

    # Subtle pitch warmth (tiny 2-cent settling)
    mod_bell = 0.32 * tine_env * np.sin(2.0 * math.pi * (freq * 3.004) * t)
    mod_air = 0.09 * shimmer_env * np.sin(2.0 * math.pi * (freq * 2.001) * t)

    fundamental = np.sin(2.0 * math.pi * freq * t + mod_bell + mod_air)
    second = 0.22 * shimmer_env * np.sin(2.0 * math.pi * (freq * 2.0) * t + 0.15)
    tine = 0.11 * tine_env * np.sin(2.0 * math.pi * (freq * 4.006) * t)

    # Subtle gentle tremolo (warm Rhodes shimmer)
    trem = 0.93 + 0.07 * np.sin(2.0 * math.pi * 2.8 * t)

    out = (fundamental * body_env + second + tine) * trem * vel
    # Smooth tail fade-out over last 120ms
    tail_n = min(m, int(0.12 * SR))
    out[-tail_n:] *= 0.5 + 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, tail_n))
    return out


def synth_star_chime_note(freq: float, dur_s: float, vel: float) -> np.ndarray:
    """Delicate distant crystalline star-bell evoking falling red meteors across purple space."""
    m = int(dur_s * SR)
    t = np.arange(m, dtype=np.float64) / SR
    atk = np.minimum(1.0, t / 0.018)
    atk = atk * atk * (3.0 - 2.0 * atk)
    env1 = atk * np.exp(-t / (dur_s * 0.28))
    env2 = atk * np.exp(-t / (dur_s * 0.14))

    fm = 0.24 * env2 * np.sin(2.0 * math.pi * (freq * 2.003) * t)
    sig = (
        np.sin(2.0 * math.pi * freq * t + fm) * env1
        + 0.22 * np.sin(2.0 * math.pi * freq * 2.0 * t) * env2
        + 0.085 * np.sin(2.0 * math.pi * freq * 4.004 * t) * (atk * np.exp(-t / 0.32))
    ) * vel
    tail_n = min(m, int(0.1 * SR))
    sig[-tail_n:] *= 0.5 + 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, tail_n))
    return sig


def synth_keys_and_chimes() -> tuple[np.ndarray, np.ndarray]:
    """Arranges rolled PS4-style glassy Rhodes phrases and sparse celestial star chimes."""
    keys_buf = np.zeros((N, 2), dtype=np.float64)
    chimes_buf = np.zeros((N, 2), dtype=np.float64)

    # Rolled PS4-inspired chord voicings (start_sec, [midis], vel, roll_ms, pan_center)
    key_events = [
        # Bar 1-2: Cm9
        (0.35, [55, 58, 62, 63, 67], 0.145, 92, -0.18),
        (4.55, [58, 62, 67, 74], 0.105, 115, 0.24),
        # Bar 3-4: AbMaj9(#11)
        (8.30, [51, 55, 58, 60, 67], 0.150, 88, 0.16),
        (12.60, [55, 60, 62, 67], 0.110, 110, -0.22),
        # Bar 5-6: Fm11
        (16.35, [51, 55, 56, 60, 63], 0.140, 95, -0.15),
        (20.65, [53, 56, 60, 67], 0.100, 120, 0.26),
        # Bar 7-8: EbMaj9/G
        (24.30, [53, 58, 62, 67], 0.140, 96, 0.14),
        (28.50, [55, 58, 62, 70], 0.105, 118, -0.20),
        # Bar 9-10: DbMaj9(#11) — darker cosmic shimmer
        (32.35, [53, 56, 60, 63, 67], 0.148, 90, -0.22),
        (36.70, [56, 60, 65, 68], 0.108, 120, 0.20),
        # Bar 11-12: Cm11
        (40.35, [55, 58, 62, 65, 67], 0.142, 92, 0.15),
        (44.60, [58, 63, 67, 72], 0.102, 112, -0.24),
        # Bar 13-14: AbMaj9
        (48.30, [51, 55, 58, 60, 63, 67], 0.148, 86, -0.14),
        (52.55, [55, 58, 63, 70], 0.108, 115, 0.22),
        # Bar 15-16: G7sus4(b9) -> dreamy turnaround
        (56.35, [53, 56, 58, 62, 67], 0.136, 98, 0.12),
        (60.55, [55, 58, 62, 65], 0.095, 125, -0.16),
    ]

    for start_s, midis, vel, roll_ms, pan_center in key_events:
        for i, m in enumerate(midis):
            onset = int((start_s + i * (roll_ms / 1000.0)) * SR)
            note_vel = vel * (0.92 + 0.08 * (i / max(1, len(midis) - 1)))
            mono = synth_glass_rhodes_note(midi_to_hz(m), dur_s=5.6, vel=note_vel)
            note_pan = max(-0.78, min(0.78, pan_center + (i - len(midis) * 0.5) * 0.12))
            gl, gr = pan_gains(note_pan)
            add_circular(keys_buf, onset, np.column_stack((mono * gl, mono * gr)))

    # Sparse crystalline celestial star-chimes (gentle twinkling high-register motif)
    chime_events = [
        # (time_s, midi, vel, pan)
        (2.40, 74, 0.075, 0.55),   # D5
        (3.15, 79, 0.058, -0.48),  # G5
        (6.80, 75, 0.064, 0.42),   # Eb5
        (10.50, 74, 0.072, -0.52), # D5
        (11.35, 79, 0.056, 0.60),  # G5
        (14.90, 82, 0.045, -0.38), # Bb5
        (18.60, 75, 0.068, 0.50),  # Eb5
        (22.40, 72, 0.065, -0.56), # C5
        (26.50, 77, 0.062, 0.58),  # F5
        (27.40, 74, 0.058, -0.42), # D5
        (30.80, 70, 0.062, 0.35),  # Bb4
        (34.50, 79, 0.068, -0.60), # G5 (cosmic #11 sparkle!)
        (35.35, 75, 0.064, 0.52),  # Eb5
        (38.90, 80, 0.048, -0.45), # Ab5
        (42.60, 74, 0.066, 0.48),  # D5
        (46.30, 75, 0.060, -0.54), # Eb5
        (50.40, 79, 0.064, 0.56),  # G5
        (51.25, 75, 0.058, -0.46), # Eb5
        (54.85, 74, 0.060, 0.44),  # D5
        (58.50, 72, 0.064, -0.50), # C5
        (62.20, 74, 0.055, 0.36),  # D5 leading gently into Cm9
    ]

    for start_s, m, vel, pan in chime_events:
        onset = int(start_s * SR)
        mono = synth_star_chime_note(midi_to_hz(m), dur_s=4.2, vel=vel)
        gl, gr = pan_gains(pan)
        add_circular(chimes_buf, onset, np.column_stack((mono * gl, mono * gr)))

    return keys_buf, chimes_buf


def synth_aurora_air(rng: np.random.Generator) -> np.ndarray:
    """Ultra-subtle bandpassed cosmic aurora wind swirling slowly in stereo (exact loop)."""
    white_l = rng.standard_normal(N)
    white_r = rng.standard_normal(N)
    # Pink-ish spectral rolloff via FFT (1 / sqrt(f)) and exact bandpass [260Hz, 1150Hz]
    freqs = np.fft.rfftfreq(N, d=1.0 / SR)
    band = np.exp(-0.5 * ((np.log2(np.maximum(freqs, 10.0) / 520.0)) / 0.85) ** 2)
    band[freqs < 160.0] = 0.0
    band[freqs > 1800.0] = 0.0

    air_l = irfft(rfft(white_l) * band, n=N)
    air_r = irfft(rfft(white_r) * band, n=N)
    norm = max(float(np.sqrt(np.mean(air_l**2))), 1e-9)
    air_l /= norm
    air_r /= norm

    t = np.arange(N, dtype=np.float64) / SR
    swirl = 0.5 + 0.5 * np.sin(2.0 * math.pi * (2.0 / DURATION_S) * t)
    air_l *= (0.45 + 0.55 * swirl) * 0.011
    air_r *= (0.45 + 0.55 * (1.0 - swirl)) * 0.011
    return np.column_stack((air_l, air_r))


def apply_circular_ping_pong(sig: np.ndarray, delay_s: float = 0.75, feedback: float = 0.44) -> np.ndarray:
    """Warm circular stereo ping-pong echo wrapped across the 64s loop boundary."""
    out = np.zeros_like(sig)
    d = int(delay_s * SR)
    # Pre-warm lowpass for analog tape-like repeats
    sos_lp = butter(2, 2200.0, btype="low", fs=SR, output="sos")
    cur = sig.copy()
    gain = feedback
    for tap in range(1, 7):
        # Swap L/R on each tap for lush ping-pong stereo movement
        cur = np.column_stack((cur[:, 1], cur[:, 0]))
        cur_ext = np.concatenate((cur[-SR:], cur), axis=0)
        cur = sosfilt(sos_lp, cur_ext, axis=0)[SR:]
        shifted = np.roll(cur, d * tap, axis=0)
        out += shifted * gain
        gain *= feedback
    return out


def build_dark_cosmos_reverb_ir(rng: np.random.Generator, ir_s: float = 5.4) -> np.ndarray:
    """
    Constructs a lush, non-metallic stereo velvet-hall impulse response with
    frequency-dependent damping (5.4s deep lows, 3.6s velvet mids, 1.3s silky highs).
    """
    m = int(ir_s * SR)
    t = np.arange(m, dtype=np.float64) / SR

    # Smooth pre-delay (38ms) + gentle bloom so dry attacks stay clear and glassy
    bloom = np.clip((t - 0.032) / 0.095, 0.0, 1.0)
    bloom = bloom * bloom * (3.0 - 2.0 * bloom)

    ir = np.zeros((m, 2), dtype=np.float64)
    sos_low = butter(2, 480.0, btype="low", fs=SR, output="sos")
    sos_mid = butter(2, [480.0, 2200.0], btype="band", fs=SR, output="sos")
    sos_hi = butter(2, 2200.0, btype="high", fs=SR, output="sos")

    for ch in range(2):
        # Velvet-style dense noise (sparse impulses + Gaussian warmth -> ultra-smooth tail)
        noise = rng.standard_normal(m)
        low_band = sosfilt(sos_low, noise) * np.exp(-t / 1.85) * 0.92
        mid_band = sosfilt(sos_mid, noise) * np.exp(-t / 1.25) * 0.78
        hi_band = sosfilt(sos_hi, noise) * np.exp(-t / 0.42) * 0.34
        tail = (low_band + mid_band + hi_band) * bloom

        # Add gentle early-reflection taps (28ms..95ms) for spacious PlayStation-style room depth
        for er_ms, er_gain in [(28, 0.14), (47, 0.11), (69, 0.09), (93, 0.07)]:
            idx = int((er_ms + ch * 5.5) * SR / 1000.0)
            if idx < m:
                tail[idx] += er_gain * (1.0 if (idx % 2 == 0) else -1.0)

        # Fade out tail smoothly over final 250ms
        end_n = int(0.25 * SR)
        tail[-end_n:] *= 0.5 + 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, end_n))
        ir[:, ch] = tail

    # Normalize IR energy so wet mix gain is predictable
    energy = float(np.sqrt(np.mean(np.sum(ir**2, axis=0))))
    ir /= max(energy, 1e-9)
    return ir


def circular_convolve_stereo(sig: np.ndarray, ir: np.ndarray) -> np.ndarray:
    """Exact circular FFT convolution of stereo signal (N, 2) with stereo IR (M, 2)."""
    ir_padded = np.zeros((N, 2), dtype=np.float64)
    ir_padded[: ir.shape[0]] = ir
    out = np.empty_like(sig)
    for ch in range(2):
        out[:, ch] = irfft(rfft(sig[:, ch]) * rfft(ir_padded[:, ch]), n=N)
    return out


def master_track(mix: np.ndarray) -> np.ndarray:
    """Warm mastering chain: 22Hz HPF, silky 6.2kHz air-taming shelf, gentle tape warmth, peak/RMS balance."""
    # Circular wrap padding for zero-artifact IIR filtering
    pad = SR
    ext = np.concatenate((mix[-pad:], mix), axis=0)

    # 1. Remove sub-22Hz DC / rumble
    sos_hp = butter(2, 22.0, btype="high", fs=SR, output="sos")
    ext = sosfilt(sos_hp, ext, axis=0)

    # 2. Gentle high-end silk rolloff above 5.8kHz (keeps dark cosmic comfort, zero listener fatigue)
    sos_silk = butter(2, 5800.0, btype="low", fs=SR, output="sos")
    ext = 0.78 * sosfilt(sos_silk, ext, axis=0) + 0.22 * ext

    # 3. Subtle low-mid warmth boost around 140-360Hz
    sos_warm = butter(2, [110.0, 380.0], btype="band", fs=SR, output="sos")
    ext = ext + 0.14 * sosfilt(sos_warm, ext, axis=0)

    clean = ext[pad:]
    clean -= np.mean(clean, axis=0, keepdims=True)

    # Gentle soft-clipping warmth & target ambient loudness (-16.2 dBFS RMS, peak <= -2.2 dBFS)
    rms = float(np.sqrt(np.mean(clean**2)))
    target_rms = 10.0 ** (-16.2 / 20.0)
    clean *= target_rms / max(rms, 1e-9)

    # Soft analog saturation for smooth transient peaks
    drive = 1.12
    clean = np.tanh(clean * drive) / math.tanh(drive)

    peak = float(np.max(np.abs(clean)))
    max_peak = 10.0 ** (-2.2 / 20.0)
    if peak > max_peak:
        clean *= max_peak / peak

    # Micro 12ms raised-cosine boundary taper so Vorbis MDCT edge frames loop with zero click
    taper_n = int(0.012 * SR)
    ramp = 0.5 - 0.5 * np.cos(math.pi * np.linspace(0.0, 1.0, taper_n))
    clean[:taper_n] *= ramp[:, None]
    clean[-taper_n:] *= ramp[::-1, None]

    return clean.astype(np.float32)


def write_ogg_vorbis(audio: np.ndarray, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    # Use libsndfile's production Xiph libvorbis encoder (100% LWJGL stb_vorbis compatible)
    sf.write(str(dest), audio, SR, format="OGG", subtype="VORBIS")


def main() -> None:
    rng = np.random.default_rng(2026_0504)
    print("1/5 Synthesizing velvet sub-bass & dark cosmic detuned pad...")
    sub_buf, pad_buf = synth_sub_pad_layers(rng)

    print("2/5 Synthesizing PS4-style glassy FM Rhodes chords & celestial star-chimes...")
    keys_buf, chimes_buf = synth_keys_and_chimes()

    print("3/5 Synthesizing deep-space aurora air & circular ping-pong shimmer echo...")
    air_buf = synth_aurora_air(rng)
    echo_send = keys_buf * 0.42 + chimes_buf * 0.85
    echo_wet = apply_circular_ping_pong(echo_send, delay_s=0.75, feedback=0.45)

    print("4/5 Applying 5.4s circular velvet-cosmos cathedral reverb...")
    ir = build_dark_cosmos_reverb_ir(rng, ir_s=5.4)
    reverb_send = pad_buf * 0.55 + keys_buf * 0.82 + chimes_buf * 1.10 + echo_wet * 0.72
    reverb_wet = circular_convolve_stereo(reverb_send, ir)

    mix = (
        sub_buf * 0.92
        + pad_buf * 0.78
        + keys_buf * 0.76
        + chimes_buf * 0.72
        + air_buf * 1.0
        + echo_wet * 0.44
        + reverb_wet * 0.52
    )

    print("5/5 Mastering & encoding 48 kHz Stereo Ogg Vorbis...")
    mastered = master_track(mix)
    seam = float(np.max(np.abs(mastered[-1] - mastered[0])))
    rms_db = 20.0 * math.log10(max(float(np.sqrt(np.mean(mastered**2))), 1e-9))
    peak_db = 20.0 * math.log10(max(float(np.max(np.abs(mastered))), 1e-9))
    print(f"    RMS: {rms_db:.2f} dBFS | Peak: {peak_db:.2f} dBFS | Loop seam jump: {seam:.6f}")

    write_ogg_vorbis(mastered, OUT_OGG)
    size_kb = OUT_OGG.stat().st_size / 1024.0
    print(f"Wrote {OUT_OGG} ({size_kb:.1f} KB)")


if __name__ == "__main__":
    main()
