package com.yunsmall.usbipdcpp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class SessionBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if(intent.action==Intent.ACTION_BOOT_COMPLETED &&
            context.getSharedPreferences("dock_peer",Context.MODE_PRIVATE).getBoolean("resumeSession",false))
            ContextCompat.startForegroundService(context, Intent(context,UsbService::class.java).setAction(Intent.ACTION_BOOT_COMPLETED))
    }
}
