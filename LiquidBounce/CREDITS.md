# Credits & Licenses

MeteorBounce is a merge of several open-source Minecraft clients into one Fabric mod.
Almost all of its features come from the projects below; please support the originals.

MeteorBounce is licensed under the **GNU General Public License v3.0**, the same license
as the clients it is built from. The exact upstream commits are listed in `UPSTREAM.md`
in the source repository.

---

## Upstream clients

### LiquidBounce (base client)
- **Authors**: CCBlueX and contributors
- **Repository**: <https://github.com/CCBlueX/LiquidBounce>
- **License**: GPL-3.0
- **Used for**: the client itself: module system, Svelte web UI (ClickGUI, HUD, menus),
  REST/WebSocket interop server, configs, commands and most LiquidBounce-engine modules.
  MeteorBounce's source tree is a fork of LiquidBounce `nextgen`.

### Meteor Client
- **Authors**: Meteor Development and contributors
- **Repository**: <https://github.com/MeteorDevelopment/meteor-client>
- **License**: GPL-3.0
- **Used for**: the Meteor modules, settings and utilities, compiled unmodified into
  `libs/meteor-sandbox.jar` and run headless (without Meteor's GUI or mixins); a few
  classes are replaced by patched copies in `src/main/java/meteordevelopment`.

### Wurst Client
- **Authors**: Wurst-Imperium (Alexander01998) and contributors
- **Repository**: <https://github.com/Wurst-Imperium/Wurst7>
- **License**: GPL-3.0
- **Used for**: the Wurst hacks, via Wurst7-CevAPI (below), run headless without
  Wurst's own GUI or mixins.

### Wurst7-CevAPI
- **Authors**: cev and contributors
- **Repository**: <https://github.com/cev-api/Wurst7-CevAPI>
- **License**: GPL-3.0
- **Used for**: the Wurst fork that `libs/wurst-sandbox.jar` is built from, including its
  extra hacks, world map, opponent inspector, UI-Utils and related screens.

### ThunderHack-Recode
- **Authors**: Pan4ur and contributors
- **Repository**: <https://github.com/Pan4ur/ThunderHack-Recode>
- **License**: GPL-3.0
- **Used for**: AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop and
  FastLatency, ported to LiquidBounce's module system together with their explosion,
  hole and prediction utilities.

### Anubis
- **Author**: 4ldenz (`anubisplus 0.9.9+mc1.21.11`)
- **Repository**: <https://github.com/4ldenz/Anubis-client> *(declared upstream, currently
  archived/offline; ported from source archive `Anubis-0.9.9-source.zip`, SHA-256
  `56983048be0437b2b5987f87a950a416d9387cdab9ed4bfa1b477a1792b9516a`)*
- **License**: GPL-3.0-only
- **Used for**: 19 native Kotlin ports under `frankenstein/anubis/` — `TargetEsp`,
  `FloatingRelics`, `RelicParticles`, `WeaponInspect`, `ShieldBreaker`, `CrystalOptimizer`,
  `HoverTotem`, `AutoInvTotem`, `KeyThrow`, `FriendGuard`, `MaceSwap`, `SpearSwap`,
  `AntiVanish`, `PlayerDetection`, `SpawnerNametags`, `NetheriteFinder`,
  `PrimeChunkFinder`, `CoordSnapper`, and `AntiTrap` — together with their procedural
  Egyptian glyph renderer, MC 26.2 chunk-section debris scanner, vanish heuristic
  analyzer, and prime-chunk light tracker.

### Baritone
- **Authors**: leijurv, Brady and contributors; embedding fork by Meteor Development
- **Repository**: <https://github.com/cabaletta/baritone> (fork:
  <https://github.com/MeteorDevelopment/baritone>)
- **License**: LGPL-3.0
- **Used for**: `.b` / `#` commands, task discovery (`mine`, `build`, `farm`, `explore`),
  waypoints, `baritone/settings.txt`, and `IBaritone` API hosting for Meteor/Wurst callers.
  Bundled as its own Fabric mod inside the jar (Baritone's code unmodified). When Tungsten
  pathing is enabled (on by default), `TungstenBaritoneInterceptor` handles movement
  planning and execution; Baritone remains available as a direct fallback.
- **Not shipped**: Baritone's jar normally contains `nether-pathfinder` (the elytra route
  planner), which carries no licence. MeteorBounce removes it and provides its own
  implementation of the interface Baritone's elytra autopilot calls
  (`src/main/java/dev/babbaj/pathfinder`, `native/src/elytra`), written from scratch from
  Baritone's usage of that interface; GPL-3.0 like the rest of MeteorBounce.

### Tungsten
- **Authors**: KaptainWutax (origin), Hackerokuz (1.21 fork), 3ndetz & contributors
- **Repository**: <https://github.com/KaptainWutax/Tungsten> (forks:
  <https://github.com/Hackerokuz/Tungsten>, merged into <https://github.com/3ndetz/unionclef>)
