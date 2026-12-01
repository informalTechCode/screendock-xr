# Troubleshooting

Start in **Controls** and select the affected display. The capture status, **Select input**, **Video mode** and **Audio source** are available there. For a live monitor, open **Settings**, turn on **Developer tools** and choose **Check input**. Leave the panel open to see USB status, measured frame rates, incoming audio level and the output route. For transport errors, clock drift and buffers, choose **Capture statistics** in Settings. Each viewer remembers its own Developer tools setting.

## USB card and picture

| What you see | What to check |
| --- | --- |
| The feed is visible in the viewer but blank in a screen recording or screenshot | The viewer protects its picture by default. To record it, turn on **Controls → Settings → Developer tools → Allow screen recording** in each viewer you want to include. [Recording a feed](user-guide.md#record-a-feed) |
| Empty input picker | Leave **Controls → Select input** open while you connect the card. New cards appear as Android exposes their USB video interfaces. Check other display tabs for an existing assignment. If the card appears only when connected directly, follow the [dongle checks](usb-connections.md#when-a-card-is-missing-through-a-dongle). |
| Another app prompts on plug-in, but ScreenDock XR does not | ScreenDock XR requests capture access when starting with a sole card or after **Controls → Select input**. The viewer must be focused for the automatic attempt. An existing grant skips the USB prompt. A plug-in chooser can also be Android asking which app to launch for an attached device. |
| **Waiting for USB access** or **USB capture access denied** | Approve the Android USB prompt for the correct card. Review ScreenDock XR’s Camera permission in Android app settings and select the card again. ScreenDock XR and Companion request their own grants. |
| **Capture interface busy or unavailable** | Check whether another display or app has the card open. Stop that source first, then select the card again in your intended viewer. The detail may also show a probe or transport failure, so check the selected mode if the card is free. |
| A card appears under the other viewer’s name | Choose a free card. To move the busy card, stop its display in the current owner, then select it in the intended viewer. |
| A picture stalls through the dongle | In **Check input**, compare incoming and decoded rates. If the card offers a lower-bandwidth suggestion, try it on the affected display. **Restore previous mode** undoes a successful trial. |
| **Waiting for a picture from the source** | Confirm that the HDMI source is awake and connected to the card’s input. Try a known unprotected test pattern with a compatible HDMI mode. If the card still produces no picture, try **Controls → Video mode → Automatic · balanced**. You can also select a smaller advertised resolution or use the suggestion in **Check input** when available. |
| **No supported MJPEG or YUY2 modes** | Check the card’s actual USB formats. A resolution advertised on the box may describe HDMI input or passthrough. Use a card exposing MJPEG or packed YUY2 over UVC. |
| **Capture stopped after a transport error** | Try the last known working mode. If stop and reselect fail, reconnect the card. For repeated failures, test one card directly before adding a hub or other cards. On the tested Aura setup, 1080p30 MJPEG worked and earlier YUY2 attempts returned USB protocol errors. |
| **USB 2 link** or **Unknown USB speed** | Read the [USB connection guide](usb-connections.md). A USB-C plug leaves the actual link speed undetermined. Test the complete path from card to host. |
| Thick black bars around the image | For an upright phone picture with bars on the sides, select its display and choose **Display settings → Picture framing → Portrait crop · flip aspect ratio**. Try **Tall phone crop · 9:20** for a narrower phone image. To fit the Aura window to the chosen picture, use **Fit window to source** in single-feed Home Space or Full Space. On a phone, rotate or resize the Android window to match the feed. |

A card can be visible in the picker and granted to the app while its data interface is still owned by the system driver. ScreenDock XR tries an ordinary USB claim first. For a supported interface owned by a recognized Android class driver, it can request a scoped handoff. A busy interface owned by another direct USB client stays with that client. See [capture compatibility](capture-compatibility.md#permission-and-interface-ownership).

## Audio and output routing

1. Confirm the target display has live video. In **Controls → Audio source**, choose **Display 1 (automatic)** or the explicit entry for a supported live source. If the display is absent, its USB audio format or channel layout may be unsupported or ambiguous.
2. Check that the HDMI source sends audio to the card. Try a known tone routed over HDMI. In **Check input**, read **Playback route**. A connected USB camera can become Android’s media output. If that happens, select your usual listening device in Android’s output controls if available, or disconnect the camera briefly to test. Check media volume on the new route.
3. Open **Check input** and choose **Play test tone**. If you hear the tone while the selected audio stream reports silence, check the HDMI source’s mute, output and channel configuration. If the meter moves but the tone is also inaudible, check the current Android output route, media volume and audio focus.
4. If audio focus, USB access, privacy settings or the output changed, open **Audio source** and choose again. A healthy picture can continue while audio is muted or unavailable.
5. If game sound stops whenever you start YouTube, check **Controls → Settings → Mix with other apps** in the game viewer. It is on by default. If you prefer to keep it off, pause YouTube before reselecting the game audio.

**If the glasses also go silent with ScreenDock closed**, play audio in another app with the glasses connected. Attach the empty USB hub, then add each camera or card separately. If sound moves when you add one device, check Android’s media output for that device and select **XREAL AURA** if offered. On our puck the DJI Pocket 3 advertised a USB headset output, while the card labeled **USB3 Video** appeared only as an audio input. The Aura glasses themselves use USB audio, so leave Android’s global **Disable USB audio routing** switch off for this test.

If Android still lists **XREAL AURA** as the output and the glasses stay silent, unplug the glasses from the puck and reconnect them. In a physical test with ScreenDock closed, YouTube kept playing and Android showed a signal on the Aura output even after the capture dongle was removed. Reconnecting the glasses restored audible playback. The dongle was unplugged during that recovery.

**If adding a DJI Pocket 3 silences the glasses**, disconnect just the DJI’s USB cable and leave the dongle and HDMI capture card attached. On our Android 14 XR puck, YouTube stayed audible when the dongle and **USB3 Video** card were attached. Adding the DJI moved YouTube to the camera’s USB headset output. The system picker showed a single **USB** entry, and reconnecting the glasses also reconnected the camera’s audio endpoint, which Android selected again.

If silence continues after unplugging the DJI, keep the DJI unplugged while reconnecting the glasses. In one test, setting the system media preference to Aura moved the live YouTube track to the glasses’ output, but the wearer still heard silence. When the DJI was then removed, the puck’s USB audio driver tried to open playback on the input-only capture card and reported that the output was missing.

See [audio compatibility and timing](audio.md) for the supported UAC formats and the behavior of the optional alignment buffer.

## Windows and glasses

| Symptom | What to check |
| --- | --- |
| Companion stops when you leave its window | Keep both windows visible in an OS multi-window layout or Aura Home Space for continuous capture. A fully backgrounded viewer releases capture and reopens its assigned card when visible and unlocked. If the card was reconnected or its grant expired, use **Select input** in Companion. |
| Only one floating workspace opens on Aura | One app can own Full Space. Add displays within that app or open Primary, Companion and Companion 2 in Home Space for three independent windows. |
| **Workspace unavailable** names a viewer that could not confirm release | Update all installed ScreenDock viewers to the same build and try entering the workspace again. You can reopen a viewer that already closed from the app launcher. |
| A paired setup cannot restore both displays | Install matching releases of both viewers. In Home Space, keep both windows visible, check each card’s USB grant and choose any missing or ambiguous assignments. |
| **External display unavailable** | Verify the phone, adapter, dock and glasses form a compatible video-output path. The glasses must appear as a separate Android display for this workspace. |
| **This display does not advertise secure surfaces** | Try a compatible secure external display path. The viewer requires Android’s secure-display capability for an external presentation. |
| **External display is busy** | One viewer at a time can present on the external display. Confirm **Enter Workspace** to close the other matching viewers. If an older viewer or another build still has an external workspace open, close it there and retry in the viewer you want to use. |
| **Move screen** is missing or dimmed on the phone | Open the external workspace. If the glasses show tiles, choose **Controls → Glasses controls → Use spatial layout**. In **Controls**, select a display tab with a live input, then tap **Done**. The trackpad shows **Move screen** for that display. If a screen is out of sight, choose **Glasses controls → Recenter**. [Trackpad gestures](window-behavior.md#ordinary-android-external-glasses) |
| Picture displays but head turns do not move it | Confirm your exact glasses model in the [support matrix](glasses-support.md), select it under **Glasses controls**, grant USB tracking access and wait for a valid pose. Unsupported models use display-only output when the display path works. |
| **Unconfirmed stereo geometry** | Use the glasses’ controls to return to 2D and reopen the workspace. Stereo needs both a confirmed glasses mode and a matching Android display raster. |

## Report a reproducible problem

Include viewer and version, Android or puck model and OS version, card and hub models, USB speed, selected format/resolution/frame rate, number of active feeds, whether the window was visible, and the exact status text. For audio include the displayed route and signal status. Try to reproduce with a synthetic HDMI pattern or tone. Omit USB serials, personal screen content and audio recordings. For privacy or security reports, use the [private reporting route](../SECURITY.md).
