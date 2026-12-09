# Upstream sources

MeteorBounce is built from these upstream projects, all for **Minecraft 26.2**. When
updating, change the commits here, in `tools/build_sandboxes.sh` and in `CREDITS.md`
together.

| Project | Commit | Date | How it is used |
|---|---|---|---|
| [LiquidBounce](https://github.com/CCBlueX/LiquidBounce) `nextgen` | [`77a5adf`](https://github.com/CCBlueX/LiquidBounce/commit/77a5adf52d6b16421dff9d1b2b00252bfa5ae436) | 2026-09-26 | Source tree, merged into `LiquidBounce/` (last 26.2 commit; the next one moves to 26.3) |
| [Meteor Client](https://github.com/MeteorDevelopment/meteor-client) `master` | [`2385f7b`](https://github.com/MeteorDevelopment/meteor-client/commit/2385f7b4bb9de1a698b4503254bd32f30fd7a87d) | 2026-10-09 | Compiled into `LiquidBounce/libs/meteor-sandbox.jar` |
| [Wurst7-CevAPI](https://github.com/cev-api/Wurst7-CevAPI) | [`668f86f`](https://github.com/cev-api/Wurst7-CevAPI/commit/668f86f97a693e65c9eb8d49ae42f43a6757c8be) | 2026-09-20 | Built into `LiquidBounce/libs/wurst-sandbox.jar`; assets copied to `LiquidBounce/src/main/resources/assets/wurst` |
| [ThunderHack-Recode](https://github.com/Pan4ur/ThunderHack-Recode) | [`49c76bc`](https://github.com/Pan4ur/ThunderHack-Recode/commit/49c76bcc5a5e4fbd12b06305c09f0c8fb76c510b) | 2024-11-06 | Seven modules ported by hand into `frankenstein/modules` and `frankenstein/thunder` |
| [Anubis](https://github.com/4ldenz/Anubis-client) `0.9.9` (`anubisplus 0.9.9+mc1.21.11`, archived/offline) | `Anubis-0.9.9-source.zip` (SHA-256 `56983048be0437b2b5987f87a950a416d9387cdab9ed4bfa1b477a1792b9516a`) | | Nineteen modules and procedural Egyptian 3D visuals ported by hand (`GPL-3.0-only`, author `4ldenz`) into `LiquidBounce/src/main/kotlin/.../frankenstein/anubis/` |
| [Baritone](https://github.com/MeteorDevelopment/baritone) (Meteor's fork) `26.2` | [`a63a7ae`](https://github.com/MeteorDevelopment/baritone/commit/a63a7aeaf29780ca9e98c5a4b4a8453e4b7c0a6c) | 2026-08-11 | Built into `LiquidBounce/libs/baritone-fabric.jar` and nested in the client jar as its own Fabric mod (`baritone-meteor`). Hosts `.b`/`#` commands, task discovery, waypoints, and `IBaritone` API while Tungsten owns active movement execution by default |
| [Tungsten](https://github.com/KaptainWutax/Tungsten) / [UnionClef](https://github.com/3ndetz/unionclef) | [`3ece419`](https://github.com/3ndetz/unionclef/commit/3ece419b2468f4b44aa960fabade7620884c3267) | 2026-10-31 | Tick-accurate player physics (`Agent.java`), action costs, route hazards, break/place rules, and partial-path heuristics ported from `unionclef/tungsten` (origin: [KaptainWutax/Tungsten](https://github.com/KaptainWutax/Tungsten) → [Hackerokuz/Tungsten](https://github.com/Hackerokuz/Tungsten), CC0-1.0; merged in UnionClef, GPL-3.0) into `native/src/tungsten`, `native/include/tungsten`, and `frankenstein/tungsten`; MCP server adapted from `unionclef`'s AltoClef `McpServer` (MIT) into `McpInteropServer.kt` |
| [GrimAC](https://github.com/GrimAnticheat/Grim) | [`8f94804`](https://github.com/GrimAnticheat/Grim/commit/8f948046a7870f9ea3ced38392ba743a82e1604e) | 2026-12-07 | MC 26.2 movement, collision, boat, elytra, and `ModernVanillaMath` physics parity adapted (GPL-3.0) into `native/src/tungsten/` and `MetalKernels.metal.inc` |
| [oxidized-mc/physics](https://github.com/oxidized-mc/physics) | [`26fd814`](https://github.com/oxidized-mc/physics/commit/26fd8149031e2f9879ac95e7ebe8a2fa922c1239) | 2026-04-10 | Block speed-factor (`slow_blocks.rs`) and movement/collision parity reference (MIT) in `native/src/tungsten/PlayerPhysics.cpp` |
| [Mozilla Rhino](https://github.com/mozilla/rhino) `1.8.0` | Maven Central (`org.mozilla:rhino:1.8.0`) | 2025-01-13 | Bundled (MPL-2.0) sandboxed ES6 JavaScript scripting engine (`frankenstein/scripts/`) with strict allowlist `ClassShutter` & instruction watchdog |
| [Dear ImGui](https://github.com/ocornut/imgui) | vendored | | `native/src/imgui` |

## Rebuilding the sandbox jars

The three jars in `LiquidBounce/libs/` are compiled from the unmodified upstream commits
above. `tools/build_sandboxes.sh` rebuilds them (it clones the repositories into
`upstream/` if they are not already checked out next to `LiquidBounce/`):

```sh
tools/build_sandboxes.sh                  # writes LiquidBounce/libs/*-sandbox.jar
OUT_DIR=/tmp/sandboxes tools/build_sandboxes.sh   # build elsewhere to compare
```

- `meteor-sandbox.jar` is exactly Meteor's compiled classes and reproduces
  byte-for-byte.
- `wurst-sandbox.jar` is the Wurst7-CevAPI build jar without `assets/` (shipped in the
  client's resources) and without `fabric.mod.json`, `wurst.mixins.json`,
  `wurst.accesswidener` and the manifest, so Wurst's entrypoints and mixins stay inert.
  A rebuild differs from the committed jar in `BuildConfig` (it embeds the build date)
  and in the Cloudburst NBT classes, which come from MCProtocolLib's
  `26.2-SNAPSHOT` dependency and change as that snapshot is republished.
- `baritone-fabric.jar` is the unoptimized Fabric jar that commit builds
  (`dist/baritone-unoptimized-fabric-26.2-SNAPSHOT.jar`). Unlike the jar Meteor publishes,
  it skips ProGuard, so Baritone's internal classes keep their names for MeteorBounce's
  optional mixins. The script removes the nested `nether-pathfinder` jar (no licence) and
  its entry in the jar's `fabric.mod.json`; Baritone's classes are untouched. `SANDBOX=baritone tools/build_sandboxes.sh`
  rebuilds only this one.

## Local changes to upstream code

- **LiquidBounce**: everything outside upstream is listed by `git diff` against the
  commit above. Notably: rebranding, all startup calls to CCBlueX services removed
  (update check, cosmetics, marketplace refresh, IP lookup, account renewal), the
  LiquidChat client removed, the Proxy Manager restored and privacy-hardened (Remote DNS,
  authenticated OkHttp bridge, zero CCBlueX/unproxied IP lookups, fail-closed Bedrock/Auto-Detect
  guards), deep ViaFabricPlus integration, and remote-theme auth fixes.
- **Meteor**: none in the jar. Seven classes are replaced at build time by patched
  copies in `LiquidBounce/src/main/java/meteordevelopment` (headless start-up, no GUI,
  fonts or shaders) and `build.gradle.kts` excludes the originals.
- **Baritone**: none to its classes; the jar is repacked without `nether-pathfinder`.
  Baritone's elytra autopilot links against `dev.babbaj.pathfinder.*`, which MeteorBounce
  implements itself (`LiquidBounce/src/main/java/dev/babbaj/pathfinder`, `native/src/elytra`).
  That implementation was written without consulting nether-pathfinder's code: only
  Baritone's own source, nether-pathfinder's README (general approach) and the method
  signatures Baritone calls. MeteorBounce hooks two Baritone classes
  (`baritone.cache.ChunkPacker`, `baritone.cache.FasterWorldScanner`) with optional mixins in
  `LiquidBounce/src/main/java/net/ccbluex/liquidbounce/injection/mixins/baritone` to run them
  natively; without the native library they run unchanged.
- **Wurst7-CevAPI**: none in the jar. `WurstClient`, `WurstTranslator`, and `addons.AddonManager`
  are replaced by patched copies in `LiquidBounce/src/main/java/net/wurstclient` (per-addon
  crash isolation & folder addon loading).
- **Anubis 0.9.9**: 19 curated modules and procedural Egyptian visuals ported from
  `Anubis-0.9.9-source.zip` (`anubisplus 0.9.9+mc1.21.11`, author `4ldenz`, `GPL-3.0-only`;
  declared repository `https://github.com/4ldenz/Anubis-client` archived/offline) to Minecraft
  26.2 Mojmap and LiquidBounce's native event/rendering APIs (`PlayerDetection` omits outbound
  Discord webhooks and `/pay`; `WeaponInspect` animates vanilla held items without skin PNG swaps).
