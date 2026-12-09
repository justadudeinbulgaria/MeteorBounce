export const PROXY_TYPES = ["SOCKS5", "SOCKS4", "HTTP"] as const;
export type ProxyType = (typeof PROXY_TYPES)[number];

export const TYPE_FILTER_OPTIONS = ["ALL", "SOCKS5", "SOCKS4", "HTTP"] as const;
export type ProxyTypeFilter = (typeof TYPE_FILTER_OPTIONS)[number];

export interface ProxyIpInfo {
    city?: string | null;
    country?: string | null;
    ip?: string | null;
    loc?: string | null;
    org?: string | null;
    postal?: string | null;
    region?: string | null;
    timezone?: string | null;
}

export interface ProxyRecord {
    id: number;
    host: string;
    port: number;
    type: ProxyType | string;
    hasCredentials?: boolean;
    username?: string | null;
    forwardAuthentication: boolean;
    resolveDnsRemotely?: boolean;
    lastPingMs?: number | null;
    favorite: boolean;
    bypassed?: boolean;
    bypassReason?: string | null;
    credentials?: {
        username?: string;
        password?: string;
    } | null;
    ipInfo?: ProxyIpInfo | null;
}

export interface ProxySettings {
    proxyServerListPings: boolean;
    allowDirectBedrockBypass: boolean;
    lookupIpInfo: boolean;
    probeTarget: string;
    effectiveProbeTarget: string;
}

export interface SessionLike {
    username?: string;
    type?: string;
    service?: string;
    online?: boolean;
    premium?: boolean;
    uuid?: string;
}

export interface OfficialAccountProxyAdvisory {
    isOfficial: boolean;
    showBanner: boolean;
    authForwardingEnabled: boolean;
    severity: "none" | "caution" | "elevated";
    title: string;
    message: string;
}

export interface CountryFilterState {
    allCountries: string[];
    selectedCountries: string[];
    seenCountries: Set<string>;
}

export interface ProxyFilterOptions {
    selectedCountries: ReadonlyArray<string>;
    typeFilter: ProxyTypeFilter;
    favoritesOnly: boolean;
    searchQuery: string;
}

export interface RedactedProxyDisplay {
    endpoint: string;
    typeLabel: ProxyType;
    dnsLabel: string;
    pingLabel: string | null;
    pingColor: string | null;
    countryLabel: string;
    subtitle: string;
    hasCredentials: boolean;
    forwardAuthentication: boolean;
}

export interface ParsedProxyInput {
    host: string;
    port: number;
    type: ProxyType;
    username: string;
    password: string;
    requiresAuthentication: boolean;
    resolveDnsRemotely: boolean;
}

export interface ProxyFormValidationInput {
    hostPort: string;
    proxyType: ProxyType;
    requiresAuthentication: boolean;
    username: string;
    password: string;
    hasExistingCredentials?: boolean;
    originalProxyType?: ProxyType;
}

export interface PendingProxyEndpoint {
    host: string;
    port: number;
}

export type CountryLookupFn = (isoCode: string) => string | undefined;

export const DEFAULT_PROXY_SETTINGS: ProxySettings = {
    proxyServerListPings: true,
    allowDirectBedrockBypass: false,
    lookupIpInfo: false,
    probeTarget: "",
    effectiveProbeTarget: "mc.hypixel.net:25565",
};

export function normalizeProxyType(raw: string | null | undefined): ProxyType {
    const upper = (raw ?? "SOCKS5").trim().toUpperCase();
    if (upper === "HTTP" || upper === "HTTPS") {
        return "HTTP";
    }
    if (upper === "SOCKS4") {
        return "SOCKS4";
    }
    return "SOCKS5";
}

export function defaultRemoteDnsForType(type: ProxyType): boolean {
    return type !== "SOCKS4";
}

export function effectiveRemoteDns(proxy: Pick<ProxyRecord, "type" | "resolveDnsRemotely">): boolean {
    const type = normalizeProxyType(proxy.type);
    if (type === "SOCKS4") {
        return false;
    }
    return proxy.resolveDnsRemotely ?? true;
}

export function hasProxyCredentials(proxy: Pick<ProxyRecord, "hasCredentials" | "credentials" | "username">): boolean {
    if (proxy.hasCredentials === true) {
        return true;
    }
    if (proxy.credentials && (proxy.credentials.username || proxy.credentials.password)) {
        return true;
    }
    return Boolean(proxy.username && proxy.username.trim().length > 0);
}

/**
 * Converts a 2-letter ISO country code into a display country name.
 * Unknown, missing, or `"XX"` codes resolve to `"Unknown"`.
 */
