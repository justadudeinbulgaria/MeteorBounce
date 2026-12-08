import { createCosmicBackground } from './shader.js';
import { createTitleIntro } from './intro.js';
import { CosmicAmbientSynth } from './cosmic-synth-core.js';

const REPO = 'justadudeinbulgaria/MeteorBounce';
const API_URL = `https://api.github.com/repos/${REPO}/releases/latest`;
const CACHE_KEY = 'mb_site_latest_release_v1';
const CACHE_TTL_MS = 10 * 60 * 1000;

const FALLBACK_RELEASE = {
    tag: 'v0.43.1',
    version: '0.43.1',
    releaseUrl: `https://github.com/${REPO}/releases/tag/v0.43.1`,
    jarName: 'meteorbounce-0.43.1.jar',
    jarUrl: `https://github.com/${REPO}/releases/download/v0.43.1/meteorbounce-0.43.1.jar`,
    sourcesUrl: `https://github.com/${REPO}/releases/download/v0.43.1/meteorbounce-0.43.1-sources.zip`,
    manifestUrl: `https://github.com/${REPO}/releases/download/v0.43.1/release-manifest.json`,
    sigUrl: `https://github.com/${REPO}/releases/download/v0.43.1/release-manifest.json.sig`,
};

const PINNED_PUBKEY = 'MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=';

const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;

// 1. Live WebGL Cosmic Background Shader
const bgCanvas = document.getElementById('bg-canvas');
const bgController = createCosmicBackground(bgCanvas, { reducedMotion });

// 2. Top-Left Logo Mario Bump Helper
const logoTrigger = document.getElementById('logo-trigger');
let bumpTimer = 0;

function triggerLogoBump() {
    window.clearTimeout(bumpTimer);
    logoTrigger.classList.remove('is-bumping');
    // Force reflow so rapid clicks / replays restart keyframes cleanly
    void logoTrigger.offsetWidth;
    logoTrigger.classList.add('is-bumping');
    bumpTimer = window.setTimeout(() => {
        logoTrigger.classList.remove('is-bumping');
    }, 680);
}

logoTrigger.addEventListener('click', () => {
    triggerLogoBump();
});

// 3. Boot-to-Title Intro Curtain (MB water bounce -> glide -> Mario bump)
const intro = createTitleIntro({
    overlayEl: document.getElementById('intro-overlay'),
    waterCanvas: document.getElementById('intro-water-canvas'),
    flyingBadgeEl: document.getElementById('intro-flying-badge'),
    headerLogoEl: logoTrigger,
    reducedMotion,
    onBump: triggerLogoBump,
});

// 4. Two-Stage Staggered MainButton Swap (Primary <-> Meteor Bounce submenu)
const mainButtons = document.getElementById('main-buttons');
const primaryGroup = mainButtons.querySelector('[data-group="primary"]');
const clientGroup = mainButtons.querySelector('[data-group="client"]');
let swapBusy = false;

function switchButtonView(targetView) {
    if (swapBusy || mainButtons.dataset.view === targetView) return;
    const outgoing = targetView === 'client' ? primaryGroup : clientGroup;
    const incoming = targetView === 'client' ? clientGroup : primaryGroup;
    const focusWasInside = outgoing.contains(document.activeElement);

    function focusFirstIncoming() {
        if (!focusWasInside) return;
        const firstInteractive = incoming.querySelector('a[href], button:not([disabled])');
        if (firstInteractive && typeof firstInteractive.focus === 'function') {
            firstInteractive.focus();
        }
    }

    if (reducedMotion) {
        outgoing.hidden = true;
        incoming.hidden = false;
        mainButtons.dataset.view = targetView;
        focusFirstIncoming();
        return;
    }

    swapBusy = true;
    outgoing.classList.remove('is-entering');
    outgoing.classList.add('is-leaving');

    window.setTimeout(() => {
        outgoing.hidden = true;
        outgoing.classList.remove('is-leaving');
        incoming.hidden = false;
        incoming.classList.remove('is-leaving');
        incoming.classList.add('is-entering');
        mainButtons.dataset.view = targetView;
        focusFirstIncoming();

        window.setTimeout(() => {
            incoming.classList.remove('is-entering');
            swapBusy = false;
        }, 680);
    }, 470);
}

