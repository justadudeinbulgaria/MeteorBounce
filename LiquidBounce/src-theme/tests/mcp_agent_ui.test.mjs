import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

function readThemeFile(relPath) {
    return fs.readFileSync(path.join(THEME_ROOT, relPath), "utf8");
}

test("types.ts, events.ts, and rest.ts expose MCP status types, mcpStateChange WS event, and /client/mcp/* REST bindings", () => {
    const typesSrc = readThemeFile("src/integration/types.ts");
    for (const symbol of ["McpStatusSnapshot", "McpAuditEntry", "McpConfigUpdate"]) {
        assert.match(
            typesSrc,
            new RegExp(`export\\s+(?:interface|type)\\s+${symbol}\\b`),
            `types.ts must export ${symbol}`
        );
    }
    for (const field of [
        "enabledByLaunchFlag",
        "fullAgenticLaunch",
        "tier",
        "paused",
        "sessionUnlockAll",
        "scopes",
        "defaultDenylist",
        "allowedDenylistModules",
        "extraBlockedModules",
        "mcpUrl",
        "mcpConfigPath",
        "bridgeScriptPath",
        "activeBuildJob",
        "recentCalls",
        "clientSnippet",
        "timestampMs",
        "durationMs",
    ]) {
        assert.ok(typesSrc.includes(field), `types.ts must include MCP contract field '${field}'`);
    }

    const eventsSrc = readThemeFile("src/integration/events.ts");
    assert.match(eventsSrc, /mcpStateChange:\s*McpStateChangeEvent;/);
    assert.match(eventsSrc, /export\s+interface\s+McpStateChangeEvent\b/);
    assert.match(eventsSrc, /status:\s*McpStatusSnapshot;/);

    const restSrc = readThemeFile("src/integration/rest.ts");
    for (const fn of [
        "getMcpStatus",
        "updateMcpConfig",
        "unlockAllMcpSession",
        "killMcpAgent",
        "resumeMcpAgent",
    ]) {
        assert.match(
            restSrc,
            new RegExp(`export\\s+async\\s+function\\s+${fn}\\(`),
            `rest.ts must export ${fn}()`
        );
    }
    for (const route of [
        "/client/mcp/status",
        "/client/mcp/config",
        "/client/mcp/unlock-all",
        "/client/mcp/kill",
        "/client/mcp/resume",
    ]) {
        assert.ok(restSrc.includes(route), `rest.ts must call ${route}`);
    }
});

