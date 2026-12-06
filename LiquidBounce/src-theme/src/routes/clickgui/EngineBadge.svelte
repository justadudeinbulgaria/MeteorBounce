<script lang="ts">
    import type {ModuleEngineId} from "../../integration/types";
    import {baseEngine} from "./clickgui_store";

    interface Props {
        engine: ModuleEngineId | undefined;
        /** Engine of the panel the row sits in: its pill is left out there */
        panelEngine?: string;
    }

    let {engine, panelEngine}: Props = $props();

    const LABELS: Record<string, string> = {lb: "LB", meteor: "Meteor", wurst: "Wurst"};
    const TITLES: Record<string, string> = {
        cev: "Wurst7-CevAPI hack by cev",
        thunder: "ThunderHack-Recode port by Pan4ur",
        anubis: "Anubis 0.9.9 port by 4ldenz",
    };

    let base = $derived(engine ? baseEngine(engine) : undefined);
</script>

{#if base && base !== panelEngine}
    <span class="engine-badge {base}">{LABELS[base]}</span>
{/if}
{#if engine === "cev" || engine === "thunder" || engine === "anubis"}
    <span class="engine-badge {engine}" title={TITLES[engine]}>{engine === "cev" ? "CEV" : engine === "thunder" ? "Thunder" : "ANUBIS"}</span>
{/if}

<style lang="scss">
  .engine-badge {
    --badge-color: var(--engine-lb-color);
    font-size: 9px;
    font-weight: 700;
    padding: 1px 4px;
    border-radius: 3px;
    text-transform: uppercase;
    letter-spacing: 0.3px;
    line-height: 1.2;
    flex-shrink: 0;
    color: color-mix(in srgb, var(--badge-color) 70%, white);
    background: color-mix(in srgb, var(--badge-color) 22%, transparent);
    border: 1px solid color-mix(in srgb, var(--badge-color) 55%, transparent);

    &.meteor {
      --badge-color: var(--engine-meteor-color);
    }

    &.wurst {
      --badge-color: var(--engine-wurst-color);
    }

    &.cev {
      --badge-color: var(--engine-cev-color);
    }

    &.thunder {
      --badge-color: var(--engine-thunder-color);
    }

    &.anubis {
      --badge-color: var(--engine-anubis-color);
    }
  }
</style>
