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
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.protocol.version.VersionType;
import net.ccbluex.liquidbounce.LiquidBounce;
import net.ccbluex.liquidbounce.utils.client.ClientProtocolVersion;
import net.ccbluex.liquidbounce.utils.client.ProtocolEntry;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.Holder;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * Compatibility layer for ViaFabricPlus.
 * <p>
 * DO NOT CALL ANY OF THESE METHODS WITHOUT CHECKING IF VIAFABRICPLUS IS LOADED.
 */
public enum VfpCompatibility {

    INSTANCE;

    private static final int LEGACY_MAX_CHAT_LENGTH = 100;
    private static final int MODERN_MAX_CHAT_LENGTH = 256;
    private static final int BEDROCK_MAX_CHAT_LENGTH = 512;

    /**
     * Registers a ViaFabricPlus protocol change callback while keeping all {@code com.viaversion.*}
     * references isolated inside the {@code vfp} package.
     *
     * @return {@code true} only when ViaFabricPlus runtime implementation is initialized and
     * callback registration succeeded; {@code false} when VFP is absent or uninitialized.
     */
    public boolean unsafeRegisterProtocolChangeCallback(
            BiConsumer<ClientProtocolVersion, ClientProtocolVersion> callback
    ) {
        try {
            var impl = ViaFabricPlus.getImpl();
            if (impl == null) {
                return false;
            }
            impl.registerOnChangeProtocolVersionCallback((oldVersion, newVersion) -> {
                ClientProtocolVersion oldClient = oldVersion != null
                        ? new ClientProtocolVersion(oldVersion.getName(), oldVersion.getVersion())
                        : new ClientProtocolVersion("Unknown", -1);
                ClientProtocolVersion newClient = newVersion != null
                        ? new ClientProtocolVersion(newVersion.getName(), newVersion.getVersion())
                        : new ClientProtocolVersion("Unknown", -1);
                callback.accept(oldClient, newClient);
            });
            return true;
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug(
                    "ViaFabricPlus runtime unavailable during protocol change callback registration",
                    throwable
            );
            return false;
        }
    }

