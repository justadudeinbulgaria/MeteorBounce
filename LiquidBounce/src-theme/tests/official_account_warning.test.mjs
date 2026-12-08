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

function loadWarningHelpers() {
    const src = readThemeFile("src/routes/clickgui/official_account_warning.ts");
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
        `${js}
        return {
            OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY,
            MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS,
            normalizeAccountUuid,
            formatShortUuid,
            isOfficialAuthenticatedSession,
            parseAcknowledgedAccountUuids,
            loadAcknowledgedAccountUuids,
            addAcknowledgedAccountUuid,
            shouldShowOfficialAccountWarning,
            acknowledgeOfficialAccountUuid,
        };`
    );

    return factory();
}

function createMemoryStorage(initial = {}) {
    const map = new Map(Object.entries(initial));
    return {
        getItem(key) {
            return map.has(key) ? map.get(key) : null;
        },
        setItem(key, value) {
            map.set(key, String(value));
        },
        _dump() {
            return Object.fromEntries(map.entries());
        },
    };
}

test("official_account_warning triggers only for official Microsoft and Session non-legacy online accounts", () => {
    const mod = loadWarningHelpers();

    const microsoftSession = {
        username: "MainAccount",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "550e8400-e29b-41d4-a716-446655440000",
    };
    const mojangSession = {
        username: "TokenAccount",
        type: "mojang",
        service: "Session",
        avatar: "",
        online: true,
        uuid: "6ba7b810-9dad-11d1-80b4-00c04fd430c8",
    };
    const crackedSession = {
        username: "OfflineUser",
        type: "legacy",
        service: "Cracked",
        avatar: "",
        online: false,
        uuid: "11111111-1111-1111-1111-111111111111",
    };
    const alteningSession = {
        username: "AltToken",
        type: "mojang",
        service: "TheAltening",
        avatar: "",
        online: true,
        uuid: "22222222-2222-2222-2222-222222222222",
    };
    const legacyMicrosoftSession = {
        username: "LegacyMsa",
        type: "legacy",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "33333333-3333-3333-3333-333333333333",
    };
    const offlineMicrosoftSession = {
        username: "OfflineMsa",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: false,
        uuid: "44444444-4444-4444-4444-444444444444",
    };
    const emptyUuidSession = {
        username: "NoUuid",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "   ",
    };

    assert.equal(mod.isOfficialAuthenticatedSession(microsoftSession), true);
    assert.equal(mod.isOfficialAuthenticatedSession(mojangSession), true);
    assert.equal(mod.isOfficialAuthenticatedSession(crackedSession), false);
    assert.equal(mod.isOfficialAuthenticatedSession(alteningSession), false);
    assert.equal(mod.isOfficialAuthenticatedSession(legacyMicrosoftSession), false);
    assert.equal(mod.isOfficialAuthenticatedSession(offlineMicrosoftSession), false);
    assert.equal(mod.isOfficialAuthenticatedSession(emptyUuidSession), false);
    assert.equal(mod.isOfficialAuthenticatedSession(null), false);

    const emptyAck = new Set();
    assert.equal(mod.shouldShowOfficialAccountWarning(microsoftSession, emptyAck), true);
    assert.equal(mod.shouldShowOfficialAccountWarning(mojangSession, emptyAck), true);
    assert.equal(mod.shouldShowOfficialAccountWarning(crackedSession, emptyAck), false);
    assert.equal(mod.shouldShowOfficialAccountWarning(alteningSession, emptyAck), false);
});

