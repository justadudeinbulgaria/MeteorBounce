export interface GlyphDef {
  w: number;
  trace: (c: CanvasPath) => void;
}

export const PALETTE = {
  voidBg: '#04030e',
  voidMid: '#0a0720',
  voidDeep: '#040414',
  accentPurple: '#8641d9',
  waterIndigo: '#4b4ae0',
  waterCrest: '#9e98ff',
  meteorCore: '#fff2ec',
  meteorBody: '#ff4d42',
  meteorDeep: '#d91c24',
  meteorRim: 'rgba(255, 180, 168, 0.94)',
} as const;

export const LOADING_PHASES = [
  'Initializing MB Core',
  'Igniting Meteors',
  'Surfacing MeteorBounce',
  'Preparing Modules',
  'Launching Client',
];

function circleIntersectRight(
  x1: number,
  y1: number,
  r1: number,
  x2: number,
  y2: number,
  r2: number
) {
  const dx = x2 - x1;
  const dy = y2 - y1;
  const d = Math.hypot(dx, dy);
  const a = (r1 * r1 - r2 * r2 + d * d) / (2 * d);
  const h = Math.sqrt(Math.max(0, r1 * r1 - a * a));
  const xm = x1 + (a * dx) / d;
  const ym = y1 + (a * dy) / d;
  const rx = (-dy * h) / d;
  const ry = (dx * h) / d;
  const p1 = { x: xm + rx, y: ym + ry };
  const p2 = { x: xm - rx, y: ym - ry };
  return p1.x >= p2.x ? p1 : p2;
}

const bJoin = circleIntersectRight(37, 26, 26, 40, 71, 29);
const bTopJoinA = Math.atan2(bJoin.y - 26, bJoin.x - 37);
const bBotJoinA = Math.atan2(bJoin.y - 71, bJoin.x - 40);

