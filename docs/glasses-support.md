# Glasses support

On Android XR, the native workspace uses the system XR runtime for head tracking. On a regular Android phone or tablet, Android must expose the glasses as a secure secondary display. The phone becomes a trackpad. You can use **Move screen** and resize panels with any glasses that meet the display requirement. In display-only mode the layout stays fixed in your view. For the models with USB tracking below, use **Controls → Glasses controls** to select the tracker and look around your panels. [Trackpad gestures](window-behavior.md#ordinary-android-external-glasses)

## Adjust the glasses display on a phone

Open an external workspace, then choose **Controls → Display settings → Glasses display settings**. You can also reach it through **Controls → Glasses controls**.

| Control | What changes |
| --- | --- |
| Workspace brightness | Dims all video feeds in the glasses for this workspace session. Use **Picture brightness** in a display’s settings to dim one feed. The native Aura puck workspace also has that per-feed adjustment. |
| Refresh rate | Requests one of the rates Android advertises at the current resolution. The settings show the requested rate and Android’s active mode. **Automatic** lets Android choose. The available rates depend on the phone, glasses, cable and dock. Capture input frame rate is set separately in **Capture format & resolution**. |
| Glasses brightness | Adjusts the optical brightness of an explicitly selected Rokid Air or Max after the glasses report a valid level over USB. Air offers levels 1 to 7. Max offers 0 to 100% in 10-point steps. The app reads the setting back after a change. Physical verification with ScreenDock XR is pending. |
| Aura input mode | With **Track XREAL Aura** connected, choose between 2D and full side-by-side (SBS) input. The glasses and Android display must both confirm the change for the picture to appear. In external display mode, the **+ / −** buttons on the right temple adjust optical brightness. The red **X** button cycles lens dimming. [Aura hardware controls](https://tutorials.xreal.com/docs/aura/introducing-aura/hardware-overview/#xreal-aura-glasses) |

## Supported models

The standard Android phone and tablet build includes rotation-only (3DoF) tracking for **VITURE Pro 2 XR**, **RayNeo Air 4 Pro**, **RayNeo Air 3S Pro**, **Rokid Air**, **Rokid Max**, and **XREAL Aura**. Aura tracking in phone mode is experimental and requires a USB Ethernet connection to the glasses. The table lists the required USB identities and the status of physical testing.

| Model and USB identity | ScreenDock XR external tracking | Glasses 2D/SBS mode | Physical status |
| --- | --- | --- | --- |
| VITURE Pro 2 XR `35ca:1301` | SDK-free fused 3DoF via exact HID interface and checked protocol V2 reports | Read-only 2D/SBS confirmation | ScreenDock XR hardware pending. Original protocol verified on Pro 2 XR and on a Pixel 9 with an Android-authorized fd. |
| RayNeo Air 4 Pro `1bbb:af50`, board `0x3a` | SDK-free 3DoF via proprietary HID/interrupt reporting, gravity-stabilized gyro and model mount correction | Read-only 2D/SBS confirmation | ScreenDock XR hardware pending. Original Android scaffold uses the same board identity. |
| RayNeo Air 3S Pro `1bbb:af50` with exact RayNeo Air 3S Pro product name | SDK-free 3DoF via proprietary HID/interrupt reporting and gravity-stabilized gyro | Read-only 2D/SBS confirmation | ScreenDock XR hardware pending. Firmware with ambiguous USB identity is display-only. |
| Rokid Air `04d2:162f` with exact Rokid Air product name | SDK-free 3DoF via passive HID IMU reports. Uses paired accelerometer/gyro timestamps on split reports. | Read-only 2D and 3840 × 1080 full SBS confirmation. Half-SBS is uncalibrated. | ScreenDock XR hardware pending. Original Air sources describe the matching interrupt transport. |
| Rokid Max `04d2:162f` with exact Rokid Max product name | SDK-free 3DoF via passive HID IMU reports. Uses paired accelerometer/gyro timestamps on split reports. | Read-only 2D and 3840 × 1080 full SBS confirmation, plus 3840 × 1200 full SBS at 60 or 90 Hz. Half-SBS is uncalibrated. | ScreenDock XR hardware pending. Original Max sources describe the matching interrupt transport. |
| VITURE One / One Lite, Pro / Pro XR, Luma / Luma Pro, Luma Cyber | Display-only | No app-controlled mode switching | Legacy and Luma-family Android adapters with verified protocol/model calibration are pending. |
| VITURE Beast, Luma Ultra | Display-only | No app-controlled mode switching | Needs a verified open-source orientation path without vendor binaries or camera access. |
| RayNeo GT / GT Max, other Air devices and TCL products | Display-only | No app-controlled mode switching | Exact per-model identity, optics, and verified native tracking bypass are pending. |
| Rokid Max 2 `04d2:2002` and other Rokid identities | Display-only | No app-controlled mode switching | The audited original Air/Max driver does not establish this identity and optics. |
| XREAL Aura `3318:043a` in phone mode | Experimental rotation-only 3DoF over Android USB Ethernet | User-selected 2D or full SBS input with readback | A Samsung SM-F976U exposed a secure 1080p60 Aura display. That connection exposed no USB Ethernet route. Physical tracking and input-mode switching with ScreenDock XR are pending. [Phone observation](hardware-test-matrix.md#xreal-aura-connected-to-a-phone-november-29-2026) |
| XREAL 1S / One / One Pro / One Pro+ in phone mode | Display-only | Monoscopic output | ScreenDock XR’s USB‑Ethernet tracker currently targets Aura. |
| Unknown glasses, docks and other presentations | Display-only if Android exposes a secure external display | Monoscopic output | DP Alt Mode and simultaneous USB host topology depend on the phone and dock. |

The scope is rotation only. At session start the current head pose is the workspace origin. Recenter resets it using a fresh sample. Out-of-order reports, malformed quaternions and abrupt discontinuities are rejected. A stale orientation expires after 350 ms. View direction can hold its last stable state through loss and regain motion without resetting the saved panel layout. RayNeo and Rokid yaw may drift over time because the filter uses gyro and gravity without magnetic heading. The tracking path does not need the phone's orientation sensor.

For full SBS, set Aura’s input mode in the app or use the hardware controls on other supported models. Android must expose the matching wide display resolution. The app checks the mode reported by the glasses before rendering a complete view for each eye. During an Aura input change, the app waits up to 15 seconds for the selected display to return. If Android assigns a new display ID, choose **Controls → Select glasses display** and select the glasses again. If the resolution and reported mode disagree, return to 2D. If the USB connection drops, use the glasses’ own controls and reopen the workspace. The app releases its sensor interface when tracking ends. It can report Busy if USB access is denied or another app owns the interface.

Use the [reference provenance](reference-provenance.md) to inspect original protocol and licensing evidence. Use the [hardware matrix](hardware-test-matrix.md) for the physical validation procedure.

### Connect XREAL Aura to your phone

Use a USB‑C cable or dock that carries both display output and USB data. Open **Controls → Open external workspace**, select the glasses, then choose **Controls → Glasses controls → Track XREAL Aura**. Allow USB access when Android asks. If the app reports **Aura USB Ethernet unavailable**, try a direct USB‑C connection to check whether the dock passes the glasses’ USB data. The secure video display and the tracking connection are separate. [USB connections](usb-connections.md) · [Privacy](../PRIVACY.md)
