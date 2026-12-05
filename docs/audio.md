# Selected audio

## Choose what plays

Display 1 is each viewer’s default audio source. Playback starts when that display’s selected USB card provides live video and supported audio and the viewer has USB access. In **Controls → Audio source**, choose **Muted**, pick an eligible display, or choose **Display 1 (automatic)** to restore the default behavior. Choosing a different display tab or moving a panel leaves the audio choice alone. Manual selection and mute apply to the current viewer session.

If the selected card times out while delivering audio, ScreenDock releases its audio stream and tries to reopen it after half a second. If it times out again, ScreenDock makes one more attempt after 1.5 seconds. Video keeps playing. Choosing **Muted** or another display cancels the pending retry. If the card still times out, the panel shows the error and you can reselect the display.

If your Aura glasses go silent, choose **Controls → Audio source → Retry glasses audio**. Retry works even if playback failed, provided the selected display has live video from an audio-capable USB card and the viewer has USB access. ScreenDock releases any open card audio input and playback track, waits five seconds, then tries to reopen audio for that display. Video keeps playing.

If the glasses are still silent, choose **Try screen recording to restore audio** directly below the retry button. Allow microphone access and approve Android’s screen capture prompt. On Android 13 and later, allow notifications if you want to hear the completion alert. You can change this later in the viewer’s notification settings.

After a three-second countdown, ScreenDock requests device audio and the microphone. It records for **3 seconds from the first screen frame**. On Aura it plays the puck’s recorder start and stop sounds. Other devices use Android’s standard cues if those sounds are unavailable. ScreenDock stops screen capture, releases the audio inputs, then posts a result using your default notification sound. Listen for the original media to continue in the glasses after the alert ends. Notification volume and Do Not Disturb apply.

If Android drops an audio input, the retry continues and reports which inputs were available. It times out if the first frame takes 30 seconds to arrive. Android controls which playback can be captured. ScreenDock’s own USB card playback stays protected. You can leave **Allow screen recording** off. Nothing is saved.

If the app retry leaves the glasses silent, open **Home → Quick Settings → Screen record** on the puck. Choose **Device audio and microphone** and start recording. After a few seconds, open Quick Settings and tap **Screen record** again to stop. Android saves this recording as a video.

**Capture input** shows the card assigned to the selected audio display in this viewer. **Android output** shows where Android is sending that audio. A device can appear as a capture input in one viewer while Android also lists it as a media output.

Card audio follows Android’s active media output, including when scrcpy starts or stops audio forwarding. ScreenDock keeps the selected card open and retries playback if the output becomes temporarily unavailable. **Retry glasses audio** briefly requests **XREAL AURA** when Android exposes a single USB output with that name. Some puck firmware reports the active media output as **Android XR Puck**. Listen in the glasses to confirm where the sound went.

To hear up to three cards together on Aura, open ScreenDock XR and the companions you want in Home Space. Assign a different audio-capable card to each and choose its display under **Controls → Audio source** in each window. Each viewer plays through the Android media output. Muting or changing the source in one viewer leaves the other viewers’ choices in place. Shared setups save each participating viewer’s audio choice. Older setups open with the audio and mute selections they already contained.

You can listen to a game alongside YouTube or another media app. **Controls → Application settings → Mix with other apps** is on by default in each viewer, including after upgrading from v0.2.0. Keep the viewer visible. It plays its selected capture card through Android’s media output without requesting audio focus. Android can still lower or silence playback. If Android reports a call, ScreenDock mutes capture audio. After the call, reselect the display in **Controls → Audio source**. Turn mixing off in a viewer if you want other media to interrupt that viewer’s audio.

## Hardware and privacy

The selector lists active video slots with an unambiguous supported UAC capture stream on the exact same USB device. Descriptor inspection does not acquire audio. Each viewer has one audio worker that claims its selected streaming interface. A new selection waits for previous transport and PCM disposal. Muting pauses and flushes that viewer’s output and closes its USB audio stream.

Supported descriptors include linked UAC1 and simple UAC2 PCM at 44.1 and 48 kHz, mono or stereo, and 16/24-bit samples with supported subslot widths. UAC2 rates are read on the selected device. If the Android class driver owns the interface, handoff is limited to a capture-only audio function with one input, no playback endpoints, and no sibling audio or MIDI functions. USB access and Android microphone-mute checks gate acquisition, with no `RECORD_AUDIO` grant or Android recording API.

## Read the diagnostics

Select the display in **Controls**, open **Application settings**, turn on **Developer tools** and choose **Check input**. Its level meter tracks incoming samples from the active audio source. You can check the output independently with **Play test tone**, including before you connect a capture card. The short tone uses Android media volume and the current playback route.

