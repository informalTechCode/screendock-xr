# Selected audio

## Choose what plays

Display 1 is each viewer’s default audio source. Playback starts when that display’s selected USB card provides live video and supported audio. The automatic selection tries once per active source session and requires the USB grant and system audio focus. In **Controls → Audio source**, choose **Muted**, pick an eligible display, or choose **Display 1 (automatic)** to retry and restore the default behavior. Choosing a different display tab or moving a panel leaves the audio choice alone. Manual selection and mute apply to the current viewer session.

To hear two cards together on Aura, open ScreenDock XR and Companion side by side in Home Space. Assign a different audio-capable card to each and choose its display under **Controls → Audio source** in each window. Both play through the Android media output. Muting or changing the source in one viewer leaves the other viewer’s choice in place. A paired setup saves both choices. Older setups open with the audio and mute selections they already contained.

## Hardware and privacy

The selector lists active video slots with an unambiguous supported UAC capture stream on the exact same USB device. Descriptor inspection does not acquire audio. Each viewer has one audio worker that claims its selected streaming interface. A new selection waits for previous transport and PCM disposal. Muting pauses and flushes that viewer’s output and closes its USB audio stream.

Supported descriptors include linked UAC1 and simple UAC2 PCM at 44.1 and 48 kHz, mono or stereo, and 16/24-bit samples with supported subslot widths. UAC2 rates are read on the selected device. If the Android class driver owns the interface, handoff is limited to a capture-only audio function with one input, no playback endpoints, and no sibling audio or MIDI functions. USB access and Android microphone-mute checks gate acquisition, with no `RECORD_AUDIO` grant or Android recording API.

## Read the diagnostics

Select the display in **Controls**, open **Settings**, turn on **Developer tools** and choose **Check input**. Its level meter tracks incoming samples from the active audio source. You can check the output independently with **Play test tone**, including before you connect a capture card. The short tone uses Android media volume and the current playback route.

| Reading | Meaning |
| --- | --- |
| **Opening Display N audio** | The viewer has requested focus and is opening the selected USB audio stream. |
| **Display N · [device name]** | Android reported the output route used by the viewer’s AudioTrack. |
| A moving meter | Samples arriving from the selected card contain a signal. If you hear silence, check the Android output route and media volume. |
| Receiving silence | The selected stream is open, and its recent samples are quiet. Check the HDMI source’s audio output and mute state. |
| Muted or audio unavailable | Choose the intended audio source, or check whether the attached card offers supported USB audio. The meter runs only for the active audio input. |
| **Audio underruns** | The player’s count of underruns for the current AudioTrack. Look for an increasing count while reproducing intermittent silence or skips. |
| **Muted · no supported capture-card audio** | Active video is present, but the viewer found no eligible USB audio descriptor on any active card. |

If the viewer detects a signal and you hear silence, check Android’s media volume for the current output. See [audio troubleshooting](troubleshooting.md#audio-and-output-routing) for the complete check.

## Timing and tested behavior

When both viewers play, one holds Android media focus for the pair. Each viewer plays its own card through its own AudioTrack and follows system routing. An interruption from another app applies to both. PCM conversion uses bounded linear interpolation with a queue-based drift adjustment capped at ±1,000 ppm. The output queue target starts at roughly 20 ms. With **Developer tools** on, enable **Allow a small audio alignment buffer** under **Controls → Settings** to add up to 25 ms to that target based on the selected video’s recent receipt age. Those targets describe buffering policy. Actual A/V offset depends on the card, transport, display and Android output route.

The USB worker keeps reading completed PCM when the kernel temporarily declines an isochronous request submission. It retries idle requests within its fixed queue and ends playback if the source stalls. On one Aura card, the earlier manual-selection build received a non-silent signal and held an active 48 kHz AudioTrack to the XR Puck during a five-minute checkpoint. One underrun had already been counted at the first sample. We verified the new default selection in automated UI tests. Audible playback with the new default, A/V offset and drift, and additional routes remain pending. See the [release debrief](first-build-debrief.md#physical-aura-results) and [physical audio test procedure](hardware-test-matrix.md#verify-audio-and-av-offset).
