#!/usr/bin/env python3
"""
Compiles 3 distinct Meteor Addons with diverse setting types (Bool, Double, Int, String, Color, Enum).
"""

import os
import subprocess
import zipfile
import json

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADDONS_DIR = os.path.join(ROOT_DIR, "LiquidBounce", "run", "meteor-addons")
BUILD_DIR = os.path.join(ROOT_DIR, "LiquidBounce", "build", "addon_suite_build")
METEOR_CLASSES = os.path.join(ROOT_DIR, "meteor-client", "build", "classes", "java", "main")

ADDONS = [
    {
        "id": "meteor-rejects-addon",
        "name": "Meteor Rejects Addon",
        "authors": ["AntiCope", "MeteorCommunity"],
        "class_name": "meteordevelopment.meteoraddon.rejects.RejectsAddon",
        "jar_name": "meteor-rejects-addon-1.0.0.jar",
        "pkg_dir": "meteordevelopment/meteoraddon/rejects",
        "java_file": "RejectsAddon.java",
        "source": """package meteordevelopment.meteoraddon.rejects;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.settings.*;

public class RejectsAddon extends MeteorAddon {
    public static final Category REJECTS_CAT = new Category("Rejects");

    @Override
    public void onInitialize() {
        Modules.get().add(new AutoGrindModule());
        Modules.get().add(new BoatPhaseModule());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(REJECTS_CAT);
    }

    @Override
    public String getPackage() { return "meteordevelopment.meteoraddon.rejects"; }
    @Override
    public GithubRepo getRepo() { return new GithubRepo("AntiCope", "meteor-rejects"); }
    @Override
    public String getCommit() { return "HEAD"; }

    public static class AutoGrindModule extends Module {
        public enum GrindMode { SAFE, FAST, SILENT }

        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<Double> range = sg.add(new DoubleSetting.Builder().name("range").description("Grind range").defaultValue(4.5).min(1.0).max(10.0).build());
        public final Setting<Boolean> fastBreak = sg.add(new BoolSetting.Builder().name("fast-break").description("Break blocks faster").defaultValue(true).build());
        public final Setting<String> filter = sg.add(new StringSetting.Builder().name("filter").description("Block name filter").defaultValue("diamond_ore").build());
        public final Setting<GrindMode> mode = sg.add(new EnumSetting.Builder<GrindMode>().name("mode").description("Grind execution mode").defaultValue(GrindMode.SAFE).build());

        public AutoGrindModule() {
            super(REJECTS_CAT, "auto-grind", "Automatically breaks and grinds nearby resource blocks.");
        }
    }

    public static class BoatPhaseModule extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<Double> speed = sg.add(new DoubleSetting.Builder().name("speed").description("Phasing speed").defaultValue(2.0).min(0.1).max(5.0).build());
        public final Setting<Boolean> lockPitch = sg.add(new BoolSetting.Builder().name("lock-pitch").description("Lock player pitch while phasing").defaultValue(false).build());

        public BoatPhaseModule() {
            super(Categories.Movement, "boat-phase", "Allows phasing through blocks while in a boat.");
        }
    }
}
"""
    },
    {
        "id": "meteor-villager-roller",
        "name": "Villager Roller Addon",
        "authors": ["Eureka", "RollerTeam"],
        "class_name": "meteordevelopment.meteoraddon.villager.VillagerRollerAddon",
        "jar_name": "meteor-villager-roller-1.0.0.jar",
        "pkg_dir": "meteordevelopment/meteoraddon/villager",
        "java_file": "VillagerRollerAddon.java",
        "source": """package meteordevelopment.meteoraddon.villager;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.settings.*;

public class VillagerRollerAddon extends MeteorAddon {
    public static final Category VILLAGER_CAT = new Category("Villager");

    @Override
    public void onInitialize() {
        Modules.get().add(new VillagerRollerModule());
        Modules.get().add(new AutoRestockModule());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(VILLAGER_CAT);
    }

    @Override
    public String getPackage() { return "meteordevelopment.meteoraddon.villager"; }
    @Override
    public GithubRepo getRepo() { return new GithubRepo("Eureka", "meteor-villager-roller"); }
    @Override
    public String getCommit() { return "HEAD"; }

    public static class VillagerRollerModule extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<Integer> maxCost = sg.add(new IntSetting.Builder().name("max-cost").description("Maximum emerald price").defaultValue(10).min(1).max(64).build());
        public final Setting<String> enchantment = sg.add(new StringSetting.Builder().name("target-enchant").description("Desired enchantment").defaultValue("mending").build());
        public final Setting<Boolean> autoBreakLectern = sg.add(new BoolSetting.Builder().name("auto-break").description("Automatically break lectern").defaultValue(true).build());

        public VillagerRollerModule() {
            super(VILLAGER_CAT, "villager-roller", "Automatically re-rolls villager trades until targeted book is found.");
        }
    }

    public static class AutoRestockModule extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<Boolean> soundAlert = sg.add(new BoolSetting.Builder().name("sound-alert").description("Plays sound on restock").defaultValue(true).build());
        public final Setting<Integer> delay = sg.add(new IntSetting.Builder().name("delay").description("Delay ticks").defaultValue(5).min(1).max(20).build());

        public AutoRestockModule() {
            super(VILLAGER_CAT, "auto-restock", "Monitors and notifies when villager trades have restocked.");
        }
    }
}
"""
    },
    {
        "id": "meteor-combat-plus",
        "name": "Meteor Combat Plus",
        "authors": ["DarkOrbit", "PvpDevs"],
        "class_name": "meteordevelopment.meteoraddon.combatplus.CombatPlusAddon",
        "jar_name": "meteor-combat-plus-1.0.0.jar",
        "pkg_dir": "meteordevelopment/meteoraddon/combatplus",
        "java_file": "CombatPlusAddon.java",
        "source": """package meteordevelopment.meteoraddon.combatplus;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;

public class CombatPlusAddon extends MeteorAddon {
    public static final Category COMBAT_PLUS_CAT = new Category("CombatPlus");

    @Override
    public void onInitialize() {
        Modules.get().add(new SurroundPlusModule());
        Modules.get().add(new CityEspPlusModule());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(COMBAT_PLUS_CAT);
    }

    @Override
    public String getPackage() { return "meteordevelopment.meteoraddon.combatplus"; }
    @Override
    public GithubRepo getRepo() { return new GithubRepo("DarkOrbit", "meteor-combat-plus"); }
    @Override
    public String getCommit() { return "HEAD"; }

    public static class SurroundPlusModule extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<Boolean> predict = sg.add(new BoolSetting.Builder().name("predict").description("Predict crystal explosions").defaultValue(true).build());
        public final Setting<Integer> delayTicks = sg.add(new IntSetting.Builder().name("delay-ticks").description("Tick delay").defaultValue(1).min(0).max(10).build());
        public final Setting<Double> range = sg.add(new DoubleSetting.Builder().name("range").description("Placement range").defaultValue(4.0).min(1.0).max(6.0).build());

        public SurroundPlusModule() {
            super(Categories.Combat, "surround-plus", "Advanced hole surround with sub-tick prediction.");
        }
    }

    public static class CityEspPlusModule extends Module {
        private final SettingGroup sg = settings.getDefaultGroup();
        public final Setting<SettingColor> boxColor = sg.add(new ColorSetting.Builder().name("box-color").description("ESP box color").defaultValue(new SettingColor(255, 50, 50, 180)).build());
        public final Setting<Boolean> tracers = sg.add(new BoolSetting.Builder().name("tracers").description("Render tracers to breakable blocks").defaultValue(true).build());

        public CityEspPlusModule() {
            super(Categories.Render, "city-esp-plus", "Highlights breakable surround obsidian blocks for rapid citying.");
        }
    }
}
"""
    }
]

