export interface Metadata {
    id: string;
    name: string;
    version: string;
    authors: string[];
    colors: {
        Accent: string;
        Tint: string;
    }
    screens: string[];
    overlays: string[];
    components: string[];
    fonts: string[];
    backgrounds: {
        name: string;
        types: string[];
    }[];
}

export interface ModuleCategory {
    name: string;
    icon: string | null;
}

/** The engine a module comes from, as the server reports it */
export type ModuleEngineId = "lb" | "meteor" | "wurst" | "cev" | "thunder" | "anubis";

export interface Module {
    name: string;
    category: string;
    engine: ModuleEngineId;
    keyBind: InputBind;
    enabled: boolean;
    description: string;
    hidden: boolean;
    aliases: string[];
    tag: string | null;
    isCev?: boolean;
    isThunder?: boolean;
    isAnubis?: boolean;
    isSmart?: boolean;
    hasSettings?: boolean;
}

export interface GroupedModules {
    [category: string]: Module[]
}

export type ModuleSetting =
    BlocksSetting
    | BooleanSetting
    | FloatSetting
    | FloatRangeSetting
    | IntSetting
    | IntRangeSetting
    | ChoiceSetting
    | ChooseSetting
    | MultiChooseSetting
    | ListSetting
    | RegistryListSetting
    | ItemListSetting
    | RegistryMutableListSetting
    | ConfigurableSetting
    | TogglableSetting
    | ColorSetting
    | TextSetting
    | BindSetting
    | Vec2Setting
    | Vec3Setting
    | KeySetting
    | FileSetting
    | CurveSetting;

export type File = string;

export type FileDialogMode = "OPEN_FILE" | "OPEN_FOLDER" | "SAVE_FILE";

export interface FileSelectDialog {
    mode: FileDialogMode;
    supportedExtensions: string[] | undefined;
}

export interface FileSelectResult {
    file: File | undefined;
}

export interface Setting<V> {
    valueType: string;
    name: string;
    value: V;
    description: string | undefined;
    key: string | undefined;
}

export interface FileSetting extends Setting<File> {
    dialogMode: FileDialogMode;
    supportedExtensions: string[] | undefined;
}

export interface CurveSetting extends Setting<Vec2[]> {
    xAxis: {
        label: string;
        range: Range;
    },
    yAxis: {
        label: string;
        range: Range;
    }
    tension: number;
}

export interface BlocksSetting extends Setting<string[]> {
}

export interface KeySetting extends Setting<string> {
}

export interface BindSetting extends Setting<InputBind> {
    defaultValue: InputBind;
}

export interface TextSetting extends Setting<string> {
}

export interface Vec2Setting extends Setting<Vec2> {
}

export interface Vec3Setting extends Setting<Vec3> {
    useLocateButton: boolean;
}

export interface ColorSetting extends Setting<number> {
}

export interface BooleanSetting extends Setting<boolean> {
}

export interface FloatSetting extends Setting<number> {
    range: Range;
    suffix: string;
}

export interface FloatRangeSetting extends Setting<Range> {
    range: Range;
    suffix: string;
}

export interface IntSetting extends Setting<number> {
    range: Range;
    suffix: string;
}

export interface IntRangeSetting extends Setting<Range> {
    range: Range;
    suffix: string;
}

export interface ChoiceSetting extends Setting<ModuleSetting[]> {
    active: string;
    choices: { [name: string]: ModuleSetting }
}

export interface ChooseSetting extends Setting<string> {
    choices: string[];
}

export interface MultiChooseSetting extends Setting<string[]> {
    choices: string[];
    canBeNone: boolean;
    isOrderSensitive: boolean;
}

export interface ListSetting extends Setting<string[]> {
    innerValueType: string;
}

export interface RegistryListSetting extends ListSetting {
    registry: string;
}

export interface RegistryMutableListSetting extends Setting<string[]> {
    registry: string;
}

export interface ItemListSetting extends ListSetting {
    items: NamedItem[];
}

export interface NamedItem {
    name: string;
    value: string;
    icon: string | undefined;
}

export interface ConfigurableSetting extends Setting<ModuleSetting[]> {
}

export interface TogglableSetting extends Setting<ModuleSetting[]> {
}

export interface InputBind {
    boundKey: string;
    action: BindAction;
    modifiers: BindModifier[];
}

export type BindAction = "Toggle" | "Hold" | "Smart";

export type BindModifier = "Shift" | "Control" | "Alt" | "Super";

export interface PersistentStorageItem {
    key: string;
    value: string;
}

export interface VirtualScreen {
    name: string;
}

