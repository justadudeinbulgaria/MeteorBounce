<script lang="ts">
    import Header from "./header/Header.svelte";
    import TitleIntroOverlay from "../title/TitleIntroOverlay.svelte";
    import {
        hasPlayedBootIntro,
        titleIntroStage,
        triggerBootTitleIntro,
    } from "../title/title_intro_store";
    import {location} from "svelte-spa-router";
    import {fly} from "svelte/transition";
    import {onMount} from "svelte";

    const transitionDuration = 700;

    let ready = $location === "/title" && !hasPlayedBootIntro();

    onMount(() => {
        if ($location === "/title" && !hasPlayedBootIntro()) {
            ready = true;
            triggerBootTitleIntro();
            return;
        }
        setTimeout(() => {
            ready = true;
        }, transitionDuration);
    });

    $: showTitleIntro =
        $location === "/title" &&
        ($titleIntroStage === "holding" || $titleIntroStage === "flying" || $titleIntroStage === "bumped");
</script>

<div class="menu">
    {#if ready}
        <div transition:fly|global={{duration: showTitleIntro ? 0 : 700, y: showTitleIntro ? 0 : -100}}>
            <Header/>
        </div>
    {/if}

    <div class="menu-wrapper">
        <slot/>
    </div>
</div>

{#if showTitleIntro}
    <TitleIntroOverlay/>
{/if}

<style lang="scss">
  .menu {
    padding: 38px 50px 28px;
    display: flex;
    flex-direction: column;
    height: 100vh;
  }

  .menu-wrapper {
    flex: 1;
    display: flex;
    flex-direction: column;
    will-change: transform;
  }

  @media screen and (max-width: 1366px) {
    .menu {
      zoom: 0.8;
      height: 125vh;
    }
  }

  @media screen and (max-width: 1200px) {
    .menu {
      zoom: 0.5;
      height: 200vh;
    }
  }

  @media screen and (max-height: 1100px) {
    .menu {
      zoom: 0.8;
      height: 125vh;
    }
  }

  @media screen and (max-height: 700px) {
    .menu {
      zoom: 0.5;
      height: 200vh;
    }
  }

  @media screen and (max-height: 540px) {
    .menu {
      zoom: 0.4;
      height: 250vh;
    }
  }
</style>
