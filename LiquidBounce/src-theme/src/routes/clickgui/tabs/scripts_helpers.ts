import { REST_BASE } from "../../../integration/host";

export type ScriptState = "LOADED" | "DISABLED" | "ERROR";

export interface ScriptInfo {
    name: string;
    fileName: string;
    path: string;
    state: ScriptState;
    moduleNames: string[];
    commandNames: string[];
    error: string | null;
    lastLoadedAtMs: number;
}

export interface ScriptManagerSnapshot {
    scriptsDir: string;
    watchActive: boolean;
    scripts: ScriptInfo[];
}

export interface ScriptsSummary {
    total: number;
    loaded: number;
    disabled: number;
    error: number;
    totalModules: number;
    totalCommands: number;
}

export interface ScriptBadgeMeta {
    label: ScriptState;
    tone: "emerald" | "amber" | "rose";
}

export type FetchLike = (input: string, init?: RequestInit) => Promise<Response>;

const VALID_STATES: ReadonlySet<ScriptState> = new Set(["LOADED", "DISABLED", "ERROR"]);

const STATE_SORT_ORDER: Record<ScriptState, number> = {
    ERROR: 0,
    LOADED: 1,
    DISABLED: 2,
};

export function buildScriptsApiUrl(pathSuffix = "", baseUrl: string = REST_BASE): string {
    const trimmedBase = baseUrl.replace(/\/+$/, "");
    const normalizedSuffix = pathSuffix.length === 0
        ? ""
        : pathSuffix.startsWith("/") ? pathSuffix : `/${pathSuffix}`;
    return `${trimmedBase}/api/v1/client/scripts${normalizedSuffix}`;
}

export function normalizeScriptInfo(raw: unknown): ScriptInfo {
    const obj = (raw && typeof raw === "object") ? (raw as Record<string, unknown>) : {};
    const rawState = typeof obj.state === "string" ? obj.state.toUpperCase() : "ERROR";
    const state: ScriptState = VALID_STATES.has(rawState as ScriptState)
        ? (rawState as ScriptState)
        : "ERROR";
    const moduleNames = Array.isArray(obj.moduleNames)
        ? obj.moduleNames.filter((item): item is string => typeof item === "string" && item.length > 0)
        : [];
    const commandNames = Array.isArray(obj.commandNames)
        ? obj.commandNames.filter((item): item is string => typeof item === "string" && item.length > 0)
        : [];
    const error = typeof obj.error === "string" && obj.error.trim().length > 0 ? obj.error : null;
    const lastLoadedAtMs = typeof obj.lastLoadedAtMs === "number" && Number.isFinite(obj.lastLoadedAtMs)
        ? obj.lastLoadedAtMs
        : 0;

    return {
        name: typeof obj.name === "string" ? obj.name : "unknown",
        fileName: typeof obj.fileName === "string" ? obj.fileName : "unknown.js",
        path: typeof obj.path === "string" ? obj.path : "",
        state,
        moduleNames,
        commandNames,
        error,
        lastLoadedAtMs,
    };
}

export function normalizeScriptSnapshot(raw: unknown): ScriptManagerSnapshot {
    const obj = (raw && typeof raw === "object") ? (raw as Record<string, unknown>) : {};
    const scripts = Array.isArray(obj.scripts)
        ? obj.scripts.map((entry) => normalizeScriptInfo(entry))
        : [];

    return {
        scriptsDir: typeof obj.scriptsDir === "string" ? obj.scriptsDir : "",
        watchActive: obj.watchActive === true,
        scripts,
    };
}

export function summarizeScripts(snapshot: ScriptManagerSnapshot | null): ScriptsSummary {
    const list = snapshot?.scripts ?? [];
    let loaded = 0;
    let disabled = 0;
    let error = 0;
    let totalModules = 0;
    let totalCommands = 0;

    for (const item of list) {
        if (item.state === "LOADED") {
            loaded += 1;
        } else if (item.state === "DISABLED") {
            disabled += 1;
        } else {
            error += 1;
        }
        totalModules += item.moduleNames.length;
        totalCommands += item.commandNames.length;
    }

    return {
        total: list.length,
        loaded,
        disabled,
        error,
        totalModules,
        totalCommands,
    };
}

