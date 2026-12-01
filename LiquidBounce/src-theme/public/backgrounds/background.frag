#version 330

// Uniforms
layout(std140) uniform ThemeBackgroundData {
    float time;
    vec2 mouse;
    vec2 resolution;
};

// Output color
out vec4 fragColor;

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

// Flowing vertical-curtain silk aurora ribbons across the upper sky
vec3 auroraRibbon(vec2 p, float speed, float yCenter, float bandWidth, float phase, vec3 colA, vec3 colB) {
    float t = time * speed;
    float sway = sin(p.x * 1.45 + t * 0.85 + phase) * 0.085
               + cos(p.x * 2.9 - t * 0.62 + phase * 1.7) * 0.04;
    float dy = (p.y - (yCenter + sway)) / bandWidth;
    float curtainEnvelope = exp(-dy * dy * 1.9);

    // Shimmering vertical aurora streaks drifting sideways
    float streakCoord = p.x * 4.2 + t * 0.72 + phase;
    float n1 = noise(vec2(streakCoord, p.y * 1.35 - t * 0.35));
    float n2 = noise(vec2(streakCoord * 1.9 - t * 0.5, p.y * 2.2 + t * 0.25));
    float folds = smoothstep(0.24, 0.92, n1 * 0.65 + n2 * 0.35);

    // Brighten the lower edge of the ribbon like real northern lights
    float edgeGlow = smoothstep(-0.9, 0.15, dy) * (1.0 - smoothstep(0.15, 1.4, dy));
    vec3 tint = mix(colA, colB, clamp(n2 * 1.15, 0.0, 1.0));
    return tint * curtainEnvelope * (0.35 + 0.85 * folds) * (0.45 + 0.55 * edgeGlow);
}

// Multi-layer twinkling cosmic starfield drifting gently across the purple sky
vec3 starfield(vec2 uvAspect, vec2 parallax, float scale, float driftSpeed, float seed) {
    vec2 p = uvAspect * scale + vec2(time * driftSpeed, -time * driftSpeed * 0.18) + parallax * scale * 0.35;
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

    float twinkle = 0.52 + 0.48 * sin(time * (1.9 + h * 3.8) + h * 62.83);
    vec3 starTint = mix(vec3(0.80, 0.76, 1.0), vec3(1.0, 0.88, 0.96), hash11(h * 91.3));
    if (h > 0.975) {
        // Rare fiery red-tinted ember star matching MeteorBounce branding
        starTint = vec3(1.0, 0.56, 0.52);
    }
    return starTint * (core + halo) * twinkle;
}

// Periodic fiery crimson-red shooting meteor streaking diagonally across the night sky
vec3 shootingMeteor(vec2 p, float period, float offset, float seed) {
    float cycleTime = time + offset;
    float cycleIndex = floor(cycleTime / period);
    float localT = fract(cycleTime / period);

    // Active flight window is the first 30% of each cycle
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
    // Project onto backward trail direction (-dir)
    float along = dot(rel, -dir);
    float perp = abs(dot(rel, vec2(-dir.y, dir.x)));

    float trailLen = 0.24;
    float inTrail = clamp(1.0 - along / trailLen, 0.0, 1.0) * step(0.0, along);
    float trailWidth = mix(0.0055, 0.0009, clamp(along / trailLen, 0.0, 1.0));
    float trailGlow = exp(-perp / max(trailWidth, 0.0005)) * inTrail * inTrail;

    float headDist = length(rel);
    float headCore = exp(-headDist * 190.0);
    float headHalo = exp(-headDist * 42.0) * 0.55;

    // Fade cleanly in and out at flight endpoints
    float fade = smoothstep(0.0, 0.12, prog) * (1.0 - smoothstep(0.74, 1.0, prog));

    vec3 tailColor = mix(vec3(0.58, 0.26, 0.94), vec3(1.0, 0.30, 0.26), inTrail);
    vec3 headColor = vec3(1.0, 0.94, 0.90) * headCore + vec3(1.0, 0.32, 0.26) * headHalo;
    return (tailColor * trailGlow * 0.95 + headColor) * fade;
}

