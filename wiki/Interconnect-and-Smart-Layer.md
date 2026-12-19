# Interconnect, Quick Setup & Smart Layer

## 7-Engine Interconnect Hub

Because MeteorBounce runs seven module ecosystems side by side (**LiquidBounce**, **Meteor Client**, **Wurst**, **Wurst7-CevAPI**, **ThunderHack-Recode**, **Anubis 0.9.9**, and **Rhino JS Scripts**), equivalent modules (such as KillAuras, CrystalAuras, ShieldBreakers, AutoTotems, HoleSnaps, DebrisFinders, SpawnerESPs, and ESP overlays) are organized into cross-engine families inside the **Module Interconnect Hub** tab of the ClickGUI:

- **One At a Time (Exclusive Mode):** Enabling one module in a family cleanly disables its counterparts from other engines so they never fight over rotations, movement, or hotbar slots.
- **Run Together (Stack Engines / Multi-Deploy):** Explicitly allow compatible modules across engines to run simultaneously when desired (for example, combining complementary ESP or finder overlays).
- **Sync Shared Settings:** Safely synchronizes matched numeric/boolean settings (e.g., range or FOV with proper unit conversion between engines) without clobbering unrelated options.
- **7-Engine Attribution:** Every family member displays its exact engine badge (`LB`, `METEOR`, `WURST`, `CEV`, `THUNDER`, `ANUBIS`, `SCRIPT`), and custom `" - Script"` modules automatically participate in family discovery.

---

## Quick Setup (Automatic Configurator) & Simple View

New or everyday users no longer need to manually sift through 730+ modules:

- **Quick Setup Modal (`Setup` chip in ClickGUI toolbar or `.mb autoconfig`):**
  - Analyzes your live **ServerContext** (singleplayer vs. multiplayer, detected anti-cheat, Hardened-AC posture), official vs. offline account status, and active cross-engine conflicts to recommend one of **5 plain-English setups**:
    1. **Vanilla+ & Safety** (`vanilla_plus`) — clean visual QoL, passive protection, and stealth defaults (recommended on official accounts / Hardened-AC servers).
    2. **Survival Helper** (`survival_helper`) — everyday quality-of-life and non-intrusive survival aids.
    3. **Strict Anti-Cheat PvP** (`strict_pvp`) — conservative rotations and movement hygiene tuned for stricter multiplayer servers.
    4. **Light Anti-Cheat PvP** (`light_pvp`) — balanced combat & utility setup for permissive PvP servers.
    5. **Anarchy Full** (`anarchy_full`) — full multi-engine combat, movement, and utility preset for no-rules anarchy servers.
  - **1-Click Reversible Undo:** Every applied preset snapshots your exact prior module states, Interconnect flags, Smart Automation toggles, and rotation smoothing so clicking **Undo** (or running `.mb autoconfig undo`) restores everything cleanly.
  - **Honest Disclaimers:** Presets explain their exact risk posture and never claim guaranteed anti-cheat bypass.
- **Simple View (`Simple` toggle in ClickGUI toolbar):** Filters the ClickGUI down to everyday essentials and currently enabled modules while keeping search and full 730+ module access one click away.

### Quick Setup CLI Commands
- `.mb autoconfig` / `.mb autoconfig recommend` — Show live context recommendation & active conflict count
- `.mb autoconfig apply [profile]` — Apply recommended (or named) setup with reversible snapshot
- `.mb autoconfig undo` — Revert the most recently applied Quick Setup
- `.mb autoconfig fix-conflicts` — Resolve active resource and duplicate keybind conflicts in one step

---

## Cross-Engine Conflict Detection & 1-Click Fix

MeteorBounce continuously monitors active modules across all 7 engines for resource contention:

- Aim / rotation conflicts
- Movement & Baritone/Tungsten pathing conflicts
- Hotbar slot contention
- Game timer conflicts
- Duplicate keybinds (including cross-engine binds like the same key bound in both LiquidBounce and Meteor)

Conflicts appear immediately in the ClickGUI **Conflict Banner** and inside **Quick Setup**, complete with a **1-click `Fix All` button** (`POST /api/v1/client/autoconfig/resolve-conflict`) that keeps your preferred module, disables overlapping rivals, or clears duplicate cross-engine keybinds automatically.

---

## Smart Layer (`SmartVisuals`, `SmartUtility`, `SmartProfiles`)

All smart modules share a single real-time context engine that tracks your current activity (**Combat**, **Flight**, **Mining**, **Building**, **Pathing**, **Idle**) and threat/danger level:

- **SmartProfiles:** Automatically transitions module sets as your activity changes and supports opt-in danger responses.
- **SmartUtility:** Dynamically enables safe utility helpers (AutoEat, AutoTool, AntiVoid, etc.) when environmental conditions call for them.
- **SmartVisuals:** Adapts HUD card visibility and opacity smoothly based on activity and frame/combat focus.

Run `.mb smart` in chat to inspect the live Smart Layer state, or `.mb perf` to see per-module bridge timings.
