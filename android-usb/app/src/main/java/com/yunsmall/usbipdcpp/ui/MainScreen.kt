package com.yunsmall.usbipdcpp.ui

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.yunsmall.usbipdcpp.UsbService
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private suspend fun describeBindFailure(local: String, peer: String, error: BindException) = withContext(Dispatchers.IO) {
    val localCheck = try {
        ServerSocket().use { it.bind(InetSocketAddress(local, 0)) }
        "本机可以绑定 $local，请检查 TCP 53317 是否已被其他应用占用。"
    } catch (e: java.io.IOException) {
        "本应用无法在 $local 建立监听。系统返回 ${e.message ?: error.message}。"
    }
    val peerCheck = try {
        Socket().use {
            it.connect(InetSocketAddress(peer, 47989), 3000)
            "已从 ${it.localAddress.hostAddress} 连到电脑的 Sunshine 端口。"
        }
    } catch (e: java.io.IOException) {
        "通过系统默认路由连接电脑 $peer:47989 失败（${e.message ?: e.javaClass.simpleName}）。"
    }
    "$localCheck\n$peerCheck"
}

internal fun ipv4(text: String): Int? {
    val blocks = text.trim().split('.')
    if (blocks.size != 4) return null
    var value = 0
    for (block in blocks) {
        if (block.isEmpty() || block.length > 3 || !block.all { it in '0'..'9' }) return null
        val number = block.toInt()
        if (number > 255) return null
        value = (value shl 8) or number
    }
    return value.takeIf { blocks.first().toInt() in 1..223 && blocks.first().toInt() != 127 }
}

