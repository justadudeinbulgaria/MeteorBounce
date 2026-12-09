<script lang="ts">
    import {onMount} from "svelte";
    import lookup from "country-code-lookup";
    import {REST_BASE} from "../../../integration/host";
    import {
        addProxyFromClipboard,
        checkProxy as checkProxyRest,
        connectToProxy as connectToProxyRest,
        deleteScreen,
        disconnectFromProxy as disconnectFromProxyRest,
        getCurrentProxy,
        getProxies,
        getSession,
        removeProxy as removeProxyRest,
        setProxyFavorite,
    } from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import type {ProxyCheckResultEvent, SessionEvent} from "../../../integration/events";
    import BottomButtonWrapper from "../common/buttons/BottomButtonWrapper.svelte";
    import ButtonContainer from "../common/buttons/ButtonContainer.svelte";
    import IconTextButton from "../common/buttons/IconTextButton.svelte";
    import OptionBar from "../common/optionbar/OptionBar.svelte";
    import Divider from "../common/optionbar/Divider.svelte";
    import MenuList from "../common/menulist/MenuList.svelte";
    import MenuListItem from "../common/menulist/MenuListItem.svelte";
    import MenuListItemTag from "../common/menulist/MenuListItemTag.svelte";
    import MenuListItemButton from "../common/menulist/MenuListItemButton.svelte";
    import Search from "../common/Search.svelte";
    import SwitchSetting from "../common/setting/SwitchSetting.svelte";
    import MultiSelect from "../common/setting/select/MultiSelect.svelte";
    import {notification} from "../common/header/notification_store";
    import {trackUiTask} from "../../../components/lester_activity_store";
    import AddProxyModal from "./AddProxyModal.svelte";
    import EditProxyModal from "./EditProxyModal.svelte";
    import {
        DEFAULT_PROXY_SETTINGS,
        effectiveRemoteDns,
        evaluateOfficialAccountProxyAdvisory,
        filterProxies,
        getFlagImagePath,
        hasProxyCredentials,
        type ProxyRecord,
        type ProxySettings,
        type ProxyTypeFilter,
        reconcileCountryFilter,
        redactProxyForDisplay,
        type SessionLike,
        TYPE_FILTER_OPTIONS,
    } from "./proxy_manager_helpers";

    const lookupCountry = (iso: string): string | undefined => lookup.byIso(iso)?.country;

    let addProxyModalVisible = false;
    let editProxyModalVisible = false;
    let settingsDrawerOpen = false;
    let advisoryDismissed = false;

    let searchQuery = "";
    let favoritesOnly = false;
    let allCountries: string[] = [];
    let countries: string[] = [];
    let seenCountries = new Set<string>();
    let typeFilter: ProxyTypeFilter = "ALL";

    let proxies: ProxyRecord[] = [];
    let currentProxy: ProxyRecord | null = null;
    let currentEditProxy: ProxyRecord | null = null;
    let session: SessionLike | null = null;
    let settings: ProxySettings = {...DEFAULT_PROXY_SETTINGS};
    let probeTargetDraft = "";
    let savingSettings = false;

    $: renderedProxies = filterProxies(
        proxies,
        {
            selectedCountries: countries,
            typeFilter,
            favoritesOnly,
            searchQuery,
        },
        lookupCountry,
    );

    $: advisory = evaluateOfficialAccountProxyAdvisory(session, currentProxy, proxies);
    $: activeDisplay = currentProxy ? redactProxyForDisplay(currentProxy, lookupCountry) : null;

    onMount(async () => {
        await Promise.all([
            refreshProxies(),
            refreshCurrentProxy(),
            refreshSettings(),
            refreshSession(),
        ]);
    });

    async function refreshSession() {
        try {
            session = (await getSession()) as unknown as SessionLike;
        } catch {
            session = null;
        }
    }

    async function refreshCurrentProxy() {
        try {
            currentProxy = (await getCurrentProxy()) as unknown as ProxyRecord | null;
        } catch {
            currentProxy = null;
        }
    }

    async function refreshProxies() {
        const fetched = (await getProxies()) as unknown as ProxyRecord[];
        proxies = fetched;

        const reconciled = reconcileCountryFilter(
            proxies,
            countries,
            seenCountries,
            lookupCountry,
        );
        allCountries = reconciled.allCountries;
        countries = reconciled.selectedCountries;
        seenCountries = reconciled.seenCountries;
    }

    async function refreshSettings() {
        try {
            const response = await fetch(`${REST_BASE}/api/v1/client/proxies/settings`);
            if (!response.ok) return;
            const loaded: ProxySettings = await response.json();
            settings = {...DEFAULT_PROXY_SETTINGS, ...loaded};
            probeTargetDraft = settings.probeTarget;
        } catch {
            // Retain defaults if interop is temporarily unavailable
        }
    }

    async function updateSettings(patch: Partial<ProxySettings>) {
        if (savingSettings) return;
        savingSettings = true;
        try {
            await trackUiTask(
                "SAVING PROXY SETTINGS",
                async () => {
                    const response = await fetch(`${REST_BASE}/api/v1/client/proxies/settings`, {
                        method: "PUT",
                        headers: {"Content-Type": "application/json"},
                        body: JSON.stringify(patch),
                    });
                    if (!response.ok) {
                        throw new Error(`Failed to save settings (${response.status})`);
                    }
                    const updated: ProxySettings = await response.json();
                    settings = {...DEFAULT_PROXY_SETTINGS, ...updated};
                    probeTargetDraft = settings.probeTarget;
                },
                "SETTINGS SAVED",
                "signal",
            );
        } catch (err) {
            notification.set({
                title: "ProxyManager",
                message: err instanceof Error ? err.message : "Failed to save proxy settings",
                error: true,
            });
        } finally {
            savingSettings = false;
        }
    }

    function handleSearch(e: CustomEvent<{ query: string }>) {
        searchQuery = e.detail.query;
    }

    async function removeProxy(id: number) {
        await removeProxyRest(id);
        await Promise.all([refreshProxies(), refreshCurrentProxy()]);
    }

    async function connectToProxy(id: number) {
        await trackUiTask(
            "ACTIVATING PROXY",
            async () => {
                await connectToProxyRest(id);
                await refreshCurrentProxy();
            },
            "PROXY ACTIVE",
            "signal",
        );
        notification.set({
            title: "ProxyManager",
            message: "Active proxy updated",
            error: false,
        });
    }

    async function disconnectFromProxy() {
        await trackUiTask(
            "DISCONNECTING PROXY",
            async () => {
                await disconnectFromProxyRest();
                await refreshCurrentProxy();
            },
            "DIRECT MODE",
            "signal",
        );
        notification.set({
            title: "ProxyManager",
            message: "Switched back to direct connection",
            error: false,
        });
    }

    async function connectToRandomProxy() {
        if (renderedProxies.length === 0) return;
        const candidate = renderedProxies[Math.floor(Math.random() * renderedProxies.length)];
        if (candidate) {
            await connectToProxy(candidate.id);
        }
    }

    async function toggleFavorite(id: number, favorite: boolean) {
        await setProxyFavorite(id, favorite);
        await refreshProxies();
    }

    async function checkProxy(id: number) {
        await trackUiTask(
            "CHECKING PROXY",
            () => checkProxyRest(id),
            "PROBE QUEUED",
            "signal",
        );
    }

    async function fromClipboard() {
        notification.set({
            title: "ProxyManager",
            message: "Checking proxy from clipboard...",
            error: false,
        });
        await trackUiTask(
            "PARSING CLIPBOARD PROXY",
            () => addProxyFromClipboard(),
            "PROBE QUEUED",
            "signal",
        );
    }

    function editProxy(proxy: ProxyRecord) {
        currentEditProxy = proxy;
        editProxyModalVisible = true;
    }

    function isProxyActive(proxy: ProxyRecord): boolean {
        return currentProxy !== null && currentProxy.id === proxy.id;
    }

    listen("session", (event: SessionEvent) => {
        session = event.session as unknown as SessionLike;
    });

    listen("proxyCheckResult", async (event: ProxyCheckResultEvent) => {
        if (event.error && event.proxy) {
            notification.set({
                title: "ProxyManager",
                message: `Proxy failed: ${event.error}`,
                error: true,
            });
        } else if (event.error) {
            notification.set({
                title: "ProxyManager",
                message: event.error,
                error: true,
            });
        } else if (event.proxy) {
            notification.set({
                title: "ProxyManager",
                message: event.checked === false ? "Proxy saved" : "Proxy check succeeded",
                error: false,
            });
            await Promise.all([refreshProxies(), refreshCurrentProxy()]);
        }
    });
