# Baritone & Autopilot

MeteorBounce bundles Meteor Development's 26.2 Baritone embedding fork (`baritone-meteor`) directly inside the mod JAR and connects it seamlessly to every engine, HUD card, and autopilot system.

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
