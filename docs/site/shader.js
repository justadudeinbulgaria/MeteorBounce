/**
 * MeteorBounce Cosmic Aurora Background Shader (WebGL1/WebGL2 + Canvas2D fallback)
 * Faithfully ported from LiquidBounce/src-theme/public/backgrounds/background.frag.
 */

const VERTEX_SHADER_SRC = `
attribute vec2 a_position;
void main() {
    gl_Position = vec4(a_position, 0.0, 1.0);
}
`;

const FRAGMENT_SHADER_SRC = `
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform float u_time;
uniform vec2 u_mouse;
uniform vec2 u_resolution;

float hash11(float n) {
    return fract(sin(n * 127.1 + 311.7) * 43758.5453123);
}

float hash21(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(vec2 p) {
    float value = 0.0;
    float amp = 0.5;
    float freq = 1.0;
    for (int i = 0; i < 4; i++) {
        value += noise(p * freq) * amp;
        freq *= 2.03;
        amp *= 0.5;
    }
    return value;
}

float mountainHeight(float x, float seed) {
    float h = 0.0;
    float freq = 1.65;
    float amp = 0.52;
    for (int i = 0; i < 4; i++) {
        h += noise(vec2(x * freq + seed, seed * 0.37 + float(i) * 1.9)) * amp;
        freq *= 2.08;
        amp *= 0.48;
    }
    return h;
}

vec3 auroraRibbon(vec2 p, float speed, float yCenter, float bandWidth, float phase, vec3 colA, vec3 colB) {
    float t = u_time * speed;
    float sway = sin(p.x * 1.45 + t * 0.85 + phase) * 0.085
               + cos(p.x * 2.9 - t * 0.62 + phase * 1.7) * 0.04;
    float dy = (p.y - (yCenter + sway)) / bandWidth;
    float curtainEnvelope = exp(-dy * dy * 1.9);

    float streakCoord = p.x * 4.2 + t * 0.72 + phase;
    float n1 = noise(vec2(streakCoord, p.y * 1.35 - t * 0.35));
    float n2 = noise(vec2(streakCoord * 1.9 - t * 0.5, p.y * 2.2 + t * 0.25));
    float folds = smoothstep(0.24, 0.92, n1 * 0.65 + n2 * 0.35);

    float edgeGlow = smoothstep(-0.9, 0.15, dy) * (1.0 - smoothstep(0.15, 1.4, dy));
    vec3 tint = mix(colA, colB, clamp(n2 * 1.15, 0.0, 1.0));
    return tint * curtainEnvelope * (0.35 + 0.85 * folds) * (0.45 + 0.55 * edgeGlow);
}

vec3 starfield(vec2 uvAspect, vec2 parallax, float scale, float driftSpeed, float seed) {
    vec2 p = uvAspect * scale + vec2(u_time * driftSpeed, -u_time * driftSpeed * 0.18) + parallax * scale * 0.35;
    vec2 cell = floor(p);
    vec2 f = fract(p) - 0.5;

    float h = hash21(cell + seed);
    if (h < 0.83) {
        return vec3(0.0);
    }

    vec2 offset = vec2(hash21(cell + seed + 13.1), hash21(cell + seed + 29.7)) - 0.5;
    offset *= 0.68;
    float dist = length(f - offset);
    float core = smoothstep(0.095, 0.0, dist);
    float halo = smoothstep(0.24, 0.0, dist) * 0.28;

    float twinkle = 0.52 + 0.48 * sin(u_time * (1.9 + h * 3.8) + h * 62.83);
    vec3 starTint = mix(vec3(0.80, 0.76, 1.0), vec3(1.0, 0.88, 0.96), hash11(h * 91.3));
    if (h > 0.975) {
        starTint = vec3(1.0, 0.56, 0.52);
    }
    return starTint * (core + halo) * twinkle;
}

vec3 shootingMeteor(vec2 p, float period, float offset, float seed) {
    float cycleTime = u_time + offset;
    float cycleIndex = floor(cycleTime / period);
    float localT = fract(cycleTime / period);

    float flightDur = 0.30;
    if (localT > flightDur) {
        return vec3(0.0);
    }

    float prog = localT / flightDur;
    float r1 = hash11(cycleIndex * 19.31 + seed);
    float r2 = hash11(cycleIndex * 43.17 + seed * 2.3);

    vec2 startPos = vec2(0.15 + r1 * 1.55, 0.78 + r2 * 0.22);
    vec2 dir = normalize(vec2(-0.82 - 0.15 * r2, -0.52 - 0.12 * r1));
    float travel = 0.95;
    vec2 head = startPos + dir * (prog * travel);

    vec2 rel = p - head;
    float along = dot(rel, -dir);
    float perp = abs(dot(rel, vec2(-dir.y, dir.x)));

    float trailLen = 0.24;
    float inTrail = clamp(1.0 - along / trailLen, 0.0, 1.0) * step(0.0, along);
    float trailWidth = mix(0.0055, 0.0009, clamp(along / trailLen, 0.0, 1.0));
    float trailGlow = exp(-perp / max(trailWidth, 0.0005)) * inTrail * inTrail;

    float headDist = length(rel);
    float headCore = exp(-headDist * 190.0);
    float headHalo = exp(-headDist * 42.0) * 0.55;

    float fade = smoothstep(0.0, 0.12, prog) * (1.0 - smoothstep(0.74, 1.0, prog));

    vec3 tailColor = mix(vec3(0.58, 0.26, 0.94), vec3(1.0, 0.30, 0.26), inTrail);
    vec3 headColor = vec3(1.0, 0.94, 0.90) * headCore + vec3(1.0, 0.32, 0.26) * headHalo;
    return (tailColor * trailGlow * 0.95 + headColor) * fade;
}

void main() {
    vec2 safeRes = max(u_resolution.xy, vec2(1.0));
    vec2 uv = gl_FragCoord.xy / safeRes;
    float aspect = safeRes.x / safeRes.y;
    vec2 p = vec2(uv.x * aspect, uv.y);

    vec2 mouseNorm = clamp(u_mouse / safeRes, 0.0, 1.0) - 0.5;
    vec2 parallax = mouseNorm * 0.045;

    vec3 zenithCol = vec3(0.028, 0.016, 0.088);
    vec3 midSkyCol = vec3(0.095, 0.042, 0.235);
    vec3 horizonCol = vec3(0.165, 0.085, 0.360);
    vec3 color = mix(horizonCol, midSkyCol, smoothstep(0.08, 0.55, uv.y));
    color = mix(color, zenithCol, smoothstep(0.45, 1.0, uv.y));

    float neb = fbm(p * 1.45 + vec2(u_time * 0.022, -u_time * 0.012) + parallax * 0.6);
    float neb2 = fbm(p * 2.4 - vec2(u_time * 0.018, u_time * 0.015) - parallax * 0.4);
    float nebMask = smoothstep(0.22, 0.85, uv.y) * smoothstep(0.32, 0.82, neb * 0.65 + neb2 * 0.35);
    color += mix(vec3(0.18, 0.10, 0.44), vec3(0.42, 0.16, 0.72), neb2) * nebMask * 0.38;

    vec2 auroraP = p + parallax * 0.9;
    color += auroraRibbon(auroraP, 0.22, 0.64, 0.17, 0.0, vec3(0.54, 0.24, 0.94), vec3(0.30, 0.32, 0.96)) * 0.58;
    color += auroraRibbon(auroraP, 0.17, 0.52, 0.15, 2.4, vec3(0.36, 0.28, 0.95), vec3(0.72, 0.32, 1.0)) * 0.52;
    color += auroraRibbon(auroraP, 0.28, 0.74, 0.14, 4.7, vec3(0.68, 0.24, 0.98), vec3(0.92, 0.26, 0.46)) * 0.34;

    float skyMask = smoothstep(0.16, 0.48, uv.y);
    color += starfield(p, parallax, 18.0, 0.014, 1.7) * skyMask * 0.92;
    color += starfield(p, parallax, 34.0, 0.008, 9.3) * skyMask * 0.58;

    color += shootingMeteor(p + parallax * 0.5, 4.8, 0.6, 11.0);
    color += shootingMeteor(p + parallax * 0.5, 6.3, 3.2, 37.0);
    color += shootingMeteor(p + parallax * 0.5, 8.1, 6.1, 73.0);

    float mistDy = (uv.y - 0.24) * 4.8;
    float horizonMist = exp(-(mistDy * mistDy));
    color += vec3(0.28, 0.22, 0.72) * horizonMist * (0.28 + 0.08 * sin(u_time * 0.65));

    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float depth = (fi + 1.0) / 4.0;
        float scroll = u_time * (0.012 + fi * 0.011) + parallax.x * (0.45 + fi * 0.45);
        float sampleX = p.x * (0.85 + fi * 0.28) + scroll + fi * 5.7;
        float ridgeY = (0.31 - fi * 0.056) * (0.58 + 0.62 * mountainHeight(sampleX, fi * 13.7 + 2.1));

        float aa = 1.6 / safeRes.y;
        float mask = 1.0 - smoothstep(ridgeY - aa, ridgeY + aa, uv.y);

        float rim = exp(-abs(uv.y - ridgeY) * 95.0) * (1.0 - depth * 0.45);
        vec3 baseMountain = mix(vec3(0.11, 0.06, 0.25), vec3(0.032, 0.018, 0.082), depth);
        float valleyFade = smoothstep(0.0, max(ridgeY, 0.01), uv.y);
        vec3 mountainCol = mix(baseMountain * 0.55, baseMountain, valleyFade);

        color = mix(color, mountainCol, mask);
        color += vec3(0.46, 0.36, 0.96) * rim * 0.26 * (1.0 - mask * 0.35);
    }

    vec2 centered = uv - 0.5;
    float vignette = 1.0 - dot(centered, centered) * 0.52;
    color *= clamp(vignette, 0.58, 1.0);

    gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
`;

