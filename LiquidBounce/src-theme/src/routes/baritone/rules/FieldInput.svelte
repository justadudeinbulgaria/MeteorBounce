<script lang="ts">
    import {DIMENSIONS, type FieldSpec} from "../../../integration/baritoneRules";

    interface Props {
        field: FieldSpec;
        target: Record<string, unknown>;
        profiles: string[];
        changed: () => void;
    }

    let {field, target, profiles, changed}: Props = $props();

    /** Times are stored in milliseconds and shown in seconds or minutes */
    const UNIT: Partial<Record<string, number>> = {seconds: 1000, minutes: 60000};
    let unit = $derived(UNIT[field.kind] ?? 1);
    let shown = $derived(target[field.key] === null || target[field.key] === undefined ? null : Number(target[field.key]) / unit);

    function setNumber(text: string) {
        const n = Number(text);
        if (!Number.isFinite(n)) return;
        target[field.key] = field.kind === "number" ? n : Math.round(n * unit);
        changed();
    }

    function set(value: unknown) {
        target[field.key] = value;
        changed();
    }
</script>

<label class="field">
    {#if field.label}<span>{field.label}</span>{/if}
    {#if field.optional}
        <input type="checkbox" title="Use this" checked={shown !== null}
               onchange={(e) => set(e.currentTarget.checked ? field.default ?? 5000 : null)}/>
    {/if}
    {#if field.kind === "number" || field.kind === "seconds" || field.kind === "minutes"}
        {#if shown !== null}
            <input class="small" type="number" step="any" value={shown} onchange={(e) => setNumber(e.currentTarget.value)}/>
            {#if field.kind !== "number"}<span>{field.kind === "seconds" ? "s" : "min"}</span>{/if}
        {/if}
    {:else if field.kind === "severity"}
        <select value={target[field.key]} onchange={(e) => set(e.currentTarget.value)}>
            <option value="LOW">low</option>
            <option value="MEDIUM">medium</option>
            <option value="HIGH">high</option>
        </select>
    {:else if field.kind === "dimension"}
        <select value={target[field.key]} onchange={(e) => set(e.currentTarget.value)}>
            {#each Object.entries(DIMENSIONS) as [id, label] (id)}<option value={id}>{label}</option>{/each}
        </select>
    {:else if field.kind === "profile"}
        <select value={target[field.key]} onchange={(e) => set(e.currentTarget.value)}>
            {#each profiles as p (p)}<option value={p}>{p}</option>{/each}
        </select>
    {:else if field.kind === "boolean"}
        <input type="checkbox" checked={!!target[field.key]} onchange={(e) => set(e.currentTarget.checked)}/>
    {:else}
        <input value={target[field.key]} onchange={(e) => set(e.currentTarget.value)}/>
    {/if}
</label>

<style lang="scss">
  .field {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;

    span { color: rgba(255, 255, 255, 0.6); }
    input[type="checkbox"] { accent-color: var(--accent-color, #8641d9); }
  }
</style>
