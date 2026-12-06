/**
 * MeteorBounce Title Intro Overlay
 * Faithfully mirrors TitleIntroOverlay.svelte + MeteorBounceLoader water curtain:
 * purple-indigo liquid horizon + bouncing red meteors + sculpted MB badge flight
 * from center horizon -> top-left header slot -> Mario up-right bump reveal.
 */

const HOLD_MS = 680;
const FLY_MS = 640;
const SETTLE_MS = 580;

export function createTitleIntro({
    overlayEl,
    waterCanvas,
    flyingBadgeEl,
    headerLogoEl,
    reducedMotion = false,
    onStageChange = () => {},
    onBump = () => {},
}) {
    let timers = [];
    let rafId = 0;
    let stage = 'done';
    let destroyed = false;
    let waterCtx = null;
    let meteors = [];
    let splashes = [];
    let lastTs = 0;
    let simTime = 0;

    function clearTimers() {
        for (const id of timers) window.clearTimeout(id);
        timers = [];
    }

    function stopWater() {
        if (rafId) {
            window.cancelAnimationFrame(rafId);
            rafId = 0;
        }
    }

    function setStage(next) {
        stage = next;
        overlayEl.dataset.stage = next;
        headerLogoEl.dataset.introStage = next;
        onStageChange(next);
    }

    function computeCenterRect() {
        const vw = window.innerWidth || 1280;
        const vh = window.innerHeight || 720;
        const size = Math.max(104, Math.min(164, vh * 0.21));
        return {
            left: vw * 0.5 - size * 0.5,
            top: vh * 0.5 - size * 0.5,
            width: size,
            height: size,
        };
    }

    function measureHeaderBadgeRect() {
        const el = headerLogoEl.querySelector('[data-mb-logo-badge]');
        if (el) {
            const rect = el.getBoundingClientRect();
            if (rect.width > 12 && rect.height > 12) {
                return {
                    left: rect.left,
                    top: rect.top,
                    width: rect.width,
                    height: rect.height,
                };
            }
        }
        return { left: 40, top: 36, width: 64, height: 64 };
    }

    function applyBadgeBox(box) {
        flyingBadgeEl.style.transform = `translate3d(${box.left.toFixed(1)}px, ${box.top.toFixed(1)}px, 0)`;
        flyingBadgeEl.style.width = `${box.width.toFixed(1)}px`;
        flyingBadgeEl.style.height = `${box.height.toFixed(1)}px`;
    }

    function initWaterSim() {
        waterCtx = waterCanvas.getContext('2d');
        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        const w = Math.max(1, window.innerWidth);
        const h = Math.max(1, window.innerHeight);
        waterCanvas.width = Math.floor(w * dpr);
        waterCanvas.height = Math.floor(h * dpr);
        if (waterCtx) {
            waterCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
        }
        meteors = [];
        splashes = [];
        const count = w < 640 ? 5 : 8;
        for (let i = 0; i < count; i++) {
            meteors.push(spawnMeteor(w, h, true, i / count));
        }
        simTime = 0;
        lastTs = performance.now();
    }

    function spawnMeteor(w, h, initial = false, frac = 0) {
        const fromLeft = Math.random() > 0.35;
        const x = initial ? w * (0.1 + frac * 0.8) : fromLeft ? -40 - Math.random() * 140 : w + 40;
        const y = initial ? h * (0.12 + Math.random() * 0.42) : h * (0.08 + Math.random() * 0.25);
        return {
            x,
            y,
            vx: (fromLeft ? 1 : -1) * (240 + Math.random() * 210),
            vy: 60 + Math.random() * 120,
            size: 5.5 + Math.random() * 4.5,
            trail: [],
            bounces: 0,
        };
    }

    function waterSurfaceY(x, w, h, t) {
        const base = h * 0.64;
        return (
            base +
            Math.sin(x * 0.0075 + t * 2.4) * 14 +
            Math.cos(x * 0.014 - t * 1.8) * 7 +
            Math.sin(x * 0.003 + t * 1.1) * 10
        );
    }

    function renderWater(now) {
        if (destroyed || (stage !== 'holding' && stage !== 'flying')) {
            rafId = 0;
            return;
        }
        const dt = Math.min(0.05, Math.max(0.001, (now - lastTs) / 1000));
        lastTs = now;
        simTime += dt;

        const w = window.innerWidth || 1280;
        const h = window.innerHeight || 720;
        const ctx = waterCtx;
        if (!ctx) {
            rafId = 0;
            return;
        }

        // Deep cosmic twilight backdrop curtain
        const bg = ctx.createRadialGradient(w * 0.5, h * 0.48, 20, w * 0.5, h * 0.5, Math.max(w, h) * 0.72);
        bg.addColorStop(0, '#22114f');
        bg.addColorStop(0.55, '#11092b');
        bg.addColorStop(1, '#060312');
        ctx.fillStyle = bg;
        ctx.fillRect(0, 0, w, h);

        // Update & draw bouncing red meteors
        for (let i = 0; i < meteors.length; i++) {
            const m = meteors[i];
            m.vy += 680 * dt;
            m.x += m.vx * dt;
            m.y += m.vy * dt;
            m.trail.push({ x: m.x, y: m.y });
            if (m.trail.length > 14) m.trail.shift();

            const surf = waterSurfaceY(m.x, w, h, simTime);
            if (m.y >= surf - m.size && m.vy > 0) {
                m.y = surf - m.size;
                m.vy = -Math.max(220, Math.abs(m.vy) * 0.74);
                m.bounces += 1;
                splashes.push({ x: m.x, y: surf, age: 0, maxAge: 0.55, r: 10 + m.size * 2.5 });
            }

            if (m.x < -160 || m.x > w + 160 || m.bounces > 4) {
                meteors[i] = spawnMeteor(w, h, false, 0);
                continue;
            }

            // Fiery crimson-violet meteor trail
            for (let tIdx = 1; tIdx < m.trail.length; tIdx++) {
                const frac = tIdx / m.trail.length;
                const a = m.trail[tIdx - 1];
                const b = m.trail[tIdx];
                ctx.strokeStyle =
                    frac > 0.55
                        ? `rgba(255, 86, 72, ${frac * 0.82})`
                        : `rgba(134, 65, 217, ${frac * 0.65})`;
                ctx.lineWidth = Math.max(1.2, m.size * frac * 0.72);
                ctx.lineCap = 'round';
                ctx.beginPath();
                ctx.moveTo(a.x, a.y);
                ctx.lineTo(b.x, b.y);
                ctx.stroke();
            }

            // Glowing meteor core
            const glow = ctx.createRadialGradient(m.x, m.y, 1, m.x, m.y, m.size * 3.1);
            glow.addColorStop(0, 'rgba(255, 245, 238, 0.98)');
            glow.addColorStop(0.32, 'rgba(255, 77, 66, 0.78)');
            glow.addColorStop(1, 'rgba(217, 28, 36, 0)');
            ctx.fillStyle = glow;
            ctx.beginPath();
            ctx.arc(m.x, m.y, m.size * 3.1, 0, Math.PI * 2);
            ctx.fill();
        }

        // Purple-indigo liquid wave body
        ctx.beginPath();
        ctx.moveTo(0, h);
        for (let x = 0; x <= w + 24; x += 24) {
            ctx.lineTo(x, waterSurfaceY(x, w, h, simTime));
        }
        ctx.lineTo(w, h);
        ctx.closePath();
        const waterGrad = ctx.createLinearGradient(0, h * 0.62, 0, h);
        waterGrad.addColorStop(0, 'rgba(54, 42, 138, 0.92)');
        waterGrad.addColorStop(0.45, 'rgba(24, 18, 74, 0.97)');
        waterGrad.addColorStop(1, 'rgba(6, 5, 22, 1)');
        ctx.fillStyle = waterGrad;
        ctx.fill();

        // Luminous crest line
        ctx.beginPath();
        for (let x = 0; x <= w + 24; x += 24) {
            const y = waterSurfaceY(x, w, h, simTime);
            if (x === 0) ctx.moveTo(x, y);
            else ctx.lineTo(x, y);
        }
        const crestGrad = ctx.createLinearGradient(0, 0, w, 0);
        crestGrad.addColorStop(0, 'rgba(94, 102, 255, 0.6)');
        crestGrad.addColorStop(0.46, 'rgba(216, 210, 255, 0.96)');
        crestGrad.addColorStop(0.75, 'rgba(255, 110, 96, 0.88)');
        crestGrad.addColorStop(1, 'rgba(108, 100, 255, 0.56)');
        ctx.strokeStyle = crestGrad;
        ctx.lineWidth = 2.6;
        ctx.stroke();

        // Splash ripple rings
        for (let i = splashes.length - 1; i >= 0; i--) {
            const sp = splashes[i];
            sp.age += dt;
            if (sp.age >= sp.maxAge) {
                splashes.splice(i, 1);
                continue;
            }
            const p = sp.age / sp.maxAge;
            ctx.strokeStyle = `rgba(216, 198, 255, ${(1 - p) * 0.65})`;
            ctx.lineWidth = 2 * (1 - p) + 0.6;
            ctx.beginPath();
            ctx.ellipse(sp.x, sp.y + 4, sp.r * (0.6 + p * 2.2), sp.r * (0.18 + p * 0.55), 0, 0, Math.PI * 2);
            ctx.stroke();
        }

        rafId = window.requestAnimationFrame(renderWater);
    }

    function finishImmediately(withBump) {
        clearTimers();
        stopWater();
        overlayEl.classList.remove('is-holding', 'is-flying');
        overlayEl.classList.add('is-done');
        flyingBadgeEl.classList.remove('in-flight');
        flyingBadgeEl.hidden = true;
        if (withBump) {
            setStage('bumped');
            onBump();
            timers.push(
                window.setTimeout(() => {
                    if (!destroyed) setStage('done');
                }, SETTLE_MS)
            );
        } else {
            setStage('done');
        }
    }

    function beginFlight() {
        if (destroyed || stage !== 'holding') return;
        setStage('flying');
        overlayEl.classList.remove('is-holding');
        overlayEl.classList.add('is-flying');
        flyingBadgeEl.classList.add('in-flight');

        const target = measureHeaderBadgeRect();
        window.requestAnimationFrame(() => {
            if (destroyed || stage !== 'flying') return;
            applyBadgeBox(target);
        });

        timers.push(
            window.setTimeout(() => {
                if (destroyed) return;
                finishImmediately(true);
            }, FLY_MS)
        );
    }

    function runSequence() {
        clearTimers();
        stopWater();

        if (reducedMotion) {
            finishImmediately(false);
            return;
        }

        initWaterSim();
        flyingBadgeEl.classList.remove('in-flight');
        flyingBadgeEl.hidden = false;
        applyBadgeBox(computeCenterRect());

        overlayEl.classList.remove('is-done', 'is-flying');
        overlayEl.classList.add('is-holding');
        setStage('holding');

        rafId = window.requestAnimationFrame(renderWater);
        timers.push(window.setTimeout(beginFlight, HOLD_MS));
    }

    function skip() {
        if (destroyed || stage === 'done') return;
        finishImmediately(true);
    }

    function onKeyDown(e) {
        if (stage === 'holding' || stage === 'flying') {
            if (e.key === 'Escape' || e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                skip();
            }
        }
    }

    function onOverlayClick() {
        if (stage === 'holding' || stage === 'flying') {
            skip();
        }
    }

    overlayEl.addEventListener('click', onOverlayClick);
    window.addEventListener('keydown', onKeyDown);

    return {
        start() {
            runSequence();
        },
        replay() {
            // Even under reduced motion, explicit click replays bump cleanly; otherwise full curtain flight
            if (reducedMotion) {
                finishImmediately(true);
            } else {
                runSequence();
            }
        },
        skip,
        destroy() {
            destroyed = true;
            clearTimers();
            stopWater();
            overlayEl.removeEventListener('click', onOverlayClick);
            window.removeEventListener('keydown', onKeyDown);
        },
    };
}
