#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

input=${1:?Pass the verified artifact directory}
mapfile -t apks < <(find "$input" -type f -name '*.apk' | sort)
test "${#apks[@]}" -eq 2
for apk in "${apks[@]}"; do
  adb install -r "$apk"
done

activity='io.github.informaltechcode.quietview.ViewerActivity'
primary='io.github.informaltechcode.quietview'
companion='io.github.informaltechcode.quietview.companion'
uid_for() {
  adb shell cmd package list packages -U "$1" | awk -v package="package:$1" '$1 == package {print $2}'
}
primary_uid=$(uid_for "$primary")
companion_uid=$(uid_for "$companion")
[[ "$primary_uid" == uid:* && "$companion_uid" == uid:* && "$primary_uid" != "$companion_uid" ]]

adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
for report in first-install update-in-place; do
  if [[ "$report" == update-in-place ]]; then
    for apk in "${apks[@]}"; do adb install -r "$apk"; done
  fi
  for package in "$primary" "$companion"; do
    adb shell pm path "$package" | grep -q '^package:'
    adb shell am force-stop "$package"
    startup=$(adb shell am start -W -n "$package/$activity")
    printf '%s\n' "$startup"
    [[ "$startup" == *'Status: ok'* ]]
    sleep 2
    adb shell pidof "$package" >/dev/null
  done
done

# Exercise the actual exported service name and signature grants after updating both APKs.
for package in "$primary" "$companion"; do
  peer=$primary
  if [[ $package == "$primary" ]]; then peer=$companion; fi
  adb shell am start -W -n "$package/$activity"
  connected=false
  for attempt in {1..10}; do
    records=$(adb shell dumpsys activity services "$peer/$primary.peer.ViewerPeerService")
    if awk -v pkg="$package" '/Client AppBindRecord/ && index($0, ":" pkg "/") { found=1 } END { exit !found }' <<< "$records"; then
      connected=true
      break
    fi
    sleep 1
  done
  if [[ $connected != true ]]; then
    echo "Missing signed peer service connection from $package to $peer" >&2
    exit 1
  fi
done
