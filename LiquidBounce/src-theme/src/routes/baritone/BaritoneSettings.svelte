<script lang="ts">
    import {onMount} from "svelte";
    import type {ConfigurableSetting, ModuleSetting} from "../../integration/types";
    import {getModuleSettings, setModuleSettings} from "../../integration/rest";
    import GenericSetting from "../clickgui/setting/common/GenericSetting.svelte";
    import {baritoneCommand, searchSettings, type BaritoneSettingValue} from "../../integration/baritone";

    const MODULE = "Baritone";
    const path = `baritone.${MODULE}`;

    let configurable = $state<ConfigurableSetting | null>(null);

    /** Sends only the changed setting: the rest of this snapshot may be older than the Rules card's changes */
    async function save(setting: ModuleSetting) {
        if (configurable) await setModuleSettings(MODULE, $state.snapshot(configurable) as ConfigurableSetting, $state.snapshot(setting) as ModuleSetting);
    }

    onMount(async () => {
        configurable = await getModuleSettings(MODULE);
    });

    function groupBoolean(groupName: string, settingName: string, fallback: boolean): boolean {
        const group = configurable?.value.find(s => s.name === groupName);
        if (!group || !Array.isArray(group.value)) return fallback;
        const inner = (group.value as ModuleSetting[]).find(s => s.name === settingName);
        return typeof inner?.value === "boolean" ? inner.value : fallback;
    }

    let tungstenEnabled = $derived(groupBoolean("Tungsten", "Enabled", true));
    let throttleEnabled = $derived(groupBoolean("ComputeBoost", "ThrottleRenderForSpeed", true));

    async function runTungsten(sub: string) {
        const answer = await baritoneCommand(`tungsten ${sub}`);
        result = answer?.success
            ? {text: `tungsten ${sub} applied`, error: false}
            : {text: answer?.error ?? "The client did not answer", error: true};
        configurable = await getModuleSettings(MODULE);
    }

    // Any Baritone setting, the same as .b set <name> <value>
    let query = $state("");
    let found = $state<BaritoneSettingValue[]>([]);
    let edits = $state<Record<string, string>>({});
    let result = $state<{ text: string, error: boolean } | null>(null);
    let searchTimer: ReturnType<typeof setTimeout> | undefined;

    function search() {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(async () => {
            found = query.trim() ? await searchSettings(query.trim()) : [];
            edits = Object.fromEntries(found.map(f => [f.name, f.value ?? ""]));
        }, 150);
    }

    async function setAny(name: string) {
        const answer = await baritoneCommand(`set ${name} ${edits[name]}`);
        result = answer?.success
            ? {text: `${name} set`, error: false}
            : {text: answer?.error ?? "The client did not answer", error: true};
        found = await searchSettings(query.trim());
    }
</script>

<section class="card settings">
    <h3>Settings</h3>
    <p class="hint">Baritone keeps these in baritone/settings.txt; every other setting is available with .b set.</p>
    <div class="tungsten-box" data-parity="tungsten">
        <div class="tungsten-row">
            <span class="tungsten-title">Tungsten 1.21.11 Physics &amp; MPPI</span>
            <button class:primary={tungstenEnabled} onclick={() => runTungsten(tungstenEnabled ? "off" : "on")}>
                {tungstenEnabled ? "Engine: ON" : "Engine: OFF"}
            </button>
            <button class:primary={throttleEnabled} data-parity="tungsten boost" onclick={() => runTungsten("boost")}>
                {throttleEnabled ? "Boost: 30 FPS" : "Boost: OFF"}
            </button>
            <button data-parity="tungsten status" onclick={() => runTungsten("status")}>Status</button>
        </div>
        {#if !throttleEnabled}
            <div class="boost-warn">
                ⚠ Visual performance throttling is disabled — full FPS is kept, but physics rollout &amp; pathfinding speed will likely degrade under render load.
            </div>
        {/if}
    </div>
    <div class="any">
        <input placeholder="Any Baritone setting…" bind:value={query} oninput={search} data-parity="set"/>
        {#if result}<span class="result" class:error={result.error}>{result.text}</span>{/if}
        {#each found as f (f.name)}
            <div class="any-row">
                <span class="name" title={f.name}>{f.name}</span>
                <input bind:value={edits[f.name]} onkeydown={(e) => e.key === "Enter" && setAny(f.name)}/>
                <button disabled={edits[f.name] === (f.value ?? "")} onclick={() => setAny(f.name)}>Set</button>
            </div>
        {/each}
    </div>
    {#if configurable}
        <div class="list">
            {#each configurable.value as setting, i (setting.name)}
                {#if setting.name !== "Bind" && setting.name !== "Hidden"}
                    <GenericSetting {path} bind:setting={configurable.value[i]} on:change={() => configurable && save(configurable.value[i])}/>
                {/if}
            {/each}
        </div>
    {/if}
</section>

<style lang="scss">
  .hint {
    font-size: 12px;
    color: rgba(255, 255, 255, 0.55);
    margin: -6px 0 10px;
  }

  .tungsten-box {
    margin-bottom: 12px;
    padding: 8px 10px;
    border-radius: 7px;
    background: rgba(16, 185, 129, 0.08);
    border: 1px solid rgba(16, 185, 129, 0.22);
  }
  .tungsten-row {
    display: flex;
    gap: 6px;
    align-items: center;
    flex-wrap: wrap;
  }
  .tungsten-title {
    flex: 1 1 auto;
    font-size: 12px;
    font-weight: 600;
    color: #a7f3d0;
  }
  .boost-warn {
    margin-top: 7px;
    padding: 6px 8px;
    border-radius: 5px;
    font-size: 11.5px;
    line-height: 1.35;
    background: rgba(245, 158, 11, 0.16);
    border: 1px solid rgba(245, 158, 11, 0.42);
    color: #fde68a;
  }

  .any { margin-bottom: 12px; }
  .any > input { width: 100%; box-sizing: border-box; }
  .any-row { display: flex; gap: 6px; align-items: center; margin-top: 6px; }
  .any-row .name { flex: 0 0 44%; font-size: 12px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .any-row input { flex: 1; min-width: 0; }
  .result { display: block; font-size: 12px; margin-top: 4px; color: #6ee7b7; }
  .result.error { color: #fca5a5; }

  .list {
    max-height: 330px;
    overflow-y: auto;
    padding-right: 4px;
  }
</style>
