# Credits & Licenses

MeteorBounce is an unofficial community merge of open-source Minecraft clients and libraries. All credit for upstream subsystems belongs to their original authors — please support the upstream projects.

MeteorBounce is distributed under the **GNU General Public License v3.0 (GPL-3.0)**, matching the upstream clients it builds upon. Every release ships its complete corresponding source code (`meteorbounce-<version>-sources.zip`) per GPL-3.0 §6.

## Upstream Attribution Matrix

| Project | Authors | License | Repository | Role in MeteorBounce |
| :--- | :--- | :--- | :--- | :--- |
| **LiquidBounce** (`nextgen`) | CCBlueX & contributors | GPL-3.0 | [CCBlueX/LiquidBounce](https://github.com/CCBlueX/LiquidBounce) | Base client framework, Svelte 5 WebUI/MCEF, config/command/event systems, core modules |
| **Meteor Client** | Meteor Development & contributors | GPL-3.0 | [MeteorDevelopment/meteor-client](https://github.com/MeteorDevelopment/meteor-client) | 137 sandboxed Meteor modules & utilities bridged via `EventTransmuter` |
| **Wurst Client** | Wurst-Imperium & contributors | GPL-3.0 | [Wurst-Imperium/Wurst7](https://github.com/Wurst-Imperium/Wurst7) | Wurst hacks (via Wurst7-CevAPI), bridged across all 33 Wurst event types |
| **Wurst7-CevAPI** | cev & contributors | GPL-3.0 | [cev-api/Wurst7-CevAPI](https://github.com/cev-api/Wurst7-CevAPI) | Extended Wurst hacks, world map, opponent inspector, UI-Utils |
| **ThunderHack-Recode** | Pan4ur & contributors | GPL-3.0 | [Pan4ur/ThunderHack-Recode](https://github.com/Pan4ur/ThunderHack-Recode) | 7 ported combat modules: AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop, FastLatency |
| **Anubis** (`0.9.9+mc1.21.11`) | 4ldenz | GPL-3.0-only | [4ldenz/Anubis-client](https://github.com/4ldenz/Anubis-client) *(archived/offline; `Anubis-0.9.9-source.zip`)* | 19 native ports: TargetEsp, FloatingRelics, RelicParticles, WeaponInspect, ShieldBreaker, CrystalOptimizer, HoverTotem, AutoInvTotem, KeyThrow, FriendGuard, MaceSwap, SpearSwap, AntiVanish, PlayerDetection, SpawnerNametags, NetheriteFinder, PrimeChunkFinder, CoordSnapper, AntiTrap |
| **Tungsten** | KaptainWutax, Hackerokuz & contributors | CC0-1.0 | [KaptainWutax/Tungsten](https://github.com/KaptainWutax/Tungsten) / [Hackerokuz/Tungsten](https://github.com/Hackerokuz/Tungsten) | Physics-accurate tick simulation & pathfinder foundation powering active Baritone movement (`frankenstein/tungsten`, `native/src/tungsten`) |
| **UnionClef** (Tungsten & AltoClef) | 3ndetz & AltoClef contributors | GPL-3.0 / MIT | [3ndetz/unionclef](https://github.com/3ndetz/unionclef) / [gaucho-matrero/altoclef](https://github.com/gaucho-matrero/altoclef) | Source reference for ported Tungsten 1.21.11 physics, hazard, break/place & fast-planner rules (`PlayerPhysics.cpp`, `RouteHazards.hpp`, `MacroPlanner.cpp`) and adapted MCP server design (`McpInteropServer.kt`) |
| **Baritone** (Meteor 26.2 fork) | leijurv, Brady & contributors | LGPL-3.0 | [cabaletta/baritone](https://github.com/cabaletta/baritone) / [MeteorDevelopment/baritone](https://github.com/MeteorDevelopment/baritone) | Bundled `.b` / `#` commands, task discovery (`mine`/`build`/`farm`/`explore`), waypoints, `IBaritone` API & fallback pathing (`nether-pathfinder` omitted and replaced by GPL-3.0 MeteorBounce implementation) |
| **GrimAC** | GrimAnticheat & contributors | GPL-3.0 | [GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim) | MC 26.2 movement, collision, boat, elytra & 65,536-entry `ModernVanillaMath` physics parity adapted into `native/src/tungsten/` & Apple Metal kernels |
| **oxidized-mc/physics** | Dogukan Metan & contributors | MIT | [oxidized-mc/physics](https://github.com/oxidized-mc/physics) | Block speed-factor (`slow_blocks.rs`) and movement/collision parity reference in `native/src/tungsten/PlayerPhysics.cpp` |
| **MCEF** | CinemaMod, CCBlueX & contributors | LGPL-3.0 | [CCBlueX/mcef](https://github.com/CCBlueX/mcef) | Embedded Chromium browser backend powering the Svelte 5 ClickGUI & WebHUD |
| **Mozilla Rhino** (`1.8.0`) | Mozilla Foundation & contributors | MPL-2.0 | [mozilla/rhino](https://github.com/mozilla/rhino) | Bundled sandboxed ES6 JavaScript scripting engine with strict allowlist `ClassShutter` and watchdog |
| **Dear ImGui** | Omar Cornut & contributors | MIT | [ocornut/imgui](https://github.com/ocornut/imgui) | Vendored in `native/` for optional native performance telemetry HUD |
| **Fabric** | FabricMC | Apache-2.0 | [fabricmc.net](https://fabricmc.net) | Fabric Loader, Fabric API, Fabric Language Kotlin |

## MeteorBounce Original Code (GPL-3.0)

- Cross-engine bridge architecture & mixins (`frankenstein/bridge`, `injection/mixins/meteor`, `injection/mixins/wurst`)
- 97 Interconnect families, Smart Layer (`SmartUtility`, `SmartVisuals`, `SmartProfiles`), and conflict detection
- Cosmic Console obsidian-violet theme overhaul (Pass 1 & Pass 2) and 42 custom geometric cosmic SVGs
- Real-time generative dark-cosmic ambient menu synthesizer (`CosmicAmbientSynth`)
- Ed25519 cryptographically signed auto-updater (`ReleaseVerifier`, `UpdateInstaller`, `tools/ReleaseSigner.java`)
- Native C++20 SIMD + Apple Metal acceleration library (`native/` — Unified Tungsten MPPI controller, trajectory/macro planners, zero-copy `TungstenWorldMirror`, target solver, chunk packer/scanner, elytra pathfinder, performance telemetry)

Exact pinned upstream commit hashes are tracked in [`UPSTREAM.md`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/UPSTREAM.md) and [`LiquidBounce/CREDITS.md`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/LiquidBounce/CREDITS.md).
