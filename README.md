<div align="center">

<a href="https://github.com/justadudeinbulgaria/MeteorBounce/releases/latest">
  <img src="docs/media/meteorbounce-hero.gif" alt="MeteorBounce animated logo — red meteors bouncing on liquid violet waves expanding MB into MeteorBounce" width="760" />
</a>

# MeteorBounce

**A unified Fabric client for Minecraft 26.2 merging LiquidBounce, Meteor Client, Wurst7-CevAPI, ThunderHack-Recode, Anubis 0.9.9, Baritone, and a native Tungsten physics pathfinding engine — with a Cosmic Console Glass UI, real-time generative dark-cosmic menu music, C++20 SIMD / Metal acceleration, and Ed25519-signed auto-updates.**

<p>
  <a href="https://github.com/justadudeinbulgaria/MeteorBounce/releases/latest"><img src="https://img.shields.io/github/v/release/justadudeinbulgaria/MeteorBounce?style=for-the-badge&color=a855f7&label=Release" alt="Latest Release" /></a>
  <a href="https://fabricmc.net/"><img src="https://img.shields.io/badge/Minecraft-26.2-7c3aed?style=for-the-badge&logo=minecraft&logoColor=white" alt="Minecraft 26.2" /></a>
  <a href="https://fabricmc.net/"><img src="https://img.shields.io/badge/Fabric-0.18.4%2B-d97706?style=for-the-badge" alt="Fabric 0.18.4+" /></a>
  <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-25-ef4444?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 25" /></a>
  <a href="#genuine-release-verification-ed25519"><img src="https://img.shields.io/badge/Updates-Ed25519%20Signed-22c55e?style=for-the-badge" alt="Ed25519 Signed" /></a>
  <a href="LiquidBounce/LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-16a34a?style=for-the-badge&logo=gnu&logoColor=white" alt="GPL-3.0" /></a>
</p>

<p>
  <a href="https://justadudeinbulgaria.github.io/MeteorBounce/"><strong>Website</strong></a> &nbsp;·&nbsp;
  <a href="https://github.com/justadudeinbulgaria/MeteorBounce/releases/latest"><strong>Download v0.44.0</strong></a> &nbsp;·&nbsp;
  <a href="#visual-showcase"><strong>Showcase</strong></a> &nbsp;·&nbsp;
  <a href="#quick-install"><strong>Quick Install</strong></a> &nbsp;·&nbsp;
  <a href="#genuine-release-verification-ed25519"><strong>Verify Signature</strong></a> &nbsp;·&nbsp;
  <a href="#building-from-source"><strong>Build</strong></a> &nbsp;·&nbsp;
  <a href="#ai-agent--mcp-operability"><strong>AI Agent &amp; MCP</strong></a> &nbsp;·&nbsp;
  <a href="https://github.com/justadudeinbulgaria/MeteorBounce/wiki"><strong>Wiki &amp; Docs</strong></a> &nbsp;·&nbsp;
  <a href="https://github.com/justadudeinbulgaria/MeteorBounce/issues"><strong>Issues</strong></a>
</p>

</div>

---

