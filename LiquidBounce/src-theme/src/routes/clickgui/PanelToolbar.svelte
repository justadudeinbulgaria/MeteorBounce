<script lang="ts">
    import {
        antiCheatPanelOpen,
        arrangeRequest,
        enabledOnly,
        engineFilter,
        type EngineFilter,
        setEnabledOnly,
        shortcutsOpen
    } from "./clickgui_store";
    import {setItem} from "../../integration/persistent_storage";
    import BaritoneChip from "./BaritoneChip.svelte";
    import AntiCheatChip from "./AntiCheatChip.svelte";

    interface Props {
        counts: Record<EngineFilter, number>;
    }

    let {counts}: Props = $props();

    const options: { id: EngineFilter, label: string }[] = [
        {id: "all", label: "All"},
        {id: "lb", label: "LiquidBounce"},
        {id: "meteor", label: "Meteor"},
        {id: "wurst", label: "Wurst"},
        {id: "cev", label: "CEV"},
        {id: "thunder", label: "Thunder"},
        {id: "anubis", label: "Anubis"},
    ];

    async function select(id: EngineFilter) {
        $engineFilter = id;
        await setItem("clickgui.engineFilter", id);
    }
</script>

<div class="toolbar">
    <div class="segments" role="tablist" aria-label="Filter by engine">
        {#each options as option (option.id)}
            <button
                    class="segment {option.id}"
                    class:active={$engineFilter === option.id}
                    role="tab"
                    aria-selected={$engineFilter === option.id}
                    onclick={() => select(option.id)}
            >
                <span class="dot"></span>
                {option.label}
                <span class="count">{counts[option.id]}</span>
            </button>
        {/each}
    </div>

    <button
            class="arrange"
            class:active={$enabledOnly}
            aria-pressed={$enabledOnly}
            title="Show only modules that are on"
            onclick={() => setEnabledOnly(!$enabledOnly)}
    >
        Enabled only
    </button>

    <button
            class="arrange"
            title="Tile all panels into a tidy grid"
            onclick={() => $arrangeRequest++}
    >
        Arrange
    </button>

    <button
            class="arrange help"
            aria-label="Keyboard shortcuts"
            title="Keyboard shortcuts"
            onclick={() => {
                const next = !$shortcutsOpen;
                if (next) $antiCheatPanelOpen = false;
                $shortcutsOpen = next;
            }}
    >?</button>

    <BaritoneChip/>
    <AntiCheatChip/>
</div>

<style lang="scss">
  .toolbar {
    position: fixed;
    left: 16px;
    right: 16px;
    top: 124px;
    transform: none;
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    align-items: center;
    gap: 8px;
    z-index: 999998;
    pointer-events: none;

    > :global(*) {
      pointer-events: auto;
    }
  }

  .segments,
  .arrange {
    flex-shrink: 0;
    height: 32px;
    box-sizing: border-box;
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 88%, transparent);
    backdrop-filter: blur(16px) saturate(170%);
    -webkit-backdrop-filter: blur(16px) saturate(170%);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 6px 20px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    border-radius: 20px;
  }

  .segments {
    display: flex;
    padding: 3px;
    gap: 2px;
  }

  button {
    font-family: inherit;
    cursor: pointer;
  }

  .segment {
    --engine-color: var(--accent-color);
    display: flex;
    align-items: center;
    gap: 6px;
    background: transparent;
    border: none;
    border-radius: 16px;
    padding: 5px 12px;
    font-size: 11.5px;
    font-weight: 500;
    color: var(--clickgui-text-dimmed-color);
    transition: background-color 0.2s cubic-bezier(0.16, 1, 0.3, 1),
                color 0.2s cubic-bezier(0.16, 1, 0.3, 1);

    &.meteor {
      --engine-color: var(--engine-meteor-color);
    }

    &.wurst {
      --engine-color: var(--engine-wurst-color);
    }

    &.cev {
      --engine-color: var(--engine-cev-color);
    }

    &.thunder {
      --engine-color: var(--engine-thunder-color);
    }

    &.anubis {
      --engine-color: var(--engine-anubis-color);
    }

    &.all .dot {
      display: none;
    }

    .dot {
      width: 6px;
      height: 6px;
      border-radius: 50%;
      background-color: var(--engine-color);
    }

    .count {
      font-size: 10px;
      font-variant-numeric: tabular-nums;
      color: color-mix(in srgb, var(--clickgui-text-color) 40%, transparent);
    }

    &:hover {
      color: var(--clickgui-text-color);
      background-color: rgba(255, 255, 255, 0.05);
    }

    &.active {
      color: var(--clickgui-text-color);
      background-color: color-mix(in srgb, var(--engine-color) 22%, transparent);

      .count {
        color: color-mix(in srgb, var(--clickgui-text-color) 70%, transparent);
      }
    }
  }

  .arrange {
    display: flex;
    align-items: center;
    white-space: nowrap;
    padding: 0 14px;
    font-size: 11.5px;
    font-weight: 500;
    color: var(--clickgui-text-dimmed-color);
    transition: color 0.2s cubic-bezier(0.16, 1, 0.3, 1),
                border-color 0.2s cubic-bezier(0.16, 1, 0.3, 1);

    &:hover {
      color: var(--clickgui-text-color);
      border-color: var(--accent-color);
    }

    &.active {
      color: var(--clickgui-text-color);
      border-color: var(--accent-color);
      background-color: color-mix(in srgb, var(--accent-color) 25%, var(--clickgui-search-background-color));
    }
  }
</style>
