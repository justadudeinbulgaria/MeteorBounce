<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import {getSmartStatus, type SmartStatus} from "../../integration/rest";
    import {resolveConflict} from "../../integration/autoconfig";
    import {listen} from "../../integration/ws";

    interface Issue {
        title: string;
        detail: string;
        resource?: string;
        fixable?: boolean;
    }

    let status = $state<SmartStatus | null>(null);
    let expanded = $state(false);
    let fixing = $state(false);

    let issues = $derived.by<Issue[]>(() => {
        if (!status) return [];
        const list: Issue[] = [];
        for (const conflict of status.conflicts) {
            list.push({
                title: `${conflict.resource.charAt(0)}${conflict.resource.slice(1).toLowerCase()} conflict`,
                detail: `${conflict.modules.join(", ")}: ${conflict.effect}`,
                resource: conflict.resource,
                fixable: true,
            });
        }
        for (const conflict of status.keybindConflicts) {
            list.push({
                title: `Key ${conflict.key}`,
                detail: conflict.togglesTwice
                    ? `${conflict.bindings.join(", ")}: bound in both LiquidBounce and Meteor, so a press toggles it twice`
                    : `${conflict.bindings.join(", ")}: one press toggles all of them`,
                fixable: conflict.togglesTwice,
            });
        }
        for (const [module, reason] of Object.entries(status.quarantined)) {
            list.push({title: `${module} was disabled`, detail: `It kept crashing (${reason})`});
        }
        return list;
    });

    let hasFixable = $derived(issues.some((i) => i.fixable));

    async function handleFixAll() {
        if (fixing) return;
        fixing = true;
        try {
            await resolveConflict({all: true});
            await refresh();
        } finally {
            fixing = false;
        }
    }

    async function refresh() {
        status = await getSmartStatus();
        if (issues.length === 0) expanded = false;
    }

    let interval: number | undefined;
    let toggleTimer: ReturnType<typeof setTimeout> | undefined;

    // The full bridge status is not cheap: poll slowly, and refresh once after a burst of toggles
    // (a preset can toggle dozens of modules at once)
    onMount(() => {
        refresh();
        interval = setInterval(refresh, 15000);
    });

    onDestroy(() => {
        clearInterval(interval);
        clearTimeout(toggleTimer);
    });

    listen("moduleToggle", () => {
        clearTimeout(toggleTimer);
        toggleTimer = setTimeout(refresh, 1000);
    });
</script>

{#if issues.length > 0}
    <div class="conflicts" class:expanded>
        {#if expanded}
            <ul class="list">
                {#if hasFixable}
                    <li class="fix-row">
                        <span class="title">Auto-fix fighting modules &amp; double keybinds</span>
                        <button type="button" class="fix-btn" disabled={fixing} onclick={handleFixAll}>
                            {fixing ? "Fixing..." : "Fix All"}
                        </button>
                    </li>
                {/if}
                {#each issues as issue (issue.title + issue.detail)}
                    <li>
                        <span class="title">{issue.title}</span>
                        <span class="detail">{issue.detail}</span>
                    </li>
                {/each}
            </ul>
        {/if}
        <button class="pill" onclick={() => expanded = !expanded} aria-expanded={expanded}>
            <span class="dot"></span>
            {issues.length} {issues.length === 1 ? "conflict" : "conflicts"}
            <span class="hint">{expanded ? "Hide" : "Show"}</span>
        </button>
    </div>
{/if}

<style lang="scss">
  .conflicts {
    position: fixed;
    left: 50%;
    bottom: 20px;
    transform: translateX(-50%);
    z-index: 999998;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 8px;
    max-width: 560px;
  }

  .pill,
  .list {
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 92%, transparent);
    backdrop-filter: blur(16px) saturate(170%);
    -webkit-backdrop-filter: blur(16px) saturate(170%);
    border: 1px solid color-mix(in srgb, var(--warning-color) 40%, transparent);
    box-shadow: 0 6px 20px var(--clickgui-search-shadow-color);
  }

  .pill {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 7px 14px;
    border-radius: 20px;
    font-family: inherit;
    font-size: 11.5px;
    font-weight: 500;
    color: var(--clickgui-text-color);
    cursor: pointer;

    .dot {
      width: 6px;
      height: 6px;
      border-radius: 50%;
      background-color: var(--warning-color);
    }

    .hint {
      color: color-mix(in srgb, var(--clickgui-text-color) 45%, transparent);
    }
  }

  .list {
    list-style: none;
    margin: 0;
    padding: 10px 14px;
    border-radius: 10px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    max-height: 40vh;
    overflow-y: auto;

    li {
      display: flex;
      flex-direction: column;
      gap: 2px;
    }

    .title {
      font-size: 12px;
      font-weight: 600;
      color: var(--clickgui-text-color);
    }

    .detail {
      font-size: 11px;
      line-height: 1.4;
      color: var(--clickgui-text-dimmed-color);
    }

    .fix-row {
      flex-direction: row;
      align-items: center;
      justify-content: space-between;
      gap: 10px;
      padding-bottom: 6px;
      border-bottom: 1px solid rgba(255, 255, 255, 0.08);
    }

    .fix-btn {
      border: 1px solid color-mix(in srgb, var(--warning-color) 60%, transparent);
      background: color-mix(in srgb, var(--warning-color) 20%, transparent);
      color: var(--clickgui-text-color);
      border-radius: 6px;
      padding: 4px 10px;
      font-family: inherit;
      font-size: 11px;
      font-weight: 600;
      cursor: pointer;

      &:disabled {
        opacity: 0.55;
        cursor: not-allowed;
      }
    }
  }
</style>
