#!/usr/bin/env python3
"""
MeteorBounce Architectural & Codebase Analyzer
Scans source tree, mixins, access wideners, and module configurations.
"""

import os
import json
import re

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

def analyze_codebase():
    print("=" * 65)
    print("MeteorBounce Architectural & Codebase Analysis")
    print("=" * 65)

    stats = {
        "kotlin_files": 0,
        "kotlin_lines": 0,
        "java_files": 0,
        "java_lines": 0,
        "json_files": 0,
        "json_lines": 0,
        "mixins": 0,
        "access_wideners": 0,
    }

    subprojects = {
        "LiquidBounce": os.path.join(ROOT_DIR, "LiquidBounce", "src"),
        "meteor-client": os.path.join(ROOT_DIR, "meteor-client", "src"),
        "Wurst7": os.path.join(ROOT_DIR, "Wurst7", "src"),
    }

    project_metrics = {}

    for name, path in subprojects.items():
        if not os.path.exists(path):
            continue
        p_stats = {"kt_files": 0, "kt_lines": 0, "java_files": 0, "java_lines": 0}
        for root, _, files in os.walk(path):
            for f in files:
                fpath = os.path.join(root, f)
                if f.endswith(".kt"):
                    p_stats["kt_files"] += 1
                    with open(fpath, "r", encoding="utf-8", errors="replace") as fh:
                        p_stats["kt_lines"] += sum(1 for _ in fh)
                elif f.endswith(".java"):
                    p_stats["java_files"] += 1
                    with open(fpath, "r", encoding="utf-8", errors="replace") as fh:
                        p_stats["java_lines"] += sum(1 for _ in fh)
        project_metrics[name] = p_stats

    print("\n[+] Source Code Volume by Component:")
    total_lines = 0
    total_files = 0
    for name, p_stats in project_metrics.items():
        sub_total = p_stats["kt_lines"] + p_stats["java_lines"]
        sub_files = p_stats["kt_files"] + p_stats["java_files"]
        total_lines += sub_total
        total_files += sub_files
        print(f" - {name:<15}: {sub_files:>4} source files | {sub_total:>6} lines (KT: {p_stats['kt_lines']}, Java: {p_stats['java_lines']})")

    print(f" -> TOTAL CODEBASE : {total_files:>4} source files | {total_lines:>6} total lines")

    # Analyze Mixins
    mixin_configs = [
        os.path.join(ROOT_DIR, "LiquidBounce", "src", "main", "resources", "liquidbounce.mixins.json"),
        os.path.join(ROOT_DIR, "LiquidBounce", "src", "main", "resources", "meteor-bridge.mixins.json"),
        os.path.join(ROOT_DIR, "LiquidBounce", "src", "main", "resources", "wurst-bridge.mixins.json"),
    ]

    total_mixins = 0
    print("\n[+] Mixin Architecture Audit:")
    for mc in mixin_configs:
        if os.path.exists(mc):
            with open(mc, "r", encoding="utf-8") as fh:
                data = json.load(fh)
                m_list = data.get("mixins", []) + data.get("client", []) + data.get("server", [])
                total_mixins += len(m_list)
                print(f" - {os.path.basename(mc):<26}: {len(m_list):>3} mixins declared (package: {data.get('package')})")
    print(f" -> Total Active Mixins: {total_mixins}")

    # Analyze AccessWidener
    aw_path = os.path.join(ROOT_DIR, "LiquidBounce", "src", "main", "resources", "liquidbounce.accesswidener")
    if os.path.exists(aw_path):
        with open(aw_path, "r", encoding="utf-8") as fh:
            aw_lines = [l.strip() for l in fh if l.strip() and not l.startswith("#")]
        classes = sum(1 for l in aw_lines if l.startswith("accessible class"))
        methods = sum(1 for l in aw_lines if l.startswith("accessible method") or l.startswith("extendable method"))
        fields = sum(1 for l in aw_lines if l.startswith("accessible field") or l.startswith("mutable field"))
        print("\n[+] AccessWidener Audit:")
        print(f" - Total Injections : {len(aw_lines)} directives")
        print(f" - Classes Widened  : {classes}")
        print(f" - Methods Exposed  : {methods}")
        print(f" - Fields Made Mut  : {fields}")

    # Analyze Localization Coverage
    lang_path = os.path.join(ROOT_DIR, "LiquidBounce", "src", "main", "resources", "resources", "liquidbounce", "lang", "en_us.json")
    if os.path.exists(lang_path):
        with open(lang_path, "r", encoding="utf-8") as fh:
            lang_data = json.load(fh)
        modules_desc = sum(1 for k in lang_data.keys() if ".module." in k and k.endswith(".description"))
        commands_desc = sum(1 for k in lang_data.keys() if ".command." in k and k.endswith(".description"))
        print("\n[+] Localization & Documentation Coverage:")
        print(f" - Total en_us Keys  : {len(lang_data)}")
        print(f" - Module Tooltips   : {modules_desc} localized module descriptions")
        print(f" - Command Help Texts: {commands_desc} localized command descriptions")

    print("\n" + "=" * 65)

if __name__ == "__main__":
    analyze_codebase()
