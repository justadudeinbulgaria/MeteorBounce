import {derived, type Readable, type Writable, writable} from "svelte/store";
import type {
    ChoiceSetting,
    ConfigurableSetting,
    Module,
    ModuleEngineId,
    ModuleSetting,
    TogglableSetting
} from "../../integration/types";
import {setItem} from "../../integration/persistent_storage";

export interface TDescription {
    description: string;
    anchor: "left" | "right",
    x: number;
    y: number;
}

export const os: Writable<string | null> = writable<string | null>(null);

export const description: Writable<TDescription | null> = writable(null);

/** True while an open module re-renders its settings after a change made elsewhere: no intro animation */
export const settingsRefreshing: Writable<boolean> = writable(false);

export const maxPanelZIndex: Writable<number> = writable(0);

export const highlightModuleName: Writable<string | null> = writable(null);

export interface JumpHighlightTarget {
    moduleName: string;
    settingName?: string;
    settingPath?: string[];
    nonce: number;
}

export const jumpHighlightTarget: Writable<JumpHighlightTarget | null> = writable(null);

let jumpHighlightNonce = 0;

export function triggerJumpHighlight(
    moduleName: string,
    settingName?: string,
    settingPath?: string[],
): JumpHighlightTarget {
    const nonce = ++jumpHighlightNonce;
    const target: JumpHighlightTarget = {
        moduleName,
        ...(settingName ? {settingName} : {}),
        ...(settingPath && settingPath.length > 0 ? {settingPath} : {}),
        nonce,
    };
    jumpHighlightTarget.set(target);
    highlightModuleName.set(moduleName);
    setTimeout(() => {
        jumpHighlightTarget.update(current => current?.nonce === nonce ? null : current);
    }, 1650);
    setTimeout(() => {
        highlightModuleName.update(current => current === moduleName ? null : current);
    }, 1650);
    return target;
}

let tabSwitchSuppressedUntil = 0;

export function suppressTabSwitch(durationMs = 250) {
    tabSwitchSuppressedUntil = Math.max(tabSwitchSuppressedUntil, Date.now() + durationMs);
}

export function isTabSwitchSuppressed(): boolean {
    return Date.now() < tabSwitchSuppressedUntil;
}

export function shouldExpandGroupForJump(
    target: JumpHighlightTarget | null,
    groupPath: string,
): boolean {
    if (!target || !target.settingPath || target.settingPath.length < 2) return false;
    const prefix = `clickgui.${target.moduleName}.`;
    if (!groupPath.startsWith(prefix)) return false;
    const relSegments = groupPath.slice(prefix.length).split(".");
    if (relSegments.length === 0 || relSegments.length >= target.settingPath.length) return false;
    return relSegments.every(
        (seg, index) => seg.toLowerCase() === target.settingPath![index].toLowerCase()
    );
}

export function normalizeSettingLabelText(text: string): string {
    return text.replace(/\s+/g, " ").trim().toLowerCase();
}

export function matchesSettingLabel(
    rawText: string,
    targetName: string,
    spacedTargetName?: string,
): boolean {
    const normalized = normalizeSettingLabelText(rawText);
    if (!normalized) return false;
    const candidates = [targetName.toLowerCase()];
    if (spacedTargetName) {
        const lowerSpaced = spacedTargetName.toLowerCase();
        if (lowerSpaced && lowerSpaced !== candidates[0]) {
            candidates.push(lowerSpaced);
        }
    }
    const stripped = normalized.split(" • ")[0].replace(/:$/, "").trim();
    return candidates.some(
        candidate =>
            normalized === candidate ||
            stripped === candidate ||
            normalized.startsWith(`${candidate} •`) ||
            normalized.startsWith(`${candidate}:`)
    );
}

export interface IndexedSettingEntry {
    moduleName: string;
    category: string;
    engine: ModuleEngineId;
    settingName: string;
    settingPath: string[];
    lowerLabel: string;
    compactLabel: string;
    lowerDescription: string;
}

