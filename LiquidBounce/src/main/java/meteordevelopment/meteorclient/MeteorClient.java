/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 *
 * Headless sandbox patch for the Frankenstein merge.
 * Modified to run inside LiquidBounce without Fabric loading meteor-client as a
 * separate mod (no mixins, no GUI, no standalone mod metadata).
 */

package meteordevelopment.meteorclient;

import meteordevelopment.meteorclient.addons.AddonManager;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.Systems;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.PostInit;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.ReflectInit;
import meteordevelopment.meteorclient.utils.misc.Version;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import meteordevelopment.orbit.EventBus;
import meteordevelopment.orbit.IEventBus;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;

public class MeteorClient {
    public static final String MOD_ID = "meteor-client";
    public static ModMetadata MOD_META = resolveModMeta();
    public static final String NAME = "Meteor Client (Headless)";
    public static final Version VERSION = new Version("0.0.0");
    public static final String BUILD_NUMBER = "0";

    public static MeteorClient INSTANCE;
    public static MeteorAddon ADDON;

    public static Minecraft mc;
    public static final IEventBus EVENT_BUS = new EventBus();
    public static final File FOLDER = resolveFolder();
    public static final Logger LOG = LoggerFactory.getLogger(NAME);

    private static ModMetadata resolveModMeta() {
        try {
            return FabricLoader.getInstance()
                .getModContainer(MOD_ID)
                .map(ModContainer::getMetadata)
                .orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File resolveFolder() {
        try {
            return FabricLoader.getInstance().getGameDir().resolve(MOD_ID).toFile();
        } catch (Throwable ignored) {
            return new File(MOD_ID);
        }
    }

    public static void init() {
        if (INSTANCE != null) return;
        INSTANCE = new MeteorClient();
        if (MOD_META == null) {
            MOD_META = resolveModMeta();
        }

        // Global minecraft client accessor
        mc = Minecraft.getInstance();

        LOG.info("Initializing {}", NAME);

        // Pre-load
        if (!FOLDER.exists()) {
            FOLDER.getParentFile().mkdirs();
            FOLDER.mkdir();
        }

        // Register addons (external mods exposing the "meteor" entrypoint + meteor-addons/ folder)
        AddonManager.init();

        // Register event handlers (isolated per addon)
        registerAddonLambdaFactories();

        // Register init classes (isolated per addon; null/blank packages already filtered out)
        registerReflectPackagesSafely();

        // Background executor used by systems/accounts (guaranteed here; the
        // @PreInit scan below would otherwise be its only initializer)
        MeteorExecutor.init();

        // Pre init (runs all @PreInit tasks: Utils, Names, BlockUtils, Renderer2D, ...)
        runReflectInitSafely(PreInit.class, "pre-init");

        // Register module categories (isolated per addon)
        registerCategoriesSafely();

        // Load systems
        Systems.init();

        // Initialise addons (isolated per addon)
        initializeAddonsSafely();

        // Sort modules after addons have added their own
        Modules.get().sortModules();

        // Load configs
        Systems.load();

        // Post init (runs all @PostInit tasks: ChatUtils, RainbowColors, ...)
        runReflectInitSafely(PostInit.class, "post-init");

        // Save on shutdown
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Systems.save();
        }));
    }

    public static void registerAddonLambdaFactories() {
        List<MeteorAddon> snapshot = new ArrayList<>(AddonManager.ADDONS);
        for (MeteorAddon addon : snapshot) {
            try {
                String pkg = addon.getPackage();
                if (pkg == null || pkg.isBlank()) {
                    if (addon == ADDON) {
                        throw new IllegalStateException("Meteor core addon returned empty package");
                    }
                    LOG.error(
                        "[Frankenstein] Meteor addon '{}' returned null or blank getPackage(); isolating addon.",
                        addon.name
                    );
                    AddonManager.recordFailure(addon, "event-bus", "getPackage() returned null or blank");
                    AddonManager.ADDONS.remove(addon);
                    continue;
                }
                EVENT_BUS.registerLambdaFactory(
                    pkg,
                    (lookupInMethod, klass) -> (MethodHandles.Lookup) lookupInMethod.invoke(null, klass, MethodHandles.lookup())
                );
            } catch (Throwable t) {
                if (addon == ADDON) {
                    throw new RuntimeException("Failed to register Meteor core event lambda factory", t);
                }
                LOG.error(
                    "[Frankenstein] Failed to register event lambda factory for Meteor addon '{}'; isolating addon.",
                    addon.name, t
                );
                AddonManager.recordFailure(addon, "event-bus", t);
                AddonManager.ADDONS.remove(addon);
            }
        }
    }

    private static void registerReflectPackagesSafely() {
        List<MeteorAddon> snapshot = new ArrayList<>(AddonManager.ADDONS);
        for (MeteorAddon addon : snapshot) {
            if (addon == ADDON) {
                ReflectInit.registerPackage(addon);
                continue;
            }
            try {
                String pkg = addon.getPackage();
                if (pkg == null || pkg.isBlank()) {
                    LOG.error(
                        "[Frankenstein] Meteor addon '{}' returned null or blank getPackage() during ReflectInit; isolating addon.",
                        addon.name
                    );
                    AddonManager.recordFailure(addon, "reflect-init", "getPackage() returned null or blank");
                    AddonManager.ADDONS.remove(addon);
                    continue;
                }
                ReflectInit.registerPackage(addon);
            } catch (Throwable t) {
                LOG.error(
                    "[Frankenstein] Failed ReflectInit package scan for Meteor addon '{}'; isolating addon.",
                    addon.name, t
                );
                AddonManager.recordFailure(addon, "reflect-init", t);
                AddonManager.ADDONS.remove(addon);
            }
        }
    }

    private static void runReflectInitSafely(Class<? extends Annotation> annotation, String stage) {
        try {
            ReflectInit.init(annotation);
        } catch (Throwable t) {
            boolean hasExternalAddons = AddonManager.ADDONS.size() > (ADDON != null ? 1 : 0);
            if (!hasExternalAddons) {
                throw t;
            }
            LOG.error(
                "[Frankenstein] Exception during Meteor @{} reflection init (likely from an external addon); continuing.",
                annotation.getSimpleName(), t
            );
            AddonManager.recordFailure(
                "reflect-" + stage,
                "Meteor @" + annotation.getSimpleName(),
                "meteor-addons",
                stage,
                t
            );
        }
    }

    private static void registerCategoriesSafely() {
        Categories.REGISTERING = true;
        try {
            Modules.registerCategory(Categories.Combat);
            Modules.registerCategory(Categories.Player);
            Modules.registerCategory(Categories.Movement);
            Modules.registerCategory(Categories.Render);
            Modules.registerCategory(Categories.World);
            Modules.registerCategory(Categories.Misc);

            List<MeteorAddon> snapshot = new ArrayList<>(AddonManager.ADDONS);
            for (MeteorAddon addon : snapshot) {
                if (addon == ADDON) {
                    addon.onRegisterCategories();
                    continue;
                }
                try {
                    addon.onRegisterCategories();
                } catch (Throwable t) {
                    LOG.error(
                        "[Frankenstein] Meteor addon '{}' failed during onRegisterCategories(); isolating addon.",
                        addon.name, t
                    );
                    AddonManager.recordFailure(addon, "categories", t);
                    AddonManager.ADDONS.remove(addon);
                    ReflectInit.unregisterAddon(addon);
                }
            }
        } finally {
            Categories.REGISTERING = false;
        }
    }

    public static void initializeAddonsSafely() {
        List<MeteorAddon> snapshot = new ArrayList<>(AddonManager.ADDONS);
        for (MeteorAddon addon : snapshot) {
            if (addon == ADDON) {
                addon.onInitialize();
                continue;
            }
            try {
                addon.onInitialize();
            } catch (Throwable t) {
                LOG.error(
                    "[Frankenstein] Meteor addon '{}' failed during onInitialize(); isolating addon.",
                    addon.name, t
                );
                AddonManager.recordFailure(addon, "initialize", t);
                AddonManager.ADDONS.remove(addon);
                ReflectInit.unregisterAddon(addon);
            }
        }
    }

    public static net.minecraft.resources.Identifier identifier(String path) {
        return net.minecraft.resources.Identifier.fromNamespaceAndPath(MeteorClient.MOD_ID, path);
    }
}
