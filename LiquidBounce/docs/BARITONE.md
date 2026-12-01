# Baritone in MeteorBounce

MeteorBounce ships [Baritone](https://github.com/cabaletta/baritone), the pathfinding bot, in
Meteor Development's 26.2 fork (LGPL-3.0). It is nested in the jar as its own Fabric mod
(`baritone-meteor`), so there is nothing extra to install. If you install standalone Baritone as
well, the bundled copy steps aside and MeteorBounce drives yours.

## Driving it

| Where | How |
|---|---|
| Chat | `.baritone` or `.b` (below), or Baritone's own `#` commands (`#goto 100 64 100`) |
| Baritone screen | `.b gui`, or the Baritone chip in the ClickGUI toolbar |
| Modules | Meteor InfinityMiner, Excavator, StashFinder, AutoWalk (Baritone mode), Wurst LootRunner |
| Bridge API | `GET /api/v1/client/baritone/status`, `POST /api/v1/client/baritone/command` |

`.b` subcommands:

```
.b goto <x> <y> <z>          .b goto <x> <z>          .b goto waypoint <name>
.b smart <x> <y> <z>         .b smart <x> <z>         .b smart waypoint <name>
.b mine <block[,block...]> [count]                    .b follow <player>
.b explore    .b farm [range]    .b build <file in .minecraft/schematics>
.b elytra <x> <z>            (elytra flight; also Baritone's own #elytra)
.b boat on|off|racecar|status (hybrid boat pilot, auto-break/collect, Tokyo Drift & Racecar mode)
.b tungsten [status|on|off|boost [on|off]] (Unified Tungsten 1.21.11 physics, Metal 4 MPPI & Compute Boost)
.b stop    .b pause    .b resume    .b status    .b gui
.b queue add <command>    .b queue list    .b queue remove <n>    .b queue start    .b queue clear
.b set <setting> [value]     (any Baritone setting; without a value it shows the current one)
.b profile [name]    .b safemode on|off    .b rules test
.b zone add <name> [radius] [avoid <cost>|forbid]    .b zone remove <name>    .b evaluate [radius]
```

Everything `.b` can do also has a control in the Baritone screen.

Coordinates accept `~` and `~10` like vanilla commands. `mine` stops after `count` of the block's
drops are in your inventory (0 mines until you stop it).

The queue is kept across restarts and starts only when you start it.

Starting a task yourself (chat, screen or queue) turns off a Meteor or Wurst module that was
driving Baritone, since those modules would otherwise restart their own task on the next tick;
a notification says which.

## What you see

- **HUD card** "Baritone" (top centre, movable in the HUD editor): the task, who started it,
  distance, ETA and a progress bar; amber with the reason while paused, red with the reason when
  it fails, and "Goal reached" briefly afterwards; the rules profile, the safety rating and a
  rule's pause or stop. Hidden while Baritone is idle.
- **HUD card** "Automation Simulation" (top right, movable and individually configurable in the HUD editor):
  active Tungsten engine mode (`PLAYER_MPPI`, `BOAT_MPPI`, `ELYTRA_MPPI`, `BLOCK_MOVEMENT`), render-throttle
  state (`BOOST (30 FPS)` vs `OFF (SPEED WARN)`), simulated ticks/sec & MPPI rollouts/sec, Apple Metal 4 GPU
  vs C++20 SIMD dispatch latency & share bar, tracking drift (cm) & macro nodes expanded, and a rolling
  compute-time sparkline. Hidden while idle unless `AlwaysShowWhenIdle` is enabled.
- **3D Rollout & Route Visualization (`TungstenWorldRenderer`)**: draws the planned macro route ribbon
  (emerald ground, cyan parkour/slime jumps, gold vertical steps), live cost-colored `20 Hz` MPPI physics
  rollout fans (`<= 512` segments), and upcoming break/place wireframes. Toggleable via `ShowWorldRollouts`
  on the HUD card or `ExportRolloutFan` under `Baritone → Tungsten`.
- **Compute-Priority Render Throttling (`ThrottleRenderForSpeed`)**: enabled by default under
  `Baritone → ComputeBoost` (mirrored in `Performance → ThrottleRenderDuringAutomation` and the Baritone
  screen). Intentionally caps client rendering (`30 FPS` complete-frame pacing via `FramerateLimitTracker`,
  `VSync` off, tighter mob culling, immediately bypassed when a GUI/chat screen opens) while automation actively steers and displays a top-center status pill
  (`⚡ VISUAL PERFORMANCE LOWERED (30 FPS) — BOOSTING AUTOMATION SPEED`). Disabling it warns via toast, chat,
  and HUD/ClickGUI badge that automation speed will degrade under render load while `TungstenComputeGovernor`
  dynamically balances GPU/SIMD rollout budgets so neither FPS nor trajectory tracking stalls.
- **Goal marker**: a box and a beam at the goal with its distance, in Baritone's goal green (or
  your accent colour with *Theme colours*). Baritone draws its own path as usual.