const SKIPPED_SETTING_NAMES = new Set(["Bind", "Hidden"]);

export function extractSettingEntries(
    moduleName: string,
    category: string,
    engine: ModuleEngineId,
    configurable: ConfigurableSetting | undefined,
): IndexedSettingEntry[] {
    if (!configurable || !Array.isArray(configurable.value)) return [];
    const entries: IndexedSettingEntry[] = [];
    const seen = new Set<string>();

    function walk(values: ModuleSetting[], prefix: string[], depth: number) {
        if (depth > 4) return;
        for (const item of values) {
            if (!item || typeof item.name !== "string" || !item.name) continue;
            if (depth === 0 && SKIPPED_SETTING_NAMES.has(item.name)) continue;

            const path = [...prefix, item.name];
            const dedupeKey = path.join(" > ").toLowerCase();
            if (!seen.has(dedupeKey)) {
                seen.add(dedupeKey);
                const label = path.join(" ");
                entries.push({
                    moduleName,
                    category,
                    engine,
                    settingName: item.name,
                    settingPath: path,
                    lowerLabel: label.toLowerCase(),
                    compactLabel: label.toLowerCase().replaceAll(" ", ""),
                    lowerDescription: (item.description ?? "").toLowerCase(),
                });
            }

            if (item.valueType === "CONFIGURABLE" && Array.isArray((item as ConfigurableSetting).value)) {
                walk((item as ConfigurableSetting).value, path, depth + 1);
            } else if (item.valueType === "TOGGLEABLE" && Array.isArray((item as TogglableSetting).value)) {
                walk((item as TogglableSetting).value.slice(1), path, depth + 1);
            } else if (item.valueType === "CHOICE") {
                const choice = item as ChoiceSetting;
                if (choice.choices && typeof choice.choices === "object") {
                    const activeChoice = choice.active ? choice.choices[choice.active] : undefined;
                    if (activeChoice && Array.isArray(activeChoice.value)) {
                        walk(activeChoice.value as ModuleSetting[], path, depth + 1);
                    }
                }
            }
        }
    }

    walk(configurable.value, [], 0);
    return entries;
}

const indexedSettingCache = new Map<string, IndexedSettingEntry[]>();
export const settingSearchIndex: Writable<Map<string, IndexedSettingEntry[]>> = writable(new Map());

export function hasIndexedModuleSettings(moduleName: string): boolean {
    return indexedSettingCache.has(moduleName);
}

export function indexModuleSettings(
    moduleName: string,
    category: string,
    engine: ModuleEngineId,
    configurable: ConfigurableSetting | undefined,
): IndexedSettingEntry[] {
    const entries = extractSettingEntries(moduleName, category, engine, configurable);
    indexedSettingCache.set(moduleName, entries);
    settingSearchIndex.set(new Map(indexedSettingCache));
    return entries;
}

export function indexModuleSettingsBatch(
    items: Array<{
        moduleName: string;
        category: string;
        engine: ModuleEngineId;
        configurable: ConfigurableSetting | undefined;
    }>,
): void {
    if (items.length === 0) return;
    for (const item of items) {
        const entries = extractSettingEntries(
            item.moduleName,
            item.category,
            item.engine,
            item.configurable,
        );
        indexedSettingCache.set(item.moduleName, entries);
    }
    settingSearchIndex.set(new Map(indexedSettingCache));
}

export interface SliderStepOptions {
    current: number;
    min: number;
    max: number;
    baseStep: number;
    direction: -1 | 1;
    shiftKey?: boolean;
    altKey?: boolean;
    isInt?: boolean;
}

