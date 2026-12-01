/**
 * Baritone rules (profiles, zones, evaluation, triggers, module links, leave log): types matching
 * the client's RuleCodec and the /api/v1/client/baritone rules endpoints.
 */
import {REST_BASE} from "./host";

const BASE = `${REST_BASE}/api/v1/client/baritone`;

export type ZoneMode = "AVOID" | "FORBID";
export type Severity = "LOW" | "MEDIUM" | "HIGH";
export const FORBID_COST = 1_000_000;
export const SEVERITY_COST: Record<Severity, number> = {LOW: 4, MEDIUM: 20, HIGH: FORBID_COST};

export interface Zone {
    id: string;
    name: string;
    dimension: string;
    shape: "BOX" | "SPHERE";
    minX: number; minY: number; minZ: number;
    maxX: number; maxY: number; maxZ: number;
    radius: number;
    mode: ZoneMode;
    cost: number;
    source: "USER" | "EVALUATED";
    severity?: Severity | null;
    enabled: boolean;
}

export interface KeepAway { block: string; radius: number; cost: number; }
export interface BlockRules { neverBreak: string[]; neverBuildWith: string[]; keepAway: KeepAway[]; }
export interface EntityAvoidance { enabled: boolean; radius: number; cost: number; }

/** A trigger condition; `type` is the client's class name in lowerCamelCase */
export type Condition = { type: string, [field: string]: unknown };
export type Action = { type: string, [field: string]: unknown };

export interface Trigger {
    name: string;
    condition: Condition;
    actions: Action[];
    enabled: boolean;
    cooldownMs: number;
    builtIn: boolean;
}

export interface RuleSet {
    zones: Zone[];
    blocks: BlockRules;
    players: EntityAvoidance;
    mobs: EntityAvoidance;
    triggers: Trigger[];
}

export interface Profile { name: string; builtIn: boolean; rules: RuleSet; }

export interface LeaveRecord {
    timeMs: number;
    reason: string;
    details: string[];
    players: { name: string, threat: number }[];
    health: number;
    totems: number;
    position: string;
    dimension: string;
    task: string | null;
}

export interface RulesState {
    profiles: Profile[];
    active: string;
    perDimension: Record<string, string>;
    dismissed: string[];
    leaveLog: LeaveRecord[];
}

export interface FoundZone {
    key: string;
    group: string;
    kind: string;
    severity: Severity | null;
    reason: string;
    zone: Zone;
}

export interface ZonesView {
    scanning: boolean;
    rating: number | null;
    breakdown: Record<string, number>;
    found: FoundZone[];
    own: Zone[];
}

export interface Fired { trigger: string; why: string; actions: string[]; }

export interface Adjustment { setting: string; value: string; because: string; current: string | null; }

export interface Awareness {
    adjustments: Adjustment[];
    links: string[];
    suspended: string[];
    autoHighLoad: boolean;
    dimension: string;
    highDanger: boolean;
    lowTps: boolean;
}

export interface MapView {
    player: { x: number, y: number, z: number } | null;
    players: { name: string, x: number, z: number, friend: boolean }[];
    path: { x: number, z: number }[];
    dimension: string;
}

export const DIMENSIONS: Record<string, string> = {
    "minecraft:overworld": "Overworld",
    "minecraft:the_nether": "Nether",
    "minecraft:the_end": "End",
};

async function getJson<T>(path: string, fallback: T): Promise<T> {
    try {
        const response = await fetch(`${BASE}/${path}`);
        return response.ok ? await response.json() : fallback;
    } catch {
        return fallback;
    }
}

async function send(method: string, path: string, body?: unknown): Promise<{ ok: boolean, error: string | null }> {
    try {
        const response = await fetch(`${BASE}/${path}`, {
            method,
            headers: {"Content-Type": "application/json"},
            body: body === undefined ? undefined : JSON.stringify(body)
        });
        if (response.ok) return {ok: true, error: null};
        const text = await response.text();
        let error = text;
        try {
            error = JSON.parse(text).reason ?? JSON.parse(text).error ?? text;
        } catch {
            // plain text reason
        }
        return {ok: false, error: error || `HTTP ${response.status}`};
    } catch (e) {
        return {ok: false, error: String(e)};
    }
}