- **Notifications** when a task starts, finishes, fails, pauses or resumes.
- **ClickGUI chip**: idle, running or paused; click to open the Baritone screen.
- **Baritone screen**: live status, quick actions (go to coordinates or a waypoint, mine with a
  block search, follow a nearby player, explore, farm), the task queue and the settings.

## Smart travel

`.b smart <x> <y> <z>`, `.b smart <x> <z>`, `.b smart waypoint <name>` (and the **Smart** tab in the Baritone screen) coordinates multi-modal travel by evaluating your distance, inventory, and environment:

- **Mode selection (`SmartTravel.decide`)**:
  - Horizontal distance `>= ElytraMinDistance` (default `200` blocks, configurable `75..2000`), native elytra flight available, worn or spare inventory Elytra with `> 15%` durability, sufficient fireworks (`ceil(distance / 65) + 3` reserve), safe takeoff headroom, and danger `< CRITICAL`: automatically selects **ElytraPilot + final-mile walk**.
  - Otherwise selects ground pathing, seamlessly engaging **BoatPilot** across water and ice spans.
- **Auto-equip (`AutoEquipElytra`)**: when enabled (default on under `Baritone → SmartIntelligence`), automatically equips the best Elytra from inventory into the chestplate slot and moves fireworks into an accessible hotbar or offhand slot prior to takeoff.
- **Final-mile ground handoff**: once ElytraPilot lands within 32 blocks horizontally of the target, if the final goal is still `> 3.5` blocks away or specifies an exact Y level, `SmartTravelCoordinator` automatically hands off movement to Baritone ground pathing (`goto`) for exact doorstep arrival.
- **Upgrade standard Goto (`AutoUpgradeGoto`)**: under `Baritone → SmartIntelligence → AutoUpgradeGoto` (default off), any regular `.b goto` command or UI action automatically upgrades to `SmartTravel` when flight conditions are met.

## Pausing and conflicts

Baritone pauses itself while something else needs the player, and resumes afterwards:

- a LiquidBounce module aiming through LiquidBounce's rotation system (KillAura, Scaffold,
  CrystalAura, ...), and LiquidBounce KillAura while it has a target;
- ThunderHack's AutoAnchor, ThunderCrystal, PistonAura and BowPop while an enemy player is within
  8 blocks, and HoleSnap while it moves you into a hole;
- Meteor modules through Meteor's own pause (`KillAura`, `CrystalAura`, `AnchorAura`, `BedAura`,
  `AutoEat`, `AutoGap`, `BowAimbot`, `Freecam`);
- Wurst combat and eating arbitration (`Killaura - Wurst`, `CrystalAura - Wurst`, `AnchorAura - Wurst`,
  `TP-Aura`, `BowAimbot`, `AimAssist` while an enemy threat is within range, and `AutoEat - Wurst` while eating);
- conflicting ground movement modules (`Spider`, `Parkour`, `Blink`, `Scaffold`, `Flight`,
  `ElytraFly`, `FreeCam`) are suspended while Baritone executes ground paths;
- `.b pause` until `.b resume`.

Exception for mobile combat: while Tungsten drives ground movement (`Baritone → Tungsten → Enabled`,
natives loaded, not a stationary build/farm click, no Boat/Elytra pilot), KillAura, KillAuraLegit,
MultiAura, TPAura, BowAimbot, AimAssist and BowPop do not pause Baritone, whichever client they
come from (LiquidBounce, ThunderHack's BowPop, Wurst's `Killaura - Wurst`, `TP-Aura`, `BowAimbot`,
`AimAssist`). Tungsten keeps walking with the camera yaw locked and the module fights on the move.
Meteor modules still pause through Meteor's own path manager.

