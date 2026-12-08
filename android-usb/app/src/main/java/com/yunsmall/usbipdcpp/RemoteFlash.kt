package com.yunsmall.usbipdcpp

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import kotlin.concurrent.thread

/** Only an accepted, validated job may borrow a shared probe. Its lifetime is independent of HTTP. */
internal class RemoteFlash(private val usb: UsbManager, private val exported: (String)->Boolean,
                           private val shared: (UsbDevice)->Boolean, private val imported: (String)->Boolean,
                           private val publish: (String)->Unit) {
    class Rejected(val status: Int, message: String) : Exception(message)
    private data class Job(val peer: String, val digest: String, val probe: String, val format: String,
                           var state: String = "running", var message: String = "正在识别目标")
    private var target: UsbDevice? = null
    private var lease = ""
    private var candidate: UsbDevice? = null
    private var borrowed: UsbDevice? = null
    private var working: UsbDevice? = null
    private fun same(a:UsbDevice?, b:UsbDevice?) = a!=null && b!=null && a.deviceId==b.deviceId && a.deviceName==b.deviceName
    private val jobs = linkedMapOf<String,Job>()
    private var busy = false
    @Synchronized fun selected(d: UsbDevice) = same(target,d) || same(borrowed,d)
    @Synchronized fun choose(d: UsbDevice?, enable: Boolean): Boolean {
        if (same(working,d)) return false
        if (!enable && !same(target,d)) {
            if (same(candidate,d)) { candidate=null; if (target==null) lease="" }
            return true
        }
        if (busy) return false
        if (enable && (d == null || !d.isFlashProbe())) return false
        candidate = null
        target = if (enable) d else null
        lease = UUID.randomUUID().toString()
        return true
    }
    @Synchronized fun detached(d: UsbDevice) {
        if (same(target,d)) { target = null; lease = "" }
        if (same(candidate,d)) { candidate = null; lease = "" }
        if (same(borrowed,d)) borrowed = null
    }
    @Synchronized fun probe(): JSONObject {
        if (busy) throw Rejected(409,"已有烧录任务正在运行")
        val d = target ?: run {
            val available = usb.deviceList.values.filter { it.isFlashProbe() && shared(it) && exported(it.deviceName) }
            if (available.isEmpty()) throw Rejected(409,"请先把 ST-LINK/V2 共享给电脑")
            if (available.size>1) throw Rejected(409,"发现多个共享烧录器，请在手机上为其中一只选择「远程烧录」")
            available.single().also {
                if (!same(candidate,it) || lease.isEmpty()) {
                    candidate=it
                    lease=UUID.randomUUID().toString()
                }
            }
        }
        if (target!=null && exported(d.deviceName)) throw Rejected(409,"正在释放该烧录器的 USB/IP 连接，请稍后重试")
        if (!usb.hasPermission(d)) throw Rejected(409,"请在手机上允许访问烧录器")
        return JSONObject().put("probe",lease).put("model","ST-LINK/V2").put("device",d.deviceId)
    }
    @Synchronized fun status(peer: String,id: String): JSONObject {
        val j=jobs[id]?.takeIf { it.peer==peer } ?: throw Rejected(404,"未找到此任务")
        return JSONObject().put("state",j.state).put("message",j.message).put("sha256",j.digest)
    }
    @Synchronized fun submit(peer: String,id: String,expected: String,format: String,digest: String,raw: ByteArray): JSONObject {
        require(UUID.fromString(id).toString()==id && digest.matches(Regex("[0-9a-f]{64}")))
        require(MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) } == digest) { "固件传输校验失败" }
        jobs[id]?.let { j ->
            if (j.peer!=peer || j.probe!=expected || j.format!=format || j.digest!=digest) throw Rejected(409,"任务标识冲突")
            return status(peer,id)
        }
        if (busy) throw Rejected(409,"已有烧录任务正在运行")
        if (probe().getString("probe")!=expected) throw Rejected(409,"烧录器已更换，请重新选择")
        val automatic=target==null
        val device=target ?: checkNotNull(candidate)
        val wasImported=automatic && imported(device.deviceName)
        val image=FlashImage.parse(raw,format)
        working=device
        if (automatic) borrowed=device
        val job=Job(peer,digest,expected,format)
        if(jobs.size>=32) jobs.remove(jobs.keys.first())
        jobs[id]=job
        busy=true
        thread(name="RemoteDock ST-LINK") {
            fun report(message:String) { synchronized(this) { job.message=message }; publish(message) }
            fun state() = when {
                !same(usb.deviceList[device.deviceName],device) -> ProbeState.MISSING
                !exported(device.deviceName) -> ProbeState.LOCAL
                imported(device.deviceName) -> ProbeState.IMPORTED
                else -> ProbeState.EXPORTED
            }
            val restore=if (!automatic) null else if (wasImported) ProbeState.IMPORTED else ProbeState.EXPORTED
            val result=runFlashJob(restore,::state,{ synchronized(this) { borrowed=null } },::report) {
                val connection=usb.openDevice(device) ?: error("无法独占打开烧录器")
                try { StLinkFlash(AndroidProbe(device,connection)).run(image,::report) }
                finally { connection.close() }
            }
            synchronized(this) { job.state=result.state; job.message=result.message; working=null; busy=false }
            publish(result.message)
        }
        return status(peer,id)
    }
}
