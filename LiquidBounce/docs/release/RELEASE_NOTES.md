# MeteorBounce {{VERSION}}

Patch & stability release of **MeteorBounce 0.43** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — fixing blank/buttonless title screens on **Windows 11** and **Fabulously Optimized** modpacks (**Remove Reloading Screen** compatibility, automatic Windows GPU `AcceleratedPaint` software fallback, native WebUI recovery buttons, and `App.svelte` WebSocket startup race fixes).

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## What's New in {{VERSION}}

### Blank Title Screen & Modpack Startup Recovery (Fixes #1)
- **Remove Reloading Screen (RRLS) / Fabulously Optimized Compatibility:** `BrowserRenderer` and `/virtualScreen` now only treat **pausing** `LoadingOverlay` instances (`overlay.isPausing() == true`) as blocking native splashes, preventing RRLS's background reload overlay from hiding the MeteorBounce title menu over the background.
- **Automatic Windows 11 GPU `AcceleratedPaint` Software Fallback:** Added `ScreenRecoveryWatchdog` + `ScreenRecoveryCoordinator` and deterministic `BrowserReadyEvent` priority ordering. If Windows GPU `AcceleratedPaint` fails to paint a frame within `4s` (hybrid GPU, driver, or render-mod mismatch), MeteorBounce automatically switches to software rendering, persists the setting, and restarts the UI without requiring `F12`.
- **Un-Stuckable Native Recovery Overlay:** If the WebUI still hasn't painted after `5s`, `CustomSharedMinecraftScreen` now reveals clickable native Minecraft buttons (**Use Vanilla Menu**, **Retry WebUI**, and **Disable GPU Paint (F12)**) — completely hidden during normal launches — so users can never be soft-locked on an empty background. Also bypasses custom screens when `LB_BROWSER_SKIP` / `browser.skip` is active.
- **`App.svelte` WebSocket Boot Race & Route Acknowledgement Fix:** Registers `socketReady` and `virtualScreen` listeners synchronously before any `await`, isolates optional theme/storage failures, retries transient `/virtualScreen` boot requests, and confirms active routes via `confirmVirtualScreen(...)` so desyncs are detected and recovered automatically.

## Carried Forward from v0.43.3, v0.43.2, v0.43.1 & v0.43.0
- **Split Client — PlayStation-Style Solo Multiboxing (v0.43.3):** Isolated secondary JVM launcher (`<gameDir>/split/alt-1/`), native GLFW split-screen tiling (`50/50 Side`, `50/50 Top`, `70/30 Main+Alt`), `Right Alt` focus swap, Focus-Follows-Audio (`MixinSoundEngine`), authenticated `127.0.0.1` companion telemetry & Baritone/Tungsten goal delegation, loopback-only local world sharing, single-source `ServerAuthVault`, cascading `SelfDestruct`, native **Split Client** HUD card, Cosmic Console UI, and 17 `.mb split` subcommands.
- **Deep ViaFabricPlus & ViaVersion Client Integration:** Native MC 26.2 (`776`) + active-connection protocol resolution, two-way per-server protocol pinning, embedded ClickGUI **ViaFabricPlus** settings editor, **Protocol** HUD, and safe `ProtocolCompatGuard` / `ProtocolAutoAdapter`.
- **Restored & Privacy-Hardened Proxy Manager (SOCKS4 / SOCKS5 / HTTP):** Remote DNS over SOCKS5/HTTP, authenticated `OkHttp` bridge, fail-closed Bedrock/Auto-Detect leak guards, and credential redaction.
- **Hardened Meteor & Wurst Add-on Loaders + Sandboxed Rhino 1.8.0 JS Script Layer:** Per-addon crash isolation (`meteor-addons/`, `wurst-addons/`), Kotlin `object` entrypoints, `"provides": ["meteor-client", "wurst"]`, and hot-reloadable ES6 scripts (`Meteor Bounce/scripts/`) with strict `ClassShutter` + `250k`-op/`250ms` watchdog.
- **Account-Aware `OpSec` (Official Vanilla Blend) & One-Time Per-UUID ClickGUI Safety Warning**
- **Two-Tier AES-256-GCM Server Auth Vault (`.mb auth`, `AuthVaultScreen`) & Blind MCP Auto-Auth (59 MCP Tools)**
- **Clean-Room Procedural ASCII/CRT UI Activity Indicators (`ProceduralCrt` / `LesterActivityIndicator`)**
- **Unified `ServerContext`, Passive Fingerprinting & MC 26.2 OpSec (`ModuleOpSec`)**
- **Autonomy Tracks 1–3 — Native C++20 SIMD / Apple Metal GrimAC Physics Parity, `SurvivalSupervisor`, Hierarchical `GoalPlanner`, `ChestMemoryStore` & `ModuleEnchantPredictor`**
- **Clean-Room Cosmic Console ClickGUI & HUD Pass 3, Anubis 0.9.9 (19 ports), Anti-Cheat Adapter & Packet Hygiene, and Ed25519-Verified Companion Mod Downloader**

## Install or Upgrade

- **Existing `v0.42.0` / `v0.43.x` users:** MeteorBounce's Ed25519-signed in-client updater will display a **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

- Anti-cheat detection and passive server fingerprinting are heuristic, and OpSec / Active Adaptation reduce avoidable leaks and flags — **no client setting can guarantee anti-cheat bypass or undetectability**.
- Windows and Linux native libraries are cross-compiled with Zig; runtime parity is verified in CI/containers rather than on every physical GPU/OS combination.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI (cev), ThunderHack-Recode (Pan4ur), Anubis 0.9.9 (4ldenz, GPL-3.0-only), Tungsten (KaptainWutax & Hackerokuz, CC0-1.0), UnionClef / AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv, Brady & contributors, LGPL-3.0), GrimAC (GPL-3.0), oxidized-mc/physics (MIT), MCEF (LGPL-3.0), Mozilla Rhino 1.8.0 (MPL-2.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
