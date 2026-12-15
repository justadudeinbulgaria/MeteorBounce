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
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitCompanionMode
import net.ccbluex.liquidbounce.frankenstein.split.SplitLifecycleState
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerTelemetry
import net.ccbluex.liquidbounce.frankenstein.split.SplitRole
import net.ccbluex.liquidbounce.frankenstein.split.SplitStatusSnapshot
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Cosmic Console native HUD card for Split Client telemetry. Hidden in single-window
 * [SplitRole.STANDALONE] play and visible whenever a Primary or Secondary Split session is active.
 */
internal class SplitHudComponent private constructor() : CardHudComponent(
    HudDefaults.SPLIT_CLIENT,
    description = "Shows linked Split Client companion status, vitals, distance, proxy, and OpSec lock.",
) {

    // Obsidian-violet Cosmic Console status outline accents (zero LiquidBounce blue)
    private val linkedOutline = Color4b(168, 85, 247, 200)
    private val warnOutline = Color4b(251, 191, 36, 200)
    private val errorOutline = Color4b(248, 113, 113, 210)

    override val isRelevant: Boolean
        get() = shouldDisplay(SplitClientManager.statusSnapshot())

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val snapshot = SplitClientManager.statusSnapshot()
        if (!shouldDisplay(snapshot)) {
            return false
        }

        val (badge, badgeColor) = statusBadge(snapshot)
        outline = outlineFor(snapshot)

        if (ModuleHud.NativeCards.showTitles) {
            title("Split Client", badge, badgeColor)
        } else {
            row("Split", badge, badgeColor)
        }

        val peer = snapshot.peer
        if (peer != null) {
            val primaryPose = currentPrimaryPose()
            val primaryDim = currentPrimaryDimension()
            for ((label, value, color) in formatPeerRows(peer, primaryPose, primaryDim)) {
                row(label, value, color)
            }
            if (peer.opSecLocked) {
                text("OPSEC LOCK", HudCard.WARN)
            }
        } else {
            val roleTag = if (snapshot.role == SplitRole.SECONDARY) "MAIN" else "ALT"
            row(roleTag, "${snapshot.slotId} · ${snapshot.state.name}", HudCard.VALUE)
            snapshot.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                text(err, HudCard.BAD)
            }
        }

        return true
    }

    private fun statusBadge(snapshot: SplitStatusSnapshot): Pair<String, Int> = when {
        snapshot.peer?.opSecLocked == true -> "OPSEC LOCK" to HudCard.WARN
        snapshot.state == SplitLifecycleState.LINKED -> "Linked" to HudCard.GOOD
        snapshot.state == SplitLifecycleState.SPAWNING -> "Spawning" to HudCard.INFO
        snapshot.state == SplitLifecycleState.HANDSHAKING -> "Handshaking" to HudCard.WARN
        snapshot.state == SplitLifecycleState.DISCONNECTED -> "Disconnected" to HudCard.WARN
        snapshot.state == SplitLifecycleState.ERROR -> "Error" to HudCard.BAD
        else -> "Idle" to HudCard.MUTED
    }

    private fun outlineFor(snapshot: SplitStatusSnapshot): Color4b = when {
        snapshot.state == SplitLifecycleState.ERROR -> errorOutline
        snapshot.peer?.opSecLocked == true ||
            snapshot.state == SplitLifecycleState.HANDSHAKING ||
            snapshot.state == SplitLifecycleState.DISCONNECTED -> warnOutline
        else -> linkedOutline
    }

    companion object {
        val INSTANCE: SplitHudComponent by lazy { SplitHudComponent() }

        /**
         * Returns true only when [SplitClientManager] is actively in [SplitRole.PRIMARY]
         * or [SplitRole.SECONDARY], keeping [SplitRole.STANDALONE] zero-clutter.
         */
        fun shouldDisplay(snapshot: SplitStatusSnapshot): Boolean = snapshot.role != SplitRole.STANDALONE

        /**
         * Formats concise single-line and alert summaries for HUD/CLI/test consumption.
         * Returns an empty list when [SplitStatusSnapshot.role] is [SplitRole.STANDALONE].
         */
        fun formatSummaryLines(
            snapshot: SplitStatusSnapshot,
            primaryPose: Triple<Double, Double, Double>? = currentPrimaryPose(),
            primaryDimension: String? = currentPrimaryDimension(),
        ): List<String> {
            if (!shouldDisplay(snapshot)) {
                return emptyList()
            }
            val lines = ArrayList<String>(3)
            val peer = snapshot.peer
            if (peer != null) {
                val parts = ArrayList<String>(6)
                parts += "[ALT] ${peer.username}"
                peer.health?.let { parts += "❤ ${it.roundToInt()}" }
                peer.hunger?.let { parts += "🍖 $it" }
                formatDistance(primaryPose, primaryDimension, peer)?.let { parts += it }
                parts += companionModeLabel(peer)
                peer.proxySummary?.takeIf { it.isNotBlank() }?.let { parts += it }
                lines += parts.joinToString(" · ")
                if (peer.opSecLocked) {
                    lines += "OPSEC LOCK"
                }
            } else {
                val roleTag = if (snapshot.role == SplitRole.SECONDARY) "[MAIN]" else "[ALT]"
                lines += "$roleTag ${snapshot.state.name} · ${snapshot.slotId}"
            }
            snapshot.lastError?.takeIf { it.isNotBlank() }?.let { lines += it }
            return lines
        }

        /**
         * Builds the `(label, value, color)` rows rendered inside the HUD card for a linked peer,
         * keeping username/mode on Row 1 and vitals/distance on Row 2 so neither overflows `innerWidth`.
         */
        fun formatPeerRows(
            peer: SplitPeerTelemetry,
            primaryPose: Triple<Double, Double, Double>? = currentPrimaryPose(),
            primaryDimension: String? = currentPrimaryDimension(),
        ): List<Triple<String, String, Int>> = buildList {
            add(Triple(peer.username, companionModeLabel(peer), peerModeColor(peer)))
            val vitalsParts = ArrayList<String>(2)
            peer.health?.let { vitalsParts += "❤${it.roundToInt()}" }
            peer.hunger?.let { vitalsParts += "🍖$it" }
            val vitalsText = vitalsParts.joinToString(" · ")
            val distanceText = formatDistance(primaryPose, primaryDimension, peer)
            if (vitalsText.isNotEmpty() || distanceText != null) {
                add(Triple(vitalsText.ifEmpty { "Distance" }, distanceText ?: "--", HudCard.VALUE))
            }
            peer.proxySummary?.takeIf { it.isNotBlank() }?.let { proxy ->
                add(Triple("Proxy", proxy, HudCard.INFO))
            }
        }

        private fun peerModeColor(peer: SplitPeerTelemetry): Int = when {
            peer.opSecLocked -> HudCard.WARN
            peer.companionMode == SplitCompanionMode.FOLLOW_MAIN -> HudCard.GOOD
            peer.companionMode == SplitCompanionMode.HOLD_POSITION -> HudCard.INFO
            peer.companionMode == SplitCompanionMode.CUSTOM_TASK -> HudCard.INFO
            else -> HudCard.VALUE
        }

        private fun companionModeLabel(peer: SplitPeerTelemetry): String = when (peer.companionMode) {
            SplitCompanionMode.FOLLOW_MAIN -> "FOLLOW"
            SplitCompanionMode.HOLD_POSITION -> "HOLD"
            SplitCompanionMode.CUSTOM_TASK ->
                peer.activeTaskLabel?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT) ?: "TASK"
            SplitCompanionMode.IDLE -> "IDLE"
        }

        private fun formatDistance(
            primaryPose: Triple<Double, Double, Double>?,
            primaryDimension: String?,
            peer: SplitPeerTelemetry,
        ): String? {
            if (primaryPose == null || peer.x == null || peer.y == null || peer.z == null) {
                return null
            }
            if (primaryDimension != null && peer.dimension != null && primaryDimension != peer.dimension) {
                return null
            }
            val dx = peer.x - primaryPose.first
            val dy = peer.y - primaryPose.second
            val dz = peer.z - primaryPose.third
            val dist = sqrt(dx * dx + dy * dy + dz * dz).roundToInt()
            return "${dist}m"
        }

        private fun currentPrimaryPose(): Triple<Double, Double, Double>? {
            val player = NullableBypass.mc()?.player ?: return null
            return Triple(player.x, player.y, player.z)
        }

        private fun currentPrimaryDimension(): String? =
            NullableBypass.mc()?.level?.dimension()?.identifier()?.toString()
    }
}
