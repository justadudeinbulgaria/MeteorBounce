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

@file:Suppress("CognitiveComplexMethod", "TooManyFunctions", "LongMethod")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.fastutil.mapToArray
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleSwordBlock.hideShieldSlot
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleSwordBlock.shouldHideOffhand
import net.ccbluex.liquidbounce.features.module.modules.misc.nameprotect.ModuleNameProtect
import net.ccbluex.liquidbounce.features.module.modules.misc.nameprotect.sanitizeForeignInput
import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinHudAccessor
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.armorItems
import net.ccbluex.liquidbounce.utils.entity.getActualHealth
import net.ccbluex.liquidbounce.utils.entity.hasHealthScoreboard
import net.ccbluex.liquidbounce.utils.entity.netherPosition
import net.ccbluex.liquidbounce.utils.entity.ping
import net.ccbluex.liquidbounce.utils.entity.useItem
import net.ccbluex.liquidbounce.utils.inventory.EnderChestInventoryTracker
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.numbers.NumberFormat
import net.minecraft.network.chat.numbers.StyledFormat
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.entity.player.Input
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerScoreEntry
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Scoreboard
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

// GET /api/v1/client/player
private fun Route.getPlayerData() = get {
    val playerData = mc.player?.let(PlayerData::fromPlayer)
    if (playerData != null) {
        call.respond(playerData)
    } else {
        call.respond(io.ktor.http.HttpStatusCode.NoContent)
    }
}

// GET /api/v1/client/player/inventory
private fun Route.getPlayerInventory() = get("/inventory") {
    val playerInventoryData = mc.player?.let(PlayerInventoryData::fromPlayer)
    if (playerInventoryData != null) {
        call.respond(playerInventoryData)
    } else {
        call.respond(io.ktor.http.HttpStatusCode.NoContent)
    }
}

// GET /api/v1/client/crosshair
private fun Route.getCrosshairData() = get("/crosshair") {
    val crosshairData = mc.hitResult
    if (crosshairData != null) {
        call.respond(crosshairData)
    } else {
        call.respond(io.ktor.http.HttpStatusCode.NoContent)
    }
}

// POST /api/v1/client/player/position
private data class SetPositionRequest(
    val x: Double,
    val y: Double,
    val z: Double,
    val onGround: Boolean? = true,
    val teleport: Boolean? = false
)

private fun Route.postPlayerPosition() = post("/position") {
    val req = call.receive<SetPositionRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        if (req.teleport == true) {
            player.connection.sendCommand("tp ${req.x} ${req.y} ${req.z}")
        }
        player.setPos(req.x, req.y, req.z)
        player.connection.send(
            ServerboundMovePlayerPacket.PosRot(
                req.x, req.y, req.z,
                player.yRot, player.xRot,
                req.onGround ?: player.onGround(),
                false
            )
        )
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/rotation
private data class SetRotationRequest(val yaw: Float, val pitch: Float)

private fun Route.postPlayerRotation() = post("/rotation") {
    val req = call.receive<SetRotationRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        player.yRot = req.yaw
        player.xRot = req.pitch
        player.yHeadRot = req.yaw
        player.yBodyRot = req.yaw
        player.connection.send(
            ServerboundMovePlayerPacket.Rot(
                req.yaw, req.pitch, player.onGround(), false
            )
        )
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/lookAt
private data class LookAtRequest(
    val x: Double? = null,
    val y: Double? = null,
    val z: Double? = null,
    val entityId: Int? = null
)

private fun Route.postPlayerLookAt() = post("/lookAt") {
    val req = call.receive<LookAtRequest>()
    var targetX = req.x
    var targetY = req.y
    var targetZ = req.z

    if (req.entityId != null) {
        val entity = mc.level?.getEntity(req.entityId) ?: call.badRequest("Entity ${req.entityId} not found")
        targetX = entity.x
        targetY = entity.eyeY
        targetZ = entity.z
    }

    if (targetX == null || targetY == null || targetZ == null) {
        call.badRequest("Must specify either (x, y, z) or entityId")
    }

    val rotation = withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        val diffX = targetX - player.x
        val diffY = targetY - player.eyeY
        val diffZ = targetZ - player.z
        val diffXZ = sqrt(diffX * diffX + diffZ * diffZ)

        val yaw = (Math.toDegrees(atan2(diffZ, diffX)) - 90.0).toFloat()
        val pitch = (-Math.toDegrees(atan2(diffY, diffXZ))).toFloat()

        player.yRot = yaw
        player.xRot = pitch
        player.yHeadRot = yaw
        player.yBodyRot = yaw
        player.connection.send(
            ServerboundMovePlayerPacket.Rot(yaw, pitch, player.onGround(), false)
        )
        Rotation(yaw, pitch)
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("yaw", rotation.yRot)
        addProperty("pitch", rotation.xRot)
    })
}

