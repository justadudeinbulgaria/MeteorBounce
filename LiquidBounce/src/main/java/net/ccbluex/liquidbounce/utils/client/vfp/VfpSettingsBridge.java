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

package net.ccbluex.liquidbounce.utils.client.vfp;

import com.viaversion.viafabricplus.ViaFabricPlus;
import com.viaversion.viafabricplus.api.ViaFabricPlusBase;
import com.viaversion.viafabricplus.api.settings.AbstractSetting;
import com.viaversion.viafabricplus.api.settings.SettingGroup;
import com.viaversion.viafabricplus.api.settings.type.BooleanSetting;
import com.viaversion.viafabricplus.api.settings.type.ButtonSetting;
import com.viaversion.viafabricplus.api.settings.type.ModeSetting;
import com.viaversion.viafabricplus.api.settings.type.VersionedBooleanSetting;
import com.viaversion.viafabricplus.util.ChatUtil;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersionRange;
import net.ccbluex.liquidbounce.LiquidBounce;
import net.ccbluex.liquidbounce.utils.client.VfpSettingDto;
import net.ccbluex.liquidbounce.utils.client.VfpSettingGroupDto;
import net.ccbluex.liquidbounce.utils.client.VfpSettingsSnapshot;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure DTO serialization and mutation bridge over ViaFabricPlus's {@link SettingGroup} and
 * {@link AbstractSetting} API ({@link BooleanSetting}, {@link ModeSetting},
 * {@link VersionedBooleanSetting}, {@link ButtonSetting}).
 * <p>
 * DO NOT CALL LIVE METHODS WITHOUT CHECKING {@code usesViaFabricPlus}.
 */
public final class VfpSettingsBridge {

    public static final String KIND_BOOLEAN = "BOOLEAN";
    public static final String KIND_MODE = "MODE";
    public static final String KIND_VERSIONED_BOOLEAN = "VERSIONED_BOOLEAN";
    public static final String KIND_BUTTON = "BUTTON";

    /**
     * Indexed to match {@link VersionedBooleanSetting#ENABLED_INDEX} (0),
     * {@link VersionedBooleanSetting#DISABLED_INDEX} (1), and
     * {@link VersionedBooleanSetting#AUTO_INDEX} (2).
     */
    private static final List<String> VERSIONED_OPTIONS = List.of("Enabled", "Disabled", "Auto");

    private VfpSettingsBridge() {
    }

    public static VfpSettingsSnapshot unavailableSnapshot() {
        return new VfpSettingsSnapshot(false, null, null, Collections.emptyList());
    }

    public static VfpSettingsSnapshot readSnapshot() {
        try {
            ViaFabricPlusBase impl = ViaFabricPlus.getImpl();
            if (impl == null) {
                return unavailableSnapshot();
            }
            ProtocolVersion activeVersion = VfpCompatibility.INSTANCE.resolveActiveProtocolVersion();
            List<SettingGroup> rawGroups = impl.getSettingGroups();
            List<VfpSettingGroupDto> groupDtos = new ArrayList<>(rawGroups.size());

            for (SettingGroup group : rawGroups) {
                String groupId = safeGroupId(group);
                String groupName = safeComponentString(group.getName(), groupId);
                List<AbstractSetting<?>> rawSettings = group.getSettings();
                List<VfpSettingDto> settingDtos = new ArrayList<>(rawSettings.size());
                for (AbstractSetting<?> setting : rawSettings) {
                    VfpSettingDto dto = toDto(groupId, setting, activeVersion);
                    if (dto != null) {
                        settingDtos.add(dto);
                    }
                }
                groupDtos.add(new VfpSettingGroupDto(groupId, groupName, settingDtos));
            }

            return new VfpSettingsSnapshot(true, impl.getVersion(), impl.getImplVersion(), groupDtos);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to read ViaFabricPlus setting groups", throwable);
            return unavailableSnapshot();
        }
    }

