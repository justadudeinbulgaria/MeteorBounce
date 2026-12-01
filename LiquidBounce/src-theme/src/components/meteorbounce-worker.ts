import {
  createMeteorBounceLoader,
  type LoaderMode,
  type MeteorBounceLoaderController,
  type MeteorBounceLoaderOptions,
} from './meteorbounce-engine';

export type WorkerInMessage =
  | {
      type: 'init';
      canvas: OffscreenCanvas;
      options: Omit<MeteorBounceLoaderOptions, 'onReady' | 'onFinish'>;
    }
  | { type: 'viewport'; width: number; height: number; dpr: number }
  | { type: 'mode'; mode: LoaderMode }
  | { type: 'progress'; percent: number }
  | { type: 'indeterminate'; enabled: boolean }
  | { type: 'status'; text: string | null }
  | { type: 'substatus'; text: string | null }
  | { type: 'showHud'; visible: boolean }
  | { type: 'showStats'; visible: boolean }
  | { type: 'hudBottomOffset'; px: number }
  | { type: 'paused'; paused: boolean }
  | { type: 'reducedMotion'; reduced: boolean }
  | { type: 'pointerDown'; x: number; y: number }
  | { type: 'pointerMove'; x: number }
  | { type: 'pointerUp' }
  | { type: 'meteorShower'; x?: number }
  | { type: 'complete' }
  | { type: 'destroy' };

export type WorkerOutMessage = { type: 'ready' } | { type: 'finish' } | { type: 'error'; message: string };

let controller: MeteorBounceLoaderController | null = null;

const post = (msg: WorkerOutMessage) => {
  (self as unknown as { postMessage: (message: WorkerOutMessage) => void }).postMessage(msg);
};

self.onmessage = (event: MessageEvent<WorkerInMessage>) => {
  const msg = event.data;
  try {
    switch (msg.type) {
      case 'init': {
        controller?.destroy();
        controller = createMeteorBounceLoader(msg.canvas, {
          ...msg.options,
          onReady: () => post({ type: 'ready' }),
          onFinish: () => post({ type: 'finish' }),
        });
        break;
      }
      case 'viewport':
        controller?.setViewport(msg.width, msg.height, msg.dpr);
        break;
      case 'mode':
        controller?.setMode(msg.mode);
        break;
      case 'progress':
        controller?.setProgress(msg.percent);
        break;
      case 'indeterminate':
        controller?.setIndeterminate(msg.enabled);
        break;
      case 'status':
        controller?.setStatus(msg.text);
        break;
      case 'substatus':
        controller?.setSubstatus(msg.text);
        break;
      case 'showHud':
        controller?.setShowHud(msg.visible);
        break;
      case 'showStats':
        controller?.setShowStats(msg.visible);
        break;
      case 'hudBottomOffset':
        controller?.setHudBottomOffset(msg.px);
        break;
      case 'paused':
        controller?.setPaused(msg.paused);
        break;
      case 'reducedMotion':
        controller?.setReducedMotion(msg.reduced);
        break;
      case 'pointerDown':
        controller?.pointerDown(msg.x, msg.y);
        break;
      case 'pointerMove':
        controller?.pointerMove(msg.x);
        break;
      case 'pointerUp':
        controller?.pointerUp();
        break;
      case 'meteorShower':
        controller?.meteorShower(msg.x);
        break;
      case 'complete':
        controller?.complete();
        break;
      case 'destroy':
        controller?.destroy();
        controller = null;
        break;
    }
  } catch (err) {
    post({
      type: 'error',
      message: err instanceof Error ? err.message : String(err),
    });
  }
};
