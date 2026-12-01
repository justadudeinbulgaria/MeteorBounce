<script lang="ts">
    export let width = "261.263px";
    export let height = "98px";
    export let badgeFill = "var(--accent-color)";
    export let badgeTextFill = "#f6f0ff";
    export let badgeGroupClass = "";

    // Optional boot-to-title transition hooks (default to static visible state for HUD/Inventory/etc.)
    export let hideBadge = false;
    export let hideWordmark = false;
    export let bumpKey = 0;

    const uid = `mb-logo-${Math.random().toString(36).slice(2, 8)}`;

    const G = {
        M: "M 0 100 L 0 0 L 18 0 L 42 46 L 66 0 L 84 0 L 84 100 L 66 100 L 66 36 L 47 74 L 37 74 L 18 36 L 18 100 Z",
        B: "M 0 0 L 37 0 A 26 26 0 0 1 54.049 45.63 A 29 29 0 0 1 40 100 L 0 100 Z M 18 15 L 18 37 L 36 37 A 11 11 0 0 0 47 26 A 11 11 0 0 0 36 15 Z M 18 56 L 18 85 L 39 85 A 14.5 14.5 0 0 0 53.5 70.5 A 14.5 14.5 0 0 0 39 56 Z",
        e: "M 62.807 84.06 A 34 34 0 0 1 2.285 53.746 A 34 34 0 0 1 67.466 72 L 17.029 72 A 18 18 0 0 0 49.251 75.561 Z M 50.125 58 A 18 18 0 0 0 17.875 58 Z",
        t: "M 12 12 L 28 12 L 28 32 L 43 32 L 43 47 L 28 47 L 28 78 A 6 6 0 0 0 34 84 L 45 84 L 45 100 L 34 100 A 22 22 0 0 1 12 78 L 12 47 L 0 47 L 0 32 L 12 32 Z",
        o: "M 68 66 A 34 34 0 0 1 0 66 A 34 34 0 0 1 68 66 Z M 52 66 A 18 18 0 0 0 16 66 A 18 18 0 0 0 52 66 Z",
        r: "M 0 32 L 16 32 L 16 34.467 A 30 30 0 0 1 43.07 33.997 L 36.1 48.399 A 14 14 0 0 0 16 61 L 16 100 L 0 100 Z",
        u: "M 0 32 L 16 32 L 16 70 A 14 14 0 0 0 30 84 A 14 14 0 0 0 44 70 L 44 32 L 60 32 L 60 100 L 44 100 L 44 96.533 A 30 30 0 0 1 0 70 Z",
        n: "M 0 32 L 16 32 L 16 34.467 A 30 30 0 0 1 60 61 L 60 100 L 44 100 L 44 61 A 14 14 0 0 0 30 47 A 14 14 0 0 0 16 61 L 16 100 L 0 100 Z",
        c: "M 61.271 86.305 A 34 34 0 0 1 0 66 A 34 34 0 0 1 61.271 45.695 L 48.438 55.25 A 18 18 0 0 0 16 66 A 18 18 0 0 0 48.438 76.75 Z",
    };

    const METEOR_GLYPHS = [
        { d: G.M, x: 0 },
        { d: G.e, x: 92 },
        { d: G.t, x: 167 },
        { d: G.e, x: 221 },
        { d: G.o, x: 296 },
        { d: G.r, x: 372 },
    ];

    const BOUNCE_GLYPHS = [
        { d: G.B, x: 0 },
        { d: G.o, x: 78 },
        { d: G.u, x: 154 },
        { d: G.n, x: 222 },
        { d: G.c, x: 290 },
        { d: G.e, x: 359 },
    ];

    const SPARKS = [
        { dx: 18, dy: -26, color: "#ff5a4d", size: 6.5, delay: 0 },
        { dx: 34, dy: -16, color: "#ffe08a", size: 5.5, delay: 30 },
        { dx: 42, dy: -2, color: "#c49bff", size: 5.0, delay: 45 },
        { dx: 26, dy: 14, color: "#ff6d5e", size: 4.4, delay: 60 },
        { dx: 4, dy: -32, color: "#ffffff", size: 4.8, delay: 20 },
        { dx: -14, dy: -24, color: "#8e88ff", size: 4.5, delay: 50 },
    ];
