# Frame timing

## Timestamp domains

Native USB receipt uses Linux monotonic nanoseconds, aligned with Android `System.nanoTime()` and the display scheduler. Every card has its own frame clock. UVC PTS and SCR/SOF fields are preserved when available, and firmware timestamp jumps or missing cadence fall back to host receipt estimates. A bounded drift/phase estimator unwraps 32-bit device ticks, rejects bad samples, and exposes clock confidence and estimated uncertainty. The negotiated UVC 100 ns interval is retained as an integer, including fractional frame rates.

The model maps valid device PTS into the app’s host timeline. It adjusts phase toward plausible early arrivals and changes the slope over a multi-second baseline, capped at ±2,000 ppm. A long host gap or a discontinuity makes the affected session re-establish its device clock. SCR/SOF receipt metadata alone does not establish a synchronized clock across cards.

| Clock reading | Interpretation |
| --- | --- |
| `ARRIVAL` | ScreenDock XR falls back to the host receipt timeline and estimated cadence. |
| `ACQUIRING` | The card has supplied usable PTS samples and the estimator is building confidence. |
| `DEVICE` | The estimator has accepted enough successive observations to estimate device-clock drift. This estimate can hit its correction bound and is separate from a measured A/V offset. |

## Frame ownership and presentation

Each input keeps one complete undecoded frame pending, a decode operation, and only the most recent decoded frame published. Older pending work can be overwritten. A frame lease pins its decoded storage until the synchronous GLES texture upload returns. The display worker uses a GPU fence and calls Android EGL presentation time at display cadence, keeping an independent pose timeline. Both eyes draw the latched texture set. SceneCore owns each Aura panel’s destination and runtime timing independently.

The renderer declines a new draw while the previous GPU fence is unsignalled. A stalled card cannot hold up the other slots. A published frame expires after four source intervals, clamped between 200 ms and four seconds. Stop or detach clears the source earlier. Separate native panels may update on different runtime frames.

## Interpret counters

Select the display in **Controls**, open **Application settings**, turn on **Developer tools** and choose **Capture statistics**. The UI shows complete and decoded frames, transport errors, stale drops, clock confidence and estimated drift. Internal capture statistics also distinguish incomplete frames, rejected payloads, decode failures and clock uncertainty. The difference between complete and decoded counts can include work still in progress. USB frame identifiers do not provide an upstream frame-drop count.

Receipt and decode times cover only stages the app can see. They omit upstream source timing, processing in the card, display scanout and audio output latency. Use the [hardware procedures](hardware-test-matrix.md) for physical A/V and optical measurements.
