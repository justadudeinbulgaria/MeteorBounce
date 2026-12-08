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
package net.ccbluex.liquidbounce.features.spoofer

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.handler
import net.minecraft.network.Connection
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket.Action.ACCEPTED
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket.Action.DECLINED
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket.Action.DOWNLOADED
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket.Action.FAILED_DOWNLOAD
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED
import java.net.URL

/**
 * ResourcePack Spoof
 *
 * Prevents servers from forcing you to download their resource pack during both
 * Configuration and Play protocol phases.
 */
object SpooferResourcePack : ToggleableValueGroup(name = "ResourceSpoofer", enabled = false) {

    /**
     * Mirrors MC 26.2 `ClientCommonPacketListenerImpl.parseResourcePackUrl`: validates URL syntax
     * and enforces strictly `http` or `https` schemes so probe servers sending invalid URLs receive
     * vanilla's `INVALID_URL` response instead of a spoofed `ACCEPTED`.
     */
    fun isValidResourcePackUrl(rawUrl: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val protocol = URL(rawUrl).protocol
        protocol == "http" || protocol == "https"
    }.getOrDefault(false)

    /**
     * Spoofs a realistic `ACCEPTED -> DOWNLOADED -> SUCCESSFULLY_LOADED` resource pack
     * lifecycle directly over [connection] (works in both Configuration and Play phases).
     *
     * Returns `false` if [packet]'s URL is malformed or non-HTTP(S), allowing vanilla handling
     * to reply with `INVALID_URL`.
     */
    fun spoof(connection: Connection, packet: ClientboundResourcePackPushPacket): Boolean {
        if (!isValidResourcePackUrl(packet.url)) return false
        val id = packet.id
        connection.send(ServerboundResourcePackPacket(id, ACCEPTED))
        connection.send(ServerboundResourcePackPacket(id, DOWNLOADED))
        connection.send(ServerboundResourcePackPacket(id, SUCCESSFULLY_LOADED))
        return true
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val packet = event.packet
        if (packet is ServerboundResourcePackPacket &&
            (packet.action == DECLINED || packet.action == FAILED_DOWNLOAD)
        ) {
            event.cancelEvent()
        }
    }

}
