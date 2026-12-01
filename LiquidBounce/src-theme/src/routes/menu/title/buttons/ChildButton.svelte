<script lang="ts">
    import {createEventDispatcher} from "svelte";
    import ToolTip from "../../common/ToolTip.svelte";
    import TitleButtonIcon from "./TitleButtonIcon.svelte";

    export let title: string;
    export let icon: string;
    export let parentHovered: boolean;

    const dispatch = createEventDispatcher();

    function handleKeyDown(event: KeyboardEvent) {
        if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            dispatch("click");
        }
    }
</script>

<div
        class="child-button"
        role="button"
        tabindex="0"
        on:click|stopPropagation={() => dispatch("click")}
        on:keydown|stopPropagation={handleKeyDown}
        class:parent-hovered={parentHovered}
>
    <ToolTip color="var(--menu-base-color)" text="Join Realms server"/>

    <div class="icon">
        <TitleButtonIcon {icon} size={20}/>
    </div>

    <div class="title">{title}</div>
</div>

<style lang="scss">
  .child-button {
    position: relative;
    display: flex;
    align-items: center;
    gap: 8px;
    border-radius: var(--glass-radius-md, 10px);
    background-color: color-mix(in srgb, var(--accent-color) 20%, rgba(11, 6, 20, 0.72));
    border: 1px solid var(--glass-border-color);
    box-shadow: inset 0 1px 0 var(--glass-highlight-color);
    padding: 9px 14px;
    transition:
      background-color 0.2s var(--ease-fluid, ease),
      border-color 0.2s var(--ease-fluid, ease),
      box-shadow 0.2s var(--ease-fluid, ease);

    &.parent-hovered {
      background-color: color-mix(in srgb, var(--accent-color) 34%, rgba(11, 6, 20, 0.76));
      border-color: var(--glass-border-hover-color);
    }

    &:hover,
    &:focus-visible {
      background-color: var(--accent-color);
      border-color: color-mix(in srgb, var(--accent-color) 55%, white);
      box-shadow: 0 0 16px var(--glass-glow-color);

      .icon,
      .title {
        color: var(--menu-text-color);
      }
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }
  }

  .title {
    color: var(--menu-text-color);
    font-weight: 600;
    font-size: 14px;
    transition: color 0.2s ease;
  }

  .icon {
    color: var(--menu-child-button-icon-color);
    width: 22px;
    height: 22px;
    display: flex;
    align-items: center;
    justify-content: center;
    transition: color 0.2s ease;
  }
</style>
