<script lang="ts">
    import {createEventDispatcher} from "svelte";
    import {fade, scale} from "svelte/transition";
    import {REST_BASE} from "../../../integration/host";
    import {portal} from "../../../integration/util";
    import {listen} from "../../../integration/ws";
    import type {ProxyCheckResultEvent} from "../../../integration/events";
    import {trackUiTask} from "../../../components/lester_activity_store";
    import {
        defaultRemoteDnsForType,
        matchesPendingProxyCheck,
        normalizeProxyType,
        parseProxyEndpointInput,
        type PendingProxyEndpoint,
        PROXY_TYPES,
        type ProxyType,
        validateProxyForm,
    } from "./proxy_manager_helpers";

    export let visible: boolean;
    export let id: number;
    export let proxyType: string;
    export let host: string;
    export let port: number;
    export let username: string;
    export let requiresAuthentication: boolean;
    export let forwardAuthentication: boolean;
    export let resolveDnsRemotely: boolean;

    const dispatch = createEventDispatcher<{ submitted: void }>();

    let hostPort = "";
    let selectedType: ProxyType = "SOCKS5";
    let localRequiresAuth = false;
    let localUsername = "";
    let localPassword = "";
    let localRemoteDns = true;
    let localForwardAuth = false;
    let skipCheck = false;
    let loading = false;
    let errorMessage = "";
    let initializedKey = "";
    let pendingCheckEndpoint: PendingProxyEndpoint | null = null;

    $: if (visible) {
        const key = `${id}:${host}:${port}:${proxyType}:${username}:${requiresAuthentication}:${forwardAuthentication}:${resolveDnsRemotely}`;
        if (key !== initializedKey) {
            initializedKey = key;
            selectedType = normalizeProxyType(proxyType);
            hostPort = host.includes(":") ? `[${host}]:${port}` : `${host}:${port}`;
            localRequiresAuth = requiresAuthentication;
            localUsername = username ?? "";
            localPassword = "";
            localRemoteDns = selectedType === "SOCKS4" ? false : resolveDnsRemotely;
            localForwardAuth = forwardAuthentication;
            skipCheck = false;
            loading = false;
            errorMessage = "";
            pendingCheckEndpoint = null;
        }
    } else {
        initializedKey = "";
        pendingCheckEndpoint = null;
    }

    $: if (!localRequiresAuth) {
        localUsername = "";
        localPassword = "";
    }

    $: if (selectedType === "SOCKS4") {
        localRemoteDns = false;
    }

    $: originalProxyType = normalizeProxyType(proxyType);
    $: canPreserveStoredPassword = requiresAuthentication && originalProxyType !== "SOCKS4";

    $: isFormValid = validateProxyForm({
        hostPort,
        proxyType: selectedType,
        requiresAuthentication: localRequiresAuth,
        username: localUsername,
        password: localPassword,
        hasExistingCredentials: requiresAuthentication,
        originalProxyType,
    });

    function selectType(nextType: ProxyType) {
        selectedType = nextType;
        localRemoteDns = defaultRemoteDnsForType(nextType);
    }

    function closeModal() {
        visible = false;
        loading = false;
        errorMessage = "";
        pendingCheckEndpoint = null;
    }

    function handleKeydown(event: KeyboardEvent) {
        if (!visible) return;
        if (event.key === "Escape") {
            closeModal();
        }
    }

    async function submitEdit() {
        if (!isFormValid || loading) {
            return;
        }

        const parsed = parseProxyEndpointInput(hostPort, selectedType);
        if (!parsed) {
            errorMessage = "Enter a valid host:port (or [ipv6]:port) with port 1–65535.";
            return;
        }

        loading = true;
        errorMessage = "";
        pendingCheckEndpoint = skipCheck ? null : {host: parsed.host, port: parsed.port};

        try {
            await trackUiTask(
                skipCheck ? "UPDATING PROXY" : "RE-CHECKING PROXY",
                async () => {
                    const response = await fetch(`${REST_BASE}/api/v1/client/proxies/edit`, {
                        method: "POST",
                        headers: {"Content-Type": "application/json"},
                        body: JSON.stringify({
                            id,
                            host: parsed.host,
                            port: parsed.port,
                            type: selectedType,
                            requiresAuthentication: localRequiresAuth,
                            username: localRequiresAuth ? localUsername.trim() : "",
                            password: localRequiresAuth ? localPassword : "",
                            forwardAuthentication: localForwardAuth,
                            resolveDnsRemotely: selectedType === "SOCKS4" ? false : localRemoteDns,
                            skipCheck,
                        }),
                    });

                    if (!response.ok) {
                        const text = await response.text();
                        throw new Error(text || `Failed to edit proxy (${response.status})`);
                    }
                },
                skipCheck ? "PROXY UPDATED" : "PROBE QUEUED",
                "signal",
            );
            dispatch("submitted");
            if (skipCheck) {
                closeModal();
            }
        } catch (err) {
            loading = false;
            pendingCheckEndpoint = null;
            errorMessage = err instanceof Error ? err.message : "Failed to update proxy";
        }
    }

    listen("proxyCheckResult", (event: ProxyCheckResultEvent) => {
        if (!visible || !loading || !matchesPendingProxyCheck(event.proxy, pendingCheckEndpoint)) {
            return;
        }
        pendingCheckEndpoint = null;
        loading = false;
        if (event.error) {
            errorMessage = event.error;
        } else {
            closeModal();
        }
    });
