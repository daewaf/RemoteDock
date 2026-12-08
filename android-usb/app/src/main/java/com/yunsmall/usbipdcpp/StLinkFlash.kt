package com.yunsmall.usbipdcpp

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun UsbDevice.isFlashProbe() = vendorId == 0x0483 && productId == 0x3748

internal interface ProbeBus {
    fun claim(): Boolean
    fun release()
    fun send(data: ByteArray)
    fun receive(n: Int): ByteArray
}

internal class AndroidProbe(private val device: UsbDevice, private val connection: UsbDeviceConnection): ProbeBus {
    private val iface = device.getInterface(0)
    private val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint)
    private val tx = endpoints.single { it.address == 0x02 && it.type == 2 }
    private val rx = endpoints.single { it.address == 0x81 && it.type == 2 }
    override fun claim() = device.isFlashProbe() && connection.claimInterface(iface,false)
    override fun release() { connection.releaseInterface(iface) }
    override fun send(data: ByteArray) = check(connection.bulkTransfer(tx,data,data.size,2000) == data.size) { "ST-LINK USB 写入失败" }
    override fun receive(n: Int) = ByteArray(n).also {
        check(connection.bulkTransfer(rx,it,n,2000) == n) { "ST-LINK USB 应答不完整" }
    }
}

/** ST-LINK/V2 debug API v2, STM32F405/407 single-bank main flash (RM0090). */
internal class StLinkFlash(private val bus: ProbeBus) {
    private val dhcsr = 0xe000edf0.toInt()
    private val sr = 0x40023c0c
    private val cr = sr+4
    private val ram = 0x20000000
    private val key = 0xa05f0000.toInt()
    private val statusErrors = 0xf2

