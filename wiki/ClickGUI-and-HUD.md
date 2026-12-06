# ClickGUI, HUD & Generative Menu Audio

## Cosmic Console Glass Design (Pass 1 & Pass 2)

MeteorBounce ships with a unified obsidian-violet glass theme built on Svelte 5 and rendered through Chromium OSR (MCEF):

- **Typography:** Full bundled Inter font weight scale (`300` Light through `800` ExtraBold) with `tabular-nums` on live telemetry (FPS, TPS, coordinates, timers, health bars, scoreboard scores).
- **Iconography:** 42 crisp geometric cosmic SVG icons across the Title Screen, ClickGUI categories, TabGUI, and HUD notifications.
- **Translucent Glass & OpenGL Blur:** HUD cards use translucent obsidian-violet gradients so Minecraft's live OpenGL HUD blur shines cleanly through Watermark, ArrayList, TargetHud, Effects, KeyBinds, Scoreboard, and Notifications.

## Navigating the ClickGUI

Press **Right Shift** (or **U**) to open the ClickGUI:

- **Engine Filter Bar:** Filter instantly between **All**, **LiquidBounce**, **Meteor**, **Wurst**, **CEV**, **Thunder**, and **Anubis**, plus **Enabled only** and **Favourites** (star any module to pin it).
- **Baritone & Anti-Cheat Chips:** Quick toolbar chips right in the ClickGUI header — **Baritone** opens the Rules/Safe/Autopilot panel, and **AC** shows the passively detected server anti-cheat (**Left-click** opens the **Anti-Cheat Panel** modal; **Right-click** toggles reversible Active Adaptation on/off).
- **Rich Search:** Matches module names, multi-word queries (`"auto tool"`), and descriptions (`"fall damage"` finds every NoFall variant across engines).
- **Arrange Button:** Automatically tidies all category panels so they fit the current window size and GUI scale without overlapping.
- **Conflict Banner:** Highlights cross-engine clashes (e.g., two modules fighting over aim, movement, hotbar, timer, or the same keybind) and lists any sandbox module auto-disabled after repeated exceptions.
- **Input Isolation:** Typing inside any ClickGUI text/number/color/search box never leaks keystrokes to Minecraft (`Right Shift` won't close the GUI and `InventoryMove` won't walk while typing).

## Default HUD Layout & NativeCards

MeteorBounce uses a non-overlapping default HUD out of the box (including safe migration for older saved layouts):

| Element | Default Position | Notes |
| :--- | :--- | :--- |
| **Watermark** | Top-Left (`Left: 14, Top: 12`) | MeteorBounce logo & version badge |
| **Performance Card** (Native) | Top-Left below Watermark | FPS, 1% low, TPS, ping, RAM |
| **Baritone Card** (Native) | Top-Center (`Top: 80`) | Visible while Baritone is active |
| **ArrayList** | Top-Right (`Right: 0, Top: 0`) | Active modules with engine badges & tags |
| **Scoreboard** | Right-Center (`Right: 15, CenterTranslated: -40`) | Classic vanilla right-middle slot, clearing ArrayList & Effects |
| **Effects** | Bottom-Right (`Right: 15, Bottom: 164`) | Stacks cleanly above Notifications |
| **Notifications** | Bottom-Right (`Right: 15, Bottom: 12`) | Animated severity-coded toast cards |
| **KeyBinds** | Disabled by default (`Right: 15, Bottom: 260`) | One click away in HUD Editor |

Open **HUD Editor** (tab in ClickGUI) to drag elements, enable additional NativeCards (Memory, Frame Time, Server TPS, FPS Graph, Anti-Cheat Diagnostics, Minimap, Cruise, Unified Active Modules), customize shared colors/radii in **HUD → NativeCards**, or click **Reset Layout**.

## Real-Time Generative Dark-Cosmic Menu Audio

Rather than bundling huge copyrighted audio loops, MeteorBounce synthesizes an evolving dark-cosmic soundtrack live on the JVM (`CosmicAmbientSynth`, ~0.5% CPU):

- **3 Cosmic Realms & 12 Consonant Open Voicings:** Dissonance-free Markov harmonic progressions with an L1-optimal 4-voice open voice-leading solver.
- **Harmony-Synchronized Releases:** Clashing tails release smoothly on chord changes with raised-cosine anti-click envelopes.
- **Submenu Low-Pass Ducking:** Smoothly ducks through a cozy `380 Hz` state-variable low-pass filter when browsing submenus (Multiplayer, Options, ClickGUI) and opens back up on the Title Screen.
- Toggle anytime via the **Music** button on the Title Screen bottom toolbar.
