package com.yunsmall.usbipdcpp

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.preference.PreferenceManager
import android.view.ViewTreeObserver
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class WorkbenchApplication : Application(), Application.ActivityLifecycleCallbacks {
    private val focusListeners = mutableMapOf<Activity, ViewTreeObserver.OnWindowFocusChangeListener>()
    override fun onCreate() {
        super.onCreate()
        val streamPrefs = PreferenceManager.getDefaultSharedPreferences(this)
        // Moonlight reads these settings for its preferences UI and for each streaming session.
        if (streamPrefs.all.isEmpty()) {
            streamPrefs.edit()
                .putString("list_resolution", "1920x1080")
                .putString("list_fps", "30")
                .putInt("seekbar_bitrate_kbps", 7500)
                .putString("frame_pacing", "latency")
                .putString("video_format", "auto")
                .putString("list_audio_config", "2")
                .putInt("seekbar_deadzone", 7)
                .putBoolean("checkbox_host_audio", true)
                .putBoolean("checkbox_enable_post_stream_toast", true)
                .putBoolean("checkbox_enable_sops", false)
                .putBoolean("checkbox_multi_controller", false)
                .putBoolean("checkbox_gamepad_motion_sensors", false)
                .putBoolean("checkbox_small_icon_mode", false)
                .putBoolean("checkbox_touchscreen_trackpad", false)
                .apply()
        }
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        val window = activity.window
        val decor = window.decorView
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) {
                val controller = WindowCompat.getInsetsController(window, decor)
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        focusListeners[activity] = listener
        if (decor.hasWindowFocus()) listener.onWindowFocusChanged(true)
    }

    override fun onActivityStopped(activity: Activity) {
        focusListeners.remove(activity)?.let { activity.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(it) }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
