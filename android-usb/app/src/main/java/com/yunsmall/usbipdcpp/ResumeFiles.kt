package com.yunsmall.usbipdcpp

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest

internal object ResumeFiles {
    const val chunk = 1024 * 1024
    private data class Key(val peer: String, val id: String)
    private class Entry(val meta: JSONObject, val partial: File) {
        var offset = 0L
        @Volatile var done = false
        @Volatile var used = System.currentTimeMillis()
        fun progress() = JSONObject().put("offset", offset).put("done", done)
    }
    private val entries = mutableMapOf<Key, Entry>()
    class Error(val status: Int) : IOException("HTTP $status")

    @Synchronized fun start(context: Context, peer: String, meta: JSONObject): JSONObject {
        val id = meta.getString("id")
        val name = meta.getString("fileName")
        require(id.matches(Regex("[a-fA-F0-9]{32}")) && meta.getLong("size") >= 0)
        require(name.isNotBlank() && name.length <= 240 && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it.code < 32 })
        require(meta.getString("sha256").matches(Regex("[a-fA-F0-9]{64}")))
        val now = System.currentTimeMillis()
        entries.entries.removeAll { (_, e) ->
            if (now - e.used <= 86400000) false else synchronized(e) { e.partial.delete(); true }
        }
        val e = entries.getOrPut(Key(peer,id)) {
            if (entries.values.count { !it.done } >= 128) throw Error(429)
            Entry(meta, File.createTempFile("dock-receive-", ".part", context.cacheDir))
        }
        synchronized(e) {
            if (listOf("fileName","size","sha256","fileType").any { meta.optString(it) != e.meta.optString(it) }) throw Error(409)
            e.used = now
            return e.progress()
        }
    }
    @Synchronized private fun find(peer: String, id: String): Entry =
        entries[Key(peer,id)]?.also { it.used = System.currentTimeMillis() } ?: throw Error(404)

    fun part(peer: String, id: String, offset: Long, size: Int, input: InputStream, report: (String)->Unit = {}): JSONObject {
        require(size in 1..chunk && offset >= 0)
        val e = find(peer,id)
        val data = ByteArray(size)
        DataInputStream(input).readFully(data)
        synchronized(e) {
            if (e.done || e.offset != offset) throw Error(409)
            require(size <= e.meta.getLong("size") - offset)
            RandomAccessFile(e.partial,"rw").use {
                it.setLength(offset)
                it.seek(offset)
                it.write(data)
                it.fd.sync()
            }
            e.offset += size
            if(offset==0L || e.offset/(4*chunk)!=offset/(4*chunk) || e.offset==e.meta.getLong("size"))
                report("接收 "+e.meta.getString("fileName")+" "+e.offset+"/"+e.meta.getLong("size")+" 字节")
            return e.progress()
        }
    }

    fun finish(context: Context, peer: String, id: String, report: (String) -> Unit): JSONObject {
        val e = find(peer,id)
        synchronized(e) {
            if (e.done) return e.progress()
            if (e.offset != e.meta.getLong("size")) throw Error(409)
            val name = e.meta.getString("fileName")
            fun copyVerified(output: OutputStream) {
                val digest = MessageDigest.getInstance("SHA-256")
                output.use { out -> java.security.DigestInputStream(e.partial.inputStream(), digest).use { it.copyTo(out,65536) } }
                if (!digest.digest().joinToString("") { "%02x".format(it) }.equals(e.meta.getString("sha256"),true)) throw Error(422)
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, e.meta.optString("fileType","application/octet-stream"))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/RemoteDock")
                    put(MediaStore.MediaColumns.IS_PENDING,1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values) ?: throw IOException("无法创建接收文件")
                try {
                    copyVerified(resolver.openOutputStream(uri) ?: throw IOException("无法打开接收文件"))
                    check(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null) == 1)
                } catch (ex: Exception) { resolver.delete(uri,null,null); throw ex }
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("下载目录不可用")
                val staging = File.createTempFile(".remotedock-", ".part",dir)
                try {
                    copyVerified(staging.outputStream())
                    synchronized(ResumeFiles::class.java) {
                        var dest = File(dir, name)
                        var i = 1
                        while(dest.exists()) dest = File(dir,"${i++}-$name")
                        check(staging.renameTo(dest))
                    }
                } finally { staging.delete() }
            }
            e.done = true
            e.partial.delete()
            report("已接收 $name（${e.offset} 字节，SHA-256 校验通过）")
            return e.progress()
        }
    }
}

