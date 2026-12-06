# Anti-Cheat Identification, Active Adaptation & Packet Hygiene

MeteorBounce includes a **passive anti-cheat fingerprinter**, an opt-in **reversible Active Adaptation engine**, **5 Approach C Packet Hygiene guards**, and a **Smart Per-Module Setback Watchdog** designed to reduce avoidable kicks and setbacks on anarchy and permissive servers without ever clobbering your saved config.

> **Honest Expectations:** Anti-cheat detection is passive and heuristic, and **no client setting can guarantee anti-cheat bypass**. Active Adaptation defaults to **OFF** and only modifies enabled modules while opted in. Use MeteorBounce only in singleplayer, on anarchy servers, or where allowed.

---

## ClickGUI Toolbar Integration (`AC` Chip & Panel)

Open the ClickGUI (**Right Shift** or **U**) and look directly beside the **Baritone** chip in the top toolbar:

- **Left-click `AC` Chip:** Opens the Cosmic Console **Anti-Cheat Panel** modal (press **Escape** to close).
- **Right-click `AC` Chip:** Immediately toggles **Active Adaptation** ON / OFF.
- **Color-Coded Live State:** Displays the detected (or manually selected) anti-cheat profile, confidence percentage, active adaptation count, and watchdog pause badges.

<p align="center">
  <img src="https://raw.githubusercontent.com/justadudeinbulgaria/MeteorBounce/main/docs/media/screenshot-anticheat.png" alt="MeteorBounce Anti-Cheat Identification and Active Adaptation Panel" width="880" />
</p>

---

## Passive Anti-Cheat Fingerprinting

`AntiCheatScorer` and the upgraded `ServerObserver` combine purely passive signals without sending probe packets:

- **Transaction / Ping Cadence & ID Patterns:** Measures packet rate, wraparound/negative ID patterns, and cadence bands (distinguishing e.g. GrimAC pre+post-tick pings from bare Paper servers).
- **Server Brand & Plugin Channels:** Tracks registered plugin channels and clears them cleanly on Velocity/BungeeCord sub-server transfers so stale channels never bleed across servers.
- **Anarchy Host Hints:** Recognizes common anarchy hosts alongside live telemetry.
- **Supported Profiles:** `GrimAC`, `NoCheatPlus (NCP / Updated-NCP)`, `Spartan`, `Vulcan`, `Matrix`, `Intave`, `Polar`, `Verus`, `Hypixel`, `Anarchy`, `Vanilla`, and `Auto`.

---

## Reversible Active Adaptation (Default OFF)

When you toggle **Active Adaptation ON** (in the `AC` panel, via right-clicking the chip, or with `.mb ac adapt on`):

1. **Snapshot First, Adapt Second:** Before changing any module mode or setting ceiling, MeteorBounce snapshots your exact original values.
2. **Adapts Already-Enabled & Newly-Enabled Modules:** Tunes active movement/combat modules (`Velocity`, `Speed`, `NoFall`, `LiquidWalk`, `Scaffold`, `Fly`, `Blink`, `Timer`, `KillAura`, etc.) according to the effective profile and chosen **Strictness**:
   - **`Anarchy Loose`** — Keeps higher mobility modes where servers allow them (e.g., `Speed.NCP`).
   - **`Balanced`** *(default)* — Tuned for low flags on modern GrimAC, Updated-NCP, Spartan, and Vulcan servers.
   - **`Conservative`** — Prioritizes minimal setback risk and temporarily disables high-risk movement modules while active.
3. **Your Edits Always Win (`userPinned`):** Manually changing a setting marks it `userPinned` so the adapter never fights you.
4. **Module Exemptions:** Exempt any module from adaptation in the panel or via `.mb ac exempt add <Module>`.
5. **100% Exact Restore:** Turning Active Adapt OFF, clicking **Restore**, switching servers, or disconnecting restores every adapted value and module state bit-for-bit.

---

## Approach C Packet Hygiene (5 Opt-In Guards)

Active only when **Active Adaptation** is enabled (and individually toggleable in the `AC` panel with live counters):

| Guard | What It Does |
| :--- | :--- |
| **Slot Deduplication (`dedupSlot`)** | Drops redundant duplicate `SetCarriedItem` packets to avoid `BadPacketsA` flags. |
| **Rotation GCD (`rotationGcd`)** | Snaps outbound rotation deltas to mouse sensitivity GCD and clamps `NaN`/±90° pitch while preserving exact server-requested teleport-confirm rotations. |
| **Action & Sprint Order (`actionSprintOrder`)** | Normalizes attack/sprint/entity-action packet ordering. |
| **Post-Setback Settle (`postSetbackSettle`)** | Briefly suppresses conflicting outbound movement bursts immediately after a server rubberband. |
| **Timer Budget (`timerBudgetGuard`)** | Enforces a safe profile timer ceiling even if `Timer` is manually pinned higher. |

---

## Smart Per-Module `SetbackWatchdog`

Upgraded `FlagCheck` + `SetbackWatchdog` reduces cascade kicks when a module triggers server setbacks:

- **Culprit Attribution:** Tracks recently active movement/action modules and pauses only the likely culprit for a short cooldown with automatic resume.
- **Post-Pause Cascade Grace (`1200ms`):** Absorbs in-flight lagbacks from already-queued packets so a single rubberband burst doesn't pause unrelated modules.
- **False-Positive Immunity:** Ignores legitimate teleports from **Ender Pearls**, **Chorus Fruit** (including the full 1600ms eating window), **Overworld/Nether/End dimension switches**, and **player respawns**.

---

## Chat Commands (`.mb ac`), HUD & MCP

- **Chat Commands:**
  - `.mb ac status` — Show detected profile, confidence, active adaptations, and watchdog status
  - `.mb ac adapt <on|off>` — Toggle reversible Active Adaptation
  - `.mb ac profile <auto|grim|ncp|spartan|vulcan|matrix|intave|polar|verus|hypixel|anarchy|vanilla>` — Switch automatic or manual profile
  - `.mb ac strictness <loose|balanced|conservative>` — Set strictness tier
  - `.mb ac hygiene` — Show live Approach C packet sanitization counters
  - `.mb ac exempt <add|remove|list> [module]` — Manage per-module exemptions
  - `.mb ac restore` — Restore all adapted module settings immediately
- **HUD Card:** Enable **Anti-Cheat Diagnostics** in the **HUD Editor** for live on-screen profile, hygiene, and setback telemetry.
- **MCP Integration:** When launched with `-Dmeteorbounce.mcp=...`, AI agents can inspect live telemetry read-only via `getAntiCheatStatus` (`OBSERVE` scope).

---

## Testing Locally Against Real Paper 26.2 Anti-Cheats

You can spin up offline local Paper `26.2` servers with real open-source anti-cheat plugins using [`scripts/run_local_ac_server.py`](https://github.com/justadudeinbulgaria/MeteorBounce/blob/main/scripts/run_local_ac_server.py):

```bash
python3 scripts/run_local_ac_server.py grim      # Paper 26.2 + GrimAC 2.3.75 on :25571
python3 scripts/run_local_ac_server.py ncp       # Paper 26.2 + Updated-NoCheatPlus on :25572
python3 scripts/run_local_ac_server.py spartan   # Paper 26.2 + Spartan 4.0.9.0 on :25573
python3 scripts/run_local_ac_server.py vanilla   # Paper 26.2 Vanilla control on :25574
```
