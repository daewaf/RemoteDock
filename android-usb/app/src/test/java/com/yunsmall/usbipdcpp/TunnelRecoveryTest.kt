package com.yunsmall.usbipdcpp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelRecoveryTest {
    @Test fun repeatedFailuresRestartAndBackOff() {
        val policy = TunnelRecovery()
        assertFalse(policy.shouldRestart(0, false, 12))
        assertFalse(policy.shouldRestart(8000, false, 12))
        assertTrue(policy.shouldRestart(16000, false, 12))
        for (time in listOf(24000L, 32000L, 40000L)) assertFalse(policy.shouldRestart(time, false, null))
        assertTrue(policy.shouldRestart(48000, false, null))
    }

    @Test fun fileOrUsbTrafficPreventsRestart() {
        val policy = TunnelRecovery()
        for (i in 0L..12) assertFalse(policy.shouldRestart(i * 8000, false, i * 100))
        assertFalse(policy.shouldRestart(104000, false, 1200))
        assertFalse(policy.shouldRestart(112000, true, 1200))
        assertFalse(policy.shouldRestart(120000, false, 1200))
        assertFalse(policy.shouldRestart(128000, false, 1200))
    }
}
