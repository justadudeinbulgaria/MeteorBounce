#!/usr/bin/env python3
"""
Generate unified MeteorBounce purple + fiery red-meteor brand assets from the
exact geometric vector typography used in meteorbounce-glyphs.ts / meteorbounce-engine.ts.

Outputs:
  - LiquidBounce/src/main/resources/resources/liquidbounce/logo_banner.png  (1920x721 RGBA, transparent)
  - LiquidBounce/src/main/resources/resources/liquidbounce/icon_16x16.png   (16x16 RGBA)
  - LiquidBounce/src/main/resources/resources/liquidbounce/icon_32x32.png   (32x32 RGBA)
  - LiquidBounce/src/main/resources/resources/liquidbounce/icon_64x64.png   (64x64 RGBA)
  - LiquidBounce/src/main/resources/resources/liquidbounce/icon_mac.icns    (multi-res macOS Dock icon)
  - LiquidBounce/src-theme/public/img/menu/icon-liquidbounce.svg            (34x34 transparent MB + red meteor cutout)
  - LiquidBounce/src-theme/public/img/lb-logo.svg                           (wide geometric MeteorBounce + red meteors)
"""
from __future__ import annotations

import math
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LB = ROOT / "LiquidBounce"
RES = LB / "src" / "main" / "resources" / "resources" / "liquidbounce"
THEME_IMG = LB / "src-theme" / "public" / "img"
RSVG_CONVERT = shutil.which("rsvg-convert") or "/opt/homebrew/bin/rsvg-convert"
ICONUTIL = shutil.which("iconutil") or "/usr/bin/iconutil"


def _fmt(v: float) -> str:
    return f"{v:.3f}".rstrip("0").rstrip(".")


def _circle_intersect_right(
    x1: float, y1: float, r1: float, x2: float, y2: float, r2: float
) -> tuple[float, float]:
    dx = x2 - x1
    dy = y2 - y1
    d = math.hypot(dx, dy)
    a = (r1 * r1 - r2 * r2 + d * d) / (2 * d)
    h = math.sqrt(max(0.0, r1 * r1 - a * a))
    xm = x1 + (a * dx) / d
    ym = y1 + (a * dy) / d
    rx = (-dy * h) / d
    ry = (dx * h) / d
    p1 = (xm + rx, ym + ry)
    p2 = (xm - rx, ym - ry)
    return p1 if p1[0] >= p2[0] else p2


def _arc_cmd(
    cx: float, cy: float, r: float, a0: float, a1: float, ccw: bool = False
) -> str:
    """Convert canvas arc(cx, cy, r, a0, a1, ccw) into SVG A commands (splitting >= pi)."""
    if abs(a1 - a0) >= 2 * math.pi - 1e-6:
        a1 = a0 - 2 * math.pi if ccw else a0 + 2 * math.pi
        delta = 2 * math.pi
    elif not ccw:
        while a1 < a0:
            a1 += 2 * math.pi
        delta = a1 - a0
    else:
        while a1 > a0:
            a1 -= 2 * math.pi
        delta = a0 - a1

    if delta <= 1e-6:
        return ""

    # Split full circles or >= 180 deg arcs into 2 segments to avoid SVG degeneracy.
    segments = 2 if delta >= math.pi * 0.99 else 1
    step = (a1 - a0) / segments
    sweep = 0 if ccw else 1
    cmds: list[str] = []
    for i in range(segments):
        end_a = a0 + step * (i + 1)
        ex = cx + r * math.cos(end_a)
        ey = cy + r * math.sin(end_a)
        large = 1 if abs(step) > math.pi else 0
        cmds.append(f"A {_fmt(r)} {_fmt(r)} 0 {large} {sweep} {_fmt(ex)} {_fmt(ey)}")
    return " ".join(cmds)