</script>

<svelte:window on:keydown={handleKeydown}/>

{#if visible}
    <div class="proxy-modal-backdrop" transition:fade|global={{duration: 160}} use:portal>
        <div
            class="proxy-modal-card"
            role="dialog"
            aria-modal="true"
            aria-labelledby="edit-proxy-modal-title"
            transition:scale|global={{duration: 180, start: 0.96}}
        >
            <div class="accent-strip" aria-hidden="true"></div>

            <div class="modal-header">
                <div>
                    <span class="modal-eyebrow">NETWORK TUNNEL</span>
                    <h2 id="edit-proxy-modal-title" class="modal-title">Edit Proxy</h2>
                </div>
                <button type="button" class="close-btn" on:click={closeModal} aria-label="Close modal">
                    ×
                </button>
            </div>

            <form class="modal-body" on:submit|preventDefault={submitEdit}>
                {#if errorMessage}
                    <div class="error-box" role="alert">{errorMessage}</div>
                {/if}

                <div class="field-group">
                    <label class="field-label" for="edit-proxy-endpoint">Endpoint</label>
                    <input
                        id="edit-proxy-endpoint"
                        class="text-input"
                        type="text"
                        spellcheck="false"
                        autocomplete="off"
                        placeholder="host:port or [::1]:1080"
                        bind:value={hostPort}
                    />
                </div>

                <div class="field-group">
                    <span class="field-label">Protocol Type</span>
                    <div class="segmented-row" role="group" aria-label="Proxy protocol type">
                        {#each PROXY_TYPES as typeOption}
                            <button
                                type="button"
                                class="segment-btn"
                                class:active={selectedType === typeOption}
                                on:click={() => selectType(typeOption)}
                            >
                                {typeOption}
                            </button>
                        {/each}
                    </div>
                </div>

                <div class="toggle-grid">
                    <label class="toggle-row" class:disabled={selectedType === "SOCKS4"}>
                        <div class="toggle-copy">
                            <span class="toggle-title">Remote DNS Resolution</span>
                            <span class="toggle-hint">
                                {selectedType === "SOCKS4"
                                    ? "SOCKS4 does not support remote domain resolution."
                                    : "Sends raw hostnames through the proxy (zero local DNS leak). Disable only if a server requires local SRV lookup."}
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            disabled={selectedType === "SOCKS4"}
                            bind:checked={localRemoteDns}
                        />
                    </label>

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Requires Authentication</span>
                            <span class="toggle-hint">
                                Stored passwords are never displayed back in the UI. Leave password blank to preserve the existing secret.
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            bind:checked={localRequiresAuth}
                        />
                    </label>

                    {#if localRequiresAuth}
                        <div class="creds-row">
                            <div class="field-group">
                                <label class="field-label" for="edit-proxy-user">Username</label>
                                <input
                                    id="edit-proxy-user"
                                    class="text-input"
                                    type="text"
                                    spellcheck="false"
                                    autocomplete="off"
                                    placeholder="Username"
                                    bind:value={localUsername}
                                />
                            </div>
                            {#if selectedType !== "SOCKS4"}
                                <div class="field-group">
                                    <label class="field-label" for="edit-proxy-pass">Password</label>
                                    <input
                                        id="edit-proxy-pass"
                                        class="text-input"
                                        type="password"
                                        autocomplete="off"
                                        placeholder={canPreserveStoredPassword ? "Leave blank to keep stored password" : "Password (required)"}
                                        bind:value={localPassword}
                                    />
                                </div>
                            {/if}
                        </div>
                    {/if}

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Forward Server-Join Auth</span>
                            <span class="toggle-hint">
                                Routes Yggdrasil server-join auth during ConnectScreen through this proxy (excludes Microsoft OAuth).
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            bind:checked={localForwardAuth}
                        />
                    </label>

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Save Without Live Probe</span>
                            <span class="toggle-hint">
                                Apply changes immediately without running a remote Stage 1 SLP check.
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            bind:checked={skipCheck}
                        />
                    </label>
                </div>

                <div class="modal-footer">
                    <button type="button" class="btn secondary" on:click={closeModal} disabled={loading}>
                        Cancel
                    </button>
                    <button type="submit" class="btn primary" disabled={!isFormValid || loading}>
                        {#if loading}
                            Validating...
                        {:else if skipCheck}
                            Save Changes
                        {:else}
                            Validate &amp; Save
                        {/if}
                    </button>
                </div>
            </form>
        </div>
    </div>
{/if}

<style lang="scss">
  .proxy-modal-backdrop {
    position: fixed;
    inset: 0;
    z-index: 1200;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 24px;
    background: rgba(6, 8, 15, 0.78);
  }

  .proxy-modal-card {
    width: min(560px, 100%);
    max-height: 90vh;
    overflow-y: auto;
    border-radius: 12px;
    background: #0b1019;
    border: 1px solid color-mix(in srgb, var(--accent-color) 42%, rgba(255, 255, 255, 0.12));
    box-shadow: 0 24px 60px rgba(0, 0, 0, 0.75);
    color: var(--menu-text-color);
  }

  .accent-strip {
    height: 3px;
    width: 100%;
    background: linear-gradient(90deg, var(--accent-color), #22d3ee, #10b981);
  }

  .modal-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    padding: 18px 22px 14px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  }

  .modal-eyebrow {
    display: block;
    font-size: 10px;
    font-weight: 700;
    letter-spacing: 0.12em;
    color: #22d3ee;
    margin-bottom: 4px;
  }

  .modal-title {
    margin: 0;
    font-size: 20px;
    font-weight: 700;
    color: var(--menu-text-color);
  }

  .close-btn {
    width: 32px;
    height: 32px;
    border-radius: 8px;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: #101724;
    color: var(--menu-text-color);
    font-size: 20px;
    line-height: 1;
    cursor: pointer;

    &:hover {
      border-color: var(--accent-color);
      background: #182235;
    }
  }

  .modal-body {
    padding: 18px 22px 22px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  .error-box {
    padding: 10px 12px;
    border-radius: 8px;
    background: rgba(252, 65, 48, 0.14);
    border: 1px solid rgba(252, 65, 48, 0.5);
    color: #fecaca;
    font-size: 13px;
    line-height: 1.4;
  }

  .field-group {
    display: flex;
    flex-direction: column;
    gap: 6px;
  }

  .field-label {
    font-size: 12px;
    font-weight: 600;
    color: var(--menu-text-dimmed-color);
    letter-spacing: 0.02em;
  }

  .text-input {
    width: 100%;
    padding: 10px 12px;
    border-radius: 8px;
    border: 1px solid rgba(255, 255, 255, 0.12);
    background: #101724;
    color: var(--menu-text-color);
    font-size: 14px;
    font-family: "Inter", sans-serif;

    &:focus {
      outline: none;
      border-color: #22d3ee;
    }
  }

  .segmented-row {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 8px;
  }

  .segment-btn {
    padding: 9px 12px;
    border-radius: 8px;
    border: 1px solid rgba(255, 255, 255, 0.12);
    background: #101724;
    color: var(--menu-text-dimmed-color);
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 0.04em;
    cursor: pointer;
    transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;

    &:hover {
      border-color: color-mix(in srgb, var(--accent-color) 65%, white);
      color: var(--menu-text-color);
    }

    &.active {
      background: color-mix(in srgb, var(--accent-color) 28%, #101724);
      border-color: var(--accent-color);
      color: var(--menu-text-color);
    }
  }

  .toggle-grid {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .toggle-row {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 14px;
    padding: 10px 12px;
    border-radius: 8px;
    background: #101724;
    border: 1px solid rgba(255, 255, 255, 0.08);
    cursor: pointer;

    &.disabled {
      opacity: 0.55;
      cursor: not-allowed;
    }
  }

  .toggle-copy {
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .toggle-title {
    font-size: 13px;
    font-weight: 600;
    color: var(--menu-text-color);
  }

  .toggle-hint {
    font-size: 11.5px;
    line-height: 1.38;
    color: var(--menu-text-dimmed-color);
  }

  .toggle-checkbox {
    width: 18px;
    height: 18px;
    margin-top: 2px;
    accent-color: var(--accent-color);
    flex-shrink: 0;
  }

  .creds-row {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
    gap: 10px;
    padding: 10px 12px;
    border-radius: 8px;
    background: #131c2c;
    border: 1px solid rgba(34, 211, 238, 0.25);
  }

  .modal-footer {
    display: flex;
    justify-content: flex-end;
    gap: 10px;
    padding-top: 6px;
  }

  .btn {
    padding: 10px 18px;
    border-radius: 8px;
    font-size: 13px;
    font-weight: 700;
    cursor: pointer;
    border: 1px solid transparent;
    transition: background-color 0.15s ease, opacity 0.15s ease;

    &:disabled {
      opacity: 0.5;
      cursor: not-allowed;
    }

    &.secondary {
      background: #101724;
      border-color: rgba(255, 255, 255, 0.14);
      color: var(--menu-text-color);

      &:hover:not(:disabled) {
        background: #182235;
      }
    }

    &.primary {
      background: var(--accent-color);
      color: #ffffff;

      &:hover:not(:disabled) {
        background: var(--accent-hover-color);
      }
    }
  }
</style>
