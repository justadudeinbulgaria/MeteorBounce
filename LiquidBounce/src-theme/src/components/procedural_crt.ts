export type CrtPreset = "terminal" | "compass" | "signal" | "static" | "radar";
export type CrtPhase = "working" | "finished" | "paused" | "alert" | "idle";

export interface CrtDrawOptions {
    preset: CrtPreset;
    phase: CrtPhase;
    elapsedMs: number;
    width: number;
    height: number;
    headerText?: string;
    progress?: number | null;
    showProgressBar?: boolean;
}

export interface CrtPresetSpec {
    id: CrtPreset;
    defaultWorkingHeader: string;
    defaultFinishedHeader: string;
    defaultPausedHeader: string;
    defaultAlertHeader: string;
    defaultIdleHeader: string;
    workingMask: readonly string[];
    finishedMask: readonly string[];
    alertMask: readonly string[];
}

export interface BaritoneLikeStatus {
    active?: boolean;
    pausedBy?: readonly string[];
    lastFailure?: string | null;
    headline?: string;
    progressDone?: number | null;
    progressTotal?: number | null;
    goalText?: string | null;
}

export interface BaritoneCrtViewState {
    phase: CrtPhase;
    active: boolean;
    headerText: string;
    progress: number | null;
}

const GLYPHS = "01#$%@*+=:-.";
const STATIC_GLYPHS = " .:-=+*#%@01/\\|";

const TERMINAL_MASK: readonly string[] = [
    "....11111111....",
    "..112222222211..",
    ".12222222222221.",
    ".12200222200221.",
    "1222002222002221",
    "1222222002222221",
    ".12222222222221.",
    "..122121212221..",
    "...1111111111...",
    ".....11..11.....",
];

const CHECK_MASK: readonly string[] = [
    "................",
    ".............22.",
    "............222.",
    "...........222..",
    "..22......222...",
    "..222....222....",
    "...222..222.....",
    "....222222......",
    ".....2222.......",
    "......22........",
];

const COMPASS_MASK: readonly string[] = [
    ".......22.......",
    "......1221......",
    "....11.22.11....",
    "...1...22...1...",
    "..1..222222..1..",
    "..1..220022..1..",
    "...1...11...1...",
    "....11.11.11....",
    "......1111......",
    ".......11.......",
];

const SIGNAL_MASK: readonly string[] = [
    "..1..........1..",
    ".1..1......1..1.",
    "1..1..2222..1..1",
    "1..1..2222..1..1",
    ".1..1..22..1..1.",
    "..1....22....1..",
    ".......22.......",
    "......1221......",
    ".....112211.....",
    "....11111111....",
];

const STATIC_BROKEN_MASK: readonly string[] = [
    "..22........22..",
    "...222....222...",
    "....222..222....",
    ".....222222.....",
    "......2222......",
    "......2222......",
    ".....222222.....",
    "....222..222....",
    "...222....222...",
    "..22........22..",
];

const RADAR_MASK: readonly string[] = [
    "....11111111....",
    "..11........11..",
    ".1....1111....1.",
    ".1..1......1..1.",
    "1..1...22...1..1",
    "1..1...22...1..1",
    ".1..1......1..1.",
    ".1....1111....1.",
    "..11........11..",
    "....11111111....",
];

const SHIELD_OK_MASK: readonly string[] = [
    "...1111111111...",
    "..122222222221..",
    "..122222222221..",
    "..122222222221..",
    "...1222222221...",
    "...1222222221...",
    "....12222221....",
    ".....122221.....",
    "......1221......",
    ".......11.......",
];

