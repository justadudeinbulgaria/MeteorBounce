<script lang="ts">
    import {onMount} from "svelte";
    import {type Awareness, DIMENSIONS, getAwareness} from "../../../integration/baritoneRules";

    interface Props {
        moduleValue: <T>(name: string, group?: string) => T | undefined;
        setModuleValue: (name: string, value: unknown, group?: string) => Promise<void>;
    }

    let {moduleValue, setModuleValue}: Props = $props();

    const LINKS: { name: string, title: string, what: string }[] = [
        {name: "NoFall", title: "NoFall", what: "drop further instead of building stairs"},
        {name: "WaterWalk", title: "Water walk", what: "walk across water (and lava with its lava option)"},
        {name: "SafeWalk", title: "SafeWalk / Eagle", what: "edges are safe"},
        {name: "Step", title: "Step", what: "ledges cost as flat ground"},
        {name: "AutoTool", title: "AutoTool", what: "Baritone leaves tool switching to AutoTool"},
        {name: "FastBreak", title: "FastBreak", what: "dig through more readily"},
        {name: "PauseModules", title: "Scaffold, Flight, ElytraFly, Freecam", what: "off while Baritone works"},
        {name: "Eat", title: "SmartEat / AutoEat", what: "short pause while eating"},
        {name: "Nether", title: "Nether", what: "no water-bucket falls, lava costs twice"},
        {name: "Danger", title: "High danger", what: "no parkour, players avoided from further"},
        {name: "AutoLoad", title: "Auto load profile", what: "High load while the server is slow (Load profile: Auto)"},
    ];
    const GROUPS = [
        {name: "Zones", title: "Zones"}, {name: "BlockRules", title: "Block rules"},
        {name: "AvoidPlayers", title: "Avoid players"}, {name: "AvoidMobs", title: "Avoid mobs"},
        {name: "Triggers", title: "Triggers"}, {name: "AutoEvaluate", title: "Evaluate while working"},
        {name: "ShowZones", title: "Show zones in the world"},
    ];

    let awareness = $state<Awareness | null>(null);

    onMount(() => {
        const refresh = async () => awareness = await getAwareness() ?? awareness;
        refresh();
        const poll = setInterval(refresh, 2000);
        return () => clearInterval(poll);
    });
</script>

<div class="columns">
    <div>
        <h4>Module links</h4>
        <p class="hint">What your modules and situation may change in Baritone. While a link applies it keeps its values; a value you change by hand meanwhile is what you get back when the link stops.</p>
        {#each LINKS as link (link.name)}
            <label class="row link">
                <input type="checkbox" data-test="link-{link.name}" checked={moduleValue<boolean>(link.name, "ModuleLinks") ?? true}
                       onchange={(e) => setModuleValue(link.name, e.currentTarget.checked, "ModuleLinks")}/>
                <span><strong>{link.title}</strong> — {link.what}</span>
            </label>
        {/each}
        <h4>Rule groups</h4>
        <div class="groups">
            {#each GROUPS as g (g.name)}
                <label class="row link">
                    <input type="checkbox" checked={moduleValue<boolean>(g.name) ?? true}
                           onchange={(e) => setModuleValue(g.name, e.currentTarget.checked)}/>
                    <span>{g.title}</span>
                </label>
            {/each}
        </div>
    </div>
    <div>
        <h4>Changed in Baritone now</h4>
        {#if awareness}
            <p class="hint">{DIMENSIONS[awareness.dimension] ?? awareness.dimension}{awareness.highDanger ? " · high danger" : ""}{awareness.lowTps ? " · server slow" : ""}{awareness.autoHighLoad ? " · High load on (Auto)" : ""}</p>
            {#if awareness.adjustments.length === 0}
                <p class="hint">Nothing: no linked module is on.</p>
            {/if}
            {#each awareness.adjustments as a (a.setting)}
                <div class="list-item" data-test="adjustment-{a.setting}">
                    <span class="grow"><code>{a.setting}</code> = <strong>{a.value}</strong><br/><span class="hint">{a.because}</span></span>
                </div>
            {/each}
            {#if awareness.suspended.length > 0}
                <p class="hint">Off while Baritone works: {awareness.suspended.join(", ")}</p>
            {/if}
        {:else}
            <p class="hint">Loading…</p>
        {/if}
    </div>
</div>

<style lang="scss">
  label.link { margin-bottom: 6px; font-size: 13px; align-items: flex-start; flex-wrap: nowrap; }
  label.link input { margin-top: 2px; flex-shrink: 0; }
  label.link span { flex: 1; min-width: 0; }
  .groups { display: grid; grid-template-columns: 1fr 1fr; }
  code { font-size: 12px; color: #a7f3d0; }
</style>
