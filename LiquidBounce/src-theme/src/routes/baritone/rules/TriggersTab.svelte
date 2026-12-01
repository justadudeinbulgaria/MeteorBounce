<script lang="ts">
    import {onMount} from "svelte";
    import {CONDITIONS, create, type Fired, getRecentFirings, type Profile, testRules, type Trigger} from "../../../integration/baritoneRules";
    import ConditionEditor from "./ConditionEditor.svelte";
    import ActionList from "./ActionList.svelte";

    interface Props {
        profile: Profile;
        profiles: string[];
        commit: () => Promise<boolean>;
        show: (text: string, error?: boolean) => void;
    }

    let {profile, profiles, commit, show}: Props = $props();

    let open = $state<string | null>(null);
    let tested = $state<Fired[] | null>(null);
    let recent = $state<Fired[]>([]);

    function changed() {
        commit();
    }

    async function addTrigger() {
        let n = 1;
        while (profile.rules.triggers.some(t => t.name === `New trigger ${n}`)) n++;
        const trigger: Trigger = {
            name: `New trigger ${n}`, condition: create(CONDITIONS, "healthAtMost"), actions: [{type: "notify"}],
            enabled: true, cooldownMs: 5000, builtIn: false,
        };
        profile.rules.triggers.push(trigger);
        open = trigger.name;
        await commit();
    }

    async function rename(trigger: Trigger, name: string) {
        const next = name.trim();
        if (!next || profile.rules.triggers.some(t => t !== trigger && t.name === next)) {
            show("Trigger names must be unique and not empty", true);
            return;
        }
        if (open === trigger.name) open = next;
        trigger.name = next;
        await commit();
    }

    async function runTest() {
        tested = await testRules();
    }

    onMount(() => {
        const refresh = async () => recent = await getRecentFirings();
        refresh();
        const poll = setInterval(refresh, 3000);
        return () => clearInterval(poll);
    });
</script>

<div class="row head">
    <p class="hint grow">Triggers fire when their conditions become true (then wait out their cooldown) and run their actions in order.
        With Safe mode off, built-in triggers notify instead of leaving.</p>
    <button data-parity="rules test" data-test="test-now" onclick={runTest}>Test now</button>
    <button class="primary" data-test="trigger-add" onclick={addTrigger}>New trigger</button>
</div>

{#if tested}
    <div class="tested" data-test="tested">
        {#if tested.length === 0}
            <span class="hint">No trigger of {profile.name} would fire now.</span>
        {/if}
        {#each tested as f (f.trigger)}
            <div><strong>{f.trigger}</strong> would fire: {f.why} → {f.actions.join(", ")}</div>
        {/each}
    </div>
{/if}

{#each profile.rules.triggers as trigger (trigger.name)}
    <div class="trigger" class:off={!trigger.enabled} data-test="trigger-{trigger.name}">
        <div class="row">
            <input type="checkbox" title="On" bind:checked={trigger.enabled} onchange={changed}/>
            <button class="expand" onclick={() => open = open === trigger.name ? null : trigger.name}>{open === trigger.name ? "▾" : "▸"}</button>
            {#if open === trigger.name && !(trigger.builtIn && profile.builtIn)}
                <input class="grow" value={trigger.name} onchange={(e) => rename(trigger, e.currentTarget.value)}/>
            {:else}
                <strong class="grow">{trigger.name}</strong>
            {/if}
            {#if trigger.builtIn}<span class="badge">built-in</span>{/if}
            <label class="row cooldown" title="Time before it can fire again">wait
                <input class="small" type="number" min="0" value={trigger.cooldownMs / 1000}
                       onchange={(e) => { trigger.cooldownMs = Math.round(Number(e.currentTarget.value) * 1000); changed(); }}/> s
            </label>
            {#if !(trigger.builtIn && profile.builtIn)}
                <button class="danger" title="Delete" onclick={async () => { profile.rules.triggers = profile.rules.triggers.filter(t => t !== trigger); await commit(); }}>✕</button>
            {/if}
        </div>
        {#if open === trigger.name}
            <div class="detail">
                <h4>When</h4>
                <ConditionEditor condition={trigger.condition} {profiles} {changed}
                                 set={(next) => { trigger.condition = next; changed(); }}/>
                <h4>Then</h4>
                <ActionList actions={trigger.actions} {profiles} {changed}/>
            </div>
        {/if}
    </div>
{/each}

{#if recent.length > 0}
    <h4>Fired lately</h4>
    {#each recent as f, i (i)}
        <div class="hint"><strong>{f.trigger}</strong>: {f.why} → {f.actions.join(", ")}</div>
    {/each}
{/if}

<style lang="scss">
  .head { align-items: flex-start; }

  .tested {
    padding: 8px 10px;
    margin: 8px 0;
    border-radius: 6px;
    background: rgba(134, 65, 217, 0.18);
    font-size: 12px;
  }

  .trigger {
    padding: 6px 9px;
    border-radius: 6px;
    background: rgba(255, 255, 255, 0.04);
    margin-bottom: 6px;

    &.off { opacity: 0.55; }
  }

  .expand { padding: 2px 7px; background: transparent; border-color: transparent; }
  .cooldown { gap: 4px; font-size: 12px; color: rgba(255, 255, 255, 0.6); }
  .detail { padding: 4px 0 4px 28px; }
</style>
