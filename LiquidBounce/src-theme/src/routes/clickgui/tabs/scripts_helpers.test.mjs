import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";

const TABS_DIR = import.meta.dirname;

function loadHelpersModule(restBase = "http://127.0.0.1:15000") {
    const src = fs.readFileSync(path.join(TABS_DIR, "scripts_helpers.ts"), "utf8");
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
        `${js}
        return {
            buildScriptsApiUrl,
            normalizeScriptInfo,
            normalizeScriptSnapshot,
            summarizeScripts,
            getScriptBadgeMeta,
            isScriptEnabledState,
            sortScriptsForDisplay,
            formatScriptDirectory,
            formatScriptLoadedAt,
            getScriptsSnapshot,
            reloadAllScripts,
            toggleScriptEnabled,
            createStarterScript,
        };`,
    );
    return factory(restBase);
}

test("buildScriptsApiUrl normalizes base URLs and path suffixes", () => {
    const mod = loadHelpersModule("http://localhost:15000/");
    assert.equal(mod.buildScriptsApiUrl(), "http://localhost:15000/api/v1/client/scripts");
    assert.equal(mod.buildScriptsApiUrl("/reload"), "http://localhost:15000/api/v1/client/scripts/reload");
    assert.equal(mod.buildScriptsApiUrl("toggle", "http://127.0.0.1:9999///"), "http://127.0.0.1:9999/api/v1/client/scripts/toggle");
});

test("summarizeScripts, sortScriptsForDisplay, and badge helpers classify LOADED/DISABLED/ERROR cleanly", () => {
    const mod = loadHelpersModule();
    const snapshot = mod.normalizeScriptSnapshot({
        scriptsDir: "/tmp/game/LiquidBounce/scripts",
        watchActive: true,
        scripts: [
            {
                name: "_example",
                fileName: "_example.js.disabled",
                path: "/tmp/game/LiquidBounce/scripts/_example.js.disabled",
                state: "DISABLED",
                moduleNames: [],
                commandNames: [],
                error: null,
                lastLoadedAtMs: 0,
            },
            {
                name: "zeta",
                fileName: "zeta.js",
                path: "/tmp/game/LiquidBounce/scripts/zeta.js",
                state: "LOADED",
                moduleNames: ["AutoGreeter"],
                commandNames: ["hello"],
                error: null,
                lastLoadedAtMs: 1700000000000,
            },
            {
                name: "broken",
                fileName: "broken.js",
                path: "/tmp/game/LiquidBounce/scripts/broken.js",
                state: "ERROR",
                moduleNames: [],
                commandNames: [],
                error: "ReferenceError: java is not defined (line 1)",
                lastLoadedAtMs: 1700000001000,
            },
            {
                name: "alpha",
                fileName: "alpha.js",
                path: "/tmp/game/LiquidBounce/scripts/alpha.js",
                state: "LOADED",
                moduleNames: ["FastPing", "ChatTag"],
                commandNames: [],
                error: null,
                lastLoadedAtMs: 1700000002000,
            },
        ],
    });

    const summary = mod.summarizeScripts(snapshot);
    assert.deepEqual(summary, {
        total: 4,
        loaded: 2,
        disabled: 1,
        error: 1,
        totalModules: 3,
        totalCommands: 1,
    });

    const sorted = mod.sortScriptsForDisplay(snapshot.scripts);
    assert.deepEqual(
        sorted.map((item) => item.name),
        ["broken", "alpha", "zeta", "_example"],
        "Errors should sort first, then loaded alphabetically, then disabled",
    );

    assert.deepEqual(mod.getScriptBadgeMeta("LOADED"), { label: "LOADED", tone: "emerald" });
    assert.deepEqual(mod.getScriptBadgeMeta("DISABLED"), { label: "DISABLED", tone: "amber" });
    assert.deepEqual(mod.getScriptBadgeMeta("ERROR"), { label: "ERROR", tone: "rose" });
    assert.equal(mod.isScriptEnabledState("LOADED"), true);
    assert.equal(mod.isScriptEnabledState("ERROR"), true);
    assert.equal(mod.isScriptEnabledState("DISABLED"), false);

    assert.equal(mod.formatScriptDirectory(""), "scripts/");
    const shortened = mod.formatScriptDirectory("/Users/player/Library/Application Support/minecraft/LiquidBounce/scripts", 32);
    assert.equal(shortened.length, 32);
    assert.ok(shortened.startsWith("..."));
    assert.ok(shortened.endsWith("/scripts"));
    assert.equal(mod.formatScriptLoadedAt(0), "Not loaded");
});

