# CI and Android signing

## What CI checks

The Android workflow compiles all three viewer variants, runs JVM tests and Android lint, inspects the three unsigned APKs, and runs instrumentation for each variant on an API 34 x86-64 emulator. Each APK must pass the manifest, permission, backup, playback-capture, native alignment and expected-ABI checks before it reaches signing. Pull requests and direct tag pushes run unprivileged checks. The job outputs remain in the [Android workflow](https://github.com/informalTechCode/screendock-xr/actions/workflows/android.yml).

The final installation job installs, launches and reinstalls all three signed APKs on the same emulator. It checks that the packages have distinct UIDs and that each can bind to each of its two peers. After those checks pass, maintainers can download the `ScreenDock-XR-signed-<run>-<attempt>` artifact. End users get the individual APKs under **Releases → Assets** once a maintainer publishes the release. A private repository restricts both downloads to people with access.

## Trusted signing and recovery

The `release-signing` environment permits only the `main` branch. A push to `main` starts the checks and signs if they pass. A direct tag push runs checks. To sign an existing release tag, dispatch the workflow from `main` with the tag as its `version_tag` input. The tag must point to a commit reachable from the trusted checkout and match that commit’s Android version name, prefixed with `v`. Each stage revalidates the selected revision. Before signing, CI verifies the unsigned artifact digests and manifest metadata from the same run. Only the signing step receives these environment secrets.

- `ANDROID_RELEASE_KEYSTORE_B64`
- `ANDROID_RELEASE_STORE_PASSWORD`
- `ANDROID_RELEASE_KEY_PASSWORD`
- `ANDROID_RELEASE_KEY_ALIAS`

The owner maintains an access-controlled recovery copy of the RSA-4096 signing key and credentials. Keep the original key for every update. Release verification requires APK Signature Scheme v2 and compares the signer with the [pinned certificate fingerprint](../.github/release-certificate.sha256).

## Verify and install an artifact

| Release file | Use |
| --- | --- |
| `ScreenDock-XR-<version>-<commit>.apk` | Primary viewer. |
| `ScreenDock-XR-Companion-<version>-<commit>.apk` | Second viewer. |
| `ScreenDock-XR-Companion-2-<version>-<commit>.apk` | Third viewer. |
| `SHA256SUMS.txt` | File digests for the APKs, reports and compliance archive. |
| `build-provenance.json` | Full source commit, workflow run, toolchain and per-viewer certificate and APK hashes. |
| `signed-manifests.json` and `software-bill-of-materials.json` | APK policy evidence and dependency inventory. |
| `ScreenDock-XR-Source-and-Compliance-<commit>.tar.gz` | The exact matching source, third-party source material and notices. |

In the directory containing the downloaded files, run `sha256sum --check SHA256SUMS.txt` on Linux or use `Get-FileHash -Algorithm SHA256 <file>` on Windows and compare each result with the listed digest. To verify an APK’s signing certificate, run `apksigner verify --verbose --print-certs --min-sdk-version 24 <apk>` using Android build-tools 36.0.0. Compare the reported SHA-256 certificate digest with the pinned certificate. The minimum version in that command exercises the v2 signature block. The viewer itself requires Android 10.

Install with `adb install -r <apk>` on a developer-connected device. CI uses 31 plus its Android workflow run number as the version code for all three packages. The first run in this repository uses code 32, following the last run in the previous repository. A rerun keeps the same code and revision. Updates need the same package ID and signing identity and an acceptable version code. Keep the matching APKs, hashes and compliance bundle together for each release.

## Publish a verified release

1. Confirm the Android version and changelog on the reviewed commit. Tag that commit, for example `v0.3.0`. Either use the successful `main` signing run for that exact SHA or run `gh workflow run android.yml --ref main -f version_tag=v0.3.0`. Wait for the installation job to pass.
2. Download its final signed artifact into an empty directory. Check `sourceCommit` in `build-provenance.json` against `git rev-parse "v0.3.0^{commit}"`. Confirm the APK version codes exceed those in the previous published release and verify the hashes and certificate as described above.
3. In GitHub Releases, create a draft against the existing tag. Attach all three APKs, all three JSON reports, the source and compliance archive and `SHA256SUMS.txt` as individual files. Use the changelog for release notes and link to the installation guide for that tag.
4. Publish the reviewed draft when the release is approved. For a public release, open the release page while signed out and verify the APK and checksum downloads.
