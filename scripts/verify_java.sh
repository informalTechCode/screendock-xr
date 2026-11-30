#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

version=$(java -version 2>&1)
printf '%s\n' "$version"
grep -Eq 'build 21\.0\.10\+7(-LTS)?\)' <<< "$version"