def build_glyph_paths() -> dict[str, tuple[float, str]]:
    """Exact 100-unit cap-height geometric glyphs matching meteorbounce-glyphs.ts."""
    bx, by = _circle_intersect_right(37, 26, 26, 40, 71, 29)
    b_top_a = math.atan2(by - 26, bx - 37)
    b_bot_a = math.atan2(by - 71, bx - 40)

    # M (w=84)
    d_M = (
        "M 0 100 L 0 0 L 18 0 L 42 46 L 66 0 L 84 0 L 84 100 L 66 100 "
        "L 66 36 L 47 74 L 37 74 L 18 36 L 18 100 Z"
    )

    # B (w=70) — exact liquidbounce-engine geometry (even-odd cutouts)
    d_B = " ".join([
        "M 0 0 L 37 0",
        _arc_cmd(37, 26, 26, -math.pi / 2, b_top_a, False),
        _arc_cmd(40, 71, 29, b_bot_a, math.pi / 2, False),
        "L 0 100 Z",
        "M 18 15 L 18 37 L 36 37",
        _arc_cmd(36, 26, 11, math.pi / 2, -math.pi / 2, True),
        "Z",
        "M 18 56 L 18 85 L 39 85",
        _arc_cmd(39, 70.5, 14.5, math.pi / 2, -math.pi / 2, True),
        "Z",
    ])

    # e (w=67)
    cx, cy, R, r = 34, 66, 34, 18
    open_a = 0.56
    bar_bot_y, bar_top_y = 72, 58
    a_outer_bar = math.asin((bar_bot_y - cy) / R)
    a_inner_bar = math.asin((bar_bot_y - cy) / r)
    a_top_r = math.asin((bar_top_y - cy) / r)
    a_top_l = math.pi - a_top_r
    d_e = " ".join([
        f"M {_fmt(cx + R * math.cos(open_a))} {_fmt(cy + R * math.sin(open_a))}",
        _arc_cmd(cx, cy, R, open_a, 2 * math.pi + a_outer_bar, False),
        f"L {_fmt(cx - r * math.cos(a_inner_bar))} {_fmt(bar_bot_y)}",
        _arc_cmd(cx, cy, r, math.pi - a_inner_bar, open_a, True),
        "Z",
        f"M {_fmt(cx + r * math.cos(a_top_r))} {_fmt(bar_top_y)}",
        _arc_cmd(cx, cy, r, a_top_r, a_top_l, True),
        "Z",
    ])

    # t (w=46) — 16u uniform stem + rounded bottom hook matching u/n
    d_t = " ".join([
        "M 12 12 L 28 12 L 28 32 L 43 32 L 43 47 L 28 47 L 28 78",
        _arc_cmd(34, 78, 6, math.pi, math.pi / 2, True),
        "L 45 84 L 45 100 L 34 100",
        _arc_cmd(34, 78, 22, math.pi / 2, math.pi, False),
        "L 12 47 L 0 47 L 0 32 L 12 32 Z",
    ])

    # o (w=68)
    d_o = " ".join([
        "M 68 66",
        _arc_cmd(34, 66, 34, 0, 2 * math.pi, False),
        "Z",
        "M 52 66",
        _arc_cmd(34, 66, 18, 0, 2 * math.pi, True),
        "Z",
    ])

    # r (w=44) — geometric shoulder arch matching n (cx=30, cy=61, R=30, r=14)
    r_left = math.pi + math.acos(14 / 30)
    r_end = -1.12
    d_r = " ".join([
        "M 0 32 L 16 32",
        f"L 16 {_fmt(61 - 30 * math.sin(math.acos(14 / 30)))}",
        _arc_cmd(30, 61, 30, r_left, r_end, False),
        f"L {_fmt(30 + 14 * math.cos(r_end))} {_fmt(61 + 14 * math.sin(r_end))}",
        _arc_cmd(30, 61, 14, r_end, math.pi, True),
        "L 16 100 L 0 100 Z",
    ])

    # u (w=60)
    u_right = math.acos(14 / 30)
    d_u = " ".join([
        "M 0 32 L 16 32 L 16 70",
        _arc_cmd(30, 70, 14, math.pi, 0, True),
        "L 44 32 L 60 32 L 60 100 L 44 100",
        f"L 44 {_fmt(70 + 30 * math.sin(u_right))}",
        _arc_cmd(30, 70, 30, u_right, math.pi, False),
        "Z",
    ])

    # n (w=60)
    n_left = math.pi + math.acos(14 / 30)
    d_n = " ".join([
        "M 0 32 L 16 32",
        f"L 16 {_fmt(61 - 30 * math.sin(math.acos(14 / 30)))}",
        _arc_cmd(30, 61, 30, n_left, 0, False),
        "L 60 100 L 44 100 L 44 61",
        _arc_cmd(30, 61, 14, 0, math.pi, True),
        "L 16 100 L 0 100 Z",
    ])

    # c (w=61)
    c_open = 0.64
    d_c = " ".join([
        f"M {_fmt(34 + 34 * math.cos(c_open))} {_fmt(66 + 34 * math.sin(c_open))}",
        _arc_cmd(34, 66, 34, c_open, 2 * math.pi - c_open, False),
        f"L {_fmt(34 + 18 * math.cos(-c_open))} {_fmt(66 + 18 * math.sin(-c_open))}",
        _arc_cmd(34, 66, 18, -c_open, c_open, True),
        "Z",
    ])

    return {
        "M": (84.0, d_M),
        "B": (70.0, d_B),
        "e": (67.0, d_e),
        "t": (46.0, d_t),
        "o": (68.0, d_o),
        "r": (44.0, d_r),
        "u": (60.0, d_u),
        "n": (60.0, d_n),
        "c": (61.0, d_c),
    }


