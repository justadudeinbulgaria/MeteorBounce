<script lang="ts">
    import {onMount, untrack} from "svelte";
    import {description} from "../clickgui_store";
    import WindowPanel from "./WindowPanel.svelte";
    import ScaledClickGuiContent from "../ScaledClickGuiContent.svelte";
    import Switch from "../setting/common/Switch.svelte";
    import GenericSetting from "../setting/common/GenericSetting.svelte";
    import SmartFeatureRow from "./smart/SmartFeatureRow.svelte";
    import SmartActionList from "./smart/SmartActionList.svelte";
    import type {ConfigurableSetting, ModuleSetting} from "../../../integration/types";
    import {getModuleSettings, setModuleSettings} from "../../../integration/rest";
    import {listen, socketOpen} from "../../../integration/ws";
    import {
        getSmartAutomation,
        groupSmartFeatures,
        heldBackNote,
        putSmartAutomation,
        smartWord,
        type SmartAutomationState,
        type SmartAutomationUpdate,
        type SmartFeatureView
    } from "../../../integration/smart";
    import {trackUiTask} from "../../../components/lester_activity_store";

    const MODULE = "SmartAutomation";
    const PAUSE_BIND = "PauseAutomation";
    // Shown while the master is off: the safe rows below still work, as each module's own setting.
    // The unsafe ones are locked by the client (feature.locked), since no Unsafe gate stands before them
    const MASTER_OFF_NOTICE = "Master switch is off: safe helper switches still work right away on their own " +
        "modules (without the pause key). Riskier switches that can hurt you or flag an anti-cheat stay locked " +
        "until you turn Master on — anything already on can still be switched off.";

    let view = $state<SmartAutomationState | null>(null);
    let loaded = $state(false);

    // The header switches flip at once; the client's answer has the last word, also when it refused
    let master = $state(false);
    let allowUnsafe = $state(false);
    let showActions = $state(false);
    let paused = $state(false);

    // Each follows its value, not the state object: an update that leaves a switch alone must not
    // undo a click whose answer is still on its way
    const viewMaster = $derived(view?.master ?? false);
    const viewAllowUnsafe = $derived(view?.allowUnsafe ?? false);
    const viewShowActions = $derived(view?.showActions ?? false);
    const viewPaused = $derived(view?.paused ?? false);
    $effect.pre(() => {
        master = viewMaster;
    });
    $effect.pre(() => {
        allowUnsafe = viewAllowUnsafe;
    });
    $effect.pre(() => {
        showActions = viewShowActions;
    });
    $effect.pre(() => {
        paused = viewPaused;
    });

    function show(next: SmartAutomationState | null) {
        if (next) view = next;
    }

    async function send(update: SmartAutomationUpdate) {
        // A refused or unanswered update leaves the client as it was: show what it has
        const next = await trackUiTask(
            "SYNCING SMART",
            async () => (await putSmartAutomation(update)) ?? (await getSmartAutomation()),
            "SMART SYNCED",
            "terminal",
        );
        show(next);
        master = viewMaster;
        allowUnsafe = viewAllowUnsafe;
        showActions = viewShowActions;
        paused = viewPaused;
    }

    // Both send the value the control shows now, not the opposite of the last state received:
    // a second click before the first answer must not repeat the first
    const toggleFeature = (feature: SmartFeatureView, on: boolean) => send({features: {[feature.id]: on}});

    function togglePause() {
        paused = !paused;
        return send({paused});
    }

    onMount(() => {
        const refresh = async () => {
            show(await getSmartAutomation());
            loaded = true;
        };
        refresh();
        // The smartAutomation event carries every change, so nothing is asked while the socket is up:
        // the ClickGUI page is kept alive when closed and must not keep asking. Polling covers a
        // dropped socket, and one more request after it is back catches what was missed meanwhile
        let missed = false;
        const poll = setInterval(() => {
            const open = socketOpen();
            if (open && !missed) return;
            missed = !open;
            refresh();
        }, 2000);
        return () => {
            clearInterval(poll);
            // The key setting shows its description on hover; leaving by keyboard must not keep it
            description.set(null);
        };
    });

    listen("smartAutomation", (e) => show(e.state));

    const groups = $derived(groupSmartFeatures(view?.features ?? []));

    // The pause key is a setting of the module; only that one value is shown and saved here
    let settings = $state<ConfigurableSetting | null>(null);
    let bindVersion = $state(0);
    const bindIndex = $derived(settings?.value.findIndex(s => s.name === PAUSE_BIND) ?? -1);

    const bindOf = (configurable: ConfigurableSetting | null) =>
        JSON.stringify(configurable?.value.find(s => s.name === PAUSE_BIND)?.value ?? null);

    async function loadBind() {
        const fresh = await getModuleSettings(MODULE);
        // The same bind as shown (this tab just saved it) is left alone, so the control is not rebuilt
        if (settings && bindOf(fresh) === bindOf(settings)) return;
        settings = fresh;
        bindVersion++;
    }

    async function saveBind() {
        if (!settings || bindIndex < 0) return;
        await trackUiTask(
            "SAVING BIND",
            () => setModuleSettings(
                MODULE,
                $state.snapshot(settings) as ConfigurableSetting,
                $state.snapshot(settings!.value[bindIndex]) as ModuleSetting
            ),
            "BIND SAVED",
            "terminal",
        );
    }

    // Loaded once the client answers, and again when the key was changed somewhere else
    const pauseKey = $derived(view?.pauseKey);
    $effect(() => {
        if (pauseKey === undefined) return;
        untrack(() => {
            loadBind().catch(() => {});
        });
    });
