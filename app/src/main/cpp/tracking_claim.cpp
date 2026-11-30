// SPDX-License-Identifier: MIT
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <string.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_informaltechcode_quietview_tracking_TrackingUsbNative_detachHidAndClaim(
        JNIEnv*, jobject, jint fd, jint number) {
    if (fd < 0 || number < 0 || number > 255) return JNI_FALSE;
    usbdevfs_disconnect_claim request{};
    request.interface = static_cast<unsigned int>(number);
    request.flags = USBDEVFS_DISCONNECT_CLAIM_IF_DRIVER;
    memcpy(request.driver, "usbhid", sizeof("usbhid"));
    // The atomic driver-name restriction rejects a userspace usbfs holder or any other kernel driver.
    return ioctl(fd, USBDEVFS_DISCONNECT_CLAIM, &request) == 0 ? JNI_TRUE : JNI_FALSE;
}