export const CRT_PRESETS: Readonly<Record<CrtPreset, CrtPresetSpec>> = {
    terminal: {
        id: "terminal",
        defaultWorkingHeader: "INITIALIZING",
        defaultFinishedHeader: "COMPLETE",
        defaultPausedHeader: "PAUSED",
        defaultAlertHeader: "ERROR",
        defaultIdleHeader: "STANDBY",
        workingMask: TERMINAL_MASK,
        finishedMask: CHECK_MASK,
        alertMask: STATIC_BROKEN_MASK,
    },
    compass: {
        id: "compass",
        defaultWorkingHeader: "SOLVING PATH",
        defaultFinishedHeader: "ROUTE LOCKED",
        defaultPausedHeader: "PAUSED",
        defaultAlertHeader: "STALLED",
        defaultIdleHeader: "STANDBY",
        workingMask: COMPASS_MASK,
        finishedMask: CHECK_MASK,
        alertMask: STATIC_BROKEN_MASK,
    },
    signal: {
        id: "signal",
        defaultWorkingHeader: "PINGING",
        defaultFinishedHeader: "SYNCED",
        defaultPausedHeader: "WAITING",
        defaultAlertHeader: "NO SIGNAL",
        defaultIdleHeader: "READY",
        workingMask: SIGNAL_MASK,
        finishedMask: CHECK_MASK,
        alertMask: STATIC_BROKEN_MASK,
    },
    static: {
        id: "static",
        defaultWorkingHeader: "RECONNECTING",
        defaultFinishedHeader: "LINK RESTORED",
        defaultPausedHeader: "HOLDING",
        defaultAlertHeader: "SIGNAL LOST",
        defaultIdleHeader: "OFFLINE",
        workingMask: SIGNAL_MASK,
        finishedMask: CHECK_MASK,
        alertMask: STATIC_BROKEN_MASK,
    },
    radar: {
        id: "radar",
        defaultWorkingHeader: "SCANNING AC",
        defaultFinishedHeader: "SYNCED",
        defaultPausedHeader: "LOCKED",
        defaultAlertHeader: "ALERT",
        defaultIdleHeader: "PASSIVE",
        workingMask: RADAR_MASK,
        finishedMask: SHIELD_OK_MASK,
        alertMask: STATIC_BROKEN_MASK,
    },
};

export function getCrtPresetSpec(preset: CrtPreset): CrtPresetSpec {
    return CRT_PRESETS[preset] ?? CRT_PRESETS.terminal;
}

export function resolveBaritoneCrtState(
    status: BaritoneLikeStatus | null | undefined,
    justFinished = false,
): BaritoneCrtViewState {
    if (!status) {
        return {
            phase: "idle",
            active: false,
            headerText: "STANDBY",
            progress: null,
        };
    }

    const running = Boolean(status.active);
    const paused = (status.pausedBy?.length ?? 0) > 0;
    const failed = Boolean(status.lastFailure) && !running;
    const progress =
        status.progressTotal && status.progressTotal > 0
            ? Math.max(0, Math.min(1, (status.progressDone ?? 0) / status.progressTotal))
            : null;

    if (failed) {
        return {
            phase: "alert",
            active: true,
            headerText: "STALLED",
            progress: null,
        };
    }

    if (paused) {
        return {
            phase: "paused",
            active: false,
            headerText: "PAUSED",
            progress,
        };
    }

    if (running) {
        const headline = (status.headline ?? "").toLowerCase();
        const headerText = headline.includes("plan") || headline.includes("search")
            ? "SOLVING PATH"
            : "NAVIGATING";
        return {
            phase: "working",
            active: true,
            headerText,
            progress,
        };
    }

    if (justFinished) {
        return {
            phase: "finished",
            active: true,
            headerText: "ARRIVED",
            progress: 1,
        };
    }

    return {
        phase: "idle",
        active: false,
        headerText: "STANDBY",
        progress: null,
    };
}

function pseudoHash(x: number, y: number, tick: number): number {
    const n = Math.sin(x * 127.1 + y * 311.7 + tick * 74.7) * 43758.5453;
    return n - Math.floor(n);
}

function defaultHeaderFor(spec: CrtPresetSpec, phase: CrtPhase): string {
    switch (phase) {
        case "finished":
            return spec.defaultFinishedHeader;
        case "paused":
            return spec.defaultPausedHeader;
        case "alert":
            return spec.defaultAlertHeader;
        case "idle":
            return spec.defaultIdleHeader;
        default:
            return spec.defaultWorkingHeader;
    }
}

/**
 * Pure Canvas 2D clean-room ASCII/CRT frame renderer shared across all presets.
 */
