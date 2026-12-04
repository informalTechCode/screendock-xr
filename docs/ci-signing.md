# CI and Android signing

## What CI checks

The Android workflow compiles all three viewer variants, runs JVM tests and Android lint, inspects the three unsigned APKs, and runs instrumentation for each variant on an API 34 x86-64 emulator. Each APK must pass the manifest, permission, backup, playback-capture, native alignment and expected-ABI checks before it reaches signing. Pull requests and direct tag pushes run unprivileged checks. The job outputs remain in the [Android workflow](https://github.com/informalTechCode/screendock-xr/actions/workflows/android.yml).

The final installation job installs, launches and reinstalls all three signed APKs on the same emulator. It checks that the packages have distinct UIDs and that each can bind to each of its two peers. After those checks pass, maintainers can download the `ScreenDock-XR-signed-<run>-<attempt>` artifact. End users get the individual APKs under **Releases → Assets** after the manual release workflow publishes them. A private repository restricts both downloads to people with access.

If only the installation job needs a retry, the final artifact name records the successful installation attempt. Its build provenance keeps the original signing attempt. The publish workflow checks that attempt against the signing job history for the same Android run and commit.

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

1. Merge the intended Android version and changelog into `main`. Wait for that commit's Android push run to pass, including signed installation.
2. As a repository administrator, open **Actions → Publish signed release → Run workflow**. Select `main` and paste Markdown in **Paste the Markdown release notes**. From the command line, use `gh workflow run release.yml --ref main -F "release_notes=@release-notes.md"` to preserve notes from a file. The workflow appends the Buy Me a Coffee button and derives the release title and tag from the Android version.
3. Watch the run. Both the original dispatch actor and any rerun actor must have administrator permission. The workflow rechecks the exact head of `main` and that commit's Android push run before tagging and publishing. It uses the signed artifact from that run and attempt, verifies the APKs against the pinned signing certificate, compares upload digests and publishes all eight assets together. The publish job uses GitHub's scoped workflow token. The signing keys stay in the existing `release-signing` environment and are used by the Android signing workflow.

GitHub's Run workflow button is available to users with write access. The eligibility job rejects non-administrators before release jobs run. If an upload fails or `main` moves during upload, a draft or tag can remain. Review the failed run and remove an incomplete draft before retrying. A pre-existing tag can be reused when it still points to the exact verified commit. Keep any published release and its tag together.
