/*
 * Headless-sandbox Wurst add-on folder loader and hack attribution registry.
 *
 * Scans `<gameDir>/wurst-addons/` for external Wurst add-on JARs, instantiates
 * Java and Kotlin `object` entrypoints, isolates per-addon failures, and tracks
 * which Hack classes were contributed by Fabric or folder Wurst add-ons so the
 * LiquidBounce ClickGUI attributes them accurately.
 */
package net.wurstclient.addons;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.wurstclient.WurstClient;
import net.wurstclient.hack.Hack;
import net.wurstclient.hack.HackList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

public final class WurstAddonFolderLoader {

    public record AddonFailure(
        String id,
        String name,
        String source,
        String stage,
        String error
    ) {}

    private static final Logger LOG = LoggerFactory.getLogger("WurstAddonFolderLoader");

    public static final List<WurstAddon> LOADED_FOLDER_ADDONS = new CopyOnWriteArrayList<>();
    public static final List<AddonFailure> FAILED_ADDONS = new CopyOnWriteArrayList<>();
    public static final Map<Class<? extends Hack>, String> HACK_CLASS_TO_ADDON_NAME = new ConcurrentHashMap<>();

    private WurstAddonFolderLoader() {}

    public static List<WurstAddon> getLoadedAddons() {
        return Collections.unmodifiableList(LOADED_FOLDER_ADDONS);
    }

    public static List<AddonFailure> getFailedAddons() {
        return Collections.unmodifiableList(FAILED_ADDONS);
    }

    public static String getAddonNameForHack(Hack hack) {
        if (hack == null) {
            return null;
        }
        return HACK_CLASS_TO_ADDON_NAME.get(hack.getClass());
    }

    public static String getAddonNameForHackClass(Class<? extends Hack> hackClass) {
        if (hackClass == null) {
            return null;
        }
        return HACK_CLASS_TO_ADDON_NAME.get(hackClass);
    }

    public static void registerHackAttribution(Class<? extends Hack> hackClass, String addonName) {
        if (hackClass == null || addonName == null || addonName.isBlank()) {
            return;
        }
        HACK_CLASS_TO_ADDON_NAME.put(hackClass, addonName.trim());
    }

