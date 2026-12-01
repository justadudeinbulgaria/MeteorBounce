<script lang="ts">
    import {onMount} from "svelte";
    import {openScreen} from "../../integration/rest";
    import {getLeaveLog, type LeaveRecord} from "../../integration/baritoneRules";

    let record = $state<LeaveRecord | null>(null);
    let copied = $state(false);

    onMount(async () => {
        record = (await getLeaveLog())[0] ?? null;
    });

    const DIMENSIONS: Record<string, string> = {
        "minecraft:overworld": "Overworld",
        "minecraft:the_nether": "Nether",
        "minecraft:the_end": "End",
    };

    function details(r: LeaveRecord): string {
        return [
            `MeteorBounce left the server at ${new Date(r.timeMs).toLocaleString()}`,
            `Why: ${r.reason}`,
            ...r.details.map(d => `  - ${d}`),
            `Players: ${r.players.map(p => `${p.name} (threat ${p.threat})`).join(", ") || "none"}`,
            `Health ${r.health.toFixed(1)}, totems ${r.totems}`,
            `Position ${r.position} in ${DIMENSIONS[r.dimension] ?? r.dimension}`,
            `Task: ${r.task ?? "none"}`,
        ].join("\n");
    }

    async function copy() {
        if (!record) return;
        try {
            await navigator.clipboard.writeText(details(record));
            copied = true;
        } catch (e) {
            console.error("Could not copy", e);
        }
    }
</script>

<div class="left-screen">
    <div class="card">
        <h1>MeteorBounce left the server</h1>
        {#if !record}
            <p class="muted">Loading the reason…</p>
        {:else}
            <p class="reason">{record.reason}</p>
            {#if record.details.length > 0}
                <h2>What it predicted</h2>
                <ul>
                    {#each record.details as detail (detail)}
                        <li>{detail}</li>
                    {/each}
                </ul>
            {/if}
            {#if record.players.length > 0}
                <h2>Players nearby</h2>
                <ul class="players">
                    {#each record.players as p (p.name)}
                        <li><span class="threat t{p.threat}">threat {p.threat}</span> {p.name}</li>
                    {/each}
                </ul>
            {/if}
            <div class="facts">
                <div><span>Health</span>{record.health.toFixed(1)}</div>
                <div><span>Totems</span>{record.totems}</div>
                <div><span>Position</span>{record.position}</div>
                <div><span>Dimension</span>{DIMENSIONS[record.dimension] ?? record.dimension}</div>
                <div><span>Task</span>{record.task ?? "none"}</div>
                <div><span>Time</span>{new Date(record.timeMs).toLocaleTimeString()}</div>
            </div>
        {/if}
        <p class="muted">Safe mode or one of your Baritone rules made this happen. Nothing reconnects on its own.</p>
        <div class="buttons">
            <button class="primary" onclick={() => openScreen("multiplayer")}>Back to server list</button>
            <button onclick={copy} disabled={!record}>{copied ? "Copied" : "Copy details"}</button>
        </div>
    </div>
</div>

<style lang="scss">
  .left-screen {
    position: fixed;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background: rgba(8, 8, 12, 0.92);
    color: #fff;
    font-size: 14px;
  }

  .card {
    width: min(620px, 92vw);
    background: color-mix(in srgb, var(--surface-color, #000) 70%, #5c5c74);
    border: 1px solid rgba(239, 68, 68, 0.5);
    border-radius: 10px;
    padding: 24px 28px;
    box-shadow: 0 16px 48px rgba(0, 0, 0, 0.6);
  }

  h1 { margin: 0 0 10px; font-size: 22px; }
  h2 { margin: 16px 0 6px; font-size: 13px; text-transform: uppercase; letter-spacing: 0.5px; color: #fca5a5; }
  .reason { font-size: 16px; font-weight: 600; color: #fecaca; margin: 0; }
  ul { margin: 0; padding-left: 18px; }
  li { margin: 2px 0; }
  .players { list-style: none; padding: 0; }
  .threat { font-size: 11px; padding: 1px 6px; border-radius: 4px; background: rgba(255, 255, 255, 0.1); margin-right: 6px; }
  .threat.t2 { background: rgba(245, 158, 11, 0.35); }
  .threat.t3 { background: rgba(239, 68, 68, 0.45); }
  .facts { display: grid; grid-template-columns: 1fr 1fr; gap: 6px 18px; margin-top: 16px; }
  .facts span { display: block; font-size: 11px; color: rgba(255, 255, 255, 0.5); }
  .muted { color: rgba(255, 255, 255, 0.55); font-size: 12px; margin-top: 16px; }
  .buttons { display: flex; gap: 10px; margin-top: 18px; }

  button {
    font: inherit;
    padding: 8px 16px;
    border-radius: 6px;
    border: 1px solid rgba(255, 255, 255, 0.15);
    background: rgba(255, 255, 255, 0.06);
    color: #fff;
    cursor: pointer;

    &.primary { background: var(--accent-color); border-color: var(--accent-color); }
    &:disabled { opacity: 0.5; cursor: default; }
  }
</style>
