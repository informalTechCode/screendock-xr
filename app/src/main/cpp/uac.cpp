// SPDX-License-Identifier: MIT
#include "usbfs.h"

#include <errno.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

namespace {
constexpr int kPackets = 8;
constexpr int kMaxPacketBytes = 4096;
constexpr int kReadPollMillis = 50;
constexpr int64_t kNoDataTimeoutNanos = 1000000000LL;
constexpr int64_t kProbeNoDataNanos = 250000000LL;
constexpr int64_t kPlaybackStallNanos = 750000000LL;
// Private JNI read results. UacSession handles these before reporting a USB error.
constexpr int kMissingSubmitEndpoint = 2003;
constexpr int kNoValidPcm = 2004;

struct Audio {
    UsbPipe pipe;
    int control_interface;
    int endpoint;
    int rate;
    int previous_rate;
    int sample_frame;
    bool rate_control;
    bool rate_changed;
    bool recoverable;
    bool release_only;
    int64_t last_data;
    unsigned char* output;
};

int set_rate(Audio* stream, int rate, int timeout_ms = 700) {
    unsigned char buffer[3] = {
        static_cast<unsigned char>(rate), static_cast<unsigned char>(rate >> 8), static_cast<unsigned char>(rate >> 16),
    };
    const int result = usb_control(&stream->pipe, 0x22, 1, 0x0100, stream->endpoint, buffer, sizeof(buffer), timeout_ms);
    return result == sizeof(buffer) ? 0 : (result < 0 ? result : -EPROTO);
}

int get_endpoint_rate(const Audio* stream, int timeout_ms) {
    unsigned char buffer[3]{};
    const int result = usb_control(&stream->pipe, 0xa2, 0x81, 0x0100, stream->endpoint, buffer, sizeof(buffer), timeout_ms);
    if (result != sizeof(buffer)) return result < 0 ? result : -EPROTO;
    return little16(buffer) | static_cast<int>(buffer[2]) << 16;
}

int get_clock_rate(const Audio* stream, int clock) {
    unsigned char buffer[4]{};
    const int index = (clock << 8) | stream->control_interface;
    const int result = usb_control(&stream->pipe, 0xa1, 1, 0x0100, index, buffer, sizeof(buffer));
    if (result != sizeof(buffer)) return result < 0 ? result : -EPROTO;
    const uint32_t rate = little32(buffer);
    return rate == 44100 || rate == 48000 ? static_cast<int>(rate) : -ERANGE;
}

int configure_endpoint_rate(Audio* stream, int timeout_ms = 700) {
    const int previous = get_endpoint_rate(stream, timeout_ms);
    if (previous < 0) return previous;
    if (previous < 8000 || previous > 384000) return -EPROTO;
    if (previous == stream->rate) return 0;

    const int result = set_rate(stream, stream->rate, timeout_ms);
    if (result < 0) return result;
    if (!stream->rate_changed) stream->previous_rate = previous;
    stream->rate_changed = true;
    const int actual = get_endpoint_rate(stream, timeout_ms);
    return actual == stream->rate ? 0 : (actual < 0 ? actual : -ERANGE);
}

void close_audio(Audio* stream) {
    usb_quiesce(&stream->pipe);
    if (stream->release_only) {
        // Another owner or active mode was observed. Release our FD and any remaining claim
        // without resetting its clock/alternate or detaching and reprobing its control driver.
        stream->pipe.alternate = 0;
        stream->pipe.reprobe_control = UsbHandoff::None;
        stream->pipe.kernel_handoff = false;
        stream->pipe.original_control_interface = -1;
    } else if (stream->rate_changed) set_rate(stream, stream->previous_rate);
    usb_close(&stream->pipe);
    if (stream->output != nullptr) {
        clear_sensitive_bytes(stream->output, kMaxPacketBytes * kPackets);
        free(stream->output);
    }
    free(stream);
}

int start_audio(Audio* stream, int alternate, int endpoint, int packet_bytes, int interval, int rate,
                bool rate_control, int clock, int control_interface) {
    stream->endpoint = endpoint;
    stream->control_interface = control_interface;
    int status = 0;
    if (clock != 0 && control_interface != stream->pipe.interface_id) {
        status = usb_claim_audio_clock(&stream->pipe, control_interface);
        if (status < 0) return status;
    }
    if (clock != 0) {
        rate = get_clock_rate(stream, clock);
        if (rate < 0) return rate;
    }
    stream->rate = rate;
    stream->rate_control = rate_control;
    stream->recoverable = clock == 0 && stream->pipe.kernel_handoff &&
        stream->pipe.original_control_interface == control_interface;

    const int speed = usb_speed(&stream->pipe);
    int packets = kPackets;
    if (speed >= 2) {
        // USB Full Speed services an isochronous endpoint in frames. High Speed and SuperSpeed
        // use microframes. Keep bandwidth checks optional if the kernel cannot establish speed.
        const int64_t interval_us = (speed == 2 ? 1000 : 125) << (interval - 1);
        const int64_t frames = (rate * interval_us + 999999) / 1000000;
        if (frames * stream->sample_frame > packet_bytes) return -ENOSPC;
        // Deliver roughly 8 ms or less per completion when possible, including long-interval cards.
        const int per_batch = static_cast<int>(8000 / interval_us);
        if (per_batch < packets) packets = per_batch > 0 ? per_batch : 1;
    }
    status = usb_alternate(&stream->pipe, alternate);
    if (status < 0) return status;
    if (rate_control) {
        status = configure_endpoint_rate(stream);
        if (status < 0) return status;
    }
    stream->output = static_cast<unsigned char*>(malloc(kMaxPacketBytes * kPackets));
    if (stream->output == nullptr) return -ENOMEM;
    return usb_prepare(&stream->pipe, endpoint, packet_bytes, packets, 4);
}

Audio* from_handle(jlong handle) { return reinterpret_cast<Audio*>(handle); }

int active_audio_alternate(Audio* stream) {
    if (!stream->recoverable) return -EINVAL;
    if (stream->release_only) return -EBUSY;
    const int ownership = usb_verify_claim(&stream->pipe);
    if (ownership == -EBUSY || ownership == -ENODATA || ownership == -ENODEV) {
        stream->release_only = true;
        stream->pipe.claimed = false;
    }
    if (ownership < 0) return ownership;
    unsigned char active = 0xff;
    const int result = usb_control(&stream->pipe, 0x81, 0x0a, 0, stream->pipe.interface_id, &active, 1, 15);
    if (result == 1 && active != 0 && active != stream->pipe.alternate) stream->release_only = true;
    return result == 1 ? active : (result < 0 ? result : -EPROTO);
}

int no_pcm(const Audio* stream, bool missing, int64_t now) {
    if (missing) return -kMissingSubmitEndpoint;
    const int64_t gap = now - stream->last_data;
    if (gap >= (stream->recoverable ? kPlaybackStallNanos : kNoDataTimeoutNanos)) return -ETIMEDOUT;
    return stream->recoverable && gap >= kProbeNoDataNanos ? -kNoValidPcm : 0;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_openAudio(
    JNIEnv*, jobject, jint fd, jint interface_id, jint alternate, jint endpoint, jint packet_bytes, jint interval,
    jint sample_frame, jint rate, jboolean rate_control, jint clock, jint control_interface, jboolean allow_handoff) {
    if (fd < 0 || interface_id < 0 || interface_id > 255 || alternate < 1 || alternate > 255 ||
        endpoint < 0x81 || endpoint > 0x8f || packet_bytes < 1 || packet_bytes > kMaxPacketBytes ||
        interval < 1 || interval > 8 || sample_frame < 2 || sample_frame > 8 || clock < 0 || clock > 255 ||
        control_interface < 0 || control_interface > 255 ||
        (clock == 0 && rate != 44100 && rate != 48000) || (clock != 0 && rate_control)) return -EINVAL;

    auto* stream = static_cast<Audio*>(calloc(1, sizeof(Audio)));
    if (stream == nullptr) return -ENOMEM;
    stream->sample_frame = sample_frame;
    stream->pipe.scrub = true;
    int status = usb_claim(&stream->pipe, fd, interface_id, control_interface,
                           allow_handoff ? UsbHandoff::AudioStreaming : UsbHandoff::None, allow_handoff != 0);
    if (status == 0) status = start_audio(stream, alternate, endpoint, packet_bytes, interval, rate,
                                         rate_control != 0, clock, control_interface);
    if (status < 0) {
        close_audio(stream);
        return status;
    }
    return reinterpret_cast<jlong>(stream);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_audioRate(JNIEnv*, jobject, jlong handle) {
    return from_handle(handle)->rate;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_audioKernelHandoff(JNIEnv*, jobject, jlong handle) {
    const auto& pipe = from_handle(handle)->pipe;
    return pipe.kernel_handoff || pipe.original_control_interface >= 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_readAudio(
    JNIEnv* env, jobject, jlong handle, jbyteArray destination, jlongArray time) {
    auto* stream = from_handle(handle);
    auto* pipe = &stream->pipe;
    if (env->GetArrayLength(destination) < pipe->request_bytes || env->GetArrayLength(time) < 1) return -EINVAL;

    if (stream->last_data == 0) stream->last_data = monotonic_nanos();
    const int scheduled = usb_replenish(pipe);
    const bool missing = stream->recoverable && scheduled == -ENOENT;
    if (scheduled < 0 && !missing) return scheduled;
    UsbRequest* request = nullptr;
    // A failed submission can coexist with valid completed PCM on other requests.
    const int timeout = missing ? 0 : (scheduled > 0 ? kPressurePollMillis : kReadPollMillis);
    const int ready = usb_reap(pipe, &request, timeout);
    const int64_t now = monotonic_nanos();
    if (ready < 0 && ready != -EAGAIN && ready != -EINTR) return ready;
    if (ready <= 0) return no_pcm(stream, missing, now);

    const auto* urb = request->urb;
    int bytes = 0;
    if (urb->status == 0) {
        for (int index = 0; index < pipe->packets_per_request; ++index) {
            const auto& packet = urb->iso_frame_desc[index];
            if (packet.status != 0 || packet.actual_length == 0 ||
                packet.actual_length > static_cast<unsigned>(pipe->packet_bytes) ||
                packet.actual_length % stream->sample_frame != 0) continue;
            memcpy(stream->output + bytes, request->data + index * pipe->packet_bytes, packet.actual_length);
            bytes += static_cast<int>(packet.actual_length);
        }
    }
    // The reaped buffer stays idle until the next read. Already completed PCM survives a
    // transient failure to schedule a fresh request and the other requests remain in flight.
    if (bytes == 0) return no_pcm(stream, missing, now);

    stream->last_data = now;
    const jlong timestamp = now;
    env->SetByteArrayRegion(destination, 0, bytes, reinterpret_cast<const jbyte*>(stream->output));
    env->SetLongArrayRegion(time, 0, 1, &timestamp);
    return bytes;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_activeAudioAlternate(JNIEnv*, jobject, jlong handle) {
    return active_audio_alternate(from_handle(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_drainAudioRequests(JNIEnv*, jobject, jlong handle) {
    auto* stream = from_handle(handle);
    auto* pipe = &stream->pipe;
    if (!stream->recoverable) return -EINVAL;
    const int64_t deadline = monotonic_nanos() + 20000000LL;
    usb_quiesce(pipe);
    for (;;) {
        bool pending = false;
        for (int index = 0; index < pipe->request_count; ++index) pending |= pipe->requests[index].pending;
        if (!pending) return 0;
        if (monotonic_nanos() >= deadline) return -ETIMEDOUT;
        UsbRequest* completed = nullptr;
        const int result = usb_reap(pipe, &completed, kPressurePollMillis);
        if (result < 0 && result != -EINTR && result != -EAGAIN) return result;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_restoreIdleAlternate(JNIEnv*, jobject, jlong handle) {
    auto* stream = from_handle(handle);
    for (int i = 0; i < stream->pipe.request_count; ++i) if (stream->pipe.requests[i].pending) return -EBUSY;
    // Check again after draining: Android may have selected a recording alternate meanwhile.
    const int active = active_audio_alternate(stream);
    if (active != 0) return active;
    return usb_alternate(&stream->pipe, stream->pipe.alternate);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_restoreAudioRate(JNIEnv*, jobject, jlong handle) {
    auto* stream = from_handle(handle);
    if (!stream->recoverable) return -EINVAL;
    if (!stream->rate_control) return 0;
    const int active = active_audio_alternate(stream);
    if (active < 0) return active;
    if (active != stream->pipe.alternate) return -EAGAIN;
    return configure_endpoint_rate(stream, 10);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_closeAudio(JNIEnv*, jobject, jlong handle) {
    close_audio(from_handle(handle));
}
