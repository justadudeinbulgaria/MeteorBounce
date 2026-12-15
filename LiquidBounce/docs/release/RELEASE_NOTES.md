# MeteorBounce {{VERSION}}

Feature revision of **MeteorBounce 0.43** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — introducing **Split Client (PlayStation-Style Solo Multiboxing)** with an isolated secondary JVM launcher, native GLFW split-screen tiling & Focus-Follows-Audio, authenticated `127.0.0.1` companion telemetry & Baritone/Tungsten goal delegation, loopback-only local world sharing, and single-source `ServerAuthVault` + cascading `SelfDestruct`.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## What's New in {{VERSION}}

### Split Client — PlayStation-Style Solo Multiboxing
- **In-Client Secondary JVM Spawner & Slot Isolation:** Launch a second isolated MeteorBounce instance (`P2`) directly from your main client (`P1`) into `<gameDir>/split/alt-1/`, sharing read-only Minecraft assets, mods, and JCEF browser libraries while stripping debug/MCP/session/quickPlay flags and automatically injecting `-XstartOnFirstThread` on macOS.
- **Native GLFW Split-Screen Tiling & Focus-Follows-Audio:** Tile `P1` and `P2` across **50/50 Side-by-Side**, **50/50 Top/Bottom**, or **70/30 Main + Alt** layouts with side-swapping, borderless mode, fullscreen/maximized baseline restoration, one-key focus switching (`Right Alt` or `.mb split swap` with clean cursor release), and transient Focus-Follows-Audio muting via `MixinSoundEngine` without modifying `options.txt`.
- **Authenticated `127.0.0.1` Companion Link & Goal Delegation:** Constant-time `X-MB-Split-Secret` + loopback-verified `/api/v1/client/split-peer/*` transport (isolated from `P1`'s `lb_code`, with an `8`-char single-use `5 min` manual pairing fallback), `5 Hz` live telemetry, and safe Baritone/Tungsten goal delegation (`Follow Me`, `Come Here`, `Hold`, `Stop All`, `.mb split cmd`) — zero raw 1:1 tick-identical input mirroring.
- **Security, Proxy, Vault & SelfDestruct Hardening:**
  - Enforces same-account collision rejection and `OpSecHardenedLock` when an official Microsoft/Mojang account is active on `P2`.
  - Delivers live `SAVED_ALT` sessions over `127.0.0.1` memory only (zero CLI credential leaks), routes `P2` game traffic through its dedicated proxy, and fails closed on unsupported `SOCKS4`/credentialed `SOCKS5` `forwardAuthentication`.
  - **Open LAN & Join Alt** binds strictly to `127.0.0.1:<port>` (zero `0.0.0.0`, zero `LanServerPinger` UDP multicast), bypasses `P2`'s external proxy on loopback, preserves Mojang online UUID verification for online `P2` accounts, and allows loopback offline login only for the authorized offline `P2` username.
  - Keeps `P1`'s `ServerAuthVault` as the single source of truth (non-persisting transient auth on `P2` syncing auto-registrations back to `P1`) and cascades `SelfDestruct` to wipe `<gameDir>/split/*/` client artifacts while preserving `saves/` and `screenshots/`.
- **Cosmic Console UI, HUD Card & CLI:** Accessible from the **Title Screen**, **Multiplayer**, and **ClickGUI → Settings → Split Client**, paired with a `140px` native **Split Client** HUD card (auto-hidden when standalone) and 17 `.mb split` CLI subcommands.

## Carried Forward from v0.43.2, v0.43.1 & v0.43.0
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