Leaving a world or changing dimension ends the current task and stops the queue. The status shows
who holds the pause. While Baritone walks, the conflict monitor warns if a
module that also steers the player is on (Flight, Speed, Scaffold, Freecam, ... from any engine),
and the smart layer reports the *Pathing* activity, which SmartProfiles can react to.

## Rules and Safe mode

Rules tell Baritone where not to go and what to do when things turn dangerous. They live in
**profiles**; the built-in ones are *Anarchy travel* (active by default), *Mining*, *Safe* (both
sets, earlier thresholds) and *Off*. Copy one to make your own, import a shared one, or set a profile per dimension. An imported
profile whose triggers run commands, toggle modules or switch profiles lists them first; by
default those triggers arrive switched off.
Edit them in the Baritone screen's **Rules** card, or with `.b profile`, `.b zone`, `.b evaluate`.

- **Zones**: boxes or spheres that routes avoid (a cost per block) or never enter. A zone you
  stand in when a task starts only costs extra, so the route still leads out.
- **Evaluation**: scans the area (the radius grows with Planning) for lava, drops and the void,
  hazard blocks, spawners and traps, proposes zones for them and rates the area 0–100. It runs
  while Baritone works (*AutoEvaluate*) and with `.b evaluate`; keep a proposal as your own zone
  or dismiss it for good (it stays dismissed however later scans cut it). From Planning 4, drops
  deep enough to kill cost more. The scan is spread over game ticks, about 1 ms each.
- **Block rules**: blocks never to break (chests, shulkers, beds, … by default; `.b mine chest`
  still mines chests, for that task only), never to build with, and blocks to keep a distance
  from (lava, fire, magma, …), each within its own radius.
- **Avoidance**: keep away from other players (never friends) and hostile mobs. Player avoidance radius and cost multipliers scale dynamically by threat tier (`0..3` from Threat rating: Tier 0 = `0.75×` radius; Tier 1 = `1.0×`; Tier 2 = `1.25×`; Tier 3 = `1.5×` radius with `2.5×` extra cost). Moving players are projected `30` ticks (`1.5s`, clamped to `12.0` blocks) and hostile mobs `20` ticks (`1.0s`, clamped to `8.0` blocks) along horizontal velocity `(vx, vz)`, penalizing predicted intercept capsules without heap allocations. Creepers apply `1.5×` blast radius. With Planning 3+ a path is replanned whenever an entity nears the path.
- **Triggers**: conditions (health, food, being hit, players nearby with a threat level, mobs,
  predicted death, away from keyboard, totems, fighting a player, fire, lava, falling, inventory,
  durability, near a zone, no progress, task time, dimension, height), combined with *all of*,
  *any of*, *not*, *holds for* and *happens repeatedly*, and actions in order: leave the server,
  pause until clear, stop the task, notify, run a command, switch profile, toggle a module, mark a
  zone. A trigger fires when its conditions become true, then waits out its cooldown. *Test now*
  (or `.b rules test`) shows which would fire.

**Safe mode** (on by default): the built-in danger triggers (imminent death, low health under
attack, a threatening player closing in while you are away, no totems while fighting a player)
leave the server and show why: the reason, what was predicted, the players and their threat,
health, totems, position and task. Nothing reconnects by itself; the leave log keeps the reasons.
No built-in trigger pauses Baritone because you are away. With Safe mode off they only notify.
Death prediction counts explosions (crystals always; beds and anchors only while someone who could
set them off is close), real falls, lava, fire, effects and armed players, against health,
absorption, usable totems, armour, blast protection and Resistance.

**Planning** (1 fast … 5 thorough) sets how hard rules work: how often the danger map is rebuilt,
mob avoidance, hazard detail, the evaluation radius, search time and replanning.

