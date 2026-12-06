<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import type {
        CompanionBatchResult,
        CompanionCatalogMod,
        CompanionModsSnapshot,
        CompanionOperationResult,
        CompanionSearchHit,
        ManagedCompanionMod,
    } from "../../integration/types";
    import type {CompanionModsProgressEvent, ScaleFactorChangeEvent} from "../../integration/events";
    import {
        completeCompanionSetup,
        deleteScreen,
        exitClient,
        getCompanionMods,
        getGameWindow,
        installCompanionMods,
        openCompanionModsFolder,
        removeCompanionMod,
        searchCompanionMods,
        setTyping,
    } from "../../integration/rest";
    import {listen} from "../../integration/ws";
    import {isTextEntry} from "../../util/utils";

    type TabId = "recommended" | "search" | "installed";

    interface DependencyRemovalPrompt {
        projectId: string;
        name: string;
        message: string;
        dependents: string[];
    }

    let snapshot = $state<CompanionModsSnapshot | null>(null);
    let loadingSnapshot = $state(true);
    let refreshingSnapshot = $state(false);
    let loadError = $state<string | null>(null);
    let activeTab = $state<TabId>("recommended");
    let scaleFactor = $state(2);

    let selectedIds = $state<Set<string>>(new Set());
    let initializedSelection = $state(false);

    let busy = $state(false);
    let busyLabel = $state("");
    let progress = $state<CompanionModsProgressEvent | null>(null);

    let lastResults = $state<CompanionOperationResult[]>([]);
    let lastErrors = $state<string[]>([]);
    let localRestartRequired = $state(false);
    let actionBannerError = $state<string | null>(null);

    let searchQuery = $state("");
    let searchHits = $state<CompanionSearchHit[]>([]);
    let searching = $state(false);
    let searchError = $state<string | null>(null);
    let hasSearched = $state(false);
    let pendingUnverifiedInstall = $state<CompanionSearchHit | null>(null);
    let pendingDependencyRemoval = $state<DependencyRemovalPrompt | null>(null);
    let brokenIconIds = $state<Set<string>>(new Set());

    let searchDebounceTimer: ReturnType<typeof setTimeout> | undefined;
    let searchRequestCounter = 0;

    const testedMods = $derived(
        (snapshot?.catalogMods ?? []).filter((m) => m.tier === "tested")
    );
    const curatedMods = $derived(
        (snapshot?.catalogMods ?? []).filter((m) => m.tier === "curated")
    );
    const catalogSections = $derived.by(() => {
        const mcVersion = snapshot?.mcVersion ?? "26.2";
        return [
            {
                tier: "tested" as const,
                title: "Tested with MeteorBounce",
                description: `Directly verified with MeteorBounce ${mcVersion} mixins and integration hooks.`,
                headerBadge: "TESTED · VERIFIED",
                cardBadge: "TESTED",
                mods: testedMods,
            },
            {
                tier: "curated" as const,
                title: "Curated Fabric Mods",
                description: `Popular Fabric ${mcVersion} performance, world, and quality-of-life mods.`,
                headerBadge: "CURATED · FABRIC",
                cardBadge: "CURATED",
                mods: curatedMods,
            },
        ];
    });
    const managedMods = $derived(snapshot?.managedMods ?? []);
    const activeIntegrations = $derived(snapshot?.activeIntegrations ?? []);
    const overlapHints = $derived(snapshot?.overlapHints ?? []);

    const isReadOnly = $derived(
        Boolean(snapshot?.disabled || snapshot?.launcherManaged)
    );
    const showRestartBanner = $derived(
        Boolean(snapshot?.restartRequired || localRestartRequired)
    );
    const manualActionResults = $derived(
        lastResults.filter(
            (r) => r.status === "manual_swap_required" || r.status === "manual_remove_required"
        )
    );
    const updatableProjectIds = $derived.by(() => {
        const ids = new Set<string>();
        for (const mod of snapshot?.catalogMods ?? []) {
            if (mod.updateAvailable) ids.add(mod.projectId);
        }
        for (const mod of snapshot?.managedMods ?? []) {
            if (mod.updateAvailable) ids.add(mod.projectId);
        }
        return [...ids];
    });
    const selectedAutoDependencies = $derived.by(() => {
        const deps = new Set<string>();
        const selectedNames = new Set<string>();
        for (const mod of snapshot?.catalogMods ?? []) {
            if (selectedIds.has(mod.projectId)) {
                selectedNames.add(mod.name);
            }
        }
        for (const mod of snapshot?.catalogMods ?? []) {
            if (!selectedIds.has(mod.projectId)) continue;
            for (const dep of mod.autoDependencies) {
                if (!selectedNames.has(dep)) {
                    deps.add(dep);
                }
            }
        }
        return [...deps];
    });
    const modNamesById = $derived.by(() => {
        const map = new Map<string, string>();
        for (const mod of snapshot?.catalogMods ?? []) {
            map.set(mod.projectId, mod.name);
        }
        for (const mod of snapshot?.managedMods ?? []) {
            map.set(mod.projectId, mod.name);
        }
        return map;
    });

    const progressPercent = $derived.by(() => {
        if (!progress) return 0;
        if (progress.phase === "completed") return 100;
        if (progress.phase === "downloading" && progress.totalBytes > 0) {
            return Math.min(100, Math.max(0, Math.round((progress.bytesDownloaded / progress.totalBytes) * 100)));
        }
        if (progress.totalCount > 0) {
            return Math.min(100, Math.max(0, Math.round((progress.completedCount / progress.totalCount) * 100)));
        }
        return 0;
    });

    function formatBytes(bytes: number | null | undefined): string {
        if (bytes == null || bytes <= 0) return "";
        if (bytes < 1024) return `${bytes} B`;
        if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
        return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
    }

    function formatDownloads(count: number): string {
        if (count >= 1_000_000) return `${(count / 1_000_000).toFixed(1)}M`;
        if (count >= 1_000) return `${(count / 1_000).toFixed(1)}K`;
        return String(count);
    }

    function formatPhaseLabel(phase: string): string {
        switch (phase) {
            case "resolving":
                return "Resolving dependencies";
            case "downloading":
                return "Downloading verified JAR";
            case "verifying":
                return "Verifying SHA-512 & JAR";
            case "installing":
                return "Installing to mods/";
            case "completed":
                return "Completed";
            default:
                return phase;
        }
    }

    function canSelectCatalogMod(mod: CompanionCatalogMod): boolean {
        return !mod.installedExternally && (!mod.installed || mod.updateAvailable);
    }

    function seedDefaultSelection(data: CompanionModsSnapshot) {
        if (data.setupPromptPending) {
            const defaults = new Set<string>();
            for (const mod of data.catalogMods) {
                if (mod.defaultSelected && !mod.installed) {
                    defaults.add(mod.projectId);
                }
            }
            selectedIds = defaults;
        } else {
            const pruned = new Set<string>();
            for (const mod of data.catalogMods) {
                if (selectedIds.has(mod.projectId) && canSelectCatalogMod(mod)) {
                    pruned.add(mod.projectId);
                }
            }
            selectedIds = pruned;
        }
    }

    async function loadSnapshot(forceRefresh = false) {
        if (forceRefresh) {
            refreshingSnapshot = true;
        } else if (!snapshot) {
            loadingSnapshot = true;
        }
        loadError = null;
        try {
            const data = await getCompanionMods(forceRefresh);
            snapshot = data;
            if (data.restartRequired) {
                localRestartRequired = true;
            }
            if (!initializedSelection) {
                seedDefaultSelection(data);
                initializedSelection = true;
            } else {
                const pruned = new Set<string>();
                for (const mod of data.catalogMods) {
                    if (selectedIds.has(mod.projectId) && canSelectCatalogMod(mod)) {
                        pruned.add(mod.projectId);
                    }
                }
                selectedIds = pruned;
            }
        } catch (err) {
            loadError = err instanceof Error ? err.message : "Failed to load companion mod catalog.";
        } finally {
            loadingSnapshot = false;
            refreshingSnapshot = false;
        }
    }

    function toggleSelection(projectId: string) {
        const next = new Set(selectedIds);
        if (next.has(projectId)) {
            next.delete(projectId);
        } else {
            next.add(projectId);
        }
        selectedIds = next;
    }

    function selectRecommendedDefaults() {
        if (!snapshot) return;
        const next = new Set<string>();
        for (const mod of snapshot.catalogMods) {
            if (mod.defaultSelected && canSelectCatalogMod(mod)) {
                next.add(mod.projectId);
            }
        }
        selectedIds = next;
    }

    function clearSelection() {
        selectedIds = new Set();
    }

    function applyBatchOutcome(batch: CompanionBatchResult) {
        lastResults = batch.results;
        const displayedFailures = new Set(
            batch.results
                .filter((r) => r.status === "failed")
                .map((r) => r.message)
        );
        const remainingErrors: string[] = [];
        const seenErrors = new Set<string>();
        for (const err of batch.unresolvedErrors) {
            if (!displayedFailures.has(err) && !seenErrors.has(err)) {
                seenErrors.add(err);
                remainingErrors.push(err);
            }
        }
        lastErrors = remainingErrors;
        if (
            batch.restartRequired ||
            batch.results.some((r) => r.status === "installed" || r.status === "manual_swap_required")
        ) {
            localRestartRequired = true;
        }
    }

    async function runInstall(projectIds: string[], markSetupCompleted: boolean, label: string) {
        if (busy || isReadOnly) return;
        if (projectIds.length === 0 && !markSetupCompleted) return;

        busy = true;
        busyLabel = label;
        actionBannerError = null;
        lastResults = [];
        lastErrors = [];
        progress = {
            phase: "resolving",
            currentMod: null,
            completedCount: 0,
            totalCount: projectIds.length,
            bytesDownloaded: 0,
            totalBytes: 0,
        };
        try {
            const batch = await installCompanionMods(projectIds, markSetupCompleted);
            applyBatchOutcome(batch);
            await loadSnapshot(false);
            if (activeTab === "search" && hasSearched && searchQuery.trim().length > 0) {
                await executeSearch(searchQuery.trim());
            }
        } catch (err) {
            actionBannerError = err instanceof Error ? err.message : "Companion mod installation failed.";
        } finally {
            busy = false;
            busyLabel = "";
            progress = null;
        }
    }

    async function handleInstallSelected() {
        const ids = [...selectedIds];
        if (ids.length === 0) return;
        await runInstall(
            ids,
            Boolean(snapshot?.setupPromptPending),
            `Installing ${ids.length} selected ${ids.length === 1 ? "mod" : "mods"}...`
        );
    }

    async function handleSkipSetup() {
        if (busy) return;
        busy = true;
        busyLabel = "Saving setup choice...";
        actionBannerError = null;
        try {
            const res = await completeCompanionSetup();
            if (snapshot) {
                snapshot = {...snapshot, setupPromptPending: res.setupPromptPending};
            }
            await deleteScreen();
        } catch (err) {
            actionBannerError = err instanceof Error ? err.message : "Could not complete first-run setup.";
        } finally {
            busy = false;
            busyLabel = "";
        }
    }

    async function handleUpdateAll() {
        if (updatableProjectIds.length === 0) return;
        await runInstall(
            updatableProjectIds,
            false,
            `Updating ${updatableProjectIds.length} ${updatableProjectIds.length === 1 ? "mod" : "mods"}...`
        );
    }

    async function handleRemove(mod: ManagedCompanionMod, force = false) {
        if (busy || isReadOnly) return;
        busy = true;
        busyLabel = `Removing ${mod.name}...`;
        actionBannerError = null;
        lastResults = [];
        lastErrors = [];
        try {
            const result = await removeCompanionMod(mod.projectId, force);
            if (result.status === "dependency_warning" && !force) {
                pendingDependencyRemoval = {
                    projectId: result.projectId,
                    name: result.name,
                    message: result.message,
                    dependents: result.dependents,
                };
                return;
            }
            pendingDependencyRemoval = null;
            lastResults = [result];
            lastErrors = [];
            if (result.status === "manual_remove_required" || (result.status === "removed" && mod.loaded)) {
                localRestartRequired = true;
            }
            await loadSnapshot(false);
        } catch (err) {
            actionBannerError = err instanceof Error ? err.message : `Failed to remove ${mod.name}.`;
        } finally {
            busy = false;
            busyLabel = "";
        }
    }

    async function confirmForceRemoval() {
        if (!pendingDependencyRemoval || busy) return;
        const target = managedMods.find((m) => m.projectId === pendingDependencyRemoval?.projectId);
        const fallback: ManagedCompanionMod = target ?? {
            projectId: pendingDependencyRemoval.projectId,
            slug: pendingDependencyRemoval.projectId,
            name: pendingDependencyRemoval.name,
            fileName: "",
            versionId: "",
            versionNumber: "",
            tier: "curated",
            requiredBy: [],
            installedAt: "",
            loaded: true,
            updateAvailable: false,
        };
        await handleRemove(fallback, true);
    }

    function requestInstallFromSearch(hit: CompanionSearchHit) {
        if (busy || isReadOnly || hit.installed) return;
        if (hit.tier !== "tested" && hit.tier !== "curated") {
            pendingUnverifiedInstall = hit;
            return;
        }
        void runInstall([hit.projectId], false, `Installing ${hit.title}...`);
    }

    async function confirmUnverifiedInstall() {
        const hit = pendingUnverifiedInstall;
        if (!hit || busy || isReadOnly) return;
        pendingUnverifiedInstall = null;
        await runInstall([hit.projectId], false, `Installing ${hit.title}...`);
    }

    async function executeSearch(rawQuery: string) {
        const query = rawQuery.trim();
        const requestId = ++searchRequestCounter;
        pendingUnverifiedInstall = null;
        if (!query) {
            searching = false;
            searchError = null;
            searchHits = [];
            hasSearched = false;
            return;
        }
        searching = true;
        searchError = null;
        try {
            const response = await searchCompanionMods(query, 20);
            if (requestId !== searchRequestCounter) return;
            searchHits = response.hits;
            hasSearched = true;
        } catch (err) {
            if (requestId !== searchRequestCounter) return;
            searchError = err instanceof Error ? err.message : "Modrinth search failed.";
            searchHits = [];
            hasSearched = true;
        } finally {
            if (requestId === searchRequestCounter) {
                searching = false;
            }
        }
    }

    function handleSearchInput(event: Event) {
        const value = (event.currentTarget as HTMLInputElement).value;
        searchQuery = value;
        clearTimeout(searchDebounceTimer);
        if (!value.trim()) {
            void executeSearch("");
            return;
        }
        searchDebounceTimer = setTimeout(() => {
            void executeSearch(value);
        }, 350);
    }

    function handleSearchSubmit(event: SubmitEvent) {
        event.preventDefault();
        clearTimeout(searchDebounceTimer);
        void executeSearch(searchQuery);
    }

    async function handleOpenModsFolder() {
        actionBannerError = null;
        try {
            await openCompanionModsFolder();
        } catch (err) {
            actionBannerError = err instanceof Error ? err.message : "Could not open the mods folder.";
        }
    }

    function handleDownloadMore() {
        activeTab = "recommended";
    }

    function handleIconError(projectId: string) {
        const next = new Set(brokenIconIds);
        next.add(projectId);
        brokenIconIds = next;
    }

    function handleWindowKeyDown(event: KeyboardEvent) {
        if (event.key !== "Escape") return;
        event.preventDefault();
        if (pendingUnverifiedInstall) {
            pendingUnverifiedInstall = null;
            return;
        }
        if (pendingDependencyRemoval) {
            pendingDependencyRemoval = null;
            return;
        }
        void deleteScreen();
    }

    function resolveDependentLabels(requiredBy: string[]): string[] {
        return requiredBy.map((id) => modNamesById.get(id) ?? id);
    }

    onMount(() => {
        const onFocusIn = (e: FocusEvent) => setTyping(isTextEntry(e.target as Element));
        const onFocusOut = (e: FocusEvent) => {
            if (!isTextEntry(e.relatedTarget as Element | null)) setTyping(false);
        };
        document.addEventListener("focusin", onFocusIn);
        document.addEventListener("focusout", onFocusOut);

        getGameWindow()
            .then((w) => {
                scaleFactor = w.scaleFactor;
            })
            .catch(() => {
                // Keep default scale factor outside game client
            });

        void loadSnapshot(false);

        return () => {
            document.removeEventListener("focusin", onFocusIn);
            document.removeEventListener("focusout", onFocusOut);
            setTyping(false);
        };
    });

    onDestroy(() => {
        clearTimeout(searchDebounceTimer);
    });

    listen("scaleFactorChange", (e: ScaleFactorChangeEvent) => {
        scaleFactor = e.scaleFactor;
    });

    listen("companionModsProgress", (e: CompanionModsProgressEvent) => {
        if (!busy) return;
        progress = e;
    });
