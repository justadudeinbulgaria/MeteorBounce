import {REST_BASE} from "./host";
import type {
    Account,
    ModuleCategory,
    Alignment,
    Browser,
    ClientInfo,
    ClientUpdate,
    ClientUpdateInstallResult,
    ClientUser,
    CompanionBatchResult,
    CompanionCompleteSetupResponse,
    CompanionModsSnapshot,
    CompanionOperationResult,
    CompanionSearchResponse,
    ConfigurableSetting,
    ModuleSetting,
    FileSelectDialog,
    FileSelectResult,
    GameWindow,
    GeneratorResult,
    HitResult,
    HudComponent,
    HudComponentCatalogEntry,
    McpConfigUpdate,
    McpStatusSnapshot,
    Metadata,
    MinecraftKeybind,
    Module,
    PersistentStorageItem,
    PlayerData,
    PrintableKey,
    Protocol,
    Proxy,
    RegistryItem,
    Server,
    Session,
    SplitCommandResult,
    SplitLaunchRequest,
    SplitLayoutUpdateRequest,
    SplitPeerCommand,
    SplitStatusSnapshot,
    Theme,
    VirtualScreen,
    World
} from "./types";
import type {LoadingSnapshot, PlayerInventory} from "./events";
import {isLoggingIn} from "../routes/menu/altmanager/altmanager_store";
import {replace} from "svelte-spa-router";

const API_BASE = `${REST_BASE}/api/v1`;

export async function getMetadata(): Promise<Metadata> {
    const response = await fetch(`metadata.json`);
    const data: Metadata = await response.json();

    return data;
}

export async function getModules(): Promise<Module[]> {
    const response = await fetch(`${API_BASE}/client/modules`);
    const data: [Module] = await response.json();

    return data;
}

export async function getActiveModules(): Promise<Module[]> {
    const response = await fetch(`${API_BASE}/client/modules/active`);
    const data: Module[] = await response.json();

    return data;
}

export async function getCategories(): Promise<ModuleCategory[]> {
    const response = await fetch(`${API_BASE}/client/modules/categories`);
    const data: ModuleCategory[] = await response.json();

    return data;
}

export async function getModule(name: string): Promise<Module> {
    const response = await fetch(`${API_BASE}/client/module/${name}`);
    const data = await response.json();

    return data;
}

export async function getModuleSettings(name: string): Promise<ConfigurableSetting> {
    const searchParams = new URLSearchParams({name});

    const response = await fetch(`${API_BASE}/client/modules/settings?${searchParams.toString()}`);
    const data = await response.json();

    return data;
}

/**
 * Saves a module's settings. With [onlySetting] just that setting is sent: the server leaves
 * every value the request does not name untouched, so changes made elsewhere are not overwritten.
 */
export async function setModuleSettings(name: string, settings: ConfigurableSetting, onlySetting?: ModuleSetting) {
    const searchParams = new URLSearchParams({name});
    const body = onlySetting ? {...settings, value: [onlySetting]} : settings;

    await fetch(`${API_BASE}/client/modules/settings?${searchParams.toString()}`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(body)
    });
}

export async function getSpooferSettings(): Promise<ConfigurableSetting> {
    const response = await fetch(`${API_BASE}/client/spoofer`);
    const data = await response.json();

    return data;
}

export async function setSpooferSettings(settings: ConfigurableSetting) {
    await fetch(`${API_BASE}/client/spoofer`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(settings)
    });
}

export async function getGlobalSettings(): Promise<ConfigurableSetting> {
    const response = await fetch(`${API_BASE}/client/global`);
    const data = await response.json();

    return data;
}

export async function setGlobalSettings(settings: ConfigurableSetting) {
    await fetch(`${API_BASE}/client/global`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(settings)
    });
}

/**
 * Turns a module on or off and returns its state afterwards: a module can refuse (not in a world,
 * or it opens a screen instead). Throws when the request fails.
 */
export async function setModuleEnabled(name: string, enabled: boolean): Promise<boolean> {
    const response = await fetch(`${API_BASE}/client/modules/toggle`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({
            name,
            enabled
        })
    });
    if (!response.ok) {
        throw new Error(`Toggling ${name} failed: ${response.status}`);
    }
    const text = await response.text();
    return text ? (JSON.parse(text).enabled ?? enabled) : enabled;
}

