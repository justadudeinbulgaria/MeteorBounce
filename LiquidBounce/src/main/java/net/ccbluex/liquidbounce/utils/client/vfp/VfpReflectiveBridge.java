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
import net.minecraft.client.multiplayer.ServerData;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cached reflection bridge for ViaFabricPlus runtime-only internals that are not part of
 * {@code viafabricplus-api}:
 * <ul>
 *     <li>{@code ProtocolTranslator.AUTO_DETECT_PROTOCOL}</li>
 *     <li>{@code IServerData} per-server forced &amp; translating protocol getters/setters</li>
 *     <li>{@code SaveManager.INSTANCE.getSettingsSave().save()} persistence flush</li>
 * </ul>
 * Every reflection lookup is cached once and degrades gracefully without crashing if ViaFabricPlus
 * internals shift across updates.
 */
public final class VfpReflectiveBridge {

    public static final int AUTO_DETECT_PROTOCOL_ID = -2;

    private static final String PROTOCOL_TRANSLATOR_CLASS =
            "com.viaversion.viafabricplus.protocoltranslator.ProtocolTranslator";
    private static final String I_SERVER_DATA_CLASS =
            "com.viaversion.viafabricplus.injection.access.core.IServerData";
    private static final String SAVE_MANAGER_CLASS =
            "com.viaversion.viafabricplus.save.SaveManager";

    private static final AtomicBoolean LOGGED_AUTO_DETECT_FAILURE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SERVER_DATA_WRITE_FAILURE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SAVE_FAILURE = new AtomicBoolean(false);

    private static volatile boolean autoDetectResolved;
    private static volatile @Nullable ProtocolVersion cachedAutoDetectProtocol;

    private static volatile boolean serverDataHandlesResolved;
    private static volatile @Nullable Class<?> iServerDataClass;
    private static volatile @Nullable Method forcedVersionGetter;
    private static volatile @Nullable Method forceVersionSetter;
    private static volatile @Nullable Method translatingVersionGetter;
    private static volatile @Nullable Method passedDirectConnectScreenGetter;

    private static volatile boolean saveHandlesResolved;
    private static volatile @Nullable Object saveManagerInstance;
    private static volatile @Nullable Method getSettingsSaveMethod;
    private static volatile @Nullable Method abstractSaveMethod;

    private VfpReflectiveBridge() {
    }

    /**
     * Resolves {@code ProtocolTranslator.AUTO_DETECT_PROTOCOL} via cached reflection.
     */
    public static @Nullable ProtocolVersion getAutoDetectProtocol() {
        if (!autoDetectResolved) {
            synchronized (VfpReflectiveBridge.class) {
                if (!autoDetectResolved) {
                    try {
                        Class<?> translatorClass = Class.forName(PROTOCOL_TRANSLATOR_CLASS);
                        Field field = translatorClass.getField("AUTO_DETECT_PROTOCOL");
                        Object value = field.get(null);
                        if (value instanceof ProtocolVersion pv) {
                            cachedAutoDetectProtocol = pv;
                        }
                    } catch (Throwable throwable) {
                        if (LOGGED_AUTO_DETECT_FAILURE.compareAndSet(false, true)) {
                            LiquidBounce.INSTANCE.getLogger().warn(
                                    "Could not resolve ViaFabricPlus AUTO_DETECT_PROTOCOL via reflection",
                                    throwable
                            );
                        }
                    } finally {
                        autoDetectResolved = true;
                    }
                }
            }
        }
        return cachedAutoDetectProtocol;
    }

    public static boolean isAutoDetect(@Nullable ProtocolVersion version) {
        if (version == null) {
            return false;
        }
        ProtocolVersion autoDetect = getAutoDetectProtocol();
        if (autoDetect != null && version.equals(autoDetect)) {
            return true;
        }
        if (version.getVersion() == AUTO_DETECT_PROTOCOL_ID) {
            return true;
        }
        String name = version.getName();
        return name != null && name.toLowerCase(Locale.ROOT).startsWith("auto detect");
    }

