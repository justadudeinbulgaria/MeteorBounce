<script lang="ts">
    import {onDestroy, tick, untrack, type Component} from "svelte";
    import {fly} from "svelte/transition";
    import {listen} from "../../../integration/ws";
    import type {KeyboardKeyEvent} from "../../../integration/events";
    import {focusedFieldHasText, isClickGuiScreen} from "../../../util/utils";
    import {
        antiCheatPanelOpen,
        configsPanelOpen,
        isTabSwitchSuppressed,
        shortcutsOpen
    } from "../clickgui_store";

    type Tab = {
        title: string;
        content: Component;
        /** Stays mounted (hidden) while another tab shows, so it keeps its state */
        keepMounted?: boolean;
    };

    let {tabs, activeTab = $bindable(0)} = $props<{
        tabs: Tab[];
        activeTab?: number;
    }>();

    const Active = $derived(tabs[activeTab]?.content);
    const activeKeptMounted = $derived(tabs[activeTab]?.keepMounted === true);

    /** Kept tabs are only mounted once they were shown */
    let visited = $state(new Set<number>());
    $effect(() => {
        if (!visited.has(activeTab)) visited = new Set([...visited, activeTab]);
    });

    let tabsContainerEl: HTMLElement | undefined = $state();
    let tabButtonEls: (HTMLButtonElement | undefined)[] = $state([]);
    let indicatorLeft = $state(0);
    let indicatorWidth = $state(0);
    let indicatorReady = $state(false);
    let destroyed = false;

    onDestroy(() => {
        destroyed = true;
    });

    function updateUnderline() {
        if (destroyed) return;
        const btn = tabButtonEls[activeTab];
        if (!btn) {
            indicatorReady = false;
            return;
        }
        const inset = 10;
        const width = Math.max(16, btn.offsetWidth - inset * 2);
        indicatorLeft = btn.offsetLeft + (btn.offsetWidth - width) / 2;
        indicatorWidth = width;
        indicatorReady = true;
    }

    $effect(() => {
        void activeTab;
        void tabs.length;
        void tick().then(() => {
            if (!destroyed) updateUnderline();
        });
    });

    $effect(() => {
        const container = tabsContainerEl;
        if (!container) return;
        untrack(() => updateUnderline());

        let observer: ResizeObserver | undefined;
        if (typeof ResizeObserver !== "undefined") {
            observer = new ResizeObserver(() => {
                if (!destroyed) updateUnderline();
            });
            observer.observe(container);
        }

        let cancelled = false;
        if (typeof document !== "undefined" && document.fonts?.ready) {
            void document.fonts.ready.then(() => {
                if (!cancelled && !destroyed) updateUnderline();
            });
        }

        return () => {
            cancelled = true;
            observer?.disconnect();
        };
    });

    let lastTabSwitchTime = 0;

    function switchTab(forward = true) {
        if (!tabs || tabs.length === 0 || isTabSwitchSuppressed()) return;
        const now = Date.now();
        if (now - lastTabSwitchTime < 150) return;
        lastTabSwitchTime = now;

        if (forward) {
            activeTab = (activeTab + 1) % tabs.length;
        } else {
            activeTab = (activeTab - 1 + tabs.length) % tabs.length;
        }
    }

    // Tab switches tabs unless a field with text has focus (then it belongs to that field, e.g. search)
    function handleWindowKeyDown(e: KeyboardEvent) {
        if (e.defaultPrevented) return;
        if ($antiCheatPanelOpen || $shortcutsOpen) return;
        if ($configsPanelOpen) return;
        if (e.key === "Tab" && !focusedFieldHasText()) {
            e.preventDefault();
            switchTab(!e.shiftKey);
        }
    }

    listen("keyboardKey", (e: KeyboardKeyEvent) => {
        if ($antiCheatPanelOpen || $shortcutsOpen) return;
        if ($configsPanelOpen) return;
        if (!isClickGuiScreen(e.screen) || e.action === 0) return;
        if (e.key === "key.keyboard.tab" && !focusedFieldHasText()) {
            const isShift = (e.mods & 1) !== 0;
            switchTab(!isShift);
        }
    });
</script>

<svelte:window onkeydown={handleWindowKeyDown} onresize={updateUnderline} />

