<script lang="ts">
    import ClickGui from "./ClickGui.svelte";
    import GlobalSettings from "./tabs/GlobalSettings.svelte";
    import Tabs from "./tabs/Tabs.svelte";
    import type {ConfigurableSetting, Session, TogglableSetting} from "../../integration/types";
    import {onMount} from "svelte";
    import {
        getClientInfo,
        getGameWindow,
        getModuleSettings,
        getModules,
        getSession,
        setHudEditorSelected,
        setTyping
    } from "../../integration/rest";
    import {setItem} from "../../integration/persistent_storage";
    import {listen} from "../../integration/ws";
    import {isTextEntry} from "../../util/utils";
    import type {ClickGuiValueChangeEvent, ScaleFactorChangeEvent, SessionEvent} from "../../integration/events";
    import HudEditor from "./tabs/hud_editor/HudEditor.svelte";
    import InterconnectTab from "./tabs/InterconnectTab.svelte";
    import SmartTab from "./tabs/SmartTab.svelte";
    import OfficialAccountWarningModal from "./OfficialAccountWarningModal.svelte";
    import {
        OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY,
        acknowledgeOfficialAccountUuid,
        loadAcknowledgedAccountUuids,
        shouldShowOfficialAccountWarning
    } from "./official_account_warning";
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
    let officialWarningSession = $state<Session | null>(null);
    let destroyed = false;

    function getBrowserStorage(): Storage | null {
        try {
            return typeof localStorage !== "undefined" ? localStorage : null;
        } catch {
            return null;
        }
    }

    function evaluateOfficialAccountWarning(session: Session | null | undefined) {
        if (destroyed) {
            return;
        }
        const acknowledged = loadAcknowledgedAccountUuids(getBrowserStorage());
        officialWarningSession = shouldShowOfficialAccountWarning(session, acknowledged)
            ? (session ?? null)
            : null;
    }

    async function refreshOfficialAccountWarning() {
        try {
            evaluateOfficialAccountWarning(await getSession());
        } catch {
            // Session endpoint may be unavailable in static previews
        }
    }

    async function handleAcknowledgeOfficialWarning() {
        const current = officialWarningSession;
        officialWarningSession = null;
        if (!current) {
            return;
        }
        const {serialized, normalizedUuid} = acknowledgeOfficialAccountUuid(
            current.uuid,
            getBrowserStorage()
        );
        if (!normalizedUuid) {
            return;
        }
        try {
            await setItem(OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY, serialized);
        } catch {
            // Persistent storage sync is best-effort; localStorage already updated
        }
    }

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
        await refreshOfficialAccountWarning();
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
            destroyed = true;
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

    listen("session", (e: SessionEvent) => {
        if (e?.session) {
            evaluateOfficialAccountWarning(e.session);
        } else {
            void refreshOfficialAccountWarning();
        }
    });
</script>

<div
        class="tabbed-clickgui"
        class:darken={$darken}
>
    <Tabs {tabs} bind:activeTab/>
    {#if officialWarningSession}
        <OfficialAccountWarningModal
                session={officialWarningSession}
                onAcknowledge={handleAcknowledgeOfficialWarning}
        />
    {/if}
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
