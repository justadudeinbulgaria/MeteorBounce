<script lang="ts">
    import type {CruiseView} from "../../integration/baritone";

    interface Props {
        cruise: CruiseView;
    }

    let {cruise}: Props = $props();

    const UNKNOWN = "—";

    // As the HUD card: a cruise that is off shows only while something drives (the view then has a
    // status), and then as its status row alone, since no trip runs and nothing can be disengaged.
    let live = $derived(cruise.phase !== "OFF");
    let shown = $derived(cruise.enabled && (live || !!cruise.status));
    let trip = $derived(cruise.trip ?? null);
    let tone = $derived(
        cruise.phase === "ENGAGED" || cruise.phase === "HOLDING" ? "running"
            : cruise.phase === "STOPPED" ? "idle" : "paused"
    );

    /** Minutes and seconds, "m:ss", as the Cruise HUD card writes them */
    function clock(seconds: number): string {
        const s = Math.max(0, Math.floor(seconds));
        return `${Math.floor(s / 60)}:${(s % 60).toString().padStart(2, "0")}`;
    }
</script>

{#if shown}
    <div class="cruise {tone}" data-cruise="section">
        <div class="head">
            <h3>Cruise</h3>
            <span class="state">{cruise.status ?? UNKNOWN}</span>
        </div>
        {#if live}
            <dl>
                <div><dt>Time left</dt><dd>{trip?.timeLeftSeconds != null ? clock(trip.timeLeftSeconds) : UNKNOWN}</dd></div>
                <div><dt>Cruised</dt><dd>{trip ? clock(trip.cruisedMs / 1000) : UNKNOWN}</dd></div>
                <div><dt>Travelled</dt><dd>{trip ? `${Math.round(trip.travelled)} m` : UNKNOWN}</dd></div>
                <div>
                    <dt>Speed</dt>
                    <dd>{trip ? `${trip.speed.toFixed(1)} m/s · avg ${trip.averageSpeed.toFixed(1)} m/s` : UNKNOWN}</dd>
                </div>
                <div class="wide"><dt>Statistics</dt><dd title={cruise.stats}>{cruise.stats}</dd></div>
                {#if cruise.nearestThreat}
                    <div class="wide threat"><dt>Nearest threat</dt><dd>{cruise.nearestThreat}</dd></div>
                {/if}
            </dl>
            {#if cruise.hint}
                <p class="hint">{cruise.hint}</p>
            {/if}
        {/if}
    </div>
{/if}

<style lang="scss">
  .cruise {
    margin: 16px 0 0 20px;
    padding-top: 14px;
    border-top: 1px solid rgba(255, 255, 255, 0.08);
    --cruise-tone: rgba(255, 255, 255, 0.6);

    &.running { --cruise-tone: #10b981; }
    &.paused { --cruise-tone: #f59e0b; }
  }

  .head {
    display: flex;
    align-items: baseline;
    gap: 10px;

    h3 { margin: 0; }
  }

  .state {
    color: var(--cruise-tone);
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }

  /* The same grid as the status card's own list */
  dl {
    display: grid;
    grid-template-columns: repeat(3, 1fr);
    gap: 10px 16px;
    margin: 12px 0 0;

    div { min-width: 0; }
    .wide { grid-column: 1 / -1; }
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

  .threat dd { color: #f59e0b; }

  .hint {
    margin: 10px 0 0;
    font-size: 12px;
    color: rgba(255, 255, 255, 0.55);
  }
</style>
