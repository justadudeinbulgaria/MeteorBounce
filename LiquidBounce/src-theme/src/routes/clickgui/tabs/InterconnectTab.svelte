<script lang="ts">
    import { onMount } from "svelte";
    import { fade, slide } from "svelte/transition";
    import WindowPanel from "./WindowPanel.svelte";
    import ScaledClickGuiContent from "../ScaledClickGuiContent.svelte";
    import {
        interconnectFamilies,
        refreshInterconnectFamilies,
        updateInterconnectModuleState
    } from "../clickgui_store";
    import {
        type InterconnectFamily,
        type InterconnectMember,
        setFamilyMultiDeploy,
        setFamilySyncOptions,
        deployFamilyTogether,
        disarmFamily,
        setModuleEnabled
    } from "../../../integration/rest";
    import { moduleEngines } from "../clickgui_store";
    import { trackUiTask } from "../../../components/lester_activity_store";

    let searchQuery = $state("");
    let filterMode = $state<"all" | "active" | "multi">("all");
    let isBusy = $state(false);
    let noticeMessage = $state("");

    function showNotice(msg: string) {
        noticeMessage = msg;
        setTimeout(() => {
            if (noticeMessage === msg) noticeMessage = "";
        }, 3500);
    }

    onMount(() => {
        refreshInterconnectFamilies();
    });

    let families = $derived($interconnectFamilies);

    let filteredFamilies = $derived.by(() => {
        let list = families;
        const q = searchQuery.trim().toLowerCase();

        if (q) {
            list = list.filter(f =>
                f.displayName.toLowerCase().includes(q) ||
                f.id.toLowerCase().includes(q) ||
                f.members.some(m => m.name.toLowerCase().includes(q))
            );
        }

        if (filterMode === "active") {
            list = list.filter(f => f.activeCount > 0);
        } else if (filterMode === "multi") {
            list = list.filter(f => f.multiDeploy);
        }

        return list;
    });

    let stats = $derived.by(() => {
        const total = families.length;
        const multiActive = families.filter(f => f.multiDeploy).length;
        const totalEngines = families.reduce((acc, f) => acc + f.members.length, 0);
        const activeEngines = families.reduce((acc, f) => acc + f.activeCount, 0);
        return { total, multiActive, totalEngines, activeEngines };
    });

    async function handleToggleMultiDeploy(fam: InterconnectFamily) {
        if (isBusy) return;
        isBusy = true;
        try {
            const next = !fam.multiDeploy;
            await setFamilyMultiDeploy(fam.id, next);
            fam.multiDeploy = next;
            $interconnectFamilies = [...families];
            showNotice(`${fam.displayName}: Multi-Deploy ${next ? "ENABLED" : "DISABLED"}`);
        } finally {
            isBusy = false;
        }
    }

    async function handleToggleSync(fam: InterconnectFamily) {
        if (isBusy) return;
        isBusy = true;
        try {
            const next = !fam.syncOptions;
            await setFamilySyncOptions(fam.id, next, false);
            fam.syncOptions = next;
            $interconnectFamilies = [...families];
            showNotice(`${fam.displayName}: Option Auto-Sync ${next ? "ENABLED" : "DISABLED"}`);
        } finally {
            isBusy = false;
        }
    }

    async function handlePushSync(fam: InterconnectFamily) {
        if (isBusy) return;
        isBusy = true;
        try {
            const res = await trackUiTask(
                `SYNC ${fam.displayName}`,
                () => setFamilySyncOptions(fam.id, true, true),
                "SYNCED",
                "terminal",
            );
            const count = res?.syncedValues ?? 0;
            showNotice(`${fam.displayName}: Pushed ${count} setting(s) to sister engines!`);
        } finally {
            isBusy = false;
        }
    }

    async function handleDeployTogether(fam: InterconnectFamily) {
        if (isBusy) return;
        isBusy = true;
        try {
            await trackUiTask(
                `DEPLOY ${fam.displayName}`,
                () => deployFamilyTogether(fam.id),
                "DEPLOYED",
                "terminal",
            );
            fam.multiDeploy = true;
            for (const m of fam.members) {
                m.enabled = true;
            }
            fam.activeCount = fam.members.length;
            $interconnectFamilies = [...families];
            showNotice(`Deployed all engines for ${fam.displayName}!`);
        } finally {
            isBusy = false;
        }
    }

    async function handleDisarmFamily(fam: InterconnectFamily) {
        if (isBusy) return;
        isBusy = true;
        try {
            await trackUiTask(
                `DISARM ${fam.displayName}`,
                () => disarmFamily(fam.id),
                "DISARMED",
                "terminal",
            );
            for (const m of fam.members) {
                m.enabled = false;
            }
            fam.activeCount = 0;
            $interconnectFamilies = [...families];
            showNotice(`Disarmed all engines for ${fam.displayName}.`);
        } finally {
            isBusy = false;
        }
    }

    async function handleToggleMember(fam: InterconnectFamily, member: InterconnectMember) {
        if (isBusy) return;
        isBusy = true;
        try {
            const next = !member.enabled;
            await setModuleEnabled(member.name, next);
            member.enabled = next;
            fam.activeCount = fam.members.filter(m => m.enabled).length;
            updateInterconnectModuleState(member.name, next);
        } finally {
            isBusy = false;
        }
    }

    async function handleBatchEnableMultiDeploy(enable: boolean) {
        if (isBusy) return;
        isBusy = true;
        try {
            await trackUiTask(
                enable ? "MULTI-DEPLOY ALL" : "EXCLUSIVE ALL",
                async () => {
                    for (const f of families) {
                        await setFamilyMultiDeploy(f.id, enable);
                        f.multiDeploy = enable;
                    }
                    $interconnectFamilies = [...families];
                },
                "FAMILIES SYNCED",
                "terminal",
            );
            showNotice(`All families set to Multi-Deploy: ${enable ? "ON (Simultaneous)" : "OFF (Exclusive)"}`);
        } finally {
            isBusy = false;
        }
    }

    async function handleBatchSyncAll() {
        if (isBusy) return;
        isBusy = true;
        try {
            const totalSynced = await trackUiTask(
                "SYNCING FAMILIES",
                async () => {
                    let count = 0;
                    for (const f of families) {
                        const res = await setFamilySyncOptions(f.id, true, true);
                        count += (res?.syncedValues ?? 0);
                    }
                    return count;
                },
                "ALL SYNCED",
                "terminal",
            );
            showNotice(`Batch-synchronized ${totalSynced} option(s) across all families!`);
        } finally {
            isBusy = false;
        }
    }

    async function handleBatchDisarmAll() {
        if (isBusy) return;
        isBusy = true;
        try {
            await trackUiTask(
                "DISARMING ALL",
                async () => {
                    for (const f of families) {
                        await disarmFamily(f.id);
                        for (const m of f.members) {
                            m.enabled = false;
                        }
                        f.activeCount = 0;
                    }
                    $interconnectFamilies = [...families];
                },
                "ALL DISARMED",
                "terminal",
            );
            showNotice("Disarmed all cross-engine modules!");
        } finally {
            isBusy = false;
        }
    }