def build_all_addons():
    os.makedirs(ADDONS_DIR, exist_ok=True)
    os.makedirs(BUILD_DIR, exist_ok=True)

    # Clean old jars from meteor-addons
    for f in os.listdir(ADDONS_DIR):
        if f.endswith(".jar"):
            os.remove(os.path.join(ADDONS_DIR, f))

    built_jars = []

    for addon in ADDONS:
        pkg_path = os.path.join(BUILD_DIR, "src", addon["pkg_dir"])
        classes_path = os.path.join(BUILD_DIR, "classes", addon["id"])
        os.makedirs(pkg_path, exist_ok=True)
        os.makedirs(classes_path, exist_ok=True)

        java_file_path = os.path.join(pkg_path, addon["java_file"])
        with open(java_file_path, "w") as f:
            f.write(addon["source"])

        cmd = [
            "javac",
            "-cp", METEOR_CLASSES,
            "-d", classes_path,
            java_file_path
        ]
        print(f"[*] Compiling {addon['name']}...")
        subprocess.check_call(cmd)

        mod_json = {
            "schemaVersion": 1,
            "id": addon["id"],
            "version": "1.0.0",
            "name": addon["name"],
            "description": f"Live test package for {addon['name']}",
            "authors": addon["authors"],
            "entrypoints": {
                "meteor": [
                    addon["class_name"]
                ]
            },
            "custom": {
                "meteor-client:color": "120,80,255"
            }
        }

        jar_path = os.path.join(ADDONS_DIR, addon["jar_name"])
        with zipfile.ZipFile(jar_path, "w") as jar:
            jar.writestr("fabric.mod.json", json.dumps(mod_json, indent=2))
            for root, _, files in os.walk(classes_path):
                for file in files:
                    full_path = os.path.join(root, file)
                    rel_path = os.path.relpath(full_path, classes_path)
                    jar.write(full_path, rel_path)

        print(f"[+] Built and installed: {jar_path}")
        built_jars.append(jar_path)

    print(f"\n[+] Successfully built all {len(built_jars)} Meteor Addons in {ADDONS_DIR}")
    return built_jars

if __name__ == "__main__":
    build_all_addons()
