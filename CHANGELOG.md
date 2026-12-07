# Changelog

## Unreleased (0.3.0)

- Developer tools can allow Android screen recording for an individual viewer. Video is protected by default.
- Renamed the viewers to ScreenDock XR and ScreenDock XR Companion.
- Added ScreenDock XR Companion 2 for a third independent capture window in Aura Home Space. Each viewer can open the other two and identifies the viewer using a capture card.
- Entering a workspace asks for confirmation before closing the other ScreenDock viewers from the same build and releasing their capture cards for selection.
- Added offline Help in Settings with Full Space gestures. Each viewer now opens with a simpler Controls menu. Enable Developer tools in Settings for the input monitor, capture statistics and tuning.
- The external workspace opens with floating panels you can move and resize using the phone trackpad. Each panel has a move grip and a resize handle. **Move screen** on the phone also lets you position the selected feed and adjust its depth. Head tracking is optional.
- Added experimental XREAL Aura head tracking on phones over the glasses’ local USB‑Ethernet connection.
- Phone workspaces place screens anywhere around you. Moving a screen circles it around you at the same distance and turns it to keep facing you. With head tracking you can bring a screen to your side or behind you. Recenter and **Arrange in a row** curve the screens around your view.
- Added rotation-only head tracking on phones for VITURE One, One Lite, Pro, Pro XR, Luma and Luma Pro, XREAL One, One Pro, 1S and One Pro+, Rokid Max 2, RayNeo GT and GT Max, and other RayNeo Air models. Rokid and RayNeo glasses are recognized by the same product-name rules as DroidDeck.
- Added glasses display settings on phones. Users can dim all feeds, request a refresh rate advertised by Android, choose 2D or side-by-side on a connected Aura, and adjust hardware brightness on a connected Rokid Air or Max.
- ScreenDock XR and Companion can each play a selected capture card while both viewers are visible. Paired setups remember both audio choices.
- In Full Space, display settings open where you press on the picture. Quick Settings scales to that video window with larger text and touch targets.
- Full Space panels and their grab handles now match each capture picture’s aspect ratio by default. Recenter places the middle display or gap at Android XR’s recommended center. Enable **Use head direction to recenter** to place it where you point your head, including up or down.
- The video mode picker shows each advertised resolution once, with the 30 or 60 fps options available for that input.
- Capture startup reports when a video mode exceeds available buffer memory. USB video and audio read SuperSpeed bandwidth from the descriptor belonging to the selected endpoint.
- External glasses apply optical calibration when it arrives and pause output on a wide stereo display if the glasses stop confirming its mode.

## 0.2.0

- The viewer waits briefly for cards on a hub to appear before choosing Display 1. The input picker updates while open, and a selected card can retry temporary startup failures up to twice.
- **Check input** shows live USB status, measured frame rates, audio level and playback route. A short local test tone helps diagnose silence.
- Try a lower-bandwidth advertised mode on one card while other feeds keep playing. Restore the previous mode in one action.
- **Open Companion** brings the other viewer forward in Aura Home Space. The picker identifies cards held by the other compatible viewer.
- Save named inputs and setups for one viewer or a Home Space pair, including preferred modes, brightness, panel placement and the pair’s audio source.
- Dim individual displays or temporarily enlarge a live Full Space panel in place and restore its original size.

## 0.1.1

- At startup the viewer tries a sole detected USB capture card or asks which card to use for Display 1 when several are detected. Regular Android permission prompts still apply.
- Single-feed Aura Home Space windows prefer the live feed’s aspect ratio. Use **Display settings → Allow free window resizing** to release the preference.
- Video and audio discovery use one active USB configuration read so a redundant audio query cannot prevent video startup.
- Expanded setup, troubleshooting, hardware test and release documentation.

## 0.1.0

- Two independently installed viewers share the same five-input USB capture engine and Android controller.
- MJPEG and YUY2 modes, negotiated USB speed, audio selection for compatible direct UAC inputs, and per-input timing diagnostics.
- Android XR Home and Full Space, plus a rotation-only external workspace for the documented USB glasses identities.
- A picture-only main view with tap-to-open Controls and automatic audio for Display 1.
- Secure content views, local panel layouts, private signing and downloadable APKs through GitHub Actions.
