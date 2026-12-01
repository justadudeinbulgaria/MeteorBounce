<script lang="ts">
  import { onMount, onDestroy, createEventDispatcher } from 'svelte';
  import {
    createMeteorBounceLoader,
    type LoaderMode,
    type MeteorBounceLoaderController,
  } from './meteorbounce-engine';
  import type { WorkerInMessage, WorkerOutMessage } from './meteorbounce-worker';

  export let mode: LoaderMode = 'auto';
  export let showHud = true;
  /** Determinate progress in 0..100 when indeterminate is false. */
  export let progress: number | undefined = undefined;
  export let indeterminate = false;
  export let status: string | null = null;
  export let substatus: string | null = null;
  export let hudBottomOffset = 0;
  export let interactive = true;
  export let maxMeteors = 11;
  export let completed = false;
  export let showStats = false;
  export let targetFps = 120;
  export let adaptiveQuality = true;
  export let simHz = 120;
  export let maxPixelRatio = 1;
  export let fadeInOnStart = false;
  export let useWorker = true;

  const dispatch = createEventDispatcher<{ finish: void; ready: void }>();

  let canvasEl: HTMLCanvasElement;
  let controller: MeteorBounceLoaderController | null = null;
  let worker: Worker | null = null;
  let hidden = false;
  let readyDispatched = false;
  let readyRaf1: number | null = null;
  let readyRaf2: number | null = null;
  let readyTimer: number | null = null;
  let ro: ResizeObserver | null = null;
  let reducedMotionQuery: MediaQueryList | null = null;
  let cleanupFns: Array<() => void> = [];

  function cancelPendingReady() {
    if (readyRaf1 !== null) cancelAnimationFrame(readyRaf1);
    if (readyRaf2 !== null) cancelAnimationFrame(readyRaf2);
    if (readyTimer !== null) window.clearTimeout(readyTimer);
    readyRaf1 = null;
    readyRaf2 = null;
    readyTimer = null;
  }

  function emitReadyOnce() {
    if (readyDispatched) return;
    cancelPendingReady();
    readyDispatched = true;
    dispatch('ready');
  }

  /**
   * Wait two main-thread animation frames after the OffscreenCanvas worker
   * finishes its first draw so Chromium's compositor flushes the committed
   * bitmap to JCEF OSR before native splash hands off.
   */
  function emitReadyAfterCompositorCommit() {
    if (readyDispatched) return;
    cancelPendingReady();
    readyTimer = window.setTimeout(emitReadyOnce, 120);
    readyRaf1 = requestAnimationFrame(() => {
      readyRaf1 = null;
      readyRaf2 = requestAnimationFrame(() => {
        readyRaf2 = null;
        emitReadyOnce();
      });
    });
  }

  function postWorker(msg: WorkerInMessage) {
    worker?.postMessage(msg);
  }

  function mountMainThreadFallback(el: HTMLCanvasElement) {
    controller = createMeteorBounceLoader(el, {
      mode,
      showHud,
      showStats,
      progress,
      indeterminate,
      status,
      substatus,
      hudBottomOffset,
      interactive,
      maxMeteors,
      targetFps,
      adaptiveQuality,
      simHz,
      maxPixelRatio,
      fadeInOnStart,
      autoLoopProgress: progress === undefined && !indeterminate,
      onReady: emitReadyOnce,
      onFinish: () => {
        hidden = true;
        dispatch('finish');
      },
    });
  }

  onMount(() => {
    const canOffscreen =
      useWorker &&
      typeof Worker !== 'undefined' &&
      typeof OffscreenCanvas !== 'undefined' &&
      typeof canvasEl.transferControlToOffscreen === 'function';

    if (canOffscreen) {
      try {
        const w = new Worker(new URL('./meteorbounce-worker.ts', import.meta.url), {
          type: 'module',
        });
        const offscreen = canvasEl.transferControlToOffscreen();
        const rect = canvasEl.getBoundingClientRect();
        const initW = Math.max(200, Math.round(rect.width || window.innerWidth));
        const initH = Math.max(160, Math.round(rect.height || window.innerHeight));
        const initDpr = Math.min(window.devicePixelRatio || 1, maxPixelRatio);

        reducedMotionQuery = window.matchMedia?.('(prefers-reduced-motion: reduce)') ?? null;
        worker = w;

        w.onmessage = (event: MessageEvent<WorkerOutMessage>) => {
          const msg = event.data;
          if (msg.type === 'ready') {
            emitReadyAfterCompositorCommit();
          } else if (msg.type === 'finish') {
            hidden = true;
            dispatch('finish');
          } else if (msg.type === 'error') {
            console.warn('[MeteorBounceLoader] Worker error:', msg.message);
          }
        };

        w.onerror = (err) => {
          console.warn('[MeteorBounceLoader] Worker runtime error:', err.message);
        };

        w.postMessage(
          {
            type: 'init',
            canvas: offscreen,
            options: {
              mode,
              showHud,
              showStats,
              progress,
              indeterminate,
              status,
              substatus,
              hudBottomOffset,
              interactive,
              maxMeteors,
              targetFps,
              adaptiveQuality,
              simHz,
              maxPixelRatio,
              fadeInOnStart,
              autoLoopProgress: progress === undefined && !indeterminate,
              initialWidth: initW,
              initialHeight: initH,
              initialDpr: initDpr,
              reducedMotion: reducedMotionQuery?.matches ?? false,
            },
          } satisfies WorkerInMessage,
          [offscreen]
        );

        const pushViewport = () => {
          const r = canvasEl.getBoundingClientRect();
          postWorker({
            type: 'viewport',
            width: Math.max(200, Math.round(r.width || window.innerWidth)),
            height: Math.max(160, Math.round(r.height || window.innerHeight)),
            dpr: Math.min(window.devicePixelRatio || 1, maxPixelRatio),
          });
        };

        ro = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(pushViewport) : null;
        ro?.observe(canvasEl);

        const onWindowResize = () => pushViewport();
        const onVisibilityChange = () => postWorker({ type: 'paused', paused: document.hidden });
        const onMotionChange = (e: MediaQueryListEvent) =>
          postWorker({ type: 'reducedMotion', reduced: e.matches });
        const onPointerDown = (e: PointerEvent) => {
          if (!interactive) return;
          const r = canvasEl.getBoundingClientRect();
          postWorker({ type: 'pointerDown', x: e.clientX - r.left, y: e.clientY - r.top });
        };
        const onPointerMove = (e: PointerEvent) => {
          if (!interactive) return;
          const r = canvasEl.getBoundingClientRect();
          postWorker({ type: 'pointerMove', x: e.clientX - r.left });
        };
        const onPointerUp = () => postWorker({ type: 'pointerUp' });

        window.addEventListener('resize', onWindowResize);
        document.addEventListener('visibilitychange', onVisibilityChange);
        canvasEl.addEventListener('pointerdown', onPointerDown);
        canvasEl.addEventListener('pointermove', onPointerMove);
        window.addEventListener('pointerup', onPointerUp);
        reducedMotionQuery?.addEventListener?.('change', onMotionChange);

        cleanupFns = [
          () => window.removeEventListener('resize', onWindowResize),
          () => document.removeEventListener('visibilitychange', onVisibilityChange),
          () => canvasEl.removeEventListener('pointerdown', onPointerDown),
          () => canvasEl.removeEventListener('pointermove', onPointerMove),
          () => window.removeEventListener('pointerup', onPointerUp),
          () => reducedMotionQuery?.removeEventListener?.('change', onMotionChange),
        ];
        return;
      } catch (err) {
        console.warn('[MeteorBounceLoader] OffscreenCanvas Worker unavailable, falling back to main thread', err);
        worker?.terminate();
        worker = null;
      }
    }

    mountMainThreadFallback(canvasEl);
  });

  onDestroy(() => {
    cancelPendingReady();
    ro?.disconnect();
    ro = null;
    cleanupFns.forEach((fn) => fn());
    cleanupFns = [];
    if (worker) {
      postWorker({ type: 'destroy' });
      worker.terminate();
      worker = null;
    }
    controller?.destroy();
    controller = null;
  });

  $: {
    controller?.setMode(mode);
    postWorker({ type: 'mode', mode });
  }
  $: {
    controller?.setShowHud(showHud);
    postWorker({ type: 'showHud', visible: showHud });
  }
  $: {
    controller?.setShowStats(showStats);
    postWorker({ type: 'showStats', visible: showStats });
  }
  $: {
    controller?.setHudBottomOffset(hudBottomOffset);
    postWorker({ type: 'hudBottomOffset', px: hudBottomOffset });
  }
  $: {
    controller?.setIndeterminate(indeterminate);
    postWorker({ type: 'indeterminate', enabled: indeterminate });
  }
  $: {
    controller?.setStatus(status);
    postWorker({ type: 'status', text: status });
  }
  $: {
    controller?.setSubstatus(substatus);
    postWorker({ type: 'substatus', text: substatus });
  }
  $: if (progress !== undefined && !indeterminate) {
    controller?.setProgress(progress);
    postWorker({ type: 'progress', percent: progress });
  }
  $: if (completed) {
    controller?.complete();
    postWorker({ type: 'complete' });
  }

  export function meteorShower(x?: number) {
    controller?.meteorShower(x);
    postWorker({ type: 'meteorShower', x });
  }

  export function complete() {
    controller?.complete();
    postWorker({ type: 'complete' });
  }
</script>

<div
  class="mb-loader"
  class:is-ready={readyDispatched}
  class:is-hidden={hidden}
  role="status"
  aria-live="polite"
  aria-label="MeteorBounce loading screen"
>
  <canvas bind:this={canvasEl} class="mb-canvas"></canvas>
  <slot />
</div>

<style>
  .mb-loader {
    position: fixed;
    inset: 0;
    width: 100%;
    height: 100%;
    background: transparent;
    z-index: 9000;
    transition: opacity 450ms cubic-bezier(0.22, 1, 0.36, 1), visibility 450ms ease;
  }

  .mb-loader.is-ready {
    background: #04030e;
  }

  .mb-loader.is-hidden {
    opacity: 0;
    visibility: hidden;
    pointer-events: none;
  }

  .mb-canvas {
    display: block;
    width: 100%;
    height: 100%;
    cursor: pointer;
    touch-action: manipulation;
  }
</style>