- **License**: CC0-1.0 (upstream Tungsten); GPL-3.0 in UnionClef
- **Used for**: tick-accurate physics simulation and pathfinding foundation powering the
  active Baritone movement layer (`frankenstein/tungsten`, `native/src/tungsten`,
  `native/include/tungsten`). Player movement physics (`Agent.java`), action costs,
  route hazards, block break/place rules, and partial-path heuristics were ported into
  MeteorBounce's native C++20 SIMD + Apple Metal MPPI / macro A* engine.

### UnionClef (Tungsten & AltoClef)
- **Authors**: 3ndetz and contributors (incorporating AltoClef by gaucho-matrero,
  MarvionKirito, MiranCZ & contributors)
- **Repository**: <https://github.com/3ndetz/unionclef> (AltoClef origin:
  <https://github.com/gaucho-matrero/altoclef>)
- **License**: GPL-3.0 (incorporating Tungsten CC0-1.0 and AltoClef MIT)
- **Used for**: source reference for the ported 1.21.11 Tungsten physics, hazard,
  break/place, and fast-planner rules (`PlayerPhysics.cpp`, `PhysicsKernels.hpp`,
  `RouteHazards.hpp`, `MacroPlanner.hpp`/`.cpp`) as well as the adapted MCP interop
  server design (`McpInteropServer.kt`, adapted from `adris.altoclef.mcp.McpServer`).

### GrimAC
- **Authors**: GrimAnticheat and contributors
- **Repository**: <https://github.com/GrimAnticheat/Grim>
- **License**: GPL-3.0
- **Used for**: MC 26.2 movement, collision, boat, elytra, and 65,536-entry
  `ModernVanillaMath` sin/cos LUT parity adapted into `native/src/tungsten/`
  (`PlayerPhysics.cpp`, `BoatPhysics.cpp`, `ElytraPhysics.cpp`, `PhysicsKernels.hpp`,
  and `MetalKernels.metal.inc`).

### oxidized-mc/physics
- **Authors**: Dogukan Metan and contributors
- **Repository**: <https://github.com/oxidized-mc/physics>
- **License**: MIT
- **Used for**: block speed-factor (`slow_blocks.rs`) and movement/collision parity
  reference in `native/src/tungsten/PlayerPhysics.cpp`.

### MCEF (Minecraft Chromium Embedded Framework)
- **Authors**: CinemaMod, CCBlueX and contributors
- **Repository**: <https://github.com/CCBlueX/mcef>
- **License**: LGPL-3.0
- **Used for**: embedded Chromium browser backend powering the Svelte 5 ClickGUI and WebHUD.

### Dear ImGui
- **Author**: Omar Cornut and contributors
- **Repository**: <https://github.com/ocornut/imgui>
- **License**: MIT
- **Used for**: the optional native performance HUD in `native/`.

### Mozilla Rhino
- **Authors**: Mozilla Foundation and Rhino contributors
- **Repository**: <https://github.com/mozilla/rhino>
- **License**: MPL-2.0
- **Used for**: bundled (`include`) sandboxed ES6 JavaScript scripting runtime (`frankenstein/scripts/`) with strict allowlist `ClassShutter`, instruction-budget watchdog, and hot-reloadable user scripts.

---

## Bundled libraries

The jar also bundles libraries that keep their own licenses, among them Fabric API and
Fabric Language Kotlin (Apache-2.0), Mozilla Rhino (MPL-2.0), Meteor's orbit and starscript, and the
MCProtocolLib, Adventure and Netty classes that Wurst7-CevAPI ships (MIT / Apache-2.0).
Their license files are included where the libraries provide them.

---

## MeteorBounce's own code

- The engine bridges that run Meteor and Wurst modules inside LiquidBounce
  (`frankenstein/bridge`, bridge mixins in `injection/mixins/meteor` and `.../wurst`).
- Interconnect families, the smart layer (activity/danger context, conflict detection,
  SmartProfiles), the ClickGUI engine filter, Cosmic Console obsidian-violet theme overhaul,
  and conflict banner.
- The real-time generative dark-cosmic ambient menu synthesizer (`CosmicAmbientSynth`).
- The Ed25519 cryptographically signed release verifier, auto-updater, and CLI signing tool
  (`ReleaseVerifier`, `UpdateInstaller`, `tools/ReleaseSigner.java`).
- The native library in `native/` (Unified Tungsten C++20 SIMD + Apple Metal MPPI
  controller, trajectory/macro planners, zero-copy `TungstenWorldMirror`, target point
  solver, performance HUD, Baritone chunk caching and block scanning, and the elytra
  pathfinder), loaded through Java's FFM API.

These parts are GPL-3.0 as well.

---

## License notice

MeteorBounce is free software: you can redistribute it and/or modify it under the terms
of the GNU General Public License v3.0. Redistributions must stay under the same
license, include the complete corresponding source code and keep these attributions.
