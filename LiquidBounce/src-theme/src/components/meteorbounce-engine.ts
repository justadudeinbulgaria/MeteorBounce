import {
  ETEOR_CHARS,
  GLYPHS,
  LETTER_CHARS,
  LETTER_COUNT,
  LOADING_PHASES,
  MB_GAP_U,
  PALETTE,
  WORD,
} from './meteorbounce-glyphs';

export type LoaderMode = 'auto' | 'expandOnce' | 'mb' | 'full' | 'water';
export type CanvasLike = HTMLCanvasElement | OffscreenCanvas;
export type Context2DLike = CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D;

export interface MeteorBounceLoaderOptions {
  mode?: LoaderMode;
  showHud?: boolean;
  autoLoopProgress?: boolean;
  indeterminate?: boolean;
  interactive?: boolean;
  maxMeteors?: number;
  status?: string | null;
  substatus?: string | null;
  progress?: number; // 0..100 when autoLoopProgress is false
  hudBottomOffset?: number;
  initialWidth?: number;
  initialHeight?: number;
  initialDpr?: number;
  reducedMotion?: boolean;
  onReady?: () => void;
  onFinish?: () => void;
  simHz?: number;
  maxPixelRatio?: number;
  adaptiveQuality?: boolean;
  targetFps?: number;
  showStats?: boolean;
  fadeInOnStart?: boolean;
}

export interface MeteorBounceLoaderStats {
  fps: number;
  simHz: number;
  renderScale: number;
  workMs: number;
}

export interface MeteorBounceLoaderController {
  setMode(mode: LoaderMode): void;
  expand(): void;
  collapse(): void;
  setProgress(percent: number): void;
  setIndeterminate(enabled: boolean): void;
  setStatus(text: string | null): void;
  setSubstatus(text: string | null): void;
  setShowHud(visible: boolean): void;
  setShowStats(visible: boolean): void;
  setHudBottomOffset(px: number): void;
  setAutoLoop(enabled: boolean): void;
  setViewport(width: number, height: number, devicePixelRatio?: number): void;
  setPaused(paused: boolean): void;
  setReducedMotion(reduced: boolean): void;
  pointerDown(x: number, y: number): void;
  pointerMove(x: number): void;
  pointerUp(): void;
  meteorShower(x?: number): void;
  complete(): void;
  reset(): void;
  getStats(): MeteorBounceLoaderStats;
  resize(): void;
  destroy(): void;
}

interface MeteorEntity {
  x: number;
  y: number;
  px: number;
  py: number;
  vx: number;
  vy: number;
  size: number;
  isHero: boolean;
  heroTriggered: boolean;
  rotation: number;
  prot: number;
  rotSpeed: number;
  bounces: number;
  maxBounces: number;
  flash: number;
  alpha: number;
  twinklePhase: number;
  layer: number;
  trail: Float32Array;
  trailHead: number;
  trailCount: number;
  exiting: boolean;
}

interface SplashEntity {
  x: number;
  y: number;
  age: number;
  duration: number;
  radius: number;
  maxRadius: number;
  intensity: number;
}

interface DropletEntity {
  x: number;
  y: number;
  px: number;
  py: number;
  vx: number;
  vy: number;
  size: number;
  age: number;
  life: number;
  spin: number;
  isEmber: boolean;
}

interface ClingingDrop {
  x: number;
  y: number;
  py: number;
  vy: number;
  r: number;
  clingTime: number;
  age: number;
  detached: boolean;
}

interface AmbientMote {
  x: number;
  y: number;
  px: number;
  py: number;
  r: number;
  phase: number;
  speedY: number;
  driftX: number;
  isRed: boolean;
}

interface WordLayout {
  g: number;
  capH: number;
  topY: number;
  midY: number;
  xM: number;
  xB: number;
  totalU: number;
  screenStartX: number;
  screenTotalW: number;
  localX: Float32Array;
  localY: Float32Array;
  charU: Float32Array;
  screenX: Float32Array;
  bottomY: Float32Array;
}

const TRAIL_MAX = 56;
const TRAIL_HZ = 120;
const TRAIL_BUCKETS = 12;
const SPRING_COUNT = 160;
const QUALITY_LEVELS = [1, 0.85, 0.72, 0.6, 0.5];

function clamp01(v: number): number {
  return v < 0 ? 0 : v > 1 ? 1 : v;
}
function smoothstep(t: number): number {
  const c = clamp01(t);
  return c * c * (3 - 2 * c);
}
function easeInOutCubic(t: number): number {
  const c = clamp01(t);
  return c < 0.5 ? 4 * c * c * c : 1 - Math.pow(-2 * c + 2, 3) / 2;
}
function easeOutQuint(t: number): number {
  const c = clamp01(t);
  return 1 - Math.pow(1 - c, 5);
}
function easeInOutSine(t: number): number {
  const c = clamp01(t);
  return -(Math.cos(Math.PI * c) - 1) / 2;
}
function lerp(a: number, b: number, t: number): number {
  return a + (b - a) * t;
}

function makeCanvas(w: number, h: number): CanvasLike {
  const cw = Math.max(1, w);
  const ch = Math.max(1, h);
  if (typeof document === 'undefined' && typeof OffscreenCanvas !== 'undefined') {
    return new OffscreenCanvas(cw, ch);
  }
  const c = document.createElement('canvas');
  c.width = cw;
  c.height = ch;
  return c;
}

function makeRadialSprite(stops: Array<[number, string]>, size = 128): CanvasLike {
  const c = makeCanvas(size, size);
  const g = c.getContext('2d') as Context2DLike;
  const r = size / 2;
  const grad = g.createRadialGradient(r, r, 0, r, r, r);
  for (const [o, col] of stops) grad.addColorStop(o, col);
  g.fillStyle = grad;
  g.fillRect(0, 0, size, size);
  return c;
}

function traceFourPointStar(
  p: CanvasPath,
  x: number,
  y: number,
  outerR: number,
  innerR: number,
  rot: number
) {
  for (let i = 0; i < 4; i++) {
    const a1 = rot + (i * Math.PI) / 2;
    const a2 = rot + ((i + 0.5) * Math.PI) / 2;
    const a3 = rot + ((i + 1) * Math.PI) / 2;
    if (i === 0) p.moveTo(x + Math.cos(a1) * outerR, y + Math.sin(a1) * outerR);
    p.quadraticCurveTo(
      x + Math.cos(a2) * innerR,
      y + Math.sin(a2) * innerR,
      x + Math.cos(a3) * outerR,
      y + Math.sin(a3) * outerR
    );
  }
  p.closePath();
}

function createLayout(): WordLayout {
  return {
    g: 1,
    capH: 100,
    topY: 0,
    midY: 50,
    xM: 0,
    xB: 0,
    totalU: 0,
    screenStartX: 0,
    screenTotalW: 0,
    localX: new Float32Array(LETTER_COUNT),
    localY: new Float32Array(LETTER_COUNT),
    charU: new Float32Array(LETTER_COUNT),
    screenX: new Float32Array(LETTER_COUNT),
    bottomY: new Float32Array(LETTER_COUNT),
  };
}

function isDomCanvas(canvas: CanvasLike): canvas is HTMLCanvasElement {
  return typeof HTMLCanvasElement !== 'undefined' && canvas instanceof HTMLCanvasElement;
}

