# Hardware test matrix

Use synthetic patterns and tones for tests. Record the viewer version or source commit, device and firmware, card model and USB VID:PID, cable and hub topology, negotiated speed, format and mode, output refresh rate, and the number of active feeds. Keep serial numbers and real user screen or audio content out of the report. Record each case as passed, failed, or pending with the reason. See the [first-build results](first-build-debrief.md) for measured examples.

| Setup | Procedure |
| --- | --- |
| XREAL Aura with Android XR puck | Install the three matching signed APKs. Open Primary, Companion and Companion 2 in Home Space. Switch one viewer explicitly to Full Space and back. Connect one card, then two, then five through a powered compatible hub. Select actual MJPEG and YUY2 modes. Move, resize, fit, overlap and recenter the content panels. Lock/unlock and detach USB. Check for stale pixels and screenshot/recents behavior. |
| Phone in external-display mode | Use a phone that supports DP Alt Mode and USB host at once. Connect VITURE Pro 2 XR, RayNeo Air 3S Pro or Air 4 Pro, or Rokid Air/Max through a compatible dock. Verify device identity, axes, yaw drift, recenter, tracking loss and recovery. Confirm 2D and matching full SBS output and inspect both eyes with synthetic imagery. |
| Rokid Air or Max brightness | Select the exact connected glasses for tracking. In Glasses display settings, record the reported starting level, select a different **Glasses brightness**, and verify the readback and the visible change. Restore the starting level and verify it again. Record the model and firmware. |
| XREAL Aura connected to a phone | Start with Aura connected directly by USB‑C. Open the external workspace, select **Track XREAL Aura** and grant USB access. Confirm all three rotation axes and recenter. Choose 2D and then side-by-side in Glasses display settings. Check the reported mode and raster, inspect a synthetic picture in both eyes, and return to 2D. Try Automatic and each advertised same-resolution refresh rate, recording both the requested and active rates. Repeat with Wi‑Fi and mobile data off, then through the dock with a synthetic capture input. Unplug Aura and confirm tracking stops. Record whether the phone exposed a secure display and a USB‑Ethernet link in each setup. |
| Concurrent viewers | Assign three cards to separate Aura Home Space windows and run the handoff check below. On a phone, open an external workspace in one viewer, then choose the same secure display from another matching viewer. Cancel and verify the first presentation continues. Repeat, confirm, and verify the glasses show the second viewer and it can open the released card. |
| USB throughput | Use confirmed High Speed and SuperSpeed topologies; add a USB 2-only card and a backend returning Unknown. Check toast deduplication, replug and downgrade, and actual advertised modes. Preserve topology, model, firmware and negotiated mode with results. |
| Selected USB audio | Use a composite UAC1/UAC2 capture card, a second distinct card, and a known flash/click source. Check automatic Display 1, explicitly selected audio, mute and switching, privacy and focus loss, unplug, wired headset route change, and information shown in the controller. Measure physical A/V offset and drift externally. |
| Sustained load and latency | Run at least 30 minutes with up to five distinct synthetic HDMI patterns, mixed negotiated rates, movement, settings changes, and thermal monitoring. Track queue/memory, late-frame and render timing distributions. Use a high-speed external camera or equivalent physical tool for source-to-eye latency. |

For input monitoring during these tests, select the display, open **Controls → Settings**, turn on **Developer tools** and choose **Check input**. Use **Capture statistics** in the same menu for counters, clock drift and buffers. Enable Developer tools separately in each installed viewer.

## Verify first connection and ownership

1. On a cold viewer launch, start with no cards connected. Verify the idle screen and Controls button. Plug in one card while focused. Check that Android shows the appropriate grant if needed and that the first configured display begins negotiating without opening the manual picker.
2. With video running, lock and unlock the device, then repeat by fully backgrounding and returning to the viewer. Check that capture releases while hidden and that the same card, display and mode resume once visible and unlocked. Repeat with an explicitly stopped input, a revoked permission and a card replaced during sleep. Check that each stays idle until you choose **Select input**.
3. Relaunch with two cards connected. Verify that **Capture for Display 1** opens once and waits for a choice. Cancel and check that the picker stays closed. Relaunch and pick one card while leaving the other idle. Attach similar cards one at a time if labels are identical. Put a different moving test pattern on each HDMI source and verify each assignment.
4. In ScreenDock XR’s Home Space window, choose **Controls → Open Companion**. In that window, choose **Controls → Open Companion 2**. Keep all three windows visible and assign a different moving source to each. In each input picker, verify that the other two cards show **In use by** with the correct owner and cannot be selected. Stop one input and confirm it becomes selectable while the other two feeds continue. Record focus, visibility and measured incoming frame rate for each viewer.
5. With all three feeds running, choose **Enter workspace** in one viewer, then **Cancel**. Verify that all three still show moving pictures and the same cards. Enter again and confirm. Check that the two other viewer windows close. In the remaining viewer add a display for each released card, select it, allow USB access if requested, and verify the moving picture. For an audio-capable card, select it under **Audio source** and listen to its test tone. Repeat with each viewer initiating the switch.

