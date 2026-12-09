import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import {
    GLOBAL_DEFAULT_PROTOCOL_LABEL,
    VFP_VERSIONED_INDICES,
    VERSIONED_SEGMENTS,
    applyUpdatedSettingToSnapshot,
    buildPinnedProtocolOptions,
    fetchActiveProtocol,
    fetchProtocolCompatReport,
    fetchProtocolEntries,
    fetchVfpSettings,
    filterSelectableProtocols,
    filterSettingGroups,
    formatActiveProtocolBadge,
    formatCompatSummaryLine,
    formatServerPinBadge,
    resolvePinnedProtocolSelection,
    selectGlobalProtocol,
    triggerVfpSettingButton,
    updateServerForcedProtocol,
    updateVfpSetting,
} from "./viafabricplus_helpers.ts";

const TABS_DIR = import.meta.dirname;
const MULTIPLAYER_DIR = path.resolve(TABS_DIR, "../../menu/multiplayer");

const SAMPLE_PROTOCOLS = [
    { name: "Auto Detect (1.7+ servers)", version: -2, type: "AUTO_DETECT", isAutoDetect: true, isBedrock: false, isNative: false },
    { name: "Bedrock 1.21.130", version: 898, type: "BEDROCK", isAutoDetect: false, isBedrock: true, isNative: false },
    { name: "26.2", version: 776, type: "RELEASE", isAutoDetect: false, isBedrock: false, isNative: true },
    { name: "1.21.4", version: 769, type: "RELEASE", isAutoDetect: false, isBedrock: false, isNative: false },
    { name: "1.8.x", version: 47, type: "RELEASE", isAutoDetect: false, isBedrock: false, isNative: false },
    { name: "b1.7.3", version: 14, type: "LEGACY", isAutoDetect: false, isBedrock: false, isNative: false },
];

const SAMPLE_GROUPS = [
    {
        id: "general",
        name: "General",
        settings: [
            {
                groupId: "general",
                key: "general.save_selected_protocol_version",
                name: "Save selected protocol version",
                tooltip: "Persists chosen target protocol across restarts",
                kind: "BOOLEAN",
                booleanValue: true,
                defaultBoolean: true,
            },
            {
                groupId: "general",
                key: "general.multiplayer_screen_button_orientation",
                name: "Multiplayer screen button orientation",
                tooltip: null,
                kind: "MODE",
                modeIndex: 1,
                defaultModeIndex: 0,
                options: ["Top Left", "Top Right", "Bottom Left", "Bottom Right"],
            },
        ],
    },
    {
        id: "visual",
        name: "Visual",
        settings: [
            {
                groupId: "visual",
                key: "visual.emulate_old_sneak_eye_height",
                name: "Emulate old sneak eye height",
                tooltip: "Adjusts sneaking camera eye height for 1.8 and 1.13",
                kind: "VERSIONED_BOOLEAN",
                versionedIndex: VFP_VERSIONED_INDICES.AUTO,
                effectiveForActiveVersion: true,
                protocolRange: "<= 1.13.2",
                options: ["Enabled", "Disabled", "Auto"],
            },
        ],
    },
    {
        id: "bedrock",
        name: "Bedrock",
        settings: [
            {
                groupId: "bedrock",
                key: "bedrock.account_refresh",
                name: "Bedrock Account",
                tooltip: "Link or clear Microsoft Bedrock auth token",
                kind: "BUTTON",
                buttonLabel: "Configure Account",
            },
        ],
    },
];

test("filterSelectableProtocols keeps Auto Detect, Bedrock, and RELEASE by default and gates LEGACY", () => {
    const defaultList = filterSelectableProtocols(SAMPLE_PROTOCOLS, false);
    assert.deepEqual(
        defaultList.map((p) => p.name),
        ["Auto Detect (1.7+ servers)", "Bedrock 1.21.130", "26.2", "1.21.4", "1.8.x"]
    );

    const withLegacy = filterSelectableProtocols(SAMPLE_PROTOCOLS, true);
    assert.equal(withLegacy.length, 6);
    assert.equal(withLegacy.at(-1)?.name, "b1.7.3");
});

