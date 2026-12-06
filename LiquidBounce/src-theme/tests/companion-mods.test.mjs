import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

test("metadata.json and App.svelte register companion_mods screen route", () => {
    const metadata = JSON.parse(readThemeFile("public/metadata.json"));
    assert.ok(Array.isArray(metadata.screens), "metadata.screens must be an array");
    assert.ok(
        metadata.screens.includes("companion_mods"),
        "metadata.screens must include 'companion_mods'"
    );

    const appSrc = readThemeFile("src/App.svelte");
    assert.match(
        appSrc,
        /import\s+CompanionMods\s+from\s+["']\.\/routes\/companions\/CompanionMods\.svelte["']/,
        "App.svelte must import CompanionMods.svelte"
    );
    assert.match(
        appSrc,
        /const\s+routes\s*=\s*\{[\s\S]*?["']\/companion_mods["']\s*:\s*CompanionMods/,
        "App.svelte must register '/companion_mods': CompanionMods in routes (not only menuRoutes)"
    );
});

test("types.ts, events.ts, and rest.ts expose exact Companion Mods types, WS event, and REST clients", () => {
    const typesSrc = readThemeFile("src/integration/types.ts");
    for (const iface of [
        "CompanionModsSnapshot",
        "CompanionCatalogMod",
        "ManagedCompanionMod",
        "ActiveModIntegration",
        "CompanionOverlapHint",
        "CompanionSearchHit",
        "CompanionSearchResponse",
        "CompanionOperationResult",
        "CompanionBatchResult",
    ]) {
        assert.match(
            typesSrc,
            new RegExp(`export\\s+(?:interface|type)\\s+${iface}\\b`),
            `types.ts must export ${iface}`
        );
    }
    for (const key of [
        "setupPromptPending",
        "launcherManaged",
        "restartRequired",
        "catalogSource",
        "catalogMods",
        "managedMods",
        "activeIntegrations",
        "overlapHints",
        "autoDependencies",
        "installedExternally",
        "updateAvailable",
        "manual_swap_required",
        "manual_remove_required",
        "dependency_warning",
    ]) {
        assert.ok(typesSrc.includes(key), `types.ts must declare backend contract token '${key}'`);
    }

    const eventsSrc = readThemeFile("src/integration/events.ts");
    assert.match(eventsSrc, /companionModsProgress:\s*CompanionModsProgressEvent;/);
    assert.match(eventsSrc, /export interface CompanionModsProgressEvent\b/);
    for (const field of ["phase", "currentMod", "completedCount", "totalCount", "bytesDownloaded", "totalBytes"]) {
        assert.ok(eventsSrc.includes(field), `events.ts CompanionModsProgressEvent must include '${field}'`);
    }

    const restSrc = readThemeFile("src/integration/rest.ts");
    for (const fn of [
        "getCompanionMods",
        "searchCompanionMods",
        "installCompanionMods",
        "removeCompanionMod",
        "completeCompanionSetup",
        "openCompanionModsFolder",
    ]) {
        assert.match(
            restSrc,
            new RegExp(`export async function ${fn}\\(`),
            `rest.ts must export ${fn}()`
        );
    }
    assert.match(restSrc, /\/client\/companions/);
    assert.match(restSrc, /\/client\/companions\/search/);
    assert.match(restSrc, /\/client\/companions\/install/);
    assert.match(restSrc, /\/client\/companions\/remove/);
    assert.match(restSrc, /\/client\/companions\/complete-setup/);
    assert.match(restSrc, /\/client\/companions\/open-mods-folder/);
});

test("CompanionMods.svelte implements all 3 tabs, first-run mode, Modrinth warnings, restart/manual banners, and glass rules", () => {
    const src = readThemeFile("src/routes/companions/CompanionMods.svelte");

    // All 3 tabs
    assert.match(src, /Recommended\s*(?:&|&amp;)\s*Curated/);
    assert.match(src, /Search\s*Modrinth/);
    assert.match(src, /Installed\s*(?:&|&amp;)\s*Integrations/);

    // First-run mode + dependency preview + bundled notice
    assert.match(src, /setupPromptPending/);
    assert.match(src, /defaultSelected/);
    assert.match(src, /Install Selected/);
    assert.match(src, /Skip for Now/);
    assert.match(src, /completeCompanionSetup/);
    assert.match(src, /Also installs:/);
    assert.match(src, /Fabric API\s*(?:&|&amp;)\s*Kotlin\s+already\s+bundled/i);

    // Modrinth unverified badge & mixin-conflict warning + confirmation before install
    assert.match(src, /UNVERIFIED/);
    assert.match(src, /mixin/i);
    assert.match(src, /searchCompanionMods/);

    // Restart required banner + Download More + Quit Minecraft Now + manual swap/remove handling
    assert.match(src, /Restart Minecraft/i);
    assert.match(src, /exitClient/);
    assert.match(src, /Quit Minecraft/);
    assert.match(src, /Download More/);
    assert.match(src, /manual_swap_required/);
    assert.match(src, /manual_remove_required/);
    assert.match(src, /openCompanionModsFolder/);
    assert.match(src, /Open mods folder/i);

    // Installed & Integrations features: Update All, dependency_warning force confirm, launcherManaged
    assert.match(src, /Update All/);
    assert.match(src, /dependency_warning/);
    assert.match(src, /launcherManaged/);
    assert.match(src, /activeIntegrations/);
    assert.match(src, /overlapHints/);

    // Live progress listener, failure cleanup & Escape/typing handling
    assert.match(src, /listen\(["']companionModsProgress["']/);
    assert.match(src, /async\s+function\s+runInstall[\s\S]*?lastResults\s*=\s*\[\];[\s\S]*?lastErrors\s*=\s*\[\];[\s\S]*?finally\s*\{[\s\S]*?progress\s*=\s*null/);
    assert.match(src, /async\s+function\s+handleRemove[\s\S]*?lastResults\s*=\s*\[\];[\s\S]*?lastErrors\s*=\s*\[\];/);
    assert.match(src, /function\s+applyBatchOutcome[\s\S]*?r\.status\s*===\s*["']failed["'][\s\S]*?displayedFailures/);
    assert.match(src, /async\s+function\s+handleRemove[\s\S]*?lastResults\s*=\s*\[result\];[\s\S]*?lastErrors\s*=\s*\[\];/);
    assert.match(src, /<h2>Pick your optional Fabric \{snapshot\.mcVersion\} companion mods<\/h2>/);
    assert.match(src, /hit\.tier\s*!==\s*["']tested["']\s*&&\s*hit\.tier\s*!==\s*["']curated["']/);
    assert.match(src, /async\s+function\s+executeSearch[\s\S]*?pendingUnverifiedInstall\s*=\s*null;/);
    assert.ok(
        src.indexOf(".search-hit-card.unverified") < src.indexOf("&.confirming"),
        ".search-hit-card.unverified must appear before &.confirming in stylesheet"
    );
    assert.match(src, /\{#if\s+busy\s*&&\s*progress\}/);
    assert.match(src, /pendingUnverifiedInstall\?\.projectId\s*===\s*hit\.projectId/);
    assert.match(src, /pendingDependencyRemoval\?\.projectId\s*===\s*mod\.projectId/);
    assert.match(src, /deleteScreen/);
    assert.match(src, /Escape/);
    assert.match(src, /setTyping/);

    // Cosmic Console visual constraints: NO backdrop-filter on base panels and NO #4677ff
    assert.ok(!/backdrop-filter\s*:/.test(src), "CompanionMods.svelte must not use backdrop-filter over transparent JCEF");
    assert.ok(!/#4677ff/i.test(src), "CompanionMods.svelte must not contain #4677ff");
});

test("Title.svelte checks getCompanionMods on mount with destroyed/sessionStorage guards and adds Companion Mods MainButton with SVG icon", () => {
    const svgPath = path.join(THEME_ROOT, "public/img/menu/icon-mods.svg");
    assert.ok(fs.existsSync(svgPath), "public/img/menu/icon-mods.svg must exist");
    const svg = fs.readFileSync(svgPath, "utf8");
    assert.match(svg, /viewBox="0 0 28 28"/);
    assert.ok(!/currentColor/i.test(svg), "icon-mods.svg must not use currentColor");
    assert.ok(!/#4677ff/i.test(svg), "icon-mods.svg must not contain #4677ff");
    assert.ok(/#ffffff/i.test(svg), "icon-mods.svg must use #ffffff");

    const title = readThemeFile("src/routes/menu/title/Title.svelte");
    assert.match(title, /getCompanionMods/);
    assert.match(title, /setupPromptPending/);
    assert.match(title, /sessionStorage/);
    assert.match(title, /mb_companion_setup_prompted/);
    assert.match(title, /destroyed/);
    assert.match(title, /\$:\s*if\s*\([^\n]*companionSettleReady[^\n]*!creditsShown/);
    assert.match(title, /openScreen\(["']companion_mods["']\)/);
    assert.match(title, /title="Companion Mods"/);
    assert.match(title, /icon="mods"/);
    assert.match(title, /title="Back"[\s\S]*?index=\{3\}/);
});

test("GlobalSettings.svelte exposes Companion Fabric Mods action card calling openScreen('companion_mods')", () => {
    const globalSettings = readThemeFile("src/routes/clickgui/tabs/GlobalSettings.svelte");
    assert.match(globalSettings, /Companion Fabric Mods/);
    assert.match(globalSettings, /openScreen\(["']companion_mods["']\)/);
    assert.match(globalSettings, /Open Mod Manager/);
    assert.match(globalSettings, /class:warn=\{companionStatusWarn\}/);
    assert.match(globalSettings, /\.companion-pill\s*\{[\s\S]*?&\.warn\s*\{/);
    assert.ok(!/backdrop-filter\s*:/.test(globalSettings), "GlobalSettings.svelte must not use backdrop-filter");
    assert.ok(!/#4677ff/i.test(globalSettings), "GlobalSettings.svelte must not contain #4677ff");
});
