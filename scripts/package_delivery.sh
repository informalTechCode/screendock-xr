#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail

source_commit=$(git rev-parse HEAD)
short_commit=$(git rev-parse --short=12 HEAD)
primary="ScreenDock-XR-${SCREENDOCK_XR_VERSION_NAME}-$short_commit.apk"
companion="ScreenDock-XR-Companion-${SCREENDOCK_XR_VERSION_NAME}-$short_commit.apk"
companion2="ScreenDock-XR-Companion-2-${SCREENDOCK_XR_VERSION_NAME}-$short_commit.apk"
source_bundle="ScreenDock-XR-Source-and-Compliance-$short_commit.tar.gz"
mkdir delivery
mv signed/primary.apk "delivery/$primary"
mv signed/companion.apk "delivery/$companion"
mv signed/companion2.apk "delivery/$companion2"
cp "unsigned/$source_bundle" unsigned/software-bill-of-materials.json delivery/

python scripts/verify_delivery.py --sdk "$ANDROID_SDK_ROOT" \
  --version-code "$SCREENDOCK_XR_VERSION_CODE" --version-name "$SCREENDOCK_XR_VERSION_NAME" \
  --primary "delivery/$primary" --companion "delivery/$companion" --companion2 "delivery/$companion2" \
  --signed --report delivery/signed-manifests.json
python scripts/verify_repository.py --provenance delivery/signed-manifests.json \
  --source "$source_commit" --source-bundle "delivery/$source_bundle" \
  --report delivery/build-provenance.json
(cd delivery && sha256sum ./*.apk ./*.json ./*.tar.gz > SHA256SUMS.txt)
