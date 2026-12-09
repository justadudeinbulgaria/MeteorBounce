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
        parseProxyEndpointInput,
        type PendingProxyEndpoint,
        PROXY_TYPES,
        type ProxyType,
        validateProxyForm,
    } from "./proxy_manager_helpers";

    export let visible: boolean;

    const dispatch = createEventDispatcher<{ submitted: void }>();

    let hostPort = "";
    let proxyType: ProxyType = "SOCKS5";
    let requiresAuthentication = false;
    let username = "";
    let password = "";
    let resolveDnsRemotely = true;
    let forwardAuthentication = false;
    let skipCheck = false;
    let loading = false;
    let errorMessage = "";
    let pendingCheckEndpoint: PendingProxyEndpoint | null = null;

    $: if (!requiresAuthentication) {
        username = "";
        password = "";
    }

    $: if (proxyType === "SOCKS4") {
        resolveDnsRemotely = false;
    }

    $: isFormValid = validateProxyForm({
        hostPort,
        proxyType,
        requiresAuthentication,
        username,
        password,
        hasExistingCredentials: false,
    });

    function handleEndpointInput() {
        errorMessage = "";
        if (!hostPort.includes("://") && !hostPort.includes("@")) {
            return;
        }
        const parsed = parseProxyEndpointInput(hostPort, proxyType);
        if (!parsed) {
            return;
        }
        proxyType = parsed.type;
        resolveDnsRemotely = parsed.resolveDnsRemotely;
        hostPort = parsed.host.includes(":")
            ? `[${parsed.host}]:${parsed.port}`
            : `${parsed.host}:${parsed.port}`;
        if (parsed.requiresAuthentication) {
            requiresAuthentication = true;
            username = parsed.username;
            password = parsed.password;
        }
    }

    function selectType(nextType: ProxyType) {
        proxyType = nextType;
        resolveDnsRemotely = defaultRemoteDnsForType(nextType);
    }

    function closeModal() {
        visible = false;
        loading = false;
        pendingCheckEndpoint = null;
        cleanup();
    }

    function cleanup() {
        hostPort = "";
        proxyType = "SOCKS5";
        requiresAuthentication = false;
        username = "";
        password = "";
        resolveDnsRemotely = true;
        forwardAuthentication = false;
        skipCheck = false;
        errorMessage = "";
        pendingCheckEndpoint = null;
    }

    function handleKeydown(event: KeyboardEvent) {
        if (!visible) return;
        if (event.key === "Escape") {
            closeModal();
        }
    }

    async function submitProxy() {
        if (!isFormValid || loading) {
            return;
        }

        const parsed = parseProxyEndpointInput(hostPort, proxyType);
        if (!parsed) {
            errorMessage = "Enter a valid host:port (or [ipv6]:port) with port 1–65535.";
            return;
        }

        loading = true;
        errorMessage = "";
        pendingCheckEndpoint = skipCheck ? null : {host: parsed.host, port: parsed.port};

        const effectiveUser = requiresAuthentication ? (username.trim() || parsed.username.trim()) : "";
        const effectivePass = requiresAuthentication ? (password || parsed.password) : "";

        try {
            await trackUiTask(
                skipCheck ? "SAVING PROXY" : "CHECKING PROXY",
                async () => {
                    const response = await fetch(`${REST_BASE}/api/v1/client/proxies/add`, {
                        method: "POST",
                        headers: {"Content-Type": "application/json"},
                        body: JSON.stringify({
                            host: parsed.host,
                            port: parsed.port,
                            username: effectiveUser,
                            password: effectivePass,
                            type: proxyType,
                            forwardAuthentication,
                            resolveDnsRemotely: proxyType === "SOCKS4" ? false : resolveDnsRemotely,
                            skipCheck,
                        }),
                    });

                    if (!response.ok) {
                        const text = await response.text();
                        throw new Error(text || `Failed to add proxy (${response.status})`);
                    }
                },
                skipCheck ? "PROXY SAVED" : "PROBE QUEUED",
                "signal",
            );
            dispatch("submitted");
            if (skipCheck) {
                closeModal();
            }
        } catch (err) {
            loading = false;
            pendingCheckEndpoint = null;
            errorMessage = err instanceof Error ? err.message : "Failed to add proxy";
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
            aria-labelledby="add-proxy-modal-title"
            transition:scale|global={{duration: 180, start: 0.96}}
        >
            <div class="accent-strip" aria-hidden="true"></div>

            <div class="modal-header">
                <div>
                    <span class="modal-eyebrow">NETWORK TUNNEL</span>
                    <h2 id="add-proxy-modal-title" class="modal-title">Add Proxy</h2>
                </div>
                <button type="button" class="close-btn" on:click={closeModal} aria-label="Close modal">
                    ×
                </button>
            </div>

            <form class="modal-body" on:submit|preventDefault={submitProxy}>
                {#if errorMessage}
                    <div class="error-box" role="alert">{errorMessage}</div>
                {/if}

                <div class="field-group">
                    <label class="field-label" for="add-proxy-endpoint">Endpoint or Proxy URI</label>
                    <input
                        id="add-proxy-endpoint"
                        class="text-input"
                        type="text"
                        spellcheck="false"
                        autocomplete="off"
                        placeholder="host:port, [::1]:1080, or socks5h://user:pass@host:1080"
                        bind:value={hostPort}
                        on:input={handleEndpointInput}
                    />
                </div>

                <div class="field-group">
                    <span class="field-label">Protocol Type</span>
                    <div class="segmented-row" role="group" aria-label="Proxy protocol type">
                        {#each PROXY_TYPES as typeOption}
                            <button
                                type="button"
                                class="segment-btn"
                                class:active={proxyType === typeOption}
                                on:click={() => selectType(typeOption)}
                            >
                                {typeOption}
                            </button>
                        {/each}
                    </div>
                </div>

                <div class="toggle-grid">
                    <label class="toggle-row" class:disabled={proxyType === "SOCKS4"}>
                        <div class="toggle-copy">
                            <span class="toggle-title">Remote DNS Resolution</span>
                            <span class="toggle-hint">
                                {proxyType === "SOCKS4"
                                    ? "SOCKS4 requires IPv4 addresses and does not support remote DNS."
                                    : "Resolves server hostnames through the proxy to prevent local ISP DNS leaks. Disable if a server requires local SRV records."}
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            disabled={proxyType === "SOCKS4"}
                            bind:checked={resolveDnsRemotely}
                        />
                    </label>

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Requires Authentication</span>
                            <span class="toggle-hint">
                                {proxyType === "SOCKS4"
                                    ? "Optional SOCKS4 user ID (passwords are not used by SOCKS4)."
                                    : "Credentials are redacted from logs, HUD cards, and MCP output."}
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            bind:checked={requiresAuthentication}
                        />
                    </label>

                    {#if requiresAuthentication}
                        <div class="creds-row">
                            <div class="field-group">
                                <label class="field-label" for="add-proxy-user">Username</label>
                                <input
                                    id="add-proxy-user"
                                    class="text-input"
                                    type="text"
                                    spellcheck="false"
                                    autocomplete="off"
                                    placeholder="Username"
                                    bind:value={username}
                                />
                            </div>
                            {#if proxyType !== "SOCKS4"}
                                <div class="field-group">
                                    <label class="field-label" for="add-proxy-pass">Password</label>
                                    <input
                                        id="add-proxy-pass"
                                        class="text-input"
                                        type="password"
                                        autocomplete="off"
                                        placeholder="Password"
                                        bind:value={password}
                                    />
                                </div>
                            {/if}
                        </div>
                    {/if}

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Forward Server-Join Auth</span>
                            <span class="toggle-hint">
                                Proxies Yggdrasil server-join auth during ConnectScreen only. Excludes Alt Manager Microsoft OAuth logins.
                            </span>
                        </div>
                        <input
                            type="checkbox"
                            class="toggle-checkbox"
                            bind:checked={forwardAuthentication}
                        />
                    </label>

                    <label class="toggle-row">
                        <div class="toggle-copy">
                            <span class="toggle-title">Save Without Live Probe</span>
                            <span class="toggle-hint">
                                Store immediately without running the Stage 1 Minecraft port-25565 SLP check (useful for offline or private LAN proxies).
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
                            Checking Tunnel...
                        {:else if skipCheck}
                            Save Proxy
                        {:else}
                            Validate &amp; Add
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
