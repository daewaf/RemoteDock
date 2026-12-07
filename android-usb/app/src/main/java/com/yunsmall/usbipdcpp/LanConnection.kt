package com.yunsmall.usbipdcpp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.yunsmall.usbipdcpp.ui.ipv4

private fun privateAddress(text: String): Boolean {
    val ip = ipv4(text) ?: return false
    return ip ushr 24 == 10 || ip ushr 20 == 0xAC1 || ip ushr 16 == 0xC0A8
}

internal fun validLanPair(local: String, peer: String) =
    privateAddress(local) && privateAddress(peer) && ipv4(local) != ipv4(peer)

@Suppress("DEPRECATION")
internal fun defaultLanAddress(context: Context): String {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    return cm.allNetworks.filter { network ->
        val caps = cm.getNetworkCapabilities(network)
        caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
        .mapNotNull { it.address.hostAddress }.firstOrNull(::privateAddress).orEmpty()
}
