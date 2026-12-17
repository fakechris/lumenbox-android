package com.lumenopen.lumenbox.app.compat

import android.app.KeyguardManager
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.security.DeviceAuthCapabilityProbe
import com.lumenopen.lumenbox.security.DeviceAuthCapability
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StepUpCapabilityOnDeviceTest {
    @Suppress("DEPRECATION")
    @Test
    fun androidNineWithPinAndNoEnrolledFingerprintsUsesDeviceCredential() {
        assumeTrue(Build.VERSION.SDK_INT == Build.VERSION_CODES.P)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        val fingerprints = context.getSystemService(FingerprintManager::class.java)
        assumeTrue(fingerprints?.isHardwareDetected == true)
        assumeFalse(requireNotNull(fingerprints).hasEnrolledFingerprints())
        assertEquals(DeviceAuthCapability.DEVICE_CREDENTIAL_ONLY, DeviceAuthCapabilityProbe.probe(context))
    }
}
