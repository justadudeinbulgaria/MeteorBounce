<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {
        formatAutoConfigChipLabel,
        getAutoConfigState,
        type AutoConfigState,
    } from "../../integration/autoconfig";
    import {listen} from "../../integration/ws";
    import {
        antiCheatPanelOpen,
        autoConfigPanelOpen,
        configsPanelOpen,
        shortcutsOpen,
    } from "./clickgui_store";

    let configState = $state<AutoConfigState | null>(null);
    let destroyed = false;

    let label = $derived(formatAutoConfigChipLabel(configState));
    let hasConflicts = $derived(
        (configState?.conflicts.length ?? 0) +
            (configState?.keybindConflicts.filter((k) => k.togglesTwice).length ?? 0) > 0
    );

    async function refresh() {
        const next = await getAutoConfigState();
        if (!destroyed && next) {
            configState = next;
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

    listen("socketReady", () => {
        if (!destroyed) void refresh();
    });

    listen("moduleToggle", () => {
        if (!destroyed) void refresh();
    });

    function togglePanel() {
        const next = !$autoConfigPanelOpen;
        if (next) {
            $shortcutsOpen = false;
            $antiCheatPanelOpen = false;
            $configsPanelOpen = false;
        }
        $autoConfigPanelOpen = next;
    }
</script>

<button
        type="button"
        class="chip"
        class:warn={hasConflicts}
        class:open={$autoConfigPanelOpen}
        aria-haspopup="dialog"
        aria-expanded={$autoConfigPanelOpen}
        title="Quick Setup: one-click recommended configs, Undo, and conflict fixer"
        onclick={togglePanel}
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
    max-width: 176px;
    padding: 0 12px;
    border-radius: 999px;
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 600;
    color: var(--clickgui-text-color);
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 88%, transparent);
    border: 1px solid color-mix(in srgb, var(--accent-color) 42%, transparent);
    box-shadow: 0 4px 16px var(--clickgui-search-shadow-color);
    cursor: pointer;
    transition: border-color 0.15s ease, background-color 0.15s ease;

    &:hover,
    &.open {
      border-color: color-mix(in srgb, var(--accent-color) 80%, transparent);
      background-color: color-mix(in srgb, var(--accent-color) 16%, var(--clickgui-search-background-color));
    }

    &.warn {
      border-color: color-mix(in srgb, var(--warning-color) 70%, transparent);

      .dot {
        background-color: var(--warning-color);
      }
    }
  }

  .dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    flex-shrink: 0;
    background-color: var(--accent-color);
  }

  .label {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
</style>