export function drawProceduralCrtFrame(
    ctx: CanvasRenderingContext2D,
    options: CrtDrawOptions,
): void {
    const {
        preset,
        phase,
        elapsedMs,
        width,
        height,
        progress: progressOverride = null,
        showProgressBar = true,
    } = options;
    const spec = getCrtPresetSpec(preset);
    const tick = Math.floor(elapsedMs / 68);
    const cycleProgress =
        phase === "working"
            ? (elapsedMs % 1650) / 1650
            : phase === "finished"
                ? Math.min(1, elapsedMs / 460)
                : phase === "idle"
                    ? 0
                    : 0.5;
    const barProgress =
        progressOverride !== null && Number.isFinite(progressOverride)
            ? Math.max(0, Math.min(1, progressOverride))
            : cycleProgress;

    const compact = height < 104;
    const footerBoxH = showProgressBar ? (compact ? 20 : 26) : 0;
    const glyphAreaH = height - footerBoxH - (showProgressBar ? 8 : 4);

    // 1) Deep CRT phosphor backdrop
    ctx.fillStyle = "#030507";
    ctx.fillRect(0, 0, width, height);

    // Subtle radial phosphor glow
    const glow = ctx.createRadialGradient(
        width * 0.5,
        glyphAreaH * 0.52,
        4,
        width * 0.5,
        glyphAreaH * 0.52,
        Math.max(width, height) * 0.55,
    );
    if (phase === "finished") {
        glow.addColorStop(
            0,
            cycleProgress < 0.38 ? "rgba(168, 85, 247, 0.36)" : "rgba(74, 222, 128, 0.34)",
        );
    } else if (phase === "alert") {
        glow.addColorStop(0, "rgba(252, 65, 48, 0.28)");
    } else if (phase === "paused") {
        glow.addColorStop(0, "rgba(239, 191, 4, 0.22)");
    } else if (phase === "idle") {
        glow.addColorStop(0, "rgba(134, 65, 217, 0.10)");
    } else {
        glow.addColorStop(0, "rgba(134, 65, 217, 0.24)");
    }
    glow.addColorStop(1, "rgba(3, 5, 7, 0)");
    ctx.fillStyle = glow;
    ctx.fillRect(0, 0, width, height);

    // 2) Background ASCII matrix rain or CRT static snow
    const bgFontPx = compact ? 6.5 : 7;
    ctx.font = `bold ${bgFontPx}px ui-monospace, SFMono-Regular, Menlo, monospace`;
    ctx.textBaseline = "top";
    const colStep = 6;
    const rowStep = compact ? 6 : 7;
    const cols = Math.max(8, Math.floor((width - 4) / colStep));
    const rows = Math.max(6, Math.floor((glyphAreaH + 8) / rowStep));

    if (preset === "static" && phase === "alert") {
        // Retro CRT static snow field + occasional horizontal tear lines
        for (let r = 0; r < rows; r++) {
            for (let c = 0; c < cols; c++) {
                const h = pseudoHash(c, r, tick);
                if (h < 0.52) continue;
                const ch = STATIC_GLYPHS[Math.floor(h * STATIC_GLYPHS.length) % STATIC_GLYPHS.length];
                const alpha = 0.08 + (h - 0.52) * 0.42;
                ctx.fillStyle = h > 0.88
                    ? `rgba(252, 65, 48, ${alpha})`
                    : `rgba(196, 181, 253, ${alpha * 0.85})`;
                ctx.fillText(ch, 2 + c * colStep, 3 + r * rowStep);
            }
        }
        // Subtle horizontal CRT desync tear bars
        for (let b = 0; b < 3; b++) {
            if (pseudoHash(b, tick, 41) > 0.45) {
                const by = Math.floor(pseudoHash(b, tick, 19) * glyphAreaH);
                const bh = 1 + Math.floor(pseudoHash(b, tick, 29) * 3);
                ctx.fillStyle = b === 0 ? "rgba(252, 65, 48, 0.22)" : "rgba(168, 85, 247, 0.20)";
                ctx.fillRect(0, by, width, bh);
            }
        }
    } else if (phase !== "idle") {
        for (let col = 0; col < cols; col++) {
            const x = 2 + col * colStep;
            const speed = 1 + (col % 3) * 0.45;
            const headRow = Math.floor((elapsedMs * 0.012 * speed + col * 3.7) % (rows + 4));
            for (let trail = 0; trail < 5; trail++) {
                const row = headRow - trail;
                if (row < 0 || row >= rows) continue;
                const ch = GLYPHS[Math.floor(pseudoHash(col, row, tick) * GLYPHS.length)];
                const baseAlpha = (0.28 - trail * 0.05) * (phase === "finished" ? 1 - cycleProgress * 0.45 : 1);
                const alpha = Math.max(0.04, baseAlpha);
                if (phase === "alert") {
                    ctx.fillStyle = `rgba(252, 65, 48, ${alpha})`;
                } else if (phase === "paused") {
                    ctx.fillStyle = `rgba(239, 191, 4, ${alpha * 0.8})`;
                } else if (phase === "finished") {
                    ctx.fillStyle = `rgba(74, 222, 128, ${alpha})`;
                } else {
                    ctx.fillStyle = `rgba(52, 211, 153, ${alpha})`;
                }
                ctx.fillText(ch, x, 3 + row * rowStep);
            }
        }
    }

    // 3) Foreground ASCII emblem with preset-specific motion
    const mask =
        phase === "finished" && cycleProgress >= 0.34
            ? spec.finishedMask
            : phase === "alert"
                ? spec.alertMask
                : spec.workingMask;
    const glitchBurst = phase === "finished" && cycleProgress < 0.38;
    const cellW = compact ? 5 : 6;
    const cellH = compact ? 5.2 : 7;
    const emblemW = mask[0].length * cellW;
    const emblemH = mask.length * cellH;
    const originX = Math.floor((width - emblemW) / 2);
    const originY = Math.max(4, Math.floor((glyphAreaH - emblemH) / 2) + 2);

    const radarAngle = (elapsedMs * 0.0055) % (Math.PI * 2);
    const signalWave = (tick % 4);
    const compassBeam = (tick % 8);

    for (let r = 0; r < mask.length; r++) {
        const rowStr = mask[r];
        const rowJitter = glitchBurst
            ? Math.round((pseudoHash(r, tick, 9) - 0.5) * 18)
            : phase === "alert" && pseudoHash(r, tick, 13) > 0.78
                ? (tick % 2 === 0 ? 3 : -3)
                : phase === "working" && pseudoHash(r, tick, 3) > 0.94
                    ? (tick % 2 === 0 ? 2 : -2)
                    : 0;

        for (let c = 0; c < rowStr.length; c++) {
            const cell = rowStr[c];
            if (cell === ".") continue;

            // Signal preset pulses outer wave rings outward smoothly
            if (preset === "signal" && phase === "working" && cell === "1") {
                const distFromCenter = Math.abs(c - 7.5);
                const ring = distFromCenter > 5 ? 2 : distFromCenter > 3 ? 1 : 0;
                if (signalWave === 0 && ring === 2) continue;
                if (signalWave === 3 && ring === 0) continue;
            }

            const gx = originX + c * cellW + rowJitter;
            const gy = originY + r * cellH;
            const ch = phase === "idle"
                ? (cell === "2" ? "+" : ":")
                : GLYPHS[Math.floor(pseudoHash(c, r, tick) * GLYPHS.length)];

            if (glitchBurst) {
                ctx.fillStyle = "rgba(192, 132, 252, 0.85)";
                ctx.fillText(ch, gx - 2, gy);
                ctx.fillStyle = "rgba(74, 222, 128, 0.92)";
                ctx.fillText(ch, gx + 1, gy);
            } else if (phase === "finished") {
                ctx.fillStyle = "#4ade80";
                ctx.fillText(ch, gx, gy);
            } else if (phase === "alert") {
                if (preset === "static" && pseudoHash(c, r, tick + 5) > 0.82) {
                    ctx.fillStyle = "rgba(192, 132, 252, 0.82)";
                    ctx.fillText(ch, gx - 1, gy);
                }
                ctx.fillStyle = pseudoHash(c, r, tick) > 0.5 ? "#fc4130" : "#fca5a5";
                ctx.fillText(ch, gx, gy);
            } else if (phase === "paused") {
                ctx.fillStyle = cell === "2" ? "#fef08a" : "#efbf04";
                ctx.fillText(ch, gx, gy);
            } else if (phase === "idle") {
                ctx.fillStyle = cell === "2" ? "rgba(192, 132, 252, 0.45)" : "rgba(110, 231, 183, 0.28)";
                ctx.fillText(ch, gx, gy);
            } else if (preset === "radar") {
                const angle = Math.atan2(r - 4.5, c - 7.5);
                const diff = Math.abs(Math.atan2(Math.sin(angle - radarAngle), Math.cos(angle - radarAngle)));
                ctx.fillStyle = diff < 0.7 || cell === "2" ? "#4ade80" : "#a855f7";
                ctx.fillText(ch, gx, gy);
            } else if (preset === "compass" && cell === "2") {
                ctx.fillStyle = (r + compassBeam) % 4 === 0 ? "#4ade80" : "#e9d5ff";
                ctx.fillText(ch, gx, gy);
            } else if (cell === "2") {
                ctx.fillStyle = pseudoHash(c, r, tick + 11) > 0.72 ? "#e9d5ff" : "#c084fc";
                ctx.fillText(ch, gx, gy);
            } else {
                ctx.fillStyle = "#6ee7b7";
                ctx.fillText(ch, gx, gy);
            }
        }
    }

    // Horizontal CRT glitch bars during the finish flash
    if (glitchBurst) {
        for (let i = 0; i < 4; i++) {
            const by = Math.floor(pseudoHash(i, tick, 17) * glyphAreaH);
            const bh = 2 + Math.floor(pseudoHash(i, tick, 23) * 4);
            ctx.fillStyle = i % 2 === 0 ? "rgba(168, 85, 247, 0.38)" : "rgba(74, 222, 128, 0.28)";
            ctx.fillRect(0, by, width, bh);
        }
    }

    // 4) Retro terminal progress frame at bottom of viewport
    if (showProgressBar) {
        const boxMarginX = Math.max(6, Math.round(width * 0.08));
        const boxX = boxMarginX;
        const boxY = height - footerBoxH - 6;
        const boxW = width - boxMarginX * 2;
        const boxH = footerBoxH;

        ctx.fillStyle = "rgba(6, 4, 14, 0.92)";
        ctx.fillRect(boxX, boxY, boxW, boxH);
        ctx.strokeStyle =
            phase === "finished"
                ? "rgba(74, 222, 128, 0.85)"
                : phase === "alert"
                    ? "rgba(252, 65, 48, 0.78)"
                    : phase === "paused"
                        ? "rgba(239, 191, 4, 0.72)"
                        : phase === "idle"
                            ? "rgba(167, 139, 250, 0.28)"
                            : "rgba(192, 132, 252, 0.65)";
        ctx.lineWidth = 1;
        ctx.strokeRect(boxX + 0.5, boxY + 0.5, boxW - 1, boxH - 1);

        const rawHeader = (options.headerText ?? defaultHeaderFor(spec, phase)).trim().toUpperCase();
        const dots = phase === "working" ? ".".repeat((tick % 3) + 1) : "";
        const label = phase === "working" && !rawHeader.endsWith(".") ? `${rawHeader}${dots}` : rawHeader;

        ctx.font = `bold ${compact ? 7 : 7.5}px ui-monospace, SFMono-Regular, Menlo, monospace`;
        ctx.textAlign = "center";
        ctx.fillStyle =
            phase === "finished"
                ? "#86efac"
                : phase === "alert"
                    ? "#fca5a5"
                    : phase === "paused"
                        ? "#fde047"
                        : phase === "idle"
                            ? "rgba(207, 196, 228, 0.6)"
                            : "#e9d5ff";
        ctx.fillText(label, width / 2, boxY + (compact ? 3 : 4));
        ctx.textAlign = "left";

        // Segmented retro bar inside frame
        const segCount = Math.max(8, Math.min(16, Math.floor((boxW - 12) / 8)));
        const segGap = 2;
        const innerX = boxX + 6;
        const innerY = boxY + (compact ? 12 : 15);
        const innerW = boxW - 12;
        const segW = (innerW - (segCount - 1) * segGap) / segCount;
        const barH = compact ? 4 : 6;
        const filledCount =
            phase === "finished"
                ? segCount
                : phase === "idle"
                    ? 0
                    : phase === "alert"
                        ? Math.max(1, Math.floor(segCount * (0.25 + 0.5 * pseudoHash(tick, 1, 7))))
                        : Math.max(1, Math.min(segCount, Math.ceil(barProgress * segCount)));

        for (let s = 0; s < segCount; s++) {
            const sx = innerX + s * (segW + segGap);
            if (s < filledCount) {
                ctx.fillStyle =
                    phase === "finished"
                        ? "#4ade80"
                        : phase === "alert"
                            ? "#fc4130"
                            : phase === "paused"
                                ? "#efbf04"
                                : s === filledCount - 1
                                    ? "#e9d5ff"
                                    : "#a855f7";
            } else {
                ctx.fillStyle =
                    phase === "alert"
                        ? "rgba(252, 65, 48, 0.16)"
                        : "rgba(168, 85, 247, 0.16)";
            }
            ctx.fillRect(sx, innerY, segW, barH);
        }
    }

    // Brief phosphor fade-out tail at very end of finish burst
    if (phase === "finished" && cycleProgress > 0.82) {
        const fadeAlpha = Math.min(0.75, ((cycleProgress - 0.82) / 0.18) * 0.75);
        ctx.fillStyle = `rgba(3, 5, 7, ${fadeAlpha})`;
        ctx.fillRect(0, 0, width, height);
    }
}
