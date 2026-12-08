<script module lang="ts">
    import type {BindAction} from "../../../integration/types";

    export type BindActionBadge = "HOLD" | "TOGGLE" | "SMART";

    export function formatBindAction(action: BindAction | string | undefined): BindActionBadge {
        const normalized = (action ?? "Toggle").toLowerCase();
        if (normalized === "hold") return "HOLD";
        if (normalized === "smart") return "SMART";
        return "TOGGLE";
    }
</script>

<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {flip} from "svelte/animate";
    import {fly} from "svelte/transition";
    import {getModules} from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import type {Module} from "../../../integration/types";
    import type {ModuleToggleEvent} from "../../../integration/events";
    import {UNKNOWN_KEY} from "../../../util/utils";
    import BindDisplay from "../../clickgui/setting/bind/BindDisplay.svelte";

    let modules: Module[] = $state([]);
    let updateScheduled = false;
    let inFlight = false;
    let rerunPending = false;
    let rafId: number | null = null;
    let destroyed = false;

    let enabledCount = $derived(modules.filter(m => m.enabled).length);

    async function fetchBoundModules() {
        if (destroyed) return;
        if (inFlight) {
            rerunPending = true;
            return;
        }
        inFlight = true;
        try {
            const loaded = (await getModules()).filter(m => m.keyBind.boundKey !== UNKNOWN_KEY);
            if (!destroyed) {
                modules = loaded;
            }
        } catch (_: any) {
        } finally {
            inFlight = false;
            if (rerunPending && !destroyed) {
                rerunPending = false;
                scheduleFetch();
            }
        }
    }

    function scheduleFetch() {
        if (destroyed) return;
        if (inFlight) {
            rerunPending = true;
            return;
        }
        if (updateScheduled) return;
        updateScheduled = true;
        rafId = requestAnimationFrame(() => {
            rafId = null;
            updateScheduled = false;
            void fetchBoundModules();
        });
    }

    listen("moduleToggle", (e: ModuleToggleEvent) => {
        if (destroyed) return;
        let changed = false;
        for (const m of modules) {
            if (m.name === e.moduleName) {
                m.enabled = e.enabled;
                changed = true;
                break;
            }
        }
        if (changed) {
            modules = [...modules];
        }
    });

    listen("valueChanged", (e) => {
        if (e.value?.name === "Bind") {
            scheduleFetch();
        }
    });

    listen("keybindChange", () => {
        scheduleFetch();
    });

    onMount(async () => {
        destroyed = false;
        await fetchBoundModules();
    });

    onDestroy(() => {
        destroyed = true;
        if (rafId !== null) {
            cancelAnimationFrame(rafId);
            rafId = null;
        }
    });
</script>