export async function getPersistentStorageItems(): Promise<PersistentStorageItem[]> {
    const response = await fetch(`${API_BASE}/client/localStorage/all`);
    const data: PersistentStorageItem[] = (await response.json()).items;

    return data;
}

export async function setPersistentStorageItems(items: PersistentStorageItem[]) {
    await fetch(`${API_BASE}/client/localStorage/all`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({items})
    })
}

export async function getVirtualScreen(): Promise<VirtualScreen> {
    const response = await fetch(`${API_BASE}/client/virtualScreen`);
    const data: VirtualScreen = await response.json();

    return data;
}

export async function confirmVirtualScreen(name: string) {
    await fetch(`${API_BASE}/client/virtualScreen`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name})
    });
}

export async function getLoadingState(): Promise<LoadingSnapshot> {
    const response = await fetch(`${API_BASE}/client/loading`);
    const data: LoadingSnapshot = await response.json();

    return data;
}

export async function postLoadingAction(action: "cancel" | "proceed"): Promise<boolean> {
    const response = await fetch(`${API_BASE}/client/loading/action`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({action})
    });

    return response.ok;
}

export async function getPlayerData(): Promise<PlayerData> {
    const response = await fetch(`${API_BASE}/client/player`);
    const data: PlayerData = await response.json();

    return data;
}

export async function openFileDialog(body: FileSelectDialog): Promise<FileSelectResult> {
    const response = await fetch(`${API_BASE}/client/fileDialog`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(body)
    });

    return await response.json();
}

export async function getPlayerInventory(): Promise<PlayerInventory> {
    const response = await fetch(`${API_BASE}/client/player/inventory`);
    const data: PlayerInventory = await response.json();

    return data;
}

export async function getCrosshairData(): Promise<HitResult> {
    const response = await fetch(`${API_BASE}/client/crosshair`);
    const data: HitResult = await response.json();

    return data;
}

export async function getPrintableKeyName(key: string): Promise<PrintableKey> {
    const searchParams = new URLSearchParams({key});

    const response = await fetch(`${API_BASE}/client/input?${searchParams.toString()}`);
    const data: PrintableKey = await response.json();

    return data;
}

export async function getMinecraftKeybinds(): Promise<MinecraftKeybind[]> {
    const response = await fetch(`${API_BASE}/client/keybinds`);
    const data: MinecraftKeybind[] = await response.json();

    return data;
}

export async function getRegistryItems(name: string): Promise<Record<string, RegistryItem>> {
    const response = await fetch(`${API_BASE}/client/registry/${name}`);
    const data: Record<string, RegistryItem> = await response.json();

    return data;
}

export async function getSession(): Promise<Session> {
    const response = await fetch(`${API_BASE}/client/session`);
    const data: Session = await response.json();

    return data;
}

export async function browse(target: string) {
    await fetch(`${API_BASE}/client/browse`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({target})
    });
}

export async function browsePath(path: string) {
    await fetch(`${API_BASE}/client/browsePath`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({path})
    });
}

export async function exitClient() {
    await fetch(`${API_BASE}/client/exit`, {
        method: "POST"
    });
}

export async function openScreen(name: string) {
    await fetch(`${API_BASE}/client/screen`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name})
    });
}

export async function deleteScreen() {
    await fetch(`${API_BASE}/client/screen`, {
        method: "DELETE"
    });
}

export async function getServers(): Promise<Server[]> {
    const response = await fetch(`${API_BASE}/client/servers`);
    const data: Server[] = await response.json();

    return data;
}

export async function getLanServers(): Promise<Server[]> {
    const response = await fetch(`${API_BASE}/client/servers/lan`);

    if (!response.ok) {
        return [];
    }

    const data: Server[] = await response.json();

    return data;
}

export async function connectToServer(address: string) {
    await fetch(`${API_BASE}/client/servers/connect`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({address})
    });
}

export async function removeServer(id: number) {
    await fetch(`${API_BASE}/client/servers/remove`, {
        method: "DELETE",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    });
}

export async function addServer(name: string, address: string, resourcePackPolicy: string) {
    await fetch(`${API_BASE}/client/servers/add`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name, address, resourcePackPolicy})
    });
}

export async function editServer(id: number, name: string, address: string, resourcePackPolicy: string) {
    await fetch(`${API_BASE}/client/servers/edit`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id, name, address, resourcePackPolicy})
    });
}

export async function orderServers(order: number[]) {
    await fetch(`${API_BASE}/client/servers/order`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({order})
    });
}

