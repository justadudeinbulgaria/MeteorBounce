/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalConfig
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalToggleConfig
import java.util.function.Supplier

/**
 * Standalone ClickGUI module for preemptive survival rescues in both manual and autonomous play.
 *
 * Active whenever this module is enabled OR `ModuleSmartAutomation` is running and allows
 * `SmartFeature.SURVIVAL_SUPERVISOR`. Water-bucket clutches and unsolicited water placements
 * are explicitly excluded by design.
 */
object ModuleSurvivalSupervisor : ClientModule("SurvivalSupervisor", ModuleCategories.PLAYER) {

    internal var deferRuleEngineDuringRescue by boolean("DeferRuleEngineDuringRescue", true)
        .literalDescription(
            Supplier {
                "Defer Baritone rule disconnects and task stops while a feasible rescue is in progress; " +
                    "still disconnects immediately in unrecoverable or timed-out worst cases."
            },
        )

    internal var autoTotemRescue by boolean("AutoTotemRescue", true)
        .literalDescription(Supplier { "Equip a Totem of Undying to offhand when lethal damage or acute danger threatens." })

    internal var elytraFallRescue by boolean("ElytraFallRescue", true)
        .literalDescription(Supplier { "Deploy an equipped or hotbar/inventory Elytra to arrest dangerous falls (never places water buckets)." })

    internal var lavaFireRescue by boolean("LavaFireRescue", true)
        .literalDescription(Supplier { "Drink a Fire Resistance potion or escape lava via Tungsten/direct steering (never places water buckets)." })

    internal var blastRetreat by boolean("BlastRetreat", true)
        .literalDescription(Supplier { "Retreat out of blast radius when creepers fuse or armed explosives are nearby." })

    internal var suffocateRescue by boolean("SuffocateRescue", true)
        .literalDescription(Supplier { "Dig out of suffocating blocks or freezing powder snow using the best tool." })

    internal var drownRescue by boolean("DrownRescue", true)
        .literalDescription(Supplier { "Surface automatically when running critically low on air underwater." })

    internal var autoEatRescue by boolean("AutoEatRescue", true)
        .literalDescription(Supplier { "Eat golden apples when critically injured or best food when hungry." })

    internal var minEatFoodLevel by int("MinEatFoodLevel", 10, 2..18)
        .literalDescription(Supplier { "Hunger level at or below which automatic eating triggers." })

    internal var criticalEatHealth by float("CriticalEatHealth", 12f, 4f..18f)
        .literalDescription(Supplier { "Effective health threshold for critical recovery eating (prefers golden apples)." })

    init {
        literalDescription(
            Supplier {
                "Preemptive survival supervisor for manual and autonomous play " +
                    "(totem, elytra fall deploy, lava/blast/suffocate/drown rescue, auto-eat; zero water-bucket clutches)."
            },
        )
    }

    override val running: Boolean
        get() = super.running || SurvivalSupervisor.isSupervisorActive()

    override val tag: String?
        get() = SurvivalSupervisor.statusSnapshot().activeAction

    override fun onRegistration() {
        SurvivalSupervisor.register()
    }

    override fun onEnabled() {
        SurvivalSupervisor.register()
        EventManager.callEvent(RefreshArrayListEvent)
    }

    override fun onDisabled() {
        if (!SurvivalSupervisor.isSupervisorActive()) {
            SurvivalSupervisor.releaseAll()
        }
        EventManager.callEvent(RefreshArrayListEvent)
    }

    internal fun toConfig(): SurvivalConfig = SurvivalConfig(
        deferRuleEngineDuringRescue = deferRuleEngineDuringRescue,
        toggles = SurvivalToggleConfig(
            autoTotemRescue = autoTotemRescue,
            elytraFallRescue = elytraFallRescue,
            lavaFireRescue = lavaFireRescue,
            blastRetreat = blastRetreat,
            suffocateRescue = suffocateRescue,
            drownRescue = drownRescue,
            autoEatRescue = autoEatRescue,
        ),
        minEatFoodLevel = minEatFoodLevel,
        criticalEatHealth = criticalEatHealth,
    )
}