export function getScriptBadgeMeta(state: ScriptState): ScriptBadgeMeta {
    switch (state) {
        case "LOADED":
            return { label: "LOADED", tone: "emerald" };
        case "DISABLED":
            return { label: "DISABLED", tone: "amber" };
        case "ERROR":
            return { label: "ERROR", tone: "rose" };
    }
}

export function isScriptEnabledState(state: ScriptState): boolean {
    return state !== "DISABLED";
}

export function sortScriptsForDisplay(scripts: ReadonlyArray<ScriptInfo>): ScriptInfo[] {
    return [...scripts].sort((a, b) => {
        const orderDiff = STATE_SORT_ORDER[a.state] - STATE_SORT_ORDER[b.state];
        if (orderDiff !== 0) return orderDiff;
        return a.fileName.localeCompare(b.fileName, undefined, { sensitivity: "base" });
    });
}

export function formatScriptDirectory(scriptsDir: string, maxLength = 54): string {
    const trimmed = scriptsDir.trim();
    if (trimmed.length === 0) return "scripts/";
    if (trimmed.length <= maxLength) return trimmed;
    return `...${trimmed.slice(-(maxLength - 3))}`;
}

export function formatScriptLoadedAt(timestampMs: number): string {
    if (!Number.isFinite(timestampMs) || timestampMs <= 0) return "Not loaded";
    try {
        return new Date(timestampMs).toLocaleTimeString([], {
            hour12: false,
            hour: "2-digit",
            minute: "2-digit",
            second: "2-digit",
        });
    } catch {
        return "--:--:--";
    }
}

async function parseSnapshotResponse(response: Response, fallbackError: string): Promise<ScriptManagerSnapshot> {
    if (!response.ok) {
        const text = await response.text().catch(() => "");
        const message = text.trim().length > 0 ? text.trim() : `${fallbackError} (HTTP ${response.status})`;
        throw new Error(message);
    }
    const payload = await response.json();
    return normalizeScriptSnapshot(payload);
}

export async function getScriptsSnapshot(
    baseUrl: string = REST_BASE,
    fetchImpl: FetchLike = fetch,
): Promise<ScriptManagerSnapshot> {
    const response = await fetchImpl(buildScriptsApiUrl("", baseUrl));
    return parseSnapshotResponse(response, "Unable to load scripts status");
}

export async function reloadAllScripts(
    baseUrl: string = REST_BASE,
    fetchImpl: FetchLike = fetch,
): Promise<ScriptManagerSnapshot> {
    const response = await fetchImpl(buildScriptsApiUrl("/reload", baseUrl), {
        method: "POST",
    });
    return parseSnapshotResponse(response, "Failed to reload scripts");
}

export async function toggleScriptEnabled(
    name: string,
    enabled: boolean,
    baseUrl: string = REST_BASE,
    fetchImpl: FetchLike = fetch,
): Promise<ScriptManagerSnapshot> {
    const response = await fetchImpl(buildScriptsApiUrl("/toggle", baseUrl), {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
        },
        body: JSON.stringify({ name, enabled }),
    });
    return parseSnapshotResponse(response, `Failed to ${enabled ? "enable" : "disable"} script`);
}

export async function createStarterScript(
    name?: string,
    baseUrl: string = REST_BASE,
    fetchImpl: FetchLike = fetch,
): Promise<ScriptManagerSnapshot> {
    const hasCustomName = typeof name === "string" && name.trim().length > 0;
    const init: RequestInit = hasCustomName
        ? {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ name: name.trim() }),
        }
        : { method: "POST" };
    const response = await fetchImpl(buildScriptsApiUrl("/example", baseUrl), init);
    return parseSnapshotResponse(response, "Failed to create starter script");
}
