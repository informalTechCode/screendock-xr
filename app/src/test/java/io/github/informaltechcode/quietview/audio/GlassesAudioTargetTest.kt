// SPDX-License-Identifier: MIT
package io.github.informaltechcode.quietview.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesAudioTargetTest {
    @Test fun acceptsNamedAuraUsbPlaybackDevices() {
        assertTrue(isAuraOutput(true, AudioDeviceInfo.TYPE_USB_DEVICE, "XREAL AURA"))
        assertTrue(isAuraOutput(true, AudioDeviceInfo.TYPE_USB_HEADSET, " USB-Audio - XREAL Aura "))
    }

    @Test fun rejectsPuckAndOtherBuiltInSpeakers() {
        assertFalse(isAuraOutput(true, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Android XR Puck"))
        assertFalse(isAuraOutput(true, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "XREAL AURA"))
    }

    @Test fun rejectsOtherUsbDevicesAndCaptureInputs() {
        assertFalse(isAuraOutput(true, AudioDeviceInfo.TYPE_USB_HEADSET, "DJI Pocket 3"))
        assertFalse(isAuraOutput(true, AudioDeviceInfo.TYPE_USB_DEVICE, "Android XR Puck"))
        assertFalse(isAuraOutput(false, AudioDeviceInfo.TYPE_USB_DEVICE, "XREAL AURA"))
    }

    @Test fun onlyExactPuckSpeakerCanBeCheckedAsTheSystemMediaRoute() {
        assertTrue(isPuckMediaOutput(true, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Android XR Puck"))
        assertFalse(isPuckMediaOutput(true, AudioDeviceInfo.TYPE_TELEPHONY, "Android XR Puck"))
        assertFalse(isPuckMediaOutput(true, AudioDeviceInfo.TYPE_USB_HEADSET, "DJI Pocket 3"))
        assertFalse(isPuckMediaOutput(true, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone"))
    }
}
