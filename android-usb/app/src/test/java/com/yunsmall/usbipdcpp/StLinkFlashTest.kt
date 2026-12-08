package com.yunsmall.usbipdcpp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class StLinkFlashTest {
    private fun record(address:Int,type:Int,vararg data:Int):String {
        val fields=listOf(data.size,address ushr 8,address and 255,type)+data.toList()
        return ":"+(fields+(-fields.sum())).joinToString("") { "%02X".format(it and 255) }
    }
    private val hex = listOf(record(0,4,8,0),record(0,0,0,0,2,32,9,0,0,8,0,191),
        record(0x8002,0,0x12,0x13),record(0,1)).joinToString("\n")
    @Test fun sparseHexPreservesNeighborsAndRejectsBadRecords() {
        val image=FlashImage.parse(hex.toByteArray(),"hex")
        val region=ByteArray(32) { 7 };image.merge(0x8000,region)
        assertArrayEquals(byteArrayOf(7,7,0x12,0x13,7),region.copyOf(5))
        for (bad in listOf(hex.dropLast(1),hex.replace(record(0,4,8,0),record(0,4,9,0)),
            hex+"\n"+record(0,1),hex.replace(record(0,1),record(0,0,1)+"\n"+record(0,1)))) {
            assertTrue(runCatching { FlashImage.parse(bad.toByteArray(),"hex") }.isFailure)
        }
    }

    private class Bus(val wrongChip:Boolean=false,val corrupt:Boolean=false):ProbeBus {
        val flash=ByteArray(512*1024) { 0x55 }; val ram=ByteArray(16384)
        val erased=mutableListOf<Int>()
        private val regs=IntArray(32)
        private var cmd=ByteArray(16)
        private var pendingWrite=false
        private var resetSeen=false
        private var locked=true
        private var readback=false
        var released=false
        private fun addr()=FlashImage.word(cmd,2)
        private fun word(i:Int)=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(i).array()
        private fun at(address:Int) = if(address>=0x20000000) ram to address-0x20000000 else flash to address-FlashImage.BASE
        override fun claim()=true
        override fun release(){released=true}
        override fun send(data:ByteArray) {
            if(pendingWrite) {val (mem,p)=at(addr());data.copyInto(mem,p);pendingWrite=false;return}
            cmd=data
            if(cmd[0]!=0xf2.toByte()) return
            when(cmd[1].toInt()) {
                8 -> pendingWrite=true
                0x34 -> regs[cmd[2].toInt()]=FlashImage.word(cmd,3)
                0x35 -> {
                    val v=FlashImage.word(cmd,6)
                    when(addr()) {
                        0x40023c04 -> if(v==0xcdef89ab.toInt()) locked=false
                        0x40023c10 -> if(v and 0x10002==0x10002) {
                            check(!locked)
                            val sector=v ushr 3 and 15
                            check(sector<4);erased.add(sector)
                            flash.fill((-1).toByte(),sector*16384,(sector+1)*16384);readback=false
                        }
                        0xe000ed0c.toInt() -> resetSeen=true
                        0xe000edf0.toInt() -> if(v==0xa05f0009.toInt()) {
                            val (src,s)=at(regs[0]);val (dst,d)=at(regs[1])
                            src.copyInto(dst,d,s,s+regs[2]);regs[2]=0
                            if(dst===flash) readback=true
                        }
                    }
                }
            }
        }
        override fun receive(n:Int):ByteArray {
            val out=ByteArray(n);out[0]=0x80.toByte()
            if(cmd[0]==0xf1.toByte()) {out[0]=0x27;out[1]=0;return out}
            when(cmd[1].toInt()) {
                7 -> {val (mem,p)=at(addr());mem.copyInto(out,0,p,p+n)
                    if (corrupt && mem===flash && readback) out[0]=(out[0].toInt() xor 1).toByte()}
                0x33 -> word(regs[cmd[2].toInt()]).copyInto(out,4)
                0x36 -> word(when(addr()) {
                    0xe0042000.toInt()->if(wrongChip) 0 else 0x413
                    0xe000ed00.toInt()->0xc240
                    0x1fff7a20->512 shl 16
                    0xe000edf0.toInt()->0x20000 or (if(resetSeen){resetSeen=false;0x2000000}else 0)
                    0x40023c10->if(locked) Int.MIN_VALUE else 0
                    else->0
                }).copyInto(out,4)
            }
            return out
        }
    }
    @Test fun rewritesOnlyTouchedSectorsAndVerifiesTheWholeSector() {
        val bus=Bus();val image=FlashImage.parse(hex.toByteArray(),"hex")
        val expected=bus.flash.copyOf();image.merge(0,expected)
        assertTrue(StLinkFlash(bus).run(image){}.contains("2 个扇区"))
        assertEquals(listOf(0,2),bus.erased)
        assertArrayEquals(expected,bus.flash)
        assertTrue(bus.released)
    }
    @Test fun rejectsWrongChipBeforeEraseAndReportsFailedReadback() {
        val image=FlashImage.parse(hex.toByteArray(),"hex")
        val wrong=Bus(wrongChip=true);assertTrue(runCatching { StLinkFlash(wrong).run(image){} }.isFailure)
        assertTrue(wrong.erased.isEmpty());assertTrue(wrong.released)
        val bad=Bus(corrupt=true);assertTrue(runCatching { StLinkFlash(bad).run(image){} }.exceptionOrNull()?.message?.contains("回读校验失败")==true)
        assertEquals(listOf(0),bad.erased);assertTrue(bad.released)
    }
}
