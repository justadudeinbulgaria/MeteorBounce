# MeteorBounce Module Index & Origin Catalog

MeteorBounce integrates over 150 modules spanning combat, movement, render, player, world, and utility categories. This catalog identifies each module's upstream origin and functionality.

---

## Origin Legend

- `[Meteor]` : Originating from Meteor Client (Meteor Development)
- `[LiquidBounce]` : Originating from LiquidBounce (CCBlueX)
- `[Wurst]` : Originating from Wurst Client (Wurst-Imperium)
- `[CevAPI]` : Originating from Wurst7-CevAPI (cev)
- `[Native]` : Accelerated by C++20 SIMD Native Engine
- `[Custom]` : Custom designed for MeteorBounce

---

## 1. Combat Modules

| Module Name | Origin | Description | Interconnect Family |
| :--- | :--- | :--- | :--- |
| **KillAura** | `[LiquidBounce]` `[Native]` | Primary entity combat targeting with SIMD hotpoint solver | `Combat / Aura` |
| **CrystalAura** | `[Meteor]` | High-speed end crystal placement, detonation, and face-place | `Placement / Crystal` |
| **BedAura** | `[Meteor]` | Automatic bed placement and explosion in Nether/End | `Combat / Explosive` |
| **AnchorAura** | `[Meteor]` | Respawn Anchor placement, glowstone charging, and detonation | `Combat / Explosive` |
| **AutoCity** | `[Meteor]` | Automatically breaks surrounding obsidian blocks to expose targets | `Combat / Breaker` |
| **Surround** | `[Meteor]` | Rapidly places obsidian around the player's feet to prevent damage | `Protection / Surround` |
| **SelfTrap** | `[Meteor]` | Places protective blocks above head to prevent anchor/mace attacks | `Protection / Trap` |
| **AutoWeapon** | `[LiquidBounce]` | Automatically selects optimal weapon (including mace smash) | `Combat / Weapon` |
| **MaceKill** | `[LiquidBounce]` | Wind Charge and Mace jump-attack smash optimizer | `Combat / Weapon` |
| **TriggerBot** | `[LiquidBounce]` | Automatically attacks entities when crosshair hovers over them | `Combat / Aura` |
| **BowAimbot** | `[LiquidBounce]` | Calculates arrow projectile drop and velocity leading | `Combat / Ranged` |
| **Criticals** | `[LiquidBounce]` | Manipulates packet packets to force critical strikes on ground | `Combat / Modifiers` |

---

## 2. Movement Modules

| Module Name | Origin | Description | Interconnect Family |
| :--- | :--- | :--- | :--- |
| **Speed** | `[LiquidBounce]` | Multi-mode movement acceleration (NCP, Strafe, Grim, AAC) | `Movement / Speed` |
| **Fly** | `[LiquidBounce]` | Creative-like flight on various server anti-cheats | `Movement / Flight` |
| **Velocity** | `[LiquidBounce]` | Reduces, negates, or reverses combat knockback | `Movement / Velocity` |
| **NoSlow** | `[LiquidBounce]` | Prevents movement speed reduction from eating, bows, or soul sand | `Movement / Modifier` |
| **Step** | `[LiquidBounce]` | Instantly steps up blocks without jumping | `Movement / Elevation` |
| **Sprint** | `[LiquidBounce]` | Automatically maintains sprint state omni-directionally | `Movement / Modifier` |
| **LongJump** | `[LiquidBounce]` | Extends horizontal jump distance | `Movement / Speed` |
| **Jesus** | `[LiquidBounce]` | Allows walking and jumping across water and lava surfaces | `Movement / Fluid` |
| **SafeWalk** | `[LiquidBounce]` | Prevents walking off block edges (like shifting) | `Movement / Safety` |

---

## 3. Render & Visual Modules

| Module Name | Origin | Description |
| :--- | :--- | :--- |
| **ClickGUI** | `[LiquidBounce]` `[Custom]` | Modern Svelte 5 Webview GUI with calibrated smooth scrolling |
| **InterconnectHub** | `[Custom]` | Dashboard for cross-client multi-module co-execution |
| **ESP** | `[LiquidBounce]` | 2D box, 3D box, and glow highlighting of entities |
| **ChestESP** | `[Wurst]` | Highlights storage blocks (chests, shulkers, barrels) through walls |
| **Nametags** | `[LiquidBounce]` | Enlarged player health, armor durability, and enchantments |
| **Tracers** | `[LiquidBounce]` | Renders direct line from crosshair to entities |
| **Chams** | `[LiquidBounce]` | Renders entities through walls with customizable shaders |
| **Freecam** | `[Meteor]` | Detaches camera from player body for free 3D world scouting |
| **Hud** | `[LiquidBounce]` `[Custom]` | Modular HUD with zero-allocation active modules and coordinates |
| **NativeImGuiHud** | `[Native]` | Renders Dear ImGui live GC heap and frametime telemetry |

---

## 4. Player & Survival Utility Modules

| Module Name | Origin | Description | Interconnect Family |
| :--- | :--- | :--- | :--- |
| **AntiVoid** | `[LiquidBounce]` | Detects void falls and teleports player back to safe ground | `Survival / Safety` |
| **AutoEat** | `[LiquidBounce]` | Automatically switches to optimal food and eats when hungry | `Survival / Utility` |
| **AutoFish** | `[LiquidBounce]` | Automatic fishing rod casting and reel detection | `Survival / Farming` |
| **AutoFarm** | `[Wurst]` | Automatically harvests mature crops and replants seeds | `Survival / Farming` |
| **BonemealAura** | `[Wurst]` | Rapidly uses bonemeal on surrounding crops and saplings | `Survival / Farming` |
| **MassTPA** | `[Wurst]` | Sends teleport requests to all online players | `Misc / Multiplayer` |
| **InvCleaner** | `[LiquidBounce]` | Automatically drops trash items and sorts inventory | `Inventory / Cleaner` |
| **AutoArmor** | `[LiquidBounce]` | Equips highest-tier armor from inventory | `Inventory / Armor` |
| **FastBreak** | `[LiquidBounce]` | Accelerates block breaking speeds | `World / Mining` |
| **Scaffold** | `[LiquidBounce]` | Automatically places blocks beneath the player while moving | `World / Placement` |

---

## 5. Custom MeteorBounce Subsystems

| Subsystem | Description |
| :--- | :--- |
| **Smart Utility System** | Heuristic engine that monitors game context (health, food, environment) and autonomously toggles utility modules when beneficial. |
| **Smart UI Dynamic Indicators** | Visually highlights active modules in the in-game HUD with distinct colors when activated by the Smart Utility engine. |
| **Unified Modules Component** | Zero-allocation HUD component that blends active modules across LiquidBounce, Meteor, and Wurst into a single sorted list. |
