/**
 * Smart Automation: the state the Smart tab shows and the /api/v1/client/smart/automation endpoint.
 * The field names are the JSON contract of the client's SmartAutomationView.
 */
import {REST_BASE} from "./host";

const ENDPOINT = `${REST_BASE}/api/v1/client/smart/automation`;

export type SmartKind = "ACTION" | "ALERT" | "VISUAL";
export type SmartRisk = "SAFE" | "HURT" | "FLAG";
export type SmartFeatureState = "OFF" | "ACTIVE" | "WAITING" | "BLOCKED_UNSAFE" | "PAUSED";

export interface SmartFeatureView {
    id: string;
    name: string;
    kind: SmartKind;
    risk: SmartRisk;
    situations: string;
    enabled: boolean;
    state: SmartFeatureState;
    /**
     * Set by the client while the master is off on a feature that is not SAFE: it cannot be switched
     * on from the tab or by PUT (the client answers 400), only off.
     */
    locked: boolean;
}

/**
 * [at] is the wall-clock time in milliseconds at which the action first happened, [lastAt] its
 * latest repeat in steps of ten seconds (never before [at]).
 */
export interface SmartActionView {
    seq: number;
    feature: string;
    text: string;
    at: number;
    lastAt: number;
}

/** [pauseKey] is empty while no key is bound; [activity] and [danger] are enum constant names. */
export interface SmartAutomationState {
    master: boolean;
    allowUnsafe: boolean;
    paused: boolean;
    showActions: boolean;
    pauseKey: string;
    activity: string;
    danger: string;
    features: SmartFeatureView[];
    heldBack: string[];
    actions: SmartActionView[];
}

/**
 * Fields left out stay as they are. The client applies an update whole or not at all; it refuses one
 * that switches a locked feature on unless the same update turns the master on.
 */
export interface SmartAutomationUpdate {
    master?: boolean;
    allowUnsafe?: boolean;
    showActions?: boolean;
    paused?: boolean;
    features?: Record<string, boolean>;
}

export interface SmartAutomationEvent {
    state: SmartAutomationState;
}

export async function getSmartAutomation(): Promise<SmartAutomationState | null> {
    try {
        const response = await fetch(ENDPOINT);
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

/** Returns the state after the update, or null when the client refused it or did not answer. */
export async function putSmartAutomation(update: SmartAutomationUpdate): Promise<SmartAutomationState | null> {
    try {
        const response = await fetch(ENDPOINT, {
            method: "PUT",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify(update)
        });
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

export interface SmartFeatureGroup {
    kind: SmartKind;
    title: string;
    features: SmartFeatureView[];
}

const GROUP_TITLES: [SmartKind, string][] = [["ACTION", "Actions"], ["ALERT", "Alerts"], ["VISUAL", "Visuals"]];

/** The tab's sections in their fixed order, each keeping the client's feature order; empty ones are left out. */
export function groupSmartFeatures(features: SmartFeatureView[]): SmartFeatureGroup[] {
    return GROUP_TITLES
        .map(([kind, title]) => ({kind, title, features: features.filter(f => f.kind === kind)}))
        .filter(group => group.features.length > 0);
}

const STATE_LABELS: Record<SmartFeatureState, string> = {
    ACTIVE: "active now",
    WAITING: "waiting for its situation",
    BLOCKED_UNSAFE: "blocked by Unsafe",
    PAUSED: "paused",
    OFF: "off"
};

export function smartStateLabel(state: SmartFeatureState): string {
    return STATE_LABELS[state] ?? "off";
}

/** The badge text of a risky feature; a safe one has none. */
export function smartRiskLabel(risk: SmartRisk): string | null {
    switch (risk) {
        case "HURT":
            return "can hurt you";
        case "FLAG":
            return "often flagged";
        default:
            return null;
    }
}

/** Whether the row's switch is disabled: a locked feature that is off. One that is on can still go off. */
export function smartSwitchLocked(feature: SmartFeatureView, on: boolean): boolean {
    return !!feature.locked && !on;
}

// The lava-walk link is read only while the master is on: with it off this switch changes nothing
const MASTER_ONLY_NOTES: Record<string, string> = {
    lavaWalkLink: "Applies only while the master is on. With the master off, Baritone follows the water-walk " +
        "module's lava option."
};

/** The line under a locked row saying why, or null on a row that is not locked. */
export function smartLockNote(feature: SmartFeatureView, on: boolean): string | null {
    if (!feature.locked) return null;
    const masterOnly = MASTER_ONLY_NOTES[feature.id];
    if (masterOnly) return masterOnly;
    return on ? "On without the Unsafe gate. Once off, it stays locked until the master is on."
        : "Turn the master on to use this.";
}

/** The line under the Activity Profiles row naming the modules Unsafe keeps it from switching on. */
export function heldBackNote(feature: SmartFeatureView, heldBack: string[]): string | null {
    return feature.id === "activityProfiles" && heldBack.length > 0 ? `Held back: ${heldBack.join(", ")}` : null;
}

/** The time an action is listed and sorted by: its latest repeat. */
export function smartActionTime(action: SmartActionView): number {
    return action.lastAt ?? action.at;
}

/** Latest repeat first, as on the HUD card; the newer entry first where two share a time. */
export function newestSmartActions(actions: SmartActionView[]): SmartActionView[] {
    return [...actions].sort((a, b) => smartActionTime(b) - smartActionTime(a) || b.seq - a.seq);
}

/** "COMBAT" as "Combat". */
export function smartWord(constant: string): string {
    return constant.charAt(0) + constant.slice(1).toLowerCase();
}
