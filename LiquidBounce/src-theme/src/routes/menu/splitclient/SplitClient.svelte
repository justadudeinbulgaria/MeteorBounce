<script lang="ts">
    import { onDestroy, onMount } from "svelte";
    import BottomButtonWrapper from "../common/buttons/BottomButtonWrapper.svelte";
    import ButtonContainer from "../common/buttons/ButtonContainer.svelte";
    import IconTextButton from "../common/buttons/IconTextButton.svelte";
    import {
        deleteScreen,
        getAccounts,
        getPlayerData,
        getProxies,
        getSession,
        openScreen,
        setTyping,
    } from "../../../integration/rest";
    import { listen } from "../../../integration/ws";
    import type {
        KeyboardKeyEvent,
        SessionEvent,
        SplitStateChangeEvent,
    } from "../../../integration/events";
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
    import { isTextEntry } from "../../../util/utils";
    import { notification } from "../common/header/notification_store";
    import { trackUiTask } from "../../../components/lester_activity_store";
    import {
        buildQuickSplitCommand,
        closeSplitClient,
        createSplitPairCode,
        domCodeToMcTranslationKey,
        evaluateSplitOpSecAdvisory,
        filterEligibleAltAccounts,
        formatCompanionModeBadge,
        formatFocusSwapButtonLabel,
        formatFocusSwapKeyLabel,
        formatPairingExpiry,
        formatPeerDimension,
        formatPeerDistance,
        formatPeerLocation,
        formatPeerVitals,
        formatSplitProxyLabel,
        formatSplitStateBadge,
        getSplitStatus,
        joinCurrentWorldOnSplit,
        launchSplitClient,
        redeemSplitPairCode,
        sendSplitCommand,
        shouldSyncSetupFromStatus,
        SPLIT_LAYOUT_OPTIONS,
        SPLIT_MEMORY_OPTIONS,
        SPLIT_UNBOUND_KEY,
        swapSplitFocus,
        updateSplitLayout,
        validateOfflineUsername,
        vaultLoginOnSplit,
    } from "./split_client_helpers";

    let status = $state<SplitStatusSnapshot | null>(null);
    let primarySession = $state<Session | null>(null);
    let primaryPlayer = $state<PlayerData | null>(null);
    let accounts = $state<Account[]>([]);
    let proxies = $state<Proxy[]>([]);
    let loading = $state(true);
    let busy = $state(false);
    let actionError = $state<string | null>(null);

    // Launch & layout setup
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

    // Manual pairing fallback
    let pairingOpen = $state(false);
    let pairPrimaryPort = $state("15000");
    let pairCodeInput = $state("");
    let nowMs = $state(Date.now());

    // Live peer command bar & focus-swap hotkey capture
    let quickCmdInput = $state("");
    let capturingSwapKey = $state(false);
    let lastSwapCaptureMs = 0;

    let destroyed = false;
    let initializedSetup = false;
    let tickTimer: ReturnType<typeof setInterval> | undefined;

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
    const pairingCountdown = $derived(formatPairingExpiry(status?.pairingExpiresAtMs, nowMs));
    const visibleLogs = $derived((status?.recentLogs ?? []).slice(-24));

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

    async function runStatusAction(
        label: string,
        doneLabel: string,
        operation: () => Promise<SplitStatusSnapshot>,
    ) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        try {
            const next = await trackUiTask(label, operation, doneLabel, "terminal");
            if (destroyed) return;
            status = next;
            syncSetupFromStatus(next);
        } catch (err) {
            if (!destroyed) {
                const msg = err instanceof Error ? err.message : "Split operation failed";
                actionError = msg;
                notification.set({ title: "Split Client", message: msg, error: true });
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    async function runCommandAction(
        label: string,
        doneLabel: string,
        operation: () => Promise<SplitCommandResult>,
    ) {
        if (busy || destroyed) return;
        busy = true;
        actionError = null;
        try {
            const res = await trackUiTask(label, operation, doneLabel, "terminal");
            if (destroyed) return;
            if (!res.ok) {
                actionError = `${res.status}: ${res.message}`;
                notification.set({ title: "Split Client", message: res.message, error: true });
            } else {
                notification.set({ title: "Split Client", message: res.message, error: false });
            }
        } catch (err) {
            if (!destroyed) {
                const msg = err instanceof Error ? err.message : "Peer command failed";
                actionError = msg;
                notification.set({ title: "Split Client", message: msg, error: true });
            }
        } finally {
            if (!destroyed) {
                busy = false;
            }
        }
    }

    function handleLaunch() {
        if (!canLaunch) return;
        void runStatusAction("LAUNCHING SPLIT ALT", "ALT SPAWNED", () =>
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

    function handleLayoutChange(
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
        void runStatusAction("UPDATING SPLIT LAYOUT", "LAYOUT UPDATED", () =>
            updateSplitLayout({
                layout: nextLayout,
                swapSides: nextSwap,
                borderless: nextBorderless,
                focusFollowsAudio: nextAudio,
            }),
        );
    }

    function startSwapKeyCapture() {
        if (busy || destroyed) return;
        capturingSwapKey = !capturingSwapKey;
        void setTyping(capturingSwapKey).catch(() => {});
    }

    function commitCapturedSwapKey(nextKey: string) {
        const now = Date.now();
        if (!capturingSwapKey || now - lastSwapCaptureMs < 150) return;
        lastSwapCaptureMs = now;
        capturingSwapKey = false;
        void setTyping(false).catch(() => {});
        void runStatusAction("UPDATING SWAP KEY", "SWAP KEY SAVED", () =>
            updateSplitLayout({
                layout: selectedLayout,
                swapSides,
                borderless,
                focusFollowsAudio,
                focusSwapKey: nextKey,
            }),
        );
    }

    function cancelSwapKeyCapture() {
        if (!capturingSwapKey) return;
        capturingSwapKey = false;
        void setTyping(false).catch(() => {});
    }

    function handleReTile() {
        void runStatusAction("RE-TILING WINDOWS", "WINDOWS TILED", () =>
            updateSplitLayout({
                layout: selectedLayout,
                swapSides,
                borderless,
                focusFollowsAudio,
            }),
        );
    }

    function handleRedeemPairCode(event: Event) {
        event.preventDefault();
        const port = Number.parseInt(pairPrimaryPort.trim(), 10);
        const code = pairCodeInput.trim();
        if (!Number.isFinite(port) || port < 1 || port > 65535 || !code) {
            actionError = "Enter a valid Primary port (1-65535) and pairing code.";
            return;
        }
        void runCommandAction("PAIRING WITH PRIMARY", "LINKED", async () => {
            const res = await redeemSplitPairCode(port, code);
            if (res.ok && !destroyed) {
                await refreshAll();
            }
            return res;
        });
    }

    function handleSendQuickCommand(event: Event) {
        event.preventDefault();
        const cmd = buildQuickSplitCommand(quickCmdInput);
        if (!cmd) return;
        quickCmdInput = "";
        void runCommandAction("DISPATCHING TO ALT", "COMMAND SENT", () =>
            sendSplitCommand(cmd),
        );
    }

    onMount(() => {
        destroyed = false;
        void refreshAll();

        const onFocusIn = (e: FocusEvent) => {
            void setTyping(isTextEntry(e.target as Element)).catch(() => {});
        };
        const onFocusOut = (e: FocusEvent) => {
            if (!isTextEntry(e.relatedTarget as Element | null) && !capturingSwapKey) {
                void setTyping(false).catch(() => {});
            }
        };
        const onWindowKeyDown = (e: KeyboardEvent) => {
            if (!capturingSwapKey) return;
            e.preventDefault();
            e.stopPropagation();
            if (e.code === "Escape" || e.key === "Escape") {
                cancelSwapKeyCapture();
                return;
            }
            if (e.code === "Backspace" || e.key === "Backspace") {
                commitCapturedSwapKey(SPLIT_UNBOUND_KEY);
                return;
            }
            const translated = domCodeToMcTranslationKey(e.code);
            if (translated) {
                commitCapturedSwapKey(translated);
            }
        };
        document.addEventListener("focusin", onFocusIn);
        document.addEventListener("focusout", onFocusOut);
        window.addEventListener("keydown", onWindowKeyDown, true);

        tickTimer = setInterval(() => {
            if (destroyed) return;
            nowMs = Date.now();
            if (isSessionActive) {
                void getPlayerData()
                    .then((player) => {
                        if (!destroyed) primaryPlayer = player;
                    })
                    .catch(() => {});
            }
        }, 1000);

        return () => {
            destroyed = true;
            capturingSwapKey = false;
            document.removeEventListener("focusin", onFocusIn);
            document.removeEventListener("focusout", onFocusOut);
            window.removeEventListener("keydown", onWindowKeyDown, true);
            void setTyping(false).catch(() => {});
            if (tickTimer !== undefined) {
                clearInterval(tickTimer);
                tickTimer = undefined;
            }
        };
    });

    onDestroy(() => {
        destroyed = true;
        if (tickTimer !== undefined) {
            clearInterval(tickTimer);
            tickTimer = undefined;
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

    listen("keyboardKey", (event: KeyboardKeyEvent) => {
        if (destroyed || !capturingSwapKey) return;
        if (event.keyCode === 256 || event.key === "key.keyboard.escape") {
            cancelSwapKeyCapture();
            return;
        }
        if (event.keyCode === 259 || event.key === "key.keyboard.backspace") {
            commitCapturedSwapKey(SPLIT_UNBOUND_KEY);
            return;
        }
        if (event.key && event.key.startsWith("key.keyboard.") && event.key !== SPLIT_UNBOUND_KEY) {
            commitCapturedSwapKey(event.key);
        }
    });
</script>

<div class="split-screen">
    <header class="console-header glass-card">
        <div class="header-left">
            <div class="header-icon">
                <img src="img/menu/icon-splitclient.svg" alt="" />
            </div>
            <div class="header-copy">
                <div class="title-line">
                    <h1>Split Client</h1>
                    <span class="status-pill {stateBadge.tone}">
                        <span class="status-dot"></span>
                        {stateBadge.label}
                    </span>
                    {#if status}
                        <span class="meta-chip">{status.role}</span>
                    {/if}
                    {#if status?.childPid}
                        <span class="meta-chip">PID {status.childPid}</span>
                    {/if}
                    {#if status}
                        <button
                            type="button"
                            class="meta-chip swap-key-btn"
                            class:capturing={capturingSwapKey}
                            disabled={busy}
                            title="Click to rebind focus-swap hotkey (Esc cancels, Backspace clears)"
                            onclick={startSwapKeyCapture}
                        >
                            {#if capturingSwapKey}
                                Press any key · Esc cancel · Backspace clear
                            {:else}
                                Swap: {swapKeyLabel}
                            {/if}
                        </button>
                    {/if}
                </div>
                <p class="subtitle">
                    PlayStation-style solo multiboxing · Isolated Secondary JVM · Authenticated
                    127.0.0.1 companion link
                </p>
            </div>
        </div>

        <div class="header-right">
            {#if primarySession}
                <div class="p1-badge">
                    <span class="p1-label">P1 ACTIVE</span>
                    <span class="p1-name">{primarySession.username}</span>
                </div>
            {/if}
        </div>
    </header>

    {#if actionError}
        <div class="banner error" role="alert">{actionError}</div>
    {/if}
    {#if status?.lastError && !actionError}
        <div class="banner error" role="alert">{status.lastError}</div>
    {/if}

    {#if loading && !status}
        <div class="glass-card loading-card">Loading Split Client coordinator...</div>
    {:else}
        <div class="workspace-scroll-host">
            <div class="workspace-scroll">
                <div class="workspace-grid">
            <!-- Left column: Layout, Identity & Proxy Setup -->
            <div class="workspace-col">
                <section class="glass-card panel-card" aria-label="Window Tiling and Focus">
                    <div class="card-heading">
                        <h2>Window Tiling &amp; Focus</h2>
                        <span class="card-sub">GLFW logical screen coordinates</span>
                    </div>

                    <div class="layout-cards" role="radiogroup" aria-label="Split layout preset">
                        {#each SPLIT_LAYOUT_OPTIONS as opt (opt.id)}
                            <button
                                type="button"
                                class="layout-card"
                                class:selected={selectedLayout === opt.id}
                                role="radio"
                                aria-checked={selectedLayout === opt.id}
                                disabled={busy}
                                onclick={() => handleLayoutChange({ layout: opt.id })}
                            >
                                <svg
                                    class="layout-preview"
                                    width="68"
                                    height="42"
                                    viewBox="0 0 68 42"
                                    fill="none"
                                    aria-hidden="true"
                                >
                                    <rect
                                        x="1"
                                        y="1"
                                        width="66"
                                        height="40"
                                        rx="4"
                                        stroke="rgba(255,255,255,0.28)"
                                        stroke-width="1.5"
                                    />
                                    {#if opt.id === "SIDE_BY_SIDE_50_50"}
                                        <rect
                                            x={swapSides ? 35 : 4}
                                            y="4"
                                            width="29"
                                            height="34"
                                            rx="2"
                                            fill="rgba(134, 65, 217, 0.48)"
                                            stroke="#ffffff"
                                            stroke-width="1"
                                        />
                                        <rect
                                            x={swapSides ? 4 : 35}
                                            y="4"
                                            width="29"
                                            height="34"
                                            rx="2"
                                            fill="rgba(255, 255, 255, 0.14)"
                                            stroke="rgba(255,255,255,0.55)"
                                            stroke-width="1"
                                        />
                                    {:else if opt.id === "TOP_BOTTOM_50_50"}
                                        <rect
                                            x="4"
                                            y={swapSides ? 22 : 4}
                                            width="60"
                                            height="16"
                                            rx="2"
                                            fill="rgba(134, 65, 217, 0.48)"
                                            stroke="#ffffff"
                                            stroke-width="1"
                                        />
                                        <rect
                                            x="4"
                                            y={swapSides ? 4 : 22}
                                            width="60"
                                            height="16"
                                            rx="2"
                                            fill="rgba(255, 255, 255, 0.14)"
                                            stroke="rgba(255,255,255,0.55)"
                                            stroke-width="1"
                                        />
                                    {:else}
                                        <rect
                                            x={swapSides ? 25 : 4}
                                            y="4"
                                            width="39"
                                            height="34"
                                            rx="2"
                                            fill="rgba(134, 65, 217, 0.48)"
                                            stroke="#ffffff"
                                            stroke-width="1"
                                        />
                                        <rect
                                            x={swapSides ? 4 : 45}
                                            y="4"
                                            width="19"
                                            height="34"
                                            rx="2"
                                            fill="rgba(255, 255, 255, 0.14)"
                                            stroke="rgba(255,255,255,0.55)"
                                            stroke-width="1"
                                        />
                                    {/if}
                                </svg>
                                <span class="layout-title">{opt.label}</span>
                                <span class="layout-desc">{opt.description}</span>
                            </button>
                        {/each}
                    </div>

                    <div class="option-pills">
                        <button
                            type="button"
                            class="toggle-pill"
                            class:active={swapSides}
                            disabled={busy}
                            onclick={() => handleLayoutChange({ swapSides: !swapSides })}
                        >
                            Swap Halves: {swapSides ? "ON" : "OFF"}
                        </button>
                        <button
                            type="button"
                            class="toggle-pill"
                            class:active={borderless}
                            disabled={busy}
                            onclick={() => handleLayoutChange({ borderless: !borderless })}
                        >
                            Borderless: {borderless ? "ON" : "OFF"}
                        </button>
                        <button
                            type="button"
                            class="toggle-pill"
                            class:active={focusFollowsAudio}
                            disabled={busy}
                            onclick={() =>
                                handleLayoutChange({ focusFollowsAudio: !focusFollowsAudio })}
                        >
                            Focus-Follows-Audio: {focusFollowsAudio ? "ON" : "OFF"}
                        </button>
                    </div>

                    {#if !isSessionActive && !isSecondary}
                        <div class="memory-strip">
                            <span class="field-label">Alt Heap Memory</span>
                            <div class="seg-row" role="group" aria-label="Alt JVM heap size">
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
                    {/if}
                </section>

                <section class="glass-card panel-card" aria-label="Alt Identity and Proxy">
                    <div class="card-heading">
                        <h2>Alt Account &amp; Proxy Isolation</h2>
                        <span class="card-sub">Loopback memory bootstrap · Zero CLI secrets</span>
                    </div>

                    {#if isSessionActive || isSecondary}
                        <div class="active-summary">
                            <div>
                                <span class="field-label">Active Slot</span>
                                <div class="summary-val">{status?.slotId ?? "alt-1"}</div>
                            </div>
                            <div>
                                <span class="field-label">Alt Memory</span>
                                <div class="summary-val">{status?.secondaryHeapMb ?? 3072} MB</div>
                            </div>
                            <div>
                                <span class="field-label">Alt Identity</span>
                                <div class="summary-val">
                                    {peer?.username ?? "Bootstrapping..."}
                                </div>
                            </div>
                            <div>
                                <span class="field-label">Alt Proxy</span>
                                <div class="summary-val">{peer?.proxySummary ?? "Direct"}</div>
                            </div>
                        </div>
                    {:else}
                        <div class="seg-row" role="group" aria-label="Account provisioning mode">
                            <button
                                type="button"
                                class="seg-btn"
                                class:active={accountMode === "CRACKED"}
                                onclick={() => {
                                    accountMode = "CRACKED";
                                }}
                            >
                                Quick Offline / Cracked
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
                            <label class="field-block">
                                <span class="field-label">Offline Username</span>
                                <input
                                    type="text"
                                    class="console-input"
                                    bind:value={offlineUsername}
                                    maxlength={16}
                                    placeholder="SplitAlt1 (3-16 chars, A-Z/0-9/_)"
                                />
                            </label>
                            {#if offlineValidation.error}
                                <div class="inline-error">{offlineValidation.error}</div>
                            {/if}
                        {:else}
                            <label class="field-block">
                                <span class="field-label">
                                    Saved Account (P1's active account excluded)
                                </span>
                                {#if eligibleAccounts.length === 0}
                                    <div class="empty-inline">
                                        No eligible saved accounts found. Add another alt in Alt
                                        Manager or use Quick Offline mode.
                                    </div>
                                {:else}
                                    <select class="console-select" bind:value={selectedAccountId}>
                                        {#each eligibleAccounts as acc (acc.id)}
                                            <option value={acc.id}>
                                                {acc.username} — {acc.type}
                                            </option>
                                        {/each}
                                    </select>
                                {/if}
                            </label>
                        {/if}

                        <label class="field-block">
                            <span class="field-label">Secondary Proxy Routing</span>
                            <select class="console-select" bind:value={selectedProxyId}>
                                <option value={null}>None (Direct Connection)</option>
                                {#each proxies as proxy (proxy.id)}
                                    <option value={proxy.id}>{formatSplitProxyLabel(proxy)}</option>
                                {/each}
                            </select>
                        </label>

                        {#if opSecAdvisory.showFailClosedWarning && opSecAdvisory.failClosedMessage}
                            <div class="banner error" role="alert">
                                {opSecAdvisory.failClosedMessage}
                            </div>
                        {/if}

                        {#if opSecAdvisory.showIpCorrelationAdvisory}
                            <div class="banner amber" role="status">
                                <strong>{opSecAdvisory.title}:</strong> {opSecAdvisory.message}
                            </div>
                        {/if}

                        <div class="check-group">
                            <label class="check-item">
                                <input type="checkbox" bind:checked={autoJoinCurrentWorld} />
                                <span>Join my current server / LAN world on launch</span>
                            </label>
                            <label class="check-item">
                                <input type="checkbox" bind:checked={autoVaultLogin} />
                                <span>Auto-login via Primary's ServerAuthVault</span>
                            </label>
                        </div>

                        <div class="launch-row">
                            <button
                                type="button"
                                class="cta-btn primary"
                                disabled={!canLaunch}
                                onclick={handleLaunch}
                            >
                                Launch Split Alt
                            </button>
                        </div>
                    {/if}
                </section>

                <section class="glass-card panel-card" aria-label="Manual Window Pairing Fallback">
                    <button
                        type="button"
                        class="collapse-trigger"
                        aria-expanded={pairingOpen}
                        onclick={() => {
                            pairingOpen = !pairingOpen;
                        }}
                    >
                        <span>Pair Existing Window (Manual Fallback)</span>
                        <span>{pairingOpen ? "Hide" : "Expand"}</span>
                    </button>

                    {#if pairingOpen}
                        <div class="pairing-body">
                            <div class="pair-block">
                                <span class="field-label">Host on Primary (5m Single-Use Code)</span>
                                <div class="pair-host-row">
                                    <button
                                        type="button"
                                        class="cta-btn secondary"
                                        disabled={busy || isSecondary}
                                        onclick={() =>
                                            void runStatusAction(
                                                "CREATING PAIRING CODE",
                                                "CODE READY",
                                                () => createSplitPairCode(),
                                            )}
                                    >
                                        Generate Code
                                    </button>
                                    {#if status?.pairingCode}
                                        <code class="pair-code">{status.pairingCode}</code>
                                        <span class="pair-ttl">Expires {pairingCountdown}</span>
                                    {/if}
                                </div>
                            </div>

                            <form class="pair-redeem-form" onsubmit={handleRedeemPairCode}>
                                <span class="field-label">Attach External Window as Secondary</span>
                                <div class="pair-inputs">
                                    <input
                                        type="text"
                                        class="console-input port-input"
                                        bind:value={pairPrimaryPort}
                                        placeholder="Port (15000)"
                                        aria-label="Primary interop port"
                                    />
                                    <input
                                        type="text"
                                        class="console-input"
                                        bind:value={pairCodeInput}
                                        placeholder="8-char pairing code"
                                        aria-label="Manual pairing code"
                                    />
                                    <button
                                        type="submit"
                                        class="cta-btn primary"
                                        disabled={busy || isSessionActive}
                                    >
                                        Pair
                                    </button>
                                </div>
                            </form>
                        </div>
                    {/if}
                </section>
            </div>

            <!-- Right column: Live Companion Console & Telemetry -->
            <div class="workspace-col">
                <section class="glass-card panel-card" aria-label="Live Companion Telemetry">
                    <div class="card-heading">
                        <h2>Live Companion Telemetry</h2>
                        <span class="status-pill {companionBadge.tone}">
                            <span class="status-dot"></span>
                            {companionBadge.label}
                        </span>
                    </div>

                    {#if !peer}
                        <div class="empty-telemetry">
                            {#if isSessionActive}
                                Waiting for Secondary interop registration and 5 Hz telemetry...
                            {:else}
                                No Secondary instance linked yet. Configure an alt on the left and
                                click <strong>Launch Split Alt</strong>.
                            {/if}
                        </div>
                    {:else}
                        <div class="vitals-grid">
                            <div class="vital-box">
                                <span class="field-label">Alt Account</span>
                                <div class="vital-value">
                                    {peer.username}
                                    <span class="acct-tag">
                                        {peer.onlineAccount ? "ONLINE" : "OFFLINE"}
                                    </span>
                                </div>
                            </div>
                            <div class="vital-box">
                                <span class="field-label">Server / World</span>
                                <div class="vital-value">{peerLocation}</div>
                            </div>
                            <div class="vital-box">
                                <span class="field-label">Dimension &amp; Distance</span>
                                <div class="vital-value tabular">
                                    {peerDimension} · {peerDistance}
                                </div>
                            </div>
                            <div class="vital-box">
                                <span class="field-label">Health &amp; Hunger</span>
                                <div class="vital-value tabular">
                                    ❤ {peerVitals.healthText} · 🍖 {peerVitals.hungerText}
                                </div>
                            </div>
                            <div class="vital-box">
                                <span class="field-label">Coordinates</span>
                                <div class="vital-value tabular">{peerVitals.coordsText}</div>
                            </div>
                            <div class="vital-box">
                                <span class="field-label">Network / Focus</span>
                                <div class="vital-value">
                                    {peer.proxySummary ?? "Direct"} ·
                                    {peer.protocolSummary ?? "Native"} ·
                                    {peer.windowFocused ? "Focused" : "Unfocused"}
                                </div>
                            </div>
                        </div>

                        {#if peer.activeTaskLabel}
                            <div class="task-strip">
                                Active Task: <strong>{peer.activeTaskLabel}</strong>
                            </div>
                        {/if}

                        {#if peer.opSecLocked}
                            <div class="banner amber" role="status">
                                <strong>OPSEC HARDENED LOCK ACTIVE:</strong> Automated Baritone
                                movement, chat, and non-passive modules are refused with
                                <code>LOCKED_BY_OPSEC</code>.
                            </div>
                        {/if}
                    {/if}
                </section>

                <section class="glass-card panel-card" aria-label="Companion Action Controls">
                    <div class="card-heading">
                        <h2>Companion &amp; Window Controls</h2>
                        <span class="card-sub">Baritone / Tungsten goal delegation</span>
                    </div>

                    <div class="action-grid">
                        <button
                            type="button"
                            class="cta-btn primary"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction(
                                    "SWAPPING FOCUS",
                                    isSecondary ? "MAIN FOCUSED" : "ALT FOCUSED",
                                    () => swapSplitFocus(),
                                )}
                        >
                            {focusSwapLabel}
                        </button>
                        <button
                            type="button"
                            class="cta-btn secondary"
                            disabled={busy || (!isSessionActive && !isSecondary)}
                            onclick={() => handleLayoutChange({ swapSides: !swapSides })}
                        >
                            Swap Sides
                        </button>
                        <button
                            type="button"
                            class="cta-btn secondary"
                            disabled={busy || (!isSessionActive && !isSecondary)}
                            onclick={handleReTile}
                        >
                            Re-Tile
                        </button>
                        <button
                            type="button"
                            class="cta-btn emerald"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("JOINING WORLD", "JOIN SENT", () =>
                                    joinCurrentWorldOnSplit(true),
                                )}
                        >
                            Join My Server / LAN
                        </button>
                        <button
                            type="button"
                            class="cta-btn secondary"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("VAULT LOGIN", "VAULT SENT", () =>
                                    vaultLoginOnSplit(),
                                )}
                        >
                            Vault Login
                        </button>
                        <button
                            type="button"
                            class="cta-btn emerald"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("FOLLOWING MAIN", "FOLLOW ACTIVE", () =>
                                    sendSplitCommand({ type: "FOLLOW_MAIN", followRadius: 3 }),
                                )}
                        >
                            Follow Me
                        </button>
                        <button
                            type="button"
                            class="cta-btn cyan"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("SUMMONING ALT", "PATHING HERE", () =>
                                    sendSplitCommand({ type: "COME_HERE" }),
                                )}
                        >
                            Come Here
                        </button>
                        <button
                            type="button"
                            class="cta-btn ghost"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("HOLDING POSITION", "HOLDING", () =>
                                    sendSplitCommand({ type: "HOLD_POSITION" }),
                                )}
                        >
                            Hold
                        </button>
                        <button
                            type="button"
                            class="cta-btn ghost"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("STOPPING ALT", "STOPPED", () =>
                                    sendSplitCommand({ type: "STOP_ALL" }),
                                )}
                        >
                            Stop All
                        </button>
                        <button
                            type="button"
                            class="cta-btn amber"
                            disabled={busy || !isLinked}
                            onclick={() =>
                                void runCommandAction("DISCONNECTING ALT", "DISCONNECTED", () =>
                                    sendSplitCommand({ type: "DISCONNECT" }),
                                )}
                        >
                            Disconnect Alt
                        </button>
                        <button
                            type="button"
                            class="cta-btn danger"
                            disabled={busy || (!isSessionActive && !isSecondary)}
                            onclick={() =>
                                void runStatusAction("CLOSING SPLIT ALT", "WINDOW RESTORED", () =>
                                    closeSplitClient(true),
                                )}
                        >
                            Close Alt &amp; Restore
                        </button>
                    </div>

                    <form class="cmd-bar" onsubmit={handleSendQuickCommand}>
                        <input
                            type="text"
                            class="console-input mono"
                            bind:value={quickCmdInput}
                            placeholder=".b mine diamond_ore  |  .goal farm  |  .toggle KillAura  |  chat"
                            aria-label="Send Baritone, goal, module toggle, or chat command to Alt"
                            disabled={busy || !isLinked}
                        />
                        <button
                            type="submit"
                            class="cta-btn primary"
                            disabled={busy || !isLinked || quickCmdInput.trim().length === 0}
                        >
                            Dispatch
                        </button>
                    </form>
                </section>

                <section class="glass-card panel-card logs-card" aria-label="Split Client Logs">
                    <div class="card-heading">
                        <h2>Secondary Process &amp; Link Log</h2>
                        <span class="card-sub">{visibleLogs.length} lines</span>
                    </div>
                    {#if visibleLogs.length === 0}
                        <div class="empty-inline">No Secondary JVM log output captured yet.</div>
                    {:else}
                        <pre class="log-box">{visibleLogs.join("\n")}</pre>
                    {/if}
                </section>
            </div>
                </div>
            </div>
        </div>
    {/if}

    <BottomButtonWrapper>
        <ButtonContainer>
            <IconTextButton
                icon="icon-refresh.svg"
                title="Refresh"
                on:click={() => void refreshAll()}
            />
            <IconTextButton
                icon="icon-proxymanager.svg"
                title="Proxies"
                on:click={() => openScreen("proxymanager")}
            />
            <IconTextButton
                icon="icon-user.svg"
                title="Alt Manager"
                on:click={() => openScreen("altmanager")}
            />
        </ButtonContainer>

        <ButtonContainer>
            <IconTextButton
                icon="icon-back.svg"
                title="Back"
                on:click={() => deleteScreen()}
            />
        </ButtonContainer>
    </BottomButtonWrapper>
</div>

<style lang="scss">
  .split-screen {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    gap: 16px;
    color: var(--menu-text-color);
  }

  .glass-card {
    background-color: var(--menu-list-background-color, rgba(11, 6, 20, 0.72));
    border: 1px solid var(--glass-border-color);
    border-radius: var(--glass-radius-md, 10px);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
  }

  .console-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    padding: 16px 22px;
    flex-wrap: wrap;
  }

  .header-left {
    display: flex;
    align-items: center;
    gap: 14px;
    min-width: 0;
  }

  .header-icon {
    width: 44px;
    height: 44px;
    border-radius: 10px;
    background: color-mix(in srgb, var(--accent-color) 28%, rgba(11, 6, 20, 0.8));
    border: 1px solid var(--glass-border-color);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;

    img {
      width: 24px;
      height: 24px;
    }
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .title-line {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;

    h1 {
      margin: 0;
      font-size: 24px;
      font-weight: 700;
      letter-spacing: var(--tracking-display, -0.02em);
    }
  }

  .subtitle {
    margin: 0;
    font-size: 13px;
    color: var(--menu-text-dimmed-color);
    opacity: 0.86;
  }

  .p1-badge {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 7px 12px;
    border-radius: 8px;
    background: rgba(11, 16, 25, 0.85);
    border: 1px solid var(--glass-border-color);
  }

  .p1-label {
    font-size: 10px;
    font-weight: 800;
    letter-spacing: 0.06em;
    color: var(--menu-text-dimmed-color);
  }

  .p1-name {
    font-size: 13px;
    font-weight: 700;
    color: var(--menu-text-color);
  }

  .banner {
    padding: 10px 14px;
    border-radius: 8px;
    font-size: 12.5px;
    line-height: 1.4;

    &.error {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.18);
      border: 1px solid rgba(244, 63, 94, 0.5);
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.16);
      border: 1px solid rgba(245, 158, 11, 0.5);
    }

    code {
      font-family: var(--font-mono);
      font-size: 11px;
    }
  }

  .loading-card {
    padding: 24px;
    font-size: 14px;
    color: var(--menu-text-dimmed-color);
  }

  .workspace-scroll-host {
    position: relative;
    flex: 1;
    min-height: 0;
    width: 100%;
  }

  .workspace-scroll {
    position: absolute;
    inset: 0;
    overflow-y: auto;
    overflow-x: hidden;
    padding-right: 4px;
  }

  .workspace-grid {
    display: grid;
    grid-template-columns: minmax(340px, 1.05fr) minmax(360px, 1fr);
    gap: 16px;
  }

  @media (max-width: 1060px) {
    .workspace-grid {
      grid-template-columns: 1fr;
    }
  }

  .workspace-col {
    display: flex;
    flex-direction: column;
    gap: 14px;
    min-width: 0;
  }

  .panel-card {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 16px 18px;
  }

  .card-heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;

    h2 {
      margin: 0;
      font-size: 16px;
      font-weight: 700;
      color: var(--menu-text-color);
    }
  }

  .card-sub {
    font-size: 11px;
    color: var(--menu-text-dimmed-color);
    opacity: 0.78;
  }

  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3px 10px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 800;
    letter-spacing: 0.04em;

    &.neutral {
      color: #cbd5e1;
      background: rgba(148, 163, 184, 0.16);
      border: 1px solid rgba(148, 163, 184, 0.36);

      .status-dot {
        background: #94a3b8;
      }
    }

    &.violet {
      color: #e9d5ff;
      background: rgba(134, 65, 217, 0.24);
      border: 1px solid rgba(168, 85, 247, 0.58);

      .status-dot {
        background: #a855f7;
      }
    }

    &.emerald {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.18);
      border: 1px solid rgba(16, 185, 129, 0.5);

      .status-dot {
        background: #10b981;
      }
    }

    &.cyan {
      color: #a5f3fc;
      background: rgba(6, 182, 212, 0.18);
      border: 1px solid rgba(34, 211, 238, 0.5);

      .status-dot {
        background: #22d3ee;
      }
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.18);
      border: 1px solid rgba(245, 158, 11, 0.52);

      .status-dot {
        background: #f59e0b;
      }
    }

    &.rose {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.2);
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
  }

  .meta-chip {
    font-family: var(--font-mono);
    font-size: 11px;
    font-weight: 700;
    padding: 3px 8px;
    border-radius: 5px;
    color: #cbd5e1;
    background: rgba(11, 16, 25, 0.85);
    border: 1px solid rgba(148, 163, 184, 0.26);
  }

  .swap-key-btn {
    cursor: pointer;
    transition: border-color 0.16s ease, background-color 0.16s ease, color 0.16s ease;

    &:hover:not(:disabled) {
      border-color: var(--glass-border-hover-color);
      color: #f8fafc;
    }

    &.capturing {
      color: #f5d0fe;
      background: color-mix(in srgb, var(--accent-color) 28%, rgba(11, 16, 25, 0.92));
      border-color: var(--accent-color);
      box-shadow: 0 0 12px var(--glass-glow-color);
    }
  }

  .layout-cards {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 10px;
  }

  .layout-card {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 6px;
    padding: 10px 8px;
    border-radius: 8px;
    background: rgba(11, 16, 25, 0.82);
    border: 1px solid rgba(148, 163, 184, 0.24);
    color: var(--menu-text-color);
    font-family: inherit;
    cursor: pointer;
    text-align: center;
    transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.16s ease;

    &:hover:not(:disabled) {
      border-color: var(--glass-border-hover-color);
      transform: translateY(-1px);
    }

    &.selected {
      background: color-mix(in srgb, var(--accent-color) 24%, rgba(11, 16, 25, 0.9));
      border-color: var(--accent-color);
      box-shadow: 0 0 16px var(--glass-glow-color);
    }
  }

  .layout-title {
    font-size: 12px;
    font-weight: 700;
  }

  .layout-desc {
    font-size: 10.5px;
    color: var(--menu-text-dimmed-color);
    opacity: 0.78;
    line-height: 1.25;
  }

  .option-pills {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .toggle-pill {
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 700;
    padding: 6px 10px;
    border-radius: 6px;
    color: var(--menu-text-dimmed-color);
    background: rgba(11, 16, 25, 0.82);
    border: 1px solid rgba(148, 163, 184, 0.24);
    cursor: pointer;

    &.active {
      color: #f3e8ff;
      background: rgba(134, 65, 217, 0.28);
      border-color: var(--accent-color);
    }
  }

  .memory-strip {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }

  .seg-row {
    display: inline-flex;
    flex-wrap: wrap;
    gap: 4px;
    padding: 4px;
    border-radius: 7px;
    background: rgba(11, 16, 25, 0.85);
    border: 1px solid rgba(148, 163, 184, 0.22);
    width: fit-content;
  }

  .seg-btn {
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 700;
    color: var(--menu-text-dimmed-color);
    background: transparent;
    border: 1px solid transparent;
    border-radius: 5px;
    padding: 6px 10px;
    cursor: pointer;

    &.active {
      color: var(--menu-text-color);
      background: color-mix(in srgb, var(--accent-color) 40%, #101724);
      border-color: var(--accent-color);
    }
  }

  .field-block {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  .field-label {
    font-size: 10.5px;
    font-weight: 800;
    letter-spacing: 0.05em;
    text-transform: uppercase;
    color: var(--menu-text-dimmed-color);
    opacity: 0.84;
  }

  .console-input,
  .console-select {
    font-family: inherit;
    font-size: 13px;
    color: var(--menu-text-color);
    background: rgba(11, 16, 25, 0.9);
    border: 1px solid rgba(148, 163, 184, 0.3);
    border-radius: 6px;
    padding: 9px 12px;
    box-sizing: border-box;

    &.mono {
      font-family: var(--font-mono);
      font-size: 12px;
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 1px;
    }
  }

  .inline-error {
    font-size: 11.5px;
    color: #fda4af;
  }

  .empty-inline,
  .empty-telemetry {
    font-size: 12.5px;
    color: var(--menu-text-dimmed-color);
    background: rgba(11, 16, 25, 0.72);
    border: 1px dashed rgba(148, 163, 184, 0.28);
    border-radius: 6px;
    padding: 12px 14px;
    line-height: 1.4;
  }

  .check-group {
    display: flex;
    flex-direction: column;
    gap: 7px;
  }

  .check-item {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-size: 12.5px;
    color: var(--menu-text-color);
    cursor: pointer;

    input {
      accent-color: var(--accent-color);
      width: 15px;
      height: 15px;
    }
  }

  .launch-row {
    display: flex;
    justify-content: flex-end;
    padding-top: 2px;
  }

  .active-summary,
  .vitals-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  .vital-box {
    display: flex;
    flex-direction: column;
    gap: 4px;
    background: rgba(11, 16, 25, 0.8);
    border: 1px solid rgba(148, 163, 184, 0.22);
    border-radius: 6px;
    padding: 9px 11px;
  }

  .summary-val,
  .vital-value {
    font-size: 13px;
    font-weight: 600;
    color: var(--menu-text-color);
    word-break: break-word;

    &.tabular {
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
    }
  }

  .acct-tag {
    font-family: var(--font-mono);
    font-size: 9.5px;
    font-weight: 800;
    margin-left: 6px;
    padding: 1px 6px;
    border-radius: 4px;
    background: rgba(134, 65, 217, 0.22);
    border: 1px solid rgba(168, 85, 247, 0.45);
  }

  .task-strip {
    font-size: 12px;
    color: #e9d5ff;
    background: rgba(134, 65, 217, 0.16);
    border: 1px solid rgba(168, 85, 247, 0.4);
    border-radius: 6px;
    padding: 8px 11px;
  }

  .action-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .cmd-bar {
    display: flex;
    align-items: center;
    gap: 8px;

    .console-input {
      flex: 1 1 auto;
      min-width: 0;
    }
  }

  .collapse-trigger {
    display: flex;
    align-items: center;
    justify-content: space-between;
    width: 100%;
    padding: 0;
    background: transparent;
    border: none;
    color: var(--menu-text-color);
    font-family: inherit;
    font-size: 13.5px;
    font-weight: 700;
    cursor: pointer;
  }

  .pairing-body {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding-top: 6px;
  }

  .pair-block,
  .pair-redeem-form {
    display: flex;
    flex-direction: column;
    gap: 7px;
  }

  .pair-host-row,
  .pair-inputs {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }

  .port-input {
    width: 120px;
  }

  .pair-code {
    font-family: var(--font-mono);
    font-size: 16px;
    font-weight: 800;
    letter-spacing: 0.14em;
    color: #e9d5ff;
    background: rgba(134, 65, 217, 0.2);
    border: 1px solid var(--accent-color);
    border-radius: 6px;
    padding: 6px 12px;
  }

  .pair-ttl {
    font-family: var(--font-mono);
    font-size: 11.5px;
    color: var(--menu-text-dimmed-color);
  }

  .logs-card {
    flex: 1 1 auto;
    min-height: 120px;
  }

  .log-box {
    margin: 0;
    max-height: 170px;
    overflow-y: auto;
    font-family: var(--font-mono);
    font-size: 11px;
    line-height: 1.45;
    color: #cbd5e1;
    background: rgba(8, 12, 20, 0.9);
    border: 1px solid rgba(148, 163, 184, 0.22);
    border-radius: 6px;
    padding: 10px 12px;
    white-space: pre-wrap;
    word-break: break-word;
  }

  .cta-btn {
    font-family: inherit;
    font-size: 12.5px;
    font-weight: 700;
    border-radius: 6px;
    padding: 8px 13px;
    white-space: nowrap;
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, transform 0.15s ease;

    &:disabled {
      opacity: 0.48;
      cursor: default;
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }

    &.primary {
      color: #ffffff;
      background: color-mix(in srgb, var(--accent-color) 85%, #101724);
      border: 1px solid color-mix(in srgb, var(--accent-color) 70%, white);

      &:hover:not(:disabled) {
        background: var(--accent-color);
        transform: translateY(-1px);
      }
    }

    &.secondary {
      color: #e9d5ff;
      background: rgba(134, 65, 217, 0.24);
      border: 1px solid rgba(168, 85, 247, 0.54);

      &:hover:not(:disabled) {
        background: rgba(134, 65, 217, 0.38);
      }
    }

    &.emerald {
      color: #d1fae5;
      background: rgba(16, 185, 129, 0.24);
      border: 1px solid rgba(52, 211, 153, 0.54);

      &:hover:not(:disabled) {
        background: rgba(16, 185, 129, 0.38);
      }
    }

    &.cyan {
      color: #cffafe;
      background: rgba(6, 182, 212, 0.22);
      border: 1px solid rgba(34, 211, 238, 0.54);

      &:hover:not(:disabled) {
        background: rgba(6, 182, 212, 0.36);
      }
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.22);
      border: 1px solid rgba(245, 158, 11, 0.54);

      &:hover:not(:disabled) {
        background: rgba(245, 158, 11, 0.36);
      }
    }

    &.danger {
      color: #fecdd3;
      background: rgba(244, 63, 94, 0.24);
      border: 1px solid rgba(244, 63, 94, 0.56);

      &:hover:not(:disabled) {
        background: rgba(244, 63, 94, 0.4);
      }
    }

    &.ghost {
      color: #cbd5e1;
      background: rgba(255, 255, 255, 0.06);
      border: 1px solid rgba(255, 255, 255, 0.16);

      &:hover:not(:disabled) {
        background: rgba(255, 255, 255, 0.12);
      }
    }
  }
</style>
