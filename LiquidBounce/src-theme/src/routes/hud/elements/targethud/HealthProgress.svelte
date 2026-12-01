<script lang="ts">
    export let maxHealth: number;
    export let health: number;

    $: width = maxHealth > 0 ? Math.min(100, Math.max(0, Math.ceil((health / maxHealth) * 100))) : 0;
</script>

<div class="health-progress">
    <div class="thumb" style="width: {width}%;"></div>
</div>

<style lang="scss">
  .health-progress {
    position: relative;
    margin: 0 14px 12px;
    height: 7px;
    border-radius: 999px;
    background-color: rgba(255, 255, 255, 0.08);
    box-shadow: inset 0 1px 2px rgba(0, 0, 0, 0.35);
    overflow: hidden;
  }

  .thumb {
    height: 100%;
    border-radius: 999px;
    background: linear-gradient(
      90deg,
      var(--targethud-health-progress-color),
      color-mix(in srgb, var(--targethud-health-progress-color) 72%, #ffb4a2)
    );
    box-shadow: 0 0 10px color-mix(in srgb, var(--targethud-health-progress-color) 55%, transparent);
    transition: width 0.35s var(--ease-fluid, ease);
  }
</style>