function compileShader(gl, type, source) {
    const shader = gl.createShader(type);
    if (!shader) return null;
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
        gl.deleteShader(shader);
        return null;
    }
    return shader;
}

function drawCanvas2DFallback(canvas, width, height) {
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const grad = ctx.createLinearGradient(0, 0, 0, height);
    grad.addColorStop(0, '#070416');
    grad.addColorStop(0.5, '#190b3d');
    grad.addColorStop(1, '#2b155e');
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, width, height);

    const aurora = ctx.createRadialGradient(
        width * 0.58,
        height * 0.36,
        20,
        width * 0.58,
        height * 0.36,
        Math.max(width, height) * 0.55
    );
    aurora.addColorStop(0, 'rgba(134, 65, 217, 0.42)');
    aurora.addColorStop(0.5, 'rgba(84, 72, 232, 0.20)');
    aurora.addColorStop(1, 'rgba(7, 4, 22, 0)');
    ctx.fillStyle = aurora;
    ctx.fillRect(0, 0, width, height);

    // Deterministic stars
    ctx.fillStyle = 'rgba(232, 224, 255, 0.72)';
    for (let i = 0; i < 85; i++) {
        const sx = ((Math.sin(i * 127.1) * 43758.5453) % 1 + 1) % 1;
        const sy = ((Math.sin(i * 311.7) * 23421.631) % 1 + 1) % 1;
        const r = i % 9 === 0 ? 1.8 : 1.1;
        ctx.beginPath();
        ctx.arc(sx * width, sy * height * 0.75, r, 0, Math.PI * 2);
        ctx.fill();
    }

    // Layered dark obsidian mountain silhouettes
    for (let layer = 0; layer < 4; layer++) {
        const baseY = height * (0.73 + layer * 0.055);
        ctx.beginPath();
        ctx.moveTo(0, height);
        for (let x = 0; x <= width; x += 24) {
            const wave =
                Math.sin(x * 0.0045 + layer * 2.1) * (28 - layer * 4) +
                Math.cos(x * 0.011 - layer * 1.4) * (14 - layer * 2);
            ctx.lineTo(x, baseY + wave);
        }
        ctx.lineTo(width, height);
        ctx.closePath();
        const shade = 26 - layer * 5;
        ctx.fillStyle = `rgb(${shade}, ${Math.max(6, shade - 12)}, ${shade + 28})`;
        ctx.fill();
    }
}

