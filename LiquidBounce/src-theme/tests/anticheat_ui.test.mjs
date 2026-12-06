import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

function loadAntiCheatModule(fetchImpl) {
    const src = readThemeFile("src/integration/anticheat.ts");
    const stripped = src
        .replace(/^import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");
    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    const factory = new Function(
        "REST_BASE",
        "fetch",
        `${js}
        return {
            ANTI_CHEAT_PROFILES,
            ADAPT_STRICTNESS_LEVELS,
            HYGIENE_RULES,
            getAntiCheatChipState,
            formatAntiCheatChipLabel,
            getAntiCheatStatus,
            updateAntiCheatConfig,
            restoreAntiCheatDefaults,
            setAntiCheatExempt,
            probeAntiCheatPlugins,
        };`
    );
    return factory("http://127.0.0.1:15000", fetchImpl);
}

function makeStatus(overrides = {}) {
    return {
        adaptEnabled: false,
        detectedProfile: "GrimAC",
        detectedProfileId: "grim",
        activeProfile: "GrimAC",
        activeProfileId: "grim",
        manualProfileId: "auto",
        confidence: 92,
        strictness: "balanced",
        strictnessLabel: "Balanced",
        serverBrand: "Paper",
        pingCount: 40,
        pingRateHz: 20.0,
        evidence: [
            {
                source: "PING_PATTERN",
                summary: "-1 step near 0 at 20 Hz",
                suggestedProfile: "GrimAC",
                weight: 55,
            },
        ],
        hygiene: {
            dedupSlot: true,
            rotationSanitizer: true,
            actionOrderGuard: true,
            setbackSettle: true,
            timerBudgetGuard: true,
        },
        hygieneStats: {
            dedupedSlots: 4,
            sanitizedRotations: 11,
            dedupedStatePackets: 3,
            fixedSwingOrders: 2,
            settleTriggers: 1,
            timerClamps: 5,
            totalSanitized: 26,
        },
        activeAdaptations: [],
        flagsTotal: 0,
        flagRatePerMinute: 0,
        ignoredTeleports: 2,
        watchdogEnabled: true,
        autoResumeCooldownSec: 8,
        exemptModules: [],
        pausedModules: [],
        recentEvents: [],
        updatedAtMs: 1700000000000,
        ...overrides,
    };
}

test("anticheat.ts and events.ts expose exact shared JSON contract, REST endpoints, and antiCheatStatus WS event", async () => {
    const acSrc = readThemeFile("src/integration/anticheat.ts");
    for (const symbol of [
        "AntiCheatEvidenceItem",
        "HygieneToggles",
        "HygieneStats",
        "AdaptationRecordItem",
        "PausedModuleItem",
        "WatchdogEventItem",
        "AntiCheatStatusPayload",
        "AntiCheatStatusEvent",
        "AntiCheatConfigPatch",
    ]) {
        assert.match(
            acSrc,
            new RegExp(`export\\s+(?:interface|type)\\s+${symbol}\\b`),
            `anticheat.ts must export ${symbol}`
        );
    }

    for (const field of [
        "adaptEnabled",
        "detectedProfile",
        "detectedProfileId",
        "activeProfile",
        "activeProfileId",
        "manualProfileId",
        "confidence",
        "strictness",
        "strictnessLabel",
        "serverBrand",
        "pingCount",
        "pingRateHz",
        "evidence",
        "hygiene",
        "hygieneStats",
        "activeAdaptations",
        "flagsTotal",
        "flagRatePerMinute",
        "ignoredTeleports",
        "watchdogEnabled",
        "autoResumeCooldownSec",
        "exemptModules",
        "pausedModules",
        "recentEvents",
        "updatedAtMs",
    ]) {
        assert.ok(acSrc.includes(field), `anticheat.ts must include payload field '${field}'`);
    }

    const eventsSrc = readThemeFile("src/integration/events.ts");
    assert.match(eventsSrc, /import\s+type\s*\{\s*AntiCheatStatusEvent\s*\}\s*from\s*["']\.\/anticheat["']/);
    assert.match(eventsSrc, /antiCheatStatus:\s*AntiCheatStatusEvent;/);

    const calls = [];
    const sample = makeStatus({ adaptEnabled: true });
    const mod = loadAntiCheatModule(async (url, init) => {
        calls.push({ url, init });
        return {
            ok: true,
            json: async () => sample,
        };
    });

    assert.equal((await mod.getAntiCheatStatus()).activeProfile, "GrimAC");
    assert.equal((await mod.updateAntiCheatConfig({ adaptEnabled: true, manualProfile: "grim" })).adaptEnabled, true);
    assert.equal((await mod.restoreAntiCheatDefaults()).activeProfile, "GrimAC");
    assert.equal((await mod.setAntiCheatExempt("Speed", true)).activeProfile, "GrimAC");
    assert.equal((await mod.probeAntiCheatPlugins()).activeProfile, "GrimAC");

    assert.deepEqual(
        calls.map((c) => [c.init?.method ?? "GET", c.url]),
        [
            ["GET", "http://127.0.0.1:15000/api/v1/client/anticheat/status"],
            ["POST", "http://127.0.0.1:15000/api/v1/client/anticheat/config"],
            ["POST", "http://127.0.0.1:15000/api/v1/client/anticheat/restore"],
            ["POST", "http://127.0.0.1:15000/api/v1/client/anticheat/exempt"],
            ["POST", "http://127.0.0.1:15000/api/v1/client/anticheat/probe"],
        ]
    );
    assert.deepEqual(JSON.parse(calls[1].init.body), { adaptEnabled: true, manualProfile: "grim" });
    assert.deepEqual(JSON.parse(calls[3].init.body), { module: "Speed", exempt: true });
});

test("anticheat.ts chip state, label formatting, profiles, strictness, and 5 Approach C hygiene rules work accurately", () => {
    const mod = loadAntiCheatModule(async () => ({ ok: false }));

    assert.equal(mod.getAntiCheatChipState(null), "off");
    assert.equal(mod.formatAntiCheatChipLabel(null), "AC · Detect");

    const unknownOff = makeStatus({ activeProfile: "Unknown", adaptEnabled: false });
    assert.equal(mod.getAntiCheatChipState(unknownOff), "off");
    assert.equal(mod.formatAntiCheatChipLabel(unknownOff), "AC · Detect");

    const grimOff = makeStatus({ activeProfile: "GrimAC", adaptEnabled: false });
    assert.equal(mod.getAntiCheatChipState(grimOff), "off");
    assert.equal(mod.formatAntiCheatChipLabel(grimOff), "AC · GrimAC");

    const grimOn = makeStatus({ activeProfile: "GrimAC", adaptEnabled: true, flagsTotal: 0 });
    assert.equal(mod.getAntiCheatChipState(grimOn), "active");
    assert.equal(mod.formatAntiCheatChipLabel(grimOn), "AC · GrimAC · On");

    const grimWarn = makeStatus({ activeProfile: "GrimAC", adaptEnabled: true, flagsTotal: 3, flagRatePerMinute: 4 });
    assert.equal(mod.getAntiCheatChipState(grimWarn), "warn");
    assert.equal(mod.formatAntiCheatChipLabel(grimWarn), "AC · GrimAC · 3f");

    const grimPaused = makeStatus({
        activeProfile: "NCP",
        adaptEnabled: true,
        flagsTotal: 0,
        pausedModules: [{ module: "Speed", pausedAtMs: 1, resumeAtMs: null, reason: "Setbacks" }],
    });
    assert.equal(mod.getAntiCheatChipState(grimPaused), "warn");
    assert.equal(mod.formatAntiCheatChipLabel(grimPaused), "AC · NCP · 1p");

    const grimAlert = makeStatus({ activeProfile: "GrimAC", adaptEnabled: true, flagsTotal: 18, flagRatePerMinute: 15 });
    assert.equal(mod.getAntiCheatChipState(grimAlert), "alert");
    assert.equal(mod.formatAntiCheatChipLabel(grimAlert), "AC · GrimAC · 18f");

    assert.deepEqual(
        mod.ANTI_CHEAT_PROFILES.map((p) => p.id),
        ["auto", "grim", "ncp", "anarchy", "vulcan", "polar", "intave", "matrix", "spartan", "karhu", "verus", "hypixel", "vanilla"]
    );
    assert.deepEqual(
        mod.ADAPT_STRICTNESS_LEVELS.map((s) => s.id),
        ["conservative", "balanced", "loose"]
    );

    const stats = makeStatus().hygieneStats;
    assert.deepEqual(
        mod.HYGIENE_RULES.map((r) => [r.key, r.getCount(stats)]),
        [
            ["dedupSlot", 4],
            ["rotationSanitizer", 11],
            ["actionOrderGuard", 5],
            ["setbackSettle", 1],
            ["timerBudgetGuard", 5],
        ]
    );
});

test("PanelToolbar.svelte places AntiCheatChip immediately after BaritoneChip and ClickGui.svelte mounts AntiCheatPanel", () => {
    const storeSrc = readThemeFile("src/routes/clickgui/clickgui_store.ts");
    assert.match(storeSrc, /export\s+const\s+antiCheatPanelOpen:\s*Writable<boolean>\s*=\s*writable\(false\)/);

    const toolbarSrc = readThemeFile("src/routes/clickgui/PanelToolbar.svelte");
    assert.match(toolbarSrc, /import\s+AntiCheatChip\s+from\s+["']\.\/AntiCheatChip\.svelte["']/);
    assert.match(toolbarSrc, /<BaritoneChip\s*\/>\s*<AntiCheatChip\s*\/>/);
    assert.match(toolbarSrc, /left:\s*16px;\s*right:\s*16px;/);
    assert.match(toolbarSrc, /flex-wrap:\s*wrap;/);
    assert.match(toolbarSrc, /justify-content:\s*center;/);
    assert.match(toolbarSrc, /pointer-events:\s*none;/);
    assert.match(toolbarSrc, />\s*:global\(\*\)\s*\{\s*pointer-events:\s*auto;\s*\}/);

    const baritoneChipSrc = readThemeFile("src/routes/clickgui/BaritoneChip.svelte");
    assert.match(baritoneChipSrc, /\.chip\s*\{[\s\S]*?flex-shrink:\s*0;/);

    const clickGuiSrc = readThemeFile("src/routes/clickgui/ClickGui.svelte");
    assert.match(clickGuiSrc, /import\s+AntiCheatPanel\s+from\s+["']\.\/AntiCheatPanel\.svelte["']/);
    assert.match(clickGuiSrc, /antiCheatPanelOpen/);
    assert.match(clickGuiSrc, /\{#if\s+\$antiCheatPanelOpen\}\s*<AntiCheatPanel\s*\/>\s*\{\/if\}/);
    assert.match(clickGuiSrc, /\$shortcutsOpen\s*\|\|\s*\$antiCheatPanelOpen/);

    const searchSrc = readThemeFile("src/routes/clickgui/Search.svelte");
    assert.match(searchSrc, /antiCheatPanelOpen/);
    assert.match(searchSrc, /shortcutsOpen/);
    assert.match(searchSrc, /if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*\{\s*hasFocus\s*=\s*false;\s*searchInputElement\?\.blur\(\);/);
    assert.match(searchSrc, /function\s+handleKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\b/);
    assert.match(searchSrc, /function\s+handleWindowKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\b/);

    const tabsSrc = readThemeFile("src/routes/clickgui/tabs/Tabs.svelte");
    assert.match(tabsSrc, /import\s*\{[^}]*\bantiCheatPanelOpen\b[^}]*\bshortcutsOpen\b[^}]*\}\s*from\s*["']\.\.\/clickgui_store["']/);
    assert.match(tabsSrc, /function\s+handleWindowKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*return;/);
    assert.match(tabsSrc, /listen\(["']keyboardKey["'][\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*return;/);
});

test("AntiCheatChip.svelte implements right-click quick toggle, WS subscription, compact sizing, and Cosmic Console glass", () => {
    const chipSrc = readThemeFile("src/routes/clickgui/AntiCheatChip.svelte");

    assert.match(chipSrc, /height:\s*32px/);
    assert.match(chipSrc, /flex-shrink:\s*0/);
    assert.match(chipSrc, /max-width:\s*196px/);
    assert.match(chipSrc, /--glass-border-color/);
    assert.match(chipSrc, /#10b981/i);
    assert.match(chipSrc, /#f59e0b/i);
    assert.match(chipSrc, /#ef4444/i);
    assert.match(chipSrc, /oncontextmenu=\{quickToggleAdapt\}/);
    assert.match(chipSrc, /e\.preventDefault\(\)/);
    assert.match(chipSrc, /updateAntiCheatConfig\(\{\s*adaptEnabled:/);
    assert.match(chipSrc, /title="Click: Anti-Cheat controls · Right-click: toggle Active Adapt"/);
    assert.match(chipSrc, /listen\(["']antiCheatStatus["']/);
    assert.match(chipSrc, /getAntiCheatStatus/);
    assert.ok(!/#4677ff/i.test(chipSrc), "AntiCheatChip.svelte must not contain #4677ff");
});

test("AntiCheatPanel.svelte implements honesty banner, Escape close, 5 Approach C hygiene toggles, restore, exempt pins, and Cosmic Console glass", () => {
    const panelSrc = readThemeFile("src/routes/clickgui/AntiCheatPanel.svelte");

    // Modal dimensions, Escape handling, z-index, focus transfer, dialog accessibility
    assert.match(panelSrc, /z-index:\s*2147483647/);
    assert.match(panelSrc, /max-width:\s*820px/);
    assert.match(panelSrc, /max-height:\s*88%/);
    assert.match(panelSrc, /bind:this=\{modalEl\}/);
    assert.match(panelSrc, /modalEl\?\.focus\(\)/);
    assert.match(panelSrc, /role="dialog"/);
    assert.match(panelSrc, /aria-modal="true"/);
    assert.match(panelSrc, /e\.key\s*===\s*["']Escape["']/);
    assert.match(panelSrc, /onDestroy\(\(\)\s*=>\s*\{[\s\S]*close\(\)/);
    assert.match(panelSrc, /aria-label="Close"/);

    // Minor UX polish: preserve exemptInput on failure, live countdown timer, guarded manual Re-scan
    assert.match(panelSrc, /let\s+nowMs\s*=\s*\$state\(Date\.now\(\)\)/);
    assert.match(panelSrc, /hasTimedPause[\s\S]*?setInterval\([\s\S]*?1000\)[\s\S]*?clearInterval/);
    assert.match(panelSrc, /formatResumeNote\(paused\.resumeAtMs,\s*nowMs\)/);
    assert.match(panelSrc, /async\s+function\s+handleAddExempt[\s\S]*?if\s*\(ok\s*&&\s*!destroyed\)\s*\{\s*exemptInput\s*=\s*"";\s*\}/);
    assert.match(panelSrc, /async\s+function\s+refreshStatus\(manual\s*=\s*false\)[\s\S]*?if\s*\(manual\)\s*\{\s*if\s*\(busy\)\s*return;/);
    assert.match(panelSrc, /onclick=\{\(\)\s*=>\s*void\s+refreshStatus\(true\)\}/);

    // Header & Honesty disclaimer
    assert.match(panelSrc, /Anti-Cheat Identification &amp; Adaptation/);
    assert.match(panelSrc, /Active Adapt/);
    assert.ok(
        panelSrc.includes(
            "Active Adapt aligns module modes, caps &amp; packet hygiene to reduce flags and rubberbands on strict servers. No client can guarantee a true anti-cheat bypass or undetectability."
        ),
        "AntiCheatPanel.svelte must display the required honesty disclaimer"
    );

    // Section 1: Detection & Evidence
    assert.match(panelSrc, /Re-scan/);
    assert.match(panelSrc, /Probe Plugins/);
    assert.match(panelSrc, /probeAntiCheatPlugins/);
    assert.match(panelSrc, /Waiting for multiplayer server signals\.\.\./);
    assert.match(panelSrc, /status\.serverBrand/);
    assert.match(panelSrc, /status\.pingCount/);
    assert.match(panelSrc, /status\.pingRateHz/);

    // Section 2: Profile & Strictness
    assert.match(panelSrc, /ANTI_CHEAT_PROFILES/);
    assert.match(panelSrc, /ADAPT_STRICTNESS_LEVELS/);
    assert.match(panelSrc, /manualProfile:\s*profileId/);
    assert.match(panelSrc, /strictness:\s*strictnessId/);

    // Section 3: Packet Hygiene (Approach C)
    assert.match(panelSrc, /HYGIENE_RULES/);
    assert.match(panelSrc, /hygiene:\s*\{\s*\[ruleKey\]:\s*!current\s*\}/);
    const acSrc = readThemeFile("src/integration/anticheat.ts");
    for (const ruleLabel of [
        "Slot Deduplication",
        "Rotation GCD & Pitch Guard",
        "Action & Sprint Order",
        "Post-Setback Settle",
        "Timer Budget Ceiling",
    ]) {
        assert.ok(acSrc.includes(ruleLabel), `anticheat.ts must define Approach C rule '${ruleLabel}'`);
    }

    // Section 4: Active Adaptations & Restore
    assert.match(panelSrc, /Restore My Settings/);
    assert.match(panelSrc, /restoreAntiCheatDefaults/);
    assert.match(panelSrc, /PINNED/);
    assert.match(panelSrc, /record\.originalValue/);
    assert.match(panelSrc, /record\.appliedValue/);

    // Section 5: Watchdog & Exempt Pins
    assert.match(panelSrc, /status\.flagsTotal/);
    assert.match(panelSrc, /status\.flagRatePerMinute/);
    assert.match(panelSrc, /status\.ignoredTeleports/);
    assert.match(panelSrc, /status\.pausedModules/);
    assert.match(panelSrc, /status\.exemptModules/);
    assert.match(panelSrc, /setAntiCheatExempt/);
    assert.match(panelSrc, /recentEventsNewestFirst/);

    // Live WS subscription & Cosmic Console compliance
    assert.match(panelSrc, /listen\(["']antiCheatStatus["']/);
    assert.match(panelSrc, /--glass-border-color/);
    assert.ok(!/#4677ff/i.test(panelSrc), "AntiCheatPanel.svelte must not contain #4677ff");
});