<div class="tabs" transition:fly={{duration: 200, y: -20}}>
    <div class="available-tabs" bind:this={tabsContainerEl}>
        {#each tabs as tab, index (tab.title)}
            <button
                    class="tab-button"
                    class:active={index === activeTab}
                    bind:this={tabButtonEls[index]}
                    onclick={() => (activeTab = index)}
                    type="button"
            >
                {tab.title}
            </button>
        {/each}
        <span
                class="tab-active-underline"
                class:ready={indicatorReady}
                style="transform: translateX({indicatorLeft}px); width: {indicatorWidth}px;"
                aria-hidden="true"
        ></span>
    </div>

    <div class="content">
        {#each tabs as tab, index (tab.title)}
            {#if tab.keepMounted && (visited.has(index) || index === activeTab)}
                {@const Kept = tab.content}
                <div class="tab-pane" class:hidden={index !== activeTab}>
                    <Kept/>
                </div>
            {/if}
        {/each}
        {#if !activeKeptMounted}
            {#key activeTab}
                <div class="tab-pane">
                    {#if Active}
                        <Active/>
                    {/if}
                </div>
            {/key}
        {/if}
    </div>
</div>

<style lang="scss">

  .tabs {
    position: absolute;
    inset: 0;
  }

  .content {
    position: absolute;
    inset: 0;
  }

  .tab-pane {
    position: absolute;
    inset: 0;
    animation: tabSwitchAnimation 0.32s cubic-bezier(0.16, 1, 0.3, 1) both;

    &.hidden {
      display: none;
    }
  }

  @keyframes tabSwitchAnimation {
    0% {
      opacity: 0;
      transform: translateY(12px);
    }
    100% {
      opacity: 1;
      transform: translateY(0);
    }
  }

  .available-tabs {
    position: fixed;
    top: 15px;
    left: 50%;
    transform: translateX(-50%);
    display: flex;
    gap: 5px;
    padding: 6px 6px 8px;
    border-radius: 999px;
    background-color: var(--clickgui-tabs-background-color);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 6px 20px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    backdrop-filter: blur(14px);
    -webkit-backdrop-filter: blur(14px);
    z-index: 9999999999;
    transition: transform 0.3s cubic-bezier(0.16, 1, 0.3, 1), box-shadow 0.3s cubic-bezier(0.16, 1, 0.3, 1);
  }

  .tab-active-underline {
    position: absolute;
    left: 0;
    bottom: 3px;
    height: 2.5px;
    border-radius: 999px;
    background: linear-gradient(
      90deg,
      color-mix(in srgb, #8641d9 78%, #a855f7) 0%,
      #8641d9 50%,
      color-mix(in srgb, #8641d9 54%, #e9d5ff) 100%
    );
    box-shadow:
      0 0 10px rgba(134, 65, 217, 0.85),
      0 0 4px rgba(192, 132, 252, 0.7);
    pointer-events: none;
    opacity: 0;
    will-change: transform, width;
    transition:
      transform 0.32s cubic-bezier(0.22, 1, 0.36, 1),
      width 0.32s cubic-bezier(0.22, 1, 0.36, 1),
      opacity 0.2s ease;

    &.ready {
      opacity: 1;
    }
  }

  .tab-button {
    position: relative;
    z-index: 1;
    background: transparent;
    color: var(--clickgui-text-dimmed-color);
    padding: 6px 14px;
    font-size: 14px;
    font-weight: 600;
    border-radius: 999px;
    cursor: pointer;
    transition: all 0.25s cubic-bezier(0.16, 1, 0.3, 1);
    border: solid 1px transparent;
    outline: none;

    &:hover {
      color: var(--clickgui-text-color);
      background-color: var(--clickgui-tab-hover-background-color);
      transform: translateY(-1px);
    }

    &:active {
      transform: translateY(0) scale(0.97);
    }

    &.active {
      color: var(--clickgui-text-color);
      background-color: var(--clickgui-tab-active-background-color);
      border: 1px solid var(--clickgui-tab-active-border-color);
      box-shadow: 0 2px 10px rgba(0, 0, 0, 0.25), 0 0 12px color-mix(in srgb, var(--accent-color) 25%, transparent);
    }
  }
</style>
