# SPDX-License-Identifier: MIT
"""Wait for the disposable API 34 CI emulator's launcher before the first viewer test."""

import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=12, text=True, encoding="utf-8").strip()


def query(*args):
    try:
        return adb(*args)
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
        # SystemUI and Accessibility can both be busy during a boot ANR. Retry observations only.
        return ""


def current_focus():
    displays = re.split(r"(?m)^\s*Display: mDisplayId=", query("shell", "dumpsys", "window", "displays"))
    primary = next((block for block in displays[1:] if re.match(r"0\b", block)), "")
    match = re.search(r"(?m)^\s*mCurrentFocus=Window\{([0-9a-f]+) u0 ([^}\n]+)\}$", primary)
    return match.groups() if match else ("", "")


def wait_button():
    dump = query("exec-out", "uiautomator", "dump", "/dev/tty")
    xml, end, _ = dump.partition("</hierarchy>")
    if not end:
        return None
    try:
        buttons = ET.fromstring(xml + end).findall(".//node[@resource-id='android:id/aerr_wait']")
    except ET.ParseError:
        return None
    if len(buttons) == 1:
        button = buttons[0]
        if all(button.get(key) == value for key, value in
               (("package", "android"), ("enabled", "true"), ("clickable", "true"))):
            bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", button.get("bounds", ""))
            if bounds:
                left, top, right, bottom = map(int, bounds.groups())
                if left < right and top < bottom:
                    return str((left + right) // 2), str((top + bottom) // 2)
    return None


def main():
    if (os.environ.get("GITHUB_ACTIONS") != "true" or adb("shell", "getprop", "ro.kernel.qemu") != "1"
            or adb("shell", "getprop", "ro.build.version.sdk") != "34"):
        raise SystemExit("The viewer startup check requires the dedicated API 34 Actions emulator.")
    deadline = time.monotonic() + 180
    home_windows = set()
    settled = None
    waited = set()
    previous = None
    while time.monotonic() < deadline:
        if not home_windows:
            result = query("shell", "cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                           "-c", "android.intent.category.HOME")
            match = re.fullmatch(r"([\w.]+)/([\w.$]+)", result.rpartition("\n")[2])
            if match:
                package, activity = match.groups()
                full = package + activity if activity.startswith(".") else activity
                home_windows = {package + "/" + full, package + "/" + full.removeprefix(package)}
        focus = current_focus()
        token, title = focus
        if focus != previous:
            print("Emulator startup focus:", title or "(none)", flush=True)
            previous = focus
        if title in home_windows and query("shell", "getprop", "sys.boot_completed") == "1":
            if settled is None:
                settled = time.monotonic()
            elif time.monotonic() - settled >= 45:
                print("The booted emulator kept launcher focus for 45 seconds.", flush=True)
                return
        else:
            settled = None
            if title == "Application Not Responding: com.android.systemui":
                if token not in waited:
                    if len(waited) >= 2:
                        raise SystemExit("SystemUI is still reporting boot ANRs after two Wait actions.")
                    point = wait_button()
                    if point and current_focus() == focus:
                        adb("shell", "input", "-d", "0", "tap", *point)
                        waited.add(token)
                        print("Selected Wait on the SystemUI boot ANR.", flush=True)
            elif title.startswith("Application Not Responding:"):
                raise SystemExit("Unexpected emulator ANR before instrumentation: " + title)
        time.sleep(2)
    raise SystemExit("Emulator HOME did not settle before instrumentation. Last focus: " + str(previous))


if __name__ == "__main__":
    main()
