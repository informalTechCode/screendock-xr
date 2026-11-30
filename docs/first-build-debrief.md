# First-build debrief

This historical report covers QuietView 0.1.0, the first private release. Primary and Companion share capture, playback and controls. Both packages were built from `65edef7f5169dcd757782541f5339871c088de7e` and use Android version code 21. The release included two signed APKs, SHA-256 checksums, build provenance, manifest and signing evidence, a software bill of materials and its matching source and compliance archive. The table below records checks on that build. For the current verification procedure and signed delivery format, see [testing](testing.md) and [CI signing](ci-signing.md).

The source reference is upstream DroidDeck `22642605ec907c55d7427b23d212d144e2981129`. The project uses original MIT code and reviewed open-source client dependencies. This build supported XREAL display output on phones. Native Android XR used the installed XR runtime. [Current glasses support](glasses-support.md) · [Dependency inventory](dependencies.json)

## Automated results

| Environment | Verified result |
| --- | --- |
| GitHub Actions run 21 | 84 JVM tests, four ordinary Android instrumentation cases, and lint with zero errors. Both APKs passed certificate, manifest, permission, ABI and 16 KiB alignment checks. The API 34 installation job launched both variants with distinct UIDs, then reinstalled and launched both. |
| Local Android 10 x86-64 with OpenGL ES 3 | The signed packages installed and launched. Both debug variants passed two instrumentation cases per variant. |
| Local Android 14 x86-64 | The controls open from the picture, with no settings on the main preview. The menu shows Display 1 as the default audio source. Synthetic rendering exercises five sources and stereoscopic output. |
| Android XR emulator | Both variants ran the native XR instrumentation case for five separate panels in Full Space. |

## Physical Aura results

On the physical XREAL Aura Android XR puck (API 34, ARM64), both signed viewers installed side by side and launched in Home Space. Primary entered Full Space and returned to Home Space. Three debug instrumentation cases passed per viewer on the same puck. The XR-specific case created five native panels, observed synthetic frame delivery on each panel, moved and resized one panel, and exercised recenter and Home Space return. It checked app behavior and render-buffer delivery. Optical alignment and XR screenshot redaction require separate checks.

Paired wireless ADB freed the puck’s USB port for an UltraSemi USB3 Video capture card (`345f:2130`). ScreenDock XR received both Android grants and enumerated advertised MJPEG and YUY2 modes. The ordinary claim encountered the firmware’s `uvcvideo` driver. An exact driver handoff enabled live MJPEG at 1920 × 1080 and 30 fps over USB SuperSpeed. In a run spanning Full Space and Home Space, the controller reported 2,916 assembled frames, 2,912 decoded frames, zero transport errors, and a 44,642 KiB capture buffer reservation. Stop returned both video interfaces to the stock driver, as checked on the puck.

Earlier runs returned USB protocol errors in tested YUY2 modes and on some reopens. Companion reopened the card without a cable reconnect after adding the selected bulk endpoint’s idle sequence. The camera service exposed no external UVC provider for this card.

Direct UAC opened on explicit selection at 48 kHz, with the puck selected by Android for playback. A USB retry error interrupted an early audio session while video continued. After transient resubmission recovery was added, Companion detected a non-silent USB audio signal and reported one underrun in its initial diagnostics. Optical delay, measured A/V timing, and five-card capture remain pending. See [performance](performance.md#observed-load-on-one-aura-card) for the sampled load and [capture compatibility](capture-compatibility.md) for the physical setup.

Both real Home Space windows remained visible during a focus switch. The Companion process and its captured video and audio stayed active while ScreenDock XR received focus. A later attempt to select the same card in ScreenDock XR returned Busy. Companion retained its running video and AudioTrack session. One physical card was available for this test.

One earlier run reached the 10-minute video checkpoint at 19,235 assembled and 19,212 decoded frames. The five-minute Companion video and audio checkpoint ended at 11,087 assembled and 11,078 decoded frames. Neither run showed USB transport errors or stale drops at those checkpoints. See [performance](performance.md#observed-load-on-one-aura-card) for start values, buffer reservations and PSS.

The delivered UI keeps controls in a menu opened by tapping the live picture. Display 1 is the default audio source when its USB card has live video and supported audio. The emulator instrumentation covers the menu and default selection. The earlier physical capture tests used manual selected-card audio.

## Outstanding hardware coverage

- Retest YUY2 on the Aura card after the bulk reopen fix and try a second verified UVC model. Verify the USB 2 notice with an actual High Speed connection.
- Capture two distinct cards in two visible viewers, then run up to five inputs in one workspace through a powered hub. Finish a 30-minute uninterrupted run.
- Confirm audible automatic Display 1 playback and A/V offset across output routes. Measure optical latency and check secure rendering in the target Android XR runtime.
- Verify physical VITURE, RayNeo and Rokid axes, pose recovery, and confirmed 2D and SBS output. Retest these behaviors for Aura phone tracking on the USB‑Ethernet link.

See [testing](testing.md) for the automated checks and the [hardware matrix](hardware-test-matrix.md) for reproducible physical procedures.