<div class="keybinds">
    <div class="header">
        <div class="header-left">
            <img class="icon" src="img/hud/keybinds/icon-keybinds.svg" alt="keybinds">
            <span class="title">KeyBinds</span>
        </div>
        <span class="bind-count">{enabledCount}/{modules.length}</span>
    </div>
    <div class="entries">
        {#each modules as m (m.name)}
            {@const actionBadge = formatBindAction(m.keyBind.action)}
            <div
                    class="row"
                    class:enabled={m.enabled}
                    animate:flip={{ duration: 160 }}
                    transition:fly={{ x: 10, duration: 150 }}
            >
                <span class="status-dot" aria-hidden="true"></span>
                <span class="module-name">{$spaceSeperatedNames ? convertToSpacedString(m.name) : m.name}</span>
                <span class="bind-meta">
                    <span
                            class="action-badge"
                            class:hold={actionBadge === "HOLD"}
                            class:toggle={actionBadge === "TOGGLE"}
                            class:smart={actionBadge === "SMART"}
                    >{actionBadge}</span>
                    <span class="key-bind" class:muted={!m.enabled}>
                        <span class="key-bracket" aria-hidden="true">[</span><BindDisplay boundKey={m.keyBind.boundKey} modifiers={m.keyBind.modifiers}/><span class="key-bracket" aria-hidden="true">]</span>
                    </span>
                </span>
            </div>
        {:else}
            <div class="no-binds">No key bindings</div>
        {/each}
    </div>
</div>

<style lang="scss">
  .keybinds {
    width: max-content;
    border-radius: var(--glass-radius-md, 10px);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 22px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    overflow: hidden;
    font-size: 13px;
    min-width: 184px;
    max-width: 240px;
  }

  .header {
    height: 26px;
    box-sizing: border-box;
    background: var(--hud-glass-header-background);
    border-bottom: 1px solid #8641d9;
    padding: 0 9px;
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;

    .header-left {
      display: flex;
      align-items: center;
      gap: 6px;
      min-width: 0;
    }

    .title {
      color: var(--keybinds-text-color);
      font-size: 10.5px;
      font-weight: 700;
      text-transform: uppercase;
      letter-spacing: var(--tracking-label, 0.06em);
    }

    .icon {
      width: 13px;
      height: 13px;
      object-fit: contain;
      opacity: 0.92;
      flex-shrink: 0;
    }

    .bind-count {
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
      font-size: 10px;
      font-weight: 600;
      color: #e9d5ff;
      opacity: 0.88;
      flex-shrink: 0;
    }
  }

  .entries {
    background: var(--hud-glass-background);
    padding: 6px 9px;
    color: var(--keybinds-text-color);

    .no-binds {
      font-style: italic;
      font-size: 11.5px;
      color: var(--keybinds-text-muted-color);
      padding: 2px 0;
    }
  }

  .row {
    display: flex;
    align-items: center;
    margin-bottom: 5px;
    gap: 6px;
    min-width: 0;
    transition: opacity 0.16s ease;

    &:last-child {
      margin-bottom: 0;
    }

    .status-dot {
      width: 5px;
      height: 5px;
      border-radius: 50%;
      flex-shrink: 0;
      background-color: rgba(255, 255, 255, 0.24);
      transition: background-color 0.2s ease, box-shadow 0.2s ease;
    }

    &.enabled {
      .status-dot {
        background-color: var(--keybinds-enabled-color);
        box-shadow: 0 0 6px var(--keybinds-enabled-color);
      }

      .module-name {
        color: var(--keybinds-enabled-color);
        font-weight: 600;
      }
    }

    .module-name {
      color: var(--keybinds-text-color);
      font-size: 12.5px;
      font-weight: 500;
      flex: 1;
      min-width: 0;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .bind-meta {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      flex-shrink: 0;
    }

    .action-badge {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      font-family: var(--font-mono);
      font-size: 8.5px;
      font-weight: 700;
      letter-spacing: 0.05em;
      line-height: 1;
      padding: 2.5px 4.5px;
      border-radius: 4px;
      flex-shrink: 0;

      &.toggle {
        color: #f3e8ff;
        background-color: color-mix(in srgb, var(--keybinds-accent-color) 28%, rgba(11, 6, 20, 0.55));
        border: 1px solid color-mix(in srgb, var(--keybinds-accent-color) 58%, transparent);
      }

      &.hold {
        color: #fef3c7;
        background-color: rgba(245, 158, 11, 0.24);
        border: 1px solid rgba(245, 158, 11, 0.55);
      }

      &.smart {
        color: #cffafe;
        background-color: rgba(34, 211, 238, 0.2);
        border: 1px solid rgba(34, 211, 238, 0.5);
      }
    }

    .key-bind {
      display: inline-flex;
      align-items: center;
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
      font-size: 10px;
      line-height: 1.1;
      padding: 2px 5px;
      border-radius: 4px;
      text-transform: uppercase;
      background-color: color-mix(in srgb, var(--keybinds-accent-color) 22%, rgba(11, 6, 20, 0.65));
      border: 1px solid var(--glass-border-color);
      box-shadow:
        inset 0 -1px 0 rgba(0, 0, 0, 0.45),
        inset 0 1px 0 var(--glass-highlight-color);
      color: color-mix(in srgb, var(--keybinds-accent-color) 55%, white);
      font-weight: 600;
      flex-shrink: 0;
      min-width: max-content;

      &.muted {
        background-color: rgba(16, 10, 28, 0.55);
        color: color-mix(in srgb, var(--keybinds-text-color) 84%, transparent);
        font-weight: 500;
      }
    }

    .key-bracket {
      opacity: 0.68;
      font-weight: 500;
    }
  }
</style>
