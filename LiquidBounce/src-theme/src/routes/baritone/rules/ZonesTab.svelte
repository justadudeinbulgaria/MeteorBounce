<script lang="ts">
    import {baritoneCommand} from "../../../integration/baritone";
    import {DIMENSIONS, FORBID_COST, type Profile, type Zone, zoneSummary} from "../../../integration/baritoneRules";
    import ZoneMap from "./ZoneMap.svelte";

    interface Props {
        profile: Profile;
        dimension: string;
        commit: () => Promise<boolean>;
        reload: () => Promise<void>;
        show: (text: string, error?: boolean) => void;
    }

    let {profile, dimension, commit, reload, show}: Props = $props();

    let name = $state("");
    let radius = $state(16);
    let mode = $state<"avoid" | "forbid">("avoid");
    let cost = $state(20);

    /** Same as .b zone add, so the command and the screen make identical zones */
    async function addHere() {
        const zoneName = name.trim().replace(/\s+/g, "_");
        if (!zoneName) return;
        const command = mode === "forbid" ? `zone add ${zoneName} ${radius} forbid` : `zone add ${zoneName} ${radius} avoid ${cost}`;
        const result = await baritoneCommand(command);
        if (!result?.success) {
            show(result?.error ?? "The client did not answer", true);
            return;
        }
        show(`Zone ${zoneName} added`);
        name = "";
        await reload();
    }

    async function setMode(zone: Zone, next: "AVOID" | "FORBID") {
        zone.mode = next;
        zone.cost = next === "FORBID" ? FORBID_COST : 20;
        await commit();
    }

    async function remove(zone: Zone) {
        profile.rules.zones = profile.rules.zones.filter(z => z !== zone);
        if (await commit()) show(`Zone ${zone.name} removed`);
    }
</script>

<div class="columns">
    <div>
        <h4>Add a zone around you</h4>
        <div class="row add">
            <input class="grow" placeholder="Name" bind:value={name} data-test="zone-name"
                   onkeydown={(e) => e.key === "Enter" && addHere()}/>
            <label class="row">r <input class="small" type="number" min="1" max="1024" bind:value={radius} data-test="zone-radius"/></label>
            <select bind:value={mode} data-test="zone-mode">
                <option value="avoid">Avoid</option>
                <option value="forbid">Forbid</option>
            </select>
            {#if mode === "avoid"}
                <label class="row" title="How much more a block inside costs">×<input class="small" type="number" min="1" bind:value={cost}/></label>
            {/if}
            <button class="primary" data-parity="zone add" data-test="zone-add" disabled={!name.trim()} onclick={addHere}>Add</button>
        </div>

        <h4>Zones of {profile.name}</h4>
        {#if profile.rules.zones.length === 0}
            <p class="hint">No zones yet. Add one here, with .b zone add, or keep one from Evaluate.</p>
        {/if}
        <div class="zones">
            {#each profile.rules.zones as zone (zone.id)}
                <div class="list-item" data-test="zone-{zone.name}">
                    <input type="checkbox" title="On" bind:checked={zone.enabled} onchange={commit}/>
                    <span class="grow">
                        <strong>{zone.name}</strong>
                        <span class="hint inline">{zoneSummary(zone)}{zone.dimension !== dimension ? ` · ${DIMENSIONS[zone.dimension] ?? zone.dimension}` : ""}</span>
                    </span>
                    <select value={zone.mode} onchange={(e) => setMode(zone, e.currentTarget.value as "AVOID" | "FORBID")}>
                        <option value="AVOID">Avoid</option>
                        <option value="FORBID">Forbid</option>
                    </select>
                    {#if zone.mode === "AVOID"}
                        <label class="row">×<input class="small" type="number" min="1" bind:value={zone.cost} onchange={commit}/></label>
                    {/if}
                    <button class="danger" data-parity="zone remove" title="Remove" onclick={() => remove(zone)}>✕</button>
                </div>
            {/each}
        </div>
    </div>
    <ZoneMap zones={profile.rules.zones} {dimension}/>
</div>

<style lang="scss">
  .add { margin-bottom: 14px; }
  .zones { max-height: 300px; overflow-y: auto; }
  .inline { margin-left: 6px; }
  label.row { gap: 4px; font-size: 12px; color: rgba(255, 255, 255, 0.6); }
</style>
