#!/usr/bin/env python3
"""
End-to-end Playwright verification for the MeteorBounce GitHub Pages site (docs/).
Tests desktop (1920x1080, 1280x720), mobile (390x844), reduced-motion, GitHub API
403 fallback, WebGL/Canvas background, MB intro & rapid skip, 2-stage staggered
MainButton swap, all 5 Cosmic Console modals, media loading, and link integrity.
"""

from __future__ import annotations

import functools
import http.server
import json
import os
import socketserver
import threading
from pathlib import Path

from playwright.sync_api import sync_playwright

REPO_ROOT = Path(__file__).resolve().parent.parent
DOCS_DIR = REPO_ROOT / "docs"
GRADLE_PROPS = REPO_ROOT / "LiquidBounce" / "gradle.properties"
CURRENT_VERSION = next(
    (
        line.split("=", 1)[1].strip()
        for line in GRADLE_PROPS.read_text(encoding="utf-8").splitlines()
        if line.startswith("mod_version=")
    ),
    "0.44.0",
) if GRADLE_PROPS.exists() else "0.44.0"
SHOTS_DIR = Path(
    os.environ.get("MB_SITE_SHOTS_DIR", str(REPO_ROOT / "scripts" / "artifacts" / "site-verify"))
)

PASSED = 0
FAILED = 0


def check(cond: bool, name: str, detail: str = "") -> bool:
    global PASSED, FAILED
    if cond:
        PASSED += 1
        print(f"[PASS] {name}" + (f": {detail}" if detail else ""), flush=True)
    else:
        FAILED += 1
        print(f"[FAIL] {name}" + (f": {detail}" if detail else ""), flush=True)
    return cond


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, format: str, *args: object) -> None:
        pass


class ThreadingServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True


def start_docs_server() -> tuple[ThreadingServer, int]:
    handler = functools.partial(QuietHandler, directory=str(DOCS_DIR))
    srv = ThreadingServer(("127.0.0.1", 0), handler)
    port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, port


MOCK_RELEASE = {
    "tag_name": "v0.43.0",
    "name": "MeteorBounce v0.43.0 (Minecraft 26.2)",
    "html_url": "https://github.com/justadudeinbulgaria/MeteorBounce/releases/tag/v0.43.0",
    "published_at": "2026-12-06T18:27:00Z",
    "assets": [
        {
            "name": "meteorbounce-0.43.0.jar",
            "size": 82837504,
            "download_count": 42,
            "browser_download_url": "https://github.com/justadudeinbulgaria/MeteorBounce/releases/download/v0.43.0/meteorbounce-0.43.0.jar",
        },
        {
            "name": "meteorbounce-0.43.0-sources.zip",
            "size": 59768832,
            "browser_download_url": "https://github.com/justadudeinbulgaria/MeteorBounce/releases/download/v0.43.0/meteorbounce-0.43.0-sources.zip",
        },
        {
            "name": "release-manifest.json",
            "size": 486,
            "browser_download_url": "https://github.com/justadudeinbulgaria/MeteorBounce/releases/download/v0.43.0/release-manifest.json",
        },
        {
            "name": "release-manifest.json.sig",
            "size": 89,
            "browser_download_url": "https://github.com/justadudeinbulgaria/MeteorBounce/releases/download/v0.43.0/release-manifest.json.sig",
        },
    ],
}


