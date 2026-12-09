<script lang="ts">
    import Modal from "../common/modal/Modal.svelte";
    import SingleSelect from "../common/setting/select/SingleSelect.svelte";
    import ButtonSetting from "../common/setting/ButtonSetting.svelte";
    import IconTextInput from "../common/setting/IconTextInput.svelte";
    import {editServer as editServerRest} from "../../../integration/rest";
    import {REST_BASE} from "../../../integration/host";
    import {createEventDispatcher} from "svelte";
    import {
        buildPinnedProtocolOptions,
        GLOBAL_DEFAULT_PROTOCOL_LABEL,
        resolvePinnedProtocolSelection,
        type ForcedProtocolRef,
        type ProtocolEntry,
    } from "../../clickgui/tabs/viafabricplus_helpers";

    export let visible: boolean;
    export let name: string;
    export let address: string;
    export let resourcePackPolicy: string;
    export let id: number;
    export let protocols: ProtocolEntry[] = [];
    export let forcedProtocol: ForcedProtocolRef | null = null;

    const dispatch = createEventDispatcher();

    let pinnedProtocol = GLOBAL_DEFAULT_PROTOCOL_LABEL;
    let lastLoadedKey = "";

    $: pinnedOptions = buildPinnedProtocolOptions(protocols);
    $: if (visible) {
        const key = `${id}:${forcedProtocol?.name ?? ""}:${visible}`;
        if (key !== lastLoadedKey) {
            pinnedProtocol = forcedProtocol?.name || GLOBAL_DEFAULT_PROTOCOL_LABEL;
            lastLoadedKey = key;
        }
    } else {
        lastLoadedKey = "";
    }

    $: disabled = validateInput(address, name);
    $: address = address.trim();

    function validateInput(address: string, name: string): boolean {
        return name.length === 0 || address.length === 0;
    }

    async function editServer() {
        if (disabled) {
            return;
        }
        if (protocols.length > 1) {
            const resolved = resolvePinnedProtocolSelection(pinnedProtocol, protocols);
            const response = await fetch(`${REST_BASE}/api/v1/client/servers/edit`, {
                method: "PUT",
                headers: {
                    "Content-Type": "application/json",
                },
                body: JSON.stringify({
                    id,
                    name,
                    address,
                    resourcePackPolicy,
                    forcedProtocolVersion: resolved.version,
                    forcedProtocolName: resolved.name,
                    updateForcedProtocol: true,
                }),
            });
            if (!response.ok) {
                return;
            }
        } else {
            await editServerRest(id, name, address, resourcePackPolicy);
        }
        dispatch("serverEdit");
        visible = false;
    }
</script>

<Modal bind:visible={visible} title="Edit Server">
    <IconTextInput title="Name" icon="info" bind:value={name}/>
    <IconTextInput title="Address" icon="server" bind:value={address}/>
    <SingleSelect title="Server Resource Packs" options={["Prompt", "Enabled", "Disabled"]} bind:value={resourcePackPolicy}/>
    {#if protocols.length > 1}
        <SingleSelect title="Pinned Protocol" options={pinnedOptions} bind:value={pinnedProtocol}/>
    {/if}
    <ButtonSetting title="Edit Server" on:click={editServer} {disabled} listenForEnter={true} inset={true}/>
</Modal>
