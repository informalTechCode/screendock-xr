#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

# Configure only the disposable Actions emulator. The focus and recording checks need an unlocked display.
[[ "${GITHUB_ACTIONS:-false}" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
mkdir -p out/emulator-diagnostics
# Stream focus changes, activity launches and ANRs before the guest's log buffers wrap.
adb logcat -b events -b system -b crash -v threadtime > out/emulator-diagnostics/logcat.txt &
logcat_pid=$!
trap 'kill "$logcat_pid" 2>/dev/null || true; wait "$logcat_pid" 2>/dev/null || true' EXIT
capture_failure() {
  adb shell dumpsys window > out/emulator-diagnostics/windows.txt || true
  adb shell dumpsys power > out/emulator-diagnostics/power.txt || true
}
trap capture_failure ERR

adb shell svc power stayon true
adb shell locksettings set-disabled true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell input keyevent KEYCODE_HOME

# The boot ANR can appear while Gradle starts. Gate the first connected task itself.
boot_hook="$RUNNER_TEMP/screendock-viewer-boot.init.gradle"
cat > "$boot_hook" <<'GRADLE'
gradle.projectsEvaluated {
    rootProject.project(':app').tasks.named('connectedPrimaryDebugAndroidTest') {
        doFirst {
            project.exec { commandLine 'python', rootProject.file('scripts/wait_for_ci_home.py') }
        }
    }
}
GRADLE
./gradlew --no-daemon --init-script "$boot_hook" --dependency-verification strict \
  :app:connectedPrimaryDebugAndroidTest :app:connectedCompanionDebugAndroidTest :app:connectedCompanion2DebugAndroidTest
python scripts/check_viewer_pair.py --reset-debug-primary
