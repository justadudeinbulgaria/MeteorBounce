#!/usr/bin/env python3
"""ClickGUI checks in a real browser against the running client (Playwright, Chromium).

The page is the client's own theme (same URL the in-game browser opens), so REST and websocket
events are live. Run with the client in a singleplayer world. Pass check names to run a subset.
"""
import json
import re
import sys
import time
from pathlib import Path

from playwright.sync_api import sync_playwright

from mc_bridge import MCBridgeClient

LOG = Path(__file__).resolve().parent.parent / "LiquidBounce" / "run" / "logs" / "latest.log"
results = []


def check(name, ok, detail=""):
    results.append(ok)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f": {detail}" if detail else ""))


def theme_url(client=None):
    c = client or MCBridgeClient.auto_detect()
    if c and getattr(c, "base_url", None) and getattr(c, "auth_code", None):
        return f"{c.base_url}/resource/liquidbounce/?lb_code={c.auth_code}"
    found = re.findall(r"(http://127\.0\.0\.1:\d+/resource/liquidbounce/\?lb_code=[A-Za-z0-9_-]+)", LOG.read_text(errors="replace"))
    return found[-1]


def wait_for(predicate, timeout=5.0, step=0.2):
    end = time.time() + timeout
    value = predicate()
    while not value and time.time() < end:
        time.sleep(step)
        value = predicate()
    return value


class Gui:
    """One browser page on the ClickGUI, with persistent storage prepared beforehand."""

    def __init__(self, pw, client, storage=None, viewport=(1920, 1080)):
        self.client = client
        # Every page starts unfiltered, whatever an earlier check left behind
        storage = {"clickgui.engineFilter": "all", "clickgui.enabledOnly": "false", **(storage or {})}
        if storage:
            items = {i["key"]: i["value"] for i in client.request("GET", "/localStorage/all")["items"]}
            items.update(storage)
            client.request("PUT", "/localStorage/all", body={"items": [{"key": k, "value": v} for k, v in items.items()]})
        self.browser = pw.chromium.launch()
        self.page = self.browser.new_page(viewport={"width": viewport[0], "height": viewport[1]})
        self.errors = []
        self.page.on("pageerror", lambda e: self.errors.append(str(e)))
        # A fresh browser has empty localStorage and modules mount before the stored items arrive
        if storage:
            self.page.add_init_script(
                "const items = %s; for (const [k, v] of Object.entries(items)) localStorage.setItem(k, v);" % json.dumps(storage))
        self.page.goto(theme_url(self.client).replace("#/", "") + "#/clickgui?static")
        self.page.wait_for_selector(".panel", timeout=30000)
        time.sleep(1.5)

    def panel(self, category):
        """The panel whose title is exactly [category] (engine panels carry an extra tag)"""
        return self.page.locator(".panel", has=self.page.locator(".title .category", has_text=re.compile(f"^\\s*{re.escape(category)}\\s*$")))

    def module(self, title, category=None):
        scope = self.panel(category) if category else self.page
        return scope.locator(".module", has=self.page.locator(".module-title", has_text=re.compile(f"^{re.escape(title)}$"))).first

    def setting(self, module_title, setting_title, category=None):
        return self.module(module_title, category).locator(".setting", has=self.page.locator(".name", has_text=setting_title)).first

    def close(self):
        self.browser.close()


def panel_storage(category, expanded=True, top=170, left=25):
    return {f"clickgui.panel.{category}": json.dumps({"top": top, "left": left, "expanded": expanded, "scrollTop": 0, "zIndex": 999})}


def module_setting(client, module, name):
    return next(v["value"] for v in client.get_module_settings(module)["value"] if v["name"] == name)


def put_setting(client, module, name, value):
    client.set_module_settings(module, {"name": module, "value": [{"name": name, "value": value}]})


