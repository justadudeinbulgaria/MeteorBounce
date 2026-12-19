import { REST_BASE } from "../../../integration/host";
import type {
    Account,
    PlayerData,
    Proxy,
    Session,
    SplitAccountMode,
    SplitCommandResult,
    SplitLaunchRequest,
    SplitLayout,
    SplitLayoutUpdateRequest,
    SplitLifecycleState,
    SplitPeerCommand,
    SplitPeerTelemetry,
    SplitRole,
    SplitStatusSnapshot,
} from "../../../integration/types";

export interface SplitLayoutOption {
    id: SplitLayout;
    label: string;
    shortLabel: string;
    description: string;
}

export const SPLIT_LAYOUT_OPTIONS: ReadonlyArray<SplitLayoutOption> = [
    {
        id: "SIDE_BY_SIDE_50_50",
        label: "50/50 Side-by-Side",
        shortLabel: "50/50 Side",
        description: "Split monitor evenly left & right",
    },
    {
        id: "TOP_BOTTOM_50_50",
        label: "50/50 Top/Bottom",
        shortLabel: "50/50 Stack",
        description: "Stack Primary & Alt vertically",
    },
    {
        id: "MAIN_70_ALT_30",
        label: "70/30 Main + Alt",
        shortLabel: "70/30 Main",
        description: "70% Main viewport, 30% Alt monitor",
    },
];

export const SPLIT_MEMORY_OPTIONS: ReadonlyArray<{ mb: number; label: string }> = [
    { mb: 2048, label: "2G" },
    { mb: 3072, label: "3G" },
    { mb: 4096, label: "4G" },
    { mb: 6144, label: "6G" },
];

export const OFFLINE_USERNAME_REGEX = /^[A-Za-z0-9_]{3,16}$/;

export interface OfflineUsernameValidation {
    valid: boolean;
    trimmed: string;
    error: string | null;
}

export interface SplitOpSecAdvisory {
    severity: "none" | "amber" | "error";
    showIpCorrelationAdvisory: boolean;
    showFailClosedWarning: boolean;
    title: string;
    message: string;
    failClosedMessage: string | null;
}

export interface SplitBadgeMeta {
    label: string;
    tone: "neutral" | "violet" | "emerald" | "amber" | "rose" | "cyan";
}

export interface SplitPeerVitals {
    healthText: string;
    hungerText: string;
    coordsText: string;
    inWorld: boolean;
}

export type FetchLike = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

export function shouldSyncSetupFromStatus(
    nextState: SplitLifecycleState,
    initializedSetup: boolean,
): boolean {
    return !initializedSetup || nextState !== "IDLE";
}

export function normalizeUuid(uuid: string | null | undefined): string | null {
    if (typeof uuid !== "string") {
        return null;
    }
    const normalized = uuid.trim().replace(/-/g, "").toLowerCase();
    return normalized.length > 0 ? normalized : null;
}

export function isSessionOfficial(session: Session | null | undefined): boolean {
    if (!session || session.online !== true) {
        return false;
    }
    if (session.service !== "Microsoft" && session.service !== "Session") {
        return false;
    }
    if (typeof session.type === "string" && session.type.trim().toLowerCase() === "legacy") {
        return false;
    }
    return normalizeUuid(session.uuid) !== null;
}

export function isSavedAccountOfficial(account: Pick<Account, "type"> | null | undefined): boolean {
    if (!account) {
        return false;
    }
    const t = (account.type ?? "").trim().toLowerCase();
    return t === "microsoft" || t === "microsoftaccount" || t === "session" || t === "sessionaccount";
}

export function filterEligibleAltAccounts(
    accounts: ReadonlyArray<Account>,
    primarySession: Session | null | undefined,
): Account[] {
    const p1Username = primarySession?.username?.trim().toLowerCase() ?? "";
    const p1Uuid = normalizeUuid(primarySession?.uuid);

    return accounts.filter((account) => {
        const accountName = account.username?.trim().toLowerCase() ?? "";
        if (p1Username && accountName === p1Username) {
            return false;
        }
        const accountUuid = normalizeUuid(account.uuid);
        if (p1Uuid && accountUuid && accountUuid === p1Uuid) {
            return false;
        }
        return true;
    });
}