| Reading | Meaning |
| --- | --- |
| **Opening Display N audio** | The viewer is opening the selected USB audio stream. |
| **Retrying Display N card audio** | The selected card timed out. The viewer is waiting briefly before reopening its audio stream. |
| **Android output: [device name]** | Android reported the output route used by the viewer. |
| A moving meter | Samples arriving from the selected card contain a signal. If you hear silence, check the Android output route and media volume. |
| Receiving silence | The selected stream is open, and its recent samples are quiet. Check the HDMI source’s audio output and mute state. |
| Muted or audio unavailable | Choose the intended audio source, or check whether the attached card offers supported USB audio. The meter runs only for the active audio input. |
| **Audio underruns** | The player’s count of underruns for the current AudioTrack. Look for an increasing count while reproducing intermittent silence or skips. |
| **Muted · no supported capture-card audio** | Active video is present, but the viewer found no eligible USB audio descriptor on any active card. |

If the viewer detects a signal and you hear silence, check Android’s media volume for the current output. See [audio troubleshooting](troubleshooting.md#audio-and-output-routing) for the complete check.

## Timing and tested behavior

In a physical comparison with a Cam Link 4K connected, Android switched USB inputs between the card and the Aura glasses during both recording attempts. ScreenDock build 74 stopped when its microphone read failed. The system recorder kept capturing video through a microphone failure and the wearer heard audio return to the glasses. Its recording contained a video track and zero audio tracks. ScreenDock now requests the same 44.1 kHz mono format for device playback and the `VOICE_COMMUNICATION` microphone, and lets Android choose the microphone route.

In a later test, Android reported the Aura output when both build 76 and the system recorder stopped. Both microphone start attempts failed. A temporary viewer continued reading the microphone handle as the system recorder did. The wearer still heard no system audio. On the second system recording, audio stayed on the glasses. The puck logged a system notification playing through the Aura output about 1.2 seconds after Stop, and the system recorder stopped its projection while its audio handles were still open. Audible recovery with ScreenDock’s updated stop sequence needs a repeat test from silence.

On December 4, 2026, the wearer confirmed that all three pictures returned after a hub reconnect on the Aura puck with ScreenDock XR build 67. Android reported advancing 48 kHz playback in all three viewers at the same time. About 65 seconds after the last USB approval, Primary’s Cam Link 4K audio stopped. Just before the cutout, Android switched its recording input away from the Cam Link and back. The exact USB operation that failed remains unknown. The wearer had reported USB audio error 2 on build 66. If one card’s input audio stops, reselect its display under **Controls → Audio source** in the affected viewer. You can keep your existing Android settings.

On the Android 14 phone emulator, denying microphone access or cancelling screen capture returned to the audio panel. Android reported simultaneous, unsilenced microphone and device-playback capture for ScreenDock. In an earlier build, before the three-second lead-in was added, the projection stopped about 10.8 seconds after approval and the foreground service shut down. The timing test covers a first screen frame arriving just before the startup timeout and a full 3-second hold afterward. A listening test on the puck checks whether the updated retry restores sound in the glasses. [Physical test procedure](hardware-test-matrix.md#verify-audio-and-av-offset)

When multiple viewers turn off **Mix with other apps** with a matching Primary installed, one viewer holds Android media focus and forwards interruptions to the participating viewers. Each viewer plays its own card through its own AudioTrack and follows system routing. PCM conversion uses bounded linear interpolation with a queue-based drift adjustment capped at ±1,000 ppm. The output queue target starts at roughly 20 ms. With **Developer tools** on, enable **Allow a small audio alignment buffer** under **Controls → Application settings** to add up to 25 ms to that target based on the selected video’s recent receipt age. Those targets describe buffering policy. Actual A/V offset depends on the card, transport, display and Android output route.

The USB worker keeps reading completed PCM when the kernel temporarily declines an isochronous request submission. It retries idle requests within its fixed queue. On an eligible capture-only USB Audio Class 1 card handed off by Android’s USB audio driver, the viewer can retry a missing endpoint with the existing USB grant and playback track. After 250 ms without incoming samples, the viewer checks whether the selected interface is idle. Silent samples count as data. If the original streaming setting is still active, the viewer allows the normal 750 ms for samples to arrive. It restores the streaming setting only after pending transfers drain and a second check confirms the interface is still idle. Another recovery requires five seconds of healthy samples. The limit is two recovery attempts per rolling minute. If recovery fails, **Controls → Audio source** reports where the card audio stopped.

On one Aura card, the earlier manual-selection build received a non-silent signal and held an active 48 kHz AudioTrack to the XR Puck during a five-minute checkpoint. One underrun had already been counted at the first sample. Automated UI tests covered default source selection. A/V offset, drift and additional output routes still need physical measurement. See the [release debrief](first-build-debrief.md#physical-aura-results) and [physical audio test procedure](hardware-test-matrix.md#verify-audio-and-av-offset).

On the physical Android XR Puck with v0.2.0, Android routed media to a connected DJI Pocket 3 camera. Unplugging the camera switched media to the XREAL Aura glasses. With the glasses selected, starting YouTube took audio focus and stopped Display 1 playback twice. That build predates **Mix with other apps**.

On November 30, 2026, both viewers were upgraded in place on that puck to v0.3.0 (local build 30). With the main viewer visible, YouTube XR took audio focus and Display 1’s 48 kHz playback continued advancing. The wearer confirmed hearing Zelda from the capture card and YouTube together through the XREAL Aura glasses.
