<script lang="ts">
    import {fade} from "svelte/transition";
    import {onDestroy, onMount} from "svelte";
    import {
        applyAutoConfigProfile,
        getAutoConfigState,
        resolveConflict,
        undoAutoConfig,
        type AutoConfigState,
    } from "../../integration/autoconfig";
    import {autoConfigPanelOpen} from "./clickgui_store";
    import {trackUiTask} from "../../components/lester_activity_store";

    interface Props {
        onStateChanged?: () => Promise<void> | void;
    }

    let {onStateChanged = () => {}}: Props = $props();

    let configState = $state<AutoConfigState | null>(null);
    let loading = $state(true);
    let busy = $state(false);
    let notice = $state<{ text: string; tone: "ok" | "error" } | null>(null);
    let destroyed = false;

    async function refresh() {
        const next = await getAutoConfigState();
        if (!destroyed) {
            configState = next;
            loading = false;
        }
    }

    onMount(() => {
        destroyed = false;
        void refresh();
        return () => {
            destroyed = true;
        };
    });

    onDestroy(() => {
        destroyed = true;
    });

    function close() {
        $autoConfigPanelOpen = false;
    }

    function handleKeyDown(e: KeyboardEvent) {
        if (e.key === "Escape") {
            e.preventDefault();
            close();
        }
    }

    async function handleApply(profileId: string) {
        if (busy || destroyed) return;
        busy = true;
        notice = null;
        try {
            const res = await trackUiTask(
                "APPLYING SETUP",
                () => applyAutoConfigProfile(profileId),
                "SETUP APPLIED",
                "terminal",
            );
            if (!destroyed) {
                if (res?.state) {
                    configState = res.state;
                    notice = {text: res.message, tone: "ok"};
                    await onStateChanged();
                } else {
                    notice = {text: "Could not apply setup — client interop did not respond.", tone: "error"};
                }
            }
        } finally {
            if (!destroyed) busy = false;
        }
    }

    async function handleUndo() {
        if (busy || destroyed) return;
        busy = true;
        notice = null;
        try {
            const res = await trackUiTask(
                "RESTORING SETUP",
                () => undoAutoConfig(),
                "RESTORED",
                "terminal",
            );
            if (!destroyed) {
                if (res?.state) {
                    configState = res.state;
                    notice = {text: res.message, tone: res.restored ? "ok" : "error"};
                    await onStateChanged();
                } else {
                    notice = {text: "Could not undo setup.", tone: "error"};
                }
            }
        } finally {
            if (!destroyed) busy = false;
        }
    }

    async function handleResolve(options: { resource?: string; keepModule?: string; all?: boolean }) {
        if (busy || destroyed) return;
        busy = true;
        notice = null;
        try {
            const res = await trackUiTask(
                "FIXING CONFLICTS",
                () => resolveConflict(options),
                "CONFLICTS FIXED",
                "terminal",
            );
            if (!destroyed) {
                if (res?.state) {
                    configState = res.state;
                    notice = {text: res.message, tone: "ok"};
                    await onStateChanged();
                } else {
                    notice = {text: "Could not resolve conflict.", tone: "error"};
                }
            }
        } finally {
            if (!destroyed) busy = false;
        }
    }
</script>

<svelte:window onkeydown={handleKeyDown}/>

<div
        class="backdrop"
        role="presentation"
        transition:fade={{duration: 140}}
        onclick={(e) => { if (e.target === e.currentTarget) close(); }}
