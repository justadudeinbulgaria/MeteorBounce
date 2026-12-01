# Interconnect & Smart Layer

## Interconnect Families (97 Families)

Because MeteorBounce runs LiquidBounce, Meteor Client, Wurst/CevAPI, and ThunderHack modules side by side, equivalent modules (such as three KillAuras or three NoFalls) are organized into **97 Interconnect families** accessible in the **Interconnect Hub** tab of the ClickGUI:

- **Exclusive Mode:** Enabling one module in a family cleanly disables its counterparts from other engines so they never fight each other.
- **Multi-Deploy Mode:** Run compatible modules across engines simultaneously when desired (for example, combining ESP/utility features).
- **Safe Option Sync:** Synchronizes shared numeric/boolean settings (e.g., range, FOV with proper unit conversion between engines) only between explicitly matched options — never clobbering unrelated settings that happen to share a name.
- **Persistent State:** Meteor and Wurst module toggles and settings persist cleanly across Minecraft restarts and stay live-synced with the ClickGUI.

## Cross-Engine Conflict Detection

MeteorBounce monitors active modules across all engines for resource contention:

- Aim / rotation conflicts
- Movement & Baritone pathing conflicts
- Hotbar slot contention
- Game timer conflicts
- Duplicate keybinds (including cross-engine binds like the same key bound in both LiquidBounce and Meteor)

Conflicts appear immediately in the ClickGUI **Conflict Banner**, along with any sandboxed module that was automatically disabled after throwing repeated runtime exceptions.

## Smart Layer (`SmartVisuals`, `SmartUtility`, `SmartProfiles`)

All smart modules share a single real-time context engine that tracks your current activity (**Combat**, **Flight**, **Mining**, **Building**, **Pathing**, **Idle**) and threat/danger level:

- **SmartProfiles:** Automatically transitions module sets as your activity changes and supports opt-in danger responses.
- **SmartUtility:** Dynamically enables safe utility helpers (AutoEat, AutoTool, AntiVoid, etc.) when environmental conditions call for them.
- **SmartVisuals:** Adapts HUD card visibility and opacity smoothly based on activity and frame/combat focus.

Run `.mb smart` in chat to inspect the live Smart Layer state, or `.mb perf` to see per-module bridge timings.
