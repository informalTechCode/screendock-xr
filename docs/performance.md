# Performance

## Memory and rendering work

Each viewer process has a 224 MiB capture budget shared across its inputs. Reservations account for the maximum frame size from USB descriptors and negotiation, native assembly, two encoded work slots, up to three decoded ownership slots and a transfer allowance. Platform JPEG internals, graphics textures and XR or EGL swapchains add memory outside this budget. When testing three Home Space viewers, collect memory and frame counters for each package. The viewers share the puck’s USB bandwidth and thermal limits.

The renderer uploads a texture on frame change. YUY2 uses a packed texture and a shader for color conversion. MJPEG uses Android’s JPEG decoder into reusable Bitmap storage, then a direct GL upload. One mesh and shader program serve each GLES destination. The ordinary glasses workspace shares one render engine and one per-source texture across eyes. The Android XR compositor produces the final spatial view, using one app-owned surface per live panel.

Conservative frustum culling skips updates for offscreen panels. Capture continues to drain endpoints. Rendering and frame leases impose bounded in-flight work without a five-source barrier.

Automatic mode requests the highest pixel count the card advertises across YUY2 and MJPEG. At the same resolution it prefers YUY2, which avoids JPEG decoding, then 30 or 29.97 fps within the selected format and resolution. To reduce decode load on a card whose largest mode is MJPEG, you can select a smaller YUY2 mode under **Controls → Capture format & resolution**. [Choose a capture mode](capture-compatibility.md#choose-a-mode)

For the active display’s frame counters and buffer reservation, open **Controls → Application settings**, turn on **Developer tools** and choose **Capture statistics**. The budget is reserved per negotiated source. For example, the tested 1080p30 MJPEG card reserved 44,642 KiB of capture buffer capacity. PSS is a separate, device-level metric that includes proportional shared resources and can change as pages become resident. Neither budget value is a measurement of source-to-eye latency.

## YUY2 and MJPEG on the Aura puck, December 2, 2026

The physical Aura puck (Android API 34, firmware UXP4.261012.001.O5) exposed no MJPEG decoder in Android’s list of 68 decoder entries, including aliases. ScreenDock XR decodes MJPEG into a bitmap on this device. YUY2 skips JPEG decoding and uses the GPU for color conversion.

The Primary debug viewer captured the same Elgato Cam Link 4K over USB SuperSpeed at 1920 × 1080 and 30 fps. Each run lasted about 35 seconds. CPU time covers all threads in the viewer process.

| Run | Format | Complete frames | Frames ready for display | Process CPU time |
| --- | --- | ---: | ---: | ---: |
| 1 | YUY2 | 1,053 | 1,053 | 19.33 s |
| 2 | MJPEG | 1,053 | 1,052 | 30.92 s |
| 3 | MJPEG | 1,054 | 1,054 | 26.86 s |
| 4 | YUY2 | 1,054 | 1,054 | 21.27 s |

Both formats delivered about 30 fps with zero reported transport errors, decode failures or stale drops. Across the two runs of each format, the viewer used 40.60 seconds of CPU time with YUY2 and 57.78 seconds with MJPEG. YUY2 reduced process CPU time by about 30% at the same resolution and frame rate. An earlier attempt stopped before capture when Android reported critical throttling (status 4). Android reported severe throttling (status 3) throughout all four completed runs. A longer comparison from matched starting temperatures is still needed to measure steady-state temperature. A separate UltraSemi USB3 Video run at 1080p30 YUY2 delivered 435 frames in 15 seconds with zero reported transport errors.

## Observed load on one Aura card

The two checkpoints below used a single UltraSemi USB3 Video `345f:2130` card over USB SuperSpeed at 1920 × 1080 and 30 fps in MJPEG. These were warm-start samples. Frame counters include work before the first sample.

| Viewer and interval | Complete frames | Decoded frames | Transport errors and stale drops | PSS |
| --- | --- | --- | --- | --- |
| ScreenDock XR, 10 minutes | 1,233 → 19,235 | 1,232 → 19,212 | Both stayed at zero | 72,235 → 80,053 KiB |
| Companion with selected audio, 5 minutes | 2,068 → 11,087 | 2,065 → 11,078 | Both stayed at zero | 71,562 → 82,219 KiB |

Android reported thermal status 2 at the sampled checkpoints. The Companion AudioTrack showed one underrun throughout the measured interval. These samples establish short runs on one input, with synthetic five-texture and panel tests providing separate coverage of renderer behavior. They leave the five-card, 30-minute trial, 4K, thermal-pressure response, CPU/GPU percentiles, and end-to-end latency pending.

For future device measurements, report CPU and GPU p95 composition time separately against a target below half one display interval. Record source modes, output refresh rate, topology, thermal changes, PSS, disconnections and mode changes. Use the [sustained load procedure](hardware-test-matrix.md#measure-sustained-load-and-optical-latency).