>
    <div class="panel" role="dialog" aria-modal="true" aria-label="Quick Setup & Automatic Configurator">
        <header class="head">
            <div>
                <h2>Quick Setup &amp; Auto-Configurator</h2>
                <p class="ctx">{configState?.contextSummary ?? "Checking current server & account..."}</p>
            </div>
            <div class="head-actions">
                {#if configState?.canUndo}
                    <button type="button" class="btn secondary" disabled={busy} onclick={handleUndo}>
                        Undo Last Setup
                    </button>
                {/if}
                <button type="button" class="close-btn" aria-label="Close Quick Setup" onclick={close}>✕</button>
            </div>
        </header>

        {#if notice}
            <div class="notice {notice.tone}" role="status">{notice.text}</div>
        {/if}

        {#if loading}
            <div class="loading">Inspecting server context &amp; active modules...</div>
        {:else if !configState}
            <div class="loading">Quick Setup is unavailable while disconnected from client interop.</div>
        {:else}
            <section class="rec-card">
                <div class="rec-top">
                    <span class="rec-pill">RECOMMENDED FOR YOU</span>
                    <span class="badge">{configState.recommendation.badge}</span>
                </div>
                <h3>{configState.recommendation.title}</h3>
                <p class="reason">{configState.recommendation.reason}</p>
                <p class="honesty">{configState.recommendation.honestyNote}</p>
                {#if configState.recommendation.advisories.length > 0}
                    <ul class="advisories">
                        {#each configState.recommendation.advisories as adv (adv)}
                            <li>{adv}</li>
                        {/each}
                    </ul>
                {/if}
                <div class="rec-actions">
                    <button
                            type="button"
                            class="btn primary"
                            disabled={busy}
                            onclick={() => handleApply(configState!.recommendation.profileId)}
                    >
                        Apply Recommended Setup
                    </button>
                    {#if configState.conflicts.length > 0 || configState.keybindConflicts.some((k) => k.togglesTwice)}
                        <button
                                type="button"
                                class="btn warn"
                                disabled={busy}
                                onclick={() => handleResolve({all: true})}
                        >
                            Fix All Conflicts
                        </button>
                    {/if}
                </div>
            </section>

            {#if configState.conflicts.length > 0 || configState.keybindConflicts.length > 0}
                <section class="conflicts-box">
                    <div class="section-head">
                        <h4>Active Module &amp; Keybind Conflicts</h4>
                        <button
                                type="button"
                                class="btn small warn"
                                disabled={busy}
                                onclick={() => handleResolve({all: true})}
                        >
                            Fix All
                        </button>
                    </div>
                    {#each configState.conflicts as conflict (conflict.resource)}
                        <div class="conflict-row">
                            <div class="conflict-info">
                                <strong>{conflict.resourceLabel}</strong>
                                <span>{conflict.modules.join(" vs ")} — {conflict.effect}</span>
                            </div>
                            <button
                                    type="button"
                                    class="btn small secondary"
                                    disabled={busy}
                                    onclick={() => handleResolve({
                                        resource: conflict.resource,
                                        keepModule: conflict.suggestedKeep,
                                    })}
                            >
                                Keep {conflict.suggestedKeep}
                            </button>
                        </div>
                    {/each}
                </section>
            {/if}

            <section class="profiles-section">
                <h4>All Everyday Setups (100% Reversible)</h4>
                <div class="profile-grid">
                    {#each configState.profiles as profile (profile.id)}
                        <div
                                class="profile-card"
                                class:active={configState.activeProfileId === profile.id}
                        >
                            <div class="profile-top">
                                <span class="profile-title">{profile.title}</span>
                                <span class="badge">{profile.badge}</span>
                            </div>
                            <p class="profile-summary">{profile.summary}</p>
                            <p class="profile-best">Best for: {profile.bestFor}</p>
                            <button
                                    type="button"
                                    class="btn small secondary"
                                    disabled={busy}
                                    onclick={() => handleApply(profile.id)}
                            >
                                {configState.activeProfileId === profile.id ? "Re-Apply" : "Apply Setup"}
                            </button>
                        </div>
                    {/each}
                </div>
            </section>
        {/if}
    </div>
</div>

<style lang="scss">
  .backdrop {
    position: fixed;
    inset: 0;
    z-index: 1000001;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 24px;
    background: rgba(8, 5, 18, 0.72);
  }

  .panel {
    width: min(760px, 94vw);
    max-height: 86vh;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 14px;
    padding: 18px 20px;
    border-radius: 14px;
    background: rgba(16, 11, 28, 0.96);
    border: 1px solid color-mix(in srgb, var(--accent-color) 42%, transparent);
    box-shadow: 0 22px 60px rgba(0, 0, 0, 0.65);
    color: var(--clickgui-text-color);
  }

  .head {
    display: flex;
    justify-content: space-between;
    align-items: flex-start;
    gap: 12px;

    h2 {
      margin: 0;
      font-size: 16px;
      font-weight: 700;
    }

    .ctx {
      margin: 4px 0 0;
      font-size: 11.5px;
      color: var(--clickgui-text-dimmed-color);
    }
  }

  .head-actions {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .close-btn {
    width: 28px;
    height: 28px;
    border-radius: 8px;
    border: 1px solid rgba(255, 255, 255, 0.14);
    background: rgba(255, 255, 255, 0.05);
    color: var(--clickgui-text-color);
    cursor: pointer;
  }

  .notice {
    padding: 9px 12px;
    border-radius: 8px;
    font-size: 12px;

    &.ok {
      background: rgba(34, 197, 94, 0.14);
      border: 1px solid rgba(34, 197, 94, 0.4);
      color: #bbf7d0;
    }

    &.error {
      background: rgba(239, 68, 68, 0.14);
      border: 1px solid rgba(239, 68, 68, 0.45);
      color: #fecaca;
    }
  }

  .loading {
    padding: 20px;
    text-align: center;
    font-size: 12.5px;
    color: var(--clickgui-text-dimmed-color);
  }

  .rec-card {
    padding: 14px 16px;
    border-radius: 10px;
    background: linear-gradient(135deg, rgba(134, 65, 217, 0.2), rgba(20, 14, 38, 0.9));
    border: 1px solid color-mix(in srgb, var(--accent-color) 55%, transparent);
    display: flex;
    flex-direction: column;
    gap: 6px;

    h3 {
      margin: 2px 0 0;
      font-size: 15px;
      font-weight: 700;
    }

    .reason {
      margin: 0;
      font-size: 12.5px;
      line-height: 1.45;
    }

    .honesty {
      margin: 0;
      font-size: 11px;
      color: var(--clickgui-text-dimmed-color);
    }
  }

  .rec-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .rec-pill {
    font-size: 10px;
    font-weight: 700;
    letter-spacing: 0.08em;
    color: #d8b4fe;
  }

  .badge {
    font-size: 10px;
    font-weight: 600;
    padding: 2px 8px;
    border-radius: 999px;
    background: rgba(134, 65, 217, 0.25);
    border: 1px solid rgba(134, 65, 217, 0.5);
    color: #ede9fe;
  }

  .advisories {
    margin: 4px 0 0;
    padding-left: 16px;
    font-size: 11.5px;
    color: #fde68a;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  .rec-actions {
    margin-top: 6px;
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .conflicts-box {
    padding: 12px 14px;
    border-radius: 10px;
    background: rgba(245, 158, 11, 0.08);
    border: 1px solid rgba(245, 158, 11, 0.35);
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .section-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;

    h4 {
      margin: 0;
      font-size: 12.5px;
      font-weight: 700;
    }
  }

  .conflict-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 8px 10px;
    border-radius: 8px;
    background: rgba(16, 11, 28, 0.72);
  }

  .conflict-info {
    display: flex;
    flex-direction: column;
    gap: 2px;
    font-size: 11.5px;

    span {
      color: var(--clickgui-text-dimmed-color);
    }
  }

  .profiles-section {
    display: flex;
    flex-direction: column;
    gap: 8px;

    h4 {
      margin: 0;
      font-size: 12.5px;
      font-weight: 700;
      color: var(--clickgui-text-dimmed-color);
    }
  }

  .profile-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(215px, 1fr));
    gap: 10px;
  }

  .profile-card {
    padding: 12px;
    border-radius: 10px;
    background: rgba(24, 18, 42, 0.85);
    border: 1px solid rgba(255, 255, 255, 0.08);
    display: flex;
    flex-direction: column;
    gap: 6px;

    &.active {
      border-color: color-mix(in srgb, var(--accent-color) 70%, transparent);
    }
  }

  .profile-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
  }

  .profile-title {
    font-size: 12.5px;
    font-weight: 700;
  }

  .profile-summary {
    margin: 0;
    font-size: 11.5px;
    line-height: 1.4;
    color: var(--clickgui-text-dimmed-color);
    flex: 1;
  }

  .profile-best {
    margin: 0;
    font-size: 10.5px;
    color: #c4b5fd;
  }

  .btn {
    border: 1px solid rgba(255, 255, 255, 0.14);
    border-radius: 8px;
    padding: 7px 12px;
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 600;
    color: var(--clickgui-text-color);
    cursor: pointer;
    transition: opacity 0.15s ease, background-color 0.15s ease;

    &:disabled {
      opacity: 0.55;
      cursor: not-allowed;
    }

    &.primary {
      background: var(--accent-color);
      border-color: var(--accent-color);
      color: #ffffff;
    }

    &.secondary {
      background: rgba(255, 255, 255, 0.07);
    }

    &.warn {
      background: rgba(245, 158, 11, 0.22);
      border-color: rgba(245, 158, 11, 0.55);
      color: #fef3c7;
    }

    &.small {
      padding: 5px 10px;
      font-size: 11px;
      align-self: flex-start;
    }
  }
</style>
