<script lang="ts">
    import {createEventDispatcher, onDestroy} from "svelte";

    export let value: number;
    export let valueType: "int" | "float";

    let inputElement: HTMLElement;
    let inputValue = "";

    $: {
        if (document.activeElement !== inputElement) {
            inputValue = value.toString();
        }
    }

    const dispatch = createEventDispatcher<{
        change: { value: number }
    }>();

    const SEND_DELAY_MS = 300;
    let sendTimer: ReturnType<typeof setTimeout> | undefined;

    // Typing a number sends at most every 300 ms and once more when the field is left
    function handleInput() {
        clearTimeout(sendTimer);
        sendTimer = setTimeout(send, SEND_DELAY_MS);
    }

    function flush() {
        if (sendTimer === undefined) return;
        send();
    }

    onDestroy(flush);

    function send() {
        clearTimeout(sendTimer);
        sendTimer = undefined;
        let parsed: number;
        if (valueType === "float") {
            parsed = parseFloat(inputValue);
        } else {
            parsed = parseInt(inputValue);
        }

        if (!isNaN(parsed)) {
            dispatch("change", {value: parsed});
        }
    }

    function handleKeyDown(e: KeyboardEvent) {
        if (e.key === "Enter") {
            e.preventDefault();
            flush();
        }
    }
</script>

<!-- svelte-ignore a11y-no-static-element-interactions -->
<span contenteditable="true" class="value" bind:innerText={inputValue} on:input={handleInput} on:blur={flush} on:keydown={handleKeyDown} bind:this={inputElement}></span>

<style lang="scss">

  .value {
    font-family: monospace;
    color: var(--clickgui-text-color);
    font-weight: 500;
    font-size: 12px;
    background-color: transparent;
    border: none;
    min-width: 5px;
    display: inline-block;
  }
</style>