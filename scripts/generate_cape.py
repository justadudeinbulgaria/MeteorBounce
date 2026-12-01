#!/usr/bin/env python3
"""
Generate the Meteor Bounce local cape texture (64x32, the vanilla cape layout).

The visible cape panels:
  - back  (seen from behind): x 1..10,  y 1..20
  - front (facing the player): x 12..21, y 1..20

Design: dark starfield with a vertical purple gradient (brand palette) and an
"MB" pixel monogram on the back panel. Deterministic star placement via a
fixed seed so re-runs produce the same texture.
"""
import random
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "LiquidBounce" / "src" / "main" / "resources" / "resources" / "liquidbounce" / "cape.png"

ACCENT = (0x86, 0x41, 0xD9)
DARK = (0x5A, 0x1F, 0x9E)
LIGHT = (0xC4, 0x9B, 0xF2)
SKY_TOP = (0x12, 0x08, 0x24)
WHITE = (0xFF, 0xFF, 0xFF)

W, H = 64, 32

# 3x5 pixel glyphs
GLYPHS = {
    "M": ["X.X", "XXX", "XXX", "X.X", "X.X"],
    "B": ["XX.", "X.X", "XX.", "X.X", "XX."],
}


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def main() -> None:
    img = Image.new("RGBA", (W, H))
    px = img.load()

    # Vertical gradient sky: near-black purple at top -> brand dark at bottom.
    for y in range(H):
        t = y / (H - 1)
        px_row = lerp(SKY_TOP, DARK, t)
        for x in range(W):
            px[x, y] = (*px_row, 255)

    # Stars, denser toward the top. Avoid the monogram area on the back panel.
    rng = random.Random(0x4D42)
    for _ in range(90):
        x = rng.randrange(W)
        y = rng.randrange(H)
        if 1 <= x <= 10 and 6 <= y <= 14:
            continue
        brightness = rng.choice([LIGHT, WHITE, ACCENT])
        px[x, y] = (*brightness, 255)

    # "MB" monogram on the back panel, centered (7x5 glyph block in a 10x20 panel).
    def draw_text(origin_x, origin_y, color):
        cursor = origin_x
        for ch in "MB":
            glyph = GLYPHS[ch]
            for gy, row in enumerate(glyph):
                for gx, cell in enumerate(row):
                    if cell == "X":
                        px[cursor + gx, origin_y + gy] = (*color, 255)
            cursor += 4

    # subtle accent shadow behind the glyphs, then the light glyph on top
    draw_text(3, 9, ACCENT)
    draw_text(2, 8, LIGHT)

    # small comet on the front panel
    px[16, 4] = (*WHITE, 255)
    px[17, 5] = (*LIGHT, 255)
    px[18, 6] = (*ACCENT, 255)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    img.save(OUT)
    print(f"wrote {OUT.relative_to(ROOT)} ({W}x{H})")


if __name__ == "__main__":
    main()