</script>

<ScaledClickGuiContent>
    <WindowPanel title="Smart Automation" icon="player">
        {#if view}
            <div class="smart">
                <div class="left">
                    <div class="header">
                        <div class="switches">
                            <div class="master">
                                <Switch name="Smart Automation" bind:value={master}
                                        on:change={() => send({master})}/>
                            </div>
                            <div class="unsafe">
                                <Switch name="Allow Unsafe" bind:value={allowUnsafe}
                                        on:change={() => send({allowUnsafe})}/>
                                <p class="hint">Unsafe features can hurt you or get you flagged by servers.</p>
                            </div>
                            <div>
                                <Switch name="Show Actions" bind:value={showActions}
                                        on:change={() => send({showActions})}/>
                            </div>
                        </div>

                        <div class="pause">
                            <button
                                    class="pause-button"
                                    class:paused
                                    disabled={!view.master}
                                    onclick={togglePause}
                                    type="button"
                            >
                                {paused ? "Automation paused" : "Pause automation"}
                            </button>
                            {#if settings && bindIndex >= 0}
                                {#key bindVersion}
                                    <div class="bind">
                                        <GenericSetting
                                                path="smart.{MODULE}"
                                                bind:setting={settings.value[bindIndex]}
                                                on:change={saveBind}
                                        />
                                    </div>
                                {/key}
                            {/if}
                        </div>
                    </div>

                    <div class="status">
                        <span class="chip">Activity: <strong>{smartWord(view.activity)}</strong></span>
                        <span class="chip danger-{view.danger.toLowerCase()}">
                            Danger: <strong>{smartWord(view.danger)}</strong>
                        </span>
                        <span class="hint">Turn on the Smart card in the HUD editor to see this in game.</span>
                    </div>

                    {#if !view.master}
                        <p class="hint">{MASTER_OFF_NOTICE}</p>
                    {/if}

                    {#each groups as group (group.kind)}
                        <section class="group">
                            <h4>{group.title}</h4>
                            <div class="rows">
                                {#each group.features as feature (feature.id)}
                                    <SmartFeatureRow
                                            {feature}
                                            note={heldBackNote(feature, view.heldBack)}
                                            onToggle={toggleFeature}
                                    />
                                {/each}
                            </div>
                        </section>
                    {/each}
                </div>

                <div class="right">
                    <SmartActionList actions={view.actions}/>
                </div>
            </div>
        {:else if loaded}
            <p class="hint">The client did not answer.</p>
        {/if}
    </WindowPanel>
</ScaledClickGuiContent>

<style lang="scss">
  .smart {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 270px;
    column-gap: 18px;
    align-items: start;
    color: var(--clickgui-text-color);
  }

  .left {
    display: flex;
    flex-direction: column;
    gap: 12px;
    min-width: 0;
  }

  .right {
    position: sticky;
    top: 0;
  }

  .header {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 220px;
    column-gap: 16px;
    padding: 12px 14px;
    border-radius: 8px;
    background-color: var(--accent-subtle-background-color);
    border: 1px solid rgba(255, 255, 255, 0.07);
  }

  .switches {
    display: flex;
    flex-direction: column;
    gap: 9px;
    min-width: 0;
  }

  .master :global(.name) {
    font-size: 14px;
    font-weight: 600;
  }

  .hint {
    margin: 0;
    font-size: 11.5px;
    line-height: 1.35;
    color: var(--clickgui-text-dimmed-color);
  }

  .unsafe .hint {
    margin: 3px 0 0 29px;
  }

  .pause {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .pause-button {
    padding: 7px 10px;
    border-radius: 5px;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background-color: rgba(255, 255, 255, 0.05);
    color: var(--clickgui-text-color);
    font-family: "Inter", sans-serif;
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;

    &:hover:not(:disabled) {
      background-color: rgba(255, 255, 255, 0.1);
    }

    &.paused {
      color: #fde68a;
      background-color: rgba(245, 158, 11, 0.16);
      border-color: rgba(245, 158, 11, 0.42);
    }

    &:disabled {
      opacity: 0.45;
      cursor: default;
    }
  }

  .status {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
  }

  .chip {
    padding: 3px 10px;
    border-radius: 999px;
    font-size: 11.5px;
    white-space: nowrap;
    background-color: rgba(255, 255, 255, 0.06);
    border: 1px solid rgba(255, 255, 255, 0.08);

    &.danger-elevated {
      color: #fde68a;
      border-color: rgba(245, 158, 11, 0.42);
    }

    &.danger-critical {
      color: #fca5a5;
      border-color: rgba(239, 68, 68, 0.45);
    }
  }

  .status .hint {
    flex: 1 1 220px;
  }

  .group h4 {
    margin: 0 0 6px;
    font-size: 12px;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: var(--clickgui-text-dimmed-color);
  }

  .rows {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
</style>
