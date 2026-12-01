<script lang="ts">
    import {createEventDispatcher, onDestroy} from "svelte";
    import type {ModuleSetting, TextSetting,} from "../../../integration/types";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";

    export let setting: ModuleSetting;

    const cSetting = setting as TextSetting;

    const dispatch = createEventDispatcher();

    const SEND_DELAY_MS = 300;
    let sendTimer: ReturnType<typeof setTimeout> | undefined;

    // Typing sends at most every 300 ms and once more when the field is left
    function handleChange() {
        setting = {...cSetting};
        clearTimeout(sendTimer);
        sendTimer = setTimeout(send, SEND_DELAY_MS);
    }

    function send() {
        if (sendTimer === undefined) return;
        clearTimeout(sendTimer);
        sendTimer = undefined;
        dispatch("change");
    }

    onDestroy(send);
</script>

<div class="setting">
    <div class="name">{$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}</div>
    <input type="text" class="value" spellcheck="false"
           placeholder={$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}
           bind:value={cSetting.value}
           on:input={handleChange}
           on:blur={send}
    >
</div>

<style lang="scss">

  .setting {
    padding: 7px 0px;
  }

  .name {
    font-weight: 500;
    color: var(--clickgui-text-color);
    font-size: 12px;
    margin-bottom: 5px;
  }

  .value {
    width: 100%;
    background-color: var(--clickgui-input-background-color);
    font-family: monospace;
    font-size: 12px;
    color: var(--clickgui-text-color);
    border: none;
    border-bottom: solid 2px var(--clickgui-input-border-color);
    padding: 5px;
    border-radius: 3px;
    transition: ease border-color .2s;

    &::-webkit-scrollbar {
      background-color: transparent;
    }
  }
</style>