export function convertCountryCode(
    code: string | null | undefined,
    lookupCountry?: CountryLookupFn,
): string {
    if (!code) {
        return "Unknown";
    }
    const normalized = code.trim().toUpperCase();
    if (normalized.length !== 2 || normalized === "XX") {
        return "Unknown";
    }
    if (lookupCountry) {
        return lookupCountry(normalized) ?? "Unknown";
    }
    return normalized;
}

/**
 * Returns a valid flag asset path when [countryCode] resolves to a known ISO country,
 * otherwise falls back to the local proxy manager icon (never a missing `unknown.svg`).
 */
export function getFlagImagePath(
    countryCode: string | null | undefined,
    lookupCountry?: CountryLookupFn,
): string {
    if (!countryCode) {
        return "img/menu/icon-proxymanager.svg";
    }
    const normalized = countryCode.trim().toUpperCase();
    if (normalized.length !== 2 || normalized === "XX") {
        return "img/menu/icon-proxymanager.svg";
    }
    if (lookupCountry && !lookupCountry(normalized)) {
        return "img/menu/icon-proxymanager.svg";
    }
    return `img/flags/${normalized.toLowerCase()}.svg`;
}

/**
 * Preserves user country-filter selections across proxy refreshes (`c38f4b73` fix).
 *
 * - Countries the user explicitly deselected stay deselected across refreshes, even if
 *   their last proxy is removed and a proxy from that same country is later re-added.
 * - Countries never seen before in `seenCountries` are automatically selected so newly
 *   added proxies from new regions are not hidden unexpectedly.
 */
export function reconcileCountryFilter(
    proxies: ReadonlyArray<ProxyRecord>,
    currentSelected: ReadonlyArray<string>,
    seenCountries: ReadonlySet<string>,
    lookupCountry?: CountryLookupFn,
): CountryFilterState {
    const countrySet = new Set<string>();
    for (const proxy of proxies) {
        countrySet.add(convertCountryCode(proxy.ipInfo?.country, lookupCountry));
    }

    const allCountries = Array.from(countrySet).sort((a, b) => {
        if (a === "Unknown") return 1;
        if (b === "Unknown") return -1;
        return a.localeCompare(b);
    });

    const unseenCountries = new Set(allCountries.filter((country) => !seenCountries.has(country)));
    const selectedSet = new Set(currentSelected);
    const selectedCountries = allCountries.filter(
        (country) => selectedSet.has(country) || unseenCountries.has(country),
    );

    const nextSeen = new Set<string>(seenCountries);
    for (const country of allCountries) {
        nextSeen.add(country);
    }

    return {
        allCountries,
        selectedCountries,
        seenCountries: nextSeen,
    };
}

/**
 * Filters proxies by country selection, protocol type, favorite flag, and search query.
 * Search deliberately inspects only non-credential fields (`host`, `port`, `type`, `country`, `org`).
 */
export function filterProxies(
    proxies: ReadonlyArray<ProxyRecord>,
    options: ProxyFilterOptions,
    lookupCountry?: CountryLookupFn,
): ProxyRecord[] {
    const selectedCountrySet = new Set(options.selectedCountries);
    const query = options.searchQuery.trim().toLowerCase();

    return proxies.filter((proxy) => {
        const countryName = convertCountryCode(proxy.ipInfo?.country, lookupCountry);
        if (!selectedCountrySet.has(countryName)) {
            return false;
        }

        const proxyType = normalizeProxyType(proxy.type);
        if (options.typeFilter !== "ALL" && proxyType !== options.typeFilter) {
            return false;
        }

        if (options.favoritesOnly && !proxy.favorite) {
            return false;
        }

        if (query.length > 0) {
            const haystack = [
                formatRedactedEndpoint(proxy),
                proxyType,
                countryName,
                proxy.ipInfo?.org ?? "",
                proxy.ipInfo?.city ?? "",
            ]
                .join(" ")
                .toLowerCase();
            if (!haystack.includes(query)) {
                return false;
            }
        }

        return true;
    });
}

/**
 * Evaluates whether the non-blocking amber Official Account advisory banner should be displayed.
 * Supports both `session.premium` (compat flag) and `session.online` / `session.service`.
 */
