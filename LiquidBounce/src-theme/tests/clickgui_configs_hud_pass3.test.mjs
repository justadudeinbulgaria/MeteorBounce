import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";
import * as sass from "sass";
import {compile, preprocess} from "svelte/compiler";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

function extractModuleScript(svelteSrc) {
    const match = svelteSrc.match(/<script\s+module\s+lang="ts">([\s\S]*?)<\/script>/);
    assert.ok(match, "Expected <script module lang=\"ts\"> block");
    return match[1];
}

function loadTranspiledModuleScript(relPath, extraGlobals, exportNames) {
    const raw = extractModuleScript(readThemeFile(relPath));
    const stripped = raw
        .replace(/^\s*import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");
    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.None,
        },
    }).outputText;

    const paramNames = Object.keys(extraGlobals);
    const paramValues = Object.values(extraGlobals);
    const factory = new Function(
        ...paramNames,
        `${js}\nreturn { ${exportNames.join(", ")} };`
    );
    return factory(...paramValues);
}

function makeModule(name, overrides = {}) {
    return {
        name,
        category: "Render",
        engine: "lb",
        keyBind: {boundKey: "key.keyboard.unknown", action: "Toggle", modifiers: []},
        enabled: false,
        description: "",
        hidden: false,
        aliases: [],
        tag: null,
        ...overrides,
    };
}