def test_settings_stay_current(pw, client):
    """A setting changed elsewhere shows in the open module, and editing another one keeps it."""
    original_damage = module_setting(client, "FastBreak", "BreakDamage")
    original_tool = module_setting(client, "FastBreak", "OnlyTool")
    gui = Gui(pw, client, {**panel_storage("World"), "clickgui.FastBreak": "true"})
    try:
        damage = gui.setting("Fast Break", "Break Damage", "World").locator("span.value[contenteditable]")
        damage.wait_for(timeout=10000)
        put_setting(client, "FastBreak", "BreakDamage", 0.55)
        shown = wait_for(lambda: damage.inner_text().strip() == "0.55", timeout=4)
        gui.setting("Fast Break", "Only Tool", "World").locator(".switch .slider").click()
        time.sleep(1.5)
        kept = module_setting(client, "FastBreak", "BreakDamage")
        toggled = module_setting(client, "FastBreak", "OnlyTool")
        check("a setting changed elsewhere shows in the open module", bool(shown), f"shown={damage.inner_text()!r}")
        check("editing another setting keeps the outside change", kept == 0.55 and toggled != original_tool,
              f"BreakDamage={kept} OnlyTool={toggled}")
    finally:
        gui.close()
        put_setting(client, "FastBreak", "BreakDamage", original_damage)
        put_setting(client, "FastBreak", "OnlyTool", original_tool)


def typing(client):
    return client.request("GET", "/typing").get("typing")


def test_typing_never_reaches_the_game(pw, client):
    """Focusing a number field marks typing, so game keybinds (and Right Shift) stay quiet."""
    gui = Gui(pw, client, {**panel_storage("World"), "clickgui.FastBreak": "true"})
    try:
        field = gui.setting("Fast Break", "Break Damage", "World").locator("span.value[contenteditable]")
        field.click()
        focused = wait_for(lambda: typing(client) is True, timeout=3)
        gui.page.mouse.click(1880, 1060)
        blurred = wait_for(lambda: typing(client) is False, timeout=3)
        check("focusing a number field marks typing", bool(focused), f"typing while focused={focused}")
        check("leaving the field ends typing", bool(blurred))
    finally:
        gui.close()


def test_tab_in_a_field_keeps_the_tab(pw, client):
    """Tab in a field that has text stays with the field; elsewhere it switches the ClickGUI tab."""
    gui = Gui(pw, client, panel_storage("World"))
    try:
        gui.page.locator(".search-input").fill("xyz")
        gui.page.keyboard.press("Tab")
        time.sleep(0.5)
        with_text = gui.page.locator(".tab-button.active").inner_text().strip()
        gui.page.locator(".search-input").fill("")
        gui.module("Fast Break", "World").locator(".name").first.focus()
        gui.page.keyboard.press("Tab")
        time.sleep(0.5)
        from_row = gui.page.locator(".tab-button.active").inner_text().strip()
        check("Tab in a field with text keeps the ClickGUI tab", with_text == "ClickGUI", f"active={with_text!r}")
        check("Tab on a focused module switches to the next tab", from_row == "Interconnect Hub", f"active={from_row!r}")
    finally:
        gui.close()


def test_tab_from_the_auto_focused_search(pw, client):
    """When the GUI opens with the (empty) search focused, Tab still switches tabs."""
    gui = Gui(pw, client)
    try:
        gui.page.locator(".search-input").focus()
        gui.page.keyboard.press("Tab")
        time.sleep(0.5)
        active = gui.page.locator(".tab-button.active").inner_text().strip()
        check("Tab from the empty, focused search switches tabs", active == "Interconnect Hub", f"active={active!r}")
    finally:
        gui.close()


