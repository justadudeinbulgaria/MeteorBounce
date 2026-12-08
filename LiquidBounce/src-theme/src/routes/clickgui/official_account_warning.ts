import type {Session} from "../../integration/types";

export const OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY =
    "meteorbounce.clickgui.officialAccountWarningAck.v1";

export const MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS = 64;

export interface StorageLike {
    getItem(key: string): string | null;
    setItem(key: string, value: string): void;
}

/**
 * Normalizes a Minecraft account UUID into a lowercase hyphenless key.
 * Returns null if the input is empty or contains no non-hyphen characters.
 */
export function normalizeAccountUuid(uuid: string | null | undefined): string | null {
    if (typeof uuid !== "string") {
        return null;
    }
    const normalized = uuid.trim().replace(/-/g, "").toLowerCase();
    return normalized.length > 0 ? normalized : null;
}

/**
 * Formats an account UUID into a compact readable badge (e.g., "550e8400…0000").
 */
export function formatShortUuid(uuid: string | null | undefined): string {
    const normalized = normalizeAccountUuid(uuid);
    if (!normalized) {
        return "unknown";
    }
    if (normalized.length <= 12) {
        return normalized;
    }
    return `${normalized.slice(0, 8)}…${normalized.slice(-4)}`;
}

/**
 * True when the active session is an official authenticated Microsoft or Mojang
 * Session account (not Cracked, not TheAltening, not legacy offline).
 */
export function isOfficialAuthenticatedSession(
    session: Session | null | undefined
): boolean {
    if (!session || session.online !== true) {
        return false;
    }
    if (session.service !== "Microsoft" && session.service !== "Session") {
        return false;
    }
    if (typeof session.type === "string" && session.type.trim().toLowerCase() === "legacy") {
        return false;
    }
    return normalizeAccountUuid(session.uuid) !== null;
}

/**
 * Parses a persisted JSON array of acknowledged official account UUIDs,
 * preserving most-recent order and enforcing the max-entry bound.
 */
export function parseAcknowledgedAccountUuids(
    raw: string | null | undefined,
    maxEntries = MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS
): string[] {
    if (typeof raw !== "string" || raw.trim().length === 0) {
        return [];
    }
    try {
        const parsed = JSON.parse(raw);
        if (!Array.isArray(parsed)) {
            return [];
        }
        const deduped: string[] = [];
        const seen = new Set<string>();
        for (const item of parsed) {
            if (typeof item !== "string") {
                continue;
            }
            const normalized = normalizeAccountUuid(item);
            if (!normalized || seen.has(normalized)) {
                continue;
            }
            seen.add(normalized);
            deduped.push(normalized);
        }
        return maxEntries > 0 ? deduped.slice(-maxEntries) : [];
    } catch {
        return [];
    }
}

/**
 * Loads the set of already-acknowledged official account UUIDs from storage.
 */
export function loadAcknowledgedAccountUuids(
    storage?: Pick<StorageLike, "getItem"> | null
): Set<string> {
    if (!storage) {
        return new Set();
    }
    try {
        return new Set(
            parseAcknowledgedAccountUuids(
                storage.getItem(OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY)
            )
        );
    } catch {
        return new Set();
    }
}

/**
 * Adds a normalized UUID to the bounded ordered acknowledgment list.
 */
export function addAcknowledgedAccountUuid(
    existing: Iterable<string>,
    uuid: string | null | undefined,
    maxEntries = MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS
): string[] {
    const normalizedTarget = normalizeAccountUuid(uuid);
    const ordered: string[] = [];
    const seen = new Set<string>();

    for (const entry of existing) {
        const normalized = normalizeAccountUuid(entry);
        if (!normalized || normalized === normalizedTarget || seen.has(normalized)) {
            continue;
        }
        seen.add(normalized);
        ordered.push(normalized);
    }

    if (normalizedTarget) {
        ordered.push(normalizedTarget);
    }

    return maxEntries > 0 ? ordered.slice(-maxEntries) : [];
}

/**
 * Determines whether the one-time ClickGUI safety modal should be shown for the session.
 */
export function shouldShowOfficialAccountWarning(
    session: Session | null | undefined,
    acknowledged: ReadonlySet<string>
): boolean {
    if (!isOfficialAuthenticatedSession(session)) {
        return false;
    }
    const normalizedUuid = normalizeAccountUuid(session?.uuid);
    return normalizedUuid !== null && !acknowledged.has(normalizedUuid);
}

/**
 * Records acknowledgment for an official account UUID into the provided storage,
 * keeping the stored list bounded to MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS entries.
 */
export function acknowledgeOfficialAccountUuid(
    uuid: string | null | undefined,
    storage?: StorageLike | null,
    maxEntries = MAX_ACKNOWLEDGED_OFFICIAL_ACCOUNTS
): { acknowledged: Set<string>; serialized: string; normalizedUuid: string | null } {
    const normalizedUuid = normalizeAccountUuid(uuid);
    let existing: string[] = [];
    if (storage) {
        try {
            existing = parseAcknowledgedAccountUuids(
                storage.getItem(OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY),
                maxEntries
            );
        } catch {
            existing = [];
        }
    }

    const nextList = addAcknowledgedAccountUuid(existing, normalizedUuid, maxEntries);
    const serialized = JSON.stringify(nextList);

    if (storage && normalizedUuid) {
        try {
            storage.setItem(OFFICIAL_ACCOUNT_WARNING_STORAGE_KEY, serialized);
        } catch {
            // Storage quota or unavailable; caller still keeps in-memory dismissal
        }
    }

    return {
        acknowledged: new Set(nextList),
        serialized,
        normalizedUuid,
    };
}
