<script lang="ts">
    import {fade} from "svelte/transition";
    import {onDestroy, onMount} from "svelte";
    import {
        ADAPT_STRICTNESS_LEVELS,
        ANTI_CHEAT_PROFILES,
        HYGIENE_RULES,
        getAntiCheatChipState,
        getAntiCheatStatus,
        probeAntiCheatPlugins,
        restoreAntiCheatDefaults,
        setAntiCheatExempt,
        updateAntiCheatConfig,
        type AntiCheatStatusPayload,
        type HygieneToggleKey
    } from "../../integration/anticheat";
    import {listen} from "../../integration/ws";
    import {antiCheatPanelOpen} from "./clickgui_store";
    import {beginUiTask, cancelUiTask, finishUiTask} from "../../components/lester_activity_store";

    let status = $state<AntiCheatStatusPayload | null>(null);
    let loading = $state(true);
    let busy = $state(false);
    let probing = $state(false);
    let actionError = $state<string | null>(null);
    let exemptInput = $state("");
    let nowMs = $state(Date.now());
    let modalEl = $state<HTMLDivElement | null>(null);
    let destroyed = false;

    let chipState = $derived(getAntiCheatChipState(status));
    let confidenceClamped = $derived(
        Math.max(0, Math.min(100, Math.round(status?.confidence ?? 0)))
    );
    let activeStrictnessMeta = $derived(
        ADAPT_STRICTNESS_LEVELS.find((item) => item.id === status?.strictness) ?? ADAPT_STRICTNESS_LEVELS[1]
    );
    let recentEventsNewestFirst = $derived(
        [...(status?.recentEvents ?? [])].sort((a, b) => b.timestampMs - a.timestampMs)
    );
    let hasTimedPause = $derived(
        status?.pausedModules.some((m) => m.resumeAtMs !== null) ?? false
    );

    $effect(() => {
        if (!hasTimedPause) return;
        nowMs = Date.now();
        const timer = setInterval(() => {
            nowMs = Date.now();
        }, 1000);
        return () => clearInterval(timer);
    });

    function close() {
        $antiCheatPanelOpen = false;
    }

    function handleKeyDown(e: KeyboardEvent) {
        if (e.key === "Escape") {
            e.preventDefault();
            close();
        }
    }

    async function refreshStatus(manual = false) {
        if (destroyed) return;
        if (manual) {
            if (busy) return;
            busy = true;
            actionError = null;
        }
        try {
            const next = await getAntiCheatStatus();
            if (destroyed) return;
            if (next) {
                status = next;
                actionError = null;
            } else if (manual || !status) {
                actionError = "Unable to load Anti-Cheat status from the client.";
            }
        } finally {
            if (!destroyed) {
                loading = false;
                if (manual) {
                    busy = false;
                }
            }
        }
    }

    async function runMutation(
        operation: () => Promise<AntiCheatStatusPayload | null>,
        errorMessage: string,
        taskLabel = "ADAPTING AC",
        doneLabel = "AC SYNCED"
    ): Promise<boolean> {
        if (busy || destroyed) return false;
        busy = true;
        actionError = null;
        const taskId = "anticheat-panel-op";
        beginUiTask(taskId, taskLabel, "radar");
        try {
            const next = await operation();
            if (destroyed) {
                cancelUiTask(taskId);
                return false;
            }
            if (next) {
                status = next;
                finishUiTask(taskId, doneLabel, "radar");
                return true;
            } else {
                actionError = errorMessage;
                cancelUiTask(taskId);
                return false;
            }
        } catch (err) {
            cancelUiTask(taskId);
            throw err;
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    function toggleAdapt() {
        if (!status) return;
        void runMutation(
            () => updateAntiCheatConfig({adaptEnabled: !status!.adaptEnabled}),
            "Failed to toggle Active Adapt.",
            !status.adaptEnabled ? "ENABLING ADAPT" : "DISABLING ADAPT",
            "ADAPT SYNCED"
        );
    }

    function selectProfile(profileId: string) {
        if (!status || status.manualProfileId === profileId) return;
        void runMutation(
            () => updateAntiCheatConfig({manualProfile: profileId}),
            "Failed to update profile override.",
            "SWITCHING AC",
            "PROFILE SET"
        );
    }

    function selectStrictness(strictnessId: string) {
        if (!status || status.strictness === strictnessId) return;
        void runMutation(
            () => updateAntiCheatConfig({strictness: strictnessId}),
            "Failed to update adaptation strictness.",
            "TUNING STRICT",
            "STRICTNESS SET"
        );
    }

    function toggleHygiene(ruleKey: HygieneToggleKey) {
        if (!status) return;
        const current = status.hygiene[ruleKey];
        void runMutation(
            () => updateAntiCheatConfig({hygiene: {[ruleKey]: !current}}),
            "Failed to update packet hygiene setting.",
            "SYNCING HYGIENE",
            "HYGIENE SAVED"
        );
    }

    async function handleProbePlugins() {
        if (busy || probing || destroyed) return;
        probing = true;
        busy = true;
        actionError = null;
        const taskId = "anticheat-probe-op";
        beginUiTask(taskId, "PROBING SERVER", "radar");
        try {
            const next = await probeAntiCheatPlugins();
            if (destroyed) {
                cancelUiTask(taskId);
                return;
            }
            if (next) {
                status = next;
                finishUiTask(taskId, "PROBE DONE", "radar");
            } else {
                actionError = "Plugin probe failed or is unavailable right now.";
                cancelUiTask(taskId);
            }
        } catch (err) {
            cancelUiTask(taskId);
            throw err;
        } finally {
            if (!destroyed) {
                probing = false;
                busy = false;
            }
        }
    }

    function handleRestoreDefaults() {
        void runMutation(
            () => restoreAntiCheatDefaults(),
            "Failed to restore snapshotted module settings.",
            "RESTORING AC",
            "DEFAULTS RESTORED"
        );
    }

    async function handleAddExempt(event: SubmitEvent) {
        event.preventDefault();
        if (busy || destroyed) return;
        const candidate = exemptInput.trim();
        if (!candidate) return;
        const ok = await runMutation(
            () => setAntiCheatExempt(candidate, true),
            `Failed to exempt ${candidate}.`
        );
        if (ok && !destroyed) {
            exemptInput = "";
        }
    }

    function handleExemptModule(moduleName: string, exempt: boolean) {
        void runMutation(
            () => setAntiCheatExempt(moduleName, exempt),
            `Failed to update exempt status for ${moduleName}.`
        );
    }

    function formatTime(timestampMs: number): string {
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

    function formatResumeNote(resumeAtMs: number | null, currentNowMs: number): string {
        if (resumeAtMs === null) return "Manual re-enable";
        const remainingSec = Math.max(0, Math.ceil((resumeAtMs - currentNowMs) / 1000));
        return remainingSec > 0 ? `Resumes in ${remainingSec}s` : "Resuming…";
    }

    onMount(() => {
        destroyed = false;
        modalEl?.focus();
        void refreshStatus();
        return () => {
            destroyed = true;
        };
    });

    // Esc also closes the ClickGUI screen itself; the overlay must not come back on the next open
    onDestroy(() => {
        destroyed = true;
        close();
    });

    listen("antiCheatStatus", (e) => {
        if (!destroyed) {
            status = e.status;
            loading = false;
        }
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refreshStatus();
        }
    });
</script>

<svelte:window onkeydown={handleKeyDown}/>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="backdrop" onclick={close} transition:fade={{duration: 150}}>
    <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
    <div
            class="ac-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="anticheat-modal-title"
            tabindex="-1"
            bind:this={modalEl}
            onclick={(e) => e.stopPropagation()}
    >
        <header class="modal-header">
            <div class="header-left">
                <h2 id="anticheat-modal-title" class="modal-title">Anti-Cheat Identification &amp; Adaptation</h2>
                <div class="header-badges">
                    <span class="profile-badge {chipState}">
                        <span class="badge-dot"></span>
                        <span>{status?.activeProfile ?? "Detecting"}</span>
                        {#if status}
                            <span class="badge-conf">{confidenceClamped}%</span>
                        {/if}
                    </span>
                    {#if status && status.manualProfileId !== "auto"}
                        <span class="tag-pill manual">Manual Override</span>
                    {/if}
                    {#if status}
                        <span class="tag-pill">{status.strictnessLabel}</span>
                    {/if}
                </div>
            </div>

            <div class="header-right">
                <button
                        type="button"
                        role="switch"
                        aria-checked={status?.adaptEnabled ?? false}
                        class="master-switch"
                        class:on={status?.adaptEnabled === true}
                        disabled={busy || !status}
                        onclick={toggleAdapt}
                >
                    <span class="master-copy">
                        <span class="master-label">Active Adapt</span>
                        <span class="master-state">{status?.adaptEnabled ? "ON" : "OFF"}</span>
                    </span>
                    <span class="switch-track" class:emerald={status?.adaptEnabled === true}>
                        <span class="switch-thumb"></span>
                    </span>
                </button>
                <button type="button" class="close-btn" aria-label="Close" onclick={close}>×</button>
            </div>
        </header>

        <div class="modal-body">
            <div class="honesty-banner" role="note">
                Active Adapt aligns module modes, caps &amp; packet hygiene to reduce flags and rubberbands on strict servers. No client can guarantee a true anti-cheat bypass or undetectability.
            </div>

            {#if actionError}
                <div class="error-banner" role="alert">{actionError}</div>
            {/if}

            {#if loading && !status}
                <div class="loading-box">Loading live anti-cheat telemetry…</div>
            {:else if status}
                <!-- Section 1: Live Detection & Evidence -->
                <section class="panel-section" aria-label="Live Detection and Evidence">
                    <div class="section-head">
                        <div class="section-title-group">
                            <span class="section-title">Live Detection &amp; Evidence</span>
                            <span class="section-meta">
                                Detected: <strong>{status.detectedProfile}</strong>
                            </span>
                        </div>
                        <div class="section-actions">
                            <button
                                    type="button"
                                    class="action-btn"
                                    disabled={busy}
                                    onclick={() => void refreshStatus(true)}
                            >
                                Re-scan
                            </button>
                            <button
                                    type="button"
                                    class="action-btn accent"
                                    disabled={busy || probing}
                                    title="Opt-in: queries server command suggestions for anti-cheat plugin hints"
                                    onclick={handleProbePlugins}
                            >
                                {probing ? "Probing…" : "Probe Plugins"}
                            </button>
                        </div>
                    </div>

                    <div class="confidence-row">
                        <div class="confidence-meta">
                            <span>Detection Confidence</span>
                            <span class="mono-num">{confidenceClamped}%</span>
                        </div>
                        <div class="progress-track" role="progressbar" aria-valuenow={confidenceClamped} aria-valuemin={0} aria-valuemax={100}>
                            <div class="progress-fill" style="width: {confidenceClamped}%;"></div>
                        </div>
                    </div>

                    <div class="telemetry-strip">
                        <div class="telemetry-item">
                            <span class="telemetry-label">Server Brand</span>
                            <span class="telemetry-value">{status.serverBrand ?? "Unknown / Local"}</span>
                        </div>
                        <div class="telemetry-item">
                            <span class="telemetry-label">Ping Transactions</span>
                            <span class="telemetry-value mono-num">{status.pingCount}</span>
                        </div>
                        <div class="telemetry-item">
                            <span class="telemetry-label">Ping Rate</span>
                            <span class="telemetry-value mono-num">{status.pingRateHz.toFixed(1)} Hz</span>
                        </div>
                    </div>

                    {#if status.evidence.length > 0}
                        <div class="evidence-list">
                            {#each status.evidence as item, index (`${item.source}-${item.suggestedProfile}-${index}`)}
                                <span
                                        class="evidence-chip"
                                        title={`Suggests ${item.suggestedProfile} (weight +${item.weight})`}
                                >
                                    <span class="evidence-source">[{item.source}]</span>
                                    <span class="evidence-summary">{item.summary}</span>
                                    <span class="evidence-weight mono-num">(+{item.weight})</span>
                                </span>
                            {/each}
                        </div>
                    {:else}
                        <div class="empty-note">Waiting for multiplayer server signals...</div>
                    {/if}
                </section>

                <!-- Section 2: Profile & Strictness -->
                <section class="panel-section" aria-label="Profile and Strictness">
                    <div class="section-head">
                        <span class="section-title">Profile &amp; Strictness</span>
                        <span class="section-meta">
                            Active: <strong>{status.activeProfile}</strong>
                        </span>
                    </div>

                    <div class="subsection-label">Manual Profile Override</div>
                    <div class="profile-grid" role="group" aria-label="Manual Profile Override">
                        {#each ANTI_CHEAT_PROFILES as profile (profile.id)}
                            <button
                                    type="button"
                                    class="profile-pill"
                                    class:selected={status.manualProfileId === profile.id}
                                    disabled={busy}
                                    onclick={() => selectProfile(profile.id)}
                            >
                                {profile.label}
                            </button>
                        {/each}
                    </div>

                    <div class="subsection-label">Adaptation Strictness</div>
                    <div class="strictness-bar" role="group" aria-label="Adaptation Strictness">
                        {#each ADAPT_STRICTNESS_LEVELS as level (level.id)}
                            <button
                                    type="button"
                                    class="strictness-segment"
                                    class:selected={status.strictness === level.id}
                                    disabled={busy}
                                    onclick={() => selectStrictness(level.id)}
                                    title={level.hint}
                            >
                                {level.label}
                            </button>
                        {/each}
                    </div>
                    <div class="strictness-hint">{activeStrictnessMeta.hint}</div>
                </section>

                <!-- Section 3: Packet Hygiene (Approach C) -->
                <section class="panel-section" aria-label="Packet Hygiene">
                    <div class="section-head">
                        <div class="section-title-group">
                            <span class="section-title">Packet Hygiene</span>
                            <span class="tag-pill" class:emerald-pill={status.adaptEnabled}>
                                {status.adaptEnabled
                                    ? `Active · ${status.hygieneStats.totalSanitized} sanitized`
                                    : "Active when Adapt is ON"}
                            </span>
                        </div>
                    </div>

                    <div class="hygiene-list">
                        {#each HYGIENE_RULES as rule (rule.key)}
                            {@const enabled = status.hygiene[rule.key]}
                            {@const count = rule.getCount(status.hygieneStats)}
                            <button
                                    type="button"
                                    role="switch"
                                    aria-checked={enabled}
                                    class="hygiene-row"
                                    class:enabled
                                    class:standby={!status.adaptEnabled}
                                    disabled={busy}
                                    onclick={() => toggleHygiene(rule.key)}
                            >
                                <span class="hygiene-copy">
                                    <span class="hygiene-name">{rule.label}</span>
                                    <span class="hygiene-desc">{rule.description}</span>
                                </span>
                                <span class="hygiene-right">
                                    <span class="count-badge mono-num" title="Sanitized packets this session">
                                        {count}
                                    </span>
                                    <span class="switch-track compact" class:emerald={enabled && status.adaptEnabled} class:violet={enabled && !status.adaptEnabled}>
                                        <span class="switch-thumb"></span>
                                    </span>
                                </span>
                            </button>
                        {/each}
                    </div>
                </section>

                <!-- Section 4: Active Adaptations & Restore -->
                <section class="panel-section" aria-label="Active Adaptations and Restore">
                    <div class="section-head">
                        <div class="section-title-group">
                            <span class="section-title">Active Adaptations</span>
                            <span class="count-badge mono-num">{status.activeAdaptations.length}</span>
                        </div>
                        <button
                                type="button"
                                class="action-btn restore"
                                disabled={busy}
                                onclick={handleRestoreDefaults}
                        >
                            Restore My Settings
                        </button>
                    </div>

                    {#if status.activeAdaptations.length > 0}
                        <div class="adaptation-list">
                            {#each status.activeAdaptations as record, idx (`${record.module}-${record.setting}-${idx}`)}
                                <div class="adaptation-row">
                                    <div class="adaptation-target">
                                        <span class="adapt-module">{record.module}</span>
                                        <span class="adapt-sep">·</span>
                                        <span class="adapt-setting">{record.setting}</span>
                                        {#if record.userPinned}
                                            <span class="pinned-tag">PINNED</span>
                                        {/if}
                                    </div>
                                    <div class="adaptation-diff mono-num">
                                        <span class="diff-orig">{record.originalValue}</span>
                                        <span class="diff-arrow">→</span>
                                        <span class="diff-applied">{record.appliedValue}</span>
                                    </div>
                                </div>
                            {/each}
                        </div>
                    {:else}
                        <div class="empty-note">
                            {status.adaptEnabled
                                ? "No module setting overrides needed for your currently enabled modules."
                                : "No active overrides. Original settings stay untouched until Active Adapt is enabled."}
                        </div>
                    {/if}
                </section>

                <!-- Section 5: Smart Setback Watchdog & Exempt Pins -->
                <section class="panel-section" aria-label="Smart Setback Watchdog and Exempt Pins">
                    <div class="section-head">
                        <div class="section-title-group">
                            <span class="section-title">Smart Setback Watchdog &amp; Exempt Pins</span>
                            <span class="tag-pill" class:emerald-pill={status.watchdogEnabled}>
                                {status.watchdogEnabled ? `Watchdog ON · ${status.autoResumeCooldownSec}s cooldown` : "Watchdog OFF"}
                            </span>
                        </div>
                    </div>

                    <div class="watchdog-metrics">
                        <div class="metric-tile">
                            <span class="telemetry-label">Real Flags</span>
                            <span class="metric-value mono-num" class:warn-text={status.flagsTotal > 0} class:alert-text={status.flagRatePerMinute >= 15}>
                                {status.flagsTotal}
                            </span>
                        </div>
                        <div class="metric-tile">
                            <span class="telemetry-label">Flag Rate</span>
                            <span class="metric-value mono-num" class:warn-text={status.flagRatePerMinute > 0 && status.flagRatePerMinute < 15} class:alert-text={status.flagRatePerMinute >= 15}>
                                {status.flagRatePerMinute.toFixed(1)}/min
                            </span>
                        </div>
                        <div class="metric-tile">
                            <span class="telemetry-label">Ignored Teleports</span>
                            <span class="metric-value mono-num">{status.ignoredTeleports}</span>
                        </div>
                        <div class="metric-tile">
                            <span class="telemetry-label">Paused Culprits</span>
                            <span class="metric-value mono-num" class:warn-text={status.pausedModules.length > 0}>
                                {status.pausedModules.length}
                            </span>
                        </div>
                    </div>

                    {#if status.pausedModules.length > 0}
                        <div class="subsection-label">Paused Culprit Modules</div>
                        <div class="paused-list">
                            {#each status.pausedModules as paused (paused.module)}
                                <div class="paused-row">
                                    <div class="paused-copy">
                                        <span class="paused-name">{paused.module}</span>
                                        <span class="paused-reason">
                                            {paused.reason} · {formatResumeNote(paused.resumeAtMs, nowMs)}
                                        </span>
                                    </div>
                                    <button
                                            type="button"
                                            class="action-btn mini"
                                            disabled={busy}
                                            onclick={() => handleExemptModule(paused.module, true)}
                                    >
                                        Exempt
                                    </button>
                                </div>
                            {/each}
                        </div>
                    {/if}

                    <div class="subsection-label">Exempt Modules (Never Auto-Paused)</div>
                    <form class="exempt-form" onsubmit={handleAddExempt}>
                        <input
                                type="text"
                                class="exempt-input"
                                bind:value={exemptInput}
                                placeholder="Add exempt module name (e.g. Speed, ElytraFly)"
                                disabled={busy}
                        />
                        <button
                                type="submit"
                                class="action-btn accent"
                                disabled={busy || exemptInput.trim().length === 0}
                        >
                            Add Exempt
                        </button>
                    </form>

                    {#if status.exemptModules.length > 0}
                        <div class="exempt-chips">
                            {#each status.exemptModules as mod (mod)}
                                <span class="exempt-chip">
                                    <span>{mod}</span>
                                    <button
                                            type="button"
                                            class="chip-remove"
                                            aria-label={`Remove ${mod} from exempt list`}
                                            disabled={busy}
                                            onclick={() => handleExemptModule(mod, false)}
                                    >
                                        ×
                                    </button>
                                </span>
                            {/each}
                        </div>
                    {:else}
                        <div class="empty-note">No modules pinned as exempt.</div>
                    {/if}

                    <div class="subsection-label">Recent Watchdog Events</div>
                    {#if recentEventsNewestFirst.length > 0}
                        <div class="events-log">
                            {#each recentEventsNewestFirst as ev, idx (`${ev.timestampMs}-${ev.stage}-${idx}`)}
                                <div class="event-row">
                                    <span class="event-time mono-num">{formatTime(ev.timestampMs)}</span>
                                    <span class="event-stage">{ev.stage}</span>
                                    {#if ev.culpritModule}
                                        <span class="event-culprit">{ev.culpritModule}</span>
                                    {/if}
                                    <span class="event-detail">{ev.detail}</span>
                                </div>
                            {/each}
                        </div>
                    {:else}
                        <div class="empty-note">No setback watchdog events recorded this session.</div>
                    {/if}
                </section>
            {/if}
        </div>
    </div>
</div>

<style lang="scss">
  .backdrop {
    position: absolute;
    inset: 0;
    z-index: 2147483647;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
    box-sizing: border-box;
    background: rgba(6, 3, 14, 0.56);
  }

  .ac-modal {
    width: min(820px, 94%);
    max-width: 820px;
    max-height: 88%;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    border-radius: 14px;
    background: linear-gradient(155deg, rgba(24, 14, 46, 0.94), rgba(11, 6, 22, 0.96));
    backdrop-filter: blur(20px) saturate(165%);
    -webkit-backdrop-filter: blur(20px) saturate(165%);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 20px 60px rgba(4, 2, 12, 0.72),
      inset 0 1px 0 var(--glass-highlight-color);
    color: var(--clickgui-text-color);
  }

  .modal-header {
    flex-shrink: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
    padding: 16px 20px 14px;
    background: linear-gradient(180deg, rgba(134, 65, 217, 0.16), rgba(11, 6, 22, 0.12));
    border-bottom: 1px solid var(--glass-border-color);
  }

  .header-left {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 7px;
    min-width: 0;
  }

  .modal-title {
    margin: 0;
    font-size: 16px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: #f8f4ff;
  }

  .header-badges {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
  }

  .profile-badge {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3px 9px;
    border-radius: 999px;
    font-size: 11px;
    font-weight: 700;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid var(--glass-border-color);
    color: #f3e8ff;

    &.active {
      background: rgba(16, 185, 129, 0.14);
      border-color: rgba(16, 185, 129, 0.45);
      color: #a7f3d0;
    }

    &.warn {
      background: rgba(245, 158, 11, 0.16);
      border-color: rgba(245, 158, 11, 0.48);
      color: #fde68a;
    }

    &.alert {
      background: rgba(239, 68, 68, 0.18);
      border-color: rgba(239, 68, 68, 0.58);
      color: #fecaca;
    }
  }

  .badge-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: rgba(196, 181, 253, 0.55);
  }

  .profile-badge.active .badge-dot {
    background: #10b981;
    box-shadow: 0 0 7px #10b981;
  }

  .profile-badge.warn .badge-dot {
    background: #f59e0b;
  }

  .profile-badge.alert .badge-dot {
    background: #ef4444;
  }

  .badge-conf {
    font-variant-numeric: tabular-nums;
    opacity: 0.85;
  }

  .tag-pill {
    display: inline-flex;
    align-items: center;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 10px;
    font-weight: 600;
    color: var(--clickgui-text-dimmed-color);
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid rgba(255, 255, 255, 0.1);

    &.manual {
      color: #e9d5ff;
      background: color-mix(in srgb, var(--accent-color) 24%, transparent);
      border-color: color-mix(in srgb, var(--accent-color) 55%, transparent);
    }

    &.emerald-pill {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.14);
      border-color: rgba(16, 185, 129, 0.4);
    }
  }

  .header-right {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-shrink: 0;
  }

  .master-switch {
    display: inline-flex;
    align-items: center;
    gap: 10px;
    padding: 6px 11px 6px 13px;
    border-radius: 999px;
    font-family: inherit;
    cursor: pointer;
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--glass-border-color);
    color: var(--clickgui-text-color);
    transition: border-color 0.2s ease, background-color 0.2s ease, box-shadow 0.2s ease;

    &:hover:not(:disabled) {
      border-color: var(--glass-border-hover-color);
    }

    &.on {
      background: rgba(16, 185, 129, 0.16);
      border-color: rgba(16, 185, 129, 0.62);
      box-shadow: 0 0 18px rgba(16, 185, 129, 0.22);
    }

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }
  }

  .master-copy {
    display: flex;
    align-items: baseline;
    gap: 6px;
  }

  .master-label {
    font-size: 12px;
    font-weight: 700;
  }

  .master-state {
    font-size: 10px;
    font-weight: 800;
    letter-spacing: 0.05em;
    color: var(--clickgui-text-dimmed-color);
  }

  .master-switch.on .master-state {
    color: #6ee7b7;
  }

  .switch-track {
    position: relative;
    width: 34px;
    height: 18px;
    border-radius: 999px;
    background: rgba(148, 163, 184, 0.28);
    border: 1px solid rgba(255, 255, 255, 0.12);
    flex-shrink: 0;
    transition: background-color 0.2s ease, border-color 0.2s ease;

    &.compact {
      width: 30px;
      height: 16px;
    }

    &.emerald {
      background: rgba(16, 185, 129, 0.58);
      border-color: rgba(16, 185, 129, 0.85);

      .switch-thumb {
        transform: translateX(16px);
        background: #ecfdf5;
      }
    }

    &.compact.emerald .switch-thumb {
      transform: translateX(14px);
    }

    &.violet {
      background: color-mix(in srgb, var(--accent-color) 55%, transparent);
      border-color: color-mix(in srgb, var(--accent-color) 82%, transparent);

      .switch-thumb {
        transform: translateX(14px);
        background: #f5f3ff;
      }
    }
  }

  .switch-thumb {
    position: absolute;
    top: 2px;
    left: 2px;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background: #e2e8f0;
    transition: transform 0.2s cubic-bezier(0.16, 1, 0.3, 1), background-color 0.2s ease;
  }

  .switch-track.compact .switch-thumb {
    width: 10px;
    height: 10px;
  }

  .close-btn {
    width: 30px;
    height: 30px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    border-radius: 8px;
    border: 1px solid transparent;
    background: transparent;
    color: var(--clickgui-text-dimmed-color);
    font-size: 20px;
    line-height: 1;
    cursor: pointer;
    transition: background-color 0.15s ease, color 0.15s ease, border-color 0.15s ease;

    &:hover {
      color: var(--clickgui-text-color);
      background: rgba(255, 255, 255, 0.06);
      border-color: var(--glass-border-color);
    }
  }

  .modal-body {
    flex: 1 1 auto;
    overflow-y: auto;
    padding: 14px 20px 20px;
    display: flex;
    flex-direction: column;
    gap: 14px;

    &::-webkit-scrollbar {
      width: 6px;
    }

    &::-webkit-scrollbar-thumb {
      background: color-mix(in srgb, var(--accent-color) 42%, transparent);
      border-radius: 999px;
    }
  }

  .honesty-banner {
    font-size: 11px;
    line-height: 1.42;
    color: var(--clickgui-text-dimmed-color);
    background: color-mix(in srgb, var(--accent-color) 11%, rgba(12, 7, 24, 0.72));
    border: 1px solid color-mix(in srgb, var(--accent-color) 32%, rgba(255, 255, 255, 0.08));
    border-radius: 9px;
    padding: 9px 12px;
  }

  .error-banner {
    font-size: 11.5px;
    color: #fecaca;
    background: rgba(239, 68, 68, 0.15);
    border: 1px solid rgba(239, 68, 68, 0.45);
    border-radius: 8px;
    padding: 8px 12px;
  }

  .loading-box {
    font-size: 12px;
    color: var(--clickgui-text-dimmed-color);
    padding: 24px 0;
    text-align: center;
  }

  .panel-section {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 13px 14px;
    border-radius: 10px;
    background: rgba(10, 6, 20, 0.62);
    border: 1px solid color-mix(in srgb, var(--accent-color) 22%, rgba(255, 255, 255, 0.07));
  }

  .section-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }

  .section-title-group {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }

  .section-title {
    font-size: 11.5px;
    font-weight: 700;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: #d8b4fe;
  }

  .section-meta {
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);

    strong {
      color: #f8f4ff;
      font-weight: 600;
    }
  }

  .section-actions {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .action-btn {
    font-family: inherit;
    font-size: 11px;
    font-weight: 600;
    padding: 5px 10px;
    border-radius: 7px;
    border: 1px solid var(--glass-border-color);
    background: rgba(255, 255, 255, 0.05);
    color: var(--clickgui-text-color);
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &:hover:not(:disabled) {
      background: rgba(255, 255, 255, 0.1);
      border-color: var(--glass-border-hover-color);
    }

    &.accent {
      background: color-mix(in srgb, var(--accent-color) 26%, rgba(16, 9, 30, 0.85));
      border-color: color-mix(in srgb, var(--accent-color) 58%, transparent);

      &:hover:not(:disabled) {
        background: color-mix(in srgb, var(--accent-color) 40%, rgba(16, 9, 30, 0.9));
      }
    }

    &.restore {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.14);
      border-color: rgba(245, 158, 11, 0.45);

      &:hover:not(:disabled) {
        background: rgba(245, 158, 11, 0.24);
        border-color: rgba(245, 158, 11, 0.72);
      }
    }

    &.mini {
      padding: 3px 8px;
      font-size: 10.5px;
    }

    &:disabled {
      opacity: 0.5;
      cursor: default;
    }
  }

  .confidence-row {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }

  .confidence-meta {
    display: flex;
    justify-content: space-between;
    font-size: 11px;
    color: var(--clickgui-text-dimmed-color);
  }

  .progress-track {
    width: 100%;
    height: 7px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.07);
    overflow: hidden;
  }

  .progress-fill {
    height: 100%;
    border-radius: 999px;
    background: linear-gradient(90deg, var(--accent-color), #c084fc);
    transition: width 0.25s ease;
  }

  .telemetry-strip,
  .watchdog-metrics {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(145px, 1fr));
    gap: 8px;
  }

  .telemetry-item,
  .metric-tile {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 3px;
    padding: 8px 10px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.07);
  }

  .telemetry-label {
    font-size: 10px;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: var(--clickgui-text-dimmed-color);
  }

  .telemetry-value {
    font-size: 12px;
    font-weight: 600;
    color: #f8f4ff;
    word-break: break-word;
  }

  .metric-value {
    font-size: 15px;
    font-weight: 700;
    color: #f8f4ff;

    &.warn-text {
      color: #fbbf24;
    }

    &.alert-text {
      color: #f87171;
    }
  }

  .mono-num {
    font-family: var(--font-mono);
    font-variant-numeric: tabular-nums;
  }

  .evidence-list {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .evidence-chip {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 4px 8px;
    border-radius: 7px;
    font-size: 11px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.09);
    color: #f3e8ff;
  }

  .evidence-source {
    font-family: var(--font-mono);
    font-size: 10px;
    font-weight: 700;
    color: #c4b5fd;
  }

  .evidence-weight {
    font-size: 10px;
    color: #86efac;
  }

  .subsection-label {
    font-size: 10.5px;
    font-weight: 700;
    letter-spacing: 0.03em;
    text-transform: uppercase;
    color: var(--clickgui-text-dimmed-color);
    margin-top: 2px;
  }

  .profile-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .profile-pill {
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 600;
    padding: 5px 10px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.09);
    color: var(--clickgui-text-dimmed-color);
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;

    &:hover:not(:disabled) {
      color: var(--clickgui-text-color);
      border-color: var(--glass-border-hover-color);
    }

    &.selected {
      color: #f8f4ff;
      background: color-mix(in srgb, var(--accent-color) 32%, rgba(16, 9, 30, 0.8));
      border-color: var(--accent-color);
      box-shadow: 0 0 12px color-mix(in srgb, var(--accent-color) 28%, transparent);
    }

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }
  }

  .strictness-bar {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 4px;
    padding: 3px;
    border-radius: 10px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
  }

  .strictness-segment {
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 600;
    padding: 7px 10px;
    border-radius: 7px;
    border: 1px solid transparent;
    background: transparent;
    color: var(--clickgui-text-dimmed-color);
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;

    &:hover:not(:disabled) {
      color: var(--clickgui-text-color);
      background: rgba(255, 255, 255, 0.05);
    }

    &.selected {
      color: #f8f4ff;
      background: color-mix(in srgb, var(--accent-color) 32%, rgba(16, 9, 30, 0.85));
      border-color: color-mix(in srgb, var(--accent-color) 70%, transparent);
    }

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }
  }

  .strictness-hint {
    font-size: 11px;
    line-height: 1.38;
    color: var(--clickgui-text-dimmed-color);
  }

  .hygiene-list {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  .hygiene-row {
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 9px 11px;
    border-radius: 8px;
    font-family: inherit;
    text-align: left;
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.07);
    color: var(--clickgui-text-color);
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease;

    &:hover:not(:disabled) {
      background: rgba(255, 255, 255, 0.055);
      border-color: var(--glass-border-hover-color);
    }

    &.enabled {
      border-color: rgba(16, 185, 129, 0.34);
    }

    &.standby {
      opacity: 0.82;
    }

    &:disabled {
      opacity: 0.5;
      cursor: default;
    }
  }

  .hygiene-copy {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
    min-width: 0;
  }

  .hygiene-name {
    font-size: 12px;
    font-weight: 600;
    color: #f8f4ff;
  }

  .hygiene-desc {
    font-size: 11px;
    line-height: 1.35;
    color: var(--clickgui-text-dimmed-color);
  }

  .hygiene-right {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-shrink: 0;
  }

  .count-badge {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    min-width: 24px;
    padding: 2px 7px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 700;
    color: #e9d5ff;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid rgba(255, 255, 255, 0.1);
  }

  .adaptation-list,
  .paused-list,
  .events-log {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }

  .adaptation-row,
  .paused-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
    padding: 7px 10px;
    border-radius: 7px;
    background: rgba(255, 255, 255, 0.03);
    border: 1px solid rgba(255, 255, 255, 0.06);
    font-size: 11.5px;
  }

  .adaptation-target {
    display: flex;
    align-items: center;
    gap: 5px;
  }

  .adapt-module {
    font-weight: 700;
    color: #f8f4ff;
  }

  .adapt-sep {
    color: var(--clickgui-text-dimmed-color);
  }

  .adapt-setting {
    color: #d8b4fe;
  }

  .pinned-tag {
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.05em;
    padding: 1px 6px;
    border-radius: 999px;
    color: #fde68a;
    background: rgba(245, 158, 11, 0.16);
    border: 1px solid rgba(245, 158, 11, 0.45);
  }

  .adaptation-diff {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 11px;
  }

  .diff-orig {
    color: var(--clickgui-text-dimmed-color);
    text-decoration: line-through;
    opacity: 0.8;
  }

  .diff-arrow {
    color: #c084fc;
  }

  .diff-applied {
    color: #86efac;
    font-weight: 700;
  }

  .paused-copy {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .paused-name {
    font-weight: 700;
    color: #fde68a;
  }

  .paused-reason {
    font-size: 11px;
    color: var(--clickgui-text-dimmed-color);
  }

  .exempt-form {
    display: flex;
    gap: 8px;
  }

  .exempt-input {
    flex: 1 1 auto;
    min-width: 0;
    padding: 6px 10px;
    border-radius: 7px;
    border: 1px solid var(--glass-border-color);
    background: rgba(255, 255, 255, 0.04);
    color: var(--clickgui-text-color);
    font-family: inherit;
    font-size: 11.5px;

    &::placeholder {
      color: color-mix(in srgb, var(--clickgui-text-dimmed-color) 65%, transparent);
    }

    &:focus {
      outline: none;
      border-color: var(--accent-color);
    }
  }

  .exempt-chips {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .exempt-chip {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 3px 6px 3px 9px;
    border-radius: 999px;
    font-size: 11px;
    font-weight: 600;
    color: #f3e8ff;
    background: color-mix(in srgb, var(--accent-color) 20%, rgba(18, 10, 34, 0.8));
    border: 1px solid color-mix(in srgb, var(--accent-color) 48%, transparent);
  }

  .chip-remove {
    background: transparent;
    border: none;
    color: var(--clickgui-text-dimmed-color);
    font-size: 14px;
    line-height: 1;
    cursor: pointer;
    padding: 0 2px;

    &:hover:not(:disabled) {
      color: #fecaca;
    }
  }

  .events-log {
    max-height: 140px;
    overflow-y: auto;
  }

  .event-row {
    display: flex;
    align-items: baseline;
    gap: 7px;
    flex-wrap: wrap;
    font-size: 11px;
    padding: 5px 8px;
    border-radius: 6px;
    background: rgba(255, 255, 255, 0.025);
    border: 1px solid rgba(255, 255, 255, 0.05);
  }

  .event-time {
    font-size: 10px;
    color: var(--clickgui-text-dimmed-color);
  }

  .event-stage {
    font-size: 10px;
    font-weight: 700;
    text-transform: uppercase;
    color: #c4b5fd;
  }

  .event-culprit {
    font-weight: 700;
    color: #fde68a;
  }

  .event-detail {
    color: var(--clickgui-text-color);
  }

  .empty-note {
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);
    opacity: 0.85;
  }
</style>
