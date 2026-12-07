package dev.remotedock.usbprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.widget.*;
import java.util.Locale;
import java.util.Map;

// 在实际 APK 容器里验证 USB Host API。仅打开并读取描述符，不声明接口、不发送设备命令。
public final class ProbeActivity extends Activity {
    private static final String ACTION = "dev.remotedock.usbprobe.USB_PERMISSION";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private UsbManager usb;
    private TextView report;
    private Button request;
    private String lastResult = "";
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 1000);
        }
    };
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) { update(); }
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        usb = (UsbManager)getSystemService(USB_SERVICE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = (int)(16 * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, pad);
        report = new TextView(this);
        report.setTextIsSelectable(true);
        request = new Button(this);
        request.setText("请求一个设备的系统授权");
        request.setOnClickListener(v -> ask());
        panel.addView(report);
        panel.addView(request);
        setContentView(panel);
        registerReceiver(receiver, new IntentFilter(ACTION));
    }
    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy() { unregisterReceiver(receiver); super.onDestroy(); }
    private void update() {
        try {
            StringBuilder text = new StringBuilder("Android API ").append(Build.VERSION.SDK_INT)
                .append("\nUSB Host 特性：").append(getPackageManager().hasSystemFeature("android.hardware.usb.host"));
            Map<String,UsbDevice> devices = usb.getDeviceList();
            text.append("\n可枚举设备数：").append(devices.size());
            boolean canAsk = false;
            for (UsbDevice d : devices.values()) {
                text.append(String.format(Locale.ROOT, "\n%04x:%04x", d.getVendorId(), d.getProductId()));
                if (!usb.hasPermission(d)) {
                    canAsk = true;
                    text.append("　待授权");
                } else {
                    // 每次用户点测试时才实际打开，不干扰正在使用的设备。
                    text.append("　已授权");
                }
            }
            report.setText(text.append("\n").append(lastResult));
            request.setEnabled(!devices.isEmpty());
            request.setText(canAsk ? "请求一个设备的系统授权" : "验证读取设备描述符");
        } catch (RuntimeException e) {
            report.setText("读取 USB 状态失败：" + e);
            request.setEnabled(false);
        }
    }
    private void ask() {
        try {
            StringBuilder result = new StringBuilder();
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (!usb.hasPermission(d)) {
                    Intent intent = new Intent(ACTION).setPackage(getPackageName());
                    int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                    usb.requestPermission(d, PendingIntent.getBroadcast(this, d.getDeviceId(), intent, flags));
                    return;
                }
                UsbDeviceConnection c = usb.openDevice(d);
                try {
                    byte[] descriptors = c == null ? null : c.getRawDescriptors();
                    result.append(String.format(Locale.ROOT, "%04x:%04x 描述符字节数：%d\n",
                        d.getVendorId(), d.getProductId(), descriptors == null ? 0 : descriptors.length));
                } finally { if (c != null) c.close(); }
            }
            lastResult = result.toString();
        } catch (RuntimeException e) { lastResult = "打开失败：" + e; }
        update();
    }
}
