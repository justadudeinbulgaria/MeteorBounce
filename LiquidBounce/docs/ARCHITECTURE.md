# MeteorBounce Architecture & Subsystem Design

This document details the internal architecture, cross-engine bridging pipelines, and native acceleration layer of MeteorBounce.

---

## 1. High-Level Architecture

```mermaid
flowchart TD
    MC["Minecraft Client (Fabric 1.21.x)"]

    subgraph NativeLayer ["Native C++20 Layer (native/)"]
        SIMD["SIMD Raycasting & Slab AABB"]
        HOT["Anatomical Hotpoint Solver (5/13/31 pts)"]
        BEZ["Bezier Humanized GCD Aim"]
        IMGUI["Dear ImGui Telemetry Engine"]
    end

    subgraph BridgeLayer ["Bridge & Event Transmutation"]
        ET["EventTransmuter (Bidirectional)"]
        WHA["WurstHackAdapter"]
        CABI["Zero-Copy C-ABI Bridge"]
    end

    subgraph CoreEngines ["Unified Feature Engines"]
        LB["LiquidBounce Core (Movement/Render/Player)"]
        METEOR["Meteor Client (CrystalAura/Bed/Surround)"]
        WURST["Wurst Client (Automation/Utility)"]
        HUB["Interconnect Hub & Smart Utility"]
    end

    subgraph UILayer ["UI & Telemetry Subsystem"]
        MCEF["MCEF / Chromium Embedded Framework (OSR)"]
        SVELTE["Svelte 5 ClickGUI & Modern HUD"]
        REST["REST & WebSocket Protocol Server (127.0.0.1)"]
    end

    MC -->|Mixins / Event Hooks| ET
    ET --> LB
    ET --> METEOR
    ET --> WHA --> WURST

    LB <--> HUB
    METEOR <--> HUB
    WURST <--> HUB

    LB --> CABI --> NativeLayer
    METEOR --> CABI

    LB --> REST <--> SVELTE
    MC --> MCEF --> SVELTE
    NativeLayer -->|ImGui Draw Data| MC
```

---

## 2. Event Transmutation & Cross-Engine Bridge

### Problem
Running multiple mod clients simultaneously typically causes severe classloader collisions, mixin injection failures, and conflicting event bus subscriptions.

### Solution: `EventTransmuter`
- **Location**: `net.ccbluex.liquidbounce.frankenstein.bridge.EventTransmuter`
- Intercepts Minecraft Fabric events through LiquidBounce's central `EventManager`.
- Transmutes them on the fly into Meteor Client native events (`Render3DEvent`, `TickEvent.Pre`, `TickEvent.Post`, `MouseScrollEvent`, `KeyEvent`, etc.) and posts them directly onto `MeteorClient.EVENT_BUS`.
- Translates Wurst client events through `WurstHackAdapter`, invoking the appropriate Wurst hack handlers.
- **Isolation**: Calls each Meteor/Wurst listener separately (the listener maps are read once via reflection), so one failing module does not stop the others; `EngineGuard` switches off modules that keep failing and `.mb perf` shows the time each one costs.

---

## 3. Native C++20 Hotpoint & Telemetry Subsystem

### C-ABI Interface
Located in `native/src/hotpoint_c_abi.cpp`, exported via standard C calling conventions (`extern "C"`):
```c
int solve_hotpoint_native(
    const Vec3C* eyePos,
    const EntityBoxC* targetBox,
    const EntityVelocityC* targetVelocity,
    const EntityRotationC* currentRotation,
    const OccluderBoxC* occluders,
    int occluderCount,
    const TargetingConfigC* config,
    SolveResultC* outResult
);
```

### Key Native Capabilities:
1. **Vectorized SIMD Raycasting**:
   - Performs branchless slab ray-AABB intersections in parallel.
   - Evaluates up to 3 occluding blocks and 31 anatomical target candidate points quickly enough to run every tick (about 20–40 µs per tick for 50 targets on Apple Silicon, measured with `native/full_test_suite`).
2. **Anatomical Skeletal Hotpoints**:
   - Generates anatomical coordinates: `HEAD`, `EYES`, `CHEST`, `PELVIS`, `LEFT_ARM`, `RIGHT_ARM`, `LEFT_LEG`, `RIGHT_LEG`, and dynamic perimeter bounding box points.
   - Mode support: `Minimal` (5 points), `Standard` (13 points), and `Aggressive` (31 points).
3. **Bezier Humanized GCD Snapping**:
   - Smooths aim trajectories along cubic Bezier curves.
   - Rounds rotation changes to Minecraft's mouse-sensitivity step, like real mouse input.
4. **Dear ImGui Telemetry Engine**:
   - Implemented in `native/src/imgui_memory_engine.cpp` and `native/src/native_frametime_tracker.cpp`.
   - Renders live GC heap consumption sparklines, frametime variance, 1% low FPS, and server TPS metrics directly into Minecraft's native OpenGL pipeline.

---

## 4. Webview ClickGUI & Chromium OSR Pipeline

1. **Chromium Embedded Framework (MCEF)**:
   - Renders HTML5/Svelte 5 at native display refresh rates using an off-screen texture buffer.
   - Communicates with the client engine via local loopback WebSocket (`ws://127.0.0.1:<port>`) and REST JSON API endpoints.
2. **Svelte 5 Reactive Frontend**:
   - Zero-allocation text measurement cache for the in-game `ArrayList`.
   - In-memory optimistic toggle state updates (0 network round-trips when toggling modules).
   - High-precision scrolling: Calibrated ~40px module step with subpixel remainder accumulation, ensuring smooth 1:1 mouse wheel and macOS trackpad momentum scrolling without deadbands or overshoots.

---

## Baritone integration

Baritone (Meteor Development's 26.2 fork) is nested in the jar as its own Fabric mod with its own
mixins (`libs/baritone-fabric.jar`, the build's unoptimized jar so internal names survive for
MeteorBounce's optional hooks). Everything in MeteorBounce reaches it through
`frankenstein/baritone`:

| Unit | Role |
|---|---|
| `BaritoneService` | The only code that calls Baritone's API (behind a nested object that is never loaded without Baritone). Actions, settings, waypoints, and a `BaritoneStatus` snapshot rebuilt every tick. |
| `BaritonePauseArbiter` / `PauseLedger` | One Baritone process that requests a pause while any owner holds one; holds are released when their module is disabled or the world changes. |
| `BaritoneEngineLinks` | Pause rules for LiquidBounce and ThunderHack modules, attribution of tasks started by Meteor and Wurst modules, and turning those off when the user takes over. |
| `BaritoneEvents` / `BaritoneTaskQueue` | Status transitions → `BaritoneTaskEvent`, `BaritoneStatusEvent` to the web UI (≤ 4/s), and the task queue. |
| `CommandBaritone`, `ModuleBaritone`, `BaritoneFunctions` | `.b`, the ClickGUI module (a view of Baritone's own settings plus the load profile), and the REST routes. |
| `BaritoneHudComponent`, `BaritoneGoalRenderer`, `routes/baritone` | HUD card, goal marker and the Baritone screen. |
| `accel/` + `native/src/baritone` | Native chunk packing and block scanning, hooked by `injection/mixins/baritone` with `require = 0` and a Java fallback. |

Meteor's sandbox uses Baritone through its own `PathManagers` (detected at start-up); Wurst's
LootRunner finds it by reflection. See `docs/BARITONE.md` for the user-facing side.

