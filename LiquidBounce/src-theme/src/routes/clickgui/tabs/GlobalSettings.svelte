<script lang="ts">
    import {onMount} from "svelte";
    import type {
        CompanionModsSnapshot,
        ConfigurableSetting as ConfigurableSettingData,
    } from "../../../integration/types";
    import {
        getCompanionMods,
        getGlobalSettings,
        openScreen,
        setGlobalSettings,
    } from "../../../integration/rest";
    import ConfigurableSetting from "../setting/ConfigurableSetting.svelte";
    import WindowPanel from "./WindowPanel.svelte";
    import McpControlCard from "./McpControlCard.svelte";
    import ViaFabricPlusCard from "./ViaFabricPlusCard.svelte";
    import ScriptsCard from "./ScriptsCard.svelte";
    import SplitClientCard from "./SplitClientCard.svelte";
    import ScaledClickGuiContent from "../ScaledClickGuiContent.svelte";
    import { interconnectFamilies } from "../clickgui_store";
    import { trackUiTask } from "../../../components/lester_activity_store";

    let globalSettings = $state<ConfigurableSettingData | null>(null);
    let companionSnapshot = $state<CompanionModsSnapshot | null>(null);

    const companionUpdateCount = $derived.by(() => {
        if (!companionSnapshot) return 0;
        return companionSnapshot.managedMods.filter((m) => m.updateAvailable).length;
    });

    const companionStatusWarn = $derived(
        Boolean(companionSnapshot && (companionSnapshot.restartRequired || companionUpdateCount > 0))
    );

    const companionStatusBadge = $derived.by(() => {
        if (!companionSnapshot) return "MODS";
        if (companionSnapshot.restartRequired) return "RESTART REQUIRED";
        if (companionUpdateCount > 0) return `${companionUpdateCount} UPDATE${companionUpdateCount === 1 ? "" : "S"}`;
        return `${companionSnapshot.managedMods.length} MANAGED`;
    });

    async function fetchGlobalSettings() {
        globalSettings = await getGlobalSettings();
    }

    async function updateGlobalSettings() {
        if (!globalSettings) return;

        await trackUiTask("SAVING SETTINGS", async () => {
            await setGlobalSettings($state.snapshot(globalSettings!));
            await fetchGlobalSettings();
        }, "SETTINGS SAVED");
    }

    onMount(() => {
        let destroyed = false;
        fetchGlobalSettings();
        getCompanionMods()
            .then((data) => {
                if (!destroyed) companionSnapshot = data;
            })
            .catch(() => {
                // Keep default badge when offline or interop unavailable
            });
        return () => {
            destroyed = true;
        };
    });
</script>

