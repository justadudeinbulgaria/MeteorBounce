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
    import type {ChoiceSetting, ConfigurableSetting, ModuleSetting, TogglableSetting} from "../../integration/types";
    import type {ValueChangedEvent} from "../../integration/events";
    import {listen} from "../../integration/ws";
    import GenericSetting from "./setting/common/GenericSetting.svelte";
    import InterconnectHub from "./InterconnectHub.svelte";
    import {slide} from "svelte/transition";
    import {quintOut} from "svelte/easing";
    import {
        description as descriptionStore,
        highlightModuleName,
        indexModuleSettings,
        interconnectFamilyMap,
        jumpHighlightTarget,
        type JumpHighlightTarget,
        matchesSettingLabel,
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
    export let category: string = "";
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

    let destroyed = false;
    let settingsFetchPromise: Promise<void> | null = null;
    let toggleFailedTimer: ReturnType<typeof setTimeout> | undefined;

    onMount(async () => {
        expanded = expanded || localStorage.getItem(path) === "true";
        if (expanded && !configurable) {
            await fetchModuleSettings();
        }
        if (!destroyed && $interconnectFamilyMap.size === 0) {
            refreshInterconnectFamilies();
        }
    });

    const JUMP_SETTLE_MS = 320;
    const JUMP_CLEAR_MS = 1650;
    const NESTED_SETTING_LABEL_SELECTOR = [
        ":scope > .name",
        ":scope > .head > .title",
        ":scope > .head > .name",
        ":scope > .head .text",
        ":scope > .dropdown > .head > .text",
        ":scope > .head > label > .name",
        ":scope > label > .name",
        ":scope > .change-bind > .name",
    ].join(", ");

    let moduleJumpHighlight = false;
    let highlightedSettingName: string | null = null;
    let jumpTimers: ReturnType<typeof setTimeout>[] = [];
    let legacyHighlightTimers: ReturnType<typeof setTimeout>[] = [];
    let lastJumpNonce = -1;
    let activeNestedHighlightEl: HTMLElement | null = null;

    function clearJumpHighlightState() {
        for (const timer of jumpTimers) {
            clearTimeout(timer);
        }
        jumpTimers = [];
        moduleJumpHighlight = false;
        highlightedSettingName = null;
        if (activeNestedHighlightEl) {
            activeNestedHighlightEl.classList.remove("mb-setting-jump-highlight");
            activeNestedHighlightEl = null;
        }
    }

    function clearLegacyHighlightTimers() {
        for (const timer of legacyHighlightTimers) {
            clearTimeout(timer);
        }
        legacyHighlightTimers = [];
    }

    function safeSpacedLabel(label: string): string {
        try {
            return convertToSpacedString(label);
        } catch {
            return label;
        }
    }

    function findSettingPath(values: ModuleSetting[], lowerTarget: string, depth = 0): string[] | null {
        if (depth > 4) return null;
        for (const item of values) {
            if (item.name.toLowerCase() === lowerTarget) {
                return [item.name];
            }
            if (item.valueType === "CONFIGURABLE" && Array.isArray((item as ConfigurableSetting).value)) {
                const childPath = findSettingPath((item as ConfigurableSetting).value, lowerTarget, depth + 1);
                if (childPath) return [item.name, ...childPath];
            } else if (item.valueType === "TOGGLEABLE" && Array.isArray((item as TogglableSetting).value)) {
                const childPath = findSettingPath((item as TogglableSetting).value.slice(1), lowerTarget, depth + 1);
                if (childPath) return [item.name, ...childPath];
            } else if (item.valueType === "CHOICE") {
                const choice = item as ChoiceSetting;
                if (choice.choices && typeof choice.choices === "object") {
                    const active = choice.active ? choice.choices[choice.active] : undefined;
                    if (active && Array.isArray(active.value)) {
                        const childPath = findSettingPath(active.value as ModuleSetting[], lowerTarget, depth + 1);
                        if (childPath) return [item.name, ...childPath];
                    }
                }
            }
        }
        return null;
    }

    function findNestedSettingElement(container: HTMLElement, targetName: string): HTMLElement | null {
        const spacedName = safeSpacedLabel(targetName);
        const candidates = Array.from(container.querySelectorAll<HTMLElement>(".nested-settings .setting"));
        return candidates.find((el) => {
            const labelEl = el.querySelector<HTMLElement>(NESTED_SETTING_LABEL_SELECTOR);
            return matchesSettingLabel(labelEl?.textContent ?? "", targetName, spacedName);
        }) ?? null;
    }

    function replayElementAnimation(el: HTMLElement | null | undefined, className: string) {
        if (!el) return;
        el.classList.remove(className);
        void el.offsetWidth;
        el.classList.add(className);
    }

    async function applyJumpHighlight(target: JumpHighlightTarget) {
        clearJumpHighlightState();
        const activeNonce = target.nonce;
        lastJumpNonce = activeNonce;

        if (target.settingName) {
            let resolvedPath = target.settingPath && target.settingPath.length > 0
                ? target.settingPath
                : null;

            const persistAncestorGroups = (segments: string[]) => {
                if (segments.length <= 1) return;
                let groupPath = path;
                for (let i = 0; i < segments.length - 1; i++) {
                    groupPath = `${groupPath}.${segments[i]}`;
                    localStorage.setItem(groupPath, "true");
                    void setItem(groupPath, "true");
                }
            };

            if (resolvedPath) {
                persistAncestorGroups(resolvedPath);
            }

            if (!expanded) {
                expanded = true;
                void setItem(path, "true");
            }
            if (!configurable) {
                await fetchModuleSettings();
            }
            if (destroyed || lastJumpNonce !== activeNonce) return;

            if (!resolvedPath && configurable) {
                resolvedPath = findSettingPath(configurable.value, target.settingName.toLowerCase());
                if (resolvedPath && resolvedPath.length > 1) {
                    persistAncestorGroups(resolvedPath);
                    jumpHighlightTarget.update(current =>
                        current?.nonce === activeNonce
                            ? {...current, settingPath: resolvedPath!}
                            : current
                    );
                }
            }

            const topLevelName = resolvedPath?.[0] ?? target.settingName;

            await tick();
            if (destroyed || lastJumpNonce !== activeNonce) return;

            const focusSetting = (replay: boolean) => {
                if (destroyed || lastJumpNonce !== activeNonce || !settingsElement) return;
                const slots = Array.from(settingsElement.querySelectorAll<HTMLElement>(".setting-slot[data-setting-name]"));
                const topSlot = slots.find(
                    el => el.dataset.settingName?.toLowerCase() === topLevelName.toLowerCase()
                );
                const nestedEl = topSlot && target.settingName && topLevelName.toLowerCase() !== target.settingName.toLowerCase()
                    ? findNestedSettingElement(topSlot, target.settingName)
                    : null;
                const scrollEl = nestedEl ?? topSlot ?? moduleNameElement;
                scrollEl?.scrollIntoView({
                    behavior: "smooth",
                    block: "center",
                });
                if (nestedEl) {
                    if (activeNestedHighlightEl && activeNestedHighlightEl !== nestedEl) {
                        activeNestedHighlightEl.classList.remove("mb-setting-jump-highlight");
                    }
                    highlightedSettingName = null;
                    replayElementAnimation(nestedEl, "mb-setting-jump-highlight");
                    activeNestedHighlightEl = nestedEl;
                } else if (topSlot) {
                    const slotName = topSlot.dataset.settingName ?? topLevelName;
                    if (replay && highlightedSettingName === slotName) {
                        replayElementAnimation(topSlot, "jump-highlight");
                    } else {
                        highlightedSettingName = slotName;
                    }
                } else if (replay && moduleJumpHighlight) {
                    replayElementAnimation(moduleNameElement, "jump-highlight");
                } else {
                    moduleJumpHighlight = true;
                }
            };

            focusSetting(false);
            jumpTimers.push(setTimeout(() => focusSetting(true), JUMP_SETTLE_MS));
            jumpTimers.push(setTimeout(() => {
                if (!destroyed && lastJumpNonce === activeNonce) {
                    clearJumpHighlightState();
                }
            }, JUMP_CLEAR_MS));
            return;
        }

        await tick();
        if (destroyed || lastJumpNonce !== activeNonce) return;

        const focusModule = (replay: boolean) => {
            if (destroyed || lastJumpNonce !== activeNonce || !moduleNameElement) return;
            moduleNameElement.scrollIntoView({
                behavior: "smooth",
                block: "center",
            });
            if (replay && moduleJumpHighlight) {
                replayElementAnimation(moduleNameElement, "jump-highlight");
            } else {
                moduleJumpHighlight = true;
            }
        };

        focusModule(false);
        jumpTimers.push(setTimeout(() => focusModule(true), JUMP_SETTLE_MS));
        jumpTimers.push(setTimeout(() => {
            if (!destroyed && lastJumpNonce === activeNonce) {
                clearJumpHighlightState();
            }
        }, JUMP_CLEAR_MS));
    }

    const unsubscribeJumpHighlight = jumpHighlightTarget.subscribe((target) => {
        if (!target || target.moduleName !== name) {
            if (moduleJumpHighlight || highlightedSettingName || activeNestedHighlightEl) {
                clearJumpHighlightState();
            }
            return;
        }
        if (target.nonce === lastJumpNonce) {
            return;
        }
        void applyJumpHighlight(target);
    });

    const unsubscribeHighlight = highlightModuleName.subscribe((m) => {
        if (name !== m) {
            return;
        }
        if ($jumpHighlightTarget?.moduleName === name) {
            return;
        }

        clearLegacyHighlightTimers();
        legacyHighlightTimers.push(setTimeout(() => {
            if (destroyed || !moduleNameElement) {
                return;
            }
            moduleNameElement.scrollIntoView({
                behavior: "smooth",
                block: "center",
            });
        }, 400));

        legacyHighlightTimers.push(setTimeout(() => {
            if (!destroyed && $highlightModuleName === name) {
                highlightModuleName.set(null);
            }
        }, 3000));
    });

    onDestroy(() => {
        destroyed = true;
        unsubscribeJumpHighlight();
        unsubscribeHighlight();
        clearJumpHighlightState();
        clearLegacyHighlightTimers();
        clearTimeout(toggleFailedTimer);
    });

    async function fetchModuleSettings() {
        if (settingsFetchPromise) {
            return settingsFetchPromise;
        }
        settingsFetchPromise = (async () => {
            const fetched = await getModuleSettings(name);
            if (destroyed) return;
            configurable = fetched;
            hasSettings = configurable?.value?.filter(v => v.name !== "Bind" && v.name !== "Hidden").length > 0;
            indexModuleSettings(name, category, engine, configurable);
        })().finally(() => {
            settingsFetchPromise = null;
        });
        return settingsFetchPromise;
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
        indexModuleSettings(name, category, engine, configurable);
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
            clearTimeout(toggleFailedTimer);
            toggleFailedTimer = setTimeout(() => {
                if (!destroyed) toggleFailed = false;
            }, 800);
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
            class:highlight={name === $highlightModuleName && !moduleJumpHighlight}
            class:jump-highlight={moduleJumpHighlight}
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
                        <div
                                class="setting-slot"
                                data-setting-name={setting.name}
                                class:jump-highlight={highlightedSettingName === setting.name}
                        >
                            <GenericSetting {path} bind:setting on:change={() => updateModuleSettings(setting)}/>
                        </div>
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

      &.jump-highlight {
        animation: mb-jump-highlight 1.2s cubic-bezier(0.16, 1, 0.3, 1);
        border-radius: 5px;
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
      text-overflow: clip;
      padding-right: 10px;
      mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 18px), transparent 100%);
      -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 18px), transparent 100%);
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

    @keyframes mb-jump-highlight {
      0% {
        box-shadow: 0 0 0 0 rgba(134, 65, 217, 0.9),
                    inset 0 0 0 1.5px #8641d9;
        background-color: rgba(134, 65, 217, 0.24);
      }
      35% {
        box-shadow: 0 0 0 4px rgba(134, 65, 217, 0.42),
                    0 0 18px rgba(134, 65, 217, 0.55),
                    inset 0 0 0 1.5px #b77dff;
        background-color: rgba(134, 65, 217, 0.16);
      }
      70% {
        box-shadow: 0 0 0 2px rgba(134, 65, 217, 0.28),
                    0 0 10px rgba(134, 65, 217, 0.3),
                    inset 0 0 0 1.5px #8641d9;
        background-color: rgba(134, 65, 217, 0.08);
      }
      100% {
        box-shadow: 0 0 0 0 rgba(134, 65, 217, 0),
                    inset 0 0 0 1.5px rgba(134, 65, 217, 0);
        background-color: transparent;
      }
    }

    .settings {
      background: linear-gradient(
        180deg,
        rgba(5, 2, 13, 0.78) 0%,
        color-mix(in srgb, var(--clickgui-base-color, #0b0614) 86%, #04020c) 100%
      );
      border: 1px solid color-mix(in srgb, var(--glass-border-color) 65%, rgba(255, 255, 255, 0.05));
      border-left: solid 2px var(--clickgui-module-settings-border-color);
      border-radius: 6px;
      margin: 2px 6px 6px 8px;
      box-shadow:
        inset 0 2px 8px rgba(4, 2, 12, 0.45),
        inset 0 -1px 0 rgba(255, 255, 255, 0.04);
      padding: 5px 10px 7px 9px;
      overflow: hidden;

      .setting-slot {
        border-radius: 5px;

        &.jump-highlight {
          animation: mb-jump-highlight 1.2s cubic-bezier(0.16, 1, 0.3, 1);
          padding: 0 4px;
          margin: 0 -4px;
        }
      }

      :global(.mb-setting-jump-highlight) {
        animation: mb-jump-highlight 1.2s cubic-bezier(0.16, 1, 0.3, 1);
        border-radius: 5px;
      }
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