test("filterSettingGroups selects active group tab when query empty and searches across all groups when query present", () => {
    const visualOnly = filterSettingGroups(SAMPLE_GROUPS, "", "visual");
    assert.equal(visualOnly.length, 1);
    assert.equal(visualOnly[0].id, "visual");

    const sneakSearch = filterSettingGroups(SAMPLE_GROUPS, "sneak", "general");
    assert.equal(sneakSearch.length, 1);
    assert.equal(sneakSearch[0].id, "visual");
    assert.equal(sneakSearch[0].settings[0].key, "visual.emulate_old_sneak_eye_height");

    const bedrockSearch = filterSettingGroups(SAMPLE_GROUPS, "bedrock", "general");
    assert.equal(bedrockSearch.length, 1);
    assert.equal(bedrockSearch[0].id, "bedrock");

    const rangeSearch = filterSettingGroups(SAMPLE_GROUPS, "1.13.2", "general");
    assert.equal(rangeSearch.length, 1);
    assert.equal(rangeSearch[0].settings.length, 1);
});

test("applyUpdatedSettingToSnapshot replaces only the targeted setting immutably", () => {
    const initial = { available: true, version: "4.6.3", implVersion: "4.6.3", groups: SAMPLE_GROUPS };
    const updatedSetting = {
        ...SAMPLE_GROUPS[0].settings[0],
        booleanValue: false,
    };
    const next = applyUpdatedSettingToSnapshot(initial, updatedSetting);

    assert.equal(initial.groups[0].settings[0].booleanValue, true);
    assert.equal(next.groups[0].settings[0].booleanValue, false);
    assert.equal(next.groups[1], initial.groups[1]);
});

test("VersionedBooleanSetting segment indices match ViaFabricPlus 4.6.3 constants (ENABLED=0, DISABLED=1, AUTO=2)", () => {
    assert.deepEqual(VFP_VERSIONED_INDICES, { ENABLED: 0, DISABLED: 1, AUTO: 2 });
    assert.deepEqual(
        VERSIONED_SEGMENTS.map((s) => [s.label, s.index]),
        [
            ["Auto", 2],
            ["Off", 1],
            ["On", 0],
        ]
    );
});

test("formatActiveProtocolBadge distinguishes offline, native, translated, and Bedrock sessions", () => {
    assert.deepEqual(formatActiveProtocolBadge(null), { text: "NOT LOADED", tone: "offline" });
    assert.deepEqual(
        formatActiveProtocolBadge({
            viaFabricPlusLoaded: true,
            nativeVersionName: "26.2",
            nativeProtocolId: 776,
            selectedVersionName: "26.2",
            selectedProtocolId: 776,
            activeVersionName: "26.2",
            activeProtocolId: 776,
            isTranslated: false,
            isBedrock: false,
            isAutoDetectSelected: false,
            isPerServerPinned: false,
            era: "NATIVE_26_2",
            maxChatLength: 256,
        }),
        { text: "Native 26.2", tone: "native" }
    );
    assert.deepEqual(
        formatActiveProtocolBadge({
            viaFabricPlusLoaded: true,
            nativeVersionName: "26.2",
            nativeProtocolId: 776,
            selectedVersionName: "1.8.x",
            selectedProtocolId: 47,
            activeVersionName: "1.8.x",
            activeProtocolId: 47,
            isTranslated: true,
            isBedrock: false,
            isAutoDetectSelected: false,
            isPerServerPinned: true,
            era: "LEGACY_1_8_OR_OLDER",
            maxChatLength: 100,
        }),
        { text: "26.2 → 1.8.x", tone: "translated" }
    );
    assert.deepEqual(
        formatActiveProtocolBadge({
            viaFabricPlusLoaded: true,
            nativeVersionName: "26.2",
            nativeProtocolId: 776,
            selectedVersionName: "Bedrock 1.21.130",
            selectedProtocolId: 898,
            activeVersionName: "Bedrock 1.21.130",
            activeProtocolId: 898,
            isTranslated: true,
            isBedrock: true,
            isAutoDetectSelected: false,
            isPerServerPinned: false,
            era: "BEDROCK",
            maxChatLength: 512,
        }),
        { text: "26.2 → Bedrock 1.21.130", tone: "bedrock" }
    );
});

