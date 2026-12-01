<script lang="ts">
    import {onMount} from "svelte";
    import type {ConfigurableSetting, ModuleSetting} from "../../../integration/types";
    import {getModuleSettings, setModuleSettings} from "../../../integration/rest";
    import {DIMENSIONS, getAwareness, getRules, getZones, putRules, type RulesState} from "../../../integration/baritoneRules";
    import ProfilesTab from "./ProfilesTab.svelte";
    import ZonesTab from "./ZonesTab.svelte";
    import EvaluateTab from "./EvaluateTab.svelte";
    import BlocksTab from "./BlocksTab.svelte";
    import AvoidanceTab from "./AvoidanceTab.svelte";
    import TriggersTab from "./TriggersTab.svelte";
    import LinksTab from "./LinksTab.svelte";
    import LeaveLogTab from "./LeaveLogTab.svelte";

    interface Props {
        /** Shows a short message at the bottom of the screen */
        show: (text: string, error?: boolean) => void;
    }

    let {show}: Props = $props();

    const MODULE = "Baritone";
    const PLANNING_LABELS = ["", "Fast", "Light", "Balanced", "Careful", "Thorough"];

    type Tab = "profiles" | "zones" | "evaluate" | "blocks" | "avoidance" | "triggers" | "links" | "leaves";
    const tabs: { id: Tab, label: string }[] = [
        {id: "profiles", label: "Profiles"},
        {id: "zones", label: "Zones"},
        {id: "evaluate", label: "Evaluate"},
        {id: "blocks", label: "Blocks"},
        {id: "avoidance", label: "Avoidance"},
        {id: "triggers", label: "Triggers"},
        {id: "links", label: "Module links"},
        {id: "leaves", label: "Leave log"},
    ];
    let tab = $state<Tab>("profiles");

    let rules = $state<RulesState | null>(null);
    let config = $state<ConfigurableSetting | null>(null);
    let rating = $state<number | null>(null);
    let dimension = $state("minecraft:overworld");
    let area: HTMLElement | undefined = $state();
    let lastCommit = 0;

    let active = $derived(rules?.profiles.find(p => p.name === rules!.active) ?? null);
    let usedHere = $derived(rules ? rules.perDimension[dimension] ?? rules.active : "");

    function setting(name: string, group?: string): ModuleSetting | undefined {
        const values = group
            ? (config?.value.find(s => s.name === group)?.value as ModuleSetting[] | undefined)
            : config?.value;
        return values?.find(s => s.name === name);
    }

    function moduleValue<T>(name: string, group?: string): T | undefined {
        return setting(name, group)?.value as T | undefined;
    }

    /** Changes one Baritone module setting (or one inside [group]) and sends only that */
    async function setModuleValue(name: string, value: unknown, group?: string) {
        if (!config) return;
        const target = setting(name, group);
        if (!target) return;
        (target as { value: unknown }).value = value;
        const sent = group ? config.value.find(s => s.name === group)! : target;
        await setModuleSettings(MODULE, $state.snapshot(config) as ConfigurableSetting, $state.snapshot(sent) as ModuleSetting);
    }

    let saving: Promise<boolean> = Promise.resolve(true);

    /**
     * Saves the rules as they are when this save runs; on a refusal shows the reason and reloads.
     * Saves run one after another, so quick edits never arrive out of order.
     */
    function commit(): Promise<boolean> {
        lastCommit = Date.now();
        saving = saving.then(save, save);
        return saving;
    }

    async function save(): Promise<boolean> {
        if (!rules) return false;
        lastCommit = Date.now();
        const result = await putRules($state.snapshot(rules) as RulesState);
        if (!result.ok) {
            show(result.error ?? "The rules were refused", true);
            rules = await getRules() ?? rules;
        }
        return result.ok;
    }

    function editing(): boolean {
        const focused = document.activeElement;
        return !!focused && !!area?.contains(focused) && ["INPUT", "SELECT", "TEXTAREA"].includes(focused.tagName);
    }

    async function refresh() {
        // Changes from the game (marked zones, leaves) show up; never while the user edits
        if (!editing() && Date.now() - lastCommit > 2000) rules = await getRules() ?? rules;
        rating = (await getZones())?.rating ?? null;
        dimension = (await getAwareness())?.dimension ?? dimension;
    }

    async function reload() {
        rules = await getRules() ?? rules;
    }

    async function clearDismissed() {
        if (!rules) return;
        rules.dismissed = [];
        if (await commit()) show("Dismissed zones will be proposed again");
    }

    async function switchProfile(name: string) {
        if (!rules) return;
        rules.active = name;
        if (await commit()) show(`Profile: ${name}`);
    }

    async function toggleHere(on: boolean) {
        if (!rules) return;
        if (on) rules.perDimension[dimension] = rules.active; else delete rules.perDimension[dimension];
        await commit();
    }

    onMount(() => {
        getModuleSettings(MODULE).then(c => config = c);
        refresh();
        const poll = setInterval(refresh, 3000);
        return () => clearInterval(poll);
    });
</script>

