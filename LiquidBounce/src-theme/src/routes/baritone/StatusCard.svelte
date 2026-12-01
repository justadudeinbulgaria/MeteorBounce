<script lang="ts">
    import type {BaritoneStatus, CruiseView} from "../../integration/baritone";
    import {isActive} from "../../integration/baritone";
    import CruiseSection from "./CruiseSection.svelte";

    interface Props {
        status: BaritoneStatus;
        /** The cruise view; null until the first answer */
        cruise: CruiseView | null;
    }

    let {status, cruise}: Props = $props();

    let tone = $derived(
        status.lastFailure && !isActive(status) ? "failed"
            : status.pausedBy.length > 0 ? "paused"
                : isActive(status) ? "running" : "idle"
    );

    let progress = $derived(
        status.progressTotal ? Math.min(1, (status.progressDone ?? 0) / status.progressTotal) : null
    );

    function sourceLabel(source: BaritoneStatus["source"]) {
        return source === "BUNDLED" ? "Bundled" : source === "STANDALONE" ? "Your Baritone" : "Not installed";
    }
</script>

<section class="card status {tone}" data-parity="status">
    <div class="row">
        <span class="dot"></span>
        <h2>{status.headline}</h2>
        <span class="badge">{sourceLabel(status.source)}</span>
    </div>

    {#if status.detail}
        <p class="detail">{status.detail}</p>
    {/if}

    {#if progress !== null}
        <div class="bar"><div class="fill" style="width: {progress * 100}%"></div></div>
    {/if}

    <dl>
        <div><dt>Goal</dt><dd>{status.goalText ?? "—"}</dd></div>
        <div><dt>Distance</dt><dd>{status.distance != null ? `${Math.round(status.distance)} m` : "—"}</dd></div>
        <div><dt>ETA</dt><dd>{status.eta ?? "—"}</dd></div>
        <div><dt>Path</dt><dd>{status.pathLength != null ? `${status.pathLength} moves` : "—"}</dd></div>
        <div><dt>Started by</dt><dd>{status.owner ?? "—"}</dd></div>
        <div><dt>Paused by</dt><dd>{status.pausedBy.length ? status.pausedBy.join(", ") : "—"}</dd></div>
    </dl>

    {#if cruise}
        <CruiseSection {cruise}/>
    {/if}
</section>

<style lang="scss">

  .status {
    border-left: 3px solid var(--tone);
    --tone: rgba(255, 255, 255, 0.3);

    &.running { --tone: #10b981; }
    &.paused { --tone: #f59e0b; }
    &.failed { --tone: #ef4444; }
  }

  .row {
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .dot {
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: var(--tone);
    flex-shrink: 0;
  }

  h2 {
    flex: 1;
    margin: 0;
    font-size: 17px;
    font-weight: 600;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  .badge {
    font-size: 11px;
    padding: 2px 8px;
    border-radius: 10px;
    background: rgba(255, 255, 255, 0.08);
    color: rgba(255, 255, 255, 0.7);
  }

  .detail {
    margin: 8px 0 0 20px;
    color: var(--tone);
    font-size: 13px;
  }

  .bar {
    margin: 12px 0 0 20px;
    height: 5px;
    border-radius: 3px;
    background: rgba(255, 255, 255, 0.1);
    overflow: hidden;
  }

  .fill {
    height: 100%;
    background: var(--tone);
    transition: width 0.3s ease;
  }

  dl {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 10px 16px;
    margin: 16px 0 0 20px;

    div { min-width: 0; }
  }

  dt {
    font-size: 11px;
    color: rgba(255, 255, 255, 0.5);
    text-transform: uppercase;
    letter-spacing: 0.04em;
  }

  dd {
    margin: 2px 0 0;
    font-size: 13px;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
</style>
