#!/usr/bin/env python3
"""TDD verification suite for MeteorBounce purple + red-meteor branding assets."""
from pathlib import Path
from PIL import Image
import re
import sys

ROOT = Path(__file__).resolve().parent.parent
LB = ROOT / "LiquidBounce"
RES = LB / "src" / "main" / "resources" / "resources" / "liquidbounce"
THEME = LB / "src-theme"


def has_color_pixels(img: Image.Image, predicate, min_count: int = 10) -> bool:
    rgba = img.convert("RGBA")
    count = 0
    for r, g, b, a in rgba.getdata():
        if a > 40 and predicate(r, g, b):
            count += 1
            if count >= min_count:
                return True
    return False


def main() -> None:
    failures: list[str] = []

    def check(cond: bool, msg: str) -> None:
        if not cond:
            failures.append(msg)
            print(f"  [FAIL] {msg}")
        else:
            print(f"  [PASS] {msg}")

    # 1. logo_banner.png: 1920x721 RGBA transparent background with purple + red meteor pixels
    banner_path = RES / "logo_banner.png"
    with Image.open(banner_path) as banner:
        check(banner.size == (1920, 721), f"logo_banner.png size == (1920, 721), got {banner.size}")
        check(banner.mode == "RGBA", f"logo_banner.png mode == RGBA, got {banner.mode}")
        if banner.mode == "RGBA":
            check(banner.getpixel((0, 0))[3] == 0, f"logo_banner.png corner (0,0) transparent, got {banner.getpixel((0, 0))}")
            check(
                has_color_pixels(banner, lambda r, g, b: b > 140 and r > 80 and g < b - 25, 200),
                "logo_banner.png contains purple brand pixels",
            )
            check(
                has_color_pixels(banner, lambda r, g, b: r > 200 and g < 130 and b < 130, 80),
                "logo_banner.png contains fiery red meteor pixels",
            )

    # 2. Exact icon PNG sizes in RGBA
    for name, expected_size in [
        ("icon_16x16.png", (16, 16)),
        ("icon_32x32.png", (32, 32)),
        ("icon_64x64.png", (64, 64)),
    ]:
        p = RES / name
        with Image.open(p) as im:
            check(im.size == expected_size, f"{name} size == {expected_size}, got {im.size}")
            check(im.mode == "RGBA", f"{name} mode == RGBA, got {im.mode}")
            check(
                has_color_pixels(im, lambda r, g, b: r > 180 and g < 120 and b < 120, 2),
                f"{name} contains red meteor accent pixels",
            )

    # 3. macOS .icns Dock icon bundle
    icns_path = RES / "icon_mac.icns"
    check(icns_path.exists(), "icon_mac.icns exists")
    if icns_path.exists():
        data = icns_path.read_bytes()
        check(data[:4] == b"icns" and len(data) > 4096, f"icon_mac.icns valid header & size ({len(data)} bytes)")

    # 4. MixinWindow.java wraps IconSet.getMacIcon gated on SelfDestruct
    mixin_window = (LB / "src/main/java/net/ccbluex/liquidbounce/injection/mixins/blaze3d/MixinWindow.java").read_text()
    check("getMacIcon" in mixin_window and "icon_mac.icns" in mixin_window, "MixinWindow wraps IconSet.getMacIcon with icon_mac.icns")

    # 5. icon-liquidbounce.svg: 34x34 transparent MB + red meteor cutout (no opaque full-bleed dark rect!)
    menu_icon = (THEME / "public/img/menu/icon-liquidbounce.svg").read_text()
    check('width="34"' in menu_icon and 'height="34"' in menu_icon, "icon-liquidbounce.svg has intrinsic 34x34 dimensions")
    check("#8641d9" in menu_icon.lower() and "#ff4d42" in menu_icon.lower(), "icon-liquidbounce.svg uses purple #8641d9 and red #ff4d42")
    check(re.search(r"<rect[^>]*fill=['\"]#040208", menu_icon, re.I) is None, "icon-liquidbounce.svg has no opaque #040208 background rect (mask-image safe)")

    # 6. lb-logo.svg: geometric MeteorBounce + purple + red meteor paths (no <text>)
    lb_logo = (THEME / "public/img/lb-logo.svg").read_text()
    check("<path" in lb_logo and "<text" not in lb_logo, "lb-logo.svg uses pure geometric <path> glyphs (no <text>)")
    check("#8641d9" in lb_logo.lower() and "#ff4d42" in lb_logo.lower(), "lb-logo.svg uses purple #8641d9 and red #ff4d42")

    # 7. LiquidBounceLogo.svelte: preserves 261.263x98 viewBox + prop/slot API, uses geometric paths (no <text>)
    logo_svelte = (THEME / "src/components/LiquidBounceLogo.svelte").read_text()
    check('viewBox="0 0 261.263 98"' in logo_svelte, "LiquidBounceLogo.svelte preserves 261.263x98 viewBox")
    for token in ("badgeFill", "badgeTextFill", "badgeGroupClass", '<slot name="defs"', "<path", "#ff4d42"):
        check(token in logo_svelte, f"LiquidBounceLogo.svelte contains {token}")
    check("<text" not in logo_svelte, "LiquidBounceLogo.svelte replaces <text> with geometric <path> glyphs")

    if failures:
        print(f"\nFAILED: {len(failures)} assertion(s) failed.")
        sys.exit(1)
    print("\nALL ASSET & BRANDING CHECKS PASSED.")


if __name__ == "__main__":
    main()
