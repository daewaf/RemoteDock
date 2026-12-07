package com.yunsmall.usbipdcpp

/** USB 授权按每次接入请求一次，已授权设备的临时打开失败单独退避。 */
internal class UsbExportAttempts {
    private val requested = mutableSetOf<String>()
    private data class Retry(val delay: Long, val at: Long)
    private val retries = mutableMapOf<String, Retry>()

    fun retain(devices: Set<String>) {
        requested.retainAll(devices)
        retries.keys.retainAll(devices)
    }

    fun reset(name:String) { requested.remove(name); retries.remove(name) }

    fun requestOnce(name: String) = requested.add(name)
    fun canBind(name: String, now: Long) = (retries[name]?.at ?: 0L) <= now
    fun bound(name: String) { retries.remove(name) }

    fun failed(name: String, now: Long, temporary: Boolean) {
        val delay = ((retries[name]?.delay ?: 1000L) * 2).coerceAtMost(30000L)
        retries[name] = Retry(delay, if (temporary) now + delay else Long.MAX_VALUE)
    }
}