def test_toggle_shows_real_state(pw, client):
    """A module that refuses to turn on (the ClickGUI module opens a screen instead) stays shown off."""
    gui = Gui(pw, client, panel_storage("Render"))
    try:
        row = gui.module("Click GUI", "Render").locator(".name").first
        row.click()
        time.sleep(1.5)
        shown_on = "enabled" in (row.get_attribute("class") or "")
        server_on = next(m["enabled"] for m in client.get_modules() if m["name"] == "ClickGUI")
        check("a refused toggle shows the module's real state", not shown_on and not server_on,
              f"shown_on={shown_on} server_on={server_on}")
    finally:
        gui.close()
        client.close_screen()


def panels_outside(gui, width, height, which=".panel .title"):
    """Elements (panel headers by default) not fully inside the viewport"""
    out = []
    for i, box in enumerate(gui.page.locator(which).evaluate_all("els => els.map(e => e.getBoundingClientRect().toJSON())")):
        if box["left"] < -0.5 or box["top"] < -0.5 or box["right"] > width + 0.5 or box["bottom"] > height + 0.5:
            out.append((i, {k: round(box[k]) for k in ("left", "top", "right", "bottom")}))
    return out


def arrange(gui):
    gui.page.locator("button", has_text="Arrange").first.click()
    time.sleep(1.0)


def set_clickgui_scale(client, scale):
    put_setting(client, "ClickGUI", "Scale", scale)


def test_panels_fit_small_window(pw, client):
    """At the default 854×480 window every panel header is on screen after Arrange."""
    gui = Gui(pw, client, viewport=(854, 480))
    try:
        arrange(gui)
        out = panels_outside(gui, 854, 480)
        check("after Arrange every panel header fits an 854×480 window", not out, f"{len(out)} outside, e.g. {out[:3]}")
    finally:
        gui.close()


def test_panels_fit_high_scale(pw, client):
    """With a doubled ClickGUI scale every panel header is still on screen after Arrange."""
    set_clickgui_scale(client, 2.0)
    gui = None
    try:
        gui = Gui(pw, client, viewport=(1920, 1080))
        arrange(gui)
        out = panels_outside(gui, 1920, 1080)
        check("after Arrange every panel header fits at double scale", not out, f"{len(out)} outside, e.g. {out[:3]}")
    finally:
        if gui:
            gui.close()
        set_clickgui_scale(client, 1.0)


def test_saved_panel_comes_back(pw, client):
    """A panel saved off-screen (window or scale changed since) is moved back on screen."""
    gui = Gui(pw, client, panel_storage("World", expanded=False, top=3000, left=5000), viewport=(1280, 720))
    try:
        out = panels_outside(gui, 1280, 720, ".panel:has(.category:text-is('World')) .title")
        check("a panel saved off-screen is moved back on screen", not out, f"{out}")
    finally:
        gui.close()


def test_expanded_panel_fits(pw, client):
    """An expanded panel with many modules ends inside the window; its list scrolls."""
    gui = Gui(pw, client, panel_storage("Combat", expanded=True, top=170, left=25), viewport=(1280, 720))
    try:
        time.sleep(1.0)
        out = panels_outside(gui, 1280, 720, ".panel:has(.category:text-is('Combat'))")
        check("an expanded panel ends inside the window", not out, f"{out}")
    finally:
        gui.close()


def shown_module_count(gui):
    """Modules listed by all panels (rows are only built for open panels, so count from the panels)"""
    favourites = gui.page.locator(".panel:has(.category:text-is('Favourites'))").count()
    counts = gui.page.locator(".panel").evaluate_all("els => els.map(e => Number(e.dataset.moduleCount ?? -1000))")
    if favourites:
        counts = counts[1:]
    return sum(counts)


def test_engine_filters(pw, client):
    """The CEV and Thunder filters show exactly those modules, using the engine the server reports."""
    engines = {}
    for m in client.get_modules():
        engines.setdefault(m.get("engine", "?"), set()).add(m["name"])
    gui = Gui(pw, client)
    try:
        for label, engine in (("CEV", "cev"), ("Thunder", "thunder")):
            gui.page.locator(".engine-filter button, .toolbar button", has_text=re.compile(f"^\\s*{label}")).first.click()
            time.sleep(1.0)
            shown = shown_module_count(gui)
            expected = len(engines.get(engine, ()))
            check(f"the {label} filter shows exactly the {label} modules", expected > 0 and shown == expected,
                  f"shown={shown} expected={expected}")
        gui.page.locator(".engine-filter button, .toolbar button", has_text=re.compile("^\\s*All")).first.click()
    finally:
        gui.close()


