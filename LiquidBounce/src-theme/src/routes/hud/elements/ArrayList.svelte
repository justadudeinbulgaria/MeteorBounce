<script lang="ts">
    import {onMount, tick} from "svelte";
    import type {Module} from "../../../integration/types";
    import {getActiveModules} from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import {getTextWidth} from "../../../integration/text_measurement";
    import {flip} from "svelte/animate";
    import {fly} from "svelte/transition";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";

    export let settings: { [name: string]: any };

    let cSettings = settings as HudArrayListSettings;

    let enabledModules: Module[] = [];
    let updateScheduled = false;
    let isUpdating = false;

    function scheduleUpdate() {
        if (updateScheduled) return;
        updateScheduled = true;
        requestAnimationFrame(async () => {
            updateScheduled = false;
            if (isUpdating) return;
            isUpdating = true;
            try {
                await updateEnabledModules();
            } finally {
                isUpdating = false;
            }
        });
    }

    async function updateEnabledModules() {
        const visibleModules = await getActiveModules();

        const modulesWithWidths = visibleModules.map(module => {
            const formattedName = $spaceSeperatedNames ? convertToSpacedString(module.name) : module.name;
            const smartPrefix = module.isSmart ? "[SMART] " : "";
            const fullName = module.tag == null || !cSettings?.showTags
                ? smartPrefix + formattedName
                : smartPrefix + formattedName + " " + module.tag;

            return {
                ...module,
                width: getTextWidth(fullName, "500 13.5px Inter")
            };
        });

        modulesWithWidths.sort((a, b) => cSettings?.order === "Ascending" ? a.width - b.width : b.width - a.width);

        enabledModules = modulesWithWidths;
        await tick();
    }

    $: if (cSettings !== settings) {
        cSettings = settings as HudArrayListSettings;
        scheduleUpdate();
    }

    spaceSeperatedNames.subscribe(() => {
        scheduleUpdate();
    });

    onMount(() => {
        scheduleUpdate();
    });

    listen("moduleToggle", () => {
        scheduleUpdate();
    });

    listen("refreshArrayList", () => {
        scheduleUpdate();
    });
</script>

<div class="arraylist">
    {#each enabledModules as {name, tag, isSmart} (name)}
        <div
                class="module"
                class:smart-active={isSmart}
                class:align-left={cSettings?.itemAlignment === "Left"}
                style={cSettings?.itemAlignment === "Left" ? "margin-right: auto;" : "margin-left: auto;"}
                animate:flip={{ duration: 140 }}
                transition:fly={{ x: cSettings?.itemAlignment === "Left" ? -24 : 24, duration: 140 }}
        >
            {#if isSmart}
                <span class="smart-badge">SMART</span>
            {/if}
            <span class="module-name">{$spaceSeperatedNames ? convertToSpacedString(name) : name}</span>
            {#if tag && cSettings?.showTags}
                <span class="tag">{tag}</span>
            {/if}
        </div>
    {/each}
</div>

<style lang="scss">
  .module {
    position: relative;
    overflow: hidden;
    display: flex;
    align-items: center;
    background: var(--hud-glass-background);
    color: var(--arraylist-text-color);
    font-size: 13.5px;
    font-weight: 500;
    line-height: 1.25;
    border-radius: 6px 0 0 6px;
    border: 1px solid var(--glass-border-color);
    border-right: none;
    padding: 4px 12px 4px 9px;
    margin-bottom: 2px;
    width: max-content;
    box-shadow:
      0 4px 14px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    transition:
      color 0.2s var(--ease-fluid, ease),
      border-color 0.2s var(--ease-fluid, ease),
      background 0.2s var(--ease-fluid, ease),
      box-shadow 0.2s var(--ease-fluid, ease);

    &::before {
      content: "";
      position: absolute;
      top: 0;
      bottom: 0;
      right: 0;
      width: 3px;
      background: var(--hud-accent-gradient);
      box-shadow: 0 0 8px var(--glass-glow-color);
    }

    &:last-child {
      margin-bottom: 0;
    }

    &.align-left {
      border-radius: 0 6px 6px 0;
      border-right: 1px solid var(--glass-border-color);
      border-left: none;
      padding: 4px 9px 4px 12px;

      &::before {
        right: auto;
        left: 0;
      }
    }

    &.smart-active {
      background: linear-gradient(
        270deg,
        color-mix(in srgb, color-mix(in srgb, var(--arraylist-border-color) 28%, var(--surface-color)) 78%, transparent),
        color-mix(in srgb, var(--surface-color) 62%, transparent)
      );

      &.align-left {
        background: linear-gradient(
          90deg,
          color-mix(in srgb, color-mix(in srgb, var(--arraylist-border-color) 28%, var(--surface-color)) 78%, transparent),
          color-mix(in srgb, var(--surface-color) 62%, transparent)
        );
      }
    }
  }

  .smart-badge {
    color: color-mix(in srgb, var(--arraylist-border-color) 55%, white);
    background-color: color-mix(in srgb, var(--arraylist-border-color) 22%, transparent);
    border: 1px solid color-mix(in srgb, var(--arraylist-border-color) 48%, transparent);
    border-radius: 4px;
    padding: 1px 4px;
    font-weight: 700;
    font-size: 9.5px;
    margin-right: 6px;
    letter-spacing: var(--tracking-label, 0.05em);
  }

  .tag {
    color: var(--arraylist-tag-color);
    margin-left: 6px;
    padding: 1px 5px;
    border-radius: 4px;
    background-color: rgba(255, 255, 255, 0.06);
    font-size: 11.5px;
    font-weight: 500;
    font-variant-numeric: tabular-nums;
  }
</style>
