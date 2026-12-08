<script lang="ts">
    import {createEventDispatcher, tick} from "svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../../theme/theme_config";

    export let name: string | null;
    export let options: string[];
    export let value: string;

    const dispatch = createEventDispatcher();

    let expanded = false;
    let dropdownHead: HTMLElement;
    let optionsStyle = "";

    function portal(node: HTMLElement) {
        document.body.appendChild(node);

        return {
            destroy: () => node.remove()
        };
    }

    function windowClickHide(e: MouseEvent) {
        if (!dropdownHead.contains(e.target as Node)) {
            expanded = false;
        }
    }

    function updateValue(v: string) {
        value = v;
        expanded = false;
        dispatch("change");
    }

    async function toggleExpanded() {
        expanded = !expanded;
        if (!expanded) {
            return;
        }

        await tick();
        updateOptionsPosition();
    }

    function updateOptionsPosition() {
        if (!expanded) {
            return;
        }

        const bounds = dropdownHead.getBoundingClientRect();
        const scale = bounds.width / dropdownHead.offsetWidth;
        optionsStyle = [
            `left: ${bounds.left}px`,
            `top: ${bounds.bottom}px`,
            `width: ${dropdownHead.offsetWidth}px`,
            `--dropdown-scale: ${scale}`
        ].join(";");
    }

    function closeDropdown() {
        expanded = false;
    }
</script>

<svelte:window
        on:click={windowClickHide}
        on:resize={updateOptionsPosition}
        on:scroll|capture={closeDropdown}
/>
<!-- svelte-ignore a11y-click-events-have-key-events -->
<!-- svelte-ignore a11y-no-static-element-interactions -->
<div class="dropdown" class:expanded>
    <div class="head" bind:this={dropdownHead} on:click={toggleExpanded}>
        {#if name !== null}
            <span class="text">{$spaceSeperatedNames ? convertToSpacedString(name) : name} &bull; {$spaceSeperatedNames ? convertToSpacedString(value) : value}</span>
        {:else}
            <span class="text">{$spaceSeperatedNames ? convertToSpacedString(value) : value}</span>
        {/if}
    </div>

    {#if expanded}
        <div class="options" style={optionsStyle} use:portal>
            {#each options as o (o)}
                <div
                        class="option"
                        class:active={o === value}
                        on:click={() => updateValue(o)}
                >
                    {$spaceSeperatedNames ? convertToSpacedString(o) : o}
                </div>
            {/each}
        </div>
    {/if}
</div>

<style lang="scss">
  @use "../../icon-settings-expand" as *;

  .dropdown {
    position: relative;
    min-width: 0;

    &.expanded {
      .head::after {
        transform: translateY(calc(-50% - 1px)) rotate(0);
        opacity: 1;
      }

      .head {
        border-radius: 4px 4px 0 0;
      }
    }
  }

  .head {
    background-color: var(--clickgui-dropdown-trigger-background-color);
    border: 1px solid var(--clickgui-dropdown-trigger-border-color);
    padding: 5px 10px;
    cursor: pointer;
    display: flex;
    align-items: center;
    position: relative;
    border-radius: 4px;
    min-width: 0;
    transition: ease border-radius .2s, ease background-color .2s, ease border-color .2s;

    &:hover {
      background-color: var(--clickgui-dropdown-trigger-hover-background-color);
    }

    &::after {
      @include icon-settings-expand();
    }

    .text {
      display: block;
      flex: 1 1 auto;
      min-width: 0;
      font-weight: 500;
      color: var(--clickgui-text-color);
      font-size: 12px;
      overflow: hidden;
      text-overflow: clip;
      white-space: nowrap;
      margin-right: 18px;
      padding-right: 10px;
      mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 18px), transparent 100%);
      -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 18px), transparent 100%);
    }
  }

  .options {
    --dropdown-scale: 1;

    padding: 6px 10px;
    background-color: var(--clickgui-dropdown-background-color);
    border: solid 1px var(--clickgui-dropdown-border-color);
    border-top: none;
    border-radius: 0 0 4px 4px;
    box-shadow: 0 8px 20px rgba(4, 2, 12, 0.55);
    z-index: 999999;
    position: fixed;
    box-sizing: border-box;
    transform: scale(var(--dropdown-scale));
    transform-origin: top left;

    .option {
      color: var(--clickgui-dropdown-option-color);
      font-weight: 500;
      font-size: 12px;
      padding: 5px 6px;
      cursor: pointer;
      text-align: center;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: clip;
      mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 14px), transparent 100%);
      -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 14px), transparent 100%);
      transition: ease color 0.2s;

      &:hover {
        color: var(--clickgui-dropdown-option-hover-color);
      }

      &.active {
        color: var(--clickgui-dropdown-option-selected-color);
      }
    }
  }
</style>
