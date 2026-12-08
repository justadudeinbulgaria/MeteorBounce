<script module lang="ts">
    import type {Module} from "../../integration/types";

    export type EspVisualSlotId = "esp" | "nametags" | "tracers" | "chams" | "targetEsp";

    export interface EspVisualSlotDef {
        id: EspVisualSlotId;
        label: string;
        candidates: string[];
    }

    export const ESP_VISUAL_SLOTS: EspVisualSlotDef[] = [
        {id: "esp", label: "ESP", candidates: ["ESP", "ESP - Meteor", "MobESP - Wurst"]},
        {id: "nametags", label: "Nametags", candidates: ["Nametags", "Nametags - Meteor", "NameTags - Wurst"]},
        {id: "tracers", label: "Tracers", candidates: ["Tracers", "Tracers - Meteor", "Tracers - Wurst"]},
        {id: "chams", label: "Chams", candidates: ["Chams", "Chams - Meteor"]},
        {id: "targetEsp", label: "TargetEsp", candidates: ["TargetEsp", "TargetESP", "AnubisTargetEsp"]},
    ];

    export interface ResolvedVisualSlot {
        id: EspVisualSlotId;
        label: string;
        moduleName: string | null;
        enabled: boolean;
        available: boolean;
    }

    export function resolveVisualSlot(modules: Module[], def: EspVisualSlotDef): ResolvedVisualSlot {
        const lowerCandidates = def.candidates.map(c => c.toLowerCase());
        const matched: Module[] = [];
        for (const candidateLower of lowerCandidates) {
            const found = modules.find(m =>
                m.name.toLowerCase() === candidateLower ||
                m.aliases?.some(a => a.toLowerCase() === candidateLower)
            );
            if (found && !matched.some(x => x.name === found.name)) {
                matched.push(found);
            }
        }
        const activeMatch = matched.find(m => m.enabled);
        const primary = activeMatch ?? matched[0] ?? null;
        return {
            id: def.id,
            label: def.label,
            moduleName: primary?.name ?? null,
            enabled: Boolean(activeMatch),
            available: primary !== null,
        };
    }

    export function resolveAllVisualSlots(modules: Module[]): Record<EspVisualSlotId, ResolvedVisualSlot> {
        return Object.fromEntries(
            ESP_VISUAL_SLOTS.map(def => [def.id, resolveVisualSlot(modules, def)])
        ) as Record<EspVisualSlotId, ResolvedVisualSlot>;
    }
</script>

<script lang="ts">
    import {fade, scale} from "svelte/transition";
    import {setModuleEnabled} from "../../integration/rest";
    import {layoutSize, scaleFactor} from "./clickgui_store";

    interface Props {
        modules: Module[];
        onclose: () => void;
        onModuleToggled?: (name: string, enabled: boolean) => void;
    }

    let {
        modules,
        onclose,
        onModuleToggled = () => {}
    }: Props = $props();

    let showHealth = $state(true);
    let showArmor = $state(true);
    let togglingSlot = $state<EspVisualSlotId | null>(null);
    let localFallback = $state<Partial<Record<EspVisualSlotId, boolean>>>({});

    let resolvedSlots = $derived(resolveAllVisualSlots(modules));

    function isSlotEnabled(id: EspVisualSlotId): boolean {
        const slot = resolvedSlots[id];
        return slot.available ? slot.enabled : Boolean(localFallback[id]);
    }

    let espOn = $derived(isSlotEnabled("esp"));
    let nametagsOn = $derived(isSlotEnabled("nametags"));
    let tracersOn = $derived(isSlotEnabled("tracers"));
    let chamsOn = $derived(isSlotEnabled("chams"));
    let targetEspOn = $derived(isSlotEnabled("targetEsp"));
    let activeVisualCount = $derived(
        [espOn, nametagsOn, tracersOn, chamsOn, targetEspOn].filter(Boolean).length
    );

    // Optional drag support so users can park the card anywhere in ClickGUI
    let cardElement = $state<HTMLElement | null>(null);
    let cardPos = $state<{ right: number; bottom: number }>({right: 20, bottom: 20});
    let dragging = $state(false);
    let dragOrigin = {mouseX: 0, mouseY: 0, baseRight: 20, baseBottom: 20};

    function startDrag(e: MouseEvent) {
        if (e.button !== 0) return;
        dragging = true;
        dragOrigin = {
            mouseX: e.clientX,
            mouseY: e.clientY,
            baseRight: cardPos.right,
            baseBottom: cardPos.bottom,
        };
    }

    function handleMouseMove(e: MouseEvent) {
        if (!dragging) return;
        const guiScale = Math.max(0.25, $scaleFactor / 2);
        const cardWidth = cardElement?.offsetWidth ?? 256;
        const cardHeight = cardElement?.offsetHeight ?? 400;
        const maxRight = Math.max(12, $layoutSize.width - cardWidth - 12);
        const maxBottom = Math.max(12, $layoutSize.height - cardHeight - 12);
        const nextRight = dragOrigin.baseRight - (e.clientX - dragOrigin.mouseX) / guiScale;
        const nextBottom = dragOrigin.baseBottom - (e.clientY - dragOrigin.mouseY) / guiScale;
        cardPos = {
            right: Math.min(maxRight, Math.max(12, nextRight)),
            bottom: Math.min(maxBottom, Math.max(12, nextBottom)),
        };
    }

    function stopDrag() {
        dragging = false;
    }

    async function toggleVisualSlot(id: EspVisualSlotId, inputEl: HTMLInputElement) {
        const slot = resolvedSlots[id];
        if (!slot.available || !slot.moduleName) {
            const nextFallback = !Boolean(localFallback[id]);
            localFallback = {...localFallback, [id]: nextFallback};
            inputEl.checked = nextFallback;
            return;
        }
        if (togglingSlot !== null) {
            inputEl.checked = slot.enabled;
            return;
        }
        togglingSlot = id;
        const previousState = slot.enabled;
        const nextState = !previousState;
        try {
            const actual = await setModuleEnabled(slot.moduleName, nextState);
            onModuleToggled(slot.moduleName, actual);
            inputEl.checked = actual;
        } catch {
            // Backend rejected or offline: revert checkbox to actual module state
            inputEl.checked = previousState;
        } finally {
            togglingSlot = null;
        }
    }
