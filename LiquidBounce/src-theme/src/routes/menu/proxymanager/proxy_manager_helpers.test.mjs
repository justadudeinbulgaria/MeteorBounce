import {describe, it} from "node:test";
import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {fileURLToPath} from "node:url";
import {dirname, resolve} from "node:path";
import {
    convertCountryCode,
    evaluateOfficialAccountProxyAdvisory,
    filterProxies,
    formatRedactedEndpoint,
    getFlagImagePath,
    matchesPendingProxyCheck,
    parseProxyEndpointInput,
    reconcileCountryFilter,
    redactProxyForDisplay,
    validateProxyForm,
} from "./proxy_manager_helpers.ts";

const ISO_MAP = {
    DE: "Germany",
    US: "United States",
    JP: "Japan",
    NL: "Netherlands",
};

const mockLookup = (code) => ISO_MAP[code];

function sampleProxy(overrides = {}) {
    return {
        id: 0,
        host: "198.51.100.10",
        port: 1080,
        type: "SOCKS5",
        hasCredentials: false,
        forwardAuthentication: false,
        resolveDnsRemotely: true,
        lastPingMs: 42,
        favorite: false,
        ipInfo: {country: "DE", org: "Example Transit"},
        ...overrides,
    };
}

describe("c38f4b73 country-filter persistence", () => {
    it("auto-selects all countries on initial load", () => {
        const proxies = [
            sampleProxy({id: 0, ipInfo: {country: "DE"}}),
            sampleProxy({id: 1, ipInfo: {country: "US"}}),
            sampleProxy({id: 2, ipInfo: null}),
        ];

        const state = reconcileCountryFilter(proxies, [], new Set(), mockLookup);
        assert.deepEqual(state.allCountries, ["Germany", "United States", "Unknown"]);
        assert.deepEqual(state.selectedCountries, ["Germany", "United States", "Unknown"]);
        assert.equal(state.seenCountries.has("Germany"), true);
        assert.equal(state.seenCountries.has("United States"), true);
        assert.equal(state.seenCountries.has("Unknown"), true);
    });

    it("preserves user-deselected countries across refresh (check / favorite / remove)", () => {
        const proxies = [
            sampleProxy({id: 0, ipInfo: {country: "DE"}}),
            sampleProxy({id: 1, ipInfo: {country: "US"}}),
        ];

        const initial = reconcileCountryFilter(proxies, [], new Set(), mockLookup);
        // User deselects Germany
        const userSelected = initial.selectedCountries.filter((c) => c !== "Germany");

        // Refresh runs after checking/favoriting a proxy
        const afterRefresh = reconcileCountryFilter(
            proxies,
            userSelected,
            initial.seenCountries,
            mockLookup,
        );

        assert.deepEqual(afterRefresh.selectedCountries, ["United States"]);
        assert.equal(afterRefresh.selectedCountries.includes("Germany"), false);
    });

    it("keeps a deselected country deselected when its last proxy is removed and later re-added", () => {
        const initialProxies = [
            sampleProxy({id: 0, ipInfo: {country: "DE"}}),
            sampleProxy({id: 1, ipInfo: {country: "US"}}),
        ];
        const first = reconcileCountryFilter(initialProxies, [], new Set(), mockLookup);

        // User unchecks Germany
        const afterDeselect = ["United States"];

        // Last German proxy is removed
        const afterRemoval = reconcileCountryFilter(
            [sampleProxy({id: 0, ipInfo: {country: "US"}})],
            afterDeselect,
            first.seenCountries,
            mockLookup,
        );
        assert.deepEqual(afterRemoval.allCountries, ["United States"]);
        assert.deepEqual(afterRemoval.selectedCountries, ["United States"]);
        assert.equal(afterRemoval.seenCountries.has("Germany"), true);

        // New German proxy AND brand-new Japanese proxy are added
        const afterReAdd = reconcileCountryFilter(
            [
                sampleProxy({id: 0, ipInfo: {country: "US"}}),
                sampleProxy({id: 1, ipInfo: {country: "DE"}}),
                sampleProxy({id: 2, ipInfo: {country: "JP"}}),
            ],
            afterRemoval.selectedCountries,
            afterRemoval.seenCountries,
            mockLookup,
        );

        // Germany stays deselected; genuinely unseen Japan auto-selects!
        assert.deepEqual(afterReAdd.allCountries, ["Germany", "Japan", "United States"]);
        assert.deepEqual(afterReAdd.selectedCountries, ["Japan", "United States"]);
    });
});

