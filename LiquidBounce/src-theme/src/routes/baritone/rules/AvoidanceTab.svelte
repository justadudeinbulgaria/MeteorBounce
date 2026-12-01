<script lang="ts">
    import type {Profile} from "../../../integration/baritoneRules";

    interface Props {
        profile: Profile;
        commit: () => Promise<boolean>;
    }

    let {profile, commit}: Props = $props();

    const groups: { key: "players" | "mobs", title: string, hint: string }[] = [
        {key: "players", title: "Players", hint: "Routes keep away from other players. Friends are never avoided."},
        {key: "mobs", title: "Hostile mobs", hint: "Routes keep away from hostile mobs (with Planning 3 or more)."},
    ];
</script>

<div class="columns">
    {#each groups as g (g.key)}
        <div data-test="avoid-{g.key}">
            <h4>{g.title}</h4>
            <p class="hint">{g.hint}</p>
            <label class="row check"><input type="checkbox" bind:checked={profile.rules[g.key].enabled} onchange={commit}/> Avoid</label>
            <label class="row">Distance <input class="small" type="number" min="1" max="128" bind:value={profile.rules[g.key].radius} onchange={commit}/> blocks</label>
            <label class="row">Cost <input class="small" type="number" min="1" bind:value={profile.rules[g.key].cost} onchange={commit}/> × per block inside</label>
        </div>
    {/each}
</div>
<p class="hint">To react to dangerous players (leave, pause, mark a zone), add a trigger with "Player nearby" in Triggers.</p>

<style lang="scss">
  label.row { margin-bottom: 8px; font-size: 13px; color: rgba(255, 255, 255, 0.8); }
  .check input { accent-color: var(--accent-color, #8641d9); }
</style>
