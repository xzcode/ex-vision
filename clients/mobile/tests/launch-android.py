#!/usr/bin/env python3
"""Verify the real launcher; handle only the emulator's known Pixel Launcher ANR overlay."""
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

repo = pathlib.Path(__file__).resolve().parents[3]
evidence = repo / ".artifacts/mobile/android"
evidence.mkdir(parents=True, exist_ok=True)

def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=45)

def launch():
    result = adb("shell", "am", "start", "-W", "-n", "io.exvision.mobile/.MainActivity")
    (evidence / "launch.txt").write_text(result)
    if "Status: ok" not in result:
        raise RuntimeError("Android did not report a successful app launch")

subprocess.run(["adb", "install", str(repo / "clients/mobile/android/app/build/outputs/apk/debug/app-debug.apk")], check=True, timeout=90)
launch()
try:
    for attempt in range(8):
        adb("shell", "uiautomator", "dump", "/sdcard/vision-launcher.xml")
        xml = adb("shell", "cat", "/sdcard/vision-launcher.xml")
        (evidence / "launcher.xml").write_text(xml)
        nodes = list(ET.fromstring(xml).iter("node"))
        if any(node.get("package") == "io.exvision.mobile" and node.get("text") == "EX VISION" for node in nodes):
            break
        title = next((node.get("text", "") for node in nodes if node.get("resource-id") == "android:id/alertTitle"), "")
        if title == "Pixel Launcher isn't responding":
            # This belongs to the emulator home app, not EX Vision. Never dismiss an EX Vision crash/ANR.
            (evidence / f"emulator-home-overlay-{attempt}.xml").write_text(xml)
            close = next((node for node in nodes if node.get("resource-id") == "android:id/aerr_close"), None)
            if close is None:
                raise RuntimeError("Cannot dismiss the emulator home-app ANR")
            coordinates = [int(value) for value in re.findall(r"\d+", close.get("bounds", ""))]
            if len(coordinates) != 4:
                raise RuntimeError("Missing emulator dialog bounds")
            adb("shell", "input", "tap", str((coordinates[0] + coordinates[2]) // 2), str((coordinates[1] + coordinates[3]) // 2))
            launch()
        elif "isn't responding" in title or "keeps stopping" in title:
            raise RuntimeError("Native app or an unexpected process has failed: " + title)
        time.sleep(2)
    else:
        raise RuntimeError("EX Vision launcher did not become visible")
finally:
    screenshot = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=20)
    if screenshot.returncode == 0:
        (evidence / "launcher.png").write_bytes(screenshot.stdout)
