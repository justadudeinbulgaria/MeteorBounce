<script module lang="ts">
    import type {Module} from "../../integration/types";
    import {REST_BASE} from "../../integration/host";

    export const CONFIG_PRESETS_STORAGE_KEY = "meteorbounce.clickgui.configPresets.v1";
    export const ACTIVE_PRESET_STORAGE_KEY = "meteorbounce.clickgui.activeConfigPreset.v1";

    export interface ConfigPreset {
        id: string;
        name: string;
        slug: string;
        createdAt: number;
        updatedAt: number;
        enabledModules: string[];
        totalModules: number;
        engines: Record<string, number>;
        syncedLocalConfig: boolean;
    }

    export interface ConfigExportPayload {
        format: "meteorbounce-config";
        version: 1;
        client: "MeteorBounce";
        name: string;
        exportedAt: string;
        moduleCount: number;
        enabledModules: string[];
        engines: Record<string, number>;
    }

    export type ConfigImportResult =
        | { ok: true; name: string; enabledModules: string[]; warnings: string[] }
        | { ok: false; error: string };

    const FORBIDDEN_ENGINE_KEYS = new Set(["__proto__", "constructor", "prototype"]);

    export function sanitizeConfigSlug(name: string): string {
        const normalized = name
            .trim()
            .toLowerCase()
            .replace(/[^a-z0-9_-]+/g, "-")
            .replace(/-{2,}/g, "-")
            .replace(/^[-_]+|[-_]+$/g, "")
            .slice(0, 40);
        return normalized || "preset";
    }

    export function resolveUniqueConfigSlug(
        name: string,
        existingPresets: Pick<ConfigPreset, "id" | "slug">[] = [],
        selfId?: string
    ): string {
        const base = sanitizeConfigSlug(name);
        const taken = new Set(
            existingPresets
                .filter(p => !selfId || p.id !== selfId)
                .map(p => p.slug.toLowerCase())
        );
        if (!taken.has(base)) return base;

        if (selfId) {
            const idTail = selfId.toLowerCase().replace(/[^a-z0-9]/g, "").slice(-5);
            if (idTail) {
                const candidate = `${base.slice(0, Math.max(1, 40 - idTail.length - 1))}-${idTail}`;
                if (!taken.has(candidate)) return candidate;
            }
        }

        for (let i = 2; i < 1000; i++) {
            const suffix = `-${i}`;
            const candidate = `${base.slice(0, Math.max(1, 40 - suffix.length))}${suffix}`;
            if (!taken.has(candidate)) return candidate;
        }
        return base;
    }

    export function sanitizeEngineCounts(raw: unknown): Record<string, number> {
        if (!raw || typeof raw !== "object" || Array.isArray(raw)) return {};
        const acc: Record<string, number> = Object.create(null);
        for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
            if (!key || FORBIDDEN_ENGINE_KEYS.has(key)) continue;
            if (typeof value === "number" && Number.isFinite(value) && value >= 0) {
                acc[key] = Math.floor(value);
            }
        }
        const out: Record<string, number> = {};
        for (const key of Object.keys(acc)) {
            if (Object.hasOwn(acc, key)) {
                out[key] = acc[key];
            }
        }
        return out;
    }

    export function isProtectedModule(name: string): boolean {
        return name.trim().toLowerCase() === "clickgui";
    }

    export function collectEnabledModuleNames(modules: Module[]): string[] {
        const seen = new Set<string>();
        const out: string[] = [];
        for (const mod of modules) {
            if (!mod.enabled || isProtectedModule(mod.name)) continue;
            if (!seen.has(mod.name)) {
                seen.add(mod.name);
                out.push(mod.name);
            }
        }
        return out.sort((a, b) => a.localeCompare(b));
    }

    export function buildEngineBreakdown(modules: Module[], enabledNames?: Set<string>): Record<string, number> {
        const acc: Record<string, number> = Object.create(null);
        for (const mod of modules) {
            const isOn = enabledNames ? enabledNames.has(mod.name) : mod.enabled;
            if (!isOn || isProtectedModule(mod.name)) continue;
            const engine = typeof mod.engine === "string" && mod.engine && !FORBIDDEN_ENGINE_KEYS.has(mod.engine)
                ? mod.engine
                : "lb";
            const prev = Object.hasOwn(acc, engine) ? acc[engine] : 0;
            acc[engine] = prev + 1;
        }
        const out: Record<string, number> = {};
        for (const key of Object.keys(acc)) {
            if (Object.hasOwn(acc, key)) {
                out[key] = acc[key];
            }
        }
        return out;
    }

    export function createPresetSnapshot(
        name: string,
        modules: Module[],
        options: {
            id?: string;
            createdAt?: number;
            now?: number;
            enabledModulesOverride?: string[];
            syncedLocalConfig?: boolean;
            existingPresets?: Pick<ConfigPreset, "id" | "slug">[];
            slugOverride?: string;
        } = {}
    ): ConfigPreset {
        const now = options.now ?? Date.now();
        const cleanName = name.trim().slice(0, 48) || "QuickSave";
        const id = options.id ?? `cfg_${now.toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
        const slug = options.slugOverride
            ? sanitizeConfigSlug(options.slugOverride)
            : resolveUniqueConfigSlug(cleanName, options.existingPresets ?? [], id);
        const enabledModules = options.enabledModulesOverride
            ? Array.from(new Set<string>(options.enabledModulesOverride.filter(n => !isProtectedModule(n)))).sort((a, b) => a.localeCompare(b))
            : collectEnabledModuleNames(modules);
        const enabledSet = new Set(enabledModules);
        return {
            id,
            name: cleanName,
            slug,
            createdAt: options.createdAt ?? now,
            updatedAt: now,
            enabledModules,
            totalModules: modules.length,
            engines: buildEngineBreakdown(modules, enabledSet),
            syncedLocalConfig: options.syncedLocalConfig ?? false,
        };
    }

    export function loadStoredPresets(storage: Pick<Storage, "getItem"> | null | undefined = typeof localStorage !== "undefined" ? localStorage : null): ConfigPreset[] {
        if (!storage) return [];
        try {
            const raw = storage.getItem(CONFIG_PRESETS_STORAGE_KEY);
            if (!raw) return [];
            const parsed: unknown = JSON.parse(raw);
            if (!Array.isArray(parsed)) return [];
            const valid: ConfigPreset[] = [];
            const seenIds = new Set<string>();
            for (const entry of parsed) {
                if (!entry || typeof entry !== "object" || Array.isArray(entry)) continue;
                const record = entry as Record<string, unknown>;
                const id = typeof record.id === "string" && record.id.trim() ? record.id.trim() : null;
                const name = typeof record.name === "string" && record.name.trim() ? record.name.trim() : null;
                if (!id || !name || seenIds.has(id) || !Array.isArray(record.enabledModules)) continue;
                seenIds.add(id);
                const rawEnabled: unknown[] = record.enabledModules;
                const cleanedEnabled = rawEnabled
                    .filter((m): m is string => typeof m === "string" && m.trim().length > 0 && !isProtectedModule(m))
                    .map((m) => m.trim());
                const enabledModules: string[] = Array.from(new Set<string>(cleanedEnabled));
                valid.push({
                    id,
                    name: name.slice(0, 48),
                    slug: typeof record.slug === "string" && record.slug.trim() ? sanitizeConfigSlug(record.slug) : sanitizeConfigSlug(name),
                    createdAt: typeof record.createdAt === "number" && Number.isFinite(record.createdAt) ? record.createdAt : Date.now(),
                    updatedAt: typeof record.updatedAt === "number" && Number.isFinite(record.updatedAt) ? record.updatedAt : Date.now(),
                    enabledModules,
                    totalModules: typeof record.totalModules === "number" && Number.isFinite(record.totalModules) ? record.totalModules : enabledModules.length,
                    engines: sanitizeEngineCounts(record.engines),
                    syncedLocalConfig: Boolean(record.syncedLocalConfig),
                });
            }
            return valid;
        } catch {
            return [];
        }
    }

    export function loadStoredActivePresetId(storage: Pick<Storage, "getItem"> | null | undefined = typeof localStorage !== "undefined" ? localStorage : null): string | null {
        if (!storage) return null;
        try {
            const id = storage.getItem(ACTIVE_PRESET_STORAGE_KEY);
            return id && id.trim() ? id.trim() : null;
        } catch {
            return null;
        }
    }

    export function buildConfigExportPayload(
        name: string,
        modules: Module[],
        enabledOverride?: string[],
        now = Date.now()
    ): ConfigExportPayload {
        const cleanName = name.trim().slice(0, 48) || "MeteorBounce Snapshot";
        const enabledModules = enabledOverride
            ? [...new Set(enabledOverride.filter(m => !isProtectedModule(m)))].sort((a, b) => a.localeCompare(b))
            : collectEnabledModuleNames(modules);
        const enabledSet = new Set(enabledModules);
        return {
            format: "meteorbounce-config",
            version: 1,
            client: "MeteorBounce",
            name: cleanName,
            exportedAt: new Date(now).toISOString(),
            moduleCount: enabledModules.length,
            enabledModules,
            engines: buildEngineBreakdown(modules, enabledSet),
        };
    }

    export function parseAndValidateConfigJson(raw: string, nameOverride?: string): ConfigImportResult {
        const trimmed = raw.trim();
        if (!trimmed) {
            return {ok: false, error: "Paste a MeteorBounce JSON config before importing."};
        }

        let parsed: unknown;
        try {
            parsed = JSON.parse(trimmed);
        } catch {
            return {ok: false, error: "Invalid JSON syntax. Check brackets, quotes, and trailing commas."};
        }

        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
            return {ok: false, error: "Config JSON must be an object containing an enabledModules list."};
        }

        const record = parsed as Record<string, unknown>;
        const warnings: string[] = [];

        if (record.format !== undefined && record.format !== "meteorbounce-config") {
            return {ok: false, error: `Unsupported config format "${String(record.format)}". Expected "meteorbounce-config".`};
        }
        if (record.version !== undefined && record.version !== 1) {
            return {ok: false, error: `Unsupported config version "${String(record.version)}". Expected version 1.`};
        }
        if (!Array.isArray(record.enabledModules)) {
            return {ok: false, error: 'Missing required "enabledModules" string array.'};
        }
        if (record.enabledModules.length > 2000) {
            return {ok: false, error: "Config exceeds maximum supported module count (2000)."};
        }

        const deduped = new Set<string>();
        for (const item of record.enabledModules) {
            if (typeof item !== "string" || !item.trim()) {
                return {ok: false, error: 'Every entry in "enabledModules" must be a non-empty module name.'};
            }
            const cleaned = item.trim();
            if (isProtectedModule(cleaned)) {
                warnings.push("Skipped ClickGUI to keep the interface open.");
                continue;
            }
            deduped.add(cleaned);
        }

        const rawName = (nameOverride && nameOverride.trim())
            || (typeof record.name === "string" && record.name.trim())
            || "Imported Config";

        return {
            ok: true,
            name: rawName.slice(0, 48),
            enabledModules: [...deduped].sort((a, b) => a.localeCompare(b)),
            warnings,
        };
    }

    export function computeModuleToggleDiff(
        currentModules: Module[],
        targetEnabledNames: string[]
    ): { name: string; enabled: boolean }[] {
        const targetExact = new Set(targetEnabledNames);
        const targetLower = new Set(targetEnabledNames.map(n => n.toLowerCase()));
        const changes: { name: string; enabled: boolean }[] = [];

        for (const mod of currentModules) {
            if (isProtectedModule(mod.name)) continue;
            const shouldEnable = targetExact.has(mod.name) || targetLower.has(mod.name.toLowerCase());
            if (mod.enabled !== shouldEnable) {
                changes.push({name: mod.name, enabled: shouldEnable});
            }
        }
        return changes;
    }

    export async function tryExecuteLocalConfigCommand(
        action: "save" | "load",
        slug: string,
        fetchImpl: typeof fetch = fetch
    ): Promise<boolean> {
        const safeSlug = sanitizeConfigSlug(slug);
        const command = action === "save"
            ? `.localconfig save ${safeSlug} true`
            : `.localconfig load ${safeSlug}`;
        try {
            const response = await fetchImpl(`${REST_BASE}/api/v1/client/game/command`, {
                method: "POST",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({command}),
            });
            if (!response.ok) return false;
            const body = await response.json().catch(() => null) as { success?: boolean } | null;
            return body ? body.success !== false : true;
        } catch {
            return false;
        }
    }
</script>

<script lang="ts">
    import {fade} from "svelte/transition";
    import {onDestroy, onMount} from "svelte";

    interface Props {
        modules: Module[];
        presets: ConfigPreset[];
        activePresetId: string | null;
        busy?: boolean;
        onclose: () => void;
        onsave: (name: string, syncLocalConfig: boolean) => Promise<{ ok: boolean; error?: string } | void>;
        onload: (preset: ConfigPreset) => Promise<{ ok: boolean; error?: string } | void>;
        onoverwrite: (preset: ConfigPreset, syncLocalConfig: boolean) => Promise<{ ok: boolean; error?: string } | void>;
        ondelete: (preset: ConfigPreset) => Promise<void>;
        onimport: (name: string, enabledModules: string[], loadImmediately: boolean, syncLocalConfig: boolean) => Promise<{ ok: boolean; error?: string } | void>;
    }

    let {
        modules,
        presets,
        activePresetId,
        busy = false,
        onclose,
        onsave,
        onload,
        onoverwrite,
        ondelete,
        onimport
    }: Props = $props();

    let modalEl = $state<HTMLDivElement | null>(null);
    let newPresetName = $state("");
    let syncLocalConfig = $state(true);
    let pendingOverwriteId = $state<string | null>(null);
    let importDrawerOpen = $state(false);
    let importJsonText = $state("");
    let importNameOverride = $state("");
    let importError = $state<string | null>(null);
    let feedback = $state<{ text: string; tone: "ok" | "error" | "info" } | null>(null);
    let feedbackTimer: ReturnType<typeof setTimeout> | null = null;
    let destroyed = false;

    let enabledCount = $derived(collectEnabledModuleNames(modules).length);
    let activePreset = $derived(presets.find(p => p.id === activePresetId) ?? null);
    let sortedPresets = $derived([...presets].sort((a, b) => b.updatedAt - a.updatedAt));

    function showFeedback(text: string, tone: "ok" | "error" | "info" = "ok") {
        if (destroyed) return;
        feedback = {text, tone};
        if (feedbackTimer !== null) clearTimeout(feedbackTimer);
        feedbackTimer = setTimeout(() => {
            if (!destroyed) feedback = null;
        }, 2800);
    }

    function handleKeyDown(e: KeyboardEvent) {
        if (e.key === "Escape") {
            e.preventDefault();
            e.stopPropagation();
            if (importDrawerOpen) {
                importDrawerOpen = false;
                importError = null;
            } else if (pendingOverwriteId) {
                pendingOverwriteId = null;
            } else {
                onclose();
            }
        }
    }

    async function handleCreatePreset(e: SubmitEvent) {
        e.preventDefault();
        if (busy || destroyed) return;
        const clean = newPresetName.trim();
        if (!clean) {
            showFeedback("Enter a preset name first.", "error");
            return;
        }
        if (modules.length === 0) {
            showFeedback("Waiting for modules to load before saving.", "error");
            return;
        }
        pendingOverwriteId = null;
        const outcome = await onsave(clean, syncLocalConfig);
        if (!destroyed) {
            if (outcome && !outcome.ok) {
                showFeedback(outcome.error ?? `Failed to save "${clean}".`, "error");
                return;
            }
            newPresetName = "";
            showFeedback(`Saved "${clean}" (${enabledCount} modules).`, "ok");
        }
    }

    async function handleLoadPreset(preset: ConfigPreset) {
        if (busy || destroyed) return;
        pendingOverwriteId = null;
        const outcome = await onload(preset);
        if (!destroyed) {
            if (outcome && !outcome.ok) {
                showFeedback(outcome.error ?? `Loaded "${preset.name}" with warnings.`, "info");
                return;
            }
            showFeedback(`Loaded "${preset.name}".`, "ok");
        }
    }

    async function handleConfirmOverwrite(preset: ConfigPreset) {
        if (busy || destroyed) return;
        if (modules.length === 0) {
            pendingOverwriteId = null;
            showFeedback("Waiting for modules to load before overwriting.", "error");
            return;
        }
        pendingOverwriteId = null;
        const outcome = await onoverwrite(preset, syncLocalConfig);
        if (!destroyed) {
            if (outcome && !outcome.ok) {
                showFeedback(outcome.error ?? `Failed to overwrite "${preset.name}".`, "error");
                return;
            }
            showFeedback(`Overwrote "${preset.name}" (${enabledCount} modules).`, "ok");
        }
    }

    async function handleDeletePreset(preset: ConfigPreset) {
        if (busy || destroyed) return;
        if (pendingOverwriteId === preset.id) {
            pendingOverwriteId = null;
        }
        await ondelete(preset);
        if (!destroyed) {
            showFeedback(`Deleted "${preset.name}".`, "info");
        }
    }

    async function copyTextToClipboard(text: string): Promise<boolean> {
        try {
            if (typeof navigator !== "undefined" && navigator.clipboard?.writeText) {
                await navigator.clipboard.writeText(text);
                return true;
            }
        } catch {
            // Fall through to execCommand fallback
        }
        try {
            const area = document.createElement("textarea");
            area.value = text;
            area.style.position = "fixed";
            area.style.opacity = "0";
            document.body.appendChild(area);
            area.select();
            const ok = document.execCommand("copy");
            area.remove();
            return ok;
        } catch {
            return false;
        }
    }

    async function handleCopyJson() {
        const exportName = activePreset?.name ?? "MeteorBounce Snapshot";
        const payload = buildConfigExportPayload(exportName, modules);
        const json = JSON.stringify(payload, null, 2);
        const copied = await copyTextToClipboard(json);
        if (copied) {
            showFeedback(`Copied config JSON (${payload.moduleCount} modules).`, "ok");
        } else {
            showFeedback("Clipboard unavailable in this environment.", "error");
        }
    }

    async function handleImportSubmit(loadImmediately: boolean) {
        if (busy || destroyed) return;
        const result = parseAndValidateConfigJson(importJsonText, importNameOverride);
        if (!result.ok) {
            importError = result.error;
            return;
        }
        importError = null;
        const outcome = await onimport(result.name, result.enabledModules, loadImmediately, syncLocalConfig);
        if (!destroyed) {
            if (outcome && !outcome.ok) {
                importError = outcome.error ?? "Failed to import preset.";
                return;
            }
            importJsonText = "";
            importNameOverride = "";
            importDrawerOpen = false;
            const actionWord = loadImmediately ? "Imported & loaded" : "Imported";
            const warningText = result.warnings.length > 0 ? ` Note: ${result.warnings.join(" ")}` : "";
            showFeedback(
                `${actionWord} "${result.name}" (${result.enabledModules.length} modules).${warningText}`,
                result.warnings.length > 0 ? "info" : "ok"
            );
        }
    }

    function formatTimestamp(ms: number): string {
        try {
            return new Date(ms).toLocaleTimeString([], {
                hour12: false,
                hour: "2-digit",
                minute: "2-digit",
            });
        } catch {
            return "--:--";
        }
    }

    onMount(() => {
        destroyed = false;
        modalEl?.focus();
        return () => {
            destroyed = true;
            if (feedbackTimer !== null) clearTimeout(feedbackTimer);
        };
    });

    onDestroy(() => {
        destroyed = true;
        if (feedbackTimer !== null) clearTimeout(feedbackTimer);
    });
</script>

<svelte:window onkeydown={handleKeyDown}/>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="configs-backdrop" onclick={onclose} transition:fade={{duration: 140}}>
    <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
    <div
            class="configs-popover"
            role="dialog"
            aria-modal="true"
            aria-labelledby="configs-popover-title"
            tabindex="-1"
            bind:this={modalEl}
            onclick={(e) => e.stopPropagation()}
    >
        <div class="popover-header">
            <div class="header-copy">
                <div class="title-row">
                    <h2 id="configs-popover-title" class="popover-title">Configs &amp; Presets</h2>
                    <span class="active-chip" class:has-profile={Boolean(activePreset)}>
                        <span class="active-dot" aria-hidden="true"></span>
                        {activePreset ? activePreset.name : "Unsaved Session"}
                    </span>
                </div>
                <span class="subtitle">{enabledCount} enabled now · Press <kbd>Ctrl+S</kbd> to quicksave active preset</span>
            </div>
            <button type="button" class="close-btn" aria-label="Close configs" onclick={onclose}>×</button>
        </div>

        <div class="popover-body">
            <form class="save-bar" onsubmit={handleCreatePreset}>
                <input
                        type="text"
                        class="name-input"
                        placeholder="New snapshot name (e.g. Grim PvP)..."
                        maxlength="48"
                        bind:value={newPresetName}
                        disabled={busy}
                />
                <button type="submit" class="btn-primary" disabled={busy || !newPresetName.trim()}>
                    Save Snapshot
                </button>
            </form>

            <div class="utility-row">
                <label class="sync-toggle" title="Also bridge to .localconfig save / load when the game command API is ready">
                    <input type="checkbox" bind:checked={syncLocalConfig}/>
                    <span>Sync <code>.localconfig</code></span>
                </label>

                <div class="utility-actions">
                    <button type="button" class="btn-ghost" onclick={handleCopyJson} disabled={busy}>
                        Copy Config JSON
                    </button>
                    <button
                            type="button"
                            class="btn-ghost"
                            class:active={importDrawerOpen}
                            onclick={() => {
                                importDrawerOpen = !importDrawerOpen;
                                importError = null;
                            }}
                            disabled={busy}
                    >
                        {importDrawerOpen ? "Hide Import" : "Import JSON"}
                    </button>
                </div>
            </div>

            {#if feedback}
                <div class="feedback-banner {feedback.tone}" role="status">
                    {feedback.text}
                </div>
            {/if}

            {#if importDrawerOpen}
                <div class="import-drawer">
                    <div class="import-head">
                        <span class="drawer-title">Import Config JSON</span>
                        <span class="drawer-hint">Validates MeteorBounce JSON schema before saving</span>
                    </div>
                    <input
                            type="text"
                            class="name-input compact"
                            placeholder="Optional preset name override..."
                            maxlength="48"
                            bind:value={importNameOverride}
                            disabled={busy}
                    />
                    <textarea
                            class="json-textarea"
                            rows="4"
                            placeholder={'{"format":"meteorbounce-config","version":1,"name":"My Preset","enabledModules":["ESP","Nametags"]}'}
                            bind:value={importJsonText}
                            oninput={() => { importError = null; }}
                            disabled={busy}
                    ></textarea>
                    {#if importError}
                        <div class="import-error" role="alert">{importError}</div>
                    {/if}
                    <div class="import-actions">
                        <button
                                type="button"
                                class="btn-ghost"
                                onclick={() => {
                                    importDrawerOpen = false;
                                    importError = null;
                                }}
                        >
                            Cancel
                        </button>
                        <button
                                type="button"
                                class="btn-secondary"
                                disabled={busy || !importJsonText.trim()}
                                onclick={() => void handleImportSubmit(false)}
                        >
                            Save Preset
                        </button>
                        <button
                                type="button"
                                class="btn-primary"
                                disabled={busy || !importJsonText.trim()}
                                onclick={() => void handleImportSubmit(true)}
                        >
                            Import &amp; Load
                        </button>
                    </div>
                </div>
            {/if}

            <div class="preset-section">
                <div class="section-label">
                    <span>Saved Presets</span>
                    <span class="count-pill">{sortedPresets.length}</span>
                </div>

                {#if sortedPresets.length === 0}
                    <div class="empty-state">
                        No local presets yet. Name your current module setup above or press <kbd>Ctrl+S</kbd> to capture a QuickSave.
                    </div>
                {:else}
                    <div class="preset-list">
                        {#each sortedPresets as preset (preset.id)}
                            {@const isActive = preset.id === activePresetId}
                            {@const confirmingOverwrite = pendingOverwriteId === preset.id}
                            <div class="preset-card" class:active={isActive}>
                                <div class="preset-info">
                                    <div class="preset-name-row">
                                        <span class="loaded-dot" class:on={isActive} aria-hidden="true"></span>
                                        <span class="preset-name">{preset.name}</span>
                                        {#if isActive}
                                            <span class="loaded-badge">LOADED</span>
                                        {/if}
                                        {#if preset.syncedLocalConfig}
                                            <span class="disk-badge" title="Synced with .localconfig">.localconfig</span>
                                        {/if}
                                    </div>
                                    <div class="preset-meta">
                                        <span>{preset.enabledModules.length} enabled</span>
                                        <span>·</span>
                                        <span>Saved {formatTimestamp(preset.updatedAt)}</span>
                                    </div>
                                </div>

                                <div class="preset-actions">
                                    {#if confirmingOverwrite}
                                        <div class="overwrite-confirm" role="group" aria-label="Confirm overwrite">
                                            <span class="confirm-prompt">Overwrite?</span>
                                            <button
                                                    type="button"
                                                    class="btn-warn"
                                                    disabled={busy}
                                                    onclick={() => void handleConfirmOverwrite(preset)}
                                            >
                                                Confirm
                                            </button>
                                            <button
                                                    type="button"
                                                    class="btn-mini"
                                                    disabled={busy}
                                                    onclick={() => { pendingOverwriteId = null; }}
                                            >
                                                Cancel
                                            </button>
                                        </div>
                                    {:else}
                                        <button
                                                type="button"
                                                class="btn-mini load"
                                                disabled={busy}
                                                onclick={() => void handleLoadPreset(preset)}
                                        >
                                            Load
                                        </button>
                                        <button
                                                type="button"
                                                class="btn-mini"
                                                disabled={busy}
                                                onclick={() => { pendingOverwriteId = preset.id; }}
                                        >
                                            Overwrite
                                        </button>
                                        <button
                                                type="button"
                                                class="btn-mini danger"
                                                disabled={busy}
                                                aria-label="Delete {preset.name}"
                                                onclick={() => void handleDeletePreset(preset)}
                                        >
                                            Delete
                                        </button>
                                    {/if}
                                </div>
                            </div>
                        {/each}
                    </div>
                {/if}
            </div>
        </div>
    </div>
</div>

<style lang="scss">
  .configs-backdrop {
    position: absolute;
    inset: 0;
    z-index: 2147483646;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
    box-sizing: border-box;
    background: rgba(6, 3, 14, 0.54);
  }

  .configs-popover {
    width: min(560px, 94%);
    max-width: 560px;
    max-height: 84%;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    border-radius: var(--glass-radius-lg, 12px);
    background: linear-gradient(155deg, rgba(22, 12, 42, 0.96), rgba(10, 5, 20, 0.98));
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 22px 56px rgba(4, 2, 12, 0.78),
      inset 0 1px 0 var(--glass-highlight-color);
    color: var(--clickgui-text-color, #f8f4ff);
  }

  .popover-header {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    padding: 14px 18px 12px;
    background: linear-gradient(180deg, rgba(134, 65, 217, 0.18), rgba(11, 6, 22, 0.12));
    border-bottom: 1px solid var(--glass-border-color);
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  .title-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }

  .popover-title {
    margin: 0;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: -0.015em;
    color: #f8f4ff;
  }

  .active-chip {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 2px 9px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 600;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--glass-border-color);

    &.has-profile {
      color: #f3e8ff;
      background: rgba(134, 65, 217, 0.22);
      border-color: rgba(134, 65, 217, 0.65);
    }
  }

  .active-dot {
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: rgba(207, 196, 228, 0.45);
  }

  .active-chip.has-profile .active-dot {
    background: #8641d9;
    box-shadow: 0 0 8px #8641d9;
  }

  .subtitle {
    font-size: 11px;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);

    kbd {
      font-family: var(--font-mono, monospace);
      font-size: 10px;
      padding: 1px 5px;
      border-radius: 4px;
      background: rgba(134, 65, 217, 0.2);
      border: 1px solid rgba(134, 65, 217, 0.45);
      color: #f3e8ff;
    }
  }

  .close-btn {
    width: 28px;
    height: 28px;
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    border-radius: 8px;
    border: 1px solid transparent;
    background: transparent;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    font-size: 19px;
    line-height: 1;
    cursor: pointer;

    &:hover {
      color: #f8f4ff;
      background: rgba(255, 255, 255, 0.07);
      border-color: var(--glass-border-color);
    }
  }

  .popover-body {
    flex: 1 1 auto;
    overflow-y: auto;
    padding: 14px 18px 16px;
    display: flex;
    flex-direction: column;
    gap: 12px;

    &::-webkit-scrollbar {
      width: 6px;
    }

    &::-webkit-scrollbar-thumb {
      background: color-mix(in srgb, var(--accent-color, #8641d9) 45%, transparent);
      border-radius: 999px;
    }
  }

  .save-bar {
    display: flex;
    gap: 8px;
  }

  .name-input {
    flex: 1;
    min-width: 0;
    height: 34px;
    padding: 0 11px;
    border-radius: var(--glass-radius-sm, 8px);
    background: rgba(8, 4, 16, 0.72);
    border: 1px solid var(--glass-border-color);
    color: #f8f4ff;
    font-family: inherit;
    font-size: 12px;
    box-sizing: border-box;

    &::placeholder {
      color: rgba(207, 196, 228, 0.48);
    }

    &:focus {
      outline: none;
      border-color: var(--accent-color, #8641d9);
    }

    &.compact {
      height: 30px;
      font-size: 11.5px;
    }
  }

  .utility-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 8px;
  }

  .sync-toggle {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-size: 11.5px;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    cursor: pointer;

    input {
      accent-color: #8641d9;
      cursor: pointer;
    }

    code {
      font-family: var(--font-mono, monospace);
      font-size: 10.5px;
      color: #e9d5ff;
    }
  }

  .utility-actions {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  button {
    font-family: inherit;
    cursor: pointer;
  }

  .btn-primary,
  .btn-secondary,
  .btn-ghost,
  .btn-warn,
  .btn-mini {
    border-radius: 7px;
    font-weight: 600;
    transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease;

    &:disabled {
      opacity: 0.45;
      cursor: default;
    }
  }

  .btn-primary {
    height: 34px;
    padding: 0 13px;
    font-size: 11.5px;
    color: #f8f4ff;
    background: linear-gradient(180deg, #9855e8, #8641d9);
    border: 1px solid rgba(216, 180, 254, 0.45);
    white-space: nowrap;

    &:hover:not(:disabled) {
      background: linear-gradient(180deg, #a567ef, #934ce6);
    }
  }

  .btn-secondary {
    height: 30px;
    padding: 0 11px;
    font-size: 11px;
    color: #f3e8ff;
    background: rgba(134, 65, 217, 0.24);
    border: 1px solid rgba(134, 65, 217, 0.55);

    &:hover:not(:disabled) {
      background: rgba(134, 65, 217, 0.36);
    }
  }

  .btn-ghost {
    height: 28px;
    padding: 0 10px;
    font-size: 11px;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid var(--glass-border-color);

    &:hover:not(:disabled),
    &.active {
      color: #f8f4ff;
      border-color: var(--accent-color, #8641d9);
      background: rgba(134, 65, 217, 0.18);
    }
  }

  .feedback-banner {
    font-size: 11.5px;
    font-weight: 500;
    padding: 7px 11px;
    border-radius: 8px;

    &.ok {
      color: #bbf7d0;
      background: rgba(77, 172, 104, 0.16);
      border: 1px solid rgba(77, 172, 104, 0.48);
    }

    &.info {
      color: #e9d5ff;
      background: rgba(134, 65, 217, 0.18);
      border: 1px solid rgba(134, 65, 217, 0.5);
    }

    &.error {
      color: #fecaca;
      background: rgba(252, 65, 48, 0.16);
      border: 1px solid rgba(252, 65, 48, 0.48);
    }
  }

  .import-drawer {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 11px 12px;
    border-radius: 10px;
    background: rgba(10, 5, 22, 0.78);
    border: 1px solid color-mix(in srgb, var(--accent-color, #8641d9) 42%, rgba(255, 255, 255, 0.08));
  }

  .import-head {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    gap: 8px;
  }

  .drawer-title {
    font-size: 11.5px;
    font-weight: 700;
    color: #e9d5ff;
    text-transform: uppercase;
    letter-spacing: 0.04em;
  }

  .drawer-hint {
    font-size: 10.5px;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
  }

  .json-textarea {
    width: 100%;
    box-sizing: border-box;
    resize: vertical;
    min-height: 76px;
    padding: 8px 10px;
    border-radius: 8px;
    background: rgba(6, 3, 14, 0.85);
    border: 1px solid var(--glass-border-color);
    color: #f8f4ff;
    font-family: var(--font-mono, monospace);
    font-size: 11px;
    line-height: 1.4;

    &:focus {
      outline: none;
      border-color: var(--accent-color, #8641d9);
    }
  }

  .import-error {
    font-size: 11px;
    color: #fecaca;
    background: rgba(252, 65, 48, 0.14);
    border: 1px solid rgba(252, 65, 48, 0.45);
    border-radius: 6px;
    padding: 6px 9px;
  }

  .import-actions {
    display: flex;
    justify-content: flex-end;
    gap: 6px;

    .btn-primary {
      height: 30px;
      font-size: 11px;
    }
  }

  .preset-section {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .section-label {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 10.5px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.06em;
    color: #d8b4fe;
  }

  .count-pill {
    font-variant-numeric: tabular-nums;
    padding: 1px 6px;
    border-radius: 999px;
    font-size: 10px;
    color: #f3e8ff;
    background: rgba(134, 65, 217, 0.25);
    border: 1px solid rgba(134, 65, 217, 0.45);
  }

  .empty-state {
    font-size: 12px;
    line-height: 1.45;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    padding: 16px 14px;
    border-radius: 10px;
    background: rgba(10, 6, 20, 0.56);
    border: 1px dashed var(--glass-border-color);
    text-align: center;

    kbd {
      font-family: var(--font-mono, monospace);
      font-size: 10.5px;
      padding: 1px 5px;
      border-radius: 4px;
      background: rgba(134, 65, 217, 0.2);
      border: 1px solid rgba(134, 65, 217, 0.45);
      color: #f3e8ff;
    }
  }

  .preset-list {
    display: flex;
    flex-direction: column;
    gap: 7px;
  }

  .preset-card {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 9px 11px;
    border-radius: 9px;
    background: rgba(12, 7, 24, 0.72);
    border: 1px solid color-mix(in srgb, var(--accent-color, #8641d9) 24%, rgba(255, 255, 255, 0.08));
    transition: border-color 0.16s ease, background-color 0.16s ease;

    &.active {
      background: rgba(134, 65, 217, 0.14);
      border-color: rgba(134, 65, 217, 0.68);
      box-shadow: inset 0 0 0 1px rgba(134, 65, 217, 0.2);
    }
  }

  .preset-info {
    display: flex;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
  }

  .preset-name-row {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
  }

  .loaded-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    flex-shrink: 0;
    background: rgba(207, 196, 228, 0.28);

    &.on {
      background: #8641d9;
      box-shadow: 0 0 8px #8641d9;
    }
  }

  .preset-name {
    font-size: 12.5px;
    font-weight: 600;
    color: #f8f4ff;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .loaded-badge {
    font-size: 9px;
    font-weight: 800;
    letter-spacing: 0.06em;
    padding: 1px 5px;
    border-radius: 4px;
    color: #f3e8ff;
    background: rgba(134, 65, 217, 0.34);
    border: 1px solid #8641d9;
    flex-shrink: 0;
  }

  .disk-badge {
    font-family: var(--font-mono, monospace);
    font-size: 9px;
    padding: 1px 5px;
    border-radius: 4px;
    color: #cfc4e4;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid rgba(255, 255, 255, 0.12);
    flex-shrink: 0;
  }

  .preset-meta {
    display: flex;
    align-items: center;
    gap: 5px;
    font-size: 10.5px;
    font-variant-numeric: tabular-nums;
    color: var(--clickgui-text-dimmed-color, #cfc4e4);
    padding-left: 13px;
  }

  .preset-actions {
    display: flex;
    align-items: center;
    gap: 5px;
    flex-shrink: 0;
  }

  .overwrite-confirm {
    display: inline-flex;
    align-items: center;
    gap: 5px;
  }

  .confirm-prompt {
    font-size: 10.5px;
    font-weight: 600;
    color: #fde68a;
  }

  .btn-warn {
    height: 24px;
    padding: 0 8px;
    font-size: 10.5px;
    color: #fef3c7;
    background: rgba(239, 191, 4, 0.24);
    border: 1px solid rgba(239, 191, 4, 0.65);

    &:hover:not(:disabled) {
      background: rgba(239, 191, 4, 0.36);
    }
  }

  .btn-mini {
    height: 24px;
    padding: 0 8px;
    font-size: 10.5px;
    color: #e9d5ff;
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--glass-border-color);

    &:hover:not(:disabled) {
      border-color: var(--accent-color, #8641d9);
      background: rgba(134, 65, 217, 0.22);
      color: #ffffff;
    }

    &.load {
      background: rgba(134, 65, 217, 0.22);
      border-color: rgba(134, 65, 217, 0.55);

      &:hover:not(:disabled) {
        background: rgba(134, 65, 217, 0.38);
      }
    }

    &.danger {
      color: #fca5a5;
      border-color: rgba(252, 65, 48, 0.35);

      &:hover:not(:disabled) {
        background: rgba(252, 65, 48, 0.22);
        border-color: rgba(252, 65, 48, 0.72);
        color: #fee2e2;
      }
    }
  }
</style>
