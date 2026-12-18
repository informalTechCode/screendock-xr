# SPDX-License-Identifier: MIT
"""Exercise the three-viewer suite and shared setup workflows on a dedicated Android emulator."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import subprocess
import time


ROOT = Path(__file__).resolve().parents[1]
BASE = "io.github.informaltechcode.quietview"
PRIMARY = BASE + ".debug"
COMPANION = BASE + ".companion.debug"
COMPANION2 = BASE + ".companion2.debug"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--port", type=int, help="ADB server port")
    parser.add_argument("--serial", help="Target emulator serial; auto-selects a sole connected emulator")
    parser.add_argument("--release-primary", type=Path, help="Also test isolation from this signed ScreenDock XR APK")
    parser.add_argument("--release-companion", type=Path)
    parser.add_argument("--release-companion2", type=Path)
    parser.add_argument("--reset-debug-primary", action="store_true",
                        help="Temporarily uninstall an existing debug Primary on the test emulator, keeping its data")
    args = parser.parse_args()
    if bool(args.release_primary) != bool(args.release_companion):
        parser.error("Supply both release APKs or neither")
    if args.release_companion2 and not args.release_primary:
        parser.error("--release-companion2 requires the other two release APKs")
    client = [args.adb]
    if args.port is not None:
        client.extend(["-P", str(args.port)])

    def adb(*command):
        result = subprocess.run([*client, *map(str, command)], stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        if result.returncode:
            raise RuntimeError(f"ADB {command} failed ({result.returncode})\n{result.stdout}")
        return result.stdout

    serial = args.serial
    if serial is None:
        rows = [line.split()[0] for line in adb("devices").splitlines() if line.endswith("\tdevice")]
        if len(rows) != 1:
            parser.error("Select a single dedicated test emulator using --serial")
        serial = rows[0]
    client.extend(["-s", serial])
    if not serial.startswith("emulator-") or adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        parser.error("The viewer suite fixture requires a dedicated Android emulator")

    def installed(package):
        return "package:" + package in adb("shell", "pm", "list", "packages", package).splitlines()

    def run_case(case, package=COMPANION):
        output = adb("shell", "am", "instrument", "-w", "-r", "-e", "peer_case", case,
                     f"{package}.test/{BASE}.ViewerInstrumentation")
        if "1/1 checks passed" not in output or f"test=peer-{case}" not in output or "INSTRUMENTATION_STATUS_CODE: -2" in output:
            raise RuntimeError(f"Viewer {case} check failed for {package}\n{output}")
        print(f"Viewer {case} check passed for {package}.")

    apks = ROOT / "app/build/outputs/apk"
    primary = apks / "primary/debug/app-primary-debug.apk"
    companion = apks / "companion/debug/app-companion-debug.apk"
    tests = apks / "androidTest/companion/debug/app-companion-debug-androidTest.apk"
    primary_tests = apks / "androidTest/primary/debug/app-primary-debug-androidTest.apk"
    companion2 = apks / "companion2/debug/app-companion2-debug.apk"
    companion2_tests = apks / "androidTest/companion2/debug/app-companion2-debug-androidTest.apk"
    for apk in [primary, companion, primary_tests, tests, companion2, companion2_tests,
                args.release_primary, args.release_companion, args.release_companion2]:
        if apk is not None and not apk.is_file():
            parser.error(f"Missing APK {apk}")
    existing = installed(PRIMARY)
    if existing and not args.reset_debug_primary:
        parser.error("Use a fresh emulator or explicitly select --reset-debug-primary")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    if existing:
        adb("shell", "pm", "uninstall", "-k", PRIMARY)
    try:
        if installed(PRIMARY):
            raise RuntimeError("Primary is still installed during the standalone test")
        adb("install", "-r", "-t", companion)
        adb("install", "-r", "-t", tests)
        run_case("standalone")
    finally:
        if existing:
            adb("install", "-r", "-t", primary)
    if not existing:
        adb("install", "-r", "-t", primary)
    adb("shell", "am", "force-stop", PRIMARY)
    run_case("restore")
    run_case("paired")
    adb("install", "-r", "-t", primary_tests)
    adb("install", "-r", "-t", companion2)
    adb("install", "-r", "-t", companion2_tests)
    adb("shell", "am", "force-stop", PRIMARY)
    run_case("restore", COMPANION2)
    viewers = (PRIMARY, COMPANION, COMPANION2)
    for initiator in viewers:
        for viewer in viewers:
            adb("shell", "am", "force-stop", viewer)
        run_case("suite", initiator)
    def wait_marker(marker, first, package=PRIMARY):
        deadline = time.monotonic() + 25
        while marker not in adb("shell", "run-as", package, "ls", "cache").splitlines():
            if first.done():
                first.result()
                raise RuntimeError(f"Primary finished before signaling {marker}")
            if time.monotonic() > deadline:
                raise RuntimeError(f"Timed out waiting for Primary to signal {marker}")
            time.sleep(.2)

    with ThreadPoolExecutor(max_workers=2) as worker:
        hosts = (PRIMARY, COMPANION)
        for package in hosts:
            adb("shell", "run-as", package, "rm", "-f", "cache/setup-host-ready", "cache/setup-host-done")
        running = {package: worker.submit(run_case, "setup-host", package) for package in hosts}
        try:
            for package, result in running.items():
                wait_marker("setup-host-ready", result, package)
            run_case("restore-all", COMPANION2)
        finally:
            for package in hosts:
                adb("shell", "run-as", package, "touch", "cache/setup-host-done")
        for result in running.values():
            result.result()

    for case in ("shared-audio", "shared-audio-mute"):
        with ThreadPoolExecutor(max_workers=2) as worker:
            for package in (PRIMARY, COMPANION):
                adb("shell", "run-as", package, "rm", "-f", "cache/paired-audio-ready",
                    "cache/paired-audio-muted", "cache/paired-audio-finished")
            first = worker.submit(run_case, case, PRIMARY)
            wait_marker("paired-audio-ready", first)
            second = worker.submit(run_case, case, COMPANION)
            try:
                if case == "shared-audio-mute":
                    wait_marker("paired-audio-muted", first)
                    adb("shell", "run-as", COMPANION, "touch", "cache/paired-audio-muted")
                second.result()
            finally:
                if case == "shared-audio-mute":
                    adb("shell", "run-as", PRIMARY, "touch", "cache/paired-audio-finished")
            first.result()
    if args.release_primary is not None:
        adb("install", "-r", args.release_primary)
        adb("install", "-r", args.release_companion)
        releases = [BASE, BASE + ".companion"]
        if args.release_companion2 is not None:
            adb("install", "-r", args.release_companion2)
            releases.append(BASE + ".companion2")
        for package in releases:
            dump = adb("shell", "dumpsys", "package", package)
            if package + ".PEER_ACCESS" not in dump:
                raise RuntimeError(f"Installed release {package} lacks the peer service permission")
        run_case("cross-build")
        run_case("cross-build", COMPANION2)


if __name__ == "__main__":
    main()