def four_point_star_path(
    cx: float, cy: float, outer_r: float, inner_r: float, rot: float = 0.0
) -> str:
    parts: list[str] = []
    for i in range(4):
        a1 = rot + i * math.pi / 2
        a2 = rot + (i + 0.5) * math.pi / 2
        a3 = rot + (i + 1.0) * math.pi / 2
        x1, y1 = cx + math.cos(a1) * outer_r, cy + math.sin(a1) * outer_r
        x2, y2 = cx + math.cos(a2) * inner_r, cy + math.sin(a2) * inner_r
        x3, y3 = cx + math.cos(a3) * outer_r, cy + math.sin(a3) * outer_r
        if i == 0:
            parts.append(f"M {_fmt(x1)} {_fmt(y1)}")
        parts.append(f"Q {_fmt(x2)} {_fmt(y2)} {_fmt(x3)} {_fmt(y3)}")
    parts.append("Z")
    return " ".join(parts)


def word_paths_svg(
    glyphs: dict[str, tuple[float, str]],
    text: str,
    tracking: float,
    fill: str,
    stroke: str | None = None,
    stroke_w: float = 1.4,
) -> tuple[float, str]:
    x = 0.0
    elems: list[str] = []
    stroke_attr = f' stroke="{stroke}" stroke-width="{_fmt(stroke_w)}" stroke-linejoin="round"' if stroke else ""
    for idx, ch in enumerate(text):
        w, d = glyphs[ch]
        elems.append(
            f'<path d="{d}" transform="translate({_fmt(x)}, 0)" fill="{fill}" fill-rule="evenodd"{stroke_attr}/>'
        )
        x += w + (tracking if idx + 1 < len(text) else 0.0)
    return x, "\n      ".join(elems)


