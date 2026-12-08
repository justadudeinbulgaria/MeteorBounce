<script lang="ts">
    import {onDestroy, onMount} from "svelte";
    import type {Module as TModule} from "../../integration/types";
    import {listen} from "../../integration/ws";
    import Module from "./Module.svelte";
    import type {KeyboardKeyEvent, ModuleToggleEvent} from "../../integration/events";
    import {fade} from "svelte/transition";
    import {quintOut} from "svelte/easing";
    import {
        arrangeRequest,
        categoryEngine,
        engineFilter,
        gridSize,
        highlightModuleName,
        jumpHighlightTarget,
        layoutSize,
        maxPanelZIndex,
        scaleFactor,
        showGrid,
        snappingEnabled
    } from "./clickgui_store";
    import {setItem} from "../../integration/persistent_storage";

    export let category: string;
    export let modules: TModule[];
    export let panelIndex: number;
    export let panelCount: number = 1;

    const PANEL_WIDTH = 265;
    const PANEL_HEADER_HEIGHT = 50;
    const START_X = 25;
    // Below the search bar and engine toolbar
    const START_Y = 170;
    /** Offset of each extra layer when there are more panels than grid slots on screen */
    const CASCADE_OFFSET = 14;
    /** Closest row spacing: the header's title stays visible */
    const MIN_ROW_STEP = 28;

    /** Still on its default grid slot (never moved): follows the grid when the visible area changes */
    let onDefaultSlot = false;
    export let icon: string | undefined = undefined;

    let panelElement: HTMLElement;
    let titleElement: HTMLElement;
    let modulesElement: HTMLElement;
    let expandButtonElement: HTMLElement;

    let moving = false;
    let offsetX = 0;
    let offsetY = 0;

    let scrollPositionSaveTimeout: number | undefined;

    // Each engine filter view keeps its own layout; "all" keeps the original key so existing layouts survive
    const storageKey = $engineFilter === "all" ? `clickgui.panel.${category}` : `clickgui.panel.${$engineFilter}.${category}`;
    const panelConfig = loadPanelConfig();

    $: engine = categoryEngine(category);
    $: isMeteor = engine === "meteor";
    $: isWurst = engine === "wurst";
    $: displayName = category.replace(" - Meteor", "").replace(" - Wurst", "");
    $: wurstBase = isWurst ? category.replace(" - Wurst", "").toLowerCase() : "";
    const wurstIconFallback: Record<string, string> = {blocks: "world", chat: "misc", items: "player", other: "misc"};
    $: iconCategory = isMeteor
        ? category.replace(" - Meteor", "").toLowerCase()
        : isWurst
            ? (wurstIconFallback[wurstBase] ?? wurstBase)
            : category.toLowerCase();

    let ignoreGrid = false;

    interface PanelConfig {
        top: number;
        left: number;
        expanded: boolean;
        scrollTop: number;
        zIndex: number;
    }

    function showFallbackIcon(event: Event) {
        (event.currentTarget as HTMLImageElement).src = "img/clickgui/icon-client.svg";
    }

    function clamp(number: number, min: number, max: number) {
        return Math.max(min, Math.min(number, max));
    }

    function loadPanelConfig(): PanelConfig {
        const localStorageItem = localStorage.getItem(storageKey);
        onDefaultSlot = !localStorageItem;

        const getDefaultConfig = (): PanelConfig => ({
            ...tiledPosition(),
            expanded: false,
            scrollTop: 0,
            zIndex: 0
        });

        if (!localStorageItem) {
            return getDefaultConfig();
        } else {
            try {
                const config: PanelConfig = JSON.parse(localStorageItem);

                // Migration
                if (!config.zIndex) {
                    config.zIndex = 0;
                }

                if (config.zIndex > $maxPanelZIndex) {
                    $maxPanelZIndex = config.zIndex;
                }

                return config;
            } catch (e) {
                console.warn("Failed to parse panel config for", category, e);
                return getDefaultConfig();
            }
        }
    }

    /**
     * Grid slot for this panel, collapsed, inside the visible area: columns first, then rows that
     * fit below the toolbar. Panels beyond the grid cascade over it with a small offset.
     */
    function tiledPosition(): { top: number, left: number } {
        const {width, height} = $layoutSize;
        const maxCols = Math.max(1, Math.floor((width - START_X * 2) / PANEL_WIDTH));
        const cols = Math.min(maxCols, panelCount);
        // Rows tighten (headers overlap a little, titles stay readable) before panels cascade
        const space = Math.max(0, height - START_Y - PANEL_HEADER_HEIGHT);
        const rowsNeeded = Math.ceil(panelCount / cols);
        const step = rowsNeeded > 1
            ? Math.min(PANEL_HEADER_HEIGHT, Math.max(MIN_ROW_STEP, space / (rowsNeeded - 1)))
            : PANEL_HEADER_HEIGHT;
        const rows = Math.max(1, Math.floor(space / step + 1e-6) + 1);
        const slot = panelIndex % (cols * rows);
        const layer = Math.floor(panelIndex / (cols * rows));
        // Center the grid horizontally
        const startX = Math.max(START_X, (width - cols * PANEL_WIDTH) / 2);

        return clampToView(
            startX + (slot % cols) * PANEL_WIDTH + layer * CASCADE_OFFSET,
            START_Y + Math.floor(slot / cols) * step + layer * CASCADE_OFFSET,
            false,
        );
    }

    /**
     * Keeps the panel on screen: the whole panel, or only its header while it is dragged (a long
     * open panel must still follow the mouse down) and for grid slots (panels tile collapsed).
     */
    function clampToView(left: number, top: number, wholePanel = !moving): { top: number, left: number } {
        const {width, height} = $layoutSize;
        const panelWidth = panelElement?.offsetWidth || PANEL_WIDTH - 15;
        const headerHeight = titleElement?.offsetHeight || PANEL_HEADER_HEIGHT - 10;
        // The panel's own height covers header and border, collapsed or expanded (only the header
        // before it is mounted)
        const visibleHeight = panelElement && wholePanel ? panelElement.offsetHeight : headerHeight;
        return {
            left: clamp(left, 0, Math.max(0, width - panelWidth)),
            top: clamp(top, 0, Math.max(0, height - visibleHeight)),
        };
    }

    function bringToFront() {
        // Unconditional: after Arrange every panel sits at 0, which can equal the max
        panelConfig.zIndex = ++$maxPanelZIndex;
    }

    let lastArrangeRequest = $arrangeRequest;
    const unsubscribeArrange = arrangeRequest.subscribe((request) => {
        if (request === lastArrangeRequest) return;
        lastArrangeRequest = request;

        moveTo(tiledPosition());
        panelConfig.expanded = false;
        panelConfig.scrollTop = 0;
        panelConfig.zIndex = 0;
        onDefaultSlot = true;
        savePanelConfig();
    });
    onDestroy(unsubscribeArrange);

    async function savePanelConfig() {
        await setItem(storageKey, JSON.stringify(panelConfig));
    }

    /** Assigns the position property by property: Svelte only tracks direct assignments */
    function moveTo(position: { top: number, left: number }) {
        panelConfig.left = position.left;
        panelConfig.top = position.top;
    }

    function fixPosition() {
        moveTo(clampToView(panelConfig.left, panelConfig.top));
    }

    // Saved positions come from another window size or GUI scale: bring the panel back on screen
    // when it loads and whenever the visible area changes
    const unsubscribeLayout = layoutSize.subscribe(() => {
        if (!panelElement) return;
        const {left, top} = panelConfig;
        if (onDefaultSlot) {
            moveTo(tiledPosition());
            return;
        }
        fixPosition();
        if (panelConfig.left !== left || panelConfig.top !== top) {
            savePanelConfig();
        }
    });
    onDestroy(unsubscribeLayout);

    /** The module list may grow down to the bottom of the visible area, then it scrolls */
    $: modulesMaxHeight = Math.max(120, $layoutSize.height - panelConfig.top - (titleElement?.offsetHeight || 40) - 6);

    function onMouseDown(e: MouseEvent) {
        if (e.button !== 0 && e.button !== 1) return;
        if (expandButtonElement?.contains(e.target as HTMLElement)) return;

        moving = true;
        onDefaultSlot = false;
        offsetX = e.clientX * (2 / $scaleFactor) - panelConfig.left;
        offsetY = e.clientY * (2 / $scaleFactor) - panelConfig.top;
        // The panel's own mousedown handler brings it to front

        $showGrid = $snappingEnabled;
    }

    function onMouseMove(e: MouseEvent) {
        if (moving) {
            const newLeft = (e.clientX * (2 / $scaleFactor) - offsetX);
            const newTop = (e.clientY * (2 / $scaleFactor) - offsetY);

            panelConfig.left = snapToGrid(newLeft);
            panelConfig.top = snapToGrid(newTop);

            fixPosition();
        }
    }

    function onMouseUp() {
        if (moving) {
            // The whole open panel is fitted once its list has shrunk to the new position
            // (handleModulesTransitionEnd); clamping now would use the old, taller height
            moving = false;
            savePanelConfig();
        }
        moving = false;
        $showGrid = false;
    }

    function toggleExpanded() {
        panelConfig.expanded = !panelConfig.expanded;
        if (panelConfig.expanded) {
            bringToFront();
        }

        savePanelConfig();
    }

    /**
     * The panel only reaches its new height once the `max-height` transition of the module
     * list has finished, so the position can only be clamped here. Doing it right after the
     * toggle would measure the height the panel had *before* it was expanded or collapsed.
     */
    /**
     * Module rows exist only while the panel is open (or closing): 700 rows in collapsed panels
     * cost memory and re-render work for nothing.
     */
    let rowsBuilt = panelConfig.expanded;
    $: if (panelConfig.expanded) rowsBuilt = true;

    function handleModulesTransitionEnd(e: TransitionEvent) {
        if (e.target !== modulesElement || e.propertyName !== "max-height") {
            return;
        }

        if (!panelConfig.expanded) {
            rowsBuilt = false;
        }

        const {left, top} = panelConfig;

        fixPosition();

        if (panelConfig.left !== left || panelConfig.top !== top) {
            savePanelConfig();
        }
    }

    function handleModulesScroll() {
        panelConfig.scrollTop = modulesElement.scrollTop;

        if (scrollPositionSaveTimeout !== undefined) {
            clearTimeout(scrollPositionSaveTimeout);
        }
        scrollPositionSaveTimeout = setTimeout(() => {
            savePanelConfig();
        }, 500)
    }

    const unsubscribeHighlight = highlightModuleName.subscribe((name) => {
        if (!name || $jumpHighlightTarget?.moduleName === name) return;
        const highlightModule = modules.find(
            (m) => m.name === name,
        );
        if (highlightModule) {
            panelConfig.zIndex = ++$maxPanelZIndex;
            panelConfig.expanded = true;
            rowsBuilt = true;
            fixPosition();
            savePanelConfig();
        }
    });
    onDestroy(unsubscribeHighlight);

    const unsubscribeJumpHighlight = jumpHighlightTarget.subscribe((target) => {
        if (!target) return;
        const matchedModule = modules.find((m) => m.name === target.moduleName);
        if (matchedModule) {
            panelConfig.zIndex = ++$maxPanelZIndex;
            panelConfig.expanded = true;
            rowsBuilt = true;
            fixPosition();
            savePanelConfig();
        }
    });
    onDestroy(unsubscribeJumpHighlight);

    listen("moduleToggle", (e: ModuleToggleEvent) => {
        const moduleName = e.moduleName;
        const moduleEnabled = e.enabled;

        const mod = modules.find((m) => m.name === moduleName);
        if (!mod) return;

        mod.enabled = moduleEnabled;
        modules = modules;
    });

    onMount(() => {
        const {left, top} = panelConfig;
        fixPosition();
        if (panelConfig.left !== left || panelConfig.top !== top) {
            savePanelConfig();
        }

        if (!modulesElement) {
            return;
        }

        modulesElement.scrollTop = panelConfig.scrollTop;
    });

    listen("keyboardKey", (e: KeyboardKeyEvent) => {
        if (e.key === "key.keyboard.left.shift") {
            ignoreGrid = e.action === 1;
        }
    });

    function snapToGrid(value: number): number {
        if (ignoreGrid || !$snappingEnabled) return value;

        return Math.round(value / $gridSize) * $gridSize;
    }