</script>

<ScaledClickGuiContent>
    <WindowPanel title="Multi-Engine Interconnect Hub" icon="combat">
        <div class="interconnect-container">
            <!-- Hero Dashboard Banner -->
            <div class="dashboard-banner">
                <div class="banner-info">
                    <div class="banner-title">
                        <span class="lightning-bolt">SYNC</span>
                        <h3>Module Interconnect Hub</h3>
                        <span class="version-tag">7-ENGINE HYBRID</span>
                    </div>
                    <p class="banner-subtitle">
                        Keep duplicate modules from fighting, run engines together when you want, and sync shared settings across
                        <strong>LiquidBounce</strong>, <strong>Meteor</strong>, <strong>Wurst</strong>, <strong>CEV</strong>,
                        <strong>Thunder</strong>, <strong>Anubis</strong>, and <strong>Rhino JS</strong>.
                    </p>
                </div>

                <!-- Stats Overview Badges -->
                <div class="metrics-row">
                    <div class="metric-card">
                        <span class="metric-value">{stats.total}</span>
                        <span class="metric-label">Families</span>
                    </div>
                    <div class="metric-card highlight-green">
                        <span class="metric-value">{stats.multiActive}</span>
                        <span class="metric-label">Multi-Deploy</span>
                    </div>
                    <div class="metric-card highlight-purple">
                        <span class="metric-value">{stats.activeEngines} / {stats.totalEngines}</span>
                        <span class="metric-label">Engines Active</span>
                    </div>
                </div>
            </div>

            <!-- Global Action Bar -->
            <div class="action-toolbar">
                <div class="search-box">
                    <input
                            type="text"
                            placeholder="Filter families or modules (e.g. KillAura, Fly, Speed)..."
                            bind:value={searchQuery}
                            class="hub-search-input"
                    />
                    {#if searchQuery}
                        <button class="clear-btn" onclick={() => searchQuery = ""}>CLEAR</button>
                    {/if}
                </div>

                <div class="filter-pills">
                    <button
                            class="pill-btn"
                            class:active={filterMode === "all"}
                            onclick={() => filterMode = "all"}
                    >
                        All ({families.length})
                    </button>
                    <button
                            class="pill-btn"
                            class:active={filterMode === "active"}
                            onclick={() => filterMode = "active"}
                    >
                        Active ({families.filter(f => f.activeCount > 0).length})
                    </button>
                    <button
                            class="pill-btn"
                            class:active={filterMode === "multi"}
                            onclick={() => filterMode = "multi"}
                    >
                        Multi-Deploy ON ({families.filter(f => f.multiDeploy).length})
                    </button>
                </div>

                <div class="batch-controls">
                    <button
                            class="batch-btn batch-enable"
                            onclick={() => handleBatchEnableMultiDeploy(true)}
                            disabled={isBusy}
                            title="Allow running multiple engines simultaneously for all families"
                    >
                        Multi-Deploy All
                    </button>
                    <button
                            class="batch-btn batch-exclusive"
                            onclick={() => handleBatchEnableMultiDeploy(false)}
                            disabled={isBusy}
                            title="Set all families to exclusive 1-engine-at-a-time mode"
                    >
                        Exclusive All
                    </button>
                    <button
                            class="batch-btn batch-sync"
                            onclick={handleBatchSyncAll}
                            disabled={isBusy}
                            title="Push settings across all engine sisters"
                    >
                        Sync All
                    </button>
                    <button
                            class="batch-btn batch-disarm"
                            onclick={handleBatchDisarmAll}
                            disabled={isBusy}
                            title="Disable all connected engine modules"
                    >
                        Disarm All
                    </button>
                </div>
            </div>

            <!-- Toast Notice Bar -->
            {#if noticeMessage}
                <div class="notice-toast" transition:slide={{ duration: 200 }}>
                    <span class="notice-icon">[INFO]</span>
                    <span>{noticeMessage}</span>
                </div>
            {/if}

            <!-- Families Grid -->
            {#if filteredFamilies.length === 0}
                <div class="empty-state">
                    <p>No interconnected module families match your current filter.</p>
                </div>
            {:else}
                <div class="families-grid">
                    {#each filteredFamilies as fam (fam.id)}
                        <div class="family-card" class:multi-active={fam.multiDeploy && fam.activeCount > 1}>
                            <div class="family-card-header">
                                <div class="family-title-wrap">
                                    <span class="family-icon">LINK</span>
                                    <h4 class="family-name">{fam.displayName}</h4>
                                    <span class="member-count-badge">
                                        {fam.activeCount} / {fam.members.length} Active
                                    </span>
                                </div>
                                <span class="deploy-mode-pill" class:simultaneous={fam.multiDeploy}>
                                    {fam.multiDeploy ? "MULTI-DEPLOY ON" : "EXCLUSIVE"}
                                </span>
                            </div>

                            <!-- Controls Row -->
                            <div class="family-controls">
                                <div class="control-col">
                                    <label class="control-label" title="Allow multiple engines in this family to stay on at the same time">
                                        <input
                                                type="checkbox"
                                                checked={fam.multiDeploy}
                                                onchange={() => handleToggleMultiDeploy(fam)}
                                                disabled={isBusy}
                                        />
                                        <span>Run Together (Stack Engines)</span>
                                    </label>

                                    <label class="control-label" title="Copy shared sliders and toggles across sister engines automatically">
                                        <input
                                                type="checkbox"
                                                checked={fam.syncOptions}
                                                onchange={() => handleToggleSync(fam)}
                                                disabled={isBusy}
                                        />
                                        <span>Sync Shared Settings</span>
                                    </label>
                                </div>

                                <div class="card-buttons">
                                    <button
                                            class="card-btn push-btn"
                                            onclick={() => handlePushSync(fam)}
                                            disabled={isBusy}
                                            title="Immediately synchronize settings from primary engine to sisters"
                                    >
                                        Push Options
                                    </button>
                                    <button
                                            class="card-btn deploy-all-btn"
                                            onclick={() => handleDeployTogether(fam)}
                                            disabled={isBusy}
                                            title="Deploy all connected sister modules"
                                    >
                                        Deploy All
                                    </button>
                                    <button
                                            class="card-btn disarm-card-btn"
                                            onclick={() => handleDisarmFamily(fam)}
                                            disabled={isBusy}
                                            title="Disarm all sister modules in this family"
                                    >
                                        Disarm
                                    </button>
                                </div>
                            </div>

                            <!-- Connected Engines & Direct Toggles -->
                            <div class="engine-chips-list">
                                {#each fam.members as member (member.name)}
                                    <button
                                            class="engine-chip"
                                            class:active={member.enabled}
                                            class:engine-lb={member.engine === "LIQUIDBOUNCE"}
                                            class:engine-meteor={member.engine === "METEOR"}
                                            class:engine-wurst={member.engine === "WURST"}
                                            onclick={() => handleToggleMember(fam, member)}
                                            disabled={isBusy}
                                            title="Click to toggle {member.name} ({member.enabled ? 'ON' : 'OFF'})"
                                    >
                                        <span class="engine-tag">
                                            {member.engine === "LIQUIDBOUNCE" ? "LB" : member.engine}
                                        </span>
                                        {#if member.engine !== "CEV" && $moduleEngines.get(member.name) === "cev"}
                                            <span class="badge-cev">CEV</span>
                                        {/if}
                                        {#if member.engine !== "THUNDER" && $moduleEngines.get(member.name) === "thunder"}
                                            <span class="badge-th">THUNDER</span>
                                        {/if}
                                        {#if member.engine !== "ANUBIS" && $moduleEngines.get(member.name) === "anubis"}
                                            <span class="badge-anubis">ANUBIS</span>
                                        {/if}
                                        <!-- The engine tag already says which engine it is -->
                                        <span class="member-module-name">{member.name.replace(/ - (Meteor|Wurst|Script)$/, "")}</span>
                                        <span class="toggle-status-dot" class:on={member.enabled}></span>
                                    </button>
                                {/each}
                            </div>
                        </div>
                    {/each}
                </div>
            {/if}
        </div>
    </WindowPanel>
</ScaledClickGuiContent>

<style lang="scss">
  .interconnect-container {
    display: flex;
    flex-direction: column;
    gap: 14px;
    user-select: none;
  }

  .dashboard-banner {
    display: flex;
    justify-content: space-between;
    align-items: center;
    background: linear-gradient(135deg, rgba(30, 27, 75, 0.7), rgba(24, 24, 37, 0.85));
    border: 1px solid rgba(139, 92, 246, 0.35);
    border-radius: 8px;
    padding: 14px 18px;
    box-shadow: 0 4px 20px rgba(0, 0, 0, 0.4);
    gap: 16px;
    flex-wrap: wrap;
  }

  .banner-title {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 4px;

    h3 {
      margin: 0;
      font-size: 15px;
      font-weight: 700;
      color: #ede9fe;
      letter-spacing: 0.3px;
    }
  }

  .lightning-bolt {
    color: #eab308;
    font-size: 16px;
    filter: drop-shadow(0 0 6px rgba(234, 179, 8, 0.7));
  }

  .version-tag {
    font-size: 9px;
    font-weight: 800;
    padding: 2px 6px;
    border-radius: 4px;
    background: rgba(139, 92, 246, 0.25);
    border: 1px solid rgba(139, 92, 246, 0.5);
    color: #c4b5fd;
    letter-spacing: 0.5px;
  }

  .banner-subtitle {
    margin: 0;
    font-size: 11px;
    color: #94a3b8;
    line-height: 1.4;
    max-width: 520px;

    strong {
      color: #e2e8f0;
    }
  }

  .metrics-row {
    display: flex;
    gap: 8px;
  }

  .metric-card {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 6px;
    padding: 6px 12px;
    min-width: 75px;

    .metric-value {
      font-size: 16px;
      font-weight: 800;
      color: #f8fafc;
    }

    .metric-label {
      font-size: 9px;
      font-weight: 600;
      color: #94a3b8;
      text-transform: uppercase;
      letter-spacing: 0.4px;
    }

    &.highlight-green .metric-value {
      color: #4ade80;
    }

    &.highlight-purple .metric-value {
      color: #c084fc;
    }
  }

  .action-toolbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
    background: rgba(255, 255, 255, 0.02);
    border: 1px solid rgba(255, 255, 255, 0.06);
    border-radius: 6px;
    padding: 8px 12px;
  }

  .search-box {
    position: relative;
    flex: 1;
    min-width: 220px;
  }

  .hub-search-input {
    width: 100%;
    padding: 6px 26px 6px 10px;
    background: rgba(15, 23, 42, 0.6);
    border: 1px solid rgba(139, 92, 246, 0.3);
    border-radius: 4px;
    color: #f1f5f9;
    font-size: 11px;
    box-sizing: border-box;

    &:focus {
      outline: none;
      border-color: #8b5cf6;
      box-shadow: 0 0 8px rgba(139, 92, 246, 0.3);
    }
  }

  .clear-btn {
    position: absolute;
    right: 6px;
    top: 50%;
    transform: translateY(-50%);
    background: transparent;
    border: none;
    color: #94a3b8;
    cursor: pointer;
    font-size: 11px;
  }

  .filter-pills {
    display: flex;
    gap: 4px;
  }

  .pill-btn {
    all: unset;
    font-size: 10px;
    font-weight: 600;
    padding: 4px 10px;
    border-radius: 12px;
    background: rgba(255, 255, 255, 0.05);
    color: #94a3b8;
    cursor: pointer;
    transition: all 0.2s ease;

    &:hover {
      background: rgba(255, 255, 255, 0.1);
      color: #e2e8f0;
    }

    &.active {
      background: #8b5cf6;
      color: #ffffff;
      box-shadow: 0 0 10px rgba(139, 92, 246, 0.4);
    }
  }

  .batch-controls {
    display: flex;
    gap: 6px;
  }

  .batch-btn {
    all: unset;
    font-size: 10px;
    font-weight: 700;
    padding: 4px 8px;
    border-radius: 4px;
    cursor: pointer;
    transition: all 0.2s ease;
    box-sizing: border-box;

    &:disabled {
      opacity: 0.5;
      cursor: not-allowed;
    }

    &.batch-enable {
      background: rgba(16, 185, 129, 0.2);
      border: 1px solid rgba(16, 185, 129, 0.4);
      color: #6ee7b7;

      &:hover:not(:disabled) {
        background: rgba(16, 185, 129, 0.35);
      }
    }

    &.batch-exclusive {
      background: rgba(148, 163, 184, 0.15);
      border: 1px solid rgba(148, 163, 184, 0.3);
      color: #cbd5e1;

      &:hover:not(:disabled) {
        background: rgba(148, 163, 184, 0.25);
      }
    }

    &.batch-sync {
      background: rgba(56, 189, 248, 0.2);
      border: 1px solid rgba(56, 189, 248, 0.4);
      color: #7dd3fc;

      &:hover:not(:disabled) {
        background: rgba(56, 189, 248, 0.35);
      }
    }

    &.batch-disarm {
      background: rgba(239, 68, 68, 0.2);
      border: 1px solid rgba(239, 68, 68, 0.4);
      color: #fca5a5;

      &:hover:not(:disabled) {
        background: rgba(239, 68, 68, 0.35);
      }
    }
  }

  .notice-toast {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 7px 14px;
    border-radius: 6px;
    background: rgba(139, 92, 246, 0.2);
    border: 1px solid rgba(139, 92, 246, 0.5);
    color: #e9d5ff;
    font-size: 11px;
    font-weight: 600;
  }

  .empty-state {
    padding: 30px;
    text-align: center;
    color: #64748b;
    font-size: 13px;
  }

  .families-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
    gap: 12px;
  }

  .family-card {
    background: rgba(20, 20, 32, 0.85);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 8px;
    padding: 12px;
    box-shadow: 0 4px 14px rgba(0, 0, 0, 0.35);
    display: flex;
    flex-direction: column;
    gap: 10px;
    transition: transform 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                border-color 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                box-shadow 0.25s cubic-bezier(0.16, 1, 0.3, 1);

    &:hover {
      border-color: rgba(139, 92, 246, 0.4);
      box-shadow: 0 8px 24px rgba(0, 0, 0, 0.45), 0 0 14px rgba(139, 92, 246, 0.18);
      transform: translateY(-2px);
    }

    &.multi-active {
      border-color: rgba(34, 197, 94, 0.4);
      box-shadow: 0 0 16px rgba(34, 197, 94, 0.15);

      &:hover {
        border-color: rgba(34, 197, 94, 0.6);
        box-shadow: 0 8px 24px rgba(0, 0, 0, 0.45), 0 0 20px rgba(34, 197, 94, 0.25);
      }
    }
  }

  .family-card-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
  }

  .family-title-wrap {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .family-icon {
    color: #ffd700;
    font-size: 12px;
  }

  .family-name {
    margin: 0;
    font-size: 13px;
    font-weight: 700;
    color: #f1f5f9;
  }

  .member-count-badge {
    font-size: 9px;
    font-weight: 700;
    padding: 1px 6px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.06);
    color: #94a3b8;
  }

  .deploy-mode-pill {
    font-size: 8.5px;
    font-weight: 800;
    padding: 2px 6px;
    border-radius: 4px;
    background: rgba(100, 116, 139, 0.25);
    border: 1px solid rgba(100, 116, 139, 0.4);
    color: #94a3b8;
    letter-spacing: 0.4px;

    &.simultaneous {
      background: rgba(34, 197, 94, 0.2);
      border-color: rgba(34, 197, 94, 0.5);
      color: #86efac;
    }
  }

  // Switches on one row, actions below as an even row of buttons
  .family-controls {
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
    background: rgba(255, 255, 255, 0.02);
    border: 1px solid rgba(255, 255, 255, 0.04);
    border-radius: 5px;
    padding: 8px;
  }

  .control-col {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 14px;
  }

  .control-label {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 10px;
    font-weight: 600;
    color: #cbd5e1;
    cursor: pointer;

    input[type="checkbox"] {
      cursor: pointer;
      accent-color: #8b5cf6;
    }
  }

  .card-buttons {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 6px;
  }

  .card-btn {
    all: unset;
    font-size: 10px;
    font-weight: 700;
    padding: 5px 6px;
    text-align: center;
    border-radius: 4px;
    cursor: pointer;
    transition: all 0.2s ease;
    box-sizing: border-box;

    &:disabled {
      opacity: 0.5;
      cursor: not-allowed;
    }

    &.push-btn {
      background: rgba(56, 189, 248, 0.15);
      border: 1px solid rgba(56, 189, 248, 0.35);
      color: #7dd3fc;

      &:hover:not(:disabled) {
        background: rgba(56, 189, 248, 0.25);
      }
    }

    &.deploy-all-btn {
      background: rgba(16, 185, 129, 0.2);
      border: 1px solid rgba(16, 185, 129, 0.4);
      color: #6ee7b7;

      &:hover:not(:disabled) {
        background: rgba(16, 185, 129, 0.35);
      }
    }

    &.disarm-card-btn {
      background: rgba(239, 68, 68, 0.15);
      border: 1px solid rgba(239, 68, 68, 0.35);
      color: #fca5a5;

      &:hover:not(:disabled) {
        background: rgba(239, 68, 68, 0.25);
      }
    }
  }

  .engine-chips-list {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .engine-chip {
    all: unset;
    display: flex;
    align-items: center;
    padding: 5px 8px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.06);
    cursor: pointer;
    font-size: 10px;
    transition: transform 0.22s cubic-bezier(0.16, 1, 0.3, 1),
                background 0.22s cubic-bezier(0.16, 1, 0.3, 1),
                border-color 0.22s cubic-bezier(0.16, 1, 0.3, 1),
                box-shadow 0.22s cubic-bezier(0.16, 1, 0.3, 1);
    box-sizing: border-box;
    will-change: transform;
    position: relative;

    &:hover:not(:disabled) {
      transform: scale(1.04);
      background: rgba(255, 255, 255, 0.08);
      border-color: rgba(139, 92, 246, 0.55);
      box-shadow: 0 0 10px rgba(139, 92, 246, 0.35), 0 2px 8px rgba(0, 0, 0, 0.4);
      z-index: 2;
    }

    &:active:not(:disabled) {
      transform: scale(1.01);
    }

    &.active {
      border-color: rgba(34, 197, 94, 0.5);
      background: rgba(34, 197, 94, 0.08);

      &:hover:not(:disabled) {
        border-color: rgba(34, 197, 94, 0.75);
        box-shadow: 0 0 12px rgba(34, 197, 94, 0.4), 0 2px 8px rgba(0, 0, 0, 0.4);
      }
    }

    &.engine-lb:hover:not(:disabled) {
      border-color: rgba(168, 85, 247, 0.65);
      box-shadow: 0 0 12px rgba(168, 85, 247, 0.4), 0 2px 8px rgba(0, 0, 0, 0.4);
    }

    &.engine-meteor:hover:not(:disabled) {
      border-color: rgba(239, 68, 68, 0.65);
      box-shadow: 0 0 12px rgba(239, 68, 68, 0.4), 0 2px 8px rgba(0, 0, 0, 0.4);
    }

    &.engine-wurst:hover:not(:disabled) {
      border-color: rgba(245, 158, 11, 0.65);
      box-shadow: 0 0 12px rgba(245, 158, 11, 0.4), 0 2px 8px rgba(0, 0, 0, 0.4);
    }
  }

  .engine-tag {
    font-size: 8px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    flex-shrink: 0;
  }

  .badge-cev {
    font-size: 7.5px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: rgba(6, 182, 212, 0.22);
    border: 1px solid rgba(6, 182, 212, 0.6);
    color: #67e8f9;
    margin-left: 4px;
    flex-shrink: 0;
  }

  .badge-th {
    font-size: 7.5px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: rgba(234, 179, 8, 0.25);
    border: 1px solid rgba(234, 179, 8, 0.7);
    color: #fde047;
    margin-left: 4px;
    flex-shrink: 0;
  }

  .badge-anubis {
    font-size: 7.5px;
    font-weight: 800;
    padding: 1px 4px;
    border-radius: 3px;
    background: color-mix(in srgb, var(--engine-anubis-color) 25%, transparent);
    border: 1px solid color-mix(in srgb, var(--engine-anubis-color) 70%, transparent);
    color: color-mix(in srgb, var(--engine-anubis-color) 65%, white);
    margin-left: 4px;
    flex-shrink: 0;
  }

  .member-module-name {
    flex: 1;
    margin: 0 8px;
    color: #e2e8f0;
    font-weight: 500;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    text-align: left;
  }

  .toggle-status-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: #64748b;
    flex-shrink: 0;
    transition: all 0.2s ease;

    &.on {
      background: #22c55e;
      box-shadow: 0 0 6px #22c55e;
    }
  }
</style>
