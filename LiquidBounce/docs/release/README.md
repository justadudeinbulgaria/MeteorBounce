# MeteorBounce {{VERSION}} — Installation

MeteorBounce is a merged Minecraft client: **LiquidBounce** as the base, with
**Meteor Client**, **Wurst** (including **Wurst7-CevAPI** features), seven modules
ported from **ThunderHack-Recode**, 19 modules ported from **Anubis 0.9.9**, and
**Baritone** paired with a native **Tungsten** physics pathfinding engine (ported
from **UnionClef / Tungsten**) — all inside one Fabric mod with an obsidian-violet
ClickGUI (press **Right Shift** in-game to open it).

- **GitHub:** <https://github.com/justadudeinbulgaria/MeteorBounce>
- **Wiki:** <https://github.com/justadudeinbulgaria/MeteorBounce/wiki>
- **Releases:** <https://github.com/justadudeinbulgaria/MeteorBounce/releases>

## Requirements

- **Minecraft 26.2.x** (the mod declares `>26.1.2 <26.3`)
- **Fabric Loader 0.18.4 or newer** — <https://fabricmc.net/use/installer/>
- **Java 25**
- Nothing else. Fabric API, Fabric Language Kotlin, and Baritone are bundled inside the jar.

## Install

1. Run the Fabric installer and create a **Minecraft 26.2** Fabric profile.
2. Drop `meteorbounce-{{VERSION}}.jar` into your `mods` folder:
   - **Windows:** `%APPDATA%\.minecraft\mods`
   - **macOS:** `~/Library/Application Support/minecraft/mods`
   - **Linux:** `~/.minecraft/mods`
3. Launch the Fabric profile. The client boots to the custom Cosmic Console title screen
   with real-time generative dark-cosmic ambient music (toggleable on the title screen).

The optional native C++20 acceleration library is bundled for macOS (Apple Silicon and
Intel), Linux (x86_64 and arm64, glibc 2.28+), and Windows (x86_64). On other platforms
the client seamlessly uses its Kotlin equivalents.

## Genuine Release Verification & Auto-Updater (Ed25519)

Official MeteorBounce releases include `release-manifest.json` and `release-manifest.json.sig`
signed with our Ed25519 release key. The built-in updater checks GitHub Releases automatically,
verifies the Ed25519 signature against the pinned public key, verifies Minecraft version
compatibility and JAR SHA-256 integrity, and installs safely into `mods/` (on Windows, if the
active JAR is file-locked, it stages the verified JAR in `mods/meteorbounce-updates/` for a
clean swap after closing Minecraft).

- **Pinned Ed25519 Public Key (SPKI Base64):** `MCowBQYDK2VwAyEAp6nGradZjrwYCryGSCL/l4A9PrtpwcuXaz8bjbhMM9o=`
- **SHA-256 Fingerprint:** `SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`

## Recommended companion mods (optional)

Use the built-in **Companion Mods** downloader (Title Screen, Global Settings, or `.mb mods`) to
browse and install SHA-512-verified Fabric performance & QoL mods from Modrinth, including:

- **ViaFabricPlus 4.6.1+** — connect to servers running other Minecraft versions
- **Sodium / Iris / Lithium / ImmediatelyFast / Mod Menu** — higher FPS, shaders, and mod list UI

## First steps

- **Right Shift** (or **U**) opens the ClickGUI. Use the filter bar under Search to filter
  **All**, **LiquidBounce**, **Meteor**, **Wurst**, **CEV**, **Thunder**, or **Anubis** modules,
  click **Arrange** to tidy panels, or use the **AC** toolbar chip beside **Baritone** to inspect
  passive anti-cheat detection and opt into reversible Active Adaptation & Packet Hygiene.
- Type `.mb` in chat for engine status, `.mb opsec` for ServerContext & account-aware OpSec hardening (or `.mb opsec override on` on hardened anti-cheat servers), `.mb auth` for the encrypted Server Auth Vault, `.mb goal` for hierarchical Survival crafting/resource goals, `.mb ac` for anti-cheat detection/adaptation/hygiene, `.mb mods` for Companion Mods, `.mb mcp` for opt-in AI Agent MCP controls (default-OFF unless launched with `-Dmeteorbounce.mcp=...`), `.b help` for Baritone, and `.help` for commands.
- Press **G** (or click **Guide & Help** on the title screen) for the built-in guide.

## Troubleshooting

- **Crash with `UnsupportedClassVersionError`:** point your launcher to **Java 25**.
- **Local UI server:** binds strictly to `127.0.0.1` with a per-session random auth code
  and blocks sensitive routes (including commands and update installation) from remote themes.

## Source code and license

MeteorBounce is licensed under the **GNU General Public License v3.0**, matching the
projects it is built from. The complete corresponding source code is published alongside
this release as `meteorbounce-{{VERSION}}-sources.zip`.

## Credits

This project is an unofficial merge. All credit for the underlying clients goes to their
authors; please support the original projects:

- **LiquidBounce** by CCBlueX — <https://github.com/CCBlueX/LiquidBounce>
- **Meteor Client** by Meteor Development — <https://github.com/MeteorDevelopment/meteor-client>
- **Wurst** by Wurst-Imperium — <https://github.com/Wurst-Imperium/Wurst7>
- **Wurst7-CevAPI** by cev — <https://github.com/cev-api/Wurst7-CevAPI>
- **ThunderHack-Recode** by Pan4ur — <https://github.com/Pan4ur/ThunderHack-Recode>
- **Anubis 0.9.9** by 4ldenz (GPL-3.0-only) — <https://github.com/4ldenz/Anubis-client> *(archived; `Anubis-0.9.9-source.zip`)*
- **Baritone** by leijurv, Brady, and contributors (LGPL-3.0) — <https://github.com/cabaletta/baritone>
- **Tungsten** by KaptainWutax & Hackerokuz (CC0-1.0) — <https://github.com/KaptainWutax/Tungsten>
- **UnionClef (Tungsten & AltoClef)** by 3ndetz & contributors (GPL-3.0 / MIT) — <https://github.com/3ndetz/unionclef>
- **Dear ImGui** by Omar Cornut (MIT) — <https://github.com/ocornut/imgui>
- **Fabric** by FabricMC — <https://fabricmc.net>

Full details are in `CREDITS.md`, included in the jar.

## Fair warning

This is a utility ("hacked") client. Using it on servers that don't allow cheats can get
you banned; no module is undetectable. Singleplayer, anarchy servers, and your own servers
are the safe places to use it.
