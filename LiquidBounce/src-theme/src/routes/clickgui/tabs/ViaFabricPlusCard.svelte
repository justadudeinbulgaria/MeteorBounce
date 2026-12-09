<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {REST_BASE} from "../../../integration/host";
    import {openScreen} from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import type {EventMap} from "../../../integration/events";
    import {trackUiTask} from "../../../components/lester_activity_store";
    import {
        applyUpdatedSettingToSnapshot,
        fetchActiveProtocol,
        fetchProtocolCompatReport,
        fetchProtocolEntries,
        fetchVfpSettings,
        filterSettingGroups,
        formatActiveProtocolBadge,
        formatCompatSummaryLine,
        selectGlobalProtocol,
        triggerVfpSettingButton,
        updateVfpSetting,
        VERSIONED_SEGMENTS,
        VFP_VERSIONED_INDICES,
        type ProtocolCompatReport,
        type ProtocolEntry,
        type ProtocolSessionSnapshot,
        type VfpSettingDto,
        type VfpSettingsSnapshot,
    } from "./viafabricplus_helpers";

    let { compact = false }: { compact?: boolean } = $props();

    let settingsSnapshot = $state<VfpSettingsSnapshot | null>(null);
    let activeProtocol = $state<ProtocolSessionSnapshot | null>(null);
    let compatReport = $state<ProtocolCompatReport | null>(null);
    let protocols = $state<ProtocolEntry[]>([]);
    let activeGroupId = $state<string | null>(null);
    let searchQuery = $state("");
    let loading = $state(true);
    let busy = $state(false);
    let actionError = $state<string | null>(null);
    let collapsed = $state(false);
    let destroyed = false;

    const protocolBadge = $derived(formatActiveProtocolBadge(activeProtocol));
    const compatSummary = $derived(formatCompatSummaryLine(compatReport));
    const groups = $derived(settingsSnapshot?.groups ?? []);
    const visibleGroups = $derived(filterSettingGroups(groups, searchQuery, activeGroupId));
    const totalSettingsCount = $derived(
        groups.reduce((sum, group) => sum + group.settings.length, 0)
    );

    async function refreshAll() {
        try {
            const [nextSettings, nextActive, nextCompat, nextProtocols] = await Promise.all([
                fetchVfpSettings(REST_BASE),
                fetchActiveProtocol(REST_BASE),
                fetchProtocolCompatReport(REST_BASE).catch(() => null),
                fetchProtocolEntries(REST_BASE, false).catch(() => []),
            ]);
            if (destroyed) return;
            settingsSnapshot = nextSettings;
            activeProtocol = nextActive;
            compatReport = nextCompat;
            protocols = nextProtocols;
            if (!activeGroupId && nextSettings.groups.length > 0) {
                activeGroupId = nextSettings.groups[0].id;
            }
            actionError = null;
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Unable to load ViaFabricPlus status";
            }
        } finally {
            if (!destroyed) {
                loading = false;
            }
        }
    }

    async function handleToggleBoolean(setting: VfpSettingDto) {
        if (busy || destroyed || !settingsSnapshot) return;
        const nextVal = !(setting.booleanValue === true);
        busy = true;
        actionError = null;
        try {
            const updated = await trackUiTask(
                "UPDATING VFP",
                () => updateVfpSetting(REST_BASE, {
                    groupId: setting.groupId,
                    key: setting.key,
                    booleanValue: nextVal,
                }),
                "VFP SAVED",
                "signal"
            );
            if (!destroyed && settingsSnapshot) {
                settingsSnapshot = applyUpdatedSettingToSnapshot(settingsSnapshot, updated);
            }
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Failed to update ViaFabricPlus setting";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function handleSelectVersioned(setting: VfpSettingDto, indexValue: number) {
        if (busy || destroyed || !settingsSnapshot || setting.versionedIndex === indexValue) return;
        busy = true;
        actionError = null;
        try {
            const updated = await trackUiTask(
                "UPDATING VFP",
                () => updateVfpSetting(REST_BASE, {
                    groupId: setting.groupId,
                    key: setting.key,
                    indexValue,
                }),
                "VFP SAVED",
                "signal"
            );
            if (!destroyed && settingsSnapshot) {
                settingsSnapshot = applyUpdatedSettingToSnapshot(settingsSnapshot, updated);
            }
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Failed to update versioned toggle";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function handleSelectMode(setting: VfpSettingDto, target: HTMLSelectElement) {
        if (busy || destroyed || !settingsSnapshot) return;
        const indexValue = Number.parseInt(target.value, 10);
        if (!Number.isFinite(indexValue) || indexValue === setting.modeIndex) return;
        busy = true;
        actionError = null;
        try {
            const updated = await trackUiTask(
                "UPDATING VFP",
                () => updateVfpSetting(REST_BASE, {
                    groupId: setting.groupId,
                    key: setting.key,
                    indexValue,
                }),
                "VFP SAVED",
                "signal"
            );
            if (!destroyed && settingsSnapshot) {
                settingsSnapshot = applyUpdatedSettingToSnapshot(settingsSnapshot, updated);
            }
        } catch (err) {
            if (!destroyed) {
                target.value = String(setting.modeIndex ?? 0);
                actionError = err instanceof Error ? err.message : "Failed to update mode setting";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function handleRunButton(setting: VfpSettingDto) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        try {
            await trackUiTask(
                "RUNNING VFP ACTION",
                () => triggerVfpSettingButton(REST_BASE, {
                    groupId: setting.groupId,
                    key: setting.key,
                }),
                "ACTION DONE",
                "signal"
            );
            await refreshAll();
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Failed to run ViaFabricPlus button action";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function handleQuickProtocolChange(event: Event) {
        const target = event.currentTarget as HTMLSelectElement | null;
        if (!target || busy || destroyed) return;
        const chosen = protocols.find((entry) => entry.name === target.value);
        if (!chosen) return;
        busy = true;
        actionError = null;
        try {
            await trackUiTask(
                "SWITCHING PROTOCOL",
                async () => {
                    await selectGlobalProtocol(REST_BASE, chosen);
                    await refreshAll();
                },
                "PROTOCOL SET",
                "signal"
            );
        } catch (err) {
            if (!destroyed) {
                target.value = activeProtocol?.selectedVersionName ?? "";
                actionError = err instanceof Error ? err.message : "Failed to switch protocol";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    onMount(() => {
        destroyed = false;
        void refreshAll();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refreshAll();
        }
    });

    listen("protocolVersionChange" as keyof EventMap, () => {
        if (!destroyed) {
            void refreshAll();
        }
    });
</script>

<section class="vfp-card" class:compact aria-label="ViaFabricPlus Protocol Translation and Settings">
    <div class="vfp-header">
        <div class="header-copy">
            <div class="title-row">
                <span class="vfp-eyebrow">ViaFabricPlus Protocol &amp; Settings</span>
                {#if settingsSnapshot?.available}
                    {#if settingsSnapshot.version}
                        <span class="version-pill">v{settingsSnapshot.version}</span>
                    {/if}
                    <span
                        class="proto-pill"
                        class:native={protocolBadge.tone === "native"}
                        class:translated={protocolBadge.tone === "translated"}
                        class:bedrock={protocolBadge.tone === "bedrock"}
                        class:offline={protocolBadge.tone === "offline"}
                    >
                        <span class="proto-dot"></span>
                        {protocolBadge.text}
                    </span>
                    {#if activeProtocol?.isPerServerPinned}
                        <span class="pin-pill">PER-SERVER PIN</span>
                    {/if}
                {:else}
                    <span class="proto-pill offline">NOT LOADED</span>
                {/if}
            </div>
            <p class="header-desc">
                {#if settingsSnapshot?.available && activeProtocol}
                    Era: <code>{activeProtocol.era}</code> · Max chat: <code>{activeProtocol.maxChatLength}ch</code>
                    {#if totalSettingsCount > 0}
                        · <code>{totalSettingsCount}</code> live VFP settings synced to disk
                    {/if}
                {:else}
                    Install ViaFabricPlus from Companion Mods to enable multi-version Java &amp; Bedrock translation.
                {/if}
            </p>
        </div>

        <div class="header-actions">
            {#if settingsSnapshot?.available}
                <button
                    type="button"
                    class="vfp-btn primary"
                    onclick={() => openScreen("viafabricplus_protocol_selection")}
                >
                    Protocol Picker
                </button>
                <button
                    type="button"
                    class="vfp-btn secondary"
                    onclick={() => openScreen("viafabricplus_settings")}
                >
                    Native Settings
                </button>
                <button
                    type="button"
                    class="vfp-btn ghost"
                    onclick={() => { collapsed = !collapsed; }}
                    aria-expanded={!collapsed}
                >
                    {collapsed ? "Expand" : "Compact"}
                </button>
            {:else}
                <button
                    type="button"
                    class="vfp-btn primary"
                    onclick={() => openScreen("companion_mods")}
                >
                    Open Mod Manager
                </button>
            {/if}
        </div>
    </div>

    {#if actionError}
        <div class="error-banner" role="alert">{actionError}</div>
    {/if}

    {#if compatSummary}
        <div class="compat-banner">
            <span class="compat-tag">COMPAT GUARD</span>
            <span class="compat-text">{compatSummary}</span>
        </div>
    {/if}

    {#if loading && !settingsSnapshot}
        <div class="loading-note">Inspecting ViaFabricPlus protocol bridge...</div>
    {:else if !settingsSnapshot?.available}
        <div class="unavailable-box">
            ViaFabricPlus runtime is not active. MeteorBounce runs cleanly on native
            <code>26.2</code> without it; install ViaFabricPlus to connect to <code>1.7–26.1</code> or Bedrock servers.
        </div>
    {:else if !collapsed}
        <div class="toolbar-row">
            {#if protocols.length > 0}
                <label class="quick-proto">
                    <span class="toolbar-label">Target</span>
                    <select
                        class="proto-select"
                        value={activeProtocol?.selectedVersionName ?? ""}
                        disabled={busy}
                        onchange={handleQuickProtocolChange}
                    >
                        {#if activeProtocol?.selectedVersionName && !protocols.some((proto) => proto.name === activeProtocol?.selectedVersionName)}
                            <option value={activeProtocol.selectedVersionName}>{activeProtocol.selectedVersionName}</option>
                        {/if}
                        {#each protocols as proto (proto.name)}
                            <option value={proto.name}>{proto.name}</option>
                        {/each}
                    </select>
                </label>
            {/if}

            <div class="search-wrap">
                <input
                    type="search"
                    class="search-input"
                    bind:value={searchQuery}
                    placeholder="Filter VFP settings (sword, sneak, hitbox, chunk, bedrock)..."
                    aria-label="Filter ViaFabricPlus settings"
                />
                {#if searchQuery.trim().length > 0}
                    <button
                        type="button"
                        class="clear-btn"
                        onclick={() => { searchQuery = ""; }}
                        aria-label="Clear ViaFabricPlus search"
                    >
                        ×
                    </button>
                {/if}
            </div>
        </div>

        {#if searchQuery.trim().length === 0 && groups.length > 0}
            <div class="group-tabs" role="tablist" aria-label="ViaFabricPlus setting groups">
                {#each groups as group (group.id)}
                    <button
                        type="button"
                        role="tab"
                        aria-selected={activeGroupId === group.id}
                        class="group-tab"
                        class:active={activeGroupId === group.id}
                        onclick={() => { activeGroupId = group.id; }}
                    >
                        <span>{group.name}</span>
                        <span class="tab-count">{group.settings.length}</span>
                    </button>
                {/each}
            </div>
        {/if}

        <div class="settings-list">
            {#if visibleGroups.length === 0}
                <div class="empty-note">No ViaFabricPlus settings match "{searchQuery.trim()}".</div>
            {:else}
                {#each visibleGroups as group (group.id)}
                    {#if searchQuery.trim().length > 0}
                        <div class="search-group-heading">{group.name}</div>
                    {/if}

                    {#each group.settings as setting (`${group.id}:${setting.key}`)}
                        <div class="setting-row" title={setting.tooltip ?? undefined}>
                            <div class="setting-meta">
                                <div class="setting-name-line">
                                    <span class="setting-name">{setting.name}</span>
                                    {#if setting.kind === "VERSIONED_BOOLEAN" && setting.protocolRange}
                                        <span class="range-chip">{setting.protocolRange}</span>
                                    {/if}
                                </div>
                                {#if setting.tooltip}
                                    <span class="setting-tooltip">{setting.tooltip}</span>
                                {/if}
                            </div>

                            <div class="setting-control">
                                {#if setting.kind === "BOOLEAN"}
                                    {@const isOn = setting.booleanValue === true}
                                    <button
                                        type="button"
                                        role="switch"
                                        aria-label={setting.name}
                                        aria-checked={isOn}
                                        class="switch-btn"
                                        class:on={isOn}
                                        disabled={busy}
                                        onclick={() => handleToggleBoolean(setting)}
                                    >
                                        <span class="switch-track" class:on={isOn}>
                                            <span class="switch-thumb"></span>
                                        </span>
                                    </button>
                                {:else if setting.kind === "VERSIONED_BOOLEAN"}
                                    <div class="segmented-group" role="group" aria-label={setting.name}>
                                        {#each VERSIONED_SEGMENTS as seg (seg.index)}
                                            {@const selected = setting.versionedIndex === seg.index}
                                            <button
                                                type="button"
                                                class="seg-btn"
                                                class:selected
                                                class:seg-on={selected && seg.index === VFP_VERSIONED_INDICES.ENABLED}
                                                class:seg-off={selected && seg.index === VFP_VERSIONED_INDICES.DISABLED}
                                                class:seg-auto={selected && seg.index === VFP_VERSIONED_INDICES.AUTO}
                                                disabled={busy}
                                                onclick={() => handleSelectVersioned(setting, seg.index)}
                                            >
                                                {#if seg.index === VFP_VERSIONED_INDICES.AUTO}
                                                    <span
                                                        class="auto-dot"
                                                        class:effective={setting.effectiveForActiveVersion === true}
                                                        title={setting.effectiveForActiveVersion
                                                            ? "Auto resolves to ON for active protocol"
                                                            : "Auto resolves to OFF for active protocol"}
                                                    ></span>
                                                {/if}
                                                {seg.label}
                                            </button>
                                        {/each}
                                    </div>
                                {:else if setting.kind === "MODE"}
                                    <select
                                        class="mode-select"
                                        value={String(setting.modeIndex ?? 0)}
                                        disabled={busy}
                                        onchange={(e) => handleSelectMode(setting, e.currentTarget as HTMLSelectElement)}
                                    >
                                        {#each setting.options ?? [] as opt, idx (`${setting.key}-${idx}`)}
                                            <option value={String(idx)}>{opt}</option>
                                        {/each}
                                    </select>
                                {:else if setting.kind === "BUTTON"}
                                    <button
                                        type="button"
                                        class="action-btn"
                                        disabled={busy}
                                        onclick={() => handleRunButton(setting)}
                                    >
                                        {setting.buttonLabel ?? "Run"}
                                    </button>
                                {/if}
                            </div>
                        </div>
                    {/each}
                {/each}
            {/if}
        </div>
    {/if}
</section>

<style lang="scss">
  .vfp-card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    background: linear-gradient(135deg, #0b1019, #101724);
    border: 1px solid rgba(34, 211, 238, 0.24);
    border-radius: 8px;
    padding: 14px 16px;
    margin-bottom: 16px;
    color: var(--text-color);

    &.compact {
      margin-bottom: 0;
      padding: 12px 14px;
    }
  }

  .vfp-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
    flex: 1 1 280px;
  }

  .title-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px;
  }

  .vfp-eyebrow {
    font-size: 13px;
    font-weight: 700;
    color: #e2f5ff;
    letter-spacing: -0.01em;
  }

  .version-pill {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 700;
    padding: 2px 7px;
    border-radius: 999px;
    color: #cbd5e1;
    background: rgba(148, 163, 184, 0.14);
    border: 1px solid rgba(148, 163, 184, 0.34);
  }

  .proto-pill {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.04em;
    white-space: nowrap;

    &.native {
      color: #86efac;
      background: rgba(16, 185, 129, 0.14);
      border: 1px solid rgba(16, 185, 129, 0.44);

      .proto-dot {
        background: #10b981;
      }
    }

    &.translated {
      color: #a5f3fc;
      background: rgba(34, 211, 238, 0.14);
      border: 1px solid rgba(34, 211, 238, 0.48);

      .proto-dot {
        background: #22d3ee;
      }
    }

    &.bedrock {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.18);
      border: 1px solid rgba(245, 158, 11, 0.54);

      .proto-dot {
        background: #f59e0b;
      }
    }

    &.offline {
      color: #cbd5e1;
      background: rgba(148, 163, 184, 0.14);
      border: 1px solid rgba(148, 163, 184, 0.36);

      .proto-dot {
        background: #94a3b8;
      }
    }
  }

  .proto-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    flex-shrink: 0;
  }

  .pin-pill {
    font-size: 9px;
    font-weight: 800;
    letter-spacing: 0.04em;
    padding: 2px 7px;
    border-radius: 999px;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.16);
    border: 1px solid rgba(245, 158, 11, 0.45);
  }

  .header-desc {
    margin: 0;
    font-size: 11px;
    line-height: 1.35;
    color: var(--text-dimmed-color);

    code {
      font-family: var(--font-mono);
      font-size: 10px;
      color: #a5f3fc;
      background: rgba(255, 255, 255, 0.06);
      padding: 1px 4px;
      border-radius: 3px;
    }
  }

  .header-actions {
    display: flex;
    align-items: center;
    gap: 7px;
    flex-wrap: wrap;
  }

  .vfp-btn {
    font-family: inherit;
    font-size: 11px;
    font-weight: 700;
    border-radius: 5px;
    padding: 6px 10px;
    white-space: nowrap;
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, transform 0.15s ease;

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }

    &:focus-visible {
      outline: 2px solid #22d3ee;
      outline-offset: 2px;
    }

    &.primary {
      color: #ecfeff;
      background: rgba(8, 145, 178, 0.34);
      border: 1px solid rgba(34, 211, 238, 0.62);

      &:hover:not(:disabled) {
        background: rgba(8, 145, 178, 0.52);
        transform: translateY(-1px);
      }
    }

    &.secondary {
      color: #fef3c7;
      background: rgba(217, 119, 6, 0.22);
      border: 1px solid rgba(245, 158, 11, 0.52);

      &:hover:not(:disabled) {
        background: rgba(217, 119, 6, 0.38);
        transform: translateY(-1px);
      }
    }

    &.ghost {
      color: #cbd5e1;
      background: rgba(255, 255, 255, 0.05);
      border: 1px solid rgba(255, 255, 255, 0.14);

      &:hover:not(:disabled) {
        background: rgba(255, 255, 255, 0.1);
      }
    }
  }

  .error-banner {
    font-size: 11px;
    line-height: 1.35;
    color: #fecaca;
    background: rgba(239, 68, 68, 0.14);
    border: 1px solid rgba(239, 68, 68, 0.46);
    border-radius: 5px;
    padding: 7px 10px;
  }

  .compat-banner {
    display: flex;
    align-items: center;
    gap: 8px;
    background: rgba(245, 158, 11, 0.12);
    border: 1px solid rgba(245, 158, 11, 0.4);
    border-radius: 5px;
    padding: 6px 10px;
    font-size: 11px;
  }

  .compat-tag {
    font-size: 9px;
    font-weight: 800;
    letter-spacing: 0.05em;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.22);
    padding: 2px 6px;
    border-radius: 3px;
  }

  .compat-text {
    color: #fef3c7;
  }

  .loading-note,
  .unavailable-box,
  .empty-note {
    font-size: 11px;
    line-height: 1.4;
    color: var(--text-dimmed-color);
    background: rgba(9, 13, 21, 0.72);
    border: 1px solid rgba(148, 163, 184, 0.18);
    border-radius: 6px;
    padding: 10px 12px;
  }

  .unavailable-box code {
    font-family: var(--font-mono);
    color: #a5f3fc;
  }

  .toolbar-row {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
  }

  .quick-proto {
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }

  .toolbar-label {
    font-size: 10px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.05em;
    color: #94a3b8;
  }

  .proto-select,
  .mode-select {
    font-family: inherit;
    font-size: 11px;
    color: #f1f5f9;
    background: #0d1421;
    border: 1px solid rgba(34, 211, 238, 0.34);
    border-radius: 5px;
    padding: 5px 8px;
    cursor: pointer;

    &:focus-visible {
      outline: 2px solid #22d3ee;
      outline-offset: 1px;
    }
  }

  .search-wrap {
    position: relative;
    flex: 1 1 220px;
    display: flex;
    align-items: center;
  }

  .search-input {
    width: 100%;
    font-family: inherit;
    font-size: 11px;
    color: #f8fafc;
    background: #0d1421;
    border: 1px solid rgba(148, 163, 184, 0.28);
    border-radius: 5px;
    padding: 6px 26px 6px 9px;

    &::placeholder {
      color: #64748b;
    }

    &:focus-visible {
      outline: none;
      border-color: rgba(34, 211, 238, 0.65);
    }
  }

  .clear-btn {
    position: absolute;
    right: 6px;
    border: none;
    background: transparent;
    color: #94a3b8;
    font-size: 14px;
    cursor: pointer;
    padding: 0 4px;

    &:hover {
      color: #f8fafc;
    }
  }

  .group-tabs {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }

  .group-tab {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-family: inherit;
    font-size: 11px;
    font-weight: 600;
    color: #cbd5e1;
    background: rgba(15, 23, 42, 0.84);
    border: 1px solid rgba(148, 163, 184, 0.22);
    border-radius: 5px;
    padding: 5px 9px;
    cursor: pointer;
    transition: border-color 0.14s ease, background-color 0.14s ease;

    &:hover {
      border-color: rgba(34, 211, 238, 0.42);
    }

    &.active {
      color: #ecfeff;
      background: rgba(8, 145, 178, 0.26);
      border-color: rgba(34, 211, 238, 0.65);
    }
  }

  .tab-count {
    font-family: var(--font-mono);
    font-size: 9.5px;
    color: #94a3b8;
    background: rgba(255, 255, 255, 0.06);
    padding: 1px 5px;
    border-radius: 999px;
  }

  .settings-list {
    display: flex;
    flex-direction: column;
    gap: 6px;
    max-height: 310px;
    overflow-y: auto;
    padding-right: 4px;
  }

  .search-group-heading {
    font-size: 10px;
    font-weight: 800;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: #22d3ee;
    margin-top: 4px;
  }

  .setting-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    background: rgba(15, 23, 36, 0.88);
    border: 1px solid rgba(148, 163, 184, 0.16);
    border-radius: 6px;
    padding: 8px 10px;
  }

  .setting-meta {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
    flex: 1 1 auto;
  }

  .setting-name-line {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }

  .setting-name {
    font-size: 11.5px;
    font-weight: 600;
    color: #f1f5f9;
  }

  .range-chip {
    font-family: var(--font-mono);
    font-size: 9px;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.14);
    border: 1px solid rgba(245, 158, 11, 0.32);
    border-radius: 3px;
    padding: 1px 5px;
  }

  .setting-tooltip {
    font-size: 10px;
    line-height: 1.3;
    color: #94a3b8;
  }

  .setting-control {
    flex-shrink: 0;
    display: flex;
    align-items: center;
  }

  .switch-btn {
    border: none;
    background: transparent;
    padding: 0;
    cursor: pointer;

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }
  }

  .switch-track {
    display: inline-flex;
    align-items: center;
    width: 34px;
    height: 18px;
    border-radius: 999px;
    padding: 2px;
    background: rgba(148, 163, 184, 0.25);
    border: 1px solid rgba(148, 163, 184, 0.42);
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &.on {
      background: rgba(16, 185, 129, 0.34);
      border-color: rgba(16, 185, 129, 0.72);

      .switch-thumb {
        transform: translateX(16px);
        background: #86efac;
      }
    }
  }

  .switch-thumb {
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: #cbd5e1;
    transition: transform 0.15s ease, background-color 0.15s ease;
  }

  .segmented-group {
    display: inline-flex;
    background: #090e17;
    border: 1px solid rgba(148, 163, 184, 0.25);
    border-radius: 5px;
    overflow: hidden;
  }

  .seg-btn {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-family: inherit;
    font-size: 10px;
    font-weight: 700;
    color: #94a3b8;
    background: transparent;
    border: none;
    padding: 4px 8px;
    cursor: pointer;
    transition: background-color 0.14s ease, color 0.14s ease;

    &:not(:last-child) {
      border-right: 1px solid rgba(148, 163, 184, 0.18);
    }

    &:hover:not(:disabled) {
      color: #f8fafc;
    }

    &.seg-auto {
      color: #a5f3fc;
      background: rgba(34, 211, 238, 0.22);
    }

    &.seg-on {
      color: #86efac;
      background: rgba(16, 185, 129, 0.24);
    }

    &.seg-off {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.2);
    }
  }

  .auto-dot {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: #64748b;

    &.effective {
      background: #10b981;
    }
  }

  .action-btn {
    font-family: inherit;
    font-size: 10.5px;
    font-weight: 700;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.18);
    border: 1px solid rgba(245, 158, 11, 0.45);
    border-radius: 5px;
    padding: 4px 9px;
    cursor: pointer;

    &:hover:not(:disabled) {
      background: rgba(245, 158, 11, 0.32);
    }
  }
</style>