</script>

<svelte:window onmousemove={handleMouseMove} onmouseup={stopDrag}/>

<aside
        class="esp-preview-card"
        class:dragging={dragging}
        aria-label="Live ESP Preview"
        bind:this={cardElement}
        style="right: {cardPos.right}px; bottom: {cardPos.bottom}px;"
        in:scale={{duration: 160, start: 0.94}}
        out:fade={{duration: 120}}
>
    <!-- svelte-ignore a11y_no_static_element_interactions -->
    <div class="card-header" onmousedown={startDrag}>
        <div class="title-cluster">
            <span class="live-dot" class:live={activeVisualCount > 0} aria-hidden="true"></span>
            <span class="card-title">ESP Preview</span>
            <span class="active-count">{activeVisualCount}/5</span>
        </div>
        <button
                type="button"
                class="close-btn"
                aria-label="Close ESP preview"
                onmousedown={(e) => e.stopPropagation()}
                onclick={onclose}
        >×</button>
    </div>

    <div class="stage-frame">
        <svg
                class="esp-stage"
                viewBox="0 0 220 196"
                role="img"
                aria-label="Interactive Minecraft player ESP preview"
        >
            <defs>
                <pattern id="esp-obsidian-grid" width="16" height="16" patternUnits="userSpaceOnUse">
                    <path d="M 16 0 L 0 0 0 16" fill="none" stroke="rgba(134, 65, 217, 0.14)" stroke-width="0.75"/>
                </pattern>
                <radialGradient id="esp-cosmic-aura" cx="50%" cy="50%" r="50%">
                    <stop offset="0%" stop-color="#8641d9" stop-opacity={chamsOn || targetEspOn ? "0.34" : "0.14"}/>
                    <stop offset="100%" stop-color="#090513" stop-opacity="0"/>
                </radialGradient>
                <linearGradient id="esp-chams-fill" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stop-color="#c084fc" stop-opacity="0.88"/>
                    <stop offset="52%" stop-color="#8641d9" stop-opacity="0.78"/>
                    <stop offset="100%" stop-color="#4c1d95" stop-opacity="0.85"/>
                </linearGradient>
                <linearGradient id="esp-hp-grad" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stop-color="#4dac68"/>
                    <stop offset="65%" stop-color="#a3e635"/>
                    <stop offset="100%" stop-color="#efbf04"/>
                </linearGradient>
                <linearGradient id="esp-armor-grad" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stop-color="#e9d5ff"/>
                    <stop offset="100%" stop-color="#8641d9"/>
                </linearGradient>
                <filter id="esp-violet-glow" x="-25%" y="-25%" width="150%" height="150%">
                    <feGaussianBlur stdDeviation="3.2" result="blur"/>
                    <feMerge>
                        <feMergeNode in="blur"/>
                        <feMergeNode in="SourceGraphic"/>
                    </feMerge>
                </filter>
            </defs>

            <!-- Obsidian grid canvas -->
            <rect x="0" y="0" width="220" height="196" fill="#07040f"/>
            <rect x="0" y="0" width="220" height="196" fill="url(#esp-obsidian-grid)"/>
            <ellipse cx="110" cy="108" rx="68" ry="66" fill="url(#esp-cosmic-aura)"/>
            <ellipse cx="110" cy="176" rx="34" ry="6" fill="rgba(134, 65, 217, 0.2)"/>

            <!-- TargetEsp orbital ring (behind & around feet/torso) -->
            {#if targetEspOn}
                <g class="target-esp-layer" filter="url(#esp-violet-glow)">
                    <ellipse
                            cx="110"
                            cy="173"
                            rx="40"
                            ry="9.5"
                            fill="none"
                            stroke="#c084fc"
                            stroke-width="1.6"
                            stroke-dasharray="8 4"
                    />
                    <ellipse
                            cx="110"
                            cy="104"
                            rx="44"
                            ry="11"
                            fill="none"
                            stroke="#8641d9"
                            stroke-width="1.4"
                            stroke-opacity="0.9"
                    />
                    <polygon points="110,88 114,93 110,98 106,93" fill="#e879f9" opacity="0.9"/>
                </g>
            {/if}

            <!-- Floating Nametag pill -->
            {#if nametagsOn}
                <g class="nametag-layer">
                    <rect
                            x="54"
                            y="10"
                            width="112"
                            height="18"
                            rx="5"
                            fill="rgba(11, 6, 22, 0.92)"
                            stroke="#8641d9"
                            stroke-width="1"
                    />
                    <text
                            x="62"
                            y="22.5"
                            fill="#f8f4ff"
                            font-size="9.5"
                            font-weight="700"
                            font-family="Inter, sans-serif"
                    >Target</text>
                    <text
                            x="110"
                            y="22.5"
                            fill="#4dac68"
                            font-size="9"
                            font-weight="700"
                            font-family="monospace"
                    >17.0♥</text>
                    <text
                            x="144"
                            y="22.5"
                            fill="#cfc4e4"
                            font-size="8.5"
                            font-family="monospace"
                    >12m</text>
                </g>
            {/if}

            <!-- Minecraft blocky player silhouette -->
            <g
                    class="character-silhouette"
                    class:chams-active={chamsOn}
                    filter={chamsOn ? "url(#esp-violet-glow)" : undefined}
            >
                <!-- Head -->
                <rect
                        x="94"
                        y="39"
                        width="32"
                        height="32"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#1f1633"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.4" : "1.2"}
                />
                <!-- Subtle blocky eyes -->
                <rect x="101" y="52" width="5" height="4" rx="0.8" fill={chamsOn ? "#ffffff" : "#8f7ab8"}/>
                <rect x="114" y="52" width="5" height="4" rx="0.8" fill={chamsOn ? "#ffffff" : "#8f7ab8"}/>
                <!-- Torso -->
                <rect
                        x="92"
                        y="73"
                        width="36"
                        height="48"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#19122a"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.4" : "1.2"}
                />
                <!-- Left Arm -->
                <rect
                        x="77"
                        y="73"
                        width="13"
                        height="46"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#1b132e"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.3" : "1.1"}
                />
                <!-- Right Arm -->
                <rect
                        x="130"
                        y="73"
                        width="13"
                        height="46"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#1b132e"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.3" : "1.1"}
                />
                <!-- Left Leg -->
                <rect
                        x="93"
                        y="123"
                        width="16"
                        height="49"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#150f24"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.3" : "1.1"}
                />
                <!-- Right Leg -->
                <rect
                        x="111"
                        y="123"
                        width="16"
                        height="49"
                        rx="2"
                        fill={chamsOn ? "url(#esp-chams-fill)" : "#150f24"}
                        stroke={chamsOn ? "#e9d5ff" : "#5a4685"}
                        stroke-width={chamsOn ? "1.3" : "1.1"}
                />
            </g>

            <!-- 2D Corner-Bracket ESP Box -->
            {#if espOn}
                <g class="esp-box-layer">
                    <rect
                            x="70"
                            y="34"
                            width="80"
                            height="143"
                            fill="rgba(134, 65, 217, 0.08)"
                            stroke="rgba(134, 65, 217, 0.25)"
                            stroke-width="0.8"
                    />
                    <!-- Dark casing behind brackets for crisp contrast -->
                    <path
                            d="M 70 51 V 34 H 87 M 133 34 H 150 V 51 M 70 160 V 177 H 87 M 133 177 H 150 V 160"
                            fill="none"
                            stroke="#05020a"
                            stroke-width="3.6"
                            stroke-linecap="square"
                    />
                    <!-- Glowing obsidian-violet corner brackets -->
                    <path
                            d="M 70 51 V 34 H 87 M 133 34 H 150 V 51 M 70 160 V 177 H 87 M 133 177 H 150 V 160"
                            fill="none"
                            stroke="#c084fc"
                            stroke-width="1.8"
                            stroke-linecap="square"
                    />
                </g>
            {/if}

            <!-- Health side bar (left) -->
            {#if showHealth}
                <g class="health-bar-layer" opacity={espOn || nametagsOn || chamsOn || targetEspOn ? 1 : 0.72}>
                    <rect x="60" y="34" width="5" height="143" rx="2" fill="rgba(5, 2, 10, 0.88)" stroke="rgba(255,255,255,0.14)" stroke-width="0.7"/>
                    <rect x="61" y="55" width="3" height="121" rx="1.2" fill="url(#esp-hp-grad)"/>
                    <text x="55" y="61" text-anchor="end" fill="#a7f3d0" font-size="8" font-weight="700" font-family="monospace">17</text>
                </g>
            {/if}

            <!-- Armor side bar (right) -->
            {#if showArmor}
                <g class="armor-bar-layer" opacity={espOn || nametagsOn || chamsOn || targetEspOn ? 1 : 0.72}>
                    <rect x="155" y="34" width="5" height="143" rx="2" fill="rgba(5, 2, 10, 0.88)" stroke="rgba(255,255,255,0.14)" stroke-width="0.7"/>
                    <rect x="156" y="70" width="3" height="106" rx="1.2" fill="url(#esp-armor-grad)"/>
                    <text x="165" y="76" text-anchor="start" fill="#e9d5ff" font-size="8" font-weight="700" font-family="monospace">15</text>
                </g>
            {/if}

            <!-- Bottom-center Tracer line -->
            {#if tracersOn}
                <g class="tracer-layer" filter="url(#esp-violet-glow)">
                    <line
                            x1="110"
                            y1="194"
                            x2="110"
                            y2="146"
                            stroke="#8641d9"
                            stroke-width="2.4"
                            stroke-opacity="0.5"
                    />
                    <line
                            x1="110"
                            y1="194"
                            x2="110"
                            y2="146"
                            stroke="#e9d5ff"
                            stroke-width="1.2"
                            stroke-dasharray="4 2"
                    />
                    <circle cx="110" cy="146" r="2.8" fill="#c084fc"/>
                    <circle cx="110" cy="193" r="2.2" fill="#8641d9"/>
                </g>
            {/if}
        </svg>
    </div>

    <div class="toggles-panel">
        <div class="toggle-grid" role="group" aria-label="Live visual module toggles">
            {#each ESP_VISUAL_SLOTS as def (def.id)}
                {@const enabled = isSlotEnabled(def.id)}
                {@const slot = resolvedSlots[def.id]}
                <label class="toggle-chip" class:on={enabled} title={slot.moduleName ? `Toggle ${slot.moduleName} live` : `Preview ${def.label}`}>
                    <input
                            type="checkbox"
                            checked={enabled}
                            disabled={togglingSlot === def.id}
                            onchange={(e) => void toggleVisualSlot(def.id, e.currentTarget)}
                    />
                    <span class="check-box" aria-hidden="true"></span>
                    <span class="chip-text">{def.label}</span>
                </label>
            {/each}
        </div>

        <div class="indicator-row" role="group" aria-label="Preview bar indicators">
            <label class="indicator-chip" class:on={showHealth}>
                <input type="checkbox" bind:checked={showHealth}/>
                <span class="ind-dot hp" aria-hidden="true"></span>
                <span>Health Bar</span>
            </label>
            <label class="indicator-chip" class:on={showArmor}>
                <input type="checkbox" bind:checked={showArmor}/>
                <span class="ind-dot armor" aria-hidden="true"></span>
                <span>Armor Bar</span>
            </label>
        </div>
    </div>
</aside>

<style lang="scss">
  .esp-preview-card {
    position: fixed;
    right: 20px;
    bottom: 20px;
    width: 256px;
    z-index: 999997;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    border-radius: var(--glass-radius-lg, 12px);
    background: linear-gradient(155deg, rgba(20, 11, 38, 0.95), rgba(9, 5, 19, 0.97));
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 16px 38px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    color: var(--clickgui-text-color, #f8f4ff);
    user-select: none;

    &.dragging {
      border-color: var(--accent-color, #8641d9);
      cursor: grabbing;
    }
  }

  .card-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    height: 30px;
    padding: 0 10px;
    box-sizing: border-box;
    background: linear-gradient(180deg, rgba(134, 65, 217, 0.2), rgba(11, 6, 22, 0.16));
    border-bottom: 1px solid var(--accent-color, #8641d9);
    cursor: grab;
  }

  .title-cluster {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .live-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: rgba(207, 196, 228, 0.35);

    &.live {
      background: #4dac68;
      box-shadow: 0 0 7px #4dac68;
    }
  }

  .card-title {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: var(--tracking-label, 0.05em);
    color: #f8f4ff;
  }

  .active-count {
    font-family: var(--font-mono, monospace);
    font-variant-numeric: tabular-nums;
    font-size: 10px;
    padding: 1px 5px;
    border-radius: 999px;
    color: #e9d5ff;
    background: rgba(134, 65, 217, 0.24);
    border: 1px solid rgba(134, 65, 217, 0.45);
  }

  .close-btn {
    width: 22px;
    height: 22px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    border-radius: 6px;
    border: none;
    background: transparent;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    font-size: 16px;
    line-height: 1;
    cursor: pointer;

    &:hover {
      color: #ffffff;
      background: rgba(255, 255, 255, 0.08);
    }
  }

  .stage-frame {
    padding: 8px 10px 6px;
  }

  .esp-stage {
    display: block;
    width: 100%;
    height: auto;
    border-radius: var(--glass-radius-sm, 8px);
    border: 1px solid color-mix(in srgb, var(--accent-color, #8641d9) 28%, rgba(255, 255, 255, 0.08));
    overflow: hidden;
  }

  .toggles-panel {
    display: flex;
    flex-direction: column;
    gap: 7px;
    padding: 4px 10px 10px;
  }

  .toggle-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 5px;
  }

  .toggle-chip {
    position: relative;
    display: flex;
    align-items: center;
    gap: 6px;
    padding: 5px 7px;
    border-radius: 7px;
    font-size: 11px;
    font-weight: 500;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
    cursor: pointer;
    transition: border-color 0.16s ease, background-color 0.16s ease, color 0.16s ease;

    &:has(input:focus-visible) {
      outline: 2px solid var(--accent-color, #8641d9);
      outline-offset: 1px;
    }

    input {
      position: absolute;
      opacity: 0;
      width: 0;
      height: 0;
      pointer-events: none;
    }

    &:hover {
      color: #f8f4ff;
      border-color: var(--glass-border-hover-color);
    }

    &.on {
      color: #f8f4ff;
      background: rgba(134, 65, 217, 0.22);
      border-color: rgba(134, 65, 217, 0.65);

      .check-box {
        background: #8641d9;
        border-color: #d8b4fe;
        box-shadow: 0 0 6px rgba(134, 65, 217, 0.65);

        &::after {
          opacity: 1;
        }
      }
    }
  }

  .check-box {
    position: relative;
    width: 12px;
    height: 12px;
    border-radius: 3px;
    flex-shrink: 0;
    background: rgba(10, 5, 22, 0.8);
    border: 1px solid rgba(207, 196, 228, 0.35);
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &::after {
      content: "";
      position: absolute;
      left: 3.5px;
      top: 1px;
      width: 3px;
      height: 6px;
      border: solid #ffffff;
      border-width: 0 1.6px 1.6px 0;
      transform: rotate(45deg);
      opacity: 0;
    }
  }

  .chip-text {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .indicator-row {
    display: flex;
    gap: 5px;
    padding-top: 4px;
    border-top: 1px solid rgba(255, 255, 255, 0.07);
  }

  .indicator-chip {
    position: relative;
    flex: 1;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 5px;
    padding: 4px 6px;
    border-radius: 6px;
    font-size: 10.5px;
    font-weight: 600;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.07);
    cursor: pointer;

    &:has(input:focus-visible) {
      outline: 2px solid var(--accent-color, #8641d9);
      outline-offset: 1px;
    }

    input {
      position: absolute;
      opacity: 0;
      width: 0;
      height: 0;
      pointer-events: none;
    }

    &.on {
      color: #f8f4ff;
      background: rgba(134, 65, 217, 0.14);
      border-color: var(--glass-border-color);
    }
  }

  .ind-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;

    &.hp {
      background: #4dac68;
    }

    &.armor {
      background: #b77dff;
    }
  }
</style>