<section class="card rules" bind:this={area}>
    <div class="top">
        <h3>Rules</h3>
        {#if rules}
            <label class="field">
                <span>Profile</span>
                <select data-parity="profile" data-test="profile" value={rules.active}
                        onchange={(e) => switchProfile(e.currentTarget.value)}>
                    {#each rules.profiles as p (p.name)}
                        <option value={p.name}>{p.name}</option>
                    {/each}
                </select>
            </label>
            <label class="check" title="Use this profile whenever you are in this dimension">
                <input type="checkbox" checked={rules.perDimension[dimension] === rules.active}
                       onchange={(e) => toggleHere(e.currentTarget.checked)}/>
                <span>in {DIMENSIONS[dimension] ?? dimension}</span>
            </label>
            {#if usedHere !== rules.active}
                <span class="note">{DIMENSIONS[dimension] ?? dimension} uses {usedHere}</span>
            {/if}
        {/if}
        {#if config}
            <label class="field planning" title="How hard rules work: danger detail, evaluation radius and search time. Higher is safer and slower.">
                <span>Planning {moduleValue<number>("Planning")} · {PLANNING_LABELS[moduleValue<number>("Planning") ?? 3]}</span>
                <input type="range" min="1" max="5" step="1" data-test="planning" value={moduleValue<number>("Planning")}
                       onchange={(e) => setModuleValue("Planning", Number(e.currentTarget.value))}/>
            </label>
            <label class="check safe" title="With Safe mode on, danger makes the client leave the server and show why">
                <input type="checkbox" data-parity="safemode" data-test="safemode" checked={moduleValue<boolean>("SafeMode")}
                       onchange={(e) => setModuleValue("SafeMode", e.currentTarget.checked)}/>
                <span>Safe mode</span>
            </label>
        {/if}
        <div class="spacer"></div>
        <span class="rating" class:good={rating !== null && rating >= 75} class:bad={rating !== null && rating < 40}
              title="Safety rating of the last evaluation">
            {rating === null ? "Not evaluated" : `Safety ${rating}/100`}
        </span>
    </div>

    <nav class="tabs">
        {#each tabs as t (t.id)}
            <button class:selected={tab === t.id} data-test="tab-{t.id}" onclick={() => tab = t.id}>{t.label}</button>
        {/each}
    </nav>

    <div class="body">
        {#if !rules || !active}
            <p class="muted">Loading the rules…</p>
        {:else if tab === "profiles"}
            <ProfilesTab bind:rules {commit} {show}/>
        {:else if tab === "zones"}
            <ZonesTab profile={active} {dimension} {commit} {reload} {show}/>
        {:else if tab === "evaluate"}
            <EvaluateTab {reload} {show} dismissedCount={rules.dismissed.length} {clearDismissed}/>
        {:else if tab === "blocks"}
            <BlocksTab profile={active} {commit}/>
        {:else if tab === "avoidance"}
            <AvoidanceTab profile={active} {commit}/>
        {:else if tab === "triggers"}
            <TriggersTab profile={active} profiles={rules.profiles.map(p => p.name)} {commit} {show}/>
        {:else if tab === "links"}
            <LinksTab {moduleValue} {setModuleValue}/>
        {:else if tab === "leaves"}
            <LeaveLogTab log={rules.leaveLog}/>
        {/if}
    </div>
</section>

<style lang="scss">
  .rules { margin-top: 14px; }

  .top {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 16px;
    margin-bottom: 12px;

    h3 { margin: 0 4px 0 0; }
    .spacer { flex: 1; }
  }

  .field {
    display: flex;
    align-items: center;
    gap: 8px;

    span { color: rgba(255, 255, 255, 0.6); font-size: 12px; white-space: nowrap; }
  }

  .planning input { width: 120px; accent-color: var(--accent-color, #8641d9); }

  .check {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12px;
    color: rgba(255, 255, 255, 0.75);

    input { accent-color: var(--accent-color, #8641d9); }
  }

  .safe { font-weight: 600; color: #fff; }
  .note { font-size: 12px; color: #fbbf24; }

  .rating {
    font-size: 12px;
    padding: 4px 10px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.08);

    &.good { background: rgba(16, 185, 129, 0.25); }
    &.bad { background: rgba(239, 68, 68, 0.3); }
  }

  .tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
    padding-bottom: 8px;
    margin-bottom: 12px;

    button { background: transparent; border-color: transparent; padding: 6px 10px; color: rgba(255, 255, 255, 0.7); }
    button:hover { background: rgba(255, 255, 255, 0.06); color: #fff; }
    button.selected { background: rgba(255, 255, 255, 0.12); border-color: rgba(255, 255, 255, 0.14); color: #fff; }
  }

  .body { min-height: 160px; }
  .muted { color: rgba(255, 255, 255, 0.55); }

  /* Shared by the tabs */
  .rules :global(select) {
    font-family: inherit;
    font-size: 13px;
    color: #fff;
    background: rgba(0, 0, 0, 0.35);
    border: 1px solid rgba(255, 255, 255, 0.12);
    border-radius: 6px;
    padding: 6px 8px;
  }

  .rules :global(select option) { background: #1b1d26; }
  .rules :global(input[type="checkbox"]) { accent-color: var(--accent-color, #8641d9); }
  .rules :global(.row) { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
  .rules :global(.hint) { font-size: 12px; color: rgba(255, 255, 255, 0.55); margin: 0 0 10px; }
  .rules :global(.list-item) {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 7px 9px;
    border-radius: 6px;
    background: rgba(255, 255, 255, 0.04);
    margin-bottom: 6px;
  }
  .rules :global(.badge) {
    font-size: 11px;
    padding: 1px 6px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.1);
    color: rgba(255, 255, 255, 0.75);
  }
  .rules :global(.badge.high) { background: rgba(239, 68, 68, 0.4); color: #fff; }
  .rules :global(.badge.medium) { background: rgba(245, 158, 11, 0.4); color: #fff; }
  .rules :global(.badge.low) { background: rgba(134, 65, 217, 0.42); color: #fff; }
  .rules :global(input.small) { width: 64px; }
  .rules :global(.grow) { flex: 1; min-width: 0; }
  .rules :global(.columns) { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
  .rules :global(h4) { margin: 4px 0 8px; font-size: 13px; }
</style>
