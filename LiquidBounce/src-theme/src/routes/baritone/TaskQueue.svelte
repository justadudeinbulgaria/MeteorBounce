<script lang="ts">
    import type {BaritoneQueue, QueueAction} from "../../integration/baritone";

    interface Props {
        queue: BaritoneQueue;
        act: (action: QueueAction) => void;
    }

    let {queue, act}: Props = $props();

    let running = $derived(queue.current != null);
</script>

<section class="card queue" data-parity="queue">
    <div class="head">
        <h3>Task queue</h3>
        <span class="policy" title="Change with the Baritone module's QueueOnFailure setting">
            On failure: {queue.failurePolicy === "SKIP" ? "skip" : "stop"}
        </span>
    </div>

    {#if queue.tasks.length === 0}
        <p class="empty">Empty. Use "Add to queue" to line up tasks that run one after another.</p>
    {:else}
        <ol>
            {#each queue.tasks as task, i (i + task)}
                <li class:current={queue.current === i}>
                    <span class="index">{queue.current === i ? "▶" : i + 1}</span>
                    <span class="text">{task}</span>
                    <button title="Move up" disabled={i === 0} onclick={() => act({action: "move", from: i, to: i - 1})}>↑</button>
                    <button title="Move down" disabled={i === queue.tasks.length - 1}
                            onclick={() => act({action: "move", from: i, to: i + 1})}>↓</button>
                    <button title="Remove" data-parity="queue remove" onclick={() => act({action: "remove", index: i})}>✕</button>
                </li>
            {/each}
        </ol>
    {/if}

    <div class="buttons">
        {#if running}
            <button class="danger" onclick={() => act({action: "stop"})}>Stop queue</button>
        {:else}
            <button class="primary" data-parity="queue start" disabled={queue.tasks.length === 0} onclick={() => act({action: "start"})}>Start queue</button>
        {/if}
        <button data-parity="queue clear" disabled={queue.tasks.length === 0} onclick={() => act({action: "clear"})}>Clear</button>
    </div>
</section>

<style lang="scss">
  .head {
    display: flex;
    justify-content: space-between;
    align-items: baseline;
  }

  .policy {
    font-size: 11px;
    color: rgba(255, 255, 255, 0.5);
  }

  .empty {
    font-size: 12px;
    color: rgba(255, 255, 255, 0.55);
  }

  ol {
    list-style: none;
    margin: 0;
    padding: 0;
    max-height: 200px;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  li {
    display: flex;
    align-items: center;
    gap: 6px;
    padding: 4px 6px;
    border-radius: 6px;
    background: rgba(255, 255, 255, 0.04);

    &.current {
      background: rgba(16, 185, 129, 0.15);
      outline: 1px solid rgba(16, 185, 129, 0.5);
    }

    button { padding: 2px 8px; }
  }

  .index {
    width: 18px;
    text-align: center;
    color: rgba(255, 255, 255, 0.5);
    font-size: 12px;
  }

  .text {
    flex: 1;
    font-family: monospace;
    font-size: 12px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .buttons {
    display: flex;
    gap: 8px;
    margin-top: 12px;
  }
</style>