document.getElementById('btn-client-tools').addEventListener('click', () => switchButtonView('client'));
document.getElementById('btn-back').addEventListener('click', () => switchButtonView('primary'));

// 5. Accessible Modal Manager (Focus Trap + Escape + Backdrop + Opener Restore)
let activeModal = null;
let previousFocus = null;

function getFocusable(container) {
    return Array.from(
        container.querySelectorAll(
            'a[href], button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])'
        )
    ).filter((el) => el.offsetParent !== null);
}

function openModal(name, triggerEl = null) {
    const backdrop = document.querySelector(`[data-modal="${name}"]`);
    if (!backdrop) return;
    if (activeModal && activeModal !== backdrop) {
        closeActiveModal(false);
    }
    previousFocus = triggerEl || (document.activeElement instanceof HTMLElement ? document.activeElement : null);
    backdrop.hidden = false;
    activeModal = backdrop;
    setAudioDuck(1.0);
    const panel = backdrop.querySelector('.modal-panel');
    if (panel) panel.focus();
}

function closeActiveModal(restoreFocus = true) {
    if (!activeModal) return;
    activeModal.hidden = true;
    activeModal = null;
    setAudioDuck(0.0);
    if (restoreFocus && previousFocus && typeof previousFocus.focus === 'function') {
        previousFocus.focus();
    }
    previousFocus = null;
}

document.querySelectorAll('[data-open-modal]').forEach((trigger) => {
    trigger.addEventListener('click', () => {
        const modalName = trigger.getAttribute('data-open-modal');
        const idx = trigger.getAttribute('data-showcase-index');
        if (modalName === 'showcase' && idx !== null) {
            selectShowcaseThumb(Number(idx));
        }
        openModal(modalName, trigger);
    });
});

document.querySelectorAll('[data-close-modal]').forEach((btn) => {
    btn.addEventListener('click', () => closeActiveModal(true));
});

document.querySelectorAll('.modal-backdrop').forEach((backdrop) => {
    backdrop.addEventListener('click', (e) => {
        if (e.target === backdrop) {
            closeActiveModal(true);
        }
    });
});

window.addEventListener('keydown', (e) => {
    if (!activeModal) return;
    if (e.key === 'Escape') {
        e.preventDefault();
        closeActiveModal(true);
        return;
    }
    if (e.key === 'Tab') {
        const panel = activeModal.querySelector('.modal-panel');
        if (!panel) return;
        const focusables = getFocusable(panel);
        if (focusables.length === 0) {
            e.preventDefault();
            panel.focus();
            return;
        }
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const outside = !panel.contains(document.activeElement);
        if (e.shiftKey) {
            if (outside || document.activeElement === first || document.activeElement === panel) {
                e.preventDefault();
                last.focus();
            }
        } else if (outside || document.activeElement === last) {
            e.preventDefault();
            first.focus();
        }
    }
});

// 6. Visual Showcase Gallery Switcher
const showcaseImg = document.getElementById('showcase-main-img');
const showcaseCaption = document.getElementById('showcase-caption');
const thumbButtons = Array.from(document.querySelectorAll('.thumb-btn'));

function selectShowcaseThumb(index) {
    const btn = thumbButtons[index] || thumbButtons[0];
    if (!btn) return;
    thumbButtons.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-selected', String(active));
    });
    const src = btn.getAttribute('data-src');
    const cap = btn.getAttribute('data-caption');
    if (src && showcaseImg) showcaseImg.src = src;
    if (cap && showcaseCaption) showcaseCaption.innerHTML = cap;
}

thumbButtons.forEach((btn, idx) => {
    btn.addEventListener('click', () => selectShowcaseThumb(idx));
});

// 7. Clipboard Copy & Toast Helper
const toastEl = document.getElementById('toast');
let toastTimer = 0;

