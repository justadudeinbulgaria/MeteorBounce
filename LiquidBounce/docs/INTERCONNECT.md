# MeteorBounce Interconnect Hub & Smart System

The **Interconnect Hub** is MeteorBounce's signature coordination layer, designed to resolve feature redundancies and enable simultaneous cross-client execution between LiquidBounce, Meteor Client, and Wurst Client.

---

## 1. Concepts & Module Families

In standard merged setups, enabling two modules that manipulate the same mechanic (e.g. KillAura from LiquidBounce and CrystalAura from Meteor) can result in packet conflicts or desynchronization.

The Interconnect Hub groups equivalent modules into **Module Families**:
- **Combat / Aura**: LiquidBounce KillAura + TriggerBot + Meteor CrystalAura
- **Placement / Crystal**: Meteor CrystalAura + AutoCity
- **Protection / Surround**: Meteor Surround + SelfTrap
- **Movement / Speed**: LiquidBounce Speed + LongJump
- **Survival / Farming**: Wurst AutoFarm + Wurst BonemealAura + LiquidBounce AutoFish

---

## 2. Deployment Modes

Within each family card in the Interconnect Hub tab (or in the module settings header), you can configure:

### 1. Multi-Active Co-Execution (Multi-Deploy)
- **State**: Both or all modules in the family run concurrently.
- **Example**: Meteor CrystalAura handles end crystal placements while LiquidBounce KillAura handles sword critical strikes on nearby players.
- **Indicator**: Family card glows with a green `MULTI-ACTIVE` badge.

### 2. Exclusive / Fallback Mode
- Only the highest-priority module runs. If a module fails or target goes out of range, the secondary counterpart engages automatically.

### 3. Dynamic Smart Utility Mode
- An intelligent algorithm monitors game state (player health, hunger, falling velocity, block occlusions) and toggles utility modules on demand.
- **Non-Bannable**: Only triggers safe utility routines (AutoEat, AntiVoid, AutoFish, AutoArmor).
- **Smart Visuals**: When a module is activated by the Smart Utility engine, it appears in the active HUD list with a distinct smart indicator color.

---

## 3. Batch Controls

The Interconnect Hub provides rapid global actions across all families:
- **Batch Enable**: Enables all primary modules in all families.
- **Batch Exclusive**: Forces strict 1-active module per family.
- **Batch Sync**: Re-aligns settings and state across all counterpart modules.
- **Disarm All**: Instantly disables all active modules across all engines for emergency safety.
