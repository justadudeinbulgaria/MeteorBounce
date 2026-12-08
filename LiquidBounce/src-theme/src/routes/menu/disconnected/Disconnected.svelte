<script lang="ts">
    import ButtonSetting from "../common/setting/ButtonSetting.svelte";
    import {
        directLoginToCrackedAccount,
        getAccounts,
        loginToAccount,
        randomUsername,
        reconnectToServer
    } from "../../../integration/rest";
    import {listen} from "../../../integration/ws";
    import {onMount} from "svelte";
    import type {Account} from "../../../integration/types";
    import {restoreSession} from "../../../integration/rest.js";
    import {isLoggingIn} from "../altmanager/altmanager_store";
    import ProceduralCrt from "../../../components/ProceduralCrt.svelte";
    import {trackUiTask} from "../../../components/lester_activity_store";

    const premiumAccounts: Account[] = $state([]);
    let reconnecting = $state(false);

    const isReconnecting = $derived(reconnecting || $isLoggingIn);

    async function runReconnectAction(label: string, action: () => Promise<unknown>) {
        if (reconnecting) return;
        reconnecting = true;
        try {
            await trackUiTask(label, action, "RECONNECTING", "signal");
        } finally {
            reconnecting = false;
        }
    }

    async function handleReconnect() {
        await runReconnectAction("RECONNECTING", reconnectToServer);
    }

    async function handleRestoreSession() {
        await runReconnectAction("RESTORING SESSION", restoreSession);
    }

    async function reconnectWithRandomUsername() {
        await runReconnectAction("SWITCHING ALT", async () => {
            const username = await randomUsername();
            await directLoginToCrackedAccount(username, false);
        });
    }

    async function reconnectWithRandomAccount() {
        if (premiumAccounts.length === 0) return;
        const account = premiumAccounts[Math.floor(Math.random() * premiumAccounts.length)];
        await runReconnectAction("LOGIN ALT", () => loginToAccount(account.id));
    }

    onMount(async () => {
        const accounts = await getAccounts();
        premiumAccounts.push(...accounts.filter(a => a.type !== "Cracked" && !a.favorite));
    });

    listen("accountManagerLogin", reconnectToServer);
</script>

<div class="reconnect">
    <div class="signal-monitor" class:reconnecting={isReconnecting} aria-hidden="true">
        <ProceduralCrt
            preset={isReconnecting ? "signal" : "static"}
            phase={isReconnecting ? "working" : "alert"}
            headerText={isReconnecting ? "RECONNECTING" : "SIGNAL LOST"}
            width={288}
            height={86}
        />
    </div>

    <ButtonSetting title="Reconnect" on:click={handleReconnect}
                   disabled={isReconnecting}/>
    <ButtonSetting title="Restore initial session" on:click={handleRestoreSession}
                   disabled={isReconnecting}/>
    <ButtonSetting title="Reconnect with random account" on:click={reconnectWithRandomAccount}
                   disabled={premiumAccounts.length === 0 || isReconnecting}/>
    <ButtonSetting title="Reconnect with random username" on:click={reconnectWithRandomUsername}
                   disabled={isReconnecting}/>
</div>

<style lang="scss">
  .reconnect {
    position: fixed;
    bottom: 20px;
    left: 45px;
    display: flex;
    flex-direction: column;
    row-gap: 10px;
    align-items: flex-start;
    padding: 16px;
    border-radius: 10px;
    background-color: var(--menu-button-container-background-color);
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
  }

  .signal-monitor {
    border-radius: 8px;
    overflow: hidden;
    border: 1px solid rgba(252, 65, 48, 0.56);
    background: #030507;
    box-shadow: 0 6px 18px rgba(4, 2, 12, 0.55), 0 0 14px rgba(252, 65, 48, 0.18);
    margin-bottom: 2px;

    &.reconnecting {
      border-color: rgba(168, 85, 247, 0.65);
      box-shadow: 0 6px 18px rgba(4, 2, 12, 0.55), 0 0 14px rgba(139, 92, 246, 0.28);
    }
  }
</style>
