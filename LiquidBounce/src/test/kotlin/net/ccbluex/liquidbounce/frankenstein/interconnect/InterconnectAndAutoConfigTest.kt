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
package net.ccbluex.liquidbounce.frankenstein.interconnect

import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigProfileId
import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigStateHarness
import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigurator
import net.ccbluex.liquidbounce.frankenstein.autoconfig.ConflictResolutionEngine
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolEra
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class InterconnectAndAutoConfigTest {

    @Test
    fun `classifyEngine distinguishes all 7 module engines accurately`() {
        assertEquals("METEOR", InterconnectManager.classifyEngine("KillAura - Meteor"))
        assertEquals("CEV", InterconnectManager.classifyEngine("AutoMine - Wurst", isCev = true))
        assertEquals("WURST", InterconnectManager.classifyEngine("Killaura - Wurst", isCev = false))
        assertEquals("THUNDER", InterconnectManager.classifyEngine("ThunderCrystal", isThunder = true))
        assertEquals("ANUBIS", InterconnectManager.classifyEngine("AutoInvTotem", isAnubis = true))
        assertEquals("SCRIPT", InterconnectManager.classifyEngine("MyHelper - Script", isScript = true))
        assertEquals("LIQUIDBOUNCE", InterconnectManager.classifyEngine("KillAura"))
    }

    @Test
    fun `built-in Interconnect families include Anubis, Thunder, and CEV modules`() {
        val crystalFamily = InterconnectManager.getFamily("crystalaura")
        assertNotNull(crystalFamily)
        assertTrue(crystalFamily!!.memberNames.contains("ThunderCrystal"))
        assertTrue(crystalFamily.memberNames.contains("CrystalOptimizer"))

        val totemFamily = InterconnectManager.getFamily("autototem")
        assertNotNull(totemFamily)
        assertTrue(totemFamily!!.memberNames.contains("AutoInvTotem"))
        assertFalse(totemFamily.memberNames.contains("HoverTotem"))

        val shieldFamily = InterconnectManager.getFamily("shieldbreaker")
        assertNotNull(shieldFamily)
        assertTrue(shieldFamily!!.memberNames.contains("ShieldBreaker"))

        val antiTrapFamily = InterconnectManager.getFamily("antitrap")
        assertNotNull(antiTrapFamily)
        assertTrue(antiTrapFamily!!.memberNames.contains("AntiTrap"))
        assertTrue(antiTrapFamily.memberNames.contains("Blocker"))
    }

    @Test
    fun `ConflictResolutionEngine keeps preferred module and disables colliding rivals without disabling Baritone`() {
        val rotConflict = ConflictMonitor.Conflict(
            ConflictMonitor.Resource.ROTATION,
            listOf("Aimbot", "KillAura", "KillAura - Meteor"),
        )

        val defaultPlan = ConflictResolutionEngine.planResolution(rotConflict, keepModule = null)
        assertEquals("Aimbot", defaultPlan.keptModule)
        assertEquals(listOf("KillAura", "KillAura - Meteor"), defaultPlan.modulesToDisable)

        val explicitPlan = ConflictResolutionEngine.planResolution(rotConflict, keepModule = "KillAura - Meteor")
        assertEquals("KillAura - Meteor", explicitPlan.keptModule)
        assertEquals(listOf("Aimbot", "KillAura"), explicitPlan.modulesToDisable)

        val baritoneConflict = ConflictMonitor.Conflict(
            ConflictMonitor.Resource.MOVEMENT,
            listOf("Baritone", "Fly", "Speed"),
        )
        val baritonePlan = ConflictResolutionEngine.planResolution(baritoneConflict, keepModule = null)
        assertEquals("Baritone", baritonePlan.keptModule)
        assertEquals(listOf("Fly", "Speed"), baritonePlan.modulesToDisable)
    }

    @Test
    fun `AutoConfigurator recommends context-appropriate setups across server environments`() {
        val singleplayer = AutoConfigurator.recommend(
            ServerContextSnapshot(isSingleplayer = true),
            conflictCount = 0,
        )
        assertEquals(AutoConfigProfileId.SURVIVAL_HELPER, singleplayer.profileId)

        val officialHardened = AutoConfigurator.recommend(
            ServerContextSnapshot(
                endpointKey = "mc.hypixel.net:25565",
                officialAccount = true,
                hardenedLockActive = true,
                detectedAntiCheat = "Hypixel",
                posture = ServerPosture.HARDENED_ANTICHEAT,
            ),
            conflictCount = 0,
        )
        assertEquals(AutoConfigProfileId.VANILLA_PLUS, officialHardened.profileId)
        assertTrue(officialHardened.honestyNote.isNotBlank())

        val grimServer = AutoConfigurator.recommend(
            ServerContextSnapshot(
                endpointKey = "play.example.net:25565",
                detectedAntiCheat = "GrimAC",
                hardenedLockActive = false,
                protocol = ProtocolSessionSnapshot(isTranslated = true, activeVersionName = "1.20.4", era = ProtocolEra.POST_1_16),
            ),
            conflictCount = 2,
        )
        assertEquals(AutoConfigProfileId.STRICT_PVP, grimServer.profileId)
        assertTrue(grimServer.advisories.any { it.contains("1.20.4") || it.contains("translated", ignoreCase = true) })
        assertTrue(grimServer.advisories.any { it.contains("conflict", ignoreCase = true) })

        val anarchy = AutoConfigurator.recommend(
            ServerContextSnapshot(endpointKey = "2b2t.org:25565", detectedAntiCheat = "Anarchy"),
            conflictCount = 0,
        )
        assertEquals(AutoConfigProfileId.ANARCHY_FULL, anarchy.profileId)
    }

    @Test
    fun `AutoConfigStateHarness apply and undo restores exact prior modules, multiDeploy flags, and rotation smoothing`() {
        val enabled = mutableSetOf("FullBright", "Fly", "Speed")
        val multiDeploy = mutableMapOf("killaura" to true, "autototem" to false)
        var humanRotations = false
        var jitter = 0.0f

        val harness = AutoConfigStateHarness(
            allKnownModules = { setOf("FullBright", "Fly", "Speed", "KillAura", "Velocity", "AutoArmor", "NoFall", "AutoTotem") },
            isModuleEnabled = { it in enabled },
            setModuleEnabled = { name, on -> if (on) enabled.add(name) else enabled.remove(name) },
            listMultiDeployFamilies = { multiDeploy.toMap() },
            setFamilyMultiDeploy = { id, on -> multiDeploy[id] = on },
            getRotationConfig = { humanRotations to jitter },
            setRotationConfig = { smooth, j ->
                humanRotations = smooth
                jitter = j
            },
        )

        val applyResult = harness.apply(AutoConfigProfileId.STRICT_PVP)
        assertTrue(applyResult.applied)
        assertTrue(harness.canUndo)
        assertTrue("KillAura" in enabled)
        assertTrue("Velocity" in enabled)
        assertFalse("Fly" in enabled)
        assertFalse("Speed" in enabled)
        assertEquals(false, multiDeploy["killaura"])
        assertTrue(humanRotations)
        assertTrue(jitter > 0f)

        val undoResult = harness.undo()
        assertTrue(undoResult.restored)
        assertFalse(harness.canUndo)
        assertEquals(setOf("FullBright", "Fly", "Speed"), enabled)
        assertEquals(true, multiDeploy["killaura"])
        assertFalse(humanRotations)
        assertEquals(0.0f, jitter)
    }
}
