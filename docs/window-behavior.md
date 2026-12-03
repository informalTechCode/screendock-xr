# Window behavior

## Find the controls

Tap the live picture to open the Controls menu on Android or in Home Space. A brief hint appears the first time you see a live picture in each viewer. The screen shows a **Controls** button when there is no live picture. In a spatial workspace the separate controller has a **Controls** button, and the floating video panels show only their picture.

Open **Controls → Application settings → Help** for the offline shortcut guide, including panel gestures, recentering, the Menu key and how to leave Full Space.

In Android XR Home Space, **Enter workspace** is the first action in Controls when two or more USB capture inputs are detected. The cards can be unassigned. With one or zero inputs, the action appears in the Workspace section.

## Single preview, tiles and floating panels

The initial layout contains two assignable displays. Use **Add display** to reach five, or **Display settings → Remove Display N** to remove a slot and stop its input. Empty spatial slots stay in the controller. **Tile feeds** displays available inputs in a grid in the app window. **Single feed** shows the selected slot again. Selecting a tab or changing the layout leaves the other running inputs alone while the app stays visible.

Resize the Tile feeds window to give the pictures more space. Two widescreen inputs can sit side by side in a wide window and stack in a tall one. The viewer chooses the arrangement that gives the complete pictures the most area, keeping them in display order and preserving their proportions.

