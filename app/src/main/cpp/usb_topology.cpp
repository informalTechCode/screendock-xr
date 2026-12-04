// SPDX-License-Identifier: MIT
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <stddef.h>
#include <sys/ioctl.h>

extern "C" JNIEXPORT jintArray JNICALL
Java_io_github_informaltechcode_quietview_capture_NativeUsbTopology_readPorts(
        JNIEnv *env, jobject, jint fd, jint bus, jint number) {
    usbdevfs_conninfo_ex info{};
    if (fd < 0 || ioctl(fd, USBDEVFS_CONNINFO_EX(sizeof(info)), &info) != 0) return nullptr;
    if (info.busnum != static_cast<unsigned>(bus) || info.devnum != static_cast<unsigned>(number) ||
        info.num_ports == 0 || info.num_ports > sizeof(info.ports) ||
        info.size < offsetof(usbdevfs_conninfo_ex, ports) + info.num_ports) return nullptr;
    jint ports[sizeof(info.ports)];
    for (int i = 0; i < info.num_ports; ++i) {
        if (info.ports[i] == 0) return nullptr;
        ports[i] = info.ports[i];
    }
    jintArray result = env->NewIntArray(info.num_ports);
    if (result) env->SetIntArrayRegion(result, 0, info.num_ports, ports);
    return result;
}
