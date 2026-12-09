/*
 * Headless-sandbox patch of Wurst's Fabric AddonManager for the Frankenstein merge.
 *
 * Preserves upstream public API (`init()`, `getAddons()`) while isolating every
 * Fabric `"wurst"` entrypoint during instantiation and `onInitialize()`, removing
 * crashed addons from `addons`, recording per-addon failures in
 * `WurstAddonFolderLoader`, and snapshotting `WurstClient.INSTANCE.getHax()`
 * before/after each addon for exact per-addon hack attribution.
 */
package net.wurstclient.addons;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.Person;
import net.wurstclient.WurstClient;
import net.wurstclient.hack.Hack;
import net.wurstclient.hack.HackList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class AddonManager {

    private static final Logger LOG = LoggerFactory.getLogger("WurstAddonManager");
    private static final List<WurstAddon> addons = new CopyOnWriteArrayList<>();
    private static volatile boolean initialized;

    private AddonManager() {}

    public static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        List<EntrypointContainer<WurstAddon>> containers;
        try {
            containers = FabricLoader.getInstance().getEntrypointContainers("wurst", WurstAddon.class);
        } catch (Throwable t) {
            LOG.error("[Frankenstein] Failed to query Fabric 'wurst' entrypoints", t);
            WurstAddonFolderLoader.recordFailure("fabric-wurst-addons", "Wurst Fabric Add-ons", "fabric", "discover", t);
            return;
        }

        initFromContainers(containers, () -> {
            HackList hax = WurstClient.INSTANCE.getHax();
            return hax != null ? hax.getAllHax() : Collections.emptyList();
        });
    }

    public static synchronized void initFromContainers(
        List<EntrypointContainer<WurstAddon>> containers,
        Supplier<Collection<Hack>> hackSnapshotSupplier
    ) {
        if (containers == null || containers.isEmpty()) {
            return;
        }

        List<WurstAddon> candidates = loadAddons(containers);
        initializeAddons(candidates, hackSnapshotSupplier);

        if (!addons.isEmpty()) {
            String loadedNames = addons.stream()
                .map(a -> nonBlankOr(a.name, nonBlankOr(a.id, a.getClass().getSimpleName())))
                .collect(Collectors.joining(", "));
            System.out.println("[Wurst] Loaded " + addons.size() + " addon(s): " + loadedNames);
        }
    }

    private static List<WurstAddon> loadAddons(List<EntrypointContainer<WurstAddon>> containers) {
        List<WurstAddon> candidates = new ArrayList<>();
        for (EntrypointContainer<WurstAddon> container : containers) {
            if (container == null) {
                continue;
            }
            ModContainer provider = null;
            ModMetadata metadata = null;
            try {
                provider = container.getProvider();
                metadata = provider != null ? provider.getMetadata() : null;
            } catch (Throwable t) {
                LOG.error("[Frankenstein] Failed reading metadata for Fabric Wurst addon", t);
                WurstAddonFolderLoader.recordFailure("unknown", "Unknown Wurst Add-on", "fabric", "manifest", t);
                continue;
            }

            String id = metadata != null ? nonBlankOr(metadata.getId(), "unknown") : "unknown";
            String name = metadata != null ? nonBlankOr(metadata.getName(), id) : id;
            Version ver = metadata != null ? metadata.getVersion() : null;
            String version = ver != null ? nonBlankOr(ver.getFriendlyString(), "unknown") : "unknown";
            String[] authors = extractAuthors(metadata);

            WurstAddon addon;
            try {
                addon = container.getEntrypoint();
            } catch (Throwable t) {
                LOG.error("[Frankenstein] Failed to instantiate Fabric Wurst addon '{}' ({})", name, id, t);
                WurstAddonFolderLoader.recordFailure(id, name, "fabric", "entrypoint", t);
                continue;
            }

            if (addon == null) {
                LOG.error("[Frankenstein] Fabric Wurst addon '{}' ({}) returned null entrypoint", name, id);
                WurstAddonFolderLoader.recordFailure(id, name, "fabric", "entrypoint", "Entrypoint returned null");
                continue;
            }

            addon.id = id;
            addon.name = name;
            addon.version = version;
            addon.authors = authors;

            addons.add(addon);
            candidates.add(addon);
        }
        return candidates;
    }

    private static void initializeAddons(
        List<WurstAddon> candidates,
        Supplier<Collection<Hack>> hackSnapshotSupplier
    ) {
        for (WurstAddon addon : candidates) {
            String displayName = nonBlankOr(addon.name, nonBlankOr(addon.id, addon.getClass().getSimpleName()));
            Set<Class<? extends Hack>> hacksBefore = safeHackSnapshot(hackSnapshotSupplier);
            try {
                addon.onInitialize();
            } catch (Throwable t) {
                LOG.error(
                    "[Frankenstein] Fabric Wurst addon '{}' ({}) failed during onInitialize(); isolating addon.",
                    displayName, addon.id, t
                );
                addons.remove(addon);
                WurstAddonFolderLoader.recordFailure(addon.id, displayName, "fabric", "initialize", t);
                attributeNewHacks(hacksBefore, safeHackSnapshot(hackSnapshotSupplier), displayName);
                continue;
            }

            attributeNewHacks(hacksBefore, safeHackSnapshot(hackSnapshotSupplier), displayName);
        }
    }

    public static List<WurstAddon> getAddons() {
        return Collections.unmodifiableList(addons);
    }

    public static synchronized void resetForTests() {
        addons.clear();
        initialized = false;
    }

    private static Set<Class<? extends Hack>> safeHackSnapshot(Supplier<Collection<Hack>> supplier) {
        if (supplier == null) {
            return Collections.emptySet();
        }
        try {
            return WurstAddonFolderLoader.snapshotHackClasses(supplier.get());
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
                WurstAddonFolderLoader.registerHackAttribution(hackClass, addonName);
            }
        }
    }

    private static String[] extractAuthors(ModMetadata metadata) {
        if (metadata == null) {
            return new String[] { "Unknown" };
        }
        Collection<Person> rawAuthors = metadata.getAuthors();
        if (rawAuthors == null || rawAuthors.isEmpty()) {
            return new String[] { "Unknown" };
        }
        List<String> names = new ArrayList<>(rawAuthors.size());
        for (Person person : rawAuthors) {
            if (person != null) {
                String personName = nonBlankOr(person.getName(), null);
                if (personName != null) {
                    names.add(personName);
                }
            }
        }
        return names.isEmpty() ? new String[] { "Unknown" } : names.toArray(new String[0]);
    }

    private static String nonBlankOr(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }
}