test("REST helpers invoke GET /scripts and POST /reload, /toggle, /example with expected payloads and error handling", async () => {
    const mod = loadHelpersModule("http://127.0.0.1:15000");
    const calls = [];
    const fakeSnapshot = {
        scriptsDir: "/game/LiquidBounce/scripts",
        watchActive: true,
        scripts: [
            {
                name: "hello_meteorbounce",
                fileName: "hello_meteorbounce.js",
                path: "/game/LiquidBounce/scripts/hello_meteorbounce.js",
                state: "LOADED",
                moduleNames: ["HelloMeteorbounce"],
                commandNames: ["hellometeorbounce"],
                error: null,
                lastLoadedAtMs: 1700000005000,
            },
        ],
    };

    const fakeFetch = async (url, init) => {
        calls.push({ url, init });
        return {
            ok: true,
            status: 200,
            json: async () => fakeSnapshot,
            text: async () => JSON.stringify(fakeSnapshot),
        };
    };

    const s1 = await mod.getScriptsSnapshot("http://127.0.0.1:15000", fakeFetch);
    assert.equal(s1.watchActive, true);
    assert.equal(s1.scripts.length, 1);

    await mod.reloadAllScripts("http://127.0.0.1:15000", fakeFetch);
    await mod.toggleScriptEnabled("hello_meteorbounce", false, "http://127.0.0.1:15000", fakeFetch);
    await mod.createStarterScript(undefined, "http://127.0.0.1:15000", fakeFetch);
    await mod.createStarterScript("custom.js", "http://127.0.0.1:15000", fakeFetch);

    assert.equal(calls.length, 5);
    assert.equal(calls[0].url, "http://127.0.0.1:15000/api/v1/client/scripts");
    assert.equal(calls[1].url, "http://127.0.0.1:15000/api/v1/client/scripts/reload");
    assert.equal(calls[1].init.method, "POST");
    assert.equal(calls[2].url, "http://127.0.0.1:15000/api/v1/client/scripts/toggle");
    assert.deepEqual(JSON.parse(calls[2].init.body), { name: "hello_meteorbounce", enabled: false });
    assert.equal(calls[3].url, "http://127.0.0.1:15000/api/v1/client/scripts/example");
    assert.equal(calls[3].init.body, undefined);
    assert.deepEqual(JSON.parse(calls[4].init.body), { name: "custom.js" });

    const failingFetch = async () => ({
        ok: false,
        status: 400,
        text: async () => "Unknown script 'missing'",
        json: async () => ({}),
    });
    await assert.rejects(
        () => mod.toggleScriptEnabled("missing", true, "http://127.0.0.1:15000", failingFetch),
        /Unknown script 'missing'/,
    );
});

test("ScriptsCard.svelte matches Cosmic Console design language, Svelte 5 runes, trackUiTask terminal, and hygiene rules", () => {
    const src = fs.readFileSync(path.join(TABS_DIR, "ScriptsCard.svelte"), "utf8");

    // Svelte 5 runes & lifecycle hygiene
    assert.match(src, /\$props\(/);
    assert.match(src, /\$state</);
    assert.match(src, /\$derived\(/);
    assert.match(src, /if \(busy \|\| destroyed\) return;/);
    assert.match(src, /trackUiTask\([^)]*,\s*["']terminal["']\)/);

    // Required UI controls & status tokens
    assert.ok(src.includes("Hot-Reload Watching"), "ScriptsCard must show Hot-Reload Watching pill");
    assert.ok(src.includes("+ Starter Script"), "ScriptsCard must show + Starter Script button");
    assert.match(src, />\s*Reload\s*</);
    assert.ok(src.includes("LOADED"), "ScriptsCard must render LOADED status");
    assert.ok(src.includes("ERROR"), "ScriptsCard must render ERROR status");
    assert.match(src, /role="switch"/);

    // Hardening checks: exact fileName toggle + hot-reload WebSocket refresh
    assert.match(src, /toggleScriptEnabled\(item\.fileName,\s*nextEnabled\)/);
    assert.match(src, /listen\(\s*["']refreshArrayList["']/);

    // Cosmic Console palette & strict visual hygiene
    assert.ok(src.includes("#0b1019"), "ScriptsCard must use Cosmic Console #0b1019 surface");
    assert.ok(src.includes("#101724"), "ScriptsCard must use Cosmic Console #101724 surface");
    assert.match(src, /align-items:\s*flex-start/);
    assert.ok(!/backdrop-filter\s*:/.test(src), "ScriptsCard.svelte must NOT use backdrop-filter");
    assert.ok(!/#4677ff/i.test(src), "ScriptsCard.svelte must NOT contain #4677ff");
});
