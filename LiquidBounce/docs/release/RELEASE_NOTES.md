# MeteorBounce {{VERSION}}

Feature & UX milestone release of **MeteorBounce 0.44** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — introducing **Quick Setup (reversible Automatic Configurator)**, **Simple View**, **7-Engine Interconnect (106 live families) with 1-Click Conflict Resolution**, **Tungsten movement & pathfinding reliability polish**, **Split Client hotkey capture & sandboxed MCP tools (61 total)**, and a comprehensive **Wiki catch-up**.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## What's New in {{VERSION}}

### Quick Setup (Reversible Automatic Configurator) & Everyday UX Clarity
- **Context-Aware Quick Setup (`Setup` chip in ClickGUI toolbar & `.mb autoconfig`):** Inspects your live `ServerContext`, official vs. offline account posture, and active conflicts to recommend one of **5 plain-English setups** (`Vanilla+ & Safety`, `Survival Helper`, `Strict Anti-Cheat PvP`, `Light Anti-Cheat PvP`, `Anarchy Full`) with honest risk disclaimers and advisories.
- **1-Click Reversible Undo:** Snapshots prior module states, Interconnect flags, Smart Automation switches, and rotation smoothing before applying a preset — click **Undo** (or run `.mb autoconfig undo`) to restore everything cleanly.
- **Simple View Toggle:** New `Simple` filter in the ClickGUI toolbar narrows the module browser to everyday essentials and currently enabled modules while keeping full 730+ module access one click away.

### 7-Engine Interconnect Hub (106 Families) & 1-Click Conflict Resolution
- **Full 7-Engine Classification:** [Interconnect Hub] now distinguishes all 7 module ecosystems — **LiquidBounce**, **Meteor Client**, **Wurst**, **Wurst7-CevAPI**, **ThunderHack-Recode**, **Anubis 0.9.9**, and hot-reloadable **Rhino JS Scripts** (`" - Script"` normalization) — with expanded families (`crystalaura`, `shieldbreaker`, `antitrap`, `debrisfinder`, `spawneresp`, `holesnap`, `esp`).
- **1-Click Conflict Resolver (`Fix All`):** Resolve overlapping aim, movement, hotbar, timer, and duplicate cross-engine keybind conflicts directly from the ClickGUI Conflict Banner, Quick Setup modal, or `.mb autoconfig fix-conflicts`.
- **Plain-English Controls:** Clearer labels across the Interconnect Hub and Smart Automation tab (`Run Together (Stack Engines)`, `Sync Shared Settings`, plain-English master toggle status).

### Tungsten Movement & Pathfinding Polish
- **Spatial Oscillation & Pause-Safe Stall Tracking:** `PlanProgress` now tracks both waypoint progression and a `1.25m` spatial anchor so repeated replan ping-pong loops recover/expire cleanly, while paused ticks (eating, combat pause, `BaritonePauseArbiter`) and fresh goals never cause premature expiration.
- **Clean Singleplayer Pause Release:** Opening the pause menu immediately clears synthetic movement/aim overrides, stops active block breaking, and releases resource leases while keeping your active path ready to resume on unpause.
- **Step, Door & Split Companion Parity:** Added vertical envelope guards on horizontal break/place steps (`|dy| <= 1.6`), two-block door raycast parity (clicking either upper or lower half opens the targeted door), and exact `GoalNear` arrival-radius parity across Baritone and Tungsten for Split Client companions.

### Split Client Polish & Sandboxed MCP Tools (61 Tools)
- **Interactive Focus-Swap Hotkey Capture:** Click **`Swap: <Key>`** in the Split Client header to capture any key directly (handles both GLFW `keyboardKey` events and DOM `keydown`; `Esc` cancels, `Backspace` unbinds) and saves even while `IDLE`, alongside role-aware **`Focus Main` / `Focus Alt`** labels.
- **Sandboxed Split Client MCP Tools:** Added `getSplitStatus` (`OBSERVE`, sanitized — omits pairing codes, PIDs, proxy endpoints, and raw logs) and `dispatchSplitCommand` (`NAVIGATION`, gated by pause and `OpSecHardenedLock`, strictly allowlisted to `FOLLOW_MAIN`, `COME_HERE`, `HOLD_POSITION`, `STOP_ALL`, and `FOCUS_SWAP`), expanding the MCP server to **61 tools**.

### Wiki & Documentation Catch-Up
- Added dedicated Wiki pages for **[Split Client](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Split-Client)**, **[ViaFabricPlus & Proxy Manager](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/ViaFabricPlus-and-Proxies)**, and **[Add-ons & Sandboxed Scripting](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Addons-and-Scripting)**, and updated Home, Sidebar, Interconnect/Quick Setup, Baritone/Tungsten, AI Agent MCP (61 tools), and FAQ.

## Carried Forward from v0.43.4, v0.43.3, v0.43.2, v0.43.1 & v0.43.0
- **Blank Title Screen & Windows 11 / Fabulously Optimized Startup Recovery (v0.43.4, Fixes #1):** Non-pausing RRLS `LoadingOverlay` compatibility, automatic Windows GPU `AcceleratedPaint` software fallback (`ScreenRecoveryWatchdog`), native escape-hatch recovery overlay, and `App.svelte` WebSocket boot race fixes.
- **Split Client — PlayStation-Style Solo Multiboxing (v0.43.3):** Isolated secondary JVM launcher, native GLFW tiling (`50/50 Side`, `50/50 Top`, `70/30 Main+Alt`), Focus-Follows-Audio, authenticated `127.0.0.1` companion telemetry & goal delegation, loopback-only local world sharing, single-source `ServerAuthVault`, cascading `SelfDestruct`, and 17 `.mb split` subcommands.
- **Deep ViaFabricPlus Integration, Privacy-Hardened Proxy Manager, Crash-Isolated Add-ons & Rhino 1.8.0 JS Scripting (v0.43.2)**
- **Account-Aware `OpSec` (Official Vanilla Blend), Two-Tier AES-256-GCM Server Auth Vault, Clean-Room Procedural CRT Activity Indicators & Autonomy Tracks 1–3 (v0.43.0–v0.43.1)**

## Install or Upgrade

- **Existing `v0.42.0` / `v0.43.x` users:** MeteorBounce's Ed25519-signed in-client updater will display a **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

- Anti-cheat detection, passive server fingerprinting, and Quick Setup profiles are heuristic — **no client setting or preset can guarantee anti-cheat bypass or undetectability**.
- Windows and Linux native libraries are cross-compiled with Zig; runtime parity is verified in CI/containers rather than on every physical GPU/OS combination.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI (cev), ThunderHack-Recode (Pan4ur), Anubis 0.9.9 (4ldenz, GPL-3.0-only), Tungsten (KaptainWutax & Hackerokuz, CC0-1.0), UnionClef / AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv, Brady & contributors, LGPL-3.0), GrimAC (GPL-3.0), oxidized-mc/physics (MIT), MCEF (LGPL-3.0), Mozilla Rhino 1.8.0 (MPL-2.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