**Module links** adjust Baritone to your modules: NoFall lets it drop further (8/20/40 blocks by
Planning), water walk lets it cross water, SafeWalk/Eagle and Step change edge and ledge costs,
FastBreak makes digging cheaper; Scaffold, Flight, ElytraFly and Freecam are switched off while
Baritone works and back on after; LiquidBounce's SmartEat and Wurst's AutoEat pause it briefly
while eating. The Nether forbids water-bucket falls and doubles lava costs; high danger turns
parkour off. Each link has a switch. While a link applies it keeps its values; a value you change
by hand meanwhile is what Baritone gets back when the link stops.

- **`SmartUtility` sync**: connects `AutoTool` and `SafeWalkAssist` into Baritone awareness so
  Baritone yields hotbar tool switching (`autoTool = false`) to `SmartUtility` and enables
  `assumeSafeWalk = true`, preventing hotbar slot contention and stuttering.
- **Throwaway inventory guard**: dynamically overrides `allowPlace = false` when inventory contains
  zero usable throwaway blocks, prompting Baritone to calculate walkable detours instead of
  stalling mid-pillar, restoring `allowPlace` automatically once blocks are acquired.
- **`SmartRecovery` anti-cheat lagback & movement-stall self-healing**: detects server rubberband
  setbacks (`ClientboundPlayerPositionPacket` delta `0.5..32.0` blocks while unpaused) and movement
  stalls (`>= 60` consecutive pathing ticks stuck within `0.6` blocks). Automatically places a
  temporary micro-avoidance zone (`radius = 2`, `cost = 25.0`, `TTL = 45s`) on the problematic step
  ahead and triggers `replanIfSafe()`. After `>= 2` lagbacks within `15s`, temporarily suppresses
  risky movement links (`step`, `waterWalk`) and forces `allowParkour = false` for `30s` before
  automatically lifting the restriction.

*Load profile: Auto* turns High load on while the server runs below 15 TPS.

The HUD card shows the profile, the safety rating and "Paused/Stopped by rule: …"; zones are
outlined in the world (*ShowZones*): evaluated ones yellow, orange or red by severity, yours in the
accent colour.

Measured on Apple Silicon: a danger lookup costs about 30 ns (100 ns with hazards everywhere) per
step of Baritone's search; the first path of a 300-block goto takes 60–220 ms at every Planning
level; an evaluation takes 10 / 45 / 100 ms of CPU in total at Planning 1 / 3 / 5, spread over
20–50 ticks with no tick over about 3 ms.

## Settings

The **Baritone** module (World category) shows the common settings: break and place blocks,
sprint, parkour, inventory use, path and goal rendering, free look, follow radius, scan size and
path timeouts. They are a view of Baritone's own settings, which stay in `baritone/settings.txt`
exactly as in Meteor; every other setting is available with `.b set`. Defaults are Baritone's.

MeteorBounce's own options there: notifications, goal marker, what the queue does when a task
fails (stop or skip), theme colours, and the load profile.

**Load profile: High load** is for busy servers such as anarchy servers. It halves path
calculation time per segment (250/1000 ms instead of 500/2000, planning ahead 2000/2500 instead of
4000/5000), takes fewer cached positions per mine scan (5 instead of 10), rescans for ores half as
often and gives up sooner at unloaded chunk borders. Switching back to *Default* restores the
values it replaced. The HIGH_PERFORMANCE preset selects it.

## Elytra flight

`.b elytra <x> <z>` (and the Elytra tab, and the task queue) flies there with MeteorBounce's own
pilot across all dimensions — the **Overworld**, the **Nether**, and **The End**: wear an elytra
and carry fireworks (in the hotbar or off hand).

- **All-dimension flight profiles (`DimensionFlightProfile`)**:
  - **Overworld**: dynamic cruise altitude calculated as `max(startY + 32, 140)` capped at
    `maxY - 16`, low altitude threshold `Y = 68`, and minimum safe floor `minY + 4`.
  - **Nether**: cruise altitude `Y = 96` under the Nether roof, low altitude `Y = 36`, and minimum
    safe floor `Y = 4` well above the lava sea.
  - **The End**: cruise altitude `max(startY + 24, 96)`, low altitude `Y = 48`, and strict void
    floor protection at `Y >= 24` (`FlightController` rejects descent below `minSafeY = 24`, and
    `LandingSearch` rejects landing spots below `minY + 2`).
