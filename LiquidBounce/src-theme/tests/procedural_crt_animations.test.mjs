import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";
import * as sass from "sass";
import {compile as compileSvelte, preprocess as preprocessSvelte} from "svelte/compiler";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

function loadProceduralCrtModule() {
    const src = readThemeFile("src/components/procedural_crt.ts");
    const stripped = src
        .replace(/^import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");

    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    return new Function(
        `${js}
        return {
            CRT_PRESETS,
            getCrtPresetSpec,
            resolveBaritoneCrtState,
            drawProceduralCrtFrame,
        };`
    )();
}

function loadActivityStore() {
    const src = readThemeFile("src/components/lester_activity_store.ts");
    const stripped = src
        .replace(/^import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");

    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    let latestState = null;
    const fakeWritable = (initial) => {
        latestState = initial;
        const subs = new Set();
        return {
            subscribe(fn) {
                subs.add(fn);
                fn(latestState);
                return () => subs.delete(fn);
            },
            set(next) {
                latestState = next;
                for (const fn of subs) fn(next);
            },
        };
    };

    const mod = new Function(
        "writable",
        `${js}
        return {
            beginUiTask,
            finishUiTask,
            cancelUiTask,
            pulseUiCompletion,
            trackUiTask,
            lesterActivity,
        };`
    )(fakeWritable);

    return {mod, getState: () => latestState};
}

function createMockCanvasContext() {
    const calls = {fillRect: 0, fillText: 0, strokeRect: 0};
    return {
        calls,
        fillStyle: "",
        strokeStyle: "",
        lineWidth: 1,
        font: "",
        textBaseline: "top",
        textAlign: "left",
        createRadialGradient() {
            return {addColorStop() {}};
        },
        fillRect(x, y, w, h) {
            assert.ok(Number.isFinite(x) && Number.isFinite(y) && Number.isFinite(w) && Number.isFinite(h));
            calls.fillRect += 1;
        },
        strokeRect(x, y, w, h) {
            assert.ok(Number.isFinite(x) && Number.isFinite(y) && Number.isFinite(w) && Number.isFinite(h));
            calls.strokeRect += 1;
        },
        fillText(text, x, y) {
            assert.equal(typeof text, "string");
            assert.ok(Number.isFinite(x) && Number.isFinite(y));
            calls.fillText += 1;
        },
    };
}

test("procedural_crt.ts exposes all 5 clean-room presets with uniform 16x10 glyph masks", () => {
    const mod = loadProceduralCrtModule();
    const expected = ["terminal", "compass", "signal", "static", "radar"];

    for (const id of expected) {
        const spec = mod.getCrtPresetSpec(id);
        assert.equal(spec.id, id);
        for (const maskName of ["workingMask", "finishedMask", "alertMask"]) {
            const mask = spec[maskName];
            assert.equal(mask.length, 10, `${id}.${maskName} must have 10 rows`);
            for (const row of mask) {
                assert.equal(row.length, 16, `${id}.${maskName} rows must be 16 chars`);
            }
        }
    }
});

test("resolveBaritoneCrtState maps idle, navigating, solving, paused, failed, and arrived states accurately", () => {
    const mod = loadProceduralCrtModule();

    assert.deepEqual(mod.resolveBaritoneCrtState(null), {
        phase: "idle",
        active: false,
        headerText: "STANDBY",
        progress: null,
    });

    assert.deepEqual(
        mod.resolveBaritoneCrtState({
            active: true,
            pausedBy: [],
            lastFailure: null,
            headline: "Planning route to diamond_ore",
            progressDone: 3,
            progressTotal: 10,
        }),
        {
            phase: "working",
            active: true,
            headerText: "SOLVING PATH",
            progress: 0.3,
        }
    );

    assert.deepEqual(
        mod.resolveBaritoneCrtState({
            active: true,
            pausedBy: [],
            lastFailure: null,
            headline: "Walking to (120, 64, -40)",
        }),
        {
            phase: "working",
            active: true,
            headerText: "NAVIGATING",
            progress: null,
        }
    );

    assert.equal(
        mod.resolveBaritoneCrtState({active: false, pausedBy: ["SafeMode"], lastFailure: null}).phase,
        "paused"
    );

    const failed = mod.resolveBaritoneCrtState({active: false, pausedBy: [], lastFailure: "Path timeout"});
    assert.equal(failed.phase, "alert");
    assert.equal(failed.headerText, "STALLED");

    const arrived = mod.resolveBaritoneCrtState({active: false, pausedBy: [], lastFailure: null}, true);
    assert.equal(arrived.phase, "finished");
    assert.equal(arrived.headerText, "ARRIVED");
    assert.equal(arrived.progress, 1);
});

test("drawProceduralCrtFrame renders every preset across working, finished, paused, alert, and idle phases", () => {
    const mod = loadProceduralCrtModule();
    const presets = ["terminal", "compass", "signal", "static", "radar"];
    const phases = ["working", "finished", "paused", "alert", "idle"];

    for (const preset of presets) {
        for (const phase of phases) {
            const ctx = createMockCanvasContext();
            mod.drawProceduralCrtFrame(ctx, {
                preset,
                phase,
                elapsedMs: phase === "finished" ? 240 : 650,
                width: preset === "static" ? 220 : 132,
                height: preset === "static" ? 82 : 118,
                progress: phase === "working" ? 0.45 : null,
            });
            assert.ok(ctx.calls.fillRect > 0, `${preset}/${phase} must paint rects`);
            assert.ok(ctx.calls.fillText > 0, `${preset}/${phase} must draw ASCII glyphs/text`);
        }
    }
});

test("lester_activity_store tracks per-task presets and cancels cleanly on rejected work", async () => {
    const {mod, getState} = loadActivityStore();

    mod.beginUiTask("ac-1", "PROBING SERVER", "radar");
    assert.equal(getState().phase, "working");
    assert.equal(getState().preset, "radar");
    assert.equal(getState().label, "PROBING SERVER");

    mod.beginUiTask("mp-1", "PINGING SERVERS", "signal");
    assert.equal(getState().preset, "signal");
    assert.equal(getState().activeCount, 2);

    mod.cancelUiTask("mp-1");
    assert.equal(getState().phase, "working");
    assert.equal(getState().preset, "radar");
    assert.equal(getState().activeCount, 1);

    mod.cancelUiTask("ac-1");
    assert.equal(getState().phase, "idle");

    await assert.rejects(
        () => mod.trackUiTask("FAILING OP", async () => { throw new Error("boom"); }, "SHOULD NOT SHOW", "radar"),
        /boom/
    );
    assert.equal(getState().phase, "idle", "Rejected trackUiTask must not enter finished burst");
});

test("All updated CRT & hook components compile via Svelte 5, stay clean-room, and avoid #4677ff", async () => {
    const targets = [
        "src/components/ProceduralCrt.svelte",
        "src/components/LesterActivityIndicator.svelte",
        "src/routes/baritone/StatusCard.svelte",
        "src/routes/menu/disconnected/Disconnected.svelte",
        "src/routes/menu/multiplayer/Multiplayer.svelte",
        "src/routes/clickgui/tabs/InterconnectTab.svelte",
        "src/routes/clickgui/tabs/SmartTab.svelte",
        "src/routes/clickgui/AntiCheatPanel.svelte",
    ];

    for (const rel of targets) {
        const src = readThemeFile(rel);
        assert.equal(src.toLowerCase().includes("#4677ff"), false, `${rel} must not use #4677ff`);
        assert.equal(src.includes(".webp"), false, `${rel} must remain clean-room without third-party WebP images`);
    }

    assert.ok(readThemeFile("src/routes/baritone/StatusCard.svelte").includes('preset="compass"'));
    assert.ok(readThemeFile("src/routes/menu/disconnected/Disconnected.svelte").includes('preset={isReconnecting ? "signal" : "static"}'));
    assert.ok(readThemeFile("src/routes/menu/multiplayer/Multiplayer.svelte").includes('"signal"'));
    assert.ok(readThemeFile("src/routes/clickgui/tabs/InterconnectTab.svelte").includes("trackUiTask"));
    assert.ok(readThemeFile("src/routes/clickgui/tabs/SmartTab.svelte").includes("trackUiTask"));
    assert.ok(readThemeFile("src/routes/clickgui/AntiCheatPanel.svelte").includes('"radar"'));

    for (const rel of [
        "src/components/ProceduralCrt.svelte",
        "src/components/LesterActivityIndicator.svelte",
        "src/routes/baritone/StatusCard.svelte",
        "src/routes/menu/disconnected/Disconnected.svelte",
    ]) {
        const src = readThemeFile(rel);
        const preprocessed = await preprocessSvelte(
            src,
            [
                {
                    script({content, attributes}) {
                        if (attributes.lang !== "ts") return;
                        const out = ts.transpileModule(content, {
                            compilerOptions: {
                                target: ts.ScriptTarget.ES2022,
                                module: ts.ModuleKind.ESNext,
                                verbatimModuleSyntax: true,
                            },
                        });
                        return {code: out.outputText};
                    },
                    style({content, attributes}) {
                        if (attributes.lang !== "scss") return;
                        return {code: sass.compileString(content).css};
                    },
                },
            ],
            {filename: path.basename(rel)}
        );
        const compiled = compileSvelte(preprocessed.code, {
            filename: path.basename(rel),
            runes: true,
        });
        assert.ok(compiled.js.code.length > 0, `${rel} must compile cleanly`);
    }
});
