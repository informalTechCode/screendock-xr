// SPDX-License-Identifier: MIT
#include "usbfs.h"

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

namespace {
constexpr char kVideoDriver[] = "uvcvideo";
constexpr char kAudioDriver[] = "snd-usb-audio";

int get_driver(int fd, int interface_id, usbdevfs_getdriver* owner) {
    owner->interface = static_cast<unsigned>(interface_id);
    return ioctl(fd, USBDEVFS_GETDRIVER, owner) == 0 ? 0 : -errno;
}

bool driver_matches(const usbdevfs_getdriver& owner, const char* expected) {
    return strncmp(owner.driver, expected, sizeof(owner.driver)) == 0;
}

int claim_from_driver(int fd, int interface_id, const char* expected) {
    // Combine the exact driver-name comparison, detach and claim under the kernel's lock.
    // A normal userspace claimant is bound as usbfs and cannot pass that comparison.
    usbdevfs_disconnect_claim claim{};
    claim.interface = static_cast<unsigned>(interface_id);
    claim.flags = USBDEVFS_DISCONNECT_CLAIM_IF_DRIVER;
    memcpy(claim.driver, expected, strlen(expected) + 1);
    return ioctl(fd, USBDEVFS_DISCONNECT_CLAIM, &claim) == 0 ? 0 : -errno;
}

void reconnect_if_unbound(int fd, int interface_id) {
    if (interface_id < 0) return;
    usbdevfs_getdriver owner{};
    if (get_driver(fd, interface_id, &owner) != -ENODATA) return;

    // The kernel checks again under its device lock, so an intervening owner stays bound.
    usbdevfs_ioctl reconnect{interface_id, static_cast<int>(USBDEVFS_CONNECT), nullptr};
    ioctl(fd, USBDEVFS_IOCTL, &reconnect);
}

void reconnect_kernel(UsbPipe* pipe) {
    // For a composite function the control interface is often the primary probe entry point.
    reconnect_if_unbound(pipe->fd, pipe->original_control_interface);
    reconnect_if_unbound(pipe->fd, pipe->interface_id);
}

int handoff_stream(UsbPipe* pipe, int control_interface, UsbHandoff handoff) {
    usbdevfs_getdriver owner{};
    if (get_driver(pipe->fd, pipe->interface_id, &owner) != 0) return -EBUSY;

    const bool video_owner = driver_matches(owner, kVideoDriver);
    const bool audio_owner = driver_matches(owner, kAudioDriver);
    const char* expected = nullptr;
    if (video_owner && handoff == UsbHandoff::VideoStreaming) expected = kVideoDriver;
    if (audio_owner && handoff == UsbHandoff::AudioStreaming) expected = kAudioDriver;
    if (expected == nullptr) {
        return video_owner ? -kKernelVideoClaim : (audio_owner ? -kKernelAudioClaim : -EBUSY);
    }

    if (control_interface >= 0 && control_interface <= 255 && control_interface != pipe->interface_id) {
        usbdevfs_getdriver control_owner{};
        if (get_driver(pipe->fd, control_interface, &control_owner) == 0 && driver_matches(control_owner, expected)) {
            pipe->original_control_interface = control_interface;
        }
    }

    const int result = claim_from_driver(pipe->fd, pipe->interface_id, expected);
    if (result < 0) {
        if (result != -EBUSY) reconnect_kernel(pipe);
        return result;
    }
    pipe->kernel_handoff = true;
    return 0;
}

bool prepare_control_reprobe(UsbPipe* pipe) {
    if (!pipe->kernel_handoff || pipe->reprobe_control == UsbHandoff::None || pipe->original_control_interface < 0) return false;
    const char* expected = pipe->reprobe_control == UsbHandoff::VideoStreaming ? kVideoDriver : kAudioDriver;
    usbdevfs_getdriver owner{};
    const int control = pipe->original_control_interface;
    if (get_driver(pipe->fd, control, &owner) != 0 || !driver_matches(owner, expected)) return false;

    // The class driver can only reclaim its streaming sibling by probing the control interface.
    // Keep our original stream claim during reprobe preparation. A normal claim is idempotent
    // for this FD and fails if the stream was taken by a different owner.
    if (ioctl(pipe->fd, USBDEVFS_CLAIMINTERFACE, &pipe->interface_id) < 0) return false;
    return claim_from_driver(pipe->fd, control, expected) == 0;
}
}