export function validateOfflineUsername(
    username: string,
    primarySession: Session | null | undefined,
): OfflineUsernameValidation {
    const trimmed = username.trim();
    if (!trimmed) {
        return {
            valid: false,
            trimmed,
            error: "Enter an offline username (3-16 chars, A-Z, 0-9, _).",
        };
    }
    if (!OFFLINE_USERNAME_REGEX.test(trimmed)) {
        return {
            valid: false,
            trimmed,
            error: "Username must be 3-16 characters using letters, numbers, or underscore.",
        };
    }
    const p1Name = primarySession?.username?.trim().toLowerCase() ?? "";
    if (p1Name && trimmed.toLowerCase() === p1Name) {
        return {
            valid: false,
            trimmed,
            error: `Cannot match P1's active username (${primarySession?.username}).`,
        };
    }
    return {
        valid: true,
        trimmed,
        error: null,
    };
}

function proxyHasAuthCredentials(proxy: Proxy): boolean {
    if (proxy.hasCredentials === true) {
        return true;
    }
    if (proxy.credentials && (proxy.credentials.username || proxy.credentials.password)) {
        return true;
    }
    return Boolean(proxy.username && proxy.username.trim().length > 0);
}

/**
 * Mirrors ProxiedHttpBridge.ensureAuthForwardingSupported:
 * SOCKS4 and authenticated SOCKS5 fail closed when forwardAuthentication is enabled.
 */
export function isFailClosedAuthProxyIncompatible(proxy: Proxy | null | undefined): boolean {
    if (!proxy || !proxy.forwardAuthentication) {
        return false;
    }
    const type = (proxy.type ?? "SOCKS5").trim().toUpperCase();
    if (type === "SOCKS4") {
        return true;
    }
    if (type === "SOCKS5") {
        return proxyHasAuthCredentials(proxy);
    }
    return false;
}

export function evaluateSplitOpSecAdvisory(input: {
    primarySession: Session | null | undefined;
    accountMode: SplitAccountMode;
    selectedSavedAccount: Account | null | undefined;
    selectedProxy: Proxy | null | undefined;
}): SplitOpSecAdvisory {
    const p1Official = isSessionOfficial(input.primarySession);
    const p2Official =
        input.accountMode === "SAVED_ALT" && isSavedAccountOfficial(input.selectedSavedAccount);
    const proxy = input.selectedProxy ?? null;

    const showFailClosedWarning = isFailClosedAuthProxyIncompatible(proxy);
    const showIpCorrelationAdvisory =
        p1Official && p2Official && (!proxy || !proxy.forwardAuthentication);

    const failClosedMessage = showFailClosedWarning
        ? `Fail-closed incompatibility: ${proxy?.type ?? "SOCKS"} with Auth Forwarding enabled cannot tunnel Mojang HTTPS /session/minecraft/join and will abort join. Use an HTTP proxy, unauthenticated SOCKS5, or disable forwardAuthentication.`
        : null;

    let title = "";
    let message = "";
    if (showIpCorrelationAdvisory) {
        title = "OPSEC IP-CORRELATION ADVISORY";
        message = proxy
            ? "Both P1 and P2 are official accounts, and the selected proxy has Auth Forwarding disabled — Mojang session join will use your direct IP unless Auth Forwarding is enabled."
            : "Both P1 and P2 are official accounts with Direct (no proxy) — both sessions will share your home IP on Mojang & game servers.";
    }

    const severity: SplitOpSecAdvisory["severity"] = showFailClosedWarning
        ? "error"
        : showIpCorrelationAdvisory
            ? "amber"
            : "none";

    return {
        severity,
        showIpCorrelationAdvisory,
        showFailClosedWarning,
        title,
        message,
        failClosedMessage,
    };
}

