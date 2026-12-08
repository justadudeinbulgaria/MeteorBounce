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

function loadStorePass3Helpers() {
    const src = readThemeFile("src/routes/clickgui/clickgui_store.ts");
    const stripped = src
        .replace(/^import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");

    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    const scheduledTimers = [];
    const fakeWritable = (initial) => {
        let value = initial;
        const subs = new Set();
        return {
            subscribe(fn) {
                subs.add(fn);
                fn(value);
                return () => subs.delete(fn);
            },
            set(next) {
                value = next;
                for (const fn of subs) fn(value);
            },
            update(updater) {
                value = updater(value);
                for (const fn of subs) fn(value);
            },
            _get() {
                return value;
            },
        };
    };
    const fakeDerived = (_stores, fn) => fakeWritable(fn([{width: 1920, height: 1080}, 2]));
    const fakeWindow = {innerWidth: 1920, innerHeight: 1080, addEventListener() {}};
    const fakeLocalStorage = {getItem() { return null; }};
    const fakeSetItem = async () => {};
    const fakeGetInterconnectFamilies = async () => [];
    const fakeSetTimeout = (fn, ms) => {
        const entry = {fn, ms};
        scheduledTimers.push(entry);
        return scheduledTimers.length;
    };

    const factory = new Function(
        "writable",
        "derived",
        "window",
        "localStorage",
        "setItem",
        "getInterconnectFamilies",
        "setTimeout",
        `${js}
        return {
            highlightModuleName,
            jumpHighlightTarget,
            triggerJumpHighlight,
            suppressTabSwitch,
            isTabSwitchSuppressed,
            shouldExpandGroupForJump,
            normalizeSettingLabelText,
            matchesSettingLabel,
            extractSettingEntries,
            indexModuleSettings,
            indexModuleSettingsBatch,
            hasIndexedModuleSettings,
            settingSearchIndex,
            computeSteppedValue,
            computeSteppedRange,
            baseEngine,
            matchesEngineFilter,
        };`
    );

    const mod = factory(
        fakeWritable,
        fakeDerived,
        fakeWindow,
        fakeLocalStorage,
        fakeSetItem,
        fakeGetInterconnectFamilies,
        fakeSetTimeout,
    );

    return {mod, scheduledTimers};
}

test("clickgui_store.ts extractSettingEntries indexes top-level, nested configurable, toggleable, and active choice settings cleanly", () => {
    const {mod} = loadStorePass3Helpers();

    const configurable = {
        valueType: "CONFIGURABLE",
        name: "KillAura",
        value: [
            {valueType: "BIND", name: "Bind", value: {boundKey: "key.keyboard.r", action: "Toggle", modifiers: []}},
            {valueType: "BOOLEAN", name: "Hidden", value: false},
            {valueType: "FLOAT", name: "Range", value: 3.4, description: "Attack reach distance"},
            {
                valueType: "CONFIGURABLE",
                name: "Rotations",
                value: [
                    {valueType: "FLOAT_RANGE", name: "TurnSpeed", value: {from: 40, to: 80}, description: "Yaw/pitch slew"},
                ],
            },
            {
                valueType: "TOGGLEABLE",
                name: "Criticals",
                value: [
                    {valueType: "BOOLEAN", name: "Enabled", value: true},
                    {valueType: "INT", name: "Delay", value: 2},
                ],
            },
            {
                valueType: "CHOICE",
                name: "TargetMode",
                active: "Single",
                choices: {
                    Single: {
                        valueType: "CONFIGURABLE",
                        name: "Single",
                        value: [
                            {valueType: "BOOLEAN", name: "LockTarget", value: true},
                        ],
                    },
                    Multi: {
                        valueType: "CONFIGURABLE",
                        name: "Multi",
                        value: [
                            {valueType: "INT", name: "MaxTargets", value: 4},
                        ],
                    },
                },
            },
        ],
    };

    const entries = mod.extractSettingEntries("KillAura", "Combat", "lb", configurable);
    const paths = entries.map(e => e.settingPath.join(" > "));

    assert.ok(!paths.includes("Bind"), "Boilerplate Bind must not pollute setting search index");
    assert.ok(!paths.includes("Hidden"), "Boilerplate Hidden must not pollute setting search index");
    assert.ok(!paths.includes("Criticals > Enabled"), "Synthetic toggleable Enabled must be skipped");
    assert.deepEqual(paths, [
        "Range",
        "Rotations",
        "Rotations > TurnSpeed",
        "Criticals",
        "Criticals > Delay",
        "TargetMode",
        "TargetMode > LockTarget",
    ]);

    const turnSpeed = entries.find(e => e.settingName === "TurnSpeed");
    assert.equal(turnSpeed.moduleName, "KillAura");
    assert.equal(turnSpeed.category, "Combat");
    assert.equal(turnSpeed.engine, "lb");
    assert.equal(turnSpeed.compactLabel, "rotationsturnspeed");
    assert.equal(turnSpeed.lowerDescription, "yaw/pitch slew");

    assert.deepEqual(mod.extractSettingEntries("Empty", "Misc", "lb", undefined), []);

    assert.equal(mod.hasIndexedModuleSettings("KillAura"), false);
    mod.indexModuleSettings("KillAura", "Combat", "lb", configurable);
    assert.equal(mod.hasIndexedModuleSettings("KillAura"), true);
    assert.equal(mod.settingSearchIndex._get().get("KillAura").length, 7);
});

test("clickgui_store.ts triggerJumpHighlight emits monotonic nonces and guards against stale timeout clears", () => {
    const {mod, scheduledTimers} = loadStorePass3Helpers();

    const first = mod.triggerJumpHighlight("KillAura", "Range", ["Range"]);
    assert.equal(first.moduleName, "KillAura");
    assert.equal(first.settingName, "Range");
    assert.equal(first.nonce, 1);
    assert.deepEqual(mod.jumpHighlightTarget._get(), first);
    assert.equal(mod.highlightModuleName._get(), "KillAura");

    const second = mod.triggerJumpHighlight("KillAura", "TurnSpeed", ["Rotations", "TurnSpeed"]);
    assert.equal(second.nonce, 2);
    assert.equal(mod.jumpHighlightTarget._get().settingName, "TurnSpeed");

    // Fire the first jumpHighlightTarget timer: it MUST NOT clear the newer nonce=2 target
    scheduledTimers[0].fn();
    assert.equal(mod.jumpHighlightTarget._get()?.nonce, 2);

    // Fire the second jumpHighlightTarget timer: now it clears cleanly
    scheduledTimers[2].fn();
    assert.equal(mod.jumpHighlightTarget._get(), null);
});

test("clickgui_store.ts computeSteppedValue and computeSteppedRange handle normal, Shift 10x, Alt fine, clamping, and non-crossing bounds", () => {
    const {mod} = loadStorePass3Helpers();

    // Float normal, Shift 10x, Alt fine, floating drift elimination
    assert.equal(
        mod.computeSteppedValue({current: 0.1, min: 0, max: 6, baseStep: 0.2, direction: 1}),
        0.3
    );
    assert.equal(
        mod.computeSteppedValue({current: 3.0, min: 0, max: 6, baseStep: 0.01, direction: 1, shiftKey: true}),
        3.1
    );
    assert.equal(
        mod.computeSteppedValue({current: 3.0, min: 0, max: 6, baseStep: 0.01, direction: 1, altKey: true}),
        3.001
    );
    assert.equal(
        mod.computeSteppedValue({current: 3.0, min: 0, max: 6, baseStep: 0.01, direction: -1, altKey: true}),
        2.999
    );
    // Clamping at boundaries
    assert.equal(
        mod.computeSteppedValue({current: 5.95, min: 0, max: 6, baseStep: 0.01, direction: 1, shiftKey: true}),
        6
    );
    assert.equal(
        mod.computeSteppedValue({current: 0.02, min: 0, max: 6, baseStep: 0.01, direction: -1, shiftKey: true}),
        0
    );

    // Int normal, Shift 10x, Alt fine, clamping
    assert.equal(
        mod.computeSteppedValue({current: 10, min: 0, max: 20, baseStep: 1, direction: 1, isInt: true}),
        11
    );
    assert.equal(
        mod.computeSteppedValue({current: 10, min: 0, max: 20, baseStep: 1, direction: 1, shiftKey: true, isInt: true}),
        20
    );
    assert.equal(
        mod.computeSteppedValue({current: 10, min: 0, max: 20, baseStep: 1, direction: -1, altKey: true, isInt: true}),
        9
    );

    // Float range: lower handle cannot exceed upper handle, upper handle cannot go below lower handle
    assert.deepEqual(
        mod.computeSteppedRange([2.95, 3.0], 0, 0, 6, 0.01, 1, true, false, false),
        [3.0, 3.0]
    );
    assert.deepEqual(
        mod.computeSteppedRange([2.5, 2.55], 1, 0, 6, 0.01, -1, true, false, false),
        [2.5, 2.5]
    );
    assert.deepEqual(
        mod.computeSteppedRange([2.5, 3.5], 1, 0, 6, 0.01, 1, false, true, false),
        [2.5, 3.501]
    );

    // Int range: normal & Shift clamping without crossing
    assert.deepEqual(
        mod.computeSteppedRange([4, 10], 0, 0, 20, 1, 1, true, false, true),
        [10, 10]
    );
    assert.deepEqual(
        mod.computeSteppedRange([4, 10], 1, 0, 20, 1, -1, true, false, true),
        [4, 4]
    );
});

test("Upgrade 1: Search.svelte, Panel.svelte, and Module.svelte wire Ctrl+F/Cmd+F, setting breadcrumbs, and Jump-Highlight pulse", () => {
    const searchSrc = readThemeFile("src/routes/clickgui/Search.svelte");
    const panelSrc = readThemeFile("src/routes/clickgui/Panel.svelte");
    const moduleSrc = readThemeFile("src/routes/clickgui/Module.svelte");

    // Ctrl+F / Cmd+F global shortcut, Alt/text-input isolation & configsPanelOpen modal isolation
    assert.match(searchSrc, /\(e\.ctrlKey\s*\|\|\s*e\.metaKey\)\s*&&\s*!e\.altKey\s*&&\s*e\.key\.toLowerCase\(\)\s*===\s*"f"/);
    assert.match(searchSrc, /!\(e\.mods\s*&\s*4\)\s*&&\s*canFocusSearchShortcut\(\)/);
    assert.match(searchSrc, /function\s+canFocusSearchShortcut\(\):\s*boolean\s*\{[\s\S]*?active\s*===\s*searchInputElement\s*\|\|\s*!isTextEntry\(active\)/);
    assert.match(searchSrc, /if\s*\(isCtrlF\)\s*\{\s*if\s*\(!canFocusSearchShortcut\(\)\)\s*\{\s*return;\s*\}\s*e\.preventDefault\(\);\s*e\.stopPropagation\(\);\s*focusSearch\(\);/);
    assert.match(searchSrc, /!isTextEntry\(document\.activeElement\)/);
    assert.match(searchSrc, /configsPanelOpen/);
    assert.match(searchSrc, /\$:\s*if\s*\(\$configsPanelOpen\)\s*\{\s*hasFocus\s*=\s*false;\s*searchInputElement\?\.blur\(\);/);
    assert.match(searchSrc, /if\s*\(e\.key\s*===\s*"Tab"\)\s*\{\s*if\s*\(searchResults\.length\s*>\s*0\)\s*\{\s*e\.preventDefault\(\);\s*e\.stopPropagation\(\);\s*suppressTabSwitch\(/);

    // Setting-level search + batched lazy indexing + Category › Module › Setting breadcrumbs
    assert.match(searchSrc, /settingSearchIndex/);
    assert.match(searchSrc, /indexModuleSettingsBatch/);
    assert.match(searchSrc, /attemptedSettingIndex/);
    assert.match(searchSrc, /getModuleSettings\(/);
    assert.match(searchSrc, /onMount\(async\s*\(\)\s*=>\s*\{[\s\S]*?if\s*\(destroyed\)\s*return;/);
    const handleWindowClickBody = searchSrc.match(/function\s+handleWindowClick[\s\S]*?\n    \}/)?.[0] ?? "";
    assert.match(handleWindowClickBody, /clearSearchResults\(\)/);
    assert.doesNotMatch(handleWindowClickBody, /reset\(\)/);
    assert.match(searchSrc, /\.crumb-category\s*\{[\s\S]*?82%/);
    assert.match(searchSrc, /class="result-breadcrumb"/);
    assert.match(searchSrc, /class="crumb crumb-category"/);
    assert.match(searchSrc, /class="crumb crumb-module"/);
    assert.match(searchSrc, /class="crumb crumb-setting"/);
    assert.ok(searchSrc.includes("›"), "Search.svelte must render › breadcrumb separators");
    assert.match(searchSrc, /triggerJumpHighlight/);

    // Preserve Anubis backdrop-filter budget (exact count === 2)
    assert.equal(
        (searchSrc.match(/backdrop-filter/gi) ?? []).length,
        2,
        "Search.svelte must preserve exact backdrop-filter count"
    );

    // Panel ensures visibility & expansion on jumpHighlightTarget without double z-index/save bump
    assert.match(panelSrc, /jumpHighlightTarget\.subscribe\(/);
    assert.match(panelSrc, /if\s*\(!name\s*\|\|\s*\$jumpHighlightTarget\?\.moduleName\s*===\s*name\)\s*return;/);
    assert.match(panelSrc, /panelConfig\.expanded\s*=\s*true;/);
    assert.match(panelSrc, /rowsBuilt\s*=\s*true;/);
    assert.match(panelSrc, /fixPosition\(\);/);
    assert.match(panelSrc, /category=\{moduleCategory\}/);

    // Module opens settings, deduplicates concurrent fetches, covers all nested selectors, aligns timers >= 1600ms
    assert.match(moduleSrc, /jumpHighlightTarget\.subscribe\(/);
    assert.match(moduleSrc, /indexModuleSettings\(/);
    assert.match(moduleSrc, /if\s*\(settingsFetchPromise\)\s*\{\s*return\s+settingsFetchPromise;/);
    assert.match(moduleSrc, /const\s+JUMP_CLEAR_MS\s*=\s*1650/);
    assert.match(moduleSrc, /:scope > \.dropdown > \.head > \.text/);
    assert.match(moduleSrc, /:scope > \.head > label > \.name/);
    assert.match(moduleSrc, /:scope > \.head > \.name/);
    assert.match(moduleSrc, /:scope > \.change-bind > \.name/);
    assert.match(moduleSrc, /matchesSettingLabel\(/);
    assert.match(moduleSrc, /clearLegacyHighlightTimers\(\)/);
    assert.match(moduleSrc, /data-setting-name=\{setting\.name\}/);
    assert.match(moduleSrc, /scrollIntoView\(\{\s*behavior:\s*"smooth",\s*block:\s*"center",?\s*\}\)/);
    assert.match(moduleSrc, /@keyframes\s+mb-jump-highlight\b/);
    assert.match(moduleSrc, /animation:\s*mb-jump-highlight\s+1\.2s\b/);
    assert.match(moduleSrc, /#8641d9/i);

    // Nested setting groups auto-expand reactively on jumpHighlightTarget
    for (const groupFile of [
        "src/routes/clickgui/setting/ConfigurableSetting.svelte",
        "src/routes/clickgui/setting/TogglableSetting.svelte",
        "src/routes/clickgui/setting/ChoiceSetting.svelte",
    ]) {
        const groupSrc = readThemeFile(groupFile);
        assert.match(groupSrc, /shouldExpandGroupForJump\(\$jumpHighlightTarget,\s*thisPath\)/, `${groupFile} must auto-expand on jumpHighlightTarget`);
    }
});

test("Upgrade 2: Split-contrast sliders & precision Arrow/Shift/Alt/Ctrl+Wheel stepping across all 4 numeric slider components", () => {
    const sliderScss = readThemeFile("src/routes/clickgui/setting/nouislider.scss");
    assert.match(sliderScss, /\.noUi-connect\s*\{[\s\S]*?linear-gradient\(/);
    assert.match(sliderScss, /#8641d9/i);
    assert.match(sliderScss, /:focus-visible/);
    assert.match(sliderScss, /:focus-within/);

    const sliderFiles = [
        {file: "src/routes/clickgui/setting/FloatSetting.svelte", helper: "computeSteppedValue"},
        {file: "src/routes/clickgui/setting/IntSetting.svelte", helper: "computeSteppedValue"},
        {file: "src/routes/clickgui/setting/FloatRangeSetting.svelte", helper: "computeSteppedRange"},
        {file: "src/routes/clickgui/setting/IntRangeSetting.svelte", helper: "computeSteppedRange"},
    ];

    for (const {file, helper} of sliderFiles) {
        const src = readThemeFile(file);
        assert.match(src, new RegExp(`\\b${helper}\\b`), `${file} must use ${helper}`);
        assert.match(src, /keyboardSupport:\s*false/, `${file} must disable conflicting built-in noUiSlider arrow handler`);
        assert.match(src, /handleAttributes:\s*\[/, `${file} must preserve handle tabindex via handleAttributes`);
        assert.match(src, /isTextEntry\(e\.target as Element\)/, `${file} must guard against intercepting text inputs`);
        assert.match(src, /e\.key\s*!==\s*"ArrowLeft"\s*&&\s*e\.key\s*!==\s*"ArrowRight"/, `${file} must handle ArrowLeft/ArrowRight`);
        assert.match(src, /e\.preventDefault\(\);\s*\n\s*e\.stopPropagation\(\);/, `${file} must prevent default & stop propagation`);
        assert.match(src, /e\.shiftKey/, `${file} must support Shift 10x stepping`);
        assert.match(src, /e\.altKey/, `${file} must support Alt fine stepping`);
        assert.match(src, /if\s*\(!e\.ctrlKey\s*\|\|\s*!apiSlider\)\s*return;/, `${file} must support Ctrl+Wheel nudging`);
        assert.match(src, /addEventListener\("wheel",\s*handleSliderWheel,\s*\{\s*passive:\s*false\s*\}\)/, `${file} must register non-passive wheel listener`);
        assert.match(src, /removeEventListener\("wheel",\s*handleSliderWheel\)/, `${file} must clean up wheel listener on destroy`);
        assert.match(src, /apiSlider\.set\([^)]*,\s*true,\s*true\)/, `${file} must pass exactInput=true so fine steps survive & dispatch change`);
        assert.match(src, /class="value value-pill"/, `${file} must render tabular-nums value readout pill`);
        assert.match(src, /font-variant-numeric:\s*tabular-nums/, `${file} must use tabular-nums`);
    }
});

test("Upgrade 3: 3-tier inset depth, edge-fade truncation, Switch hover-preview tick, and sliding Tabs underline bar", () => {
    const moduleSrc = readThemeFile("src/routes/clickgui/Module.svelte");
    const dropdownSrc = readThemeFile("src/routes/clickgui/setting/common/Dropdown.svelte");
    const switchSrc = readThemeFile("src/routes/clickgui/setting/common/Switch.svelte");
    const tabsSrc = readThemeFile("src/routes/clickgui/tabs/Tabs.svelte");

    // 3rd-tier obsidian inset well on expanded module settings
    assert.match(moduleSrc, /inset\s+0\s+2px\s+8px\s+rgba\(4,\s*2,\s*12,\s*0\.45\)/);
    assert.match(moduleSrc, /border:\s*1px\s+solid\b/);
    assert.match(moduleSrc, /border-left:\s*solid\s+2px\b/);

    // Smooth CSS mask-image right-edge fade truncation on Module titles & Dropdown labels
    assert.match(moduleSrc, /\.module-title\s*\{[\s\S]*?mask-image:\s*linear-gradient\(/);
    assert.match(moduleSrc, /\.module-title\s*\{[\s\S]*?text-overflow:\s*clip/);
    assert.match(dropdownSrc, /\.text\s*\{[\s\S]*?mask-image:\s*linear-gradient\(/);
    assert.match(dropdownSrc, /\.text\s*\{[\s\S]*?text-overflow:\s*clip/);
    assert.match(dropdownSrc, /\.head\s*\{[\s\S]*?&::after\s*\{[\s\S]*?@include\s+icon-settings-expand\(\)/);
    assert.doesNotMatch(dropdownSrc, /\.text::after/, "Dropdown expand arrow must sit on .head::after so mask-image never fades it");

    // Subtle hover-preview tick/glow inside Switch.svelte
    assert.match(switchSrc, /class="preview-tick"/);
    assert.match(switchSrc, /&:not\(\.disabled\):hover/);
    assert.match(switchSrc, /rgba\(134,\s*65,\s*217,/);
    assert.match(switchSrc, /input:focus-visible\s*\+\s*\.slider/);

    // Smooth sliding #8641d9 active underline bar indicator inside Tabs.svelte (Svelte 5 runes)
    assert.match(tabsSrc, /class="tab-active-underline"/);
    assert.match(tabsSrc, /translateX\(\{indicatorLeft\}px\);\s*width:\s*\{indicatorWidth\}px;/);
    assert.match(tabsSrc, /function\s+updateUnderline\(/);
    assert.match(tabsSrc, /ResizeObserver/);
    assert.match(tabsSrc, /#8641d9/i);
    assert.match(tabsSrc, /onresize=\{updateUnderline\}/);
    assert.match(tabsSrc, /if\s*\(e\.defaultPrevented\)\s*return;/);
    assert.match(tabsSrc, /if\s*\(\$configsPanelOpen\)\s*return;/);
    assert.match(tabsSrc, /isTabSwitchSuppressed\(\)/);
    assert.match(tabsSrc, /tick\(\)\.then\(\(\)\s*=>\s*\{\s*if\s*\(!destroyed\)\s*updateUnderline\(\);/);

    // Dropdown heading keeps clean single-line text without embedded newline before &bull;
    assert.match(dropdownSrc, /<span class="text">\{\$spaceSeperatedNames \? convertToSpacedString\(name\) : name\} &bull; \{\$spaceSeperatedNames \? convertToSpacedString\(value\) : value\}<\/span>/);
});

test("Palette compliance: zero #4677ff LiquidBounce blue introduced in any UI Pass 3A file", () => {
    const ownedFiles = [
        "src/routes/clickgui/Search.svelte",
        "src/routes/clickgui/clickgui_store.ts",
        "src/routes/clickgui/Module.svelte",
        "src/routes/clickgui/Panel.svelte",
        "src/routes/clickgui/tabs/Tabs.svelte",
        "src/routes/clickgui/setting/FloatSetting.svelte",
        "src/routes/clickgui/setting/IntSetting.svelte",
        "src/routes/clickgui/setting/FloatRangeSetting.svelte",
        "src/routes/clickgui/setting/IntRangeSetting.svelte",
        "src/routes/clickgui/setting/common/Switch.svelte",
        "src/routes/clickgui/setting/common/Dropdown.svelte",
        "src/routes/clickgui/setting/ConfigurableSetting.svelte",
        "src/routes/clickgui/setting/TogglableSetting.svelte",
        "src/routes/clickgui/setting/ChoiceSetting.svelte",
        "src/routes/clickgui/setting/nouislider.scss",
    ];
    for (const relPath of ownedFiles) {
        const src = readThemeFile(relPath);
        assert.doesNotMatch(src, /#4677ff/i, `${relPath} must never introduce #4677ff`);
    }
});

test("Runtime review-fix helpers: shouldExpandGroupForJump, matchesSettingLabel, indexModuleSettingsBatch, and suppressTabSwitch", () => {
    const {mod, scheduledTimers} = loadStorePass3Helpers();

    // Jump-highlight timer >= 1600ms so 320ms-delayed 1.2s animation finishes cleanly
    mod.triggerJumpHighlight("KillAura", "Range", ["Range"]);
    assert.ok(scheduledTimers[0].ms >= 1600, `Expected jump-highlight timeout >= 1600ms, got ${scheduledTimers[0].ms}`);

    // shouldExpandGroupForJump expands ancestors only (not leaf, not sibling, not other module)
    const nestedTarget = {
        moduleName: "KillAura",
        settingName: "TurnSpeed",
        settingPath: ["Rotations", "Smoothing", "TurnSpeed"],
        nonce: 7,
    };
    assert.equal(mod.shouldExpandGroupForJump(nestedTarget, "clickgui.KillAura.Rotations"), true);
    assert.equal(mod.shouldExpandGroupForJump(nestedTarget, "clickgui.KillAura.Rotations.Smoothing"), true);
    assert.equal(mod.shouldExpandGroupForJump(nestedTarget, "clickgui.KillAura.Rotations.Smoothing.TurnSpeed"), false);
    assert.equal(mod.shouldExpandGroupForJump(nestedTarget, "clickgui.KillAura.Other"), false);
    assert.equal(mod.shouldExpandGroupForJump(nestedTarget, "clickgui.Speed.Rotations"), false);
    assert.equal(mod.shouldExpandGroupForJump(null, "clickgui.KillAura.Rotations"), false);

    // matchesSettingLabel normalizes whitespace/newlines, bullet dropdown labels, trailing colons, and rejects false prefixes
    assert.equal(mod.matchesSettingLabel("Target Mode\n        • Single", "TargetMode", "Target Mode"), true);
    assert.equal(mod.matchesSettingLabel("Activate:", "Activate", "Activate"), true);
    assert.equal(mod.matchesSettingLabel("  Turn   Speed  ", "TurnSpeed", "Turn Speed"), true);
    assert.equal(mod.matchesSettingLabel("Range", "Range", "Range"), true);
    assert.equal(mod.matchesSettingLabel("Range Check", "Range", "Range"), false);
    assert.equal(mod.matchesSettingLabel("", "Range", "Range"), false);

    // indexModuleSettingsBatch emits a single store update for an entire chunk
    let updates = 0;
    const unsub = mod.settingSearchIndex.subscribe(() => { updates++; });
    updates = 0;
    mod.indexModuleSettingsBatch([
        {
            moduleName: "Speed",
            category: "Movement",
            engine: "lb",
            configurable: {valueType: "CONFIGURABLE", name: "Speed", value: [{valueType: "FLOAT", name: "Timer", value: 1.0}]},
        },
        {
            moduleName: "Flight",
            category: "Movement",
            engine: "lb",
            configurable: {valueType: "CONFIGURABLE", name: "Flight", value: [{valueType: "FLOAT", name: "Horizontal", value: 1.5}]},
        },
    ]);
    assert.equal(updates, 1, "indexModuleSettingsBatch must trigger exactly one store update per chunk");
    assert.equal(mod.hasIndexedModuleSettings("Speed"), true);
    assert.equal(mod.hasIndexedModuleSettings("Flight"), true);
    unsub();

    // suppressTabSwitch temporarily suppresses tab switches
    assert.equal(mod.isTabSwitchSuppressed(), false);
    mod.suppressTabSwitch(250);
    assert.equal(mod.isTabSwitchSuppressed(), true);
});

test("Svelte 5 compiler compiles all 13 modified UI Pass 3A .svelte components cleanly (generate: 'client')", async () => {
    const svelteFiles = [
        "src/routes/clickgui/Search.svelte",
        "src/routes/clickgui/Module.svelte",
        "src/routes/clickgui/Panel.svelte",
        "src/routes/clickgui/tabs/Tabs.svelte",
        "src/routes/clickgui/setting/FloatSetting.svelte",
        "src/routes/clickgui/setting/IntSetting.svelte",
        "src/routes/clickgui/setting/FloatRangeSetting.svelte",
        "src/routes/clickgui/setting/IntRangeSetting.svelte",
        "src/routes/clickgui/setting/common/Switch.svelte",
        "src/routes/clickgui/setting/common/Dropdown.svelte",
        "src/routes/clickgui/setting/ConfigurableSetting.svelte",
        "src/routes/clickgui/setting/TogglableSetting.svelte",
        "src/routes/clickgui/setting/ChoiceSetting.svelte",
    ];

    const preprocessor = {
        style({content, attributes, filename}) {
            if (attributes.lang !== "scss") return;
            const compiled = sass.compileString(content, {
                loadPaths: [path.dirname(filename)],
            });
            return {code: compiled.css};
        },
    };

    for (const relPath of svelteFiles) {
        const fullPath = path.join(THEME_ROOT, relPath);
        const source = fs.readFileSync(fullPath, "utf8");
        const preprocessed = await preprocessSvelte(source, preprocessor, {filename: fullPath});
        const compiled = compileSvelte(preprocessed.code, {
            filename: fullPath,
            generate: "client",
        });
        assert.ok(compiled.js.code.length > 0, `${relPath} must compile to non-empty client JS`);
    }
});

test("Existing suite regression guard: preserves AntiCheat, Anubis, Pass 1, and Pass 2 contracts on all modified files", () => {
    const storeSrc = readThemeFile("src/routes/clickgui/clickgui_store.ts");
    assert.match(storeSrc, /export\s+const\s+antiCheatPanelOpen:\s*Writable<boolean>\s*=\s*writable\(false\)/);
    assert.match(storeSrc, /export\s+function\s+baseEngine\b[\s\S]*?\n\}/);
    assert.match(storeSrc, /export\s+function\s+matchesEngineFilter\b[\s\S]*?\n\}/);

    const searchSrc = readThemeFile("src/routes/clickgui/Search.svelte");
    assert.match(searchSrc, /if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*\{\s*hasFocus\s*=\s*false;\s*searchInputElement\?\.blur\(\);/);
    assert.match(searchSrc, /function\s+handleKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\b/);
    assert.match(searchSrc, /function\s+handleWindowKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\b/);
    assert.match(searchSrc, /@anubis\b/);
    assert.match(searchSrc, /@an\b/);
    assert.match(searchSrc, /engineFilter\s*=\s*"anubis"/);
    assert.match(searchSrc, /class="filter-tag anubis"/);
    assert.match(searchSrc, /@Anubis<\/button>/);
    assert.match(searchSrc, /&\.anubis\.active\s*\{[\s\S]*?--engine-anubis-color/);
    assert.ok(searchSrc.includes("--glass-border-color"));

    const panelSrc = readThemeFile("src/routes/clickgui/Panel.svelte");
    assert.ok(panelSrc.includes("--glass-border-color"));
    assert.match(panelSrc, /class="module-count"/);
    assert.match(panelSrc, /width:\s*16px;\s*height:\s*16px;/);
    assert.match(panelSrc, /text-overflow:\s*ellipsis/);
    assert.match(panelSrc, /z-index:\s*1/);

    const moduleSrc = readThemeFile("src/routes/clickgui/Module.svelte");
    assert.match(moduleSrc, /class="status-dot"/);
    assert.match(moduleSrc, /background-size:\s*contain/);
    assert.match(moduleSrc, /border-left:\s*solid\s+2px/);

    const tabsSrc = readThemeFile("src/routes/clickgui/tabs/Tabs.svelte");
    assert.ok(tabsSrc.includes("--glass-border-color"));
    assert.match(tabsSrc, /import\s*\{[^}]*\bantiCheatPanelOpen\b[^}]*\bshortcutsOpen\b[^}]*\}\s*from\s*["']\.\.\/clickgui_store["']/);
    assert.match(tabsSrc, /function\s+handleWindowKeyDown[\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*return;/);
    assert.match(tabsSrc, /listen\(["']keyboardKey["'][\s\S]*?if\s*\(\s*\$antiCheatPanelOpen\s*\|\|\s*\$shortcutsOpen\s*\)\s*return;/);
});