def build_app_icon_svg(glyphs: dict[str, tuple[float, str]], small_16: bool = False) -> str:
    """Square 256x256 flagship MeteorBounce badge: sculpted MB + blueish-purple water reflection + blazing red meteor."""
    m_w, m_d = glyphs["M"]
    b_w, b_d = glyphs["B"]
    gap = 10.0 if small_16 else 12.0
    total_w = m_w + gap + b_w
    scale = 1.24 if small_16 else 1.08
    ox = (256.0 - total_w * scale) * 0.5
    oy = 76.0 if small_16 else 74.0
    water_y = 178.0

    star_x, star_y = (196.0, 62.0) if not small_16 else (200.0, 58.0)
    star_outer = 34.0 if small_16 else 30.0
    star_inner = 7.2 if small_16 else 5.4
    star_main = four_point_star_path(star_x, star_y, star_outer, star_inner, 0.08)
    star_cross = four_point_star_path(star_x, star_y, star_outer * 0.55, star_inner * 0.65, math.pi / 4 + 0.08)
    spark_a = four_point_star_path(star_x - 32.0, star_y - 22.0, 9.0, 2.0, 0.15)
    spark_b = four_point_star_path(54.0, 54.0, 10.5, 2.2, -0.1)

    return f"""<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 256 256">
  <defs>
    <clipPath id="cardClip">
      <rect x="8" y="8" width="240" height="240" rx="56" ry="56"/>
    </clipPath>
    <clipPath id="waterClip">
      <path d="M 8 {_fmt(water_y)} Q 76 {_fmt(water_y - 10)}, 134 {_fmt(water_y + 2)} T 248 {_fmt(water_y - 4)} L 248 248 L 8 248 Z"/>
    </clipPath>
    <radialGradient id="bgAura" cx="46%" cy="54%" r="72%">
      <stop offset="0%" stop-color="#2e186e"/>
      <stop offset="46%" stop-color="#150d3b"/>
      <stop offset="82%" stop-color="#09061c"/>
      <stop offset="100%" stop-color="#04020c"/>
    </radialGradient>
    <radialGradient id="indigoNebula" cx="24%" cy="22%" r="58%">
      <stop offset="0%" stop-color="#6b4dff" stop-opacity="0.34"/>
      <stop offset="55%" stop-color="#4c2ec4" stop-opacity="0.12"/>
      <stop offset="100%" stop-color="#09061c" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="glassSheen" x1="0" y1="8" x2="0" y2="112" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ffffff" stop-opacity="0.16"/>
      <stop offset="55%" stop-color="#c9b8ff" stop-opacity="0.04"/>
      <stop offset="100%" stop-color="#ffffff" stop-opacity="0"/>
    </linearGradient>
    <radialGradient id="redGlow" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#fff4ee" stop-opacity="0.98"/>
      <stop offset="26%" stop-color="#ff4d42" stop-opacity="0.78"/>
      <stop offset="62%" stop-color="#d91c24" stop-opacity="0.28"/>
      <stop offset="100%" stop-color="#d91c24" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="mGrad" x1="0" y1="0" x2="0" y2="100" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ffffff"/>
      <stop offset="48%" stop-color="#e2d4ff"/>
      <stop offset="100%" stop-color="#9678e8"/>
    </linearGradient>
    <linearGradient id="bGrad" x1="0" y1="0" x2="0" y2="100" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d8a8ff"/>
      <stop offset="46%" stop-color="#8b48e8"/>
      <stop offset="100%" stop-color="#5332c2"/>
    </linearGradient>
    <linearGradient id="waterGrad" x1="0" y1="172" x2="0" y2="256" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#2c2478" stop-opacity="0.96"/>
      <stop offset="42%" stop-color="#161248" stop-opacity="0.98"/>
      <stop offset="100%" stop-color="#060518"/>
    </linearGradient>
    <linearGradient id="crestGrad" x1="16" y1="0" x2="240" y2="0" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#5e64ff" stop-opacity="0.5"/>
      <stop offset="36%" stop-color="#9b8cff" stop-opacity="0.95"/>
      <stop offset="56%" stop-color="#e5dcff" stop-opacity="1"/>
      <stop offset="80%" stop-color="#ff6e60" stop-opacity="0.94"/>
      <stop offset="100%" stop-color="#6b5cff" stop-opacity="0.45"/>
    </linearGradient>
    <linearGradient id="trailGrad" x1="250" y1="12" x2="188" y2="68" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d91c24" stop-opacity="0"/>
      <stop offset="42%" stop-color="#e62b30" stop-opacity="0.42"/>
      <stop offset="78%" stop-color="#ff5a4d" stop-opacity="0.86"/>
      <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.98"/>
    </linearGradient>
    <radialGradient id="waterReflIndigo" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#7c7dff" stop-opacity="0.42"/>
      <stop offset="60%" stop-color="#6948e0" stop-opacity="0.16"/>
      <stop offset="100%" stop-color="#4829a8" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="waterReflRed" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#ff5e52" stop-opacity="0.5"/>
      <stop offset="62%" stop-color="#d91c24" stop-opacity="0.18"/>
      <stop offset="100%" stop-color="#d91c24" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="borderGrad" x1="12" y1="12" x2="244" y2="244" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d8c4ff" stop-opacity="0.82"/>
      <stop offset="36%" stop-color="#8b5cf6" stop-opacity="0.62"/>
      <stop offset="72%" stop-color="#5a56e8" stop-opacity="0.52"/>
      <stop offset="100%" stop-color="#ff5b4d" stop-opacity="0.72"/>
    </linearGradient>
  </defs>

  <g clip-path="url(#cardClip)">
    <rect x="8" y="8" width="240" height="240" fill="url(#bgAura)"/>
    <rect x="8" y="8" width="240" height="240" fill="url(#indigoNebula)"/>

    <!-- Subtle top glass dome catchlight -->
    <ellipse cx="128" cy="24" rx="116" ry="52" fill="url(#glassSheen)"/>

    <!-- Ambient red meteor halo -->
    <circle cx="{_fmt(star_x)}" cy="{_fmt(star_y)}" r="72" fill="url(#redGlow)"/>

    <!-- Curved blazing meteor plasma arc entering from top-right -->
    <path d="M 252 14 Q 226 30, {_fmt(star_x + 4)} {_fmt(star_y + 5)} L {_fmt(star_x - 5)} {_fmt(star_y - 4)} Q 220 22, 246 8 Z" fill="url(#trailGrad)"/>

    <!-- Soft drop shadow behind MB -->
    <g transform="translate({_fmt(ox)}, {_fmt(oy + 5)}) scale({_fmt(scale)})" opacity="0.45">
      <path d="{m_d}" fill="#050312" fill-rule="evenodd"/>
      <path d="{b_d}" transform="translate({_fmt(m_w + gap)}, 0)" fill="#050312" fill-rule="evenodd"/>
    </g>

    <!-- Geometric MB monogram rising cleanly out of the blueish-purple waterline -->
    <g transform="translate({_fmt(ox)}, {_fmt(oy)}) scale({_fmt(scale)})">
      <path d="{m_d}" fill="url(#mGrad)" fill-rule="evenodd" stroke="rgba(255,250,255,0.55)" stroke-width="1.4" stroke-linejoin="round"/>
      <path d="{b_d}" transform="translate({_fmt(m_w + gap)}, 0)" fill="url(#bGrad)" fill-rule="evenodd" stroke="rgba(220,186,255,0.58)" stroke-width="1.4" stroke-linejoin="round"/>
    </g>

    <!-- Blueish-purple twilight water body -->
    <path d="M 8 {_fmt(water_y)} Q 76 {_fmt(water_y - 10)}, 134 {_fmt(water_y + 2)} T 248 {_fmt(water_y - 4)} L 248 248 L 8 248 Z" fill="url(#waterGrad)"/>

    <!-- Mirrored MB water reflection clipped inside water -->
    <g clip-path="url(#waterClip)" opacity="0.28">
      <g transform="translate({_fmt(ox)}, {_fmt(water_y * 2 - oy + 6)}) scale({_fmt(scale)}, {_fmt(-scale * 0.62)})">
        <path d="{m_d}" fill="#b8b4ff" fill-rule="evenodd"/>
        <path d="{b_d}" transform="translate({_fmt(m_w + gap)}, 0)" fill="#8d78ff" fill-rule="evenodd"/>
      </g>
    </g>

    <!-- Blueish-purple + crimson water reflections & shimmering ripples -->
    <ellipse cx="128" cy="{_fmt(water_y + 24)}" rx="96" ry="20" fill="url(#waterReflIndigo)"/>
    <ellipse cx="{_fmt(star_x - 8)}" cy="{_fmt(water_y + 18)}" rx="46" ry="14" fill="url(#waterReflRed)"/>
    <path d="M 38 {_fmt(water_y + 22)} Q 96 {_fmt(water_y + 17)}, 154 {_fmt(water_y + 23)} T 226 {_fmt(water_y + 19)}" fill="none" stroke="#9e9bff" stroke-opacity="0.32" stroke-width="2.2" stroke-linecap="round"/>

    <!-- Glowing blueish-purple water crest -->
    <path d="M 8 {_fmt(water_y)} Q 76 {_fmt(water_y - 10)}, 134 {_fmt(water_y + 2)} T 248 {_fmt(water_y - 4)}" fill="none" stroke="url(#crestGrad)" stroke-width="5" stroke-linecap="round"/>
    <path d="M 28 {_fmt(water_y - 1)} Q 84 {_fmt(water_y - 9)}, 134 {_fmt(water_y + 1)} T 228 {_fmt(water_y - 4)}" fill="none" stroke="#f4f0ff" stroke-opacity="0.62" stroke-width="1.6" stroke-linecap="round"/>

    <!-- Secondary subtle starlight sparks -->
    <path d="{spark_a}" fill="#ff9484" opacity="0.72"/>
    <path d="{spark_b}" fill="#cfc4ff" opacity="0.58"/>

    <!-- Hero fiery red 4-point meteor star -->
    <path d="{star_cross}" fill="#ff7362" opacity="0.82"/>
    <path d="{star_main}" fill="#ff4d42" stroke="#ffe0d8" stroke-width="2.2" stroke-linejoin="round"/>
    <circle cx="{_fmt(star_x)}" cy="{_fmt(star_y)}" r="{_fmt(star_inner * 1.15)}" fill="#fff6f2"/>
  </g>

  <rect x="10" y="10" width="236" height="236" rx="54" ry="54" fill="none" stroke="url(#borderGrad)" stroke-width="4.2"/>
</svg>
"""


