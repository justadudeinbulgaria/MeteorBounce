<script lang="ts">
    import {onMount} from "svelte";
    import {
        getNearbyPlayers,
        getSchematics,
        getWaypoints,
        searchBlocks,
        canDisengage,
        cruiseDisengage,
        type BaritonePlayer,
        type BaritoneWaypoint,
        type CruiseView
    } from "../../integration/baritone";
    import {getPlayerData, setTyping} from "../../integration/rest";

    interface Props {
        /** Runs a .baritone subcommand now */
        run: (command: string) => void;
        /** Adds a .baritone subcommand to the queue */
        queue: (command: string) => void;
        /** The cruise view; null until the first answer */
        cruise: CruiseView | null;
        /** Hands the view a Disengage returned to the parent */
        onCruise?: (view: CruiseView | null) => void;
    }

    let {run, queue, cruise, onCruise}: Props = $props();

    async function disengage() {
        onCruise?.(await cruiseDisengage());
    }

    type Tab = "goto" | "smart" | "mine" | "follow" | "explore" | "farm" | "elytra" | "build";
    const tabs: { id: Tab, label: string }[] = [
        {id: "goto", label: "Go to"},
        {id: "smart", label: "Smart"},
        {id: "mine", label: "Mine"},
        {id: "follow", label: "Follow"},
        {id: "explore", label: "Explore"},
        {id: "farm", label: "Farm"},
        {id: "elytra", label: "Elytra"},
        {id: "build", label: "Build"},
    ];

    const ELYTRA_AHEAD = 1000;
    let tab = $state<Tab>("goto");

    let x = $state(""), y = $state(""), z = $state("");
    let waypoints = $state<BaritoneWaypoint[]>([]);
    let blockQuery = $state("");
    let blockResults = $state<string[]>([]);
    let selectedBlocks = $state<string[]>([]);
    let mineCount = $state(0);
    let players = $state<BaritonePlayer[]>([]);
    let farmRange = $state(0);
    let elytraX = $state(""), elytraZ = $state("");
    let schematics = $state<string[]>([]);
    let schematic = $state<string | null>(null);

    let command = $derived.by(() => {
        switch (tab) {
            case "goto": {
                if (!x.trim() || !z.trim()) return null;
                return y.trim() ? `goto ${x.trim()} ${y.trim()} ${z.trim()}` : `goto ${x.trim()} ${z.trim()}`;
            }
            case "smart": {
                if (!x.trim() || !z.trim()) return null;
                return y.trim() ? `smart ${x.trim()} ${y.trim()} ${z.trim()}` : `smart ${x.trim()} ${z.trim()}`;
            }
            case "mine":
                return selectedBlocks.length ? `mine ${selectedBlocks.join(",")} ${Math.max(0, mineCount)}` : null;
            case "explore":
                return "explore";
            case "farm":
                return farmRange > 0 ? `farm ${farmRange}` : "farm";
            case "elytra":
                return elytraX.trim() && elytraZ.trim() ? `elytra ${elytraX.trim()} ${elytraZ.trim()}` : null;
            case "build":
                return schematic ? `build "${schematic}"` : null;
            default:
                return null;
        }
    });

    /** A point [ELYTRA_AHEAD] blocks ahead in the direction you look */
    async function elytraAhead() {
        const player = await getPlayerData();
        const yaw = player.yaw * Math.PI / 180;
        elytraX = Math.round(player.position.x - Math.sin(yaw) * ELYTRA_AHEAD).toString();
        elytraZ = Math.round(player.position.z + Math.cos(yaw) * ELYTRA_AHEAD).toString();
    }

    /** A point [ELYTRA_AHEAD] blocks ahead in the direction you look for smart travel */
    async function smartAhead() {
        const player = await getPlayerData();
        const yaw = player.yaw * Math.PI / 180;
        x = Math.round(player.position.x - Math.sin(yaw) * ELYTRA_AHEAD).toString();
        y = "";
        z = Math.round(player.position.z + Math.cos(yaw) * ELYTRA_AHEAD).toString();
    }

    async function useMyPosition() {
        const player = await getPlayerData();
        x = Math.floor(player.position.x).toString();
        y = Math.floor(player.position.y).toString();
        z = Math.floor(player.position.z).toString();
    }

    async function refreshBlocks() {
        blockResults = await searchBlocks(blockQuery);
    }

    function toggleBlock(id: string) {
        selectedBlocks = selectedBlocks.includes(id) ? selectedBlocks.filter(b => b !== id) : [...selectedBlocks, id];
    }

    async function focus() {
        await setTyping(true);
    }

    async function blur() {
        await setTyping(false);
    }

    onMount(async () => {
        waypoints = await getWaypoints();
        players = await getNearbyPlayers();
        await refreshBlocks();
    });
</script>

