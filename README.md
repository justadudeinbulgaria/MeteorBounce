# MeteorBounce

MeteorBounce is a Fabric client for **Minecraft 26.2** that merges
[LiquidBounce](https://github.com/CCBlueX/LiquidBounce),
[Meteor Client](https://github.com/MeteorDevelopment/meteor-client),
[Wurst](https://github.com/Wurst-Imperium/Wurst7) (via
[Wurst7-CevAPI](https://github.com/cev-api/Wurst7-CevAPI)), and modules from
[ThunderHack-Recode](https://github.com/Pan4ur/ThunderHack-Recode) into one mod with a
unified obsidian-violet ClickGUI, native C++20 acceleration, real-time generative dark-cosmic
menu music, cryptographically signed updates, and [Baritone](https://github.com/cabaletta/baritone)
built in.

- **Releases:** <https://github.com/justadudeinbulgaria/MeteorBounce/releases>
- **Documentation & Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>
- **Issue Tracker:** <https://github.com/justadudeinbulgaria/MeteorBounce/issues>

It is an unofficial community merge, not affiliated with or endorsed by any upstream project.
All credit for upstream features goes to their authors; see [Acknowledgements](#acknowledgements).

## Highlights

- **Multi-engine architecture:** LiquidBounce base + headless sandboxed Meteor Client and Wurst7-CevAPI
  + 7 ported ThunderHack-Recode combat modules + bundled Baritone — 713 modules in 22 categories inside
  one ClickGUI.
- **Cosmic Console Glass UI:** Redesigned obsidian-violet translucent HUD cards, title screen,
  42 crisp geometric cosmic icons, full bundled Inter typography (`300–800`), live OpenGL HUD blur,
  and non-overlapping default HUD anchors.
- **Generative Dark-Cosmic Menu Soundtrack:** Synthesized natively in real time (`CosmicAmbientSynth`)
  with consonant open voicings, harmony-synchronized voice leading, and automatic low-pass ducking
  when entering submenus — zero external audio copyright dependencies.
- **Ed25519-Signed Auto-Updater:** Pulls official releases from `justadudeinbulgaria/MeteorBounce`,
  verifies `release-manifest.json` against `release-manifest.json.sig` using the pinned Ed25519
  public key, enforces Minecraft version compatibility & JAR SHA-256 integrity, and installs safely
  into `mods/`.
- **Interconnect & Smart Layer:** 97 module families (exclusive or multi-deploy with safe option sync),
  SmartUtility, SmartVisuals, SmartProfiles, and cross-engine conflict detection.
- **Baritone, Autopilot & Native C++20 SIMD:** Built-in `.b` commands, Rules & Safe mode, area danger
  evaluation, custom Nether Elytra Pilot, Boat Pilot, Cruise Mode, and cross-compiled native libraries
  (macOS universal, Linux x86_64/arm64, Windows x86_64) via Java 25 FFM.

## Release Authenticity (Ed25519)

Every official MeteorBounce release attaches `release-manifest.json` and `release-manifest.json.sig`
signed with the official Ed25519 release key pinned inside the client:

- **Public Key (X.509 SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **SHA-256 Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`

Verify any downloaded release manually with Java 25:

```sh
java tools/ReleaseSigner.java verify \
  --pubkey "MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=" \
  --manifest release-manifest.json \
  --sig release-manifest.json.sig \
  --jar meteorbounce-0.40.1.jar
```

## Requirements

- **Minecraft 26.2.x** with **Fabric Loader 0.18.4+**
- **Java 25** (Fabric API and Fabric Language Kotlin are bundled inside the JAR)
- **To build from source:** JDK 25, Node.js 22+ (for the Svelte theme), and optionally Make + a
  C++20 compiler (and `zig` for cross-compiling natives)

## Building

```sh
cd LiquidBounce
./gradlew build          # jar in LiquidBounce/build/libs/
```

Or run the full release pipeline, which builds and tests the native library, runs theme tests and
type-checks, executes Gradle unit tests + `detekt` + ABI checks, and outputs the JAR, docs,
checksums, and GPL corresponding source archive to `release/`:

```sh
./build_release.sh --online --unsigned   # community source build (no private signing key required)
```

Maintainers with a local Ed25519 signing key (`$HOME/.config/meteorbounce/release-signing.key` or
`METEORBOUNCE_SIGNING_KEY=/path/to/key`) omit `--unsigned` to sign and self-verify
`release-manifest.json` + `release-manifest.json.sig` automatically.

- Baritone guide: [`LiquidBounce/docs/BARITONE.md`](LiquidBounce/docs/BARITONE.md)
- Add-on guide: [`LiquidBounce/docs/ADDONS.md`](LiquidBounce/docs/ADDONS.md)
- Build guide: [`LiquidBounce/docs/BUILDING.md`](LiquidBounce/docs/BUILDING.md)

## Repository layout

| Path | Contents |
|---|---|
| `LiquidBounce/` | The client (a fork of LiquidBounce `nextgen`) |
| `LiquidBounce/src/main/kotlin/.../frankenstein/` | MeteorBounce's own code: engine bridges, interconnect, smart layer, autopilot, ported modules |
| `LiquidBounce/libs/` | Meteor and Wurst sandbox jars and the bundled Baritone (see `UPSTREAM.md`) |
| `native/` | Optional native library (C++20, loaded through Java 25 FFM API) |
| `tools/` | `ReleaseSigner.java` (Ed25519 signing/verification CLI) and `build_sandboxes.sh` |
| `scripts/` | Test and benchmark scripts for a running client |
| `examples/liquidbounce-addon/` | Example add-on (see `LiquidBounce/docs/ADDONS.md`) |
| `UPSTREAM.md` | Exact upstream commits and what was changed |

## Acknowledgements

MeteorBounce exists because of these projects and their contributors:

- **LiquidBounce** by CCBlueX: the base client, UI, module system, and core systems
- **Meteor Client** by Meteor Development: the Meteor modules and utilities
- **Wurst** by Wurst-Imperium: the Wurst hacks
- **Wurst7-CevAPI** by cev: the Wurst fork used here, with its extra hacks and screens
- **ThunderHack-Recode** by Pan4ur: AutoAnchor, ThunderCrystal, PistonAura, Blocker,
  HoleSnap, BowPop, and FastLatency
- **Baritone** by leijurv, Brady, and contributors (LGPL-3.0), in Meteor Development's
  embedding fork: pathfinding, mining, following, and building. Its elytra route planner
  (`nether-pathfinder`) has no licence and is replaced by MeteorBounce's own implementation
- **Dear ImGui** by Omar Cornut (MIT): the native performance HUD
- **Fabric** by FabricMC

Full attribution details are in [`LiquidBounce/CREDITS.md`](LiquidBounce/CREDITS.md); exact
upstream commits are in [`UPSTREAM.md`](UPSTREAM.md).

## License

GNU General Public License v3.0, matching the projects it is built from. See
[`LiquidBounce/LICENSE`](LiquidBounce/LICENSE). Bundled Baritone is LGPL-3.0 and Dear ImGui is
MIT-licensed.

## Fair warning

This is a utility ("hacked") client. Using it on servers that do not allow it can get you banned,
and no module is undetectable. Use it in singleplayer, on anarchy servers, or on your own servers.
