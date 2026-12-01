<script lang="ts">
    import LiquidBounceLogo from "../../../../components/LiquidBounceLogo.svelte";
    import Account from "./account/Account.svelte";
    import AnimatedLogo from "./AnimatedLogo.svelte";
    import Notifications from "./Notifications.svelte";
    import {listen} from "../../../../integration/ws";
    import {location} from "svelte-spa-router";
    import type {
        AccountManagerAdditionEvent,
        AccountManagerLoginEvent,
        AccountManagerMessageEvent
    } from "../../../../integration/events";
    import {notification} from "./notification_store";
    import {isAnniversary} from "../../../../util/utils";
    import {
        titleBumpCount,
        titleIntroStage,
        triggerLogoBump,
    } from "../../title/title_intro_store";

    $: showAnniversaryLogo = $location === "/title" && isAnniversary();
    $: hideBadgeForIntro = $location === "/title" && ($titleIntroStage === "holding" || $titleIntroStage === "flying");
    $: hideWordmarkForIntro = $location === "/title" && ($titleIntroStage === "holding" || $titleIntroStage === "flying");

    function handleLogoClick() {
        if ($location === "/title") {
            triggerLogoBump();
        }
    }

    listen("accountManagerAddition", (e: AccountManagerAdditionEvent) => {
        if (!e.error) {
            notification.set({
                title: "AltManager",
                message: `Successfully added account ${e.username}`,
                error: false
            });
        } else {
            notification.set({
                title: "AltManager",
                message: e.error,
                error: true
            });
        }
    });

    listen("accountManagerMessage", (e: AccountManagerMessageEvent) => {
        notification.set({
            title: "AltManager",
            message: e.message,
            error: false
        });
    });

    listen("accountManagerLogin", (e: AccountManagerLoginEvent) => {
        if (!e.error) {
            notification.set({
                title: "AltManager",
                message: `Successfully logged in to account ${e.username}`,
                error: false
            });
        } else {
            notification.set({
                title: "AltManager",
                message: e.error,
                error: true
            });
        }
    });
</script>

<div class="header">
    <!-- svelte-ignore a11y-click-events-have-key-events -->
    <!-- svelte-ignore a11y-no-static-element-interactions -->
    <div class="logo-wrapper" class:interactive={$location === "/title"} on:click={handleLogoClick}>
        <div class="logo" class:visible={showAnniversaryLogo} aria-hidden={!showAnniversaryLogo}>
            <AnimatedLogo/>
        </div>
        <div class="logo" class:visible={!showAnniversaryLogo} aria-hidden={showAnniversaryLogo}>
            <LiquidBounceLogo
                    width="261.263px"
                    height="98px"
                    badgeFill="var(--accent-color)"
                    hideBadge={hideBadgeForIntro}
                    hideWordmark={hideWordmarkForIntro}
                    bumpKey={$titleBumpCount}
            />
        </div>
    </div>

    <Notifications/>

    <Account/>
</div>

<style lang="scss">
  .header {
    display: flex;
    justify-content: space-between;
    margin-bottom: 36px;
    align-items: center;
  }

  .logo-wrapper {
    display: grid;

    &.interactive {
      cursor: pointer;
    }
  }

  .logo {
    grid-area: 1 / 1;
    opacity: 0;
    pointer-events: none;
    transition: opacity .5s ease;

    &.visible {
      opacity: 1;
    }
  }
</style>
