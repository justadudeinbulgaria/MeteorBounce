<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import MeteorBounceLoader from "../../components/MeteorBounceLoader.svelte";
    import type {LoadingSnapshot, LoadingStateEvent} from "../../integration/events";
    import {confirmVirtualScreen, getLoadingState, postLoadingAction} from "../../integration/rest";
    import {listen} from "../../integration/ws";
    import {snapshotToLoaderProps} from "./loading_state";

    let state: LoadingSnapshot = {
        active: true,
        kind: "none",
        title: "MeteorBounce",
        status: "Loading...",
        substatus: null,
        progress: null,
        action: null,
        actionLabel: null,
    };

    let actionPending = false;
    let lastActionKey = "";
    let confirmed = false;
    let destroyed = false;

    onDestroy(() => {
        destroyed = true;
    });

    listen("loadingState", (event: LoadingStateEvent) => {
        if (event?.state) {
            state = event.state;
            actionPending = false;
        }
    });

    onMount(async () => {
        try {
            const initial = await getLoadingState();
            if (initial) {
                state = initial;
            }
        } catch (error) {
            console.warn("[Loading] Failed to fetch initial loading snapshot", error);
        }
    });

    function handleReady() {
        if (destroyed || confirmed) {
            return;
        }
        confirmed = true;
        if (state.kind === "none") {
            getLoadingState()
                .then((latest) => {
                    if (!destroyed && latest) {
                        state = latest;
                    }
                })
                .catch(() => {
                    // Best-effort refresh; websocket updates remain active
                });
        }
        confirmVirtualScreen("loading").catch((error) => {
            console.warn("[Loading] Failed to confirm loading overlay", error);
        });
    }

    async function handleAction(event: MouseEvent) {
        event.stopPropagation();
        const action = state.action;
        if (!action || actionPending) {
            return;
        }
        actionPending = true;
        try {
            const ok = await postLoadingAction(action);
            if (!ok) {
                actionPending = false;
            }
        } catch (error) {
            console.warn("[Loading] Failed to trigger loading action", error);
            actionPending = false;
        }
    }

    function swallowPointer(event: PointerEvent) {
        event.stopPropagation();
    }

    $: {
        const key = `${state.kind}:${state.action ?? ""}`;
        if (key !== lastActionKey) {
            lastActionKey = key;
            actionPending = false;
        }
    }

    $: view = snapshotToLoaderProps(state);
</script>

<MeteorBounceLoader
    mode="auto"
    showHud={true}
    fadeInOnStart={false}
    indeterminate={view.isIndeterminate}
    progress={view.progressPercent}
    status={view.primaryStatus}
    substatus={view.secondaryStatus}
    hudBottomOffset={view.hudBottomOffset}
    interactive={true}
    on:ready={handleReady}
>
    {#if view.hasAction}
        <div class="loading-actions">
            <button
                type="button"
                class="loading-action-btn"
                class:is-cancel={state.action === "cancel"}
                disabled={actionPending}
                on:pointerdown|stopPropagation={swallowPointer}
                on:click|stopPropagation={handleAction}
            >
                <span class="action-spark" aria-hidden="true"></span>
                <span>{state.actionLabel}</span>
            </button>
        </div>
    {/if}
</MeteorBounceLoader>

<style lang="scss">
    .loading-actions {
        position: fixed;
        left: 50%;
        bottom: clamp(16px, 2.6vh, 28px);
        transform: translateX(-50%);
        z-index: 10;
        pointer-events: none;
        display: flex;
        align-items: center;
        justify-content: center;
    }

    .loading-action-btn {
        pointer-events: auto;
        display: inline-flex;
        align-items: center;
        gap: 9px;
        min-width: 148px;
        justify-content: center;
        padding: 10px 24px;
        border-radius: 10px;
        border: 1px solid rgba(164, 152, 255, 0.38);
        background: rgba(12, 8, 30, 0.84);
        backdrop-filter: blur(8px);
        color: #f4eeff;
        font-family: "Inter", system-ui, -apple-system, sans-serif;
        font-size: 13px;
        font-weight: 600;
        letter-spacing: 0.08em;
        text-transform: uppercase;
        cursor: pointer;
        box-shadow:
            0 8px 28px rgba(4, 3, 14, 0.65),
            0 0 18px rgba(134, 65, 217, 0.28),
            inset 0 1px 0 rgba(226, 218, 255, 0.16);
        transition:
            transform 140ms ease,
            border-color 140ms ease,
            background-color 140ms ease,
            box-shadow 140ms ease,
            opacity 140ms ease;

        &:hover:not(:disabled) {
            transform: translateY(-1px);
            border-color: rgba(208, 166, 255, 0.72);
            background: rgba(34, 16, 68, 0.92);
            box-shadow:
                0 10px 32px rgba(4, 3, 14, 0.72),
                0 0 24px rgba(134, 65, 217, 0.48),
                0 0 12px rgba(255, 77, 66, 0.24);
        }

        &:active:not(:disabled) {
            transform: translateY(0);
        }

        &:disabled {
            opacity: 0.55;
            cursor: default;
        }

        &.is-cancel {
            border-color: rgba(255, 92, 82, 0.44);

            &:hover:not(:disabled) {
                border-color: rgba(255, 118, 108, 0.8);
                background: rgba(46, 12, 28, 0.9);
                box-shadow:
                    0 10px 32px rgba(4, 3, 14, 0.72),
                    0 0 22px rgba(255, 77, 66, 0.38);
            }
        }
    }

    .action-spark {
        width: 6px;
        height: 6px;
        border-radius: 50%;
        background: radial-gradient(circle, #fff2ec 0%, #ff4d42 62%, #d91c24 100%);
        box-shadow: 0 0 10px rgba(255, 77, 66, 0.85);
    }
</style>