// Bespoke Geometric Vector Typography (100-unit cap-height grid)
export const GLYPHS: Record<string, GlyphDef> = {
  M: {
    w: 84,
    trace(c) {
      c.moveTo(0, 100);
      c.lineTo(0, 0);
      c.lineTo(18, 0);
      c.lineTo(42, 46);
      c.lineTo(66, 0);
      c.lineTo(84, 0);
      c.lineTo(84, 100);
      c.lineTo(66, 100);
      c.lineTo(66, 36);
      c.lineTo(47, 74);
      c.lineTo(37, 74);
      c.lineTo(18, 36);
      c.lineTo(18, 100);
      c.closePath();
    },
  },
  B: {
    w: 70,
    trace(c) {
      c.moveTo(0, 0);
      c.lineTo(37, 0);
      c.arc(37, 26, 26, -Math.PI / 2, bTopJoinA, false);
      c.arc(40, 71, 29, bBotJoinA, Math.PI / 2, false);
      c.lineTo(0, 100);
      c.closePath();
      c.moveTo(18, 15);
      c.lineTo(18, 37);
      c.lineTo(36, 37);
      c.arc(36, 26, 11, Math.PI / 2, -Math.PI / 2, true);
      c.closePath();
      c.moveTo(18, 56);
      c.lineTo(18, 85);
      c.lineTo(39, 85);
      c.arc(39, 70.5, 14.5, Math.PI / 2, -Math.PI / 2, true);
      c.closePath();
    },
  },
  e: {
    w: 67,
    trace(c) {
      const cx = 34;
      const cy = 66;
      const R = 34;
      const r = 18;
      const openA = 0.56;
      const barBotY = 72;
      const barTopY = 58;
      const aOuterBar = Math.asin((barBotY - cy) / R);
      const aInnerBar = Math.asin((barBotY - cy) / r);
      c.moveTo(cx + R * Math.cos(openA), cy + R * Math.sin(openA));
      c.arc(cx, cy, R, openA, Math.PI * 2 + aOuterBar, false);
      c.lineTo(cx - r * Math.cos(aInnerBar), barBotY);
      c.arc(cx, cy, r, Math.PI - aInnerBar, openA, true);
      c.closePath();
      const aTopR = Math.asin((barTopY - cy) / r);
      const aTopL = Math.PI - aTopR;
      c.moveTo(cx + r * Math.cos(aTopR), barTopY);
      c.arc(cx, cy, r, aTopR, aTopL, true);
      c.closePath();
    },
  },
  t: {
    w: 46,
    trace(c) {
      c.moveTo(12, 12);
      c.lineTo(28, 12);
      c.lineTo(28, 32);
      c.lineTo(43, 32);
      c.lineTo(43, 47);
      c.lineTo(28, 47);
      c.lineTo(28, 78);
      c.arc(34, 78, 6, Math.PI, Math.PI / 2, true);
      c.lineTo(45, 84);
      c.lineTo(45, 100);
      c.lineTo(34, 100);
      c.arc(34, 78, 22, Math.PI / 2, Math.PI, false);
      c.lineTo(12, 47);
      c.lineTo(0, 47);
      c.lineTo(0, 32);
      c.lineTo(12, 32);
      c.closePath();
    },
  },
  o: {
    w: 68,
    trace(c) {
      const cx = 34;
      const cy = 66;
      const R = 34;
      const r = 18;
      c.moveTo(cx + R, cy);
      c.arc(cx, cy, R, 0, Math.PI * 2, false);
      c.closePath();
      c.moveTo(cx + r, cy);
      c.arc(cx, cy, r, 0, Math.PI * 2, true);
      c.closePath();
    },
  },
  r: {
    w: 44,
    trace(c) {
      const cx = 30;
      const cy = 61;
      const R = 30;
      const r = 14;
      const aLeft = Math.PI + Math.acos(14 / R);
      const aEnd = -1.12;
      c.moveTo(0, 32);
      c.lineTo(16, 32);
      c.lineTo(16, cy - R * Math.sin(Math.acos(14 / R)));
      c.arc(cx, cy, R, aLeft, aEnd, false);
      c.lineTo(cx + r * Math.cos(aEnd), cy + r * Math.sin(aEnd));
      c.arc(cx, cy, r, aEnd, Math.PI, true);
      c.lineTo(16, 100);
      c.lineTo(0, 100);
      c.closePath();
    },
  },
  u: {
    w: 60,
    trace(c) {
      const cx = 30;
      const cy = 70;
      const R = 30;
      const r = 14;
      const aRight = Math.acos(14 / R);
      c.moveTo(0, 32);
      c.lineTo(16, 32);
      c.lineTo(16, cy);
      c.arc(cx, cy, r, Math.PI, 0, true);
      c.lineTo(44, 32);
      c.lineTo(60, 32);
      c.lineTo(60, 100);
      c.lineTo(44, 100);
      c.lineTo(44, cy + R * Math.sin(aRight));
      c.arc(cx, cy, R, aRight, Math.PI, false);
      c.closePath();
    },
  },
  n: {
    w: 60,
    trace(c) {
      const cx = 30;
      const cy = 61;
      const R = 30;
      const r = 14;
      const aLeft = Math.PI + Math.acos(14 / R);
      c.moveTo(0, 32);
      c.lineTo(16, 32);
      c.lineTo(16, cy - R * Math.sin(Math.acos(14 / R)));
      c.arc(cx, cy, R, aLeft, 0, false);
      c.lineTo(60, 100);
      c.lineTo(44, 100);
      c.lineTo(44, cy);
      c.arc(cx, cy, r, 0, Math.PI, true);
      c.lineTo(16, 100);
      c.lineTo(0, 100);
      c.closePath();
    },
  },
  c: {
    w: 61,
    trace(c) {
      const cx = 34;
      const cy = 66;
      const R = 34;
      const r = 18;
      const openA = 0.64;
      c.moveTo(cx + R * Math.cos(openA), cy + R * Math.sin(openA));
      c.arc(cx, cy, R, openA, Math.PI * 2 - openA, false);
      c.lineTo(cx + r * Math.cos(-openA), cy + r * Math.sin(-openA));
      c.arc(cx, cy, r, -openA, openA, true);
      c.closePath();
    },
  },
};

export const ETEOR_CHARS = ['e', 't', 'e', 'o', 'r'];
export const OUNCE_CHARS = ['o', 'u', 'n', 'c', 'e'];
export const LETTER_CHARS = ETEOR_CHARS.concat(OUNCE_CHARS);
export const LETTER_COUNT = LETTER_CHARS.length;
export const TRACKING_U = 7.5;
export const MB_GAP_U = 11;

export const WORD = (() => {
  const eteorOffsets: number[] = [];
  let acc = TRACKING_U;
  for (const ch of ETEOR_CHARS) {
    eteorOffsets.push(acc);
    acc += GLYPHS[ch].w + TRACKING_U;
  }
  const totalEteor = acc;

  const ounceOffsets: number[] = [];
  acc = TRACKING_U;
  for (const ch of OUNCE_CHARS) {
    ounceOffsets.push(acc);
    acc += GLYPHS[ch].w + TRACKING_U;
  }
  const totalOunce = acc - TRACKING_U;
  const fullUnitsW = GLYPHS.M.w + totalEteor + GLYPHS.B.w + totalOunce;
  return { eteorOffsets, totalEteor, ounceOffsets, totalOunce, fullUnitsW };
})();
