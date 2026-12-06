# MeteorBounce

<p align="center">
  <img src="src/main/resources/resources/liquidbounce/logo_banner.png" alt="MeteorBounce Banner" width="600" />
</p>

<p align="center">
  <a href="https://fabricmc.net/"><img src="https://img.shields.io/badge/Minecraft-26.2-a855f7.svg?style=for-the-badge&logo=minecraft" alt="Minecraft 26.2" /></a>
  <a href="https://fabricmc.net/"><img src="https://img.shields.io/badge/Modloader-Fabric%200.18.4%2B-orange.svg?style=for-the-badge&logo=fabric" alt="Fabric" /></a>
  <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-25-dc2626.svg?style=for-the-badge" alt="Java 25" /></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-2.x-7c3aed.svg?style=for-the-badge&logo=kotlin" alt="Kotlin" /></a>
  <a href="https://svelte.dev/"><img src="https://img.shields.io/badge/Svelte-5-ff3e00.svg?style=for-the-badge&logo=svelte" alt="Svelte 5" /></a>
  <a href="https://isocpp.org/"><img src="https://img.shields.io/badge/Native-C%2B%2B20%20SIMD-00599c.svg?style=for-the-badge&logo=c%2B%2B" alt="C++20" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-green.svg?style=for-the-badge&logo=gnu" alt="License" /></a>
</p>

---

**MeteorBounce** is a unified **Minecraft 26.2** Fabric client fusing LiquidBounce, Meteor Client, Wurst7-CevAPI, ThunderHack-Recode, Anubis 0.9.9, and Baritone into a single mod with an obsidian-violet Cosmic Console ClickGUI, real-time generative dark-cosmic menu music, native C++20 SIMD acceleration, and an Ed25519-signed auto-updater.

- **Repository:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Releases:** <https://github.com/justadudeinbulgaria/MeteorBounce/releases>
- **Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>

---

## Component Origin & Attribution Matrix

| Subsystem | Upstream Project | Authors | License | Role in MeteorBounce |
| :--- | :--- | :--- | :--- | :--- |
| **Core Client Framework** | LiquidBounce | CCBlueX | GPLv3 | Base architecture, event bus, config system, Kotlin DSL |
| **Webview ClickGUI & HUD** | LiquidBounce Theme | CCBlueX | GPLv3 | Svelte 5 frontend, Chromium OSR backend via MCEF |
| **Crystal PvP & Utilities** | Meteor Client | Meteor Development | GPLv3 | 137 sandboxed Meteor modules bridged via `EventTransmuter` |
| **Utility Automation** | Wurst & Wurst7-CevAPI | Wurst-Imperium, cev | GPLv3 | 319 sandboxed Wurst/CevAPI hacks bridged across 33 event types |
| **Combat Ports** | ThunderHack-Recode | Pan4ur | GPLv3 | AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop, FastLatency |
| **Visuals, Combat & SMP Utilities** | Anubis 0.9.9 *(archived)* | 4ldenz | GPL-3.0-only | 19 native ports (`TargetEsp`, `FloatingRelics`, `RelicParticles`, `WeaponInspect`, `ShieldBreaker`, `CrystalOptimizer`, `HoverTotem`, `AutoInvTotem`, `KeyThrow`, `FriendGuard`, `MaceSwap`, `SpearSwap`, `AntiVanish`, `PlayerDetection`, `SpawnerNametags`, `NetheriteFinder`, `PrimeChunkFinder`, `CoordSnapper`, `AntiTrap`) |
| **Pathfinding & Automation** | Baritone | leijurv, Brady, Meteor Dev | LGPL-3.0 | Built-in `.b` pathing, mining, following, building (custom GPLv3 elytra planner) |
| **SIMD Raycasting & HUD** | Native Subsystem + Dear ImGui | MeteorBounce / Omar Cornut | GPLv3 / MIT | C++20 SIMD hotpoint solver, native chunk cache, performance HUD telemetry |
| **Interconnect, Music & Signed Updater** | MeteorBounce | MeteorBounce contributors | GPLv3 | 97 interconnect families, Smart layer, `CosmicAmbientSynth`, Ed25519 updater |

For full license notices and links, see [CREDITS.md](CREDITS.md).

---

## Controls & Keybindings

| Key / Shortcut | Action | Description |
| :--- | :--- | :--- |
| <kbd>Right Shift</kbd> or <kbd>U</kbd> | **Toggle ClickGUI** | Opens the unified obsidian-violet ClickGUI |
| <kbd>Tab</kbd> | **Switch GUI Tabs** | Cycles ClickGUI, Interconnect Hub, HUD Editor, and Settings |
| <kbd>G</kbd> | **Guide Screen** | Opens the MeteorBounce Guide & Presets screen |
| <kbd>.</kbd> in Chat | **Client Commands** | Prefix for commands (`.help`, `.mb`, `.b`, `.bind`, `.interconnect`) |

---

## Quick Start / Installation

1. Install **Fabric Loader 0.18.4+** for **Minecraft 26.2** and ensure your launcher uses **Java 25**.
2. Download `meteorbounce-0.40.1.jar` from [Releases](https://github.com/justadudeinbulgaria/MeteorBounce/releases).
3. Place `meteorbounce-0.40.1.jar` into your `.minecraft/mods` folder (Fabric API, Fabric Language Kotlin, Baritone, and multi-platform native libraries are already bundled).
4. Launch your Fabric 26.2 profile. Future official updates are verified automatically against our pinned Ed25519 public key (`SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`).

---

## Building from Source

```bash
git clone https://github.com/justadudeinbulgaria/MeteorBounce.git
cd MeteorBounce/LiquidBounce
./gradlew build
ls -lh build/libs/meteorbounce-0.40.1.jar
```

For complete build instructions, native cross-compilation, and testing, see [docs/BUILDING.md](docs/BUILDING.md).

---

## Documentation Index

- [Architecture & Bridges Guide](docs/ARCHITECTURE.md)
- [Baritone & Autopilot Guide](docs/BARITONE.md)
- [Add-on Development Guide](docs/ADDONS.md)
- [Module Index & Origins](docs/MODULES.md)
- [Interconnect Hub Guide](docs/INTERCONNECT.md)
- [Compilation & Building Guide](docs/BUILDING.md)
- [Credits & Licenses](CREDITS.md)
