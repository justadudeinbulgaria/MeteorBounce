# MeteorBounce {{VERSION}}

Maintenance & hardening revision of **MeteorBounce 0.43** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) — introducing **Account-Aware OpSec (Official Vanilla Blend)** with a one-time per-account ClickGUI safety notice, a **Two-Tier Encrypted Server Auth Vault** with blind MCP auto-authentication, **59 AI Agent MCP tools**, real-world multiplayer survivability & anti-cheat detection fixes, and a clean-room procedural ASCII/CRT UI activity indicator.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## What's New in {{VERSION}}

### Account-Aware `OpSec` (Official Vanilla Blend) & Per-UUID ClickGUI Safety Notice
- **Dynamic Official vs. Offline OpSec Profile (`OpSecPolicy` & `ModuleOpSec`):** Automatically distinguishes official authenticated accounts (`Microsoft` / `Session`, non-`legacy`) from offline/cracked (`Cracked`) and disposable (`TheAltening`) sessions without mutating saved `modules.json` toggles.
  - On official accounts (`OFFICIAL_VANILLA` blend), stock Mojang chat signing and vanilla resource-pack headers/cache behavior are preserved so your client blends in naturally on official servers and pack CDNs, while keeping core stealth & exploit protections active (`stripKnownPacks`, `blockFabricChannels`, `vanillaTranslationSandbox`, `blockResourcePackSsrf`, `blockMojangTelemetry`, `isolateServerCookies`, `lockOnHardenedAc`).
  - On offline/cracked accounts (`OFFLINE_PRIVACY`), full per-server resource-pack cache isolation, `X-Minecraft-*` HTTP header stripping, and opportunistic unsigned chat remain active.
  - Power users can override anytime via `OpSec → AccountProfileMode` (`Auto` / `OfficialVanilla` / `OfflinePrivacy`).
- **Telemetry & CLI:** `officialAccount` and `accountProfile` are surfaced live across `ServerContextSnapshot`, `.mb opsec status`, REST `/api/v1/client/bridge/status`, and MCP `getServerContext`, refreshing immediately on `SessionEvent`.
- **One-Time Per-Account ClickGUI Safety Warning (`OfficialAccountWarningModal`):** Displays a one-time obsidian-violet safety notice the first time ClickGUI opens on each official account UUID (bounded 64-UUID persistence via `persistent_storage` + `localStorage`), summarizing ban risks for detectable modules and active OpSec protections. Never fires on Cracked or TheAltening sessions.

### Two-Tier Encrypted Server Auth Vault & Blind MCP Auto-Auth
- **Encrypted Credential Storage (`ServerAuthVault` & `AuthVaultCrypto`):** AES-256-GCM encrypted vault with PBKDF2-HMAC-SHA256 key derivation, full header AAD binding, atomic `0700`/`0600` file permissions, and zero-plaintext secret wiping on `SelfDestruct`.
  - **User Tier** (master-passphrase encrypted) + **MCP Auto-Auth Tier** (local machine key) let users manage offline-server `/login` and `/register` credentials via `.mb auth` or the native `AuthVaultScreen` (Title Screen / Alt Manager).
- **Blind MCP Authentication (`serverAuth` & `getAuthStatus`):** Allows AI agents to authenticate on supported offline auth servers (AuthMe, nLogin, OpeNLogin, Velocity limbo queues) without ever reading or seeing passwords — including right through an active Hardened-AC `OpSecHardenedLock` with automatic immediate re-lock afterwards.
- **Secret Hygiene:** Auth commands and vault/dialog screen inputs are excluded from `command_history.txt`, chat history buffers, `getOpenScreen`, and `ModulePacketLogger`; `PacketLogger` and `DebugRecorder` are added to `McpAccessPolicy.PERMANENT_DENYLIST`.

### 59-Tool AI Agent MCP Expansion (`+8` Tools)
- Added 6 interactive screen, chat, and movement tools (`getOpenScreen`, `clickScreenButton`, `typeScreenText`, `closeScreen`, `clickChatAction`, `moveInput`) plus 2 blind auth tools (`getAuthStatus`, `serverAuth`), expanding the flag-gated MCP catalog from **51 to 59 tools**.
- Strengthened `McpCommandContext` Layer-2 guards across `.toggle`, `.value`, `.mb mcp`, and `OpSec`, honoring custom command prefixes.

### Real-World Multiplayer Survivability & Detection Fixes
- **Anti-Cheat & ServerContext Accuracy:** Refined `AntiCheatScorer` and `ServerObserver` proxy/backend transition handling and `OpSecHardenedLock` re-lock behavior across Velocity/BungeeCord backend transfers.
- **Void / Limbo Protection (`VoidLimboGuard`):** Prevents false-positive panic/death heuristics (`DeathPredictor`, `RuleEngine`, `SmartContext`) while suspended in authentication or queue limbo dimensions.

### Clean-Room Retro ASCII/CRT UI Activity Indicator
- Added a compact bottom-right procedural Canvas 2D ASCII/CRT status indicator (`LesterActivityIndicator`, 100% original GPL-3.0 code) showing live working progress and chromatic glitch-to-checkmark completion feedback for ClickGUI config applies, MCP build/tool bursts, Companion Mod downloads, and account logins (`prefers-reduced-motion` aware, zero HUD toast overlap).

## Carried Forward from v0.43.0
- **Unified `ServerContext`, Passive Fingerprinting & MC 26.2 OpSec (`ModuleOpSec`)**
- **Autonomy Track 3 — Hierarchical Survival `GoalPlanner`, SMP-Safe `ChestMemoryStore` & 10 MCP Goal Tools**
- **Cross-Platform Pure-Kotlin `ModuleEnchantPredictor` & `EnchantmentScreen` Overlay**
- **Autonomy Tracks 1–2 — Native C++20 SIMD / Apple Metal GrimAC Physics Parity & `SurvivalSupervisor`**
- **Clean-Room Cosmic Console ClickGUI & HUD Pass 3, Anubis 0.9.9 (19 ports), Anti-Cheat Adapter & Packet Hygiene, and Ed25519-Verified Companion Mod Downloader**

## Install or Upgrade

- **Existing `v0.42.0` / `v0.43.0` users:** MeteorBounce's Ed25519-signed in-client updater will display a **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

- Anti-cheat detection and passive server fingerprinting are heuristic, and OpSec / Active Adaptation reduce avoidable leaks and flags — **no client setting can guarantee anti-cheat bypass or undetectability**.
- Windows and Linux native libraries are cross-compiled with Zig; runtime parity is verified in CI/containers rather than on every physical GPU/OS combination.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI (cev), ThunderHack-Recode (Pan4ur), Anubis 0.9.9 (4ldenz, GPL-3.0-only), Tungsten (KaptainWutax & Hackerokuz, CC0-1.0), UnionClef / AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv, Brady & contributors, LGPL-3.0), GrimAC (GPL-3.0), oxidized-mc/physics (MIT), MCEF (LGPL-3.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
