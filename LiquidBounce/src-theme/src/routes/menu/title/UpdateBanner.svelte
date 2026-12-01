<script lang="ts">
    import {fly} from "svelte/transition";
    import type {ClientUpdateInfo, ClientUpdateInstallResult} from "../../../integration/types";
    import {browse, installClientUpdate} from "../../../integration/rest";
    import {notification} from "../common/header/notification_store";

    export let update: ClientUpdateInfo;
    export let initialInstallState: ClientUpdateInstallResult | undefined = undefined;

    let installing = false;
    let installState: ClientUpdateInstallResult | undefined = initialInstallState;

    $: shortFingerprint = update.keyFingerprint
        ? update.keyFingerprint.replace(/^SHA256:/, "").slice(0, 12)
        : "";
    $: sizeMb = update.jarSizeBytes
        ? `${(update.jarSizeBytes / (1024 * 1024)).toFixed(1)} MB`
        : "";

    async function handleInstall() {
        if (installing || installState?.status === "installed" || installState?.status === "manual_swap_required") {
            return;
        }
        installing = true;
        try {
            const result = await installClientUpdate();
            installState = result;
            notification.set({
                title: result.status === "failed"
                    ? "Update Verification Failed"
                    : `MeteorBounce v${update.clientVersion ?? ""} Ready`,
                message: result.message,
                error: result.status === "failed",
                delay: 8,
            });
        } catch {
            installState = {
                status: "failed",
                message: "Could not complete update download. Check your connection and try again.",
                requiresManualSwap: false,
            };
        } finally {
            installing = false;
        }
    }

    function handleReleaseNotes() {
        browse("METEORBOUNCE_RELEASES");
    }
</script>

<div class="update-banner" transition:fly|global={{duration: 450, y: -16}}>
    <div class="banner-header">
        <span class="verified-pill" title={update.keyFingerprint ?? "Ed25519 signature verified"}>
            <span class="verified-dot"></span>
            Verified Genuine
        </span>
        {#if shortFingerprint}
            <span class="fingerprint" title={update.keyFingerprint}>Key {shortFingerprint}</span>
        {/if}
    </div>

    <div class="banner-title">
        MeteorBounce v{update.clientVersion ?? "New"} available
    </div>
    <div class="banner-meta">
        {#if update.minecraftVersion}MC {update.minecraftVersion}{/if}
        {#if update.minecraftVersion && sizeMb} · {/if}
        {#if sizeMb}{sizeMb}{/if}
    </div>

    {#if installState}
        <div class="install-message" class:error={installState.status === "failed"}>
            {installState.message}
        </div>
    {/if}

    <div class="banner-actions">
        <button
            type="button"
            class="action-btn primary"
            disabled={installing || installState?.status === "installed" || installState?.status === "manual_swap_required"}
            on:click={handleInstall}
        >
            {#if installing}
                Verifying &amp; Installing...
            {:else if installState?.status === "installed"}
                Restart to Apply
            {:else if installState?.status === "manual_swap_required"}
                Staged in mods/
            {:else}
                Install Update
            {/if}
        </button>

        <button type="button" class="action-btn secondary" on:click={handleReleaseNotes}>
            Release Notes
        </button>
    </div>
</div>

<style lang="scss">
    .update-banner {
        width: 340px;
        padding: 16px 18px;
        box-sizing: border-box;
        border-radius: var(--glass-radius-md, 10px);
        background: linear-gradient(
            180deg,
            color-mix(in srgb, color-mix(in srgb, var(--menu-base-color) 88%, #2a144b) 78%, transparent),
            color-mix(in srgb, color-mix(in srgb, var(--menu-base-color) 94%, #120922) 84%, transparent)
        );
        border: 1px solid var(--glass-border-color, rgba(196, 140, 255, 0.28));
        box-shadow:
            0 12px 32px rgba(4, 2, 12, 0.45),
            inset 0 1px 0 var(--glass-highlight-color, rgba(255, 255, 255, 0.08));
        display: flex;
        flex-direction: column;
        gap: 8px;
        user-select: none;
    }

    .banner-header {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: 8px;
    }

    .verified-pill {
        display: inline-flex;
        align-items: center;
        gap: 6px;
        padding: 3px 9px;
        border-radius: 999px;
        background-color: rgba(74, 222, 128, 0.14);
        border: 1px solid rgba(74, 222, 128, 0.36);
        color: #86efac;
        font-size: 11px;
        font-weight: 600;
        letter-spacing: 0.02em;
    }

    .verified-dot {
        width: 6px;
        height: 6px;
        border-radius: 50%;
        background-color: #4ade80;
        box-shadow: 0 0 8px rgba(74, 222, 128, 0.85);
    }

    .fingerprint {
        font-family: var(--font-mono, monospace);
        font-size: 11px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.78;
    }

    .banner-title {
        font-size: 16px;
        font-weight: 600;
        color: var(--menu-text-color);
        letter-spacing: -0.01em;
    }

    .banner-meta {
        font-size: 12.5px;
        color: var(--menu-text-dimmed-color);
        opacity: 0.82;
        font-variant-numeric: tabular-nums;
    }

    .install-message {
        font-size: 12px;
        line-height: 1.4;
        color: #bbf7d0;
        background-color: rgba(74, 222, 128, 0.08);
        border: 1px solid rgba(74, 222, 128, 0.22);
        border-radius: 6px;
        padding: 8px 10px;
        user-select: text;

        &.error {
            color: #fecaca;
            background-color: rgba(248, 113, 113, 0.12);
            border-color: rgba(248, 113, 113, 0.32);
        }
    }

    .banner-actions {
        display: flex;
        gap: 8px;
        margin-top: 4px;
    }

    .action-btn {
        flex: 1;
        height: 36px;
        padding: 0 12px;
        border-radius: var(--glass-radius-sm, 8px);
        font-family: inherit;
        font-size: 13px;
        font-weight: 600;
        cursor: pointer;
        transition: background-color 0.16s ease, border-color 0.16s ease, transform 0.16s ease;

        &:focus-visible {
            outline: 2px solid var(--accent-color);
            outline-offset: 2px;
        }

        &:disabled {
            opacity: 0.65;
            cursor: default;
        }
    }

    .action-btn.primary {
        background-color: color-mix(in srgb, var(--accent-color) 76%, #ffffff 10%);
        border: 1px solid color-mix(in srgb, var(--accent-color) 65%, white);
        color: #ffffff;

        &:hover:not(:disabled) {
            background-color: color-mix(in srgb, var(--accent-color) 88%, #ffffff 12%);
            transform: translateY(-1px);
        }
    }

    .action-btn.secondary {
        background-color: rgba(255, 255, 255, 0.05);
        border: 1px solid var(--glass-border-color, rgba(196, 140, 255, 0.24));
        color: var(--menu-text-color);

        &:hover {
            background-color: rgba(255, 255, 255, 0.1);
            border-color: var(--glass-border-hover-color, rgba(196, 140, 255, 0.44));
        }
    }
</style>
