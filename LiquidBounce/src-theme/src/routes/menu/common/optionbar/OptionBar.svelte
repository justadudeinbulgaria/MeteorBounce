<script lang="ts">
    import {fly} from "svelte/transition";
</script>

<div class="option-bar" transition:fly|global={{duration: 700, x: 1000}}>
    <slot />
</div>

<style lang="scss">

    .option-bar {
      background-color: var(--menu-button-container-background-color);
      padding: 15px 30px;
      display: flex;
      border-radius: 10px;
      border: 1px solid var(--glass-border-color);
      box-shadow:
        0 8px 24px var(--glass-shadow-color),
        inset 0 1px 0 var(--glass-highlight-color);
      align-items: center;
      column-gap: 30px;
      margin-bottom: 25px;
    }
</style>