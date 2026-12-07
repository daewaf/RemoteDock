package com.yunsmall.usbipdcpp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbExportAttemptsTest {
    @Test fun permissionPromptDoesNotBlockALateGrant() {
        val attempts = UsbExportAttempts()
        assertTrue(attempts.requestOnce("device"))
        assertFalse(attempts.requestOnce("device"))
        assertTrue(attempts.canBind("device", 65000))
        attempts.retain(emptySet())
        assertTrue(attempts.requestOnce("device"))
    }

    @Test fun temporaryErrorsBackOffWithoutDelayingOtherDevices() {
        val attempts = UsbExportAttempts()
        var now = 1000L
        for (delay in listOf(2000L, 4000L, 8000L, 16000L, 30000L, 30000L)) {
            attempts.failed("busy", now, true)
            assertTrue(attempts.canBind("other", now))
            assertFalse(attempts.canBind("busy", now + delay - 1))
            now += delay
            assertTrue(attempts.canBind("busy", now))
        }
        attempts.bound("busy")
        attempts.failed("busy", now, true)
        assertTrue(attempts.canBind("busy", now + 2000))
    }

    @Test fun unsupportedDeviceWaitsUntilReattached() {
        val attempts = UsbExportAttempts()
        attempts.failed("device", 1000, false)
        attempts.retain(setOf("device", "other"))
        assertFalse(attempts.canBind("device", 900000))
        attempts.retain(setOf("other"))
        assertTrue(attempts.canBind("device", 900001))
    }
}