export async function getProtocols(): Promise<Protocol[]> {
    const response = await fetch(`${API_BASE}/client/protocols`);
    const data: Protocol[] = await response.json();

    return data;
}

export async function getSelectedProtocol(): Promise<Protocol> {
    const response = await fetch(`${API_BASE}/client/protocols/protocol`);
    const data: Protocol = await response.json();

    return data;
}

export async function setSelectedProtocol(protocol: Protocol) {
    await fetch(`${API_BASE}/client/protocols/protocol`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({version: protocol.version, name: protocol.name})
    });
}

export async function restoreSession() {
    isLoggingIn.set(true);
    await fetch(`${API_BASE}/client/account/restore`, {
        method: "POST",
    }).finally(() => isLoggingIn.set(false));
}

export async function orderAccounts(order: number[]) {
    await fetch(`${API_BASE}/client/accounts/order`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({order})
    });
}


export async function addCrackedAccount(username: string, online: boolean) {
    await fetch(`${API_BASE}/client/accounts/new/cracked`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({username, online})
    });
}

export async function addSessionAccount(token: string) {
    await fetch(`${API_BASE}/client/accounts/new/session`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({token})
    });
}

export async function addAlteningAccount(token: string) {
    await fetch(`${API_BASE}/client/accounts/new/altening`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({token})
    });
}

export async function addMicrosoftAccountWebView() {
    await fetch(`${API_BASE}/client/accounts/new/microsoft/webview`, {
        method: "POST",
    });
}

export async function addMicrosoftAccountDeviceCode() {
    await fetch(`${API_BASE}/client/accounts/new/microsoft/device-code`, {
        method: "POST",
    });
}

export async function addMicrosoftAccountDeviceCodeCopyUrl() {
    await fetch(`${API_BASE}/client/accounts/new/microsoft/device-code/clipboard`, {
        method: "POST",
    });
}

export async function addMicrosoftAccountCredentials(email: string, password: string) {
    await fetch(`${API_BASE}/client/accounts/new/microsoft/credentials`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({email, password})
    });
}

export async function setAccountFavorite(id: number, favorite: boolean) {
    if (favorite) {
        await fetch(`${API_BASE}/client/account/favorite`, {
            method: "PUT",
            headers: {
                "Content-Type": "application/json"
            },
            body: JSON.stringify({id})
        });
    } else {
        await fetch(`${API_BASE}/client/account/favorite`, {
            method: "DELETE",
            headers: {
                "Content-Type": "application/json"
            },
            body: JSON.stringify({id})
        });
    }
}

export async function removeAccount(id: number) {
    await fetch(`${API_BASE}/client/account`, {
        method: "DELETE",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    });
}

export async function loginToAccount(id: number) {
    isLoggingIn.set(true);
    await fetch(`${API_BASE}/client/account/login`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    }).finally(() => isLoggingIn.set(false));
}

export async function directLoginToCrackedAccount(username: string, online: boolean) {
    isLoggingIn.set(true);
    await fetch(`${API_BASE}/client/account/login/cracked`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({username, online})
    }).finally(() => isLoggingIn.set(false));
}

export async function directLoginToSessionAccount(token: string) {
    isLoggingIn.set(true);
    await fetch(`${API_BASE}/client/account/login/session`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({token})
    }).finally(() => isLoggingIn.set(false));
}

export async function getAccounts(): Promise<Account[]> {
    const response = await fetch(`${API_BASE}/client/accounts`);
    const data: Account[] = await response.json();

    return data;
}

export async function getWorlds(): Promise<World[]> {
    const response = await fetch(`${API_BASE}/client/worlds`);
    const data: World[] = await response.json();

    return data;
}

export async function openWorld(name: string) {
    const response = await fetch(`${API_BASE}/client/worlds/join`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name})
    });
}

export async function editWorld(name: string) {
    const response = await fetch(`${API_BASE}/client/worlds/edit`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name})
    });
}

export async function removeWorld(name: string) {
    const response = await fetch(`${API_BASE}/client/worlds/delete`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({name})
    });
}

export async function getProxies(): Promise<Proxy[]> {
    const response = await fetch(`${API_BASE}/client/proxies`);
    const data: Proxy[] = await response.json();

    return data;
}

export async function checkProxy(id: number) {
    await fetch(`${API_BASE}/client/proxies/check`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    });
}

