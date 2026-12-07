package com.yunsmall.usbipdcpp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WireGuardProfileTest {
    private fun profile(address: String): ByteArray {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
        return "[Interface]\nPrivateKey = $key\nAddress = $address/32\n".toByteArray()
    }

    private fun backup(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun preservesOriginalAndSelectsOnlyTheTabletFromBackup() {
        val tablet = profile("192.0.2.4")
        val phone = profile("192.0.2.5")
        assertEquals("192.0.2.4", WireGuardProfile.read(tablet.inputStream(), "").address)
        val single = backup("tablet.conf" to tablet)
        assertArrayEquals(tablet, WireGuardProfile.read(single.inputStream(), "").data)
        val multi = backup("phone.conf" to phone, "tablet.conf" to tablet)
        assertArrayEquals(tablet, WireGuardProfile.read(multi.inputStream(), "192.0.2.4").data)
        assertThrows(IOException::class.java) { WireGuardProfile.read(multi.inputStream(), "").data }
        val duplicate = backup("one.conf" to tablet, "two.conf" to tablet)
        assertThrows(IOException::class.java) { WireGuardProfile.read(duplicate.inputStream(), "192.0.2.4") }
    }

    @Test fun rejectsEmptyAndOversizedBackupEntries() {
        assertThrows(IOException::class.java) { WireGuardProfile.read(backup("readme" to byteArrayOf()).inputStream(), "") }
        assertThrows(IOException::class.java) {
            WireGuardProfile.read(backup("test.conf" to ByteArray(65537)).inputStream(), "")
        }
    }
}
