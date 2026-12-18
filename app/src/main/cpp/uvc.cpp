// SPDX-License-Identifier: MIT
#include "usbfs.h"

#include <errno.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

namespace {
constexpr int kIsochronous = 1;
constexpr int kBulk = 2;
constexpr int kMaxFrameBytes = 18 * 1024 * 1024;

struct Video {
    UsbPipe pipe;
    int endpoint;
    int transfer_type;
    int packet_bytes;
    int capacity;
    uint32_t clock_hz;
    unsigned char* frame;
    int frame_bytes;
    int fid;
    int64_t received;
    int64_t last_delivery;
    int64_t pts;
    int64_t scr;
    int sof;
    bool invalid;
    bool ended;
    bool stop;
    int64_t delivered;
    int64_t incomplete;
    int64_t transport_errors;
};

void reset_frame(Video* stream, int fid) {
    stream->frame_bytes = 0;
    stream->fid = fid;
    stream->received = 0;
    stream->pts = -1;
    stream->scr = -1;
    stream->sof = -1;
    stream->invalid = false;
    stream->ended = false;
}

void idle_bulk_stream(UsbPipe* pipe, int endpoint) {
    usb_alternate(pipe, 0);
    usb_clear_halt(pipe, endpoint);
}

void close_video(Video* stream) {
    if (stream->transfer_type == kBulk) {
        usb_quiesce(&stream->pipe);
        idle_bulk_stream(&stream->pipe, stream->endpoint);
    }
    usb_close(&stream->pipe);
    free(stream->frame);
    free(stream);
}

int negotiate(Video* stream, int version, int format, int frame, uint32_t interval, int capacity,
              const jint* endpoints, int endpoint_count) {
    constexpr int kProbe = 0x0100;
    constexpr int kCommit = 0x0200;
    constexpr int kSetCurrent = 0x01;
    constexpr int kGetCurrent = 0x81;
    constexpr int kGetLength = 0x85;
    constexpr int kIn = 0xa1;
    constexpr int kOut = 0x21;
    constexpr int kEndpointFields = 4;

    unsigned char response_length[2]{};
    auto* pipe = &stream->pipe;
    const int interface_id = pipe->interface_id;
    int probe_length = version < 0x0110 ? 26 : (version < 0x0150 ? 34 : 48);
    if (usb_control(pipe, kIn, kGetLength, kProbe, interface_id, response_length, sizeof(response_length)) == 2) {
        const int advertised = little16(response_length);
        if (advertised == 26 || advertised == 34 || advertised == 48) probe_length = advertised;
    }
    unsigned char parameters[48]{};
    usb_control(pipe, kIn, kGetCurrent, kProbe, interface_id, parameters, probe_length);
    parameters[0] = 1;
    parameters[1] = 0;
    parameters[2] = static_cast<unsigned char>(format);
    parameters[3] = static_cast<unsigned char>(frame);
    store32(parameters + 4, interval);
    int result = usb_control(pipe, kOut, kSetCurrent, kProbe, interface_id, parameters, probe_length);
    if (result != probe_length) return result < 0 ? result : -EPROTO;

    memset(parameters, 0, sizeof(parameters));
    result = usb_control(pipe, kIn, kGetCurrent, kProbe, interface_id, parameters, probe_length);
    if (result != probe_length) return result < 0 ? result : -EPROTO;
    if (parameters[2] != format || parameters[3] != frame || little32(parameters + 4) != interval) return -ERANGE;
    const uint32_t negotiated_bytes = little32(parameters + 18);
    if (negotiated_bytes > static_cast<uint32_t>(kMaxFrameBytes)) return -EOVERFLOW;
    stream->capacity = negotiated_bytes > static_cast<uint32_t>(capacity) ?
                       static_cast<int>(negotiated_bytes) : capacity;
    const uint32_t payload = little32(parameters + 22);
    if (payload < 2) return -EPROTO;
    if (probe_length >= 34) stream->clock_hz = little32(parameters + 26);

    const jint* selected = nullptr;
    for (int index = 0; index < endpoint_count; index += kEndpointFields) {
        const jint* candidate = endpoints + index;
        if (candidate[2] == kBulk && payload <= 1024 * 1024) {
            selected = candidate;
            break;
        }
        if (candidate[2] == kIsochronous && candidate[3] > 0 && candidate[3] <= 49152 &&
            static_cast<uint32_t>(candidate[3]) >= payload && (selected == nullptr || candidate[3] < selected[3])) {
            selected = candidate;
        }
    }
    if (selected == nullptr) return -ENOSPC;
    result = usb_control(pipe, kOut, kSetCurrent, kCommit, interface_id, parameters, probe_length);
    if (result != probe_length) return result < 0 ? result : -EPROTO;
    // A fixed bulk endpoint is already active. Reselecting it after COMMIT can
    // reset the endpoint and stop the stream that the card just accepted.
    const bool fixed_bulk = endpoint_count == kEndpointFields && selected[2] == kBulk && selected[0] == 0;
    if (!fixed_bulk) {
        result = usb_alternate(pipe, selected[0]);
        if (result < 0 && (selected[0] != 0 || selected[2] != kBulk || (result != -EPIPE && result != -EINVAL))) return result;
    }

    stream->endpoint = selected[1];
    stream->transfer_type = selected[2];
    stream->packet_bytes = selected[2] == kBulk ? static_cast<int>(payload) : selected[3];
    return 0;
}

void finish_frame(Video* stream, JNIEnv* env, jobject callback, jmethodID receive, jobject frame) {
    if (stream->ended) return;
    stream->ended = true;
    if (stream->invalid || stream->frame_bytes == 0) {
        if (stream->invalid || stream->frame_bytes > 0) __atomic_add_fetch(&stream->incomplete, 1, __ATOMIC_RELAXED);
        return;
    }
    const int64_t sequence = __atomic_add_fetch(&stream->delivered, 1, __ATOMIC_RELAXED);
    stream->last_delivery = stream->received;
    env->CallVoidMethod(callback, receive, frame, stream->frame_bytes, static_cast<jlong>(stream->received),
                        static_cast<jlong>(stream->pts), static_cast<jlong>(stream->scr), stream->sof,
                        static_cast<jlong>(sequence));
}

void process_packet(Video* stream, JNIEnv* env, jobject callback, jmethodID receive, jobject frame,
                    const unsigned char* packet, int length, int64_t received) {
    if (length == 0) return;
    if (length < 2 || packet[0] < 2 || packet[0] > length) {
        stream->invalid = true;
        return;
    }
    const int header_size = packet[0];
    const unsigned flags = packet[1];
    const int fid = flags & 1;
    if (stream->fid != fid) {
        if (stream->fid >= 0) finish_frame(stream, env, callback, receive, frame);
        reset_frame(stream, fid);
        if (env->ExceptionCheck()) return;
    }
    if (stream->ended) return;
    if ((flags & 0x40) != 0) stream->invalid = true;
    const int metadata_bytes = 2 + ((flags & 4) != 0 ? 4 : 0) + ((flags & 8) != 0 ? 6 : 0);
    if (header_size < metadata_bytes) stream->invalid = true;
    if (!stream->invalid) {
        int offset = 2;
        if ((flags & 4) != 0) {
            if (stream->pts < 0) stream->pts = little32(packet + offset);
            offset += 4;
        }
        if ((flags & 8) != 0 && stream->scr < 0) {
            stream->scr = little32(packet + offset);
            stream->sof = little16(packet + offset + 4) & 0x7ff;
        }
        const int content_bytes = length - header_size;
        if (content_bytes > stream->capacity - stream->frame_bytes) {
            stream->invalid = true;
        } else if (content_bytes > 0) {
            memcpy(stream->frame + stream->frame_bytes, packet + header_size, content_bytes);
            stream->frame_bytes += content_bytes;
            stream->received = received;
        }
    }
    if ((flags & 2) != 0) finish_frame(stream, env, callback, receive, frame);
}

Video* from_handle(jlong handle) { return reinterpret_cast<Video*>(handle); }
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_openVideo(
    JNIEnv* env, jobject, jint fd, jint interface_id, jint control_interface, jint version, jint format, jint frame,
    jint interval, jint capacity, jintArray endpoint_values, jboolean allow_handoff, jboolean single_control_stream) {
    const int endpoint_count = env->GetArrayLength(endpoint_values);
    if (fd < 0 || interface_id < 0 || interface_id > 255 || format <= 0 || format > 255 || frame <= 0 || frame > 255 ||
        interval < 50000 || interval > 10000000 || capacity < 2 || capacity > kMaxFrameBytes ||
        endpoint_count <= 0 || endpoint_count > 1024 || endpoint_count % 4 != 0 ||
        control_interface < 0 || control_interface > 255 || control_interface == interface_id) return -EINVAL;

    jint endpoints[1024];
    env->GetIntArrayRegion(endpoint_values, 0, endpoint_count, endpoints);
    if (env->ExceptionCheck()) return -EINVAL;
    for (int index = 0; index < endpoint_count; index += 4) {
        const jint* endpoint = endpoints + index;
        if (endpoint[0] < 0 || endpoint[0] > 255 || endpoint[1] < 0x81 || endpoint[1] > 0x8f ||
            (endpoint[2] != kIsochronous && endpoint[2] != kBulk) || endpoint[3] <= 0 || endpoint[3] > 49152) return -EINVAL;
    }
    auto* stream = static_cast<Video*>(calloc(1, sizeof(Video)));
    if (stream == nullptr) return -ENOMEM;
    int status = usb_claim(&stream->pipe, fd, interface_id, control_interface,
                           allow_handoff ? UsbHandoff::VideoStreaming : UsbHandoff::None, single_control_stream);
    if (status == 0) {
        for (int index = 0; index < endpoint_count; index += 4) {
            const jint* endpoint = endpoints + index;
            if (endpoint[2] == kBulk && endpoint[0] == 0) {
                // Restore the selected endpoint's sequence before committing a new stream.
                idle_bulk_stream(&stream->pipe, endpoint[1]);
                break;
            }
        }
        status = negotiate(stream, version, format, frame, interval, capacity, endpoints, endpoint_count);
    }
    if (status < 0) {
        close_video(stream);
        return status;
    }
    reset_frame(stream, -1);
    return reinterpret_cast<jlong>(stream);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_videoFrameCapacity(JNIEnv*, jobject, jlong handle) {
    return from_handle(handle)->capacity;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_allocateVideoFrame(JNIEnv*, jobject, jlong handle) {
    auto* stream = from_handle(handle);
    if (stream->frame == nullptr) stream->frame = static_cast<unsigned char*>(malloc(stream->capacity));
    return stream->frame == nullptr ? -ENOMEM : 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_videoClock(JNIEnv*, jobject, jlong handle) {
    return from_handle(handle)->clock_hz;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_videoSpeed(JNIEnv*, jobject, jlong handle) {
    return usb_speed(&from_handle(handle)->pipe);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_videoKernelHandoff(JNIEnv*, jobject, jlong handle) {
    return from_handle(handle)->pipe.kernel_handoff;
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_runVideo(JNIEnv* env, jobject, jlong handle, jobject callback) {
    auto* stream = from_handle(handle);
    if (stream->frame == nullptr) return -EINVAL;
    auto* pipe = &stream->pipe;
    const jclass callback_class = env->GetObjectClass(callback);
    const jmethodID receive = env->GetMethodID(callback_class, "nativeFrame", "(Ljava/nio/ByteBuffer;IJJJIJ)V");
    if (receive == nullptr) return -EINVAL;
    const jobject frame = env->NewDirectByteBuffer(stream->frame, stream->capacity);
    if (frame == nullptr) return -ENOMEM;
    if (__atomic_load_n(&stream->stop, __ATOMIC_ACQUIRE)) return 0;

    const bool iso = stream->transfer_type == kIsochronous;
    const int prepared = usb_prepare(pipe, stream->endpoint, stream->packet_bytes, iso ? 8 : 0, iso ? 8 : 4);
    if (prepared < 0) return prepared;
    int64_t last_completion = monotonic_nanos();
    stream->last_delivery = last_completion;
    int error_streak = 0;
    while (!__atomic_load_n(&stream->stop, __ATOMIC_ACQUIRE)) {
        const int scheduled = usb_replenish(pipe);
        if (scheduled < 0) return scheduled;
        UsbRequest* request = nullptr;
        const int ready = usb_reap(pipe, &request, scheduled > 0 ? kPressurePollMillis : 50);
        const int64_t now = monotonic_nanos();
        if (ready < 0) return ready;
        if (now - stream->last_delivery > 5000000000LL) return -ETIMEDOUT;
        if (ready == 0) {
            if (now - last_completion > 4000000000LL) return -ETIMEDOUT;
            continue;
        }
        last_completion = now;
        const auto* urb = request->urb;
        if (urb->status != 0 || (!iso && (urb->actual_length < 0 || urb->actual_length > pipe->request_bytes))) {
            __atomic_add_fetch(&stream->transport_errors, 1, __ATOMIC_RELAXED);
            stream->invalid = true;
            if (urb->status == -EAGAIN || urb->status == -EINTR) {
                error_streak = 0;
            } else if (++error_streak >= 8) {
                return urb->status ? urb->status : -EPROTO;
            }
        } else if (iso) {
            error_streak = 0;
            for (int index = 0; index < pipe->packets_per_request; ++index) {
                const auto& packet = urb->iso_frame_desc[index];
                if (packet.status != 0 || packet.actual_length > static_cast<unsigned>(pipe->packet_bytes)) {
                    __atomic_add_fetch(&stream->transport_errors, 1, __ATOMIC_RELAXED);
                    stream->invalid = true;
                    continue;
                }
                process_packet(stream, env, callback, receive, frame, request->data + index * pipe->packet_bytes,
                               static_cast<int>(packet.actual_length), now);
                if (env->ExceptionCheck()) return -EFAULT;
            }
        } else {
            error_streak = 0;
            process_packet(stream, env, callback, receive, frame, request->data, urb->actual_length, now);
            if (env->ExceptionCheck()) return -EFAULT;
        }
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_stopVideo(JNIEnv*, jobject, jlong handle) {
    __atomic_store_n(&from_handle(handle)->stop, true, __ATOMIC_RELEASE);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_videoStats(JNIEnv* env, jobject, jlong handle) {
    const auto* stream = from_handle(handle);
    const jlong stats[] = {
        __atomic_load_n(&stream->delivered, __ATOMIC_RELAXED),
        __atomic_load_n(&stream->incomplete, __ATOMIC_RELAXED),
        __atomic_load_n(&stream->transport_errors, __ATOMIC_RELAXED),
    };
    const jlongArray output = env->NewLongArray(3);
    if (output != nullptr) env->SetLongArrayRegion(output, 0, 3, stats);
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsb_closeVideo(JNIEnv*, jobject, jlong handle) {
    close_video(from_handle(handle));
}