export interface Scoreboard {
    header: TextComponent;
    entries: {
        name: TextComponent;
        score: TextComponent;
    }[];
}

export interface PlayerData {
    username: string;
    uuid: string;
    position: Vec3;
    blockPosition: Vec3;
    velocity: Vec3;
    selectedSlot: number;
    gameMode: string;
    health: number,
    actualHealth: number;
    maxHealth: number;
    absorption: number;
    yaw: number;
    pitch: number;
    armor: number;
    food: number;
    air: number;
    maxAir: number;
    experienceLevel: number;
    experienceProgress: number;
    effects: StatusEffect[];
    mainHandStack: ItemStack;
    offHandStack: ItemStack;
    armorItems: ItemStack[];
    scoreboard: Scoreboard;
}

export interface StatusEffect {
    effect: string;
    localizedName: string;
    duration: number;
    amplifier: number;
    ambient: boolean;
    infinite: boolean;
    visible: boolean;
    showIcon: boolean;
    color: number;
}

export interface Vec2 extends Vec<"x" | "y"> {
}

export interface Vec3 extends Vec<"x" | "y" | "z"> {
}

export type VecAxis = "x" | "y" | "z" | "w";

export type Vec<D extends VecAxis> = Record<D, number>;

export interface ItemStack {
    identifier: string;
    count: number;
    damage: number;
    maxDamage: number;
    displayName: TextComponent | string;
    enchantments?: Record<string, number>;
}

export interface PrintableKey {
    translationKey: string;
    localized: string;
}

export interface MinecraftKeybind {
    bindName: string;
    key: PrintableKey;
}

export interface Session {
    username: string;
    type: string;
    service: string;
    avatar: string;
    online: boolean;
    uuid: string;
}

export interface Server {
    id: number;
    address: string;
    icon: string;
    label: TextComponent | string;
    players: {
        max: number;
        online: number;
    };
    name: string;
    online: boolean;
    playerCountLabel: string;
    protocolVersion: number;
    version: string;
    ping: number;
    resourcePackPolicy: string;
    lan?: boolean;
    forcedProtocol?: {
        name: string;
        version: number;
        isAutoDetect?: boolean;
        isBedrock?: boolean;
    } | null;
    translatingProtocol?: {
        name: string;
        version: number;
        isBedrock?: boolean;
    } | null;
}

export interface TextComponent {
    type?: string;
    extra?: (TextComponent | string)[];
    color: string;
    bold?: boolean;
    italic?: boolean;
    underlined?: boolean;
    strikethrough?: boolean;
    obfuscated?: boolean;
    font?: string;
    text: string;
}

export interface Protocol {
    name: string;
    version: number;
    type?: string;
    isAutoDetect?: boolean;
    isBedrock?: boolean;
    isNative?: boolean;
}

export interface Account {
    avatar: string;
    favorite: boolean;
    id: number;
    type: string;
    username: string;
    uuid: string;
}

export interface World {
    id: number;
    name: string;
    displayName: string;
    lastPlayed: number;
    gameMode: string;
    difficulty: string;
    icon: string | undefined;
    hardcore: boolean;
    commandsAllowed: boolean;
    version: string;
}

export interface Proxy {
    id: number;
    host: string;
    port: number;
    type: 'HTTP' | 'SOCKS4' | 'SOCKS5';
    forwardAuthentication: boolean;
    resolveDnsRemotely?: boolean;
    hasCredentials?: boolean;
    username?: string;
    lastPingMs?: number | null;
    bypassed?: boolean;
    bypassReason?: string | null;
    favorite: boolean;
    credentials?: {
        username: string;
        password: string;
    } | undefined;
    ipInfo?: {
        city?: string;
        country?: string;
        ip: string;
        loc?: string;
        org?: string;
        postal?: string;
        region?: string;
        timezone?: string;
    } | undefined;
}

export interface ProxySettings {
    proxyServerListPings: boolean;
    allowDirectBedrockBypass: boolean;
    lookupIpInfo: boolean;
    probeTarget: string;
}

export interface GameWindow {
    width: number;
    height: number;
    scaledWidth: number;
    scaledHeight: number;
    scaleFactor: number;
    guiScale: number;
}

export interface Theme {
    name: string;
    id: string;
    colors: {
        accent: number;
        tint: number;
    };
    settings: { [name: string]: any };
}

export interface HudComponent {
    name: string;
    description: string;
    id: string;
    settings: { [name: string]: any };
    width?: number;
    height?: number;
    /** Native cards: where auto-stack draws the card when that differs from its stored alignment */
    placedAlignment?: Alignment;
}

