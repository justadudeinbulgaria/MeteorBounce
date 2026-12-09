export interface ProtocolEntry {
    name: string;
    version: number;
    type?: "AUTO_DETECT" | "BEDROCK" | "RELEASE" | "LEGACY" | "SPECIAL" | string;
    isAutoDetect?: boolean;
    isBedrock?: boolean;
    isNative?: boolean;
}

export interface ForcedProtocolRef {
    name: string;
    version: number;
    isAutoDetect?: boolean;
    isBedrock?: boolean;
}

export interface ProtocolCompatSummary {
    unsupportedItems: number;
    unsupportedEnchants: number;
    unsupportedEffects: number;
    clampedChatCount: number;
    blockedCommandCount: number;
}

export interface ProtocolSessionSnapshot {
    viaFabricPlusLoaded: boolean;
    nativeVersionName: string;
    nativeProtocolId: number;
    selectedVersionName: string;
    selectedProtocolId: number;
    activeVersionName: string;
    activeProtocolId: number;
    isTranslated: boolean;
    isBedrock: boolean;
    isAutoDetectSelected: boolean;
    isPerServerPinned: boolean;
    era: string;
    maxChatLength: number;
    compat?: ProtocolCompatSummary;
}

export type VfpSettingKind = "BOOLEAN" | "MODE" | "VERSIONED_BOOLEAN" | "BUTTON";

export interface VfpSettingDto {
    groupId: string;
    key: string;
    name: string;
    tooltip?: string | null;
    kind: VfpSettingKind;
    booleanValue?: boolean | null;
    defaultBoolean?: boolean | null;
    modeIndex?: number | null;
    defaultModeIndex?: number | null;
    options?: string[] | null;
    versionedIndex?: number | null;
    effectiveForActiveVersion?: boolean | null;
    protocolRange?: string | null;
    buttonLabel?: string | null;
}

export interface VfpSettingGroupDto {
    id: string;
    name: string;
    settings: VfpSettingDto[];
}

export interface VfpSettingsSnapshot {
    available: boolean;
    version?: string | null;
    implVersion?: string | null;
    groups: VfpSettingGroupDto[];
}

export interface ProtocolCompatFinding {
    kind: string;
    slot: string;
    label: string;
    detail: string;
}

export interface ProtocolCompatReport {
    protocolName: string;
    isTranslated: boolean;
    maxChatLength: number;
    unsupportedItems: ProtocolCompatFinding[];
    unsupportedEnchants: ProtocolCompatFinding[];
    unsupportedEffects: ProtocolCompatFinding[];
    lastClampedChatCount: number;
    lastBlockedCommandCount: number;
    capturedAtMs: number;
}

export interface VfpSettingUpdatePayload {
    groupId: string;
    key: string;
    booleanValue?: boolean;
    indexValue?: number;
}

export interface VfpSettingButtonPayload {
    groupId: string;
    key: string;
}

export interface ServerForcedProtocolPayload {
    version: number | null;
    name: string | null;
}

export const GLOBAL_DEFAULT_PROTOCOL_LABEL = "Global Default";

/**
 * Matches ViaFabricPlus 4.6.3 VersionedBooleanSetting constants:
 * ENABLED_INDEX = 0, DISABLED_INDEX = 1, AUTO_INDEX = 2.
 */
export const VFP_VERSIONED_INDICES = {
    ENABLED: 0,
    DISABLED: 1,
    AUTO: 2,
} as const;

export const VERSIONED_SEGMENTS: ReadonlyArray<{ index: number; label: string }> = [
    { index: VFP_VERSIONED_INDICES.AUTO, label: "Auto" },
    { index: VFP_VERSIONED_INDICES.DISABLED, label: "Off" },
    { index: VFP_VERSIONED_INDICES.ENABLED, label: "On" },
];

export function filterSelectableProtocols(
    protocols: ReadonlyArray<ProtocolEntry>,
    includeLegacy = false
): ProtocolEntry[] {
    return protocols.filter((entry) => {
        if (entry.isAutoDetect || entry.type === "AUTO_DETECT") return true;
        if (entry.isBedrock || entry.type === "BEDROCK") return true;
        if (!entry.type || entry.type === "RELEASE") return true;
        return includeLegacy && entry.type === "LEGACY";
    });
}

