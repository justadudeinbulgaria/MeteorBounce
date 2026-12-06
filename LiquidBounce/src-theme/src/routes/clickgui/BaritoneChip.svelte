<script lang="ts">
    import {onMount} from "svelte";
    import {
        canDisengage,
        cruiseDisengage,
        getBaritoneStatus,
        getCruise,
        isActive,
        type BaritoneStatus,
        type CruiseView
    } from "../../integration/baritone";
    import {listen} from "../../integration/ws";
    import {openScreen} from "../../integration/rest";

    let status = $state<BaritoneStatus | null>(null);
    let cruise = $state<CruiseView | null>(null);

    let chipState = $derived(
        !isActive(status) ? "idle" : status!.pausedBy.length > 0 ? "paused" : "running"
    );

    let label = $derived(
        !status ? "" : chipState === "idle" ? "Baritone" : chipState === "paused" ? `Paused · ${status.headline}` : status.headline
    );

    onMount(async () => {
        status = await getBaritoneStatus();
        await refreshCruise();
    });

    listen("baritoneStatus", (e) => {
        status = e.status;
        refreshCruise();
    });

    // The phase can change with the status unchanged (Cruise or FreeCam toggled during a paused
    // task), and no event reports that: poll while there is a task or a cruise to follow.
    let following = $derived(isActive(status) || canDisengage(cruise));

    $effect(() => {
        if (!following) return;
        const poll = setInterval(refreshCruise, 1000);
        return () => clearInterval(poll);
    });

    async function refreshCruise() {
        cruise = await getCruise() ?? cruise;
    }

    async function disengage() {
        cruise = await cruiseDisengage() ?? cruise;
    }
</script>

{#if status?.available}
    <div class="chip-row">
        <button class="chip {chipState}" title="Open the Baritone screen" onclick={() => openScreen("baritone")}>
            <span class="dot"></span>
            <span class="label">{label}</span>
        </button>
        {#if canDisengage(cruise)}
            <button class="chip disengage" data-cruise="disengage" title="End the cruise and take the controls"
                    onclick={disengage}>Disengage</button>
        {/if}
    </div>
{/if}

<style lang="scss">
  .chip-row {
    display: flex;
    align-items: center;
    flex-shrink: 0;
    gap: 8px;
  }

  .chip {
    display: flex;
    align-items: center;
    flex-shrink: 0;
    gap: 7px;
    height: 32px;
    box-sizing: border-box;
    max-width: 280px;
    padding: 0 13px;
    font-family: inherit;
    font-size: 12px;
    color: var(--clickgui-text-color, #fff);
    cursor: pointer;
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 88%, transparent);
    backdrop-filter: blur(16px) saturate(170%);
    -webkit-backdrop-filter: blur(16px) saturate(170%);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 6px 20px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    border-radius: 20px;
    transition: border-color 0.2s var(--ease-fluid, ease);

    &:hover {
      border-color: var(--glass-border-hover-color);
    }
  }

  /* After .chip: equal specificity, so the later rule sets the border */
  .disengage {
    border-color: rgba(239, 68, 68, 0.4);

    &:hover {
      border-color: rgba(239, 68, 68, 0.7);
    }
  }

  .label {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .dot {
    flex-shrink: 0;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background-color: rgba(255, 255, 255, 0.35);
  }

  .running .dot {
    background-color: #10b981;
    box-shadow: 0 0 8px #10b981;
  }

  .paused .dot {
    background-color: #f59e0b;
  }
</style>
