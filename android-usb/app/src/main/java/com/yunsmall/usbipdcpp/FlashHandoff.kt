package com.yunsmall.usbipdcpp

internal enum class ProbeState { MISSING, LOCAL, EXPORTED, IMPORTED }
internal data class FlashResult(val state:String, val message:String)

internal fun waitForProbe(timeout:Long, condition:()->Boolean):Boolean {
    val start=System.nanoTime()
    while (!condition()) {
        if ((System.nanoTime()-start)/1_000_000>=timeout) return false
        Thread.sleep(100)
    }
    return true
}

/** The reservation is owned by the phone job, including when its HTTP client goes away. */
internal fun runFlashJob(
    restore: ProbeState?, state:()->ProbeState, release:()->Unit,
    report:(String)->Unit, wait:(Long,()->Boolean)->Boolean = ::waitForProbe, program:()->String
):FlashResult {
    val start=System.nanoTime()
    val written=try {
        if (restore!=null) {
            report("正在从 USB/IP 释放烧录器")
            check(wait(12_000) { state() in listOf(ProbeState.LOCAL,ProbeState.MISSING) }) { "烧录器未能释放" }
        }
        check(state()==ProbeState.LOCAL) { "烧录器已拔出或仍在共享" }
        val message=program()
        FlashResult("done",message+"（耗时 "+(System.nanoTime()-start)/1_000_000+" ms）")
    } catch (e:Exception) { FlashResult("failed","烧录失败："+(e.localizedMessage ?: e.javaClass.simpleName)) }
    finally { release() }
    if (restore==null) return written
    report(written.message+"，正在恢复共享")
    fun ready(s:ProbeState) = s==ProbeState.IMPORTED || (s==ProbeState.EXPORTED && restore==ProbeState.EXPORTED)
    val restored=runCatching { wait(15_000) { state().let { it==ProbeState.MISSING || ready(it) } } && ready(state()) }.getOrDefault(false)
    val suffix=when {
        !restored -> "；共享尚未恢复，请检查设备连接"
        restore==ProbeState.IMPORTED -> "；电脑已重新接入烧录器"
        else -> "；烧录器已重新共享"
    }
    return FlashResult(if (!restored && written.state=="done") "restore-pending" else written.state,written.message+suffix)
}
