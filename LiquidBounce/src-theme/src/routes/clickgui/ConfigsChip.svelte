<script lang="ts">
    interface Props {
        activeProfileName?: string | null;
        open?: boolean;
        savedFlash?: boolean;
        ontoggle?: () => void;
    }

    let {
        activeProfileName = null,
        open = false,
        savedFlash = false,
        ontoggle = () => {}
    }: Props = $props();

    let label = $derived(activeProfileName ? activeProfileName : "Configs");
    let tooltip = $derived(
        activeProfileName
            ? `Active config: ${activeProfileName} · Click to manage · Ctrl+S to quicksave`
            : "Configs & local presets · Click to manage · Ctrl+S to quicksave"
    );
</script>

<button
        type="button"
        class="chip"
        class:open={open}
        class:has-active={Boolean(activeProfileName)}
        class:saved-flash={savedFlash}
        aria-haspopup="dialog"
        aria-expanded={open}
        title={tooltip}
        onclick={ontoggle}
>
    <span class="dot" aria-hidden="true"></span>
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
    max-width: 142px;
    padding: 0 11px;
    font-family: inherit;
    font-size: 12px;
    font-weight: 500;
    color: var(--clickgui-text-color, #f8f4ff);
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
                background-color 0.2s var(--ease-fluid, ease),
                box-shadow 0.2s var(--ease-fluid, ease);

    &:hover {
      border-color: var(--glass-border-hover-color);
    }

    &.open {
      border-color: var(--accent-color, #8641d9);
      background-color: color-mix(in srgb, var(--accent-color, #8641d9) 22%, var(--clickgui-search-background-color));
    }

    &.has-active {
      border-color: color-mix(in srgb, var(--accent-color, #8641d9) 52%, rgba(255, 255, 255, 0.14));

      &:hover {
        border-color: var(--accent-color, #8641d9);
      }
    }

    &.saved-flash {
      border-color: rgba(77, 172, 104, 0.8);
      box-shadow:
        0 0 14px rgba(77, 172, 104, 0.32),
        0 6px 20px var(--glass-shadow-color),
        inset 0 1px 0 var(--glass-highlight-color);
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
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background-color: rgba(207, 196, 228, 0.45);
    transition: background-color 0.2s ease, box-shadow 0.2s ease;
  }

  .has-active .dot {
    background-color: var(--accent-color, #8641d9);
    box-shadow: 0 0 8px var(--accent-color, #8641d9);
  }

  .saved-flash .dot {
    background-color: var(--success-color, #4dac68);
    box-shadow: 0 0 9px var(--success-color, #4dac68);
  }
</style>