export function filterSettingGroups(
    groups: ReadonlyArray<VfpSettingGroupDto>,
    query: string,
    activeGroupId: string | null
): VfpSettingGroupDto[] {
    const normalized = query.trim().toLowerCase();
    if (normalized.length > 0) {
        const matched: VfpSettingGroupDto[] = [];
        for (const group of groups) {
            const groupMatches = group.name.toLowerCase().includes(normalized) ||
                group.id.toLowerCase().includes(normalized);
            const settings = groupMatches
                ? group.settings
                : group.settings.filter((setting) =>
                    setting.name.toLowerCase().includes(normalized) ||
                    setting.key.toLowerCase().includes(normalized) ||
                    (setting.tooltip ?? "").toLowerCase().includes(normalized) ||
                    (setting.protocolRange ?? "").toLowerCase().includes(normalized)
                );
            if (settings.length > 0) {
                matched.push({ ...group, settings });
            }
        }
        return matched;
    }

    if (activeGroupId) {
        const exact = groups.find((group) => group.id === activeGroupId);
        if (exact) {
            return [exact];
        }
    }

    return groups.length > 0 ? [groups[0]] : [];
}

export function applyUpdatedSettingToSnapshot(
    snapshot: VfpSettingsSnapshot,
    updated: VfpSettingDto
): VfpSettingsSnapshot {
    return {
        ...snapshot,
        groups: snapshot.groups.map((group) => {
            if (group.id !== updated.groupId) {
                return group;
            }
            return {
                ...group,
                settings: group.settings.map((item) =>
                    item.key === updated.key ? updated : item
                ),
            };
        }),
    };
}

export function formatActiveProtocolBadge(
    active: ProtocolSessionSnapshot | null
): { text: string; tone: "native" | "translated" | "bedrock" | "offline" } {
    if (!active || !active.viaFabricPlusLoaded) {
        return { text: "NOT LOADED", tone: "offline" };
    }
    if (active.isBedrock) {
        return {
            text: `${active.nativeVersionName} → ${active.activeVersionName}`,
            tone: "bedrock",
        };
    }
    if (active.isTranslated) {
        return {
            text: `${active.nativeVersionName} → ${active.activeVersionName}`,
            tone: "translated",
        };
    }
    return {
        text: `Native ${active.nativeVersionName}`,
        tone: "native",
    };
}

export function formatCompatSummaryLine(report: ProtocolCompatReport | null): string | null {
    if (!report) return null;
    const parts: string[] = [];
    const items = report.unsupportedItems?.length ?? 0;
    const enchants = report.unsupportedEnchants?.length ?? 0;
    const effects = report.unsupportedEffects?.length ?? 0;
    if (items > 0) parts.push(`${items} ${items === 1 ? "item" : "items"}`);
    if (enchants > 0) parts.push(`${enchants} ${enchants === 1 ? "enchant" : "enchants"}`);
    if (effects > 0) parts.push(`${effects} ${effects === 1 ? "effect" : "effects"}`);
    if (parts.length === 0 && (report.lastClampedChatCount > 0 || report.lastBlockedCommandCount > 0)) {
        parts.push(`${report.lastClampedChatCount} clamped · ${report.lastBlockedCommandCount} blocked`);
    }
    return parts.length > 0 ? parts.join(" · ") : null;
}

export function buildPinnedProtocolOptions(protocols: ReadonlyArray<ProtocolEntry>): string[] {
    const seen = new Set<string>([GLOBAL_DEFAULT_PROTOCOL_LABEL]);
    const options: string[] = [GLOBAL_DEFAULT_PROTOCOL_LABEL];
    for (const protocol of protocols) {
        if (protocol.name && !seen.has(protocol.name)) {
            seen.add(protocol.name);
            options.push(protocol.name);
        }
    }
    return options;
}

export function resolvePinnedProtocolSelection(
    selection: string,
    protocols: ReadonlyArray<ProtocolEntry>
): ServerForcedProtocolPayload {
    const trimmed = (selection ?? "").trim();
    if (trimmed.length === 0 || trimmed === GLOBAL_DEFAULT_PROTOCOL_LABEL) {
        return { version: null, name: null };
    }
    const matched = protocols.find((entry) => entry.name === trimmed);
    if (matched) {
        return { version: matched.version, name: matched.name };
    }
    return { version: null, name: trimmed };
}