export function formatSplitProxyLabel(proxy: Proxy): string {
    const cleanHost = (proxy.host ?? "")
        .trim()
        .replace(/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//, "")
        .replace(/^.*@/, "")
        .replace(/^\[/, "")
        .replace(/\]$/, "");
    const endpoint = cleanHost.includes(":")
        ? `[${cleanHost}]:${proxy.port}`
        : `${cleanHost}:${proxy.port}`;
    const typeLabel = (proxy.type ?? "SOCKS5").toUpperCase();
    const country = proxy.ipInfo?.country?.trim();
    const parts = [typeLabel, endpoint];
    if (country && country !== "XX") {
        parts.push(country.toUpperCase());
    }
    if (proxy.forwardAuthentication) {
        parts.push("AuthFwd");
    }
    return parts.join(" · ");
}

export function formatSplitStateBadge(
    snapshot: SplitStatusSnapshot | null | undefined,
): SplitBadgeMeta {
    if (!snapshot) {
        return { label: "IDLE", tone: "neutral" };
    }
    if (snapshot.peer?.opSecLocked) {
        return { label: "OPSEC LOCK", tone: "amber" };
    }
    switch (snapshot.state) {
        case "LINKED":
            return { label: "LINKED", tone: "emerald" };
        case "SPAWNING":
            return { label: "SPAWNING", tone: "violet" };
        case "HANDSHAKING":
            return { label: "HANDSHAKING", tone: "amber" };
        case "DISCONNECTED":
            return { label: "DISCONNECTED", tone: "amber" };
        case "ERROR":
            return { label: "ERROR", tone: "rose" };
        case "IDLE":
        default:
            return { label: "IDLE", tone: "neutral" };
    }
}

export function formatCompanionModeBadge(
    peer: SplitPeerTelemetry | null | undefined,
): SplitBadgeMeta {
    if (!peer) {
        return { label: "OFFLINE", tone: "neutral" };
    }
    if (peer.opSecLocked) {
        return { label: "OPSEC LOCKED", tone: "amber" };
    }
    switch (peer.companionMode) {
        case "FOLLOW_MAIN":
            return { label: "FOLLOWING", tone: "emerald" };
        case "HOLD_POSITION":
            return { label: "HOLDING", tone: "cyan" };
        case "CUSTOM_TASK": {
            const label = peer.activeTaskLabel?.trim();
            return { label: label ? label.toUpperCase() : "CUSTOM TASK", tone: "violet" };
        }
        case "IDLE":
        default:
            return { label: "IDLE", tone: "neutral" };
    }
}

export function formatPeerLocation(peer: SplitPeerTelemetry | null | undefined): string {
    if (!peer) {
        return "Offline";
    }
    if (peer.isLanWorld) {
        return peer.connectedServer ? `Local LAN (${peer.connectedServer})` : "Local LAN";
    }
    if (peer.connectedServer && peer.connectedServer.trim().length > 0) {
        return peer.connectedServer.trim();
    }
    if (peer.dimension) {
        return "In World";
    }
    return "In Menus";
}

export function formatPeerDimension(dimension: string | null | undefined): string {
    if (!dimension || !dimension.trim()) {
        return "Menu";
    }
    const cleaned = dimension.trim().replace(/^minecraft:/, "");
    switch (cleaned) {
        case "overworld":
            return "Overworld";
        case "the_nether":
            return "Nether";
        case "the_end":
            return "End";
        default:
            return cleaned
                .split("_")
                .filter(Boolean)
                .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
                .join(" ");
    }
}

function formatStatNumber(value: number): string {
    const rounded = Math.round(value * 10) / 10;
    return Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1);
}

