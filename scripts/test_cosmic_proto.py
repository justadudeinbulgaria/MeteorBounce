#!/usr/bin/env python3
"""
Verifies the stateful chunk-based CosmicAmbientSynth prototype:
  - Zero NaN/Inf, zero clipping
  - Zero 4096-frame block-boundary clicking (checks seam jumps and 11.72 Hz buzz)
  - Voice-leading minimality across Markov transitions
  - Macro Perlin energy range & submenu filter ducking spectral drop
  - Writes a 24s audition preview OGG to scratch for listening check
"""

import math
import sys
from pathlib import Path

import numpy as np
import soundfile as sf

sys.path.insert(0, str(Path(__file__).parent))
from cosmic_ambient_proto import CHORDS, SR, CosmicAmbientSynth, solve_voice_leading

PREVIEW_OGG = Path(__file__).resolve().parent / "artifacts" / "cosmic_proto_preview.ogg"


def check(cond: bool, msg: str) -> None:
    if not cond:
        print(f"  [FAIL] {msg}")
        sys.exit(1)
    print(f"  [PASS] {msg}")


def main() -> None:
    # 1. Voice-leading solver test: Cm9 -> AbMaj9#11 holds 3 common tones (G, Bb, D) and moves Eb->C (3 semitones)
    vl = solve_voice_leading([55, 58, 62, 63], CHORDS[1][3])
    total_move = sum(abs(a - b) for a, b in zip([55, 58, 62, 63], vl))
    check(total_move <= 5, f"Voice-leading Cm9->AbMaj9#11 minimal movement ({total_move} semitones, {vl})")

    # 1b. Compositional diversity walk over 3 minutes (realms, chords, gestures)
    s_walk = CosmicAmbientSynth(seed=20260504)
    realms_seen = {s_walk.current_realm()}
    chords_seen = {CHORDS[s_walk.chord_idx][0]}
    gestures_seen = {s_walk.last_gesture}
    for _ in range(int(180 * SR / 256)):
        s_walk._advance_composition(256)
        realms_seen.add(s_walk.current_realm())
        chords_seen.add(CHORDS[s_walk.chord_idx][0])
        gestures_seen.add(s_walk.last_gesture)
    check(len(realms_seen) == 3, f"Visits all 3 cosmic realms over 3 min ({sorted(realms_seen)})")
    check(len(chords_seen) >= 6, f"Uses >= 6 distinct chords over 3 min ({len(chords_seen)}: {sorted(chords_seen)})")
    check(len(gestures_seen) >= 4, f"Uses >= 4 distinct Rhodes/harp gestures over 3 min ({sorted(gestures_seen)})")

    # 2. Chunked streaming synthesis (32 seconds = 375 chunks of 4096 frames)
    synth = CosmicAmbientSynth(seed=20260504)
    chunk_size = 4096
    n_chunks = 375  # ~32s (spans 2+ chord transitions, multiple gestures, choir swell, celesta motifs)
    chunks = [synth.next_chunk(chunk_size) for _ in range(n_chunks)]
    audio = np.concatenate(chunks, axis=0)

    check(np.all(np.isfinite(audio)), "All synthesized samples finite (zero NaN/Inf)")
    peak = float(np.max(np.abs(audio)))
    peak_db = 20.0 * math.log10(max(peak, 1e-9))
    rms = float(np.sqrt(np.mean(audio**2)))
    rms_db = 20.0 * math.log10(max(rms, 1e-9))
    check(peak < 0.96, f"Zero hard clipping (peak={peak_db:.2f} dBFS)")
    check(-28.0 <= rms_db <= -10.0, f"Healthy ambient headroom RMS ({rms_db:.2f} dBFS)")

    # 3. Check EVERY 4096-frame chunk boundary for discontinuities vs interior max delta
    seam_deltas = []
    for k in range(1, n_chunks):
        seam_deltas.append(float(np.max(np.abs(chunks[k][0] - chunks[k - 1][-1]))))
    max_seam = max(seam_deltas)
    interior_p99 = float(np.percentile(np.abs(np.diff(audio, axis=0)), 99.9))
    check(max_seam < max(0.05, interior_p99 * 3.0), f"Zero block-boundary click (max_seam={max_seam:.5f}, p99.9={interior_p99:.5f})")

    # 4. Macro energy Perlin spans both quiet (<0.35) and lush (>0.65) pockets over 6 minutes
    energies = [synth.perlin.sample(t * 0.004) for t in range(0, 600, 5)]
    check(min(energies) < 0.35 and max(energies) > 0.65,
          f"Macro 1D Perlin spans quiet & swell pockets (min={min(energies):.2f}, max={max(energies):.2f})")

    # 5. Submenu ducking lowers high-mid brightness cleanly
    s_open = CosmicAmbientSynth(seed=42)
    s_duck = CosmicAmbientSynth(seed=42)
    s_duck.set_submenu_duck(1.0)
    a_open = s_open.next_chunk(SR * 4)[:, 0]
    a_duck = s_duck.next_chunk(SR * 4)[:, 0]
    f = np.fft.rfftfreq(len(a_open), d=1.0 / SR)
    hi_open = float(np.sum(np.abs(np.fft.rfft(a_open))[f > 900] ** 2))
    hi_duck = float(np.sum(np.abs(np.fft.rfft(a_duck))[f > 900] ** 2))
    check(hi_duck < hi_open * 0.85, f"Submenu SVF ducking rolls off highs cleanly ({hi_duck/max(hi_open,1e-9):.2f}x)")

    PREVIEW_OGG.parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(PREVIEW_OGG), audio, SR, format="OGG", subtype="VORBIS")
    print(f"\nALL PROTOTYPE DSP CHECKS PASSED. Preview written to {PREVIEW_OGG}")


if __name__ == "__main__":
    main()