export interface HudComponentCatalogEntry {
    name: string;
    description: string;
    id: string;
    singleton: boolean;
    canAdd: boolean;
}

export interface Alignment {
    horizontalAlignment: HorizontalAlignment;
    verticalAlignment: VerticalAlignment;
    horizontalOffset: number;
    verticalOffset: number;
}

export enum HorizontalAlignment {
    LEFT = "Left",
    RIGHT = "Right",
    CENTER = "Center",
    CENTER_TRANSLATED = "CenterTranslated",
}

export enum VerticalAlignment {
    TOP = "Top",
    BOTTOM = "Bottom",
    CENTER = "Center",
    CENTER_TRANSLATED = "CenterTranslated",
}

export type OS = "linux" | "solaris" | "windows" | "mac" | "unknown";

export interface ClientInfo {
    os: OS;
    gameVersion: string;
    clientVersion: string;
    clientName: string;
    development: boolean;
    fps: number;
    gameDir: File;
    clientDir: File;
    inGame: boolean;
    viaFabricPlus: boolean;
    hasProtocolHack: boolean;
    githubConfigured?: boolean;
}

export interface ClientUpdateInstallResult {
    status: "installed" | "manual_swap_required" | "failed";
    message: string;
    stagedPath?: string;
    requiresManualSwap: boolean;
}

export interface ClientUpdateInfo {
    buildId?: number;
    commitId?: string;
    branch?: string;
    clientVersion?: string;
    minecraftVersion?: string;
    release: boolean;
    verified?: boolean;
    keyFingerprint?: string;
    jarName?: string;
    jarSizeBytes?: number;
    date: string;
    message: string;
    url: string;
}

export interface ClientUpdate {
    development: boolean;
    commit: string;
    installState?: ClientUpdateInstallResult;
    update: ClientUpdateInfo | undefined;
}

export interface Browser {
    url: string
}

export interface HitResult {
    type: "block" | "entity" | "miss";
    pos: Vec3;
}

export interface BlockHitResult extends HitResult {
    blockPos: Vec3;
    side: string;
    isInsideBlock: boolean;
}

export interface EntityHitResult extends HitResult {
    entityName: string;
    entityType: string;
    entityPos: Vec3;
}

export interface GeneratorResult {
    name: string;
}

export interface Screen {
    class: string,
    title: string,
}

export interface ClientUser {
    userId: string;
    email: string;
    name: string | null;
    nickname: string | null;
    groups: string[];
    premium: boolean;
    admin: boolean;
}

export interface RegistryItem {
    name: string;
    icon: string | undefined;
}

export interface Range {
    from: number;
    to: number;
}

export interface BedState {
    block: string;
    trackedBlockPos: Vec3;
    pos: Vec3;
    surroundingBlocks: SurroundingBlock[];
    compactSurroundingBlocks: SurroundingBlock[];
}

export interface SurroundingBlock {
    block: string;
    count: number;
    layer: number;
}

type MouseKeyName =
    | "left"
    | "right"
    | "middle"
    | "4"
    | "5"
    | "6"
    | "7"
    | "8";

type KeyboardKeyName =
    | "unknown"
    | "0" | "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9"
    | "a" | "b" | "c" | "d" | "e" | "f" | "g" | "h" | "i" | "j"
    | "k" | "l" | "m" | "n" | "o" | "p" | "q" | "r" | "s" | "t"
    | "u" | "v" | "w" | "x" | "y" | "z"
    | `f${1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12 | 13 | 14 | 15 | 16 | 17 | 18 | 19 | 20 | 21 | 22 | 23 | 24 | 25}`
    | "escape"
    | "enter"
    | "tab"
    | "space"
    | "backspace"
    | "caps.lock"
    | "left.shift" | "right.shift"
    | "left.control" | "right.control"
    | "left.alt" | "right.alt"
    | "left.win" | "right.win"
    | "menu"
    | "print.screen"
    | "scroll.lock"
    | "pause"
    | "insert"
    | "delete"
    | "home"
    | "end"
    | "page.up" | "page.down"
    | "up" | "down" | "left" | "right"
    | "num.lock"
    | "keypad.0" | "keypad.1" | "keypad.2" | "keypad.3"
    | "keypad.4" | "keypad.5" | "keypad.6" | "keypad.7"
    | "keypad.8" | "keypad.9"
    | "keypad.add" | "keypad.subtract"
    | "keypad.multiply" | "keypad.divide"
    | "keypad.enter" | "keypad.decimal" | "keypad.equal"
    | "semicolon" | "equal" | "comma"
    | "minus" | "period" | "slash"
    | "grave.accent" | "left.bracket" | "backslash"
    | "right.bracket" | "apostrophe"
    | "world.1" | "world.2";

