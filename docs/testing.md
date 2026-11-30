# Testing

Run the Gradle commands in [development](development.md) and the package and source checks in [CI signing](ci-signing.md). Run both viewer flavors for shared-code changes, because their IDs, resources and manifests are built separately.

| Layer | What it verifies |
| --- | --- |
| JVM tests | UVC and UAC descriptors, malformed inputs, per-card clocks, audio sample conversion, aspect and layout math, and tracker parsing and pose math. |
| Ordinary Android instrumentation | Both viewers launch with five available display slots, a Display 1 audio default and scrollable Controls. Settings opens offline Help with Full Space shortcuts. The Developer tools test checks the default, enables the monitor, statistics and tuning controls, relaunches the viewer to verify persistence, then turns them off. The tone test opens the input monitor through Settings. |
| EGL rendering instrumentation | Resizing a tiled viewport reflows two synthetic feeds and changes their measured picture bounds even when the frames stay the same. A simulated upright phone inside a wide capture tests both portrait crops and restoration of the full frame. Five textures can change or disappear independently. Dimming an RGB or YUY2 input changes its sampled pixels while its neighbor keeps the original brightness. Both eyes draw the same latched inputs in SBS. A deterministic pose changes the spatial view. |
| Android XR instrumentation | Five native panels receive synthetic frames. Off-center taps and holds on angled panels check the settings window’s position. Tests measure Quick Settings in meters on landscape, ultrawide and portrait panels, check label and touch-target sizes, and verify the controller returns to its previous size after dismissal. Double-click enlarges and restores the feed. Native handles exercise move, aspect lock and resize. Re-entry and recentering check display depth and ordering. Android Back leaves Full Space from both settings and the controller. |
| Two-viewer integration | A standalone Companion launches with Primary absent. With both debug APKs installed, Companion accesses a paired setup in Primary through the signature-protected service, renames and deletes it, and brings the other viewer forward. A caller with the wrong package UID receives no setup data. |
| Setup restore and audio | The test loads a synthetic individual setup through Controls and verifies labels, brightness, geometry, preferred mode and missing-card status. A paired restore launches a cold Primary and checks the assignments and independent audio choices in both viewers. A separate two-process check observes advancing AudioTracks together and exercises independent mute and Android focus interruptions. |
| Mixing with other apps | Each flavor checks that the setting defaults on and remembers an opt-out across a relaunch. With mixing on, a synthetic media track advances as Android transfers focus between two other focus clients. The hardware check uses a live card and a second media app on the same output. |
| Signed APK installation | Two signed packages install, use different UIDs, launch, reinstall in place, and bind to the matching peer service in both directions. The release verifier checks each manifest, ABI, alignment and signing identity. |

Runtime checks use synthetic imagery. Physical USB negotiation, sustained load, secure rendering through XR layers, actual eye alignment, and A/V offset are measured in the [hardware test matrix](hardware-test-matrix.md). Build results and tested devices are recorded in the [debrief](first-build-debrief.md).

## Local review of 0.3.0

The November 29, 2026 review used the unreleased working tree. Device counts are per viewer.

| Environment | Result |
| --- | --- |
| JVM and repository tools | 55 JVM tests passed in each of four build variants, for 220 executions. These include Aura input acknowledgements and readback, Rokid brightness transfers, and refresh-rate selection across a reconnect. All 14 Python checks passed. |
| Android 10 emulator, x86-64, GLES 3.1 | Earlier in the review, before the phone workspace changes, 6 of 6 instrumentation cases passed for each viewer. Minified APKs signed with the local debug key installed, launched, reinstalled and bound to one another. The debug Companion was denied access to the release-package peer. |
| Android 14 emulator, x86-64 | Both viewers passed 7 of 7 cases. A secure simulated secondary display exercised trackpad placement, resizing, depth, settings, tile switching and recovery of an offscreen panel. The tests opened Glasses display settings, selected an advertised refresh rate and restored Automatic. Pixel checks covered combined feed and workspace brightness and both eyes of the stereo output. |
| Android XR emulator, API 34, x86-64 | Both viewers passed 7 of 7 cases on the phone workspace build, including the native Full Space gesture regression. Earlier in the review, the separate two-process suite passed paired setup restore, simultaneous audio and independent mute. |
| Release APK inspection | Both unsigned APKs passed manifest, privacy, native-library and 16 KiB alignment checks. Lint reported zero errors and 26 warnings per flavor. Both runtime graphs matched the inventory. The review also verified the SHA-256 hashes of the 37 dependency distributions and their 37 source archives. |

A physical Samsung SM-F976U running Android 17 reported a secure 1080p60 XREAL Aura display and an attached DJI Pocket 3 during the phone workspace review. Android exposed no Ethernet route to the tracker in that setup. Placement seen through the phone-connected glasses, external tracking, simultaneous physical capture and optical A/V timing still need device measurements. [Hardware test matrix](hardware-test-matrix.md)

## Read test output

To run the two-viewer checks, build both debug APKs and both debug test APKs. Use a dedicated emulator and run `python scripts/check_viewer_pair.py --serial emulator-5554`, substituting its serial. Start with no debug Primary installed, or use `--reset-debug-primary` on a disposable emulator to temporarily remove that package while keeping its data. Supplying both `--release-primary` and `--release-companion` with paths to the matching signed APKs also checks that debug Companion cannot bind to release ScreenDock XR. Regular connected Gradle tests can run one viewer at a time.

The restore check uses separate app processes on both emulator types. An ordinary Android emulator supplies synthetic Home Space visibility for the initiating viewer. On an Android XR emulator the same check uses each viewer’s actual Home Space state and requires both to remain visible after launch. Its saved card records are synthetic. To check physical mixing, connect two audio-capable cards carrying distinguishable sounds and listen while muting each viewer in turn.

Gradle writes JVM XML under `app/build/test-results/`, and Android instrumentation XML under `app/build/outputs/androidTest-results/`. If running the test APKs with ADB, check both the individual instrumentation results and the final pass count. Debug packages use the `.debug` suffix, so release APKs can stay installed. Android XR checks require the XR spatial feature. Physically attaching a card to a device exercising a clean debug launch can trigger the normal sole-card permission flow, so run the synthetic suite with capture cards unplugged.

The README image comes from the instrumented GLES renderer. The optional instrumentation argument `export_fixture=true` writes a synthetic PNG to debug cache. Standard runs leave the exporter off.

On an emulator with no capture inputs, `export_ui_fixture=true` writes `ui-empty.png`, `ui-controls.png` and `ui-settings.png` to the debug app cache for visual review. These fixtures draw the Android control views and skip the secure video surface.

For the external workspace trackpad test, enable a secure simulated secondary display on a disposable ordinary Android emulator with `adb -s emulator-5554 shell settings put global overlay_display_devices 1280x720/213,secure,own_content_only`, using your emulator’s serial. The test sends touch events to the phone trackpad with synthetic feeds and no glasses tracker. It exercises the move and resize handles, **Move screen** and its depth controls, display and quick settings, enlargement and switching between tiles and saved screen positions. It moves a panel out of view and checks that **Recenter** brings both panels back. The EGL test also checks cursor alignment in both eyes and spatial hit testing. [Android simulated display configuration](https://android.googlesource.com/platform/frameworks/base/+/main/services/core/java/com/android/server/display/OverlayDisplayAdapter.java)
