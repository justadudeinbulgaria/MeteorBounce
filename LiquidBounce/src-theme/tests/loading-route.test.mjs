import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import {
    ACTION_HUD_BOTTOM_OFFSET,
    snapshotToLoaderProps,
} from "../src/routes/loading/loading_state.ts";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

test("metadata.json registers 'loading' in overlays and NOT in screens with purple theme colors", () => {
    const metadata = JSON.parse(readThemeFile("public/metadata.json"));
    assert.ok(Array.isArray(metadata.overlays), "metadata.overlays must be an array");
    assert.ok(Array.isArray(metadata.screens), "metadata.screens must be an array");
    assert.ok(metadata.overlays.includes("loading"), "metadata.overlays must contain 'loading'");
    assert.ok(!metadata.screens.includes("loading"), "metadata.screens must NOT contain 'loading'");
    assert.equal(metadata.colors.Accent.toLowerCase(), "#8641d9");
});

test("snapshotToLoaderProps normalizes 0..1 JVM progress into 0..100 engine percentage and reserves action clearance", () => {
    const halfLoaded = snapshotToLoaderProps({
        active: true,
        kind: "level",
        title: "Loading World",
        status: "Preparing chunks (50%)",
        substatus: null,
        progress: 0.5,
        action: "proceed",
        actionLabel: "Proceed",
    });
    assert.equal(halfLoaded.isIndeterminate, false);
    assert.equal(halfLoaded.progressPercent, 50);
    assert.equal(halfLoaded.primaryStatus, "Preparing chunks (50%)");
    assert.equal(halfLoaded.secondaryStatus, "Loading World");
    assert.equal(halfLoaded.hasAction, true);
    assert.equal(halfLoaded.hudBottomOffset, ACTION_HUD_BOTTOM_OFFSET);
    assert.ok(halfLoaded.hudBottomOffset >= 60, "Action button requires >=60px clearance below progress bar");

    const clampedHigh = snapshotToLoaderProps({
        active: true,
        kind: "progress",
        title: "Saving",
        status: "Done",
        progress: 1.4,
    });
    assert.equal(clampedHigh.progressPercent, 100);
    assert.equal(clampedHigh.hasAction, false);
    assert.equal(clampedHigh.hudBottomOffset, 0);

    const indeterminate = snapshotToLoaderProps({
        active: true,
        kind: "connect",
        title: "Connecting to Server",
        status: "Connecting...",
        substatus: "192.0.2.1:25565",
        progress: null,
        action: "cancel",
        actionLabel: "Cancel",
    });
    assert.equal(indeterminate.isIndeterminate, true);
    assert.equal(indeterminate.progressPercent, undefined);
    assert.equal(indeterminate.secondaryStatus, "192.0.2.1:25565");
    assert.equal(indeterminate.hudBottomOffset, ACTION_HUD_BOTTOM_OFFSET);
});