    public static boolean isBedrockVersion(@Nullable ProtocolVersion version) {
        if (version == null) {
            return false;
        }
        if (version.getVersionType() != VersionType.SPECIAL) {
            return false;
        }
        String name = version.getName();
        return name != null && name.toLowerCase(Locale.ROOT).contains("bedrock");
    }

    private static void ensureServerDataHandles() {
        if (serverDataHandlesResolved) {
            return;
        }
        synchronized (VfpReflectiveBridge.class) {
            if (serverDataHandlesResolved) {
                return;
            }
            try {
                Class<?> iface = Class.forName(I_SERVER_DATA_CLASS);
                Method forcedGetter = iface.getMethod("viaFabricPlus$forcedVersion");
                Method forcedSetter = iface.getMethod("viaFabricPlus$forceVersion", ProtocolVersion.class);
                Method translatingGetter = iface.getMethod("viaFabricPlus$translatingVersion");
                Method passedDirectGetter = null;
                try {
                    passedDirectGetter = iface.getMethod("viaFabricPlus$passedDirectConnectScreen");
                } catch (Throwable ignored) {
                    // Optional across VFP versions
                }
                iServerDataClass = iface;
                forcedVersionGetter = forcedGetter;
                forceVersionSetter = forcedSetter;
                translatingVersionGetter = translatingGetter;
                passedDirectConnectScreenGetter = passedDirectGetter;
            } catch (Throwable throwable) {
                LiquidBounce.INSTANCE.getLogger().warn(
                        "ViaFabricPlus IServerData reflection unavailable; per-server pinning will fall back to read-only API",
                        throwable
                );
            } finally {
                serverDataHandlesResolved = true;
            }
        }
    }

    /**
     * Reads the per-server pinned protocol from {@link ServerData}, falling back to
     * {@link com.viaversion.viafabricplus.api.ViaFabricPlusBase#getServerVersion(ServerData)}
     * if {@code IServerData} reflection is unavailable.
     */
    public static @Nullable ProtocolVersion getForcedVersion(@Nullable ServerData serverData) {
        if (serverData == null) {
            return null;
        }
        ensureServerDataHandles();
        Class<?> iface = iServerDataClass;
        Method getter = forcedVersionGetter;
        if (iface != null && getter != null && iface.isInstance(serverData)) {
            try {
                Object result = getter.invoke(serverData);
                return result instanceof ProtocolVersion pv ? pv : null;
            } catch (Throwable throwable) {
                LiquidBounce.INSTANCE.getLogger().debug(
                        "Failed to read IServerData forced version reflectively; falling back to API",
                        throwable
                );
            }
        }
        try {
            return ViaFabricPlus.getImpl().getServerVersion(serverData);
        } catch (Throwable throwable) {
            LiquidBounce.INSTANCE.getLogger().debug("Failed to query ViaFabricPlus getServerVersion", throwable);
            return null;
        }
    }

    /**
     * Sets or clears ({@code version == null}) the per-server forced protocol version on {@link ServerData}.
     * Returns {@code true} if written successfully, or {@code false} if {@code IServerData} is unavailable.
     */
    public static boolean setForcedVersion(@Nullable ServerData serverData, @Nullable ProtocolVersion version) {
        if (serverData == null) {
            return false;
        }
        ensureServerDataHandles();
        Class<?> iface = iServerDataClass;
        Method setter = forceVersionSetter;
        if (iface != null && setter != null && iface.isInstance(serverData)) {
            try {
                setter.invoke(serverData, version);
                return true;
            } catch (Throwable throwable) {
                if (LOGGED_SERVER_DATA_WRITE_FAILURE.compareAndSet(false, true)) {
                    LiquidBounce.INSTANCE.getLogger().warn(
                            "Failed to set per-server forced version via ViaFabricPlus IServerData",
                            throwable
                    );
                }
                return false;
            }
        }
        if (LOGGED_SERVER_DATA_WRITE_FAILURE.compareAndSet(false, true)) {
            LiquidBounce.INSTANCE.getLogger().warn(
                    "ViaFabricPlus IServerData write hook unavailable; cannot persist per-server pinned protocol"
            );
        }
        return false;
    }