export async function getCurrentProxy(): Promise<Proxy | null> {
    const response = await fetch(`${API_BASE}/client/proxy`);

    if (response.status !== 200) {
        return null;
    }

    const data: Proxy = await response.json();

    return data;
}

export async function disconnectFromProxy() {
    await fetch(`${API_BASE}/client/proxy`, {
        method: "DELETE",
    });
}

export async function setProxyFavorite(id: number, favorite: boolean) {
    if (favorite) {
        await fetch(`${API_BASE}/client/proxies/favorite`, {
            method: "PUT",
            headers: {
                "Content-Type": "application/json"
            },
            body: JSON.stringify({id})
        });
    } else {
        await fetch(`${API_BASE}/client/proxies/favorite`, {
            method: "DELETE",
            headers: {
                "Content-Type": "application/json"
            },
            body: JSON.stringify({id})
        });
    }
}

export async function addProxy(host: string, port: number, username: string, password: string, type: string, forwardAuthentication: boolean) {
    await fetch(`${API_BASE}/client/proxies/add`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({host, port, username, password, type, forwardAuthentication})
    });
}

export async function editProxy(id: number, host: string, port: number, username: string, password: string, type: string, forwardAuthentication: boolean) {
    await fetch(`${API_BASE}/client/proxies/edit`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id, host, port, username, password, type, forwardAuthentication})
    })
}

export async function addProxyFromClipboard() {
    await fetch(`${API_BASE}/client/proxies/add/clipboard`, {
        method: "POST"
    });
}

export async function removeProxy(id: number) {
    await fetch(`${API_BASE}/client/proxies/remove`, {
        method: "DELETE",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    });
}

export async function connectToProxy(id: number) {
    await fetch(`${API_BASE}/client/proxy`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({id})
    });
}

export async function getGameWindow(): Promise<GameWindow> {
    const response = await fetch(`${API_BASE}/client/window`);
    const data: GameWindow = await response.json();

    return data;
}

/** Puts every HUD component (native and theme) back in its default place */
export async function resetHudLayout(): Promise<void> {
    const response = await fetch(`${API_BASE}/client/components/reset-layout`, {method: "POST"});
    if (!response.ok) {
        throw new Error(`Reset layout failed: ${response.status}`);
    }
}

export async function setHudEditorSelected(selected: boolean): Promise<void> {
    await fetch(`${API_BASE}/client/hud-editor`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({selected})
    });
}

/**
 * @param id Use the ID from [getMetadata].
 */
export async function getTheme(id: string): Promise<Theme> {
    const response = await fetch(`${API_BASE}/client/theme/${id}`);
    return await response.json();
}

/**
 * @param id Use the ID from [getMetadata].
 */
export async function getComponents(id: string): Promise<HudComponent[]> {
    const response = await fetch(`${API_BASE}/client/components/${id}`);
    return await response.json();
}

export async function getNativeComponents(): Promise<HudComponent[]> {
    const response = await fetch(`${API_BASE}/client/components/native`);
    return await response.json();
}

export async function getComponentCatalog(id: string): Promise<HudComponentCatalogEntry[]> {
    const response = await fetch(`${API_BASE}/client/components/${id}/catalog`);
    return await response.json();
}

export async function addComponent(id: string): Promise<void> {
    const response = await fetch(`${API_BASE}/client/components/${id}`, {
        method: "POST"
    });

    if (!response.ok) {
        throw new Error("Failed to add HUD component");
    }
}

export async function setComponentAlignment(id: string, alignment: Alignment): Promise<void> {
    await fetch(`${API_BASE}/client/components/${id}/alignment`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(alignment)
    });
}

export async function bringComponentToFront(id: string): Promise<number> {
    const response = await fetch(`${API_BASE}/client/components/${id}/z-index`, {
        method: "POST"
    });

    const data: { zIndex: number } = await response.json();
    return data.zIndex;
}

export async function getComponentSettings(id: string): Promise<ConfigurableSetting> {
    const response = await fetch(`${API_BASE}/client/components/${id}/settings`);
    return await response.json();
}

export function getComponentFileUrl(id: string, cacheKey?: string): string {
    const url = `${API_BASE}/client/components/${id}/file`;
    return cacheKey === undefined ? url : `${url}?v=${encodeURIComponent(cacheKey)}`;
}

export async function setComponentSettings(id: string, settings: ConfigurableSetting): Promise<void> {
    await fetch(`${API_BASE}/client/components/${id}/settings`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(settings)
    });
}

