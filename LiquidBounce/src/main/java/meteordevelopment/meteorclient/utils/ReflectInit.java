/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteorclient).
 * Copyright (c) Meteor Development.
 *
 * Headless sandbox patch for the Frankenstein merge.
 * Unlike upstream, a failing init task no longer aborts the remaining tasks:
 * GUI/asset-dependent initializers (icons, themes) cannot work without Meteor's
 * assets and render mixins, so failures are logged and skipped instead.
 */

package meteordevelopment.meteorclient.utils;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.addons.AddonManager;
import org.reflections.Reflections;
import org.reflections.scanners.Scanners;
import org.reflections.util.ConfigurationBuilder;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

public class ReflectInit {
    private record AddonReflections(MeteorAddon addon, Reflections reflections) {}

    private static final List<AddonReflections> reflections = new CopyOnWriteArrayList<>();

    private ReflectInit() {
    }

    public static void registerPackages() {
        for (MeteorAddon addon : new ArrayList<>(AddonManager.ADDONS)) {
            registerPackage(addon);
        }
    }

    public static void registerPackage(MeteorAddon addon) {
        if (addon == null) return;
        Reflections scanned = scanAddon(addon);
        if (scanned != null) {
            reflections.removeIf(entry -> entry.addon() == addon);
            reflections.add(new AddonReflections(addon, scanned));
        }
    }

    public static void unregisterAddon(MeteorAddon addon) {
        if (addon == null) return;
        reflections.removeIf(entry -> entry.addon() == addon);
    }

    public static void resetForTests() {
        reflections.clear();
    }

    private static Reflections scanAddon(MeteorAddon addon) {
        try {
            String pkg = addon.getPackage();
            if (pkg == null || pkg.isBlank()) return null;
            ConfigurationBuilder config = new ConfigurationBuilder()
                .forPackage(pkg, addon.getClass().getClassLoader())
                .setScanners(Scanners.MethodsAnnotated);
            if (config.getUrls() == null || config.getUrls().isEmpty()) {
                return null;
            }
            return new Reflections(config);
        } catch (AbstractMethodError e) {
            throw new RuntimeException("Addon \"%s\" is too old and cannot be ran.".formatted(addon.name), e);
        }
    }

    public static void init(Class<? extends Annotation> annotation) {
        for (AddonReflections entry : reflections) {
            Reflections reflection = entry.reflections();
            Set<Method> initTasks;
            try {
                initTasks = reflection.getMethodsAnnotatedWith(annotation);
            } catch (Throwable t) {
                // Headless: a class shadowed by a sandbox stub can make descriptor
                // resolution fail; skip that package instead of killing init.
                MeteorClient.LOG.warn("[Frankenstein] Failed to resolve @{} tasks: {}", annotation.getSimpleName(), t.toString());
                continue;
            }
            if (initTasks == null) continue;

            Map<Class<?>, List<Method>> byClass = initTasks.stream().collect(Collectors.groupingBy(Method::getDeclaringClass));
            Set<Method> left = new HashSet<>(initTasks);

            for (Method m; (m = left.stream().findAny().orElse(null)) != null; ) {
                reflectInit(m, annotation, left, byClass);
            }
        }
    }

    private static <T extends Annotation> void reflectInit(Method task, Class<T> annotation, Set<Method> left, Map<Class<?>, List<Method>> byClass) {
        left.remove(task);

        for (Class<?> clazz : getDependencies(task, annotation)) {
            for (Method m : byClass.getOrDefault(clazz, Collections.emptyList())) {
                if (left.contains(m)) {
                    reflectInit(m, annotation, left, byClass);
                }
            }
        }

        try {
            task.invoke(null);
        } catch (Throwable e) {
            // Headless: log and continue with the remaining init tasks.
            // Unwrap InvocationTargetException so the log shows the real cause.
            Throwable cause = (e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null)
                ? e.getCause() : e;
            MeteorClient.LOG.error(
                "[Frankenstein] Skipping failed @{} task '{}.{}': {}",
                annotation.getSimpleName(), task.getDeclaringClass().getSimpleName(), task.getName(), cause.toString()
            );
        }
    }

    private static <T extends Annotation> Class<?>[] getDependencies(Method task, Class<T> annotation) {
        T init = task.getAnnotation(annotation);

        return switch (init) {
            case PreInit pre -> pre.dependencies();
            case PostInit post -> post.dependencies();
            case null -> new Class<?>[]{};
            default -> new Class<?>[]{};
        };
    }
}
