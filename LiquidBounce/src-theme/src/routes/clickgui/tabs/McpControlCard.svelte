<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {
        getMcpStatus,
        killMcpAgent,
        resumeMcpAgent,
        unlockAllMcpSession,
        updateMcpConfig,
    } from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import type {McpStateChangeEvent} from "../../../integration/events";
    import type {McpScopeName, McpStatusSnapshot, McpTier} from "../../../integration/types";
    import {trackUiTask} from "../../../components/lester_activity_store";

    let { compact = false }: { compact?: boolean } = $props();

    const TIERS: ReadonlyArray<{
        id: Exclude<McpTier, "DISABLED">;
        label: string;
        hint: string;
    }> = [
        { id: "OBSERVE", label: "Observe", hint: "Read-only world, inventory, chat & screenshots" },
        { id: "SURVIVAL", label: "Survival", hint: "Vanilla play, mining, crafting & building" },
        { id: "ASSISTED", label: "Assisted", hint: "Survival + pilots & non-restricted modules" },
        { id: "FULL", label: "Full Agentic", hint: "All 7 scopes + .client / /server commands" },
    ];

    const TIER_BADGE_LABELS: Record<McpTier, string> = {
        DISABLED: "DISABLED (SAFE)",
        OBSERVE: "OBSERVE",
        SURVIVAL: "SURVIVAL",
        ASSISTED: "ASSISTED",
        FULL: "FULL AGENTIC",
    };

    const SCOPES: ReadonlyArray<{
        id: McpScopeName;
        label: string;
        hint: string;
        danger?: boolean;
    }> = [
        { id: "OBSERVE", label: "Observe", hint: "Read world, inventory, entities & screenshots" },
        { id: "INVENTORY", label: "Inventory", hint: "Hotbar, containers, drops & crafting" },
        { id: "WORLD_BUILD", label: "World & Build", hint: "Mine, place, interact & blueprint build" },
        { id: "COMBAT_ENTITY", label: "Combat & Entity", hint: "Aim, attack, use item & plain chat" },
        { id: "NAVIGATION", label: "Navigation", hint: "Walking & basic pathing (gotoXYZ)" },
        { id: "MODULES", label: "Modules", hint: "Toggle modules, settings & pilots" },
        { id: "COMMANDS", label: "Commands", hint: "Raw .client / /server commands (high risk)", danger: true },
    ];

    const LAUNCH_FLAGS: ReadonlyArray<{ label: string; cmd: string }> = [
        { label: "JVM Property", cmd: "-Dmeteorbounce.mcp=survival" },
        { label: "Test Launcher", cmd: "./launch_test.sh --mcp survival" },
        { label: "Full Agentic", cmd: "./launch_agentic.sh" },
    ];

    let status = $state<McpStatusSnapshot | null>(null);
    let loading = $state(true);
    let busy = $state(false);
    let actionError = $state<string | null>(null);
    let extraModuleInput = $state("");
    let copiedSnippet = $state(false);
    let copyTimer: ReturnType<typeof setTimeout> | undefined;
    let destroyed = false;

    const allowedKeys = $derived(
        new Set((status?.allowedDenylistModules ?? []).map((name) => normalizeModuleKey(name)))
    );

    const recentCallsNewestFirst = $derived(
        [...(status?.recentCalls ?? [])].reverse()
    );

    const tierLabel = $derived(
        status ? (TIER_BADGE_LABELS[status.tier] ?? status.tier) : "DISABLED (SAFE)"
    );

    const isHighRisk = $derived(
        Boolean(status?.enabledByLaunchFlag && !status.paused && (status.sessionUnlockAll || status.tier === "FULL"))
    );

    const denylistBypassed = $derived(
        Boolean(status && (status.sessionUnlockAll || status.scopes?.COMMANDS))
    );

    function normalizeModuleKey(raw: string): string {
        return raw.trim().replace(/\s+/g, " ").toLowerCase();
    }

    async function refreshStatus() {
        try {
            const next = await getMcpStatus();
            if (!destroyed) {
                status = next;
                actionError = null;
            }
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Unable to load MCP status";
            }
        } finally {
            if (!destroyed) {
                loading = false;
            }
        }
    }

    async function applyMutation(operation: () => Promise<McpStatusSnapshot>) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        try {
            const next = await trackUiTask("SYNCING MCP", operation, "MCP SYNCED");
            if (destroyed) return;
            status = next;
        } catch (err) {
            if (destroyed) return;
            actionError = err instanceof Error ? err.message : "MCP update failed";
            try {
                const refreshed = await getMcpStatus();
                if (destroyed) return;
                status = refreshed;
            } catch {
                // Keep last known snapshot when refresh fails
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    function selectTier(tier: Exclude<McpTier, "DISABLED">) {
        if (!status?.enabledByLaunchFlag) return;
        void applyMutation(() => updateMcpConfig({ tier }));
    }

    function toggleScope(scopeId: McpScopeName) {
        if (!status?.enabledByLaunchFlag) return;
        const current = status.scopes?.[scopeId] === true;
        void applyMutation(() => updateMcpConfig({ scopes: { [scopeId]: !current } }));
    }

    function toggleDefaultDenylistModule(moduleName: string) {
        if (!status?.enabledByLaunchFlag) return;
        const key = normalizeModuleKey(moduleName);
        const currentlyAllowed = allowedKeys.has(key);
        const nextAllowed = currentlyAllowed
            ? status.allowedDenylistModules.filter((item) => normalizeModuleKey(item) !== key)
            : [...status.allowedDenylistModules, moduleName];
        void applyMutation(() => updateMcpConfig({ allowedDenylistModules: nextAllowed }));
    }

    function addExtraBlockedModule(event?: SubmitEvent) {
        event?.preventDefault();
        if (!status?.enabledByLaunchFlag) return;
        const candidate = extraModuleInput.trim();
        if (!candidate) return;
        const key = normalizeModuleKey(candidate);
        const existingKeys = new Set(status.extraBlockedModules.map((item) => normalizeModuleKey(item)));
        if (existingKeys.has(key)) {
            extraModuleInput = "";
            return;
        }
        const nextBlocked = [...status.extraBlockedModules, candidate];
        extraModuleInput = "";
        void applyMutation(() => updateMcpConfig({ extraBlockedModules: nextBlocked }));
    }

    function removeExtraBlockedModule(moduleName: string) {
        if (!status?.enabledByLaunchFlag) return;
        const key = normalizeModuleKey(moduleName);
        const nextBlocked = status.extraBlockedModules.filter((item) => normalizeModuleKey(item) !== key);
        void applyMutation(() => updateMcpConfig({ extraBlockedModules: nextBlocked }));
    }

    async function copyClientSnippet() {
        const snippet = status?.clientSnippet ?? "";
        if (!snippet) return;
        let copied = false;
        try {
            if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
                await navigator.clipboard.writeText(snippet);
                copied = true;
            }
        } catch {
            copied = false;
        }
        if (!copied && typeof document !== "undefined") {
            try {
                const area = document.createElement("textarea");
                area.value = snippet;
                area.setAttribute("readonly", "true");
                area.style.position = "fixed";
                area.style.opacity = "0";
                document.body.appendChild(area);
                area.select();
                copied = document.execCommand("copy");
                area.remove();
            } catch {
                copied = false;
            }
        }
        if (copied) {
            copiedSnippet = true;
            if (copyTimer !== undefined) clearTimeout(copyTimer);
            copyTimer = setTimeout(() => {
                copiedSnippet = false;
                copyTimer = undefined;
            }, 2200);
        } else {
            actionError = "Clipboard unavailable — copy the JSON snippet manually.";
        }
    }

    function formatCallTime(timestampMs: number): string {
        try {
            return new Date(timestampMs).toLocaleTimeString([], {
                hour12: false,
                hour: "2-digit",
                minute: "2-digit",
                second: "2-digit",
            });
        } catch {
            return "--:--:--";
        }
    }

    onMount(() => {
        destroyed = false;
        void refreshStatus();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
        if (copyTimer !== undefined) {
            clearTimeout(copyTimer);
            copyTimer = undefined;
        }
    });

    listen("mcpStateChange", (event: McpStateChangeEvent) => {
        if (!destroyed) {
            status = event.status;
            loading = false;
        }
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refreshStatus();
        }
    });
