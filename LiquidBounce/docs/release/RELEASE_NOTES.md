# MeteorBounce {{VERSION}}

Feature & reliability release of **MeteorBounce** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) —
merging **LiquidBounce**, **Meteor Client**, **Wurst / Wurst7-CevAPI**, **ThunderHack-Recode** combat ports,
**Anubis 0.9.9**, **Baritone**, and a native **Tungsten** physics pathfinding engine (ported from
**UnionClef / Tungsten**) into one Fabric client with a Cosmic Console Glass UI, real-time generative
dark-cosmic menu music, Ed25519-signed auto-updates, an in-client Companion Mod Downloader, opt-in
**Anti-Cheat Identification & Reversible Active Adaptation**, and flag-gated AI Agent MCP operability.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified
automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## Highlights in {{VERSION}}

### Passive Anti-Cheat Fingerprinting & ClickGUI `AntiCheatChip`
- **Multi-Signal Passive Fingerprinter (`AntiCheatScorer` & upgraded `ServerObserver`):** Identifies
  common server anti-cheats passively from transaction/ping cadence & ID patterns, server brand,
  registered plugin channels, and anarchy host hints — covering **GrimAC**, **Updated-NoCheatPlus /
  NCP**, **Spartan**, **Vulcan**, **Matrix**, **Intave**, **Polar**, **Verus**, **Hypixel**,
  **Anarchy**, and **Vanilla** without sending intrusive probe packets.
- **Hardened Proxy & World Lifecycle:** Clears stale plugin channels on proxy sub-server switches
  (Velocity / BungeeCord), distinguishes real disconnects (`WorldChangeEvent(null)`) from dimension
  transfers, and filters bare Paper 26.2 servers cleanly as Vanilla with zero false positives.
- **ClickGUI Toolbar Integration:** New **AC** status chip placed directly beside the **Baritone**
  chip in the ClickGUI toolbar (**Left-click** opens the Cosmic Console **Anti-Cheat Panel** modal;
  **Right-click** toggles Active Adaptation on/off immediately). Includes an explicit honesty notice
  that no client setting can guarantee anti-cheat bypass.

### Reversible Active Adaptation (Opt-In, Default OFF)
- **Zero-Footprint Snapshot & Exact Restore:** When toggled ON, adapts enabled movement/combat
  modules (`Velocity`, `Speed`, `NoFall`, `LiquidWalk`, `Scaffold`, `Fly`, `Blink`, `Timer`,
  `KillAura`, etc.) — including modules toggled on *after* enabling Active Adapt — to safer sub-modes
  and ceilings tuned for the detected (or manually selected) profile and strictness (`Anarchy Loose`,
  `Balanced`, `Conservative`).
- **User Control First:** Any setting you manually edit is automatically marked `userPinned` and left
  alone; individual modules can be exempted via UI or `.mb ac exempt`; and turning Active Adapt OFF,
  switching servers, or disconnecting restores every adapted value bit-for-bit to your original config.

### Approach C Opt-In Packet Hygiene Guards
- Five individually toggleable outbound packet sanitizers (disabled when Active Adapt is OFF, with
  live per-rule counters in the ClickGUI panel, HUD, and `.mb ac hygiene`):
  1. **Slot Deduplication (`dedupSlot`):** Drops redundant `SetCarriedItem` packets.
  2. **Rotation GCD & Pitch Clamping (`rotationGcd`):** Applies sensitivity-derived mouse GCD steps
     and clamps `NaN`/±90° pitch while preserving exact server-requested teleport-confirm rotations.
  3. **Action & Sprint Order (`actionSprintOrder`):** Normalizes attack/sprint/entity-action packet
     ordering to avoid bad-packet flags.
  4. **Post-Setback Settle (`postSetbackSettle`):** Briefly suppresses conflicting outbound movement
     bursts right after a confirmed server setback.
  5. **Timer Budget Ceiling (`timerBudgetGuard`):** Clamps effective timer speed to a safe profile
     ceiling even when `Timer` is manually pinned high.

### Smart Per-Module `SetbackWatchdog`, `.mb ac` & MCP (`39` Tools)
- **Culprit Attribution & False-Positive Immunity:** Upgraded `FlagCheck` + `SetbackWatchdog` tracks
  per-module setback bursts, pauses only the offending module with timed auto-resume and a `1200ms`
  post-pause cascade grace window, and ignores legitimate Ender Pearl throws, Chorus Fruit teleports
  (including the full 1600ms eat window), dimension changes, and respawns.
- **Commands, HUD, REST/WS & MCP:** Added `.mb ac` (`status`, `adapt`, `profile`, `strictness`,
  `hygiene`, `exempt`, `restore`), upgraded `AntiCheatDiagnostics` HUD card, `AuthPlugin`-guarded
  `/api/v1/client/anticheat/*` REST + `antiCheatStatus` WebSocket events, `SelfDestruct` cleanup,
  and the new read-only `OBSERVE` MCP tool **`getAntiCheatStatus`** (bringing the MCP catalog to
  **39 tools**).
- **Verified Against Real Paper 26.2 Servers:** Tested live against local Paper `26.2-135` running
  **GrimAC 2.3.75**, **Updated-NoCheatPlus 3.17.1-b293**, **Spartan 4.0.9.0**, and Vanilla Paper 26.2
  (reproducible locally with `scripts/run_local_ac_server.py`).

## Carried Forward from v0.41.0
- **Anubis 0.9.9 Engine Integration:** 19 native Kotlin ports across Visuals, Combat, and World Finders.
- **Ed25519-Verified Companion Mod Downloader:** 23 curated Fabric mods + live Modrinth search with SHA-512 verification.
- **Flag-Gated AI Agent & MCP Operability:** Default-OFF local MCP server (`-Dmeteorbounce.mcp=...`), 4 tiers, 7 scopes, zero-config stdio bridge, and **39 tools**.
- **Baritone, Unified Tungsten & Autopilot:** Native C++20 SIMD / Apple Metal `20 Hz` MPPI & macro A* bundled for macOS (universal arm64 + x86_64 + Metal), Linux (x86_64 & arm64), and Windows (x86_64).

## Install or Upgrade

- **Existing `v0.41.0` users:** MeteorBounce's Ed25519-signed in-client updater will display a
  **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop
  `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See
  `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

- Anti-cheat detection is heuristic and passive, and Active Adaptation / Packet Hygiene reduce avoidable
  flags on compatible servers — **no client setting can guarantee anti-cheat bypass**.
- Windows and Linux native libraries are cross-compiled with Zig; runtime parity is verified in CI/containers
  rather than on every physical GPU/OS combination.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the
  Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for
LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI
(cev), ThunderHack-Recode (Pan4ur), Anubis 0.9.9 (4ldenz, GPL-3.0-only), Tungsten (KaptainWutax &
Hackerokuz, CC0-1.0), UnionClef / AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv,
Brady & contributors, LGPL-3.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
