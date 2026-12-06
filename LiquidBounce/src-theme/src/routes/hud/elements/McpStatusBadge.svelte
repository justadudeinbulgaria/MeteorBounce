<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {getMcpStatus} from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import type {McpAuditEntry, McpStatusSnapshot} from "../../../integration/types";
    import type {McpStateChangeEvent} from "../../../integration/events";

    const RECENT_CALL_WINDOW_MS = 3000;

    let status: McpStatusSnapshot | null = null;
    let recentCallActive = false;
    let recentTimer: ReturnType<typeof setTimeout> | undefined;
    let destroyed = false;

    function syncRecentCallTimer(nextStatus: McpStatusSnapshot | null) {
        if (recentTimer !== undefined) {
            clearTimeout(recentTimer);
            recentTimer = undefined;
        }
        if (!nextStatus?.enabledByLaunchFlag || nextStatus.recentCalls.length === 0) {
            recentCallActive = false;
            return;
        }
        const latest = nextStatus.recentCalls[nextStatus.recentCalls.length - 1];
        const ageMs = Date.now() - latest.timestampMs;
        if (ageMs >= 0 && ageMs < RECENT_CALL_WINDOW_MS) {
            recentCallActive = true;
            recentTimer = setTimeout(() => {
                recentCallActive = false;
                recentTimer = undefined;
            }, RECENT_CALL_WINDOW_MS - ageMs);
        } else {
            recentCallActive = false;
        }
    }

    function applyStatus(nextStatus: McpStatusSnapshot | null) {
        status = nextStatus;
        syncRecentCallTimer(nextStatus);
    }

    async function refreshStatus() {
        try {
            const fresh = await getMcpStatus();
            if (!destroyed) {
                applyStatus(fresh);
            }
        } catch {
            // Stay silent when interop is unavailable
        }
    }

    onMount(() => {
        destroyed = false;
        refreshStatus();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
        if (recentTimer !== undefined) {
            clearTimeout(recentTimer);
            recentTimer = undefined;
        }
    });

    listen("mcpStateChange", (event: McpStateChangeEvent) => {
        if (!destroyed) {
            applyStatus(event.status);
        }
    });

    listen("socketReady", () => {
        if (!destroyed) {
            refreshStatus();
        }
    });

    $: latestCall = status && status.recentCalls.length > 0
        ? (status.recentCalls[status.recentCalls.length - 1] as McpAuditEntry)
        : null;

    $: badgeTone = !status
        ? "active"
        : status.paused
            ? "paused"
            : status.sessionUnlockAll || status.tier === "FULL"
                ? "danger"
                : "active";

    $: pulsing = Boolean(
        status && !status.paused && (status.sessionUnlockAll || status.tier === "FULL" || recentCallActive)
    );

    $: baseLabel = !status
        ? ""
        : status.paused
            ? "MCP PAUSED"
            : status.sessionUnlockAll
                ? "MCP FULL AGENTIC · NO DENYLIST"
                : status.tier === "FULL"
                    ? "MCP FULL AGENTIC"
                    : `MCP · ${status.tier}`;

    $: activityLabel = (() => {
        if (!status || status.paused) return "";
        const job = status.activeBuildJob;
        if (job?.active) {
            const jobName = job.jobType === "BLUEPRINT" ? "buildBlueprint" : job.jobType.toLowerCase();
            if (job.totalBlocks > 0) {
                return `${jobName} (${job.placedBlocks + job.skippedBlocks}/${job.totalBlocks})`;
            }
            return jobName;
        }
        if (recentCallActive && latestCall) {
            return latestCall.tool;
        }
        return "";
    })();
</script>

{#if status?.enabledByLaunchFlag}
    <div
        class="mcp-hud-badge"
        class:danger={badgeTone === "danger"}
        class:paused={badgeTone === "paused"}
        aria-live="polite"
    >
        <span class="dot" class:pulsing></span>
        <span class="label">{baseLabel}</span>
        {#if activityLabel}
            <span class="separator" aria-hidden="true">·</span>
            <span class="activity">{activityLabel}</span>
        {/if}
    </div>
{/if}

<style lang="scss">
  .mcp-hud-badge {
    position: fixed;
    top: 12px;
    left: 50%;
    transform: translateX(-50%);
    z-index: 900;
    pointer-events: none;
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 5px 12px;
    border-radius: 999px;
    background: linear-gradient(180deg, rgba(24, 18, 12, 0.90), rgba(14, 10, 18, 0.94));
    border: 1px solid rgba(245, 158, 11, 0.62);
    box-shadow:
      0 8px 20px rgba(4, 2, 12, 0.55),
      inset 0 1px 0 rgba(255, 255, 255, 0.08);
    color: #fde68a;
    font-family: var(--font-sans);
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.04em;
    white-space: nowrap;
    user-select: none;

    &.danger {
      background: linear-gradient(180deg, rgba(34, 11, 17, 0.92), rgba(17, 7, 13, 0.95));
      border-color: rgba(239, 68, 68, 0.72);
      color: #fecaca;

      .dot {
        background-color: #ef4444;
        box-shadow: 0 0 8px rgba(239, 68, 68, 0.9);
      }
    }

    &.paused {
      background: linear-gradient(180deg, rgba(20, 17, 30, 0.90), rgba(12, 10, 20, 0.94));
      border-color: rgba(148, 163, 184, 0.45);
      color: #cbd5e1;

      .dot {
        background-color: #94a3b8;
        box-shadow: none;
      }
    }
  }

  .dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    flex-shrink: 0;
    background-color: #f59e0b;
    box-shadow: 0 0 8px rgba(245, 158, 11, 0.85);

    &.pulsing {
      animation: mcp-badge-pulse 1.2s ease-in-out infinite;
    }
  }

  .separator {
    opacity: 0.6;
  }

  .activity {
    font-family: var(--font-mono);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    letter-spacing: 0.01em;
    opacity: 0.92;
  }

  @keyframes mcp-badge-pulse {
    0%, 100% {
      transform: scale(1);
      opacity: 1;
    }
    50% {
      transform: scale(1.3);
      opacity: 0.55;
    }
  }
</style>