export function evaluateOfficialAccountProxyAdvisory(
    session: SessionLike | null | undefined,
    activeProxy: ProxyRecord | null | undefined,
    proxies: ReadonlyArray<ProxyRecord> = [],
): OfficialAccountProxyAdvisory {
    const isLegacy = typeof session?.type === "string" && session.type.trim().toLowerCase() === "legacy";
    const isOfficialService =
        session?.service === undefined ||
        session.service === "Microsoft" ||
        session.service === "Session";
    const isOfficial = Boolean(
        session &&
        !isLegacy &&
        (session.premium === true || (session.online === true && isOfficialService)),
    );

    if (!isOfficial) {
        return {
            isOfficial: false,
            showBanner: false,
            authForwardingEnabled: false,
            severity: "none",
            title: "",
            message: "",
        };
    }

    const authForwardingEnabled =
        activeProxy?.forwardAuthentication === true ||
        proxies.some((proxy) => proxy.forwardAuthentication === true);

    if (authForwardingEnabled) {
        return {
            isOfficial: true,
            showBanner: true,
            authForwardingEnabled: true,
            severity: "elevated",
            title: "OFFICIAL ACCOUNT · AUTH FORWARDING ENABLED",
            message:
                "You are signed into an official Minecraft account with Yggdrasil server-join auth forwarding enabled. Avoid untrusted public proxies — only forward authentication through private proxies you control.",
        };
    }

    return {
        isOfficial: true,
        showBanner: true,
        authForwardingEnabled: false,
        severity: "caution",
        title: "OFFICIAL ACCOUNT PROXY ADVISORY",
        message:
            "Authenticated official account detected. Avoid untrusted public proxies and keep Auth Forwarding disabled unless you own the proxy. Microsoft OAuth logins always bypass proxies.",
    };
}

/**
 * Formats a proxy endpoint (`host:port` or `[ipv6]:port`), stripping any accidental userinfo prefix
 * so credentials can never surface in display strings.
 */