// POST /api/v1/client/player/motion
private data class SetMotionRequest(val x: Double, val y: Double, val z: Double)

private fun Route.postPlayerMotion() = post("/motion") {
    val req = call.receive<SetMotionRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        val x = if (req.x.isFinite()) req.x else 0.0
        val y = if (req.y.isFinite()) req.y else 0.0
        val z = if (req.z.isFinite()) req.z else 0.0
        player.setDeltaMovement(x, y, z)
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/input
private data class SetInputRequest(
    val forward: Boolean? = false,
    val backward: Boolean? = false,
    val left: Boolean? = false,
    val right: Boolean? = false,
    val jump: Boolean? = false,
    val sneak: Boolean? = false,
    val sprint: Boolean? = false
)

private fun Route.postPlayerInput() = post("/input") {
    val req = call.receive<SetInputRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        player.input.keyPresses = Input(
            req.forward ?: false,
            req.backward ?: false,
            req.left ?: false,
            req.right ?: false,
            req.jump ?: false,
            req.sneak ?: false,
            req.sprint ?: false
        )
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/action
private data class PlayerActionRequest(val action: String)

private fun Route.postPlayerAction() = post("/action") {
    val req = call.receive<PlayerActionRequest>()
    val actionName = req.action.uppercase(Locale.ENGLISH)

    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        val gameMode = mc.gameMode ?: call.forbidden("Not in world")

        when (actionName) {
            "JUMP" -> player.jumpFromGround()
            "SWING_MAIN", "SWING" -> player.swing(InteractionHand.MAIN_HAND)
            "SWING_OFF" -> player.swing(InteractionHand.OFF_HAND)
            "USE_ITEM", "USE" -> useItem(InteractionHand.MAIN_HAND)
            "STOP_USING" -> {
                player.stopUsingItem()
                gameMode.releaseUsingItem(player)
            }
            "ATTACK" -> {
                val hit = mc.hitResult
                if (hit != null && hit.type == net.minecraft.world.phys.HitResult.Type.ENTITY) {
                    val entityHit = hit as net.minecraft.world.phys.EntityHitResult
                    gameMode.attack(player, entityHit.entity)
                }
                player.swing(InteractionHand.MAIN_HAND)
            }
            "DROP" -> player.drop(false)
            "DROP_STACK" -> player.drop(true)
            "SWAP_HANDS" -> player.connection.send(
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ZERO,
                    Direction.DOWN
                )
            )
            "OPEN_INVENTORY" -> mc.gui.setScreen(InventoryScreen(player))
            // The game menu, as Escape opens it (it pauses a singleplayer game)
            "PAUSE" -> mc.pauseGame(false)
            "CLOSE_SCREEN" -> mc.gui.setScreen(null)
            "RESPAWN" -> player.respawn()
            else -> call.badRequest("Unknown player action: $actionName")
        }
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("action", actionName)
    })
}

// POST /api/v1/client/player/chat
private data class PlayerChatRequest(val message: String)

private fun Route.postPlayerChat() = post("/chat") {
    val req = call.receive<PlayerChatRequest>()
    val msg = req.message.trim()
    if (msg.isEmpty()) {
        call.badRequest("Empty message")
    }

    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        if (msg.startsWith(".")) {
            CommandManager.execute(msg.substring(1))
        } else if (msg.startsWith("/")) {
            player.connection.sendCommand(msg.substring(1))
        } else {
            player.connection.sendChat(msg)
        }
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("message", msg)
    })
}