In Android XR Full Space, point at a feed’s move handle, hold the pinch, move the window and release. Drag its resize border and release to apply the outlined size. Each feed keeps its own position and size. **Lock aspect when resizing** keeps the panel’s proportions during a grab. Resizing an enlarged feed sets its new regular size. [Android XR move and resize controls](https://developer.android.com/develop/xr/jetpack-xr-sdk/work-with-entities#use_movablecomponent_to_make_an_entity_user-movable)

On the picture itself, click or pinch once to open that display’s settings. Press and hold for **Brightness**, **Aspect ratio**, **Rotate picture**, and **Capture format & resolution**. Quick Settings opens just in front of the spot you press and scales to the video window, with a minimum size for small or portrait displays. Its controls keep the same width as you move through the menu. Closing it returns the controller to its previous position and size. Keyboard and accessibility actions open settings at the center of the display. Double-click to enlarge the display, then double-click again to restore its saved size. **Capture format & resolution** opens the same picker as Controls. Choose the USB format, resolution and frame rate. The resolution label shows separate grid and picture ratios when the card reports a picture shape that differs from its pixel dimensions. Use **Aspect ratio** to crop the displayed picture while keeping the capture mode. [Choose a capture mode](capture-compatibility.md#choose-a-mode)

The Full Space controller has its own move and resize handles. Resizing it enlarges its text, buttons and settings dialogs together. **Back** returns to Home Space even with settings open. **Done** closes settings and keeps the workspace open.

In Aura Full Space, ScreenDock XR centers the default display row at the position Android XR recommends. When you re-enter, the displays keep their positions relative to one another. The glasses’ centering button and **Display settings → Recenter** arrange the live displays in display-number order. With one, three, or five displays, the center of the middle picture lands at the recommended position. With two or four, the middle of the gap between the two central pictures lands there. ScreenDock XR uses each panel’s current width to space the row and saves the new positions. The controller sits below the center, closer to you. [Android XR scene centering](https://developer.android.com/reference/kotlin/androidx/xr/scenecore/Scene)

In Full Space and in the phone’s external spatial layout, **Display settings → Move, resize and angle** offers buttons for horizontal position, vertical position, depth, yaw, width, and height. The **Arrange in a row** and **Arrange in a stack** presets change positions and orientations for the current layout.

For a closer look at one live Aura Full Space panel, choose **Enlarge**. The panel grows around its existing center up to 1.5×, with both dimensions scaled together to fit the panel size limit. Its depth and angle stay fixed. **Restore size** returns the exact saved geometry. Other inputs keep playing.

Use **Display settings → Picture brightness** to dim the selected display from 100% down to 10%. The setting follows that display into a single feed, tiles, Full Space or external glasses. Neighboring feeds and the Controls menu keep their own brightness. Use the reset action for full brightness.

## Aspect fit and saved placement

By default, each display centers the full source and preserves its proportions. ScreenDock XR accounts for source pixel aspect and rotation when present. In a floating workspace, **Fit window to source** shrinks the excess dimension and preserves placement, depth, and angle. If the fit falls below panel size limits, the controller reports that constraint. **Lock aspect when resizing** applies to later manual resizing in that workspace.

When a phone sends an upright image centered inside a wide HDMI frame, open **Display settings → Picture framing** on its display. **Portrait crop · flip aspect ratio** keeps the center of the frame and flips its proportions (16:9 becomes 9:16). **Tall phone crop · 9:20** trims the sides further on a typical 16:9 capture. Both keep the phone image upright. Choose **Full frame** to see the edges again. The crop also applies in Tile feeds.

If the picture itself is sideways, open **Display settings → Rotate picture** and choose **90° clockwise** or **90° counterclockwise**. Use **180°** for an upside-down picture. Rotation applies before framing, so a full frame that becomes portrait after rotation stays uncropped. Choose **0° · Original** to reset the rotation.

Each viewer saves panel positions, sizes, angles, aspect locks, picture framing, picture rotation and slot membership. Positions are relative to the workspace origin, so an app restart may place the group at a different physical location.

## Android XR Home Space and Full Space

The viewer starts in Home Space on a supported Android XR runtime. For a single live feed, it requests a Home Space window shape matching the corrected source aspect. Android controls the actual window dimensions and can limit the resize. Under **Display settings**, choose **Allow free window resizing** to clear that preference or **Fit window to source** to enable it again. Tiling uses free resizing because it can display different source shapes. On a regular Android device, window bounds are system-managed. [Android XR preferred aspect ratio](https://developer.android.com/reference/kotlin/androidx/xr/scenecore/SpatialWindow)

Choose **Enter workspace** in the viewer you want to keep. Confirming closes the other open ScreenDock viewers from the same build and releases their capture cards. You can assign those cards to displays here using **Select input**. **Cancel** keeps the current Home Space windows running. Choose **Return to Home Space** to leave Full Space, then reopen either viewer from **Controls**. Android XR supplies head tracking and final composition.

An unfocused, visible window can keep receiving video. When Android stops a fully backgrounded window, or the device locks, the viewer releases input sessions. When visible and unlocked again, each viewer reopens its own previously assigned cards in their display slots if the same attachments and permissions are available. Assign a different card to each viewer for concurrent capture. [Physical Home Space verification](first-build-debrief.md#physical-aura-results)

## Ordinary Android external glasses

Open **Controls → Open external workspace** and select the glasses. In the confirmation dialog, choose **Enter Workspace** to close the other matching ScreenDock viewers and release their inputs, or **Cancel** to keep them running. Each live feed in the chosen viewer opens as a separate screen in the glasses, with a pointer you control by sliding a finger on the phone. You can place screens as soon as a feed is live.

| What you want to do | On the phone trackpad |
| --- | --- |
| Move the selected screen | To pick a feed, open **Controls**, tap its display tab and tap **Done**. Tap **Move screen** and slide anywhere on the pad while looking through the glasses. Lift and slide again to move it farther. Use **Closer** or **Farther** to set its depth, then tap **Done moving**. |
| Grab a screen directly | Slide the pointer onto the grip at the top center of the screen. Lift your finger, then touch and drag on the pad to move the screen. Release to place it. You can also point anywhere on the picture, hold, then slide. |
| Resize | Point to the lower-right resize handle. Lift your finger, then touch and drag on the pad. Release at the size you want. |
| Open settings | Point at the picture and tap for **Display settings**, or hold and release for **Quick Settings**. The settings open on the phone. |
| Enlarge or restore | Double-tap the picture to enlarge it in place. Double-tap again to restore its size. |
| Bring screens back into view | Open **Controls → Display settings → Recenter** to arrange the live screens in a centered row. |

Without head tracking, the layout stays fixed in your view as you turn. On supported glasses, enable **Controls → Glasses controls → Track [device name]** to look around your arrangement. Choose **Use tiled view** in **Glasses controls** for a grid, or **Use spatial layout** to return to floating screens. **Exit workspace** or Android **Back** returns to the phone preview. [Glasses support matrix](glasses-support.md)
