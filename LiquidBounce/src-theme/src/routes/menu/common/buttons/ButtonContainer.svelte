<script lang="ts">
    export let vertical = false;
</script>

<div class="button-container" class:vertical>
    <slot />
</div>

<style lang="scss">

    .button-container {
      background-color: var(--menu-button-container-background-color);
      padding: 12px 16px;
      width: max-content;
      border-radius: var(--glass-radius-lg, 12px);
      border: 1px solid var(--glass-border-color);
      box-shadow:
        0 8px 24px var(--glass-shadow-color),
        inset 0 1px 0 var(--glass-highlight-color);
      display: flex;
      align-items: center;
      column-gap: 12px;

      &.vertical {
        flex-direction: column;
        row-gap: 12px;
        padding: 16px 12px;
      }
    }
</style>
