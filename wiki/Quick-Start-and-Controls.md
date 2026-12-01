# Quick Start & Controls

## Essential Keybindings

| Shortcut | Action | Notes |
| :--- | :--- | :--- |
| **Right Shift** or **U** | Open / close ClickGUI | Opens the unified obsidian-violet ClickGUI overlay |
| **Tab** (inside ClickGUI) | Switch GUI tabs | Cycles ClickGUI, Interconnect Hub, HUD Editor, and Settings |
| **G** | Open Guide & Presets | Launches the in-client MeteorBounce Guide & Quick Presets screen |
| **Arrow Keys / Space** (inside ClickGUI) | Keyboard navigation | Move across module rows and toggle without leaving the keyboard |
| **Escape** | Close dialogs / submenus | Dismisses Credits modal or ClickGUI cleanly without remounting the title screen |

## Essential Chat Commands

Client commands use the `.` prefix in chat:

- `.help` — List all registered commands and syntax
- `.mb` — Show engine status across LiquidBounce, Meteor, Wurst/CevAPI, Thunder, and Native SIMD
- `.mb smart` — Inspect current Smart Layer activity & danger context
- `.mb perf` — Profile per-module tick timings across Meteor and Wurst bridges
- `.b <subcommand>` — Control built-in Baritone (see [Baritone & Autopilot](Baritone-and-Autopilot))
- `.bind <module> <key>` — Bind or unbind any module from any engine
- `.interconnect` — Inspect or manage cross-engine Interconnect families

## Title Screen Controls

- **Meteor Bounce** button — Opens quick access to ClickGUI and Guide & Help directly from the title screen.
- **Music Toggle** (bottom toolbar) — Mutes or resumes the real-time generative dark-cosmic menu music (`CosmicAmbientSynth`).
- **Shader Toggle** — Toggles the animated cosmic aurora / meteor GLSL shader background.
- **Basic Mode** — Switches to vanilla Minecraft menus while keeping client modules available.
- **Credits** — Shows full attribution and links to upstream open-source projects (press **Escape** or click outside to close).
- **Verified Update Banner** — Appears automatically in the top-right corner whenever an Ed25519-verified newer compatible release is published.

## SelfDestruct & Privacy

- Running **SelfDestruct** unloads MeteorBounce cleanly, restores the vanilla title/icon/HUD, cancels async tasks, clears client chat history, removes mod containers from ModMenu, and — when wiping — deletes configs, session-installed update JARs, and `mods/meteorbounce-updates/`.
- The local web UI interop server binds strictly to `127.0.0.1` with a per-session random authentication token and protects sensitive routes (including commands, file dialogs, clipboard, session, exit, MCP, and update install) from untrusted remote themes.