</script>

<svg
    class="liquidbounce-logo"
    xmlns="http://www.w3.org/2000/svg"
    viewBox="0 0 261.263 98"
    aria-hidden="true"
    style={`width: ${width}; height: ${height};`}
>
    <defs>
        <slot name="defs" />
        <clipPath id={`${uid}-clip`}>
            <rect x="0" y="9" width="80" height="80" rx="19" />
        </clipPath>
        <clipPath id={`${uid}-water-clip`}>
            <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5 L 80 89 L 0 89 Z" />
        </clipPath>
        <radialGradient id={`${uid}-bg`} cx="45%" cy="54%" r="72%">
            <stop offset="0%" stop-color="#2e186e" />
            <stop offset="50%" stop-color="#150d3b" />
            <stop offset="100%" stop-color="#050312" />
        </radialGradient>
        <linearGradient id={`${uid}-glass`} x1="0" y1="9" x2="0" y2="44" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stop-color="#ffffff" stop-opacity="0.18" />
            <stop offset="100%" stop-color="#ffffff" stop-opacity="0" />
        </linearGradient>
        <linearGradient id={`${uid}-water`} x1="0" y1="62" x2="0" y2="89" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stop-color="#2c2478" stop-opacity="0.96" />
            <stop offset="48%" stop-color="#161248" stop-opacity="0.98" />
            <stop offset="100%" stop-color="#060518" />
        </linearGradient>
        <linearGradient id={`${uid}-crest`} x1="0" y1="0" x2="80" y2="0" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stop-color="#5e66ff" stop-opacity="0.58" />
            <stop offset="46%" stop-color="#d8d2ff" stop-opacity="0.98" />
            <stop offset="78%" stop-color="#ff6e60" stop-opacity="0.92" />
            <stop offset="100%" stop-color="#6c64ff" stop-opacity="0.52" />
        </linearGradient>
        <radialGradient id={`${uid}-red`} cx="50%" cy="50%" r="50%">
            <stop offset="0%" stop-color="#fff4ee" stop-opacity="0.98" />
            <stop offset="30%" stop-color="#ff4d42" stop-opacity="0.72" />
            <stop offset="100%" stop-color="#d91c24" stop-opacity="0" />
        </radialGradient>
        <linearGradient id={`${uid}-trail`} x1="79" y1="10" x2="58" y2="27" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stop-color="#d91c24" stop-opacity="0" />
            <stop offset="56%" stop-color="#ff4d42" stop-opacity="0.78" />
            <stop offset="100%" stop-color="#fff4ee" stop-opacity="0.98" />
        </linearGradient>
        <linearGradient id={`${uid}-rim`} x1="0" y1="9" x2="80" y2="89" gradientUnits="userSpaceOnUse">
            <stop offset="0%" stop-color="#dfd0ff" stop-opacity="0.82" />
            <stop offset="45%" stop-color="#8b5cf6" stop-opacity="0.62" />
            <stop offset="75%" stop-color="#5a56e8" stop-opacity="0.52" />
            <stop offset="100%" stop-color="#ff5a4d" stop-opacity="0.72" />
        </linearGradient>
    </defs>

    <!-- Sculpted MB badge with blueish-purple water + reflection + blazing fiery red meteor -->
    {#key bumpKey}
        <g
            data-mb-logo-badge
            class={`mb-badge-root ${badgeGroupClass}`}
            class:is-hidden={hideBadge}
            class:is-bumping={bumpKey > 0}
        >
            <g clip-path={`url(#${uid}-clip)`}>
                <rect x="0" y="9" width="80" height="80" fill={`url(#${uid}-bg)`} />
                <ellipse cx="40" cy="14" rx="38" ry="18" fill={`url(#${uid}-glass)`} />
                <circle cx="61" cy="25.5" r="22" fill={`url(#${uid}-red)`} />
                <path d="M 80 10 Q 71 16, 62.5 27.5 L 59.5 24 Q 69 13, 78 8 Z" fill={`url(#${uid}-trail)`} />

                <!-- Soft depth shadow + MB monogram -->
                <g transform="translate(11.5, 31.2) scale(0.34)" opacity="0.42">
                    <path d={G.M} fill="#050312" fill-rule="evenodd" />
                    <path d={G.B} transform="translate(95, 0)" fill="#050312" fill-rule="evenodd" />
                </g>
                <g transform="translate(11.5, 29.5) scale(0.34)">
                    <path d={G.M} fill={badgeTextFill} fill-rule="evenodd" />
                    <path d={G.B} transform="translate(95, 0)" fill={badgeFill} fill-rule="evenodd" />
                </g>

                <!-- Blueish-purple twilight water body + mirrored MB reflection -->
                <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5 L 80 89 L 0 89 Z" fill={`url(#${uid}-water)`} />
                <g clip-path={`url(#${uid}-water-clip)`} opacity="0.3">
                    <g transform="translate(11.5, 99) scale(0.34, -0.21)">
                        <path d={G.M} fill="#b8b4ff" fill-rule="evenodd" />
                        <path d={G.B} transform="translate(95, 0)" fill="#8c78ff" fill-rule="evenodd" />
                    </g>
                </g>
                <path d="M 10 72 Q 32 70, 52 72.5 T 74 71" fill="none" stroke="#9e9bff" stroke-opacity="0.32" stroke-width="0.9" stroke-linecap="round" />

                <!-- Luminous blueish-purple crest -->
                <path d="M 0 64 Q 25 60.2, 42 64.5 T 80 62.5" fill="none" stroke={`url(#${uid}-crest)`} stroke-width="2.1" stroke-linecap="round" />
                <path d="M 8 63.6 Q 27 60.6, 42 64.2 T 74 62.5" fill="none" stroke="#f5f2ff" stroke-opacity="0.62" stroke-width="0.75" stroke-linecap="round" />

                <!-- Micro starlight + blazing 4-point red meteor -->
                <path d="M 16 20 Q 16.8 22.8 19.6 23.6 Q 16.8 24.4 16 27.2 Q 15.2 24.4 12.4 23.6 Q 15.2 22.8 16 20 Z" fill="#d8ccff" opacity="0.58" />
                <path
                    d="M 61 16.2 Q 62.8 23.8 70.4 25.5 Q 62.8 27.2 61 34.8 Q 59.2 27.2 51.6 25.5 Q 59.2 23.8 61 16.2 Z"
                    fill="#ff4d42"
                    stroke="#ffe0d8"
                    stroke-width="0.75"
                    stroke-linejoin="round"
                />
                <circle cx="61" cy="25.5" r="2.0" fill="#fff6f2" />
            </g>

            <!-- Glass rim + impact light-up flash overlay -->
            <rect x="0.8" y="9.8" width="78.4" height="78.4" rx="18.2" fill="none" stroke={`url(#${uid}-rim)`} stroke-width="1.65" />
            <rect
                class="mb-bump-flash"
                x="0.8"
                y="9.8"
                width="78.4"
                height="78.4"
                rx="18.2"
                fill="#f6eeff"
                opacity="0"
            />
        </g>

        <!-- Super Mario bump star sparks bursting out to the upper-right on impact -->
        {#if bumpKey > 0}
            <g class="mb-sparks" transform="translate(56, 26)">
                {#each SPARKS as s}
                    <g
                        class="mb-spark"
                        style={`--dx:${s.dx}px; --dy:${s.dy}px; --delay:${s.delay}ms;`}
                    >
                        <path
                            d={`M 0 ${-s.size} Q ${s.size * 0.22} ${-s.size * 0.22} ${s.size} 0 Q ${s.size * 0.22} ${s.size * 0.22} 0 ${s.size} Q ${-s.size * 0.22} ${s.size * 0.22} ${-s.size} 0 Q ${-s.size * 0.22} ${-s.size * 0.22} 0 ${-s.size} Z`}
                            fill={s.color}
                        />
                    </g>
                {/each}
            </g>
        {/if}

        <!-- Stacked two-line geometric Meteor / Bounce wordmark -->
        <g
            class="mb-wordmark"
            class:is-hidden={hideWordmark}
            class:is-revealed={!hideWordmark && bumpKey > 0}
        >
            <g transform="translate(95, 14) scale(0.352)">
                {#each METEOR_GLYPHS as glyph}
                    <path d={glyph.d} transform={`translate(${glyph.x}, 0)`} fill={badgeTextFill} fill-rule="evenodd" />
                {/each}
            </g>
            <g transform="translate(95, 54) scale(0.352)">
                {#each BOUNCE_GLYPHS as glyph}
                    <path d={glyph.d} transform={`translate(${glyph.x}, 0)`} fill={badgeFill} fill-rule="evenodd" />
                {/each}
            </g>
        </g>
    {/key}
</svg>

<style>
    .liquidbounce-logo {
        display: block;
        flex: 0 0 auto;
        overflow: visible;
    }

    .mb-badge-root {
        transform-box: fill-box;
        transform-origin: center;
        transition: opacity 120ms ease;
    }

    .mb-badge-root.is-hidden {
        opacity: 0;
    }

    .mb-badge-root.is-bumping {
        animation: mb-mario-bump 560ms cubic-bezier(0.22, 1.38, 0.36, 1) forwards;
    }

    .mb-badge-root.is-bumping .mb-bump-flash {
        animation: mb-bump-flash 520ms ease-out forwards;
    }

    .mb-wordmark {
        transform-box: fill-box;
        transform-origin: left center;
        transition: opacity 180ms ease;
    }

    .mb-wordmark.is-hidden {
        opacity: 0;
        transform: translateX(-20px) scale(0.94);
    }

    .mb-wordmark.is-revealed {
        animation: mb-wordmark-pop 520ms cubic-bezier(0.22, 1.24, 0.36, 1) 70ms both;
    }

    .mb-sparks {
        pointer-events: none;
    }

    .mb-spark {
        opacity: 0;
        animation: mb-spark-burst 560ms cubic-bezier(0.16, 1, 0.3, 1) var(--delay) forwards;
    }

    @keyframes mb-mario-bump {
        0% {
            transform: translate(0px, 0px) scale(1) rotate(0deg);
            filter: drop-shadow(0 0 0px rgba(168, 85, 247, 0));
        }
        28% {
            transform: translate(11px, -15px) scale(1.13) rotate(4.5deg);
            filter: brightness(1.55)
                drop-shadow(0 0 18px rgba(196, 132, 255, 0.95))
                drop-shadow(0 0 32px rgba(255, 77, 66, 0.72));
        }
        58% {
            transform: translate(3px, 2px) scale(0.97) rotate(-1deg);
            filter: brightness(1.22)
                drop-shadow(0 0 14px rgba(168, 85, 247, 0.65));
        }
        80% {
            transform: translate(1.5px, -3px) scale(1.02) rotate(0.6deg);
            filter: brightness(1.08)
                drop-shadow(0 0 8px rgba(134, 65, 217, 0.38));
        }
        100% {
            transform: translate(0px, 0px) scale(1) rotate(0deg);
            filter: brightness(1) drop-shadow(0 0 0px rgba(134, 65, 217, 0));
        }
    }

    @keyframes mb-bump-flash {
        0% {
            opacity: 0;
        }
        24% {
            opacity: 0.42;
        }
        100% {
            opacity: 0;
        }
    }

    @keyframes mb-wordmark-pop {
        0% {
            opacity: 0;
            transform: translateX(-26px) translateY(3px) scale(0.92);
            filter: brightness(1.5) drop-shadow(0 0 16px rgba(196, 132, 255, 0.9));
        }
        55% {
            opacity: 1;
            transform: translateX(4px) translateY(-1px) scale(1.02);
            filter: brightness(1.25) drop-shadow(0 0 14px rgba(168, 85, 247, 0.68));
        }
        100% {
            opacity: 1;
            transform: translateX(0px) translateY(0px) scale(1);
            filter: brightness(1) drop-shadow(0 0 0px rgba(168, 85, 247, 0));
        }
    }

    @keyframes mb-spark-burst {
        0% {
            opacity: 0;
            transform: translate(0px, 0px) scale(0.25) rotate(0deg);
        }
        25% {
            opacity: 1;
        }
        100% {
            opacity: 0;
            transform: translate(var(--dx), var(--dy)) scale(1.1) rotate(65deg);
        }
    }
</style>