<ScaledClickGuiContent>
    <WindowPanel title="Global Settings" icon="client">
        <div class="interconnect-banner">
            <div class="banner-left">
                <span class="bolt">LINK</span>
                <div class="banner-info">
                    <span class="banner-title">Multi-Engine Interconnect Available</span>
                    <span class="banner-desc">
                        Deploy and synchronize {$interconnectFamilies.length} module families across LiquidBounce, Meteor, and Wurst via the <strong>Interconnect Hub</strong> tab.
                    </span>
                </div>
            </div>
            <span class="banner-badge">{$interconnectFamilies.length} FAMILIES</span>
        </div>

        <div class="companion-banner">
            <div class="banner-left">
                <span class="companion-pill" class:warn={companionStatusWarn}>{companionStatusBadge}</span>
                <div class="banner-info">
                    <span class="banner-title">Companion Fabric Mods</span>
                    <span class="banner-desc">
                        Install tested {companionSnapshot?.mcVersion ?? "26.2"} Fabric mods (Sodium, ViaFabricPlus, Lithium, ExploitPreventer), search Modrinth, or view active integrations.
                    </span>
                </div>
            </div>
            <button
                type="button"
                class="companion-open-btn"
                onclick={() => openScreen("companion_mods")}
            >
                Open Mod Manager
            </button>
        </div>

        <McpControlCard/>
        <ViaFabricPlusCard/>
        <ScriptsCard/>
        <SplitClientCard/>

        <div class="settings-grid">
            {#if globalSettings}
                {#each globalSettings.value as _, i (globalSettings.value[i].name)}
                    {#if globalSettings.value[i].valueType === "CONFIGURABLE" ||
                    globalSettings.value[i].valueType === "TOGGLEABLE"}
                        <div class="setting-item">
                            <ConfigurableSetting
                                    path="clickgui.global"
                                    bind:setting={globalSettings.value[i]}
                                    hideExpandControl={true}
                                    on:change={updateGlobalSettings}
                            />
                        </div>
                    {/if}
                {/each}
            {/if}
        </div>
    </WindowPanel>
</ScaledClickGuiContent>

<style lang="scss">
  .settings-grid {
    column-count: 2;
    column-gap: 25px;
    column-rule: 1px solid var(--clickgui-global-settings-divider-color);
    column-fill: balance;
    overflow: visible;
  }

  @media (max-width: 900px) {
    .settings-grid {
      column-count: 1;
    }
  }

  .setting-item {
    break-inside: avoid;
    display: inline-block;
    width: 100%;
    margin-bottom: 15px;
  }

  .interconnect-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    background: linear-gradient(135deg, rgba(30, 27, 75, 0.6), rgba(20, 20, 32, 0.7));
    border: 1px solid rgba(139, 92, 246, 0.3);
    border-radius: 6px;
    padding: 10px 14px;
    margin-bottom: 16px;
  }

  .banner-left {
    display: flex;
    align-items: center;
    gap: 10px;

    .bolt {
      font-size: 10px;
      font-weight: 800;
      letter-spacing: 0.5px;
      color: #eab308;
      background: rgba(234, 179, 8, 0.15);
      border: 1px solid rgba(234, 179, 8, 0.4);
      padding: 3px 6px;
      border-radius: 4px;
    }
  }

  .banner-info {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .banner-title {
    font-size: 12px;
    font-weight: 700;
    color: #ede9fe;
  }

  .banner-desc {
    font-size: 10px;
    color: #94a3b8;
    line-height: 1.3;

    strong {
      color: #c4b5fd;
    }
  }

  .banner-badge {
    font-size: 8.5px;
    font-weight: 800;
    padding: 3px 8px;
    border-radius: 4px;
    background: rgba(139, 92, 246, 0.25);
    border: 1px solid rgba(139, 92, 246, 0.5);
    color: #d8b4fe;
    white-space: nowrap;
    letter-spacing: 0.4px;
  }

  .companion-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    background: linear-gradient(135deg, rgba(24, 15, 48, 0.72), rgba(16, 12, 28, 0.8));
    border: 1px solid var(--glass-border-color);
    border-radius: 6px;
    padding: 10px 14px;
    margin-bottom: 16px;
  }

  .companion-pill {
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.4px;
    color: #86efac;
    background: rgba(74, 222, 128, 0.14);
    border: 1px solid rgba(74, 222, 128, 0.36);
    padding: 3px 6px;
    border-radius: 4px;
    white-space: nowrap;

    &.warn {
      color: #fcd34d;
      background: rgba(245, 158, 11, 0.18);
      border-color: rgba(245, 158, 11, 0.5);
    }
  }

  .companion-open-btn {
    font-family: inherit;
    font-size: 11px;
    font-weight: 700;
    color: #ffffff;
    background: color-mix(in srgb, var(--accent-color) 85%, #ffffff 10%);
    border: 1px solid color-mix(in srgb, var(--accent-color) 65%, white);
    border-radius: 5px;
    padding: 6px 11px;
    white-space: nowrap;
    cursor: pointer;
    transition: background-color 0.16s ease, transform 0.16s ease;

    &:hover {
      background: color-mix(in srgb, var(--accent-color) 94%, #ffffff 14%);
      transform: translateY(-1px);
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }
  }
</style>
