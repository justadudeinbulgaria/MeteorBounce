/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 *
 * Headless sandbox patch for the Frankenstein merge.
 * Added support for loading external addon jars from a `meteor-addons` folder.
 */

package meteordevelopment.meteorclient.addons;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import meteordevelopment.meteorclient.MeteorClient;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.Person;

import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarFile;

public class AddonManager {
    public static final List<MeteorAddon> ADDONS = new ArrayList<>();

    public static void init() {
        // Meteor pseudo addon
        {
            MeteorClient.ADDON = new MeteorAddon() {
                @Override
                public void onInitialize() {}

                @Override
                public String getPackage() {
                    return "meteordevelopment.meteorclient";
                }

                @Override
                public String getWebsite() {
                    return "https://meteorclient.com";
                }

                @Override
                public GithubRepo getRepo() {
                    return new GithubRepo("MeteorDevelopment", "meteor-client");
                }

                @Override
                public String getCommit() {
                    return null;
                }
            };

            MeteorClient.ADDON.name = MeteorClient.NAME;
            MeteorClient.ADDON.authors = new String[] { "Meteor Development" };

            ADDONS.add(MeteorClient.ADDON);
        }

        // Addons installed as Fabric mods
        for (EntrypointContainer<MeteorAddon> entrypoint : FabricLoader.getInstance().getEntrypointContainers("meteor", MeteorAddon.class)) {
            ModMetadata metadata = entrypoint.getProvider().getMetadata();
            MeteorAddon addon;
            try {
                addon = entrypoint.getEntrypoint();
            } catch (Throwable throwable) {
                throw new RuntimeException("Exception during addon init \"%s\".".formatted(metadata.getName()), throwable);
            }

            addon.name = metadata.getName();

            if (metadata.getAuthors().isEmpty()) throw new RuntimeException("Addon \"%s\" requires at least 1 author to be defined in it's fabric.mod.json. See https://fabricmc.net/wiki/documentation:fabric_mod_json_spec".formatted(addon.name));
            addon.authors = new String[metadata.getAuthors().size()];

            if (metadata.containsCustomValue(MeteorClient.MOD_ID + ":color")) {
                addon.color.parse(metadata.getCustomValue(MeteorClient.MOD_ID + ":color").getAsString());
            }

            int i = 0;
            for (Person author : metadata.getAuthors()) {
                addon.authors[i++] = author.getName();
            }

            ADDONS.add(addon);
        }

        // External addon jars from the `meteor-addons` folder
        loadFolderAddons();
    }

    private static void loadFolderAddons() {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        Path addonsDir = gameDir.resolve("meteor-addons");
        java.io.File dir = addonsDir.toFile();
        if (!dir.exists()) {
            dir.mkdirs();
            MeteorClient.LOG.info("[Frankenstein] Created Meteor addons directory at {}", addonsDir.toAbsolutePath());
        }

        java.io.File[] jars = dir.listFiles((d, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            MeteorClient.LOG.info("[Frankenstein] Addon directory checked (0 external addon JARs in {})", addonsDir);
            return;
        }

        MeteorClient.LOG.info("[Frankenstein] Found {} external Meteor addon JAR(s) in {}", jars.length, addonsDir);

        List<URL> urls = new ArrayList<>();
        for (java.io.File jar : jars) {
            try {
                urls.add(jar.toURI().toURL());
            } catch (Exception e) {
                MeteorClient.LOG.error("[Frankenstein] Failed to build URL for addon jar {}", jar.getName(), e);
            }
        }

        if (urls.isEmpty()) {
            return;
        }

        ClassLoader parent = Thread.currentThread().getContextClassLoader();
        URLClassLoader addonClassLoader = new URLClassLoader(urls.toArray(new URL[0]), parent);

        for (java.io.File jar : jars) {
            try {
                loadAddonJar(jar, addonClassLoader);
            } catch (Throwable t) {
                MeteorClient.LOG.error("[Frankenstein] Failed to load addon jar {}", jar.getName(), t);
            }
        }
    }

    private static void loadAddonJar(java.io.File jar, ClassLoader classLoader) throws Exception {
        JsonObject modJson;
        try (JarFile jarFile = new JarFile(jar)) {
            java.util.jar.JarEntry entry = jarFile.getJarEntry("fabric.mod.json");
            if (entry == null) {
                throw new RuntimeException("Missing fabric.mod.json");
            }
            try (InputStreamReader reader = new InputStreamReader(jarFile.getInputStream(entry))) {
                modJson = JsonParser.parseReader(reader).getAsJsonObject();
            }
        }

        String id = stringOr(modJson.get("id"), "unknown");
        String name = stringOr(modJson.get("name"), id);

        String[] authors;
        JsonElement authorsElem = modJson.get("authors");
        if (authorsElem != null && authorsElem.isJsonArray()) {
            JsonArray arr = authorsElem.getAsJsonArray();
            List<String> list = new ArrayList<>(arr.size());
            for (JsonElement e : arr) {
                if (e.isJsonObject()) {
                    list.add(stringOr(e.getAsJsonObject().get("name"), "Unknown"));
                } else if (e.isJsonPrimitive()) {
                    list.add(e.getAsString());
                }
            }
            authors = list.toArray(new String[0]);
        } else {
            authors = new String[] { "Unknown" };
        }

        String colorStr = null;
        JsonElement customElem = modJson.get("custom");
        if (customElem != null && customElem.isJsonObject()) {
            colorStr = stringOr(customElem.getAsJsonObject().get(MeteorClient.MOD_ID + ":color"), null);
        }

        JsonElement entrypointsElem = modJson.get("entrypoints");
        if (entrypointsElem == null || !entrypointsElem.isJsonObject()) {
            return;
        }

        JsonElement meteorEntrypoints = entrypointsElem.getAsJsonObject().get("meteor");
        if (meteorEntrypoints == null) {
            return;
        }

        List<String> entrypointClasses = new ArrayList<>();
        if (meteorEntrypoints.isJsonPrimitive()) {
            entrypointClasses.add(meteorEntrypoints.getAsString());
        } else if (meteorEntrypoints.isJsonArray()) {
            for (JsonElement e : meteorEntrypoints.getAsJsonArray()) {
                if (e.isJsonPrimitive()) {
                    entrypointClasses.add(e.getAsString());
                } else if (e.isJsonObject()) {
                    String value = stringOr(e.getAsJsonObject().get("value"), null);
                    if (value != null) {
                        entrypointClasses.add(value);
                    }
                }
            }
        }

        if (entrypointClasses.isEmpty()) {
            return;
        }

        for (String className : entrypointClasses) {
            try {
                Class<?> klass = Class.forName(className, true, classLoader);
                MeteorAddon addon = (MeteorAddon) klass.getDeclaredConstructor().newInstance();

                addon.name = name;
                addon.authors = authors;
                if (colorStr != null) {
                    addon.color.parse(colorStr);
                }

                ADDONS.add(addon);
                MeteorClient.LOG.info("[Frankenstein] Loaded external Meteor addon: {} ({})", name, className);
            } catch (Throwable t) {
                MeteorClient.LOG.error("[Frankenstein] Failed to instantiate addon entrypoint {} from {}", className, jar.getName(), t);
            }
        }
    }

    private static String stringOr(JsonElement element, String fallback) {
        if (element == null || !element.isJsonPrimitive()) {
            return fallback;
        }
        String s = element.getAsString();
        return s == null || s.isEmpty() ? fallback : s;
    }
}
