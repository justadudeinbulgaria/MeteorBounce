<script lang="ts">
    import {fly} from "svelte/transition";
    import {description, type TDescription} from "./clickgui_store";

    let data: TDescription | null = null;
    $: data = $description;

    let left = 0;
    let anchor: "right" | "left" = "right";

    // A left-anchored tooltip ends 20px before x; CSS shifts it by its own width, so nothing is measured
    $: if (data?.x !== undefined) {
        anchor = data.anchor;
        left = data.anchor === "left" ? data.x - 20 : data.x + 20;
    }
</script>

{#key data}
    {#if data !== null}
        <div transition:fly|global={{duration: 200, x: anchor === "right" ? -15 : 15}} class="description-wrapper"
             class:anchor-left={anchor === "left"} style="top: {data.y}px; left: {left}px;">
            <div class="description" class:right={anchor === "left"}>
                <div class="text">{data.description}</div>
            </div>
        </div>
    {/if}
{/key}

<style lang="scss">

  .description-wrapper {
    position: fixed;
    z-index: 999999999999;
    transform: translateY(-50%);
    pointer-events: none;

    &.anchor-left {
      transform: translate(-100%, -50%);
    }
  }

  .description {
    position: relative;
    border-radius: var(--glass-radius-sm, 8px);
    max-width: 340px;
    background-color: var(--clickgui-description-background-color);
    outline: 1px solid var(--glass-border-color);
    box-shadow: inset 0 1px 0 var(--glass-highlight-color);
    filter: drop-shadow(0 6px 18px var(--glass-shadow-color));

    &::before {
      content: "";
      display: block;
      position: absolute;
      z-index: 1;
      width: 0;
      height: 0;
      border-top: 8px solid transparent;
      border-bottom: 8px solid transparent;
      border-right: 8px solid var(--clickgui-description-arrow-color);
      left: -7px;
      top: 50%;
      transform: translateY(-50%);
    }

    &.right {
      &::before {
        transform: translateY(-50%) rotate(180deg);
        left: unset;
        right: -7px;
      }
    }
  }

  .text {
    font-size: 12.5px;
    line-height: 1.48;
    word-break: break-word;
    padding: 10px 13px;
    color: var(--clickgui-text-color);
  }
</style>