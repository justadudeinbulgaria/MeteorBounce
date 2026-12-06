<script lang="ts">
    import {fade} from "svelte/transition";
    import {onDestroy} from "svelte";
    import {shortcutsOpen} from "./clickgui_store";

    const GROUPS: { title: string, rows: [string, string][] }[] = [
        {
            title: "Modules", rows: [
                ["Click", "Turn a module on or off"],
                ["Right-click", "Show its settings"],
                ["★", "Add to Favourites"],
                ["↓ (nothing focused)", "Step into the first open panel"],
                ["↑ ↓", "Move between modules"],
                ["Space / Enter", "Turn the focused module on or off"],
                ["→ / ←", "Show / hide its settings"],
            ]
        },
        {
            title: "Search", rows: [
                ["/ or Ctrl+F", "Search modules"],
                ["@lb @meteor @wurst @cev @thunder @anubis", "Search one engine"],
                ["↑ ↓ and Enter", "Pick a result and turn it on or off"],
                ["Tab", "Show the picked module in its panel"],
                ["Esc", "Clear the search"],
            ]
        },
        {
            title: "Panels", rows: [
                ["Drag the header", "Move a panel (Shift: ignore the grid)"],
                ["Right-click the header", "Collapse / expand"],
                ["Arrange", "Tidy every panel into a grid"],
                ["Enabled only", "Show only modules that are on"],
                ["Tab (not while typing)", "Next tab: Interconnect, HUD editor, Settings"],
            ]
        },
    ];

    function close() {
        $shortcutsOpen = false;
    }

    // Esc also closes the ClickGUI screen itself; the overlay must not come back on the next open
    onDestroy(close);

    function handleKeyDown(e: KeyboardEvent) {
        if (e.key === "Escape") {
            e.preventDefault();
            close();
        }
    }
</script>

<svelte:window onkeydown={handleKeyDown}/>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="backdrop" onclick={close} transition:fade={{duration: 150}}>
    <div class="shortcut-help" role="dialog" tabindex="-1" aria-label="Keyboard shortcuts"
         onclick={(e) => e.stopPropagation()}>
        <div class="header">
            <span>Shortcuts</span>
            <button class="close" aria-label="Close" onclick={close}>×</button>
        </div>
        <div class="groups">
            {#each GROUPS as group (group.title)}
                <div class="group">
                    <div class="group-title">{group.title}</div>
                    {#each group.rows as [keys, action] (keys)}
                        <div class="row">
                            <span class="keys">{keys}</span>
                            <span class="action">{action}</span>
                        </div>
                    {/each}
                </div>
            {/each}
        </div>
    </div>
</div>

<style lang="scss">
  .backdrop {
    position: absolute;
    inset: 0;
    z-index: 999999;
    display: flex;
    align-items: center;
    justify-content: center;
    background: rgba(0, 0, 0, 0.35);
  }

  .shortcut-help {
    width: min(760px, 92%);
    border-radius: 12px;
    background-color: var(--clickgui-search-background-color);
    border: 1px solid rgba(255, 255, 255, 0.08);
    box-shadow: 0 12px 40px var(--clickgui-search-shadow-color);
    color: var(--clickgui-text-color);
    padding: 16px 20px 20px;
  }

  .header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: 16px;
    font-weight: 600;
    margin-bottom: 12px;
  }

  .close {
    background: none;
    border: none;
    color: var(--clickgui-text-dimmed-color);
    font-size: 20px;
    cursor: pointer;

    &:hover {
      color: var(--clickgui-text-color);
    }
  }

  .groups {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
    gap: 16px 24px;
  }

  .group-title {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.5px;
    color: var(--accent-color);
    margin-bottom: 6px;
  }

  .row {
    display: flex;
    flex-direction: column;
    padding: 4px 0;
    border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  }

  .keys {
    font-size: 12px;
    font-weight: 600;
  }

  .action {
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color);
  }
</style>
