# Architecture

## App and input ownership

The Gradle app shares stock Android views and one Kotlin/native implementation across Primary, Companion and Companion 2. `ViewerActivity` owns the visible controller. `InputController` owns one serial worker per input and publishes immutable source references to the renderers. The generation and actual USB membership guard delayed callbacks. Capture is stopped when the app leaves visible use or the screen locks. An unfocused but visible Activity continues normally where Android permits it.

The focused Activity waits for the available capture-card list to stay stable for 1.5 seconds. It tries the sole available card or opens a first-display picker for several. The picker updates as the inventory changes. Both paths use the same Camera and USB permission flow. Each display slot has its own device, request generation, requested video mode and active session. Changing a source invalidates its pending permission result and render source before the worker releases the old stream.

When several viewers need USB permission, one viewer at a time binds a local abstract socket name scoped to their Android user and build type. It holds the name until Android responds and the dialog has time to close. Other viewers retry on their inventory poll. The socket carries no data. A local process can delay the prompts by occupying the name. Android still handles consent for each app and device individually.

## Capture and display

```mermaid
flowchart LR
    Card[Authorized USB capture card] --> UVC[UVC transport and frame assembly]
    UVC --> Decode[Decode or YUY2 conversion path]
    Decode --> Frame[Latest complete frame per display]
    Frame --> Android[Android single feed or tiles]
    Frame --> XR[Android XR live panels]
    Frame --> Glasses[Secure external presentation]
    Card --> UAC[Selected UAC PCM stream]
    UAC --> Track[Android AudioTrack and output route]
```

The native module borrows an Android-authorized `UsbDeviceConnection` file descriptor and owns a close-on-exec duplicate. It probes UVC formats, claims the selected stream, and handles USB bulk and isochronous reads. It first attempts an ordinary claim. When the known Android class driver owns the selected streaming interface, it can atomically hand that interface to ScreenDock XR using an exact driver match. For a verified single-stream UVC function, orderly close can re-probe the associated control interface to restore the kernel’s paired video interfaces. The selected audio source opens a separate authorized file description for its own completion queue and interface ownership. See [audio](audio.md) and [capture compatibility](capture-compatibility.md).

All output paths read the same per-input decoded frames. Ordinary Android uses one GLES surface for a selected feed or a tile layout. Glasses use a secure `Presentation` with one scene, direct 3D plane transforms, and optional SBS. Android XR uses SceneCore view panels and the installed compositor. Each native panel has a separate presentation surface. The Home Space Activity doubles as the Full Space controller.

`SceneRenderer` applies each display’s brightness as an RGB multiplier after sampling a bitmap or converting YUY2. Aura enlargement scales the displayed panel around its existing center. The layout keeps its original size for restoration. **Controls → Application settings → Help** provides offline instructions. Developer tools is off by default and stored in each viewer’s private preferences. Turning it on reveals the input monitor, capture statistics and the audio-buffer switch. `CheckInputPanel` reads live transport and decode counters and selected-audio statistics. Its short test tone plays locally through an Android media `AudioTrack`.

## What survives a restart

| State | Where it lives |
| --- | --- |
| Current slot membership, panel size and pose, aspect lock, display name, brightness and Home Space aspect preference | `LayoutStore` uses each viewer’s private preferences. Existing layouts default to full brightness and an empty name. |
| Named setups | `SetupLibrary` saves the configured displays, tiled view, audio choice, USB vendor/product IDs and model hints, and preferred format, dimensions and frame interval. Each viewer owns its single-viewer setups. Primary stores shared setups that include either companion or both. |
| Current card assignments and temporary mode trials | The viewer keeps a temporary USB attachment key, mode preference and last video mode per paused slot. Android task state can restore these if the Activity is recreated. An open viewer also remembers each selected card’s model, serial when available, and USB port path in memory for hub replug recovery. The visible, unlocked viewer waits for the inventory to settle, checks grants and peer ownership, and asks the user to resolve cards it cannot distinguish. An interrupted diagnostic mode trial returns to the previous setting. |

## Coordination and shutdown

`PeerLink` binds explicitly to each matching viewer’s `ViewerPeerService`. Debug and release use separate sibling package names. A signature permission protects each service, and the receiver checks the sender UID against the allowed same-signed packages for that operation. All three viewers exchange card ownership and coordinate audio focus. After the user confirms entry into Full Space or an external workspace, the initiating viewer asks its siblings to close their windows and release their inputs. The user can then assign those cards to slots in the workspace. Setup participants exchange metadata through Primary and send restore requests to the participating peers. Each viewer opens its own USB connection and renders its own frames.

For a shared restore, each participating viewer waits for both its video and audio workers to release conflicting sessions. If preparation expires, a visible viewer restores its previous setup. After every participant is ready, the initiating viewer records their layouts and audio choices together in its private preferences. Each peer can obtain its outstanding layout from the initiating viewer’s service on reconnection. A transaction ID makes repeat delivery safe after a lost acknowledgement.

USB attachment keys remain in memory during the handoff. Each viewer rechecks the device and grant before opening a card. After a process restart or the 45-second handoff window, a recovering viewer can still load the saved layout, card model hints and audio choice. The user can then assign the currently attached cards.

By default, each viewer plays its selected USB stream locally without requesting Android media focus. Turning off **Mix with other apps** opts that viewer into focus coordination. When multiple viewers participate, Primary’s coordinator chooses one viewer to hold focus and relays changes over the signature-protected service. A standalone viewer with mixing turned off requests focus for itself.

A disconnected or reassigned stream publishes an empty source. Renderers clear old textures and the audio controller invalidates its active generation on source stop. The ordinary external presentation takes an exclusive local lease to avoid a display conflict across the suite. [Window behavior](window-behavior.md) · [Frame timing](frame-timing.md) · [Threat model](threat-model.md)