<section class="card actions">
    <div class="head">
        <h3>Start a task</h3>
        {#if canDisengage(cruise)}
            <button class="danger" data-cruise="disengage" title="End the cruise and take the controls"
                    onclick={disengage}>Disengage</button>
        {/if}
    </div>
    <div class="tabs" role="tablist">
        {#each tabs as t (t.id)}
            <button class="tab" class:active={tab === t.id} role="tab" aria-selected={tab === t.id} data-parity={t.id}
                    onclick={() => { tab = t.id; if (t.id === "build") getSchematics().then(f => schematics = f); }}>{t.label}</button>
        {/each}
    </div>

    <div class="body">
        {#if tab === "goto"}
            <div class="coords">
                <input placeholder="X" bind:value={x} onfocus={focus} onblur={blur}/>
                <input placeholder="Y (optional)" bind:value={y} onfocus={focus} onblur={blur}/>
                <input placeholder="Z" bind:value={z} onfocus={focus} onblur={blur}/>
                <button onclick={useMyPosition} title="Fill in where you stand">Here</button>
            </div>
            <p class="hint">Use ~ for your own position, e.g. ~100 ~ ~-50.</p>
            {#if waypoints.length}
                <div class="list">
                    {#each waypoints as wp (wp.name)}
                        <button class="item" onclick={() => run(`goto waypoint "${wp.name}"`)}>
                            <span>{wp.name}</span><span class="muted">{wp.x} {wp.y} {wp.z}</span>
                        </button>
                    {/each}
                </div>
            {/if}
        {:else if tab === "smart"}
            <div class="coords">
                <input placeholder="X" bind:value={x} onfocus={focus} onblur={blur}/>
                <input placeholder="Y (optional)" bind:value={y} onfocus={focus} onblur={blur}/>
                <input placeholder="Z" bind:value={z} onfocus={focus} onblur={blur}/>
                <button onclick={useMyPosition} title="Fill in where you stand">Here</button>
                <button onclick={smartAhead} title="{ELYTRA_AHEAD} blocks ahead of where you look">Ahead</button>
            </div>
            <p class="hint">Automatically chooses walking, BoatPilot, or all-dimension ElytraPilot + final-mile walk.</p>
            {#if waypoints.length}
                <div class="list">
                    {#each waypoints as wp (wp.name)}
                        <button class="item" onclick={() => run(`smart waypoint "${wp.name}"`)}>
                            <span>{wp.name}</span><span class="muted">{wp.x} {wp.y} {wp.z}</span>
                        </button>
                    {/each}
                </div>
            {/if}
        {:else if tab === "mine"}
            <div class="coords">
                <input placeholder="Search blocks (ore, log, ...)" bind:value={blockQuery} oninput={refreshBlocks}
                       onfocus={focus} onblur={blur}/>
                <input class="count" type="number" min="0" bind:value={mineCount} onfocus={focus} onblur={blur}
                       title="How many to collect; 0 mines until stopped"/>
            </div>
            {#if selectedBlocks.length}
                <div class="chips">
                    {#each selectedBlocks as b (b)}
                        <button class="chip" onclick={() => toggleBlock(b)}>{b} ✕</button>
                    {/each}
                </div>
            {/if}
            <div class="list">
                {#each blockResults as id (id)}
                    <button class="item" class:selected={selectedBlocks.includes(id)} onclick={() => toggleBlock(id)}>{id}</button>
                {/each}
            </div>
        {:else if tab === "follow"}
            {#if players.length}
                <div class="list">
                    {#each players as player (player.name)}
                        <button class="item" onclick={() => run(`follow ${player.name}`)}>
                            <span>{player.name}</span><span class="muted">{player.distance} m</span>
                        </button>
                    {/each}
                </div>
            {:else}
                <p class="hint">No other players in this world.</p>
            {/if}
        {:else if tab === "explore"}
            <p class="hint">Walks outwards from where you stand, into chunks Baritone has not cached yet.</p>
        {:else if tab === "elytra"}
            <div class="coords">
                <input placeholder="X" bind:value={elytraX} onfocus={focus} onblur={blur}/>
                <input placeholder="Z" bind:value={elytraZ} onfocus={focus} onblur={blur}/>
                <button onclick={elytraAhead} title="{ELYTRA_AHEAD} blocks ahead of where you look">Ahead</button>
            </div>
            <p class="hint">Flies there with MeteorBounce's elytra pilot in the Overworld, Nether or End. Wear an elytra and carry fireworks.</p>
        {:else if tab === "build"}
            {#if schematics.length}
                <div class="list">
                    {#each schematics as file (file)}
                        <button class="item" class:selected={schematic === file} onclick={() => schematic = file}>{file}</button>
                    {/each}
                </div>
                <p class="hint">Builds where you stand. Files come from .minecraft/schematics.</p>
            {:else}
                <p class="hint">No schematics in .minecraft/schematics yet.</p>
            {/if}
        {:else if tab === "farm"}
            <label class="hint">Range in blocks (0 = all nearby crops)
                <input type="number" min="0" bind:value={farmRange} onfocus={focus} onblur={blur}/>
            </label>
        {/if}
    </div>

    {#if tab !== "follow"}
        <div class="buttons">
            <button class="primary" disabled={!command} onclick={() => command && run(command)}>Start</button>
            <button disabled={!command} data-parity="queue add" onclick={() => command && queue(command)}>Add to queue</button>
        </div>
    {/if}
</section>

<style lang="scss">
  .head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    /* A fixed height the button overflows, so the tabs do not move when it appears */
    height: 15px;
    margin-bottom: 12px;

    h3 { margin: 0; }
    button { padding: 4px 12px; }
  }

  .tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    margin-bottom: 12px;
  }

  .tab { white-space: nowrap; }

  .tab.active {
    background: var(--accent-color, #8641d9);
    border-color: transparent;
  }

  .body {
    min-height: 150px;
  }

  .coords {
    display: flex;
    gap: 6px;

    input { flex: 1; }
    .count { flex: 0 0 70px; }
  }

  .hint {
    font-size: 12px;
    color: rgba(255, 255, 255, 0.55);
    margin: 8px 0;
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  .list {
    margin-top: 8px;
    max-height: 150px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .item {
    display: flex;
    justify-content: space-between;
    text-align: left;
    padding: 5px 9px;

    &.selected { border-color: var(--accent-color, #8641d9); }
  }

  .muted {
    color: rgba(255, 255, 255, 0.5);
  }

  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    margin-top: 8px;
  }

  .chip {
    font-size: 12px;
    padding: 3px 8px;
    border-radius: 12px;
  }

  .buttons {
    display: flex;
    gap: 8px;
    margin-top: 12px;
  }
</style>
