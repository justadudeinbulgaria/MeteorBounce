<script lang="ts">
    import {onMount} from "svelte";
    import {fade, scale} from "svelte/transition";
    import type {Session} from "../../integration/types";
    import {portal} from "../../integration/util";
    import {formatShortUuid} from "./official_account_warning";

    let {
        session,
        onAcknowledge,
    }: {
        session: Session;
        onAcknowledge: () => void;
    } = $props();

    let confirmButton = $state<HTMLButtonElement | null>(null);
    const shortUuid = $derived(formatShortUuid(session.uuid));
    const serviceLabel = $derived(session.service || "Official");

    onMount(() => {
        confirmButton?.focus();
    });
</script>

<div
    class="warning-backdrop"
    transition:fade={{duration: 160}}
    role="presentation"
    use:portal
>
    <div
        class="warning-card"
        role="dialog"
        aria-modal="true"
        aria-labelledby="official-account-warning-title"
        aria-describedby="official-account-warning-desc"
        tabindex="-1"
        transition:scale={{duration: 180, start: 0.96}}
    >
        <div class="accent-bar" aria-hidden="true"></div>

        <div class="header">
            <div class="badge-row">
                <span class="notice-badge">OFFICIAL ACCOUNT SAFETY NOTICE</span>
                <span class="service-pill">{serviceLabel}</span>
            </div>

            <h2 id="official-account-warning-title" class="title">
                Authenticated Profile Detected
            </h2>

            <div class="account-strip">
                <span class="account-name">{session.username}</span>
                <span class="account-divider" aria-hidden="true">•</span>
                <code class="account-uuid" title={session.uuid}>UUID {shortUuid}</code>
            </div>
        </div>

        <div id="official-account-warning-desc" class="body">
            <div class="callout callout-risk">
                <div class="callout-heading">Unsafe Modules Risk Permanent Bans</div>
                <p>
                    You are signed into a paid official Minecraft account. Enabling detectable
                    <strong>combat, movement, or packet exploit</strong> modules (such as
                    KillAura, Fly, Speed, Scaffold, or Disabler) on multiplayer servers can trigger
                    permanent anti-cheat or network bans on this account.
                </p>
            </div>

            <div class="callout callout-protection">
                <div class="callout-heading">Automatic OpSec Protections Active</div>
                <ul>
                    <li>
                        <strong>Official Vanilla Blend:</strong> Preserves stock Mojang chat
                        signing and vanilla resource-pack headers/cache so your client blends in
                        naturally on official servers, while keeping telemetry blocking, known-packs
                        stripping, Fabric channel filtering, translation sandboxing, SSRF guards,
                        and cookie isolation enabled.
                    </li>
                    <li>
                        <strong>Hardened Anti-Cheat Auto-Lock:</strong> Automatically locks risky
                        combat and movement modules when joining hardened anti-cheat networks.
                    </li>
                </ul>
            </div>

            <p class="footnote">
                You can override the OpSec profile anytime under
                <code>OpSec → AccountProfileMode</code>. This notice is shown once per official
                account UUID.
            </p>
        </div>

        <div class="footer">
            <button
                bind:this={confirmButton}
                type="button"
                class="confirm-button"
                onclick={onAcknowledge}
            >
                I Understand — Continue
            </button>
        </div>
    </div>
</div>

