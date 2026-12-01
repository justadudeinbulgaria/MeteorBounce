<script lang="ts">
    import {onMount, onDestroy, tick} from "svelte";
    import {
        getModuleSettings,
        setModuleSettings,
        setModuleEnabled,
        getInterconnectFamily,
        setFamilySyncOptions,
        type InterconnectFamily,
    } from "../../integration/rest";
    import type {ConfigurableSetting, ModuleSetting} from "../../integration/types";
    import type {ValueChangedEvent} from "../../integration/events";
    import {listen} from "../../integration/ws";
    import GenericSetting from "./setting/common/GenericSetting.svelte";
    import InterconnectHub from "./InterconnectHub.svelte";
    import {slide} from "svelte/transition";
    import {quintOut} from "svelte/easing";
    import {
        description as descriptionStore,
        highlightModuleName,
        interconnectFamilyMap,
        refreshInterconnectFamilies,
        favourites,
        settingsRefreshing,
        toggleFavourite,
        updateInterconnectModuleState
    } from "./clickgui_store";
    import {setItem} from "../../integration/persistent_storage";
    import {convertToSpacedString, spaceSeperatedNames} from "../../theme/theme_config";
    import {scaleFactor} from "./clickgui_store";
    import EngineBadge from "./EngineBadge.svelte";
    import type {ModuleEngineId} from "../../integration/types";

    export let name: string;
    export let enabled: boolean;
    export let description: string;
    export let aliases: string[];
    export let engine: ModuleEngineId;
    export let isSmart: boolean = false;
    export let hasSettings: boolean = false;
    /** Engine of the panel this row sits in; the engine pill only shows when it differs */
    export let panelEngine: string = "lb";

    let moduleNameElement: HTMLElement;
    let configurable: ConfigurableSetting;
    const path = `clickgui.${name}`;
    let expanded = false;

    $: cleanName = name.replace(" - Meteor", "").replace(" - Wurst", "");
    $: family = $interconnectFamilyMap.get(name.toLowerCase()) ?? null;
    // Every module has a keybind and a Hidden switch, so every module can be expanded
    const canExpand = true;

    onMount(async () => {
        expanded = localStorage.getItem(path) === "true";
        if (expanded) {
            await fetchModuleSettings();
        }
        if ($interconnectFamilyMap.size === 0) {
            refreshInterconnectFamilies();
        }
    });

    const unsubscribeHighlight = highlightModuleName.subscribe((m) => {
        if (name !== m) {
            return;
        }

        setTimeout(() => {
            if (!moduleNameElement) {
                return;
            }
            moduleNameElement.scrollIntoView({
                behavior: "smooth",
                block: "center",
            });
        }, 400);

        setTimeout(() => {
            if ($highlightModuleName === name) {
                highlightModuleName.set(null);
            }
        }, 3000);
    });

    onDestroy(() => {
        unsubscribeHighlight();
    });

    async function fetchModuleSettings() {
        configurable = await getModuleSettings(name);
        hasSettings = configurable?.value?.filter(v => v.name !== "Bind" && v.name !== "Hidden").length > 0;
    }

    async function refreshFamily() {
        await refreshInterconnectFamilies();
    }

    /** Keys of every value in this module's settings, to recognise its valueChanged events */
    let settingKeys = new Set<string>();
    let settingsVersion = 0;
    let settingsElement: HTMLElement;
    let refreshTimer: ReturnType<typeof setTimeout> | undefined;
    let refreshPending = false;

    function collectKeys(values: ModuleSetting[], into: Set<string>) {
        for (const value of values) {
            if (value.key) into.add(value.key);
            if (Array.isArray(value.value) && value.value.length > 0 && typeof value.value[0] === "object") {
                collectKeys(value.value as ModuleSetting[], into);
            }
        }
    }

    $: if (configurable) {
        const keys = new Set<string>();
        collectKeys(configurable.value, keys);
        settingKeys = keys;
    }

    // A setting changed elsewhere (command, autoconfig, sync): show the server's values
    listen("valueChanged", (e: ValueChangedEvent) => {
        if (!expanded || !configurable || !e.value?.key || !settingKeys.has(e.value.key)) return;
        clearTimeout(refreshTimer);
        refreshTimer = setTimeout(refreshFromServer, 150);
    });

    async function refreshFromServer() {
        // Never re-render under the user's cursor: wait until the field loses focus
        if (settingsElement?.contains(document.activeElement)) {
            refreshPending = true;
            return;
        }
        refreshPending = false;
        const latest = await getModuleSettings(name);
        if (JSON.stringify(latest) === JSON.stringify(configurable)) return;
        settingsRefreshing.set(true);
        configurable = latest;
        settingsVersion++;
        await tick();
        settingsRefreshing.set(false);
    }

    function handleSettingsFocusOut(e: FocusEvent) {
        if (refreshPending && !settingsElement.contains(e.relatedTarget as Node | null)) {
            // The field sends its last value on blur; reload after that has reached the server
            clearTimeout(refreshTimer);
            refreshTimer = setTimeout(refreshFromServer, 300);
        }
    }

    onDestroy(() => clearTimeout(refreshTimer));

    async function updateModuleSettings(changed?: ModuleSetting) {
        await setModuleSettings(name, configurable, changed);
        if (family && family.syncOptions) {
            await setFamilySyncOptions(family.id, true, true, name);
            await refreshFamily();
        }
        await fetchModuleSettings();
    }

    let toggleFailed = false;

    async function toggleModule() {
        const nextState = !enabled;
        enabled = nextState;
        try {
            enabled = await setModuleEnabled(name, nextState);
            updateInterconnectModuleState(name, enabled);
        } catch (e) {
            enabled = !nextState;
            console.error("Failed to toggle module", name, e);
            toggleFailed = true;
            setTimeout(() => toggleFailed = false, 800);
        }
    }

    function setDescription() {
        if (!moduleNameElement) return;

        const boundingRect = moduleNameElement.getBoundingClientRect();
        const y = (boundingRect.top + (moduleNameElement.clientHeight / 2)) * (2 / $scaleFactor);

        let moduleDescription = description;
        if (aliases.length > 0) {
            moduleDescription += ` (aka ${aliases.map(n => $spaceSeperatedNames ? convertToSpacedString(n) : n).join(", ")})`;
        }

        if (family) {
            moduleDescription += ` [Interconnected with ${family.members.length} engines: ${family.members.map(m => m.name).join(", ")}]`;
        }

        // The tooltip is up to 340 layout px wide plus its 20px gap: show it on the left when it does not fit
        if ((window.innerWidth - boundingRect.right) * (2 / $scaleFactor) > 360) {
            const x = boundingRect.right * (2 / $scaleFactor);
            descriptionStore.set({
                x,
                y,
                anchor: "right",
                description: moduleDescription
            });
        } else {
            const x = boundingRect.left * (2 / $scaleFactor);

            descriptionStore.set({
                x,
                y,
                anchor: "left",
                description: moduleDescription
            });
        }
    }

    /** Space/Enter toggle, ArrowRight/ArrowLeft expand/collapse, ArrowUp/ArrowDown move between rows */
    function handleRowKeyDown(e: KeyboardEvent) {
        if (e.target !== moduleNameElement) return;
        switch (e.key) {
            case " ":
            case "Enter":
                e.preventDefault();
                toggleModule();
                break;
            case "ArrowRight":
                e.preventDefault();
                if (!expanded) toggleExpanded(e);
                break;
            case "ArrowLeft":
                e.preventDefault();
                if (expanded) toggleExpanded(e);
                break;
            case "ArrowDown":
            case "ArrowUp": {
                e.preventDefault();
                const rows = Array.from(moduleNameElement.closest(".modules")?.querySelectorAll<HTMLElement>(".module > .name") ?? []);
                const next = rows[rows.indexOf(moduleNameElement) + (e.key === "ArrowDown" ? 1 : -1)];
                next?.focus();
                next?.scrollIntoView({block: "nearest"});
                break;
            }
        }
    }

    async function toggleExpanded(e: MouseEvent | KeyboardEvent) {
        e.stopPropagation();

        expanded = !expanded;
        if (expanded) {
            if (!configurable) {
                await fetchModuleSettings();
            }
        }
        await setItem(path, expanded.toString());
    }
