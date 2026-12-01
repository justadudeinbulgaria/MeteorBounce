<script lang="ts">
    import {listen} from "../../../integration/ws";
    import type {ClientPlayerDataEvent, ClientPlayerEffectEvent} from "../../../integration/events";
    import type {StatusEffect} from "../../../integration/types";
    import {effectTextureUrl} from "../../../integration/rest";

    let effects: StatusEffect[] = [];

    listen("clientPlayerData", (event: ClientPlayerDataEvent) => {
        effects = event.playerData.effects;
    });

    listen("clientPlayerEffect", (event: ClientPlayerEffectEvent) => {
        effects = event.effects;
    });

    function formatTime(duration: number): string {
        if (duration === -1) {
            return "*:*";
        }

        const totalSeconds = Math.floor(duration / 20);
        const minutes = Math.floor(totalSeconds / 60);
        const seconds = totalSeconds % 60;

        return `${minutes}:${seconds.toString().padStart(2, "0")}`;
    }

    function formatAmplifier(n: number): string {
        return (n + 1).toString();
    }
</script>

{#if effects.length > 0}
    <div class="effects">
        {#each effects as e}
            <div class="effect">
                <img class="effect-icon" src={effectTextureUrl(e.effect)} alt={e.localizedName}/>
                <span class="name">{e.localizedName}<span
                        class="amplifier">{formatAmplifier(e.amplifier)}</span></span>
                <span class="duration">{formatTime(e.duration)}</span>
            </div>
        {/each}
    </div>
{/if}

<style lang="scss">

  .effects {
    display: flex;
    flex-direction: column;
    gap: 6px;
    background: var(--hud-glass-background);
    border: 1px solid var(--glass-border-color);
    border-radius: var(--glass-radius-md, 10px);
    box-shadow:
      0 8px 22px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    padding: 8px 10px;
  }

  .effect {
    display: flex;
    align-items: center;
    gap: 8px;
    font-weight: 500;
    font-size: 13.5px;

    .effect-icon {
      width: 16px;
      height: 16px;
      flex-shrink: 0;
      image-rendering: pixelated;
      image-rendering: -moz-crisp-edges;
      image-rendering: crisp-edges;
    }

    .name {
      color: var(--effects-name-color);
      white-space: nowrap;
      display: inline-flex;
      align-items: center;
      gap: 5px;
    }

    .amplifier {
      color: var(--effects-amplifier-color);
      font-size: 11px;
      font-weight: 700;
      font-variant-numeric: tabular-nums;
      padding: 1px 5px;
      border-radius: 4px;
      background-color: color-mix(in srgb, var(--effects-amplifier-color) 16%, transparent);
    }

    .duration {
      margin-left: auto;
      flex-shrink: 0;
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
      color: var(--effects-duration-color);
      font-size: 11.5px;
      padding: 1px 6px;
      border-radius: 5px;
      background-color: rgba(255, 255, 255, 0.06);
    }
  }
</style>
