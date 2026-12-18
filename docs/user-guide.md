# ScreenDock XR user guide

## Install or update

All three viewers run on Android 10 or later with a 64-bit ARM or x86 Android system and OpenGL ES 3. USB host support is required to capture video. A phone or tablet can show the picture on its own screen. Glasses are optional.

| APK under release **Assets** | App in the launcher | When to use it |
| --- | --- | --- |
| `ScreenDock-XR-<version>-<commit>.apk` | ScreenDock XR | Start here for one viewer with up to five inputs. |
| `ScreenDock-XR-Companion-<version>-<commit>.apk` | ScreenDock XR Companion | Install alongside the first viewer for a second window in Aura Home Space or supported Android multi-window. |
| `ScreenDock-XR-Companion-2-<version>-<commit>.apk` | ScreenDock XR Companion 2 | Install for a third independent Home Space window. |

**Install on Android**

1. Open the ScreenDock XR release on the Android device. Expand **Assets** and download the APK from the table above. The version and commit in the real filename identify the build. [GitHub Releases](https://github.com/informalTechCode/screendock-xr/releases)
2. Open the APK from **Downloads**. If prompted, follow Android’s settings link to allow installation from the browser or file manager that opened the APK. Return to the installer and tap **Install**, then **Open**. Android and device management settings can affect which installation options appear.
3. For three windows, repeat with the Companion and Companion 2 APKs from the same release. Each viewer keeps its own USB grants and saved layout.

**Install from a computer**

Use this route if you have a puck without a convenient file browser. Install Android SDK Platform Tools on the computer, enable **Developer options → USB debugging** on the device, connect it with a USB data cable and approve the debugging prompt on the unlocked device. Run the commands below from the folder containing the downloaded APK, replacing the quoted filename with its actual name. If several devices appear, use `adb -s DEVICE_ID install -r "downloaded-filename.apk"`. Wireless debugging can free a puck’s USB port for capture. [Android Debug Bridge setup](https://developer.android.com/tools/adb) · [Connect an Aura puck wirelessly](development.md#choose-a-test-device)

```sh
adb devices -l
adb install -r "downloaded-filename.apk"
```

**Update an existing installation**

Open the newer release APK for each installed viewer and choose **Update**, or use the same ADB install command. The release application IDs are `io.github.informaltechcode.quietview`, `io.github.informaltechcode.quietview.companion`, and `io.github.informaltechcode.quietview.companion2`. Installing over the corresponding release preserves its local setups. Uninstalling a viewer erases its saved data, including paired setups stored in the primary viewer. If Android rejects the update, check the version and signing certificate first. The release includes `SHA256SUMS.txt` for checking the downloaded files. [Verify the APK and certificate](ci-signing.md#verify-and-install-an-artifact)

## Connect video

Use a USB Video Class (UVC) capture card with an HDMI input and a USB data connection. Connect the HDMI cable from the source’s output to the card’s input. Connect the card’s USB data side to the Android device or Aura puck, directly or through a compatible hub. Power on the source and select an active HDMI output. An HDMI adapter intended to send video *out of* a phone does not act as a capture input.

1. Open the viewer and keep it focused. It waits for the list of detected cards to stay the same for about 1.5 seconds, giving cards on a hub time to appear. A new viewer session tries the only detected card in **Display 1**, or in the first configured display if you removed Display 1. This also works when you plug in the first card after opening the viewer.
2. If several cards are available, ScreenDock XR asks which one to use. To choose later, cancel and tap **Select input** on the empty display. You can leave the picker open while you connect a card. A busy card shows which display or viewer is using it. To move that card, open **Controls** on its current display and choose **Stop**. Two display slots are available initially. Attach and assign identical cards one at a time if you need to tell them apart.
3. Approve Camera if Android requests it. Android uses that permission for external USB video. Approve the separate USB access prompt for the card if it appears. An existing USB grant can skip the second prompt.
4. Wait for the first complete frame. **Automatic** requests the resolution with the most pixels across **YUY2** and **MJPEG**. If both formats offer that resolution, it prefers YUY2. It then prefers 30 or 29.97 fps at that format and size. To choose a different mode, open **Controls → Capture format & resolution** and select the format, resolution and frame rate. The resolution label shows both **grid** and **picture** ratios when the capture card reports different shapes. [Choose a capture mode](capture-compatibility.md#choose-a-mode)
5. Choose **Done** to close the menu. Tap anywhere in the live preview to get back to Controls. The Android Menu key also opens it on devices that expose one.

<a href="screenshots/connect-input.png"><img src="screenshots/connect-input.png" alt="Display 1 waiting for a capture card, with Select input above Controls." width="320"></a>
<a href="screenshots/capture-picker.png"><img src="screenshots/capture-picker.png" alt="Capture for Display 1 lists HDMI Capture as available and USB Video as in use by Display 2." width="380"></a>

*Android 14 emulator with simulated USB host support and two example cards. Choose **HDMI Capture** for Display 1. **USB Video** is already in use by Display 2.*

The **Capture input** section in Controls shows **Receiving video** when a live feed is ready. With Developer tools enabled, it shows the active format, dimensions, nominal frame rate and USB speed. Choose **Stop** to close a source while keeping the display slot. To remove the slot, open **Display settings**, choose **Remove** followed by the display’s name, then confirm **Remove display**.

If a portrait monitor appears sideways, select its display in **Controls → Display settings → Rotate picture**. Choose **90° clockwise** or **90° counterclockwise** to turn the picture upright. Each display remembers its rotation.

**Controls → Display settings** shows the selected display’s picture and capture options under its name. **All feeds in this viewer → Picture clarity** is on by default, with **Sharpness** at 50% for text and edges and **Shadow contrast** at 50% for deeper near-black tones. Adjustments apply immediately, and each viewer remembers its own switch and slider settings. When a workspace is open, its controls have a separate section.

When you replug a capture card or its hub, leave the viewers open. Each visible viewer waits for the USB inventory to settle and reopens its previous card in the same display when it can identify it. Video uses the previous mode when available, and the selected audio source resumes when video returns. The viewer automatically requests USB access if Android needs you to approve it again. For identical cards, keep each card in its original hub port. The picker shows the port when Android exposes it. Android may ask for access to more than one matching card so the viewer can check the ports. If the port cannot be identified or you move the cards between ports, use **Select input** to set the assignments you want. **Stop** clears a display’s assignment.

When the device locks or Android backgrounds the viewer, capture pauses. Unlock and return to the viewer to resume. In Full Space, the panels return at their saved positions and sizes relative to the workspace. On a phone, the external workspace reopens when Android makes the same secure display available.

## Find help and check a live input

Open **Controls → Application settings → Help** for an offline guide to workspace shortcuts. In the regular viewer, Android **Back** takes you from Help to Application settings and then to Controls. In Full Space, tap a picture for display settings, hold for Quick Settings and double-tap to enlarge or restore it. Grab the handle to move a panel or drag the border to resize. **Recenter** arranges the panels ahead of you. **Done** dismisses settings. **Back** returns to Home Space. On devices with a Menu key, press it to open Controls.

For a stalled or silent input, select its display tab, open **Controls → Application settings**, turn on **Developer tools** and choose **Check input**. Developer tools starts off and the viewer remembers your choice. ScreenDock XR and Companion each have their own setting. The panel follows the card from USB discovery and permission through the first frame. Compare the negotiated mode’s nominal rate with the measured **incoming** and **decoded** rates. Incoming counts complete frames from the card. Decoded counts frames the viewer prepared for display. Give the counters a moment to sample after changing sources.

**Controls → Capture input** shows the selected display’s active format, resolution, negotiated frame rate and known USB link speed. For measured frame rates, use **Check input**. **Capture statistics** in Application settings shows frame counts, clock drift and buffer use. Application settings also offers **Allow a small audio alignment buffer** while Developer tools is on.

If a dongle struggles with a video mode, review the suggested format and frame rate, then choose **Try lower-bandwidth mode**. ScreenDock XR estimates demand from the modes the card advertises and favors keeping motion smooth. Trying the suggestion reopens that display. Use **Restore previous mode** to undo a successful trial. A failed start or a trial that never supplies a decoded frame triggers one rollback attempt. [Dongle troubleshooting](usb-connections.md#when-a-card-is-missing-through-a-dongle)

## Record a feed

Open **Controls → Application settings**, turn on **Developer tools**, then enable **Allow screen recording**. Return to the picture and start Android’s screen recorder. For a multi-window demo, enable the switch in each viewer you want to include. The recorder captures the display it is recording. A phone showing the workspace trackpad records that trackpad.

<a href="screenshots/recording-settings.png"><img src="screenshots/recording-settings.png" alt="Android emulator Settings panel with Developer tools enabled and Allow screen recording switched on under Screen capture." width="396"></a>

This setting also lets screenshots and screen sharing include the viewer. Capture-card audio stays protected from internal audio recording. The setting stays on in that viewer until you turn off **Allow screen recording** or **Developer tools**. Both switches start off. [Screen capture and privacy](../PRIVACY.md)

## Choose and troubleshoot audio

Display 1 is the default. After your selected card supplies a complete video frame, ScreenDock XR attempts to play its supported USB audio. Capture cards usually receive audio through the same HDMI signal. Check that your source sends audio over HDMI, and use **Controls → Audio source** to mute, select another eligible live display, or restore **Display 1 (automatic)**. If you name Display 1 *Console*, its audio option reads **Console (automatic)**. Android controls the playback device and media volume. See [audio controls and diagnostics](audio.md) if you see video and hear silence.

## Add feeds and Home Space windows

Choose another display tab or **Add display**, then repeat **Select input** with a different card. Choose **Tile feeds** to display live inputs together. **Single feed** returns to the selected display. For independently positioned floating panels on Aura, enter Full Space instead. A display slot represents one USB source, so a splitter carrying the same source image does not create independent desktops.

<a href="screenshots/controls.png"><img src="screenshots/controls.png" alt="Phone emulator Controls panel with Display 1 selected, Display 2 and Add display at the top, and Tile feeds under Workspace." width="396"></a>

On the Aura puck, stay in **Home Space**. Open ScreenDock XR and choose **Controls → Open Companion**. From either window, choose **Controls → Open Companion 2**. You can also open each viewer from the app launcher. In each window, use **Controls → Select input** to assign a different card, grant access, and place the window with the system handle. Keep all three windows visible for concurrent capture. The picker names the viewer using a busy card. [Window behavior](window-behavior.md#android-xr-home-space-and-full-space)

To bring those feeds into one workspace, choose **Controls → Enter workspace** in the viewer you want to keep. In the **Enter Workspace?** dialog, **Cancel** keeps the other viewers and their feeds running. **Enter Workspace** closes the other open ScreenDock viewers from the same build and releases their cards. Choose a display tab or **Add display**, then **Select input** for each card you want to use here. Allow USB access if Android asks. After returning to Home Space, you can reopen the other viewers from **Controls**.

## Save and restore a setup

1. Choose **Display settings → Name input** for each display and enter a recognizable name, such as *Laptop* or *Console*. Set its video mode, picture framing, rotation and brightness. For Full Space, place each panel at its intended position and size.
2. In **Controls → Setups**, choose **Save this viewer** for one viewer. With the viewers visible in Aura Home Space, choose **Save Primary and Companion**, **Save Primary and Companion 2**, or **Save all three viewers**. Primary stores shared setups and any viewer in the setup can restore it. A shared setup remembers each viewer’s audio source or **Muted** selection.
3. Load a setup and review the assignments before applying it. Plug in any missing card and resolve ambiguous matches in the picker. Identical cards may need manual identification after a reconnect. Android can ask for permission again. Full Space positions are relative to the workspace origin. Android manages Home Space window positions.
4. Use the setup menu to rename or delete a saved entry. Updating a viewer from an older build preserves its current layout. Displays start at 100% picture brightness.

If a viewer closes during a shared load, reopen it in Home Space. A confirmed load resumes with that viewer’s layout and audio choice. If its USB assignment has expired, select the card again. If the viewers disconnected before the load was confirmed, they return to their previous setups.

## Place floating panels or use glasses

- **Aura with an Android XR puck.** A single feed in Home Space requests the picture’s aspect ratio. To resize both dimensions freely, tap the picture and choose **Display settings → Allow free window resizing**. Choose **Controls → Enter workspace** for one panel per active feed. Grab a panel’s move handle to place it, or drag its border to resize. The settings controller has its own handles for repositioning it and enlarging its buttons and text. Press **Back** or choose **Return to Home Space** to leave Full Space.
- **Phone with external glasses.** Connect the glasses through a setup that provides a secure Android external display and simultaneous USB data. Choose **Controls → Open external workspace**, select the display and confirm **Enter Workspace** to close the other matching viewers and release their cards. Look in the glasses for your live screens. On the phone, tap **Move screen** and slide a finger on the trackpad to place the selected screen. Use **Closer** or **Farther** to adjust depth, then tap **Done moving**. You can also drag a screen by its top grip and resize it from the lower-right handle. [Trackpad gestures](window-behavior.md#ordinary-android-external-glasses)

With the phone in display-only mode, the layout stays fixed in your view as you turn your head. For head tracking on supported glasses, start in 2D mode, choose **Controls → Glasses controls → Track [device name]** and approve USB access. [Glasses support matrix](glasses-support.md)

### Adjust the glasses display from your phone

With the external workspace open, choose **Controls → Display settings → Glasses display settings**. The same panel is available under **Glasses controls**.

- **Workspace brightness** dims all video feeds together from 100% down to 10%. It combines with each feed’s **Picture brightness**. The next workspace opens at 100%.
- **Refresh rate** lists the timings Android offers at the current resolution. Choose a rate or **Automatic**. The panel shows the requested rate alongside the active output resolution and rate. A 60 fps capture still supplies at most 60 distinct pictures per second when the glasses run at 120 Hz.
- **XREAL Aura.** Use **Display** in the glasses’ built-in menu for physical brightness and color. When **Track XREAL Aura** has connected over USB Ethernet, **Aura input mode** can request **2D** or **Side-by-side**. The status shows when both the glasses and the Android output agree. [XREAL external display controls](https://tutorials.xreal.com/docs/aura/using-aura/use-external-display/#external-display-controls)
- **Rokid Air and Max.** Once you select the glasses for tracking and the viewer can read the current hardware brightness, **Glasses brightness** offers the model’s levels. The viewer reads the value back after each change.

The following guides cover [USB input failures](troubleshooting.md), [known card compatibility](capture-compatibility.md) and [reported hardware tests](first-build-debrief.md).