export async function getClientInfo(): Promise<ClientInfo> {
    const response = await fetch(`${API_BASE}/client/info`);
    const data: ClientInfo = await response.json();

    return data;
}

export async function getClientUpdate(): Promise<ClientUpdate> {
    const response = await fetch(`${API_BASE}/client/update`);
    if (!response.ok) {
        throw new Error(`Fetching client update failed: ${response.status}`);
    }
    const data: ClientUpdate = await response.json();

    return data;
}

export async function installClientUpdate(): Promise<ClientUpdateInstallResult> {
    const response = await fetch(`${API_BASE}/client/update/install`, {
        method: "POST",
    });
    if (!response.ok) {
        throw new Error(`Installing client update failed: ${response.status}`);
    }
    const data: ClientUpdateInstallResult = await response.json();

    return data;
}

export async function getCompanionMods(refresh = false): Promise<CompanionModsSnapshot> {
    const suffix = refresh ? "?refresh=true" : "";
    const response = await fetch(`${API_BASE}/client/companions${suffix}`);
    if (!response.ok) {
        throw new Error(`Fetching companion mods failed: ${response.status}`);
    }
    const data: CompanionModsSnapshot = await response.json();
    return data;
}

export async function searchCompanionMods(query: string, limit = 20): Promise<CompanionSearchResponse> {
    const params = new URLSearchParams({
        q: query,
        limit: String(limit)
    });
    const response = await fetch(`${API_BASE}/client/companions/search?${params.toString()}`);
    if (!response.ok) {
        throw new Error(`Searching companion mods failed: ${response.status}`);
    }
    const data: CompanionSearchResponse = await response.json();
    return data;
}

export async function installCompanionMods(
    projectIds: string[],
    markSetupCompleted = false
): Promise<CompanionBatchResult> {
    const response = await fetch(`${API_BASE}/client/companions/install`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({projectIds, markSetupCompleted})
    });
    if (!response.ok) {
        throw new Error(`Installing companion mods failed: ${response.status}`);
    }
    const data: CompanionBatchResult = await response.json();
    return data;
}

export async function removeCompanionMod(
    projectId: string,
    force = false
): Promise<CompanionOperationResult> {
    const response = await fetch(`${API_BASE}/client/companions/remove`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({projectId, force})
    });
    if (!response.ok) {
        throw new Error(`Removing companion mod failed: ${response.status}`);
    }
    const data: CompanionOperationResult = await response.json();
    return data;
}

export async function completeCompanionSetup(): Promise<CompanionCompleteSetupResponse> {
    const response = await fetch(`${API_BASE}/client/companions/complete-setup`, {
        method: "POST"
    });
    if (!response.ok) {
        throw new Error(`Completing companion setup failed: ${response.status}`);
    }
    const data: CompanionCompleteSetupResponse = await response.json();
    return data;
}

export async function openCompanionModsFolder(): Promise<void> {
    const response = await fetch(`${API_BASE}/client/companions/open-mods-folder`, {
        method: "POST"
    });
    if (!response.ok) {
        throw new Error(`Opening mods folder failed: ${response.status}`);
    }
}

export async function reconnectToServer() {
    await fetch(`${API_BASE}/client/reconnect`, {
        method: "POST",
    });
}

export async function toggleBackgroundShaderEnabled() {
    await fetch(`${API_BASE}/client/shader`, {
        method: "POST",
    });
}

export async function getMenuMusicState(): Promise<{ enabled: boolean; playing: boolean }> {
    const response = await fetch(`${API_BASE}/client/menuMusic`);
    return await response.json();
}

export async function toggleMenuMusicEnabled(): Promise<{ enabled: boolean }> {
    const response = await fetch(`${API_BASE}/client/menuMusic`, {
        method: "POST",
    });
    return await response.json();
}

export async function toggleBasicMode() {
    await fetch(`${API_BASE}/client/basic-mode`, {
        method: "POST",
    });
}

export async function getBrowser(): Promise<Browser> {
    const response = await fetch(`${API_BASE}/client/browser`);
    const data: Browser = await response.json();

    return data;
}

export async function browserNavigate(url: string) {
    await fetch(`${API_BASE}/client/browser/navigate`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({url})
    })
}

export async function browserGoForward() {
    await fetch(`${API_BASE}/client/browser/forward`, {
        method: "POST",
    });
}

export async function browserGoBack() {
    await fetch(`${API_BASE}/client/browser/back`, {
        method: "POST",
    });
}

