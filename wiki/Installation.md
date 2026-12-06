# Installation

## Requirements

- **Minecraft:** `26.2` (the mod declares `>26.1.2 <26.3`)
- **Mod Loader:** **Fabric Loader 0.18.4 or newer** ([fabricmc.net/use/installer](https://fabricmc.net/use/installer/))
- **Java Runtime:** **Java 25** (Adoptium Temurin, Azul Zulu, or Oracle OpenJDK)
- **Bundled Dependencies:** Fabric API, Fabric Language Kotlin, Baritone (`baritone-meteor`), and multi-platform C++20 native libraries are **already bundled** inside `meteorbounce-<version>.jar` — you do not need to install them separately.

## Step-by-Step Setup

1. Install **Fabric Loader 0.18.4+** for **Minecraft 26.2** in your launcher (Official Minecraft Launcher, Prism Launcher, MultiMC, ATLauncher, etc.).
2. Confirm the instance is configured to launch with **Java 25**.
3. Download the latest `meteorbounce-<version>.jar` from the [GitHub Releases](https://github.com/justadudeinbulgaria/MeteorBounce/releases) page.
4. *(Recommended)* Verify authenticity via the attached `release-manifest.json`, `release-manifest.json.sig`, or `SHA256SUMS.txt` (see [Signed Auto-Updater & Verification](Signed-Auto-Updater-and-Verification)).
5. Copy `meteorbounce-<version>.jar` into your `mods` directory:
   - **Windows:** `%APPDATA%\.minecraft\mods`
   - **macOS:** `~/Library/Application Support/minecraft/mods`
   - **Linux:** `~/.minecraft/mods`
   - **Prism / MultiMC:** `<instance>/minecraft/mods`
6. Launch the Minecraft 26.2 Fabric profile. MeteorBounce boots to the obsidian-violet Cosmic Console title screen with live cosmic shader and generative menu music.

## Bundled Native Acceleration Libraries

The release JAR includes cross-compiled C++20 SIMD libraries loaded automatically via Java 25's Foreign Function & Memory (FFM) API:

| Platform | Architecture | Library |
| :--- | :--- | :--- |
| **macOS** | Universal (`arm64` + `x86_64`) | `libfrankenstein_native.dylib` |
| **Linux** | `x86_64` & `arm64` (glibc 2.28+) | `libfrankenstein_native.so` |
| **Windows** | `x86_64` | `frankenstein_native.dll` |

On unsupported architectures or if the native library cannot load, MeteorBounce automatically falls back to equivalent pure Kotlin implementations with zero crashes.

## Optional Companion Mods

MeteorBounce includes an **Ed25519-verified Companion Mod Downloader** (accessible from the Title Screen, Global Settings, first-run prompt, or `.mb mods`) with 23 curated Fabric performance/QoL mods plus live Modrinth search, SHA-512 verification, and local JAR collision guards:

- **ViaFabricPlus 4.6.1+**: Connect to servers running other Minecraft versions (older ViaFabricPlus versions are blocked by `fabric.mod.json` `breaks` to prevent crashes).
- **Sodium / Iris / Lithium / ImmediatelyFast / Mod Menu**: Fully compatible with MeteorBounce's HUD and render hooks for higher FPS, shader packs, and mod management.
