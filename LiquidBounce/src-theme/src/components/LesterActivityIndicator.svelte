<script lang="ts">
    import { onDestroy, onMount } from "svelte";
    import { fade, scale } from "svelte/transition";
    import ProceduralCrt from "./ProceduralCrt.svelte";
    import type { CrtPreset } from "./procedural_crt";
    import {
        beginUiTask,
        cancelUiTask,
        finishUiTask,
        lesterActivity,
        pulseUiCompletion,
    } from "./lester_activity_store";
    import { listenAlways } from "../integration/ws";
    import type {
        CompanionModsProgressEvent,
        McpStateChangeEvent,
    } from "../integration/events";

    const MCP_BUILD_TASK_ID = "ws-mcp-build-job";
    const MCP_CALL_TASK_ID = "ws-mcp-recent-call";
    const COMPANION_TASK_ID = "ws-companion-mods";

    const UI_MCP_TOOLS = new Set([
        "serverAuth",
        "buildBlueprint",
        "startGoal",
        "clickScreenButton",
        "typeScreenText",
        "clickChatAction",
    ]);

    let lastSeenCallTs = Date.now();
    let mcpCallTimer: ReturnType<typeof setTimeout> | undefined;
    let companionClearTimer: ReturnType<typeof setTimeout> | undefined;
    let unsubscribes: Array<() => void> = [];
    let destroyed = false;

    function clearLocalTimers() {
        if (mcpCallTimer !== undefined) {
            clearTimeout(mcpCallTimer);
            mcpCallTimer = undefined;
        }
        if (companionClearTimer !== undefined) {
            clearTimeout(companionClearTimer);
            companionClearTimer = undefined;
        }
    }

    onMount(() => {
        destroyed = false;

        // Lightweight preview/debug handle for verifying working & finished phases across presets
        (window as unknown as Record<string, unknown>).__mbLester = {
            begin: (label = "INITIALIZING", preset: CrtPreset = "terminal") =>
                beginUiTask("preview", label, preset),
            finish: (doneLabel = "COMPLETE", preset?: CrtPreset) =>
                finishUiTask("preview", doneLabel, preset),
            pulse: (doneLabel = "DONE", preset: CrtPreset = "terminal") =>
                pulseUiCompletion(doneLabel, preset),
        };

        unsubscribes.push(listenAlways("mcpStateChange", (event: McpStateChangeEvent) => {
            if (destroyed) return;
            const status = event.status;
            if (!status?.enabledByLaunchFlag || status.paused) {
                cancelUiTask(MCP_BUILD_TASK_ID);
                cancelUiTask(MCP_CALL_TASK_ID);
                return;
            }

            const job = status.activeBuildJob;
            if (job?.active) {
                const label = job.totalBlocks > 0
                    ? `BUILD ${job.placedBlocks + job.skippedBlocks}/${job.totalBlocks}`
                    : job.jobType;
                beginUiTask(MCP_BUILD_TASK_ID, label, "terminal");
            } else {
                finishUiTask(MCP_BUILD_TASK_ID, "BUILD DONE", "terminal");
            }

            const latest = status.recentCalls?.[status.recentCalls.length - 1];
            if (latest && latest.timestampMs > lastSeenCallTs) {
                lastSeenCallTs = latest.timestampMs;
                if (UI_MCP_TOOLS.has(latest.tool) && latest.allowed) {
                    const preset: CrtPreset = latest.tool === "startGoal" ? "compass" : "terminal";
                    beginUiTask(MCP_CALL_TASK_ID, `MCP · ${latest.tool}`, preset);
                    if (mcpCallTimer !== undefined) clearTimeout(mcpCallTimer);
                    mcpCallTimer = setTimeout(() => {
                        mcpCallTimer = undefined;
                        if (!destroyed) {
                            finishUiTask(MCP_CALL_TASK_ID, `${latest.tool} OK`, preset);
                        }
                    }, 500);
                }
            }
        }));

        unsubscribes.push(listenAlways("companionModsProgress", (event: CompanionModsProgressEvent) => {
            if (destroyed) return;
            const phase = (event.phase ?? "").toLowerCase();
            if (phase === "completed" || phase === "done" || phase === "idle") {
                finishUiTask(COMPANION_TASK_ID, "MODS SYNCED", "terminal");
                return;
            }
            const label = event.currentMod
                ? `MOD · ${event.currentMod}`
                : `MODS · ${event.phase || "SYNCING"}`;
            beginUiTask(COMPANION_TASK_ID, label, "terminal");
            if (companionClearTimer !== undefined) clearTimeout(companionClearTimer);
            companionClearTimer = setTimeout(() => {
                companionClearTimer = undefined;
                if (!destroyed) {
                    finishUiTask(COMPANION_TASK_ID, "MODS SYNCED", "terminal");
                }
            }, 6000);
        }));

        unsubscribes.push(listenAlways("accountManagerLogin", () => {
            if (!destroyed) {
                pulseUiCompletion("ACCOUNT READY", "signal");
            }
        }));
    });

    onDestroy(() => {
        destroyed = true;
        clearLocalTimers();
        for (const unsub of unsubscribes) unsub();
        unsubscribes = [];
        cancelUiTask(MCP_BUILD_TASK_ID);
        cancelUiTask(MCP_CALL_TASK_ID);
        cancelUiTask(COMPANION_TASK_ID);
        delete (window as unknown as Record<string, unknown>).__mbLester;
    });
