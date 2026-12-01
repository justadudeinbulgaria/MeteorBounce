<script lang="ts">
    import {fly} from "svelte/transition";
    import {createEventDispatcher} from "svelte";
    import {backIn, backOut} from "svelte/easing";
    import TitleButtonIcon from "./TitleButtonIcon.svelte";

    export let title: string;
    export let subtitle = "";
    export let icon: string;
    export let index: number;

    let hovered = false;

    const dispatch = createEventDispatcher();

    function activate() {
        hovered = false;
        dispatch("click");
    }

    function handleKeyDown(event: KeyboardEvent) {
        if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            activate();
        }
    }
</script>

<div
        class="main-button"
        role="button"
        tabindex="0"
        on:mouseenter={() => hovered = true}
        on:mouseleave={() => hovered = false}
        on:click={activate}
        on:keydown={handleKeyDown}
        out:fly|global={{duration: 400, x: -500, delay: index * 100, easing: backIn}}
        in:fly|global={{duration: 400, x: -500, delay: index * 100, easing: backOut}}
>
    <div class="button-body">
        <div class="icon">
            <TitleButtonIcon {icon} size={28}/>
        </div>

        <div class="label-group">
            <div class="title">{title}</div>
            {#if subtitle}
                <div class="subtitle">{subtitle}</div>
            {/if}
        </div>

        <div class="wrapped-content">
            <slot parentHovered={hovered}/>
        </div>
    </div>
</div>

<style lang="scss">
  .main-button {
    position: relative;
    overflow: hidden;
    width: 500px;
    padding: 15px 22px;
    cursor: pointer;
    border-radius: var(--glass-radius-lg, 12px);
    border: 1px solid var(--glass-border-color);
    background: linear-gradient(
      135deg,
      color-mix(in srgb, color-mix(in srgb, var(--menu-base-color) 76%, #241242) 76%, transparent),
      color-mix(in srgb, var(--menu-base-color) 62%, transparent)
    );
    box-shadow:
      0 8px 26px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    transition:
      background 0.22s var(--ease-fluid, ease-out),
      border-color 0.22s var(--ease-fluid, ease-out),
      box-shadow 0.22s var(--ease-fluid, ease-out);

    &::before {
      content: "";
      position: absolute;
      left: 0;
      top: 12px;
      bottom: 12px;
      width: 3.5px;
      border-radius: 0 4px 4px 0;
      background: var(--hud-accent-gradient, var(--accent-color));
      opacity: 0;
      transform: translateX(-100%);
      transition:
        opacity 0.22s var(--ease-fluid, ease-out),
        transform 0.24s var(--ease-fluid, ease-out);
    }

    &:hover,
    &:focus-visible {
      border-color: var(--glass-border-hover-color);
      background: linear-gradient(
        135deg,
        color-mix(in srgb, color-mix(in srgb, var(--accent-color) 32%, var(--menu-base-color)) 84%, transparent),
        color-mix(in srgb, color-mix(in srgb, var(--accent-color) 16%, var(--menu-base-color)) 72%, transparent)
      );
      box-shadow:
        0 12px 32px var(--glass-shadow-color),
        0 0 24px var(--glass-glow-color),
        inset 0 1px 0 var(--glass-highlight-color);

      &::before {
        opacity: 1;
        transform: translateX(0);
      }

      .button-body {
        transform: translateX(4px);
      }

      .icon {
        background: color-mix(in srgb, var(--accent-color) 88%, #c084fc);
        border-color: color-mix(in srgb, var(--accent-color) 65%, white);
        color: var(--menu-text-color);
        box-shadow: 0 0 18px var(--glass-glow-color);
      }

      .subtitle {
        opacity: 0.92;
      }
    }

    &:focus-visible {
      outline: 2px solid var(--accent-color);
      outline-offset: 2px;
    }
  }

  .button-body {
    display: grid;
    grid-template-columns: max-content 1fr max-content;
    align-items: center;
    column-gap: 18px;
    transition: transform 0.22s var(--ease-fluid, ease-out);
  }

  .icon {
    background: linear-gradient(
      145deg,
      color-mix(in srgb, var(--accent-color) 32%, rgba(255, 255, 255, 0.05)),
      color-mix(in srgb, var(--accent-color) 16%, rgba(11, 6, 20, 0.65))
    );
    border: 1px solid var(--glass-border-color);
    color: var(--menu-main-button-icon-foreground-color);
    width: 56px;
    height: 56px;
    border-radius: 14px;
    display: flex;
    align-items: center;
    justify-content: center;
    transition:
      background 0.22s var(--ease-fluid, ease-out),
      border-color 0.22s var(--ease-fluid, ease-out),
      color 0.22s var(--ease-fluid, ease-out),
      box-shadow 0.22s var(--ease-fluid, ease-out);
  }

  .label-group {
    display: flex;
    flex-direction: column;
    gap: 2px;
    min-width: 0;
  }

  .title {
    font-size: 22px;
    font-weight: 600;
    letter-spacing: var(--tracking-display, -0.02em);
    color: var(--menu-main-button-text-color);
    line-height: 1.2;
  }

  .subtitle {
    font-size: 13px;
    font-weight: 400;
    color: var(--menu-text-dimmed-color);
    opacity: 0.76;
    line-height: 1.3;
    transition: opacity 0.2s ease;
  }
</style>
