import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";

const rootDir = path.resolve(import.meta.dirname, "..");
const repoDir = path.resolve(rootDir, "..");

function readRel(relPath) {
    return fs.readFileSync(path.join(repoDir, relPath), "utf8");
}

test("app.scss maps full bundled Inter weight scale (300-800) accurately and defines typography tokens", () => {
    const appScss = readRel("src-theme/src/app.scss");
    const expectedWeights = [
        { file: "Inter-Light.ttf", weight: "300" },
        { file: "Inter-Regular.ttf", weight: "(?:400|normal)" },
        { file: "Inter-Medium.ttf", weight: "500" },
        { file: "Inter-SemiBold.ttf", weight: "600" },
        { file: "Inter-Bold.ttf", weight: "700" },
        { file: "Inter-ExtraBold.ttf", weight: "800" },
    ];

    for (const { file, weight } of expectedWeights) {
        assert.ok(
            fs.existsSync(path.join(repoDir, "src-theme/public/fonts", file)),
            `Expected bundled font file ${file} to exist`
        );
        const re = new RegExp(
            `@font-face\\s*\\{[\\s\\S]*?${file.replace(".", "\\.")}[\\s\\S]*?font-weight:\\s*${weight}\\s*;[\\s\\S]*?\\}`,
            "m"
        );
        assert.match(appScss, re, `app.scss must map ${file} to font-weight ${weight}`);
    }

    for (const token of [
        "--font-sans:",
        "--font-mono:",
        "--tracking-display:",
        "--tracking-label:",
        "-webkit-font-smoothing: antialiased",
    ]) {
        assert.ok(appScss.includes(token), `app.scss must define ${token}`);
    }
});

test("colors.scss defines Pass 2 glass radius and HUD glass gradient tokens", () => {
    const colors = readRel("src-theme/src/colors.scss");
    for (const token of [
        "--glass-radius-sm:",
        "--glass-radius-md:",
        "--glass-radius-lg:",
        "--hud-glass-background:",
        "--hud-glass-header-background:",
        "--hud-accent-gradient:",
    ]) {
        assert.ok(colors.includes(token), `colors.scss must define ${token}`);
    }
});

