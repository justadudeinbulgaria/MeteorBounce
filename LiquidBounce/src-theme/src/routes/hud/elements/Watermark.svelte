<script lang="ts">
    import {onMount} from "svelte";
    import LiquidBounceLogo from "../../../components/LiquidBounceLogo.svelte";
    import {getClientInfo} from "../../../integration/rest";

    let clientVersion = "";

    onMount(async () => {
        try {
            const info = await getClientInfo();
            clientVersion = info.clientVersion ?? "";
        } catch {
            // Keep logo-only badge when interop is unavailable
        }
    });
</script>

<div class="watermark">
    <LiquidBounceLogo
        width="118px"
        height="44.27px"
        badgeFill="var(--accent-color)"
    />
    {#if clientVersion}
        <span class="divider" aria-hidden="true"></span>
        <span class="version">v{clientVersion}</span>
    {/if}
</div>

<style lang="scss">
  .watermark {
    height: 54px;
    padding: 0 14px;
    display: inline-flex;
    align-items: center;
    gap: 10px;
    border-radius: var(--glass-radius-lg, 12px);
    background: var(--hud-glass-background);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
  }

  .divider {
    width: 1px;
    height: 22px;
    background: linear-gradient(
      180deg,
      transparent,
      var(--glass-border-hover-color),
      transparent
    );
  }

  .version {
    font-family: var(--font-mono);
    font-size: 11.5px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;
    letter-spacing: 0.02em;
    color: var(--text-dimmed-color);
    padding: 3px 7px;
    border-radius: 6px;
    background-color: color-mix(in srgb, var(--accent-color) 16%, rgba(255, 255, 255, 0.04));
    border: 1px solid var(--glass-border-color);
    white-space: nowrap;
  }
</style>
