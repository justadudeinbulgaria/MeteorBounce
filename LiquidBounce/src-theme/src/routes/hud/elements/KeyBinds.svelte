<script lang="ts">
    import {onMount} from "svelte";
    import {getModules} from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import type {Module} from "../../../integration/types";
    import type {ModuleToggleEvent} from "../../../integration/events";
    import {UNKNOWN_KEY} from "../../../util/utils";
    import BindDisplay from "../../clickgui/setting/bind/BindDisplay.svelte";

    let modules: Module[] = $state([]);
    let updateScheduled = false;

    async function fetchBoundModules() {
        try {
            modules = (await getModules()).filter(m => m.keyBind.boundKey !== UNKNOWN_KEY);
        } catch (_: any) {}
    }

    function scheduleFetch() {
        if (updateScheduled) return;
        updateScheduled = true;
        requestAnimationFrame(async () => {
            updateScheduled = false;
            await fetchBoundModules();
        });
    }

    listen("moduleToggle", (e: ModuleToggleEvent) => {
        let changed = false;
        for (const m of modules) {
            if (m.name === e.moduleName) {
                m.enabled = e.enabled;
                changed = true;
                break;
            }
        }
        if (changed) {
            modules = [...modules];
        }
    });

    listen("valueChanged", (e) => {
        if (e.value.name === "Bind") {
            scheduleFetch();
        }
    });

    onMount(async () => {
        await fetchBoundModules();
    });
</script>

<div class="keybinds">
    <div class="header">
        <span class="title">Binds</span>
        <img class="icon" src="img/hud/keybinds/icon-keybinds.svg" alt="keybinds">
    </div>
    <div class="entries">
        {#each modules as m (m.name)}
            <div class="row" class:enabled={m.enabled}>
                <span class="status-dot" aria-hidden="true"></span>
                <span class="module-name">{$spaceSeperatedNames ? convertToSpacedString(m.name) : m.name}</span>
                <span class="key-bind" class:muted={!m.enabled}>
                    <BindDisplay boundKey={m.keyBind.boundKey} modifiers={m.keyBind.modifiers}/>
                </span>
            </div>
        {:else}
            <div class="no-binds">No key bindings</div>
        {/each}
    </div>
</div>

<style lang="scss">

  .keybinds {
    width: max-content;
    border-radius: var(--glass-radius-md, 10px);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 22px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    overflow: hidden;
    font-size: 13.5px;
    min-width: 168px;
    max-width: 240px;
  }

  .header {
    background: var(--hud-glass-header-background);
    border-bottom: 1px solid var(--glass-border-color);
    padding: 7px 10px;
    display: flex;
    justify-content: space-between;
    align-items: center;

    .title {
      color: var(--keybinds-text-color);
      font-size: 11px;
      font-weight: 700;
      text-transform: uppercase;
      letter-spacing: var(--tracking-label, 0.05em);
    }

    .icon {
      width: 15px;
      height: 15px;
      object-fit: contain;
      opacity: 0.9;
    }
  }

  .entries {
    background: var(--hud-glass-background);
    padding: 7px 10px;
    color: var(--keybinds-text-color);

    .no-binds {
      font-style: italic;
      font-size: 12px;
      color: var(--keybinds-text-muted-color);
    }
  }

  .row {
    display: flex;
    align-items: center;
    margin-bottom: 5px;
    gap: 7px;
    min-width: 0;

    &:last-child {
      margin-bottom: 0;
    }

    .status-dot {
      width: 5px;
      height: 5px;
      border-radius: 50%;
      flex-shrink: 0;
      background-color: rgba(255, 255, 255, 0.22);
      transition: background-color 0.2s ease, box-shadow 0.2s ease;
    }

    &.enabled {
      .status-dot {
        background-color: var(--keybinds-enabled-color);
        box-shadow: 0 0 6px var(--keybinds-enabled-color);
      }

      .module-name {
        color: var(--keybinds-enabled-color);
        font-weight: 500;
      }
    }

    .module-name {
      color: var(--keybinds-text-color);
      font-size: 13px;
      flex: 1;
      min-width: 0;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .key-bind {
      display: inline-flex;
      align-items: center;
      font-family: var(--font-mono);
      font-variant-numeric: tabular-nums;
      font-size: 10.5px;
      padding: 1px 6px;
      border-radius: 4px;
      background-color: color-mix(in srgb, var(--keybinds-accent-color) 18%, rgba(255, 255, 255, 0.04));
      border: 1px solid var(--glass-border-color);
      color: color-mix(in srgb, var(--keybinds-accent-color) 55%, white);
      font-weight: 600;
      flex-shrink: 0;
      min-width: max-content;

      &.muted {
        background-color: rgba(255, 255, 255, 0.04);
        color: var(--keybinds-text-muted-color);
        font-weight: 500;
      }
    }
  }
</style>