test("per-server pin helpers build options, resolve Global Default/Auto Detect/Bedrock/1.8.x, and format badges", () => {
    const options = buildPinnedProtocolOptions(SAMPLE_PROTOCOLS);
    assert.equal(options[0], GLOBAL_DEFAULT_PROTOCOL_LABEL);
    assert.equal(options[1], "Auto Detect (1.7+ servers)");
    assert.equal(options[2], "Bedrock 1.21.130");

    assert.deepEqual(resolvePinnedProtocolSelection(GLOBAL_DEFAULT_PROTOCOL_LABEL, SAMPLE_PROTOCOLS), {
        version: null,
        name: null,
    });
    assert.deepEqual(resolvePinnedProtocolSelection("1.8.x", SAMPLE_PROTOCOLS), {
        version: 47,
        name: "1.8.x",
    });
    assert.deepEqual(resolvePinnedProtocolSelection("Bedrock 1.21.130", SAMPLE_PROTOCOLS), {
        version: 898,
        name: "Bedrock 1.21.130",
    });

    assert.equal(formatServerPinBadge(null), null);
    assert.equal(formatServerPinBadge({ name: "1.8.x", version: 47 }), "Pinned: 1.8.x");
    assert.equal(formatServerPinBadge({ name: "Auto Detect (1.7+ servers)", version: -2, isAutoDetect: true }), "Pinned: Auto Detect");
    assert.equal(formatServerPinBadge({ name: "Bedrock 1.21.130", version: 898, isBedrock: true }), "Pinned: Bedrock");
});

test("formatCompatSummaryLine formats unsupported item/enchant/effect counts and chat guards", () => {
    assert.equal(
        formatCompatSummaryLine({
            protocolName: "1.8.x",
            isTranslated: true,
            maxChatLength: 100,
            unsupportedItems: [],
            unsupportedEnchants: [],
            unsupportedEffects: [],
            lastClampedChatCount: 0,
            lastBlockedCommandCount: 0,
            capturedAtMs: 0,
        }),
        null
    );
    assert.equal(
        formatCompatSummaryLine({
            protocolName: "1.8.x",
            isTranslated: true,
            maxChatLength: 100,
            unsupportedItems: [{ kind: "ITEM", slot: "hotbar:1", label: "Mace", detail: "" }],
            unsupportedEnchants: [
                { kind: "ENCHANT", slot: "hotbar:1", label: "minecraft:wind_burst", detail: "" },
                { kind: "ENCHANT", slot: "hotbar:1", label: "minecraft:breach", detail: "" },
            ],
            unsupportedEffects: [{ kind: "EFFECT", slot: "active", label: "minecraft:oozing", detail: "" }],
            lastClampedChatCount: 0,
            lastBlockedCommandCount: 0,
            capturedAtMs: 1,
        }),
        "1 item · 2 enchants · 1 effect"
    );
});

test("REST fetch helpers target exact Track 1 protocol and server-pin endpoints", async () => {
    const calls = [];
    const mockFetch = async (url, init = {}) => {
        calls.push({ url, method: init.method ?? "GET", body: init.body ? JSON.parse(init.body) : null });
        return {
            ok: true,
            status: 200,
            json: async () => ({ available: true, groups: [] }),
        };
    };

    await fetchProtocolEntries("http://localhost:15000", false, mockFetch);
    await fetchProtocolEntries("http://localhost:15000", true, mockFetch);
    await fetchActiveProtocol("http://localhost:15000", mockFetch);
    await fetchVfpSettings("http://localhost:15000", mockFetch);
    await updateVfpSetting("http://localhost:15000", { groupId: "general", key: "k", booleanValue: true }, mockFetch);
    await triggerVfpSettingButton("http://localhost:15000", { groupId: "bedrock", key: "b" }, mockFetch);
    await fetchProtocolCompatReport("http://localhost:15000", mockFetch);
    await selectGlobalProtocol("http://localhost:15000", { version: 47, name: "1.8.x" }, mockFetch);
    await updateServerForcedProtocol("http://localhost:15000", 3, { version: 47, name: "1.8.x" }, mockFetch);

    assert.deepEqual(
        calls.map((c) => `${c.method} ${c.url}`),
        [
            "GET http://localhost:15000/api/v1/client/protocols",
            "GET http://localhost:15000/api/v1/client/protocols?includeLegacy=true",
            "GET http://localhost:15000/api/v1/client/protocols/active",
            "GET http://localhost:15000/api/v1/client/protocols/settings",
            "PUT http://localhost:15000/api/v1/client/protocols/settings",
            "POST http://localhost:15000/api/v1/client/protocols/settings/button",
            "GET http://localhost:15000/api/v1/client/protocols/compat",
            "PUT http://localhost:15000/api/v1/client/protocols/protocol",
            "PUT http://localhost:15000/api/v1/client/servers/3/protocol",
        ]
    );
    assert.deepEqual(calls[7].body, { version: 47, name: "1.8.x" });
    assert.deepEqual(calls[8].body, { version: 47, name: "1.8.x" });
});