function showToast(msg) {
    window.clearTimeout(toastTimer);
    toastEl.textContent = msg;
    toastEl.hidden = false;
    toastTimer = window.setTimeout(() => {
        toastEl.hidden = true;
    }, 2400);
}

const copyVerifyBtn = document.getElementById('copy-verify-btn');
const verifyPre = document.getElementById('verify-command');
let copyResetTimer = 0;

copyVerifyBtn.addEventListener('click', async () => {
    const text = verifyPre.textContent || '';
    try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
            await navigator.clipboard.writeText(text);
        } else {
            const ta = document.createElement('textarea');
            ta.value = text;
            ta.style.position = 'fixed';
            ta.style.opacity = '0';
            document.body.appendChild(ta);
            ta.select();
            document.execCommand('copy');
            ta.remove();
        }
    } catch {
        // Headless/restricted clipboard still confirms user action gracefully
    }
    window.clearTimeout(copyResetTimer);
    copyVerifyBtn.textContent = 'Copied!';
    showToast('Ed25519 verify command copied');
    copyResetTimer = window.setTimeout(() => {
        copyVerifyBtn.textContent = 'Copy Command';
    }, 2000);
});

// 8. Bottom Dock Controls: Replay Intro, Toggle Shader, Optional Muted-by-Default Ambient Synth
document.getElementById('replay-intro-btn').addEventListener('click', () => {
    if (activeModal) closeActiveModal(false);
    intro.replay();
});

const shaderToggleBtn = document.getElementById('toggle-shader-btn');
shaderToggleBtn.addEventListener('click', () => {
    const next = !bgController.isEnabled();
    bgController.setEnabled(next);
    shaderToggleBtn.setAttribute('aria-pressed', String(next));
    shaderToggleBtn.classList.toggle('is-active', next);
    showToast(next ? 'Cosmic shader enabled' : 'Cosmic shader paused');
});

// Opt-in real-time CosmicAmbientSynth (ported 1:1 from MeteorBounce's CosmicAmbientSynth.java; OFF by default)
const audioToggleBtn = document.getElementById('toggle-audio-btn');
const audioOffIcon = audioToggleBtn.querySelector('.audio-off-icon');
const audioOnIcon = audioToggleBtn.querySelector('.audio-on-icon');
const WORKLET_URL = new URL('./cosmic-synth-worklet.js', import.meta.url).href;
let audioCtx = null;
let audioWorkletLoaded = false;
let audioMaster = null;
let audioSourceNode = null;
let fallbackSynth = null;
let audioStopTimer = 0;
let audioOpGen = 0;
let audioPlaying = false;
let desiredDuck = 0.0;

function setAudioDuck(duck) {
    desiredDuck = Math.max(0.0, Math.min(1.0, Number(duck) || 0.0));
    if (audioSourceNode && audioSourceNode.port) {
        try {
            audioSourceNode.port.postMessage({ type: 'duck', value: desiredDuck });
        } catch {
            // ignore closed port
        }
    }
    if (fallbackSynth) {
        fallbackSynth.setSubmenuDuck(desiredDuck);
    }
}

function teardownAudioNodes(sourceNode, masterNode) {
    if (sourceNode) {
        try {
            if (sourceNode.onaudioprocess) sourceNode.onaudioprocess = null;
            sourceNode.disconnect();
        } catch {
            // ignore
        }
    }
    if (masterNode) {
        try {
            masterNode.disconnect();
        } catch {
            // ignore
        }
    }
}

function stopAmbientAudio() {
    audioOpGen += 1;
    audioPlaying = false;
    window.clearTimeout(audioStopTimer);

    const oldSource = audioSourceNode;
    const oldMaster = audioMaster;
    audioSourceNode = null;
    audioMaster = null;
    fallbackSynth = null;

    if (oldMaster && audioCtx) {
        try {
            const now = audioCtx.currentTime;
            oldMaster.gain.cancelScheduledValues(now);
            oldMaster.gain.setValueAtTime(Math.max(0.0001, oldMaster.gain.value), now);
            oldMaster.gain.setTargetAtTime(0.0001, now, 0.14);
        } catch {
            // ignore
        }
        audioStopTimer = window.setTimeout(() => {
            teardownAudioNodes(oldSource, oldMaster);
        }, 500);
    } else {
        teardownAudioNodes(oldSource, oldMaster);
    }

    audioToggleBtn.setAttribute('aria-pressed', 'false');
    audioToggleBtn.classList.remove('is-active');
    audioOffIcon.hidden = false;
    audioOnIcon.hidden = true;
}