export function formatPeerVitals(
    peer: SplitPeerTelemetry | null | undefined,
): SplitPeerVitals {
    if (!peer || peer.health == null || peer.maxHealth == null) {
        return {
            healthText: "--",
            hungerText: "--",
            coordsText: peer?.connectedServer ? "Loading..." : "In Menus",
            inWorld: false,
        };
    }

    const baseHp = `${formatStatNumber(peer.health)}/${formatStatNumber(peer.maxHealth)}`;
    const absorption = peer.absorption ?? 0;
    const healthText = absorption > 0 ? `${baseHp} (+${formatStatNumber(absorption)})` : baseHp;
    const hungerText = peer.hunger != null ? `${peer.hunger}/20` : "--";
    const coordsText =
        peer.x != null && peer.y != null && peer.z != null
            ? `${Math.round(peer.x)}, ${Math.round(peer.y)}, ${Math.round(peer.z)}`
            : "In Menus";

    return {
        healthText,
        hungerText,
        coordsText,
        inWorld: true,
    };
}

export function formatPeerDistance(
    primaryPlayer: Pick<PlayerData, "position"> | null | undefined,
    peer: SplitPeerTelemetry | null | undefined,
    primaryDimension?: string | null,
): string {
    if (!peer) {
        return "--";
    }
    if (peer.x == null || peer.y == null || peer.z == null) {
        return "In Menus";
    }
    if (!primaryPlayer?.position) {
        return "--";
    }
    if (primaryDimension && peer.dimension && primaryDimension !== peer.dimension) {
        return "Other Dim";
    }
    const dx = peer.x - primaryPlayer.position.x;
    const dy = peer.y - primaryPlayer.position.y;
    const dz = peer.z - primaryPlayer.position.z;
    return `${Math.round(Math.hypot(dx, dy, dz))}m`;
}

export function buildQuickSplitCommand(rawInput: string): SplitPeerCommand | null {
    const trimmed = rawInput.trim();
    if (!trimmed) {
        return null;
    }
    const lower = trimmed.toLowerCase();
    if (lower.startsWith(".b ")) {
        const arg = trimmed.slice(3).trim();
        return arg ? { type: "BARITONE_CMD", textArg: arg } : null;
    }
    if (lower.startsWith(".goal ")) {
        const arg = trimmed.slice(6).trim();
        return arg ? { type: "GOAL_CMD", textArg: arg } : null;
    }
    if (lower.startsWith(".toggle ")) {
        const arg = trimmed.slice(8).trim();
        return arg ? { type: "TOGGLE_MODULE", textArg: arg } : null;
    }
    return { type: "SEND_CHAT", textArg: trimmed };
}

export const SPLIT_UNBOUND_KEY = "key.keyboard.unknown";

const DOM_CODE_TO_MC_KEY: Readonly<Record<string, string>> = {
    AltLeft: "key.keyboard.left.alt",
    AltRight: "key.keyboard.right.alt",
    ControlLeft: "key.keyboard.left.control",
    ControlRight: "key.keyboard.right.control",
    ShiftLeft: "key.keyboard.left.shift",
    ShiftRight: "key.keyboard.right.shift",
    MetaLeft: "key.keyboard.left.win",
    OSLeft: "key.keyboard.left.win",
    MetaRight: "key.keyboard.right.win",
    OSRight: "key.keyboard.right.win",
    Tab: "key.keyboard.tab",
    Space: "key.keyboard.space",
    Enter: "key.keyboard.enter",
    CapsLock: "key.keyboard.caps.lock",
    Insert: "key.keyboard.insert",
    Delete: "key.keyboard.delete",
    Home: "key.keyboard.home",
    End: "key.keyboard.end",
    PageUp: "key.keyboard.page.up",
    PageDown: "key.keyboard.page.down",
    ArrowUp: "key.keyboard.up",
    ArrowDown: "key.keyboard.down",
    ArrowLeft: "key.keyboard.left",
    ArrowRight: "key.keyboard.right",
    Backquote: "key.keyboard.grave.accent",
    Minus: "key.keyboard.minus",
    Equal: "key.keyboard.equal",
    BracketLeft: "key.keyboard.left.bracket",
    BracketRight: "key.keyboard.right.bracket",
    Backslash: "key.keyboard.backslash",
    Semicolon: "key.keyboard.semicolon",
    Quote: "key.keyboard.apostrophe",
    Comma: "key.keyboard.comma",
    Period: "key.keyboard.period",
    Slash: "key.keyboard.slash",
    NumpadAdd: "key.keyboard.keypad.add",
    NumpadSubtract: "key.keyboard.keypad.subtract",
    NumpadMultiply: "key.keyboard.keypad.multiply",
    NumpadDivide: "key.keyboard.keypad.divide",
    NumpadDecimal: "key.keyboard.keypad.decimal",
    NumpadEnter: "key.keyboard.keypad.enter",
};

