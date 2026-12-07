package com.yunsmall.usbipdcpp

internal class TunnelRecovery {
    private var previousRx: Long? = null
    private var failures = 0
    private var retryAt = 0L
    private var cooldown = 30_000L

    fun shouldRestart(now: Long, reachedPeer: Boolean, rx: Long?): Boolean {
        val receiving = rx != null && previousRx != null && rx > previousRx!!
        previousRx = rx
        if (reachedPeer || receiving) {
            failures = 0
            cooldown = 30_000L
            return false
        }
        failures++
        if (failures < 3 || now < retryAt) return false
        failures = 0
        previousRx = null
        retryAt = now + cooldown
        cooldown = (cooldown * 2).coerceAtMost(120_000L)
        return true
    }
}