async function startAmbientAudio() {
    const myGen = ++audioOpGen;
    window.clearTimeout(audioStopTimer);
    teardownAudioNodes(audioSourceNode, audioMaster);
    audioSourceNode = null;
    audioMaster = null;
    fallbackSynth = null;

    try {
        const AudioCtor = window.AudioContext || window.webkitAudioContext;
        if (!AudioCtor) {
            showToast('Web Audio unavailable in this browser');
            return;
        }
        if (!audioCtx || audioCtx.state === 'closed') {
            audioCtx = new AudioCtor({ latencyHint: 'playback' });
            audioWorkletLoaded = false;
        }
        if (audioCtx.state === 'suspended') {
            await audioCtx.resume();
        }
        if (myGen !== audioOpGen) return;

        const seed = (Date.now() ^ Math.floor(Math.random() * 0xffffffff)) >>> 0;
        const master = audioCtx.createGain();
        const now = audioCtx.currentTime;
        master.gain.setValueAtTime(0.0001, now);
        master.gain.setTargetAtTime(0.72, now, 0.45);
        master.connect(audioCtx.destination);

        let sourceNode = null;
        if (audioCtx.audioWorklet && typeof AudioWorkletNode !== 'undefined') {
            try {
                if (!audioWorkletLoaded) {
                    await audioCtx.audioWorklet.addModule(WORKLET_URL);
                    audioWorkletLoaded = true;
                }
                if (myGen !== audioOpGen) {
                    teardownAudioNodes(null, master);
                    return;
                }
                sourceNode = new AudioWorkletNode(audioCtx, 'cosmic-ambient-processor', {
                    numberOfInputs: 0,
                    numberOfOutputs: 1,
                    outputChannelCount: [2],
                    processorOptions: { seed },
                });
                sourceNode.port.postMessage({ type: 'duck', value: desiredDuck });
            } catch {
                sourceNode = null;
            }
        }

        if (!sourceNode) {
            // Fallback for file:// origins or browsers without AudioWorklet
            const synth = new CosmicAmbientSynth(audioCtx.sampleRate, seed);
            synth.setSubmenuDuck(desiredDuck);
            const proc = audioCtx.createScriptProcessor(2048, 0, 2);
            proc.onaudioprocess = (ev) => {
                const outL = ev.outputBuffer.getChannelData(0);
                const outR = ev.outputBuffer.getChannelData(1);
                synth.renderStereo(outL, outR, outL.length);
            };
            fallbackSynth = synth;
            sourceNode = proc;
        }

        if (myGen !== audioOpGen) {
            teardownAudioNodes(sourceNode, master);
            return;
        }

        sourceNode.connect(master);
        audioSourceNode = sourceNode;
        audioMaster = master;
        audioPlaying = true;

        audioToggleBtn.setAttribute('aria-pressed', 'true');
        audioToggleBtn.classList.add('is-active');
        audioOffIcon.hidden = true;
        audioOnIcon.hidden = false;
        showToast('CosmicAmbientSynth playing (3 Realms · generative)');
    } catch {
        stopAmbientAudio();
        showToast('Unable to start ambient audio');
    }
}

audioToggleBtn.addEventListener('click', () => {
    if (audioPlaying) {
        stopAmbientAudio();
        showToast('Ambient audio muted');
    } else {
        void startAmbientAudio();
    }
});

