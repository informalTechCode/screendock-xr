// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.IOException

/** Binding an abstract local socket makes a permission dialog exclusive across the matching viewers. */
internal class UsbPromptLease private constructor(private val socket: LocalSocket) : AutoCloseable {
    override fun close() {
        try { socket.close() } catch (_: IOException) { /* Already closed. */ }
    }

    companion object {
        fun address(packageName: String, userSerial: Long): String {
            val debug = if (packageName.endsWith(".debug")) ".debug" else ""
            return "io.github.informaltechcode.quietview$debug.usb_permission.$userSerial"
        }

        fun tryAcquire(address: String): UsbPromptLease? {
            val socket = LocalSocket()
            return try {
                socket.bind(LocalSocketAddress(address))
                UsbPromptLease(socket)
            } catch (_: IOException) {
                try { socket.close() } catch (_: IOException) { /* Bind did not complete. */ }
                null
            }
        }
    }
}
