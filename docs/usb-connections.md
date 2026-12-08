# USB connections

For XREAL Aura, One, One Pro, 1S or One Pro+ tracking from a phone, a dock must pass the glasses’ USB data as well as their video output. Android presents the glasses’ tracking connection as USB Ethernet. The app opens it only after you choose **Track** for those glasses. If video works and tracking reports a missing link, try a direct USB‑C cable first to check the dock. [Glasses setup](glasses-support.md#connect-xreal-glasses-to-your-phone) · [Privacy](../PRIVACY.md#xreal-aura-on-a-phone)

## Reconnecting a hub with several viewers open

Keep each capture card in its assigned hub port and leave the viewer windows visible. Android can ask for USB access again after a replug. ScreenDock shows those requests one at a time across Primary and both companions. Approve the prompt for each viewer as it appears. A viewer with an existing grant can resume immediately.

## Read your negotiated speed

The backend reads the negotiated USB link speed from the authorized file descriptor using the Linux USBFS speed operation. It reports legacy Low/Full Speed, USB 2 High Speed, SuperSpeed, SuperSpeedPlus, and Unknown separately. Device descriptors and connector shape do not determine this value.

Confirmed High Speed shows this notice once per connection episode. Starts close together are coalesced.

> USB 2 link. USB 3 may improve quality/FPS with compatible hardware.

The card, cable, hub and host must all support the higher rate. A USB 2-only card keeps its own limit. Faster transport can increase bandwidth headroom while card processing and display latency remain device-specific.

To see the negotiated speed for a live input, turn on **Developer tools** in **Controls → Application settings**, then open **Check input**.

| USB speed | Interpretation |
| --- | --- |
| **USB 2 High Speed** | The card currently has a confirmed 480 Mb/s nominal USB link. Usable video throughput is lower and may be shared. |
| **USB SuperSpeed** or **USB SuperSpeedPlus** | The connection negotiated a USB 3-class mode. A shared hub, power limits, or the card’s firmware can still restrict modes. |
| **Unknown USB speed** | The host did not return a recognized link speed. Treat the link as unclassified. |

## Connect multiple cards

Prove one known mode with a direct USB data connection first. If adding a hub, use a compatible powered hub when the host cannot supply enough power. Connect cards one at a time and assign each to its own display. To compare links as you add cards, select each display, open **Controls → Application settings**, turn on **Developer tools** and choose **Check input**. Multiple ports on a hub usually share the upstream link. If adding a card brings retries or stalls, try a lower advertised mode or confirm the hub, cable and host speed with one card first.

USB-C describes the connector. The device, cable and hub determine which lanes and speeds are available. On phones with external glasses the dock also needs to pass the video output and USB data concurrently. See the [hardware test matrix](hardware-test-matrix.md) for ways to compare USB 2, USB 3 and multi-card setups.

## When a card is missing through a dongle

1. Wake and unlock the phone or puck. Open **Controls → Select input** for the intended display and leave it open while you connect the card. **Android lists no USB devices** means the host API currently exposes no peripherals to ScreenDock XR. **Waiting for a USB video input** means it lists peripherals, but none exposes a recognized capture interface. If all cards are assigned, check the other display tabs in this viewer.
2. If the list stays empty, connect the same card directly with a known USB data cable. Then repeat through the dongle with only that card attached. Use the dongle’s upstream connection for the puck and a downstream **data** port for the card. A charging-only port can power a card without carrying its data.
3. If the card appears directly, reconnect through the dongle using its external power input if available. Compare plugging the card into an already-connected dongle with connecting the dongle and card together. Record which sequence works and whether the card ever appears in the picker.
4. If the card appears, select it and approve Android’s access prompt if shown. A startup error at this point means Android already found the card. Record the exact error from **Controls**. If the card disappears and returns, select it again for the intended display.

Android handles USB enumeration in host mode. ScreenDock XR can request access only after Android exposes a capture device. An empty picker alone cannot identify a power, cable, port or host-mode fault. [Android USB host overview](https://developer.android.com/develop/connectivity/usb/host)

## Bulk stream reopens

Some bulk UVC firmware expects the host to restart its streaming-interface sequence at each open. ScreenDock XR selects alternate zero and clears the selected bulk endpoint during orderly teardown and before a new negotiation. The two operations affect the selected stream. See the [Linux UVC interoperability report](https://lkml.iu.edu/hypermail/linux/kernel/2605.3/01932.html).
