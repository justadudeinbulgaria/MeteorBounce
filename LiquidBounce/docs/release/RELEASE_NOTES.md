# MeteorBounce {{VERSION}}

Major autonomy, opsec, enchanting, and UI release of **MeteorBounce** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — merging **LiquidBounce**, **Meteor Client**, **Wurst / Wurst7-CevAPI**, **ThunderHack-Recode** combat ports, **Anubis 0.9.9**, **Baritone**, and a native **Tungsten** physics pathfinding engine (ported from **UnionClef / Tungsten**) into one Fabric client with a Cosmic Console Glass UI, real-time generative dark-cosmic menu music, Ed25519-signed auto-updates, an in-client Companion Mod Downloader, opt-in **Anti-Cheat Identification & Reversible Active Adaptation**, **Client-Side OpSec Hardening**, **Autonomous Survival Goal Planning**, **EnchantPredictor**, and flag-gated **51-Tool AI Agent MCP** operability.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## Highlights in {{VERSION}}

### Unified `ServerContext`, Passive Fingerprinting & MC 26.2 Client-Side OpSec (`ModuleOpSec`)
- **Zero-Packet Passive Fingerprinting (`ServerObserver` & `PassiveFingerprintAnalyzer`):** Passively fingerprints server software (`Vanilla`, `Fabric`, `Paper`, `Purpur`, `Velocity`, `BungeeCord`, etc.) and predictive anti-cheats from incoming `ClientboundPingPacket` cadence (`>= 8` samples over `>= 400ms` at `>= 15 Hz`), interleaved dual-stream Grim+Vulcan detection, `BrandPayload` vs Brigadier command namespace / login flags / channel / `SelectKnownPacks` / Paper shared-RNG contradictions.
- **MC 26.2 Anti-Fingerprinting & Privacy Defenses (Default ON, Singleplayer Passthrough):**
  - `VANILLA_STEALTH` & `TRUSTED_FABRIC` policies stripping non-vanilla `KnownPack`s before `KnownPacksManager` selection and blocking/rewriting Fabric Networking API channels (`minecraft:register`, `minecraft:unregister`, `c:register`, `c:version`, `fabric:*`) without deadlocking Configuration.
  - **Locale-Aware `VanillaTranslationSandbox`:** Sandboxes Sign, Anvil, and Dialog screens strictly against the active vanilla locale + `PackSource.SERVER` packs + vanilla keybinds to defeat SNITCH/Unhacked translation & keybind probes without falling for mixed vanilla anti-blocker traps.
  - **Resource Pack SSRF, DNS-Rebinding & Cache Isolation:** OkHttp DNS-pinned HTTP transport + `PinnedSSLSocketFactory` for HTTPS, manual `30x` redirect re-validation (blocking `300`/`305`), zero proxy DNS leaks, full IPv4/IPv6 private/CGNAT/ULA/NAT64/6to4/mapped CIDR blocking, ExploitPreventer-compatible dual-key `(accountUUID, serverHash)` `DownloadQueue` cache isolation, and invalid-URL validation before `ResourceSpoofer`.
  - **Cookies, Telemetry & Unsigned Chat:** Instance-bound cross-domain `ClientboundTransferPacket` cookie isolation & atomic session reset, Mojang telemetry suppression, and race-free opportunistic unsigned chat gated on `enforcesSecureChat`.
- **Default Hardened-AC Passive-Only Lock:** Multiplayer joins enter a silent 40-tick `PROBING_JOIN` lock and escalate to passive S2C overlays on `HARDENED_ANTICHEAT` until explicitly overridden by the human (`.mb opsec override on`, auto-reset on disconnect or cross-server transfer). Preserves ClickGUI `enabled` toggles non-destructively across LiquidBounce, Meteor, and Wurst, blocks active Render hacks (`FreeCam`, `RemoteView`) and active probes (`AntiVanish` command probe), stops active Baritone/Tungsten/pilots/goals/MCP builders, and protects `OpSec` in `McpAccessPolicy.DEFAULT_DENYLIST`.
- **HUD, CLI & MCP:** New Cosmic Console `ServerContextHudComponent`, `.mb opsec` (`status`, `override`, `mode`, `trust`), and read-only MCP tool **`getServerContext`**.