</script>

<AddProxyModal
    bind:visible={addProxyModalVisible}
    on:submitted={() => {
        void refreshProxies();
        void refreshCurrentProxy();
    }}
/>

{#if currentEditProxy}
    <EditProxyModal
        bind:visible={editProxyModalVisible}
        id={currentEditProxy.id}
        host={currentEditProxy.host}
        port={currentEditProxy.port}
        proxyType={currentEditProxy.type}
        forwardAuthentication={currentEditProxy.forwardAuthentication}
        resolveDnsRemotely={effectiveRemoteDns(currentEditProxy)}
        username={currentEditProxy.username ?? currentEditProxy.credentials?.username ?? ""}
        requiresAuthentication={hasProxyCredentials(currentEditProxy)}
        on:submitted={() => {
            void refreshProxies();
            void refreshCurrentProxy();
        }}
    />
{/if}

<section class="status-strip" aria-label="Active proxy routing telemetry">
    <div class="status-left">
        <span
            class="status-dot"
            class:active={currentProxy !== null && !currentProxy.bypassed}
            class:bypassed={currentProxy?.bypassed === true}
        ></span>
        <div class="status-copy">
            <div class="status-headline">
                {#if currentProxy && currentProxy.bypassed}
                    <span class="status-label bypassed">BYPASSED ({currentProxy.bypassReason ?? "Bedrock UDP"})</span>
                    {#if activeDisplay}
                        <span class="status-endpoint">{activeDisplay.typeLabel} · {activeDisplay.endpoint}</span>
                    {/if}
                {:else if currentProxy && activeDisplay}
                    <span class="status-label active">ACTIVE TUNNEL</span>
                    <span class="status-endpoint">{activeDisplay.typeLabel} · {activeDisplay.endpoint}</span>
                    <span class="meta-chip cyan">{activeDisplay.dnsLabel}</span>
                    {#if activeDisplay.pingLabel}
                        <span class="meta-chip emerald">{activeDisplay.pingLabel}</span>
                    {/if}
                    {#if activeDisplay.hasCredentials}
                        <span class="meta-chip violet">AUTH</span>
                    {/if}
                    {#if activeDisplay.forwardAuthentication}
                        <span class="meta-chip amber">AUTH FWD</span>
                    {/if}
                {:else}
                    <span class="status-label direct">DIRECT CONNECTION</span>
                    <span class="status-endpoint">No TCP proxy selected · Select a saved proxy or add one below</span>
                {/if}
            </div>
        </div>
    </div>

    <div class="status-actions">
        <button
            type="button"
            class="strip-btn"
            class:open={settingsDrawerOpen}
            on:click={() => (settingsDrawerOpen = !settingsDrawerOpen)}
        >
            {settingsDrawerOpen ? "Hide Policy Settings" : "Policy & Probe Settings"}
        </button>
    </div>
</section>

{#if advisory.showBanner && !advisoryDismissed}
    <aside
        class="official-advisory"
        class:elevated={advisory.severity === "elevated"}
        role="status"
        aria-label="Official account proxy advisory"
    >
        <div class="advisory-copy">
            <span class="advisory-badge">{advisory.title}</span>
            <p class="advisory-text">{advisory.message}</p>
        </div>
        <button
            type="button"
            class="advisory-dismiss"
            on:click={() => (advisoryDismissed = true)}
        >
            Dismiss
        </button>
    </aside>
{/if}

{#if settingsDrawerOpen}
    <section class="settings-panel" aria-label="Proxy policy and probe settings">
        <div class="settings-grid">
            <label class="policy-card">
                <div class="policy-copy">
                    <span class="policy-title">Proxy Server-List Pings</span>
                    <span class="policy-hint">
                        Route Multiplayer status pings through the active proxy and Remote DNS so server lists never leak your real IP.
                    </span>
                </div>
                <input
                    type="checkbox"
                    class="policy-checkbox"
                    checked={settings.proxyServerListPings}
                    disabled={savingSettings}
                    on:change={(e) => updateSettings({proxyServerListPings: e.currentTarget.checked})}
                />
            </label>

            <label class="policy-card warn">
                <div class="policy-copy">
                    <span class="policy-title">Allow Direct Bedrock Bypass</span>
                    <span class="policy-hint">
                        Off by default (fail-closed). Enabling lets Bedrock UDP/RakNet bypass your TCP proxy directly and marks the HUD as Bypassed.
                    </span>
                </div>
                <input
                    type="checkbox"
                    class="policy-checkbox"
                    checked={settings.allowDirectBedrockBypass}
                    disabled={savingSettings}
                    on:change={(e) => updateSettings({allowDirectBedrockBypass: e.currentTarget.checked})}
                />
            </label>

            <label class="policy-card">
                <div class="policy-copy">
                    <span class="policy-title">Opt-In Geo Lookup</span>
                    <span class="policy-hint">
                        When enabled, Stage 2 fetches ipinfo.io strictly through the candidate proxy (never direct). Off by default for zero unsolicited traffic.
                    </span>
                </div>
                <input
                    type="checkbox"
                    class="policy-checkbox"
                    checked={settings.lookupIpInfo}
                    disabled={savingSettings}
                    on:change={(e) => updateSettings({lookupIpInfo: e.currentTarget.checked})}
                />
            </label>

            <form
                class="policy-card probe-card"
                on:submit|preventDefault={() => updateSettings({probeTarget: probeTargetDraft.trim()})}
            >
                <div class="policy-copy">
                    <label class="policy-title" for="proxy-probe-target">SLP Probe Target</label>
                    <span class="policy-hint">
                        Blank uses first non-local saved server or fallback ({settings.effectiveProbeTarget}).
                    </span>
                </div>
                <div class="probe-input-row">
                    <input
                        id="proxy-probe-target"
                        class="probe-input"
                        type="text"
                        spellcheck="false"
                        autocomplete="off"
                        placeholder={settings.effectiveProbeTarget}
                        bind:value={probeTargetDraft}
                    />
                    <button type="submit" class="probe-save-btn" disabled={savingSettings}>
                        Save
                    </button>
                </div>
            </form>
        </div>
    </section>
{/if}

<OptionBar>
    <Search on:search={handleSearch}/>
    <SwitchSetting title="Favorites Only" bind:value={favoritesOnly}/>
    <Divider/>
    <MultiSelect title="Country" options={allCountries} bind:values={countries}/>
    <div class="type-filter-group" role="group" aria-label="Filter proxies by protocol type">
        {#each TYPE_FILTER_OPTIONS as option}
            <button
                type="button"
                class="type-pill"
                class:active={typeFilter === option}
                on:click={() => (typeFilter = option)}
            >
                {option}
            </button>
        {/each}
    </div>
</OptionBar>

<MenuList sortable={false}>
    {#each renderedProxies as proxy (proxy.id)}
        {@const display = redactProxyForDisplay(proxy, lookupCountry)}
        <MenuListItem
            image={getFlagImagePath(proxy.ipInfo?.country, lookupCountry)}
            imageText={display.pingLabel}
            imageTextBackgroundColor={display.pingColor}
            title={display.endpoint}
            favorite={proxy.favorite}
            on:dblclick={() => connectToProxy(proxy.id)}
        >
            <svelte:fragment slot="subtitle">
                <span class="proxy-subtitle">{display.subtitle}</span>
            </svelte:fragment>

            <svelte:fragment slot="tag">
                {#if isProxyActive(proxy)}
                    <MenuListItemTag text={currentProxy?.bypassed ? "BYPASSED" : "ACTIVE"}/>
                {/if}
                <MenuListItemTag text={display.typeLabel}/>
                <MenuListItemTag text={display.dnsLabel}/>
                <MenuListItemTag text={display.countryLabel}/>
                {#if display.hasCredentials}
                    <MenuListItemTag text="AUTH"/>
                {/if}
                {#if display.forwardAuthentication}
                    <MenuListItemTag text="AUTH FWD"/>
                {/if}
            </svelte:fragment>

            <svelte:fragment slot="active-visible">
                <MenuListItemButton title="Delete" icon="trash" on:click={() => removeProxy(proxy.id)}/>
                <MenuListItemButton title="Check" icon="check" on:click={() => checkProxy(proxy.id)}/>
                <MenuListItemButton
                    title="Favorite"
                    icon={proxy.favorite ? "favorite-filled" : "favorite"}
                    on:click={() => toggleFavorite(proxy.id, !proxy.favorite)}
                />
                <MenuListItemButton title="Edit" icon="pen-2" on:click={() => editProxy(proxy)}/>
            </svelte:fragment>

            <svelte:fragment slot="always-visible">
                <MenuListItemButton
                    title={isProxyActive(proxy) ? "Active" : "Connect"}
                    icon="play"
                    on:click={() => connectToProxy(proxy.id)}
                />
            </svelte:fragment>
        </MenuListItem>
    {/each}
</MenuList>

<BottomButtonWrapper>
    <ButtonContainer>
        <IconTextButton icon="icon-plus-circle.svg" title="Add" on:click={() => (addProxyModalVisible = true)}/>
        <IconTextButton icon="icon-clipboard.svg" title="Add Clipboard" on:click={fromClipboard}/>
        <IconTextButton
            icon="icon-random.svg"
            disabled={renderedProxies.length === 0}
            title="Random"
            on:click={connectToRandomProxy}
        />
        <IconTextButton
            icon="icon-disconnect.svg"
            disabled={currentProxy === null}
            title="Disconnect"
            on:click={disconnectFromProxy}
        />
    </ButtonContainer>

    <ButtonContainer>
        <IconTextButton icon="icon-back.svg" title="Back" on:click={() => deleteScreen()}/>
    </ButtonContainer>
</BottomButtonWrapper>

<style lang="scss">
  .status-strip {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
    flex-wrap: wrap;
    background: #0b1019;
    border: 1px solid color-mix(in srgb, var(--accent-color) 34%, rgba(255, 255, 255, 0.1));
    border-radius: 8px;
    padding: 12px 18px;
    margin-bottom: 14px;
  }

  .status-left {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 0;
  }

  .status-dot {
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: #64748b;
    flex-shrink: 0;

    &.active {
      background: #10b981;
      box-shadow: 0 0 10px rgba(16, 185, 129, 0.65);
    }

    &.bypassed {
      background: #f59e0b;
      box-shadow: 0 0 10px rgba(245, 158, 11, 0.65);
    }
  }

  .status-headline {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }

  .status-label {
    font-size: 11px;
    font-weight: 800;
    letter-spacing: 0.08em;
    padding: 3px 9px;
    border-radius: 999px;

    &.direct {
      color: #cbd5e1;
      background: #161f30;
      border: 1px solid rgba(148, 163, 184, 0.35);
    }

    &.active {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.16);
      border: 1px solid rgba(16, 185, 129, 0.45);
    }

    &.bypassed {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.16);
      border: 1px solid rgba(245, 158, 11, 0.5);
    }
  }

  .status-endpoint {
    font-size: 14px;
    font-weight: 600;
    color: var(--menu-text-color);
  }

  .meta-chip {
    font-size: 11px;
    font-weight: 700;
    padding: 2px 8px;
    border-radius: 999px;

    &.cyan {
      color: #a5f3fc;
      background: rgba(34, 211, 238, 0.14);
      border: 1px solid rgba(34, 211, 238, 0.38);
    }

    &.emerald {
      color: #a7f3d0;
      background: rgba(16, 185, 129, 0.14);
      border: 1px solid rgba(16, 185, 129, 0.38);
    }

    &.violet {
      color: #e9d5ff;
      background: color-mix(in srgb, var(--accent-color) 24%, transparent);
      border: 1px solid color-mix(in srgb, var(--accent-color) 52%, transparent);
    }

    &.amber {
      color: #fde68a;
      background: rgba(245, 158, 11, 0.16);
      border: 1px solid rgba(245, 158, 11, 0.48);
    }
  }

  .strip-btn {
    padding: 8px 14px;
    border-radius: 7px;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: #101724;
    color: var(--menu-text-color);
    font-size: 13px;
    font-weight: 600;
    cursor: pointer;
    transition: border-color 0.15s ease, background-color 0.15s ease;

    &:hover,
    &.open {
      border-color: #22d3ee;
      background: #162135;
    }
  }

  .official-advisory {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    padding: 12px 16px;
    margin-bottom: 14px;
    border-radius: 8px;
    background: #1c1509;
    border: 1px solid rgba(245, 158, 11, 0.55);

    &.elevated {
      background: #24140a;
      border-color: rgba(245, 158, 11, 0.85);
    }
  }

  .advisory-copy {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .advisory-badge {
    width: fit-content;
    font-size: 10.5px;
    font-weight: 800;
    letter-spacing: 0.08em;
    color: #fbbf24;
  }

  .advisory-text {
    margin: 0;
    font-size: 13px;
    line-height: 1.4;
    color: #fef3c7;
  }

  .advisory-dismiss {
    padding: 6px 12px;
    border-radius: 6px;
    border: 1px solid rgba(245, 158, 11, 0.5);
    background: #2a1d0b;
    color: #fde68a;
    font-size: 12px;
    font-weight: 700;
    cursor: pointer;
    flex-shrink: 0;

    &:hover {
      background: #3a2810;
    }
  }

  .settings-panel {
    background: #0b1019;
    border: 1px solid rgba(34, 211, 238, 0.28);
    border-radius: 8px;
    padding: 14px 16px;
    margin-bottom: 14px;
  }

  .settings-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
    gap: 12px;
  }

  .policy-card {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    padding: 11px 13px;
    border-radius: 8px;
    background: #101724;
    border: 1px solid rgba(255, 255, 255, 0.08);
    cursor: pointer;

    &.warn {
      border-color: rgba(245, 158, 11, 0.35);
    }

    &.probe-card {
      flex-direction: column;
      cursor: default;
    }
  }

  .policy-copy {
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .policy-title {
    font-size: 13px;
    font-weight: 700;
    color: var(--menu-text-color);
  }

  .policy-hint {
    font-size: 11.5px;
    line-height: 1.38;
    color: var(--menu-text-dimmed-color);
  }

  .policy-checkbox {
    width: 18px;
    height: 18px;
    margin-top: 2px;
    accent-color: var(--accent-color);
    flex-shrink: 0;
  }

  .probe-input-row {
    width: 100%;
    display: flex;
    gap: 8px;
  }

  .probe-input {
    flex: 1;
    min-width: 0;
    padding: 7px 10px;
    border-radius: 6px;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: #0b1019;
    color: var(--menu-text-color);
    font-size: 13px;

    &:focus {
      outline: none;
      border-color: #22d3ee;
    }
  }

  .probe-save-btn {
    padding: 7px 14px;
    border-radius: 6px;
    border: 1px solid var(--accent-color);
    background: color-mix(in srgb, var(--accent-color) 32%, #101724);
    color: var(--menu-text-color);
    font-size: 12px;
    font-weight: 700;
    cursor: pointer;

    &:hover:not(:disabled) {
      background: var(--accent-color);
    }

    &:disabled {
      opacity: 0.5;
      cursor: not-allowed;
    }
  }

  .type-filter-group {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 4px;
    border-radius: 8px;
    background: #101724;
    border: 1px solid rgba(255, 255, 255, 0.1);
  }

  .type-pill {
    padding: 8px 12px;
    border-radius: 6px;
    border: 1px solid transparent;
    background: transparent;
    color: var(--menu-text-dimmed-color);
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 0.04em;
    cursor: pointer;
    transition: background-color 0.15s ease, color 0.15s ease, border-color 0.15s ease;

    &:hover {
      color: var(--menu-text-color);
      background: rgba(255, 255, 255, 0.06);
    }

    &.active {
      color: var(--menu-text-color);
      background: color-mix(in srgb, var(--accent-color) 32%, #101724);
      border-color: var(--accent-color);
    }
  }

  .proxy-subtitle {
    color: var(--menu-text-dimmed-color);
  }
</style>
