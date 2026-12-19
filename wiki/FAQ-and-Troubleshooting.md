# FAQ & Troubleshooting

## Startup & Compatibility

### Crash with `UnsupportedClassVersionError`
Your Minecraft launcher is running an older Java version (Java 17 or Java 21). MeteorBounce targets **Minecraft 26.2**, which requires **Java 25**. Point your launcher's Java executable setting to a Java 25 installation.

### Do I need Fabric API or Fabric Language Kotlin separately?
No. Fabric API, Fabric Language Kotlin, Baritone, and the native C++20 libraries are bundled inside `meteorbounce-<version>.jar`. Just install **Fabric Loader 0.18.4+** for Minecraft 26.2 and drop the JAR into `mods/`.

### Can I launch completely offline?
Yes. MeteorBounce strips upstream startup telemetry and handles offline update checks silently without delaying launch. To disable update checks entirely, add `-Dmeteorbounce.disableUpdater=true` to your JVM arguments.

### Blank or buttonless Title Screen on Windows 11 / Fabulously Optimized / Prism Launcher
This was fixed in **v0.43.4+** with automatic multi-layer recovery:
- **RRLS / Modpack Overlay Support:** MeteorBounce waits cleanly for non-pausing `LoadingOverlay` animations (such as Remove Reloading Screen / Fabulously Optimized) instead of freezing the custom title screen.
- **Automatic Windows GPU Software Fallback:** If CEF GPU `AcceleratedPaint` produces blank frames on a Windows GPU driver, `ScreenRecoveryWatchdog` detects the blank render within ~4 seconds and automatically restarts the embedded browser in software-paint mode — no manual config edit needed.
- **Un-Stuckable Native Escape Hatch:** If the web UI ever stalls or renders blank for any reason, MeteorBounce displays a native **Switch to Vanilla Menus / Retry** recovery overlay directly over the screen, and you can also press **`Ctrl + 2× Shift`** at any time to fall back to vanilla Minecraft menus immediately.

### ViaFabricPlus compatibility error
Make sure you use **ViaFabricPlus 4.6.1 or newer** — older versions are incompatible with 26.2 hooks and are rejected cleanly by Fabric Loader. See **[ViaFabricPlus & Proxy Manager](ViaFabricPlus-and-Proxies)** for protocol pinning and `ProtocolAutoAdapter` details.

---

## Updates & Security

### On Windows, the updater says "Staged in `mods/meteorbounce-updates/`"
Windows prevents overwriting or deleting a `.jar` file while the JVM holds it open. To prevent Fabric Loader from crashing with a duplicate `liquidbounce` mod ID, MeteorBounce stages the Ed25519-verified new JAR into `mods/meteorbounce-updates/`. Simply close Minecraft, delete the old `meteorbounce-*.jar` in `mods/`, and move the new JAR from `mods/meteorbounce-updates/` into `mods/`.

### How do I verify a release JAR wasn't tampered with?
See **[Signed Auto-Updater & Verification](Signed-Auto-Updater-and-Verification)** — run `java tools/ReleaseSigner.java verify` against the pinned Ed25519 public key (`SHA256:3b3e98d900cf134eabc258512d2d8e08ca206c5dda7cee4884dbe8b3887d1dd2`).

---

## Visuals, Audio & Baritone

### How do I mute the menu music or turn off the cosmic shader?
Use the **Music** and **Toggle Shader** icon buttons on the bottom toolbar of the Title Screen.

### Baritone's goal beam overlaps its built-in path rendering
Open ClickGUI → **Baritone** and toggle **RenderGoal** off if you prefer only one visual indicator.

### My HUD cards overlapped after upgrading from an older config
Open ClickGUI → **HUD Editor** and click **Reset Layout**. MeteorBounce also auto-migrates untouched legacy default positions for `KeyBinds`, `Effects`, `Notifications`, and `Scoreboard` without altering custom layouts.

---

## Reporting a Bug

Open an issue at <https://github.com/justadudeinbulgaria/MeteorBounce/issues> and attach:
1. Your OS, GPU, Java version, and MeteorBounce version
2. Steps to reproduce the issue
3. Your `.minecraft/logs/latest.log` (and crash report if applicable)