test("ConfigsPopover.svelte pure helpers sanitize slugs, build snapshots, validate JSON imports, compute diffs, and safely call .localconfig", async () => {
    const fetchCalls = [];
    let fetchMode = "ok";
    const fakeFetch = async (url, init) => {
        fetchCalls.push({url, init});
        if (fetchMode === "throw") throw new Error("network down");
        if (fetchMode === "http_error") return {ok: false, status: 500, json: async () => ({})};
        if (fetchMode === "cmd_fail") return {ok: true, json: async () => ({success: false})};
        return {ok: true, json: async () => ({success: true})};
    };

    const mod = loadTranspiledModuleScript(
        "src/routes/clickgui/ConfigsPopover.svelte",
        {REST_BASE: "http://127.0.0.1:15000", fetch: fakeFetch},
        [
            "CONFIG_PRESETS_STORAGE_KEY",
            "ACTIVE_PRESET_STORAGE_KEY",
            "sanitizeConfigSlug",
            "resolveUniqueConfigSlug",
            "sanitizeEngineCounts",
            "isProtectedModule",
            "collectEnabledModuleNames",
            "buildEngineBreakdown",
            "createPresetSnapshot",
            "loadStoredPresets",
            "loadStoredActivePresetId",
            "buildConfigExportPayload",
            "parseAndValidateConfigJson",
            "computeModuleToggleDiff",
            "tryExecuteLocalConfigCommand",
        ]
    );

    // Slug sanitization & collision disambiguation
    assert.equal(mod.sanitizeConfigSlug("Grim PvP #1!"), "grim-pvp-1");
    assert.equal(mod.sanitizeConfigSlug("  ../evil; rm -rf  "), "evil-rm-rf");
    assert.equal(mod.sanitizeConfigSlug("   !!!   "), "preset");
    assert.ok(mod.sanitizeConfigSlug("a".repeat(80)).length <= 40);

    const existingSlugs = [{id: "cfg_a1", slug: "grim-pvp"}];
    assert.equal(mod.resolveUniqueConfigSlug("Grim PvP", existingSlugs, "cfg_a1"), "grim-pvp");
    const disambiguated = mod.resolveUniqueConfigSlug("Grim-PvP!", existingSlugs, "cfg_z9x8k");
    assert.notEqual(disambiguated, "grim-pvp");
    assert.ok(disambiguated.startsWith("grim-pvp-"));
    assert.ok(disambiguated.length <= 40);
    const numericFallback = mod.resolveUniqueConfigSlug(
        "Grim PvP",
        [{id: "cfg_1", slug: "grim-pvp"}, {id: "cfg_2", slug: "grim-pvp-z9x8k"}],
        "cfg_z9x8k"
    );
    assert.equal(numericFallback, "grim-pvp-2");

    // Engine counts sanitization blocks prototype pollution & invalid values
    const sanitizedEngines = mod.sanitizeEngineCounts({
        lb: 3.9,
        anubis: 2,
        badNeg: -1,
        badNaN: Number.NaN,
        badInf: Number.POSITIVE_INFINITY,
        badStr: "5",
        constructor: 99,
        prototype: 77,
    });
    assert.deepEqual(sanitizedEngines, {lb: 3, anubis: 2});

    // Snapshot creation strips ClickGUI, disambiguates colliding slugs, and computes engine breakdown
    const liveModules = [
        makeModule("ClickGUI", {enabled: true, engine: "lb"}),
        makeModule("Tracers", {enabled: true, engine: "lb"}),
        makeModule("ESP", {enabled: true, engine: "lb"}),
        makeModule("KillAura", {enabled: false, engine: "lb"}),
        makeModule("ESP - Meteor", {enabled: true, engine: "meteor"}),
        makeModule("TargetEsp", {enabled: true, engine: "anubis"}),
    ];

    const preset = mod.createPresetSnapshot("Grim PvP", liveModules, {now: 1700000000000});
    assert.equal(preset.name, "Grim PvP");
    assert.equal(preset.slug, "grim-pvp");
    assert.deepEqual(preset.enabledModules, ["ESP", "ESP - Meteor", "TargetEsp", "Tracers"]);
    assert.deepEqual(preset.engines, {lb: 2, meteor: 1, anubis: 1});
    assert.equal(preset.totalModules, 6);

    const collidingPreset = mod.createPresetSnapshot("Grim-PvP!", liveModules, {
        id: "cfg_collide77",
        now: 1700000001000,
        existingPresets: [preset],
    });
    assert.notEqual(collidingPreset.slug, preset.slug);
    assert.ok(collidingPreset.slug.startsWith("grim-pvp-"));

    // Storage persistence, duplicate id deduplication & engines sanitization
    const mem = new Map();
    const fakeStorage = {
        getItem: (k) => mem.get(k) ?? null,
    };
    mem.set(mod.CONFIG_PRESETS_STORAGE_KEY, JSON.stringify([
        preset,
        {...preset, name: "Duplicate ID Should Drop"},
        {id: "bad-no-modules", name: "Broken"},
        {
            id: "has-clickgui",
            name: "Cleaned",
            enabledModules: ["ClickGUI", "ESP", "ESP", ""],
            engines: {lb: 1, bad: -4, weird: "nope", constructor: 5},
        },
    ]));
    mem.set(mod.ACTIVE_PRESET_STORAGE_KEY, preset.id);

    const loaded = mod.loadStoredPresets(fakeStorage);
    assert.equal(loaded.length, 2);
    assert.equal(loaded[0].id, preset.id);
    assert.equal(loaded[0].name, "Grim PvP");
    assert.deepEqual(loaded[1].enabledModules, ["ESP"]);
    assert.deepEqual(loaded[1].engines, {lb: 1});
    assert.equal(mod.loadStoredActivePresetId(fakeStorage), preset.id);

    mem.set(mod.CONFIG_PRESETS_STORAGE_KEY, "{not valid json");
    assert.deepEqual(mod.loadStoredPresets(fakeStorage), []);

    // Export JSON payload
    const exported = mod.buildConfigExportPayload("Grim PvP", liveModules, undefined, 1700000000000);
    assert.equal(exported.format, "meteorbounce-config");
    assert.equal(exported.version, 1);
    assert.equal(exported.client, "MeteorBounce");
    assert.equal(exported.moduleCount, 4);
    assert.deepEqual(exported.enabledModules, ["ESP", "ESP - Meteor", "TargetEsp", "Tracers"]);

    // Import validation: valid JSON + ClickGUI warning + name override
    const validImport = mod.parseAndValidateConfigJson(
        JSON.stringify({...exported, enabledModules: ["ClickGUI", "Nametags", "ESP", "ESP"]}),
        "Custom Name"
    );
    assert.equal(validImport.ok, true);
    assert.equal(validImport.name, "Custom Name");
    assert.deepEqual(validImport.enabledModules, ["ESP", "Nametags"]);
    assert.equal(validImport.warnings.length, 1);

    // Import validation: error cases
    assert.equal(mod.parseAndValidateConfigJson("   ").ok, false);
    assert.equal(mod.parseAndValidateConfigJson("{broken").ok, false);
    assert.equal(mod.parseAndValidateConfigJson("[]").ok, false);
    assert.equal(mod.parseAndValidateConfigJson(JSON.stringify({format: "other", enabledModules: []})).ok, false);
    assert.equal(mod.parseAndValidateConfigJson(JSON.stringify({format: "meteorbounce-config", version: 99, enabledModules: []})).ok, false);
    assert.equal(mod.parseAndValidateConfigJson(JSON.stringify({name: "NoList"})).ok, false);
    assert.equal(mod.parseAndValidateConfigJson(JSON.stringify({enabledModules: ["ESP", 42]})).ok, false);

    // Module diff excludes ClickGUI and toggles only deltas
    const diff = mod.computeModuleToggleDiff(liveModules, ["ESP", "KillAura", "ClickGUI"]);
    assert.deepEqual(diff, [
        {name: "Tracers", enabled: false},
        {name: "KillAura", enabled: true},
        {name: "ESP - Meteor", enabled: false},
        {name: "TargetEsp", enabled: false},
    ]);

    // Optional .localconfig command bridge with safe try/catch fallback
    assert.equal(await mod.tryExecuteLocalConfigCommand("save", "Grim PvP", fakeFetch), true);
    assert.equal(await mod.tryExecuteLocalConfigCommand("load", "Grim PvP", fakeFetch), true);
    assert.equal(fetchCalls.length, 2);
    assert.equal(fetchCalls[0].url, "http://127.0.0.1:15000/api/v1/client/game/command");
    assert.deepEqual(JSON.parse(fetchCalls[0].init.body), {command: ".localconfig save grim-pvp true"});
    assert.deepEqual(JSON.parse(fetchCalls[1].init.body), {command: ".localconfig load grim-pvp"});

    fetchMode = "cmd_fail";
    assert.equal(await mod.tryExecuteLocalConfigCommand("save", "test", fakeFetch), false);
    fetchMode = "http_error";
    assert.equal(await mod.tryExecuteLocalConfigCommand("save", "test", fakeFetch), false);
    fetchMode = "throw";
    assert.equal(await mod.tryExecuteLocalConfigCommand("save", "test", fakeFetch), false);
});

