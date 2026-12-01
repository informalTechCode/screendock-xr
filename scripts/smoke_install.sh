#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

input=${1:?Pass the verified artifact directory}
mapfile -t apks < <(find "$input" -type f -name '*.apk' | sort)
test "${#apks[@]}" -eq 3
for apk in "${apks[@]}"; do
  adb install -r "$apk"
done

activity='io.github.informaltechcode.quietview.ViewerActivity'
primary='io.github.informaltechcode.quietview'
packages=("$primary" "$primary.companion" "$primary.companion2")
uid_for() {
  adb shell cmd package list packages -U "$1" | awk -v package="package:$1" '$1 == package {print $2}'
}
declare -A seen_uids
for package in "${packages[@]}"; do
  uid=$(uid_for "$package")
  [[ "$uid" == uid:* && -z "${seen_uids[$uid]:-}" ]]
  seen_uids[$uid]=$package
done

adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
for report in first-install update-in-place; do
  if [[ "$report" == update-in-place ]]; then
    for apk in "${apks[@]}"; do adb install -r "$apk"; done
  fi
  for package in "${packages[@]}"; do
    adb shell pm path "$package" | grep -q '^package:'
    adb shell am force-stop "$package"
    startup=$(adb shell am start -W -n "$package/$activity")
    printf '%s\n' "$startup"
    [[ "$startup" == *'Status: ok'* ]]
    sleep 2
    adb shell pidof "$package" >/dev/null
  done
done

# Check each directed connection after updating the installed viewers.
for package in "${packages[@]}"; do
  adb shell am start -W -n "$package/$activity"
  for peer in "${packages[@]}"; do
    if [[ $peer == "$package" ]]; then continue; fi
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
done