    private fun packet(vararg op: Int) = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
        op.forEach { put(it.toByte()) }
    }
    private fun send(data: ByteArray) = bus.send(data)
    private fun receive(n: Int) = bus.receive(n)
    private fun command(p: ByteBuffer, n: Int): ByteArray { send(p.array()); return receive(n) }
    private fun checked(p: ByteBuffer, n: Int = 2) = command(p,n).also {
        check(it[0].toInt() == 0x80.toByte().toInt()) { "ST-LINK 命令失败（0x%02x）".format(it[0]) }
    }
    private fun debugRead(addr: Int) = FlashImage.word(checked(packet(0xf2,0x36).putInt(addr),8),4)
    private fun debugWrite(addr: Int, value: Int) { checked(packet(0xf2,0x35).putInt(addr).putInt(value)) }
    private fun reg(index: Int, value: Int) { checked(packet(0xf2,0x34,index).putInt(value)) }
    private fun memory(addr: Int, data: ByteArray, write: Boolean) {
        var off = 0
        while (off < data.size) {
            val n = minOf(1024-((addr+off) and 1023), data.size-off)
            send(packet(0xf2, if (write) 8 else 7).putInt(addr+off).putShort(n.toShort()).array())
            if (write) send(data.copyOfRange(off,off+n)) else receive(n).copyInto(data,off)
            checked(packet(0xf2,0x3b))
            off += n
        }
    }
    private fun waitFor(label: String, ms: Long, condition: () -> Boolean) {
        val until = System.nanoTime()+ms*1_000_000
        while (!condition()) {
            check(System.nanoTime()<until) { label+"超时" }
            Thread.sleep(2)
        }
    }
    private fun idle() = waitFor("Flash 就绪",5000) { debugRead(sr) and 0x10000 == 0 }
    private fun status() = check(debugRead(sr) and statusErrors == 0) { "芯片报告擦写错误，可能启用了写保护" }
    private fun halt() {
        debugWrite(dhcsr,key or 3)
        waitFor("暂停内核",1000) { debugRead(dhcsr) and 0x20000 != 0 }
        debugWrite(dhcsr,key or 11)
    }

    // Thumb loader assembled from f407-byte-loader.s. Byte programming uses PSIZE=x8.
    private val loader = "10F8014B01F8014BBFF34F8F1C6814F4803FFBD114F0F20F01D1013AF0D100BEFDE7"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun resetHalted() {
        val demcr = 0xe000edfc.toInt()
        val previous = debugRead(demcr)
        debugWrite(demcr,previous or 1)
        try {
            debugRead(dhcsr)
            debugWrite(0xe000ed0c.toInt(),0x05fa0004)
            waitFor("芯片复位",1500) { debugRead(dhcsr) and 0x02000000 != 0 }
            waitFor("复位向量",1500) { debugRead(dhcsr) and 0x20000 != 0 }
        } finally { debugWrite(demcr,previous) }
    }
    private fun runLoader(source: Int, destination: Int, count: Int, statusRegister: Int) {
        reg(0,source); reg(1,destination); reg(2,count); reg(3,statusRegister)
        reg(16,1 shl 24); reg(15,ram)
        debugWrite(dhcsr,key or 9)
        waitFor("SRAM 加载器",3000) { debugRead(dhcsr) and 0x20000 != 0 }
        check(FlashImage.word(checked(packet(0xf2,0x33,2),8),4)==0) { "加载器提前停止" }
    }
    private fun checkLoader() {
        val sample = byteArrayOf(0x12,0x34,0x56,0x78)
        memory(ram,loader,true)
        memory(ram+0x80,ByteArray(12),true)
        memory(ram+0x80,sample,true)
        runLoader(ram+0x80,ram+0x84,sample.size,ram+0x88)
        val actual = ByteArray(sample.size)
        memory(ram+0x84,actual,false)
        check(actual.contentEquals(sample)) { "SRAM 加载器自检失败" }
    }
    private fun program(address: Int, sector: ByteArray) {
        debugWrite(cr,1)
        for (offset in sector.indices step 4096) {
            val block = sector.copyOfRange(offset,minOf(offset+4096,sector.size))
            if (block.all { it == (-1).toByte() }) continue
            memory(ram+0x100,block,true)
            runLoader(ram+0x100,address+offset,block.size,sr)
            status()
        }
    }

    fun run(image: FlashImage, progress: (String)->Unit): String {
        check(bus.claim()) { "烧录器被占用，请先结束 USB 直通" }
        try {
            val version = command(packet(0xf1),6)
            val v = ((version[0].toInt() and 255) shl 8) or (version[1].toInt() and 255)
            check(v ushr 12 == 2 && (v ushr 6 and 63)>=15) { "需要支持调试 API v2 的 ST-LINK/V2 固件" }
            checked(packet(0xf2,0x30,0xa3))
            check(debugRead(0xe0042000.toInt()) and 0xfff == 0x413 &&
                debugRead(0xe000ed00.toInt()) ushr 4 and 0xfff == 0xc24) { "目标与 STM32F405/407 芯片系列不符" }
            val capacity = (debugRead(0x1fff7a20) ushr 16) * 1024
            check(capacity in listOf(512*1024,1024*1024) && image.length <= capacity) { "芯片 Flash 容量与固件不符" }
            halt()
            resetHalted()
            halt()
            progress("自检 SRAM 加载器")
            checkLoader()
            val acr = 0x40023c00
            val cache = debugRead(acr)
            var unlocked = false
            var changed = 0
            try {
                idle()
                // Disable and invalidate the ART instruction and data caches before readback.
                debugWrite(acr,cache and 0x600.inv())
                debugWrite(acr,(cache and 0x600.inv()) or 0x1800)
                debugWrite(acr,cache and 0x600.inv())
                var offset = 0
                var sector = 0
                while (offset < image.length) {
                    val size = when { sector<4 -> 16384; sector==4 -> 65536; else -> 131072 }
                    val start = image.used.nextSetBit(offset)
                    if (start in offset until offset+size) {
                        val address = FlashImage.BASE+offset
                        val original = ByteArray(size)
                        progress("读取扇区 "+sector)
                        memory(address,original,false)
                        val expected = original.copyOf()
                        image.merge(offset,expected)
                        run {
                            if (!unlocked) {
                                if (debugRead(cr) < 0) {
                                    debugWrite(sr-8,0x45670123); debugWrite(sr-8,0xcdef89ab.toInt())
                                }
                                check(debugRead(cr)>=0) { "Flash 解锁失败" }
                                unlocked = true
                            }
                            progress("擦除并写入扇区 "+sector)
                            debugWrite(sr,statusErrors or 1)
                            val erase = (sector shl 3) or 2
                            debugWrite(cr,erase); debugWrite(cr,erase or 0x10000)
                            idle(); status()
                            program(address,expected); idle(); debugWrite(cr,0)
                            progress("回读校验扇区 "+sector)
                            memory(address,original,false)
                            check(original.contentEquals(expected)) { "扇区 "+sector+" 回读校验失败" }
                            changed++
                        }
                    }
                    sector++; offset+=size
                }
            } finally {
                try { if (unlocked) { idle(); debugWrite(cr,Int.MIN_VALUE) } }
                finally { debugWrite(acr,cache) }
            }
            // Reset with vector catch, release the halted reset vector and exit debug.
            resetHalted()
            debugWrite(dhcsr,key or 3); debugWrite(dhcsr,key or 1)
            debugWrite(dhcsr,key)
            send(packet(0xf2,0x21).array())
            return "回读校验通过，共 "+image.used.cardinality()+" 字节，实际重写 "+changed+" 个扇区，已复位运行"
        } finally { bus.release() }
    }
}
