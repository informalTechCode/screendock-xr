// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.capture

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureReleaseTest {
    @Test fun releaseWaitsForBothWorkersEvenWhenTransportShutdownExceedsTwoSeconds() {
        val mode = VideoMode(VideoFormat.MJPEG, 2, 2, 333_333, 1, 0, true, 1, 1,
            0, 0x0110, 0L, emptyList(), 1f, false)
        val session = UvcSession(0L, mode, UsbSpeed.UNKNOWN, false, 0L, frameCapacity = 0, reservation = 0L)
        // Drive the same completion callbacks issued by the transport and decoder without opening a USB device.
        val workerStopped = UvcSession::class.java.getDeclaredMethod("workerStopped").apply { isAccessible = true }
        session.close()
        workerStopped.invoke(session)
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val waiter = thread(isDaemon = true) {
            started.countDown()
            session.awaitStopped()
            released.countDown()
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse("Reported release before the transport stopped", released.await(2500, TimeUnit.MILLISECONDS))
        } finally {
            workerStopped.invoke(session)
        }
        assertTrue("Release was not reported after both workers stopped", released.await(5, TimeUnit.SECONDS))
        waiter.join()
    }
}
