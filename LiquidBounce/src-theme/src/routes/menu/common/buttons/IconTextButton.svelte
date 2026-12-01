<script lang="ts">
    import {createEventDispatcher} from "svelte";

    export let title: string;
    export let icon: string;
    export let disabled = false;

    const dispatch = createEventDispatcher();
</script>

<button type="button" class="icon-text-button" on:click={() => dispatch("click")} {disabled}>
    <div class="icon">
        <img src="img/menu/{icon}" alt=""/>
    </div>
    <div class="title">{title}</div>
</button>

<style lang="scss">
  .icon-text-button {
    display: flex;
    height: 58px;
    box-sizing: border-box;
    border: 1px solid var(--glass-border-color);
    border-radius: var(--glass-radius-sm, 8px);
    align-items: center;
    overflow: hidden;
    background-color: var(--menu-icon-text-button-background-color);
    box-shadow: inset 0 1px 0 var(--glass-highlight-color);
    transition:
      opacity 0.2s ease,
      background-color 0.2s var(--ease-fluid, ease),
      border-color 0.2s var(--ease-fluid, ease),
      box-shadow 0.2s var(--ease-fluid, ease),
      transform 0.2s var(--ease-fluid, ease);

    &:not([disabled]):hover {
      background-color: color-mix(in srgb, var(--accent-color) 28%, var(--menu-icon-text-button-background-color));
      border-color: var(--glass-border-hover-color);
      box-shadow:
        0 0 18px var(--glass-glow-color),
        inset 0 1px 0 var(--glass-highlight-color);
      transform: translateY(-1px);
      cursor: pointer;

      .icon {
        background-color: color-mix(in srgb, var(--accent-color) 88%, #c084fc);
      }
    }

    &:not([disabled]):active {
      transform: translateY(0);
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
      border-color: var(--glass-border-hover-color);
    }

    &[disabled] {
      opacity: 0.6;
    }
  }

  .icon {
    height: 100%;
    width: 54px;
    background-color: color-mix(in srgb, var(--menu-icon-text-button-icon-background-color) 84%, #140826);
    display: flex;
    align-items: center;
    justify-content: center;
    transition: background-color 0.2s var(--ease-fluid, ease);

    img {
      width: 22px;
      height: 22px;
      object-fit: contain;
    }
  }

  .title {
    font-size: 18px;
    font-weight: 500;
    color: var(--menu-text-color);
    padding: 0 24px;
    white-space: nowrap;
  }
</style>
