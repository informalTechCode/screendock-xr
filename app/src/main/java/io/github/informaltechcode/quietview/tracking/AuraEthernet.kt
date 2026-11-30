// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.tracking

import android.content.Context
import android.hardware.usb.UsbDevice
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

internal fun isAura(device: UsbDevice) = device.vendorId == 0x3318 && device.productId == 0x043a

internal class AuraNetworkUnavailable : IOException()

/** Opens only the glasses' link-local control and IMU streams, with no default-network fallback. */
internal class AuraEthernet(context: Context) : AutoCloseable {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val address = InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 2, 1))
    private val control = Socket()
    private val reports = Socket()
    private lateinit var controlFrames: AuraFrames
    private lateinit var reportFrames: AuraFrames

    @Suppress("DEPRECATION") // One snapshot for an explicitly selected device. The bound sockets fail if the link drops.
    fun open() {
        val connectivity = manager ?: throw AuraNetworkUnavailable()
        val link = connectivity.allNetworks.filter { network ->
            val properties = connectivity.getLinkProperties(network)
            val capabilities = connectivity.getNetworkCapabilities(network)
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                properties?.routes?.any { route ->
                    !route.hasGateway() && route.destination.prefixLength >= 16 && route.matches(address)
                } == true
        }.singleOrNull() ?: throw AuraNetworkUnavailable()
        bind(control, link, 52999)
        bind(reports, link, 52998)
        controlFrames = AuraFrames(control.getInputStream())
        reportFrames = AuraFrames(reports.getInputStream())
    }

    private fun bind(socket: Socket, network: Network, port: Int) {
        network.bindSocket(socket)
        socket.soTimeout = 45
        socket.connect(InetSocketAddress(address, port), 1200)
    }

    fun sample(): ImuSample? = reportFrames.next()?.let(reportFrames::sample)

    fun send(command: AuraInputControl.Command) = control.getOutputStream().write(command.bytes)

    fun readReply(input: AuraInputControl) {
        controlFrames.next()?.let { input.reply(it, controlFrames, System.nanoTime()) }
    }

    override fun close() {
        runCatching { control.close() }
        runCatching { reports.close() }
    }
}