    /**
     * Reads the active translating protocol detected/used during pings for {@link ServerData}.
     */
    public static @Nullable ProtocolVersion getTranslatingVersion(@Nullable ServerData serverData) {
        if (serverData == null) {
            return null;
        }
        ensureServerDataHandles();
        Class<?> iface = iServerDataClass;
        Method getter = translatingVersionGetter;
        if (iface != null && getter != null && iface.isInstance(serverData)) {
            try {
                Object result = getter.invoke(serverData);
                return result instanceof ProtocolVersion pv ? pv : null;
            } catch (Throwable throwable) {
                LiquidBounce.INSTANCE.getLogger().debug(
                        "Failed to read IServerData translating version",
                        throwable
                );
            }
        }
        return null;
    }

    /**
     * Returns {@code true} when {@link ServerData} passed through ViaFabricPlus's direct-connect
     * screen, in which case ViaFabricPlus ignores per-server {@code forcedVersion} and uses the
     * global target version.
     */
    public static boolean hasPassedDirectConnectScreen(@Nullable ServerData serverData) {
        if (serverData == null) {
            return false;
        }
        ensureServerDataHandles();
        Class<?> iface = iServerDataClass;
        Method getter = passedDirectConnectScreenGetter;
        if (iface != null && getter != null && iface.isInstance(serverData)) {
            try {
                Object result = getter.invoke(serverData);
                return Boolean.TRUE.equals(result);
            } catch (Throwable throwable) {
                LiquidBounce.INSTANCE.getLogger().debug(
                        "Failed to read IServerData passedDirectConnectScreen",
                        throwable
                );
            }
        }
        return false;
    }

    private static void ensureSaveHandles() {
        if (saveHandlesResolved) {
            return;
        }
        synchronized (VfpReflectiveBridge.class) {
            if (saveHandlesResolved) {
                return;
            }
            try {
                Class<?> saveManagerClass = Class.forName(SAVE_MANAGER_CLASS);
                Object instance = saveManagerClass.getField("INSTANCE").get(null);
                Method getSettings = saveManagerClass.getMethod("getSettingsSave");
                Class<?> settingsSaveClass = getSettings.getReturnType();
                Method saveMethod = settingsSaveClass.getMethod("save");
                saveManagerInstance = instance;
                getSettingsSaveMethod = getSettings;
                abstractSaveMethod = saveMethod;
            } catch (Throwable throwable) {
                if (LOGGED_SAVE_FAILURE.compareAndSet(false, true)) {
                    LiquidBounce.INSTANCE.getLogger().debug(
                            "ViaFabricPlus SaveManager reflection unavailable; settings will save on shutdown",
                            throwable
                    );
                }
            } finally {
                saveHandlesResolved = true;
            }
        }
    }

    /**
     * Flushes ViaFabricPlus's {@code settings.json} immediately after REST/UI changes.
     */
    public static void saveVfpSettings() {
        ensureSaveHandles();
        Object manager = saveManagerInstance;
        Method getSettings = getSettingsSaveMethod;
        Method save = abstractSaveMethod;
        if (manager == null || getSettings == null || save == null) {
            return;
        }
        try {
            Object settingsSave = getSettings.invoke(manager);
            if (settingsSave != null) {
                save.invoke(settingsSave);
            }
        } catch (Throwable throwable) {
            if (LOGGED_SAVE_FAILURE.compareAndSet(false, true)) {
                LiquidBounce.INSTANCE.getLogger().warn("Failed to flush ViaFabricPlus settings save", throwable);
            }
        }
    }
}
