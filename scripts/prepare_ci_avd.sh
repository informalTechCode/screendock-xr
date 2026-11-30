#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

[[ "${GITHUB_ACTIONS:-false}" == true ]]
image='system-images;android-34;google_apis;x86_64'
sdkmanager --sdk_root="$ANDROID_SDK_ROOT" --install "$image"
export ANDROID_AVD_HOME="$RUNNER_TEMP/screendock-xr-avd"
mkdir -p "$ANDROID_AVD_HOME"
free_kib=$(df -Pk "$ANDROID_AVD_HOME" | awk 'NR == 2 {print $4}')
if (( free_kib < 8 * 1024 * 1024 )); then
  # Hosted images can preinstall several multi-gigabyte NDKs. ScreenDock XR needs only r29.
  packages=$(sdkmanager --sdk_root="$ANDROID_SDK_ROOT" --list_installed)
  mapfile -t unused_ndk < <(awk '$1 ~ /^ndk;[0-9.]+$/ && $1 != "ndk;29.0.14206865" {print $1}' <<< "$packages")
  if (( ${#unused_ndk[@]} > 0 )); then
    sdkmanager --sdk_root="$ANDROID_SDK_ROOT" --uninstall "${unused_ndk[@]}"
  fi
fi
df -h "$ANDROID_AVD_HOME"
printf 'no\n' | avdmanager create avd --force --name screendock-xr-ci --package "$image"

# Appending a second property leaves the emulator's default 8 GiB size in effect.
config="$ANDROID_AVD_HOME/screendock-xr-ci.avd/config.ini"
sed -i '/^[[:space:]]*disk\.dataPartition\.size[[:space:]]*=/d' "$config"
printf 'disk.dataPartition.size=2G\n' >> "$config"
test "$(grep -c '^disk\.dataPartition\.size=' "$config")" -eq 1
printf 'ANDROID_AVD_HOME=%s\n' "$ANDROID_AVD_HOME" >> "$GITHUB_ENV"