test("ViaFabricPlusCard.svelte and multiplayer server modals respect Cosmic Console constraints (no #4677ff, no backdrop-filter)", () => {
    const cardSrc = fs.readFileSync(path.join(TABS_DIR, "ViaFabricPlusCard.svelte"), "utf8");
    const editSrc = fs.readFileSync(path.join(MULTIPLAYER_DIR, "EditServerModal.svelte"), "utf8");
    const addSrc = fs.readFileSync(path.join(MULTIPLAYER_DIR, "AddServerModal.svelte"), "utf8");

    for (const [name, src] of [
        ["ViaFabricPlusCard.svelte", cardSrc],
        ["EditServerModal.svelte", editSrc],
        ["AddServerModal.svelte", addSrc],
    ]) {
        assert.ok(!src.toLowerCase().includes("#4677ff"), `${name} must not use LiquidBounce blue #4677ff`);
        assert.ok(!src.includes("backdrop-filter"), `${name} must not use backdrop-filter`);
    }

    // ViaFabricPlusCard covers all 4 AbstractSetting kinds and both native screen shortcuts
    for (const token of [
        '"BOOLEAN"',
        '"VERSIONED_BOOLEAN"',
        '"MODE"',
        '"BUTTON"',
        "viafabricplus_protocol_selection",
        "viafabricplus_settings",
    ]) {
        assert.ok(cardSrc.includes(token), `ViaFabricPlusCard.svelte must handle ${token}`);
    }

    // Both modals support optional protocols prop with safe default []
    assert.match(editSrc, /export let protocols:\s*ProtocolEntry\[\]\s*=\s*\[\];/);
    assert.match(editSrc, /export let forcedProtocol:\s*ForcedProtocolRef\s*\|\s*null\s*=\s*null;/);
    assert.match(addSrc, /export let protocols:\s*ProtocolEntry\[\]\s*=\s*\[\];/);
    assert.ok(editSrc.includes("Pinned Protocol"), "EditServerModal must render Pinned Protocol selector");
    assert.ok(addSrc.includes("Pinned Protocol"), "AddServerModal must render Pinned Protocol selector");

    // Hardening checks: gate pinned protocol UI on protocols.length > 1, check response.ok, reset lastLoadedKey, fallback option & DOM reset on select error
    assert.ok(editSrc.includes("protocols.length > 1"), "EditServerModal must hide Pinned Protocol when only native protocol exists");
    assert.ok(addSrc.includes("protocols.length > 1"), "AddServerModal must hide Pinned Protocol when only native protocol exists");
    assert.ok(editSrc.includes("if (!response.ok)"), "EditServerModal must check response.ok before closing");
    assert.ok(addSrc.includes("if (!response.ok)"), "AddServerModal must check response.ok before closing");
    assert.ok(editSrc.includes('lastLoadedKey = ""'), "EditServerModal must reset lastLoadedKey when hidden");
    assert.ok(
        cardSrc.includes("!protocols.some((proto) => proto.name === activeProtocol?.selectedVersionName)"),
        "ViaFabricPlusCard must render fallback option for legacy/custom selectedVersionName"
    );
    assert.ok(
        cardSrc.includes('target.value = activeProtocol?.selectedVersionName ?? ""'),
        "ViaFabricPlusCard must reset protocol select DOM value on failed switch"
    );
    assert.ok(
        cardSrc.includes("target.value = String(setting.modeIndex ?? 0)"),
        "ViaFabricPlusCard must reset mode select DOM value on failed update"
    );
});
