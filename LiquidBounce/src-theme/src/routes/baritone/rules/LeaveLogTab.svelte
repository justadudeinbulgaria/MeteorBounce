<script lang="ts">
    import {DIMENSIONS, type LeaveRecord} from "../../../integration/baritoneRules";

    interface Props {
        log: LeaveRecord[];
    }

    let {log}: Props = $props();
    let open = $state<number | null>(null);
</script>

<p class="hint">Every time Safe mode or a rule made the client leave a server, newest first.</p>
{#if log.length === 0}
    <p class="hint">The client has not left a server yet.</p>
{/if}
{#each log as record, i (record.timeMs)}
    <div class="list-item entry" role="button" tabindex="0" onclick={() => open = open === i ? null : i}
         onkeydown={(e) => e.key === "Enter" && (open = open === i ? null : i)}>
        <div class="grow">
            <div class="row"><span class="badge">{new Date(record.timeMs).toLocaleString()}</span><strong>{record.reason}</strong></div>
            {#if open === i}
                <ul>
                    {#each record.details as d (d)}<li>{d}</li>{/each}
                    <li>Players: {record.players.map(p => `${p.name} (threat ${p.threat})`).join(", ") || "none"}</li>
                    <li>Health {record.health.toFixed(1)}, totems {record.totems}</li>
                    <li>{record.position} in {DIMENSIONS[record.dimension] ?? record.dimension}</li>
                    <li>Task: {record.task ?? "none"}</li>
                </ul>
            {/if}
        </div>
    </div>
{/each}

<style lang="scss">
  .entry { cursor: pointer; align-items: flex-start; }
  ul { margin: 6px 0 0; padding-left: 18px; font-size: 12px; color: rgba(255, 255, 255, 0.75); }
</style>
