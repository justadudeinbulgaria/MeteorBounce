<script lang="ts">
    import {CONDITIONS, type Condition, create, specOf} from "../../../integration/baritoneRules";
    import FieldInput from "./FieldInput.svelte";
    import ConditionEditor from "./ConditionEditor.svelte";

    interface Props {
        condition: Condition;
        /** Replaces this condition (a different type) */
        set: (next: Condition) => void;
        /** Removes it from its group (absent for a trigger's top condition) */
        remove?: () => void;
        profiles: string[];
        changed: () => void;
    }

    let {condition, set, remove, profiles, changed}: Props = $props();

    let spec = $derived(specOf(CONDITIONS, condition.type));
    const COMBINE = CONDITIONS.filter(c => c.nest);
    const LEAVES = CONDITIONS.filter(c => !c.nest);

    function changeType(type: string) {
        const next = create(CONDITIONS, type);
        // Turning a condition into a group keeps it inside the group
        if (next.condition !== undefined && !specOf(CONDITIONS, condition.type)?.nest) next.condition = condition;
        if (Array.isArray(next.conditions) && !specOf(CONDITIONS, condition.type)?.nest) next.conditions = [condition];
        set(next);
    }

    let children = $derived(condition.conditions as Condition[] | undefined);
</script>

<div class="condition" class:group={!!spec?.nest}>
    <div class="row">
        <select value={condition.type} onchange={(e) => changeType(e.currentTarget.value)} data-test="condition-type">
            <optgroup label="Combine">
                {#each COMBINE as c (c.type)}<option value={c.type}>{c.label}</option>{/each}
            </optgroup>
            <optgroup label="When">
                {#each LEAVES as c (c.type)}<option value={c.type}>{c.label}</option>{/each}
            </optgroup>
        </select>
        {#each spec?.fields ?? [] as field (field.key)}
            <FieldInput {field} target={condition} {profiles} {changed}/>
        {/each}
        <div class="grow"></div>
        {#if remove}<button class="remove" title="Remove" onclick={remove}>✕</button>{/if}
    </div>
    {#if spec?.nest === "list" && children}
        <div class="children">
            {#each children as child, i (i)}
                <ConditionEditor condition={child} {profiles} {changed}
                                 set={(next) => { children[i] = next; changed(); }}
                                 remove={() => { children.splice(i, 1); changed(); }}/>
            {/each}
            <select class="add" value="" data-test="condition-add"
                    onchange={(e) => { if (!e.currentTarget.value) return; children.push(create(CONDITIONS, e.currentTarget.value)); e.currentTarget.value = ""; changed(); }}>
                <option value="">+ add a condition</option>
                {#each CONDITIONS as c (c.type)}<option value={c.type}>{c.label}</option>{/each}
            </select>
        </div>
    {:else if spec?.nest === "one"}
        <div class="children">
            <ConditionEditor condition={condition.condition as Condition} {profiles} {changed}
                             set={(next) => { condition.condition = next; changed(); }}/>
        </div>
    {/if}
</div>

<style lang="scss">
  .condition { padding: 4px 0; }
  .children { margin-left: 14px; padding-left: 10px; border-left: 2px solid rgba(255, 255, 255, 0.1); }
  .remove { padding: 2px 7px; font-size: 11px; }
  .add { margin-top: 4px; font-size: 12px; opacity: 0.8; }
</style>
