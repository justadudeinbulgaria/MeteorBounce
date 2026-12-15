<script lang="ts">
    import MainButton from "./buttons/MainButton.svelte";
    import ChildButton from "./buttons/ChildButton.svelte";
    import ConfettiBackground from "./ConfettiBackground.svelte";
    import UpdateBanner from "./UpdateBanner.svelte";
    import ButtonContainer from "../common/buttons/ButtonContainer.svelte";
    import IconTextButton from "../common/buttons/IconTextButton.svelte";
    import IconButton from "../common/buttons/IconButton.svelte";
    import type {
        ClientUpdateInfo,
        ClientUpdateInstallResult,
        CompanionModsSnapshot,
        McpStatusSnapshot,
    } from "../../../integration/types";
    import type {McpStateChangeEvent} from "../../../integration/events";
    import {
        browse,
        exitClient,
        getClientInfo,
        getClientUpdate,
        getCompanionMods,
        getMcpStatus,
        getMenuMusicState,
        openScreen,
        toggleBackgroundShaderEnabled,
        toggleBasicMode,
        toggleMenuMusicEnabled
    } from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import McpControlCard from "../../clickgui/tabs/McpControlCard.svelte";
    import {fade, fly} from "svelte/transition";
    import {onMount, tick} from "svelte";
    import {notification} from "../common/header/notification_store";
    import {isAnniversary} from "../../../util/utils";
    import {portal} from "../../../integration/util";
    import {titleIntroStage} from "./title_intro_store";

    let regularButtonsShown = true;
    let clientButtonsShown = false;
    let creditsShown = false;
    let creditsPanel: HTMLElement | undefined;
    let mcpModalShown = false;
    let mcpPanel: HTMLElement | undefined;
    let mcpStatus: McpStatusSnapshot | undefined = undefined;
    let previousFocus: HTMLElement | null = null;
    let menuMusicEnabled = true;
    let clientVersion = "";
    let githubConfigured = false;
    let verifiedUpdate: ClientUpdateInfo | undefined = undefined;
    let initialInstallState: ClientUpdateInstallResult | undefined = undefined;

    const COMPANION_SETUP_PROMPTED_KEY = "mb_companion_setup_prompted";
    let companionSnapshot: CompanionModsSnapshot | undefined = undefined;
    let companionSettleReady = false;
    let companionPromptDispatched = false;
    let isDestroyed = false;

    $: mcpPillLabel = !mcpStatus
        ? ""
        : mcpStatus.paused
            ? "MCP PAUSED"
            : mcpStatus.sessionUnlockAll
                ? "MCP FULL AGENTIC · NO DENYLIST"
                : mcpStatus.tier === "FULL"
                    ? "MCP FULL AGENTIC"
                    : `MCP ACTIVE · ${mcpStatus.tier}`;

    $: companionUpdateCount = (() => {
        if (!companionSnapshot) return 0;
        const ids = new Set<string>();
        for (const mod of companionSnapshot.catalogMods) {
            if (mod.updateAvailable) ids.add(mod.projectId);
        }
        for (const mod of companionSnapshot.managedMods) {
            if (mod.updateAvailable) ids.add(mod.projectId);
        }
        return ids.size;
    })();

    $: companionButtonSubtitle = companionSnapshot?.restartRequired
        ? "Restart required — mods staged"
        : companionUpdateCount > 0
            ? `${companionUpdateCount} ${companionUpdateCount === 1 ? "update" : "updates"} available`
            : `Optional ${companionSnapshot?.mcVersion || "26.2"} Fabric mods & Modrinth`;

    function maybeOpenFirstRunCompanions() {
        if (isDestroyed || companionPromptDispatched || !companionSettleReady || !companionSnapshot) {
            return;
        }
        if ($titleIntroStage === "holding" || $titleIntroStage === "flying" || $titleIntroStage === "bumped") {
            return;
        }
        if (!companionSnapshot.setupPromptPending || companionSnapshot.disabled || companionSnapshot.launcherManaged) {
            return;
        }
        if (creditsShown || mcpModalShown) {
            return;
        }
        try {
            if (typeof sessionStorage !== "undefined") {
                if (sessionStorage.getItem(COMPANION_SETUP_PROMPTED_KEY) === "1") {
                    return;
                }
                sessionStorage.setItem(COMPANION_SETUP_PROMPTED_KEY, "1");
            }
        } catch {
            // Ignore restricted storage contexts
        }
        companionPromptDispatched = true;
        openScreen("companion_mods");
    }

    $: if (companionSettleReady && companionSnapshot && $titleIntroStage && !creditsShown) {
        maybeOpenFirstRunCompanions();
    }

    const CREDITS = [
        {
            name: "LiquidBounce",
            by: "CCBlueX",
            note: "Base client, UI, script API and core systems",
            target: "CREDIT_LIQUIDBOUNCE"
        },
        {
            name: "Meteor Client",
            by: "Meteor Development",
            note: "Module sandbox and most combat / movement / render modules",
            target: "CREDIT_METEOR"
        },
        {
            name: "Wurst",
            by: "Wurst-Imperium",
            note: "Hacks merged into the orange Wurst category",
            target: "CREDIT_WURST"
        },
        {
            name: "Wurst7-CevAPI",
            by: "cev",
            note: "Extended Wurst hacks, utilities, and exploits",
            target: "CREDIT_WURST_CEVAPI"
        },
        {
            name: "ThunderHack-Recode",
            by: "Pan4ur",
            note: "Ported combat modules, crystal/explosion & hole utilities",
            target: "CREDIT_THUNDERHACK"
        },
        {
            name: "Anubis",
            by: "4ldenz",
            note: "Ported PvP utilities, procedural Egyptian visuals, AntiVanish & chunk finders",
            target: "CREDIT_ANUBIS"
        },
        {
            name: "Tungsten",
            by: "KaptainWutax & Hackerokuz",
            note: "Physics-accurate tick simulation & pathfinder foundation",
            target: "CREDIT_TUNGSTEN"
        },
        {
            name: "UnionClef (Tungsten & AltoClef)",
            by: "3ndetz & AltoClef contributors",
            note: "Ported Tungsten 1.21.11 physics/hazard rules & MCP server design",
            target: "CREDIT_UNIONCLEF"
        },
        {
            name: "Baritone",
            by: "leijurv, Brady & Meteor Development",
            note: "Bundled task discovery, waypoints, .b commands & pathing API",
            target: "CREDIT_BARITONE"
        },
        {
            name: "Dear ImGui",
            by: "Omar Cornut",
            note: "Optional native C++ performance telemetry overlay",
            target: "CREDIT_IMGUI"
        },
        {
            name: "Fabric",
            by: "FabricMC",
            note: "Mod loader and mapping toolchain everything runs on",
            target: "CREDIT_FABRIC"
        }
    ];

    onMount(() => {
        let destroyed = false;
        isDestroyed = false;

        getClientInfo()
            .then((info) => {
                if (destroyed) return;
                clientVersion = info.clientVersion ?? "";
                githubConfigured = info.githubConfigured === true;
            })
            .catch(() => {
                // Keep defaults if interop is temporarily unavailable
            });

        getMenuMusicState()
            .then((state) => {
                if (destroyed) return;
                menuMusicEnabled = state.enabled;
            })
            .catch(() => {
                // Keep default state if interop is temporarily unavailable
            });

        getCompanionMods()
            .then((snapshot) => {
                if (destroyed) return;
                companionSnapshot = snapshot;
            })
            .catch(() => {
                // Stay silent when offline or when interop is unavailable
            });

        getMcpStatus()
            .then((status) => {
                if (destroyed) return;
                mcpStatus = status;
            })
            .catch(() => {
                // Stay silent when interop is unavailable
            });

        const companionTimer = setTimeout(() => {
            if (destroyed) return;
            companionSettleReady = true;
        }, 1800);

        const updateTimer = setTimeout(async () => {
            try {
                const clientUpdate = await getClientUpdate();
                if (destroyed) return;

                if (clientUpdate.update?.verified) {
                    verifiedUpdate = clientUpdate.update;
                    initialInstallState = clientUpdate.installState;
                    if (!clientUpdate.installState || clientUpdate.installState.status === "failed") {
                        notification.set({
                            title: `Verified Update: MeteorBounce v${clientUpdate.update.clientVersion}`,
                            message: "Ed25519 signature verified — use Install Update on the title screen.",
                            error: false,
                            delay: 9
                        });
                    }
                }
            } catch {
                // Stay silent when offline or when interop is unavailable
            }
        }, 1500);

        return () => {
            destroyed = true;
            isDestroyed = true;
            clearTimeout(companionTimer);
            clearTimeout(updateTimer);
        };
    });

    listen("mcpStateChange", (event: McpStateChangeEvent) => {
        if (!isDestroyed) {
            mcpStatus = event.status;
        }
    });

    listen("socketReady", () => {
        if (!isDestroyed) {
            getMcpStatus()
                .then((status) => {
                    if (!isDestroyed) mcpStatus = status;
                })
                .catch(() => {
                    // Stay silent when interop is unavailable
                });
        }
    });

    async function handleToggleMenuMusic() {
        try {
            const state = await toggleMenuMusicEnabled();
            menuMusicEnabled = state.enabled;
        } catch {
            menuMusicEnabled = !menuMusicEnabled;
        }
    }

    function handleGitHubClick() {
        if (githubConfigured) {
            browse("METEORBOUNCE_GITHUB");
            return;
        }

        notification.set({
            title: "GitHub",
            message: "Repository link will be added once published — see Credits for upstream sources.",
            error: false
        });
    }

    function toggleButtons() {
        if (clientButtonsShown) {
            clientButtonsShown = false;
            setTimeout(() => {
                regularButtonsShown = true;
            }, 750);
        } else {
            regularButtonsShown = false;
            setTimeout(() => {
                clientButtonsShown = true;
            }, 750);
        }
    }

    function trapPanelFocus(event: KeyboardEvent, panel: HTMLElement | undefined) {
        if (!panel) return;
        const focusables = Array.from(
            panel.querySelectorAll<HTMLElement>(
                'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'
            )
        );
        if (focusables.length === 0) {
            event.preventDefault();
            panel.focus();
            return;
        }
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement;
        if (event.shiftKey) {
            if (active === first || active === panel || !panel.contains(active)) {
                event.preventDefault();
                last.focus();
            }
        } else if (active === last || !panel.contains(active)) {
            event.preventDefault();
            first.focus();
        }
    }

    async function openMcpModal() {
        previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        mcpModalShown = true;
        await tick();
        mcpPanel?.focus();
    }

    function closeMcpModal() {
        mcpModalShown = false;
        previousFocus?.focus();
        previousFocus = null;
    }

    async function openCredits() {
        previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
        creditsShown = true;
        await tick();
        creditsPanel?.focus();
    }

    function closeCredits() {
        creditsShown = false;
        previousFocus?.focus();
        previousFocus = null;
    }

    function handleCreditsKeyDown(event: KeyboardEvent) {
        if (mcpModalShown) {
            if (event.key === "Escape") {
                event.preventDefault();
                closeMcpModal();
                return;
            }
            if (event.key === "Tab") {
                trapPanelFocus(event, mcpPanel);
            }
            return;
        }

        if (!creditsShown) return;

        if (event.key === "Escape") {
            event.preventDefault();
            closeCredits();
            return;
        }

        if (event.key === "Tab") {
            trapPanelFocus(event, creditsPanel);
        }
    }
