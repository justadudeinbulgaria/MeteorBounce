<script lang="ts">
    import { onDestroy } from "svelte";
    import {
        drawProceduralCrtFrame,
        type CrtPhase,
        type CrtPreset,
    } from "./procedural_crt";

    let {
        preset = "terminal",
        phase = "working",
        width = 132,
        height = 118,
        headerText,
        progress = null,
        showProgressBar = true,
        runKey = 0,
        active = true,
    }: {
        preset?: CrtPreset;
        phase?: CrtPhase;
        width?: number;
        height?: number;
        headerText?: string;
        progress?: number | null;
        showProgressBar?: boolean;
        runKey?: number;
        active?: boolean;
    } = $props();

    let canvasEl = $state<HTMLCanvasElement | null>(null);
    let animFrameId: number | null = null;
    let destroyed = false;

    function stopLoop() {
        if (animFrameId !== null) {
            cancelAnimationFrame(animFrameId);
            animFrameId = null;
        }
    }

    $effect(() => {
        const currentPreset = preset;
        const currentPhase = phase;
        const currentW = width;
        const currentH = height;
        const currentHeader = headerText;
        const currentProgress = progress;
        const currentShowBar = showProgressBar;
        const currentActive = active;
        const currentRun = runKey;
        const canvas = canvasEl;

        stopLoop();
        if (!canvas) {
            return;
        }
        void currentRun;

        const dpr = Math.min(
            typeof window !== "undefined" ? (window.devicePixelRatio || 1) : 1,
            2,
        );
        canvas.width = Math.round(currentW * dpr);
        canvas.height = Math.round(currentH * dpr);
        const ctx = canvas.getContext("2d");
        if (!ctx) {
            return;
        }
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

        const reducedMotion =
            typeof window !== "undefined" &&
            window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

        if (!currentActive || currentPhase === "idle" || currentPhase === "paused" || reducedMotion) {
            drawProceduralCrtFrame(ctx, {
                preset: currentPreset,
                phase: currentPhase,
                elapsedMs: currentPhase === "finished" ? 260 : 620,
                width: currentW,
                height: currentH,
                headerText: currentHeader,
                progress: currentProgress,
                showProgressBar: currentShowBar,
            });
            return;
        }

        const startedAt = performance.now();
        const render = (now: number) => {
            if (destroyed) {
                stopLoop();
                return;
            }
            drawProceduralCrtFrame(ctx, {
                preset: currentPreset,
                phase: currentPhase,
                elapsedMs: Math.max(0, now - startedAt),
                width: currentW,
                height: currentH,
                headerText: currentHeader,
                progress: currentProgress,
                showProgressBar: currentShowBar,
            });
            animFrameId = requestAnimationFrame(render);
        };
        animFrameId = requestAnimationFrame(render);

        return () => {
            stopLoop();
        };
    });

    onDestroy(() => {
        destroyed = true;
        stopLoop();
    });
</script>

<div class="procedural-crt" style="width: {width}px; height: {height}px;">
    <canvas
        bind:this={canvasEl}
        class="crt-canvas"
        style="width: {width}px; height: {height}px;"
        aria-hidden="true"
    ></canvas>
    <div class="crt-scanlines" aria-hidden="true"></div>
</div>

<style lang="scss">
  .procedural-crt {
    position: relative;
    background: #030507;
    overflow: hidden;
    flex-shrink: 0;
  }

  .crt-canvas {
    display: block;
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
</style>
