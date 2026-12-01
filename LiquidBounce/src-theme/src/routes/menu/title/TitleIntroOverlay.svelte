<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import MeteorBounceLoader from "../../../components/MeteorBounceLoader.svelte";
    import {
        finishTitleIntro,
        titleIntroStage,
        triggerLogoBump,
    } from "./title_intro_store";

    const HOLD_MS = 720;
    const FLY_MS = 640;
    const SETTLE_MS = 620;

    const G_M =
        "M 0 100 L 0 0 L 18 0 L 42 46 L 66 0 L 84 0 L 84 100 L 66 100 L 66 36 L 47 74 L 37 74 L 18 36 L 18 100 Z";
    const G_B =
        "M 0 0 L 37 0 A 26 26 0 0 1 54.049 45.63 A 29 29 0 0 1 40 100 L 0 100 Z M 18 15 L 18 37 L 36 37 A 11 11 0 0 0 47 26 A 11 11 0 0 0 36 15 Z M 18 56 L 18 85 L 39 85 A 14.5 14.5 0 0 0 53.5 70.5 A 14.5 14.5 0 0 0 39 56 Z";

    let timers: number[] = [];
    let flying = false;
    let badgeHandedOff = false;
    let holdStarted = false;

    let badgeStyle = "";

    function startHoldSequence() {
        if (holdStarted || flying || badgeHandedOff) return;
        holdStarted = true;
        timers.push(window.setTimeout(beginFlight, HOLD_MS));
    }

    function clearTimers() {
        timers.forEach((id) => window.clearTimeout(id));
        timers = [];
    }

    function computeCenterRect() {
        const vw = window.innerWidth || 1280;
        const vh = window.innerHeight || 720;
        const size = Math.max(108, Math.min(168, vh * 0.22));
        return {
            left: vw * 0.5 - size * 0.5,
            top: vh * 0.52 - size * 0.5,
            width: size,
            height: size,
        };
    }

    function measureHeaderBadgeRect() {
        const el = document.querySelector("[data-mb-logo-badge]");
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
        return { left: 40, top: 48, width: 64, height: 64 };
    }

    function setBadgeBox(box: { left: number; top: number; width: number; height: number }) {
        badgeStyle = `transform: translate3d(${box.left.toFixed(1)}px, ${box.top.toFixed(1)}px, 0); width: ${box.width.toFixed(1)}px; height: ${box.height.toFixed(1)}px;`;
    }

    function beginFlight() {
        if (flying || badgeHandedOff) return;
        flying = true;
        titleIntroStage.set("flying");
        const target = measureHeaderBadgeRect();
        requestAnimationFrame(() => {
            setBadgeBox(target);
        });

        timers.push(
            window.setTimeout(() => {
                badgeHandedOff = true;
                titleIntroStage.set("bumped");
                triggerLogoBump();

                timers.push(
                    window.setTimeout(() => {
                        finishTitleIntro();
                    }, SETTLE_MS)
                );
            }, FLY_MS)
        );
    }

    function skipToBump() {
        clearTimers();
        if (!badgeHandedOff) {
            flying = true;
            badgeHandedOff = true;
            titleIntroStage.set("bumped");
            triggerLogoBump();
            timers.push(
                window.setTimeout(() => {
                    finishTitleIntro();
                }, SETTLE_MS)
            );
        }
    }

    function onKeyDown(event: KeyboardEvent) {
        if (event.key === "Escape" || event.key === "Enter" || event.key === " ") {
            skipToBump();
        }
    }

    onMount(() => {
        setBadgeBox(computeCenterRect());
        // Wait for the Worker water curtain to paint (or cap at 180ms) before starting HOLD_MS
        timers.push(window.setTimeout(startHoldSequence, 180));
        window.addEventListener("keydown", onKeyDown);
    });

    onDestroy(() => {
        clearTimers();
        window.removeEventListener("keydown", onKeyDown);
    });
</script>

<!-- svelte-ignore a11y-click-events-have-key-events -->
<!-- svelte-ignore a11y-no-static-element-interactions -->
<div
    class="title-intro-overlay"
    class:is-flying={flying}
    class:is-handed-off={badgeHandedOff}
    on:click={skipToBump}