const MC_KEY_PRETTY_LABELS: Readonly<Record<string, string>> = {
    "key.keyboard.left.alt": "Left Alt",
    "key.keyboard.right.alt": "Right Alt",
    "key.keyboard.left.control": "Left Ctrl",
    "key.keyboard.right.control": "Right Ctrl",
    "key.keyboard.left.shift": "Left Shift",
    "key.keyboard.right.shift": "Right Shift",
    "key.keyboard.left.win": "Left Super",
    "key.keyboard.right.win": "Right Super",
    "key.keyboard.grave.accent": "Grave (`)",
    "key.keyboard.left.bracket": "[",
    "key.keyboard.right.bracket": "]",
    "key.keyboard.backslash": "\\",
    "key.keyboard.semicolon": ";",
    "key.keyboard.apostrophe": "'",
    "key.keyboard.comma": ",",
    "key.keyboard.period": ".",
    "key.keyboard.slash": "/",
    "key.keyboard.minus": "-",
    "key.keyboard.equal": "=",
    "key.keyboard.caps.lock": "Caps Lock",
    "key.keyboard.page.up": "Page Up",
    "key.keyboard.page.down": "Page Down",
};

/**
 * Translates a browser DOM `KeyboardEvent.code` into a Minecraft `InputConstants` translation key.
 * Returns `null` for Escape (cancel), Backspace (handled as unbind), or unsupported codes.
 */
export function domCodeToMcTranslationKey(code: string | null | undefined): string | null {
    if (!code) {
        return null;
    }
    const trimmed = code.trim();
    if (!trimmed || trimmed === "Escape" || trimmed === "Backspace") {
        return null;
    }
    const direct = DOM_CODE_TO_MC_KEY[trimmed];
    if (direct) {
        return direct;
    }
    const letter = /^Key([A-Z])$/.exec(trimmed);
    if (letter) {
        return `key.keyboard.${letter[1].toLowerCase()}`;
    }
    const digit = /^Digit([0-9])$/.exec(trimmed);
    if (digit) {
        return `key.keyboard.${digit[1]}`;
    }
    const fnKey = /^F([1-9]|1[0-9]|2[0-5])$/.exec(trimmed);
    if (fnKey) {
        return `key.keyboard.f${fnKey[1]}`;
    }
    const numpad = /^Numpad([0-9])$/.exec(trimmed);
    if (numpad) {
        return `key.keyboard.keypad.${numpad[1]}`;
    }
    return null;
}

export function formatFocusSwapKeyLabel(mcKey: string | null | undefined): string {
    const trimmed = (mcKey ?? "").trim().toLowerCase();
    if (!trimmed || trimmed === SPLIT_UNBOUND_KEY || trimmed === "none") {
        return "Unbound";
    }
    const pretty = MC_KEY_PRETTY_LABELS[trimmed];
    if (pretty) {
        return pretty;
    }
    const stripped = trimmed.replace(/^key\.keyboard\./, "");
    if (/^f([1-9]|1[0-9]|2[0-5])$/.test(stripped) || /^[a-z0-9]$/.test(stripped)) {
        return stripped.toUpperCase();
    }
    return stripped
        .split(".")
        .filter(Boolean)
        .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
        .join(" ");
}

export function formatFocusSwapButtonLabel(role: SplitRole | null | undefined): string {
    return role === "SECONDARY" ? "Focus Main" : "Focus Alt";
}

