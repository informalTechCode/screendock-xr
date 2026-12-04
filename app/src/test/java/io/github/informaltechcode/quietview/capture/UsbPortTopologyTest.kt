// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbPortTopologyTest {
    private val host = "../../devices/platform/soc/a400000.ssusb/a400000.dwc3/xhci-hcd.3.auto"
    private val card = UsbAttachmentAddress.parse("/dev/bus/usb/004/005")!!

    @Test fun identicalCardsStayOnTheirPortsAcrossDeviceAndBusRenumbering() {
        val before = card.attachedPort({ path ->
            assertEquals("/sys/dev/char/189:388", path)
            "$host/usb4/4-1/4-1.4"
        }, { root ->
            assertEquals("/sys/dev/char/189:384", root)
            "5000"
        })
        val other = card.attachedPort({ "$host/usb4/4-1/4-1.1" }, { "5000" })
        val replug = UsbAttachmentAddress.parse("/dev/bus/usb/006/009")!!
        val after = replug.attachedPort({ path ->
            assertEquals("/sys/dev/char/189:648", path)
            "$host/usb6/6-1/6-1.4"
        }, { "10000" })
        assertEquals("platform/soc/a400000.ssusb/a400000.dwc3/xhci-hcd.3.auto/superspeed/1.4", before)
        assertNotEquals(before, other)
        assertEquals(before, after)
        assertEquals(before, replug.grantedPort(intArrayOf(1, 4), { "$host/usb6" }, { "10000" }))
    }

    @Test fun identicalChainsOnDifferentControllersOrCompanionRootHubsRemainDistinct() {
        val superspeed = card.attachedPort({ "$host/usb4/4-1/4-1.4" }, { "5000" })
        assertNotEquals(superspeed, card.attachedPort({ "$host/usb4/4-1/4-1.4" }, { "480" }))
        assertNotEquals(superspeed, card.attachedPort({ "${host}other/usb4/4-1/4-1.4" }, { "5000" }))
    }

    @Test fun unavailableSysfsNeedsAGrantedDescriptorAndKeepsFallbackBusScoped() {
        val noLink: (String) -> String? = { null }
        assertNull(card.attachedPort(noLink) { error("No attachment link") })
        val ports = intArrayOf(1, 4)
        assertEquals("usb4/1.4", card.grantedPort(ports, noLink) { error("No root link") })
        assertEquals("usb6/1.4", UsbAttachmentAddress(6, 9).grantedPort(ports, noLink, noLink))
        val hostAndBus = card.attachedPort({ "$host/usb4/4-1/4-1.4" }, noLink)
        assertEquals("platform/soc/a400000.ssusb/a400000.dwc3/xhci-hcd.3.auto/usb4/1.4", hostAndBus)
        assertEquals(hostAndBus, card.grantedPort(ports, { "$host/usb4" }, noLink))
        assertNotEquals(hostAndBus, card.attachedPort({ "${host}other/usb4/4-1/4-1.4" }, noLink))
    }

    @Test fun malformedOrUnrelatedSysfsLinksAndNonAttachmentPathsAreRejected() {
        for (name in listOf("/dev/bus/usb/004/001", "/dev/bus/usb/004/128", "/dev/bus/usb/000/005",
                "/dev/bus/usb/004/005/extra", "/dev/bus/usb/../005")) {
            assertNull(name, UsbAttachmentAddress.parse(name))
        }
        for (target in listOf("$host/usb5/5-1/5-1.4", "$host/usb4/4-1/4-2.4",
                "$host/usb4/4-1/4-1.4:1.0", "$host/usb4/4-0", "$host/usb4/4-256",
                "$host/../usb4/4-1", "$host/usb4", "$host/usb4/4-1/")) {
            assertNull(target, card.attachedPort({ target }, { "5000" }))
        }
        for (ports in listOf(intArrayOf(), intArrayOf(0), intArrayOf(256), IntArray(8) { 1 })) {
            assertNull(card.grantedPort(ports, { null }, { null }))
        }
    }
}