>
    <!-- Decoupled OffscreenCanvas Worker blueish-purple water + fiery red meteors curtain -->
    <div class="water-curtain" class:fade-out={flying}>
        <MeteorBounceLoader
            mode="water"
            showHud={false}
            fadeInOnStart={false}
            interactive={false}
            maxMeteors={8}
            on:ready={startHoldSequence}
        />
    </div>

    <!-- Sculpted MB badge gliding seamlessly from center water horizon -> top-left header slot -->
    {#if !badgeHandedOff}
        <div class="flying-badge" class:in-flight={flying} style={badgeStyle}>
            <svg viewBox="0 9 80 80" xmlns="http://www.w3.org/2000/svg" aria-hidden="true">
                <defs>
                    <clipPath id="intro-badge-clip">
                        <rect x="0" y="9" width="80" height="80" rx="19" />
                    </clipPath>
                    <clipPath id="intro-water-clip">
                        <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5 L 80 89 L 0 89 Z" />
                    </clipPath>
                    <radialGradient id="intro-bg" cx="45%" cy="54%" r="72%">
                        <stop offset="0%" stop-color="#2e186e" />
                        <stop offset="50%" stop-color="#150d3b" />
                        <stop offset="100%" stop-color="#050312" />
                    </radialGradient>
                    <linearGradient id="intro-glass" x1="0" y1="9" x2="0" y2="44" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stop-color="#ffffff" stop-opacity="0.2" />
                        <stop offset="100%" stop-color="#ffffff" stop-opacity="0" />
                    </linearGradient>
                    <linearGradient id="intro-water" x1="0" y1="62" x2="0" y2="89" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stop-color="#2c2478" stop-opacity="0.96" />
                        <stop offset="48%" stop-color="#161248" stop-opacity="0.98" />
                        <stop offset="100%" stop-color="#060518" />
                    </linearGradient>
                    <linearGradient id="intro-crest" x1="0" y1="0" x2="80" y2="0" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stop-color="#5e66ff" stop-opacity="0.62" />
                        <stop offset="46%" stop-color="#d8d2ff" stop-opacity="1" />
                        <stop offset="78%" stop-color="#ff6e60" stop-opacity="0.94" />
                        <stop offset="100%" stop-color="#6c64ff" stop-opacity="0.54" />
                    </linearGradient>
                    <radialGradient id="intro-red" cx="50%" cy="50%" r="50%">
                        <stop offset="0%" stop-color="#fff4ee" stop-opacity="0.98" />
                        <stop offset="30%" stop-color="#ff4d42" stop-opacity="0.74" />
                        <stop offset="100%" stop-color="#d91c24" stop-opacity="0" />
                    </radialGradient>
                    <linearGradient id="intro-trail" x1="79" y1="10" x2="58" y2="27" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stop-color="#d91c24" stop-opacity="0" />
                        <stop offset="56%" stop-color="#ff4d42" stop-opacity="0.8" />
                        <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.98" />
                    </linearGradient>
                    <linearGradient id="intro-rim" x1="0" y1="9" x2="80" y2="89" gradientUnits="userSpaceOnUse">
                        <stop offset="0%" stop-color="#dfd0ff" stop-opacity="0.88" />
                        <stop offset="45%" stop-color="#8b5cf6" stop-opacity="0.68" />
                        <stop offset="75%" stop-color="#5a56e8" stop-opacity="0.58" />
                        <stop offset="100%" stop-color="#ff5a4d" stop-opacity="0.78" />
                    </linearGradient>
                </defs>
                <g clip-path="url(#intro-badge-clip)">
                    <rect x="0" y="9" width="80" height="80" fill="url(#intro-bg)" />
                    <ellipse cx="40" cy="14" rx="38" ry="18" fill="url(#intro-glass)" />
                    <circle cx="61" cy="25.5" r="22" fill="url(#intro-red)" />
                    <path d="M 80 10 Q 71 16, 62.5 27.5 L 59.5 24 Q 69 13, 78 8 Z" fill="url(#intro-trail)" />
                    <g transform="translate(11.5, 29.5) scale(0.34)">
                        <path d={G_M} fill="#f6f0ff" fill-rule="evenodd" />
                        <path d={G_B} transform="translate(95, 0)" fill="#8641d9" fill-rule="evenodd" />
                    </g>
                    <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5 L 80 89 L 0 89 Z" fill="url(#intro-water)" />
                    <g clip-path="url(#intro-water-clip)" opacity="0.32">
                        <g transform="translate(11.5, 99) scale(0.34, -0.21)">
                            <path d={G_M} fill="#b8b4ff" fill-rule="evenodd" />
                            <path d={G_B} transform="translate(95, 0)" fill="#8c78ff" fill-rule="evenodd" />
                        </g>
                    </g>
                    <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5" fill="none" stroke="url(#intro-crest)" stroke-width="2.1" stroke-linecap="round" />
                    <path
                        d="M 61 16.2 Q 62.8 23.8 70.4 25.5 Q 62.8 27.2 61 34.8 Q 59.2 27.2 51.6 25.5 Q 59.2 23.8 61 16.2 Z"
                        fill="#ff4d42"
                        stroke="#ffe0d8"
                        stroke-width="0.75"
                        stroke-linejoin="round"
                    />
                    <circle cx="61" cy="25.5" r="2.0" fill="#fff6f2" />
                </g>
                <rect x="0.8" y="9.8" width="78.4" height="78.4" rx="18.2" fill="none" stroke="url(#intro-rim)" stroke-width="1.65" />
            </svg>
        </div>
    {/if}
</div>

<style lang="scss">
    .title-intro-overlay {
        position: fixed;
        inset: 0;
        z-index: 8800;
        pointer-events: auto;

        &.is-handed-off {
            pointer-events: none;
        }
    }

    .water-curtain {
        position: fixed;
        inset: 0;
        opacity: 1;
        transform: translate3d(0, 0, 0);
        transition:
            opacity 580ms cubic-bezier(0.22, 1, 0.36, 1),
            transform 640ms cubic-bezier(0.22, 1, 0.36, 1);

        &.fade-out {
            opacity: 0;
            transform: translate3d(0, 36px, 0);
            pointer-events: none;
        }
    }

    .flying-badge {
        position: fixed;
        top: 0;
        left: 0;
        z-index: 9100;
        pointer-events: none;
        will-change: transform, width, height, filter;
        filter:
            drop-shadow(0 12px 32px rgba(4, 3, 14, 0.72))
            drop-shadow(0 0 28px rgba(134, 65, 217, 0.65))
            drop-shadow(0 0 14px rgba(255, 77, 66, 0.32));

        svg {
            display: block;
            width: 100%;
            height: 100%;
        }

        &.in-flight {
            transition:
                transform 640ms cubic-bezier(0.22, 1, 0.36, 1),
                width 640ms cubic-bezier(0.22, 1, 0.36, 1),
                height 640ms cubic-bezier(0.22, 1, 0.36, 1),
                filter 640ms ease;
            filter:
                drop-shadow(0 8px 24px rgba(4, 3, 14, 0.5))
                drop-shadow(0 0 32px rgba(168, 85, 247, 0.78))
                drop-shadow(0 0 16px rgba(255, 77, 66, 0.45));
        }
    }
</style>
