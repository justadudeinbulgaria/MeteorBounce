<script lang="ts">
    import Switch from "../../setting/common/Switch.svelte";
    import {
        smartLockNote,
        smartRiskLabel,
        smartStateLabel,
        smartSwitchLocked,
        type SmartFeatureView
    } from "../../../../integration/smart";

    let {feature, note = null, onToggle}: {
        feature: SmartFeatureView;
        /** A line shown under the row, such as the modules held back */
        note?: string | null;
        /** Asks the client to set the feature's switch to the given value; resolves once the answer is in */
        onToggle: (feature: SmartFeatureView, on: boolean) => Promise<void>;
    } = $props();

    // The switch flips at once; the client's answer has the last word, also when it refused
    // Follows the value, not the object: a state update that leaves this switch alone must not undo a click in flight
    const enabled = $derived(feature.enabled);
    let on = $state(false);
    $effect.pre(() => {
        on = enabled;
    });

    async function toggle() {
        await onToggle(feature, on);
        on = feature.enabled;
    }

    const risk = $derived(smartRiskLabel(feature.risk));
    // Master off: an unsafe feature cannot be switched on here, only off. The client decides which
    const switchLocked = $derived(smartSwitchLocked(feature, on));
    const lockNote = $derived(smartLockNote(feature, on));
</script>

<div class="row" data-feature={feature.id}>
    <div class="main">
        <div class="switch">
            <Switch name={feature.name} bind:value={on} disabled={switchLocked} on:change={toggle}/>
        </div>
        {#if risk}
            <span class="risk" class:flag={feature.risk === "FLAG"}>{risk}</span>
        {/if}
        <span class="situations" title={feature.situations}>{feature.situations}</span>
        <span class="state state-{feature.state.toLowerCase()}">
            <span class="dot"></span>
            {smartStateLabel(feature.state)}
        </span>
    </div>
    {#if lockNote}
        <div class="note lock">{lockNote}</div>
    {/if}
    {#if note}
        <div class="note">{note}</div>
    {/if}
</div>

<style lang="scss">
  .row {
    padding: 7px 10px;
    border-radius: 6px;
    background-color: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.05);
  }

  .main {
    display: grid;
    grid-template-columns: minmax(0, 1fr) max-content minmax(0, 150px) 160px;
    align-items: center;
    column-gap: 10px;
  }

  .switch {
    grid-column: 1;
    min-width: 0;
  }

  .risk {
    grid-column: 2;
    padding: 1px 7px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 600;
    white-space: nowrap;
    color: #fde68a;
    background-color: rgba(245, 158, 11, 0.16);
    border: 1px solid rgba(245, 158, 11, 0.42);

    &.flag {
      color: #fca5a5;
      background-color: rgba(239, 68, 68, 0.14);
      border-color: rgba(239, 68, 68, 0.4);
    }
  }

  .situations {
    grid-column: 3;
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);
    line-height: 1.3;
    // A long list wraps to a second line: it is never cut
    white-space: normal;
    overflow-wrap: anywhere;
  }

  .state {
    grid-column: 4;
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);
    white-space: nowrap;
  }

  .dot {
    flex: 0 0 auto;
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background-color: rgba(255, 255, 255, 0.25);
  }

  .state-active {
    color: #6ee7b7;

    .dot {
      background-color: #34d399;
    }
  }

  .state-waiting .dot {
    background-color: #93c5fd;
  }

  .state-blocked_unsafe .dot {
    background-color: #f87171;
  }

  .state-paused .dot {
    background-color: #fbbf24;
  }

  .note {
    margin: 5px 0 0 29px;
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);
    white-space: normal;
    overflow-wrap: anywhere;

    &.lock {
      color: #fde68a;
    }
  }
</style>