def test_enabled_only(pw, client):
    """Enabled only lists just the modules that are on, and no empty panels."""
    modules = client.get_modules()
    on = [m for m in modules if m["enabled"]]
    gui = Gui(pw, client)
    try:
        gui.page.locator(".toolbar button", has_text="Enabled only").click()
        time.sleep(1.0)
        rows = shown_module_count(gui)
        panels = gui.page.locator(".panel").count()
        categories = {m["category"] for m in on}
        check("Enabled only lists exactly the modules that are on", rows == len(on), f"rows={rows} on={len(on)}")
        check("Enabled only hides empty panels", panels == len(categories), f"panels={panels} categories={len(categories)}")
        gui.page.locator(".toolbar button", has_text="Enabled only").click()
    finally:
        gui.close()


def test_favourites(pw, client):
    """Starring a module puts it in a Favourites panel that survives a reload."""
    gui = Gui(pw, client, {**panel_storage("World"), **panel_storage("Favourites", top=170, left=700)})
    try:
        row = gui.module("Fast Break", "World")
        row.hover()
        row.locator(".favourite-toggle").click()
        time.sleep(1.0)
        listed = gui.module("Fast Break", "Favourites").count() == 1
        gui.page.reload()
        gui.page.wait_for_selector(".panel", timeout=30000)
        time.sleep(2.0)
        kept = gui.module("Fast Break", "Favourites").count() == 1
        check("a starred module shows in the Favourites panel", listed)
        check("favourites survive a reload", kept)
        if kept or listed:
            row = gui.module("Fast Break", "World")
            row.hover()
            row.locator(".favourite-toggle").click()
            time.sleep(0.5)
    finally:
        gui.close()


def module_enabled(client, name):
    return next(m["enabled"] for m in client.get_modules() if m["name"] == name)


def test_keyboard_navigation(pw, client):
    """A focused row toggles with Space, expands with ArrowRight and ArrowDown moves to the next row."""
    gui = Gui(pw, client, {**panel_storage("World"), "clickgui.FastBreak": "false"})
    try:
        row = gui.module("Fast Break", "World").locator(".name").first
        row.focus()
        before = module_enabled(client, "FastBreak")
        gui.page.keyboard.press("Space")
        toggled = wait_for(lambda: module_enabled(client, "FastBreak") != before, timeout=3)
        gui.page.keyboard.press("Space")
        wait_for(lambda: module_enabled(client, "FastBreak") == before, timeout=3)
        gui.page.keyboard.press("ArrowRight")
        expanded = wait_for(lambda: gui.module("Fast Break", "World").locator(".settings").count() == 1, timeout=3)
        gui.page.keyboard.press("ArrowLeft")
        gui.page.keyboard.press("ArrowDown")
        time.sleep(0.3)
        focused = gui.page.evaluate("document.activeElement?.querySelector('.module-title')?.innerText ?? ''")
        check("Space toggles the focused module", bool(toggled))
        check("ArrowRight expands the focused module", bool(expanded))
        check("ArrowDown moves to the next module", focused not in ("", "Fast Break"), f"focused={focused!r}")
    finally:
        gui.close()


def test_arrow_down_enters_the_modules(pw, client):
    """With nothing focused, ArrowDown focuses the first module of an open panel."""
    gui = Gui(pw, client, panel_storage("World"))
    try:
        gui.page.evaluate("document.activeElement?.blur()")
        gui.page.keyboard.press("ArrowDown")
        time.sleep(0.3)
        role = gui.page.evaluate("document.activeElement?.getAttribute('role') ?? ''")
        check("ArrowDown with nothing focused steps into the modules", role == "switch", f"role={role!r}")
    finally:
        gui.close()