/** The rules revision this page last read or wrote; a save over newer changes made in game is refused */
let rulesRevision: string | null = null;

export async function getRules(): Promise<RulesState | null> {
    try {
        const response = await fetch(`${BASE}/rules`);
        if (!response.ok) return null;
        rulesRevision = response.headers.get("X-Rules-Revision");
        return await response.json();
    } catch {
        return null;
    }
}

/** Saves the whole rules state; `conflict` when they changed in game since this page read them */
export async function putRules(state: RulesState): Promise<{ ok: boolean, error: string | null, conflict: boolean }> {
    try {
        const headers: Record<string, string> = {"Content-Type": "application/json"};
        if (rulesRevision) headers["If-Match"] = rulesRevision;
        const response = await fetch(`${BASE}/rules`, {method: "PUT", headers, body: JSON.stringify(state)});
        if (response.ok) {
            rulesRevision = response.headers.get("X-Rules-Revision");
            return {ok: true, error: null, conflict: false};
        }
        const body = await response.json().catch(() => ({}));
        return {ok: false, error: body.reason ?? `HTTP ${response.status}`, conflict: response.status === 409};
    } catch (e) {
        return {ok: false, error: String(e), conflict: false};
    }
}
export const startEvaluation = (radius?: number) => send("POST", "evaluate", radius ? {radius} : {});
export const getZones = () => getJson<ZonesView | null>("zones", null);
export const zoneAction = (action: "keep" | "dismiss", key: string) => send("POST", `zones/${action}`, {key});
export const testRules = () => getJson<Fired[]>("rules/test", []);
export const getRecentFirings = () => getJson<Fired[]>("rules/recent", []);
export const getAwareness = () => getJson<Awareness | null>("awareness", null);
export const getLeaveLog = () => getJson<LeaveRecord[]>("leave-log", []);
export const getMap = () => getJson<MapView | null>("map", null);

// Condition and action editors are driven by these tables ----------------------------------------

export type FieldKind = "number" | "seconds" | "minutes" | "severity" | "dimension" | "text" | "module" | "profile" | "boolean";

export interface FieldSpec {
    key: string;
    label: string;
    kind: FieldKind;
    default: unknown;
    optional?: boolean;
}

export interface ConditionSpec {
    type: string;
    label: string;
    /** "list": several nested conditions; "one": a single nested condition */
    nest?: "list" | "one";
    fields: FieldSpec[];
}

