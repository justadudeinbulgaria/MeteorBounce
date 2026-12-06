import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

function loadStoreFilterHelpers() {
    const src = readThemeFile("src/routes/clickgui/clickgui_store.ts");
    const baseMatch = src.match(/export\s+function\s+baseEngine\b[\s\S]*?\n\}/);
    const filterMatch = src.match(/export\s+function\s+matchesEngineFilter\b[\s\S]*?\n\}/);
    assert.ok(baseMatch, "clickgui_store.ts must export baseEngine()");
    assert.ok(filterMatch, "clickgui_store.ts must export matchesEngineFilter()");

    const snippet = `${baseMatch[0]}\n${filterMatch[0]}`
        .replace(/export\s+function\s+/g, "function ");
    const js = ts.transpileModule(snippet, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    const factory = new Function(`${js}\nreturn { baseEngine, matchesEngineFilter };`);
    return factory();
}

test("types.ts declares 'anubis' in ModuleEngineId and optional isAnubis on Module", () => {
    const src = readThemeFile("src/integration/types.ts");
    assert.match(
        src,
        /export\s+type\s+ModuleEngineId\s*=\s*"lb"\s*\|\s*"meteor"\s*\|\s*"wurst"\s*\|\s*"cev"\s*\|\s*"thunder"\s*\|\s*"anubis"\s*;/,
        "ModuleEngineId must include 'anubis'"
    );
    assert.match(
        src,
        /\bisAnubis\?:\s*boolean\s*;/,
        "Module interface must include optional isAnubis?: boolean"
    );
});

test("clickgui_store.ts maps baseEngine('anubis') === 'lb' and filters correctly", () => {
    const { baseEngine, matchesEngineFilter } = loadStoreFilterHelpers();

    assert.equal(baseEngine("anubis"), "lb");
    assert.equal(matchesEngineFilter("anubis", "all"), true);
    assert.equal(matchesEngineFilter("anubis", "anubis"), true);
    assert.equal(matchesEngineFilter("anubis", "lb"), true);
    assert.equal(matchesEngineFilter("anubis", "thunder"), false);
    assert.equal(matchesEngineFilter("anubis", "meteor"), false);
    assert.equal(matchesEngineFilter("anubis", "wurst"), false);
    assert.equal(matchesEngineFilter("anubis", "cev"), false);
    assert.equal(matchesEngineFilter("lb", "anubis"), false);
    assert.equal(matchesEngineFilter("thunder", "anubis"), false);
});

test("colors.scss defines --engine-anubis-color: #10b981 and contains zero #4677ff", () => {
    const src = readThemeFile("src/colors.scss");
    assert.match(
        src,
        /--engine-thunder-color:\s*#facc15;\s*\n\s*--engine-anubis-color:\s*#10b981;/,
        "colors.scss must define --engine-anubis-color: #10b981 directly below --engine-thunder-color"
    );
    assert.doesNotMatch(src, /#4677ff/i, "colors.scss must not contain LiquidBounce #4677ff blue");
});

test("ClickGUI badge, toolbar, counts, search, help, and Interconnect UI wire 'anubis' cleanly", () => {
    const engineBadge = readThemeFile("src/routes/clickgui/EngineBadge.svelte");
    assert.match(engineBadge, /anubis:\s*"Anubis 0\.9\.9 port by 4ldenz"/);
    assert.match(engineBadge, /engine === "anubis"/);
    assert.match(engineBadge, /ANUBIS/);
    assert.match(engineBadge, /&\.anubis\s*\{[\s\S]*?--badge-color:\s*var\(--engine-anubis-color\);/);
    assert.doesNotMatch(engineBadge, /backdrop-filter/i);

    const toolbar = readThemeFile("src/routes/clickgui/PanelToolbar.svelte");
    assert.match(toolbar, /\{\s*id:\s*"anubis",\s*label:\s*"Anubis"\s*\}/);
    assert.match(toolbar, /&\.anubis\s*\{[\s\S]*?--engine-color:\s*var\(--engine-anubis-color\);/);
    assert.equal(
        (toolbar.match(/backdrop-filter/gi) ?? []).length,
        2,
        "PanelToolbar.svelte must not introduce any new backdrop-filter"
    );

    const clickGui = readThemeFile("src/routes/clickgui/ClickGui.svelte");
    assert.match(
        clickGui,
        /filters:\s*EngineFilter\[\]\s*=\s*\[\s*"all",\s*"lb",\s*"meteor",\s*"wurst",\s*"cev",\s*"thunder",\s*"anubis"\s*\]/
    );
    assert.doesNotMatch(clickGui, /backdrop-filter/i);

    const search = readThemeFile("src/routes/clickgui/Search.svelte");
    assert.match(search, /@anubis\b/);
    assert.match(search, /@an\b/);
    assert.match(search, /engineFilter\s*=\s*"anubis"/);
    assert.match(search, /class="filter-tag anubis"/);
    assert.match(search, /@Anubis<\/button>/);
    assert.match(search, /&\.anubis\.active\s*\{[\s\S]*?--engine-anubis-color/);
    assert.equal(
        (search.match(/backdrop-filter/gi) ?? []).length,
        2,
        "Search.svelte must not introduce any new backdrop-filter"
    );

    const shortcutHelp = readThemeFile("src/routes/clickgui/ShortcutHelp.svelte");
    assert.match(shortcutHelp, /@lb @meteor @wurst @cev @thunder @anubis/);
    assert.doesNotMatch(shortcutHelp, /backdrop-filter/i);

    const interconnectHub = readThemeFile("src/routes/clickgui/InterconnectHub.svelte");
    assert.match(interconnectHub, /\$moduleEngines\.get\(member\.name\)\s*===\s*"anubis"/);
    assert.match(interconnectHub, />ANUBIS<\/span>/);
    assert.match(interconnectHub, /--engine-anubis-color/);
    assert.doesNotMatch(interconnectHub, /backdrop-filter/i);

    const interconnectTab = readThemeFile("src/routes/clickgui/tabs/InterconnectTab.svelte");
    assert.match(interconnectTab, /\$moduleEngines\.get\(member\.name\)\s*===\s*"anubis"/);
    assert.match(interconnectTab, />ANUBIS<\/span>/);
    assert.match(interconnectTab, /--engine-anubis-color/);
    assert.doesNotMatch(interconnectTab, /backdrop-filter/i);
});

test("Title.svelte Credits modal includes Anubis 0.9.9 by 4ldenz after ThunderHack-Recode with CREDIT_ANUBIS", () => {
    const title = readThemeFile("src/routes/menu/title/Title.svelte");
    const thunderIdx = title.indexOf('target: "CREDIT_THUNDERHACK"');
    const anubisIdx = title.indexOf('target: "CREDIT_ANUBIS"');
    assert.ok(thunderIdx !== -1, "Title.svelte must contain CREDIT_THUNDERHACK");
    assert.ok(anubisIdx > thunderIdx, "Title.svelte must place CREDIT_ANUBIS directly after CREDIT_THUNDERHACK");
    assert.match(title, /name:\s*"Anubis"/);
    assert.match(title, /by:\s*"4ldenz"/);
    assert.match(title, /note:\s*"Ported PvP utilities, procedural Egyptian visuals, AntiVanish & chunk finders"/);
});
