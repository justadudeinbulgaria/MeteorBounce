# MeteorBounce {{VERSION}}

First public release of **MeteorBounce** for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) —
merging **LiquidBounce**, **Meteor Client**, **Wurst** (with **Wurst7-CevAPI** features), modules
ported from **ThunderHack-Recode**, **Baritone**, and a native **Tungsten** physics pathfinding
engine (ported from **UnionClef / Tungsten**) into one Fabric client with a unified
Cosmic Console UI, generative dark-cosmic menu music, native C++20 SIMD / Metal acceleration,
and an Ed25519-signed auto-updater.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

## Release Authenticity (Ed25519)

This release is cryptographically signed with our official Ed25519 release key and verified
automatically by MeteorBounce's in-client updater:

- **Pinned Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **Public Key Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`
- **Signed Artifacts:** `release-manifest.json` + `release-manifest.json.sig`

## Highlights in {{VERSION}}

### Cosmic Console Visual Overhaul (Pass 1 & Pass 2)
- Unified obsidian-violet glass design language across the Title Screen, ClickGUI, HUD cards,
  and menus with translucent gradients that let live OpenGL HUD blur shine through.
- Full bundled Inter weight scale (`300–800`), tabular numerals for live telemetry, 42 crisp
  redrawn geometric cosmic SVGs, slim glass title rail with keyboard-accessible Credits modal
  (Escape dismissal + Tab focus trap), and custom animated shader background + loading overlay.
- Non-overlapping default HUD layout (including right-center `Scoreboard` alignment, stacked
  `Effects`/`Notifications`, compact `Performance` card, and safe migration for existing configs).

### Real-Time Generative Dark-Cosmic Menu Soundtrack (v5)
- Synthesized natively on the JVM (`CosmicAmbientSynth`, ~0.5% CPU) with zero copyright risk
  and zero large bundled audio loops: 3 Cosmic Realms across 12 consonant open voicings,
  dissonance-free 4-voice voice leading, harmony-synchronized release transitions, conversational
  FM Rhodes & chord-safe pulse, and smooth `380 Hz` low-pass ducking in submenus.

### Ed25519-Signed Auto-Updater
- Automatically checks `justadudeinbulgaria/MeteorBounce` GitHub Releases over a dedicated
  non-caching HTTPS transport with strict per-hop GitHub host validation.
- Verifies Ed25519 manifest signature against the pinned public key before parsing any field,
  enforces Minecraft version compatibility and SemVer 2.0.0 ordering, verifies downloaded JAR
  SHA-256 and exact byte size, and safely swaps the JAR on macOS/Linux (or stages into
  `mods/meteorbounce-updates/` on Windows when the running JAR is file-locked).
- Title-screen **Verified Genuine** update banner with one-click install and release notes;
  strictly protected by `AuthPlugin` against untrusted remote themes and cleaned by `SelfDestruct`.

### Multi-Engine Core, Interconnect & Smart Layer
- **713 modules in 22 categories:** 257 LiquidBounce (including 7 ThunderHack-Recode ports),
  137 Meteor Client, and 319 Wurst / Wurst7-CevAPI modules bridged across all 33 Wurst event types.
- **97 Interconnect families:** run counterparts exclusively or simultaneously with safe option
  sync and cross-engine conflict detection (aim, hotbar, movement, timer, keybinds).
- **Smart layer:** unified activity & danger context driving `SmartVisuals`, `SmartUtility`,
  and `SmartProfiles`.

### Unified Tungsten Physics Pathfinder, Baritone & Native C++20 SIMD / Metal
- **Tungsten Physics Engine (on by default for Baritone pathing):** Intercepts Baritone movement
  and drives tick-accurate Player, Boat, Elytra, and block-movement navigation via native
  C++20 SIMD + Apple Metal `20 Hz` MPPI rollouts and macro A* search (ported from **UnionClef /
  Tungsten**), complete with 3D rollout visualization, Compute Boost render throttling, and the
  Tungsten Automation HUD card (`.b tungsten`).
- Full `.b` / `#` Baritone integration (`baritone-meteor`) for task discovery, waypoints, Rules &
  Safe mode, area hazard evaluation, custom GPLv3 Nether Elytra Pilot, Boat Pilot, Cruise Mode,
  HUD cards, and native chunk caching.
- Cross-compiled native C++20 SIMD libraries bundled for **macOS (universal arm64 + x86_64 + Metal)**,
  **Linux (x86_64 & arm64)**, and **Windows (x86_64)** loaded via Java 25 FFM API (248/248
  native unit tests passing), with automatic Kotlin fallbacks on other platforms.

## Install

See `README.md` or the [Installation Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Installation):
Minecraft 26.2.x, Fabric Loader 0.18.4+, Java 25 — drop `meteorbounce-{{VERSION}}.jar` into `mods/`.

## Known Limitations

- Windows and Linux native libraries were cross-compiled and verified under Wine/containers rather
  than on physical machines.
- No module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or where allowed.
- Baritone's built-in path rendering and the goal marker can overlap; toggle *RenderGoal* in the
  Baritone module if you prefer only one.

## Source & Credits

GPL-3.0. Complete corresponding source: `meteorbounce-{{VERSION}}-sources.zip`. Full credits for
LiquidBounce (CCBlueX), Meteor Client (Meteor Development), Wurst (Wurst-Imperium), Wurst7-CevAPI
(cev), ThunderHack-Recode (Pan4ur), Tungsten (KaptainWutax & Hackerokuz, CC0-1.0), UnionClef /
AltoClef (3ndetz & contributors, GPL-3.0 / MIT), Baritone (leijurv, Brady & contributors,
LGPL-3.0), and Dear ImGui (Omar Cornut, MIT) are in `README.md` and `CREDITS.md`.