export function computeSteppedValue(opts: SliderStepOptions): number {
    const {
        current,
        min,
        max,
        baseStep,
        direction,
        shiftKey = false,
        altKey = false,
        isInt = false,
    } = opts;
    const safeBase = Number.isFinite(baseStep) && baseStep > 0 ? baseStep : (isInt ? 1 : 0.01);
    let delta: number;
    if (isInt) {
        if (shiftKey) {
            delta = Math.max(1, Math.round(safeBase * 10));
        } else if (altKey) {
            delta = Math.max(1, Math.floor(safeBase * 0.1));
        } else {
            delta = Math.max(1, Math.round(safeBase));
        }
    } else if (shiftKey) {
        delta = safeBase * 10;
    } else if (altKey) {
        delta = Math.max(0.0001, safeBase * 0.1);
    } else {
        delta = safeBase;
    }
    const clamped = Math.max(min, Math.min(max, current + direction * delta));
    return isInt ? Math.round(clamped) : parseFloat(clamped.toFixed(4));
}

export function computeSteppedRange(
    current: [number, number],
    handleIndex: 0 | 1,
    min: number,
    max: number,
    baseStep: number,
    direction: -1 | 1,
    shiftKey = false,
    altKey = false,
    isInt = false,
): [number, number] {
    const [from, to] = current;
    if (handleIndex === 0) {
        const nextFrom = computeSteppedValue({
            current: from,
            min,
            max: to,
            baseStep,
            direction,
            shiftKey,
            altKey,
            isInt,
        });
        return [nextFrom, to];
    }
    const nextTo = computeSteppedValue({
        current: to,
        min: from,
        max,
        baseStep,
        direction,
        shiftKey,
        altKey,
        isInt,
    });
    return [from, nextTo];
}

export const scaleFactor: Writable<number> = writable(2);

const windowSize = writable({width: window.innerWidth, height: window.innerHeight});
window.addEventListener("resize", () => windowSize.set({width: window.innerWidth, height: window.innerHeight}));

/**
 * The visible area in the ClickGUI's layout units (the content is scaled by scaleFactor / 2).
 * Changes with the window size and the GUI scale; panels keep themselves inside it.
 */
export const layoutSize: Readable<{ width: number, height: number }> = derived(
    [windowSize, scaleFactor],
    ([$size, $scale]) => ({width: $size.width * 2 / $scale, height: $size.height * 2 / $scale}),
);

export const showGrid: Writable<boolean> = writable(false);

export const snappingEnabled: Writable<boolean> = writable(true);

export const gridSize: Writable<number> = writable(10);

export const darken = writable(true);

export type EngineFilter = "all" | ModuleEngineId;

/** Module name → engine, from the module list; Interconnect members look their engine up here */
export const moduleEngines: Writable<Map<string, ModuleEngineId>> = writable(new Map());

export function rememberEngines(modules: Module[]) {
    moduleEngines.set(new Map(modules.map(m => [m.name, m.engine])));
}

/** The engine whose panels a module sits in: CevAPI hacks are Wurst's, ThunderHack and Anubis ports LiquidBounce's */
export function baseEngine(engine: ModuleEngineId): "lb" | "meteor" | "wurst" {
    if (engine === "cev") return "wurst";
    if (engine === "thunder") return "lb";
    if (engine === "anubis") return "lb";
    return engine;
}

/** LiquidBounce includes the ThunderHack and Anubis ports and Wurst the CevAPI hacks; CEV, Thunder, and Anubis are just those */
export function matchesEngineFilter(engine: ModuleEngineId | undefined, filter: EngineFilter): boolean {
    if (filter === "all") return true;
    if (!engine) return false;
    return filter === engine || (filter === "lb" || filter === "wurst") && baseEngine(engine) === filter;
}

export const engineFilter: Writable<EngineFilter> = writable(
    (localStorage.getItem("clickgui.engineFilter") as EngineFilter | null) ?? "all"
);

/**
 * Bumped by the "Arrange" action; every visible panel re-tiles itself when it changes.
 */
export const arrangeRequest: Writable<number> = writable(0);

/** The keyboard shortcuts overlay is open */
export const shortcutsOpen: Writable<boolean> = writable(false);

/** The Anti-Cheat identification & adaptation modal is open */
export const antiCheatPanelOpen: Writable<boolean> = writable(false);

/** The Configs preset popover/modal is open */
export const configsPanelOpen: Writable<boolean> = writable(false);

