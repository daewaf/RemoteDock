package com.yunsmall.usbipdcpp

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.util.concurrent.atomic.AtomicBoolean
import fi.iki.elonen.NanoHTTPD
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

private const val api = "/api/localsend/v2"
private const val filePort = 53317
private fun newId() = UUID.randomUUID().toString()
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal class PeerFiles(
    private val context: Context, private val local: String, private val peer: String,
    private val usbFlow: () -> JSONObject, private val flash: RemoteFlash?, private val report: (String) -> Unit
) : NanoHTTPD(local, filePort) {
    private data class Ticket(val name: String, val size: Long, val hash: String?, val mime: String,
        val token: String = newId(), var active: Boolean = false)
    private data class Batch(val tickets: MutableMap<String, Ticket>, var last: Long = android.os.SystemClock.elapsedRealtime())
    private val batches = mutableMapOf<String, Batch>()
    private val closed = AtomicBoolean(false)
    private val fingerprint = newId()
    private val info get() = JSONObject().put("alias", Build.MODEL).put("version", "2.0")
        .put("usbActivity", usbFlow()).put("fingerprint", fingerprint).put("deviceType","mobile").put("port", filePort).put("protocol","http")
        .apply { val pref=com.limelight.preferences.PreferenceConfiguration.readPreferences(context)
            put("stream",JSONObject().put("height",pref.height).put("fps",pref.fps).put("bitrateKbps",pref.bitrate))
        }
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
        .socketFactory(object : SocketFactory() {
            override fun createSocket() = Socket().also { it.bind(InetSocketAddress(local, 0)) }
            override fun createSocket(h: String, p: Int) = createSocket().also { it.connect(InetSocketAddress(h,p)) }
            override fun createSocket(h: InetAddress, p: Int) = createSocket(h.hostAddress!!,p)
            override fun createSocket(h: String,p:Int,l:InetAddress,lp:Int) = createSocket(h,p)
            override fun createSocket(h: InetAddress,p:Int,l:InetAddress,lp:Int) = createSocket(h,p)
        }).readTimeout(90, TimeUnit.SECONDS).build()

    fun desktopPreview(): String? {
        val request = Request.Builder().url("http://$peer:$filePort$api/desktop-preview")
            .header("X-RemoteDock-Preview","1").build()
        val call = client.newCall(request)
        call.timeout().timeout(3, TimeUnit.SECONDS)
        return call.execute().use { response ->
            val body = response.body ?: return@use null
            if (!response.isSuccessful || body.contentType()?.subtype != "jpeg" ||
                body.contentLength() !in 1L..262144L) return@use null
            android.util.Base64.encodeToString(body.bytes(), android.util.Base64.NO_WRAP)
        }
    }

    fun verifyPeer() {
        val request = Request.Builder().url("http://$peer:$filePort$api/info").build()
        val call = client.newCall(request)
        call.timeout().timeout(4, TimeUnit.SECONDS)
        call.execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val info = JSONObject(response.peekBody(8192).string())
            check(info.optString("version").startsWith("2.") && info.optInt("port") == filePort) {
                "电脑返回了无法识别的文件服务信息。"
            }
        }
    }

    private fun reply(code: Int, json: String = ""): Response {
        val status = object : Response.IStatus {
            override fun getRequestStatus() = code
            override fun getDescription() = "$code RemoteDock"
        }
        return newFixedLengthResponse(status, "application/json", json).also { it.closeConnection(true) }
    }
    private fun readJson(req: IHTTPSession): JSONObject {
        val size = req.headers["content-length"]?.toIntOrNull() ?: throw IllegalArgumentException()
        require(size in 1..262144)
        val data = ByteArray(size)
        DataInputStream(req.inputStream).readFully(data)
        return JSONObject(data.toString(Charsets.UTF_8))
    }
    private fun validName(name: String) = name.isNotBlank() && name.length <= 240 &&
        name != "." && name != ".." && name.none { it == '/' || it == '\\' || it.code < 32 }

    override fun serve(req: IHTTPSession): Response {
        if (req.remoteIpAddress != peer || "origin" in req.headers) return reply(403)
        return try {
            when (req.method to req.uri) {
                Method.GET to "$api/info", Method.POST to "$api/register" -> reply(200,info.toString())
                Method.GET to "$api/flash/probe" -> reply(200,flashService().probe().toString())
                Method.GET to "$api/flash/status" -> reply(200,flashService().status(peer,req.parameters["id"]?.singleOrNull().orEmpty()).toString())
                Method.POST to "$api/flash/start" -> startFlash(req)
                Method.POST to "$api/prepare-upload" -> prepare(readJson(req))
                Method.POST to "$api/resume/start" -> reply(200,ResumeFiles.start(context,peer,readJson(req)).toString())
                Method.POST to "$api/resume/part" -> reply(200,ResumeFiles.part(peer,req.parameters["id"]?.singleOrNull().orEmpty(),
                    req.parameters["offset"]?.singleOrNull()?.toLongOrNull() ?: -1,
                    req.headers["content-length"]?.toIntOrNull() ?: -1,req.inputStream,report).toString())
                Method.POST to "$api/resume/finish" -> reply(200,ResumeFiles.finish(context,peer,req.parameters["id"]?.singleOrNull().orEmpty(),report).toString())
                Method.POST to "$api/upload" -> receive(req)
                Method.POST to "$api/cancel" -> {
                    synchronized(batches) { batches.remove(req.parameters["sessionId"]?.firstOrNull()) }
                    reply(200)
                }
                else -> reply(404)
            }
        } catch (e: RemoteFlash.Rejected) { reply(e.status,JSONObject().put("error",e.message).toString()) }
          catch (e: ResumeFiles.Error) { reply(e.status) }
          catch (e: IllegalArgumentException) { reply(400) }
          catch (e: org.json.JSONException) { reply(400) }
          catch (e: Exception) { report("接收中断：${e.localizedMessage}"); reply(500) }
    }

    private fun flashService() = flash ?: throw RemoteFlash.Rejected(403,"远程烧录需要 WireGuard 会话")
    private val readingFirmware = AtomicBoolean(false)
    private fun startFlash(req: IHTTPSession): Response {
        val engine=flashService()
        val size=req.headers["content-length"]?.toIntOrNull() ?: 0
        if (size !in 1..FlashImage.MAX_FILE) return reply(413)
        if (!readingFirmware.compareAndSet(false,true)) return reply(409)
        return try {
            fun header(name:String)=req.headers["x-dock-"+name].orEmpty()
            val data=ByteArray(size)
            DataInputStream(req.inputStream).readFully(data)
            reply(202,engine.submit(peer,header("id"),header("probe"),header("format"),header("sha256"),data).toString())
        } catch(e:IllegalArgumentException) { reply(422,JSONObject().put("error",e.message).toString()) }
        finally { readingFirmware.set(false) }
    }

    private fun prepare(body: JSONObject): Response {
        val files = body.getJSONObject("files")
        require(files.length() in 1..256)
        val tickets = mutableMapOf<String, Ticket>()
        val tokens = JSONObject()
        for (id in files.keys()) {
            val f = files.getJSONObject(id)
            val name = f.getString("fileName")
            val size = f.getLong("size")
            val hash = if (f.isNull("sha256")) null else f.getString("sha256")
            require(validName(name) && id.length in 1..128 && f.getString("id") == id && size >= 0)
            require(hash == null || hash.matches(Regex("[a-fA-F0-9]{64}")))
            val t = Ticket(name,size,hash,f.optString("fileType","application/octet-stream"))
            tickets[id] = t
            tokens.put(id, t.token)
        }
        val sid = newId()
        synchronized(batches) {
            val now = android.os.SystemClock.elapsedRealtime()
            batches.entries.removeAll { now-it.value.last > 600000 && it.value.tickets.values.none { t -> t.active } }
            if (batches.size >= 32) return reply(429)
            batches[sid] = Batch(tickets)
        }
        return reply(200, JSONObject().put("sessionId",sid).put("files",tokens).toString())
    }

    private fun receive(req: IHTTPSession): Response {
        fun arg(key: String) = req.parameters[key]?.singleOrNull() ?: ""
        val sid = arg("sessionId")
        val fid = arg("fileId")
        val t = synchronized(batches) {
            val t = batches[sid]?.tickets?.get(fid) ?: return reply(403)
            if (t.token != arg("token")) return reply(403)
            if (t.active) return reply(409)
            if (req.headers["content-length"]?.toLongOrNull() != t.size) return reply(400)
            t.active = true
            t
        }
        var pendingUri: Uri? = null
        var pendingFile: File? = null
        try {
            val output = if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, t.name)
                    put(MediaStore.MediaColumns.MIME_TYPE,t.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/RemoteDock")
                    put(MediaStore.MediaColumns.IS_PENDING,1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("创建下载文件失败")
                pendingUri = uri
                context.contentResolver.openOutputStream(uri) ?: throw IOException("无法打开下载文件")
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("下载目录不可用")
                File.createTempFile(".remotedock-", ".part", dir).also { pendingFile = it }.outputStream()
            }
            val hash = MessageDigest.getInstance("SHA-256")
            output.use {
                var remaining = t.size
                val buffer = ByteArray(65536)
                while (remaining > 0) {
                    val n = req.inputStream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (n <= 0) return reply(400)
                    it.write(buffer,0,n)
                    hash.update(buffer,0,n)
                    remaining -= n
                    synchronized(batches) { if (sid !in batches) return reply(409) }
                }
            }
            if (t.hash != null && !hash.digest().hex().equals(t.hash,true)) return reply(422)
            synchronized(batches) {
                val batch = batches[sid] ?: return reply(409)
                pendingUri?.let {
                    if (context.contentResolver.update(it, ContentValues().apply { put("is_pending",0) }, null, null) != 1)
                        throw IOException("发布下载文件失败")
                    pendingUri = null
                }
                pendingFile?.let {
                    var dest = File(it.parentFile,t.name)
                    var index = 1
                    while (dest.exists()) dest = File(it.parentFile,"${index++}-${t.name}")
                    if (!it.renameTo(dest)) throw IOException("保存文件失败")
                    pendingFile = null
                }
                batch.tickets.remove(fid)
                if (batch.tickets.isEmpty()) batches.remove(sid)
            }
            report("已接收 ${t.name}（${t.size} 字节）")
            return reply(200)
        } finally {
            try { pendingUri?.let { context.contentResolver.delete(it,null,null) }; pendingFile?.delete() }
            finally { synchronized(batches) { t.active = false; batches[sid]?.last = android.os.SystemClock.elapsedRealtime() } }
        }
    }

    fun send(uri: Uri) {
        check(!closed.get()) { "会话已结束" }
        val cr = context.contentResolver
        val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null,null,null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "文件"
        val file = File.createTempFile("dock-send-", ".tmp", context.cacheDir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val input = cr.openInputStream(uri) ?: throw IOException("文件不可读")
            java.security.DigestInputStream(input, hash).use { source -> file.outputStream().use { source.copyTo(it,65536) } }
            check(!closed.get()) { "会话已结束" }
            val id = newId().replace("-","")
            val meta = JSONObject().put("id",id).put("fileName",name).put("size",file.length())
                .put("sha256",hash.digest().hex()).put("fileType",cr.getType(uri) ?: "application/octet-stream")
            val offer = JSONObject().put("info",info).put("files",JSONObject().put(id,meta))
            val base = "http://$peer:$filePort$api"
            if (sendResumable(file,meta,base)) {
                report("电脑已接收 $name（${file.length()} 字节）")
                return
            }
            val prep = Request.Builder().url("$base/prepare-upload").post(offer.toString().toRequestBody("application/json".toMediaType())).build()
            val accepted = client.newCall(prep).execute().use {
                if (!it.isSuccessful) throw IOException("电脑拒绝接收（HTTP ${it.code}）")
                JSONObject(it.body!!.string())
            }
            val upload = Uri.parse("$base/upload").buildUpon().appendQueryParameter("fileId",id)
                .appendQueryParameter("sessionId",accepted.getString("sessionId"))
                .appendQueryParameter("token",accepted.getJSONObject("files").getString(id)).build()
            client.newCall(Request.Builder().url(upload.toString()).post(file.asRequestBody("application/octet-stream".toMediaType())).build()).execute().use {
                if (!it.isSuccessful) throw IOException("上传失败（HTTP ${it.code}）")
            }
            report("电脑已接收 $name（${file.length()} 字节）")
        } finally { file.delete() }
    }

    private fun sendResumable(file: File, meta: JSONObject, base: String): Boolean {
        val id = meta.getString("id")
        val size = file.length()
        val buffer = ByteArray(ResumeFiles.chunk)
        var offset = 0L
        var query = true
        var negotiated = false
        RandomAccessFile(file,"r").use { input ->
            while (!closed.get()) {
                val finish = !query && offset == size
                val count = if (query || finish) 0 else minOf(size-offset,buffer.size.toLong()).toInt()
                if (count > 0) { input.seek(offset); input.readFully(buffer,0,count) }
                val path = when {
                    query -> "start"
                    finish -> "finish?id=$id"
                    else -> "part?id=$id&offset=$offset"
                }
                val body = if (query) meta.toString().toRequestBody("application/json".toMediaType())
                    else buffer.toRequestBody("application/octet-stream".toMediaType(),0,count)
                try {
                    val call = client.newCall(Request.Builder().url("$base/resume/$path").post(body).build())
                    call.timeout().timeout(if (finish) 120 else 20,TimeUnit.SECONDS)
                    call.execute().use { response ->
                        if (!negotiated && query && response.code == 404) return false
                        if ((!query && response.code in setOf(404,409)) || response.code in setOf(408,429,502,503,504))
                            throw IOException("接收端暂不可用")
                        check(response.isSuccessful) { "电脑拒绝续传（HTTP ${response.code}）" }
                        val p = JSONObject(response.body!!.string())
                        val saved = p.getLong("offset")
                        val done = p.getBoolean("done")
                        check(saved in 0..size && (!done || saved == size) && (!finish || done) &&
                            (query || finish || saved == offset+count)) { "电脑返回了无效的续传位置" }
                        if (query || saved/(16L*buffer.size) != offset/(16L*buffer.size))
                            report("${if (query) "电脑确认续传位置" else "电脑已保存"} $saved/$size 字节")
                        offset = saved
                        negotiated = true
                        query = false
                        if (done) return true
                    }
                } catch (e: IOException) {
                    if (closed.get()) break
                    report("连接中断，等待核对断点（上次确认 $offset 字节）")
                    query = true
                    Thread.sleep(2000)
                }
            }
        }
        throw java.util.concurrent.CancellationException("会话已结束")
    }

    fun outboundChannel() = PeerFiles(context,local,peer,usbFlow,null,report)

    fun closeClient() {
        closed.set(true)
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    fun closeSession() {
        closeClient()
        synchronized(batches) { batches.clear() }
        stop()
    }
}