- **Unloaded-chunk glide pacing (`ChunkPace`)**: when the point 24 blocks ahead along current velocity
  lies in an unloaded chunk, rocket boosts are automatically held and the pilot maintains a
  minimum-sink glide pitch (`-2.5°`) until the chunk loads, preventing high-speed flight into void or
  unloaded chunk borders.
- **Flight execution**:
  The pilot takes off by itself (under a low roof Baritone first walks to a spot with room above;
  with terrain ahead the take-off rocket goes steeper or to the side), keeps 2 blocks of air around
  its route where it can (1, then the bare 2×2×2, only where nothing wider exists), stays out of
  forbidden zones and pays for avoided ones. Each tick it simulates the glide for a range of pitches
  and takes the one that closes the most distance without touching terrain; fireworks are used below
  cruising speed, never when the boost would carry it into terrain, and 3 are kept for landing. After
  a bump it plans again. It lands on safe ground near the goal (never lava, magma, fire, or End void,
  outside zones): over the spot it brakes, sinks slowly in a small circle within the open space above
  it and touches down gently; a spot it can no longer reach (sunk below it, or too far with no rocket
  left) is swapped for another. With too few fireworks or a worn elytra and no spare it lands early,
  and below 10 % it swaps in a better elytra from the inventory. *Stop* lands first; a rule's *Pause*
  lands, waits on the ground and flies on when the pause ends. Its rotations take priority over
  KillAura's; *Baritone → ElytraPilot → Rotations → MovementCorrection: Silent* leaves the camera
  free while it flies (Off counts as ChangeLook, and it always turns at once, whatever AngleSmooth
  says: the glide must follow its look). The Flight HUD card shows the pilot's phase, rockets and
  elytra durability, and Safe mode counts a crash it cannot avoid. Baritone's own `#elytra` still
  works as before.

The route planner behind both is MeteorBounce's own: Baritone normally ships nether-pathfinder,
which has no licence, so MeteorBounce provides its own implementation of the interface
Baritone uses. It plans through the chunks you have loaded (unloaded ones count as open air
at a higher cost), keeps 2×2×2 of clearance unless `elytraAllowTightSpaces` is on, and stays
safely bounded by dimension ceilings and floors. Predicting terrain from the world seed
(`elytraPredictTerrain`) is not supported. On a system without MeteorBounce's native library
Baritone reports elytra flight as unsupported, as it does on systems the original library did not cover.

## Boat pilot, Tokyo Drift and Racecar mode

`BoatPilot` (`Baritone → BoatPilot` and `.b boat`) is a hybrid Baritone overlay + minimal A* and
`PathExecutor` cursor handoff:

- **Automatic engagement**: engages when the planned path contains at least `WaterTriggerBlocks`
  (default `150`) of water or `IceTriggerBlocks` (default `75`) of ice (`ice`, `packed_ice`,
  `blue_ice`, `frosted_ice`).
- **On-foot detour preference**: Baritone's A* weights water/ice steps by `DetourPercent` (default
  `25%`) so an all-on-foot route within `+25%` cost is chosen over taking a boat.
- **Ice vs. water priority**: sticks to ice with a turn penalty to minimize detours, except when
  adjacent water is at a lower Y level than the ice and continues for at least
  `LowerWaterSwitchBlocks` (default `75`) toward the goal.
- **Boat stealing**: before placing a boat from inventory, scans within `StealRadius` (default `50`
  blocks) for an unoccupied `Boat` or `ChestBoat`, walks to it, and mounts it.
- **Elevation and water currents**: drops from higher water/ice to lower water/ice (`dy <= 0`) keep
  riding without repositioning; uphill transitions (`dy > 0`) or flowing currents dismount, break
  and collect the boat, walk past the current onto flat source water or higher ice, and re-place
  the boat.
- **Automatic break and collect**: when `AutoBreakCollect` is enabled, reaching the end of a span
  dismounts, attacks the boat until broken, walks over the dropped boat item entity to collect it
  into inventory, and hands movement back to Baritone.
- **Tokyo Drift & Racecar mode**: `BoatDriftController` models vanilla `AbstractBoat` slip angle,
  surface slipperiness (`0.90` water, `0.98` ice, `0.989` blue ice), and angular momentum to
  pre-rotate into corners without hitting walls. Toggle `RacecarMode` (`.b boat racecar`) for
  boat-racing minigames: it never dismounts or breaks the boat, auto-remounts if knocked out, and
  uses `TrackScanner` to follow curved ice/water corridors even without a coordinate goal.