export type MinecraftMouseKey = `key.mouse.${MouseKeyName}`;
export type MinecraftKeyboardKey = `key.keyboard.${KeyboardKeyName}`;
export type MinecraftKey = MinecraftMouseKey | MinecraftKeyboardKey;

export type CompanionModTier = "tested" | "curated" | "unverified";

export type CompanionCatalogSource = "signed_remote" | "bundled" | string;

export interface CompanionCatalogMod {
    slug: string;
    projectId: string;
    fabricModId: string;
    name: string;
    summary: string;
    category: string;
    tier: CompanionModTier;
    defaultSelected: boolean;
    integrationNote?: string | null;
    installed: boolean;
    installedExternally: boolean;
    managed: boolean;
    installedVersion?: string | null;
    latestVersion?: string | null;
    latestFileName?: string | null;
    latestSizeBytes?: number | null;
    updateAvailable: boolean;
    autoDependencies: string[];
}

export interface ManagedCompanionMod {
    projectId: string;
    slug: string;
    name: string;
    fabricModId?: string | null;
    fileName: string;
    versionId: string;
    versionNumber: string;
    tier: CompanionModTier | string;
    requiredBy: string[];
    installedAt: string;
    loaded: boolean;
    latestVersion?: string | null;
    updateAvailable: boolean;
}

export interface ActiveModIntegration {
    modId: string;
    name: string;
    version: string;
    status: string;
}

export interface CompanionOverlapHint {
    modId: string;
    modName: string;
    overlappingModules: string[];
    advice: string;
}

export interface CompanionModsSnapshot {
    disabled: boolean;
    launcherManaged: boolean;
    setupPromptPending: boolean;
    restartRequired: boolean;
    mcVersion: string;
    modsDir: string;
    catalogSource: CompanionCatalogSource;
    catalogVersion: number;
    catalogKeyFingerprint: string;
    catalogMods: CompanionCatalogMod[];
    managedMods: ManagedCompanionMod[];
    activeIntegrations: ActiveModIntegration[];
    overlapHints: CompanionOverlapHint[];
}

export interface CompanionSearchHit {
    projectId: string;
    slug: string;
    title: string;
    description: string;
    author: string;
    downloads: number;
    iconUrl?: string | null;
    tier: CompanionModTier;
    fabricModId?: string | null;
    installed: boolean;
    managed: boolean;
    installedExternally: boolean;
}

export interface CompanionSearchResponse {
    query: string;
    mcVersion: string;
    hits: CompanionSearchHit[];
}

export type CompanionOperationStatus =
    | "installed"
    | "removed"
    | "manual_swap_required"
    | "manual_remove_required"
    | "already_installed_externally"
    | "dependency_warning"
    | "failed";

export interface CompanionOperationResult {
    projectId: string;
    slug: string;
    name: string;
    status: CompanionOperationStatus;
    message: string;
    fileName?: string | null;
    stagedPath?: string | null;
    oldFileName?: string | null;
    dependents: string[];
}

export interface CompanionBatchResult {
    results: CompanionOperationResult[];
    restartRequired: boolean;
    unresolvedErrors: string[];
}

export interface CompanionCompleteSetupResponse {
    setupPromptPending: boolean;
}

export type McpTier = "DISABLED" | "OBSERVE" | "SURVIVAL" | "ASSISTED" | "FULL";

export type McpScopeName =
    | "OBSERVE"
    | "INVENTORY"
    | "WORLD_BUILD"
    | "COMBAT_ENTITY"
    | "NAVIGATION"
    | "MODULES"
    | "COMMANDS";

export interface McpAuditEntry {
    timestampMs: number;
    tool: string;
    allowed: boolean;
    tier: string;
    summary: string;
    durationMs: number;
}

export interface McpBuildJobStatus {
    active: boolean;
    jobType: string;
    state: string;
    totalBlocks: number;
    placedBlocks: number;
    skippedBlocks: number;
    failedBlocks: number;
    currentTarget?: Record<string, unknown> | null;
    error?: string | null;
}

export interface McpStatusSnapshot {
    enabledByLaunchFlag: boolean;
    fullAgenticLaunch: boolean;
    tier: McpTier;
    paused: boolean;
    sessionUnlockAll: boolean;
    scopes: Record<McpScopeName, boolean>;
    defaultDenylist: string[];
    allowedDenylistModules: string[];
    extraBlockedModules: string[];
    mcpUrl?: string | null;
    mcpConfigPath?: string | null;
    bridgeScriptPath?: string | null;
    activeBuildJob: McpBuildJobStatus;
    recentCalls: McpAuditEntry[];
    clientSnippet: string;
}

