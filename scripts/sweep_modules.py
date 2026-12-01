#!/usr/bin/env python3
"""Sweep-enable every disabled module in batches, watch the log for errors, disable again."""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:19340/api/v1/client"
AUTH = "lb_code=franken123"
LOG = os.environ.get("FK_LOG", "/tmp/fk-run-fulltest.log")
BATCH = 25
HOLD_S = 2.0

# modules that would end/disrupt the test session itself
BLACKLIST = re.compile(
    r"auto.?leave|auto.?log|auto.?quit|disconnect|panic|kick|crash|shutdown", re.I
)


def api(method, path, body=None):
    req = urllib.request.Request(
        f"{BASE}{path}?{AUTH}",
        method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read() or b"null")


def log_lines():
    try:
        with open(LOG, errors="replace") as fh:
            return fh.readlines()
    except FileNotFoundError:
        return []


ERR = re.compile(r"/ERROR\]|Exception|Caused by")
IGNORE = re.compile(
    r"profile key pair|DEPRECATED|PHONE_REGISTRATION|CosmeticService|cosmetics|"
    r"Failed to execute request GET|ConnectException|Failed to join world"
)

modules = api("GET", "/modules")
candidates = [
    m["name"]
    for m in modules
    if not m["enabled"] and not BLACKLIST.search(m["name"])
]
already_enabled = [m["name"] for m in modules if m["enabled"]]
print(f"total={len(modules)} already_enabled={len(already_enabled)} "
      f"sweeping={len(candidates)} blacklisted={len(modules) - len(already_enabled) - len(candidates)}",
      flush=True)

failures = {}
for i in range(0, len(candidates), BATCH):
    batch = candidates[i:i + BATCH]
    start = len(log_lines())
    for name in batch:
        try:
            api("POST", "/modules/toggle", {"name": name})
        except Exception as exc:
            failures.setdefault(name, []).append(f"enable http: {exc}")
    time.sleep(HOLD_S)
    new = "".join(log_lines()[start:])
    errors = [ln.strip() for ln in new.splitlines() if ERR.search(ln) and not IGNORE.search(ln)]
    if errors:
        failures[f"batch[{i}..{i + len(batch) - 1}]"] = errors[:6]
    for name in batch:
        try:
            api("POST", "/modules/toggle", {"name": name})
        except Exception as exc:
            failures.setdefault(name, []).append(f"disable http: {exc}")
    print(f"[{i + len(batch)}/{len(candidates)}] batch done, errors={len(errors)}", flush=True)

print("\n==== FAILURES ====" if failures else "\n==== ALL CLEAN ====")
for key, errs in failures.items():
    print(f"--- {key}")
    for e in errs:
        print(f"    {e[:200]}")
sys.exit(1 if failures else 0)