export async function browserReload() {
    await fetch(`${API_BASE}/client/browser/reload`, {
        method: "POST",
    });
}

export async function browserForceReload() {
    await fetch(`${API_BASE}/client/browser/forceReload`, {
        method: "POST",
    });
}

export async function browserClose() {
    await fetch(`${API_BASE}/client/browser/close`, {
        method: "POST",
    });
}

export async function randomUsername(): Promise<string> {
    let response = await fetch(`${API_BASE}/client/account/random-name`, {
        method: "POST",
    });
    let data: GeneratorResult = await response.json();

    return data.name;
}

let lastTypingState: boolean | null = null;

/** [force] sends even when the state seems unchanged, e.g. when a screen opens (the server resets it) */
export async function setTyping(typing: boolean, force = false) {
    if (typing === lastTypingState && !force) return;
    lastTypingState = typing;
    await fetch(`${API_BASE}/client/typing`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify({typing})
    });
}

export async function getClientUser(): Promise<ClientUser | null> {
    const response = await fetch(`${API_BASE}/client/user`);

    if (!response.ok) {
        if (response.status === 401) {
            return null;
        }
        throw new Error(`Failed to get client user: ${response.status} ${response.statusText}`);
    }

    const data: ClientUser = await response.json();
    return data;
}

export async function loginClientUser() {
    await fetch(`${API_BASE}/client/user/login`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        }
    });
}

export async function logoutClientUser() {
    await fetch(`${API_BASE}/client/user/logout`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json"
        }
    });
}

export function itemTextureUrl(identifier: string) {
    return `${API_BASE}/client/resource/itemTexture?id=${identifier}`
}

export function effectTextureUrl(effectId: string) {
    return `${API_BASE}/client/resource/effectTexture?id=${effectId}`
}

export interface InterconnectMember {
    name: string;
    engine: "LIQUIDBOUNCE" | "METEOR" | "WURST" | "CEV" | "THUNDER" | "ANUBIS" | "SCRIPT";
    enabled: boolean;
}

export interface InterconnectFamily {
    id: string;
    displayName: string;
    multiDeploy: boolean;
    syncOptions: boolean;
    members: InterconnectMember[];
    activeMembers: string[];
    activeCount: number;
    totalMembers: number;
}

export interface ResourceConflict {
    resource: string;
    effect: string;
    modules: string[];
}

export interface KeybindConflict {
    key: string;
    togglesTwice: boolean;
    bindings: string[];
}

export interface SmartStatus {
    activity: string;
    danger: string;
    dangerReasons: string[];
    nearbyThreats: number;
    conflicts: ResourceConflict[];
    keybindConflicts: KeybindConflict[];
    quarantined: Record<string, string>;
}

/** Smart layer state (activity, danger, cross-engine conflicts); null if unavailable. */
export async function getSmartStatus(): Promise<SmartStatus | null> {
    try {
        const response = await fetch(`${API_BASE}/client/bridge/status`);
        if (!response.ok) return null;
        return (await response.json()).smart ?? null;
    } catch {
        return null;
    }
}

export async function getInterconnectFamilies(): Promise<InterconnectFamily[]> {
    try {
        const response = await fetch(`${API_BASE}/client/interconnect/families`);
        if (!response.ok) return [];
        return await response.json();
    } catch {
        return [];
    }
}

export async function getInterconnectFamily(moduleOrId: string): Promise<InterconnectFamily | null> {
    try {
        const response = await fetch(`${API_BASE}/client/interconnect/family?module=${encodeURIComponent(moduleOrId)}`);
        if (!response.ok) return null;
        return await response.json();
    } catch {
        return null;
    }
}

export async function setFamilyMultiDeploy(family: string, enabled: boolean): Promise<any> {
    const response = await fetch(`${API_BASE}/client/interconnect/multi-deploy`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ family, enabled })
    });
    return await response.json();
}

export async function setFamilySyncOptions(
    family: string,
    enabled?: boolean,
    triggerNow?: boolean,
    sourceModule?: string
): Promise<any> {
    const response = await fetch(`${API_BASE}/client/interconnect/sync-options`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ family, enabled, triggerNow, sourceModule })
    });
    return await response.json();
}

export async function deployFamilyTogether(family: string): Promise<any> {
    const response = await fetch(`${API_BASE}/client/interconnect/deploy-together`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ family })
    });
    return await response.json();
}

