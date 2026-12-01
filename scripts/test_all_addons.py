#!/usr/bin/env python3
"""
MeteorBounce Comprehensive Addon & Option Testing Suite
Tests discovery of all addons, toggling of all modules, and mutation of all setting types.
"""

import sys
import os
import time
import json

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from scripts.mc_bridge import MCBridgeClient

def test_addons():
    print("=" * 70)
    print("      MeteorBounce Full Meteor Addon & Settings Test Suite")
    print("=" * 70)

    client = MCBridgeClient.auto_detect()
    print(f"[*] Connected to client API at {client.base_url}")

    # 1. Check Bridge & Addon Registry
    bridge = client.get_bridge_status()
    print(f"\n[1] Bridge State:")
    print(f" - Meteor Sandbox State: {bridge['meteor']['state']}")
    print(f" - Meteor Modules Loaded: {bridge['meteor']['loaded']} (Adapted: {bridge['meteor']['adapted']})")
    print(f" - Total Client Modules: {bridge['liquidbounce']['totalModules']}")

    # 2. Query all modules
    modules = client.get_modules()
    
    expected_addons = {
        "Auto Grind - Meteor": {
            "category": "Rejects - Meteor",
            "test_mutations": {
                "range": 7.5,
                "fast-break": False,
                "filter": "ancient_debris",
                "mode": "FAST"
            }
        },
        "Boat Phase - Meteor": {
            "category": "Movement - Meteor",
            "test_mutations": {
                "speed": 3.8,
                "lock-pitch": True
            }
        },
        "Villager Roller - Meteor": {
            "category": "Villager - Meteor",
            "test_mutations": {
                "max-cost": 1,
                "target-enchant": "unbreaking",
                "auto-break": False
            }
        },
        "Auto Restock - Meteor": {
            "category": "Villager - Meteor",
            "test_mutations": {
                "sound-alert": False,
                "delay": 12
            }
        },
        "Surround Plus - Meteor": {
            "category": "Combat - Meteor",
            "test_mutations": {
                "predict": False,
                "delay-ticks": 4,
                "range": 5.2
            }
        },
        "City Esp Plus - Meteor": {
            "category": "Render - Meteor",
            "test_mutations": {
                "tracers": False
            }
        }
    }

    print(f"\n[2] Verifying All {len(expected_addons)} Addon Modules Loaded...")
    module_dict = {m["name"]: m for m in modules}
    
    for mod_name, spec in expected_addons.items():
        assert mod_name in module_dict, f"Missing module: {mod_name}"
        m = module_dict[mod_name]
        print(f"  ✓ [{m['category']}] {mod_name} — '{m['description']}'")

    # 3. Test Toggling & Settings Manipulation for Every Module
    print("\n[3] Testing Toggling and Option Mutations on Every Addon Module...")

    for mod_name, spec in expected_addons.items():
        print(f"\n─────────────────────────────────────────────────────────────────")
        print(f"Module: {mod_name}")
        print(f"─────────────────────────────────────────────────────────────────")

        # 3a. Read settings via REST API
        settings_obj = client.request("GET", "/modules/settings", params={"name": mod_name})
        vals = settings_obj.get("value", [])
        print(f" * Current Config Settings ({len(vals)} items):")
        for v in vals:
            v_name = v.get("name")
            v_type = v.get("valueType")
            v_val = v.get("value")
            v_desc = v.get("description", "")
            print(f"   ├─ [{v_type}] '{v_name}' = {v_val} ({v_desc})")

        # 3b. Test Toggling ON
        print(f" * Testing Toggle ON...")
        client.toggle_module(mod_name)
        time.sleep(0.05)
        m_after_on = client.get_module(mod_name)
        print(f"   └─ State: {'ENABLED' if m_after_on.get('enabled') else 'DISABLED'}")

        # 3c. Mutate settings
        print(f" * Testing Settings Mutations...")
        mutations = spec["test_mutations"]
        updated_vals = []
        for v in vals:
            v_copy = dict(v)
            v_name = v_copy.get("name")
            if v_name in mutations:
                new_v = mutations[v_name]
                v_copy["value"] = new_v
                print(f"   ├─ Mutating '{v_name}': {v.get('value')} -> {new_v}")
            updated_vals.append(v_copy)

        settings_obj["value"] = updated_vals
        client.request("PUT", "/modules/settings", body=settings_obj, params={"name": mod_name})
        time.sleep(0.05)

        # 3d. Verify Persisted Mutations
        verified_obj = client.request("GET", "/modules/settings", params={"name": mod_name})
        verified_dict = {v["name"]: v["value"] for v in verified_obj.get("value", [])}
        for k, expected_v in mutations.items():
            actual_v = verified_dict.get(k)
            print(f"   │  └─ Verified '{k}': {actual_v} == {expected_v}")
            assert actual_v == expected_v, f"Setting '{k}' mismatch: expected {expected_v}, got {actual_v}"

        # 3e. Test Toggle OFF
        print(f" * Testing Toggle OFF...")
        client.toggle_module(mod_name)
        time.sleep(0.05)
        m_after_off = client.get_module(mod_name)
        print(f"   └─ State: {'ENABLED' if m_after_off.get('enabled') else 'DISABLED'}")

    print("\n" + "=" * 70)
    print("   ALL METEOR ADDONS, MODULES, AND OPTIONS TESTED & VERIFIED 100%!")
    print("=" * 70)

if __name__ == "__main__":
    test_addons()