void mainImage(out vec4 outColor, in vec2 fragCoord) {
    vec2 safeRes = max(resolution.xy, vec2(1.0));
    vec2 uv = fragCoord / safeRes;
    float aspect = safeRes.x / safeRes.y;
    vec2 p = vec2(uv.x * aspect, uv.y);

    // Subtle clamped mouse parallax
    vec2 mouseNorm = clamp(mouse / safeRes, 0.0, 1.0) - 0.5;
    vec2 parallax = mouseNorm * 0.045;

    // Deep cosmic royal-purple & twilight blueish-purple sky gradient
    vec3 zenithCol = vec3(0.028, 0.016, 0.088);
    vec3 midSkyCol = vec3(0.095, 0.042, 0.235);
    vec3 horizonCol = vec3(0.165, 0.085, 0.360);
    vec3 color = mix(horizonCol, midSkyCol, smoothstep(0.08, 0.55, uv.y));
    color = mix(color, zenithCol, smoothstep(0.45, 1.0, uv.y));

    // Gently drifting purple-indigo nebula clouds
    float neb = fbm(p * 1.45 + vec2(time * 0.022, -time * 0.012) + parallax * 0.6);
    float neb2 = fbm(p * 2.4 - vec2(time * 0.018, time * 0.015) - parallax * 0.4);
    float nebMask = smoothstep(0.22, 0.85, uv.y) * smoothstep(0.32, 0.82, neb * 0.65 + neb2 * 0.35);
    color += mix(vec3(0.18, 0.10, 0.44), vec3(0.42, 0.16, 0.72), neb2) * nebMask * 0.38;

    // Flowing MeteorBounce purple & blueish-indigo aurora curtains
    vec2 auroraP = p + parallax * 0.9;
    color += auroraRibbon(auroraP, 0.22, 0.64, 0.17, 0.0, vec3(0.54, 0.24, 0.94), vec3(0.30, 0.32, 0.96)) * 0.58;
    color += auroraRibbon(auroraP, 0.17, 0.52, 0.15, 2.4, vec3(0.36, 0.28, 0.95), vec3(0.72, 0.32, 1.0)) * 0.52;
    color += auroraRibbon(auroraP, 0.28, 0.74, 0.14, 4.7, vec3(0.68, 0.24, 0.98), vec3(0.92, 0.26, 0.46)) * 0.34;

    // Multi-layer twinkling stars visible above the horizon
    float skyMask = smoothstep(0.16, 0.48, uv.y);
    color += starfield(p, parallax, 18.0, 0.014, 1.7) * skyMask * 0.92;
    color += starfield(p, parallax, 34.0, 0.008, 9.3) * skyMask * 0.58;

    // Animated fiery crimson-red shooting meteors streaking through the purple sky
    color += shootingMeteor(p + parallax * 0.5, 4.8, 0.6, 11.0);
    color += shootingMeteor(p + parallax * 0.5, 6.3, 3.2, 37.0);
    color += shootingMeteor(p + parallax * 0.5, 8.1, 6.1, 73.0);

    // Subtle blueish-purple atmospheric glow rising behind the mountain silhouettes
    float horizonMist = exp(-pow((uv.y - 0.24) * 4.8, 2.0));
    color += vec3(0.28, 0.22, 0.72) * horizonMist * (0.28 + 0.08 * sin(time * 0.65));

    // 4 gliding parallax obsidian-violet mountain ridges
    for (int i = 0; i < 4; i++) {
        float fi = float(i);
        float depth = (fi + 1.0) / 4.0;
        float scroll = time * (0.012 + fi * 0.011) + parallax.x * (0.45 + fi * 0.45);
        float sampleX = p.x * (0.85 + fi * 0.28) + scroll + fi * 5.7;
        float ridgeY = (0.31 - fi * 0.056) * (0.58 + 0.62 * mountainHeight(sampleX, fi * 13.7 + 2.1));

        float aa = 1.6 / safeRes.y;
        float mask = 1.0 - smoothstep(ridgeY - aa, ridgeY + aa, uv.y);

        // Luminous blueish-purple rim catchlight right along the ridge crest
        float rim = exp(-abs(uv.y - ridgeY) * 95.0) * (1.0 - depth * 0.45);
        vec3 baseMountain = mix(vec3(0.11, 0.06, 0.25), vec3(0.032, 0.018, 0.082), depth);
        float valleyFade = smoothstep(0.0, max(ridgeY, 0.01), uv.y);
        vec3 mountainCol = mix(baseMountain * 0.55, baseMountain, valleyFade);

        color = mix(color, mountainCol, mask);
        color += vec3(0.46, 0.36, 0.96) * rim * 0.26 * (1.0 - mask * 0.35);
    }

    // Subtle edge vignette keeping focus centered on the MeteorBounce UI
    vec2 centered = uv - 0.5;
    float vignette = 1.0 - dot(centered, centered) * 0.52;
    color *= clamp(vignette, 0.58, 1.0);

    outColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}

void main() {
    mainImage(fragColor, gl_FragCoord.xy);
}
