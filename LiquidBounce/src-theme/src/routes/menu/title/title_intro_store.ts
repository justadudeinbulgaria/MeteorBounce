import {get, writable} from "svelte/store";

export type TitleIntroStage = "idle" | "holding" | "flying" | "bumped" | "done";

const STORAGE_KEY = "mb_title_intro_played";

export const titleIntroStage = writable<TitleIntroStage>("idle");
export const titleBumpCount = writable<number>(0);

export function hasPlayedBootIntro(): boolean {
    try {
        return typeof sessionStorage !== "undefined" && sessionStorage.getItem(STORAGE_KEY) === "1";
    } catch {
        return false;
    }
}

export function markBootIntroPlayed(): void {
    try {
        if (typeof sessionStorage !== "undefined") {
            sessionStorage.setItem(STORAGE_KEY, "1");
        }
    } catch {
        // Ignore restricted storage contexts
    }
}

export function triggerBootTitleIntro(): boolean {
    if (hasPlayedBootIntro()) {
        titleIntroStage.set("done");
        return false;
    }
    const current = get(titleIntroStage);
    if (current === "holding" || current === "flying") {
        return false;
    }
    markBootIntroPlayed();
    titleIntroStage.set("holding");
    return true;
}

export function replayTitleIntro(): void {
    titleIntroStage.set("holding");
}

export function triggerLogoBump(): void {
    titleBumpCount.update((n) => n + 1);
}

export function finishTitleIntro(): void {
    titleIntroStage.set("done");
}
