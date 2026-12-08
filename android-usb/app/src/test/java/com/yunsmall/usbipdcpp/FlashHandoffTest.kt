package com.yunsmall.usbipdcpp

import org.junit.Assert.*
import org.junit.Test

class FlashHandoffTest {
    private class Rig(var initial:ProbeState=ProbeState.IMPORTED) {
        var state=initial
        var afterRelease=initial
        var disconnects=true
        var fail=false
        var writes=0
        var releases=0
        val changes=mutableListOf<String>()
        fun download()=runFlashJob(initial,{state},{
            releases++
            state=afterRelease
        },changes::add,{ timeout,ready ->
            if(timeout==12_000L && disconnects) state=ProbeState.LOCAL
            ready()
        }) {
            assertEquals(ProbeState.LOCAL,state)
            writes++
            if(fail) error("回读失败")
            "回读成功"
        }
    }

    @Test fun successRestoresImportedProbe() {
        val r=Rig()
        assertEquals("done",r.download().state)
        assertEquals(1,r.writes)
        assertEquals(1,r.releases)
        assertEquals(ProbeState.IMPORTED,r.state)
    }
    @Test fun verificationFailureStillRestores() {
        val r=Rig();r.fail=true
        val result=r.download()
        assertEquals("failed",result.state)
        assertTrue(result.message.contains("回读失败"))
        assertEquals(ProbeState.IMPORTED,r.state)
        assertEquals(1,r.writes)
    }
    @Test fun occupiedProbeIsNeverWritten() {
        val r=Rig();r.disconnects=false
        assertEquals("failed",r.download().state)
        assertEquals(0,r.writes)
        assertEquals(1,r.releases)
    }
    @Test fun unplugBeforeWriteStopsJob() {
        var writes=0
        val result=runFlashJob(ProbeState.IMPORTED,{ProbeState.MISSING},{},{},{_,test->test()}) {
            writes++; "unexpected"
        }
        assertEquals("failed",result.state)
        assertEquals(0,writes)
    }
    @Test fun exportedIsNotConfirmationOfWindowsReattach() {
        val r=Rig();r.afterRelease=ProbeState.EXPORTED
        assertEquals("restore-pending",r.download().state)
        assertEquals(1,r.writes)
        val exportOnly=Rig(ProbeState.EXPORTED)
        assertEquals("done",exportOnly.download().state)
    }
}
