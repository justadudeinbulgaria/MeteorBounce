<script lang="ts">
    import "nouislider/dist/nouislider.css";
    import "./nouislider.scss";
    import {createEventDispatcher, onMount, onDestroy} from "svelte";
    import noUiSlider, {type API} from "nouislider";
    import type {FloatRangeSetting, ModuleSetting} from "../../../integration/types";
    import ValueInput from "./common/ValueInput.svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import {computeSteppedRange} from "../clickgui_store";
    import {isTextEntry} from "../../../util/utils";

    export let setting: ModuleSetting;

    const cSetting = setting as FloatRangeSetting;

    const dispatch = createEventDispatcher();

    let settingElement: HTMLElement;
    let slider: HTMLElement;
    let apiSlider: API;
    let sliderMin = cSetting.range.from;
    let sliderMax = cSetting.range.to;
    let baseStep = 0.01;
    let activeHandle: 0 | 1 = 1;

    function resolveHandleFromElement(el: Element | null): 0 | 1 | null {
        const attr = el?.closest?.(".noUi-handle")?.getAttribute("data-handle");
        if (attr === "0") return 0;
        if (attr === "1") return 1;
        return null;
    }

    function applyRangeStep(handleIndex: 0 | 1, direction: -1 | 1, shiftKey: boolean, altKey: boolean) {
        if (!apiSlider) return;
        activeHandle = handleIndex;
        const [nextFrom, nextTo] = computeSteppedRange(
            [cSetting.value.from, cSetting.value.to],
            handleIndex,
            sliderMin,
            sliderMax,
            baseStep,
            direction,
            shiftKey,
            altKey,
            false,
        );
        if (nextFrom !== cSetting.value.from || nextTo !== cSetting.value.to) {
            apiSlider.set([nextFrom, nextTo], true, true);
        }
    }

    function handleSliderFocusIn(e: FocusEvent) {
        const resolved = resolveHandleFromElement(e.target as Element | null);
        if (resolved !== null) {
            activeHandle = resolved;
        }
    }

    function handleSliderKeyDown(e: KeyboardEvent) {
        if (!apiSlider || isTextEntry(e.target as Element)) return;
        if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
        e.preventDefault();
        e.stopPropagation();
        const handleIndex = resolveHandleFromElement(e.target as Element | null) ?? activeHandle;
        applyRangeStep(handleIndex, e.key === "ArrowRight" ? 1 : -1, e.shiftKey, e.altKey);
    }

    function handleSliderWheel(e: WheelEvent) {
        if (!e.ctrlKey || !apiSlider) return;
        const primaryDelta = Math.abs(e.deltaY) >= Math.abs(e.deltaX) ? -e.deltaY : e.deltaX;
        if (primaryDelta === 0) return;
        e.preventDefault();
        e.stopPropagation();

        let handleIndex: 0 | 1 = activeHandle;
        const activeEl = document.activeElement;
        const focusedHandle = activeEl && slider?.contains(activeEl)
            ? resolveHandleFromElement(activeEl)
            : null;
        if (focusedHandle !== null) {
            handleIndex = focusedHandle;
        } else if (slider) {
            const rect = slider.getBoundingClientRect();
            if (rect.width > 0 && sliderMax > sliderMin) {
                const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
                const fromRatio = (cSetting.value.from - sliderMin) / (sliderMax - sliderMin);
                const toRatio = (cSetting.value.to - sliderMin) / (sliderMax - sliderMin);
                handleIndex = Math.abs(ratio - fromRatio) <= Math.abs(ratio - toRatio) ? 0 : 1;
            }
        }
        applyRangeStep(handleIndex, primaryDelta > 0 ? 1 : -1, e.shiftKey, e.altKey);
    }

    onMount(() => {
        // The value can sit outside the declared range (e.g. set through the `.value` command),
        // so widen the slider instead of letting noUiSlider clamp it away.
        sliderMin = Math.min(cSetting.range.from, cSetting.value.from, cSetting.value.to);
        sliderMax = Math.max(cSetting.range.to, cSetting.value.from, cSetting.value.to);

        // Coarsen the step by however much the track had to grow, so an outlier in
        // either direction does not get an absurdly fine step. Reduces to
        // `cSetting.range.to` whenever the value is within its declared range.
        const grownBy = (sliderMax - sliderMin) - (cSetting.range.to - cSetting.range.from);
        const stepBasis = cSetting.range.to + grownBy;

        baseStep = 0.01;

        if (stepBasis > 100) {
            baseStep = 0.1;
        } else if (stepBasis <= 0.1) {
            baseStep = 0.0001;
        } else if (stepBasis <= 1.0) {
            baseStep = 0.001;
        }

        apiSlider = noUiSlider.create(slider, {
            start: [cSetting.value.from, cSetting.value.to],
            connect: true,
            keyboardSupport: false,
            handleAttributes: [{tabindex: "0"}, {tabindex: "0"}],
            range: {
                min: sliderMin,
                max: sliderMax,
            },
            step: baseStep,
            format: {
                to: (value) => parseFloat(value.toFixed(4)), // Display up to 4 decimal places
                from: (value) => parseFloat(value), // Convert back to float
            }
        });

        apiSlider.on("update", values => {
            const newValue = values.map(v => v.toString()).map(v => parseFloat(v));

            cSetting.value = {
                from: newValue[0],
                to: newValue[1]
            };
            setting = {...cSetting};
        });

        apiSlider.on("start", (_values, handleNumber) => {
            activeHandle = handleNumber === 0 ? 0 : 1;
        });

        apiSlider.on("set", () => {
            dispatch("change");
        });

        settingElement?.addEventListener("wheel", handleSliderWheel, {passive: false});
    });

    onDestroy(() => {
        settingElement?.removeEventListener("wheel", handleSliderWheel);
        apiSlider?.destroy();
    });
