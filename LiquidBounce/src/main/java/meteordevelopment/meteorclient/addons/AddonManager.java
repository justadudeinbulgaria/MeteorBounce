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

import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

public class AddonManager {
    public record AddonFailure(
        String id,
        String name,
        String source,
        String stage,
        String error
    ) {}

    public static final List<MeteorAddon> ADDONS = new CopyOnWriteArrayList<>();
    public static final List<AddonFailure> FAILED_ADDONS = new CopyOnWriteArrayList<>();

    private static final Set<String> LOADED_MOD_IDS = ConcurrentHashMap.newKeySet();
    private static final Set<String> LOADED_ENTRYPOINTS = ConcurrentHashMap.newKeySet();
    private static final Map<MeteorAddon, String> ADDON_IDS = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<MeteorAddon, String> ADDON_SOURCES = Collections.synchronizedMap(new IdentityHashMap<>());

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

            registerLoadedAddon(MeteorClient.MOD_ID, MeteorClient.ADDON, "builtin");
        }

        // Addons installed as Fabric mods
        loadFabricAddons();

        // External addon jars from the `meteor-addons` folder
        loadFolderAddons();
    }

    private static void loadFabricAddons() {
        List<EntrypointContainer<MeteorAddon>> entrypoints;
        try {
            entrypoints = FabricLoader.getInstance().getEntrypointContainers("meteor", MeteorAddon.class);
        } catch (Throwable t) {
            MeteorClient.LOG.error("[Frankenstein] Failed to query Fabric 'meteor' entrypoints", t);
            recordFailure("fabric-meteor", "Fabric Meteor Entrypoints", "fabric", "discover", t);
            return;
        }

        for (EntrypointContainer<MeteorAddon> entrypoint : entrypoints) {
            ModMetadata metadata = entrypoint.getProvider().getMetadata();
            String id = nonBlankOr(metadata.getId(), "unknown");
            String name = nonBlankOr(metadata.getName(), id);

            MeteorAddon addon;
            try {
                addon = entrypoint.getEntrypoint();
            } catch (Throwable throwable) {
                MeteorClient.LOG.error("[Frankenstein] Exception constructing Fabric Meteor addon '{}'", name, throwable);
                recordFailure(id, name, "fabric", "entrypoint", throwable);
                markModIdSeen(id);
                continue;
            }

            if (addon == null) {
                MeteorClient.LOG.error("[Frankenstein] Fabric Meteor addon '{}' returned null entrypoint", name);
                recordFailure(id, name, "fabric", "entrypoint", "Entrypoint returned null");
                markModIdSeen(id);
                continue;
            }

            String entrypointClass = addon.getClass().getName();
            if (LOADED_ENTRYPOINTS.contains(entrypointClass)) {
                MeteorClient.LOG.info(
                    "[Frankenstein] Skipping duplicate Fabric Meteor addon entrypoint '{}' ({})",
                    name, entrypointClass
                );
                markModIdSeen(id);
                continue;
            }

            addon.name = name;

            if (metadata.getAuthors().isEmpty()) {
                addon.authors = new String[] { "Unknown" };
            } else {
                addon.authors = new String[metadata.getAuthors().size()];
                int i = 0;
                for (Person author : metadata.getAuthors()) {
                    addon.authors[i++] = author.getName();
                }
            }

            if (metadata.containsCustomValue(MeteorClient.MOD_ID + ":color")) {
                try {
                    addon.color.parse(metadata.getCustomValue(MeteorClient.MOD_ID + ":color").getAsString());
                } catch (Throwable colorErr) {
                    MeteorClient.LOG.warn("[Frankenstein] Ignoring invalid color custom value on Meteor addon '{}'", name, colorErr);
                }
            }

            registerLoadedAddon(id, addon, "fabric");
        }
    }

    private static void loadFolderAddons() {
        Path gameDir;
        try {
            gameDir = FabricLoader.getInstance().getGameDir();
        } catch (Throwable t) {
            MeteorClient.LOG.error("[Frankenstein] Could not resolve gameDir for meteor-addons folder", t);
            recordFailure("meteor-addons", "Meteor Add-ons Folder", "meteor-addons", "discover", t);
            return;
        }
        loadFolderAddons(gameDir.resolve("meteor-addons"), Thread.currentThread().getContextClassLoader());
    }

    public static void loadFolderAddons(Path addonsDir, ClassLoader parentClassLoader) {
        try {
            if (!Files.exists(addonsDir)) {
                Files.createDirectories(addonsDir);
                MeteorClient.LOG.info("[Frankenstein] Created Meteor addons directory at {}", addonsDir.toAbsolutePath());
            }
        } catch (Throwable t) {
            MeteorClient.LOG.error("[Frankenstein] Failed to create Meteor addons directory {}", addonsDir, t);
            recordFailure("meteor-addons", "Meteor Add-ons Folder", "meteor-addons", "discover", t);
            return;
        }

        File dir = addonsDir.toFile();
        File[] jars = dir.listFiles((d, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            MeteorClient.LOG.info("[Frankenstein] Addon directory checked (0 external addon JARs in {})", addonsDir);
            return;
        }

        Arrays.sort(jars, Comparator.comparing(File::getName));
        MeteorClient.LOG.info("[Frankenstein] Found {} external Meteor addon JAR(s) in {}", jars.length, addonsDir);

        List<URL> urls = new ArrayList<>();
        for (File jar : jars) {
            try {
                urls.add(jar.toURI().toURL());
            } catch (Throwable e) {
                MeteorClient.LOG.error("[Frankenstein] Failed to build URL for addon jar {}", jar.getName(), e);
                recordFailure(jar.getName(), jar.getName(), "meteor-addons/" + jar.getName(), "jar-url", e);
            }
        }

        if (urls.isEmpty()) {
            return;
        }

        ClassLoader parent = parentClassLoader != null ? parentClassLoader : AddonManager.class.getClassLoader();
        URLClassLoader addonClassLoader = new URLClassLoader(urls.toArray(new URL[0]), parent);

        for (File jar : jars) {
            try {
                loadAddonJar(jar, addonClassLoader);
            } catch (Throwable t) {
                MeteorClient.LOG.error("[Frankenstein] Failed to load addon jar {}", jar.getName(), t);
                recordFailure(jar.getName(), jar.getName(), "meteor-addons/" + jar.getName(), "jar-load", t);
            }
        }
    }

    private static void loadAddonJar(File jar, ClassLoader classLoader) {
        String source = "meteor-addons/" + jar.getName();
        JsonObject modJson;
        try (JarFile jarFile = new JarFile(jar)) {
            JarEntry entry = jarFile.getJarEntry("fabric.mod.json");
            if (entry == null) {
                MeteorClient.LOG.warn("[Frankenstein] Skipping Meteor addon jar {}: Missing fabric.mod.json", jar.getName());
                recordFailure(jar.getName(), jar.getName(), source, "manifest", "Missing fabric.mod.json");
                return;
            }
            try (InputStreamReader reader = new InputStreamReader(jarFile.getInputStream(entry), StandardCharsets.UTF_8)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                if (parsed == null || !parsed.isJsonObject()) {
                    MeteorClient.LOG.warn("[Frankenstein] Skipping Meteor addon jar {}: fabric.mod.json root is not an object", jar.getName());
                    recordFailure(jar.getName(), jar.getName(), source, "manifest", "fabric.mod.json root is not a JSON object");
                    return;
                }
                modJson = parsed.getAsJsonObject();
            }
        } catch (Throwable t) {
            MeteorClient.LOG.error("[Frankenstein] Failed to read fabric.mod.json from {}", jar.getName(), t);
            recordFailure(jar.getName(), jar.getName(), source, "manifest", t);
            return;
        }

        String id = stringOr(modJson.get("id"), "unknown");
        String name = stringOr(modJson.get("name"), id);

        String[] authors = parseAuthors(modJson.get("authors"));

        String colorStr = null;
        JsonElement customElem = modJson.get("custom");
        if (customElem != null && customElem.isJsonObject()) {
            colorStr = stringOr(customElem.getAsJsonObject().get(MeteorClient.MOD_ID + ":color"), null);
        }

        List<String> entrypointClasses = parseEntrypoints(modJson.get("entrypoints"), "meteor");
        if (entrypointClasses.isEmpty()) {
            return;
        }

        String normalizedId = normalizeModId(id);
        if (normalizedId != null && LOADED_MOD_IDS.contains(normalizedId)) {
            MeteorClient.LOG.info(
                "[Frankenstein] Skipping duplicate Meteor addon '{}' (id='{}') from {} — already loaded",
                name, id, jar.getName()
            );
            return;
        }

        boolean loadedAny = false;
        for (String className : entrypointClasses) {
            if (LOADED_ENTRYPOINTS.contains(className)) {
                MeteorClient.LOG.info(
                    "[Frankenstein] Skipping duplicate Meteor addon entrypoint '{}' from {} — already loaded",
                    className, jar.getName()
                );
                continue;
            }

            try {
                Class<?> klass = Class.forName(className, false, classLoader);
                if (!MeteorAddon.class.isAssignableFrom(klass)) {
                    throw new IllegalArgumentException(
                        "Class " + klass.getName() + " does not extend MeteorAddon"
                    );
                }
                MeteorAddon addon = instantiateAddon(klass);

                addon.name = name;
                addon.authors = authors;
                if (colorStr != null) {
                    try {
                        addon.color.parse(colorStr);
                    } catch (Throwable colorErr) {
                        MeteorClient.LOG.warn("[Frankenstein] Ignoring invalid color '{}' on addon '{}'", colorStr, name, colorErr);
                    }
                }

                LOADED_ENTRYPOINTS.add(className);
                ADDON_IDS.put(addon, id);
                ADDON_SOURCES.put(addon, source);
                ADDONS.add(addon);
                loadedAny = true;
                MeteorClient.LOG.info("[Frankenstein] Loaded external Meteor addon: {} ({})", name, className);
            } catch (Throwable t) {
                MeteorClient.LOG.error("[Frankenstein] Failed to instantiate addon entrypoint {} from {}", className, jar.getName(), t);
                recordFailure(id, name, source, "entrypoint", t);
            }
        }

        if (loadedAny && normalizedId != null) {
            LOADED_MOD_IDS.add(normalizedId);
        }
    }

    public static MeteorAddon instantiateAddon(Class<?> clazz) throws Exception {
        if (clazz == null) {
            throw new IllegalArgumentException("Addon class is null");
        }
        if (!MeteorAddon.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException("Class " + clazz.getName() + " does not extend MeteorAddon");
        }

        try {
            Field instanceField = clazz.getDeclaredField("INSTANCE");
            if (Modifier.isStatic(instanceField.getModifiers())
                && MeteorAddon.class.isAssignableFrom(instanceField.getType())) {
                instanceField.setAccessible(true);
                Object instance = instanceField.get(null);
                if (instance instanceof MeteorAddon addon) {
                    return addon;
                }
            }
        } catch (NoSuchFieldException ignored) {
            // Fall through to no-arg constructor
        }

        Constructor<?> ctor = clazz.getDeclaredConstructor();
        ctor.setAccessible(true);
        return (MeteorAddon) ctor.newInstance();
    }

    public static void registerLoadedAddon(String id, MeteorAddon addon, String source) {
        if (addon == null) {
            return;
        }
        String safeId = nonBlankOr(id, "unknown");
        markModIdSeen(safeId);
        LOADED_ENTRYPOINTS.add(addon.getClass().getName());
        ADDON_IDS.put(addon, safeId);
        ADDON_SOURCES.put(addon, nonBlankOr(source, "unknown"));
        ADDONS.add(addon);
    }

    public static String getAddonId(MeteorAddon addon) {
        if (addon == null) {
            return null;
        }
        return ADDON_IDS.get(addon);
    }

    public static String getAddonSource(MeteorAddon addon) {
        if (addon == null) {
            return "unknown";
        }
        return ADDON_SOURCES.getOrDefault(addon, "unknown");
    }

    public static void recordFailure(String id, String name, String source, String stage, Throwable error) {
        recordFailure(id, name, source, stage, formatError(error));
    }

    public static void recordFailure(String id, String name, String source, String stage, String error) {
        String safeId = nonBlankOr(id, "unknown");
        String safeName = nonBlankOr(name, safeId);
        String safeSource = nonBlankOr(source, "unknown");
        String safeStage = nonBlankOr(stage, "unknown");
        String safeError = nonBlankOr(error, "Unknown error");
        FAILED_ADDONS.add(new AddonFailure(safeId, safeName, safeSource, safeStage, safeError));
    }

    public static void recordFailure(MeteorAddon addon, String stage, Throwable error) {
        recordFailure(addon, stage, formatError(error));
    }

    public static void recordFailure(MeteorAddon addon, String stage, String error) {
        String id = getAddonId(addon);
        if (id == null && addon != null) {
            try {
                id = addon.getPackage();
            } catch (Throwable ignored) {
                id = null;
            }
        }
        String name = addon != null ? addon.name : null;
        recordFailure(id, name, getAddonSource(addon), stage, error);
    }

    public static void resetForTests() {
        ADDONS.clear();
        FAILED_ADDONS.clear();
        LOADED_MOD_IDS.clear();
        LOADED_ENTRYPOINTS.clear();
        ADDON_IDS.clear();
        ADDON_SOURCES.clear();
    }

    private static void markModIdSeen(String id) {
        String normalized = normalizeModId(id);
        if (normalized != null) {
            LOADED_MOD_IDS.add(normalized);
        }
    }

    private static String normalizeModId(String id) {
        if (id == null || id.isBlank() || "unknown".equalsIgnoreCase(id.trim())) {
            return null;
        }
        return id.trim().toLowerCase(Locale.ROOT);
    }

    private static String[] parseAuthors(JsonElement authorsElem) {
        if (authorsElem != null && authorsElem.isJsonArray()) {
            JsonArray arr = authorsElem.getAsJsonArray();
            List<String> list = new ArrayList<>(arr.size());
            for (JsonElement e : arr) {
                if (e.isJsonObject()) {
                    list.add(stringOr(e.getAsJsonObject().get("name"), "Unknown"));
                } else if (e.isJsonPrimitive()) {
                    String author = stringOr(e, null);
                    if (author != null) {
                        list.add(author);
                    }
                }
            }
            if (!list.isEmpty()) {
                return list.toArray(new String[0]);
            }
        }
        return new String[] { "Unknown" };
    }

    private static List<String> parseEntrypoints(JsonElement entrypointsElem, String key) {
        if (entrypointsElem == null || !entrypointsElem.isJsonObject()) {
            return Collections.emptyList();
        }

        JsonElement target = entrypointsElem.getAsJsonObject().get(key);
        if (target == null) {
            return Collections.emptyList();
        }

        List<String> classes = new ArrayList<>();
        if (target.isJsonPrimitive()) {
            String value = stringOr(target, null);
            if (value != null) {
                classes.add(value);
            }
        } else if (target.isJsonObject()) {
            String value = stringOr(target.getAsJsonObject().get("value"), null);
            if (value != null) {
                classes.add(value);
            }
        } else if (target.isJsonArray()) {
            for (JsonElement e : target.getAsJsonArray()) {
                if (e.isJsonPrimitive()) {
                    String value = stringOr(e, null);
                    if (value != null) {
                        classes.add(value);
                    }
                } else if (e.isJsonObject()) {
                    String value = stringOr(e.getAsJsonObject().get("value"), null);
                    if (value != null) {
                        classes.add(value);
                    }
                }
            }
        }
        return classes;
    }

    private static String formatError(Throwable error) {
        if (error == null) {
            return "Unknown error";
        }
        String message = error.getMessage();
        if (message != null && !message.isBlank()) {
            return error.getClass().getSimpleName() + ": " + message;
        }
        return error.getClass().getSimpleName();
    }

    private static String nonBlankOr(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    private static String stringOr(JsonElement element, String fallback) {
        if (element == null || !element.isJsonPrimitive()) {
            return fallback;
        }
        String s = element.getAsString();
        return s == null || s.isBlank() ? fallback : s.trim();
    }
}
