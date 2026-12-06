<script lang="ts">
    import type {ConfigurableSetting, Module} from "../../integration/types";
    import {getModuleSettings, setModuleEnabled} from "../../integration/rest";
    import {isTextEntry} from "../../util/utils";
    import {listen} from "../../integration/ws";
    import type {ClickGuiValueChangeEvent, KeyboardKeyEvent, ModuleToggleEvent} from "../../integration/events";
    import {
        antiCheatPanelOpen,
        highlightModuleName,
        interconnectFamilyMap,
        shortcutsOpen,
        updateInterconnectModuleState
    } from "./clickgui_store";
    import {onMount} from "svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../theme/theme_config";
    import {isClickGuiScreen} from "../../util/utils";
    import EngineBadge from "./EngineBadge.svelte";
    import {type EngineFilter, matchesEngineFilter} from "./clickgui_store";

    export let modules: Module[];

    let resultElements: HTMLElement[] = [];
    let searchContainerElement: HTMLElement;
    let autoFocus: boolean = true
    let searchInputElement: HTMLElement;
    let query: string;
    let filteredModules: Module[] = [];
    let selectedIndex = 0;
    let hasFocus = false;

    type SearchableModule = {
        raw: Module;
        lowerName: string;
        compactName: string;
        lowerAliases: string[];
        lowerDescription: string;
    };

    // Cache lowercase names/aliases to avoid repeated toLowerCase() per keystroke.
    let searchableModules: SearchableModule[] = [];
    $: searchableModules = modules.map(m => ({
        raw: m,
        lowerName: m.name.toLowerCase(),
        // Spaces stripped like the query, so "auto tool" finds Meteor's "Auto Tool"
        compactName: m.name.toLowerCase().replace(/ - (meteor|wurst)$/, "").replaceAll(" ", ""),
        lowerAliases: m.aliases.map(a => a.toLowerCase().replaceAll(" ", "")),
        lowerDescription: (m.description ?? "").toLowerCase(),
    }));

    /**
     * Lower is better: name prefix, name, alias, then description (so "fall damage" finds NoFall
     * variants by what they do). -1 means no match.
     */
    function matchRank(module: SearchableModule, compactQuery: string, phraseQuery: string): number {
        if (!compactQuery) return 0;
        if (module.compactName.startsWith(compactQuery)) return 0;
        if (module.compactName.includes(compactQuery)) return 1;
        if (module.lowerAliases.some(a => a.includes(compactQuery))) return 2;
        if (phraseQuery.length >= 3 && module.lowerDescription.includes(phraseQuery)) return 3;
        return -1;
    }

    $: if ($antiCheatPanelOpen || $shortcutsOpen) {
        hasFocus = false;
        searchInputElement?.blur();
    }

    $: if (searchableModules.length > 0 && query) {
        filterModules(false);
    }

    function highlight(name: string) {
        $highlightModuleName = name;
        setTimeout(() => {
            if ($highlightModuleName === name) {
                $highlightModuleName = null;
            }
        }, 3000);
    }

    function reset() {
        filteredModules = [];
        query = "";
        $highlightModuleName = null;
    }

    function filterModules(resetIndex: boolean) {
        if (!query) {
            reset();
            return;
        }

        if (resetIndex) {
            selectedIndex = 0;
        }

        let pureQuery = query.toLowerCase().trim();
        let engineFilter: EngineFilter = "all";
        if (pureQuery.startsWith("@lb ") || pureQuery === "@lb") {
            engineFilter = "lb";
            pureQuery = pureQuery.replace("@lb", "").trim();
        } else if (pureQuery.startsWith("@meteor ") || pureQuery === "@meteor") {
            engineFilter = "meteor";
            pureQuery = pureQuery.replace("@meteor", "").trim();
        } else if (pureQuery.startsWith("@wurst ") || pureQuery === "@wurst") {
            engineFilter = "wurst";
            pureQuery = pureQuery.replace("@wurst", "").trim();
        } else if (pureQuery.startsWith("@cev ") || pureQuery === "@cev") {
            engineFilter = "cev";
            pureQuery = pureQuery.replace("@cev", "").trim();
        } else if (pureQuery.startsWith("@thunder ") || pureQuery === "@thunder" || pureQuery.startsWith("@th ") || pureQuery === "@th") {
            engineFilter = "thunder";
            pureQuery = pureQuery.replace(/^@thunder\s*|^@th\s*/, "").trim();
        } else if (pureQuery.startsWith("@anubis ") || pureQuery === "@anubis" || pureQuery.startsWith("@an ") || pureQuery === "@an") {
            engineFilter = "anubis";
            pureQuery = pureQuery.replace(/^@anubis\s*|^@an\s*/, "").trim();
        }

        const matchQuery = pureQuery.replaceAll(" ", "");

        filteredModules = searchableModules.filter(({ raw }) => {
            return matchesEngineFilter(raw.engine, engineFilter);
        })
            .map(module => ({ module, rank: matchRank(module, matchQuery, pureQuery) }))
            .filter(({ rank }) => rank >= 0)
            .sort((a, b) => a.rank - b.rank || a.module.compactName.localeCompare(b.module.compactName))
            .map(({ module }) => module.raw);
    }

    function focusSearch() {
        if (searchInputElement) {
            searchInputElement.focus();
            if (searchInputElement instanceof HTMLInputElement) {
                searchInputElement.select();
            }
        }
    }

    /** False while another tab shows (the ClickGUI stays mounted behind it) */
    function isShown(): boolean {
        return (searchContainerElement?.getClientRects().length ?? 0) > 0;
    }

    async function handleKeyDown(e: KeyboardKeyEvent) {
        if ($antiCheatPanelOpen || $shortcutsOpen || !isClickGuiScreen(e.screen) || !isShown()) {
            return;
        }

        if (e.action === 1) {
            if (e.key === "key.keyboard.slash") {
                if (!isTextEntry(document.activeElement)) {
                    focusSearch();
                    return;
                }
            } else if (e.key === "key.keyboard.f" && (e.mods & 2 || e.mods & 8)) {
                focusSearch();
                return;
            }
        }

        // Result navigation (arrows, Enter, Tab) only while the search field itself has focus
        if (filteredModules.length === 0 || e.action === 0 || document.activeElement !== searchInputElement) {
            return;
        }

        switch (e.key) {
            case "key.keyboard.down":
                selectedIndex = (selectedIndex + 1) % filteredModules.length;
                break;
            case "key.keyboard.up":
                selectedIndex =
                    (selectedIndex - 1 + filteredModules.length) %
                    filteredModules.length;
                break;
            case "key.keyboard.enter":
                await toggleModule(
                    filteredModules[selectedIndex].name,
                    !filteredModules[selectedIndex].enabled,
                );
                break;
            case "key.keyboard.tab":
                const m = filteredModules[selectedIndex]?.name;
                if (m) {
                    highlight(m);
                }
                break;
        }

        resultElements[selectedIndex]?.scrollIntoView({
            behavior: "smooth",
            block: "nearest",
        });
    }

    function handleBrowserKeyDown(e: KeyboardEvent) {
        if (e.key === "ArrowDown" || e.key === "ArrowUp") {
            e.preventDefault();
        }
        if (e.key === "Tab") {
            if (filteredModules.length > 0) {
                e.preventDefault();
                const m = filteredModules[selectedIndex]?.name;
                if (m) {
                    highlight(m);
                }
            }
        }
        if (e.key === "Escape") {
            reset();
            searchInputElement?.blur();
        }
    }

    async function toggleModule(name: string, enabled: boolean) {
        const mod = modules.find(m => m.name === name);
        if (mod) {
            mod.enabled = enabled;
            filterModules(false);
        }
        try {
            const actual = await setModuleEnabled(name, enabled);
            if (mod && actual !== enabled) {
                mod.enabled = actual;
                filterModules(false);
            }
            updateInterconnectModuleState(name, actual);
        } catch (e) {
            if (mod) {
                mod.enabled = !enabled;
                filterModules(false);
            }
            console.error("Failed to toggle module", e);
        }
    }

    function setFilterPrefix(prefix: string) {
        if (query?.trim().toLowerCase().startsWith(prefix.toLowerCase())) {
            query = "";
        } else {
            query = `${prefix} `;
        }
        filterModules(true);
        if (searchInputElement) {
            searchInputElement.focus();
        }
    }

    function handleWindowClick(e: MouseEvent) {
        if (!searchContainerElement?.contains(e.target as Node)) {
            hasFocus = false;
            if (!query) {
                reset();
            }
        }
    }

    function handleMouseOut() {
        hasFocus = false;
    }

    function handleWindowKeyDown(e: KeyboardEvent) {
        if ($antiCheatPanelOpen || $shortcutsOpen || !isShown()) return;
        const isSlash = e.key === "/";
        const isCtrlF = (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "f";

        if (isCtrlF) {
            e.preventDefault();
            focusSearch();
            return;
        }

        if (isSlash) {
            if (!isTextEntry(document.activeElement)) {
                e.preventDefault();
                focusSearch();
                return;
            }
        }

        if (document.activeElement !== document.body) {
            return;
        }

        // Only typing a character jumps into the search; arrows and Tab keep navigating
        if (autoFocus && e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
            searchInputElement?.focus();
        }
    }

    function applyValues(configurable: ConfigurableSetting) {
        autoFocus = configurable.value.find(v => v.name === "SearchBarAutoFocus")?.value as boolean ?? true;
    }

    onMount(async () => {
        const clickGuiSettings = await getModuleSettings("ClickGUI");
        applyValues(clickGuiSettings);

        if (autoFocus && !$antiCheatPanelOpen && !$shortcutsOpen) {
            searchInputElement.focus();
        }
    });

    listen("moduleToggle", (e: ModuleToggleEvent) => {
        const mod = modules.find((m) => m.name === e.moduleName);
        if (!mod) {
            return;
        }
        mod.enabled = e.enabled;

        // Refilter modules to update enabled state
        filterModules(false);
    });

    listen("keyboardKey", handleKeyDown);

    listen("clickGuiValueChange", (e: ClickGuiValueChangeEvent) => {
        applyValues(e.configurable);
    });
</script>

<svelte:window on:click={handleWindowClick} on:keydown={handleWindowKeyDown} on:contextmenu={handleWindowClick}/>

<!-- svelte-ignore a11y-no-static-element-interactions -->
<div
        class="search"
        class:has-results={query}
        class:has-focus={hasFocus}
        bind:this={searchContainerElement}
        on:mouseenter={() => {
            if (!$antiCheatPanelOpen && !$shortcutsOpen) hasFocus = true;
        }}
        on:mouseleave={handleMouseOut}
>
    <div class="search-input-wrapper">
        <input
                type="text"
                class="search-input"
                placeholder="Search modules…"
                spellcheck="false"
                bind:value={query}
                bind:this={searchInputElement}
                on:input={() => filterModules(true)}
                on:keydown={handleBrowserKeyDown}
        />
        {#if query}
            <button
                    type="button"
                    class="search-clear-btn"
                    title="Clear search (Esc)"
                    on:click={() => { reset(); searchInputElement?.focus(); }}
            >×</button>
        {/if}
        <div class="search-filter-pills">
            <button type="button" class="filter-tag lb" class:active={query?.startsWith("@lb")} on:click={() => setFilterPrefix("@lb")}>@LB</button>
            <button type="button" class="filter-tag meteor" class:active={query?.startsWith("@meteor")} on:click={() => setFilterPrefix("@meteor")}>@Meteor</button>
            <button type="button" class="filter-tag wurst" class:active={query?.startsWith("@wurst")} on:click={() => setFilterPrefix("@wurst")}>@Wurst</button>
            <button type="button" class="filter-tag cev" class:active={query?.startsWith("@cev")} on:click={() => setFilterPrefix("@cev")}>@CEV</button>
            <button type="button" class="filter-tag thunder" class:active={query?.startsWith("@th")} on:click={() => setFilterPrefix("@th")}>@Thunder</button>
            <button type="button" class="filter-tag anubis" class:active={query?.toLowerCase().startsWith("@an")} on:click={() => setFilterPrefix("@an")}>@Anubis</button>
        </div>
    </div>

    {#if query}
        <div class="results">
            {#if filteredModules.length > 0}
                {#each filteredModules as {name, enabled, aliases, engine, isSmart}, index (name)}
                    {@const fam = $interconnectFamilyMap.get(name.toLowerCase())}
                    <!-- svelte-ignore a11y-click-events-have-key-events -->
                    <!-- svelte-ignore a11y-no-static-element-interactions -->
                    <div
                            class="result"
                            class:enabled
                            on:click={() => toggleModule(name, !enabled)}
                            on:contextmenu|preventDefault={() => highlight(name)}
                            class:selected={selectedIndex === index}
                            bind:this={resultElements[index]}
                    >
                        <div class="module-name">
                            <EngineBadge {engine}/>
                            {#if isSmart}
                                <span class="search-smart-badge" title="Dynamically managed by SmartUtility / SmartVisuals">SMART</span>
                            {/if}
                            <span class="module-label">{$spaceSeperatedNames ? convertToSpacedString(name.replace(' - Meteor', '').replace(' - Wurst', '')) : name.replace(' - Meteor', '').replace(' - Wurst', '')}</span>
                            {#if fam}
                                <span
                                        class="search-interconnect-badge"
                                        class:multi-active={fam.multiDeploy && fam.activeCount > 1}
                                        title="Interconnected family: {fam.displayName} ({fam.activeCount}/{fam.members.length} engines active)"
                                >
                                    LINK {fam.activeCount}/{fam.members.length}
                                </span>
                            {/if}
                        </div>
                        <div class="aliases">
                            {#if aliases.length > 0}
                                (aka {aliases.map(name => $spaceSeperatedNames ? convertToSpacedString(name) : name).join(", ")})
                            {/if}
                        </div>
                    </div>
                {/each}
            {:else}
                <div class="placeholder">No modules found</div>
            {/if}
        </div>
    {/if}
</div>

<style lang="scss">

  .search {
    position: fixed;
    left: 50%;
    top: 70px;
    transform: translateX(-50%);
    background-color: color-mix(in srgb, var(--clickgui-search-background-color) 88%, transparent);
    backdrop-filter: blur(16px) saturate(170%);
    -webkit-backdrop-filter: blur(16px) saturate(170%);
    width: 600px;
    border-radius: 30px;
    overflow: hidden;
    border: 1px solid var(--glass-border-color);
    box-shadow: 0 8px 30px var(--glass-shadow-color),
                inset 0 1px 0 var(--glass-highlight-color);
    transition: transform 0.35s cubic-bezier(0.175, 0.885, 0.32, 1.275),
                border-radius 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                box-shadow 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                border-color 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                background-color 0.25s cubic-bezier(0.16, 1, 0.3, 1);
    animation: searchSpringReveal 0.42s cubic-bezier(0.175, 0.885, 0.32, 1.275) both;

    &.has-results {
      border-radius: 12px;
    }

    &:focus-within,
    &.has-focus {
      z-index: 9999999999;
      border-color: var(--clickgui-search-border-color);
      box-shadow: 0 14px 44px rgba(0, 0, 0, 0.65),
                  0 0 0 1.5px var(--clickgui-search-border-color),
                  0 0 24px color-mix(in srgb, var(--clickgui-search-border-color) 35%, transparent);
      transform: translateX(-50%) translateY(-2px) scale(1.01);
    }
  }

  @keyframes searchSpringReveal {
    0% {
      opacity: 0;
      transform: translateX(-50%) translateY(-22px) scale(0.93);
    }
    100% {
      opacity: 1;
      transform: translateX(-50%) translateY(0) scale(1);
    }
  }

  .results {
    border-top: solid 1.5px var(--clickgui-search-border-color);
    padding: 6px 22px;
    max-height: 270px;
    overflow-y: auto;
    overflow-x: hidden;
    overscroll-behavior: contain;
    -webkit-overflow-scrolling: touch;
    animation: resultsSlideDown 0.24s cubic-bezier(0.16, 1, 0.3, 1) both;

    .result {
      font-size: 15px;
      padding: 9px 8px;
      border-radius: 6px;
      transition: all 0.2s cubic-bezier(0.16, 1, 0.3, 1);
      cursor: pointer;
      display: grid;
      grid-template-columns: max-content 1fr max-content;

      &:hover {
        background-color: rgba(255, 255, 255, 0.06);
        transform: translateX(3px);
      }

      &.selected {
        background-color: color-mix(in srgb, var(--accent-color) 16%, transparent);
        padding-left: 12px;
      }

      .module-name {
        color: var(--clickgui-text-dimmed-color);
        transition: ease color 0.2s;
        display: flex;
        align-items: center;
        gap: 5px;
      }

      .search-interconnect-badge {
        font-size: 8px;
        font-weight: 700;
        padding: 1px 4px;
        border-radius: 3px;
        margin-left: 8px;
        background: rgba(234, 179, 8, 0.18);
        border: 1px solid rgba(234, 179, 8, 0.45);
        color: #fde047;
        line-height: 1.2;

        &.multi-active {
          background: rgba(34, 197, 94, 0.22);
          border-color: rgba(34, 197, 94, 0.55);
          color: #86efac;
        }
      }

      .search-smart-badge {
        font-size: 8px;
        font-weight: 800;
        padding: 1px 4px;
        border-radius: 3px;
        margin-right: 6px;
        line-height: 1.2;
        background: rgba(0, 229, 255, 0.22);
        border: 1px solid rgba(0, 229, 255, 0.7);
        color: #00e5ff;
      }

      &.enabled {
        .module-name {
          color: var(--clickgui-search-enabled-color);
        }
      }

      .aliases {
        color: var(--clickgui-search-alias-color);
        margin-left: 10px;
      }

      &.selected {
        padding-left: 10px;
      }

      &:hover {
        color: var(--clickgui-text-color);

        &::after {
          content: "Right-click to locate";
          color: var(--clickgui-search-hint-color);
          font-size: 12px;
        }
      }
    }

    .placeholder {
      color: var(--clickgui-text-dimmed-color);
      font-size: 16px;
      padding: 10px 0;
    }

    &::-webkit-scrollbar {
      width: 0;
    }
  }

  @keyframes resultsSlideDown {
    0% {
      opacity: 0;
      transform: translateY(-8px);
    }
    100% {
      opacity: 1;
      transform: translateY(0);
    }
  }

  .search-input-wrapper {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-right: 15px;
  }

  .search-input {
    padding: 14px 20px;
    background-color: transparent;
    border: none;
    font-family: "Inter", sans-serif;
    font-size: 14px;
    color: var(--clickgui-text-color);
    flex: 1;

    &:focus {
      outline: none;
    }
  }

  .search-clear-btn {
    all: unset;
    cursor: pointer;
    font-size: 18px;
    font-weight: 500;
    line-height: 1;
    color: var(--clickgui-text-dimmed-color);
    padding: 3px 8px;
    border-radius: 4px;
    margin-right: 8px;
    transition: color 0.2s, background-color 0.2s;

    &:hover {
      color: var(--clickgui-text-color);
      background-color: rgba(255, 255, 255, 0.1);
    }
  }

  .search-filter-pills {
    display: flex;
    gap: 4px;
    flex-shrink: 0;
  }

  .filter-tag {
    all: unset;
    font-size: 9px;
    font-weight: 700;
    padding: 2px 6px;
    border-radius: 4px;
    cursor: pointer;
    background: rgba(255, 255, 255, 0.05);
    color: #94a3b8;
    border: 1px solid rgba(255, 255, 255, 0.08);
    transition: all 0.2s cubic-bezier(0.16, 1, 0.3, 1);

    &:hover {
      background: rgba(255, 255, 255, 0.12);
      color: #f1f5f9;
      transform: translateY(-1px);
    }

    &:active {
      transform: translateY(0) scale(0.96);
    }

    &.active {
      box-shadow: 0 0 6px rgba(255, 255, 255, 0.3);
    }

    &.lb.active {
      background: rgba(138, 43, 226, 0.3);
      border-color: #8b5cf6;
      color: #d8b4fe;
    }

    &.meteor.active {
      background: rgba(220, 38, 38, 0.3);
      border-color: #ef4444;
      color: #fca5a5;
    }

    &.wurst.active {
      background: rgba(217, 119, 6, 0.3);
      border-color: #f59e0b;
      color: #fde68a;
    }

    &.cev.active {
      background: rgba(6, 182, 212, 0.3);
      border-color: #06b6d4;
      color: #67e8f9;
    }

    &.thunder.active {
      background: rgba(234, 179, 8, 0.3);
      border-color: #eab308;
      color: #fde047;
    }

    &.anubis.active {
      background: color-mix(in srgb, var(--engine-anubis-color) 30%, transparent);
      border-color: var(--engine-anubis-color);
      color: color-mix(in srgb, var(--engine-anubis-color) 60%, white);
    }
  }
</style>
