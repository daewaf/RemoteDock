package com.yunsmall.usbipdcpp.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.webkit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import com.yunsmall.usbipdcpp.MainActivity

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun Workbench(activity: MainActivity, json: String, previewActive: Boolean, frame: suspend () -> String?,
              tunnels: suspend (JSONObject)->JSONObject, action: (String)->Unit) {
    val dispatch by rememberUpdatedState(tunnels)
    val scope = rememberCoroutineScope()
    val handle by rememberUpdatedState(action)
    val payload by rememberUpdatedState(json)
    var ready by remember { mutableStateOf(false) }
    val web = remember(activity) { WebView(activity).apply {
        setBackgroundColor(android.graphics.Color.rgb(23,20,30))
        settings.javaScriptEnabled=true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        var suppressGesture = false
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) suppressGesture = false
            if (!suppressGesture && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                onTouchEvent(cancel)
                cancel.recycle()
                suppressGesture = true
            }
            suppressGesture
        }
        settings.allowContentAccess=false
        settings.blockNetworkLoads=true
        addJavascriptInterface(object {
            @JavascriptInterface fun fixedFullscreen(): Boolean = activity.fixedFullscreen
            @JavascriptInterface fun act(key:String) { activity.runOnUiThread {
                if(key.startsWith("wg:")) scope.launch {
                    val q=JSONObject(key.substring(3))
                    val result=JSONObject().put("kind","wg").put("seq",q.getInt("seq"))
                    try { result.put("value",dispatch(q)) }
                    catch (e: Exception) { result.put("error","请检查隧道配置、密钥和当前连接状态。") }
                    evaluateJavascript("window.wgReply("+result+")",null)
                } else if(key=="ready") ready=true else handle(key)
            } }
        },"DockAndroid")
        webViewClient=object: WebViewClient() {
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=true
        }
        setOnDragListener(activity.seal::drop)
        loadUrl("file:///android_asset/workbench/index.html")
    } }
    val bounds = if (activity.fixedFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxSize().imePadding()
    AndroidView(factory={web},modifier=bounds)
    if (!activity.fixedFullscreen) {
        val density = LocalDensity.current
        val cutout = WindowInsets.displayCutout
        val direction = LocalLayoutDirection.current
        val left = cutout.getLeft(density, direction) / density.density
        val right = cutout.getRight(density, direction) / density.density
        LaunchedEffect(web, ready, left, right) {
            if (ready) web.evaluateJavascript(
                "document.documentElement.style.setProperty('--cutout-left','${left}px');" +
                    "document.documentElement.style.setProperty('--cutout-right','${right}px');", null)
        }
    }
    LaunchedEffect(ready,json) { if(ready) web.evaluateJavascript("window.setDock("+payload+")",null) }
    val readFrame by rememberUpdatedState(frame)
    LaunchedEffect(ready,previewActive,web) {
        if (!ready) return@LaunchedEffect
        if (!previewActive) {
            web.evaluateJavascript("window.setPreview(null,'等待连接')",null)
            return@LaunchedEffect
        }
        activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (isActive) {
                    val jpeg = readFrame()
                    if (jpeg == null) web.evaluateJavascript("window.setPreview(null,'预览暂不可用')",null)
                    else web.evaluateJavascript("window.setPreview('"+jpeg+"')",null)
                    delay(if(jpeg==null) 2500L else 900L)
                }
            } finally { web.evaluateJavascript("window.setPreview(null,'等待画面')",null) }
        }
    }
    DisposableEffect(web) { onDispose { web.removeJavascriptInterface("DockAndroid");web.destroy() } }
}
