<script lang="ts">
    import ToolTip from "../ToolTip.svelte";
    import {createEventDispatcher} from "svelte";

    export let title: string;
    export let icon: string;

    const dispatch = createEventDispatcher();
</script>

<button type="button" class="icon-button" aria-label={title} on:click={() => dispatch("click")}>
    <ToolTip text={title}/>

    <span class="icon">
        <img src="img/menu/icon-{icon}.svg" alt=""/>
    </span>
</button>

<style lang="scss">
  .icon-button {
    position: relative;
    height: 58px;
    width: 58px;
    padding: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    border-radius: var(--glass-radius-sm, 8px);
    border: 1px solid var(--glass-border-color);
    background-color: var(--menu-icon-text-button-background-color);
    box-shadow: inset 0 1px 0 var(--glass-highlight-color);
    cursor: pointer;
    transition:
      background-color 0.2s var(--ease-fluid, ease),
      border-color 0.2s var(--ease-fluid, ease),
      box-shadow 0.2s var(--ease-fluid, ease),
      transform 0.2s var(--ease-fluid, ease);

    &:hover {
      background-color: color-mix(in srgb, var(--accent-color) 28%, var(--menu-icon-text-button-background-color));
      border-color: var(--glass-border-hover-color);
      box-shadow:
        0 0 16px var(--glass-glow-color),
        inset 0 1px 0 var(--glass-highlight-color);
      transform: translateY(-1px);
    }

    &:active {
      transform: translateY(0);
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
      border-color: var(--glass-border-hover-color);
    }
  }

  .icon {
    display: flex;
    align-items: center;
    justify-content: center;
    pointer-events: none;

    img {
      width: 24px;
      height: 24px;
      object-fit: contain;
    }
  }
</style>