</script>

{#if $lesterActivity.phase !== "idle"}
    <div
        class="lester-crt"
        class:working={$lesterActivity.phase === "working"}
        class:finished={$lesterActivity.phase === "finished"}
        role="status"
        aria-live="polite"
        in:scale={{ start: 0.92, duration: 150 }}
        out:fade={{ duration: 160 }}
    >
        <ProceduralCrt
            preset={$lesterActivity.preset}
            phase={$lesterActivity.phase === "finished" ? "finished" : "working"}
            width={132}
            height={118}
            runKey={$lesterActivity.finishRun}
        />

        <div class="crt-footer">
            <span
                class="status-led"
                class:working={$lesterActivity.phase === "working"}
                class:finished={$lesterActivity.phase === "finished"}
            ></span>
            <span class="status-label">{$lesterActivity.label}</span>
        </div>
    </div>
{/if}

<style lang="scss">
  .lester-crt {
    position: fixed;
    right: 16px;
    bottom: 96px;
    z-index: 980;
    pointer-events: none;
    user-select: none;
    width: 132px;
    border-radius: 10px;
    overflow: hidden;
    background: linear-gradient(165deg, rgba(16, 11, 28, 0.94), rgba(7, 5, 13, 0.97));
    border: 1px solid rgba(167, 139, 250, 0.52);
    box-shadow:
      0 12px 28px rgba(4, 2, 12, 0.72),
      0 0 18px rgba(139, 92, 246, 0.28),
      inset 0 1px 0 rgba(255, 255, 255, 0.09);

    &.finished {
      border-color: rgba(74, 222, 128, 0.72);
      box-shadow:
        0 12px 28px rgba(4, 2, 12, 0.76),
        0 0 22px rgba(168, 85, 247, 0.52);
    }
  }

  .crt-footer {
    display: flex;
    align-items: center;
    gap: 6px;
    padding: 5px 8px;
    border-top: 1px solid rgba(167, 139, 250, 0.24);
    background: rgba(11, 7, 20, 0.94);
  }

  .status-led {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    flex-shrink: 0;

    &.working {
      background: #a855f7;
      box-shadow: 0 0 8px rgba(168, 85, 247, 0.95);
      animation: lester-led-pulse 0.9s ease-in-out infinite;
    }

    &.finished {
      background: #4ade80;
      box-shadow: 0 0 9px rgba(74, 222, 128, 0.95);
    }
  }

  .status-label {
    flex: 1;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    color: #ede9fe;
    font-family: var(--font-mono, monospace);
    font-size: 9px;
    font-weight: 700;
    letter-spacing: 0.06em;
  }

  @keyframes lester-led-pulse {
    0%, 100% {
      opacity: 1;
      transform: scale(1);
    }
    50% {
      opacity: 0.45;
      transform: scale(1.25);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .status-led.working {
      animation: none;
    }
  }
</style>