export const CONDITIONS: ConditionSpec[] = [
    {type: "all", label: "All of", nest: "list", fields: []},
    {type: "anyOf", label: "Any of", nest: "list", fields: []},
    {type: "not", label: "Not", nest: "one", fields: []},
    {type: "for", label: "Holds for", nest: "one", fields: [{key: "ms", label: "for", kind: "seconds", default: 2000}]},
    {type: "times", label: "Happens repeatedly", nest: "one", fields: [
        {key: "times", label: "times", kind: "number", default: 3},
        {key: "withinMs", label: "within", kind: "seconds", default: 10000}]},
    {type: "healthAtMost", label: "Health at most", fields: [{key: "health", label: "health", kind: "number", default: 8}]},
    {type: "foodAtMost", label: "Food at most", fields: [{key: "food", label: "food", kind: "number", default: 6}]},
    {type: "healthFallingFaster", label: "Health falling fast", fields: [
        {key: "perSecond", label: "per second", kind: "number", default: 2},
        {key: "forMs", label: "over", kind: "seconds", default: 3000}]},
    {type: "hitWithin", label: "Hit recently", fields: [{key: "ms", label: "within", kind: "seconds", default: 3000}]},
    {type: "playerWithin", label: "Player nearby", fields: [
        {key: "radius", label: "radius", kind: "number", default: 24},
        {key: "minThreat", label: "threat at least", kind: "number", default: 1},
        {key: "approachingForMs", label: "approaching for", kind: "seconds", default: null, optional: true}]},
    {type: "mobsWithin", label: "Mobs nearby", fields: [
        {key: "radius", label: "radius", kind: "number", default: 6},
        {key: "count", label: "at least", kind: "number", default: 3}]},
    {type: "deathPredicted", label: "Death predicted", fields: []},
    {type: "away", label: "Away from keyboard", fields: [{key: "ms", label: "for", kind: "seconds", default: 60000}]},
    {type: "totemsLeft", label: "Totems at most", fields: [{key: "atMost", label: "totems", kind: "number", default: 0}]},
    {type: "inCombat", label: "Fighting a player", fields: []},
    {type: "onFire", label: "On fire", fields: []},
    {type: "inLava", label: "In lava", fields: []},
    {type: "falling", label: "Falling", fields: []},
    {type: "freeSlots", label: "Free slots at most", fields: [{key: "atMost", label: "slots", kind: "number", default: 0}]},
    {type: "toolBelow", label: "Tool durability below", fields: [{key: "percent", label: "%", kind: "number", default: 10}]},
    {type: "armourBelow", label: "Armour durability below", fields: [{key: "percent", label: "%", kind: "number", default: 15}]},
    {type: "nearZone", label: "Near an evaluated zone", fields: [{key: "minSeverity", label: "severity", kind: "severity", default: "HIGH"}]},
    {type: "noProgress", label: "No progress", fields: [{key: "ms", label: "for", kind: "seconds", default: 30000}]},
    {type: "taskLonger", label: "Task running longer than", fields: [{key: "ms", label: "", kind: "minutes", default: 1800000}]},
    {type: "inDimension", label: "In dimension", fields: [{key: "dimension", label: "", kind: "dimension", default: "minecraft:the_nether"}]},
    {type: "heightBelow", label: "Below height", fields: [{key: "y", label: "y", kind: "number", default: 0}]},
    {type: "heightAbove", label: "Above height", fields: [{key: "y", label: "y", kind: "number", default: 120}]},
];

export const ACTIONS: ConditionSpec[] = [
    {type: "leave", label: "Leave the server", fields: []},
    {type: "pause", label: "Pause until clear", fields: [{key: "resumeDelayMs", label: "then wait", kind: "seconds", default: 0}]},
    {type: "stopTask", label: "Stop the task", fields: []},
    {type: "notify", label: "Notify", fields: []},
    {type: "runCommand", label: "Run command", fields: [{key: "command", label: "", kind: "text", default: ".b stop"}]},
    {type: "switchProfile", label: "Switch profile", fields: [{key: "profile", label: "", kind: "profile", default: "Safe"}]},
    {type: "toggleModule", label: "Toggle module", fields: [
        {key: "module", label: "", kind: "module", default: "AutoTotem"},
        {key: "on", label: "on", kind: "boolean", default: true}]},
    {type: "markZone", label: "Mark a zone", fields: [
        {key: "radius", label: "radius", kind: "number", default: 24},
        {key: "cost", label: "cost", kind: "number", default: 20},
        {key: "aroundThreat", label: "around the threat", kind: "boolean", default: false}]},
];

export const specOf = (specs: ConditionSpec[], type: string) => specs.find(s => s.type === type);

/** A new condition or action of [type] with its default values */
export function create(specs: ConditionSpec[], type: string): Condition {
    const spec = specOf(specs, type)!;
    const made: Condition = {type};
    for (const f of spec.fields) made[f.key] = f.default;
    if (spec.nest === "list") made.conditions = [];
    if (spec.nest === "one") made.condition = create(CONDITIONS, "healthAtMost");
    return made;
}

/** A zone's centre and size for lists */
export function zoneSummary(z: Zone): string {
    const cx = Math.round((z.minX + z.maxX) / 2), cy = Math.round((z.minY + z.maxY) / 2), cz = Math.round((z.minZ + z.maxZ) / 2);
    const size = z.shape === "SPHERE" ? `r ${z.radius}` : `${z.maxX - z.minX + 1}×${z.maxY - z.minY + 1}×${z.maxZ - z.minZ + 1}`;
    return `${cx}, ${cy}, ${cz} · ${size}`;
}