export async function disarmFamily(family: string): Promise<any> {
    const response = await fetch(`${API_BASE}/client/interconnect/disarm`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ family })
    });
    return await response.json();
}

async function requestMcpStatus(path: string, init?: RequestInit): Promise<McpStatusSnapshot> {
    const response = await fetch(`${API_BASE}${path}`, init);
    if (!response.ok) {
        let detail = `HTTP ${response.status}`;
        try {
            const payload = await response.json() as { reason?: string; error?: string; message?: string };
            detail = payload.reason || payload.error || payload.message || detail;
        } catch {
            // Fall back to HTTP status when error body is not JSON
        }
        throw new Error(`MCP request failed (${detail})`);
    }
    return await response.json() as McpStatusSnapshot;
}

export async function getMcpStatus(): Promise<McpStatusSnapshot> {
    return requestMcpStatus("/client/mcp/status");
}

export async function updateMcpConfig(config: McpConfigUpdate): Promise<McpStatusSnapshot> {
    return requestMcpStatus("/client/mcp/config", {
        method: "PUT",
        headers: {
            "Content-Type": "application/json"
        },
        body: JSON.stringify(config)
    });
}

export async function unlockAllMcpSession(): Promise<McpStatusSnapshot> {
    return requestMcpStatus("/client/mcp/unlock-all", {
        method: "POST"
    });
}

export async function killMcpAgent(): Promise<McpStatusSnapshot> {
    return requestMcpStatus("/client/mcp/kill", {
        method: "POST"
    });
}

export async function resumeMcpAgent(): Promise<McpStatusSnapshot> {
    return requestMcpStatus("/client/mcp/resume", {
        method: "POST"
    });
}

async function requestSplitJson<T>(path: string, init?: RequestInit): Promise<T> {
    const response = await fetch(`${API_BASE}${path}`, init);
    if (!response.ok) {
        let detail = `HTTP ${response.status}`;
        try {
            const text = await response.text();
            if (text) {
                try {
                    const payload = JSON.parse(text) as { reason?: string; error?: string; message?: string };
                    detail = payload.reason || payload.error || payload.message || text;
                } catch {
                    detail = text;
                }
            }
        } catch {
            // Fall back to HTTP status when error body cannot be read
        }
        throw new Error(`Split request failed (${detail})`);
    }
    return await response.json() as T;
}

export async function getSplitStatus(): Promise<SplitStatusSnapshot> {
    return requestSplitJson<SplitStatusSnapshot>("/client/split/status");
}

export async function launchSplitClient(req: SplitLaunchRequest): Promise<SplitStatusSnapshot> {
    return requestSplitJson<SplitStatusSnapshot>("/client/split/launch", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(req),
    });
}

export async function updateSplitLayout(req: SplitLayoutUpdateRequest): Promise<SplitStatusSnapshot> {
    return requestSplitJson<SplitStatusSnapshot>("/client/split/layout", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(req),
    });
}

export async function swapSplitFocus(): Promise<SplitCommandResult> {
    return requestSplitJson<SplitCommandResult>("/client/split/swap-focus", {
        method: "POST",
    });
}

export async function joinCurrentWorldOnSplit(
    openLocalLanIfSingleplayer = false,
): Promise<SplitCommandResult> {
    return requestSplitJson<SplitCommandResult>("/client/split/join-current", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ openLocalLanIfSingleplayer }),
    });
}

export async function vaultLoginOnSplit(): Promise<SplitCommandResult> {
    return requestSplitJson<SplitCommandResult>("/client/split/vault-login", {
        method: "POST",
    });
}

export async function sendSplitCommand(cmd: SplitPeerCommand): Promise<SplitCommandResult> {
    return requestSplitJson<SplitCommandResult>("/client/split/command", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(cmd),
    });
}

export async function createSplitPairCode(): Promise<SplitStatusSnapshot> {
    return requestSplitJson<SplitStatusSnapshot>("/client/split/pair/create", {
        method: "POST",
    });
}

export async function redeemSplitPairCode(
    primaryPort: number,
    code: string,
): Promise<SplitCommandResult> {
    return requestSplitJson<SplitCommandResult>("/client/split/pair/redeem", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ primaryPort, code }),
    });
}

export async function closeSplitClient(killProcess = true): Promise<SplitStatusSnapshot> {
    return requestSplitJson<SplitStatusSnapshot>("/client/split/close", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ killProcess }),
    });
}
