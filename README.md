# ScreenDock XR

ScreenDock XR lets you view HDMI sources, such as a laptop or console, on an Android device through USB capture cards. One viewer has up to five input slots. You can switch between feeds, tile them in one window or place them on separate panels in Android XR Full Space.

<a id="support"></a>
<a href="https://www.buymeacoffee.com/informaltech" target="_blank"><img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy Me A Coffee" style="height: 60px !important;width: 217px !important;" ></a>

[Informal Tech on YouTube](https://www.youtube.com/@informal-tech)

[![Android checks and builds](https://github.com/informalTechCode/screendock-xr/actions/workflows/android.yml/badge.svg)](https://github.com/informalTechCode/screendock-xr/actions/workflows/android.yml)

![ScreenDock XR tiled output with five synthetic inputs](docs/synthetic-five-inputs.png)

## Install and connect your first input

You’ll need a 64-bit ARM or x86 Android device running Android 10 or later with OpenGL ES 3 and USB host support, a USB Video Class (UVC) capture card that outputs MJPEG or YUY2, and a USB data cable.

Until the first ScreenDock XR release is available, you can try the reviewed source by building and installing the debug viewer. [Build and run](docs/development.md#build-and-run)

1. Open the latest ScreenDock XR release and expand **Assets**. For your first viewer, download `ScreenDock-XR-<version>-<commit>.apk`. Open the downloaded APK on the phone, tablet or XR puck and choose **Install**. If Android asks, allow the browser or file manager to install it. [GitHub Releases](https://github.com/informalTechCode/screendock-xr/releases) · [Install from a computer or update](docs/user-guide.md#install-or-update)
2. Connect the laptop or console’s **HDMI output** to the capture card’s **HDMI input**. Plug the card’s **USB output** into the Android device or puck and turn on the source.
3. Open **ScreenDock XR** and keep it in focus. With one card, the viewer tries it in **Display 1**. With several cards, pick one. Allow Android’s camera and USB access prompts when shown. **Capture format & resolution → Automatic** requests the highest resolution the card advertises across YUY2 and MJPEG. It prefers YUY2 when both offer that resolution, then 30 or 29.97 fps when available. [Choose a capture mode](docs/capture-compatibility.md#choose-a-mode)
4. Once the picture appears, tap it to open **Controls**. Display 1 plays supported card audio automatically. Choose **Audio source** to mute or change feeds. If the viewer stays on the idle screen, tap **Controls → Select input** to pick the card manually.

<a href="docs/screenshots/controls.png"><img src="docs/screenshots/controls.png" alt="ScreenDock XR Controls on an Android emulator, showing display selection and workspace controls." width="360"></a>

For a reminder of the workspace controls and gestures, open **Controls → Application settings → Help**. If a card stays blank or silent, the troubleshooting guide walks through the connection and the optional input monitor. [Troubleshooting](docs/troubleshooting.md) · [User guide](docs/user-guide.md)

Game audio can play alongside YouTube or other media by default. To have a viewer pause or mute its capture audio when another app takes audio focus, turn off **Controls → Application settings → Mix with other apps** in that viewer. [Audio settings](docs/audio.md)

## Three windows in Aura Home Space

For three independently placed capture windows in **Aura Home Space**, install **ScreenDock XR**, **ScreenDock XR Companion**, and **ScreenDock XR Companion 2** from the same build. Open ScreenDock XR, choose **Controls → Open Companion**, then choose **Controls → Open Companion 2** from either window. Give each viewer access to a different USB capture card and keep all three windows visible. You can place other Android apps alongside them.

For a laptop and console, you can listen to both by opening their capture cards in separate viewers. Select a source in each viewer under **Controls → Audio source**. Each app can save its own setup. Primary can also share a saved setup with either companion or both. [Saved setups](docs/user-guide.md#save-and-restore-a-setup)

To place up to five feeds as separate panels in one viewer, choose **Controls → Enter workspace**. Confirming closes the other open ScreenDock viewers from the same build and releases their capture cards. Use **Add display → Select input** in the workspace to pick up a released card. Choose **Cancel** to keep the Home Space windows and their feeds running.

## Choose a workspace

| Setup | What you see |
| --- | --- |
| Android phone or tablet | One selected input or a grid of live feeds in an Android app window. |
| XREAL Aura in Home Space | One system-managed app window per visible viewer. A single feed sets the preferred aspect ratio so the window can fit the picture. Install the two companions for a total of three independent app windows. |
| XREAL Aura in Full Space | Up to five movable and resizable live panels in one app’s native Android XR workspace. |
| Phone or tablet with external glasses | Movable panels in the glasses and a trackpad on the phone. Use **Move screen** on the phone to place the selected feed. Screens can be placed anywhere around you and turn to face you. Supported glasses can add rotation-only head tracking, including experimental XREAL Aura, One and One Pro support over USB Ethernet. |

With a phone workspace open, choose **Controls → Display settings → Glasses display settings** to dim all feeds, see the active output, or request a refresh rate. Hardware controls depend on the connected model. [Adjust your glasses display](docs/user-guide.md#adjust-the-glasses-display-from-your-phone) · [Glasses support matrix](docs/glasses-support.md) · [Window behavior](docs/window-behavior.md)

On a physical Aura puck, both an Elgato Cam Link 4K and an UltraSemi USB3 Video card delivered 1080p30 YUY2. In short Cam Link tests at the same resolution and rate, the viewer used about 30% less CPU time with YUY2 than with MJPEG. [Physical measurements](docs/performance.md#yuy2-and-mjpeg-on-the-aura-puck-december-2-2026) The five-feed image above uses synthetic inputs. Simultaneous multi-card capture and external-glasses tracking still need physical verification. [Capture compatibility](docs/capture-compatibility.md#observed-setups) · [Hardware observations](docs/hardware-test-matrix.md)

## Documentation

- **Setup and help** · [User guide](docs/user-guide.md) · [Troubleshooting](docs/troubleshooting.md) · [Audio](docs/audio.md) · [USB connections](docs/usb-connections.md)
- **Compatibility and test results** · [Supported smart glasses on Android](docs/glasses-support.md#supported-models) · [Capture cards and formats](docs/capture-compatibility.md) · [Release verification](docs/first-build-debrief.md) · [Hardware test matrix](docs/hardware-test-matrix.md)
- **How the app works** · [Architecture](docs/architecture.md) · [Frame timing](docs/frame-timing.md) · [Performance](docs/performance.md) · [Privacy](PRIVACY.md) · [Threat model](docs/threat-model.md)
- **Build and contribute** · [Development](docs/development.md) · [Testing](docs/testing.md) · [CI and signing](docs/ci-signing.md) · [Contributing](CONTRIBUTING.md) · [Licensing](docs/licensing.md)

ScreenDock XR processes video and audio on your device. It protects the picture from screenshots and screen sharing by default. To film a demo, turn on **Application settings → Developer tools → Allow screen recording** in the viewer and use Android’s recorder. Optional XREAL Aura, One or One Pro tracking on a phone uses Android’s `INTERNET` permission to talk directly to the glasses over USB Ethernet. It sends no captured video or audio. [Recording a feed](docs/user-guide.md#record-a-feed) · [Privacy details](PRIVACY.md)

Original code uses the MIT license. The release compliance archive includes the bundled dependencies’ notices. [MIT license](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
