export interface AppBootstrapMetadata {
    id: string;
    colors: {
        Tint: string;
    };
}

export interface AppBootstrapTheme {
    colors: {
        accent: number;
        tint: number;
    };
}

export interface AppBootstrapVirtualScreen {
    name?: string | null;
}

export interface AppBootstrapDeps {
    isStatic: boolean;
    socketOpen: () => boolean;
    listenAlways: (eventName: any, callback: (event: any) => void) => () => void;
    getMetadata: () => Promise<AppBootstrapMetadata>;
    getTheme: (id: string) => Promise<AppBootstrapTheme>;
    insertPersistentData: () => Promise<void>;
    applyAccentColor: (color: number) => void;
    applyTintColor: (defaultSurfaceColor: string, color: number) => void;
    getVirtualScreen: () => Promise<AppBootstrapVirtualScreen>;
    changeRoute: (name: string) => Promise<void>;
    confirmVirtualScreen: (name: string) => Promise<void>;
    retryDelaysMs?: number[];
}

const DEFAULT_RETRY_DELAYS_MS = [250, 500, 1000];

function sleep(ms: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

function shouldAutoConfirm(routeName: string): boolean {
    // Loading.svelte confirms "loading" only after its OffscreenCanvas paints its first frame.
    return routeName.length > 0 && routeName !== "loading";
}

export async function bootstrapApp(deps: AppBootstrapDeps): Promise<void> {
    const navigateAndConfirm = async (rawName?: string | null) => {
        const target = rawName || "none";
        await deps.changeRoute(target);
        if (shouldAutoConfirm(target)) {
            try {
                await deps.confirmVirtualScreen(target);
            } catch {
                // Non-fatal: screen may have changed concurrently.
            }
        }
    };

    const syncVirtualScreen = async () => {
        const delays = deps.retryDelaysMs ?? DEFAULT_RETRY_DELAYS_MS;
        let lastError: unknown = null;
        for (let attempt = 0; attempt <= delays.length; attempt++) {
            try {
                const virtualScreen = await deps.getVirtualScreen();
                await navigateAndConfirm(virtualScreen?.name);
                return;
            } catch (err) {
                lastError = err;
                if (attempt < delays.length) {
                    await sleep(delays[attempt]);
                }
            }
        }
        if (lastError) {
            console.warn("[Router] Failed to sync virtualScreen after retries", lastError);
        }
    };

    // Register WebSocket listeners synchronously BEFORE any awaits so a fast 127.0.0.1
    // socketReady or early virtualScreen event can never be missed during boot.
    if (!deps.isStatic) {
        deps.listenAlways("socketReady", async () => {
            await syncVirtualScreen();
        });

        deps.listenAlways("virtualScreen", async (event: any) => {
            const action = event?.action;
            switch (action) {
                case "close":
                    await navigateAndConfirm("none");
                    break;
                case "open":
                    await navigateAndConfirm(event?.screenName);
                    break;
            }
        });
    }

    let metadata: AppBootstrapMetadata | null = null;
    try {
        metadata = await deps.getMetadata();
        const defaultSurfaceColor = metadata.colors.Tint;
        const theme = await deps.getTheme(metadata.id);
        deps.applyAccentColor(theme.colors.accent);
        deps.applyTintColor(defaultSurfaceColor, theme.colors.tint);

        deps.listenAlways("themeColorChange", (event: any) => {
            if (!metadata || event?.themeId !== metadata.id) {
                return;
            }
            switch (event.name) {
                case "Accent":
                    deps.applyAccentColor(event.value);
                    break;
                case "Tint":
                    deps.applyTintColor(defaultSurfaceColor, event.value);
                    break;
            }
        });
    } catch (err) {
        console.warn("[App] Theme metadata/colors initialization failed; continuing bootstrap", err);
    }

    try {
        await deps.insertPersistentData();
    } catch (err) {
        console.warn("[App] Persistent storage hydration failed; continuing bootstrap", err);
    }

    if (deps.isStatic) {
        return;
    }

    // Even if socketReady already fired before mount (socketOpen() === true) or is still
    // connecting, fetch the current virtualScreen over REST and confirm once mounted.
    await syncVirtualScreen();
}
