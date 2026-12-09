<script lang="ts">
    import Modal from "../common/modal/Modal.svelte";
    import SingleSelect from "../common/setting/select/SingleSelect.svelte";
    import ButtonSetting from "../common/setting/ButtonSetting.svelte";
    import IconTextInput from "../common/setting/IconTextInput.svelte";
    import {addServer as restAddServer} from "../../../integration/rest";
    import {REST_BASE} from "../../../integration/host";
    import {createEventDispatcher} from "svelte";
    import {
        buildPinnedProtocolOptions,
        GLOBAL_DEFAULT_PROTOCOL_LABEL,
        resolvePinnedProtocolSelection,
        type ProtocolEntry,
    } from "../../clickgui/tabs/viafabricplus_helpers";

    export let visible: boolean;
    export let protocols: ProtocolEntry[] = [];

    const dispatch = createEventDispatcher();

    let name = "Minecraft Server";
    let address = "";
    let resourcePackPolicy = "Prompt";
    let pinnedProtocol = GLOBAL_DEFAULT_PROTOCOL_LABEL;

    $: pinnedOptions = buildPinnedProtocolOptions(protocols);
    $: disabled = validateInput(address, name);
    $: address = address.trim();

    function validateInput(address: string, name: string): boolean {
        return address.length === 0 || name.length === 0;
    }

    async function addServer() {
        if (disabled) {
            return;
        }
        if (protocols.length > 1 && pinnedProtocol !== GLOBAL_DEFAULT_PROTOCOL_LABEL) {
            const resolved = resolvePinnedProtocolSelection(pinnedProtocol, protocols);
            const response = await fetch(`${REST_BASE}/api/v1/client/servers/add`, {
                method: "PUT",
                headers: {
                    "Content-Type": "application/json",
                },
                body: JSON.stringify({
                    name,
                    address,
                    resourcePackPolicy,
                    forcedProtocolVersion: resolved.version,
                    forcedProtocolName: resolved.name,
                }),
            });
            if (!response.ok) {
                return;
            }
        } else {
            await restAddServer(name, address, resourcePackPolicy);
        }
        dispatch("serverAdd");
        cleanUp();
        visible = false;
    }

    function cleanUp() {
        name = "Minecraft Server";
        address = "";
        resourcePackPolicy = "Prompt";
        pinnedProtocol = GLOBAL_DEFAULT_PROTOCOL_LABEL;
    }
</script>

<Modal bind:visible={visible} title="Add Server" on:close={cleanUp}>
    <IconTextInput title="Name" icon="info" bind:value={name}/>
    <IconTextInput title="Address" icon="server" bind:value={address}/>
    <SingleSelect title="Server Resource Packs" options={["Prompt", "Enabled", "Disabled"]} bind:value={resourcePackPolicy}/>
    {#if protocols.length > 1}
        <SingleSelect title="Pinned Protocol" options={pinnedOptions} bind:value={pinnedProtocol}/>
    {/if}
    <ButtonSetting title="Add Server" on:click={addServer} {disabled} listenForEnter={true} inset={true}/>
</Modal>
