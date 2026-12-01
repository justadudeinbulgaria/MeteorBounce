<script lang="ts">
    import {listen} from "../../../../integration/ws";
    import type {KeyEvent} from "../../../../integration/events";
    import type {MinecraftKeybind} from "../../../../integration/types";

    export let gridArea: string;
    export let key: MinecraftKeybind | undefined;

    let active = false;

    listen("key", (e: KeyEvent) => {
        if (e.key !== key?.key.translationKey) {
            return;
        }

        active = e.action === 1 || e.action === 2;
    });
</script>

<div class="key" style="grid-area: {gridArea};" class:active>
    {key?.key.localized ?? "???"}
</div>

<style lang="scss">

  .key {
    height: 50px;
    background: var(--hud-glass-background);
    border: 1px solid var(--glass-border-color);
    color: var(--keystrokes-text-color);
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: var(--glass-radius-sm, 8px);
    font-size: 13.5px;
    font-weight: 600;
    transition: box-shadow 0.18s ease, border-color 0.18s ease;
    position: relative;
    box-shadow:
      0 4px 12px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color),
      inset 0 0 0 0 var(--keystrokes-active-color);
    text-align: center;

    &.active {
      border-color: var(--glass-border-hover-color);
      box-shadow:
        0 0 14px var(--glass-glow-color),
        inset 0 0 0 25px var(--keystrokes-active-color);
    }
  }
</style>
