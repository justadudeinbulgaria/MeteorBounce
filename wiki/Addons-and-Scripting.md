# Add-ons & Sandboxed Scripting

MeteorBounce supports add-ons across all three core ecosystems (**LiquidBounce**, **Meteor Client**, and **Wurst**) plus a built-in, hot-reloadable **Sandboxed Rhino 1.8.0 JavaScript Scripting Engine**.

---

## Multi-Ecosystem Add-on Loaders

Drop compatible add-on JARs into their respective folders and inspect status anytime with **`.mb addons`** (or `GET /api/v1/client/addons`):

| Ecosystem | Discovery Locations | Notes |
| :--- | :--- | :--- |
| **LiquidBounce** | `mods/` (`liquidbounce` entrypoint) | Standard LiquidBounce Fabric add-ons |
| **Meteor Client** | `mods/` (`meteor` entrypoint) or `meteor-addons/` | Hardened loader isolates init failures and bridges new Meteor modules into ClickGUI |
| **Wurst** | `mods/` (`wurst` entrypoint) or `wurst-addons/` | Hardened folder loader bridges Wurst extensions cleanly |

If an external add-on fails at discovery, classloading, or initialization, MeteorBounce captures structured failure diagnostics (`ecosystem`, `id`, `source`, `stage`, `error`) without crashing the rest of the client.

---

## Sandboxed JavaScript Scripting (`Rhino 1.8.0`)

Write lightweight client modules and commands in `.js` files with zero Java compilation step:

- **Script Directory:** `<gameDir>/LiquidBounce/scripts/` (hot-reloaded automatically via filesystem watcher or `.mb scripts reload`).
- **7th ClickGUI & Interconnect Engine (`SCRIPT`):** Script-registered modules appear in ClickGUI with the **`" - Script"`** engine label and participate in the **7-Engine Interconnect Hub** (`LIQUIDBOUNCE`, `METEOR`, `WURST`, `CEV`, `THUNDER`, `ANUBIS`, `SCRIPT`).
- **ClickGUI Card:** Manage scripts, toggle them on/off, hot-reload, or generate a starter example script from **ClickGUI → Global Settings → Scripts**.

### Security Sandbox & OpSec Enforcement
- **`ScriptClassShutter` & `SandboxedWrapFactory`:** Blocks direct Java class lookups, reflection, process spawning, and arbitrary filesystem/network access (`ScriptSecurityException`). Scripts interact exclusively through the curated `script` and `client` facades.
- **Execution Watchdog:** Enforces a strict per-invocation execution budget (`ScriptTimeoutException`) so infinite loops cannot freeze the Minecraft game thread.
- **Hardened Anti-Cheat Lock:** Respects `OpSecHardenedLock` automatically — non-passive script modules are blocked on Hardened-AC servers unless the human runs `.mb opsec override on`.

### Script CLI Commands (`.mb scripts`)

- `.mb scripts` — List loaded, disabled, and errored scripts
- `.mb scripts reload` — Hot-reload all scripts from disk
- `.mb scripts example` — Generate a ready-to-edit starter script
- `.mb scripts enable <name>` / `.mb scripts disable <name>` — Enable or disable a script
- `.mb scripts run <command>` — Execute a command registered by a loaded script
