#!/usr/bin/env python3
"""Launch the actual built app on an available runner simulator; retain real evidence."""
import json
import pathlib
import subprocess
import time

repo = pathlib.Path(__file__).resolve().parents[3]
evidence = repo / ".artifacts/mobile/ios"
evidence.mkdir(parents=True, exist_ok=True)
devices = json.loads(subprocess.check_output(["xcrun", "simctl", "list", "devices", "available", "--json"]))["devices"]
available = [device for runtime, entries in devices.items() if "iOS" in runtime for device in entries if device["name"].startswith("iPhone") and device.get("isAvailable")]
if not available:
    raise SystemExit("No iPhone simulator runtime is installed")
device = available[0]
udid = device["udid"]
if device["state"] != "Booted":
    subprocess.run(["xcrun", "simctl", "boot", udid], check=True)
subprocess.run(["xcrun", "simctl", "bootstatus", udid, "-b"], check=True, timeout=240)
app = repo / "clients/mobile/ios/DerivedData/Build/Products/Debug-iphonesimulator/EXVision.app"
subprocess.run(["xcrun", "simctl", "install", udid, str(app)], check=True)
launch = subprocess.check_output(["xcrun", "simctl", "launch", udid, "io.exvision.mobile"], text=True)
if "io.exvision.mobile:" not in launch:
    raise SystemExit("The simulator did not report a launched process")
(evidence / "launch.json").write_text(json.dumps({"device": device["name"], "launch": launch.strip(), "scope": "native simulator launch; no physical camera, microphone or phone test"}, indent=2) + "\n")
time.sleep(3)
subprocess.run(["xcrun", "simctl", "io", udid, "screenshot", str(evidence / "launcher.png")], check=True)