describe("type, favorite, and search filtering", () => {
    const proxies = [
        sampleProxy({id: 0, host: "socks5.example.net", port: 1080, type: "SOCKS5", favorite: true, ipInfo: {country: "DE"}}),
        sampleProxy({id: 1, host: "socks4.example.net", port: 1081, type: "SOCKS4", favorite: false, ipInfo: {country: "US"}}),
        sampleProxy({
            id: 2,
            host: "http.example.net",
            port: 8080,
            type: "HTTP",
            favorite: true,
            username: "secret-alice",
            credentials: {username: "secret-alice", password: "top-secret-password"},
            ipInfo: {country: "NL", org: "CloudEdge"},
        }),
    ];
    const allCountries = ["Germany", "Netherlands", "United States"];

    it("supports ALL, SOCKS5, SOCKS4, and HTTP type filters", () => {
        assert.equal(
            filterProxies(proxies, {selectedCountries: allCountries, typeFilter: "ALL", favoritesOnly: false, searchQuery: ""}, mockLookup).length,
            3,
        );
        assert.deepEqual(
            filterProxies(proxies, {selectedCountries: allCountries, typeFilter: "SOCKS4", favoritesOnly: false, searchQuery: ""}, mockLookup).map((p) => p.id),
            [1],
        );
        assert.deepEqual(
            filterProxies(proxies, {selectedCountries: allCountries, typeFilter: "HTTP", favoritesOnly: false, searchQuery: ""}, mockLookup).map((p) => p.id),
            [2],
        );
        assert.deepEqual(
            filterProxies(proxies, {selectedCountries: allCountries, typeFilter: "ALL", favoritesOnly: true, searchQuery: ""}, mockLookup).map((p) => p.id),
            [0, 2],
        );
    });

    it("never matches username or password during search", () => {
        const byPassword = filterProxies(
            proxies,
            {selectedCountries: allCountries, typeFilter: "ALL", favoritesOnly: false, searchQuery: "top-secret-password"},
            mockLookup,
        );
        assert.equal(byPassword.length, 0);

        const byUsername = filterProxies(
            proxies,
            {selectedCountries: allCountries, typeFilter: "ALL", favoritesOnly: false, searchQuery: "secret-alice"},
            mockLookup,
        );
        assert.equal(byUsername.length, 0);

        const byOrg = filterProxies(
            proxies,
            {selectedCountries: allCountries, typeFilter: "ALL", favoritesOnly: false, searchQuery: "cloudedge"},
            mockLookup,
        );
        assert.deepEqual(byOrg.map((p) => p.id), [2]);
    });
});

describe("official account advisory logic", () => {
    it("shows amber caution banner when session.premium is true", () => {
        const advisory = evaluateOfficialAccountProxyAdvisory(
            {username: "OfficialPlayer", premium: true, online: true, type: "msa", service: "Microsoft"},
            sampleProxy({forwardAuthentication: false}),
            [],
        );
        assert.equal(advisory.isOfficial, true);
        assert.equal(advisory.showBanner, true);
        assert.equal(advisory.severity, "caution");
        assert.equal(advisory.authForwardingEnabled, false);
    });

    it("elevates advisory severity when forwardAuthentication is enabled on active or saved proxy", () => {
        const advisory = evaluateOfficialAccountProxyAdvisory(
            {username: "OfficialPlayer", premium: true, online: true, type: "msa", service: "Microsoft"},
            null,
            [sampleProxy({forwardAuthentication: true})],
        );
        assert.equal(advisory.showBanner, true);
        assert.equal(advisory.severity, "elevated");
        assert.equal(advisory.authForwardingEnabled, true);
    });

    it("hides advisory for cracked/offline legacy accounts", () => {
        const advisory = evaluateOfficialAccountProxyAdvisory(
            {username: "OfflineAlt", premium: false, online: false, type: "legacy", service: "Cracked"},
            sampleProxy({forwardAuthentication: true}),
            [],
        );
        assert.equal(advisory.isOfficial, false);
        assert.equal(advisory.showBanner, false);
        assert.equal(advisory.severity, "none");
    });
});