    public static @Nullable VfpSettingDto applyUpdate(
            String groupId,
            String key,
            @Nullable Boolean booleanValue,
            @Nullable Integer indexValue
    ) {
        ViaFabricPlusBase impl = ViaFabricPlus.getImpl();
        if (impl == null) {
            return null;
        }
        AbstractSetting<?> setting = findSetting(impl, groupId, key);
        if (setting == null) {
            return null;
        }

        if (setting instanceof BooleanSetting booleanSetting) {
            if (booleanValue == null) {
                throw new IllegalArgumentException("booleanValue is required for BooleanSetting '" + key + "'");
            }
            booleanSetting.setValue(booleanValue);
        } else if (setting instanceof ModeSetting modeSetting) {
            if (indexValue == null) {
                throw new IllegalArgumentException("indexValue is required for ModeSetting '" + key + "'");
            }
            MutableComponent[] options = modeSetting.getOptions();
            if (indexValue < 0 || indexValue >= options.length) {
                throw new IllegalArgumentException(
                        "indexValue " + indexValue + " out of range for ModeSetting '" + key + "' (0.." + (options.length - 1) + ")"
                );
            }
            modeSetting.setValue(indexValue);
        } else if (setting instanceof VersionedBooleanSetting versionedSetting) {
            if (indexValue == null) {
                throw new IllegalArgumentException("indexValue is required for VersionedBooleanSetting '" + key + "'");
            }
            if (indexValue != VersionedBooleanSetting.ENABLED_INDEX
                    && indexValue != VersionedBooleanSetting.DISABLED_INDEX
                    && indexValue != VersionedBooleanSetting.AUTO_INDEX) {
                throw new IllegalArgumentException(
                        "Invalid versionedIndex " + indexValue + " for '" + key + "'"
                );
            }
            versionedSetting.setValue(indexValue);
        } else {
            throw new IllegalArgumentException("Setting '" + key + "' is not mutable via PUT /protocols/settings");
        }

        VfpReflectiveBridge.saveVfpSettings();
        ProtocolVersion activeVersion = VfpCompatibility.INSTANCE.resolveActiveProtocolVersion();
        SettingGroup group = findGroup(impl, groupId);
        String resolvedGroupId = group != null ? safeGroupId(group) : groupId;
        return toDto(resolvedGroupId, setting, activeVersion);
    }

    public static boolean triggerButton(String groupId, String key) {
        ViaFabricPlusBase impl = ViaFabricPlus.getImpl();
        if (impl == null) {
            return false;
        }
        AbstractSetting<?> setting = findSetting(impl, groupId, key);
        if (!(setting instanceof ButtonSetting buttonSetting)) {
            return false;
        }
        Runnable action = buttonSetting.getValue();
        if (action == null) {
            return false;
        }
        action.run();
        return true;
    }

    private static @Nullable SettingGroup findGroup(ViaFabricPlusBase impl, String groupId) {
        for (SettingGroup group : impl.getSettingGroups()) {
            String id = safeGroupId(group);
            String displayName = safeComponentString(group.getName(), id);
            if (id.equalsIgnoreCase(groupId) || displayName.equalsIgnoreCase(groupId)) {
                return group;
            }
        }
        return null;
    }

    private static @Nullable AbstractSetting<?> findSetting(ViaFabricPlusBase impl, String groupId, String key) {
        SettingGroup group = findGroup(impl, groupId);
        if (group == null) {
            return null;
        }
        for (AbstractSetting<?> setting : group.getSettings()) {
            String settingKey = safeSettingKey(setting);
            String settingName = safeComponentString(setting.getName(), settingKey);
            if (settingKey.equalsIgnoreCase(key) || settingName.equalsIgnoreCase(key)) {
                return setting;
            }
        }
        return null;
    }

