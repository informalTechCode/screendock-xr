// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.IOException

internal object UsbPortTopology {
    /** Some kernels expose this individual sysfs link before Android grants USB access. */
    fun attachedPort(device: UsbDevice): String? =
        UsbAttachmentAddress.parse(device.deviceName)?.attachedPort(::readLink, ::rootSpeed)

    /** Read metadata from the selected device only; never request permission or claim an interface. */
    fun portPath(manager: UsbManager, device: UsbDevice): String? {
        val address = UsbAttachmentAddress.parse(device.deviceName) ?: return null
        address.attachedPort(::readLink, ::rootSpeed)?.let { return it }
        return try {
            if (!manager.hasPermission(device)) return null
            val connection = manager.openDevice(device) ?: return null
            try {
                val ports = NativeUsbTopology.readPorts(connection.fileDescriptor, address.bus, address.number)
                    ?: return null
                address.grantedPort(ports, ::readLink, ::rootSpeed)
            } finally {
                connection.close()
            }
        } catch (_: RuntimeException) {
            // A detach or permission revocation can race the new file descriptor.
            null
        }
    }

    private fun readLink(path: String): String? = try {
        Os.readlink(path)
    } catch (_: ErrnoException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun rootSpeed(root: String): String? = try {
        File(root, "speed").bufferedReader().use { it.readLine() }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

internal data class UsbAttachmentAddress(val bus: Int, val number: Int) {
    // Linux USB device nodes use major 189, with 128 consecutive minors per host bus.
    private val rootLink get() = "/sys/dev/char/189:${(bus - 1) * 128}"
    private val deviceLink get() = "/sys/dev/char/189:${(bus - 1) * 128 + number - 1}"

    fun attachedPort(readLink: (String) -> String?, rootSpeed: (String) -> String?): String? {
        val target = readLink(deviceLink)?.let(::kernelDevicePath) ?: return null
        val marker = "/usb$bus/"
        val root = target.indexOf(marker)
        if (root <= 0) return null
        val hierarchy = target.substring(root + marker.length).split('/')
        val ports = mutableListOf<Int>()
        for (node in hierarchy) {
            val port = node.substringAfterLast('.').substringAfterLast('-').toIntOrNull() ?: return null
            if (port !in 1..255 || ports.size >= 7) return null
            ports += port
            if (node != "$bus-${ports.joinToString(".")}") return null
        }
        return portKey(target.substring(0, root), rootSpeed(rootLink), ports.joinToString("."))
    }

    fun grantedPort(ports: IntArray, readLink: (String) -> String?, rootSpeed: (String) -> String?): String? {
        if (ports.isEmpty() || ports.size > 7 || ports.any { it !in 1..255 }) return null
        val root = readLink(rootLink)?.let(::kernelDevicePath)
        val host = root?.takeIf { it.endsWith("/usb$bus") }?.substringBeforeLast('/')
        return portKey(host, host?.let { rootSpeed(rootLink) }, ports.joinToString("."))
    }

    private fun portKey(host: String?, speed: String?, ports: String): String {
        // xHCI exposes separate USB 2 and SuperSpeed root hubs beneath the same controller.
        val mbps = speed?.trim()?.toDoubleOrNull()
        val rootKind = when {
            mbps == null || !mbps.isFinite() || mbps <= 0 -> null
            mbps <= 480 -> "usb2-or-earlier"
            else -> "superspeed"
        }
        if (host != null) return "$host/${rootKind ?: "usb$bus"}/$ports"
        return "usb$bus/$ports"
    }

    private fun kernelDevicePath(link: String): String? {
        val path = when {
            link.startsWith("../../devices/") -> link.substringAfter("../../devices/")
            link.startsWith("/sys/devices/") -> link.substringAfter("/sys/devices/")
            else -> return null
        }
        return path.takeIf { it.split('/').none { part -> part.isEmpty() || part == "." || part == ".." } }
    }

    companion object {
        private val deviceNode = Regex("/dev/bus/usb/([0-9]{3})/([0-9]{3})")

        fun parse(name: String): UsbAttachmentAddress? {
            val match = deviceNode.matchEntire(name) ?: return null
            val bus = match.groupValues[1].toInt()
            val number = match.groupValues[2].toInt()
            return if (bus > 0 && number in 2..127) UsbAttachmentAddress(bus, number) else null
        }
    }
}

private object NativeUsbTopology {
    init { System.loadLibrary("screendock_xr_usb") }
    external fun readPorts(fd: Int, bus: Int, number: Int): IntArray?
}