export function formatServerPinBadge(forcedProtocol?: ForcedProtocolRef | null): string | null {
    if (!forcedProtocol || !forcedProtocol.name) {
        return null;
    }
    if (forcedProtocol.isAutoDetect || forcedProtocol.name.toLowerCase().startsWith("auto detect")) {
        return "Pinned: Auto Detect";
    }
    if (forcedProtocol.isBedrock || forcedProtocol.name.toLowerCase().includes("bedrock")) {
        return "Pinned: Bedrock";
    }
    return `Pinned: ${forcedProtocol.name}`;
}

export async function fetchProtocolEntries(
    restBase: string,
    includeLegacy = false,
    fetchImpl: typeof fetch = fetch
): Promise<ProtocolEntry[]> {
    const suffix = includeLegacy ? "?includeLegacy=true" : "";
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols${suffix}`);
    if (!response.ok) {
        throw new Error(`Failed to fetch protocols: ${response.status}`);
    }
    return (await response.json()) as ProtocolEntry[];
}

export async function fetchActiveProtocol(
    restBase: string,
    fetchImpl: typeof fetch = fetch
): Promise<ProtocolSessionSnapshot> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/active`);
    if (!response.ok) {
        throw new Error(`Failed to fetch active protocol: ${response.status}`);
    }
    return (await response.json()) as ProtocolSessionSnapshot;
}

export async function fetchVfpSettings(
    restBase: string,
    fetchImpl: typeof fetch = fetch
): Promise<VfpSettingsSnapshot> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/settings`);
    if (!response.ok) {
        throw new Error(`Failed to fetch ViaFabricPlus settings: ${response.status}`);
    }
    return (await response.json()) as VfpSettingsSnapshot;
}

export async function updateVfpSetting(
    restBase: string,
    payload: VfpSettingUpdatePayload,
    fetchImpl: typeof fetch = fetch
): Promise<VfpSettingDto> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/settings`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json",
        },
        body: JSON.stringify(payload),
    });
    if (!response.ok) {
        throw new Error(`ViaFabricPlus setting update failed: ${response.status}`);
    }
    return (await response.json()) as VfpSettingDto;
}

export async function triggerVfpSettingButton(
    restBase: string,
    payload: VfpSettingButtonPayload,
    fetchImpl: typeof fetch = fetch
): Promise<void> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/settings/button`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
        },
        body: JSON.stringify(payload),
    });
    if (!response.ok) {
        throw new Error(`ViaFabricPlus button action failed: ${response.status}`);
    }
}

export async function fetchProtocolCompatReport(
    restBase: string,
    fetchImpl: typeof fetch = fetch
): Promise<ProtocolCompatReport> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/compat`);
    if (!response.ok) {
        throw new Error(`Failed to fetch protocol compat report: ${response.status}`);
    }
    return (await response.json()) as ProtocolCompatReport;
}

export async function selectGlobalProtocol(
    restBase: string,
    protocol: Pick<ProtocolEntry, "version" | "name">,
    fetchImpl: typeof fetch = fetch
): Promise<void> {
    const response = await fetchImpl(`${restBase}/api/v1/client/protocols/protocol`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json",
        },
        body: JSON.stringify({
            version: protocol.version,
            name: protocol.name,
        }),
    });
    if (!response.ok) {
        throw new Error(`Protocol switch failed: ${response.status}`);
    }
}

export async function updateServerForcedProtocol(
    restBase: string,
    serverId: number,
    payload: ServerForcedProtocolPayload,
    fetchImpl: typeof fetch = fetch
): Promise<void> {
    const response = await fetchImpl(`${restBase}/api/v1/client/servers/${serverId}/protocol`, {
        method: "PUT",
        headers: {
            "Content-Type": "application/json",
        },
        body: JSON.stringify(payload),
    });
    if (!response.ok) {
        throw new Error(`Server protocol pin update failed: ${response.status}`);
    }
}
