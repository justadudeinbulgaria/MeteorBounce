<script lang="ts">
    import Router, {location} from "svelte-spa-router";
    import Hud from "./routes/hud/Hud.svelte";
    import {getMetadata, getTheme, getVirtualScreen} from "./integration/rest";
    import {cleanupListeners, listenAlways} from "./integration/ws";
    import {onMount} from "svelte";
    import {insertPersistentData} from "./integration/persistent_storage";
    import {isStatic} from "./integration/host";
    import Inventory from "./routes/inventory/Inventory.svelte";
    import Title from "./routes/menu/title/Title.svelte";
    import Multiplayer from "./routes/menu/multiplayer/Multiplayer.svelte";
    import AltManager from "./routes/menu/altmanager/AltManager.svelte";
    import ProxyManager from "./routes/menu/proxymanager/ProxyManager.svelte";
    import SplitClient from "./routes/menu/splitclient/SplitClient.svelte";
    import Singleplayer from "./routes/menu/singleplayer/Singleplayer.svelte";
    import None from "./routes/none/None.svelte";
    import Disconnected from "./routes/menu/disconnected/Disconnected.svelte";
    import BasicMenu from "./routes/menu/basicmenu/BasicMenu.svelte";
    import Browser from "./routes/browser/Browser.svelte";
    import Baritone from "./routes/baritone/Baritone.svelte";
    import BaritoneLeft from "./routes/baritone/BaritoneLeft.svelte";
    import CompanionMods from "./routes/companions/CompanionMods.svelte";
    import Loading from "./routes/loading/Loading.svelte";
    import TabbedClickGui from "./routes/clickgui/TabbedClickGui.svelte";
    import MeteorBounceLoader from "./components/MeteorBounceLoader.svelte";
    import LesterActivityIndicator from "./components/LesterActivityIndicator.svelte";
    import {intToRgba, rgbaToHex} from "./integration/util";
    import type {ThemeColorChangeEvent} from "./integration/events";
    import Menu from "./routes/menu/common/Menu.svelte";
    import MenuContent from "./routes/menu/common/MenuContent.svelte";
    import {push} from "./integration/router";

    const BOOT_FLAG_KEY = "mb_booted";
    let alreadyBooted = false;
    try {
        alreadyBooted = typeof sessionStorage !== "undefined" && sessionStorage.getItem(BOOT_FLAG_KEY) === "1";
    } catch {
        alreadyBooted = false;
    }

    let initialized = alreadyBooted;
    let activeRoute: string | null = null;

    const menuRoutes = {
        "/title": Title,
        "/multiplayer": Multiplayer,
        "/altmanager": AltManager,
        "/proxymanager": ProxyManager,
        "/splitclient": SplitClient,
        "/singleplayer": Singleplayer,
    };

    const routes = {
        "/clickgui": TabbedClickGui,
        "/hud": Hud,
        "/inventory": Inventory,
        "/none": None,
        "/disconnected": Disconnected,
        "/basicmenu": BasicMenu,
        "/browser": Browser,
        "/baritone": Baritone,
        "/baritone-left": BaritoneLeft,
        "/companion_mods": CompanionMods,
        "/loading": Loading
    };

    const SURFACE_TINT_MIX = 18;

    function isMenuRoute(route: string): boolean {
        return route in menuRoutes;
    }

    async function changeRoute(name: string) {
        const nextRoute = `/${name}`;
        if (activeRoute === nextRoute || $location === nextRoute) {
            activeRoute = nextRoute;
            return;
        }
        const prevRoute = activeRoute ?? $location;
        activeRoute = nextRoute;
        if (!isMenuRoute(prevRoute) || !isMenuRoute(nextRoute)) {
            cleanupListeners();
        }

        console.log(`[Router] Redirecting to ${name}`);
        await push(nextRoute);
    }

    function setThemeColor(name: string, value: string) {
        document.documentElement.style.setProperty(`--${name}`, value);
    }

    function themeColorToHex(value: number) {
        return rgbaToHex(intToRgba(value));
    }

    function mixColors(leftColor: string, rightColor: string, strength: number) {
        return `color-mix(in srgb, ${leftColor} ${100 - strength}%, ${rightColor})`;
    }

    function applyAccentColor(color: number) {
        setThemeColor("accent-color", themeColorToHex(color));
    }

    function applyTintColor(defaultSurfaceColor: string, color: number) {
        setThemeColor("surface-color", mixColors(defaultSurfaceColor, themeColorToHex(color), SURFACE_TINT_MIX));
    }

    onMount(async () => {
        try {
            let metadata = await getMetadata();
            let defaultSurfaceColor = metadata.colors.Tint;

            let theme = await getTheme(metadata.id);

            applyAccentColor(theme.colors.accent);
            applyTintColor(defaultSurfaceColor, theme.colors.tint);

            await insertPersistentData();

            listenAlways("themeColorChange", async (event: ThemeColorChangeEvent) => {
                if (event.themeId !== metadata?.id) {
                    return;
                }

                switch (event.name) {
                    case "Accent":
                        applyAccentColor(event.value);
                        break;
                    case "Tint":
                        applyTintColor(defaultSurfaceColor, event.value);
                        break;
                }
            });

            if (isStatic) {
                return;
            }

            listenAlways("socketReady", async () => {
                const virtualScreen = await getVirtualScreen();
                await changeRoute(virtualScreen.name || "none");
            });

            listenAlways("virtualScreen", async (event: any) => {
                console.log(`[Router] Virtual screen change to ${event.screenName}`);
                const action = event.action;

                switch (action) {
                    case "close":
                        await changeRoute("none");
                        break;
                    case "open":
                        await changeRoute(event.screenName || "none");
                        break;
                }
            });

            const virtualScreen = await getVirtualScreen();
            await changeRoute(virtualScreen.name || "none");
        } finally {
            try {
                if (typeof sessionStorage !== "undefined") {
                    sessionStorage.setItem(BOOT_FLAG_KEY, "1");
                }
            } catch {
                // Ignore restricted storage
            }
            initialized = true;
        }
    });
</script>

<main>
    {#if !initialized && !isStatic}
        <MeteorBounceLoader
            mode="auto"
            showHud={true}
            fadeInOnStart={false}
            indeterminate={true}
            status="Initializing MeteorBounce..."
            interactive={false}
        />
    {:else if isMenuRoute($location)}
        <Menu>
            {#key $location}
                <MenuContent>
                    <Router routes={menuRoutes}/>
                </MenuContent>
            {/key}
        </Menu>
    {:else}
        <Router {routes}/>
    {/if}
    {#if initialized || isStatic}
        <LesterActivityIndicator/>
    {/if}
</main>
