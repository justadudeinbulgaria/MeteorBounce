import {derived, type Readable, type Writable, writable} from "svelte/store";
import type {Module, ModuleEngineId} from "../../integration/types";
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

/** Show only modules that are on (toolbar toggle) */
export const enabledOnly: Writable<boolean> = writable(localStorage.getItem("clickgui.enabledOnly") === "true");

export async function setEnabledOnly(value: boolean) {
    enabledOnly.set(value);
    await setItem("clickgui.enabledOnly", String(value));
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
