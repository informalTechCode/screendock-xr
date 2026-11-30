# ScreenDock XR user guide

## Install or update

Both viewers run on Android 10 or later with a 64-bit ARM or x86 Android system and OpenGL ES 3. USB host support is required to capture video. A phone or tablet can show the picture on its own screen. Glasses are optional.

| APK under release **Assets** | App in the launcher | When to use it |
| --- | --- | --- |
| `ScreenDock-XR-<version>-<commit>.apk` | ScreenDock XR | Start here for one viewer with up to five inputs. |
| `ScreenDock-XR-Companion-<version>-<commit>.apk` | ScreenDock XR Companion | Install alongside the first viewer for a second window in Aura Home Space or supported Android multi-window. Use the same release for both. |

**Install on Android**

1. Open the ScreenDock XR release on the Android device. Expand **Assets** and download the APK from the table above. The version and commit in the real filename identify the build. [GitHub Releases](https://github.com/informalTechCode/screendock-xr/releases)
2. Open the APK from **Downloads**. If prompted, follow Android’s settings link to allow installation from the browser or file manager that opened the APK. Return to the installer and tap **Install**, then **Open**. Android and device management settings can affect which installation options appear.
3. For two viewers, repeat with the Companion APK from the same release. Each viewer keeps its own USB grants and saved layout.

**Install from a computer**

Use this route if you have a puck without a convenient file browser. Install Android SDK Platform Tools on the computer, enable **Developer options → USB debugging** on the device, connect it with a USB data cable and approve the debugging prompt on the unlocked device. Run the commands below from the folder containing the downloaded APK, replacing the quoted filename with its actual name. If several devices appear, use `adb -s DEVICE_ID install -r "downloaded-filename.apk"`. Wireless debugging can free a puck’s USB port for capture. [Android Debug Bridge setup](https://developer.android.com/tools/adb) · [Connect an Aura puck wirelessly](development.md#choose-a-test-device)

```sh
adb devices -l
adb install -r "downloaded-filename.apk"
```

**Update an existing installation**

Open the newer release APK for each installed viewer and choose **Update**, or use the same ADB install command. The release packages retain the original QuietView IDs (`io.github.informaltechcode.quietview` and `io.github.informaltechcode.quietview.companion`). Installing over the corresponding release preserves its local setups. Uninstalling a viewer erases its saved data, including paired setups stored in the primary viewer. If Android rejects the update, check the version and signing certificate first. The release includes `SHA256SUMS.txt` for checking the downloaded files. [Verify the APK and certificate](ci-signing.md#verify-and-install-an-artifact)

## Connect video

Use a USB Video Class (UVC) capture card with an HDMI input and a USB data connection. Connect the HDMI cable from the source’s output to the card’s input. Connect the card’s USB data side to the Android device or Aura puck, directly or through a compatible hub. Power on the source and select an active HDMI output. An HDMI adapter intended to send video *out of* a phone does not act as a capture input.

1. Open the viewer and keep it focused. It waits for the list of detected cards to stay the same for about 1.5 seconds, giving cards on a hub time to appear. A new viewer session tries the only detected card in **Display 1**, or in the first configured display if you removed Display 1. This also works when you plug in the first card after opening the viewer.
2. If several cards are available, ScreenDock XR asks which one to use for Display 1. Cancel to make the choice later in **Controls → Display 1 → Select input**. The picker labels cards held by the other compatible viewer. Two display slots are available initially. Attach and assign identical cards one at a time if you need to tell them apart.
3. Approve Camera if Android requests it. Android uses that permission for external USB video. Approve the separate USB access prompt for the card if it appears. An existing USB grant can skip the second prompt.
4. Wait for the first complete frame. The viewer uses **Automatic · balanced** for a new input. To choose manually, open **Controls → Video mode**, select a resolution and, if the card offers both, choose 30 or 60 fps. Automatic can use other advertised rates.
5. Choose **Done** to close the menu. Tap anywhere in the live preview to get back to Controls. The Android Menu key also opens it on devices that expose one.

The **Capture input** section in Controls shows **Receiving video** when a live feed is ready. With Developer tools enabled, it shows the active format, dimensions, nominal frame rate and USB speed. Choose **Stop** to close a source while keeping the display slot. To remove the slot, choose **Display settings → Remove Display N**. The automatic attempt runs once in a viewer session. Use **Select input** to retry after denial, stop, unplug, lock or backgrounding.

## Find help and check a live input

Open **Controls → Settings → Help** for an offline guide to workspace shortcuts. In Full Space, tap a picture for display settings, hold for Quick Settings and double-tap to enlarge or restore it. Grab the handle to move a panel or drag the border to resize. **Recenter** arranges the panels ahead of you. **Done** dismisses settings. **Back** returns to Home Space. On devices with a Menu key, press it to open Controls.

For a stalled or silent input, select its display tab, open **Controls → Settings**, turn on **Developer tools** and choose **Check input**. Developer tools starts off and the viewer remembers your choice. ScreenDock XR and Companion each have their own setting. The panel follows the card from USB discovery and permission through the first frame. Compare the negotiated mode’s nominal rate with the measured **incoming** and **decoded** rates. Incoming counts complete frames from the card. Decoded counts frames the viewer prepared for display. Give the counters a moment to sample after changing sources.

**Capture statistics** in the same Settings panel shows frame counts, clock drift and buffer use. Settings also offers **Favor text clarity in automatic video mode** and **Allow a small audio alignment buffer** while Developer tools is on.

If a dongle struggles with a video mode, review the suggested format and frame rate, then choose **Try lower-bandwidth mode**. ScreenDock XR estimates demand from the modes the card advertises and favors keeping motion smooth. Trying the suggestion reopens that display. Use **Restore previous mode** to undo a successful trial. A failed start or a trial that never supplies a decoded frame triggers one rollback attempt. [Dongle troubleshooting](usb-connections.md#when-a-card-is-missing-through-a-dongle)

## Choose and troubleshoot audio

Display 1 is the default. After your selected card supplies a complete video frame, ScreenDock XR attempts to play its supported USB audio. Capture cards usually receive audio through the same HDMI signal. Check that your source sends audio over HDMI, and use **Controls → Audio source** to mute, select another eligible live display, or restore **Display 1 (automatic)**. Android controls the playback device and media volume. See [audio controls and diagnostics](audio.md) if you see video and hear silence.

## Add a second feed or viewer

Choose another display tab or **Add display**, then repeat **Select input** with a different card. Choose **Tile feeds** to display live inputs together. **Single feed** returns to the selected display. For independently positioned floating panels on Aura, enter Full Space instead. A display slot represents one USB source, so a splitter carrying the same source image does not create independent desktops.

On Aura in Home Space, choose **Controls → Open Companion** or **Open ScreenDock XR** to bring the other viewer forward. Keep both windows visible and assign each its own card. Each app requests its own USB grants. A fully backgrounded viewer may release its capture. Install a matching release of both viewers for ownership labels and paired setups. [Window behavior](window-behavior.md#android-xr-home-space-and-full-space)

## Save and restore a setup

1. Choose **Display settings → Name input** for each display and enter a recognizable name, such as *Laptop* or *Console*. Set its video mode, picture framing and brightness. For Full Space, place each panel at its intended position and size.
2. In **Controls → Setups**, choose **Save this viewer** and name the setup. With both viewers visible in Aura Home Space, choose **Save both viewers** to save a pair. ScreenDock XR stores the paired setup. Either viewer can initiate the restore. The pair remembers the audio source or **Muted** for each viewer independently.
3. Load a setup and review the assignments before applying it. Plug in any missing card and resolve ambiguous matches in the picker. Identical cards may need manual identification after a reconnect. Android can ask for permission again. Full Space positions are relative to the workspace origin. Android manages Home Space window positions.
4. Use the setup menu to rename or delete a saved entry. Updating a viewer from an older build preserves its current layout. Displays start at 100% picture brightness.

## Place floating panels or use glasses

- **Aura with an Android XR puck.** A single feed in Home Space requests the picture’s aspect ratio. To resize both dimensions freely, tap the picture and choose **Display settings → Allow free window resizing**. Choose **Controls → Enter workspace** for one panel per active feed. Grab a panel’s move handle to place it, or drag its border to resize. The settings controller has its own handles for repositioning it and enlarging its buttons and text. Press **Back** or choose **Return to Home Space** to leave Full Space.
- **Phone with external glasses.** Connect the glasses through a setup that provides a secure Android external display and simultaneous USB data. Choose **Controls → Open external workspace** and select the display. Look in the glasses for your live screens. On the phone, tap **Move screen** and slide a finger on the trackpad to place the selected screen. Use **Closer** or **Farther** to adjust depth, then tap **Done moving**. You can also drag a screen by its top grip and resize it from the lower-right handle. [Trackpad gestures](window-behavior.md#ordinary-android-external-glasses)

With the phone in display-only mode, the layout stays fixed in your view as you turn your head. For head tracking on supported glasses, start in 2D mode, choose **Controls → Glasses controls → Track [device name]** and approve USB access. [Glasses support matrix](glasses-support.md)

### Adjust the glasses display from your phone

With the external workspace open, choose **Controls → Settings → Glasses display settings**. The same panel is available under **Glasses controls**.

- **Workspace brightness** dims all video feeds together from 100% down to 10%. It combines with each feed’s **Picture brightness**. The next workspace opens at 100%.
- **Refresh rate** lists the timings Android offers at the current resolution. Choose a rate or **Automatic**. The panel shows the requested rate alongside the active output resolution and rate. A 60 fps capture still supplies at most 60 distinct pictures per second when the glasses run at 120 Hz.
- **XREAL Aura.** Use **Display** in the glasses’ built-in menu for physical brightness and color. When **Track XREAL Aura** has connected over USB Ethernet, **Aura input mode** can request **2D** or **Side-by-side**. The status shows when both the glasses and the Android output agree. [XREAL external display controls](https://tutorials.xreal.com/docs/aura/using-aura/use-external-display/#external-display-controls)
- **Rokid Air and Max.** Once you select the glasses for tracking and the viewer can read the current hardware brightness, **Glasses brightness** offers the model’s levels. The viewer reads the value back after each change.

The following guides cover [USB input failures](troubleshooting.md), [known card compatibility](capture-compatibility.md) and [reported hardware tests](first-build-debrief.md).
