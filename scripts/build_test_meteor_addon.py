#!/usr/bin/env python3
"""
Compiles and packages a functional Meteor Addon JAR to test AddonManager folder loading.
"""

import os
import subprocess
import zipfile
import shutil
import json

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADDONS_DIR = os.path.join(ROOT_DIR, "LiquidBounce", "run", "meteor-addons")
BUILD_DIR = os.path.join(ROOT_DIR, "LiquidBounce", "build", "addon_build")

JAVA_CODE = """package meteordevelopment.meteoraddon.sample;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Categories;

public class SampleAddon extends MeteorAddon {

    public static final Category SAMPLE_CATEGORY = new Category("SampleAddon");

    @Override
    public void onInitialize() {
        Modules.get().add(new SampleAutoTotemModule());
        Modules.get().add(new SampleStashHunterModule());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(SAMPLE_CATEGORY);
    }

    @Override
    public String getPackage() {
        return "meteordevelopment.meteoraddon.sample";
    }

    @Override
    public GithubRepo getRepo() {
        return new GithubRepo("MeteorDevelopment", "meteor-addon-template");
    }

    @Override
    public String getCommit() {
        return "HEAD";
    }

    public static class SampleAutoTotemModule extends Module {
        public SampleAutoTotemModule() {
            super(Categories.Combat, "sample-auto-totem", "Auto totem enhancement from Meteor Addon.");
        }
    }

    public static class SampleStashHunterModule extends Module {
        public SampleStashHunterModule() {
            super(Categories.World, "sample-stash-hunter", "Automated stash hunter from Meteor Addon.");
        }
    }
}
"""

FABRIC_MOD_JSON = {
    "schemaVersion": 1,
    "id": "sample-meteor-addon",
    "version": "1.0.0",
    "name": "Sample Meteor Addon",
    "description": "Live tested external Meteor Addon",
    "authors": ["MeteorCommunity"],
    "entrypoints": {
        "meteor": [
            "meteordevelopment.meteoraddon.sample.SampleAddon"
        ]
    },
    "custom": {
        "meteor-client:color": "100,200,255"
    }
}

def build_addon():
    os.makedirs(ADDONS_DIR, exist_ok=True)
    os.makedirs(BUILD_DIR, exist_ok=True)

    src_dir = os.path.join(BUILD_DIR, "src", "meteordevelopment", "meteoraddon", "sample")
    classes_dir = os.path.join(BUILD_DIR, "classes")
    os.makedirs(src_dir, exist_ok=True)
    os.makedirs(classes_dir, exist_ok=True)

    java_file = os.path.join(src_dir, "SampleAddon.java")
    with open(java_file, "w") as f:
        f.write(JAVA_CODE)

    # Classpath
    meteor_classes = os.path.join(ROOT_DIR, "meteor-client", "build", "classes", "java", "main")
    
    cmd = [
        "javac",
        "-cp", meteor_classes,
        "-d", classes_dir,
        java_file
    ]
    print(f"[*] Compiling test addon: {' '.join(cmd)}")
    subprocess.check_call(cmd)

    jar_path = os.path.join(ADDONS_DIR, "sample-meteor-addon-1.0.0.jar")
    with zipfile.ZipFile(jar_path, "w") as jar:
        # Add fabric.mod.json
        jar.writestr("fabric.mod.json", json.dumps(FABRIC_MOD_JSON, indent=2))

        # Add compiled classes
        for root, _, files in os.walk(classes_dir):
            for file in files:
                full_path = os.path.join(root, file)
                rel_path = os.path.relpath(full_path, classes_dir)
                jar.write(full_path, rel_path)

    print(f"[+] Successfully built and installed test Meteor Addon to: {jar_path}")
    return jar_path

if __name__ == "__main__":
    build_addon()