    /**
     * Resolves the effective live protocol version: active {@link Connection} target version first
     * (when non-null, known, and not Auto Detect), falling back to global selected target version,
     * and finally native {@link ProtocolVersion#v26_2}.
     */
    public ProtocolVersion resolveActiveProtocolVersion() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                ClientPacketListener packetListener = mc.getConnection();
                Connection connection = packetListener != null ? packetListener.getConnection() : null;
                if (connection != null) {
                    ProtocolVersion connVersion = ViaFabricPlus.getImpl().getTargetVersion(connection);
                    if (connVersion != null && connVersion.isKnown() && !VfpReflectiveBridge.isAutoDetect(connVersion)) {
                        return connVersion;
                    }
                }
            }
            ProtocolVersion globalVersion = ViaFabricPlus.getImpl().getTargetVersion();
            if (globalVersion != null && globalVersion.isKnown() && !VfpReflectiveBridge.isAutoDetect(globalVersion)) {
                return globalVersion;
            }
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to resolve active ViaFabricPlus protocol version", throwable);
        }
        return ProtocolVersion.v26_2;
    }

    /**
     * Returns the globally selected ViaFabricPlus protocol version (including {@code Auto Detect} or {@code Bedrock}).
     */
    public @Nullable ClientProtocolVersion unsafeGetProtocolVersion() {
        try {
            ProtocolVersion version = ViaFabricPlus.getImpl().getTargetVersion();
            if (version == null) {
                return null;
            }
            return new ClientProtocolVersion(version.getName(), version.getVersion());
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to get protocol version", throwable);
            return null;
        }
    }

    /**
     * Returns the active connection-first protocol version, falling back to global selection or native 26.2.
     */
    public @Nullable ClientProtocolVersion unsafeGetActiveProtocolVersion() {
        try {
            ProtocolVersion version = resolveActiveProtocolVersion();
            return new ClientProtocolVersion(version.getName(), version.getVersion());
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to get active protocol version", throwable);
            return null;
        }
    }

    /**
     * Returns ordered protocol entries: Auto Detect, Bedrock, RELEASE (newest to oldest),
     * and optionally legacy (pre-1.7 / classic / alpha / beta) versions.
     */
    public List<ProtocolEntry> unsafeGetProtocolEntries(boolean includeLegacy) {
        try {
            int nativeVersion = SharedConstants.getCurrentVersion().protocolVersion();
            List<ProtocolEntry> result = new ArrayList<>();

            ProtocolVersion autoDetect = VfpReflectiveBridge.getAutoDetectProtocol();
            if (autoDetect != null) {
                result.add(toProtocolEntry(autoDetect, nativeVersion));
            }

            List<ProtocolVersion> allProtocols = new ArrayList<>(ProtocolVersion.getProtocols());
            Collections.reverse(allProtocols);

            List<ProtocolEntry> bedrockEntries = new ArrayList<>();
            List<ProtocolEntry> releaseEntries = new ArrayList<>();
            List<ProtocolEntry> legacyEntries = new ArrayList<>();

            for (ProtocolVersion version : allProtocols) {
                if (version == null || VfpReflectiveBridge.isAutoDetect(version)) {
                    continue;
                }
                if (VfpReflectiveBridge.isBedrockVersion(version)) {
                    bedrockEntries.add(toProtocolEntry(version, nativeVersion));
                } else if (version.getVersionType() == VersionType.RELEASE) {
                    releaseEntries.add(toProtocolEntry(version, nativeVersion));
                } else if (includeLegacy && version.getVersionType() != VersionType.SPECIAL) {
                    legacyEntries.add(toProtocolEntry(version, nativeVersion));
                }
            }

            result.addAll(bedrockEntries);
            result.addAll(releaseEntries);
            if (includeLegacy) {
                result.addAll(legacyEntries);
            }
            return result;
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to get protocol entries", throwable);
            return Collections.emptyList();
        }
    }

    public ClientProtocolVersion[] unsafeGetProtocolVersions() {
        List<ProtocolEntry> entries = unsafeGetProtocolEntries(false);
        ClientProtocolVersion[] result = new ClientProtocolVersion[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            ProtocolEntry entry = entries.get(i);
            result[i] = new ClientProtocolVersion(entry.name(), entry.version());
        }
        return result;
    }

    public void unsafeOpenVfpProtocolSelection() {
        try {
            var currentScreen = Minecraft.getInstance().gui.screen();
            if (currentScreen == null) {
                currentScreen = new TitleScreen();
            }

            ViaFabricPlus.getImpl().openProtocolSelectionScreen(currentScreen);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to open ViaFabricPlus screen", throwable);
        }
    }

    public void unsafeOpenVfpSettings() {
        try {
            var currentScreen = Minecraft.getInstance().gui.screen();
            if (currentScreen == null) {
                currentScreen = new TitleScreen();
            }

            ViaFabricPlus.getImpl().openSettingsScreen(currentScreen);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to open ViaFabricPlus settings screen", throwable);
        }
    }

    public void unsafeSelectProtocolVersion(int protocolId) {
        unsafeSelectProtocolVersion(protocolId, null);
    }

    public void unsafeSelectProtocolVersion(int protocolId, @Nullable String protocolName) {
        try {
            ProtocolVersion version = resolveSelectableProtocol(protocolId, protocolName);
            if (version == null) {
                throw new IllegalArgumentException(
                        "Protocol version is not registered (id=" + protocolId + ", name=" + protocolName + ")"
                );
            }

            ViaFabricPlus.getImpl().setTargetVersion(version);
            VfpReflectiveBridge.saveVfpSettings();
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to select protocol version", throwable);
        }
    }

    public @Nullable ProtocolEntry unsafeGetServerForcedProtocol(@Nullable ServerData serverData) {
        try {
            ProtocolVersion forced = VfpReflectiveBridge.getForcedVersion(serverData);
            if (forced == null) {
                return null;
            }
            return toProtocolEntry(forced, SharedConstants.getCurrentVersion().protocolVersion());
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to get server forced protocol", throwable);
            return null;
        }
    }

    public @Nullable ProtocolEntry unsafeGetServerTranslatingProtocol(@Nullable ServerData serverData) {
        try {
            ProtocolVersion translating = VfpReflectiveBridge.getTranslatingVersion(serverData);
            if (translating == null) {
                return null;
            }
            return toProtocolEntry(translating, SharedConstants.getCurrentVersion().protocolVersion());
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to get server translating protocol", throwable);
            return null;
        }
    }

    public boolean unsafeSetServerForcedProtocol(
            @Nullable ServerData serverData,
            @Nullable Integer protocolId,
            @Nullable String protocolName
    ) {
        if (serverData == null) {
            return false;
        }
        try {
            boolean clearing = protocolId == null && (protocolName == null
                    || protocolName.isBlank()
                    || protocolName.equalsIgnoreCase("Global Default")
                    || protocolName.equalsIgnoreCase("Default"));
            if (clearing) {
                return VfpReflectiveBridge.setForcedVersion(serverData, null);
            }
            ProtocolVersion resolved = resolveSelectableProtocol(
                    protocolId != null ? protocolId : Integer.MIN_VALUE,
                    protocolName
            );
            if (resolved == null) {
                LiquidBounce.INSTANCE.getLogger().warn(
                        "Unable to resolve forced protocol version (id={}, name={})",
                        protocolId,
                        protocolName
                );
                return false;
            }
            return VfpReflectiveBridge.setForcedVersion(serverData, resolved);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to set per-server forced protocol", throwable);
            return false;
        }
    }

    public boolean unsafeIsAutoDetectSelected() {
        try {
            return VfpReflectiveBridge.isAutoDetect(ViaFabricPlus.getImpl().getTargetVersion());
        } catch (Throwable throwable) {
            return false;
        }
    }

    public boolean unsafeIsCurrentServerPinned() {
        try {
            Minecraft mc = Minecraft.getInstance();
            ServerData currentServer = mc != null ? mc.getCurrentServer() : null;
            return currentServer != null && VfpReflectiveBridge.getForcedVersion(currentServer) != null;
        } catch (Throwable throwable) {
            return false;
        }
    }

    public boolean isBedrock() {
        try {
            return VfpReflectiveBridge.isBedrockVersion(resolveActiveProtocolVersion());
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if active protocol is Bedrock", throwable);
            return false;
        }
    }

    private static @Nullable ProtocolVersion resolveEffectiveConnectTargetVersion(@Nullable ServerData serverData) {
        if (serverData != null && !VfpReflectiveBridge.hasPassedDirectConnectScreen(serverData)) {
            ProtocolVersion forced = VfpReflectiveBridge.getForcedVersion(serverData);
            if (forced != null) {
                return forced;
            }
        }
        return ViaFabricPlus.getImpl().getTargetVersion();
    }

    public boolean unsafeIsServerBedrock(@Nullable ServerData serverData) {
        try {
            return VfpReflectiveBridge.isBedrockVersion(resolveEffectiveConnectTargetVersion(serverData));
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to check if server targets Bedrock", throwable);
            return false;
        }
    }

    public boolean unsafeIsServerAutoDetect(@Nullable ServerData serverData) {
        try {
            return VfpReflectiveBridge.isAutoDetect(resolveEffectiveConnectTargetVersion(serverData));
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to check if server uses Auto Detect", throwable);
            return false;
        }
    }

    public int unsafeGetMaxChatLength() {
        try {
            ProtocolVersion active = resolveActiveProtocolVersion();
            ProtocolVersion global = ViaFabricPlus.getImpl().getTargetVersion();
            if (active != null && active.equals(global)) {
                int vfpLen = ViaFabricPlus.getImpl().getMaxChatLength(active);
                if (vfpLen > 0) {
                    return vfpLen;
                }
            }
            if (VfpReflectiveBridge.isBedrockVersion(active)) {
                return BEDROCK_MAX_CHAT_LENGTH;
            }
            if (active != null && active.olderThanOrEqualTo(ProtocolVersion.v1_9_3)) {
                return LEGACY_MAX_CHAT_LENGTH;
            }
            return MODERN_MAX_CHAT_LENGTH;
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to compute max chat length", throwable);
            return MODERN_MAX_CHAT_LENGTH;
        }
    }

    public boolean unsafeItemExistsInConnection(ItemStack stack) {
        try {
            return ViaFabricPlus.getImpl().itemExistsInConnection(stack);
        } catch (Throwable throwable) {
            return true;
        }
    }

    public int unsafeGetStackCount(ItemStack stack) {
        try {
            return ViaFabricPlus.getImpl().getStackCount(stack);
        } catch (Throwable throwable) {
            return stack.getCount();
        }
    }

    public boolean unsafeEnchantmentExists(ResourceKey<Enchantment> key) {
        try {
            return ViaFabricPlus.getImpl().enchantmentExists(key, resolveActiveProtocolVersion());
        } catch (Throwable throwable) {
            return true;
        }
    }

    public boolean unsafeEffectExists(Holder<MobEffect> holder) {
        try {
            return ViaFabricPlus.getImpl().effectExists(holder, resolveActiveProtocolVersion());
        } catch (Throwable throwable) {
            return true;
        }
    }

    public @Nullable String unsafeGetVersion() {
        try {
            return ViaFabricPlus.getImpl().getVersion();
        } catch (Throwable throwable) {
            return null;
        }
    }

    public @Nullable String unsafeGetImplVersion() {
        try {
            return ViaFabricPlus.getImpl().getImplVersion();
        } catch (Throwable throwable) {
            return null;
        }
    }

    public boolean isEqual1_8() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.equalTo(ProtocolVersion.v1_8);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if old combat", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_8() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_8);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if old combat", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_7_10() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_7_6);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if old combat", throwable);
            return false;
        }
    }

    public boolean isNewerThanOrEqual1_16() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.newerThanOrEqualTo(ProtocolVersion.v1_16);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.16", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_15_2() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_15_2);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.15.2", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_13_2() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_13_2);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.13.2", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_12_2() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_12_2);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.12.2", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_20_4() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_20_3);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.20.4", throwable);
            return false;
        }
    }

    public boolean isOlderThan1_21_2() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThan(ProtocolVersion.v1_21_2);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.2(3)", throwable);
            return false;
        }
    }

    public boolean isOlderThan1_21() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThan(ProtocolVersion.v1_21);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21", throwable);
            return false;
        }
    }

    public boolean isEqual1_21_4() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.equalTo(ProtocolVersion.v1_21_4);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.4", throwable);
            return false;
        }
    }

    public boolean isNewerThanOrEqual1_21_5() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.newerThanOrEqualTo(ProtocolVersion.v1_21_5);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.5", throwable);
            return false;
        }
    }

    public boolean isNewerThanOrEqual1_21_6() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.newerThanOrEqualTo(ProtocolVersion.v1_21_6);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.6", throwable);
            return false;
        }
    }

    public boolean isNewerThanOrEqual1_21_9() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.newerThanOrEqualTo(ProtocolVersion.v1_21_9);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.9", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_21_11() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_21_11);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.21.11", throwable);
            return false;
        }
    }

    public boolean isOlderThanOrEqual1_11_1() {
        try {
            var version = resolveActiveProtocolVersion();
            return version.olderThanOrEqualTo(ProtocolVersion.v1_11_1);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().error("Failed to check if 1.11.1", throwable);
            return false;
        }
    }

    private static @Nullable ProtocolVersion resolveSelectableProtocol(
            int protocolId,
            @Nullable String protocolName
    ) {
        ProtocolVersion autoDetect = VfpReflectiveBridge.getAutoDetectProtocol();

        if (protocolName != null && !protocolName.isBlank()) {
            String trimmed = protocolName.trim();
            if (autoDetect != null && (trimmed.equalsIgnoreCase(autoDetect.getName())
                    || trimmed.equalsIgnoreCase("Auto Detect"))) {
                return autoDetect;
            }
            for (ProtocolVersion candidate : ProtocolVersion.getProtocols()) {
                if (candidate != null && trimmed.equalsIgnoreCase(candidate.getName())) {
                    return candidate;
                }
            }
            ProtocolVersion closest = ProtocolVersion.getClosest(trimmed);
            if (closest != null && closest.isKnown()) {
                return closest;
            }
        }

        if (protocolId == VfpReflectiveBridge.AUTO_DETECT_PROTOCOL_ID && autoDetect != null) {
            return autoDetect;
        }

        if (protocolId != Integer.MIN_VALUE) {
            // Prefer exact RELEASE match first to avoid SPECIAL/LEGACY numeric ID collisions
            for (ProtocolVersion candidate : ProtocolVersion.getProtocols()) {
                if (candidate != null
                        && candidate.getVersionType() == VersionType.RELEASE
                        && candidate.getVersion() == protocolId) {
                    return candidate;
                }
            }
            for (ProtocolVersion candidate : ProtocolVersion.getProtocols()) {
                if (candidate != null && candidate.getVersion() == protocolId) {
                    return candidate;
                }
            }
            if (ProtocolVersion.isRegistered(protocolId)) {
                return ProtocolVersion.getProtocol(protocolId);
            }
        }

        return null;
    }

    private static ProtocolEntry toProtocolEntry(ProtocolVersion version, int nativeVersionId) {
        boolean isAutoDetect = VfpReflectiveBridge.isAutoDetect(version);
        boolean isBedrock = VfpReflectiveBridge.isBedrockVersion(version);
        String type;
        if (isAutoDetect) {
            type = "AUTO_DETECT";
        } else if (isBedrock) {
            type = "BEDROCK";
        } else if (version.getVersionType() == VersionType.RELEASE) {
            type = "RELEASE";
        } else if (version.getVersionType() == VersionType.SPECIAL) {
            type = "SPECIAL";
        } else {
            type = "LEGACY";
        }
        boolean isNative = !isAutoDetect
                && !isBedrock
                && version.getVersionType() == VersionType.RELEASE
                && version.getVersion() == nativeVersionId;
        String name = version.getName() != null ? version.getName() : String.valueOf(version.getVersion());
        return new ProtocolEntry(name, version.getVersion(), type, isAutoDetect, isBedrock, isNative);
    }
}
