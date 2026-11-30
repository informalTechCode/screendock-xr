#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

source_commit=$(git rev-parse HEAD)
test "$source_commit" = "$(git rev-parse "${GITHUB_SHA}^{commit}")"
if [[ "${1:-check}" == sign ]]; then
  [[ "$GITHUB_REF" == refs/heads/main ]]
  [[ "$GITHUB_EVENT_NAME" == push || "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
fi

if [[ "$GITHUB_REF" == refs/tags/* ]]; then
  [[ "$GITHUB_REF" == refs/tags/v* ]]
  [[ "$GITHUB_EVENT_NAME" == push ]]
  git merge-base --is-ancestor "$source_commit" refs/remotes/origin/main
fi

tag=${SCREENDOCK_XR_VERSION_TAG:-}
if [[ -n "$tag" ]]; then
  [[ "$GITHUB_REF" == refs/heads/main && "$GITHUB_EVENT_NAME" == workflow_dispatch ]]
  [[ "$tag" =~ ^v[0-9][A-Za-z0-9._-]*$ ]]
  tagged_commit=$(git rev-parse --verify "refs/tags/$tag^{commit}")
  git merge-base --is-ancestor "$tagged_commit" "$source_commit"
  git checkout --detach "$tagged_commit"
  source_commit="$tagged_commit"
fi

version_name=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+\.[0-9]+)"$/\1/p' app/build.gradle.kts)
[[ "$version_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
release_tag=${tag:-${GITHUB_REF#refs/tags/}}
if [[ -n "$tag" || "$GITHUB_REF" == refs/tags/* ]]; then
  if [[ "$release_tag" != "v$version_name" ]]; then
    echo "Release tag $release_tag does not match Android version $version_name" >&2
    exit 1
  fi
fi

if [[ -n "${SCREENDOCK_XR_CHECKED_COMMIT:-}" ]]; then
  [[ "$source_commit" == "$SCREENDOCK_XR_CHECKED_COMMIT" ]]
fi
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
  printf 'commit=%s\n' "$source_commit" >> "$GITHUB_OUTPUT"
fi
if [[ -n "${GITHUB_ENV:-}" ]]; then
  # The legacy Android workflow reached version code 31 before the repository moved.
  [[ "${GITHUB_RUN_NUMBER:-}" =~ ^[1-9][0-9]*$ ]]
  printf 'SCREENDOCK_XR_VERSION_CODE=%s\n' "$((31 + GITHUB_RUN_NUMBER))" >> "$GITHUB_ENV"
  printf 'SCREENDOCK_XR_VERSION_NAME=%s\n' "$version_name" >> "$GITHUB_ENV"
fi