test("All 42 refreshed cosmic geometric SVGs satisfy size, viewBox, stroke/color, and TabGUI parity contracts", () => {
    const monochromeSvgs = [
        // 14 Menu icons
        ["src-theme/public/img/menu/icon-singleplayer.svg", 28, 28],
        ["src-theme/public/img/menu/icon-multiplayer.svg", 28, 28],
        ["src-theme/public/img/menu/icon-options.svg", 28, 28],
        ["src-theme/public/img/menu/icon-clickgui.svg", 28, 28],
        ["src-theme/public/img/menu/icon-back-large.svg", 28, 28],
        ["src-theme/public/img/menu/icon-realms.svg", 24, 24],
        ["src-theme/public/img/menu/icon-book.svg", 24, 24],
        ["src-theme/public/img/menu/icon-info.svg", 24, 24],
        ["src-theme/public/img/menu/icon-exit.svg", 24, 24],
        ["src-theme/public/img/menu/icon-eye.svg", 24, 24],
        ["src-theme/public/img/menu/icon-change-background.svg", 24, 24],
        ["src-theme/public/img/menu/icon-back.svg", 24, 24],
        ["src-theme/public/img/menu/icon-github.svg", 24, 24],
        ["src-theme/public/img/menu/icon-play.svg", 24, 24],
        // 10 ClickGUI icons
        ["src-theme/public/img/clickgui/icon-combat.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-movement.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-render.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-player.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-world.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-client.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-exploit.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-fun.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-misc.svg", 18, 18],
        ["src-theme/public/img/clickgui/icon-settings-expand.svg", 10, 10],
        // 8 TabGUI category icons
        ["src-theme/public/img/hud/tabgui/combat.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/exploit.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/fun.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/misc.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/movement.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/player.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/render.svg", 18, 18],
        ["src-theme/public/img/hud/tabgui/world.svg", 18, 18],
        // 7 Monochrome HUD icons
        ["src-theme/public/img/hud/keybinds/icon-keybinds.svg", 16, 16],
        ["src-theme/public/img/hud/hotbar/icon-heart.svg", 14, 14],
        ["src-theme/public/img/hud/hotbar/icon-shield.svg", 14, 14],
        ["src-theme/public/img/hud/hotbar/icon-food.svg", 14, 14],
        ["src-theme/public/img/hud/notification/icon-success.svg", 16, 16],
        ["src-theme/public/img/hud/notification/icon-error.svg", 16, 16],
        ["src-theme/public/img/hud/notification/icon-info.svg", 16, 16],
    ];

    const semanticSvgs = [
        ["src-theme/public/img/hud/targethud/icon-health.svg", 14, 14, "#fc4130"],
        ["src-theme/public/img/hud/targethud/icon-armor.svg", 14, 14, "#a855f7"],
        ["src-theme/public/img/hud/targethud/icon-absorption.svg", 14, 14, "#faf25e"],
    ];

    assert.equal(monochromeSvgs.length + semanticSvgs.length, 42);

    for (const [relPath, w, h] of monochromeSvgs) {
        const svg = readRel(relPath);
        assert.match(svg, new RegExp(`width="${w}"`), `${relPath} must declare width="${w}"`);
        assert.match(svg, new RegExp(`height="${h}"`), `${relPath} must declare height="${h}"`);
        assert.match(svg, new RegExp(`viewBox="0 0 ${w} ${h}"`), `${relPath} must declare viewBox="0 0 ${w} ${h}"`);
        assert.ok(!/currentColor/i.test(svg), `${relPath} must not use currentColor`);
        assert.ok(!/#4677ff/i.test(svg), `${relPath} must not contain #4677ff`);
        assert.ok(/#ffffff/i.test(svg), `${relPath} must use explicit #ffffff`);
        assert.ok(!/<rect[^>]*fill=['"]#0/i.test(svg), `${relPath} must not include an opaque dark background rect`);
    }

    for (const [relPath, w, h, color] of semanticSvgs) {
        const svg = readRel(relPath);
        assert.match(svg, new RegExp(`width="${w}"`), `${relPath} must declare width="${w}"`);
        assert.match(svg, new RegExp(`height="${h}"`), `${relPath} must declare height="${h}"`);
        assert.match(svg, new RegExp(`viewBox="0 0 ${w} ${h}"`), `${relPath} must declare viewBox="0 0 ${w} ${h}"`);
        assert.ok(!/currentColor/i.test(svg), `${relPath} must not use currentColor`);
        assert.ok(!/#4677ff/i.test(svg), `${relPath} must not contain #4677ff`);
        assert.ok(svg.toLowerCase().includes(color), `${relPath} must preserve semantic color ${color}`);
    }

    for (const cat of ["combat", "exploit", "fun", "misc", "movement", "player", "render", "world"]) {
        assert.equal(
            readRel(`src-theme/public/img/hud/tabgui/${cat}.svg`),
            readRel(`src-theme/public/img/clickgui/icon-${cat}.svg`),
            `TabGUI ${cat}.svg must stay synced with ClickGUI icon-${cat}.svg`
        );
    }

    const tabGuiCategory = readRel("src-theme/src/routes/hud/elements/tabgui/Category.svelte");
    assert.match(tabGuiCategory, /\.category-icon-size\s*\{[\s\S]*width:\s*16px[\s\S]*height:\s*16px/);
});

test("Pillar 1: Title Screen and menu primitives implement slim Cosmic Console glass rail, parity, and Credits Escape", () => {
    const titleIcon = readRel("src-theme/src/routes/menu/title/buttons/TitleButtonIcon.svelte");
    assert.match(titleIcon, /export\s+let\s+size\s*:\s*number\s*\|\s*undefined/);

    const mainBtn = readRel("src-theme/src/routes/menu/title/buttons/MainButton.svelte");
    assert.match(mainBtn, /export\s+let\s+subtitle\s*=\s*""/);
    assert.match(mainBtn, /width:\s*500px/);
    assert.match(mainBtn, /role="button"/);
    assert.match(mainBtn, /tabindex="0"/);
    assert.match(mainBtn, /on:keydown/);
    assert.match(mainBtn, /:focus-visible/);
    assert.match(mainBtn, /button-body/);

    const childBtn = readRel("src-theme/src/routes/menu/title/buttons/ChildButton.svelte");
    assert.match(childBtn, /--glass-border-color/);
    assert.match(childBtn, /role="button"/);
    assert.match(childBtn, /on:keydown\|stopPropagation/);
    assert.match(childBtn, /size=\{20\}/);

    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    assert.match(title, /subtitle="Offline worlds & local saves"/);
    assert.match(title, /<svelte:window[^>]*on:keydown=\{handleCreditsKeyDown\}/);
    assert.match(title, /if\s*\(\s*!creditsShown\s*\)\s*return/);
    assert.match(title, /event\.key\s*===\s*"Escape"/);
    assert.match(title, /role="dialog"/);
    assert.match(title, /aria-modal="true"/);
    assert.match(title, /aria-labelledby="credits-modal-title"/);
    assert.match(title, /id="credits-modal-title"/);

    const iconBtn = readRel("src-theme/src/routes/menu/common/buttons/IconButton.svelte");
    assert.match(iconBtn, /<button\s+type="button"\s+class="icon-button"/);
    assert.match(iconBtn, /height:\s*58px/);
    assert.match(iconBtn, /width:\s*58px/);
    assert.match(iconBtn, /--glass-border-color/);
    assert.match(iconBtn, /:focus-visible/);
    assert.ok(!/backdrop-filter\s*:/.test(iconBtn), "IconButton must not declare backdrop-filter");

    const iconTextBtn = readRel("src-theme/src/routes/menu/common/buttons/IconTextButton.svelte");
    assert.match(iconTextBtn, /type="button"/);
    assert.match(iconTextBtn, /height:\s*58px/);
    assert.match(iconTextBtn, /:focus-visible/);

    const iconTextInput = readRel("src-theme/src/routes/menu/common/setting/IconTextInput.svelte");
    assert.match(iconTextInput, /\.button-container:not\(:empty\)\s*\{[\s\S]*margin-left:\s*10px/);

    const menuNotif = readRel("src-theme/src/routes/menu/common/header/Notifications.svelte");
    assert.match(menuNotif, /--glass-border-color/);
    assert.match(menuNotif, /width:\s*24px/);
    assert.ok(!/backdrop-filter\s*:/.test(menuNotif), "Menu header Notifications must not declare backdrop-filter");
});

test("Pillar 2A: All 8 primary and 3 secondary HUD cards adopt obsidian-violet glass while preserving native pixel geometry", () => {
    const hudGlassFiles = [
        "src-theme/src/routes/hud/elements/Watermark.svelte",
        "src-theme/src/routes/hud/elements/ArrayList.svelte",
        "src-theme/src/routes/hud/elements/targethud/TargetHud.svelte",
        "src-theme/src/routes/hud/elements/notifications/Notification.svelte",
        "src-theme/src/routes/hud/elements/Effects.svelte",
        "src-theme/src/routes/hud/elements/KeyBinds.svelte",
        "src-theme/src/routes/hud/elements/Scoreboard.svelte",
        "src-theme/src/routes/hud/elements/hotbar/HotBar.svelte",
        "src-theme/src/routes/hud/elements/hotbar/Status.svelte",
        "src-theme/src/routes/hud/elements/BlockCounter.svelte",
        "src-theme/src/routes/hud/elements/keystrokes/Key.svelte",
        "src-theme/src/routes/hud/elements/inventory/GenericPlayerInventory.svelte",
    ];
    for (const file of hudGlassFiles) {
        assert.ok(readRel(file).includes("--glass-border-color"), `${file} must reference --glass-border-color`);
    }

    const watermark = readRel("src-theme/src/routes/hud/elements/Watermark.svelte");
    assert.match(watermark, /height:\s*54px/);
    assert.match(watermark, /padding:\s*0\s+14px/);
    assert.match(watermark, /getClientInfo/);
    assert.match(watermark, /catch/);

    const arrayList = readRel("src-theme/src/routes/hud/elements/ArrayList.svelte");
    assert.match(arrayList, /getTextWidth\(fullName,\s*"500 13\.5px Inter"\)/);
    assert.match(arrayList, /font-size:\s*13\.5px/);
    assert.ok(!/<span class="tag">\s+\{tag\}/.test(arrayList), "ArrayList .tag must not contain a leading space inside the pill");
    assert.match(arrayList, /--hud-accent-gradient/);

    const targetHud = readRel("src-theme/src/routes/hud/elements/targethud/TargetHud.svelte");
    assert.match(targetHud, /height:\s*50px;\s*width:\s*50px;/);
    assert.match(targetHud, /scale:\s*6\.25/);
    assert.match(targetHud, /tabular-nums/);
    assert.match(targetHud, /width:\s*13px/);

    const healthProgress = readRel("src-theme/src/routes/hud/elements/targethud/HealthProgress.svelte");
    assert.match(healthProgress, /maxHealth\s*>\s*0/);
    assert.match(healthProgress, /Math\.min\(100/);

    const hudNotif = readRel("src-theme/src/routes/hud/elements/notifications/Notification.svelte");
    assert.match(hudNotif, /class="notification\s+\{severityClass\}"/);
    assert.match(hudNotif, /background-size:\s*16px\s+16px/);

    const effects = readRel("src-theme/src/routes/hud/elements/Effects.svelte");
    assert.match(effects, /white-space:\s*nowrap/);
    assert.match(effects, /tabular-nums/);

    const keybinds = readRel("src-theme/src/routes/hud/elements/KeyBinds.svelte");
    assert.match(keybinds, /max-width:\s*240px/);
    assert.match(keybinds, /tabular-nums/);

    const scoreboard = readRel("src-theme/src/routes/hud/elements/Scoreboard.svelte");
    assert.match(scoreboard, /tabular-nums/);

    const hotbar = readRel("src-theme/src/routes/hud/elements/hotbar/HotBar.svelte");
    assert.match(hotbar, /left:\s*\{currentSlot \* 45\}px/);
    assert.match(hotbar, /height:\s*45px;\s*width:\s*45px;/);
    assert.match(hotbar, /left:\s*-65px/);
    assert.match(hotbar, /inset\s+0\s+0\s+0\s+1px\s+var\(--glass-border-color\)/);

    const status = readRel("src-theme/src/routes/hud/elements/hotbar/Status.svelte");
    assert.match(status, /max\s*>\s*0/);
    assert.match(status, /Math\.min\(100/);
    assert.match(status, /z-index:\s*2/);
    assert.match(status, /width:\s*12px/);

    const inventory = readRel("src-theme/src/routes/hud/elements/inventory/GenericPlayerInventory.svelte");
    assert.match(inventory, /class:framed=\{backgroundColor !== "transparent"\}/);
});

test("Pillar 2B: ClickGUI panels, modules, toolbar, Baritone chip, and tooltip complete obsidian-violet craft", () => {
    const panel = readRel("src-theme/src/routes/clickgui/Panel.svelte");
    assert.match(panel, /class="module-count"/);
    assert.match(panel, /width:\s*16px;\s*height:\s*16px;/);
    assert.match(panel, /text-overflow:\s*ellipsis/);
    assert.match(panel, /z-index:\s*1/);

    const windowPanel = readRel("src-theme/src/routes/clickgui/tabs/WindowPanel.svelte");
    assert.match(windowPanel, /--glass-border-color/);
    assert.match(windowPanel, /width:\s*18px;\s*height:\s*18px;/);

    const mod = readRel("src-theme/src/routes/clickgui/Module.svelte");
    assert.match(mod, /class="status-dot"/);
    assert.match(mod, /background-size:\s*contain/);
    assert.match(mod, /border-left:\s*solid\s+2px/);

    const expandScss = readRel("src-theme/src/routes/clickgui/icon-settings-expand.scss");
    assert.match(expandScss, /background-size:\s*contain/);

    const toolbar = readRel("src-theme/src/routes/clickgui/PanelToolbar.svelte");
    assert.match(toolbar, /--glass-border-color/);
    assert.match(toolbar, /--glass-highlight-color/);

    const baritoneChip = readRel("src-theme/src/routes/clickgui/BaritoneChip.svelte");
    assert.match(baritoneChip, /--glass-border-color/);
    assert.match(baritoneChip, /height:\s*32px/);
    const chipIdx = baritoneChip.indexOf(".chip {");
    const disengageIdx = baritoneChip.indexOf(".disengage {");
    assert.ok(chipIdx !== -1 && disengageIdx > chipIdx, ".disengage must stay declared after .chip");

    const desc = readRel("src-theme/src/routes/clickgui/Description.svelte");
    assert.match(desc, /outline:\s*1px\s+solid\s+var\(--glass-border-color\)/);
    assert.match(desc, /z-index:\s*1/);
    assert.match(desc, /left:\s*-7px/);
});

test("Review fixes: glass gradients stay translucent, Credits traps keyboard focus, and KeyBinds maintains AA contrast", () => {
    const colors = readRel("src-theme/src/colors.scss");
    const hudBg = colors.match(/--hud-glass-background:\s*linear-gradient\([\s\S]*?\);/);
    assert.ok(hudBg, "colors.scss must define --hud-glass-background linear-gradient");
    assert.ok(
        (hudBg[0].match(/transparent\)/g) ?? []).length >= 2,
        "--hud-glass-background must keep both gradient stops translucent so OpenGL HUD blur shows through"
    );

    const mainBtn = readRel("src-theme/src/routes/menu/title/buttons/MainButton.svelte");
    const mainGradBlocks = mainBtn.match(/background:\s*linear-gradient\([\s\S]*?\);/g) ?? [];
    assert.ok(mainGradBlocks.length >= 2, "MainButton must define idle and hover glass gradients");
    for (const block of mainGradBlocks.slice(0, 2)) {
        assert.ok(
            (block.match(/transparent\)/g) ?? []).length >= 2,
            "Both MainButton idle and hover glass gradient stops must remain translucent over the animated shader"
        );
    }

    const menuNotif = readRel("src-theme/src/routes/menu/common/header/Notifications.svelte");
    const notifGrad = menuNotif.match(/background:\s*linear-gradient\([\s\S]*?\);/);
    assert.ok(notifGrad && /transparent\)/.test(notifGrad[0]), "Menu Notifications gradient must stay translucent");

    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    assert.match(title, /bind:this=\{creditsPanel\}/);
    assert.match(title, /event\.key === "Tab"/);
    assert.match(title, /<button\s+type="button"\s+class="credit-entry"/);

    const keybinds = readRel("src-theme/src/routes/hud/elements/KeyBinds.svelte");
    assert.match(keybinds, /color:\s*color-mix\(in srgb,\s*var\(--keybinds-accent-color\)\s*55%,\s*white\)/);

    const iconTextInput = readRel("src-theme/src/routes/menu/common/setting/IconTextInput.svelte");
    assert.match(iconTextInput, /:global\(\.icon-button\)\s*\{[\s\S]*height:\s*64px/);

    const effects = readRel("src-theme/src/routes/hud/elements/Effects.svelte");
    assert.ok(!/\{e\.localizedName\}\s{2,}<span/.test(effects), "Effects.svelte must rely on flex gap, not literal double spaces");

    const hotbar = readRel("src-theme/src/routes/hud/elements/hotbar/HotBar.svelte");
    const sliderBlock = hotbar.match(/\.slider\s*\{[\s\S]*?\}/);
    assert.ok(sliderBlock && !/\bborder\s*:/.test(sliderBlock[0]), "HotBar .slider must use inset shadow without layout border");

    const targetHud = readRel("src-theme/src/routes/hud/elements/targethud/TargetHud.svelte");
    const avatarBlock = targetHud.match(/\.avatar\s*\{[\s\S]*?overflow:\s*hidden;/);
    assert.ok(
        avatarBlock && !/\bpadding\s*:|\bborder\s*:/.test(avatarBlock[0]),
        "TargetHud .avatar must not add padding or border that shifts the 6.25 skin face crop"
    );
});

test("Signed auto-updater UI uses dedicated UpdateBanner without backdrop-filter and guards Title mount lifecycle", () => {
    const banner = readRel("src-theme/src/routes/menu/title/UpdateBanner.svelte");
    assert.match(banner, /Verified Genuine/);
    assert.match(banner, /installClientUpdate/);
    assert.match(banner, /METEORBOUNCE_RELEASES/);
    assert.ok(!/backdrop-filter\s*:/.test(banner), "UpdateBanner must not declare backdrop-filter over transparent JCEF");
    assert.ok(!/delay:\s*[0-9]{3,}/.test(banner), "UpdateBanner notification delay must be in seconds, not ms");

    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    assert.match(title, /import UpdateBanner from "\.\/UpdateBanner\.svelte"/);
    assert.match(title, /clearTimeout/);
    assert.match(title, /clientUpdate\.update\?\.verified/);
    assert.ok(!/delay:\s*[0-9]{3,}/.test(title), "Title notification delay must be in seconds, not ms");
});