    private static @Nullable VfpSettingDto toDto(
            String groupId,
            AbstractSetting<?> setting,
            @Nullable ProtocolVersion activeVersion
    ) {
        String key = safeSettingKey(setting);
        String name = safeComponentString(setting.getName(), key);
        Component tooltipComponent = setting.getTooltip();
        String tooltip = tooltipComponent != null ? tooltipComponent.getString() : null;

        if (setting instanceof BooleanSetting booleanSetting) {
            return new VfpSettingDto(
                    groupId,
                    key,
                    name,
                    tooltip,
                    KIND_BOOLEAN,
                    booleanSetting.getCurrentValue(),
                    booleanSetting.getDefaultValue(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
            );
        }

        if (setting instanceof ModeSetting modeSetting) {
            MutableComponent[] rawOptions = modeSetting.getOptions();
            List<String> optionLabels = new ArrayList<>(rawOptions.length);
            int defaultIdx = 0;
            MutableComponent defaultComponent = modeSetting.getDefaultValue();
            for (int i = 0; i < rawOptions.length; i++) {
                optionLabels.add(safeComponentString(rawOptions[i], String.valueOf(i)));
                if (rawOptions[i] != null && rawOptions[i].equals(defaultComponent)) {
                    defaultIdx = i;
                }
            }
            return new VfpSettingDto(
                    groupId,
                    key,
                    name,
                    tooltip,
                    KIND_MODE,
                    null,
                    null,
                    modeSetting.getIndex(),
                    defaultIdx,
                    optionLabels,
                    null,
                    null,
                    null,
                    null
            );
        }

        if (setting instanceof VersionedBooleanSetting versionedSetting) {
            Integer currentIdx = versionedSetting.getCurrentValue();
            boolean effective = false;
            try {
                effective = activeVersion != null
                        ? versionedSetting.isEnabled(currentIdx, activeVersion)
                        : versionedSetting.isEnabled();
            } catch (Throwable ignored) {
                effective = false;
            }
            ProtocolVersionRange range = versionedSetting.getProtocolRange();
            String rangeText = range != null ? range.toString() : null;
            return new VfpSettingDto(
                    groupId,
                    key,
                    name,
                    tooltip,
                    KIND_VERSIONED_BOOLEAN,
                    null,
                    null,
                    null,
                    null,
                    VERSIONED_OPTIONS,
                    currentIdx,
                    effective,
                    rangeText,
                    null
            );
        }

        if (setting instanceof ButtonSetting buttonSetting) {
            String label = safeComponentString(buttonSetting.displayValue(), name);
            return new VfpSettingDto(
                    groupId,
                    key,
                    name,
                    tooltip,
                    KIND_BUTTON,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    label
            );
        }

        return null;
    }

    private static String safeGroupId(SettingGroup group) {
        try {
            String rawKey = ChatUtil.uncoverTranslationKey(group.getName());
            if (rawKey != null && rawKey.contains("viafabricplus.")) {
                return AbstractSetting.mapTranslationKey(rawKey);
            }
            if (rawKey != null && !rawKey.isBlank()) {
                return rawKey;
            }
        } catch (Throwable ignored) {
            // Fall through to slugified display name
        }
        return slugify(safeComponentString(group.getName(), "group"));
    }

    private static String safeSettingKey(AbstractSetting<?> setting) {
        try {
            String mapped = setting.getTranslationKey();
            if (mapped != null && !mapped.isBlank()) {
                return mapped;
            }
        } catch (Throwable ignored) {
            // Fall through to uncovered key or display name
        }
        try {
            String rawKey = ChatUtil.uncoverTranslationKey(setting.getName());
            if (rawKey != null && !rawKey.isBlank()) {
                return rawKey;
            }
        } catch (Throwable ignored) {
            // Fall through to slugified display name
        }
        return slugify(safeComponentString(setting.getName(), "setting"));
    }

    private static String safeComponentString(@Nullable Component component, String fallback) {
        if (component == null) {
            return fallback;
        }
        String text = component.getString();
        return text == null || text.isBlank() ? fallback : text;
    }

    private static String slugify(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
    }
}