    public static Set<Class<? extends Hack>> snapshotHackClasses(HackList hackList) {
        if (hackList == null) {
            return Collections.emptySet();
        }
        try {
            return snapshotHackClasses(hackList.getAllHax());
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
    }

    public static Set<Class<? extends Hack>> snapshotHackClasses(Collection<Hack> hacks) {
        if (hacks == null || hacks.isEmpty()) {
            return Collections.emptySet();
        }
        Set<Class<? extends Hack>> classes = new HashSet<>(hacks.size());
        for (Hack hack : hacks) {
            if (hack != null) {
                classes.add(hack.getClass());
            }
        }
        return classes;
    }

    public static void recordFabricAddonAttribution(
        Set<Class<? extends Hack>> hacksBefore,
        HackList hackList
    ) {
        if (hackList == null) {
            return;
        }
        List<WurstAddon> fabricAddons;
        try {
            fabricAddons = AddonManager.getAddons();
        } catch (Throwable ignored) {
            return;
        }
        if (fabricAddons == null || fabricAddons.isEmpty()) {
            return;
        }

        Set<Class<? extends Hack>> baseline = hacksBefore != null ? hacksBefore : Collections.emptySet();
        Set<Class<? extends Hack>> hacksAfter = snapshotHackClasses(hackList);
        for (Class<? extends Hack> hackClass : hacksAfter) {
            if (baseline.contains(hackClass)) {
                continue;
            }
            String owner = resolveFabricAddonOwner(hackClass, fabricAddons);
            if (owner != null) {
                HACK_CLASS_TO_ADDON_NAME.putIfAbsent(hackClass, owner);
            }
        }
    }

    public static void loadFolderAddons() {
        Path gameDir;
        try {
            gameDir = FabricLoader.getInstance().getGameDir();
        } catch (Throwable t) {
            LOG.error("[Frankenstein] Could not resolve gameDir for wurst-addons folder", t);
            recordFailure("wurst-addons", "Wurst Add-ons Folder", "wurst-addons", "discover", t);
            return;
        }

        Collection<WurstAddon> fabricAddons;
        try {
            fabricAddons = AddonManager.getAddons();
        } catch (Throwable ignored) {
            fabricAddons = Collections.emptyList();
        }

        loadFolderAddons(
            gameDir.resolve("wurst-addons"),
            Thread.currentThread().getContextClassLoader(),
            fabricAddons,
            () -> {
                HackList hax = WurstClient.INSTANCE.getHax();
                return hax != null ? hax.getAllHax() : Collections.emptyList();
            }
        );
    }

    public static void loadFolderAddons(
        Path addonsDir,
        ClassLoader parentClassLoader,
        Collection<WurstAddon> alreadyLoaded,
        Supplier<Collection<Hack>> hackSnapshotSupplier
    ) {
        try {
            if (!Files.exists(addonsDir)) {
                Files.createDirectories(addonsDir);
                LOG.info("[Frankenstein] Created Wurst addons directory at {}", addonsDir.toAbsolutePath());
            }
        } catch (Throwable t) {
            LOG.error("[Frankenstein] Failed to create Wurst addons directory {}", addonsDir, t);
            recordFailure("wurst-addons", "Wurst Add-ons Folder", "wurst-addons", "discover", t);
            return;
        }

        File dir = addonsDir.toFile();
        File[] jars = dir.listFiles((d, name) -> name.endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            LOG.info("[Frankenstein] Wurst addon directory checked (0 external addon JARs in {})", addonsDir);
            return;
        }

        Arrays.sort(jars, Comparator.comparing(File::getName));
        LOG.info("[Frankenstein] Found {} external Wurst addon JAR(s) in {}", jars.length, addonsDir);

        Set<String> seenIds = new HashSet<>();
        Set<String> seenEntrypoints = new HashSet<>();
        collectSeenAddons(alreadyLoaded, seenIds, seenEntrypoints);
        collectSeenAddons(LOADED_FOLDER_ADDONS, seenIds, seenEntrypoints);

        List<URL> urls = new ArrayList<>();
        for (File jar : jars) {
            try {
                urls.add(jar.toURI().toURL());
            } catch (Throwable e) {
                LOG.error("[Frankenstein] Failed to build URL for Wurst addon jar {}", jar.getName(), e);
                recordFailure(jar.getName(), jar.getName(), "wurst-addons/" + jar.getName(), "jar-url", e);
            }
        }

        if (urls.isEmpty()) {
            return;
        }

        ClassLoader parent = parentClassLoader != null
            ? parentClassLoader
            : WurstAddonFolderLoader.class.getClassLoader();
        URLClassLoader addonClassLoader = new URLClassLoader(urls.toArray(new URL[0]), parent);

        for (File jar : jars) {
            try {
                loadAddonJar(jar, addonClassLoader, seenIds, seenEntrypoints, hackSnapshotSupplier);
            } catch (Throwable t) {
                LOG.error("[Frankenstein] Failed to load Wurst addon jar {}", jar.getName(), t);
                recordFailure(jar.getName(), jar.getName(), "wurst-addons/" + jar.getName(), "jar-load", t);
            }
        }
    }

    private static void loadAddonJar(
        File jar,
        ClassLoader classLoader,
        Set<String> seenIds,
        Set<String> seenEntrypoints,
        Supplier<Collection<Hack>> hackSnapshotSupplier
    ) {
        String source = "wurst-addons/" + jar.getName();
        JsonObject modJson;
        try (JarFile jarFile = new JarFile(jar)) {
            JarEntry entry = jarFile.getJarEntry("fabric.mod.json");
            if (entry == null) {
                LOG.warn("[Frankenstein] Skipping Wurst addon jar {}: Missing fabric.mod.json", jar.getName());
                recordFailure(jar.getName(), jar.getName(), source, "manifest", "Missing fabric.mod.json");
                return;
            }
            try (InputStreamReader reader = new InputStreamReader(jarFile.getInputStream(entry), StandardCharsets.UTF_8)) {
                JsonElement parsed = JsonParser.parseReader(reader);
                if (parsed == null || !parsed.isJsonObject()) {
                    LOG.warn("[Frankenstein] Skipping Wurst addon jar {}: fabric.mod.json root is not an object", jar.getName());
                    recordFailure(jar.getName(), jar.getName(), source, "manifest", "fabric.mod.json root is not a JSON object");
                    return;
                }
                modJson = parsed.getAsJsonObject();
            }
        } catch (Throwable t) {
            LOG.error("[Frankenstein] Failed to read fabric.mod.json from {}", jar.getName(), t);
            recordFailure(jar.getName(), jar.getName(), source, "manifest", t);
            return;
        }

        String id = stringOr(modJson.get("id"), "unknown");
        String name = stringOr(modJson.get("name"), id);
        String version = stringOr(modJson.get("version"), "unknown");
        String[] authors = parseAuthors(modJson.get("authors"));

        List<String> entrypointClasses = parseEntrypoints(modJson.get("entrypoints"), "wurst");
        if (entrypointClasses.isEmpty()) {
            return;
        }

        String normalizedId = normalizeModId(id);
        if (normalizedId != null && seenIds.contains(normalizedId)) {
            LOG.info(
                "[Frankenstein] Skipping duplicate Wurst addon '{}' (id='{}') from {} — already loaded",
                name, id, jar.getName()
            );
            return;
        }

        boolean loadedAny = false;
        for (String className : entrypointClasses) {
            if (seenEntrypoints.contains(className)) {
                LOG.info(
                    "[Frankenstein] Skipping duplicate Wurst addon entrypoint '{}' from {} — already loaded",
                    className, jar.getName()
                );
                continue;
            }

            WurstAddon addon;
            try {
                Class<?> klass = Class.forName(className, false, classLoader);
                if (!WurstAddon.class.isAssignableFrom(klass)) {
                    throw new IllegalArgumentException(
                        "Class " + klass.getName() + " does not extend WurstAddon"
                    );
                }
                addon = instantiateAddon(klass);
            } catch (Throwable t) {
                LOG.error("[Frankenstein] Failed to instantiate Wurst addon entrypoint {} from {}", className, jar.getName(), t);
                recordFailure(id, name, source, "entrypoint", t);
                continue;
            }

            addon.id = id;
            addon.name = name;
            addon.version = version;
            addon.authors = authors;

            Set<Class<? extends Hack>> hacksBefore = safeSnapshot(hackSnapshotSupplier);
            try {
                addon.onInitialize();
            } catch (Throwable t) {
                LOG.error("[Frankenstein] Wurst addon '{}' ({}) failed during onInitialize()", name, className, t);
                recordFailure(id, name, source, "initialize", t);
                attributeNewHacks(hacksBefore, safeSnapshot(hackSnapshotSupplier), name);
                continue;
            }

            attributeNewHacks(hacksBefore, safeSnapshot(hackSnapshotSupplier), name);
            seenEntrypoints.add(className);
            LOADED_FOLDER_ADDONS.add(addon);
            loadedAny = true;
            LOG.info("[Frankenstein] Loaded external Wurst addon: {} {} ({})", name, version, className);
        }

        if (loadedAny && normalizedId != null) {
            seenIds.add(normalizedId);
        }
    }

    public static WurstAddon instantiateAddon(Class<?> clazz) throws Exception {
        if (clazz == null) {
            throw new IllegalArgumentException("Addon class is null");
        }
        if (!WurstAddon.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException("Class " + clazz.getName() + " does not extend WurstAddon");
        }

        try {
            Field instanceField = clazz.getDeclaredField("INSTANCE");
            if (Modifier.isStatic(instanceField.getModifiers())
                && WurstAddon.class.isAssignableFrom(instanceField.getType())) {
                instanceField.setAccessible(true);
                Object instance = instanceField.get(null);
                if (instance instanceof WurstAddon addon) {
                    return addon;
                }
            }
        } catch (NoSuchFieldException ignored) {
            // Fall through to no-arg constructor
        }

        Constructor<?> ctor = clazz.getDeclaredConstructor();
        ctor.setAccessible(true);
        return (WurstAddon) ctor.newInstance();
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

    public static void resetForTests() {
        LOADED_FOLDER_ADDONS.clear();
        FAILED_ADDONS.clear();
        HACK_CLASS_TO_ADDON_NAME.clear();
    }

    private static Set<Class<? extends Hack>> safeSnapshot(Supplier<Collection<Hack>> supplier) {
        if (supplier == null) {
            return Collections.emptySet();
        }
        try {
            return snapshotHackClasses(supplier.get());
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
    }

    private static void attributeNewHacks(
        Set<Class<? extends Hack>> before,
        Set<Class<? extends Hack>> after,
        String addonName
    ) {
        for (Class<? extends Hack> hackClass : after) {
            if (!before.contains(hackClass)) {
                HACK_CLASS_TO_ADDON_NAME.put(hackClass, addonName);
            }
        }
    }

    private static void collectSeenAddons(
        Collection<WurstAddon> addons,
        Set<String> seenIds,
        Set<String> seenEntrypoints
    ) {
        if (addons == null) {
            return;
        }
        for (WurstAddon addon : addons) {
            if (addon == null) {
                continue;
            }
            String normalizedId = normalizeModId(addon.id);
            if (normalizedId != null) {
                seenIds.add(normalizedId);
            }
            seenEntrypoints.add(addon.getClass().getName());
        }
    }

    private static String resolveFabricAddonOwner(Class<? extends Hack> hackClass, List<WurstAddon> fabricAddons) {
        if (fabricAddons.size() == 1) {
            WurstAddon sole = fabricAddons.get(0);
            return nonBlankOr(sole.name, nonBlankOr(sole.id, sole.getClass().getSimpleName()));
        }

        URL hackLocation = codeSourceLocation(hackClass);
        if (hackLocation != null) {
            String hackLocationStr = hackLocation.toExternalForm();
            for (WurstAddon addon : fabricAddons) {
                URL addonLocation = codeSourceLocation(addon.getClass());
                if (addonLocation != null && hackLocationStr.equals(addonLocation.toExternalForm())) {
                    return nonBlankOr(addon.name, nonBlankOr(addon.id, addon.getClass().getSimpleName()));
                }
            }
        }

        String hackPkg = hackClass.getPackageName();
        WurstAddon bestMatch = null;
        int bestPrefixLen = -1;
        for (WurstAddon addon : fabricAddons) {
            String addonPkg = addon.getClass().getPackageName();
            if (!addonPkg.isEmpty() && (hackPkg.equals(addonPkg) || hackPkg.startsWith(addonPkg + "."))) {
                if (addonPkg.length() > bestPrefixLen) {
                    bestPrefixLen = addonPkg.length();
                    bestMatch = addon;
                }
            }
        }
        if (bestMatch != null) {
            return nonBlankOr(bestMatch.name, nonBlankOr(bestMatch.id, bestMatch.getClass().getSimpleName()));
        }

        return fabricAddons.stream()
            .map(a -> nonBlankOr(a.name, nonBlankOr(a.id, a.getClass().getSimpleName())))
            .collect(Collectors.joining(", "));
    }

    private static URL codeSourceLocation(Class<?> clazz) {
        try {
            ProtectionDomain pd = clazz.getProtectionDomain();
            CodeSource cs = pd != null ? pd.getCodeSource() : null;
            return cs != null ? cs.getLocation() : null;
        } catch (Throwable ignored) {
            return null;
        }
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

    private static String normalizeModId(String id) {
        if (id == null || id.isBlank() || "unknown".equalsIgnoreCase(id.trim())) {
            return null;
        }
        return id.trim().toLowerCase(Locale.ROOT);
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
