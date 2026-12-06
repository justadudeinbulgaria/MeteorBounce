# MeteorBounce {{VERSION}}

Feature & reliability release of **MeteorBounce** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) —
merging **LiquidBounce**, **Meteor Client**, **Wurst / Wurst7-CevAPI**, **ThunderHack-Recode** combat ports,
**Anubis 0.9.9**, **Baritone**, and a native **Tungsten** physics pathfinding engine (ported from
**UnionClef / Tungsten**) into one Fabric client with a Cosmic Console Glass UI, real-time generative
dark-cosmic menu music, Ed25519-signed auto-updates, an in-client Companion Mod Downloader, and
flag-gated AI Agent MCP operability.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified
automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig` (and `docs/companion-catalog.json.sig` on `main`)

## Highlights in {{VERSION}}

### Anubis 0.9.9 Engine Integration (19 Native Ports)
- Added 19 native Kotlin ports from **Anubis 0.9.9** (`GPL-3.0-only`, by `4ldenz`) under a dedicated
  **ANUBIS** engine badge, ClickGUI filter, Interconnect families, and `.anubis` / `.mb anubis` commands:
  - **Visuals (4):** `TargetEsp`, `FloatingRelics`, `RelicParticles` (with procedural Egyptian 3D glyph
    renderer), and `WeaponInspect`.
  - **Combat (8):** `ShieldBreaker`, `CrystalOptimizer`, `HoverTotem`, `AutoInvTotem`, `KeyThrow`,
    `FriendGuard`, `MaceSwap`, and `SpearSwap`.
  - **Utility & World Finders (7):** `AntiVanish`, `PlayerDetection`, `SpawnerNametags`,
    `NetheriteFinder`, `PrimeChunkFinder`, `CoordSnapper`, and `AntiTrap`.

### Ed25519-Verified Companion Mod Downloader
- Built-in Cosmic Console **Companion Mods** manager (first-run prompt, Title Screen, Global Settings,
  and `.mb mods`) featuring 23 curated Fabric performance/QoL mods plus live Modrinth search.
- Verifies the remote catalog with Ed25519 (`docs/companion-catalog.json` + `.sig`, with bundled
  fallback), enforces SHA-512 integrity and local JAR collision guards, stages updates cleanly when
  Windows locks active JARs, and integrates with **Mod Menu**, **ViaFabricPlus**, and **Dynamic FPS**.

### Flag-Gated AI Agent & MCP Operability
- **Default-OFF Local MCP Server:** Normal launches reject `/mcp` with `403 Forbidden` and write no
  discovery beacons. Opt in explicitly via `-Dmeteorbounce.mcp=observe|survival|assisted|full`,
  `./launch_test.sh --mcp survival`, or `./launch_agentic.sh` (Full Agentic mode).
- **4 Permission Tiers & Live Safety Controls:** `OBSERVE`, `SURVIVAL`, `ASSISTED`, and `FULL` across
  7 toggleable scopes, a 10-module protected denylist, always-on credential/auth redaction, persistent
  Title & HUD active status pills (with native fallback), `.mb mcp`, and **Global Settings → AI Agent /
  MCP Bridge** (including a denylist editor, Emergency Stop, and a session-only red
  **Enable All (No Denylist) — This Session** override).
- **Zero-Config Stdio Bridge & 38 MCP Tools:** Auto-extracted Python 3 stdio bridge
  (`~/.frankenstein/meteorbounce_mcp_bridge.py`) for Claude Desktop, Claude Code, Cursor, Antigravity,
  Windsurf, and Codex — covering perception, multimodal `takeScreenshot`, 2×2/3×3 crafting, multi-tick
  Survival mining & directional/sneak redstone placement, batched `buildBlueprint`, Baritone/Tungsten
  navigation (`walkOnly` Survival-safe mode), and all 6 module engines.

### Baritone, Unified Tungsten & Autopilot Overhaul
- **Native C++20 SIMD / Apple Metal (`267/267` tests passing):** Fixed MPPI 180° moonwalk and
  crab-strafe regression, unexecutable water-bucket cliff drops, vertical `segmentLethal` checks,
  unloaded-chunk guards in `MacroPlanner`, lava-chasm bridging clearance, open-trapdoor and `+1Y`
  ascend height rules, Elytra water/midpoint hazards, CPU/Metal parity, and expanded GPU slab
  residency (`256 → 2048` slabs) with window eviction and compaction.
- **Kotlin Tungsten & Pilots:** Hardened `TraverseBreakPlace` bridging direction and aim-before-click
  gating, `PillarUp` / `DigDownward` centering, mined-stair jumps, door/fence-gate auto-opening,
  container & disallow-break protection, `MineProcess` direct handoff, `NO_ROUTE` Baritone fallback
  with 3s stalled-plan recovery, `TungstenWorldSync` chunk-generation locking, `ElytraPilot`
  `RotationManager` steering / hazard-rejected takeoffs / firework guards, `BoatPilot` pause /
  `walkOnly` / vertical reach fixes, and `Cruise` hand-back movement alignment.
- Cross-compiled C++20 native libraries refreshed and bundled for **macOS (universal arm64 + x86_64 + Metal)**,
  **Linux (x86_64 & arm64)**, and **Windows (x86_64)** via Java 25 FFM, with automatic Kotlin fallbacks.

## Install or Upgrade

- **Existing `v0.40.1` users:** MeteorBounce's Ed25519-signed in-client updater will display a
  **Verified Genuine** update banner on the Title Screen for one-click install.
- **Manual install:** Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop
  `meteorbounce-{{VERSION}}.jar` into `mods/` (remove any older `meteorbounce-*.jar`). See
  `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation).

## Known Limitations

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
