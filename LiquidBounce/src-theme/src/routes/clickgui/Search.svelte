<script lang="ts">
    import type {ConfigurableSetting, Module} from "../../integration/types";
    import {getModuleSettings, setModuleEnabled} from "../../integration/rest";
    import {isTextEntry} from "../../util/utils";
    import {listen} from "../../integration/ws";
    import type {ClickGuiValueChangeEvent, KeyboardKeyEvent, ModuleToggleEvent} from "../../integration/events";
    import {
        antiCheatPanelOpen,
        configsPanelOpen,
        enabledOnly,
        engineFilter as activeEngineFilter,
        hasIndexedModuleSettings,
        highlightModuleName,
        indexModuleSettingsBatch,
        interconnectFamilyMap,
        jumpHighlightTarget,
        os,
        setEnabledOnly,
        settingSearchIndex,
        shortcutsOpen,
        suppressTabSwitch,
        triggerJumpHighlight,
        updateInterconnectModuleState,
        type EngineFilter,
        type IndexedSettingEntry,
        matchesEngineFilter
    } from "./clickgui_store";
    import {onDestroy, onMount} from "svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../theme/theme_config";
    import {isClickGuiScreen} from "../../util/utils";
    import {setItem} from "../../integration/persistent_storage";
    import EngineBadge from "./EngineBadge.svelte";

    export let modules: Module[];

    let resultElements: HTMLElement[] = [];
    let searchContainerElement: HTMLElement;
    let autoFocus: boolean = true;
    let searchInputElement: HTMLElement;
    let query: string = "";
    let filteredModules: Module[] = [];
    let searchResults: SearchResultItem[] = [];
    let selectedIndex = 0;
    let hasFocus = false;
    let destroyed = false;
    let lazyIndexTimer: ReturnType<typeof setTimeout> | undefined;
    const inFlightSettingIndex = new Set<string>();
    const attemptedSettingIndex = new Set<string>();
    let lastLazyKey = "";
    let lastJumpId = "";
    let lastJumpTime = 0;

    type SearchableModule = {
        raw: Module;
        cleanCategory: string;
        lowerCategory: string;
        cleanName: string;
        lowerName: string;
        compactName: string;
        lowerAliases: string[];
        lowerDescription: string;
    };

    type ModuleSearchResult = {
        kind: "module";
        id: string;
        module: Module;
        categoryLabel: string;
        moduleLabel: string;
        rank: number;
    };

    type SettingSearchResult = {
        kind: "setting";
        id: string;
        module: Module;
        entry: IndexedSettingEntry;
        categoryLabel: string;
        moduleLabel: string;
        settingLabel: string;
        rank: number;
    };

    type SearchResultItem = ModuleSearchResult | SettingSearchResult;

    function stripEngineSuffix(label: string): string {
        return label.replace(/ - (Meteor|Wurst)$/i, "");
    }

    function formatDisplayLabel(label: string, spaced: boolean): string {
        if (!label) return "";
        if (!spaced) return label;
        try {
            return convertToSpacedString(label);
        } catch {
            return label;
        }
    }

    // Cache lowercase names/aliases to avoid repeated toLowerCase() per keystroke.
    let searchableModules: SearchableModule[] = [];
    $: searchableModules = modules.map(m => {
        const cleanName = stripEngineSuffix(m.name);
        const cleanCategory = stripEngineSuffix(m.category ?? "");
        return {
            raw: m,
            cleanCategory,
            lowerCategory: cleanCategory.toLowerCase(),
            cleanName,
            lowerName: m.name.toLowerCase(),
            // Spaces stripped like the query, so "auto tool" finds Meteor's "Auto Tool"
            compactName: cleanName.toLowerCase().replaceAll(" ", ""),
            lowerAliases: m.aliases.map(a => a.toLowerCase().replaceAll(" ", "")),
            lowerDescription: (m.description ?? "").toLowerCase(),
        };
    });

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

    function matchSettingRank(
        module: SearchableModule,
        entry: IndexedSettingEntry,
        compactQuery: string,
        phraseQuery: string,
        tokens: string[],
    ): number {
        if (!compactQuery || phraseQuery.length < 2) return -1;
        if (tokens.length >= 2) {
            const combined = `${module.lowerCategory} ${module.cleanName.toLowerCase()} ${entry.lowerLabel} ${entry.lowerDescription}`;
            const allMatch = tokens.every(t => combined.includes(t));
            const hitsSetting = tokens.some(t => entry.lowerLabel.includes(t) || entry.compactLabel.includes(t));
            if (allMatch && hitsSetting) return 9;
        }
        if (entry.compactLabel.startsWith(compactQuery)) return 10;
        if (entry.compactLabel.includes(compactQuery)) return 11;
        if (entry.lowerLabel.includes(phraseQuery)) return 12;
        if (phraseQuery.length >= 3 && entry.lowerDescription.includes(phraseQuery)) return 13;
        return -1;
    }

    $: if ($antiCheatPanelOpen || $shortcutsOpen) {
        hasFocus = false;
        searchInputElement?.blur();
    }

    $: if ($configsPanelOpen) {
        hasFocus = false;
        searchInputElement?.blur();
    }

    function clearSearchResults() {
        clearTimeout(lazyIndexTimer);
        filteredModules = [];
        searchResults = [];
        selectedIndex = 0;
    }

    $: {
        const currentQuery = query;
        const moduleCount = searchableModules.length;
        void $settingSearchIndex;
        void $spaceSeperatedNames;
        if (currentQuery && moduleCount > 0) {
            const lazyKey = `${currentQuery}::${moduleCount}`;
            const shouldScheduleLazy = lazyKey !== lastLazyKey;
            lastLazyKey = lazyKey;
            filterModules(false, shouldScheduleLazy);
        } else if (!currentQuery) {
            lastLazyKey = "";
            clearSearchResults();
        }
    }

    function ensureTargetVisible(mod: Module) {
        if (!matchesEngineFilter(mod.engine, $activeEngineFilter)) {
            $activeEngineFilter = "all";
            void setItem("clickgui.engineFilter", "all");
        }
        if ($enabledOnly && !mod.enabled) {
            void setEnabledOnly(false);
        }
    }

    function highlight(name: string, settingName?: string, settingPath?: string[]) {
        const mod = modules.find(m => m.name === name);
        if (mod) {
            ensureTargetVisible(mod);
        }
        triggerJumpHighlight(name, settingName, settingPath);
    }

    function jumpToResult(item: SearchResultItem | undefined, closeSearch = true) {
        if (!item) return;
        const now = Date.now();
        if (item.id === lastJumpId && now - lastJumpTime < 120) {
            return;
        }
        lastJumpId = item.id;
        lastJumpTime = now;

        if (item.kind === "setting") {
            highlight(item.module.name, item.entry.settingName, item.entry.settingPath);
        } else {
            highlight(item.module.name);
        }

        if (closeSearch) {
            query = "";
            filteredModules = [];
            searchResults = [];
            selectedIndex = 0;
            hasFocus = false;
            searchInputElement?.blur();
        }
    }

    async function selectResult(item: SearchResultItem | undefined) {
        if (!item) return;
        if (item.kind === "setting") {
            jumpToResult(item, true);
            return;
        }
        await toggleModule(item.module.name, !item.module.enabled);
        jumpToResult(item, false);
    }

    function reset() {
        lastLazyKey = "";
        clearSearchResults();
        query = "";
        $highlightModuleName = null;
        $jumpHighlightTarget = null;
    }

    function scheduleLazySettingIndex(
        candidates: Module[],
        engineFilter: EngineFilter,
        pureQuery: string,
    ) {
        clearTimeout(lazyIndexTimer);
        if (pureQuery.length < 2) return;

        lazyIndexTimer = setTimeout(async () => {
            if (destroyed || !query) return;
            const toFetch: Module[] = [];
            const queued = new Set<string>();

            const enqueue = (mod: Module, limit: number) => {
                if (toFetch.length >= limit) return;
                if (
                    queued.has(mod.name) ||
                    hasIndexedModuleSettings(mod.name) ||
                    inFlightSettingIndex.has(mod.name) ||
                    attemptedSettingIndex.has(mod.name)
                ) {
                    return;
                }
                if (mod.hasSettings === false) return;
                queued.add(mod.name);
                toFetch.push(mod);
            };

            for (const mod of candidates) {
                enqueue(mod, 6);
            }
            for (const mod of modules) {
                if (toFetch.length >= 10) break;
                if (mod.enabled && matchesEngineFilter(mod.engine, engineFilter)) {
                    enqueue(mod, 10);
                }
            }

            if (toFetch.length === 0) return;

            const chunkSize = 4;
            for (let i = 0; i < toFetch.length; i += chunkSize) {
                if (destroyed || !query) return;
                const chunk = toFetch.slice(i, i + chunkSize);
                const resolved: Array<{
                    moduleName: string;
                    category: string;
                    engine: Module["engine"];
                    configurable: ConfigurableSetting | undefined;
                }> = [];

                await Promise.all(chunk.map(async (mod) => {
                    inFlightSettingIndex.add(mod.name);
                    attemptedSettingIndex.add(mod.name);
                    try {
                        const configurable = await getModuleSettings(mod.name);
                        resolved.push({
                            moduleName: mod.name,
                            category: mod.category,
                            engine: mod.engine,
                            configurable,
                        });
                    } catch {
                        // Do not retry failed modules within this session
                    } finally {
                        inFlightSettingIndex.delete(mod.name);
                    }
                }));

                if (!destroyed && resolved.length > 0) {
                    indexModuleSettingsBatch(resolved);
                }
            }
        }, 120);
    }

    function filterModules(resetIndex: boolean, shouldScheduleLazy = true) {
        if (!query) {
            clearSearchResults();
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
        const tokens = pureQuery.split(/\s+/).filter(Boolean);
        const spaced = $spaceSeperatedNames;

        const enginePool = searchableModules.filter(({ raw }) => matchesEngineFilter(raw.engine, engineFilter));

        const matchedModuleItems: ModuleSearchResult[] = enginePool
            .map(module => ({ module, rank: matchRank(module, matchQuery, pureQuery) }))
            .filter(({ rank }) => rank >= 0)
            .sort((a, b) => a.rank - b.rank || a.module.compactName.localeCompare(b.module.compactName))
            .map(({ module, rank }) => ({
                kind: "module",
                id: `mod:${module.raw.name}`,
                module: module.raw,
                categoryLabel: formatDisplayLabel(module.cleanCategory || "General", spaced),
                moduleLabel: formatDisplayLabel(module.cleanName, spaced),
                rank,
            }));

        filteredModules = matchedModuleItems.map(item => item.module);

        const settingIndexMap = $settingSearchIndex;
        const matchedSettingItems: SettingSearchResult[] = [];
        if (pureQuery.length >= 2) {
            for (const searchable of enginePool) {
                const entries = settingIndexMap.get(searchable.raw.name);
                if (!entries || entries.length === 0) continue;
                for (const entry of entries) {
                    const rank = matchSettingRank(searchable, entry, matchQuery, pureQuery, tokens);
                    if (rank < 0) continue;
                    matchedSettingItems.push({
                        kind: "setting",
                        id: `set:${searchable.raw.name}::${entry.settingPath.join(">")}`,
                        module: searchable.raw,
                        entry,
                        categoryLabel: formatDisplayLabel(searchable.cleanCategory || "General", spaced),
                        moduleLabel: formatDisplayLabel(searchable.cleanName, spaced),
                        settingLabel: entry.settingPath.map(seg => formatDisplayLabel(seg, spaced)).join(" › "),
                        rank,
                    });
                }
            }
            matchedSettingItems.sort((a, b) =>
                a.rank - b.rank ||
                a.moduleLabel.localeCompare(b.moduleLabel) ||
                a.settingLabel.localeCompare(b.settingLabel)
            );
        }

        const prioritizedSettings = matchedSettingItems.filter(item => item.rank === 9).slice(0, 12);
        const regularSettings = matchedSettingItems.filter(item => item.rank > 9).slice(0, 24);
        searchResults = [...prioritizedSettings, ...matchedModuleItems, ...regularSettings];

        if (selectedIndex >= searchResults.length) {
            selectedIndex = Math.max(0, searchResults.length - 1);
        }

        // Lazily index top matched modules (including first-token hits for "module setting" queries)
        if (shouldScheduleLazy && pureQuery.length >= 2) {
            let lazyCandidates = filteredModules.slice(0, 6);
            if (lazyCandidates.length === 0 && tokens.length >= 2) {
                const firstToken = tokens[0];
                lazyCandidates = enginePool
                    .map(module => ({ module, rank: matchRank(module, firstToken, firstToken) }))
                    .filter(({ rank }) => rank >= 0)
                    .sort((a, b) => a.rank - b.rank || a.module.compactName.localeCompare(b.module.compactName))
                    .slice(0, 6)
                    .map(({ module }) => module.raw);
            }
            scheduleLazySettingIndex(lazyCandidates, engineFilter, pureQuery);
        }
    }

    function canFocusSearchShortcut(): boolean {
        const active = document.activeElement;
        return active === searchInputElement || !isTextEntry(active);
    }

    function focusSearch() {
        hasFocus = true;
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
        if ($antiCheatPanelOpen || $shortcutsOpen || $configsPanelOpen || !isClickGuiScreen(e.screen) || !isShown()) {
            return;
        }

        if (e.action === 1) {
            if (e.key === "key.keyboard.slash") {
                if (!isTextEntry(document.activeElement)) {
                    focusSearch();
                    return;
                }
            } else if (
                e.key === "key.keyboard.f" &&
                (e.mods & 2 || e.mods & 8) &&
                !(e.mods & 4) &&
                canFocusSearchShortcut()
            ) {
                focusSearch();
                return;
            }
        }

        // Result navigation (arrows, Enter, Tab) only while the search field itself has focus
        if (searchResults.length === 0 || e.action === 0 || document.activeElement !== searchInputElement) {
            return;
        }

        switch (e.key) {
            case "key.keyboard.down":
                selectedIndex = (selectedIndex + 1) % searchResults.length;
                break;
            case "key.keyboard.up":
                selectedIndex =
                    (selectedIndex - 1 + searchResults.length) %
                    searchResults.length;
                break;
            case "key.keyboard.enter":
                await selectResult(searchResults[selectedIndex]);
                break;
            case "key.keyboard.tab":
                suppressTabSwitch(250);
                jumpToResult(searchResults[selectedIndex], true);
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
            if (searchResults.length > 0) {
                e.preventDefault();
                e.stopPropagation();
                suppressTabSwitch(250);
                jumpToResult(searchResults[selectedIndex], true);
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
            filterModules(false, false);
        }
        try {
            const actual = await setModuleEnabled(name, enabled);
            if (mod && actual !== enabled) {
                mod.enabled = actual;
                filterModules(false, false);
            }
            updateInterconnectModuleState(name, actual);
        } catch (e) {
            if (mod) {
                mod.enabled = !enabled;
                filterModules(false, false);
            }
            console.error("Failed to toggle module", e);
        }
    }

    function setFilterPrefix(prefix: string) {
        selectedIndex = 0;
        if (query?.trim().toLowerCase().startsWith(prefix.toLowerCase())) {
            query = "";
        } else {
            query = `${prefix} `;
        }
        if (searchInputElement) {
            searchInputElement.focus();
        }
    }

    function handleWindowClick(e: MouseEvent) {
        if (!searchContainerElement?.contains(e.target as Node)) {
            hasFocus = false;
            if (!query) {
                clearSearchResults();
            }
        }
    }

    function handleMouseOut() {
        hasFocus = false;
    }

    function handleWindowKeyDown(e: KeyboardEvent) {
        if ($antiCheatPanelOpen || $shortcutsOpen || $configsPanelOpen || !isShown()) return;
        const isSlash = e.key === "/";
        const isCtrlF = (e.ctrlKey || e.metaKey) && !e.altKey && e.key.toLowerCase() === "f";

        if (isCtrlF) {
            if (!canFocusSearchShortcut()) {
                return;
            }
            e.preventDefault();
            e.stopPropagation();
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
        try {
            const clickGuiSettings = await getModuleSettings("ClickGUI");
            if (destroyed) return;
            applyValues(clickGuiSettings);

            if (autoFocus && !$antiCheatPanelOpen && !$shortcutsOpen && !$configsPanelOpen) {
                searchInputElement?.focus();
            }
        } catch {
            // Ignore transient fetch errors during mount
        }
    });

    onDestroy(() => {
        destroyed = true;
        clearTimeout(lazyIndexTimer);
    });

    listen("moduleToggle", (e: ModuleToggleEvent) => {
        const mod = modules.find((m) => m.name === e.moduleName);
        if (!mod) {
            return;
        }
        mod.enabled = e.enabled;

        // Refilter modules to update enabled state
        if (query) {
            filterModules(false, false);
        }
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
            if (!$antiCheatPanelOpen && !$shortcutsOpen && !$configsPanelOpen) hasFocus = true;
        }}
        on:mouseleave={handleMouseOut}
>
    <div class="search-input-wrapper">
        <input
                type="text"
                class="search-input"
                placeholder="Search modules & settings…"
                spellcheck="false"
                bind:value={query}
                bind:this={searchInputElement}
                on:input={() => { selectedIndex = 0; }}
                on:keydown={handleBrowserKeyDown}
        />
        {#if query}
            <button
                    type="button"
                    class="search-clear-btn"
                    title="Clear search (Esc)"
                    on:click={() => { reset(); searchInputElement?.focus(); }}
            >×</button>
        {:else}
            <kbd class="search-shortcut-hint" aria-hidden="true">{$os === "macos" ? "⌘F" : "Ctrl+F"}</kbd>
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
            {#if searchResults.length > 0}
                {#each searchResults as item, index (item.id)}
                    {@const fam = $interconnectFamilyMap.get(item.module.name.toLowerCase())}
                    <!-- svelte-ignore a11y-click-events-have-key-events -->
                    <!-- svelte-ignore a11y-no-static-element-interactions -->
                    <div
                            class="result"
                            class:enabled={item.module.enabled}
                            class:setting-result={item.kind === "setting"}
                            on:click={() => selectResult(item)}
                            on:contextmenu|preventDefault={() => jumpToResult(item, true)}
                            class:selected={selectedIndex === index}
                            bind:this={resultElements[index]}
                    >
                        <div class="result-main">
                            <div class="module-name">
                                <EngineBadge engine={item.module.engine}/>
                                {#if item.kind === "setting"}
                                    <span class="search-setting-badge">SETTING</span>
                                {:else if item.module.isSmart}
                                    <span class="search-smart-badge" title="Dynamically managed by SmartUtility / SmartVisuals">SMART</span>
                                {/if}
                                <span class="result-breadcrumb">
                                    <span class="crumb crumb-category">{item.categoryLabel}</span>
                                    <span class="crumb-sep" aria-hidden="true">›</span>
                                    <span class="crumb crumb-module">{item.moduleLabel}</span>
                                    {#if item.kind === "setting"}
                                        <span class="crumb-sep" aria-hidden="true">›</span>
                                        <span class="crumb crumb-setting">{item.settingLabel}</span>
                                    {/if}
                                </span>
                                {#if item.kind === "module" && fam}
                                    <span
                                            class="search-interconnect-badge"
                                            class:multi-active={fam.multiDeploy && fam.activeCount > 1}
                                            title="Interconnected family: {fam.displayName} ({fam.activeCount}/{fam.members.length} engines active)"
                                    >
                                        LINK {fam.activeCount}/{fam.members.length}
                                    </span>
                                {/if}
                            </div>
                            {#if item.kind === "module" && item.module.aliases.length > 0}
                                <div class="aliases">
                                    (aka {item.module.aliases.map(alias => formatDisplayLabel(alias, $spaceSeperatedNames)).join(", ")})
                                </div>
                            {/if}
                        </div>
                        <button
                                type="button"
                                class="result-jump-btn"
                                title={item.kind === "setting" ? "Jump to setting" : "Locate in panel (Tab / Right-click)"}
                                on:click|stopPropagation={() => jumpToResult(item, true)}
                        >
                            {item.kind === "setting" ? "Jump ↗" : "Locate"}
                        </button>
                    </div>
                {/each}
            {:else}
                <div class="placeholder">No modules or settings found</div>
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
    width: 648px;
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
      font-size: 13.5px;
      padding: 8px 10px;
      border-radius: 7px;
      transition: all 0.2s cubic-bezier(0.16, 1, 0.3, 1);
      cursor: pointer;
      display: grid;
      grid-template-columns: 1fr max-content;
      align-items: center;
      gap: 10px;

      &:hover {
        background-color: rgba(255, 255, 255, 0.06);
        transform: translateX(3px);
      }

      &.selected {
        background-color: color-mix(in srgb, var(--accent-color) 18%, transparent);
        box-shadow: inset 2px 0 0 var(--accent-color);
        padding-left: 12px;
      }

      .result-main {
        min-width: 0;
        display: flex;
        flex-direction: column;
        gap: 2px;
      }

      .module-name {
        color: var(--clickgui-text-dimmed-color);
        transition: ease color 0.2s;
        display: flex;
        align-items: center;
        gap: 6px;
        min-width: 0;
      }

      .result-breadcrumb {
        display: inline-flex;
        align-items: center;
        gap: 5px;
        min-width: 0;
        overflow: hidden;
        white-space: nowrap;
        flex: 1 1 auto;
        mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 16px), transparent 100%);
        -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 16px), transparent 100%);
      }

      .crumb-category {
        font-size: 11px;
        font-weight: 600;
        color: color-mix(in srgb, var(--clickgui-text-dimmed-color) 82%, transparent);
        flex-shrink: 0;
      }

      .crumb-sep {
        font-size: 12px;
        color: color-mix(in srgb, var(--accent-color) 68%, rgba(255, 255, 255, 0.25));
        flex-shrink: 0;
      }

      .crumb-module {
        font-weight: 600;
        color: inherit;
        flex-shrink: 0;
      }

      .crumb-setting {
        font-weight: 600;
        color: color-mix(in srgb, var(--accent-color) 42%, #f8f4ff);
      }

      .search-setting-badge {
        font-size: 8px;
        font-weight: 800;
        letter-spacing: 0.4px;
        padding: 1px 5px;
        border-radius: 3px;
        line-height: 1.3;
        flex-shrink: 0;
        background: color-mix(in srgb, var(--accent-color) 24%, transparent);
        border: 1px solid color-mix(in srgb, var(--accent-color) 65%, transparent);
        color: color-mix(in srgb, var(--accent-color) 35%, #f8f4ff);
      }

      .search-interconnect-badge {
        font-size: 8px;
        font-weight: 700;
        padding: 1px 4px;
        border-radius: 3px;
        margin-left: 4px;
        flex-shrink: 0;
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
        line-height: 1.2;
        flex-shrink: 0;
        background: rgba(0, 229, 255, 0.22);
        border: 1px solid rgba(0, 229, 255, 0.7);
        color: #00e5ff;
      }

      &.enabled {
        .module-name {
          color: var(--clickgui-search-enabled-color);
        }
      }

      &.setting-result {
        .crumb-module {
          color: var(--clickgui-text-dimmed-color);
          font-weight: 500;
        }
      }

      .aliases {
        color: var(--clickgui-search-alias-color);
        font-size: 11px;
        margin-left: 4px;
        white-space: nowrap;
        overflow: hidden;
        text-overflow: ellipsis;
      }

      .result-jump-btn {
        all: unset;
        font-size: 10.5px;
        font-weight: 600;
        padding: 3px 8px;
        border-radius: 5px;
        color: var(--clickgui-search-hint-color);
        border: 1px solid transparent;
        opacity: 0;
        transition: opacity 0.16s ease, color 0.16s ease, background-color 0.16s ease, border-color 0.16s ease;
        cursor: pointer;

        &:hover {
          color: #f8f4ff;
          background-color: color-mix(in srgb, var(--accent-color) 28%, transparent);
          border-color: color-mix(in srgb, var(--accent-color) 65%, transparent);
        }
      }

      &:hover,
      &.selected {
        color: var(--clickgui-text-color);

        .result-jump-btn {
          opacity: 1;
          color: color-mix(in srgb, var(--accent-color) 35%, #f8f4ff);
          border-color: color-mix(in srgb, var(--accent-color) 38%, transparent);
          background-color: color-mix(in srgb, var(--accent-color) 14%, transparent);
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

  .search-shortcut-hint {
    font-family: var(--font-mono, monospace);
    font-size: 9.5px;
    font-weight: 600;
    letter-spacing: 0.03em;
    color: color-mix(in srgb, var(--clickgui-text-dimmed-color) 70%, transparent);
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--glass-border-color);
    border-radius: 4px;
    padding: 2px 5px;
    margin-right: 8px;
    flex-shrink: 0;
    user-select: none;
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
