<script lang="ts">
    import {onMount} from "svelte";
    import {type FoundZone, getZones, startEvaluation, zoneAction, type ZonesView} from "../../../integration/baritoneRules";

    interface Props {
        reload: () => Promise<void>;
        show: (text: string, error?: boolean) => void;
        dismissedCount: number;
        clearDismissed: () => Promise<void>;
    }

    let {reload, show, dismissedCount, clearDismissed}: Props = $props();

    const KIND_LABELS: Record<string, string> = {
        LAVA: "Lava", DROP: "Drop", HAZARD_BLOCK: "Hazard blocks", SPAWNER: "Spawner", TRAP: "Trap"
    };

    let radius = $state(96);
    let view = $state<ZonesView | null>(null);

    /** One entry per hazard: a large hazard is several boxes of one group */
    let hazards = $derived.by(() => {
        const groups = new Map<string, { first: FoundZone, boxes: number }>();
        for (const f of view?.found ?? []) {
            const g = groups.get(f.group);
            if (g) g.boxes++; else groups.set(f.group, {first: f, boxes: 1});
        }
        const order = {HIGH: 0, MEDIUM: 1, LOW: 2};
        return [...groups.values()].sort((a, b) => order[a.first.severity ?? "LOW"] - order[b.first.severity ?? "LOW"]);
    });

    async function refresh() {
        view = await getZones() ?? view;
    }

    async function evaluate() {
        const result = await startEvaluation(radius);
        if (!result.ok) show(result.error ?? "Could not start", true);
        await refresh();
    }

    async function act(action: "keep" | "dismiss", f: FoundZone) {
        const result = await zoneAction(action, f.group);
        if (!result.ok) {
            show(result.error ?? "That zone is gone", true);
        } else {
            show(action === "keep" ? `${KIND_LABELS[f.kind] ?? f.kind} kept as a zone` : "Dismissed");
            await reload();
        }
        await refresh();
    }

    onMount(() => {
        refresh();
        // Faster while a scan runs
        let timer: ReturnType<typeof setTimeout>;
        const loop = async () => {
            await refresh();
            timer = setTimeout(loop, view?.scanning ? 400 : 2000);
        };
        loop();
        return () => clearTimeout(timer);
    });
</script>

<p class="hint">Scans the area around you for lava, drops, hazard blocks, spawners and traps, and proposes zones for them.
    With AutoEvaluate on this also runs while Baritone works.</p>
<div class="row">
    <label class="row">Radius <input class="small" type="number" min="8" max="256" bind:value={radius}/></label>
    <button class="primary" data-parity="evaluate" data-test="evaluate" disabled={view?.scanning} onclick={evaluate}>
        {view?.scanning ? "Scanning…" : "Evaluate"}
    </button>
    {#if view?.rating !== null && view?.rating !== undefined}
        <span class="rating">Safety <strong>{view.rating}</strong>/100</span>
    {/if}
    {#each Object.entries(view?.breakdown ?? {}) as [kind, count] (kind)}
        <span class="badge">{KIND_LABELS[kind] ?? kind} {count}</span>
    {/each}
    <div class="grow"></div>
    {#if dismissedCount > 0}
        <button title="Propose dismissed zones again" onclick={clearDismissed}>Forget {dismissedCount} dismissed</button>
    {/if}
</div>

<div class="found">
    {#if view && !view.scanning && hazards.length === 0}
        <p class="hint">{view.rating === null ? "No evaluation yet." : "Nothing dangerous found."}</p>
    {/if}
    {#each hazards as {first, boxes} (first.group)}
        <div class="list-item" data-test="found-{first.kind}">
            <span class="badge {first.severity?.toLowerCase()}">{first.severity?.toLowerCase() ?? "zone"}</span>
            <span class="grow"><strong>{KIND_LABELS[first.kind] ?? first.kind}</strong> — {first.reason}
                {#if boxes > 1}<span class="hint inline">{boxes} boxes</span>{/if}
            </span>
            <button title="Make it a zone of this profile (edit it in Zones)" onclick={() => act("keep", first)}>Keep</button>
            <button title="Hide it and never propose it again" onclick={() => act("dismiss", first)}>Dismiss</button>
        </div>
    {/each}
</div>

<style lang="scss">
  .found { margin-top: 12px; max-height: 320px; overflow-y: auto; }
  .rating { font-size: 13px; }
  .inline { margin-left: 6px; }
  label.row { gap: 6px; font-size: 12px; color: rgba(255, 255, 255, 0.6); }
</style>
