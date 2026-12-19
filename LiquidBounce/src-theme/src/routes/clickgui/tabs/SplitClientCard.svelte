<script lang="ts">
    import { onDestroy, onMount } from "svelte";
    import {
        getAccounts,
        getPlayerData,
        getProxies,
        getSession,
        openScreen,
    } from "../../../integration/rest";
    import { listen } from "../../../integration/ws";
    import type { SessionEvent, SplitStateChangeEvent } from "../../../integration/events";
    import type {
        Account,
        PlayerData,
        Proxy,
        Session,
        SplitAccountMode,
        SplitCommandResult,
        SplitLayout,
        SplitStatusSnapshot,
    } from "../../../integration/types";
    import { trackUiTask } from "../../../components/lester_activity_store";
    import {
        buildQuickSplitCommand,
        closeSplitClient,
        evaluateSplitOpSecAdvisory,
        filterEligibleAltAccounts,
        formatCompanionModeBadge,
        formatFocusSwapButtonLabel,
        formatFocusSwapKeyLabel,
        formatPeerDimension,
        formatPeerDistance,
        formatPeerLocation,
        formatPeerVitals,
        formatSplitProxyLabel,
        formatSplitStateBadge,
        getSplitStatus,
        joinCurrentWorldOnSplit,
        launchSplitClient,
        sendSplitCommand,
        shouldSyncSetupFromStatus,
        SPLIT_LAYOUT_OPTIONS,
        SPLIT_MEMORY_OPTIONS,
        swapSplitFocus,
        updateSplitLayout,
        validateOfflineUsername,
        vaultLoginOnSplit,
    } from "../../menu/splitclient/split_client_helpers";

    let { compact = false }: { compact?: boolean } = $props();

    let status = $state<SplitStatusSnapshot | null>(null);
    let primarySession = $state<Session | null>(null);
    let primaryPlayer = $state<PlayerData | null>(null);
    let accounts = $state<Account[]>([]);
    let proxies = $state<Proxy[]>([]);
    let loading = $state(true);
    let busy = $state(false);
    let actionError = $state<string | null>(null);
    let actionFeedback = $state<string | null>(null);

    // Pre-launch setup state
    let selectedLayout = $state<SplitLayout>("SIDE_BY_SIDE_50_50");
    let swapSides = $state(false);
    let borderless = $state(false);
    let focusFollowsAudio = $state(true);
    let secondaryHeapMb = $state(3072);
    let accountMode = $state<SplitAccountMode>("CRACKED");
    let offlineUsername = $state("SplitAlt1");
    let selectedAccountId = $state<number | null>(null);
    let selectedProxyId = $state<number | null>(null);
    let autoJoinCurrentWorld = $state(true);
    let autoVaultLogin = $state(true);

    // Quick peer command input
    let quickCmdInput = $state("");

    let destroyed = false;
    let initializedSetup = false;
    let pollTimer: ReturnType<typeof setInterval> | undefined;

    const eligibleAccounts = $derived(filterEligibleAltAccounts(accounts, primarySession));
    const selectedSavedAccount = $derived(
        eligibleAccounts.find((a) => a.id === selectedAccountId) ?? null,
    );
    const selectedProxy = $derived(
        proxies.find((p) => p.id === selectedProxyId) ?? null,
    );
    const offlineValidation = $derived(validateOfflineUsername(offlineUsername, primarySession));
    const opSecAdvisory = $derived(
        evaluateSplitOpSecAdvisory({
            primarySession,
            accountMode,
            selectedSavedAccount,
            selectedProxy,
        }),
    );

    const isSessionActive = $derived(
        Boolean(
            status &&
                (status.state === "SPAWNING" ||
                    status.state === "HANDSHAKING" ||
                    status.state === "LINKED"),
        ),
    );
    const isLinked = $derived(status?.state === "LINKED");
    const isSecondary = $derived(status?.role === "SECONDARY");
    const focusSwapLabel = $derived(formatFocusSwapButtonLabel(status?.role));
    const swapKeyLabel = $derived(formatFocusSwapKeyLabel(status?.focusSwapKey));

    const stateBadge = $derived(formatSplitStateBadge(status));
    const peer = $derived(status?.peer ?? null);
    const companionBadge = $derived(formatCompanionModeBadge(peer));
    const peerVitals = $derived(formatPeerVitals(peer));
    const peerLocation = $derived(formatPeerLocation(peer));
    const peerDimension = $derived(formatPeerDimension(peer?.dimension));
    const peerDistance = $derived(formatPeerDistance(primaryPlayer, peer));

    const canLaunch = $derived.by(() => {
        if (busy || isSessionActive || isSecondary) return false;
        if (opSecAdvisory.showFailClosedWarning) return false;
        if (accountMode === "CRACKED") return offlineValidation.valid;
        return selectedSavedAccount !== null;
    });

    function syncSetupFromStatus(next: SplitStatusSnapshot) {
        selectedLayout = next.layout;
        swapSides = next.swapSides;
        borderless = next.borderless;
        focusFollowsAudio = next.focusFollowsAudio;
        secondaryHeapMb = next.secondaryHeapMb;
        initializedSetup = true;
    }

    async function refreshAll() {
        try {
            const [nextStatus, nextSession, nextAccounts, nextProxies, nextPlayer] =
                await Promise.all([
                    getSplitStatus(),
                    getSession().catch(() => null),
                    getAccounts().catch(() => []),
                    getProxies().catch(() => []),
                    getPlayerData().catch(() => null),
                ]);
            if (destroyed) return;
            status = nextStatus;
            primarySession = nextSession;
            accounts = nextAccounts;
            proxies = nextProxies;
            primaryPlayer = nextPlayer;
            if (shouldSyncSetupFromStatus(nextStatus.state, initializedSetup)) {
                syncSetupFromStatus(nextStatus);
            }
            initializedSetup = true;
            const nextEligible = filterEligibleAltAccounts(nextAccounts, nextSession);
            if (
                nextEligible.length > 0 &&
                !nextEligible.some((a) => a.id === selectedAccountId)
            ) {
                selectedAccountId = nextEligible[0].id;
            } else if (nextEligible.length === 0) {
                selectedAccountId = null;
            }
            actionError = null;
        } catch (err) {
            if (!destroyed) {
                actionError =
                    err instanceof Error ? err.message : "Unable to load Split Client status";
            }
        } finally {
            if (!destroyed) {
                loading = false;
            }
        }
    }

    async function runStatusMutation(
        label: string,
        doneLabel: string,
        operation: () => Promise<SplitStatusSnapshot>,
    ) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        actionFeedback = null;
        try {
            const next = await trackUiTask(label, operation, doneLabel, "terminal");
            if (destroyed) return;
            status = next;
            syncSetupFromStatus(next);
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Split operation failed";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function runCommandMutation(
        label: string,
        doneLabel: string,
        operation: () => Promise<SplitCommandResult>,
    ) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        actionFeedback = null;
        try {
            const res = await trackUiTask(label, operation, doneLabel, "terminal");
            if (destroyed) return;
            if (!res.ok) {
                actionError = `${res.status}: ${res.message}`;
            } else {
                actionFeedback = res.message;
            }
        } catch (err) {
            if (!destroyed) {
                actionError = err instanceof Error ? err.message : "Peer command failed";
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    function handleLaunch() {
        if (!canLaunch) return;
        void runStatusMutation("LAUNCHING SPLIT ALT", "ALT SPAWNED", () =>
            launchSplitClient({
                slotId: "alt-1",
                layout: selectedLayout,
                swapSides,
                borderless,
                focusFollowsAudio,
                secondaryHeapMb,
                accountMode,
                offlineUsername: accountMode === "CRACKED" ? offlineValidation.trimmed : null,
                savedAccountId: accountMode === "SAVED_ALT" ? selectedAccountId : null,
                proxyId: selectedProxyId,
                autoJoinCurrentWorld,
                autoVaultLogin,
            }),
        );
    }

    function handleLayoutUpdate(
        patch: Partial<{
            layout: SplitLayout;
            swapSides: boolean;
            borderless: boolean;
            focusFollowsAudio: boolean;
        }>,
    ) {
        const nextLayout = patch.layout ?? selectedLayout;
        const nextSwap = patch.swapSides ?? swapSides;
        const nextBorderless = patch.borderless ?? borderless;
        const nextAudio = patch.focusFollowsAudio ?? focusFollowsAudio;

        selectedLayout = nextLayout;
        swapSides = nextSwap;
        borderless = nextBorderless;
        focusFollowsAudio = nextAudio;

        if (!isSessionActive && !isSecondary) return;
        void runStatusMutation("UPDATING SPLIT LAYOUT", "LAYOUT UPDATED", () =>
            updateSplitLayout({
                layout: nextLayout,
                swapSides: nextSwap,
                borderless: nextBorderless,
                focusFollowsAudio: nextAudio,
            }),
        );
    }

    function handleSendQuickCommand(event: Event) {
        event.preventDefault();
        const cmd = buildQuickSplitCommand(quickCmdInput);
        if (!cmd) return;
        quickCmdInput = "";
        void runCommandMutation("DISPATCHING TO ALT", "COMMAND SENT", () =>
            sendSplitCommand(cmd),
        );
    }

    onMount(() => {
        destroyed = false;
        void refreshAll();
        pollTimer = setInterval(() => {
            if (!destroyed && isSessionActive) {
                void getPlayerData()
                    .then((player) => {
                        if (!destroyed) primaryPlayer = player;
                    })
                    .catch(() => {});
            }
        }, 1000);
        return () => {
            destroyed = true;
            if (pollTimer !== undefined) {
                clearInterval(pollTimer);
                pollTimer = undefined;
            }
        };
    });

    onDestroy(() => {
        destroyed = true;
        if (pollTimer !== undefined) {
            clearInterval(pollTimer);
            pollTimer = undefined;
        }
    });

    listen("splitStateChange", (event: SplitStateChangeEvent) => {
        if (!destroyed && event?.status) {
            status = event.status;
            if (shouldSyncSetupFromStatus(event.status.state, true)) {
                syncSetupFromStatus(event.status);
            }
        }
    });

    listen("socketReady", () => {
        if (!destroyed) {
            void refreshAll();
        }
    });

    listen("session", (event: SessionEvent) => {
        if (!destroyed && event?.session) {
            primarySession = event.session;
        }
    });
</script>

<section
    class="split-card"
    class:compact
    class:linked={isLinked}
    class:opsec-locked={Boolean(peer?.opSecLocked)}
    aria-label="Split Client Solo Multiboxing"
>
    <div class="split-header">
        <div class="header-copy">
            <div class="title-row">
                <span class="split-eyebrow">Split Client (Solo Multiboxing)</span>
                <span class="status-pill {stateBadge.tone}">
                    <span class="status-dot"></span>
                    {stateBadge.label}
                </span>
                {#if status && status.role !== "STANDALONE"}
                    <span class="role-pill">{status.role}</span>
                {/if}
                {#if status?.childPid}
                    <span class="meta-pill">PID {status.childPid}</span>
                {/if}
                {#if status && (isSessionActive || isSecondary)}
                    <span class="meta-pill">Swap: {swapKeyLabel}</span>
                {/if}
            </div>
            <p class="header-desc">
                Spawn an isolated Secondary client mid-session, tile GLFW windows, and control
                companion pathing without leaving your world.
            </p>
        </div>

        <div class="header-actions">
            {#if isSessionActive || isSecondary}
                <button
                    type="button"
                    class="split-btn primary"
                    disabled={busy || !isLinked}
                    onclick={() =>
                        void runCommandMutation(
                            "SWAPPING FOCUS",
                            isSecondary ? "MAIN FOCUSED" : "ALT FOCUSED",
                            () => swapSplitFocus(),
                        )}
                >
                    {focusSwapLabel}
                </button>
            {/if}
            <button
                type="button"
                class="split-btn ghost"
                onclick={() => openScreen("splitclient")}
            >
                Full Console
            </button>
        </div>
    </div>

    {#if actionError}
        <div class="alert-banner error" role="alert">{actionError}</div>
    {/if}
    {#if status?.lastError && !actionError}
        <div class="alert-banner error" role="alert">{status.lastError}</div>
    {/if}
    {#if actionFeedback}
        <div class="alert-banner info" role="status">{actionFeedback}</div>
    {/if}

    {#if loading && !status}
        <div class="loading-note">Inspecting Split Client coordinator...</div>
    {:else if isSecondary}
        <div class="secondary-note">
            Running as <strong>SECONDARY</strong> companion (slot <code>{status?.slotId ?? "alt-1"}</code>).
            Use <strong>Focus Main</strong> or close from Primary.
            <button
                type="button"
                class="split-btn danger inline-btn"
                disabled={busy}
                onclick={() =>
                    void runStatusMutation("DETACHING SECONDARY", "DETACHED", () =>
                        closeSplitClient(false),
                    )}
            >
                Detach
            </button>
        </div>
    {:else if isSessionActive}
        <div class="telemetry-grid">
            <div class="telemetry-cell">
                <span class="cell-label">Companion</span>
                <div class="cell-value-row">
                    <strong>{peer?.username ?? "Spawning..."}</strong>
                    <span class="status-pill {companionBadge.tone}">{companionBadge.label}</span>
                </div>
            </div>
            <div class="telemetry-cell">
                <span class="cell-label">Location</span>
                <span class="cell-value">{peerLocation} · {peerDimension}</span>
            </div>
            <div class="telemetry-cell">
                <span class="cell-label">Vitals</span>
                <span class="cell-value tabular">
                    HP {peerVitals.healthText} · Food {peerVitals.hungerText}
                </span>
            </div>
            <div class="telemetry-cell">
                <span class="cell-label">Distance / Coords</span>
                <span class="cell-value tabular">
                    {peerDistance} ({peerVitals.coordsText})
                </span>
            </div>
        </div>

        {#if peer?.proxySummary || peer?.protocolSummary}
            <div class="chip-row">
                {#if peer.protocolSummary}
                    <span class="info-chip">Proto: {peer.protocolSummary}</span>
                {/if}
                {#if peer.proxySummary}
                    <span class="info-chip">Proxy: {peer.proxySummary}</span>
                {/if}
                {#if peer.activeTaskLabel}
                    <span class="info-chip violet">Task: {peer.activeTaskLabel}</span>
                {/if}
            </div>
        {/if}

        {#if peer?.opSecLocked}
            <div class="alert-banner amber" role="status">
                <strong>OPSEC HARDENED LOCK:</strong> Secondary is connected to a Hardened-AC server.
                Movement, chat, and non-passive modules are blocked (<code>LOCKED_BY_OPSEC</code>).
            </div>
        {/if}

        <div class="layout-bar">
            <div class="pill-group" role="group" aria-label="Split window layout">
                {#each SPLIT_LAYOUT_OPTIONS as opt (opt.id)}
                    <button
                        type="button"
                        class="seg-btn"
                        class:active={selectedLayout === opt.id}
                        disabled={busy}
                        onclick={() => handleLayoutUpdate({ layout: opt.id })}
                    >
                        {opt.shortLabel}
                    </button>
                {/each}
            </div>

            <div class="toggle-group">
                <button
                    type="button"
                    class="toggle-chip"
                    class:active={swapSides}
                    disabled={busy}
                    onclick={() => handleLayoutUpdate({ swapSides: !swapSides })}
                >
                    Swap Halves
                </button>
                <button
                    type="button"
                    class="toggle-chip"
                    class:active={borderless}
                    disabled={busy}
                    onclick={() => handleLayoutUpdate({ borderless: !borderless })}
                >
                    Borderless
                </button>
                <button
                    type="button"
                    class="toggle-chip"
                    class:active={focusFollowsAudio}
                    disabled={busy}
                    onclick={() =>
                        handleLayoutUpdate({ focusFollowsAudio: !focusFollowsAudio })}
                >
                    Audio Focus
                </button>
            </div>
        </div>

        <div class="action-grid">
            <button
                type="button"
                class="split-btn primary"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("JOINING CURRENT WORLD", "JOIN SENT", () =>
                        joinCurrentWorldOnSplit(true),
                    )}
            >
                Join My World
            </button>
            <button
                type="button"
                class="split-btn secondary"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("VAULT LOGIN", "VAULT SENT", () =>
                        vaultLoginOnSplit(),
                    )}
            >
                Vault Login
            </button>
            <button
                type="button"
                class="split-btn emerald"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("FOLLOWING MAIN", "FOLLOW ACTIVE", () =>
                        sendSplitCommand({ type: "FOLLOW_MAIN", followRadius: 3 }),
                    )}
            >
                Follow Me
            </button>
            <button
                type="button"
                class="split-btn cyan"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("SUMMONING ALT", "PATHING HERE", () =>
                        sendSplitCommand({ type: "COME_HERE" }),
                    )}
            >
                Come Here
            </button>
            <button
                type="button"
                class="split-btn ghost"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("HOLDING POSITION", "HOLDING", () =>
                        sendSplitCommand({ type: "HOLD_POSITION" }),
                    )}
            >
                Hold
            </button>
            <button
                type="button"
                class="split-btn ghost"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("STOPPING ALT", "STOPPED", () =>
                        sendSplitCommand({ type: "STOP_ALL" }),
                    )}
            >
                Stop All
            </button>
            <button
                type="button"
                class="split-btn amber"
                disabled={busy || !isLinked}
                onclick={() =>
                    void runCommandMutation("DISCONNECTING ALT", "DISCONNECTED", () =>
                        sendSplitCommand({ type: "DISCONNECT" }),
                    )}
            >
                Disconnect Alt
            </button>
            <button
                type="button"
                class="split-btn danger"
                disabled={busy}
                onclick={() =>
                    void runStatusMutation("CLOSING SPLIT ALT", "WINDOW RESTORED", () =>
                        closeSplitClient(true),
                    )}
            >
                Close &amp; Restore
            </button>
        </div>

        <form class="cmd-form" onsubmit={handleSendQuickCommand}>
            <input
                type="text"
                class="cmd-input"
                bind:value={quickCmdInput}
                placeholder=".b goto 100 64 -200  |  .goal mine diamond  |  .toggle KillAura  |  chat"
                aria-label="Send command or chat to Secondary alt"
                disabled={busy || !isLinked}
            />
            <button
                type="submit"
                class="split-btn primary"
                disabled={busy || !isLinked || quickCmdInput.trim().length === 0}
            >
                Send
            </button>
        </form>
    {:else}
        <div class="setup-grid">
            <div class="setup-field">
                <span class="field-label">Layout &amp; Options</span>
                <div class="pill-group" role="group" aria-label="Launch layout">
                    {#each SPLIT_LAYOUT_OPTIONS as opt (opt.id)}
                        <button
                            type="button"
                            class="seg-btn"
                            class:active={selectedLayout === opt.id}
                            onclick={() => {
                                selectedLayout = opt.id;
                            }}
                        >
                            {opt.shortLabel}
                        </button>
                    {/each}
                </div>
                <div class="toggle-group">
                    <button
                        type="button"
                        class="toggle-chip"
                        class:active={swapSides}
                        onclick={() => {
                            swapSides = !swapSides;
                        }}
                    >
                        Swap Halves
                    </button>
                    <button
                        type="button"
                        class="toggle-chip"
                        class:active={borderless}
                        onclick={() => {
                            borderless = !borderless;
                        }}
                    >
                        Borderless
                    </button>
                    <button
                        type="button"
                        class="toggle-chip"
                        class:active={focusFollowsAudio}
                        onclick={() => {
                            focusFollowsAudio = !focusFollowsAudio;
                        }}
                    >
                        Audio Focus
                    </button>
                </div>
            </div>

            <div class="setup-field">
                <span class="field-label">Alt Account</span>
                <div class="pill-group" role="group" aria-label="Alt account mode">
                    <button
                        type="button"
                        class="seg-btn"
                        class:active={accountMode === "CRACKED"}
                        onclick={() => {
                            accountMode = "CRACKED";
                        }}
                    >
                        Offline / Cracked
                    </button>
                    <button
                        type="button"
                        class="seg-btn"
                        class:active={accountMode === "SAVED_ALT"}
                        onclick={() => {
                            accountMode = "SAVED_ALT";
                        }}
                    >
                        Saved Alt ({eligibleAccounts.length})
                    </button>
                </div>

                {#if accountMode === "CRACKED"}
                    <input
                        type="text"
                        class="field-input"
                        bind:value={offlineUsername}
                        maxlength={16}
                        placeholder="Offline alt username (3-16 chars)"
                        aria-label="Offline alt username"
                    />
                    {#if offlineValidation.error}
                        <span class="field-error">{offlineValidation.error}</span>
                    {/if}
                {:else if eligibleAccounts.length === 0}
                    <span class="field-hint">
                        No other saved accounts available (P1's active account is excluded).
                    </span>
                {:else}
                    <select
                        class="field-select"
                        aria-label="Select saved alt account"
                        bind:value={selectedAccountId}
                    >
                        {#each eligibleAccounts as acc (acc.id)}
                            <option value={acc.id}>
                                {acc.username} ({acc.type})
                            </option>
                        {/each}
                    </select>
                {/if}
            </div>

            <div class="setup-field">
                <span class="field-label">Proxy &amp; Memory</span>
                <select
                    class="field-select"
                    aria-label="Select proxy for Secondary alt"
                    bind:value={selectedProxyId}
                >
                    <option value={null}>None (Direct Connection)</option>
                    {#each proxies as proxy (proxy.id)}
                        <option value={proxy.id}>{formatSplitProxyLabel(proxy)}</option>
                    {/each}
                </select>
                <div class="mem-row">
                    <span class="mem-label">Alt RAM</span>
                    <div class="pill-group" role="group" aria-label="Alt heap memory">
                        {#each SPLIT_MEMORY_OPTIONS as mem (mem.mb)}
                            <button
                                type="button"
                                class="seg-btn"
                                class:active={secondaryHeapMb === mem.mb}
                                onclick={() => {
                                    secondaryHeapMb = mem.mb;
                                }}
                            >
                                {mem.label}
                            </button>
                        {/each}
                    </div>
                </div>
            </div>
        </div>

        {#if opSecAdvisory.showFailClosedWarning && opSecAdvisory.failClosedMessage}
            <div class="alert-banner error" role="alert">
                {opSecAdvisory.failClosedMessage}
            </div>
        {/if}

        {#if opSecAdvisory.showIpCorrelationAdvisory}
            <div class="alert-banner amber" role="status">
                <strong>{opSecAdvisory.title}:</strong> {opSecAdvisory.message}
            </div>
        {/if}

        <div class="launch-footer">
            <div class="checkbox-row">
                <label class="check-label">
                    <input type="checkbox" bind:checked={autoJoinCurrentWorld} />
                    <span>Auto-join current world</span>
                </label>
                <label class="check-label">
                    <input type="checkbox" bind:checked={autoVaultLogin} />
                    <span>Auto Vault login</span>
                </label>
            </div>
            <button
                type="button"
                class="split-btn primary launch-cta"
                disabled={!canLaunch}
                onclick={handleLaunch}
            >
                Launch Split Alt
            </button>
        </div>
    {/if}
</section>

<style lang="scss">
  .split-card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    background: linear-gradient(135deg, #101724, #0b1019);
    border: 1px solid color-mix(in srgb, var(--accent-color) 38%, rgba(255, 255, 255, 0.1));
    border-radius: 8px;
    padding: 14px 16px;
    margin-bottom: 16px;
    color: var(--text-color);

    &.compact {
      margin-bottom: 0;
      padding: 12px 14px;
    }

    &.linked {
      border-color: rgba(16, 185, 129, 0.48);
    }

    &.opsec-locked {
      border-color: rgba(245, 158, 11, 0.56);
    }
  }

  .split-header {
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

  .split-eyebrow {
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
  }

  .header-actions {
    display: flex;
    align-items: center;
    gap: 7px;
    flex-shrink: 0;
  }

  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.04em;
    white-space: nowrap;

    &.neutral {
      color: #cbd5e1;
      background: rgba(148, 163, 184, 0.14);
      border: 1px solid rgba(148, 163, 184, 0.34);

      .status-dot {
        background: #94a3b8;
      }
    }

    &.violet {
      color: #e9d5ff;
      background: rgba(134, 65, 217, 0.22);
      border: 1px solid rgba(168, 85, 247, 0.55);

      .status-dot {
        background: #a855f7;
      }
    }

    &.emerald {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.16);
      border: 1px solid rgba(16, 185, 129, 0.48);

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
      border: 1px solid rgba(245, 158, 11, 0.5);

      .status-dot {
        background: #f59e0b;
      }
    }

    &.rose {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.18);
      border: 1px solid rgba(244, 63, 94, 0.55);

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

  .role-pill,
  .meta-pill {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 700;
    padding: 2px 7px;
    border-radius: 4px;
    color: #cbd5e1;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.25);
  }

  .alert-banner {
    font-size: 11px;
    line-height: 1.38;
    border-radius: 5px;
    padding: 7px 10px;

    &.error {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.14);
      border: 1px solid rgba(244, 63, 94, 0.45);
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.14);
      border: 1px solid rgba(245, 158, 11, 0.46);
    }

    &.info {
      color: #d8b4fe;
      background: rgba(134, 65, 217, 0.16);
      border: 1px solid rgba(168, 85, 247, 0.44);
    }

    code {
      font-family: var(--font-mono);
      font-size: 10px;
    }
  }

  .loading-note,
  .secondary-note {
    font-size: 11px;
    color: var(--text-dimmed-color);
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
    border-radius: 6px;
    padding: 9px 11px;
  }

  .telemetry-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(175px, 1fr));
    gap: 8px;
  }

  .telemetry-cell {
    display: flex;
    flex-direction: column;
    gap: 3px;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
    border-radius: 6px;
    padding: 7px 10px;
  }

  .cell-label {
    font-size: 9px;
    font-weight: 800;
    letter-spacing: 0.05em;
    text-transform: uppercase;
    color: #94a3b8;
  }

  .cell-value-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
    font-size: 11.5px;
    color: #f8fafc;
  }

  .cell-value {
    font-size: 11px;
    color: #e2e8f0;
    word-break: break-word;

    &.tabular {
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
    }
  }

  .chip-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
  }

  .info-chip {
    font-family: var(--font-mono);
    font-size: 9.5px;
    color: #cbd5e1;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.22);
    border-radius: 4px;
    padding: 2px 7px;

    &.violet {
      color: #e9d5ff;
      border-color: rgba(168, 85, 247, 0.42);
    }
  }

  .layout-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 8px;
  }

  .pill-group {
    display: inline-flex;
    flex-wrap: wrap;
    gap: 4px;
    padding: 3px;
    border-radius: 6px;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
  }

  .seg-btn {
    font-family: inherit;
    font-size: 10px;
    font-weight: 700;
    color: #cbd5e1;
    background: transparent;
    border: 1px solid transparent;
    border-radius: 4px;
    padding: 4px 8px;
    cursor: pointer;

    &:hover:not(:disabled) {
      color: #ffffff;
      background: rgba(255, 255, 255, 0.06);
    }

    &.active {
      color: #ffffff;
      background: color-mix(in srgb, var(--accent-color) 42%, #101724);
      border-color: var(--accent-color);
    }

    &:disabled {
      opacity: 0.55;
      cursor: default;
    }
  }

  .toggle-group {
    display: inline-flex;
    flex-wrap: wrap;
    gap: 5px;
  }

  .toggle-chip {
    font-family: inherit;
    font-size: 10px;
    font-weight: 700;
    color: #94a3b8;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.22);
    border-radius: 4px;
    padding: 4px 8px;
    cursor: pointer;

    &.active {
      color: #f3e8ff;
      background: rgba(134, 65, 217, 0.22);
      border-color: rgba(168, 85, 247, 0.55);
    }
  }

  .action-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .cmd-form {
    display: flex;
    align-items: center;
    gap: 7px;
  }

  .cmd-input,
  .field-input,
  .field-select {
    font-family: inherit;
    font-size: 11px;
    color: #f8fafc;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.28);
    border-radius: 5px;
    padding: 6px 9px;
    box-sizing: border-box;

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 1px;
    }
  }

  .cmd-input {
    flex: 1 1 auto;
    min-width: 0;
    font-family: var(--font-mono);
  }

  .setup-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
    gap: 10px;
  }

  .setup-field {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;
    background: #0b1019;
    border: 1px solid rgba(148, 163, 184, 0.2);
    border-radius: 6px;
    padding: 9px 10px;
  }

  .field-label {
    font-size: 9.5px;
    font-weight: 800;
    letter-spacing: 0.05em;
    text-transform: uppercase;
    color: #94a3b8;
  }

  .field-input,
  .field-select {
    width: 100%;
  }

  .field-error {
    font-size: 10px;
    color: #fda4af;
  }

  .field-hint {
    font-size: 10px;
    color: var(--text-dimmed-color);
  }

  .mem-row {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }

  .mem-label {
    font-size: 10px;
    font-weight: 700;
    color: #94a3b8;
  }

  .launch-footer {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 10px;
  }

  .checkbox-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
  }

  .check-label {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-size: 11px;
    color: #e2e8f0;
    cursor: pointer;

    input {
      accent-color: var(--accent-color);
    }
  }

  .split-btn {
    font-family: inherit;
    font-size: 11px;
    font-weight: 700;
    border-radius: 5px;
    padding: 6px 10px;
    white-space: nowrap;
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, transform 0.15s ease;

    &:disabled {
      opacity: 0.5;
      cursor: default;
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }

    &.primary {
      color: #ffffff;
      background: color-mix(in srgb, var(--accent-color) 82%, #101724);
      border: 1px solid color-mix(in srgb, var(--accent-color) 70%, white);

      &:hover:not(:disabled) {
        background: var(--accent-color);
        transform: translateY(-1px);
      }
    }

    &.secondary {
      color: #e9d5ff;
      background: rgba(134, 65, 217, 0.22);
      border: 1px solid rgba(168, 85, 247, 0.5);

      &:hover:not(:disabled) {
        background: rgba(134, 65, 217, 0.36);
      }
    }

    &.emerald {
      color: #d1fae5;
      background: rgba(16, 185, 129, 0.22);
      border: 1px solid rgba(52, 211, 153, 0.54);

      &:hover:not(:disabled) {
        background: rgba(16, 185, 129, 0.36);
      }
    }

    &.cyan {
      color: #cffafe;
      background: rgba(6, 182, 212, 0.2);
      border: 1px solid rgba(34, 211, 238, 0.52);

      &:hover:not(:disabled) {
        background: rgba(6, 182, 212, 0.34);
      }
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.2);
      border: 1px solid rgba(245, 158, 11, 0.52);

      &:hover:not(:disabled) {
        background: rgba(245, 158, 11, 0.34);
      }
    }

    &.danger {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.22);
      border: 1px solid rgba(244, 63, 94, 0.54);

      &:hover:not(:disabled) {
        background: rgba(244, 63, 94, 0.38);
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

  .inline-btn {
    margin-left: 8px;
  }

  .launch-cta {
    padding: 7px 14px;
  }
</style>