export function formatPairingExpiry(
    expiresAtMs: number | null | undefined,
    nowMs = Date.now(),
): string {
    if (!expiresAtMs || expiresAtMs <= 0) {
        return "--";
    }
    const remainingSec = Math.max(0, Math.floor((expiresAtMs - nowMs) / 1000));
    if (remainingSec === 0) {
        return "Expired";
    }
    const mins = Math.floor(remainingSec / 60);
    const secs = remainingSec % 60;
    return mins > 0 ? `${mins}m ${String(secs).padStart(2, "0")}s` : `${secs}s`;
}

export function buildSplitApiUrl(suffix = "", baseUrl = REST_BASE): string {
    const normalizedBase = baseUrl.replace(/\/+$/, "");
    const normalizedSuffix = suffix.replace(/^\/+/, "");
    return normalizedSuffix
        ? `${normalizedBase}/api/v1/client/split/${normalizedSuffix}`
        : `${normalizedBase}/api/v1/client/split`;
}

async function requestSplit<T>(
    suffix: string,
    init?: RequestInit,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<T> {
    const response = await fetchFn(buildSplitApiUrl(suffix, baseUrl), init);
    if (!response.ok) {
        let detail = `HTTP ${response.status}`;
        try {
            const text = await response.text();
            if (text) {
                try {
                    const parsed = JSON.parse(text) as { reason?: string; error?: string; message?: string };
                    detail = parsed.reason || parsed.error || parsed.message || text;
                } catch {
                    detail = text;
                }
            }
        } catch {
            // Keep HTTP status detail
        }
        throw new Error(detail);
    }
    return await response.json() as T;
}

export async function getSplitStatus(
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitStatusSnapshot> {
    return requestSplit<SplitStatusSnapshot>("status", undefined, baseUrl, fetchFn);
}

export async function launchSplitClient(
    req: SplitLaunchRequest,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitStatusSnapshot> {
    return requestSplit<SplitStatusSnapshot>(
        "launch",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(req),
        },
        baseUrl,
        fetchFn,
    );
}

export async function updateSplitLayout(
    req: SplitLayoutUpdateRequest,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitStatusSnapshot> {
    return requestSplit<SplitStatusSnapshot>(
        "layout",
        {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(req),
        },
        baseUrl,
        fetchFn,
    );
}

export async function swapSplitFocus(
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitCommandResult> {
    return requestSplit<SplitCommandResult>(
        "swap-focus",
        { method: "POST" },
        baseUrl,
        fetchFn,
    );
}

export async function joinCurrentWorldOnSplit(
    openLocalLanIfSingleplayer = false,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitCommandResult> {
    return requestSplit<SplitCommandResult>(
        "join-current",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ openLocalLanIfSingleplayer }),
        },
        baseUrl,
        fetchFn,
    );
}

export async function vaultLoginOnSplit(
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitCommandResult> {
    return requestSplit<SplitCommandResult>(
        "vault-login",
        { method: "POST" },
        baseUrl,
        fetchFn,
    );
}

export async function sendSplitCommand(
    cmd: SplitPeerCommand,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitCommandResult> {
    return requestSplit<SplitCommandResult>(
        "command",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(cmd),
        },
        baseUrl,
        fetchFn,
    );
}

export async function createSplitPairCode(
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitStatusSnapshot> {
    return requestSplit<SplitStatusSnapshot>(
        "pair/create",
        { method: "POST" },
        baseUrl,
        fetchFn,
    );
}

export async function redeemSplitPairCode(
    primaryPort: number,
    code: string,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitCommandResult> {
    return requestSplit<SplitCommandResult>(
        "pair/redeem",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ primaryPort, code }),
        },
        baseUrl,
        fetchFn,
    );
}

export async function closeSplitClient(
    killProcess = true,
    baseUrl = REST_BASE,
    fetchFn: FetchLike = fetch,
): Promise<SplitStatusSnapshot> {
    return requestSplit<SplitStatusSnapshot>(
        "close",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ killProcess }),
        },
        baseUrl,
        fetchFn,
    );
}