test("EspPreviewCard.svelte visual slot resolution prefers active cross-engine modules and matches aliases", () => {
    const mod = loadTranspiledModuleScript(
        "src/routes/clickgui/EspPreviewCard.svelte",
        {},
        ["ESP_VISUAL_SLOTS", "resolveVisualSlot", "resolveAllVisualSlots"]
    );

    const modules = [
        makeModule("ESP", {enabled: false, engine: "lb"}),
        makeModule("ESP - Meteor", {enabled: true, engine: "meteor"}),
        makeModule("Nametags", {enabled: true, engine: "lb"}),
        makeModule("Tracers", {enabled: false, engine: "lb"}),
        makeModule("TargetEsp", {enabled: true, engine: "anubis", aliases: ["TargetESP", "AnubisTargetEsp"]}),
    ];

    const resolved = mod.resolveAllVisualSlots(modules);
    assert.equal(resolved.esp.enabled, true);
    assert.equal(resolved.esp.moduleName, "ESP - Meteor");
    assert.equal(resolved.nametags.enabled, true);
    assert.equal(resolved.nametags.moduleName, "Nametags");
    assert.equal(resolved.tracers.enabled, false);
    assert.equal(resolved.tracers.available, true);
    assert.equal(resolved.chams.available, false);
    assert.equal(resolved.chams.enabled, false);
    assert.equal(resolved.targetEsp.enabled, true);
    assert.equal(resolved.targetEsp.moduleName, "TargetEsp");
});

test("KeyBinds.svelte formatBindAction maps Hold/Toggle/Smart badges accurately", () => {
    const mod = loadTranspiledModuleScript(
        "src/routes/hud/elements/KeyBinds.svelte",
        {},
        ["formatBindAction"]
    );

    assert.equal(mod.formatBindAction("Hold"), "HOLD");
    assert.equal(mod.formatBindAction("hold"), "HOLD");
    assert.equal(mod.formatBindAction("Toggle"), "TOGGLE");
    assert.equal(mod.formatBindAction("Smart"), "SMART");
    assert.equal(mod.formatBindAction(undefined), "TOGGLE");
});