</script>

<!-- svelte-ignore a11y-no-static-element-interactions -->
<div
        class="module"
        class:expanded
        in:slide={{ duration: 500, easing: quintOut }}
        out:slide={{ duration: 500, easing: quintOut }}
>
    <div
            class="name"
            tabindex="0"
            role="switch"
            aria-checked={enabled}
            on:keydown={handleRowKeyDown}
            on:contextmenu|preventDefault={toggleExpanded}
            on:click={toggleModule}
            on:mouseenter={setDescription}
            on:mouseleave={() => descriptionStore.set(null)}
            bind:this={moduleNameElement}
            class:enabled
            class:toggle-failed={toggleFailed}
            class:highlight={name === $highlightModuleName}
    >
        <div class="name-content">
            <span class="status-dot" aria-hidden="true"></span>
            <span class="module-title">{$spaceSeperatedNames ? convertToSpacedString(cleanName) : cleanName}</span>
            <span class="badges">
            <EngineBadge {engine} {panelEngine}/>
            {#if isSmart}
                <span class="smart-badge" title="Dynamically managed by SmartUtility / SmartVisuals">SMART</span>
            {/if}
            {#if family}
                <span
                        class="interconnect-indicator"
                        class:multi-active={family.multiDeploy && family.activeCount > 1}
                        class:has-active={family.activeCount > 0}
                        title="Interconnected family: {family.displayName} ({family.activeCount}/{family.members.length} active, multi-deploy: {family.multiDeploy ? 'ON' : 'OFF'})"
                >
                    <svg class="chain" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5"
                         stroke-linecap="round" aria-hidden="true">
                        <path d="M10 13a5 5 0 0 0 7.5.5l3-3a5 5 0 0 0-7-7l-1.7 1.7"/>
                        <path d="M14 11a5 5 0 0 0-7.5-.5l-3 3a5 5 0 0 0 7 7l1.7-1.7"/>
                    </svg>
                    <span class="count-tag">{family.activeCount}/{family.members.length}</span>
                </span>
            {/if}
            <button
                    class="favourite-toggle"
                    class:starred={$favourites.has(name)}
                    aria-label={$favourites.has(name) ? "Remove from favourites" : "Add to favourites"}
                    aria-pressed={$favourites.has(name)}
                    title={$favourites.has(name) ? "Remove from favourites" : "Add to favourites"}
                    on:click|stopPropagation={() => toggleFavourite(name)}
            >★</button>
            </span>
        </div>

        {#if canExpand}
            <button
                    class="expand-arrow"
                    aria-label="Expand settings"
                    aria-expanded={expanded}
                    on:click={toggleExpanded}
            >
                <span class="expand-arrow-icon"></span>
            </button>
        {/if}
    </div>

    {#if expanded}
        <div class="settings" transition:slide={{ duration: 250, easing: quintOut }} bind:this={settingsElement}
             on:focusout={handleSettingsFocusOut}>
            {#if family}
                <InterconnectHub moduleName={name} bind:family onFamilyUpdated={refreshFamily}/>
            {/if}

            {#if configurable}
                {#key settingsVersion}
                    {#each configurable.value as setting (setting.name)}
                        <GenericSetting {path} bind:setting on:change={() => updateModuleSettings(setting)}/>
                    {/each}
                {/key}
            {/if}
        </div>
    {/if}
</div>

<style lang="scss">
  .name:focus-visible {
    outline: 2px solid var(--accent-color);
    outline-offset: -2px;
  }

  .favourite-toggle {
    background: none;
    border: none;
    padding: 0 2px;
    margin-left: 4px;
    font-size: 12px;
    line-height: 1;
    cursor: pointer;
    color: var(--clickgui-text-dimmed-color);
    opacity: 0;
    transition: opacity 0.15s ease, color 0.15s ease;

    &.starred {
      opacity: 1;
      color: #facc15;
    }

    &:hover, &:focus-visible {
      opacity: 1;
      color: #facc15;
    }
  }

  .name:hover .favourite-toggle {
    opacity: 1;
  }

  .toggle-failed {
    animation: toggle-failed 0.8s ease;
  }

  @keyframes toggle-failed {
    0%, 100% { box-shadow: none; }
    30% { box-shadow: inset 0 0 0 2px rgba(239, 68, 68, 0.9); }
  }

  .module {
    position: relative;

    .name {
      cursor: pointer;
      transition: background-color 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                  color 0.25s cubic-bezier(0.16, 1, 0.3, 1);

      color: var(--clickgui-text-dimmed-color);
      text-align: left;
      font-size: 12px;
      font-weight: 500;
      position: relative;
      padding: 7px 10px 7px 14px;
      overflow: hidden;

      /* Sliding active accent bar */
      &::after {
        content: "";
        position: absolute;
        left: 0;
        top: 0;
        bottom: 0;
        width: 3px;
        background: var(--hud-accent-gradient, var(--clickgui-module-enabled-color));
        transform: translateX(-100%);
        opacity: 0;
        transition: transform 0.28s cubic-bezier(0.16, 1, 0.3, 1),
                    opacity 0.28s cubic-bezier(0.16, 1, 0.3, 1),
                    box-shadow 0.28s cubic-bezier(0.16, 1, 0.3, 1);
        border-radius: 0 2px 2px 0;
      }

      &.highlight::before {
        content: "";
        position: absolute;
        top: 0;
        left: 0;
        width: calc(100% - 4px);
        height: calc(100% - 4px);
        border: solid 2px var(--clickgui-module-highlight-color);
      }

      &:hover {
        background-color: var(--clickgui-module-hover-background-color);
        color: var(--clickgui-text-color);
      }

      &.enabled {
        color: var(--clickgui-module-enabled-text-color);
        font-weight: 600;
        background-color: var(--clickgui-module-enabled-background-color);
        animation: moduleTogglePulse 0.55s cubic-bezier(0.16, 1, 0.3, 1);

        &::after {
          transform: translateX(0);
          opacity: 1;
          box-shadow: 0 0 8px var(--clickgui-module-enabled-color);
        }

        .status-dot {
          background-color: var(--clickgui-module-enabled-color);
          border-color: color-mix(in srgb, var(--clickgui-module-enabled-color) 65%, white);
          box-shadow: 0 0 6px var(--clickgui-module-enabled-color);
        }
      }
    }

    .name-content {
      display: flex;
      align-items: center;
      gap: 6px;
      // Room for the expand arrow
      padding-right: 22px;
    }

    .status-dot {
      width: 5px;
      height: 5px;
      border-radius: 50%;
      flex-shrink: 0;
      border: 1px solid rgba(255, 255, 255, 0.22);
      background-color: transparent;
      transition: background-color 0.2s ease, border-color 0.2s ease, box-shadow 0.2s ease;
    }

    .badges {
      display: flex;
      align-items: center;
      gap: 4px;
      margin-left: auto;
      flex-shrink: 0;
    }

    .smart-badge {
      font-size: 8px;
      font-weight: 800;
      padding: 1px 4px;
      border-radius: 3px;
      text-transform: uppercase;
      letter-spacing: 0.4px;
      line-height: 1.2;
      flex-shrink: 0;
      background: rgba(0, 229, 255, 0.22);
      border: 1px solid rgba(0, 229, 255, 0.7);
      color: #00e5ff;
    }

    .module-title {
      flex: 1 1 auto;
      min-width: 0;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .interconnect-indicator {
      display: inline-flex;
      align-items: center;
      gap: 3px;
      font-size: 9px;
      font-weight: 700;
      padding: 1px 4px;
      border-radius: 3px;
      // Idle families stay quiet (icon and count only); colour only signals active members
      background: transparent;
      border: 1px solid transparent;
      color: color-mix(in srgb, var(--clickgui-text-color) 35%, transparent);
      transition: all 0.2s ease;
      flex-shrink: 0;

      .chain {
        width: 10px;
        height: 10px;
        flex-shrink: 0;
      }

      .count-tag {
        font-size: 9px;
        font-variant-numeric: tabular-nums;
      }

      &.has-active {
        background: rgba(56, 189, 248, 0.2);
        border-color: rgba(56, 189, 248, 0.5);
        color: #7dd3fc;
      }

      &.multi-active {
        background: rgba(34, 197, 94, 0.25);
        border-color: rgba(34, 197, 94, 0.6);
        color: #86efac;
      }
    }

    @keyframes pulse {
      0%, 100% { transform: scale(1); opacity: 1; }
      50% { transform: scale(1.25); opacity: 0.8; }
    }

    .settings {
      background-color: var(--clickgui-module-settings-background-color);
      border-left: solid 2px var(--clickgui-module-settings-border-color);
      box-shadow: inset 0 4px 10px rgba(0, 0, 0, 0.25);
      padding: 2px 11px 4px 9px;
      overflow: hidden;
    }

    .expand-arrow {
      all: unset;
      position: absolute;
      top: 0;
      right: 0;
      width: 32px;
      height: 100%;
      display: flex;
      align-items: center;
      justify-content: center;
      cursor: pointer;
      transition: background-color 0.2s cubic-bezier(0.16, 1, 0.3, 1);

      &:hover {
        background-color: rgba(255, 255, 255, 0.05);
      }
    }

    .expand-arrow-icon {
      width: 11px;
      height: 11px;
      display: block;
      background-image: url("/img/clickgui/icon-settings-expand.svg");
      background-position: center;
      background-repeat: no-repeat;
      background-size: contain;
      opacity: 0.5;
      transform: rotate(-90deg);
      transition: opacity 0.25s cubic-bezier(0.16, 1, 0.3, 1),
                  transform 0.35s cubic-bezier(0.16, 1, 0.3, 1);
    }

    &.expanded .expand-arrow-icon {
      transform: rotate(0);
      opacity: 1;
    }
  }
</style>
