package com.yunsmall.usbipdcpp

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DockVpn(private val context: Context) {
    private val profile = AtomicFile(File(context.noBackupFilesDir, "dock.conf"))
    private val library = TunnelLibrary(context)
    suspend fun libraryRequest(request: org.json.JSONObject, peer: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            library.request(request, if (configured) profile.openRead().bufferedReader().use { it.readText() } else "", peer)
        }
    }
    private val backend by lazy { GoBackend(context.applicationContext) }
    private val lock = Mutex()
    private val running = MutableStateFlow(false)
    val active = running.asStateFlow()
    private val tunnel = object : Tunnel {
        override fun getName() = "RemoteDock"
        override fun onStateChange(newState: Tunnel.State) { running.value = newState == Tunnel.State.UP }
    }
    val configured: Boolean get() = profile.baseFile.exists()

    suspend fun import(uri: Uri, expected: String): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { saveProfile(it, expected) }
            ?: throw IOException("无法读取配置。")
    }

    suspend fun importText(text: String): String = withContext(Dispatchers.IO) {
        require(text.length <= 65536) { "配置文件过大。" }
        val bytes = text.toByteArray()
        try { bytes.inputStream().use { saveProfile(it, "") } } finally { bytes.fill(0) }
    }

    fun endpoint(): String = if (!configured) "" else runCatching {
        profile.openRead().use { Config.parse(it) }.peers.mapNotNull { it.endpoint.orElse(null)?.toString() }
            .joinToString(", ")
    }.getOrDefault("")

    private suspend fun saveProfile(input: java.io.InputStream, expected: String): String =
        lock.withLock {
            check(!running.value) { "请先断开当前隧道。" }
            val selected = WireGuardProfile.read(input, expected)
            try {
                val out = profile.startWrite()
                try { out.write(selected.data); profile.finishWrite(out) }
                catch (e: Exception) { profile.failWrite(out); throw e }
                selected.address
            } finally { selected.data.fill(0) }
        }

    suspend fun up() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (running.value) return@withLock
            val parsed = profile.openRead().use { Config.parse(it) }
            check(backend.setState(tunnel, Tunnel.State.UP, parsed) == Tunnel.State.UP)
        }
    }
    suspend fun down() = withContext(Dispatchers.IO) {
        lock.withLock { if (running.value) backend.setState(tunnel, Tunnel.State.DOWN, null) }
    }

    suspend fun receivedBytes() = withContext(Dispatchers.IO) {
        lock.withLock { backend.getStatistics(tunnel).totalRx() }
    }
}
