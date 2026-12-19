# Baritone, Tungsten & Autopilot

MeteorBounce bundles Meteor Development's 26.2 Baritone embedding fork (`baritone-meteor`) directly inside the mod JAR for `.b` / `#` commands, task discovery (`mine`, `build`, `farm`, `explore`), waypoints, and `IBaritone` API hosting, while powering active movement planning and execution by default with its **Unified Tungsten Physics Engine** (ported from [UnionClef / Tungsten](Credits-and-Licenses) into native C++20 SIMD + Apple Metal).

## Unified Tungsten Physics Engine (Default Pathfinder)

When `Baritone → Tungsten → Enabled` is on (default), `TungstenBaritoneInterceptor` intercepts Baritone movement and runs tick-accurate physics simulation across Player, Boat, Elytra, and block-movement navigation:

- **`.b tungsten [status|on|off|boost [on|off]]`** — inspect or toggle Tungsten MPPI / Metal compute mode and Compute Boost render throttling.
- **Native Hybrid C++20 SIMD + Apple Metal (`TungstenEngine`):** Combines a zero-copy off-heap `TungstenWorldMirror` + native macro A* planner (with Baritone-cited break/place/hazard rules ported from UnionClef's Tungsten) and a `20 Hz` MPPI continuous execution controller to eliminate open-loop drift, knockback stalls, and parkour edge cases.
- **3D Rollout Visualization & Automation HUD:** `TungstenWorldRenderer` renders planned routes, live MPPI trajectory fans, and queued block actions; `TungstenAutomationHudComponent` shows active mode (`PLAYER_MPPI`, `BOAT_MPPI`, `ELYTRA_MPPI`, `BLOCK_MOVEMENT`), compute split, drift, and render-throttle state.
- **Reliability & Handoff Guards:**
  - **Oscillation & Pause-Safe Stall Tracking:** `PlanProgress` tracks both waypoint advancement and spatial displacement (`1.25m` anchor) so repeated replan ping-pong loops expire/recover cleanly, while paused ticks (eating, combat pause, `BaritonePauseArbiter`) never trigger premature goal expiration.
  - **Clean Pause Input Release:** Opening the singleplayer pause menu immediately releases synthetic movement/aim inputs, stops active block breaking, and releases resource leases while preserving your active route for seamless resume on unpause.
  - **Step & Door Guards:** Horizontal break/place steps enforce a vertical envelope (`|dy| <= 1.6`) to avoid premature activation from different ledges, two-block doors match raycasts on either half (upper or lower) of the same door, and Split Client companions share exact `GoalNear` arrival radii across Baritone and Tungsten.
  - **Protocol Yield:** Automatically yields ground movement to Baritone when `ProtocolAutoAdapter` detects legacy pre-1.13 or Bedrock ViaFabricPlus physics mismatches.
- **Fallback:** Turning Tungsten off seamlessly hands movement execution back to bundled Baritone.

## Driving Baritone

Use `.b` (or `.baritone`), Baritone's `#` prefix, or the dedicated **Baritone Screen** (`.b gui` or click the **Baritone Chip** in the ClickGUI):

- `.b goto <x> <y> <z>` / `.b goto <x> <z>` / `.b goto <waypoint>`
- `.b mine <block> [count]` — fixed for MC 26.2 drop registries so counted mining stops accurately
- `.b follow <entity/player>`
- `.b explore`, `.b farm`, `.b build <schematic>`
- `.b pause`, `.b resume`, `.b stop`
- `.b queue ...` — queue sequential tasks

## Rules, Hazard Evaluation & Safe Mode

- **Per-Dimension Rule Profiles:** Built-in *Anarchy travel*, *Mining*, *Safe*, *Off*, or custom profiles with avoid/no-go zones, block rules, player/mob avoidance, and nested condition → action triggers.
- **Safe Mode (On by Default):** Disconnects safely on predicted fatal damage or lethal hazard and explains exactly why on the disconnect reason screen.
- **Area Evaluation:** Scans surrounding chunks for lava, fatal drops, hazard blocks, spawners, and traps, outlines zones in-world, and displays profile + safety rating on the Baritone HUD card.
- **Load Profiles:** *High load* reduces path rescans on busy servers and restores your settings on disable; *Auto* adapts dynamically to server TPS.

## Custom Autopilot Subsystems

- **Nether Elytra Pilot (`.b elytra <x> <z>`):** Replaces Baritone's unlicensed `nether-pathfinder` with MeteorBounce's own GPL-3.0 route planner and glide physics simulator (`dev.babbaj.pathfinder` + `native/src/elytra`). Maintains 2-block terrain clearance where possible, respects no-go zones, avoids firing rockets into walls, reserves emergency fireworks, swaps worn elytras, and lands smoothly on safe ground near the goal.
- **Boat Pilot:** Water-aware navigation & detour routing for ocean/river travel.
- **Cruise Mode:** Hands-free long-distance travel combining pathing, safety guards, and the compact *Cruise* HUD card.
- **Native Chunk Caching (`Performance → NativeBaritone`):** Offloads Baritone's `ChunkPacker` and `FasterWorldScanner` to C++20 SIMD (~6–14× faster per chunk, ~66–79% less CPU at render distance 32) with identical results and automatic Java fallback.

See [`LiquidBounce/docs/BARITONE.md`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/LiquidBounce/docs/BARITONE.md) in the source repository for the complete command & rule reference.
