#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [[ -z "$sdk" || ! -d "$sdk" || ! -w "$sdk" ]]; then
  sdk="${RUNNER_TEMP:?Runner temporary directory is required}/screendock-xr-android-sdk"
  mkdir -p "$sdk"
fi
tools="$sdk/cmdline-tools/19.0"
latest="$sdk/cmdline-tools/latest"
if [[ ! -x "$tools/bin/sdkmanager" ]]; then
  if [[ -x "$latest/bin/sdkmanager" ]] && grep -Fxq 'Pkg.Revision=19.0' "$latest/source.properties"; then
    tools="$latest"
  else
    archive_version=13114758
    checksum=7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee
    bootstrap=$(mktemp -d)
    trap 'rm -f "$bootstrap/tools.zip"; rmdir "$bootstrap"' EXIT
    curl --fail --location --silent --show-error --retry 3 \
      --output "$bootstrap/tools.zip" \
      "https://dl.google.com/android/repository/commandlinetools-linux-${archive_version}_latest.zip"
    printf '%s  %s\n' "$checksum" "$bootstrap/tools.zip" | sha256sum --strict --check
    mkdir -p "$sdk/cmdline-tools"
    unzip -q "$bootstrap/tools.zip" -d "$bootstrap"
    mv "$bootstrap/cmdline-tools" "$tools"
  fi
fi
grep -Fxq 'Pkg.Revision=19.0' "$tools/source.properties"
manager="$tools/bin/sdkmanager"
set +o pipefail
yes | "$manager" --sdk_root="$sdk" --licenses >/dev/null
set -o pipefail
"$manager" --sdk_root="$sdk" --install "$@"
printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$sdk" "$sdk" >> "$GITHUB_ENV"
printf '%s\n%s\n' "$tools/bin" "$sdk/platform-tools" >> "$GITHUB_PATH"