def main() -> int:
    SHOTS_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Static file contract & palette purity (zero #4677ff)
    required = [
        DOCS_DIR / ".nojekyll",
        DOCS_DIR / "index.html",
        DOCS_DIR / "site" / "style.css",
        DOCS_DIR / "site" / "shader.js",
        DOCS_DIR / "site" / "intro.js",
        DOCS_DIR / "site" / "app.js",
    ]
    missing = [str(p.relative_to(REPO_ROOT)) for p in required if not p.is_file()]
    check(len(missing) == 0, "All required GitHub Pages site files exist", f"missing={missing}")
    if missing:
        print(f"\nSUMMARY: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
        return 1

    blue_hits = []
    for p in required[1:]:
        if "#4677ff" in p.read_text(encoding="utf-8").lower():
            blue_hits.append(p.name)
    check(len(blue_hits) == 0, "Zero LiquidBounce #4677ff blue hex in site files", f"hits={blue_hits}")

    shader_src = (DOCS_DIR / "site" / "shader.js").read_text(encoding="utf-8")
    check(
        "pow((uv.y" not in shader_src and "GL_FRAGMENT_PRECISION_HIGH" in shader_src,
        "GLSL shader avoids undefined pow(negative, 2.0) and guards fragment precision",
    )

    srv, port = start_docs_server()
    base_url = f"http://127.0.0.1:{port}/"
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)

            # 2. Desktop 1920x1080 full flow with live release mock
            ctx = browser.new_context(viewport={"width": 1920, "height": 1080}, device_scale_factor=1)
            page = ctx.new_page()
            console_errors: list[str] = []
            page_errors: list[str] = []
            page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
            page.on("pageerror", lambda e: page_errors.append(str(e)))
            page.route(
                "**/api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest",
                lambda r: r.fulfill(
                    status=200,
                    content_type="application/json",
                    body=json.dumps(MOCK_RELEASE),
                ),
            )

            page.goto(base_url, wait_until="domcontentloaded")
            # Wait for intro to finish cleanly (~2.2s)
            page.wait_for_function(
                "() => getComputedStyle(document.getElementById('intro-overlay')).pointerEvents === 'none'",
                timeout=8000,
            )
            page.wait_for_timeout(450)

            bg_box = page.locator("#bg-canvas").bounding_box()
            check(
                bg_box is not None and bg_box["width"] >= 1918 and bg_box["height"] >= 1078,
                "Background canvas fills 1920x1080 viewport",
                f"bg_box={bg_box}",
            )

            logo_opacity = page.eval_on_selector(
                "[data-mb-logo-badge]", "el => parseFloat(getComputedStyle(el).opacity)"
            )
            check(logo_opacity >= 0.99, "Header MB logo badge visible after intro handoff", f"opacity={logo_opacity}")

            pill_text = page.locator("#version-pill-text").inner_text().strip()
            dl_href = page.locator("#btn-download").get_attribute("href") or ""
            check(
                "v0.43.0" in pill_text and dl_href.endswith("meteorbounce-0.43.0.jar"),
                "Live release metadata populates version pill and direct JAR download URL",
                f"pill={pill_text!r}, href={dl_href}",
            )

            # Check primary external links
            link_map = {
                "#btn-releases": "https://github.com/justadudeinbulgaria/MeteorBounce/releases",
                "#btn-wiki": "https://github.com/justadudeinbulgaria/MeteorBounce/wiki",
                "#btn-install": "https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation",
                "#btn-github": "https://github.com/justadudeinbulgaria/MeteorBounce",
                "#btn-issues": "https://github.com/justadudeinbulgaria/MeteorBounce/issues",
            }
            bad_links = []
            for sel, expected_prefix in link_map.items():
                got = page.locator(sel).get_attribute("href") or ""
                if not got.startswith(expected_prefix):
                    bad_links.append((sel, got))
            check(len(bad_links) == 0, "All primary external links point to exact GitHub targets", f"bad={bad_links}")

            # Ambient audio must default to OFF (no autoplay)
            audio_pressed = page.locator("#toggle-audio-btn").get_attribute("aria-pressed")
            check(audio_pressed == "false", "Ambient audio defaults strictly OFF", f"aria-pressed={audio_pressed}")

            page.screenshot(path=str(SHOTS_DIR / "site_desktop_title.png"))

            # Rapid Replay Intro + Escape skip mid-flight (Review Focus #4)
            page.locator("#replay-intro-btn").click()
            page.wait_for_timeout(250)
            page.keyboard.press("Escape")
            page.wait_for_function(
                "() => getComputedStyle(document.getElementById('intro-overlay')).pointerEvents === 'none'",
                timeout=3000,
            )
            page.wait_for_timeout(150)
            logo_op_after_skip = page.eval_on_selector(
                "[data-mb-logo-badge]", "el => parseFloat(getComputedStyle(el).opacity)"
            )
            check(
                logo_op_after_skip >= 0.99,
                "Replay Intro + Escape mid-flight skips cleanly without hiding badge or blocking clicks",
                f"opacity={logo_op_after_skip}",
            )

            # Toggle Shader OFF and back ON
            shader_btn = page.locator("#toggle-shader-btn")
            s0 = shader_btn.get_attribute("aria-pressed")
            shader_btn.click()
            s1 = shader_btn.get_attribute("aria-pressed")
            shader_btn.click()
            s2 = shader_btn.get_attribute("aria-pressed")
            check(s0 == "true" and s1 == "false" and s2 == "true", "Toggle Shader switches cleanly", f"{s0}->{s1}->{s2}")

            # 2-stage staggered MainButton swap (Primary -> Client Tools) + rapid double-click guard + keyboard focus handoff
            page.locator("#btn-client-tools").focus()
            page.keyboard.press("Enter")
            page.locator("#btn-client-tools").click(force=True)
            leaving_pe = page.eval_on_selector(
                '[data-group="primary"]', "el => getComputedStyle(el).pointerEvents"
            )
            page.wait_for_function(
                "() => document.getElementById('main-buttons').dataset.view === 'client'",
                timeout=3000,
            )
            page.wait_for_timeout(720)
            focused_after_swap = page.evaluate("() => document.activeElement && document.activeElement.id")
            check(
                page.locator("#btn-showcase").is_visible()
                and page.locator("#btn-verify").is_visible()
                and leaving_pe == "none"
                and focused_after_swap == "btn-showcase",
                "Two-stage button swap blocks exiting clicks, completes full stagger, and moves focus to #btn-showcase",
                f"leaving_pe={leaving_pe}, focus={focused_after_swap}",
            )
            page.screenshot(path=str(SHOTS_DIR / "site_desktop_submenu.png"))

            # Open all 5 Cosmic Console modals, verify media + ARIA tabs + focus trap + copy + Escape / backdrop close
            # 2a. Visual Showcase modal
            page.locator("#btn-showcase").click()
            showcase_modal = page.locator('[data-modal="showcase"]')
            showcase_modal.wait_for(state="visible", timeout=3000)
            page.wait_for_timeout(400)
            img_status = page.evaluate("""() => {
                const imgs = Array.from(document.querySelectorAll('[data-modal="showcase"] img'));
                return imgs.map(i => ({src: i.getAttribute('src'), ok: i.complete && i.naturalWidth > 0}));
            }""")
            check(
                len(img_status) >= 4 and all(x["ok"] for x in img_status),
                "Visual Showcase modal loads all media screenshots cleanly",
                f"imgs={img_status}",
            )
            tab_roles = page.evaluate("""() => Array.from(document.querySelectorAll('.thumb-btn')).map(b => ({
                role: b.getAttribute('role'),
                selected: b.getAttribute('aria-selected')
            }))""")
            page.locator('.thumb-btn[data-thumb-index="1"]').click()
            sel_after = page.locator('.thumb-btn[data-thumb-index="1"]').get_attribute("aria-selected")
            page.locator('.thumb-btn[data-thumb-index="0"]').click()
            check(
                all(t["role"] == "tab" for t in tab_roles) and tab_roles[0]["selected"] == "true" and sel_after == "true",
                "Visual Showcase tablist buttons expose role=tab and update aria-selected",
                f"roles={tab_roles}, sel_after={sel_after}",
            )
            # Pull external focus back inside modal on Tab (Review Focus #5)
            page.evaluate("() => document.getElementById('logo-trigger').focus()")
            page.keyboard.press("Tab")
            in_modal = page.evaluate(
                "() => document.querySelector('[data-modal=\"showcase\"] .modal-panel').contains(document.activeElement)"
            )
            check(in_modal, "Modal Tab focus trap pulls external focus back into dialog")
            page.screenshot(path=str(SHOTS_DIR / "site_modal_showcase.png"))
            page.keyboard.press("Escape")
            showcase_modal.wait_for(state="hidden", timeout=3000)
            check(
                page.evaluate("() => document.activeElement && document.activeElement.id === 'btn-showcase'"),
                "Closing Showcase modal with Escape returns keyboard focus to opener",
            )

            # 2b. Verify Ed25519 modal + copy button
            page.locator("#btn-verify").click()
            verify_modal = page.locator('[data-modal="verify"]')
            verify_modal.wait_for(state="visible", timeout=3000)
            verify_text = verify_modal.inner_text()
            check(
                "MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=" in verify_text
                and "3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2" in verify_text,
                "Verify modal displays exact pinned Ed25519 public key and SHA-256 fingerprint",
            )
            page.screenshot(path=str(SHOTS_DIR / "site_modal_verify.png"))
            page.locator("#copy-verify-btn").click()
            page.wait_for_timeout(150)
            copy_label = page.locator("#copy-verify-btn").inner_text()
            check("copied" in copy_label.lower(), "Verify modal copy button confirms copy", f"label={copy_label!r}")
            page.keyboard.press("Escape")
            verify_modal.wait_for(state="hidden", timeout=3000)

            # 2c. Features modal
            page.locator("#btn-features").click()
            feat_modal = page.locator('[data-modal="features"]')
            feat_modal.wait_for(state="visible", timeout=3000)
            feat_text = feat_modal.inner_text()
            check(
                "Anti-Cheat" in feat_text
                and "Tungsten" in feat_text
                and "61" in feat_text
                and "Quick Setup" in feat_text
                and "ViaFabricPlus" in feat_text
                and "Split Client" in feat_text,
                "Engines & Features modal highlights Quick Setup, Anti-Cheat, Tungsten, ViaFabricPlus, Split Client, and 61-tool MCP",
            )
            page.keyboard.press("Escape")
            feat_modal.wait_for(state="hidden", timeout=3000)

            # Return to Primary menu
            page.locator("#btn-back").click()
            page.wait_for_function(
                "() => document.getElementById('main-buttons').dataset.view === 'primary'",
                timeout=3000,
            )
            page.wait_for_timeout(400)

            # 2d. Quick Guide & Credits modals from bottom dock
            page.locator('[data-open-modal="guide"]').click()
            guide_modal = page.locator('[data-modal="guide"]')
            guide_modal.wait_for(state="visible", timeout=3000)
            page.keyboard.press("Escape")
            guide_modal.wait_for(state="hidden", timeout=3000)

            page.locator('[data-open-modal="credits"]').click()
            credits_modal = page.locator('[data-modal="credits"]')
            credits_modal.wait_for(state="visible", timeout=3000)
            credits_text = credits_modal.inner_text()
            check(
                all(k in credits_text for k in ("LiquidBounce", "Meteor Client", "Wurst7-CevAPI", "Anubis", "Tungsten", "UnionClef", "Baritone")),
                "Credits modal lists all upstream open-source projects",
            )
            # Backdrop click closes modal
            credits_modal.click(position={"x": 8, "y": 8})
            credits_modal.wait_for(state="hidden", timeout=3000)
            check(True, "Quick Guide and Credits modals open and close cleanly (Escape + backdrop)")

            check(
                len(console_errors) == 0 and len(page_errors) == 0,
                "Zero console/page errors across full 1920x1080 desktop flow",
                f"console={console_errors}, page={page_errors}",
            )
            ctx.close()

            # 3. GitHub API 403 rate-limit fallback (Review Focus #1)
            ctx_403 = browser.new_context(viewport={"width": 1280, "height": 720}, reduced_motion="reduce")
            page_403 = ctx_403.new_page()
            err_403: list[str] = []
            page_403.on("pageerror", lambda e: err_403.append(str(e)))
            page_403.route(
                "**/api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest",
                lambda r: r.fulfill(status=403, content_type="application/json", body='{"message":"rate limit"}'),
            )
            page_403.goto(base_url, wait_until="domcontentloaded")
            page_403.wait_for_timeout(500)
            overlay_pe = page_403.eval_on_selector(
                "#intro-overlay", "el => getComputedStyle(el).pointerEvents"
            )
            dl_fallback = page_403.locator("#btn-download").get_attribute("href") or ""
            pill_fallback = page_403.locator("#version-pill-text").inner_text().strip()
            check(
                overlay_pe == "none",
                "prefers-reduced-motion skips intro immediately without blocking input",
                f"pointerEvents={overlay_pe}",
            )
            check(
                CURRENT_VERSION in dl_fallback and f"v{CURRENT_VERSION}" in pill_fallback and len(err_403) == 0,
                f"GitHub API 403 falls back cleanly to v{CURRENT_VERSION} with zero page errors",
                f"href={dl_fallback}, pill={pill_fallback!r}, errs={err_403}",
            )
            ctx_403.close()

            # 3b. Untrusted GitHub API / poisoned sessionStorage injection defense (Review Focus #1)
            ctx_xss = browser.new_context(viewport={"width": 1280, "height": 720}, reduced_motion="reduce")
            page_xss = ctx_xss.new_page()
            page_xss.add_init_script("""
                sessionStorage.setItem('mb_site_latest_release_v1', JSON.stringify({
                    ts: Date.now(),
                    rel: {
                        tag: 'v9.9.9',
                        version: '9.9.9',
                        releaseUrl: 'javascript:alert(1)',
                        jarName: 'meteorbounce-1.0.jar; rm -rf /',
                        jarUrl: 'https://evil.example/payload.jar',
                        sourcesUrl: 'javascript:alert(2)',
                        manifestUrl: 'https://evil.example/manifest.json',
                        sigUrl: 'https://evil.example/manifest.sig',
                    }
                }));
            """)
            page_xss.route(
                "**/api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest",
                lambda r: r.fulfill(
                    status=200,
                    content_type="application/json",
                    body=json.dumps({
                        "tag_name": "v9.9.9;evil",
                        "html_url": "javascript:alert(1)",
                        "assets": [
                            {
                                "name": "meteorbounce-9.9.9.jar; id",
                                "browser_download_url": "javascript:alert(2)",
                            }
                        ],
                    }),
                ),
            )
            page_xss.goto(base_url, wait_until="domcontentloaded")
            page_xss.wait_for_timeout(450)
            xss_dl = page_xss.locator("#btn-download").get_attribute("href") or ""
            xss_pill_href = page_xss.locator("#version-pill-link").get_attribute("href") or ""
            xss_cmd = page_xss.locator("#verify-command").inner_text()
            check(
                xss_dl.startswith("https://github.com/justadudeinbulgaria/MeteorBounce/")
                and xss_pill_href.startswith("https://github.com/justadudeinbulgaria/MeteorBounce/")
                and ";" not in xss_cmd
                and "javascript:" not in xss_dl.lower(),
                "Rejects poisoned sessionStorage & malicious API URLs/jarNames back to safe GitHub defaults",
                f"dl={xss_dl}, pill_href={xss_pill_href}",
            )
            ctx_xss.close()

            # 3c. WebGL shader compile failure must fall back cleanly without opaque black lock (Review Focus #2)
            ctx_wgl = browser.new_context(viewport={"width": 1280, "height": 720}, reduced_motion="reduce")
            page_wgl = ctx_wgl.new_page()
            err_wgl: list[str] = []
            page_wgl.on("pageerror", lambda e: err_wgl.append(str(e)))
            page_wgl.add_init_script("""
                const origGetContext = HTMLCanvasElement.prototype.getContext;
                HTMLCanvasElement.prototype.getContext = function(type, opts) {
                    if (type === 'webgl' || type === 'webgl2' || type === 'experimental-webgl') {
                        const ctx = origGetContext.call(this, type, opts);
                        if (!ctx) return null;
                        const origGetShaderParam = ctx.getShaderParameter.bind(ctx);
                        ctx.getShaderParameter = (s, p) => p === ctx.COMPILE_STATUS ? false : origGetShaderParam(s, p);
                        return ctx;
                    }
                    return origGetContext.call(this, type, opts);
                };
            """)
            page_wgl.route(
                "**/api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest",
                lambda r: r.fulfill(status=200, content_type="application/json", body=json.dumps(MOCK_RELEASE)),
            )
            page_wgl.goto(base_url, wait_until="domcontentloaded")
            page_wgl.wait_for_timeout(450)
            wgl_fallback_ok = page_wgl.evaluate("""() => {
                const c = document.getElementById('bg-canvas');
                const ctx2d = c.getContext('2d');
                if (!ctx2d) return { ok: false, reason: 'canvas locked to dead webgl context' };
                const px = ctx2d.getImageData(Math.floor(c.width / 2), Math.floor(c.height / 3), 1, 1).data;
                return { ok: (px[0] + px[1] + px[2]) > 15, rgb: [px[0], px[1], px[2]] };
            }""")
            check(
                wgl_fallback_ok.get("ok") is True and len(err_wgl) == 0,
                "WebGL shader compile failure falls back cleanly to live Canvas2D without locking #bg-canvas",
                f"res={wgl_fallback_ok}, errs={err_wgl}",
            )
            ctx_wgl.close()

            # 4. Mobile 390x844 viewport layout & overflow check (Review Focus #5)
            ctx_mob = browser.new_context(
                viewport={"width": 390, "height": 844},
                device_scale_factor=2,
                reduced_motion="reduce",
            )
            page_mob = ctx_mob.new_page()
            err_mob: list[str] = []
            page_mob.on("pageerror", lambda e: err_mob.append(str(e)))
            page_mob.route(
                "**/api.github.com/repos/justadudeinbulgaria/MeteorBounce/releases/latest",
                lambda r: r.fulfill(status=200, content_type="application/json", body=json.dumps(MOCK_RELEASE)),
            )
            page_mob.goto(base_url, wait_until="domcontentloaded")
            page_mob.wait_for_timeout(500)
            overflow = page_mob.evaluate(
                "() => ({scrollW: document.documentElement.scrollWidth, innerW: window.innerWidth})"
            )
            check(
                overflow["scrollW"] <= overflow["innerW"] + 1 and len(err_mob) == 0,
                "Mobile 390x844 renders with zero horizontal overflow and zero page errors",
                f"overflow={overflow}, errs={err_mob}",
            )
            page_mob.screenshot(path=str(SHOTS_DIR / "site_mobile_390.png"))
            ctx_mob.close()

            browser.close()
    finally:
        srv.shutdown()

    print("\n" + "=" * 70, flush=True)
    print(f"GITHUB PAGES SITE VERIFICATION: {PASSED}/{PASSED + FAILED} PASSED", flush=True)
    print("=" * 70, flush=True)
    return 0 if FAILED == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