</script>

<svelte:window onkeydown={handleWindowKeyDown} />

<div class="companion-screen">
    <div class="shell" style="zoom: {scaleFactor / 2}">
        <header class="top-bar">
            <div class="title-block">
                <div class="eyebrow">
                    <span>METEORBOUNCE</span>
                    <span class="sep">·</span>
                    <span>MC {snapshot?.mcVersion ?? "26.2"} FABRIC</span>
                    {#if snapshot}
                        <span class="catalog-pill" class:signed={snapshot.catalogSource === "signed_remote"}>
                            {snapshot.catalogSource === "signed_remote" ? "Signed Catalog" : "Bundled Catalog"} v{snapshot.catalogVersion}
                        </span>
                    {/if}
                </div>
                <h1>Companion Fabric Mods</h1>
                <p class="subtitle">
                    Optional Fabric companion mods downloaded directly from Modrinth with SHA-512 verification.
                </p>
            </div>

            <div class="header-actions">
                <button
                    type="button"
                    class="ghost-btn"
                    disabled={refreshingSnapshot || loadingSnapshot || busy}
                    onclick={() => loadSnapshot(true)}
                >
                    {refreshingSnapshot ? "Refreshing..." : "Refresh"}
                </button>
                <button type="button" class="ghost-btn" onclick={handleOpenModsFolder}>
                    Open mods folder
                </button>
                <button
                    type="button"
                    class="close-btn"
                    title="Close (Esc)"
                    onclick={() => deleteScreen()}
                >
                    ✕
                </button>
            </div>
        </header>

        {#if snapshot?.disabled}
            <div class="notice-banner error">
                <div class="notice-content">
                    <strong>Companion Mod Downloader Disabled</strong>
                    <p>
                        Companion downloads and Modrinth lookups are turned off (`-Dmeteorbounce.disableCompanionDownloader=true` or Self-Destruct active).
                    </p>
                </div>
            </div>
        {/if}

        {#if snapshot?.launcherManaged}
            <div class="notice-banner info">
                <div class="notice-content">
                    <strong>LiquidLauncher Managed Mods (Read-Only)</strong>
                    <p>
                        Your mods directory is managed by LiquidLauncher. You can inspect installed mods, active integrations, and overlap hints here, while installs and removals must be done in LiquidLauncher.
                    </p>
                </div>
            </div>
        {/if}

        {#if showRestartBanner}
            <div class="restart-banner">
                <div class="restart-copy">
                    <span class="status-pill warning">RESTART REQUIRED</span>
                    <div>
                        <strong>Restart Minecraft to load your new mods — Fabric only loads mods on startup.</strong>
                        <p>
                            {#if manualActionResults.length > 0}
                                One or more mods also require a manual file swap/removal in your mods folder after closing Minecraft.
                            {:else}
                                Your verified Fabric JARs are in place and ready for the next launch.
                            {/if}
                        </p>
                    </div>
                </div>
                <div class="restart-actions">
                    <button type="button" class="primary-btn" onclick={() => exitClient()}>
                        Quit Minecraft Now
                    </button>
                    <button type="button" class="ghost-btn" onclick={handleDownloadMore}>
                        Download More
                    </button>
                </div>
            </div>
        {/if}

        {#if busy && progress}
            <div class="progress-card">
                <div class="progress-head">
                    <span class="progress-phase">
                        {formatPhaseLabel(progress.phase) || busyLabel || "Working..."}
                        {#if progress.currentMod}
                            — <strong>{progress.currentMod}</strong>
                        {/if}
                    </span>
                    <span class="progress-metrics">
                        {#if progress.totalCount > 0}
                            {progress.completedCount}/{progress.totalCount}
                        {/if}
                        {#if progress.totalBytes > 0}
                            · {formatBytes(progress.bytesDownloaded)} / {formatBytes(progress.totalBytes)}
                        {/if}
                        · {progressPercent}%
                    </span>
                </div>
                <div class="progress-track">
                    <div class="progress-fill" style="width: {progressPercent}%"></div>
                </div>
            </div>
        {/if}

        {#if actionBannerError}
            <div class="notice-banner error">
                <div class="notice-content">
                    <strong>Action Failed</strong>
                    <p>{actionBannerError}</p>
                </div>
                <button type="button" class="ghost-btn small" onclick={() => (actionBannerError = null)}>Dismiss</button>
            </div>
        {/if}

        {#if lastResults.length > 0 || lastErrors.length > 0}
            <div class="results-stack">
                {#each lastResults as result (result.projectId + result.status + (result.fileName ?? ""))}
                    <div
                        class="result-card"
                        class:success={result.status === "installed" || result.status === "removed"}
                        class:warning={result.status === "manual_swap_required" || result.status === "manual_remove_required" || result.status === "already_installed_externally"}
                        class:error={result.status === "failed"}
                    >
                        <div class="result-body">
                            <div class="result-title">
                                <span>{result.name}</span>
                                <span class="status-pill"
                                    class:green={result.status === "installed" || result.status === "removed"}
                                    class:amber={result.status === "manual_swap_required" || result.status === "manual_remove_required" || result.status === "already_installed_externally"}
                                    class:red={result.status === "failed"}
                                >
                                    {result.status.replace(/_/g, " ").toUpperCase()}
                                </span>
                            </div>
                            <p class="result-message">{result.message}</p>
                            {#if result.stagedPath || result.oldFileName}
                                <p class="result-meta">
                                    {#if result.oldFileName}Old file: <code>{result.oldFileName}</code>{/if}
                                    {#if result.oldFileName && result.stagedPath} · {/if}
                                    {#if result.stagedPath}Staged: <code>{result.stagedPath}</code>{/if}
                                </p>
                            {/if}
                        </div>

                        {#if result.status === "manual_swap_required" || result.status === "manual_remove_required"}
                            <div class="result-actions">
                                <button type="button" class="ghost-btn small" onclick={handleOpenModsFolder}>
                                    Open mods folder
                                </button>
                                <button type="button" class="primary-btn small" onclick={() => exitClient()}>
                                    Quit Minecraft Now
                                </button>
                            </div>
                        {/if}
                    </div>
                {/each}

                {#each lastErrors as errMsg}
                    <div class="result-card error">
                        <div class="result-body">
                            <div class="result-title">
                                <span>Operation Error</span>
                                <span class="status-pill red">ERROR</span>
                            </div>
                            <p class="result-message">{errMsg}</p>
                        </div>
                    </div>
                {/each}
            </div>
        {/if}

        <nav class="tabs-bar" aria-label="Companion Mods sections">
            <button
                type="button"
                class="tab-btn"
                class:active={activeTab === "recommended"}
                onclick={() => (activeTab = "recommended")}
            >
                Recommended &amp; Curated
                {#if snapshot}
                    <span class="tab-count">{snapshot.catalogMods.length}</span>
                {/if}
            </button>

            <button
                type="button"
                class="tab-btn"
                class:active={activeTab === "search"}
                onclick={() => (activeTab = "search")}
            >
                Search Modrinth
            </button>

            <button
                type="button"
                class="tab-btn"
                class:active={activeTab === "installed"}
                onclick={() => (activeTab = "installed")}
            >
                Installed &amp; Integrations
                {#if snapshot}
                    <span class="tab-count">{managedMods.length}</span>
                {/if}
                {#if updatableProjectIds.length > 0}
                    <span class="tab-badge-update">{updatableProjectIds.length} updates</span>
                {/if}
            </button>
        </nav>

        {#if loadingSnapshot && !snapshot}
            <div class="panel-card empty-state">
                <strong>Loading companion catalog...</strong>
                <p>Checking installed Fabric mods and resolving compatible versions from Modrinth.</p>
            </div>
        {:else if loadError && !snapshot}
            <div class="panel-card empty-state error">
                <strong>Could not load Companion Mods</strong>
                <p>{loadError}</p>
                <button type="button" class="primary-btn" onclick={() => loadSnapshot(true)}>Retry</button>
            </div>
        {:else if snapshot}
            {#if activeTab === "recommended"}
                {#if snapshot.setupPromptPending}
                    <section class="setup-hero">
                        <div class="setup-copy">
                            <span class="status-pill green">FIRST-RUN SETUP</span>
                            <h2>Pick your optional Fabric {snapshot.mcVersion} companion mods</h2>
                            <p>
                                All recommended mods below are verified against MeteorBounce. You can install them now, pick only a few, or skip and return anytime.
                            </p>
                            <div class="dependency-preview">
                                {#if selectedAutoDependencies.length > 0}
                                    <span>Also installs: <strong>{selectedAutoDependencies.join(", ")}</strong></span>
                                    <span class="sep">·</span>
                                {/if}
                                <span>Fabric API &amp; Kotlin already bundled</span>
                            </div>
                        </div>

                        <div class="setup-actions">
                            <div class="selection-links">
                                <button type="button" class="link-btn" disabled={busy || isReadOnly} onclick={selectRecommendedDefaults}>
                                    Select Recommended
                                </button>
                                <button type="button" class="link-btn" disabled={busy || isReadOnly} onclick={clearSelection}>
                                    Clear
                                </button>
                            </div>
                            <div class="setup-buttons">
                                <button
                                    type="button"
                                    class="ghost-btn"
                                    disabled={busy}
                                    onclick={handleSkipSetup}
                                >
                                    Skip for Now
                                </button>
                                <button
                                    type="button"
                                    class="primary-btn"
                                    disabled={busy || isReadOnly || selectedIds.size === 0}
                                    onclick={handleInstallSelected}
                                >
                                    Install Selected ({selectedIds.size})
                                </button>
                            </div>
                        </div>
                    </section>
                {:else if selectedIds.size > 0}
                    <section class="batch-bar">
                        <div class="dependency-preview">
                            <span><strong>{selectedIds.size}</strong> selected</span>
                            {#if selectedAutoDependencies.length > 0}
                                <span class="sep">·</span>
                                <span>Also installs: <strong>{selectedAutoDependencies.join(", ")}</strong></span>
                            {/if}
                            <span class="sep">·</span>
                            <span>Fabric API &amp; Kotlin already bundled</span>
                        </div>
                        <div class="setup-buttons">
                            <button type="button" class="ghost-btn small" disabled={busy} onclick={clearSelection}>
                                Clear
                            </button>
                            <button
                                type="button"
                                class="primary-btn small"
                                disabled={busy || isReadOnly}
                                onclick={handleInstallSelected}
                            >
                                Install Selected ({selectedIds.size})
                            </button>
                        </div>
                    </section>
                {/if}

                {#each catalogSections as section (section.tier)}
                    <section class="catalog-section">
                        <div class="section-header">
                            <div>
                                <h2>{section.title}</h2>
                                <p>{section.description}</p>
                            </div>
                            <span
                                class="tier-pill"
                                class:tested={section.tier === "tested"}
                                class:curated={section.tier === "curated"}
                            >
                                {section.headerBadge}
                            </span>
                        </div>

                        <div class="mod-grid">
                            {#each section.mods as mod (mod.projectId)}
                                <article class="mod-card" class:selected={selectedIds.has(mod.projectId)}>
                                    <div class="mod-top">
                                        <div class="mod-heading">
                                            {#if canSelectCatalogMod(mod) && !isReadOnly}
                                                <label class="checkbox-wrap" aria-label={`Select ${mod.name}`}>
                                                    <input
                                                        type="checkbox"
                                                        checked={selectedIds.has(mod.projectId)}
                                                        disabled={busy}
                                                        onchange={() => toggleSelection(mod.projectId)}
                                                    />
                                                </label>
                                            {/if}
                                            <div>
                                                <h3>{mod.name}</h3>
                                                <div class="mod-tags">
                                                    <span
                                                        class="tier-pill"
                                                        class:tested={section.tier === "tested"}
                                                        class:curated={section.tier === "curated"}
                                                    >
                                                        {section.cardBadge}
                                                    </span>
                                                    <span class="cat-pill">{mod.category}</span>
                                                    {#if mod.updateAvailable}
                                                        <span class="status-pill amber">UPDATE AVAILABLE</span>
                                                    {:else if mod.installedExternally}
                                                        <span class="status-pill muted">EXTERNAL</span>
                                                    {:else if mod.installed}
                                                        <span class="status-pill green">INSTALLED</span>
                                                    {/if}
                                                </div>
                                            </div>
                                        </div>
                                    </div>

                                    <p class="mod-summary">{mod.summary}</p>

                                    {#if mod.integrationNote}
                                        <div class="integration-note">{mod.integrationNote}</div>
                                    {/if}

                                    {#if mod.autoDependencies.length > 0 && !mod.installed}
                                        <div class="dep-chip">
                                            Also installs: {mod.autoDependencies.join(", ")}
                                        </div>
                                    {/if}

                                    <div class="mod-footer">
                                        <div class="version-meta">
                                            {#if mod.installed && mod.installedVersion}
                                                <span>v{mod.installedVersion}</span>
                                                {#if mod.updateAvailable && mod.latestVersion}
                                                    <span>→ v{mod.latestVersion}</span>
                                                {/if}
                                            {:else if mod.latestVersion}
                                                <span>v{mod.latestVersion}</span>
                                            {:else}
                                                <span>Resolving on install</span>
                                            {/if}
                                            {#if mod.latestSizeBytes}
                                                <span>· {formatBytes(mod.latestSizeBytes)}</span>
                                            {/if}
                                        </div>

                                        {#if mod.installedExternally}
                                            <span class="installed-label">Loaded externally</span>
                                        {:else if mod.updateAvailable}
                                            <button
                                                type="button"
                                                class="primary-btn small"
                                                disabled={busy || isReadOnly}
                                                onclick={() => runInstall([mod.projectId], false, `Updating ${mod.name}...`)}
                                            >
                                                Update
                                            </button>
                                        {:else if mod.installed}
                                            <span class="installed-label green">Installed</span>
                                        {:else}
                                            <button
                                                type="button"
                                                class="ghost-btn small"
                                                disabled={busy || isReadOnly}
                                                onclick={() => runInstall([mod.projectId], false, `Installing ${mod.name}...`)}
                                            >
                                                Install
                                            </button>
                                        {/if}
                                    </div>
                                </article>
                            {/each}
                        </div>
                    </section>
                {/each}
            {:else if activeTab === "search"}
                <section class="search-section">
                    <div class="unverified-warning-banner" role="alert">
                        <span class="status-pill amber">UNVERIFIED COMMUNITY SEARCH</span>
                        <p>
                            Community Modrinth Search — Mods marked <strong>Unverified</strong> have not been tested with MeteorBounce and may conflict with client mixins.
                        </p>
                    </div>

                    <form class="search-bar" onsubmit={handleSearchSubmit}>
                        <input
                            type="search"
                            value={searchQuery}
                            placeholder={`Search Fabric ${snapshot.mcVersion} mods on Modrinth...`}
                            disabled={snapshot.disabled}
                            oninput={handleSearchInput}
                        />
                        <span class="scope-chip">Fabric · {snapshot.mcVersion}</span>
                        <button type="submit" class="primary-btn" disabled={snapshot.disabled || searching || !searchQuery.trim()}>
                            {searching ? "Searching..." : "Search"}
                        </button>
                    </form>

                    {#if searchError}
                        <div class="notice-banner error">
                            <div class="notice-content">
                                <strong>Search Error</strong>
                                <p>{searchError}</p>
                            </div>
                        </div>
                    {:else if searching && searchHits.length === 0}
                        <div class="panel-card empty-state">
                            <strong>Searching Modrinth...</strong>
                            <p>Filtering for Fabric {snapshot.mcVersion} compatible projects.</p>
                        </div>
                    {:else if !hasSearched}
                        <div class="panel-card empty-state">
                            <strong>Search Modrinth</strong>
                            <p>Enter a mod name or keyword above to find Fabric {snapshot.mcVersion} mods. Tested and curated catalog mods are marked automatically.</p>
                        </div>
                    {:else if searchHits.length === 0}
                        <div class="panel-card empty-state">
                            <strong>No Fabric {snapshot.mcVersion} matches found</strong>
                            <p>Try a broader query or check the Recommended &amp; Curated tab.</p>
                        </div>
                    {:else}
                        <div class="search-results">
                            {#each searchHits as hit (hit.projectId)}
                                <article
                                    class="search-hit-card"
                                    class:unverified={hit.tier !== "tested" && hit.tier !== "curated"}
                                    class:confirming={pendingUnverifiedInstall?.projectId === hit.projectId}
                                >
                                    <div class="card-row">
                                        <div class="hit-main">
                                            <div class="hit-icon">
                                                {#if hit.iconUrl && !brokenIconIds.has(hit.projectId)}
                                                    <img
                                                        src={hit.iconUrl}
                                                        alt=""
                                                        onerror={() => handleIconError(hit.projectId)}
                                                    />
                                                {:else}
                                                    <span>{hit.title.slice(0, 2).toUpperCase()}</span>
                                                {/if}
                                            </div>

                                            <div class="hit-info">
                                                <div class="hit-title-row">
                                                    <h3>{hit.title}</h3>
                                                    {#if hit.tier === "tested"}
                                                        <span class="tier-pill tested">TESTED</span>
                                                    {:else if hit.tier === "curated"}
                                                        <span class="tier-pill curated">CURATED</span>
                                                    {:else}
                                                        <span class="tier-pill unverified">UNVERIFIED · COMMUNITY</span>
                                                    {/if}
                                                </div>
                                                <div class="hit-meta">
                                                    <span>by {hit.author}</span>
                                                    <span>·</span>
                                                    <span>{formatDownloads(hit.downloads)} downloads</span>
                                                    <span>·</span>
                                                    <code>{hit.slug}</code>
                                                </div>
                                                <p class="hit-desc">{hit.description}</p>
                                            </div>
                                        </div>

                                        <div class="hit-action">
                                            {#if hit.installedExternally}
                                                <span class="installed-label">Installed externally</span>
                                            {:else if hit.installed}
                                                <span class="installed-label green">Managed / Installed</span>
                                            {:else}
                                                <button
                                                    type="button"
                                                    class={hit.tier !== "tested" && hit.tier !== "curated" ? "amber-btn small" : "primary-btn small"}
                                                    disabled={busy || isReadOnly}
                                                    onclick={() => requestInstallFromSearch(hit)}
                                                >
                                                    Install
                                                </button>
                                            {/if}
                                        </div>
                                    </div>

                                    {#if pendingUnverifiedInstall?.projectId === hit.projectId}
                                        <div class="inline-confirm warning" role="alert">
                                            <div class="confirm-copy">
                                                <span class="status-pill amber">CONFIRM UNVERIFIED MOD</span>
                                                <strong>{pendingUnverifiedInstall.title}</strong>
                                                <p>
                                                    This community mod is marked <strong>UNVERIFIED</strong>, has not been tested with MeteorBounce, and may conflict with client mixins or other mods. Install anyway?
                                                </p>
                                            </div>
                                            <div class="confirm-actions">
                                                <button type="button" class="ghost-btn small" onclick={() => (pendingUnverifiedInstall = null)}>
                                                    Cancel
                                                </button>
                                                <button
                                                    type="button"
                                                    class="amber-btn small"
                                                    disabled={busy || isReadOnly}
                                                    onclick={confirmUnverifiedInstall}
                                                >
                                                    Install Unverified Mod
                                                </button>
                                            </div>
                                        </div>
                                    {/if}
                                </article>
                            {/each}
                        </div>
                    {/if}
                </section>
            {:else}
                <section class="installed-section">
                    <div class="panel-card">
                        <div class="section-header">
                            <div>
                                <h2>Managed Companion Mods</h2>
                                <p>Fabric JARs installed and tracked in <code>{snapshot.modsDir}</code>.</p>
                            </div>
                            {#if updatableProjectIds.length > 0}
                                <button
                                    type="button"
                                    class="primary-btn small"
                                    disabled={busy || isReadOnly}
                                    onclick={handleUpdateAll}
                                >
                                    Update All ({updatableProjectIds.length})
                                </button>
                            {/if}
                        </div>

                        {#if managedMods.length === 0}
                            <div class="empty-inline">
                                No companion mods are managed by MeteorBounce yet. Browse the Recommended &amp; Curated tab or Search Modrinth to add some.
                            </div>
                        {:else}
                            <div class="managed-list">
                                {#each managedMods as mod (mod.projectId)}
                                    <div
                                        class="managed-row"
                                        class:confirming={pendingDependencyRemoval?.projectId === mod.projectId}
                                    >
                                        <div class="card-row">
                                            <div class="managed-info">
                                                <div class="managed-title-row">
                                                    <strong>{mod.name}</strong>
                                                    <span class="tier-pill"
                                                        class:tested={mod.tier === "tested"}
                                                        class:curated={mod.tier === "curated"}
                                                        class:unverified={mod.tier === "unverified"}
                                                    >
                                                        {mod.tier.toUpperCase()}
                                                    </span>
                                                    {#if mod.loaded}
                                                        <span class="status-pill green">LOADED</span>
                                                    {:else}
                                                        <span class="status-pill amber">PENDING RESTART</span>
                                                    {/if}
                                                    {#if mod.updateAvailable && mod.latestVersion}
                                                        <span class="status-pill amber">UPDATE → v{mod.latestVersion}</span>
                                                    {/if}
                                                </div>
                                                <div class="managed-meta">
                                                    <span>v{mod.versionNumber}</span>
                                                    <span>·</span>
                                                    <code>{mod.fileName}</code>
                                                </div>
                                                {#if mod.requiredBy.length > 0}
                                                    <div class="required-by">
                                                        Required by: {resolveDependentLabels(mod.requiredBy).join(", ")}
                                                    </div>
                                                {/if}
                                            </div>

                                            <div class="managed-actions">
                                                {#if mod.updateAvailable}
                                                    <button
                                                        type="button"
                                                        class="primary-btn small"
                                                        disabled={busy || isReadOnly}
                                                        onclick={() => runInstall([mod.projectId], false, `Updating ${mod.name}...`)}
                                                    >
                                                        Update
                                                    </button>
                                                {/if}
                                                <button
                                                    type="button"
                                                    class="danger-btn small"
                                                    disabled={busy || isReadOnly}
                                                    onclick={() => handleRemove(mod, false)}
                                                >
                                                    Remove
                                                </button>
                                            </div>
                                        </div>

                                        {#if pendingDependencyRemoval?.projectId === mod.projectId}
                                            <div class="inline-confirm warning" role="alert">
                                                <div class="confirm-copy">
                                                    <span class="status-pill amber">DEPENDENCY WARNING</span>
                                                    <strong>{pendingDependencyRemoval.name} is still required</strong>
                                                    <p>{pendingDependencyRemoval.message}</p>
                                                    {#if pendingDependencyRemoval.dependents.length > 0}
                                                        <div class="dependents-row">
                                                            {#each pendingDependencyRemoval.dependents as depName}
                                                                <span class="cat-pill">{depName}</span>
                                                            {/each}
                                                        </div>
                                                    {/if}
                                                </div>
                                                <div class="confirm-actions">
                                                    <button type="button" class="ghost-btn small" onclick={() => (pendingDependencyRemoval = null)}>
                                                        Cancel
                                                    </button>
                                                    <button
                                                        type="button"
                                                        class="danger-btn small"
                                                        disabled={busy || isReadOnly}
                                                        onclick={confirmForceRemoval}
                                                    >
                                                        Remove Anyway
                                                    </button>
                                                </div>
                                            </div>
                                        {/if}
                                    </div>
                                {/each}
                            </div>
                        {/if}
                    </div>

                    <div class="two-col-grid">
                        <div class="panel-card">
                            <div class="section-header compact">
                                <div>
                                    <h2>Active MeteorBounce Integrations</h2>
                                    <p>Runtime bridges currently active with loaded Fabric mods.</p>
                                </div>
                                <span class="tab-count">{activeIntegrations.length}</span>
                            </div>

                            {#if activeIntegrations.length === 0}
                                <div class="empty-inline">
                                    No supported companion integrations are active in the current launch.
                                </div>
                            {:else}
                                <div class="integration-list">
                                    {#each activeIntegrations as integration (integration.modId)}
                                        <div class="integration-item">
                                            <div class="integration-head">
                                                <strong>{integration.name}</strong>
                                                <span class="version-chip">v{integration.version}</span>
                                            </div>
                                            <p>{integration.status}</p>
                                        </div>
                                    {/each}
                                </div>
                            {/if}
                        </div>

                        <div class="panel-card">
                            <div class="section-header compact">
                                <div>
                                    <h2>Soft Overlap Hints</h2>
                                    <p>Advisory checks between loaded Fabric mods and enabled MeteorBounce modules.</p>
                                </div>
                                <span class="tab-count">{overlapHints.length}</span>
                            </div>

                            {#if overlapHints.length === 0}
                                <div class="empty-inline">
                                    No overlapping client modules and Fabric companion mods detected.
                                </div>
                            {:else}
                                <div class="integration-list">
                                    {#each overlapHints as hint (hint.modId)}
                                        <div class="overlap-item">
                                            <div class="integration-head">
                                                <strong>{hint.modName}</strong>
                                                <div class="dependents-row">
                                                    {#each hint.overlappingModules as modName}
                                                        <span class="status-pill amber">{modName}</span>
                                                    {/each}
                                                </div>
                                            </div>
                                            <p>{hint.advice}</p>
                                        </div>
                                    {/each}
                                </div>
                            {/if}
                        </div>
                    </div>
                </section>
            {/if}
        {/if}
    </div>
</div>

<style lang="scss">
  .companion-screen {
    position: fixed;
    inset: 0;
    overflow-y: auto;
    display: flex;
    justify-content: center;
    align-items: flex-start;
    background: rgba(8, 4, 18, 0.72);
    color: var(--text-color);
    font-family: var(--font-sans);
    font-size: 13px;
  }

  .shell {
    width: 1080px;
    max-width: 100%;
    padding: 28px 24px 48px;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }

  .top-bar {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 16px;
    padding: 18px 20px;
    border-radius: var(--glass-radius-lg, 12px);
    background: var(--hud-glass-background);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 12px 32px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
  }

  .title-block {
    display: flex;
    flex-direction: column;
    gap: 4px;

    h1 {
      font-size: 24px;
      font-weight: 700;
      letter-spacing: var(--tracking-display, -0.02em);
      color: var(--text-color);
    }

    .subtitle {
      font-size: 13px;
      color: var(--text-dimmed-color);
      opacity: 0.85;
    }
  }

  .eyebrow {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
    font-size: 11px;
    font-weight: 700;
    letter-spacing: var(--tracking-label, 0.05em);
    color: var(--text-dimmed-color);

    .sep {
      opacity: 0.45;
    }
  }

  .catalog-pill {
    padding: 2px 8px;
    border-radius: 999px;
    background: color-mix(in srgb, var(--accent-color) 18%, transparent);
    border: 1px solid var(--glass-border-color);
    color: var(--text-color);
    font-size: 10.5px;
    font-weight: 600;
    font-variant-numeric: tabular-nums;

    &.signed {
      background: rgba(74, 222, 128, 0.14);
      border-color: rgba(74, 222, 128, 0.36);
      color: #86efac;
    }
  }

  .header-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .restart-banner,
  .notice-banner,
  .progress-card,
  .setup-hero,
  .batch-bar,
  .panel-card,
  .result-card {
    border-radius: var(--glass-radius-md, 10px);
    background: linear-gradient(
      165deg,
      color-mix(in srgb, color-mix(in srgb, var(--surface-color) 80%, #241242) 86%, transparent),
      color-mix(in srgb, var(--surface-color) 88%, transparent)
    );
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
  }

  .restart-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    padding: 14px 18px;
    border-color: color-mix(in srgb, var(--accent-color) 60%, rgba(250, 204, 21, 0.45));
    background: linear-gradient(
      135deg,
      color-mix(in srgb, var(--accent-color) 20%, rgba(16, 10, 32, 0.92)),
      rgba(22, 12, 40, 0.92)
    );
  }

  .restart-copy {
    display: flex;
    align-items: center;
    gap: 12px;

    strong {
      display: block;
      font-size: 13.5px;
      color: var(--text-color);
    }

    p {
      font-size: 12px;
      color: var(--text-dimmed-color);
      margin-top: 2px;
    }
  }

  .restart-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .notice-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
    padding: 12px 16px;

    &.info {
      border-color: rgba(168, 85, 247, 0.42);
    }

    &.error {
      border-color: rgba(248, 113, 113, 0.45);
      background: rgba(65, 16, 24, 0.82);
    }

    .notice-content {
      strong {
        display: block;
        font-size: 13px;
        margin-bottom: 2px;
      }

      p {
        font-size: 12px;
        color: var(--text-dimmed-color);
        line-height: 1.4;
      }
    }
  }

  .progress-card {
    padding: 12px 16px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .progress-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    font-size: 12.5px;
  }

  .progress-metrics {
    color: var(--text-dimmed-color);
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }

  .progress-track {
    height: 7px;
    border-radius: 999px;
    overflow: hidden;
    background: rgba(255, 255, 255, 0.08);
  }

  .progress-fill {
    height: 100%;
    border-radius: 999px;
    background: var(--hud-accent-gradient);
    transition: width 0.2s ease;
  }

  .results-stack {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .result-card {
    padding: 12px 16px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;

    &.success {
      border-color: rgba(74, 222, 128, 0.35);
    }

    &.warning {
      border-color: rgba(245, 158, 11, 0.55);
      background: rgba(44, 28, 10, 0.78);
    }

    &.error {
      border-color: rgba(248, 113, 113, 0.48);
      background: rgba(54, 15, 22, 0.78);
    }
  }

  .result-body {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  .result-title {
    display: flex;
    align-items: center;
    gap: 8px;
    font-weight: 600;
  }

  .result-message {
    font-size: 12px;
    color: var(--text-dimmed-color);
    line-height: 1.4;
    user-select: text;
  }

  .result-meta {
    font-size: 11.5px;
    color: var(--text-dimmed-color);
    opacity: 0.9;
    user-select: text;
  }

  .result-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .tabs-bar {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 6px;
    border-radius: var(--glass-radius-md, 10px);
    background: color-mix(in srgb, var(--surface-color) 86%, #180d2d);
    border: 1px solid var(--glass-border-color);
  }

  .tab-btn {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 8px 14px;
    border-radius: var(--glass-radius-sm, 8px);
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-dimmed-color);
    font-family: inherit;
    font-size: 13px;
    font-weight: 600;
    cursor: pointer;
    transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease;

    &:hover {
      color: var(--text-color);
      background: rgba(255, 255, 255, 0.06);
    }

    &.active {
      color: var(--text-color);
      background: color-mix(in srgb, var(--accent-color) 24%, rgba(255, 255, 255, 0.05));
      border-color: var(--glass-border-hover-color);
    }
  }

  .tab-count {
    padding: 1px 7px;
    border-radius: 999px;
    font-size: 11px;
    font-variant-numeric: tabular-nums;
    background: rgba(255, 255, 255, 0.08);
    color: var(--text-color);
  }

  .tab-badge-update {
    padding: 1px 7px;
    border-radius: 999px;
    font-size: 10.5px;
    font-variant-numeric: tabular-nums;
    background: rgba(245, 158, 11, 0.2);
    border: 1px solid rgba(245, 158, 11, 0.45);
    color: #fde68a;
  }

  .setup-hero {
    padding: 18px 20px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 18px;
    border-color: var(--glass-border-hover-color);
  }

  .setup-copy {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 6px;

    h2 {
      font-size: 17px;
      font-weight: 700;
    }

    p {
      font-size: 12.5px;
      color: var(--text-dimmed-color);
      line-height: 1.45;
    }
  }

  .setup-actions {
    display: flex;
    flex-direction: column;
    align-items: flex-end;
    gap: 10px;
    flex-shrink: 0;
  }

  .selection-links {
    display: flex;
    gap: 12px;
  }

  .setup-buttons {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .batch-bar {
    padding: 12px 16px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
  }

  .dependency-preview {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
    font-size: 12px;
    color: var(--text-dimmed-color);

    strong {
      color: var(--text-color);
    }

    .sep {
      opacity: 0.5;
    }
  }

  .catalog-section {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .section-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;

    h2 {
      font-size: 16px;
      font-weight: 700;
      letter-spacing: -0.01em;
    }

    p {
      font-size: 12px;
      color: var(--text-dimmed-color);
      margin-top: 2px;
    }

    &.compact {
      margin-bottom: 10px;
    }
  }

  .mod-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  @media (max-width: 820px) {
    .mod-grid,
    .two-col-grid {
      grid-template-columns: 1fr;
    }
  }

  .mod-card {
    display: flex;
    flex-direction: column;
    gap: 10px;
    padding: 14px 16px;
    border-radius: var(--glass-radius-md, 10px);
    background: color-mix(in srgb, var(--surface-color) 84%, #1a0e32);
    border: 1px solid var(--glass-border-color);
    box-shadow: inset 0 1px 0 var(--glass-highlight-color);
    transition: border-color 0.16s ease, background-color 0.16s ease;

    &:hover {
      border-color: var(--glass-border-hover-color);
    }

    &.selected {
      border-color: var(--accent-color);
      background: color-mix(in srgb, var(--accent-color) 14%, rgba(15, 9, 28, 0.92));
    }
  }

  .mod-top {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 10px;
  }

  .mod-heading {
    display: flex;
    align-items: flex-start;
    gap: 10px;

    h3 {
      font-size: 15px;
      font-weight: 600;
      color: var(--text-color);
    }
  }

  .checkbox-wrap {
    display: inline-flex;
    align-items: center;
    padding-top: 2px;
    cursor: pointer;

    input {
      width: 16px;
      height: 16px;
      accent-color: var(--accent-color);
      cursor: pointer;
    }
  }

  .mod-tags {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
    margin-top: 4px;
  }

  .mod-summary {
    font-size: 12.5px;
    color: var(--text-dimmed-color);
    line-height: 1.45;
  }

  .integration-note {
    font-size: 11.5px;
    line-height: 1.4;
    padding: 7px 10px;
    border-radius: 7px;
    background: color-mix(in srgb, var(--accent-color) 12%, rgba(255, 255, 255, 0.03));
    border: 1px solid color-mix(in srgb, var(--accent-color) 32%, transparent);
    color: #e9d5ff;
  }

  .dep-chip {
    font-size: 11.5px;
    color: #c4b5fd;
  }

  .mod-footer {
    margin-top: auto;
    padding-top: 6px;
    border-top: 1px solid rgba(255, 255, 255, 0.07);
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }

  .version-meta {
    font-size: 11.5px;
    color: var(--text-dimmed-color);
    font-variant-numeric: tabular-nums;
    display: flex;
    align-items: center;
    gap: 5px;
  }

  .installed-label {
    font-size: 11.5px;
    font-weight: 600;
    color: var(--text-dimmed-color);

    &.green {
      color: #86efac;
    }
  }

  .tier-pill,
  .status-pill,
  .cat-pill,
  .version-chip {
    display: inline-flex;
    align-items: center;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 10px;
    font-weight: 700;
    letter-spacing: 0.04em;
    white-space: nowrap;
  }

  .tier-pill {
    &.tested {
      background: rgba(74, 222, 128, 0.14);
      border: 1px solid rgba(74, 222, 128, 0.36);
      color: #86efac;
    }

    &.curated {
      background: color-mix(in srgb, var(--accent-color) 20%, transparent);
      border: 1px solid color-mix(in srgb, var(--accent-color) 52%, transparent);
      color: #e9d5ff;
    }

    &.unverified {
      background: rgba(245, 158, 11, 0.18);
      border: 1px solid rgba(245, 158, 11, 0.5);
      color: #fcd34d;
    }
  }

  .status-pill {
    &.green {
      background: rgba(74, 222, 128, 0.14);
      border: 1px solid rgba(74, 222, 128, 0.35);
      color: #86efac;
    }

    &.amber,
    &.warning {
      background: rgba(245, 158, 11, 0.18);
      border: 1px solid rgba(245, 158, 11, 0.5);
      color: #fcd34d;
    }

    &.red {
      background: rgba(248, 113, 113, 0.18);
      border: 1px solid rgba(248, 113, 113, 0.45);
      color: #fca5a5;
    }

    &.muted {
      background: rgba(255, 255, 255, 0.08);
      border: 1px solid rgba(255, 255, 255, 0.16);
      color: var(--text-dimmed-color);
    }
  }

  .cat-pill,
  .version-chip {
    background: rgba(255, 255, 255, 0.07);
    border: 1px solid rgba(255, 255, 255, 0.12);
    color: var(--text-dimmed-color);
    text-transform: uppercase;
  }

  .search-section,
  .installed-section {
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  .unverified-warning-banner {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px 16px;
    border-radius: var(--glass-radius-md, 10px);
    background: rgba(58, 34, 8, 0.85);
    border: 1px solid rgba(245, 158, 11, 0.55);

    p {
      font-size: 12.5px;
      color: #fef3c7;
      line-height: 1.4;
    }
  }

  .search-bar {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 12px;
    border-radius: var(--glass-radius-md, 10px);
    background: color-mix(in srgb, var(--surface-color) 86%, #180d2d);
    border: 1px solid var(--glass-border-color);

    input {
      flex: 1;
      min-width: 0;
      height: 36px;
      padding: 0 12px;
      border-radius: var(--glass-radius-sm, 8px);
      border: 1px solid rgba(255, 255, 255, 0.14);
      background: rgba(6, 3, 14, 0.72);
      color: var(--text-color);
      font-family: inherit;
      font-size: 13px;

      &:focus {
        border-color: var(--accent-color);
      }
    }
  }

  .scope-chip {
    padding: 5px 10px;
    border-radius: 999px;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid rgba(255, 255, 255, 0.12);
    color: var(--text-dimmed-color);
    font-size: 11.5px;
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }

  .inline-confirm {
    padding: 12px 14px;
    border-radius: var(--glass-radius-sm, 8px);
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    border: 1px solid rgba(245, 158, 11, 0.55);
    background: rgba(45, 27, 8, 0.88);
  }

  .confirm-copy {
    display: flex;
    flex-direction: column;
    gap: 5px;

    strong {
      font-size: 14px;
    }

    p {
      font-size: 12px;
      color: #fde68a;
      line-height: 1.4;
    }
  }

  .confirm-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .dependents-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
  }

  .search-results,
  .managed-list,
  .integration-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .search-hit-card.unverified {
    border-color: rgba(245, 158, 11, 0.36);
  }

  .search-hit-card,
  .managed-row {
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
    padding: 14px 16px;
    border-radius: var(--glass-radius-md, 10px);
    background: color-mix(in srgb, var(--surface-color) 84%, #1a0e32);
    border: 1px solid var(--glass-border-color);

    &.confirming {
      border-color: rgba(245, 158, 11, 0.72);
    }
  }

  .card-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
  }

  .hit-main {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    min-width: 0;
  }

  .hit-icon {
    width: 44px;
    height: 44px;
    border-radius: 10px;
    flex-shrink: 0;
    overflow: hidden;
    display: flex;
    align-items: center;
    justify-content: center;
    background: color-mix(in srgb, var(--accent-color) 20%, rgba(255, 255, 255, 0.05));
    border: 1px solid var(--glass-border-color);
    font-weight: 700;
    font-size: 13px;

    img {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }
  }

  .hit-info,
  .managed-info {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  .hit-title-row,
  .managed-title-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }

  .hit-title-row h3,
  .managed-title-row strong {
    font-size: 14.5px;
    font-weight: 600;
  }

  .hit-meta,
  .managed-meta {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
    font-size: 11.5px;
    color: var(--text-dimmed-color);
    font-variant-numeric: tabular-nums;
  }

  .hit-desc {
    font-size: 12.5px;
    color: var(--text-dimmed-color);
    line-height: 1.4;
  }

  .hit-action,
  .managed-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }

  .required-by {
    font-size: 11.5px;
    color: #c4b5fd;
  }

  .panel-card {
    padding: 16px 18px;

    &.error {
      border-color: rgba(248, 113, 113, 0.48);
      background: rgba(54, 15, 22, 0.78);
    }
  }

  .two-col-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }

  .integration-item,
  .overlap-item {
    padding: 10px 12px;
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
    display: flex;
    flex-direction: column;
    gap: 4px;

    p {
      font-size: 12px;
      color: var(--text-dimmed-color);
      line-height: 1.4;
    }
  }

  .overlap-item {
    border-color: rgba(245, 158, 11, 0.35);
    background: rgba(45, 27, 8, 0.45);
  }

  .integration-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .empty-state {
    display: flex;
    flex-direction: column;
    align-items: center;
    text-align: center;
    gap: 8px;
    padding: 28px 20px;

    p {
      font-size: 12.5px;
      color: var(--text-dimmed-color);
      max-width: 540px;
    }
  }

  .empty-inline {
    font-size: 12.5px;
    color: var(--text-dimmed-color);
    padding: 8px 0 2px;
  }

  code {
    font-family: var(--font-mono);
    font-size: 11px;
    padding: 1px 5px;
    border-radius: 4px;
    background: rgba(255, 255, 255, 0.08);
    color: var(--text-color);
  }

  button {
    font-family: inherit;
    font-size: 12.5px;
    font-weight: 600;
    border-radius: var(--glass-radius-sm, 8px);
    padding: 8px 14px;
    cursor: pointer;
    transition: background-color 0.16s ease, border-color 0.16s ease, transform 0.16s ease;

    &.small {
      padding: 6px 11px;
      font-size: 12px;
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }

    &:disabled {
      opacity: 0.5;
      cursor: default;
    }
  }

  .primary-btn {
    background: color-mix(in srgb, var(--accent-color) 82%, #ffffff 10%);
    border: 1px solid color-mix(in srgb, var(--accent-color) 65%, white);
    color: #ffffff;

    &:hover:not(:disabled) {
      background: color-mix(in srgb, var(--accent-color) 92%, #ffffff 14%);
      transform: translateY(-1px);
    }
  }

  .ghost-btn {
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid var(--glass-border-color);
    color: var(--text-color);

    &:hover:not(:disabled) {
      background: rgba(255, 255, 255, 0.12);
      border-color: var(--glass-border-hover-color);
    }
  }

  .close-btn {
    width: 34px;
    height: 34px;
    padding: 0;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid var(--glass-border-color);
    color: var(--text-color);

    &:hover {
      background: rgba(248, 113, 113, 0.22);
      border-color: rgba(248, 113, 113, 0.48);
    }
  }

  .amber-btn {
    background: rgba(217, 119, 6, 0.85);
    border: 1px solid rgba(251, 191, 36, 0.7);
    color: #ffffff;

    &:hover:not(:disabled) {
      background: rgba(217, 119, 6, 0.98);
    }
  }

  .danger-btn {
    background: rgba(220, 38, 38, 0.24);
    border: 1px solid rgba(248, 113, 113, 0.45);
    color: #fecaca;

    &:hover:not(:disabled) {
      background: rgba(220, 38, 38, 0.42);
    }
  }

  .link-btn {
    padding: 2px 4px;
    border: none;
    background: transparent;
    color: #c4b5fd;
    font-size: 12px;

    &:hover:not(:disabled) {
      color: #ffffff;
      text-decoration: underline;
    }
  }
</style>