### Three Home Space viewers, November 30, 2026

On the API 34 Android XR emulator, each viewer opened the other two through Controls. All three reported visible Home Space windows at the same time. On the physical Aura puck, all three matching debug APKs installed together with distinct Android UIDs and launcher entries. The simultaneous three-card video test above still requires a live signal on each input.

Each viewer also initiated a Workspace handoff on the XR emulator. Cancel and Android Back kept all three tasks open. Confirming removed the other two tasks and opened Full Space in the initiating viewer. The receiver waited when the test held either its video or audio worker busy. Use step 5 above to verify a released physical card can be selected and played in the remaining window.

### Physical Aura observation, November 29, 2026

The Aura puck enumerated an UltraSemi USB3 Video (`345f:2130`) and a DJI Pocket 3 (`2ca3:0023`) at the same time. The 0.2.0 debug viewer opened the UltraSemi in Display 1 at 1920 × 1080 MJPEG, 30 fps nominal, over USB SuperSpeed. With that input assigned, Display 2 offered the DJI. This confirms two-source discovery and one negotiated stream. Concurrent decoded frame rates require both sources to be active while the glasses are worn.

### Cam Link 4K on the Aura puck, November 30, 2026

The HDMI source was on and set to 1080p. The Primary 0.3.0 debug build selected MJPEG 1920 × 1080 at 30 fps over USB SuperSpeed on the Elgato Cam Link 4K (`0fd9:00a1`) in **Automatic · balanced**. With buffers sized for the negotiated maximum frame, the card accepted the mode. Reselecting its fixed bulk interface after COMMIT produced zero frames before timeout. Starting transfers directly after COMMIT yielded 177 decoded frames in six seconds. Reopening the same card yielded 178 decoded frames in another six seconds. Both runs reported zero USB transport errors. Display 1 also reopened at 1080p30 from the viewer.

### XREAL Aura connected to a phone, November 29, 2026

On a Samsung SM-F976U running Android 17, Android reported a secure **XREAL AURA** external display at 1920 × 1080 and 60 Hz. Android also advertised 90 Hz and 120 Hz at that resolution. It enumerated a DJI Pocket 3 on USB and exposed no wired Ethernet interface or route to the Aura tracker in this configuration. Physical switching to 90 or 120 Hz, Aura input-mode changes, in-glasses panel placement, video from the Pocket 3 and 3DoF tracking remain pending verification.

## Restore two physical inputs in Home Space

Use two moving patterns with distinct names and easily distinguished audio signals. Assign one card to Primary and one to the original Companion, dim one display and enable audio in both. Save the paired setup. Load it from Companion and check both assignments, names, brightness levels and audible sources. With Companion 2 playing a third source, verify that restoring the pair leaves the third assignment and its audio intact. Mute one viewer and check that the others remain audible. Repeat the paired restore with one card unplugged, then with two cards of the same model. Record which missing or ambiguous assignments require a choice and whether a later USB grant succeeds.

## Check the picture and spatial sizing

Use a border pattern with a marker in each corner. On Aura, check a 16:9 source and a source with a different aspect ratio in single-feed Home Space. Compare the visible window shape before and after **Allow free window resizing** and **Fit window to source**, then confirm all four markers remain visible. Tile multiple feeds and verify window resizing remains free. In Full Space use **Fit window to source** on one panel. Verify its center, depth and angle stay the same and other inputs continue. For an external display, confirm head turns in each axis and verify both complete pictures in confirmed SBS with a matching raster.

In Home Space, select **Tile feeds** with two widescreen test patterns. Start with a wide window and raise its height until the pictures stack. Expand the window diagonally and verify that both pictures grow, remain in display order and retain all four corners.

