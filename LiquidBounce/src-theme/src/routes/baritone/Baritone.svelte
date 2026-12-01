<script lang="ts">
    import {onMount} from "svelte";
    import {
        baritoneCommand,
        baritoneQueue,
        getBaritoneStatus,
        getCruise,
        type BaritoneStatus,
        type CruiseView,
        type QueueAction
    } from "../../integration/baritone";
    import {deleteScreen, getGameWindow, setTyping} from "../../integration/rest";
    import {listen} from "../../integration/ws";
    import type {ScaleFactorChangeEvent} from "../../integration/events";
    import StatusCard from "./StatusCard.svelte";
    import QuickActions from "./QuickActions.svelte";
    import TaskQueue from "./TaskQueue.svelte";
    import BaritoneSettings from "./BaritoneSettings.svelte";
    import RulesArea from "./rules/RulesArea.svelte";
    import {isTextEntry} from "../../util/utils";

    let status = $state<BaritoneStatus | null>(null);
    let cruise = $state<CruiseView | null>(null);
    let message = $state<{ text: string, error: boolean } | null>(null);
    let scaleFactor = $state(2);
    let messageTimer: ReturnType<typeof setTimeout> | undefined;

    function show(text: string, error = false) {
        message = {text, error};
        clearTimeout(messageTimer);
        messageTimer = setTimeout(() => message = null, 4000);
    }

    async function run(command: string) {
        const result = await baritoneCommand(command);
        if (!result) {
            show("The client did not answer", true);
            return;
        }
        status = result.status;
        if (result.success) {
            show(`Started: ${command}`);
        } else {
            show(result.error ?? "Baritone could not start that", true);
        }
    }

    async function queueCommand(command: string) {
        await act({action: "add", command});
        show(`Queued: ${command}`);
    }

    async function act(action: QueueAction) {
        const queue = await baritoneQueue(action);
        if (queue && status) status = {...status, queue};
    }

    // Typing in any field of this screen never reaches the game (keybinds); same tracker as the ClickGUI
    onMount(() => {
        const onFocusIn = (e: FocusEvent) => setTyping(isTextEntry(e.target as Element));
        const onFocusOut = (e: FocusEvent) => {
            if (!isTextEntry(e.relatedTarget as Element | null)) setTyping(false);
        };
        document.addEventListener("focusin", onFocusIn);
        document.addEventListener("focusout", onFocusOut);
        return () => {
            document.removeEventListener("focusin", onFocusIn);
            document.removeEventListener("focusout", onFocusOut);
            setTyping(false);
        };
    });

    onMount(() => {
        getGameWindow().then(w => scaleFactor = w.scaleFactor);
        const refresh = async () => {
            status = await getBaritoneStatus() ?? status;
            cruise = await getCruise() ?? cruise;
        };
        refresh();
        // Socket events keep the screen live; polling covers a dropped socket
        const poll = setInterval(refresh, 1000);
        return () => clearInterval(poll);
    });

    listen("baritoneStatus", (e) => {
        status = e.status;
    });

    listen("scaleFactorChange", (e: ScaleFactorChangeEvent) => {
        scaleFactor = e.scaleFactor;
    });
</script>