test("official_account_warning persists acknowledgment once per normalized UUID and keeps accounts independent", () => {
    const mod = loadWarningHelpers();
    const storage = createMemoryStorage();

    const accountA = {
        username: "AlphaMain",
        type: "msa",
        service: "Microsoft",
        avatar: "",
        online: true,
        uuid: "550E8400-E29B-41D4-A716-446655440000",
    };
    const accountAHyphenless = {
        ...accountA,
        uuid: "550e8400e29b41d4a716446655440000",
    };
    const accountB = {
        username: "BetaMain",
        type: "mojang",
        service: "Session",
        avatar: "",
        online: true,
        uuid: "6ba7b810-9dad-11d1-80b4-00c04fd430c8",
    };

    assert.equal(
        mod.shouldShowOfficialAccountWarning(accountA, mod.loadAcknowledgedAccountUuids(storage)),
        true
    );

    const resultA = mod.acknowledgeOfficialAccountUuid(accountA.uuid, storage);
    assert.equal(resultA.normalizedUuid, "550e8400e29b41d4a716446655440000");

    // Re-opening ClickGUI on accountA (with or without hyphens) must not show the modal again
    const reloadedAfterA = mod.loadAcknowledgedAccountUuids(storage);
    assert.equal(mod.shouldShowOfficialAccountWarning(accountA, reloadedAfterA), false);
    assert.equal(mod.shouldShowOfficialAccountWarning(accountAHyphenless, reloadedAfterA), false);

    // Switching to a second official account must still show the warning once
    assert.equal(mod.shouldShowOfficialAccountWarning(accountB, reloadedAfterA), true);

    mod.acknowledgeOfficialAccountUuid(accountB.uuid, storage);
    const reloadedAfterB = mod.loadAcknowledgedAccountUuids(storage);
    assert.equal(mod.shouldShowOfficialAccountWarning(accountA, reloadedAfterB), false);
    assert.equal(mod.shouldShowOfficialAccountWarning(accountB, reloadedAfterB), false);
    assert.equal(reloadedAfterB.size, 2);
});

test("official_account_warning enforces bounded 64-UUID retention and tolerates corrupted storage", () => {
    const mod = loadWarningHelpers();
    const corruptStorage = createMemoryStorage({
        [mod.OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY]: "{not-valid-json",
    });
    assert.equal(mod.loadAcknowledgedAccountUuids(corruptStorage).size, 0);

    const storage = createMemoryStorage();
    for (let i = 0; i < 70; i++) {
        const uuid = `00000000-0000-0000-0000-${String(i).padStart(12, "0")}`;
        mod.acknowledgeOfficialAccountUuid(uuid, storage);
    }

    const stored = mod.loadAcknowledgedAccountUuids(storage);
    assert.equal(stored.size, mod.MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS);
    // Oldest 6 entries (0..5) evicted; newest entry (69) retained
    assert.equal(stored.has("00000000000000000000000000000000"), false);
    assert.equal(stored.has("00000000000000000000000000000005"), false);
    assert.equal(stored.has("00000000000000000000000000000006"), true);
    assert.equal(stored.has("00000000000000000000000000000069"), true);
    assert.equal(mod.formatShortUuid("550e8400-e29b-41d4-a716-446655440000"), "550e8400…0000");
});

test("OfficialAccountWarningModal.svelte compiles cleanly, obeys MeteorBounce palette, and is wired into TabbedClickGui.svelte", async () => {
    const modalSrc = readThemeFile("src/routes/clickgui/OfficialAccountWarningModal.svelte");
    const tabbedSrc = readThemeFile("src/routes/clickgui/TabbedClickGui.svelte");

    assert.equal(modalSrc.toLowerCase().includes("#4677ff"), false, "Must never use LiquidBounce blue");
    assert.ok(modalSrc.includes("I Understand — Continue"));
    assert.ok(modalSrc.includes('role="dialog"'));
    assert.ok(modalSrc.includes('aria-modal="true"'));
    assert.ok(modalSrc.includes("Official Vanilla Blend"));
    assert.ok(modalSrc.includes("Hardened Anti-Cheat Auto-Lock"));

    assert.ok(tabbedSrc.includes("OfficialAccountWarningModal"));
    assert.ok(tabbedSrc.includes("getSession"));
    assert.ok(tabbedSrc.includes('listen("session"'));
    assert.ok(tabbedSrc.includes("OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY"));

    const preprocessed = await preprocessSvelte(
        modalSrc,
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
        {filename: "OfficialAccountWarningModal.svelte"}
    );

    const compiled = compileSvelte(preprocessed.code, {
        filename: "OfficialAccountWarningModal.svelte",
        runes: true,
    });
    assert.ok(compiled.js.code.length > 0, "Svelte compiler must emit valid JS");
});