def test_collapsed_panels_build_no_rows(pw, client):
    """Collapsed panels hold no module rows; an expanded one does."""
    gui = Gui(pw, client, panel_storage("World"))
    try:
        rows_in_collapsed = gui.page.locator(".panel:not(:has(.modules.expanded)) .module").count()
        rows_in_world = gui.module("Fast Break", "World").count()
        check("collapsed panels build no module rows", rows_in_collapsed == 0 and rows_in_world == 1,
              f"collapsed rows={rows_in_collapsed} world has Fast Break={rows_in_world}")
    finally:
        gui.close()


def test_switching_tabs_keeps_the_clickgui(pw, client):
    """Going to Settings and back keeps the ClickGUI as it was, e.g. the search text."""
    gui = Gui(pw, client)
    try:
        gui.page.locator(".search-input").fill("speed")
        gui.page.locator(".tab-button", has_text="Settings").click()
        time.sleep(0.5)
        gui.page.locator(".tab-button", has_text="ClickGUI").click()
        time.sleep(0.5)
        value = gui.page.locator(".search-input").input_value()
        check("switching tabs keeps the search text", value == "speed", f"value={value!r}")
    finally:
        gui.close()


def test_expanded_bottom_panel_fits(pw, client):
    """At 854×480, expanding a panel on the bottom row moves it up so its list stays on screen."""
    gui = Gui(pw, client, viewport=(854, 480))
    try:
        arrange(gui)
        tops = gui.page.locator(".panel").evaluate_all("els => els.map(e => e.getBoundingClientRect().top)")
        lowest = max(range(len(tops)), key=lambda i: tops[i])
        gui.page.locator(".panel").nth(lowest).locator(".expand-toggle").click()
        time.sleep(1.2)
        box = gui.page.locator(".panel").nth(lowest).evaluate("e => e.getBoundingClientRect().toJSON()")
        check("an expanded bottom-row panel stays on screen", box["bottom"] <= 480.5, f"bottom={round(box['bottom'])}")
    finally:
        gui.close()


def test_shortcuts_closed_on_reopen(pw, client):
    """Leaving the ClickGUI with the shortcuts open (Esc closes the screen) does not reopen them next time."""
    gui = Gui(pw, client)
    try:
        gui.page.locator(".toolbar button[aria-label='Keyboard shortcuts']").click()
        gui.page.evaluate("location.hash = '#/hud?static'")
        time.sleep(1.0)
        gui.page.evaluate("location.hash = '#/clickgui?static'")
        gui.page.wait_for_selector(".panel", timeout=20000)
        time.sleep(1.0)
        check("the shortcuts are closed when the ClickGUI opens again", gui.page.locator(".shortcut-help").count() == 0)
    finally:
        gui.close()


def set_hud_cards(client, names, state):
    client.set_module_settings("HUD", {"name": "HUD", "value": [{"name": "AdditionalComponents", "value": [
        {"name": n, "value": [{"name": "Enabled", "value": state}]} for n in names]}]})


def native_alignment(client, name):
    card = next(c for c in client.request("GET", "/components/native") if c["name"] == name)
    return card["settings"]["alignment"]


def test_editor_click_keeps_position(pw, client):
    """Clicking a stacked native card in the HUD editor does not save its stacked spot as its own."""
    client.request("POST", "/components/reset-layout")
    set_hud_cards(client, ["Performance", "Consumed Memory"], True)
    time.sleep(1.5)
    before = native_alignment(client, "Consumed Memory")
    gui = Gui(pw, client)
    try:
        gui.page.locator(".tab-button", has_text="HUD Editor").click()
        time.sleep(2.0)
        box = gui.page.locator(".draggable-element", has=gui.page.locator(".remove-component span", has_text="Consumed Memory"))
        rect = box.locator(".contained-element").bounding_box()
        gui.page.mouse.click(rect["x"] + rect["width"] / 2, rect["y"] + rect["height"] - 6)
        time.sleep(1.0)
        after = native_alignment(client, "Consumed Memory")
        check("a click in the HUD editor keeps a card's stored position", after == before, f"before={before} after={after}")
    finally:
        gui.close()
        set_hud_cards(client, ["Consumed Memory"], False)


