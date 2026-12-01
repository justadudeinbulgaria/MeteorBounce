<script lang="ts">
    import type {ModuleSetting} from "../../../../integration/types";
    import BooleanSetting from "../BooleanSetting.svelte";
    import ChoiceSetting from "../ChoiceSetting.svelte";
    import ChooseSetting from "../ChooseSetting.svelte";
    import ConfigurableSetting from "../ConfigurableSetting.svelte";
    import FloatRangeSetting from "../FloatRangeSetting.svelte";
    import FloatSetting from "../FloatSetting.svelte";
    import IntRangeSetting from "../IntRangeSetting.svelte";
    import IntSetting from "../IntSetting.svelte";
    import TogglableSetting from "../TogglableSetting.svelte";
    import ColorSetting from "../ColorSetting.svelte";
    import TextSetting from "../TextSetting.svelte";
    import {slide} from "svelte/transition";
    import BindSetting from "../bind/BindSetting.svelte";
    import VectorSetting from "../VectorSetting.svelte";
    import KeySetting from "../KeySetting.svelte";
    import MultiChooseSetting from "../MultiChooseSetting.svelte";
    import FileSetting from "../FileSetting.svelte";
    import MutableListSetting from "../list/MutableListSetting.svelte";
    import ItemListSetting from "../list/ItemListSetting.svelte";
    import RegistryListSetting from "../list/RegistryListSetting.svelte";
    import CurveSetting from "../CurveSetting.svelte";
    import RegistryMutableListSetting from "../list/RegistryMutableListSetting.svelte";

    import {description as descriptionStore, settingsRefreshing} from "../../clickgui_store";
    import {scaleFactor} from "../../clickgui_store";

    export let setting: ModuleSetting;
    export let path: string;

    let element: HTMLElement;

    // Shows the setting's description next to it. Nested settings stop propagation, so the
    // innermost hovered setting wins.
    function showDescription(e: MouseEvent) {
        e.stopPropagation();
        if (!setting.description) {
            descriptionStore.set(null);
            return;
        }

        const rect = element.getBoundingClientRect();
        const scale = 2 / $scaleFactor;
        const y = (rect.top + Math.min(rect.height, 32) / 2) * scale;
        // The tooltip is up to 340 layout px wide plus its 20px gap
        const fitsRight = (window.innerWidth - rect.right) * scale > 360;
        const x = (fitsRight ? rect.right : rect.left) * scale;
        // mouseover fires for every child element; re-setting the same tooltip replays its animation
        const current = $descriptionStore;
        if (current && current.description === setting.description && current.x === x && current.y === y) return;
        descriptionStore.set({
            x,
            y,
            anchor: fitsRight ? "right" : "left",
            description: setting.description
        });
    }
</script>


<!-- svelte-ignore a11y_no_static_element_interactions, a11y_mouse_events_have_key_events -->
<div in:slide|global={{duration: $settingsRefreshing ? 0 : 200, axis: "y"}}
     out:slide|global={{duration: $settingsRefreshing ? 0 : 200, axis: "y"}}
     bind:this={element} on:mouseover={showDescription}
     on:mouseleave={() => descriptionStore.set(null)}>
    {#if setting.valueType === "BOOLEAN"}
        <BooleanSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "CHOICE"}
        <ChoiceSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "FILE"}
        <FileSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "CHOOSE"}
        <ChooseSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "MULTI_CHOOSE"}
        <MultiChooseSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "TOGGLEABLE"}
        <TogglableSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "INT"}
        <IntSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "INT_RANGE"}
        <IntRangeSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "FLOAT"}
        <FloatSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "FLOAT_RANGE"}
        <FloatRangeSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "CONFIGURABLE"}
        <ConfigurableSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "COLOR"}
        <ColorSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "TEXT"}
        <TextSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "MUTABLE_LIST" }
        <MutableListSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "ITEM_LIST" }
        <ItemListSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "REGISTRY_LIST" }
        <RegistryListSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "REGISTRY_MUTABLE_LIST" }
        <RegistryMutableListSetting {path} bind:setting={setting} on:change/>
    {:else if setting.valueType === "BIND"}
        <BindSetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "VECTOR3_I" }
        <VectorSetting vecAxes={["x", "y", "z"]} step={1} bind:setting={setting} on:change/>
    {:else if setting.valueType === "VECTOR3_D" }
        <VectorSetting vecAxes={["x", "y", "z"]} step={0.01} bind:setting={setting} on:change/>
    {:else if setting.valueType === "VECTOR2_F" }
        <VectorSetting vecAxes={["x", "y"]} step={0.01} bind:setting={setting} on:change/>
    {:else if setting.valueType === "KEY"}
        <KeySetting bind:setting={setting} on:change/>
    {:else if setting.valueType === "CURVE"}
        <CurveSetting {path} bind:setting={setting} on:change/>
    {:else}
        <div style="color: var(--clickgui-text-color)">Unsupported setting {setting.valueType}</div>
    {/if}
</div>