@Composable
fun MainScreen(service: UsbService?, openRequest: Long, shared: List<android.net.Uri>, clearShared: () -> Unit) {
    if (service == null) { Text("正在连接扩展坞服务"); return }
    val state by service.state.collectAsState()
    val vpnActive by service.vpn.active.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val chooseController = rememberDockKeysChooser()
    val prefs = remember { context.getSharedPreferences("dock_peer", Context.MODE_PRIVATE) }
    var lan by rememberSaveable { mutableStateOf(prefs.getBoolean("lan", false)) }
    val localKey = if (lan) "lanLocal" else "local"
    val peerKey = if (lan) "lanPeer" else "remote"
    var local by rememberSaveable { mutableStateOf(prefs.getString(localKey, "") ?: "") }
    var remote by rememberSaveable { mutableStateOf(prefs.getString(peerKey, "") ?: "") }
    var error by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var launchDesktop by rememberSaveable { mutableStateOf(false) }
    var managed by rememberSaveable { mutableStateOf(prefs.getBoolean("managed", false) && service.vpn.configured) }
    var endpoint by remember(service) { mutableStateOf(service.vpn.endpoint()) }
    suspend fun importProfile(read: suspend () -> String) {
        if (lan || busy || state.sessionRequested || vpnActive) return
        busy = true
        try {
            local = read()
            endpoint = service.vpn.endpoint()
            managed = true
            prefs.edit().putBoolean("managed",true).putString("local",local).apply()
            error = ""
        } catch (e: Exception) { error = "导入失败，请检查 WireGuard 配置和本机 IPv4 地址。" }
        finally { busy = false }
    }
    val profilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) error = "文件选择器没有返回配置文件。"
        if (uris.size > 1) error = "请选择一个 WireGuard 配置或备份文件。"
        val uri = uris.singleOrNull()
        if (uri != null) scope.launch {
            importProfile { service.vpn.import(uri, local.trim()) }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { chosen ->
        if (chosen.isNotEmpty()) service.sendFiles(chosen)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        error = if (allowed) "" else "相机授权已拒绝，其他 USB 设备仍可使用。"
    }
    var pairingPin by remember { mutableStateOf<String?>(null) }
    pairingPin?.let { pin ->
        AlertDialog(onDismissRequest={}, title={Text("首次配对电脑")},text={Text("请在电脑 Sunshine 的 PIN 页面输入 "+pin)},confirmButton={})
    }
    fun connect() {
        busy = true
        scope.launch {
            try {
                val a = ipv4(local)
                val b = ipv4(remote)
                require(b != null && a != b) { "请输入有效的电脑 IPv4 地址。" }
                require(launchDesktop || a != null) { "请输入本机 IPv4 地址。" }
                if (lan) require(com.yunsmall.usbipdcpp.validLanPair(local.trim(),remote.trim())) { "请输入两台设备不同的局域网私有 IPv4 地址。" }
                prefs.edit().putString(localKey,local.trim()).putString(peerKey,remote.trim()).apply()
                if (!lan && managed && launchDesktop) service.vpn.up()
                if (launchDesktop) {
                    error = ""
                    val intent=com.yunsmall.usbipdcpp.desktopIntent(context as android.app.Activity,remote.trim()) { pairingPin=it }
                    context.startActivity(intent)
                    return@launch
                }
                service.connectSession(local.trim(), remote.trim(), requireNotNull(a), b, managed && !lan, lan)
                error = ""
            } catch (e: Exception) {
                error = "连接失败：" + if (e is BindException) describeBindFailure(local.trim(), remote.trim(), e)
                    else (e.localizedMessage ?: e.javaClass.simpleName)
            } finally { busy = false }
        }
    }
    val vpnConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) connect()
        else { busy = false; error = "未获得 VPN 授权。" }
    }
    fun start(desktop: Boolean) {
        launchDesktop = desktop
        val consent = if (!lan && managed && !vpnActive) android.net.VpnService.prepare(context) else null
        if (consent != null) { busy = true; vpnConsent.launch(consent) } else connect()
    }
    LaunchedEffect(service, openRequest) {
        if (!service.consumeWorkbenchOpen(openRequest)) return@LaunchedEffect
        val host = ipv4(remote)
        val tablet = ipv4(local)
        if (!state.sessionRequested && !busy && host != null && tablet != null && host != tablet) start(false)
    }
    if (confirmDisconnect) AlertDialog(
        onDismissRequest = { confirmDisconnect = false },
        title = { Text("断开电脑？") },
        text = { Text("文件传输和 USB 连接会结束。如正在烧录，请先等烧录和校验完成。") },
        dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("继续连接") } },
        confirmButton = {
            TextButton(onClick = {
                confirmDisconnect = false
                busy = true
                scope.launch {
                    try {
                        service.disconnectSession()
                    } catch (e: Exception) { error = "断开时遇到问题：" + e.javaClass.simpleName }
                    finally { busy = false }
                }
            }) { Text("断开") }
        }
    )
    val activity = context as com.yunsmall.usbipdcpp.MainActivity
    var lastPage by rememberSaveable { mutableIntStateOf(if (ipv4(remote)==null || ipv4(local)==null) 3 else 0) }
    var pageRequest by rememberSaveable { mutableIntStateOf(0) }
    fun showPage(page: Int) { lastPage = page; pageRequest++ }
    androidx.activity.compose.BackHandler(enabled=lastPage==3) { showPage(0) }
    LaunchedEffect(shared) { if(shared.isNotEmpty()) showPage(3) }
    LaunchedEffect(error) { if(error.isNotBlank()) android.widget.Toast.makeText(context,error,android.widget.Toast.LENGTH_LONG).show() }
    var dropFiles by rememberSaveable { mutableStateOf(false) }
    if(dropFiles) { DropFiles { dropFiles=false };return }
    val pref=com.limelight.preferences.PreferenceConfiguration.readPreferences(context)
    val manager=context.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
    val items=org.json.JSONArray()
    val present=manager.deviceList
    state.boundDevices.forEach { (path,bus) ->
        val device=present[path]
        items.put(org.json.JSONObject().put("name",runCatching { device?.productName }.getOrNull() ?: "USB 设备")
            .put("id",device?.let { "%04X:%04X".format(it.vendorId,it.productId) } ?: path)
            .put("port",bus).put("bus",bus).put("maker",runCatching { device?.manufacturerName }.getOrNull()))
    }
    val info=org.json.JSONObject().put("page",lastPage).put("name",android.os.Build.MODEL).put("brand",android.os.Build.MANUFACTURER)
        .put("local",local).put("peer",remote).put("devices",items).put("flashMessage",state.flashMessage).put("usb",state.usbInventory).put("usbFlow",state.usbFlow).put("usbBranches",with(service) { state.usbBranchJson() })
        .put("status",if(lan && state.filesConnected) "局域网直连" else if(vpnActive) "内置隧道已开启" else if(state.filesConnected) "收发已就绪" else "待连接")
        .put("service",state.linkStatus.ifBlank { "Moonlight" }).put("file",state.fileMessage)
        .put("fileHistory",org.json.JSONArray(state.fileHistory))
        .put("percent",com.yunsmall.usbipdcpp.transferPercent(state.fileMessage)).put("inbox","下载 / RemoteDock")
        .put("res",pref.height.toString()+"p").put("fps",pref.fps).put("rate",pref.bitrate/1000.0)
        .put("display",pref.width.toString()+" × "+pref.height)
    val editable = !state.sessionRequested && !busy
    var importResult by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<android.net.Uri?>?>(null) }
    val libraryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importResult?.complete(uri)
    }
    val settings = org.json.JSONObject().put("active",state.sessionRequested).put("busy",busy)
        .put("mode",if(lan) "lan" else "tunnel").put("endpoint",if(managed && !lan) endpoint else "").put("configured",service.vpn.configured).put("managed",managed).put("vpn",vpnActive)
        .put("files",state.filesConnected).put("shared",shared.size)
        .put("camera",state.serverRunning && state.cameraPermissionNeeded)
        .put("peerStatus",state.peerStatus.ifBlank { "等待连接" })
        .put("usbStatus",if(state.serverRunning) "已导出 ${state.boundDevices.size} 个设备 · TCP ${state.port}" else "未启动")
        .put("log",listOf(state.linkStatus,state.fileMessage,state.peerStatus,state.usbInventory,
            state.lastUsbInventory.takeIf { it.isNotBlank() }?.let { "上次发现外设：$it" })
            .filterNotNull().filter { it.isNotBlank() }.distinct().joinToString("\n"))
        .put("error",error)
    info.put("settings",settings).put("pageRequest",pageRequest).put("routing",org.json.JSONArray(state.routing.map { it.json() }))
    Workbench(activity,info.toString(),lastPage==0 && state.filesConnected,service::desktopPreview, { request ->
        if (request.getString("op")=="apply") {
            check(editable && !lan && !vpnActive) { "请先断开当前连接。" }
            busy=true
            try {
                val row=service.vpn.libraryRequest(org.json.JSONObject().put("op","read").put("id",request.getString("id")),remote)
                local=service.vpn.importText(row.getString("conf"))
                remote=row.getString("remote")
                managed=true
                endpoint=service.vpn.endpoint()
                prefs.edit().putBoolean("managed",true).putString("local",local).putString("remote",remote).commit()
                org.json.JSONObject()
            } finally { busy=false }
        } else if(request.getString("op")=="file") {
            val pending=kotlinx.coroutines.CompletableDeferred<android.net.Uri?>()
            check(importResult==null)
            importResult=pending
            try {
                libraryPicker.launch(arrayOf("*/*"))
                val uri=pending.await()
                val reply=org.json.JSONObject()
                if(uri!=null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        val profile=com.yunsmall.usbipdcpp.WireGuardProfile.read(it,local)
                        try { reply.put("conf",String(profile.data,Charsets.UTF_8)) } finally { profile.data.fill(0) }
                    }
                }
                reply
            } finally { importResult=null }
        } else service.vpn.libraryRequest(request,remote)
    }) { key ->
        when(key) {
            "page0","page1","page2","page3" -> lastPage=key.last().digitToInt()
            "desktop" -> if(!busy && ipv4(remote)!=null) start(true) else showPage(3)
            "session" -> if (!busy) { if (state.sessionRequested) confirmDisconnect=true else start(false) }
            "vpn-down" -> if (editable && vpnActive) confirmDisconnect=true
            "profile" -> if (editable && !vpnActive) profilePicker.launch(arrayOf("*/*"))
            "verify" -> if (state.filesConnected) service.verifyFilePeer()
            "shared" -> if (state.filesConnected && shared.isNotEmpty()) { service.sendFiles(shared); clearShared() }
            "camera" -> if (state.serverRunning && state.cameraPermissionNeeded) camera.launch(Manifest.permission.CAMERA)
            "settings" -> context.startActivity(android.content.Intent(context,com.limelight.preferences.StreamSettings::class.java))
            "dockkeys" -> chooseController()
            "inbox" -> dropFiles=true
            "overlay" -> activity.seal.request()
            "send" -> if(state.filesConnected) picker.launch(arrayOf("*/*")) else { showPage(3);error="请先连接电脑" }
            else -> if (key.startsWith("usb-route:")) {
                val parts=key.split(':')
                if(parts.size==3 && parts[2] in listOf("local","computer","flash") && (parts[2]!="flash" || !lan))
                    service.selectDeviceRoute(parts[1],parts[2])
            } else if (editable && key.startsWith("profile-text:")) {
                scope.launch { importProfile { service.vpn.importText(key.removePrefix("profile-text:")) } }
            } else if (editable && key.startsWith("field:")) {
                val field=key.split(':',limit=3)
                if (field.size==3) when (field[1]) {
                    "mode" -> if (!vpnActive && field[2] in listOf("lan","tunnel") && (field[2]=="lan")!=lan) {
                        prefs.edit().putString(localKey,local).putString(peerKey,remote).apply()
                        lan = field[2]=="lan"
                        local = if(lan) prefs.getString("lanLocal","").orEmpty().ifBlank { com.yunsmall.usbipdcpp.defaultLanAddress(context) }
                            else prefs.getString("local","").orEmpty()
                        remote = prefs.getString(if(lan) "lanPeer" else "remote","").orEmpty()
                        prefs.edit().putBoolean("lan",lan).apply()
                        error=""
                    }
                    "local" -> local=field[2].take(15)
                    "peer" -> remote=field[2].take(15)
                    "managed" -> if (service.vpn.configured && !vpnActive) {
                        managed=field[2]=="true"
                        prefs.edit().putBoolean("managed",managed).apply()
                    }
                }
            }
        }
    }
}
