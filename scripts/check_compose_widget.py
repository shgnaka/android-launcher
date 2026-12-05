#!/usr/bin/env python3
"""Check visible widget content, process restart, and deletion on a test emulator."""
import argparse
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--fixture", type=Path, required=True,
                        help="example.widget.description.apk from build_acceptance_fixtures")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("this test installs fixtures and operates only on a test emulator")

    package = "dev.quiet.launcher.prototype"
    remote_dump = "/data/local/tmp/quiet-compose-window.xml"

    def adb(*command):
        return subprocess.check_output([args.adb, "-s", args.serial, *command], timeout=120)

    def shell(*command):
        return adb("shell", *command).decode().strip()

    def screen():
        result = shell("uiautomator", "dump", remote_dump)
        if "dumped" not in result:
            raise RuntimeError(result)
        return ET.fromstring(adb("exec-out", "cat", remote_dump))

    def wait_text(text, present=True):
        until = time.monotonic() + 40
        while True:
            view = screen()
            found = [node for node in view.iter("node") if node.get("text") == text]
            if bool(found) == present:
                return found
            if time.monotonic() >= until:
                raise RuntimeError(f"expected text {text!r}, present={present}")
            time.sleep(0.5)

    def tap(node):
        left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
        if left >= right or top >= bottom:
            raise RuntimeError("UI control has no visible bounds")
        shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def capture(name):
        (args.out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))

    if shell("getprop", "sys.boot_completed") != "1":
        raise RuntimeError("test emulator has not completed boot")
    args.out.mkdir(parents=True, exist_ok=True)
    for apk in (args.apk, args.fixture):
        if b"Success" not in adb("install", "-r", "--no-streaming", str(apk.resolve())):
            raise RuntimeError(f"installation did not succeed: {apk}")
    # Deliberately test the already-authorized path. The permission dialog is a separate case.
    shell("cmd", "appwidget", "grantbind", "--package", package, "--user", "0")
    try:
        component = shell("cmd", "package", "resolve-activity", "--brief", "-a",
                          "android.intent.action.MAIN", "-c", "android.intent.category.HOME",
                          "-p", package).splitlines()[-1]
        if not component.startswith(package + "/"):
            raise RuntimeError(f"no HOME activity resolved for {package}")
        shell("am", "start", "-W", "-n", component)
        tap(wait_text("ウィジェットを追加")[0])
        tap(wait_text("WIDGET DESC")[0])
        wait_text("WIDGET DESC")
        wait_text("DESCRIPTION READY")
        capture("widget-visible")

        shell("am", "force-stop", package)
        shell("am", "start", "-W", "-n", component)
        wait_text("WIDGET DESC")
        wait_text("DESCRIPTION READY")
        capture("widget-restored")

        tap(wait_text("削除")[0])
        wait_text("このウィジェットを削除しますか")
        tap(wait_text("削除")[-1])
        wait_text("ウィジェットを追加")
        wait_text("DESCRIPTION READY", present=False)
        capture("widget-deleted")
        print("PASS widget is visible, survives process restart, and can be deleted")
    finally:
        shell("cmd", "appwidget", "revokebind", "--package", package, "--user", "0")


if __name__ == "__main__":
    main()