int usb_claim(UsbPipe* pipe, int fd, int interface_id, int control_interface, UsbHandoff handoff,
              bool reprobe_control) {
    pipe->fd = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (pipe->fd < 0) return -errno;

    pipe->interface_id = interface_id;
    pipe->original_control_interface = -1;
    pipe->claimed_control_interface = -1;
    pipe->reprobe_control = reprobe_control ? handoff : UsbHandoff::None;
    if (ioctl(pipe->fd, USBDEVFS_CLAIMINTERFACE, &pipe->interface_id) < 0) {
        const int error = errno;
        if (error != EBUSY) return -error;
        const int handoff_result = handoff_stream(pipe, control_interface, handoff);
        if (handoff_result < 0) return handoff_result;
    }
    pipe->claimed = true;
    return 0;
}

int usb_claim_audio_clock(UsbPipe* pipe, int control_interface) {
    if (ioctl(pipe->fd, USBDEVFS_CLAIMINTERFACE, &control_interface) < 0) {
        const int error = errno;
        if (error != EBUSY || pipe->reprobe_control != UsbHandoff::AudioStreaming) return -error;
        usbdevfs_getdriver owner{};
        if (get_driver(pipe->fd, control_interface, &owner) != 0 || !driver_matches(owner, kAudioDriver)) return -EBUSY;
        // A validated capture-only UAC2 function can retain its clock interface in snd-usb-audio
        // after the stream is claimed. The atomic driver check also protects a newly arrived owner.
        pipe->original_control_interface = control_interface;
        const int result = claim_from_driver(pipe->fd, control_interface, kAudioDriver);
        if (result < 0) return result;
    }
    pipe->claimed_control_interface = control_interface;
    return 0;
}

int usb_verify_claim(const UsbPipe* pipe) {
    usbdevfs_getdriver owner{};
    const int status = get_driver(pipe->fd, pipe->interface_id, &owner);
    if (status < 0) return status;
    if (!driver_matches(owner, "usbfs")) return -EBUSY;
    // A normal claim is idempotent for our FD and fails if a different usbfs FD owns it.
    return ioctl(pipe->fd, USBDEVFS_CLAIMINTERFACE, &pipe->interface_id) == 0 ? 0 : -errno;
}

int usb_alternate(UsbPipe* pipe, int alternate) {
    usbdevfs_setinterface setting{static_cast<unsigned>(pipe->interface_id), static_cast<unsigned>(alternate)};
    if (ioctl(pipe->fd, USBDEVFS_SETINTERFACE, &setting) < 0) return -errno;
    pipe->alternate = alternate;
    return 0;
}

int usb_control(const UsbPipe* pipe, int type, int request, int value, int index, void* bytes, int length, int timeout_ms) {
    usbdevfs_ctrltransfer control{
        static_cast<uint8_t>(type), static_cast<uint8_t>(request), static_cast<uint16_t>(value),
        static_cast<uint16_t>(index), static_cast<uint16_t>(length), static_cast<unsigned>(timeout_ms), bytes,
    };
    const int result = ioctl(pipe->fd, USBDEVFS_CONTROL, &control);
    return result < 0 ? -errno : result;
}

int usb_speed(const UsbPipe* pipe) {
    const int speed = ioctl(pipe->fd, USBDEVFS_GET_SPEED, 0);
    return speed > 0 ? speed : 0;
}

int usb_clear_halt(const UsbPipe* pipe, int endpoint) {
    unsigned address = static_cast<unsigned>(endpoint);
    return ioctl(pipe->fd, USBDEVFS_CLEAR_HALT, &address) == 0 ? 0 : -errno;
}

int usb_prepare(UsbPipe* pipe, int endpoint, int packet_bytes, int packet_count, int request_count) {
    if (packet_bytes <= 0 || packet_bytes > 1024 * 1024 || packet_count < 0 ||
        packet_count > 32 || request_count <= 0 || request_count > kMaxRequests ||
        (packet_count > 0 && packet_bytes > 49152)) return -EINVAL;

    pipe->packet_bytes = packet_bytes;
    pipe->packets_per_request = packet_count;
    pipe->request_count = request_count;
    pipe->request_bytes = packet_bytes * (packet_count == 0 ? 1 : packet_count);
    for (int index = 0; index < request_count; ++index) {
        auto* request = &pipe->requests[index];
        const size_t urb_bytes = sizeof(usbdevfs_urb) + packet_count * sizeof(usbdevfs_iso_packet_desc);
        request->urb = static_cast<usbdevfs_urb*>(calloc(1, urb_bytes));
        request->data = static_cast<unsigned char*>(malloc(pipe->request_bytes));
        if (request->urb == nullptr || request->data == nullptr) return -ENOMEM;

        request->urb->endpoint = static_cast<unsigned char>(endpoint);
        request->urb->type = packet_count == 0 ? USBDEVFS_URB_TYPE_BULK : USBDEVFS_URB_TYPE_ISO;
        request->urb->buffer = request->data;
        request->urb->buffer_length = pipe->request_bytes;
        request->urb->number_of_packets = packet_count;
        request->urb->flags = packet_count == 0 ? 0 : USBDEVFS_URB_ISO_ASAP;
        for (int packet = 0; packet < packet_count; ++packet) {
            request->urb->iso_frame_desc[packet].length = packet_bytes;
        }
    }
    return 0;
}