describe("credential redaction, flags, and URI parsing", () => {
    it("redacts credentials completely from display models and endpoints", () => {
        const proxy = sampleProxy({
            host: "alice:supersecret@203.0.113.5",
            port: 1080,
            hasCredentials: true,
            username: "alice",
            credentials: {username: "alice", password: "supersecret"},
        });
        const display = redactProxyForDisplay(proxy, mockLookup);
        const serialized = JSON.stringify(display);

        assert.equal(display.endpoint, "203.0.113.5:1080");
        assert.equal(display.hasCredentials, true);
        assert.equal(serialized.includes("supersecret"), false);
        assert.equal(serialized.includes("alice"), false);
    });

    it("falls back to proxy icon instead of broken unknown.svg flag", () => {
        assert.equal(getFlagImagePath("DE", mockLookup), "img/flags/de.svg");
        assert.equal(getFlagImagePath("XX", mockLookup), "img/menu/icon-proxymanager.svg");
        assert.equal(getFlagImagePath(undefined, mockLookup), "img/menu/icon-proxymanager.svg");
        assert.equal(convertCountryCode("XX", mockLookup), "Unknown");
    });

    it("parses schemes, IPv6, credentials, and validates edit password preservation", () => {
        const socks4 = parseProxyEndpointInput("socks4://alice@198.51.100.2:1080");
        assert.equal(socks4?.type, "SOCKS4");
        assert.equal(socks4?.username, "alice");
        assert.equal(socks4?.resolveDnsRemotely, false);

        const ipv6 = parseProxyEndpointInput("socks5h://[::1]:1080");
        assert.equal(ipv6?.host, "::1");
        assert.equal(ipv6?.port, 1080);
        assert.equal(ipv6?.type, "SOCKS5");
        assert.equal(ipv6?.resolveDnsRemotely, true);
        assert.equal(formatRedactedEndpoint({host: "::1", port: 1080}), "[::1]:1080");

        assert.equal(parseProxyEndpointInput("example.com:0"), null);
        assert.equal(parseProxyEndpointInput("example.com:70000"), null);

        // Edit modal allows blank password when preserving existing stored credentials
        assert.equal(
            validateProxyForm({
                hostPort: "198.51.100.10:1080",
                proxyType: "SOCKS5",
                requiresAuthentication: true,
                username: "alice",
                password: "",
                hasExistingCredentials: true,
            }),
            true,
        );
        // Add modal requires password for authenticated SOCKS5
        assert.equal(
            validateProxyForm({
                hostPort: "198.51.100.10:1080",
                proxyType: "SOCKS5",
                requiresAuthentication: true,
                username: "alice",
                password: "",
                hasExistingCredentials: false,
            }),
            false,
        );
        // Upgrading SOCKS4 (user-only) to SOCKS5/HTTP with auth enabled MUST require non-blank password
        assert.equal(
            validateProxyForm({
                hostPort: "198.51.100.10:1080",
                proxyType: "SOCKS5",
                requiresAuthentication: true,
                username: "alice",
                password: "",
                hasExistingCredentials: true,
                originalProxyType: "SOCKS4",
            }),
            false,
        );
        assert.equal(
            validateProxyForm({
                hostPort: "198.51.100.10:8080",
                proxyType: "HTTP",
                requiresAuthentication: true,
                username: "alice",
                password: "new-password",
                hasExistingCredentials: true,
                originalProxyType: "SOCKS4",
            }),
            true,
        );
    });

    it("gates modal proxyCheckResult handling on pending host/port match", () => {
        assert.equal(matchesPendingProxyCheck({host: "10.0.0.1", port: 1080}, null), false);
        assert.equal(
            matchesPendingProxyCheck({host: "proxy.example.net", port: 1080}, {host: "PROXY.EXAMPLE.NET", port: 1080}),
            true,
        );
        assert.equal(
            matchesPendingProxyCheck({host: "other.example.net", port: 1080}, {host: "proxy.example.net", port: 1080}),
            false,
        );
        assert.equal(
            matchesPendingProxyCheck({host: "proxy.example.net", port: 8080}, {host: "proxy.example.net", port: 1080}),
            false,
        );
        assert.equal(
            matchesPendingProxyCheck(null, {host: "proxy.example.net", port: 1080}),
            true,
        );
    });

    it("registers proxymanager screen in theme public/metadata.json so ThemeManager resolves openScreen('proxymanager')", () => {
        const here = dirname(fileURLToPath(import.meta.url));
        const metadataPath = resolve(here, "../../../../public/metadata.json");
        const metadata = JSON.parse(readFileSync(metadataPath, "utf-8"));
        assert.ok(
            Array.isArray(metadata.screens) && metadata.screens.includes("proxymanager"),
            "public/metadata.json must list 'proxymanager' in screens",
        );
    });
});