</script>

<svelte:window on:keydown={handleCreditsKeyDown}/>

<div class="title-screen">
    {#if isAnniversary()}
        <ConfettiBackground/>
    {/if}

    <div class="content">
        <div class="main-buttons">
            {#if regularButtonsShown}
                <MainButton title="Singleplayer" subtitle="Offline worlds & local saves" icon="singleplayer" index={0}
                            on:click={() => openScreen("singleplayer")}/>

                <MainButton title="Multiplayer" subtitle="Servers, realms & proxies" icon="multiplayer" let:parentHovered
                            on:click={() => openScreen("multiplayer")} index={1}>
                    <ChildButton title="Realms" icon="realms" {parentHovered}
                                 on:click={() => openScreen("multiplayer_realms")}/>
                    <ChildButton title="Proxies" icon="proxymanager" {parentHovered}
                                 on:click={() => openScreen("proxymanager")}/>
                </MainButton>
                <MainButton title="Meteor Bounce" subtitle="ClickGUI, guides & client tools" icon="liquidbounce" on:click={toggleButtons} index={2}/>
                <MainButton title="Options" subtitle="Video, audio & game controls" icon="options" on:click={() => openScreen("options")} index={3}/>
            {:else if clientButtonsShown}
                <MainButton title="Click GUI" subtitle="Modules, search & HUD editor" icon="clickgui" on:click={() => openScreen("clickgui")} index={0}/>
                <MainButton title="Companion Mods" subtitle={companionButtonSubtitle} icon="mods" on:click={() => openScreen("companion_mods")} index={1}/>
                <MainButton title="Guide & Help" subtitle="Controls, engines & shortcuts" icon="book" on:click={() => openScreen("guide")} index={2}/>
                <!-- <MainButton title="Scripts" icon="scripts" index={3}/> -->
                <MainButton title="Back" subtitle="Return to main menu" icon="back-large" on:click={toggleButtons} index={3}/>
            {/if}
        </div>

        <div class="update-slot">
            {#if mcpStatus?.enabledByLaunchFlag}
                <div class="mcp-pill-wrap">
                    <button
                        type="button"
                        class="mcp-pill"
                        class:danger={mcpStatus.sessionUnlockAll || mcpStatus.tier === "FULL"}
                        class:paused={mcpStatus.paused}
                        on:click={openMcpModal}
                        title="Inspect or configure active MCP AI Agent permissions"
                    >
                        <span
                            class="mcp-pill-dot"
                            class:pulsing={!mcpStatus.paused && (mcpStatus.sessionUnlockAll || mcpStatus.tier === "FULL")}
                        ></span>
                        <span>{mcpPillLabel}</span>
                    </button>
                </div>
            {/if}
            {#if verifiedUpdate}
                <UpdateBanner update={verifiedUpdate} {initialInstallState}/>
            {/if}
        </div>

        <div class="additional-buttons" transition:fly|global={{duration: 700, y: 100}}>
            <ButtonContainer>
                <IconTextButton icon="icon-proxymanager.svg" title="Proxies" on:click={() => openScreen("proxymanager")}/>
                <IconTextButton icon="icon-splitclient.svg" title="Split Client" on:click={() => openScreen("splitclient")}/>
                <IconTextButton icon="icon-book.svg" title="Guide & Help" on:click={() => openScreen("guide")}/>
                <IconTextButton icon="icon-info.svg" title="Credits" on:click={openCredits}/>
                <IconTextButton icon="icon-exit.svg" title="Exit" on:click={exitClient}/>
                <IconTextButton icon="icon-eye.svg" title="Basic Mode" on:click={toggleBasicMode}/>
                <IconButton icon="change-background" title="Toggle Shader" on:click={toggleBackgroundShaderEnabled}/>
                <IconButton
                    icon={menuMusicEnabled ? "music" : "music-off"}
                    title={menuMusicEnabled ? "Mute Menu Music" : "Play Menu Music"}
                    on:click={handleToggleMenuMusic}
                />
            </ButtonContainer>
        </div>

        <div class="social-buttons" transition:fly|global={{duration: 700, y: 100}}>
            <ButtonContainer>
                <div class="version-pill">
                    <span class="version-dot"></span>
                    <span>MeteorBounce{clientVersion ? ` v${clientVersion}` : ""}</span>
                </div>
                <IconButton title="GitHub" icon="github" on:click={handleGitHubClick}/>
            </ButtonContainer>
        </div>

        <div class="credits-footer" transition:fly|global={{duration: 700, y: 100}}>
            Meteor Bounce is built on LiquidBounce, Meteor Client &amp; Wurst — full credits behind the Credits button.
        </div>

        {#if mcpModalShown}
            <!-- svelte-ignore a11y-click-events-have-key-events -->
            <!-- svelte-ignore a11y-no-static-element-interactions -->
            <div class="mcp-modal-backdrop" transition:fade|global={{duration: 200}} use:portal
                 on:click|self={closeMcpModal}>
                <div class="mcp-modal-panel" bind:this={mcpPanel} role="dialog" aria-modal="true" aria-labelledby="mcp-modal-title"
                     tabindex="-1" transition:fly|global={{duration: 300, y: 30}}>
                    <div class="mcp-modal-header">
                        <div class="mcp-modal-title" id="mcp-modal-title">AI Agent / MCP Controls</div>
                        <div class="mcp-modal-subtitle">
                            Live permission tiers, capability scopes, protected module denylist, and emergency stop.
                        </div>
                    </div>
                    <div class="mcp-modal-body">
                        <McpControlCard compact={true}/>
                    </div>
                    <div class="mcp-modal-close">
                        <IconTextButton icon="icon-back.svg" title="Close" on:click={closeMcpModal}/>
                    </div>
                </div>
            </div>
        {/if}

        {#if creditsShown}
            <!-- svelte-ignore a11y-click-events-have-key-events -->
            <!-- svelte-ignore a11y-no-static-element-interactions -->
            <div class="credits-backdrop" transition:fade|global={{duration: 200}} use:portal
                 on:click|self={closeCredits}>
                <div class="credits-panel" bind:this={creditsPanel} role="dialog" aria-modal="true" aria-labelledby="credits-modal-title"
                     tabindex="-1" transition:fly|global={{duration: 300, y: 30}}>
                    <div class="credits-title" id="credits-modal-title">Credits</div>
                    <div class="credits-subtitle">
                        Meteor Bounce builds on open-source Minecraft clients, pathfinders, and libraries.
                        All credit for the underlying work goes to their authors —
                        please support the original projects.
                    </div>
                    <div class="credits-list">
                        {#each CREDITS as credit}
                            <button type="button" class="credit-entry" on:click={() => browse(credit.target)}>
                                <div class="credit-name">{credit.name} <span class="credit-by">by {credit.by}</span></div>
                                <div class="credit-note">{credit.note}</div>
                            </button>
                        {/each}
                    </div>
                    <div class="credits-close">
                        <IconTextButton icon="icon-back.svg" title="Close" on:click={closeCredits}/>
                    </div>
                </div>
            </div>
        {/if}
    </div>
</div>

<style lang="scss">
    .title-screen {
        position: relative;
        isolation: isolate;
        display: flex;
        flex: 1;
        flex-direction: column;
    }

    .content {
        flex: 1;
        display: grid;
        grid-template-areas:
            "a u"
            "b c"
            "d d";
        grid-template-rows: 1fr max-content max-content;
        grid-template-columns: 1fr max-content;
        row-gap: 12px;
        column-gap: 20px;
    }

    .update-slot {
        grid-area: u;
        align-self: start;
        justify-self: end;
        padding-top: 8px;
        display: flex;
        flex-direction: column;
        align-items: flex-end;
        gap: 10px;
    }

    .mcp-pill-wrap {
        display: flex;
        flex-direction: column;
        align-items: flex-start;
    }

    .mcp-pill {
        display: inline-flex;
        align-items: center;
        gap: 8px;
        width: fit-content;
        padding: 7px 14px;
        border-radius: 999px;
        background: linear-gradient(180deg, rgba(28, 20, 12, 0.92), rgba(16, 11, 22, 0.96));
        border: 1px solid rgba(245, 158, 11, 0.65);
        box-shadow:
            0 8px 22px rgba(4, 2, 12, 0.5),
            inset 0 1px 0 rgba(255, 255, 255, 0.08);
        color: #fde68a;
        font-family: inherit;
        font-size: 12px;
        font-weight: 700;
        letter-spacing: 0.04em;
        white-space: nowrap;
        cursor: pointer;
        transition: transform 0.16s ease, border-color 0.16s ease, filter 0.16s ease;

        &:hover {
            transform: translateY(-1px);
            filter: brightness(1.08);
        }

        &:focus-visible {
            outline: 2px solid var(--accent-color);
            outline-offset: 2px;
        }

        &.danger {
            background: linear-gradient(180deg, rgba(38, 12, 18, 0.94), rgba(18, 7, 14, 0.97));
            border-color: rgba(239, 68, 68, 0.78);
            color: #fecaca;

            .mcp-pill-dot {
                background-color: #ef4444;
                box-shadow: 0 0 9px rgba(239, 68, 68, 0.92);
            }
        }

        &.paused {
            background: linear-gradient(180deg, rgba(22, 18, 32, 0.92), rgba(12, 10, 20, 0.96));
            border-color: rgba(148, 163, 184, 0.48);
            color: #cbd5e1;

            .mcp-pill-dot {
                background-color: #94a3b8;
                box-shadow: none;
            }
        }
    }

    .mcp-pill-dot {
        width: 8px;
        height: 8px;
        border-radius: 50%;
        flex-shrink: 0;
        background-color: #f59e0b;
        box-shadow: 0 0 8px rgba(245, 158, 11, 0.85);

        &.pulsing {
            animation: mcp-title-pulse 1.2s ease-in-out infinite;
        }
    }

    @keyframes mcp-title-pulse {
        0%, 100% {
            transform: scale(1);
            opacity: 1;
        }
        50% {
            transform: scale(1.3);
            opacity: 0.55;
        }
    }

    .main-buttons {
        display: flex;
        flex-direction: column;
        row-gap: 14px;
        grid-area: a;
        justify-content: center;
    }

    .additional-buttons {
        grid-area: b;
    }

    .social-buttons {
        grid-area: c;
        align-self: end;
    }

    .version-pill {
        display: flex;
        align-items: center;
        gap: 10px;
        padding: 0 18px;
        height: 58px;
        box-sizing: border-box;
        border-radius: var(--glass-radius-sm, 8px);
        background-color: color-mix(in srgb, var(--accent-color) 14%, rgba(255, 255, 255, 0.03));
        border: 1px solid var(--glass-border-color, rgba(196, 140, 255, 0.24));
        box-shadow: inset 0 1px 0 var(--glass-highlight-color);
        color: var(--menu-text-color);
        font-size: 15px;
        font-weight: 600;
        font-variant-numeric: tabular-nums;
        letter-spacing: 0.01em;
        white-space: nowrap;
        user-select: none;
    }

    .version-dot {
        width: 8px;
        height: 8px;
        border-radius: 50%;
        background-color: var(--accent-color);
        box-shadow: 0 0 10px color-mix(in srgb, var(--accent-color) 80%, transparent);
    }

    .credits-footer {
        grid-area: d;
        padding: 2px 4px 0;
        font-size: 13px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.68;
        pointer-events: none;
        user-select: none;
    }

    .credits-backdrop {
        position: fixed;
        inset: 0;
        width: 100vw;
        height: 100vh;
        z-index: 999;
        display: flex;
        align-items: center;
        justify-content: center;
        background-color: rgba(5, 3, 14, 0.64);
        backdrop-filter: blur(12px);
        -webkit-backdrop-filter: blur(12px);
    }

    .credits-panel {
        width: 540px;
        max-width: 90%;
        max-height: 86vh;
        display: flex;
        flex-direction: column;
        overflow: hidden;
        background-color: color-mix(in srgb, var(--menu-base-color) 92%, #1d1033);
        border: 1px solid var(--glass-border-color, rgba(196, 140, 255, 0.26));
        border-radius: 12px;
        padding: 26px 32px;
        box-shadow:
            0 18px 48px rgba(4, 2, 12, 0.68),
            inset 0 1px 0 var(--glass-highlight-color, rgba(255, 255, 255, 0.08));
    }

    .credits-list {
        flex: 1 1 auto;
        min-height: 0;
        overflow-y: auto;
        padding-right: 4px;
    }

    .credits-title {
        font-size: 32px;
        font-weight: 600;
        color: var(--menu-text-color);
        margin-bottom: 8px;
    }

    .credits-subtitle {
        font-size: 15px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.85;
        line-height: 1.45;
        margin-bottom: 22px;
    }

    .credit-entry {
        display: block;
        width: 100%;
        text-align: left;
        font-family: inherit;
        padding: 12px 14px;
        border-radius: 8px;
        margin-bottom: 10px;
        background-color: rgba(255, 255, 255, 0.04);
        border: 1px solid rgba(255, 255, 255, 0.06);
        transition: background-color 0.18s ease, border-color 0.18s ease, transform 0.18s ease;

        &:hover,
        &:focus-visible {
            background-color: color-mix(in srgb, var(--accent-color) 18%, rgba(255, 255, 255, 0.06));
            border-color: var(--glass-border-hover-color, rgba(196, 140, 255, 0.45));
            transform: translateY(-1px);
            cursor: pointer;
        }

        &:focus-visible {
            outline: 2px solid var(--accent-color);
            outline-offset: 2px;
        }
    }

    .credit-name {
        font-size: 18px;
        font-weight: 600;
        color: var(--menu-text-color);
    }

    .credit-by {
        font-size: 14px;
        font-weight: 400;
        color: var(--menu-text-dimmed-color);
        opacity: 0.8;
    }

    .credit-note {
        font-size: 14px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.72;
        margin-top: 3px;
    }

    .mcp-modal-backdrop {
        position: fixed;
        inset: 0;
        width: 100vw;
        height: 100vh;
        z-index: 999;
        display: flex;
        align-items: center;
        justify-content: center;
        background-color: rgba(5, 3, 14, 0.72);
    }

    .mcp-modal-panel {
        width: 780px;
        max-width: 92vw;
        max-height: 86vh;
        display: flex;
        flex-direction: column;
        overflow: hidden;
        background-color: color-mix(in srgb, var(--menu-base-color) 95%, #1d1033);
        border: 1px solid var(--glass-border-color, rgba(196, 140, 255, 0.28));
        border-radius: 12px;
        padding: 24px 28px;
        box-shadow:
            0 18px 48px rgba(4, 2, 12, 0.72),
            inset 0 1px 0 var(--glass-highlight-color, rgba(255, 255, 255, 0.08));
    }

    .mcp-modal-header {
        flex-shrink: 0;
        margin-bottom: 14px;
    }

    .mcp-modal-title {
        font-size: 24px;
        font-weight: 700;
        color: var(--menu-text-color);
        margin-bottom: 4px;
    }

    .mcp-modal-subtitle {
        font-size: 13px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.86;
        line-height: 1.4;
    }

    .mcp-modal-body {
        flex: 1 1 auto;
        min-height: 0;
        overflow-y: auto;
        padding-right: 4px;
    }

    .mcp-modal-close {
        flex-shrink: 0;
        margin-top: 16px;
        display: flex;
        justify-content: flex-end;
    }

    .credits-close {
        flex-shrink: 0;
        margin-top: 16px;
        display: flex;
        justify-content: flex-end;
    }

    @media screen and (max-width: 1366px) {
        .credits-panel {
            zoom: 0.8;
        }
    }

    @media screen and (max-width: 1200px) {
        .credits-panel {
            zoom: 0.5;
        }
    }

    @media screen and (max-height: 1100px) {
        .credits-panel {
            zoom: 0.8;
        }
    }

    @media screen and (max-height: 700px) {
        .credits-panel {
            zoom: 0.5;
        }
    }

    @media screen and (max-width: 1200px), screen and (max-height: 700px) {
        .mcp-modal-panel {
            padding: 16px 20px;
            max-height: 90vh;
        }

        .mcp-modal-header {
            margin-bottom: 10px;
        }

        .mcp-modal-title {
            font-size: 20px;
        }

        .mcp-modal-close {
            margin-top: 10px;
        }
    }

    @media screen and (max-height: 540px) {
        .credits-panel {
            zoom: 0.4;
        }

        .mcp-modal-panel {
            zoom: 0.88;
            padding: 12px 16px;
            max-height: 92vh;
        }
    }
</style>
