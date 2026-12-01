/**
 * Baritone (bundled pathfinding bot): status types and the /api/v1/client/baritone endpoints.
 */
import {REST_BASE} from "./host";

const BASE = `${REST_BASE}/api/v1/client/baritone`;

export interface BaritoneQueue {
    tasks: string[];
    current?: number | null;
    failurePolicy: "STOP" | "SKIP";
}

export interface BaritoneStatus {
    available: boolean;
    unavailableReason?: string | null;
    source: "BUNDLED" | "STANDALONE" | "NONE";
    process: string;
    processLabel: string;
    headline: string;
    detail?: string | null;
    goalText?: string | null;
    goal?: { x: number, y: number, z: number } | null;
    distance?: number | null;
    etaTicks?: number | null;
    eta?: string | null;
    progressDone?: number | null;
    progressTotal?: number | null;
    pausedBy: string[];
    lastFailure?: string | null;
    owner?: string | null;
    pathLength?: number | null;
    queue: BaritoneQueue;
}

export interface BaritoneStatusEvent {
    status: BaritoneStatus;
}

export interface BaritoneCommandResult {
    success: boolean;
    error?: string | null;
    status: BaritoneStatus;
}

export interface BaritonePlayer {
    name: string;
    distance: number;
}

export interface BaritoneWaypoint {
    name: string;
    x: number;
    y: number;
    z: number;
}

export function isActive(status: BaritoneStatus | null): boolean {
    return !!status && status.available && status.process !== "IDLE";
}

export async function getBaritoneStatus(): Promise<BaritoneStatus | null> {
    try {
        const response = await fetch(`${BASE}/status`);
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

/** Runs a `.baritone` subcommand, such as "goto 0 64 0" or "mine diamond_ore 8". */
export async function baritoneCommand(command: string): Promise<BaritoneCommandResult | null> {
    try {
        const response = await fetch(`${BASE}/command`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({command})
        });
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

export interface CruiseCounters {
    rockets: number;
    replans: number;
    blocksBroken: number;
    blocksPlaced: number;
    lagbacks: number;
    groundContacts: number;
}

/** One trip, which may span chained tasks. Distances in blocks, speeds in blocks per second. */
export interface CruiseTrip {
    cruisedMs: number;
    pausedMs: number;
    travelled: number;
    speed: number;
    averageSpeed: number;
    remaining?: number | null;
    timeLeftSeconds?: number | null;
    progress?: number | null;
    pauses: number;
    counters: CruiseCounters;
}

export type CruisePhase = "OFF" | "ENGAGED" | "HOLDING" | "PAUSED" | "LANDING" | "STOPPED";

/** The cruise as GET /baritone/cruise serves it: the Kotlin `CruiseView`. */
export interface CruiseView {
    enabled: boolean;
    engaged: boolean;
    phase: CruisePhase;
    blockedBy?: string | null;
    driver?: string | null;
    status?: string | null;
    destination?: string | null;
    pauseReason?: string | null;
    trip?: CruiseTrip | null;
    stats: string;
    nearestThreat?: string | null;
    hint?: string | null;
    cameraYaw: number;
    cameraPitch: number;
    bodyYaw: number;
    bodyPitch: number;
    renderYaw: number;
    renderPitch: number;
    perspective: string;
}

/** A cruise that Disengage can still end: one that has not ended already. */
export function canDisengage(cruise: CruiseView | null): boolean {
    return !!cruise && cruise.phase !== "OFF" && cruise.phase !== "STOPPED";
}

export async function getCruise(): Promise<CruiseView | null> {
    try {
        const response = await fetch(`${BASE}/cruise`);
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

/** What the Disengage key does: ends the cruise and its task. Answers with the view after it. */
export async function cruiseDisengage(): Promise<CruiseView | null> {
    try {
        const response = await fetch(`${BASE}/cruise/disengage`, {method: "POST"});
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

export type QueueAction =
    | { action: "add", command: string }
    | { action: "remove", index: number }
    | { action: "move", from: number, to: number }
    | { action: "clear" | "start" | "stop" };

export async function baritoneQueue(action: QueueAction): Promise<BaritoneQueue | null> {
    try {
        const response = await fetch(`${BASE}/queue`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify(action)
        });
        return response.ok ? await response.json() : null;
    } catch {
        return null;
    }
}

async function getList<T>(path: string): Promise<T[]> {
    try {
        const response = await fetch(`${BASE}/${path}`);
        return response.ok ? await response.json() : [];
    } catch {
        return [];
    }
}

export const searchBlocks = (query: string) => getList<string>(`blocks?query=${encodeURIComponent(query)}`);
export const getNearbyPlayers = () => getList<BaritonePlayer>("players");
export const getWaypoints = () => getList<BaritoneWaypoint>("waypoints");
export const getSchematics = () => getList<string>("schematics");

/** Any Baritone setting and its value (set with the `set` subcommand) */
export interface BaritoneSettingValue {
    name: string;
    value: string | null;
}

export const searchSettings = (query: string) => getList<BaritoneSettingValue>(`settings?query=${encodeURIComponent(query)}`);
