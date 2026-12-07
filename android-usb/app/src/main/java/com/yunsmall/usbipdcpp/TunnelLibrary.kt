package com.yunsmall.usbipdcpp

import android.content.Context
import android.util.AtomicFile
import com.wireguard.crypto.Key
import com.wireguard.crypto.KeyPair
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** The catalogue and the live profile have separate lifetimes. Saving never restarts the VPN. */
internal class TunnelLibrary(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "tunnels.json"))

    @Synchronized fun request(q: JSONObject, live: String, remote: String): JSONObject {
        val op = q.getString("op")
        if (op == "keys") {
            val supplied = q.optString("privateKey")
            val pair = if (supplied.isBlank()) KeyPair() else KeyPair(Key.fromBase64(supplied))
            return JSONObject().put("privateKey", pair.privateKey.toBase64()).put("publicKey", pair.publicKey.toBase64())
        }
        val store = try { file.openRead().bufferedReader().use { JSONObject(it.readText()) } }
            catch (_: java.io.FileNotFoundException) { JSONObject() }
        fun persist() {
            val out = file.startWrite()
            try { out.write(store.toString().toByteArray()); file.finishWrite(out) }
            catch (e: Exception) { file.failWrite(out); throw e }
        }
        fun liveEntry(row: JSONObject) = row.getString("conf") == live && row.optString("remote") == remote
        if (live.isNotBlank() && store.keys().asSequence().none { liveEntry(store.getJSONObject(it)) }) {
            store.put(UUID.randomUUID().toString(), JSONObject().put("name","当前连接 · "+remote.ifBlank { "本机" })
                .put("remote",remote).put("conf",live))
            persist()
        }
        val id = q.optString("id")
        return when(op) {
            "list" -> JSONObject().put("rows",JSONArray().apply {
                store.keys().forEach { key ->
                    val row=store.getJSONObject(key)
                    put(JSONObject().put("id",key).put("name",row.getString("name"))
                        .put("remote",row.optString("remote")).put("selected",liveEntry(row)))
                }
            })
            "read" -> JSONObject(store.getJSONObject(id).toString()).put("id",id)
            "save", "delete" -> {
                if (id.isNotEmpty()) require(!liveEntry(store.getJSONObject(id))) { "使用中的配置请先另存一份。" }
                if(op=="delete") store.remove(id) else {
                    val name=q.getString("name").trim()
                    val conf=q.getString("conf")
                    val target=q.getString("remote")
                    require(name.length in 1..80 && conf.length<=65536) { "请检查名称和配置大小。" }
                    require(target.isEmpty() || target.split('.').let { parts ->
                        parts.size==4 && parts.all { s -> s.toIntOrNull()?.let { it in 0..255 && it.toString()==s }==true } &&
                            parts.first().toInt() in 1..223 && parts.first()!="127"
                    }) { "请输入有效的电脑 IPv4。" }
                    val parsed=WireGuardProfile.read(conf.byteInputStream(),"")
                    try { require(parsed.address!=target) { "两端 IP 必须不同。" } } finally { parsed.data.fill(0) }
                    store.put(id.ifEmpty { UUID.randomUUID().toString() },JSONObject().put("name",name).put("remote",target).put("conf",conf))
                }
                persist(); JSONObject()
            }
            else -> error("未知的隧道操作。")
        }
    }
}
