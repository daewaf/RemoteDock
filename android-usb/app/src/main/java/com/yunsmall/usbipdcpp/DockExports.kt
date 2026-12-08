package com.yunsmall.usbipdcpp

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.yunsmall.usbipdcpp.util.isCameraDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DockExports(
    private val service: UsbService,
    private val scope: CoroutineScope,
    private val onCameraPermissionNeeded: (Boolean) -> Unit
) {
    private val usb = service.getSystemService(android.content.Context.USB_SERVICE) as UsbManager
    private val permissions = UsbPermissionManager(service, usb)
    private val attempts = UsbExportAttempts()
    private val routes=DeviceRoutes(service)
    private val errors=mutableMapOf<String,String>()
    private var visible=emptyMap<String,android.hardware.usb.UsbDevice>()
    fun select(key:String, mode:String) {
        val device=visible.values.firstOrNull { it.deviceId.toString()==key } ?: return
        synchronized(service.flash) {
            if (!service.flash.choose(device,mode=="flash")) return
            if (mode!="flash") routes.set(device,mode=="computer")
        }
        errors.remove(device.deviceName)
        attempts.reset(device.deviceName)
    }
    private var marker = ""
    private var pending: String? = null
    private var requestedAt = 0L
    private var polling: Job? = null

    fun start() {
        permissions.registerReceiver()
        permissions.setOnPermissionResultListener { device, granted ->
            if (!granted) errors[device.deviceName]="USB 授权未通过，点电脑可重试"
            if (pending == device.deviceName) {
                pending = null
            }
        }
        polling = scope.launch {
            while (true) {
                try { scan() } catch (error: SecurityException) {
                    Log.w("RemoteDock", "当前系统未允许访问 USB", error)
                }
                delay(1000)
            }
        }
    }

    private suspend fun scan() {
        val devices = try {
            withContext(Dispatchers.IO) { permissions.getDeviceList() }
        } catch (e: SecurityException) {
            visible=emptyMap()
            publishRoutes(emptyMap())
            service.updateUsbInventory(null)
            return
        }
        visible=devices
        errors.keys.retainAll(devices.keys)
        publishRoutes(devices)
        service.updateUsbInventory(devices)
        val state = service.state.value
        if (!state.serverRunning) {
            onCameraPermissionNeeded(false)
            return
        }
        if (marker != state.startMarker) {
            attempts.retain(emptySet())
            pending = null
            marker = state.startMarker
        }
        attempts.retain(devices.keys)
        if (!devices.containsKey(pending) || SystemClock.elapsedRealtime() - requestedAt > 60000L) pending = null
        val needsCamera = ContextCompat.checkSelfPermission(service, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        onCameraPermissionNeeded(needsCamera && devices.values.any { routes.computer(it) && isCameraDevice(it) })
        for ((name, device) in devices) {
            val flash = service.flash.selected(device)
            if (!routes.computer(device) || flash) {
                if(name in state.boundDevices) {
                    when(val result=service.unbindDevice(device)) {
                        is DeviceUnbindResult.Failure -> errors[name]=if(result==DeviceUnbindResult.Failure.DeviceInUse)
                            "正在释放电脑连接" else result.getMessage(service)
                        DeviceUnbindResult.Success -> errors.remove(name)
                    }
                }
                if (!flash || name in state.boundDevices || usb.hasPermission(device)) continue
            }
            if (name in state.boundDevices || (needsCamera && isCameraDevice(device))) continue
            if (!usb.hasPermission(device)) {
                if (pending != null || !attempts.requestOnce(name)) continue
                pending = name
                requestedAt = SystemClock.elapsedRealtime()
                try {
                    if (!permissions.requestPermission(device)) pending = null
                } catch (e: SecurityException) {
                    pending = null
                    Log.w("RemoteDock", "系统未允许请求 USB 授权", e)
                }
                continue
            }
            if (flash) continue
            if (!attempts.canBind(name, SystemClock.elapsedRealtime())) continue
            val result = try {
                service.bindDevice(usb, device)
            } catch (e: SecurityException) {
                // 从枚举到打开之间可能已经撤权或拔出。
                DeviceBindResult.Failure.DeviceOpenFailed
            }
            when (result) {
                is DeviceBindResult.Success -> {
                    attempts.bound(name)
                    errors.remove(name)
                    Log.i("RemoteDock", "已导出 ${result.busid}")
                }
                is DeviceBindResult.Failure -> {
                    val temporary = when (result) {
                        DeviceBindResult.Failure.DeviceInUse, DeviceBindResult.Failure.DeviceOpenFailed,
                        DeviceBindResult.Failure.DeviceNotFound, DeviceBindResult.Failure.ClaimInterfaceFailed -> true
                        else -> false
                    }
                    errors[name]=result.getMessage(service)
                    attempts.failed(name, SystemClock.elapsedRealtime(), temporary)
                    Log.w("RemoteDock", "导出失败：${result.getMessage(service)}")
                }
            }
        }
    }

    private suspend fun publishRoutes(devices:Map<String,android.hardware.usb.UsbDevice>) {
        val state=service.state.value
        val rows=devices.values.sortedBy { it.deviceId }.map { d ->
            val flash=service.flash.selected(d)
            val computer=!flash && routes.computer(d)
            val bound=d.deviceName in state.boundDevices
            val status=when {
                flash && !bound -> if (usb.hasPermission(d)) "手机本地烧录" else "等待 USB 授权"
                !computer && !bound -> "平板使用"
                !computer -> errors[d.deviceName] ?: "正在释放电脑连接"
                bound -> if (UsbIpNative.completedPayloadBytes(state.boundDevices.getValue(d.deviceName)) >= 0)
                    "电脑已通过 USB/IP 接入" else "已导出，等待电脑接入"
                !state.serverRunning -> "等待连接电脑"
                else -> errors[d.deviceName] ?: if (usb.hasPermission(d)) "等待导出" else "等待 USB 授权"
            }
            DeviceRoute(d.deviceId.toString(),runCatching { d.productName }.getOrNull() ?: "USB 设备",
                "%04X:%04X".format(d.vendorId,d.productId), d.hidKind() ?: "USB",computer,status,false,flash)
        }.toMutableList()
        val external=routes.externalInputs()
        val rawIds=devices.values.filter { it.hidKind()!=null }.map { it.vendorId to it.productId }.toSet()
        val descriptors=external.map { it.descriptor }.toSet()
        val prefs=service.getSharedPreferences("dock_input_routes",android.content.Context.MODE_PRIVATE)
        if(prefs.getStringSet("managed",emptySet())!=descriptors) {
            prefs.edit().putStringSet("managed",descriptors).apply()
        }
        // System input can expose several logical interfaces of the same receiver without
        // giving UsbManager a device handle. These rows are informational only.
        val systemInputs=external.filterNot { (it.vendorId to it.productId) in rawIds }
        val groups=systemInputs.groupBy { input ->
            val family=input.name.replace(Regex(" (?i:Keyboard|Consumer Control|System Control|Mouse)$"), "")
            val base=systemInputs.firstOrNull { it.vendorId==input.vendorId && it.productId==input.productId && it.name==family }
            Triple(input.vendorId,input.productId,base?.name ?: input.name)
        }
        for ((identity,interfaces) in groups) {
            rows+=DeviceRoute("system-"+interfaces.first().id,identity.third,
                "%04X:%04X".format(identity.first,identity.second),"系统输入",false,
                "仅平板使用 · 系统未开放 USB 直通",true)
        }
        service.updateRoutes(rows)
    }

    fun close() {
        polling?.cancel()
        permissions.setOnPermissionResultListener(null)
        permissions.unregisterReceiver()
    }
}


