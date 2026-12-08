package com.yunsmall.usbipdcpp

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.os.Build
import android.view.InputDevice
import org.json.JSONObject

data class DeviceRoute(val key:String, val name:String, val hardware:String, val kind:String,
                                val computer:Boolean, val status:String, val inputOnly:Boolean, val flash:Boolean = false) {
    fun json() = JSONObject().put("key",key).put("name",name).put("hardware",hardware).put("kind",kind)
        .put("flash",flash).put("computer",computer).put("status",status).put("inputOnly",inputOnly)
}

internal fun UsbDevice.hidKind(): String? {
    val hid=(0 until interfaceCount).map(::getInterface).filter { it.interfaceClass==UsbConstants.USB_CLASS_HID }
    if(hid.isEmpty() && deviceClass!=UsbConstants.USB_CLASS_HID) return null
    val mouse=hid.any { it.interfaceProtocol==2 }
    val keyboard=hid.any { it.interfaceProtocol==1 }
    return when {
        mouse && keyboard -> "键盘 / 鼠标接口"
        mouse -> "鼠标接口"
        keyboard -> "键盘接口"
        else -> "USB HID"
    }
}

internal class DeviceRoutes(context:Context) {
    private val prefs=context.getSharedPreferences("dock_device_routes", Context.MODE_PRIVATE)
    private fun portKey(d:UsbDevice)="usb:${d.vendorId}:${d.productId}:${d.deviceName}"
    private fun serialKey(d:UsbDevice)=runCatching { d.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() }
        ?.let { "serial:${d.vendorId}:${d.productId}:$it" }
    fun computer(d:UsbDevice):Boolean {
        val key=serialKey(d)?.takeIf(prefs::contains) ?: portKey(d)
        return prefs.getBoolean(key,d.hidKind()==null)
    }
    fun set(d:UsbDevice,computer:Boolean) {
        val edit=prefs.edit().putBoolean(portKey(d),computer)
        serialKey(d)?.let { edit.putBoolean(it,computer) }
        edit.apply()
    }
    fun externalInputs()=InputDevice.getDeviceIds().asList().mapNotNull(InputDevice::getDevice).filter { d ->
        !d.isVirtual && (if(Build.VERSION.SDK_INT>=29) d.isExternal else d.vendorId!=0) &&
            (d.supportsSource(InputDevice.SOURCE_MOUSE) || d.keyboardType==InputDevice.KEYBOARD_TYPE_ALPHABETIC)
    }
}
