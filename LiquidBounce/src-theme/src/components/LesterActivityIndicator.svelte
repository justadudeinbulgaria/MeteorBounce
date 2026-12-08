<script lang="ts">
    import { onDestroy, onMount } from "svelte";
    import { fade, scale } from "svelte/transition";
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

    const CANVAS_W = 132;
    const CANVAS_H = 118;
    const GLYPHS = "01#$%@*+=:-.";

    // Original clean-room MeteorBounce ASCII terminal emblem (16x10 mask: 2=bright core, 1=rim, 0=empty)
    const EMBLEM_MASK: readonly string[] = [
        "....11111111....",
        "..112222222211..",
        ".12222222222221.",
        ".12200222200221.",
        "1222002222002221",
        "1222222002222221",
        ".12222222222221.",
        "..122121212221..",
        "...1111111111...",
        ".....11..11.....",
    ];

    const CHECK_MASK: readonly string[] = [
        "................",
        ".............22.",
        "............222.",
        "...........222..",
        "..22......222...",
        "..222....222....",
        "...222..222.....",
        "....222222......",
        ".....2222.......",
        "......22........",
    ];

    let lastSeenCallTs = Date.now();
    let mcpCallTimer: ReturnType<typeof setTimeout> | undefined;
    let companionClearTimer: ReturnType<typeof setTimeout> | undefined;
    let unsubscribes: Array<() => void> = [];
    let destroyed = false;

    let canvasEl = $state<HTMLCanvasElement | null>(null);
    let animFrameId: number | null = null;
    let phaseStartedAt = performance.now();

    function stopCanvasLoop() {
        if (animFrameId !== null) {
            cancelAnimationFrame(animFrameId);
            animFrameId = null;
        }
    }

    function pseudoHash(x: number, y: number, tick: number): number {
        const n = Math.sin((x * 127.1 + y * 311.7 + tick * 74.7)) * 43758.5453;
        return n - Math.floor(n);
    }

    function drawCrtFrame(
        ctx: CanvasRenderingContext2D,
        phase: "working" | "finished",
        elapsedMs: number,
    ) {
        const tick = Math.floor(elapsedMs / 68);
        const progress = phase === "working"
            ? ((elapsedMs % 1650) / 1650)
            : Math.min(1, elapsedMs / 460);

        // 1) Deep CRT phosphor backdrop
        ctx.fillStyle = "#030507";
        ctx.fillRect(0, 0, CANVAS_W, CANVAS_H);

        // Subtle radial glow behind emblem
        const glow = ctx.createRadialGradient(
            CANVAS_W * 0.5, 44, 6,
            CANVAS_W * 0.5, 44, 64,
        );
        if (phase === "finished") {
            glow.addColorStop(0, progress < 0.38 ? "rgba(168, 85, 247, 0.36)" : "rgba(74, 222, 128, 0.34)");
        } else {
            glow.addColorStop(0, "rgba(134, 65, 217, 0.24)");
        }
        glow.addColorStop(1, "rgba(3, 5, 7, 0)");
        ctx.fillStyle = glow;
        ctx.fillRect(0, 0, CANVAS_W, CANVAS_H);

        // 2) Subtle falling ASCII matrix rain columns
        ctx.font = "bold 7px ui-monospace, SFMono-Regular, Menlo, monospace";
        ctx.textBaseline = "top";
        for (let col = 0; col < 22; col++) {
            const x = 2 + col * 6;
            const speed = 1 + (col % 3) * 0.45;
            const headRow = Math.floor((elapsedMs * 0.012 * speed + col * 3.7) % 16);
            for (let trail = 0; trail < 5; trail++) {
                const row = headRow - trail;
                if (row < 0 || row > 12) continue;
                const ch = GLYPHS[Math.floor(pseudoHash(col, row, tick) * GLYPHS.length)];
                const alpha = (0.28 - trail * 0.05) * (phase === "finished" ? (1 - progress * 0.45) : 1);
                ctx.fillStyle = phase === "finished"
                    ? `rgba(74, 222, 128, ${Math.max(0.04, alpha)})`
                    : `rgba(52, 211, 153, ${Math.max(0.04, alpha)})`;
                ctx.fillText(ch, x, 4 + row * 7);
            }
        }

        // 3) Procedural ASCII Terminal Emblem (working) or Glitch-to-Checkmark Burst (finished)
        const mask = phase === "finished" && progress >= 0.34 ? CHECK_MASK : EMBLEM_MASK;
        const glitchBurst = phase === "finished" && progress < 0.38;
        const cellW = 6;
        const cellH = 7;
        const originX = Math.floor((CANVAS_W - mask[0].length * cellW) / 2);
        const originY = 11;

        for (let r = 0; r < mask.length; r++) {
            const rowStr = mask[r];
            const rowJitter = glitchBurst
                ? Math.round((pseudoHash(r, tick, 9) - 0.5) * 18)
                : (phase === "working" && pseudoHash(r, tick, 3) > 0.94 ? (tick % 2 === 0 ? 2 : -2) : 0);

            for (let c = 0; c < rowStr.length; c++) {
                const cell = rowStr[c];
                if (cell === ".") continue;
                const gx = originX + c * cellW + rowJitter;
                const gy = originY + r * cellH;
                const ch = GLYPHS[Math.floor(pseudoHash(c, r, tick) * GLYPHS.length)];

                if (glitchBurst) {
                    // Chromatic violet/emerald CRT split during finish transition
                    ctx.fillStyle = "rgba(192, 132, 252, 0.85)";
                    ctx.fillText(ch, gx - 2, gy);
                    ctx.fillStyle = "rgba(74, 222, 128, 0.92)";
                    ctx.fillText(ch, gx + 1, gy);
                } else if (phase === "finished") {
                    ctx.fillStyle = "#4ade80";
                    ctx.fillText(ch, gx, gy);
                } else if (cell === "2") {
                    ctx.fillStyle = pseudoHash(c, r, tick + 11) > 0.72 ? "#e9d5ff" : "#c084fc";
                    ctx.fillText(ch, gx, gy);
                } else {
                    ctx.fillStyle = "#6ee7b7";
                    ctx.fillText(ch, gx, gy);
                }
            }
        }

        // Horizontal CRT glitch bars during the finish flash
        if (glitchBurst) {
            for (let i = 0; i < 4; i++) {
                const by = Math.floor(pseudoHash(i, tick, 17) * (CANVAS_H - 28));
                const bh = 2 + Math.floor(pseudoHash(i, tick, 23) * 4);
                ctx.fillStyle = i % 2 === 0 ? "rgba(168, 85, 247, 0.38)" : "rgba(74, 222, 128, 0.28)";
                ctx.fillRect(0, by, CANVAS_W, bh);
            }
        }

        // 4) Retro terminal progress frame at bottom of viewport
        const boxX = 11;
        const boxY = 85;
        const boxW = CANVAS_W - 22;
        const boxH = 26;
        ctx.fillStyle = "rgba(6, 4, 14, 0.92)";
        ctx.fillRect(boxX, boxY, boxW, boxH);
        ctx.strokeStyle = phase === "finished"
            ? "rgba(74, 222, 128, 0.85)"
            : "rgba(192, 132, 252, 0.65)";
        ctx.lineWidth = 1;
        ctx.strokeRect(boxX + 0.5, boxY + 0.5, boxW - 1, boxH - 1);

        ctx.font = "bold 7.5px ui-monospace, SFMono-Regular, Menlo, monospace";
        ctx.textAlign = "center";
        ctx.fillStyle = phase === "finished" ? "#86efac" : "#e9d5ff";
        const dots = ".".repeat((tick % 3) + 1);
        ctx.fillText(
            phase === "finished" ? "COMPLETE" : `INITIALIZING${dots}`,
            CANVAS_W / 2,
            boxY + 4,
        );
        ctx.textAlign = "left";

        // Segmented retro bar inside frame
        const segCount = 12;
        const segGap = 2;
        const innerX = boxX + 6;
        const innerY = boxY + 15;
        const innerW = boxW - 12;
        const segW = (innerW - (segCount - 1) * segGap) / segCount;
        const filledCount = phase === "finished"
            ? segCount
            : Math.max(1, Math.min(segCount, Math.ceil(progress * segCount)));

        for (let s = 0; s < segCount; s++) {
            const sx = innerX + s * (segW + segGap);
            if (s < filledCount) {
                ctx.fillStyle = phase === "finished"
                    ? "#4ade80"
                    : (s === filledCount - 1 ? "#e9d5ff" : "#a855f7");
            } else {
                ctx.fillStyle = "rgba(168, 85, 247, 0.16)";
            }
            ctx.fillRect(sx, innerY, segW, 6);
        }

        // Brief phosphor fade-out tail at very end of finish burst
        if (phase === "finished" && progress > 0.82) {
            const fadeAlpha = Math.min(0.75, ((progress - 0.82) / 0.18) * 0.75);
            ctx.fillStyle = `rgba(3, 5, 7, ${fadeAlpha})`;
            ctx.fillRect(0, 0, CANVAS_W, CANVAS_H);
        }
    }

    $effect(() => {
        const phase = $lesterActivity.phase;
        const runKey = $lesterActivity.finishRun;
        const canvas = canvasEl;

        stopCanvasLoop();
        if (phase === "idle" || !canvas) {
            return;
        }
        void runKey;

        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        canvas.width = CANVAS_W * dpr;
        canvas.height = CANVAS_H * dpr;
        const ctx = canvas.getContext("2d");
        if (!ctx) {
            return;
        }
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

        phaseStartedAt = performance.now();
        const reducedMotion = typeof window !== "undefined"
            && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

        if (reducedMotion) {
            drawCrtFrame(ctx, phase, phase === "finished" ? 260 : 620);
            return;
        }

        const render = (now: number) => {
            if (destroyed) {
                stopCanvasLoop();
                return;
            }
            drawCrtFrame(ctx, phase, Math.max(0, now - phaseStartedAt));
            animFrameId = requestAnimationFrame(render);
        };
        animFrameId = requestAnimationFrame(render);

        return () => {
            stopCanvasLoop();
        };
    });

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

        // Lightweight preview/debug handle for verifying working & finished phases
        (window as unknown as Record<string, unknown>).__mbLester = {
            begin: (label = "INITIALIZING") => beginUiTask("preview", label),
            finish: (doneLabel = "COMPLETE") => finishUiTask("preview", doneLabel),
            pulse: (doneLabel = "DONE") => pulseUiCompletion(doneLabel),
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
                beginUiTask(MCP_BUILD_TASK_ID, label);
            } else {
                finishUiTask(MCP_BUILD_TASK_ID, "BUILD DONE");
            }

            const latest = status.recentCalls?.[status.recentCalls.length - 1];
            if (latest && latest.timestampMs > lastSeenCallTs) {
                lastSeenCallTs = latest.timestampMs;
                if (UI_MCP_TOOLS.has(latest.tool) && latest.allowed) {
                    beginUiTask(MCP_CALL_TASK_ID, `MCP · ${latest.tool}`);
                    if (mcpCallTimer !== undefined) clearTimeout(mcpCallTimer);
                    mcpCallTimer = setTimeout(() => {
                        mcpCallTimer = undefined;
                        if (!destroyed) {
                            finishUiTask(MCP_CALL_TASK_ID, `${latest.tool} OK`);
                        }
                    }, 500);
                }
            }
        }));

        unsubscribes.push(listenAlways("companionModsProgress", (event: CompanionModsProgressEvent) => {
            if (destroyed) return;
            const phase = (event.phase ?? "").toLowerCase();
            if (phase === "completed" || phase === "done" || phase === "idle") {
                finishUiTask(COMPANION_TASK_ID, "MODS SYNCED");
                return;
            }
            const label = event.currentMod
                ? `MOD · ${event.currentMod}`
                : `MODS · ${event.phase || "SYNCING"}`;
            beginUiTask(COMPANION_TASK_ID, label);
            if (companionClearTimer !== undefined) clearTimeout(companionClearTimer);
            companionClearTimer = setTimeout(() => {
                companionClearTimer = undefined;
                if (!destroyed) {
                    finishUiTask(COMPANION_TASK_ID, "MODS SYNCED");
                }
            }, 6000);
        }));

        unsubscribes.push(listenAlways("accountManagerLogin", () => {
            if (!destroyed) {
                pulseUiCompletion("ACCOUNT READY");
            }
        }));
    });

    onDestroy(() => {
        destroyed = true;
        stopCanvasLoop();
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
        <div class="crt-viewport">
            <canvas
                bind:this={canvasEl}
                class="crt-canvas"
                aria-hidden="true"
            ></canvas>
            <div class="crt-scanlines" aria-hidden="true"></div>
        </div>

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

  .crt-viewport {
    position: relative;
    width: 132px;
    height: 118px;
    background: #030507;
    overflow: hidden;
  }

  .crt-canvas {
    display: block;
    width: 132px;
    height: 118px;
  }

  .crt-scanlines {
    position: absolute;
    inset: 0;
    pointer-events: none;
    background: repeating-linear-gradient(
      to bottom,
      rgba(255, 255, 255, 0.03) 0px,
      rgba(255, 255, 255, 0.03) 1px,
      transparent 1px,
      transparent 3px
    );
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
