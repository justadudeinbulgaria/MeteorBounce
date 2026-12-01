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
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.lang.invoke.MethodHandles;

public class MeteorClient {
    public static final String MOD_ID = "meteor-client";
    public static ModMetadata MOD_META = null;
    public static final String NAME = "Meteor Client (Headless)";
    public static final Version VERSION = new Version("0.0.0");
    public static final String BUILD_NUMBER = "0";

    public static MeteorClient INSTANCE;
    public static MeteorAddon ADDON;

    public static Minecraft mc;
    public static final IEventBus EVENT_BUS = new EventBus();
    public static final File FOLDER = FabricLoader.getInstance().getGameDir().resolve(MOD_ID).toFile();
    public static final Logger LOG = LoggerFactory.getLogger(NAME);

    public static void init() {
        if (INSTANCE != null) return;
        INSTANCE = new MeteorClient();

        // Global minecraft client accessor
        mc = Minecraft.getInstance();

        LOG.info("Initializing {}", NAME);

        // Pre-load
        if (!FOLDER.exists()) {
            FOLDER.getParentFile().mkdirs();
            FOLDER.mkdir();
        }

        // Register addons (external mods exposing the "meteor" entrypoint)
        AddonManager.init();

        // Register event handlers
        AddonManager.ADDONS.forEach(addon -> {
            try {
                EVENT_BUS.registerLambdaFactory(addon.getPackage(), (lookupInMethod, klass) -> (MethodHandles.Lookup) lookupInMethod.invoke(null, klass, MethodHandles.lookup()));
            } catch (AbstractMethodError e) {
                throw new RuntimeException("Addon \"%s\" is too old and cannot be ran.".formatted(addon.name), e);
            }
        });

        // Register init classes
        ReflectInit.registerPackages();

        // Background executor used by systems/accounts (guaranteed here; the
        // @PreInit scan below would otherwise be its only initializer)
        MeteorExecutor.init();

        // Pre init (runs all @PreInit tasks: Utils, Names, BlockUtils, Renderer2D, ...)
        ReflectInit.init(PreInit.class);

        // Register module categories
        Categories.init();

        // Load systems
        Systems.init();

        // Initialise addons
        AddonManager.ADDONS.forEach(MeteorAddon::onInitialize);

        // Sort modules after addons have added their own
        Modules.get().sortModules();

        // Load configs
        Systems.load();

        // Post init (runs all @PostInit tasks: ChatUtils, RainbowColors, ...)
        ReflectInit.init(PostInit.class);

        // Save on shutdown
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Systems.save();
        }));
    }

    public static net.minecraft.resources.Identifier identifier(String path) {
        return net.minecraft.resources.Identifier.fromNamespaceAndPath(MeteorClient.MOD_ID, path);
    }
}
