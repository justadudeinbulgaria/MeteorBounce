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

package net.ccbluex.liquidbounce.frankenstein.smart

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.integration.interop.mcp.McpInteropServer
import net.ccbluex.liquidbounce.integration.interop.mcp.McpPerceptionTools
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartContextSnapshotTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @AfterEach
    fun resetMcp() {
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `EMPTY snapshot exposes safe defaults and SmartContext delegates cleanly`() {
        val empty = SmartContextSnapshot.EMPTY
        assertFalse(empty.inWorld)
        assertEquals(SmartContext.Activity.IDLE, empty.activity)
        assertEquals(SmartContext.Danger.NONE, empty.danger)
        assertTrue(empty.dangerReasons.isEmpty())
        assertNull(empty.nearestCreeperFuseDist)
        assertNull(empty.nearestCreeperPos)
        assertNull(empty.nearestArmedExplosiveDist)
        assertNull(empty.nearestExplosivePos)
        assertFalse(empty.predictedLethal)

        assertEquals(SmartContext.snapshot.activity, SmartContext.activity)
        assertEquals(SmartContext.snapshot.danger, SmartContext.danger)
        assertEquals(SmartContext.snapshot.dangerReasons, SmartContext.dangerReasons)
        assertEquals(SmartContext.snapshot.nearbyHostilePlayers, SmartContext.nearbyThreats)
        assertEquals(SmartContext.activity == SmartContext.Activity.COMBAT, SmartContext.inCombat)
        assertFalse(SmartContext.inCombat)
    }

    @Test
    fun `creative spectator dead and out of world modes always yield Danger NONE`() {
        val extremeVitals = SmartVitalsInput(
            inWorld = true,
            creativeOrSpectator = true,
            health = 1f,
            foodLevel = 0,
            airSupply = 0,
            isUnderWater = true,
            isInLava = true,
            isOnFire = true,
            isInWall = true,
            freezingFraction = 1f,
            hasPoison = true,
            hasWither = true,
            fallHeight = 40,
            fallVoidImminent = true,
            elytraDurabilityRemaining = 1,
        )
        val extremeThreats = SmartThreatsInput(
            inCombat = true,
            nearbyHostilePlayers = 4,
            nearestCreeperFuseDist = 1.5,
            nearestArmedExplosiveDist = 1.0,
            predictedLethal = true,
            predictedDamage = 80.0,
            predictedReasons = listOf("End crystal 1.0 m: 80.0"),
        )
        assertEquals(SmartDangerEvaluation(SmartContext.Danger.NONE, emptyList()), evaluateSmartDanger(extremeVitals, extremeThreats))

        val deadEval = evaluateSmartDanger(
            SmartVitalsInput(inWorld = true, isDeadOrDying = true, health = 0f, isInLava = true),
            extremeThreats,
        )
        assertEquals(SmartDangerEvaluation(SmartContext.Danger.NONE, emptyList()), deadEval)

        val outOfWorldEval = evaluateSmartDanger(
            SmartVitalsInput(inWorld = false, health = 2f, isInLava = true),
            SmartThreatsInput(predictedLethal = true, predictedDamage = 50.0),
        )
        assertEquals(SmartDangerEvaluation(SmartContext.Danger.NONE, emptyList()), outOfWorldEval)
    }

    @Test
    fun `health absorption poison and wither classify NONE ELEVATED and CRITICAL`() {
        val safe = evaluateSmartDanger(SmartVitalsInput(health = 10f, absorption = 4f), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, safe.danger)

        val elevated = evaluateSmartDanger(SmartVitalsInput(health = 12f, absorption = 0f), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, elevated.danger)
        assertTrue(elevated.reasons.any { "health below 12" in it })

        val critical = evaluateSmartDanger(SmartVitalsInput(health = 4f, absorption = 2f), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, critical.danger)
        assertTrue(critical.reasons.any { "low health" in it })

        val poisonHighHp = evaluateSmartDanger(SmartVitalsInput(health = 16f, hasPoison = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, poisonHighHp.danger)

        val poisonLowHp = evaluateSmartDanger(SmartVitalsInput(health = 10f, hasPoison = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, poisonLowHp.danger)
        assertTrue(poisonLowHp.reasons.any { it == "poison" })

        val witherLowHp = evaluateSmartDanger(SmartVitalsInput(health = 8f, hasWither = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, witherLowHp.danger)
        assertTrue(witherLowHp.reasons.any { it == "wither" })
    }

    @Test
    fun `starvation drowning suffocation and freezing escalate danger`() {
        val lowFood = evaluateSmartDanger(SmartVitalsInput(foodLevel = 6), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, lowFood.danger)
        assertTrue(lowFood.reasons.any { "low food" in it })

        val starving = evaluateSmartDanger(SmartVitalsInput(foodLevel = 0), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, starving.danger)
        assertTrue(starving.reasons.any { "starving" in it })

        val dryLowAir = evaluateSmartDanger(SmartVitalsInput(isUnderWater = false, airSupply = 20), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, dryLowAir.danger)

        val lowAir = evaluateSmartDanger(SmartVitalsInput(isUnderWater = true, airSupply = 100), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, lowAir.danger)
        assertTrue(lowAir.reasons.any { "low air" in it })

        val drowning = evaluateSmartDanger(SmartVitalsInput(isUnderWater = true, airSupply = 60), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, drowning.danger)
        assertTrue(drowning.reasons.any { "drowning" in it })

        val suffocating = evaluateSmartDanger(SmartVitalsInput(isInWall = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, suffocating.danger)
        assertTrue(suffocating.reasons.any { "suffocating" in it })

        val cold = evaluateSmartDanger(SmartVitalsInput(freezingFraction = 0.3f), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, cold.danger)

        val freezing = evaluateSmartDanger(SmartVitalsInput(freezingFraction = 0.8f), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, freezing.danger)
        assertTrue(freezing.reasons.any { "freezing" in it })
    }

    @Test
    fun `lava fire and fire resistance classify danger accurately`() {
        val lava = evaluateSmartDanger(SmartVitalsInput(isInLava = true, hasFireResistance = false), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, lava.danger)
        assertTrue(lava.reasons.any { "in lava" in it })

        val lavaFireRes = evaluateSmartDanger(
            SmartVitalsInput(isInLava = true, hasFireResistance = true),
            SmartThreatsInput(),
        )
        assertEquals(SmartContext.Danger.ELEVATED, lavaFireRes.danger)

        val fire = evaluateSmartDanger(SmartVitalsInput(isOnFire = true, hasFireResistance = false), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, fire.danger)
        assertTrue(fire.reasons.any { "on fire" in it })

        val fireRes = evaluateSmartDanger(SmartVitalsInput(isOnFire = true, hasFireResistance = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, fireRes.danger)
    }

    @Test
    fun `falls void and elytra durability classify danger accurately`() {
        val highFall = evaluateSmartDanger(SmartVitalsInput(fallHeight = 7), SmartThreatsInput())
        assertEquals(SmartContext.Danger.ELEVATED, highFall.danger)

        val lethalFall = evaluateSmartDanger(SmartVitalsInput(fallHeight = 12), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, lethalFall.danger)

        val lowHpFall = evaluateSmartDanger(SmartVitalsInput(health = 4f, fallHeight = 7), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, lowHpFall.danger)
        assertTrue(lowHpFall.reasons.any { "lethal fall" in it })

        val waterFall = evaluateSmartDanger(SmartVitalsInput(fallHeight = 25, waterBelow = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, waterFall.danger)

        val glidingFall = evaluateSmartDanger(SmartVitalsInput(fallHeight = 25, isFallFlying = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.NONE, glidingFall.danger)

        val voidFall = evaluateSmartDanger(SmartVitalsInput(fallVoidImminent = true), SmartThreatsInput())
        assertEquals(SmartContext.Danger.CRITICAL, voidFall.danger)
        assertTrue(voidFall.reasons.any { "void" in it })

        val groundedLowElytra = evaluateSmartDanger(
            SmartVitalsInput(isFallFlying = false, elytraDurabilityRemaining = 3),
            SmartThreatsInput(),
        )
        assertEquals(SmartContext.Danger.NONE, groundedLowElytra.danger)

        val flyingLowElytra = evaluateSmartDanger(
            SmartVitalsInput(isFallFlying = true, elytraDurabilityRemaining = 18),
            SmartThreatsInput(),
        )
        assertEquals(SmartContext.Danger.ELEVATED, flyingLowElytra.danger)

        val flyingCriticalElytra = evaluateSmartDanger(
            SmartVitalsInput(isFallFlying = true, elytraDurabilityRemaining = 4),
            SmartThreatsInput(),
        )
        assertEquals(SmartContext.Danger.CRITICAL, flyingCriticalElytra.danger)
    }

    @Test
    fun `fusing creeper armed explosive predicted lethal and combat players escalate danger`() {
        val farCreeper = evaluateSmartDanger(SmartVitalsInput(), SmartThreatsInput(nearestCreeperFuseDist = 7.0))
        assertEquals(SmartContext.Danger.ELEVATED, farCreeper.danger)

        val closeCreeper = evaluateSmartDanger(SmartVitalsInput(), SmartThreatsInput(nearestCreeperFuseDist = 4.5))
        assertEquals(SmartContext.Danger.CRITICAL, closeCreeper.danger)
        assertTrue(closeCreeper.reasons.any { "fusing creeper" in it })

        val farExplosive = evaluateSmartDanger(SmartVitalsInput(), SmartThreatsInput(nearestArmedExplosiveDist = 8.5))
        assertEquals(SmartContext.Danger.ELEVATED, farExplosive.danger)
        assertTrue(farExplosive.reasons.any { "armed explosive nearby" in it })

        val closeExplosive = evaluateSmartDanger(SmartVitalsInput(), SmartThreatsInput(nearestArmedExplosiveDist = 5.0))
        assertEquals(SmartContext.Danger.CRITICAL, closeExplosive.danger)
        assertTrue(closeExplosive.reasons.any { "armed explosive" in it })

        val lethal = evaluateSmartDanger(
            SmartVitalsInput(),
            SmartThreatsInput(predictedLethal = true, predictedDamage = 24.5),
        )
        assertEquals(SmartContext.Danger.CRITICAL, lethal.danger)
        assertTrue(lethal.reasons.any { "predicted lethal" in it })

        val combatPlayers = evaluateSmartDanger(
            SmartVitalsInput(),
            SmartThreatsInput(inCombat = true, nearbyHostilePlayers = 2),
        )
        assertEquals(SmartContext.Danger.ELEVATED, combatPlayers.danger)
        assertTrue(combatPlayers.reasons.any { "2 player(s) nearby" in it })
    }

    @Test
    fun `getSmartStatus MCP tool is unlocked under OBSERVE and responds cleanly to tools call`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("observe")

        val listOut = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        assertEquals(200, listOut.statusCode)
        val tools = JsonParser.parseString(requireNotNull(listOut.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        val smartStatusDesc = tools.firstOrNull { it.asJsonObject.get("name").asString == "getSmartStatus" }
            ?.asJsonObject?.get("description")?.asString
        assertNotNull(smartStatusDesc, "getSmartStatus must be registered in MCP tools/list")
        assertFalse(smartStatusDesc.contains("[LOCKED"), "getSmartStatus must be unlocked under OBSERVE")

        val callOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"getSmartStatus","arguments":{}}}""",
        )
        assertEquals(200, callOut.statusCode)
        val result = JsonParser.parseString(requireNotNull(callOut.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        assertFalse(result.get("isError").asBoolean)
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        val json = JsonParser.parseString(text).asJsonObject
        assertTrue(json.has("automation"))
        assertTrue(json.has("context"))
        assertTrue(json.has("survival"))
        assertTrue(json.has("resourceLeases"))
        assertTrue(json.has("tungstenSafeguard"))

        val direct = McpPerceptionTools.readSmartStatus()
        assertTrue(direct["automation"] is Map<*, *>)
        assertTrue(direct["tungstenSafeguard"] is Map<*, *>)
    }
}