</script>

<div class="setting" class:has-suffix={cSetting.suffix !== ""} bind:this={settingElement}>
    <div class="name">{$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}</div>
    <div class="value value-pill">
        <ValueInput valueType="float" value={cSetting.value.from}
                    on:change={(e) => apiSlider.set([e.detail.value, cSetting.value.to], true, true)}/>
        <span class="range-sep">–</span>
        <ValueInput valueType="float" value={cSetting.value.to}
                    on:change={(e) => apiSlider.set([cSetting.value.from, e.detail.value], true, true)}/>
    </div>
    {#if cSetting.suffix !== ""}
        <div class="suffix">{cSetting.suffix}</div>
    {/if}
    <!-- svelte-ignore a11y-no-noninteractive-tabindex -->
    <!-- svelte-ignore a11y-no-noninteractive-element-interactions -->
    <div
            bind:this={slider}
            class="slider"
            tabindex="0"
            role="group"
            aria-label={cSetting.name}
            title="Arrow keys: step · Shift: 10× · Alt: fine · Ctrl+Wheel: nudge"
            on:focusin={handleSliderFocusIn}
            on:keydown={handleSliderKeyDown}
    ></div>
</div>

<style lang="scss">

  .setting {
    padding: 7px 0 3px 0;
    display: grid;
    grid-template-areas:
            "a b"
            "d d";
    grid-template-columns: minmax(0, 1fr) max-content;
    align-items: center;
    column-gap: 6px;
    row-gap: 2px;

    /* animation fix */
    min-height: 46px;
  }

  .setting.has-suffix {
    grid-template-areas:
            "a b c"
            "d d d";
    grid-template-columns: minmax(0, 1fr) max-content max-content;
  }

  .suffix,
  .setting {
    color: var(--clickgui-text-color);
    font-weight: 500;
    font-size: 12px;
  }

  .name {
    grid-area: a;
    font-weight: 500;
    min-width: 0;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: clip;
    padding-right: 8px;
    mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 14px), transparent 100%);
    -webkit-mask-image: linear-gradient(90deg, #000 0%, #000 calc(100% - 14px), transparent 100%);
  }

  .value {
    grid-area: b;
  }

  .value-pill {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    padding: 1px 6px;
    border-radius: 5px;
    background: rgba(6, 3, 14, 0.72);
    border: 1px solid color-mix(in srgb, var(--accent-color, #8641d9) 34%, rgba(255, 255, 255, 0.1));
    font-variant-numeric: tabular-nums;
    line-height: 1.35;
    transition: border-color 0.18s ease, box-shadow 0.18s ease, background-color 0.18s ease;

    &:focus-within {
      border-color: var(--accent-color, #8641d9);
      box-shadow: 0 0 0 2px rgba(134, 65, 217, 0.28);
      background: rgba(11, 6, 22, 0.92);
    }

    :global(.value) {
      font-variant-numeric: tabular-nums;
      color: #f8f4ff;
      font-weight: 600;
    }
  }

  .range-sep {
    color: color-mix(in srgb, var(--accent-color, #8641d9) 60%, #cfc4e4);
    font-weight: 600;
  }

  .suffix {
    grid-area: c;
    font-size: 11px;
    color: color-mix(in srgb, var(--clickgui-text-dimmed-color) 80%, transparent);
    font-variant-numeric: tabular-nums;
  }

  .slider {
    grid-area: d;
    padding: 0 7px;

    &:focus-visible {
      outline: none;
    }
  }
</style>
