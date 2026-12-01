/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */

import type {Screen} from "../integration/types";

export const UNKNOWN_KEY = "key.keyboard.unknown";

export const isClickGuiScreen = (screen: Screen | undefined) =>
    screen !== undefined &&
    screen.class.startsWith("net.ccbluex.liquidbounce") &&
    (screen.title === "ClickGUI" || screen.title === "VS-CLICKGUI");

export function isAnniversary() {
    const now = new Date();

    const start = new Date(now.getFullYear(), 2, 31); // March 31
    const end = new Date(now.getFullYear(), 3, 7);   // April 7

    return now >= start && now <= end;
}

const NON_TEXT_INPUTS = new Set(["checkbox", "radio", "button", "submit", "reset", "range", "color", "file", "image"]);

/** Whether typing into [element] produces text: text-like inputs, textareas and contenteditable */
export function isTextEntry(element: Element | null | undefined): boolean {
    if (!element) return false;
    if (element instanceof HTMLInputElement) return !NON_TEXT_INPUTS.has(element.type);
    if (element instanceof HTMLTextAreaElement) return true;
    return element instanceof HTMLElement && element.isContentEditable;
}

/** The focused element is a text field that already holds text (Tab then belongs to the field) */
export function focusedFieldHasText(): boolean {
    const active = document.activeElement;
    if (!isTextEntry(active)) return false;
    if (active instanceof HTMLInputElement || active instanceof HTMLTextAreaElement) return active.value.trim().length > 0;
    return (active?.textContent ?? "").trim().length > 0;
}

/** Nothing in the page has keyboard focus */
export function nothingFocused(): boolean {
    const active = document.activeElement;
    return !active || active === document.body || active === document.documentElement;
}