int usb_replenish(UsbPipe* pipe) {
    for (int index = 0; index < pipe->request_count; ++index) {
        auto* request = &pipe->requests[index];
        if (request->pending) continue;
        if (ioctl(pipe->fd, USBDEVFS_SUBMITURB, request->urb) < 0) {
            // Drain requests already accepted by the kernel, then retry this idle buffer.
            return errno == EAGAIN || errno == EINTR ? 1 : -errno;
        }
        request->pending = true;
    }
    return 0;
}

int usb_reap(UsbPipe* pipe, UsbRequest** request, int timeout_ms) {
    pollfd wait{pipe->fd, POLLOUT, 0};
    const int ready = poll(&wait, 1, timeout_ms);
    if (ready < 0) return errno == EINTR ? 0 : -errno;
    if (ready == 0) return 0;

    void* completion = nullptr;
    if (ioctl(pipe->fd, USBDEVFS_REAPURBNDELAY, &completion) < 0) {
        if (errno == EINTR) return 0;
        if (errno != EAGAIN) return -errno;
        return (wait.revents & (POLLERR | POLLHUP | POLLNVAL)) == 0 ? 0 : -ENODEV;
    }
    for (int index = 0; index < pipe->request_count; ++index) {
        auto* candidate = &pipe->requests[index];
        if (candidate->urb == completion && candidate->pending) {
            candidate->pending = false;
            *request = candidate;
            return 1;
        }
    }
    return -EPROTO;
}

void usb_quiesce(UsbPipe* pipe) {
    if (pipe->fd < 0) return;
    for (int index = 0; index < pipe->request_count; ++index) {
        const auto* request = &pipe->requests[index];
        if (request->pending) ioctl(pipe->fd, USBDEVFS_DISCARDURB, request->urb);
    }
    for (int reaped = 0; reaped < pipe->request_count; ++reaped) {
        void* completion = nullptr;
        if (ioctl(pipe->fd, USBDEVFS_REAPURBNDELAY, &completion) < 0) break;
        for (int index = 0; index < pipe->request_count; ++index) {
            auto* request = &pipe->requests[index];
            if (request->urb == completion) request->pending = false;
        }
    }
}

void usb_close(UsbPipe* pipe) {
    if (pipe->fd >= 0) {
        usb_quiesce(pipe);
        if (pipe->claimed) {
            if (pipe->alternate != 0) usb_alternate(pipe, 0);
            int held_control = pipe->claimed_control_interface;
            if (held_control < 0 && prepare_control_reprobe(pipe)) held_control = pipe->original_control_interface;
            ioctl(pipe->fd, USBDEVFS_RELEASEINTERFACE, &pipe->interface_id);
            if (held_control >= 0) ioctl(pipe->fd, USBDEVFS_RELEASEINTERFACE, &held_control);
            if (pipe->kernel_handoff) reconnect_kernel(pipe);
            else reconnect_if_unbound(pipe->fd, pipe->original_control_interface);
        }
        close(pipe->fd);
        pipe->fd = -1;
    }
    for (int index = 0; index < pipe->request_count; ++index) {
        if (pipe->scrub && pipe->requests[index].data != nullptr) {
            clear_sensitive_bytes(pipe->requests[index].data, pipe->request_bytes);
        }
        free(pipe->requests[index].data);
        free(pipe->requests[index].urb);
        pipe->requests[index] = {};
    }
    pipe->request_count = 0;
}

int64_t monotonic_nanos() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);
    return static_cast<int64_t>(time.tv_sec) * 1000000000 + time.tv_nsec;
}

void clear_sensitive_bytes(unsigned char* bytes, size_t length) {
    volatile unsigned char* cursor = bytes;
    for (size_t index = 0; index < length; ++index) cursor[index] = 0;
}
