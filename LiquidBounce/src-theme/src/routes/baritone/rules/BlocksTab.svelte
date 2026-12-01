<script lang="ts">
    import type {Profile} from "../../../integration/baritoneRules";
    import BlockPicker from "./BlockPicker.svelte";

    interface Props {
        profile: Profile;
        commit: () => Promise<boolean>;
    }

    let {profile, commit}: Props = $props();

    let blocks = $derived(profile.rules.blocks);
    const short = (id: string) => id.replace("minecraft:", "");

    async function add(list: string[], id: string) {
        if (list.includes(id)) return;
        list.push(id);
        await commit();
    }

    async function removeFrom(list: string[], id: string) {
        list.splice(list.indexOf(id), 1);
        await commit();
    }
</script>

<div class="columns">
    <div>
        <h4>Never break</h4>
        <p class="hint">Baritone never mines these (protected blocks: chests, beds, …).</p>
        <BlockPicker pick={(id) => add(blocks.neverBreak, id)}/>
        <div class="chips">
            {#each blocks.neverBreak as id (id)}
                <span class="chip">{short(id)}<button onclick={() => removeFrom(blocks.neverBreak, id)}>✕</button></span>
            {/each}
        </div>

        <h4>Never build with</h4>
        <p class="hint">Never placed while bridging or pillaring.</p>
        <BlockPicker pick={(id) => add(blocks.neverBuildWith, id)}/>
        <div class="chips">
            {#each blocks.neverBuildWith as id (id)}
                <span class="chip">{short(id)}<button onclick={() => removeFrom(blocks.neverBuildWith, id)}>✕</button></span>
            {/each}
        </div>
    </div>
    <div>
        <h4>Keep away from</h4>
        <p class="hint">Routes keep this many blocks from these, costing more the closer they get.</p>
        <BlockPicker pick={async (id) => { blocks.keepAway.push({block: id, radius: 3, cost: 6}); await commit(); }}/>
        <div class="keep">
            {#each blocks.keepAway as k, i (k.block + i)}
                <div class="list-item">
                    <span class="grow">{short(k.block)}</span>
                    <label class="row">r <input class="small" type="number" min="1" max="16" bind:value={k.radius} onchange={commit}/></label>
                    <label class="row">× <input class="small" type="number" min="1" bind:value={k.cost} onchange={commit}/></label>
                    <button class="danger" onclick={async () => { blocks.keepAway.splice(i, 1); await commit(); }}>✕</button>
                </div>
            {/each}
        </div>
    </div>
</div>

<style lang="scss">
  .chips { display: flex; flex-wrap: wrap; gap: 4px; margin: 8px 0 14px; max-height: 120px; overflow-y: auto; }

  .chip {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    padding: 2px 4px 2px 8px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.08);

    button { padding: 0 5px; border: none; background: transparent; font-size: 11px; }
  }

  .keep { margin-top: 8px; max-height: 260px; overflow-y: auto; }
  label.row { gap: 4px; font-size: 12px; color: rgba(255, 255, 255, 0.6); }
</style>
