package com.yunsmall.usbipdcpp.ui

import android.Manifest
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.limelight.DockKeysReceiver
import com.yunsmall.usbipdcpp.R

@Composable
internal fun rememberDockKeysChooser(): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        showControllers(context)
    }
    return {
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        else showControllers(context)
    }
}

private fun showControllers(context: Context) {
    val prefs = context.getSharedPreferences(DockKeysReceiver.PREFS, Context.MODE_PRIVATE)
    val trusted = prefs.getString(DockKeysReceiver.TRUSTED, null)
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    val permitted = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(
        Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    val controllers = try {
        if (!permitted) emptyMap() else adapter?.bondedDevices.orEmpty().associate { device ->
            device.address to "${device.name ?: "蓝牙设备"}  ·  ${device.address.takeLast(5)}"
        }
    } catch (_: SecurityException) { emptyMap() }
    val devices = controllers.keys.toList()
    val choices = listOf(if (trusted == null) "关闭键鼠转发" else "关闭转发并忘记当前控制端") + controllers.values
    val selected = if (trusted == null) 0 else devices.indexOf(trusted).takeIf { it >= 0 }?.plus(1) ?: -1
    val title = when {
        adapter == null -> "此设备没有可用的蓝牙适配器"
        !permitted -> "请在应用权限中允许访问附近设备"
        !adapter.isEnabled -> "请先打开蓝牙，再返回选择控制端"
        controllers.isEmpty() -> "请先在系统蓝牙中配对控制端，再返回选择"
        trusted != null && trusted !in devices -> "原控制端不可用，请重新选择"
        else -> "DockKeys · 允许哪台设备控制远程电脑？"
    }
    AlertDialog.Builder(context, R.style.DockKeysDialog)
        .setTitle(title)
        .setSingleChoiceItems(choices.toTypedArray(), selected) { dialog, index ->
            val selection = devices.getOrNull(index - 1)
            if (selection == null) DockKeysReceiver.forget(context, trusted)
            prefs.edit().putString(DockKeysReceiver.TRUSTED, selection).apply()
            val text = if (selection == null) "已关闭 DockKeys" else "已允许 ${controllers[selection]}，进入桌面后可连接"
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            dialog.dismiss()
        }
        .setNeutralButton(if (permitted) "系统蓝牙配对" else "应用权限") { _, _ ->
            val intent = if (permitted) Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "请在系统设置中手动打开", Toast.LENGTH_SHORT).show()
            }
        }
        .setNegativeButton("取消", null)
        .show()
}
