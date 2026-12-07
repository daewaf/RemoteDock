package com.yunsmall.usbipdcpp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import com.yunsmall.usbipdcpp.ui.MainScreen
import com.yunsmall.usbipdcpp.ui.theme.UsbipdcppTheme

// 日志标签沿用拆分前的 "MainActivity"：logcat 过滤习惯不受文件拆分影响；
// MainScreen.kt 与 NetworkUtils.kt 也各自保留同名标签
private const val TAG = "MainActivity"

class MainActivity : AppCompatActivity() {

    // Compose 观察的 Service 引用：ServiceConnection 回调都在主线程，直接写
    // State 让组合自动重组，不必再手工挂"状态变了"的回调并记住到处置空
    private val usbServiceHolder = mutableStateOf<UsbService?>(null)
    private val openRequest = mutableLongStateOf(0L)

    // bindService 的返回值：true 表示绑定请求已受理（onServiceConnected 只是
    // 随后异步到达），此后必须 unbindService——回调没来过也合法；
    // false（系统拒绝绑定）时调用 unbindService 会抛 IllegalArgumentException
    private var sealUpdates: kotlinx.coroutines.Job? = null
    private var bindRequested = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            // 安全转换：系统只会回传本 Service onBind 返回的 Binder，但将来若
            // 引入第二个 Binder（多 Action）或别的 IBinder 类型，硬转会在系统
            // 回调里抛 ClassCastException 崩溃；转换失败按"未连接"处理即可
            val binder = service as? UsbService.UsbBinder ?: run {
                Log.e(TAG, "onServiceConnected with unexpected binder: $service")
                return
            }
            val bound=binder.getService()
            usbServiceHolder.value=bound
            sealUpdates?.cancel()
            sealUpdates=lifecycleScope.launch { bound.state.collect { seal.updateProgress(it.fileMessage) } }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            sealUpdates?.cancel()
            usbServiceHolder.value = null
        }
    }

    val seal by lazy { DropSeal(this) { usbServiceHolder.value } }
    private val sealPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) {
        if(it.isNotEmpty()) usbServiceHolder.value?.sendFiles(it)
    }
    fun pickFromSeal() {
        if(usbServiceHolder.value?.state?.value?.filesConnected != true) {
            android.widget.Toast.makeText(this,"请先在工作台连接电脑",android.widget.Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java)); return
        }
        startActivity(Intent(this, MainActivity::class.java).setAction("dev.remotedock.PICK"))
    }
    override fun onResume() { super.onResume(); seal.resume() }
    val fixedFullscreen get() = !resources.getBoolean(R.bool.workbench_resizable)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig); seal.close(); seal.resume()
    }
    private val shared = mutableStateOf(emptyList<android.net.Uri>())

    private fun readShare(intent: Intent?) {
        if (intent?.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val data = intent?.clipData
        val uris = mutableListOf<android.net.Uri>()
        if (data != null) for (i in 0 until data.itemCount) data.getItemAt(i).uri?.let { uris.add(it) }
        if (uris.isEmpty() && intent != null) {
            @Suppress("DEPRECATION")
            if (intent.action == Intent.ACTION_SEND) intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
            else intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let(uris::addAll)
        }
        shared.value = uris.filter { it.scheme == "content" }.distinct()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_MAIN) openRequest.longValue = android.os.SystemClock.elapsedRealtimeNanos()
        if(intent.action=="dev.remotedock.PICK") sealPicker.launch(arrayOf("*/*")) else readShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openRequest.longValue = savedInstanceState?.getLong("workbenchOpen") ?: android.os.SystemClock.elapsedRealtimeNanos()
        enableEdgeToEdge()
        readShare(intent)



        // 启动并绑定 Service
        val serviceIntent = Intent(this, UsbService::class.java)
        startForegroundService(serviceIntent)
        bindRequested = bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        setContent {
            UsbipdcppTheme {
                MainScreen(usbServiceHolder.value, openRequest.longValue, shared.value) { shared.value = emptyList(); setIntent(Intent()) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("workbenchOpen", openRequest.longValue)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {

        // bindRequested（bindService 的返回值）为 true 才解绑：它表示绑定已受理，
        // onServiceConnected 到没到都算；false 表示未被受理，此时调用
        // unbindService 会抛 IllegalArgumentException。
        // 注：onServiceDisconnected（服务进程崩溃）不回撤此标志——绑定仍然有效，
        // 系统会在服务重启后重新回调 onServiceConnected，解绑仍需执行。
        // usbServiceHolder 不用清：它与本 Activity 同生命周期，整条引用链一起回收
        seal.close()
        if (bindRequested) {
            unbindService(serviceConnection)
            bindRequested = false
        }
        // 不停止 Service，让它继续运行
        // super 最后调用：销毁类回调的通行顺序是先清理自己持有的资源、再让基类
        // 收尾（创建类回调如 onCreate 相反，super 最先）。后续新增的清理代码
        // 直接排在上面即可
        super.onDestroy()
    }
}


