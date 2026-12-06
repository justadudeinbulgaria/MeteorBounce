<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {
        formatAntiCheatChipLabel,
        getAntiCheatChipState,
        getAntiCheatStatus,
        updateAntiCheatConfig,
        type AntiCheatStatusPayload
    } from "../../integration/anticheat";
    import {listen} from "../../integration/ws";
    import {antiCheatPanelOpen, shortcutsOpen} from "./clickgui_store";

    let status = $state<AntiCheatStatusPayload | null>(null);
    let toggling = $state(false);
    let destroyed = false;

    let chipState = $derived(getAntiCheatChipState(status));
    let label = $derived(formatAntiCheatChipLabel(status));

    async function refresh() {
        const next = await getAntiCheatStatus();
        if (!destroyed && next) {
            status = next;
        }
    }

    onMount(() => {
        destroyed = false;
        void refresh();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
    });

    listen("antiCheatStatus", (e) => {
        if (!destroyed) {
            status = e.status;
        }
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refresh();
        }
    });

    function togglePanel() {
        const nextOpen = !$antiCheatPanelOpen;
        if (nextOpen) {
            $shortcutsOpen = false;
        }
        $antiCheatPanelOpen = nextOpen;
    }

    async function quickToggleAdapt(e: MouseEvent) {
        e.preventDefault();
        if (toggling || destroyed) return;
        toggling = true;
        try {
            const nextAdapt = !(status?.adaptEnabled ?? false);
            const updated = await updateAntiCheatConfig({adaptEnabled: nextAdapt});
            if (!destroyed && updated) {
                status = updated;
            }
        } finally {
            if (!destroyed) {
                toggling = false;
            }
        }
    }
</script>

<button
        type="button"
        class="chip {chipState}"
        class:open={$antiCheatPanelOpen}
        aria-haspopup="dialog"
        aria-expanded={$antiCheatPanelOpen}
        title="Click: Anti-Cheat controls · Right-click: toggle Active Adapt"
        onclick={togglePanel}
        oncontextmenu={quickToggleAdapt}
>
    <span class="dot"></span>
    <span class="label">{label}</span>
</button>

<style lang="scss">
  .chip {
    display: flex;
    align-items: center;
    flex-shrink: 0;
    gap: 7px;
    height: 32px;
    box-sizing: border-box;
    max-width: 196px;
    padding: 0 13px;
    font-family: inherit;
    font-size: 12px;
    font-weight: 500;
    color: var(--clickgui-text-color, #fff);
    cursor: pointer;
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 88%, transparent);
    backdrop-filter: blur(16px) saturate(170%);
    -webkit-backdrop-filter: blur(16px) saturate(170%);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 6px 20px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    border-radius: 20px;
    transition: border-color 0.2s var(--ease-fluid, ease),
                background-color 0.2s var(--ease-fluid, ease);

    &:hover {
      border-color: var(--glass-border-hover-color);
    }

    &.open {
      border-color: var(--accent-color);
      background-color: color-mix(in srgb, var(--accent-color) 20%, var(--clickgui-search-background-color));
    }

    &.active {
      border-color: rgba(16, 185, 129, 0.45);

      &:hover {
        border-color: rgba(16, 185, 129, 0.72);
      }
    }

    &.warn {
      border-color: rgba(245, 158, 11, 0.48);

      &:hover {
        border-color: rgba(245, 158, 11, 0.75);
      }
    }

    &.alert {
      border-color: rgba(239, 68, 68, 0.58);

      &:hover {
        border-color: rgba(239, 68, 68, 0.85);
      }
    }
  }

  .label {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
    font-variant-numeric: tabular-nums;
  }

  .dot {
    flex-shrink: 0;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background-color: rgba(196, 181, 253, 0.5);
  }

  .active .dot {
    background-color: #10b981;
    box-shadow: 0 0 8px #10b981;
  }

  .warn .dot {
    background-color: #f59e0b;
    box-shadow: 0 0 7px rgba(245, 158, 11, 0.55);
  }

  .alert .dot {
    background-color: #ef4444;
    box-shadow: 0 0 9px rgba(239, 68, 68, 0.75);
    animation: ac-alert-pulse 1.4s ease-in-out infinite;
  }

  @keyframes ac-alert-pulse {
    0%, 100% {
      opacity: 1;
      transform: scale(1);
    }
    50% {
      opacity: 0.55;
      transform: scale(0.84);
    }
  }
</style>