test("McpControlCard.svelte implements disabled launch flags, 4 tiers, 7 scopes, denylist editor, red session unlock, and Cosmic Console constraints", () => {
    const src = readThemeFile("src/routes/clickgui/tabs/McpControlCard.svelte");

    // Disabled safe callout & exact launch flags
    assert.match(src, /DISABLED \(SAFE\)/);
    assert.ok(src.includes("-Dmeteorbounce.mcp=survival"));
    assert.ok(src.includes("./launch_test.sh --mcp survival"));
    assert.ok(src.includes("./launch_agentic.sh"));

    // Live status labels & emergency controls
    for (const token of ["OBSERVE", "SURVIVAL", "ASSISTED", "FULL AGENTIC", "PAUSED", "NO DENYLIST"]) {
        assert.ok(src.includes(token), `McpControlCard.svelte must include status token '${token}'`);
    }
    assert.match(src, /Emergency Stop/);
    assert.match(src, /Resume/);
    assert.match(src, /killMcpAgent/);
    assert.match(src, /resumeMcpAgent/);

    // 4 tiers
    for (const tierLabel of ["Observe", "Survival", "Assisted", "Full Agentic"]) {
        assert.ok(src.includes(tierLabel), `McpControlCard.svelte must expose tier '${tierLabel}'`);
    }

    // 7 scopes
    for (const scopeKey of [
        "OBSERVE",
        "INVENTORY",
        "WORLD_BUILD",
        "COMBAT_ENTITY",
        "NAVIGATION",
        "MODULES",
        "COMMANDS",
    ]) {
        assert.ok(src.includes(scopeKey), `McpControlCard.svelte must map scope key '${scopeKey}'`);
    }
    for (const scopeLabel of [
        "Observe",
        "Inventory",
        "World & Build",
        "Combat & Entity",
        "Navigation",
        "Modules",
        "Commands",
    ]) {
        assert.ok(src.includes(scopeLabel), `McpControlCard.svelte must label scope '${scopeLabel}'`);
    }

    // Protected Modules & Denylist editor
    assert.match(src, /Protected Modules &amp; Denylist|Protected Modules & Denylist/);
    assert.match(src, /defaultDenylist/);
    assert.match(src, /allowedDenylistModules/);
    assert.match(src, /extraBlockedModules/);
    assert.match(src, /updateMcpConfig/);

    // Denylist notice & session unlock callout
    assert.ok(
        src.includes("All denylist & custom blocks bypassed this session (password redaction stays active)") ||
        src.includes("All denylist &amp; custom blocks bypassed this session (password redaction stays active)"),
        "McpControlCard.svelte must clarify sessionUnlockAll bypasses all denylist & custom blocks"
    );
    assert.ok(
        src.includes("Default denylist bypassed while Commands is on (custom blocks & password redaction stay active)") ||
        src.includes("Default denylist bypassed while Commands is on (custom blocks &amp; password redaction stay active)"),
        "McpControlCard.svelte must clarify COMMANDS only bypasses default denylist"
    );
    assert.match(src, /if \(busy \|\| destroyed\) return;/);
    assert.match(src, /if \(destroyed\) return;/);
    assert.match(src, /if \(!destroyed\) \{\s*busy = false;\s*\}/);

    // Red session unlock callout & restore
    assert.match(src, /Enable All \(No Denylist\) — This Session/);
    assert.ok(
        src.includes("Unlocks all 734 modules & commands until restart. Password reads stay redacted.") ||
        src.includes("Unlocks all 734 modules &amp; commands until restart. Password reads stay redacted."),
        "McpControlCard.svelte must display exact session unlock warning text"
    );
    assert.match(src, /unlockAllMcpSession/);
    assert.match(src, /Restore Safe Defaults/);

    // Copy snippet, recent calls feed, live WS updates
    assert.match(src, /Copy Config/);
    assert.match(src, /clientSnippet/);
    assert.match(src, /recentCalls/);
    assert.match(src, /listen\(["']mcpStateChange["']/);

    // Cosmic Console layout & visual hygiene
    assert.match(src, /align-items:\s*flex-start/);
    assert.ok(!/backdrop-filter\s*:/.test(src), "McpControlCard.svelte must not use backdrop-filter");
    assert.ok(!/#4677ff/i.test(src), "McpControlCard.svelte must not contain #4677ff");
});

test("GlobalSettings.svelte embeds McpControlCard cleanly without backdrop-filter or #4677ff", () => {
    const src = readThemeFile("src/routes/clickgui/tabs/GlobalSettings.svelte");
    assert.match(src, /import\s+McpControlCard\s+from\s+["']\.\/McpControlCard\.svelte["']/);
    assert.match(src, /<McpControlCard\b/);
    assert.ok(!/backdrop-filter\s*:/.test(src), "GlobalSettings.svelte must not use backdrop-filter");
    assert.ok(!/#4677ff/i.test(src), "GlobalSettings.svelte must not contain #4677ff");
});

test("Title.svelte conditionally renders MCP status pill on enabledByLaunchFlag and opens scrollable Escape-closable modal", () => {
    const src = readThemeFile("src/routes/menu/title/Title.svelte");
    assert.match(src, /import\s+McpControlCard\s+from\s+["']\.\.\/\.\.\/clickgui\/tabs\/McpControlCard\.svelte["']/);
    assert.match(src, /getMcpStatus/);
    assert.match(src, /listen\(["']mcpStateChange["']/);
    assert.match(src, /mcpStatus\?\.enabledByLaunchFlag/);
    assert.match(src, /MCP ACTIVE/);
    assert.match(src, /MCP FULL AGENTIC/);
    assert.match(src, /MCP PAUSED/);
    assert.match(src, /<McpControlCard\b/);
    assert.match(src, /class="mcp-modal-backdrop"[^>]*use:portal/);
    assert.match(src, /max-height:\s*86vh/);
    assert.match(src, /flex-direction:\s*column/);
    assert.match(src, /overflow:\s*hidden/);
    assert.match(src, /event\.key\s*===\s*["']Escape["']/);
    assert.ok(!/\.credits-panel,\s*\.mcp-modal-panel/.test(src), ".mcp-modal-panel must not share .credits-panel zoom rules");
    assert.match(src, /max-height:\s*540px[\s\S]*?\.mcp-modal-panel[\s\S]*?zoom:\s*0\.88/);
    assert.equal(
        (src.match(/backdrop-filter\s*:/gi) ?? []).length,
        2,
        "Title.svelte must not add any new backdrop-filter beyond existing credits-backdrop"
    );
    assert.ok(!/#4677ff/i.test(src), "Title.svelte must not contain #4677ff");
});

test("Hud.svelte mounts McpStatusBadge outside DraggableComponent when !inEditor and badge enforces launch-flag & Cosmic Console rules", () => {
    const hudSrc = readThemeFile("src/routes/hud/Hud.svelte");
    assert.match(hudSrc, /import\s+McpStatusBadge\s+from\s+["']\.\/elements\/McpStatusBadge\.svelte["']/);
    assert.match(hudSrc, /\{#if\s+!inEditor\s*\}[\s\S]*?<McpStatusBadge\b/);
    assert.ok(
        hudSrc.indexOf("<McpStatusBadge") > hudSrc.indexOf("</DraggableComponent>"),
        "McpStatusBadge must be mounted outside the DraggableComponent loop"
    );
    assert.ok(!/backdrop-filter\s*:/.test(hudSrc), "Hud.svelte must not use backdrop-filter");
    assert.ok(!/#4677ff/i.test(hudSrc), "Hud.svelte must not contain #4677ff");

    const badgeSrc = readThemeFile("src/routes/hud/elements/McpStatusBadge.svelte");
    assert.match(badgeSrc, /getMcpStatus/);
    assert.match(badgeSrc, /listen\(["']mcpStateChange["']/);
    assert.match(badgeSrc, /enabledByLaunchFlag/);
    assert.match(badgeSrc, /MCP PAUSED/);
    assert.match(badgeSrc, /MCP FULL AGENTIC/);
    assert.match(badgeSrc, /activeBuildJob/);
    assert.match(badgeSrc, /recentCalls/);
    assert.ok(!/backdrop-filter\s*:/.test(badgeSrc), "McpStatusBadge.svelte must not use backdrop-filter");
    assert.ok(!/#4677ff/i.test(badgeSrc), "McpStatusBadge.svelte must not contain #4677ff");
});

test("ws.ts dispatches socketReady to both alwaysListeners and component listeners on ws.onopen while preserving onDestroy cleanup", () => {
    const wsSrc = readThemeFile("src/integration/ws.ts");
    assert.match(wsSrc, /onDestroy\(onDestroyHook\)/);

    const stripped = wsSrc
        .replace(/^import\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
        .replace(/\bexport\s+/g, "");
    const js = ts.transpileModule(stripped, {
        compilerOptions: {
            target: ts.ScriptTarget.ES2022,
            module: ts.ModuleKind.ESNext,
        },
    }).outputText;

    const sockets = [];
    const destroyHooks = [];
    class FakeWebSocket {
        static OPEN = 1;
        readyState = 1;
        onopen = null;
        onclose = null;
        onerror = null;
        onmessage = null;
        sent = [];
        constructor(url) {
            this.url = url;
            sockets.push(this);
        }
        send(payload) {
            this.sent.push(payload);
        }
    }

    const errors = [];
    const fakeConsole = {
        log() {},
        error(...args) {
            errors.push(args);
        },
    };
    const factory = new Function(
        "WS_BASE",
        "WebSocket",
        "onDestroy",
        "setInterval",
        "console",
        `${js}\nreturn { listen, listenAlways, socketOpen };`
    );
    const mod = factory(
        "ws://127.0.0.1:0",
        FakeWebSocket,
        (fn) => destroyHooks.push(fn),
        () => 0,
        fakeConsole
    );

    assert.equal(sockets.length, 1);

    let alwaysCalls = 0;
    let componentCalls = 0;
    let afterErrorCalls = 0;

    mod.listenAlways("socketReady", () => {
        alwaysCalls++;
    });
    mod.listen("socketReady", () => {
        throw new Error("boom");
    });
    mod.listen("socketReady", () => {
        componentCalls++;
    });
    mod.listen("socketReady", () => {
        afterErrorCalls++;
    });

    assert.equal(destroyHooks.length, 3, "listen() must register onDestroy cleanup for each component listener");

    // Simulate initial open / reconnect
    sockets[0].onopen();
    assert.equal(alwaysCalls, 1, "listenAlways('socketReady') must fire on ws.onopen");
    assert.equal(componentCalls, 1, "listen('socketReady') must fire on ws.onopen");
    assert.equal(afterErrorCalls, 1, "failing listener must not prevent subsequent socketReady listeners");
    assert.equal(errors.length, 1, "failing socketReady listener must be caught and logged");

    // Destroy component listeners and verify cleanup prevents firing on subsequent open
    for (const cleanup of destroyHooks) {
        cleanup();
    }
    sockets[0].onopen();
    assert.equal(alwaysCalls, 2, "listenAlways('socketReady') must still fire after component destroy");
    assert.equal(componentCalls, 1, "destroyed component listen('socketReady') must not fire again");
});