<div class="baritone-screen" data-parity="gui">
    <div class="content" style="zoom: {scaleFactor / 2}">
        <header>
            <h1>Baritone</h1>
            <span class="sub">Pathfinding by leijurv, Brady and contributors</span>
            <div class="spacer"></div>
            {#if status?.available && status.process !== "IDLE"}
                {#if status.pausedBy.includes("user")}
                    <button data-parity="resume" onclick={() => run("resume")}>Resume</button>
                {:else}
                    <button data-parity="pause" onclick={() => run("pause")}>Pause</button>
                {/if}
                <button class="danger" data-parity="stop" onclick={() => run("stop")}>Stop</button>
            {/if}
            <button class="close" title="Close (Esc)" onclick={() => deleteScreen()}>✕</button>
        </header>

        {#if !status}
            <section class="card"><p>Connecting…</p></section>
        {:else if !status.available}
            <section class="card unavailable">
                <h2>{status.headline}</h2>
                <p>Baritone ships inside MeteorBounce. If it did not load, the game log says why; installing
                    Baritone separately also works.</p>
            </section>
        {:else}
            <div class="grid">
                <div class="column">
                    <StatusCard {status} {cruise}/>
                    <QuickActions {run} queue={queueCommand} {cruise} onCruise={(view) => cruise = view ?? cruise}/>
                </div>
                <div class="column">
                    <TaskQueue queue={status.queue} {act}/>
                    <BaritoneSettings/>
                </div>
            </div>
            <RulesArea {show}/>
        {/if}

        {#if message}
            <div class="toast" class:error={message.error}>{message.text}</div>
        {/if}
    </div>
</div>

<style lang="scss">
  .baritone-screen {
    position: fixed;
    inset: 0;
    background: rgba(0, 0, 0, 0.55);
    display: flex;
    justify-content: center;
    align-items: flex-start;
    overflow-y: auto;
    color: #fff;
    font-size: 13px;
  }

  .content {
    width: 960px;
    max-width: 100%;
    padding: 28px 20px;
    box-sizing: border-box;
  }

  header {
    display: flex;
    align-items: baseline;
    gap: 10px;
    margin-bottom: 16px;

    h1 { margin: 0; font-size: 26px; }
    .sub { color: rgba(255, 255, 255, 0.5); font-size: 12px; }
    .spacer { flex: 1; }
  }

  .grid {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 14px;
  }

  .column {
    display: flex;
    flex-direction: column;
    gap: 14px;
    min-width: 0;
  }

  .unavailable p { color: rgba(255, 255, 255, 0.7); }

  .toast {
    position: fixed;
    left: 50%;
    bottom: 28px;
    transform: translateX(-50%);
    padding: 9px 16px;
    border-radius: 8px;
    background: rgba(16, 185, 129, 0.9);

    &.error { background: rgba(239, 68, 68, 0.92); }
  }

  /* Shared look of the cards and controls inside this screen; :where keeps it a default components can override */
  :where(.baritone-screen) :global(.card) {
    background: rgba(20, 22, 30, 0.92);
    border: 1px solid rgba(255, 255, 255, 0.08);
    border-radius: 10px;
    padding: 16px 18px;
    box-shadow: 0 10px 30px rgba(0, 0, 0, 0.35);
  }

  :where(.baritone-screen) :global(h3) {
    margin: 0 0 12px;
    font-size: 12px;
    font-weight: 600;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: rgba(255, 255, 255, 0.6);
  }

  :where(.baritone-screen) :global(button) {
    font-family: inherit;
    font-size: 13px;
    color: #fff;
    background: rgba(255, 255, 255, 0.08);
    border: 1px solid rgba(255, 255, 255, 0.1);
    border-radius: 6px;
    padding: 7px 12px;
    cursor: pointer;
  }

  :where(.baritone-screen) :global(button:hover:not(:disabled)) { background: rgba(255, 255, 255, 0.14); }
  :where(.baritone-screen) :global(button:disabled) { opacity: 0.4; cursor: default; }
  :where(.baritone-screen) :global(button.primary) { background: var(--accent-color, #8641d9); border-color: transparent; }
  :where(.baritone-screen) :global(button.danger) { background: rgba(239, 68, 68, 0.25); border-color: rgba(239, 68, 68, 0.4); }

  :where(.baritone-screen) :global(input) {
    font-family: inherit;
    font-size: 13px;
    color: #fff;
    background: rgba(0, 0, 0, 0.35);
    border: 1px solid rgba(255, 255, 255, 0.12);
    border-radius: 6px;
    padding: 7px 9px;
    min-width: 0;
  }

  :where(.baritone-screen) :global(input:focus) { outline: none; border-color: var(--accent-color, #8641d9); }
</style>
