import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const themeRoot = path.resolve(__dirname, '..');

test('meteorbounce-glyphs exports complete geometric MeteorBounce glyphs and purple/red palette', async () => {
  const mod = await import('../src/components/meteorbounce-glyphs.ts');

  for (const ch of 'MeteorBounce') {
    const def = mod.GLYPHS[ch];
    assert.ok(def, `Missing glyph definition for '${ch}'`);
    assert.ok(def.w > 0, `Glyph '${ch}' must have positive width`);
    let calls = 0;
    const recorder = {
      moveTo() { calls++; },
      lineTo() { calls++; },
      arc() { calls++; },
      bezierCurveTo() { calls++; },
      quadraticCurveTo() { calls++; },
      closePath() { calls++; },
    };
    def.trace(recorder);
    assert.ok(calls >= 3, `Glyph '${ch}' must trace a real closed path`);
  }

  assert.deepEqual(mod.ETEOR_CHARS, ['e', 't', 'e', 'o', 'r']);
  assert.deepEqual(mod.OUNCE_CHARS, ['o', 'u', 'n', 'c', 'e']);
  assert.equal(mod.LETTER_COUNT, 10);
  assert.ok(mod.WORD.fullUnitsW > mod.GLYPHS.M.w + mod.MB_GAP_U + mod.GLYPHS.B.w);

  assert.equal(mod.PALETTE.voidBg, '#04030e');
  assert.equal(mod.PALETTE.accentPurple, '#8641d9');
  assert.equal(mod.PALETTE.waterIndigo, '#4b4ae0');
  assert.equal(mod.PALETTE.meteorBody, '#ff4d42');
});

test('inline CircleLoader and RippleLoader use purple water and fiery red meteor styling', () => {
  const circle = fs.readFileSync(path.join(themeRoot, 'src/routes/menu/common/CircleLoader.svelte'), 'utf8');
  const ripple = fs.readFileSync(path.join(themeRoot, 'src/routes/menu/common/RippleLoader.svelte'), 'utf8');

  assert.match(circle, /#ff4d42/i, 'CircleLoader should include fiery red meteor orbit accent');
  assert.match(circle, /#8641d9|--accent-color/i, 'CircleLoader should include purple arc accent');
  assert.match(ripple, /#ff4d42/i, 'RippleLoader should include fiery red meteor core');
  assert.match(ripple, /#8641d9|--accent-color/i, 'RippleLoader should include purple ripple accent');
});
