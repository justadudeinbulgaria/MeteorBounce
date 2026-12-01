<script lang="ts">
    import type {Action, Profile, RulesState} from "../../../integration/baritoneRules";

    interface Props {
        rules: RulesState;
        commit: () => Promise<boolean>;
        show: (text: string, error?: boolean) => void;
    }

    let {rules = $bindable(), commit, show}: Props = $props();

    let renaming = $state<string | null>(null);
    let newName = $state("");
    let exported = $state<string | null>(null);
    let importText = $state("");

    /** Actions an imported profile could use against you: they wait for a yes */
    const RISKY = new Set(["runCommand", "toggleModule", "switchProfile"]);

    interface Risk { trigger: string, what: string }

    let pending = $state<{profile: Profile, risks: Risk[]} | null>(null);

    function what(a: Action): string {
        switch (a.type) {
            case "runCommand": return `runs "${a.command}"`;
            case "toggleModule": return `turns ${a.module} ${a.on ? "on" : "off"}`;
            default: return `switches to profile ${a.profile}`;
        }
    }

    function risksOf(profile: Profile): Risk[] {
        return (profile.rules.triggers ?? []).flatMap(t =>
            t.actions.filter(a => RISKY.has(a.type)).map(a => ({trigger: t.name, what: what(a)})));
    }

    function freeName(base: string): string {
        let name = base, n = 2;
        while (rules.profiles.some(p => p.name === name)) name = `${base} (${n++})`;
        return name;
    }

    async function copy(profile: Profile) {
        const copied: Profile = {...structuredClone($state.snapshot(profile)) as Profile, name: freeName(`${profile.name} copy`), builtIn: false};
        // Built-in triggers stay built-in in a copy, so Safe mode still decides whether they leave
        rules.profiles.push(copied);
        if (await commit()) show(`Copied to ${copied.name}`);
    }

    async function rename(profile: Profile) {
        const name = newName.trim();
        renaming = null;
        if (!name || name === profile.name) return;
        if (rules.profiles.some(p => p.name === name)) {
            show(`A profile called ${name} exists`, true);
            return;
        }
        const old = profile.name;
        profile.name = name;
        if (rules.active === old) rules.active = name;
        for (const [dim, used] of Object.entries(rules.perDimension)) if (used === old) rules.perDimension[dim] = name;
        await commit();
    }

    async function remove(profile: Profile) {
        if (rules.active === profile.name) {
            show("Switch to another profile before deleting this one", true);
            return;
        }
        rules.profiles = rules.profiles.filter(p => p !== profile);
        for (const [dim, used] of Object.entries(rules.perDimension)) if (used === profile.name) delete rules.perDimension[dim];
        if (await commit()) show(`Deleted ${profile.name}`);
    }

    async function importProfile() {
        let profile: Profile;
        try {
            profile = JSON.parse(importText);
        } catch (e) {
            show(`Not valid JSON: ${e}`, true);
            return;
        }
        if (!profile?.name || !profile.rules) {
            show("That is not a profile (it needs a name and rules)", true);
            return;
        }
        const risks = risksOf(profile);
        if (risks.length > 0) {
            pending = {profile, risks};
            return;
        }
        await add(profile, false);
    }

    /** Adds [profile]; with [switchOff], triggers that run commands, toggle modules or switch profiles start off */
    async function add(profile: Profile, switchOff: boolean) {
        pending = null;
        profile.name = freeName(profile.name);
        profile.builtIn = false;
        if (switchOff) {
            for (const t of profile.rules.triggers ?? []) if (t.actions.some(a => RISKY.has(a.type))) t.enabled = false;
        }
        rules.profiles.push(profile);
        if (await commit()) {
            show(switchOff ? `Imported ${profile.name}; its command triggers are off until you switch them on` : `Imported ${profile.name}`);
            importText = "";
        }
    }
</script>

<p class="hint">A profile is a full set of rules. Built-in profiles can be edited and copied; copies can be renamed and deleted.</p>
{#each rules.profiles as profile (profile.name)}
    <div class="list-item" data-test="profile-{profile.name}">
        {#if renaming === profile.name}
            <input class="grow" bind:value={newName} onkeydown={(e) => e.key === "Enter" && rename(profile)}
                   onblur={() => rename(profile)}/>
        {:else}
            <span class="grow"><strong>{profile.name}</strong>
                {#if profile.builtIn}<span class="badge">built-in</span>{/if}
                {#if rules.active === profile.name}<span class="badge medium">active</span>{/if}
                <span class="hint inline">{profile.rules.zones.length} zones · {profile.rules.triggers.length} triggers</span>
            </span>
        {/if}
        {#if rules.active !== profile.name}
            <button onclick={async () => { rules.active = profile.name; if (await commit()) show(`Profile: ${profile.name}`); }}>Use</button>
        {/if}
        <button onclick={() => copy(profile)}>Copy</button>
        <button onclick={() => exported = JSON.stringify($state.snapshot(profile), null, 2)}>Export</button>
        {#if !profile.builtIn}
            <button onclick={() => { renaming = profile.name; newName = profile.name; }}>Rename</button>
            <button class="danger" onclick={() => remove(profile)}>Delete</button>
        {/if}
    </div>
{/each}

<div class="columns io">
    <div>
        <h4>Import</h4>
        <textarea rows="5" placeholder="Paste an exported profile" bind:value={importText} data-test="import"></textarea>
        {#if pending}
            <div class="confirm" data-test="import-confirm">
                <p>{pending.profile.name} has triggers that act for you:</p>
                <ul>
                    {#each pending.risks as risk}
                        <li><b>{risk.trigger}</b> {risk.what}</li>
                    {/each}
                </ul>
                <button class="primary" data-test="import-safe" onclick={() => add(pending!.profile, true)}>Import with those triggers off</button>
                <button data-test="import-as-is" onclick={() => add(pending!.profile, false)}>Import as they are</button>
                <button onclick={() => pending = null}>Cancel</button>
            </div>
        {:else}
            <button class="primary" disabled={!importText.trim()} onclick={importProfile}>Import</button>
        {/if}
    </div>
    <div>
        <h4>Export</h4>
        {#if exported}
            <textarea rows="5" readonly value={exported}></textarea>
            <button onclick={() => navigator.clipboard.writeText(exported ?? "").then(() => show("Copied"))}>Copy text</button>
        {:else}
            <p class="hint">Choose Export on a profile to see it as text you can share.</p>
        {/if}
    </div>
</div>

<style lang="scss">
  .io { margin-top: 12px; }

  .confirm {
    padding: 8px;
    border: 1px solid rgba(245, 158, 11, 0.5);
    border-radius: 6px;
    background: rgba(245, 158, 11, 0.08);

    p { margin: 0 0 4px; }
    ul { margin: 0 0 8px; padding-left: 18px; }
  }
  .inline { margin-left: 8px; }

  textarea {
    width: 100%;
    box-sizing: border-box;
    font-family: monospace;
    font-size: 11px;
    color: #fff;
    background: rgba(0, 0, 0, 0.35);
    border: 1px solid rgba(255, 255, 255, 0.12);
    border-radius: 6px;
    padding: 6px;
    margin-bottom: 6px;
    resize: vertical;
  }
</style>