export function createCosmicBackground(canvas, opts = {}) {
    const reducedMotion = Boolean(opts.reducedMotion);
    let enabled = true;
    let destroyed = false;
    let rafId = 0;
    let startTs = performance.now();
    let elapsedSec = 2.4; // Start mid-aurora flow for immediate visual richness

    let targetMouseX = window.innerWidth * 0.5;
    let targetMouseY = window.innerHeight * 0.5;
    let smoothMouseX = targetMouseX;
    let smoothMouseY = targetMouseY;

    let gl = null;
    let program = null;
    let posBuffer = null;
    let uTime = null;
    let uMouse = null;
    let uResolution = null;
    let usingWebGL = false;
    let contextLost = false;

    function initWebGLOnCanvas(targetCanvas) {
        const ctx =
            targetCanvas.getContext('webgl', {
                alpha: false,
                antialias: false,
                depth: false,
                stencil: false,
                powerPreference: 'default',
            }) || targetCanvas.getContext('experimental-webgl');
        if (!ctx) return null;

        const vs = compileShader(ctx, ctx.VERTEX_SHADER, VERTEX_SHADER_SRC);
        if (!vs) return null;
        const fs = compileShader(ctx, ctx.FRAGMENT_SHADER, FRAGMENT_SHADER_SRC);
        if (!fs) {
            ctx.deleteShader(vs);
            return null;
        }
        const prog = ctx.createProgram();
        if (!prog) {
            ctx.deleteShader(vs);
            ctx.deleteShader(fs);
            return null;
        }
        ctx.attachShader(prog, vs);
        ctx.attachShader(prog, fs);
        ctx.linkProgram(prog);
        ctx.deleteShader(vs);
        ctx.deleteShader(fs);
        if (!ctx.getProgramParameter(prog, ctx.LINK_STATUS)) {
            ctx.deleteProgram(prog);
            return null;
        }
        const loc = ctx.getAttribLocation(prog, 'a_position');
        if (loc < 0) {
            ctx.deleteProgram(prog);
            return null;
        }
        return { ctx, prog, loc };
    }

    // Probe WebGL compilation on a detached canvas first so #bg-canvas is NEVER locked to a dead WebGL context
    try {
        const probe = document.createElement('canvas');
        const probeRes = initWebGLOnCanvas(probe);
        if (probeRes) {
            probeRes.ctx.deleteProgram(probeRes.prog);
            const liveRes = initWebGLOnCanvas(canvas);
            if (liveRes) {
                gl = liveRes.ctx;
                program = liveRes.prog;
                posBuffer = gl.createBuffer();
                gl.bindBuffer(gl.ARRAY_BUFFER, posBuffer);
                gl.bufferData(
                    gl.ARRAY_BUFFER,
                    new Float32Array([-1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1]),
                    gl.STATIC_DRAW
                );
                gl.enableVertexAttribArray(liveRes.loc);
                gl.vertexAttribPointer(liveRes.loc, 2, gl.FLOAT, false, 0, 0);
                gl.useProgram(program);
                uTime = gl.getUniformLocation(program, 'u_time');
                uMouse = gl.getUniformLocation(program, 'u_mouse');
                uResolution = gl.getUniformLocation(program, 'u_resolution');
                usingWebGL = true;
            }
        }
    } catch {
        usingWebGL = false;
    }

    function onContextLost(e) {
        e.preventDefault();
        contextLost = true;
        stopLoop();
        canvas.style.opacity = '0';
    }

    function onContextRestored() {
        contextLost = false;
        if (enabled && !destroyed) {
            renderFrame(performance.now(), true);
            startLoop();
        }
    }

    canvas.addEventListener('webglcontextlost', onContextLost);
    canvas.addEventListener('webglcontextrestored', onContextRestored);

    function resize() {
        if (destroyed) return;
        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        const w = Math.max(1, Math.floor(window.innerWidth * dpr));
        const h = Math.max(1, Math.floor(window.innerHeight * dpr));
        if (canvas.width !== w || canvas.height !== h) {
            canvas.width = w;
            canvas.height = h;
        }
        if (usingWebGL && gl) {
            gl.viewport(0, 0, w, h);
        }
        renderFrame(performance.now(), true);
    }

    function renderFrame(now, forceSingle = false) {
        if (destroyed) return;
        if (!enabled || contextLost) {
            canvas.style.opacity = '0';
            return;
        }
        canvas.style.opacity = '1';

        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        if (!reducedMotion && !forceSingle) {
            const dt = Math.min(0.08, Math.max(0, (now - startTs) / 1000));
            startTs = now;
            elapsedSec += dt;
        }
        smoothMouseX += (targetMouseX - smoothMouseX) * 0.08;
        smoothMouseY += (targetMouseY - smoothMouseY) * 0.08;

        if (usingWebGL && gl && program) {
            gl.useProgram(program);
            gl.uniform1f(uTime, elapsedSec);
            gl.uniform2f(uMouse, smoothMouseX * dpr, (window.innerHeight - smoothMouseY) * dpr);
            gl.uniform2f(uResolution, canvas.width, canvas.height);
            gl.drawArrays(gl.TRIANGLES, 0, 6);
        } else {
            drawCanvas2DFallback(canvas, canvas.width, canvas.height);
        }
    }

    function loop(now) {
        if (destroyed || !enabled || reducedMotion || document.hidden) {
            rafId = 0;
            return;
        }
        renderFrame(now);
        rafId = window.requestAnimationFrame(loop);
    }

    function startLoop() {
        if (destroyed || !enabled || reducedMotion || document.hidden) return;
        if (!rafId) {
            startTs = performance.now();
            rafId = window.requestAnimationFrame(loop);
        }
    }

    function stopLoop() {
        if (rafId) {
            window.cancelAnimationFrame(rafId);
            rafId = 0;
        }
    }

    function onMouseMove(e) {
        targetMouseX = e.clientX;
        targetMouseY = e.clientY;
    }

    function onVisibilityChange() {
        if (document.hidden) {
            stopLoop();
        } else {
            startLoop();
        }
    }

    window.addEventListener('resize', resize, { passive: true });
    window.addEventListener('mousemove', onMouseMove, { passive: true });
    document.addEventListener('visibilitychange', onVisibilityChange);

    resize();
    startLoop();

    return {
        setEnabled(next) {
            enabled = Boolean(next);
            if (enabled) {
                renderFrame(performance.now(), true);
                startLoop();
            } else {
                stopLoop();
                canvas.style.opacity = '0';
            }
        },
        isEnabled() {
            return enabled;
        },
        destroy() {
            destroyed = true;
            stopLoop();
            window.removeEventListener('resize', resize);
            window.removeEventListener('mousemove', onMouseMove);
            document.removeEventListener('visibilitychange', onVisibilityChange);
            canvas.removeEventListener('webglcontextlost', onContextLost);
            canvas.removeEventListener('webglcontextrestored', onContextRestored);
            if (usingWebGL && gl) {
                if (posBuffer) gl.deleteBuffer(posBuffer);
                if (program) gl.deleteProgram(program);
            }
        },
    };
}
