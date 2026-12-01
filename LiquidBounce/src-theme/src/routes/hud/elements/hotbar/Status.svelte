<script lang="ts">
    export let max: number;
    export let value: number;
    export let color: string;
    export let alignRight: boolean;
    export let label: string | null = null;
    export let icon: string | null = null;

    $: fillPercent = max > 0 ? Math.min(100, Math.max(0, Math.floor((value / max) * 100))) : 0;
</script>

<div class="progress" class:align-right={alignRight}>
    {#if label}
        <div class="label">{label}</div>
    {/if}
    {#if icon}
        <img class="icon" src="img/hud/hotbar/icon-{icon}.svg" alt={icon}>
    {/if}
    <div
            class:align-right={alignRight}
            class="progress-bar"
            style="width: {fillPercent}%; background-color: {color};"
    ></div>
</div>

<style lang="scss">
  .label {
    color: var(--hotbar-text-color);
    position: absolute;
    z-index: 2;
    font-size: 12.5px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    text-shadow: 0 1px 3px rgba(0, 0, 0, 0.7);
    right: 6px;
    top: 50%;
    transform: translateY(-50%);
  }

  .icon {
    position: absolute;
    z-index: 2;
    width: 12px;
    height: 12px;
    object-fit: contain;
    left: 6px;
    top: 50%;
    transform: translateY(-50%);
    filter: drop-shadow(0 1px 2px rgba(0, 0, 0, 0.6));
  }

  .progress {
    position: relative;
    overflow: hidden;
    border-radius: 6px;
    background: var(--hud-glass-background);
    box-shadow:
      0 4px 12px var(--glass-shadow-color),
      inset 0 0 0 1px var(--glass-border-color);

    &.align-right {
      .label {
        left: 6px;
        right: unset;
      }

      .icon {
        right: 6px;
        left: unset;
      }
    }
  }

  .progress-bar {
    position: relative;
    border-radius: 6px;
    height: 20px;
    will-change: width;
    transition: width 0.2s var(--ease-fluid, ease);
    background-image: linear-gradient(180deg, rgba(255, 255, 255, 0.22), rgba(0, 0, 0, 0.14));

    &.align-right {
      margin-left: auto;
    }
  }
</style>
