<script lang="ts">
    import {
        type InterconnectFamily,
        type InterconnectMember,
        setFamilyMultiDeploy,
        setFamilySyncOptions,
        deployFamilyTogether,
        disarmFamily,
        setModuleEnabled
    } from "../../integration/rest";
    import {moduleEngines} from "./clickgui_store";
    import {slide} from "svelte/transition";
    import {updateInterconnectModuleState} from "./clickgui_store";

    export let moduleName: string;
    export let family: InterconnectFamily;
    export let onFamilyUpdated: () => Promise<void> = async () => {};

    let isBusy = false;
    let syncSuccessNotice = "";

    async function handleToggleMultiDeploy() {
        if (isBusy) return;
        isBusy = true;
        try {
            const nextState = !family.multiDeploy;
            await setFamilyMultiDeploy(family.id, nextState);
            family.multiDeploy = nextState;
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }

    async function handleToggleSyncOptions() {
        if (isBusy) return;
        isBusy = true;
        try {
            const nextState = !family.syncOptions;
            await setFamilySyncOptions(family.id, nextState, false);
            family.syncOptions = nextState;
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }

    async function handleDeployTogether() {
        if (isBusy) return;
        isBusy = true;
        try {
            await deployFamilyTogether(family.id);
            family.multiDeploy = true;
            syncSuccessNotice = "All engines deployed together!";
            setTimeout(() => { syncSuccessNotice = ""; }, 3000);
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }

    async function handleDisarmAll() {
        if (isBusy) return;
        isBusy = true;
        try {
            await disarmFamily(family.id);
            syncSuccessNotice = "All engines disarmed.";
            setTimeout(() => { syncSuccessNotice = ""; }, 3000);
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }

    async function handleSyncNow() {
        if (isBusy) return;
        isBusy = true;
        try {
            const res = await setFamilySyncOptions(family.id, true, true, moduleName);
            const count = res?.syncedValues ?? 0;
            syncSuccessNotice = `Synchronized ${count} option(s) across engines!`;
            setTimeout(() => { syncSuccessNotice = ""; }, 3000);
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }

    async function handleToggleMember(member: InterconnectMember) {
        if (isBusy) return;
        isBusy = true;
        try {
            const next = !member.enabled;
            await setModuleEnabled(member.name, next);
            member.enabled = next;
            updateInterconnectModuleState(member.name, next);
            await onFamilyUpdated();
        } finally {
            isBusy = false;
        }
    }
</script>

<div class="interconnect-hub">
    <div class="hub-header">
        <div class="hub-title">
            <span class="hub-icon">LINK</span>
            <span class="hub-title-text">Multi-Engine Interconnect Hub</span>
        </div>
        <span class="family-badge">{family.displayName}</span>
    </div>

    <p class="hub-description">
        Interconnects counterpart modules across LiquidBounce, Meteor, and Wurst.
    </p>

    <!-- Multi-Deploy Combination Overwrite Section -->
    <div class="hub-card" class:active={family.multiDeploy}>
        <div class="card-row">
            <div class="card-info">
                <span class="card-label">Deploy Together (Combination Overwrite)</span>
                <span class="card-subtext">
                    {#if family.multiDeploy}
                        <strong class="text-green">ENABLED:</strong> Deploy 2+ modules simultaneously (e.g. Wurst + LiquidBounce KillAura).
                    {:else}
                        <strong class="text-dim">EXCLUSIVE:</strong> Only 1 engine active at a time to avoid conflicts.
                    {/if}
                </span>
            </div>
            <button
                    class="toggle-switch"
                    class:checked={family.multiDeploy}
                    on:click|stopPropagation={handleToggleMultiDeploy}
                    disabled={isBusy}
                    title="Toggle multi-deploy combination overwrite"
                    aria-label="Toggle multi-deploy combination overwrite"
            >
                <span class="switch-knob"></span>
            </button>
        </div>

        <div class="quick-actions">
            <button
                    class="action-btn deploy-all-btn"
                    on:click|stopPropagation={handleDeployTogether}
                    disabled={isBusy}
                    title="Deploy all connected engines simultaneously"
            >
                Deploy All Together
            </button>
            <button
                    class="action-btn disarm-btn"
                    on:click|stopPropagation={handleDisarmAll}
                    disabled={isBusy}
                    title="Disable all connected engines"
            >
                Disarm All
            </button>
        </div>
    </div>

    <!-- Options Synchronization Section -->
    <div class="hub-card sync-card">
        <div class="card-row">
            <div class="card-info">
                <span class="card-label">Synchronize Customization Options</span>
                <span class="card-subtext">
                    {#if family.syncOptions}
                        <strong class="text-cyan">AUTO-SYNC ON:</strong> Settings (Range, Delay, Speed, etc.) sync automatically across all engines.
                    {:else}
                        <strong class="text-dim">MANUAL:</strong> Settings remain independent per engine.
                    {/if}
                </span>
            </div>
            <button
                    class="toggle-switch"
                    class:checked={family.syncOptions}
                    on:click|stopPropagation={handleToggleSyncOptions}
                    disabled={isBusy}
                    title="Toggle automatic option synchronization"
                    aria-label="Toggle automatic option synchronization"
            >
                <span class="switch-knob"></span>
            </button>
        </div>

        <button
                class="action-btn sync-now-btn"
                on:click|stopPropagation={handleSyncNow}
                disabled={isBusy}
                title="Immediately push this module's settings to all sister engines"
        >
            Push Options to All Engines
        </button>
    </div>

    {#if syncSuccessNotice}
        <div class="notice-bar" transition:slide={{ duration: 200 }}>
            {syncSuccessNotice}
        </div>
    {/if}

    <!-- Connected Engines & Sibling Direct Toggles -->
    <div class="siblings-section">
        <span class="siblings-heading">CONNECTED ENGINES ({family.members.length})</span>
        <div class="siblings-list">
            {#each family.members as member (member.name)}
                <button
                        class="sibling-chip"
                        class:is-self={member.name === moduleName}
                        class:is-active={member.enabled}
                        class:engine-lb={member.engine === "LIQUIDBOUNCE"}
                        class:engine-meteor={member.engine === "METEOR"}
                        class:engine-wurst={member.engine === "WURST"}
                        on:click|stopPropagation={() => handleToggleMember(member)}
                        title="Click to toggle {member.name}"
                        disabled={isBusy}
                >
                    <span class="engine-badge">{member.engine === "LIQUIDBOUNCE" ? "LB" : member.engine}</span>
                    {#if $moduleEngines.get(member.name) === "cev"}
                        <span class="cev-chip-badge">CEV</span>
                    {/if}
                    {#if $moduleEngines.get(member.name) === "thunder"}
                        <span class="thunder-chip-badge">THUNDER</span>
                    {/if}
                    {#if $moduleEngines.get(member.name) === "anubis"}
                        <span class="anubis-chip-badge">ANUBIS</span>
                    {/if}
                    <span class="sibling-name">{member.name}</span>
                    <span class="status-indicator" class:on={member.enabled}>
                        {member.enabled ? "ON" : "OFF"}
                    </span>
                </button>
            {/each}
        </div>
    </div>
</div>

<style lang="scss">
  .interconnect-hub {
    margin: 8px 0 12px 0;
    padding: 10px;
    background: rgba(18, 18, 28, 0.85);
    border: 1px solid rgba(138, 43, 226, 0.4);
    border-radius: 6px;
    box-shadow: 0 4px 16px rgba(0, 0, 0, 0.4);
  }

  .hub-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 4px;
  }

  .hub-title {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .hub-icon {
    color: #ffd700;
    font-size: 14px;
  }

  .hub-title-text {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.5px;
    color: #e0e0ff;
  }

  .family-badge {
    font-size: 10px;
    font-weight: 600;
    padding: 2px 6px;
    border-radius: 4px;
    background: rgba(138, 43, 226, 0.25);
    border: 1px solid rgba(138, 43, 226, 0.5);
    color: #d8b4fe;
  }

  .hub-description {
    font-size: 10px;
    color: #a0a0b8;
    margin: 0 0 8px 0;
    line-height: 1.3;
  }

  .hub-card {
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 5px;
    padding: 8px;
    margin-bottom: 6px;
    transition: all 0.2s ease;

    &.active {
      border-color: rgba(34, 197, 94, 0.5);
      background: rgba(34, 197, 94, 0.06);
    }

    &.sync-card {
      border-color: rgba(56, 189, 248, 0.3);
    }
  }

  .card-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .card-info {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .card-label {
    font-size: 11px;
    font-weight: 600;
    color: #f1f1f1;
  }

  .card-subtext {
    font-size: 9.5px;
    color: #94a3b8;
    line-height: 1.2;
  }

  .text-green { color: #4ade80; }
  .text-cyan { color: #38bdf8; }
  .text-dim { color: #64748b; }

  .toggle-switch {
    all: unset;
    width: 32px;
    height: 16px;
    background: rgba(255, 255, 255, 0.15);
    border-radius: 10px;
    position: relative;
    cursor: pointer;
    transition: background 0.25s ease;
    flex-shrink: 0;

    .switch-knob {
      width: 12px;
      height: 12px;
      background: #ffffff;
      border-radius: 50%;
      position: absolute;
      top: 2px;
      left: 2px;
      transition: transform 0.25s ease;
    }

    &.checked {
      background: #8b5cf6;

      .switch-knob {
        transform: translateX(16px);
      }
    }
  }

  .quick-actions {
    display: flex;
    gap: 6px;
    margin-top: 6px;
  }

  .action-btn {
    all: unset;
    font-size: 10px;
    font-weight: 600;
    padding: 4px 8px;
    border-radius: 4px;
    cursor: pointer;
    text-align: center;
    transition: all 0.2s ease;
    box-sizing: border-box;

    &:disabled {
      opacity: 0.5;
      cursor: not-allowed;
    }
  }

  .deploy-all-btn {
    flex: 2;
    background: linear-gradient(135deg, #10b981, #059669);
    color: white;

    &:hover:not(:disabled) {
      filter: brightness(1.15);
      box-shadow: 0 0 8px rgba(16, 185, 129, 0.5);
    }
  }

  .disarm-btn {
    flex: 1;
    background: rgba(239, 68, 68, 0.2);
    border: 1px solid rgba(239, 68, 68, 0.4);
    color: #fca5a5;

    &:hover:not(:disabled) {
      background: rgba(239, 68, 68, 0.35);
    }
  }

  .sync-now-btn {
    width: 100%;
    margin-top: 6px;
    background: rgba(56, 189, 248, 0.15);
    border: 1px solid rgba(56, 189, 248, 0.35);
    color: #7dd3fc;

    &:hover:not(:disabled) {
      background: rgba(56, 189, 248, 0.25);
    }
  }

  .notice-bar {
    padding: 4px 8px;
    margin-bottom: 6px;
    border-radius: 4px;
    font-size: 10px;
    font-weight: 500;
    background: rgba(139, 92, 246, 0.2);
    border: 1px solid rgba(139, 92, 246, 0.4);
    color: #c4b5fd;
    text-align: center;
  }

  .siblings-section {
    margin-top: 8px;
  }

  .siblings-heading {
    display: block;
    font-size: 9px;
    font-weight: 700;
    letter-spacing: 0.6px;
    color: #64748b;
    margin-bottom: 4px;
  }

  .siblings-list {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .sibling-chip {
    all: unset;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 4px 8px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
    cursor: pointer;
    font-size: 10px;
    transition: all 0.2s ease;
    box-sizing: border-box;

    &:hover:not(:disabled) {
      background: rgba(255, 255, 255, 0.08);
    }

    &.is-self {
      border-left: 3px solid #8b5cf6;
    }

    &.is-active {
      border-color: rgba(34, 197, 94, 0.5);
      background: rgba(34, 197, 94, 0.1);
    }

    &.engine-lb .engine-badge {
      background: #7c3aed;
      color: #ede9fe;
    }

    &.engine-meteor .engine-badge {
      background: #dc2626;
      color: #fee2e2;
    }

    &.engine-wurst .engine-badge {
      background: #d97706;
      color: #fef3c7;
    }
  }

  .engine-badge {
    font-size: 8.5px;
    font-weight: 700;
    padding: 1px 4px;
    border-radius: 3px;
  }

  .cev-chip-badge {
    font-size: 8px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: rgba(6, 182, 212, 0.22);
    border: 1px solid rgba(6, 182, 212, 0.6);
    color: #67e8f9;
    margin-left: 2px;
  }

  .thunder-chip-badge {
    font-size: 8px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: rgba(234, 179, 8, 0.25);
    border: 1px solid rgba(234, 179, 8, 0.7);
    color: #fde047;
    margin-left: 2px;
  }

  .anubis-chip-badge {
    font-size: 8px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: color-mix(in srgb, var(--engine-anubis-color) 25%, transparent);
    border: 1px solid color-mix(in srgb, var(--engine-anubis-color) 70%, transparent);
    color: color-mix(in srgb, var(--engine-anubis-color) 65%, white);
    margin-left: 2px;
  }

  .sibling-name {
    flex: 1;
    margin: 0 8px;
    color: #e2e8f0;
    font-weight: 500;
    text-align: left;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .status-indicator {
    font-size: 9px;
    font-weight: 700;
    padding: 1px 5px;
    border-radius: 3px;
    background: rgba(255, 255, 255, 0.08);
    color: #94a3b8;

    &.on {
      background: #15803d;
      color: #bbf7d0;
    }
  }
</style>
