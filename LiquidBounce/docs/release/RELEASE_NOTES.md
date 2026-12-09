# MeteorBounce {{VERSION}}

Patch & hardening release of **MeteorBounce 0.43** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — delivering deep **ViaFabricPlus / ViaVersion** client & UI integration, a restored and privacy-hardened **SOCKS4 / SOCKS5 / HTTP Proxy Manager**, crash-isolated **Meteor & Wurst Add-on** loading, and a sandboxed, hot-reloadable **Mozilla Rhino 1.8.0 JavaScript Script Layer**.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## What's New in {{VERSION}}

### Deep ViaFabricPlus & ViaVersion Client Integration
- **Accurate Native 26.2 & Active-Connection Protocol Resolution:** Fixed `ProtocolUtil` for Minecraft 26.2 (protocol `776`), preferring live connection protocol over global dropdown state, with full support for `Auto Detect`, `Bedrock`, and 51 releases.
- **Two-Way Per-Server Protocol Pinning & Embedded UI:** Pin servers to a specific protocol right from **Multiplayer** (`Add / Edit Server`) with auto-reping, inspect and mutate all live ViaFabricPlus settings groups directly inside **ClickGUI → Settings → ViaFabricPlus** (`ViaFabricPlusCard`), and track active translation state in the new **Protocol** HUD element.
- **Safe Cross-Version Modules & Deep Telemetry:** Added **ProtocolCompatGuard** (UTF-16 surrogate-safe chat clamping, WorldEdit `//` wire-length checks, unsupported item/enchant/effect inspection) and **ProtocolAutoAdapter**, feeding live protocol & compatibility state into `ServerObserver`, `OpSec`, `AntiCheatPacketHygiene`, `Tungsten`, and MCP `getServerContext`.

### Restored & Privacy-Hardened Proxy Manager (SOCKS4 / SOCKS5 / HTTP)
- **Zero-Leak Routing & Remote DNS:** Restored the Proxy Manager (`ProxyManager`, `ProxyValidator`, Cosmic Console **Proxy Manager** screen, and REST API) with `InetSocketAddress.createUnresolved` + `NoopAddressResolverGroup` for remote DNS over SOCKS5/HTTP, plus an authenticated `OkHttp` bridge (`ProxiedHttpBridge`) for Mojang/Yggdrasil and HTTP download paths.
- **Fail-Closed Defaults & Zero Unsolicited Phone-Home:** Bedrock UDP/RakNet and ViaFabricPlus `Auto Detect` connections fail closed when a proxy is active (with explicit opt-in Bedrock bypass), zero CCBlueX or unproxied `ipinfo.io` calls, strictly scoped server-join `forwardAuthentication`, credential redaction across UI/logs/REST, and password preservation on proxy edits.

### Meteor & Wurst Add-on Loader Hardening
- **Per-Addon Crash Isolation & Kotlin Entrypoints:** Quarantines failing Fabric and folder add-ons (`meteor-addons/` and new `wurst-addons/`) without taking down sibling add-ons or the client, supports Kotlin `object` `INSTANCE` entrypoints, checks assignability with `Class.forName(..., false, cl)` prior to `<clinit>`, and declares Fabric `"provides": ["meteor-client", "wurst"]`.
- **Richer Setting Mirroring & Unified Inventory:** Hardened `MeteorModuleAdapter` and `WurstHackAdapter` (constant-body enum resolution, `NaN`/inverted slider bounds, fresh `SettingColor` instances, duplicate/reserved setting disambiguation, reentrant/throwing listener isolation, and dynamic custom Meteor categories) with unified `.mb addons` CLI and `GET /api/v1/client/addons` inspection.

### Sandboxed Hot-Reloadable Rhino 1.8.0 JS Script Layer
- **Strict Sandbox & Watchdog:** Bundled Mozilla Rhino `1.8.0` (`org.mozilla:rhino:1.8.0`, MPL-2.0) with an allowlist-only `ClassShutter`, hardened `SandboxedJavaObject` / `SandboxedWrapFactory`, removal of `BigInt` / typed arrays, bounded `repeat`/`padStart`/`padEnd`/`join`/`JSON.parse`, and a `250k`-op / `250ms` non-catchable `ScriptTimeoutException` watchdog.
- **Live Hot-Reload & UI Controls:** Debounced NIO `WatchService` with SHA-256 deduplication auto-reloads edits in `Meteor Bounce/scripts/`, paired with `.mb scripts`, REST `/api/v1/client/scripts/*`, and the **ClickGUI → Settings → Rhino JS Scripts** card (`+ Starter Script`, `.js` / `.js.disabled` toggles, live error diagnostics).

## Carried Forward from v0.43.1 & v0.43.0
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