</script>

<section class="mcp-card" class:compact class:danger={isHighRisk} aria-label="AI Agent and MCP Bridge">
    <div class="mcp-header">
        <div class="header-copy">
            <div class="title-row">
                <span class="mcp-eyebrow">AI Agent / MCP Bridge</span>
                {#if status?.enabledByLaunchFlag}
                    <span
                        class="status-pill"
                        class:amber={!status.paused && !isHighRisk}
                        class:red={!status.paused && isHighRisk}
                        class:paused={status.paused}
                    >
                        <span class="status-dot"></span>
                        {tierLabel}
                    </span>
                    {#if status.paused}
                        <span class="status-pill paused">PAUSED</span>
                    {/if}
                    {#if status.sessionUnlockAll}
                        <span class="status-pill red">NO DENYLIST</span>
                    {/if}
                {:else}
                    <span class="status-pill safe">DISABLED (SAFE)</span>
                {/if}
            </div>
            <p class="header-desc">
                {#if status?.enabledByLaunchFlag}
                    Localhost stdio/HTTP bridge on <code>127.0.0.1</code>. Token-isolated from internal JCEF controls.
                {:else}
                    Off by default. Normal launches reject <code>/mcp</code> and write no discovery beacon.
                {/if}
            </p>
        </div>

        {#if status?.enabledByLaunchFlag}
            <div class="header-actions">
                {#if status.paused}
                    <button
                        type="button"
                        class="control-btn resume-btn"
                        disabled={busy}
                        onclick={() => applyMutation(resumeMcpAgent)}
                    >
                        Resume
                    </button>
                {:else}
                    <button
                        type="button"
                        class="control-btn stop-btn"
                        disabled={busy}
                        onclick={() => applyMutation(killMcpAgent)}
                    >
                        Emergency Stop
                    </button>
                {/if}
            </div>
        {/if}
    </div>

    {#if actionError}
        <div class="error-banner" role="alert">{actionError}</div>
    {/if}

    {#if loading && !status}
        <div class="loading-note">Checking MCP bridge status...</div>
    {:else if !status?.enabledByLaunchFlag}
        <div class="disabled-box">
            <div class="disabled-lead">
                Launch Minecraft with an explicit MCP opt-in flag to allow an AI client to connect:
            </div>
            <div class="flag-grid">
                {#each LAUNCH_FLAGS as flag (flag.cmd)}
                    <div class="flag-item">
                        <span class="flag-label">{flag.label}</span>
                        <code class="flag-cmd">{flag.cmd}</code>
                    </div>
                {/each}
            </div>
        </div>
    {:else}
        {#if status.activeBuildJob?.active}
            <div class="build-job-banner">
                <span class="build-tag">{status.activeBuildJob.jobType}</span>
                <span class="build-state">
                    {status.activeBuildJob.state} ·
                    {status.activeBuildJob.placedBlocks + status.activeBuildJob.skippedBlocks}/{status.activeBuildJob.totalBlocks} blocks
                </span>
            </div>
        {/if}

        <div class="section">
            <div class="section-label">Permission Tier</div>
            <div class="tier-grid">
                {#each TIERS as tier (tier.id)}
                    <button
                        type="button"
                        class="tier-pill"
                        class:active={status.tier === tier.id}
                        class:full={tier.id === "FULL"}
                        disabled={busy}
                        onclick={() => selectTier(tier.id)}
                        title={tier.hint}
                    >
                        <span class="tier-name">{tier.label}</span>
                        <span class="tier-hint">{tier.hint}</span>
                    </button>
                {/each}
            </div>
        </div>

        <div class="section">
            <div class="section-label">Capability Scopes</div>
            <div class="scope-grid">
                {#each SCOPES as scope (scope.id)}
                    {@const enabled = status.scopes?.[scope.id] === true}
                    <button
                        type="button"
                        role="switch"
                        aria-checked={enabled}
                        class="scope-toggle"
                        class:enabled
                        class:danger-scope={scope.danger}
                        disabled={busy}
                        onclick={() => toggleScope(scope.id)}
                        title={scope.hint}
                    >
                        <span class="scope-meta">
                            <span class="scope-name">{scope.label}</span>
                            <span class="scope-hint">{scope.hint}</span>
                        </span>
                        <span class="switch-track" class:on={enabled} class:danger-on={enabled && scope.danger}>
                            <span class="switch-thumb"></span>
                        </span>
                    </button>
                {/each}
            </div>
        </div>

        <div class="section">
            <div class="section-head">
                <span class="section-label">Protected Modules &amp; Denylist</span>
                {#if denylistBypassed}
                    <span class="inline-note warn">
                        {status.sessionUnlockAll
                            ? "All denylist & custom blocks bypassed this session (password redaction stays active)"
                            : "Default denylist bypassed while Commands is on (custom blocks & password redaction stay active)"}
                    </span>
                {/if}
            </div>

            <div class="denylist-chips">
                {#each status.defaultDenylist as modName (modName)}
                    {@const allowed = allowedKeys.has(normalizeModuleKey(modName))}
                    <button
                        type="button"
                        class="deny-chip"
                        class:allowed
                        disabled={busy}
                        onclick={() => toggleDefaultDenylistModule(modName)}
                        title={allowed ? `Click to re-block ${modName}` : `Click to allow ${modName}`}
                    >
                        <span class="chip-state">{allowed ? "ALLOW" : "BLOCK"}</span>
                        <span>{modName}</span>
                    </button>
                {/each}
            </div>

            <form class="extra-block-form" onsubmit={addExtraBlockedModule}>
                <input
                    type="text"
                    class="extra-input"
                    bind:value={extraModuleInput}
                    placeholder="Add extra blocked module name (e.g. KillAura)"
                    disabled={busy}
                />
                <button
                    type="submit"
                    class="mini-btn"
                    disabled={busy || extraModuleInput.trim().length === 0}
                >
                    Block Module
                </button>
            </form>

            {#if status.extraBlockedModules.length > 0}
                <div class="extra-chips">
                    {#each status.extraBlockedModules as extraMod (extraMod)}
                        <span class="extra-chip">
                            <span>{extraMod}</span>
                            <button
                                type="button"
                                class="chip-remove"
                                disabled={busy}
                                onclick={() => removeExtraBlockedModule(extraMod)}
                                aria-label={`Remove ${extraMod} from extra blocklist`}
                            >
                                ×
                            </button>
                        </span>
                    {/each}
                </div>
            {/if}
        </div>

        <div class="danger-callout" class:active={status.sessionUnlockAll}>
            <div class="danger-copy">
                <div class="danger-title">
                    {status.sessionUnlockAll ? "Session Unlock Active — Denylist Disabled" : "Session-Only Full Override"}
                </div>
                <div class="danger-text">
                    Unlocks all 734 modules &amp; commands until restart. Password reads stay redacted.
                </div>
            </div>
            {#if status.sessionUnlockAll}
                <button
                    type="button"
                    class="control-btn restore-btn"
                    disabled={busy}
                    onclick={() => applyMutation(() => updateMcpConfig({ sessionUnlockAll: false }))}
                >
                    Restore Safe Defaults
                </button>
            {:else}
                <button
                    type="button"
                    class="control-btn unlock-btn"
                    disabled={busy}
                    onclick={() => applyMutation(unlockAllMcpSession)}
                >
                    Enable All (No Denylist) — This Session
                </button>
            {/if}
        </div>

        <div class="bottom-grid">
            <div class="snippet-panel">
                <div class="section-head">
                    <span class="section-label">Zero-Config Stdio Bridge</span>
                    <button type="button" class="mini-btn" onclick={copyClientSnippet}>
                        {copiedSnippet ? "Copied!" : "Copy Config"}
                    </button>
                </div>
                <pre class="snippet-code"><code>{status.clientSnippet}</code></pre>
                {#if status.mcpConfigPath || status.mcpUrl}
                    <div class="endpoint-meta">
                        {#if status.mcpUrl}<span>Endpoint: <code>{status.mcpUrl}</code></span>{/if}
                        {#if status.mcpConfigPath}<span>Beacon: <code>{status.mcpConfigPath}</code></span>{/if}
                    </div>
                {/if}
            </div>

            <div class="audit-panel">
                <div class="section-head">
                    <span class="section-label">Recent Tool Calls</span>
                    <span class="count-pill">{recentCallsNewestFirst.length}</span>
                </div>
                <div class="recent-calls-list">
                    {#if recentCallsNewestFirst.length === 0}
                        <div class="empty-calls">No MCP tool calls recorded in this session yet.</div>
                    {:else}
                        {#each recentCallsNewestFirst as entry, i (`${entry.timestampMs}-${entry.tool}-${i}`)}
                            <div class="audit-row" class:denied={!entry.allowed}>
                                <div class="audit-top">
                                    <span class="audit-tool">{entry.tool}</span>
                                    <span class="audit-badges">
                                        <span class="audit-result" class:ok={entry.allowed}>
                                            {entry.allowed ? "OK" : "DENIED"}
                                        </span>
                                        <span class="audit-time">
                                            {formatCallTime(entry.timestampMs)} · {entry.durationMs}ms
                                        </span>
                                    </span>
                                </div>
                                {#if entry.summary}
                                    <div class="audit-summary">{entry.summary}</div>
                                {/if}
                            </div>
                        {/each}
                    {/if}
                </div>
            </div>
        </div>
    {/if}
</section>

<style lang="scss">
  .mcp-card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    background: linear-gradient(135deg, rgba(24, 15, 48, 0.88), rgba(14, 10, 26, 0.94));
    border: 1px solid var(--glass-border-color);
    border-radius: 8px;
    padding: 14px 16px;
    margin-bottom: 16px;
    color: var(--text-color);

    &.compact {
      margin-bottom: 0;
      padding: 12px 14px;
    }

    &.danger {
      border-color: rgba(239, 68, 68, 0.55);
      box-shadow: inset 0 1px 0 rgba(239, 68, 68, 0.16);
    }
  }

  .mcp-header {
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

  .mcp-eyebrow {
    font-size: 13px;
    font-weight: 700;
    color: #f3e8ff;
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
      color: #e9d5ff;
      background: rgba(255, 255, 255, 0.06);
      padding: 1px 4px;
      border-radius: 3px;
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

    &.safe {
      color: #86efac;
      background: rgba(16, 185, 129, 0.14);
      border: 1px solid rgba(16, 185, 129, 0.4);
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.16);
      border: 1px solid rgba(245, 158, 11, 0.5);

      .status-dot {
        background: #f59e0b;
      }
    }

    &.red {
      color: #fecaca;
      background: rgba(239, 68, 68, 0.18);
      border: 1px solid rgba(239, 68, 68, 0.58);

      .status-dot {
        background: #ef4444;
      }
    }

    &.paused {
      color: #cbd5e1;
      background: rgba(148, 163, 184, 0.14);
      border: 1px solid rgba(148, 163, 184, 0.42);

      .status-dot {
        background: #94a3b8;
      }
    }
  }

  .status-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    flex-shrink: 0;
  }

  .header-actions {
    display: flex;
    align-items: center;
    gap: 8px;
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
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }
  }

  .stop-btn {
    color: #fee2e2;
    background: rgba(220, 38, 38, 0.28);
    border: 1px solid rgba(239, 68, 68, 0.68);

    &:hover:not(:disabled) {
      background: rgba(220, 38, 38, 0.44);
      transform: translateY(-1px);
    }
  }

  .resume-btn {
    color: #d1fae5;
    background: rgba(16, 185, 129, 0.24);
    border: 1px solid rgba(16, 185, 129, 0.62);

    &:hover:not(:disabled) {
      background: rgba(16, 185, 129, 0.38);
      transform: translateY(-1px);
    }
  }

  .unlock-btn {
    color: #ffffff;
    background: linear-gradient(180deg, rgba(220, 38, 38, 0.88), rgba(153, 27, 27, 0.94));
    border: 1px solid rgba(248, 113, 113, 0.85);

    &:hover:not(:disabled) {
      background: linear-gradient(180deg, rgba(239, 68, 68, 0.95), rgba(185, 28, 28, 0.98));
      transform: translateY(-1px);
    }
  }

  .restore-btn {
    color: #e9d5ff;
    background: color-mix(in srgb, var(--accent-color) 32%, rgba(20, 12, 36, 0.9));
    border: 1px solid var(--glass-border-hover-color);

    &:hover:not(:disabled) {
      background: color-mix(in srgb, var(--accent-color) 48%, rgba(20, 12, 36, 0.95));
      transform: translateY(-1px);
    }
  }

  .error-banner {
    font-size: 11px;
    line-height: 1.35;
    color: #fecaca;
    background: rgba(239, 68, 68, 0.14);
    border: 1px solid rgba(239, 68, 68, 0.45);
    border-radius: 5px;
    padding: 7px 10px;
  }

  .loading-note {
    font-size: 11px;
    color: var(--text-dimmed-color);
  }

  .disabled-box {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
    background: rgba(10, 7, 18, 0.72);
    border: 1px solid rgba(168, 85, 247, 0.22);
    border-radius: 6px;
    padding: 10px 12px;
  }

  .disabled-lead {
    font-size: 11px;
    color: var(--text-dimmed-color);
  }

  .flag-grid {
    width: 100%;
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
    gap: 8px;
  }

  .flag-item {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 4px;
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.07);
    border-radius: 5px;
    padding: 7px 9px;
  }

  .flag-label {
    font-size: 9.5px;
    font-weight: 700;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: #c4b5fd;
  }

  .flag-cmd {
    font-family: var(--font-mono);
    font-size: 10.5px;
    color: #f8f4ff;
    user-select: text;
    word-break: break-all;
  }

  .build-job-banner {
    display: flex;
    align-items: center;
    gap: 8px;
    background: rgba(245, 158, 11, 0.12);
    border: 1px solid rgba(245, 158, 11, 0.38);
    border-radius: 5px;
    padding: 6px 10px;
    font-size: 11px;
  }

  .build-tag {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 800;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.2);
    padding: 2px 6px;
    border-radius: 4px;
  }

  .build-state {
    color: #fef3c7;
    font-variant-numeric: tabular-nums;
  }

  .section {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 7px;
  }

  .section-head {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    flex-wrap: wrap;
  }

  .section-label {
    font-size: 10px;
    font-weight: 800;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: #c4b5fd;
  }

  .inline-note.warn {
    font-size: 10px;
    color: #fca5a5;
  }

  .tier-grid {
    width: 100%;
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 7px;
  }

  @media (max-width: 720px) {
    .tier-grid {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
  }

  .tier-pill {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 3px;
    text-align: left;
    font-family: inherit;
    background: rgba(12, 8, 22, 0.78);
    border: 1px solid rgba(168, 85, 247, 0.25);
    border-radius: 6px;
    padding: 8px 10px;
    color: var(--text-color);
    cursor: pointer;
    transition: border-color 0.15s ease, background-color 0.15s ease;

    &:hover:not(:disabled) {
      border-color: var(--glass-border-hover-color);
      background: rgba(34, 20, 62, 0.85);
    }

    &.active {
      border-color: rgba(245, 158, 11, 0.72);
      background: linear-gradient(180deg, rgba(66, 40, 14, 0.55), rgba(24, 15, 42, 0.92));

      .tier-name {
        color: #fde68a;
      }
    }

    &.active.full {
      border-color: rgba(239, 68, 68, 0.8);
      background: linear-gradient(180deg, rgba(68, 14, 24, 0.65), rgba(24, 10, 22, 0.94));

      .tier-name {
        color: #fecaca;
      }
    }

    &:disabled {
      opacity: 0.6;
      cursor: default;
    }
  }

  .tier-name {
    font-size: 11.5px;
    font-weight: 700;
  }

  .tier-hint {
    font-size: 9.5px;
    line-height: 1.28;
    color: var(--text-dimmed-color);
  }

  .scope-grid {
    width: 100%;
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(195px, 1fr));
    gap: 7px;
  }

  .scope-toggle {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    text-align: left;
    font-family: inherit;
    background: rgba(12, 8, 22, 0.76);
    border: 1px solid rgba(168, 85, 247, 0.22);
    border-radius: 6px;
    padding: 7px 10px;
    color: var(--text-color);
    cursor: pointer;
    transition: border-color 0.15s ease, background-color 0.15s ease;

    &:hover:not(:disabled) {
      border-color: var(--glass-border-hover-color);
    }

    &.enabled {
      border-color: color-mix(in srgb, var(--accent-color) 62%, rgba(255, 255, 255, 0.14));
      background: rgba(40, 22, 74, 0.55);
    }

    &.enabled.danger-scope {
      border-color: rgba(239, 68, 68, 0.58);
      background: rgba(58, 16, 26, 0.55);
    }

    &:disabled {
      opacity: 0.6;
      cursor: default;
    }
  }

  .scope-meta {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
    min-width: 0;
  }

  .scope-name {
    font-size: 11px;
    font-weight: 700;
  }

  .scope-hint {
    font-size: 9.5px;
    line-height: 1.25;
    color: var(--text-dimmed-color);
  }

  .switch-track {
    position: relative;
    width: 28px;
    height: 15px;
    border-radius: 999px;
    flex-shrink: 0;
    background: rgba(255, 255, 255, 0.16);
    border: 1px solid rgba(255, 255, 255, 0.16);
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &.on {
      background: color-mix(in srgb, var(--accent-color) 72%, #1a0b2e);
      border-color: color-mix(in srgb, var(--accent-color) 80%, white);
    }

    &.danger-on {
      background: rgba(220, 38, 38, 0.85);
      border-color: rgba(248, 113, 113, 0.9);
    }
  }

  .switch-thumb {
    position: absolute;
    top: 1px;
    left: 1px;
    width: 11px;
    height: 11px;
    border-radius: 50%;
    background: #ffffff;
    transition: transform 0.15s ease;
  }

  .switch-track.on .switch-thumb {
    transform: translateX(13px);
  }

  .denylist-chips,
  .extra-chips {
    width: 100%;
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .deny-chip {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    width: fit-content;
    font-family: inherit;
    font-size: 10.5px;
    font-weight: 600;
    padding: 4px 8px;
    border-radius: 5px;
    background: rgba(239, 68, 68, 0.12);
    border: 1px solid rgba(239, 68, 68, 0.38);
    color: #fecaca;
    cursor: pointer;

    &.allowed {
      background: rgba(16, 185, 129, 0.14);
      border-color: rgba(16, 185, 129, 0.45);
      color: #a7f3d0;
    }

    &:hover:not(:disabled) {
      filter: brightness(1.12);
    }

    &:disabled {
      opacity: 0.6;
      cursor: default;
    }
  }

  .chip-state {
    font-family: var(--font-mono);
    font-size: 8.5px;
    font-weight: 800;
    letter-spacing: 0.04em;
    opacity: 0.9;
  }

  .extra-block-form {
    width: 100%;
    display: flex;
    gap: 8px;
  }

  .extra-input {
    flex: 1 1 auto;
    min-width: 0;
    font-family: inherit;
    font-size: 11px;
    color: var(--text-color);
    background: rgba(9, 6, 18, 0.85);
    border: 1px solid rgba(168, 85, 247, 0.35);
    border-radius: 5px;
    padding: 6px 9px;

    &:focus {
      outline: none;
      border-color: var(--accent-color);
    }
  }

  .mini-btn {
    font-family: inherit;
    font-size: 10.5px;
    font-weight: 700;
    color: #f3e8ff;
    background: color-mix(in srgb, var(--accent-color) 62%, rgba(20, 12, 38, 0.95));
    border: 1px solid var(--glass-border-hover-color);
    border-radius: 5px;
    padding: 5px 10px;
    white-space: nowrap;
    cursor: pointer;

    &:hover:not(:disabled) {
      background: color-mix(in srgb, var(--accent-color) 82%, rgba(20, 12, 38, 0.95));
    }

    &:disabled {
      opacity: 0.5;
      cursor: default;
    }
  }

  .extra-chip {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    width: fit-content;
    font-size: 10.5px;
    font-weight: 600;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.14);
    border: 1px solid rgba(245, 158, 11, 0.42);
    border-radius: 5px;
    padding: 3px 8px;
  }

  .chip-remove {
    background: transparent;
    border: none;
    color: inherit;
    font-size: 13px;
    line-height: 1;
    padding: 0 2px;
    cursor: pointer;

    &:hover:not(:disabled) {
      color: #ffffff;
    }
  }

  .danger-callout {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    background: linear-gradient(135deg, rgba(58, 12, 22, 0.72), rgba(26, 8, 16, 0.88));
    border: 1px solid rgba(239, 68, 68, 0.52);
    border-radius: 6px;
    padding: 10px 12px;

    &.active {
      border-color: rgba(248, 113, 113, 0.85);
      background: linear-gradient(135deg, rgba(84, 15, 28, 0.84), rgba(34, 8, 18, 0.94));
    }
  }

  .danger-copy {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
    flex: 1 1 240px;
  }

  .danger-title {
    font-size: 11.5px;
    font-weight: 700;
    color: #fecaca;
  }

  .danger-text {
    font-size: 10.5px;
    line-height: 1.35;
    color: #fca5a5;
  }

  .bottom-grid {
    width: 100%;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  @media (max-width: 720px) {
    .bottom-grid {
      grid-template-columns: 1fr;
    }
  }

  .snippet-panel,
  .audit-panel {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 7px;
    background: rgba(10, 7, 18, 0.76);
    border: 1px solid rgba(168, 85, 247, 0.22);
    border-radius: 6px;
    padding: 9px 11px;
    min-width: 0;
  }

  .snippet-code {
    width: 100%;
    margin: 0;
    padding: 8px 9px;
    box-sizing: border-box;
    border-radius: 5px;
    background: rgba(4, 3, 10, 0.88);
    border: 1px solid rgba(255, 255, 255, 0.08);
    font-family: var(--font-mono);
    font-size: 10px;
    line-height: 1.4;
    color: #e9d5ff;
    overflow-x: auto;
    max-height: 130px;
    user-select: text;
  }

  .endpoint-meta {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
    font-size: 9.5px;
    color: var(--text-dimmed-color);
    word-break: break-all;

    code {
      font-family: var(--font-mono);
      color: #ddd6fe;
      user-select: text;
    }
  }

  .count-pill {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 700;
    color: #ddd6fe;
    background: rgba(168, 85, 247, 0.2);
    border: 1px solid rgba(168, 85, 247, 0.4);
    border-radius: 999px;
    padding: 1px 7px;
  }

  .recent-calls-list {
    width: 100%;
    max-height: 165px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 5px;
    padding-right: 2px;
  }

  .empty-calls {
    font-size: 10.5px;
    color: var(--text-dimmed-color);
    opacity: 0.78;
    padding: 6px 0;
  }

  .audit-row {
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.07);
    border-radius: 4px;
    padding: 5px 7px;

    &.denied {
      border-color: rgba(239, 68, 68, 0.36);
      background: rgba(239, 68, 68, 0.08);
    }
  }

  .audit-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
  }

  .audit-tool {
    font-family: var(--font-mono);
    font-size: 10px;
    font-weight: 700;
    color: #f3e8ff;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .audit-badges {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    flex-shrink: 0;
  }

  .audit-result {
    font-family: var(--font-mono);
    font-size: 8.5px;
    font-weight: 800;
    padding: 1px 5px;
    border-radius: 3px;
    color: #fecaca;
    background: rgba(239, 68, 68, 0.2);

    &.ok {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.2);
    }
  }

  .audit-time {
    font-family: var(--font-mono);
    font-size: 9px;
    color: var(--text-dimmed-color);
    font-variant-numeric: tabular-nums;
  }

  .audit-summary {
    margin-top: 2px;
    font-size: 9.5px;
    line-height: 1.3;
    color: var(--text-dimmed-color);
    word-break: break-word;
  }
</style>