> **Unofficial Community Merge:** MeteorBounce combines multiple open-source Minecraft clients into one Fabric mod. It is not affiliated with or endorsed by any upstream project. Full credit belongs to the upstream authors — see [Acknowledgements](#acknowledgements--licenses).

> [!TIP]
> **New in v0.44.0:** **Quick Setup** (reversible context-aware Automatic Configurator), **Simple View**, **7-Engine Interconnect (106 families) + 1-Click Conflict Resolution**, **Tungsten stall/pause/door/step polish**, **Split Client hotkey capture & 61-tool MCP**, and updated Wiki documentation!

> [!NOTE]
> **Dev Post-It — Known Issue & Fix In Progress**
> - **Tungsten / Baritone Pathfinding:** We are aware of inaccurate pathfinding edge cases and are actively working on a fix.
> - **Automation Stability:** General reliability and recovery improvements across autopilot and autonomous tasks are also underway.

## Visual Showcase

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/media/screenshot-title.png" alt="MeteorBounce Cosmic Console Title Screen" />
      <br /><sub><strong>Cosmic Console Title Screen</strong> — Animated GLSL aurora &amp; meteor shader, translucent glass rail, real-time menu music toggle, and verified update banner</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/media/screenshot-clickgui.png" alt="MeteorBounce Unified Multi-Engine ClickGUI" />
      <br /><sub><strong>Unified Multi-Engine ClickGUI</strong> — 730+ modules across LiquidBounce, Meteor, Wurst, CEV, Thunder, and Anubis with instant filters, search, Interconnect Hub, and HUD Editor</sub>
    </td>
  </tr>
</table>

<details>
<summary><strong>More screenshots (Anti-Cheat Identification &amp; Active Adaptation + Multiplayer &amp; ViaFabricPlus)</strong></summary>
<br />
<p align="center">
  <img src="docs/media/screenshot-anticheat.png" alt="MeteorBounce Anti-Cheat Identification, Active Adaptation & Packet Hygiene Panel" width="900" />
  <br /><sub><strong>Anti-Cheat Identification &amp; Active Adaptation (Opt-In)</strong> — Passive multi-signal GrimAC detection, reversible Active Adapt toggle, profile/strictness controls, and 5 live Approach C Packet Hygiene guards</sub>
</p>
<br />
<p align="center">
  <img src="docs/media/screenshot-multiplayer.png" alt="MeteorBounce Multiplayer Screen" width="900" />
  <br /><sub><strong>Multiplayer Menu</strong> — Obsidian-violet glass server browser with inline protocol switcher, Spoofer, and ViaFabricPlus integration</sub>
</p>
</details>

---

## Highlights

| Pillar | What It Brings |
| :--- | :--- |
| **Multi-Engine Core** | **LiquidBounce** base + headless sandboxed **Meteor Client** (137 modules) & **Wurst7-CevAPI** (319 hacks bridged across all 33 Wurst event types) + **ThunderHack-Recode** combat ports + **Anubis 0.9.9** (19 ported visuals, PvP utilities, AntiVanish & chunk finders) + bundled **Baritone** — all inside one ClickGUI with persistent settings. |
| **Cosmic Console Glass UI** | Obsidian-violet translucent HUD cards with live OpenGL HUD blur, full bundled Inter font scale (`300–800`), 42 redrawn geometric cosmic SVGs, animated boot loader & GLSL shader background, and non-overlapping default HUD anchors. |
| **Generative Dark-Cosmic Audio** | Synthesized live on the JVM (`CosmicAmbientSynth`, ~0.5% CPU): 3 Cosmic Realms, 12 consonant open voicings, dissonance-free 4-voice voice leading, harmony-synchronized releases, and `380 Hz` submenu low-pass ducking — zero copyrighted audio files. |
| **Ed25519-Signed Auto-Updater** | Checks official releases over an isolated non-caching HTTPS client with per-hop GitHub host validation, verifies Ed25519 manifest signatures against a pinned key before parsing, enforces MC `26.2` compatibility & JAR SHA-256 integrity, and installs safely into `mods/`. |
| **7-Engine Interconnect, Quick Setup & Smart Layer** | **106 Interconnect families across all 7 engines** (`LB`, `METEOR`, `WURST`, `CEV`, `THUNDER`, `ANUBIS`, `SCRIPT`), exclusive or stacked multi-deploy with safe option sync, **Quick Setup** reversible Automatic Configurator (5 plain-English setups, `.mb autoconfig`), **Simple View** toolbar toggle, **1-click Conflict Resolution (`Fix All`)**, and `SmartVisuals` / `SmartUtility` / `SmartProfiles`. |
| **ServerContext & Client OpSec** | Zero-packet passive server/anti-cheat fingerprinting (`ServerObserver`), account-aware **Official Vanilla Blend** vs. **Offline Anti-Tracking** (`OpSec → AccountProfileMode`) with a one-time per-UUID ClickGUI safety notice on official accounts, default `VANILLA_STEALTH` stripping non-vanilla `KnownPack`s & Fabric channels, locale-aware Sign/Anvil/Dialog `VanillaTranslationSandbox`, OkHttp DNS-pinned Resource Pack SSRF & per-server cache isolation, transfer cookie isolation, telemetry blocking, opportunistic unsigned chat, default Hardened-AC passive-only locking (`.mb opsec override on`), and a Two-Tier AES-256-GCM **Server Auth Vault** (`.mb auth`). |
| **Autonomy, GoalPlanner & EnchantPredictor** | Hierarchical Survival `GoalPlanner` + SMP-safe `ChestMemoryStore` + mob hunting + smelting (`.mb goal`), `SurvivalSupervisor` + `ResourceLeaseArbiter`, exact GrimAC + `oxidized-mc/physics` native parity, and cross-platform pure-Kotlin `EnchantPredictor` (BitSet narrowing + 48-bit LCG sync + `EnchantmentScreen` Cosmic Console overlay). |
| **Anti-Cheat Adapter (Opt-In)** | Passive multi-signal fingerprinting (**GrimAC**, **Updated-NCP**, **Spartan**, **Vulcan**, **Matrix**, **Intave**, **Polar**, **Verus**, **Hypixel**, **Anarchy**, **Vanilla**), ClickGUI **AC** toolbar chip beside **Baritone**, reversible **Active Adaptation** with exact restore & user pins, 5 opt-in **Approach C Packet Hygiene** guards, and smart per-module `SetbackWatchdog` with Ender Pearl / Chorus Fruit immunity. |
| **Tungsten, Baritone & Autopilot** | **Unified Tungsten Physics Engine** (ported from **UnionClef / Tungsten** into native C++20 SIMD + Apple Metal `20 Hz` MPPI & macro A*, on by default) driving Baritone `.b` / `#` movement, Rules & Safe mode, area hazard evaluation, custom GPL-3.0 **Nether Elytra Pilot**, **Boat Pilot**, **Cruise Mode**, and native chunk caching. |
| **Companion Mod Downloader** | Ed25519-verified curated catalog (23 performance/QoL Fabric mods) + live Modrinth search in the Cosmic Console UI and `.mb mods`, with SHA-512 verification, JAR collision guards, Windows locked-JAR staging, and Mod Menu / ViaFabricPlus / Dynamic FPS integration. |
| **Split Client (Solo Multiboxing)** | Launch an isolated secondary MeteorBounce JVM (`P2`) directly from your main client (`P1`) with native GLFW split-screen tiling (`50/50 Side`, `50/50 Top`, `70/30 Main+Alt`), `Right Alt` focus swap, Focus-Follows-Audio, authenticated `127.0.0.1` companion telemetry & Baritone/Tungsten goal delegation, loopback-only local world sharing, single-source `ServerAuthVault`, cascading `SelfDestruct`, native **Split Client** HUD card, and `.mb split`. |
| **ViaFabricPlus & Proxy Manager** | Native MC `26.2` (`776`) + active-connection protocol resolution (`Auto Detect`, `Bedrock`, 51 releases), two-way per-server protocol pinning, embedded ClickGUI **ViaFabricPlus** settings editor, safe **ProtocolCompatGuard** & **ProtocolAutoAdapter**, plus a privacy-hardened **SOCKS4 / SOCKS5 / HTTP Proxy Manager** with Remote DNS, authenticated `OkHttp` bridge, and fail-closed Bedrock/Auto-Detect leak guards. |
| **Add-ons & Rhino JS Scripting** | Per-addon crash-isolated **Meteor** (`meteor-addons/`) & **Wurst** (`wurst-addons/`) loaders with Kotlin `object` entrypoints, `"provides": ["meteor-client", "wurst"]`, and `.mb addons`, paired with a bundled sandboxed **Mozilla Rhino 1.8.0 ES6** script engine (`Meteor Bounce/scripts/`) featuring a strict allowlist `ClassShutter`, `250k`-op/`250ms` watchdog, live `WatchService` hot-reload, `.mb scripts`, and ClickGUI management. |
| **Native C++20 SIMD & Metal** | Cross-compiled libraries bundled for **macOS (arm64 + x86_64 + Metal)**, **Linux (x86_64 & arm64)**, and **Windows (x86_64)** via Java 25 FFM (294/294 native tests passing), with automatic Kotlin fallbacks everywhere else. |

---

## Quick Install

### Requirements
- **Minecraft 26.2.x** with **Fabric Loader 0.18.4+** ([fabricmc.net/use/installer](https://fabricmc.net/use/installer/))
- **Java 25** (Adoptium Temurin, Azul Zulu, or Oracle OpenJDK)
- **Zero extra required mods:** Fabric API, Fabric Language Kotlin, Baritone, and multi-platform native libraries are already bundled inside the JAR.

### Steps
1. Create a **Minecraft 26.2** Fabric profile configured to run on **Java 25**.
2. Download `meteorbounce-0.44.0.jar` from the [**Latest Release**](https://github.com/justadudeinbulgaria/MeteorBounce/releases/latest).
3. Drop the JAR into your `mods` folder and launch:

| Platform | Default `mods` Folder |
| :--- | :--- |
| **Windows** | `%APPDATA%\.minecraft\mods` |
| **macOS** | `~/Library/Application Support/minecraft/mods` |
| **Linux** | `~/.minecraft/mods` |

> **Recommended optional mods:** **ViaFabricPlus 4.6.1+** (multi-version servers) and **Sodium / Iris** (higher FPS & shader packs).

---

## Genuine Release Verification (Ed25519)

Every official MeteorBounce release publishes `release-manifest.json` and `release-manifest.json.sig` signed with our official Ed25519 release key, pinned directly in [`ReleaseVerifier.kt`](LiquidBounce/src/main/kotlin/net/ccbluex/liquidbounce/api/services/client/ReleaseVerifier.kt):

- **Public Key (X.509 SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **SHA-256 Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`

Verify any release manually with Java 25:

```sh
java tools/ReleaseSigner.java verify \
  --pubkey "MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=" \
  --manifest release-manifest.json \
  --sig release-manifest.json.sig \
  --jar meteorbounce-0.44.0.jar
```

On macOS/Linux, the in-client updater swaps the verified JAR atomically; on Windows (when the active JAR is file-locked), it stages the verified JAR safely inside `mods/meteorbounce-updates/` to prevent duplicate-mod-ID crashes. Pass `-Dmeteorbounce.disableUpdater=true` to disable update checks completely. See [Signed Auto-Updater & Verification](https://github.com/justadudeinbulgaria/MeteorBounce/wiki/Signed-Auto-Updater-and-Verification) for full security details.

---

## Controls & Commands

| Shortcut / Command | Action |
| :--- | :--- |
| <kbd>Right Shift</kbd> or <kbd>U</kbd> | Open / close unified ClickGUI |
| <kbd>Tab</kbd> *(in ClickGUI)* | Switch between ClickGUI, Interconnect Hub, Smart, HUD Editor, and Settings |
| <kbd>G</kbd> | Open interactive MeteorBounce Guide & Quick Presets |
| `.help` / `.mb` | List commands / show multi-engine & native acceleration status |
| <kbd>Right Alt</kbd> / `.mb split` | Swap focus between Primary & Secondary windows / launch, tile, and command Split Client |
| `.mb autoconfig` / `.mb smart` / `.mb opsec` / `.mb goal` / `.mb ac` / `.mb mcp` | Quick Setup & conflict fixer / Smart Layer context / ServerContext & OpSec lock / autonomous Survival goals / anti-cheat adaptation / live AI Agent MCP permissions |
| `.b goto` / `.b mine` / `.b tungsten` / `.b elytra` / `.b gui` | Drive built-in Baritone & Tungsten physics pathfinder, Rules & Safe mode, and Nether Elytra Pilot |

---

## AI Agent & MCP Operability

MeteorBounce includes a **flag-gated, visually transparent Model Context Protocol (MCP) server** (`POST /mcp` on `127.0.0.1`) and a **zero-config Python 3 stdio bridge** (`~/.frankenstein/meteorbounce_mcp_bridge.py` / [`scripts/meteorbounce_mcp_bridge.py`](scripts/meteorbounce_mcp_bridge.py)) for **Claude Desktop**, **Claude Code**, **Cursor**, **Antigravity**, **Windsurf**, and **Codex**:

- **Default-OFF Security:** Normal launches reject `/mcp` with `403 Forbidden` and write no discovery beacons. Enable explicitly with `-Dmeteorbounce.mcp=observe|survival|assisted|full` (JVM arg), `./launch_test.sh --mcp survival`, or `./launch_agentic.sh` (Full Agentic mode).
- **Scoped Tiers & Live Kill Switch:** **4 tiers** (`OBSERVE`, `SURVIVAL`, `ASSISTED`, `FULL`) and **7 toggleable scopes**, protected 11-module denylist (including `OpSec`) + always-on credential redaction, automatic Hardened-AC passive-only gate blocking non-`OBSERVE` MCP tools, persistent Title/HUD status pills (with native fallback), **Global Settings → AI Agent / MCP Bridge** (including a session-only red **`Enable All (No Denylist) — This Session`** override), and `.mb mcp` controls.
- **61 MCP Tools:** World/block/entity/inventory/chat/screen/anti-cheat (`getAntiCheatStatus`, `getSmartStatus`, `getServerContext`, `getOpenScreen`, `getAuthStatus`, `getSplitStatus`) perception, multimodal `takeScreenshot(includeImage=true)`, 2×2 & 3×3 `craftItem`, multi-tick Survival `mineBlock` & `placeBlock`, batched `buildBlueprint`, hierarchical `planGoal`/`startGoal`/`goalStatus`/`pauseGoal`/`resumeGoal`/`cancelGoal`, `getChestMemory`/`withdrawFromChest`/`smeltItem`/`huntMob`, UI/chat/input interaction (`clickScreenButton`, `typeScreenText`, `closeScreen`, `clickChatAction`, `moveInput`), blind `serverAuth` via the encrypted Server Auth Vault, allowlisted Split Client companion control (`dispatchSplitCommand`), `gotoXYZ`, `smartGoto`, `executeBaritone`, `setSmartAutomation`, and all 7 module engines (`lb`, `meteor`, `wurst`, `cev`, `thunder`, `anubis`, `script`).

Read the full plug-in configs, safety model, tool reference, and Survival building loop in [`docs/AGENT_MCP_GUIDE.md`](docs/AGENT_MCP_GUIDE.md) and the wiki page [`wiki/AI-Agent-MCP.md`](wiki/AI-Agent-MCP.md).

---

## Building from Source

**Prerequisites:** JDK 25, Node.js 22+, and optionally Make + a C++20 compiler (plus [Zig](https://ziglang.org) for cross-compiling natives).

```sh
# Build the Fabric mod JAR (runs Svelte build, JVM tests, detekt, and Kotlin ABI check)
cd LiquidBounce
./gradlew build
ls -lh build/libs/meteorbounce-*.jar
```

Or run the complete release pipeline (native build + 294 native tests, Svelte tests + typecheck + build, clean Gradle build, checksums, and GPL-3.0 corresponding source archive):

```sh
# Community source build (no private signing key required)
./build_release.sh --online --unsigned
```

Maintainers with a local Ed25519 private key (`$HOME/.config/meteorbounce/release-signing.key` or `METEORBOUNCE_SIGNING_KEY`) omit `--unsigned` to automatically sign and self-verify `release-manifest.json` + `release-manifest.json.sig`.

- Full build & cross-compilation guide: [`LiquidBounce/docs/BUILDING.md`](LiquidBounce/docs/BUILDING.md)
- Baritone reference: [`LiquidBounce/docs/BARITONE.md`](LiquidBounce/docs/BARITONE.md)
- Add-on development: [`LiquidBounce/docs/ADDONS.md`](LiquidBounce/docs/ADDONS.md)
- Full documentation & guides: [**MeteorBounce Wiki**](https://github.com/justadudeinbulgaria/MeteorBounce/wiki) (source markdown in [`wiki/`](wiki/))

---

## Repository Layout

| Path | Contents |
| :--- | :--- |
| `LiquidBounce/` | Main client (fork of LiquidBounce `nextgen` for MC 26.2) |
| `LiquidBounce/src/main/kotlin/.../frankenstein/` | Engine bridges, Interconnect families, Smart Layer, autopilot, ported modules |
| `LiquidBounce/libs/` | Unmodified Meteor, Wurst7-CevAPI, and Baritone sandbox JARs (see [`UPSTREAM.md`](UPSTREAM.md)) |
| `native/` | C++20 SIMD acceleration library & Dear ImGui telemetry HUD (Java 25 FFM) |
| `tools/` | `ReleaseSigner.java` (Ed25519 CLI), `build_sandboxes.sh`, `publish_wiki.sh` |
| `wiki/` | Markdown source published to the [GitHub Wiki](https://github.com/justadudeinbulgaria/MeteorBounce/wiki) |
| `scripts/` | Automated test & benchmark harnesses for a running client |
| `examples/liquidbounce-addon/` | Example add-on project |

---

## Acknowledgements & Licenses

MeteorBounce is built on the work of these open-source projects and their contributors:

| Project | Authors | License | Role in MeteorBounce |
| :--- | :--- | :--- | :--- |
| [**LiquidBounce**](https://github.com/CCBlueX/LiquidBounce) | CCBlueX & contributors | GPL-3.0 | Base client, Svelte 5 WebUI/MCEF, config/command/event core |
| [**Meteor Client**](https://github.com/MeteorDevelopment/meteor-client) | Meteor Development | GPL-3.0 | 137 sandboxed modules & utilities bridged via `EventTransmuter` |
| [**Wurst**](https://github.com/Wurst-Imperium/Wurst7) & [**Wurst7-CevAPI**](https://github.com/cev-api/Wurst7-CevAPI) | Wurst-Imperium, cev | GPL-3.0 | 319 sandboxed hacks, world map, opponent inspector, UI-Utils |
| [**ThunderHack-Recode**](https://github.com/Pan4ur/ThunderHack-Recode) | Pan4ur & contributors | GPL-3.0 | AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop, FastLatency |
| [**Anubis 0.9.9**](https://github.com/4ldenz/Anubis-client) *(archived; `Anubis-0.9.9-source.zip`)* | 4ldenz | GPL-3.0-only | 19 native ports: TargetEsp, FloatingRelics, RelicParticles, WeaponInspect, ShieldBreaker, CrystalOptimizer, HoverTotem, AutoInvTotem, KeyThrow, FriendGuard, MaceSwap, SpearSwap, AntiVanish, PlayerDetection, SpawnerNametags, NetheriteFinder, PrimeChunkFinder, CoordSnapper, AntiTrap |
| [**Tungsten**](https://github.com/KaptainWutax/Tungsten) ([1.21 fork](https://github.com/Hackerokuz/Tungsten)) | KaptainWutax, Hackerokuz & contributors | CC0-1.0 | Physics-accurate tick simulation & pathfinder foundation powering the active Baritone movement layer |
| [**UnionClef**](https://github.com/3ndetz/unionclef) ([AltoClef](https://github.com/gaucho-matrero/altoclef)) | 3ndetz & AltoClef contributors | GPL-3.0 / MIT | Ported Tungsten 1.21.11 physics, hazard, break/place & fast-planner rules (`native/src/tungsten`) and adapted MCP server design (`McpInteropServer`) |
| [**Baritone**](https://github.com/cabaletta/baritone) ([Meteor fork](https://github.com/MeteorDevelopment/baritone)) | leijurv, Brady & contributors | LGPL-3.0 | Bundled `.b` / `#` commands, task discovery (`mine`/`build`/`farm`/`explore`), waypoints, `IBaritone` API & fallback pathing (`nether-pathfinder` replaced by GPL-3.0 implementation) |
| [**GrimAC**](https://github.com/GrimAnticheat/Grim) | GrimAnticheat & contributors | GPL-3.0 | MC 26.2 movement, collision, boat, elytra & 65,536-entry `ModernVanillaMath` physics parity adapted into `native/src/tungsten/` & Apple Metal kernels |
| [**oxidized-mc/physics**](https://github.com/oxidized-mc/physics) | Dogukan Metan & contributors | MIT | Block speed-factor (`slow_blocks.rs`) and movement/collision parity reference in `native/src/tungsten/PlayerPhysics.cpp` |
| [**MCEF**](https://github.com/CCBlueX/mcef) | CinemaMod, CCBlueX & contributors | LGPL-3.0 | Embedded Chromium browser backend rendering LiquidBounce's Svelte 5 ClickGUI & WebHUD |
| [**Mozilla Rhino**](https://github.com/mozilla/rhino) | Mozilla Foundation & contributors | MPL-2.0 | Bundled (`1.8.0`) sandboxed ES6 JavaScript scripting runtime with strict allowlist `ClassShutter` and watchdog |
| [**Dear ImGui**](https://github.com/ocornut/imgui) | Omar Cornut | MIT | Optional native performance telemetry HUD |
| [**Fabric**](https://fabricmc.net) | FabricMC | Apache-2.0 | Fabric Loader, Fabric API, Fabric Language Kotlin |

MeteorBounce itself is licensed under the **GNU General Public License v3.0** ([`LiquidBounce/LICENSE`](LiquidBounce/LICENSE)). Complete attribution details are in [`LiquidBounce/CREDITS.md`](LiquidBounce/CREDITS.md) and exact pinned upstream commits are in [`UPSTREAM.md`](UPSTREAM.md).

---

## Fair Warning

This is a utility ("hacked") client. Using it on servers that do not allow cheats can get you banned, and no module is undetectable. Use MeteorBounce in singleplayer, on anarchy servers, or on servers where you have permission.
