<script lang="ts">
    import ClickGui from "./ClickGui.svelte";
    import GlobalSettings from "./tabs/GlobalSettings.svelte";
    import Tabs from "./tabs/Tabs.svelte";
    import type {ConfigurableSetting, TogglableSetting} from "../../integration/types";
    import {onMount} from "svelte";
    import {
        getClientInfo,
        getGameWindow,
        getModuleSettings,
        getModules,
        setHudEditorSelected,
        setTyping
    } from "../../integration/rest";
    import {listen} from "../../integration/ws";
    import {isTextEntry} from "../../util/utils";
    import type {ClickGuiValueChangeEvent, ScaleFactorChangeEvent} from "../../integration/events";
    import HudEditor from "./tabs/hud_editor/HudEditor.svelte";
    import InterconnectTab from "./tabs/InterconnectTab.svelte";
    import SmartTab from "./tabs/SmartTab.svelte";
    import {
        gridSize,
        os,
        scaleFactor,
        snappingEnabled,
        darken,
        refreshInterconnectFamilies,
        rememberEngines,
        updateInterconnectModuleState
    } from "./clickgui_store";

    const tabs = [
        {title: "ClickGUI", content: ClickGui, keepMounted: true},
        {title: "Interconnect Hub", content: InterconnectTab},
        {title: "Smart", content: SmartTab},
        {title: "HUD Editor", content: HudEditor},
        {title: "Settings", content: GlobalSettings},
    ];

    let activeTab = $state(0);
    let minecraftScaleFactor = $state(2);
    let clickGuiScaleFactor = $state(1);

    $effect(() => {
        $scaleFactor = minecraftScaleFactor * clickGuiScaleFactor;
    });

    function applyValues(configurable: ConfigurableSetting) {
        const scaleValue = configurable.value.find(v => v.name === "Scale");
        const snappingValue = configurable.value.find(v => v.name === "Snapping") as TogglableSetting | undefined;

        if (scaleValue) {
            clickGuiScaleFactor = scaleValue.value as number;
        }

        if (snappingValue) {
            $snappingEnabled = snappingValue.value.find(v => v.name === "Enabled")?.value as boolean ?? true;
            $gridSize = snappingValue.value.find(v => v.name === "GridSize")?.value as number ?? 10;
        }
    }

    onMount(async () => {
        await setHudEditorSelected(false);

        $os = (await getClientInfo()).os;

        const gameWindow = await getGameWindow();
        minecraftScaleFactor = gameWindow.scaleFactor;

        const clickGuiSettings = await getModuleSettings("ClickGUI");
        applyValues(clickGuiSettings);

        await setTyping(false, true);
        refreshInterconnectFamilies();
        // Engine badges in the Interconnect tab need the module list even before ClickGUI was shown
        rememberEngines(await getModules());
    });

    // Every text field in the GUI (search, numbers, colours, lists, Interconnect) marks typing while
    // focused, so game keybinds, Right Shift and InventoryMove ignore the keystrokes. Not async:
    // Svelte only runs the cleanup a synchronous onMount returns.
    onMount(() => {
        const onFocusIn = (e: FocusEvent) => setTyping(isTextEntry(e.target as Element));
        const onFocusOut = (e: FocusEvent) => {
            if (!isTextEntry(e.relatedTarget as Element | null)) setTyping(false);
        };
        document.addEventListener("focusin", onFocusIn);
        document.addEventListener("focusout", onFocusOut);
        return () => {
            document.removeEventListener("focusin", onFocusIn);
            document.removeEventListener("focusout", onFocusOut);
            setTyping(false);
        };
    });

    listen("scaleFactorChange", (e: ScaleFactorChangeEvent) => {
        minecraftScaleFactor = e.scaleFactor;
    });

    listen("clickGuiValueChange", (e: ClickGuiValueChangeEvent) => {
        applyValues(e.configurable);
    });

    listen("moduleToggle", (e: { moduleName: string; enabled: boolean }) => {
        updateInterconnectModuleState(e.moduleName, e.enabled);
    });
</script>

<div
        class="tabbed-clickgui"
        class:darken={$darken}
>
    <Tabs {tabs} bind:activeTab/>
</div>

<style lang="scss">
  .tabbed-clickgui {
    overflow: hidden;
    position: absolute;
    inset: 0;
    transition: background-color 0.3s cubic-bezier(0.16, 1, 0.3, 1);

    &.darken {
      background-color: var(--clickgui-overlay-background-color);
    }
  }
</style>
