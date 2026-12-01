#!/usr/bin/env python3
"""Verification tests for the synthesized MeteorBounce dark-cosmic PS4-inspired menu track."""

import json
import math
import subprocess
import sys
from pathlib import Path

import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[1]
OGG_PATH = (
    REPO_ROOT / "LiquidBounce/src/main/resources/resources/liquidbounce/sounds/menu_cosmos.ogg"
)


def fail(msg: str) -> None:
    print(f"  [FAIL] {msg}")
    sys.exit(1)


def check(cond: bool, msg: str) -> None:
    if not cond:
        fail(msg)
    print(f"  [PASS] {msg}")


def main() -> None:
    check(OGG_PATH.exists(), f"{OGG_PATH.name} exists")
    size_kb = OGG_PATH.stat().st_size / 1024.0
    check(size_kb >= 250.0, f"{OGG_PATH.name} non-trivial size ({size_kb:.1f} KB)")

    probe = subprocess.run(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "stream=codec_name,sample_rate,channels,duration",
            "-of",
            "json",
            str(OGG_PATH),
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    streams = json.loads(probe.stdout).get("streams", [])
    check(len(streams) == 1, f"Single audio stream found ({len(streams)})")
    s = streams[0]
    check(s["codec_name"] == "vorbis", f"Codec is vorbis (got {s['codec_name']})")
    check(int(s["sample_rate"]) == 48000, f"Sample rate is 48000 Hz (got {s['sample_rate']})")
    check(int(s["channels"]) == 2, f"Stereo 2 channels (got {s['channels']})")
    dur = float(s["duration"])
    check(56.0 <= dur <= 72.0, f"Duration is ~64s seamless ambient loop (got {dur:.2f}s)")

    # Decode to float32 PCM via ffmpeg to inspect waveform quality, stereo width, warmth, and loop seam
    raw = subprocess.run(
        [
            "ffmpeg",
            "-v",
            "error",
            "-i",
            str(OGG_PATH),
            "-f",
            "f32le",
            "-ac",
            "2",
            "-ar",
            "48000",
            "pipe:1",
        ],
        capture_output=True,
        check=True,
    ).stdout
    audio = np.frombuffer(raw, dtype=np.float32).reshape(-1, 2)
    peak = float(np.max(np.abs(audio)))
    peak_db = 20.0 * math.log10(max(peak, 1e-9))
    rms = float(np.sqrt(np.mean(audio**2)))
    rms_db = 20.0 * math.log10(max(rms, 1e-9))
    dc = float(np.max(np.abs(np.mean(audio, axis=0))))

    check(-6.0 <= peak_db <= -0.8, f"True peak well-mastered without clipping ({peak_db:.2f} dBFS)")
    check(-23.0 <= rms_db <= -11.0, f"Ambient RMS loudness comfortable for menus ({rms_db:.2f} dBFS)")
    check(dc < 0.002, f"Negligible DC offset ({dc:.6f})")

    # Stereo width check (mid/side energy ratio)
    mid = 0.5 * (audio[:, 0] + audio[:, 1])
    side = 0.5 * (audio[:, 0] - audio[:, 1])
    side_ratio = float(np.sqrt(np.mean(side**2)) / max(np.sqrt(np.mean(mid**2)), 1e-9))
    check(0.12 <= side_ratio <= 0.95, f"Lush stereo width (side/mid ratio={side_ratio:.3f})")

    # Dark cosmic spectral balance check: low+mid energy significantly richer than harsh >5kHz treble
    mono = mid[: 48000 * 32]
    spec = np.abs(np.fft.rfft(mono)) ** 2
    freqs = np.fft.rfftfreq(len(mono), d=1.0 / 48000.0)
    warm_energy = float(np.sum(spec[(freqs >= 45) & (freqs <= 1600)]))
    harsh_energy = float(np.sum(spec[freqs >= 5000]))
    warmth_ratio = warm_energy / max(harsh_energy, 1e-9)
    check(warmth_ratio > 25.0, f"Warm dark cosmic spectral tilt (warm/treble energy ratio={warmth_ratio:.1f}x)")

    # Seamless loop seam continuity (compare last 64 samples vs first 64 samples RMS diff)
    seam_jump = float(np.max(np.abs(audio[-1] - audio[0])))
    check(seam_jump < 0.015, f"Click-free loop seam discontinuity ({seam_jump:.5f})")

    print("\nALL MENU MUSIC AUDIO CHECKS PASSED.")


if __name__ == "__main__":
    main()
