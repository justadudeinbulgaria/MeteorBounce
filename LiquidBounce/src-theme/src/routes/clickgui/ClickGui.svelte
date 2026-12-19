<script lang="ts">
    import type {GroupedModules, Module} from "../../integration/types";
    import Panel from "./Panel.svelte";
    import Search from "./Search.svelte";
    import Description from "./Description.svelte";
    import {fade, fly} from "svelte/transition";
    import {onDestroy, onMount} from "svelte";
    import {getCategories, getModules, setModuleEnabled} from "../../integration/rest";
    import {setItem} from "../../integration/persistent_storage";
    import {groupByCategory} from "../../integration/util";
    import {
        antiCheatPanelOpen,
        autoConfigPanelOpen,
        categoryEngine,
        configsPanelOpen,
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
        showGrid,
        simpleView,
        updateInterconnectModuleState
    } from "./clickgui_store";
    import {filterModulesForSimpleView} from "../../integration/autoconfig";
    import {listen} from "../../integration/ws";
    import type {ModuleToggleEvent} from "../../integration/events";
    import {isTextEntry, nothingFocused} from "../../util/utils";

    /** A star, for the Favourites panel's header */
    const FAVOURITES_ICON = "data:image/svg+xml;utf8," + encodeURIComponent(
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="white"><path d="M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8L12 17.8 5.8 21l1.2-6.8-5-4.9 6.9-1z"/></svg>'
    );
    import ScaledClickGuiContent from "./ScaledClickGuiContent.svelte";
    import PanelToolbar from "./PanelToolbar.svelte";
    import ConflictBanner from "./ConflictBanner.svelte";
    import ShortcutHelp from "./ShortcutHelp.svelte";
    import AntiCheatPanel from "./AntiCheatPanel.svelte";
    import AutoConfigPanel from "./AutoConfigPanel.svelte";
    import ConfigsPopover, {
        ACTIVE_PRESET_STORAGE_KEY,
        CONFIG_PRESETS_STORAGE_KEY,
        type ConfigPreset,
        computeModuleToggleDiff,
        createPresetSnapshot,
        loadStoredActivePresetId,
        loadStoredPresets,
        tryExecuteLocalConfigCommand
    } from "./ConfigsPopover.svelte";
    import EspPreviewCard from "./EspPreviewCard.svelte";
    import {trackUiTask} from "../../components/lester_activity_store";

    let modules = $state<Module[]>([]);
    let modulesLoaded = $state(false);
    let icons = $state<Record<string, string>>({});
    let clickGuiEl = $state<HTMLDivElement | null>(null);
    let espPreviewOpen = $state(false);
    let configPresets = $state<ConfigPreset[]>(loadStoredPresets());
    let activePresetId = $state<string | null>(loadStoredActivePresetId());
    let configBusy = $state(false);
    let configSavedFlash = $state(false);
    let quicksaveToast = $state<{ text: string; tone: "ok" | "error" } | null>(null);
    let toastTimer: ReturnType<typeof setTimeout> | null = null;
    let flashTimer: ReturnType<typeof setTimeout> | null = null;
    let destroyed = false;

    let activePreset = $derived(configPresets.find(p => p.id === activePresetId) ?? null);

    $effect(() => {
        if ($shortcutsOpen || $antiCheatPanelOpen || $autoConfigPanelOpen) {
            $configsPanelOpen = false;
        }
    });

    function isClickGuiVisible(): boolean {
        return (clickGuiEl?.getClientRects().length ?? 0) > 0;
    }

    function showQuickToast(text: string, tone: "ok" | "error" = "ok") {
        if (destroyed) return;
        quicksaveToast = {text, tone};
        if (toastTimer !== null) clearTimeout(toastTimer);
        toastTimer = setTimeout(() => {
            if (!destroyed) quicksaveToast = null;
        }, 2400);
    }

    function triggerSavedFlash() {
        if (destroyed) return;
        configSavedFlash = true;
        if (flashTimer !== null) clearTimeout(flashTimer);
        flashTimer = setTimeout(() => {
            if (!destroyed) configSavedFlash = false;
        }, 1200);
    }

    async function persistConfigState(nextPresets: ConfigPreset[], nextActiveId: string | null): Promise<boolean> {
        configPresets = nextPresets;
        activePresetId = nextActiveId;
        const serialized = JSON.stringify(nextPresets);
        let stored = false;
        try {
            localStorage.setItem(CONFIG_PRESETS_STORAGE_KEY, serialized);
            localStorage.setItem(ACTIVE_PRESET_STORAGE_KEY, nextActiveId ?? "");
            stored = true;
        } catch {
            // Storage quota or unavailable
        }
        try {
            await setItem(CONFIG_PRESETS_STORAGE_KEY, serialized);
            await setItem(ACTIVE_PRESET_STORAGE_KEY, nextActiveId ?? "");
            stored = true;
        } catch {
            // Persistent storage sync is best-effort
        }
        return stored;
    }

    async function applyTargetModules(targetEnabledNames: string[]): Promise<{ applied: number; failed: string[] }> {
        const changes = computeModuleToggleDiff(modules, targetEnabledNames);
        let applied = 0;
        const failed: string[] = [];
        for (const change of changes) {
            try {
                const actual = await setModuleEnabled(change.name, change.enabled);
                const found = modules.find(m => m.name === change.name);
                if (found) found.enabled = actual;
                updateInterconnectModuleState(change.name, actual);
                applied++;
            } catch {
                failed.push(change.name);
            }
        }
        return {applied, failed};
    }

    function toggleConfigsPopover() {
        const next = !$configsPanelOpen;
        if (next) {
            $shortcutsOpen = false;
            $antiCheatPanelOpen = false;
            $autoConfigPanelOpen = false;
        }
        $configsPanelOpen = next;
    }

    async function refreshModulesAfterAutoConfig() {
        if (destroyed) return;
        const latest = await getModules();
        if (!destroyed) {
            modules = latest;
            rememberEngines(latest);
        }
    }

    async function handleSavePreset(name: string, syncLocalConfig: boolean): Promise<{ ok: boolean; error?: string }> {
        if (configBusy || destroyed) return {ok: false, error: "Config action already in progress."};
        if (!modulesLoaded || modules.length === 0) {
            return {ok: false, error: "Waiting for modules to load before saving."};
        }
        configBusy = true;
        try {
            return await trackUiTask(`SAVING ${name}`, async () => {
                const preset = createPresetSnapshot(name, modules, {
                    syncedLocalConfig: false,
                    existingPresets: configPresets,
                });
                if (syncLocalConfig) {
                    preset.syncedLocalConfig = await tryExecuteLocalConfigCommand("save", preset.slug);
                }
                const stored = await persistConfigState([preset, ...configPresets], preset.id);
                if (!stored) {
                    return {ok: false, error: "Unable to save preset to local storage."};
                }
                triggerSavedFlash();
                return {ok: true};
            }, "PRESET SAVED");
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    async function handleOverwritePreset(preset: ConfigPreset, syncLocalConfig: boolean): Promise<{ ok: boolean; error?: string }> {
        if (configBusy || destroyed) return {ok: false, error: "Config action already in progress."};
        if (!modulesLoaded || modules.length === 0) {
            return {ok: false, error: "Waiting for modules to load before overwriting."};
        }
        configBusy = true;
        try {
            const updated = createPresetSnapshot(preset.name, modules, {
                id: preset.id,
                createdAt: preset.createdAt,
                syncedLocalConfig: preset.syncedLocalConfig,
                slugOverride: preset.slug,
                existingPresets: configPresets,
            });
            if (syncLocalConfig) {
                const synced = await tryExecuteLocalConfigCommand("save", updated.slug);
                updated.syncedLocalConfig = synced || preset.syncedLocalConfig;
            }
            const nextList = configPresets.map(p => p.id === preset.id ? updated : p);
            const stored = await persistConfigState(nextList, updated.id);
            if (!stored) {
                return {ok: false, error: "Unable to persist overwritten preset."};
            }
            triggerSavedFlash();
            return {ok: true};
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    async function handleLoadPreset(preset: ConfigPreset): Promise<{ ok: boolean; error?: string }> {
        if (configBusy || destroyed) return {ok: false, error: "Config action already in progress."};
        configBusy = true;
        try {
            return await trackUiTask(`LOADING ${preset.name}`, async () => {
                if (preset.syncedLocalConfig) {
                    const loadedFromDisk = await tryExecuteLocalConfigCommand("load", preset.slug);
                    if (loadedFromDisk && !destroyed) {
                        try {
                            modules = await getModules();
                            modulesLoaded = modules.length > 0;
                            rememberEngines(modules);
                        } catch {
                            // Fall through to diff reconciliation
                        }
                    }
                }
                const {failed} = await applyTargetModules(preset.enabledModules);
                await persistConfigState(configPresets, preset.id);
                if (failed.length > 0) {
                    return {ok: false, error: `Loaded "${preset.name}", but ${failed.length} module(s) could not be toggled.`};
                }
                return {ok: true};
            }, "PRESET LOADED");
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    async function handleDeletePreset(preset: ConfigPreset) {
        if (configBusy || destroyed) return;
        configBusy = true;
        try {
            const nextList = configPresets.filter(p => p.id !== preset.id);
            const nextActive = activePresetId === preset.id ? null : activePresetId;
            await persistConfigState(nextList, nextActive);
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    async function handleImportPreset(
        name: string,
        enabledModules: string[],
        loadImmediately: boolean,
        syncLocalConfig: boolean
    ): Promise<{ ok: boolean; error?: string }> {
        if (configBusy || destroyed) return {ok: false, error: "Config action already in progress."};
        configBusy = true;
        try {
            const imported = createPresetSnapshot(name, modules, {
                enabledModulesOverride: enabledModules,
                syncedLocalConfig: false,
                existingPresets: configPresets,
            });
            let failedCount = 0;
            if (loadImmediately) {
                const {failed} = await applyTargetModules(imported.enabledModules);
                failedCount = failed.length;
                if (syncLocalConfig) {
                    imported.syncedLocalConfig = await tryExecuteLocalConfigCommand("save", imported.slug);
                }
            }
            const nextActive = loadImmediately ? imported.id : (activePresetId ?? imported.id);
            const stored = await persistConfigState([imported, ...configPresets], nextActive);
            if (!stored) {
                return {ok: false, error: "Unable to save imported preset to storage."};
            }
            triggerSavedFlash();
            if (failedCount > 0) {
                return {ok: false, error: `Imported "${imported.name}", but ${failedCount} module(s) failed to toggle.`};
            }
            return {ok: true};
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    async function handleQuickSave() {
        if (configBusy || destroyed) return;
        if (!modulesLoaded || modules.length === 0) {
            showQuickToast("Waiting for modules to load before quicksaving", "error");
            return;
        }
        configBusy = true;
        try {
            await trackUiTask("QUICKSAVING", async () => {
                const existing = activePreset ?? configPresets.find(p => p.slug === "quicksave") ?? null;
                let saved: ConfigPreset;
                let nextList: ConfigPreset[];
                if (existing) {
                    saved = createPresetSnapshot(existing.name, modules, {
                        id: existing.id,
                        createdAt: existing.createdAt,
                        syncedLocalConfig: existing.syncedLocalConfig,
                        slugOverride: existing.slug,
                        existingPresets: configPresets,
                    });
                    const synced = await tryExecuteLocalConfigCommand("save", saved.slug);
                    saved.syncedLocalConfig = synced || existing.syncedLocalConfig;
                    nextList = configPresets.map(p => p.id === existing.id ? saved : p);
                } else {
                    saved = createPresetSnapshot("QuickSave", modules, {
                        syncedLocalConfig: false,
                        existingPresets: configPresets,
                    });
                    saved.syncedLocalConfig = await tryExecuteLocalConfigCommand("save", saved.slug);
                    nextList = [saved, ...configPresets];
                }
                const stored = await persistConfigState(nextList, saved.id);
                if (!stored) {
                    showQuickToast("Quicksave failed: local storage unavailable", "error");
                    return;
                }
                triggerSavedFlash();
                showQuickToast(`Quicksaved "${saved.name}" (${saved.enabledModules.length} modules)`, "ok");
            }, "QUICKSAVED");
        } finally {
            if (!destroyed) configBusy = false;
        }
    }

    function handlePreviewModuleToggled(name: string, enabled: boolean) {
        const mod = modules.find(m => m.name === name);
        if (mod && mod.enabled !== enabled) {
            mod.enabled = enabled;
        }
        updateInterconnectModuleState(name, enabled);
    }

    /** Ctrl/Cmd+S quicksaves active config; ↓ with nothing focused steps into the first open panel */
    function handleWindowKeyDown(e: KeyboardEvent) {
        const isSaveShortcut = (e.ctrlKey || e.metaKey) && !e.altKey && e.key.toLowerCase() === "s";
        if (isSaveShortcut) {
            if (!isClickGuiVisible() || isTextEntry(document.activeElement) || $shortcutsOpen || $antiCheatPanelOpen) {
                return;
            }
            e.preventDefault();
            void handleQuickSave();
            return;
        }

        if (e.key !== "ArrowDown" || !nothingFocused() || $shortcutsOpen || $antiCheatPanelOpen || $configsPanelOpen) return;
        // The ClickGUI stays mounted (hidden) behind other tabs: only a row that is on screen counts
        const row = Array.from(document.querySelectorAll<HTMLElement>(".panel .modules.expanded .module > .name"))
            .find(r => r.getClientRects().length > 0);
        if (row) {
            e.preventDefault();
            row.focus();
        }
    }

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
    let visibleModules = $derived(
        filterModulesForSimpleView(
            modules.filter(m => matchesEngineFilter(m.engine, $engineFilter) && (!$enabledOnly || m.enabled)),
            $simpleView,
            $favourites,
        )
    );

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
        destroyed = false;
        reloadFavourites();
        configPresets = loadStoredPresets();
        activePresetId = loadStoredActivePresetId();
        modules = await getModules();
        modulesLoaded = true;
        rememberEngines(modules);
        icons = Object.fromEntries(
            (await getCategories())
                .filter(category => category.icon)
                .map(category => [category.name, category.icon!])
        );
    });

    onDestroy(() => {
        destroyed = true;
        configsPanelOpen.set(false);
        autoConfigPanelOpen.set(false);
        if (toastTimer !== null) clearTimeout(toastTimer);
        if (flashTimer !== null) clearTimeout(flashTimer);
    });
</script>

<svelte:window onkeydown={handleWindowKeyDown}/>

<ScaledClickGuiContent>
    <div
            class="clickgui"
            class:grid={$showGrid}
            style="background-size: {$gridSize}px {$gridSize}px;"
            bind:this={clickGuiEl}
            transition:fade|global={{duration: 200}}
    >
        <Description/>
        <Search {modules}/>
        <PanelToolbar
                counts={engineCounts}
                activeConfigName={activePreset?.name ?? null}
                configsOpen={$configsPanelOpen}
                {configSavedFlash}
                {espPreviewOpen}
                onToggleConfigs={toggleConfigsPopover}
                onToggleEspPreview={() => { espPreviewOpen = !espPreviewOpen; }}
        />
        <ConflictBanner/>
        {#if $shortcutsOpen}
            <ShortcutHelp/>
        {/if}
        {#if $antiCheatPanelOpen}
            <AntiCheatPanel/>
        {/if}
        {#if $autoConfigPanelOpen}
            <AutoConfigPanel onStateChanged={refreshModulesAfterAutoConfig}/>
        {/if}
        {#if $configsPanelOpen}
            <ConfigsPopover
                    {modules}
                    presets={configPresets}
                    {activePresetId}
                    busy={configBusy}
                    onclose={() => { $configsPanelOpen = false; }}
                    onsave={handleSavePreset}
                    onload={handleLoadPreset}
                    onoverwrite={handleOverwritePreset}
                    ondelete={handleDeletePreset}
                    onimport={handleImportPreset}
            />
        {/if}
        {#if espPreviewOpen}
            <EspPreviewCard
                    {modules}
                    onclose={() => { espPreviewOpen = false; }}
                    onModuleToggled={handlePreviewModuleToggled}
            />
        {/if}
        {#if quicksaveToast}
            <div
                    class="quicksave-toast {quicksaveToast.tone}"
                    role="status"
                    aria-live="polite"
                    transition:fly={{y: 12, duration: 180}}
            >
                <span class="toast-dot" aria-hidden="true"></span>
                <span>{quicksaveToast.text}</span>
            </div>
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

  .quicksave-toast {
    position: fixed;
    left: 50%;
    bottom: 24px;
    transform: translateX(-50%);
    z-index: 2147483647;
    display: inline-flex;
    align-items: center;
    gap: 8px;
    padding: 8px 14px;
    border-radius: 999px;
    font-size: 12px;
    font-weight: 600;
    color: #f8f4ff;
    background: linear-gradient(155deg, rgba(24, 13, 46, 0.96), rgba(11, 6, 22, 0.98));
    border: 1px solid var(--accent-color, #8641d9);
    box-shadow:
      0 10px 30px rgba(4, 2, 12, 0.72),
      0 0 18px rgba(134, 65, 217, 0.32),
      inset 0 1px 0 var(--glass-highlight-color);
    pointer-events: none;

    &.error {
      border-color: var(--error-color, #fc4130);
      box-shadow:
        0 10px 30px rgba(4, 2, 12, 0.72),
        0 0 16px rgba(252, 65, 48, 0.28);

      .toast-dot {
        background: var(--error-color, #fc4130);
        box-shadow: 0 0 8px var(--error-color, #fc4130);
      }
    }
  }

  .toast-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--success-color, #4dac68);
    box-shadow: 0 0 8px var(--success-color, #4dac68);
  }
</style>
