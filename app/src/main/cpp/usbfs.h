// SPDX-License-Identifier: MIT
#pragma once

#include <linux/usbdevice_fs.h>
#include <stddef.h>
#include <stdint.h>

constexpr int kMaxRequests = 8;
constexpr int kPressurePollMillis = 4;
constexpr int kKernelVideoClaim = 2001;
constexpr int kKernelAudioClaim = 2002;

enum class UsbHandoff { None, VideoStreaming, AudioStreaming };

struct UsbRequest {
    usbdevfs_urb* urb;
    unsigned char* data;
    bool pending;
};

struct UsbPipe {
    int fd;
    int interface_id;
    int alternate;
    int packet_bytes;
    int packets_per_request;
    int request_count;
    int request_bytes;
    int original_control_interface;
    int claimed_control_interface;
    bool claimed;
    bool scrub;
    bool kernel_handoff;
    UsbHandoff reprobe_control;
    UsbRequest requests[kMaxRequests];
};

int usb_claim(UsbPipe* pipe, int fd, int interface_id, int control_interface, UsbHandoff handoff,
              bool reprobe_control = false);
int usb_claim_audio_clock(UsbPipe* pipe, int control_interface);
int usb_verify_claim(const UsbPipe* pipe);
int usb_alternate(UsbPipe* pipe, int alternate);
int usb_control(const UsbPipe* pipe, int type, int request, int value, int index,
                void* bytes, int length, int timeout_ms = 700);
int usb_speed(const UsbPipe* pipe);
int usb_clear_halt(const UsbPipe* pipe, int endpoint);
int usb_prepare(UsbPipe* pipe, int endpoint, int packet_bytes, int packet_count, int request_count);
// Returns 0 when all requests are pending, 1 on temporary submission pressure, or a negative errno.
int usb_replenish(UsbPipe* pipe);
int usb_reap(UsbPipe* pipe, UsbRequest** request, int timeout_ms);
void usb_quiesce(UsbPipe* pipe);
void usb_close(UsbPipe* pipe);
int64_t monotonic_nanos();
void clear_sensitive_bytes(unsigned char* bytes, size_t length);

inline uint16_t little16(const unsigned char* bytes) {
    return static_cast<uint16_t>(bytes[0] | static_cast<unsigned>(bytes[1]) << 8);
}

inline uint32_t little32(const unsigned char* bytes) {
    return static_cast<uint32_t>(little16(bytes)) | static_cast<uint32_t>(little16(bytes + 2)) << 16;
}

inline void store32(unsigned char* bytes, uint32_t value) {
    for (int i = 0; i < 4; ++i) bytes[i] = static_cast<unsigned char>(value >> (8 * i));
}
