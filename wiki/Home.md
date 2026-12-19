<p align="center">
  <img src="https://raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/media/meteorbounce-hero.gif" alt="MeteorBounce animated logo" width="720" />
</p>

# Welcome to the MeteorBounce Wiki

**MeteorBounce** is an open-source Fabric client for **Minecraft 26.2** (Fabric Loader 0.18.4+, Java 25) that merges **LiquidBounce**, **Meteor Client**, **Wurst / Wurst7-CevAPI**, seven ported **ThunderHack-Recode** combat modules, 19 ported **Anubis 0.9.9** modules, **Baritone**, and a native **Tungsten** physics pathfinding engine (ported from **UnionClef / Tungsten**) into a single unified client.

## What Makes MeteorBounce Unique

| Pillar | Highlights |
| :--- | :--- |
| **Multi-Engine Core** | **730+ built-in modules in 22 categories across 7 engines**: LiquidBounce (incl. 7 ThunderHack-Recode ports), 137 Meteor Client, 319 Wurst / Wurst7-CevAPI, 19 Anubis 0.9.9 ports, and hot-reloadable Rhino 1.8.0 **JS Script** modules bridged cleanly in one ClickGUI. |
| **Cosmic Console UI & Quick Setup** | Obsidian-violet translucent glass HUD cards, live OpenGL HUD blur, full bundled Inter typography (`300–800`), 42 cosmic SVGs, **Simple View** filter, **Quick Setup / Automatic Configurator** with 1-click reversible Undo, and **1-Click Conflict Resolution**. |
| **Split Client (Solo Multiboxing)** | PlayStation-style split-screen multiboxing: isolated Secondary JVM (`P2`), GLFW window tiling (`50/50`, `70/30`), Focus-Follows-Audio, in-UI focus-swap key capture, `127.0.0.1` loopback LAN & companion link, and ServerAuthVault auto-login. |
| **ViaFabricPlus & Proxy Manager** | Deep ViaFabricPlus `4.6.1+` integration (per-server protocol pinning, `ProtocolAutoAdapter`, `ProtocolCompatGuard`) plus built-in `SOCKS4`/`SOCKS5`/`HTTP` Proxy Manager with Remote DNS and fail-closed Auth Forwarding guards. |
| **Add-ons & Sandboxed Scripting** | Hardened loaders for LiquidBounce, Meteor (`meteor-addons/`), and Wurst (`wurst-addons/`) add-ons, plus a sandboxed hot-reloadable Rhino 1.8.0 JavaScript scripting engine (`.mb scripts`). |
| **Generative Dark-Cosmic Audio** | Real-time JVM synthesizer (`CosmicAmbientSynth`, ~0.5% CPU) generating dissonance-free cosmic ambient music on menus with smooth `380 Hz` low-pass ducking in submenus. |
| **Ed25519-Signed Auto-Updater & Companion Mods** | Cryptographically verifies every official GitHub release and curated companion mod catalog against a pinned Ed25519 public key before downloading or installing into `mods/`. |
| **Anti-Cheat Adapter (Opt-In)** | Passive multi-signal anti-cheat fingerprinting, ClickGUI **AC** toolbar chip beside **Baritone**, reversible Active Adaptation with exact restore, 5 opt-in Approach C packet hygiene guards, and smart per-module `SetbackWatchdog`. |
| **ServerContext & Client OpSec** | Passive zero-packet server/anti-cheat fingerprinting (`ServerObserver`), default `VANILLA_STEALTH` (`KnownPack` & Fabric channel filtering, Sign/Anvil/Dialog `VanillaTranslationSandbox`, OkHttp DNS-pinned Resource Pack SSRF & per-server cache isolation, transfer cookie isolation, telemetry blocking), and default Hardened-AC passive-only locking (`.mb opsec`). |
| **Autonomy, GoalPlanner & EnchantPredictor** | Hierarchical Survival `GoalPlanner` + SMP chest memory + mob hunting + smelting (`.mb goal`), `SurvivalSupervisor`, GrimAC + `oxidized-mc/physics` native parity, and cross-platform pure-Kotlin MC 26.2 `EnchantPredictor` (`EnchantmentScreen` overlay). |
| **AI Agent & MCP Operability** | Opt-in, default-OFF local MCP server (`-Dmeteorbounce.mcp=...`) with 4 permission tiers, **61 tools** (including `getServerContext`, `getAuthStatus`/`serverAuth`, screen/chat interaction tools, `getSplitStatus`/`dispatchSplitCommand`, and 10 Goal/Chest/Smelt/Hunt tools), Hardened-AC lock gate, zero-config stdio bridge, persistent status pills, and Global Settings live controls. |
| **7-Engine Interconnect & Smart Layer** | **7-engine Interconnect Hub** (`LIQUIDBOUNCE`, `METEOR`, `WURST`, `CEV`, `THUNDER`, `ANUBIS`, `SCRIPT`), exclusive or stacked multi-deploy with safe option sync, 1-click conflict resolution, `SmartUtility`, `SmartVisuals`, `SmartProfiles`, and context-aware Quick Setup. |
| **Tungsten, Baritone & Native SIMD** | **Unified Tungsten Physics Engine** (native C++20 SIMD + Apple Metal `20 Hz` MPPI & macro A* ported from **UnionClef / Tungsten**) driving built-in `.b` / `#` Baritone movement by default, Rules & Safe mode, custom GPL-3.0 Nether Elytra Pilot, Boat Pilot, Cruise Mode, and bundled natives for macOS, Linux, and Windows. |

## Official Release Authenticity (Ed25519)

Every genuine MeteorBounce release is signed with our official Ed25519 key and verified automatically by the client:

- **Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **SHA-256 Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`

See **[Signed Auto-Updater & Verification](Signed-Auto-Updater-and-Verification)** for full verification details.

## Quick Links

- Ready to play? Start with **[Installation](Installation)** and **[Quick Start & Controls](Quick-Start-and-Controls)**.
- Exploring automation, multiboxing, or anarchy servers? Read **[Split Client](Split-Client)**, **[ViaFabricPlus & Proxies](ViaFabricPlus-and-Proxies)**, **[Add-ons & Scripting](Addons-and-Scripting)**, **[Anti-Cheat Identification & Active Adaptation](Anti-Cheat-Adapter)**, **[Baritone & Autopilot](Baritone-and-Autopilot)**, **[Interconnect, Quick Setup & Smart Layer](Interconnect-and-Smart-Layer)**, and **[AI Agent & MCP Operability](AI-Agent-MCP)**.
- Compiling yourself? Follow **[Building from Source](Building-from-Source)**.
- Attribution & GPL-3.0 compliance: see **[Credits & Licenses](Credits-and-Licenses)**.

> **Fair Warning:** MeteorBounce is a utility ("hacked") client. No module is undetectable. Use it in singleplayer, on anarchy servers, or on servers where you have permission.