def test_expanded_panel_drags_down(pw, client):
    """An expanded panel follows the mouse when dragged downwards."""
    gui = Gui(pw, client, panel_storage("Combat", expanded=True, top=60, left=40), viewport=(960, 540))
    try:
        time.sleep(1.0)
        title = gui.panel("Combat").locator(".title")
        start = title.bounding_box()
        gui.page.mouse.move(start["x"] + 60, start["y"] + 10)
        gui.page.mouse.down()
        for step in range(1, 16):
            gui.page.mouse.move(start["x"] + 60, start["y"] + 10 + step * 10)
        gui.page.mouse.up()
        time.sleep(0.5)
        moved = title.bounding_box()["y"] - start["y"]
        check("an expanded panel follows a downward drag", moved >= 140, f"moved={round(moved)} of 150")
    finally:
        gui.close()


def test_window_fits_at_larger_scale(pw, client):
    """The Settings window ends inside the screen at a larger ClickGUI scale."""
    set_clickgui_scale(client, 1.5)
    gui = None
    try:
        gui = Gui(pw, client, viewport=(1280, 720))
        gui.page.locator(".tab-button", has_text="Settings").click()
        time.sleep(1.5)
        rect = gui.page.locator(".window").first.bounding_box()
        check("the Settings window fits the screen at a larger scale", rect["y"] + rect["height"] <= 720.5,
              f"bottom={round(rect['y'] + rect['height'])}")
    finally:
        if gui:
            gui.close()
        set_clickgui_scale(client, 1.0)


def test_shortcut_help(pw, client):
    """The ? button lists the shortcuts; Escape closes it."""
    gui = Gui(pw, client)
    try:
        gui.page.locator(".toolbar button[aria-label='Keyboard shortcuts']").click()
        shown = gui.page.locator(".shortcut-help").is_visible()
        gui.page.keyboard.press("Escape")
        time.sleep(0.4)
        hidden = gui.page.locator(".shortcut-help").count() == 0
        check("the ? button shows the shortcuts", shown)
        check("Escape closes the shortcuts", hidden)
    finally:
        gui.close()


TESTS = [test_settings_stay_current, test_typing_never_reaches_the_game, test_tab_in_a_field_keeps_the_tab,
         test_toggle_shows_real_state, test_panels_fit_small_window, test_panels_fit_high_scale,
         test_saved_panel_comes_back, test_expanded_panel_fits, test_engine_filters, test_enabled_only,
         test_favourites, test_keyboard_navigation, test_arrow_down_enters_the_modules, test_shortcut_help,
         test_collapsed_panels_build_no_rows, test_switching_tabs_keeps_the_clickgui,
         test_tab_from_the_auto_focused_search, test_expanded_bottom_panel_fits, test_shortcuts_closed_on_reopen,
         test_editor_click_keeps_position, test_expanded_panel_drags_down, test_window_fits_at_larger_scale]


def main():
    client = MCBridgeClient.auto_detect().wait_until_ready()
    only = sys.argv[1:]
    with sync_playwright() as pw:
        for test in TESTS:
            if only and test.__name__ not in only:
                continue
            try:
                test(pw, client)
            except Exception as e:  # a crashed check counts as a failure
                check(test.__name__, False, repr(e)[:300])
    print(f"{sum(results)}/{len(results)} checks passed")
    sys.exit(0 if all(results) else 1)


if __name__ == "__main__":
    main()
