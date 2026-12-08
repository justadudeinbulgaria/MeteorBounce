<script lang="ts">
    import {createEventDispatcher} from "svelte";

    export let value: boolean;
    export let name: string;
    /** A disabled switch keeps its value and cannot be clicked */
    export let disabled = false;

    const dispatch = createEventDispatcher();
</script>

<label class="switch-container" class:disabled>
    <span class="switch">
        <input type="checkbox" bind:checked={value} {disabled} on:change={() => dispatch("change")}/>
        <span class="slider">
            <svg class="preview-tick" viewBox="0 0 10 10" fill="none" aria-hidden="true">
                <path d="M2 5.3L4.1 7.4L8 2.8" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>
            </svg>
        </span>
    </span>

    <span class="name">{name}</span>
</label>

<style lang="scss">

  .switch-container {
    display: flex;
    align-items: center;
    cursor: pointer;
    min-width: 0;

    &.disabled {
      cursor: default;
      opacity: 0.45;
    }

    &:not(.disabled):hover {
      .name {
        color: #f8f4ff;
      }

      .switch {
        input:not(:checked) + .slider {
          border-color: color-mix(in srgb, var(--accent-color, #8641d9) 62%, rgba(255, 255, 255, 0.16));
          box-shadow:
            inset 0 1px 3px rgba(4, 2, 12, 0.5),
            0 0 9px rgba(134, 65, 217, 0.35);

          &::before {
            transform: translateX(2px);
            box-shadow: 0 0 7px rgba(134, 65, 217, 0.65);
          }

          .preview-tick {
            opacity: 0.72;
            transform: translateY(-50%) scale(1);
            color: #c084fc;
          }
        }

        input:checked + .slider {
          box-shadow:
            inset 0 1px 3px rgba(4, 2, 12, 0.35),
            0 0 11px rgba(134, 65, 217, 0.58);

          &::before {
            transform: translateX(12px);
            box-shadow: 0 0 10px rgba(134, 65, 217, 0.85);
          }

          .preview-tick {
            opacity: 0.55;
          }
        }
      }
    }
  }

  .name {
    flex: 1 1 auto;
    min-width: 0;
    font-weight: 500;
    color: var(--clickgui-text-color);
    font-size: 12px;
    margin-left: 7px;
    padding-right: 10px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: clip;
    transition: color 0.18s ease;
    mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 16px), transparent 100%);
    -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 16px), transparent 100%);
  }

  .slider {
    position: absolute;
    top: 1px;
    left: 0;
    right: 0;
    height: 12px;
    box-sizing: border-box;
    background-color: var(--clickgui-switch-track-color);
    border: 1px solid rgba(255, 255, 255, 0.14);
    box-shadow: inset 0 1px 3px rgba(4, 2, 12, 0.55);
    transition:
      background-color 0.25s cubic-bezier(0.16, 1, 0.3, 1),
      border-color 0.2s ease,
      box-shadow 0.2s ease;
    border-radius: 999px;

    &::before {
      position: absolute;
      content: "";
      height: 12px;
      width: 12px;
      top: -1px;
      left: -1px;
      background-color: var(--clickgui-switch-thumb-color);
      box-shadow: 0 1px 3px rgba(4, 2, 12, 0.6);
      transition:
        transform 0.26s cubic-bezier(0.16, 1, 0.3, 1),
        background-color 0.22s ease,
        box-shadow 0.2s ease;
      border-radius: 50%;
    }

    .preview-tick {
      position: absolute;
      right: 2.5px;
      top: 50%;
      width: 7px;
      height: 7px;
      transform: translateY(-50%) scale(0.65);
      opacity: 0;
      color: #c084fc;
      pointer-events: none;
      transition:
        opacity 0.18s ease,
        transform 0.2s cubic-bezier(0.16, 1, 0.3, 1),
        color 0.18s ease;
    }
  }

  .switch {
    position: relative;
    width: 26px;
    height: 14px;
    flex-shrink: 0;

    input {
      position: absolute;
      opacity: 0;
      width: 0;
      height: 0;
      pointer-events: none;
    }

    input:focus-visible + .slider {
      border-color: var(--accent-color, #8641d9);
      box-shadow:
        0 0 0 2px rgba(134, 65, 217, 0.42),
        0 0 10px rgba(134, 65, 217, 0.45);
    }

    input:checked + .slider {
      background-color: var(--clickgui-switch-track-active-color);
      border-color: color-mix(in srgb, var(--accent-color, #8641d9) 65%, transparent);
      box-shadow:
        inset 0 1px 2px rgba(4, 2, 12, 0.35),
        0 0 8px rgba(134, 65, 217, 0.35);

      &::before {
        transform: translateX(14px);
        background-color: var(--clickgui-switch-thumb-active-color);
        box-shadow: 0 0 8px rgba(134, 65, 217, 0.72);
      }

      .preview-tick {
        left: 2.5px;
        right: auto;
        opacity: 0.92;
        transform: translateY(-50%) scale(1);
        color: #f8f4ff;
      }
    }
  }
</style>
