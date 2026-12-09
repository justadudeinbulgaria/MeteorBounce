<script lang="ts">
    import { onDestroy, onMount } from "svelte";
    import { listen } from "../../../integration/ws";
    import { trackUiTask } from "../../../components/lester_activity_store";
    import {
        createStarterScript,
        formatScriptDirectory,
        formatScriptLoadedAt,
        getScriptBadgeMeta,
        getScriptsSnapshot,
        isScriptEnabledState,
        reloadAllScripts,
        sortScriptsForDisplay,
        summarizeScripts,
        toggleScriptEnabled,
        type ScriptInfo,
        type ScriptManagerSnapshot,
    } from "./scripts_helpers";

    let { compact = false }: { compact?: boolean } = $props();

    let snapshot = $state<ScriptManagerSnapshot | null>(null);
    let loading = $state(true);
    let busy = $state(false);
    let actionError = $state<string | null>(null);
    let destroyed = false;

    const summary = $derived(summarizeScripts(snapshot));
    const orderedScripts = $derived(sortScriptsForDisplay(snapshot?.scripts ?? []));
    const displayDir = $derived(formatScriptDirectory(snapshot?.scriptsDir ?? ""));

    async function refreshSnapshot() {
        try {
            const next = await getScriptsSnapshot();
            if (!destroyed) {
                snapshot = next;
                actionError = null;
            }
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Unable to load JS scripts status";
            }
        } finally {
            if (!destroyed) {
                loading = false;
            }
        }
    }

    async function runScriptAction(
        label: string,
        doneLabel: string,
        operation: () => Promise<ScriptManagerSnapshot>,
    ) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        try {
            const next = await trackUiTask(label, operation, doneLabel, "terminal");
            if (destroyed) return;
            snapshot = next;
        } catch (err) {
            if (destroyed) return;
            actionError = err instanceof Error ? err.message : "Script operation failed";
            try {
                const refreshed = await getScriptsSnapshot();
                if (!destroyed) {
                    snapshot = refreshed;
                }
            } catch {
                // Keep last known snapshot when refresh fails
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    function handleReload() {
        void runScriptAction("RELOADING SCRIPTS", "SCRIPTS RELOADED", () => reloadAllScripts());
    }

    function handleCreateStarter() {
        void runScriptAction("CREATING SCRIPT", "STARTER CREATED", () => createStarterScript());
    }

    function handleToggleScript(item: ScriptInfo) {
        const nextEnabled = !isScriptEnabledState(item.state);
        const taskLabel = nextEnabled ? "ENABLING SCRIPT" : "DISABLING SCRIPT";
        const doneLabel = nextEnabled ? "SCRIPT ENABLED" : "SCRIPT DISABLED";
        void runScriptAction(taskLabel, doneLabel, () => toggleScriptEnabled(item.fileName, nextEnabled));
    }

    onMount(() => {
        destroyed = false;
        void refreshSnapshot();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refreshSnapshot();
        }
    });

    listen("refreshArrayList", () => {
        if (!destroyed && !busy) {
            void refreshSnapshot();
        }
    });
</script>

<section class="scripts-card" class:compact class:has-errors={summary.error > 0} aria-label="Hot-Reloadable JS Scripts">
    <div class="scripts-header">
        <div class="header-copy">
            <div class="title-row">
                <span class="scripts-eyebrow">Rhino JS Scripts</span>
                {#if snapshot?.watchActive}
                    <span class="status-pill cyan">
                        <span class="status-dot"></span>
                        Hot-Reload Watching
                    </span>
                {:else}
                    <span class="status-pill amber">
                        <span class="status-dot"></span>
                        Watcher Idle
                    </span>
                {/if}
                {#if summary.loaded > 0}
                    <span class="status-pill emerald">{summary.loaded} LOADED</span>
                {/if}
                {#if summary.error > 0}
                    <span class="status-pill rose">{summary.error} ERROR</span>
                {/if}
            </div>
            <p class="header-desc">
                Sandboxed ES6 scripts with automatic file hot-reload and runaway-loop watchdog.
                Run commands via <code>.mb scripts run &lt;cmd&gt;</code>.
            </p>
            <div class="dir-row">
                <span class="dir-label">Scripts Dir</span>
                <code class="dir-badge" title={snapshot?.scriptsDir || "scripts/"}>{displayDir}</code>
            </div>
        </div>

        <div class="header-actions">
            <button
                type="button"
                class="control-btn reload-btn"
                disabled={busy}
                onclick={handleReload}
            >
                Reload
            </button>
            <button
                type="button"
                class="control-btn starter-btn"
                disabled={busy}
                onclick={handleCreateStarter}
            >
                + Starter Script
            </button>
        </div>
    </div>

    {#if actionError}
        <div class="error-banner" role="alert">{actionError}</div>
    {/if}

    {#if loading && !snapshot}
        <div class="loading-note">Scanning scripts folder...</div>
    {:else}
        <div class="metrics-strip">
            <span class="metric-chip"><strong>{summary.total}</strong> files</span>
            <span class="metric-chip emerald"><strong>{summary.loaded}</strong> loaded</span>
            <span class="metric-chip amber"><strong>{summary.disabled}</strong> disabled</span>
            <span class="metric-chip rose"><strong>{summary.error}</strong> errors</span>
            <span class="metric-chip cyan"><strong>{summary.totalModules}</strong> modules</span>
            <span class="metric-chip"><strong>{summary.totalCommands}</strong> commands</span>
        </div>

        {#if orderedScripts.length === 0}
            <div class="empty-box">
                <div class="empty-title">No JS scripts discovered yet</div>
                <div class="empty-hint">
                    Click <strong>+ Starter Script</strong> to create a live module + command script, or drop
                    <code>.js</code> files into <code>{displayDir}</code>.
                </div>
            </div>
        {:else}
            <div class="script-list">
                {#each orderedScripts as item (item.fileName)}
                    {@const badge = getScriptBadgeMeta(item.state)}
                    {@const enabled = isScriptEnabledState(item.state)}
                    <div class="script-row" class:is-error={item.state === "ERROR"} class:is-disabled={item.state === "DISABLED"}>
                        <div class="script-main">
                            <div class="script-top">
                                <div class="script-identity">
                                    <span class="script-name">{item.name}</span>
                                    <code class="script-file">{item.fileName}</code>
                                    <span class="status-pill {badge.tone}">
                                        <span class="status-dot"></span>
                                        {badge.label}
                                    </span>
                                </div>

                                <div class="script-controls">
                                    <span class="count-pill" title="Registered ClickGUI modules">
                                        {item.moduleNames.length} mod{item.moduleNames.length === 1 ? "" : "s"}
                                    </span>
                                    <span class="count-pill cyan-count" title="Registered .mb scripts commands">
                                        {item.commandNames.length} cmd{item.commandNames.length === 1 ? "" : "s"}
                                    </span>
                                    <button
                                        type="button"
                                        role="switch"
                                        aria-checked={enabled}
                                        aria-label={enabled ? `Disable ${item.name}` : `Enable ${item.name}`}
                                        class="toggle-btn"
                                        disabled={busy}
                                        onclick={() => handleToggleScript(item)}
                                        title={enabled ? `Disable ${item.fileName}` : `Enable ${item.fileName}`}
                                    >
                                        <span class="switch-track" class:on={enabled} class:err-on={item.state === "ERROR"}>
                                            <span class="switch-thumb"></span>
                                        </span>
                                    </button>
                                </div>
                            </div>

                            {#if item.moduleNames.length > 0 || item.commandNames.length > 0 || item.lastLoadedAtMs > 0}
                                <div class="script-meta-row">
                                    {#each item.moduleNames as modName (modName)}
                                        <span class="entity-chip mod-chip">MOD · {modName}</span>
                                    {/each}
                                    {#each item.commandNames as cmdName (cmdName)}
                                        <span class="entity-chip cmd-chip">CMD · {cmdName}</span>
                                    {/each}
                                    {#if item.lastLoadedAtMs > 0}
                                        <span class="loaded-time">Loaded {formatScriptLoadedAt(item.lastLoadedAtMs)}</span>
                                    {/if}
                                </div>
                            {/if}

                            {#if item.error}
                                <div class="script-error" role="status">{item.error}</div>
                            {/if}
                        </div>
                    </div>
                {/each}
            </div>
        {/if}
    {/if}
</section>

<style lang="scss">
  .scripts-card {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 12px;
    background: linear-gradient(135deg, #101724, #0b1019);
    border: 1px solid rgba(56, 189, 248, 0.24);
    border-radius: 8px;
    padding: 14px 16px;
    margin-bottom: 16px;
    color: var(--text-color);

    &.compact {
      margin-bottom: 0;
      padding: 12px 14px;
    }

    &.has-errors {
      border-color: rgba(244, 63, 94, 0.48);
      box-shadow: inset 0 1px 0 rgba(244, 63, 94, 0.14);
    }
  }

  .scripts-header {
    width: 100%;
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 5px;
    min-width: 0;
    flex: 1 1 280px;
  }

  .title-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px;
  }

  .scripts-eyebrow {
    font-size: 13px;
    font-weight: 700;
    color: #e2e8f0;
    letter-spacing: -0.01em;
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

  .dir-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
  }

  .dir-label {
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.05em;
    text-transform: uppercase;
    color: #94a3b8;
  }

  .dir-badge {
    font-family: var(--font-mono);
    font-size: 10px;
    color: #cbd5e1;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.24);
    border-radius: 4px;
    padding: 2px 7px;
    user-select: text;
    word-break: break-all;
  }

  .header-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .control-btn {
    font-family: inherit;
    font-size: 11px;
    font-weight: 700;
    border-radius: 5px;
    padding: 6px 11px;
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
  }

  .reload-btn {
    color: #cffafe;
    background: rgba(6, 182, 212, 0.2);
    border: 1px solid rgba(34, 211, 238, 0.52);

    &:hover:not(:disabled) {
      background: rgba(6, 182, 212, 0.34);
      transform: translateY(-1px);
    }
  }

  .starter-btn {
    color: #d1fae5;
    background: rgba(16, 185, 129, 0.22);
    border: 1px solid rgba(52, 211, 153, 0.56);

    &:hover:not(:disabled) {
      background: rgba(16, 185, 129, 0.36);
      transform: translateY(-1px);
    }
  }

  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    width: fit-content;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.04em;
    white-space: nowrap;

    &.emerald {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.15);
      border: 1px solid rgba(16, 185, 129, 0.45);

      .status-dot {
        background: #10b981;
      }
    }

    &.cyan {
      color: #a5f3fc;
      background: rgba(6, 182, 212, 0.16);
      border: 1px solid rgba(34, 211, 238, 0.48);

      .status-dot {
        background: #22d3ee;
      }
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.16);
      border: 1px solid rgba(245, 158, 11, 0.48);

      .status-dot {
        background: #f59e0b;
      }
    }

    &.rose {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.18);
      border: 1px solid rgba(244, 63, 94, 0.56);

      .status-dot {
        background: #f43f5e;
      }
    }
  }

  .status-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    flex-shrink: 0;
  }

  .error-banner {
    width: 100%;
    box-sizing: border-box;
    font-size: 11px;
    line-height: 1.35;
    color: #fecdd3;
    background: rgba(244, 63, 94, 0.14);
    border: 1px solid rgba(244, 63, 94, 0.45);
    border-radius: 5px;
    padding: 7px 10px;
  }

  .loading-note {
    font-size: 11px;
    color: var(--text-dimmed-color);
  }

  .metrics-strip {
    width: 100%;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
  }

  .metric-chip {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-size: 10px;
    color: #cbd5e1;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
    border-radius: 4px;
    padding: 3px 7px;
    font-variant-numeric: tabular-nums;

    strong {
      color: #f8fafc;
    }

    &.emerald strong {
      color: #6ee7b7;
    }

    &.amber strong {
      color: #fcd34d;
    }

    &.rose strong {
      color: #fda4af;
    }

    &.cyan strong {
      color: #67e8f9;
    }
  }

  .empty-box {
    width: 100%;
    box-sizing: border-box;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 4px;
    background: #0b1019;
    border: 1px dashed rgba(148, 163, 184, 0.28);
    border-radius: 6px;
    padding: 12px 14px;
  }

  .empty-title {
    font-size: 11.5px;
    font-weight: 700;
    color: #e2e8f0;
  }

  .empty-hint {
    font-size: 10.5px;
    line-height: 1.35;
    color: var(--text-dimmed-color);

    code {
      font-family: var(--font-mono);
      font-size: 10px;
      color: #a5f3fc;
    }
  }

  .script-list {
    width: 100%;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 7px;
  }

  .script-row {
    width: 100%;
    box-sizing: border-box;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
    border-radius: 6px;
    padding: 9px 11px;

    &.is-error {
      border-color: rgba(244, 63, 94, 0.46);
      background: rgba(34, 14, 24, 0.72);
    }

    &.is-disabled {
      opacity: 0.84;
      border-color: rgba(245, 158, 11, 0.24);
    }
  }

  .script-main {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
    width: 100%;
  }

  .script-top {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }

  .script-identity {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px;
    min-width: 0;
  }

  .script-name {
    font-size: 12px;
    font-weight: 700;
    color: #f1f5f9;
  }

  .script-file {
    font-family: var(--font-mono);
    font-size: 10px;
    color: #94a3b8;
    background: #101724;
    border: 1px solid rgba(148, 163, 184, 0.18);
    border-radius: 4px;
    padding: 1px 6px;
  }

  .script-controls {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-shrink: 0;
  }

  .count-pill {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 700;
    color: #cbd5e1;
    background: #101724;
    border: 1px solid rgba(148, 163, 184, 0.26);
    border-radius: 999px;
    padding: 2px 7px;
    font-variant-numeric: tabular-nums;

    &.cyan-count {
      color: #a5f3fc;
      border-color: rgba(34, 211, 238, 0.34);
    }
  }

  .toggle-btn {
    display: inline-flex;
    align-items: center;
    padding: 0;
    background: transparent;
    border: none;
    cursor: pointer;

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }

    &:focus-visible {
      outline: 2px solid #22d3ee;
      outline-offset: 2px;
      border-radius: 999px;
    }
  }

  .switch-track {
    position: relative;
    width: 30px;
    height: 16px;
    border-radius: 999px;
    background: rgba(148, 163, 184, 0.22);
    border: 1px solid rgba(148, 163, 184, 0.32);
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &.on {
      background: rgba(16, 185, 129, 0.65);
      border-color: rgba(52, 211, 153, 0.85);
    }

    &.err-on {
      background: rgba(244, 63, 94, 0.68);
      border-color: rgba(251, 113, 133, 0.88);
    }
  }

  .switch-thumb {
    position: absolute;
    top: 1px;
    left: 1px;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: #ffffff;
    transition: transform 0.15s ease;
  }

  .switch-track.on .switch-thumb {
    transform: translateX(14px);
  }

  .script-meta-row {
    width: 100%;
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px;
  }

  .entity-chip {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 700;
    border-radius: 4px;
    padding: 2px 6px;

    &.mod-chip {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.12);
      border: 1px solid rgba(16, 185, 129, 0.3);
    }

    &.cmd-chip {
      color: #a5f3fc;
      background: rgba(6, 182, 212, 0.12);
      border: 1px solid rgba(34, 211, 238, 0.3);
    }
  }

  .loaded-time {
    margin-left: auto;
    font-family: var(--font-mono);
    font-size: 9px;
    color: var(--text-dimmed-color);
    font-variant-numeric: tabular-nums;
  }

  .script-error {
    width: 100%;
    box-sizing: border-box;
    font-family: var(--font-mono);
    font-size: 10px;
    line-height: 1.35;
    color: #fecdd3;
    background: rgba(244, 63, 94, 0.12);
    border: 1px solid rgba(244, 63, 94, 0.36);
    border-radius: 4px;
    padding: 5px 8px;
    word-break: break-word;
    user-select: text;
  }
</style>