### Autonomy Track 3 — Hierarchical Survival `GoalPlanner`, Chest Memory & 10 MCP Goal Tools
- **Hierarchical Crafting & Resource Planner (`GoalPlanner` & `GoalTaskManager`):** Plans and autonomously executes multi-step Survival item and kit goals (e.g., `.mb goal iron_pickaxe`, `.mb goal nether_kit`) — combining inventory auditing, remembered chest withdrawal, block gathering, tree felling, crafting-table placement & 3×3 crafting, furnace smelting, passive/hostile mob hunting, and workstation reclamation.
- **SMP-Safe `ChestMemoryStore`:** Passively remembers opened container contents partitioned by `(endpointKey, sessionTransferEpoch)` with zero speculative probing.
- **HUD, CLI & 10 New MCP Tools:** `GoalProgressHudComponent`, `.mb goal` commands, and 10 scoped MCP tools (`planGoal`, `startGoal`, `goalStatus`, `pauseGoal`, `resumeGoal`, `cancelGoal`, `getChestMemory`, `withdrawFromChest`, `smeltItem`, `huntMob`).

### Cross-Platform `ModuleEnchantPredictor` (MC 26.2)
- **Pure-Kotlin RNG Engine:** Zero-packet `2^16` BitSet narrowing (`xpSeed` candidate solver) plus 48-bit player LCG sync & multi-roll lookahead (automatically locked to zero-packet single-roll probabilities on `PAPER_OR_PURPUR` and `HARDENED_ANTICHEAT` profiles).
- **`EnchantmentScreen` Telemetry Overlay:** Obsidian-violet Cosmic Console side panel and slot tooltips shown strictly inside `EnchantmentScreen` with live enchantment probabilities, candidate counts, and bookshelf/slot inspection.

### Autonomy Tracks 1–2 — GrimAC Physics Parity, `SurvivalSupervisor` & Native Hardening
- **Native C++20 SIMD / Apple Metal Hardening:** Exact GrimAC + `oxidized-mc/physics` movement parity, hardened Tungsten executor, Boat/Elytra/Cruise pilots, and `TungstenLoopSafeguard`.
- **Unified Autonomy Arbitration:** `SmartContextSnapshot`, `ResourceLeaseArbiter`, `ModuleSurvivalSupervisor`, `SURVIVAL_CONTROLLER`, and `getSmartStatus` MCP telemetry.

### Clean-Room ClickGUI & HUD Pass 3
- Upgraded Cosmic Console ClickGUI with refined search, interactive sliders, profile/config management, live ESP preview, KeyBinds overview, and HUD layout polish.

### 51-Tool AI Agent MCP Catalog
- Expanded from 39 to **51 MCP tools** (`getSmartStatus`, `getServerContext`, and 10 Track 3 goal/chest/smelt/hunt tools), with Hardened-AC lock blocking all non-`OBSERVE` MCP tools even under `FULL` tier and `OpSec` protected in the 11-module default denylist.

## Carried Forward from v0.42.0
- **Passive Anti-Cheat Adapter & Reversible Active Adaptation:** Multi-signal fingerprinting, ClickGUI **AC** toolbar chip, reversible adaptations with user pins, 5 opt-in Approach C Packet Hygiene guards, and `SetbackWatchdog`.
- **Anubis 0.9.9 Engine Integration:** 19 native Kotlin ports across Visuals, Combat, and World Finders.
- **Ed25519-Verified Companion Mod Downloader:** 23 curated Fabric mods + live Modrinth search with SHA-512 verification.
- **Baritone, Unified Tungsten & Autopilot:** Native C++20 SIMD / Apple Metal `20 Hz` MPPI & macro A* bundled for macOS (universal arm64 + x86_64 + Metal), Linux (x86_64 & arm64), and Windows (x86_64).

## Install or Upgrade

- **Existing `v0.42.0` users:** MeteorBounce's Ed25519-signed in-client updater will display a **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

- Anti-cheat detection and passive server fingerprinting are heuristic, and OpSec / Active Adaptation reduce avoidable leaks and flags — **no client setting can guarantee anti-cheat bypass or undetectability**.
- Windows and Linux native libraries are cross-compiled with Zig; runtime parity is verified in CI/containers rather than on every physical GPU/OS combination.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI (cev), ThunderHack-Recode (Pan4ur), Anubis 0.9.9 (4ldenz, GPL-3.0-only), Tungsten (KaptainWutax & Hackerokuz, CC0-1.0), UnionClef / AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv, Brady & contributors, LGPL-3.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