test("App.svelte maps /loading, guards cold-boot loader with sessionStorage, and avoids listener teardown races", () => {
    const appSrc = readThemeFile("src/App.svelte");
    assert.match(appSrc, /import\s+Loading\s+from\s+["']\.\/routes\/loading\/Loading\.svelte["']/);
    assert.match(appSrc, /["']\/loading["']\s*:\s*Loading/);
    assert.match(appSrc, /import\s+MeteorBounceLoader\s+from\s+["']\.\/components\/MeteorBounceLoader\.svelte["']/);
    assert.match(appSrc, /!initialized/);
    assert.match(appSrc, /sessionStorage/);
    assert.match(appSrc, /<MeteorBounceLoader\b/);
});

test("Loading.svelte confirms virtual screen after ready, converts progress via snapshotToLoaderProps, and unlocks actionPending on false", () => {
    const src = readThemeFile("src/routes/loading/Loading.svelte");
    assert.match(src, /fadeInOnStart=\{false\}/);
    assert.match(src, /confirmVirtualScreen\(["']loading["']\)/);
    assert.match(src, /on:ready=/);
    assert.match(src, /getLoadingState\(/);
    assert.match(src, /listen\(["']loadingState["']/);
    assert.match(src, /postLoadingAction\(/);
    assert.match(src, /snapshotToLoaderProps/);
    assert.match(src, /hudBottomOffset=/);
    assert.match(src, /if\s*\(!ok\)/);
    assert.match(src, /stopPropagation/);
});

test("MeteorBounceLoader decouples rendering onto an OffscreenCanvas Web Worker and waits for compositor frames before ready", () => {
    const loaderSrc = readThemeFile("src/components/MeteorBounceLoader.svelte");
    const workerSrc = readThemeFile("src/components/meteorbounce-worker.ts");
    assert.match(loaderSrc, /transferControlToOffscreen/);
    assert.match(loaderSrc, /meteorbounce-worker\.ts/);
    assert.match(loaderSrc, /requestAnimationFrame\(/, "Must wait for main-thread compositor frame after Worker ready");
    assert.match(loaderSrc, /background:\s*transparent/, "Backdrop must stay transparent until Worker paints first frame");
    assert.match(workerSrc, /createMeteorBounceLoader/);
});

test("background.frag animates purple aurora, twinkling stars, red shooting meteors, and mouse parallax", () => {
    const frag = readThemeFile("public/backgrounds/background.frag");
    assert.match(frag, /#version 330/);
    assert.match(frag, /uniform ThemeBackgroundData/);
    assert.match(frag, /starfield/i, "Shader must include animated starfield");
    assert.match(frag, /shootingMeteor/i, "Shader must include animated red shooting meteors");
    assert.match(frag, /\bmouse\b/, "Shader must use mouse uniform for subtle parallax");
    assert.match(frag, /\btime\b/, "Shader must animate continuously with time");
});

test("Title boot transition glides MB logo to header and performs Mario up-right bump + Meteor Bounce reveal", () => {
    const overlaySrc = readThemeFile("src/routes/menu/title/TitleIntroOverlay.svelte");
    const logoSrc = readThemeFile("src/components/LiquidBounceLogo.svelte");
    const headerSrc = readThemeFile("src/routes/menu/common/header/Header.svelte");
    const menuSrc = readThemeFile("src/routes/menu/common/Menu.svelte");

    assert.match(overlaySrc, /\[data-mb-logo-badge\]/);
    assert.match(overlaySrc, /triggerLogoBump/);
    assert.match(logoSrc, /data-mb-logo-badge/);
    assert.match(logoSrc, /@keyframes\s+mb-mario-bump/);
    assert.match(logoSrc, /@keyframes\s+mb-wordmark-pop/);
    assert.match(headerSrc, /bumpKey=\{\$titleBumpCount\}/);
    assert.match(menuSrc, /TitleIntroOverlay/);
});

test("events.ts and rest.ts expose loadingState event and REST helpers", () => {
    const eventsSrc = readThemeFile("src/integration/events.ts");
    const restSrc = readThemeFile("src/integration/rest.ts");

    assert.match(eventsSrc, /loadingState:\s*LoadingStateEvent;/);
    assert.match(eventsSrc, /export interface LoadingSnapshot\b/);
    assert.match(eventsSrc, /export interface LoadingStateEvent\b/);
    assert.match(restSrc, /export async function getLoadingState\(/);
    assert.match(restSrc, /export async function postLoadingAction\(/);
    assert.match(restSrc, /export async function confirmVirtualScreen\(/);
});

test("Title.svelte exposes menu music toggle wired to /client/menuMusic with music icons", () => {
    const titleSrc = readThemeFile("src/routes/menu/title/Title.svelte");
    const restSrc = readThemeFile("src/integration/rest.ts");
    assert.match(titleSrc, /getMenuMusicState/);
    assert.match(titleSrc, /toggleMenuMusicEnabled/);
    assert.match(restSrc, /\/client\/menuMusic/);
    assert.ok(fs.existsSync(path.join(THEME_ROOT, "public/img/menu/icon-music.svg")));
    assert.ok(fs.existsSync(path.join(THEME_ROOT, "public/img/menu/icon-music-off.svg")));
});

test("no stray LiquidBounce #4677ff blue hex remains in src-theme/src or public SVGs", () => {
    const checkDirs = [path.join(THEME_ROOT, "src"), path.join(THEME_ROOT, "public")];
    const offenders = [];
    const walk = (dir) => {
        for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
            const full = path.join(dir, entry.name);
            if (entry.isDirectory()) {
                walk(full);
            } else if (/\.(svelte|ts|scss|css|svg|json|frag)$/.test(entry.name)) {
                const txt = fs.readFileSync(full, "utf8");
                if (/#4677ff/i.test(txt)) {
                    offenders.push(path.relative(THEME_ROOT, full));
                }
            }
        }
    };
    checkDirs.forEach(walk);
    assert.deepEqual(offenders, [], `Found leftover #4677ff blue in: ${offenders.join(", ")}`);
});
