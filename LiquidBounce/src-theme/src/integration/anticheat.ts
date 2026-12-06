/**
 * Anti-Cheat Identification, Active Adaptation & Packet Hygiene:
 * JSON contract and /api/v1/client/anticheat REST endpoints.
 */
import {REST_BASE} from "./host";

const BASE = `${REST_BASE}/api/v1/client/anticheat`;

export interface AntiCheatEvidenceItem {
    source: string;
    summary: string;
    suggestedProfile: string;
    weight: number;
}

export interface HygieneToggles {
    dedupSlot: boolean;
    rotationSanitizer: boolean;
    actionOrderGuard: boolean;
    setbackSettle: boolean;
    timerBudgetGuard: boolean;
}

export interface HygieneStats {
    dedupedSlots: number;
    sanitizedRotations: number;
    dedupedStatePackets: number;
    fixedSwingOrders: number;
    settleTriggers: number;
    timerClamps: number;
    totalSanitized: number;
}

export interface AdaptationRecordItem {
    module: string;
    setting: string;
    originalValue: string;
    appliedValue: string;
    userPinned: boolean;
}

export interface PausedModuleItem {
    module: string;
    pausedAtMs: number;
    resumeAtMs: number | null;
    reason: string;
}

export interface WatchdogEventItem {
    timestampMs: number;
    stage: string;
    culpritModule: string | null;
    detail: string;
}

export interface AntiCheatStatusPayload {
    adaptEnabled: boolean;
    detectedProfile: string;
    detectedProfileId: string;
    activeProfile: string;
    activeProfileId: string;
    manualProfileId: string;
    confidence: number;
    strictness: string;
    strictnessLabel: string;
    serverBrand: string | null;
    pingCount: number;
    pingRateHz: number;
    evidence: AntiCheatEvidenceItem[];
    hygiene: HygieneToggles;
    hygieneStats: HygieneStats;
    activeAdaptations: AdaptationRecordItem[];
    flagsTotal: number;
    flagRatePerMinute: number;
    ignoredTeleports: number;
    watchdogEnabled: boolean;
    autoResumeCooldownSec: number;
    exemptModules: string[];
    pausedModules: PausedModuleItem[];
    recentEvents: WatchdogEventItem[];
    updatedAtMs: number;
}

export interface AntiCheatStatusEvent {
    status: AntiCheatStatusPayload;
}

export interface AntiCheatConfigPatch {
    adaptEnabled?: boolean;
    manualProfile?: string;
    strictness?: string;
    hygiene?: Partial<HygieneToggles>;
    autoResumeCooldownSec?: number;
}

export type AntiCheatChipState = "off" | "active" | "warn" | "alert";

export const ANTI_CHEAT_PROFILES: ReadonlyArray<{ id: string; label: string }> = [
    {id: "auto", label: "Auto"},
    {id: "grim", label: "GrimAC"},
    {id: "ncp", label: "NCP"},
    {id: "anarchy", label: "Anarchy Strict"},
    {id: "vulcan", label: "Vulcan"},
    {id: "polar", label: "Polar"},
    {id: "intave", label: "Intave"},
    {id: "matrix", label: "Matrix"},
    {id: "spartan", label: "Spartan"},
    {id: "karhu", label: "Karhu"},
    {id: "verus", label: "Verus"},
    {id: "hypixel", label: "Hypixel"},
    {id: "vanilla", label: "Vanilla"},
];

export const ADAPT_STRICTNESS_LEVELS: ReadonlyArray<{ id: string; label: string; hint: string }> = [
    {
        id: "conservative",
        label: "Conservative",
        hint: "Prefers safest simulation-compliant modes, tighter timer & rotation ceilings, and auto-disables high-risk movement unless exempted.",
    },
    {
        id: "balanced",
        label: "Balanced",
        hint: "Switches enabled modules to profile-compatible sub-modes, applies GCD rotation smoothing, and caps Timer safely while keeping modules usable.",
    },
    {
        id: "loose",
        label: "Anarchy Loose",
        hint: "Built for anarchy servers: keeps combat, crystal & utility modules active while fixing incompatible movement modes and packet order.",
    },
];

export type HygieneToggleKey = keyof HygieneToggles;

