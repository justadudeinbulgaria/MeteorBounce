import { writable } from "svelte/store";
import type { CrtPreset } from "./procedural_crt";

export type LesterPhase = "idle" | "working" | "finished";

export interface LesterActivityState {
    phase: LesterPhase;
    label: string;
    preset: CrtPreset;
    activeCount: number;
    finishRun: number;
}

interface ActiveTaskEntry {
    label: string;
    preset: CrtPreset;
}

const MIN_WORKING_MS = 380;
const FINISHED_BURST_MS = 520;

const INITIAL_STATE: LesterActivityState = {
    phase: "idle",
    label: "",
    preset: "terminal",
    activeCount: 0,
    finishRun: 0,
};

const stateStore = writable<LesterActivityState>(INITIAL_STATE);

const activeTasks = new Map<string, ActiveTaskEntry>();
let workingStartedAt = 0;
let lastWorkingLabel = "WORKING";
let lastWorkingPreset: CrtPreset = "terminal";
let finishRunCounter = 0;
let pendingFinishTimer: ReturnType<typeof setTimeout> | undefined;
let idleResetTimer: ReturnType<typeof setTimeout> | undefined;
let autoIdCounter = 0;

function clearTimers() {
    if (pendingFinishTimer !== undefined) {
        clearTimeout(pendingFinishTimer);
        pendingFinishTimer = undefined;
    }
    if (idleResetTimer !== undefined) {
        clearTimeout(idleResetTimer);
        idleResetTimer = undefined;
    }
}

function normalizeLabel(raw: string): string {
    const trimmed = raw.trim();
    return trimmed.length > 0 ? trimmed.toUpperCase().slice(0, 28) : "WORKING";
}

function enterFinishedBurst(doneLabel?: string, preset?: CrtPreset) {
    clearTimers();
    finishRunCounter += 1;
    const label = normalizeLabel(doneLabel ?? "DONE");
    const activePreset = preset ?? lastWorkingPreset;
    stateStore.set({
        phase: "finished",
        label,
        preset: activePreset,
        activeCount: 0,
        finishRun: finishRunCounter,
    });
    idleResetTimer = setTimeout(() => {
        idleResetTimer = undefined;
        if (activeTasks.size === 0) {
            stateStore.set({
                phase: "idle",
                label: "",
                preset: "terminal",
                activeCount: 0,
                finishRun: finishRunCounter,
            });
        }
    }, FINISHED_BURST_MS);
}

export function beginUiTask(
    id: string,
    label: string,
    preset: CrtPreset = "terminal",
): void {
    const normalized = normalizeLabel(label);
    const wasIdle = activeTasks.size === 0;
    activeTasks.set(id, { label: normalized, preset });
    lastWorkingLabel = normalized;
    lastWorkingPreset = preset;
    clearTimers();
    if (wasIdle) {
        workingStartedAt = Date.now();
    }
    stateStore.set({
        phase: "working",
        label: normalized,
        preset,
        activeCount: activeTasks.size,
        finishRun: finishRunCounter,
    });
}

export function finishUiTask(
    id: string,
    doneLabel?: string,
    preset?: CrtPreset,
): void {
    const existing = activeTasks.get(id);
    if (!existing) return;
    activeTasks.delete(id);

    if (activeTasks.size > 0) {
        const remaining = Array.from(activeTasks.values());
        const nextEntry = remaining[remaining.length - 1];
        lastWorkingLabel = nextEntry?.label ?? lastWorkingLabel;
        lastWorkingPreset = nextEntry?.preset ?? lastWorkingPreset;
        stateStore.set({
            phase: "working",
            label: lastWorkingLabel,
            preset: lastWorkingPreset,
            activeCount: activeTasks.size,
            finishRun: finishRunCounter,
        });
        return;
    }

    const donePreset = preset ?? existing.preset;
    const elapsed = Date.now() - workingStartedAt;
    const remainingHold = Math.max(0, MIN_WORKING_MS - elapsed);
    if (remainingHold === 0) {
        enterFinishedBurst(doneLabel, donePreset);
    } else {
        clearTimers();
        pendingFinishTimer = setTimeout(() => {
            pendingFinishTimer = undefined;
            if (activeTasks.size === 0) {
                enterFinishedBurst(doneLabel, donePreset);
            }
        }, remainingHold);
    }
}

export function cancelUiTask(id: string): void {
    if (!activeTasks.has(id)) return;
    activeTasks.delete(id);
    if (activeTasks.size === 0) {
        clearTimers();
        stateStore.set({
            phase: "idle",
            label: "",
            preset: "terminal",
            activeCount: 0,
            finishRun: finishRunCounter,
        });
    } else {
        const remaining = Array.from(activeTasks.values());
        const nextEntry = remaining[remaining.length - 1];
        lastWorkingLabel = nextEntry?.label ?? lastWorkingLabel;
        lastWorkingPreset = nextEntry?.preset ?? lastWorkingPreset;
        stateStore.set({
            phase: "working",
            label: lastWorkingLabel,
            preset: lastWorkingPreset,
            activeCount: activeTasks.size,
            finishRun: finishRunCounter,
        });
    }
}

export function pulseUiCompletion(
    doneLabel = "DONE",
    preset: CrtPreset = "terminal",
): void {
    if (activeTasks.size > 0) return;
    enterFinishedBurst(doneLabel, preset);
}

export async function trackUiTask<T>(
    label: string,
    work: () => Promise<T>,
    doneLabel = "COMPLETE",
    preset: CrtPreset = "terminal",
): Promise<T> {
    autoIdCounter += 1;
    const id = `ui-task-${autoIdCounter}`;
    beginUiTask(id, label, preset);
    try {
        const result = await work();
        finishUiTask(id, doneLabel, preset);
        return result;
    } catch (err) {
        cancelUiTask(id);
        throw err;
    }
}

export const lesterActivity = {
    subscribe: stateStore.subscribe,
};