// 9. Live GitHub Releases Metadata Loader (10-min sessionStorage cache + v0.43.1 fallback)
function applyReleaseMetadata(rel) {
    const dlBtn = document.getElementById('btn-download');
    const dlSub = document.getElementById('download-subtitle');
    const pillText = document.getElementById('version-pill-text');
    const pillLink = document.getElementById('version-pill-link');
    const statusVer = document.getElementById('status-version');
    const bannerVer = document.getElementById('banner-version');

    if (dlBtn) dlBtn.href = rel.jarUrl;
    if (dlSub) dlSub.textContent = `${rel.tag} · MC 26.2 · Fabric 0.18.4+ JAR`;
    if (pillText) pillText.textContent = `MeteorBounce ${rel.tag}`;
    if (pillLink) pillLink.href = rel.releaseUrl;
    if (statusVer) statusVer.textContent = `${rel.tag} · MC 26.2`;
    if (bannerVer) bannerVer.textContent = rel.tag;

    if (verifyPre) {
        verifyPre.textContent =
            `java tools/ReleaseSigner.java verify \\\n` +
            `  --pubkey "${PINNED_PUBKEY}" \\\n` +
            `  --manifest release-manifest.json \\\n` +
            `  --sig release-manifest.json.sig \\\n` +
            `  --jar ${rel.jarName}`;
    }

    const linkManifest = document.getElementById('link-manifest');
    const linkSig = document.getElementById('link-sig');
    const linkSources = document.getElementById('link-sources');
    if (linkManifest) linkManifest.href = rel.manifestUrl;
    if (linkSig) linkSig.href = rel.sigUrl;
    if (linkSources) linkSources.href = rel.sourcesUrl;
}

