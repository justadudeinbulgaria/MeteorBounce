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
package net.ccbluex.liquidbounce.utils.client

/**
 * Standalone, ViaFabricPlus-free DTOs for `/api/v1/client/protocols/settings`.
 *
 * Keeping these outside `net.ccbluex.liquidbounce.utils.client.vfp.VfpSettingsBridge`
 * guarantees `VfpSettingsBridge` (which imports `com.viaversion.viafabricplus.*`) is
 * never class-loaded or verified when ViaFabricPlus is absent.
 */
data class VfpSettingsSnapshot(
    val available: Boolean,
    val version: String? = null,
    val implVersion: String? = null,
    val groups: List<VfpSettingGroupDto> = emptyList(),
)

data class VfpSettingGroupDto(
    val id: String,
    val name: String,
    val settings: List<VfpSettingDto>,
)

@Suppress("LongParameterList")
data class VfpSettingDto(
    val groupId: String,
    val key: String,
    val name: String,
    val tooltip: String?,
    val kind: String,
    val booleanValue: Boolean?,
    val defaultBoolean: Boolean?,
    val modeIndex: Int?,
    val defaultModeIndex: Int?,
    val options: List<String>?,
    val versionedIndex: Int?,
    val effectiveForActiveVersion: Boolean?,
    val protocolRange: String?,
    val buttonLabel: String?,
)
