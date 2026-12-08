import { writable } from "svelte/store";

export type LesterPhase = "idle" | "working" | "finished";

export interface LesterActivityState {
    phase: LesterPhase;
    label: string;
    activeCount: number;
    finishRun: number;
}

const MIN_WORKING_MS = 380;
const FINISHED_BURST_MS = 520;

const INITIAL_STATE: LesterActivityState = {
    phase: "idle",
    label: "",
    activeCount: 0,
    finishRun: 0,
};

const stateStore = writable<LesterActivityState>(INITIAL_STATE);

const activeTasks = new Map<string, string>();
let workingStartedAt = 0;
let lastWorkingLabel = "WORKING";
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

function enterFinishedBurst(doneLabel?: string) {
    clearTimers();
    finishRunCounter += 1;
    const label = normalizeLabel(doneLabel ?? "DONE");
    stateStore.set({
        phase: "finished",
        label,
        activeCount: 0,
        finishRun: finishRunCounter,
    });
    idleResetTimer = setTimeout(() => {
        idleResetTimer = undefined;
        if (activeTasks.size === 0) {
            stateStore.set({
                phase: "idle",
                label: "",
                activeCount: 0,
                finishRun: finishRunCounter,
            });
        }
    }, FINISHED_BURST_MS);
}

export function beginUiTask(id: string, label: string): void {
    const normalized = normalizeLabel(label);
    const wasIdle = activeTasks.size === 0;
    activeTasks.set(id, normalized);
    lastWorkingLabel = normalized;
    clearTimers();
    if (wasIdle) {
        workingStartedAt = Date.now();
    }
    stateStore.set({
        phase: "working",
        label: normalized,
        activeCount: activeTasks.size,
        finishRun: finishRunCounter,
    });
}

export function finishUiTask(id: string, doneLabel?: string): void {
    if (!activeTasks.has(id)) return;
    activeTasks.delete(id);

    if (activeTasks.size > 0) {
        const remaining = Array.from(activeTasks.values());
        const nextLabel = remaining[remaining.length - 1] ?? lastWorkingLabel;
        lastWorkingLabel = nextLabel;
        stateStore.set({
            phase: "working",
            label: nextLabel,
            activeCount: activeTasks.size,
            finishRun: finishRunCounter,
        });
        return;
    }

    const elapsed = Date.now() - workingStartedAt;
    const remainingHold = Math.max(0, MIN_WORKING_MS - elapsed);
    if (remainingHold === 0) {
        enterFinishedBurst(doneLabel);
    } else {
        clearTimers();
        pendingFinishTimer = setTimeout(() => {
            pendingFinishTimer = undefined;
            if (activeTasks.size === 0) {
                enterFinishedBurst(doneLabel);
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
            activeCount: 0,
            finishRun: finishRunCounter,
        });
    } else {
        const remaining = Array.from(activeTasks.values());
        stateStore.set({
            phase: "working",
            label: remaining[remaining.length - 1] ?? lastWorkingLabel,
            activeCount: activeTasks.size,
            finishRun: finishRunCounter,
        });
    }
}

export function pulseUiCompletion(doneLabel = "DONE"): void {
    if (activeTasks.size > 0) return;
    enterFinishedBurst(doneLabel);
}

export async function trackUiTask<T>(
    label: string,
    work: () => Promise<T>,
    doneLabel = "COMPLETE",
): Promise<T> {
    autoIdCounter += 1;
    const id = `ui-task-${autoIdCounter}`;
    beginUiTask(id, label);
    try {
        const result = await work();
        finishUiTask(id, doneLabel);
        return result;
    } catch (err) {
        cancelUiTask(id);
        throw err;
    }
}

export const lesterActivity = {
    subscribe: stateStore.subscribe,
};
