<script lang="ts">
    import {newestSmartActions, smartActionTime, type SmartActionView} from "../../../../integration/smart";

    let {actions}: {
        actions: SmartActionView[];
    } = $props();

    const newest = $derived(newestSmartActions(actions));

    function localTime(at: number): string {
        return new Date(at).toLocaleTimeString([], {hour: "2-digit", minute: "2-digit", second: "2-digit"});
    }
</script>

<div class="actions">
    <h4>Recent actions</h4>
    {#if newest.length === 0}
        <p class="empty">No automatic actions yet.</p>
    {:else}
        <ul>
            {#each newest as action (action.seq)}
                <li>
                    <span class="time">{localTime(smartActionTime(action))}</span>
                    <span class="text">{action.text}</span>
                </li>
            {/each}
        </ul>
    {/if}
</div>

<style lang="scss">
  .actions {
    padding: 10px 12px;
    border-radius: 8px;
    background-color: rgba(0, 0, 0, 0.18);
    border: 1px solid rgba(255, 255, 255, 0.06);
  }

  h4 {
    margin: 0 0 8px;
    font-size: 12px;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: var(--clickgui-text-dimmed-color);
  }

  .empty {
    margin: 0;
    font-size: 12px;
    color: var(--clickgui-text-dimmed-color);
  }

  ul {
    margin: 0;
    padding: 0;
    list-style: none;
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  li {
    display: grid;
    grid-template-columns: max-content minmax(0, 1fr);
    column-gap: 8px;
    font-size: 12px;
    line-height: 1.35;
  }

  .time {
    color: var(--clickgui-text-dimmed-color);
    font-variant-numeric: tabular-nums;
  }

  .text {
    color: var(--clickgui-text-color);
    overflow-wrap: anywhere;
  }
</style>
