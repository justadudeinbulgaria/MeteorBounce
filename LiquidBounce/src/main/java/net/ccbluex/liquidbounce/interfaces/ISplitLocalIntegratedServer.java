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
package net.ccbluex.liquidbounce.interfaces;

import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;

import java.io.IOException;

/**
 * Extension interface implemented by {@link net.minecraft.client.server.IntegratedServer}
 * to publish singleplayer worlds strictly on loopback ({@code 127.0.0.1}) without LAN multicast
 * discovery, and to track an optional allowlisted offline Split Client username.
 */
public interface ISplitLocalIntegratedServer {

    int liquidbounce$publishLocalSplit(
        GameType gameType,
        boolean allowCommands,
        @Nullable String allowedOfflineUsername
    ) throws IOException;

    boolean liquidbounce$isLocalSplitPublished();

    @Nullable String liquidbounce$getAllowedOfflineSplitUsername();

    void liquidbounce$setAllowedOfflineSplitUsername(@Nullable String username);
}
