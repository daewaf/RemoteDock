package com.yunsmall.usbipdcpp

import java.util.BitSet

/** Main flash of the single-bank STM32F405/407 family. Missing HEX bytes are preserved. */
internal class FlashImage private constructor(val bytes: ByteArray, val used: BitSet) {
    val length get() = used.length()
    fun merge(offset: Int, sector: ByteArray) {
        var p = used.nextSetBit(offset)
        while (p >= 0 && p < offset + sector.size) {
            val end = minOf(used.nextClearBit(p), offset + sector.size)
            bytes.copyInto(sector, p - offset, p, end)
            p = used.nextSetBit(end)
        }
    }

    companion object {
        const val BASE = 0x08000000
        const val LIMIT = 1024 * 1024
        const val MAX_FILE = 4 * LIMIT
        fun parse(raw: ByteArray, format: String): FlashImage {
            require(raw.size in 1..MAX_FILE) { "固件为空或过大" }
            val used = BitSet()
            val data = when (format) {
                "bin" -> {
                    require(raw.size <= LIMIT) { "BIN 超出主 Flash 地址范围" }
                    used.set(0, raw.size)
                    raw
                }
                "hex" -> {
                    val out = ByteArray(LIMIT)
                    var base = 0L
                    var eof = false
                    for (line in raw.toString(Charsets.US_ASCII).lineSequence().filter { it.isNotBlank() }) {
                        require(!eof && line.startsWith(':') && line.length in 11..521 && line.length % 2 == 1) { "HEX 记录无效" }
                        val rec = ByteArray(line.length / 2) { i ->
                            val hi = line[1+i*2].digitToInt(16)
                            val lo = line[2+i*2].digitToInt(16)
                            (hi*16 + lo).toByte()
                        }
                        val n = rec[0].toInt() and 255
                        require(rec.size == n+5 && rec.sum() and 255 == 0) { "HEX 长度或校验和不符" }
                        val addr = (rec[1].toInt() and 255)*256 + (rec[2].toInt() and 255)
                        when (rec[3].toInt()) {
                            0 -> {
                                val p = base + addr - BASE
                                require(p >= 0 && p+n <= LIMIT && addr+n <= 65536) { "HEX 数据超出主 Flash" }
                                val start = p.toInt()
                                val next = used.nextSetBit(start)
                                require(next == -1 || next >= start+n) { "HEX 地址重复" }
                                rec.copyInto(out,start,4,4+n)
                                used.set(start,start+n)
                            }
                            1 -> { require(n == 0 && addr == 0); eof = true }
                            2,4 -> {
                                require(n == 2 && addr == 0)
                                val value = (rec[4].toLong() and 255)*256 + (rec[5].toLong() and 255)
                                base = value shl (if (rec[3].toInt() == 2) 4 else 16)
                            }
                            3,5 -> require(n == 4 && addr == 0)
                            else -> error("不支持的 HEX 记录类型")
                        }
                    }
                    require(eof) { "HEX 缺少结束记录" }
                    out
                }
                else -> throw IllegalArgumentException("请选择 Keil HEX 或 BIN")
            }
            require(used.nextClearBit(0) >= 8) { "仅支持从 0x08000000 开始的应用固件" }
            val sp = word(data,0)
            val reset = word(data,4)
            require(sp and 3 == 0 && (sp in 0x20000004..0x20020000 || sp in 0x10000004..0x10010000)
                && reset and 1 == 1 && (reset and -2) - BASE in 0 until used.length()
                && used[(reset and -2) - BASE]) { "应用向量表与 STM32F407 不匹配" }
            return FlashImage(data,used)
        }

        fun word(bytes: ByteArray, i: Int) = (bytes[i].toInt() and 255) or
            ((bytes[i+1].toInt() and 255) shl 8) or ((bytes[i+2].toInt() and 255) shl 16) or (bytes[i+3].toInt() shl 24)
    }
}
