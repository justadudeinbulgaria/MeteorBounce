<script lang="ts">
    import type {GroupedModules, Module} from "../../integration/types";
    import Panel from "./Panel.svelte";
    import Search from "./Search.svelte";
    import Description from "./Description.svelte";
    import {fade} from "svelte/transition";
    import {onMount} from "svelte";
    import {getCategories, getModules} from "../../integration/rest";
    import {groupByCategory} from "../../integration/util";
    import {
        antiCheatPanelOpen,
        categoryEngine,
        enabledOnly,
        engineFilter,
        type EngineFilter,
        FAVOURITES_CATEGORY,
        favourites,
        gridSize,
        matchesEngineFilter,
        reloadFavourites,
        rememberEngines,
        shortcutsOpen,
        showGrid
    } from "./clickgui_store";
    import {listen} from "../../integration/ws";
    import type {ModuleToggleEvent} from "../../integration/events";
    import {nothingFocused} from "../../util/utils";

    /** ↓ with nothing focused steps into the first module of an open panel */
    function handleWindowKeyDown(e: KeyboardEvent) {
        if (e.key !== "ArrowDown" || !nothingFocused() || $shortcutsOpen || $antiCheatPanelOpen) return;
        // The ClickGUI stays mounted (hidden) behind other tabs: only a row that is on screen counts
        const row = Array.from(document.querySelectorAll<HTMLElement>(".panel .modules.expanded .module > .name"))
            .find(r => r.getClientRects().length > 0);
        if (row) {
            e.preventDefault();
            row.focus();
        }
    }

    /** A star, for the Favourites panel's header */
    const FAVOURITES_ICON = "data:image/svg+xml;utf8," + encodeURIComponent(
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="white"><path d="M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8L12 17.8 5.8 21l1.2-6.8-5-4.9 6.9-1z"/></svg>'
    );
    import ScaledClickGuiContent from "./ScaledClickGuiContent.svelte";
    import PanelToolbar from "./PanelToolbar.svelte";
    import ConflictBanner from "./ConflictBanner.svelte";
    import ShortcutHelp from "./ShortcutHelp.svelte";
    import AntiCheatPanel from "./AntiCheatPanel.svelte";

    let modules = $state<Module[]>([]);
    let icons = $state<Record<string, string>>({});

    const ENGINE_ORDER = ["lb", "meteor", "wurst"];
    const CATEGORY_ORDER = [
        "Combat", "Movement", "Player", "World", "Render", "Blocks", "Items",
        "Chat", "Misc", "Other", "Exploit", "Fun", "Client", "Security Features"
    ];

    function categoryRank(category: string): number[] {
        const base = category.replace(" - Meteor", "").replace(" - Wurst", "");
        const baseRank = CATEGORY_ORDER.indexOf(base);
        return [ENGINE_ORDER.indexOf(categoryEngine(category)), baseRank === -1 ? CATEGORY_ORDER.length : baseRank];
    }

    // Filter per module, not per panel: shared LiquidBounce categories (e.g. Render) also hold Meteor modules
    let visibleModules = $derived(modules.filter(m =>
        matchesEngineFilter(m.engine, $engineFilter) && (!$enabledOnly || m.enabled)
    ));

    let categories = $derived.by<GroupedModules>(() => {
        const grouped = groupByCategory(visibleModules);
        // Keep each engine's panels together, in a stable category order
        const sorted = Object.keys(grouped).sort((a, b) => {
            const [ea, ca] = categoryRank(a);
            const [eb, cb] = categoryRank(b);
            return ea - eb || ca - cb || a.localeCompare(b);
        });
        const starred = visibleModules.filter(m => $favourites.has(m.name));
        return Object.fromEntries([
            ...(starred.length > 0 ? [[FAVOURITES_CATEGORY, starred]] : []),
            ...sorted.map(c => [c, grouped[c]]),
        ]);
    });

    // Keep the list current for modules no panel shows (e.g. turned on by a keybind with Enabled only)
    listen("moduleToggle", (e: ModuleToggleEvent) => {
        const module = modules.find(m => m.name === e.moduleName);
        if (module && module.enabled !== e.enabled) module.enabled = e.enabled;
    });

    let engineCounts = $derived.by(() => {
        const filters: EngineFilter[] = ["all", "lb", "meteor", "wurst", "cev", "thunder", "anubis"];
        return Object.fromEntries(filters.map(f => [f, modules.filter(m => matchesEngineFilter(m.engine, f)).length])) as Record<EngineFilter, number>;
    });

    onMount(async () => {
        reloadFavourites();
        modules = await getModules();
        rememberEngines(modules);
        icons = Object.fromEntries(
            (await getCategories())
                .filter(category => category.icon)
                .map(category => [category.name, category.icon!])
        );
    });
</script>

<svelte:window onkeydown={handleWindowKeyDown}/>

<ScaledClickGuiContent>
    <div
            class="clickgui"
            class:grid={$showGrid}
            style="background-size: {$gridSize}px {$gridSize}px;"
            transition:fade|global={{duration: 200}}
    >
        <Description/>
        <Search {modules}/>
        <PanelToolbar counts={engineCounts}/>
        <ConflictBanner/>
        {#if $shortcutsOpen}
            <ShortcutHelp/>
        {/if}
        {#if $antiCheatPanelOpen}
            <AntiCheatPanel/>
        {/if}

        <!-- Remount on filter change so panels load that view's layout -->
        {#key $engineFilter}
            {#each Object.entries(categories) as [category, modules], panelIndex (category)}
                <Panel {category} {modules} {panelIndex} panelCount={Object.keys(categories).length} icon={category === FAVOURITES_CATEGORY ? FAVOURITES_ICON : icons[category]}/>
            {/each}
        {/key}
    </div>
</ScaledClickGuiContent>

<style lang="scss">
  // Keyboard focus is always visible inside the ClickGUI
  .clickgui :global(button:focus-visible),
  .clickgui :global(input:focus-visible),
  .clickgui :global([tabindex]:focus-visible) {
    outline: 2px solid var(--accent-color);
    outline-offset: 2px;
  }

  .clickgui {
    position: absolute;
    inset: 0;

    &.grid {
      background-image: linear-gradient(to right, var(--clickgui-grid-color) 1px, transparent 1px),
      linear-gradient(to bottom, var(--clickgui-grid-color) 1px, transparent 1px);
    }
  }
</style>
