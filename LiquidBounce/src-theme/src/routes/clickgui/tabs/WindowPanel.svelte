<script lang="ts">
    import type {Snippet} from "svelte";
    import {fade} from "svelte/transition";
    import {quintOut} from "svelte/easing";

    let { title, icon, children } = $props<{
        title: string;
        icon?: string;
        children: Snippet;
    }>();
</script>

<div class="window" transition:fade|global={{duration: 200, easing: quintOut}}>
    <div class="title">
        {#if icon}
            <img
                    class="icon"
                    src="img/clickgui/icon-{icon}.svg"
                    alt="icon"
            />
        {/if}
        <span class="title-text">{title}</span>
    </div>
    <div class="content">
        {@render children()}
    </div>
</div>

<style lang="scss">

  .window {
    position: fixed;
    top: 70px;
    left: 50%;
    transform: translateX(-50%);
    width: min(960px, 94vw);
    // The screen below the tab bar. A percentage, not vh: the window sits in the scaled ClickGUI
    // container, whose height is the visible area in layout units
    max-height: calc(100% - 90px);
    display: flex;
    flex-direction: column;
    background-color: var(--clickgui-panel-body-background-color);
    border-radius: var(--glass-radius-md, 10px);
    border: 1px solid var(--glass-border-color);
    overflow: hidden;
    box-shadow:
      0 12px 32px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    user-select: none;
  }

  .title {
    display: grid;
    grid-template-columns: max-content 1fr;
    align-items: center;
    column-gap: 12px;
    background: var(--hud-glass-header-background);
    padding: 14px 22px;
    font-size: 16px;
    font-weight: 600;
    letter-spacing: var(--tracking-display, -0.02em);
    color: var(--clickgui-text-color);
    border-bottom: 2px solid var(--clickgui-window-header-border-color);

    .icon {
      width: 18px;
      height: 18px;
      object-fit: contain;
    }
  }

  .title-text {
    font-weight: 600;
  }

  .content {
    padding: 12px 22px 18px;
    overflow-y: auto;
    overflow-x: hidden;
    overscroll-behavior: contain;
    -webkit-overflow-scrolling: touch;
    flex: 1 1 auto;
    min-height: 0;
  }
</style>
