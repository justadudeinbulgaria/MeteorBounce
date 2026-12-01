<script lang="ts">
    import {listen} from "../../../integration/ws";
    import type {PlayerData, Scoreboard, TextComponent as TTextComponent} from "../../../integration/types";
    import TextComponent from "../../menu/common/TextComponent.svelte";
    import type {ClientPlayerDataEvent} from "../../../integration/events";
    import {createGlobalRegex, replaceTextComponent} from "../../../util/regex_replace";

    export let settings: { [name: string]: any };

    let cSettings: HudScoreboardSettings;

    $: cSettings = settings as HudScoreboardSettings;

    let scoreboard: Scoreboard | null = null;
    let replaceRegex: RegExp | null = null;
    let processedScoreboard: Scoreboard | null = null;

    $: replaceRegex = createGlobalRegex(cSettings?.replaceRegex);
    $: processedScoreboard = processScoreboard(scoreboard, replaceRegex, cSettings?.replaceWith ?? "");

    function processScoreboard(scoreboard: Scoreboard | null, regex: RegExp | null, replacement: string): Scoreboard | null {
        if (!scoreboard || !regex) {
            return scoreboard;
        }

        return {
            header: replaceTextComponent(scoreboard.header, regex, replacement) as TTextComponent,
            entries: scoreboard.entries.map(({name, score}) => ({
                name: replaceTextComponent(name, regex, replacement) as TTextComponent,
                score: replaceTextComponent(score, regex, replacement) as TTextComponent
            }))
        };
    }

    function areScoreboardsEqual(a: Scoreboard | null, b: Scoreboard | null): boolean {
        if (a === b) return true;
        if (!a || !b) return false;
        if (a.entries.length !== b.entries.length) return false;
        for (let i = 0; i < a.entries.length; i++) {
            if (a.entries[i].score !== b.entries[i].score) return false;
        }
        return JSON.stringify(a) === JSON.stringify(b);
    }

    listen("clientPlayerData", (e: ClientPlayerDataEvent) => {
        const newScoreboard = e.playerData?.scoreboard ?? null;
        if (!areScoreboardsEqual(scoreboard, newScoreboard)) {
            scoreboard = newScoreboard;
        }
    });
</script>

{#if processedScoreboard}
    <div class="scoreboard">
        {#if processedScoreboard.header && cSettings.show.includes('Header')}
            <div class="header">
                <TextComponent fontSize={14} allowPreformatting={true} textComponent={processedScoreboard.header}/>
            </div>
        {/if}
        <div class="entries">
            {#each processedScoreboard.entries as {name, score}}
                <div class="row">
                    {#if cSettings.show.includes('Name')}
                        <TextComponent fontSize={14} allowPreformatting={true} textComponent={name}/>
                    {/if}
                    {#if cSettings.show.includes('Score')}
                        <TextComponent fontSize={14} allowPreformatting={true} textComponent={score}/>
                    {/if}
                </div>
            {/each}
        </div>
    </div>
{/if}

<style lang="scss">

  .scoreboard {
    width: max-content;
    border-radius: var(--glass-radius-md, 10px);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    overflow: hidden;
    font-size: 14px;
  }

  .entries {
    background: var(--hud-glass-background);
    padding: 9px 11px;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  .row {
    display: flex;
    column-gap: 16px;
    justify-content: space-between;
    align-items: center;
    font-variant-numeric: tabular-nums;
  }

  .header {
    text-align: center;
    background: var(--hud-glass-header-background);
    border-bottom: 1px solid var(--glass-border-color);
    padding: 7px 11px;
  }
</style>