test("ConfigsChip, ConfigsPopover, PanelToolbar, and ClickGui wire Configs Popover, Ctrl+S Quicksave, and preserve toolbar & glass invariants", () => {
    const chipSrc = readThemeFile("src/routes/clickgui/ConfigsChip.svelte");
    assert.match(chipSrc, /height:\s*32px/);
    assert.match(chipSrc, /flex-shrink:\s*0/);
    assert.match(chipSrc, /--glass-border-color/);
    assert.match(chipSrc, /#8641d9/i);
    assert.match(chipSrc, /aria-haspopup="dialog"/);
    assert.match(chipSrc, /aria-expanded=\{open\}/);
    assert.ok(!/#4677ff/i.test(chipSrc), "ConfigsChip.svelte must not contain #4677ff");

    const popoverSrc = readThemeFile("src/routes/clickgui/ConfigsPopover.svelte");
    assert.match(popoverSrc, /role="dialog"/);
    assert.match(popoverSrc, /aria-modal="true"/);
    assert.match(popoverSrc, /e\.key\s*===\s*["']Escape["']/);
    assert.match(popoverSrc, /modalEl\?\.focus\(\)/);
    assert.match(popoverSrc, /loaded-dot/);
    assert.match(popoverSrc, /#8641d9/i);
    assert.match(popoverSrc, /pendingOverwriteId/);
    assert.match(popoverSrc, /Overwrite\?/);
    assert.match(popoverSrc, /Copy Config JSON/);
    assert.match(popoverSrc, /Import JSON/);
    assert.match(popoverSrc, /importError/);
    assert.match(popoverSrc, /result\.warnings\.length\s*>\s*0[\s\S]*?result\.warnings\.join/);
    assert.match(popoverSrc, /Object\.create\(null\)/);
    assert.match(popoverSrc, /Object\.hasOwn\(/);
    assert.match(popoverSrc, /--glass-border-color/);
    assert.ok(!/backdrop-filter/i.test(popoverSrc), "ConfigsPopover.svelte must avoid backdrop-filter stacking bugs");
    assert.ok(!/#4677ff/i.test(popoverSrc), "ConfigsPopover.svelte must not contain #4677ff");

    const toolbarSrc = readThemeFile("src/routes/clickgui/PanelToolbar.svelte");
    assert.match(toolbarSrc, /configsPanelOpen/);
    assert.match(toolbarSrc, /<BaritoneChip\s*\/>\s*<AntiCheatChip\s*\/>/);
    const antiCheatIdx = toolbarSrc.indexOf("<AntiCheatChip/>");
    const configsIdx = toolbarSrc.indexOf("<ConfigsChip");
    const espBtnIdx = toolbarSrc.indexOf("esp-toggle");
    assert.ok(antiCheatIdx !== -1 && configsIdx > antiCheatIdx, "ConfigsChip must be placed after AntiCheatChip");
    assert.ok(espBtnIdx > configsIdx, "ESP preview toggle button must be placed after ConfigsChip");
    assert.match(toolbarSrc, /@media\s*\(max-width:\s*1640px\)/);
    assert.equal(
        (toolbarSrc.match(/backdrop-filter/gi) ?? []).length,
        2,
        "PanelToolbar.svelte must keep exactly 2 backdrop-filter declarations"
    );
    assert.ok(!/#4677ff/i.test(toolbarSrc), "PanelToolbar.svelte must not contain #4677ff");

    const clickGuiSrc = readThemeFile("src/routes/clickgui/ClickGui.svelte");
    assert.match(clickGuiSrc, /import\s+ConfigsPopover[\s\S]*from\s+["']\.\/ConfigsPopover\.svelte["']/);
    assert.match(clickGuiSrc, /import\s+EspPreviewCard\s+from\s+["']\.\/EspPreviewCard\.svelte["']/);
    assert.match(clickGuiSrc, /\bconfigsPanelOpen\b/);
    assert.match(clickGuiSrc, /configsPanelOpen\.set\(false\)/);
    assert.match(clickGuiSrc, /\{#if\s+\$configsPanelOpen\}/);
    assert.match(clickGuiSrc, /let\s+espPreviewOpen\s*=\s*\$state\(false\)/);
    assert.match(clickGuiSrc, /!modulesLoaded\s*\|\|\s*modules\.length\s*===\s*0/);
    assert.match(clickGuiSrc, /\(e\.ctrlKey\s*\|\|\s*e\.metaKey\)[\s\S]*?e\.key\.toLowerCase\(\)\s*===\s*["']s["']/);
    assert.match(clickGuiSrc, /isTextEntry\(document\.activeElement\)/);
    assert.match(clickGuiSrc, /quicksave-toast/);
    assert.match(clickGuiSrc, /\{#if\s+\$antiCheatPanelOpen\}\s*<AntiCheatPanel\s*\/>\s*\{\/if\}/);
    assert.match(clickGuiSrc, /\$shortcutsOpen\s*\|\|\s*\$antiCheatPanelOpen/);
    assert.ok(!/backdrop-filter/i.test(clickGuiSrc), "ClickGui.svelte must not contain backdrop-filter");
    assert.ok(!/#4677ff/i.test(clickGuiSrc), "ClickGui.svelte must not contain #4677ff");
});

test("EspPreviewCard.svelte renders interactive SVG character silhouette, visual overlays, live toggles, dynamic drag clamp, and checkbox rollback", () => {
    const src = readThemeFile("src/routes/clickgui/EspPreviewCard.svelte");
    assert.match(src, /<svg[\s\S]*?class="esp-stage"/);
    assert.match(src, /esp-obsidian-grid/);
    assert.match(src, /character-silhouette/);
    assert.match(src, /esp-box-layer/);
    assert.match(src, /esp-chams-fill/);
    assert.match(src, /health-bar-layer/);
    assert.match(src, /armor-bar-layer/);
    assert.match(src, /nametag-layer/);
    assert.match(src, /tracer-layer/);
    assert.match(src, /target-esp-layer/);
    assert.match(src, /setModuleEnabled/);
    assert.match(src, /bind:this=\{cardElement\}/);
    assert.match(src, /cardElement\?\.offsetHeight\s*\?\?\s*400/);
    assert.match(src, /inputEl\.checked\s*=\s*previousState/);
    assert.match(src, /Health Bar/);
    assert.match(src, /Armor Bar/);
    assert.match(src, /#8641d9/i);
    assert.match(src, /--glass-border-color/);
    assert.ok(!/backdrop-filter/i.test(src), "EspPreviewCard.svelte must not declare backdrop-filter");
    assert.ok(!/#4677ff/i.test(src), "EspPreviewCard.svelte must not contain #4677ff");
});

test("KeyBinds.svelte implements compact 24-28px accent-underlined header, transitions, HOLD/TOGGLE pills, non-overlapping fetch, and AA glass invariants", () => {
    const src = readThemeFile("src/routes/hud/elements/KeyBinds.svelte");
    const heightMatch = src.match(/\.header\s*\{[\s\S]*?height:\s*(\d+)px/);
    assert.ok(heightMatch, "KeyBinds.svelte .header must declare explicit height in px");
    const headerHeight = Number(heightMatch[1]);
    assert.ok(headerHeight >= 24 && headerHeight <= 28, `Header height ${headerHeight}px must be between 24px and 28px`);

    assert.match(src, /border-bottom:\s*1px\s+solid\s+#8641d9/i);
    assert.match(src, /animate:flip/);
    assert.match(src, /transition:fly/);
    assert.match(src, /inFlight/);
    assert.match(src, /rerunPending/);
    assert.match(src, /e\.value\?\.name\s*===\s*["']Bind["']/);
    assert.match(src, /class="action-badge"/);
    assert.match(src, /"HOLD"/);
    assert.match(src, /"TOGGLE"/);
    assert.match(src, /--glass-border-color/);
    assert.match(src, /--hud-glass-background/);
    assert.match(src, /--hud-glass-header-background/);
    assert.match(src, /max-width:\s*240px/);
    assert.match(src, /tabular-nums/);
    assert.match(src, /color:\s*color-mix\(in srgb,\s*var\(--keybinds-accent-color\)\s*55%,\s*white\)/);
    assert.ok(!/backdrop-filter/i.test(src), "KeyBinds.svelte must not declare backdrop-filter over OpenGL HUD blur");
    assert.ok(!/#4677ff/i.test(src), "KeyBinds.svelte must not contain #4677ff");
});

test("All 6 created/modified Svelte 5 components preprocess and compile cleanly via svelte/compiler", async () => {
    const components = [
        "src/routes/clickgui/ConfigsChip.svelte",
        "src/routes/clickgui/ConfigsPopover.svelte",
        "src/routes/clickgui/EspPreviewCard.svelte",
        "src/routes/clickgui/PanelToolbar.svelte",
        "src/routes/clickgui/ClickGui.svelte",
        "src/routes/hud/elements/KeyBinds.svelte",
    ];

    for (const relPath of components) {
        const source = readThemeFile(relPath);
        const preprocessed = await preprocess(
            source,
            {
                script({content, attributes}) {
                    if (attributes.lang !== "ts") return {code: content};
                    const out = ts.transpileModule(content, {
                        compilerOptions: {
                            target: ts.ScriptTarget.ESNext,
                            module: ts.ModuleKind.ESNext,
                            verbatimModuleSyntax: true,
                        },
                    });
                    return {code: out.outputText};
                },
                style({content, attributes}) {
                    if (attributes.lang !== "scss") return {code: content};
                    const out = sass.compileString(content);
                    return {code: out.css};
                },
            },
            {filename: relPath}
        );

        const result = compile(preprocessed.code, {
            filename: relPath,
            generate: "client",
            runes: true,
        });

        assert.ok(result.js.code.length > 0, `${relPath} must produce compiled JS`);
        const seriousWarnings = result.warnings.filter(
            (w) => !w.code.startsWith("css_unused_selector")
        );
        assert.deepEqual(
            seriousWarnings.map((w) => `${w.code}: ${w.message}`),
            [],
            `${relPath} compiled with Svelte warnings`
        );
    }
});
