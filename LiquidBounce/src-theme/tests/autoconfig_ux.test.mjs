import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";
import {compile, preprocess} from "svelte/compiler";
import {
    filterModulesForSimpleView,
    formatAutoConfigChipLabel,
    isSimpleViewModule,
} from "../src/integration/autoconfig.ts";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

test("filterModulesForSimpleView keeps core, enabled, and starred modules while hiding unstarred Meteor/Wurst duplicates", () => {
    const sample = [
        {name: "FullBright", enabled: false},
        {name: "KillAura", enabled: false},
        {name: "KillAura - Meteor", enabled: false},
        {name: "Killaura - Wurst", enabled: true},
        {name: "ObscureExploitModule", enabled: false},
        {name: "StarredCustomMod", enabled: false},
    ];
    const favs = new Set(["StarredCustomMod"]);

    assert.equal(filterModulesForSimpleView(sample, false, favs).length, sample.length);

    const simplified = filterModulesForSimpleView(sample, true, favs).map((m) => m.name);
    assert.deepEqual(simplified, ["FullBright", "KillAura", "Killaura - Wurst", "StarredCustomMod"]);
    assert.equal(isSimpleViewModule({name: "KillAura - Meteor", enabled: false}, favs), false);
    assert.equal(isSimpleViewModule({name: "KillAura - Meteor", enabled: true}, favs), true);
});

test("formatAutoConfigChipLabel highlights active conflicts first, then active setup badge, then default label", () => {
    assert.equal(formatAutoConfigChipLabel(null), "Quick Setup");
    assert.equal(
        formatAutoConfigChipLabel({
            contextSummary: "Singleplayer",
            activeProfileId: "survival_helper",
            canUndo: true,
            recommendation: {
                profileId: "survival_helper",
                title: "Smart Survival & Utility",
                badge: "Survival",
                reason: "Singleplayer",
                honestyNote: "",
                advisories: [],
            },
            profiles: [
                {
                    id: "survival_helper",
                    title: "Smart Survival & Utility",
                    badge: "Survival",
                    summary: "",
                    bestFor: "",
                    honestyNote: "",
                    humanRotations: true,
                    modulesToEnable: [],
                    modulesToDisable: [],
                },
            ],
            conflicts: [],
            keybindConflicts: [],
        }),
        "Setup · Survival",
    );
    assert.equal(
        formatAutoConfigChipLabel({
            contextSummary: "Multiplayer",
            activeProfileId: null,
            canUndo: false,
            recommendation: {
                profileId: "vanilla_plus",
                title: "Everyday Vanilla+",
                badge: "Safest",
                reason: "",
                honestyNote: "",
                advisories: [],
            },
            profiles: [],
            conflicts: [
                {
                    resource: "ROTATION",
                    resourceLabel: "Rotation",
                    effect: "jitter",
                    suggestedKeep: "KillAura",
                    modules: ["KillAura", "Aimbot"],
                },
            ],
            keybindConflicts: [{key: "R", togglesTwice: true, bindings: ["KillAura", "KillAura - Meteor (Meteor bind)"]}],
        }),
        "Setup · 2 fix",
    );
});

test("Quick Setup UI, ConflictBanner Fix All, and 7-engine InterconnectTab respect Cosmic Console invariants", async () => {
    const files = [
        "src/routes/clickgui/AutoConfigChip.svelte",
        "src/routes/clickgui/AutoConfigPanel.svelte",
        "src/routes/clickgui/PanelToolbar.svelte",
        "src/routes/clickgui/ClickGui.svelte",
        "src/routes/clickgui/ConflictBanner.svelte",
        "src/routes/clickgui/tabs/InterconnectTab.svelte",
        "src/routes/clickgui/tabs/SmartTab.svelte",
    ];
    for (const rel of files) {
        const src = readThemeFile(rel);
        assert.ok(!/#4677ff/i.test(src), `${rel} must not contain #4677ff`);
    }

    const toolbar = readThemeFile("src/routes/clickgui/PanelToolbar.svelte");
    assert.match(toolbar, /<AutoConfigChip\s*\/>/);
    assert.match(toolbar, /setSimpleView/);

    const banner = readThemeFile("src/routes/clickgui/ConflictBanner.svelte");
    assert.match(banner, /resolveConflict/);
    assert.match(banner, /Fix All/);

    const interconnect = readThemeFile("src/routes/clickgui/tabs/InterconnectTab.svelte");
    assert.match(interconnect, /7-ENGINE HYBRID/);
    assert.match(interconnect, /Run Together \(Stack Engines\)/);
    assert.match(interconnect, /Sync Shared Settings/);

    for (const svelteFile of [
        "src/routes/clickgui/AutoConfigChip.svelte",
        "src/routes/clickgui/AutoConfigPanel.svelte",
        "src/routes/clickgui/ConflictBanner.svelte",
    ]) {
        const raw = readThemeFile(svelteFile);
        const processed = await preprocess(raw, [
            {
                script: ({content, attributes}) => {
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
                style: () => ({code: ""}),
            },
        ], {filename: svelteFile});
        const compiled = compile(processed.code, {filename: svelteFile});
        assert.ok(compiled.js.code.length > 0, `${svelteFile} must compile cleanly`);
    }
});