export function formatRedactedEndpoint(proxy: Pick<ProxyRecord, "host" | "port">): string {
    const cleanHost = (proxy.host ?? "")
        .trim()
        .replace(/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//, "")
        .replace(/^.*@/, "")
        .replace(/^\[/, "")
        .replace(/\]$/, "");
    const formattedHost = cleanHost.includes(":") ? `[${cleanHost}]` : cleanHost;
    return `${formattedHost}:${proxy.port}`;
}

export function getPingColor(pingMs: number | null | undefined): string | null {
    if (pingMs === null || pingMs === undefined || pingMs < 0) {
        return null;
    }
    if (pingMs <= 80) {
        return "#10b981";
    }
    if (pingMs <= 180) {
        return "#f59e0b";
    }
    return "#fc4130";
}

/**
 * Produces a credential-free display model for a proxy list entry or active telemetry badge.
 */
export function redactProxyForDisplay(
    proxy: ProxyRecord,
    lookupCountry?: CountryLookupFn,
): RedactedProxyDisplay {
    const typeLabel = normalizeProxyType(proxy.type);
    const remoteDns = effectiveRemoteDns(proxy);
    const countryLabel = convertCountryCode(proxy.ipInfo?.country, lookupCountry);
    const pingLabel =
        proxy.lastPingMs !== null && proxy.lastPingMs !== undefined && proxy.lastPingMs >= 0
            ? `${Math.round(proxy.lastPingMs)}ms`
            : null;
    const subtitleParts: string[] = [];
    if (proxy.ipInfo?.org) {
        subtitleParts.push(proxy.ipInfo.org);
    } else if (proxy.ipInfo?.city) {
        subtitleParts.push(proxy.ipInfo.city);
    } else {
        subtitleParts.push(remoteDns ? "Remote DNS tunnel" : "Local DNS tunnel");
    }
    if (proxy.forwardAuthentication) {
        subtitleParts.push("Server-join auth forwarded");
    }

    return {
        endpoint: formatRedactedEndpoint(proxy),
        typeLabel,
        dnsLabel: remoteDns ? "Remote DNS" : "Local DNS",
        pingLabel,
        pingColor: getPingColor(proxy.lastPingMs),
        countryLabel,
        subtitle: subtitleParts.join(" · "),
        hasCredentials: hasProxyCredentials(proxy),
        forwardAuthentication: Boolean(proxy.forwardAuthentication),
    };
}

/**
 * Parses `host:port`, `[ipv6]:port`, or full proxy URIs (`socks5://`, `socks5h://`, `socks4://`,
 * `http://`, `user:pass@host:port`, `host:port:user:pass`) into structured form fields.
 */
export function parseProxyEndpointInput(
    rawInput: string,
    fallbackType: ProxyType = "SOCKS5",
): ParsedProxyInput | null {
    const trimmed = rawInput.trim();
    if (!trimmed) {
        return null;
    }

    let type: ProxyType = fallbackType;
    let body = trimmed;
    const schemeIndex = body.indexOf("://");
    if (schemeIndex > 0) {
        const scheme = body.slice(0, schemeIndex).toLowerCase();
        if (scheme === "socks4") {
            type = "SOCKS4";
        } else if (scheme === "socks5" || scheme === "socks5h") {
            type = "SOCKS5";
        } else if (scheme === "http" || scheme === "https") {
            type = "HTTP";
        } else {
            return null;
        }
        body = body.slice(schemeIndex + 3).replace(/\/+$/, "");
    }

    let username = "";
    let password = "";
    let host = "";
    let portStr = "";

    const atIndex = body.lastIndexOf("@");
    if (atIndex >= 0) {
        const userInfo = body.slice(0, atIndex);
        const authority = body.slice(atIndex + 1);
        const colonIdx = userInfo.indexOf(":");
        if (colonIdx >= 0) {
            username = userInfo.slice(0, colonIdx);
            password = userInfo.slice(colonIdx + 1);
        } else {
            username = userInfo;
        }
        const split = splitAuthority(authority);
        if (!split) return null;
        host = split.host;
        portStr = split.port;
    } else if (body.startsWith("[")) {
        const closeIdx = body.indexOf("]");
        if (closeIdx <= 1 || body[closeIdx + 1] !== ":") {
            return null;
        }
        host = body.slice(1, closeIdx);
        const parts = body.slice(closeIdx + 2).split(":");
        if (parts.length === 1) {
            portStr = parts[0];
        } else if (parts.length === 3) {
            portStr = parts[0];
            username = parts[1];
            password = parts[2];
        } else {
            return null;
        }
    } else {
        const parts = body.split(":");
        if (parts.length === 2) {
            host = parts[0];
            portStr = parts[1];
        } else if (parts.length === 4) {
            if (isValidPortString(parts[1])) {
                host = parts[0];
                portStr = parts[1];
                username = parts[2];
                password = parts[3];
            } else if (isValidPortString(parts[3])) {
                username = parts[0];
                password = parts[1];
                host = parts[2];
                portStr = parts[3];
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    host = host.trim();
    if (!host || /\s/.test(host) || !isValidPortString(portStr)) {
        return null;
    }

    const port = Number.parseInt(portStr.trim(), 10);
    const requiresAuthentication =
        type === "SOCKS4"
            ? username.trim().length > 0
            : username.trim().length > 0 && password.length > 0;

    return {
        host,
        port,
        type,
        username,
        password,
        requiresAuthentication,
        resolveDnsRemotely: defaultRemoteDnsForType(type),
    };
}

export function validateProxyForm(input: ProxyFormValidationInput): boolean {
    const parsed = parseProxyEndpointInput(input.hostPort, input.proxyType);
    if (!parsed) {
        return false;
    }
    if (!input.requiresAuthentication) {
        return true;
    }
    const effectiveUser = input.username.trim() || parsed.username.trim();
    const effectivePass = input.password || parsed.password;
    if (effectiveUser.length === 0) {
        return false;
    }
    if (input.proxyType === "SOCKS4") {
        return true;
    }
    const canPreserveStoredPassword =
        Boolean(input.hasExistingCredentials) && input.originalProxyType !== "SOCKS4";
    if (canPreserveStoredPassword && effectivePass.length === 0) {
        return true;
    }
    return effectivePass.length > 0;
}

/**
 * Matches a WebSocket `proxyCheckResult` event against a modal's currently pending submission so
 * unrelated background proxy checks cannot close or overwrite the open modal.
 */
export function matchesPendingProxyCheck(
    eventProxy: Pick<ProxyRecord, "host" | "port"> | null | undefined,
    pending: PendingProxyEndpoint | null | undefined,
): boolean {
    if (!pending) {
        return false;
    }
    if (!eventProxy) {
        return true;
    }
    return (
        eventProxy.host.trim().toLowerCase() === pending.host.trim().toLowerCase() &&
        eventProxy.port === pending.port
    );
}

function splitAuthority(authority: string): { host: string; port: string } | null {
    const trimmed = authority.trim();
    if (trimmed.startsWith("[")) {
        const closeIdx = trimmed.indexOf("]");
        if (closeIdx <= 1 || trimmed[closeIdx + 1] !== ":") {
            return null;
        }
        return {
            host: trimmed.slice(1, closeIdx),
            port: trimmed.slice(closeIdx + 2),
        };
    }
    const colonIdx = trimmed.indexOf(":");
    if (colonIdx <= 0 || trimmed.indexOf(":", colonIdx + 1) >= 0) {
        return null;
    }
    return {
        host: trimmed.slice(0, colonIdx),
        port: trimmed.slice(colonIdx + 1),
    };
}

function isValidPortString(raw: string): boolean {
    const trimmed = raw.trim();
    if (!/^\d+$/.test(trimmed)) {
        return false;
    }
    const port = Number.parseInt(trimmed, 10);
    return port >= 1 && port <= 65535;
}
