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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * Port of Anubis `PlayerDetectionModule` — alerts locally (chat and/or notification toast)
 * when non-whitelisted players enter [Range], with optional local module toggling and
 * disconnect. Zero outbound HTTP/webhooks and zero panic-pay command execution.
 */
object ModulePlayerDetection : ClientModule(
    name = "PlayerDetection",
    category = ModuleCategories.MISC,
), AnubisModule {

    enum class NotificationMode(override val tag: String) : Tagged {
        BOTH("Both"),
        CHAT("Chat"),
        NOTIFICATION("Notification"),
    }

    private const val FREECAM_DUMMY_NAME = "freecamera"

    private val range by float("Range", 128.0f, 16.0f..256.0f, "blocks")
    private val whitelist by text("Whitelist", "")
    private val ignoreFriends by boolean("IgnoreFriends", true)
    private val notificationMode by enumChoice("NotificationMode", NotificationMode.BOTH)
    private val disconnect by boolean("Disconnect", false)
    private val toggleOnDetect by boolean("ToggleOnDetect", false)
    private val modulesToToggle by text("ModulesToToggle", "")

    private val detectedPlayers = LinkedHashSet<String>()
    private var lastLevel: ClientLevel? = null

    override fun onEnabled() {
        resetState()
    }

    override fun onDisabled() {
        resetState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentPlayer = mc.player
        val currentWorld = mc.level
        if (currentPlayer == null || currentWorld == null) {
            resetState()
            return@handler
        }

        if (currentWorld !== lastLevel) {
            detectedPlayers.clear()
            lastLevel = currentWorld
        }

        val whitelistSet = parseCsvList(whitelist).mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val maxRange = range.toDouble()
        val selfUuid = currentPlayer.uuid
        val selfName = currentPlayer.gameProfile.name
        val current = LinkedHashSet<String>()

        for (candidate in currentWorld.players()) {
            val candidateName = candidate.gameProfile.name.ifBlank { candidate.name.string }
            val isSelf = candidate === currentPlayer ||
                candidate.uuid == selfUuid ||
                candidateName == selfName
            val inRange = currentPlayer.distanceTo(candidate) <= maxRange
            if (!inRange) continue

            val shouldDetect = shouldDetectPlayer(
                candidateName = candidateName,
                isSelf = isSelf,
                whitelist = whitelistSet,
                ignoreFriends = ignoreFriends,
                isFriend = FriendManager.isFriend(candidate),
            )
            if (shouldDetect) {
                current.add(candidateName)
            }
        }

        val newlyDetected = findNewlyDetectedPlayers(detectedPlayers, current)
        detectedPlayers.clear()
        detectedPlayers.addAll(current)
        if (newlyDetected.isNotEmpty()) {
            handleDetection(newlyDetected)
        }
    }

    private fun handleDetection(players: List<String>) {
        val summary = players.joinToString(", ")

        when (notificationMode) {
            NotificationMode.CHAT -> chat("Detected player(s): $summary", this)
            NotificationMode.NOTIFICATION -> notification(
                "PlayerDetection",
                "Detected: $summary",
                NotificationEvent.Severity.INFO,
            )
            NotificationMode.BOTH -> {
                chat("Detected player(s): $summary", this)
                notification("PlayerDetection", "Detected: $summary", NotificationEvent.Severity.INFO)
            }
        }

        for (targetName in parseCsvList(modulesToToggle)) {
            val targetModule = ModuleManager[targetName]
            if (targetModule != null && targetModule !== this) {
                targetModule.enabled = !targetModule.enabled
            }
        }

        if (toggleOnDetect) {
            enabled = false
        }

        if (disconnect) {
            val reason = "PlayerDetection: $summary"
            mc.connection?.connection?.disconnect(Component.literal(reason))
        }
    }

    private fun resetState() {
        detectedPlayers.clear()
        lastLevel = null
    }

    fun findNewlyDetectedPlayers(previous: Set<String>, current: Set<String>): List<String> =
        current.filterNotTo(ArrayList()) { it in previous }

    fun parseCsvList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun shouldDetectPlayer(
        candidateName: String,
        isSelf: Boolean,
        whitelist: Set<String>,
        ignoreFriends: Boolean,
        isFriend: Boolean,
    ): Boolean {
        val normalized = candidateName.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || isSelf || normalized == FREECAM_DUMMY_NAME) {
            return false
        }
        if (normalized in whitelist) {
            return false
        }
        if (ignoreFriends && isFriend) {
            return false
        }
        return true
    }
}