/** The Quick Setup / Auto-Configurator modal is open */
export const autoConfigPanelOpen: Writable<boolean> = writable(false);

/** Show only modules that are on (toolbar toggle) */
export const enabledOnly: Writable<boolean> = writable(localStorage.getItem("clickgui.enabledOnly") === "true");

export async function setEnabledOnly(value: boolean) {
    enabledOnly.set(value);
    await setItem("clickgui.enabledOnly", String(value));
}

/** Everyday Simple View: hides duplicate/niche modules unless enabled or favourited */
export const simpleView: Writable<boolean> = writable(localStorage.getItem("clickgui.simpleView") === "true");

export async function setSimpleView(value: boolean) {
    simpleView.set(value);
    await setItem("clickgui.simpleView", String(value));
}

/** The panel that lists starred modules */
export const FAVOURITES_CATEGORY = "Favourites";

function storedFavourites(): Set<string> {
    try {
        return new Set(JSON.parse(localStorage.getItem("clickgui.favourites") ?? "[]"));
    } catch {
        return new Set();
    }
}

/** Starred module names */
export const favourites: Writable<Set<string>> = writable(storedFavourites());

/** Re-reads the stored favourites (persistent storage can arrive after this module loaded) */
export function reloadFavourites() {
    favourites.set(storedFavourites());
}

export async function toggleFavourite(name: string) {
    let next: Set<string> = new Set();
    favourites.update(current => {
        next = new Set(current);
        if (!next.delete(name)) next.add(name);
        return next;
    });
    await setItem("clickgui.favourites", JSON.stringify([...next]));
}

export function categoryEngine(category: string): "lb" | "meteor" | "wurst" {
    if (category.includes("- Meteor")) return "meteor";
    if (category.includes("- Wurst")) return "wurst";
    return "lb";
}

import { getInterconnectFamilies, type InterconnectFamily } from "../../integration/rest";

export const interconnectFamilies: Writable<InterconnectFamily[]> = writable<InterconnectFamily[]>([]);
export const interconnectFamilyMap: Writable<Map<string, InterconnectFamily>> = writable(new Map());

let familiesRequest: Promise<InterconnectFamily[]> | null = null;
let familiesStale = false;

/**
 * Reloads the Interconnect families. A call during a running refresh waits for it and then loads
 * once more, so changes made meanwhile are never lost.
 */
export function refreshInterconnectFamilies(): Promise<InterconnectFamily[]> {
    if (familiesRequest) {
        familiesStale = true;
        return familiesRequest;
    }
    familiesRequest = loadInterconnectFamilies().finally(() => {
        familiesRequest = null;
        if (familiesStale) {
            familiesStale = false;
            refreshInterconnectFamilies();
        }
    });
    return familiesRequest;
}

async function loadInterconnectFamilies(): Promise<InterconnectFamily[]> {
    const families = await getInterconnectFamilies();
    interconnectFamilies.set(families);
    const map = new Map<string, InterconnectFamily>();
    for (const fam of families) {
        for (const member of fam.members) {
            map.set(member.name.toLowerCase(), fam);
        }
    }
    interconnectFamilyMap.set(map);
    return families;
}

export function updateInterconnectModuleState(moduleName: string, enabled: boolean) {
    interconnectFamilies.update(families => {
        let changed = false;
        for (const fam of families) {
            const member = fam.members.find(m => m.name.toLowerCase() === moduleName.toLowerCase());
            if (member && member.enabled !== enabled) {
                member.enabled = enabled;
                changed = true;
                fam.activeCount = fam.members.filter(m => m.enabled).length;
                fam.activeMembers = fam.members.filter(m => m.enabled).map(m => m.name);
            }
        }
        if (changed) {
            const map = new Map<string, InterconnectFamily>();
            for (const fam of families) {
                for (const member of fam.members) {
                    map.set(member.name.toLowerCase(), fam);
                }
            }
            interconnectFamilyMap.set(map);
            return [...families];
        }
        return families;
    });
}
