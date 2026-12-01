<script lang="ts">
    import {ACTIONS, type Action, create, specOf} from "../../../integration/baritoneRules";
    import FieldInput from "./FieldInput.svelte";

    interface Props {
        actions: Action[];
        profiles: string[];
        changed: () => void;
    }

    let {actions, profiles, changed}: Props = $props();

    function move(i: number, by: number) {
        const [a] = actions.splice(i, 1);
        actions.splice(i + by, 0, a);
        changed();
    }
</script>

<ol class="actions">
    {#each actions as action, i (i)}
        <li class="row">
            <select value={action.type} onchange={(e) => { actions[i] = create(ACTIONS, e.currentTarget.value); changed(); }}>
                {#each ACTIONS as a (a.type)}<option value={a.type}>{a.label}</option>{/each}
            </select>
            {#each specOf(ACTIONS, action.type)?.fields ?? [] as field (field.key)}
                <FieldInput {field} target={action} {profiles} {changed}/>
            {/each}
            <div class="grow"></div>
            <button title="Earlier" disabled={i === 0} onclick={() => move(i, -1)}>↑</button>
            <button title="Later" disabled={i === actions.length - 1} onclick={() => move(i, 1)}>↓</button>
            <button title="Remove" onclick={() => { actions.splice(i, 1); changed(); }}>✕</button>
        </li>
    {/each}
</ol>
<select class="add" value="" data-test="action-add"
        onchange={(e) => { if (!e.currentTarget.value) return; actions.push(create(ACTIONS, e.currentTarget.value)); e.currentTarget.value = ""; changed(); }}>
    <option value="">+ add an action</option>
    {#each ACTIONS as a (a.type)}<option value={a.type}>{a.label}</option>{/each}
</select>

<style lang="scss">
  .actions { margin: 0 0 4px; padding-left: 20px; }
  li { margin-bottom: 4px; }
  button { padding: 2px 7px; font-size: 11px; }
  .add { font-size: 12px; opacity: 0.8; }
</style>