- **Velocity Simulator (`BoatVelocitySimulator`, `.b boat sim [ticks]`)**: multi-tick forward
  trajectory and braking-distance simulator that predicts asymptotic terminal speed (`72.7 m/s` on
  blue ice, `40.0 m/s` on ice, `8.0 m/s` on water), peak speed, slip angle, stopping distance, and
  first wall-collision tick across upcoming terrain surfaces.

## Native acceleration

Two of Baritone's busiest jobs run in MeteorBounce's native library (macOS, Linux and Windows
builds are bundled), through optional hooks that apply to the bundled Baritone only (a standalone
Baritone runs unhooked); Baritone's source is not modified:

- **Chunk caching.** Every chunk that loads is reduced to Baritone's 2-bit navigation cache. The
  native path classifies each section's block palette once with Baritone's own rules and decodes
  the packed block storage natively; water and remembered blocks (chests, portals, ...) are still
  finished by Baritone's code. Measured in game on Apple Silicon: 965–1645 µs per chunk in Java,
  81–218 µs native; flying through new terrain at render distance 32, chunk-caching CPU time
  dropped by 66–79%.
- **Block scanning** for mining, StashFinder and LootRunner: the same results, 2–3x faster for
  rare blocks such as ores and chests, and no slower for very common ones.

Both give exactly Baritone's results (checked chunk by chunk and block by block in the overworld,
nether and end). Turn them off with **Performance > NativeBaritone** to run stock Baritone.

- **Unified Tungsten 1.21.11 Physics & 20 Hz Hybrid Metal 4 / C++20 SIMD MPPI (`TungstenEngine`)**:
  Ground/parkour/swim navigation, `BoatPilot`, and `ElytraPilot` evaluate forward physics rollouts
  over a zero-copy `WorldMirror` (`16x16x16` voxel slabs + `VoxelArchetypeRegistry`) using Apple
  Metal 4 Unified Memory compute shaders (`MTLStorageModeShared`) with automatic sub-batch /
  headroom routing to C++20 SIMD. Initial movement warm-starts `MppiController` via native
  `planPhysicsTrajectory` (`tungsten_warmstart_trajectory`) before tick 1, and **Compute Boost**
  (`ThrottleRenderForSpeed`) optionally caps world rendering during active automation (with an
  explicit warning and adaptive `TungstenComputeGovernor` fallback when disabled).

## Direct Live Session Beacon & MCP Server (`POST /mcp`)

Every running client instance publishes an owner-private discovery beacon (`~/.frankenstein/bridge.json`
and `<gameDir>/Meteor Bounce/bridge.json`) and hosts a Streamable HTTP **Model Context Protocol (MCP)**
server (`2024-11-05`, JSON-RPC 2.0) at `POST /mcp` (authenticated via `Authorization: Bearer <authCode>`):

- Inspect live status from any terminal: `python3 scripts/mc_bridge.py status`
- Print `.mcp.json` / `claude mcp add` config for the live game: `python3 scripts/mc_bridge.py mcp-config`
- Call any MCP lever directly (`getGameState`, `getTungstenStatus`, `getBlockAt`, `getSurfaceMap`,
  `gotoXYZ`, `smartGoto`, `pathStatus`, `stopPathing`, `setRenderThrottle`, `executeBaritone`,
  `runCommand`, `toggleModule`): `python3 scripts/mc_bridge.py tool getGameState`

## Troubleshooting

- `.b status` or `.b tungsten` shows active Baritone and Tungsten MPPI / Metal 4 / render-throttle state.
- `.mb addons` shows which Baritone is in use (bundled or your own) and its version.
- Developer checks: `GET /api/v1/client/tungsten/status`, `POST /api/v1/client/tungsten/throttle`,
  `GET /api/v1/client/baritone/debug/pack-compare?radius=8&bench=true`, and
  `.../debug/scan-compare?block=diamond_ore&radius=8&bench=true`. `scripts/test_tungsten_automation.py`
  and `scripts/test_smart_baritone.py` run the full live verification suites.
