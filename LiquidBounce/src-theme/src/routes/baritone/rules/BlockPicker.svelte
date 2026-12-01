<script lang="ts">
    import {searchBlocks} from "../../../integration/baritone";

    interface Props {
        placeholder?: string;
        pick: (id: string) => void;
    }

    let {placeholder = "Add a block…", pick}: Props = $props();

    let query = $state("");
    let results = $state<string[]>([]);
    let timer: ReturnType<typeof setTimeout> | undefined;

    function search() {
        clearTimeout(timer);
        const q = query.trim();
        if (!q) {
            results = [];
            return;
        }
        timer = setTimeout(async () => results = (await searchBlocks(q)).slice(0, 12), 150);
    }

    function choose(id: string) {
        pick(id.includes(":") ? id : `minecraft:${id}`);
        query = "";
        results = [];
    }
</script>

<div class="picker">
    <input {placeholder} bind:value={query} oninput={search}
           onkeydown={(e) => e.key === "Enter" && results.length > 0 && choose(results[0])}/>
    {#if results.length > 0}
        <div class="results">
            {#each results as id (id)}
                <button onclick={() => choose(id)}>{id}</button>
            {/each}
        </div>
    {/if}
</div>

<style lang="scss">
  .picker { position: relative; }
  input { width: 100%; box-sizing: border-box; }

  .results {
    position: absolute;
    z-index: 5;
    left: 0;
    right: 0;
    max-height: 200px;
    overflow-y: auto;
    background: #1b1d26;
    border: 1px solid rgba(255, 255, 255, 0.12);
    border-radius: 6px;

    button { display: block; width: 100%; text-align: left; border: none; border-radius: 0; background: transparent; }
  }
</style>
