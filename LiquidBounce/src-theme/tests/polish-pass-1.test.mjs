import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";

const rootDir = path.resolve(import.meta.dirname, "..");
const repoDir = path.resolve(rootDir, "..");

function readRel(relPath) {
    return fs.readFileSync(path.join(repoDir, relPath), "utf8");
}

function walkFiles(dir, exts) {
    const out = [];
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
        const full = path.join(dir, entry.name);
        if (entry.isDirectory()) {
            out.push(...walkFiles(full, exts));
        } else if (exts.some((ext) => entry.name.endsWith(ext))) {
            out.push(full);
        }
    }
    return out;
}

test("Title.svelte removes LiquidBounce social bar and shows only version pill + GitHub button", () => {
    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    const forbidden = [
        "MAINTAINER_FORUM",
        "MAINTAINER_DISCORD",
        "MAINTAINER_TWITTER",
        "MAINTAINER_YOUTUBE",
        "CLIENT_WEBSITE",
        "MAINTAINER_GITHUB",
        "icon-liquidbounce.net.svg",
    ];
    for (const token of forbidden) {
        assert.ok(!title.includes(token), `Title.svelte must not contain legacy social target '${token}'`);
    }

    assert.match(title, /getClientInfo/);
    assert.match(title, /version-pill/);
    assert.match(title, /icon="github"/);
    assert.match(title, /githubConfigured/);
    assert.match(title, /browse\("METEORBOUNCE_GITHUB"\)/);
    assert.match(title, /notification\.set\(/);
});

test("Title.svelte Credits modal uses allowlisted CREDIT_* targets rather than raw URLs", () => {
    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    for (const key of [
        "CREDIT_LIQUIDBOUNCE",
        "CREDIT_METEOR",
        "CREDIT_WURST",
        "CREDIT_WURST_CEVAPI",
        "CREDIT_FABRIC",
    ]) {
        assert.ok(title.includes(key), `Title.svelte Credits must reference allowlisted target '${key}'`);
    }
    assert.match(title, /browse\(credit\.target\)/);
    assert.ok(!/browse\(\s*["']https?:\/\//.test(title), "Title.svelte must never pass raw URLs to browse()");
    assert.ok(!/browse\(credit\.url\)/.test(title), "Title.svelte must use credit.target, not credit.url");
});

test("Title.svelte places credits-footer in dedicated grid row without overlapping absolute positioning", () => {
    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    assert.match(title, /"d d"/);
    const footerBlock = title.match(/\.credits-footer\s*\{[\s\S]*?\}/);
    assert.ok(footerBlock, "Title.svelte must define .credits-footer styles");
    assert.match(footerBlock[0], /grid-area:\s*d/);
    assert.ok(
        !/position:\s*absolute/.test(footerBlock[0]),
        ".credits-footer must not use position: absolute (causes overlap with bottom bars)"
    );
});

test("Default HUD JSON components define non-overlapping Pass 1 anchors", () => {
    const effects = JSON.parse(readRel("src-theme/public/components/effects.json"));
    const notifications = JSON.parse(readRel("src-theme/public/components/notifications.json"));
    const keybinds = JSON.parse(readRel("src-theme/public/components/keybinds.json"));
    const watermark = JSON.parse(readRel("src-theme/public/components/watermark.json"));
    const scoreboard = JSON.parse(readRel("src-theme/public/components/scoreboard.json"));

    assert.equal(notifications.alignment.horizontalAlignment, "Right");
    assert.equal(notifications.alignment.verticalAlignment, "Bottom");
    assert.equal(notifications.alignment.verticalOffset, 12);

    assert.equal(effects.alignment.horizontalAlignment, "Right");
    assert.equal(effects.alignment.verticalAlignment, "Bottom");
    assert.ok(effects.alignment.verticalOffset >= 160, "Effects must clear stacked notifications");

    assert.equal(keybinds.enabled, false, "KeyBinds should default to disabled so it clears HUD & chat");
    assert.equal(keybinds.alignment.horizontalAlignment, "Right");
    assert.equal(keybinds.alignment.horizontalOffset, 15);
    assert.equal(keybinds.alignment.verticalAlignment, "Bottom");
    assert.equal(keybinds.alignment.verticalOffset, 260);

    assert.equal(watermark.alignment.horizontalAlignment, "Left");
    assert.equal(watermark.alignment.horizontalOffset, 14);
    assert.equal(watermark.alignment.verticalAlignment, "Top");
    assert.equal(watermark.alignment.verticalOffset, 12);

    assert.equal(scoreboard.alignment.horizontalAlignment, "Right");
    assert.equal(scoreboard.alignment.horizontalOffset, 15);
    assert.equal(scoreboard.alignment.verticalAlignment, "CenterTranslated");
    assert.equal(scoreboard.alignment.verticalOffset, -40);
});

test("No stray #4677ff LiquidBounce blue remains in src-theme or src/main/kotlin", () => {
    const files = [
        ...walkFiles(path.join(repoDir, "src-theme/src"), [".svelte", ".ts", ".scss", ".css", ".js"]),
        ...walkFiles(path.join(repoDir, "src-theme/public"), [".svg", ".css", ".json"]),
        ...walkFiles(path.join(repoDir, "src/main/kotlin"), [".kt"]),
    ];
    const offenders = files.filter((file) => /#4677ff/i.test(fs.readFileSync(file, "utf8")));
    assert.deepEqual(offenders, [], `Found leftover LiquidBounce blue #4677ff in: ${offenders.join(", ")}`);
});

test("colors.scss defines shared obsidian-purple glass surface tokens", () => {
    const colors = readRel("src-theme/src/colors.scss");
    for (const token of [
        "--glass-border-color:",
        "--glass-border-hover-color:",
        "--glass-highlight-color:",
        "--glass-shadow-color:",
        "--glass-glow-color:",
    ]) {
        assert.ok(colors.includes(token), `colors.scss must define ${token}`);
    }
});

test("Shared menu and ClickGUI primitives apply unified obsidian-purple glass borders", () => {
    const surfaces = [
        "src-theme/src/routes/menu/title/buttons/MainButton.svelte",
        "src-theme/src/routes/menu/common/buttons/ButtonContainer.svelte",
        "src-theme/src/routes/menu/common/buttons/IconTextButton.svelte",
        "src-theme/src/routes/menu/common/header/account/Account.svelte",
        "src-theme/src/routes/menu/common/menulist/MenuList.svelte",
        "src-theme/src/routes/menu/common/optionbar/OptionBar.svelte",
        "src-theme/src/routes/menu/disconnected/Disconnected.svelte",
        "src-theme/src/routes/clickgui/Panel.svelte",
        "src-theme/src/routes/clickgui/Search.svelte",
        "src-theme/src/routes/clickgui/tabs/Tabs.svelte",
    ];
    for (const file of surfaces) {
        const src = readRel(file);
        assert.ok(src.includes("--glass-border-color"), `${file} must reference --glass-border-color`);
    }
});

test("Base menu cards over transparent JCEF viewport avoid backdrop-filter stacking contexts", () => {
    const baseMenuCards = [
        "src-theme/src/routes/menu/title/buttons/MainButton.svelte",
        "src-theme/src/routes/menu/common/buttons/ButtonContainer.svelte",
        "src-theme/src/routes/menu/common/buttons/IconTextButton.svelte",
        "src-theme/src/routes/menu/common/menulist/MenuList.svelte",
        "src-theme/src/routes/menu/common/optionbar/OptionBar.svelte",
        "src-theme/src/routes/menu/disconnected/Disconnected.svelte",
    ];
    for (const file of baseMenuCards) {
        const src = readRel(file);
        assert.ok(
            !/backdrop-filter\s*:/.test(src),
            `${file} renders over transparent JCEF viewport and must not declare backdrop-filter`
        );
    }
});

test("Title.svelte Credits backdrop mounts via use:portal with responsive modal zoom", () => {
    const title = readRel("src-theme/src/routes/menu/title/Title.svelte");
    assert.match(title, /import\s*\{[^}]*\bportal\b[^}]*\}\s*from\s*["']\.\.\/\.\.\/\.\.\/integration\/util["']/);
    assert.match(title, /<div[^>]*class="credits-backdrop"[^>]*use:portal/);
    assert.match(title, /@media[\s\S]*\.credits-panel[\s\S]*zoom:\s*0\.8/);
});