const ALLOWED_GITHUB_HOSTS = new Set([
    'github.com',
    'objects.githubusercontent.com',
    'release-assets.githubusercontent.com',
    'github-releases.githubusercontent.com',
]);
const SEMVER_TAG_RE = /^[vV]?[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?$/;
const SAFE_JAR_RE = /^[Mm]eteor[Bb]ounce-[0-9A-Za-z._-]+\.jar$/;

function sanitizeGitHubUrl(raw, fallbackUrl) {
    if (typeof raw !== 'string') return fallbackUrl;
    try {
        const parsed = new URL(raw);
        if (parsed.protocol !== 'https:') return fallbackUrl;
        const host = parsed.hostname.toLowerCase();
        if (!ALLOWED_GITHUB_HOSTS.has(host)) return fallbackUrl;
        if (host === 'github.com' && !parsed.pathname.startsWith(`/${REPO}/`)) {
            return fallbackUrl;
        }
        return parsed.toString();
    } catch {
        return fallbackUrl;
    }
}

function sanitizeTag(raw) {
    if (typeof raw !== 'string') return null;
    const trimmed = raw.trim();
    return SEMVER_TAG_RE.test(trimmed) ? trimmed : null;
}

function sanitizeJarName(raw) {
    if (typeof raw !== 'string') return null;
    const trimmed = raw.trim();
    if (!SAFE_JAR_RE.test(trimmed)) return null;
    if (trimmed.includes('..') || /-sources\.jar$/i.test(trimmed)) return null;
    return trimmed;
}

function sanitizeReleaseObject(rel) {
    if (!rel || typeof rel !== 'object') return null;
    const tag = sanitizeTag(rel.tag);
    if (!tag) return null;
    const version = tag.replace(/^v/i, '');
    const jarName = sanitizeJarName(rel.jarName) || `meteorbounce-${version}.jar`;
    const defaultReleaseUrl = `https://github.com/${REPO}/releases/tag/${tag}`;
    const defaultJarUrl = `https://github.com/${REPO}/releases/download/${tag}/${jarName}`;
    const defaultSourcesUrl = `https://github.com/${REPO}/releases/download/${tag}/meteorbounce-${version}-sources.zip`;
    const defaultManifestUrl = `https://github.com/${REPO}/releases/download/${tag}/release-manifest.json`;
    const defaultSigUrl = `https://github.com/${REPO}/releases/download/${tag}/release-manifest.json.sig`;

    const releaseUrl = sanitizeGitHubUrl(rel.releaseUrl, '');
    const jarUrl = sanitizeGitHubUrl(rel.jarUrl, '');
    const sourcesUrl = sanitizeGitHubUrl(rel.sourcesUrl, defaultSourcesUrl);
    const manifestUrl = sanitizeGitHubUrl(rel.manifestUrl, defaultManifestUrl);
    const sigUrl = sanitizeGitHubUrl(rel.sigUrl, defaultSigUrl);
    if (!releaseUrl || !jarUrl) return null;

    return {
        tag,
        version,
        releaseUrl,
        jarName,
        jarUrl,
        sourcesUrl,
        manifestUrl,
        sigUrl,
    };
}

function parseReleasePayload(data) {
    const tag = sanitizeTag(data?.tag_name);
    if (!tag) return FALLBACK_RELEASE;
    const version = tag.replace(/^v/i, '');
    const assets = Array.isArray(data?.assets) ? data.assets : [];
    const findAsset = (pred) => assets.find((a) => typeof a?.name === 'string' && pred(a.name));
    const jarAsset = findAsset((n) => sanitizeJarName(n) !== null);
    const srcAsset = findAsset((n) => /-sources\.zip$/i.test(n));
    const manifestAsset = findAsset((n) => n === 'release-manifest.json');
    const sigAsset = findAsset((n) => n === 'release-manifest.json.sig');

    const jarName = sanitizeJarName(jarAsset?.name) || `meteorbounce-${version}.jar`;
    const candidate = {
        tag,
        version,
        releaseUrl: sanitizeGitHubUrl(data?.html_url, `https://github.com/${REPO}/releases/tag/${tag}`),
        jarName,
        jarUrl: sanitizeGitHubUrl(
            jarAsset?.browser_download_url,
            `https://github.com/${REPO}/releases/download/${tag}/${jarName}`
        ),
        sourcesUrl: sanitizeGitHubUrl(
            srcAsset?.browser_download_url,
            `https://github.com/${REPO}/releases/download/${tag}/meteorbounce-${version}-sources.zip`
        ),
        manifestUrl: sanitizeGitHubUrl(
            manifestAsset?.browser_download_url,
            `https://github.com/${REPO}/releases/download/${tag}/release-manifest.json`
        ),
        sigUrl: sanitizeGitHubUrl(
            sigAsset?.browser_download_url,
            `https://github.com/${REPO}/releases/download/${tag}/release-manifest.json.sig`
        ),
    };
    return sanitizeReleaseObject(candidate) || FALLBACK_RELEASE;
}

async function hydrateLatestRelease() {
    applyReleaseMetadata(FALLBACK_RELEASE);
    try {
        const cachedRaw = sessionStorage.getItem(CACHE_KEY);
        if (cachedRaw) {
            const cached = JSON.parse(cachedRaw);
            const safeCached = cached?.ts && Date.now() - cached.ts < CACHE_TTL_MS
                ? sanitizeReleaseObject(cached.rel)
                : null;
            if (safeCached) {
                applyReleaseMetadata(safeCached);
                return;
            }
        }
    } catch {
        // Ignore restricted storage
    }

    const ctrl = new AbortController();
    const timeoutId = window.setTimeout(() => ctrl.abort(), 5000);
    try {
        const resp = await fetch(API_URL, {
            headers: { Accept: 'application/vnd.github+json' },
            signal: ctrl.signal,
        });
        if (!resp.ok) return;
        const data = await resp.json();
        const rel = parseReleasePayload(data);
        applyReleaseMetadata(rel);
        try {
            sessionStorage.setItem(CACHE_KEY, JSON.stringify({ ts: Date.now(), rel }));
        } catch {
            // Ignore restricted storage
        }
    } catch {
        // Silent graceful fallback to FALLBACK_RELEASE
    } finally {
        window.clearTimeout(timeoutId);
    }
}

// Kick off boot intro + staggered primary button entrance + live GitHub release hydration
hydrateLatestRelease();
if (!reducedMotion) {
    primaryGroup.classList.add('is-entering');
    window.setTimeout(() => primaryGroup.classList.remove('is-entering'), 900);
}
intro.start();
