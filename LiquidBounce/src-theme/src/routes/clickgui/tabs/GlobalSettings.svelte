<script lang="ts">
    import {onMount} from "svelte";
    import type {ConfigurableSetting as ConfigurableSettingData} from "../../../integration/types";
    import {getGlobalSettings, setGlobalSettings} from "../../../integration/rest";
    import ConfigurableSetting from "../setting/ConfigurableSetting.svelte";
    import WindowPanel from "./WindowPanel.svelte";
    import ScaledClickGuiContent from "../ScaledClickGuiContent.svelte";
    import { interconnectFamilies } from "../clickgui_store";

    let globalSettings = $state<ConfigurableSettingData | null>(null);

    async function fetchGlobalSettings() {
        globalSettings = await getGlobalSettings();
    }

    async function updateGlobalSettings() {
        if (!globalSettings) return;

        await setGlobalSettings($state.snapshot(globalSettings));
        await fetchGlobalSettings();
    }

    onMount(() => {
        fetchGlobalSettings();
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
</style>