On a phone with a secure glasses display and two live test patterns, open the external workspace before enabling tracking. Use **Move screen** to place one feed with several short strokes. Adjust **Closer** and **Farther**, then tap **Done moving**. Drag the other feed by its top grip and resize it from the lower-right handle. Verify the first feed holds its position, taps on a picture open settings, and the phone shows only the trackpad or controls. Move a feed out of view and use **Recenter** to recover both. Repeat with tracking enabled on supported glasses and check the placements as you turn your head.

With two live Full Space panels, grab one by its handle and place it at a different depth. Drag its resize border, release, and verify the second panel holds its position and keeps playing. Repeat with the aspect lock enabled. Enlarge the controller by its border and select a settings control. With settings open, press Back and verify the viewer returns to Home Space with both inputs still assigned.

Scatter the live panels in Full Space, turn your head and press the glasses’ centering button. Verify ascending display numbers from left to right, the middle picture centered for an odd count and the middle gap centered for an even count. Repeat with a portrait panel beside a wide panel. Click a picture once to open that display’s settings, double-click to enlarge and restore it, and hold to open Quick Settings. Choose **Rotate picture** on a sideways feed, turn it upright and verify that text reads correctly and the neighboring feed keeps its orientation. Moving a handle should complete the move without opening a menu.

Move and angle a display, then press and hold near two different corners. Check that the settings window opens at the pinch point and is close in size to the video. Try a large landscape display and a small portrait display. Read the menu labels through the glasses, adjust brightness and check that the controls keep their width. Closing settings should return the controller to its previous position and size. Re-enter Full Space twice and check that the displays keep the same distance each time.

Dim one Full Space panel to 50% and check the neighboring feed and controller. Enlarge the dimmed panel, verify its center and angle against a fixed reference, and restore its original size. Through a hub, try an advertised lower-bandwidth mode on one input. Verify the negotiated format and measured rates in **Check input**, then restore the previous mode and check continuity of the other feed.

## Verify audio and A/V offset

Use an HDMI source that emits a repeating synthetic flash and click together. With a supported card in Display 1 and an unlocked device, verify the default begins audible playback. Check the route and signal indicator in diagnostics. Mute, choose another live card and return to automatic. Test volume, focus loss, USB unplug, and an output-route change. In each step record whether video continued, whether Android changed audio focus, and which route was active.

With all three viewers visible in Home Space, assign one audio-capable card to each and play a distinct sound through every card. Enable each source and listen for all three on the same output. Mute each viewer in turn. Save and reload the Primary and original Companion pair and a local setup for Companion 2. Start playback in another media app and check how each viewer responds with its selected mixing policy.

On the puck, verify **Controls → Settings → Mix with other apps** is on by default after a new install or an upgrade from v0.2.0. Play a video in YouTube and listen for both the video and the capture card on the glasses. Mute the game in **Audio source** and verify that YouTube remains audible. Repeat with mixing off and check how the viewer responds when YouTube takes focus. Record the actual playback route, especially if a USB camera is attached.

In **Check input**, silence the HDMI source and verify the incoming meter falls while the card stays connected. Play the test tone on the selected Android route and listen for it at the expected output. Restore the source audio and compare the meter with the audible signal.

If the Aura goes silent after a hub reconnect, leave the hardware attached and note which apps are playing. Choose **Retry glasses audio**. Check that the card’s audio interface is released for at least five seconds while its video continues, then reacquired for the same display. Record the route Android reports and whether the wearer hears the game. If silence persists, open Play Store and return to ScreenDock. Record that listening result separately and compare the driver’s USB playback close and open times with both attempts.

For A/V offset, use an external tool that timestamps screen light and playback sound on one clock. Take a series of flash and click pairs near the beginning and end of the run. Report the sign convention, median, spread and drift across the interval. ScreenDock XR’s receipt and buffer diagnostics help interpret the result. The measurement should include the display and audio output path.

## Measure sustained load and optical latency

1. Record a baseline with one known working input, then add distinct feeds one at a time. Keep mode, topology and output refresh in the log. Use a powered hub if needed. Stop if a feed drops and capture the exact status and mode.
2. Run at least 30 minutes with the selected feeds. Sample complete frames, decoded frames, transport errors, stale drops, buffer reservations, PSS and thermal state at regular intervals. Record changes to layout and input modes. Use system profiling tools for p95 CPU and GPU composition time.
3. For source-to-eye latency, film a common visual timing event in the source and through the viewing optics with a suitable high-speed camera or equivalent external equipment. Compare the same event in the two views. Report the effective time resolution, sample count and spread.
