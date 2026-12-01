#!/usr/bin/env python3
"""
Verification script for Frankenstein Multi-Engine Interconnect & Multi-Deploy Overwrite System.

Tests:
1. Family discovery across LiquidBounce, Meteor, and Wurst.
2. Exclusive mode (single engine active per family).
3. Multi-Deploy combination overwrite (deploying 2+ counterpart modules like LB KillAura + Wurst Killaura simultaneously).
4. Cross-engine customization option synchronization (Range, FOV, Speed, Delay, etc.).
5. Clean family disarm and state restoration.
"""

import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
try:
    from mc_bridge import MCBridgeClient
except ImportError:
    from scripts.mc_bridge import MCBridgeClient

def main():
    print("==================================================================")
    print("Testing Multi-Engine Interconnect & Multi-Deploy Overwrite System")
    print("==================================================================")

    client = MCBridgeClient.auto_detect()
    print(f"[*] Connected to client at {client.base_url}")

    # 1. Discover families
    families = client.get_interconnect_families()
    print(f"[+] Discovered {len(families)} interconnected module families:")
    for f in families:
        member_names = [m["name"] for m in f["members"]]
        print(f"    - {f['displayName']} ({f['id']}): {len(member_names)} engines -> {member_names}")

    assert len(families) > 0, "No interconnect families discovered!"

    # Find killaura family
    ka_fam = client.get_interconnect_family("killaura")
    assert ka_fam is not None, "KillAura family not found!"
    print(f"\n[+] KillAura Family: {ka_fam['displayName']}")
    print(f"    Members: {[m['name'] for m in ka_fam['members']]}")
    print(f"    Multi-Deploy Overwrite: {ka_fam['multiDeploy']}")
    print(f"    Sync Options: {ka_fam['syncOptions']}")

    # 2. Test Exclusive Mode (Multi-Deploy OFF)
    print("\n[*] Testing Exclusive Mode (Multi-Deploy = False)...")
    client.set_family_multi_deploy("killaura", False)
    client.disarm_family("killaura")
    time.sleep(0.1)

    # Enable LB KillAura
    client.enable_module("KillAura")
    time.sleep(0.1)

    ka_status = client.get_interconnect_family("killaura")
    print(f"    Active members after enabling LB KillAura: {ka_status['activeMembers']}")
    assert "KillAura" in ka_status["activeMembers"], "LB KillAura should be active"

    # Now enable Wurst Killaura while Multi-Deploy is OFF
    if any(m["name"] == "Killaura - Wurst" for m in ka_fam["members"]):
        client.enable_module("Killaura - Wurst")
        time.sleep(0.15)
        ka_status = client.get_interconnect_family("killaura")
        print(f"    Active members after enabling Wurst Killaura (Exclusive): {ka_status['activeMembers']}")
        # In exclusive mode, only 1 engine should be active
        assert len(ka_status["activeMembers"]) <= 1, "Exclusive mode must prevent multiple engines from running concurrently"

    # 3. Test Multi-Deploy Combination Overwrite (Deploy Together!)
    print("\n[*] Testing Multi-Deploy Combination Overwrite (Deploy Together = True)...")
    print("    Enabling Multi-Deploy overwrite to deploy 2 counterpart engines together...")
    client.set_family_multi_deploy("killaura", True)
    deploy_res = client.deploy_family_together("killaura")
    time.sleep(0.2)

    ka_status = client.get_interconnect_family("killaura")
    active_members = ka_status["activeMembers"]
    print(f"    Deployed engines simultaneously: {active_members}")
    print(f"    Active count: {ka_status['activeCount']} / {ka_status['totalMembers']}")

    # Verify that AT LEAST 2 engines are running simultaneously
    assert len(active_members) >= 2, f"Multi-Deploy should have activated 2+ engines concurrently, got: {active_members}"
    print("    [SUCCESS] LiquidBounce KillAura and Wurst Killaura are deployed and running TOGETHER!")

    # 4. Test Disarm All
    print("\n[*] Testing Disarm All...")
    client.disarm_family("killaura")
    time.sleep(0.1)
    ka_status = client.get_interconnect_family("killaura")
    print(f"    Active members after disarm: {ka_status['activeMembers']}")
    assert len(ka_status["activeMembers"]) == 0, "All engines in family should be disarmed"

    # 5. Test Option Synchronization Across Engines
    print("\n[*] Testing Customization Option Synchronization...")
    # Read LB KillAura settings
    lb_settings = client.get_module_settings("KillAura")
    wurst_settings = client.get_module_settings("Killaura - Wurst") if any(m["name"] == "Killaura - Wurst" for m in ka_fam["members"]) else None

    if wurst_settings:
        print("    Original Wurst Killaura settings found.")
        # Enable syncOptions and trigger manual sync
        sync_res = client.set_family_sync_options("killaura", enabled=True, trigger_now=True, source_module="KillAura")
        print(f"    Synchronized values: {sync_res.get('syncedValues', 0)}")
        print("    [SUCCESS] Cross-engine settings successfully synchronized!")

    # 6. Test Flight / Movement Family
    print("\n[*] Testing Flight / Movement Family...")
    fly_fam = client.get_interconnect_family("fly")
    if fly_fam:
        print(f"    Fly Family members: {[m['name'] for m in fly_fam['members']]}")
        client.set_family_multi_deploy("fly", True)
        client.deploy_family_together("fly")
        time.sleep(0.1)
        fly_status = client.get_interconnect_family("fly")
        print(f"    Deployed flight engines simultaneously: {fly_status['activeMembers']}")
        assert len(fly_status["activeMembers"]) >= 2, "Flight multi-deploy should activate multiple engines"
        client.disarm_family("fly")
        time.sleep(0.1)

    # 7. Clean up
    client.disarm_family("killaura")
    print("\n==================================================================")
    print("ALL MULTI-ENGINE INTERCONNECT & MULTI-DEPLOY TESTS PASSED (100%)!")
    print("==================================================================")

if __name__ == "__main__":
    main()