def build_menu_emblem_svg(glyphs: dict[str, tuple[float, str]]) -> str:
    """34x34 transparent MB + blueish-purple wave + 4-point red meteor cutout (safe for mask-image AND direct <img>)."""
    m_w, m_d = glyphs["M"]
    b_w, b_d = glyphs["B"]
    gap = 12.0
    total_w = m_w + gap + b_w
    scale = 0.34
    ox = (64.0 - total_w * scale) * 0.5
    oy = 17.0
    star_main = four_point_star_path(52.5, 11.5, 8.8, 2.0, 0.08)
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="34" height="34" viewBox="0 0 64 64" fill="none">
  <g transform="translate({_fmt(ox)}, {_fmt(oy)}) scale({_fmt(scale)})">
    <path d="{m_d}" fill="#e2d4ff" fill-rule="evenodd"/>
    <path d="{b_d}" transform="translate({_fmt(m_w + gap)}, 0)" fill="#8641d9" fill-rule="evenodd"/>
  </g>
  <path d="M 5 55 Q 24 49.5, 36 54 T 59 51.5" stroke="#8a82ff" stroke-width="3.2" stroke-linecap="round" fill="none"/>
  <path d="{star_main}" fill="#ff4d42"/>
</svg>
"""


def build_banner_svg(glyphs: dict[str, tuple[float, str]]) -> str:
    """1920x721 transparent-background MeteorBounce sculpted wordmark + blueish-purple water crest + fiery red meteors."""
    tracking = 8.5
    w1, p1 = word_paths_svg(glyphs, "Meteor", tracking, "url(#meteorGrad)", "rgba(250,242,255,0.48)", 1.5)
    w2, p2 = word_paths_svg(glyphs, "Bounce", tracking, "url(#bounceGrad)", "rgba(216,174,255,0.56)", 1.5)
    _, p1_ref = word_paths_svg(glyphs, "Meteor", tracking, "#9b96ff")
    _, p2_ref = word_paths_svg(glyphs, "Bounce", tracking, "#7b52e8")
    word_gap = 12.0
    total_w = w1 + word_gap + w2
    scale = 1.98
    ox = (1920.0 - total_w * scale) * 0.5
    oy = 228.0
    water_y = oy + 100.0 * scale + 20.0

    m1_x, m1_y = 1590.0, 142.0
    m2_x, m2_y = 330.0, 174.0
    m3_x, m3_y = 1135.0, 128.0
    s1 = four_point_star_path(m1_x, m1_y, 54, 8.6, 0.08)
    s1c = four_point_star_path(m1_x, m1_y, 30, 4.8, math.pi / 4 + 0.08)
    s2 = four_point_star_path(m2_x, m2_y, 34, 5.4, 0.14)
    s3 = four_point_star_path(m3_x, m3_y, 23, 3.9, -0.16)

    return f"""<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="1920" height="721" viewBox="0 0 1920 721">
  <defs>
    <linearGradient id="meteorGrad" x1="0" y1="0" x2="0" y2="100" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ffffff"/>
      <stop offset="48%" stop-color="#ded0ff"/>
      <stop offset="100%" stop-color="#8b70d8"/>
    </linearGradient>
    <linearGradient id="bounceGrad" x1="0" y1="0" x2="0" y2="100" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#dcaeff"/>
      <stop offset="48%" stop-color="#8641d9"/>
      <stop offset="100%" stop-color="#4e30b8"/>
    </linearGradient>
    <linearGradient id="crestLine" x1="110" y1="0" x2="1810" y2="0" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#5d68ff" stop-opacity="0"/>
      <stop offset="18%" stop-color="#7678ff" stop-opacity="0.78"/>
      <stop offset="48%" stop-color="#e3d8ff" stop-opacity="0.98"/>
      <stop offset="72%" stop-color="#ff6659" stop-opacity="0.92"/>
      <stop offset="86%" stop-color="#7668ff" stop-opacity="0.72"/>
      <stop offset="100%" stop-color="#5d68ff" stop-opacity="0"/>
    </linearGradient>
    <radialGradient id="underGlow" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#7c78ff" stop-opacity="0.38"/>
      <stop offset="52%" stop-color="#5a3ed6" stop-opacity="0.16"/>
      <stop offset="100%" stop-color="#060418" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="redWaterGlow" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#ff5d52" stop-opacity="0.4"/>
      <stop offset="55%" stop-color="#d91c24" stop-opacity="0.14"/>
      <stop offset="100%" stop-color="#d91c24" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="redHalo" cx="50%" cy="50%" r="50%">
      <stop offset="0%" stop-color="#fff4ee" stop-opacity="0.96"/>
      <stop offset="28%" stop-color="#ff4d42" stop-opacity="0.62"/>
      <stop offset="68%" stop-color="#d91c24" stop-opacity="0.2"/>
      <stop offset="100%" stop-color="#d91c24" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="trail1" x1="1770" y1="28" x2="1590" y2="142" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d91c24" stop-opacity="0"/>
      <stop offset="55%" stop-color="#ff4d42" stop-opacity="0.68"/>
      <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.96"/>
    </linearGradient>
    <linearGradient id="trail2" x1="205" y1="82" x2="330" y2="174" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d91c24" stop-opacity="0"/>
      <stop offset="60%" stop-color="#ff4d42" stop-opacity="0.56"/>
      <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.92"/>
    </linearGradient>
    <linearGradient id="trail3" x1="1220" y1="62" x2="1135" y2="128" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d91c24" stop-opacity="0"/>
      <stop offset="64%" stop-color="#ff4d42" stop-opacity="0.5"/>
      <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.9"/>
    </linearGradient>
    <linearGradient id="reflFade" x1="0" y1="{_fmt(water_y)}" x2="0" y2="{_fmt(water_y + 135)}" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#ffffff" stop-opacity="0.32"/>
      <stop offset="70%" stop-color="#ffffff" stop-opacity="0.06"/>
      <stop offset="100%" stop-color="#ffffff" stop-opacity="0"/>
    </linearGradient>
    <mask id="reflMask">
      <rect x="0" y="{_fmt(water_y)}" width="1920" height="170" fill="url(#reflFade)"/>
    </mask>
  </defs>

  <!-- Soft blueish-purple + red water horizon reflection below the wordmark -->
  <ellipse cx="960" cy="{_fmt(water_y + 22)}" rx="840" ry="86" fill="url(#underGlow)"/>
  <ellipse cx="{_fmt(m1_x - 30)}" cy="{_fmt(water_y + 14)}" rx="220" ry="32" fill="url(#redWaterGlow)"/>

  <!-- Subtle inverted wordmark reflection on the blueish-purple water -->
  <g mask="url(#reflMask)">
    <g transform="translate({_fmt(ox)}, {_fmt(water_y + 205)}) scale({_fmt(scale)}, {_fmt(-scale * 0.56)})">
      <g>{p1_ref}</g>
      <g transform="translate({_fmt(w1 + word_gap)}, 0)">{p2_ref}</g>
    </g>
  </g>

  <!-- Geometric MeteorBounce wordmark -->
  <g transform="translate({_fmt(ox)}, {_fmt(oy)}) scale({_fmt(scale)})">
    <g>{p1}</g>
    <g transform="translate({_fmt(w1 + word_gap)}, 0)">{p2}</g>
  </g>

  <!-- Glowing blueish-purple water crest curve -->
  <path d="M 110 {_fmt(water_y + 6)} Q 540 {_fmt(water_y - 16)}, 960 {_fmt(water_y + 2)} T 1810 {_fmt(water_y - 4)}"
        fill="none" stroke="url(#crestLine)" stroke-width="6.8" stroke-linecap="round"/>
  <path d="M 240 {_fmt(water_y + 22)} Q 640 {_fmt(water_y + 8)}, 1020 {_fmt(water_y + 18)} T 1680 {_fmt(water_y + 12)}"
        fill="none" stroke="#8580ff" stroke-opacity="0.38" stroke-width="2.6" stroke-linecap="round"/>

  <!-- Fiery red meteors with glowing plasma trails -->
  <circle cx="{_fmt(m1_x)}" cy="{_fmt(m1_y)}" r="110" fill="url(#redHalo)"/>
  <polygon points="1770,26 1780,40 1596,150 1584,136" fill="url(#trail1)"/>
  <path d="{s1c}" fill="#ff7c68" opacity="0.76"/>
  <path d="{s1}" fill="#ff4d42" stroke="#ffe0d8" stroke-width="3" stroke-linejoin="round"/>
  <circle cx="{_fmt(m1_x)}" cy="{_fmt(m1_y)}" r="10.5" fill="#fff6f2"/>

  <circle cx="{_fmt(m2_x)}" cy="{_fmt(m2_y)}" r="68" fill="url(#redHalo)" opacity="0.84"/>
  <polygon points="202,80 210,70 336,170 326,180" fill="url(#trail2)"/>
  <path d="{s2}" fill="#ff4d42" stroke="#ffe0d8" stroke-width="2.2" stroke-linejoin="round"/>
  <circle cx="{_fmt(m2_x)}" cy="{_fmt(m2_y)}" r="6.4" fill="#fff6f2"/>

  <circle cx="{_fmt(m3_x)}" cy="{_fmt(m3_y)}" r="46" fill="url(#redHalo)" opacity="0.74"/>
  <polygon points="1220,60 1226,68 1138,132 1131,124" fill="url(#trail3)"/>
  <path d="{s3}" fill="#ff5448" stroke="#ffe0d8" stroke-width="1.8" stroke-linejoin="round"/>
  <circle cx="{_fmt(m3_x)}" cy="{_fmt(m3_y)}" r="4.4" fill="#fff6f2"/>