export interface HygieneRuleMeta {
    key: HygieneToggleKey;
    label: string;
    description: string;
    getCount: (stats: HygieneStats) => number;
}

export const HYGIENE_RULES: ReadonlyArray<HygieneRuleMeta> = [
    {
        key: "dedupSlot",
        label: "Slot Deduplication",
        description: "Drops redundant carried-slot packets and clamps invalid hotbar indices (0–8) across multi-engine swaps.",
        getCount: (stats) => stats.dedupedSlots,
    },
    {
        key: "rotationSanitizer",
        label: "Rotation GCD & Pitch Guard",
        description: "Rejects NaN rotations, clamps pitch to [-90°, 90°], and quantizes yaw/pitch deltas to mouse-sensitivity GCD.",
        getCount: (stats) => stats.sanitizedRotations,
    },
    {
        key: "actionOrderGuard",
        label: "Action & Sprint Order",
        description: "Suppresses duplicate sprint/sneak state packets and keeps swing/interact order aligned with server protocol.",
        getCount: (stats) => stats.dedupedStatePackets + stats.fixedSwingOrders,
    },
    {
        key: "setbackSettle",
        label: "Post-Setback Settle",
        description: "Briefly zeroes residual motion and pauses Timer boost after a real rubberband to break setback loops.",
        getCount: (stats) => stats.settleTriggers,
    },
    {
        key: "timerBudgetGuard",
        label: "Timer Budget Ceiling",
        description: "Smoothly clamps effective Timer acceleration to the active anti-cheat profile & strictness ceiling.",
        getCount: (stats) => stats.timerClamps,
    },
];

export function getAntiCheatChipState(status: AntiCheatStatusPayload | null): AntiCheatChipState {
    if (!status) return "off";
    if (status.flagRatePerMinute >= 15) return "alert";
    if (status.pausedModules.length > 0 || status.flagsTotal > 0) return "warn";
    if (status.adaptEnabled) return "active";
    return "off";
}

export function formatAntiCheatChipLabel(status: AntiCheatStatusPayload | null): string {
    if (!status) return "AC · Detect";
    const rawProfile = status.activeProfile?.trim() ?? "";
    const profile = !rawProfile || rawProfile.toLowerCase() === "unknown" ? "Detect" : rawProfile;
    const state = getAntiCheatChipState(status);
    if (state === "alert" || state === "warn") {
        return status.flagsTotal > 0
            ? `AC · ${profile} · ${status.flagsTotal}f`
            : `AC · ${profile} · ${status.pausedModules.length}p`;
    }
    if (state === "active") {
        return `AC · ${profile} · On`;
    }
    return `AC · ${profile}`;
}

export async function getAntiCheatStatus(): Promise<AntiCheatStatusPayload | null> {
    try {
        const response = await fetch(`${BASE}/status`);
        return response.ok ? await response.json() as AntiCheatStatusPayload : null;
    } catch {
        return null;
    }
}

export async function updateAntiCheatConfig(patch: AntiCheatConfigPatch): Promise<AntiCheatStatusPayload | null> {
    try {
        const response = await fetch(`${BASE}/config`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify(patch),
        });
        return response.ok ? await response.json() as AntiCheatStatusPayload : null;
    } catch {
        return null;
    }
}

export async function restoreAntiCheatDefaults(): Promise<AntiCheatStatusPayload | null> {
    try {
        const response = await fetch(`${BASE}/restore`, {
            method: "POST",
        });
        return response.ok ? await response.json() as AntiCheatStatusPayload : null;
    } catch {
        return null;
    }
}

export async function setAntiCheatExempt(module: string, exempt: boolean): Promise<AntiCheatStatusPayload | null> {
    try {
        const response = await fetch(`${BASE}/exempt`, {
            method: "POST",
            headers: {"Content-Type": "application/json"},
            body: JSON.stringify({module, exempt}),
        });
        return response.ok ? await response.json() as AntiCheatStatusPayload : null;
    } catch {
        return null;
    }
}

export async function probeAntiCheatPlugins(): Promise<AntiCheatStatusPayload | null> {
    try {
        const response = await fetch(`${BASE}/probe`, {
            method: "POST",
        });
        return response.ok ? await response.json() as AntiCheatStatusPayload : null;
    } catch {
        return null;
    }
}
