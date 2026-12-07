package com.yunsmall.usbipdcpp

import com.wireguard.config.Config
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.util.zip.ZipInputStream

internal class WireGuardProfile(val data: ByteArray, val address: String) {
    companion object {
        private const val maxProfile = 65536
        private const val maxBackup = 1024 * 1024

        private fun readLimited(input: InputStream, limit: Int): ByteArray {
            val buffer = ByteArray(limit + 1)
            try {
                var size = 0
                while (size < buffer.size) {
                    val n = input.read(buffer, size, buffer.size - size)
                    if (n < 0) return buffer.copyOf(size)
                    size += n
                }
                throw IOException("配置文件超出大小限制。")
            } finally { buffer.fill(0) }
        }

        private fun parse(data: ByteArray): WireGuardProfile {
            require(data.size in 1..maxProfile) { "配置文件大小无效。" }
            val address = Config.parse(data.inputStream()).getInterface().addresses
                .map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
                ?: throw IOException("配置没有 IPv4 隧道地址。")
            return WireGuardProfile(data.copyOf(), address)
        }

        fun read(input: InputStream, expected: String): WireGuardProfile {
            val raw = readLimited(input, maxBackup)
            try {
                if (raw.size < 4 || raw[0] != 0x50.toByte() || raw[1] != 0x4b.toByte()) return parse(raw)
                val candidates = mutableListOf<WireGuardProfile>()
                try {
                    ZipInputStream(raw.inputStream()).use { zip ->
                        var entries = 0
                        var expanded = 0
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (++entries > 64) throw IOException("备份中的条目过多。")
                            val data = readLimited(zip, minOf(maxProfile, maxBackup - expanded))
                            try {
                                expanded += data.size
                                if (!entry.isDirectory && entry.name.endsWith(".conf", ignoreCase = true))
                                    candidates.add(parse(data))
                            } finally { data.fill(0) }
                        }
                    }
                    if (candidates.isEmpty()) throw IOException("ZIP 中没有 WireGuard .conf 配置。")
                    val selected = candidates.singleOrNull() ?: candidates.singleOrNull { it.address == expected }
                        ?: throw IOException("ZIP 中包含多个隧道，请填写对应的本机 IPv4 后重选，或选择单独的 .conf 文件。")
                    candidates.remove(selected)
                    return selected
                } finally { candidates.forEach { it.data.fill(0) } }
            } finally { raw.fill(0) }
        }
    }
}