// POST /api/v1/client/player/gamemode
private data class SetGameModeRequest(val gamemode: String)

private fun Route.postPlayerGameMode() = post("/gamemode") {
    val req = call.receive<SetGameModeRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        player.connection.sendCommand("gamemode ${req.gamemode.lowercase(Locale.ENGLISH)}")
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/abilities
private data class SetAbilitiesRequest(
    val flying: Boolean? = null,
    val flySpeed: Float? = null,
    val walkSpeed: Float? = null,
    val invulnerable: Boolean? = null,
    val instabuild: Boolean? = null,
    val mayfly: Boolean? = null
)

private fun Route.postPlayerAbilities() = post("/abilities") {
    val req = call.receive<SetAbilitiesRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        req.flying?.let { player.abilities.flying = it }
        req.mayfly?.let { player.abilities.mayfly = it }
        req.invulnerable?.let { player.abilities.invulnerable = it }
        req.instabuild?.let { player.abilities.instabuild = it }
        req.flySpeed?.let { player.abilities.flyingSpeed = it }
        req.walkSpeed?.let { player.abilities.walkingSpeed = it }
        player.connection.send(ServerboundPlayerAbilitiesPacket(player.abilities))
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/inventory/select
private data class SelectSlotRequest(val slot: Int)

private fun Route.postSelectSlot() = post("/inventory/select") {
    val req = call.receive<SelectSlotRequest>()
    if (req.slot !in 0..8) {
        call.badRequest("Hotbar slot must be between 0 and 8")
    }
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        player.inventory.selectedSlot = req.slot
        player.connection.send(ServerboundSetCarriedItemPacket(req.slot))
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/inventory/click
private data class ClickSlotRequest(
    val slotId: Int,
    val button: Int? = 0,
    val action: String? = "PICKUP",
    val containerId: Int? = 0
)

private fun Route.postClickSlot() = post("/inventory/click") {
    val req = call.receive<ClickSlotRequest>()
    val actionType = try {
        ContainerInput.valueOf((req.action ?: "PICKUP").uppercase(Locale.ENGLISH))
    } catch (_: IllegalArgumentException) {
        call.badRequest("Invalid action type: ${req.action}")
    }

    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        val gameMode = mc.gameMode ?: call.forbidden("Not in world")
        gameMode.handleContainerInput(
            req.containerId ?: 0,
            req.slotId,
            req.button ?: 0,
            actionType,
            player
        )
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/player/inventory/swap
private data class SwapSlotsRequest(val fromSlot: Int, val toSlot: Int)

private fun Route.postSwapSlots() = post("/inventory/swap") {
    val req = call.receive<SwapSlotsRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("Not in world")
        val gameMode = mc.gameMode ?: call.forbidden("Not in world")
        gameMode.handleContainerInput(
            0,
            req.fromSlot,
            req.toSlot,
            ContainerInput.SWAP,
            player
        )
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

@JvmRecord
data class PlayerData(
    val username: String,
    val uuid: String,
    val dimension: Identifier,
    val position: Vec3,
    val netherPosition: Vec3,
    val blockPosition: BlockPos,
    val velocity: Vec3,
    val selectedSlot: Int,
    val gameMode: GameType = GameType.DEFAULT_MODE,
    val health: Float,
    val actualHealth: Float,
    val maxHealth: Float,
    val absorption: Float,
    val yaw: Float,
    val pitch: Float,
    val armor: Int,
    val food: Int,
    val air: Int,
    val maxAir: Int,
    val experienceLevel: Int,
    val experienceProgress: Float,
    val ping: Int,
    val effects: List<MobEffectInstance>,
    val mainHandStack: ItemStack,
    val offHandStack: ItemStack,
    val armorItems: List<ItemStack> = emptyList(),
    val scoreboard: ScoreboardData? = null,
) {

    companion object {

        @JvmStatic
        fun fromPlayer(player: Player) = PlayerData(
            ModuleNameProtect.replace(player.scoreboardName),
            player.stringUUID,
            player.level().dimension().identifier(),
            player.position(),
            player.netherPosition,
            player.blockPosition(),
            player.deltaMovement,
            player.inventory.selectedSlot,
            player.gameMode() ?: GameType.DEFAULT_MODE,
            player.health.fixNaN(),
            player.getActualHealth().fixNaN(),
            player.maxHealth.fixNaN(),
            if (player.hasHealthScoreboard()) 0f else player.absorptionAmount.fixNaN(),
            player.yRot.fixNaN(),
            player.xRot.fixNaN(),
            player.armorValue.coerceAtMost(20),
            min(player.foodData.foodLevel, 20),
            player.airSupply,
            player.maxAirSupply,
            player.experienceLevel,
            player.experienceProgress.fixNaN(),
            player.ping,
            player.activeEffects.toList(),
            player.mainHandItem,
            if (player == mc.player && shouldHideOffhand() && hideShieldSlot) ItemStack.EMPTY else player.offhandItem,
            player.armorItems.toList(),
            ScoreboardData.fromScoreboard(
                player.level().scoreboard
            )
        )
    }

}

@JvmRecord
data class PlayerInventoryData(
    val armor: List<ItemStack>,
    val main: List<ItemStack>,
    val crafting: List<ItemStack>,
    val enderChest: List<ItemStack>,
) {

    companion object {
        @JvmStatic
        fun fromPlayer(player: Player) = PlayerInventoryData(
            armor = player.armorItems.map(ItemStack::copy),
            main = player.inventory.nonEquipmentItems.map(ItemStack::copy),
            crafting = player.inventoryMenu.craftSlots.items.map(ItemStack::copy),
            enderChest = EnderChestInventoryTracker.stacks,
        )
    }

}

@JvmRecord
data class ScoreboardData(val header: Component, val entries: List<SidebarEntry?>) {

    @JvmRecord
    data class SidebarEntry(val name: Component, val score: Component)

    companion {

        /**
         * Creates a [ScoreboardData] from the players's scoreboard
         *
         * Taken from the Minecraft source code
         *
         * @see net.minecraft.client.gui.Hud.extractScoreboardSidebar
         * @see net.minecraft.client.gui.Hud.displayScoreboardSidebar
         */
        fun fromScoreboard(scoreboard: Scoreboard?): ScoreboardData? {
            scoreboard ?: return null

            val team = mc.player?.let { player ->
                scoreboard.getPlayersTeam(player.scoreboardName)
            }

            val objective = team?.color?.orElse(null)?.displaySlot()?.let(scoreboard::getDisplayObjective)
                ?: scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
                ?: return null

            val objectiveScoreboard: Scoreboard = objective.scoreboard
            val numberFormat: NumberFormat = objective.numberFormatOrDefault(StyledFormat.SIDEBAR_DEFAULT)

            val sidebarEntries = objectiveScoreboard.listPlayerScores(objective)
                .filter { score: PlayerScoreEntry -> !score.isHidden }
                .sortedWith(MixinHudAccessor.getScoreboardEntryComparator())
                .take(15)
                .mapToArray { scoreboardEntry: PlayerScoreEntry ->
                    val team = objectiveScoreboard.getPlayersTeam(scoreboardEntry.owner())
                    val entryName = scoreboardEntry.ownerName()
                    val entryWithDecoration: Component = PlayerTeam.formatNameForTeam(team, entryName)
                    val entryValue: Component = scoreboardEntry.formatValue(numberFormat)

                    SidebarEntry(entryWithDecoration.sanitizeForeignInput(), entryValue.sanitizeForeignInput())
                }.asList()

            return ScoreboardData(objective.displayName.sanitizeForeignInput(), sidebarEntries)
        }
    }

}

/**
 * GSON is not happy with NaN values, so we fix them to be 0.
 */
private fun Float.fixNaN() = if (isNaN()) 0f else this

internal fun Route.playerRoutes() {
    route("/player") {
        getPlayerData()
        getPlayerInventory()
        postPlayerPosition()
        postPlayerRotation()
        postPlayerLookAt()
        postPlayerMotion()
        postPlayerInput()
        postPlayerAction()
        postPlayerChat()
        postPlayerGameMode()
        postPlayerAbilities()
        postSelectSlot()
        postClickSlot()
        postSwapSlots()
    }
    getCrosshairData()
}