</svg>
"""


def build_purple_background_svg() -> str:
    """1920x1080 MeteorBounce royal-purple + indigo-violet aurora mountain backdrop (replaces old blue-teal PNG)."""
    stars = [
        (165, 118, 2.2, 0.72), (340, 210, 1.6, 0.55), (520, 92, 2.4, 0.8),
        (710, 168, 1.8, 0.62), (890, 84, 1.5, 0.5), (1080, 146, 2.5, 0.78),
        (1260, 102, 1.7, 0.6), (1440, 192, 2.2, 0.74), (1625, 114, 1.9, 0.68),
        (1785, 165, 2.1, 0.7), (260, 320, 1.4, 0.45), (615, 285, 1.6, 0.52),
        (985, 248, 1.5, 0.48), (1350, 275, 1.8, 0.55), (1710, 290, 1.5, 0.45),
    ]
    star_elems = "\n  ".join(
        f'<circle cx="{x}" cy="{y}" r="{r}" fill="#efe6ff" opacity="{a}"/>'
        for x, y, r, a in stars
    )
    # Subtle distant red meteor spark in upper-right sky
    m_star = four_point_star_path(1540, 178, 12, 2.4, 0.12)
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="1920" height="1080" viewBox="0 0 1920 1080">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1080" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#070312"/>
      <stop offset="38%" stop-color="#150830"/>
      <stop offset="72%" stop-color="#281154"/>
      <stop offset="100%" stop-color="#0c051c"/>
    </linearGradient>
    <radialGradient id="auroraLeft" cx="24%" cy="34%" r="48%">
      <stop offset="0%" stop-color="#7c3aed" stop-opacity="0.52"/>
      <stop offset="48%" stop-color="#4c2ec4" stop-opacity="0.24"/>
      <stop offset="100%" stop-color="#150830" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="auroraCenter" cx="56%" cy="28%" r="44%">
      <stop offset="0%" stop-color="#9d50ff" stop-opacity="0.46"/>
      <stop offset="50%" stop-color="#5b34cc" stop-opacity="0.22"/>
      <stop offset="100%" stop-color="#150830" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="auroraRight" cx="82%" cy="42%" r="46%">
      <stop offset="0%" stop-color="#a855f7" stop-opacity="0.44"/>
      <stop offset="52%" stop-color="#6d28d9" stop-opacity="0.2"/>
      <stop offset="100%" stop-color="#150830" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="horizonGlow" cx="50%" cy="76%" r="58%">
      <stop offset="0%" stop-color="#8b5cf6" stop-opacity="0.42"/>
      <stop offset="52%" stop-color="#5b21b6" stop-opacity="0.18"/>
      <stop offset="100%" stop-color="#090415" stop-opacity="0"/>
    </radialGradient>
    <linearGradient id="skyStreak" x1="1620" y1="120" x2="1540" y2="178" gradientUnits="userSpaceOnUse">
      <stop offset="0%" stop-color="#d91c24" stop-opacity="0"/>
      <stop offset="65%" stop-color="#ff4d42" stop-opacity="0.55"/>
      <stop offset="100%" stop-color="#fff0e8" stop-opacity="0.9"/>
    </linearGradient>
  </defs>

  <rect width="1920" height="1080" fill="url(#sky)"/>
  <ellipse cx="460" cy="360" rx="760" ry="380" fill="url(#auroraLeft)"/>
  <ellipse cx="1080" cy="310" rx="740" ry="340" fill="url(#auroraCenter)"/>
  <ellipse cx="1580" cy="440" rx="680" ry="360" fill="url(#auroraRight)"/>
  <ellipse cx="960" cy="820" rx="1150" ry="320" fill="url(#horizonGlow)"/>

  {star_elems}
  <polygon points="1622,118 1626,123 1543,181 1538,176" fill="url(#skyStreak)"/>
  <path d="{m_star}" fill="#ff5448"/>
  <circle cx="1540" cy="178" r="2.2" fill="#fff4ee"/>

  <!-- 5 layered deep obsidian-purple mountain ridges -->
  <path d="M 0 770 L 140 690 L 290 735 L 470 645 L 650 720 L 840 658 L 1030 715 L 1240 622 L 1445 718 L 1640 660 L 1810 725 L 1920 695 L 1920 1080 L 0 1080 Z" fill="#2c1758" opacity="0.88"/>
  <path d="M 0 835 L 185 748 L 365 812 L 560 726 L 755 802 L 950 742 L 1165 818 L 1365 718 L 1575 798 L 1765 738 L 1920 792 L 1920 1080 L 0 1080 Z" fill="#1e0f40" opacity="0.94"/>
  <path d="M 0 892 L 220 822 L 430 880 L 655 812 L 880 874 L 1110 826 L 1340 886 L 1565 818 L 1790 872 L 1920 842 L 1920 1080 L 0 1080 Z" fill="#14092c"/>
  <path d="M 0 955 L 260 908 L 540 948 L 820 898 L 1120 946 L 1430 902 L 1720 944 L 1920 916 L 1920 1080 L 0 1080 Z" fill="#0c051c"/>
  <path d="M 0 1015 L 340 982 L 710 1010 L 1080 978 L 1490 1012 L 1920 985 L 1920 1080 L 0 1080 Z" fill="#06030e"/>
</svg>
"""


