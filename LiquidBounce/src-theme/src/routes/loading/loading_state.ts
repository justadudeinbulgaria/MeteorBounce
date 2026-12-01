import type {LoadingSnapshot} from "../../integration/events";

export interface LoadingViewProps {
    isIndeterminate: boolean;
    /** Normalized 0..100 percentage for MeteorBounceLoader, or undefined when indeterminate. */
    progressPercent: number | undefined;
    primaryStatus: string;
    secondaryStatus: string | null;
    hasAction: boolean;
    /** Vertical lift (px) applied to the canvas progress HUD so action buttons never overlap it. */
    hudBottomOffset: number;
}

export const ACTION_HUD_BOTTOM_OFFSET = 68;

export function snapshotToLoaderProps(state: LoadingSnapshot): LoadingViewProps {
    const isIndeterminate = state.progress === null || state.progress === undefined;
    const clampedUnit = Math.max(0, Math.min(1, state.progress ?? 0));
    const progressPercent = isIndeterminate ? undefined : clampedUnit * 100;
    const primaryStatus = state.status || state.title || "Loading...";
    const secondaryStatus =
        state.substatus ||
        (state.title && state.status && state.title !== state.status ? state.title : null);
    const hasAction = Boolean(state.action && state.actionLabel);

    return {
        isIndeterminate,
        progressPercent,
        primaryStatus,
        secondaryStatus,
        hasAction,
        hudBottomOffset: hasAction ? ACTION_HUD_BOTTOM_OFFSET : 0,
    };
}