</script>

<svelte:window on:mouseup={onMouseUp} on:mousemove={onMouseMove}/>

<!-- svelte-ignore a11y-no-static-element-interactions -->
<div
        class="panel"
        data-module-count={modules.length}
        class:meteor={isMeteor}
        class:wurst={isWurst}
        style="left: {panelConfig.left}px; top: {panelConfig.top}px; z-index: {panelConfig.zIndex};"
        on:mousedown={bringToFront}
        bind:this={panelElement}
        transition:fade|global={{duration: 200, easing: quintOut}}
>
    <!-- svelte-ignore a11y-no-static-element-interactions -->
    <div
            class="title"
            bind:this={titleElement}
            on:mousedown={onMouseDown}
            on:contextmenu|preventDefault={toggleExpanded}
    >
        <img
                class="icon"
                src={icon ?? `img/clickgui/icon-${iconCategory}.svg`}
                alt="icon"
                on:error={showFallbackIcon}
        />
        <span class="category">
            <span class="category-label">{displayName}</span>
            {#if engine !== "lb"}
                <span class="engine-tag">{engine}</span>
            {/if}
            <span class="module-count">{modules.length}</span>
        </span>

        <!-- svelte-ignore a11y_consider_explicit_label -->
        <button class="expand-toggle" on:mousedown|stopPropagation on:click={toggleExpanded} bind:this={expandButtonElement}>
            <div class="icon" class:expanded={panelConfig.expanded}></div>
        </button>
    </div>

    <div
            class="modules"
            class:expanded={panelConfig.expanded}
            style="--modules-max-height: {modulesMaxHeight}px;"
            on:scroll={handleModulesScroll}
            on:transitionend={handleModulesTransitionEnd}
            bind:this={modulesElement}
    >
        {#if rowsBuilt}
            {#each modules as {name, category: moduleCategory, enabled, description, aliases, engine: moduleEngine, isSmart, hasSettings} (name)}
                <Module {name} category={moduleCategory} {enabled} {description} {aliases} engine={moduleEngine} {isSmart} panelEngine={engine} hasSettings={hasSettings ?? true}/>
            {/each}
        {/if}
    </div>
</div>

<style lang="scss">

  .panel {
    --engine-color: var(--engine-lb-color);
    border-radius: 10px;
    border: 1px solid var(--glass-border-color);
    width: 250px;
    position: absolute;
    overflow: hidden;
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    will-change: transform;
    transition: box-shadow 0.25s cubic-bezier(0.16, 1, 0.3, 1), border-color 0.25s ease;
    user-select: none;

    &:hover {
      border-color: var(--glass-border-hover-color);
      box-shadow:
        0 10px 28px var(--glass-shadow-color),
        0 0 18px var(--glass-glow-color),
        inset 0 1px 0 var(--glass-highlight-color);
    }
  }

  .title {
    position: relative;
    z-index: 1;
    display: grid;
    grid-template-columns: max-content 1fr max-content;
    align-items: center;
    column-gap: 10px;
    background: linear-gradient(
      180deg,
      color-mix(in srgb, var(--engine-color) 16%, var(--clickgui-panel-header-background-color)),
      var(--clickgui-panel-header-background-color)
    );
    border-bottom: solid 2px var(--engine-color);
    box-shadow: 0 2px 10px color-mix(in srgb, var(--engine-color) 32%, transparent);
    padding: 9px 12px;
    cursor: grab;
    transition: background 0.2s cubic-bezier(0.16, 1, 0.3, 1),
                border-color 0.2s cubic-bezier(0.16, 1, 0.3, 1);

    &:active {
      cursor: grabbing;
    }

    > .icon {
      width: 16px;
      height: 16px;
      object-fit: contain;
      flex-shrink: 0;
    }

    .category {
      display: flex;
      align-items: center;
      gap: 6px;
      min-width: 0;
      font-size: 13.5px;
      color: var(--clickgui-text-color);
      font-weight: 600;
    }

    .category-label {
      min-width: 0;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .engine-tag {
      font-size: 9px;
      font-weight: 700;
      letter-spacing: var(--tracking-label, 0.05em);
      text-transform: uppercase;
      color: var(--engine-color);
      flex-shrink: 0;
    }

    .module-count {
      margin-left: auto;
      font-size: 10px;
      font-weight: 600;
      font-variant-numeric: tabular-nums;
      color: color-mix(in srgb, var(--clickgui-text-dimmed-color) 75%, transparent);
      padding: 1px 5px;
      border-radius: 999px;
      background-color: rgba(255, 255, 255, 0.06);
      flex-shrink: 0;
    }
  }

  .modules {
    overscroll-behavior: contain;
    -webkit-overflow-scrolling: touch;
    transition: max-height 380ms cubic-bezier(0.16, 1, 0.3, 1),
                opacity 300ms cubic-bezier(0.16, 1, 0.3, 1);
    max-height: 0;
    opacity: 0;
    overflow-y: auto;
    overflow-x: hidden;
    background-color: var(--clickgui-panel-body-background-color);
    box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.04);

    &.expanded {
      max-height: min(620px, var(--modules-max-height));
      opacity: 1;
    }

    &::-webkit-scrollbar {
      width: 2px;
      height: 2px;
    }

    &::-webkit-scrollbar-thumb {
      border-radius: 2px;
    }
  }

  .expand-toggle {
    background-color: transparent;
    border: none;
    cursor: pointer;
    padding: 3px;
    border-radius: 4px;
    display: flex;
    align-items: center;
    justify-content: center;
    transition: background-color 0.2s cubic-bezier(0.16, 1, 0.3, 1),
                transform 0.2s cubic-bezier(0.16, 1, 0.3, 1);

    &:hover {
      background-color: rgba(255, 255, 255, 0.08);
      transform: scale(1.08);
    }

    &:active {
      transform: scale(0.95);
    }

    .icon {
      height: 12px;
      width: 12px;
      position: relative;

      &::before {
        content: "";
        position: absolute;
        background-color: var(--clickgui-panel-toggle-icon-color);
        transition: transform 0.38s cubic-bezier(0.16, 1, 0.3, 1);
        top: 0;
        left: 50%;
        width: 2px;
        height: 100%;
        margin-left: -1px;
      }

      &::after {
        content: "";
        position: absolute;
        background-color: var(--clickgui-panel-toggle-icon-color);
        transition: transform 0.38s cubic-bezier(0.16, 1, 0.3, 1);
        top: 50%;
        left: 0;
        width: 100%;
        height: 2px;
        margin-top: -1px;
      }

      &.expanded {
        &::before {
          transform: rotate(90deg);
        }

        &::after {
          transform: rotate(180deg);
        }
      }
    }
  }

  // Engine identity is the header accent and tag only; tinted bodies made module text hard to read
  .panel.meteor {
    --engine-color: var(--engine-meteor-color);
  }

  .panel.wurst {
    --engine-color: var(--engine-wurst-color);
  }
</style>