def rasterize_svg(svg_text: str, out_png: Path, width: int, height: int) -> None:
    out_png.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", suffix=".svg", delete=False) as tmp:
        tmp.write(svg_text)
        tmp_path = Path(tmp.name)
    try:
        subprocess.run(
            [RSVG_CONVERT, "-w", str(width), "-h", str(height), "-o", str(out_png), str(tmp_path)],
            check=True,
        )
    finally:
        tmp_path.unlink(missing_ok=True)


def build_mac_icns(icon_svg: str, icon16_svg: str, out_icns: Path) -> None:
    out_icns.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmpdir:
        iconset = Path(tmpdir) / "meteorbounce.iconset"
        iconset.mkdir()
        sizes = [
            ("icon_16x16.png", 16, True),
            ("icon_16x16@2x.png", 32, False),
            ("icon_32x32.png", 32, False),
            ("icon_32x32@2x.png", 64, False),
            ("icon_128x128.png", 128, False),
            ("icon_128x128@2x.png", 256, False),
            ("icon_256x256.png", 256, False),
            ("icon_256x256@2x.png", 512, False),
            ("icon_512x512.png", 512, False),
            ("icon_512x512@2x.png", 1024, False),
        ]
        for fname, px, is_small in sizes:
            rasterize_svg(icon16_svg if is_small else icon_svg, iconset / fname, px, px)
        subprocess.run(
            [ICONUTIL, "-c", "icns", str(iconset), "-o", str(out_icns)],
            check=True,
        )


def main() -> None:
    glyphs = build_glyph_paths()
    icon_svg = build_app_icon_svg(glyphs, small_16=False)
    icon16_svg = build_app_icon_svg(glyphs, small_16=True)
    banner_svg = build_banner_svg(glyphs)
    menu_svg = build_menu_emblem_svg(glyphs)
    bg_svg = build_purple_background_svg()

    rasterize_svg(banner_svg, RES / "logo_banner.png", 1920, 721)
    rasterize_svg(icon16_svg, RES / "icon_16x16.png", 16, 16)
    rasterize_svg(icon_svg, RES / "icon_32x32.png", 32, 32)
    rasterize_svg(icon_svg, RES / "icon_64x64.png", 64, 64)
    build_mac_icns(icon_svg, icon16_svg, RES / "icon_mac.icns")
    rasterize_svg(bg_svg, LB / "src-theme" / "public" / "backgrounds" / "background.png", 1920, 1080)

    (THEME_IMG / "menu" / "icon-liquidbounce.svg").write_text(menu_svg, encoding="utf-8")
    (THEME_IMG / "lb-logo.svg").write_text(banner_svg, encoding="utf-8")

    print("Generated all MeteorBounce purple + red-meteor assets successfully.")


if __name__ == "__main__":
    main()
