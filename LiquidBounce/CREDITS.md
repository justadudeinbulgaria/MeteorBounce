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

### Baritone
- **Authors**: leijurv, Brady and contributors; embedding fork by Meteor Development
- **Repository**: <https://github.com/cabaletta/baritone> (fork:
  <https://github.com/MeteorDevelopment/baritone>)
- **License**: LGPL-3.0
- **Used for**: pathfinding, mining, following, exploring, farming, building and elytra
  flight. Bundled as its own Fabric mod inside the jar (Baritone's code unmodified);
  MeteorBounce drives it through its public API and shows its status in the HUD and the
  Baritone screen.
- **Not shipped**: Baritone's jar normally contains `nether-pathfinder` (the elytra route
  planner), which carries no licence. MeteorBounce removes it and provides its own
  implementation of the interface Baritone's elytra autopilot calls
  (`src/main/java/dev/babbaj/pathfinder`, `native/src/elytra`), written from scratch from
  Baritone's usage of that interface; GPL-3.0 like the rest of MeteorBounce.

### Dear ImGui
- **Author**: Omar Cornut and contributors
- **Repository**: <https://github.com/ocornut/imgui>
- **License**: MIT
- **Used for**: the optional native performance HUD in `native/`.

---

## Bundled libraries

The jar also bundles libraries that keep their own licenses, among them Fabric API and
Fabric Language Kotlin (Apache-2.0), Meteor's orbit and starscript, and the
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
- The native library in `native/` (target point solver, performance HUD, Baritone chunk
  caching and block scanning, and the elytra pathfinder), loaded through Java's FFM API.

These parts are GPL-3.0 as well.

---

## License notice

MeteorBounce is free software: you can redistribute it and/or modify it under the terms
of the GNU General Public License v3.0. Redistributions must stay under the same
license, include the complete corresponding source code and keep these attributions.