<style lang="scss">
  .warning-backdrop {
    position: fixed;
    inset: 0;
    z-index: 2147483647;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 24px;
    background: rgba(7, 4, 14, 0.74);
    backdrop-filter: blur(8px);
  }

  .warning-card {
    position: relative;
    width: min(560px, 100%);
    overflow: hidden;
    border-radius: var(--glass-radius-lg);
    background: linear-gradient(
      165deg,
      color-mix(in srgb, var(--surface-color) 88%, #2a144b),
      color-mix(in srgb, var(--surface-color) 96%, #140824)
    );
    border: 1px solid color-mix(in srgb, var(--warning-color) 42%, var(--glass-border-color));
    box-shadow:
      0 22px 60px rgba(4, 2, 12, 0.78),
      0 0 28px color-mix(in srgb, var(--accent-color) 24%, transparent);
    color: var(--clickgui-text-color);
  }

  .accent-bar {
    height: 3px;
    width: 100%;
    background: linear-gradient(
      90deg,
      var(--warning-color),
      color-mix(in srgb, var(--warning-color) 45%, var(--accent-color)),
      var(--accent-color)
    );
  }

  .header {
    padding: 20px 24px 14px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  }

  .badge-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    margin-bottom: 10px;
  }

  .notice-badge {
    display: inline-flex;
    align-items: center;
    padding: 3px 9px;
    border-radius: 999px;
    font-size: 10px;
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--warning-color);
    background: color-mix(in srgb, var(--warning-color) 14%, transparent);
    border: 1px solid color-mix(in srgb, var(--warning-color) 40%, transparent);
  }

  .service-pill {
    display: inline-flex;
    align-items: center;
    padding: 3px 9px;
    border-radius: 999px;
    font-size: 11px;
    font-weight: 600;
    color: color-mix(in srgb, var(--accent-color) 35%, white);
    background: color-mix(in srgb, var(--accent-color) 20%, transparent);
    border: 1px solid color-mix(in srgb, var(--accent-color) 45%, transparent);
  }

  .title {
    margin: 0 0 8px;
    font-size: 20px;
    font-weight: 700;
    letter-spacing: -0.01em;
    color: var(--clickgui-text-color);
  }

  .account-strip {
    display: inline-flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
    padding: 6px 10px;
    border-radius: var(--glass-radius-sm);
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.08);
    font-size: 12px;
  }

  .account-name {
    font-weight: 600;
    color: var(--clickgui-text-color);
  }

  .account-divider {
    color: var(--clickgui-text-dimmed-color);
    opacity: 0.6;
  }

  .account-uuid {
    font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
    font-size: 11px;
    color: var(--clickgui-text-dimmed-color);
  }

  .body {
    padding: 16px 24px 12px;
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .callout {
    padding: 12px 14px;
    border-radius: var(--glass-radius-md);
    font-size: 12.5px;
    line-height: 1.5;

    p {
      margin: 0;
      color: var(--clickgui-text-dimmed-color);
    }

    ul {
      margin: 0;
      padding-left: 18px;
      display: flex;
      flex-direction: column;
      gap: 6px;
      color: var(--clickgui-text-dimmed-color);
    }

    strong {
      color: var(--clickgui-text-color);
    }
  }

  .callout-heading {
    font-size: 12px;
    font-weight: 700;
    letter-spacing: 0.02em;
    margin-bottom: 6px;
  }

  .callout-risk {
    background: color-mix(in srgb, var(--warning-color) 10%, rgba(252, 65, 48, 0.08));
    border: 1px solid color-mix(in srgb, var(--warning-color) 36%, transparent);

    .callout-heading {
      color: var(--warning-color);
    }
  }

  .callout-protection {
    background: color-mix(in srgb, var(--accent-color) 11%, rgba(77, 172, 104, 0.06));
    border: 1px solid color-mix(in srgb, var(--accent-color) 36%, transparent);

    .callout-heading {
      color: color-mix(in srgb, var(--success-color) 72%, white);
    }
  }

  .footnote {
    margin: 2px 0 0;
    font-size: 11.5px;
    line-height: 1.45;
    color: var(--clickgui-text-dimmed-color);
    opacity: 0.88;

    code {
      padding: 1px 5px;
      border-radius: 4px;
      background: rgba(255, 255, 255, 0.07);
      color: var(--clickgui-text-color);
      font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
      font-size: 11px;
    }
  }

  .footer {
    padding: 12px 24px 20px;
    display: flex;
    justify-content: flex-end;
  }

  .confirm-button {
    appearance: none;
    border: 1px solid color-mix(in srgb, var(--accent-color) 65%, white);
    border-radius: var(--glass-radius-sm);
    padding: 10px 18px;
    font-size: 13px;
    font-weight: 600;
    color: #ffffff;
    cursor: pointer;
    background: linear-gradient(
      180deg,
      color-mix(in srgb, var(--accent-color) 88%, #b983ff),
      var(--accent-color)
    );
    box-shadow: 0 6px 20px color-mix(in srgb, var(--accent-color) 35%, transparent);
    transition: transform 0.12s ease, filter 0.15s ease, box-shadow 0.15s ease;

    &:hover {
      filter: brightness(1.08);
      box-shadow: 0 8px 24px color-mix(in srgb, var(--accent-color) 48%, transparent);
    }

    &:active {
      transform: translateY(1px);
    }

    &:focus-visible {
      outline: 2px solid var(--warning-color);
      outline-offset: 2px;
    }
  }
</style>
