// SPDX-License-Identifier: MIT
#include "usbfs.h"

#include <errno.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>

namespace {
constexpr int kPackets = 8;
constexpr int kMaxPacketBytes = 4096;
constexpr int kPressurePollMillis = 4;
constexpr int kReadPollMillis = 50;
constexpr int64_t kNoDataTimeoutNanos = 1000000000LL;

struct Audio {
    UsbPipe pipe;
    int control_interface;
    int endpoint;
    int rate;
    int previous_rate;
    int sample_frame;
    bool control_claimed;
    bool rate_changed;
    int64_t last_data;
    unsigned char* output;
};

// A positive result means the kernel temporarily declined another isochronous request.
// Keep the request idle and drain anything already scheduled before attempting it again.
int replenish_audio(UsbPipe* pipe) {
    for (int index = 0; index < pipe->request_count; ++index) {
        auto* request = &pipe->requests[index];
        if (request->pending) continue;
        const int result = usb_submit(pipe, request);
        if (result == -EAGAIN || result == -EINTR) return 1;
        if (result < 0) return result;
    }
    return 0;
}

int set_rate(Audio* stream, int rate) {
    unsigned char buffer[3] = {
        static_cast<unsigned char>(rate), static_cast<unsigned char>(rate >> 8), static_cast<unsigned char>(rate >> 16),
    };
    const int result = usb_control(&stream->pipe, 0x22, 1, 0x0100, stream->endpoint, buffer, sizeof(buffer));
    return result == sizeof(buffer) ? 0 : (result < 0 ? result : -EPROTO);
}

int get_endpoint_rate(const Audio* stream) {
    unsigned char buffer[3]{};
    const int result = usb_control(&stream->pipe, 0xa2, 0x81, 0x0100, stream->endpoint, buffer, sizeof(buffer));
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

void close_audio(Audio* stream) {
    usb_quiesce(&stream->pipe);
    if (stream->rate_changed) set_rate(stream, stream->previous_rate);
    if (stream->control_claimed) ioctl(stream->pipe.fd, USBDEVFS_RELEASEINTERFACE, &stream->control_interface);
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
        status = ioctl(stream->pipe.fd, USBDEVFS_CLAIMINTERFACE, &stream->control_interface);
        if (status < 0) return -errno;
        stream->control_claimed = true;
    }
    if (clock != 0) {
        rate = get_clock_rate(stream, clock);
        if (rate < 0) return rate;
    }
    stream->rate = rate;

    const int speed = usb_speed(&stream->pipe);
    if (speed >= 2) {
        // USB Full Speed services an isochronous endpoint in frames. High Speed and SuperSpeed
        // use microframes. Keep bandwidth checks optional if the kernel cannot establish speed.
        const int64_t interval_us = (speed == 2 ? 1000 : 125) << (interval - 1);
        const int64_t frames = (rate * interval_us + 999999) / 1000000;
        if (frames * stream->sample_frame > packet_bytes) return -ENOSPC;
    }
    status = usb_alternate(&stream->pipe, alternate);
    if (status < 0) return status;
    if (rate_control) {
        stream->previous_rate = get_endpoint_rate(stream);
        if (stream->previous_rate < 0) return stream->previous_rate;
        if (stream->previous_rate < 8000 || stream->previous_rate > 384000) return -EPROTO;
        if (rate != stream->previous_rate) {
            status = set_rate(stream, rate);
            if (status < 0) return status;
            stream->rate_changed = true;
            if (get_endpoint_rate(stream) != rate) return -ERANGE;
        }
    }
    stream->output = static_cast<unsigned char*>(malloc(kMaxPacketBytes * kPackets));
    if (stream->output == nullptr) return -ENOMEM;
    return usb_prepare(&stream->pipe, endpoint, packet_bytes, kPackets, 4);
}

Audio* from_handle(jlong handle) { return reinterpret_cast<Audio*>(handle); }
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
    return from_handle(handle)->pipe.kernel_handoff;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_readAudio(
    JNIEnv* env, jobject, jlong handle, jbyteArray destination, jlongArray time) {
    auto* stream = from_handle(handle);
    auto* pipe = &stream->pipe;
    if (env->GetArrayLength(destination) < pipe->request_bytes || env->GetArrayLength(time) < 1) return -EINVAL;

    if (stream->last_data == 0) stream->last_data = monotonic_nanos();
    const int scheduled = replenish_audio(pipe);
    if (scheduled < 0) return scheduled;
    UsbRequest* request = nullptr;
    const int timeout = scheduled > 0 ? kPressurePollMillis : kReadPollMillis;
    const int ready = usb_reap(pipe, &request, timeout);
    const int64_t now = monotonic_nanos();
    if (ready < 0 && ready != -EAGAIN && ready != -EINTR) return ready;
    if (ready <= 0) return now - stream->last_data > kNoDataTimeoutNanos ? -ETIMEDOUT : 0;

    const auto* urb = request->urb;
    int bytes = 0;
    if (urb->status == 0) {
        for (int index = 0; index < kPackets; ++index) {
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
    if (bytes == 0) return now - stream->last_data > kNoDataTimeoutNanos ? -ETIMEDOUT : 0;

    stream->last_data = now;
    const jlong timestamp = now;
    env->SetByteArrayRegion(destination, 0, bytes, reinterpret_cast<const jbyte*>(stream->output));
    env->SetLongArrayRegion(time, 0, 1, &timestamp);
    return bytes;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_informaltechcode_quietview_capture_NativePcm_closeAudio(JNIEnv*, jobject, jlong handle) {
    close_audio(from_handle(handle));
}
