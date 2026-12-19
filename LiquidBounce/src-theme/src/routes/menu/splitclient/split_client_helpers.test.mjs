import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import ts from "typescript";
import * as sass from "sass";
import {compile as compileSvelte, preprocess as preprocessSvelte} from "svelte/compiler";

const SPLIT_DIR = import.meta.dirname;
const THEME_ROOT = path.resolve(SPLIT_DIR, "../../../..");
const REPO_ROOT = path.resolve(THEME_ROOT, "..");

function readRepoFile(relPath) {
    return fs.readFileSync(path.join(REPO_ROOT, relPath), "utf8");
}

function loadHelpersModule(restBase = "http://127.0.0.1:15000") {
    const src = fs.readFileSync(path.join(SPLIT_DIR, "split_client_helpers.ts"), "utf8");
    const stripped = src
        .replace(/^import\s+type\s+[\s\S]*?from\s+["'][^"']+["'];?\r?\n/gm, "")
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
            SPLIT_LAYOUT_OPTIONS,
            SPLIT_MEMORY_OPTIONS,
            SPLIT_UNBOUND_KEY,
            OFFLINE_USERNAME_REGEX,
            domCodeToMcTranslationKey,
            formatFocusSwapKeyLabel,
            formatFocusSwapButtonLabel,
            shouldSyncSetupFromStatus,
            normalizeUuid,
            isSessionOfficial,
            isSavedAccountOfficial,
            filterEligibleAltAccounts,
            validateOfflineUsername,
            isFailClosedAuthProxyIncompatible,
            evaluateSplitOpSecAdvisory,
            formatSplitProxyLabel,
            formatSplitStateBadge,
            formatCompanionModeBadge,
            formatPeerLocation,
            formatPeerDimension,
            formatPeerVitals,
            formatPeerDistance,
            buildQuickSplitCommand,
            formatPairingExpiry,
            buildSplitApiUrl,
            getSplitStatus,
            launchSplitClient,
            updateSplitLayout,
            swapSplitFocus,
            joinCurrentWorldOnSplit,
            vaultLoginOnSplit,
            sendSplitCommand,
            createSplitPairCode,
            redeemSplitPairCode,
            closeSplitClient,
        };`,
    );
    return factory(restBase);
}

test("Split Client screen is registered in metadata.json, CustomScreenType.kt, and App.svelte", () => {
    const metadata = JSON.parse(readRepoFile("src-theme/public/metadata.json"));
    assert.ok(
        Array.isArray(metadata.screens) && metadata.screens.includes("splitclient"),
        'src-theme/public/metadata.json "screens" must include "splitclient"',
    );

    const screenTypeKt = readRepoFile(
        "src/main/kotlin/net/ccbluex/liquidbounce/integration/screen/CustomScreenType.kt",
    );
    assert.match(
        screenTypeKt,
        /SPLIT_CLIENT\("splitclient"\)/,
        'CustomScreenType.kt must define SPLIT_CLIENT("splitclient")',
    );

    const appSvelte = readRepoFile("src-theme/src/App.svelte");
    assert.match(appSvelte, /import\s+SplitClient\s+from\s+["']\.\/routes\/menu\/splitclient\/SplitClient\.svelte["']/);
    assert.match(appSvelte, /["']\/splitclient["']\s*:\s*SplitClient/);
});

test("filterEligibleAltAccounts excludes P1 active account by username or UUID and validateOfflineUsername enforces 3-16 chars", () => {
    const mod = loadHelpersModule();
    const p1Session = {
        username: "MainHero",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "550e8400-e29b-41d4-a716-446655440000",
    };

    const accounts = [
        {
            id: 0,
            username: "mainhero",
            uuid: "00000000-0000-0000-0000-000000000001",
            avatar: "",
            favorite: true,
            type: "Microsoft",
        },
        {
            id: 1,
            username: "RenamedMain",
            uuid: "550E8400E29B41D4A716446655440000",
            avatar: "",
            favorite: false,
            type: "Microsoft",
        },
        {
            id: 2,
            username: "AltCompanion",
            uuid: "6ba7b810-9dad-11d1-80b4-00c04fd430c8",
            avatar: "",
            favorite: true,
            type: "Microsoft",
        },
        {
            id: 3,
            username: "WorkerCracked",
            uuid: "11111111-1111-1111-1111-111111111111",
            avatar: "",
            favorite: false,
            type: "Cracked",
        },
    ];

    const eligible = mod.filterEligibleAltAccounts(accounts, p1Session);
    assert.deepEqual(
        eligible.map((a) => a.username),
        ["AltCompanion", "WorkerCracked"],
    );

    assert.equal(mod.validateOfflineUsername("Alt_01", p1Session).valid, true);
    assert.equal(mod.validateOfflineUsername("  Alt_01  ", p1Session).trimmed, "Alt_01");
    assert.equal(mod.validateOfflineUsername("ab", p1Session).valid, false);
    assert.equal(mod.validateOfflineUsername("TooLongUsername17", p1Session).valid, false);
    assert.equal(mod.validateOfflineUsername("Bad Name!", p1Session).valid, false);
    assert.equal(mod.validateOfflineUsername("mainhero", p1Session).valid, false);
});

test("shouldSyncSetupFromStatus syncs on initial load and active/non-IDLE states without clobbering IDLE edits on reconnect", () => {
    const mod = loadHelpersModule();

    // Initial mount / first refresh always syncs regardless of state
    assert.equal(mod.shouldSyncSetupFromStatus("IDLE", false), true);
    assert.equal(mod.shouldSyncSetupFromStatus("SPAWNING", false), true);
    assert.equal(mod.shouldSyncSetupFromStatus("HANDSHAKING", false), true);
    assert.equal(mod.shouldSyncSetupFromStatus("LINKED", false), true);

    // Subsequent refreshes / socketReady reconnects preserve unsaved IDLE edits
    assert.equal(mod.shouldSyncSetupFromStatus("IDLE", true), false);

    // Active / non-IDLE sessions always sync coordinator layout & heap state
    assert.equal(mod.shouldSyncSetupFromStatus("SPAWNING", true), true);
    assert.equal(mod.shouldSyncSetupFromStatus("HANDSHAKING", true), true);
    assert.equal(mod.shouldSyncSetupFromStatus("LINKED", true), true);
    assert.equal(mod.shouldSyncSetupFromStatus("DISCONNECTED", true), true);
    assert.equal(mod.shouldSyncSetupFromStatus("ERROR", true), true);
});

test("evaluateSplitOpSecAdvisory flags amber IP-correlation and fail-closed SOCKS4/auth-SOCKS5 incompatibility", () => {
    const mod = loadHelpersModule();
    const officialP1 = {
        username: "MainHero",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "550e8400-e29b-41d4-a716-446655440000",
    };
    const crackedP1 = {
        username: "OfflineMain",
        type: "legacy",
        service: "Cracked",
        avatar: "",
        online: false,
        uuid: "11111111-1111-1111-1111-111111111111",
    };
    const officialP2 = {
        id: 1,
        username: "AltHero",
        uuid: "6ba7b810-9dad-11d1-80b4-00c04fd430c8",
        avatar: "",
        favorite: false,
        type: "Microsoft",
    };
    const crackedP2 = {
        id: 2,
        username: "AltCracked",
        uuid: "22222222-2222-2222-2222-222222222222",
        avatar: "",
        favorite: false,
        type: "Cracked",
    };

    // Official P1 + Official P2 + Direct (proxy == null) => amber IP-correlation advisory
    const directOfficial = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: null,
    });
    assert.equal(directOfficial.showIpCorrelationAdvisory, true);
    assert.equal(directOfficial.showFailClosedWarning, false);
    assert.equal(directOfficial.severity, "amber");

    // Official P1 + Official P2 + Proxy without forwardAuthentication => amber IP-correlation advisory
    const unforwardedProxy = {
        id: 1,
        host: "10.0.0.2",
        port: 1080,
        type: "HTTP",
        forwardAuthentication: false,
        favorite: false,
    };
    const proxyNoForward = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: unforwardedProxy,
    });
    assert.equal(proxyNoForward.showIpCorrelationAdvisory, true);
    assert.equal(proxyNoForward.showFailClosedWarning, false);
    assert.equal(proxyNoForward.severity, "amber");

    // Official P1 + Official P2 + HTTP proxy with forwardAuthentication => clean
    const httpForwardProxy = {
        id: 2,
        host: "10.0.0.3",
        port: 8080,
        type: "HTTP",
        forwardAuthentication: true,
        hasCredentials: true,
        favorite: false,
    };
    const cleanHttpForward = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: httpForwardProxy,
    });
    assert.equal(cleanHttpForward.showIpCorrelationAdvisory, false);
    assert.equal(cleanHttpForward.showFailClosedWarning, false);
    assert.equal(cleanHttpForward.severity, "none");

    // Official P1 + Cracked P2 + Direct => no IP-correlation advisory
    const officialPlusCracked = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "CRACKED",
        selectedSavedAccount: crackedP2,
        selectedProxy: null,
    });
    assert.equal(officialPlusCracked.showIpCorrelationAdvisory, false);
    assert.equal(officialPlusCracked.severity, "none");

    // Cracked P1 + Official P2 + Direct => no dual-official IP-correlation advisory
    const crackedPlusOfficial = mod.evaluateSplitOpSecAdvisory({
        primarySession: crackedP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: null,
    });
    assert.equal(crackedPlusOfficial.showIpCorrelationAdvisory, false);

    // SOCKS4 with forwardAuthentication => fail-closed warning
    const socks4Forward = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: {
            id: 3,
            host: "10.0.0.4",
            port: 1080,
            type: "SOCKS4",
            forwardAuthentication: true,
            favorite: false,
        },
    });
    assert.equal(socks4Forward.showFailClosedWarning, true);
    assert.equal(socks4Forward.severity, "error");
    assert.match(socks4Forward.failClosedMessage ?? "", /fail-closed/i);

    // Authenticated SOCKS5 with forwardAuthentication => fail-closed warning
    const authSocks5Forward = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: {
            id: 4,
            host: "10.0.0.5",
            port: 1080,
            type: "SOCKS5",
            hasCredentials: true,
            forwardAuthentication: true,
            favorite: false,
        },
    });
    assert.equal(authSocks5Forward.showFailClosedWarning, true);
    assert.equal(authSocks5Forward.severity, "error");

    // Unauthenticated SOCKS5 with forwardAuthentication => supported
    const unauthSocks5Forward = mod.evaluateSplitOpSecAdvisory({
        primarySession: officialP1,
        accountMode: "SAVED_ALT",
        selectedSavedAccount: officialP2,
        selectedProxy: {
            id: 5,
            host: "10.0.0.6",
            port: 1080,
            type: "SOCKS5",
            hasCredentials: false,
            forwardAuthentication: true,
            favorite: false,
        },
    });
    assert.equal(unauthSocks5Forward.showFailClosedWarning, false);
    assert.equal(unauthSocks5Forward.showIpCorrelationAdvisory, false);
    assert.equal(unauthSocks5Forward.severity, "none");
});

test("Distance, vitals, proxy, command, and companion badge formatters handle offline/menu/in-world/OpSec-locked states", () => {
    const mod = loadHelpersModule();

    // Offline / null peer
    assert.deepEqual(mod.formatCompanionModeBadge(null), { label: "OFFLINE", tone: "neutral" });
    assert.equal(mod.formatPeerLocation(null), "Offline");
    assert.equal(mod.formatPeerDistance({ position: { x: 0, y: 64, z: 0 } }, null), "--");
    assert.deepEqual(mod.formatPeerVitals(null), {
        healthText: "--",
        hungerText: "--",
        coordsText: "In Menus",
        inWorld: false,
    });

    // In Menus peer
    const menuPeer = {
        pid: 4242,
        username: "AltCompanion",
        onlineAccount: true,
        connectedServer: null,
        isLanWorld: false,
        dimension: null,
        x: null,
        y: null,
        z: null,
        health: null,
        maxHealth: null,
        absorption: null,
        hunger: null,
        companionMode: "IDLE",
        activeTaskLabel: null,
        proxySummary: null,
        protocolSummary: "1.21.4",
        opSecLocked: false,
        windowFocused: false,
        updatedAtMs: 1700000000000,
    };
    assert.equal(mod.formatPeerLocation(menuPeer), "In Menus");
    assert.equal(mod.formatPeerDimension(menuPeer.dimension), "Menu");
    assert.equal(mod.formatPeerDistance({ position: { x: 10, y: 64, z: 10 } }, menuPeer), "In Menus");
    assert.deepEqual(mod.formatCompanionModeBadge(menuPeer), { label: "IDLE", tone: "neutral" });

    // In-World peer
    const worldPeer = {
        ...menuPeer,
        connectedServer: "play.example.net:25565",
        dimension: "minecraft:overworld",
        x: 13,
        y: 68,
        z: 10,
        health: 18.5,
        maxHealth: 20,
        absorption: 4,
        hunger: 19,
        companionMode: "FOLLOW_MAIN",
        activeTaskLabel: "Follow Main (3m)",
        proxySummary: "SOCKS5 · US",
    };
    assert.equal(mod.formatPeerLocation(worldPeer), "play.example.net:25565");
    assert.equal(mod.formatPeerDimension(worldPeer.dimension), "Overworld");
    assert.equal(
        mod.formatPeerDistance({ position: { x: 10, y: 64, z: 10 } }, worldPeer, "minecraft:overworld"),
        "5m",
    );
    assert.equal(
        mod.formatPeerDistance({ position: { x: 10, y: 64, z: 10 } }, worldPeer, "minecraft:the_nether"),
        "Other Dim",
    );
    assert.deepEqual(mod.formatPeerVitals(worldPeer), {
        healthText: "18.5/20 (+4)",
        hungerText: "19/20",
        coordsText: "13, 68, 10",
        inWorld: true,
    });
    assert.deepEqual(mod.formatCompanionModeBadge(worldPeer), { label: "FOLLOWING", tone: "emerald" });

    // OpSec-locked peer
    const lockedPeer = {
        ...worldPeer,
        opSecLocked: true,
        companionMode: "HOLD_POSITION",
    };
    assert.deepEqual(mod.formatCompanionModeBadge(lockedPeer), { label: "OPSEC LOCKED", tone: "amber" });
    assert.deepEqual(
        mod.formatSplitStateBadge({
            role: "PRIMARY",
            state: "LINKED",
            slotId: "alt-1",
            layout: "SIDE_BY_SIDE_50_50",
            swapSides: false,
            borderless: false,
            focusFollowsAudio: true,
            focusSwapKey: "key.keyboard.right.alt",
            secondaryHeapMb: 3072,
            recentLogs: [],
            peer: lockedPeer,
        }),
        { label: "OPSEC LOCK", tone: "amber" },
    );

    // Proxy label redacts credentials
    const proxyLabel = mod.formatSplitProxyLabel({
        id: 9,
        host: "secretuser:secretpass@198.51.100.7",
        port: 1080,
        type: "SOCKS5",
        forwardAuthentication: true,
        username: "secretuser",
        credentials: { username: "secretuser", password: "secretpass" },
        ipInfo: { country: "DE" },
        favorite: true,
    });
    assert.ok(!proxyLabel.includes("secretuser"));
    assert.ok(!proxyLabel.includes("secretpass"));
    assert.ok(proxyLabel.includes("SOCKS5"));
    assert.ok(proxyLabel.includes("198.51.100.7:1080"));
    assert.ok(proxyLabel.includes("DE"));

    // Quick command parser
    assert.deepEqual(mod.buildQuickSplitCommand(".b goto 100 64 -200"), {
        type: "BARITONE_CMD",
        textArg: "goto 100 64 -200",
    });
    assert.deepEqual(mod.buildQuickSplitCommand(".goal mine diamond"), {
        type: "GOAL_CMD",
        textArg: "mine diamond",
    });
    assert.deepEqual(mod.buildQuickSplitCommand(".toggle KillAura"), {
        type: "TOGGLE_MODULE",
        textArg: "KillAura",
    });
    assert.deepEqual(mod.buildQuickSplitCommand("hello alt"), {
        type: "SEND_CHAT",
        textArg: "hello alt",
    });
    assert.equal(mod.buildQuickSplitCommand("   "), null);

    // Focus-swap key translation, pretty label, and role-aware button text
    assert.equal(mod.domCodeToMcTranslationKey("AltRight"), "key.keyboard.right.alt");
    assert.equal(mod.domCodeToMcTranslationKey("ControlLeft"), "key.keyboard.left.control");
    assert.equal(mod.domCodeToMcTranslationKey("F8"), "key.keyboard.f8");
    assert.equal(mod.domCodeToMcTranslationKey("KeyV"), "key.keyboard.v");
    assert.equal(mod.domCodeToMcTranslationKey("Digit4"), "key.keyboard.4");
    assert.equal(mod.domCodeToMcTranslationKey("Numpad7"), "key.keyboard.keypad.7");
    assert.equal(mod.domCodeToMcTranslationKey("Backquote"), "key.keyboard.grave.accent");
    assert.equal(mod.domCodeToMcTranslationKey("Escape"), null);
    assert.equal(mod.domCodeToMcTranslationKey("Backspace"), null);

    assert.equal(mod.formatFocusSwapKeyLabel("key.keyboard.right.alt"), "Right Alt");
    assert.equal(mod.formatFocusSwapKeyLabel("key.keyboard.f8"), "F8");
    assert.equal(mod.formatFocusSwapKeyLabel("key.keyboard.unknown"), "Unbound");
    assert.equal(mod.formatFocusSwapKeyLabel(""), "Unbound");
    assert.equal(mod.formatFocusSwapKeyLabel("key.keyboard.keypad.0"), "Keypad 0");

    assert.equal(mod.formatFocusSwapButtonLabel("SECONDARY"), "Focus Main");
    assert.equal(mod.formatFocusSwapButtonLabel("PRIMARY"), "Focus Alt");
    assert.equal(mod.formatFocusSwapButtonLabel("STANDALONE"), "Focus Alt");
});

test("REST helpers call exact /api/v1/client/split/* endpoints and surface HTTP errors", async () => {
    const mod = loadHelpersModule("http://127.0.0.1:15000");
    const calls = [];
    const fakeSnapshot = {
        role: "PRIMARY",
        state: "LINKED",
        slotId: "alt-1",
        layout: "SIDE_BY_SIDE_50_50",
        swapSides: false,
        borderless: false,
        focusFollowsAudio: true,
        focusSwapKey: "key.keyboard.right.alt",
        secondaryHeapMb: 3072,
        recentLogs: [],
        peer: null,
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

    await mod.getSplitStatus("http://127.0.0.1:15000", fakeFetch);
    await mod.launchSplitClient({ accountMode: "CRACKED", offlineUsername: "AltOne" }, "http://127.0.0.1:15000", fakeFetch);
    await mod.updateSplitLayout(
        { layout: "MAIN_70_ALT_30", swapSides: true, borderless: false, focusFollowsAudio: true },
        "http://127.0.0.1:15000",
        fakeFetch,
    );
    await mod.swapSplitFocus("http://127.0.0.1:15000", fakeFetch);
    await mod.joinCurrentWorldOnSplit(true, "http://127.0.0.1:15000", fakeFetch);
    await mod.vaultLoginOnSplit("http://127.0.0.1:15000", fakeFetch);
    await mod.sendSplitCommand({ type: "FOLLOW_MAIN", followRadius: 3 }, "http://127.0.0.1:15000", fakeFetch);
    await mod.createSplitPairCode("http://127.0.0.1:15000", fakeFetch);
    await mod.redeemSplitPairCode(15000, "123456", "http://127.0.0.1:15000", fakeFetch);
    await mod.closeSplitClient(true, "http://127.0.0.1:15000", fakeFetch);

    assert.equal(calls.length, 10);
    assert.equal(calls[0].url, "http://127.0.0.1:15000/api/v1/client/split/status");
    assert.equal(calls[1].url, "http://127.0.0.1:15000/api/v1/client/split/launch");
    assert.equal(calls[1].init.method, "POST");
    assert.equal(calls[2].url, "http://127.0.0.1:15000/api/v1/client/split/layout");
    assert.equal(calls[2].init.method, "PUT");
    assert.equal(calls[3].url, "http://127.0.0.1:15000/api/v1/client/split/swap-focus");
    assert.equal(calls[4].url, "http://127.0.0.1:15000/api/v1/client/split/join-current");
    assert.deepEqual(JSON.parse(calls[4].init.body), { openLocalLanIfSingleplayer: true });
    assert.equal(calls[5].url, "http://127.0.0.1:15000/api/v1/client/split/vault-login");
    assert.equal(calls[6].url, "http://127.0.0.1:15000/api/v1/client/split/command");
    assert.equal(calls[7].url, "http://127.0.0.1:15000/api/v1/client/split/pair/create");
    assert.equal(calls[8].url, "http://127.0.0.1:15000/api/v1/client/split/pair/redeem");
    assert.deepEqual(JSON.parse(calls[8].init.body), { primaryPort: 15000, code: "123456" });
    assert.equal(calls[9].url, "http://127.0.0.1:15000/api/v1/client/split/close");
    assert.deepEqual(JSON.parse(calls[9].init.body), { killProcess: true });

    const failingFetch = async () => ({
        ok: false,
        status: 400,
        text: async () => JSON.stringify({ reason: "Secondary account matches Primary" }),
        json: async () => ({ reason: "Secondary account matches Primary" }),
    });
    await assert.rejects(
        () => mod.launchSplitClient({ accountMode: "CRACKED", offlineUsername: "MainHero" }, "http://127.0.0.1:15000", failingFetch),
        /Secondary account matches Primary/,
    );
});

test("SplitClient.svelte, SplitClientCard.svelte, and icon-splitclient.svg pass Cosmic Console hygiene, Svelte 5 runes, and compiler checks", async () => {
    const screenSrc = readRepoFile("src-theme/src/routes/menu/splitclient/SplitClient.svelte");
    const cardSrc = readRepoFile("src-theme/src/routes/clickgui/tabs/SplitClientCard.svelte");
    const helpersSrc = readRepoFile("src-theme/src/routes/menu/splitclient/split_client_helpers.ts");
    const iconSvg = readRepoFile("src-theme/public/img/menu/icon-splitclient.svg");
    const globalSettings = readRepoFile("src-theme/src/routes/clickgui/tabs/GlobalSettings.svelte");
    const titleSrc = readRepoFile("src-theme/src/routes/menu/title/Title.svelte");
    const multiplayerSrc = readRepoFile("src-theme/src/routes/menu/multiplayer/Multiplayer.svelte");

    for (const [label, src] of [
        ["SplitClient.svelte", screenSrc],
        ["SplitClientCard.svelte", cardSrc],
        ["split_client_helpers.ts", helpersSrc],
        ["icon-splitclient.svg", iconSvg],
    ]) {
        assert.ok(!/#4677ff/i.test(src), `${label} must never contain #4677ff`);
    }

    assert.ok(!/backdrop-filter\s*:/.test(screenSrc), "SplitClient.svelte must not use backdrop-filter on base menu cards");
    assert.ok(!/backdrop-filter\s*:/.test(cardSrc), "SplitClientCard.svelte must not use backdrop-filter");

    // Svelte 5 runes + trackUiTask + WebSocket live sync
    for (const [label, src] of [
        ["SplitClient.svelte", screenSrc],
        ["SplitClientCard.svelte", cardSrc],
    ]) {
        assert.match(src, /\$state\b/, `${label} must use Svelte 5 $state rune`);
        assert.match(src, /\$derived\b/, `${label} must use Svelte 5 $derived rune`);
        assert.match(src, /trackUiTask\(/, `${label} must integrate trackUiTask`);
        assert.match(src, /listen\(\s*["']splitStateChange["']/, `${label} must subscribe to splitStateChange`);
        assert.match(src, /shouldSyncSetupFromStatus\(/, `${label} must guard refreshAll with shouldSyncSetupFromStatus`);
        assert.match(src, /let\s+initializedSetup\s*=\s*false/, `${label} must track initializedSetup`);
        assert.ok(!/if\s*\(\s*!isSessionActive\s*\)\s*\{\s*syncSetupFromStatus/.test(src), `${label} must not gate syncSetupFromStatus on !isSessionActive`);
    }
    assert.match(cardSrc, /\$props\(/, "SplitClientCard.svelte must use Svelte 5 $props()");
    assert.match(screenSrc, /class="workspace-scroll-host"/, "SplitClient.svelte must wrap workspace-grid in .workspace-scroll-host");
    assert.match(screenSrc, /capturingSwapKey/, "SplitClient.svelte must support interactive focusSwapKey capture");
    assert.match(screenSrc, /domCodeToMcTranslationKey\(/, "SplitClient.svelte must map DOM KeyboardEvent.code to MC translation key");
    assert.match(screenSrc, /focusSwapKey:\s*nextKey/, "SplitClient.svelte must persist focusSwapKey via updateSplitLayout");
    assert.match(screenSrc, /formatFocusSwapButtonLabel\(/, "SplitClient.svelte must render role-aware Focus Main / Focus Alt label");
    assert.match(cardSrc, /formatFocusSwapButtonLabel\(/, "SplitClientCard.svelte must render role-aware Focus Main / Focus Alt label");
    assert.match(screenSrc, /\.workspace-scroll-host\s*\{[^}]*position:\s*relative;[^}]*flex:\s*1;[^}]*min-height:\s*0;/s);
    assert.match(screenSrc, /\.workspace-scroll\s*\{[^}]*position:\s*absolute;[^}]*inset:\s*0;[^}]*overflow-y:\s*auto;/s);

    // Navigation & GlobalSettings embedding
    assert.match(globalSettings, /SplitClientCard/);
    assert.match(titleSrc, /openScreen\(["']splitclient["']\)/);
    assert.match(multiplayerSrc, /openScreen\(["']splitclient["']\)/);

    // Cosmic icon SVG contract
    assert.match(iconSvg, /width="24"/);
    assert.match(iconSvg, /height="24"/);
    assert.match(iconSvg, /viewBox="0 0 24 24"/);
    assert.ok(!/currentColor/i.test(iconSvg), "icon-splitclient.svg must not use currentColor");
    assert.ok(/#ffffff/i.test(iconSvg), "icon-splitclient.svg must use explicit #ffffff");
    assert.ok(!/<rect[^>]*fill=['"]#0/i.test(iconSvg), "icon-splitclient.svg must not include opaque dark rect");

    // Compile both Svelte 5 components cleanly
    for (const [filename, src] of [
        ["SplitClient.svelte", screenSrc],
        ["SplitClientCard.svelte", cardSrc],
    ]) {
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
                                verbatimModuleSyntax: false,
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
            {filename},
        );
        const compiled = compileSvelte(preprocessed.code, {
            filename,
            runes: true,
        });
        assert.ok(compiled.js.code.length > 0, `${filename} must compile cleanly`);
    }
});
