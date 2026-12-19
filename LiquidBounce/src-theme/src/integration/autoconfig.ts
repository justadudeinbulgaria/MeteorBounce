import type {Module} from "./types";

function resolveDefaultBase(): string {
    if (typeof window === "undefined") {
        return "/api/v1/client/autoconfig";
    }
    const hash = window.location.hash ?? "";
    const queryIdx = hash.indexOf("?");
    const params = queryIdx >= 0 ? new URLSearchParams(hash.slice(queryIdx + 1)) : null;
    const portParam = params?.get("port");
    const origin = portParam ? `http://localhost:${portParam}` : window.location.origin;
    return `${origin}/api/v1/client/autoconfig`;
}

export interface AutoConfigProfileSummary {
    id: string;
    title: string;
    badge: string;
    summary: string;
    bestFor: string;
    honestyNote: string;
    humanRotations: boolean;
    modulesToEnable: string[];
    modulesToDisable: string[];
}

export interface AutoConfigRecommendation {
    profileId: string;
    title: string;
    badge: string;
    reason: string;
    honestyNote: string;
    advisories: string[];
}

export interface AutoConfigConflictItem {
    resource: string;
    resourceLabel: string;
    effect: string;
    suggestedKeep: string;
    modules: string[];
}

export interface AutoConfigKeybindConflict {
    key: string;
    togglesTwice: boolean;
    bindings: string[];
}

export interface AutoConfigState {
    contextSummary: string;
    activeProfileId: string | null;
    canUndo: boolean;
    recommendation: AutoConfigRecommendation;
    profiles: AutoConfigProfileSummary[];
    conflicts: AutoConfigConflictItem[];
    keybindConflicts: AutoConfigKeybindConflict[];
}

export interface AutoConfigApplyResponse {
    applied: boolean;
    profileId: string;
    enabledCount: number;
    disabledCount: number;
    canUndo: boolean;
    message: string;
    state: AutoConfigState;
}

export interface AutoConfigUndoResponse {
    restored: boolean;
    restoredModuleCount: number;
    message: string;
    state: AutoConfigState;
}

export interface ResolveConflictResponse {
    resolved: boolean;
    clearedMeteorKeybinds: number;
    keptModules: string[];
    disabledModules: string[];
    message: string;
    state: AutoConfigState;
}

const SIMPLE_VIEW_CORE_MODULES = new Set([
    "hud",
    "fullbright",
    "zoom",
    "sprint",
    "autosprint",
    "autotool",
    "nofall",
    "autoarmor",
    "autototem",
    "autoinvtotem",
    "killaura",
    "velocity",
    "criticals",
    "esp",
    "storageesp",
    "nametags",
    "tracers",
    "freelook",
    "smartutility",
    "smartvisuals",
    "smartprofiles",
    "smartautomation",
    "enchantpredictor",
    "goalplanner",
    "opsec",
    "protocolcompatguard",
    "protocolautoadapter",
    "baritone",
    "veinminer",
    "fastplace",
    "fastbreak",
    "scaffold",
    "safewalk",
    "autoreconnect",
    "bettertab",
    "freecam",
    "antiblind",
    "nobob",
    "autorespawn",
    "cheststealer",
    "inventorymove",
    "antitrap",
    "shieldbreaker",
    "netheritefinder",
    "spawnernametags",
    "primechunkfinder",
    "thundercrystal",
    "holesnap",
]);

function normalizeModuleKey(name: string): string {
    return name
        .replace(/ - (Meteor|Wurst|Script)$/i, "")
        .replace(/[^a-zA-Z0-9]/g, "")
        .toLowerCase();
}

export function isSimpleViewModule(module: Pick<Module, "name" | "enabled">, favourites: Set<string>): boolean {
    if (module.enabled || favourites.has(module.name)) {
        return true;
    }
    if (/\s-\s(Meteor|Wurst)$/i.test(module.name)) {
        return false;
    }
    return SIMPLE_VIEW_CORE_MODULES.has(normalizeModuleKey(module.name));
}

export function filterModulesForSimpleView<T extends Pick<Module, "name" | "enabled">>(
    modules: T[],
    simpleView: boolean,
    favourites: Set<string>,
): T[] {
    if (!simpleView) {
        return modules;
    }
    return modules.filter((mod) => isSimpleViewModule(mod, favourites));
}

export function formatAutoConfigChipLabel(state: AutoConfigState | null): string {
    if (!state) return "Quick Setup";
    const totalConflicts = state.conflicts.length + state.keybindConflicts.filter((k) => k.togglesTwice).length;
    if (totalConflicts > 0) {
        return `Setup · ${totalConflicts} fix`;
    }
    const active = state.profiles.find((p) => p.id === state.activeProfileId);
    if (active) {
        return `Setup · ${active.badge}`;
    }
    return "Quick Setup";
}

export async function getAutoConfigState(baseUrl = resolveDefaultBase()): Promise<AutoConfigState | null> {
    try {
        const res = await fetch(baseUrl);
        if (!res.ok) return null;
        return await res.json();
    } catch {
        return null;
    }
}

export async function applyAutoConfigProfile(
    profileId: string = "recommended",
    baseUrl = resolveDefaultBase(),
): Promise<AutoConfigApplyResponse | null> {
    try {
        const res = await fetch(`${baseUrl}/apply`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({profileId}),
        });
        if (!res.ok) return null;
        return await res.json();
    } catch {
        return null;
    }
}

export async function undoAutoConfig(baseUrl = resolveDefaultBase()): Promise<AutoConfigUndoResponse | null> {
    try {
        const res = await fetch(`${baseUrl}/undo`, {
            method: "POST",
        });
        if (!res.ok) return null;
        return await res.json();
    } catch {
        return null;
    }
}

export async function resolveConflict(
    options: { resource?: string; keepModule?: string; all?: boolean } = {all: true},
    baseUrl = resolveDefaultBase(),
): Promise<ResolveConflictResponse | null> {
    try {
        const res = await fetch(`${baseUrl}/resolve-conflict`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify(options),
        });
        if (!res.ok) return null;
        return await res.json();
    } catch {
        return null;
    }
}