export interface McpConfigUpdate {
    tier?: Exclude<McpTier, "DISABLED"> | string;
    scopes?: Partial<Record<McpScopeName, boolean>>;
    paused?: boolean;
    sessionUnlockAll?: boolean;
    allowedDenylistModules?: string[];
    extraBlockedModules?: string[];
}

export type SplitRole = "STANDALONE" | "PRIMARY" | "SECONDARY";

export type SplitLayout =
    | "SIDE_BY_SIDE_50_50"
    | "TOP_BOTTOM_50_50"
    | "MAIN_70_ALT_30";

export type SplitLifecycleState =
    | "IDLE"
    | "SPAWNING"
    | "HANDSHAKING"
    | "LINKED"
    | "DISCONNECTED"
    | "ERROR";

export type SplitCompanionMode =
    | "IDLE"
    | "FOLLOW_MAIN"
    | "HOLD_POSITION"
    | "CUSTOM_TASK";

export type SplitAccountMode = "CRACKED" | "SAVED_ALT";

export interface SplitRect {
    x: number;
    y: number;
    width: number;
    height: number;
}

export interface SplitLaunchRequest {
    slotId?: string;
    layout?: SplitLayout;
    swapSides?: boolean;
    borderless?: boolean;
    focusFollowsAudio?: boolean;
    secondaryHeapMb?: number;
    accountMode: SplitAccountMode;
    offlineUsername?: string | null;
    savedAccountId?: number | null;
    proxyId?: number | null;
    autoJoinCurrentWorld?: boolean;
    autoVaultLogin?: boolean;
}

export interface SplitLayoutUpdateRequest {
    layout: SplitLayout;
    swapSides: boolean;
    borderless: boolean;
    focusFollowsAudio: boolean;
    focusSwapKey?: string | null;
}

export interface SplitPeerTelemetry {
    pid: number;
    username: string;
    onlineAccount: boolean;
    connectedServer?: string | null;
    isLanWorld: boolean;
    dimension?: string | null;
    x?: number | null;
    y?: number | null;
    z?: number | null;
    health?: number | null;
    maxHealth?: number | null;
    absorption?: number | null;
    hunger?: number | null;
    companionMode: SplitCompanionMode;
    activeTaskLabel?: string | null;
    proxySummary?: string | null;
    protocolSummary?: string | null;
    opSecLocked: boolean;
    windowFocused: boolean;
    updatedAtMs: number;
}

export type SplitCommandType =
    | "JOIN_SERVER"
    | "JOIN_LAN"
    | "VAULT_LOGIN"
    | "FOLLOW_MAIN"
    | "COME_HERE"
    | "HOLD_POSITION"
    | "STOP_ALL"
    | "BARITONE_CMD"
    | "GOAL_CMD"
    | "TOGGLE_MODULE"
    | "SEND_CHAT"
    | "UPDATE_WINDOW"
    | "FOCUS_WINDOW"
    | "DISCONNECT"
    | "SHUTDOWN"
    | "PEER_DETACH"
    | "PEER_SELF_DESTRUCT";

export interface SplitPeerCommand {
    type: SplitCommandType;
    serverAddress?: string | null;
    forcedProtocolVersion?: number | null;
    lanPort?: number | null;
    targetX?: number | null;
    targetY?: number | null;
    targetZ?: number | null;
    targetDimension?: string | null;
    followRadius?: number | null;
    textArg?: string | null;
    boolArg?: boolean | null;
    layout?: SplitLayout | null;
    swapSides?: boolean | null;
    borderless?: boolean | null;
    focusFollowsAudio?: boolean | null;
    targetRect?: SplitRect | null;
    vaultUsername?: string | null;
    vaultPassword?: string | null;
}

export interface SplitCommandResult {
    ok: boolean;
    status: string;
    message: string;
    registeredPassword?: string | null;
}

export interface SplitStatusSnapshot {
    role: SplitRole;
    state: SplitLifecycleState;
    slotId: string;
    layout: SplitLayout;
    swapSides: boolean;
    borderless: boolean;
    focusFollowsAudio: boolean;
    focusSwapKey: string;
    secondaryHeapMb: number;
    childPid?: number | null;
    pairingCode?: string | null;
    pairingExpiresAtMs?: number | null;
    lastError?: string | null;
    recentLogs: string[];
    peer?: SplitPeerTelemetry | null;
}
