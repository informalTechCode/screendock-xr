# Capture compatibility

Choose a USB Video Class (UVC) capture card that offers MJPEG or packed YUY2 over USB. ScreenDock XR reads the card’s advertised formats, dimensions and frame intervals, including fractional rates, and supports bulk and isochronous transfers. Cards that offer only NV12 or inter-frame compressed video such as H.264 require a different decoder. Changing the layout or resizing a window keeps the current USB mode.

## Observed setups

| Host and capture hardware | Settings | Result |
| --- | --- | --- |
| XREAL Aura Android XR puck, API 34, one UltraSemi USB3 Video `345f:2130` | USB SuperSpeed, MJPEG 1920 × 1080 at 30 fps | Live video in Home Space and Full Space after a scoped `uvcvideo` handoff. Stop returned both video interfaces to the stock driver. After the bulk endpoint cleanup, Companion reopened the card without a cable reconnect. |
| Same Aura and card | YUY2 1920 × 1080 at 30 fps over USB SuperSpeed | On December 2, the viewer prepared 435 raw frames in 15 seconds with zero transport errors. Earlier 640 × 480 tests at 30 or 60 fps returned a USB protocol error. Those lower modes still need a retest. |
| Same Aura and card, in Companion | MJPEG 1080p30 plus selected USB audio | Video and non-silent USB audio continued through the five-minute checkpoint and a Home Space focus switch. A competing attempt from ScreenDock XR returned Busy. |
| XREAL Aura Android XR puck, Elgato Cam Link 4K `0fd9:00a1` | 1080p HDMI source, Automatic selected MJPEG 1920 × 1080 at 30 fps over USB SuperSpeed | On November 30, 2026, the Primary debug viewer decoded 177 frames in six seconds with zero USB transport errors. [Physical test](hardware-test-matrix.md#cam-link-4k-on-the-aura-puck-november-30-2026) |
| Same Aura and Cam Link 4K | YUY2 and MJPEG at 1920 × 1080 and 30 fps over USB SuperSpeed | Each format delivered about 30 fps in two 35-second runs. In this configuration the card advertised 3840 × 2160 in MJPEG and up to 1920 × 1080 in YUY2. [Physical comparison](performance.md#yuy2-and-mjpeg-on-the-aura-puck-december-2-2026) |
| Standard Android phone or tablet | USB host and compatible UVC card | Android 10 and 14 x86-64 emulators passed app checks with synthetic frames. Physical phone/card and cable coverage is pending. |
| Aura puck with UltraSemi USB3 Video and DJI Pocket 3 attached | UltraSemi in Display 1 at 1080p30 MJPEG | The viewer listed the DJI for Display 2 while the UltraSemi was assigned. Simultaneous capture from two cards and sustained five-card capture still need physical verification. |
| Intermittent detection through a dongle | Connect the same card directly, then through the dongle using both connection orders | Physical reproduction with the affected dongle is pending. Use the [dongle checks](usb-connections.md#when-a-card-is-missing-through-a-dongle) to compare results. |

The table records the mode negotiated between the card and Android. The HDMI source and passthrough can have different resolution and frame rate limits. The [release debrief](first-build-debrief.md#physical-aura-results) records the exact tests and the [USB guide](usb-connections.md) covers card, cable and hub limits.

## Choose a mode

At the same resolution, uncompressed **YUY2** usually gives cleaner text and needs less CPU work for decoding. It uses more USB bandwidth. **MJPEG** compresses each frame, which can make higher resolutions or frame rates possible over the same connection. JPEG decoding adds CPU work, and compression can soften fine detail.

**Automatic** compares the pixel counts of all advertised YUY2 and MJPEG resolutions. It requests the largest resolution and prefers YUY2 when both formats offer that size. For example, a card advertising MJPEG up to 3840 × 2160 and YUY2 up to 1920 × 1080 will start with 3840 × 2160 MJPEG.

Within the selected format and resolution, Automatic prefers 30 or 29.97 fps. If neither is offered, it chooses the closest advertised rate below 30 fps, or the closest higher rate if all the rates are above 30 fps. A card offering 4K only at 15 fps and 1080p at 30 fps therefore starts at 4K15. To prioritize motion, you can select 1080p30 manually.

If the highest mode exceeds USB bandwidth and the other format offers a resolution above 1080p, Automatic tries the largest such mode first. For example, if a card offers 4K in both formats and 4K YUY2 exceeds the available bandwidth, Automatic tries 4K MJPEG next. For an initial request of 4K or higher, if that high-resolution retry fails or is unavailable, the viewer can fall back to an advertised 1080p mode in the same orientation, preferring the original format. Once it steps down, further retries stay at or below 1080p.

If a mode fails to negotiate or opens without producing a first frame within five seconds, Automatic can also retry with the other advertised format. This works from YUY2 to MJPEG and from MJPEG to YUY2. A manual choice requests the exact format, dimensions and rate.

During USB negotiation, a card may report a larger maximum frame than it advertises in its descriptors. The viewer uses the larger value for its capture buffers while enforcing the 18 MiB frame limit and the shared capture memory budget.

For manual selection, open **Controls → Capture format & resolution**. Choose an advertised format, then a resolution, then a frame rate. The resolution label shows the pixel dimensions and their ratio, such as **1920 × 1080 · 16:9** or **1920 × 1200 · 16:10**. If the card declares a different picture shape, both ratios appear. On the tested Cam Link, **640 × 480 · 4:3 grid · 16:9 picture** means the card supplies 640 × 480 pixels for widescreen display. The rate list shows the timings available for that format and resolution, including fractional rates such as 29.97 or 59.94 fps. Choosing the rate reopens that input.

## Permission and interface ownership

A card can be discoverable and grantable while its USB interfaces are owned by a kernel driver. ScreenDock XR uses Android’s USB host grant for direct UVC. Android Camera2 requires an OEM-provided external-camera integration to expose a kernel-owned UVC device to applications. The tested Aura firmware had no such provider for this card. See the [Android external camera documentation](https://source.android.com/docs/core/camera/external-usb-cameras).

ScreenDock XR attempts a normal claim first, then can request the selected stream from a recognized class driver. Interfaces owned by another direct USB app remain Busy. If the capture card returns a persistent protocol error after a mode change, reconnect it and select a known working mode.

Each video startup attempt reads the selected device’s active USB configuration once and uses it for both video and audio mode discovery. Audio takes its own authorized connection when playback starts. If a connected, authorized card encounters a temporary startup failure, ScreenDock XR can retry twice. A persistent error remains available in **Controls**. A denial, a busy interface or a disconnected card requires you to resolve the cause and select the input again.