export function createMeteorBounceLoader(
  canvas: CanvasLike,
  options: MeteorBounceLoaderOptions = {}
): MeteorBounceLoaderController {
  const domCanvas = isDomCanvas(canvas) ? canvas : null;
  const ctx = canvas.getContext('2d', { alpha: false }) as Context2DLike | null;
  if (!ctx) throw new Error('2D canvas context unavailable');

  const simHz = Math.max(60, Math.min(480, options.simHz ?? 240));
  const simDt = 1 / simHz;
  const MAX_STEPS = Math.ceil(simHz * 0.1);
  const maxPixelRatio = Math.max(1, options.maxPixelRatio ?? 2);
  const adaptiveQuality = options.adaptiveQuality ?? true;
  const targetFps = Math.max(30, options.targetFps ?? 120);
  const fadeInOnStart = options.fadeInOnStart ?? true;

  // Offscreen render targets
  const textCanvas = makeCanvas(1, 1);
  const textCtx = textCanvas.getContext('2d') as Context2DLike;
  const submergedCanvas = makeCanvas(1, 1);
  const submergedCtx = submergedCanvas.getContext('2d') as Context2DLike;
  const overlayCanvas = makeCanvas(1, 1);
  const overlayCtx = overlayCanvas.getContext('2d') as Context2DLike;
  const bgCanvas = makeCanvas(1, 1);
  const bgCtx = bgCanvas.getContext('2d') as Context2DLike;
  const LIGHT_DIV = 4;
  const lightCanvas = makeCanvas(1, 1);
  const lightCtx = lightCanvas.getContext('2d') as Context2DLike;
  const glowCanvases = [makeCanvas(1, 1), makeCanvas(1, 1), makeCanvas(1, 1), makeCanvas(1, 1)];
  const glowCtxs = glowCanvases.map((c) => c.getContext('2d') as Context2DLike);
  const GLOW_DIVS = [2, 4, 8, 16];
  const GLOW_ALPHAS = [0, 0.13, 0.18, 0.22];
  const GLOW_GAIN = 0.26;
  const glowSumCanvas = makeCanvas(1, 1);
  const glowSumCtx = glowSumCanvas.getContext('2d') as Context2DLike;

  // --- Pre-baked fiery red meteor + blueish-purple water sprites ---
  const meteorGlowSprite = makeRadialSprite([
    [0, 'rgba(255, 244, 236, 0.96)'],
    [0.26, 'rgba(255, 96, 78, 0.62)'],
    [0.62, 'rgba(217, 28, 36, 0.24)'],
    [1, 'rgba(217, 28, 36, 0)'],
  ]);
  const softMeteorSprite = makeRadialSprite([
    [0, 'rgba(255, 234, 224, 0.95)'],
    [0.34, 'rgba(255, 102, 88, 0.56)'],
    [0.68, 'rgba(156, 68, 198, 0.24)'],
    [1, 'rgba(92, 86, 232, 0)'],
  ]);
  const flashSprite = makeRadialSprite([
    [0, 'rgba(255, 244, 238, 1)'],
    [0.38, 'rgba(255, 108, 92, 0.62)'],
    [0.74, 'rgba(130, 118, 255, 0.28)'],
    [1, 'rgba(84, 82, 224, 0)'],
  ]);
  const reflMeteorSprite = makeRadialSprite([
    [0, 'rgba(255, 232, 222, 0.96)'],
    [0.36, 'rgba(255, 84, 72, 0.5)'],
    [0.72, 'rgba(128, 98, 244, 0.22)'],
    [1, 'rgba(78, 82, 226, 0)'],
  ]);
  const reflWaterSprite = makeRadialSprite([
    [0, 'rgba(232, 232, 255, 0.95)'],
    [0.42, 'rgba(136, 134, 255, 0.48)'],
    [1, 'rgba(76, 84, 232, 0)'],
  ]);
  const auraSprite = makeRadialSprite(
    [
      [0, 'rgba(98, 84, 238, 0.19)'],
      [0.46, 'rgba(62, 46, 174, 0.08)'],
      [0.78, 'rgba(217, 28, 36, 0.025)'],
      [1, 'rgba(4, 3, 14, 0)'],
    ],
    256
  );
  const dropSprite = makeRadialSprite(
    [
      [0, 'rgba(238, 238, 255, 0.96)'],
      [0.5, 'rgba(148, 146, 255, 0.72)'],
      [1, 'rgba(82, 88, 236, 0)'],
    ],
    64
  );
  (() => {
    const g = dropSprite.getContext('2d') as Context2DLike;
    g.fillStyle = '#f2f0ff';
    g.beginPath();
    g.arc(32, 32, 32 * 0.327, 0, Math.PI * 2);
    g.fill();
  })();
  const sheenSprite = makeCanvas(128, 4);
  (() => {
    const g = sheenSprite.getContext('2d') as Context2DLike;
    const grad = g.createLinearGradient(0, 0, 128, 0);
    grad.addColorStop(0, 'rgba(255, 196, 216, 0)');
    grad.addColorStop(0.5, 'rgba(255, 226, 232, 1)');
    grad.addColorStop(1, 'rgba(255, 196, 216, 0)');
    g.fillStyle = grad;
    g.fillRect(0, 0, 128, 4);
  })();

  // Fiery Red 4-point Meteor sprite (baked at r = 32)
  const STAR_SPRITE_R = 32;
  const meteorSprite = makeCanvas(128, 128);
  (() => {
    const g = meteorSprite.getContext('2d') as Context2DLike;
    const r = STAR_SPRITE_R;
    g.fillStyle = 'rgba(255, 102, 82, 0.72)';
    g.beginPath();
    traceFourPointStar(g, 64, 64, r * 0.72, r * 0.14, Math.PI / 4);
    g.fill();
    g.beginPath();
    traceFourPointStar(g, 64, 64, r * 1.48, r * 0.19, 0);
    const sg = g.createRadialGradient(64, 64, 0, 64, 64, r * 1.48);
    sg.addColorStop(0, PALETTE.meteorCore);
    sg.addColorStop(0.32, '#ff6d59');
    sg.addColorStop(0.75, PALETTE.meteorBody);
    sg.addColorStop(1, PALETTE.meteorDeep);
    g.fillStyle = sg;
    g.fill();
    g.strokeStyle = PALETTE.meteorRim;
    g.lineWidth = 3.0;
    g.lineJoin = 'round';
    g.stroke();
    g.beginPath();
    g.fillStyle = PALETTE.meteorCore;
    g.arc(64, 64, r * 0.25, 0, Math.PI * 2);
    g.fill();
  })();

  const miniStarPath = new Path2D();
  traceFourPointStar(miniStarPath, 0, 0, 1, 0.18, 0);

  const glyphPaths: Record<string, Path2D> = {};
  for (const key of Object.keys(GLYPHS)) {
    const p = new Path2D();
    GLYPHS[key].trace(p);
    glyphPaths[key] = p;
  }

  // Wordmark gradients in glyph-unit space (0..100)
  const grad1 = textCtx.createLinearGradient(0, 0, 0, 100);
  grad1.addColorStop(0, '#ffffff');
  grad1.addColorStop(0.5, '#d4c4ff');
  grad1.addColorStop(1, '#7c64cc');
  const grad2 = textCtx.createLinearGradient(0, 0, 0, 100);
  grad2.addColorStop(0, '#d8a6ff');
  grad2.addColorStop(0.48, '#8641d9');
  grad2.addColorStop(1, '#4c2ec0');
  const rim1 = 'rgba(246, 238, 255, 0.45)';
  const rim2 = 'rgba(208, 166, 255, 0.52)';

  const causticGrad = textCtx.createLinearGradient(0, 1.1, 0, 0.15);
  causticGrad.addColorStop(0, 'rgba(176, 174, 255, 0.46)');
  causticGrad.addColorStop(0.45, 'rgba(112, 114, 255, 0.2)');
  causticGrad.addColorStop(1, 'rgba(78, 82, 232, 0)');

  const wetGrad = lightCtx.createLinearGradient(0, 0, 0, 1);
  wetGrad.addColorStop(0, 'rgba(236, 234, 255, 0.8)');
  wetGrad.addColorStop(0.35, 'rgba(148, 146, 255, 0.36)');
  wetGrad.addColorStop(1, 'rgba(84, 88, 234, 0)');

  const grainCanvas = makeCanvas(128, 128);
  (() => {
    const g = grainCanvas.getContext('2d') as Context2DLike;
    const img = g.createImageData(128, 128);
    const data = img.data;
    let seed = 1337;
    for (let i = 0; i < data.length; i += 4) {
      seed = (seed * 16807) % 2147483647;
      const v = seed & 255;
      data[i] = Math.min(255, v + 4);
      data[i + 1] = v;
      data[i + 2] = Math.min(255, v + 18);
      data[i + 3] = 7;
    }
    g.putImageData(img, 0, 0);
  })();

  let viewportW = Math.max(
    200,
    Math.round(options.initialWidth ?? (domCanvas ? domCanvas.clientWidth || window.innerWidth : 1280))
  );
  let viewportH = Math.max(
    160,
    Math.round(options.initialHeight ?? (domCanvas ? domCanvas.clientHeight || window.innerHeight : 720))
  );
  let viewportDpr = Math.min(
    options.initialDpr ?? (typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1),
    maxPixelRatio
  );

  let W = viewportW;
  let H = viewportH;
  let baseDpr = viewportDpr;
  let dpr = baseDpr;
  let qualityIndex = 0;
  let S = 1;
  let baseY = 0;

  let bgGrad: CanvasGradient | null = null;
  let waterGrad: CanvasGradient | null = null;
  let backGrad: CanvasGradient | null = null;

  const reducedMotionQuery =
    domCanvas && typeof window !== 'undefined' && window.matchMedia
      ? window.matchMedia('(prefers-reduced-motion: reduce)')
      : null;
  let reducedMotion = options.reducedMotion ?? (reducedMotionQuery ? reducedMotionQuery.matches : false);
  const onMotionChange = (e: MediaQueryListEvent) => {
    reducedMotion = e.matches;
  };
  reducedMotionQuery?.addEventListener?.('change', onMotionChange);

  const startFull = options.mode === 'full';
  const state = {
    mode: (options.mode ?? 'auto') as LoaderMode,
    autoPhase: 'mb' as 'mb' | 'heroFalling' | 'expanding' | 'full' | 'contracting',
    phaseTimer: 0,
    spread: startFull ? 1 : 0,
    rise: startFull ? 1 : 0,
    prevSpread: startFull ? 1 : 0,
    prevRise: startFull ? 1 : 0,
    manualT: startFull ? 1 : 0,
    showHud: options.showHud ?? true,
    showStats: options.showStats ?? false,
    hudBottomOffset: Math.max(0, options.hudBottomOffset ?? 0),
    autoLoop: options.autoLoopProgress ?? (options.progress === undefined && !options.indeterminate),
    indeterminate: Boolean(options.indeterminate),
    progress: options.progress !== undefined ? clamp01(options.progress / 100) : 0,
    targetProgress: options.progress !== undefined ? clamp01(options.progress / 100) : 0,
    displayProgress: options.progress !== undefined ? clamp01(options.progress / 100) : 0,
    customStatus: options.status ?? null,
    substatus: options.substatus ?? null,
    maxMeteors: options.maxMeteors ?? 11,
    interactive: options.interactive ?? true,
    time: 0,
    trailClock: 0,
    spawnTimer: 0,
    introFade: fadeInOnStart ? 1 : 0,
    pointerDown: false,
    pointerX: -1,
    paused: false,
    destroyed: false,
    finaleActive: false,
    finaleTime: 0,
    finaleCallbackFired: false,
    charCrossed: new Array<boolean>(LETTER_COUNT).fill(false),
    charDripped: new Array<boolean>(LETTER_COUNT).fill(false),
  };

  // --- 1D Spring-Damper Water Model ---
  const springsH = new Float32Array(SPRING_COUNT);
  const springsV = new Float32Array(SPRING_COUNT);
  const smoothH = new Float32Array(SPRING_COUNT);
  const prevSmoothH = new Float32Array(SPRING_COUNT);
  const renderH = new Float32Array(SPRING_COUNT);
  const surfY = new Float32Array(SPRING_COUNT);
  const leftDeltas = new Float32Array(SPRING_COUNT);
  const rightDeltas = new Float32Array(SPRING_COUNT);

  const TENSION = 0.024;
  const DAMPING = 0.031;
  const SPREAD = 0.22;

  const getAmbientWave = (x: number, t: number, finaleT: number) => {
    const s = S;
    const calm = reducedMotion
      ? 0.35
      : state.finaleActive
        ? Math.max(0.25, 1 - finaleT * 0.45)
        : 1;
    return (
      (Math.sin(x * 0.0095 + t * 1.35) * 3.1 * s +
        Math.sin(x * 0.021 - t * 1.95) * 1.4 * s +
        Math.cos(x * 0.0055 + t * 0.8) * 1.85 * s) *
      calm
    );
  };

  const getBackWave = (x: number, t: number) => {
    const s = S;
    const calm = reducedMotion ? 0.35 : 1;
    return (
      (Math.sin(x * 0.0085 - t * 1.05 + 1.5) * 3.8 * s +
        Math.cos(x * 0.017 + t * 1.55) * 1.75 * s) *
      calm
    );
  };

  const sampleArray = (arr: Float32Array, x: number) => {
    const u = (x / W) * (SPRING_COUNT - 1);
    const i = Math.max(0, Math.min(SPRING_COUNT - 2, Math.floor(u)));
    const f = Math.max(0, Math.min(1, u - i));
    return arr[i] * (1 - f) + arr[i + 1] * f;
  };

  const waterYSim = (x: number) =>
    baseY + getAmbientWave(x, state.time, state.finaleTime) + sampleArray(smoothH, x);
  const waterYR = (x: number) => sampleArray(surfY, x);
  const waterSlopeR = (x: number) => (waterYR(x + 5) - waterYR(x - 5)) / 10;

  const splashWater = (x: number, force: number, widthNodes = 4) => {
    const mult = (reducedMotion ? 0.35 : 1) * S;
    const idx = Math.round((x / W) * (SPRING_COUNT - 1));
    for (let offset = -widthNodes; offset <= widthNodes; offset++) {
      const i = idx + offset;
      if (i >= 0 && i < SPRING_COUNT) {
        const weight = Math.cos((offset / (widthNodes + 1)) * (Math.PI / 2));
        springsV[i] += force * mult * weight * weight;
      }
    }
  };

  const stepWater = (dt: number) => {
    const scale = dt * 60;
    const damp = state.finaleActive ? DAMPING * 1.9 : DAMPING;
    const maxDisp = 28 * S;
    for (let i = 0; i < SPRING_COUNT; i++) {
      const acc = -TENSION * springsH[i] - damp * springsV[i];
      springsV[i] += acc * scale;
      springsH[i] += springsV[i] * scale;
      if (springsH[i] > maxDisp) springsH[i] = maxDisp;
      else if (springsH[i] < -maxDisp) springsH[i] = -maxDisp;
    }
    const vf = 27 * dt;
    const hf = 24 * dt;
    for (let pass = 0; pass < 4; pass++) {
      for (let i = 0; i < SPRING_COUNT; i++) {
        if (i > 0) {
          leftDeltas[i] = SPREAD * (springsH[i] - springsH[i - 1]);
          springsV[i - 1] += leftDeltas[i] * vf;
        }
        if (i < SPRING_COUNT - 1) {
          rightDeltas[i] = SPREAD * (springsH[i] - springsH[i + 1]);
          springsV[i + 1] += rightDeltas[i] * vf;
        }
      }
      for (let i = 0; i < SPRING_COUNT; i++) {
        if (i > 0) springsH[i - 1] += leftDeltas[i] * hf;
        if (i < SPRING_COUNT - 1) springsH[i + 1] += rightDeltas[i] * hf;
      }
    }
    smoothH[0] = springsH[0];
    smoothH[SPRING_COUNT - 1] = springsH[SPRING_COUNT - 1];
    for (let i = 1; i < SPRING_COUNT - 1; i++) {
      smoothH[i] = springsH[i - 1] * 0.22 + springsH[i] * 0.56 + springsH[i + 1] * 0.22;
    }
  };

  const meteors: MeteorEntity[] = [];
  const splashes: SplashEntity[] = [];
  const droplets: DropletEntity[] = [];
  const clingingDrops: ClingingDrop[] = [];
  const ambientMotes: AmbientMote[] = [];

  const createFallingMeteor = (
    opts: Partial<MeteorEntity> & { targetX?: number; dir?: number; estFallTime?: number } = {}
  ): MeteorEntity => {
    const s = S;
    const targetX = opts.targetX ?? W * (0.12 + Math.random() * 0.76);
    // Steeper diagonal meteor entry trajectories
    const dir = opts.dir ?? (Math.random() < 0.76 ? 1 : -1);
    const vx = opts.vx ?? dir * (78 + Math.random() * 88) * s;
    const vy = opts.vy ?? (225 + Math.random() * 95) * s;
    const startY = opts.y ?? (-26 - Math.random() * 44);
    const estFallTime = opts.estFallTime ?? 0.78;
    const startX = opts.x ?? targetX - vx * estFallTime;
    const isHero = Boolean(opts.isHero);
    const size =
      opts.size ?? (isHero ? 11.2 : 5.2 + Math.random() * 5.0) * Math.min(1.25, s);
    const layer = opts.layer ?? (isHero ? 1 : Math.random() < 0.8 ? 1 : 0);
    const rotation = Math.random() * Math.PI;

    return {
      x: startX,
      y: startY,
      px: startX,
      py: startY,
      vx,
      vy,
      size,
      isHero,
      heroTriggered: false,
      rotation,
      prot: rotation,
      rotSpeed: dir * (1.5 + Math.random() * 1.4),
      bounces: 0,
      maxBounces: isHero ? 2 : 2 + Math.floor(Math.random() * 2),
      flash: isHero ? 0.72 : 0.3,
      alpha: 0.96,
      twinklePhase: Math.random() * Math.PI * 2,
      layer,
      trail: new Float32Array(TRAIL_MAX * 2),
      trailHead: 0,
      trailCount: 0,
      exiting: false,
    };
  };

  const trailLimit = (meteor: MeteorEntity) =>
    meteor.bounces === 0 ? (meteor.isHero ? TRAIL_MAX : 52) : 32;

  const pushTrail = (meteor: MeteorEntity) => {
    const h = meteor.trailHead;
    meteor.trail[h * 2] = meteor.x;
    meteor.trail[h * 2 + 1] = meteor.y;
    meteor.trailHead = (h + 1) % TRAIL_MAX;
    meteor.trailCount = Math.min(meteor.trailCount + 1, trailLimit(meteor));
  };

  const spawnSplash = (
    x: number,
    y: number,
    intensity: number,
    meteorSize: number,
    dropletCountOverride?: number
  ) => {
    const s = S;
    splashes.push({
      x,
      y,
      age: 0,
      duration: 0.78,
      radius: 6 * s,
      maxRadius: (32 + intensity * 38) * s,
      intensity,
    });
    const count =
      dropletCountOverride !== undefined
        ? dropletCountOverride
        : reducedMotion
          ? 2
          : 5 + Math.floor(intensity * 5);
    for (let i = 0; i < count; i++) {
      const angle = -Math.PI * (0.14 + Math.random() * 0.72);
      const spd = (62 + Math.random() * 112 * intensity) * s;
      const dx = x + (Math.random() - 0.5) * 10;
      const dy = y - 2;
      droplets.push({
        x: dx,
        y: dy,
        px: dx,
        py: dy,
        vx: Math.cos(angle) * spd,
        vy: Math.sin(angle) * spd,
        size: 1.4 + Math.random() * (meteorSize * 0.24),
        age: 0,
        life: 0.42 + Math.random() * 0.36,
        spin: Math.random() * Math.PI * 2,
        isEmber: Math.random() < 0.72,
      });
    }
  };

  const spawnClingingDrop = (x: number, y: number) => {
    if (reducedMotion) return;
    const s = S;
    clingingDrops.push({
      x: x + (Math.random() - 0.5) * 7,
      y,
      py: y,
      vy: 0,
      r: (1.6 + Math.random() * 1.1) * Math.min(1.2, s),
      clingTime: 0.16 + Math.random() * 0.24,
      age: 0,
      detached: false,
    });
  };

  const spawnHeroTriggerMeteor = () => {
    const s = S;
    meteors.push(
      createFallingMeteor({
        targetX: W * 0.5,
        vx: 95 * s,
        vy: 265 * s,
        y: -30,
        estFallTime: 0.72,
        isHero: true,
        layer: 1,
      })
    );
  };

  const triggerMeteorShower = (focusX?: number) => {
    const s = S;
    const cx = focusX !== undefined ? focusX : W * 0.5;
    for (let i = 0; i < 4; i++) {
      const offset = (i - 1.5) * Math.min(96, W * 0.14) + (Math.random() - 0.5) * 20;
      const tx = Math.max(W * 0.08, Math.min(W * 0.92, cx + offset));
      meteors.push(
        createFallingMeteor({
          targetX: tx,
          y: -20 - i * 36 * s,
          vy: (240 + Math.random() * 62) * s,
          layer: 1,
        })
      );
    }
    while (meteors.length > state.maxMeteors + 7) meteors.shift();
  };

  const initEntities = () => {
    meteors.length = 0;
    ambientMotes.length = 0;
    const s = S;
    const initialCount = reducedMotion ? 3 : 5;
    for (let i = 0; i < initialCount; i++) {
      const tx = W * (0.15 + (i / Math.max(1, initialCount - 1)) * 0.7);
      meteors.push(
        createFallingMeteor({
          targetX: tx,
          y: -24 + i * 40 * s,
          vy: (205 + Math.random() * 72) * s,
        })
      );
    }
    for (let i = 0; i < 26; i++) {
      const x = Math.random() * W;
      const y = Math.random() * baseY;
      ambientMotes.push({
        x,
        y,
        px: x,
        py: y,
        r: 0.7 + Math.random() * 1.25,
        phase: Math.random() * Math.PI * 2,
        speedY: 4.5 + Math.random() * 6.5,
        driftX: (Math.random() - 0.5) * 5,
        isRed: i % 3 === 0,
      });
    }
  };

  const simLayout = createLayout();
  const renderLayout = createLayout();

  const computeLayout = (
    out: WordLayout,
    spread: number,
    rise: number,
    t: number,
    finaleT: number
  ) => {
    const s = S;
    const waterY = baseY;
    const unitScaleBase = Math.min((W * 0.78) / WORD.fullUnitsW, (H * 0.185) / 100, 1.1);
    const g = unitScaleBase * lerp(1.24, 1.0, spread);
    const capH = 100 * g;
    const finaleLift = state.finaleActive ? easeOutQuint(clamp01(finaleT / 1.4)) * 12 * s : 0;
    const breathY = Math.sin(t * 1.35) * (reducedMotion ? 0.6 : 2.1 * s);
    const topY = waterY - capH * 1.06 + breathY - finaleLift;

    const midSpan = lerp(MB_GAP_U, WORD.totalEteor, spread);
    const tailSpan = lerp(0, WORD.totalOunce, spread);
    const totalU = GLYPHS.M.w + midSpan + GLYPHS.B.w + tailSpan;
    const xM = -totalU * 0.5;
    const xB = xM + GLYPHS.M.w + midSpan;
    const emergeDepthU = (waterY - topY + capH * 0.25) / g;

    out.g = g;
    out.capH = capH;
    out.topY = topY;
    out.midY = topY + capH * 0.5;
    out.xM = xM;
    out.xB = xB;
    out.totalU = totalU;
    out.screenTotalW = totalU * g;
    out.screenStartX = W * 0.5 - out.screenTotalW * 0.5;

    for (let i = 0; i < LETTER_COUNT; i++) {
      const isOunce = i >= ETEOR_CHARS.length;
      const k = isOunce ? i - ETEOR_CHARS.length : i;
      const ch = LETTER_CHARS[i];
      const delay = (isOunce ? 0.03 : 0) + k * 0.068;
      const charU = rise > 0.002 ? clamp01((rise - delay) / 0.66) : 0;
      const localY = (1 - easeOutQuint(charU)) * emergeDepthU;
      const localX = isOunce
        ? xB + GLYPHS.B.w + (WORD.ounceOffsets[k] / WORD.totalOunce) * tailSpan
        : xM + GLYPHS.M.w + (WORD.eteorOffsets[k] / WORD.totalEteor) * midSpan;
      out.charU[i] = charU;
      out.localX[i] = localX;
      out.localY[i] = localY;
      out.screenX[i] = W * 0.5 + (localX + GLYPHS[ch].w * 0.5) * g;
      out.bottomY[i] = topY + (localY + 100) * g;
    }
  };

  let surfacePath = new Path2D();
  let waterBodyPath = new Path2D();
  let aboveClipPath = new Path2D();

  const traceSurface = (p: Path2D, i0: number, i1: number, off: number, move: boolean) => {
    const step = W / (SPRING_COUNT - 1);
    if (move) p.moveTo(i0 * step, surfY[i0] + off);
    else p.lineTo(i0 * step, surfY[i0] + off);
    for (let i = i0 + 1; i <= i1; i++) {
      const px = (i - 1) * step;
      const py = surfY[i - 1] + off;
      const x = i * step;
      const y = surfY[i] + off;
      p.quadraticCurveTo(px, py, (px + x) * 0.5, (py + y) * 0.5);
    }
    p.lineTo(i1 * step, surfY[i1] + off);
  };

  const buildSurface = (t: number, finaleT: number) => {
    const step = W / (SPRING_COUNT - 1);
    for (let i = 0; i < SPRING_COUNT; i++) {
      surfY[i] = baseY + getAmbientWave(i * step, t, finaleT) + renderH[i];
    }
    const last = SPRING_COUNT - 1;
    surfacePath = new Path2D();
    traceSurface(surfacePath, 0, last, 0, true);

    waterBodyPath = new Path2D();
    waterBodyPath.moveTo(-2, H + 2);
    waterBodyPath.lineTo(-2, surfY[0]);
    traceSurface(waterBodyPath, 0, last, 0, false);
    waterBodyPath.lineTo(W + 2, surfY[last]);
    waterBodyPath.lineTo(W + 2, H + 2);
    waterBodyPath.closePath();

    aboveClipPath = new Path2D();
    aboveClipPath.moveTo(-4, -4);
    aboveClipPath.lineTo(-4, surfY[0] + 1.5);
    traceSurface(aboveClipPath, 0, last, 1.5, false);
    aboveClipPath.lineTo(W + 4, surfY[last] + 1.5);
    aboveClipPath.lineTo(W + 4, -4);
    aboveClipPath.closePath();
  };

  const textRect = { x: 0, y: 0, w: 0, h: 0 };
  const prevTextRect = { x: 0, y: 0, w: 0, h: 0 };
  let submergedDirty = false;
  let hasSubmerged = false;

  const setDeviceRect = (
    r: { x: number; y: number; w: number; h: number },
    x0: number,
    y0: number,
    x1: number,
    y1: number
  ) => {
    const cw = canvas.width;
    const ch = canvas.height;
    const a = Math.max(0, Math.floor((x0 * dpr) / 16) * 16);
    const b = Math.max(0, Math.floor((y0 * dpr) / 16) * 16);
    const c = Math.min(cw, Math.ceil((x1 * dpr) / 16) * 16);
    const d = Math.min(ch, Math.ceil((y1 * dpr) / 16) * 16);
    r.x = a;
    r.y = b;
    r.w = Math.max(0, c - a);
    r.h = Math.max(0, d - b);
  };

  const clearUnion = (
    c: Context2DLike,
    a: { x: number; y: number; w: number; h: number },
    b: { x: number; y: number; w: number; h: number }
  ) => {
    const x0 = Math.min(a.x, b.w > 0 ? b.x : a.x);
    const y0 = Math.min(a.y, b.h > 0 ? b.y : a.y);
    const x1 = Math.max(a.x + a.w, b.x + b.w);
    const y1 = Math.max(a.y + a.h, b.y + b.h);
    c.setTransform(1, 0, 0, 1, 0, 0);
    c.clearRect(x0, y0, x1 - x0, y1 - y0);
  };

  const renderBrandTextBuffers = (L: WordLayout, t: number, finaleT: number) => {
    const s = S;
    const g = L.g;
    const capH = L.capH;
    const topY = L.topY;
    const midY = L.midY;
    const waterY = baseY;
    const sx0 = L.screenStartX;
    const sw = L.screenTotalW;

    prevTextRect.x = textRect.x;
    prevTextRect.y = textRect.y;
    prevTextRect.w = textRect.w;
    prevTextRect.h = textRect.h;
    setDeviceRect(
      textRect,
      sx0 - capH * 0.9,
      topY - capH * 0.55,
      sx0 + sw + capH * 0.9,
      waterY + 40 * s + capH * 0.2
    );
    clearUnion(textCtx, textRect, prevTextRect);

    const rise = lerp(state.prevRise, state.rise, 1);
    hasSubmerged = false;
    if (submergedDirty) {
      submergedCtx.setTransform(1, 0, 0, 1, 0, 0);
      submergedCtx.clearRect(0, 0, submergedCanvas.width, submergedCanvas.height);
      submergedDirty = false;
    }
    let anySub = false;
    for (let i = 0; i < LETTER_COUNT; i++) {
      if (L.charU[i] > 0.005 && L.charU[i] < 0.96) anySub = true;
    }
    if (anySub && rise > 0.0) {
      hasSubmerged = true;
      submergedDirty = true;
      for (let i = 0; i < LETTER_COUNT; i++) {
        const u = L.charU[i];
        if (u <= 0.005 || u >= 0.96) continue;
        submergedCtx.globalAlpha = smoothstep(u * 2.4);
        submergedCtx.setTransform(
          dpr * g,
          0,
          0,
          dpr * g,
          dpr * (W * 0.5 + L.localX[i] * g),
          dpr * (topY + L.localY[i] * g)
        );
        submergedCtx.fillStyle =
          i < ETEOR_CHARS.length ? 'rgba(196, 146, 255, 0.34)' : 'rgba(148, 82, 245, 0.38)';
        submergedCtx.fill(glyphPaths[LETTER_CHARS[i]]);
      }
      submergedCtx.globalAlpha = 1;
    }

    textCtx.save();
    textCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    textCtx.clip(aboveClipPath);
    textCtx.lineJoin = 'round';
    textCtx.lineWidth = (1.4 * s) / g;

    const drawGlyph = (
      ch: string,
      lx: number,
      ly: number,
      fill: CanvasGradient,
      rim: string,
      a: number
    ) => {
      if (a <= 0.004) return;
      const p = glyphPaths[ch];
      textCtx.globalAlpha = a;
      textCtx.setTransform(
        dpr * g,
        0,
        0,
        dpr * g,
        dpr * (W * 0.5 + lx * g),
        dpr * (topY + ly * g)
      );
      textCtx.fillStyle = fill;
      textCtx.fill(p);
      textCtx.strokeStyle = rim;
      textCtx.stroke(p);
    };

    for (let i = 0; i < LETTER_COUNT; i++) {
      const u = L.charU[i];
      if (u <= 0.005) continue;
      const isMeteorWord = i < ETEOR_CHARS.length;
      drawGlyph(
        LETTER_CHARS[i],
        L.localX[i],
        L.localY[i],
        isMeteorWord ? grad1 : grad2,
        isMeteorWord ? rim1 : rim2,
        smoothstep(u * 2.2)
      );
    }
    drawGlyph('M', L.xM, 0, grad1, rim1, 1);
    drawGlyph('B', L.xB, 0, grad2, rim2, 1);
    textCtx.restore();

    // Pass C: Purple caustic bands + crimson meteor specular reflections inside glyphs
    textCtx.save();
    textCtx.globalCompositeOperation = 'source-atop';
    textCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    const causticY = topY + capH * 0.62;
    textCtx.strokeStyle = 'rgb(238, 212, 255)';
    for (let band = 0; band < 3; band++) {
      const phase = t * (1.6 + band * 0.5) + band * 2.1;
      textCtx.beginPath();
      const xs = sx0 - 28;
      const xe = sx0 + sw + 28;
      for (let x = xs; x <= xe + 7.99; x += 8) {
        const wy =
          causticY +
          band * 6.5 +
          Math.sin(x * 0.032 + phase) * 5.0 +
          Math.cos(x * 0.018 - phase * 0.7) * 3.0;
        if (x === xs) textCtx.moveTo(x, wy);
        else textCtx.lineTo(x, wy);
      }
      textCtx.globalAlpha = 0.16 - band * 0.034;
      textCtx.lineWidth = 4 - band * 0.85;
      textCtx.stroke();
    }

    const ls = dpr / LIGHT_DIV;
    lightCtx.setTransform(1, 0, 0, 1, 0, 0);
    lightCtx.globalAlpha = 1;
    lightCtx.clearRect(0, 0, lightCanvas.width, lightCanvas.height);

    lightCtx.setTransform(ls, 0, 0, ls * capH, 0, ls * topY);
    lightCtx.fillStyle = causticGrad;
    lightCtx.fillRect(sx0 - 28, -12 / capH, sw + 56, (capH + 44) / capH);

    for (const meteor of meteors) {
      if (meteor.alpha <= 0.02) continue;
      const x = lerp(meteor.px, meteor.x, frameAlpha);
      const y = lerp(meteor.py, meteor.y, frameAlpha);
      const dy = Math.abs(y - midY);
      const proximity = Math.max(0, 1 - dy / (capH * 2.4));
      const heroBoost = meteor.isHero ? 0.35 : 0;
      const fallingBoost = meteor.bounces === 0 ? 0.24 : 0;
      const boost = 0.34 + proximity * 0.66 + meteor.flash * 0.62 + fallingBoost + heroBoost;
      const reflAlpha = Math.min(1, meteor.alpha * boost * (meteor.layer === 1 ? 0.96 : 0.66));

      const glowR = capH * (0.78 + meteor.size * 0.044 + meteor.flash * 0.5);
      const ry = midY + (y - midY) * 0.56;
      lightCtx.setTransform(ls, 0, 0, ls, 0, 0);
      lightCtx.globalAlpha = reflAlpha;
      lightCtx.drawImage(softMeteorSprite, x - glowR, ry - glowR, glowR * 2, glowR * 2);

      const sheenW = capH * (0.3 + meteor.flash * 0.16);
      lightCtx.globalAlpha = Math.min(0.84, reflAlpha * 0.68);
      lightCtx.setTransform(ls, 0, -0.34 * ls, ls, ls * x, ls * midY);
      lightCtx.drawImage(sheenSprite, -sheenW, -capH * 0.85, sheenW * 2, capH * 1.7);
    }

    lightCtx.setTransform(ls, 0, 0, ls, 0, 0);
    for (const sp of splashes) {
      const prog = sp.age / sp.duration;
      const fade = Math.pow(1 - prog, 1.55);
      const sweepY = topY + capH * 1.15 - prog * capH * 1.45;
      const rad = capH * (0.75 + prog * 0.72);
      const a = 0.92 * fade * sp.intensity;
      if (a <= 0.004) continue;
      lightCtx.globalAlpha = Math.min(1, a);
      lightCtx.drawImage(flashSprite, sp.x - rad, sweepY - rad, rad * 2, rad * 2);
    }

    const riseMotion = Math.sin(clamp01(lerp(state.prevRise, state.rise, frameAlpha)) * Math.PI);
    if (riseMotion > 0.02) {
      const y0 = waterY + 4;
      const y1 = waterY - capH * 0.55;
      lightCtx.setTransform(ls, 0, 0, ls * (y1 - y0), 0, ls * y0);
      lightCtx.globalAlpha = riseMotion;
      lightCtx.fillStyle = wetGrad;
      const ry0 = (waterY - capH * 0.65 - y0) / (y1 - y0);
      const ry1 = (waterY + capH * 0.1 - y0) / (y1 - y0);
      lightCtx.fillRect(sx0 - 24, Math.min(ry0, ry1), sw + 48, Math.abs(ry1 - ry0));
    }

    if (state.finaleActive) {
      const fp = clamp01(finaleT / 1.15);
      const sweepX = lerp(sx0 - capH * 1.2, sx0 + sw + capH * 1.2, easeInOutCubic(fp));
      const sweepA = Math.sin(fp * Math.PI);
      if (sweepA > 0.01) {
        const fw = capH * 0.85;
        lightCtx.globalAlpha = 0.95 * sweepA;
        lightCtx.setTransform(ls, 0, -0.32 * ls, ls, ls * sweepX, ls * midY);
        lightCtx.drawImage(sheenSprite, -fw, -capH, fw * 2, capH * 2);
      }
    }

    const r = textRect;
    if (r.w > 0 && r.h > 0) {
      textCtx.setTransform(1, 0, 0, 1, 0, 0);
      textCtx.globalAlpha = 1;
      textCtx.drawImage(
        lightCanvas,
        r.x / LIGHT_DIV,
        r.y / LIGHT_DIV,
        r.w / LIGHT_DIV,
        r.h / LIGHT_DIV,
        r.x,
        r.y,
        r.w,
        r.h
      );
    }

    textCtx.restore();
  };

  const prevGlowRect = { x: 0, y: 0, w: 0, h: 0 };
  const compositeTextWithGlow = () => {
    const r = textRect;
    if (r.w <= 0 || r.h <= 0) return;
    const ux = Math.min(r.x, prevGlowRect.w > 0 ? prevGlowRect.x : r.x);
    const uy = Math.min(r.y, prevGlowRect.h > 0 ? prevGlowRect.y : r.y);
    const ux1 = Math.max(r.x + r.w, prevGlowRect.x + prevGlowRect.w);
    const uy1 = Math.max(r.y + r.h, prevGlowRect.y + prevGlowRect.h);
    let src: CanvasLike = textCanvas;
    let srcDiv = 1;
    for (let k = 0; k < glowCanvases.length; k++) {
      const div = GLOW_DIVS[k];
      const gc = glowCtxs[k];
      gc.setTransform(1, 0, 0, 1, 0, 0);
      gc.clearRect(ux / div - 1, uy / div - 1, (ux1 - ux) / div + 2, (uy1 - uy) / div + 2);
      gc.drawImage(
        src,
        r.x / srcDiv,
        r.y / srcDiv,
        r.w / srcDiv,
        r.h / srcDiv,
        r.x / div,
        r.y / div,
        r.w / div,
        r.h / div
      );
      src = glowCanvases[k];
      srcDiv = div;
    }
    prevGlowRect.x = r.x;
    prevGlowRect.y = r.y;
    prevGlowRect.w = r.w;
    prevGlowRect.h = r.h;

    const SD = GLOW_DIVS[1];
    glowSumCtx.setTransform(1, 0, 0, 1, 0, 0);
    glowSumCtx.globalCompositeOperation = 'source-over';
    glowSumCtx.globalAlpha = 1;
    glowSumCtx.clearRect(ux / SD - 1, uy / SD - 1, (ux1 - ux) / SD + 2, (uy1 - uy) / SD + 2);
    glowSumCtx.globalCompositeOperation = 'lighter';
    for (let k = 1; k < glowCanvases.length; k++) {
      const div = GLOW_DIVS[k];
      glowSumCtx.globalAlpha = GLOW_ALPHAS[k] / GLOW_GAIN;
      glowSumCtx.drawImage(
        glowCanvases[k],
        r.x / div,
        r.y / div,
        r.w / div,
        r.h / div,
        r.x / SD,
        r.y / SD,
        r.w / SD,
        r.h / SD
      );
    }
    glowSumCtx.globalCompositeOperation = 'source-over';
    glowSumCtx.globalAlpha = 1;

    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalCompositeOperation = 'lighter';
    ctx.globalAlpha = GLOW_GAIN;
    ctx.drawImage(
      glowSumCanvas,
      r.x / SD,
      r.y / SD,
      r.w / SD,
      r.h / SD,
      r.x,
      r.y,
      r.w,
      r.h
    );
    ctx.globalCompositeOperation = 'source-over';
    ctx.globalAlpha = 1;
    ctx.drawImage(textCanvas, r.x, r.y, r.w, r.h, r.x, r.y, r.w, r.h);
    ctx.restore();
  };

  const fillRoundRect = (
    c: Context2DLike,
    x: number,
    y: number,
    w: number,
    h: number,
    r: number
  ) => {
    const radius = Math.min(r, w * 0.5, h * 0.5);
    c.beginPath();
    c.moveTo(x + radius, y);
    c.arcTo(x + w, y, x + w, y + h, radius);
    c.arcTo(x + w, y + h, x, y + h, radius);
    c.arcTo(x, y + h, x, y, radius);
    c.arcTo(x, y, x + w, y, radius);
    c.closePath();
    c.fill();
  };

  const trailXs = new Float32Array(TRAIL_MAX + 1);
  const trailYs = new Float32Array(TRAIL_MAX + 1);
  let frameAlpha = 1;

  const drawMeteor = (meteor: MeteorEntity, t: number) => {
    const a = frameAlpha;
    const x = lerp(meteor.px, meteor.x, a);
    const y = lerp(meteor.py, meteor.y, a);
    const rot = lerp(meteor.prot, meteor.rotation, a);
    const twinkle = 0.88 + 0.12 * Math.sin(t * 7.8 + meteor.twinklePhase);
    const isFalling = meteor.bounces === 0;
    const r = meteor.size * (1 + meteor.flash * 0.52) * twinkle;
    const alpha = Math.max(0, Math.min(1, meteor.alpha));
    if (alpha <= 0.003) return;

    // Fiery crimson -> ember-orange -> incandescent white velocity trail
    const n = meteor.trailCount;
    if (n >= 3) {
      const start = (meteor.trailHead - n + TRAIL_MAX) % TRAIL_MAX;
      for (let j = 0; j < n; j++) {
        const idx = (start + j) % TRAIL_MAX;
        trailXs[j] = meteor.trail[idx * 2];
        trailYs[j] = meteor.trail[idx * 2 + 1];
      }
      trailXs[n] = x;
      trailYs[n] = y;
      const m = n + 1;
      const tailAlpha = isFalling ? (meteor.isHero ? 0.92 : 0.78) : 0.54;
      const tailWidth = isFalling
        ? meteor.size * (meteor.isHero ? 0.54 : 0.46)
        : meteor.size * 0.34;
      ctx.lineCap = 'butt';
      ctx.lineJoin = 'round';
      for (let b = 0; b < TRAIL_BUCKETS; b++) {
        const j0 = Math.floor((b * (m - 1)) / TRAIL_BUCKETS);
        const j1 = Math.floor(((b + 1) * (m - 1)) / TRAIL_BUCKETS);
        if (j1 <= j0) continue;
        const ratio = (b + 1) / TRAIL_BUCKETS;
        const sa = Math.pow(ratio, 1.72) * tailAlpha * alpha;
        if (sa <= 0.004) continue;
        // Shift color along tail from deep crimson -> bright scarlet -> hot peach-white head
        const red = 255;
        const green = Math.round(lerp(36, 178, ratio * ratio));
        const blue = Math.round(lerp(42, 152, ratio * ratio));
        ctx.strokeStyle = `rgb(${red}, ${green}, ${blue})`;
        ctx.globalAlpha = sa;
        ctx.lineWidth = Math.max(0.75, ratio * tailWidth);
        ctx.beginPath();
        ctx.moveTo(trailXs[j0], trailYs[j0]);
        for (let j = j0 + 1; j <= j1; j++) ctx.lineTo(trailXs[j], trailYs[j]);
        ctx.stroke();
      }
    }

    const bloomR =
      r * (3.0 + meteor.flash * 1.55 + (meteor.isHero ? 0.85 : 0) + (isFalling ? 0.35 : 0));
    ctx.globalAlpha = alpha * (meteor.isHero ? 1 : 0.92);
    ctx.drawImage(meteorGlowSprite, x - bloomR, y - bloomR, bloomR * 2, bloomR * 2);

    const k = r / STAR_SPRITE_R;
    const cs = Math.cos(rot) * k * dpr;
    const sn = Math.sin(rot) * k * dpr;
    ctx.globalAlpha = Math.min(1, alpha * 1.05);
    ctx.setTransform(cs, sn, -sn, cs, x * dpr, y * dpr);
    ctx.drawImage(meteorSprite, -64, -64, 128, 128);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.globalAlpha = 1;
  };

  const renderWater = (L: WordLayout, t: number) => {
    const s = S;
    const a = frameAlpha;
    const capH = L.capH;

    // Back purple wave layer
    const backFill = new Path2D();
    const backLine = new Path2D();
    backFill.moveTo(0, H);
    for (let x = 0; ; x += 10) {
      const xx = Math.min(x, W);
      const y = baseY - 6 + getBackWave(xx, t) + sampleArray(renderH, xx) * 0.32;
      backFill.lineTo(xx, y);
      if (xx === 0) backLine.moveTo(xx, y);
      else backLine.lineTo(xx, y);
      if (xx >= W) break;
    }
    backFill.lineTo(W, H);
    backFill.closePath();
    ctx.fillStyle = backGrad!;
    ctx.fill(backFill);
    ctx.strokeStyle = 'rgba(132, 134, 255, 0.34)';
    ctx.lineWidth = 1.2;
    ctx.stroke(backLine);

    ctx.save();
    ctx.clip(waterBodyPath);
    ctx.fillStyle = waterGrad!;
    ctx.fillRect(0, baseY - 48, W, H - baseY + 52);

    const rx0d = Math.max(0, Math.floor((L.screenStartX - 40) * dpr));
    const rx1d = Math.min(canvas.width, Math.ceil((L.screenStartX + L.screenTotalW + 40) * dpr));
    const rwd = rx1d - rx0d;
    const stripD = Math.max(2, Math.round((capH * dpr) / 55));
    const chD = canvas.height;

    if (hasSubmerged && rwd > 0) {
      const maxSubD = Math.min(chD - baseY * dpr - 6 * dpr, capH * 1.45 * dpr);
      const topD = Math.round(baseY * dpr);
      for (let dd = 0; dd < maxSubD; dd += stripD) {
        const yD = topD + dd;
        if (yD + stripD >= chD) break;
        const d = dd / dpr;
        const prog = dd / maxSubD;
        const shift =
          Math.sin(d * 0.2 - t * 4.4) * (2.0 + prog * 7.0) + Math.cos(d * 0.09 + t * 2.4) * 1.6;
        ctx.globalAlpha = Math.pow(1 - prog, 1.35) * 0.78;
        ctx.setTransform(1, 0, 0, 1, shift * dpr, 0);
        ctx.drawImage(submergedCanvas, rx0d, yD, rwd, stripD, rx0d, yD, rwd, stripD);
      }
    }

    if (rwd > 0 && state.mode !== 'water') {
      const maxReflD = Math.min(chD - (baseY + 10) * dpr, capH * 1.25 * dpr);
      const mirrorD = Math.round((baseY + 1) * dpr);
      const slope = waterSlopeR(W * 0.5);
      const srcH = stripD * 1.08;
      for (let dd = 0; dd < maxReflD; dd += stripD) {
        const progress = dd / maxReflD;
        const srcTop = mirrorD - (dd + stripD) * 1.08;
        if (srcTop < 0) break;
        const d = dd / dpr;
        const shift =
          Math.sin(d * 0.16 - t * 3.6) * (1.2 + progress * 7.0) +
          Math.cos(d * 0.07 + t * 2.0) * (0.8 + progress * 2.5) +
          slope * 16 * (1 - progress * 0.5);
        ctx.globalAlpha = Math.pow(1 - progress, 1.45) * 0.36;
        ctx.setTransform(1, 0, 0, -1, shift * dpr, 2 * (mirrorD + dd) + stripD);
        ctx.drawImage(textCanvas, rx0d, srcTop, rwd, srcH, rx0d, mirrorD + dd, rwd, stripD);
      }
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.globalAlpha = 1;

    // Fiery red meteor reflections shimmering in purple water
    for (const meteor of meteors) {
      const x = lerp(meteor.px, meteor.x, a);
      const y = lerp(meteor.py, meteor.y, a);
      const wy = waterYR(x);
      const distAbove = Math.max(0, wy - y);
      const fade = Math.max(0, 1 - distAbove / (H * 0.62)) * meteor.alpha;
      if (fade <= 0.02) continue;
      const ry = wy + distAbove * 0.55 + 5;
      const stretchX = meteor.size * (1.45 + distAbove * 0.015);
      const stretchY = meteor.size * (2.6 + distAbove * 0.028);
      const rad = Math.max(stretchX, stretchY);
      const cx = x + waterSlopeR(x) * 18;
      ctx.globalAlpha = Math.min(1, 0.66 * fade);
      ctx.setTransform(dpr * 1.25, 0, 0, dpr * 0.55, dpr * cx, dpr * ry);
      ctx.drawImage(reflMeteorSprite, -rad, -rad, rad * 2, rad * 2);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    // Subtle blueish-purple caustic lines under surface
    ctx.strokeStyle = 'rgb(152, 156, 255)';
    for (let k = 0; k < 3; k++) {
      const cy = baseY + (18 + k * 24) * s;
      ctx.beginPath();
      for (let x = 0; ; x += 12) {
        const xx = Math.min(x, W);
        const y =
          cy +
          Math.sin(xx * 0.02 + t * (1.45 + k * 0.3) + k) * 4.5 +
          sampleArray(renderH, xx) * (0.4 - k * 0.08);
        if (xx === 0) ctx.moveTo(xx, y);
        else ctx.lineTo(xx, y);
        if (xx >= W) break;
      }
      ctx.globalAlpha = 0.12 - k * 0.028;
      ctx.lineWidth = 1.6 - k * 0.28;
      ctx.stroke();
    }
    ctx.globalAlpha = 1;
    ctx.restore();

    // Glowing blueish-purple water crest + dynamic crimson meteor glints
    ctx.lineJoin = 'round';
    ctx.lineCap = 'round';
    ctx.strokeStyle = 'rgba(92, 98, 255, 0.42)';
    ctx.lineWidth = 8.5;
    ctx.stroke(surfacePath);
    ctx.strokeStyle = 'rgba(154, 148, 255, 0.78)';
    ctx.lineWidth = 2.6;
    ctx.stroke(surfacePath);
    ctx.strokeStyle = 'rgba(234, 232, 255, 0.9)';
    ctx.lineWidth = 1.4;
    ctx.stroke(surfacePath);

    ctx.globalCompositeOperation = 'lighter';
    const step = W / (SPRING_COUNT - 1);
    for (const meteor of meteors) {
      const x = lerp(meteor.px, meteor.x, a);
      const y = lerp(meteor.py, meteor.y, a);
      const wy = waterYR(x);
      const dist = Math.max(0, wy - y);
      const proximity = Math.pow(Math.max(0, 1 - dist / (H * 0.52)), 1.6);
      const power = (proximity * 0.85 + meteor.flash * 0.68) * meteor.alpha;
      if (power <= 0.04) continue;
      const span = ((meteor.isHero ? 170 : 108) + meteor.flash * 56) * s;
      const i0 = Math.max(0, Math.floor((x - span) / step));
      const i1 = Math.min(SPRING_COUNT - 1, Math.ceil((x + span) / step));
      if (i1 <= i0) continue;
      const seg = new Path2D();
      traceSurface(seg, i0, i1, 0, true);
      const glintGrad = ctx.createLinearGradient(x - span, 0, x + span, 0);
      glintGrad.addColorStop(0, 'rgba(255, 86, 74, 0)');
      glintGrad.addColorStop(0.5, 'rgba(255, 198, 186, 1)');
      glintGrad.addColorStop(1, 'rgba(255, 86, 74, 0)');
      ctx.globalAlpha = Math.min(1, power);
      ctx.strokeStyle = glintGrad;
      ctx.lineWidth = 2.8 + power * 2.4;
      ctx.stroke(seg);
    }
    ctx.globalCompositeOperation = 'source-over';
    ctx.globalAlpha = 1;

    // Water-break purple glows where letters emerge
    for (let i = 0; i < LETTER_COUNT; i++) {
      const u = L.charU[i];
      if (u <= 0.08 || u >= 0.72) continue;
      const intensity = Math.sin(((u - 0.08) / 0.64) * Math.PI);
      const gx = L.screenX[i];
      const wy = waterYR(gx);
      const rad = 22 * s * intensity;
      if (rad <= 0.5) continue;
      ctx.globalAlpha = 0.74 * intensity;
      ctx.setTransform(dpr * 1.4, 0, 0, dpr * 0.38, dpr * gx, dpr * wy);
      ctx.drawImage(reflWaterSprite, -rad, -rad, rad * 2, rad * 2);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    // Impact splash rings blending hot crimson -> lavender purple
    for (const sp of splashes) {
      const prog = sp.age / sp.duration;
      const ease = 1 - Math.pow(1 - prog, 2.2);
      const rx = sp.radius + (sp.maxRadius - sp.radius) * ease;
      const ry = rx * 0.22;
      const sa = Math.pow(1 - prog, 1.45) * 0.92 * sp.intensity;
      const wy = waterYR(sp.x);
      ctx.strokeStyle = prog < 0.38 ? 'rgb(255, 134, 118)' : 'rgb(176, 178, 255)';
      ctx.globalAlpha = Math.min(1, sa);
      ctx.lineWidth = Math.max(0.85, 2.5 * (1 - prog));
      ctx.beginPath();
      ctx.ellipse(sp.x, wy + 1, rx, ry, 0, 0, Math.PI * 2);
      ctx.stroke();
      if (prog < 0.38) {
        const fAlpha = (1 - prog / 0.38) * 0.94;
        const fr = 26 * sp.intensity;
        ctx.globalAlpha = fAlpha;
        ctx.drawImage(flashSprite, sp.x - fr, wy - fr, fr * 2, fr * 2);
      }
    }
    ctx.globalAlpha = 1;
  };

  const renderClingingDrops = () => {
    const a = frameAlpha;
    for (const d of clingingDrops) {
      const y = lerp(d.py, d.y, a);
      const stretch = d.detached
        ? Math.min(2.2, 1 + d.vy * 0.004)
        : 1 + (d.age / d.clingTime) * 0.45;
      const R = d.r * 2.2;
      ctx.setTransform((dpr * 1) / Math.sqrt(stretch), 0, 0, dpr * stretch, dpr * d.x, dpr * y);
      ctx.drawImage(dropSprite, -R, -R, R * 2, R * 2);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  };

  const renderDroplets = (t: number) => {
    const a = frameAlpha;
    for (let i = 0; i < droplets.length; i++) {
      const d = droplets[i];
      const x = lerp(d.px, d.x, a);
      const y = lerp(d.py, d.y, a);
      const da = Math.pow(Math.max(0, 1 - d.age / d.life), 1.25);
      if (da <= 0.004) continue;
      ctx.globalAlpha = da;
      if (d.isEmber) {
        ctx.fillStyle = d.age < d.life * 0.35 ? '#ffd4c8' : '#ff5648';
        const rot = t * 4.5 + d.spin;
        const k = d.size * 2.1 * dpr;
        const cs = Math.cos(rot) * k;
        const sn = Math.sin(rot) * k;
        ctx.setTransform(cs, sn, -sn, cs, x * dpr, y * dpr);
        ctx.fill(miniStarPath);
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      } else {
        ctx.fillStyle = 'rgb(186, 188, 255)';
        ctx.beginPath();
        ctx.arc(x, y, d.size, 0, Math.PI * 2);
        ctx.fill();
      }
    }
    ctx.globalAlpha = 1;
  };

  const renderLoadingHud = (t: number) => {
    if (!state.showHud) return;
    const barW = Math.min(360, W * 0.64);
    const barH = 4;
    const x = (W - barW) * 0.5;
    const y = Math.max(baseY + 26, H - Math.max(52, H * 0.09) - state.hudBottomOffset);

    if (state.substatus) {
      ctx.font = `500 12px system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif`;
      ctx.textBaseline = 'bottom';
      ctx.textAlign = 'center';
      ctx.fillStyle = 'rgba(216, 192, 246, 0.78)';
      ctx.fillText(state.substatus, W * 0.5, y - 12);
    }

    ctx.fillStyle = 'rgba(134, 65, 217, 0.2)';
    fillRoundRect(ctx, x, y, barW, barH, 999);

    const clamped = clamp01(state.displayProgress);
    const pct = Math.round(clamped * 100);
    const phase = state.finaleActive
      ? (state.customStatus ?? 'Ready')
      : (state.customStatus ??
        LOADING_PHASES[Math.min(LOADING_PHASES.length - 1, Math.floor(clamped * LOADING_PHASES.length))]);

    if (state.indeterminate && !state.finaleActive) {
      const segW = barW * 0.34;
      const cycle = (t * 0.68) % 1;
      const travel = easeInOutSine(cycle < 0.5 ? cycle * 2 : (1 - cycle) * 2);
      const segX = x + travel * (barW - segW);
      const sweepGrad = ctx.createLinearGradient(segX, 0, segX + segW, 0);
      sweepGrad.addColorStop(0, 'rgba(134, 65, 217, 0.12)');
      sweepGrad.addColorStop(0.5, 'rgba(186, 114, 255, 0.96)');
      sweepGrad.addColorStop(1, '#ff5d52');
      ctx.fillStyle = sweepGrad;
      fillRoundRect(ctx, segX, y, segW, barH, 999);
      const tipX = cycle < 0.5 ? segX + segW : segX;
      ctx.drawImage(meteorGlowSprite, tipX - 13, y + barH * 0.5 - 13, 26, 26);
    } else {
      const fillW = Math.max(8, barW * clamped);
      const fillGrad = ctx.createLinearGradient(x, 0, x + fillW, 0);
      fillGrad.addColorStop(0, 'rgba(110, 42, 198, 0.9)');
      fillGrad.addColorStop(0.76, 'rgba(186, 112, 255, 0.96)');
      fillGrad.addColorStop(1, '#ff5d52');
      ctx.fillStyle = fillGrad;
      fillRoundRect(ctx, x, y, fillW, barH, 999);
      const tipX = x + fillW;
      ctx.drawImage(meteorGlowSprite, tipX - 13, y + barH * 0.5 - 13, 26, 26);
    }

    ctx.font = `500 13px system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif`;
    ctx.textBaseline = 'top';
    ctx.textAlign = 'left';
    ctx.fillStyle = state.finaleActive ? 'rgba(244, 232, 255, 0.96)' : 'rgba(218, 196, 246, 0.82)';
    ctx.fillText(phase, x, y + 12);

    if (!state.indeterminate || state.finaleActive) {
      ctx.textAlign = 'right';
      ctx.font = `600 13px ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace`;
      ctx.fillStyle = 'rgba(246, 234, 255, 0.94)';
      ctx.fillText(`${pct}%`, x + barW, y + 12);
    }
  };

  const stats = { fps: 0, workMs: 0, frames: 0, windowStart: 0, text: '', textW: 0 };
  let workEma = 0;

  const renderStats = () => {
    if (!state.showStats) return;
    ctx.font = `600 12px ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace`;
    ctx.textBaseline = 'middle';
    ctx.textAlign = 'left';
    if (!stats.text) {
      stats.text = `-- FPS · sim ${simHz} Hz`;
      stats.textW = ctx.measureText(stats.text).width;
    }
    ctx.fillStyle = 'rgba(10, 4, 20, 0.68)';
    fillRoundRect(ctx, 10, 10, stats.textW + 18, 24, 7);
    ctx.fillStyle =
      stats.fps >= targetFps * 0.95 ? 'rgba(214, 166, 255, 0.95)' : 'rgba(255, 190, 184, 0.92)';
    ctx.fillText(stats.text, 19, 22.5);
  };

  const snapshot = () => {
    state.prevSpread = state.spread;
    state.prevRise = state.rise;
    prevSmoothH.set(smoothH);
    for (const meteor of meteors) {
      meteor.px = meteor.x;
      meteor.py = meteor.y;
      meteor.prot = meteor.rotation;
    }
    for (const d of droplets) {
      d.px = d.x;
      d.py = d.y;
    }
    for (const d of clingingDrops) d.py = d.y;
    for (const m of ambientMotes) {
      m.px = m.x;
      m.py = m.y;
    }
  };

  const update = (dt: number) => {
    state.time += dt;
    const t = state.time;
    const s = S;

    let sampleTrail = false;
    state.trailClock += dt;
    if (state.trailClock >= 1 / TRAIL_HZ - 1e-6) {
      sampleTrail = true;
      state.trailClock = Math.min(state.trailClock - 1 / TRAIL_HZ, 1 / TRAIL_HZ);
    }

    if (state.introFade > 0) state.introFade = Math.max(0, state.introFade - dt / 0.8);

    if (state.finaleActive) {
      state.finaleTime += dt;
      const k = 1 - Math.exp(-6 * dt);
      state.spread += (1 - state.spread) * k;
      state.rise += (1 - state.rise) * k;
      if (state.finaleTime >= 1.95 && !state.finaleCallbackFired) {
        state.finaleCallbackFired = true;
        options.onFinish?.();
        if (state.destroyed) return;
      }
    } else if (state.mode === 'auto' || state.mode === 'expandOnce') {
      state.phaseTimer += dt;
      if (state.autoPhase === 'mb') {
        state.spread = 0;
        state.rise = 0;
        if (state.phaseTimer >= 0.85) {
          state.autoPhase = 'heroFalling';
          state.phaseTimer = 0;
          spawnHeroTriggerMeteor();
        }
      } else if (state.autoPhase === 'heroFalling') {
        state.spread = 0;
        state.rise = 0;
        if (state.phaseTimer >= 1.35) {
          state.autoPhase = 'expanding';
          state.phaseTimer = 0;
        }
      } else if (state.autoPhase === 'expanding') {
        const u = clamp01(state.phaseTimer / 1.5);
        state.spread = easeInOutCubic(clamp01(u / 0.76));
        state.rise = easeInOutSine(clamp01((u - 0.14) / 0.86));
        if (u >= 1) {
          state.autoPhase = 'full';
          state.phaseTimer = 0;
        }
      } else if (state.autoPhase === 'full') {
        state.spread = 1;
        state.rise = 1;
        if (state.mode === 'auto' && state.phaseTimer >= 3.3) {
          state.autoPhase = 'contracting';
          state.phaseTimer = 0;
        }
      } else if (state.autoPhase === 'contracting') {
        const u = clamp01(state.phaseTimer / 1.5);
        state.rise = 1 - easeInOutSine(clamp01(u / 0.76));
        state.spread = 1 - easeInOutCubic(clamp01((u - 0.18) / 0.82));
        if (u >= 1) {
          state.autoPhase = 'mb';
          state.phaseTimer = 0;
        }
      }
    } else {
      const target = state.mode === 'full' ? 1 : 0;
      const step = dt * 0.85;
      if (state.manualT < target) state.manualT = Math.min(target, state.manualT + step);
      else if (state.manualT > target) state.manualT = Math.max(target, state.manualT - step);
      const u = state.manualT;
      state.spread = easeInOutCubic(clamp01(u / 0.78));
      state.rise = easeInOutSine(clamp01((u - 0.14) / 0.86));
    }

    if (!state.finaleActive) {
      if (state.autoLoop && !state.indeterminate) {
        const speed = 0.08 + 0.06 * Math.sin(t * 1.4) * Math.sin(t * 1.4);
        state.progress += dt * speed;
        if (state.progress >= 1.0) state.progress = 0;
      } else {
        state.progress += (state.targetProgress - state.progress) * (1 - Math.exp(-8 * dt));
      }
    }
    const progressTarget = state.finaleActive ? 1 : state.progress;
    state.displayProgress += (progressTarget - state.displayProgress) * (1 - Math.exp(-10 * dt));

    stepWater(dt);

    computeLayout(simLayout, state.spread, state.rise, t, state.finaleTime);
    for (let i = 0; i < LETTER_COUNT; i++) {
      const charU = simLayout.charU[i];
      const sxp = simLayout.screenX[i];
      const aboveWater = charU >= 0.24;
      if (aboveWater !== state.charCrossed[i]) {
        state.charCrossed[i] = aboveWater;
        splashWater(sxp, aboveWater ? -2.4 : 2.1, 3);
        if (aboveWater && !reducedMotion) spawnSplash(sxp, waterYSim(sxp), 0.4, 4.2 * s, 2);
      }
      if (charU >= 0.76 && !state.charDripped[i]) {
        state.charDripped[i] = true;
        if (Math.random() < 0.72) spawnClingingDrop(sxp, simLayout.bottomY[i] - 2);
      } else if (charU < 0.2) {
        state.charDripped[i] = false;
      }
    }

    for (const m of ambientMotes) {
      m.y -= m.speedY * dt * (reducedMotion ? 0.35 : 1);
      m.x += Math.sin(t * 0.9 + m.phase) * m.driftX * dt;
      if (m.y < -8) {
        m.y = baseY - 8;
        m.x = Math.random() * W;
        m.px = m.x;
        m.py = m.y;
      }
    }

    const maxActive = reducedMotion ? 4 : state.finaleActive ? 3 : state.maxMeteors;
    state.spawnTimer -= dt;
    if (state.spawnTimer <= 0 && meteors.length < maxActive) {
      meteors.push(createFallingMeteor());
      state.spawnTimer = reducedMotion ? 1.05 : 0.36 + Math.random() * 0.38;
    }

    const gravity = (reducedMotion ? 205 : 345) * s;
    const flashDecay = Math.exp(-4 * dt);
    for (let i = meteors.length - 1; i >= 0; i--) {
      const meteor = meteors[i];
      if (sampleTrail) pushTrail(meteor);

      meteor.vy += gravity * dt;
      meteor.x += meteor.vx * dt;
      meteor.y += meteor.vy * dt;
      meteor.rotation += meteor.rotSpeed * dt;
      meteor.flash *= flashDecay;

      if (!meteor.exiting) meteor.alpha = Math.min(1, meteor.alpha + dt * 3.0);
      else meteor.alpha -= dt * 1.45;

      const surfaceY = waterYSim(meteor.x);
      if (meteor.y + meteor.size * 0.35 >= surfaceY && meteor.vy > 0) {
        meteor.y = surfaceY - meteor.size * 0.35;
        const impactSpeed = meteor.vy;
        const intensity =
          Math.min(1.45, Math.max(0.48, impactSpeed / (310 * s))) * (meteor.isHero ? 1.32 : 1);

        splashWater(
          meteor.x,
          (meteor.isHero ? 8.8 : 4.8) + intensity * 6.8,
          meteor.isHero ? 6 : 4
        );
        spawnSplash(meteor.x, surfaceY, intensity, meteor.size);

        if (meteor.isHero && !meteor.heroTriggered) {
          meteor.heroTriggered = true;
          if (
            (state.mode === 'auto' || state.mode === 'expandOnce') &&
            state.autoPhase === 'heroFalling'
          ) {
            state.autoPhase = 'expanding';
            state.phaseTimer = 0;
          }
        }

        if (meteor.bounces === 0) {
          meteor.vy = -(meteor.isHero ? 290 : 245 + Math.random() * 64) * s;
          meteor.vx *= 1.04;
        } else if (meteor.bounces === 1) {
          meteor.vy = -(170 + Math.random() * 50) * s;
          meteor.vx *= 0.94;
        } else {
          meteor.vy = -(115 + Math.random() * 38) * s;
          meteor.vx *= 0.9;
        }

        meteor.rotSpeed = (meteor.vx >= 0 ? 1 : -1) * (2.2 + Math.random() * 2.1);
        meteor.flash = 1.0;
        meteor.bounces++;
        meteor.trailCount = Math.min(meteor.trailCount, trailLimit(meteor));
        if (meteor.bounces > meteor.maxBounces) meteor.exiting = true;
      }

      if (meteor.alpha <= 0 || meteor.x < -120 || meteor.x > W + 120 || meteor.y > H + 50) {
        meteors.splice(i, 1);
      }
    }

    for (let i = clingingDrops.length - 1; i >= 0; i--) {
      const d = clingingDrops[i];
      d.age += dt;
      if (!d.detached) {
        d.y += dt * 5.5 * s;
        if (d.age >= d.clingTime) d.detached = true;
      } else {
        d.vy += 420 * s * dt;
        d.y += d.vy * dt;
        const wy = waterYSim(d.x);
        if (d.y >= wy) {
          splashWater(d.x, 1.8, 2);
          spawnSplash(d.x, wy, 0.28, 3.2 * s, 0);
          clingingDrops.splice(i, 1);
        }
      }
    }

    for (let i = splashes.length - 1; i >= 0; i--) {
      splashes[i].age += dt;
      if (splashes[i].age >= splashes[i].duration) splashes.splice(i, 1);
    }

    for (let i = droplets.length - 1; i >= 0; i--) {
      const d = droplets[i];
      d.age += dt;
      d.vy += 360 * s * dt;
      d.x += d.vx * dt;
      d.y += d.vy * dt;
      if (d.age >= d.life || d.y > waterYSim(d.x) + 5) droplets.splice(i, 1);
    }
  };

  const render = (alpha: number) => {
    frameAlpha = alpha;
    const tR = state.time - (1 - alpha) * simDt;
    const finaleTR = state.finaleActive ? Math.max(0, state.finaleTime - (1 - alpha) * simDt) : 0;
    const spreadR = lerp(state.prevSpread, state.spread, alpha);
    const riseR = lerp(state.prevRise, state.rise, alpha);
    for (let i = 0; i < SPRING_COUNT; i++) {
      renderH[i] = prevSmoothH[i] + (smoothH[i] - prevSmoothH[i]) * alpha;
    }

    buildSurface(tR, finaleTR);
    computeLayout(renderLayout, spreadR, riseR, tR, finaleTR);

    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'copy';
    ctx.drawImage(bgCanvas, 0, 0);
    ctx.globalCompositeOperation = 'source-over';
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    for (const m of ambientMotes) {
      const my = lerp(m.py, m.y, alpha);
      const ma = (0.14 + 0.2 * Math.sin(tR * 2.2 + m.phase)) * Math.max(0, 1 - my / baseY);
      if (ma <= 0.004) continue;
      ctx.fillStyle = m.isRed ? 'rgb(255, 134, 118)' : 'rgb(218, 186, 255)';
      ctx.globalAlpha = ma;
      ctx.beginPath();
      ctx.arc(lerp(m.px, m.x, alpha), my, m.r, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.globalAlpha = 1;

    for (const meteor of meteors) {
      if (meteor.layer === 0) drawMeteor(meteor, tR);
    }

    if (state.mode !== 'water') {
      renderBrandTextBuffers(renderLayout, tR, finaleTR);
      compositeTextWithGlow();
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      renderClingingDrops();
    }
    renderWater(renderLayout, tR);
    renderDroplets(tR);

    for (const meteor of meteors) {
      if (meteor.layer === 1) drawMeteor(meteor, tR);
    }

    renderLoadingHud(tR);

    if (qualityIndex < 2) {
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.drawImage(overlayCanvas, 0, 0);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    let veil = 0;
    if (state.finaleActive && finaleTR > 1.25) veil = clamp01((finaleTR - 1.25) / 0.7);
    const intro = smoothstep(state.introFade);
    const cover = Math.max(veil, intro);
    if (cover > 0.003) {
      ctx.globalAlpha = cover;
      ctx.fillStyle = PALETTE.voidBg;
      ctx.fillRect(0, 0, W, H);
      ctx.globalAlpha = 1;
    }

    renderStats();
  };

  const rebuildCaches = () => {
    bgGrad = ctx.createLinearGradient(0, 0, 0, H);
    bgGrad.addColorStop(0, PALETTE.voidBg);
    bgGrad.addColorStop(0.58, PALETTE.voidMid);
    bgGrad.addColorStop(1, PALETTE.voidDeep);
    bgCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    bgCtx.globalAlpha = 1;
    bgCtx.fillStyle = bgGrad;
    bgCtx.fillRect(0, 0, W, H);
    const auraR = Math.max(W * 0.38, 230) * 0.965;
    const auraY = baseY - 46 * S;
    bgCtx.imageSmoothingQuality = 'high';
    bgCtx.drawImage(auraSprite, W * 0.5 - auraR, auraY - auraR, auraR * 2, auraR * 2);

    waterGrad = ctx.createLinearGradient(0, baseY - 10, 0, H);
    waterGrad.addColorStop(0, 'rgba(66, 70, 206, 0.58)');
    waterGrad.addColorStop(0.2, 'rgba(28, 28, 108, 0.85)');
    waterGrad.addColorStop(0.56, 'rgba(11, 11, 46, 0.96)');
    waterGrad.addColorStop(1, 'rgba(4, 3, 16, 0.99)');

    backGrad = ctx.createLinearGradient(0, baseY - 14, 0, H);
    backGrad.addColorStop(0, 'rgba(54, 62, 178, 0.36)');
    backGrad.addColorStop(0.5, 'rgba(22, 22, 82, 0.42)');
    backGrad.addColorStop(1, 'rgba(4, 3, 16, 0.72)');

    overlayCanvas.width = canvas.width;
    overlayCanvas.height = canvas.height;
    overlayCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    overlayCtx.clearRect(0, 0, W, H);
    const vig = overlayCtx.createRadialGradient(
      W * 0.5,
      H * 0.5,
      Math.min(W, H) * 0.36,
      W * 0.5,
      H * 0.5,
      Math.max(W, H) * 0.78
    );
    vig.addColorStop(0, 'rgba(0, 0, 0, 0)');
    vig.addColorStop(1, 'rgba(4, 1, 10, 0.46)');
    overlayCtx.fillStyle = vig;
    overlayCtx.fillRect(0, 0, W, H);
    const grainPattern = overlayCtx.createPattern(grainCanvas, 'repeat');
    if (grainPattern) {
      overlayCtx.fillStyle = grainPattern;
      overlayCtx.fillRect(0, 0, W, H);
    }
  };

  const resize = () => {
    if (domCanvas) {
      const rect = domCanvas.getBoundingClientRect();
      viewportW = Math.max(200, Math.round(rect.width || window.innerWidth));
      viewportH = Math.max(160, Math.round(rect.height || window.innerHeight));
      viewportDpr = Math.min(window.devicePixelRatio || 1, maxPixelRatio);
    }
    W = viewportW;
    H = viewportH;
    baseDpr = viewportDpr;
    dpr = Math.max(0.75, baseDpr * QUALITY_LEVELS[qualityIndex]);
    S = Math.max(0.75, Math.min(1.65, H / 480));
    baseY = H * 0.65;

    const cw = Math.round(W * dpr);
    const ch = Math.round(H * dpr);
    const needsWordmarkBuffers = state.mode !== 'water';
    if (canvas.width !== cw) canvas.width = cw;
    if (canvas.height !== ch) canvas.height = ch;
    if (needsWordmarkBuffers) {
      textCanvas.width = cw;
      textCanvas.height = ch;
      submergedCanvas.width = cw;
      submergedCanvas.height = ch;
      for (let k = 0; k < glowCanvases.length; k++) {
        glowCanvases[k].width = Math.ceil(cw / GLOW_DIVS[k]) + 2;
        glowCanvases[k].height = Math.ceil(ch / GLOW_DIVS[k]) + 2;
      }
      glowSumCanvas.width = glowCanvases[1].width;
      glowSumCanvas.height = glowCanvases[1].height;
    } else {
      textCanvas.width = 1;
      textCanvas.height = 1;
      submergedCanvas.width = 1;
      submergedCanvas.height = 1;
      for (let k = 0; k < glowCanvases.length; k++) {
        glowCanvases[k].width = 1;
        glowCanvases[k].height = 1;
      }
      glowSumCanvas.width = 1;
      glowSumCanvas.height = 1;
    }
    lightCanvas.width = Math.ceil(cw / LIGHT_DIV) + 2;
    lightCanvas.height = Math.ceil(ch / LIGHT_DIV) + 2;
    bgCanvas.width = cw;
    bgCanvas.height = ch;
    textRect.w = textRect.h = 0;
    prevTextRect.w = prevTextRect.h = 0;
    prevGlowRect.w = prevGlowRect.h = 0;
    submergedDirty = false;

    const allCtx: Context2DLike[] = [
      ctx,
      textCtx,
      submergedCtx,
      overlayCtx,
      bgCtx,
      lightCtx,
      glowSumCtx,
    ].concat(glowCtxs);
    for (const c of allCtx) {
      c.imageSmoothingEnabled = true;
      c.imageSmoothingQuality = 'medium';
    }
    rebuildCaches();
  };

  let minInterval = 1000;
  let warmup = 18;
  let badFrames = 0;
  let goodFrames = 0;

  const applyQuality = (index: number) => {
    if (index === qualityIndex) return;
    qualityIndex = index;
    badFrames = 0;
    goodFrames = 0;
    warmup = 24;
    resize();
  };

  const adapt = (intervalMs: number, workMs: number) => {
    workEma = workEma === 0 ? workMs : workEma * 0.88 + workMs * 0.12;
    if (intervalMs > 0 && intervalMs < 250) minInterval = Math.min(minInterval * 1.002, intervalMs);
    if (!adaptiveQuality) return;
    if (warmup > 0) {
      warmup--;
      return;
    }
    if (intervalMs <= 0 || intervalMs >= 250) return;
    const budget = Math.max(minInterval, 1000 / targetFps);
    const dropped = intervalMs > budget * 1.65;
    const heavy = workEma > budget * 0.72;
    if (dropped || heavy) {
      badFrames++;
      goodFrames = 0;
    } else {
      goodFrames++;
      badFrames = Math.max(0, badFrames - 0.25);
    }
    if (badFrames > 15 && qualityIndex < QUALITY_LEVELS.length - 1) {
      applyQuality(qualityIndex + 1);
    } else if (goodFrames > 360 && qualityIndex > 0 && workEma < budget * 0.42) {
      applyQuality(qualityIndex - 1);
    }
  };

  let lastNow = performance.now();
  let accumulator = 0;
  let rafId: number | null = null;
  let readyFired = false;

  const tick = (now: number) => {
    if (state.paused || state.destroyed) return;
    rafId = requestAnimationFrame(tick);
    const workStart = performance.now();

    const intervalMs = now - lastNow;
    let frameDt = intervalMs / 1000;
    lastNow = now;
    if (!(frameDt > 0)) frameDt = 0;
    if (frameDt > 0.05) frameDt = 0.05;
    accumulator += frameDt;

    let steps = 0;
    while (accumulator >= simDt && steps < MAX_STEPS) {
      snapshot();
      update(simDt);
      if (state.destroyed) return;
      accumulator -= simDt;
      steps++;
    }
    if (steps >= MAX_STEPS) accumulator = 0;

    render(Math.min(1, accumulator / simDt));
    if (!readyFired) {
      readyFired = true;
      options.onReady?.();
    }

    const workMs = Math.max(0, performance.now() - workStart);
    adapt(intervalMs, workMs);

    stats.frames++;
    if (stats.windowStart === 0) stats.windowStart = now;
    const elapsed = now - stats.windowStart;
    if (elapsed >= 500) {
      stats.fps = (stats.frames * 1000) / elapsed;
      stats.workMs = workEma;
      stats.frames = 0;
      stats.windowStart = now;
      stats.text = `${Math.round(stats.fps)} FPS · sim ${simHz} Hz · ${dpr.toFixed(2)}x · ${workEma.toFixed(2)} ms`;
      ctx.font = `600 12px ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace`;
      stats.textW = ctx.measureText(stats.text).width;
    }
  };

  const setPaused = (paused: boolean) => {
    if (paused) {
      state.paused = true;
      if (rafId !== null) cancelAnimationFrame(rafId);
      rafId = null;
    } else if (!state.destroyed) {
      state.paused = false;
      lastNow = performance.now();
      accumulator = 0;
      stats.frames = 0;
      stats.windowStart = 0;
      warmup = 90;
      if (rafId === null) rafId = requestAnimationFrame(tick);
    }
  };

  const handlePointerDown = (x: number, y: number) => {
    if (!state.interactive) return;
    const s = S;
    state.pointerDown = true;
    state.pointerX = x;
    if (y >= baseY - 16) {
      splashWater(x, 10.5, 4);
      spawnSplash(x, waterYSim(x), 1.15, 7.8 * s);
    }
    meteors.push(createFallingMeteor({ targetX: x, y: -20, vy: 255 * s, layer: 1 }));
    meteors.push(
      createFallingMeteor({ targetX: x + (Math.random() - 0.5) * 58, y: -54, vy: 230 * s, layer: 1 })
    );
    while (meteors.length > state.maxMeteors + 7) meteors.shift();
  };

  const handlePointerMove = (x: number) => {
    if (!state.interactive || !state.pointerDown) return;
    if (Math.abs(x - state.pointerX) > 12) {
      splashWater(x, 4.2, 3);
      state.pointerX = x;
    }
  };

  const handlePointerUp = () => {
    state.pointerDown = false;
  };

  const onVisibilityChange = () => {
    setPaused(typeof document !== 'undefined' && document.hidden);
  };

  const onPointerDown = (e: PointerEvent) => {
    if (!domCanvas) return;
    const rect = domCanvas.getBoundingClientRect();
    handlePointerDown(e.clientX - rect.left, e.clientY - rect.top);
  };

  const onPointerMove = (e: PointerEvent) => {
    if (!domCanvas) return;
    const rect = domCanvas.getBoundingClientRect();
    handlePointerMove(e.clientX - rect.left);
  };

  const onPointerUp = () => {
    handlePointerUp();
  };

  const ro =
    domCanvas && typeof ResizeObserver !== 'undefined' ? new ResizeObserver(() => resize()) : null;
  if (domCanvas) ro?.observe(domCanvas);
  const onWindowResize = () => resize();
  if (domCanvas && typeof window !== 'undefined') {
    window.addEventListener('resize', onWindowResize);
    window.addEventListener('pointerup', onPointerUp);
    domCanvas.addEventListener('pointerdown', onPointerDown);
    domCanvas.addEventListener('pointermove', onPointerMove);
  }
  if (domCanvas && typeof document !== 'undefined') {
    document.addEventListener('visibilitychange', onVisibilityChange);
  }

  resize();
  initEntities();
  prevSmoothH.set(smoothH);
  rafId = requestAnimationFrame(tick);

  const syncManual = () => {
    state.finaleActive = false;
    state.manualT = (state.spread + state.rise) * 0.5;
  };

  return {
    setMode(mode: LoaderMode) {
      const prevMode = state.mode;
      syncManual();
      state.mode = mode;
      state.autoPhase = 'mb';
      state.phaseTimer = 0.5;
      if ((prevMode === 'water') !== (mode === 'water')) {
        resize();
      }
    },
    expand() {
      syncManual();
      state.mode = 'full';
    },
    collapse() {
      syncManual();
      state.mode = 'mb';
    },
    setProgress(percent: number) {
      state.autoLoop = false;
      state.targetProgress = clamp01(percent / 100);
    },
    setIndeterminate(enabled: boolean) {
      state.indeterminate = Boolean(enabled);
      if (enabled) state.autoLoop = false;
    },
    setStatus(text: string | null) {
      state.customStatus = text;
    },
    setSubstatus(text: string | null) {
      state.substatus = text;
    },
    setShowHud(visible: boolean) {
      state.showHud = Boolean(visible);
    },
    setShowStats(visible: boolean) {
      state.showStats = Boolean(visible);
    },
    setHudBottomOffset(px: number) {
      state.hudBottomOffset = Math.max(0, px);
    },
    setAutoLoop(enabled: boolean) {
      state.autoLoop = Boolean(enabled);
    },
    setViewport(width: number, height: number, devicePixelRatio?: number) {
      viewportW = Math.max(200, Math.round(width));
      viewportH = Math.max(160, Math.round(height));
      if (devicePixelRatio !== undefined) {
        viewportDpr = Math.min(devicePixelRatio, maxPixelRatio);
      }
      resize();
    },
    setPaused,
    setReducedMotion(reduced: boolean) {
      reducedMotion = Boolean(reduced);
    },
    pointerDown: handlePointerDown,
    pointerMove: handlePointerMove,
    pointerUp: handlePointerUp,
    meteorShower(x?: number) {
      triggerMeteorShower(x);
    },
    complete() {
      state.finaleActive = true;
      state.finaleTime = 0;
      state.finaleCallbackFired = false;
      state.progress = 1;
      state.targetProgress = 1;
    },
    reset() {
      state.finaleActive = false;
      state.finaleTime = 0;
      state.finaleCallbackFired = false;
      state.progress = 0;
      state.displayProgress = 0;
      if (!state.autoLoop) state.targetProgress = 0;
      state.autoPhase = 'mb';
      state.phaseTimer = 0.3;
      const full = state.mode === 'full';
      state.spread = state.prevSpread = full ? 1 : 0;
      state.rise = state.prevRise = full ? 1 : 0;
      state.manualT = full ? 1 : 0;
      state.charCrossed.fill(full);
      state.charDripped.fill(full);
      state.introFade = fadeInOnStart ? 1 : 0;
    },
    getStats(): MeteorBounceLoaderStats {
      return { fps: stats.fps, simHz, renderScale: dpr, workMs: workEma };
    },
    resize,
    destroy() {
      state.destroyed = true;
      if (rafId !== null) cancelAnimationFrame(rafId);
      rafId = null;
      ro?.disconnect();
      if (domCanvas && typeof window !== 'undefined') {
        window.removeEventListener('resize', onWindowResize);
        window.removeEventListener('pointerup', onPointerUp);
        domCanvas.removeEventListener('pointerdown', onPointerDown);
        domCanvas.removeEventListener('pointermove', onPointerMove);
      }
      if (domCanvas && typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', onVisibilityChange);
      }
      reducedMotionQuery?.removeEventListener?.('change', onMotionChange);
    },
  };
}
