package dev.remotedock.keys;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;

import dev.remotedock.input.LinkIdentity;
import dev.remotedock.input.Reports;

public final class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private BluetoothAdapter adapter;
    private SharedPreferences prefs;
    private boolean visible, ready, online;
    private RelayLink relay;
    private String status = "未连接";
    private String detail = "";
    private final Runnable reconnect = this::autoConnect;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("keysV2", MODE_PRIVATE);
        // An earlier release could store a system HID host. Never start a connection to that host.
        getSharedPreferences("keys", MODE_PRIVATE).edit().remove("device").remove("hid").apply();
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        web.setBackgroundColor(0xff17141e);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.getSettings().setSupportZoom(false);
        web.setOnLongClickListener(view -> true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "DockKeys");
        setContentView(web);
        web.setOnApplyWindowInsetsListener((view, insets) -> {
            android.view.DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null) {
                view.setPadding(cutout.getSafeInsetLeft(), cutout.getSafeInsetTop(),
                        cutout.getSafeInsetRight(), cutout.getSafeInsetBottom());
            }
            return insets;
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else releaseInput();
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (ready) {
            refresh();
            autoConnect();
        }
    }

    @Override protected void onPause() {
        releaseInput();
        super.onPause();
    }

    @Override protected void onStop() {
        visible = false;
        stopLinks();
        super.onStop();
    }

    @Override protected void onDestroy() {
        ready = false;
        web.removeJavascriptInterface("DockKeys");
        web.destroy();
        super.onDestroy();
    }

    private void releaseInput() {
        if (ready) web.evaluateJavascript("window.clearInput()", null);
        if (online) {
            send(Reports.releaseKeys());
            send(Reports.releaseMouse());
        }
    }

    private void stopLinks() {
        main.removeCallbacks(reconnect);
        online = false;
        if (relay != null) relay.close();
        relay = null;
    }

    private boolean permitted() {
        return Build.VERSION.SDK_INT < 31 ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void show(String label, String reason) {
        status = label;
        detail = reason;
        refresh();
    }

    private void refresh() {
        if (!ready) return;
        JSONArray devices = new JSONArray();
        String problem = "";
        if (adapter == null) problem = "此设备没有可用的蓝牙适配器";
        else if (!permitted()) problem = "请授权访问附近设备";
        else try {
            if (!adapter.isEnabled()) problem = "请在系统设置中打开蓝牙";
            else for (BluetoothDevice device : adapter.getBondedDevices()) {
                String name = device.getName();
                devices.put(new JSONArray().put(device.getAddress()).put(name == null ? "蓝牙设备" : name));
            }
        } catch (SecurityException e) { problem = "请检查附近设备权限"; }
        JSONArray data = new JSONArray().put(online).put(status).put(problem.isEmpty() ? detail : problem)
                .put(devices).put(prefs.getString("device",""))
                .put(permitted()).put(relay != null);
        web.evaluateJavascript("window.radioState(" + data + ")", null);
    }

    private void autoConnect() {
        if (!visible || online || relay != null) return;
        String address = prefs.getString("device", "");
        if (address.isEmpty() || !permitted()) show("未连接", "");
        else connect(address);
    }

    private void connect(String address) {
        if (!visible || adapter == null || !permitted()) { refresh(); return; }
        stopLinks();
        try {
            if (!adapter.isEnabled()) {
                show("蓝牙已关闭", "");
                return;
            }
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
                show("未配对", "请先在系统蓝牙中配对接收端");
                return;
            }
            prefs.edit().putString("device",address).apply();
            relay = new RelayLink(this,device);
            show("连接中", "正在验证 RemoteDock 身份，请保持远程桌面在前台");
            relay.start();
        } catch (SecurityException | IllegalArgumentException e) {
            stopLinks();
            show("连接失败", "请检查蓝牙配对和附近设备权限");
        }
    }

    void connected(BluetoothDevice device) {
        if (!visible || relay == null) return;
        online = true;
        String name = device.getName();
        show(name == null ? "已连接" : name, "加密转发中 · 仅控制远程电脑");
        releaseInput();
    }

    void relayLost(RelayLink link) {
        if (link != relay) return;
        stopLinks();
        show("等待串流", "请确认两端均已升级，接收端已允许此设备并进入桌面。正在自动重连");
        main.postDelayed(reconnect, 3500);
    }

    void authenticationFailed(RelayLink source) {
        if (source != relay) return;
        stopLinks();
        show("验证失败", "请核实接收端身份。若已重装 RemoteDock，确认设备无误后点「忘记设备」再重新选择。");
    }

    private void requestRadio() {
        if (!permitted()) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1);
        else refresh();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        refresh();
    }

    private void send(byte[] report) {
        if (visible && online && relay != null) relay.send(report);
    }

    private final class Bridge {
        @JavascriptInterface public void ready() {
            main.post(() -> { ready = true; refresh(); autoConnect(); });
        }

        @JavascriptInterface public void action(String action) {
            main.post(() -> {
                if (!visible) return;
                switch (action) {
                    case "devices": requestRadio(); break;
                    case "forget":
                        if (!online && relay == null) {
                            LinkIdentity.forget(MainActivity.this, prefs.getString("device", null));
                            prefs.edit().remove("device").apply();
                            show("未连接", "已清除接收端身份，请重新选择设备");
                        }
                        break;
                    case "disconnect":
                        prefs.edit().remove("device").apply();
                        stopLinks();
                        show("未连接","");
                        break;
                    case "settings":
                        startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                        break;
                    case "pulse": web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); break;
                }
            });
        }

        @JavascriptInterface public void choose(String address) {
            main.post(() -> connect(address));
        }

        @JavascriptInterface public void key(int flags, int a, int b, int c, int d, int e, int f) {
            main.post(() -> send(Reports.keyboard(flags,a,b,c,d,e,f)));
        }

        @JavascriptInterface public void mouse(int buttons, int x, int y, int wheel) {
            main.post(() -> send(Reports.mouse(buttons,x,y,wheel)));
        }
    }
}
